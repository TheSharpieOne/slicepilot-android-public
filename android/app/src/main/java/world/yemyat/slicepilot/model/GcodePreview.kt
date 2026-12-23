package world.yemyat.slicepilot.model

import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

enum class GcodePart {
    PERIMETER,
    INNER_WALL,
    OVERHANG,
    BRIDGE,
    INFILL,
    TOP_SHELL,
    BOTTOM_SHELL,
    SUPPORT,
    SUPPORT_INTERFACE,
    TRAVEL,
    OTHER,
}

class PartGeometry(
    val part: GcodePart,
    val vertices: FloatArray,
    val tool: Int = 0,
    val speedBucket: Int = -1,
)

/**
 * One contiguous chronological run of extruded segments inside a [GcodeLayer].
 * Allows within-layer nozzle-path scrubbing to replay moves in exact print order
 * using the existing per-(part, tool, speedBucket) VBOs without duplicating vertex data.
 */
class LayerRun(
    val part: GcodePart,
    val tool: Int,
    val speedBucket: Int,
    /** Starting vertex index inside the matching bucket's layer slice (always a multiple of 18). */
    val vertexOffset: Int,
    /** Number of vertices in this run (always a multiple of 18). */
    val vertexCount: Int,
)

/**
 * Static safety metrics harvested during the single streaming preview parse pass,
 * consumed by [GcodeSafetyValidator] before export or print.
 */
data class GcodeSafetyMetrics(
    val maxNozzleTempC: Float? = null,
    val minNozzleTempC: Float? = null,
    val maxBedTempC: Float? = null,
    val hasStartMacro: Boolean = false,
    val malformedCoordCount: Int = 0,
)

class GcodeLayer(
    val index: Int,
    val z: Float,
    val parts: List<PartGeometry>,
    /** Non-extruding travel line segments (pairs of XYZ vertices = 6 floats per move). */
    val travelVertices: FloatArray = FloatArray(0),
    /** Chronological draw spans across [parts] for within-layer nozzle-path scrubbing. */
    val runs: List<LayerRun> = emptyList(),
    /**
     * 1-based number of this layer in the G-code itself. Differs from [index] + 1 when the
     * preview of a very large file keeps only every Nth layer.
     */
    val sourceLayer: Int = index + 1,
)

class GcodePreview(
    val layers: List<GcodeLayer>,
    val minX: Float, val minY: Float,
    val maxX: Float, val maxY: Float,
    val maxZ: Float,
    /**
     * Per-tool filament colours (`#RRGGBB`, index = tool index T0..TN) parsed from
     * `; filament_colour = ...` in the G-code header/footer.
     */
    val filamentColors: List<String> = emptyList(),
    /** Observed min/max extrusion speed in mm/s across the print (null if no F feedrates). */
    val minSpeedMmS: Float? = null,
    val maxSpeedMmS: Float? = null,
    /** Average observed speed in mm/s per speed bucket (length 8; NaN if bucket unused). */
    val speedBucketMeans: FloatArray = FloatArray(0),
    /** Static safety metrics collected during parsing. */
    val safetyMetrics: GcodeSafetyMetrics = GcodeSafetyMetrics(),
    /**
     * Number of printed layers in the G-code itself. Larger than `layers.size` when the
     * preview of a very large file keeps only every Nth layer.
     */
    val sourceLayerCount: Int = layers.size,
    /** Largest layer stride used: 1 when every layer of the G-code is drawn. */
    val layerStride: Int = 1,
    /**
     * True when the last drawn layer is the top of the print. False only when the geometry
     * cap ran out, or a file without a layer count in its header ended between drawn layers.
     */
    val topDrawn: Boolean = true,
) {
    val centerX get() = (minX + maxX) / 2f
    val centerY get() = (minY + maxY) / 2f
    val centerZ get() = maxZ / 2f
    val maxRadius: Float
        get() {
            val hx = (maxX - minX) / 2f
            val hy = (maxY - minY) / 2f
            val hz = maxZ / 2f
            return max(1f, sqrt(hx * hx + hy * hy + hz * hz))
        }
}

class GcodeStats(
    val estimatedSeconds: Long?,
    val filamentMm: Float?,
    val filamentGrams: Float?,
    val layerCount: Int?,
    val filamentType: String?,
    val filamentColor: String?,
    val nozzleDiameter: Float?,
) {
    val estimatedTimeLabel: String?
        get() {
            val s = estimatedSeconds ?: return null
            val h = s / 3600
            val m = (s % 3600) / 60
            val sec = s % 60
            return when {
                h > 0 -> world.yemyat.slicepilot.AppStrings.get(world.yemyat.slicepilot.R.string.ui_duration_h_m_s, h, m, sec)
                m > 0 -> world.yemyat.slicepilot.AppStrings.get(world.yemyat.slicepilot.R.string.ui_duration_m_s, m, sec)
                else -> world.yemyat.slicepilot.AppStrings.get(world.yemyat.slicepilot.R.string.ui_duration_s, sec)
            }
        }
}

object GcodePreviewParser {
    private const val MAX_SEGMENTS_PER_LAYER = 60000
    private const val MAX_TRAVEL_SEGMENTS_PER_LAYER = 8000
    private const val MAX_TRAVEL_FLOATS = 1_500_000L
    private const val TRAVEL_Z_LIFT = 0.04f

    const val SPEED_BUCKET_COUNT = 8
    private val SPEED_THRESHOLDS_MMS = floatArrayOf(30f, 60f, 100f, 150f, 220f, 300f, 400f)

    // Target (~32 MB) and hard (~48 MB) caps on preview geometry across all layers.
    // Large G-code files adapt their level of detail (dropping hidden infill / inner walls,
    // coalescing sub-millimetre sculpted segments, and only striding layers on extreme files)
    // proportionally to file size and parse rate so 100% of the model's height always renders
    // without OOMing or cutting off the upper half.
    private const val TARGET_FLOATS = 8L * 1024 * 1024
    private const val MAX_HARD_FLOATS = 12L * 1024 * 1024

    // From LOD 4 up every level doubles the layer stride (2, 4, 8, ...), so a file of any
    // size can be thinned enough to fit the hard cap instead of being cut off at the top.
    private const val MAX_LOD_LEVEL = 12

    // Header lines the SlicePilot engine writes next to `; total layer number` (see
    // GCodeProcessor::run_post_process): the number of extrusion segments in the file, and
    // how many are drawn at LOD 3, which drops hidden features and merges short moves. With
    // them the stride is chosen once, before the first move, instead of being raised part way
    // up the print.
    private const val HEADER_SEGMENTS = "SLICEPILOT_PREVIEW_SEGMENTS:"
    private const val HEADER_SHELL_SEGMENTS = "SLICEPILOT_PREVIEW_SHELL_SEGMENTS:"

