package world.yemyat.slicepilot.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import world.yemyat.slicepilot.model.GcodePart
import world.yemyat.slicepilot.model.GcodePreview
import world.yemyat.slicepilot.model.GcodePreviewParser
import world.yemyat.slicepilot.model.GcodeSafetySeverity
import world.yemyat.slicepilot.model.GcodeSafetyValidator
import world.yemyat.slicepilot.model.GcodeSafetyWarning
import world.yemyat.slicepilot.model.MeshData
import world.yemyat.slicepilot.preview.GcodeColorMode
import world.yemyat.slicepilot.preview.ModelPreviewView
import world.yemyat.slicepilot.ui.components.SharedAndroidView
import world.yemyat.slicepilot.ui.theme.*
import kotlin.math.max
import kotlin.math.roundToInt
import androidx.compose.ui.res.stringResource
import world.yemyat.slicepilot.R

@Composable
fun SlicingScreen(vm: AppViewModel) {
    val progress by vm.sliceProgress.collectAsStateWithLifecycle()
    val status by vm.sliceStatus.collectAsStateWithLifecycle()
    var showCancelConfirm by remember { mutableStateOf(false) }
    // Intercept the system back gesture/button while slicing: ask first.
    androidx.activity.compose.BackHandler(enabled = !showCancelConfirm) { showCancelConfirm = true }
    val mesh by vm.mesh.collectAsStateWithLifecycle()
    val modelTransform by vm.modelTransform.collectAsStateWithLifecycle()
    val partPoses by vm.partPoses.collectAsStateWithLifecycle()
    val partsSkipped by vm.partsSkipped.collectAsStateWithLifecycle()
    val selectedPart by vm.selectedPart.collectAsStateWithLifecycle()
    val reveal by animateFloatAsState(
        targetValue = progress,
        animationSpec = tween(durationMillis = 900, easing = FastOutSlowInEasing),
        label = "sliceReveal",
    )
    var stalled by remember { mutableStateOf(false) }
    LaunchedEffect(progress) {
        stalled = false
        delay(2500)
        stalled = true
    }
    val context = LocalContext.current
    val config by vm.config.collectAsStateWithLifecycle()
    val bedHalf =
        remember(config.printer) {
            val v = printVolumeForProfile(context, config.printer ?: "") ?: Triple(256f, 256f, 256f)
            Pair(v.first / 2f, v.second / 2f)
        }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Box(Modifier.weight(1f)) {
            LiveSliceView(
                mesh = mesh,
                revealFraction = reveal,
                transform = modelTransform,
                bedHalfX = bedHalf.first,
                bedHalfY = bedHalf.second,
                partPoses = partPoses,
                partsSkipped = partsSkipped,
                selectedPart = selectedPart,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            shadowElevation = 12.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.slicing),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        "${(progress * 100).toInt()}%",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                    )
                }
                if (stalled) {
                    LinearProgressIndicator(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp)),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp)),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    )
                }
                Text(
                    status,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                OutlinedButton(
                    onClick = { showCancelConfirm = true },
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text(stringResource(R.string.cancel)) }
            }
        }
    }

    if (showCancelConfirm) {
        AlertDialog(
            onDismissRequest = { showCancelConfirm = false },
            title = { Text(stringResource(R.string.stop_slicing_ee2bc5)) },
            text = { Text(stringResource(R.string.the_slice_in_progress_will_be_cancelled_and_the)) },
            confirmButton = {
                TextButton(onClick = {
                    showCancelConfirm = false
                    vm.cancelSlice()
                }) { Text(stringResource(R.string.stop_slicing)) }
            },
            dismissButton = {
                TextButton(onClick = { showCancelConfirm = false }) { Text(stringResource(R.string.keep_slicing)) }
            },
        )
    }
}

