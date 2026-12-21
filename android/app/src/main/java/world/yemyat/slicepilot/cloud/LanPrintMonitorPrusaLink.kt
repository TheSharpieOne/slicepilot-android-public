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
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Live print monitor, control backend, probe, and upload helper for PrusaLink printers
 * (MK4 / MK4S / CORE One / XL / MINI+ / MK3.5 / MK3.9).
 *
 * Supports both PrusaLink HTTP Digest authentication (default user `maker` + password, or
 * `user:password`) and legacy `X-Api-Key`.
 */
class LanPrintMonitorPrusaLink : PrintMonitor {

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
    @Volatile private var currentCred: String = ""
    @Volatile private var activeJobId: Int? = null
    @Volatile private var cameraSnapUrl: String? = null

    fun configurePort(port: Int) {
        configuredPort = if (port in 1..65535) port else DEFAULT_PORT
    }

    override val cameraNeedsArm: Boolean get() = false
    override val cameraWarmupMs: Long get() = 0L

    override fun cameraStreamUrl(ip: String): String =
        cameraSnapshotUrl(ip) ?: "http://${currentHost.ifBlank { ip }}/api/v1/cameras/snap"

    override fun cameraStreamUrls(ip: String): List<String> = emptyList()

    override fun cameraSnapshotUrl(ip: String): String? {
        val (h, _) = LanPrintMonitorMoonraker.parseHostAndPort(ip)
        val cleanHost = h.ifBlank { currentHost }
        val base = if (currentPort == 80) "http://$cleanHost" else "http://$cleanHost:$currentPort"
        return cameraSnapUrl ?: "$base/api/v1/cameras/snap"
    }

    override fun cameraApiKey(): String = currentCred

    override fun cameraDigestCredentials(): Pair<String, String>? {
        val (user, pass) = parseCredential(currentCred)
        return if (pass.isNotBlank()) user to pass else null
    }

    override suspend fun start(ip: String, serial: String, accessCode: String): Boolean =
        withContext(Dispatchers.IO) {
            val (parsedHost, parsedPort) = LanPrintMonitorMoonraker.parseHostAndPort(ip)
            if (parsedHost.isBlank()) return@withContext false
            shutdown()
            running = true
            currentHost = parsedHost
            currentPort = parsedPort ?: configuredPort
            currentCred = accessCode.trim()
            activeJobId = null
            cameraSnapUrl = null

            val ok = pollOnce()
            discoverCamera()
            pollJob = scope.launch {
                while (isActive && running) {
                    delay(POLL_INTERVAL_MS)
                    if (!isActive || !running) break
                    pollOnce()
                }
            }
            ok
        }

    private fun baseUrl(): String =
        if (currentPort == 80) "http://$currentHost" else "http://$currentHost:$currentPort"

    private fun discoverCamera() {
        val cams = executeAuthed(http, "GET", baseUrl(), "/api/v1/cameras", currentCred) { body ->
            try { JSONObject(body) } catch (_: Exception) { null }
        } ?: return
        val list = cams.optJSONArray("camera_list") ?: return
        for (i in 0 until list.length()) {
            val cam = list.optJSONObject(i) ?: continue
            if (cam.optBoolean("connected", true)) {
                val id = cam.optJSONObject("config")?.optString("camera_id", "").orEmpty()
                cameraSnapUrl = if (id.isNotBlank()) {
                    "${baseUrl()}/api/v1/cameras/$id/snap"
                } else {
                    "${baseUrl()}/api/v1/cameras/snap"
                }
                return
            }
        }
    }

    private fun pollOnce(): Boolean {
        val statusJson = executeAuthed(http, "GET", baseUrl(), "/api/v1/status", currentCred) { body ->
            try { JSONObject(body) } catch (_: Exception) { null }
        }
        if (statusJson == null) {
            _status.value?.let { _status.value = it.copy(live = false) }
            return false
        }
        val jobId = statusJson.optJSONObject("job")?.let { if (it.has("id") && !it.isNull("id")) it.optInt("id") else null }
        activeJobId = jobId
        val jobJson = if (jobId != null) {
            executeAuthed(http, "GET", baseUrl(), "/api/v1/job", currentCred) { body ->
                try { JSONObject(body) } catch (_: Exception) { null }
            }
        } else {
            null
        }
        _status.value = mergePrusaLinkStatus(_status.value ?: PrintStatus(), statusJson, jobJson)
        return true
    }

