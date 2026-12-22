package world.yemyat.slicepilot.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoAwesomeMosaic
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.FitScreen
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.PrintDisabled
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Rotate90DegreesCw
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.delay
import world.yemyat.slicepilot.model.PartPlacement
import world.yemyat.slicepilot.model.TextFitAdvice
import world.yemyat.slicepilot.preview.ScreenDirection
import world.yemyat.slicepilot.ui.components.SharedAndroidView
import world.yemyat.slicepilot.ui.theme.*
import world.yemyat.slicepilot.ui.theme.LanternGold
import world.yemyat.slicepilot.ui.theme.Radius
import world.yemyat.slicepilot.ui.theme.Space
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import world.yemyat.slicepilot.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrintSetupScreen(vm: AppViewModel) {
    val material by vm.setupMaterial.collectAsStateWithLifecycle()
    val quality by vm.setupQuality.collectAsStateWithLifecycle()
    val plate by vm.setupPlate.collectAsStateWithLifecycle()
    val selectedNozzle by vm.selectedNozzle.collectAsStateWithLifecycle()
    val mesh by vm.mesh.collectAsStateWithLifecycle()
    val modelLoading by vm.modelLoading.collectAsStateWithLifecycle()
    val modelError by vm.modelError.collectAsStateWithLifecycle()
    val config by vm.config.collectAsStateWithLifecycle()
    val printer by vm.selectedPrinterState.collectAsStateWithLifecycle()
    val profileOnly by vm.profileOnly.collectAsStateWithLifecycle()
    val filaments by vm.filaments.collectAsStateWithLifecycle()
    val modelFilamentInfo by vm.modelFilamentInfo.collectAsStateWithLifecycle()
    val multiColourEnabled by vm.multiColourEnabled.collectAsStateWithLifecycle()
    val amsSlotOverrides by vm.amsSlotOverrides.collectAsStateWithLifecycle()
    val bedLeveling by vm.bedLeveling.collectAsStateWithLifecycle()
    val spoolProfileOverrides by vm.spoolProfileOverrides.collectAsStateWithLifecycle()
    val materials = remember(printer, filaments, config.printer, spoolProfileOverrides) { vm.printSetupMaterials() }
    val amsCapable = remember(printer, filaments, config.printer) { vm.amsCapablePrinter() }
    val reportedTrays = remember(printer, filaments) { vm.reportedPrinterTrays() }
    val multiAssignments =
        remember(modelFilamentInfo, multiColourEnabled, amsSlotOverrides, printer, filaments, config.printer, spoolProfileOverrides) {
            vm.activeMultiColourAssignments()
        }
    val multiColourActive = multiAssignments.size > 1
    val model = vm.modelPath?.let { java.io.File(it).name }
    // Which machine to slice for and which slicer preset to use: the two rows Home's
    // "Configure print" sheet owned before that sheet folded into this page.
    val setupProcess by vm.setupProcess.collectAsStateWithLifecycle()
    val printerOptions = remember(printer, config.printer) { vm.setupPrinterOptions() }
    val allPrinterProfiles = remember(printer, config.printer) { vm.allPrinterProfiles() }
    val processOptions = remember(config.printer) { vm.setupProcessOptions() }
    val process = setupProcess ?: vm.printSetupProcess(quality, processOptions)

    LaunchedEffect(materials) {
        if (material == null || materials.none { it.key == material }) {
            materials.firstOrNull()?.key?.let { vm.setSetupMaterial(it) }
        }
    }
    val materialColor = materials.firstOrNull { it.key == material }?.colorHex
    val plateColor = vm.plateColorHex(plate)
    val context = androidx.compose.ui.platform.LocalContext.current
    val volume = remember(config.printer) { printVolumeForProfile(context, config.printer ?: "") ?: Triple(256f, 256f, 256f) }
    val poses by vm.partPoses.collectAsStateWithLifecycle()
    val skipped by vm.partsSkipped.collectAsStateWithLifecycle()
    val selectedPart by vm.selectedPart.collectAsStateWithLifecycle()
    val modelPlates by vm.modelPlates.collectAsStateWithLifecycle()
    val selectedPlateIndex by vm.selectedPlateIndex.collectAsStateWithLifecycle()
    // Which colours each piece and each plate prints in (0-based filament indices), so a
    // multi-colour file says what lands where instead of only showing it on the 3D plate.
    val partFilaments = remember(mesh) { mesh?.filamentsPerPart() }
    val plateFilaments: List<List<Int>> =
        remember(partFilaments, modelPlates) {
            if (partFilaments == null) {
                emptyList()
            } else {
                modelPlates.map { p -> p.partIndices.flatMap { partFilaments.getOrElse(it) { emptyList() } }.distinct().sorted() }
            }
        }
    // The spool colour each filament index will actually print with.
    fun spoolHexes(indices: List<Int>): List<String> =
        if (!multiColourActive) emptyList() else indices.mapNotNull { multiAssignments.getOrNull(it)?.spoolColorHex }
    val modelTransform by vm.modelTransform.collectAsStateWithLifecycle()
    val textStamps by vm.textStamps.collectAsStateWithLifecycle()
    val textMeshes by vm.textMeshes.collectAsStateWithLifecycle()
    val selectedTextStampId by vm.selectedTextStampId.collectAsStateWithLifecycle()
    val proState by vm.proState.collectAsStateWithLifecycle()
    var paywallTrigger by remember { mutableStateOf<String?>(null) }
    val textFits by vm.textFits.collectAsStateWithLifecycle()
    // Text problems that would visibly ruin the print (an engraving through the wall, raised
    // letters the model would stand on, text mostly off its face): asked about before slicing,
    // because the warnings in the Text panel are easy to miss once the panel is closed.
    val blockingTextWarnings =
        remember(textStamps, textFits, poses, modelTransform) {
            textStamps.flatMap { stamp ->
                TextFitAdvice
                    .warnings(stamp, textFits[stamp.id], vm.textStampWorldNormalZ(stamp))
                    .filter { it.blocking }
                    .map { "\"${stamp.text}\": ${it.message}" }
            }
        }
    var textFitGateOpen by remember { mutableStateOf(false) }
    // What the plate has to hold, in mm. A laid-out multi-part file is measured as the pieces
    // it actually puts down: the file's own box is usually far wider than the packed layout
    // (re-arranging exists precisely because of that), and pieces left off the plate must not
    // count against it. A single-piece file reflects its current rotation and scale.
    val meshData = mesh
    val parts = meshData?.partsForRendering.orEmpty()
    val placedPoses = poses?.takeIf { it.size == parts.size && parts.size > 1 }
    val box: FloatArray =
        when {
            meshData == null -> {
                floatArrayOf(0f, 0f, 0f)
            }

            placedPoses != null -> {
                val included = List(parts.size) { it !in skipped }
                val (w, d) = PartPlacement.unionFootprint(parts, placedPoses, included)
                floatArrayOf(w, d, PartPlacement.printedHeightMm(parts, placedPoses, skipped))
            }

            else -> {
                modelTransform
                    .toPreviewTransform()
                    .dimensionsMm(
                        (meshData.maxX - meshData.minX) / 2f,
                        (meshData.maxY - meshData.minY) / 2f,
                        (meshData.maxZ - meshData.minZ) / 2f,
                    )
            }
        }
    val validBox = box.size >= 3 && box[0].isFinite() && box[1].isFinite() && box[2].isFinite()
    val fits =
        !validBox ||
            (box[0] <= volume.first + 0.05f && box[1] <= volume.second + 0.05f && box[2] <= volume.third + 0.05f)
    val activePartPose: Pose? =
        placedPoses?.getOrNull(selectedPart.coerceIn(0, (placedPoses.size - 1).coerceAtLeast(0)))
    val activePose: Pose = activePartPose ?: modelTransform.toPreviewTransform()
    var fullscreenTool by remember { mutableStateOf<FullscreenTool?>(null) }
    val fullscreen = fullscreenTool != null
    var showAdvanced by remember { mutableStateOf(false) }
    var showPartsSheet by remember { mutableStateOf(false) }

    val previewController =
        remember {
            world.yemyat.slicepilot.preview
                .ModelPreviewView(context)
        }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(previewController) {
        val obs =
            androidx.lifecycle.LifecycleEventObserver { _, event ->
                when (event) {
                    androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                        previewController.onResume()
                    }

                    androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> {
                        previewController.onPause()
                    }

                    else -> {}
                }
            }
        lifecycleOwner.lifecycle.addObserver(obs)
        previewController.onResume()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(obs)
            previewController.destroy()
        }
    }
    LaunchedEffect(mesh) {
        mesh?.let {
            try {
                previewController.setModelWithPlate(
                    it,
                    materialColor,
                    plateColor,
                    volume.first / 2f,
                    volume.second / 2f,
                    volume.third,
                )
                // Multi-plate 3MFs center the active plate's parts onto the bed and skip other
                // plates; single-plate multi-part files lay all pieces out up front.
                if (vm.modelPlates.value.size > 1) {
                    vm.selectModelPlate(vm.selectedPlateIndex.value ?: 0, volume.first, volume.second)
                } else if (it.parts.size > 1) {
                    vm.arrangeParts(volume.first, volume.second)
                }
                previewController.setPartPoses(vm.partPoses.value, vm.partsSkipped.value, vm.selectedPart.value)
                val initialMulti = vm.activeMultiColourAssignments()
                if (initialMulti.size > 1) {
                    previewController.setModelFilamentColors(
                        initialMulti.map { a ->
                            world.yemyat.slicepilot.preview.PreviewGeometry.parseColor(a.spoolColorHex)
                                ?: world.yemyat.slicepilot.preview.PreviewGeometry.DEFAULT_MODEL_COLOR
                        },
                    )
                } else {
                    previewController.setModelFilamentColors(null)
                }
                previewController.setModelTransform(vm.modelTransform.value.toPreviewTransform().toArray())
                vm.setModelTransform(previewController.modelTransform())
            } catch (t: Throwable) {
                try {
                    previewController.clearModel()
                } catch (_: Throwable) {
                }
                vm.reportModelLoadError("render", t)
            }
        }
    }
    LaunchedEffect(modelTransform) {
        if (mesh != null) {
            previewController.setModelTransform(modelTransform.toPreviewTransform().toArray())
        }
    }
    // The plate has to follow the layout. setPartPoses only ran on the first mesh load, so
    // rotating a piece, skipping it or re-arranging the set changed the state - and the
    // slicer's answer - while the picture stayed as it was.
    // The plate has to follow the layout and the selection. setPartPoses only ran on the first
    // mesh load, so rotating a piece, skipping it or re-arranging the set changed the state -
    // and the slicer's answer - while the picture stayed as it was.
    LaunchedEffect(poses, skipped, selectedPart) {
        if (mesh != null) previewController.setPartPoses(poses, skipped, selectedPart)
    }
    LaunchedEffect(mesh, textStamps, textMeshes, selectedTextStampId, multiAssignments) {
        if (mesh != null) {
            previewController.setTextOverlays(
                stamps = textStamps,
                meshes = textMeshes,
                selectedId = selectedTextStampId,
                filamentPaletteHex = multiAssignments.map { it.spoolColorHex },
            )
        }
    }
    LaunchedEffect(mesh, multiAssignments) {
        if (mesh != null) {
            if (multiAssignments.size > 1) {
                previewController.setModelFilamentColors(
                    multiAssignments.map { a ->
                        world.yemyat.slicepilot.preview.PreviewGeometry.parseColor(a.spoolColorHex)
                            ?: world.yemyat.slicepilot.preview.PreviewGeometry.DEFAULT_MODEL_COLOR
                    },
                )
            } else {
                previewController.setModelFilamentColors(null)
            }
        }
    }
    LaunchedEffect(materialColor) { if (mesh != null) previewController.setModelColor(materialColor) }
    LaunchedEffect(plateColor) { if (mesh != null) previewController.setPlateColor(plateColor) }

    // Why "Next: Slice" can't be tapped yet, in words. The button used to fade to grey without
    // saying why - so the page read as broken whenever the printer simply hadn't been picked - and
    // it scrolled away with the content, so answering "can I print now?" meant scrolling to the
    // bottom. It is pinned now, and it explains itself.
    val blockReason: String? =
        when {
            model == null -> stringResource(R.string.ps_block_pick_model)
            modelError != null -> stringResource(R.string.ps_block_file_unreadable)
            mesh == null && modelLoading -> stringResource(R.string.ps_block_still_reading)
            printer == null && !profileOnly -> stringResource(R.string.ps_block_pick_printer)
            !multiColourActive && material == null -> stringResource(R.string.ps_block_pick_material)
            parts.size > 1 && skipped.size >= parts.size -> stringResource(R.string.ps_block_select_part)
            !fits -> stringResource(R.string.model_is_larger_than_the_build_volume)
            else -> null
        }

    val plateCard: @Composable (Boolean, androidx.compose.ui.unit.Dp) -> Unit = { fillHeight, previewHeight ->
        // One card for the model: what it is, which printer it goes to, and what it looks like
        // on the plate. The old page stacked a SummaryCard of exactly that text *above* a
        // 300.dp preview, so the first screenful answered the same question twice.
        BrandCard(modifier = if (fillHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
            Column(
                modifier = if (fillHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(Space.sm),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            model ?: stringResource(R.string.ps_no_model),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            (
                                printer?.let {
                                    if (it.isLocal) {
                                        stringResource(R.string.ps_printer_name_model_local, it.name, it.model)
                                    } else {
                                        "${it.name} \u00b7 ${it.model}"
                                    }
                                } ?: if (profileOnly) {
                                    stringResource(R.string.ps_profile_not_connected, config.printer?.substringBefore(" 0.").toString())
                                } else {
                                    stringResource(R.string.vm_no_printer_selected)
                                }
                            ) + " \u00b7 $selectedNozzle mm",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (mesh != null && !fullscreen) {
                        Spacer(Modifier.width(Space.sm))
                        Surface(
                            onClick = { fullscreenTool = FullscreenTool.TEXT },
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Fullscreen,
                                    contentDescription = null,
                                    modifier = Modifier.size(17.dp),
                                )
                                Text(
                                    stringResource(R.string.edit_3d),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
                val loadErr = modelError
                if (model == null) {
                    Text(
                        stringResource(R.string.no_file_selected_yet_pick_one_from_home_or_the_f),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (loadErr != null) {
                    Text(
                        stringResource(R.string.ps_file_unreadable_detail, "${loadErr.code} ${loadErr.message}"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (mesh == null && modelLoading) {
                    val progress = vm.modelLoadProgress.collectAsStateWithLifecycle().value
                    Box(
                        modifier =
                            if (fillHeight) {
                                Modifier.fillMaxWidth().weight(1f)
                            } else {
                                Modifier.fillMaxWidth().height(previewHeight)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Space.sm),
                        ) {
                            CircularProgressIndicator(
                                progress = { (progress ?: 0) / 100f },
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.dp,
                            )
                            Text(
                                progress?.let { stringResource(R.string.ps_reading_model_pct, it) } ?: stringResource(R.string.ps_reading_model),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else if (mesh != null && !fullscreen) {
                    Box(
                        modifier =
                            (if (fillHeight) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth().height(previewHeight))
                                .clip(RoundedCornerShape(Radius.md))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        SharedAndroidView(
                            view = previewController,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    QuickTransformStrip(
                        pose = activePose,
                        isMultiPart = activePartPose != null,
                        textStampCount = textStamps.size,
                        showTextProBadge = !proState.isPro,
                        onSelectTool = { fullscreenTool = it },
                    )
                }
                if (mesh != null && validBox && !fits) {
                    WarningBanner(
                        title = stringResource(R.string.model_is_larger_than_the_build_volume),
                        detail =
                            stringResource(
                                R.string.ps_model_vs_max_size,
                                box[0].safeRoundToInt(),
                                box[1].safeRoundToInt(),
                                box[2].safeRoundToInt(),
                                volume.first.toInt(),
                                volume.second.toInt(),
                                volume.third.toInt(),
                            ),
                        actionLabel = stringResource(R.string.fit_to_plate),
                        onAction = { vm.fitModelToPlate(volume.first, volume.second, volume.third) },
                    )
                }
                if (modelPlates.size > 1) {
                    InlinePlatePickerStrip(
                        plates = modelPlates,
                        plateColours = plateFilaments.map { spoolHexes(it) },
                        selectedPlateIndex = selectedPlateIndex,
                        onSelectPlate = { idx -> vm.selectModelPlate(idx, volume.first, volume.second) },
                    )
                }
                // Multi-part models stay paired with the 3D plate right above them: a compact
                // horizontal part selector + selected-part controls keep the plate visible as
                // you pick/skip parts, while "Manage" opens the full checklist sheet.
                val partNames = mesh?.parts?.map { it.name }.orEmpty()
                if (partNames.size > 1) {
                    InlinePartsStrip(
                        names = partNames,
                        partColours = partFilaments?.map { spoolHexes(it) }.orEmpty(),
                        selectedIndex = selectedPart.coerceIn(0, partNames.lastIndex),
                        skipped = skipped,
                        onSelect = { vm.selectPart(it) },
                        onTogglePrint = { idx -> vm.setPartPrinted(idx, idx in skipped) },
                        onArrange = { vm.arrangeParts(volume.first, volume.second) },
                        onPose = { fullscreenTool = FullscreenTool.MOVE },
                        onManage = { showPartsSheet = true },
                    )
                }
            }
        }
    }

    val setupOptions: @Composable () -> Unit = {
        // Everything configurable in one card, in the order the choices stack up: what to
        // print with (material, plate, quality), then the machine and the slicer preset it
        // will be cut with. Printer and Process used to sit at the top of this card, where
        // their values were the least interesting answer to "what is this print" and the
        // process name was cut off; they now close the page, next to the button that uses
        // them, and print setup's header already names the machine up top.
        BrandCard {
            Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                val isMultiColourModel = modelFilamentInfo?.isMultiColour == true
                if (isMultiColourModel && amsCapable) {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        BrandSectionLabel(stringResource(R.string.ps_colour_mode))
                        SegmentedControl(
                            options = listOf(stringResource(R.string.ps_multi_colour_ams), stringResource(R.string.ps_single_colour)),
                            selectedIndex = if (multiColourEnabled) 0 else 1,
                            onSelect = { vm.setMultiColourEnabled(it == 0) },
                        )
                    }
                } else if (isMultiColourModel && !amsCapable) {
                    WarningBanner(
                        stringResource(R.string.ps_single_colour_printer),
                        (modelFilamentInfo?.usedFilaments?.size ?: 2).let { n ->
                            pluralStringResource(R.plurals.ps_single_colour_printer_detail, n, n)
                        },
                    )
                }

                val isMoonrakerPrinter =
                    printer?.lanPrinter?.protocol == world.yemyat.slicepilot.cloud.PrinterProtocol.MOONRAKER
                if (multiColourActive) {
                    AmsFilamentMapSection(
                        assignments = multiAssignments,
                        plateNamesByFilament =
                            if (modelPlates.size > 1) {
                                plateFilaments
                                    .flatMapIndexed { pi, idxs -> idxs.map { it to modelPlates[pi].name } }
                                    .groupBy({ it.first }, { it.second })
                            } else {
                                emptyMap()
                            },
                        currentPlate =
                            selectedPlateIndex?.takeIf { modelPlates.size > 1 && plateFilaments.isNotEmpty() }?.let { pi ->
                                modelPlates.getOrNull(pi)?.let { it.name to plateFilaments.getOrElse(pi) { emptyList() }.toSet() }
                            },
                        reportedTrays = reportedTrays,
                        hasCustomMapping = amsSlotOverrides.isNotEmpty(),
                        isLocalWithoutTrays = printer?.isLocal == true && !isMoonrakerPrinter && reportedTrays.isEmpty(),
                        onSelectSlot = { idx, slot -> vm.setAmsSlotForModelFilament(idx, slot) },
                        profileOptionsFor = { type -> vm.setupFilamentProfileOptions(type) },
                        profileLabel = { vm.friendlyMaterial(it) },
                        onSelectProfile = { tray, profile ->
                            vm.setSpoolProfile(tray.trayId, tray.canvasId, tray.type.ifBlank { tray.name }, profile)
                        },
                        onAutoMatch = { vm.autoMatchAmsSlots() },
                        onEnterAccessCode = { vm.requestAccessCodeEntry() },
                    )
                } else {
                    DropdownRow(
                        label = stringResource(R.string.material),
                        options = materials.map { MenuOption(it.label, it, filamentColor(it.colorHex)) },
                        selected = materials.firstOrNull { opt -> opt.key == material },
                        onSelect = { vm.setSetupMaterial(it.key) },
                    )

                    // A reported spool only says its type ("PETG"), so the preset sliced with is a
                    // guess; let the user name the real one (Rapid PETG, PETG HF, ...).
                    val selectedSpool = materials.firstOrNull { opt -> opt.key == material }?.takeIf { it.spoolType != null }
                    if (selectedSpool != null) {
                        val profiles =
                            remember(selectedSpool.spoolType, config.printer) {
                                vm.setupFilamentProfileOptions(selectedSpool.spoolType.orEmpty())
                            }
                        if (profiles.size > 1) {
                            DropdownRow(
                                label = stringResource(R.string.filament_profile),
                                options = profiles.map { MenuOption(vm.friendlyMaterial(it), it) },
                                selected = selectedSpool.profile,
                                onSelect = {
                                    vm.setSpoolProfile(selectedSpool.trayId, selectedSpool.canvasId, selectedSpool.spoolType.orEmpty(), it)
                                },
                            )
                        }
                    }

                    // When the printer reports its spools, the Material dropdown already lists them
                    // per tray; only pick a bare slot manually when an Elegoo LAN printer reported nothing.
                    if (printer?.isLocal == true && !isMoonrakerPrinter && vm.lanSpools().isEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                            BrandSectionLabel(stringResource(R.string.printer_spool))
                            Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                                (0..3).forEach { trayId ->
                                    FilterChip(
                                        selected = (config.filamentTrayId ?: 0) == trayId,
                                        onClick = { vm.setPrintSlot(0, trayId) },
                                        label = { Text(stringResource(R.string.ps_slot_n, trayId + 1), maxLines = 1) },
                                    )
                                }
                            }
                            Text(
                                stringResource(R.string.the_printer_didn_t_report_its_loaded_filament_pi),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(
                                onClick = { vm.requestAccessCodeEntry() },
                                contentPadding = PaddingValues(0.dp),
                            ) {
                                Text(
                                    stringResource(R.string.enter_the_printer_s_access_code_to_load_its_fila),
                                    fontSize = 13.sp,
                                )
                            }
                        }
                    }
                }

                val plates = listOf("Textured", "Smooth")
                val plateLabels = listOf(stringResource(R.string.ps_plate_textured), stringResource(R.string.ps_plate_smooth))
                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    BrandSectionLabel(stringResource(R.string.build_plate))
                    SegmentedControl(
                        options = plateLabels,
                        selectedIndex = plates.indexOf(plate).coerceAtLeast(0),
                        onSelect = { vm.setSetupPlate(plates[it]) },
                    )
                }

                val qualities = listOf("Draft", "Standard", "Quality")
                val qualityLabels =
                    listOf(
                        stringResource(R.string.ps_quality_draft),
                        stringResource(R.string.ps_quality_standard),
                        stringResource(R.string.ps_quality_fine),
                    )
                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    BrandSectionLabel(stringResource(R.string.quality))
                    SegmentedControl(
                        options = qualityLabels,
                        selectedIndex = qualities.indexOf(quality).coerceAtLeast(0),
                        onSelect = { vm.setSetupQuality(qualities[it]) },
                    )
                }

                // The last two choices name the machine and the slicer preset the slice will
                // use, which is exactly what "Next: Slice" is about to do.
                if (printerOptions.isNotEmpty() || allPrinterProfiles.isNotEmpty()) {
                    PrinterProfileSelectorRow(
                        label = stringResource(R.string.printer),
                        selected = config.printer,
                        recommended = printerOptions,
                        allProfiles = allPrinterProfiles.ifEmpty { printerOptions },
                        enabled = printer != null || profileOnly,
                        onSelect = { vm.setSetupPrinter(it) },
                    )
                }
                if (processOptions.isNotEmpty()) {
                    DropdownRow(
                        label = stringResource(R.string.process),
                        options = processOptions.map { MenuOption(it, it) },
                        selected = process,
                        onSelect = { vm.setSetupProcess(it) },
                    )
                }
            }
        }

        SwitchRow(
            icon = Icons.Filled.Build,
            title = stringResource(R.string.supports),
            subtitle =
                if (config.supportEnabled) {
                    val style = config.supportStyle.replaceFirstChar { it.uppercaseChar() }
                    if (config.supportOnPlateOnly) {
                        stringResource(R.string.ps_supports_on_plate_only, style)
                    } else {
                        stringResource(R.string.ps_supports_on, style)
                    }
                } else {
                    stringResource(R.string.ps_supports_off)
                },
            checked = config.supportEnabled,
            onCheckedChange = { vm.setSupportEnabled(it) },
        )

        val isMoonrakerTarget =
            printer?.lanPrinter?.protocol == world.yemyat.slicepilot.cloud.PrinterProtocol.MOONRAKER
        if (!isMoonrakerTarget) {
            SwitchRow(
                icon = Icons.Filled.GridOn,
                title = stringResource(R.string.bed_leveling),
                subtitle =
                    if (bedLeveling) {
                        stringResource(R.string.ps_bed_leveling_on)
                    } else {
                        stringResource(R.string.ps_bed_leveling_off)
                    },
                checked = bedLeveling,
                onCheckedChange = { vm.setBedLeveling(it) },
            )
        }

        SettingsRow(
            icon = Icons.Filled.Tune,
            title = stringResource(R.string.advanced_settings),
            subtitle = advancedSummary(config),
            onClick = { showAdvanced = true },
        )
    }

    val sliceActionBar: @Composable (Modifier) -> Unit = { barModifier ->
        var towerFit by remember { mutableStateOf<PrimeTowerFit?>(null) }
        LaunchedEffect(
            mesh,
            modelTransform,
            poses,
            config,
            printer,
            setupProcess,
            quality,
            multiColourEnabled,
            amsSlotOverrides,
            spoolProfileOverrides,
            modelFilamentInfo,
        ) {
            towerFit = vm.checkPrimeTowerFit()
        }
        Column(
            modifier = barModifier,
            verticalArrangement = Arrangement.spacedBy(Space.xs),
        ) {
            val fit = towerFit
            if (fit != null && fit.status == PrimeTowerFitStatus.NoRoom) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFFFFF3E0),
                    border = BorderStroke(1.dp, Color(0xFFFFB74D)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Filled.WarningAmber,
                            contentDescription = null,
                            tint = Color(0xFFE65100),
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            stringResource(R.string.ps_prime_tower_no_room, Math.round(fit.towerW), Math.round(fit.towerD)),
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            color = Color(0xFF4E342E),
                        )
                    }
                }
            } else if (fit != null && fit.status == PrimeTowerFitStatus.WillShift) {
                val shiftMm = kotlin.math.hypot(fit.shiftDx.toDouble(), fit.shiftDy.toDouble())
                Row(
                    modifier = Modifier.padding(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Filled.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        stringResource(R.string.ps_prime_tower_will_shift, Math.round(shiftMm)),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val reason = blockReason
            if (reason != null) {
                Text(
                    reason,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 2.dp),
                )
            }
            BrandButton(
                text = stringResource(R.string.slice),
                onClick = {
                    when {
                        blockingTextWarnings.isNotEmpty() -> textFitGateOpen = true
                        vm.requiresProToSlice() -> paywallTrigger = "slice_text"
                        else -> vm.sliceFromSetup()
                    }
                },
                enabled = reason == null,
                icon = { Icon(Icons.Filled.ContentCut, null, tint = Color.White) },
                modifier = Modifier.fillMaxWidth(),
                height = ButtonSize.Large,
            )
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val widthClass = windowWidthClassFor(maxWidth)
        val isExpanded = shouldUseTwoPane(maxWidth)

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.print_setup), fontWeight = FontWeight.Bold) },
                    navigationIcon = {
                        // The flow's exit, not just a navigation: leaving asks about the model
                        // (see AppViewModel.leavePrintSetup) instead of leaving it stranded on Home.
                        IconButton(onClick = { vm.leavePrintSetup() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                        }
                    },
                )
            },
            bottomBar = {
                if (!isExpanded) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 3.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            sliceActionBar(
                                Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = MediumSingleColumnMaxWidth)
                                    .navigationBarsPadding()
                                    .padding(horizontal = Space.lg, vertical = Space.sm),
                            )
                        }
                    }
                }
            },
        ) { padding ->
            if (isExpanded) {
                // Material 3 Supporting Pane slicer workspace: large interactive 3D build plate on
                // the left paired with independently scrollable print settings and pinned Slice CTA
                // on the right.
                Box(
                    modifier =
                        Modifier
                            .padding(padding)
                            .fillMaxSize()
                            .navigationBarsPadding(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .widthIn(max = 1280.dp)
                                .padding(horizontal = Space.xl, vertical = Space.md),
                        horizontalArrangement = Arrangement.spacedBy(Space.lg),
                    ) {
                        Box(modifier = Modifier.weight(1.25f).fillMaxHeight()) {
                            plateCard(true, 420.dp)
                        }
                        Column(
                            modifier = Modifier.width(420.dp).fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(Space.md),
                        ) {
                            Column(
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(Space.md),
                            ) {
                                setupOptions()
                                Spacer(Modifier.height(Space.xs))
                            }
                            sliceActionBar(Modifier.fillMaxWidth())
                        }
                    }
                }
            } else {
                val previewHeight = if (widthClass == WindowWidthClass.Medium) 340.dp else 240.dp
                Box(
                    modifier = Modifier.padding(padding).fillMaxSize(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .widthIn(max = MediumSingleColumnMaxWidth)
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = Space.lg, vertical = Space.md),
                        verticalArrangement = Arrangement.spacedBy(Space.lg),
                    ) {
                        plateCard(false, previewHeight)
                        setupOptions()
                        Spacer(Modifier.height(Space.xs))
                    }
                }
            }
        }

    if (showAdvanced) {
        AdvancedSettingsSheet(
            vm = vm,
            onDismiss = { showAdvanced = false },
        )
    }

    if (showPartsSheet && parts.size > 1) {
        PartsSheet(
            parts = parts,
            poses = poses,
            selectedIndex = selectedPart.coerceIn(0, parts.lastIndex),
            skipped = skipped,
            onTogglePrint = { idx -> vm.setPartPrinted(idx, idx in skipped) },
            onSelectAll = { vm.setAllPartsPrinted(true) },
            onSelectNone = { vm.setAllPartsPrinted(false) },
            onArrange = { vm.arrangeParts(volume.first, volume.second) },
            onPosePart = { idx ->
                vm.selectPart(idx)
                showPartsSheet = false
                fullscreenTool = FullscreenTool.MOVE
            },
            onDismiss = { showPartsSheet = false },
        )
    }

        fullscreenTool?.let { initialTool ->
            PrintSetupFullscreen(
                vm = vm,
                controller = previewController,
                volume = volume,
                initialTool = initialTool,
                onClose = { fullscreenTool = null },
            )
        }

        if (textFitGateOpen) {
            AlertDialog(
                onDismissRequest = { textFitGateOpen = false },
                title = { Text(stringResource(R.string.text_won_t_print_as_shown)) },
                text = { Text(blockingTextWarnings.joinToString("\n\n")) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            textFitGateOpen = false
                            fullscreenTool = FullscreenTool.TEXT
                        },
                    ) { Text(stringResource(R.string.fix_text), fontWeight = FontWeight.SemiBold) }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            textFitGateOpen = false
                            if (vm.requiresProToSlice()) paywallTrigger = "slice_text" else vm.sliceFromSetup()
                        },
                    ) { Text(stringResource(R.string.slice_anyway)) }
                },
            )
        }

        val activePaywallTrigger = paywallTrigger
        if (activePaywallTrigger != null) {
            val fromSliceGate = activePaywallTrigger == "slice_text"
            ProPaywallSheet(
                trigger = activePaywallTrigger,
                fromSliceGate = fromSliceGate,
                stampCount = textStamps.count { it.text.isNotBlank() },
                onUnlockFreeEarlyAccess = {
                    vm.claimProEarlyAccess(activePaywallTrigger)
                    paywallTrigger = null
                    if (fromSliceGate) {
                        vm.sliceFromSetup()
                    }
                },
                onSliceWithoutText =
                    if (fromSliceGate) {
                        {
                            vm.clearTextStamps()
                            paywallTrigger = null
                            vm.sliceFromSetup()
                        }
                    } else {
                        null
                    },
                onDismiss = { paywallTrigger = null },
            )
        }
    }
}

