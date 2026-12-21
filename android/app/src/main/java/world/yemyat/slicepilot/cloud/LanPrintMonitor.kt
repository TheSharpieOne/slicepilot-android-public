package world.yemyat.slicepilot.cloud

import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R
import android.util.Log
import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient
import com.hivemq.client.mqtt.mqtt3.message.auth.Mqtt3SimpleAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Transport protocol used to talk to a LAN printer. */
enum class PrinterProtocol {
    /** Elegoo Centauri Carbon 2 stock firmware (UDP 52700 + HTTP PUT /upload + MQTT 1883). */
    CC2_MQTT,

    /** Elegoo Centauri Carbon 1 stock firmware (UDP 3000 + HTTP POST /uploadFile/upload + SDCP WS 3030). */
    CC1_SDCP,

    /** OpenCentauri COSMOS, Snapmaker U1, and generic Klipper/Moonraker printers (HTTP + JSON-RPC WS). */
    MOONRAKER,

    /** OctoPrint REST API (`X-Api-Key`, HTTP :80 / :5000). */
    OCTOPRINT,

    /** PrusaLink REST API (HTTP Digest `maker` or `X-Api-Key`, HTTP :80). */
    PRUSALINK,

    /** FlashForge Adventurer 5M / 5M Pro / AD5X / Creator 5 LAN HTTP API (POST :8898). */
    FLASHFORGE,

    /** Creality OS unrooted WebSocket (`ws://ip:9999` subprotocol `wsslicer` + HTTP :80 upload). */
    CREALITY_WS,

    /** Bambu Lab LAN Developer Mode (MQTT/TLS :8883, FTPS :990, P1/A1 TLS :6000 camera). */
    BAMBU_LAN,

    /** Anycubic LAN Mode (Kobra 3/S1/X HTTP :18910 AES handshake + MQTT/TLS :9883). */
    ANYCUBIC_LAN,
    ;

    val defaultPort: Int
        get() =
            when (this) {
                CC2_MQTT -> 80
                CC1_SDCP -> 80
                MOONRAKER -> 80
                OCTOPRINT -> 80
                PRUSALINK -> 80
                FLASHFORGE -> 8898
                CREALITY_WS -> 9999
                BAMBU_LAN -> 8883
                ANYCUBIC_LAN -> 18910
            }

    val isMoonraker: Boolean get() = this == MOONRAKER

    val displayName: String
        get() =
            when (this) {
                CC2_MQTT -> "Elegoo CC2 (LAN)"
                CC1_SDCP -> "Elegoo CC1 (SDCP)"
                MOONRAKER -> "Klipper / Moonraker"
                OCTOPRINT -> "OctoPrint"
                PRUSALINK -> "PrusaLink"
                FLASHFORGE -> "FlashForge"
                CREALITY_WS -> "Creality OS"
                BAMBU_LAN -> "Bambu Lab (LAN)"
                ANYCUBIC_LAN -> "Anycubic (LAN)"
            }

    val requiresSerial: Boolean
        get() = this == CC2_MQTT || this == CC1_SDCP || this == FLASHFORGE

