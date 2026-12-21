package world.yemyat.slicepilot.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import world.yemyat.slicepilot.ui.theme.BrandButton
import world.yemyat.slicepilot.ui.theme.BrandCard
import world.yemyat.slicepilot.ui.theme.BrandSectionLabel
import world.yemyat.slicepilot.ui.theme.ButtonRole
import world.yemyat.slicepilot.ui.theme.ButtonSize
import world.yemyat.slicepilot.ui.theme.DropdownRow
import world.yemyat.slicepilot.ui.theme.MenuOption
import world.yemyat.slicepilot.ui.theme.Radius
import world.yemyat.slicepilot.ui.theme.SegmentedControl
import world.yemyat.slicepilot.ui.theme.Space
import world.yemyat.slicepilot.ui.theme.SwitchRow
import world.yemyat.slicepilot.ui.theme.filamentColor
import java.util.Locale
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.res.stringResource
import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R

/**
 * The per-print slicer settings, in one sheet.
 *
 * `SliceConfig` carries ~30 settings and `startSlice` turns almost all of them into native
 * overrides (`layer_height`, `wall_loops`, `top_shell_layers`, `sparse_infill_density`,
 * `brim_width`, `seam_position`, `ironing_type`, the speeds, the support block). The slice step
 * used to render them as three hand-built cards behind a "Custom slice settings" switch, which
 * meant the settings were only reachable once you had already left Print setup - while Print
 * setup itself offered only the Draft/Standard/Quality tier, and Home offered a third copy in
 * "Configure print". One sheet now holds them all, and both screens open it:
 * Print setup before you slice, the slice step instead of its old cards.
 *
 * The preset rows from Home's sheet are deliberately not repeated here - printer, process and
 * filament are already on the Print setup screen above it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdvancedSettingsSheet(
    vm: AppViewModel,
    onDismiss: () -> Unit,
) {
    val config by vm.config.collectAsStateWithLifecycle()
    val quality by vm.setupQuality.collectAsStateWithLifecycle()
    val customPresets by vm.customPresets.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showSavePresetDialog by remember { mutableStateOf(false) }
    var presetNameInput by remember { mutableStateOf("") }
    var pendingDeletePreset by remember { mutableStateOf<world.yemyat.slicepilot.repo.CustomSlicePreset?>(null) }

    val supportModified = config.supportEnabled
    val strengthModified =
        config.wallLoops != null || config.infillDensity != null || config.infillPattern != null
    val surfacesModified =
        config.layerHeight != null ||
            config.topShellLayers != null ||
            config.bottomShellLayers != null ||
            config.ironing
    val adhesionModified = config.adhesion != "auto" || config.seamPosition != "aligned"
    val speedsModified =
        config.wallSpeed != null || config.infillSpeed != null || config.travelSpeed != null
    val temperaturesModified = config.nozzleTemp != null || config.bedTemp != null
    // Only printers that can swap spools (CC2, CC1 + Canvas, multi-extruder) ever purge.
    val swapCapable = vm.supportMaterialAvailable()
    val flushModified = config.flushMultiplier != null || config.flushPairs.isNotEmpty()
    // What the next slice swaps between; null for a one-filament slice (nothing to edit pairs for).
    val swapSet = remember(config) { vm.flushSwapSet() }
    var showFlushMatrix by remember { mutableStateOf(false) }

    val supportSummary =
        if (config.supportEnabled) {
            buildList {
                add(AppStrings.get(R.string.ui_on))
                add(labelOf(config.supportStyle))
                if (config.supportFilamentPreset != null && vm.supportMaterialAvailable()) {
                    add(AppStrings.get(if (config.supportInterfaceOnly) R.string.ui_interface_spool else R.string.ui_full_spool))
                }
                if (config.supportOnPlateOnly) add(AppStrings.get(R.string.ui_plate_only))
            }.joinToString(" · ")
        } else {
            stringResource(R.string.ui_off)
        }
    val strengthSummary =
        listOfNotNull(
            config.wallLoops?.let { AppStrings.plural(R.plurals.ui_walls, it, it) },
            config.infillDensity?.let { AppStrings.get(R.string.ui_infill_percent, it) },
            config.infillPattern?.let(::labelOf),
        ).ifEmpty { listOf(stringResource(R.string.ui_preset_defaults)) }.joinToString(" · ")
    val surfacesSummary =
        listOfNotNull(
            config.layerHeight?.let(::mm),
            config.topShellLayers?.let { AppStrings.get(R.string.ui_n_top, it) },
            config.bottomShellLayers?.let { AppStrings.get(R.string.ui_n_bottom, it) },
            if (config.ironing) stringResource(R.string.ui_ironing) else null,
        ).ifEmpty { listOf(stringResource(R.string.ui_preset_defaults)) }.joinToString(" · ")
    val adhesionSummary =
        listOf(
            when (config.adhesion) {
                "brim" -> stringResource(R.string.ui_brim_mm, config.brimWidth ?: 5)
                "skirt" -> stringResource(R.string.ui_skirt)
                "raft" -> stringResource(R.string.ui_raft)
                "none" -> stringResource(R.string.ui_no_adhesion)
                else -> stringResource(R.string.auto)
            },
            seamLabel(config.seamPosition) ?: seamLabel(SeamDefault)!!,
        ).joinToString(" · ")
    val speedsSummary =
        listOfNotNull(
            config.wallSpeed?.let { AppStrings.get(R.string.ui_wall_speed_value, it) },
            config.infillSpeed?.let { AppStrings.get(R.string.ui_infill_speed_value, it) },
            config.travelSpeed?.let { AppStrings.get(R.string.ui_travel_speed_value, it) },
        ).ifEmpty { listOf(stringResource(R.string.ui_preset_defaults)) }.joinToString(" · ")
    val temperaturesSummary =
        listOfNotNull(
            config.nozzleTemp?.let { AppStrings.get(R.string.ui_nozzle_temp_value, it) },
            config.bedTemp?.let { if (it == 0) AppStrings.get(R.string.ui_bed_off) else AppStrings.get(R.string.ui_bed_temp_value, it) },
        ).ifEmpty { listOf(stringResource(R.string.ui_filament_defaults)) }.joinToString(" · ")
    val flushSummary =
        listOfNotNull(
            config.flushMultiplier?.let { AppStrings.get(R.string.ui_flush_value, multiplier(it)) },
            pairsLabel(config.flushPairs.size),
        ).ifEmpty { listOf(stringResource(R.string.ui_computed_purge_volumes)) }.joinToString(" · ")

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = Space.lg, vertical = Space.sm)
                    .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.advanced_settings), style = MaterialTheme.typography.titleLarge)
                    val preset = vm.printSetupProcess(quality)
                    Text(
                        text =
                            if (preset == null) {
                                stringResource(R.string.ui_overrides_preset, quality)
                            } else {
                                stringResource(R.string.ui_overrides_preset_named, quality, preset)
                            },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { resetOverrides(vm) }) {
                    Text(stringResource(R.string.reset))
                }
            }

            SavedPresetsStrip(
                presets = customPresets,
                config = config,
                onSaveClick = {
                    presetNameInput = ""
                    showSavePresetDialog = true
                },
                onApply = { vm.applyCustomPreset(it) },
                onRequestDelete = { pendingDeletePreset = it },
            )

            ExpandableFieldCard(
                label = stringResource(R.string.support),
                summary = supportSummary,
                modified = supportModified,
                initiallyExpanded = supportModified,
            ) {
                SwitchRow(
                    icon = Icons.Filled.Build,
                    title = stringResource(R.string.support),
                    subtitle = supportSummary,
                    checked = config.supportEnabled,
                    onCheckedChange = { vm.setSupportEnabled(it) },
                )
                if (config.supportEnabled) {
                    OptionRow(
                        label = stringResource(R.string.style),
                        options = SupportStyles.map(::labelOf),
                        current = labelOf(config.supportStyle),
                        onSelect = { label -> vm.setSupportStyle(SupportStyles.first { labelOf(it) == label }) },
                    )
                    // Canvas-equipped single-nozzle printers (CC2, CC1 + Canvas) swap spools via
                    // M6211; defaulting to "Interface only" swaps only on the few overhang contact
                    // layers instead of every support layer.
                    if (vm.supportMaterialAvailable()) {
                        val spoolProfiles by vm.spoolProfileOverrides.collectAsStateWithLifecycle()
                        val materials = remember(config.printer, spoolProfiles) { vm.printSetupMaterials() }
                        val options = listOf<MaterialOption?>(null) + materials
                        DropdownRow(
                            label = stringResource(R.string.support_material),
                            options = options.map { MenuOption(materialLabel(it), it, filamentColor(it?.colorHex)) },
                            selected =
                                options.firstOrNull {
                                    it?.profile == config.supportFilamentPreset &&
                                        it?.trayId == config.supportFilamentTrayId
                                },
                            onSelect = { vm.setSupportMaterial(it) },
                        )
                        if (config.supportFilamentPreset != null) {
                            val interfaceOnlyLabel = stringResource(R.string.ui_interface_only)
                            val fullSupportLabel = stringResource(R.string.ui_full_support)
                            OptionRow(
                                label = stringResource(R.string.support_material_on),
                                options = listOf(interfaceOnlyLabel, fullSupportLabel),
                                current = if (config.supportInterfaceOnly) interfaceOnlyLabel else fullSupportLabel,
                                onSelect = { vm.setSupportInterfaceOnly(it == interfaceOnlyLabel) },
                            )
                        }
                    }
                    StepperRow(
                        label = stringResource(R.string.threshold_angle),
                        options = SupportAngles,
                        current = config.supportThresholdAngle,
                        format = { "$it\u00b0" },
                    ) { vm.setSupportThresholdAngle(it) }
                    StepperRow(
                        label = stringResource(R.string.nozzle_z_distance),
                        options = SupportZDistances,
                        current = config.supportZDistance,
                        format = { mm(it) },
                    ) { vm.setSupportZDistance(it) }
                    SwitchRow(
                        icon = Icons.Filled.Build,
                        title = stringResource(R.string.on_build_plate_only),
                        subtitle =
                            if (config.supportOnPlateOnly) {
                                stringResource(R.string.ui_supports_bed_not_model)
                            } else {
                                stringResource(R.string.ui_supports_overhangs_anywhere)
                            },
                        checked = config.supportOnPlateOnly,
                        onCheckedChange = { vm.setSupportOnPlateOnly(it) },
                    )
                }
            }

            ExpandableFieldCard(
                label = stringResource(R.string.strength),
                summary = strengthSummary,
                modified = strengthModified,
                initiallyExpanded = strengthModified,
            ) {
                StepperRow(
                    label = stringResource(R.string.wall_loops),
                    options = WallLoops,
                    current = config.wallLoops,
                    format = { it.toString() },
                ) { vm.setWallLoops(it) }
                StepperRow(
                    label = stringResource(R.string.infill_density),
                    options = InfillPercents,
                    current = config.infillDensity,
                    format = { "$it%" },
                ) { vm.setInfillDensity(it) }
                DropdownRow(
                    label = stringResource(R.string.infill_pattern),
                    options = InfillPatterns.map { MenuOption(labelOf(it), it) },
                    selected = config.infillPattern,
                    onSelect = { vm.setInfillPattern(it) },
                    placeholder = stringResource(R.string.preset),
                )
            }

            ExpandableFieldCard(
                label = stringResource(R.string.surfaces),
                summary = surfacesSummary,
                modified = surfacesModified,
                initiallyExpanded = surfacesModified,
            ) {
                StepperRow(
                    label = stringResource(R.string.layer_height),
                    options = LayerHeights,
                    current = config.layerHeight,
                    format = { mm(it) },
                ) { vm.setLayerHeight(it) }
                StepperRow(
                    label = stringResource(R.string.top_shells),
                    options = ShellLayers,
                    current = config.topShellLayers,
                    format = { it.toString() },
                ) { vm.setTopShellLayers(it) }
                StepperRow(
                    label = stringResource(R.string.bottom_shells),
                    options = ShellLayers,
                    current = config.bottomShellLayers,
                    format = { it.toString() },
                ) { vm.setBottomShellLayers(it) }
                SwitchRow(
                    icon = Icons.Filled.Build,
                    title = stringResource(R.string.top_surface_ironing),
                    subtitle = stringResource(if (config.ironing) R.string.ui_on else R.string.ui_off),
                    checked = config.ironing,
                    onCheckedChange = { vm.setIroning(it) },
                )
            }

            ExpandableFieldCard(
                label = stringResource(R.string.adhesion_and_seam),
                summary = adhesionSummary,
                modified = adhesionModified,
                initiallyExpanded = adhesionModified,
            ) {
                DropdownRow(
                    label = stringResource(R.string.adhesion),
                    options = AdhesionOptions.map { MenuOption(labelOf(it), it) },
                    selected = config.adhesion,
                    onSelect = { vm.setAdhesion(it) },
                )
                if (config.adhesion == "brim") {
                    StepperRow(
                        label = stringResource(R.string.brim_width),
                        options = BrimWidths,
                        current = config.brimWidth,
                        format = { "$it mm" },
                    ) { vm.setBrimWidth(it) }
                }
                DropdownRow(
                    label = stringResource(R.string.seam_position),
                    options = SeamOptions.entries.map { (key, label) -> MenuOption(stringResource(label), key) },
                    selected = config.seamPosition,
                    onSelect = { vm.setSeamPosition(it) },
                    placeholder = seamLabel(SeamDefault)!!,
                )
            }

            ExpandableFieldCard(
                label = stringResource(R.string.speeds),
                summary = speedsSummary,
                modified = speedsModified,
                initiallyExpanded = speedsModified,
            ) {
                StepperRow(
                    label = stringResource(R.string.wall_speed),
                    options = WallSpeeds,
                    current = config.wallSpeed,
                    format = { "$it mm/s" },
                ) { vm.setWallSpeed(it) }
                StepperRow(
                    label = stringResource(R.string.infill_speed),
                    options = InfillSpeeds,
                    current = config.infillSpeed,
                    format = { "$it mm/s" },
                ) { vm.setInfillSpeed(it) }
                StepperRow(
                    label = stringResource(R.string.travel_speed),
                    options = TravelSpeeds,
                    current = config.travelSpeed,
                    format = { "$it mm/s" },
                ) { vm.setTravelSpeed(it) }
            }

            ExpandableFieldCard(
                label = stringResource(R.string.temperatures),
                summary = temperaturesSummary,
                modified = temperaturesModified,
                initiallyExpanded = temperaturesModified,
            ) {
                TemperatureOverrideRow(
                    label = stringResource(R.string.nozzle_temperature),
                    current = config.nozzleTemp,
                    presets = NozzleTempPresets,
                    minTemp = NOZZLE_TEMP_MIN,
                    maxTemp = NOZZLE_TEMP_MAX,
                    defaultCustomTemp = 210,
                    allowOff = false,
                    onChange = { vm.setNozzleTemp(it) },
                )
                TemperatureOverrideRow(
                    label = stringResource(R.string.bed_temperature),
                    current = config.bedTemp,
                    presets = BedTempPresets,
                    minTemp = BED_TEMP_MIN,
                    maxTemp = BED_TEMP_MAX,
                    defaultCustomTemp = 60,
                    allowOff = true,
                    onChange = { vm.setBedTemp(it) },
                )
                Text(
                    stringResource(R.string.leave_on_auto_to_use_the_selected_filament_prese),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (swapCapable || flushModified) {
                ExpandableFieldCard(
                    label = stringResource(R.string.colour_changes),
                    summary = flushSummary,
                    modified = flushModified,
                    initiallyExpanded = flushModified,
                ) {
                    // 1.0 is the floor and the default, so the stepper starts there instead of
                    // jumping to the middle of the ladder the way an unset field does.
                    StepperRow(
                        label = stringResource(R.string.flush_multiplier),
                        options = FlushMultipliers,
                        current = config.flushMultiplier ?: FlushMultipliers.first(),
                        format = ::multiplier,
                    ) { vm.setFlushMultiplier(it) }
                    Text(
                        stringResource(R.string.purges_more_filament_after_each_colour_change_ra),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Space.sm),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.per_colour_volumes), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(
                                when {
                                    swapSet == null -> stringResource(R.string.ui_pick_multicolour_to_edit_pairs)
                                    else -> pairsLabel(config.flushPairs.size) ?: stringResource(R.string.ui_computed_for_each_pair)
                                },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(enabled = swapSet != null, onClick = { showFlushMatrix = true }) { Text(stringResource(R.string.edit)) }
                    }
                }
            }

            Spacer(Modifier.height(Space.xs))
            BrandButton(
                text = stringResource(R.string.done),
                onClick = onDismiss,
                role = ButtonRole.Primary,
                height = ButtonSize.Large,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(Space.sm))
        }
    }

    if (showSavePresetDialog) {
        AlertDialog(
            onDismissRequest = { showSavePresetDialog = false },
            title = { Text(stringResource(R.string.save_slicer_preset)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Text(
                        stringResource(R.string.saves_your_current_support_strength_surface_adhe),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = presetNameInput,
                        onValueChange = { presetNameInput = it.take(world.yemyat.slicepilot.repo.CustomSlicePresetStore.MAX_NAME_LENGTH) },
                        label = { Text(stringResource(R.string.preset_name)) },
                        placeholder = { Text(stringResource(R.string.e_g_strong_4_wall_gyroid)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = presetNameInput.trim().isNotEmpty(),
                    onClick = {
                        vm.saveCustomPreset(presetNameInput)
                        showSavePresetDialog = false
                    },
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { showSavePresetDialog = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    val editing = swapSet
    if (showFlushMatrix && editing != null) {
        FlushMatrixDialog(vm = vm, swapSet = editing, onDismiss = { showFlushMatrix = false })
    }

    pendingDeletePreset?.let { toDelete ->
        AlertDialog(
            onDismissRequest = { pendingDeletePreset = null },
            title = { Text(stringResource(R.string.delete_preset)) },
            text = { Text(stringResource(R.string.ui_remove_preset_confirm, toDelete.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deleteCustomPreset(toDelete)
                        pendingDeletePreset = null
                    },
                ) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeletePreset = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun SavedPresetsStrip(
    presets: List<world.yemyat.slicepilot.repo.CustomSlicePreset>,
    config: SliceConfig,
    onSaveClick: () -> Unit,
    onApply: (world.yemyat.slicepilot.repo.CustomSlicePreset) -> Unit,
    onRequestDelete: (world.yemyat.slicepilot.repo.CustomSlicePreset) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrandSectionLabel(stringResource(R.string.ui_saved_presets))
            Spacer(Modifier.weight(1f))
            TextButton(
                onClick = onSaveClick,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Icon(Icons.Filled.BookmarkAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.save_current), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (presets.isNotEmpty()) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                presets.forEach { preset ->
                    val active = preset.matches(config)
                    FilterChip(
                        selected = active,
                        onClick = { onApply(preset) },
                        label = {
                            Text(
                                preset.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontSize = 12.sp,
                            )
                        },
                        trailingIcon = {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.ui_delete_named, preset.name),
                                modifier =
                                    Modifier
                                        .size(15.dp)
                                        .clickable { onRequestDelete(preset) },
                            )
                        },
                    )
                }
            }
        }
    }
}

/**
 * Concise summary of active overrides shown under the "Advanced settings" row on Print setup.
 * Reports only what actually diverges from the preset (instead of repeating "Preset …" five times).
 */
