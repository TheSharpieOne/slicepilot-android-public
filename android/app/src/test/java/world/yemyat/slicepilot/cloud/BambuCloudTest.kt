package world.yemyat.slicepilot.cloud

import android.content.SharedPreferences
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import world.yemyat.slicepilot.model.PrinterProfileMatcher
import java.io.File
import java.net.InetSocketAddress
import java.util.Base64
import java.util.zip.ZipFile

class BambuCloudTest {
    @Test
    fun parseBoundPrintersMapsModelsNozzleAndOnline() {
        val raw =
            """
            {
              "message": "success",
              "code": null,
              "error": null,
              "devices": [
                {
                  "dev_id": "00M09A123456789",
                  "name": "Studio X1C",
                  "online": true,
                  "print_status": "IDLE",
                  "dev_model_name": "BL-P001",
                  "dev_product_name": "X1 Carbon",
                  "dev_access_code": "12345678\n",
                  "nozzle_diameter": 0.4
                },
                {
                  "dev_id": "01P00A987654321",
                  "name": "Garage P1S",
                  "online": false,
                  "print_status": "FINISH",
                  "dev_model_name": "C12",
                  "dev_product_name": "P1S",
                  "dev_access_code": "87654321",
                  "nozzle_diameter": 0.6
                },
                {
                  "dev_id": "0309AA000000001",
                  "name": "",
                  "online": true,
                  "dev_model_name": "N1",
                  "dev_product_name": "A1 mini",
                  "dev_access_code": "11223344",
                  "nozzle_diameter": 0.4
                }
              ]
            }
            """.trimIndent()

        val printers = BambuCloudClient.parseBoundPrinters(raw)
        assertEquals(3, printers.size)

        assertEquals("00M09A123456789", printers[0].id)
        assertEquals("Studio X1C", printers[0].name)
        assertEquals("Bambu Lab X1 Carbon", printers[0].model)
        assertTrue(printers[0].online)
        assertEquals(CloudProvider.BAMBU, printers[0].provider)
        assertEquals("12345678", printers[0].accessCode)
        assertEquals(0.4f, printers[0].nozzleDiameter!!, 0.001f)
        assertEquals("BL-P001", printers[0].modelCode)

        assertEquals("Bambu Lab P1S", printers[1].model)
        assertFalse(printers[1].online)
        assertEquals(0.6f, printers[1].nozzleDiameter!!, 0.001f)

        assertEquals("Bambu Lab A1 mini", printers[2].name)
        assertEquals("Bambu Lab A1 mini", printers[2].model)
    }

    @Test
    fun normalizedBambuModelsMatchProfileCatalog() {
        val catalog =
            listOf(
                "Bambu Lab X1 Carbon 0.4 nozzle",
                "Bambu Lab P1S 0.4 nozzle",
                "Bambu Lab P1S 0.6 nozzle",
                "Bambu Lab A1 mini 0.4 nozzle",
                "Bambu Lab A1 0.4 nozzle",
                "Elegoo Centauri Carbon 2 0.4 nozzle",
            )
        assertEquals(
            "Bambu Lab X1 Carbon 0.4 nozzle",
            PrinterProfileMatcher.findProfile(BambuCloudClient.normalizeBambuModelName("X1 Carbon", "BL-P001"), "0.4", catalog),
        )
        assertEquals(
            "Bambu Lab P1S 0.6 nozzle",
            PrinterProfileMatcher.findProfile(BambuCloudClient.normalizeBambuModelName("P1S", "C12"), "0.6", catalog),
        )
        assertEquals(
            "Bambu Lab A1 mini 0.4 nozzle",
            PrinterProfileMatcher.findProfile(BambuCloudClient.normalizeBambuModelName("A1 mini", "N1"), "0.4", catalog),
        )
        assertEquals(
            "Bambu Lab A1 0.4 nozzle",
            PrinterProfileMatcher.findProfile(BambuCloudClient.normalizeBambuModelName("A1", "N2S"), "0.4", catalog),
        )
    }

