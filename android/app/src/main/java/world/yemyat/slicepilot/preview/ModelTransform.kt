package world.yemyat.slicepilot.preview

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

data class ModelTransform(
    val mirrorX: Boolean = false,
    val mirrorY: Boolean = false,
    val mirrorZ: Boolean = false,
    val rotX: Float = 0f,
    val rotY: Float = 0f,
    val rotZ: Float = 0f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val scaleZ: Float = 1f,
) {
    val isUniformScale: Boolean
        get() = abs(scaleX - scaleY) < 1e-4f && abs(scaleY - scaleZ) < 1e-4f

    val isScaled: Boolean
        get() = abs(scaleX - 1f) > 1e-4f || abs(scaleY - 1f) > 1e-4f || abs(scaleZ - 1f) > 1e-4f

    val uniformScale: Float
        get() = (scaleX + scaleY + scaleZ) / 3f

    /**
     * 3×3 linear transform in row-major order: `Mirror * Rz(rotZ) * Ry(rotY) * Rx(rotX) * Scale`.
     * Scaling happens in the model's authored local axes so rotating a non-uniformly scaled model
     * never shears it, and matches libslic3r's `slice_jni.cpp` transform composition identically.
     */
    fun matrix3(): FloatArray {
        val cx = cos(Math.toRadians(rotX.toDouble())).toFloat()
        val sx = sin(Math.toRadians(rotX.toDouble())).toFloat()
        val cy = cos(Math.toRadians(rotY.toDouble())).toFloat()
        val sy = sin(Math.toRadians(rotY.toDouble())).toFloat()
        val cz = cos(Math.toRadians(rotZ.toDouble())).toFloat()
        val sz = sin(Math.toRadians(rotZ.toDouble())).toFloat()
        val msx = if (mirrorX) -1f else 1f
        val msy = if (mirrorY) -1f else 1f
        val msz = if (mirrorZ) -1f else 1f
        val scX = sanitizeScale(scaleX)
        val scY = sanitizeScale(scaleY)
        val scZ = sanitizeScale(scaleZ)
        val m = FloatArray(9)
        m[0] = (cz * cy) * msx * scX
        m[1] = (cz * sy * sx - sz * cx) * msx * scY
        m[2] = (cz * sy * cx + sz * sx) * msx * scZ
        m[3] = (sz * cy) * msy * scX
        m[4] = (sz * sy * sx + cz * cx) * msy * scY
        m[5] = (sz * sy * cx - cz * sx) * msy * scZ
        m[6] = (-sy) * msz * scX
        m[7] = (cy * sx) * msz * scY
        m[8] = (cy * cx) * msz * scZ
        return m
    }

    /**
     * The six faces of the authored bounding box. "Put this face on the plate" is the
     * question users actually ask; asking for a rotation about X/Y/Z is the engineer's
     * version of the same question.
     */
    enum class Face { BOTTOM, TOP, FRONT, BACK, LEFT, RIGHT }

    /**
     * Copy of this transform with the same orientation as [face] resting on the plate.
     * Angles are absolute (not accumulated), so this replaces the old
     * "tap Rotate X until it reads 720°" behaviour.
     */
    fun forFace(face: Face): ModelTransform =
        copy(
            rotX =
                when (face) {
                    Face.BOTTOM -> 0f
                    Face.TOP -> 180f
                    Face.FRONT -> 90f
                    Face.BACK -> 270f
                    else -> 0f
                },
            rotY =
                if (face == Face.LEFT) {
                    270f
                } else if (face == Face.RIGHT) {
                    90f
                } else {
                    0f
                },
            rotZ = if (face == Face.TOP) 0f else rotZ,
        ).normalized()

    /**
     * Which authored bounding-box face currently rests on the build plate (points along world -Z),
     * or null if the model is tilted between cardinal faces. Checking the rotation matrix directly
     * stays accurate across any sequence of Face taps, 90° rotations, Z-axis turns, and mirrors.
     */
    fun downFace(): Face? {
        val m =
            copy(
                mirrorX = false,
                mirrorY = false,
                mirrorZ = false,
                scaleX = 1f,
                scaleY = 1f,
                scaleZ = 1f,
            ).matrix3()
        return when {
            m[8] > 0.99f -> Face.BOTTOM
            m[8] < -0.99f -> Face.TOP
            m[7] > 0.99f -> Face.FRONT
            m[7] < -0.99f -> Face.BACK
            m[6] > 0.99f -> Face.LEFT
            m[6] < -0.99f -> Face.RIGHT
            else -> null
        }
    }

    /** Wraps each axis into 0..359 so repeated 90° turns never accumulate (720° → 0°). */
    fun normalized(): ModelTransform =
        copy(
            rotX = normalizeAngle(rotX),
            rotY = normalizeAngle(rotY),
            rotZ = normalizeAngle(rotZ),
            scaleX = sanitizeScale(scaleX),
            scaleY = sanitizeScale(scaleY),
            scaleZ = sanitizeScale(scaleZ),
        )

    /** Uniformly scale all three axes to [factor] (1.0 = 100%). */
    fun scaled(factor: Float): ModelTransform {
        val s = sanitizeScale(factor)
        return copy(scaleX = s, scaleY = s, scaleZ = s).normalized()
    }

    /** Scale the three local axes independently (1.0 = 100%). */
    fun scaled(
        sx: Float,
        sy: Float,
        sz: Float,
    ): ModelTransform =
        copy(
            scaleX = sanitizeScale(sx),
            scaleY = sanitizeScale(sy),
            scaleZ = sanitizeScale(sz),
        ).normalized()

    /**
     * Full world-space bounding dimensions `(widthX, depthY, heightZ)` in mm after rotation,
     * mirroring, and scaling. Twice [extents], which returns half-extents.
     */
    fun dimensionsMm(
        halfX: Float,
        halfY: Float,
        halfZ: Float,
    ): FloatArray {
        val ext = extents(halfX, halfY, halfZ)
        return floatArrayOf(ext[0] * 2f, ext[1] * 2f, ext[2] * 2f)
    }

    /**
     * Resize so that world axis [worldAxis] (`'x'` width, `'y'` depth, `'z'` height) measures
     * [targetMm]. When [uniform] is true all three axes scale by the same ratio (preserving current
     * proportions); when false only the local axis aligned with [worldAxis] changes.
     */
    fun scaledToWorldDimension(
        worldAxis: Char,
        targetMm: Float,
        halfX: Float,
        halfY: Float,
        halfZ: Float,
        uniform: Boolean,
    ): ModelTransform? {
        if (!targetMm.isFinite() || targetMm <= 0f) return null
        val axisIndex =
            when (worldAxis.lowercaseChar()) {
                'x' -> 0
                'y' -> 1
                'z' -> 2
                else -> return null
            }
        if (uniform) {
            val cur = dimensionsMm(halfX, halfY, halfZ)[axisIndex]
            if (cur <= 1e-4f) return null
            val ratio = targetMm / cur
            return scaled(scaleX * ratio, scaleY * ratio, scaleZ * ratio)
        }
        val rotOnly =
            copy(
                mirrorX = false,
                mirrorY = false,
                mirrorZ = false,
                scaleX = 1f,
                scaleY = 1f,
                scaleZ = 1f,
            ).matrix3()
        val row = axisIndex * 3
        val halves = floatArrayOf(halfX, halfY, halfZ)
        var dominantLocal = 0
        var bestWeight = -1f
        for (j in 0..2) {
            val w = abs(rotOnly[row + j]) * halves[j]
            if (w > bestWeight) {
                bestWeight = w
                dominantLocal = j
            }
        }
        val baseSpan = 2f * bestWeight
        if (baseSpan <= 1e-4f) return null
        val scales = floatArrayOf(scaleX, scaleY, scaleZ)
        var otherContribution = 0f
        for (j in 0..2) {
            if (j != dominantLocal) {
                otherContribution += 2f * abs(rotOnly[row + j]) * halves[j] * scales[j]
            }
        }
        val remaining = targetMm - otherContribution
        if (remaining <= 1e-3f) return null
        val nextScale = sanitizeScale(remaining / baseSpan)
        return when (dominantLocal) {
            0 -> scaled(nextScale, scaleY, scaleZ)
            1 -> scaled(scaleX, nextScale, scaleZ)
            else -> scaled(scaleX, scaleY, nextScale)
        }
    }

    /**
     * Scale this pose uniformly (preserving current aspect ratio) to fit inside
     * `[plateW] × [plateH] × [plateZ]` with [marginMm] total clearance per axis, and centre on
     * the build plate.
     */
    fun fitToPlate(
        halfX: Float,
        halfY: Float,
        halfZ: Float,
        plateW: Float,
        plateH: Float,
        plateZ: Float,
        marginMm: Float = 2f,
    ): ModelTransform? {
        val dims = dimensionsMm(halfX, halfY, halfZ)
        val avail =
            floatArrayOf(
                max(1f, plateW - marginMm),
                max(1f, plateH - marginMm),
                max(1f, plateZ - marginMm),
            )
        var ratio = Float.POSITIVE_INFINITY
        for (i in 0..2) {
            if (dims[i] > 1e-4f) {
                val r = avail[i] / dims[i]
                if (r < ratio) ratio = r
            }
        }
        if (!ratio.isFinite() || ratio <= 0f) return null
        return copy(
            scaleX = sanitizeScale(scaleX * ratio),
            scaleY = sanitizeScale(scaleY * ratio),
            scaleZ = sanitizeScale(scaleZ * ratio),
            offsetX = 0f,
            offsetY = 0f,
        ).normalized()
    }

    /**
     * Clamp `(offsetX, offsetY)` so the posed bounding box stays inside `plateW × plateH`
     * whenever the box itself fits on that axis (re-centering an axis that exceeds the plate).
     */
    fun clampedOffsetToPlate(
        halfX: Float,
        halfY: Float,
        halfZ: Float,
        plateW: Float,
        plateH: Float,
    ): ModelTransform {
        val ext = extents(halfX, halfY, halfZ)
        val maxOffX = plateW * 0.5f - ext[0]
        val maxOffY = plateH * 0.5f - ext[1]
        val clampedX = if (maxOffX >= 0f) offsetX.coerceIn(-maxOffX, maxOffX) else 0f
        val clampedY = if (maxOffY >= 0f) offsetY.coerceIn(-maxOffY, maxOffY) else 0f
        return copy(offsetX = clampedX, offsetY = clampedY)
    }

    /**
     * Validate a resize transition from `this` to [candidate].
     *
     * - Always clamps the plate offset so scaling up near an edge slides inward instead of failing.
     * - Allows any size that fits inside `plateW × plateH × plateZ`.
     * - For an already-oversized model, also allows shrinking (never increasing any axis past
     *   `max(plateDim, currentDim)`) so sliders and per-axis edits can smoothly bring it onto the plate.
     */
    fun resolveResize(
        candidate: ModelTransform,
        halfX: Float,
        halfY: Float,
        halfZ: Float,
        plateW: Float,
        plateH: Float,
        plateZ: Float,
        epsilon: Float = 1e-2f,
    ): ModelTransform? {
        val clamped = candidate.clampedOffsetToPlate(halfX, halfY, halfZ, plateW, plateH)
        val curDims = dimensionsMm(halfX, halfY, halfZ)
        val nextDims = clamped.dimensionsMm(halfX, halfY, halfZ)
        val fitsVolume =
            nextDims[0] <= plateW + epsilon &&
                nextDims[1] <= plateH + epsilon &&
                nextDims[2] <= plateZ + epsilon
        if (fitsVolume) return clamped
        val allowedW = max(plateW, curDims[0]) + epsilon
        val allowedD = max(plateH, curDims[1]) + epsilon
        val allowedH = max(plateZ, curDims[2]) + epsilon
        return if (nextDims[0] <= allowedW && nextDims[1] <= allowedD && nextDims[2] <= allowedH) {
            clamped
        } else {
            null
        }
    }

    /**
     * Turn this pose [degrees] around one axis, or null for an axis that isn't X/Y/Z. Lives on
     * the pose so the full-screen sheet and the preview agree on one set of angles: the sheet
     * poses either the selected piece or the whole mesh, and both used to grow their own copy
     * of this maths (one of them ended up saving rot=(270, 720, 630)).
     */
    fun rotated(
        axis: Char,
        degrees: Float = 90f,
    ): ModelTransform? =
        when (axis) {
            'x' -> copy(rotX = rotX + degrees)
            'y' -> copy(rotY = rotY + degrees)
            'z' -> copy(rotZ = rotZ + degrees)
            else -> null
        }?.normalized()

    /** Flip this pose on one axis, or null for an axis that isn't X/Y/Z. */
    fun mirrored(axis: Char): ModelTransform? =
        when (axis) {
            'x' -> copy(mirrorX = !mirrorX)
            'y' -> copy(mirrorY = !mirrorY)
            'z' -> copy(mirrorZ = !mirrorZ)
            else -> null
        }?.normalized()

    /** Slide this pose on the plate by (dx, dy) mm; the plate check stays with the caller. */
    fun nudged(
        dx: Float,
        dy: Float,
    ): ModelTransform = copy(offsetX = offsetX + dx, offsetY = offsetY + dy)

    fun extents(
        halfX: Float,
        halfY: Float,
        halfZ: Float,
    ): FloatArray {
        val hx = if (halfX.isFinite() && halfX >= 0f) halfX else 0f
        val hy = if (halfY.isFinite() && halfY >= 0f) halfY else 0f
        val hz = if (halfZ.isFinite() && halfZ >= 0f) halfZ else 0f
        val m = matrix3()
        return floatArrayOf(
            abs(m[0]) * hx + abs(m[1]) * hy + abs(m[2]) * hz,
            abs(m[3]) * hx + abs(m[4]) * hy + abs(m[5]) * hz,
            abs(m[6]) * hx + abs(m[7]) * hy + abs(m[8]) * hz,
        )
    }

    fun withinPlate(
        pivotX: Float,
        pivotY: Float,
        halfX: Float,
        halfY: Float,
        halfZ: Float,
        plateMinX: Float,
        plateMaxX: Float,
        plateMinY: Float,
        plateMaxY: Float,
        epsilon: Float,
        plateMaxZ: Float = Float.MAX_VALUE,
    ): Boolean {
        val ext = extents(halfX, halfY, halfZ)
        val cx = (plateMinX + plateMaxX) * 0.5f + offsetX
        val cy = (plateMinY + plateMaxY) * 0.5f + offsetY
        return !(
            cx - ext[0] < plateMinX - epsilon || cx + ext[0] > plateMaxX + epsilon ||
                cy - ext[1] < plateMinY - epsilon || cy + ext[1] > plateMaxY + epsilon ||
                ext[2] * 2f > plateMaxZ + epsilon
        )
    }

    fun worldMatrix(
        pivotX: Float,
        pivotY: Float,
        pivotZ: Float,
        bedCenterX: Float,
        bedCenterY: Float,
        dropZ: Float,
        halfX: Float,
        halfY: Float,
        halfZ: Float,
    ): FloatArray {
        val m = matrix3()
        val extZ = abs(m[6]) * halfX + abs(m[7]) * halfY + abs(m[8]) * halfZ
        val cx = bedCenterX + offsetX
        val cy = bedCenterY + offsetY
        val cz = dropZ + extZ
        return Mat4.modelMatrix(m, pivotX, pivotY, pivotZ, cx, cy, cz)
    }

    fun toArray(): FloatArray =
        floatArrayOf(
            rotX,
            rotY,
            rotZ,
            if (mirrorX) 1f else 0f,
            if (mirrorY) 1f else 0f,
            if (mirrorZ) 1f else 0f,
            offsetX,
            offsetY,
            sanitizeScale(scaleX),
            sanitizeScale(scaleY),
            sanitizeScale(scaleZ),
        )

    companion object {
        const val MIN_SCALE = 0.05f
        const val MAX_SCALE = 50f
        const val ARRAY_SIZE = 11

        fun sanitizeScale(s: Float): Float = if (s.isFinite()) s.coerceIn(MIN_SCALE, MAX_SCALE) else 1f

        /** 400° → 40°, -90° → 270°. The slicer and the preview both take angles mod 360. */
        fun normalizeAngle(deg: Float): Float {
            if (!deg.isFinite()) return 0f
            val a = deg % 360f
            return if (a < 0f) a + 360f else a
        }

        fun fromArray(t: FloatArray): ModelTransform {
            if (t.size < 8) return ModelTransform()
            val sx = if (t.size >= 11) sanitizeScale(t[8]) else 1f
            val sy = if (t.size >= 11) sanitizeScale(t[9]) else 1f
            val sz = if (t.size >= 11) sanitizeScale(t[10]) else 1f
            return ModelTransform(
                mirrorX = t[3] != 0f,
                mirrorY = t[4] != 0f,
                mirrorZ = t[5] != 0f,
                rotX = normalizeAngle(t[0]),
                rotY = normalizeAngle(t[1]),
                rotZ = normalizeAngle(t[2]),
                offsetX = t[6],
                offsetY = t[7],
                scaleX = sx,
                scaleY = sy,
                scaleZ = sz,
            )
        }
    }
}
