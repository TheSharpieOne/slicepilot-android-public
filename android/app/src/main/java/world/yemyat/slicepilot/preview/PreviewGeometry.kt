package world.yemyat.slicepilot.preview

import world.yemyat.slicepilot.model.GcodePart
import world.yemyat.slicepilot.model.GcodePreview
import world.yemyat.slicepilot.model.GcodePreviewParser
import world.yemyat.slicepilot.model.MeshPart

class MeshGeometry(
    val vertices: FloatArray,
    val indices: IntArray,
)

class PlaneGeometry(
    val vertices: FloatArray,
    val minX: Float,
    val minY: Float,
    val maxX: Float,
    val maxY: Float,
)

enum class GcodeColorMode {
    FILAMENT,
    LINE_TYPE,
    SPEED,
}

class GcodePartGeometry(
    val part: GcodePart,
    val vertices: FloatArray,
    val cumulativeVertices: IntArray,
    val layerCount: Int,
    val color: FloatArray,
    val lineTypeColor: FloatArray = color,
    val speedColor: FloatArray = color,
    val tool: Int = 0,
    val speedBucket: Int = -1,
    val isLines: Boolean = false,
)

/**
 * One chronological span inside a layer, resolved to its [partIndex] in [GcodeRenderBundle.parts]
 * and its starting vertex index inside that part's VBO.
 */
class ResolvedLayerRun(
    val partIndex: Int,
    val part: GcodePart,
    val vboVertexOffset: Int,
    val vertexCount: Int,
)

class GcodeRenderBundle(
    val parts: List<GcodePartGeometry>,
    val layerRuns: List<List<ResolvedLayerRun>>,
)

object PreviewGeometry {
    val DEFAULT_MODEL_COLOR = floatArrayOf(0.42f, 0.55f, 0.72f)
    val DEFAULT_PLATE_COLOR = floatArrayOf(0.13f, 0.14f, 0.17f)

    /**
     * The brand gold (ui/theme/LanternGold, #E8B84B) - the exact colour the Pieces tiles draw
     * their selected border with, so the tile and the piece on the plate are visibly the same
     * thing. Naming a piece is not enough on a file of eight identical clips: the user has to
     * see which one on the plate is theirs. Gold also stays readable on every filament colour
     * and on both themes (unlike the material blue, which disappears on a blue PLA).
     */
    val SELECTED_PART_COLOR = floatArrayOf(0.910f, 0.722f, 0.294f)
    val REVEAL_COLOR = floatArrayOf(0.24f, 0.51f, 0.85f)
    val GCODE_DEFAULT_COLOR = floatArrayOf(0.20f, 0.45f, 0.80f)
    val BACKGROUND_COLOR = floatArrayOf(0.93f, 0.94f, 0.96f)

    /**
     * [partMatrix] with the piece grown about its own centre so it sticks out by [outlineRimMm]
     * on every side, measured on the plate (per axis, so a flat or long piece gets an even rim
     * rather than a proportional one). Drawn behind a stencil of the piece itself, it leaves a
     * gold outline around it.
     *
     * The growth is applied before [partMatrix], so it is divided by the scale [partMatrix]
     * gives each axis: growing by the authored size alone made a 7 mm clip's 2.5 mm rim +70%,
     * which the pose's scale then multiplied into a gold shell around the whole piece.
     */
    fun outlineMatrix(
        partMatrix: FloatArray,
        part: MeshPart,
        thicknessMm: Float,
    ): FloatArray {
        val cx = part.centerX
        val cy = part.centerY
        val cz = (part.minZ + part.maxZ) / 2f
        val posedX = part.halfX * axisScale(partMatrix, 0)
        val posedY = part.halfY * axisScale(partMatrix, 1)
        val posedZ = part.halfZ * axisScale(partMatrix, 2)
        val rim = outlineRimMm(thicknessMm, posedX, posedY, posedZ)
        val sx = 1f + rim / maxOf(posedX, 0.05f)
        val sy = 1f + rim / maxOf(posedY, 0.05f)
        val sz = 1f + rim / maxOf(posedZ, 0.05f)
        // T(c) * S(s) * T(-c), column-major.
        val grow =
            floatArrayOf(
                sx, 0f, 0f, 0f,
                0f, sy, 0f, 0f,
                0f, 0f, sz, 0f,
                cx * (1f - sx), cy * (1f - sy), cz * (1f - sz), 1f,
            )
        return Mat4.multiply(partMatrix, grow)
    }

    /**
     * The outline's width on the plate: [thicknessMm], but no more than a quarter of the piece's
     * smallest posed half-size (never below 0.4 mm), so a small clip gets a line, not a halo.
     */
    fun outlineRimMm(
        thicknessMm: Float,
        posedHalfX: Float,
        posedHalfY: Float,
        posedHalfZ: Float,
    ): Float {
        val smallest = minOf(posedHalfX, posedHalfY, posedHalfZ)
        return minOf(thicknessMm, maxOf(0.4f, smallest * 0.25f))
    }

