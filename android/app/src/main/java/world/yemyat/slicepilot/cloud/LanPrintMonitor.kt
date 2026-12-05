package world.yemyat.slicepilot.cloud

import android.util.Log
import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient
import com.hivemq.client.mqtt.mqtt3.message.auth.Mqtt3SimpleAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit

/** Transport protocol used to talk to a LAN printer. */
enum class PrinterProtocol {
    /** Elegoo Centauri Carbon 2 stock firmware (UDP 52700 + HTTP PUT /upload + MQTT 1883). */
    CC2_MQTT,

    /** Elegoo Centauri Carbon 1 stock firmware (UDP 3000 + HTTP POST /uploadFile/upload + SDCP WS 3030). */
    CC1_SDCP,

    /** OpenCentauri COSMOS and generic Klipper/Moonraker printers (HTTP + JSON-RPC WS on :80 or :7125). */
    MOONRAKER,
    ;

    val defaultPort: Int
        get() =
            when (this) {
                CC2_MQTT -> 80
                CC1_SDCP -> 80
                MOONRAKER -> 80
            }

    val isMoonraker: Boolean get() = this == MOONRAKER

    companion object {
        fun fromString(raw: String?, model: String = ""): PrinterProtocol =
            when (raw?.uppercase()) {
                "MOONRAKER" -> MOONRAKER
                "CC1_SDCP" -> CC1_SDCP
                "CC2_MQTT" -> CC2_MQTT
                else -> if (LanPrintManager.isCc1Model(model)) CC1_SDCP else CC2_MQTT
            }
    }
}

/**
 * One printable object reported by Klipper's `[exclude_object]` module during a print.
 * Coordinates are in bed millimetres (X/Y) as emitted by `EXCLUDE_OBJECT_DEFINE`.
 */
data class PrintObject(
    val name: String,
    val center: Pair<Float, Float>? = null,
    val polygon: List<Pair<Float, Float>> = emptyList(),
)

/** Live print job state, mapped from the CC2 machine/print status codes. */
enum class PrintJobState {
    CONNECTING,
    IDLE,
    PRINTING,
    PAUSING,
    PAUSED,
    RESUMING,
    STOPPING,
    STOPPED,
    COMPLETED,
    ERROR,
    ;

    val isTerminal: Boolean get() = this == STOPPED || this == COMPLETED || this == ERROR

    /** True when a user pause is active or in progress. */
    val isPaused: Boolean get() = this == PAUSED || this == PAUSING

    /**
     * True while the printer is working on a job or getting one started. `live` alone is not
     * enough - a connected, idle printer answers status probes too - so every "is something
     * printing?" question has to ask this instead of reinventing the state list (Home's banner,
     * the print-setup exit and the print monitor each had their own copy).
     */
    val isInProgress: Boolean
        get() =
            this == CONNECTING || this == PRINTING || this == PAUSING || this == PAUSED ||
                this == RESUMING
}

/** A snapshot of a running print, merged from the CC2 status stream (method 1002 / 6000 pushes). */
data class PrintStatus(
    val state: PrintJobState = PrintJobState.CONNECTING,
    val filename: String = "",
    val progress: Int = 0,
    val currentLayer: Int = 0,
    val totalLayer: Int = 0,
    val elapsedSec: Int = 0,
    val remainingSec: Int? = null,
    val nozzleTemp: Float = 0f,
    val nozzleTarget: Float = 0f,
    val bedTemp: Float = 0f,
    val bedTarget: Float = 0f,
    /** CC2 speed mode: 0=Silent 50%, 1=Balanced 100%, 2=Sport 150%, 3=Ludicrous 200%. */
    val speedMode: Int = 1,
    /** Enclosure (chamber) temperature from `ztemperature_sensor` (°C); 0 until seen. */
    val chamberTemp: Float = 0f,
    /** Fan PWM 0-255 from `fans.<name>.speed`; -1 = never reported. */
    val partFanSpeed: Int = -1,
    val auxFanSpeed: Int = -1,
    val boxFanSpeed: Int = -1,
    /** Case light from `led.status`; null = never reported. */
    val lightOn: Boolean? = null,
    /** Camera hardware presence from `external_device.camera` / `camera_connected`; null = not reported. */
    val cameraConnected: Boolean? = null,
    /** Printable objects defined in the active G-code (Klipper `[exclude_object]`). */
    val objects: List<PrintObject> = emptyList(),
    /** Object names already cancelled mid-print via `EXCLUDE_OBJECT`. */
    val excludedObjects: Set<String> = emptySet(),
    /** Name of the object currently being printed, if reported by Klipper. */
    val currentObject: String? = null,
    /** True while the printer is running automatic bed leveling (pre-print or standalone). */
    val isLeveling: Boolean = false,
    /** True once the printer has sent at least one real status message. */
    val live: Boolean = false,
) {
    /** True when the active job exposes multiple objects that can be skipped mid-print. */
    val canExcludeObjects: Boolean
        get() = objects.size > 1 && state.isInProgress && state != PrintJobState.CONNECTING

    val speedPercent: Int get() =
        when (speedMode) {
            0 -> 50
            2 -> 150
            3 -> 200
            else -> 100
        }
}

