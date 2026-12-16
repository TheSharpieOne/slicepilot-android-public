package world.yemyat.slicepilot.cloud

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import world.yemyat.slicepilot.model.GcodePreviewParser
import world.yemyat.slicepilot.model.GcodeSafetyValidator
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * End-to-end printer simulation tests over real loopback TCP WebSocket (RFC 6455) and HTTP/1.1
 * servers, verifying live protocol behavior against simulated:
 *  - OpenCentauri patched CC1 firmware (v0.3.0 / 1.1.40 non-Canvas and v0.5.0 / 1.4.49 Canvas)
 *  - OpenCentauri COSMOS + CANVAS (Moonraker JSON-RPC WebSocket + HTTP + Klipper macro validator)
 */
class OpenCentauriPrinterSimulationTest {

    // =========================================================================
    // 1. OpenCentauri Patched CC1 (SDCP v3 WebSocket) End-to-End Simulations
    // =========================================================================

    @Test
    fun openCentauriPatchedV030FullLifecycleOverRealWebSocket() = runBlocking {
        val mainboard = "045c14910147017000002c0000000000"
        val receivedCmds = CopyOnWriteArrayList<Pair<Int, JSONObject>>()

        SimulatedHttpWsServer(
            onWsText = { conn, text ->
                val req = JSONObject(text)
                val data = req.optJSONObject("Data") ?: return@SimulatedHttpWsServer
                val cmd = data.optInt("Cmd", -1)
                val inner = data.optJSONObject("Data") ?: JSONObject()
                val reqId = data.optString("RequestID", "")
                receivedCmds.add(cmd to inner)

                // Acknowledge every valid command on sdcp/response/<mainboard>
                conn.sendText(
                    """{"Topic":"sdcp/response/$mainboard","Data":{"Cmd":$cmd,"Data":{"Ack":0},"RequestID":"$reqId","MainboardID":"$mainboard"}}""",
                )

                when (cmd) {
                    LanPrintMonitorCC1.CMD_GET_ATTRIBUTES -> {
                        // Real CC1 / OpenCentauri wire shape: top-level "Attributes" (no "Data" wrapper)
                        conn.sendText(
                            """{"Attributes":{"Name":"Centauri Carbon","MachineName":"Centauri Carbon","FirmwareVersion":"V0.3.0-o","MainboardID":"$mainboard"},"MainboardID":"$mainboard","TimeStamp":1745315900,"Topic":"sdcp/attributes/$mainboard"}""",
                        )
                    }

                    LanPrintMonitorCC1.CMD_GET_STATUS, LanPrintMonitorCC1.CMD_SUBSCRIBE -> {
                        // Real CC1 / OpenCentauri wire shape: top-level "Status" + ModeFan + CurrenStatus typos
                        conn.sendText(
                            """
                            {
                              "Status": {
                                "CurrenStatus": [1],
                                "TempOfNozzle": 214.5,
                                "TempTargetNozzle": 215,
                                "TempOfHotbed": 59.7,
                                "TempTargetHotbed": 60,
                                "TempOfBox": 33.4,
                                "CurrentFanSpeed": { "ModeFan": 75, "AuxiliaryFan": 40, "BoxFan": 100 },
                                "LightStatus": { "SecondLight": 1 },
                                "PrintInfo": {
                                  "Status": 13,
                                  "Filename": "oc_test.gcode",
                                  "CurrentLayer": 18,
                                  "TotalLayer": 120,
                                  "CurrentTicks": 300,
                                  "TotalTicks": 2000,
                                  "PrintSpeedPct": 100,
                                  "Progress": 15
                                }
                              },
                              "MainboardID": "$mainboard",
                              "TimeStamp": 1745315902,
                              "Topic": "sdcp/status/$mainboard"
                            }
                            """.trimIndent(),
                        )
                    }
                }
            },
        ).use { server ->
            val monitor = LanPrintMonitorCC1().apply { wsPort = server.port }
            try {
                assertTrue("CC1 monitor should connect to simulated printer", monitor.start("127.0.0.1", mainboard, ""))
                val liveStatus = awaitUntil(3000) { monitor.status.value?.takeIf { it.live } }
                assertNotNull("Expected live CC1 status from top-level Status frame", liveStatus)
                assertEquals(PrintJobState.PRINTING, liveStatus!!.state)
                assertEquals(214.5f, liveStatus.nozzleTemp, 0.1f)
                assertEquals(215f, liveStatus.nozzleTarget, 0.1f)
                assertEquals(59.7f, liveStatus.bedTemp, 0.1f)
                assertEquals(60f, liveStatus.bedTarget, 0.1f)
                assertEquals(33.4f, liveStatus.chamberTemp, 0.1f)
                assertEquals(75 * 255 / 100, liveStatus.partFanSpeed)
                assertEquals(40 * 255 / 100, liveStatus.auxFanSpeed)
                assertEquals(255, liveStatus.boxFanSpeed)
                assertEquals(true, liveStatus.lightOn)
                assertEquals("oc_test.gcode", liveStatus.filename)
                assertEquals(18, liveStatus.currentLayer)
                assertEquals(120, liveStatus.totalLayer)
                assertEquals(15, liveStatus.progress)

                // Exercise every control path
                monitor.setTemperature(extruder = 225, bed = 65)
                monitor.setFanSpeed("fan", 255)
                monitor.setFanSpeed("aux_fan", 128)
                monitor.setFanSpeed("box_fan", 0)
                monitor.setLight(false)
                monitor.pausePrint()
                monitor.resumePrint()
                monitor.stopPrint()

                val allArrived =
                    awaitUntil(3000) {
                        val cmds = receivedCmds.map { it.first }
                        if (cmds.containsAll(listOf(403, 129, 131, 130)) && receivedCmds.count { it.first == 403 } >= 5) {
                            true
                        } else {
                            null
                        }
                    }
                assertEquals(true, allArrived)

                // Critical safety check: V0.3.0-o (non-Canvas 1.1.40 base) must NEVER be probed with Cmd 324!
                assertFalse(
                    "Cmd 324 must never be sent to V0.3.0-o firmware (unknown Cmds crash CC1 app daemon)",
                    receivedCmds.any { it.first == LanPrintMonitorCC1.CMD_GET_CANVAS },
                )

                val tempCmd = receivedCmds.first { it.first == 403 && it.second.has("TempTargetNozzle") }.second
                assertEquals(225, tempCmd.getInt("TempTargetNozzle"))
                assertEquals(65, tempCmd.getInt("TempTargetHotbed"))

                val lightCmd = receivedCmds.first { it.first == 403 && it.second.has("LightStatus") }.second
                assertEquals(0, lightCmd.getJSONObject("LightStatus").getInt("SecondLight"))
            } finally {
                monitor.shutdown()
            }
        }
    }

