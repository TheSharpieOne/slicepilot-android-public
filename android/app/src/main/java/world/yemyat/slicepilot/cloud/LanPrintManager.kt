package world.yemyat.slicepilot.cloud

import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import world.yemyat.slicepilot.tracking.EventNotifier
import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient
import com.hivemq.client.mqtt.mqtt3.message.auth.Mqtt3SimpleAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit

/**
 * Local-network printing for Elegoo printers (no account required).
 *
 * Mirrors ELEGOO's open-source elegoo-link LAN flow:
 *  - UDP discovery (port 52700 for CC2).
 *  - Chunked HTTP PUT /upload (CC2) with X-Token.
 *  - Start print over the printer's LAN MQTT (method 1020).
 */
class LanPrintManager {

    data class DiscoveredPrinter(
        val ip: String,
        val serial: String,
        val model: String,
        val name: String,
        val lanMode: Boolean = false,
        /** True when the printer advertises that it requires a custom access code. */
        val needsAccessCode: Boolean = false,
        val protocol: PrinterProtocol =
            if (isCc1Model(model)) PrinterProtocol.CC1_SDCP else PrinterProtocol.CC2_MQTT,
        val port: Int = protocol.defaultPort,
    )

    suspend fun print(
        context: Context,
        gcode: File,
        target: DiscoveredPrinter? = null,
        slots: List<PrintSlot> = emptyList(),
        accessCode: String = CC2_DEFAULT_TOKEN,
        bedLeveling: Boolean = false,
        cc2Monitor: LanPrintMonitor? = null,
        onStatus: (String) -> Unit,
    ): CloudResult<Unit> =
        withContext(Dispatchers.IO) {
            if (!gcode.exists()) return@withContext CloudResult.Err(AppStrings.get(R.string.cl_sliced_file_not_found))
            if (gcode.length() <= 0L) return@withContext CloudResult.Err(AppStrings.get(R.string.cl_sliced_gcode_empty))

            val printer = target ?: run {
                onStatus(AppStrings.get(R.string.lan_status_searching))
                discoverAll(context, timeoutMs = 5000).firstOrNull()
            } ?: return@withContext CloudResult.Err(AppStrings.get(R.string.lan_err_no_printer_on_wifi))

            when (printer.protocol) {
                PrinterProtocol.MOONRAKER ->
                    return@withContext printMoonraker(printer, gcode, accessCode, slots, bedLeveling, onStatus)
                PrinterProtocol.OCTOPRINT ->
                    return@withContext LanPrintMonitorOctoPrint.uploadAndPrint(printer, gcode, accessCode, onStatus)
                PrinterProtocol.PRUSALINK ->
                    return@withContext LanPrintMonitorPrusaLink.uploadAndPrint(printer, gcode, accessCode, onStatus)
                PrinterProtocol.FLASHFORGE ->
                    return@withContext LanPrintMonitorFlashForge.uploadAndPrint(printer, gcode, accessCode, slots, bedLeveling, onStatus)
                PrinterProtocol.CREALITY_WS ->
                    return@withContext LanPrintMonitorCreality.uploadAndPrint(printer, gcode, slots, onStatus)
                PrinterProtocol.BAMBU_LAN ->
                    return@withContext LanPrintMonitorBambu.uploadAndPrint(printer, gcode, accessCode, slots, bedLeveling, onStatus)
                PrinterProtocol.ANYCUBIC_LAN ->
                    return@withContext LanPrintMonitorAnycubic.uploadAndPrint(printer, gcode, slots, bedLeveling, onStatus)
                PrinterProtocol.CC1_SDCP, PrinterProtocol.CC2_MQTT -> Unit
            }

            val token = accessCode.ifBlank { CC2_DEFAULT_TOKEN }

            val isCentauri = printer.model.contains("Centauri", ignoreCase = true) || printer.model.contains("CC", ignoreCase = true)
            if (!isCentauri) {
                return@withContext CloudResult.Err(AppStrings.get(R.string.lan_err_centauri_only, printer.model))
            }
            if (printer.protocol == PrinterProtocol.CC1_SDCP || isCc1Model(printer.model)) {
                return@withContext printCc1(printer, gcode, slots, bedLeveling, onStatus)
            }

            onStatus(AppStrings.get(R.string.lan_status_uploading_to, printer.name.ifBlank { printer.ip }))
            val uploadStartedAt = System.currentTimeMillis()
            EventNotifier.trackEvent(
                "print_upload_started",
                mapOf(
                    "transport" to "lan",
                    "size_bytes" to gcode.length(),
                ),
            )
            val up = uploadCc2(printer.ip, gcode, token)
            if (up is CloudResult.Err) {
                EventNotifier.trackError(
                    "http_upload_failed",
                    null,
                    mapOf(
                        "transport" to "lan",
                        "duration_ms" to (System.currentTimeMillis() - uploadStartedAt),
                        "message" to up.message,
                    ),
                )
                return@withContext up
            }
            EventNotifier.trackEvent(
                "print_upload_completed",
                mapOf(
                    "transport" to "lan",
                    "duration_ms" to (System.currentTimeMillis() - uploadStartedAt),
                ),
            )

            onStatus(AppStrings.get(R.string.cl_status_starting_print))
            EventNotifier.trackEvent(
                "print_mqtt_start_sent",
                mapOf(
                    "transport" to "lan",
                ),
            )
            return@withContext if (cc2Monitor != null) {
                cc2Monitor.startPrint(
                    ip = printer.ip,
                    serialNumber = printer.serial,
                    accessCode = token,
                    fileName = gcode.name,
                    slots = slots,
                    bedLeveling = bedLeveling,
                    onStatus = onStatus,
                )
            } else {
                startPrintCc2(printer.ip, printer.serial, gcode.name, slots, token, bedLeveling, onStatus)
            }
        }