    // Near the top of a strided print every layer is built, and the newest one that falls
    // between drawn layers is held back, so the last layer is always drawn. The margin
    // covers a header layer count that is a few layers above what the parser sees.
    private const val TOP_STRETCH_SLACK_LAYERS = 8

    private data class BucketKey(
        val part: GcodePart,
        val tool: Int,
        val speedBucket: Int,
    )

    private class MutableLayerRun(
        val part: GcodePart,
        val tool: Int,
        val speedBucket: Int,
        val vertexOffset: Int,
        var vertexCount: Int,
    )

    internal fun speedBucketFor(speedMmS: Float): Int {
        if (speedMmS <= 0f) return -1
        for (i in SPEED_THRESHOLDS_MMS.indices) {
            if (speedMmS < SPEED_THRESHOLDS_MMS[i]) return i
        }
        return SPEED_BUCKET_COUNT - 1
    }

    fun parseStats(file: File): GcodeStats {
        var est: Long? = null
        var mm: Float? = null
        var grams: Float? = null
        var layers: Int? = null
        var ftype: String? = null
        var fcolor: String? = null
        var nozzle: Float? = null
        file.bufferedReader().useLines { lines ->
            for (raw in lines) {
                if (raw.isEmpty() || raw[0] != ';') {
                    if (est != null && mm != null && grams != null && layers != null && ftype != null && fcolor != null && nozzle != null) break
                    continue
                }
                val line = raw.trimStart(';', ' ')
                when {
                    line.startsWith("LAYER_COUNT:") -> layers = line.substringAfter(':').trim().toIntOrNull()
                    line.startsWith("total layer number:") && layers == null -> layers = line.substringAfter(':').trim().toIntOrNull()
                    line.startsWith("estimated printing time") -> est = parseTimeLabel(line.substringAfter('=').trim())
                    line.startsWith("model printing time:") && est == null -> {
                        val totalPart = line.substringAfter("total estimated time:", line.substringAfter("model printing time:")).substringBefore(';').trim()
                        est = parseTimeLabel(totalPart)
                    }
                    line.startsWith("filament used [mm]") -> mm = parseFloatSum(line.substringAfter('=').trim())
                    line.startsWith("total filament used [g]") -> grams = parseFloatSum(line.substringAfter('=').trim())
                    line.startsWith("filament used [g]") && grams == null -> grams = parseFloatSum(line.substringAfter('=').trim())
                    line.startsWith("filament_type") -> ftype = line.substringAfter('=').trim()
                    isFilamentColourKey(line) -> fcolor = line.substringAfter('=').trim().ifBlank { null }
                    line.startsWith("nozzle_diameter") -> nozzle = FastFloatParser.parseOrNull(line.substringAfter('=').trim().substringBefore(',').substringBefore(';'))
                }
                if (est != null && mm != null && grams != null && layers != null && ftype != null && fcolor != null && nozzle != null) break
            }
        }
        return GcodeStats(est, mm, grams, layers, ftype, fcolor, nozzle)
    }

    private fun parseFloatSum(raw: String): Float? {
        val vals =
            raw
                .split(',', ';', '|')
                .mapNotNull { FastFloatParser.parseOrNull(it) }
        return if (vals.isNotEmpty()) vals.sum() else null
    }

    /**
     * True for the `filament_colour = #..;#..` config line and nothing else. The config footer
     * also carries `filament_colour_type = 1;1` right after it (alphabetical order), and a prefix
     * match let that line overwrite the real colours with "1", so every tool fell back to the
     * default colour and multi-colour G-code previewed in one colour.
     */
    internal fun isFilamentColourKey(line: String): Boolean {
        val eq = line.indexOf('=')
        if (eq <= 0) return false
        val key = line.substring(0, eq).trim()
        return key.equals("filament_colour", ignoreCase = true) || key.equals("filament_color", ignoreCase = true)
    }

    internal fun parseColorList(raw: String): List<String> =
        raw
            .split(';', '|', ',')
            .map { it.trim().trim('"') }
            .filter { it.isNotEmpty() }

    private fun parseTimeLabel(s: String): Long? {
        var total = 0L
        var num = StringBuilder()
        for (c in s) {
            if (c.isDigit()) num.append(c)
            else if (num.isNotEmpty()) {
                val v = num.toString().toLongOrNull() ?: return null
                when (c) {
                    'h' -> total += v * 3600
                    'm' -> total += v * 60
                    's' -> total += v
                    else -> return null
                }
                num = StringBuilder()
            }
        }
        return if (total > 0) total else null
    }