    @Test
    fun openCentauriPatchedV1449WithCanvasSyncsAllFourTraysOverRealWebSocket() = runBlocking {
        val mainboard = "48551d180103147000001c0000000000"
        val canvasPayload =
            """
            {
              "Topic": "sdcp/response/$mainboard",
              "Data": {
                "Cmd": 324,
                "Data": {
                  "Ack": 0,
                  "active_tray_id": 1,
                  "canvas_list": [{
                    "canvas_id": 0,
                    "tray_list": [
                      {"tray_id": 0, "filament_type": "PLA", "filament_name": "Elegoo PLA", "filament_color": "#FFFFFF", "status": 0},
                      {"tray_id": 1, "filament_type": "PETG", "filament_name": "Elegoo PETG", "filament_color": "#E53935", "status": 1},
                      {"tray_id": 2, "filament_type": "PLA", "filament_name": "Matte Black", "filament_color": "#212121", "status": 0},
                      {"tray_id": 3, "filament_type": "ABS", "filament_name": "Elegoo ABS", "filament_color": "#1E88E5", "status": 0}
                    ]
                  }]
                }
              }
            }
            """.trimIndent()

        SimulatedHttpWsServer(
            onWsText = { conn, text ->
                val cmd = JSONObject(text).optJSONObject("Data")?.optInt("Cmd", -1) ?: -1
                when (cmd) {
                    LanPrintMonitorCC1.CMD_GET_ATTRIBUTES -> {
                        // OpenCentauri 1.4.49 spoof-slicer-firmware-version reports "V1.4.49" at top level
                        conn.sendText(
                            """{"Attributes":{"Name":"Centauri Carbon","FirmwareVersion":"V1.4.49","MainboardID":"$mainboard"},"Topic":"sdcp/attributes/$mainboard"}""",
                        )
                    }

                    LanPrintMonitorCC1.CMD_GET_CANVAS -> conn.sendText(canvasPayload)

                    LanPrintMonitorCC1.CMD_GET_STATUS -> {
                        conn.sendText(
                            """{"Status":{"TempOfNozzle":25.0,"TempTargetNozzle":0,"PrintInfo":{"Status":0}},"Topic":"sdcp/status/$mainboard"}""",
                        )
                    }
                }
            },
        ).use { server ->
            val monitor = LanPrintMonitorCC1().apply { wsPort = server.port }
            try {
                assertTrue(monitor.start("127.0.0.1", mainboard, ""))
                val filament = awaitUntil(3000) { monitor.filament.value?.takeIf { it.trays.size == 4 } }
                assertNotNull("Expected 4 Canvas trays via Cmd 324 after top-level Attributes V1.4.49", filament)
                assertTrue(filament!!.present)
                assertEquals("Elegoo PETG", filament.name)
                assertEquals("#E53935", filament.colorHex)
                assertEquals(listOf(0, 1, 2, 3), filament.trays.map { it.trayId })
            } finally {
                monitor.shutdown()
            }

            // Also verify oneShotCanvas works end-to-end with top-level Attributes
            val oneShot = LanPrintMonitorCC1.oneShotCanvas("127.0.0.1", mainboard, timeoutMs = 4000, wsPort = server.port)
            assertNotNull("oneShotCanvas should resolve 4 trays from top-level Attributes", oneShot)
            assertEquals(4, oneShot!!.trays.size)
            assertEquals("Elegoo PETG", oneShot.name)
        }
    }

    @Test
    fun cc1ManualIpEmptySerialSelfHealsMainboardIdAndRespectsAutoResumeBounds() = runBlocking {
        val realMainboard = "deadbeef00011223344556677889900a"
        val received = CopyOnWriteArrayList<JSONObject>()
        var activeConn: SimulatedHttpWsServer.WsConn? = null

        SimulatedHttpWsServer(
            onWsText = { conn, text ->
                activeConn = conn
                val req = JSONObject(text)
                received.add(req)
                val cmd = req.optJSONObject("Data")?.optInt("Cmd", -1) ?: -1
                if (cmd == LanPrintMonitorCC1.CMD_GET_ATTRIBUTES) {
                    conn.sendText(
                        """{"Attributes":{"FirmwareVersion":"V1.1.46","MainboardID":"$realMainboard"},"MainboardID":"$realMainboard","Topic":"sdcp/attributes/$realMainboard"}""",
                    )
                }
            },
        ).use { server ->
            val monitor = LanPrintMonitorCC1().apply { wsPort = server.port }
            try {
                monitor.armAutoResume()
                assertTrue(monitor.start("127.0.0.1", "", ""))
                // Wait for Attributes exchange to self-heal mainboardId
                awaitUntil(2000) { if (received.isNotEmpty() && activeConn != null) true else null }
                delay(150)

                // Control command after Attributes must now carry the discovered MainboardID
                monitor.setLight(true)
                val lightReq =
                    awaitUntil(2000) {
                        received.firstOrNull { it.optJSONObject("Data")?.optInt("Cmd") == 403 }
                    }
                assertNotNull(lightReq)
                assertEquals("sdcp/request/$realMainboard", lightReq!!.getString("Topic"))
                assertEquals(realMainboard, lightReq.getJSONObject("Data").getString("MainboardID"))

                // Start-confirm pause (progress = 0) triggers one-shot auto-resume Cmd 131
                activeConn!!.sendText(
                    """{"Status":{"PrintInfo":{"Status":6,"Progress":0}},"Topic":"sdcp/status/$realMainboard"}""",
                )
                val resumeReq =
                    awaitUntil(2000) {
                        received.firstOrNull { it.optJSONObject("Data")?.optInt("Cmd") == LanPrintMonitorCC1.CMD_RESUME }
                    }
                assertNotNull("Start-confirm pause at progress 0 should trigger Cmd 131", resumeReq)

                // Mid-print user pause (progress = 50) must NOT auto-resume
                val resumeCountBefore = received.count { it.optJSONObject("Data")?.optInt("Cmd") == LanPrintMonitorCC1.CMD_RESUME }
                activeConn!!.sendText(
                    """{"Status":{"PrintInfo":{"Status":6,"Progress":50}},"Topic":"sdcp/status/$realMainboard"}""",
                )
                delay(250)
                val resumeCountAfter = received.count { it.optJSONObject("Data")?.optInt("Cmd") == LanPrintMonitorCC1.CMD_RESUME }
                assertEquals("Mid-print pause must not auto-resume", resumeCountBefore, resumeCountAfter)
            } finally {
                monitor.shutdown()
            }
        }
    }

    // =========================================================================
    // 2. OpenCentauri COSMOS + CANVAS (Moonraker + Klipper Macros) Simulation
    // =========================================================================