fun advancedSummary(config: SliceConfig): String {
    val overrides =
        listOfNotNull(
            config.layerHeight?.let(::mm),
            config.wallLoops?.let { AppStrings.plural(R.plurals.ui_walls, it, it) },
            config.infillDensity?.let { AppStrings.get(R.string.ui_infill_percent, it) },
            config.infillPattern?.let(::labelOf),
            if (config.ironing) AppStrings.get(R.string.ui_ironing) else null,
            when (config.adhesion) {
                "brim" -> AppStrings.get(R.string.ui_brim_mm, config.brimWidth ?: 5)
                "skirt" -> AppStrings.get(R.string.ui_skirt)
                "raft" -> AppStrings.get(R.string.ui_raft)
                "none" -> AppStrings.get(R.string.ui_no_adhesion)
                else -> null
            },
            if (config.seamPosition != "aligned") seamLabel(config.seamPosition) else null,
            if (config.wallSpeed != null || config.infillSpeed != null || config.travelSpeed != null) {
                AppStrings.get(R.string.ui_custom_speeds)
            } else {
                null
            },
            config.nozzleTemp?.let { AppStrings.get(R.string.ui_nozzle_temp_value, it) },
            config.bedTemp?.let { if (it == 0) AppStrings.get(R.string.ui_bed_off) else AppStrings.get(R.string.ui_bed_temp_value, it) },
            if (config.supportEnabled) AppStrings.get(R.string.ui_support_style_value, labelOf(config.supportStyle)) else null,
            config.flushMultiplier?.let { AppStrings.get(R.string.ui_flush_value, multiplier(it)) },
            pairsLabel(config.flushPairs.size),
        )
    return if (overrides.isEmpty()) {
        AppStrings.get(R.string.ui_using_preset_defaults)
    } else {
        AppStrings.plural(R.plurals.ui_overrides_summary, overrides.size, overrides.size, overrides.joinToString(" · "))
    }
}

