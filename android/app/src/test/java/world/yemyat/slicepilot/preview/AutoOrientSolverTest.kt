package world.yemyat.slicepilot.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import world.yemyat.slicepilot.model.MeshData
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class AutoOrientSolverTest {
    /** Builds an axis-aligned box mesh (12 outward-facing triangles). */
    private fun boxMesh(
        w: Float,
        d: Float,
        h: Float,
    ): MeshData {
        val hx = w / 2f
        val hy = d / 2f
        val pos =
            floatArrayOf(
                -hx, -hy, 0f,
                hx, -hy, 0f,
                hx, hy, 0f,
                -hx, hy, 0f,
                -hx, -hy, h,
                hx, -hy, h,
                hx, hy, h,
                -hx, hy, h,
            )
        val idx =
            intArrayOf(
                // bottom (-Z)
                0, 2, 1, 0, 3, 2,
                // top (+Z)
                4, 5, 6, 4, 6, 7,
                // front (-Y)
                0, 1, 5, 0, 5, 4,
                // back (+Y)
                2, 3, 7, 2, 7, 6,
                // left (-X)
                3, 0, 4, 3, 4, 7,
                // right (+X)
                1, 2, 6, 1, 6, 5,
            )
        return MeshData(pos, FloatArray(pos.size), idx, -hx, -hy, 0f, hx, hy, h)
    }

    /** Builds an upside-down pyramid (apex at z=0, large flat base at z=40 facing +Z). */
    private fun invertedPyramidMesh(): MeshData {
        val pos =
            floatArrayOf(
                0f, 0f, 0f, // 0: apex at bottom
                -20f, -20f, 40f, // 1
                20f, -20f, 40f, // 2
                20f, 20f, 40f, // 3
                -20f, 20f, 40f, // 4
            )
        val idx =
            intArrayOf(
                // Large flat base at z=40 with outward normal +Z
                1, 2, 3,
                1, 3, 4,
                // 4 sloping sides meeting at apex
                0, 2, 1,
                0, 3, 2,
                0, 4, 3,
                0, 1, 4,
            )
        return MeshData(pos, FloatArray(pos.size), idx, -20f, -20f, 0f, 20f, 20f, 40f)
    }

    @Test
    fun eulerForDownNormalAlignsArbitraryVectorToWorldMinusZ() {
        val dirs =
            listOf(
                floatArrayOf(0f, 0f, -1f),
                floatArrayOf(0f, 0f, 1f),
                floatArrayOf(0f, -1f, 0f),
                floatArrayOf(0f, 1f, 0f),
                floatArrayOf(-1f, 0f, 0f),
                floatArrayOf(1f, 0f, 0f),
                floatArrayOf(0.5f, 0.5f, 0.7071f),
                floatArrayOf(-0.3f, 0.8f, -0.5196f),
            )
        for (d in dirs) {
            val len = sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
            val ux = d[0] / len
            val uy = d[1] / len
            val uz = d[2] / len
            val (rx, ry) = AutoOrientSolver.eulerForDownNormal(ux, uy, uz)
            val m = ModelTransform(rotX = rx, rotY = ry, rotZ = 37f).matrix3()
            // World Z component of rotated u must equal -1 (pointing straight down onto plate)
            val wz = m[6] * ux + m[7] * uy + m[8] * uz
            assertEquals("Failed for (${ux}, ${uy}, ${uz}) -> rx=$rx ry=$ry", -1f, wz, 0.005f)
        }
    }

    @Test
    fun flipsInvertedPyramidOntoItsFlatBase() {
        val res = AutoOrientSolver.solve(invertedPyramidMesh())
        assertNotNull(res)
        // Base normal is +Z -> must flip 180° around X (or Y) so base touches the bed with 0 overhangs
        val m = ModelTransform(rotX = res!!.rotX, rotY = res.rotY).matrix3()
        // +Z local axis (0,0,1) should now point to -Z world
        assertEquals(-1f, m[8], 0.01f)
        assertTrue("Expected large base contact area (40x40=1600), got ${res.contactAreaMm2}", res.contactAreaMm2 > 1500f)
        assertEquals(0f, res.overhangAreaMm2, 1f)
    }

    @Test
    fun laysTallSkinnySlabFlatOnLargestFace() {
        // 10mm wide (X) x 100mm deep (Y) x 100mm tall (Z): largest faces are ±X (100x100 = 10,000 mm²)
        val res = AutoOrientSolver.solve(boxMesh(w = 10f, d = 100f, h = 100f))
        assertNotNull(res)
        val t = ModelTransform(rotX = res!!.rotX, rotY = res.rotY)
        val dims = t.dimensionsMm(5f, 50f, 50f)
        // After laying flat on ±X face, height (Z) must be 10 mm
        assertEquals(10f, dims[2], 0.1f)
        assertTrue(res.contactAreaMm2 > 9500f)
    }

    @Test
    fun flattensTiltedSlabRotatedBy35DegreesAroundX() {
        // Take a wide flat slab (100x100x10) and pre-tilt all vertices 35° around X in authored space
        val raw = boxMesh(w = 100f, d = 100f, h = 10f)
        val rad = Math.toRadians(35.0)
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val tiltedPos = FloatArray(raw.positions.size)
        for (i in raw.positions.indices step 3) {
            val x = raw.positions[i]
            val y = raw.positions[i + 1]
            val z = raw.positions[i + 2]
            tiltedPos[i] = x
            tiltedPos[i + 1] = y * c - z * s
            tiltedPos[i + 2] = y * s + z * c
        }
        val tilted = MeshData(tiltedPos, FloatArray(tiltedPos.size), raw.indices, -50f, -60f, -60f, 50f, 60f, 60f)

        val res = AutoOrientSolver.solve(tilted)
        assertNotNull(res)
        // Resulting contact area should recover the full 100x100 = 10,000 mm² flat face
        assertTrue("Expected ~10000 mm² contact area, got ${res!!.contactAreaMm2}", res.contactAreaMm2 > 9500f)
        assertEquals(0f, res.overhangAreaMm2, 1f)
    }

    @Test
    fun keepsCubeInCurrentOrientationWithoutUnnecessaryRotation() {
        val res = AutoOrientSolver.solve(boxMesh(20f, 20f, 20f), currentTransform = ModelTransform())
        assertNotNull(res)
        assertEquals(0f, res!!.rotX, 0.01f)
        assertEquals(0f, res.rotY, 0.01f)
    }
}