@Composable
fun LiveSliceView(
    mesh: MeshData?,
    revealFraction: Float,
    transform: AppViewModel.ModelTransform = AppViewModel.ModelTransform(),
    bedHalfX: Float = 128f,
    bedHalfY: Float = 128f,
    partPoses: List<world.yemyat.slicepilot.preview.ModelTransform>? = null,
    partsSkipped: Set<Int> = emptySet(),
    selectedPart: Int = -1,
    modifier: Modifier = Modifier.fillMaxSize(),
) {
    val context = LocalContext.current
    val controller = remember { ModelPreviewView(context) }
    val transformArray =
        remember(transform) {
            transform.toPreviewTransform().toArray()
        }
    val viewportDark = LocalIsDarkTheme.current
    LaunchedEffect(viewportDark) {
        if (viewportDark) {
            controller.setSceneBackground(0.098f, 0.106f, 0.122f)
        } else {
            controller.setSceneBackground(0.914f, 0.937f, 0.973f)
        }
    }
    LaunchedEffect(mesh, transformArray, bedHalfX, bedHalfY, partPoses, partsSkipped, selectedPart) {
        mesh?.let {
            controller.setMeshSlabs(it, transformArray, bedHalfX, bedHalfY, partPoses, partsSkipped, selectedPart)
            controller.setRevealFraction(revealFraction)
        }
    }
    LaunchedEffect(revealFraction) {
        controller.setRevealFraction(revealFraction)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> {
                        controller.onResume()
                    }

                    Lifecycle.Event.ON_PAUSE -> {
                        controller.onPause()
                    }

                    else -> {}
                }
            }
        lifecycleOwner.lifecycle.addObserver(obs)
        controller.onResume()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(obs)
            controller.destroy()
        }
    }
    SharedAndroidView(view = controller, modifier = modifier)
}

