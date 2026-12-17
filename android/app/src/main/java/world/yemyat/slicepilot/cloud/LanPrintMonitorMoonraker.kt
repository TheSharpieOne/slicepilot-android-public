package world.yemyat.slicepilot.cloud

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
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import world.yemyat.slicepilot.tracking.EventNotifier
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Live print monitor and control backend for OpenCentauri COSMOS and generic
 * Klipper/Moonraker printers over Moonraker's JSON-RPC WebSocket (`/websocket`).
 *
 * Verified against OpenCentauri/cosmos:
 *  - Moonraker listens on port 80 (standard Klipper setups typically use 7125).
 *  - `[exclude_object]` is enabled in Klipper, while Moonraker sets
 *    `enable_object_processing: False` (so the slicer embeds `EXCLUDE_OBJECT_*` tags).
 *  - Peripherals (`enclosed.cfg`): `[fan]`, `[fan_generic aux_fan]`,
 *    `[fan_generic case_fan]`, `[led case]` (white_pin), `[temperature_sensor chamber]`.
 *  - Camera: `uStreamer` MJPEG at `:8080/stream` (also advertised by `server.webcams.list`).
 */
class LanPrintMonitorMoonraker : PrintMonitor {

    /** Discovered Klipper object names for peripherals on the connected printer. */
    data class HardwareMapping(
        val auxFanObject: String? = "fan_generic aux_fan",
        val boxFanObject: String? = "fan_generic case_fan",
        val lightObject: String? = "led case",
        val chamberSensorObject: String? = "temperature_sensor chamber",
        val hasExcludeObject: Boolean = true,
        val hasBedMesh: Boolean = true,
        val lightIsRgbOnly: Boolean = false,
        val hasAfc: Boolean = false,
        val afcLaneObjects: List<String> = emptyList(),
    )

    private val http = SharedHttpClient.base.newBuilder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(6, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow<PrintStatus?>(null)
    override val status: StateFlow<PrintStatus?> = _status.asStateFlow()
    private val _filament = MutableStateFlow<FilamentInfo?>(null)
    val filament: StateFlow<FilamentInfo?> = _filament.asStateFlow()
    private val afcLaneStates = ConcurrentHashMap<String, JSONObject>()
    @Volatile private var afcCurrentLoad: String? = null

    private val reqSeq = AtomicInteger(1)
    private val pendingRpc = ConcurrentHashMap<Int, String>()

    private var ws: WebSocket? = null
    private var reconnectJob: Job? = null
    private var snapmakerWakeJob: Job? = null
    @Volatile private var running = false
    @Volatile private var configuredPort: Int = DEFAULT_PORT
    @Volatile private var currentHost: String = ""
    @Volatile private var currentPort: Int = DEFAULT_PORT
    @Volatile private var currentApiKey: String = ""
    @Volatile private var hw: HardwareMapping = HardwareMapping()
    @Volatile private var isSnapmakerU1: Boolean = false
    @Volatile private var snapmakerWakeSupported: Boolean? = null
    @Volatile private var lastWebcams: JSONArray? = null
    @Volatile private var webcamsReceived: Boolean = false
    @Volatile private var objectsListReceived: Boolean = false
    @Volatile private var cameraReadyDeferred: CompletableDeferred<Unit> = CompletableDeferred()
    @Volatile private var cameraPlan: CameraPlan? = null
    @Volatile private var webcamService: String = ""
    @Volatile private var webcamSource: String = "default_fallback"
    @Volatile private var webcamCount: Int = -1
    @Volatile private var metadataFilename: String = ""
    @Volatile private var metadataLayers: Int = 0
    @Volatile private var metadataDurationSec: Int = 0
    @Volatile private var levelingInFlight: Boolean = false

    override val supportsExcludeObject: Boolean get() = hw.hasExcludeObject
    override val supportsBedLeveling: Boolean get() = hw.hasBedMesh
    val hasAfc: Boolean get() = hw.hasAfc
    override val cameraNeedsArm: Boolean
        get() = snapmakerWakeSupported != false && (isSnapmakerU1 || cameraPlan?.needsSnapmakerWake == true)
    override val cameraWarmupMs: Long get() = 0L

    fun configurePort(port: Int) {
        configuredPort = if (port in 1..65535) port else DEFAULT_PORT
    }

    private fun effectiveCameraPlan(ip: String): CameraPlan {
        cameraPlan?.let { return it }
        val (host, explicitPort) = parseHostAndPort(ip)
        val cleanHost = host.ifBlank { currentHost }
        val port = explicitPort ?: currentPort
        return buildCameraPlan(cleanHost, port, lastWebcams, isSnapmakerU1)
    }

    override fun cameraStreamUrl(ip: String): String {
        val plan = effectiveCameraPlan(ip)
        plan.streamUrls.firstOrNull()?.let { return it }
        plan.snapshotUrls.firstOrNull()?.let { return it }
        val (host, _) = parseHostAndPort(ip)
        val cleanHost = host.ifBlank { currentHost }
        return "http://$cleanHost:8080/stream"
    }

    override fun cameraFallbackUrls(ip: String): List<String> {
        val plan = effectiveCameraPlan(ip)
        return if (plan.streamUrls.size > 1) plan.streamUrls.drop(1) else emptyList()
    }

    override fun cameraStreamUrls(ip: String): List<String> = effectiveCameraPlan(ip).streamUrls

    override fun cameraSnapshotUrl(ip: String): String? = effectiveCameraPlan(ip).snapshotUrls.firstOrNull()

    override fun cameraSnapshotUrls(ip: String): List<String> = effectiveCameraPlan(ip).snapshotUrls

    override fun cameraApiKey(): String = currentApiKey

    override suspend fun awaitCameraReady(timeoutMs: Long) {
        if (webcamsReceived && objectsListReceived) return
        withTimeoutOrNull(timeoutMs) { cameraReadyDeferred.await() }
    }

    override fun prepareCameraEndpoint(url: String) {
        if (snapmakerWakeSupported == false) return
        if (isSnapmakerMonitorUrl(url) || isSnapmakerU1 || cameraPlan?.needsSnapmakerWake == true) {
            startSnapmakerWakeKeepalive()
        }
    }

    override fun onCameraStale(url: String) {
        if (snapmakerWakeSupported == false) return
        if (isSnapmakerMonitorUrl(url) || isSnapmakerU1 || cameraPlan?.needsSnapmakerWake == true) {
            sendSnapmakerWakeOnce()
        }
    }

    override fun onCameraStopped() {
        snapmakerWakeJob?.cancel()
        snapmakerWakeJob = null
    }

    override fun cameraDiagnostics(): Map<String, Any> =
        buildMap {
            put("webcam_source", webcamSource)
            if (webcamService.isNotBlank()) put("webcam_service", webcamService)
            if (webcamCount >= 0) put("webcam_count", webcamCount)
            put("moonraker_port", currentPort)
            if (isSnapmakerU1) put("snapmaker_u1", true)
            snapmakerWakeSupported?.let { put("snapmaker_wake_ok", it) }
        }

    override suspend fun start(ip: String, serial: String, accessCode: String): Boolean =
        withContext(Dispatchers.IO) {
            val (parsedHost, parsedPort) = parseHostAndPort(ip)
            if (parsedHost.isBlank()) return@withContext false
            running = true
            currentHost = parsedHost
            currentPort = parsedPort ?: configuredPort
            currentApiKey = accessCode.trim()
            isSnapmakerU1 = false
            snapmakerWakeSupported = null
            lastWebcams = null
            webcamsReceived = false
            objectsListReceived = false
            cameraReadyDeferred = CompletableDeferred()
            cameraPlan = null
            snapmakerWakeJob?.cancel()
            snapmakerWakeJob = null
            metadataFilename = ""
            metadataLayers = 0
            metadataDurationSec = 0
            pendingRpc.clear()

            connectOnce(currentHost, currentPort, currentApiKey)
        }

    private suspend fun connectOnce(host: String, port: Int, apiKey: String): Boolean {
        val opened = CompletableDeferred<Boolean>()
        var connected = false
        val wsUrl = "ws://$host:$port/websocket"
        val reqBuilder = Request.Builder().url(wsUrl)
        if (apiKey.isNotBlank()) {
            reqBuilder.header("X-Api-Key", apiKey)
        }
        try {
            ws?.close(1000, null)
        } catch (_: Exception) {}

        ws = http.newWebSocket(
            reqBuilder.build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    Log.i(TAG, "Moonraker ws connected to $host:$port")
                    connected = true
                    EventNotifier.trackEvent(
                        "lan_moonraker_monitor_connected",
                        mapOf("port" to port),
                    )
                    opened.complete(true)
                    sendRpc("printer.objects.list", JSONObject(), "objects_list")
                    sendRpc("server.webcams.list", JSONObject(), "webcams")
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleFrame(text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (running && connected) {
                        connected = false
                        scheduleReconnect()
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!opened.isCompleted) opened.complete(false)
                    if (running) Log.d(TAG, "Moonraker ws failure ($host:$port): ${t.message}")
                    if (running && connected) {
                        connected = false
                        val isRoutineDrop =
                            t is java.io.EOFException ||
                                t is java.net.SocketException ||
                                t is java.net.SocketTimeoutException
                        if (isRoutineDrop) {
                            EventNotifier.trackEvent(
                                "lan_moonraker_ws_reconnecting",
                                mapOf("port" to port, "reason" to t.javaClass.simpleName),
                            )
                        } else {
                            EventNotifier.trackError("lan_moonraker_ws_lost", t, mapOf("port" to port))
                        }
                        scheduleReconnect()
                    }
                }
            },
        )
        val ok = withTimeoutOrNull(8_000) { opened.await() } ?: false
        if (!ok) {
            EventNotifier.trackError(
                "lan_moonraker_monitor_connect_failed",
                null,
                mapOf("port" to port),
            )
            try { ws?.close(1000, null) } catch (_: Exception) {}
            ws = null
        }
        return ok
    }