/** Back to "the preset decides everything": nulls are dropped from prefs and the override list. */
private fun resetOverrides(vm: AppViewModel) {
    val config = vm.config.value
    vm.setLayerHeight(null)
    vm.setWallLoops(null)
    vm.setTopShellLayers(null)
    vm.setBottomShellLayers(null)
    vm.setInfillDensity(null)
    vm.setInfillPattern(null)
    vm.setAdhesion("auto")
    vm.setBrimWidth(null)
    vm.setSeamPosition("aligned")
    vm.setIroning(false)
    vm.setWallSpeed(null)
    vm.setInfillSpeed(null)
    vm.setTravelSpeed(null)
    vm.setNozzleTemp(null)
    vm.setBedTemp(null)
    vm.setFlushMultiplier(null)
    vm.clearFlushPairs()
    // Support stays as it was: switching it is a decision, not a default to clear.
    vm.setSupportStyle(config.supportStyle)
}

// The value lists the slicer presets actually use. A stepper walks these instead of a free-text
// field, because the accepted values are a fixed ladder and a typed "0.175" is a typo generator.
// The ranges are the ones the slice step used to draw with sliders (walls 1-6, shells 1-8,
// speeds 20-300/20-400/50-600, support angle 10-80, Z 0.05-0.40), kept as rungs.
private val LayerHeights = listOf(0.08f, 0.10f, 0.12f, 0.16f, 0.20f, 0.24f, 0.28f, 0.32f)
private val ShellLayers = listOf(1, 2, 3, 4, 5, 6, 7, 8)
private val WallLoops = listOf(1, 2, 3, 4, 5, 6)
private val InfillPercents = listOf(3, 5, 8, 10, 12, 15, 20, 25, 30, 40, 50, 60, 80, 100)
private val WallSpeeds = listOf(20, 40, 60, 80, 100, 120, 150, 180, 200, 250, 300)
private val InfillSpeeds = listOf(20, 40, 60, 80, 100, 120, 150, 180, 200, 250, 300, 350, 400)
private val TravelSpeeds = listOf(50, 80, 100, 120, 150, 200, 250, 300, 350, 400, 500, 600)
private val BrimWidths = listOf(2, 3, 4, 5, 6, 8, 10, 12, 15)
private val NozzleTempPresets = listOf(190, 200, 210, 220, 240, 260)
private val BedTempPresets = listOf(0, 45, 60, 70, 80, 100)
private val SupportAngles = listOf(10, 15, 20, 25, 30, 35, 40, 45, 50, 55, 60, 65, 70, 75, 80)
private val SupportZDistances = listOf(0.00f, 0.05f, 0.10f, 0.15f, 0.20f, 0.25f, 0.30f, 0.35f, 0.40f)

