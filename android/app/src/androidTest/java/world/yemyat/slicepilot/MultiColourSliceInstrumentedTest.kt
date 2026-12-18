package world.yemyat.slicepilot

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Slices one single-colour and one two-colour model on an Elegoo, a Bambu AMS and a Bambu
 * dual-nozzle printer, checking each two-colour slice really changes tool. The G-code is kept in
 * the app's external files dir (`adb pull /sdcard/Android/data/world.yemyat.slicepilot/files/slice-dumps`)
 * so two builds of the engine can be diffed on identical input.
 */
@RunWith(AndroidJUnit4::class)
class MultiColourSliceInstrumentedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dumpDir by lazy { File(context.getExternalFilesDir(null), "slice-dumps").apply { mkdirs() } }

    @Before
    fun loadEngine() {
        assertTrue(NativeLib.init(context))
    }

    @Test
    fun singleAndTwoColourSlicesChangeToolWhereExpected() {
        val cases =
            listOf(
                Case("cc2_cube", "Elegoo Centauri Carbon 2 0.4 nozzle", List(1) { CC2_PLA }, "0.20mm Standard @Elegoo CC2 0.4 nozzle", twoColour = false, overrides = CC2_PLATE),
                Case("cc2_two", "Elegoo Centauri Carbon 2 0.4 nozzle", List(2) { CC2_PLA }, "0.20mm Standard @Elegoo CC2 0.4 nozzle", twoColour = true, overrides = CC2_PLATE),
                // Rectangular tower: Orca 2.5 squares rib towers, so this pins the purge logic itself.
                Case("cc2_two_rect", "Elegoo Centauri Carbon 2 0.4 nozzle", List(2) { CC2_PLA }, "0.20mm Standard @Elegoo CC2 0.4 nozzle", twoColour = true, overrides = "$CC2_PLATE\nwipe_tower_wall_type=rectangle"),
                Case("x1c_two", "Bambu Lab X1 Carbon 0.4 nozzle", List(2) { "Bambu PLA Basic @BBL X1C" }, "0.20mm Standard @BBL X1C", twoColour = true),
                Case("h2d_two", "Bambu Lab H2D 0.4 nozzle", List(2) { "Bambu PLA Basic @BBL H2D" }, "0.20mm Standard @BBL H2D", twoColour = true),
                Case("h2c_two", "Bambu Lab H2C 0.4 nozzle", List(2) { "Bambu PLA Basic @BBL H2C" }, "0.20mm Standard @BBL H2C", twoColour = true),
                Case("a2l_two", "Bambu Lab A2L 0.4 nozzle", List(2) { "Bambu PLA Basic @BBL A2L 0.4 nozzle" }, "0.20mm Standard @BBL A2L", twoColour = true),
            )
        val failures = mutableListOf<String>()
        for (c in cases) {
            val gcode = slice(c) ?: continue
            if (c.twoColour && !Regex("""(?m)^T1\b""").containsMatchIn(gcode)) failures += "${c.name}: no tool change to T1"
            // Bambu printers must slice on the Bambu path (Print::is_BBL_printer): Bambu Studio's
            // "; FEATURE:" markers and its own wipe tower, not the generic ";TYPE:" output.
            if (c.printer.startsWith("Bambu Lab") && !gcode.contains("\n; FEATURE: ")) failures += "${c.name}: not sliced as a Bambu printer"
        }
        if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
    }

    private data class Case(val name: String, val printer: String, val filaments: List<String>, val process: String, val twoColour: Boolean, val overrides: String = "")

    private object NoProgress : NativeLib.SliceCallback {
        override fun onProgress(step: Int, text: String, percent: Int) = Unit
    }

    /** G-code, or null when the engine refuses the printer outright (older engine builds). */
    private fun slice(c: Case): String? {
        val model = if (c.twoColour) writeTwoCubes3mf("${c.name}.3mf") else writeCubeStl("${c.name}.stl")
        val out = File(dumpDir, "${c.name}.gcode")
        File(dumpDir, "${c.name}.err").delete()
        try {
            val ok = NativeLib.nativeSliceWithOverrides(
                model.absolutePath, c.printer, c.filaments.toTypedArray(), c.process, c.overrides, c.twoColour, out.absolutePath, NoProgress,
            )
            if (!ok && NativeLib.nativeGetError().contains("can't be sliced in SlicePilot yet")) {
                File(dumpDir, "${c.name}.err").writeText(NativeLib.nativeGetError())
                return null
            }
            assertTrue("${c.name}: launch failed: ${NativeLib.nativeGetError()}", ok)
            while (NativeLib.nativeIsRunning()) Thread.sleep(100)
            val err = NativeLib.nativeGetError()
            if (err.isNotEmpty()) File(dumpDir, "${c.name}.err").writeText(err)
            assertTrue("${c.name}: slice error: $err", err.isEmpty())
            assertTrue("${c.name}: no G-code written", out.length() > 0)
            return out.readText()
        } finally {
            model.delete()
        }
    }

    private fun cube(x0: Float, y0: Float, size: Float): Pair<List<FloatArray>, List<IntArray>> {
        val x1 = x0 + size
        val y1 = y0 + size
        val v = listOf(
            floatArrayOf(x0, y0, 0f), floatArrayOf(x1, y0, 0f), floatArrayOf(x1, y1, 0f), floatArrayOf(x0, y1, 0f),
            floatArrayOf(x0, y0, size), floatArrayOf(x1, y0, size), floatArrayOf(x1, y1, size), floatArrayOf(x0, y1, size),
        )
        val t = listOf(
            intArrayOf(0, 2, 1), intArrayOf(0, 3, 2), intArrayOf(4, 5, 6), intArrayOf(4, 6, 7), intArrayOf(0, 1, 5), intArrayOf(0, 5, 4),
            intArrayOf(1, 2, 6), intArrayOf(1, 6, 5), intArrayOf(2, 3, 7), intArrayOf(2, 7, 6), intArrayOf(3, 0, 4), intArrayOf(3, 4, 7),
        )
        return v to t
    }

    private fun writeCubeStl(name: String): File {
        val (v, t) = cube(100f, 100f, 20f)
        val buf = java.nio.ByteBuffer.allocate(84 + 50 * t.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        buf.put(ByteArray(80)).putInt(t.size)
        for (tri in t) {
            repeat(3) { buf.putFloat(0f) }
            for (i in tri) v[i].forEach { buf.putFloat(it) }
            buf.putShort(0)
        }
        return File(context.cacheDir, name).apply { writeBytes(buf.array()) }
    }

    /** Two 20 mm cubes, object 1 on filament 1 and object 2 on filament 2 (Bambu Studio 3MF layout). */
    private fun writeTwoCubes3mf(name: String): File {
        fun meshXml(x0: Float): String {
            val (v, t) = cube(x0, 0f, 20f)
            val verts = v.joinToString("") { """<vertex x="${it[0]}" y="${it[1]}" z="${it[2]}"/>""" }
            val tris = t.joinToString("") { """<triangle v1="${it[0]}" v2="${it[1]}" v3="${it[2]}"/>""" }
            return "<mesh><vertices>$verts</vertices><triangles>$tris</triangles></mesh>"
        }
        val model =
            """<?xml version="1.0" encoding="UTF-8"?>
<model unit="millimeter" xml:lang="en-US" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02" xmlns:BambuStudio="http://schemas.bambulab.com/package/2021">
<metadata name="Application">BambuStudio-01.10.00.00</metadata>
<metadata name="BambuStudio:3mfVersion">1</metadata>
<resources>
<object id="1" type="model">${meshXml(0f)}</object>
<object id="2" type="model">${meshXml(40f)}</object>
</resources>
<build><item objectid="1" printable="1"/><item objectid="2" printable="1"/></build>
</model>"""
        val settings =
            """<?xml version="1.0" encoding="UTF-8"?>
<config>
<object id="1"><metadata key="name" value="cube_a"/><metadata key="extruder" value="1"/><part id="1" subtype="normal_part"><metadata key="name" value="cube_a"/><metadata key="extruder" value="1"/></part></object>
<object id="2"><metadata key="name" value="cube_b"/><metadata key="extruder" value="2"/><part id="1" subtype="normal_part"><metadata key="name" value="cube_b"/><metadata key="extruder" value="2"/></part></object>
</config>"""
        val types =
            """<?xml version="1.0" encoding="UTF-8"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/></Types>"""
        val rels =
            """<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Target="/3D/3dmodel.model" Id="rel-1" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"/></Relationships>"""
        val file = File(context.cacheDir, name)
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((path, text) in listOf("[Content_Types].xml" to types, "_rels/.rels" to rels, "3D/3dmodel.model" to model, "Metadata/model_settings.config" to settings)) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }

    private companion object {
        const val CC2_PLA = "Generic PLA @Elegoo Centauri"

        // The app always sends the plate it chose; pin it so engine builds compare like for like.
        const val CC2_PLATE = "curr_bed_type=Textured PEI Plate"
    }
}