/**
 * Direct one-tap shortcuts beneath the inline 3D build plate so Scale, Rotate, Mirror, Move, and
 * Face are immediately discoverable instead of hidden behind an unlabeled expand icon.
 */
@Composable
private fun QuickTransformStrip(
    pose: Pose,
    isMultiPart: Boolean,
    textStampCount: Int = 0,
    showTextProBadge: Boolean = false,
    onSelectTool: (FullscreenTool) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val scaleBadge: String? =
        if (pose.isScaled) {
            if (pose.isUniformScale) "${(pose.uniformScale * 100f).safeRoundToInt(100)}%" else stringResource(R.string.custom)
        } else {
            null
        }
    val isRotated = abs(pose.rotX) > 0.5f || abs(pose.rotY) > 0.5f || abs(pose.rotZ) > 0.5f
    val isMirrored = pose.mirrorX || pose.mirrorY || pose.mirrorZ
    val isMoved = !isMultiPart && (abs(pose.offsetX) > 0.1f || abs(pose.offsetY) > 0.1f)
    val isFaceChanged = pose.downFace()?.let { it != Face.BOTTOM } == true

    data class QuickToolItem(
        val tool: FullscreenTool,
        val icon: ImageVector,
        val label: String,
        val active: Boolean,
        val badge: String? = null,
    )

    val items =
        listOf(
            QuickToolItem(
                tool = FullscreenTool.TEXT,
                icon = Icons.Filled.TextFields,
                label = if (textStampCount > 0) stringResource(R.string.ps_tool_text_count, textStampCount) else stringResource(R.string.ps_tool_text),
                active = textStampCount > 0,
                badge = if (showTextProBadge && textStampCount == 0) "PRO" else null,
            ),
            QuickToolItem(
                tool = FullscreenTool.SCALE,
                icon = Icons.Filled.AspectRatio,
                label = if (scaleBadge != null) stringResource(R.string.ps_tool_scale_value, scaleBadge) else stringResource(R.string.scale),
                active = scaleBadge != null,
            ),
            QuickToolItem(
                tool = FullscreenTool.ROTATE,
                icon = Icons.Filled.Rotate90DegreesCw,
                label = stringResource(R.string.rotate),
                active = isRotated,
            ),
            QuickToolItem(
                tool = FullscreenTool.MIRROR,
                icon = Icons.Filled.Flip,
                label = stringResource(R.string.mirror),
                active = isMirrored,
            ),
            QuickToolItem(
                tool = FullscreenTool.MOVE,
                icon = Icons.Filled.OpenWith,
                label = stringResource(R.string.move),
                active = isMoved,
            ),
            QuickToolItem(
                tool = FullscreenTool.FACE,
                icon = Icons.Filled.Layers,
                label = stringResource(R.string.face),
                active = isFaceChanged,
            ),
        )

    // Keep all 6 tools visible without horizontal scrolling: 6-across on wide tablets/foldables,
    // 2 rows of 3 equal-width buttons on phones.
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val rows = if (maxWidth >= 560.dp) listOf(items) else items.chunked(3)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            rows.forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    rowItems.forEach { item ->
                        val containerColor =
                            if (item.active) {
                                scheme.primaryContainer
                            } else {
                                scheme.surfaceVariant.copy(alpha = 0.55f)
                            }
                        val contentColor =
                            if (item.active) {
                                scheme.onPrimaryContainer
                            } else {
                                scheme.onSurface
                            }
                        val borderColor =
                            if (item.active) {
                                LanternGold.copy(alpha = 0.55f)
                            } else {
                                scheme.outline.copy(alpha = 0.22f)
                            }
                        Surface(
                            onClick = { onSelectTool(item.tool) },
                            shape = RoundedCornerShape(10.dp),
                            color = containerColor,
                            contentColor = contentColor,
                            border = BorderStroke(1.dp, borderColor),
                            modifier = Modifier.weight(1f),
                        ) {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 36.dp)
                                        .padding(horizontal = 6.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    item.icon,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    item.label,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (item.active) FontWeight.Bold else FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (item.badge != null) {
                                    Spacer(Modifier.width(4.dp))
                                    Box(
                                        modifier =
                                            Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(LanternGold.copy(alpha = 0.24f))
                                                .border(0.75.dp, LanternGold.copy(alpha = 0.65f), RoundedCornerShape(4.dp))
                                                .padding(horizontal = 3.5.dp, vertical = 1.dp),
                                    ) {
                                        Text(
                                            text = item.badge,
                                            fontSize = 7.5.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = scheme.onSurface,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Small swatches for the spool colours a piece or plate prints in (nothing when empty). */
@Composable
private fun ColourDots(hexes: List<String>) {
    if (hexes.isEmpty()) return
    val outline = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        hexes.take(6).forEach { hex ->
            Box(
                Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(filamentColor(hex) ?: MaterialTheme.colorScheme.primary)
                    .border(1.dp, outline, CircleShape),
            )
        }
        if (hexes.size > 6) {
            Text("+${hexes.size - 6}", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Compact multi-part controls right beneath the 3D build plate so users can tap parts and watch
 * the gold highlight / skip state update live on the plate without scrolling past a wall of rows.
 */
@Composable
private fun InlinePlatePickerStrip(
    plates: List<world.yemyat.slicepilot.model.ThreeMFPlate>,
    plateColours: List<List<String>>,
    selectedPlateIndex: Int?,
    onSelectPlate: (Int?) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        HorizontalDivider(color = LanternGold.copy(alpha = 0.18f))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            BrandSectionLabel(stringResource(R.string.ps_model_plates))
            Text(
                pluralStringResource(R.plurals.ps_plates_count_suffix, plates.size, plates.size),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            plates.forEachIndexed { idx, plate ->
                val active = selectedPlateIndex == idx
                FilterChip(
                    selected = active,
                    onClick = { onSelectPlate(idx) },
                    label = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                "${plate.name} (${plate.partIndices.size})",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontSize = 12.sp,
                            )
                            ColourDots(plateColours.getOrElse(idx) { emptyList() })
                        }
                    },
                )
            }
            FilterChip(
                selected = selectedPlateIndex == null,
                onClick = { onSelectPlate(null) },
                label = { Text(stringResource(R.string.all), fontSize = 12.sp) },
            )
        }
    }
}

@Composable
private fun InlinePartsStrip(
    names: List<String>,
    /** Spool colours each piece prints in; empty when the print is single-colour. */
    partColours: List<List<String>>,
    selectedIndex: Int,
    skipped: Set<Int>,
    onSelect: (Int) -> Unit,
    onTogglePrint: (Int) -> Unit,
    onArrange: () -> Unit,
    onPose: () -> Unit,
    onManage: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val printingCount = names.indices.count { it !in skipped }
    val selectedPrinted = selectedIndex !in skipped
    val partFallbackName = stringResource(R.string.ps_part_n, selectedIndex + 1)
    val selectedName = names.getOrElse(selectedIndex) { partFallbackName }

    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        HorizontalDivider(color = LanternGold.copy(alpha = 0.18f))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            BrandSectionLabel(stringResource(R.string.parts))
            Text(
                stringResource(R.string.ps_count_of_total, printingCount, names.size),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onArrange,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Icon(Icons.Filled.AutoAwesomeMosaic, null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.arrange), fontSize = 12.sp)
            }
            TextButton(
                onClick = onManage,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text(stringResource(R.string.manage), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        val partListState = rememberLazyListState()
        LaunchedEffect(selectedIndex, names.size) {
            if (selectedIndex in names.indices) {
                partListState.animateScrollToItem(selectedIndex)
            }
        }
        LazyRow(
            state = partListState,
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(names) { index, name ->
                val isSelected = index == selectedIndex
                val isPrinted = index !in skipped
                val shape = RoundedCornerShape(Radius.sm)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier =
                        Modifier
                            .clip(shape)
                            .background(
                                when {
                                    isSelected -> scheme.secondaryContainer
                                    isPrinted -> scheme.surfaceVariant.copy(alpha = 0.55f)
                                    else -> scheme.surfaceVariant.copy(alpha = 0.28f)
                                },
                            ).border(
                                BorderStroke(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color =
                                        if (isSelected) {
                                            LanternGold
                                        } else {
                                            LanternGold.copy(alpha = 0.16f)
                                        },
                                ),
                                shape,
                            ).clickable { onSelect(index) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Box(
                        Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    !isPrinted -> scheme.outline.copy(alpha = 0.45f)
                                    isSelected -> LanternGold
                                    else -> MossGreen
                                },
                            ),
                    )
                    Text(
                        text = name,
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = if (isPrinted) scheme.onSurface else scheme.onSurfaceVariant,
                        textDecoration = if (isPrinted) TextDecoration.None else TextDecoration.LineThrough,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 140.dp),
                    )
                    ColourDots(partColours.getOrElse(index) { emptyList() })
                }
            }
        }

        // Quick action bar for the currently selected part: skip/include or jump into 3D pose.
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Radius.sm))
                    .background(scheme.surfaceVariant.copy(alpha = 0.48f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    selectedName,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        if (selectedPrinted) stringResource(R.string.ps_included_on_plate) else stringResource(R.string.skipped),
                        fontSize = 11.sp,
                        color = if (selectedPrinted) scheme.onSurfaceVariant else scheme.error,
                    )
                    ColourDots(partColours.getOrElse(selectedIndex) { emptyList() })
                }
            }
            Surface(
                onClick = { onTogglePrint(selectedIndex) },
                shape = RoundedCornerShape(10.dp),
                color = if (selectedPrinted) scheme.surface else scheme.errorContainer,
                border = BorderStroke(1.dp, LanternGold.copy(alpha = 0.22f)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        if (selectedPrinted) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = if (selectedPrinted) scheme.onSurface else scheme.onErrorContainer,
                    )
                    Text(
                        if (selectedPrinted) stringResource(R.string.skip) else stringResource(R.string.ps_include),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (selectedPrinted) scheme.onSurface else scheme.onErrorContainer,
                    )
                }
            }
            Surface(
                onClick = onPose,
                shape = RoundedCornerShape(10.dp),
                color = scheme.primaryContainer,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        Icons.Filled.OpenWith,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = scheme.onPrimaryContainer,
                    )
                    Text(
                        stringResource(R.string.pose),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onPrimaryContainer,
                    )
                }
            }
        }
    }
}

