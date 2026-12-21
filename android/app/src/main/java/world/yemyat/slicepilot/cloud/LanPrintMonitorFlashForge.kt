package world.yemyat.slicepilot.cloud

import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R
import android.util.Log
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Live print monitor, control backend, probe, and upload helper for FlashForge LAN printers
 * (Adventurer 5M, 5M Pro, AD5X, Creator 5 / 5 Pro — HTTP POST on port 8898 with
 * `serialNumber` + `checkCode`).
 */
class LanPrintMonitorFlashForge : PrintMonitor {

    private val http = SharedHttpClient.base.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow<PrintStatus?>(null)
    override val status: StateFlow<PrintStatus?> = _status.asStateFlow()

    private val _filament = MutableStateFlow<FilamentInfo?>(null)
    val filament: StateFlow<FilamentInfo?> = _filament.asStateFlow()

    private var pollJob: Job? = null
    @Volatile private var running = false
    @Volatile private var configuredPort: Int = DEFAULT_PORT
    @Volatile private var currentHost: String = ""
    @Volatile private var currentPort: Int = DEFAULT_PORT
    @Volatile private var currentSerial: String = ""
    @Volatile private var currentCheckCode: String = ""
    @Volatile private var lastDetail: JSONObject? = null
    @Volatile private var discoveredCameraUrl: String? = null
    @Volatile private var isCreator5: Boolean = false

    fun configurePort(port: Int) {
        configuredPort = if (port in 1..65535) port else DEFAULT_PORT
    }

    override val cameraNeedsArm: Boolean get() = false
    override val cameraWarmupMs: Long get() = 0L

    override fun cameraStreamUrl(ip: String): String {
        val (h, _) = LanPrintMonitorMoonraker.parseHostAndPort(ip)
        val cleanHost = h.ifBlank { currentHost }
        return discoveredCameraUrl?.takeIf { it.isNotBlank() } ?: "http://$cleanHost:8080/?action=stream"
    }

    override fun cameraFallbackUrls(ip: String): List<String> {
        val (h, _) = LanPrintMonitorMoonraker.parseHostAndPort(ip)
        val cleanHost = h.ifBlank { currentHost }
        val fallback = "http://$cleanHost:8080/?action=stream"
        return if (discoveredCameraUrl != null && discoveredCameraUrl != fallback) listOf(fallback) else emptyList()
    }

    override suspend fun start(ip: String, serial: String, accessCode: String): Boolean =
        withContext(Dispatchers.IO) {
            val (parsedHost, parsedPort) = LanPrintMonitorMoonraker.parseHostAndPort(ip)
            if (parsedHost.isBlank()) return@withContext false
            shutdown()
            running = true
            currentHost = parsedHost
            currentPort = parsedPort ?: configuredPort
            currentSerial = serial.trim()
            currentCheckCode = accessCode.trim()
            discoveredCameraUrl = null
            lastDetail = null
            isCreator5 = false

            val ok = pollOnce()
            pollJob = scope.launch {
                while (isActive && running) {
                    delay(POLL_INTERVAL_MS)
                    if (!isActive || !running) break
                    pollOnce()
                }
            }
            ok
        }

    private fun postDetail(): JSONObject? =
        postJson(http, currentHost, currentPort, "/detail", currentSerial, currentCheckCode)

    private fun pollOnce(): Boolean {
        val root = postDetail() ?: run {
            _status.value?.let { _status.value = it.copy(live = false) }
            return false
        }
        val detail = root.optJSONObject("detail") ?: return false
        lastDetail = detail
        val pid = detail.optInt("pid", 0)
        val modelName = detail.optString("name", "")
        isCreator5 = pid == 0x28 || pid == 0x29 || modelName.contains("Creator 5", ignoreCase = true)

        val camUrl = detail.optString("cameraStreamUrl", "").trim()
        if (camUrl.isNotBlank()) {
            discoveredCameraUrl = LanPrintMonitorMoonraker.rewriteLoopbackHost(camUrl, currentHost)
        }
        parseFlashForgeFilament(detail)?.let { _filament.value = it }
        _status.value = mergeFlashForgeStatus(_status.value ?: PrintStatus(), detail)
        return true
    }