    @Test
    fun cosmosWithCanvasFullMoonrakerWebSocketAndHttpSimulation() = runBlocking {
        val rpcMethods = CopyOnWriteArrayList<Pair<String, JSONObject>>()
        val subscribedKeys = CopyOnWriteArrayList<String>()
        var wsConn: SimulatedHttpWsServer.WsConn? = null

        val cosmosObjectsJson =
            """["print_stats","virtual_sdcard","display_status","extruder","heater_bed","fan","fan_generic aux_fan","fan_generic case_fan","led case","temperature_sensor chamber","gcode_move","exclude_object","bed_mesh","AFC","AFC_canvas CANVAS_1","AFC_canvas_lane CANVAS_1","AFC_canvas_lane CANVAS_2","AFC_canvas_lane CANVAS_3","AFC_canvas_lane CANVAS_4"]"""

        val initialSubscribeStatus =
            """
            {
              "print_stats": {"state": "printing", "filename": "multicolour_box.gcode", "print_duration": 420.0, "info": {"current_layer": 14, "total_layer": 80}},
              "virtual_sdcard": {"progress": 0.25},
              "display_status": {"progress": 0.25},
              "extruder": {"temperature": 210.2, "target": 210.0},
              "heater_bed": {"temperature": 60.1, "target": 60.0},
              "fan": {"speed": 0.5},
              "fan_generic aux_fan": {"speed": 0.25},
              "fan_generic case_fan": {"speed": 0.8},
              "led case": {"color_data": [[0.0, 0.0, 0.0, 1.0]]},
              "temperature_sensor chamber": {"temperature": 36.5},
              "gcode_move": {"speed_factor": 1.0},
              "exclude_object": {"objects": [{"name": "PART_A", "center": [80.0, 80.0]}, {"name": "PART_B", "center": [160.0, 80.0]}], "excluded_objects": [], "current_object": "PART_A"},
              "AFC": {"current_load": "CANVAS_1"},
              "AFC_canvas_lane CANVAS_1": {"name": "CANVAS_1", "lane": 1, "map": "T0", "prep": true, "load": true, "tool_loaded": true, "material": "PLA", "color": "#FFFFFF", "filament_name": "White PLA"},
              "AFC_canvas_lane CANVAS_2": {"name": "CANVAS_2", "lane": 2, "map": "T1", "prep": true, "load": true, "tool_loaded": false, "material": "PLA", "color": "#111111", "filament_name": "Black PLA"},
              "AFC_canvas_lane CANVAS_3": {"name": "CANVAS_3", "lane": 3, "map": "T2", "prep": true, "load": true, "tool_loaded": false, "material": "PETG", "color": "#E53935", "filament_name": "Red PETG"},
              "AFC_canvas_lane CANVAS_4": {"name": "CANVAS_4", "lane": 4, "map": "T3", "prep": false, "load": false, "tool_loaded": false, "material": "", "color": ""}
            }
            """.trimIndent()

        SimulatedHttpWsServer(
            onHttp = { _, path, _, _ ->
                when (path) {
                    "/server/info" -> 200 to """{"result":{"klippy_state":"ready","moonraker_version":"v0.11.0","components":["swu_deploy","history","webcams"]}}"""
                    "/printer/info" -> 200 to """{"result":{"hostname":"cosmos-cc1"}}"""
                    "/printer/objects/list" -> 200 to """{"result":{"objects":$cosmosObjectsJson}}"""
                    "/printer/objects/query" -> 200 to """{"result":{"status":$initialSubscribeStatus}}"""
                    else -> 404 to "{}"
                }
            },
            onWsText = { conn, text ->
                wsConn = conn
                val req = JSONObject(text)
                val id = req.optInt("id", -1)
                val method = req.optString("method", "")
                val params = req.optJSONObject("params") ?: JSONObject()
                rpcMethods.add(method to params)

                when (method) {
                    "printer.objects.list" -> {
                        conn.sendText("""{"jsonrpc":"2.0","id":$id,"result":{"objects":$cosmosObjectsJson}}""")
                    }

                    "server.webcams.list" -> {
                        conn.sendText("""{"jsonrpc":"2.0","id":$id,"result":{"webcams":[{"name":"cosmos","enabled":true,"service":"mjpegstreamer-adaptive","stream_url":":8080/stream","snapshot_url":":8080/snapshot"}]}}""")
                    }

                    "printer.objects.subscribe" -> {
                        val objs = params.optJSONObject("objects")
                        objs?.keys()?.forEachRemaining { subscribedKeys.add(it) }
                        conn.sendText("""{"jsonrpc":"2.0","id":$id,"result":{"status":$initialSubscribeStatus}}""")
                    }

                    "server.files.metadata" -> {
                        conn.sendText("""{"jsonrpc":"2.0","id":$id,"result":{"layer_count":80,"estimated_time":1680.0}}""")
                    }

                    else -> {
                        conn.sendText("""{"jsonrpc":"2.0","id":$id,"result":"ok"}""")
                    }
                }
            },
        ).use { server ->
            // 1. HTTP probe discovers COSMOS CC1 (not misclassified as CC2 despite AFC_canvas!)
            val probed = LanPrintManager().probeMoonraker("127.0.0.1:${server.port}")
            assertTrue("Expected Ok probe, got $probed", probed is CloudResult.Ok)
            val discovered = (probed as CloudResult.Ok).value
            assertEquals("Centauri Carbon (COSMOS)", discovered.model)
            assertEquals(PrinterProtocol.MOONRAKER, discovered.protocol)

            // 2. Live WebSocket monitor subscribes to peripherals + all 4 CANVAS AFC lanes
            val monitor = LanPrintMonitorMoonraker()
            monitor.configurePort(server.port)
            try {
                assertTrue(monitor.start("127.0.0.1", discovered.serial, ""))
                val status = awaitUntil(3000) { monitor.status.value?.takeIf { it.live } }
                assertNotNull(status)
                assertTrue(monitor.hasAfc)
                assertTrue(monitor.supportsExcludeObject)
                assertTrue(monitor.supportsBedLeveling)
                assertTrue(subscribedKeys.contains("AFC"))
                assertTrue(subscribedKeys.contains("AFC_canvas_lane CANVAS_1"))
                assertTrue(subscribedKeys.contains("AFC_canvas_lane CANVAS_4"))

                assertEquals(PrintJobState.PRINTING, status!!.state)
                assertEquals(210.2f, status.nozzleTemp, 0.1f)
                assertEquals(36.5f, status.chamberTemp, 0.1f)
                assertEquals(true, status.lightOn)
                assertEquals(2, status.objects.size)
                assertEquals("http://127.0.0.1:8080/stream", monitor.cameraStreamUrl("127.0.0.1"))

                // 3. Initial AFC filament snapshot populates 3 loaded lanes (skipping empty slot 4)
                val initialFil = awaitUntil(3000) { monitor.filament.value?.takeIf { it.trays.size == 3 } }
                assertNotNull(initialFil)
                assertEquals("White PLA", initialFil!!.name)
                assertEquals("#FFFFFF", initialFil.colorHex)
                assertEquals(listOf(0, 1, 2), initialFil.trays.map { it.trayId })

                // 4. Incremental Moonraker notify_status_update delta switches active lane CANVAS_1 -> CANVAS_3
                //    without resending CANVAS_2 — verify all 3 trays remain intact and active switches!
                wsConn!!.sendText(
                    """{"jsonrpc":"2.0","method":"notify_status_update","params":[{"AFC":{"current_load":"CANVAS_3"},"AFC_canvas_lane CANVAS_1":{"tool_loaded":false},"AFC_canvas_lane CANVAS_3":{"tool_loaded":true}},1234.5]}""",
                )
                val swappedFil = awaitUntil(3000) { monitor.filament.value?.takeIf { it.name == "Red PETG" } }
                assertNotNull("Expected incremental AFC delta to switch active tray to Red PETG", swappedFil)
                assertEquals("#E53935", swappedFil!!.colorHex)
                assertEquals(3, swappedFil.trays.size)

                // 5. Exercise COSMOS controls over JSON-RPC WebSocket
                monitor.setTemperature(extruder = 220, bed = 65)
                monitor.setFanSpeed("aux_fan", 255)
                monitor.setLight(false)
                monitor.excludeObject("PART_B")
                monitor.pausePrint()
                monitor.resumePrint()
                monitor.stopPrint()

                val scriptsArrived =
                    awaitUntil(3000) {
                        val scripts = rpcMethods.filter { it.first == "printer.gcode.script" }.map { it.second.optString("script") }
                        val methods = rpcMethods.map { it.first }
                        if (
                            scripts.any { it.contains("M104 S220") && it.contains("M140 S65") } &&
                            scripts.any { it.contains("SET_FAN_SPEED FAN=aux_fan SPEED=1.00") } &&
                            scripts.any { it == "SET_LED LED=case WHITE=0" } &&
                            scripts.any { it == "EXCLUDE_OBJECT NAME=PART_B" } &&
                            methods.containsAll(listOf("printer.print.pause", "printer.print.resume", "printer.print.cancel"))
                        ) {
                            true
                        } else {
                            null
                        }
                    }
                assertEquals(true, scriptsArrived)
            } finally {
                monitor.shutdown()
            }
        }
    }