/**
 * Full checklist for multi-part models (bulk All/None, dimensions per part, Auto-arrange, and
 * direct jump into 3D Pose for any part).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PartsSheet(
    parts: List<world.yemyat.slicepilot.model.MeshPart>,
    poses: List<Pose>?,
    selectedIndex: Int,
    skipped: Set<Int>,
    onTogglePrint: (Int) -> Unit,
    onSelectAll: () -> Unit,
    onSelectNone: () -> Unit,
    onArrange: () -> Unit,
    onPosePart: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val printing = parts.indices.count { it !in skipped }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = scheme.surface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = Space.lg, vertical = Space.sm),
            verticalArrangement = Arrangement.spacedBy(Space.md),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.parts), style = MaterialTheme.typography.titleLarge)
                    Text(
                        stringResource(R.string.ps_parts_will_print, printing, parts.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onSelectAll, enabled = printing != parts.size) {
                    Text(stringResource(R.string.all))
                }
                TextButton(onClick = onSelectNone, enabled = printing != 0) {
                    Text(stringResource(R.string.none))
                }
            }

            BrandButton(
                text = stringResource(R.string.auto_arrange_on_plate),
                onClick = onArrange,
                role = ButtonRole.Tonal,
                icon = { Icon(Icons.Filled.AutoAwesomeMosaic, null, modifier = Modifier.size(18.dp)) },
                height = ButtonSize.Small,
                modifier = Modifier.fillMaxWidth(),
            )

            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(parts) { index, part ->
                    val printed = index !in skipped
                    val isSelected = index == selectedIndex
                    val dims =
                        remember(part, poses, index) {
                            val pose = poses?.getOrNull(index) ?: Pose()
                            part.dimensionsMm(pose)
                        }
                    val shape = RoundedCornerShape(Radius.sm)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(shape)
                                .background(
                                    if (printed) scheme.surfaceVariant.copy(alpha = 0.45f) else scheme.surfaceVariant.copy(alpha = 0.2f),
                                ).border(
                                    BorderStroke(
                                        width = if (isSelected) 1.5.dp else 1.dp,
                                        color = if (isSelected) LanternGold else LanternGold.copy(alpha = 0.14f),
                                    ),
                                    shape,
                                ).toggleable(
                                    value = printed,
                                    role = Role.Checkbox,
                                    onValueChange = { onTogglePrint(index) },
                                ).padding(start = 10.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    ) {
                        Checkbox(checked = printed, onCheckedChange = null)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                part.name,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = if (printed) scheme.onSurface else scheme.onSurfaceVariant,
                                textDecoration = if (printed) TextDecoration.None else TextDecoration.LineThrough,
                            )
                            Text(
                                "${dims[0].format1()} × ${dims[1].format1()} × ${dims[2].format1()} mm",
                                fontSize = 11.sp,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            onClick = { onPosePart(index) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(stringResource(R.string.pose), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            BrandButton(
                text = stringResource(R.string.done),
                onClick = onDismiss,
                role = ButtonRole.Primary,
                height = ButtonSize.Medium,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(Space.xs))
        }
    }
}

@Composable
private fun AmsFilamentMapSection(
    assignments: List<ResolvedFilamentAssignment>,
    /** Multi-plate files: the plates each filament index is used on. */
    plateNamesByFilament: Map<Int, List<String>>,
    /** The plate being sliced (name, filament indices it uses); null for all plates / one plate. */
    currentPlate: Pair<String, Set<Int>>?,
    reportedTrays: List<world.yemyat.slicepilot.cloud.LoadedTray>,
    hasCustomMapping: Boolean,
    isLocalWithoutTrays: Boolean,
    onSelectSlot: (Int, FilamentSlot) -> Unit,
    profileOptionsFor: (String) -> List<String>,
    profileLabel: (String) -> String,
    onSelectProfile: (world.yemyat.slicepilot.cloud.LoadedTray, String) -> Unit,
    onAutoMatch: () -> Unit,
    onEnterAccessCode: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val slots = remember(reportedTrays) { MultiColourMapping.availableSlots(reportedTrays) }
    val trayBySlot = remember(reportedTrays) { reportedTrays.associateBy { FilamentSlot(it.canvasId, it.trayId) } }
    val multiCanvas = remember(slots) { slots.map { it.canvasId }.distinct().size > 1 }
    val visibleRows = remember(assignments) { assignments.filter { it.used }.ifEmpty { assignments } }

    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrandSectionLabel(stringResource(R.string.ps_ams_filament_map))
            Spacer(Modifier.width(6.dp))
            Text(
                pluralStringResource(R.plurals.ps_colours_count_suffix, visibleRows.size, visibleRows.size),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (hasCustomMapping && reportedTrays.isNotEmpty()) {
                TextButton(
                    onClick = onAutoMatch,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text(stringResource(R.string.auto_match), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (visibleRows.size > slots.size) {
            Text(
                pluralStringResource(R.plurals.ps_more_colours_than_slots, visibleRows.size, visibleRows.size, slots.size),
                fontSize = 12.sp,
                color = scheme.onSurfaceVariant,
            )
        }

        visibleRows.forEach { assignment ->
            var menuOpen by remember(assignment.modelIndex) { mutableStateOf(false) }
            val modelDot = filamentColor(assignment.modelColorHex) ?: scheme.primary
            val spoolDot = filamentColor(assignment.spoolColorHex) ?: modelDot
            val slotTag = MultiColourMapping.formatSlotTag(assignment.slot, multiCanvas)
            val tray = trayBySlot[assignment.slot]
            val spoolWord = stringResource(R.string.ps_spool)
            val slotSummary =
                if (tray != null) {
                    "$slotTag \u00b7 ${tray.type.ifBlank { tray.name.ifBlank { spoolWord } }}"
                } else {
                    stringResource(R.string.ps_slot_n_type, assignment.slot.trayId + 1, assignment.spoolType)
                }

            // A colour the plate being sliced does not use is still mappable, just faded.
            val onThisPlate = currentPlate == null || assignment.modelIndex in currentPlate.second
            val usedOn = plateNamesByFilament[assignment.modelIndex].orEmpty()
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .alpha(if (onThisPlate) 1f else 0.5f)
                        .clip(RoundedCornerShape(Radius.sm))
                        .background(scheme.surfaceVariant.copy(alpha = 0.45f))
                        .border(1.dp, LanternGold.copy(alpha = 0.16f), RoundedCornerShape(Radius.sm))
                        .clickable { menuOpen = true }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(modelDot)
                        .border(1.dp, scheme.outline.copy(alpha = 0.35f), CircleShape),
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.ps_colour_n, assignment.modelIndex + 1),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        when {
                            !onThisPlate -> stringResource(R.string.ps_not_on_plate, assignment.modelType, currentPlate?.first.toString())
                            usedOn.isNotEmpty() -> "${assignment.modelType} \u00b7 ${usedOn.joinToString(", ")}"
                            else -> assignment.modelType
                        },
                        fontSize = 11.sp,
                        color = scheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = scheme.onSurfaceVariant,
                )
                Box {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = scheme.surface,
                        border = BorderStroke(1.dp, LanternGold.copy(alpha = 0.25f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(spoolDot)
                                    .border(1.dp, scheme.outline.copy(alpha = 0.35f), CircleShape),
                            )
                            Text(
                                slotSummary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onSurface,
                                maxLines = 1,
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                    ) {
                        slots.forEach { candidate ->
                            val ct = trayBySlot[candidate]
                            val tag = MultiColourMapping.formatSlotTag(candidate, multiCanvas)
                            val cDot = filamentColor(ct?.colorHex)
                            val label =
                                if (ct != null) {
                                    "$tag \u00b7 ${ct.type.ifBlank { ct.name.ifBlank { spoolWord } }}"
                                } else {
                                    stringResource(R.string.ps_slot_n, candidate.trayId + 1)
                                }
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        if (cDot != null) {
                                            Box(
                                                Modifier
                                                    .size(14.dp)
                                                    .clip(CircleShape)
                                                    .background(cDot)
                                                    .border(1.dp, scheme.outline.copy(alpha = 0.35f), CircleShape),
                                            )
                                        }
                                        Text(
                                            label,
                                            fontWeight = if (candidate == assignment.slot) FontWeight.Bold else FontWeight.Normal,
                                        )
                                    }
                                },
                                onClick = {
                                    menuOpen = false
                                    onSelectSlot(assignment.modelIndex, candidate)
                                },
                            )
                        }
                    }
                }
            }
        }

        // One Filament profile row per spool the map uses: a tray only reports its type, so
        // "PETG" could be Rapid PETG, PETG HF, ... and the preset it slices with is a guess.
        val usedSpools =
            visibleRows
                .mapNotNull { a -> trayBySlot[a.slot]?.let { it to a.preset } }
                .distinctBy { (t, _) -> FilamentSlot(t.canvasId, t.trayId) }
        usedSpools.forEach { (tray, preset) ->
            key(tray.canvasId, tray.trayId) {
                val type = tray.type.ifBlank { tray.name }
                val options = remember(type) { profileOptionsFor(type) }
                if (options.size > 1) {
                    DropdownRow(
                        label =
                            stringResource(
                                R.string.ps_slot_filament_profile,
                                MultiColourMapping.formatSlotTag(FilamentSlot(tray.canvasId, tray.trayId), multiCanvas),
                            ),
                        options = options.map { MenuOption(profileLabel(it), it) },
                        selected = preset,
                        onSelect = { onSelectProfile(tray, it) },
                    )
                }
            }
        }

        if (isLocalWithoutTrays) {
            Text(
                stringResource(R.string.the_printer_didn_t_report_its_loaded_ams_spools),
                fontSize = 12.sp,
                color = scheme.onSurfaceVariant,
            )
            TextButton(
                onClick = onEnterAccessCode,
                contentPadding = PaddingValues(0.dp),
            ) {
                Text(stringResource(R.string.enter_the_printer_s_access_code_to_load_its_spoo), fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun WarningBanner(
    title: String,
    detail: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.Warning,
                    null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onErrorContainer)
                    Text(detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
            if (actionLabel != null && onAction != null) {
                Button(
                    onClick = onAction,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.onErrorContainer,
                            contentColor = MaterialTheme.colorScheme.errorContainer,
                        ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Icon(Icons.Filled.FitScreen, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(actionLabel, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

fun printVolumeForProfile(
    context: android.content.Context,
    profileName: String,
): Triple<Float, Float, Float>? =
    world.yemyat.slicepilot.model.BundledProfileCatalog.printVolumeFor(context, profileName)

fun extruderCountForProfile(
    context: android.content.Context,
    profileName: String,
): Int =
    world.yemyat.slicepilot.model.BundledProfileCatalog.extruderCountFor(context, profileName)

private typealias Pose = world.yemyat.slicepilot.preview.ModelTransform
private typealias Face = world.yemyat.slicepilot.preview.ModelTransform.Face

private enum class FullscreenTool(
    @androidx.annotation.StringRes val labelRes: Int,
) {
    TEXT(R.string.ps_tool_text),
    SCALE(R.string.scale),
    ROTATE(R.string.rotate),
    MIRROR(R.string.mirror),
    MOVE(R.string.move),
    FACE(R.string.face),
}

@Composable
private fun PrintSetupFullscreen(
    vm: AppViewModel,
    controller: world.yemyat.slicepilot.preview.ModelPreviewView,
    volume: Triple<Float, Float, Float>,
    initialTool: FullscreenTool = FullscreenTool.SCALE,
    onClose: () -> Unit,
) {
    // One source of truth: the pose the app is actually using. The first version
    // of this sheet kept its own mx/my/mz booleans, so a change the renderer refused
    // still lit the chip up, and the angles had no place on screen at all — which is how
    // a model could end up saved as rot=(270, 720, 630) with nobody able to see it.
    val mesh by vm.mesh.collectAsStateWithLifecycle()
    val allPoses by vm.partPoses.collectAsStateWithLifecycle()
    val skipped by vm.partsSkipped.collectAsStateWithLifecycle()
    val selected by vm.selectedPart.collectAsStateWithLifecycle()
    val wholeModelTransform by vm.modelTransform.collectAsStateWithLifecycle()
    val darkTheme by vm.themeDark.collectAsStateWithLifecycle()
    val textStamps by vm.textStamps.collectAsStateWithLifecycle()
    val selectedTextStampId by vm.selectedTextStampId.collectAsStateWithLifecycle()
    val textFits by vm.textFits.collectAsStateWithLifecycle()
    val textWarnings =
        remember(textStamps, textFits, allPoses, wholeModelTransform) {
            textStamps.associate { stamp ->
                stamp.id to
                    TextFitAdvice.warnings(stamp, textFits[stamp.id], vm.textStampWorldNormalZ(stamp))
            }
        }
    val amsOverrides by vm.amsSlotOverrides.collectAsStateWithLifecycle()
    val modelFilamentInfo by vm.modelFilamentInfo.collectAsStateWithLifecycle()
    val multiColourEnabled by vm.multiColourEnabled.collectAsStateWithLifecycle()
    val amsColorsHex =
        remember(amsOverrides, modelFilamentInfo, multiColourEnabled) {
            vm.activeMultiColourAssignments().map { it.spoolColorHex }
        }
    val parts = mesh?.partsForRendering.orEmpty()

    /**
     * The pose this sheet owns. A file that is laid out piece by piece is posed piece by
     * piece, so these controls drive the piece the Pieces list picked: the renderer gives
     * every piece its own matrix and ignores the single whole-model transform, which meant
     * the buttons here moved the readout and left the plate alone. A single-piece file (and a
     * multi-part one nobody has laid out yet) still poses the whole model — observed via
     * [vm.modelTransform] so Face/Mirror/Scale/Orientation chips recompose immediately on every tap.
     */
    val wholePose = wholeModelTransform.toPreviewTransform()
    val partPose: Pose? =
        allPoses?.takeIf { it.size == parts.size && parts.size > 1 }?.getOrNull(selected)
    val pose: Pose = partPose ?: wholePose
    val partTitle: String? = if (partPose == null) null else parts.getOrNull(selected)?.name
    val activeHalves: Triple<Float, Float, Float> =
        if (partPose != null) {
            parts.getOrNull(selected)?.let { Triple(it.halfX, it.halfY, it.halfZ) } ?: Triple(0f, 0f, 0f)
        } else {
            mesh?.let {
                Triple((it.maxX - it.minX) / 2f, (it.maxY - it.minY) / 2f, (it.maxZ - it.minZ) / 2f)
            } ?: Triple(0f, 0f, 0f)
        }
    val activeDimensions: FloatArray =
        pose.dimensionsMm(activeHalves.first, activeHalves.second, activeHalves.third)
    var activeTool by remember(initialTool) { mutableStateOf(initialTool) }
    var aspectLocked by remember(selected, partPose != null) { mutableStateOf(pose.isUniformScale) }
    var error by remember { mutableStateOf<String?>(null) }
    val step = 5f
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(error) {
        if (error != null) {
            delay(2200)
            error = null
        }
    }

    fun suggestedTextSizeMm(): Float {
        val minSpan = min(activeDimensions[0], activeDimensions[1]).coerceAtLeast(10f)
        return (minSpan * 0.28f).coerceIn(5f, 18f)
    }

    // Entering Text mode never adds a stamp by itself: text is only placed by "+ Add" or a tap on
    // the model. Tap-to-place surface raycasting is enabled only while Text mode is active.
    DisposableEffect(activeTool, controller) {
        if (activeTool == FullscreenTool.TEXT) {
            controller.setOnSurfaceTapListener { hit ->
                val activeId = vm.selectedTextStampId.value ?: vm.textStamps.value.lastOrNull()?.id
                if (activeId != null) {
                    vm.moveTextStampToHit(activeId, hit)
                } else {
                    vm.addTextStampFromHit(hit, defaultText = "TEXT", suggestedSizeMm = suggestedTextSizeMm())
                }
            }
        } else {
            controller.setOnSurfaceTapListener(null)
        }
        onDispose {
            controller.setOnSurfaceTapListener(null)
        }
    }

    BackHandler(enabled = true) { onClose() }

    // The 3D viewport uses a light background; keep system bar icons dark while fullscreen
    // is shown so clock/battery and gesture pill remain legible even in dark theme.
    val view = LocalView.current
    DisposableEffect(view, darkTheme) {
        val window = view.context.findActivity()?.window
        val insetsController = window?.let { WindowCompat.getInsetsController(it, view) }
        insetsController?.isAppearanceLightStatusBars = true
        insetsController?.isAppearanceLightNavigationBars = true
        onDispose {
            insetsController?.isAppearanceLightStatusBars = !darkTheme
            insetsController?.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    /** Pose the selected piece, or say why the plate could not hold it. */
    fun applyToPart(next: Pose?) {
        val m = mesh ?: return
        val all = allPoses ?: return
        val label = parts.getOrNull(selected)?.name ?: context.getString(R.string.ps_part_n, selected + 1)
        if (next == null) {
            error = context.getString(R.string.ps_part_cant_pose, label)
            return
        }
        val updated = all.mapIndexed { i, current -> if (i == selected) next else current }
        val included = List(parts.size) { it !in skipped }
        if (!PartPlacement.fits(m, updated, included, volume.first, volume.second, volume.third)) {
            error = context.getString(R.string.ps_part_doesnt_fit_pose, label)
            return
        }
        vm.setPartPose(selected, next)
    }

    /** Resize the selected piece: clamps offset inward and allows shrinking oversized parts. */
    fun applyScaleToPart(candidate: Pose?) {
        val m = mesh ?: return
        val all = allPoses ?: return
        val part = parts.getOrNull(selected) ?: return
        val current = all.getOrNull(selected) ?: return
        val label = part.name
        if (candidate == null) {
            error = context.getString(R.string.ps_part_cant_resize, label)
            return
        }
        val resolved =
            current.resolveResize(
                candidate = candidate,
                halfX = part.halfX,
                halfY = part.halfY,
                halfZ = part.halfZ,
                plateW = volume.first,
                plateH = volume.second,
                plateZ = volume.third,
            )
        if (resolved == null) {
            error = context.getString(R.string.ps_part_doesnt_fit_size, label)
            return
        }
        val updated = all.mapIndexed { i, existing -> if (i == selected) resolved else existing }
        val included = List(parts.size) { it !in skipped }
        val fitsPlate = PartPlacement.fits(m, updated, included, volume.first, volume.second, volume.third)
        if (!fitsPlate) {
            val (curW, curD) = PartPlacement.unionFootprint(parts, all, included)
            val curH = PartPlacement.printedHeightMm(parts, all, skipped)
            val (nextW, nextD) = PartPlacement.unionFootprint(parts, updated, included)
            val nextH = PartPlacement.printedHeightMm(parts, updated, skipped)
            val shrinkingOk =
                nextW <= max(volume.first, curW) + 0.05f &&
                    nextD <= max(volume.second, curD) + 0.05f &&
                    nextH <= max(volume.third, curH) + 0.05f
            if (!shrinkingOk) {
                error = context.getString(R.string.ps_part_doesnt_fit_size, label)
                return
            }
        }
        vm.setPartPose(selected, resolved)
    }

    /** Ask the renderer for a whole-model pose and publish the one it accepted. */
    fun applyToModel(
        applied: Boolean,
        failMessage: String = context.getString(R.string.ps_pose_doesnt_fit),
    ) {
        if (!applied) {
            error = failMessage
            return
        }
        vm.setModelTransform(controller.modelTransform())
    }

    /**
     * One Rotate / Mirror / Move / Face button with two meanings: the selected piece when the
     * file has a per-piece layout, the whole model when it has none.
     */
    fun applyPose(
        onPart: (Pose) -> Pose?,
        onModel: () -> Boolean,
    ) {
        val current = partPose
        if (current != null) applyToPart(onPart(current)) else applyToModel(onModel())
    }

    fun applyUniformScale(factor: Float) {
        val current = partPose
        if (current != null) {
            applyScaleToPart(current.scaled(factor))
        } else {
            applyToModel(
                controller.scaleModel(factor),
                failMessage = context.getString(R.string.ps_model_doesnt_fit_size),
            )
        }
    }

    fun applyProportionalScale(ratio: Float) {
        if (!ratio.isFinite() || ratio <= 0f) return
        val current = partPose
        if (current != null) {
            applyScaleToPart(current.scaled(current.scaleX * ratio, current.scaleY * ratio, current.scaleZ * ratio))
        } else {
            applyToModel(
                controller.scaleModel(
                    wholePose.scaleX * ratio,
                    wholePose.scaleY * ratio,
                    wholePose.scaleZ * ratio,
                ),
                failMessage = context.getString(R.string.ps_model_doesnt_fit_size),
            )
        }
    }

    fun applyAxisDimension(
        worldAxis: Char,
        targetMm: Float,
        uniform: Boolean,
    ) {
        val current = partPose
        if (current != null) {
            val part = parts.getOrNull(selected) ?: return
            applyScaleToPart(
                current.scaledToWorldDimension(
                    worldAxis = worldAxis,
                    targetMm = targetMm,
                    halfX = part.halfX,
                    halfY = part.halfY,
                    halfZ = part.halfZ,
                    uniform = uniform,
                ),
            )
        } else {
            applyToModel(
                controller.scaleModelToDimension(worldAxis, targetMm, uniform),
                failMessage = context.getString(R.string.ps_model_doesnt_fit_size),
            )
        }
    }

    fun applyFitToPlate() {
        val current = partPose
        if (current != null) {
            val part = parts.getOrNull(selected) ?: return
            val fitted =
                current.fitToPlate(
                    part.halfX,
                    part.halfY,
                    part.halfZ,
                    volume.first,
                    volume.second,
                    volume.third,
                )
            applyScaleToPart(fitted)
        } else {
            applyToModel(
                controller.fitModelToPlate(),
                failMessage = context.getString(R.string.ps_couldnt_fit_model),
            )
        }
    }

    /**
     * The four Move arrows. A direction here is a *screen* direction, and the preview's camera
     * is what turns it into plate millimetres, so the piece follows the arrow however the plate
     * is orbited. The arrows used to add to the plate's own +X/-X/+Y/-Y, which only lined up
     * with the arrow from one camera angle - see OrbitCamera.plateDelta.
     */
    fun move(direction: ScreenDirection) {
        val current = partPose
        if (current == null) {
            applyToModel(controller.nudgeScreen(direction, step))
            return
        }
        val (dx, dy) = controller.screenDelta(direction, step)
        applyToPart(current.nudged(dx, dy))
    }

    // Render directly inside the edge-to-edge Activity window rather than a Dialog so system
    // bar insets (status bar at top, gesture/3-button navigation bar at bottom) match the real
    // window frame on every Android version without Dialog window clipping or offset quirks.
    // Registering a pointerInput node on the overlay cards stops sibling hit-testing from
    // falling through gaps into the GLSurfaceView behind them while keeping child clicks and
    // LazyRow horizontal scrolling untouched.
    val blockBackgroundTouches =
        Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent(PointerEventPass.Main)
                }
            }
        }

    Box(Modifier.fillMaxSize().background(Color(0xFF1A1C20))) {
        SharedAndroidView(
            view = controller,
            modifier = Modifier.fillMaxSize(),
        )

        // Top bar: pose readout + close, inset-safe so it never sits under the status bar.
        Column(
            modifier =
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .windowInsetsPadding(
                        WindowInsets.statusBars
                            .union(WindowInsets.displayCutout)
                            .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                    ).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().then(blockBackgroundTouches),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OrientationCard(
                    pose = pose,
                    dimensionsMm = activeDimensions,
                    title = partTitle,
                    modifier = Modifier.weight(1f),
                )
                FilledIconButton(
                    onClick = onClose,
                    colors =
                        IconButtonDefaults.filledIconButtonColors(
                            containerColor = Color.White.copy(alpha = 0.90f),
                            contentColor = Color(0xFF1A1C20),
                        ),
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(Icons.Filled.Close, stringResource(R.string.close))
                }
            }

            error?.let { msg ->
                Surface(
                    color = Color(0xFFB3261E),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Text(
                        msg,
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }
        }

        // Bottom tool dock: one active tool at a time so the 3D plate stays unobstructed,
        // with Reset clearly readable on the dark dock surface.
        Surface(
            color = Color(0xE81C2026),
            shape = RoundedCornerShape(Radius.lg),
            border = BorderStroke(1.dp, LanternGold.copy(alpha = 0.25f)),
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .imePadding()
                    .windowInsetsPadding(
                        WindowInsets.navigationBars
                            .union(WindowInsets.displayCutout)
                            .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                    ).padding(horizontal = 16.dp, vertical = 12.dp)
                    .then(blockBackgroundTouches),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // For multi-part models, let users switch parts, skip/include, and auto-arrange
                // right inside fullscreen without closing the 3D editor.
                if (parts.size > 1) {
                    val activeIdx = selected.coerceIn(0, parts.lastIndex)
                    val activePrinted = activeIdx !in skipped
                    val partListState = rememberLazyListState()
                    LaunchedEffect(activeIdx, parts.size) {
                        partListState.animateScrollToItem(activeIdx)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LazyRow(
                            state = partListState,
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            itemsIndexed(parts) { index, part ->
                                val isSel = index == activeIdx
                                val isPrinted = index !in skipped
                                val pillShape = RoundedCornerShape(10.dp)
                                Box(
                                    modifier =
                                        Modifier
                                            .heightIn(min = 36.dp)
                                            .clip(pillShape)
                                            .background(
                                                when {
                                                    isSel -> LanternGold
                                                    isPrinted -> Color.White.copy(alpha = 0.14f)
                                                    else -> Color.White.copy(alpha = 0.06f)
                                                },
                                            ).clickable { vm.selectPart(index) }
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        part.name,
                                        color =
                                            when {
                                                isSel -> Color(0xFF1A1C20)
                                                isPrinted -> Color.White
                                                else -> Color.White.copy(alpha = 0.45f)
                                            },
                                        fontSize = 12.sp,
                                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                        textDecoration = if (isPrinted) TextDecoration.None else TextDecoration.LineThrough,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 120.dp),
                                    )
                                }
                            }
                        }
                        IconButton(
                            onClick = { vm.setPartPrinted(activeIdx, !activePrinted) },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                if (activePrinted) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                                contentDescription = if (activePrinted) stringResource(R.string.skip_part) else stringResource(R.string.ps_include_part),
                                tint = if (activePrinted) Color.White else Color(0xFFFFB49E),
                                modifier = Modifier.size(19.dp),
                            )
                        }
                        IconButton(
                            onClick = { vm.arrangeParts(volume.first, volume.second) },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                Icons.Filled.AutoAwesomeMosaic,
                                contentDescription = stringResource(R.string.auto_arrange_parts),
                                tint = Color.White,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier =
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(Radius.sm))
                                .background(Color.White.copy(alpha = 0.08f))
                                .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        FullscreenTool.values().forEach { tool ->
                            val active = tool == activeTool
                            Box(
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .heightIn(min = 38.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (active) Color.White else Color.Transparent)
                                        .clickable { activeTool = tool }
                                        .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                BasicText(
                                    stringResource(tool.labelRes),
                                    modifier = Modifier.padding(horizontal = 2.dp),
                                    style =
                                        TextStyle(
                                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                            color = if (active) Color(0xFF1A1C20) else Color.White.copy(alpha = 0.80f),
                                        ),
                                    maxLines = 1,
                                    softWrap = false,
                                    autoSize = TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = 11.sp, stepSize = 0.5.sp),
                                )
                            }
                        }
                    }
                    // An icon, not the word: "Zurücksetzen" / "Réinitialiser" left the six tabs too
                    // little room and clipped their labels.
                    IconButton(
                        onClick = {
                            error = null
                            if (activeTool == FullscreenTool.TEXT) {
                                vm.clearTextStamps()
                                return@IconButton
                            }
                            val current = partPose
                            if (current != null) {
                                // Back to where the file authored this piece, not to the plate centre.
                                applyToPart(parts.getOrNull(selected)?.poseAt(volume.first, volume.second))
                            } else {
                                controller.resetModelTransform()
                                vm.resetModelTransform()
                            }
                        },
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.reset),
                            tint = Color(0xFFFFB49E),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                when (activeTool) {
                    FullscreenTool.FACE -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                FaceChip(Face.BOTTOM, pose, Modifier.weight(1f)) {
                                    applyPose({ it.forFace(Face.BOTTOM) }) { controller.setFaceDown(Face.BOTTOM) }
                                }
                                FaceChip(Face.TOP, pose, Modifier.weight(1f)) {
                                    applyPose({ it.forFace(Face.TOP) }) { controller.setFaceDown(Face.TOP) }
                                }
                                FaceChip(Face.FRONT, pose, Modifier.weight(1f)) {
                                    applyPose({ it.forFace(Face.FRONT) }) { controller.setFaceDown(Face.FRONT) }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                FaceChip(Face.BACK, pose, Modifier.weight(1f)) {
                                    applyPose({ it.forFace(Face.BACK) }) { controller.setFaceDown(Face.BACK) }
                                }
                                FaceChip(Face.LEFT, pose, Modifier.weight(1f)) {
                                    applyPose({ it.forFace(Face.LEFT) }) { controller.setFaceDown(Face.LEFT) }
                                }
                                FaceChip(Face.RIGHT, pose, Modifier.weight(1f)) {
                                    applyPose({ it.forFace(Face.RIGHT) }) { controller.setFaceDown(Face.RIGHT) }
                                }
                            }
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(LanternGold.copy(alpha = 0.20f))
                                        .border(1.dp, LanternGold.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                                        .clickable {
                                            val m = mesh ?: return@clickable
                                            val result =
                                                world.yemyat.slicepilot.preview.AutoOrientSolver.solve(
                                                    mesh = m,
                                                    partIndex = if (partPose != null) selected else null,
                                                    currentTransform = pose,
                                                )
                                            if (result != null) {
                                                applyPose(
                                                    onPart = {
                                                        it.copy(
                                                            rotX = result.rotX,
                                                            rotY = result.rotY,
                                                            rotZ = result.rotZ,
                                                        ).normalized()
                                                    },
                                                    onModel = {
                                                        controller.setOrientation(
                                                            result.rotX,
                                                            result.rotY,
                                                            result.rotZ,
                                                        )
                                                    },
                                                )
                                            }
                                        }.padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        Icons.Filled.AutoAwesome,
                                        contentDescription = stringResource(R.string.auto_orient_flat_base),
                                        tint = LanternGold,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        stringResource(R.string.auto_orient_best_flat_base),
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }

                    FullscreenTool.ROTATE -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            listOf("X" to 'x', "Y" to 'y', "Z" to 'z').forEach { (label, axis) ->
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    RotateButton(label) {
                                        applyPose({ it.rotated(axis) }) { controller.rotateModel(axis) }
                                    }
                                    Text(
                                        "$label +90°",
                                        color = Color.White.copy(alpha = 0.85f),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }

                    FullscreenTool.SCALE -> {
                        val fitPose =
                            remember(pose, activeHalves, volume) {
                                pose.fitToPlate(
                                    activeHalves.first,
                                    activeHalves.second,
                                    activeHalves.third,
                                    volume.first,
                                    volume.second,
                                    volume.third,
                                )
                            }
                        val maxFitPct =
                            remember(fitPose, pose) {
                                val fp = fitPose ?: return@remember 200f
                                if (pose.isUniformScale) fp.scaleX * 100f else fp.uniformScale * 100f
                            }
                        ScaleToolPanel(
                            pose = pose,
                            dimensionsMm = activeDimensions,
                            aspectLocked = aspectLocked,
                            maxFitPct = maxFitPct,
                            onToggleAspectLock = { aspectLocked = !aspectLocked },
                            onUniformScale = { factor -> applyUniformScale(factor) },
                            onProportionalScale = { ratio -> applyProportionalScale(ratio) },
                            onAxisDimensionMm = { axis, mm -> applyAxisDimension(axis, mm, aspectLocked) },
                            onFitToPlate = { applyFitToPlate() },
                        )
                    }

                    FullscreenTool.MIRROR -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MirrorChip(stringResource(R.string.ps_mirror_axis, "X"), pose.mirrorX, Modifier.weight(1f)) {
                                applyPose({ it.mirrored('x') }) { controller.toggleMirror('x') }
                            }
                            MirrorChip(stringResource(R.string.ps_mirror_axis, "Y"), pose.mirrorY, Modifier.weight(1f)) {
                                applyPose({ it.mirrored('y') }) { controller.toggleMirror('y') }
                            }
                            MirrorChip(stringResource(R.string.ps_mirror_axis, "Z"), pose.mirrorZ, Modifier.weight(1f)) {
                                applyPose({ it.mirrored('z') }) { controller.toggleMirror('z') }
                            }
                        }
                    }

                    FullscreenTool.MOVE -> {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            MoveButton(Icons.Filled.ArrowUpward, stringResource(R.string.ps_move_up)) { move(ScreenDirection.UP) }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MoveButton(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.ps_move_left)) { move(ScreenDirection.LEFT) }
                                Text(
                                    "${step.toInt()} mm",
                                    color = Color.White.copy(alpha = 0.72f),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                MoveButton(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.ps_move_right)) { move(ScreenDirection.RIGHT) }
                            }
                            MoveButton(Icons.Filled.ArrowDownward, stringResource(R.string.ps_move_down)) { move(ScreenDirection.DOWN) }
                        }
                    }

                    FullscreenTool.TEXT -> {
                        TextEngraveToolPanel(
                            stamps = textStamps,
                            selectedId = selectedTextStampId,
                            warnings = textWarnings,
                            amsColorsHex = amsColorsHex,
                            onSelectStamp = { vm.selectTextStamp(it) },
                            onAddStamp = {
                                val preferredPart = if (partPose != null) selected else -1
                                val hit = controller.defaultTopSurfaceHit(preferredPart)
                                if (hit != null) {
                                    vm.addTextStampFromHit(
                                        hit = hit,
                                        defaultText = "TEXT",
                                        suggestedSizeMm = suggestedTextSizeMm(),
                                    )
                                }
                            },
                            onDeleteStamp = { vm.removeTextStamp(it) },
                            onUpdateStamp = { id, fn -> vm.updateTextStamp(id, fn) },
                        )
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

/**
 * Says out loud what the model is doing: the angles behind the pose and the footprint the
 * plate has to hold. This is the readout that was missing when preview and slice disagreed
 * — the numbers now come from the same pose both of them use.
 */
@Composable
private fun OrientationCard(
    pose: Pose,
    dimensionsMm: FloatArray,
    title: String? = null,
    modifier: Modifier = Modifier,
) {
    val scaleLabel =
        if (!pose.isScaled) {
            null
        } else if (pose.isUniformScale) {
            "${(pose.scaleX * 100f).safeRoundToInt(100)}%"
        } else {
            "${(pose.scaleX * 100f).safeRoundToInt(100)}×${(pose.scaleY * 100f).safeRoundToInt(100)}×${(pose.scaleZ * 100f).safeRoundToInt(100)}%"
        }
    Surface(
        color = Color(0xE81C2026),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, LanternGold.copy(alpha = 0.25f)),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text =
                    (if (title != null) "$title · " else "") +
                        "${pose.rotX.toInt()}° X · ${pose.rotY.toInt()}° Y · ${pose.rotZ.toInt()}° Z" +
                        (if (scaleLabel != null) " · $scaleLabel" else ""),
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text =
                    stringResource(
                        R.string.ps_dims_on_plate,
                        dimensionsMm[0].format1(),
                        dimensionsMm[1].format1(),
                        dimensionsMm[2].format1(),
                    ),
                color = Color.White.copy(alpha = 0.75f),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ScaleToolPanel(
    pose: Pose,
    dimensionsMm: FloatArray,
    aspectLocked: Boolean,
    maxFitPct: Float,
    onToggleAspectLock: () -> Unit,
    onUniformScale: (Float) -> Unit,
    onProportionalScale: (Float) -> Unit,
    onAxisDimensionMm: (Char, Float) -> Unit,
    onFitToPlate: () -> Unit,
) {
    val currentPct = if (pose.isUniformScale) pose.scaleX * 100f else pose.uniformScale * 100f
    val sliderMin = min(10f, currentPct.coerceAtLeast(Pose.MIN_SCALE * 100f))
    val sliderMax =
        max(
            max(100f, currentPct),
            min(500f, maxFitPct.coerceAtLeast(100f)),
        ).coerceAtLeast(sliderMin + 10f)
    val scaleSummary =
        if (pose.isUniformScale) {
            "${(pose.scaleX * 100f).safeRoundToInt(100)}%"
        } else {
            "${(pose.scaleX * 100f).safeRoundToInt(100)}% × ${(pose.scaleY * 100f).safeRoundToInt(100)}% × ${(pose.scaleZ * 100f).safeRoundToInt(100)}%"
        }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.ps_tool_scale_value, scaleSummary),
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val lockShape = RoundedCornerShape(8.dp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier =
                    Modifier
                        .clip(lockShape)
                        .background(
                            if (aspectLocked) LanternGold.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.10f),
                        ).border(
                            1.dp,
                            if (aspectLocked) LanternGold.copy(alpha = 0.65f) else Color.White.copy(alpha = 0.18f),
                            lockShape,
                        ).clickable(onClick = onToggleAspectLock)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Icon(
                    imageVector = if (aspectLocked) Icons.Filled.Lock else Icons.Filled.LockOpen,
                    contentDescription = if (aspectLocked) stringResource(R.string.ps_aspect_ratio_locked) else stringResource(R.string.ps_aspect_ratio_unlocked),
                    tint = if (aspectLocked) LanternGold else Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = if (aspectLocked) stringResource(R.string.ps_lock_ratio) else stringResource(R.string.ps_free_xyz),
                    color = if (aspectLocked) LanternGold else Color.White.copy(alpha = 0.85f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (aspectLocked) {
            Slider(
                value = currentPct.coerceIn(sliderMin, sliderMax),
                onValueChange = { rawPct ->
                    val snapped = rawPct.safeRoundToInt(100).toFloat().coerceAtLeast(Pose.MIN_SCALE * 100f)
                    if (pose.isUniformScale) {
                        onUniformScale(snapped / 100f)
                    } else if (currentPct > 1e-3f) {
                        onProportionalScale(snapped / currentPct)
                    }
                },
                valueRange = sliderMin..sliderMax,
                colors =
                    SliderDefaults.colors(
                        thumbColor = LanternGold,
                        activeTrackColor = LanternGold,
                        inactiveTrackColor = Color.White.copy(alpha = 0.18f),
                    ),
                modifier = Modifier.fillMaxWidth().height(28.dp),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val presets = listOf(50, 75, 100, 125, 150)
            presets.forEach { pct ->
                val selected = pose.isUniformScale && abs(pose.scaleX * 100f - pct) < 0.6f
                ScalePresetChip(
                    label = "$pct%",
                    selected = selected,
                    modifier = Modifier.weight(1f),
                    onClick = { onUniformScale(pct / 100f) },
                )
            }
            ScalePresetChip(
                label = stringResource(R.string.fit),
                selected = false,
                accent = true,
                modifier = Modifier.weight(1f),
                onClick = onFitToPlate,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AxisDimensionField(
                axisLabel = "X",
                axisColor = Color(0xFFEF5350),
                valueMm = dimensionsMm[0],
                modifier = Modifier.weight(1f),
                onCommitMm = { onAxisDimensionMm('x', it) },
            )
            AxisDimensionField(
                axisLabel = "Y",
                axisColor = Color(0xFF66BB6A),
                valueMm = dimensionsMm[1],
                modifier = Modifier.weight(1f),
                onCommitMm = { onAxisDimensionMm('y', it) },
            )
            AxisDimensionField(
                axisLabel = "Z",
                axisColor = Color(0xFF42A5F5),
                valueMm = dimensionsMm[2],
                modifier = Modifier.weight(1f),
                onCommitMm = { onAxisDimensionMm('z', it) },
            )
        }
    }
}

@Composable
private fun ScalePresetChip(
    label: String,
    selected: Boolean,
    accent: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(9.dp)
    Box(
        modifier =
            modifier
                .heightIn(min = 34.dp)
                .clip(shape)
                .background(
                    when {
                        selected -> LanternGold
                        accent -> LanternGold.copy(alpha = 0.22f)
                        else -> Color.White.copy(alpha = 0.12f)
                    },
                ).border(
                    width = if (accent && !selected) 1.dp else 0.dp,
                    color = if (accent && !selected) LanternGold.copy(alpha = 0.55f) else Color.Transparent,
                    shape = shape,
                ).clickable(onClick = onClick)
                .padding(horizontal = 4.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color =
                when {
                    selected -> Color(0xFF1A1C20)
                    accent -> LanternGold
                    else -> Color.White
                },
            fontSize = 11.sp,
            fontWeight = if (selected || accent) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun AxisDimensionField(
    axisLabel: String,
    axisColor: Color,
    valueMm: Float,
    modifier: Modifier = Modifier,
    onCommitMm: (Float) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val formatted = remember(valueMm) { valueMm.format1() }
    var text by remember(formatted) { mutableStateOf(formatted) }
    var focused by remember { mutableStateOf(false) }

    LaunchedEffect(formatted, focused) {
        if (!focused) text = formatted
    }

    fun commit() {
        val parsed = text.trim().replace(',', '.').toFloatOrNull()
        if (parsed != null && parsed > 0f && abs(parsed - valueMm) > 0.05f) {
            onCommitMm(parsed)
        }
        // Always sync back if the caller rejected the value; recomposition updates if accepted.
        text = valueMm.format1()
    }

    val shape = RoundedCornerShape(10.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier =
            modifier
                .clip(shape)
                .background(Color.White.copy(alpha = 0.10f))
                .border(
                    width = 1.dp,
                    color = if (focused) LanternGold else Color.White.copy(alpha = 0.14f),
                    shape = shape,
                ).padding(horizontal = 8.dp, vertical = 7.dp),
    ) {
        Text(
            text = axisLabel,
            color = axisColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
        )
        BasicTextField(
            value = text,
            onValueChange = { input ->
                val filtered = input.filter { it.isDigit() || it == '.' || it == ',' }
                if (filtered.length <= 7) text = filtered
            },
            singleLine = true,
            textStyle =
                TextStyle(
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
            cursorBrush = SolidColor(LanternGold),
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.Decimal,
                    imeAction = ImeAction.Done,
                ),
            keyboardActions =
                KeyboardActions(
                    onDone = {
                        commit()
                        focusManager.clearFocus()
                    },
                ),
            modifier =
                Modifier
                    .weight(1f)
                    .onFocusChanged { state ->
                        if (focused && !state.isFocused) {
                            commit()
                        }
                        focused = state.isFocused
                    },
        )
        Text(
            text = "mm",
            color = Color.White.copy(alpha = 0.50f),
            fontSize = 10.sp,
        )
    }
}

private fun Float.safeRoundToInt(fallback: Int = 0): Int = if (isFinite()) roundToInt() else fallback

private fun Float.format1(): String = String.format(java.util.Locale.US, "%.1f", if (isFinite()) this else 0f)

/** One of the six faces of the authored bounding box, marked when it is the one on the plate. */
@Composable
private fun FaceChip(
    face: Face,
    current: Pose,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val selected = current.downFace() == face
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier =
            modifier
                .heightIn(min = 40.dp)
                .clip(shape)
                .background(if (selected) LanternGold else Color.White.copy(alpha = 0.12f))
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = face.name.lowercase().replaceFirstChar { it.uppercase() },
            color = if (selected) Color(0xFF1A1C20) else Color.White,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun MirrorChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier =
            modifier
                .heightIn(min = 44.dp)
                .clip(shape)
                .background(if (selected) LanternGold else Color.White.copy(alpha = 0.12f))
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) Color(0xFF1A1C20) else Color.White,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun MoveButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    FilledIconButton(
        onClick = onClick,
        colors =
            IconButtonDefaults.filledIconButtonColors(
                containerColor = Color.White.copy(alpha = 0.90f),
                contentColor = Color(0xFF1A1C20),
            ),
        modifier = Modifier.size(44.dp),
    ) {
        Icon(icon, contentDescription)
    }
}

@Composable
private fun RotateButton(
    axis: String,
    onClick: () -> Unit,
) {
    val axisColor =
        when (axis) {
            "X" -> Color(0xFFD32F2F)
            "Y" -> Color(0xFF388E3C)
            else -> Color(0xFF1976D2)
        }
    FilledIconButton(
        onClick = onClick,
        colors =
            IconButtonDefaults.filledIconButtonColors(
                containerColor = Color.White.copy(alpha = 0.85f),
                contentColor = Color.Black,
            ),
    ) {
        Canvas(modifier = Modifier.size(30.dp)) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val sw = 2.dp.toPx()
            val lineHalf = 11.dp.toPx()
            val arcR = 7.dp.toPx()
            val arcSw = 1.5.dp.toPx()
            val headS = 3.dp.toPx()

            when (axis) {
                "X" -> drawLine(axisColor, Offset(cx - lineHalf, cy), Offset(cx + lineHalf, cy), sw)
                "Y" -> drawLine(axisColor, Offset(cx, cy - lineHalf), Offset(cx, cy + lineHalf), sw)
                else -> drawCircle(axisColor, radius = 2.5.dp.toPx(), center = Offset(cx, cy))
            }

            drawArc(
                color = Color.Black,
                startAngle = 150f,
                sweepAngle = 240f,
                useCenter = false,
                topLeft = Offset(cx - arcR, cy - arcR),
                size = Size(arcR * 2f, arcR * 2f),
                style = Stroke(width = arcSw),
            )

            val endRad = Math.toRadians(30.0)
            val ex = cx + arcR * cos(endRad).toFloat()
            val ey = cy + arcR * sin(endRad).toFloat()
            val tx = sin(endRad).toFloat()
            val ty = -cos(endRad).toFloat()
            val px = -ty
            val py = tx
            val path =
                Path().apply {
                    moveTo(ex + tx * headS, ey + ty * headS)
                    lineTo(ex - tx * headS * 0.5f + px * headS * 0.7f, ey - ty * headS * 0.5f + py * headS * 0.7f)
                    lineTo(ex - tx * headS * 0.5f - px * headS * 0.7f, ey - ty * headS * 0.5f - py * headS * 0.7f)
                    close()
                }
            drawPath(path, Color.Black)
        }
    }
}