    private fun sendControl(payload: JSONObject) {
        val host = currentHost
        if (host.isBlank()) return
        scope.launch {
            postJson(
                http,
                host,
                currentPort,
                "/control",
                currentSerial,
                currentCheckCode,
                JSONObject().put("payload", payload),
            )
        }
    }

    override fun pausePrint() {
        _status.value?.let { _status.value = it.copy(state = PrintJobState.PAUSING) }
        sendControl(
            JSONObject()
                .put("cmd", "jobCtl_cmd")
                .put("args", JSONObject().put("jobID", "").put("action", "pause")),
        )
    }

    override fun resumePrint() {
        _status.value?.let { _status.value = it.copy(state = PrintJobState.RESUMING) }
        sendControl(
            JSONObject()
                .put("cmd", "jobCtl_cmd")
                .put("args", JSONObject().put("jobID", "").put("action", "continue")),
        )
    }

    override fun stopPrint() {
        _status.value?.let { _status.value = it.copy(state = PrintJobState.STOPPING) }
        sendControl(
            JSONObject()
                .put("cmd", "jobCtl_cmd")
                .put("args", JSONObject().put("jobID", "").put("action", "cancel")),
        )
    }

    override fun setTemperature(extruder: Int?, bed: Int?) {
        if (extruder == null && bed == null) return
        val args = if (isCreator5) {
            JSONObject()
                .put("nozzles", JSONArray(listOf(extruder?.coerceAtLeast(0) ?: -1, -1, -1, -1)))
                .put("platform", bed?.coerceAtLeast(0) ?: -1)
                .put("chamber", -1)
        } else {
            // 5M / AD5X: -200 = unchanged, -100 = off
            JSONObject()
                .put("rightNozzle", when {
                    extruder == null -> -200
                    extruder <= 0 -> -100
                    else -> extruder
                })
                .put("leftNozzle", -200)
                .put("platform", when {
                    bed == null -> -200
                    bed <= 0 -> -100
                    else -> bed
                })
                .put("chamber", -200)
        }
        sendControl(JSONObject().put("cmd", "temperatureCtl_cmd").put("args", args))
    }

    override fun setFanSpeed(target: String, speed: Int) {
        val pct = (speed * 100 / 255).coerceIn(0, 100)
        val d = lastDetail
        val curSpeed = d?.optInt("printSpeedAdjust", 100) ?: 100
        val curZ = d?.optDouble("zAxisCompensation", 0.0) ?: 0.0
        val curCool = d?.optInt("coolingFanSpeed", 0) ?: 0
        val curChamber = d?.optInt("chamberFanSpeed", 0) ?: 0
        val args = when (target) {
            "fan" -> JSONObject()
                .put("zAxisCompensation", curZ)
                .put("speed", curSpeed)
                .put("chamberFan", curChamber)
                .put("coolingFan", pct)
                .put("coolingLeftFan", 0)
            "box_fan", "aux_fan" -> JSONObject()
                .put("zAxisCompensation", curZ)
                .put("speed", curSpeed)
                .put("chamberFan", pct)
                .put("coolingFan", curCool)
                .put("coolingLeftFan", 0)
            else -> return
        }
        sendControl(JSONObject().put("cmd", "printerCtl_cmd").put("args", args))
    }

    override fun setPrintSpeed(mode: Int, percent: Int?) {
        val pct = (percent ?: SPEED_PRESETS[mode.coerceIn(0, 3)]).coerceIn(50, 200)
        val d = lastDetail
        val args = JSONObject()
            .put("zAxisCompensation", d?.optDouble("zAxisCompensation", 0.0) ?: 0.0)
            .put("speed", pct)
            .put("chamberFan", d?.optInt("chamberFanSpeed", 0) ?: 0)
            .put("coolingFan", d?.optInt("coolingFanSpeed", 0) ?: 0)
            .put("coolingLeftFan", 0)
        sendControl(JSONObject().put("cmd", "printerCtl_cmd").put("args", args))
    }