    companion object {
        fun fromString(raw: String?, model: String = ""): PrinterProtocol =
            when (raw?.uppercase()) {
                "MOONRAKER" -> MOONRAKER
                "CC1_SDCP" -> CC1_SDCP
                "CC2_MQTT" -> CC2_MQTT
                "OCTOPRINT" -> OCTOPRINT
                "PRUSALINK" -> PRUSALINK
                "FLASHFORGE" -> FLASHFORGE
                "CREALITY_WS" -> CREALITY_WS
                "BAMBU_LAN" -> BAMBU_LAN
                "ANYCUBIC_LAN" -> ANYCUBIC_LAN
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
    /** Exact speed percentage reported by Moonraker (`speed_factor`) or CC1 (`PrintSpeedPct`); null on CC2. */
    val reportedSpeedPercent: Int? = null,
    /** True once a status payload from the printer has explicitly reported print speed. */
    val speedModeReported: Boolean = false,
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
    /**
     * Bambu Lab firmware Authorization Control state parsed from MQTT `print.fun` bit 29.
     * `true` = Authorization Control active (Developer Mode OFF; cloud commands require Bambu signing);
     * `false` = Developer Mode ON (cleartext commands accepted); `null` = not reported / non-Bambu.
     */
    val authorizationControl: Boolean? = null,
    /** True once the printer has sent at least one real status message. */
    val live: Boolean = false,
) {
    /** True when the active job exposes multiple objects that can be skipped mid-print. */
    val canExcludeObjects: Boolean
        get() = objects.size > 1 && state.isInProgress && state != PrintJobState.CONNECTING

    val speedPercent: Int get() =
        reportedSpeedPercent ?: when (speedMode) {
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

    /**
     * Adjust live print speed during a print:
     * - CC2 MQTT: method 1031 `{"mode": 0..3}` (Silent 50% / Balanced 100% / Sport 150% / Ludicrous 200%)
     * - CC1 SDCP: Cmd 403 `{"PrintSpeedPct": 50..160}`
     * - Moonraker / Klipper: `M220 S<percent>` (`10..300`)
     */
    fun setPrintSpeed(
        mode: Int,
        percent: Int? = null,
    ) {}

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

    /** Ordered list of MJPEG stream candidates (may be empty when only a snapshot URL is configured). */
    fun cameraStreamUrls(ip: String): List<String> = (listOf(cameraStreamUrl(ip)) + cameraFallbackUrls(ip)).distinct()

    /** Single-frame JPEG snapshot endpoint for snapshot-polling fallback when no MJPEG stream works. */
    fun cameraSnapshotUrl(ip: String): String? = null

    /** Ordered list of single-frame JPEG snapshot endpoints for polling fallback. */
    fun cameraSnapshotUrls(ip: String): List<String> = listOfNotNull(cameraSnapshotUrl(ip))

    /** Optional API key header (`X-Api-Key`) for authenticated camera/snapshot endpoints. */
    fun cameraApiKey(): String = ""

    /** Optional HTTP Digest credentials (`user to password`) for PrusaLink camera snapshots. */
    fun cameraDigestCredentials(): Pair<String, String>? = null

    /** Wait briefly for initial async camera discovery (e.g. Moonraker `server.webcams.list`). */
    suspend fun awaitCameraReady(timeoutMs: Long = 1500L) {}

    /** Hook invoked before attempting a camera URL (e.g. wake Snapmaker U1 `camera.start_monitor`). */
    fun prepareCameraEndpoint(url: String) {}

    /** Hook invoked when snapshot polling sees an unchanged `Last-Modified` for >18 s (e.g. Snapmaker U1 sleep). */
    fun onCameraStale(url: String) {}

    /** Hook invoked when camera playback stops so per-session keepalives can be cancelled. */
    fun onCameraStopped() {}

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
    @Volatile private var client: Mqtt3AsyncClient? = null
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

    @Volatile private var clientId = ""
    @Volatile private var requestId = ""
    @Volatile private var serial = ""
    @Volatile private var lastIp = ""
    @Volatile private var lastAccessCode = ""
    @Volatile private var mqttConnected = false
    @Volatile private var lastRegisterError: String? = null
    @Volatile private var lastConnectError: String? = null
    @Volatile private var lastAuthFailure = false

    private val _status = MutableStateFlow<PrintStatus?>(null)
    override val status: StateFlow<PrintStatus?> = _status.asStateFlow()

    private val _filament = MutableStateFlow<FilamentInfo?>(null)
    val filament: StateFlow<FilamentInfo?> = _filament.asStateFlow()

    private val pendingRequests = ConcurrentHashMap<Int, CompletableDeferred<JSONObject?>>()
    private val nextRpcId = AtomicInteger(3000)

    @Volatile var running: Boolean = false
        private set

    /** Last non-zero error returned by MQTT method 1042 (VIDEO_STREAM), for camera diagnostics. */
    @Volatile private var lastCameraEnableError: String? = null

    /**
     * True when this monitor already holds an active, registered MQTT session to the exact
     * same CC2 printer and credentials. Callers (monitoring, filament refresh, and start-print)
     * reuse it instead of burning another of the printer's ~4 registration slots.
     */
    fun isConnectedTo(
        ip: String,
        serialNumber: String,
        accessCode: String,
    ): Boolean {
        val normalized = accessCode.ifBlank { LanPrintManager.CC2_DEFAULT_TOKEN }
        return running &&
            mqttConnected &&
            client != null &&
            ip.isNotBlank() &&
            serialNumber.isNotBlank() &&
            lastIp == ip &&
            serial == serialNumber &&
            lastAccessCode == normalized
    }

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
                if (ip.isBlank() || serialNumber.isBlank()) {
                    shutdown()
                    return@withLock false
                }
                val normalized = accessCode.ifBlank { LanPrintManager.CC2_DEFAULT_TOKEN }
                if (isConnectedTo(ip, serialNumber, normalized)) {
                    requestStatus()
                    requestCanvas()
                    return@withLock true
                }
                val switchingPrinter = lastIp != ip || serial != serialNumber
                shutdown()
                if (switchingPrinter) {
                    _filament.value = null
                }
                lastIp = ip
                serial = serialNumber
                lastAccessCode = normalized
                _status.value = PrintStatus(state = PrintJobState.CONNECTING)
                val ok = connectAndRegister(ip, serialNumber, normalized)
                if (!ok) {
                    shutdown()
                }
                ok
            }
        }

    /**
     * Send CC2 `method: 1020` START_PRINT over this monitor's single shared MQTT session.
     *
     * Reuses an already-registered connection without allocating another `client_id` slot on
     * the printer's ~4-client broker, and keeps the session open afterward so live monitoring
     * attaches with zero churn. If connecting from scratch hits a transient `too many clients`
     * / `already registered` reply (e.g. a stale session expiring), retries with backoff.
     */
    suspend fun startPrint(
        ip: String,
        serialNumber: String,
        accessCode: String,
        fileName: String,
        slots: List<PrintSlot>,
        bedLeveling: Boolean = false,
        onStatus: ((String) -> Unit)? = null,
    ): CloudResult<Unit> =
        withContext(Dispatchers.IO) {
            val reusedExisting = isConnectedTo(ip, serialNumber, accessCode)
            if (!reusedExisting) {
                val err = ensureConnectedForStartPrint(ip, serialNumber, accessCode, onStatus)
                if (err != null) return@withContext err
            }

            when (val first = sendStartPrintRpc(fileName, slots, bedLeveling)) {
                is StartPrintRpcResult.Ok -> return@withContext CloudResult.Ok(Unit)
                is StartPrintRpcResult.Rejected ->
                    return@withContext CloudResult.Err(AppStrings.get(R.string.lan_err_rejected_start, first.code))
                is StartPrintRpcResult.Timeout ->
                    return@withContext CloudResult.Err(AppStrings.get(R.string.lan_err_no_response))
                is StartPrintRpcResult.SendFailed -> {
                    if (!reusedExisting) {
                        return@withContext CloudResult.Err(LanPrintManager.friendlyLanError(ip, first.reason))
                    }
                    // The reused idle socket died right before publish (command never left the
                    // client): force one clean reconnect and resend once.
                    Log.w(TAG, "startPrint publish failed on reused session (${first.reason}); reconnecting once")
                    connectMutex.withLock { shutdown() }
                    val err = ensureConnectedForStartPrint(ip, serialNumber, accessCode, onStatus)
                    if (err != null) return@withContext err
                    return@withContext when (val retry = sendStartPrintRpc(fileName, slots, bedLeveling)) {
                        is StartPrintRpcResult.Ok -> CloudResult.Ok(Unit)
                        is StartPrintRpcResult.Rejected -> CloudResult.Err(AppStrings.get(R.string.lan_err_rejected_start, retry.code))
                        is StartPrintRpcResult.Timeout -> CloudResult.Err(AppStrings.get(R.string.lan_err_no_response))
                        is StartPrintRpcResult.SendFailed ->
                            CloudResult.Err(LanPrintManager.friendlyLanError(ip, retry.reason))
                    }
                }
            }
        }

    private suspend fun ensureConnectedForStartPrint(
        ip: String,
        serialNumber: String,
        accessCode: String,
        onStatus: ((String) -> Unit)?,
    ): CloudResult.Err? {
        val retryDelaysMs = longArrayOf(3_000L, 5_000L, 8_000L, 10_000L)
        for (attempt in 0..retryDelaysMs.size) {
            if (start(ip, serialNumber, accessCode)) return null
            if (lastAuthFailure) {
                return CloudResult.Err(LanPrintManager.ACCESS_CODE_REJECTED_MESSAGE)
            }
            val regErr = lastRegisterError
            val isSlotFull = regErr != null && LanPrintManager.isTransientRegistrationSlotError(regErr)
            if (!isSlotFull || attempt == retryDelaysMs.size) {
                val raw =
                    when {
                        regErr != null -> AppStrings.get(R.string.lan_err_registration_failed, regErr)
                        !lastConnectError.isNullOrBlank() -> lastConnectError!!
                        else -> "failed to connect"
                    }
                return CloudResult.Err(LanPrintManager.friendlyLanError(ip, raw))
            }
            Log.i(TAG, "CC2 registration returned '$regErr', waiting ${retryDelaysMs[attempt]}ms (attempt ${attempt + 1})")
            onStatus?.invoke(AppStrings.get(R.string.lan_status_waiting_slot))
            delay(retryDelaysMs[attempt])
            onStatus?.invoke(AppStrings.get(R.string.cl_status_starting_print))
        }
        return CloudResult.Err(LanPrintManager.friendlyLanError(ip, "Printer registration failed: too many clients"))
    }

    private sealed interface StartPrintRpcResult {
        data object Ok : StartPrintRpcResult
        data class Rejected(val code: Int) : StartPrintRpcResult
        data object Timeout : StartPrintRpcResult
        data class SendFailed(val reason: String) : StartPrintRpcResult
    }

    private suspend fun sendStartPrintRpc(
        fileName: String,
        slots: List<PrintSlot>,
        bedLeveling: Boolean,
    ): StartPrintRpcResult {
        val c = client ?: return StartPrintRpcResult.SendFailed(AppStrings.get(R.string.lan_err_mqtt_not_connected))
        val cid = clientId
        val sn = serial
        if (cid.isBlank() || sn.isBlank()) {
            return StartPrintRpcResult.SendFailed(AppStrings.get(R.string.lan_err_mqtt_not_registered))
        }

        val reqId = allocateRpcId()
        val deferred = CompletableDeferred<JSONObject?>()
        pendingRequests[reqId] = deferred

        val params =
            JSONObject()
                .put("storage_media", "local")
                .put("filename", fileName)
                .put("config", CloudPrintManager.buildCc2StartPrintConfig(slots, bedLeveling))
        val message =
            JSONObject()
                .put("id", reqId)
                .put("method", METHOD_START_PRINT)
                .put("params", params)
                .toString()

        try {
            c
                .publishWith()
                .topic("elegoo/$sn/$cid/api_request")
                .payload(message.toByteArray(Charsets.UTF_8))
                .send()
                .get(10, TimeUnit.SECONDS)
        } catch (e: Exception) {
            pendingRequests.remove(reqId)
            if (e is CancellationException) throw e
            return StartPrintRpcResult.SendFailed(e.message ?: AppStrings.get(R.string.lan_err_mqtt_publish_failed))
        }

        val reply =
            try {
                withTimeoutOrNull(20_000L) { deferred.await() }
            } finally {
                pendingRequests.remove(reqId)
            } ?: return StartPrintRpcResult.Timeout

        return parseStartPrintReply(reply)
    }

    private fun allocateRpcId(): Int =
        nextRpcId.getAndUpdate { cur -> if (cur >= 9999) 3000 else cur + 1 }

    private fun failPendingRequests() {
        val keys = pendingRequests.keys.toList()
        for (k in keys) {
            pendingRequests.remove(k)?.complete(null)
        }
    }

    private suspend fun connectAndRegister(
        ip: String,
        serialNumber: String,
        accessCode: String,
    ): Boolean {
        heartbeatJob?.cancel()
        pollJob?.cancel()
        mqttConnected = false
        lastRegisterError = null
        lastConnectError = null
        lastAuthFailure = false
        failPendingRequests()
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
                            mqttConnected = false
                            failPendingRequests()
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
                if (err.isNotEmpty() && !err.equals("ok", ignoreCase = true)) {
                    lastRegisterError = err
                    Log.w(TAG, "monitor registration failed: $err")
                    try {
                        mine.disconnect()
                    } catch (_: Exception) {
                    }
                    if (client === mine) client = null
                    return false
                }
            }

            mqttConnected = true
            running = true
            Log.i(TAG, "print monitor live on $ip (sn=$serialNumber)")
            requestStatus()
            requestCanvas()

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
            mqttConnected = false
            lastAuthFailure = LanPrintManager.isMqttAuthFailure(e)
            lastConnectError = e.message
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
        resendUntilConfirmed(1022) {
            it == PrintJobState.STOPPED || it == PrintJobState.COMPLETED || it == PrintJobState.IDLE
        }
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

    private var speedRetryJob: Job? = null

    /**
     * Method 1031 SET_PRINT_SPEED: discrete CC2 speed mode (`0`=Silent 50%, `1`=Balanced 100%,
     * `2`=Sport 150%, `3`=Ludicrous 200%; verified against `CC2_PROTOCOL.md`).
     *
     * Updates the cached status optimistically (leaving [PrintStatus.speedModeReported] false
     * until the printer confirms) so intervening 1 Hz deltas that omit `gcode_move_inf` never
     * snap the UI back to Balanced, and requests a full status (`1002`) shortly afterward so
     * firmware that does not emit `speed_mode` in `6000` deltas still confirms the new mode.
     */
    override fun setPrintSpeed(
        mode: Int,
        percent: Int?,
    ) {
        val resolvedMode =
            if (percent != null) {
                when {
                    percent <= 75 -> 0
                    percent <= 125 -> 1
                    percent <= 175 -> 2
                    else -> 3
                }
            } else {
                mode.coerceIn(0, 3)
            }
        updateStatus { it.copy(speedMode = resolvedMode, reportedSpeedPercent = null, speedModeReported = false) }
        publishMethod(1031, JSONObject().put("mode", resolvedMode))
        speedRetryJob?.cancel()
        speedRetryJob =
            scope.launch {
                val confirmedQuickly =
                    withTimeoutOrNull(1_000) {
                        status.first { it?.speedModeReported == true && it.speedMode == resolvedMode }
                        true
                    } ?: false
                if (confirmedQuickly) return@launch
                requestStatus()
                val confirmedAfterPoll =
                    withTimeoutOrNull(2_500) {
                        status.first { it?.speedModeReported == true && it.speedMode == resolvedMode }
                        true
                    } ?: false
                if (confirmedAfterPoll) return@launch
                Log.i(TAG, "speed_mode=$resolvedMode not confirmed yet, resending method 1031")
                publishMethod(1031, JSONObject().put("mode", resolvedMode))
                requestStatus()
            }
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

    /** Ask the printer for its loaded Canvas/AMS trays over the existing MQTT session. */
    fun requestCanvas() {
        val c = client ?: return
        val msg =
            JSONObject()
                .put("id", METHOD_GET_CANVAS)
                .put("method", METHOD_GET_CANVAS)
                .put("params", JSONObject())
                .toString()
        scope.launch {
            publish("elegoo/$serial/$clientId/api_request", msg)
        }
    }

    override fun shutdown() {
        running = false
        mqttConnected = false
        failPendingRequests()
        reconnectJob?.cancel()
        reconnectJob = null
        heartbeatJob?.cancel()
        pollJob?.cancel()
        lightRetryJob?.cancel()
        speedRetryJob?.cancel()
        controlRetryJob?.cancel()
        heartbeatJob = null
        pollJob = null
        lightRetryJob = null
        speedRetryJob = null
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

    /** Handles both api_response (method 1002 / 1020 / 1042 / 2005 replies) and api_status pushes (method 6000). */
    internal fun handlePayload(payload: String) {
        val json =
            try {
                JSONObject(payload)
            } catch (_: Exception) {
                return
            }
        val replyId = json.optInt("id", -1)
        if (replyId != -1) {
            pendingRequests.remove(replyId)?.complete(json)
        }
        LanPrintManager.parseLanFilamentMessage(payload)?.let { info ->
            if (info.present || info.trays.isNotEmpty()) {
                _filament.value = info
            }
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
        const val METHOD_START_PRINT = 1020
        const val METHOD_VIDEO_STREAM = 1042
        const val METHOD_GET_CANVAS = 2005
        const val METHOD_STATUS_PUSH = 6000

        internal fun parseStartPrintErrorCode(json: JSONObject): Int {
            val result = json.optJSONObject("result")
            return when {
                result == null -> -1
                result.has("error_code") -> result.optInt("error_code", -1)
                result.has("code") -> result.optInt("code", -1)
                else -> 0
            }
        }

        private fun parseStartPrintReply(json: JSONObject): StartPrintRpcResult {
            val code = parseStartPrintErrorCode(json)
            return if (code == 0) {
                StartPrintRpcResult.Ok
            } else {
                StartPrintRpcResult.Rejected(code)
            }
        }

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
            parseSpeedMode(json, ps)?.let { parsedMode ->
                s = s.copy(speedMode = parsedMode, speedModeReported = true)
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

        /**
         * Result of applying a pending user speed hold / unreported-speed carry-forward.
         * [clearPending] is true when the printer has confirmed the requested speed or the hold expired.
         */
        data class SpeedHoldResult(
            val status: PrintStatus,
            val clearPending: Boolean,
        )

        /**
         * Keep a newly-selected print speed from snapping back when an in-flight MQTT delta
         * or stale cloud poll arrives before the printer reports the new `speed_mode`, and
         * carry forward the last known speed when an incoming frame omits speed completely.
         */
        fun applySpeedHold(
            prev: PrintStatus?,
            incoming: PrintStatus,
            pendingMode: Int?,
            pendingPercent: Int?,
            pendingUntilMs: Long,
            nowMs: Long,
        ): SpeedHoldResult {
            if (pendingMode != null) {
                val confirmed =
                    incoming.speedModeReported &&
                        incoming.speedMode == pendingMode &&
                        (pendingPercent == null || incoming.reportedSpeedPercent == pendingPercent)
                if (confirmed) {
                    return SpeedHoldResult(incoming, clearPending = true)
                }
                if (nowMs < pendingUntilMs) {
                    return SpeedHoldResult(
                        incoming.copy(
                            speedMode = pendingMode,
                            reportedSpeedPercent = pendingPercent,
                            speedModeReported = false,
                        ),
                        clearPending = false,
                    )
                }
                val resolved =
                    if (!incoming.speedModeReported && prev != null) {
                        incoming.copy(
                            speedMode = prev.speedMode,
                            reportedSpeedPercent = prev.reportedSpeedPercent,
                            speedModeReported = prev.speedModeReported,
                        )
                    } else {
                        incoming
                    }
                return SpeedHoldResult(resolved, clearPending = true)
            }
            val resolved =
                if (!incoming.speedModeReported && prev != null) {
                    incoming.copy(
                        speedMode = prev.speedMode,
                        reportedSpeedPercent = prev.reportedSpeedPercent,
                        speedModeReported = prev.speedModeReported,
                    )
                } else {
                    incoming
                }
            return SpeedHoldResult(resolved, clearPending = false)
        }

        private fun optJsonObjectOrString(
            parent: JSONObject,
            key: String,
        ): JSONObject? {
            if (!parent.has(key) || parent.isNull(key)) return null
            return when (val v = parent.opt(key)) {
                is JSONObject -> v
                is String ->
                    if (v.trimStart().startsWith("{")) {
                        try {
                            JSONObject(v)
                        } catch (_: Exception) {
                            null
                        }
                    } else {
                        null
                    }
                else -> null
            }
        }

        private fun parseJsonInt(
            obj: JSONObject,
            key: String,
        ): Int? {
            if (!obj.has(key) || obj.isNull(key)) return null
            return when (val v = obj.opt(key)) {
                is Number -> v.toInt()
                is String -> {
                    val trimmed = v.trim()
                    trimmed.toIntOrNull() ?: trimmed.toDoubleOrNull()?.toInt()
                }
                else -> null
            }
        }

        private fun parseJsonDouble(
            obj: JSONObject,
            key: String,
        ): Double? {
            if (!obj.has(key) || obj.isNull(key)) return null
            return when (val v = obj.opt(key)) {
                is Number -> v.toDouble()
                is String -> v.trim().toDoubleOrNull()
                else -> null
            }
        }

        /**
         * Extract CC2 discrete speed mode (`0`=Silent, `1`=Balanced, `2`=Sport, `3`=Ludicrous)
         * from `gcode_move_inf` / `gcode_move` (direct, JSON-string, or cloud-wrapped), falling
         * back to `speed_factor`, `print_status.speed_mode`, or top-level `speed_mode`.
         */
        private fun parseSpeedMode(
            json: JSONObject,
            printStatus: JSONObject?,
        ): Int? {
            val gmRaw = optJsonObjectOrString(json, "gcode_move_inf") ?: optJsonObjectOrString(json, "gcode_move")
            if (gmRaw != null) {
                val gm =
                    optJsonObjectOrString(gmRaw, "gcode_move_inf")
                        ?: optJsonObjectOrString(gmRaw, "gcode_move")
                        ?: gmRaw
                parseJsonInt(gm, "speed_mode")?.let { return it.coerceIn(0, 3) }
                parseJsonDouble(gm, "speed_factor")?.takeIf { it > 0.0 }?.let { sf ->
                    return when {
                        sf < 0.75 -> 0
                        sf < 1.25 -> 1
                        sf < 1.75 -> 2
                        else -> 3
                    }
                }
            }
            printStatus?.let { ps ->
                parseJsonInt(ps, "speed_mode")?.let { return it.coerceIn(0, 3) }
            }
            parseJsonInt(json, "speed_mode")?.let { return it.coerceIn(0, 3) }
            return null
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
