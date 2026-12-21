package world.yemyat.slicepilot.cloud

import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R
import android.util.Log
import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.MqttClientSslConfig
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
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Live print monitor, control backend, probe, and FTPS+MQTT upload/print helper for
 * Bambu Lab LAN Developer Mode printers (P1P / P1S / A1 / A1 mini / X1C / X1E / H2D / P2S).
 *
 * - Status & control: MQTT 3.1.1 over TLSv1.2 `:8883` (`bblp` / Access Code, self-signed cert)
 * - Upload: implicit FTPS `:990` (`PROT P` with `PROT C` fallback for A1), auto-packing `.gcode`
 *   into `.gcode.3mf` (`Metadata/plate_1.gcode`) when needed
 * - Camera: `bambu6000://<host>:6000` TLS JPEG stream (P1 / A1 family)
 */
class LanPrintMonitorBambu : PrintMonitor {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow<PrintStatus?>(null)
    override val status: StateFlow<PrintStatus?> = _status.asStateFlow()

    private val _filament = MutableStateFlow<FilamentInfo?>(null)
    val filament: StateFlow<FilamentInfo?> = _filament.asStateFlow()

    @Volatile private var client: Mqtt3AsyncClient? = null
    private var pollJob: Job? = null
    private var reconnectJob: Job? = null
    @Volatile private var running = false
    @Volatile private var configuredPort: Int = DEFAULT_MQTT_PORT
    @Volatile private var currentHost: String = ""
    @Volatile private var currentPort: Int = DEFAULT_MQTT_PORT
    @Volatile private var currentSerial: String = ""
    @Volatile private var currentCode: String = ""
    private val seq = AtomicInteger(1)

    fun configurePort(port: Int) {
        configuredPort = if (port in 1..65535) port else DEFAULT_MQTT_PORT
    }

    override val cameraNeedsArm: Boolean get() = false
    override val cameraWarmupMs: Long get() = 0L

    override fun cameraStreamUrl(ip: String): String {
        val (h, _) = LanPrintMonitorMoonraker.parseHostAndPort(ip)
        return "bambu6000://${h.ifBlank { currentHost }}:6000"
    }

    override fun cameraApiKey(): String = currentCode

    override suspend fun start(ip: String, serial: String, accessCode: String): Boolean =
        withContext(Dispatchers.IO) {
            val (parsedHost, parsedPort) = LanPrintMonitorMoonraker.parseHostAndPort(ip)
            if (parsedHost.isBlank()) return@withContext false
            shutdown()
            running = true
            currentHost = parsedHost
            currentPort = parsedPort ?: configuredPort
            currentSerial = serial.trim()
            currentCode = accessCode.trim()

            val ok = connectOnce()
            if (!ok) scheduleReconnect()
            ok
        }