/**
 * Live print monitoring for Elegoo printers over the LAN MQTT (Centauri Carbon 2 protocol):
 *  - connect + register (same handshake as [LanPrintManager]),
 *  - subscribe to `elegoo/<sn>/api_status` delta pushes (method 6000)
 *    and periodic full statuses (method 1002),
 *  - JSON PING heartbeat every 10 s (the printer drops silent clients),
 *  - pause (1021) / resume (1023) / stop (1022) print control.
 */

/**
 * Live-monitor + control backend for a LAN printer. [LanPrintMonitor] speaks the CC2
 * MQTT protocol, [LanPrintMonitorCC1] the CC1 SDCP WebSocket; the UI drives either.
 */
interface PrintMonitor {
    val status: kotlinx.coroutines.flow.StateFlow<PrintStatus?>

    suspend fun start(
        ip: String,
        serial: String,
        accessCode: String,
    ): Boolean

    fun pausePrint()

    fun resumePrint()

    fun stopPrint()

    fun setTemperature(
        extruder: Int?,
        bed: Int?,
    )

    fun setFanSpeed(
        target: String,
        speed: Int,
    )

    fun setLight(on: Boolean)

    fun setCamera(enable: Boolean)

    /** Cancel a single object mid-print (supported on Klipper/COSMOS via Moonraker). */
    fun excludeObject(name: String) {}

    /** True when this monitor's firmware supports mid-print object exclusion. */
    val supportsExcludeObject: Boolean get() = false

    /** Trigger a standalone bed leveling cycle while idle (supported on Klipper/COSMOS via Moonraker). */
    fun levelBed() {}

    /** True when this monitor's firmware supports triggering standalone bed leveling remotely. */
    val supportsBedLeveling: Boolean get() = false

    fun shutdown()

    /** CC2 needs method 1042 to wake its camera; the CC1 streams unconditionally. */
    val cameraNeedsArm: Boolean get() = true

    /** Settle time after arming the camera (CC2 pipeline lag; CC1: none). */
    val cameraWarmupMs: Long get() = 2500L

    /** MJPEG stream endpoint for [CameraStream]. */
    fun cameraStreamUrl(ip: String): String = "http://$ip:8080/?action=stream"

    /** Additional MJPEG URLs to try if [cameraStreamUrl] fails permanently (e.g. WebRTC → MJPEG sibling). */
    fun cameraFallbackUrls(ip: String): List<String> = emptyList()

    /** Single-frame JPEG snapshot endpoint for snapshot-polling fallback when no MJPEG stream works. */
    fun cameraSnapshotUrl(ip: String): String? = null

    /** Extra camera diagnostic fields (e.g. Moonraker webcam service/source) for telemetry. */
    fun cameraDiagnostics(): Map<String, Any> = emptyMap()

    /**
     * One-shot: if the print lands in PAUSED shortly after starting (CC1
     * firmware with a Canvas starts paused for filament confirmation), send
     * a single RESUME. Armed only by fresh print starts.
     */
    fun armAutoResume() {}
}

class LanPrintMonitor : PrintMonitor {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var client: Mqtt3AsyncClient? = null
    private var heartbeatJob: Job? = null
    private var pollJob: Job? = null
    private var reconnectJob: Job? = null

