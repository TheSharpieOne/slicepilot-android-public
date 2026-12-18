package world.yemyat.slicepilot

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Bambu Lab machine profiles keep their G-code in `include`d template presets. Before the engine
 * resolved `include` (and before the templates were bundled) every Bambu printer sliced with the
 * generic `fdm_machine_common` start G-code (`M109 S205`, empty `change_filament_gcode`). This
 * slices a cube through the real engine for each supported Bambu printer and checks the output
 * carries that printer's own start G-code. Since the OrcaSlicer 2.5.4 engine every bundled Bambu
 * model slices, including the nozzle-changer generation (H2D/H2D Pro/H2C/H2S/P2S/X2D/A2L).
 */
@RunWith(AndroidJUnit4::class)
class BambuProfileGcodeInstrumentedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun loadEngine() {
        assertTrue(NativeLib.init(context))
    }

    @Test
    fun supportedBambuPrintersSliceWithTheirOwnStartAndFilamentChangeGcode() {
        val cases =
            listOf(
                Case("Bambu Lab P1S 0.4 nozzle", "Bambu PLA Basic @BBL P1S 0.4 nozzle", "0.20mm Standard @BBL X1C", ";===== machine: P1S"),
                Case("Bambu Lab P1P 0.4 nozzle", "Bambu PLA Basic @BBL P1P", "0.20mm Standard @BBL P1P", ";===== machine: P1P"),
                Case("Bambu Lab X1 Carbon 0.4 nozzle", "Bambu PLA Basic @BBL X1C", "0.20mm Standard @BBL X1C", ";===== machine: X1"),
                Case("Bambu Lab X1E 0.4 nozzle", "Bambu PLA Basic @BBL X1C", "0.20mm Standard @BBL X1C", ";===== machine: X1E"),
                Case("Bambu Lab A1 0.4 nozzle", "Bambu PLA Basic @BBL A1", "0.20mm Standard @BBL A1", ";===== machine: A1 ="),
                Case("Bambu Lab A1 mini 0.4 nozzle", "Bambu PLA Basic @BBL A1M", "0.20mm Standard @BBL A1M", ";===== machine: A1 mini"),
                Case("Bambu Lab X1 0.4 nozzle", "Bambu PLA Basic @BBL X1", "0.20mm Standard @BBL X1C", ";===== machine: X1-0.4"),
                Case("Bambu Lab H2D 0.4 nozzle", "Bambu PLA Basic @BBL H2D", "0.20mm Standard @BBL H2D", ";===== machine: H2D"),
                Case("Bambu Lab H2D Pro 0.4 nozzle", "Bambu PLA Basic @BBL H2DP", "0.20mm Standard @BBL H2DP", ";===== machine: H2D Pro"),
                Case("Bambu Lab H2C 0.4 nozzle", "Bambu PLA Basic @BBL H2C", "0.20mm Standard @BBL H2C", ";===== machine: H2C"),
                Case("Bambu Lab H2S 0.4 nozzle", "Bambu PLA Basic @BBL H2S", "0.20mm Standard @BBL H2S", ";===== machine: H2S"),
                Case("Bambu Lab P2S 0.4 nozzle", "Bambu PLA Basic @BBL P2S", "0.20mm Standard @BBL P2S", ";======== P2S start gcode"),
                Case("Bambu Lab X2D 0.4 nozzle", "Bambu PLA Basic @BBL X2D 0.4 nozzle", "0.20mm Standard @BBL X2D", ";======== X2D start gcode"),
                Case("Bambu Lab A2L 0.4 nozzle", "Bambu PLA Basic @BBL A2L 0.4 nozzle", "0.20mm Standard @BBL A2L", ";======== A2L start gcode"),
            )
        for (c in cases) {
            val gcode = slice(c)
            assertTrue("${c.printer}: own start G-code missing", gcode.contains(c.startMarker))
            assertFalse("${c.printer}: still on the generic start G-code", gcode.contains("M109 S205;"))
            val change = Regex("""^; change_filament_gcode = (.*)$""", RegexOption.MULTILINE).find(gcode)?.groupValues?.get(1)
            assertTrue("${c.printer}: change_filament_gcode empty (AMS swaps would be skipped)", !change.isNullOrBlank() && change.contains("M620"))
            assertTrue("${c.printer}: not on the Bambu G-code path", gcode.contains("\n; FEATURE: "))
            if (c.printer.startsWith("Bambu Lab H2D")) {
                // Bambu firmware treats an explicit hotend index as a Filament Track Switch request and
                // rejects the job on an H2D without one; the BBL path emits -1 (OrcaSlicer ee26e9417).
                // H2D Pro templates write a bare T[next_filament_id] with no hotend field at all.
                if (!c.printer.startsWith("Bambu Lab H2D Pro")) {
                    assertTrue("${c.printer}: hotend index should be -1 on the Bambu path", Regex("""(?m)^T0 H-1\b""").containsMatchIn(gcode))
                }
                assertFalse("${c.printer}: explicit hotend index would be rejected", Regex("""(?m)^T\d+ H\d""").containsMatchIn(gcode))
            }
        }
    }

    private data class Case(val printer: String, val filament: String, val process: String, val startMarker: String)

    private object NoProgress : NativeLib.SliceCallback {
        override fun onProgress(step: Int, text: String, percent: Int) = Unit
    }

    private fun slice(c: Case): String {
        val model = writeCubeStl("bambu_cube.stl")
        val out = File(context.cacheDir, "bambu_cube.gcode")
        try {
            val ok = NativeLib.nativeSliceWithOverrides(
                model.absolutePath, c.printer, arrayOf(c.filament), c.process, "", false, out.absolutePath, NoProgress,
            )
            assertTrue("${c.printer}: launch failed: ${NativeLib.nativeGetError()}", ok)
            while (NativeLib.nativeIsRunning()) Thread.sleep(100)
            assertEquals("${c.printer}: slice error", "", NativeLib.nativeGetError())
            assertTrue("${c.printer}: no G-code written", out.length() > 0)
            return out.readText()
        } finally {
            model.delete()
            out.delete()
        }
    }

    private fun writeCubeStl(name: String): File {
        val v = listOf(
            floatArrayOf(100f, 100f, 0f), floatArrayOf(120f, 100f, 0f), floatArrayOf(120f, 120f, 0f), floatArrayOf(100f, 120f, 0f),
            floatArrayOf(100f, 100f, 20f), floatArrayOf(120f, 100f, 20f), floatArrayOf(120f, 120f, 20f), floatArrayOf(100f, 120f, 20f),
        )
        val t = listOf(
            intArrayOf(0, 2, 1), intArrayOf(0, 3, 2), intArrayOf(4, 5, 6), intArrayOf(4, 6, 7), intArrayOf(0, 1, 5), intArrayOf(0, 5, 4),
            intArrayOf(1, 2, 6), intArrayOf(1, 6, 5), intArrayOf(2, 3, 7), intArrayOf(2, 7, 6), intArrayOf(3, 0, 4), intArrayOf(3, 4, 7),
        )
        val buf = java.nio.ByteBuffer.allocate(84 + 50 * t.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        buf.put(ByteArray(80)).putInt(t.size)
        for (tri in t) {
            repeat(3) { buf.putFloat(0f) }
            for (i in tri) v[i].forEach { buf.putFloat(it) }
            buf.putShort(0)
        }
        return File(context.cacheDir, name).apply { writeBytes(buf.array()) }
    }
}
