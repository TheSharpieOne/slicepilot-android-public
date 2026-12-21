package world.yemyat.slicepilot.cloud

import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R
import android.util.Log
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
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Live print monitor, control backend, probe, and upload helper for OctoPrint LAN servers
 * (`X-Api-Key`, HTTP REST `/api/printer`, `/api/job`, `/api/settings`, `/api/files/local`).
 */
class LanPrintMonitorOctoPrint : PrintMonitor {

    private val http = SharedHttpClient.base.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow<PrintStatus?>(null)
    override val status: StateFlow<PrintStatus?> = _status.asStateFlow()

    private var pollJob: Job? = null
    @Volatile private var running = false
    @Volatile private var configuredPort: Int = DEFAULT_PORT
    @Volatile private var currentHost: String = ""
    @Volatile private var currentPort: Int = DEFAULT_PORT
    @Volatile private var currentApiKey: String = ""
    @Volatile private var webcamStreamUrl: String? = null
    @Volatile private var webcamSnapshotUrl: String? = null

    fun configurePort(port: Int) {
        configuredPort = if (port in 1..65535) port else DEFAULT_PORT
    }

    override val cameraNeedsArm: Boolean get() = false
    override val cameraWarmupMs: Long get() = 0L

    override fun cameraStreamUrl(ip: String): String {
        val (h, _) = LanPrintMonitorMoonraker.parseHostAndPort(ip)
        val cleanHost = h.ifBlank { currentHost }
        return webcamStreamUrl ?: "http://$cleanHost/webcam/?action=stream"
    }

    override fun cameraStreamUrls(ip: String): List<String> {
        val (h, _) = LanPrintMonitorMoonraker.parseHostAndPort(ip)
        val cleanHost = h.ifBlank { currentHost }
        return buildList {
            webcamStreamUrl?.let { add(it) }
            add("http://$cleanHost/webcam/?action=stream")
            add("http://$cleanHost:8080/?action=stream")
        }.distinct()
    }

    override fun cameraSnapshotUrl(ip: String): String? {
        val (h, _) = LanPrintMonitorMoonraker.parseHostAndPort(ip)
        val cleanHost = h.ifBlank { currentHost }
        return webcamSnapshotUrl ?: "http://$cleanHost/webcam/?action=snapshot"
    }

    override fun cameraApiKey(): String = currentApiKey

    override suspend fun start(ip: String, serial: String, accessCode: String): Boolean =
        withContext(Dispatchers.IO) {
            val (parsedHost, parsedPort) = LanPrintMonitorMoonraker.parseHostAndPort(ip)
            if (parsedHost.isBlank()) return@withContext false
            shutdown()
            running = true
            currentHost = parsedHost
            currentPort = parsedPort ?: configuredPort
            currentApiKey = accessCode.trim()
            webcamStreamUrl = null
            webcamSnapshotUrl = null

            val firstOk = pollOnce()
            fetchWebcamSettings()
            pollJob = scope.launch {
                while (isActive && running) {
                    delay(POLL_INTERVAL_MS)
                    if (!isActive || !running) break
                    pollOnce()
                }
            }
            firstOk
        }

    private fun baseUrl(): String =
        if (currentPort == 80) "http://$currentHost" else "http://$currentHost:$currentPort"

