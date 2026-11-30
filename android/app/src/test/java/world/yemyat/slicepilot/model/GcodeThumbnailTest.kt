package world.yemyat.slicepilot.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GcodeThumbnailTest {
    @Test
    fun detectsStandardAndLegacyHeaders() {
        val f1 = File.createTempFile("thumb1", ".gcode")
        val f2 = File.createTempFile("thumb2", ".gcode")
        val f3 = File.createTempFile("thumb3", ".gcode")
        try {
            f1.writeText("; thumbnail begin 144x144 120\n; AAAA\n; thumbnail end\nG1 X1 Y1 E1\n")
            f2.writeText("; THUMBNAIL 96X96 80\n; AAAA\n; THUMBNAIL END\n")
            f3.writeText("; " + "A".repeat(20_000) + "\nG1 X1 Y1 E1\n")

            assertTrue(GcodeThumbnail.hasThumbnail(f1))
            assertTrue(GcodeThumbnail.hasThumbnail(f2))
            assertFalse(GcodeThumbnail.hasThumbnail(f3))
        } finally {
            f1.delete()
            f2.delete()
            f3.delete()
        }
    }
}