    override fun setLight(on: Boolean) {
        sendControl(
            JSONObject()
                .put("cmd", "lightControl_cmd")
                .put("args", JSONObject().put("status", if (on) "open" else "close")),
        )
    }

    override fun setCamera(enable: Boolean) {}

    override fun shutdown() {
        running = false
        pollJob?.cancel()
        pollJob = null
        lastDetail = null
        _status.value = null
    }

    companion object {
        private const val TAG = "FlashForgeMonitor"
        const val DEFAULT_PORT = 8898
        private const val POLL_INTERVAL_MS = 2500L
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val SPEED_PRESETS = intArrayOf(50, 100, 150, 200)

        /** UDP discovery probe bytes for FlashForge LAN printers (port 19000 / 48899). */
        val DISCOVERY_PACKET: ByteArray = byteArrayOf(
            0x77, 0x77, 0x77, 0x2E, 0x75, 0x73, 0x72, 0x22, 0x65, 0x36,
            0xC0.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0,
        )

        private fun postJson(
            client: okhttp3.OkHttpClient,
            host: String,
            port: Int,
            path: String,
            serial: String,
            checkCode: String,
            extra: JSONObject? = null,
        ): JSONObject? {
            val body = JSONObject()
                .put("serialNumber", serial)
                .put("checkCode", checkCode)
            if (extra != null) {
                val it = extra.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    body.put(k, extra.get(k))
                }
            }
            val req = Request.Builder()
                .url("http://$host:$port$path")
                .post(body.toString().toRequestBody(JSON_MEDIA))
                .build()
            return try {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return null
                    val parsed = JSONObject(resp.body?.string().orEmpty())
                    if (parsed.optInt("code", 0) != 0) null else parsed
                }
            } catch (e: Exception) {
                Log.d(TAG, "FlashForge POST $path failed: ${e.message}")
                null
            }
        }

        fun parseFlashForgeFilament(detail: JSONObject): FilamentInfo? {
            val matl = detail.optJSONObject("matlStationInfo") ?: return null
            val slots = matl.optJSONArray("slotInfos") ?: return null
            val trays = mutableListOf<LoadedTray>()
            for (i in 0 until slots.length()) {
                val s = slots.optJSONObject(i) ?: continue
                if (!s.optBoolean("hasFilament", true)) continue
                val slotId = s.optInt("slotId", i + 1)
                val trayId = (slotId - 1).coerceAtLeast(0)
                val mat = s.optString("materialName", "").trim().ifBlank { "PLA" }
                val color = LanPrintManager.normalizeColorHex(s.optString("materialColor", ""))
                trays.add(LoadedTray(trayId = trayId, name = mat, type = mat, colorHex = color, canvasId = 0))
            }
            if (trays.isEmpty()) return null
            val first = trays.first()
            return FilamentInfo(present = true, name = first.name, colorHex = first.colorHex, trays = trays)
        }

        fun mergeFlashForgeStatus(base: PrintStatus, detail: JSONObject): PrintStatus {
            val rawState = detail.optString("status", "").lowercase()
            val mapped = when (rawState) {
                "printing", "building", "heating", "calibrating", "homing", "busy" -> PrintJobState.PRINTING
                "pausing" -> PrintJobState.PAUSING
                "paused" -> PrintJobState.PAUSED
                "completed" -> PrintJobState.COMPLETED
                "cancel", "cancelled" -> PrintJobState.STOPPED
                "error" -> PrintJobState.ERROR
                "ready", "idle" -> PrintJobState.IDLE
                else -> null
            }
            val state = if (mapped != null) LanPrintMonitor.latchState(mapped, base.state) else base.state

            val rawProg = detail.optDouble("printProgress", -1.0)
            val progress = when {
                rawProg < 0 -> base.progress
                rawProg <= 1.0 -> (rawProg * 100.0).toInt().coerceIn(0, 100)
                else -> rawProg.toInt().coerceIn(0, 100)
            }
            val nozzleTemp = detail.optJSONArray("nozzleTemps")?.optDouble(0, Double.NaN)?.takeIf { !it.isNaN() }?.toFloat()
                ?: if (detail.has("rightTemp")) detail.optDouble("rightTemp").toFloat() else base.nozzleTemp
            val nozzleTarget = detail.optJSONArray("nozzleTargetTemps")?.optDouble(0, Double.NaN)?.takeIf { !it.isNaN() }?.toFloat()
                ?: if (detail.has("rightTargetTemp")) detail.optDouble("rightTargetTemp").toFloat() else base.nozzleTarget
            val bedTemp = if (detail.has("platTemp")) detail.optDouble("platTemp").toFloat() else base.bedTemp
            val bedTarget = if (detail.has("platTargetTemp")) detail.optDouble("platTargetTemp").toFloat() else base.bedTarget
            val chamberTemp = if (detail.has("chamberTemp") && detail.optDouble("chamberTemp", -100.0) > -50.0) {
                detail.optDouble("chamberTemp").toFloat()
            } else {
                base.chamberTemp
            }
            val partFan = if (detail.has("coolingFanSpeed")) {
                (detail.optInt("coolingFanSpeed", 0) * 255 / 100).coerceIn(0, 255)
            } else {
                base.partFanSpeed
            }
            val boxFan = if (detail.has("chamberFanSpeed")) {
                (detail.optInt("chamberFanSpeed", 0) * 255 / 100).coerceIn(0, 255)
            } else {
                base.boxFanSpeed
            }
            val lightOn = if (detail.has("lightStatus")) {
                detail.optString("lightStatus", "").equals("open", ignoreCase = true)
            } else {
                base.lightOn
            }
            val speedPct = if (detail.has("printSpeedAdjust")) {
                detail.optInt("printSpeedAdjust", 100).coerceAtLeast(1)
            } else {
                base.reportedSpeedPercent
            }
            val speedMode =
                if (detail.has("printSpeedAdjust") && speedPct != null) {
                    when {
                        speedPct <= 75 -> 0
                        speedPct <= 125 -> 1
                        speedPct <= 175 -> 2
                        else -> 3
                    }
                } else {
                    base.speedMode
                }
            val speedModeReported = base.speedModeReported || detail.has("printSpeedAdjust")
            val elapsed = if (detail.has("printDuration")) detail.optInt("printDuration", base.elapsedSec).coerceAtLeast(0) else base.elapsedSec
            val estLeft = if (detail.has("estimatedTime")) detail.optInt("estimatedTime", 0).coerceAtLeast(0) else base.remainingSec

            return base.copy(
                state = state,
                filename = detail.optString("printFileName", base.filename),
                progress = if (state == PrintJobState.IDLE) 0 else progress,
                currentLayer = detail.optInt("printLayer", base.currentLayer).coerceAtLeast(0),
                totalLayer = detail.optInt("targetPrintLayer", base.totalLayer).coerceAtLeast(0),
                elapsedSec = if (state == PrintJobState.IDLE) 0 else elapsed,
                remainingSec = if (state == PrintJobState.IDLE) null else estLeft,
                nozzleTemp = nozzleTemp,
                nozzleTarget = nozzleTarget,
                bedTemp = bedTemp,
                bedTarget = bedTarget,
                chamberTemp = chamberTemp,
                partFanSpeed = partFan,
                boxFanSpeed = boxFan,
                lightOn = lightOn,
                speedMode = speedMode,
                reportedSpeedPercent = speedPct,
                speedModeReported = speedModeReported,
                isLeveling = rawState == "calibrating",
                live = true,
            )
        }

        suspend fun probe(
            rawHost: String,
            serial: String,
            checkCode: String,
        ): CloudResult<LanPrintManager.DiscoveredPrinter> =
            withContext(Dispatchers.IO) {
                val (host, explicitPort) = LanPrintMonitorMoonraker.parseHostAndPort(rawHost)
                if (host.isBlank()) return@withContext CloudResult.Err(AppStrings.get(R.string.lan_err_enter_host))
                val cleanSerial = serial.trim()
                val cleanCode = checkCode.trim()
                if (cleanSerial.isBlank() || cleanCode.isBlank()) {
                    return@withContext CloudResult.Err(AppStrings.get(R.string.lan_ff_need_credentials))
                }
                val port = explicitPort ?: DEFAULT_PORT
                val client = SharedHttpClient.base.newBuilder()
                    .connectTimeout(4, TimeUnit.SECONDS)
                    .readTimeout(5, TimeUnit.SECONDS)
                    .build()
                val req = Request.Builder()
                    .url("http://$host:$port/detail")
                    .post(
                        JSONObject()
                            .put("serialNumber", cleanSerial)
                            .put("checkCode", cleanCode)
                            .toString()
                            .toRequestBody(JSON_MEDIA),
                    )
                    .build()
                try {
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            return@withContext CloudResult.Err(AppStrings.get(R.string.lan_ff_http, host, port, resp.code))
                        }
                        val root = JSONObject(resp.body?.string().orEmpty())
                        val code = root.optInt("code", -1)
                        if (code != 0) {
                            val msg = root.optString("message", "").ifBlank { "error $code" }
                            return@withContext CloudResult.Err(AppStrings.get(R.string.lan_ff_rejected_credentials, msg))
                        }
                        val detail = root.optJSONObject("detail") ?: JSONObject()
                        val name = detail.optString("name", "").trim().ifBlank { "FlashForge ($host)" }
                        val pid = detail.optInt("pid", 0)
                        val model = when (pid) {
                            0x28 -> "FlashForge Creator 5"
                            0x29 -> "FlashForge Creator 5 Pro"
                            else -> name.ifBlank { "FlashForge Adventurer 5M" }
                        }
                        CloudResult.Ok(
                            LanPrintManager.DiscoveredPrinter(
                                ip = host,
                                serial = cleanSerial,
                                model = model,
                                name = name,
                                lanMode = true,
                                needsAccessCode = true,
                                protocol = PrinterProtocol.FLASHFORGE,
                                port = port,
                            ),
                        )
                    }
                } catch (e: Exception) {
                    CloudResult.Err(AppStrings.get(R.string.lan_ff_unreachable_detail, host, port, e.message ?: e.javaClass.simpleName))
                }
            }

        suspend fun uploadAndPrint(
            printer: LanPrintManager.DiscoveredPrinter,
            gcode: File,
            checkCode: String,
            slots: List<PrintSlot>,
            bedLeveling: Boolean,
            onStatus: (String) -> Unit,
        ): CloudResult<Unit> =
            withContext(Dispatchers.IO) {
                val port = if (printer.port in 1..65535) printer.port else DEFAULT_PORT
                val client = SharedHttpClient.base.newBuilder()
                    .connectTimeout(8, TimeUnit.SECONDS)
                    .writeTimeout(180, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .build()

                val detailRoot = postJson(client, printer.ip, port, "/detail", printer.serial, checkCode)
                    ?: return@withContext CloudResult.Err(AppStrings.get(R.string.lan_ff_unreachable, printer.ip, port))
                val detail = detailRoot.optJSONObject("detail") ?: JSONObject()
                val stt = detail.optString("status", "").lowercase()
                val pid = detail.optInt("pid", 0)
                val isC5 = pid == 0x28 || pid == 0x29 || printer.model.contains("Creator 5", ignoreCase = true)

                if (stt == "completed" || stt == "cancel" || !isC5) {
                    postJson(
                        client,
                        printer.ip,
                        port,
                        "/control",
                        printer.serial,
                        checkCode,
                        JSONObject().put(
                            "payload",
                            JSONObject()
                                .put("cmd", "stateCtrl_cmd")
                                .put("args", JSONObject().put("action", "setClearPlatform")),
                        ),
                    )
                    if (stt == "completed" || stt == "cancel") {
                        delay(800)
                    }
                }

                val safeName = gcode.name.replace(Regex("""[^A-Za-z0-9._-]"""), "_")
                val mapsArr = JSONArray()
                for (s in slots.take(4)) {
                    if (s.t in 0..3 && s.trayId in 0..3) {
                        mapsArr.put(
                            JSONObject()
                                .put("toolId", s.t)
                                .put("slotId", s.trayId + 1)
                                .put("materialName", "PLA")
                                .put("toolMaterialColor", "#FFFFFF")
                                .put("slotMaterialColor", "#FFFFFF"),
                        )
                    }
                }

                onStatus(AppStrings.get(R.string.lan_status_uploading_to, printer.name.ifBlank { printer.ip }))
                val body = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart(
                        "gcodeFile",
                        safeName,
                        gcode.asRequestBody("application/octet-stream".toMediaType()),
                    )
                    .build()
                val reqBuilder = Request.Builder()
                    .url("http://${printer.ip}:$port/uploadGcode")
                    .post(body)
                    .header("serialNumber", printer.serial)
                    .header("checkCode", checkCode)
                    .header("fileSize", gcode.length().toString())
                    .header("printNow", if (isC5) "false" else "true")
                    .header("levelingBeforePrint", bedLeveling.toString())
                    .header("flowCalibration", "false")
                    .header("timeLapseVideo", "false")
                    .header("useMatlStation", (mapsArr.length() > 0).toString())
                    .header("gcodeToolCnt", mapsArr.length().toString())
                if (!isC5) {
                    reqBuilder.header("firstLayerInspection", "false")
                    val encodedMaps = Base64.getEncoder().encodeToString(mapsArr.toString().toByteArray(Charsets.UTF_8))
                    reqBuilder.header("materialMappings", encodedMaps)
                }

                try {
                    client.newCall(reqBuilder.build()).execute().use { resp ->
                        val text = resp.body?.string().orEmpty()
                        val json = try { JSONObject(text) } catch (_: Exception) { null }
                        if (!resp.isSuccessful || (json != null && json.optInt("code", 0) != 0)) {
                            val msg = json?.optString("message", "").orEmpty().ifBlank { "HTTP ${resp.code}" }
                            return@withContext CloudResult.Err(AppStrings.get(R.string.lan_err_upload_failed_detail, "FlashForge", msg))
                        }
                    }

                    if (isC5) {
                        onStatus(AppStrings.get(R.string.cl_bambu_status_starting_print_on, "Creator 5"))
                        val startExtra = JSONObject()
                            .put("fileName", safeName)
                            .put("levelingBeforePrint", bedLeveling)
                            .put("flowCalibration", false)
                            .put("timeLapseVideo", false)
                        if (mapsArr.length() > 0) startExtra.put("materialMappings", mapsArr)
                        val startResp = postJson(client, printer.ip, port, "/printGcode", printer.serial, checkCode, startExtra)
                            ?: return@withContext CloudResult.Err(AppStrings.get(R.string.lan_ff_print_rejected))
                        if (startResp.optInt("code", 0) != 0) {
                            return@withContext CloudResult.Err(AppStrings.get(R.string.lan_ff_start_failed, startResp.optInt("code")))
                        }
                    }
                    CloudResult.Ok(Unit)
                } catch (e: Exception) {
                    CloudResult.Err(LanPrintManager.friendlyLanError(printer.ip, e.message ?: AppStrings.get(R.string.lan_err_upload_failed)))
                }
            }
    }
}
