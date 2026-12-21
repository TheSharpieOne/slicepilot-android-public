package world.yemyat.slicepilot.model

import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

enum class TextStampMode(
    private val labelRes: Int,
) {
    ENGRAVE(R.string.sys_engrave),
    EMBOSS(R.string.sys_emboss),
    ;

    val label: String get() = AppStrings.get(labelRes)
}

data class TextFont(
    val id: String,
    val label: String,
    val assetFile: String,
) {
    companion object {
        const val DEFAULT_ID = "sans_bold"

        val BUNDLED: List<TextFont> =
            listOf(
                TextFont(id = "sans_bold", label = "Sans Bold", assetFile = "DejaVuSans-Bold.ttf"),
                TextFont(id = "sans", label = "Sans", assetFile = "DejaVuSans.ttf"),
                TextFont(id = "serif_bold", label = "Serif", assetFile = "DejaVuSerif-Bold.ttf"),
                TextFont(id = "mono_bold", label = "Mono", assetFile = "DejaVuSansMono-Bold.ttf"),
            )

        fun byId(id: String): TextFont = BUNDLED.firstOrNull { it.id == id } ?: BUNDLED.first()
    }
}

/**
 * One text engraving or embossing stamp anchored to a model (or a specific part of a multi-part
 * 3MF) in centered object coordinates (relative to the target mesh's raw bounding-box center).
 *
 * Storing the placement basis `(right, up, normal)` in centered object space means:
 * 1. If the model was already scaled or mirrored when the user tapped a face, the basis cancels
 *    the existing linear transform so the text stays undistorted and right-reading in mm.
 * 2. If the user subsequently rotates, mirrors, moves, or resizes the model, the stamp rides
 *    with the model in both the 3D preview and the sliced G-code.
 */
data class TextStamp(
    val id: Long,
    val partIndex: Int = -1,
    val text: String = "SlicePilot",
    val fontId: String = TextFont.DEFAULT_ID,
    val sizeMm: Float = 10f,
    val depthMm: Float = 1.0f,
    val mode: TextStampMode = TextStampMode.ENGRAVE,
    val extruder: Int = 0,
    val originX: Float = 0f,
    val originY: Float = 0f,
    val originZ: Float = 0f,
    val rightX: Float = 1f,
    val rightY: Float = 0f,
    val rightZ: Float = 0f,
    val upX: Float = 0f,
    val upY: Float = 1f,
    val upZ: Float = 0f,
    val normalX: Float = 0f,
    val normalY: Float = 0f,
    val normalZ: Float = 1f,
    val rotationDeg: Float = 0f,
    val shiftU: Float = 0f,
    val shiftV: Float = 0f,
) {
    val isEngrave: Boolean get() = mode == TextStampMode.ENGRAVE

    /**
     * Column-major 4x4 transform mapping text-local mm coordinates into centered object space
     * (before the object's pose linear transform is applied).
     */
    fun localCenteredMatrix(): FloatArray {
        val rad = Math.toRadians(rotationDeg.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()

        val ux = c * rightX + s * upX
        val uy = c * rightY + s * upY
        val uz = c * rightZ + s * upZ

        val vx = -s * rightX + c * upX
        val vy = -s * rightY + c * upY
        val vz = -s * rightZ + c * upZ

        val px = originX + shiftU * rightX + shiftV * upX
        val py = originY + shiftU * rightY + shiftV * upY
        val pz = originZ + shiftU * rightZ + shiftV * upZ

        return floatArrayOf(
            ux, uy, uz, 0f,
            vx, vy, vz, 0f,
            normalX, normalY, normalZ, 0f,
            px, py, pz, 1f,
        )
    }

    companion object {
        const val MIN_SIZE_MM = 3f
        const val MAX_SIZE_MM = 60f
        const val MIN_DEPTH_MM = 0.4f
        const val MAX_DEPTH_MM = 5.0f

        /**
         * Build a right-handed orthonormal basis `(right, up, normal)` in world space for a
         * surface with unit outward normal `(nx, ny, nz)` (matching Slic3r::Emboss::suggest_up).
         */
        fun worldBasisFromNormal(
            nx: Float,
            ny: Float,
            nz: Float,
        ): Triple<FloatArray, FloatArray, FloatArray> {
            val nLen = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-6f)
            val ux = nx / nLen
            val uy = ny / nLen
            val uz = nz / nLen

            // Top/bottom faces use +Y as "up" so text reads left-to-right from the front of the bed;
            // side walls use +Z as "up" so text stands upright.
            val refX = 0f
            val refY = if (kotlin.math.abs(uz) > 0.9f) 1f else 0f
            val refZ = if (kotlin.math.abs(uz) > 0.9f) 0f else 1f

            // right = ref x normal? No: we want right x up = normal, so right = up x normal.
            // First project ref onto tangent plane: up = normalize(ref - (ref·n)n).
            val dot = refX * ux + refY * uy + refZ * uz
            var upX = refX - dot * ux
            var upY = refY - dot * uy
            var upZ = refZ - dot * uz
            val upLen = sqrt(upX * upX + upY * upY + upZ * upZ).coerceAtLeast(1e-6f)
            upX /= upLen
            upY /= upLen
            upZ /= upLen

            // right = up x normal (so right x up = normal -> right-handed!)
            var rx = upY * uz - upZ * uy
            var ry = upZ * ux - upX * uz
            var rz = upX * uy - upY * ux
            val rLen = sqrt(rx * rx + ry * ry + rz * rz).coerceAtLeast(1e-6f)
            rx /= rLen
            ry /= rLen
            rz /= rLen

            // Recompute up = normal x right for strict orthogonality.
            val fx = uy * rz - uz * ry
            val fy = uz * rx - ux * rz
            val fz = ux * ry - uy * rx

            return Triple(
                floatArrayOf(rx, ry, rz),
                floatArrayOf(fx, fy, fz),
                floatArrayOf(ux, uy, uz),
            )
        }
    }
}