    /**
     * Serialises [start] and reconnects. Callers cancel a pending start and launch a new one
     * (opening the Printer tab while the launch probe is still connecting), but a cancelled
     * start keeps running until its next suspension point, so without this two of them build
     * a connection at the same time and trample each other's [client] / [clientId].
     */
    private val connectMutex = Mutex()

    private var clientId = ""
    private var requestId = ""
    private var serial = ""
    private var lastIp = ""
    private var lastAccessCode = ""

    private val _status = MutableStateFlow<PrintStatus?>(null)
    override val status: StateFlow<PrintStatus?> = _status.asStateFlow()

    @Volatile var running: Boolean = false
        private set

    /** Last non-zero error returned by MQTT method 1042 (VIDEO_STREAM), for camera diagnostics. */
    @Volatile private var lastCameraEnableError: String? = null

    override fun cameraDiagnostics(): Map<String, Any> =
        buildMap {
            _status.value?.cameraConnected?.let { put("camera_connected", it) }
            lastCameraEnableError?.let { put("camera_arm_error", it) }
        }

    override suspend fun start(
        ip: String,
        serialNumber: String,
        accessCode: String,
    ): Boolean =
        withContext(Dispatchers.IO) {
            connectMutex.withLock {
                // A start that was cancelled while it waited for the previous one must not
                // tear down the state of the start that replaced it.
                ensureActive()
                shutdown()
                if (ip.isBlank() || serialNumber.isBlank()) return@withLock false
                lastIp = ip
                serial = serialNumber
                lastAccessCode = accessCode
                _status.value = PrintStatus(state = PrintJobState.CONNECTING)
                val ok = connectAndRegister(ip, serialNumber, accessCode)
                if (!ok) {
                    shutdown()
                }
                ok
            }
        }

    private suspend fun connectAndRegister(
        ip: String,
        serialNumber: String,
        accessCode: String,
    ): Boolean {
        heartbeatJob?.cancel()
        pollJob?.cancel()
        try {
            client?.disconnect()
        } catch (_: Exception) {
        }
        client = null

        val token = accessCode.ifBlank { LanPrintManager.CC2_DEFAULT_TOKEN }
        val thisClientId = "1_PC_" + (100000..999999).random()
        val thisRequestId = thisClientId + "_req"
        clientId = thisClientId
        requestId = thisRequestId

        val registrations = ConcurrentLinkedQueue<String>()
        // The connection this call owns. Cleanup below must only ever touch this one, never
        // whatever [client] points at by then.
        var mine: Mqtt3AsyncClient? = null
        return try {
            val auth =
                Mqtt3SimpleAuth
                    .builder()
                    .username(LanPrintManager.DEFAULT_MQTT_USER)
                    .password(token.toByteArray(Charsets.UTF_8))
                    .build()
            val c =
                MqttClient
                    .builder()
                    .useMqttVersion3()
                    .identifier(thisClientId)
                    .serverHost(ip)
                    .serverPort(1883)
                    .addDisconnectedListener { d ->
                        Log.d(TAG, "monitor disconnected ($thisClientId): ${d.cause}")
                        if (clientId == thisClientId) {
                            updateStatus { it.copy(live = false) }
                            if (running) scheduleReconnect()
                        }
                    }.buildAsync()
            mine = c
            client = c

            c
                .connectWith()
                .cleanSession(true)
                .keepAlive(30)
                .simpleAuth(auth)
                .send()
                .get(10, TimeUnit.SECONDS)

            c
                .subscribeWith()
                .topicFilter("elegoo/$serialNumber/$thisClientId/api_response")
                .callback { pub -> handlePayload(String(pub.payloadAsBytes, Charsets.UTF_8)) }
                .send()
                .get(5, TimeUnit.SECONDS)
            c
                .subscribeWith()
                .topicFilter("elegoo/$serialNumber/$thisRequestId/register_response")
                .callback { pub -> registrations.add(String(pub.payloadAsBytes, Charsets.UTF_8)) }
                .send()
                .get(5, TimeUnit.SECONDS)
            c
                .subscribeWith()
                .topicFilter("elegoo/$serialNumber/api_status")
                .callback { pub -> handlePayload(String(pub.payloadAsBytes, Charsets.UTF_8)) }
                .send()
                .get(5, TimeUnit.SECONDS)

            publish(
                "elegoo/$serialNumber/api_register",
                JSONObject()
                    .put("client_id", thisClientId)
                    .put("request_id", thisRequestId)
                    .toString(),
                via = c,
            )

            val regDeadline = System.currentTimeMillis() + 5000
            while (System.currentTimeMillis() < regDeadline && registrations.isEmpty()) {
                delay(100)
            }
            val regMsg = registrations.poll()
            if (regMsg != null) {
                val err =
                    try {
                        JSONObject(regMsg).optString("error", "ok")
                    } catch (_: Exception) {
                        "ok"
                    }
                if (err != "ok") {
                    Log.w(TAG, "monitor registration failed: $err")
                    return false
                }
            }

            running = true
            Log.i(TAG, "print monitor live on $ip (sn=$serialNumber)")
            requestStatus()

            heartbeatJob =
                scope.launch {
                    while (isActive) {
                        delay(10_000)
                        publish("elegoo/$serial/$clientId/api_request", """{"type":"PING"}""")
                    }
                }
            // Safety net: deltas can be missed; a full status every 30 s re-syncs the view.
            pollJob =
                scope.launch {
                    while (isActive) {
                        delay(30_000)
                        requestStatus()
                    }
                }
            true
        } catch (e: Exception) {
            Log.d(TAG, "monitor connect failed for $ip: ${e.message}")
            try {
                mine?.disconnect()
            } catch (_: Exception) {
            }
            if (client === mine) client = null
            // Cancellation is not a failed connection: let it propagate instead of reporting
            // `false`, which made the caller shut the monitor down a second time.
            if (e is CancellationException) throw e
            false
        }
    }

