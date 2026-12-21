package world.yemyat.slicepilot.cloud

import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Live print monitor, control backend, probe, and upload helper for unrooted Creality OS printers
 * (K1 / K1C / K1 Max / K1 SE, K2 family, Hi, Ender-3 V3, K3) over WebSocket `ws://<ip>:9999/`
 * (`Sec-WebSocket-Protocol: wsslicer`) and HTTP `/upload`.
 */
class LanPrintMonitorCreality : PrintMonitor {

    private val http = SharedHttpClient.base.newBuilder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(6, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow<PrintStatus?>(null)
    override val status: StateFlow<PrintStatus?> = _status.asStateFlow()

    private val _filament = MutableStateFlow<FilamentInfo?>(null)
    val filament: StateFlow<FilamentInfo?> = _filament.asStateFlow()

    private var ws: WebSocket? = null
    private var pollJob: Job? = null
    private var reconnectJob: Job? = null
    @Volatile private var running = false
    @Volatile private var configuredPort: Int = DEFAULT_WS_PORT
    @Volatile private var currentHost: String = ""
    @Volatile private var currentPort: Int = DEFAULT_WS_PORT
    @Volatile private var detectedModel: String = ""
    @Volatile private var hasExcludeObjects: Boolean = false

    fun configurePort(port: Int) {
        configuredPort = if (port in 1..65535) port else DEFAULT_WS_PORT
    }

    override val supportsExcludeObject: Boolean get() = hasExcludeObjects
    override val cameraNeedsArm: Boolean get() = false
    override val cameraWarmupMs: Long get() = 0L

    override fun cameraStreamUrl(ip: String): String {
        val (h, _) = LanPrintMonitorMoonraker.parseHostAndPort(ip)
        return "http://${h.ifBlank { currentHost }}:8080/?action=stream"
    }

    override fun cameraFallbackUrls(ip: String): List<String> {
        val (h, _) = LanPrintMonitorMoonraker.parseHostAndPort(ip)
        val clean = h.ifBlank { currentHost }
        return listOf("http://$clean:8080/stream", "http://$clean/webcam/?action=stream")
    }

    override suspend fun start(ip: String, serial: String, accessCode: String): Boolean =
        withContext(Dispatchers.IO) {
            val (parsedHost, parsedPort) = LanPrintMonitorMoonraker.parseHostAndPort(ip)
            if (parsedHost.isBlank()) return@withContext false
            shutdown()
            running = true
            currentHost = parsedHost
            currentPort = parsedPort ?: configuredPort
            hasExcludeObjects = false

            val ok = connectOnce(currentHost, currentPort)
            if (!ok) scheduleReconnect()
            ok
        }

    private suspend fun connectOnce(host: String, port: Int): Boolean {
        val opened = CompletableDeferred<Boolean>()
        var connected = false
        try { ws?.close(1000, null) } catch (_: Exception) {}
        val req = Request.Builder()
            .url("ws://$host:$port/")
            .header("Sec-WebSocket-Protocol", "wsslicer")
            .build()
        val socket = http.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (!opened.complete(true) || !running) {
                        webSocket.cancel()
                        return
                    }
                    ws = webSocket
                    connected = true
                    sendGet(JSONObject().put("ReqPrinterPara", 1))
                    sendGet(JSONObject().put("boxsInfo", 1))
                    sendGet(JSONObject().put("reqPrintObjects", 1))
                    pollJob?.cancel()
                    pollJob = scope.launch {
                        var tick = 0
                        while (isActive && running) {
                            delay(POLL_INTERVAL_MS)
                            if (!isActive || !running) break
                            sendGet(JSONObject().put("ReqPrinterPara", 1))
                            if (tick % 4 == 0) sendGet(JSONObject().put("boxsInfo", 1))
                            if (_status.value?.state?.isInProgress == true && tick % 2 == 0) {
                                sendGet(JSONObject().put("reqPrintObjects", 1))
                            }
                            tick++
                        }
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleMessage(webSocket, text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (running && connected) {
                        connected = false
                        pollJob?.cancel()
                        scheduleReconnect()
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!opened.isCompleted) opened.complete(false)
                    if (running && connected) {
                        connected = false
                        pollJob?.cancel()
                        scheduleReconnect()
                    }
                }
            },
        )
        ws = socket
        val ok = withTimeoutOrNull(8_000) { opened.await() }
        if (ok != true) {
            opened.complete(false)
            socket.cancel()
        }
        return ok == true
    }