/**
 * How well a stamp fits the surface it sits on, measured natively by the same rays that wrap the
 * text onto the model (`TextFitReport` in `text_emboss.h`). Lengths are in mm.
 */
data class TextFit(
    /** The surface under the text is curved and the text was wrapped onto it. */
    val wrapped: Boolean = false,
    /** Share (0..1) of the text with no surface under it: it hangs past the edge of the face. */
    val offEdgeFraction: Float = 0f,
    /** Largest gap between the surface and the flat plane the text was placed on. */
    val maxSagMm: Float = 0f,
    /** Steepest surface under the text, in degrees away from the text plane (0 = flat). */
    val steepestDeg: Float = 0f,
    /** Thinnest wall under the text along its normal, or null when it could not be measured. */
    val minWallMm: Float? = null,
) {
    companion object {
        /** Decode the 6-float array from `nativeBuildTextMesh` (`TextFitReport::to_array`). */
        fun fromNative(a: FloatArray?): TextFit? {
            if (a == null || a.size < 6) return null
            val samples = a[1]
            val minNz = a[4].coerceIn(-1f, 1f)
            return TextFit(
                wrapped = a[0] > 0.5f,
                offEdgeFraction = if (samples > 0f) (a[2] / samples).coerceIn(0f, 1f) else 0f,
                maxSagMm = a[3],
                steepestDeg = Math.toDegrees(kotlin.math.acos(minNz).toDouble()).toFloat(),
                minWallMm = a[5].takeIf { it >= 0f },
            )
        }
    }
}

/** One fit problem for the panel; [blocking] ones will visibly ruin the print. */
data class TextFitWarning(
    val message: String,
    val blocking: Boolean,
)

object TextFitAdvice {
    /** Text hanging past the edge beyond this share of samples is worth telling the user about. */
    const val OFF_EDGE_TOLERANCE = 0.03f

    /** Past this angle the wrapped letters visibly stretch at the ends. */
    const val MAX_WRAP_DEG = 60f

    /** Engravings should leave at least this much wall behind them. */
    const val MIN_WALL_BEHIND_MM = 0.4f

    /** Raised text on a face whose normal points this far down prints its letter faces as overhangs. */
    const val OVERHANG_NORMAL_Z = -0.7f

    /** Normal pointing this far down means the face sits on (or right above) the plate. */
    const val ON_PLATE_NORMAL_Z = -0.95f