    private fun scheduleReconnect() {
        if (reconnectJob?.isActive == true || !running) return
        val ip = lastIp
        val sn = serial
        val code = lastAccessCode
        if (ip.isBlank() || sn.isBlank()) return
        reconnectJob =
            scope.launch {
                val backoffs = longArrayOf(2_000, 4_000, 8_000, 15_000)
                var attempt = 0
                while (isActive && running) {
                    val waitMs = backoffs[attempt.coerceAtMost(backoffs.lastIndex)]
                    delay(waitMs)
                    if (!isActive || !running) break
                    Log.i(TAG, "reconnecting LAN monitor to $ip (attempt ${attempt + 1})")
                    val reconnected =
                        connectMutex.withLock {
                            // A start() that ran while this waited owns the connection now.
                            if (!isActive || !running) return@launch
                            connectAndRegister(ip, sn, code)
                        }
                    if (reconnected) {
                        Log.i(TAG, "LAN monitor reconnected to $ip")
                        break
                    }
                    attempt++
                }
            }
    }

    override fun pausePrint() {
        sendControl(1021) { it.copy(state = PrintJobState.PAUSING) }
        resendUntilConfirmed(1021) { it == PrintJobState.PAUSED }
    }

    override fun resumePrint() {
        sendControl(1023) { it.copy(state = PrintJobState.RESUMING) }
        resendUntilConfirmed(1023) { it == PrintJobState.PRINTING }
    }

    override fun stopPrint() {
        sendControl(1022) { it.copy(state = PrintJobState.STOPPING) }
        resendUntilConfirmed(1022) { it == PrintJobState.STOPPED || it == PrintJobState.COMPLETED }
    }

    private fun sendControl(
        method: Int,
        optimistic: (PrintStatus) -> PrintStatus,
    ) {
        updateStatus(optimistic)
        publishControl(method)
    }

    private fun publishControl(method: Int) {
        val c = client ?: return
        val msg =
            JSONObject()
                .put("id", (1000..9999).random())
                .put("method", method)
                .put("params", JSONObject())
                .toString()
        scope.launch {
            publish("elegoo/$serial/$clientId/api_request", msg)
        }
    }

    /**
     * Method 1028 SET_TEMPERATURE: set nozzle/bed targets (params `{"extruder": n,
     * "heater_bed": n}`, verified against Matrix `setTargetTemp`).
     */
    override fun setTemperature(
        extruder: Int?,
        bed: Int?,
    ) {
        val params = JSONObject()
        if (extruder != null) params.put("extruder", extruder)
        if (bed != null) params.put("heater_bed", bed)
        publishMethod(1028, params)
    }