    private fun scheduleReconnect() {
        if (!running || reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            val backoffs = longArrayOf(2000, 4000, 8000, 15000)
            var attempt = 0
            while (isActive && running) {
                delay(backoffs[minOf(attempt, backoffs.lastIndex)])
                if (!running) break
                if (connectOnce(currentHost, currentPort)) break
                attempt++
            }
        }
    }

    private fun handleMessage(socket: WebSocket, text: String) {
        val json = try { JSONObject(text) } catch (_: Exception) { return }
        if (json.optString("ModeCode", "").equals("heart_beat", ignoreCase = true) ||
            json.optString("mode", "").equals("heart_beat", ignoreCase = true)
        ) {
            socket.send("ok")
            return
        }
        val model = json.optString("model", "").trim()
        if (model.isNotBlank()) detectedModel = model

        parseCfsFilament(json)?.let { _filament.value = it }

        val merged = mergeCrealityStatus(_status.value ?: PrintStatus(), json)
        if (merged.objects.size > 1) hasExcludeObjects = true
        _status.value = merged
    }

    private fun sendGet(params: JSONObject) {
        try {
            ws?.send(JSONObject().put("method", "get").put("params", params).toString())
        } catch (_: Exception) {}
    }

    private fun sendSet(params: JSONObject) {
        try {
            ws?.send(JSONObject().put("method", "set").put("params", params).toString())
        } catch (e: Exception) {
            Log.d(TAG, "Creality set failed: ${e.message}")
        }
    }

    override fun pausePrint() {
        _status.value?.let { _status.value = it.copy(state = PrintJobState.PAUSING) }
        sendSet(JSONObject().put("pause", 1))
    }

    override fun resumePrint() {
        _status.value?.let { _status.value = it.copy(state = PrintJobState.RESUMING) }
        sendSet(JSONObject().put("pause", 0))
    }

    override fun stopPrint() {
        _status.value?.let { _status.value = it.copy(state = PrintJobState.STOPPING) }
        sendSet(JSONObject().put("stop", 1))
    }

    override fun setTemperature(extruder: Int?, bed: Int?) {
        val params = JSONObject()
        if (extruder != null) params.put("nozzleTempControl", extruder.coerceAtLeast(0))
        if (bed != null) params.put("bedTempControl", JSONObject().put("num", 0).put("val", bed.coerceAtLeast(0)))
        if (params.length() > 0) sendSet(params)
    }

    override fun setFanSpeed(target: String, speed: Int) {
        val pIndex = when (target) {
            "fan" -> 0
            "box_fan" -> 1
            "aux_fan" -> 2
            else -> return
        }
        val s255 = speed.coerceIn(0, 255)
        sendSet(JSONObject().put("gcodeCmd", "M106 P$pIndex S$s255"))
    }

    override fun setPrintSpeed(mode: Int, percent: Int?) {
        val pct = (percent ?: SPEED_PRESETS[mode.coerceIn(0, 3)]).coerceIn(50, 200)
        sendSet(JSONObject().put("setFeedratePct", pct))
    }

    override fun setLight(on: Boolean) {
        sendSet(JSONObject().put("lightSw", if (on) 1 else 0))
    }

    override fun excludeObject(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        sendSet(JSONObject().put("excludeObjects", JSONArray(listOf(trimmed))))
    }

    override fun setCamera(enable: Boolean) {}

    override fun shutdown() {
        running = false
        pollJob?.cancel()
        reconnectJob?.cancel()
        pollJob = null
        reconnectJob = null
        try { ws?.close(1000, null) } catch (_: Exception) {}
        ws = null
        _status.value = null
    }

