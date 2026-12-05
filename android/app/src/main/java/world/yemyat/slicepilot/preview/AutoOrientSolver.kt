package world.yemyat.slicepilot.preview

import world.yemyat.slicepilot.model.MeshData
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Result of [AutoOrientSolver.solve]: the Euler `(rotX, rotY, rotZ)` that lays the mesh
 * on its best flat base for FDM printing, along with measured contact and overhang areas.
 */
data class AutoOrientResult(
    val rotX: Float,
    val rotY: Float,
    val rotZ: Float,
    val contactAreaMm2: Float,
    val overhangAreaMm2: Float,
)

/**
 * Finds the best printable build-plate orientation for a [MeshData] (or one [MeshPart] inside it)
 * by evaluating the mesh's largest coplanar face clusters plus all 6 cardinal axes and scoring
 * each candidate by:
 *   1. Flat bed contact area (triangles facing down within 0.6 mm of the rotated floor)
 *   2. Unsupported overhang area (triangles steeper than 45° above the build plate)
 *   3. Lower Z height (tie-breaker for stability)
 *
 * Uses the exact `Rz(rotZ) * Ry(rotY) * Rx(rotX)` composition of [ModelTransform.matrix3] so
 * the OpenGL preview and native `libslic3r` agree to machine precision.
 */
object AutoOrientSolver {
    private const val MAX_SAMPLED_TRIS = 12_000
    private const val TOP_CLUSTER_CANDIDATES = 10
    private const val BED_TOLERANCE_MM = 0.6f
    private const val FLAT_DOWN_COS = -0.985f // within ~10° of straight down
    private const val OVERHANG_45_COS = -0.70710677f // steeper than 45° overhang

    /**
     * Converts a local unit normal `u = (ux, uy, uz)` that should point straight down onto the
     * build plate (`world -Z = (0, 0, -1)`) into `(rotX, rotY)` degrees for [ModelTransform].
     *
     * Because row 2 of `Rz * Ry * Rx` is `(-sin(ry), cos(ry)*sin(rx), cos(ry)*cos(rx))`,
     * aligning `u` with `(0, 0, -1)` requires `row2 == -u`:
     *   - `sin(ry) = ux`
     *   - `cos(ry) * sin(rx) = -uy`, `cos(ry) * cos(rx) = -uz`
     */
    internal fun eulerForDownNormal(
        ux: Float,
        uy: Float,
        uz: Float,
    ): Pair<Float, Float> {
        val len = sqrt(ux * ux + uy * uy + uz * uz)
        if (len < 1e-6f) return 0f to 0f
        val nx = (ux / len).coerceIn(-1f, 1f)
        val ny = (uy / len).coerceIn(-1f, 1f)
        val nz = (uz / len).coerceIn(-1f, 1f)
        val ryDeg = Math.toDegrees(asin(nx.toDouble())).toFloat()
        val rxDeg =
            if (abs(nx) > 0.9998f) {
                0f
            } else {
                Math.toDegrees(atan2(-ny.toDouble(), -nz.toDouble())).toFloat()
            }
        return snapAngle(ModelTransform.normalizeAngle(rxDeg)) to snapAngle(ModelTransform.normalizeAngle(ryDeg))
    }

    /** Snaps angles within 0.5° of a 90° multiple so CAD-aligned meshes stay crisp. */
    private fun snapAngle(deg: Float): Float {
        val nearest = (deg / 90f).roundToInt() * 90f
        val diff = abs(deg - nearest)
        val wrappedDiff = min(diff, abs(diff - 360f))
        return if (wrappedDiff <= 0.5f) ModelTransform.normalizeAngle(nearest) else deg
    }

