package world.yemyat.slicepilot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import world.yemyat.slicepilot.model.GcodePreview
import world.yemyat.slicepilot.model.GcodePreviewParser
import world.yemyat.slicepilot.model.GcodeStats
import world.yemyat.slicepilot.tracking.EventNotifier
import world.yemyat.slicepilot.tracking.TrackingBootstrap
import java.io.File

data class SliceServiceState(
    val jobId: Long = 0L,
    val isRunning: Boolean = false,
    val progress: Float = 0f,
    val status: String = "",
    val gcodePath: String? = null,
    val preview: GcodePreview? = null,
    val stats: GcodeStats? = null,
    val error: String? = null,
    val autoPrint: Boolean = false,
)

data class SliceTransform(
    val rotX: Float = 0f,
    val rotY: Float = 0f,
    val rotZ: Float = 0f,
    val mirrorX: Boolean = false,
    val mirrorY: Boolean = false,
    val mirrorZ: Boolean = false,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val scaleZ: Float = 1f,
)

class SliceForegroundService : Service() {
    companion object {
        const val ACTION_START = "world.yemyat.slicepilot.action.START_SLICE"
        const val ACTION_CANCEL = "world.yemyat.slicepilot.action.CANCEL_SLICE"

        const val EXTRA_JOB_ID = "job_id"
        const val EXTRA_MODEL_PATH = "model_path"
        const val EXTRA_PRINTER = "printer"
        const val EXTRA_FILAMENT = "filament"
        const val EXTRA_FILAMENTS = "filaments"
        const val EXTRA_MULTI_COLOUR = "multi_colour"
        const val EXTRA_PROCESS = "process"
        const val EXTRA_OVERRIDES = "overrides"
        const val EXTRA_SUPPORT_FILAMENT = "support_filament"
        const val EXTRA_OUT_PATH = "out_path"
        const val EXTRA_AUTO_PRINT = "auto_print"
        const val EXTRA_ROT_X = "rot_x"
        const val EXTRA_ROT_Y = "rot_y"
        const val EXTRA_ROT_Z = "rot_z"
        const val EXTRA_MIRROR_X = "mirror_x"
        const val EXTRA_MIRROR_Y = "mirror_y"
        const val EXTRA_MIRROR_Z = "mirror_z"
        const val EXTRA_OFFSET_X = "offset_x"
        const val EXTRA_OFFSET_Y = "offset_y"
        const val EXTRA_SCALE_X = "scale_x"
        const val EXTRA_SCALE_Y = "scale_y"
        const val EXTRA_SCALE_Z = "scale_z"

        // Per-piece placement: the flat pose rows (NativeLib.nativeSetPartPoses) and how many
        // pieces they describe. Absent/null means "no per-piece opinion" and the single
        // transform above places the whole model, as before pieces existed.
        const val EXTRA_PART_POSE_ROWS = "part_pose_rows"
        const val EXTRA_PART_POSE_COUNT = "part_pose_count"
        const val EXTRA_ALLOW_MODEL_SHIFT = "allow_model_shift"

        // Text engraving/embossing modifiers applied during slicing.
        const val EXTRA_TEXT_PART_INDICES = "text_part_indices"
        const val EXTRA_TEXT_STRINGS = "text_strings"
        const val EXTRA_TEXT_FONT_PATHS = "text_font_paths"
        const val EXTRA_TEXT_SIZES = "text_sizes"
        const val EXTRA_TEXT_DEPTHS = "text_depths"
        const val EXTRA_TEXT_ENGRAVES = "text_engraves"
        const val EXTRA_TEXT_EXTRUDERS = "text_extruders"
        const val EXTRA_TEXT_MATRICES = "text_matrices"

        private const val CHANNEL_PROGRESS = "slice_progress"
        private const val CHANNEL_RESULT = "slice_result"
        private const val GROUP_SLICE = "world.yemyat.slicepilot.slice"
        private const val NOTIFICATION_ID = 4201
        internal const val RESULT_NOTIFICATION_ID = 4202

        private val _state = MutableStateFlow(SliceServiceState())
        val state: StateFlow<SliceServiceState> = _state.asStateFlow()

        fun start(
            context: Context,
            jobId: Long,
            modelPath: String,
            printer: String,
            filament: String,
            process: String,
            overrides: String,
            supportFilament: String = "",
            filaments: Array<String>? = null,
            multiColour: Boolean = false,
            outPath: String,
            autoPrint: Boolean,
            transform: SliceTransform,
            partPoseRows: FloatArray? = null,
            partPoseCount: Int = 0,
            allowModelShift: Boolean = false,
            textModifiers: world.yemyat.slicepilot.model.PackedTextModifiers? = null,
        ) {
            val resolvedFilaments =
                filaments?.filter { it.isNotBlank() }?.toTypedArray()?.takeIf { it.isNotEmpty() }
                    ?: listOfNotNull(filament.takeIf { it.isNotBlank() }, supportFilament.takeIf { it.isNotBlank() }).toTypedArray()
            val intent =
                Intent(context, SliceForegroundService::class.java).apply {
                    action = ACTION_START
                    putExtra(EXTRA_JOB_ID, jobId)
                    putExtra(EXTRA_MODEL_PATH, modelPath)
                    putExtra(EXTRA_PRINTER, printer)
                    putExtra(EXTRA_FILAMENT, resolvedFilaments.firstOrNull().orEmpty())
                    putExtra(EXTRA_FILAMENTS, resolvedFilaments)
                    putExtra(EXTRA_MULTI_COLOUR, multiColour)
                    putExtra(EXTRA_PROCESS, process)
                    putExtra(EXTRA_OVERRIDES, overrides)
                    putExtra(EXTRA_SUPPORT_FILAMENT, supportFilament)
                    putExtra(EXTRA_OUT_PATH, outPath)
                    putExtra(EXTRA_AUTO_PRINT, autoPrint)
                    putExtra(EXTRA_ROT_X, transform.rotX)
                    putExtra(EXTRA_ROT_Y, transform.rotY)
                    putExtra(EXTRA_ROT_Z, transform.rotZ)
                    putExtra(EXTRA_MIRROR_X, transform.mirrorX)
                    putExtra(EXTRA_MIRROR_Y, transform.mirrorY)
                    putExtra(EXTRA_MIRROR_Z, transform.mirrorZ)
                    putExtra(EXTRA_OFFSET_X, transform.offsetX)
                    putExtra(EXTRA_OFFSET_Y, transform.offsetY)
                    putExtra(EXTRA_SCALE_X, transform.scaleX)
                    putExtra(EXTRA_SCALE_Y, transform.scaleY)
                    putExtra(EXTRA_SCALE_Z, transform.scaleZ)
                    putExtra(EXTRA_PART_POSE_ROWS, partPoseRows)
                    putExtra(EXTRA_PART_POSE_COUNT, partPoseCount)
                    putExtra(EXTRA_ALLOW_MODEL_SHIFT, allowModelShift)
                    if (textModifiers != null && textModifiers.count > 0) {
                        putExtra(EXTRA_TEXT_PART_INDICES, textModifiers.partIndices)
                        putExtra(EXTRA_TEXT_STRINGS, textModifiers.texts)
                        putExtra(EXTRA_TEXT_FONT_PATHS, textModifiers.fontPaths)
                        putExtra(EXTRA_TEXT_SIZES, textModifiers.sizes)
                        putExtra(EXTRA_TEXT_DEPTHS, textModifiers.depths)
                        putExtra(EXTRA_TEXT_ENGRAVES, textModifiers.engraves)
                        putExtra(EXTRA_TEXT_EXTRUDERS, textModifiers.extruders)
                        putExtra(EXTRA_TEXT_MATRICES, textModifiers.matrices)
                    }
                }
            // Mark the job active synchronously before the async startForegroundService dispatch so
            // AppViewModel.observeSliceService never sees a stale jobId=0L emission and bounces
            // Screen.Slicing back to PrintSetup before onStartCommand runs.
            _state.value =
                SliceServiceState(
                    jobId = jobId,
                    isRunning = true,
                    progress = 0f,
                    status = AppStrings.get(R.string.vm_starting),
                    autoPrint = autoPrint,
                )
            startService(context, intent)
        }

        fun cancel(
            context: Context,
            jobId: Long,
        ) {
            if (!_state.value.isRunning) return
            val intent =
                Intent(context, SliceForegroundService::class.java).apply {
                    action = ACTION_CANCEL
                    putExtra(EXTRA_JOB_ID, jobId)
                }
            startService(context, intent)
        }

        fun clearFinishedJob() {
            _state.update {
                if (it.isRunning) it else it.copy(jobId = 0L)
            }
        }

        /** Create the notification channels (idempotent; also restores user-deleted ones). */
        private fun ensureChannels(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_PROGRESS, context.getString(R.string.slicing), NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                    description = context.getString(R.string.sys_channel_slicing_desc)
                },
            )
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_RESULT, context.getString(R.string.sys_channel_slice_results), NotificationManager.IMPORTANCE_HIGH).apply {
                    description = context.getString(R.string.sys_channel_slice_results_desc)
                },
            )
        }

        /**
         * True when the FGS progress notification can actually be posted. When the user
         * blocks the app's notifications the system refuses the startForeground
         * notification and kills the process with
         * RemoteServiceException$CannotPostForegroundServiceNotificationException
         * ("Bad notification for startForeground") — an async, uncatchable crash.
         * Slicing then runs as a plain started service (user-initiated, so the
         * background-start restrictions do not apply).
         */
        private fun notificationsUsable(context: Context): Boolean {
            val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
            // A user-deleted channel reads back null and cannot host the FGS
            // notification ("Bad notification" crash): recreate it first.
            if (mgr.getNotificationChannel(CHANNEL_PROGRESS) == null) ensureChannels(context)
            val importance =
                mgr.getNotificationChannel(CHANNEL_PROGRESS)?.importance
                    ?: NotificationManager.IMPORTANCE_LOW
            return importance != NotificationManager.IMPORTANCE_NONE
        }

        private fun startService(
            context: Context,
            intent: Intent,
        ) {
            if (!notificationsUsable(context)) {
                runCatching { context.startService(intent) }
                return
            }
            // Android 12+ throws ForegroundServiceStartNotAllowedException when a
            // dataSync service is started from the background: slicing then runs as a
            // plain started service (user-initiated; see notificationsUsable).
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { runCatching { context.startService(intent) } }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var sliceJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var lastNotifyAt = 0L

    override fun onCreate() {
        super.onCreate()
        TrackingBootstrap.ensure(this)
        AppStrings.init(this)
        NativeLib.init(this)
        createNotificationChannels()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        when (intent?.action) {
            ACTION_START -> {
                startSlicing(intent)
            }

            ACTION_CANCEL -> {
                cancelSlicing(intent.getLongExtra(EXTRA_JOB_ID, 0L))
            }

            else -> {
                if (intent != null) {
                    ensureForeground(buildProgressNotification(getString(R.string.ui_working), _state.value.progress))
                }
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(
        startId: Int,
        fgsType: Int,
    ) {
        // Android 15+ enforces a 6-hour per-24h cap on dataSync foreground services. Stop cleanly
        // instead of letting the system kill the process with ForegroundServiceDidNotStopInTimeException.
        sliceJob?.cancel()
        NativeLib.nativeCancel()
        _state.update {
            it.copy(
                isRunning = false,
                progress = 0f,
                status = getString(R.string.sys_slice_timed_out),
                error = getString(R.string.sys_slice_time_limit),
            )
        }
        stopAndClear()
    }

    override fun onDestroy() {
        sliceJob?.cancel()
        if (_state.value.isRunning) {
            NativeLib.nativeCancel()
            // "Cancelled" is a sentinel matched by AppViewModel.observeSliceService and never shown
            // (it always comes with jobId = 0), so it stays untranslated.
            _state.update { it.copy(isRunning = false, jobId = 0L, status = "Cancelled") }
        }
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        scope.cancel()
        super.onDestroy()
    }

    private fun startSlicing(intent: Intent) {
        val jobId = intent.getLongExtra(EXTRA_JOB_ID, 0L)
        val modelPath = intent.getStringExtra(EXTRA_MODEL_PATH)
        val printer = intent.getStringExtra(EXTRA_PRINTER)
        val filament = intent.getStringExtra(EXTRA_FILAMENT)
        val process = intent.getStringExtra(EXTRA_PROCESS)
        val outPath = intent.getStringExtra(EXTRA_OUT_PATH)
        if (jobId == 0L || modelPath.isNullOrBlank() || printer.isNullOrBlank() || filament.isNullOrBlank() || process.isNullOrBlank() ||
            outPath.isNullOrBlank()
        ) {
            if (jobId != 0L && _state.value.jobId == jobId) {
                _state.value = SliceServiceState(status = "Cancelled")
            }
            stopSelf()
            return
        }
        if (!NativeLib.isLoaded) {
            EventNotifier.trackEvent("slice_skipped_native_missing", emptyMap())
            if (_state.value.jobId == jobId) {
                _state.value = SliceServiceState(jobId = jobId, isRunning = false, error = getString(R.string.sys_slicer_engine_failed))
            }
            stopSelf()
            return
        }

        val overrides = intent.getStringExtra(EXTRA_OVERRIDES).orEmpty()
        val supportFilament = intent.getStringExtra(EXTRA_SUPPORT_FILAMENT).orEmpty()
        val multiColour = intent.getBooleanExtra(EXTRA_MULTI_COLOUR, false)
        val filaments =
            intent.getStringArrayExtra(EXTRA_FILAMENTS)?.filter { it.isNotBlank() }?.toTypedArray()?.takeIf { it.isNotEmpty() }
                ?: listOfNotNull(filament.takeIf { it.isNotBlank() }, supportFilament.takeIf { it.isNotBlank() }).toTypedArray()
        val autoPrint = intent.getBooleanExtra(EXTRA_AUTO_PRINT, false)
        val transform =
            SliceTransform(
                rotX = intent.getFloatExtra(EXTRA_ROT_X, 0f),
                rotY = intent.getFloatExtra(EXTRA_ROT_Y, 0f),
                rotZ = intent.getFloatExtra(EXTRA_ROT_Z, 0f),
                mirrorX = intent.getBooleanExtra(EXTRA_MIRROR_X, false),
                mirrorY = intent.getBooleanExtra(EXTRA_MIRROR_Y, false),
                mirrorZ = intent.getBooleanExtra(EXTRA_MIRROR_Z, false),
                offsetX = intent.getFloatExtra(EXTRA_OFFSET_X, 0f),
                offsetY = intent.getFloatExtra(EXTRA_OFFSET_Y, 0f),
                scaleX = intent.getFloatExtra(EXTRA_SCALE_X, 1f),
                scaleY = intent.getFloatExtra(EXTRA_SCALE_Y, 1f),
                scaleZ = intent.getFloatExtra(EXTRA_SCALE_Z, 1f),
            )
        // Pieces the app posed individually (a multi-model 3MF); null restores the
        // single-transform placement of every file the app has no per-piece data for.
        val partPoseRows = intent.getFloatArrayExtra(EXTRA_PART_POSE_ROWS)
        val partPoseCount = intent.getIntExtra(EXTRA_PART_POSE_COUNT, 0)
        val allowModelShift = intent.getBooleanExtra(EXTRA_ALLOW_MODEL_SHIFT, false)
        val textPartIndices = intent.getIntArrayExtra(EXTRA_TEXT_PART_INDICES)
        val textStrings = intent.getStringArrayExtra(EXTRA_TEXT_STRINGS)
        val textFontPaths = intent.getStringArrayExtra(EXTRA_TEXT_FONT_PATHS)
        val textSizes = intent.getFloatArrayExtra(EXTRA_TEXT_SIZES)
        val textDepths = intent.getFloatArrayExtra(EXTRA_TEXT_DEPTHS)
        val textEngraves = intent.getBooleanArrayExtra(EXTRA_TEXT_ENGRAVES)
        val textExtruders = intent.getIntArrayExtra(EXTRA_TEXT_EXTRUDERS)
        val textMatrices = intent.getFloatArrayExtra(EXTRA_TEXT_MATRICES)

        if (NativeLib.nativeIsRunning() || (_state.value.isRunning && _state.value.jobId != jobId)) {
            NativeLib.nativeCancel()
        }

        val startedAt = System.currentTimeMillis()
        _state.update {
            SliceServiceState(
                jobId = jobId,
                isRunning = true,
                progress = 0f,
                status = AppStrings.get(R.string.vm_starting),
                autoPrint = autoPrint,
            )
        }
        if (notificationsUsable(this)) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildProgressNotification(getString(R.string.vm_starting), 0f),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        }
        acquireWakeLock()

        sliceJob?.cancel()
        sliceJob =
            scope.launch {
                // `start()` synchronously overwrites `_state.jobId` before `onStartCommand` runs,
                // and `nativeCancel()` stops the previous worker asynchronously. Wait briefly for
                // the prior native slice thread to unwind so `nativeSliceWithOverrides` never fails
                // with "A slice is already running".
                if (NativeLib.nativeIsRunning()) {
                    NativeLib.nativeCancel()
                    var waited = 0
                    while (NativeLib.nativeIsRunning() && waited < 30) {
                        delay(100)
                        waited++
                    }
                    if (_state.value.jobId != jobId) return@launch
                }
                NativeLib.nativeSetModelTransform(
                    transform.rotX,
                    transform.rotY,
                    transform.rotZ,
                    transform.mirrorX,
                    transform.mirrorY,
                    transform.mirrorZ,
                    transform.offsetX,
                    transform.offsetY,
                    transform.scaleX,
                    transform.scaleY,
                    transform.scaleZ,
                )
                NativeLib.nativeSetPartPoses(partPoseRows, partPoseCount)
                NativeLib.nativeSetAllowModelShift(allowModelShift)
                NativeLib.nativeSetTextModifiers(
                    textPartIndices,
                    textStrings,
                    textFontPaths,
                    textSizes,
                    textDepths,
                    textEngraves,
                    textExtruders,
                    textMatrices,
                )

                val ok =
                    NativeLib.nativeSliceWithOverrides(
                        modelPath,
                        printer,
                        filaments,
                        process,
                        overrides,
                        multiColour,
                        outPath,
                        object : NativeLib.SliceCallback {
                            override fun onProgress(
                                step: Int,
                                text: String,
                                percent: Int,
                            ) {
                                if (_state.value.jobId != jobId) return
                                val stage = world.yemyat.slicepilot.model.SliceStageText.localize(text)
                                _state.update { it.copy(progress = percent / 100f, status = stage) }
                                showProgressNotification()
                            }
                        },
                    )

                if (!ok) {
                    handleFailure(jobId, "launch", NativeLib.nativeGetError(), startedAt, printer, filament, process, outPath)
                    return@launch
                }

                while (NativeLib.nativeIsRunning()) {
                    delay(250)
                }
                if (_state.value.jobId != jobId) return@launch

                val err = NativeLib.nativeGetError()
                if (err.isNotEmpty()) {
                    handleFailure(jobId, "run", err, startedAt, printer, filament, process, outPath)
                    return@launch
                }

                handleSuccess(jobId, outPath, startedAt, printer, filament, process, modelPath)
            }
    }

    private fun cancelSlicing(jobId: Long) {
        if (jobId != 0L && _state.value.jobId != jobId) {
            // A stale cancel for a finished/previous job must not tear down a newly started job.
            if (!_state.value.isRunning) {
                ensureForeground(buildProgressNotification(getString(R.string.sys_cancelling), _state.value.progress))
                stopAndClear()
            }
            return
        }
        ensureForeground(buildProgressNotification(getString(R.string.sys_cancelling), _state.value.progress))
        sliceJob?.cancel()
        NativeLib.nativeCancel()
        _state.update {
            it.copy(
                jobId = 0L,
                isRunning = false,
                progress = 0f,
                status = "Cancelled",
                error = null,
            )
        }
        stopAndClear()
    }

    private fun stopAndClear() {
        try {
            NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID)
        } catch (_: Exception) {
        }
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun ensureForeground(notification: Notification) {
        if (!notificationsUsable(this)) return
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (_: Exception) {
        }
    }

    private fun handleFailure(
        jobId: Long,
        stage: String,
        error: String,
        startedAt: Long,
        printer: String,
        filament: String,
        process: String,
        outPath: String,
    ) {
        _state.update {
            it.copy(
                isRunning = false,
                progress = 0f,
                status = getString(R.string.slicing_failed),
                error = error,
            )
        }
        try {
            NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID)
        } catch (_: Exception) {
        }
        showResultNotification(
            title = getString(R.string.slicing_failed),
            text = error.ifBlank { getString(R.string.sys_unknown_error) },
            openPreview = false,
            error = true,
        )
        EventNotifier.trackError(
            "slice_failed",
            null,
            mapOf(
                "stage" to stage,
                "error" to error,
                "printer" to printer,
                "filament" to filament,
                "process" to process,
                "output" to outPath,
                "duration_ms" to (System.currentTimeMillis() - startedAt),
            ),
        )
        stopAndClear()
    }

    private fun handleSuccess(
        jobId: Long,
        outPath: String,
        startedAt: Long,
        printer: String,
        filament: String,
        process: String,
        modelPath: String,
    ) {
        _state.update {
            it.copy(
                gcodePath = outPath,
                status = getString(R.string.sys_parsing_preview, 0),
                progress = 0.80f,
            )
        }
        showProgressNotification(force = true)

        val preview =
            try {
                GcodePreviewParser.parse(File(outPath)) { p ->
                    if (_state.value.jobId == jobId) {
                        _state.update {
                            it.copy(
                                progress = 0.80f + 0.18f * p,
                                status = getString(R.string.sys_parsing_preview, (p * 100).toInt()),
                            )
                        }
                        showProgressNotification()
                    }
                }
            } catch (_: Throwable) {
                // Catch OutOfMemoryError as well as Exception so a massive G-code never kills the
                // app after slicing already succeeded — fall back to an empty preview so Print & Save stay usable.
                world.yemyat.slicepilot.model.GcodePreview(emptyList(), 0f, 0f, 1f, 1f, 1f)
            }

        var stats: GcodeStats? = null
        try {
            _state.update { it.copy(status = getString(R.string.sys_parsing_stats), progress = 0.98f) }
            showProgressNotification(force = true)
            stats = GcodePreviewParser.parseStats(File(outPath))
        } catch (_: Throwable) {
            if (_state.value.jobId == jobId) {
                _state.update { it.copy(stats = null) }
            }
        }

        if (_state.value.jobId != jobId) return

        _state.update {
            it.copy(
                isRunning = false,
                progress = 1f,
                status = getString(R.string.slicing_complete),
                gcodePath = outPath,
                preview = preview,
                stats = stats,
                error = null,
            )
        }
        try {
            NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID)
        } catch (_: Exception) {
        }
        showResultNotification(
            title = getString(R.string.slicing_complete),
            text = completeNotificationText(outPath, stats),
            openPreview = true,
            error = false,
            gcodePath = outPath,
            modelPath = modelPath,
        )
        EventNotifier.trackEvent(
            "slice_completed",
            mapOf(
                "printer" to printer,
                "filament" to filament,
                "process" to process,
                "output" to outPath,
                "duration_ms" to (System.currentTimeMillis() - startedAt),
                "layer_count" to stats?.layerCount,
                "filament_mm" to stats?.filamentMm,
                "filament_grams" to stats?.filamentGrams,
                "estimated_seconds" to stats?.estimatedSeconds,
            ),
        )
        stopAndClear()
    }

    private fun createNotificationChannels() = ensureChannels(this)

    private fun showProgressNotification(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastNotifyAt < 500) return
        lastNotifyAt = now
        val s = _state.value
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildProgressNotification(s.status, s.progress))
        } catch (_: Exception) {
        }
    }

    private fun showResultNotification(
        title: String,
        text: String,
        openPreview: Boolean,
        error: Boolean,
        gcodePath: String? = null,
        modelPath: String? = null,
    ) {
        val notification =
            NotificationCompat
                .Builder(this, CHANNEL_RESULT)
                .setSmallIcon(if (error) android.R.drawable.stat_notify_error else android.R.drawable.stat_sys_download_done)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setOngoing(false)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(openAppPendingIntent(openPreview, gcodePath, modelPath))
                .setGroup(GROUP_SLICE)
                .build()
        try {
            NotificationManagerCompat.from(this).notify(RESULT_NOTIFICATION_ID, notification)
        } catch (_: Exception) {
        }
    }

    private fun buildProgressNotification(
        status: String,
        progress: Float,
    ): Notification =
        NotificationCompat
            .Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.sys_slicing_model))
            .setContentText(status.ifBlank { getString(R.string.ui_working) })
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setProgress(100, (progress.coerceIn(0f, 1f) * 100f).toInt(), false)
            .setContentIntent(openAppPendingIntent(false))
            .addAction(0, getString(R.string.cancel), cancelPendingIntent(_state.value.jobId))
            .setGroup(GROUP_SLICE)
            .build()

    private fun completeNotificationText(
        outPath: String,
        stats: GcodeStats?,
    ): String {
        val details =
            buildString {
                stats?.layerCount?.let { append(resources.getQuantityString(R.plurals.sys_layers_count, it, it)) }
                stats?.estimatedTimeLabel?.let {
                    if (isNotEmpty()) append(" · ")
                    append(it)
                }
                stats?.filamentGrams?.let {
                    if (isNotEmpty()) append(" · ")
                    append(String.format("%.1f g", it))
                }
            }
        val fileName = File(outPath).name
        return if (details.isBlank()) fileName else "$details · $fileName"
    }

    private fun openAppPendingIntent(
        openPreview: Boolean,
        gcodePath: String? = null,
        modelPath: String? = null,
    ): PendingIntent {
        val intent =
            InternalIntentAuth.sign(
                Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra("open_preview", openPreview)
                    if (!gcodePath.isNullOrBlank()) putExtra("gcode_path", gcodePath)
                    if (!modelPath.isNullOrBlank()) putExtra("model_path", modelPath)
                },
            )
        return PendingIntent.getActivity(
            this,
            if (openPreview) 1 else 0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun cancelPendingIntent(jobId: Long): PendingIntent {
        val intent =
            Intent(this, SliceForegroundService::class.java).apply {
                action = ACTION_CANCEL
                putExtra(EXTRA_JOB_ID, jobId)
            }
        return PendingIntent.getService(
            this,
            jobId.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val manager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock =
            manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SlicePilot:slicing").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }
}
