package world.yemyat.slicepilot

import android.content.Context
import java.io.File

object NativeLib {
    interface SliceCallback {
        fun onProgress(
            step: Int,
            text: String,
            percent: Int,
        )
    }

    /** Receives 0..100 progress updates while [parsePreviewMesh] runs. */
    interface PreviewCallback {
        fun onProgress(percent: Int)
    }

    @Volatile
    private var initialized = false

    @Volatile
    var isLoaded = false
        private set

    @Volatile
    private var fontsDirPath: String = ""

    fun fontPathFor(fontId: String): String {
        val font = world.yemyat.slicepilot.model.TextFont.byId(fontId)
        return if (fontsDirPath.isNotEmpty()) File(fontsDirPath, font.assetFile).absolutePath else ""
    }

    /**
     * Loads the native engine. Returns false (instead of crashing) when the
     * library is missing, e.g. after a corrupted Play install shows
     * "dlopen failed: library libslice_core.so not found".
     */
    fun init(context: Context): Boolean {
        if (initialized) return true
        try {
            System.loadLibrary("slice_core")
        } catch (e: UnsatisfiedLinkError) {
            android.util.Log.e("NativeLib", "slice_core load failed", e)
            world.yemyat.slicepilot.tracking.EventNotifier.trackEvent(
                "native_lib_load_failed",
                mapOf("message" to (e.message ?: "")),
            )
            return false
        }
        isLoaded = true
        val dataDir = context.getDir("slic3r", Context.MODE_PRIVATE).absolutePath
        val resDir = context.applicationInfo.dataDir + "/resources"
        ensureProfilesCopied(context, resDir, dataDir)
        fontsDirPath = File(resDir, "fonts").absolutePath
        ensureFontsCopied(context, File(resDir, "fonts"))
        nativeInit(dataDir, resDir)
        initialized = true
        return true
    }

    private fun ensureFontsCopied(
        context: Context,
        dest: File,
    ) {
        val version =
            try {
                context.packageManager
                    .getPackageInfo(context.packageName, 0)
                    .longVersionCode
                    .toString()
            } catch (e: Exception) {
                "0"
            }
        val stamp = File(dest, ".fonts-version")
        val allPresent =
            world.yemyat.slicepilot.model.TextFont.BUNDLED.all { File(dest, it.assetFile).exists() }
        if (allPresent && runCatching { stamp.readText() }.getOrNull() == version) return
        dest.mkdirs()
        copyAssetDir(context.assets, "fonts", dest)
        runCatching { stamp.writeText(version) }
    }

    private fun ensureProfilesCopied(
        context: Context,
        resDir: String,
        dataDir: String,
    ) {
        // resources_dir()/profiles is used by find_preset_vendor() and load_system_models_from_json().
        copyProfilesTo(context, File(resDir, "profiles"))
        // data_dir()/system is the canonical system preset location read by load_system_presets_from_json().
        copyProfilesTo(context, File(dataDir, "system"))
    }

    private fun copyProfilesTo(
        context: Context,
        dest: File,
    ) {
        // Re-sync the bundled presets whenever the app updates or new vendor JSONs are added:
        // a one-time copy never delivers profiles added by a release (multi-vendor profiles,
        // new machine types, dual-nozzle / Canvas variants) to upgrading or debug installs.
        val version =
            try {
                context.packageManager
                    .getPackageInfo(context.packageName, 0)
                    .longVersionCode
                    .toString()
            } catch (e: Exception) {
                "0"
            }
        val stampValue = "$version-multi-vendor-v1"
        val stamp = File(dest, ".presets-version")
        val assetVendors =
            runCatching { context.assets.list("profiles") }.getOrNull().orEmpty()
                .filter { it.endsWith(".json", ignoreCase = true) }
        val allVendorsPresent =
            assetVendors.isNotEmpty() && assetVendors.all { File(dest, it).exists() }
        if (allVendorsPresent && runCatching { stamp.readText() }.getOrNull() == stampValue) return
        dest.mkdirs()
        copyAssetDir(context.assets, "profiles", dest)
        runCatching { stamp.writeText(stampValue) }
    }

