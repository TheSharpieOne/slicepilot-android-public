package world.yemyat.slicepilot.preview

import org.junit.Assert.assertEquals
import org.junit.Test
import world.yemyat.slicepilot.model.MeshPart

class OutlineMatrixTest {
    // A 7 x 7 x 16 mm clip centred on the origin, like the parts of multi_clip.3mf.
    private val clip =
        MeshPart(
            name = "clip",
            vertexOffset = 0,
            vertexCount = 0,
            indexOffset = 0,
            indexCount = 0,
            minX = -3.5f,
            minY = -3.5f,
            minZ = 0f,
            maxX = 3.5f,
            maxY = 3.5f,
            maxZ = 16f,
        )

    private fun scale(s: Float) =
        floatArrayOf(
            s, 0f, 0f, 0f,
            0f, s, 0f, 0f,
            0f, 0f, s, 0f,
            0f, 0f, 0f, 1f,
        )

    /** How far the outline's +X face sits outside the piece's own +X face, in plate mm. */
    private fun rimX(partMatrix: FloatArray, thickness: Float): Float {
        val outline = PreviewGeometry.outlineMatrix(partMatrix, clip, thickness)
        val outer = Mat4.transformPoint(outline, clip.maxX, 0f, 8f)[0]
        val inner = Mat4.transformPoint(partMatrix, clip.maxX, 0f, 8f)[0]
        return outer - inner
    }

    @Test
    fun smallPieceGetsAThinLineNotAHalo() {
        // 2.56 mm asked for, capped to a quarter of the 3.5 mm half-width.
        assertEquals(0.875f, rimX(scale(1f), 2.56f), 1e-4f)
    }

    @Test
    fun poseScaleDoesNotMultiplyTheRim() {
        // At 1588 % the clip is ~111 mm wide: the rim stays 2.56 mm on the plate instead of
        // growing with the scale (the old code made it ~0.73 x 55.6 mm = ~40 mm).
        assertEquals(2.56f, rimX(scale(15.88f), 2.56f), 1e-3f)
    }

    @Test
    fun rimNeverDropsBelowMinimum() {
        assertEquals(0.4f, PreviewGeometry.outlineRimMm(2.56f, 0.5f, 0.5f, 0.5f), 1e-6f)
    }
}