    fun solve(
        mesh: MeshData,
        partIndex: Int? = null,
        currentTransform: ModelTransform = ModelTransform(),
    ): AutoOrientResult? {
        val pos = mesh.positions
        val idx = mesh.indices
        if (pos.isEmpty() || idx.size < 3) return null

        val part = partIndex?.let { mesh.parts.getOrNull(it) }
        val start = part?.indexOffset?.coerceIn(0, idx.size) ?: 0
        val end = part?.let { (it.indexOffset + it.indexCount).coerceIn(start, idx.size) } ?: idx.size
        val triCount = (end - start) / 3
        if (triCount <= 0) return null

        val stride = max(1, triCount / MAX_SAMPLED_TRIS)
        val sx = ModelTransform.sanitizeScale(currentTransform.scaleX)
        val sy = ModelTransform.sanitizeScale(currentTransform.scaleY)
        val sz = ModelTransform.sanitizeScale(currentTransform.scaleZ)

        // Packed per-triangle geometry: normal (3), area (1), min/centroid vertex (9)
        val capacity = (triCount + stride - 1) / stride
        val triNx = FloatArray(capacity)
        val triNy = FloatArray(capacity)
        val triNz = FloatArray(capacity)
        val triArea = FloatArray(capacity)
        val triV0x = FloatArray(capacity)
        val triV0y = FloatArray(capacity)
        val triV0z = FloatArray(capacity)
        val triV1x = FloatArray(capacity)
        val triV1y = FloatArray(capacity)
        val triV1z = FloatArray(capacity)
        val triV2x = FloatArray(capacity)
        val triV2y = FloatArray(capacity)
        val triV2z = FloatArray(capacity)

        // Directional bins (10-step quantized unit cube) to discover the largest coplanar faces.
        class Bin(
            var sumX: Float = 0f,
            var sumY: Float = 0f,
            var sumZ: Float = 0f,
            var area: Float = 0f,
        )
        val bins = HashMap<Int, Bin>(128)
        var nTris = 0
        var totalArea = 0f

        var t = 0
        while (t < triCount) {
            val base = start + t * 3
            val i0 = idx[base] * 3
            val i1 = idx[base + 1] * 3
            val i2 = idx[base + 2] * 3
            if (i0 >= 0 && i0 + 2 < pos.size && i1 >= 0 && i1 + 2 < pos.size && i2 >= 0 && i2 + 2 < pos.size) {
                val x0 = pos[i0] * sx
                val y0 = pos[i0 + 1] * sy
                val z0 = pos[i0 + 2] * sz
                val x1 = pos[i1] * sx
                val y1 = pos[i1 + 1] * sy
                val z1 = pos[i1 + 2] * sz
                val x2 = pos[i2] * sx
                val y2 = pos[i2 + 1] * sy
                val z2 = pos[i2 + 2] * sz
                if (x0.isFinite() && y0.isFinite() && z0.isFinite() &&
                    x1.isFinite() && y1.isFinite() && z1.isFinite() &&
                    x2.isFinite() && y2.isFinite() && z2.isFinite()
                ) {
                    val e1x = x1 - x0
                    val e1y = y1 - y0
                    val e1z = z1 - z0
                    val e2x = x2 - x0
                    val e2y = y2 - y0
                    val e2z = z2 - z0
                    val cx = e1y * e2z - e1z * e2y
                    val cy = e1z * e2x - e1x * e2z
                    val cz = e1x * e2y - e1y * e2x
                    val len = sqrt(cx * cx + cy * cy + cz * cz)
                    if (len > 1e-6f && len.isFinite()) {
                        val area = 0.5f * len
                        val nx = cx / len
                        val ny = cy / len
                        val nz = cz / len
                        triNx[nTris] = nx
                        triNy[nTris] = ny
                        triNz[nTris] = nz
                        triArea[nTris] = area
                        triV0x[nTris] = x0
                        triV0y[nTris] = y0
                        triV0z[nTris] = z0
                        triV1x[nTris] = x1
                        triV1y[nTris] = y1
                        triV1z[nTris] = z1
                        triV2x[nTris] = x2
                        triV2y[nTris] = y2
                        triV2z[nTris] = z2
                        nTris++
                        totalArea += area

                        val qx = (nx * 10f).roundToInt() + 16
                        val qy = (ny * 10f).roundToInt() + 16
                        val qz = (nz * 10f).roundToInt() + 16
                        val key = (qx shl 12) or (qy shl 6) or qz
                        val bin = bins.getOrPut(key) { Bin() }
                        bin.sumX += nx * area
                        bin.sumY += ny * area
                        bin.sumZ += nz * area
                        bin.area += area
                    }
                }
            }
            t += stride
        }
        if (nTris == 0 || totalArea <= 0f) return null

        // Build candidate downward normals: 6 cardinal axes + top coplanar clusters (deduped within ~3°).
        val candidates = ArrayList<FloatArray>(16)
        fun addCandidate(
            x: Float,
            y: Float,
            z: Float,
        ) {
            val l = sqrt(x * x + y * y + z * z)
            if (l < 1e-5f) return
            val ux = x / l
            val uy = y / l
            val uz = z / l
            if (candidates.any { it[0] * ux + it[1] * uy + it[2] * uz > 0.9985f }) return
            candidates.add(floatArrayOf(ux, uy, uz))
        }

        // Always evaluate all 6 cardinal orientations first.
        addCandidate(0f, 0f, -1f)
        addCandidate(0f, 0f, 1f)
        addCandidate(0f, -1f, 0f)
        addCandidate(0f, 1f, 0f)
        addCandidate(-1f, 0f, 0f)
        addCandidate(1f, 0f, 0f)

        bins.values
            .sortedByDescending { it.area }
            .take(TOP_CLUSTER_CANDIDATES)
            .forEach { b -> addCandidate(b.sumX, b.sumY, b.sumZ) }

        val curRot =
            currentTransform
                .copy(mirrorX = false, mirrorY = false, mirrorZ = false, scaleX = 1f, scaleY = 1f, scaleZ = 1f)
                .matrix3()

        var bestScore = Float.NEGATIVE_INFINITY
        var bestResult: AutoOrientResult? = null

        for (cand in candidates) {
            val (rx, ry) = eulerForDownNormal(cand[0], cand[1], cand[2])
            // Third row of Rz * Ry * Rx (unscaled, unmirrored): projects local coords onto world +Z.
            val cx = cos(Math.toRadians(rx.toDouble())).toFloat()
            val sxr = sin(Math.toRadians(rx.toDouble())).toFloat()
            val cy = cos(Math.toRadians(ry.toDouble())).toFloat()
            val syr = sin(Math.toRadians(ry.toDouble())).toFloat()
            val rz0 = -syr
            val rz1 = cy * sxr
            val rz2 = cy * cx

            var minZ = Float.MAX_VALUE
            var maxZ = -Float.MAX_VALUE
            for (i in 0 until nTris) {
                val z0 = rz0 * triV0x[i] + rz1 * triV0y[i] + rz2 * triV0z[i]
                val z1 = rz0 * triV1x[i] + rz1 * triV1y[i] + rz2 * triV1z[i]
                val z2 = rz0 * triV2x[i] + rz1 * triV2y[i] + rz2 * triV2z[i]
                if (z0 < minZ) minZ = z0
                if (z1 < minZ) minZ = z1
                if (z2 < minZ) minZ = z2
                if (z0 > maxZ) maxZ = z0
                if (z1 > maxZ) maxZ = z1
                if (z2 > maxZ) maxZ = z2
            }

            val bedLimit = minZ + BED_TOLERANCE_MM
            var contactArea = 0f
            var overhangArea = 0f
            for (i in 0 until nTris) {
                val nz = rz0 * triNx[i] + rz1 * triNy[i] + rz2 * triNz[i]
                if (nz >= OVERHANG_45_COS) continue
                val z0 = rz0 * triV0x[i] + rz1 * triV0y[i] + rz2 * triV0z[i]
                val z1 = rz0 * triV1x[i] + rz1 * triV1y[i] + rz2 * triV1z[i]
                val z2 = rz0 * triV2x[i] + rz1 * triV2y[i] + rz2 * triV2z[i]
                val triMaxZ = max(z0, max(z1, z2))
                if (nz <= FLAT_DOWN_COS && triMaxZ <= bedLimit) {
                    contactArea += triArea[i]
                } else {
                    overhangArea += triArea[i]
                }
            }

            val height = max(0f, maxZ - minZ)
            // Small stability preference for staying close to the current orientation on exact ties (e.g. cube).
            val alignWithCurrent = rz0 * curRot[6] + rz1 * curRot[7] + rz2 * curRot[8]
            val score =
                contactArea * 3.0f -
                    overhangArea * 2.5f -
                    height * (totalArea * 0.0005f) +
                    alignWithCurrent * (totalArea * 0.001f)

            if (score > bestScore) {
                bestScore = score
                bestResult =
                    AutoOrientResult(
                        rotX = rx,
                        rotY = ry,
                        rotZ = currentTransform.rotZ,
                        contactAreaMm2 = contactArea * stride,
                        overhangAreaMm2 = overhangArea * stride,
                    )
            }
        }
        return bestResult
    }
}
