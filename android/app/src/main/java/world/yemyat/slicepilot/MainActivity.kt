package world.yemyat.slicepilot

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.core.view.ViewCompat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import world.yemyat.slicepilot.cloud.CloudRemoteConfig
import world.yemyat.slicepilot.cloud.ElegooCloudClient
import world.yemyat.slicepilot.model.ModelParser
import world.yemyat.slicepilot.tracking.EventNotifier
import world.yemyat.slicepilot.tracking.TrackingBootstrap
import world.yemyat.slicepilot.ui.*
import world.yemyat.slicepilot.ui.components.AddPrinterDialog
import world.yemyat.slicepilot.ui.components.QrScannerDialog
import world.yemyat.slicepilot.ui.components.SpiritedBackground
import world.yemyat.slicepilot.ui.theme.ElegooSlicerTheme
import world.yemyat.slicepilot.update.InAppUpdateCoordinator
import java.io.File

class MainActivity : ComponentActivity() {
    private lateinit var cloud: ElegooCloudClient
    private lateinit var vm: AppViewModel
    private lateinit var inAppUpdate: InAppUpdateCoordinator

    private val inAppUpdateLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            inAppUpdate.onActivityResult(result.resultCode)
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            // The system prompt has been seen (grant or deny): stop showing the
            // rationale dialog; users who chose "Not now" keep seeing it until
            // the system prompt appears.
            getSharedPreferences("slicer_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("notifications_asked", true)
                .apply()
            if (!granted) {
                getSharedPreferences("slicer_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean("notifications_denied", true)
                    .apply()
            }
        }

    /** First launch on Android 13+ with notifications not granted and the system
     *  prompt never shown: lead with a rationale dialog before asking. */
    private fun needsNotificationRationale(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getSharedPreferences("slicer_prefs", Context.MODE_PRIVATE)
                .getBoolean("notifications_asked", false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val appContext = applicationContext
        NativeLib.init(appContext)
        TrackingBootstrap.ensure(appContext)
        AppStrings.init(appContext)
        CloudRemoteConfig.ensure(BuildConfig.DEBUG)
        EventNotifier.trackEvent("app_opened")
        cloud = ElegooCloudClient(appContext)
        val internalAuthorized = InternalIntentAuth.isAuthorized(intent)
        val openPreview = internalAuthorized && intent?.getBooleanExtra("open_preview", false) == true
        // Any print-related notification tap lands on the device status screen.
        // A swipe-killed task discards the tap's extras, so a live print session
        // itself routes there too (covers the icon tap during printing as well).
        val openPrint = internalAuthorized && intent?.getBooleanExtra("open_print_monitor", false) == true
        val prefs = appContext.getSharedPreferences("slicer_prefs", Context.MODE_PRIVATE)
        inAppUpdate =
            InAppUpdateCoordinator(
                context = this,
                prefs = prefs,
                launcher = inAppUpdateLauncher,
            )
        val openStatus =
            (internalAuthorized && intent?.getBooleanExtra("open_device_status", false) == true) ||
                prefs.getBoolean("print_session_active", false) ||
                prefs.getBoolean("pending_device_status", false).also {
                    if (it) prefs.edit().remove("pending_device_status").apply()
                }
        val initialGcodePath =
            if (openPreview) {
                InternalIntentAuth.sanitizeAppPath(
                    intent?.getStringExtra("gcode_path"),
                    appContext.cacheDir,
                    appContext.filesDir,
                )
            } else {
                null
            }
        val initialModelPath =
            if (openPreview) {
                InternalIntentAuth.sanitizeAppPath(
                    intent?.getStringExtra("model_path"),
                    appContext.cacheDir,
                    appContext.filesDir,
                )
            } else {
                null
            }
        val initialPrintAction =
            if (internalAuthorized) {
                intent?.getStringExtra(PrintForegroundService.EXTRA_PRINT_ACTION)
            } else {
                null
            }
        val factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    AppViewModel(
                        cloud = cloud,
                        cacheDir = appContext.cacheDir,
                        prefs = prefs,
                        context = appContext,
                        initialOpenPreviewGcodePath = initialGcodePath,
                        initialOpenPreviewModelPath = initialModelPath,
                        initialOpenPrintMonitor = openPrint,
                        initialOpenDeviceStatus = openStatus,
                        initialPrintAction = initialPrintAction,
                    ) as T
            }
        vm = ViewModelProvider(this, factory)[AppViewModel::class.java]
        if (savedInstanceState == null) {
            if (intent?.let { handleAuthLink(it) } != true) {
                handleIncomingModel(intent)
            }
            maybeRunHeadlessSlice()
        }
        setContent {
            val darkTheme by vm.themeDark.collectAsStateWithLifecycle()
            ElegooSlicerTheme(darkTheme = darkTheme) {
                Surface(
                    Modifier.fillMaxSize(),
                    color = Color.Transparent,
                    contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onBackground,
                ) {
                    AppRoot(vm, darkTheme = darkTheme)
                }
            }
        }
    }

    override fun onDestroy() {
        if (::inAppUpdate.isInitialized) {
            inAppUpdate.dispose()
        }
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Re-apply window insets after orientation changes (e.g. exiting landscape CameraFullscreen)
        // so statusBarsPadding() and navigationBarsPadding() never stay stuck at 0.
        window?.decorView?.let { decor ->
            ViewCompat.requestApplyInsets(decor)
            decor.post { ViewCompat.requestApplyInsets(decor) }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (InternalIntentAuth.isAuthorized(intent)) {
            if (intent.getBooleanExtra("open_preview", false)) {
                val safeGcodePath =
                    InternalIntentAuth.sanitizeAppPath(
                        intent.getStringExtra("gcode_path"),
                        applicationContext.cacheDir,
                        applicationContext.filesDir,
                    )
                val safeModelPath =
                    InternalIntentAuth.sanitizeAppPath(
                        intent.getStringExtra("model_path"),
                        applicationContext.cacheDir,
                        applicationContext.filesDir,
                    )
                if (!vm.openPreviewFromPaths(safeGcodePath, safeModelPath)) {
                    vm.openPreviewIfReady()
                }
            }
            if (intent.getBooleanExtra("open_print_monitor", false)) {
                vm.openPrintMonitor()
            }
            if (intent.getBooleanExtra("open_device_status", false)) {
                vm.openDeviceStatus()
            }
            when (intent.getStringExtra(PrintForegroundService.EXTRA_PRINT_ACTION)) {
                PrintForegroundService.ACTION_PAUSE -> vm.pausePrint()
                PrintForegroundService.ACTION_RESUME -> vm.resumePrint()
                PrintForegroundService.ACTION_STOP -> vm.stopPrintJob()
            }
        }
        if (!handleAuthLink(intent)) {
            handleIncomingModel(intent)
        }
    }

    /**
     * Every auth-shaped deep link, in one place. The `world.yemyat.slicepilot://social/google?token=…`
     * answer from a browser tab is a provider token that still has to be exchanged
     * ([AppViewModel.completeSocialSignIn]); the older web-login handoff carried the access token
     * itself, so storing it was the whole job. Returns true when the intent was an auth link.
     */
    private fun handleAuthLink(intent: android.content.Intent): Boolean {
        val data = intent.data ?: return false
        val queryKeys = runCatching { data.queryParameterNames.joinToString() }.getOrDefault("")
        android.util.Log.i(
            "AuthCallback",
            "intent scheme=${data.scheme} host=${data.host} path=${data.path} queryKeys=[$queryKeys] extras=${intent.extras?.keySet()?.joinToString()}",
        )
        EventNotifier.trackEvent(
            "deep_link_received",
            mapOf(
                "scheme" to data.scheme.orEmpty(),
                "host" to data.host.orEmpty(),
                "path" to data.path.orEmpty(),
            ),
        )
        if (vm.completeSocialSignIn(data)) return true
        if (world.yemyat.slicepilot.repo.BambuSocialLogin
                .isAppCallback(data.toString())
        ) {
            world.yemyat.slicepilot.repo.BambuSocialLogin.notifyAppReturned()
            return true
        }
        // Printables' Prusa Account OAuth answer (repo/PrintablesAuth): the Custom Tab comes back to
        // `world.yemyat.slicepilot://oauth/callback?code=…`. The browser instance that started the flow
        // arms itself for it, exactly like BambuSocialLogin's return signal, because `browser` lives in
        // the composition and this method cannot reach it. `deliverCallback` says false when no Printables
        // sign-in is waiting. When none is (the process died while the browser was in front),
        // `deliverCallback` stashes the answer for the next browser instance instead of letting its
        // `code` fall through to the legacy Elegoo token handoff below.
        if (world.yemyat.slicepilot.repo.PrintablesAuth.isAppCallback(data.toString())) {
            return world.yemyat.slicepilot.repo.PrintablesAuth.deliverCallback(data.toString())
        }
        if (data.scheme == "http" ||
            data.scheme == "https" ||
            data.scheme == "content" ||
            data.scheme == "file"
        ) {
            return false
        }
        val token =
            listOf("token", "access_token", "accessToken", "code")
                .firstNotNullOfOrNull { data.getQueryParameter(it) }
        android.util.Log.i(
            "AuthCallback",
            "deep-link token=${if (token.isNullOrBlank()) "absent" else "present(len=${token.length})"}",
        )
        if (token.isNullOrBlank()) return false
        cloud.auth.saveSession(
            token,
            intent.getStringExtra("refresh_token"),
            cloud.auth.nickname,
            cloud.auth.email,
        )
        vm.checkSession()
        return true
    }

    private fun handleIncomingModel(intent: android.content.Intent?) {
        if (intent == null) return
        val internalAuthorized = InternalIntentAuth.isAuthorized(intent)
        val openPreview = internalAuthorized && intent.getBooleanExtra("open_preview", false)
        // Raw filesystem path extras are accepted only from internal (nonce-signed) intents
        // confined to app-owned storage, or in debug builds for local adb testing.
        val rawPath =
            when {
                openPreview -> null
                internalAuthorized -> {
                    InternalIntentAuth.sanitizeAppPath(
                        intent.getStringExtra("model_path"),
                        applicationContext.cacheDir,
                        applicationContext.filesDir,
                    )
                }
                BuildConfig.DEBUG -> intent.getStringExtra("model_path") ?: intent.getStringExtra("model")
                else -> null
            }
        if (rawPath != null) {
            val f = File(rawPath)
            if (f.exists()) {
                vm.requestLoadModel(f.absolutePath)
                return
            }
        }

        val uri =
            when (intent.action) {
                android.content.Intent.ACTION_VIEW -> {
                    intent.data ?: intent.clipData
                        ?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)
                        ?.uri
                }

                android.content.Intent.ACTION_SEND -> {
                    val stream =
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM, Uri::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra<Uri>(android.content.Intent.EXTRA_STREAM)
                        }
                    stream ?: intent.clipData
                        ?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)
                        ?.uri
                }

                else -> {
                    intent.data ?: intent.clipData
                        ?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)
                        ?.uri
                }
            }

        if (uri != null && (uri.scheme == "content" || uri.scheme == "file")) {
            val appCtx = applicationContext
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val f = copyToCache(appCtx, uri)
                    vm.requestLoadModel(f.absolutePath)
                } catch (e: Exception) {
                    android.util.Log.e("MainActivity", "Failed to load model from uri: $uri", e)
                    if (isExternalUriAccessError(e)) {
                        EventNotifier.trackEvent(
                            "model_import_access_denied",
                            mapOf("uri_authority" to uri.authority.orEmpty(), "error" to e.javaClass.simpleName),
                        )
                        vm.showMessage(getString(R.string.sys_couldnt_open_file_access))
                    } else {
                        EventNotifier.trackError("model_load_failed", e, mapOf("uri" to uri.toString()))
                        vm.showMessage(getString(R.string.sys_couldnt_open_file))
                    }
                }
            }
        }
    }

    @Composable
    private fun AppRoot(
        vm: AppViewModel,
        darkTheme: Boolean,
    ) {
        val screen by vm.screen.collectAsStateWithLifecycle()
        val cloudMessage by vm.cloudMessage.collectAsStateWithLifecycle()
        val cloudReconnectNeeded by vm.cloudReconnectNeeded.collectAsStateWithLifecycle()
        val slicing by vm.slicing.collectAsStateWithLifecycle()
        val pendingModelPath by vm.pendingModelPath.collectAsStateWithLifecycle()
        val askPrinterForModel by vm.askPrinterForModel.collectAsStateWithLifecycle()
        val connectToPrint by vm.connectToPrint.collectAsStateWithLifecycle()
        val ownedPrinter by vm.ownedPrinter.collectAsStateWithLifecycle()
        val selectedPrinterForAsk by vm.selectedPrinterState.collectAsStateWithLifecycle()
        val accessCodePrompt by vm.accessCodePrompt.collectAsStateWithLifecycle()
        val pairingAttempt by vm.pairingAttempt.collectAsStateWithLifecycle()
        val discardOnExitModel by vm.discardOnExitModel.collectAsStateWithLifecycle()
        androidx.activity.compose.BackHandler(enabled = screen != Screen.Home) { vm.goBack() }
        var showConnect by remember { mutableStateOf(false) }
        var showAddPrinter by remember { mutableStateOf(false) }
        var showBambuCloudWebSignIn by remember { mutableStateOf(false) }
        var showQrScanner by remember { mutableStateOf(false) }
        var expandedSource by remember { mutableStateOf<world.yemyat.slicepilot.repo.ModelSource?>(null) }
        // The PIN is the only thing worth typing; the machine line keeps the pcode or serial a scan
        // read, so the dialog can show which printer pairing would claim. Kept here because the
        // scanner lives outside the dialog and writes into it.
        var pairingPcode by remember { mutableStateOf("") }
        var pairingPincode by remember { mutableStateOf("") }
        var pairingVia by remember { mutableStateOf("pin") }
        var showNotifRationale by remember { mutableStateOf(needsNotificationRationale()) }
        val whatsNewStore =
            remember {
                world.yemyat.slicepilot.update.WhatsNewStore(
                    applicationContext.getSharedPreferences("slicer_prefs", Context.MODE_PRIVATE),
                )
            }
        var whatsNewPresentation by remember {
            mutableStateOf(
                whatsNewStore.checkForLaunch(
                    context = applicationContext,
                    currentVersionCode = BuildConfig.VERSION_CODE,
                    currentVersionName = BuildConfig.VERSION_NAME,
                ),
            )
        }
        val favorites =
            remember {
                world.yemyat.slicepilot.repo
                    .FavoritesStore(applicationContext)
            }
        val browser =
            remember {
                world.yemyat.slicepilot.repo.ModelBrowser(
                    prefs = applicationContext.getSharedPreferences("slicer_prefs", Context.MODE_PRIVATE),
                    cacheDir = applicationContext.cacheDir,
                    cloudTokenProvider = { cloud.auth.accessToken.takeIf { cloud.auth.isLoggedIn } },
                    favorites = favorites,
                )
            }
        DisposableEffect(browser) { onDispose { browser.dispose() } }

        val scope = rememberCoroutineScope()

        val latestSlicing by rememberUpdatedState(slicing)
        val latestScreen by rememberUpdatedState(screen)
        val updateReadyToInstall by inAppUpdate.updateReadyToInstall.collectAsStateWithLifecycle()

        val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner) {
            val obs =
                androidx.lifecycle.LifecycleEventObserver { _, event ->
                    if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                        EventNotifier.trackEvent("app_resumed")
                        vm.checkSession()
                        vm.onAppForegrounded()
                        val busy =
                            latestSlicing ||
                                latestScreen == Screen.Slicing ||
                                latestScreen == Screen.Printing ||
                                latestScreen == Screen.CameraFull
                        inAppUpdate.checkForUpdate(isBusy = busy)
                    } else if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                        EventNotifier.trackEvent("app_backgrounded")
                        vm.onAppBackgrounded()
                    }
                }
            lifecycleOwner.lifecycle.addObserver(obs)
            onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
        }

        val snackbarHostState = remember { androidx.compose.material3.SnackbarHostState() }

        val modelPicker =
            rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
                if (uri != null) {
                    val name = queryName(this@MainActivity, uri) ?: uri.lastPathSegment.orEmpty()
                    if (!name.endsWith(".stl", ignoreCase = true) && !name.endsWith(".3mf", ignoreCase = true)) {
                        scope.launch {
                            snackbarHostState.showSnackbar(getString(R.string.sys_only_stl_3mf))
                        }
                        return@rememberLauncherForActivityResult
                    }
                    scope.launch {
                        try {
                            val f = withContext(Dispatchers.IO) { copyToCache(this@MainActivity, uri) }
                            vm.onModelPicked(f.absolutePath)
                        } catch (e: Exception) {
                            android.util.Log.e("MainActivity", "Failed to import model: $uri", e)
                            if (isExternalUriAccessError(e)) {
                                EventNotifier.trackEvent(
                                    "model_import_access_denied",
                                    mapOf("uri_authority" to uri.authority.orEmpty(), "error" to e.javaClass.simpleName),
                                )
                                snackbarHostState.showSnackbar(getString(R.string.sys_couldnt_read_file_permission))
                            } else {
                                EventNotifier.trackError("model_import_failed", e, mapOf("uri" to uri.toString()))
                                snackbarHostState.showSnackbar(getString(R.string.sys_couldnt_import_file))
                            }
                        }
                    }
                }
            }

        val gcodeSaver =
            rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-gcode")) { uri: Uri? ->
                if (uri != null) {
                    scope.launch {
                        vm.awaitSliceFinalized()
                        val path = vm.gcodePath ?: return@launch
                        try {
                            withContext(Dispatchers.IO) {
                                contentResolver.openOutputStream(uri)?.use { out ->
                                    File(path).inputStream().use { it.copyTo(out) }
                                }
                            }
                            EventNotifier.trackEvent("gcode_saved")
                            snackbarHostState.showSnackbar("Saved G-code")
                        } catch (e: Exception) {
                            android.util.Log.e("MainActivity", "Failed to save g-code: $uri", e)
                            EventNotifier.trackError("gcode_save_failed", e, mapOf("uri" to uri.toString()))
                            snackbarHostState.showSnackbar("Couldn't save G-code")
                        }
                    }
                }
            }

        LaunchedEffect(cloudMessage) {
            cloudMessage?.let {
                // surfaced via snackbar below
            }
        }

        val browse by browser.state.collectAsStateWithLifecycle()
        val favEntries by browser.favorites.entries.collectAsStateWithLifecycle()
        val favoritedListings =
            remember(favEntries) {
                favEntries
                    .mapNotNull { e ->
                        e.listingId.takeIf { it.isNotBlank() }?.let { "${e.source}|$it" }
                    }.toSet()
            }
        val expanded = expandedSource?.let { src -> browse.sections.firstOrNull { it.source == src } }
        LaunchedEffect(expandedSource, expanded) {
            if (expandedSource != null && expanded == null) expandedSource = null
        }

        // Pause the ambient background animation whenever an opaque full-screen canvas or pushed
        // browse overlay covers it, saving GPU/battery during 3D preview, slicing, and live video.
        val animateBackground =
            (screen == Screen.Home || screen == Screen.Printer || screen == Screen.Library) &&
                expanded == null &&
                browse.detail == null &&
                !browse.loadingDetail

        BoxWithConstraints(Modifier.fillMaxSize()) {
            val useRail = shouldUseNavigationRail(maxWidth)
            SpiritedBackground(
                modifier = Modifier.fillMaxSize(),
                darkTheme = darkTheme,
                animate = animateBackground,
            )
            Row(Modifier.fillMaxSize()) {
                if (useRail) {
                    AppNavigationRail(
                        vm = vm,
                        onPickLocalFile = { modelPicker.launch(arrayOf("*/*")) },
                    )
                }
                androidx.compose.material3.Scaffold(
                    modifier = Modifier.weight(1f),
                    containerColor = Color.Transparent,
                    snackbarHost = { androidx.compose.material3.SnackbarHost(snackbarHostState) },
                    // Each screen draws its own status-bar padding; taking the inset here
                    // too would stack a second status bar of space above every tab.
                    contentWindowInsets = WindowInsets(0),
                    bottomBar = { if (!useRail) AppTabBar(vm) },
                ) { frame ->
                    Box(Modifier.padding(frame).fillMaxSize()) {
                        AnimatedContent(
                            targetState = screen,
                            transitionSpec = {
                                if (initialState == Screen.CameraFull || targetState == Screen.CameraFull) {
                                    EnterTransition.None togetherWith ExitTransition.None
                                } else {
                                    fadeIn(tween(180)) togetherWith fadeOut(tween(140))
                                }
                            },
                            label = "screenTransition",
                        ) { currentScreen ->
                            when (currentScreen) {
                                is Screen.Home -> {
                                    HomeScreen(
                                        vm = vm,
                                        onPickLocalFile = { modelPicker.launch(arrayOf("*/*")) },
                                        onOpenConnect = { showConnect = true },
                                        onSeeMore = { expandedSource = it },
                                        browser = browser,
                                        showLocalModelFab = !useRail,
                                    )
                                }

                            is Screen.Printer -> {
                                PrinterScreen(
                                    vm = vm,
                                    onOpenConnect = { showConnect = true },
                                )
                            }

                            is Screen.PrintSetup -> {
                                PrintSetupScreen(vm)
                            }

                            is Screen.Library -> {
                                LibraryScreen(
                                    vm = vm,
                                    favorites = favorites,
                                    onFindModels = { vm.openScreen(Screen.Home) },
                                )
                            }

                            is Screen.Slice -> {
                                SliceScreen(vm)
                            }

                            is Screen.Slicing -> {
                                SlicingScreen(vm)
                            }

                            is Screen.Preview -> {
                                val gp = vm.gcodePreview.collectAsStateWithLifecycle().value
                                if (gp != null) {
                                    SlicePreviewScreen(
                                        vm = vm,
                                        preview = gp,
                                        onSaveGcode = { gcodeSaver.launch(vm.suggestedGcodeName) },
                                        onShareGcode = { vm.shareCurrentGcode() },
                                        onPrint = { vm.startPrint(this@MainActivity) },
                                    )
                                } else {
                                    LaunchedEffect(Unit) { vm.backHome() }
                                }
                            }

                            is Screen.Printing -> {
                                PrintingScreen(
                                    vm = vm,
                                    onBack = { vm.cancelPrint() },
                                )
                            }

                            is Screen.DeviceStatus -> {
                                DeviceStatusScreen(vm = vm)
                            }

                            is Screen.CameraFull -> {
                                CameraFullscreen(
                                    vm = vm,
                                    onClose = { vm.closeCameraFull() },
                                )
                            }
                        }
                    }
                    val downloading = browse.downloadingFile
                    if (downloading != null) {
                        DownloadProgressBanner(
                            name = downloading,
                            progress = browse.downloadProgress,
                            modifier =
                                Modifier
                                    .align(Alignment.TopCenter)
                                    .fillMaxWidth(),
                        )
                    }
                }
            }
            }

            // Full-screen pushed browse overlays belong to Home and sit above Scaffold so the
            // bottom tab bar stays hidden while browsing a source list or viewing a model's
            // detail page. Gating on Screen.Home ensures PrintSetup is revealed immediately once
            // a download finishes instead of sitting hidden behind SourceListOverlay / ModelDetail.
            if (screen == Screen.Home) {
                expanded?.let { section ->
                    SourceListOverlay(
                        section = section,
                        onBack = { expandedSource = null },
                        favoritedListings = favoritedListings,
                        onLoadMore = { browser.loadMore(section.source) },
                        onOpen = { browser.openDetail(it) },
                    )
                }
                ModelDetailHost(
                    vm = vm,
                    browser = browser,
                    onModelDownloaded = { expandedSource = null },
                )
            }
        }

        // Rationale before the Android 13+ notification prompt: explain the value,
        // then ask — a bare system dialog on first launch gets reflexively denied.
        if (showNotifRationale) {
            world.yemyat.slicepilot.ui.components.NotificationRationaleDialog(
                onAllow = {
                    showNotifRationale = false
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                },
                onNotNow = { showNotifRationale = false },
            )
        }

        if (pendingModelPath != null) {
            val busy = slicing || screen == Screen.Printing
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { vm.dismissPendingModel() },
                title = { androidx.compose.material3.Text(stringResource(R.string.sys_load_new_model_title)) },
                text = {
                    androidx.compose.material3.Text(
                        if (busy) {
                            stringResource(R.string.sys_load_new_model_busy)
                        } else {
                            stringResource(R.string.sys_load_new_model_body)
                        },
                    )
                },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = { vm.confirmPendingModel() }) {
                        androidx.compose.material3.Text(stringResource(if (busy) R.string.sys_cancel_and_load else R.string.sys_load))
                    }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = { vm.dismissPendingModel() }) {
                        androidx.compose.material3.Text(stringResource(R.string.sys_keep_current))
                    }
                },
            )
        }

        // Backing out of print setup ends the model's flow, so it asks before throwing the
        // model away (AppViewModel.leavePrintSetup); "Keep editing" leaves the page as it was.
        discardOnExitModel?.let { model ->
            val name = File(model).name
            val body =
                if (vm.gcodePath != null) {
                    stringResource(R.string.sys_discard_sliced_body, name)
                } else {
                    stringResource(R.string.sys_discard_unsliced_body, name)
                }
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { vm.dismissDiscardPrompt() },
                title = { androidx.compose.material3.Text(stringResource(R.string.sys_discard_model_title)) },
                text = { androidx.compose.material3.Text(body) },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = { vm.confirmDiscardModel() }) {
                        androidx.compose.material3.Text(stringResource(R.string.discard))
                    }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = { vm.dismissDiscardPrompt() }) {
                        androidx.compose.material3.Text(stringResource(R.string.sys_keep_editing))
                    }
                },
            )
        }

        // Leaving Home (e.g. entering PrintSetup after a download or printer selection) must
        // always dismiss any open connect sheet or browse overlays so PrintSetup is visible
        // immediately without pressing Back.
        LaunchedEffect(screen) {
            EventNotifier.trackScreen(screen.analyticsName)
            if (screen == Screen.PrintSetup) showConnect = false
            if (screen != Screen.Home) {
                expandedSource = null
                browser.closeDetail()
            }
        }

        // Show What's New dialog on Home once per version upgrade without colliding with
        // connect/notification/pairing dialogs.
        val pendingWhatsNew = whatsNewPresentation
        if (pendingWhatsNew != null &&
            screen == Screen.Home &&
            !showNotifRationale &&
            !showConnect &&
            !showAddPrinter &&
            !showQrScanner &&
            askPrinterForModel == null &&
            accessCodePrompt == null
        ) {
            WhatsNewDialog(
                presentation = pendingWhatsNew,
                onDismiss = {
                    whatsNewStore.markSeen(BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME)
                    whatsNewPresentation = null
                },
            )
        }

        // A model is loaded but nothing is connected to print it on: ask before the setup
        // page (which needs a printer) and send the answer to the same sheet the tabs use.
        askPrinterForModel?.let { model ->
            world.yemyat.slicepilot.ui.components.ConnectPrinterDialog(
                modelName = File(model).name,
                onConnect = {
                    vm.onConnectForPrint()
                    showConnect = true
                },
                onSliceOnly = { vm.onSliceWithoutPrinter() },
                onLater = { vm.onLaterForPrint() },
            )
        }

        // Print tapped on G-code sliced from a profile: open the same connect sheet.
        LaunchedEffect(connectToPrint) {
            if (connectToPrint) {
                showConnect = true
                vm.onConnectToPrintShown()
            }
        }

        // First launch with no printer: ask once which printer the user owns.
        if (ownedPrinter == null &&
            selectedPrinterForAsk == null &&
            screen == Screen.Home &&
            whatsNewPresentation == null &&
            !showNotifRationale &&
            !showConnect &&
            !showAddPrinter &&
            !showQrScanner &&
            askPrinterForModel == null &&
            accessCodePrompt == null
        ) {
            world.yemyat.slicepilot.ui.components.OwnedPrinterDialog(
                options = ownedPrinterOptions(),
                onAnswer = { vm.answerOwnedPrinter(it) },
                onSkip = { vm.answerOwnedPrinter("skipped") },
            )
        }

        if (showConnect) {
            ConnectSheet(
                vm,
                onDismiss = { showConnect = false },
                onAddPrinter = {
                    pairingVia = "pin"
                    showAddPrinter = true
                },
                onOpenBambuWebSignIn = {
                    showConnect = false
                    showBambuCloudWebSignIn = true
                },
            )
        }
        if (showBambuCloudWebSignIn) {
            world.yemyat.slicepilot.ui.MakerWorldWebViewScreen(
                url = vm.bambuCloud.signInPageUrl,
                onBack = {
                    showBambuCloudWebSignIn = false
                    showConnect = true
                },
                onSession = { access, refresh, uid ->
                    vm.adoptBambuCloudSession(access, refresh, uid)
                    browser.bambuAdoptSession(access, refresh, uid)
                    showBambuCloudWebSignIn = false
                    showConnect = true
                },
                bannerHint = stringResource(R.string.sys_bambu_signin_banner),
                signInMode = true,
            )
        }
        // Pairing lives above the sheet rather than inside it: the QR scanner needs a full-screen
        // camera surface, and a dialog stacked on a bottom sheet renders badly.
        if (showAddPrinter) {
            AddPrinterDialog(
                account = vm.cloudUser,
                attempt = pairingAttempt,
                machine = pairingPcode,
                pincode = pairingPincode,
                onPincodeChange = { pairingPincode = it },
                onDismiss = {
                    vm.dismissPairing()
                    showAddPrinter = false
                },
                onSubmit = { vm.pairPrinter(pairingPincode, pairingPcode, pairingVia) },
                onScanQr = { showQrScanner = true },
            )
        }
        if (showQrScanner) {
            QrScannerDialog(
                onCode = { raw ->
                    showQrScanner = false
                    // A printer's QR carries the cloud's identifiers — pcode and serialNo, and often
                    // the model — but never the PIN, so a scan fills the machine and leaves the PIN
                    // to be typed. The older QR wrote the printer's id as `pcode`, hence the order.
                    world.yemyat.slicepilot.cloud.PairingCode.fromQr(raw)?.let { scanned ->
                        val machine = scanned.pcode.ifBlank { scanned.serialNo }
                        if (machine.isNotBlank()) pairingPcode = machine
                        if (scanned.pincode.isNotBlank()) pairingPincode = scanned.pincode
                        pairingVia = "qr"
                    }
                },
                onDismiss = { showQrScanner = false },
            )
        }
        // A successful pair selects the printer, which can move the app to Print setup while the
        // Add dialog is still up: close the dialog so what's left on screen is the page the
        // pairing promised, not a form for a printer that is already added.
        LaunchedEffect(pairingAttempt?.printerName) {
            if (pairingAttempt?.printerName != null) showAddPrinter = false
        }

        // Shown from the root so it also appears over the print screen when a print is rejected.
        val thePrinterFallback = stringResource(R.string.sys_the_printer)
        accessCodePrompt?.let { printer ->
            AccessCodeDialog(
                printerName = printer.name.ifBlank { printer.model.ifBlank { thePrinterFallback } },
                initialCode = vm.storedAccessCode(printer),
                isMoonraker = printer.protocol == world.yemyat.slicepilot.cloud.PrinterProtocol.MOONRAKER,
                onDismiss = { vm.dismissAccessCodePrompt() },
                onSave = { code -> vm.setLanAccessCode(printer, code) },
            )
        }

        val reconnectContext = androidx.compose.ui.platform.LocalContext.current
        LaunchedEffect(cloudMessage, cloudReconnectNeeded) {
            cloudMessage?.let { msg ->
                val result =
                    if (cloudReconnectNeeded) {
                        snackbarHostState.showSnackbar(
                            message = msg,
                            actionLabel = getString(R.string.sign_in),
                            duration = androidx.compose.material3.SnackbarDuration.Long,
                        )
                    } else {
                        snackbarHostState.showSnackbar(msg)
                    }
                if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                    if (!vm.reconnectCloud(reconnectContext)) showConnect = true
                }
                vm.consumeCloudMessage()
            }
        }

        LaunchedEffect(updateReadyToInstall, slicing, screen) {
            val busy =
                slicing ||
                    screen == Screen.Slicing ||
                    screen == Screen.Printing ||
                    screen == Screen.CameraFull
            if (updateReadyToInstall && !busy) {
                val result =
                    snackbarHostState.showSnackbar(
                        message = getString(R.string.sys_update_ready),
                        actionLabel = getString(R.string.sys_restart),
                        withDismissAction = true,
                        duration = androidx.compose.material3.SnackbarDuration.Indefinite,
                    )
                if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                    inAppUpdate.completeUpdate()
                } else {
                    inAppUpdate.dismissInstallPrompt()
                }
            }
        }
    }

    private fun sanitizeName(name: String): String {
        val decoded =
            try {
                Uri.decode(name)
            } catch (_: Exception) {
                name
            }
        val base = decoded.substringAfterLast('/').substringAfterLast('\\').trim()
        val safe = base.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return safe.ifBlank { "model" }
    }

    private fun isExternalUriAccessError(e: Throwable): Boolean =
        e is SecurityException || e is java.io.FileNotFoundException

    private fun copyToCache(
        context: Context,
        uri: Uri,
    ): File {
        val rawName = runCatching { queryName(context, uri) }.getOrNull() ?: uri.lastPathSegment ?: "model"
        val safeName = sanitizeName(rawName)
        val temp = File(context.cacheDir, "temp_${System.currentTimeMillis()}_$safeName")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { input.copyTo(it) }
            } ?: throw java.io.FileNotFoundException("Cannot open $uri")

            val isZip = ModelParser.isZip(temp)
            // A plain ZIP archive wrapping an .stl or .3mf (common from downloads/file managers)
            // is not itself a 3MF package unless it contains a .model entry. Extract the first
            // inner model so ThreeMFParser isn't handed a non-3MF zip renamed to .3mf.
            if (isZip) {
                extractWrappedModelIfNeeded(temp, context.cacheDir)?.let { extracted ->
                    temp.delete()
                    return extracted
                }
            }

            val cleanBase = safeName.substringBeforeLast('.').ifBlank { "model" }
            val finalName =
                if (isZip || safeName.endsWith(".3mf", ignoreCase = true)) {
                    if (safeName.endsWith(".3mf", ignoreCase = true)) safeName else "$cleanBase.3mf"
                } else {
                    if (safeName.endsWith(".stl", ignoreCase = true)) safeName else "$cleanBase.stl"
                }

            val out = File(context.cacheDir, finalName)
            if (out.exists()) out.delete()
            if (!temp.renameTo(out)) {
                temp.copyTo(out, overwrite = true)
                temp.delete()
            }
            return out
        } catch (e: Exception) {
            runCatching { temp.delete() }
            throw e
        }
    }

    /**
     * If [zipFile] is a plain ZIP archive (no `.model` entry) that contains a `.3mf` or `.stl`
     * file inside, extract that inner model into [cacheDir] and return it; otherwise return null.
     */
    private fun extractWrappedModelIfNeeded(
        zipFile: File,
        cacheDir: File,
    ): File? =
        try {
            java.util.zip.ZipFile(zipFile).use { zip ->
                val entries = zip.entries().asSequence().filter { !it.isDirectory }.toList()
                if (entries.any { it.name.endsWith(".model", ignoreCase = true) }) {
                    return null
                }
                val inner =
                    entries.firstOrNull { it.name.endsWith(".3mf", ignoreCase = true) && !it.name.contains("__MACOSX") }
                        ?: entries.firstOrNull { it.name.endsWith(".stl", ignoreCase = true) && !it.name.contains("__MACOSX") }
                        ?: return null
                val outName = sanitizeName(inner.name)
                val out = File(cacheDir, outName)
                if (out.exists()) out.delete()
                zip.getInputStream(inner).use { input ->
                    out.outputStream().use { input.copyTo(it) }
                }
                out
            }
        } catch (_: Exception) {
            null
        }

    private fun queryName(
        context: Context,
        uri: Uri,
    ): String? {
        var name: String? = null
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) name = c.getString(idx)
        }
        return name
    }

    private fun maybeRunHeadlessSlice() {
        if (!BuildConfig.DEBUG) return
        val model = intent.getStringExtra("model") ?: return
        val printer = intent.getStringExtra("printer") ?: return
        val filament = intent.getStringExtra("filament") ?: return
        val process = intent.getStringExtra("process") ?: return
        val out = intent.getStringExtra("out") ?: File(cacheDir, "headless.gcode").absolutePath
        val filamentColor = intent.getStringExtra("filament_color")
        val supportFilament = intent.getStringExtra("support_filament") ?: ""
        val multiColour = intent.getBooleanExtra("multi_colour", false)
        val filamentsExtra = intent.getStringExtra("filaments")
        val filaments: Array<String> =
            filamentsExtra
                ?.split(';')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toTypedArray()
                ?.takeIf { it.isNotEmpty() }
                ?: listOfNotNull(filament.takeIf { it.isNotBlank() }, supportFilament.takeIf { it.isNotBlank() }).toTypedArray()
        val overrides =
            buildString {
                filamentColor?.let { c ->
                    val colors =
                        c.split(';', '|', ',')
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .joinToString(";") { if (it.startsWith("#")) it else "#$it" }
                    if (colors.isNotEmpty()) {
                        appendLine("filament_colour=$colors")
                        appendLine("filament_multi_colour=$colors")
                    }
                }
                if (multiColour && filaments.size > 1) {
                    appendLine("single_extruder_multi_material=1")
                    appendLine("enable_prime_tower=1")
                }
            }
        android.util.Log.i(
            "SliceCore",
            "Headless slice start: printer=$printer filaments=${filaments.size} multi=$multiColour process=$process",
        )
        val ok =
            NativeLib.nativeSliceWithOverrides(
                model,
                printer,
                filaments,
                process,
                overrides,
                multiColour,
                out,
                object : NativeLib.SliceCallback {
                    override fun onProgress(
                        step: Int,
                        text: String,
                        percent: Int,
                    ) {
                        android.util.Log.i("SliceCore", "Headless progress $percent%: $text")
                    }
                },
            )
        if (!ok) {
            android.util.Log.e("SliceCore", "Headless slice launch failed: ${NativeLib.nativeGetError()}")
            return
        }
        Thread {
            while (NativeLib.nativeIsRunning()) Thread.sleep(200)
            val err = NativeLib.nativeGetError()
            if (err.isNotEmpty()) {
                android.util.Log.e("SliceCore", "Headless slice error: $err")
            } else {
                val f = File(out)
                android.util.Log.i("SliceCore", "Headless slice done: $out (${f.length() / 1024} KB)")
            }
        }.start()
    }
}