    @Test
    fun cosmosKlipperMacroSimulatorCatchesStockCrashAndPassesCosmosCanvasProfiles() {
        // 1. Prove the simulator catches the exact COSMOS emergency-stop crashes from stock Elegoo profiles
        val stockCc1Gcode =
            """
            G90
            G28
            M729 ;Clean Nozzle
            M6211 A1 L200 T0 Q210 R210 S210
            G1 X50 Y50 Z0.2 E1.0 F1500
            """.trimIndent()
        val cc1Crash = simulateCosmosKlipper(stockCc1Gcode, isCc2 = false, hasAfc = true)
        assertNotNull("Stock CC1 M729 must trigger COSMOS emergency stop", cc1Crash.emergencyStopReason)
        assertTrue(cc1Crash.emergencyStopReason!!.contains("M729"))

        val stockCc2Gcode =
            """
            G90
            G28
            M6211 A1 L200 T0 Q210 R210 S210
            G180 S7
            G1 X50 Y50 Z0.2 E1.0 F1500
            """.trimIndent()
        val cc2Crash = simulateCosmosKlipper(stockCc2Gcode, isCc2 = true, hasAfc = true)
        assertNotNull("Stock CC2 M6211 must trigger COSMOS emergency stop", cc2Crash.emergencyStopReason)
        assertTrue(cc2Crash.emergencyStopReason!!.contains("M6211"))

        // 2. Simulate SlicePilot COSMOS + CANVAS single-colour print targeting Canvas Slot 3 (trayId = 2)
        val singleCanvasIni =
            CosmosGcodeOverrides.buildIniOverrides(
                isCosmos = true,
                hasAfc = true,
                multiColour = false,
                dualSupport = false,
                slots = listOf(PrintSlot(t = 0, canvasId = 0, trayId = 2)),
                filamentCount = 1,
            )
        val singleGcode = renderSimulatedSlicedGcode(singleCanvasIni, initialExtruder = 0, swaps = emptyList())
        val singleResult = simulateCosmosKlipper(singleGcode, isCc2 = false, hasAfc = true)
        assertEquals(null, singleResult.emergencyStopReason)
        assertTrue("Unexpected errors: ${singleResult.errors}", singleResult.errors.isEmpty())
        assertEquals(2, singleResult.loadedTools.first())
        assertTrue("PRINT_END must run", singleResult.printEnded)
        assertFalse("Must not emit M106 P3 right after PRINT_START", singleResult.emittedImmediateCaseFan)
        assertSafetyValidatorClean(singleGcode)

        // 3. Simulate SlicePilot COSMOS + CANVAS multi-colour print with remapped slots:
        //    Model colour 0 -> Canvas Slot 3 (T2), Model colour 1 -> Canvas Slot 1 (T0)
        val multiCanvasIni =
            CosmosGcodeOverrides.buildIniOverrides(
                isCosmos = true,
                hasAfc = true,
                multiColour = true,
                dualSupport = false,
                slots = listOf(
                    PrintSlot(t = 0, canvasId = 0, trayId = 2),
                    PrintSlot(t = 1, canvasId = 0, trayId = 0),
                ),
                filamentCount = 2,
            )
        val multiGcode =
            renderSimulatedSlicedGcode(
                multiCanvasIni,
                initialExtruder = 0,
                swaps = listOf(1 to 82.5f, 0 to 110.0f),
            )
        val multiResult = simulateCosmosKlipper(multiGcode, isCc2 = false, hasAfc = true)
        assertEquals(null, multiResult.emergencyStopReason)
        assertTrue("Unexpected errors: ${multiResult.errors}", multiResult.errors.isEmpty())
        assertEquals(listOf(2, 0, 2), multiResult.loadedTools)
        assertEquals(listOf(82.5f, 110.0f), multiResult.purgeLengths)
        assertTrue(multiResult.printEnded)
        assertSafetyValidatorClean(multiGcode)

        // 4. Simulate COSMOS CC2 + CANVAS dual-material support (model -> Slot 1 T0, support -> Slot 4 T3)
        val cc2DualIni =
            CosmosGcodeOverrides.buildIniOverrides(
                isCosmos = true,
                hasAfc = true,
                multiColour = false,
                dualSupport = true,
                slots = listOf(
                    PrintSlot(t = 0, canvasId = 0, trayId = 0),
                    PrintSlot(t = 1, canvasId = 0, trayId = 3),
                ),
                filamentCount = 2,
            )
        val cc2DualGcode =
            renderSimulatedSlicedGcode(
                cc2DualIni,
                initialExtruder = 0,
                swaps = listOf(1 to 95.0f, 0 to 120.0f),
            )
        val cc2Result = simulateCosmosKlipper(cc2DualGcode, isCc2 = true, hasAfc = true)
        assertEquals(null, cc2Result.emergencyStopReason)
        assertTrue("Unexpected errors: ${cc2Result.errors}", cc2Result.errors.isEmpty())
        assertEquals(listOf(0, 3, 0), cc2Result.loadedTools)
        assertEquals(listOf(95.0f, 120.0f), cc2Result.purgeLengths)
        assertTrue(cc2Result.printEnded)
        assertSafetyValidatorClean(cc2DualGcode)

        // 5. Simulate COSMOS CC1 WITHOUT Canvas (single filament, no AFC)
        val plainCosmosIni =
            CosmosGcodeOverrides.buildIniOverrides(
                isCosmos = true,
                hasAfc = false,
                multiColour = false,
                dualSupport = false,
                slots = emptyList(),
                filamentCount = 1,
            )
        val plainGcode = renderSimulatedSlicedGcode(plainCosmosIni, initialExtruder = 0, swaps = emptyList())
        val plainResult = simulateCosmosKlipper(plainGcode, isCc2 = false, hasAfc = false)
        assertEquals(null, plainResult.emergencyStopReason)
        assertTrue("Unexpected errors: ${plainResult.errors}", plainResult.errors.isEmpty())
        assertTrue(plainResult.printEnded)
        assertSafetyValidatorClean(plainGcode)
    }

