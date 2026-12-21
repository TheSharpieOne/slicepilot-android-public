package world.yemyat.slicepilot.cloud

import android.util.Log
import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient
import com.hivemq.client.mqtt.mqtt3.message.auth.Mqtt3SimpleAuth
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
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R

/**
 * Bambu Lab Cloud MQTT 3.1.1 over standard CA-verified TLS (`us.mqtt.bambulab.com:8883` /
 * `cn.mqtt.bambulab.com:8883`).
 *
 * Authenticates with `username = "u_<uid>"`, `password = <accessToken>`, subscribes to
 * `device/<dev_id>/report` for every bound printer, feeds live [PrintStatus] and AMS
 * [FilamentInfo] maps (reusing [LanPrintMonitorBambu]'s status/AMS parsers), and publishes
 * live controls to `device/<dev_id>/request`.
 */
class BambuCloudMqttManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _printStatuses = MutableStateFlow<Map<String, PrintStatus>>(emptyMap())
    val printStatuses: StateFlow<Map<String, PrintStatus>> = _printStatuses.asStateFlow()

    private val _filaments = MutableStateFlow<Map<String, FilamentInfo>>(emptyMap())
    val filaments: StateFlow<Map<String, FilamentInfo>> = _filaments.asStateFlow()

    private val _commandError = MutableStateFlow<String?>(null)
    val commandError: StateFlow<String?> = _commandError.asStateFlow()

    private val subscribedSerials = ConcurrentHashMap.newKeySet<String>()
    private val seq = AtomicInteger(1)

    @Volatile private var client: Mqtt3AsyncClient? = null
    @Volatile private var running = false
    @Volatile private var isConnected = false
    @Volatile private var currentHost = ""
    @Volatile private var currentUid = ""
    @Volatile private var currentToken = ""
    @Volatile private var activeSerial: String? = null

    private var reconnectJob: Job? = null
    private var pollJob: Job? = null

    val connected: Boolean get() = isConnected

    fun clearCommandError() {
        _commandError.value = null
    }

    fun start(
        host: String,
        uid: String,
        accessToken: String,
        serials: Collection<String> = emptyList(),
    ) {
        val cleanUid = uid.trim().removePrefix("u_")
        val cleanToken = accessToken.trim()
        if (host.isBlank() || cleanUid.isBlank() || cleanToken.isBlank()) return

        serials.filter { it.isNotBlank() }.forEach { subscribedSerials.add(it.trim()) }

        val sameSession =
            running &&
                currentHost == host &&
                currentUid == cleanUid &&
                currentToken == cleanToken &&
                client != null
        if (sameSession) {
            if (isConnected) {
                scope.launch { applySubscriptions() }
            }
            return
        }

        stop(clearSubscriptions = false)
        running = true
        currentHost = host
        currentUid = cleanUid
        currentToken = cleanToken
        scope.launch {
            if (!connectOnce()) scheduleReconnect()
        }
    }

    fun subscribe(serial: String, setAsActive: Boolean = false) {
        val sn = serial.trim()
        if (sn.isBlank()) return
        if (setAsActive) activeSerial = sn
        subscribedSerials.add(sn)
        if (isConnected) {
            scope.launch {
                subscribeOne(sn)
                sendPushAll(sn)
            }
        }
    }

    fun setActiveSerial(serial: String?) {
        activeSerial = serial?.trim()?.takeIf { it.isNotBlank() }
        activeSerial?.let { sn ->
            subscribedSerials.add(sn)
            if (isConnected) {
                scope.launch {
                    subscribeOne(sn)
                    sendPushAll(sn)
                }
            }
        }
    }

    fun requestPushAll(serial: String) {
        val sn = serial.trim()
        if (sn.isBlank()) return
        scope.launch { sendPushAll(sn) }
    }

    private fun connectOnce(): Boolean {
        try {
            client?.disconnect()
        } catch (_: Exception) {}
        client = null
        isConnected = false

        val host = currentHost
        val uid = currentUid
        val token = currentToken
        if (host.isBlank() || uid.isBlank() || token.isBlank()) return false

        return try {
            val auth =
                Mqtt3SimpleAuth
                    .builder()
                    .username("u_$uid")
                    .password(token.toByteArray(Charsets.UTF_8))
                    .build()
            val randomHex = java.lang.Long.toHexString(java.security.SecureRandom().nextLong())
            val c =
                MqttClient
                    .builder()
                    .useMqttVersion3()
                    .identifier("u_${uid}_$randomHex")
                    .serverHost(host)
                    .serverPort(BambuCloudClient.MQTT_PORT)
                    .sslWithDefaultConfig()
                    .addDisconnectedListener {
                        isConnected = false
                        if (running) {
                            _printStatuses.value =
                                _printStatuses.value.mapValues { (_, st) -> st.copy(live = false) }
                            scheduleReconnect()
                        }
                    }.buildAsync()
            client = c
            c
                .connectWith()
                .cleanSession(true)
                .keepAlive(60)
                .simpleAuth(auth)
                .send()
                .get(12, TimeUnit.SECONDS)

            isConnected = true
            Log.i(TAG, "Bambu Cloud MQTT connected to $host as u_$uid")
            applySubscriptions()
            startPeriodicPushAll()
            true
        } catch (e: Exception) {
            Log.w(TAG, "Bambu Cloud MQTT connect failed: ${e.message}")
            isConnected = false
            try {
                client?.disconnect()
            } catch (_: Exception) {}
            client = null
            false
        }
    }

    private fun applySubscriptions() {
        for (sn in subscribedSerials.toList()) {
            subscribeOne(sn)
            sendPushAll(sn)
        }
    }

    private fun subscribeOne(serial: String) {
        val c = client ?: return
        if (!isConnected) return
        try {
            c
                .subscribeWith()
                .topicFilter("device/$serial/report")
                .callback { pub -> handleReport(serial, String(pub.payloadAsBytes, Charsets.UTF_8)) }
                .send()
                .get(8, TimeUnit.SECONDS)
        } catch (e: Exception) {
            Log.d(TAG, "Bambu Cloud subscribe $serial failed: ${e.message}")
        }
    }

    private fun startPeriodicPushAll() {
        pollJob?.cancel()
        pollJob =
            scope.launch {
                while (isActive && running) {
                    delay(60_000L)
                    if (!isActive || !running || !isConnected) continue
                    val target = activeSerial
                    if (target != null) {
                        sendPushAll(target)
                    }
                }
            }
    }

    private fun scheduleReconnect() {
        if (!running || reconnectJob?.isActive == true) return
        reconnectJob =
            scope.launch {
                val backoffs = longArrayOf(3_000, 6_000, 12_000, 20_000, 30_000)
                var attempt = 0
                while (isActive && running) {
                    delay(backoffs[minOf(attempt, backoffs.lastIndex)])
                    if (!running) break
                    if (connectOnce()) break
                    attempt++
                }
            }
    }

    internal fun handleReport(
        serial: String,
        raw: String,
    ) {
        val root =
            try {
                JSONObject(raw)
            } catch (_: Exception) {
                return
            }
        val printObj = root.optJSONObject("print") ?: return

        // Detect firmware command-signing rejection (post-2025 Authorization Control).
        detectCommandRejection(printObj)?.let { err ->
            _commandError.value = err
        }

        LanPrintMonitorBambu.parseBambuAmsFilament(printObj)?.let { info ->
            _filaments.value = _filaments.value + (serial to info)
        }
        val existing = _printStatuses.value[serial] ?: PrintStatus()
        val merged = LanPrintMonitorBambu.mergeBambuStatus(existing, printObj)
        _printStatuses.value = _printStatuses.value + (serial to merged)
    }

    private fun publishRequest(
        serial: String,
        payload: JSONObject,
    ) {
        val sn = serial.trim()
        val c = client ?: return
        if (sn.isBlank() || !isConnected) return
        scope.launch {
            try {
                c
                    .publishWith()
                    .topic("device/$sn/request")
                    .payload(payload.toString().toByteArray(Charsets.UTF_8))
                    .send()
                    .get(8, TimeUnit.SECONDS)
            } catch (e: Exception) {
                Log.w(TAG, "Bambu Cloud publish to $sn failed: ${e.message}")
            }
        }
    }

    private fun sendPushAll(serial: String) {
        publishRequest(
            serial,
            JSONObject().put(
                "pushing",
                JSONObject()
                    .put("sequence_id", seq.getAndIncrement().toString())
                    .put("command", "pushall")
                    .put("version", 1)
                    .put("push_target", 1),
            ),
        )
    }

    private fun publishPrintCmd(
        serial: String,
        cmd: String,
        param: String,
    ) {
        publishRequest(
            serial,
            JSONObject().put(
                "print",
                JSONObject()
                    .put("sequence_id", seq.getAndIncrement().toString())
                    .put("command", cmd)
                    .put("param", param),
            ),
        )
    }

    fun pausePrint(serial: String) = publishPrintCmd(serial, "pause", "")

    fun resumePrint(serial: String) = publishPrintCmd(serial, "resume", "")

    fun stopPrint(serial: String) = publishPrintCmd(serial, "stop", "")

    fun setTemperature(
        serial: String,
        extruder: Int?,
        bed: Int?,
    ) {
        val lines = mutableListOf<String>()
        if (extruder != null) lines.add("M104 S${extruder.coerceAtLeast(0)}")
        if (bed != null) lines.add("M140 S${bed.coerceAtLeast(0)}")
        if (lines.isEmpty()) return
        publishPrintCmd(serial, "gcode_line", lines.joinToString("\n") + "\n")
    }

    fun setFanSpeed(
        serial: String,
        target: String,
        speed: Int,
    ) {
        val pNum =
            when (target) {
                "fan" -> 1
                "aux_fan" -> 2
                "box_fan" -> 3
                else -> return
            }
        publishPrintCmd(serial, "gcode_line", "M106 P$pNum S${speed.coerceIn(0, 255)}\n")
    }

    fun setPrintSpeed(
        serial: String,
        mode: Int,
        percent: Int? = null,
    ) {
        val lvl =
            when {
                percent != null ->
                    when {
                        percent <= 75 -> 1
                        percent <= 112 -> 2
                        percent <= 145 -> 3
                        else -> 4
                    }
                else -> (mode.coerceIn(0, 3) + 1)
            }
        publishPrintCmd(serial, "print_speed", lvl.toString())
    }

    fun setLight(
        serial: String,
        on: Boolean,
    ) {
        publishRequest(
            serial,
            JSONObject().put(
                "system",
                JSONObject()
                    .put("sequence_id", seq.getAndIncrement().toString())
                    .put("command", "ledctrl")
                    .put("led_node", "chamber_light")
                    .put("led_mode", if (on) "on" else "off")
                    .put("led_on_time", 500)
                    .put("led_off_time", 500)
                    .put("loop_times", 0)
                    .put("interval_time", 0),
            ),
        )
    }

    fun stop(clearSubscriptions: Boolean = true) {
        running = false
        isConnected = false
        pollJob?.cancel()
        reconnectJob?.cancel()
        pollJob = null
        reconnectJob = null
        try {
            client?.disconnect()
        } catch (_: Exception) {}
        client = null
        if (clearSubscriptions) {
            subscribedSerials.clear()
            activeSerial = null
            _printStatuses.value = emptyMap()
            _filaments.value = emptyMap()
        }
    }

    companion object {
        private const val TAG = "BambuCloudMqtt"

        /**
         * Detects when a Bambu printer running Authorization Control firmware rejects an unsigned
         * MQTT control command (`err_code` `0x05024007` = 84033543 or `reason` containing
         * `"verify failed"`).
         */
        fun detectCommandRejection(printObj: JSONObject): String? {
            val result = printObj.optString("result", "").lowercase()
            if (result != "failed" && result != "fail") return null
            val reason = printObj.optString("reason", "")
            val errCode = printObj.optLong("err_code", 0L)
            return when {
                errCode == 0x05024007L ||
                    errCode == 0x05024009L ||
                    reason.contains("verify", ignoreCase = true) ||
                    reason.contains("auth", ignoreCase = true) ->
                    AppStrings.get(R.string.cl_bambu_auth_control_required)

                reason.isNotBlank() && !reason.equals("success", ignoreCase = true) ->
                    AppStrings.get(R.string.cl_printer_rejected_command, reason)

                else -> null
            }
        }
    }
}