    companion object {
        private const val TAG = "CrealityMonitor"
        const val DEFAULT_WS_PORT = 9999
        private const val POLL_INTERVAL_MS = 8000L
        private val SPEED_PRESETS = intArrayOf(50, 100, 150, 200)

        fun parseCfsFilament(json: JSONObject): FilamentInfo? {
            val boxs = json.optJSONArray("boxsInfo") ?: return null
            val trays = mutableListOf<LoadedTray>()
            for (i in 0 until boxs.length()) {
                val box = boxs.optJSONObject(i) ?: continue
                val boxId = box.optInt("boxId", i + 1) - 1
                val mats = box.optJSONArray("materials") ?: box.optJSONArray("slots") ?: continue
                for (j in 0 until mats.length()) {
                    val m = mats.optJSONObject(j) ?: continue
                    val type = m.optString("type", "").ifBlank { m.optString("material", "") }.trim()
                    val color = LanPrintManager.normalizeColorHex(m.optString("color", ""))
                    if (type.isBlank() && color == null) continue
                    val slotIdx = m.optInt("id", j)
                    trays.add(
                        LoadedTray(
                            trayId = slotIdx,
                            name = type.ifBlank { "PLA" },
                            type = type.ifBlank { "PLA" },
                            colorHex = color,
                            canvasId = boxId.coerceAtLeast(0),
                        ),
                    )
                }
            }
            if (trays.isEmpty()) return null
            val first = trays.first()
            return FilamentInfo(present = true, name = first.name, colorHex = first.colorHex, trays = trays)
        }

        fun mergeCrealityStatus(base: PrintStatus, json: JSONObject): PrintStatus {
            var state = base.state
            if (json.has("state") && !json.isNull("state")) {
                val mapped = when (json.optInt("state", -1)) {
                    1 -> PrintJobState.PRINTING
                    5 -> PrintJobState.PAUSED
                    2 -> PrintJobState.COMPLETED
                    4 -> PrintJobState.STOPPED
                    3 -> PrintJobState.ERROR
                    0 -> PrintJobState.IDLE
                    else -> null
                }
                if (mapped != null) state = LanPrintMonitor.latchState(mapped, state)
            }

            fun optFloat(key: String, fallback: Float): Float =
                if (json.has(key) && !json.isNull(key)) {
                    json.optString(key, "").toFloatOrNull() ?: json.optDouble(key, fallback.toDouble()).toFloat()
                } else {
                    fallback
                }

            val nozzleTemp = optFloat("nozzleTemp", base.nozzleTemp)
            val nozzleTarget = optFloat("targetNozzleTemp", base.nozzleTarget)
            val bedTemp = optFloat("bedTemp0", base.bedTemp)
            val bedTarget = optFloat("targetBedTemp0", base.bedTarget)
            val chamberTemp = optFloat("boxTemp", base.chamberTemp)
            val progress = if (json.has("printProgress")) json.optInt("printProgress", base.progress).coerceIn(0, 100) else base.progress
            val currentLayer = if (json.has("layer")) json.optInt("layer", base.currentLayer).coerceAtLeast(0) else base.currentLayer
            val totalLayer = if (json.has("TotalLayer")) json.optInt("TotalLayer", base.totalLayer).coerceAtLeast(0) else base.totalLayer
            val elapsed = if (json.has("printJobTime")) json.optInt("printJobTime", base.elapsedSec).coerceAtLeast(0) else base.elapsedSec
            val remaining = if (json.has("printLeftTime")) json.optInt("printLeftTime", 0).coerceAtLeast(0) else base.remainingSec
            val filename = if (json.has("printFileName")) {
                json.optString("printFileName", base.filename).substringAfterLast('/')
            } else {
                base.filename
            }
            val partFan = if (json.has("modelFanPct")) (json.optInt("modelFanPct", 0) * 255 / 100).coerceIn(0, 255) else base.partFanSpeed
            val boxFan = if (json.has("caseFanPct")) (json.optInt("caseFanPct", 0) * 255 / 100).coerceIn(0, 255) else base.boxFanSpeed
            val auxFan = if (json.has("auxiliaryFanPct")) (json.optInt("auxiliaryFanPct", 0) * 255 / 100).coerceIn(0, 255) else base.auxFanSpeed
            val lightOn = if (json.has("lightSw")) json.optInt("lightSw", 0) != 0 else base.lightOn
            val speedPct = if (json.has("curFeedratePct")) json.optInt("curFeedratePct", 100).coerceAtLeast(1) else base.reportedSpeedPercent
            val speedMode =
                if (json.has("curFeedratePct") && speedPct != null) {
                    when {
                        speedPct <= 75 -> 0
                        speedPct <= 125 -> 1
                        speedPct <= 175 -> 2
                        else -> 3
                    }
                } else {
                    base.speedMode
                }
            val speedModeReported = base.speedModeReported || json.has("curFeedratePct")

            var objects = base.objects
            var excluded = base.excludedObjects
            var currentObj = base.currentObject
            if (json.has("objects") && !json.isNull("objects")) {
                val raw = json.opt("objects")
                val arr = when (raw) {
                    is JSONArray -> raw
                    is String -> try { JSONArray(raw) } catch (_: Exception) { null }
                    else -> null
                }
                if (arr != null) {
                    val parsed = mutableListOf<PrintObject>()
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val n = o.optString("name", "").trim()
                        if (n.isNotEmpty()) parsed.add(PrintObject(name = n))
                    }
                    objects = parsed
                }
            }
            json.optJSONArray("excluded_objects")?.let { arr ->
                val set = LinkedHashSet<String>()
                for (i in 0 until arr.length()) arr.optString(i, "").takeIf { it.isNotBlank() }?.let { set.add(it) }
                excluded = set
            }
            if (json.has("current_object")) {
                currentObj = if (json.isNull("current_object")) null else json.optString("current_object", "").takeIf { it.isNotBlank() }
            }

            return base.copy(
                state = state,
                filename = filename,
                progress = if (state == PrintJobState.IDLE) 0 else progress,
                currentLayer = if (state == PrintJobState.IDLE) 0 else currentLayer,
                totalLayer = totalLayer,
                elapsedSec = if (state == PrintJobState.IDLE) 0 else elapsed,
                remainingSec = if (state == PrintJobState.IDLE) null else remaining,
                nozzleTemp = nozzleTemp,
                nozzleTarget = nozzleTarget,
                bedTemp = bedTemp,
                bedTarget = bedTarget,
                chamberTemp = chamberTemp,
                partFanSpeed = partFan,
                auxFanSpeed = auxFan,
                boxFanSpeed = boxFan,
                lightOn = lightOn,
                speedMode = speedMode,
                reportedSpeedPercent = speedPct,
                speedModeReported = speedModeReported,
                objects = objects,
                excludedObjects = excluded,
                currentObject = currentObj,
                live = true,
            )
        }

