package world.yemyat.slicepilot.repo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GcodeShareHelperTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun suggestedFileNameSanitizesAndNormalizesExtension() {
        assertEquals("benchy.gcode", GcodeShareHelper.suggestedFileName("benchy.3mf"))
        assertEquals("benchy.gcode", GcodeShareHelper.suggestedFileName("benchy.STL"))
        assertEquals("benchy.gcode", GcodeShareHelper.suggestedFileName("benchy.gcode"))
        assertEquals("my_part.gcode", GcodeShareHelper.suggestedFileName("path/to/my:part.3mf"))
        assertEquals("model.gcode", GcodeShareHelper.suggestedFileName("   "))
        assertEquals("model.gcode", GcodeShareHelper.suggestedFileName(null))
    }

    @Test
    fun isShareableFileAllowsOnlyNonEmptyFilesUnderCacheOrGcodesDir() {
        val cacheDir = temp.newFolder("cache")
        val filesDir = temp.newFolder("files")
        val gcodesDir = File(filesDir, "gcodes").apply { mkdirs() }
        val otherDir = temp.newFolder("other")

        val archived = File(gcodesDir, "benchy.gcode").apply { writeText("G28\n") }
        val cached = File(cacheDir, "slice.gcode").apply { writeText("G28\n") }
        val empty = File(gcodesDir, "empty.gcode").apply { createNewFile() }
        val missing = File(gcodesDir, "missing.gcode")
        val outside = File(otherDir, "outside.gcode").apply { writeText("G28\n") }
        val siblingPrefix = File(temp.root, "files/gcodes_evil").apply { mkdirs() }
        val traversal = File(siblingPrefix, "sneaky.gcode").apply { writeText("G28\n") }

        assertTrue(GcodeShareHelper.isShareableFile(archived, cacheDir, filesDir))
        assertTrue(GcodeShareHelper.isShareableFile(cached, cacheDir, filesDir))
        assertFalse(GcodeShareHelper.isShareableFile(empty, cacheDir, filesDir))
        assertFalse(GcodeShareHelper.isShareableFile(missing, cacheDir, filesDir))
        assertFalse(GcodeShareHelper.isShareableFile(outside, cacheDir, filesDir))
        assertFalse(GcodeShareHelper.isShareableFile(traversal, cacheDir, filesDir))
    }
}