    override fun pausePrint() {
        val id = activeJobId ?: return
        _status.value?.let { _status.value = it.copy(state = PrintJobState.PAUSING) }
        scope.launch {
            executeAuthed(http, "PUT", baseUrl(), "/api/v1/job/$id/pause", currentCred, "".toRequestBody(null)) {}
        }
    }

    override fun resumePrint() {
        val id = activeJobId ?: return
        _status.value?.let { _status.value = it.copy(state = PrintJobState.RESUMING) }
        scope.launch {
            executeAuthed(http, "PUT", baseUrl(), "/api/v1/job/$id/resume", currentCred, "".toRequestBody(null)) {}
        }
    }

    override fun stopPrint() {
        val id = activeJobId ?: return
        _status.value?.let { _status.value = it.copy(state = PrintJobState.STOPPING) }
        scope.launch {
            executeAuthed(http, "DELETE", baseUrl(), "/api/v1/job/$id", currentCred) {}
        }
    }

    override fun setTemperature(extruder: Int?, bed: Int?) {
        // PrusaLink v1 REST API does not expose remote heater control.
    }

    override fun setFanSpeed(target: String, speed: Int) {}

    override fun setPrintSpeed(mode: Int, percent: Int?) {}

    override fun setLight(on: Boolean) {}

    override fun setCamera(enable: Boolean) {}

    override fun shutdown() {
        running = false
        pollJob?.cancel()
        pollJob = null
        activeJobId = null
        _status.value = null
    }