    @Test
    fun cosmosEndToEndUploadAndExecuteThroughSimulatedKlipperServer() = runBlocking {
        var executedSim: CosmosSimResult? = null
        SimulatedHttpWsServer(
            onHttp = { method, path, _, body ->
                if (method == "POST" && path == "/server/files/upload") {
                    val multipart = body.toString(StandardCharsets.UTF_8)
                    val gcodeStart = multipart.indexOf("; filament_colour =")
                    val gcodeEnd = multipart.indexOf("\r\n--", gcodeStart.coerceAtLeast(0))
                    val uploadedGcode =
                        if (gcodeStart >= 0 && gcodeEnd > gcodeStart) {
                            multipart.substring(gcodeStart, gcodeEnd)
                        } else {
                            multipart
                        }
                    val sim = simulateCosmosKlipper(uploadedGcode, isCc2 = false, hasAfc = true)
                    executedSim = sim
                    if (sim.emergencyStopReason != null || sim.errors.isNotEmpty()) {
                        500 to """{"error":"${sim.emergencyStopReason ?: sim.errors.joinToString()}"}"""
                    } else {
                        201 to """{"item":{"path":"canvas_part.gcode"},"print_started":true}"""
                    }
                } else {
                    404 to "{}"
                }
            },
        ).use { server ->
            val ini =
                CosmosGcodeOverrides.buildIniOverrides(
                    isCosmos = true,
                    hasAfc = true,
                    multiColour = true,
                    dualSupport = false,
                    slots = listOf(
                        PrintSlot(t = 0, canvasId = 0, trayId = 1),
                        PrintSlot(t = 1, canvasId = 0, trayId = 3),
                    ),
                    filamentCount = 2,
                )
            val gcode = renderSimulatedSlicedGcode(ini, initialExtruder = 0, swaps = listOf(1 to 75.0f))
            val tmp = File.createTempFile("canvas_part", ".gcode")
            try {
                tmp.writeText(gcode)
                val target =
                    LanPrintManager.DiscoveredPrinter(
                        ip = "127.0.0.1",
                        serial = "moonraker:127.0.0.1:${server.port}",
                        model = "Centauri Carbon (COSMOS)",
                        name = "cosmos-cc1",
                        lanMode = true,
                        protocol = PrinterProtocol.MOONRAKER,
                        port = server.port,
                    )
                val res = LanPrintManager().uploadAndPrintMoonrakerForTest(target, tmp)
                assertTrue("Expected COSMOS upload+print Ok, got $res", res is CloudResult.Ok)
                assertNotNull(executedSim)
                assertEquals(null, executedSim!!.emergencyStopReason)
                assertTrue("Expected zero Klipper errors, got ${executedSim!!.errors}", executedSim!!.errors.isEmpty())
                assertEquals(listOf(1, 3), executedSim!!.loadedTools)
                assertEquals(listOf(75.0f), executedSim!!.purgeLengths)
                assertTrue(executedSim!!.printEnded)
            } finally {
                tmp.delete()
            }
        }
    }

    @Test
    fun cc1MonitorAutoReconnectsAfterIdleSocketDropAndResumesTelemetry() = runBlocking {
        val mainboard = "aabbccdd11223344556677889900aabb"
        var connections = 0

        SimulatedHttpWsServer(
            onWsText = { conn, text ->
                val cmd = JSONObject(text).optJSONObject("Data")?.optInt("Cmd", -1) ?: -1
                if (cmd == LanPrintMonitorCC1.CMD_GET_STATUS || cmd == LanPrintMonitorCC1.CMD_SUBSCRIBE) {
                    val temp = if (connections <= 1) 200.0 else 215.0
                    conn.sendText(
                        """{"Status":{"TempOfNozzle":$temp,"TempTargetNozzle":215,"PrintInfo":{"Status":13,"Progress":40}},"Topic":"sdcp/status/$mainboard"}""",
                    )
                    if (connections == 1) {
                        // Simulate CC1's routine ~60s idle EOF socket close
                        conn.closeQuietly()
                    }
                }
            },
            onWsConnect = { connections++ },
        ).use { server ->
            val monitor = LanPrintMonitorCC1().apply { wsPort = server.port }
            try {
                assertTrue(monitor.start("127.0.0.1", mainboard, ""))
                val first = awaitUntil(2000) { monitor.status.value?.takeIf { it.nozzleTemp >= 199f } }
                assertNotNull("Expected initial status before drop", first)
                val recovered = awaitUntil(6000) { monitor.status.value?.takeIf { it.nozzleTemp >= 214f } }
                assertNotNull("Expected CC1 monitor to auto-reconnect and receive fresh top-level Status", recovered)
                assertTrue("Expected >= 2 WebSocket connections, got $connections", connections >= 2)
            } finally {
                monitor.shutdown()
            }
        }
    }

    @Test
    fun snapmakerU1StockFirmwareWakesCameraAndResolvesMonitorJpgOverRealWebSocket() = runBlocking {
        val wakeCalls = CopyOnWriteArrayList<JSONObject>()
        SimulatedHttpWsServer(
            onWsText = { conn, text ->
                val req = JSONObject(text)
                val id = req.optInt("id", -1)
                val method = req.optString("method", "")
                val params = req.optJSONObject("params") ?: JSONObject()
                when (method) {
                    "printer.objects.list" -> {
                        conn.sendText(
                            """{"jsonrpc":"2.0","id":$id,"result":{"objects":["print_stats","virtual_sdcard","display_status","extruder","heater_bed","fan","fan_generic cavity_fan","led cavity_led","temperature_sensor cavity","print_task_config","machine_state_manager","filament_feed left"]}}""",
                        )
                    }
                    "server.webcams.list" -> {
                        conn.sendText("""{"jsonrpc":"2.0","id":$id,"result":{"webcams":[]}}""")
                    }
                    "printer.objects.subscribe" -> {
                        conn.sendText("""{"jsonrpc":"2.0","id":$id,"result":{"status":{"print_stats":{"state":"printing","filename":"u1_test.gcode"},"virtual_sdcard":{"progress":0.4}}}}""")
                    }
                    "camera.start_monitor" -> {
                        wakeCalls.add(params)
                        conn.sendText("""{"jsonrpc":"2.0","id":$id,"result":{"status":"ok"}}""")
                    }
                }
            },
        ).use { server ->
            val monitor = LanPrintMonitorMoonraker().apply { configurePort(server.port) }
            try {
                assertTrue(monitor.start("127.0.0.1", "u1", ""))
                monitor.awaitCameraReady(2000)
                assertTrue("Snapmaker U1 stock monitor should arm camera", monitor.cameraNeedsArm)
                val snapshots = monitor.cameraSnapshotUrls("127.0.0.1")
                assertEquals(
                    "http://127.0.0.1:${server.port}/server/files/camera/monitor.jpg",
                    snapshots.firstOrNull(),
                )
                monitor.prepareCameraEndpoint(snapshots.first())
                val gotWake = awaitUntil(2000) { wakeCalls.firstOrNull() }
                assertNotNull("Expected camera.start_monitor RPC over Moonraker WS", gotWake)
                assertEquals("lan", gotWake!!.optString("domain"))
                assertEquals(0, gotWake.optInt("interval", -1))
                val wakeConfirmed = awaitUntil(2000) { (monitor.cameraDiagnostics()["snapmaker_wake_ok"] as? Boolean)?.takeIf { it } }
                assertEquals(true, wakeConfirmed)
                monitor.onCameraStopped()
            } finally {
                monitor.shutdown()
            }
        }
    }