    fun parse(
        file: File,
        defaultWidth: Float = 0.45f,
        /** Geometry cap in floats. Tests pass a small one so a small fixture exercises the LOD logic. */
        maxFloats: Long = MAX_HARD_FLOATS,
        progress: ((Float) -> Unit)? = null,
    ): GcodePreview {
        val hardFloats = maxFloats.coerceAtLeast(54L)
        val targetFloats = hardFloats * TARGET_FLOATS / MAX_HARD_FLOATS
        // Byte thresholds below were tuned for the default cap; they shrink with a smaller one.
        val capScale = hardFloats.toDouble() / MAX_HARD_FLOATS
        val total = if (file.exists()) file.length().coerceAtLeast(1) else 1
        val layerVerts = LinkedHashMap<BucketKey, FloatBuf>()
        val travelBuf = FloatBuf(256)
        val layerRuns = ArrayList<MutableLayerRun>()
        val layers = ArrayList<GcodeLayer>()
        var x = 0f; var y = 0f; var z = 0f; var e = 0f
        var layerZ = 0f
        var width = defaultWidth
        var part = GcodePart.PERIMETER
        var tool = 0
        var filamentColors = emptyList<String>()
        var layerIndex = 0
        var rawLayerIndex = 0
        var sawExtrusionInLayer = false
        var sawAnyExtrusion = false
        var thickness = 0.2f
        var relativePositioning = false
        var relativeExtrusion = false
        var seenLayerMarker = false
        var inCustomFeature = false
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var maxZ = 0f
        var read = 0L
        var totalFloats = 0L
        var bufferedFloats = 0L
        var travelFloats = 0L

        // Feedrate / speed tracking (mm/s) for Speed preview mode.
        var currentSpeedMmS = -1f
        var minSpeedMmS = Float.MAX_VALUE
        var maxSpeedMmS = -Float.MAX_VALUE
        val bucketSpeedSum = DoubleArray(SPEED_BUCKET_COUNT)
        val bucketSpeedCount = LongArray(SPEED_BUCKET_COUNT)

        // Static safety metrics collected in the same streaming pass.
        var maxNozzleTempC: Float? = null
        var minNozzleTempC: Float? = null
        var maxBedTempC: Float? = null
        var hasStartMacro = false
        var malformedCoordCount = 0

        // Estimate initial LOD from file size (~32 bytes per G1 extrusion line -> 54 floats).
        val estFloats = total * 54L / 32L
        var lodLevel = initialLodLevel(estFloats, targetFloats)
        val warmupBytes = max((512L * 1024L * capScale).toLong(), total / 12L)
        val lodCheckStep = max((256L * 1024L * capScale).toLong(), total / 16L)
        var nextLodCheckByte = warmupBytes
        // Geometry and bytes consumed when the current LOD level started: the rate since
        // then projects whether the rest of the file fits what is left of the hard cap.
        val lodRateWindow = max((128L * 1024L * capScale).toLong(), total / 128L)
        var lodMarkRead = 0L
        var lodMarkFloats = 0L
        var lodMarkRawLayer = 0
        var lodMarkLevel = lodLevel

        // Header counts (see HEADER_SEGMENTS) and the plan made from them.
        var headerLayerCount = 0
        var headerSegments = -1L
        var headerShellSegments = -1L
        var planDone = false
        var planned = false
        var plannedStride = 1
        // Geometry the plan expects at most; drawing more means a header count was too low.
        var plannedFloats = 0L
        var maxStrideUsed = 1
        var budgetExhausted = false
        var topCovered = true
        // Newest layer built in the top stretch that fell between drawn layers.
        var pendingTop: GcodeLayer? = null

        // Polyline coalescing state for LOD >= 1 (merges tiny sculpted segments along a wall).
        var hasAnchor = false
        var anchorX = 0f; var anchorY = 0f; var anchorZ = 0f
        var anchorAccumLen = 0f

        fun currentMinSegLen(): Float {
            val base =
                when (lodLevel) {
                    0 -> 0f
                    1 -> 0.35f
                    2 -> 0.6f
                    3 -> 1.0f
                    4 -> 1.6f
                    else -> 2.5f
                }
            // Tree/organic supports have many tiny circular arcs; slightly coarser
            // coalescing at higher LOD keeps all supports visible without blowing the
            // geometry budget.
            return if (part == GcodePart.SUPPORT && lodLevel >= 3) base * 1.35f else base
        }

        fun currentLayerStride(): Int =
            plannedStride * (if (lodLevel <= 3) 1 else 1 shl (lodLevel - 3))

        /** True for the layers near the top that are all built so the last one can be drawn. */
        fun inTopStretch(stride: Int): Boolean =
            stride > 1 && headerLayerCount > 0 &&
                rawLayerIndex >= headerLayerCount - stride - TOP_STRETCH_SLACK_LAYERS

        /**
         * Picks the level of detail and one layer stride for the whole print from the
         * header counts, before the first move is kept. Without them the level stays the
         * file-size guess and is adjusted while parsing.
         */
        fun planFromHeader() {
            planDone = true
            if (headerSegments <= 0L) return
            val allFloats = headerSegments * 54L
            val shellFloats = (if (headerShellSegments >= 0L) min(headerShellSegments, headerSegments) else headerSegments) * 54L
            // Leave room for arcs, which the preview may split finer than the slicer counted.
            val usable = hardFloats * 9L / 10L
            planned = true
            plannedStride = 1
            lodLevel =
                when {
                    allFloats <= targetFloats -> 0
                    allFloats <= usable -> 1
                    // LOD 2 merges fewer short moves than the LOD 3 count: up to twice the geometry.
                    shellFloats * 2L <= usable -> 2
                    else -> 3
                }
            if (shellFloats > usable) {
                plannedStride = ((shellFloats + usable - 1L) / usable).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            }
            plannedFloats =
                when (lodLevel) {
                    0, 1 -> allFloats
                    2 -> shellFloats * 2L
                    else -> shellFloats / plannedStride
                }
            lodMarkLevel = lodLevel
        }

        fun keepCurrentFeature(): Boolean {
            if (inCustomFeature && lodLevel >= 1) return false
            return when (lodLevel) {
                0 -> true
                1 -> part != GcodePart.INFILL
                // Always keep exterior-visible features — including supports, support
                // interfaces, overhangs, bridges, brims, and prime towers — at every LOD
                // level so large models never lose key visual features.
                else -> part == GcodePart.PERIMETER ||
                    part == GcodePart.OVERHANG || part == GcodePart.BRIDGE ||
                    part == GcodePart.TOP_SHELL || part == GcodePart.BOTTOM_SHELL ||
                    part == GcodePart.SUPPORT || part == GcodePart.SUPPORT_INTERFACE ||
                    part == GcodePart.OTHER
            }
        }

        fun emitSegment(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float) {
            if (totalFloats + bufferedFloats + 54L > hardFloats) {
                budgetExhausted = true
                return
            }
            val dx = x1 - x0; val dy = y1 - y0
            val len = sqrt(dx * dx + dy * dy)
            if (len <= 1e-4f) return
            layerZ = z1
            val bucket = speedBucketFor(currentSpeedMmS)
            if (bucket >= 0) {
                if (currentSpeedMmS < minSpeedMmS) minSpeedMmS = currentSpeedMmS
                if (currentSpeedMmS > maxSpeedMmS) maxSpeedMmS = currentSpeedMmS
                bucketSpeedSum[bucket] += currentSpeedMmS.toDouble()
                bucketSpeedCount[bucket]++
            }
            val key = BucketKey(part, tool, bucket)
            val verts = layerVerts.getOrPut(key) { FloatBuf() }
            if (verts.size / 54 >= MAX_SEGMENTS_PER_LAYER) return
            val vertOffsetInBucketLayer = verts.size / 3
            val ux = dx / len; val uy = dy / len
            val px = -uy * width * 0.5f; val py = ux * width * 0.5f
            // A drawn layer stands for the layers skipped below it; one held back for the
            // top only reaches down to the last drawn layer.
            val stride = currentLayerStride()
            val sinceDrawn = rawLayerIndex % stride
            val wallHeight = thickness * (if (sinceDrawn == 0) stride else sinceDrawn)
            val zb0 = z0 - wallHeight
            val zb1 = z1 - wallHeight
            // top face (normal +z)
            verts.add(x0 + px); verts.add(y0 + py); verts.add(z0)
            verts.add(x0 - px); verts.add(y0 - py); verts.add(z0)
            verts.add(x1 + px); verts.add(y1 + py); verts.add(z1)
            verts.add(x0 - px); verts.add(y0 - py); verts.add(z0)
            verts.add(x1 - px); verts.add(y1 - py); verts.add(z1)
            verts.add(x1 + px); verts.add(y1 + py); verts.add(z1)

            // +p side
            verts.add(x0 + px); verts.add(y0 + py); verts.add(z0)
            verts.add(x1 + px); verts.add(y1 + py); verts.add(z1)
            verts.add(x1 + px); verts.add(y1 + py); verts.add(zb1)
            verts.add(x0 + px); verts.add(y0 + py); verts.add(z0)
            verts.add(x1 + px); verts.add(y1 + py); verts.add(zb1)
            verts.add(x0 + px); verts.add(y0 + py); verts.add(zb0)

            // -p side
            verts.add(x0 - px); verts.add(y0 - py); verts.add(z0)
            verts.add(x1 - px); verts.add(y1 - py); verts.add(zb1)
            verts.add(x1 - px); verts.add(y1 - py); verts.add(z1)
            verts.add(x0 - px); verts.add(y0 - py); verts.add(z0)
            verts.add(x0 - px); verts.add(y0 - py); verts.add(zb0)
            verts.add(x1 - px); verts.add(y1 - py); verts.add(zb1)

            val lastRun = layerRuns.lastOrNull()
            if (lastRun != null &&
                lastRun.part == part &&
                lastRun.tool == tool &&
                lastRun.speedBucket == bucket &&
                lastRun.vertexOffset + lastRun.vertexCount == vertOffsetInBucketLayer
            ) {
                lastRun.vertexCount += 18
            } else {
                layerRuns.add(MutableLayerRun(part, tool, bucket, vertOffsetInBucketLayer, 18))
            }

            bufferedFloats += 54L
            minX = min(minX, min(x0, x1) - width); maxX = max(maxX, max(x0, x1) + width)
            minY = min(minY, min(y0, y1) - width); maxY = max(maxY, max(y0, y1) + width)
            maxZ = max(maxZ, max(z0, z1))
        }

        fun emitTravel(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float) {
            if (lodLevel >= 4 || inCustomFeature) return
            if (travelFloats + travelBuf.size + 6L > MAX_TRAVEL_FLOATS) return
            if (travelBuf.size / 6 >= MAX_TRAVEL_SEGMENTS_PER_LAYER) return
            val dx = x1 - x0; val dy = y1 - y0
            if (dx * dx + dy * dy < 0.0625f) return // ignore < 0.25mm micro-hops
            travelBuf.add(x0); travelBuf.add(y0); travelBuf.add(z0 + TRAVEL_Z_LIFT)
            travelBuf.add(x1); travelBuf.add(y1); travelBuf.add(z1 + TRAVEL_Z_LIFT)
        }

        fun flushAnchor() {
            if (!hasAnchor) return
            val segZ0 = if (abs(z - anchorZ) <= thickness * 2f) anchorZ else z
            emitSegment(anchorX, anchorY, segZ0, x, y, z)
            hasAnchor = false
            anchorAccumLen = 0f
        }

        fun clearBufferedLayer() {
            hasAnchor = false
            anchorAccumLen = 0f
            for (buf in layerVerts.values) {
                if (buf.size > 0) buf.takeArray()
            }
            if (travelBuf.size > 0) travelBuf.takeArray()
            layerRuns.clear()
            bufferedFloats = 0L
            sawExtrusionInLayer = false
            sawAnyExtrusion = false
            minSpeedMmS = Float.MAX_VALUE
            maxSpeedMmS = -Float.MAX_VALUE
            bucketSpeedSum.fill(0.0)
            bucketSpeedCount.fill(0L)
        }

        fun flushLayer() {
            flushAnchor()
            val layerStride = currentLayerStride()
            val isStrideLayer = rawLayerIndex % layerStride == 0
            val hadExtrusion = sawExtrusionInLayer
            sawExtrusionInLayer = false
            var hasData = false
            for (buf in layerVerts.values) {
                if (buf.size > 0) {
                    hasData = true
                    break
                }
            }
            val travelArr =
                if (hasData && travelBuf.size > 0) {
                    val arr = travelBuf.takeArray()
                    travelFloats += arr.size
                    arr
                } else {
                    if (travelBuf.size > 0) travelBuf.takeArray()
                    FloatArray(0)
                }
            if (hasData) {
                val parts = ArrayList<PartGeometry>(layerVerts.size)
                for ((key, verts) in layerVerts) {
                    if (verts.size == 0) continue
                    val arr = verts.takeArray()
                    if (isStrideLayer) totalFloats += arr.size
                    parts.add(PartGeometry(key.part, arr, key.tool, key.speedBucket))
                }
                val runsSnapshot =
                    if (layerRuns.isNotEmpty()) {
                        layerRuns.map { LayerRun(it.part, it.tool, it.speedBucket, it.vertexOffset, it.vertexCount) }
                    } else {
                        emptyList()
                    }
                layerRuns.clear()
                bufferedFloats = 0L
                if (parts.isNotEmpty()) {
                    if (isStrideLayer) {
                        layers.add(GcodeLayer(layerIndex, layerZ, parts, travelArr, runsSnapshot, rawLayerIndex + 1))
                        layerIndex++
                        pendingTop = null
                    } else {
                        // Not counted against the cap unless it turns out to be the top.
                        pendingTop = GcodeLayer(-1, layerZ, parts, travelArr, runsSnapshot, rawLayerIndex + 1)
                    }
                }
            } else {
                layerRuns.clear()
            }
            if (hadExtrusion) {
                topCovered = isStrideLayer || inTopStretch(layerStride)
                if (layerStride > maxStrideUsed) maxStrideUsed = layerStride
                rawLayerIndex++
                val sinceBytes = read - lodMarkRead
                val sinceFloats = totalFloats - lodMarkFloats
                val budgetLeft = hardFloats * 0.95 - totalFloats
                var projectedNeed =
                    if (sinceBytes > 0L) sinceFloats.toDouble() / sinceBytes * (total - read) else 0.0
                // Measured over whole stride cycles only: a span of k * stride layers holds
                // exactly k drawn ones, anything else over- or under-states the rate.
                val sinceLayers = rawLayerIndex - lodMarkRawLayer
                val stride = currentLayerStride()
                if ((planned || lodLevel >= 4) && lodLevel < MAX_LOD_LEVEL && sinceBytes >= lodRateWindow &&
                    sinceLayers >= 2 * stride && sinceLayers % stride == 0 &&
                    totalFloats >= (if (planned) plannedFloats else hardFloats / 4L) && projectedNeed > budgetLeft
                ) {
                    // The stride in use would run out of budget before the top of the print:
                    // thin as far as the rest of the file needs, in one step, rather than
                    // drop the remaining layers. With header counts this is only a safety
                    // net for a count that turned out too low, so it waits until the print
                    // outgrows the plan: a dense bottom alone must not change the stride.
                    if (lodLevel < 3) {
                        lodLevel = 3
                    } else {
                        while (projectedNeed > budgetLeft && lodLevel < MAX_LOD_LEVEL) {
                            lodLevel++
                            projectedNeed /= 2.0
                        }
                    }
                } else if (planned) {
                    // The plan already fits the cap; the file-size heuristics do not apply.
                } else if (totalFloats >= hardFloats * 92L / 100L && lodLevel < 5) {
                    lodLevel = 5
                } else if (totalFloats >= hardFloats * 80L / 100L && lodLevel < 4) {
                    lodLevel = 4
                } else if (read >= nextLodCheckByte && totalFloats > 0L && read > 0L) {
                    val projected = totalFloats.toDouble() * total.toDouble() / read.toDouble()
                    val allowBump =
                        when {
                            lodLevel < 3 -> projected > targetFloats * 1.25
                            lodLevel == 3 -> totalFloats > targetFloats * 55L / 100L && projected > targetFloats * 1.35
                            lodLevel == 4 -> totalFloats > targetFloats * 85L / 100L && projected > hardFloats * 0.95
                            else -> false
                        }
                    if (allowBump) {
                        lodLevel++
                    }
                    nextLodCheckByte = read + lodCheckStep
                }
                if (lodLevel != lodMarkLevel) {
                    lodMarkLevel = lodLevel
                    lodMarkRead = read
                    lodMarkFloats = totalFloats
                    lodMarkRawLayer = rawLayerIndex
                }
            }
        }

        fun emitArc(
            x0: Float, y0: Float, z0: Float,
            x1: Float, y1: Float, z1: Float,
            arcI: Float, arcJ: Float,
            clockwise: Boolean,
        ) {
            val cx = x0 + arcI
            val cy = y0 + arcJ
            val r = hypot((x0 - cx).toDouble(), (y0 - cy).toDouble())
            if (r < 1e-4) {
                emitSegment(x0, y0, z0, x1, y1, z1)
                return
            }
            val a0 = atan2((y0 - cy).toDouble(), (x0 - cx).toDouble())
            val a1 = atan2((y1 - cy).toDouble(), (x1 - cx).toDouble())
            val fullCircle = abs(x1 - x0) < 1e-4f && abs(y1 - y0) < 1e-4f
            var sweep =
                if (fullCircle) {
                    if (clockwise) -2.0 * PI else 2.0 * PI
                } else {
                    var s = a1 - a0
                    if (clockwise) {
                        if (s > 0.0) s -= 2.0 * PI
                        if (abs(s) < 1e-6) s = -2.0 * PI
                    } else {
                        if (s < 0.0) s += 2.0 * PI
                        if (abs(s) < 1e-6) s = 2.0 * PI
                    }
                    s
                }
            val arcLen = abs(sweep) * r
            val chordTarget = max(0.5, currentMinSegLen().toDouble())
            val steps = ceil(max(abs(sweep) / (PI / 12.0), arcLen / chordTarget)).toInt().coerceIn(2, 64)
            var px = x0; var py = y0; var pz = z0
            for (s in 1..steps) {
                val t = s.toDouble() / steps
                val ang = a0 + sweep * t
                val nx = if (s == steps) x1 else (cx + r * cos(ang)).toFloat()
                val ny = if (s == steps) y1 else (cy + r * sin(ang)).toFloat()
                val nz = if (s == steps) z1 else z0 + (z1 - z0) * t.toFloat()
                emitSegment(px, py, pz, nx, ny, nz)
                px = nx; py = ny; pz = nz
            }
        }

        file.bufferedReader().useLines { lines ->
            for (raw in lines) {
                read += raw.length + 1
                if (raw.isEmpty()) continue
                if (raw[0] == ';') {
                    val trimmed = raw.trimStart(';', ' ', '\t')
                    val trimmedUpper = trimmed.uppercase()
                    when {
                        !planDone && trimmedUpper.startsWith(HEADER_SEGMENTS) ->
                            headerSegments = trimmed.substringAfter(':').trim().toLongOrNull() ?: -1L
                        !planDone && trimmedUpper.startsWith(HEADER_SHELL_SEGMENTS) ->
                            headerShellSegments = trimmed.substringAfter(':').trim().toLongOrNull() ?: -1L
                        !planDone && (trimmedUpper.startsWith("TOTAL LAYER NUMBER:") || trimmedUpper.startsWith("LAYER_COUNT:")) ->
                            headerLayerCount = trimmed.substringAfter(':').trim().toIntOrNull() ?: 0
                        trimmedUpper.startsWith("HEIGHT:") -> {
                            val v = FastFloatParser.parseOrNull(trimmed.substringAfter(':'))
                            if (v != null && v in 0.02f..2.0f) thickness = v
                        }
                        trimmedUpper.startsWith("LAYER_HEIGHT:") -> {
                            val v = FastFloatParser.parseOrNull(trimmed.substringAfter(':'))
                            if (v != null && v in 0.02f..2.0f) thickness = v
                        }
                        trimmedUpper.startsWith("LAYER_HEIGHT") && "=" in trimmed -> {
                            val v = FastFloatParser.parseOrNull(trimmed.substringAfter('='))
                            if (v != null && v in 0.02f..2.0f) thickness = v
                        }
                        trimmedUpper.startsWith("WIDTH:") -> {
                            val v = FastFloatParser.parseOrNull(trimmed.substringAfter(':'))
                            if (v != null && v in 0.05f..3.0f) width = v
                        }
                        trimmedUpper.startsWith("LINE_WIDTH:") -> {
                            val v = FastFloatParser.parseOrNull(trimmed.substringAfter(':'))
                            if (v != null && v in 0.05f..3.0f) width = v
                        }
                    }
                    if (isFilamentColourKey(trimmed)) {
                        val parsed = parseColorList(trimmed.substringAfter('='))
                        if (parsed.isNotEmpty()) filamentColors = parsed
                    }
                    when {
                        isLayerChangeComment(trimmedUpper) -> {
                            if (!seenLayerMarker && layers.isEmpty() && isPreLayerZeroPurge(trimmedUpper, inCustomFeature)) {
                                clearBufferedLayer()
                                minX = Float.MAX_VALUE; minY = Float.MAX_VALUE
                                maxX = -Float.MAX_VALUE; maxY = -Float.MAX_VALUE
                                maxZ = 0f
                            } else {
                                flushLayer()
                            }
                            seenLayerMarker = true
                            inCustomFeature = false
                        }
                        trimmedUpper.startsWith("TYPE:") || trimmedUpper.startsWith("FEATURE:") -> {
                            flushAnchor()
                            val t = trimmed.substringAfter(':').trim().lowercase()
                            inCustomFeature = (t == "custom")
                            part = classifyFeature(t)
                        }
                    }
                    continue
                }
                // Scan the G-code command and coordinate tokens directly on `raw` (up to ';')
                // without `split()`, `substring()`, or Kotlin's regex-backed `toFloatOrNull()`.
                val semiIdx = raw.indexOf(';')
                val cmdEnd = if (semiIdx >= 0) semiIdx else raw.length
                var pos = 0
                while (pos < cmdEnd && raw[pos] <= ' ') pos++
                if (pos >= cmdEnd) continue
                val opStart = pos
                while (pos < cmdEnd && raw[pos] > ' ') pos++
                val opLen = pos - opStart
                val op0 = raw[opStart].uppercaseChar()

                if (op0 == 'T' && opLen > 1) {
                    var parsedTool = 0
                    var allDigits = true
                    for (k in opStart + 1 until pos) {
                        val c = raw[k]
                        if (c in '0'..'9') {
                            parsedTool = parsedTool * 10 + (c - '0')
                        } else {
                            allDigits = false
                            break
                        }
                    }
                    if (allDigits) {
                        flushAnchor()
                        tool = parsedTool
                        continue
                    }
                }
                if (opLen == 3 && op0 == 'G' && raw[opStart + 1] == '9') {
                    val op2 = raw[opStart + 2]
                    if (op2 == '0') { relativePositioning = false; continue }
                    if (op2 == '1') { relativePositioning = true; continue }
                    if (op2 == '2') {
                        flushAnchor()
                        while (pos < cmdEnd) {
                            while (pos < cmdEnd && raw[pos] <= ' ') pos++
                            val tokStart = pos
                            while (pos < cmdEnd && raw[pos] > ' ') pos++
                            if (pos - tokStart < 2) continue
                            val axis = raw[tokStart].uppercaseChar()
                            if (axis != 'X' && axis != 'Y' && axis != 'Z' && axis != 'E') continue
                            val v = FastFloatParser.parseOrNaN(raw, tokStart + 1, pos)
                            if (v.isNaN()) continue
                            when (axis) {
                                'X' -> x = v
                                'Y' -> y = v
                                'Z' -> z = v
                                'E' -> e = v
                            }
                        }
                        continue
                    }
                }
                if (opLen == 3 && op0 == 'M' && raw[opStart + 1] == '8') {
                    val op2 = raw[opStart + 2]
                    if (op2 == '2') { relativeExtrusion = false; continue }
                    if (op2 == '3') { relativeExtrusion = true; continue }
                }
                if (opLen == 4 && op0 == 'M') {
                    val c1 = raw[opStart + 1]
                    val c2 = raw[opStart + 2]
                    val c3 = raw[opStart + 3]
                    val isNozzle = c1 == '1' && c2 == '0' && (c3 == '4' || c3 == '9')
                    val isBed = c1 == '1' && (c2 == '4' || c2 == '9') && c3 == '0'
                    if (isNozzle || isBed) {
                        while (pos < cmdEnd) {
                            while (pos < cmdEnd && raw[pos] <= ' ') pos++
                            val tokStart = pos
                            while (pos < cmdEnd && raw[pos] > ' ') pos++
                            if (pos - tokStart < 2) continue
                            if (raw[tokStart].uppercaseChar() == 'S') {
                                val temp = FastFloatParser.parseOrNaN(raw, tokStart + 1, pos)
                                if (!temp.isNaN() && temp > 0f) {
                                    if (isNozzle) {
                                        if (maxNozzleTempC == null || temp > maxNozzleTempC!!) maxNozzleTempC = temp
                                        if (minNozzleTempC == null || temp < minNozzleTempC!!) minNozzleTempC = temp
                                    } else {
                                        if (maxBedTempC == null || temp > maxBedTempC!!) maxBedTempC = temp
                                    }
                                }
                            }
                        }
                        continue
                    }
                }
                // Anycubic start command (Kobra 3 / S1 / X): `G9111 bedTemp=60 extruderTemp=220`.
                if (opLen == 5 && op0 == 'G' && raw.regionMatches(opStart + 1, "9111", 0, 4)) {
                    while (pos < cmdEnd) {
                        while (pos < cmdEnd && raw[pos] <= ' ') pos++
                        val tokStart = pos
                        while (pos < cmdEnd && raw[pos] > ' ') pos++
                        val eq = raw.indexOf('=', tokStart).takeIf { it in tokStart until pos } ?: continue
                        val temp = FastFloatParser.parseOrNaN(raw, eq + 1, pos)
                        if (temp.isNaN() || temp <= 0f) continue
                        val key = raw.substring(tokStart, eq)
                        if (key.equals("extruderTemp", ignoreCase = true)) {
                            if (maxNozzleTempC == null || temp > maxNozzleTempC!!) maxNozzleTempC = temp
                            if (minNozzleTempC == null || temp < minNozzleTempC!!) minNozzleTempC = temp
                        } else if (key.equals("bedTemp", ignoreCase = true)) {
                            if (maxBedTempC == null || temp > maxBedTempC!!) maxBedTempC = temp
                        }
                    }
                    continue
                }
                if (!hasStartMacro && opLen == 11 && (op0 == 'P' || op0 == 'S')) {
                    val opStr = raw.substring(opStart, pos).uppercase()
                    if (opStr == "PRINT_START" || opStr == "START_PRINT") {
                        hasStartMacro = true
                        continue
                    }
                }
                if (opLen != 2 || op0 != 'G') continue
                val gNum = raw[opStart + 1]
                val isG1 = gNum == '1'
                val isLinear = isG1 || gNum == '0'
                val isArc = gNum == '2' || gNum == '3'
                if (!isLinear && !isArc) continue

                var nx = x; var ny = y; var nz = z; var ne = e
                var arcI = 0f; var arcJ = 0f
                var hasE = false; var hasIJ = false
                while (pos < cmdEnd) {
                    while (pos < cmdEnd && raw[pos] <= ' ') pos++
                    val tokStart = pos
                    while (pos < cmdEnd && raw[pos] > ' ') pos++
                    if (pos - tokStart < 2) continue
                    val axis = raw[tokStart].uppercaseChar()
                    if (axis != 'X' && axis != 'Y' && axis != 'Z' && axis != 'E' && axis != 'I' && axis != 'J' && axis != 'F') continue
                    val v = FastFloatParser.parseOrNaN(raw, tokStart + 1, pos)
                    if (v.isNaN()) {
                        malformedCoordCount++
                        continue
                    }
                    when (axis) {
                        'X' -> nx = if (relativePositioning) x + v else v
                        'Y' -> ny = if (relativePositioning) y + v else v
                        'Z' -> nz = if (relativePositioning) z + v else v
                        'E' -> { ne = v; hasE = true }
                        'I' -> { arcI = v; hasIJ = true }
                        'J' -> { arcJ = v; hasIJ = true }
                        'F' -> if (v > 0f && v <= 120_000f) currentSpeedMmS = v / 60f
                    }
                }
                val extruding = hasE && if (relativeExtrusion) ne > 1e-6f else ne > e + 1e-6f
                if (extruding) {
                    sawExtrusionInLayer = true
                    sawAnyExtrusion = true
                    if (!planDone) planFromHeader()
                }
                val stride = currentLayerStride()
                val wanted =
                    extruding &&
                        (rawLayerIndex % stride == 0 || inTopStretch(stride)) &&
                        keepCurrentFeature()
                val keepMove = wanted && (totalFloats + bufferedFloats + 54L <= hardFloats)
                if (wanted && !keepMove) budgetExhausted = true
                if (keepMove) {
                    if (isG1) {
                        val minLen = currentMinSegLen()
                        if (minLen <= 0f) {
                            val segZ0 = if (abs(nz - z) <= thickness * 2f) z else nz
                            emitSegment(x, y, segZ0, nx, ny, nz)
                        } else {
                            if (!hasAnchor) {
                                anchorX = x; anchorY = y; anchorZ = z
                                anchorAccumLen = 0f
                                hasAnchor = true
                            }
                            anchorAccumLen += sqrt((nx - x) * (nx - x) + (ny - y) * (ny - y))
                            val dxA = nx - anchorX; val dyA = ny - anchorY
                            if (dxA * dxA + dyA * dyA >= minLen * minLen || anchorAccumLen >= minLen * 1.5f) {
                                val segZ0 = if (abs(nz - anchorZ) <= thickness * 2f) anchorZ else nz
                                emitSegment(anchorX, anchorY, segZ0, nx, ny, nz)
                                anchorX = nx; anchorY = ny; anchorZ = nz
                                anchorAccumLen = 0f
                            }
                        }
                    } else if (isArc) {
                        flushAnchor()
                        val segZ0 = if (abs(nz - z) <= thickness * 2f) z else nz
                        if (hasIJ) {
                            emitArc(x, y, segZ0, nx, ny, nz, arcI, arcJ, clockwise = gNum == '2')
                        } else {
                            emitSegment(x, y, segZ0, nx, ny, nz)
                        }
                    }
                } else {
                    flushAnchor()
                    if (!extruding && isLinear && sawAnyExtrusion && rawLayerIndex % stride == 0) {
                        val segZ0 = if (abs(nz - z) <= thickness * 4f) z else nz
                        emitTravel(x, y, segZ0, nx, ny, nz)
                    }
                }
                x = nx; y = ny; z = nz
                e = if (relativeExtrusion) 0f else ne
                if (read % 262144L < (raw.length + 1).toLong()) progress?.invoke(read.toFloat() / total)
            }
        }
        flushLayer()
        pendingTop?.let { top ->
            // The print ended between drawn layers: add the held-back top layer.
            for (part in top.parts) totalFloats += part.vertices.size
            layers.add(GcodeLayer(layerIndex, top.z, top.parts, top.travelVertices, top.runs, top.sourceLayer))
            layerIndex++
        }
        if (minX > maxX) { minX = 0f; maxX = 1f; minY = 0f; maxY = 1f }
        val bucketMeans =
            FloatArray(SPEED_BUCKET_COUNT) { b ->
                if (bucketSpeedCount[b] > 0L) (bucketSpeedSum[b] / bucketSpeedCount[b]).toFloat() else Float.NaN
            }
        val observedMinSpeed = if (minSpeedMmS <= maxSpeedMmS) minSpeedMmS else null
        val observedMaxSpeed = if (minSpeedMmS <= maxSpeedMmS) maxSpeedMmS else null
        return GcodePreview(
            layers = layers,
            minX = minX,
            minY = minY,
            maxX = maxX,
            maxY = maxY,
            maxZ = maxZ,
            filamentColors = filamentColors,
            minSpeedMmS = observedMinSpeed,
            maxSpeedMmS = observedMaxSpeed,
            speedBucketMeans = bucketMeans,
            safetyMetrics =
                GcodeSafetyMetrics(
                    maxNozzleTempC = maxNozzleTempC,
                    minNozzleTempC = minNozzleTempC,
                    maxBedTempC = maxBedTempC,
                    hasStartMacro = hasStartMacro,
                    malformedCoordCount = malformedCoordCount,
                ),
            sourceLayerCount = max(rawLayerIndex, layers.size),
            layerStride = maxStrideUsed,
            topDrawn = topCovered && !budgetExhausted,
        )
    }