    companion object {
        private const val TAG = "PrusaLinkMonitor"
        const val DEFAULT_PORT = 80
        private const val POLL_INTERVAL_MS = 2500L

        internal fun parseCredential(raw: String): Pair<String, String> {
            val trimmed = raw.trim()
            val colon = trimmed.indexOf(':')
            return if (colon > 0) {
                trimmed.substring(0, colon) to trimmed.substring(colon + 1)
            } else {
                "maker" to trimmed
            }
        }

        private fun <T> executeAuthed(
            client: OkHttpClient,
            method: String,
            base: String,
            path: String,
            credential: String,
            body: RequestBody? = null,
            extraHeaders: Map<String, String> = emptyMap(),
            onSuccess: (String) -> T?,
        ): T? {
            val (user, pass) = parseCredential(credential)
            fun buildReq(authHeader: String? = null, useApiKey: Boolean = false): Request =
                Request.Builder()
                    .url("$base$path")
                    .method(method, body)
                    .apply {
                        extraHeaders.forEach { (k, v) -> header(k, v) }
                        if (authHeader != null) {
                            header("Authorization", authHeader)
                        } else if (useApiKey && pass.isNotBlank()) {
                            header("X-Api-Key", pass)
                        }
                    }
                    .build()

            try {
                // First try without Digest (or with X-Api-Key when no user prefix was specified).
                val initial = client.newCall(buildReq(useApiKey = !credential.contains(':'))).execute()
                val resp: Response =
                    if (initial.code == 401 && pass.isNotBlank()) {
                        val wwwAuth = initial.header("WWW-Authenticate").orEmpty()
                        initial.close()
                        val digest = CameraStream.buildDigestAuthHeader(method, path, user, pass, wwwAuth)
                            ?: return null
                        client.newCall(buildReq(authHeader = digest)).execute()
                    } else {
                        initial
                    }
                resp.use { r ->
                    if (!r.isSuccessful) return null
                    return onSuccess(r.body?.string().orEmpty())
                }
            } catch (e: Exception) {
                Log.d(TAG, "PrusaLink $method $path failed: ${e.message}")
                return null
            }
        }

        fun mergePrusaLinkStatus(
            base: PrintStatus,
            statusJson: JSONObject,
            jobJson: JSONObject? = null,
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
            var reportedSpeed = base.reportedSpeedPercent
            var speedModeReported = base.speedModeReported

            statusJson.optJSONObject("printer")?.let { p ->
                val raw = p.optString("state", "").uppercase()
                val mapped = when (raw) {
                    "PRINTING", "BUSY" -> PrintJobState.PRINTING
                    "PAUSED" -> PrintJobState.PAUSED
                    "FINISHED" -> PrintJobState.COMPLETED
                    "STOPPED" -> PrintJobState.STOPPED
                    "ERROR", "ATTENTION" -> PrintJobState.ERROR
                    "IDLE", "READY" -> PrintJobState.IDLE
                    else -> null
                }
                if (mapped != null) state = LanPrintMonitor.latchState(mapped, state)
                if (p.has("temp_nozzle") && !p.isNull("temp_nozzle")) nozzleTemp = p.optDouble("temp_nozzle").toFloat()
                if (p.has("target_nozzle") && !p.isNull("target_nozzle")) nozzleTarget = p.optDouble("target_nozzle").toFloat()
                if (p.has("temp_bed") && !p.isNull("temp_bed")) bedTemp = p.optDouble("temp_bed").toFloat()
                if (p.has("target_bed") && !p.isNull("target_bed")) bedTarget = p.optDouble("target_bed").toFloat()
                if (p.has("speed") && !p.isNull("speed")) {
                    val spd = p.optInt("speed", 0)
                    if (spd > 0) {
                        reportedSpeed = spd
                        speedModeReported = true
                    }
                }
            }

            statusJson.optJSONObject("job")?.let { j ->
                if (j.has("progress") && !j.isNull("progress")) {
                    progress = j.optDouble("progress", progress.toDouble()).toInt().coerceIn(0, 100)
                }
                if (j.has("time_printing") && !j.isNull("time_printing")) {
                    elapsedSec = j.optInt("time_printing", elapsedSec).coerceAtLeast(0)
                }
                if (j.has("time_remaining") && !j.isNull("time_remaining")) {
                    remainingSec = j.optInt("time_remaining", 0).coerceAtLeast(0)
                }
            }

            jobJson?.optJSONObject("file")?.let { f ->
                val fn = f.optString("display_name", "").ifBlank { f.optString("name", "") }
                if (fn.isNotBlank()) filename = fn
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
                reportedSpeedPercent = reportedSpeed,
                speedModeReported = speedModeReported,
                live = true,
            )
        }

        suspend fun probe(
            rawHost: String,
            credential: String,
        ): CloudResult<LanPrintManager.DiscoveredPrinter> =
            withContext(Dispatchers.IO) {
                val (host, explicitPort) = LanPrintMonitorMoonraker.parseHostAndPort(rawHost)
                if (host.isBlank()) return@withContext CloudResult.Err(AppStrings.get(R.string.lan_err_enter_host))
                val port = explicitPort ?: DEFAULT_PORT
                val base = if (port == 80) "http://$host" else "http://$host:$port"
                val client = SharedHttpClient.base.newBuilder()
                    .connectTimeout(4, TimeUnit.SECONDS)
                    .readTimeout(5, TimeUnit.SECONDS)
                    .build()

                val info = executeAuthed(client, "GET", base, "/api/v1/info", credential) { body ->
                    try { JSONObject(body) } catch (_: Exception) { null }
                }
                val status = executeAuthed(client, "GET", base, "/api/v1/status", credential) { body ->
                    try { JSONObject(body) } catch (_: Exception) { null }
                }
                if (info == null && status == null) {
                    return@withContext CloudResult.Err(
                        AppStrings.get(R.string.lan_prusa_auth_failed, host, port),
                    )
                }
                val name = info?.optString("name", "").orEmpty().ifBlank { info?.optString("hostname", "").orEmpty() }
                val serial = info?.optString("serial", "").orEmpty().ifBlank { "prusalink:$host:$port" }
                val model = info?.optString("name", "").orEmpty().ifBlank { "PrusaLink" }
                CloudResult.Ok(
                    LanPrintManager.DiscoveredPrinter(
                        ip = host,
                        serial = serial,
                        model = model,
                        name = name.ifBlank { "PrusaLink ($host)" },
                        lanMode = true,
                        needsAccessCode = credential.isNotBlank(),
                        protocol = PrinterProtocol.PRUSALINK,
                        port = port,
                    ),
                )
            }

        suspend fun uploadAndPrint(
            printer: LanPrintManager.DiscoveredPrinter,
            gcode: File,
            credential: String,
            onStatus: (String) -> Unit,
        ): CloudResult<Unit> =
            withContext(Dispatchers.IO) {
                val port = if (printer.port in 1..65535) printer.port else DEFAULT_PORT
                val base = if (port == 80) "http://${printer.ip}" else "http://${printer.ip}:$port"
                val client = SharedHttpClient.base.newBuilder()
                    .connectTimeout(8, TimeUnit.SECONDS)
                    .writeTimeout(180, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .build()

                val storageObj = executeAuthed(client, "GET", base, "/api/v1/storage", credential) { body ->
                    try { JSONObject(body) } catch (_: Exception) { null }
                }
                var storagePath = "usb"
                storageObj?.optJSONArray("storage_list")?.let { list ->
                    for (i in 0 until list.length()) {
                        val s = list.optJSONObject(i) ?: continue
                        if (s.optBoolean("available", true) && !s.optBoolean("read_only", false)) {
                            val raw = s.optString("path", "").ifBlank { s.optString("name", "usb") }
                            storagePath = raw.trim('/')
                            break
                        }
                    }
                }

                // Prusa Buddy max path length ~100 chars; keep extension intact.
                val rawName = gcode.name
                val ext = Regex("""\.(bgcode|gcode|gco|g)$""", RegexOption.IGNORE_CASE).find(rawName)?.value ?: ".gcode"
                val safeName = if (rawName.length > 86) {
                    rawName.take(86 - ext.length).trimEnd(' ', '.', '_', '-') + ext
                } else {
                    rawName
                }
                val encodedStorage = URLEncoder.encode(storagePath, "UTF-8").replace("+", "%20")
                val encodedName = URLEncoder.encode(safeName, "UTF-8").replace("+", "%20")
                val putPath = "/api/v1/files/$encodedStorage/$encodedName"

                onStatus(AppStrings.get(R.string.lan_status_uploading_to, printer.name.ifBlank { printer.ip }))
                val (user, pass) = parseCredential(credential)
                // Probe /api/v1/status first to obtain a fresh Digest challenge before streaming the file body.
                var digestHeader: String? = null
                if (pass.isNotBlank()) {
                    try {
                        client.newCall(Request.Builder().url("$base/api/v1/status").get().build()).execute().use { r ->
                            if (r.code == 401) {
                                val www = r.header("WWW-Authenticate").orEmpty()
                                digestHeader = CameraStream.buildDigestAuthHeader("PUT", putPath, user, pass, www)
                            }
                        }
                    } catch (_: Exception) {}
                }

                val req = Request.Builder()
                    .url("$base$putPath")
                    .put(gcode.asRequestBody("application/octet-stream".toMediaType()))
                    .header("Print-After-Upload", "?1")
                    .header("Overwrite", "?1")
                    .apply {
                        if (digestHeader != null) {
                            header("Authorization", digestHeader!!)
                        } else if (pass.isNotBlank()) {
                            header("X-Api-Key", pass)
                        }
                    }
                    .build()

                try {
                    client.newCall(req).execute().use { resp ->
                        val text = resp.body?.string().orEmpty()
                        if (resp.code == 401 || resp.code == 403) {
                            return@withContext CloudResult.Err(AppStrings.get(R.string.lan_prusa_rejected))
                        }
                        if (!resp.isSuccessful) {
                            return@withContext CloudResult.Err(AppStrings.get(R.string.lan_err_upload_http, "PrusaLink", resp.code, text.take(120)))
                        }
                        CloudResult.Ok(Unit)
                    }
                } catch (e: Exception) {
                    CloudResult.Err(LanPrintManager.friendlyLanError(printer.ip, e.message ?: AppStrings.get(R.string.lan_err_upload_failed)))
                }
            }
    }
}