    /**
     * Method 1030 SET_FAN_SPEED: fan PWM 0-255 for `fan` (part cooling), `aux_fan`
     * (chamber circulation) or `box_fan` (enclosure exhaust); Matrix `fanControl`.
     */
    override fun setFanSpeed(
        target: String,
        speed: Int,
    ) {
        publishMethod(1030, JSONObject().put(target, speed.coerceIn(0, 255)))
    }

    private var lightRetryJob: Job? = null

    /**
     * Method 1029 SET_LIGHT: case light on/off. Sends both `power` (1|0) and `brightness`
     * (255|0) — matching elegoo-homeassistant / OctoEverywhere — because CC2 firmware
     * revisions differ on which key toggles the LED while still returning error_code 0.
     * Resends up to twice while busy printing if the status stream hasn't confirmed yet.
     */
    override fun setLight(on: Boolean) {
        fun lightPayload() =
            JSONObject()
                .put("power", if (on) 1 else 0)
                .put("brightness", if (on) 255 else 0)
        publishMethod(1029, lightPayload())
        lightRetryJob?.cancel()
        lightRetryJob =
            scope.launch {
                repeat(2) {
                    val confirmed =
                        withTimeoutOrNull(2_500) {
                            status.first { it?.lightOn == on }
                            true
                        } ?: false
                    if (confirmed) return@launch
                    Log.i(TAG, "light=$on not confirmed yet, resending method 1029")
                    publishMethod(1029, lightPayload())
                    requestStatus()
                }
            }
    }

    /** Method 1042 VIDEO_STREAM: enable/disable the camera stream served on port 8080. */
    override fun setCamera(enable: Boolean) {
        publishMethod(1042, JSONObject().put("enable", enable))
    }

    private fun publishMethod(
        method: Int,
        params: JSONObject,
    ) {
        val c = client ?: return
        val msg =
            JSONObject()
                .put("id", (1000..9999).random())
                .put("method", method)
                .put("params", params)
                .toString()
        scope.launch {
            publish("elegoo/$serial/$clientId/api_request", msg)
        }
    }

    private var controlRetryJob: Job? = null

    /**
     * The printer's MQTT commands are fire-and-forget; a publish can be swallowed while the
     * printer is busy (observed: stop ignored, UI flipped back to Printing). Resend the
     * command until the status stream confirms it, so one tap is enough.
     */
    private fun resendUntilConfirmed(
        method: Int,
        confirm: (PrintJobState) -> Boolean,
    ) {
        controlRetryJob?.cancel()
        controlRetryJob =
            scope.launch {
                repeat(2) {
                    val confirmed =
                        withTimeoutOrNull(6_000) {
                            status.first { it != null && confirm(it.state) }
                            true
                        } ?: false
                    if (confirmed) return@launch
                    Log.i(TAG, "control method $method not confirmed, resending")
                    publishControl(method)
                }
            }
    }

    private fun requestStatus() {
        val c = client ?: return
        val msg =
            JSONObject()
                .put("id", METHOD_GET_STATUS)
                .put("method", METHOD_GET_STATUS)
                .put("params", JSONObject())
                .toString()
        scope.launch {
            publish("elegoo/$serial/$clientId/api_request", msg)
        }
    }

    override fun shutdown() {
        running = false
        reconnectJob?.cancel()
        reconnectJob = null
        heartbeatJob?.cancel()
        pollJob?.cancel()
        lightRetryJob?.cancel()
        controlRetryJob?.cancel()
        heartbeatJob = null
        pollJob = null
        lightRetryJob = null
        controlRetryJob = null
        try {
            client?.disconnect()
        } catch (_: Exception) {
        }
        client = null
        lastCameraEnableError = null
        _status.value = null
    }

    private fun publish(
        topic: String,
        payload: String,
        via: Mqtt3AsyncClient? = client,
    ) {
        val c = via ?: return
        try {
            c
                .publishWith()
                .topic(topic)
                .payload(payload.toByteArray(Charsets.UTF_8))
                .send()
                .get(5, TimeUnit.SECONDS)
        } catch (e: Exception) {
            Log.d(TAG, "monitor publish to $topic failed: ${e.message}")
        }
    }