    private val cc1Http by lazy {
        SharedHttpClient.base.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            // The last chunk is answered only after the printer has MD5-checked the whole file.
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    private suspend fun printCc1(
        printer: DiscoveredPrinter,
        gcode: File,
        slots: List<PrintSlot>,
        bedLeveling: Boolean,
        onStatus: (String) -> Unit,
    ): CloudResult<Unit> {
        onStatus(AppStrings.get(R.string.lan_status_uploading_to, printer.name.ifBlank { printer.ip }))
        val uploadStartedAt = System.currentTimeMillis()
        EventNotifier.trackEvent(
            "print_upload_started",
            mapOf(
                "transport" to "lan-cc1",
                "size_bytes" to gcode.length(),
            ),
        )
        val up = uploadCc1(printer.ip, cc1UploadPorts(printer.port), gcode, onStatus)
        if (up is CloudResult.Err) {
            EventNotifier.trackError(
                "http_upload_failed",
                null,
                mapOf(
                    "transport" to "lan-cc1",
                    "message" to up.message,
                    "duration_ms" to (System.currentTimeMillis() - uploadStartedAt),
                ),
            )
            return up
        }
        EventNotifier.trackEvent(
            "print_upload_completed",
            mapOf(
                "transport" to "lan-cc1",
                "duration_ms" to (System.currentTimeMillis() - uploadStartedAt),
            ),
        )
        onStatus(AppStrings.get(R.string.cl_status_starting_print))
        val params = buildCc1StartPrintParams(gcode.name, slots, bedLeveling)
        var res = LanPrintMonitorCC1.oneShotCommandDetailed(
            printer.ip, printer.serial, LanPrintMonitorCC1.CMD_START_PRINT, params,
        )
        // CC1 firmware occasionally needs a beat to flush/index a freshly uploaded file before
        // accepting CMD_START_PRINT (Ack 2 = file not found); retry once after a short pause.
        if (!res.ok && res.ack == 2) {
            delay(600)
            res = LanPrintMonitorCC1.oneShotCommandDetailed(
                printer.ip, printer.serial, LanPrintMonitorCC1.CMD_START_PRINT, params,
            )
        }
        return if (res.ok) {
            EventNotifier.trackEvent(
                "lan_cc1_print_started",
                mapOf("transport" to "lan-cc1"),
            )
            CloudResult.Ok(Unit)
        } else {
            val friendly = LanPrintMonitorCC1.friendlyStartPrintAck(res.ack)
            EventNotifier.trackError(
                "lan_cc1_start_print_failed",
                null,
                mapOf(
                    "transport" to "lan-cc1",
                    "ack" to (res.ack ?: -1),
                    "reason" to res.reason,
                    "message" to friendly,
                ),
            )
            CloudResult.Err(friendly)
        }
    }

    /**
     * CC1 file upload: `POST /uploadFile/upload`, multipart form-data in 1 MiB chunks;
     * every chunk carries the whole-file MD5 (verified per chunk by the printer) and the
     * same Uuid for the transfer. Success per chunk: `{"code":"000000"}`.
     * (Framing from Elegoo's open-source elegoo-link SDK, confirmed by community probes.)
     */
    private fun uploadCc1(ip: String, ports: List<Int>, gcode: File, onStatus: (String) -> Unit): CloudResult<Unit> {
        val total = gcode.length()
        if (total <= 0) return CloudResult.Err(AppStrings.get(R.string.cl_sliced_gcode_empty))
        val md5 = MessageDigest.getInstance("MD5").let { d ->
            gcode.inputStream().use { input ->
                val buf = ByteArray(1024 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    d.update(buf, 0, n)
                }
            }
            d.digest().joinToString("") { "%02x".format(it) }
        }
        val uuid = UUID.randomUUID().toString()
        val chunkSize = 1024 * 1024
        var portIndex = 0
        RandomAccessFile(gcode, "r").use { raf ->
            var offset = 0L
            while (offset < total) {
                val len = minOf(chunkSize.toLong(), total - offset).toInt()
                val chunk = ByteArray(len)
                raf.seek(offset)
                raf.readFully(chunk)
                val body = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("Check", "1")
                    .addFormDataPart("S-File-MD5", md5)
                    .addFormDataPart("Offset", offset.toString())
                    .addFormDataPart("Uuid", uuid)
                    .addFormDataPart("TotalSize", total.toString())
                    .addFormDataPart(
                        "File",
                        gcode.name,
                        chunk.toRequestBody("application/octet-stream".toMediaType()),
                    )
                    .build()
                val port = ports[portIndex]
                val hostPart = if (port == 80) ip else "$ip:$port"
                val request = Request.Builder().url("http://$hostPart/uploadFile/upload").post(body).build()
                try {
                    cc1Http.newCall(request).execute().use { resp ->
                        val text = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful || !text.contains("000000")) {
                            return CloudResult.Err(AppStrings.get(R.string.lan_err_upload_http, "CC1", resp.code, text.take(120)))
                        }
                    }
                } catch (e: java.net.ConnectException) {
                    // Nothing listening on this port: SDCP v3 documents the upload on 3030, while
                    // stock CC1 also serves it on 80. Only switch before the first chunk landed.
                    if (offset == 0L && portIndex + 1 < ports.size) {
                        Log.w(TAG, "CC1 upload: port $port refused (${e.message}), trying ${ports[portIndex + 1]}")
                        portIndex++
                        continue
                    }
                    return CloudResult.Err(AppStrings.get(R.string.lan_err_upload_failed_detail, "CC1", e.message))
                } catch (e: Exception) {
                    return CloudResult.Err(AppStrings.get(R.string.lan_err_upload_failed_detail, "CC1", e.message))
                }
                offset += len
                onStatus(AppStrings.get(R.string.lan_status_uploading_percent, (offset * 100 / total).toInt()))
            }
        }
        return CloudResult.Ok(Unit)
    }

    // ---------------- Moonraker / COSMOS upload & start ----------------

    private val moonrakerProbeHttp by lazy {
        SharedHttpClient.base.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()
    }