        internal fun defaultGcodeDir(model: String): String {
            val m = model.uppercase()
            return if (m.contains("K2") && !m.contains("SE") || m.contains("HI") || m.contains("K3")) {
                "/mnt/UDISK/printer_data/gcodes"
            } else {
                "/usr/data/printer_data/gcodes"
            }
        }

        suspend fun probe(rawHost: String): CloudResult<LanPrintManager.DiscoveredPrinter> =
            withContext(Dispatchers.IO) {
                val (host, explicitPort) = LanPrintMonitorMoonraker.parseHostAndPort(rawHost)
                if (host.isBlank()) return@withContext CloudResult.Err(AppStrings.get(R.string.lan_err_enter_host))
                val port = explicitPort ?: DEFAULT_WS_PORT
                val client = SharedHttpClient.base.newBuilder()
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .build()
                val done = CompletableDeferred<JSONObject?>()
                val req = Request.Builder()
                    .url("ws://$host:$port/")
                    .header("Sec-WebSocket-Protocol", "wsslicer")
                    .build()
                val socket = client.newWebSocket(
                    req,
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            webSocket.send(
                                JSONObject()
                                    .put("method", "get")
                                    .put("params", JSONObject().put("ReqPrinterPara", 1))
                                    .toString(),
                            )
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            val j = try { JSONObject(text) } catch (_: Exception) { return }
                            if (j.optString("ModeCode", "").equals("heart_beat", true)) {
                                webSocket.send("ok")
                                return
                            }
                            if (j.has("state") || j.has("nozzleTemp") || j.has("model") || j.has("hostname")) {
                                done.complete(j)
                            }
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            if (!done.isCompleted) done.complete(null)
                        }
                    },
                )
                val info = withTimeoutOrNull(6_000) { done.await() }
                try { socket.close(1000, null) } catch (_: Exception) {}
                if (info == null) {
                    return@withContext CloudResult.Err(AppStrings.get(R.string.lan_creality_no_printer, host, port))
                }
                val model = info.optString("model", "").trim().ifBlank { "Creality OS" }
                val hostname = info.optString("hostname", "").trim().ifBlank { "$model ($host)" }
                CloudResult.Ok(
                    LanPrintManager.DiscoveredPrinter(
                        ip = host,
                        serial = "creality:$host:$port",
                        model = model,
                        name = hostname,
                        lanMode = true,
                        needsAccessCode = false,
                        protocol = PrinterProtocol.CREALITY_WS,
                        port = port,
                    ),
                )
            }

        suspend fun uploadAndPrint(
            printer: LanPrintManager.DiscoveredPrinter,
            gcode: File,
            slots: List<PrintSlot>,
            onStatus: (String) -> Unit,
        ): CloudResult<Unit> =
            withContext(Dispatchers.IO) {
                val client = SharedHttpClient.base.newBuilder()
                    .connectTimeout(8, TimeUnit.SECONDS)
                    .writeTimeout(180, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .build()
                val fname = gcode.name.replace(Regex("""[\\/:*?"'<>|#\s]+"""), "_")
                val encoded = URLEncoder.encode(fname, "UTF-8").replace("+", "%20")

                onStatus(AppStrings.get(R.string.lan_status_uploading_to, printer.name.ifBlank { printer.ip }))
                fun doUpload(url: String): Pair<Int, String> {
                    val body = MultipartBody.Builder()
                        .setType(MultipartBody.FORM)
                        .addFormDataPart("file", fname, gcode.asRequestBody("application/octet-stream".toMediaType()))
                        .build()
                    val req = Request.Builder().url(url).post(body).build()
                    client.newCall(req).execute().use { resp ->
                        return resp.code to resp.body?.string().orEmpty()
                    }
                }
                try {
                    var (code, text) = doUpload("http://${printer.ip}/upload/$encoded")
                    if (code == 404) {
                        val retry = doUpload("http://${printer.ip}/upload")
                        code = retry.first
                        text = retry.second
                    }
                    if (code != 200 || !text.contains("ok", ignoreCase = true)) {
                        return@withContext CloudResult.Err(AppStrings.get(R.string.lan_err_upload_http, "Creality", code, text.take(120)))
                    }
                } catch (e: Exception) {
                    return@withContext CloudResult.Err(LanPrintManager.friendlyLanError(printer.ip, e.message ?: AppStrings.get(R.string.lan_err_upload_failed)))
                }

                onStatus(AppStrings.get(R.string.cl_bambu_status_starting_print_on, printer.name.ifBlank { printer.ip }))
                val wsPort = if (printer.port in 1..65535) printer.port else DEFAULT_WS_PORT
                val path = "${defaultGcodeDir(printer.model)}/$fname"
                val started = CompletableDeferred<Boolean>()
                val wsReq = Request.Builder()
                    .url("ws://${printer.ip}:$wsPort/")
                    .header("Sec-WebSocket-Protocol", "wsslicer")
                    .build()
                val wsClient = SharedHttpClient.base.newBuilder().connectTimeout(6, TimeUnit.SECONDS).build()
                val sock = wsClient.newWebSocket(
                    wsReq,
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            if (slots.size > 1) {
                                val list = JSONArray()
                                val letters = "ABCD"
                                for (s in slots) {
                                    val id = "T${s.t / 4 + 1}${letters[s.t % 4]}"
                                    list.put(
                                        JSONObject()
                                            .put("id", id)
                                            .put("type", "PLA")
                                            .put("color", "#FFFFFF")
                                            .put("boxId", s.canvasId + 1)
                                            .put("materialId", s.trayId % 4),
                                    )
                                }
                                webSocket.send(
                                    JSONObject()
                                        .put("method", "set")
                                        .put("params", JSONObject().put("colorMatch", JSONObject().put("path", path).put("list", list)))
                                        .toString(),
                                )
                                webSocket.send(
                                    JSONObject()
                                        .put("method", "set")
                                        .put(
                                            "params",
                                            JSONObject().put(
                                                "multiColorPrint",
                                                JSONObject().put("gcode", path).put("enableSelfTest", 0),
                                            ),
                                        )
                                        .toString(),
                                )
                            } else {
                                webSocket.send(
                                    JSONObject()
                                        .put("method", "set")
                                        .put(
                                            "params",
                                            JSONObject()
                                                .put("opGcodeFile", "printprt:$path")
                                                .put("enableSelfTest", 0),
                                        )
                                        .toString(),
                                )
                            }
                            started.complete(true)
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            if (!started.isCompleted) started.complete(false)
                        }
                    },
                )
                val ok = withTimeoutOrNull(8_000) { started.await() } == true
                delay(500)
                try { sock.close(1000, null) } catch (_: Exception) {}
                if (ok) CloudResult.Ok(Unit)
                else CloudResult.Err(AppStrings.get(R.string.lan_creality_start_failed))
            }
    }
}