    /** Handles both api_response (method 1002 / 1042 replies) and api_status pushes (method 6000). */
    private fun handlePayload(payload: String) {
        val json =
            try {
                JSONObject(payload)
            } catch (_: Exception) {
                return
            }
        when (json.optInt("method", -1)) {
            METHOD_GET_STATUS, METHOD_STATUS_PUSH -> {
                json.optJSONObject("result")?.let { applyResult(it) }
            }
            METHOD_VIDEO_STREAM -> {
                val errObj = json.optJSONObject("error")
                val errCode =
                    when {
                        errObj != null -> errObj.optInt("code", 0)
                        json.has("error_code") -> json.optInt("error_code", 0)
                        else -> json.optInt("code", 0)
                    }
                val errMsg =
                    errObj?.optString("message", "").orEmpty().ifBlank {
                        json.optString("message", "")
                    }
                if (errCode != 0 || errMsg.isNotBlank()) {
                    lastCameraEnableError =
                        if (errMsg.isNotBlank()) "$errCode:$errMsg" else errCode.toString()
                    Log.w(TAG, "method 1042 video stream error: $lastCameraEnableError")
                } else {
                    lastCameraEnableError = null
                }
                json.optJSONObject("result")?.let { res ->
                    parseCameraConnected(res)?.let { present ->
                        updateStatus { it.copy(cameraConnected = present) }
                    }
                }
            }
        }
    }

    private fun applyResult(result: JSONObject) {
        val merged = mergePrintStatus(_status.value ?: PrintStatus(), result)
        _status.value = merged
    }

    private inline fun updateStatus(transform: (PrintStatus) -> PrintStatus) {
        _status.value?.let { _status.value = transform(it) }
    }