    internal fun initialLodLevel(estFloats: Long, targetFloats: Long = TARGET_FLOATS): Int =
        when {
            estFloats <= targetFloats -> 0
            estFloats <= targetFloats * 2L -> 1
            estFloats <= targetFloats * 4L -> 2
            estFloats <= targetFloats * 10L -> 3
            else -> 4
        }

    private fun isLayerChangeComment(trimmedUpper: String): Boolean {
        if ("LAYER_CHANGE" in trimmedUpper || "CHANGE_LAYER" in trimmedUpper) return true
        if (trimmedUpper.startsWith("LAYER:") || trimmedUpper.startsWith("LAYER ")) {
            val rest = trimmedUpper.substring(6).trim()
            return rest.isNotEmpty() && (rest[0].isDigit() || rest[0] == '-')
        }
        return false
    }

    private fun isPreLayerZeroPurge(trimmedUpper: String, inCustomFeature: Boolean): Boolean {
        if (inCustomFeature) return true
        if (trimmedUpper.startsWith("LAYER:") || trimmedUpper.startsWith("LAYER ")) {
            return trimmedUpper.substring(6).trim() == "0"
        }
        return false
    }

    private fun classifyFeature(t: String): GcodePart =
        when {
            "support" in t && "interface" in t -> GcodePart.SUPPORT_INTERFACE
            "support" in t -> GcodePart.SUPPORT
            "overhang" in t -> GcodePart.OVERHANG
            "bridge" in t -> GcodePart.BRIDGE
            "top" in t && ("surface" in t || "shell" in t) -> GcodePart.TOP_SHELL
            "bottom" in t && ("surface" in t || "shell" in t) -> GcodePart.BOTTOM_SHELL
            "infill" in t -> GcodePart.INFILL
            ("inner" in t || "internal" in t) && ("wall" in t || "perimeter" in t) -> GcodePart.INNER_WALL
            "perimeter" in t || "wall" in t -> GcodePart.PERIMETER
            else -> GcodePart.OTHER
        }