@Composable
fun SlicePreviewScreen(
    vm: AppViewModel,
    preview: GcodePreview,
    onSaveGcode: () -> Unit,
    onShareGcode: () -> Unit,
    onPrint: () -> Unit,
) {
    var layerCount by remember(preview) { mutableFloatStateOf(preview.layers.size.toFloat()) }
    var fullscreen by remember { mutableStateOf(false) }
    var colorMode by remember(preview) { mutableStateOf(GcodeColorMode.FILAMENT) }
    var hiddenParts by remember(preview) { mutableStateOf(emptySet<GcodePart>()) }
    var showTravelMoves by remember(preview) { mutableStateOf(false) }
    var currentLayerOnly by remember(preview) { mutableStateOf(false) }
    var showNozzleScrub by remember(preview) { mutableStateOf(false) }
    var layerMoveFraction by remember(preview) { mutableFloatStateOf(1f) }
    var playingNozzle by remember(preview) { mutableStateOf(false) }
    var expandSafetyWarnings by remember(preview) { mutableStateOf(false) }
    var showCriticalPrintConfirm by remember { mutableStateOf(false) }

    val stats by vm.gcodeStats.collectAsStateWithLifecycle()
    val bedLeveling by vm.bedLeveling.collectAsStateWithLifecycle()
    val selectedPrinter by vm.selectedPrinterState.collectAsStateWithLifecycle()
    val printStatus by vm.printStatus.collectAsStateWithLifecycle()
    val bambuAuthControl by vm.bambuAuthControl.collectAsStateWithLifecycle()
    val showBambuAuthHint =
        selectedPrinter?.let { p ->
            p.isBambuCloud && (printStatus?.authorizationControl == true || bambuAuthControl[p.id] == true)
        } == true
    val isMoonrakerPrinter =
        selectedPrinter?.lanPrinter?.protocol == world.yemyat.slicepilot.cloud.PrinterProtocol.MOONRAKER
    val total = preview.layers.size
    // An empty or unparseable G-code gives 0 layers: the range 1..0 would throw in
    // coerceIn, so the drawable ceiling never drops below 1.
    val maxLayer = total.coerceAtLeast(1)
    val currentLayer = layerCount.toInt().coerceIn(1, maxLayer)
    val currentLayerData = preview.layers.getOrNull(currentLayer - 1)
    // The preview of a very large G-code keeps only every Nth layer. The slider steps
    // through the drawn layers, but the label counts in the file's own layer numbers. The
    // total is the header's count when there is one, so it matches the "Layers" stat; the
    // parser can count a layer more or less (a final layer change that only primes).
    val sourceTotal = (stats?.layerCount ?: preview.sourceLayerCount).coerceAtLeast(1)
    val currentSourceLayer =
        if (currentLayer >= total && preview.topDrawn) {
            sourceTotal
        } else {
            (currentLayerData?.sourceLayer ?: currentLayer).coerceAtMost(sourceTotal)
        }
    val context = LocalContext.current
    val config by vm.config.collectAsStateWithLifecycle()
    val historyEntries by vm.gcodeHistory.entries.collectAsStateWithLifecycle()
    val activePrinterProfile =
        remember(config.printer, vm.gcodePath, historyEntries) {
            config.printer?.takeIf { it.isNotBlank() }
                ?: historyEntries.firstOrNull { it.gcodePath == vm.gcodePath }?.printer?.takeIf { it.isNotBlank() }
        }
    val printVolume =
        remember(activePrinterProfile) {
            printVolumeForProfile(context, activePrinterProfile ?: "")
        }
    val standardBedCoords =
        remember(preview) {
            preview.minX >= -10f && preview.minY >= -10f && preview.maxX <= 300f && preview.maxY <= 300f
        }
    val bedHalf =
        remember(printVolume, preview, standardBedCoords) {
            when {
                printVolume != null -> Pair(printVolume.first / 2f, printVolume.second / 2f)
                standardBedCoords -> Pair(128f, 128f)
                else -> {
                    val half =
                        max((preview.maxX - preview.minX) / 2f, (preview.maxY - preview.minY) / 2f)
                            .coerceAtLeast(10f) * 1.25f
                    Pair(half, half)
                }
            }
        }
    val bedCenter =
        remember(printVolume, bedHalf, preview, standardBedCoords) {
            if (printVolume != null || standardBedCoords) {
                Pair(bedHalf.first, bedHalf.second)
            } else {
                Pair(preview.centerX, preview.centerY)
            }
        }
    val presentParts =
        remember(preview) {
            val found = LinkedHashSet<GcodePart>()
            for (layer in preview.layers) {
                for (p in layer.parts) {
                    if (p.vertices.isNotEmpty() && p.part != GcodePart.TRAVEL) {
                        found.add(p.part)
                    }
                }
            }
            GcodePart.entries.filter { it in found }
        }
    val hasTravelMoves =
        remember(preview) {
            preview.layers.any { it.travelVertices.isNotEmpty() }
        }
    val hasSpeedData = preview.minSpeedMmS != null && preview.maxSpeedMmS != null
    val hasSupports =
        remember(presentParts) {
            GcodePart.SUPPORT in presentParts || GcodePart.SUPPORT_INTERFACE in presentParts
        }
    val safetyWarnings =
        remember(preview, printVolume) {
            GcodeSafetyValidator.validate(
                preview = preview,
                bedWidthMm = printVolume?.first,
                bedDepthMm = printVolume?.second,
                bedHeightMm = printVolume?.third,
            )
        }
    val criticalWarnings =
        remember(safetyWarnings) {
            safetyWarnings.filter { it.severity == GcodeSafetySeverity.CRITICAL }
        }

    // Play animation for within-layer nozzle-path scrubbing (~4.5s across one layer).
    LaunchedEffect(playingNozzle, currentLayer) {
        if (!playingNozzle) return@LaunchedEffect
        if (layerMoveFraction >= 0.995f) layerMoveFraction = 0.02f
        while (playingNozzle && layerMoveFraction < 1f) {
            delay(33L)
            layerMoveFraction = (layerMoveFraction + 0.008f).coerceAtMost(1f)
        }
        playingNozzle = false
    }

    Scaffold(contentWindowInsets = WindowInsets(0)) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                GcodePreviewCanvas(
                    preview = preview,
                    visibleLayers = currentLayer,
                    bedHalfX = bedHalf.first,
                    bedHalfY = bedHalf.second,
                    bedCenterX = bedCenter.first,
                    bedCenterY = bedCenter.second,
                    modelColorHex = stats?.filamentColor,
                    colorMode = colorMode,
                    hiddenParts = hiddenParts,
                    showTravelMoves = showTravelMoves,
                    currentLayerOnly = currentLayerOnly,
                    layerMoveFraction = if (showNozzleScrub) layerMoveFraction else 1f,
                    modifier = Modifier.fillMaxSize(),
                )
                FilledIconButton(
                    onClick = { vm.goBack() },
                    colors =
                        IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                        ),
                    modifier =
                        Modifier
                            .align(Alignment.TopStart)
                            .statusBarsPadding()
                            .padding(12.dp),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        backToLabel(vm.previewReturnTo),
                    )
                }
                FilledIconButton(
                    onClick = { fullscreen = !fullscreen },
                    colors =
                        IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                        ),
                    modifier =
                        Modifier
                            .align(Alignment.TopEnd)
                            .statusBarsPadding()
                            .padding(12.dp),
                ) {
                    Icon(
                        if (fullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                        stringResource(if (fullscreen) R.string.ui_exit_fullscreen else R.string.ui_fullscreen),
                    )
                }

                // Floating preview mode & inspection HUD anchored at the bottom of the 3D canvas.
                Column(
                    modifier =
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .let { if (fullscreen) it.navigationBarsPadding() else it }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    when (colorMode) {
                        GcodeColorMode.LINE_TYPE -> {
                            if (presentParts.isNotEmpty()) {
                                Row(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    presentParts.forEach { part ->
                                        val isHidden = part in hiddenParts
                                        val rgb = GcodePreviewParser.lineTypeColor(part)
                                        val dotColor = Color(rgb[0], rgb[1], rgb[2])
                                        PreviewFilterChip(
                                            label = GcodePreviewParser.lineTypeLabel(part),
                                            dotColor = dotColor,
                                            hidden = isHidden,
                                            onClick = {
                                                hiddenParts =
                                                    if (isHidden) hiddenParts - part else hiddenParts + part
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        GcodeColorMode.SPEED -> {
                            if (hasSpeedData) {
                                SpeedLegendBar(
                                    minSpeedMmS = preview.minSpeedMmS ?: 0f,
                                    maxSpeedMmS = preview.maxSpeedMmS ?: 0f,
                                )
                            }
                        }

                        GcodeColorMode.FILAMENT -> {
                            if (hasSupports) {
                                val supportsHidden =
                                    GcodePart.SUPPORT in hiddenParts && GcodePart.SUPPORT_INTERFACE in hiddenParts
                                PreviewFilterChip(
                                    label = stringResource(if (supportsHidden) R.string.ui_supports_hidden else R.string.supports),
                                    dotColor = Color(0.18f, 0.72f, 0.35f),
                                    hidden = supportsHidden,
                                    onClick = {
                                        hiddenParts =
                                            if (supportsHidden) {
                                                hiddenParts - GcodePart.SUPPORT - GcodePart.SUPPORT_INTERFACE
                                            } else {
                                                hiddenParts + GcodePart.SUPPORT + GcodePart.SUPPORT_INTERFACE
                                            }
                                    },
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Color mode segmented pill: Filament · Type · Speed
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                            shadowElevation = 2.dp,
                        ) {
                            Row(
                                modifier = Modifier.padding(3.dp),
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                PreviewModePill(
                                    label = stringResource(R.string.filament),
                                    selected = colorMode == GcodeColorMode.FILAMENT,
                                    onClick = { colorMode = GcodeColorMode.FILAMENT },
                                )
                                PreviewModePill(
                                    label = stringResource(R.string.type),
                                    selected = colorMode == GcodeColorMode.LINE_TYPE,
                                    onClick = { colorMode = GcodeColorMode.LINE_TYPE },
                                )
                                if (hasSpeedData) {
                                    PreviewModePill(
                                        label = stringResource(R.string.speed),
                                        selected = colorMode == GcodeColorMode.SPEED,
                                        onClick = { colorMode = GcodeColorMode.SPEED },
                                    )
                                }
                            }
                        }

                        if (hasTravelMoves) {
                            PreviewTogglePill(
                                icon = Icons.Filled.Route,
                                label = stringResource(R.string.travel),
                                active = showTravelMoves,
                                activeTint = Color(0.22f, 0.74f, 0.97f),
                                onClick = { showTravelMoves = !showTravelMoves },
                            )
                        }

                        PreviewTogglePill(
                            icon = Icons.Filled.Layers,
                            label = stringResource(R.string.str_1_layer),
                            active = currentLayerOnly,
                            activeTint = MaterialTheme.colorScheme.primary,
                            onClick = { currentLayerOnly = !currentLayerOnly },
                        )
                    }
                }
            }
            if (!fullscreen) {
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                    shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                    tonalElevation = 8.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        Modifier
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (safetyWarnings.isNotEmpty()) {
                            GcodeSafetyBanner(
                                warnings = safetyWarnings,
                                expanded = expandSafetyWarnings,
                                onToggleExpand = { expandSafetyWarnings = !expandSafetyWarnings },
                            )
                        }
                        stats?.let { s ->
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                StatCell(stringResource(R.string.ui_time), s.estimatedTimeLabel ?: "—")
                                StatCell(stringResource(R.string.filament), s.filamentGrams?.let { String.format("%.1f g", it) } ?: "—")
                                StatCell(stringResource(R.string.ui_length), s.filamentMm?.let { String.format("%.1f m", it / 1000f) } ?: "—")
                                StatCell(stringResource(R.string.layers), (s.layerCount ?: sourceTotal).toString())
                            }
                            Spacer(Modifier.height(2.dp))
                        }
                        if (preview.filamentColors.size > 1) {
                            val activeAssignments = remember(preview.filamentColors) { vm.activeMultiColourAssignments() }
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                preview.filamentColors.take(8).forEachIndexed { idx, hex ->
                                    val dot = filamentColor(hex) ?: MaterialTheme.colorScheme.primary
                                    val slotTag =
                                        activeAssignments.firstOrNull { it.modelIndex == idx }?.let {
                                            "→S${it.slot.trayId + 1}"
                                        }.orEmpty()
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            Box(
                                                Modifier
                                                    .size(10.dp)
                                                    .clip(CircleShape)
                                                    .background(dot),
                                            )
                                            Text(
                                                "T${idx + 1}$slotTag",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (total > 0 && (preview.layerStride > 1 || !preview.topDrawn)) {
                            Text(
                                stringResource(R.string.ui_preview_thinned_note, total, sourceTotal),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            val zLabel =
                                currentLayerData?.z?.takeIf { it > 0f }?.let {
                                    " · ${String.format("%.2f", it)} mm"
                                }.orEmpty()
                            Text(
                                stringResource(R.string.ui_layer_of, currentSourceLayer, sourceTotal, zLabel),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                            )
                            if (currentLayerData != null && currentLayerData.runs.isNotEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color =
                                        if (showNozzleScrub) {
                                            MaterialTheme.colorScheme.primaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                                        },
                                    modifier =
                                        Modifier
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable {
                                                showNozzleScrub = !showNozzleScrub
                                                if (!showNozzleScrub) {
                                                    playingNozzle = false
                                                    layerMoveFraction = 1f
                                                }
                                            },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(
                                            Icons.Filled.Timeline,
                                            contentDescription = stringResource(R.string.nozzle_path_scrubber),
                                            modifier = Modifier.size(14.dp),
                                            tint =
                                                if (showNozzleScrub) {
                                                    MaterialTheme.colorScheme.onPrimaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                        )
                                        Text(
                                            stringResource(R.string.path),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color =
                                                if (showNozzleScrub) {
                                                    MaterialTheme.colorScheme.onPrimaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                        )
                                    }
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            BrandIconButton(
                                icon = Icons.Filled.Remove,
                                contentDescription = stringResource(R.string.previous_layer),
                                onClick = { layerCount = (currentLayer - 1).coerceAtLeast(1).toFloat() },
                                enabled = currentLayer > 1,
                                size = 38.dp,
                                role = ButtonRole.Secondary,
                            )
                            Slider(
                                value = layerCount,
                                onValueChange = { layerCount = it },
                                valueRange = 1f..maxLayer.toFloat(),
                                steps = 0,
                                modifier = Modifier.weight(1f),
                            )
                            BrandIconButton(
                                icon = Icons.Filled.Add,
                                contentDescription = stringResource(R.string.next_layer),
                                onClick = { layerCount = (currentLayer + 1).coerceAtMost(maxLayer).toFloat() },
                                enabled = currentLayer < maxLayer,
                                size = 38.dp,
                                role = ButtonRole.Secondary,
                            )
                        }
                        AnimatedVisibility(visible = showNozzleScrub) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                BrandIconButton(
                                    icon = if (playingNozzle) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                    contentDescription = stringResource(if (playingNozzle) R.string.ui_pause_nozzle_path else R.string.ui_play_nozzle_path),
                                    onClick = { playingNozzle = !playingNozzle },
                                    size = 34.dp,
                                    role = ButtonRole.Secondary,
                                )
                                Slider(
                                    value = layerMoveFraction,
                                    onValueChange = {
                                        playingNozzle = false
                                        layerMoveFraction = it
                                    },
                                    valueRange = 0f..1f,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    "${(layerMoveFraction * 100f).roundToInt()}%",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                    modifier = Modifier.widthIn(min = 36.dp),
                                )
                            }
                        }
                        if (!isMoonrakerPrinter) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                        .clickable { vm.setBedLeveling(!bedLeveling) }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    Icons.Filled.GridOn,
                                    contentDescription = null,
                                    tint =
                                        if (bedLeveling) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    modifier = Modifier.size(18.dp),
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        stringResource(R.string.bed_leveling),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        stringResource(if (bedLeveling) R.string.ui_probe_bed_before_printing else R.string.ui_skip_use_saved_mesh),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = bedLeveling,
                                    onCheckedChange = { vm.setBedLeveling(it) },
                                )
                            }
                        }
                        if (showBambuAuthHint) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                                border = BorderStroke(1.dp, LanternGold.copy(alpha = 0.25f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        Icons.Filled.Info,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            stringResource(
                                                R.string.ui_bambu_auth_control_active,
                                                selectedPrinter?.name.orEmpty().ifBlank { stringResource(R.string.ui_this_printer) },
                                            ),
                                            fontSize = 11.sp,
                                            lineHeight = 14.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        androidx.compose.material3.TextButton(
                                            onClick = { vm.exportCurrentBambu3mf(source = "pre_print_banner") },
                                            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp),
                                            modifier = Modifier.heightIn(min = 28.dp),
                                        ) {
                                            Text(
                                                stringResource(R.string.export_gcode_3mf_for_bambu_connect_studio),
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BrandButton(
                                text = stringResource(R.string.save_g_code),
                                onClick = onSaveGcode,
                                role = ButtonRole.Secondary,
                                icon = { Icon(Icons.Filled.Save, null) },
                                modifier = Modifier.weight(1f),
                                height = ButtonSize.Large,
                            )
                            BrandIconButton(
                                icon = Icons.Filled.Share,
                                contentDescription = stringResource(R.string.share_g_code),
                                onClick = onShareGcode,
                                size = ButtonSize.Large,
                                role = ButtonRole.Secondary,
                            )
                            BrandButton(
                                text = stringResource(R.string.print),
                                onClick = {
                                    if (criticalWarnings.isNotEmpty()) {
                                        showCriticalPrintConfirm = true
                                    } else {
                                        onPrint()
                                    }
                                },
                                icon = { Icon(Icons.Filled.Print, null, tint = Color.White) },
                                modifier = Modifier.weight(1f),
                                height = ButtonSize.Large,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCriticalPrintConfirm) {
        AlertDialog(
            onDismissRequest = { showCriticalPrintConfirm = false },
            icon = { Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(stringResource(R.string.g_code_safety_warning)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.this_g_code_triggered_safety_checks_inspect_the))
                    criticalWarnings.forEach { w ->
                        Text(
                            "• ${w.title}: ${w.detail}",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCriticalPrintConfirm = false
                        onPrint()
                    },
                ) { Text(stringResource(R.string.print_anyway)) }
            },
            dismissButton = {
                TextButton(onClick = { showCriticalPrintConfirm = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun PreviewModePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
        modifier =
            Modifier
                .clip(RoundedCornerShape(16.dp))
                .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun PreviewTogglePill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    activeTint: Color,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color =
            if (active) {
                activeTint.copy(alpha = 0.20f)
            } else {
                MaterialTheme.colorScheme.surface.copy(alpha = 0.90f)
            },
        border =
            BorderStroke(
                1.dp,
                if (active) activeTint else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            ),
        shadowElevation = 2.dp,
        modifier =
            Modifier
                .clip(RoundedCornerShape(20.dp))
                .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                icon,
                contentDescription = label,
                modifier = Modifier.size(14.dp),
                tint = if (active) activeTint else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PreviewFilterChip(
    label: String,
    dotColor: Color,
    hidden: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color =
            if (hidden) {
                MaterialTheme.colorScheme.surface.copy(alpha = 0.65f)
            } else {
                MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
            },
        border =
            BorderStroke(
                1.dp,
                if (hidden) {
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                } else {
                    dotColor.copy(alpha = 0.55f)
                },
            ),
        modifier =
            Modifier
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (hidden) dotColor.copy(alpha = 0.25f) else dotColor),
            )
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                textDecoration = if (hidden) TextDecoration.LineThrough else TextDecoration.None,
                color =
                    if (hidden) {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
            )
        }
    }
}

@Composable
private fun SpeedLegendBar(
    minSpeedMmS: Float,
    maxSpeedMmS: Float,
) {
    val ramp =
        remember {
            Brush.horizontalGradient(
                listOf(
                    Color(0.15f, 0.35f, 0.88f),
                    Color(0.06f, 0.72f, 0.82f),
                    Color(0.20f, 0.78f, 0.36f),
                    Color(0.95f, 0.74f, 0.14f),
                    Color(0.92f, 0.24f, 0.22f),
                ),
            )
        }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "${minSpeedMmS.roundToInt()} mm/s",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            )
            Box(
                modifier =
                    Modifier
                        .width(120.dp)
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(ramp),
            )
            Text(
                "${maxSpeedMmS.roundToInt()} mm/s",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            )
        }
    }
}

@Composable
private fun GcodeSafetyBanner(
    warnings: List<GcodeSafetyWarning>,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
) {
    val hasCritical = warnings.any { it.severity == GcodeSafetySeverity.CRITICAL }
    val accent = if (hasCritical) MaterialTheme.colorScheme.error else LanternGold
    val bg = accent.copy(alpha = 0.13f)
    val first = warnings.first()
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = bg,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(enabled = warnings.size > 1, onClick = onToggleExpand),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Filled.Warning,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(16.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        first.title,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        first.detail,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (expanded) 4 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (warnings.size > 1) {
                    Text(
                        if (expanded) stringResource(R.string.ui_hide) else "+${warnings.size - 1}",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                    )
                }
            }
            if (expanded && warnings.size > 1) {
                warnings.drop(1).forEach { w ->
                    Text(
                        "• ${w.title}: ${w.detail}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatCell(
    label: String,
    value: String,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            value,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
        )
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun FullscreenViewer(
    vm: AppViewModel,
    onClose: () -> Unit,
) {
    val mesh by vm.mesh.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize()) {
        mesh?.let { ModelPreviewCanvas(mesh = it) }
        FilledIconButton(
            onClick = onClose,
            colors =
                IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                ),
            modifier = Modifier.align(Alignment.TopEnd).padding(24.dp),
        ) {
            Icon(Icons.Filled.Close, stringResource(R.string.close))
        }
    }
}

/** Accessibility label of the preview's back arrow: where it returns to. */
@Composable
private fun backToLabel(target: Screen): String {
    val name =
        when (target) {
            Screen.Library -> R.string.files
            Screen.Printer -> R.string.printer
            Screen.PrintSetup -> R.string.print_setup
            Screen.Slice -> R.string.slice
            Screen.Home -> R.string.home
            else -> null
        }
    return if (name == null) stringResource(R.string.back) else stringResource(R.string.ui_back_to, stringResource(name))
}