private val InfillPatterns =
    listOf(
        "grid",
        "gyroid",
        "lines",
        "triangles",
        "honeycomb",
        "cubic",
        "concentric",
        "lightning",
    )

private val AdhesionOptions = listOf("auto", "brim", "skirt", "raft", "none")

// The native names, and the words shown for them - "aligned_back" cannot go on screen as-is.
private val SeamOptions =
    linkedMapOf(
        "aligned" to R.string.ui_seam_aligned,
        "aligned_back" to R.string.ui_seam_aligned_back,
        "back" to R.string.ui_seam_back,
        "nearest" to R.string.ui_seam_nearest,
        "random" to R.string.ui_seam_random,
    )

private const val SeamDefault = "aligned"

private fun seamLabel(key: String): String? = SeamOptions[key]?.let { AppStrings.get(it) }
private val SupportStyles = listOf("grid", "snug", "trees")

private fun mm(v: Float): String = String.format(Locale.US, "%.2f mm", v)

/** "2 flush pairs edited", or null when none are. */
private fun pairsLabel(count: Int): String? =
    when (count) {
        0 -> null
        else -> AppStrings.plural(R.plurals.ui_flush_pairs_edited, count, count)
    }

/** "1.0×", "1.25×", "1.5×": two decimals only when the rung needs them. */
private fun multiplier(v: Float): String {
    val pattern = if (Math.round(v * 100) % 10 == 0) "%.1f\u00d7" else "%.2f\u00d7"
    return String.format(Locale.US, pattern, v)
}