    private val moonrakerUploadHttp by lazy {
        SharedHttpClient.base.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(180, TimeUnit.SECONDS)
            // With print=true Moonraker answers only after it has parsed the file's metadata
            // (and run object processing when enabled), which takes minutes for a large file on
            // COSMOS' CC1 SoC; a 60 s read timeout failed uploads that had actually landed.
            .readTimeout(MOONRAKER_UPLOAD_RESPONSE_TIMEOUT_S, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Upload G-code and immediately start printing on a Moonraker/COSMOS printer
     * via `POST /server/files/upload` with `root=gcodes` and `print=true`.
     */
    internal fun uploadAndPrintMoonrakerForTest(
        printer: DiscoveredPrinter,
        gcode: File,
        apiKey: String = "",
    ): CloudResult<Unit> = printMoonraker(printer, gcode, apiKey) {}

    private fun printMoonraker(
        printer: DiscoveredPrinter,
        gcode: File,
        apiKey: String,
        slots: List<PrintSlot> = emptyList(),
        bedLeveling: Boolean = false,
        onStatus: (String) -> Unit,
    ): CloudResult<Unit> {
        val total = gcode.length()
        if (total <= 0) return CloudResult.Err(AppStrings.get(R.string.cl_sliced_gcode_empty))
        val port = if (printer.port in 1..65535) printer.port else PrinterProtocol.MOONRAKER.defaultPort
        val hostPart = if (port == 80) printer.ip else "${printer.ip}:$port"
        val base = "http://$hostPart"
        val url = "$base/server/files/upload"
        val trimmedKey = apiKey.trim()
        val isU1 = printer.model.contains("Snapmaker U1", ignoreCase = true)

        onStatus(AppStrings.get(R.string.lan_status_uploading_to, printer.name.ifBlank { printer.ip }))
        val startedAt = System.currentTimeMillis()
        EventNotifier.trackEvent(
            "print_upload_started",
            mapOf(
                "transport" to "lan-moonraker",
                "port" to port,
                "size_bytes" to total,
            ),
        )

        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("root", "gcodes")
            .addFormDataPart("print", if (isU1) "false" else "true")
            .addFormDataPart(
                "file",
                gcode.name,
                ProgressFileRequestBody(gcode, "application/octet-stream".toMediaType()) { sent ->
                    if (sent >= total) {
                        onStatus(AppStrings.get(R.string.lan_status_upload_complete))
                    } else {
                        onStatus(AppStrings.get(R.string.lan_status_uploading_percent, (sent * 100 / total).toInt()))
                    }
                },
            )
            .build()
        val reqBuilder = Request.Builder().url(url).post(body)
        if (trimmedKey.isNotBlank() && trimmedKey != CC2_DEFAULT_TOKEN) {
            reqBuilder.header("X-Api-Key", trimmedKey)
        }
        return try {
            val uploadedName = moonrakerUploadHttp.newCall(reqBuilder.build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (resp.code == 401 || resp.code == 403) {
                    return CloudResult.Err(ACCESS_CODE_REJECTED_MESSAGE)
                }
                if (!resp.isSuccessful) {
                    EventNotifier.trackError(
                        "http_upload_failed",
                        null,
                        mapOf(
                            "transport" to "lan-moonraker",
                            "code" to resp.code,
                            "message" to text.take(160),
                            "duration_ms" to (System.currentTimeMillis() - startedAt),
                        ),
                    )
                    return CloudResult.Err(AppStrings.get(R.string.lan_err_upload_http, "Moonraker", resp.code, text.take(120)))
                }
                EventNotifier.trackEvent(
                    "print_upload_completed",
                    mapOf(
                        "transport" to "lan-moonraker",
                        "duration_ms" to (System.currentTimeMillis() - startedAt),
                    ),
                )
                try {
                    val j = JSONObject(text)
                    (j.optJSONObject("result") ?: j).optJSONObject("item")?.optString("path", "").orEmpty().ifBlank { gcode.name }
                } catch (_: Exception) {
                    gcode.name
                }
            }

            if (isU1) {
                onStatus(AppStrings.get(R.string.lan_status_configuring_u1))
                val u1Lines = buildSnapmakerU1PrePrintGcode(slots, bedLeveling)
                for (line in u1Lines) {
                    val gReq = Request.Builder()
                        .url("$base/printer/gcode/script?script=${java.net.URLEncoder.encode(line, "UTF-8")}")
                        .post("".toRequestBody(null))
                        .apply {
                            if (trimmedKey.isNotBlank() && trimmedKey != CC2_DEFAULT_TOKEN) {
                                header("X-Api-Key", trimmedKey)
                            }
                        }
                        .build()
                    try { moonrakerUploadHttp.newCall(gReq).execute().close() } catch (_: Exception) {}
                }
                val startReq = Request.Builder()
                    .url("$base/printer/print/start?filename=${java.net.URLEncoder.encode(uploadedName, "UTF-8")}")
                    .post("".toRequestBody(null))
                    .apply {
                        if (trimmedKey.isNotBlank() && trimmedKey != CC2_DEFAULT_TOKEN) {
                            header("X-Api-Key", trimmedKey)
                        }
                    }
                    .build()
                moonrakerUploadHttp.newCall(startReq).execute().use { sResp ->
                    if (!sResp.isSuccessful) {
                        val errText = sResp.body?.string().orEmpty().take(120)
                        return CloudResult.Err(AppStrings.get(R.string.lan_err_moonraker_start_http, sResp.code, errText))
                    }
                }
            }
            CloudResult.Ok(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Moonraker upload failed", e)
            EventNotifier.trackError(
                "http_upload_failed",
                e,
                mapOf(
                    "transport" to "lan-moonraker",
                    "duration_ms" to (System.currentTimeMillis() - startedAt),
                ),
            )
            CloudResult.Err(friendlyLanError(printer.ip, e.message ?: AppStrings.get(R.string.lan_err_upload_failed)))
        }
    }

    /** Probe a LAN printer by explicit protocol and host/credentials. */
    suspend fun probeByProtocol(
        protocol: PrinterProtocol,
        rawHost: String,
        serial: String = "",
        accessCode: String = "",
    ): CloudResult<DiscoveredPrinter> =
        when (protocol) {
            PrinterProtocol.MOONRAKER -> probeMoonraker(rawHost, accessCode)
            PrinterProtocol.OCTOPRINT -> LanPrintMonitorOctoPrint.probe(rawHost, accessCode)
            PrinterProtocol.PRUSALINK -> LanPrintMonitorPrusaLink.probe(rawHost, accessCode)
            PrinterProtocol.FLASHFORGE -> LanPrintMonitorFlashForge.probe(rawHost, serial, accessCode)
            PrinterProtocol.CREALITY_WS -> LanPrintMonitorCreality.probe(rawHost)
            PrinterProtocol.BAMBU_LAN -> LanPrintMonitorBambu.probe(rawHost, serial, accessCode)
            PrinterProtocol.ANYCUBIC_LAN -> LanPrintMonitorAnycubic.probe(rawHost)
            PrinterProtocol.CC1_SDCP, PrinterProtocol.CC2_MQTT -> {
                val (host, explicitPort) = LanPrintMonitorMoonraker.parseHostAndPort(rawHost)
                if (host.isBlank()) {
                    CloudResult.Err(AppStrings.get(R.string.lan_err_enter_host))
                } else {
                    val sn = serial.trim().ifBlank { host }
                    CloudResult.Ok(
                        DiscoveredPrinter(
                            ip = host,
                            serial = sn,
                            model = if (protocol == PrinterProtocol.CC1_SDCP) "Centauri Carbon" else "Centauri Carbon 2",
                            name = "${protocol.displayName} ($host)",
                            lanMode = true,
                            needsAccessCode = protocol == PrinterProtocol.CC2_MQTT && accessCode.isNotBlank(),
                            protocol = protocol,
                            port = explicitPort ?: protocol.defaultPort,
                        ),
                    )
                }
            }
        }

    /**
     * Probe an IP or hostname (with optional `:port`) for a Moonraker/COSMOS server.
     * Tries port 80 first (COSMOS default), then 7125 (standard Moonraker), unless a
     * specific port was included in [rawHost].
     */
    suspend fun probeMoonraker(
        rawHost: String,
        apiKey: String = "",
    ): CloudResult<DiscoveredPrinter> =
        withContext(Dispatchers.IO) {
            val (host, explicitPort) = LanPrintMonitorMoonraker.parseHostAndPort(rawHost)
            if (host.isBlank()) return@withContext CloudResult.Err(AppStrings.get(R.string.lan_err_enter_host))
            val ports = if (explicitPort != null) listOf(explicitPort) else listOf(80, 7125)
            val trimmedKey = apiKey.trim()
            var authRequired = false
            var lastErr = AppStrings.get(R.string.lan_err_no_moonraker_at, host)

            for (port in ports) {
                val base = if (port == 80) "http://$host" else "http://$host:$port"
                val infoReq = Request.Builder().url("$base/server/info").apply {
                    if (trimmedKey.isNotBlank() && trimmedKey != CC2_DEFAULT_TOKEN) {
                        header("X-Api-Key", trimmedKey)
                    }
                }.build()
                try {
                    moonrakerProbeHttp.newCall(infoReq).execute().use { resp ->
                        if (resp.code == 401 || resp.code == 403) {
                            authRequired = true
                            lastErr = AppStrings.get(R.string.lan_err_moonraker_api_key, host, port)
                            return@use
                        }
                        if (!resp.isSuccessful) {
                            lastErr = AppStrings.get(R.string.lan_err_http_from, resp.code, host, port)
                            return@use
                        }
                        val body = resp.body?.string().orEmpty()
                        val serverJson = try { JSONObject(body) } catch (_: Exception) { return@use }
                        val serverResult = serverJson.optJSONObject("result") ?: return@use
                        if (!serverResult.has("klippy_state") && !serverResult.has("moonraker_version")) {
                            return@use
                        }
                        val printerInfo = fetchJsonOptional("$base/printer/info", trimmedKey)
                        val objectsInfo = fetchJsonOptional("$base/printer/objects/list", trimmedKey)
                        val discovered = buildMoonrakerPrinter(
                            host = host,
                            port = port,
                            serverInfoResult = serverResult,
                            printerInfoResult = printerInfo?.optJSONObject("result"),
                            objectsListResult = objectsInfo?.optJSONObject("result"),
                        )
                        return@withContext CloudResult.Ok(discovered)
                    }
                } catch (e: Exception) {
                    lastErr = friendlyLanError(host, e.message ?: AppStrings.get(R.string.lan_err_connection_failed))
                }
            }
            if (authRequired) {
                CloudResult.Err(ACCESS_CODE_REJECTED_MESSAGE)
            } else {
                CloudResult.Err(lastErr)
            }
        }

    private fun fetchJsonOptional(url: String, apiKey: String): JSONObject? =
        try {
            val req = Request.Builder().url(url).apply {
                if (apiKey.isNotBlank() && apiKey != CC2_DEFAULT_TOKEN) {
                    header("X-Api-Key", apiKey)
                }
            }.build()
            moonrakerProbeHttp.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null
                else JSONObject(resp.body?.string().orEmpty())
            }
        } catch (_: Exception) {
            null
        }

    // ---------------- Discovery ----------------

    suspend fun discoverAll(context: Context, timeoutMs: Long = 5000): List<DiscoveredPrinter> =
        withContext(Dispatchers.IO) {
            val found = LinkedHashMap<String, DiscoveredPrinter>()
            var lock: WifiManager.MulticastLock? = null
            try {
                val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                lock = wifi?.createMulticastLock("elegoo-lan")?.apply {
                    setReferenceCounted(false)
                    try { acquire() } catch (_: Exception) {}
                }
            } catch (_: Exception) {
            }

            try {
                coroutineScope {
                    val moonrakerJob = async { discoverMoonrakerNsd(context, timeoutMs) }
                    // Anycubic LAN Mode answers neither CC2 UDP nor mDNS: SSDP `ac:3dprinter` + /24 sweep of :18910.
                    val anycubicJob = async { LanPrintMonitorAnycubic.discover(minOf(timeoutMs, 2500L)) }
                    val socket = DatagramSocket()
                    try {
                        socket.broadcast = true
                        socket.soTimeout = 400
                        val payload = """{"id":0,"method":7000}""".toByteArray(Charsets.UTF_8)
                        // CC1 answers a plain "M99999" on UDP 3000 (SDCP), not the CC2 JSON probe.
                        val cc1Payload = "M99999".toByteArray(Charsets.UTF_8)
                        val targets = broadcastAddresses()
                        val buffer = ByteArray(8192)
                        val deadline = System.currentTimeMillis() + timeoutMs
                        var lastSend = 0L

                        while (System.currentTimeMillis() < deadline) {
                            if (System.currentTimeMillis() - lastSend > 700) {
                                for (addr in targets) {
                                    try {
                                        socket.send(DatagramPacket(payload, payload.size, InetAddress.getByName(addr), CC2_DISCOVERY_PORT))
                                        socket.send(DatagramPacket(cc1Payload, cc1Payload.size, InetAddress.getByName(addr), CC1_DISCOVERY_PORT))
                                    } catch (_: Exception) {
                                    }
                                }
                                lastSend = System.currentTimeMillis()
                            }
                            try {
                                val packet = DatagramPacket(buffer, buffer.size)
                                socket.receive(packet)
                                val ip = packet.address?.hostAddress ?: continue
                                val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                                val json = try { JSONObject(text) } catch (_: Exception) { continue }
                                // CC1 SDCP reply: {"Id", "Data":{Name, MachineName, MainboardID, …}}
                                json.optJSONObject("Data")?.let { data ->
                                    val mainboard = data.optString("MainboardID", "")
                                    if (mainboard.isBlank()) return@let
                                    found["cc1-$mainboard"] = DiscoveredPrinter(
                                        ip = ip,
                                        serial = mainboard,
                                        model = data.optString("MachineName", ""),
                                        name = data.optString("Name", ""),
                                        lanMode = true,
                                        needsAccessCode = false,
                                        protocol = PrinterProtocol.CC1_SDCP,
                                    )
                                    return@let
                                }
                                val result = json.optJSONObject("result") ?: continue
                                val serial = result.optString("sn", "")
                                if (serial.isBlank()) continue
                                found[serial] = DiscoveredPrinter(
                                    ip = ip,
                                    serial = serial,
                                    model = result.optString("machine_model", ""),
                                    name = result.optString("host_name", ""),
                                    lanMode = result.optInt("lan_status", 0) == 1,
                                    needsAccessCode = result.optInt("token_status", 0) != 0,
                                    protocol = PrinterProtocol.CC2_MQTT,
                                )
                            } catch (_: SocketTimeoutException) {
                            } catch (_: Exception) {
                            }
                        }
                    } finally {
                        try { socket.close() } catch (_: Exception) {}
                    }

                    for (mp in moonrakerJob.await()) {
                        found.putIfAbsent("moonraker-${mp.ip}:${mp.port}", mp)
                    }
                    for (ap in anycubicJob.await()) {
                        found.putIfAbsent("anycubic-${ap.serial}", ap)
                    }
                }
            } finally {
                try { lock?.release() } catch (_: Exception) {}
            }
            val cc1Found = found.filterKeys { it.startsWith("cc1-") }.values
            if (cc1Found.isNotEmpty()) {
                EventNotifier.trackEvent(
                    "lan_cc1_discovered",
                    mapOf(
                        "count" to cc1Found.size,
                        "models" to cc1Found.joinToString(",") { it.model }.take(100),
                    ),
                )
            }
            val moonrakerFound = found.values.filter { it.protocol == PrinterProtocol.MOONRAKER }
            if (moonrakerFound.isNotEmpty()) {
                EventNotifier.trackEvent(
                    "lan_moonraker_discovered",
                    mapOf(
                        "count" to moonrakerFound.size,
                        "models" to moonrakerFound.joinToString(",") { it.model }.take(100),
                    ),
                )
            }
            found.values.toList()
        }

    /**
     * Browse mDNS (`_moonraker._tcp.` and printer-named `_http._tcp.`) using Android NsdManager,
     * confirming each resolved host with `GET /server/info`.
     */
    private suspend fun discoverMoonrakerNsd(
        context: Context,
        timeoutMs: Long,
    ): List<DiscoveredPrinter> =
        withContext(Dispatchers.IO) {
            val nsd = try {
                context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
            } catch (_: Exception) {
                null
            } ?: return@withContext emptyList()

            val candidates = ConcurrentLinkedQueue<Pair<String, Int>>()
            val listeners = mutableListOf<NsdManager.DiscoveryListener>()
            val serviceTypes = listOf("_moonraker._tcp.", "_http._tcp.")

            for (svcType in serviceTypes) {
                val listener = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(regType: String) {}
                    override fun onDiscoveryStopped(serviceType: String) {}
                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
                    override fun onServiceLost(service: NsdServiceInfo) {}

                    override fun onServiceFound(service: NsdServiceInfo) {
                        val sName = service.serviceName.orEmpty()
                        if (svcType == "_http._tcp.") {
                            val match = listOf("cosmos", "centauri", "moonraker", "klipper", "fluidd", "mainsail")
                                .any { sName.contains(it, ignoreCase = true) }
                            if (!match) return
                        }
                        try {
                            @Suppress("DEPRECATION")
                            nsd.resolveService(
                                service,
                                object : NsdManager.ResolveListener {
                                    override fun onResolveFailed(si: NsdServiceInfo, err: Int) {}
                                    override fun onServiceResolved(si: NsdServiceInfo) {
                                        @Suppress("DEPRECATION")
                                        val host = si.host?.hostAddress ?: return
                                        val port = si.port.takeIf { it in 1..65535 } ?: 80
                                        candidates.add(host to port)
                                    }
                                },
                            )
                        } catch (_: Exception) {
                        }
                    }
                }
                try {
                    nsd.discoverServices(svcType, NsdManager.PROTOCOL_DNS_SD, listener)
                    listeners.add(listener)
                } catch (_: Exception) {
                }
            }

            try {
                delay(minOf(timeoutMs, 3500L))
            } finally {
                for (l in listeners) {
                    try { nsd.stopServiceDiscovery(l) } catch (_: Exception) {}
                }
            }

            val seen = LinkedHashSet<Pair<String, Int>>()
            val out = mutableListOf<DiscoveredPrinter>()
            while (true) {
                val pair = candidates.poll() ?: break
                if (!seen.add(pair)) continue
                val (host, port) = pair
                when (val res = probeMoonraker("$host:$port")) {
                    is CloudResult.Ok -> out.add(res.value)
                    is CloudResult.Err -> {}
                }
            }
            out
        }

    // ---------------- Filament Query (LAN MQTT) ----------------

    suspend fun getFilament(
        ip: String,
        serial: String,
        accessCode: String = CC2_DEFAULT_TOKEN,
        timeoutMs: Long = 6000,
    ): FilamentInfo? = withContext(Dispatchers.IO) {
        if (ip.isBlank() || serial.isBlank()) return@withContext null
        val token = accessCode.ifBlank { CC2_DEFAULT_TOKEN }
        val clientId = "1_PC_" + (1000..9999).random()
        val requestId = clientId + "_req"
        val responses = ConcurrentLinkedQueue<String>()
        val registrations = ConcurrentLinkedQueue<String>()

        var client: Mqtt3AsyncClient? = null
        try {
            val auth = Mqtt3SimpleAuth.builder()
                .username(DEFAULT_MQTT_USER)
                .password(token.toByteArray(Charsets.UTF_8))
                .build()
            val c = MqttClient.builder()
                .useMqttVersion3()
                .identifier(clientId)
                .serverHost(ip)
                .serverPort(1883)
                .buildAsync()
            client = c

            c.connectWith().cleanSession(true).simpleAuth(auth).send().get(2500, TimeUnit.MILLISECONDS)
            Log.i(TAG, "LAN MQTT connected to $ip:1883 as $clientId (serial=$serial)")

            c.subscribeWith().topicFilter("elegoo/$serial/$clientId/api_response")
                .callback { pub -> responses.add(String(pub.payloadAsBytes, Charsets.UTF_8)) }
                .send().get(1500, TimeUnit.MILLISECONDS)
            c.subscribeWith().topicFilter("elegoo/$serial/$requestId/register_response")
                .callback { pub -> registrations.add(String(pub.payloadAsBytes, Charsets.UTF_8)) }
                .send().get(1500, TimeUnit.MILLISECONDS)
            c.subscribeWith().topicFilter("elegoo/$serial/api_status")
                .callback { pub -> responses.add(String(pub.payloadAsBytes, Charsets.UTF_8)) }
                .send().get(1500, TimeUnit.MILLISECONDS)

            val register = JSONObject()
                .put("client_id", clientId)
                .put("request_id", requestId)
                .toString()
            c.publishWith().topic("elegoo/$serial/api_register")
                .payload(register.toByteArray(Charsets.UTF_8))
                .send().get(1500, TimeUnit.MILLISECONDS)

            // Wait for the printer to acknowledge registration before issuing requests.
            val regDeadline = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < regDeadline && registrations.isEmpty()) {
                delay(100)
            }
            Log.i(TAG, "LAN register response: ${registrations.poll() ?: "(none)"}")

            // Ask for canvas status (2005) and full printer status (1002).
            for (method in listOf(2005, 1002)) {
                val req = JSONObject()
                    .put("id", method)
                    .put("method", method)
                    .put("params", JSONObject())
                    .toString()
                c.publishWith().topic("elegoo/$serial/$clientId/api_request")
                    .payload(req.toByteArray(Charsets.UTF_8))
                    .send().get(1500, TimeUnit.MILLISECONDS)
            }

            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val msg = responses.poll()
                if (msg != null) {
                    val info = parseLanFilamentMessage(msg)
                    if (info != null && (info.present || info.trays.isNotEmpty())) {
                        return@withContext info
                    }
                } else {
                    delay(100)
                }
            }
            null
        } catch (e: Exception) {
            Log.d(TAG, "LAN getFilament error for $ip ($serial): ${e.message}")
            null
        } finally {
            try { client?.disconnect() } catch (_: Exception) {}
        }
    }

    fun parseLanFilamentMessage(payload: String): FilamentInfo? =
        Companion.parseLanFilamentMessage(payload)

    private fun broadcastAddresses(): List<String> {
        val out = LinkedHashSet<String>()
        out.add("255.255.255.255")
        try {
            for (iface in NetworkInterface.getNetworkInterfaces()) {
                if (!iface.isUp || iface.isLoopback) continue
                for (ia in iface.interfaceAddresses) {
                    val address = ia.address ?: continue
                    if (address is java.net.Inet4Address) {
                        val broadcast = ia.broadcast
                        if (broadcast != null) out.add(broadcast.hostAddress ?: continue)
                    }
                }
            }
        } catch (_: Exception) {
        }
        return out.toList()
    }

    // ---------------- CC2 upload ----------------

    private fun uploadCc2(ip: String, file: File, token: String): CloudResult<Unit> {
        if (!file.exists()) return CloudResult.Err(AppStrings.get(R.string.cl_sliced_file_not_found))
        val total = file.length()
        if (total <= 0) return CloudResult.Err(AppStrings.get(R.string.cl_sliced_gcode_empty))
        val md5 = md5Hex(file)

        try {
            RandomAccessFile(file, "r").use { raf ->
                var offset = 0L
                while (offset < total) {
                    val len = minOf(CHUNK_SIZE.toLong(), total - offset).toInt()
                    val data = ByteArray(len)
                    raf.seek(offset)
                    raf.readFully(data)

                    var chunkError: String? = null
                    for (attempt in 0 until UPLOAD_CHUNK_ATTEMPTS) {
                        try {
                            val conn = URL("http://$ip/upload").openConnection() as HttpURLConnection
                            conn.requestMethod = "PUT"
                            conn.doOutput = true
                            conn.connectTimeout = 15000
                            conn.readTimeout = 180000
                            conn.setRequestProperty("Content-Type", "application/octet-stream")
                            conn.setRequestProperty("Content-Range", "bytes $offset-${offset + len - 1}/$total")
                            conn.setRequestProperty("X-File-Name", file.name)
                            conn.setRequestProperty("X-File-MD5", md5)
                            conn.setRequestProperty("X-Token", token)
                            conn.setFixedLengthStreamingMode(len)
                            conn.outputStream.use { it.write(data) }
                            val code = conn.responseCode
                            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                                ?.bufferedReader()?.use { it.readText() }.orEmpty()
                            conn.disconnect()
                            if (code == 401) {
                                return CloudResult.Err(ACCESS_CODE_REJECTED_MESSAGE)
                            }
                            if (code in 200..299) {
                                chunkError = null
                                break
                            }
                            chunkError = AppStrings.get(R.string.lan_err_upload_http_code, code, body.take(200))
                            if (code in 400..499) {
                                // Client/validation error: retrying won't help.
                                return CloudResult.Err(chunkError)
                            }
                        } catch (e: java.io.IOException) {
                            chunkError = friendlyLanError(ip, e.message ?: AppStrings.get(R.string.lan_err_upload_failed))
                            Log.w(TAG, "CC2 chunk offset=$offset attempt=${attempt + 1} failed: ${e.message}")
                        }
                        if (attempt + 1 < UPLOAD_CHUNK_ATTEMPTS) {
                            Thread.sleep(500L * (attempt + 1))
                        }
                    }
                    if (chunkError != null) {
                        return CloudResult.Err(chunkError)
                    }
                    offset += len
                }
            }
            return CloudResult.Ok(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "CC2 upload failed", e)
            return CloudResult.Err(friendlyLanError(ip, e.message ?: AppStrings.get(R.string.lan_err_upload_failed)))
        }
    }

    // ---------------- CC2 start print (LAN MQTT) ----------------

    private fun slotMapJson(slots: List<PrintSlot>): org.json.JSONArray = org.json.JSONArray().apply {
        slots.forEach { put(JSONObject().put("t", it.t).put("canvas_id", it.canvasId).put("tray_id", it.trayId)) }
    }

    private suspend fun startPrintCc2(
        ip: String,
        serial: String,
        fileName: String,
        slots: List<PrintSlot>,
        token: String,
        bedLeveling: Boolean = false,
        onStatus: ((String) -> Unit)? = null,
    ): CloudResult<Unit> {
        val retryDelaysMs = longArrayOf(3_000L, 5_000L, 8_000L, 10_000L)
        for (attempt in 0..retryDelaysMs.size) {
            val res = startPrintCc2Once(ip, serial, fileName, slots, token, bedLeveling)
            if (res !is CloudResult.Err || !isTransientRegistrationSlotError(res.message) || attempt == retryDelaysMs.size) {
                return res
            }
            onStatus?.invoke(AppStrings.get(R.string.lan_status_waiting_slot))
            delay(retryDelaysMs[attempt])
            onStatus?.invoke(AppStrings.get(R.string.cl_status_starting_print))
        }
        return CloudResult.Err(friendlyLanError(ip, "Printer registration failed: too many clients"))
    }

    private fun startPrintCc2Once(
        ip: String,
        serial: String,
        fileName: String,
        slots: List<PrintSlot>,
        token: String,
        bedLeveling: Boolean = false,
    ): CloudResult<Unit> {
        val clientId = "1_PC_" + (100000..999999).random()
        val requestId = clientId + "_req"
        val responses = ConcurrentLinkedQueue<String>()
        val registrations = ConcurrentLinkedQueue<String>()

        var client: Mqtt3AsyncClient? = null
        try {
            val auth = Mqtt3SimpleAuth.builder()
                .username(DEFAULT_MQTT_USER)
                .password(token.toByteArray(Charsets.UTF_8))
                .build()
            val c = MqttClient.builder()
                .useMqttVersion3()
                .identifier(clientId)
                .serverHost(ip)
                .serverPort(1883)
                .buildAsync()
            client = c

            c.connectWith().cleanSession(true).simpleAuth(auth).send().get(15, TimeUnit.SECONDS)

            c.subscribeWith().topicFilter("elegoo/$serial/$clientId/api_response")
                .callback { pub -> responses.add(String(pub.payloadAsBytes, Charsets.UTF_8)) }
                .send().get(10, TimeUnit.SECONDS)
            c.subscribeWith().topicFilter("elegoo/$serial/$requestId/register_response")
                .callback { pub -> registrations.add(String(pub.payloadAsBytes, Charsets.UTF_8)) }
                .send().get(10, TimeUnit.SECONDS)

            // Register this client with the printer.
            val register = JSONObject()
                .put("client_id", clientId)
                .put("request_id", requestId)
                .toString()
            c.publishWith().topic("elegoo/$serial/api_register")
                .payload(register.toByteArray(Charsets.UTF_8))
                .send().get(10, TimeUnit.SECONDS)

            val regDeadline = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < regDeadline && registrations.isEmpty()) {
                Thread.sleep(200)
            }
            val regMsg = registrations.poll()
            if (regMsg != null) {
                val reg = try { JSONObject(regMsg) } catch (_: Exception) { null }
                val err = reg?.optString("error", "") ?: ""
                if (err.isNotEmpty() && err != "ok") {
                    return CloudResult.Err(friendlyLanError(ip, AppStrings.get(R.string.lan_err_registration_failed, err)))
                }
            }

            val requestIdNum = (1000..9999).random()
            val params = JSONObject()
                .put("storage_media", "local")
                .put("filename", fileName)
                .put("config", CloudPrintManager.buildCc2StartPrintConfig(slots, bedLeveling))
            val message = JSONObject()
                .put("id", requestIdNum)
                .put("method", 1020)
                .put("params", params)
                .toString()
            c.publishWith().topic("elegoo/$serial/$clientId/api_request")
                .payload(message.toByteArray(Charsets.UTF_8))
                .send().get(10, TimeUnit.SECONDS)

            val deadline = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < deadline) {
                val msg = responses.poll()
                if (msg == null) {
                    Thread.sleep(150)
                    continue
                }
                val json = try { JSONObject(msg) } catch (_: Exception) { continue }
                if (json.optInt("id", -1) != requestIdNum) continue
                val code = json.optJSONObject("result")?.optInt("error_code", -1) ?: -1
                return if (code == 0) CloudResult.Ok(Unit)
                else CloudResult.Err(AppStrings.get(R.string.lan_err_rejected_start, code))
            }
            return CloudResult.Err(AppStrings.get(R.string.lan_err_no_response))
        } catch (e: Exception) {
            Log.e(TAG, "LAN start print failed", e)
            if (isMqttAuthFailure(e)) return CloudResult.Err(ACCESS_CODE_REJECTED_MESSAGE)
            return CloudResult.Err(friendlyLanError(ip, e.message ?: AppStrings.get(R.string.lan_err_lan_print_failed)))
        } finally {
            try { client?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun md5Hex(file: File): String {
        val md = MessageDigest.getInstance("MD5")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                md.update(buffer, 0, n)
            }
        }
        val sb = StringBuilder()
        for (b in md.digest()) sb.append(String.format("%02x", b))
        return sb.toString()
    }

    companion object {
        const val TAG = "LanPrint"
        const val CC2_DISCOVERY_PORT = 52700
        /** Centauri Carbon 1: "Centauri Carbon" (no "2"); SDCP over WebSocket, no access code. */
        fun isCc1Model(model: String): Boolean =
            model.contains("Centauri", ignoreCase = true) && !model.contains("2")
        const val CC1_DISCOVERY_PORT = 3000
        const val CC2_DEFAULT_TOKEN = "123456"
        private const val UPLOAD_CHUNK_ATTEMPTS = 3
        internal const val MOONRAKER_UPLOAD_RESPONSE_TIMEOUT_S = 300L
        private const val CC1_SDCP_HTTP_PORT = 3030

        /** HTTP ports to try for the CC1 upload: the configured one (default 80), then SDCP's 3030. */
        internal fun cc1UploadPorts(configuredPort: Int): List<Int> =
            listOf(if (configuredPort in 1..65535) configuredPort else 80, CC1_SDCP_HTTP_PORT).distinct()

        /** True when the printer refused the MQTT login because the access code (password) was wrong. */
        internal fun isMqttAuthFailure(e: Throwable): Boolean {
            val m = generateSequence<Throwable>(e) { it.cause }
                .joinToString(" ") { it.message?.lowercase().orEmpty() }
            return listOf(
                "not authorized", "not authorised",
                "not_authorized", "not_authorised",
                "bad user name", "bad_user_name", "bad username",
            ).any { m.contains(it) }
        }

        /** True when a CC2 `api_register` failure is a transient client-slot error worth backing off for. */
        internal fun isTransientRegistrationSlotError(raw: String): Boolean {
            val lower = raw.lowercase()
            return lower.contains("too many clients") ||
                lower.contains("already registered") ||
                lower.contains("max lan connections") ||
                // friendlyLanError() output is localized; recognize it in every language.
                raw == AppStrings.get(R.string.lan_err_max_connections)
        }

        internal fun parseLanFilamentMessage(payload: String): FilamentInfo? {
            try {
                val root = JSONObject(payload)
                var result: JSONObject = root.optJSONObject("result") ?: root.optJSONObject("data") ?: root

                // Status deltas may wrap the real payload in a JSON string.
                val report = result.optString("reportValue", "")
                if (report.startsWith("{")) {
                    result = try { JSONObject(report) } catch (_: Exception) { result }
                }

                // CC2 puts canvas/AMS data under result.canvas_info.
                val canvas: JSONObject = result.optJSONObject("canvas_info") ?: result

                fun trayFrom(obj: JSONObject, idx: Int, canvasId: Int): LoadedTray? {
                    val trayId = obj.optInt("tray_id", obj.optInt("trayId", idx))
                    val fType = obj.optString("filament_type", "").ifBlank { obj.optString("filamentType", "") }
                    val fName = obj.optString("filament_name", "").ifBlank { obj.optString("filamentName", "") }
                    val fColor = obj.optString("filament_color", "").ifBlank { obj.optString("filamentColor", "") }
                    val status = obj.optInt("status", 1)
                    if (status == 0 && fType.isBlank() && fName.isBlank() && fColor.isBlank()) return null
                    val name = fName.ifBlank { fType }.ifBlank { "Filament ${trayId + 1}" }
                    val type = fType.ifBlank { fName }.ifBlank { "PLA" }
                    return LoadedTray(trayId, name, type, normalizeColorHex(fColor), canvasId)
                }

                val trays = mutableListOf<LoadedTray>()
                var loadedInExtruder: LoadedTray? = null
                canvas.optJSONArray("canvas_list")?.let { canvasList ->
                    for (i in 0 until canvasList.length()) {
                        val cv = canvasList.optJSONObject(i) ?: continue
                        if (cv.has("connected") && cv.optInt("connected", 1) == 0) continue
                        val canvasId = cv.optInt("canvas_id", cv.optInt("canvasId", i))
                        val trayList = cv.optJSONArray("tray_list") ?: continue
                        for (j in 0 until trayList.length()) {
                            val obj = trayList.optJSONObject(j) ?: continue
                            trayFrom(obj, j, canvasId)?.let { tray ->
                                trays.add(tray)
                                if (obj.optInt("status", 0) == 2 && loadedInExtruder == null) {
                                    loadedInExtruder = tray
                                }
                            }
                        }
                    }
                }
                if (trays.isEmpty()) {
                    canvas.optJSONArray("tray_list")?.let { trayList ->
                        for (j in 0 until trayList.length()) {
                            val obj = trayList.optJSONObject(j) ?: continue
                            trayFrom(obj, j, 0)?.let { tray ->
                                trays.add(tray)
                                if (obj.optInt("status", 0) == 2 && loadedInExtruder == null) {
                                    loadedInExtruder = tray
                                }
                            }
                        }
                    }
                }
                if (trays.isNotEmpty()) {
                    val activeCanvasId = canvas.optInt("active_canvas_id", result.optInt("active_canvas_id", -1))
                    val activeId = canvas.optInt("active_tray_id", result.optInt("active_tray_id", -1))
                    val active =
                        (if (activeCanvasId >= 0 && activeId >= 0) {
                            trays.firstOrNull { it.canvasId == activeCanvasId && it.trayId == activeId }
                        } else {
                            null
                        })
                            ?: (if (activeId >= 0) trays.firstOrNull { it.trayId == activeId } else null)
                            ?: loadedInExtruder
                            ?: trays.first()
                    return FilamentInfo(
                        present = true,
                        name = active.type,
                        colorHex = active.colorHex,
                        trays = trays,
                    )
                }

                val mono = canvas.optJSONObject("mono_filament_info")
                    ?: result.optJSONObject("mono_filament_info")
                    ?: canvas.optJSONArray("mono_filament_info")?.optJSONObject(0)
                    ?: result.optJSONArray("mono_filament_info")?.optJSONObject(0)
                if (mono != null) {
                    trayFrom(mono, 0, 0)?.let { t ->
                        return FilamentInfo(present = true, name = t.type, colorHex = t.colorHex, trays = listOf(t))
                    }
                }

                val fType = result.optString("filament_type", "")
                    .ifBlank { result.optString("filamentType", "") }
                    .ifBlank { result.optString("material", "") }
                val fColor = result.optString("filament_color", "")
                    .ifBlank { result.optString("filamentColor", "") }
                    .ifBlank { result.optString("color", "") }
                if (fType.isNotBlank() || fColor.isNotBlank()) {
                    val colorHex = normalizeColorHex(fColor)
                    val type = fType.ifBlank { "PLA" }
                    return FilamentInfo(present = true, name = type, colorHex = colorHex, trays = listOf(LoadedTray(0, type, type, colorHex)))
                }
            } catch (_: Exception) {}
            return null
        }

        internal fun normalizeColorHex(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            var s = raw.trim()
            if (s.startsWith("#")) s = s.substring(1)
            return when (s.length) {
                6 -> "#$s"
                8 -> "#${s.substring(2)}"
                else -> if (s.matches(Regex("^[0-9a-fA-F]{6}$"))) "#$s" else null
            }
        }

        internal fun friendlyLanError(
            ip: String,
            raw: String,
        ): String {
            val lower = raw.lowercase()
            return when {
                lower.contains("too many clients") ->
                    AppStrings.get(R.string.lan_err_max_connections)
                lower.contains("failed to connect") || lower.contains("timed out") || lower.contains("econnrefused") ->
                    AppStrings.get(R.string.lan_err_unreachable_wifi, ip)
                else -> raw
            }
        }
        const val DEFAULT_MQTT_USER = "elegoo"
        const val CHUNK_SIZE = 1024 * 1024

        /** User-facing (localized) error when the printer rejects the access code (HTTP 401 / MQTT auth). */
        val ACCESS_CODE_REJECTED_MESSAGE: String
            get() = AppStrings.get(R.string.lan_err_access_code_rejected)

        fun isAccessCodeRejection(message: String): Boolean =
            message.startsWith(ACCESS_CODE_REJECTED_MESSAGE)

        /**
         * Build a [DiscoveredPrinter] from Moonraker `/server/info`, `/printer/info`, and
         * `/printer/objects/list` responses. Recognizes OpenCentauri COSMOS (CC1 & CC2)
         * so SlicePilot automatically selects the right Centauri Carbon profile.
         */
        fun buildMoonrakerPrinter(
            host: String,
            port: Int,
            serverInfoResult: JSONObject,
            printerInfoResult: JSONObject? = null,
            objectsListResult: JSONObject? = null,
        ): DiscoveredPrinter {
            val hostname = printerInfoResult?.optString("hostname", "")?.trim().orEmpty()
            val objects = mutableListOf<String>()
            objectsListResult?.optJSONArray("objects")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i, "").takeIf { it.isNotBlank() }?.let { objects.add(it) }
                }
            }
            val components = mutableListOf<String>()
            serverInfoResult.optJSONArray("components")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i, "").takeIf { it.isNotBlank() }?.let { components.add(it) }
                }
            }
            val isCosmos =
                components.any { it.contains("swu", ignoreCase = true) } ||
                    hostname.contains("cosmos", ignoreCase = true) ||
                    hostname.contains("centauri", ignoreCase = true) ||
                    objects.any {
                        it.contains("canvas_filament_sensor", ignoreCase = true) ||
                            it == "servo case_servo" ||
                            it.startsWith("AFC_canvas", ignoreCase = true)
                    }
            val isCc2 =
                hostname.contains("cc2", ignoreCase = true) ||
                    hostname.contains("carbon-2", ignoreCase = true) ||
                    hostname.contains("carbon2", ignoreCase = true) ||
                    objects.any { it == "servo case_servo" || it == "canvas_filament_sensor" }
            val isU1 = LanPrintMonitorMoonraker.isSnapmakerU1Objects(objects)
            val model =
                when {
                    isU1 -> "Snapmaker U1"
                    isCosmos && isCc2 -> "Centauri Carbon 2 (COSMOS)"
                    isCosmos -> "Centauri Carbon (COSMOS)"
                    else -> "Klipper (Moonraker)"
                }
            val displayName = hostname.ifBlank { if (isCosmos || isU1) model else "Klipper ($host)" }
            return DiscoveredPrinter(
                ip = host,
                serial = "moonraker:$host:$port",
                model = model,
                name = displayName,
                lanMode = true,
                needsAccessCode = false,
                protocol = PrinterProtocol.MOONRAKER,
                port = port,
            )
        }

        /**
         * Snapmaker U1 pre-print Moonraker G-code macros:
         * - `SET_PRINT_EXTRUDER_MAP CONFIG_EXTRUDER=t MAP_EXTRUDER=h` for any toolhead remapping
         * - `SET_PRINT_PREFERENCES BED_LEVEL=0|1`
         */
        internal fun buildSnapmakerU1PrePrintGcode(
            slots: List<PrintSlot>,
            bedLeveling: Boolean,
        ): List<String> {
            val cmds = mutableListOf<String>()
            for (slot in slots) {
                if (slot.t in 0..3 && slot.trayId in 0..3 && slot.t != slot.trayId) {
                    cmds.add("SET_PRINT_EXTRUDER_MAP CONFIG_EXTRUDER=${slot.t} MAP_EXTRUDER=${slot.trayId}")
                }
            }
            cmds.add("SET_PRINT_PREFERENCES BED_LEVEL=${if (bedLeveling) 1 else 0}")
            return cmds
        }

        /**
         * CC1 SDCP `CMD_START_PRINT` (128) parameter payload. `Calibration_switch = 1` enables
         * pre-print auto bed leveling; `0` skips it.
         */
        internal fun buildCc1StartPrintParams(
            fileName: String,
            slots: List<PrintSlot>,
            bedLeveling: Boolean,
        ): JSONObject =
            JSONObject()
                .put("Filename", "/local/$fileName")
                .put("StartLayer", 0)
                .put("Calibration_switch", if (bedLeveling) 1 else 0)
                .put("PrintPlatformType", 0)
                .put("Tlp_Switch", 0)
                // Canvas/AMS: map the selected spool; an empty slot_map on a
                // Canvas-equipped CC1 starts the job paused for filament confirm.
                .put("slot_map", CloudPrintManager.buildSlotMapJson(slots))
    }
}