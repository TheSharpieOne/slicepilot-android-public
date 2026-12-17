package world.yemyat.slicepilot.cloud

import android.util.Log
import java.util.Base64
import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient
import com.hivemq.client.mqtt.mqtt3.message.auth.Mqtt3SimpleAuth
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
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Live print monitor, control backend, probe, and upload/print helper for Anycubic LAN Mode
 * printers (Kobra 3 / 3 V2 / 3 Max / 4, Kobra S1 / S1 Max, Kobra X stock firmware).
 *
 * Handshake:
 * 1. `GET http://<host>:18910/info` → `token` (32+ chars), `ctrlInfoUrl`, `modelId`, `deviceId`.
 * 2. `POST <ctrlInfoUrl>?ts=<ms>&nonce=<hex>&sign=<md5(md5(token[0:16])+ts+nonce)>&did=<id>`
 * 3. AES-128-CBC decrypt `data.info` (key `token[16:32]`, IV `data.token`) → MQTT/TLS `:9883` creds.
 */
class LanPrintMonitorAnycubic : PrintMonitor {

    data class LanCredentials(
        val host: String,
        val mqttHost: String,
        val mqttPort: Int,
        val username: String,
        val password: String,
        val clientId: String,
        val modelId: String,
        val serial: String,
        val modelName: String,
        val deviceName: String,
    )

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
    @Volatile private var configuredPort: Int = DEFAULT_INFO_PORT
    @Volatile private var currentHost: String = ""
    @Volatile private var currentPort: Int = DEFAULT_INFO_PORT
    @Volatile private var activeTaskId: String = "-1"
    @Volatile private var latestUploadUrl: String? = null

    fun configurePort(port: Int) {
        configuredPort = if (port in 1..65535) port else DEFAULT_INFO_PORT
    }

    override val cameraNeedsArm: Boolean get() = false
    override val cameraWarmupMs: Long get() = 0L

    override fun cameraStreamUrl(ip: String): String {
        val (h, _) = LanPrintMonitorMoonraker.parseHostAndPort(ip)
        return "http://${h.ifBlank { currentHost }}:8080/?action=stream"
    }

    override suspend fun start(ip: String, serial: String, accessCode: String): Boolean =
        withContext(Dispatchers.IO) {
            val (parsedHost, parsedPort) = LanPrintMonitorMoonraker.parseHostAndPort(ip)
            if (parsedHost.isBlank()) return@withContext false
            shutdown()
            running = true
            currentHost = parsedHost
            currentPort = parsedPort ?: configuredPort

            val ok = connectOnce()
            if (!ok) scheduleReconnect()
            ok
        }

    private fun connectOnce(): Boolean {
        try { client?.disconnect() } catch (_: Exception) {}
        client = null

        val fetched = fetchLanCredentials(currentHost, currentPort) ?: return false
        creds = fetched
        return try {
            val auth = Mqtt3SimpleAuth.builder()
                .username(fetched.username)
                .password(fetched.password.toByteArray(Charsets.UTF_8))
                .build()
            val c = MqttClient.builder()
                .useMqttVersion3()
                .identifier(fetched.clientId.ifBlank { "slicepilot-ac-${(100000..999999).random()}" })
                .serverHost(fetched.mqttHost)
                .serverPort(fetched.mqttPort)
                .sslConfig(LanPrintMonitorBambu.trustAllSslConfig())
                .addDisconnectedListener {
                    if (running) {
                        _status.value?.let { _status.value = it.copy(live = false) }
                        scheduleReconnect()
                    }
                }
                .buildAsync()
            client = c
            c.connectWith()
                .cleanSession(true)
                .keepAlive(30)
                .simpleAuth(auth)
                .send()
                .get(10, TimeUnit.SECONDS)

            val subTopic = "anycubic/anycubicCloud/v1/printer/public/${fetched.modelId}/${fetched.serial}/#"
            c.subscribeWith()
                .topicFilter(subTopic)
                .callback { pub -> handleMessage(pub.topic.toString(), String(pub.payloadAsBytes, Charsets.UTF_8)) }
                .send()
                .get(8, TimeUnit.SECONDS)

            sendCommand("info", "query")
            sendCommand("multiColorBox", "getInfo")
            sendCommand("light", "query")
            sendCommand("fan", "query")

            pollJob?.cancel()
            pollJob = scope.launch {
                var tick = 0
                while (isActive && running) {
                    delay(10_000L)
                    if (!isActive || !running) break
                    sendCommand("info", "query")
                    if (tick % 3 == 0) sendCommand("multiColorBox", "getInfo")
                    tick++
                }
            }
            true
        } catch (e: Exception) {
            Log.d(TAG, "Anycubic MQTT connect failed: ${e.message}")
            try { client?.disconnect() } catch (_: Exception) {}
            client = null
            false
        }
    }