/** Infill pattern / support style / adhesion value as shown on screen. */
private fun labelOf(value: String): String =
    when (value) {
        "grid" -> AppStrings.get(R.string.ui_pattern_grid)
        "gyroid" -> AppStrings.get(R.string.ui_pattern_gyroid)
        "lines" -> AppStrings.get(R.string.ui_pattern_lines)
        "triangles" -> AppStrings.get(R.string.ui_pattern_triangles)
        "honeycomb" -> AppStrings.get(R.string.ui_pattern_honeycomb)
        "cubic" -> AppStrings.get(R.string.ui_pattern_cubic)
        "concentric" -> AppStrings.get(R.string.ui_pattern_concentric)
        "lightning" -> AppStrings.get(R.string.ui_pattern_lightning)
        "snug" -> AppStrings.get(R.string.ui_support_snug)
        "trees" -> AppStrings.get(R.string.ui_support_trees)
        "auto" -> AppStrings.get(R.string.auto)
        "brim" -> AppStrings.get(R.string.ui_brim)
        "skirt" -> AppStrings.get(R.string.ui_skirt)
        "raft" -> AppStrings.get(R.string.ui_raft)
        "none" -> AppStrings.get(R.string.none)
        else -> value.replaceFirstChar { it.uppercaseChar() }
    }