    /**
     * Problems with [stamp] where it sits now. [fit] comes from the wrapped preview mesh;
     * [worldNormalZ] is the stamp's outward normal after the model's current pose (z = up),
     * or null when unknown.
     */
    fun warnings(
        stamp: TextStamp,
        fit: TextFit?,
        worldNormalZ: Float?,
    ): List<TextFitWarning> {
        if (stamp.text.isBlank()) return emptyList()
        val out = ArrayList<TextFitWarning>(3)
        if (fit != null) {
            if (fit.offEdgeFraction > OFF_EDGE_TOLERANCE) {
                val pct = (fit.offEdgeFraction * 100f).roundToIntSafe().coerceAtLeast(1)
                out +=
                    TextFitWarning(
                        AppStrings.get(R.string.sys_text_off_edge, pct),
                        blocking = fit.offEdgeFraction > 0.15f,
                    )
            }
            if (fit.steepestDeg > MAX_WRAP_DEG) {
                out +=
                    TextFitWarning(
                        AppStrings.get(R.string.sys_text_too_curved),
                        blocking = false,
                    )
            }
            val wall = fit.minWallMm
            if (stamp.isEngrave && wall != null) {
                val left = wall - stamp.depthMm
                if (left <= 0f) {
                    out +=
                        TextFitWarning(
                            AppStrings.get(R.string.sys_text_cuts_through, fmt(wall), fmt(stamp.depthMm)),
                            blocking = true,
                        )
                } else if (left < MIN_WALL_BEHIND_MM) {
                    out +=
                        TextFitWarning(
                            AppStrings.get(R.string.sys_text_thin_wall, fmt(left), fmt(wall)),
                            blocking = false,
                        )
                }
            }
        }
        if (!stamp.isEngrave && worldNormalZ != null) {
            if (worldNormalZ < ON_PLATE_NORMAL_Z) {
                out +=
                    TextFitWarning(
                        AppStrings.get(R.string.sys_text_on_plate),
                        blocking = true,
                    )
            } else if (worldNormalZ < OVERHANG_NORMAL_Z) {
                out +=
                    TextFitWarning(
                        AppStrings.get(R.string.sys_text_overhang),
                        blocking = false,
                    )
            }
        }
        return out
    }

    /**
     * World-space Z of the direction [stamp] points out of the surface, given the row-major 3x3
     * pose linear transform of its object ([world.yemyat.slicepilot.preview.ModelTransform.matrix3]).
     * The stored normal is the text's Z axis in centered object space (built as `invLin * n` when
     * placed), so the pose maps it forward to the direction the letters stick out in now.
     */
    fun worldNormalZ(
        stamp: TextStamp,
        poseLinearRowMajor: FloatArray,
    ): Float? {
        if (poseLinearRowMajor.size < 9) return null
        val m = poseLinearRowMajor
        val nx = stamp.normalX
        val ny = stamp.normalY
        val nz = stamp.normalZ
        val wx = m[0] * nx + m[1] * ny + m[2] * nz
        val wy = m[3] * nx + m[4] * ny + m[5] * nz
        val wz = m[6] * nx + m[7] * ny + m[8] * nz
        val len = sqrt(wx * wx + wy * wy + wz * wz)
        if (!len.isFinite() || len < 1e-6f) return null
        return wz / len
    }

    private fun fmt(v: Float): String = String.format(java.util.Locale.US, "%.1f", v)

    private fun Float.roundToIntSafe(): Int = if (isFinite()) kotlin.math.round(this).toInt() else 0
}

/** Packed parallel arrays ready for Intent extras and [world.yemyat.slicepilot.NativeLib.nativeSetTextModifiers]. */
data class PackedTextModifiers(
    val partIndices: IntArray,
    val texts: Array<String>,
    val fontPaths: Array<String>,
    val sizes: FloatArray,
    val depths: FloatArray,
    val engraves: BooleanArray,
    val extruders: IntArray,
    val matrices: FloatArray,
) {
    val count: Int get() = partIndices.size

    companion object {
        fun from(
            stamps: List<TextStamp>,
            fontPathResolver: (String) -> String,
        ): PackedTextModifiers? {
            val valid = stamps.filter { it.text.isNotBlank() }
            if (valid.isEmpty()) return null
            val n = valid.size
            val partIndices = IntArray(n)
            val texts = Array(n) { "" }
            val fontPaths = Array(n) { "" }
            val sizes = FloatArray(n)
            val depths = FloatArray(n)
            val engraves = BooleanArray(n)
            val extruders = IntArray(n)
            val matrices = FloatArray(n * 16)
            for (i in valid.indices) {
                val s = valid[i]
                partIndices[i] = s.partIndex
                texts[i] = s.text
                fontPaths[i] = fontPathResolver(s.fontId)
                sizes[i] = s.sizeMm
                depths[i] = s.depthMm
                engraves[i] = s.isEngrave
                extruders[i] = s.extruder
                val m = s.localCenteredMatrix()
                System.arraycopy(m, 0, matrices, i * 16, 16)
            }
            return PackedTextModifiers(partIndices, texts, fontPaths, sizes, depths, engraves, extruders, matrices)
        }
    }
}
