package world.yemyat.slicepilot.cloud

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import world.yemyat.slicepilot.ui.MultiColourMapping

class FilamentDetectionTest {

    @Test
    fun cloudParseFilamentIncludesStatus2LoadedInExtruderTray() {
        // Real CC2 report-data/list shape: trays 0..2 pre-loaded (status=1), tray 3 loaded in extruder (status=2).
        val canvasListJson = """
            [
              {
                "canvas_id": 0,
                "connected": 1,
                "tray_list": [
                  {"tray_id": 0, "filament_type": "PLA", "filament_name": "PLA", "filament_color": "#2850DF", "status": 1},
                  {"tray_id": 1, "filament_type": "PLA", "filament_name": "PLA Basic", "filament_color": "#FFFFFF", "status": 1},
                  {"tray_id": 2, "filament_type": "PLA", "filament_name": "PLA Silk", "filament_color": "#F32FF8", "status": 1},
                  {"tray_id": 3, "filament_type": "PETG", "filament_name": "PETG Black", "filament_color": "#000000", "status": 2}
                ]
              }
            ]
        """.trimIndent()

        val data = JSONObject()
            .put(
                "canvas_info",
                org.json.JSONArray()
                    .put(JSONObject().put("reportLinkKey", "active_canvas_id").put("reportValue", "0"))
                    .put(JSONObject().put("reportLinkKey", "active_tray_id").put("reportValue", "3"))
                    .put(JSONObject().put("reportLinkKey", "canvas_list").put("reportValue", canvasListJson)),
            )

        val info = ElegooCloudClient.parseFilament(data)
        assertNotNull(info)
        assertTrue(info!!.present)
        assertEquals(4, info.trays.size)
        assertEquals(listOf(0, 1, 2, 3), info.trays.map { it.trayId })
        assertEquals("PETG", info.name)
        assertEquals("#000000", info.colorHex)
    }

    @Test
    fun cloudParseFilamentSingleLoadedStatus2TrayWithEmptySlots() {
        val canvasListJson = """
            [
              {
                "canvas_id": 0,
                "connected": 1,
                "tray_list": [
                  {"tray_id": 0, "filament_type": "", "filament_name": "", "filament_color": "", "status": 0},
                  {"tray_id": 1, "filament_type": "PLA", "filament_name": "PLA Red", "filament_color": "#E53935", "status": 2},
                  {"tray_id": 2, "filament_type": "", "filament_name": "", "filament_color": "", "status": 0},
                  {"tray_id": 3, "filament_type": "", "filament_name": "", "filament_color": "", "status": 0}
                ]
              }
            ]
        """.trimIndent()

        val data = JSONObject()
            .put(
                "canvas_info",
                org.json.JSONArray()
                    .put(JSONObject().put("reportLinkKey", "canvas_list").put("reportValue", canvasListJson)),
            )

        val info = ElegooCloudClient.parseFilament(data)
        assertNotNull(info)
        assertEquals(1, info!!.trays.size)
        assertEquals(1, info.trays[0].trayId)
        assertEquals("PLA", info.name)
        assertEquals("#E53935", info.colorHex)
    }