private fun ownedPrinterOptions() =
    listOf(
        world.yemyat.slicepilot.ui.components.OwnedPrinterOption(world.yemyat.slicepilot.ui.OWNED_CC2, "Elegoo Centauri Carbon 2"),
        world.yemyat.slicepilot.ui.components.OwnedPrinterOption(world.yemyat.slicepilot.ui.OWNED_CC1, "Elegoo Centauri Carbon"),
        world.yemyat.slicepilot.ui.components.OwnedPrinterOption(world.yemyat.slicepilot.ui.OWNED_CENTAURI, "Elegoo Centauri 2"),
        world.yemyat.slicepilot.ui.components.OwnedPrinterOption(world.yemyat.slicepilot.ui.OWNED_OTHER_ELEGOO, AppStrings.get(R.string.sys_owned_other_elegoo)),
        world.yemyat.slicepilot.ui.components.OwnedPrinterOption(world.yemyat.slicepilot.ui.OWNED_BAMBU, "Bambu Lab"),
        world.yemyat.slicepilot.ui.components.OwnedPrinterOption(world.yemyat.slicepilot.ui.OWNED_PRUSA, "Prusa"),
        world.yemyat.slicepilot.ui.components.OwnedPrinterOption(world.yemyat.slicepilot.ui.OWNED_CREALITY, "Creality"),
        world.yemyat.slicepilot.ui.components.OwnedPrinterOption(world.yemyat.slicepilot.ui.OWNED_ANYCUBIC, "Anycubic"),
        world.yemyat.slicepilot.ui.components.OwnedPrinterOption(world.yemyat.slicepilot.ui.OWNED_OTHER, AppStrings.get(R.string.sys_owned_other_brand)),
        world.yemyat.slicepilot.ui.components.OwnedPrinterOption(world.yemyat.slicepilot.ui.OWNED_NONE, AppStrings.get(R.string.sys_owned_none)),
    )