    private fun getJson(path: String): JSONObject? {
        val req = Request.Builder()
            .url("${baseUrl()}$path")
            .apply {
                if (currentApiKey.isNotBlank() && currentApiKey != LanPrintManager.CC2_DEFAULT_TOKEN) {
                    header("X-Api-Key", currentApiKey)
                }
            }
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null
                else JSONObject(resp.body?.string().orEmpty())
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun postJson(path: String, body: JSONObject) {
        val host = currentHost
        if (host.isBlank()) return
        scope.launch {
            val req = Request.Builder()
                .url("${baseUrl()}$path")
                .post(body.toString().toRequestBody(JSON_MEDIA))
                .apply {
                    if (currentApiKey.isNotBlank() && currentApiKey != LanPrintManager.CC2_DEFAULT_TOKEN) {
                        header("X-Api-Key", currentApiKey)
                    }
                }
                .build()
            try {
                http.newCall(req).execute().close()
            } catch (e: Exception) {
                Log.d(TAG, "OctoPrint POST $path failed: ${e.message}")
            }
        }
    }

    private fun fetchWebcamSettings() {
        val settings = getJson("/api/settings") ?: return
        val webcam = settings.optJSONObject("webcam") ?: return
        val rawStream = webcam.optString("streamUrl", "").trim()
        val rawSnap = webcam.optString("snapshotUrl", "").trim()
        if (rawStream.isNotBlank()) {
            webcamStreamUrl = resolveOctoUrl(currentHost, currentPort, rawStream)
        }
        if (rawSnap.isNotBlank()) {
            webcamSnapshotUrl = resolveOctoUrl(currentHost, currentPort, rawSnap)
        }
    }

    private fun pollOnce(): Boolean {
        val jobJson = getJson("/api/job")
        val printerJson = getJson("/api/printer?exclude=sd")
        if (jobJson == null && printerJson == null) {
            _status.value?.let { _status.value = it.copy(live = false) }
            return false
        }
        _status.value = mergeOctoPrintStatus(
            base = _status.value ?: PrintStatus(),
            printerJson = printerJson,
            jobJson = jobJson,
        )
        return true
    }

    override fun pausePrint() {
        _status.value?.let { _status.value = it.copy(state = PrintJobState.PAUSING) }
        postJson("/api/job", JSONObject().put("command", "pause").put("action", "pause"))
    }

    override fun resumePrint() {
        _status.value?.let { _status.value = it.copy(state = PrintJobState.RESUMING) }
        postJson("/api/job", JSONObject().put("command", "pause").put("action", "resume"))
    }

    override fun stopPrint() {
        _status.value?.let { _status.value = it.copy(state = PrintJobState.STOPPING) }
        postJson("/api/job", JSONObject().put("command", "cancel"))
    }

    override fun setTemperature(extruder: Int?, bed: Int?) {
        if (extruder != null) {
            postJson(
                "/api/printer/tool",
                JSONObject()
                    .put("command", "target")
                    .put("targets", JSONObject().put("tool0", extruder.coerceAtLeast(0))),
            )
        }
        if (bed != null) {
            postJson(
                "/api/printer/bed",
                JSONObject()
                    .put("command", "target")
                    .put("target", bed.coerceAtLeast(0)),
            )
        }
    }

    override fun setFanSpeed(target: String, speed: Int) {
        if (target != "fan") return
        val clamped = speed.coerceIn(0, 255)
        postJson("/api/printer/command", JSONObject().put("command", "M106 S$clamped"))
    }

    override fun setPrintSpeed(mode: Int, percent: Int?) {
        val pct = (percent ?: SPEED_PRESETS[mode.coerceIn(0, 3)]).coerceIn(10, 300)
        postJson("/api/printer/command", JSONObject().put("command", "M220 S$pct"))
    }

    override fun setLight(on: Boolean) {}

    override fun setCamera(enable: Boolean) {}

    override fun shutdown() {
        running = false
        pollJob?.cancel()
        pollJob = null
        _status.value = null
    }

    companion object {
        private const val TAG = "OctoPrintMonitor"
        const val DEFAULT_PORT = 80
        private const val POLL_INTERVAL_MS = 2500L
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val SPEED_PRESETS = intArrayOf(50, 100, 150, 200)

        internal fun resolveOctoUrl(host: String, port: Int, raw: String): String {
            val clean = raw.trim()
            if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) {
                return LanPrintMonitorMoonraker.rewriteLoopbackHost(clean, host)
            }
            val path = if (clean.startsWith("/")) clean else "/$clean"
            return if (port == 80) "http://$host$path" else "http://$host:$port$path"
        }

        fun mergeOctoPrintStatus(
            base: PrintStatus,
            printerJson: JSONObject?,
            jobJson: JSONObject?,
        ): PrintStatus {
            var state = base.state
            var filename = base.filename
            var progress = base.progress
            var elapsedSec = base.elapsedSec
            var remainingSec = base.remainingSec
            var nozzleTemp = base.nozzleTemp
            var nozzleTarget = base.nozzleTarget
            var bedTemp = base.bedTemp
            var bedTarget = base.bedTarget
            var chamberTemp = base.chamberTemp

            printerJson?.optJSONObject("temperature")?.let { temp ->
                temp.optJSONObject("tool0")?.let { t0 ->
                    if (t0.has("actual") && !t0.isNull("actual")) nozzleTemp = t0.optDouble("actual").toFloat()
                    if (t0.has("target") && !t0.isNull("target")) nozzleTarget = t0.optDouble("target").toFloat()
                }
                temp.optJSONObject("bed")?.let { bed ->
                    if (bed.has("actual") && !bed.isNull("actual")) bedTemp = bed.optDouble("actual").toFloat()
                    if (bed.has("target") && !bed.isNull("target")) bedTarget = bed.optDouble("target").toFloat()
                }
                temp.optJSONObject("chamber")?.let { ch ->
                    if (ch.has("actual") && !ch.isNull("actual")) chamberTemp = ch.optDouble("actual").toFloat()
                }
            }

            val flags = printerJson?.optJSONObject("state")?.optJSONObject("flags")
            val rawState = jobJson?.optString("state", "").orEmpty().lowercase()
            val mapped = when {
                flags?.optBoolean("pausing", false) == true -> PrintJobState.PAUSING
                flags?.optBoolean("paused", false) == true -> PrintJobState.PAUSED
                flags?.optBoolean("cancelling", false) == true -> PrintJobState.STOPPING
                flags?.optBoolean("printing", false) == true -> PrintJobState.PRINTING
                flags?.optBoolean("error", false) == true -> PrintJobState.ERROR
                rawState.contains("pausing") -> PrintJobState.PAUSING
                rawState.contains("paused") -> PrintJobState.PAUSED
                rawState.contains("cancelling") -> PrintJobState.STOPPING
                rawState.contains("printing") || rawState.contains("starting") -> PrintJobState.PRINTING
                rawState.contains("error") -> PrintJobState.ERROR
                rawState.contains("operational") || flags?.optBoolean("ready", false) == true -> PrintJobState.IDLE
                else -> null
            }
            if (mapped != null) {
                state = LanPrintMonitor.latchState(mapped, state)
            }

            jobJson?.optJSONObject("job")?.optJSONObject("file")?.let { f ->
                val name = f.optString("display", "").ifBlank { f.optString("name", "") }
                if (name.isNotBlank()) filename = name
            }
            jobJson?.optJSONObject("progress")?.let { prog ->
                if (prog.has("completion") && !prog.isNull("completion")) {
                    progress = prog.optDouble("completion", progress.toDouble()).toInt().coerceIn(0, 100)
                }
                if (prog.has("printTime") && !prog.isNull("printTime")) {
                    elapsedSec = prog.optInt("printTime", elapsedSec).coerceAtLeast(0)
                }
                if (prog.has("printTimeLeft") && !prog.isNull("printTimeLeft")) {
                    remainingSec = prog.optInt("printTimeLeft", 0).coerceAtLeast(0)
                }
            }
            if (state == PrintJobState.IDLE) {
                progress = 0
                elapsedSec = 0
                remainingSec = null
            }

            return base.copy(
                state = state,
                filename = filename,
                progress = progress,
                elapsedSec = elapsedSec,
                remainingSec = remainingSec,
                nozzleTemp = nozzleTemp,
                nozzleTarget = nozzleTarget,
                bedTemp = bedTemp,
                bedTarget = bedTarget,
                chamberTemp = chamberTemp,
                live = true,
            )
        }

        suspend fun probe(
            rawHost: String,
            apiKey: String,
        ): CloudResult<LanPrintManager.DiscoveredPrinter> =
            withContext(Dispatchers.IO) {
                val (host, explicitPort) = LanPrintMonitorMoonraker.parseHostAndPort(rawHost)
                if (host.isBlank()) return@withContext CloudResult.Err(AppStrings.get(R.string.lan_err_enter_host))
                val ports = if (explicitPort != null) listOf(explicitPort) else listOf(80, 5000)
                val key = apiKey.trim()
                val client = SharedHttpClient.base.newBuilder()
                    .connectTimeout(4, TimeUnit.SECONDS)
                    .readTimeout(5, TimeUnit.SECONDS)
                    .build()
                var authError = false
                var lastErr = AppStrings.get(R.string.lan_octo_none, host)

                for (port in ports) {
                    val base = if (port == 80) "http://$host" else "http://$host:$port"
                    val req = Request.Builder()
                        .url("$base/api/version")
                        .apply { if (key.isNotBlank()) header("X-Api-Key", key) }
                        .build()
                    try {
                        client.newCall(req).execute().use { resp ->
                            if (resp.code == 401 || resp.code == 403) {
                                authError = true
                                lastErr = AppStrings.get(R.string.lan_octo_api_key_rejected_at, host, port)
                                return@use
                            }
                            if (!resp.isSuccessful) {
                                lastErr = AppStrings.get(R.string.lan_err_http_from, resp.code, host, port)
                                return@use
                            }
                            val json = JSONObject(resp.body?.string().orEmpty())
                            if (!json.has("server") && !json.has("api")) return@use
                            val ver = json.optString("text", "OctoPrint").ifBlank { "OctoPrint" }
                            return@withContext CloudResult.Ok(
                                LanPrintManager.DiscoveredPrinter(
                                    ip = host,
                                    serial = "octoprint:$host:$port",
                                    model = "OctoPrint",
                                    name = "$ver ($host)",
                                    lanMode = true,
                                    needsAccessCode = key.isNotBlank(),
                                    protocol = PrinterProtocol.OCTOPRINT,
                                    port = port,
                                ),
                            )
                        }
                    } catch (e: Exception) {
                        lastErr = "Couldn't reach $host:$port (${e.message ?: e.javaClass.simpleName})"
                    }
                }
                if (authError) CloudResult.Err(AppStrings.get(R.string.lan_octo_api_key_required, host))
                else CloudResult.Err(lastErr)
            }

        suspend fun uploadAndPrint(
            printer: LanPrintManager.DiscoveredPrinter,
            gcode: File,
            apiKey: String,
            onStatus: (String) -> Unit,
        ): CloudResult<Unit> =
            withContext(Dispatchers.IO) {
                val port = if (printer.port in 1..65535) printer.port else DEFAULT_PORT
                val base = if (port == 80) "http://${printer.ip}" else "http://${printer.ip}:$port"
                val key = apiKey.trim()
                val client = SharedHttpClient.base.newBuilder()
                    .connectTimeout(8, TimeUnit.SECONDS)
                    .writeTimeout(180, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .build()

                onStatus(AppStrings.get(R.string.lan_status_uploading_to, printer.name.ifBlank { printer.ip }))
                val body = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("select", "true")
                    .addFormDataPart("print", "true")
                    .addFormDataPart(
                        "file",
                        gcode.name,
                        gcode.asRequestBody("application/octet-stream".toMediaType()),
                    )
                    .build()
                val req = Request.Builder()
                    .url("$base/api/files/local")
                    .post(body)
                    .apply {
                        if (key.isNotBlank() && key != LanPrintManager.CC2_DEFAULT_TOKEN) {
                            header("X-Api-Key", key)
                        }
                    }
                    .build()
                try {
                    client.newCall(req).execute().use { resp ->
                        val text = resp.body?.string().orEmpty()
                        if (resp.code == 401 || resp.code == 403) {
                            return@withContext CloudResult.Err(AppStrings.get(R.string.lan_octo_api_key_rejected))
                        }
                        if (!resp.isSuccessful) {
                            return@withContext CloudResult.Err(AppStrings.get(R.string.lan_err_upload_http, "OctoPrint", resp.code, text.take(120)))
                        }
                        val parsed = try { JSONObject(text) } catch (_: Exception) { null }
                        if (parsed != null && parsed.has("effectivePrint") && !parsed.optBoolean("effectivePrint", true)) {
                            return@withContext CloudResult.Err(AppStrings.get(R.string.lan_octo_not_started))
                        }
                        CloudResult.Ok(Unit)
                    }
                } catch (e: Exception) {
                    CloudResult.Err(LanPrintManager.friendlyLanError(printer.ip, e.message ?: AppStrings.get(R.string.lan_err_upload_failed)))
                }
            }
    }
}