    private fun copyAssetDir(
        assets: android.content.res.AssetManager,
        assetPath: String,
        dest: File,
    ) {
        val children = assets.list(assetPath) ?: return
        if (children.isEmpty()) return
        dest.mkdirs()
        for (child in children) {
            val childAsset = "$assetPath/$child"
            val childDest = File(dest, child)
            val sub = assets.list(childAsset)
            if (sub != null && sub.isNotEmpty()) {
                copyAssetDir(assets, childAsset, childDest)
            } else {
                assets.open(childAsset).use { input ->
                    childDest.outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
    }

    external fun nativeInit(
        dataDir: String,
        resDir: String,
    )

    external fun nativeSlice(
        modelPath: String,
        iniConfig: String,
        outPath: String,
        callback: SliceCallback,
    ): Boolean

    external fun nativeSliceWithPreset(
        modelPath: String,
        printerName: String,
        filamentName: String,
        processName: String,
        outPath: String,
        callback: SliceCallback,
    ): Boolean

    external fun nativeGetPrinters(): String

    external fun nativeGetFilaments(): String

    external fun nativeGetProcesses(): String

    external fun nativeSelectPrinter(printerName: String): Boolean

    external fun nativeSelectProcess(processName: String): Boolean

    external fun nativeGetCompatibleProcesses(): String

    external fun nativeGetCompatibleFilaments(): String

    external fun nativeInspectModel(modelPath: String): String

    /**
     * The flush volumes (mm³) a slice would use for these filaments and colours before any user
     * edit: a row-major n x n block, row = from, column = to, for the first nozzle. Null when the
     * presets cannot be resolved or fewer than two colours are given.
     */
    external fun nativeComputeFlushMatrix(
        printerName: String,
        filamentNames: Array<String>,
        colours: Array<String>,
    ): FloatArray?

    /**
     * Lightweight pre-slice estimate of whether the prime tower fits beside the placed model
     * (no 3MF reload). Returns 5 floats: `[status (0=ok, 1=will_shift, 2=no_room), shiftDx,
     * shiftDy, towerW, towerD]`, or null if presets cannot be resolved.
     */
    external fun nativeCheckPrimeTowerFit(
        printerName: String,
        filamentNames: Array<String>,
        processName: String,
        overridesIni: String,
        multiColour: Boolean,
        modelW: Float,
        modelD: Float,
        modelH: Float,
        modelOffsetX: Float,
        modelOffsetY: Float,
        allowModelShift: Boolean,
    ): FloatArray?

    external fun nativeSliceWithOverrides(
        modelPath: String,
        printerName: String,
        filamentNames: Array<String>,
        processName: String,
        overridesIni: String,
        multiColour: Boolean,
        outPath: String,
        callback: SliceCallback,
    ): Boolean

    external fun nativeSetModelTransform(
        rotX: Float,
        rotY: Float,
        rotZ: Float,
        mirrorX: Boolean,
        mirrorY: Boolean,
        mirrorZ: Boolean,
        offsetX: Float,
        offsetY: Float,
        scaleX: Float = 1f,
        scaleY: Float = 1f,
        scaleZ: Float = 1f,
    )

    /**
     * Per-piece placement: one flat array holding a row of twelve floats per piece, in the
     * order the parser reported them -
     * `[rotX, rotY, rotZ, mirrorX, mirrorY, mirrorZ, offsetX, offsetY, scaleX, scaleY, scaleZ, print]` -
     * degrees, 0/1 flags, offset in mm relative to the bed centre, scale factors, and 1 to print
     * the piece / 0 to leave it off the plate. [rowCount] is the number of rows packed in [poses].
     *
     * The slicer applies one pose per object instead of moving the whole model as a unit,
     * which is what makes "print only this model out of the 3MF", "resize one piece", and
     * "slide the two models together so they fit the plate" possible: all are placement data,
     * not a re-mesh.
     *
     * A null array, a size that is not rowCount * 12, or a rowCount that does not match the
     * number of objects in the model clears the poses, and the file is placed by
     * [nativeSetModelTransform] alone, exactly as before pieces existed. Above 512 rows the
     * same fallback applies rather than placing part of the model from stale data.
     */
    external fun nativeSetPartPoses(
        poses: FloatArray?,
        rowCount: Int,
    )

    /**
     * Whether the next slice may slide the whole model aside to make room for the prime tower.
     * The app passes true only for a layout nobody placed by hand (auto-arranged pieces, or a
     * centred model); otherwise the tower has to fit around the model where it is.
     */
    external fun nativeSetAllowModelShift(allow: Boolean)

    external fun nativeSetTextModifiers(
        partIndices: IntArray?,
        texts: Array<String>?,
        fontPaths: Array<String>?,
        sizes: FloatArray?,
        depths: FloatArray?,
        engraves: BooleanArray?,
        extruders: IntArray?,
        matrices: FloatArray?,
    )

    /**
     * Hands the native side the model mesh text stamps are wrapped onto (raw positions + triangle
     * indices, the buffers the preview renders). Null clears it.
     */
    private external fun nativeSetTextSurface(
        positions: FloatArray?,
        indices: IntArray?,
    )

    fun setTextSurface(mesh: world.yemyat.slicepilot.model.MeshData?) {
        if (!isLoaded) return
        try {
            nativeSetTextSurface(mesh?.positions, mesh?.indices)
        } catch (t: Throwable) {
            android.util.Log.w("NativeLib", "nativeSetTextSurface failed", t)
        }
    }

    private external fun nativeBuildTextMesh(
        text: String,
        fontPath: String,
        sizeMm: Float,
        depthMm: Float,
        engrave: Boolean,
        localMatrix: FloatArray?,
        pivotX: Float,
        pivotY: Float,
        pivotZ: Float,
        indexOffset: Int,
        indexCount: Int,
    ): Array<Any>?

    /** Preview mesh of one stamp (text-local mm) and how well it fits the surface under it. */
    data class TextPreview(
        val mesh: world.yemyat.slicepilot.model.MeshData,
        val fit: world.yemyat.slicepilot.model.TextFit?,
    )

    /**
     * Where a stamp sits on the surface set by [setTextSurface]: its centered-object matrix
     * ([world.yemyat.slicepilot.model.TextStamp.localCenteredMatrix]), the raw-mesh pivot it is
     * centered on, and the triangle index range of its part (indexCount < 0 = whole mesh).
     */
    data class TextPlacement(
        val localMatrix: FloatArray,
        val pivotX: Float,
        val pivotY: Float,
        val pivotZ: Float,
        val indexOffset: Int,
        val indexCount: Int,
    )

    fun buildTextPreviewMesh(
        text: String,
        fontId: String,
        sizeMm: Float,
        depthMm: Float,
        engrave: Boolean,
        placement: TextPlacement? = null,
    ): TextPreview? {
        if (!isLoaded || text.isBlank()) return null
        val fontPath = fontPathFor(fontId)
        if (fontPath.isEmpty()) return null
        val parts =
            try {
                nativeBuildTextMesh(
                    text,
                    fontPath,
                    sizeMm,
                    depthMm,
                    engrave,
                    placement?.localMatrix,
                    placement?.pivotX ?: 0f,
                    placement?.pivotY ?: 0f,
                    placement?.pivotZ ?: 0f,
                    placement?.indexOffset ?: 0,
                    placement?.indexCount ?: -1,
                )
            } catch (t: Throwable) {
                android.util.Log.w("NativeLib", "nativeBuildTextMesh failed", t)
                null
            } ?: return null
        return try {
            val pos = parts[0] as FloatArray
            val nrm = parts[1] as FloatArray
            val idx = parts[2] as IntArray
            val bb = parts[3] as FloatArray
            val fit = if (placement != null) world.yemyat.slicepilot.model.TextFit.fromNative(parts.getOrNull(4) as? FloatArray) else null
            TextPreview(
                world.yemyat.slicepilot.model.MeshData(
                    pos,
                    nrm,
                    idx,
                    bb[0],
                    bb[1],
                    bb[2],
                    bb[3],
                    bb[4],
                    bb[5],
                ),
                fit,
            )
        } catch (t: Throwable) {
            android.util.Log.e("NativeLib", "nativeBuildTextMesh decode failed", t)
            null
        }
    }

    external fun nativeCancel()

    external fun nativeIsRunning(): Boolean

    external fun nativeGetError(): String

    external fun nativeGetVersion(): String

    private external fun nativeParsePreview(
        path: String,
        targetTris: Int,
        callback: PreviewCallback?,
    ): Array<Any>?

    /**
     * Parses a model with the fast streaming preview parser and simplifies it for the
     * preview (slicing always re-reads the full-resolution file). Null when the native
     * path is unavailable; callers fall back to the Kotlin parser.
     * [onProgress] receives 0..100 percentages while the parse runs.
     *
     * The raw tuple is `[positions, normals, indices, bbox(6), Array<MeshPart>]`; older
     * libraries return the first four only, which leaves [MeshData.parts] empty and the
     * mesh treated as one anonymous piece.
     */
    fun parsePreviewMesh(
        path: String,
        targetTris: Int,
        onProgress: (Int) -> Unit = {},
    ): world.yemyat.slicepilot.model.MeshData? {
        if (!isLoaded) return null
        val callback =
            object : PreviewCallback {
                override fun onProgress(percent: Int) = onProgress(percent)
            }
        val parts =
            try {
                nativeParsePreview(path, targetTris, callback)
            } catch (t: Throwable) {
                android.util.Log.w("NativeLib", "nativeParsePreview failed", t)
                null
            } ?: return null
        return try {
            val pos = parts[0] as FloatArray
            val nrm = parts[1] as FloatArray
            val idx = parts[2] as IntArray
            val bb = parts[3] as FloatArray
            // Pieces arrive as a flat row table plus their names (older libraries stop after
            // the bbox, which leaves the mesh as one anonymous piece).
            val rows = parts.getOrNull(4) as? FloatArray ?: FloatArray(0)
            val names = (parts.getOrNull(5) as? Array<*>)?.mapNotNull { it as? String } ?: emptyList()
            val triExtruders = parts.getOrNull(6) as? IntArray
            val pieces: List<world.yemyat.slicepilot.model.MeshPart> =
                world.yemyat.slicepilot.model.MeshPart
                    .fromRows(rows, names)
            world.yemyat.slicepilot.model.MeshData(
                pos,
                nrm,
                idx,
                bb[0],
                bb[1],
                bb[2],
                bb[3],
                bb[4],
                bb[5],
                pieces,
                triExtruders,
            )
        } catch (t: Throwable) {
            android.util.Log.e("NativeLib", "nativeParsePreview result decode failed", t)
            null
        }
    }
}
