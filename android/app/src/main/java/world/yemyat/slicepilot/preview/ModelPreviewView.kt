package world.yemyat.slicepilot.preview

import android.content.Context
import android.opengl.GLSurfaceView
import android.view.Choreographer
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import world.yemyat.slicepilot.model.GcodePart
import world.yemyat.slicepilot.model.GcodePreview
import world.yemyat.slicepilot.model.MeshData
import world.yemyat.slicepilot.model.PartPlacement
import world.yemyat.slicepilot.model.TextStamp
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class ModelPreviewView(
    context: Context,
) : GLSurfaceView(context) {
    private val scene = PreviewScene()
    private val renderer = PreviewRenderer(scene)
    private val camera = OrbitCamera()

    private var baseMesh: MeshData? = null
    private var baseVertices: FloatArray? = null
    private var modelFilamentColors: List<FloatArray>? = null
    private var transform = ModelTransform()

    private var onSurfaceTap: ((SurfaceHit) -> Unit)? = null
    private var textStamps: List<TextStamp> = emptyList()
    private var textMeshes: Map<Long, MeshData> = emptyMap()
    private var selectedTextStampId: Long? = null
    private var textFilamentPalette: List<FloatArray> = emptyList()
    private val cachedTextGeometry = HashMap<Long, Pair<MeshData, MeshGeometry>>()

    // Per-piece poses for baseMesh. Null keeps the old behaviour (the whole mesh drawn with
    // [transform]); setting them makes the renderer draw one piece at a time, each with its
    // own matrix - see PreviewScene.partDraws and model/PartPlacement.
    private var partPoses: List<ModelTransform>? = null
    private var partsSkipped: Set<Int> = emptySet()

    /** Which piece the UI has picked, outlined in [PreviewGeometry.SELECTED_PART_COLOR]; -1 = none. */
    private var selectedPart: Int = -1
    private var pivotX = 0f
    private var pivotY = 0f
    private var pivotZ = 0f
    private var dropZ = 0f
    private var halfX = 0f
    private var halfY = 0f
    private var halfZ = 0f
    private var plateCenterX = 0f
    private var plateCenterY = 0f
    private var plateHalfX = 128f
    private var plateHalfY = 128f
    private var plateMaxZ = 256f

    private var autoRotate = false
    private var paused = false
    private var destroyed = false
    private var frameScheduled = false

    private val choreographer = Choreographer.getInstance()
    private val frameCallback =
        object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                frameScheduled = false
                if (paused || destroyed || !autoRotate) return
                camera.theta += AUTO_ROTATE_STEP
                publishCamera()
                frameScheduled = true
                choreographer.postFrameCallback(this)
            }
        }

    private val scaleDetector =
        ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    if (destroyed) return false
                    camera.zoomBy(detector.scaleFactor, effectiveRadius())
                    publishCamera()
                    return true
                }
            },
        )

    private val gestureDetector =
        GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float,
                ): Boolean {
                    if (destroyed) return false
                    if (e2.pointerCount >= 2) {
                        camera.pan(distanceX, distanceY, height.toFloat(), effectiveRadius(), FIELD_OF_VIEW_DEGREES)
                    } else {
                        camera.theta += distanceX * ROTATE_SENSITIVITY
                        camera.phi =
                            (camera.phi + distanceY * ROTATE_SENSITIVITY)
                                .coerceIn(OrbitCamera.PHI_MIN, OrbitCamera.PHI_MAX)
                    }
                    publishCamera()
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (destroyed) return false
                    camera.reframe()
                    publishCamera()
                    return true
                }

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (destroyed) return false
                    val listener = onSurfaceTap ?: return false
                    val hit = raycastTap(e.x, e.y) ?: return false
                    listener(hit)
                    return true
                }
            },
        )

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 16, 8)
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        return true
    }

    override fun onResume() {
        super.onResume()
        paused = false
        if (autoRotate) startAutoRotate()
    }

    override fun onPause() {
        paused = true
        stopAutoRotate()
        super.onPause()
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        stopAutoRotate()
        baseMesh = null
        baseVertices = null
        modelFilamentColors = null
        onSurfaceTap = null
        textStamps = emptyList()
        textMeshes = emptyMap()
        cachedTextGeometry.clear()
        scene.clearGeometry()
    }

    fun setModel(mesh: MeshData) {
        if (destroyed) return
        scene.clearGeometry()
        baseMesh = null
        modelFilamentColors = null
        val verts = PreviewGeometry.interleave(mesh.positions, mesh.normals)
        baseVertices = verts
        scene.model = MeshGeometry(verts, mesh.indices)
        scene.modelColor = PreviewGeometry.DEFAULT_MODEL_COLOR
        camera.frame(mesh.centerX, mesh.centerY, mesh.centerZ, mesh.maxRadius)
        baseMesh = mesh
        rebuildPartDraws()
        publishCamera()
    }

    fun setModelWithPlate(
        mesh: MeshData,
        modelColorHex: String?,
        plateColorHex: String?,
        bedHalfX: Float = 128f,
        bedHalfY: Float = 128f,
        bedMaxZ: Float = 256f,
    ) {
        if (destroyed) return
        scene.clearGeometry()
        baseMesh = mesh
        modelFilamentColors = null
        transform = ModelTransform()
        pivotX = mesh.centerX
        pivotY = mesh.centerY
        pivotZ = mesh.centerZ
        dropZ = 0f
        halfX = (mesh.maxX - mesh.minX) / 2f
        halfY = (mesh.maxY - mesh.minY) / 2f
        halfZ = (mesh.maxZ - mesh.minZ) / 2f
        plateCenterX = bedHalfX
        plateCenterY = bedHalfY
        plateHalfX = bedHalfX
        plateHalfY = bedHalfY
        plateMaxZ = bedMaxZ
        val verts = PreviewGeometry.interleave(mesh.positions, mesh.normals)
        baseVertices = verts
        scene.model = MeshGeometry(verts, mesh.indices)
        scene.modelColor = PreviewGeometry.parseColor(modelColorHex) ?: PreviewGeometry.DEFAULT_MODEL_COLOR
        scene.plate = PreviewGeometry.plate(bedHalfX, bedHalfY, -0.5f, bedHalfX, bedHalfY)
        scene.plateColor = PreviewGeometry.parseColor(plateColorHex) ?: PreviewGeometry.DEFAULT_PLATE_COLOR
        updateTransformMatrix()
        rebuildPartDraws()
        camera.frame(
            plateCenterX,
            plateCenterY,
            max(0f, mesh.centerZ - mesh.minZ),
            max(max(bedHalfX, bedHalfY), max(halfX, halfY) * sqrt(2f)),
        )
        publishCamera()
    }

    fun setGcodePreview(
        preview: GcodePreview,
        bedHalfX: Float = 128f,
        bedHalfY: Float = 128f,
        modelColorHex: String? = null,
        bedCenterX: Float = bedHalfX,
        bedCenterY: Float = bedHalfY,
    ) {
        if (destroyed) return
        scene.clearGeometry()
        baseMesh = null
        val modelColor = PreviewGeometry.parseColor(modelColorHex) ?: PreviewGeometry.GCODE_DEFAULT_COLOR
        try {
            scene.plate = PreviewGeometry.plate(bedCenterX, bedCenterY, -0.5f, bedHalfX, bedHalfY)
            scene.plateColor = PreviewGeometry.DEFAULT_PLATE_COLOR
            val bundle = PreviewGeometry.gcodeRenderBundle(preview, modelColor)
            scene.gcode = bundle.parts
            scene.gcodeLayerRuns = bundle.layerRuns
        } catch (_: OutOfMemoryError) {
            scene.clearGeometry()
            return
        }
        scene.visibleLayers = preview.layers.size
        camera.frame(
            preview.centerX,
            preview.centerY,
            preview.maxZ * 0.5f,
            max(preview.maxRadius, preview.maxZ * 0.5f),
        )
        publishCamera()
    }

    /**
     * The mesh as the slicer is going to build it: the geometry plus a reveal band that shows
     * only the height printed so far. Like every other viewer, a file with pieces has to be
     * drawn piece by piece - the first version drew the whole mesh with [transform] here, so a
     * multi-part file snapped back to the layout the file itself carried the moment slicing
     * started (and the pieces the user had switched off came back with it), because those poses
     * live one per piece in [partPoses] and not in that single transform.
     */
    fun setMeshSlabs(
        mesh: MeshData,
        transform: FloatArray,
        bedHalfX: Float = 128f,
        bedHalfY: Float = 128f,
        partPoses: List<ModelTransform>? = null,
        partsSkipped: Set<Int> = emptySet(),
        selectedPart: Int = -1,
    ) {
        if (destroyed) return
        scene.clearGeometry()
        baseMesh = mesh
        this.transform = ModelTransform.fromArray(transform)
        this.partPoses = partPoses
        this.partsSkipped = partsSkipped
        this.selectedPart = selectedPart
        pivotX = mesh.centerX
        pivotY = mesh.centerY
        pivotZ = mesh.centerZ
        dropZ = 0f
        halfX = (mesh.maxX - mesh.minX) / 2f
        halfY = (mesh.maxY - mesh.minY) / 2f
        halfZ = (mesh.maxZ - mesh.minZ) / 2f
        plateCenterX = bedHalfX
        plateCenterY = bedHalfY
        plateHalfX = bedHalfX
        plateHalfY = bedHalfY
        // How high the print gets: the pieces' own height when the file is laid out piece by
        // piece (a rotated piece lies down shorter, a skipped one adds nothing), the whole
        // mesh's otherwise. The band sweeps from the plate to that height, so the plate the
        // user posed is the plate that animates.
        val extZ =
            posesForMesh(mesh)
                ?.let { PartPlacement.printedHeightMm(mesh.parts, it, partsSkipped) / 2f }
                ?: this.transform.extents(halfX, halfY, halfZ)[2]
        modelFilamentColors = null
        val verts = PreviewGeometry.interleave(mesh.positions, mesh.normals)
        baseVertices = verts
        scene.model = MeshGeometry(verts, mesh.indices)
        scene.modelColor = PreviewGeometry.REVEAL_COLOR
        scene.transform = this.transform.worldMatrix(pivotX, pivotY, pivotZ, bedHalfX, bedHalfY, dropZ, halfX, halfY, halfZ)
        rebuildPartDraws()
        scene.revealEnabled = true
        scene.revealMinZ = 0f
        scene.revealMaxZ = 2f * extZ
        scene.revealFraction = 0f
        scene.plate = PreviewGeometry.plate(bedHalfX, bedHalfY, -0.5f, bedHalfX, bedHalfY)
        val activePoses = posesForMesh(mesh)
        val framingRadius =
            if (activePoses != null) {
                PartPlacement.visiblePartsRadius(mesh, activePoses, partsSkipped)
            } else {
                mesh.maxRadius
            }
        camera.frame(
            bedHalfX + (if (activePoses != null) 0f else this.transform.offsetX),
            bedHalfY + (if (activePoses != null) 0f else this.transform.offsetY),
            extZ,
            max(framingRadius * 1.15f, 20f),
        )
        publishCamera()
    }

    fun setRevealFraction(fraction: Float) {
        scene.revealFraction = fraction.coerceIn(0f, 1f)
        requestRender()
    }

    fun setVisibleLayerCount(count: Int) {
        scene.visibleLayers = count
        requestRender()
    }

    fun setGcodeColorMode(mode: GcodeColorMode) {
        scene.gcodeColorMode = mode
        requestRender()
    }

    fun setHiddenGcodeParts(hidden: Set<GcodePart>) {
        scene.hiddenGcodeParts = hidden
        requestRender()
    }

    fun setShowTravelMoves(show: Boolean) {
        scene.showTravelMoves = show
        requestRender()
    }

    fun setCurrentLayerOnly(isolate: Boolean) {
        scene.currentLayerOnly = isolate
        requestRender()
    }

    fun setLayerMoveFraction(fraction: Float) {
        scene.layerMoveFraction = fraction.coerceIn(0f, 1f)
        requestRender()
    }

    fun setSceneBackground(
        r: Float,
        g: Float,
        b: Float,
    ) {
        scene.background = floatArrayOf(r, g, b)
        requestRender()
    }

    fun setModelColor(modelColorHex: String?) {
        scene.modelColor = PreviewGeometry.parseColor(modelColorHex) ?: PreviewGeometry.DEFAULT_MODEL_COLOR
        requestRender()
    }

    /**
     * Colours the active model mesh per filament: [colors] holds one RGB triple per model
     * filament (0-based index = 1-based extruder - 1). Works for both single-part and
     * multi-part posed meshes; null restores flat [setModelColor] shading.
     */
    fun setModelFilamentColors(colors: List<FloatArray>?) {
        if (destroyed) return
        modelFilamentColors = colors?.takeIf { it.isNotEmpty() }
        rebuildPartDraws()
    }

    fun setPlateColor(plateColorHex: String?) {
        scene.plateColor = PreviewGeometry.parseColor(plateColorHex) ?: PreviewGeometry.DEFAULT_PLATE_COLOR
        requestRender()
    }

    fun setAutoRotate(enabled: Boolean) {
        autoRotate = enabled
        if (enabled) startAutoRotate() else stopAutoRotate()
    }

    fun setOnSurfaceTapListener(listener: ((SurfaceHit) -> Unit)?) {
        onSurfaceTap = listener
    }

    fun setTextOverlays(
        stamps: List<TextStamp>,
        meshes: Map<Long, MeshData>,
        selectedId: Long?,
        filamentPaletteHex: List<String> = emptyList(),
    ) {
        if (destroyed) return
        textStamps = stamps
        textMeshes = meshes
        selectedTextStampId = selectedId
        textFilamentPalette =
            filamentPaletteHex.mapNotNull { PreviewGeometry.parseColor(it) }
        rebuildTextOverlays()
        requestRender()
    }

    /** Compute a sensible initial top-surface hit on the active part (or whole model). */
    fun defaultTopSurfaceHit(preferredPartIndex: Int = -1): SurfaceHit? {
        val mesh = baseMesh ?: return null
        val targets = currentPickTargets(mesh)
        if (targets.isEmpty()) return null
        val target =
            if (preferredPartIndex >= 0) {
                targets.firstOrNull { it.partIndex == preferredPartIndex } ?: targets.first()
            } else {
                targets.first()
            }
        val poses = posesForMesh(mesh)
        val (hx, hy, hz) =
            if (poses != null && target.partIndex in mesh.parts.indices) {
                val p = mesh.parts[target.partIndex]
                Triple(p.halfX, p.halfY, p.halfZ)
            } else {
                Triple(halfX, halfY, halfZ)
            }
        return MeshRaycaster.defaultTopPlacement(mesh, target, hx, hy, hz)
    }

    private fun currentPickTargets(mesh: MeshData): List<MeshRaycaster.PickTarget> {
        val poses = posesForMesh(mesh)
        if (poses != null) {
            return buildList {
                mesh.parts.forEachIndexed { index, part ->
                    if (index in partsSkipped || part.indexCount <= 0) return@forEachIndexed
                    val pose = poses[index]
                    val partCenterZ = (part.minZ + part.maxZ) / 2f
                    add(
                        MeshRaycaster.PickTarget(
                            partIndex = index,
                            indexOffset = part.indexOffset,
                            indexCount = part.indexCount,
                            pivotX = part.centerX,
                            pivotY = part.centerY,
                            pivotZ = partCenterZ,
                            worldMatrix =
                                pose.worldMatrix(
                                    part.centerX,
                                    part.centerY,
                                    partCenterZ,
                                    plateCenterX,
                                    plateCenterY,
                                    dropZ,
                                    part.halfX,
                                    part.halfY,
                                    part.halfZ,
                                ),
                        ),
                    )
                }
            }
        }
        return listOf(
            MeshRaycaster.PickTarget(
                partIndex = -1,
                indexOffset = 0,
                indexCount = mesh.indices.size,
                pivotX = pivotX,
                pivotY = pivotY,
                pivotZ = pivotZ,
                worldMatrix = scene.transform,
            ),
        )
    }

    private fun raycastTap(
        screenX: Float,
        screenY: Float,
    ): SurfaceHit? {
        val mesh = baseMesh ?: return null
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) return null
        val targets = currentPickTargets(mesh)
        if (targets.isEmpty()) return null

        val aspect = w / h
        val radius = effectiveRadius()
        val near = max(0.05f, radius * 0.01f)
        val far = (radius + camera.fitMaxRadius * 2f) * 4f + 1000f
        val projection = Mat4.perspective(FIELD_OF_VIEW_DEGREES, aspect, near, far)
        val sp = sin(camera.phi)
        val cp = cos(camera.phi)
        val eyeX = camera.targetX + radius * sp * cos(camera.theta)
        val eyeY = camera.targetY + radius * sp * sin(camera.theta)
        val eyeZ = camera.targetZ + radius * cp
        val view =
            Mat4.lookAt(
                eyeX,
                eyeY,
                eyeZ,
                camera.targetX,
                camera.targetY,
                camera.targetZ,
                0f,
                0f,
                1f,
            )
        val viewProj = Mat4.multiply(projection, view)
        return MeshRaycaster.raycastScreenTap(mesh, targets, screenX, screenY, w, h, viewProj)
    }

    private fun rebuildTextOverlays() {
        val mesh = baseMesh
        if (mesh == null || textStamps.isEmpty()) {
            scene.textOverlays = emptyList()
            cachedTextGeometry.clear()
            return
        }
        val poses = posesForMesh(mesh)
        val activeIds = HashSet<Long>(textStamps.size)
        val draws = ArrayList<OverlayMeshDraw>(textStamps.size)

        for (stamp in textStamps) {
            val stampMesh = textMeshes[stamp.id] ?: continue
            activeIds.add(stamp.id)
            if (poses != null && stamp.partIndex in partsSkipped) continue

            val cached = cachedTextGeometry[stamp.id]
            val geom =
                if (cached != null && cached.first === stampMesh) {
                    cached.second
                } else {
                    val g =
                        MeshGeometry(
                            PreviewGeometry.interleave(stampMesh.positions, stampMesh.normals),
                            stampMesh.indices,
                        )
                    cachedTextGeometry[stamp.id] = stampMesh to g
                    g
                }

            val objWorldAndPivot: Pair<FloatArray, FloatArray> =
                if (poses != null && stamp.partIndex in mesh.parts.indices) {
                    val part = mesh.parts[stamp.partIndex]
                    val pz = (part.minZ + part.maxZ) / 2f
                    val pose = poses[stamp.partIndex]
                    val wm =
                        pose.worldMatrix(
                            part.centerX,
                            part.centerY,
                            pz,
                            plateCenterX,
                            plateCenterY,
                            dropZ,
                            part.halfX,
                            part.halfY,
                            part.halfZ,
                        )
                    wm to floatArrayOf(part.centerX, part.centerY, pz)
                } else {
                    scene.transform to floatArrayOf(pivotX, pivotY, pivotZ)
                }

            val (objWorld, objPivot) = objWorldAndPivot
            val toRaw = Mat4.multiply(Mat4.translation(objPivot[0], objPivot[1], objPivot[2]), stamp.localCenteredMatrix())
            val worldMatrix = Mat4.multiply(objWorld, toRaw)
            val isSelected = stamp.id == selectedTextStampId
            val mc = scene.modelColor
            val modelLuma = 0.299f * mc[0] + 0.587f * mc[1] + 0.114f * mc[2]
            val darkModel = modelLuma < 0.25f
            val color =
                when {
                    stamp.isEngrave && darkModel -> ENGRAVE_ON_DARK_COLOR
                    stamp.isEngrave && isSelected -> ENGRAVE_SELECTED_COLOR
                    stamp.isEngrave -> ENGRAVE_COLOR
                    !stamp.isEngrave && stamp.extruder > 0 && stamp.extruder - 1 in textFilamentPalette.indices ->
                        textFilamentPalette[stamp.extruder - 1]
                    isSelected -> EMBOSS_SELECTED_COLOR
                    else -> EMBOSS_COLOR
                }
            draws.add(
                OverlayMeshDraw(
                    id = stamp.id,
                    geometry = geom,
                    matrix = worldMatrix,
                    color = color,
                    alpha = if (stamp.isEngrave) 0.92f else 1f,
                    polygonOffset = stamp.isEngrave,
                ),
            )
        }
        cachedTextGeometry.keys.retainAll(activeIds)
        scene.textOverlays = draws
    }

    fun nudgeModel(
        dx: Float,
        dy: Float,
    ): Boolean = tryApply(transform.nudged(dx, dy))

    /**
     * The plate movement ([dx], [dy] in mm) that looks like the arrow [direction] points, for
     * the camera the preview is currently drawn with. The setup sheet asks for this instead of
     * hardcoding (0, step): an arrow has to move a piece the way it points on screen, not along
     * the plate's own axes (see [OrbitCamera.plateDelta]).
     */
    fun screenDelta(
        direction: ScreenDirection,
        step: Float,
    ): Pair<Float, Float> = camera.plateDelta(direction, step)

    /** Move the model one step towards a screen direction — what the Move arrows mean. */
    fun nudgeScreen(
        direction: ScreenDirection,
        step: Float,
    ): Boolean {
        val (dx, dy) = screenDelta(direction, step)
        return nudgeModel(dx, dy)
    }

    fun toggleMirror(axis: Char): Boolean = transform.mirrored(axis)?.let(::tryApply) ?: false

    /** Turn the model 90° around one axis — kept for the existing callers of [rotateBy]. */
    fun rotateModel(axis: Char): Boolean = rotateBy(axis, 90f)

    /**
     * Turn the model [degrees] around one axis. Angles are stored mod 360, so eight
     * taps on X read 0° again instead of the old 720°: the number on screen always
     * describes the pose that is drawn and the one the slicer receives.
     */
    fun rotateBy(
        axis: Char,
        degrees: Float,
    ): Boolean = transform.rotated(axis, degrees)?.let(::tryApply) ?: false

    /** "Put this face on the plate" — the six faces of the authored bounding box. */
    fun setFaceDown(face: ModelTransform.Face): Boolean = tryApply(transform.forFace(face))

    /** Apply an absolute Euler orientation (used by Auto-orient / lay flat). */
    fun setOrientation(
        rotX: Float,
        rotY: Float,
        rotZ: Float = transform.rotZ,
    ): Boolean = tryApply(transform.copy(rotX = rotX, rotY = rotY, rotZ = rotZ).normalized())

    /** Uniformly scale the whole model (1.0 = 100%). */
    fun scaleModel(factor: Float): Boolean = tryApplyResize(transform.scaled(factor))

    /** Scale the whole model per local axis (1.0 = 100%). */
    fun scaleModel(
        sx: Float,
        sy: Float,
        sz: Float,
    ): Boolean = tryApplyResize(transform.scaled(sx, sy, sz))

    /** Resize the whole model so [worldAxis] (`'x'`, `'y'`, or `'z'`) measures [targetMm]. */
    fun scaleModelToDimension(
        worldAxis: Char,
        targetMm: Float,
        uniform: Boolean,
    ): Boolean =
        transform.scaledToWorldDimension(worldAxis, targetMm, halfX, halfY, halfZ, uniform)
            ?.let(::tryApplyResize) ?: false

    /** Uniformly scale and centre the whole model so it fits inside the active build volume. */
    fun fitModelToPlate(): Boolean {
        baseMesh ?: return false
        val fitted =
            transform.fitToPlate(halfX, halfY, halfZ, plateHalfX * 2f, plateHalfY * 2f, plateMaxZ)
                ?: return false
        transform = fitted
        updateTransformMatrix()
        return true
    }

    /** The pose the renderer draws — and the pose the slicer has to reproduce. */
    fun currentTransform(): ModelTransform = transform

    /** Half-extents of the model at this pose. Prefer [dimensionsMm] for user-facing mm readouts. */
    fun footprintMm(): FloatArray = transform.extents(halfX, halfY, halfZ)

    /** Full world-space dimensions `(widthX, depthY, heightZ)` in mm at this pose. */
    fun dimensionsMm(): FloatArray = transform.dimensionsMm(halfX, halfY, halfZ)

    fun resetModelTransform() {
        transform = ModelTransform()
        updateTransformMatrix()
    }

    fun modelTransform(): FloatArray = transform.toArray()

    /**
     * Pose the pieces of the current model individually - the preview half of "move this
     * model, leave that one". [poses] is in the order the parser reported the pieces (see
     * model/PartPlacement); [skipped] names the pieces left off the plate; [selected] is the
     * piece the Pieces list has picked, outlined in [PreviewGeometry.SELECTED_PART_COLOR] so the
     * plate answers "which one is Part 3?" on a file of eight identical clips.
     * Passing null (or a model with a single piece) draws the mesh whole with
     * [setModelTransform], as before.
     */
    fun setPartPoses(
        poses: List<ModelTransform>?,
        skipped: Set<Int> = emptySet(),
        selected: Int = -1,
    ) {
        val hadPoses = partPoses != null
        val skippedChanged = partsSkipped != skipped
        partPoses = poses
        partsSkipped = skipped
        selectedPart = selected
        rebuildPartDraws()
        val mesh = baseMesh
        if (mesh != null && poses != null && scene.plate != null && (!camera.userZoomed || !hadPoses || skippedChanged)) {
            val (centerZ, fitRadius) =
                PartPlacement.visiblePlateFraming(mesh, poses, skipped, plateHalfX, plateHalfY)
            val prevTheta = camera.theta
            val prevPhi = camera.phi
            camera.frame(plateCenterX, plateCenterY, centerZ, fitRadius)
            if (hadPoses) {
                camera.theta = prevTheta
                camera.phi = prevPhi
            }
            publishCamera()
        }
    }

    fun partPoses(): List<ModelTransform>? = partPoses

    fun setModelTransform(t: FloatArray) {
        transform = ModelTransform.fromArray(t)
        updateTransformMatrix()
    }

    fun mirrorState(): BooleanArray = booleanArrayOf(transform.mirrorX, transform.mirrorY, transform.mirrorZ)

    fun clearModel() {
        baseMesh = null
        baseVertices = null
        modelFilamentColors = null
        textStamps = emptyList()
        textMeshes = emptyMap()
        cachedTextGeometry.clear()
        transform = ModelTransform()
        scene.clearGeometry()
        requestRender()
    }

    private fun tryApply(next: ModelTransform): Boolean {
        baseMesh ?: return false
        val fits =
            next.withinPlate(
                pivotX,
                pivotY,
                halfX,
                halfY,
                halfZ,
                plateCenterX - plateHalfX,
                plateCenterX + plateHalfX,
                plateCenterY - plateHalfY,
                plateCenterY + plateHalfY,
                PLATE_EPSILON,
                plateMaxZ,
            )
        if (!fits) return false
        transform = next
        updateTransformMatrix()
        return true
    }

    private fun tryApplyResize(candidate: ModelTransform): Boolean {
        baseMesh ?: return false
        val resolved =
            transform.resolveResize(
                candidate = candidate,
                halfX = halfX,
                halfY = halfY,
                halfZ = halfZ,
                plateW = plateHalfX * 2f,
                plateH = plateHalfY * 2f,
                plateZ = plateMaxZ,
                epsilon = PLATE_EPSILON,
            ) ?: return false
        transform = resolved
        updateTransformMatrix()
        return true
    }

    private fun updateTransformMatrix() {
        scene.transform = transform.worldMatrix(pivotX, pivotY, pivotZ, plateCenterX, plateCenterY, dropZ, halfX, halfY, halfZ)
        rebuildTextOverlays()
        requestRender()
    }

    /** Outline width for the selected piece: ~2.5 mm on a 256 mm bed. */
    private fun outlineThicknessMm(): Float = max(1f, min(plateHalfX, plateHalfY) * 0.02f)

    /**
     * Fill PreviewScene.partDraws (and PreviewScene.modelGroups for single-part multi-colour
     * models) from baseMesh, its poses, and any active multi-colour filament palette.
     */
    private fun rebuildPartDraws() {
        val mesh = baseMesh ?: return
        val verts = baseVertices ?: return
        val palette = modelFilamentColors
        val ext = mesh.triExtruders
        val k = palette?.size ?: 0
        val useMultiColor = k > 0 && ext != null && ext.size * 3 == mesh.indices.size
        val poses = posesForMesh(mesh)

        if (poses != null) {
            scene.modelGroups = null
            if (useMultiColor && palette != null && ext != null) {
                val ordered = IntArray(mesh.indices.size)
                val draws = ArrayList<ModelPartDraw>(mesh.parts.size * 2)
                val counts = IntArray(k)
                val starts = IntArray(k + 1)
                val cursor = IntArray(k)
                mesh.parts.forEachIndexed { index, part ->
                    val off = part.indexOffset
                    val cnt = part.indexCount
                    if (index in partsSkipped || cnt <= 0) {
                        if (cnt > 0) System.arraycopy(mesh.indices, off, ordered, off, cnt)
                        return@forEachIndexed
                    }
                    counts.fill(0)
                    val triStart = off / 3
                    val triCount = cnt / 3
                    for (t in triStart until triStart + triCount) {
                        val f = (ext[t] - 1).coerceIn(0, k - 1)
                        counts[f]++
                    }
                    starts[0] = off
                    for (i in 0 until k) {
                        starts[i + 1] = starts[i] + counts[i] * 3
                        cursor[i] = starts[i]
                    }
                    for (t in triStart until triStart + triCount) {
                        val f = (ext[t] - 1).coerceIn(0, k - 1)
                        val o = cursor[f]
                        ordered[o] = mesh.indices[t * 3]
                        ordered[o + 1] = mesh.indices[t * 3 + 1]
                        ordered[o + 2] = mesh.indices[t * 3 + 2]
                        cursor[f] = o + 3
                    }
                    val pose = poses[index]
                    val matrix =
                        pose.worldMatrix(
                            part.centerX,
                            part.centerY,
                            (part.minZ + part.maxZ) / 2f,
                            plateCenterX,
                            plateCenterY,
                            dropZ,
                            part.halfX,
                            part.halfY,
                            part.halfZ,
                        )
                    // The selected piece keeps its filament colours (a gold fill would hide
                    // exactly what a multi-colour user needs to check) and gets a gold outline.
                    val outline =
                        if (index == selectedPart) {
                            PreviewGeometry.outlineMatrix(matrix, part, outlineThicknessMm())
                        } else {
                            null
                        }
                    for (f in 0 until k) {
                        if (counts[f] <= 0) continue
                        draws.add(
                            ModelPartDraw(
                                indexOffset = starts[f],
                                indexCount = counts[f] * 3,
                                matrix = matrix,
                                color = palette[f],
                                outlineMatrix = outline,
                            ),
                        )
                    }
                }
                scene.model = MeshGeometry(verts, ordered)
                scene.partDraws = draws
            } else {
                if (scene.model?.indices !== mesh.indices) {
                    scene.model = MeshGeometry(verts, mesh.indices)
                }
                scene.partDraws =
                    buildList {
                        mesh.parts.forEachIndexed { index, part ->
                            if (index in partsSkipped) return@forEachIndexed
                            val pose = poses[index]
                            val matrix =
                                pose.worldMatrix(
                                    part.centerX,
                                    part.centerY,
                                    (part.minZ + part.maxZ) / 2f,
                                    plateCenterX,
                                    plateCenterY,
                                    dropZ,
                                    part.halfX,
                                    part.halfY,
                                    part.halfZ,
                                )
                            // Same as multi-colour: the selected piece keeps its filament colour
                            // and gets a gold outline instead of a solid gold fill.
                            add(
                                ModelPartDraw(
                                    indexOffset = part.indexOffset,
                                    indexCount = part.indexCount,
                                    matrix = matrix,
                                    color = null,
                                    outlineMatrix =
                                        if (index == selectedPart) {
                                            PreviewGeometry.outlineMatrix(matrix, part, outlineThicknessMm())
                                        } else {
                                            null
                                        },
                                ),
                            )
                        }
                    }
            }
            rebuildTextOverlays()
            requestRender()
            return
        }

        // Single-part model (no per-part poses): group triangles by filament when multi-colour.
        scene.partDraws = emptyList()
        if (useMultiColor && palette != null && ext != null) {
            val counts = IntArray(k)
            for (e in ext) counts[(e - 1).coerceIn(0, k - 1)]++
            val starts = IntArray(k + 1)
            for (i in 0 until k) starts[i + 1] = starts[i] + counts[i] * 3
            val cursor = starts.copyOf(k)
            val ordered = IntArray(mesh.indices.size)
            for (t in ext.indices) {
                val f = (ext[t] - 1).coerceIn(0, k - 1)
                val o = cursor[f]
                ordered[o] = mesh.indices[t * 3]
                ordered[o + 1] = mesh.indices[t * 3 + 1]
                ordered[o + 2] = mesh.indices[t * 3 + 2]
                cursor[f] = o + 3
            }
            scene.model = MeshGeometry(verts, ordered)
            scene.modelGroups =
                (0 until k)
                    .filter { counts[it] > 0 }
                    .map { MeshDrawGroup(starts[it], counts[it] * 3, palette[it]) }
        } else {
            if (scene.model?.indices !== mesh.indices) {
                scene.model = MeshGeometry(verts, mesh.indices)
            }
            scene.modelGroups = null
        }
        rebuildTextOverlays()
        requestRender()
    }

    /**
     * The poses to draw [mesh] with: [partPoses] only describe it when they carry one pose for
     * every piece of a multi-piece file. Anything else (a plain STL, a decimated copy, a pose
     * list from a different file) has no per-piece answer, so the caller draws the mesh whole
     * with the single [transform] and the pieces stay as the file authored them.
     */
    private fun posesForMesh(mesh: MeshData): List<ModelTransform>? =
        partPoses?.takeIf { mesh.parts.size > 1 && it.size == mesh.parts.size }

    private fun publishCamera() {
        scene.camera = CameraState.from(camera)
        requestRender()
    }

    private fun effectiveRadius(): Float {
        if (camera.userZoomed) return camera.radius
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return camera.radius
        return camera.fitRadius(w, h, FIELD_OF_VIEW_DEGREES, FIT_MARGIN)
    }

    private fun startAutoRotate() {
        if (paused || destroyed || frameScheduled) return
        frameScheduled = true
        choreographer.postFrameCallback(frameCallback)
    }

    private fun stopAutoRotate() {
        choreographer.removeFrameCallback(frameCallback)
        frameScheduled = false
    }

    private companion object {
        const val FIELD_OF_VIEW_DEGREES = 40f
        const val FIT_MARGIN = 1.25f
        const val AUTO_ROTATE_STEP = 0.004f
        const val ROTATE_SENSITIVITY = 0.008f
        const val PLATE_EPSILON = 1e-2f
        val ENGRAVE_COLOR = floatArrayOf(0.18f, 0.20f, 0.24f)
        val ENGRAVE_SELECTED_COLOR = floatArrayOf(0.10f, 0.11f, 0.14f)
        val ENGRAVE_ON_DARK_COLOR = floatArrayOf(0.74f, 0.79f, 0.86f)
        val EMBOSS_COLOR = floatArrayOf(0.95f, 0.96f, 0.98f)
        val EMBOSS_SELECTED_COLOR = floatArrayOf(0.98f, 0.78f, 0.25f)
    }
}