    private class FloatBuf(private val initialCapacity: Int = 4096) {
        private var data = FloatArray(initialCapacity)
        var size = 0
            private set

        fun add(value: Float) {
            ensureCapacity(1)
            data[size++] = value
        }

        fun addTriple(x: Float, y: Float, z: Float, count: Int) {
            ensureCapacity(count * 3)
            var i = 0
            while (i < count) {
                data[size++] = x
                data[size++] = y
                data[size++] = z
                i++
            }
        }

        /**
         * Returns the buffered values and resets the buffer. If the internal
         * array is an exact fit it is adopted (no copy), keeping the memory
         * peak of a layer flush at one array instead of two.
         */
        fun takeArray(): FloatArray {
            val out = if (size == data.size) data else data.copyOf(size)
            data = FloatArray(initialCapacity)
            size = 0
            return out
        }

        private fun ensureCapacity(extra: Int) {
            val required = size + extra
            if (required <= data.size) return
            var newCapacity = data.size * 2
            if (newCapacity < required) newCapacity = required
            data = data.copyOf(newCapacity)
        }
    }

    fun lineTypeColor(part: GcodePart): FloatArray =
        when (part) {
            GcodePart.PERIMETER -> floatArrayOf(0.95f, 0.49f, 0.14f) // Vivid orange (outer wall)
            GcodePart.INNER_WALL -> floatArrayOf(0.91f, 0.72f, 0.29f) // Warm gold (inner wall)
            GcodePart.OVERHANG -> floatArrayOf(0.15f, 0.39f, 0.92f) // Royal blue (overhang)
            GcodePart.BRIDGE -> floatArrayOf(0.02f, 0.71f, 0.83f) // Cyan (bridge)
            GcodePart.INFILL -> floatArrayOf(0.85f, 0.27f, 0.24f) // Brick red (infill)
            GcodePart.TOP_SHELL -> floatArrayOf(0.55f, 0.36f, 0.96f) // Purple (top surface)
            GcodePart.BOTTOM_SHELL -> floatArrayOf(0.08f, 0.72f, 0.65f) // Teal (bottom surface)
            GcodePart.SUPPORT -> floatArrayOf(0.18f, 0.72f, 0.35f) // Emerald green (support)
            GcodePart.SUPPORT_INTERFACE -> floatArrayOf(0.95f, 0.55f, 0.15f) // Amber (support interface)
            GcodePart.TRAVEL -> floatArrayOf(0.22f, 0.74f, 0.97f) // Sky blue (travel)
            GcodePart.OTHER -> floatArrayOf(0.45f, 0.52f, 0.62f) // Slate (brim/skirt/tower)
        }