    @Test
    fun extractUidFromJwtParsesPrefixedUsername() {
        val header = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"alg":"HS256"}""".toByteArray())
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"username":"u_3469901296"}""".toByteArray())
        val jwt = "$header.$payload.sig"
        assertEquals("3469901296", BambuCloudClient.extractUidFromJwt(jwt))
        assertNull(BambuCloudClient.extractUidFromJwt("opaque-non-jwt-token"))
    }

    @Test
    fun prepareBambuPackagesCreatesValidConfigAndMain3mf() {
        val tmpDir = File(System.getProperty("java.io.tmpdir"), "bambu_pkg_test_${System.nanoTime()}").apply { mkdirs() }
        val gcode = File(tmpDir, "benchy.gcode").apply { writeText("G28\nG1 X10 Y10 E1.0\nM84\n") }
        try {
            val pkgs =
                BambuCloudPrintManager.prepareBambuPackages(
                    gcode = gcode,
                    baseName = "benchy",
                    modelCode = "C12",
                    nozzleDiameter = 0.4f,
                    estimatedSeconds = 1800,
                    estimatedGrams = 12.5f,
                )
            assertTrue(pkgs.deleteMain)
            assertTrue(pkgs.deleteConfig)
            assertTrue(pkgs.main3mf.exists())
            assertTrue(pkgs.config3mf.exists())

            ZipFile(pkgs.config3mf).use { z ->
                assertNotNull(z.getEntry("[Content_Types].xml"))
                assertNotNull(z.getEntry("_rels/.rels"))
                assertNotNull(z.getEntry("Metadata/slice_info.config"))
                assertNull(z.getEntry("Metadata/plate_1.gcode"))
            }
            ZipFile(pkgs.main3mf).use { z ->
                assertNotNull(z.getEntry("[Content_Types].xml"))
                assertNotNull(z.getEntry("Metadata/plate_1.gcode"))
                assertNotNull(z.getEntry("Metadata/plate_1.gcode.md5"))
                val sliceXml = z.getInputStream(z.getEntry("Metadata/slice_info.config")).bufferedReader().readText()
                assertTrue(sliceXml.contains("printer_model_id\" value=\"C12\""))
                assertTrue(sliceXml.contains("prediction\" value=\"1800\""))
            }
            pkgs.main3mf.delete()
            pkgs.config3mf.delete()
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun bblHeadersIncludeClientVersionMatchingUserAgent() {
        val client = BambuCloudClient(InMemoryPrefs())
        val headers = client.bblHeaders(token = "tok123", userId = "42")
        assertEquals("02.08.01.55", headers["X-BBL-Client-Version"])
        assertEquals("bambu_network_agent/02.08.01.55", headers["User-Agent"])
        assertEquals("BambuStudio", headers["X-BBL-Client-Name"])
    }

    @Test
    fun buildSliceInfoXmlEmitsRealSlotsAndEscapesXml() {
        val filaments =
            FilamentInfo(
                present = true,
                name = "PLA Basic",
                colorHex = "#112233",
                trays =
                    listOf(
                        LoadedTray(trayId = 0, name = "PLA Matte", type = "PLA & CF", colorHex = "#aa00ff", canvasId = 0),
                        LoadedTray(trayId = 2, name = "PETG", type = "PETG", colorHex = "00cc88ff", canvasId = 1),
                    ),
            )
        val xml =
            BambuCloudPrintManager.buildSliceInfoXml(
                modelCode = "C12",
                nozzleDiameter = 0.4f,
                estimatedSeconds = 900,
                estimatedGrams = 20f,
                slots =
                    listOf(
                        PrintSlot(t = 1, canvasId = 1, trayId = 2),
                        PrintSlot(t = 0, canvasId = 0, trayId = 0),
                    ),
                filamentInfo = filaments,
            )
        assertTrue(xml.contains("""<filament id="1" type="PLA" color="#AA00FF" used_m="0.00" used_g="10.00"/>"""))
        assertTrue(xml.contains("""<filament id="2" type="PETG" color="#00CC88" used_m="0.00" used_g="10.00"/>"""))

        val fallbackXml =
            BambuCloudPrintManager.buildSliceInfoXml(
                modelCode = "A<1>",
                nozzleDiameter = 0.4f,
                estimatedSeconds = 300,
                estimatedGrams = 5f,
                slots = emptyList(),
                filamentInfo = FilamentInfo(present = true, name = "ABS", colorHex = "#ff4400"),
            )
        assertTrue(fallbackXml.contains("""value="A&lt;1&gt;""""))
        assertTrue(fallbackXml.contains("""<filament id="1" type="ABS" color="#FF4400" used_m="0.00" used_g="5.00"/>"""))
    }

    @Test
    fun exportGcode3mfCreatesValidPackageAndDetectsAuthControlErrors() {
        val tmpDir = File(System.getProperty("java.io.tmpdir"), "bambu_export_test_${System.nanoTime()}").apply { mkdirs() }
        val gcode = File(tmpDir, "cube.gcode").apply { writeText("G28\nG1 X1 Y1 E0.1\n") }
        try {
            val exported =
                BambuCloudPrintManager.exportGcode3mf(
                    outDir = File(tmpDir, "exports"),
                    gcode = gcode,
                    baseName = "cube.gcode",
                    modelCode = "C12",
                    nozzleDiameter = 0.4f,
                    estimatedSeconds = 600,
                    estimatedGrams = 4.2f,
                    slots = listOf(PrintSlot(t = 0, canvasId = 0, trayId = 1)),
                    filamentInfo =
                        FilamentInfo(
                            present = true,
                            trays = listOf(LoadedTray(trayId = 1, name = "PETG", type = "PETG", colorHex = "#123456", canvasId = 0)),
                        ),
                )
            assertEquals("cube.gcode.3mf", exported.name)
            assertTrue(exported.exists())
            ZipFile(exported).use { z ->
                assertNotNull(z.getEntry("Metadata/plate_1.gcode"))
                assertNotNull(z.getEntry("Metadata/plate_1.gcode.md5"))
                val xml = z.getInputStream(z.getEntry("Metadata/slice_info.config")).bufferedReader().readText()
                assertTrue(xml.contains("""type="PETG" color="#123456""""))
            }
        } finally {
            tmpDir.deleteRecursively()
        }

        assertTrue(BambuCloudPrintManager.isAuthorizationControlError("Bambu Cloud rejected the remote print start (HTTP 403)."))
        assertTrue(BambuCloudPrintManager.isAuthorizationControlError("Requires Bambu Connect or LAN-Only Developer Mode."))
        assertFalse(BambuCloudPrintManager.isAuthorizationControlError("Network timeout while uploading"))
    }

    @Test
    fun buildTaskBodyFormatsAmsMapping2InCamelCase() {
        val singleJson =
            JSONObject(
                BambuCloudPrintManager.buildTaskBody(
                    deviceId = "01P00A123",
                    modelId = "USabc",
                    profileId = "987654",
                    title = "Bench",
                    slots = emptyList(),
                    bedLeveling = true,
                ),
            )
        assertEquals("cloud_file", singleJson.getString("mode"))
        assertEquals(987654L, singleJson.getLong("profileId"))
        assertTrue(singleJson.getBoolean("bedLeveling"))
        assertEquals(1, singleJson.getInt("autoBedLeveling"))
        assertFalse(singleJson.getBoolean("useAms"))
        assertFalse(singleJson.has("amsMapping"))
        assertFalse(singleJson.has("amsMapping2"))

        val multiJson =
            JSONObject(
                BambuCloudPrintManager.buildTaskBody(
                    deviceId = "01P00A123",
                    modelId = "USabc",
                    profileId = "987654",
                    title = "MultiColor",
                    slots = listOf(PrintSlot(t = 0, canvasId = 0, trayId = 1), PrintSlot(t = 2, canvasId = 1, trayId = 3)),
                    bedLeveling = false,
                ),
            )
        assertTrue(multiJson.getBoolean("useAms"))
        val amsMap = multiJson.getJSONArray("amsMapping")
        assertEquals(1, amsMap.getInt(0))
        assertEquals(-1, amsMap.getInt(1))
        assertEquals(7, amsMap.getInt(2))
        val amsMap2 = multiJson.getJSONArray("amsMapping2")
        assertEquals(0, amsMap2.getJSONObject(0).getInt("amsId"))
        assertEquals(1, amsMap2.getJSONObject(0).getInt("slotId"))
        assertEquals(255, amsMap2.getJSONObject(1).getInt("amsId"))
        assertEquals(0, amsMap2.getJSONObject(1).getInt("slotId"))
        assertEquals(1, amsMap2.getJSONObject(2).getInt("amsId"))
        assertEquals(3, amsMap2.getJSONObject(2).getInt("slotId"))
    }

    @Test
    fun cloudPrintPipelineExecutesAllStepsAgainstMockServer() =
        runBlocking {
            val calls = mutableListOf<String>()
            var s3PutContentTypes = mutableListOf<String?>()
            var taskClientName: String? = null
            var taskOsType: String? = null
            var pollCount = 0

            val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            val port = server.address.port
            val baseUrl = "http://127.0.0.1:$port"

            server.createContext("/v1/iot-service/api/user/project") { ex ->
                calls.add("${ex.requestMethod} ${ex.requestURI.path}")
                val resp =
                    if (ex.requestMethod == "POST") {
                        """{"project_id":"proj_1","model_id":"US_m1","profile_id":"424242","upload_url":"$baseUrl/s3/config","upload_ticket":"tkt_1"}"""
                    } else {
                        """{"message":"success"}"""
                    }
                val bytes = resp.toByteArray()
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            server.createContext("/s3/config") { ex ->
                calls.add("${ex.requestMethod} /s3/config")
                s3PutContentTypes.add(ex.requestHeaders.getFirst("Content-Type"))
                ex.requestBody.readBytes()
                ex.sendResponseHeaders(200, -1)
                ex.close()
            }
            server.createContext("/s3/main") { ex ->
                calls.add("${ex.requestMethod} /s3/main")
                s3PutContentTypes.add(ex.requestHeaders.getFirst("Content-Type"))
                ex.requestBody.readBytes()
                ex.sendResponseHeaders(200, -1)
                ex.close()
            }
            server.createContext("/v1/iot-service/api/user/notification") { ex ->
                calls.add("${ex.requestMethod} /notification")
                val resp =
                    if (ex.requestMethod == "PUT") {
                        """{"message":"success"}"""
                    } else {
                        pollCount++
                        if (pollCount == 1) """{"message":"running"}""" else """{"message":"success"}"""
                    }
                val bytes = resp.toByteArray()
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            server.createContext("/v1/iot-service/api/user/upload") { ex ->
                calls.add("${ex.requestMethod} /upload")
                val resp = """{"urls":[{"type":"models","url":"$baseUrl/s3/main"}]}"""
                val bytes = resp.toByteArray()
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            server.createContext("/v1/user-service/my/task") { ex ->
                calls.add("${ex.requestMethod} /my/task")
                taskClientName = ex.requestHeaders.getFirst("X-BBL-Client-Name")
                taskOsType = ex.requestHeaders.getFirst("X-BBL-OS-Type")
                val resp = """{"id":999111}"""
                val bytes = resp.toByteArray()
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            server.start()

            val tmpFile = File.createTempFile("bambu_cloud_test_", ".gcode").apply { writeText("G28\nM84\n") }
            try {
                val prefs = InMemoryPrefs()
                val client = BambuCloudClient(prefs, apiHostOverride = baseUrl)
                client.adoptSession(accessToken = "tok_test", uid = "1234567", name = "Tester")
                val printer =
                    CloudPrinter(
                        id = "01P00A123456789",
                        name = "My P1S",
                        model = "Bambu Lab P1S",
                        online = true,
                        provider = CloudProvider.BAMBU,
                        nozzleDiameter = 0.4f,
                        modelCode = "C12",
                    )
                val mgr = BambuCloudPrintManager(client)
                val res = mgr.print(printer, tmpFile, bedLeveling = true) {}
                assertTrue("Expected Ok, got $res", res is CloudResult.Ok)
                assertEquals("999111", (res as CloudResult.Ok).value)
                assertEquals("BambuStudio", taskClientName)
                assertEquals("linux", taskOsType)
                assertEquals(2, s3PutContentTypes.size)
                assertTrue("S3 PUT must not send Content-Type", s3PutContentTypes.all { it == null })
                assertEquals(
                    listOf(
                        "POST /v1/iot-service/api/user/project",
                        "PUT /s3/config",
                        "PUT /notification",
                        "GET /notification",
                        "GET /notification",
                        "GET /upload",
                        "PATCH /v1/iot-service/api/user/project/proj_1",
                        "POST /my/task",
                    ).filter { !it.contains("/s3/main") },
                    calls.filter { !it.contains("/s3/main") },
                )
                assertTrue(calls.contains("PUT /s3/main"))
            } finally {
                server.stop(0)
                tmpFile.delete()
            }
        }

    @Test
    fun mqttReportUpdatesStatusFilamentsAndAuthRejection() {
        val mgr = BambuCloudMqttManager()
        val report =
            """
            {
              "print": {
                "gcode_state": "RUNNING",
                "mc_percent": 42,
                "layer_num": 50,
                "total_layer_num": 120,
                "nozzle_temper": 220.5,
                "nozzle_target_temper": 220.0,
                "bed_temper": 60.0,
                "bed_target_temper": 60.0,
                "spd_lvl": 3,
                "ams": {
                  "ams": [
                    {
                      "id": "0",
                      "tray": [
                        {"id": "0", "tray_type": "PLA", "tray_sub_brands": "Bambu PLA Basic", "tray_color": "FF0000FF"}
                      ]
                    }
                  ]
                }
              }
            }
            """.trimIndent()
        mgr.handleReport("01P00A001", report)

        val st = mgr.printStatuses.value["01P00A001"]
        assertNotNull(st)
        assertEquals(PrintJobState.PRINTING, st!!.state)
        assertEquals(42, st.progress)
        assertEquals(50, st.currentLayer)
        assertEquals(120, st.totalLayer)
        assertEquals(124, st.reportedSpeedPercent)

        val fil = mgr.filaments.value["01P00A001"]
        assertNotNull(fil)
        assertEquals(1, fil!!.trays.size)
        assertEquals("#FF0000", fil.trays[0].colorHex)
        assertEquals("PLA", fil.trays[0].type)

        val rejected = """{"print":{"command":"pause","result":"failed","reason":"mqtt message verify failed","err_code":84033543}}"""
        mgr.handleReport("01P00A001", rejected)
        assertTrue(mgr.commandError.value.orEmpty().contains("Authorization Control"))
    }

    @Test
    fun parseAuthorizationControlDecodesFunBit29AndHandlesEdgeCases() {
        // Real P2S / H2C firmware bitmasks: XOR is 0x0000000020000000 (bit 29).
        assertEquals(false, LanPrintMonitorBambu.parseAuthorizationControl("14027FF18FFF9CB7"))
        assertEquals(true, LanPrintMonitorBambu.parseAuthorizationControl("14027FF1AFFF9CB7"))

        // 0x-prefixed, lowercase, short 32-bit, and >64-bit masks.
        assertEquals(true, LanPrintMonitorBambu.parseAuthorizationControl("0x20000000"))
        assertEquals(false, LanPrintMonitorBambu.parseAuthorizationControl("0x00000000"))
        assertEquals(true, LanPrintMonitorBambu.parseAuthorizationControl("  0Xffff20000000  "))
        assertEquals(true, LanPrintMonitorBambu.parseAuthorizationControl("deadbeefcafebabe14027ff1afff9cb7"))
        assertEquals(false, LanPrintMonitorBambu.parseAuthorizationControl("deadbeefcafebabe14027ff18fff9cb7"))

        // Numeric JSON values.
        assertEquals(true, LanPrintMonitorBambu.parseAuthorizationControl(0x2000_0000L))
        assertEquals(false, LanPrintMonitorBambu.parseAuthorizationControl(0x1FFF_FFFFL))

        // Absent / blank / malformed returns null so partial MQTT deltas preserve last known state.
        assertNull(LanPrintMonitorBambu.parseAuthorizationControl(null))
        assertNull(LanPrintMonitorBambu.parseAuthorizationControl(""))
        assertNull(LanPrintMonitorBambu.parseAuthorizationControl("   "))
        assertNull(LanPrintMonitorBambu.parseAuthorizationControl("not-hex"))
        assertNull(LanPrintMonitorBambu.parseAuthorizationControl(true))
    }

    @Test
    fun cloudMqttManagerTracksAuthorizationControlAndPreservesAcrossDeltas() {
        val mgr = BambuCloudMqttManager()
        mgr.handleReport("01P00A002", """{"print":{"gcode_state":"IDLE","fun":"14027FF1AFFF9CB7"}}""")
        assertEquals(true, mgr.printStatuses.value["01P00A002"]?.authorizationControl)

        // Partial delta push without `fun` must keep the latched Authorization Control flag.
        mgr.handleReport("01P00A002", """{"print":{"nozzle_temper":215.0}}""")
        assertEquals(true, mgr.printStatuses.value["01P00A002"]?.authorizationControl)

        // Switching printer into LAN Developer Mode clears bit 29.
        mgr.handleReport("01P00A002", """{"print":{"fun":"14027FF18FFF9CB7"}}""")
        assertEquals(false, mgr.printStatuses.value["01P00A002"]?.authorizationControl)
    }

    private class InMemoryPrefs : SharedPreferences {
        private val map = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)

        override fun getString(key: String?, defValue: String?): String? = (map[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? MutableSet<String>) ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = map.containsKey(key)

        override fun edit(): SharedPreferences.Editor =
            object : SharedPreferences.Editor {
                private val pending = LinkedHashMap<String, Any?>()
                private val removals = LinkedHashSet<String>()
                private var clearAll = false

                override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }

                override fun putStringSet(key: String?, values: MutableSet<String>?) =
                    apply { if (key != null) pending[key] = values }

                override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }

                override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }

                override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }

                override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }

                override fun remove(key: String?) = apply { if (key != null) removals.add(key) }

                override fun clear() = apply { clearAll = true }

                override fun commit(): Boolean {
                    apply()
                    return true
                }

                override fun apply() {
                    if (clearAll) map.clear()
                    removals.forEach { map.remove(it) }
                    map.putAll(pending)
                }
            }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }
}