    @Test
    fun cloudParseFilamentPrefersCanvasOverMonoAndHandlesStatus2Mono() {
        val canvasListJson = """
            [
              {
                "canvas_id": 0,
                "connected": 1,
                "tray_list": [
                  {"tray_id": 0, "filament_type": "PLA", "filament_name": "PLA", "filament_color": "#FFFFFF", "status": 1},
                  {"tray_id": 1, "filament_type": "ABS", "filament_name": "ABS", "filament_color": "#111111", "status": 2}
                ]
              }
            ]
        """.trimIndent()
        val monoArr = org.json.JSONArray()
            .put(JSONObject().put("reportLinkKey", "status").put("reportValue", "1"))
            .put(JSONObject().put("reportLinkKey", "filament_type").put("reportValue", "TPU"))
            .put(JSONObject().put("reportLinkKey", "filament_color").put("reportValue", "#00FF00"))

        val withBoth = JSONObject()
            .put("mono_filament_info", monoArr)
            .put(
                "canvas_info",
                org.json.JSONArray()
                    .put(JSONObject().put("reportLinkKey", "active_tray_id").put("reportValue", "1"))
                    .put(JSONObject().put("reportLinkKey", "canvas_list").put("reportValue", canvasListJson)),
            )

        val canvasInfo = ElegooCloudClient.parseFilament(withBoth)
        assertNotNull(canvasInfo)
        assertEquals(2, canvasInfo!!.trays.size)
        assertEquals("ABS", canvasInfo.name)

        // When canvas is disconnected, fall back to mono_filament_info even when mono status is 2.
        val monoStatus2 = JSONObject()
            .put(
                "mono_filament_info",
                org.json.JSONArray()
                    .put(JSONObject().put("reportLinkKey", "status").put("reportValue", "2"))
                    .put(JSONObject().put("reportLinkKey", "filament_type").put("reportValue", "PETG"))
                    .put(JSONObject().put("reportLinkKey", "filament_color").put("reportValue", "00AAFF")),
            )
            .put(
                "canvas_info",
                org.json.JSONArray()
                    .put(
                        JSONObject()
                            .put("reportLinkKey", "canvas_list")
                            .put("reportValue", """[{"canvas_id":0,"connected":0,"tray_list":[]}]"""),
                    ),
            )
        val monoInfo = ElegooCloudClient.parseFilament(monoStatus2)
        assertNotNull(monoInfo)
        assertTrue(monoInfo!!.present)
        assertEquals("PETG", monoInfo.name)
        assertEquals("#00AAFF", monoInfo.colorHex)
    }

    @Test
    fun cloudParseFilamentSelectsMultiCanvasActiveTray() {
        val canvasListJson = """
            [
              {
                "canvas_id": 0,
                "connected": 1,
                "tray_list": [
                  {"tray_id": 0, "filament_type": "PLA", "filament_name": "White", "filament_color": "#FFFFFF", "status": 1}
                ]
              },
              {
                "canvas_id": 1,
                "connected": 1,
                "tray_list": [
                  {"tray_id": 0, "filament_type": "PETG", "filament_name": "Blue", "filament_color": "#0000FF", "status": 2}
                ]
              }
            ]
        """.trimIndent()
        val data = JSONObject()
            .put(
                "canvas_info",
                org.json.JSONArray()
                    .put(JSONObject().put("reportLinkKey", "active_canvas_id").put("reportValue", "1"))
                    .put(JSONObject().put("reportLinkKey", "active_tray_id").put("reportValue", "0"))
                    .put(JSONObject().put("reportLinkKey", "canvas_list").put("reportValue", canvasListJson)),
            )

        val info = ElegooCloudClient.parseFilament(data)
        assertNotNull(info)
        assertEquals(2, info!!.trays.size)
        assertEquals("PETG", info.name)
        assertEquals("#0000FF", info.colorHex)
    }

    @Test
    fun cloudMqttNeverWipesCanvasTraysAndIgnoresLevelField() {
        val mqtt = MqttManager()
        // Non-filament "level" key must not create a phantom FilamentInfo.
        assertNull(mqtt.extractFilament(JSONObject("""{"deviceCode":"SN1","data":{"level":1}}""")))

        val existing = FilamentInfo(
            present = true,
            name = "PLA",
            colorHex = "#FFFFFF",
            trays = listOf(
                LoadedTray(0, "White", "PLA", "#FFFFFF", 0),
                LoadedTray(1, "Black", "PLA", "#000000", 0),
                LoadedTray(2, "Red", "PETG", "#FF0000", 0),
                LoadedTray(3, "Blue", "PLA", "#0000FF", 0),
            ),
        )
        val traylessUpdate = FilamentInfo(present = true, name = "PLA", colorHex = "#000000", remaining = 75)
        val merged = MqttManager.mergeFilamentUpdate(existing, traylessUpdate)
        assertEquals(4, merged.trays.size)
        assertEquals(75, merged.remaining)

        // Full Canvas payload in cloud MQTT replaces trays with the fresh list including status == 2.
        val canvasPush = JSONObject(
            """
            {
              "deviceCode": "SN1",
              "result": {
                "canvas_info": {
                  "active_canvas_id": 0,
                  "active_tray_id": 2,
                  "canvas_list": [{
                    "canvas_id": 0,
                    "connected": 1,
                    "tray_list": [
                      {"tray_id": 0, "filament_type": "PLA", "filament_color": "#FFFFFF", "status": 1},
                      {"tray_id": 2, "filament_type": "PETG", "filament_color": "#FF0000", "status": 2}
                    ]
                  }]
                }
              }
            }
            """.trimIndent(),
        )
        val extracted = mqtt.extractFilament(canvasPush)
        assertNotNull(extracted)
        assertEquals(2, extracted!!.trays.size)
        assertEquals("PETG", extracted.name)
        assertEquals(2, MqttManager.mergeFilamentUpdate(existing, extracted).trays.size)
    }