    fun lineTypeLabel(part: GcodePart): String =
        when (part) {
            GcodePart.PERIMETER -> AppStrings.get(R.string.sys_line_outer_wall)
            GcodePart.INNER_WALL -> AppStrings.get(R.string.sys_line_inner_wall)
            GcodePart.OVERHANG -> AppStrings.get(R.string.sys_line_overhang)
            GcodePart.BRIDGE -> AppStrings.get(R.string.sys_line_bridge)
            GcodePart.INFILL -> AppStrings.get(R.string.sys_line_infill)
            GcodePart.TOP_SHELL -> AppStrings.get(R.string.sys_line_top)
            GcodePart.BOTTOM_SHELL -> AppStrings.get(R.string.sys_line_bottom)
            GcodePart.SUPPORT -> AppStrings.get(R.string.support)
            GcodePart.SUPPORT_INTERFACE -> AppStrings.get(R.string.sys_line_interface)
            GcodePart.TRAVEL -> AppStrings.get(R.string.travel)
            GcodePart.OTHER -> AppStrings.get(R.string.sys_line_other)
        }

    /**
     * Maps a normalized speed t in [0, 1] onto a 5-stop perceptual blue → cyan → green →
     * amber → red ramp that stays readable on both light and dark preview backgrounds.
     */
    fun speedRampColor(t: Float): FloatArray {
        val c = t.coerceIn(0f, 1f)
        val stops =
            arrayOf(
                floatArrayOf(0.15f, 0.35f, 0.88f),
                floatArrayOf(0.06f, 0.72f, 0.82f),
                floatArrayOf(0.20f, 0.78f, 0.36f),
                floatArrayOf(0.95f, 0.74f, 0.14f),
                floatArrayOf(0.92f, 0.24f, 0.22f),
            )
        val scaled = c * (stops.size - 1)
        val idx = scaled.toInt().coerceIn(0, stops.size - 2)
        val f = scaled - idx
        val a = stops[idx]
        val b = stops[idx + 1]
        return floatArrayOf(
            a[0] + (b[0] - a[0]) * f,
            a[1] + (b[1] - a[1]) * f,
            a[2] + (b[2] - a[2]) * f,
        )
    }

