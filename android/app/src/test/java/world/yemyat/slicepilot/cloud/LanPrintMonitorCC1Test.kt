package world.yemyat.slicepilot.cloud

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException

class LanPrintMonitorCC1Test {
    @Test
    fun printerOffOrAsleepCountsAsUnreachable() {
        assertTrue(LanPrintMonitorCC1.isUnreachable(null)) // connect timed out with no callback
        assertTrue(LanPrintMonitorCC1.isUnreachable(ConnectException("failed to connect to /192.168.1.20 (port 3030)")))
        assertTrue(LanPrintMonitorCC1.isUnreachable(NoRouteToHostException("No route to host")))
        assertTrue(LanPrintMonitorCC1.isUnreachable(SocketTimeoutException("connect timed out")))
        assertTrue(LanPrintMonitorCC1.isUnreachable(SocketException("Network is unreachable")))
    }

    @Test
    fun protocolProblemsStillReportAsErrors() {
        assertFalse(LanPrintMonitorCC1.isUnreachable(ProtocolException("Expected HTTP 101 response but was '404 Not Found'")))
        assertFalse(LanPrintMonitorCC1.isUnreachable(EOFException()))
        assertFalse(LanPrintMonitorCC1.isUnreachable(IOException("unexpected end of stream")))
        assertFalse(LanPrintMonitorCC1.isUnreachable(SocketException("Connection reset")))
    }

    @Test
    fun extractStatusSupportsRealTopLevelAndWrappedShapes() {
        // Real CC1 stock & OpenCentauri patched wire frame: top-level "Status" (no "Data" wrapper).
        val realFrame = JSONObject(
            """
            {
              "Status": {
                "CurrentStatus": [1],
                "TempOfHotbed": 54.8,
                "TempOfNozzle": 219.9,
                "TempOfBox": 35.7,
                "TempTargetHotbed": 55,
                "TempTargetNozzle": 220,
                "CurrentFanSpeed": { "ModeFan": 80, "AuxiliaryFan": 50, "BoxFan": 100 },
                "LightStatus": { "SecondLight": 1 },
                "PrintInfo": {
                  "Status": 13,
                  "CurrentLayer": 42,
                  "TotalLayer": 200,
                  "CurrentTicks": 600,
                  "TotalTicks": 3000,
                  "Filename": "benchy.gcode",
                  "PrintSpeedPct": 100,
                  "Progress": 20
                }
              },
              "MainboardID": "045c14910147017000002c0000000000",
              "TimeStamp": 1745315902,
              "Topic": "sdcp/status/045c14910147017000002c0000000000"
            }
            """.trimIndent(),
        )
        val statusObj = LanPrintMonitorCC1.extractStatusObject(realFrame)
        assertNotNull(statusObj)
        val parsed = LanPrintMonitorCC1.mapCc1Status(PrintStatus(), statusObj!!)
        assertTrue(parsed.live)
        assertEquals(PrintJobState.PRINTING, parsed.state)
        assertEquals(219.9f, parsed.nozzleTemp, 0.1f)
        assertEquals(220f, parsed.nozzleTarget, 0.1f)
        assertEquals(54.8f, parsed.bedTemp, 0.1f)
        assertEquals(55f, parsed.bedTarget, 0.1f)
        assertEquals(35.7f, parsed.chamberTemp, 0.1f)
        assertEquals(80 * 255 / 100, parsed.partFanSpeed)
        assertEquals(true, parsed.lightOn)
        assertEquals("benchy.gcode", parsed.filename)
        assertEquals(42, parsed.currentLayer)
        assertEquals(200, parsed.totalLayer)
        assertEquals(20, parsed.progress)

        // Legacy Data.Status wrapper still parses.
        val wrapped = JSONObject("""{"Topic":"sdcp/status/abc","Data":{"Status":{"TempOfNozzle":195.0,"CurrenStatus":[5]}}}""")
        val wrappedStatus = LanPrintMonitorCC1.extractStatusObject(wrapped)
        assertNotNull(wrappedStatus)
        val parsedWrapped = LanPrintMonitorCC1.mapCc1Status(PrintStatus(), wrappedStatus!!)
        assertEquals(195f, parsedWrapped.nozzleTemp, 0.1f)
        assertTrue(parsedWrapped.isLeveling)
    }

    @Test
    fun extractAttributesSupportsTopLevelAndCanvasFirmwareGate() {
        val realAttrs = JSONObject(
            """
            {
              "Attributes": {
                "Name": "Centauri Carbon",
                "FirmwareVersion": "V1.4.49",
                "MainboardID": "045c1491"
              },
              "Topic": "sdcp/attributes/045c1491"
            }
            """.trimIndent(),
        )
        val attrs = LanPrintMonitorCC1.extractAttributesObject(realAttrs)
        assertNotNull(attrs)
        val fw = attrs!!.optString("FirmwareVersion")
        assertEquals("V1.4.49", fw)
        assertTrue(LanPrintMonitorCC1.supportsCanvasFirmware(fw))
        assertFalse(LanPrintMonitorCC1.supportsCanvasFirmware("V1.1.40"))
        assertFalse(LanPrintMonitorCC1.supportsCanvasFirmware("V0.3.0-o"))
        assertTrue(LanPrintMonitorCC1.supportsCanvasFirmware("V1.4.46"))

        val wrappedAttrs = JSONObject("""{"Topic":"sdcp/attributes/abc","Data":{"Attributes":{"FirmwareVersion":"V1.1.46"}}}""")
        assertEquals("V1.1.46", LanPrintMonitorCC1.extractAttributesObject(wrappedAttrs)?.optString("FirmwareVersion"))
    }
}