    private fun scheduleReconnect() {
        if (!running || reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            val backoffs = longArrayOf(2000, 4000, 8000, 12000)
            var attempt = 0
            while (isActive && running) {
                delay(backoffs[minOf(attempt, backoffs.lastIndex)])
                if (!running) break
                val ok = connectOnce(currentHost, currentPort, currentApiKey)
                if (ok) break
                attempt++
            }
        }
    }

    private fun sendRpc(method: String, params: JSONObject? = null, tag: String? = null): Int {
        val socket = ws ?: return -1
        val id = reqSeq.getAndIncrement()
        if (tag != null) pendingRpc[id] = tag
        val msg = JSONObject()
            .put("jsonrpc", "2.0")
            .put("method", method)
            .put("id", id)
        if (params != null && params.length() > 0) {
            msg.put("params", params)
        }
        try {
            socket.send(msg.toString())
        } catch (e: Exception) {
            pendingRpc.remove(id)
            Log.d(TAG, "Moonraker send $method failed: ${e.message}")
        }
        return id
    }

    private fun handleFrame(text: String) {
        val json = try { JSONObject(text) } catch (_: Exception) { return }

        // Server-initiated notification
        val method = json.optString("method", "")
        if (method.isNotEmpty()) {
            when (method) {
                "notify_status_update" -> {
                    val delta = json.optJSONArray("params")?.optJSONObject(0) ?: return
                    applyStatusDelta(delta)
                }

                "notify_klippy_ready" -> {
                    sendRpc("printer.objects.list", JSONObject(), "objects_list")
                }

                "notify_klippy_shutdown", "notify_klippy_disconnected" -> {
                    levelingInFlight = false
                    _status.value?.let { cur ->
                        val nextState = if (cur.state.isInProgress) PrintJobState.ERROR else cur.state
                        _status.value = cur.copy(state = nextState, isLeveling = false)
                    }
                }
            }
            return
        }

        // Response to one of our RPC requests
        val id = json.optInt("id", -1)
        val tag = if (id >= 0) pendingRpc.remove(id) else null
        if (tag == "bed_level") {
            levelingInFlight = false
            _status.value?.let { _status.value = it.copy(isLeveling = false) }
            return
        }
        if (tag == "camera_wake") {
            val hasError = json.has("error") && !json.isNull("error")
            if (hasError) {
                snapmakerWakeSupported = false
                snapmakerWakeJob?.cancel()
                snapmakerWakeJob = null
            } else {
                snapmakerWakeSupported = true
            }
            return
        }
        val result = json.optJSONObject("result")
        if (result == null) {
            if (tag == "webcams") {
                webcamsReceived = true
                rebuildCameraPlan()
                maybeCompleteCameraReady()
            } else if (tag == "objects_list") {
                objectsListReceived = true
                maybeCompleteCameraReady()
            }
            return
        }

        when (tag) {
            "objects_list" -> {
                val arr = result.optJSONArray("objects")
                val names = mutableListOf<String>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        arr.optString(i, "").takeIf { it.isNotBlank() }?.let { names.add(it) }
                    }
                }
                hw = discoverHardwareMapping(names)
                isSnapmakerU1 = isSnapmakerU1Objects(names)
                objectsListReceived = true
                if (webcamsReceived || isSnapmakerU1) {
                    rebuildCameraPlan()
                }
                maybeCompleteCameraReady()
                subscribeObjects(hw)
            }

            "subscribe", "exclude_query" -> {
                result.optJSONObject("status")?.let { applyStatusDelta(it) }
            }

            "webcams" -> {
                val cams = result.optJSONArray("webcams")
                lastWebcams = cams
                webcamCount = cams?.length() ?: 0
                webcamsReceived = true
                rebuildCameraPlan()
                maybeCompleteCameraReady()
                val picked = selectPreferredWebcamSelection(cams)
                val plan = cameraPlan
                if (picked != null) {
                    webcamService = picked.service
                    webcamSource = "moonraker_list"
                    EventNotifier.trackEvent(
                        "moonraker_webcam_discovered",
                        mapOf(
                            "count" to webcamCount,
                            "service" to picked.service,
                            "mjpeg_compatible" to isMjpegService(picked.service),
                            "has_snapshot" to (plan?.snapshotUrls?.isNotEmpty() == true),
                            "endpoint" to CameraStream.sanitizeEndpoint(
                                plan?.streamUrls?.firstOrNull() ?: plan?.snapshotUrls?.firstOrNull().orEmpty(),
                            ),
                        ),
                    )
                } else {
                    webcamService = ""
                    webcamSource =
                        when {
                            isSnapmakerU1 -> "snapmaker_monitor"
                            webcamCount == 0 -> "none_configured"
                            else -> "disabled_or_missing_url"
                        }
                    EventNotifier.trackEvent(
                        "moonraker_webcam_discovered",
                        mapOf("count" to webcamCount, "source" to webcamSource),
                    )
                }
            }

