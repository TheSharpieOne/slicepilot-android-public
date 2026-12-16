package world.yemyat.slicepilot.cloud

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.zip.ZipFile
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class MultiPrinterProtocolsTest {

    // ---- Phase A: Camera, Snapmaker U1, CC1 SDCP ----

    @Test
    fun bambu6000AuthPacketMatchesWireFormat() {
        val pkt = CameraStream.buildBambu6000AuthPacket("12345678")
        assertEquals(80, pkt.size)
        val bb = ByteBuffer.wrap(pkt).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x40, bb.getInt(0))
        assertEquals(0x3000, bb.getInt(4))
        assertEquals("bblp", String(pkt, 16, 4, Charsets.US_ASCII))
        assertEquals("12345678", String(pkt, 48, 8, Charsets.UTF_8))
        assertEquals("bambu6000://<host>:6000", CameraStream.sanitizeEndpoint("bambu6000://192.168.1.50:6000"))
    }

    @Test
    fun httpDigestHeaderFormatsQopAuthAndLegacy() {
        val withQop = CameraStream.buildDigestAuthHeader(
            method = "GET",
            uri = "/api/v1/status",
            user = "maker",
            pass = "secret",
            wwwAuth = """Digest realm="PrusaLink", nonce="abc123", qop="auth", opaque="op1"""",
        )
        assertNotNull(withQop)
        assertTrue(withQop!!.contains("""username="maker""""))
        assertTrue(withQop.contains("""realm="PrusaLink""""))
        assertTrue(withQop.contains("""uri="/api/v1/status""""))
        assertTrue(withQop.contains("qop=auth"))
        assertTrue(withQop.contains("""opaque="op1""""))

        val legacy = CameraStream.buildDigestAuthHeader(
            method = "PUT",
            uri = "/api/v1/files/usb/test.gcode",
            user = "maker",
            pass = "secret",
            wwwAuth = """Digest realm="PrusaLink", nonce="xyz789"""",
        )
        assertNotNull(legacy)
        assertFalse(legacy!!.contains("qop="))
    }

    @Test
    fun moonrakerDerivesSiblingStreamMjpgFromSnapshotJpg() {
        val cams = JSONArray().put(
            JSONObject()
                .put("enabled", true)
                .put("service", "webrtc-camerastreamer")
                .put("stream_url", "/webcam/webrtc")
                .put("snapshot_url", "/webcam/snapshot.jpg"),
        )
        val plan = LanPrintMonitorMoonraker.buildCameraPlan("192.168.1.77", 7125, cams, isSnapmakerU1 = true)
        assertTrue(plan.streamUrls.contains("http://192.168.1.77/webcam/stream.mjpg"))
        assertTrue(plan.snapshotUrls.contains("http://192.168.1.77/webcam/snapshot.jpg"))
        assertTrue(plan.needsSnapmakerWake)
    }

    @Test
    fun snapmakerU1FilamentAndPrePrintMacros() {
        val statusObj = JSONObject().put(
            "print_task_config",
            JSONObject()
                .put("filament_exist", JSONArray(listOf(true, true, false, true)))
                .put("filament_type", JSONArray(listOf("PLA", "PETG", "NONE", "ABS")))
                .put("filament_vendor", JSONArray(listOf("Snapmaker", "Generic", "NONE", "Polymaker")))
                .put("filament_color_rgba", JSONArray(listOf("FF0000FF", "#00FF00FF", "", "0000FFFF"))),
        )
        val info = LanPrintMonitorMoonraker.parseSnapmakerU1Filament(statusObj)
        assertNotNull(info)
        assertTrue(info!!.present)
        assertEquals(3, info.trays.size)
        assertEquals("Snapmaker PLA", info.trays[0].name)
        assertEquals("#FF0000", info.trays[0].colorHex)
        assertEquals(1, info.trays[1].trayId)
        assertEquals("PETG", info.trays[1].name)
        assertEquals(3, info.trays[2].trayId)
        assertEquals("#0000FF", info.trays[2].colorHex)

        val cmds = LanPrintManager.buildSnapmakerU1PrePrintGcode(
            slots = listOf(PrintSlot(t = 0, canvasId = 0, trayId = 2), PrintSlot(t = 1, canvasId = 0, trayId = 1)),
            bedLeveling = true,
        )
        assertEquals(
            listOf("SET_PRINT_EXTRUDER_MAP CONFIG_EXTRUDER=0 MAP_EXTRUDER=2", "SET_PRINT_PREFERENCES BED_LEVEL=1"),
            cmds,
        )
    }

    @Test
    fun cc1DynamicVideoUrlNormalization() {
        val abs = JSONObject().put("Data", JSONObject().put("VideoUrl", "http://192.168.1.20:3031/video"))
        assertEquals("http://192.168.1.20:3031/video", LanPrintMonitorCC1.parseVideoUrlResponse(abs, "192.168.1.20"))
        val rel = JSONObject().put("Data", JSONObject().put("VideoUrl", "/stream"))
        assertEquals("http://192.168.1.20:3031/stream", LanPrintMonitorCC1.parseVideoUrlResponse(rel, "192.168.1.20"))
        val bare = JSONObject().put("Data", JSONObject().put("VideoUrl", "192.168.1.20:3032/cam"))
        assertEquals("http://192.168.1.20:3032/cam", LanPrintMonitorCC1.parseVideoUrlResponse(bare, "192.168.1.20"))
    }

    // ---- Phase B: PrinterProtocol enum ----

    @Test
    fun printerProtocolParsesAllNineProtocols() {
        assertEquals(9, PrinterProtocol.entries.size)
        for (p in PrinterProtocol.entries) {
            assertEquals(p, PrinterProtocol.fromString(p.name))
        }
        assertEquals(8898, PrinterProtocol.FLASHFORGE.defaultPort)
        assertEquals(9999, PrinterProtocol.CREALITY_WS.defaultPort)
        assertEquals(8883, PrinterProtocol.BAMBU_LAN.defaultPort)
        assertEquals(18910, PrinterProtocol.ANYCUBIC_LAN.defaultPort)
        assertFalse(PrinterProtocol.BAMBU_LAN.requiresSerial)
        assertTrue(PrinterProtocol.FLASHFORGE.requiresSerial)
    }

    // ---- 1. OctoPrint ----

    @Test
    fun octoPrintProbeStatusAndUploadLoopback() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var effectivePrint = true
        server.createContext("/api/version") { ex ->
            val ok = ex.requestHeaders.getFirst("X-Api-Key") == "octo-key"
            val body = if (ok) """{"api":"0.1","server":"1.10.2","text":"OctoPrint 1.10.2"}""" else "Unauthorized"
            ex.sendResponseHeaders(if (ok) 200 else 401, body.toByteArray().size.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        server.createContext("/api/files/local") { ex ->
            ex.requestBody.readBytes()
            val body = """{"effectivePrint":$effectivePrint,"files":{"local":{"path":"benchy.gcode"}}}"""
            ex.sendResponseHeaders(201, body.toByteArray().size.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        server.start()
        val tmp = File.createTempFile("octo_test", ".gcode").apply { writeText("G28\nM104 S200\n") }
        try {
            val port = server.address.port
            val bad = LanPrintMonitorOctoPrint.probe("127.0.0.1:$port", "wrong")
            assertTrue(bad is CloudResult.Err)

            val ok = LanPrintMonitorOctoPrint.probe("127.0.0.1:$port", "octo-key")
            assertTrue(ok is CloudResult.Ok)
            val printer = (ok as CloudResult.Ok).value
            assertEquals(PrinterProtocol.OCTOPRINT, printer.protocol)

            val upOk = LanPrintMonitorOctoPrint.uploadAndPrint(printer, tmp, "octo-key") {}
            assertTrue(upOk is CloudResult.Ok)

            effectivePrint = false
            val upBlocked = LanPrintMonitorOctoPrint.uploadAndPrint(printer, tmp, "octo-key") {}
            assertTrue(upBlocked is CloudResult.Err)
        } finally {
            server.stop(0)
            tmp.delete()
        }

        val merged = LanPrintMonitorOctoPrint.mergeOctoPrintStatus(
            base = PrintStatus(),
            printerJson = JSONObject()
                .put("temperature", JSONObject()
                    .put("tool0", JSONObject().put("actual", 215.5).put("target", 220.0))
                    .put("bed", JSONObject().put("actual", 60.0).put("target", 60.0)))
                .put("state", JSONObject().put("flags", JSONObject().put("printing", true))),
            jobJson = JSONObject()
                .put("state", "Printing")
                .put("job", JSONObject().put("file", JSONObject().put("display", "benchy.gcode")))
                .put("progress", JSONObject().put("completion", 42.6).put("printTime", 600).put("printTimeLeft", 800)),
        )
        assertEquals(PrintJobState.PRINTING, merged.state)
        assertEquals("benchy.gcode", merged.filename)
        assertEquals(42, merged.progress)
        assertEquals(215.5f, merged.nozzleTemp, 0.1f)
        assertEquals(800, merged.remainingSec)
    }

    // ---- 2. PrusaLink ----

    @Test
    fun prusaLinkDigestProbeStatusAndUploadLoopback() = runBlocking {
        assertEquals("maker" to "mypw", LanPrintMonitorPrusaLink.parseCredential("mypw"))
        assertEquals("admin" to "pw123", LanPrintMonitorPrusaLink.parseCredential("admin:pw123"))

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var putSawPrintAfterUpload = false
        fun requireDigest(ex: com.sun.net.httpserver.HttpExchange): Boolean {
            val auth = ex.requestHeaders.getFirst("Authorization").orEmpty()
            if (auth.startsWith("Digest ") && auth.contains("""username="maker"""")) return true
            ex.responseHeaders.add("WWW-Authenticate", """Digest realm="PrusaLink", nonce="n1", qop="auth"""")
            ex.sendResponseHeaders(401, -1)
            ex.close()
            return false
        }
        server.createContext("/api/v1/info") { ex ->
            if (!requireDigest(ex)) return@createContext
            val body = """{"name":"Prusa MK4S","serial":"SN-MK4S-01","hostname":"mk4s"}"""
            ex.sendResponseHeaders(200, body.toByteArray().size.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        server.createContext("/api/v1/status") { ex ->
            if (!requireDigest(ex)) return@createContext
            val body = """{"printer":{"state":"IDLE","temp_nozzle":24.0,"target_nozzle":0,"temp_bed":23.0,"target_bed":0}}"""
            ex.sendResponseHeaders(200, body.toByteArray().size.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        server.createContext("/api/v1/storage") { ex ->
            if (!requireDigest(ex)) return@createContext
            val body = """{"storage_list":[{"path":"/usb","available":true,"read_only":false}]}"""
            ex.sendResponseHeaders(200, body.toByteArray().size.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        server.createContext("/api/v1/files/") { ex ->
            if (!requireDigest(ex)) return@createContext
            putSawPrintAfterUpload = ex.requestHeaders.getFirst("Print-After-Upload") == "?1"
            ex.requestBody.readBytes()
            ex.sendResponseHeaders(201, -1)
            ex.close()
        }
        server.start()
        val tmp = File.createTempFile("prusa_test", ".bgcode").apply { writeText("G28\n") }
        try {
            val port = server.address.port
            val res = LanPrintMonitorPrusaLink.probe("127.0.0.1:$port", "secretpass")
            assertTrue(res is CloudResult.Ok)
            val printer = (res as CloudResult.Ok).value
            assertEquals("SN-MK4S-01", printer.serial)
            assertEquals(PrinterProtocol.PRUSALINK, printer.protocol)

            val up = LanPrintMonitorPrusaLink.uploadAndPrint(printer, tmp, "secretpass") {}
            assertTrue(up is CloudResult.Ok)
            assertTrue(putSawPrintAfterUpload)
        } finally {
            server.stop(0)
            tmp.delete()
        }

        val st = LanPrintMonitorPrusaLink.mergePrusaLinkStatus(
            base = PrintStatus(),
            statusJson = JSONObject()
                .put("printer", JSONObject().put("state", "PRINTING").put("temp_nozzle", 210.0).put("target_nozzle", 215.0).put("speed", 110))
                .put("job", JSONObject().put("id", 7).put("progress", 65.0).put("time_printing", 900).put("time_remaining", 480)),
            jobJson = JSONObject().put("file", JSONObject().put("display_name", "gear.bgcode")),
        )
        assertEquals(PrintJobState.PRINTING, st.state)
        assertEquals("gear.bgcode", st.filename)
        assertEquals(65, st.progress)
        assertEquals(110, st.reportedSpeedPercent)
    }

    // ---- 3. FlashForge ----

    @Test
    fun flashForgeProbeStatusFilamentAndUploadLoopback() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var sawUpload = false
        server.createContext("/detail") { ex ->
            val req = JSONObject(String(ex.requestBody.readBytes()))
            val ok = req.optString("serialNumber") == "FF-SN1" && req.optString("checkCode") == "12345678"
            val body = if (ok) {
                """{"code":0,"detail":{"name":"Adventurer 5M Pro","status":"ready","rightTemp":25,"rightTargetTemp":0,"platTemp":24,"platTargetTemp":0,"lightStatus":"open"}}"""
            } else {
                """{"code":1,"message":"bad code"}"""
            }
            ex.sendResponseHeaders(200, body.toByteArray().size.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        server.createContext("/control") { ex ->
            ex.requestBody.readBytes()
            val body = """{"code":0}"""
            ex.sendResponseHeaders(200, body.toByteArray().size.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        server.createContext("/uploadGcode") { ex ->
            ex.requestBody.readBytes()
            sawUpload = ex.requestHeaders.getFirst("printNow") == "true"
            val body = """{"code":0}"""
            ex.sendResponseHeaders(200, body.toByteArray().size.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        server.start()
        val tmp = File.createTempFile("ff_test", ".gcode").apply { writeText("G28\n") }
        try {
            val port = server.address.port
            val probed = LanPrintMonitorFlashForge.probe("127.0.0.1:$port", "FF-SN1", "12345678")
            assertTrue(probed is CloudResult.Ok)
            val printer = (probed as CloudResult.Ok).value
            assertEquals(PrinterProtocol.FLASHFORGE, printer.protocol)

            val up = LanPrintMonitorFlashForge.uploadAndPrint(printer, tmp, "12345678", emptyList(), true) {}
            assertTrue(up is CloudResult.Ok)
            assertTrue(sawUpload)
        } finally {
            server.stop(0)
            tmp.delete()
        }

        val detail = JSONObject()
            .put("status", "printing")
            .put("printFileName", "part.gcode")
            .put("printProgress", 0.45)
            .put("rightTemp", 218.0)
            .put("rightTargetTemp", 220.0)
            .put("platTemp", 60.0)
            .put("platTargetTemp", 60.0)
            .put("coolingFanSpeed", 80)
            .put("lightStatus", "open")
            .put("printSpeedAdjust", 125)
            .put("matlStationInfo", JSONObject().put("slotInfos", JSONArray()
                .put(JSONObject().put("slotId", 1).put("hasFilament", true).put("materialName", "PLA").put("materialColor", "#E53935"))
                .put(JSONObject().put("slotId", 2).put("hasFilament", false))))
        val st = LanPrintMonitorFlashForge.mergeFlashForgeStatus(PrintStatus(), detail)
        assertEquals(PrintJobState.PRINTING, st.state)
        assertEquals(45, st.progress)
        assertEquals(true, st.lightOn)
        assertEquals(125, st.reportedSpeedPercent)

        val fil = LanPrintMonitorFlashForge.parseFlashForgeFilament(detail)
        assertNotNull(fil)
        assertEquals(1, fil!!.trays.size)
        assertEquals("#E53935", fil.trays[0].colorHex)
    }

    // ---- 4. Creality OS ----

    @Test
    fun crealityStatusCfsAndDirectorySelection() {
        assertEquals("/usr/data/printer_data/gcodes", LanPrintMonitorCreality.defaultGcodeDir("K1 Max"))
        assertEquals("/mnt/UDISK/printer_data/gcodes", LanPrintMonitorCreality.defaultGcodeDir("K2 Plus"))
        assertEquals("/usr/data/printer_data/gcodes", LanPrintMonitorCreality.defaultGcodeDir("K2 SE"))

        val frame = JSONObject()
            .put("state", 1)
            .put("printFileName", "/usr/data/printer_data/gcodes/dragon.gcode")
            .put("printProgress", 52)
            .put("layer", 104)
            .put("TotalLayer", 200)
            .put("nozzleTemp", "219.8")
            .put("targetNozzleTemp", "220")
            .put("bedTemp0", "59.9")
            .put("targetBedTemp0", "60")
            .put("modelFanPct", 100)
            .put("lightSw", 1)
            .put("curFeedratePct", 120)
            .put("objects", JSONArray().put(JSONObject().put("name", "part_a")).put(JSONObject().put("name", "part_b")))
            .put("excluded_objects", JSONArray().put("part_a"))
            .put("boxsInfo", JSONArray().put(JSONObject().put("boxId", 1).put("materials", JSONArray()
                .put(JSONObject().put("id", 0).put("type", "PLA").put("color", "#1E88E5")))))

        val st = LanPrintMonitorCreality.mergeCrealityStatus(PrintStatus(), frame)
        assertEquals(PrintJobState.PRINTING, st.state)
        assertEquals("dragon.gcode", st.filename)
        assertEquals(52, st.progress)
        assertEquals(120, st.reportedSpeedPercent)
        assertEquals(true, st.lightOn)
        assertEquals(2, st.objects.size)
        assertTrue(st.excludedObjects.contains("part_a"))

        val fil = LanPrintMonitorCreality.parseCfsFilament(frame)
        assertNotNull(fil)
        assertEquals(1, fil!!.trays.size)
        assertEquals("#1E88E5", fil.trays[0].colorHex)
    }

    // ---- 5. Bambu Lab ----

    @Test
    fun bambuStatusAmsAnd3mfPackaging() {
        val pr = JSONObject()
            .put("gcode_state", "RUNNING")
            .put("subtask_name", "gridfinity_bin")
            .put("mc_percent", 74)
            .put("layer_num", 148)
            .put("total_layer_num", 200)
            .put("mc_remaining_time", 15)
            .put("nozzle_temper", 220.0)
            .put("nozzle_target_temper", 220.0)
            .put("bed_temper", 55.0)
            .put("bed_target_temper", 55.0)
            .put("cooling_fan_speed", "15")
            .put("spd_lvl", 3)
            .put("lights_report", JSONArray().put(JSONObject().put("node", "chamber_light").put("mode", "on")))
            .put("ams", JSONObject().put("ams", JSONArray().put(
                JSONObject().put("id", "0").put("tray", JSONArray()
                    .put(JSONObject().put("id", "0").put("tray_type", "PLA").put("tray_sub_brands", "Bambu PLA Basic").put("tray_color", "FF6600FF"))),
            )))

        val st = LanPrintMonitorBambu.mergeBambuStatus(PrintStatus(), pr)
        assertEquals(PrintJobState.PRINTING, st.state)
        assertEquals(74, st.progress)
        assertEquals(900, st.remainingSec)
        assertEquals(255, st.partFanSpeed)
        assertEquals(2, st.speedMode)
        assertEquals(124, st.reportedSpeedPercent)
        assertEquals(true, st.lightOn)

        val ams = LanPrintMonitorBambu.parseBambuAmsFilament(pr)
        assertNotNull(ams)
        assertEquals(1, ams!!.trays.size)
        assertEquals("Bambu PLA Basic", ams.trays[0].name)
        assertEquals("#FF6600", ams.trays[0].colorHex)

        val gcode = File.createTempFile("bambu_pack", ".gcode").apply { writeText("G28\nG1 X10 Y10\n") }
        val (packed, isTemp) = LanPrintMonitorBambu.ensureBambu3mf(gcode)
        try {
            assertTrue(isTemp)
            assertTrue(packed.name.endsWith(".gcode.3mf"))
            ZipFile(packed).use { zip ->
                val entry = zip.getEntry("Metadata/plate_1.gcode")
                assertNotNull(entry)
                val content = zip.getInputStream(entry).bufferedReader().use { it.readText() }
                assertEquals("G28\nG1 X10 Y10\n", content)
            }
        } finally {
            gcode.delete()
            if (isTemp) packed.delete()
        }
    }

    // ---- 6. Anycubic LAN ----

    @Test
    fun anycubicSignAesDecryptAceAndStatus() {
        val token = "0123456789abcdefFEDCBA9876543210"
        val sign = LanPrintMonitorAnycubic.computeSign(token, "1700000000000", "deadbeef")
        assertEquals(32, sign.length)

        // Round-trip AES-128-CBC decrypt
        val plain = """{"mqtt_host":"192.168.1.99","mqtt_port":9883,"username":"u","password":"p"}"""
        val ivStr = "iv1234567890abcd"
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(token.substring(16, 32).toByteArray(Charsets.UTF_8), "AES"),
            IvParameterSpec(ivStr.toByteArray(Charsets.UTF_8)),
        )
        val encB64 = Base64.getEncoder().encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
        assertEquals(plain, LanPrintMonitorAnycubic.decryptCtrlInfo(encB64, token, ivStr))

        val aceData = JSONObject().put(
            "multi_color_box",
            JSONArray().put(
                JSONObject().put("id", 0).put(
                    "slots",
                    JSONArray()
                        .put(JSONObject().put("index", 0).put("slot_status", 5).put("type", "PLA").put("color", JSONArray(listOf(255, 16, 32))))
                        .put(JSONObject().put("index", 1).put("slot_status", 4).put("type", "PLA").put("color", JSONArray(listOf(0, 0, 0)))),
                ),
            ),
        )
        val ace = LanPrintMonitorAnycubic.parseAceFilament(aceData)
        assertNotNull(ace)
        assertEquals(1, ace!!.trays.size)
        assertEquals("#FF1020", ace.trays[0].colorHex)

        val st = LanPrintMonitorAnycubic.mergeAnycubicStatus(
            base = PrintStatus(),
            msgType = "info",
            data = JSONObject()
                .put("state", "printing")
                .put("print_speed_mode", 3)
                .put("fan_speed_pct", 60)
                .put("temp", JSONObject().put("curr_nozzle_temp", 212.0).put("target_nozzle_temp", 215.0).put("curr_hotbed_temp", 60.0).put("target_hotbed_temp", 60.0))
                .put("project", JSONObject().put("filename", "vase.gcode").put("progress", 30).put("curr_layer", 45).put("total_layers", 150).put("remain_time", 25)),
        )
        assertEquals(PrintJobState.PRINTING, st.state)
        assertEquals("vase.gcode", st.filename)
        assertEquals(30, st.progress)
        assertEquals(1500, st.remainingSec)
        assertEquals(2, st.speedMode)
        assertEquals(150, st.reportedSpeedPercent)
    }
}