    @Test
    fun nonSnapmakerMoonrakerDisablesWakeOnMethodNotFoundOverRealWebSocket() = runBlocking {
        SimulatedHttpWsServer(
            onWsText = { conn, text ->
                val req = JSONObject(text)
                val id = req.optInt("id", -1)
                when (req.optString("method", "")) {
                    "printer.objects.list" -> {
                        conn.sendText("""{"jsonrpc":"2.0","id":$id,"result":{"objects":["print_stats","extruder","heater_bed","fan"]}}""")
                    }
                    "server.webcams.list" -> {
                        conn.sendText("""{"jsonrpc":"2.0","id":$id,"result":{"webcams":[]}}""")
                    }
                    "printer.objects.subscribe" -> {
                        conn.sendText("""{"jsonrpc":"2.0","id":$id,"result":{"status":{"print_stats":{"state":"standby"}}}}""")
                    }
                    "camera.start_monitor" -> {
                        conn.sendText("""{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"Method not found"}}""")
                    }
                }
            },
        ).use { server ->
            val monitor = LanPrintMonitorMoonraker().apply { configurePort(server.port) }
            try {
                assertTrue(monitor.start("127.0.0.1", "klipper", ""))
                monitor.awaitCameraReady(2000)
                assertFalse("Standard Klipper monitor should not arm camera by default", monitor.cameraNeedsArm)
                monitor.prepareCameraEndpoint("http://127.0.0.1:${server.port}/server/files/camera/monitor.jpg")
                val rejected = awaitUntil(2000) {
                    (monitor.cameraDiagnostics()["snapmaker_wake_ok"] as? Boolean)?.takeIf { !it }
                }
                assertEquals(false, rejected)
            } finally {
                monitor.shutdown()
            }
        }
    }

    @Test
    fun moonrakerAndCc1LiveSpeedCommandsOverRealWebSocket() = runBlocking {
        // 1. Moonraker: mode presets and custom percentage emit M220 S<pct> and parse speed_factor back.
        val moonrakerGcodes = CopyOnWriteArrayList<String>()
        SimulatedHttpWsServer(
            onWsText = { conn, text ->
                val req = JSONObject(text)
                val id = req.optInt("id", -1)
                when (req.optString("method", "")) {
                    "printer.objects.list" ->
                        conn.sendText("""{"jsonrpc":"2.0","id":$id,"result":{"objects":["print_stats","gcode_move","extruder","heater_bed","fan"]}}""")
                    "server.webcams.list" ->
                        conn.sendText("""{"jsonrpc":"2.0","id":$id,"result":{"webcams":[]}}""")
                    "printer.objects.subscribe" ->
                        conn.sendText("""{"jsonrpc":"2.0","id":$id,"result":{"status":{"print_stats":{"state":"printing"},"gcode_move":{"speed_factor":1.25}}}}""")
                    "printer.gcode.script" -> {
                        moonrakerGcodes.add(req.optJSONObject("params")?.optString("script", "").orEmpty())
                        conn.sendText("""{"jsonrpc":"2.0","id":$id,"result":"ok"}""")
                    }
                }
            },
        ).use { server ->
            val monitor = LanPrintMonitorMoonraker().apply { configurePort(server.port) }
            try {
                assertTrue(monitor.start("127.0.0.1", "klipper", ""))
                val live = awaitUntil(2000) { monitor.status.value?.takeIf { it.live } }
                assertNotNull(live)
                assertEquals(125, live!!.speedPercent)
                monitor.setPrintSpeed(mode = 2, percent = null)
                monitor.setPrintSpeed(mode = 1, percent = 85)
                val gotBoth = awaitUntil(2000) {
                    if (moonrakerGcodes.size >= 2) moonrakerGcodes.toList() else null
                }
                assertEquals(listOf("M220 S150", "M220 S85"), gotBoth)
            } finally {
                monitor.shutdown()
            }
        }

        // 2. CC1 SDCP: Cmd 403 PrintSpeedPct uses 50/100/130/160 presets and clamps custom % to 50..160.
        val cc1Speeds = CopyOnWriteArrayList<Int>()
        val mainboard = "cc1speedtest0001"
        SimulatedHttpWsServer(
            onWsText = { conn, text ->
                val req = JSONObject(text)
                val data = req.optJSONObject("Data") ?: return@SimulatedHttpWsServer
                val cmd = data.optInt("Cmd", -1)
                val inner = data.optJSONObject("Data") ?: JSONObject()
                if (cmd == LanPrintMonitorCC1.CMD_CHANGE_PARAMS && inner.has("PrintSpeedPct")) {
                    cc1Speeds.add(inner.optInt("PrintSpeedPct"))
                } else if (cmd == LanPrintMonitorCC1.CMD_GET_STATUS || cmd == LanPrintMonitorCC1.CMD_SUBSCRIBE) {
                    conn.sendText(
                        """{"Status":{"CurrenStatus":[1],"PrintInfo":{"Status":13,"PrintSpeedPct":130,"Progress":40}},"MainboardID":"$mainboard","Topic":"sdcp/status/$mainboard"}""",
                    )
                }
            },
        ).use { server ->
            val monitor = LanPrintMonitorCC1().apply { wsPort = server.port }
            try {
                assertTrue(monitor.start("127.0.0.1", mainboard, ""))
                val live = awaitUntil(2000) { monitor.status.value?.takeIf { it.live } }
                assertNotNull(live)
                assertEquals(2, live!!.speedMode)
                assertEquals(130, live.speedPercent)
                monitor.setPrintSpeed(mode = 2, percent = null)
                monitor.setPrintSpeed(mode = 3, percent = 200)
                val gotBoth = awaitUntil(2000) {
                    if (cc1Speeds.size >= 2) cc1Speeds.toList() else null
                }
                assertEquals(listOf(130, 160), gotBoth)
            } finally {
                monitor.shutdown()
            }
        }
    }

    // =========================================================================
    // Helpers: COSMOS Klipper macro simulator, INI->G-code renderer, WS server
    // =========================================================================

    private data class CosmosSimResult(
        val emergencyStopReason: String? = null,
        val errors: List<String> = emptyList(),
        val loadedTools: List<Int> = emptyList(),
        val purgeLengths: List<Float> = emptyList(),
        val printEnded: Boolean = false,
        val emittedImmediateCaseFan: Boolean = false,
    )