    private fun scheduleReconnect() {
        if (!running || reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            val backoffs = longArrayOf(3000, 6000, 12000, 20000)
            var attempt = 0
            while (isActive && running) {
                delay(backoffs[minOf(attempt, backoffs.lastIndex)])
                if (!running) break
                if (connectOnce()) break
                attempt++
            }
        }
    }

    private fun sendCommand(type: String, action: String, data: JSONObject? = null) {
        val c = client ?: return
        val cr = creds ?: return
        val topic = "anycubic/anycubicCloud/v1/slicer/printer/${cr.modelId}/${cr.serial}/$type"
        val payload = JSONObject()
            .put("type", type)
            .put("action", action)
            .put("timestamp", System.currentTimeMillis())
            .put("msgid", UUID.randomUUID().toString())
        if (data != null) payload.put("data", data)
        scope.launch {
            try {
                c.publishWith()
                    .topic(topic)
                    .payload(payload.toString().toByteArray(Charsets.UTF_8))
                    .send()
                    .get(8, TimeUnit.SECONDS)
            } catch (e: Exception) {
                Log.d(TAG, "Anycubic publish $type/$action failed: ${e.message}")
            }
        }
    }

    private fun handleMessage(topic: String, raw: String) {
        val root = try { JSONObject(raw) } catch (_: Exception) { return }
        val data = root.optJSONObject("data") ?: root
        val msgType = root.optString("type", "").ifBlank { topic.substringAfterLast('/') }

        when (msgType) {
            "multiColorBox" -> {
                parseAceFilament(data)?.let { _filament.value = it }
            }
            "info", "print", "tempature", "fan", "light", "report" -> {
                data.optJSONObject("urls")?.optString("fileUploadurl", "")?.takeIf { it.isNotBlank() }?.let {
                    latestUploadUrl = it
                }
                val tid = data.optString("taskid", "")
                    .ifBlank { data.optJSONObject("project")?.optString("taskid", "").orEmpty() }
                if (tid.isNotBlank() && tid != "-1") activeTaskId = tid
                _status.value = mergeAnycubicStatus(_status.value ?: PrintStatus(), msgType, data)
            }
        }
    }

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
        val settings = JSONObject()
        if (extruder != null) settings.put("target_nozzle_temp", extruder.coerceAtLeast(0))
        if (bed != null) settings.put("target_hotbed_temp", bed.coerceAtLeast(0))
        if (settings.length() == 0) return
        sendCommand("print", "update", JSONObject().put("taskid", activeTaskId).put("settings", settings))
    }

    override fun setFanSpeed(target: String, speed: Int) {
        val key = when (target) {
            "fan" -> "fan_speed_pct"
            "aux_fan" -> "aux_fan_speed_pct"
            "box_fan" -> "box_fan_level"
            else -> return
        }
        val pct = (speed * 100 / 255).coerceIn(0, 100)
        sendCommand(
            "print",
            "update",
            JSONObject()
                .put("taskid", activeTaskId)
                .put("settings", JSONObject().put(key, pct)),
        )
    }

    override fun setPrintSpeed(mode: Int, percent: Int?) {
        // Anycubic print_speed_mode: 1 = Silent, 2 = Standard, 3 = Sport
        val acMode = when {
            percent != null -> when {
                percent <= 75 -> 1
                percent <= 120 -> 2
                else -> 3
            }
            else -> (mode.coerceIn(0, 2) + 1)
        }
        sendCommand(
            "print",
            "update",
            JSONObject()
                .put("taskid", activeTaskId)
                .put("settings", JSONObject().put("print_speed_mode", acMode)),
        )
    }

    override fun setLight(on: Boolean) {
        sendCommand(
            "light",
            "control",
            JSONObject()
                .put("type", 2)
                .put("status", if (on) 1 else 0)
                .put("brightness", if (on) 100 else 0),
        )
    }

    override fun setCamera(enable: Boolean) {}

    override fun shutdown() {
        running = false
        pollJob?.cancel()
        reconnectJob?.cancel()
        pollJob = null
        reconnectJob = null
        try { client?.disconnect() } catch (_: Exception) {}
        client = null
        _status.value = null
    }

    companion object {
        private const val TAG = "AnycubicLanMonitor"
        const val DEFAULT_INFO_PORT = 18910
        const val DEFAULT_MQTT_PORT = 9883
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        internal fun md5Hex(input: String): String =
            MessageDigest.getInstance("MD5")
                .digest(input.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        /** Compute Anycubic LAN `sign = md5(md5(token[0:16]) + ts + nonce)`. */
        internal fun computeSign(token: String, ts: String, nonce: String): String =
            md5Hex(md5Hex(token.take(16)) + ts + nonce)

        /** Decrypt Anycubic AES-128-CBC `data.info` (base64) with key `token[16:32]` and IV `ivStr`. */
        internal fun decryptCtrlInfo(encryptedBase64: String, token: String, ivStr: String): String {
            val keyBytes = token.substring(16, 32).toByteArray(Charsets.UTF_8)
            val ivBytes = ivStr.take(16).padEnd(16, '0').toByteArray(Charsets.UTF_8)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(ivBytes))
            val raw = Base64.getMimeDecoder().decode(encryptedBase64)
            return String(cipher.doFinal(raw), Charsets.UTF_8)
        }

        fun fetchLanCredentials(host: String, infoPort: Int = DEFAULT_INFO_PORT): LanCredentials? {
            val client = SharedHttpClient.base.newBuilder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(6, TimeUnit.SECONDS)
                .build()
            return try {
                val infoResp = client.newCall(Request.Builder().url("http://$host:$infoPort/info").get().build()).execute()
                val infoBody = infoResp.use { if (!it.isSuccessful) return null else it.body?.string().orEmpty() }
                val info = JSONObject(infoBody)
                val token = info.optString("token", "")
                if (token.length < 32) return null

                val rawCtrlUrl = info.optString("ctrlInfoUrl", "").ifBlank { "http://$host:$infoPort/ctrlInfo" }
                val ctrlUrl = rawCtrlUrl.replace(Regex("""^https?://[^/:]+(:\d+)?""")) { m ->
                    val portPart = m.groupValues[1].ifBlank { ":$infoPort" }
                    "http://$host$portPart"
                }
                val ts = System.currentTimeMillis().toString()
                val nonce = UUID.randomUUID().toString().replace("-", "").take(16)
                val did = info.optString("deviceId", info.optString("cn", ""))
                val sign = computeSign(token, ts, nonce)
                val sep = if (ctrlUrl.contains('?')) '&' else '?'
                val signedUrl = "$ctrlUrl${sep}ts=$ts&nonce=$nonce&sign=$sign&did=$did"

                val ctrlResp = client.newCall(
                    Request.Builder().url(signedUrl).post("{}".toRequestBody(JSON_MEDIA)).build(),
                ).execute()
                val ctrlBody = ctrlResp.use { if (!it.isSuccessful) return null else it.body?.string().orEmpty() }
                val ctrlRoot = JSONObject(ctrlBody)
                val dataObj = ctrlRoot.optJSONObject("data") ?: return null
                val encInfo = dataObj.optString("info", "")
                val ivToken = dataObj.optString("token", "")
                if (encInfo.isBlank() || ivToken.isBlank()) return null

                val decrypted = JSONObject(decryptCtrlInfo(encInfo, token, ivToken))
                val mqttHost = decrypted.optString("mqtt_host", "").ifBlank { host }.let {
                    if (it == "127.0.0.1" || it == "localhost" || it == "0.0.0.0") host else it
                }
                val mqttPort = decrypted.optInt("mqtt_port", DEFAULT_MQTT_PORT).takeIf { it in 1..65535 } ?: DEFAULT_MQTT_PORT
                LanCredentials(
                    host = host,
                    mqttHost = mqttHost,
                    mqttPort = mqttPort,
                    username = decrypted.optString("username", decrypted.optString("mqtt_username", "")),
                    password = decrypted.optString("password", decrypted.optString("mqtt_password", "")),
                    clientId = decrypted.optString("client_id", decrypted.optString("clientId", "")),
                    modelId = info.optString("modelId", decrypted.optString("model_id", "")),
                    serial = info.optString("cn", info.optString("deviceId", decrypted.optString("cn", ""))),
                    modelName = info.optString("modelName", "Anycubic Kobra").ifBlank { "Anycubic Kobra" },
                    deviceName = info.optString("deviceName", "").ifBlank { info.optString("modelName", "Anycubic ($host)") },
                )
            } catch (e: Exception) {
                Log.d(TAG, "Anycubic handshake failed on $host:$infoPort: ${e.message}")
                null
            }
        }

        fun parseAceFilament(data: JSONObject): FilamentInfo? {
            val boxes = data.optJSONArray("multi_color_box") ?: return null
            val trays = mutableListOf<LoadedTray>()
            for (b in 0 until boxes.length()) {
                val box = boxes.optJSONObject(b) ?: continue
                val boxId = box.optInt("id", b)
                val slots = box.optJSONArray("slots") ?: continue
                for (s in 0 until slots.length()) {
                    val slot = slots.optJSONObject(s) ?: continue
                    val status = slot.optInt("slot_status", 0)
                    if (status == 4) continue // 4 = empty, 5 = loaded
                    val type = slot.optString("type", "").trim().ifBlank { "PLA" }
                    val colorArr = slot.optJSONArray("color")
                    val colorHex = if (colorArr != null && colorArr.length() >= 3) {
                        String.format("#%02X%02X%02X", colorArr.optInt(0).coerceIn(0, 255), colorArr.optInt(1).coerceIn(0, 255), colorArr.optInt(2).coerceIn(0, 255))
                    } else {
                        null
                    }
                    trays.add(
                        LoadedTray(
                            trayId = slot.optInt("index", s),
                            name = type,
                            type = type,
                            colorHex = colorHex,
                            canvasId = boxId,
                        ),
                    )
                }
            }
            if (trays.isEmpty()) return null
            val first = trays.first()
            return FilamentInfo(present = true, name = first.name, colorHex = first.colorHex, trays = trays)
        }

        fun mergeAnycubicStatus(base: PrintStatus, msgType: String, data: JSONObject): PrintStatus {
            var state = base.state
            var filename = base.filename
            var progress = base.progress
            var curLayer = base.currentLayer
            var totLayer = base.totalLayer
            var elapsed = base.elapsedSec
            var remaining = base.remainingSec
            var nozzleTemp = base.nozzleTemp
            var nozzleTarget = base.nozzleTarget
            var bedTemp = base.bedTemp
            var bedTarget = base.bedTarget
            var partFan = base.partFanSpeed
            var auxFan = base.auxFanSpeed
            var boxFan = base.boxFanSpeed
            var lightOn = base.lightOn
            var speedMode = base.speedMode
            var reportedSpeed = base.reportedSpeedPercent
            var speedModeReported = base.speedModeReported

            val rawState = (data.optString("state", "").ifBlank { data.optJSONObject("project")?.optString("state", "").orEmpty() }).lowercase()
            val mapped = when (rawState) {
                "printing", "heating", "leveling", "preheating", "init" -> PrintJobState.PRINTING
                "paused", "pausing" -> PrintJobState.PAUSED
                "finished", "completed" -> PrintJobState.COMPLETED
                "stopped", "stoped", "cancelled" -> PrintJobState.STOPPED
                "failed", "error" -> PrintJobState.ERROR
                "free", "idle" -> PrintJobState.IDLE
                else -> null
            }
            if (mapped != null) state = LanPrintMonitor.latchState(mapped, state)

            val proj = data.optJSONObject("project") ?: data
            val fn = proj.optString("filename", "").substringAfterLast('/')
            if (fn.isNotBlank()) filename = fn
            if (proj.has("progress")) progress = proj.optInt("progress", progress).coerceIn(0, 100)
            if (proj.has("curr_layer")) curLayer = proj.optInt("curr_layer", curLayer).coerceAtLeast(0)
            if (proj.has("total_layers")) totLayer = proj.optInt("total_layers", totLayer).coerceAtLeast(0)
            if (proj.has("print_time")) elapsed = proj.optInt("print_time", elapsed).coerceAtLeast(0) * 60
            if (proj.has("remain_time")) remaining = proj.optInt("remain_time", 0).coerceAtLeast(0) * 60

            val temp = data.optJSONObject("temp") ?: data
            if (temp.has("curr_nozzle_temp")) nozzleTemp = temp.optDouble("curr_nozzle_temp").toFloat()
            if (temp.has("target_nozzle_temp")) nozzleTarget = temp.optDouble("target_nozzle_temp").toFloat()
            if (temp.has("curr_hotbed_temp")) bedTemp = temp.optDouble("curr_hotbed_temp").toFloat()
            if (temp.has("target_hotbed_temp")) bedTarget = temp.optDouble("target_hotbed_temp").toFloat()

            if (data.has("fan_speed_pct")) partFan = (data.optInt("fan_speed_pct", 0) * 255 / 100).coerceIn(0, 255)
            if (data.has("aux_fan_speed_pct")) auxFan = (data.optInt("aux_fan_speed_pct", 0) * 255 / 100).coerceIn(0, 255)
            if (data.has("box_fan_level")) boxFan = (data.optInt("box_fan_level", 0) * 255 / 100).coerceIn(0, 255)

            if (msgType == "light") {
                val lights = data.optJSONArray("lights")
                if (lights != null) {
                    for (i in 0 until lights.length()) {
                        val l = lights.optJSONObject(i) ?: continue
                        if (l.optInt("type") == 2) lightOn = l.optInt("status", 0) == 1
                    }
                } else if (data.has("status") && data.optInt("type", 2) == 2) {
                    lightOn = data.optInt("status", 0) == 1
                }
            }

            val sm = data.optJSONObject("settings")?.optInt("print_speed_mode", -1)?.takeIf { it > 0 }
                ?: data.optInt("print_speed_mode", -1).takeIf { it > 0 }
                ?: proj.optJSONObject("settings")?.optInt("print_speed_mode", -1)?.takeIf { it > 0 }
            if (sm != null) {
                speedMode = (sm - 1).coerceIn(0, 2)
                speedModeReported = true
                reportedSpeed = when (sm) {
                    1 -> 50
                    3 -> 150
                    else -> 100
                }
            }

            return base.copy(
                state = state,
                filename = filename,
                progress = if (state == PrintJobState.IDLE) 0 else progress,
                currentLayer = if (state == PrintJobState.IDLE) 0 else curLayer,
                totalLayer = totLayer,
                elapsedSec = if (state == PrintJobState.IDLE) 0 else elapsed,
                remainingSec = if (state == PrintJobState.IDLE) null else remaining,
                nozzleTemp = nozzleTemp,
                nozzleTarget = nozzleTarget,
                bedTemp = bedTemp,
                bedTarget = bedTarget,
                partFanSpeed = partFan,
                auxFanSpeed = auxFan,
                boxFanSpeed = boxFan,
                lightOn = lightOn,
                speedMode = speedMode,
                reportedSpeedPercent = reportedSpeed,
                speedModeReported = speedModeReported,
                isLeveling = rawState == "leveling",
                live = true,
            )
        }

        suspend fun probe(rawHost: String): CloudResult<LanPrintManager.DiscoveredPrinter> =
            withContext(Dispatchers.IO) {
                val (host, explicitPort) = LanPrintMonitorMoonraker.parseHostAndPort(rawHost)
                if (host.isBlank()) return@withContext CloudResult.Err("Enter a printer IP address or hostname")
                val port = explicitPort ?: DEFAULT_INFO_PORT
                val creds = fetchLanCredentials(host, port)
                    ?: return@withContext CloudResult.Err("No Anycubic LAN Mode printer answered on $host:$port. Enable LAN Mode on the printer screen.")
                CloudResult.Ok(
                    LanPrintManager.DiscoveredPrinter(
                        ip = host,
                        serial = creds.serial.ifBlank { "anycubic:$host:$port" },
                        model = creds.modelName,
                        name = creds.deviceName,
                        lanMode = true,
                        needsAccessCode = false,
                        protocol = PrinterProtocol.ANYCUBIC_LAN,
                        port = port,
                    ),
                )
            }

        suspend fun uploadAndPrint(
            printer: LanPrintManager.DiscoveredPrinter,
            gcode: File,
            slots: List<PrintSlot>,
            bedLeveling: Boolean,
            onStatus: (String) -> Unit,
        ): CloudResult<Unit> =
            withContext(Dispatchers.IO) {
                val infoPort = if (printer.port in 1..65535) printer.port else DEFAULT_INFO_PORT
                val cr = fetchLanCredentials(printer.ip, infoPort)
                    ?: return@withContext CloudResult.Err("Couldn't reach Anycubic LAN Mode on ${printer.ip}:$infoPort.")

                var mqtt: Mqtt3AsyncClient? = null
                try {
                    val uploadUrlDeferred = CompletableDeferred<String?>()
                    val auth = Mqtt3SimpleAuth.builder()
                        .username(cr.username)
                        .password(cr.password.toByteArray(Charsets.UTF_8))
                        .build()
                    val c = MqttClient.builder()
                        .useMqttVersion3()
                        .identifier(cr.clientId.ifBlank { "slicepilot-ac-send-${(1000..9999).random()}" })
                        .serverHost(cr.mqttHost)
                        .serverPort(cr.mqttPort)
                        .sslConfig(LanPrintMonitorBambu.trustAllSslConfig())
                        .buildAsync()
                    mqtt = c
                    c.connectWith().cleanSession(true).simpleAuth(auth).send().get(10, TimeUnit.SECONDS)
                    c.subscribeWith()
                        .topicFilter("anycubic/anycubicCloud/v1/printer/public/${cr.modelId}/${cr.serial}/#")
                        .callback { pub ->
                            val j = try { JSONObject(String(pub.payloadAsBytes, Charsets.UTF_8)) } catch (_: Exception) { return@callback }
                            val u = (j.optJSONObject("data") ?: j).optJSONObject("urls")?.optString("fileUploadurl", "").orEmpty()
                            if (u.isNotBlank() && !uploadUrlDeferred.isCompleted) uploadUrlDeferred.complete(u)
                        }
                        .send()
                        .get(8, TimeUnit.SECONDS)

                    val queryMsg = JSONObject()
                        .put("type", "info")
                        .put("action", "query")
                        .put("timestamp", System.currentTimeMillis())
                        .put("msgid", UUID.randomUUID().toString())
                    c.publishWith()
                        .topic("anycubic/anycubicCloud/v1/slicer/printer/${cr.modelId}/${cr.serial}/info")
                        .payload(queryMsg.toString().toByteArray(Charsets.UTF_8))
                        .send()
                        .get(8, TimeUnit.SECONDS)

                    val rawUpUrl = withTimeoutOrNull(8_000) { uploadUrlDeferred.await() }
                        ?: return@withContext CloudResult.Err("Anycubic printer did not provide an upload URL.")
                    val uploadUrl = rawUpUrl.replace(Regex("""^https?://[^/:]+(:\d+)?""")) { m ->
                        "http://${printer.ip}${m.groupValues[1]}"
                    }

                    val fname = gcode.name.replace(Regex("""[^A-Za-z0-9._-]+"""), "_")
                    val md5 = MessageDigest.getInstance("MD5").let { md ->
                        gcode.inputStream().use { ins ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = ins.read(buf)
                                if (n < 0) break
                                md.update(buf, 0, n)
                            }
                        }
                        md.digest().joinToString("") { "%02x".format(it) }
                    }

                    onStatus("Uploading G-code to ${printer.name.ifBlank { printer.ip }}…")
                    val http = SharedHttpClient.base.newBuilder()
                        .connectTimeout(8, TimeUnit.SECONDS)
                        .writeTimeout(180, TimeUnit.SECONDS)
                        .readTimeout(60, TimeUnit.SECONDS)
                        .build()
                    val body = MultipartBody.Builder()
                        .setType(MultipartBody.FORM)
                        .addFormDataPart("filename", fname)
                        .addFormDataPart("gcode", fname, gcode.asRequestBody("application/octet-stream".toMediaType()))
                        .build()
                    val req = Request.Builder()
                        .url(uploadUrl)
                        .header("X-File-Length", gcode.length().toString())
                        .post(body)
                        .build()
                    http.newCall(req).execute().use { resp ->
                        val text = resp.body?.string().orEmpty()
                        val code = try { JSONObject(text).optInt("code", 200) } catch (_: Exception) { 200 }
                        if (!resp.isSuccessful || (code != 0 && code != 200)) {
                            return@withContext CloudResult.Err("Anycubic upload failed (HTTP ${resp.code}, code $code).")
                        }
                    }

                    onStatus("Starting print on ${printer.name.ifBlank { printer.ip }}…")
                    val isKobraX = printer.model.contains("Kobra X", ignoreCase = true)
                    val amsArr = JSONArray()
                    for (s in slots) {
                        val color = if (isKobraX) JSONArray(listOf(255, 255, 255, 255)) else JSONArray(listOf(255, 255, 255))
                        amsArr.put(
                            JSONObject()
                                .put("paint_index", s.t)
                                .put("ams_index", s.canvasId * 4 + s.trayId)
                                .put("paint_color", color)
                                .put("ams_color", color)
                                .put("material_type", "PLA"),
                        )
                    }
                    val startData = JSONObject()
                        .put("taskid", if (isKobraX) (100000..999999).random().toString() else "-1")
                        .put("filename", fname)
                        .put("filetype", 1)
                        .put("md5", md5)
                        .put("filesize", gcode.length())
                        .put("filepath", if (isKobraX) "/" else JSONObject.NULL)
                        .put(
                            "ams_settings",
                            JSONObject().put("use_ams", amsArr.length() > 0).put("ams_box_mapping", amsArr),
                        )
                        .put(
                            "task_settings",
                            JSONObject()
                                .put("auto_leveling", if (bedLeveling) 1 else 0)
                                .put("vibration_compensation", 0)
                                .put("flow_calibration", 0)
                                .put("dry_mode", 0)
                                .put("timelapse", JSONObject().put("status", 0))
                                .put("model_objects_skip_parts", JSONArray()),
                        )
                    if (!isKobraX) {
                        startData.put("url", "").put("project_type", 1)
                    } else {
                        startData.put("task_mode", 1)
                    }
                    val startPayload = JSONObject()
                        .put("type", "print")
                        .put("action", "start")
                        .put("timestamp", System.currentTimeMillis())
                        .put("msgid", UUID.randomUUID().toString())
                        .put("data", startData)
                    c.publishWith()
                        .topic("anycubic/anycubicCloud/v1/slicer/printer/${cr.modelId}/${cr.serial}/print")
                        .payload(startPayload.toString().toByteArray(Charsets.UTF_8))
                        .send()
                        .get(10, TimeUnit.SECONDS)
                    delay(500)
                    CloudResult.Ok(Unit)
                } catch (e: Exception) {
                    CloudResult.Err("Anycubic LAN print failed: ${e.message ?: e.javaClass.simpleName}")
                } finally {
                    try { mqtt?.disconnect() } catch (_: Exception) {}
                }
            }
    }
}
