package world.yemyat.slicepilot

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Slices through the real engine for native crashes seen in production. A regression here
 * kills the instrumentation process (SIGSEGV/SIGABRT), not just a failed assertion.
 */
@RunWith(AndroidJUnit4::class)
class NativeSliceRegressionInstrumentedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun loadEngine() {
        assertTrue(NativeLib.init(context))
    }

    /** Crashlytics 7bdbf7ce: WipeTower2::prime read tools[-1] when the tower primes one filament. */
    @Test
    fun singleFilamentSmoothTimelapseBuildsPrimeTower() {
        val gcode = slice(writeCubeStl("single_timelapse.stl", ascii = false), "timelapse_type = 1\nenable_prime_tower = 1\n")
        assertTrue("prime tower expected in G-code", gcode.contains("CP PRIMING START") || gcode.contains("WIPE_TOWER"))
    }

    /** Crashlytics 733af215: stl_open aborted in freopen() on the ASCII-STL path. */
    @Test
    fun asciiStlSlices() {
        repeat(3) { slice(writeCubeStl("ascii_cube_$it.stl", ascii = true), "") }
    }

    /** The preview plans its level of detail from this count; the engine's extra speed vertices tripled it. */
    @Test
    fun previewSegmentCountMatchesTheMovesInTheGcode() {
        val gcode = slice(writeCubeStl("preview_count.stl", ascii = false), "")
        val counted = Regex("; slicepilot_preview_segments: (\\d+)").find(gcode)!!.groupValues[1].toInt()
        val moves = Regex("^G1 X\\S+ Y\\S+ E\\.?\\d", RegexOption.MULTILINE).findAll(gcode).count()
        assertEquals(moves.toDouble(), counted.toDouble(), moves * 0.02)
    }

    private fun slice(model: File, overrides: String): String {
        val out = File(context.cacheDir, model.nameWithoutExtension + ".gcode")
        try {
            val ok =
                NativeLib.nativeSliceWithOverrides(
                    model.absolutePath,
                    PRINTER,
                    arrayOf(FILAMENT),
                    PROCESS,
                    overrides,
                    false,
                    out.absolutePath,
                    object : NativeLib.SliceCallback {
                        override fun onProgress(step: Int, text: String, percent: Int) = Unit
                    },
                )
            assertTrue("launch failed: ${NativeLib.nativeGetError()}", ok)
            while (NativeLib.nativeIsRunning()) Thread.sleep(100)
            assertEquals("", NativeLib.nativeGetError())
            assertTrue("no G-code written", out.length() > 0)
            return out.readText()
        } finally {
            model.delete()
            out.delete()
        }
    }

    private fun writeCubeStl(name: String, ascii: Boolean): File {
        val v = listOf(
            floatArrayOf(0f, 0f, 0f), floatArrayOf(20f, 0f, 0f), floatArrayOf(20f, 20f, 0f), floatArrayOf(0f, 20f, 0f),
            floatArrayOf(0f, 0f, 20f), floatArrayOf(20f, 0f, 20f), floatArrayOf(20f, 20f, 20f), floatArrayOf(0f, 20f, 20f),
        )
        val t = listOf(0 to 2 to 1, 0 to 3 to 2, 4 to 5 to 6, 4 to 6 to 7, 0 to 1 to 5, 0 to 5 to 4,
            1 to 2 to 6, 1 to 6 to 5, 2 to 3 to 7, 2 to 7 to 6, 3 to 0 to 4, 3 to 4 to 7)
            .map { (ab, c) -> intArrayOf(ab.first, ab.second, c) }
        val file = File(context.cacheDir, name)
        if (ascii) {
            file.writeText(buildString {
                appendLine("solid cube")
                for (tri in t) {
                    appendLine("  facet normal 0 0 0\n    outer loop")
                    for (i in tri) appendLine("      vertex ${v[i][0]} ${v[i][1]} ${v[i][2]}")
                    appendLine("    endloop\n  endfacet")
                }
                appendLine("endsolid cube")
            })
        } else {
            val buf = java.nio.ByteBuffer.allocate(84 + 50 * t.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            buf.put(ByteArray(80)).putInt(t.size)
            for (tri in t) {
                repeat(3) { buf.putFloat(0f) }
                for (i in tri) v[i].forEach { buf.putFloat(it) }
                buf.putShort(0)
            }
            file.writeBytes(buf.array())
        }
        return file
    }

    private companion object {
        const val PRINTER = "Elegoo Centauri Carbon 2 0.4 nozzle"
        const val FILAMENT = "Generic PLA @Elegoo Centauri"
        const val PROCESS = "0.20mm Standard @Elegoo CC2 0.4 nozzle"
    }
}