    @Test
    fun lanCc2AndCc1RecognizeStatus2ActiveTrayAndSkipDisconnectedCanvas() {
        val cc2Payload = """
            {
              "id": 2005,
              "result": {
                "canvas_info": {
                  "canvas_list": [{
                    "canvas_id": 0,
                    "connected": 1,
                    "tray_list": [
                      {"tray_id": 0, "filament_type": "PLA", "filament_color": "#FFFFFF", "status": 1},
                      {"tray_id": 1, "filament_type": "PLA", "filament_color": "#FF0000", "status": 1},
                      {"tray_id": 2, "filament_type": "PETG", "filament_color": "#00FF00", "status": 2},
                      {"tray_id": 3, "filament_type": "ABS", "filament_color": "#0000FF", "status": 1}
                    ]
                  }]
                }
              }
            }
        """.trimIndent()
        val cc2Info = LanPrintManager.parseLanFilamentMessage(cc2Payload)
        assertNotNull(cc2Info)
        assertEquals(4, cc2Info!!.trays.size)
        assertEquals("PETG", cc2Info.name)
        assertEquals("#00FF00", cc2Info.colorHex)

        // Disconnected Canvas falls back to mono_filament_info even if stale tray strings remain.
        val disconnectedPayload = """
            {
              "result": {
                "canvas_info": {
                  "canvas_list": [{
                    "canvas_id": 0,
                    "connected": 0,
                    "tray_list": [
                      {"tray_id": 0, "filament_type": "PLA", "filament_color": "#FFFFFF", "status": 1}
                    ]
                  }]
                },
                "mono_filament_info": {
                  "filament_type": "TPU",
                  "filament_color": "#333333",
                  "status": 1
                }
              }
            }
        """.trimIndent()
        val monoFallback = LanPrintManager.parseLanFilamentMessage(disconnectedPayload)
        assertNotNull(monoFallback)
        assertEquals("TPU", monoFallback!!.name)
        assertEquals(1, monoFallback.trays.size)

        // CC1 Cmd 324 with status == 2 tray and no active_tray_id picks status == 2 over status == 1.
        val cc1Payload = JSONObject(
            """
            {
              "Data": {
                "Ack": 0,
                "canvas_list": [{
                  "canvas_id": 0,
                  "connected": 1,
                  "tray_list": [
                    {"tray_id": 0, "filament_type": "PLA", "filament_name": "White PLA", "filament_color": "#FFFFFF", "status": 1},
                    {"tray_id": 1, "filament_type": "PETG", "filament_name": "Black PETG", "filament_color": "#000000", "status": 2}
                  ]
                }]
              }
            }
            """.trimIndent(),
        )
        val cc1Info = LanPrintMonitorCC1.parseCanvasPayload(cc1Payload)
        assertNotNull(cc1Info)
        assertTrue(cc1Info!!.present)
        assertEquals(2, cc1Info.trays.size)
        assertEquals("Black PETG", cc1Info.name)
    }

    @Test
    fun materialPresetMatchingNeverDropsVariantOrCustomTrayTypes() {
        val compatible = listOf(
            "Elegoo PLA @Centauri Carbon 2",
            "Elegoo PETG @Centauri Carbon 2",
            "Elegoo ABS @Centauri Carbon 2",
        )
        assertEquals("Elegoo PLA @Centauri Carbon 2", MultiColourMapping.matchPreset(compatible, "", "PLA+"))
        assertEquals("Elegoo PLA @Centauri Carbon 2", MultiColourMapping.matchPreset(compatible, "", "PLA Silk"))
        assertEquals("Elegoo PETG @Centauri Carbon 2", MultiColourMapping.matchPreset(compatible, "", "PETG PRO"))
        assertEquals("Elegoo PLA @Centauri Carbon 2", MultiColourMapping.matchPreset(compatible, "", "PAHT-CF"))
    }
}
