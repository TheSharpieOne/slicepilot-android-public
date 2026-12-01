package world.yemyat.slicepilot.cloud

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import world.yemyat.slicepilot.PrintForegroundService
import world.yemyat.slicepilot.PrintNotificationTracker

class BedLevelingTest {
    @Test
    fun cc2StartPrintConfigSetsPrinterCheckAndBedlevelForce() {
        val slots = listOf(PrintSlot(t = 0, canvasId = 0, trayId = 2))

        val off = CloudPrintManager.buildCc2StartPrintConfig(slots, bedLeveling = false)
        assertFalse(off.getBoolean("printer_check"))
        assertFalse(off.getBoolean("bedlevel_force"))
        assertEquals("A", off.getString("print_layout"))
        assertEquals(1, off.getJSONArray("slot_map").length())

        val on = CloudPrintManager.buildCc2StartPrintConfig(slots, bedLeveling = true)
        assertTrue(on.getBoolean("printer_check"))
        assertTrue(on.getBoolean("bedlevel_force"))
        assertFalse(on.getBoolean("delay_video"))
        assertEquals(1, on.getJSONArray("slot_map").length())
    }

    @Test
    fun cc1StartPrintParamsSetsCalibrationSwitch() {
        val slots = listOf(PrintSlot(t = 0, canvasId = 0, trayId = 0))

        val off = LanPrintManager.buildCc1StartPrintParams("benchy.gcode", slots, bedLeveling = false)
        assertEquals(0, off.getInt("Calibration_switch"))
        assertEquals("/local/benchy.gcode", off.getString("Filename"))

        val on = LanPrintManager.buildCc1StartPrintParams("benchy.gcode", slots, bedLeveling = true)
        assertEquals(1, on.getInt("Calibration_switch"))
    }

    @Test
    fun cc2MonitorTracksPrePrintAndStandaloneBedLeveling() {
        // Pre-print leveling during an active job (machine=2, sub=2901)
        val prePrintLeveling =
            LanPrintMonitor.mergePrintStatus(
                PrintStatus(),
                JSONObject()
                    .put("print_status", JSONObject().put("state", "printing").put("filename", "benchy.gcode"))
                    .put("machine_status", JSONObject().put("status", 2).put("sub_status", 2901)),
            )
        assertEquals(PrintJobState.PRINTING, prePrintLeveling.state)
        assertTrue(prePrintLeveling.isLeveling)

        // Leveling finishes and printing resumes (sub=2902)
        val levelingDone =
            LanPrintMonitor.mergePrintStatus(
                prePrintLeveling,
                JSONObject()
                    .put("machine_status", JSONObject().put("status", 2).put("sub_status", 2902)),
            )
        assertEquals(PrintJobState.PRINTING, levelingDone.state)
        assertFalse(levelingDone.isLeveling)

        // Standalone leveling from touchscreen (machine=5, sub=2901)
        val standalone =
            LanPrintMonitor.mergePrintStatus(
                PrintStatus(state = PrintJobState.IDLE),
                JSONObject()
                    .put("machine_status", JSONObject().put("status", 5).put("sub_status", 2901)),
            )
        assertEquals(PrintJobState.IDLE, standalone.state)
        assertTrue(standalone.isLeveling)

        // Back to idle (machine=1)
        val backIdle =
            LanPrintMonitor.mergePrintStatus(
                standalone,
                JSONObject().put("machine_status", JSONObject().put("status", 1)),
            )
        assertEquals(PrintJobState.IDLE, backIdle.state)
        assertFalse(backIdle.isLeveling)
    }

    @Test
    fun cc1MonitorTracksPrintAndStandaloneBedLeveling() {
        val leveling =
            LanPrintMonitorCC1.mapCc1Status(
                PrintStatus(),
                JSONObject().put("PrintInfo", JSONObject().put("Status", 15).put("Filename", "cube.gcode")),
            )
        assertEquals(PrintJobState.PRINTING, leveling.state)
        assertTrue(leveling.isLeveling)

        val done =
            LanPrintMonitorCC1.mapCc1Status(
                leveling,
                JSONObject().put("PrintInfo", JSONObject().put("Status", 19)),
            )
        assertEquals(PrintJobState.PRINTING, done.state)
        assertFalse(done.isLeveling)

        val standalone =
            LanPrintMonitorCC1.mapCc1Status(
                PrintStatus(state = PrintJobState.IDLE),
                JSONObject().put("CurrentStatus", JSONArray().put(5)),
            )
        assertTrue(standalone.isLeveling)

        val cleared =
            LanPrintMonitorCC1.mapCc1Status(
                standalone,
                JSONObject().put("CurrentStatus", JSONArray().put(0)),
            )
        assertFalse(cleared.isLeveling)
    }

    @Test
    fun moonrakerDiscoversBedMeshCapability() {
        val withMesh = LanPrintMonitorMoonraker.discoverHardwareMapping(listOf("extruder", "heater_bed", "bed_mesh"))
        assertTrue(withMesh.hasBedMesh)

        val withoutMesh = LanPrintMonitorMoonraker.discoverHardwareMapping(listOf("extruder", "heater_bed"))
        assertFalse(withoutMesh.hasBedMesh)
    }

    @Test
    fun printNotificationFormatsAndUpdatesOnLevelingTransition() {
        assertEquals(
            "Leveling bed…",
            PrintForegroundService.formatBody(PrintJobState.PRINTING.name, 0, 0, 100, -1, isLeveling = true),
        )
        assertTrue(
            PrintForegroundService
                .formatBody(PrintJobState.PRINTING.name, 10, 10, 100, 300, isLeveling = false)
                .startsWith("Printing 10%"),
        )

        val tracker = PrintNotificationTracker()
        tracker.begin(justStarted = true, nowMs = 0L)
        val s1 = PrintStatus(state = PrintJobState.PRINTING, isLeveling = true, live = true)
        assertEquals(PrintNotificationTracker.Action.Update, tracker.onStatus("CC2", s1, 1000L))
        // Transitioning from leveling -> printing must emit a fresh Update even if progress/layer are still 0
        val s2 = s1.copy(isLeveling = false)
        assertEquals(PrintNotificationTracker.Action.Update, tracker.onStatus("CC2", s2, 2000L))
    }
}