    /** How much column-major [m] stretches local axis [axis] (0 = X, 1 = Y, 2 = Z). */
    private fun axisScale(
        m: FloatArray,
        axis: Int,
    ): Float {
        val o = axis * 4
        return kotlin.math.sqrt(m[o] * m[o] + m[o + 1] * m[o + 1] + m[o + 2] * m[o + 2])
    }

    fun interleave(
        positions: FloatArray,
        normals: FloatArray,
    ): FloatArray {
        val count = positions.size / 3
        val out = FloatArray(count * 6)
        val hasNormals = normals.size == positions.size
        var i = 0
        while (i < count) {
            val p = i * 3
            val o = i * 6
            out[o] = positions[p]
            out[o + 1] = positions[p + 1]
            out[o + 2] = positions[p + 2]
            if (hasNormals) {
                out[o + 3] = normals[p]
                out[o + 4] = normals[p + 1]
                out[o + 5] = normals[p + 2]
            } else {
                out[o + 5] = 1f
            }
            i++
        }
        return out
    }

    fun plate(
        cx: Float,
        cy: Float,
        z: Float,
        halfX: Float,
        halfY: Float,
    ): PlaneGeometry =
        PlaneGeometry(
            vertices = plateVertices(cx, cy, z, halfX, halfY),
            minX = cx - halfX,
            minY = cy - halfY,
            maxX = cx + halfX,
            maxY = cy + halfY,
        )

    fun plateVertices(
        cx: Float,
        cy: Float,
        z: Float,
        halfX: Float,
        halfY: Float,
    ): FloatArray =
        floatArrayOf(
            cx - halfX,
            cy - halfY,
            z,
            0f,
            0f,
            1f,
            cx + halfX,
            cy - halfY,
            z,
            0f,
            0f,
            1f,
            cx + halfX,
            cy + halfY,
            z,
            0f,
            0f,
            1f,
            cx - halfX,
            cy - halfY,
            z,
            0f,
            0f,
            1f,
            cx + halfX,
            cy + halfY,
            z,
            0f,
            0f,
            1f,
            cx - halfX,
            cy + halfY,
            z,
            0f,
            0f,
            1f,
        )

    private data class GcodeGroupKey(
        val part: GcodePart,
        val tool: Int,
        val speedBucket: Int,
    )

    fun gcodeParts(
        preview: GcodePreview,
        defaultColor: FloatArray,
    ): List<GcodePartGeometry> = gcodeRenderBundle(preview, defaultColor).parts.filterNot { it.isLines }

