package world.yemyat.slicepilot.preview

import world.yemyat.slicepilot.model.GcodePart

/**
 * One piece of [PreviewScene.model]: a range of the shared index buffer plus the column-major
 * matrix that poses it. The renderer issues one glDrawElements per entry, so a piece can be
 * moved, rotated or hidden without touching the shared vertex buffers.
 */
data class ModelPartDraw(
    /** First index of the piece, in indices (not bytes) — same units as MeshPart.indexOffset. */
    val indexOffset: Int,
    /** Indices to draw, i.e. triangles * 3. */
    val indexCount: Int,
    /** The piece's 4x4 model matrix (ModelTransform.worldMatrix for that piece). */
    val matrix: FloatArray,
    /**
     * What to paint this piece with, or null for the model's own colour. The selected piece
     * is marked with [outlineMatrix] rather than a fill, so it keeps its filament colour too.
     */
    val color: FloatArray? = null,
    /**
     * When set, the renderer draws this piece a second time with this (slightly enlarged)
     * matrix in [PreviewGeometry.SELECTED_PART_COLOR], masked to outside the piece's own
     * silhouette: a gold outline. The selected piece is marked this way instead of being
     * filled gold, so its filament colours stay visible.
     */
    val outlineMatrix: FloatArray? = null,
)

class CameraState(
    val targetX: Float,
    val targetY: Float,
    val targetZ: Float,
    val theta: Float,
    val phi: Float,
    val radius: Float,
    val fitRadius: Float,
    val userZoomed: Boolean,
) {
    companion object {
        fun from(camera: OrbitCamera): CameraState =
            CameraState(
                targetX = camera.targetX,
                targetY = camera.targetY,
                targetZ = camera.targetZ,
                theta = camera.theta,
                phi = camera.phi,
                radius = camera.radius,
                fitRadius = camera.fitMaxRadius,
                userZoomed = camera.userZoomed,
            )
    }
}

class MeshDrawGroup(
    val offset: Int,
    val count: Int,
    val color: FloatArray,
)

/** One live 3D overlay mesh (text engraving or embossing stamp) rendered on top of the model. */
class OverlayMeshDraw(
    val id: Long,
    val geometry: MeshGeometry,
    val matrix: FloatArray,
    val color: FloatArray,
    val alpha: Float = 1f,
    val polygonOffset: Boolean = false,
)

class PreviewScene {
    @Volatile var model: MeshGeometry? = null

    @Volatile var modelColor: FloatArray = PreviewGeometry.DEFAULT_MODEL_COLOR

    /** Per-filament draw ranges for a single-part multi-colour mesh; null draws flat. */
    @Volatile var modelGroups: List<MeshDrawGroup>? = null

    /**
     * The model drawn piece by piece: each entry is a range of [model]'s index buffer and the
     * matrix that poses that piece. Empty means "draw [model] whole with [transform]", which
     * is what every single-part file (and every file before pieces) does.
     */
    @Volatile var partDraws: List<ModelPartDraw> = emptyList()

    /** Live 3D text engraving/embossing stamp overlays posed on the active model. */
    @Volatile var textOverlays: List<OverlayMeshDraw> = emptyList()

    @Volatile var plate: PlaneGeometry? = null

    @Volatile var plateColor: FloatArray = PreviewGeometry.DEFAULT_PLATE_COLOR

    @Volatile var gcode: List<GcodePartGeometry>? = null

    @Volatile var gcodeLayerRuns: List<List<ResolvedLayerRun>> = emptyList()

    @Volatile var gcodeColorMode: GcodeColorMode = GcodeColorMode.FILAMENT

    @Volatile var hiddenGcodeParts: Set<GcodePart> = emptySet()

    @Volatile var showTravelMoves: Boolean = false

    @Volatile var currentLayerOnly: Boolean = false

    /** Fraction in [0, 1] of the active top layer drawn during within-layer nozzle-path scrubbing. */
    @Volatile var layerMoveFraction: Float = 1f

    @Volatile var transform: FloatArray = Mat4.identity()

    @Volatile var background: FloatArray = PreviewGeometry.BACKGROUND_COLOR

    @Volatile var visibleLayers: Int = Int.MAX_VALUE

    @Volatile var revealEnabled: Boolean = false

    @Volatile var revealMinZ: Float = 0f

    @Volatile var revealMaxZ: Float = 0f

    @Volatile var revealFraction: Float = 1f

    @Volatile var camera: CameraState = CameraState.from(OrbitCamera())

    fun clearGeometry() {
        model = null
        modelGroups = null
        partDraws = emptyList()
        textOverlays = emptyList()
        plate = null
        gcode = null
        gcodeLayerRuns = emptyList()
        gcodeColorMode = GcodeColorMode.FILAMENT
        hiddenGcodeParts = emptySet()
        showTravelMoves = false
        currentLayerOnly = false
        layerMoveFraction = 1f
        transform = Mat4.identity()
        visibleLayers = Int.MAX_VALUE
        revealEnabled = false
        revealMinZ = 0f
        revealMaxZ = 0f
        revealFraction = 1f
    }
}