    /**
     * Simulates `OpenCentauri/cosmos` Klipper macros (`centauri-carbon-{1,2}/macros.cfg`,
     * `shared-macros.cfg`, and `afc.cfg`) line-by-line on a G-code program.
     */
    private fun simulateCosmosKlipper(
        gcode: String,
        isCc2: Boolean,
        hasAfc: Boolean,
    ): CosmosSimResult {
        val errors = mutableListOf<String>()
        val loadedTools = mutableListOf<Int>()
        val purgeLengths = mutableListOf<Float>()
        var printStarted = false
        var printEnded = false
        var extrudedYet = false
        var immediateCaseFan = false

        for (rawLine in gcode.lineSequence()) {
            val line = rawLine.substringBefore(';').trim()
            if (line.isEmpty()) continue
            val parts = line.split(Regex("\\s+"))
            val op = parts[0].uppercase()

            // COSMOS emergency-stop macros from centauri-carbon-{1,2}/macros.cfg
            if (!isCc2 && (op == "M729" || op == "M8213")) {
                return CosmosSimResult(
                    emergencyStopReason = "$op: Use COSMOS OrcaSlicer profile (or COSMOS start/end machine gcode).",
                    errors = errors,
                    loadedTools = loadedTools,
                    purgeLengths = purgeLengths,
                )
            }
            if (isCc2 && (op == "M6211" || op == "G180")) {
                return CosmosSimResult(
                    emergencyStopReason = "$op: Use COSMOS OrcaSlicer profile (or COSMOS start/end machine gcode).",
                    errors = errors,
                    loadedTools = loadedTools,
                    purgeLengths = purgeLengths,
                )
            }

            when (op) {
                "PRINT_START" -> {
                    printStarted = true
                    val kv =
                        parts.drop(1).mapNotNull { tok ->
                            val eq = tok.indexOf('=')
                            if (eq > 0) tok.substring(0, eq).uppercase() to tok.substring(eq + 1) else null
                        }.toMap()
                    val extruder = kv["EXTRUDER"]?.toIntOrNull()
                    val bed = kv["BED"]?.toIntOrNull()
                    val chamber = kv["CHAMBER"]?.toIntOrNull()
                    if (extruder == null || extruder < 150) errors.add("Invalid PRINT_START EXTRUDER=${kv["EXTRUDER"]}")
                    if (bed == null || bed < 0) errors.add("Invalid PRINT_START BED=${kv["BED"]}")
                    if (chamber == null || chamber < 0) errors.add("Invalid PRINT_START CHAMBER=${kv["CHAMBER"]}")
                    if (hasAfc) {
                        val tool = kv["TOOL"]?.toIntOrNull()
                        if (tool == null) {
                            errors.add("Multicolor is only properly supported when using the COSMOS AFC slicer profile")
                        } else if (tool !in 0..3) {
                            errors.add("Invalid AFC TOOL=$tool")
                        } else {
                            loadedTools.add(tool)
                        }
                    }
                }

                "PRINT_END" -> printEnded = true

                "M106" -> {
                    if (printStarted && !extrudedYet && parts.any { it.equals("P3", ignoreCase = true) }) {
                        immediateCaseFan = true
                    }
                }

                "G1" -> {
                    if (parts.any { it.startsWith("E", ignoreCase = true) }) extrudedYet = true
                }

                else -> {
                    if (op.startsWith("T") && op.drop(1).all { it.isDigit() } && op.length > 1) {
                        val tool = op.drop(1).toInt()
                        if (!hasAfc) {
                            errors.add("Unexpected toolchange $op without AFC")
                        } else if (tool !in 0..3) {
                            errors.add("Invalid AFC tool $op")
                        } else {
                            loadedTools.add(tool)
                            val purge =
                                parts.drop(1)
                                    .firstOrNull { it.startsWith("PURGE_LENGTH=", ignoreCase = true) }
                                    ?.substringAfter('=')
                                    ?.toFloatOrNull()
                            if (purge != null) purgeLengths.add(purge)
                        }
                    }
                }
            }
        }
        if (!printStarted) errors.add("Missing PRINT_START")
        return CosmosSimResult(
            emergencyStopReason = null,
            errors = errors,
            loadedTools = loadedTools,
            purgeLengths = purgeLengths,
            printEnded = printEnded,
            emittedImmediateCaseFan = immediateCaseFan,
        )
    }

    /**
     * Expand libslic3r INI overrides (`CosmosGcodeOverrides.buildIniOverrides`) into a realistic
     * sliced G-code file the way `libslic3r`'s `ConfigOptionString::deserialize` + `PlaceholderParser`
     * expand `machine_start_gcode`, `change_filament_gcode`, `layer_change_gcode`, `machine_end_gcode`.
     */
    private fun renderSimulatedSlicedGcode(
        ini: String,
        initialExtruder: Int,
        swaps: List<Pair<Int, Float>>,
    ): String {
        val map =
            ini.lineSequence()
                .map { it.trim() }
                .filter { it.contains('=') }
                .associate { it.substringBefore('=') to it.substringAfter('=') }

        fun unescape(s: String): String = s.replace("\\n", "\n").replace("\\r", "\r")

        fun evalConditionals(template: String, varName: String, value: Int): String {
            val regex = Regex("""\{if $varName == (\d+)\}([^{]+)((?:\{elsif $varName == \d+\}[^{]+)*)\{else\}([^{]+)\{endif\}""")
            return regex.replace(template) { m ->
                val branches = mutableListOf(m.groupValues[1].toInt() to m.groupValues[2])
                val elsifRegex = Regex("""\{elsif $varName == (\d+)\}([^{]+)""")
                for (em in elsifRegex.findAll(m.groupValues[3])) {
                    branches.add(em.groupValues[1].toInt() to em.groupValues[2])
                }
                branches.firstOrNull { it.first == value }?.second ?: m.groupValues[4]
            }
        }

        val startRaw = unescape(map.getValue("machine_start_gcode"))
        val start =
            evalConditionals(startRaw, "initial_extruder", initialExtruder)
                .replace("[total_layer_count]", "10")
                .replace("{nozzle_temperature_initial_layer[initial_extruder]}", "210")
                .replace("[bed_temperature_initial_layer_single]", "60")
                .replace("{chamber_temperature[initial_extruder]}", "0")
                .replace("[initial_extruder]", initialExtruder.toString())
                .replace("{if enable_pressure_advance[initial_extruder] == \"true\"}\nSET_PRESSURE_ADVANCE ADVANCE=[pressure_advance]\n{endif}", "SET_PRESSURE_ADVANCE ADVANCE=0.024")

        val end = unescape(map.getValue("machine_end_gcode"))
        val changeTemplate = unescape(map.getValue("change_filament_gcode"))
        val layerChange = unescape(map.getValue("layer_change_gcode"))
            .replace("[total_layer_count]", "10")
            .replace("{layer_num+1}", "2")

        return buildString {
            appendLine("; filament_colour = #FFFFFF;#111111")
            appendLine(start)
            appendLine(";LAYER_CHANGE")
            appendLine(";Z:0.2")
            appendLine("G90")
            appendLine("M83")
            appendLine("G1 X50 Y50 Z0.2 F6000")
            appendLine(";TYPE:Outer wall")
            appendLine("G1 X100 Y50 E2.5 F1800")
            appendLine("G1 X100 Y100 E2.5")
            appendLine("G1 X50 Y100 E2.5")
            appendLine("G1 X50 Y50 E2.5")
            for ((nextExt, flushLen) in swaps) {
                appendLine(layerChange)
                appendLine(";LAYER_CHANGE")
                appendLine(";Z:0.4")
                val change =
                    evalConditionals(changeTemplate, "next_extruder", nextExt)
                        .replace("[next_extruder]", nextExt.toString())
                        .replace("[flush_length]", flushLen.toString())
                appendLine(change)
                appendLine("G1 X80 Y80 Z0.4 E1.5 F1800")
            }
            appendLine(end)
        }
    }