/** A spool as the app writes it everywhere: "PLA · Tray 2", or "Same as model" for no spool. */
private fun materialLabel(option: MaterialOption?): String =
    when {
        option == null -> AppStrings.get(R.string.ui_same_as_model)
        option.trayId != null -> AppStrings.get(R.string.ui_material_tray, option.label, option.trayId + 1)
        else -> option.label
    }

/** Customisable slicer temperature row: Auto + quick preset chips + custom °C dialog. */
@Composable
private fun TemperatureOverrideRow(
    label: String,
    current: Int?,
    presets: List<Int>,
    minTemp: Int,
    maxTemp: Int,
    defaultCustomTemp: Int,
    allowOff: Boolean,
    onChange: (Int?) -> Unit,
) {
    var customOpen by remember { mutableStateOf(false) }
    val valueText =
        when {
            current == null -> stringResource(R.string.auto)
            allowOff && current == 0 -> stringResource(R.string.ui_off_zero_c)
            else -> "$current °C"
        }
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            Text(
                label,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            Text(
                valueText,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color =
                    if (current != null) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
            )
            TextButton(
                onClick = { customOpen = true },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(stringResource(R.string.custom), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterChip(
                selected = current == null,
                onClick = { onChange(null) },
                label = { Text(stringResource(R.string.auto), fontSize = 12.sp) },
            )
            presets.forEach { temp ->
                FilterChip(
                    selected = current == temp,
                    onClick = { onChange(temp) },
                    label = {
                        Text(
                            if (allowOff && temp == 0) stringResource(R.string.ui_off) else "$temp°",
                            fontSize = 12.sp,
                        )
                    },
                )
            }
        }
    }
    if (customOpen) {
        CustomTemperatureDialog(
            title = label,
            initialTemp = current ?: defaultCustomTemp,
            minTemp = minTemp,
            maxTemp = maxTemp,
            allowOff = allowOff,
            onDismiss = { customOpen = false },
            onConfirm = { temp ->
                customOpen = false
                onChange(temp)
            },
        )
    }
}

/** Collapsible category card inside [AdvancedSettingsSheet] with an active-override dot + summary. */
@Composable
private fun ExpandableFieldCard(
    label: String,
    summary: String,
    modified: Boolean,
    initiallyExpanded: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    val interactionSource = remember { MutableInteractionSource() }
    BrandCard(
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        contentPadding = 0.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable(
                            interactionSource = interactionSource,
                            indication = LocalIndication.current,
                            onClick = { expanded = !expanded },
                        ).padding(horizontal = Space.md, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Space.sm),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        BrandSectionLabel(label)
                        if (modified) {
                            Box(
                                Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary),
                            )
                        }
                    }
                    Text(
                        summary,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = stringResource(if (expanded) R.string.ui_collapse_named else R.string.ui_expand_named, label),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(start = Space.md, end = Space.md, bottom = Space.md),
                    verticalArrangement = Arrangement.spacedBy(Space.sm),
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun <T> StepperRow(
    label: String,
    options: List<T>,
    current: T?,
    format: (T) -> String,
    onPick: (T) -> Unit,
) {
    val index = if (current != null && current in options) options.indexOf(current) else -1
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Row(
            modifier =
                Modifier
                    .clip(RoundedCornerShape(Radius.md))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                    .padding(horizontal = Space.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StepButton(Icons.Filled.Remove) { onPick(options[stepIndex(index, -1, options.size)]) }
            Text(
                text = current?.let(format) ?: stringResource(R.string.preset),
                modifier = Modifier.widthIn(min = 62.dp),
                textAlign = TextAlign.Center,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            StepButton(Icons.Filled.Add) { onPick(options[stepIndex(index, +1, options.size)]) }
        }
    }
}

/** Next index on the ladder; an unset field (-1) lands on the middle value. */
private fun stepIndex(
    index: Int,
    delta: Int,
    size: Int,
): Int = if (index < 0) size / 2 else (index + delta).coerceIn(0, size - 1)

@Composable
private fun StepButton(
    icon: ImageVector,
    onClick: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun OptionRow(
    label: String,
    options: List<String>,
    current: String?,
    onSelect: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        BrandSectionLabel(label)
        SegmentedControl(
            options = options,
            selectedIndex = options.indexOf(current).coerceAtLeast(0),
            onSelect = { onSelect(options[it]) },
        )
    }
}
