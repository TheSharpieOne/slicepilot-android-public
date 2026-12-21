package world.yemyat.slicepilot.cloud

import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R
import android.util.Log
import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.MqttClientSslConfig
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient
import com.hivemq.client.mqtt.mqtt3.exceptions.Mqtt3ConnAckException
import com.hivemq.client.mqtt.mqtt3.message.auth.Mqtt3SimpleAuth
import com.hivemq.client.mqtt.mqtt3.message.connect.connack.Mqtt3ConnAckReturnCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.ManagerFactoryParameters
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.TrustManagerFactorySpi

/**
 * Anycubic LAN Mode (Kobra X / Kobra S1 / Kobra 3 stock firmware): live monitor, controls, probe,
 * discovery and upload/print, matched against what Anycubic Slicer Next 2.0.0.7 itself does and the
 * community clients verified on a Kobra X (kobracontrol, kobra-x-mcp, kobra-lan-cli). Same protocol as
 * iOS `AnycubicLan.swift`.
 *
 * 1. `GET http://<ip>:18910/info` -> `token` (32 chars), `ctrlInfoUrl`, `modelId`, `cn`, `ctrlType`.
 * 2. `POST /ctrl?ts&nonce&sign&did`, `sign = md5(md5(token[0:16]) + ts + nonce)`, `did` random.
 * 3. AES-128-CBC decrypt `data.info` (key `token[16:32]`, IV `data.token`) -> `broker`
 *    (`mqtts://host:port`), `username`, `password`, `deviceId`, `modeId`, `devicecrt`, `devicepk`.
 * 4. MQTT 3.1.1 over mutual TLS on the broker port (9883), client certificate = `devicecrt`/`devicepk`.
 *    Subscribe `anycubic/anycubicCloud/v1/printer/public/<modelId>/<deviceId>/#`,
 *    publish `anycubic/anycubicCloud/v1/{slicer|web}/printer/<modelId>/<deviceId>/<type>`.
 * 5. Upload: multipart POST to `info/report` `urls.fileUploadurl`.
 * 6. Camera: `info/report` `urls.rtspUrl` = HTTP-FLV `http://<ip>:18088/live/<token>` ([HttpFlvCamera]).
 * 7. Discovery: SSDP `ST: ac:3dprinter:fdm` (a Kobra X answers with an empty datagram) plus a /24
 *    sweep of `:18910`.
 */
class LanPrintMonitorAnycubic : PrintMonitor {

    data class LanCredentials(
        val host: String,
        val infoPort: Int,
        val mqttPort: Int,
        val username: String,
        val password: String,
        /** Topic id: the decrypted `deviceId` (not `/info`'s `cn`). */
        val deviceId: String,
        /** Topic model id: `/info` `modelId`, else the decrypted `modeId`. */
        val modelId: String,
        /** Stable printer id for the app (`/info` `cn`, else `deviceId`). */
        val serial: String,
        val modelName: String,
        val deviceName: String,
        val deviceCertPem: String? = null,
        val deviceKeyPem: String? = null,
    ) {
        val isKobraX: Boolean get() = modelId == "20030" || modelName.contains("kobra x", ignoreCase = true)
    }

    class AnycubicLanException(message: String) : Exception(message)

    internal data class PrintStartReply(val state: String, val code: Int)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow<PrintStatus?>(null)
    override val status: StateFlow<PrintStatus?> = _status.asStateFlow()

    private val _filament = MutableStateFlow<FilamentInfo?>(null)
    val filament: StateFlow<FilamentInfo?> = _filament.asStateFlow()

    @Volatile private var client: Mqtt3AsyncClient? = null
    @Volatile private var creds: LanCredentials? = null
    private var pollJob: Job? = null
    private var reconnectJob: Job? = null
    @Volatile private var running = false

    /**
     * Serialises [start] and reconnects, and [generation] (bumped by [shutdown]) retires a connect that
     * was superseded mid-flight: the Printer screen and a print start both call [start], and without
     * this the first connect finished after the second had begun and leaked a live MQTT session - one
     * LAN client slot of the printer (`/ctrl` code 19002 when they run out).
     */
    private val connectMutex = Mutex()
    @Volatile private var generation = 0
    @Volatile private var configuredPort: Int = DEFAULT_INFO_PORT
    @Volatile private var currentHost: String = ""
    @Volatile private var currentPort: Int = DEFAULT_INFO_PORT
    @Volatile private var activeTaskId: String = "-1"
    @Volatile private var cameraUrl: String? = null
    @Volatile private var cameraWanted = false
    @Volatile private var lightType = 3

    /** Last connection error, for the UI (handshake refused, MQTT refused, ...). */
    @Volatile var lastError: String? = null
        private set

    private val uploadUrl = AtomicReference<String?>(null)
    private val printReply = AtomicReference<PrintStartReply?>(null)

    fun configurePort(port: Int) {
        configuredPort = if (port in 1..65535) port else DEFAULT_INFO_PORT
    }

    override val cameraNeedsArm: Boolean get() = true
    override val cameraWarmupMs: Long get() = 0L

    /** `flv+http://<ip>:18088/live/<token>` once `info/report` announced it. */
    override fun cameraStreamUrl(ip: String): String {
        cameraUrl?.let { return "flv+$it" }
        val (h, _) = LanPrintMonitorMoonraker.parseHostAndPort(ip)
        return "flv+http://${h.ifBlank { currentHost }}:$CAMERA_PORT/live/"
    }