    private fun assertSafetyValidatorClean(gcode: String) {
        val tmp = File.createTempFile("cosmos_sim", ".gcode")
        try {
            tmp.writeText(gcode)
            val preview = GcodePreviewParser.parse(tmp)
            assertNotNull("GcodePreview.parse must parse COSMOS G-code", preview)
            val warnings =
                GcodeSafetyValidator.validate(
                    preview = preview!!,
                    bedWidthMm = 256f,
                    bedDepthMm = 256f,
                    bedHeightMm = 256f,
                )
            assertTrue("Expected zero safety warnings for COSMOS G-code, got: $warnings", warnings.isEmpty())
        } finally {
            tmp.delete()
        }
    }

    private suspend fun <T> awaitUntil(timeoutMs: Long, predicate: () -> T?): T? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            predicate()?.let { return it }
            delay(25)
        }
        return predicate()
    }

    /**
     * Minimal pure-Java HTTP/1.1 + RFC 6455 WebSocket loopback server for real OkHttp
     * WebSocket/HTTP printer simulations (no extra test dependencies needed).
     */
    private class SimulatedHttpWsServer(
        private val onHttp: (method: String, path: String, headers: Map<String, String>, body: ByteArray) -> Pair<Int, String> = { _, _, _, _ -> 404 to "{}" },
        private val onWsText: (conn: WsConn, text: String) -> Unit = { _, _ -> },
        private val onWsConnect: () -> Unit = {},
    ) : AutoCloseable {
        class WsConn(private val sock: Socket, private val out: OutputStream) {
            @Synchronized
            fun sendText(text: String) {
                val payload = text.toByteArray(StandardCharsets.UTF_8)
                val header = ByteArrayOutputStream()
                header.write(0x81) // FIN + text opcode
                when {
                    payload.size < 126 -> header.write(payload.size)
                    payload.size <= 0xFFFF -> {
                        header.write(126)
                        header.write((payload.size shr 8) and 0xFF)
                        header.write(payload.size and 0xFF)
                    }
                    else -> {
                        header.write(127)
                        val len = payload.size.toLong()
                        for (shift in 56 downTo 0 step 8) {
                            header.write(((len ushr shift) and 0xFF).toInt())
                        }
                    }
                }
                out.write(header.toByteArray())
                out.write(payload)
                out.flush()
            }

            fun closeQuietly() {
                try { sock.close() } catch (_: Exception) {}
            }
        }

        private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        private val clientSockets = CopyOnWriteArrayList<Socket>()
        val port: Int get() = serverSocket.localPort

        init {
            thread(isDaemon = true) {
                while (running.get()) {
                    val sock = try { serverSocket.accept() } catch (_: Exception) { break }
                    clientSockets.add(sock)
                    thread(isDaemon = true) { handleClient(sock) }
                }
            }
        }

        private fun handleClient(sock: Socket) {
            sock.use { s ->
                val input = BufferedInputStream(s.getInputStream())
                val out = s.getOutputStream()
                val hdrBuf = ByteArrayOutputStream()
                var match = 0
                while (true) {
                    val b = input.read()
                    if (b < 0) return
                    hdrBuf.write(b)
                    match =
                        when {
                            match == 0 && b == '\r'.code -> 1
                            match == 1 && b == '\n'.code -> 2
                            match == 2 && b == '\r'.code -> 3
                            match == 3 && b == '\n'.code -> 4
                            b == '\r'.code -> 1
                            else -> 0
                        }
                    if (match == 4) break
                }
                val lines = hdrBuf.toString(StandardCharsets.UTF_8.name()).split("\r\n")
                val first = lines.firstOrNull().orEmpty().split(" ")
                if (first.size < 2) return
                val method = first[0]
                val path = first[1].substringBefore("?")
                val headers = LinkedHashMap<String, String>()
                for (line in lines.drop(1)) {
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                    }
                }

                val wsKey = headers["sec-websocket-key"]
                if (wsKey != null && headers["upgrade"]?.equals("websocket", ignoreCase = true) == true) {
                    val accept =
                        Base64.getEncoder().encodeToString(
                            MessageDigest.getInstance("SHA-1")
                                .digest((wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(StandardCharsets.UTF_8)),
                        )
                    val handshake =
                        "HTTP/1.1 101 Switching Protocols\r\n" +
                            "Upgrade: websocket\r\n" +
                            "Connection: Upgrade\r\n" +
                            "Sec-WebSocket-Accept: $accept\r\n\r\n"
                    out.write(handshake.toByteArray(StandardCharsets.UTF_8))
                    out.flush()
                    onWsConnect()
                    val conn = WsConn(s, out)
                    while (running.get()) {
                        val frameText = try { readWsFrame(input) } catch (_: Exception) { null } ?: break
                        onWsText(conn, frameText)
                    }
                    return
                }

                val contentLen = headers["content-length"]?.toIntOrNull() ?: 0
                val body = ByteArray(contentLen)
                var read = 0
                while (read < contentLen) {
                    val n = input.read(body, read, contentLen - read)
                    if (n < 0) break
                    read += n
                }
                val (code, respBody) = onHttp(method, path, headers, body)
                val respBytes = respBody.toByteArray(StandardCharsets.UTF_8)
                val reason = if (code in 200..299) "OK" else "Error"
                val resp =
                    "HTTP/1.1 $code $reason\r\nContent-Type: application/json\r\nContent-Length: ${respBytes.size}\r\nConnection: close\r\n\r\n"
                out.write(resp.toByteArray(StandardCharsets.UTF_8))
                out.write(respBytes)
                out.flush()
            }
        }

        private fun readWsFrame(input: InputStream): String? {
            while (true) {
                val b0 = input.read()
                if (b0 < 0) return null
                val b1 = input.read()
                if (b1 < 0) return null
                val opcode = b0 and 0x0F
                val masked = (b1 and 0x80) != 0
                var len = (b1 and 0x7F).toLong()
                if (len == 126L) {
                    val hi = input.read()
                    val lo = input.read()
                    if (hi < 0 || lo < 0) return null
                    len = ((hi shl 8) or lo).toLong()
                } else if (len == 127L) {
                    len = 0L
                    for (i in 0 until 8) {
                        val b = input.read()
                        if (b < 0) return null
                        len = (len shl 8) or b.toLong()
                    }
                }
                val mask = ByteArray(4)
                if (masked) {
                    if (!readFully(input, mask)) return null
                }
                val payload = ByteArray(len.toInt())
                if (len > 0 && !readFully(input, payload)) return null
                if (masked) {
                    for (i in payload.indices) {
                        payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                    }
                }
                when (opcode) {
                    0x1 -> return String(payload, StandardCharsets.UTF_8)
                    0x8 -> return null // close
                    0x9 -> continue // ping (ignore in sim)
                    0xA -> continue // pong
                    else -> continue
                }
            }
        }

        private fun readFully(input: InputStream, buf: ByteArray): Boolean {
            var off = 0
            while (off < buf.size) {
                val n = input.read(buf, off, buf.size - off)
                if (n < 0) return false
                off += n
            }
            return true
        }

        override fun close() {
            running.set(false)
            try { serverSocket.close() } catch (_: Exception) {}
            for (s in clientSockets) {
                try { s.close() } catch (_: Exception) {}
            }
        }
    }
}