            "metadata" -> {
                val layers = result.optInt("layer_count", 0)
                val est = result.optDouble("estimated_time", 0.0).toInt()
                if (layers > 0) metadataLayers = layers
                if (est > 0) metadataDurationSec = est
                // Re-apply metadata to current status so totalLayer / remainingSec update immediately.
                _status.value?.let { cur ->
                    val updatedLayers = if (cur.totalLayer <= 0 && metadataLayers > 0) metadataLayers else cur.totalLayer
                    val updatedRemaining =
                        cur.remainingSec ?: computeRemainingSec(cur.progress, cur.elapsedSec, metadataDurationSec)
                    if (updatedLayers != cur.totalLayer || updatedRemaining != cur.remainingSec) {
                        _status.value = cur.copy(totalLayer = updatedLayers, remainingSec = updatedRemaining)
                    }
                }
            }
        }
    }

    private fun subscribeObjects(mapping: HardwareMapping) {
        val objects = JSONObject()
            .put("print_stats", JSONObject.NULL)
            .put("virtual_sdcard", JSONObject.NULL)
            .put("display_status", JSONObject.NULL)
            .put("extruder", JSONArray(listOf("temperature", "target")))
            .put("heater_bed", JSONArray(listOf("temperature", "target")))
            .put("fan", JSONArray(listOf("speed")))
            .put("gcode_move", JSONArray(listOf("speed_factor")))
        if (mapping.hasExcludeObject) {
            objects.put("exclude_object", JSONObject.NULL)
        }
        mapping.auxFanObject?.let { objects.put(it, JSONArray(listOf("speed"))) }
        mapping.boxFanObject?.let { objects.put(it, JSONArray(listOf("speed"))) }
        mapping.chamberSensorObject?.let { objects.put(it, JSONArray(listOf("temperature"))) }
        mapping.lightObject?.let { light ->
            val fields = if (light.startsWith("led ")) listOf("color_data") else listOf("value")
            objects.put(light, JSONArray(fields))
        }
        if (mapping.hasAfc) {
            objects.put("AFC", JSONObject.NULL)
            for (laneObj in mapping.afcLaneObjects) {
                objects.put(laneObj, JSONObject.NULL)
            }
        }
        if (isSnapmakerU1) {
            objects.put("print_task_config", JSONObject.NULL)
        }
        sendRpc("printer.objects.subscribe", JSONObject().put("objects", objects), "subscribe")
    }

    private fun applyStatusDelta(delta: JSONObject) {
        // Detect RGB-only LEDs from color_data so setLight sends the right channels.
        hw.lightObject?.takeIf { it.startsWith("led ") }?.let { ledKey ->
            delta.optJSONObject(ledKey)?.optJSONArray("color_data")?.optJSONArray(0)?.let { pixel ->
                if (pixel.length() >= 4) {
                    val rgbSum = pixel.optDouble(0, 0.0) + pixel.optDouble(1, 0.0) + pixel.optDouble(2, 0.0)
                    val white = pixel.optDouble(3, 0.0)
                    if (rgbSum > 0.01 && white <= 0.01 && !hw.lightIsRgbOnly) {
                        hw = hw.copy(lightIsRgbOnly = true)
                    }
                }
            }
        }

        if (hw.hasAfc) {
            updateAfcFilamentDelta(delta)
        } else if (isSnapmakerU1) {
            parseSnapmakerU1Filament(delta)?.let { _filament.value = it }
        }

        val next = mergeMoonrakerStatus(
            base = _status.value ?: PrintStatus(),
            statusObj = delta,
            hw = hw,
            metadataLayers = metadataLayers,
            metadataDurationSec = metadataDurationSec,
        ).copy(isLeveling = levelingInFlight)
        _status.value = next

        val fn = next.filename
        if (fn.isNotBlank() && fn != metadataFilename) {
            metadataFilename = fn
            metadataLayers = 0
            metadataDurationSec = 0
            sendRpc("server.files.metadata", JSONObject().put("filename", fn), "metadata")
        } else if (fn.isBlank() && metadataFilename.isNotEmpty()) {
            metadataFilename = ""
            metadataLayers = 0
            metadataDurationSec = 0
        }
    }

    override fun pausePrint() {
        _status.value?.let { _status.value = it.copy(state = PrintJobState.PAUSING) }
        sendRpc("printer.print.pause")
    }

    override fun resumePrint() {
        _status.value?.let { _status.value = it.copy(state = PrintJobState.RESUMING) }
        sendRpc("printer.print.resume")
    }

    override fun stopPrint() {
        _status.value?.let { _status.value = it.copy(state = PrintJobState.STOPPING) }
        sendRpc("printer.print.cancel")
    }

    override fun setTemperature(extruder: Int?, bed: Int?) {
        val lines = mutableListOf<String>()
        if (extruder != null) lines.add("M104 S${extruder.coerceAtLeast(0)}")
        if (bed != null) lines.add("M140 S${bed.coerceAtLeast(0)}")
        if (lines.isEmpty()) return
        sendGcode(lines.joinToString("\n"))
    }

    override fun setFanSpeed(target: String, speed: Int) {
        val clamped = speed.coerceIn(0, 255)
        val gcode = when (target) {
            "fan" -> "M106 S$clamped"
            "aux_fan" -> {
                val fanName = hw.auxFanObject?.removePrefix("fan_generic ") ?: return
                "SET_FAN_SPEED FAN=$fanName SPEED=${String.format(Locale.US, "%.2f", clamped / 255.0)}"
            }

            "box_fan" -> {
                val fanName = hw.boxFanObject?.removePrefix("fan_generic ") ?: return
                "SET_FAN_SPEED FAN=$fanName SPEED=${String.format(Locale.US, "%.2f", clamped / 255.0)}"
            }

            else -> return
        }
        sendGcode(gcode)
    }

    /** Klipper `M220 S<percent>` live speed factor override (`10..300%`). */
    override fun setPrintSpeed(mode: Int, percent: Int?) {
        val pct =
            (percent ?: MOONRAKER_SPEED_PRESETS[mode.coerceIn(0, 3)])
                .coerceIn(MOONRAKER_SPEED_MIN_PCT, MOONRAKER_SPEED_MAX_PCT)
        sendGcode("M220 S$pct")
    }

    override fun setLight(on: Boolean) {
        val light = hw.lightObject ?: return
        val v = if (on) 1 else 0
        val gcode = when {
            light.startsWith("led ") -> {
                val name = light.removePrefix("led ")
                if (hw.lightIsRgbOnly) {
                    "SET_LED LED=$name RED=$v GREEN=$v BLUE=$v"
                } else {
                    "SET_LED LED=$name WHITE=$v"
                }
            }

            light.startsWith("output_pin ") -> {
                val name = light.removePrefix("output_pin ")
                "SET_PIN PIN=$name VALUE=$v"
            }

            else -> return
        }
        sendGcode(gcode)
    }

    private fun rebuildCameraPlan() {
        if (currentHost.isBlank()) return
        cameraPlan = buildCameraPlan(currentHost, currentPort, lastWebcams, isSnapmakerU1)
    }

    private fun maybeCompleteCameraReady() {
        if (webcamsReceived && objectsListReceived && !cameraReadyDeferred.isCompleted) {
            cameraReadyDeferred.complete(Unit)
        }
    }

    private fun sendSnapmakerWakeOnce() {
        if (!running || snapmakerWakeSupported == false) return
        sendRpc(
            "camera.start_monitor",
            JSONObject().put("domain", "lan").put("interval", 0),
            "camera_wake",
        )
    }

    private fun startSnapmakerWakeKeepalive() {
        if (!running || snapmakerWakeSupported == false) return
        if (snapmakerWakeJob?.isActive == true) return
        sendSnapmakerWakeOnce()
        snapmakerWakeJob = scope.launch {
            while (isActive && running && snapmakerWakeSupported != false) {
                delay(SNAPMAKER_WAKE_INTERVAL_MS)
                if (!isActive || !running || snapmakerWakeSupported == false) break
                sendSnapmakerWakeOnce()
            }
        }
    }

    override fun setCamera(enable: Boolean) {
        if (enable) {
            if (snapmakerWakeSupported != false && (isSnapmakerU1 || cameraPlan?.needsSnapmakerWake == true)) {
                startSnapmakerWakeKeepalive()
            }
        } else {
            onCameraStopped()
        }
    }

    override fun excludeObject(name: String) {
        val gcode = buildExcludeObjectGcode(name) ?: return
        EventNotifier.trackEvent("moonraker_exclude_object", mapOf("object" to name))
        sendGcode(gcode)
        // Follow up with a targeted query so UI updates even if Moonraker coalesces deltas.
        scope.launch {
            delay(350)
            if (running) {
                sendRpc(
                    "printer.objects.query",
                    JSONObject().put("objects", JSONObject().put("exclude_object", JSONObject.NULL)),
                    "exclude_query",
                )
            }
        }
    }

    override fun levelBed() {
        if (!hw.hasBedMesh || levelingInFlight) return
        levelingInFlight = true
        _status.value?.let { _status.value = it.copy(isLeveling = true) }
        EventNotifier.trackEvent("moonraker_bed_level_started", emptyMap())
        sendRpc(
            "printer.gcode.script",
            JSONObject().put("script", BED_LEVEL_GCODE),
            tag = "bed_level",
        )
    }

    private fun sendGcode(script: String) {
        sendRpc("printer.gcode.script", JSONObject().put("script", script))
    }

    private fun updateAfcFilamentDelta(delta: JSONObject) {
        var changed = false
        delta.optJSONObject("AFC")?.let { afcObj ->
            if (afcObj.has("current_load")) {
                afcCurrentLoad = afcObj.optString("current_load", "").takeIf { it.isNotBlank() && it != "null" }
                changed = true
            }
        }
        for (laneKey in hw.afcLaneObjects) {
            val laneDelta = delta.optJSONObject(laneKey) ?: continue
            val merged = afcLaneStates[laneKey]?.let { JSONObject(it.toString()) } ?: JSONObject()
            val keys = laneDelta.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                merged.put(k, laneDelta.get(k))
            }
            afcLaneStates[laneKey] = merged
            changed = true
        }
        if (!changed) return
        val combined = JSONObject()
        afcCurrentLoad?.let { combined.put("AFC", JSONObject().put("current_load", it)) }
        for (laneKey in hw.afcLaneObjects) {
            afcLaneStates[laneKey]?.let { combined.put(laneKey, it) }
        }
        parseAfcFilament(combined, hw.afcLaneObjects)?.let { info ->
            _filament.value = info
        }
    }

    override fun shutdown() {
        running = false
        levelingInFlight = false
        reconnectJob?.cancel()
        reconnectJob = null
        snapmakerWakeJob?.cancel()
        snapmakerWakeJob = null
        if (!cameraReadyDeferred.isCompleted) cameraReadyDeferred.complete(Unit)
        pendingRpc.clear()
        afcLaneStates.clear()
        afcCurrentLoad = null
        try { ws?.close(1000, null) } catch (_: Exception) {}
        ws = null
        _status.value = null
        _filament.value = null
    }

    companion object {
        const val TAG = "MoonrakerMonitor"
        const val DEFAULT_PORT = 80
        const val STANDARD_MOONRAKER_PORT = 7125
        const val BED_LEVEL_GCODE = "G28\nBED_MESH_CALIBRATE"
        const val MOONRAKER_SPEED_MIN_PCT = 10
        const val MOONRAKER_SPEED_MAX_PCT = 300
        val MOONRAKER_SPEED_PRESETS = intArrayOf(50, 100, 150, 200)
        const val SNAPMAKER_MONITOR_PATH = "/server/files/camera/monitor.jpg"
        private const val SNAPMAKER_WAKE_INTERVAL_MS = 8_000L

        /**
         * Parse a user-entered host/IP string such as `"192.168.1.42"`, `"192.168.1.42:7125"`,
         * `"http://cosmos.local:80/"` into `(host, explicitPort?)`.
         */
        fun parseHostAndPort(raw: String): Pair<String, Int?> {
            var s = raw.trim()
            if (s.isEmpty()) return "" to null
            s = s.removePrefix("http://").removePrefix("https://").removePrefix("ws://").removePrefix("wss://")
            val slash = s.indexOf('/')
            if (slash >= 0) s = s.substring(0, slash)
            val colon = s.lastIndexOf(':')
            if (colon > 0 && s.indexOf(':') == colon) {
                val host = s.substring(0, colon).trim()
                val port = s.substring(colon + 1).trim().toIntOrNull()?.takeIf { it in 1..65535 }
                return host to port
            }
            return s.trim() to null
        }

        /** True when a Moonraker webcam `service` value serves MJPEG frames [CameraStream] can decode. */
        fun isMjpegService(service: String): Boolean {
            val s = service.lowercase()
            return s.isBlank() || s.contains("mjpeg") || s.contains("uv4l") || s.contains("ipstream")
        }

        data class WebcamSelection(
            val streamUrl: String,
            val service: String,
            val snapshotUrl: String? = null,
        )

        /**
         * Pick the best enabled webcam from Moonraker's `server.webcams.list` array,
         * preferring MJPEG-compatible streams over WebRTC/HLS when multiple are configured,
         * and retaining `snapshot_url` for single-frame JPEG fallback when only WebRTC/HLS exists.
         */
        fun selectPreferredWebcamSelection(cams: JSONArray?): WebcamSelection? {
            if (cams == null) return null
            var fallback: WebcamSelection? = null
            for (i in 0 until cams.length()) {
                val cam = cams.optJSONObject(i) ?: continue
                if (!cam.optBoolean("enabled", true)) continue
                val raw = cam.optString("stream_url", "").trim()
                val snapshot = cam.optString("snapshot_url", "").trim().takeIf { it.isNotBlank() }
                if (raw.isBlank() && snapshot == null) continue
                val service = cam.optString("service", "").trim()
                val selection = WebcamSelection(raw.ifBlank { snapshot!! }, service, snapshot)
                if (raw.isNotBlank() && isMjpegService(service)) return selection
                if (fallback == null || (fallback.snapshotUrl == null && snapshot != null)) {
                    fallback = selection
                }
            }
            return fallback
        }

        /**
         * Pick the best enabled webcam from Moonraker's `server.webcams.list` array,
         * preferring MJPEG-compatible streams over WebRTC/HLS when multiple are configured.
         * Returns `(rawStreamUrl, service)` or null if none are enabled with a stream URL.
         */
        fun selectPreferredWebcam(cams: JSONArray?): Pair<String, String>? =
            selectPreferredWebcamSelection(cams)?.let { it.streamUrl to it.service }

        data class CameraPlan(
            val streamUrls: List<String>,
            val snapshotUrls: List<String>,
            val needsSnapmakerWake: Boolean = false,
        )

        /**
         * Detect Snapmaker U1 Klipper firmware from its distinctive Klipper object names
         * (stock firmware exposes `camera.start_monitor` + `/server/files/camera/monitor.jpg`).
         */
        fun isSnapmakerU1Objects(objects: List<String>): Boolean {
            val set = objects.toSet()
            return "print_task_config" in set ||
                "machine_state_manager" in set ||
                "filament_feed left" in set ||
                "filament_feed right" in set ||
                "led cavity_led" in set
        }

        /** True when a URL points to a single-frame JPEG snapshot rather than a continuous MJPEG stream. */
        fun isSnapshotLikeUrl(url: String): Boolean {
            val trimmed = url.trim()
            if (trimmed.isEmpty()) return false
            val qIdx = trimmed.indexOf('?')
            val path = (if (qIdx >= 0) trimmed.substring(0, qIdx) else trimmed).lowercase().trimEnd('/')
            val query = if (qIdx >= 0) trimmed.substring(qIdx + 1).lowercase() else ""
            return path.endsWith(".jpg") ||
                path.endsWith(".jpeg") ||
                path.endsWith("/snapshot") ||
                query.contains("action=snapshot")
        }

        /** True when a URL targets Snapmaker U1 stock firmware's `monitor.jpg` endpoint. */
        fun isSnapmakerMonitorUrl(url: String): Boolean =
            url.lowercase().contains(SNAPMAKER_MONITOR_PATH)

        /**
         * Rewrite loopback hosts (`localhost`, `127.0.0.1`, `::1`, `0.0.0.0`) inside an absolute
         * Moonraker webcam URL to the printer's actual LAN [host] so the mobile device can reach it.
         */
        fun rewriteLoopbackHost(url: String, host: String): String {
            val cleanHost = host.trim()
            if (cleanHost.isEmpty()) return url
            val parsed = try { java.net.URI(url) } catch (_: Exception) { return url }
            val urlHost = parsed.host?.lowercase()?.trim('[', ']') ?: return url
            if (urlHost != "localhost" && urlHost != "127.0.0.1" && urlHost != "::1" && urlHost != "0.0.0.0") {
                return url
            }
            val scheme = parsed.scheme ?: "http"
            val portPart = if (parsed.port > 0) ":${parsed.port}" else ""
            val pathPart = parsed.rawPath.orEmpty()
            val queryPart = if (!parsed.rawQuery.isNullOrEmpty()) "?${parsed.rawQuery}" else ""
            return "$scheme://$cleanHost$portPart$pathPart$queryPart"
        }

        /**
         * Derive sibling MJPEG stream URLs for non-MJPEG webcams like crowsnest/camera-streamer
         * or Snapmaker U1 Extended Firmware (`paxx12/v4l2-mpp`):
         * `http://host/webcam/webrtc` → `/webcam/stream`, `/webcam/stream.mjpg`, `/webcam/?action=stream`.
         */
        fun deriveMjpegSiblingUrls(resolvedUrl: String): List<String> {
            val clean = resolvedUrl.trim().trimEnd('/')
            val lower = clean.lowercase()
            val out = LinkedHashSet<String>()
            for (suffix in listOf("/webrtc", "/player", "/hls", "/stream.m3u8")) {
                if (lower.endsWith(suffix)) {
                    val base = clean.substring(0, clean.length - suffix.length)
                    out.add("$base/stream")
                    out.add("$base/stream.mjpg")
                    out.add("$base/?action=stream")
                    break
                }
            }
            // Snapmaker U1 Extended Firmware (`paxx12/v4l2-mpp`) and mjpg-streamer variants:
            // if a webcam advertises `.../snapshot.jpg`, try sibling `.../stream.mjpg` first.
            for (suffix in listOf("/snapshot.jpg", "/snapshot.jpeg", "/snapshot")) {
                if (lower.endsWith(suffix)) {
                    val base = clean.substring(0, clean.length - suffix.length)
                    out.add("$base/stream.mjpg")
                    out.add("$base/stream")
                    break
                }
            }
            return out.toList()
        }

        /**
         * Resolve a Moonraker webcam URL to one or more candidate HTTP URLs in preference order:
         *  - Rewrites `localhost`/`127.0.0.1` to [host].
         *  - Supports COSMOS `:8080/stream` relative-port syntax.
         *  - For leading-`/` paths when Moonraker is on a non-80 port (e.g. `:7125`):
         *    - `/server/...` prefers `:$moonrakerPort` first (Moonraker file server), then port 80.
         *    - `/webcam...` (nginx reverse-proxy paths) prefers port 80 first, then `:$moonrakerPort`.
         */
        fun resolveWebcamUrls(host: String, moonrakerPort: Int, rawUrl: String?): List<String> {
            val clean = rawUrl?.trim().orEmpty()
            if (clean.isEmpty()) return listOf("http://$host:8080/stream")
            if (clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true)) {
                return listOf(rewriteLoopbackHost(clean, host))
            }
            if (clean.startsWith(":")) return listOf("http://$host$clean")
            val path = if (clean.startsWith("/")) clean else "/$clean"
            if (moonrakerPort == 80 || moonrakerPort !in 1..65535) {
                return listOf("http://$host$path")
            }
            return if (path.startsWith("/server/", ignoreCase = true)) {
                listOf("http://$host:$moonrakerPort$path", "http://$host$path")
            } else {
                listOf("http://$host$path", "http://$host:$moonrakerPort$path")
            }
        }

        /** Resolve a Moonraker webcam `stream_url` (which COSMOS sets to `:8080/stream`) to a full HTTP URL. */
        fun resolveWebcamUrl(host: String, moonrakerPort: Int, rawUrl: String?): String =
            resolveWebcamUrls(host, moonrakerPort, rawUrl).first()

        /**
         * Build the ordered list of MJPEG stream candidates and JPEG snapshot fallback candidates
         * for a Moonraker printer (OpenCentauri COSMOS, generic Klipper/Mainsail/Fluidd, and
         * Snapmaker U1 on both stock firmware and paxx12 Extended Firmware).
         */
        fun buildCameraPlan(
            host: String,
            moonrakerPort: Int,
            cams: JSONArray?,
            isSnapmakerU1: Boolean = false,
        ): CameraPlan {
            val cleanHost = host.trim()
            val streams = LinkedHashSet<String>()
            val snapshots = LinkedHashSet<String>()
            val picked = selectPreferredWebcamSelection(cams)
            val snapmakerMonitorUrls = resolveWebcamUrls(cleanHost, moonrakerPort, SNAPMAKER_MONITOR_PATH)
            var needsWake = isSnapmakerU1

            if (picked != null) {
                val streamResolved = resolveWebcamUrls(cleanHost, moonrakerPort, picked.streamUrl)
                val snapshotResolved =
                    picked.snapshotUrl
                        ?.takeIf { it.isNotBlank() }
                        ?.let { resolveWebcamUrls(cleanHost, moonrakerPort, it) }
                        .orEmpty()

                val streamIsSnapshot = streamResolved.all { isSnapshotLikeUrl(it) }
                if (streamIsSnapshot) {
                    if (isSnapmakerU1) {
                        for (url in streamResolved) {
                            if (!isSnapmakerMonitorUrl(url)) {
                                streams.addAll(deriveMjpegSiblingUrls(url))
                            }
                        }
                    }
                    snapshots.addAll(streamResolved)
                } else if (isMjpegService(picked.service)) {
                    streams.addAll(streamResolved)
                } else {
                    for (url in streamResolved) {
                        streams.addAll(deriveMjpegSiblingUrls(url))
                    }
                    streams.addAll(streamResolved)
                }
                if (isSnapmakerU1 || !streamIsSnapshot) {
                    for (url in snapshotResolved) {
                        if (!isSnapmakerMonitorUrl(url)) {
                            streams.addAll(deriveMjpegSiblingUrls(url))
                        }
                    }
                }
                snapshots.addAll(snapshotResolved)
                if (streamResolved.any { isSnapmakerMonitorUrl(it) } ||
                    snapshotResolved.any { isSnapmakerMonitorUrl(it) }
                ) {
                    needsWake = true
                }
                if (isSnapmakerU1) {
                    snapshots.addAll(snapmakerMonitorUrls)
                }
            } else if (isSnapmakerU1) {
                streams.add("http://$cleanHost/webcam/stream.mjpg")
                streams.add("http://$cleanHost/webcam/?action=stream")
                streams.add("http://$cleanHost/webcam/stream")
                streams.add("http://$cleanHost:8080/stream")
                snapshots.addAll(snapmakerMonitorUrls)
                snapshots.add("http://$cleanHost/webcam/snapshot.jpg")
                needsWake = true
            } else {
                streams.add("http://$cleanHost:8080/stream")
                streams.add("http://$cleanHost/webcam/?action=stream")
                streams.add("http://$cleanHost/webcam/stream")
                streams.add("http://$cleanHost/webcam/stream.mjpg")
                streams.add("http://$cleanHost:8080/?action=stream")
                snapshots.add("http://$cleanHost/webcam/?action=snapshot")
                snapshots.add("http://$cleanHost/webcam/snapshot.jpg")
                snapshots.addAll(snapmakerMonitorUrls)
            }

            return CameraPlan(
                streamUrls = streams.toList(),
                snapshotUrls = snapshots.toList(),
                needsSnapmakerWake = needsWake,
            )
        }

        /** Build a safe Klipper `EXCLUDE_OBJECT NAME=...` command, rejecting control characters. */
        fun buildExcludeObjectGcode(name: String): String? {
            val trimmed = name.trim()
            if (trimmed.isEmpty()) return null
            if (trimmed.any { it == '\n' || it == '\r' || it == '"' || it == ';' }) return null
            return if (trimmed.any { it.isWhitespace() }) {
                "EXCLUDE_OBJECT NAME=\"$trimmed\""
            } else {
                "EXCLUDE_OBJECT NAME=$trimmed"
            }
        }

        /**
         * Inspect Klipper's `printer.objects.list` output and pick the best matching
         * peripheral objects (COSMOS defaults first, then common Klipper conventions).
         */
        fun discoverHardwareMapping(objects: List<String>): HardwareMapping {
            val set = objects.toSet()
            val auxFan =
                when {
                    "fan_generic aux_fan" in set -> "fan_generic aux_fan"
                    else -> objects.firstOrNull { it.startsWith("fan_generic ") && it.contains("aux", ignoreCase = true) }
                }
            val boxFan =
                listOf(
                    "fan_generic case_fan",
                    "fan_generic box_fan",
                    "fan_generic exhaust_fan",
                    "fan_generic chamber_fan",
                    "fan_generic cavity_fan",
                ).firstOrNull { it in set }
                    ?: objects.firstOrNull {
                        it.startsWith("fan_generic ") && it != auxFan &&
                            (it.contains("case", true) || it.contains("box", true) ||
                                it.contains("exhaust", true) || it.contains("chamber", true) ||
                                it.contains("cavity", true))
                    }
            val light =
                listOf(
                    "led case",
                    "led caselight",
                    "output_pin caselight",
                    "output_pin case_light",
                    "output_pin led_pin",
                    "neopixel caselight",
                ).firstOrNull { it in set }
                    ?: objects.firstOrNull {
                        (it.startsWith("led ") || it.startsWith("output_pin ")) &&
                            (it.contains("light", true) || it.contains("led", true) || it.contains("case", true))
                    }
            val chamber =
                listOf(
                    "temperature_sensor chamber",
                    "temperature_fan chamber",
                    "temperature_sensor box",
                    "temperature_sensor enclosure",
                    "temperature_sensor cavity",
                ).firstOrNull { it in set }
                    ?: objects.firstOrNull {
                        (it.startsWith("temperature_sensor ") || it.startsWith("temperature_fan ")) &&
                            (it.contains("chamber", true) || it.contains("box", true) ||
                                it.contains("enclosure", true) || it.contains("cavity", true))
                    }
            val afcLanes =
                objects
                    .filter { isAfcLaneObject(it) }
                    .sortedWith(compareBy({ naturalLaneIndex(it) }, { it }))
            val hasAfc =
                "AFC" in set ||
                    afcLanes.isNotEmpty() ||
                    objects.any { it.startsWith("AFC_canvas ", ignoreCase = true) }
            return HardwareMapping(
                auxFanObject = auxFan,
                boxFanObject = boxFan,
                lightObject = light,
                chamberSensorObject = chamber,
                hasExcludeObject = "exclude_object" in set,
                hasBedMesh = "bed_mesh" in set,
                hasAfc = hasAfc,
                afcLaneObjects = afcLanes,
            )
        }

        internal fun isAfcLaneObject(name: String): Boolean =
            name.startsWith("AFC_canvas_lane ", ignoreCase = true) ||
                name.startsWith("AFC_stepper ", ignoreCase = true) ||
                name.startsWith("AFC_lane ", ignoreCase = true)

        private fun naturalLaneIndex(name: String): Int =
            Regex("""(\d+)\s*$""").find(name)?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE

        /** Parse a tool map string such as `"T0"`, `"T2"` into a 0-based tray index. */
        private fun parseToolIndex(mapStr: String?): Int? {
            if (mapStr.isNullOrBlank()) return null
            val m = Regex("""^T(\d+)$""", RegexOption.IGNORE_CASE).matchEntire(mapStr.trim()) ?: return null
            return m.groupValues[1].toIntOrNull()
        }

        /**
         * Parse Snapmaker U1's `print_task_config` object (4 toolheads) into [FilamentInfo].
         * Supports both `filament_type`/`filament_color` string arrays and `filament_color_rgba` hex arrays.
         */
        fun parseSnapmakerU1Filament(statusObj: JSONObject): FilamentInfo? {
            val cfg = statusObj.optJSONObject("print_task_config") ?: return null
            val types = cfg.optJSONArray("filament_type")
            val vendors = cfg.optJSONArray("filament_vendor")
            val colors = cfg.optJSONArray("filament_color") ?: cfg.optJSONArray("filament_color_rgba")
            val exists = cfg.optJSONArray("filament_exist")
            val count = maxOf(types?.length() ?: 0, colors?.length() ?: 0, exists?.length() ?: 0)
            if (count <= 0) return null
            val trays = mutableListOf<LoadedTray>()
            for (i in 0 until minOf(count, 8)) {
                if (exists != null && !exists.optBoolean(i, true) && exists.optInt(i, 1) == 0) continue
                val type = types?.optString(i, "")?.trim()
                    ?.takeUnless { it.equals("NONE", true) || it.equals("UNKNOWN", true) || it.equals("null", true) }
                    .orEmpty()
                val vendor = vendors?.optString(i, "")?.trim()
                    ?.takeUnless { it.equals("NONE", true) || it.equals("GENERIC", true) || it.equals("null", true) }
                    .orEmpty()
                val colorRaw = colors?.optString(i, "")?.trim().orEmpty()
                val colorHex = normalizeU1ColorHex(colorRaw)
                if (type.isBlank() && colorHex == null) continue
                val mat = type.ifBlank { "PLA" }
                val label = if (vendor.isNotBlank() && !mat.startsWith(vendor, true)) "$vendor $mat" else mat
                trays.add(
                    LoadedTray(
                        trayId = i,
                        name = label,
                        type = mat,
                        colorHex = colorHex,
                        canvasId = 0,
                    ),
                )
            }
            if (trays.isEmpty()) return null
            val first = trays.first()
            return FilamentInfo(
                present = true,
                name = first.name,
                colorHex = first.colorHex,
                trays = trays,
            )
        }

        private fun normalizeU1ColorHex(raw: String): String? {
            val s = raw.trim().removePrefix("#")
            return when {
                s.length == 8 && s.matches(Regex("^[0-9a-fA-F]{8}$")) -> "#${s.substring(0, 6)}"
                s.length == 6 && s.matches(Regex("^[0-9a-fA-F]{6}$")) -> "#$s"
                else -> LanPrintManager.normalizeColorHex(raw)
            }
        }

        /**
         * Parse COSMOS CANVAS / AFC Klipper objects (`AFC` + `AFC_canvas_lane CANVAS_1..4` /
         * `AFC_stepper ...`) into SlicePilot's [FilamentInfo] model for multi-colour AMS mapping.
         */
        fun parseAfcFilament(
            statusObj: JSONObject,
            afcLaneObjects: List<String>,
        ): FilamentInfo? {
            val afcObj = statusObj.optJSONObject("AFC")
            val currentLoad =
                afcObj?.optString("current_load", "")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }

            val trays = mutableListOf<LoadedTray>()
            var active: LoadedTray? = null

            for ((idx, laneKey) in afcLaneObjects.withIndex()) {
                val lane = statusObj.optJSONObject(laneKey) ?: continue
                val laneName =
                    lane.optString("name", "")
                        .trim()
                        .ifEmpty { laneKey.substringAfter(' ', laneKey).trim() }
                val prep = lane.optBoolean("prep", false)
                val load = lane.optBoolean("load", false)
                val toolLoaded = lane.optBoolean("tool_loaded", false)
                val material =
                    lane.optString("material", "")
                        .trim()
                        .takeUnless { it.equals("null", ignoreCase = true) || it.equals("none", ignoreCase = true) }
                        .orEmpty()
                val rawColor =
                    lane.optString("color", "")
                        .trim()
                        .takeUnless { it.equals("null", ignoreCase = true) || it.equals("none", ignoreCase = true) }
                val colorHex = LanPrintManager.normalizeColorHex(rawColor)
                val filamentName =
                    lane.optString("filament_name", "")
                        .trim()
                        .takeUnless { it.equals("null", ignoreCase = true) || it.equals("none", ignoreCase = true) }
                        .orEmpty()

                val hasSpool = prep || load || toolLoaded || material.isNotBlank() || filamentName.isNotBlank()
                if (!hasSpool) continue

                val mapIdx =
                    parseToolIndex(lane.optString("current_map", ""))
                        ?: parseToolIndex(lane.optString("map", ""))
                val laneNum = lane.optInt("lane", -1)
                val trayId =
                    mapIdx
                        ?: if (laneNum > 0) laneNum - 1 else idx

                val resolvedType = material.ifBlank { filamentName.ifBlank { "PLA" } }
                val resolvedName =
                    when {
                        filamentName.isNotBlank() -> filamentName
                        material.isNotBlank() -> material
                        else -> "Slot ${trayId + 1}"
                    }

                val tray =
                    LoadedTray(
                        trayId = trayId,
                        name = resolvedName,
                        type = resolvedType,
                        colorHex = colorHex,
                        canvasId = 0,
                    )
                trays.add(tray)
                if (toolLoaded || (currentLoad != null && laneName.equals(currentLoad, ignoreCase = true))) {
                    active = tray
                }
            }

            if (trays.isEmpty()) return null
            val sorted = trays.sortedBy { it.trayId }
            val chosen = active ?: sorted.first()
            return FilamentInfo(
                present = true,
                name = chosen.name,
                colorHex = chosen.colorHex,
                trays = sorted,
            )
        }

        /**
         * One-shot HTTP fetch of COSMOS CANVAS / AFC filament trays via Moonraker
         * (`/printer/objects/list` -> `/printer/objects/query`), used when no live monitor
         * is running yet (e.g. Home screen / Print setup).
         */
        suspend fun fetchAfcFilament(
            host: String,
            port: Int,
            apiKey: String = "",
        ): FilamentInfo? =
            withContext(Dispatchers.IO) {
                val (cleanHost, explicitPort) = parseHostAndPort(host)
                if (cleanHost.isBlank()) return@withContext null
                val resolvedPort = explicitPort ?: if (port in 1..65535) port else DEFAULT_PORT
                val base = if (resolvedPort == 80) "http://$cleanHost" else "http://$cleanHost:$resolvedPort"
                val trimmedKey = apiKey.trim()
                val client = SharedHttpClient.base.newBuilder()
                    .connectTimeout(4, TimeUnit.SECONDS)
                    .readTimeout(5, TimeUnit.SECONDS)
                    .build()

                fun getJson(url: String): JSONObject? =
                    try {
                        val req = Request.Builder().url(url).apply {
                            if (trimmedKey.isNotBlank() && trimmedKey != LanPrintManager.CC2_DEFAULT_TOKEN) {
                                header("X-Api-Key", trimmedKey)
                            }
                        }.build()
                        client.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) null
                            else JSONObject(resp.body?.string().orEmpty())
                        }
                    } catch (_: Exception) {
                        null
                    }

                val listJson = getJson("$base/printer/objects/list") ?: return@withContext null
                val objArr = listJson.optJSONObject("result")?.optJSONArray("objects") ?: return@withContext null
                val names = mutableListOf<String>()
                for (i in 0 until objArr.length()) {
                    objArr.optString(i, "").takeIf { it.isNotBlank() }?.let { names.add(it) }
                }
                val mapping = discoverHardwareMapping(names)
                if (mapping.hasAfc && mapping.afcLaneObjects.isNotEmpty()) {
                    val queryKeys =
                        (listOf("AFC") + mapping.afcLaneObjects)
                            .joinToString("&") { it.replace(" ", "%20") }
                    val queryJson = getJson("$base/printer/objects/query?$queryKeys") ?: return@withContext null
                    val statusObj = queryJson.optJSONObject("result")?.optJSONObject("status") ?: return@withContext null
                    return@withContext parseAfcFilament(statusObj, mapping.afcLaneObjects)
                }
                if (isSnapmakerU1Objects(names) && "print_task_config" in names) {
                    val queryJson = getJson("$base/printer/objects/query?print_task_config") ?: return@withContext null
                    val statusObj = queryJson.optJSONObject("result")?.optJSONObject("status") ?: return@withContext null
                    return@withContext parseSnapmakerU1Filament(statusObj)
                }
                null
            }

        /** Map Klipper `print_stats.state` to [PrintJobState], preserving transition latching. */
        fun mapKlipperState(state: String?, previous: PrintJobState): PrintJobState {
            val raw = when (state?.lowercase()) {
                "printing" -> PrintJobState.PRINTING
                "paused" -> PrintJobState.PAUSED
                "complete" -> PrintJobState.COMPLETED
                "cancelled" -> PrintJobState.STOPPED
                "error" -> PrintJobState.ERROR
                "standby" -> PrintJobState.IDLE
                else -> return previous
            }
            return LanPrintMonitor.latchState(raw, previous)
        }

        /** Parse Klipper's `exclude_object` status object (handling partial delta updates). */
        fun parseExcludeObject(
            obj: JSONObject,
            baseObjects: List<PrintObject>,
            baseExcluded: Set<String>,
            baseCurrent: String?,
        ): Triple<List<PrintObject>, Set<String>, String?> {
            val objects =
                if (obj.has("objects") && !obj.isNull("objects")) {
                    val arr = obj.optJSONArray("objects")
                    val list = mutableListOf<PrintObject>()
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val item = arr.optJSONObject(i) ?: continue
                            val name = item.optString("name", "").trim()
                            if (name.isEmpty()) continue
                            val centerArr = item.optJSONArray("center")
                            val center =
                                if (centerArr != null && centerArr.length() >= 2) {
                                    centerArr.optDouble(0).toFloat() to centerArr.optDouble(1).toFloat()
                                } else {
                                    null
                                }
                            val polyArr = item.optJSONArray("polygon")
                            val poly = mutableListOf<Pair<Float, Float>>()
                            if (polyArr != null) {
                                for (j in 0 until polyArr.length()) {
                                    val pt = polyArr.optJSONArray(j) ?: continue
                                    if (pt.length() >= 2) {
                                        poly.add(pt.optDouble(0).toFloat() to pt.optDouble(1).toFloat())
                                    }
                                }
                            }
                            list.add(PrintObject(name = name, center = center, polygon = poly))
                        }
                    }
                    list
                } else {
                    baseObjects
                }

            val excluded =
                if (obj.has("excluded_objects") && !obj.isNull("excluded_objects")) {
                    val arr = obj.optJSONArray("excluded_objects")
                    val set = LinkedHashSet<String>()
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            arr.optString(i, "").takeIf { it.isNotBlank() }?.let { set.add(it) }
                        }
                    }
                    set
                } else {
                    baseExcluded
                }

            val current =
                if (obj.has("current_object")) {
                    if (obj.isNull("current_object")) {
                        null
                    } else {
                        obj.optString("current_object", "").takeIf { it.isNotBlank() }
                    }
                } else {
                    baseCurrent
                }

            return Triple(objects, excluded, current)
        }

        private fun computeRemainingSec(progress: Int, elapsedSec: Int, metadataDurationSec: Int): Int? {
            val fromMeta = if (metadataDurationSec > 0) (metadataDurationSec - elapsedSec).coerceAtLeast(0) else null
            val fromRate =
                if (progress >= 5 && progress < 100 && elapsedSec > 0) {
                    ((elapsedSec.toLong() * (100 - progress)) / progress).toInt()
                } else {
                    null
                }
            return when {
                fromMeta != null && fromRate != null -> maxOf(fromMeta, fromRate)
                fromRate != null -> fromRate
                fromMeta != null -> fromMeta
                progress >= 100 -> 0
                else -> null
            }
        }

        /** Merge a Moonraker full status or `notify_status_update` delta into [base]. */
        fun mergeMoonrakerStatus(
            base: PrintStatus,
            statusObj: JSONObject,
            hw: HardwareMapping = HardwareMapping(),
            metadataLayers: Int = 0,
            metadataDurationSec: Int = 0,
        ): PrintStatus {
            var state = base.state
            var filename = base.filename
            var progress = base.progress
            var currentLayer = base.currentLayer
            var totalLayer = if (base.totalLayer > 0) base.totalLayer else metadataLayers
            var elapsedSec = base.elapsedSec
            var nozzleTemp = base.nozzleTemp
            var nozzleTarget = base.nozzleTarget
            var bedTemp = base.bedTemp
            var bedTarget = base.bedTarget
            var speedMode = base.speedMode
            var reportedSpeedPercent = base.reportedSpeedPercent
            var speedModeReported = base.speedModeReported
            var chamberTemp = base.chamberTemp
            var partFan = base.partFanSpeed
            var auxFan = base.auxFanSpeed
            var boxFan = base.boxFanSpeed
            var lightOn = base.lightOn
            var objects = base.objects
            var excludedObjects = base.excludedObjects
            var currentObject = base.currentObject

            statusObj.optJSONObject("print_stats")?.let { ps ->
                if (ps.has("state") && !ps.isNull("state")) {
                    state = mapKlipperState(ps.optString("state"), state)
                }
                if (ps.has("filename") && !ps.isNull("filename")) {
                    filename = ps.optString("filename", "")
                }
                if (ps.has("print_duration") && !ps.isNull("print_duration")) {
                    elapsedSec = ps.optDouble("print_duration", elapsedSec.toDouble()).toInt().coerceAtLeast(0)
                }
                ps.optJSONObject("info")?.let { info ->
                    if (info.has("current_layer") && !info.isNull("current_layer")) {
                        currentLayer = info.optInt("current_layer", currentLayer).coerceAtLeast(0)
                    }
                    if (info.has("total_layer") && !info.isNull("total_layer")) {
                        val tl = info.optInt("total_layer", 0)
                        if (tl > 0) totalLayer = tl
                    }
                }
            }

            statusObj.optJSONObject("virtual_sdcard")?.let { sd ->
                if (sd.has("progress") && !sd.isNull("progress")) {
                    val p = sd.optDouble("progress", -1.0)
                    if (p in 0.0..1.0) progress = (p * 100.0).toInt().coerceIn(0, 100)
                }
            }
            statusObj.optJSONObject("display_status")?.let { ds ->
                if (progress == 0 && ds.has("progress") && !ds.isNull("progress")) {
                    val p = ds.optDouble("progress", -1.0)
                    if (p in 0.0..1.0) progress = (p * 100.0).toInt().coerceIn(0, 100)
                }
            }

            statusObj.optJSONObject("extruder")?.let { ex ->
                if (ex.has("temperature") && !ex.isNull("temperature")) {
                    nozzleTemp = ex.optDouble("temperature", nozzleTemp.toDouble()).toFloat()
                }
                if (ex.has("target") && !ex.isNull("target")) {
                    nozzleTarget = ex.optDouble("target", nozzleTarget.toDouble()).toFloat()
                }
            }
            statusObj.optJSONObject("heater_bed")?.let { bed ->
                if (bed.has("temperature") && !bed.isNull("temperature")) {
                    bedTemp = bed.optDouble("temperature", bedTemp.toDouble()).toFloat()
                }
                if (bed.has("target") && !bed.isNull("target")) {
                    bedTarget = bed.optDouble("target", bedTarget.toDouble()).toFloat()
                }
            }

            statusObj.optJSONObject("fan")?.let { f ->
                if (f.has("speed") && !f.isNull("speed")) {
                    partFan = (f.optDouble("speed", 0.0).coerceIn(0.0, 1.0) * 255.0).toInt()
                }
            }
            hw.auxFanObject?.let { key ->
                statusObj.optJSONObject(key)?.let { f ->
                    if (f.has("speed") && !f.isNull("speed")) {
                        auxFan = (f.optDouble("speed", 0.0).coerceIn(0.0, 1.0) * 255.0).toInt()
                    }
                }
            }
            hw.boxFanObject?.let { key ->
                statusObj.optJSONObject(key)?.let { f ->
                    if (f.has("speed") && !f.isNull("speed")) {
                        boxFan = (f.optDouble("speed", 0.0).coerceIn(0.0, 1.0) * 255.0).toInt()
                    }
                }
            }
            hw.chamberSensorObject?.let { key ->
                statusObj.optJSONObject(key)?.let { sensor ->
                    if (sensor.has("temperature") && !sensor.isNull("temperature")) {
                        chamberTemp = sensor.optDouble("temperature", chamberTemp.toDouble()).toFloat()
                    }
                }
            }
            hw.lightObject?.let { key ->
                statusObj.optJSONObject(key)?.let { l ->
                    if (key.startsWith("led ")) {
                        val pixel = l.optJSONArray("color_data")?.optJSONArray(0)
                        if (pixel != null) {
                            var lit = false
                            for (i in 0 until pixel.length()) {
                                if (pixel.optDouble(i, 0.0) > 0.01) {
                                    lit = true
                                    break
                                }
                            }
                            lightOn = lit
                        }
                    } else if (l.has("value") && !l.isNull("value")) {
                        lightOn = l.optDouble("value", 0.0) > 0.01
                    }
                }
            }

            statusObj.optJSONObject("gcode_move")?.let { gm ->
                if (gm.has("speed_factor") && !gm.isNull("speed_factor")) {
                    val sf = gm.optDouble("speed_factor", 1.0)
                    val pct = Math.round(sf * 100.0).toInt().coerceAtLeast(1)
                    reportedSpeedPercent = pct
                    speedModeReported = true
                    speedMode = when {
                        sf < 0.75 -> 0
                        sf < 1.25 -> 1
                        sf < 1.75 -> 2
                        else -> 3
                    }
                }
            }

            statusObj.optJSONObject("exclude_object")?.let { eo ->
                val (objs, excl, curr) = parseExcludeObject(eo, objects, excludedObjects, currentObject)
                objects = objs
                excludedObjects = excl
                currentObject = curr
            }

            if (state == PrintJobState.IDLE) {
                progress = 0
                currentLayer = 0
                elapsedSec = 0
            }

            val remaining =
                if (state.isInProgress) {
                    computeRemainingSec(progress, elapsedSec, metadataDurationSec)
                } else if (state == PrintJobState.COMPLETED) {
                    0
                } else {
                    null
                }

            return base.copy(
                state = state,
                filename = filename,
                progress = progress,
                currentLayer = currentLayer,
                totalLayer = totalLayer,
                elapsedSec = elapsedSec,
                remainingSec = remaining,
                nozzleTemp = nozzleTemp,
                nozzleTarget = nozzleTarget,
                bedTemp = bedTemp,
                bedTarget = bedTarget,
                speedMode = speedMode,
                reportedSpeedPercent = reportedSpeedPercent,
                speedModeReported = speedModeReported,
                chamberTemp = chamberTemp,
                partFanSpeed = partFan,
                auxFanSpeed = auxFan,
                boxFanSpeed = boxFan,
                lightOn = lightOn,
                objects = objects,
                excludedObjects = excludedObjects,
                currentObject = currentObject,
                live = true,
            )
        }
    }
}