    fun speedColorForBucket(
        speedBucket: Int,
        preview: GcodePreview,
    ): FloatArray {
        val minS = preview.minSpeedMmS
        val maxS = preview.maxSpeedMmS
        if (speedBucket < 0 || minS == null || maxS == null) {
            return floatArrayOf(0.20f, 0.78f, 0.36f)
        }
        val span = maxS - minS
        if (span < 1f) return floatArrayOf(0.20f, 0.78f, 0.36f)
        val mean = preview.speedBucketMeans.getOrNull(speedBucket)
        val speed =
            if (mean != null && !mean.isNaN()) {
                mean
            } else if (speedBucket < SPEED_THRESHOLDS_MMS.size) {
                SPEED_THRESHOLDS_MMS[speedBucket]
            } else {
                maxS
            }
        return speedRampColor((speed - minS) / span)
    }

    fun colorFor(
        part: GcodePart,
        tool: Int = 0,
        filamentColors: List<String> = emptyList(),
    ): FloatArray =
        when (part) {
            GcodePart.SUPPORT -> floatArrayOf(0.18f, 0.72f, 0.35f)
            GcodePart.SUPPORT_INTERFACE -> floatArrayOf(0.95f, 0.55f, 0.15f)
            GcodePart.TRAVEL -> floatArrayOf(0.22f, 0.74f, 0.97f)
            else -> parseColorHex(filamentColors.getOrNull(tool)) ?: lineTypeColor(part)
        }

    fun parseColorHex(hex: String?): FloatArray? {
        val value = hex?.trim()?.removePrefix("#") ?: return null
        val rgb =
            when (value.length) {
                6 -> value
                8 -> value.substring(2)
                else -> return null
            }
        return try {
            floatArrayOf(
                Integer.parseInt(rgb.substring(0, 2), 16) / 255f,
                Integer.parseInt(rgb.substring(2, 4), 16) / 255f,
                Integer.parseInt(rgb.substring(4, 6), 16) / 255f,
            )
        } catch (_: NumberFormatException) {
            null
        }
    }
}