    fun gcodeRenderBundle(
        preview: GcodePreview,
        defaultColor: FloatArray,
    ): GcodeRenderBundle {
        val layerCount = preview.layers.size
        // Group by (feature, tool, speedBucket) so Filament, Line Type, and Speed modes
        // can switch instantaneously by picking a uniform color per VBO without re-parsing
        // or re-uploading geometry.
        val byKey = LinkedHashMap<GcodeGroupKey, Int>()
        val countsByKey = HashMap<GcodeGroupKey, IntArray>()
        var totalTravelFloats = 0
        for (layer in preview.layers) {
            for (pg in layer.parts) {
                if (pg.vertices.isEmpty()) continue
                val key = GcodeGroupKey(pg.part, pg.tool, pg.speedBucket)
                byKey[key] = (byKey[key] ?: 0) + pg.vertices.size
                countsByKey.getOrPut(key) { IntArray(layerCount + 1) }
            }
            totalTravelFloats += layer.travelVertices.size
        }
        val posArrays = HashMap<GcodeGroupKey, FloatArray>()
        for ((key, size) in byKey) {
            posArrays[key] = FloatArray(size)
        }
        val writeOffsets = HashMap<GcodeGroupKey, Int>()
        val travelArray = if (totalTravelFloats > 0) FloatArray(totalTravelFloats) else FloatArray(0)
        val travelCounts = if (totalTravelFloats > 0) IntArray(layerCount + 1) else IntArray(0)
        var travelOffset = 0
        for (layer in preview.layers) {
            val layerIndex = (layer.index + 1).coerceIn(0, layerCount)
            for (pg in layer.parts) {
                if (pg.vertices.isEmpty()) continue
                val key = GcodeGroupKey(pg.part, pg.tool, pg.speedBucket)
                val pos = posArrays.getValue(key)
                val o = writeOffsets[key] ?: 0
                System.arraycopy(pg.vertices, 0, pos, o, pg.vertices.size)
                writeOffsets[key] = o + pg.vertices.size
                countsByKey.getValue(key)[layerIndex] += pg.vertices.size / 3
            }
            if (layer.travelVertices.isNotEmpty()) {
                System.arraycopy(layer.travelVertices, 0, travelArray, travelOffset, layer.travelVertices.size)
                travelOffset += layer.travelVertices.size
                travelCounts[layerIndex] += layer.travelVertices.size / 3
            }
        }
        val out = ArrayList<GcodePartGeometry>(byKey.size + 1)
        val keyToPartIndex = HashMap<GcodeGroupKey, Int>(byKey.size)
        for ((key, _) in byKey) {
            val cumulative = countsByKey.getValue(key)
            for (i in 1..layerCount) cumulative[i] += cumulative[i - 1]
            if (cumulative[layerCount] <= 0) continue
            keyToPartIndex[key] = out.size
            out.add(
                GcodePartGeometry(
                    part = key.part,
                    vertices = posArrays.getValue(key),
                    cumulativeVertices = cumulative,
                    layerCount = layerCount,
                    color = colorFor(key.part, key.tool, preview, defaultColor),
                    lineTypeColor = GcodePreviewParser.lineTypeColor(key.part),
                    speedColor = GcodePreviewParser.speedColorForBucket(key.speedBucket, preview),
                    tool = key.tool,
                    speedBucket = key.speedBucket,
                    isLines = false,
                ),
            )
        }
        if (totalTravelFloats > 0) {
            for (i in 1..layerCount) travelCounts[i] += travelCounts[i - 1]
            if (travelCounts[layerCount] > 0) {
                val travelColor = GcodePreviewParser.lineTypeColor(GcodePart.TRAVEL)
                out.add(
                    GcodePartGeometry(
                        part = GcodePart.TRAVEL,
                        vertices = travelArray,
                        cumulativeVertices = travelCounts,
                        layerCount = layerCount,
                        color = travelColor,
                        lineTypeColor = travelColor,
                        speedColor = travelColor,
                        tool = 0,
                        speedBucket = -1,
                        isLines = true,
                    ),
                )
            }
        }
        // Resolve each layer's chronological LayerRuns to exact VBO vertex offsets.
        val resolvedRuns = ArrayList<List<ResolvedLayerRun>>(layerCount)
        for (layer in preview.layers) {
            val li = layer.index.coerceIn(0, (layerCount - 1).coerceAtLeast(0))
            if (layer.runs.isEmpty()) {
                resolvedRuns.add(emptyList())
                continue
            }
            val runsOut = ArrayList<ResolvedLayerRun>(layer.runs.size)
            for (run in layer.runs) {
                val partIdx = keyToPartIndex[GcodeGroupKey(run.part, run.tool, run.speedBucket)] ?: continue
                val layerBaseVert = out[partIdx].cumulativeVertices[li]
                runsOut.add(
                    ResolvedLayerRun(
                        partIndex = partIdx,
                        part = run.part,
                        vboVertexOffset = layerBaseVert + run.vertexOffset,
                        vertexCount = run.vertexCount,
                    ),
                )
            }
            resolvedRuns.add(runsOut)
        }
        return GcodeRenderBundle(out, resolvedRuns)
    }

    /**
     * Inverted 4-sided pyramid with its apex at (0, 0, 0) and base at z = +6.5 mm,
     * drawn at the active tip during within-layer nozzle-path scrubbing.
     */
    fun nozzleMarkerVertices(
        radius: Float = 2.0f,
        height: Float = 6.5f,
    ): FloatArray {
        val r = radius
        val h = height
        return floatArrayOf(
            // 4 side faces meeting at tip (0, 0, 0)
            0f, 0f, 0f, r, r, h, -r, r, h,
            0f, 0f, 0f, -r, r, h, -r, -r, h,
            0f, 0f, 0f, -r, -r, h, r, -r, h,
            0f, 0f, 0f, r, -r, h, r, r, h,
            // Top cap at z = h
            -r, -r, h, r, -r, h, r, r, h,
            -r, -r, h, r, r, h, -r, r, h,
        )
    }

    private fun colorFor(
        part: GcodePart,
        tool: Int,
        preview: GcodePreview,
        defaultColor: FloatArray,
    ): FloatArray =
        when (part) {
            GcodePart.SUPPORT -> floatArrayOf(0.18f, 0.72f, 0.35f)
            GcodePart.SUPPORT_INTERFACE -> floatArrayOf(0.95f, 0.55f, 0.15f)
            GcodePart.TRAVEL -> GcodePreviewParser.lineTypeColor(GcodePart.TRAVEL)
            else -> GcodePreviewParser.parseColorHex(preview.filamentColors.getOrNull(tool)) ?: defaultColor
        }

    fun parseColor(hex: String?): FloatArray? {
        if (hex.isNullOrBlank()) return null
        val first =
            hex
                .split(';', '|', ',')
                .firstOrNull { it.isNotBlank() }
                ?.trim()
                ?.removePrefix("#") ?: return null
        return GcodePreviewParser.parseColorHex(first)
    }
}