    /** The camera address only arrives in `info/report`, after `video/startCapture`. */
    override suspend fun awaitCameraReady(timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + maxOf(timeoutMs, 8_000L)
        var nextQuery = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < deadline && cameraUrl == null) {
            if (System.currentTimeMillis() > nextQuery) {
                sendCommand("info", "query")
                nextQuery = System.currentTimeMillis() + 2_000L
            }
            delay(200)
        }
    }

    override suspend fun start(ip: String, serial: String, accessCode: String): Boolean =
        withContext(Dispatchers.IO) {
            val (parsedHost, parsedPort) = LanPrintMonitorMoonraker.parseHostAndPort(ip)
            if (parsedHost.isBlank()) return@withContext false
            connectMutex.withLock {
                shutdown()
                running = true
                currentHost = parsedHost
                currentPort = parsedPort ?: configuredPort
                _status.value = PrintStatus(state = PrintJobState.CONNECTING)
                live = this@LanPrintMonitorAnycubic
                val gen = generation
                val ok = connectOnce(gen)
                if (!ok) scheduleReconnect()
                ok
            }
        }

    private fun current(gen: Int) = running && gen == generation

    private suspend fun connectOnce(gen: Int): Boolean {
        try { client?.disconnect() } catch (_: Exception) {}
        client = null
        return try {
            val cr = fetchCredentials(currentHost, currentPort)
            if (!current(gen)) return false
            val c = connectMqtt(
                cr,
                onMessage = { topic, raw -> if (gen == generation) handleMessage(topic, raw) },
                onDisconnect = {
                    if (current(gen)) {
                        client = null
                        _status.value?.let { _status.value = it.copy(live = false) }
                        scheduleReconnect()
                    }
                },
            )
            if (!current(gen)) {
                try { c.disconnect() } catch (_: Exception) {}
                return false
            }
            creds = cr
            client = c
            lightType = if (cr.isKobraX) 3 else 2
            lastError = null

            sendCommand("info", "query")
            sendCommand("tempature", "query")
            sendCommand("multiColorBox", "getInfo")
            sendCommand("light", "query")
            sendCommand("fan", "query")
            if (cameraWanted) sendCommand("video", "startCapture")

            pollJob?.cancel()
            pollJob = scope.launch {
                var tick = 0
                while (isActive && current(gen)) {
                    delay(8_000L)
                    if (!isActive || !current(gen) || client == null) break
                    sendCommand("info", "query")
                    sendCommand("tempature", "query")
                    if (tick % 4 == 0) sendCommand("multiColorBox", "getInfo")
                    tick++
                }
            }
            true
        } catch (e: Exception) {
            lastError = e.message
            Log.d(TAG, "Anycubic connect failed: ${e.message}")
            false
        }
    }

    private fun scheduleReconnect() {
        if (!running || reconnectJob?.isActive == true) return
        val gen = generation
        reconnectJob = scope.launch {
            val backoffs = longArrayOf(3000, 6000, 12000, 20000)
            var attempt = 0
            while (isActive && current(gen)) {
                delay(backoffs[minOf(attempt, backoffs.lastIndex)])
                val ok = connectMutex.withLock { if (!current(gen)) return@launch else connectOnce(gen) }
                if (ok) break
                attempt++
            }
        }
    }

    private fun sendCommand(type: String, action: String, data: JSONObject? = null, channel: String = "slicer") {
        val c = client ?: return
        val cr = creds ?: return
        scope.launch {
            try {
                c.publishWith()
                    .topic(publishTopic(cr, channel, type))
                    .payload(envelope(type, action, data))
                    .send()
                    .get(8, TimeUnit.SECONDS)
            } catch (e: Exception) {
                Log.d(TAG, "Anycubic publish $type/$action failed: ${e.message}")
            }
        }
    }

    private fun handleMessage(topic: String, raw: String) {
        val root = try { JSONObject(raw) } catch (_: Exception) { return }
        val data = root.optJSONObject("data") ?: JSONObject()
        notePrintJobMessage(root, uploadUrl, printReply)
        val parts = topic.split('/')
        val msgType = root.optString("type", "").ifBlank {
            if (parts.size >= 2 && parts.last() == "report") parts[parts.size - 2] else parts.lastOrNull().orEmpty()
        }
        if (msgType == "multiColorBox") {
            parseAceFilament(data)?.let { _filament.value = it }
            return
        }
        if (msgType.isBlank() || msgType == "response") return

        data.optJSONObject("urls")?.optString("rtspUrl", "")?.takeIf { it.startsWith("http") }?.let { cam ->
            cameraUrl = rewriteHost(cam, currentHost)
        }
        if (msgType == "light") {
            data.optJSONArray("lights")?.optJSONObject(0)?.let { l -> if (l.has("type")) lightType = l.optInt("type", lightType) }
        }
        val tid = data.optString("taskid", "").ifBlank { data.optJSONObject("project")?.optString("taskid", "").orEmpty() }
        if (tid.isNotBlank() && tid != "-1") activeTaskId = tid

        val code = if (root.has("code")) root.optInt("code") else null
        if (!data.has("state") && root.has("state")) data.put("state", root.opt("state"))
        _status.value = mergeAnycubicStatus(_status.value ?: PrintStatus(), msgType, data, code)
    }

    private val isPrintingNow: Boolean
        get() = _status.value?.state in setOf(PrintJobState.PRINTING, PrintJobState.PAUSED, PrintJobState.PAUSING, PrintJobState.RESUMING)

    override fun pausePrint() {
        _status.value?.let { _status.value = it.copy(state = PrintJobState.PAUSING) }
        sendCommand("print", "pause", JSONObject().put("taskid", activeTaskId))
    }

    override fun resumePrint() {
        _status.value?.let { _status.value = it.copy(state = PrintJobState.RESUMING) }
        sendCommand("print", "resume", JSONObject().put("taskid", activeTaskId))
    }

    override fun stopPrint() {
        _status.value?.let { _status.value = it.copy(state = PrintJobState.STOPPING) }
        sendCommand("print", "stop", JSONObject().put("taskid", activeTaskId))
    }

    override fun setTemperature(extruder: Int?, bed: Int?) {
        if (extruder == null && bed == null) return
        if (isPrintingNow) {
            val settings = JSONObject()
            if (extruder != null) settings.put("target_nozzle_temp", extruder.coerceAtLeast(0))
            if (bed != null) settings.put("target_hotbed_temp", bed.coerceAtLeast(0))
            sendCommand("print", "update", JSONObject().put("taskid", activeTaskId).put("settings", settings), channel = "web")
            return
        }
        // Idle: tempature/set, type 0 nozzle / 1 bed / 2 both (kobracontrol, Slicer Next Workbench).
        val cur = _status.value
        val kind = if (extruder != null && bed != null) 2 else if (extruder != null) 0 else 1
        sendCommand(
            "tempature",
            "set",
            JSONObject()
                .put("type", kind)
                .put("target_nozzle_temp", (extruder ?: cur?.nozzleTarget?.toInt() ?: 0).coerceAtLeast(0))
                .put("target_hotbed_temp", (bed ?: cur?.bedTarget?.toInt() ?: 0).coerceAtLeast(0)),
            channel = "web",
        )
    }

    override fun setFanSpeed(target: String, speed: Int) {
        val pct = (speed * 100 / 255).coerceIn(0, 100)
        fun update(key: String) = sendCommand(
            "print",
            "update",
            JSONObject().put("taskid", activeTaskId).put("settings", JSONObject().put(key, pct)),
            channel = "web",
        )
        when (target) {
            "fan" -> {
                sendCommand("fan", "setSpeed", JSONObject().put("fan_speed_pct", pct))
                if (isPrintingNow) update("fan_speed_pct")
            }
            "aux_fan" -> update("aux_fan_speed_pct")
            "box_fan" -> update("box_fan_level")
        }
    }

    override fun setPrintSpeed(mode: Int, percent: Int?) {
        // Anycubic print_speed_mode: 1 = Silent, 2 = Standard, 3 = Sport
        val acMode = percent?.let { if (it <= 75) 1 else if (it <= 120) 2 else 3 } ?: (mode.coerceIn(0, 2) + 1)
        sendCommand(
            "print",
            "update",
            JSONObject().put("taskid", activeTaskId).put("settings", JSONObject().put("print_speed_mode", acMode)),
            channel = "web",
        )
    }

    override fun setLight(on: Boolean) {
        sendCommand(
            "light",
            "control",
            JSONObject().put("type", lightType).put("status", if (on) 1 else 0).put("brightness", if (on) 100 else 0),
        )
        sendCommand("light", "query")
    }

    /** Camera on: `video/startCapture` plus an `info/query` so `urls.rtspUrl` arrives; off: `stopCapture`. */
    override fun setCamera(enable: Boolean) {
        cameraWanted = enable
        sendCommand("video", if (enable) "startCapture" else "stopCapture")
        if (enable) sendCommand("info", "query")
    }

    /**
     * Upload + start over this monitor's own MQTT session (the printer may accept only one LAN
     * session). Returns null when this monitor is not connected to [host], so the caller falls back
     * to a one-off session.
     */
    internal suspend fun uploadAndPrintLive(
        host: String,
        gcode: File,
        slots: List<PrintSlot>,
        bedLeveling: Boolean,
        onStatus: (String) -> Unit,
    ): CloudResult<Unit>? {
        val c = client ?: return null
        val cr = creds ?: return null
        if (!running || cr.host != host) return null
        return runPrint(cr, c, uploadUrl, printReply, gcode, slots, bedLeveling, onStatus)
    }

    override fun shutdown() {
        running = false
        generation++
        if (live === this) live = null
        pollJob?.cancel()
        reconnectJob?.cancel()
        pollJob = null
        reconnectJob = null
        try { client?.disconnect() } catch (_: Exception) {}
        client = null
        creds = null
        cameraUrl = null
        uploadUrl.set(null)
        _status.value = null
    }

    companion object {
        private const val TAG = "AnycubicLanMonitor"
        const val DEFAULT_INFO_PORT = 18910
        const val DEFAULT_MQTT_PORT = 9883
        const val CAMERA_PORT = 18088
        private const val TOPIC_BASE = "anycubic/anycubicCloud/v1"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private const val ALNUM = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"

        /** The connected live monitor, so a print can reuse its MQTT session. */
        @Volatile private var live: LanPrintMonitorAnycubic? = null

        internal fun md5Hex(input: String): String = md5Hex(input.toByteArray(Charsets.UTF_8))

        internal fun md5Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

        /** Compute Anycubic LAN `sign = md5(md5(token[0:16]) + ts + nonce)`. */
        internal fun computeSign(token: String, ts: String, nonce: String): String =
            md5Hex(md5Hex(token.take(16)) + ts + nonce)

        internal fun randomAlnum(n: Int): String = (1..n).map { ALNUM.random() }.joinToString("")

        /** Decrypt Anycubic AES-128-CBC `data.info` (base64) with key `token[16:32]` and IV `ivStr`. */
        internal fun decryptCtrlInfo(encryptedBase64: String, token: String, ivStr: String): String {
            val keyBytes = token.substring(16, 32).toByteArray(Charsets.UTF_8)
            val ivBytes = ivStr.take(16).padEnd(16, '0').toByteArray(Charsets.UTF_8)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(ivBytes))
            val raw = Base64.getMimeDecoder().decode(encryptedBase64)
            return String(cipher.doFinal(raw), Charsets.UTF_8)
        }

        /** `mqtts://192.168.1.5:9883` -> 9883. Only the port is used: the broker is always the printer itself. */
        internal fun brokerPort(broker: String?): Int? {
            val b = broker?.trim().orEmpty()
            if (b.isBlank()) return null
            return try { URI(b).port.takeIf { it in 1..65535 } } catch (_: Exception) { null }
        }

        /** Replaces the URL's host with [host] (the address we actually reached), keeping port/path/query. */
        internal fun rewriteHost(url: String, host: String): String =
            url.replace(Regex("""^https?://[^/:?#]+""")) { "http://$host" }

        internal fun subscribeTopic(cr: LanCredentials) = "$TOPIC_BASE/printer/public/${cr.modelId}/${cr.deviceId}/#"

        internal fun publishTopic(cr: LanCredentials, channel: String, type: String) =
            "$TOPIC_BASE/$channel/printer/${cr.modelId}/${cr.deviceId}/$type"

        internal fun envelope(type: String, action: String, data: JSONObject?): ByteArray =
            JSONObject()
                .put("type", type)
                .put("action", action)
                .put("timestamp", System.currentTimeMillis())
                .put("msgid", UUID.randomUUID().toString())
                .put("data", data ?: JSONObject.NULL)
                .toString()
                .toByteArray(Charsets.UTF_8)

        private fun http(connectS: Long = 5, readS: Long = 6) =
            SharedHttpClient.base.newBuilder()
                .connectTimeout(connectS, TimeUnit.SECONDS)
                .readTimeout(readS, TimeUnit.SECONDS)
                .build()

        /** `GET /info` alone: the JSON when `host:port` is an Anycubic LAN Mode printer, else null. */
        internal fun fetchInfo(host: String, port: Int, timeoutS: Long = 6): JSONObject? =
            try {
                http(timeoutS, timeoutS).newCall(Request.Builder().url("http://$host:$port/info").get().build()).execute().use { r ->
                    if (!r.isSuccessful) return null
                    val j = JSONObject(r.body?.string().orEmpty())
                    if (j.optString("token", "").length < 32) null else j
                }
            } catch (_: Exception) {
                null
            }

        /** `/info` + `/ctrl` handshake -> decrypted MQTT credentials. Throws [AnycubicLanException] with a user-facing reason. */
        fun fetchCredentials(host: String, infoPort: Int = DEFAULT_INFO_PORT): LanCredentials {
            val info = fetchInfo(host, infoPort)
                ?: throw AnycubicLanException(AppStrings.get(R.string.lan_any_no_printer, host, infoPort))
            val token = info.optString("token")

            // `/ctrl` is always asked of the address we reached; only the path of `ctrlInfoUrl` is used.
            val path = try {
                URI(info.optString("ctrlInfoUrl", "")).path?.takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            } ?: "/ctrl"
            val ts = System.currentTimeMillis().toString()
            val nonce = randomAlnum(6).lowercase()
            val did = randomAlnum(32)
            val url = "http://$host:$infoPort$path?ts=$ts&nonce=$nonce&sign=${computeSign(token, ts, nonce)}&did=$did"
            val body = try {
                http(5, 8).newCall(Request.Builder().url(url).post(ByteArray(0).toRequestBody(JSON_MEDIA)).build()).execute().use { r ->
                    if (!r.isSuccessful) throw AnycubicLanException(AppStrings.get(R.string.lan_any_handshake_refused, r.code))
                    r.body?.string().orEmpty()
                }
            } catch (e: AnycubicLanException) {
                throw e
            } catch (e: Exception) {
                throw AnycubicLanException(AppStrings.get(R.string.lan_any_handshake_failed, e.message ?: e.javaClass.simpleName))
            }
            val root = try { JSONObject(body) } catch (_: Exception) {
                throw AnycubicLanException(AppStrings.get(R.string.lan_any_handshake_unreadable))
            }
            val code = root.optInt("code", 200)
            if (code == 19002) {
                throw AnycubicLanException(AppStrings.get(R.string.lan_any_too_many_clients))
            }
            val dObj = root.optJSONObject("data")
            val enc = dObj?.optString("info", "").orEmpty()
            val iv = dObj?.optString("token", "").orEmpty()
            val dec = try {
                if (enc.isBlank() || iv.isBlank()) null else JSONObject(decryptCtrlInfo(enc, token, iv))
            } catch (_: Exception) {
                null
            } ?: throw AnycubicLanException(
                AppStrings.get(
                    R.string.lan_any_handshake_rejected,
                    root.optString("msg", "").ifBlank { root.optString("message", "").ifBlank { "code $code" } },
                ),
            )
            return credentialsFrom(host, infoPort, info, dec)
        }

        /** Builds [LanCredentials] from `/info` and the decrypted `/ctrl` payload. */
        internal fun credentialsFrom(host: String, infoPort: Int, info: JSONObject, dec: JSONObject): LanCredentials {
            fun s(o: JSONObject, k: String) = o.optString(k, "").takeIf { it.isNotBlank() && it != "null" }
            val deviceId = s(dec, "deviceId") ?: s(dec, "device_id") ?: s(info, "deviceId") ?: s(info, "cn")
                ?: throw AnycubicLanException(AppStrings.get(R.string.lan_any_no_device_id))
            val modelId = s(info, "modelId") ?: s(dec, "modeId") ?: s(dec, "modelId")
                ?: throw AnycubicLanException(AppStrings.get(R.string.lan_any_no_model_id))
            val modelName = s(info, "modelName") ?: s(dec, "modelName") ?: "Anycubic Kobra"
            return LanCredentials(
                host = host,
                infoPort = infoPort,
                mqttPort = brokerPort(s(dec, "broker")) ?: dec.optInt("mqtt_port", 0).takeIf { it in 1..65535 } ?: DEFAULT_MQTT_PORT,
                username = s(dec, "username").orEmpty(),
                password = s(dec, "password").orEmpty(),
                deviceId = deviceId,
                modelId = modelId,
                serial = s(info, "cn") ?: deviceId,
                modelName = modelName,
                deviceName = s(info, "deviceName") ?: modelName,
                deviceCertPem = s(dec, "devicecrt"),
                deviceKeyPem = s(dec, "devicepk"),
            )
        }

        private fun sslConfig(kmf: KeyManagerFactory?): MqttClientSslConfig {
            val tmf = object : TrustManagerFactory(
                object : TrustManagerFactorySpi() {
                    override fun engineInit(ks: java.security.KeyStore?) {}
                    override fun engineInit(spec: ManagerFactoryParameters?) {}
                    override fun engineGetTrustManagers(): Array<TrustManager> = arrayOf(LanPrintMonitorBambu.trustAllTrustManager())
                },
                null,
                "LAN",
            ) {}
            val b = MqttClientSslConfig.builder().trustManagerFactory(tmf).hostnameVerifier { _, _ -> true }
            return (if (kmf != null) b.keyManagerFactory(kmf) else b).build()
        }

        private fun Throwable.chainText(): String =
            generateSequence(this) { it.cause }.take(5).mapNotNull { it.message }.joinToString(" / ")

        /**
         * Opens the MQTT/TLS session. Presents the printer-issued client certificate when the handshake
         * carried one, retries a refused port a few times (the broker can lag the handshake), and only
         * as a last resort tries without a client certificate (older firmware).
         */
        internal suspend fun connectMqtt(
            cr: LanCredentials,
            onMessage: (String, String) -> Unit,
            onDisconnect: (() -> Unit)? = null,
        ): Mqtt3AsyncClient {
            var kmf: KeyManagerFactory? = null
            var identityError: String? = null
            if (cr.deviceCertPem != null && cr.deviceKeyPem != null) {
                try {
                    kmf = PemClientKeys.keyManagerFactory(cr.deviceCertPem, cr.deviceKeyPem)
                } catch (e: Exception) {
                    identityError = e.message ?: e.javaClass.simpleName
                    Log.d(TAG, "client identity unavailable: $identityError")
                }
            }
            val clientId = "slicepilot-${randomAlnum(12).lowercase()}"
            val attempts = mutableListOf(kmf, kmf, kmf)
            if (kmf != null) attempts.add(null)
            var lastError: Throwable? = null
            for ((i, km) in attempts.withIndex()) {
                val connected = AtomicBoolean(false)
                val c = MqttClient.builder()
                    .useMqttVersion3()
                    .identifier(clientId)
                    .serverHost(cr.host)
                    .serverPort(cr.mqttPort)
                    .sslConfig(sslConfig(km))
                    .addDisconnectedListener { if (connected.getAndSet(false)) onDisconnect?.invoke() }
                    .buildAsync()
                try {
                    withContext(Dispatchers.IO) {
                        c.connectWith()
                            .cleanSession(true)
                            .keepAlive(30)
                            .simpleAuth(
                                Mqtt3SimpleAuth.builder().username(cr.username).password(cr.password.toByteArray(Charsets.UTF_8)).build(),
                            )
                            .send()
                            .get(10, TimeUnit.SECONDS)
                        c.subscribeWith()
                            .topicFilter(subscribeTopic(cr))
                            .callback { pub -> onMessage(pub.topic.toString(), String(pub.payloadAsBytes, Charsets.UTF_8)) }
                            .send()
                            .get(8, TimeUnit.SECONDS)
                    }
                    connected.set(true)
                    Log.d(TAG, "MQTT connected to ${cr.host}:${cr.mqttPort} (client cert: ${km != null})")
                    return c
                } catch (e: Exception) {
                    try { c.disconnect() } catch (_: Exception) {}
                    lastError = e
                    val text = e.chainText()
                    Log.d(TAG, "MQTT attempt ${i + 1} on ${cr.host}:${cr.mqttPort} failed: $text")
                    val connAck = generateSequence<Throwable>(e) { it.cause }.filterIsInstance<Mqtt3ConnAckException>().firstOrNull()
                    val rc = connAck?.mqttMessage?.returnCode
                    if (rc == Mqtt3ConnAckReturnCode.NOT_AUTHORIZED || rc == Mqtt3ConnAckReturnCode.BAD_USER_NAME_OR_PASSWORD) break
                    if (text.contains("refused", ignoreCase = true) && i < 2) delay(1500)
                }
            }
            val desc = lastError?.chainText()?.ifBlank { null } ?: lastError?.javaClass?.simpleName ?: "unknown error"
            if (desc.contains("refused", ignoreCase = true)) {
                throw AnycubicLanException(
                    AppStrings.get(R.string.lan_any_connection_refused, cr.mqttPort, desc),
                )
            }
            if (identityError != null) throw AnycubicLanException(AppStrings.get(R.string.lan_any_connection_failed_cert, desc, identityError))
            throw AnycubicLanException(AppStrings.get(R.string.lan_any_connection_failed, desc))
        }

        // ---------------- Probe / discovery ----------------

        suspend fun probe(rawHost: String): CloudResult<LanPrintManager.DiscoveredPrinter> =
            withContext(Dispatchers.IO) {
                val (host, explicitPort) = LanPrintMonitorMoonraker.parseHostAndPort(rawHost)
                if (host.isBlank()) return@withContext CloudResult.Err(AppStrings.get(R.string.lan_err_enter_host))
                val port = explicitPort ?: DEFAULT_INFO_PORT
                val cr = try {
                    fetchCredentials(host, port)
                } catch (e: Exception) {
                    return@withContext CloudResult.Err(e.message ?: AppStrings.get(R.string.lan_any_no_printer, host, port))
                }
                CloudResult.Ok(
                    LanPrintManager.DiscoveredPrinter(
                        ip = host,
                        serial = cr.serial.ifBlank { "anycubic:$host:$port" },
                        model = cr.modelName,
                        name = cr.deviceName,
                        lanMode = true,
                        needsAccessCode = false,
                        protocol = PrinterProtocol.ANYCUBIC_LAN,
                        port = port,
                    ),
                )
            }

        internal fun discoveredPrinter(host: String, info: JSONObject): LanPrintManager.DiscoveredPrinter? {
            val ctrlType = info.optString("ctrlType", "")
            if (ctrlType.isNotBlank() && !ctrlType.equals("lan", ignoreCase = true)) return null
            val serial = info.optString("cn", "").ifBlank { info.optString("deviceId", "") }
            val model = info.optString("modelName", "").ifBlank { "Anycubic Kobra" }
            return LanPrintManager.DiscoveredPrinter(
                ip = host,
                serial = serial.ifBlank { "anycubic:$host:$DEFAULT_INFO_PORT" },
                model = model,
                name = info.optString("deviceName", "").ifBlank { model },
                lanMode = true,
                needsAccessCode = false,
                protocol = PrinterProtocol.ANYCUBIC_LAN,
                port = DEFAULT_INFO_PORT,
            )
        }

        /** SSDP (as Anycubic Slicer Next) plus a `/24` sweep of `:18910`, confirmed with `/info`. */
        suspend fun discover(timeoutMs: Long = 2500): List<LanPrintManager.DiscoveredPrinter> =
            withContext(Dispatchers.IO) {
                coroutineScope {
                    val ssdp = async { ssdpCandidates(timeoutMs) }
                    val sweep = async { sweepCandidates(minOf(timeoutMs, 1500L).toInt()) }
                    val hosts = (ssdp.await() + sweep.await()).toSet()
                    hosts.map { h -> async { fetchInfo(h, DEFAULT_INFO_PORT, 3)?.let { discoveredPrinter(h, it) } } }
                        .awaitAll()
                        .filterNotNull()
                        .associateBy { it.serial }
                        .values
                        .toList()
                }
            }

        /**
         * Senders that answer an `ac:3dprinter` M-SEARCH. A Kobra X (fw 2.0.2.8) answers with one empty
         * datagram, so an empty reply, or a reply naming `ac:3dprinter` / `:18910/`, makes a candidate.
         */
        internal fun ssdpCandidates(timeoutMs: Long): List<String> {
            val found = LinkedHashSet<String>()
            val socket = try { DatagramSocket() } catch (_: Exception) { return emptyList() }
            try {
                socket.soTimeout = 300
                val group = InetAddress.getByName("239.255.255.250")
                fun send(st: String) {
                    val msg = "M-SEARCH * HTTP/1.1\r\nHost: 239.255.255.250:1900\r\nST: $st\r\nMan: \"ssdp:discover\"\r\nMX: 2\r\n\r\n"
                        .toByteArray(Charsets.UTF_8)
                    try { socket.send(DatagramPacket(msg, msg.size, group, 1900)) } catch (_: Exception) {}
                }
                val buf = ByteArray(2048)
                val deadline = System.currentTimeMillis() + timeoutMs
                var sends = 0
                var lastSend = 0L
                while (System.currentTimeMillis() < deadline) {
                    if (sends < 3 && System.currentTimeMillis() - lastSend > 600) {
                        send("ac:3dprinter:fdm")
                        send("ac:3dprinter:")
                        sends++
                        lastSend = System.currentTimeMillis()
                    }
                    try {
                        val p = DatagramPacket(buf, buf.size)
                        socket.receive(p)
                        val text = String(p.data, 0, p.length, Charsets.UTF_8)
                        if (p.length == 0 || text.contains("ac:3dprinter") || text.contains(":18910/")) {
                            p.address?.hostAddress?.let { if (found.size < 16) found.add(it) }
                        }
                    } catch (_: SocketTimeoutException) {
                    } catch (_: Exception) {
                    }
                }
            } finally {
                socket.close()
            }
            return found.toList()
        }

        /** This device's own Wi-Fi/Ethernet /24 (private IPv4 only), minus itself. */
        internal fun localSubnetHosts(): List<String> {
            val out = LinkedHashSet<String>()
            val seen = HashSet<Int>()
            try {
                for (iface in NetworkInterface.getNetworkInterfaces()) {
                    if (!iface.isUp || iface.isLoopback) continue
                    val name = iface.name.orEmpty()
                    if (!(name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("en"))) continue
                    for (addr in iface.inetAddresses) {
                        if (addr !is Inet4Address || !addr.isSiteLocalAddress) continue
                        val b = addr.address
                        val ip = ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or
                            ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
                        val net = ip and 0xFFFFFF00.toInt()
                        if (!seen.add(net)) continue
                        for (h in 1..254) {
                            val v = net or h
                            if (v == ip) continue
                            out.add("${(v ushr 24) and 0xFF}.${(v ushr 16) and 0xFF}.${(v ushr 8) and 0xFF}.${v and 0xFF}")
                        }
                    }
                }
            } catch (_: Exception) {
            }
            return out.toList()
        }

        internal suspend fun sweepCandidates(timeoutMs: Int): List<String> = coroutineScope {
            val hosts = localSubnetHosts()
            if (hosts.isEmpty()) return@coroutineScope emptyList()
            val gate = Semaphore(64)
            hosts.map { h ->
                async(Dispatchers.IO) {
                    gate.withPermit {
                        try {
                            Socket().use { s -> s.connect(InetSocketAddress(h, DEFAULT_INFO_PORT), timeoutMs) }
                            h
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }

        // ---------------- Status ----------------

        fun parseAceFilament(data: JSONObject): FilamentInfo? {
            val boxes = data.optJSONArray("multi_color_box") ?: return null
            val trays = mutableListOf<LoadedTray>()
            for (b in 0 until boxes.length()) {
                val box = boxes.optJSONObject(b) ?: continue
                val boxId = box.optInt("id", b)
                val slots = box.optJSONArray("slots") ?: continue
                for (s in 0 until slots.length()) {
                    val slot = slots.optJSONObject(s) ?: continue
                    val status = if (slot.has("status")) slot.optInt("status") else slot.optInt("slot_status", 0)
                    if (status == 4) continue // 4 = empty, 5 = loaded
                    val type = slot.optString("type", "").trim().ifBlank { slot.optString("material_name", "").trim() }.ifBlank { "PLA" }
                    val colorArr = slot.optJSONArray("color")
                    val colorHex = if (colorArr != null && colorArr.length() >= 3) {
                        String.format("#%02X%02X%02X", colorArr.optInt(0).coerceIn(0, 255), colorArr.optInt(1).coerceIn(0, 255), colorArr.optInt(2).coerceIn(0, 255))
                    } else {
                        null
                    }
                    trays.add(LoadedTray(trayId = slot.optInt("index", s), name = type, type = type, colorHex = colorHex, canvasId = boxId))
                }
            }
            if (trays.isEmpty()) return null
            val first = trays.first()
            return FilamentInfo(present = true, name = first.name, colorHex = first.colorHex, trays = trays)
        }

        internal val PREPARING_STATES = setOf(
            "checking", "preheating", "heating", "hotbed_heating", "nozzle_heating", "leveling", "auto_leveling",
            "ace_filament_unfeeding", "ace_filament_feeding", "nozzle_purging", "nozzle_wiping", "nozzle_cooling",
            "z_offset_calibrating", "frequency_sweeping", "flow_calibrating", "init", "downloading",
        )

        fun mergeAnycubicStatus(base: PrintStatus, msgType: String, data: JSONObject, code: Int? = null): PrintStatus {
            val project = data.optJSONObject("project")
            val proj = project ?: data
            val raw = proj.optString("state", "").ifBlank { data.optString("state", "") }.lowercase()
            val okCode = code == null || code == 0 || code == 200
            val mapped: PrintJobState? = when (raw) {
                "printing", "resumed" -> PrintJobState.PRINTING
                "resuming" -> PrintJobState.RESUMING
                "pausing" -> PrintJobState.PAUSING
                "pause", "paused" -> PrintJobState.PAUSED
                "finished", "completed", "complete" -> PrintJobState.COMPLETED
                "stoped", "stopped", "cancelled", "canceled" -> if (okCode) PrintJobState.STOPPED else PrintJobState.ERROR
                "stoping", "stopping" -> PrintJobState.STOPPING
                "failed", "error" -> if (msgType == "print") PrintJobState.ERROR else null
                "free", "idle" -> PrintJobState.IDLE
                "busy" -> if (project != null) PrintJobState.PRINTING else if (base.state == PrintJobState.CONNECTING) PrintJobState.IDLE else null
                else -> if (raw in PREPARING_STATES) PrintJobState.PRINTING else null
            }
            var state = if (mapped != null) LanPrintMonitor.latchState(mapped, base.state) else base.state
            if (state == PrintJobState.CONNECTING && msgType == "info") state = PrintJobState.IDLE
            val preparing = raw in PREPARING_STATES

            var s = base.copy(state = state, isLeveling = raw == "leveling" || raw == "auto_leveling", live = true)
            proj.optString("filename", "").substringAfterLast('/').takeIf { it.isNotBlank() }?.let { s = s.copy(filename = it) }
            if (!preparing) {
                if (proj.has("progress")) s = s.copy(progress = proj.optInt("progress", s.progress).coerceIn(0, 100))
                if (proj.has("curr_layer")) s = s.copy(currentLayer = proj.optInt("curr_layer", s.currentLayer).coerceAtLeast(0))
                if (proj.has("total_layers")) s = s.copy(totalLayer = proj.optInt("total_layers", s.totalLayer).coerceAtLeast(0))
                if (proj.has("print_time")) s = s.copy(elapsedSec = proj.optInt("print_time", 0).coerceAtLeast(0) * 60)
                if (proj.has("remain_time")) s = s.copy(remainingSec = proj.optInt("remain_time", 0).coerceAtLeast(0) * 60)
            }

            val temp = data.optJSONObject("temp") ?: if (msgType == "tempature") data else JSONObject()
            if (temp.has("curr_nozzle_temp")) s = s.copy(nozzleTemp = temp.optDouble("curr_nozzle_temp").toFloat())
            if (temp.has("target_nozzle_temp")) s = s.copy(nozzleTarget = temp.optDouble("target_nozzle_temp").toFloat())
            if (temp.has("curr_hotbed_temp")) s = s.copy(bedTemp = temp.optDouble("curr_hotbed_temp").toFloat())
            if (temp.has("target_hotbed_temp")) s = s.copy(bedTarget = temp.optDouble("target_hotbed_temp").toFloat())
            temp.optDouble("curr_chamber_temp", 0.0).takeIf { it > 0 }?.let { s = s.copy(chamberTemp = it.toFloat()) }

            val settings = data.optJSONObject("settings") ?: proj.optJSONObject("settings") ?: JSONObject()
            fun num(k: String): Int? = when {
                data.has(k) -> data.optInt(k)
                settings.has(k) -> settings.optInt(k)
                else -> null
            }
            num("fan_speed_pct")?.let { s = s.copy(partFanSpeed = (it * 255 / 100).coerceIn(0, 255)) }
            num("aux_fan_speed_pct")?.let { s = s.copy(auxFanSpeed = (it * 255 / 100).coerceIn(0, 255)) }
            num("box_fan_level")?.let { s = s.copy(boxFanSpeed = (it * 255 / 100).coerceIn(0, 255)) }

            if (msgType == "light") {
                val l = data.optJSONArray("lights")?.optJSONObject(0)
                if (l != null) {
                    s = s.copy(lightOn = l.optInt("status", 0) == 1)
                } else if (data.has("status")) {
                    s = s.copy(lightOn = data.optInt("status", 0) == 1)
                }
            }

            val sm = num("print_speed_mode")?.takeIf { it > 0 }
            if (sm != null) {
                s = s.copy(
                    speedMode = (sm - 1).coerceIn(0, 2),
                    speedModeReported = true,
                    reportedSpeedPercent = when (sm) { 1 -> 50; 3 -> 150; else -> 100 },
                )
            }
            if (s.state == PrintJobState.IDLE) s = s.copy(progress = 0, currentLayer = 0, elapsedSec = 0, remainingSec = null)
            return s
        }

        // ---------------- Upload + print ----------------

        /** `ams_index` per KX-Bridge / Kobralink: with the head hub (box -1) present, ACE slots start at 4. */
        internal fun amsIndex(canvasId: Int, trayId: Int, hubPresent: Boolean): Int =
            if (canvasId < 0) trayId else (if (hubPresent) 4 else 0) + canvasId * 4 + trayId

        /** Picks the upload address and `print/start` answers out of any report. */
        internal fun notePrintJobMessage(
            root: JSONObject,
            uploadUrl: AtomicReference<String?>,
            printReply: AtomicReference<PrintStartReply?>,
        ) {
            val data = root.optJSONObject("data")
            data?.optJSONObject("urls")?.optString("fileUploadurl", "")?.takeIf { it.isNotBlank() }?.let { uploadUrl.set(it) }
            if (root.optString("type") == "print" && root.optString("action") == "start") {
                val code = root.optInt("code", 200)
                val state = root.optString("state", "").ifBlank { data?.optString("state", "").orEmpty() }.lowercase()
                if (state.isNotBlank() || (code != 0 && code != 200)) printReply.set(PrintStartReply(state, code))
            }
        }

        /** `print/start` payload as kobracontrol sends it (verified on a Kobra X: `filepath "/"`, `taskid "-1"`). */
        internal fun printStartData(
            cr: LanCredentials,
            fname: String,
            md5: String,
            size: Long,
            slots: List<PrintSlot>,
            bedLeveling: Boolean,
        ): JSONObject {
            val hubPresent = slots.any { it.canvasId < 0 }
            val amsArr = JSONArray()
            for (s in slots) {
                val color = if (cr.isKobraX) JSONArray(listOf(255, 255, 255, 255)) else JSONArray(listOf(255, 255, 255))
                amsArr.put(
                    JSONObject()
                        .put("paint_index", s.t)
                        .put("ams_index", amsIndex(s.canvasId, s.trayId, hubPresent))
                        .put("paint_color", color)
                        .put("ams_color", color)
                        .put("material_type", "PLA"),
                )
            }
            return JSONObject()
                .put("taskid", "-1")
                .put("url", "")
                .put("filename", fname)
                .put("md5", md5)
                .put("filepath", "/")
                .put("filetype", 1)
                .put("project_type", 1)
                .put("filesize", size)
                .put("ams_settings", JSONObject().put("use_ams", amsArr.length() > 0).put("ams_box_mapping", amsArr))
                .put(
                    "task_settings",
                    JSONObject()
                        .put("auto_leveling", if (bedLeveling) 1 else 0)
                        .put("vibration_compensation", 0)
                        .put("flow_calibration", 0)
                        .put("dry_mode", 0)
                        .put("ai_settings", JSONObject().put("status", 0).put("count", 0).put("type", 1))
                        .put("timelapse", JSONObject().put("status", 0).put("count", 0).put("type", 64))
                        .put("drying_settings", JSONObject().put("status", 0).put("target_temp", 0).put("duration", 0).put("remain_time", 0))
                        .put("model_objects_skip_parts", JSONArray()),
                )
        }

        private fun md5File(f: File): String {
            val md = MessageDigest.getInstance("MD5")
            f.inputStream().use { ins ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        private suspend fun publish(c: Mqtt3AsyncClient, topic: String, payload: ByteArray) {
            withContext(Dispatchers.IO) { c.publishWith().topic(topic).payload(payload).send().get(10, TimeUnit.SECONDS) }
        }

        internal suspend fun runPrint(
            cr: LanCredentials,
            c: Mqtt3AsyncClient,
            uploadUrl: AtomicReference<String?>,
            printReply: AtomicReference<PrintStartReply?>,
            gcode: File,
            slots: List<PrintSlot>,
            bedLeveling: Boolean,
            onStatus: (String) -> Unit,
        ): CloudResult<Unit> = withContext(Dispatchers.IO) {
            try {
                if (!gcode.exists() || gcode.length() <= 0) return@withContext CloudResult.Err(AppStrings.get(R.string.cl_sliced_gcode_empty))
                val infoTopic = publishTopic(cr, "slicer", "info")
                if (uploadUrl.get() == null) publish(c, infoTopic, envelope("info", "query", null))
                val deadline = System.currentTimeMillis() + 10_000
                var nextQuery = System.currentTimeMillis() + 3_000
                while (System.currentTimeMillis() < deadline && uploadUrl.get() == null) {
                    delay(200)
                    if (System.currentTimeMillis() > nextQuery) {
                        nextQuery = System.currentTimeMillis() + 3_000
                        try { publish(c, infoTopic, envelope("info", "query", null)) } catch (_: Exception) {}
                    }
                }
                val rawUp = uploadUrl.get()
                    ?: return@withContext CloudResult.Err(AppStrings.get(R.string.lan_any_no_upload_address))
                val target = rewriteHost(rawUp, cr.host)

                val fname = gcode.name.replace(' ', '_')
                val md5 = md5File(gcode)
                onStatus(AppStrings.get(R.string.lan_status_uploading_to, "Anycubic LAN"))
                val body = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("filename", fname)
                    .addFormDataPart("gcode", fname, gcode.asRequestBody("application/octet-stream".toMediaType()))
                    .build()
                val req = Request.Builder()
                    .url(target)
                    .header("X-File-Length", gcode.length().toString())
                    .header("User-Agent", "AnycubicSlicerNext/2.0.0.7")
                    .post(body)
                    .build()
                val up = SharedHttpClient.base.newBuilder()
                    .connectTimeout(8, TimeUnit.SECONDS)
                    .writeTimeout(300, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .build()
                up.newCall(req).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    val j = try { JSONObject(text) } catch (_: Exception) { null }
                    val code = j?.optInt("code", resp.code) ?: resp.code
                    if (!resp.isSuccessful || (code != 0 && code != 200)) {
                        val msg = j?.optString("message", "")?.ifBlank { j.optString("msg", "") }.orEmpty()
                        return@withContext CloudResult.Err(
                            if (msg.isBlank()) {
                                AppStrings.get(R.string.lan_any_upload_failed, resp.code, code)
                            } else {
                                AppStrings.get(R.string.lan_any_upload_failed_msg, resp.code, code, msg)
                            },
                        )
                    }
                }

                onStatus(AppStrings.get(R.string.cl_status_starting_print))
                printReply.set(null)
                publish(
                    c,
                    publishTopic(cr, "slicer", "print"),
                    envelope("print", "start", printStartData(cr, fname, md5, gcode.length(), slots, bedLeveling)),
                )
                // The printer refuses a bad start within a second or two (e.g. code 10111); wait briefly for it.
                val replyDeadline = System.currentTimeMillis() + 5_000
                while (System.currentTimeMillis() < replyDeadline) {
                    val r = printReply.get()
                    if (r != null) {
                        if (r.state == "failed" || (r.code != 0 && r.code != 200)) {
                            return@withContext CloudResult.Err(
                                AppStrings.get(
                                    R.string.lan_any_print_refused,
                                    "${r.code}${if (r.state.isBlank()) "" else ", ${r.state}"}",
                                ),
                            )
                        }
                        if (r.state != "stoped") break
                    }
                    delay(200)
                }
                Log.d(TAG, "print/start sent for $fname (${gcode.length()} B), reply: ${printReply.get()}")
                CloudResult.Ok(Unit)
            } catch (e: Exception) {
                CloudResult.Err(AppStrings.get(R.string.lan_any_print_failed, e.message ?: e.javaClass.simpleName))
            }
        }

        /** Upload + start: over the live monitor's session when it is connected to this printer, else a one-off session. */
        suspend fun uploadAndPrint(
            printer: LanPrintManager.DiscoveredPrinter,
            gcode: File,
            slots: List<PrintSlot>,
            bedLeveling: Boolean,
            onStatus: (String) -> Unit,
        ): CloudResult<Unit> =
            withContext(Dispatchers.IO) {
                live?.uploadAndPrintLive(printer.ip, gcode, slots, bedLeveling, onStatus)?.let { return@withContext it }

                val infoPort = if (printer.port in 1..65535 && printer.port != 80) printer.port else DEFAULT_INFO_PORT
                val uploadUrl = AtomicReference<String?>(null)
                val printReply = AtomicReference<PrintStartReply?>(null)
                var mqtt: Mqtt3AsyncClient? = null
                try {
                    val cr = fetchCredentials(printer.ip, infoPort)
                    val c = connectMqtt(cr, onMessage = { _, raw ->
                        val j = try { JSONObject(raw) } catch (_: Exception) { null }
                        if (j != null) notePrintJobMessage(j, uploadUrl, printReply)
                    })
                    mqtt = c
                    runPrint(cr, c, uploadUrl, printReply, gcode, slots, bedLeveling, onStatus)
                } catch (e: Exception) {
                    CloudResult.Err(e.message ?: AppStrings.get(R.string.lan_any_print_failed, e.javaClass.simpleName))
                } finally {
                    try { mqtt?.disconnect() } catch (_: Exception) {}
                }
            }
    }
}
