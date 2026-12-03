package world.yemyat.slicepilot.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelTransformTest {
    @Test
    fun downFaceMatchesEveryCardinalFace() {
        for (face in ModelTransform.Face.values()) {
            val pose = ModelTransform().forFace(face)
            assertEquals("Expected $face for pose=$pose", face, pose.downFace())
        }
    }

    @Test
    fun downFaceSurvivesZRotationAndMirrors() {
        for (face in ModelTransform.Face.values()) {
            val turned = ModelTransform().forFace(face).rotated('z')!!.mirrored('x')!!.mirrored('z')!!
            assertEquals("Expected $face after Z turn + mirrors ($turned)", face, turned.downFace())
        }
    }

    @Test
    fun downFaceSurvivesUniformAndNonUniformScale() {
        for (face in ModelTransform.Face.values()) {
            val uniform = ModelTransform().forFace(face).scaled(0.5f)
            assertEquals("Expected $face under uniform scale", face, uniform.downFace())
            val stretched = ModelTransform().forFace(face).scaled(2f, 0.5f, 1.5f)
            assertEquals("Expected $face under non-uniform scale", face, stretched.downFace())
        }
    }

    @Test
    fun downFaceRecognizesEquivalentRotations() {
        val flippedViaY = ModelTransform().rotated('y')!!.rotated('y')!!
        assertEquals(ModelTransform.Face.TOP, flippedViaY.downFace())

        val frontViaX = ModelTransform().rotated('x')!!
        assertEquals(ModelTransform.Face.FRONT, frontViaX.downFace())
    }

    @Test
    fun uniformAndNonUniformScaleUpdateDimensionsAndRotateCleanly() {
        // 40 x 20 x 10 mm box (half extents 20, 10, 5)
        val uniform = ModelTransform().scaled(1.5f)
        val uDims = uniform.dimensionsMm(20f, 10f, 5f)
        assertEquals(60f, uDims[0], 0.01f)
        assertEquals(30f, uDims[1], 0.01f)
        assertEquals(15f, uDims[2], 0.01f)
        assertTrue(uniform.isUniformScale)
        assertTrue(uniform.isScaled)

        // Stretch X to 2x (80 x 20 x 10), then rotate 90° around Z -> should become 20 x 80 x 10
        val stretched = ModelTransform().scaled(2f, 1f, 1f).rotated('z', 90f)!!
        assertFalse(stretched.isUniformScale)
        val rDims = stretched.dimensionsMm(20f, 10f, 5f)
        assertEquals(20f, rDims[0], 0.01f)
        assertEquals(80f, rDims[1], 0.01f)
        assertEquals(10f, rDims[2], 0.01f)
    }

    @Test
    fun scaledToWorldDimensionHonoursLockAndCurrentRotation() {
        // 40 x 20 x 10 box rotated 90° around X -> world size is 40 x 10 x 20
        val base = ModelTransform(rotX = 90f)

        // Uniform lock: setting world Z (currently 20) to 40 doubles all axes -> 80 x 20 x 40
        val locked = base.scaledToWorldDimension('z', 40f, 20f, 10f, 5f, uniform = true)!!
        val lDims = locked.dimensionsMm(20f, 10f, 5f)
        assertEquals(80f, lDims[0], 0.01f)
        assertEquals(20f, lDims[1], 0.01f)
        assertEquals(40f, lDims[2], 0.01f)

        // Unlocked: setting world Z (currently 20) to 30 stretches ONLY world Z -> 40 x 10 x 30
        val free = base.scaledToWorldDimension('z', 30f, 20f, 10f, 5f, uniform = false)!!
        val fDims = free.dimensionsMm(20f, 10f, 5f)
        assertEquals(40f, fDims[0], 0.01f)
        assertEquals(10f, fDims[1], 0.01f)
        assertEquals(30f, fDims[2], 0.01f)
        assertEquals(1f, free.scaleX, 0.01f)
        assertEquals(1.5f, free.scaleY, 0.01f)
        assertEquals(1f, free.scaleZ, 0.01f)
    }

    @Test
    fun fitToPlateScalesOversizedModelDownAndCentresIt() {
        // 400 x 200 x 100 box off-centre on a 256 x 256 x 256 plate
        val oversized = ModelTransform(offsetX = 30f, offsetY = -20f)
        val fitted = oversized.fitToPlate(200f, 100f, 50f, 256f, 256f, 256f, marginMm = 2f)!!
        val dims = fitted.dimensionsMm(200f, 100f, 50f)
        assertEquals(254f, dims[0], 0.05f)
        assertEquals(127f, dims[1], 0.05f)
        assertEquals(63.5f, dims[2], 0.05f)
        assertEquals(0f, fitted.offsetX, 0.001f)
        assertEquals(0f, fitted.offsetY, 0.001f)
    }

    @Test
    fun resolveResizeClampsOffsetInwardAndAllowsShrinkingOversizedModels() {
        // 100 mm cube nudged +70 mm right on a 256 mm plate (right edge at 128+70+50=248)
        val nudged = ModelTransform(offsetX = 70f)
        // Scaling to 150% (150 mm wide) fits if offsetX slides inward to <= 128 - 75 = 53 mm
        val grown = nudged.resolveResize(nudged.scaled(1.5f), 50f, 50f, 50f, 256f, 256f, 256f)
        assertNotNull(grown)
        assertEquals(53f, grown!!.offsetX, 0.05f)

        // Scaling to 300% (300 mm > 256 mm) is rejected
        assertNull(nudged.resolveResize(nudged.scaled(3f), 50f, 50f, 50f, 256f, 256f, 256f))

        // An already-oversized 300 x 300 x 100 model CAN be shrunk to 280 x 280 x 93 on its way to fitting
        val big = ModelTransform()
        val shrunk = big.resolveResize(big.scaled(280f / 300f), 150f, 150f, 50f, 256f, 256f, 256f)
        assertNotNull(shrunk)
        // But growing an oversized model even larger is rejected
        assertNull(big.resolveResize(big.scaled(1.1f), 150f, 150f, 50f, 256f, 256f, 256f))
    }

    @Test
    fun arrayRoundTripPreservesScaleAndSupportsLegacyEightFloatArrays() {
        val pose =
            ModelTransform(
                rotX = 90f,
                rotY = 180f,
                rotZ = 270f,
                mirrorX = true,
                mirrorZ = true,
                offsetX = 12.5f,
                offsetY = -7.25f,
                scaleX = 1.25f,
                scaleY = 0.75f,
                scaleZ = 2.0f,
            )
        val restored = ModelTransform.fromArray(pose.toArray())
        assertEquals(pose, restored)

        val legacy = floatArrayOf(90f, 0f, 0f, 0f, 1f, 0f, 4f, -2f)
        val fromLegacy = ModelTransform.fromArray(legacy)
        assertEquals(1f, fromLegacy.scaleX, 0f)
        assertEquals(1f, fromLegacy.scaleY, 0f)
        assertEquals(1f, fromLegacy.scaleZ, 0f)
        assertTrue(fromLegacy.mirrorY)
    }

    @Test
    fun extentsAndNormalizeHandleNonFiniteInputsWithoutNan() {
        val identity = ModelTransform()
        val infExt = identity.extents(10f, Float.POSITIVE_INFINITY, Float.NaN)
        assertTrue(infExt.all { it.isFinite() })
        assertEquals(10f, infExt[0], 1e-4f)
        assertEquals(0f, infExt[1], 1e-4f)
        assertEquals(0f, infExt[2], 1e-4f)

        val dims = identity.dimensionsMm(Float.NaN, Float.POSITIVE_INFINITY, 5f)
        assertTrue(dims.all { it.isFinite() })
        assertEquals(10f, dims[2], 1e-4f)

        assertEquals(0f, ModelTransform.normalizeAngle(Float.NaN), 0f)
        assertEquals(0f, ModelTransform.normalizeAngle(Float.POSITIVE_INFINITY), 0f)
    }
}