    private fun connectOnce(): Boolean {
        try { client?.disconnect() } catch (_: Exception) {}
        client = null

        val host = currentHost
        val port = currentPort
        val code = currentCode
        var serial = currentSerial
        if (serial.isBlank()) {
            serial = detectSerialFromTlsCert(host, port).orEmpty()
            if (serial.isNotBlank()) currentSerial = serial
        }
        if (serial.isBlank()) return false

        return try {
            val auth = Mqtt3SimpleAuth.builder()
                .username(MQTT_USER)
                .password(code.toByteArray(Charsets.UTF_8))
                .build()
            val c = MqttClient.builder()
                .useMqttVersion3()
                .identifier("slicepilot-bb-${(100000..999999).random()}")
                .serverHost(host)
                .serverPort(port)
                .sslConfig(trustAllSslConfig())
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

            c.subscribeWith()
                .topicFilter("device/$serial/report")
                .callback { pub -> handleReport(String(pub.payloadAsBytes, Charsets.UTF_8)) }
                .send()
                .get(8, TimeUnit.SECONDS)

            sendPushAll()
            pollJob?.cancel()
            pollJob = scope.launch {
                while (isActive && running) {
                    delay(60_000L)
                    if (!isActive || !running) break
                    sendPushAll()
                }
            }
            true
        } catch (e: Exception) {
            Log.d(TAG, "Bambu MQTT connect failed: ${e.message}")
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

    private fun publishRequest(payload: JSONObject) {
        val c = client ?: return
        val sn = currentSerial
        if (sn.isBlank()) return
        scope.launch {
            try {
                c.publishWith()
                    .topic("device/$sn/request")
                    .payload(payload.toString().toByteArray(Charsets.UTF_8))
                    .send()
                    .get(8, TimeUnit.SECONDS)
            } catch (e: Exception) {
                Log.d(TAG, "Bambu publish failed: ${e.message}")
            }
        }
    }

    private fun sendPushAll() {
        val id = seq.getAndIncrement().toString()
        publishRequest(
            JSONObject().put(
                "pushing",
                JSONObject()
                    .put("sequence_id", id)
                    .put("command", "pushall")
                    .put("version", 1)
                    .put("push_target", 1),
            ),
        )
    }

    private fun handleReport(raw: String) {
        val root = try { JSONObject(raw) } catch (_: Exception) { return }
        val printObj = root.optJSONObject("print") ?: return
        parseBambuAmsFilament(printObj)?.let { _filament.value = it }
        _status.value = mergeBambuStatus(_status.value ?: PrintStatus(), printObj)
    }

    override fun pausePrint() {
        _status.value?.let { _status.value = it.copy(state = PrintJobState.PAUSING) }
        publishPrintCmd("pause", "")
    }

    override fun resumePrint() {
        _status.value?.let { _status.value = it.copy(state = PrintJobState.RESUMING) }
        publishPrintCmd("resume", "")
    }

    override fun stopPrint() {
        _status.value?.let { _status.value = it.copy(state = PrintJobState.STOPPING) }
        publishPrintCmd("stop", "")
    }

    private fun publishPrintCmd(cmd: String, param: String) {
        publishRequest(
            JSONObject().put(
                "print",
                JSONObject()
                    .put("sequence_id", seq.getAndIncrement().toString())
                    .put("command", cmd)
                    .put("param", param),
            ),
        )
    }

    override fun setTemperature(extruder: Int?, bed: Int?) {
        val lines = mutableListOf<String>()
        if (extruder != null) lines.add("M104 S${extruder.coerceAtLeast(0)}")
        if (bed != null) lines.add("M140 S${bed.coerceAtLeast(0)}")
        if (lines.isEmpty()) return
        publishPrintCmd("gcode_line", lines.joinToString("\n") + "\n")
    }

    override fun setFanSpeed(target: String, speed: Int) {
        val pNum = when (target) {
            "fan" -> 1
            "aux_fan" -> 2
            "box_fan" -> 3
            else -> return
        }
        val s255 = speed.coerceIn(0, 255)
        publishPrintCmd("gcode_line", "M106 P$pNum S$s255\n")
    }

    override fun setPrintSpeed(mode: Int, percent: Int?) {
        // Bambu spd_lvl: 1=Silent (50%), 2=Standard (100%), 3=Sport (124%), 4=Ludicrous (166%)
        val lvl = when {
            percent != null -> when {
                percent <= 75 -> 1
                percent <= 112 -> 2
                percent <= 145 -> 3
                else -> 4
            }
            else -> (mode.coerceIn(0, 3) + 1)
        }
        publishPrintCmd("print_speed", lvl.toString())
    }

    override fun setLight(on: Boolean) {
        publishRequest(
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
        private const val TAG = "BambuLanMonitor"
        const val DEFAULT_MQTT_PORT = 8883
        const val DEFAULT_FTPS_PORT = 990
        const val MQTT_USER = "bblp"

        internal fun trustAllTrustManager(): X509TrustManager =
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }

        internal fun trustAllSslContext(): SSLContext =
            SSLContext.getInstance("TLSv1.2").apply {
                init(null, arrayOf<TrustManager>(trustAllTrustManager()), SecureRandom())
            }

        internal fun trustAllSslConfig(): MqttClientSslConfig =
            MqttClientSslConfig.builder()
                .protocols(listOf("TLSv1.2"))
                .trustManagerFactory(
                    object : javax.net.ssl.TrustManagerFactorySpi() {
                        override fun engineInit(ks: java.security.KeyStore?) {}
                        override fun engineInit(spec: javax.net.ssl.ManagerFactoryParameters?) {}
                        override fun engineGetTrustManagers(): Array<TrustManager> = arrayOf(trustAllTrustManager())
                    }.let { spi ->
                        object : javax.net.ssl.TrustManagerFactory(spi, null, "LAN") {}
                    },
                )
                .hostnameVerifier { _, _ -> true }
                .build()

        /** Read peer certificate CN on TLS `:8883` (Bambu certs set CN = printer serial number). */
        internal fun detectSerialFromTlsCert(host: String, port: Int = DEFAULT_MQTT_PORT): String? {
            var sock: SSLSocket? = null
            return try {
                val s = trustAllSslContext().socketFactory.createSocket() as SSLSocket
                sock = s
                s.enabledProtocols = arrayOf("TLSv1.2")
                s.connect(InetSocketAddress(host, port), 5000)
                s.soTimeout = 5000
                s.startHandshake()
                val cert = s.session.peerCertificates.firstOrNull() as? X509Certificate ?: return null
                val dn = cert.subjectX500Principal.name
                Regex("""(?:^|,\s*)CN=([^,]+)""").find(dn)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            } finally {
                try { sock?.close() } catch (_: Exception) {}
            }
        }

        private fun parseBambuFan15(raw: Any?): Int? {
            val v = when (raw) {
                is Number -> raw.toInt()
                is String -> raw.trim().toIntOrNull()
                else -> null
            } ?: return null
            return (v.coerceIn(0, 15) * 255 / 15)
        }

        /**
         * Decode Bambu Lab firmware Authorization Control from MQTT `print.fun` (bit 29 = `0x20000000`).
         *
         * - bit 29 == `1` -> Authorization Control active (Developer Mode OFF; cloud commands require Bambu signing).
         * - bit 29 == `0` -> Developer Mode ON (unsigned commands accepted).
         *
         * `fun` is emitted as an arbitrary-width hex bitmask string (typically 64-bit, e.g.
         * `"14027FF1AFFF9CB7"` vs `"14027FF18FFF9CB7"`). Only the lowest 32 bits are parsed so masks
         * wider than 64 bits never overflow. Returns `null` when absent or malformed so callers preserve
         * the previous state across partial delta pushes.
         */
        fun parseAuthorizationControl(rawFun: Any?): Boolean? =
            when (rawFun) {
                is Number -> (rawFun.toLong() and (1L shl 29)) != 0L
                is String -> {
                    val clean = rawFun.trim().removePrefix("0x").removePrefix("0X")
                    if (clean.isEmpty() || !clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                        null
                    } else {
                        val lowHex = if (clean.length > 8) clean.takeLast(8) else clean
                        lowHex.toULongOrNull(16)?.let { (it and 0x2000_0000UL) != 0UL }
                    }
                }
                else -> null
            }

        fun parseBambuAmsFilament(printObj: JSONObject): FilamentInfo? {
            val trays = mutableListOf<LoadedTray>()
            val amsUnits = printObj.optJSONObject("ams")?.optJSONArray("ams")
            if (amsUnits != null) {
                for (i in 0 until amsUnits.length()) {
                    val unit = amsUnits.optJSONObject(i) ?: continue
                    val amsId = unit.optString("id", i.toString()).toIntOrNull() ?: i
                    val trayArr = unit.optJSONArray("tray") ?: continue
                    for (j in 0 until trayArr.length()) {
                        val t = trayArr.optJSONObject(j) ?: continue
                        val type = t.optString("tray_type", "").trim()
                        val sub = t.optString("tray_sub_brands", "").trim()
                        val rawColor = t.optString("tray_color", "").trim()
                        if (type.isBlank() && rawColor.isBlank()) continue
                        val colorHex = if (rawColor.length >= 6) "#${rawColor.take(6)}" else null
                        val slotIdx = t.optString("id", j.toString()).toIntOrNull() ?: j
                        trays.add(
                            LoadedTray(
                                trayId = slotIdx,
                                name = sub.ifBlank { type.ifBlank { "PLA" } },
                                type = type.ifBlank { "PLA" },
                                colorHex = colorHex,
                                canvasId = amsId,
                            ),
                        )
                    }
                }
            }
            if (trays.isEmpty()) {
                printObj.optJSONObject("vt_tray")?.let { vt ->
                    val type = vt.optString("tray_type", "").trim()
                    val rawColor = vt.optString("tray_color", "").trim()
                    if (type.isNotBlank() || rawColor.isNotBlank()) {
                        val colorHex = if (rawColor.length >= 6) "#${rawColor.take(6)}" else null
                        trays.add(LoadedTray(0, type.ifBlank { "PLA" }, type.ifBlank { "PLA" }, colorHex, 0))
                    }
                }
            }
            if (trays.isEmpty()) return null
            val first = trays.first()
            return FilamentInfo(present = true, name = first.name, colorHex = first.colorHex, trays = trays)
        }

        fun mergeBambuStatus(base: PrintStatus, pr: JSONObject): PrintStatus {
            var state = base.state
            val rawState = pr.optString("gcode_state", "").uppercase()
            val mapped = when (rawState) {
                "RUNNING", "PREPARE", "SLICING" -> PrintJobState.PRINTING
                "PAUSE" -> PrintJobState.PAUSED
                "FINISH" -> PrintJobState.COMPLETED
                "FAILED" -> PrintJobState.ERROR
                "IDLE" -> PrintJobState.IDLE
                else -> null
            }
            if (mapped != null) state = LanPrintMonitor.latchState(mapped, state)

            val nozzleTemp = if (pr.has("nozzle_temper")) pr.optDouble("nozzle_temper").toFloat() else base.nozzleTemp
            val nozzleTarget = if (pr.has("nozzle_target_temper")) pr.optDouble("nozzle_target_temper").toFloat() else base.nozzleTarget
            val bedTemp = if (pr.has("bed_temper")) pr.optDouble("bed_temper").toFloat() else base.bedTemp
            val bedTarget = if (pr.has("bed_target_temper")) pr.optDouble("bed_target_temper").toFloat() else base.bedTarget
            val chamberTemp = if (pr.has("chamber_temper")) pr.optDouble("chamber_temper").toFloat() else base.chamberTemp

            val progress = if (pr.has("mc_percent")) pr.optInt("mc_percent", base.progress).coerceIn(0, 100) else base.progress
            val curLayer = if (pr.has("layer_num")) pr.optInt("layer_num", base.currentLayer).coerceAtLeast(0) else base.currentLayer
            val totLayer = if (pr.has("total_layer_num")) pr.optInt("total_layer_num", base.totalLayer).coerceAtLeast(0) else base.totalLayer
            val remainingSec = if (pr.has("mc_remaining_time")) {
                (pr.optInt("mc_remaining_time", 0).coerceAtLeast(0) * 60)
            } else {
                base.remainingSec
            }
            val filename = pr.optString("subtask_name", "").ifBlank { pr.optString("gcode_file", "") }
                .substringAfterLast('/')
                .ifBlank { base.filename }

            val partFan = parseBambuFan15(pr.opt("cooling_fan_speed")) ?: base.partFanSpeed
            val auxFan = parseBambuFan15(pr.opt("big_fan1_speed")) ?: base.auxFanSpeed
            val boxFan = parseBambuFan15(pr.opt("big_fan2_speed")) ?: base.boxFanSpeed

            var lightOn = base.lightOn
            pr.optJSONArray("lights_report")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val l = arr.optJSONObject(i) ?: continue
                    if (l.optString("node") == "chamber_light") {
                        val m = l.optString("mode")
                        if (m == "on") lightOn = true
                        else if (m == "off") lightOn = false
                    }
                }
            }

            var speedMode = base.speedMode
            var reportedSpeed = base.reportedSpeedPercent
            var speedModeReported = base.speedModeReported
            if (pr.has("spd_lvl")) {
                val lvl = pr.optInt("spd_lvl", 2).coerceIn(1, 4)
                speedMode = lvl - 1
                speedModeReported = true
                reportedSpeed = when (lvl) {
                    1 -> 50
                    2 -> 100
                    3 -> 124
                    else -> 166
                }
            }

            val authorizationControl =
                if (pr.has("fun")) {
                    parseAuthorizationControl(pr.opt("fun")) ?: base.authorizationControl
                } else {
                    base.authorizationControl
                }

            return base.copy(
                state = state,
                filename = filename,
                progress = if (state == PrintJobState.IDLE) 0 else progress,
                currentLayer = if (state == PrintJobState.IDLE) 0 else curLayer,
                totalLayer = totLayer,
                remainingSec = if (state == PrintJobState.IDLE) null else remainingSec,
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
                reportedSpeedPercent = reportedSpeed,
                speedModeReported = speedModeReported,
                authorizationControl = authorizationControl,
                live = true,
            )
        }

        suspend fun probe(
            rawHost: String,
            serial: String,
            accessCode: String,
        ): CloudResult<LanPrintManager.DiscoveredPrinter> =
            withContext(Dispatchers.IO) {
                val (host, explicitPort) = LanPrintMonitorMoonraker.parseHostAndPort(rawHost)
                if (host.isBlank()) return@withContext CloudResult.Err(AppStrings.get(R.string.lan_err_enter_host))
                val port = explicitPort ?: DEFAULT_MQTT_PORT
                val code = accessCode.trim()
                if (code.isBlank()) {
                    return@withContext CloudResult.Err(AppStrings.get(R.string.lan_bambu_enter_access_code))
                }
                val resolvedSerial = serial.trim().ifBlank {
                    detectSerialFromTlsCert(host, port).orEmpty()
                }
                if (resolvedSerial.isBlank()) {
                    return@withContext CloudResult.Err(AppStrings.get(R.string.lan_bambu_no_mqtt, host, port))
                }

                var testClient: Mqtt3AsyncClient? = null
                try {
                    val auth = Mqtt3SimpleAuth.builder()
                        .username(MQTT_USER)
                        .password(code.toByteArray(Charsets.UTF_8))
                        .build()
                    val c = MqttClient.builder()
                        .useMqttVersion3()
                        .identifier("slicepilot-bb-probe-${(1000..9999).random()}")
                        .serverHost(host)
                        .serverPort(port)
                        .sslConfig(trustAllSslConfig())
                        .buildAsync()
                    testClient = c
                    c.connectWith().cleanSession(true).simpleAuth(auth).send().get(8, TimeUnit.SECONDS)
                    CloudResult.Ok(
                        LanPrintManager.DiscoveredPrinter(
                            ip = host,
                            serial = resolvedSerial,
                            model = "Bambu Lab",
                            name = "Bambu Lab ($resolvedSerial)",
                            lanMode = true,
                            needsAccessCode = true,
                            protocol = PrinterProtocol.BAMBU_LAN,
                            port = port,
                        ),
                    )
                } catch (e: Exception) {
                    if (LanPrintManager.isMqttAuthFailure(e)) {
                        CloudResult.Err(AppStrings.get(R.string.lan_bambu_access_code_rejected))
                    } else {
                        CloudResult.Err(AppStrings.get(R.string.lan_bambu_connect_failed, host, port, e.message ?: e.javaClass.simpleName))
                    }
                } finally {
                    try { testClient?.disconnect() } catch (_: Exception) {}
                }
            }

        /** Pack a raw `.gcode` file into a minimal `.gcode.3mf` (`Metadata/plate_1.gcode`) for Bambu FTPS+MQTT. */
        internal fun ensureBambu3mf(gcode: File): Pair<File, Boolean> {
            if (gcode.name.endsWith(".3mf", ignoreCase = true)) return gcode to false
            val tmp = File(gcode.parentFile ?: File("/tmp"), gcode.nameWithoutExtension + ".gcode.3mf")
            ZipOutputStream(FileOutputStream(tmp)).use { zos ->
                zos.putNextEntry(ZipEntry("Metadata/plate_1.gcode"))
                gcode.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
            return tmp to true
        }

        /** Upload [file] over implicit FTPS `:990` (TLSv1.2, `PROT P` with `PROT C` fallback for A1). */
        internal fun uploadFtps(
            host: String,
            accessCode: String,
            file: File,
            remoteName: String,
            port: Int = DEFAULT_FTPS_PORT,
        ): CloudResult<Unit> {
            val sslCtx = trustAllSslContext()
            var ctrl: SSLSocket? = null
            var dataSock: java.net.Socket? = null
            return try {
                val s = sslCtx.socketFactory.createSocket() as SSLSocket
                ctrl = s
                s.enabledProtocols = arrayOf("TLSv1.2")
                s.connect(InetSocketAddress(host, port), 10_000)
                s.soTimeout = 30_000
                s.startHandshake()

                val reader = BufferedReader(InputStreamReader(BufferedInputStream(s.inputStream), Charsets.US_ASCII))
                val writer = OutputStreamWriter(s.outputStream, Charsets.US_ASCII)

                fun readResp(): Pair<Int, String> {
                    val first = reader.readLine() ?: throw java.io.EOFException("FTPS closed")
                    val code = first.take(3).toIntOrNull() ?: 0
                    val sb = StringBuilder(first)
                    if (first.length >= 4 && first[3] == '-') {
                        val endPrefix = "$code "
                        while (true) {
                            val line = reader.readLine() ?: break
                            sb.append('\n').append(line)
                            if (line.startsWith(endPrefix)) break
                        }
                    }
                    return code to sb.toString()
                }

                fun cmd(line: String): Pair<Int, String> {
                    writer.write(line + "\r\n")
                    writer.flush()
                    return readResp()
                }

                val (gCode, _) = readResp()
                if (gCode !in 200..299) return CloudResult.Err(AppStrings.get(R.string.lan_bambu_ftps_step_failed, "greeting", gCode))
                val (uCode, _) = cmd("USER $MQTT_USER")
                if (uCode !in 200..399) return CloudResult.Err(AppStrings.get(R.string.lan_bambu_ftps_step_failed, "USER", uCode))
                val (pCode, _) = cmd("PASS $accessCode")
                if (pCode !in 200..299) return CloudResult.Err(AppStrings.get(R.string.lan_bambu_ftps_access_code, pCode))

                cmd("PBSZ 0")
                var useTlsData = true
                val (protP, _) = cmd("PROT P")
                if (protP !in 200..299) {
                    cmd("PROT C")
                    useTlsData = false
                }
                cmd("TYPE I")

                val (pasvCode, pasvMsg) = cmd("PASV")
                if (pasvCode != 227) return CloudResult.Err(AppStrings.get(R.string.lan_bambu_ftps_step_failed, "PASV", pasvCode))
                val m = Regex("""\((\d+),(\d+),(\d+),(\d+),(\d+),(\d+)\)""").find(pasvMsg)
                    ?: return CloudResult.Err(AppStrings.get(R.string.lan_bambu_ftps_invalid_pasv))
                val dataPort = m.groupValues[5].toInt() * 256 + m.groupValues[6].toInt()

                val ds: java.net.Socket = if (useTlsData) {
                    (sslCtx.socketFactory.createSocket() as SSLSocket).apply {
                        enabledProtocols = arrayOf("TLSv1.2")
                        connect(InetSocketAddress(host, dataPort), 10_000)
                        soTimeout = 60_000
                        startHandshake()
                    }
                } else {
                    java.net.Socket().apply {
                        connect(InetSocketAddress(host, dataPort), 10_000)
                        soTimeout = 60_000
                    }
                }
                dataSock = ds

                val (storCode, storMsg) = cmd("STOR /$remoteName")
                if (storCode !in 100..199) {
                    if (storCode == 553 || storCode == 452 || storCode == 552) {
                        return CloudResult.Err(AppStrings.get(R.string.lan_bambu_sd_card, storCode))
                    }
                    return CloudResult.Err(AppStrings.get(R.string.lan_bambu_ftps_transfer_failed, storCode, storMsg.take(80)))
                }

                file.inputStream().use { ins ->
                    ds.getOutputStream().use { out ->
                        ins.copyTo(out, 64 * 1024)
                        out.flush()
                    }
                }
                try { ds.close() } catch (_: Exception) {}
                dataSock = null

                val (doneCode, doneMsg) = readResp()
                try { cmd("QUIT") } catch (_: Exception) {}
                if (doneCode in 200..299) CloudResult.Ok(Unit)
                else CloudResult.Err(AppStrings.get(R.string.lan_bambu_ftps_transfer_failed, doneCode, doneMsg.take(80)))
            } catch (e: Exception) {
                CloudResult.Err(AppStrings.get(R.string.lan_err_upload_failed_detail, "Bambu FTPS", e.message ?: e.javaClass.simpleName))
            } finally {
                try { dataSock?.close() } catch (_: Exception) {}
                try { ctrl?.close() } catch (_: Exception) {}
            }
        }

        suspend fun uploadAndPrint(
            printer: LanPrintManager.DiscoveredPrinter,
            gcode: File,
            accessCode: String,
            slots: List<PrintSlot>,
            bedLeveling: Boolean,
            onStatus: (String) -> Unit,
        ): CloudResult<Unit> =
            withContext(Dispatchers.IO) {
                val baseName = gcode.name
                    .replace(Regex("""\.gcode\.3mf$""", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("""\.(gcode|gco|g|3mf)$""", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("""[^\w.\-()+]"""), "_")
                    .take(60)
                    .ifBlank { "print" }
                val remote = "$baseName.gcode.3mf"
                val (packFile, isTemp) = ensureBambu3mf(gcode)
                try {
                    onStatus(AppStrings.get(R.string.lan_status_uploading_ftps, remote))
                    val up = uploadFtps(printer.ip, accessCode, packFile, remote)
                    if (up is CloudResult.Err) return@withContext up

                    val md5 = MessageDigest.getInstance("MD5").let { md ->
                        packFile.inputStream().use { ins ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = ins.read(buf)
                                if (n < 0) break
                                md.update(buf, 0, n)
                            }
                        }
                        md.digest().joinToString("") { "%02X".format(it) }
                    }

                    onStatus(AppStrings.get(R.string.cl_bambu_status_starting_print_on, printer.name.ifBlank { printer.ip }))
                    val port = if (printer.port in 1..65535) printer.port else DEFAULT_MQTT_PORT
                    val serial = printer.serial.ifBlank { detectSerialFromTlsCert(printer.ip, port).orEmpty() }
                    if (serial.isBlank()) return@withContext CloudResult.Err(AppStrings.get(R.string.lan_bambu_missing_serial))

                    val useAms = slots.isNotEmpty()
                    val amsMapping = JSONArray()
                    val amsMapping2 = JSONArray()
                    if (useAms) {
                        val maxTool = (slots.maxOfOrNull { it.t } ?: 0) + 1
                        val mapArr = IntArray(maxTool) { -1 }
                        val map2List = MutableList(maxTool) { JSONObject().put("ams_id", 255).put("slot_id", 255) }
                        for (s in slots) {
                            if (s.t in 0 until maxTool) {
                                mapArr[s.t] = s.canvasId * 4 + s.trayId
                                map2List[s.t] = JSONObject().put("ams_id", s.canvasId).put("slot_id", s.trayId)
                            }
                        }
                        mapArr.forEach { amsMapping.put(it) }
                        map2List.forEach { amsMapping2.put(it) }
                    } else {
                        amsMapping.put(-1)
                        amsMapping2.put(JSONObject().put("ams_id", 255).put("slot_id", 255))
                    }

                    val cmd = JSONObject().put(
                        "print",
                        JSONObject()
                            .put("sequence_id", (10000..99999).random().toString())
                            .put("command", "project_file")
                            .put("param", "Metadata/plate_1.gcode")
                            .put("subtask_name", baseName)
                            .put("url", "ftp://$remote")
                            .put("file", remote)
                            .put("md5", md5)
                            .put("project_id", "0")
                            .put("profile_id", "0")
                            .put("task_id", "0")
                            .put("subtask_id", "0")
                            .put("job_id", 0)
                            .put("bed_type", "auto")
                            .put("bed_leveling", bedLeveling)
                            .put("auto_bed_leveling", if (bedLeveling) 1 else 0)
                            .put("flow_cali", false)
                            .put("vibration_cali", false)
                            .put("layer_inspect", false)
                            .put("timelapse", false)
                            .put("use_ams", useAms)
                            .put("ams_mapping", amsMapping)
                            .put("ams_mapping2", amsMapping2),
                    )

                    var mqtt: Mqtt3AsyncClient? = null
                    try {
                        val auth = Mqtt3SimpleAuth.builder()
                            .username(MQTT_USER)
                            .password(accessCode.toByteArray(Charsets.UTF_8))
                            .build()
                        val c = MqttClient.builder()
                            .useMqttVersion3()
                            .identifier("slicepilot-bb-start-${(1000..9999).random()}")
                            .serverHost(printer.ip)
                            .serverPort(port)
                            .sslConfig(trustAllSslConfig())
                            .buildAsync()
                        mqtt = c
                        c.connectWith().cleanSession(true).simpleAuth(auth).send().get(10, TimeUnit.SECONDS)
                        c.publishWith()
                            .topic("device/$serial/request")
                            .payload(cmd.toString().toByteArray(Charsets.UTF_8))
                            .send()
                            .get(10, TimeUnit.SECONDS)
                        delay(500)
                        CloudResult.Ok(Unit)
                    } catch (e: Exception) {
                        CloudResult.Err(AppStrings.get(R.string.lan_bambu_mqtt_start_failed, e.message ?: e.javaClass.simpleName))
                    } finally {
                        try { mqtt?.disconnect() } catch (_: Exception) {}
                    }
                } finally {
                    if (isTemp) try { packFile.delete() } catch (_: Exception) {}
                }
            }
    }
}