    companion object {
        const val TAG = "PrintMonitor"
        const val METHOD_GET_STATUS = 1002
        const val METHOD_VIDEO_STREAM = 1042
        const val METHOD_STATUS_PUSH = 6000

        /**
         * Parse camera hardware presence from CC2 status / attributes JSON:
         * `external_device.camera` (method 1002/6000) or `camera_connected` (attributes / 1042).
         * Accepts both boolean (`true`/`false`) and integer (`1`/`0`) encodings.
         */
        fun parseCameraConnected(json: JSONObject): Boolean? {
            json.optJSONObject("external_device")?.let { ext ->
                optNullableBool(ext, "camera")?.let { return it }
            }
            optNullableBool(json, "camera_connected")?.let { return it }
            optNullableBool(json, "camera")?.let { return it }
            return null
        }

        private fun optNullableBool(
            obj: JSONObject,
            key: String,
        ): Boolean? {
            if (!obj.has(key) || obj.isNull(key)) return null
            return when (val v = obj.opt(key)) {
                is Boolean -> v
                is Number -> v.toInt() != 0
                is String ->
                    when (v.trim().lowercase()) {
                        "true", "1" -> true
                        "false", "0" -> false
                        else -> null
                    }
                else -> null
            }
        }

        /**
         * Merge a full (method 1002) or delta (method 6000) status [result] into [base].
         * Fields absent from the delta keep their previous values, so deltas apply incrementally.
         */
        fun mergePrintStatus(
            base: PrintStatus,
            result: JSONObject,
        ): PrintStatus {
            var json = result
            // Status deltas may wrap the real payload in a JSON string.
            val report = json.optString("reportValue", "")
            if (report.startsWith("{")) {
                json =
                    try {
                        JSONObject(report)
                    } catch (_: Exception) {
                        json
                    }
            }

            var s = base
            val ps = json.optJSONObject("print_status")
            var stateStr: String? = null
            if (ps != null) {
                if (ps.has("filename")) s = s.copy(filename = ps.optString("filename", s.filename))
                if (ps.has("current_layer")) s = s.copy(currentLayer = ps.optInt("current_layer", s.currentLayer))
                if (ps.has("total_layer")) s = s.copy(totalLayer = ps.optInt("total_layer", s.totalLayer))
                if (ps.has("print_duration")) s = s.copy(elapsedSec = ps.optDouble("print_duration", s.elapsedSec.toDouble()).toInt())
                if (ps.has("remaining_time_sec")) {
                    s = s.copy(remainingSec = ps.optInt("remaining_time_sec", 0).coerceAtLeast(0))
                } else if (ps.has("total_duration") && ps.has("print_duration")) {
                    val rem = ps.optInt("total_duration", 0) - ps.optDouble("print_duration", 0.0).toInt()
                    s = s.copy(remainingSec = rem.coerceAtLeast(0))
                }
                if (ps.has("progress")) s = s.copy(progress = ps.optInt("progress", s.progress).coerceIn(0, 100))
                stateStr = ps.optString("state", "").lowercase().takeIf { it.isNotBlank() }
            }
            val ms = json.optJSONObject("machine_status")
            var machine: Int? = null
            var sub: Int? = null
            if (ms != null) {
                if (ms.has("progress")) s = s.copy(progress = ms.optInt("progress", s.progress).coerceIn(0, 100))
                if (ms.has("status")) machine = ms.optInt("status", -1)
                if (ms.has("sub_status")) sub = ms.optInt("sub_status", -1)
            }
            if (stateStr != null || machine != null || sub != null) {
                mapJobState(stateStr, machine, sub, s.state)?.let { s = s.copy(state = it) }
                // CC2 reports machine_status.status == 5 (AUTO_LEVELING) or sub_status == 2901
                // (AUTO_LEVELING, both standalone and during print); 2902 marks completion.
                val leveling =
                    when {
                        machine == 5 || sub == 2901 -> true
                        sub == 2902 -> false
                        s.state.isTerminal -> false
                        machine != null && machine != 5 && (sub == null || sub != 2901) -> false
                        stateStr == "standby" -> false
                        else -> s.isLeveling
                    }
                s = s.copy(isLeveling = leveling)
            }

            json.optJSONObject("extruder")?.let { ex ->
                if (ex.has("temperature")) s = s.copy(nozzleTemp = ex.optDouble("temperature", s.nozzleTemp.toDouble()).toFloat())
                if (ex.has("target")) s = s.copy(nozzleTarget = ex.optDouble("target", s.nozzleTarget.toDouble()).toFloat())
            }
            json.optJSONObject("heater_bed")?.let { bed ->
                if (bed.has("temperature")) s = s.copy(bedTemp = bed.optDouble("temperature", s.bedTemp.toDouble()).toFloat())
                if (bed.has("target")) s = s.copy(bedTarget = bed.optDouble("target", s.bedTarget.toDouble()).toFloat())
            }
            // "gcode_move_inf" on stock firmware, "gcode_move" on some variants.
            (json.optJSONObject("gcode_move_inf") ?: json.optJSONObject("gcode_move"))?.let { gm ->
                if (gm.has("speed_mode")) s = s.copy(speedMode = gm.optInt("speed_mode", s.speedMode).coerceIn(0, 3))
            }
            // Enclosure temperature; the field is `ztemperature_sensor` on stock firmware.
            (json.optJSONObject("ztemperature_sensor") ?: json.optJSONObject("chamber"))?.let { cz ->
                if (cz.has("temperature")) {
                    s = s.copy(chamberTemp = cz.optDouble("temperature", s.chamberTemp.toDouble()).toFloat())
                }
            }
            json.optJSONObject("fans")?.let { fans ->
                fans.optJSONObject("fan")?.let {
                    if (it.has("speed")) s = s.copy(partFanSpeed = it.optInt("speed", s.partFanSpeed))
                }
                fans.optJSONObject("aux_fan")?.let {
                    if (it.has("speed")) s = s.copy(auxFanSpeed = it.optInt("speed", s.auxFanSpeed))
                }
                fans.optJSONObject("box_fan")?.let {
                    if (it.has("speed")) s = s.copy(boxFanSpeed = it.optInt("speed", s.boxFanSpeed))
                }
            }
            json.optJSONObject("led")?.let { ledRaw ->
                val led = ledRaw.optJSONObject("led") ?: ledRaw
                when {
                    led.has("status") -> s = s.copy(lightOn = led.optInt("status") != 0)
                    led.has("power") -> s = s.copy(lightOn = led.optInt("power") != 0)
                    led.has("brightness") -> s = s.copy(lightOn = led.optInt("brightness") > 0)
                }
            }
            parseCameraConnected(json)?.let { present ->
                s = s.copy(cameraConnected = present)
            }

            // The CC2 estimate (`total_duration - print_duration`, i.e. the slicer's linear
            // time model) ignores heat-up waits, color changes and speed adjustments and is
            // consistently too short. Blend it with an estimate from actual elapsed time and
            // observed progress, keeping the longer of the two: it self-corrects as the print
            // proceeds and only the printer knows the endgame (tower, purge, cooling moves).
            return blendRemainingEstimate(s.copy(live = true))
        }

        private fun blendRemainingEstimate(s: PrintStatus): PrintStatus {
            val reported = s.remainingSec ?: return s
            val progress = s.progress
            if (progress !in 5..95 || reported <= 0 || s.elapsedSec <= 0) return s
            val observedPerPercent = s.elapsedSec.toLong() / progress
            val observed = observedPerPercent * (100 - progress)
            val blended = maxOf(reported.toLong(), observed).coerceAtMost(48 * 3600L)
            return s.copy(remainingSec = blended.toInt())
        }

        /**
         * Map CC2 status codes to a [PrintJobState].
         * `print_status.state` strings win over machine/sub-status codes;
         * returns null when nothing recognizable is present (keep previous state).
         */
        fun mapJobState(
            stateStr: String?,
            machineStatus: Int?,
            subStatus: Int?,
            previous: PrintJobState,
        ): PrintJobState? {
            stateStr?.let { s ->
                val mapped =
                    when (s) {
                        "printing" -> PrintJobState.PRINTING

                        "paused" -> PrintJobState.PAUSED

                        "complete" -> PrintJobState.COMPLETED

                        "cancelled" -> PrintJobState.STOPPED

                        "error" -> PrintJobState.ERROR

                        "standby" -> PrintJobState.IDLE

                        // printer back at its main screen
                        else -> null
                    }
                if (mapped != null) return latchState(mapped, previous)
            }
            subStatus?.let { sub ->
                val mapped =
                    when (sub) {
                        2075, 2402, 2802, 2902, 1045, 1096, 1405, 1906 -> {
                            PrintJobState.PRINTING
                        }

                        // Auto bed leveling: during a print (machine=2) stay PRINTING,
                        // standalone (machine=5) keep IDLE so job controls don't appear.
                        2901 -> {
                            if (machineStatus == 5) {
                                PrintJobState.IDLE
                            } else {
                                PrintJobState.PRINTING
                            }
                        }

                        // printing, resume/auto-level done, preheating
                        2401 -> {
                            PrintJobState.RESUMING
                        }

                        2501 -> {
                            PrintJobState.PAUSING
                        }

                        2502, 2505 -> {
                            PrintJobState.PAUSED
                        }

                        2503 -> {
                            PrintJobState.STOPPING
                        }

                        // The CC2 keeps the last sub_status when idling: stopped + machine
                        // idle (1/26) means "back at the main screen", not an active stop.
                        2504 -> {
                            if (machineStatus == 1 || machineStatus == 26) {
                                PrintJobState.IDLE
                            } else {
                                PrintJobState.STOPPED
                            }
                        }

                        2077 -> {
                            PrintJobState.COMPLETED
                        }

                        else -> {
                            null
                        }
                    }
                if (mapped != null) return latchState(mapped, previous)
            }
            machineStatus?.let { m ->
                val mapped =
                    when (m) {
                        2, 15 -> PrintJobState.PRINTING

                        // printing, power-loss recovery
                        14 -> PrintJobState.ERROR

                        // emergency stop
                        1, 26 -> PrintJobState.IDLE

                        // idle at the main screen (26 = manual-ready,
                        // the same idle gate Matrix uses for fan control)
                        else -> null
                    }
                return mapped?.let { latchState(it, previous) }
            }
            return null
        }

        /**
         * Prevent the status stream from resurrecting a finished job: the CC2 keeps streaming
         * `printing` status for seconds after a stop command (it flushes queued moves), and the
         * 30 s full-status resync can deliver stale `printing` after the job already stopped.
         * Without latching, the UI flickers STOPPED→PRINTING→STOPPED.
         */
        internal fun latchState(
            mapped: PrintJobState,
            previous: PrintJobState,
        ): PrintJobState =
            when {
                // Explicit idle releases a latched terminal state (printer is back at its
                // main screen) — terminal states would otherwise show "Print stopped" forever.
                mapped == PrintJobState.IDLE -> PrintJobState.IDLE

                // Terminal states latch: late messages for the finished job keep the terminal state.
                previous.isTerminal && mapped != previous -> previous

                // While stopping, the printer legitimately keeps printing briefly — don't regress.
                previous == PrintJobState.STOPPING && mapped == PrintJobState.PRINTING -> previous

                else -> mapped
            }
    }
}
