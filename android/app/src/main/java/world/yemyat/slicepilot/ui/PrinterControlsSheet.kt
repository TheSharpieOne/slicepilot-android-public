package world.yemyat.slicepilot.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.LayersClear
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import world.yemyat.slicepilot.cloud.PrintJobState
import world.yemyat.slicepilot.cloud.PrintStatus
import world.yemyat.slicepilot.ui.theme.BrandButton
import world.yemyat.slicepilot.ui.theme.BrandCyan
import world.yemyat.slicepilot.ui.theme.BrandSectionLabel
import world.yemyat.slicepilot.ui.theme.ButtonRole
import world.yemyat.slicepilot.ui.theme.ButtonSize
import world.yemyat.slicepilot.ui.theme.LanternGold
import world.yemyat.slicepilot.ui.theme.Radius
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.res.stringResource
import world.yemyat.slicepilot.R

/**
 * Everything that can be set on the machine, in one sheet: the job actions, the case
 * light, the temperature targets and the fans.
 *
 * The Printer tab keeps the hero and the live camera on screen and everything else
 * here, so the tab stays a dashboard instead of turning into a settings form (the
 * dark print-monitor page in [DeviceStatusScreen] shows the same controls inline,
 * because there the controls *are* the page).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrinterControlsSheet(
    vm: AppViewModel,
    onDismiss: () -> Unit,
) {
    val status by vm.printStatus.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)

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
                    .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Every control below needs a real answer from the printer — a slider at a
            // made-up temperature is worse than no slider, so while the printer has not
            // answered the sheet says so instead of showing empty fields.
            val current: PrintStatus? = status
            if (current == null) {
                Text(
                    stringResource(R.string.reading_the_printer_controls_appear_as_soon_as_i),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                // Job actions only when a job exists — an idle printer has nothing to
                // pause, and the hero shows the same buttons in the same situation.
                if (current.printing) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        BrandSectionLabel(stringResource(R.string.ps_print_job))
                        PrinterJobActions(vm = vm, status = current)
                    }
                }

                if (current.live) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        BrandSectionLabel(stringResource(R.string.ps_case_light))
                        CaseLightToggle(vm = vm, on = current.lightOn == true)
                    }
                }

                if (current.printing) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        BrandSectionLabel(stringResource(R.string.print_speed))
                        PrintSpeedControls(vm = vm, status = current)
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BrandSectionLabel(stringResource(R.string.ps_temperature_targets))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TargetPicker(
                            label = stringResource(R.string.nozzle),
                            dialogTitle = stringResource(R.string.nozzle_temperature),
                            currentTemp = current.nozzleTarget?.toInt() ?: -1,
                            presets = listOf(0, 180, 200, 220, 240, 260),
                            maxTemp = LIVE_NOZZLE_TEMP_MAX,
                            defaultCustomTemp = 210,
                            onPick = { vm.setNozzleTarget(it) },
                            modifier = Modifier.weight(1f),
                        )
                        TargetPicker(
                            label = stringResource(R.string.bed),
                            dialogTitle = stringResource(R.string.bed_temperature),
                            currentTemp = current.bedTarget?.toInt() ?: -1,
                            presets = listOf(0, 45, 60, 80, 100),
                            maxTemp = BED_TEMP_MAX,
                            defaultCustomTemp = 60,
                            onPick = { vm.setBedTarget(it) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BrandSectionLabel(stringResource(R.string.ps_fans))
                    FanControls(vm = vm, status = current, printing = current.printing)
                }

                if (current.live && (vm.supportsStandaloneBedLeveling() || current.isLeveling)) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        BrandSectionLabel(stringResource(R.string.ps_calibration))
                        StandaloneBedLevelControl(
                            vm = vm,
                            status = current,
                            canTrigger = vm.supportsStandaloneBedLeveling(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StandaloneBedLevelControl(
    vm: AppViewModel,
    status: PrintStatus,
    canTrigger: Boolean,
) {
    var confirmLevel by remember { mutableStateOf(false) }

    if (confirmLevel) {
        AlertDialog(
            onDismissRequest = { confirmLevel = false },
            title = { Text(stringResource(R.string.level_bed_now)) },
            text = {
                Text(
                    stringResource(R.string.the_printer_will_home_all_axes_and_probe_a_full),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmLevel = false
                        vm.levelBed()
                    },
                ) { Text(stringResource(R.string.start_leveling)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmLevel = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    if (canTrigger) {
        val busy = status.printing || status.isLeveling
        BrandButton(
            text = if (status.isLeveling) stringResource(R.string.ui_leveling_bed) else stringResource(R.string.level_bed),
            onClick = { confirmLevel = true },
            enabled = !busy,
            role = ButtonRole.Secondary,
            icon = { Icon(Icons.Filled.GridOn, null, modifier = Modifier.size(16.dp)) },
            height = ButtonSize.Small,
            modifier = Modifier.fillMaxWidth(),
        )
    } else if (status.isLeveling) {
        Text(
            stringResource(R.string.auto_bed_leveling_in_progress),
            fontSize = 13.sp,
            color = LanternGold,
            fontWeight = FontWeight.Medium,
        )
    }
}

/**
 * Pause / Resume and Stop for a running job, with the two confirmations. Shared by
 * the tab hero (where a job is on screen, so the buttons belong there) and the
 * controls sheet.
 */
@Composable
fun PrinterJobActions(
    vm: AppViewModel,
    status: PrintStatus,
    modifier: Modifier = Modifier,
) {
    var confirmPause by remember { mutableStateOf(false) }
    var confirmStop by remember { mutableStateOf(false) }
    var skipSheetOpen by remember { mutableStateOf(false) }
    val paused = status.state.isPaused

    if (skipSheetOpen && status.canExcludeObjects) {
        SkipPartSheet(
            status = status,
            onExclude = { vm.excludePrintObject(it) },
            onDismiss = { skipSheetOpen = false },
        )
    }

    if (confirmPause) {
        AlertDialog(
            onDismissRequest = { confirmPause = false },
            title = { Text(stringResource(R.string.pause_print)) },
            text = {
                Text(stringResource(R.string.the_printer_will_pause_at_the_current_position_y))
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmPause = false
                    vm.pausePrint()
                }) { Text(stringResource(R.string.pause)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmPause = false }) { Text(stringResource(R.string.keep_printing)) }
            },
        )
    }
    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text(stringResource(R.string.stop_print_f43cf8)) },
            text = {
                Text(
                    stringResource(R.string.the_print_will_be_stopped_and_the_printer_will_c),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmStop = false
                    vm.stopPrintJob()
                }) { Text(stringResource(R.string.stop_print), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmStop = false }) { Text(stringResource(R.string.keep_printing)) }
            },
        )
    }

    // Both actions used to be plain M3 buttons with hand-picked container
    // colours; they now ask for their role, so "resume" and "stop" look the way
    // they look everywhere else in the app.
    val transitioning =
        status.state == PrintJobState.PAUSING ||
            status.state == PrintJobState.RESUMING ||
            status.state == PrintJobState.STOPPING
    val pauseLabel =
        when (status.state) {
            PrintJobState.PAUSING -> stringResource(R.string.ui_pausing)
            PrintJobState.RESUMING -> stringResource(R.string.ui_resuming)
            else -> if (paused) stringResource(R.string.resume) else stringResource(R.string.pause)
        }
    val stopLabel = if (status.state == PrintJobState.STOPPING) stringResource(R.string.ui_stopping) else stringResource(R.string.stop)
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BrandButton(
                text = pauseLabel,
                onClick = {
                    if (paused) vm.resumePrint() else confirmPause = true
                },
                enabled = !transitioning,
                modifier = Modifier.weight(1f),
                role = if (paused) ButtonRole.Primary else ButtonRole.Tonal,
                icon = {
                    Icon(
                        if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                        null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                height = ButtonSize.Small,
            )
            BrandButton(
                text = stopLabel,
                onClick = { confirmStop = true },
                enabled = !transitioning,
                modifier = Modifier.weight(1f),
                role = ButtonRole.Destructive,
                icon = { Icon(Icons.Filled.Stop, null, modifier = Modifier.size(16.dp)) },
                height = ButtonSize.Small,
            )
        }
        if (status.canExcludeObjects) {
            val activeCount = status.objects.count { it.name !in status.excludedObjects }
            BrandButton(
                text = stringResource(R.string.ui_skip_a_part_count, activeCount, status.objects.size),
                onClick = { skipSheetOpen = true },
                modifier = Modifier.fillMaxWidth(),
                role = ButtonRole.Secondary,
                icon = { Icon(Icons.Filled.LayersClear, null, modifier = Modifier.size(16.dp)) },
                height = ButtonSize.Small,
            )
        }
    }
}

/** Case light as a labeled pill, so it doesn't read like a notification badge. */
@Composable
private fun CaseLightToggle(
    vm: AppViewModel,
    on: Boolean,
) {
    val shape = RoundedCornerShape(Radius.sm)
    Surface(
        onClick = { vm.setCaseLight(!on) },
        shape = shape,
        color = if (on) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, LanternGold.copy(alpha = if (on) 0.45f else 0.18f)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Icon(
                Icons.Filled.Lightbulb,
                null,
                modifier = Modifier.size(16.dp),
                tint = if (on) LanternGold else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                if (on) stringResource(R.string.ui_on) else stringResource(R.string.ui_off),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A temperature set-point picker: current value, quick presets, and a custom °C dialog. */
@Composable
private fun TargetPicker(
    label: String,
    dialogTitle: String,
    currentTemp: Int,
    presets: List<Int>,
    maxTemp: Int,
    defaultCustomTemp: Int,
    onPick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    var customOpen by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(Radius.sm)
    Surface(
        onClick = { expanded = true },
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, LanternGold.copy(alpha = 0.18f)),
        modifier = modifier,
    ) {
        Box {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        label,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        letterSpacing = 0.6.sp,
                    )
                    Text(
                        if (currentTemp <= 0) stringResource(R.string.ui_off) else "$currentTemp °C",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
                Icon(
                    Icons.Filled.ArrowDropDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                presets.forEach { t ->
                    DropdownMenuItem(
                        text = { Text(if (t == 0) stringResource(R.string.ui_off) else "$t °C") },
                        onClick = {
                            expanded = false
                            onPick(t)
                        },
                    )
                }
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.custom_4b7ed7), fontWeight = FontWeight.SemiBold) },
                    onClick = {
                        expanded = false
                        customOpen = true
                    },
                )
            }
        }
    }
    if (customOpen) {
        CustomTemperatureDialog(
            title = dialogTitle,
            initialTemp = if (currentTemp > 0) currentTemp else defaultCustomTemp,
            minTemp = 0,
            maxTemp = maxTemp,
            allowOff = true,
            onDismiss = { customOpen = false },
            onConfirm = { temp ->
                customOpen = false
                onPick(temp)
            },
        )
    }
}

/** Live print speed mode picker (Silent / Balanced / Sport / Ludicrous + optional Custom %). */
@Composable
internal fun PrintSpeedControls(
    vm: AppViewModel,
    status: PrintStatus,
    modifier: Modifier = Modifier,
) {
    val presets = vm.speedModePresets()
    val customRange = vm.customSpeedPercentRange()
    var customOpen by remember { mutableStateOf(false) }
    val currentPct = status.speedPercent
    val matchedPresetIndex = presets.indexOfFirst { it.second == currentPct }
    val activeMode = if (matchedPresetIndex >= 0) matchedPresetIndex else status.speedMode.coerceIn(0, 3)
    val isCustom = status.reportedSpeedPercent != null && matchedPresetIndex < 0

    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text =
                    if (isCustom) {
                        stringResource(R.string.ps_speed_custom, currentPct)
                    } else {
                        stringResource(R.string.ps_speed_preset, presets[activeMode].first, currentPct)
                    },
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (customRange != null) {
                TextButton(
                    onClick = { customOpen = true },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(stringResource(R.string.custom_4b7ed7), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            presets.forEachIndexed { idx, (name, pct) ->
                val selected = !isCustom && activeMode == idx
                Surface(
                    onClick = { vm.setPrintSpeedMode(idx) },
                    shape = RoundedCornerShape(Radius.sm),
                    color =
                        if (selected) {
                            BrandCyan.copy(alpha = 0.16f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                    border =
                        BorderStroke(
                            1.dp,
                            if (selected) BrandCyan else LanternGold.copy(alpha = 0.18f),
                        ),
                    modifier = Modifier.weight(1f),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    ) {
                        Text(
                            name,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) BrandCyan else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                        )
                        Text(
                            "$pct%",
                            fontSize = 10.sp,
                            color = if (selected) BrandCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }

    if (customOpen && customRange != null) {
        CustomSpeedDialog(
            initialPercent = currentPct,
            minPercent = customRange.first,
            maxPercent = customRange.last,
            onDismiss = { customOpen = false },
            onConfirm = { pct ->
                customOpen = false
                vm.setPrintSpeedPercent(pct)
            },
        )
    }
}

/** Numeric dialog for custom print speed % (Klipper/Moonraker M220 and CC1 SDCP). */
@Composable
internal fun CustomSpeedDialog(
    initialPercent: Int,
    minPercent: Int,
    maxPercent: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var text by remember(initialPercent) {
        mutableStateOf(initialPercent.coerceIn(minPercent, maxPercent).toString())
    }
    val parsed = text.trim().toIntOrNull()
    val valid = parsed != null && parsed in minPercent..maxPercent

    fun step(delta: Int) {
        val base = parsed ?: initialPercent.coerceIn(minPercent, maxPercent)
        text = (base + delta).coerceIn(minPercent, maxPercent).toString()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.print_speed)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedButton(
                        onClick = { step(-10) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text("-10%", fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedTextField(
                        value = text,
                        onValueChange = { raw ->
                            text = raw.filter { it.isDigit() }.take(3)
                        },
                        singleLine = true,
                        suffix = { Text("%") },
                        isError = text.isNotEmpty() && !valid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = { step(10) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text("+10%", fontWeight = FontWeight.SemiBold)
                    }
                }
                Text(
                    text = stringResource(R.string.ps_range_percent, minPercent, maxPercent),
                    fontSize = 12.sp,
                    color =
                        if (text.isNotEmpty() && !valid) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = { parsed?.let(onConfirm) },
            ) {
                Text(stringResource(R.string.set), fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

/** Shared numeric dialog for custom nozzle or bed temperature (°C) with +/- 5° steppers. */
@Composable
internal fun CustomTemperatureDialog(
    title: String,
    initialTemp: Int,
    minTemp: Int,
    maxTemp: Int,
    allowOff: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var text by remember(title, initialTemp) {
        mutableStateOf(initialTemp.coerceIn(minTemp, maxTemp).toString())
    }
    val parsed = text.trim().toIntOrNull()
    val valid = parsed != null && parsed in minTemp..maxTemp

    fun step(delta: Int) {
        val base = parsed ?: initialTemp.coerceIn(minTemp, maxTemp)
        text = (base + delta).coerceIn(minTemp, maxTemp).toString()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedButton(
                        onClick = { step(-5) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text("-5°", fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedTextField(
                        value = text,
                        onValueChange = { raw ->
                            text = raw.filter { it.isDigit() }.take(3)
                        },
                        singleLine = true,
                        suffix = { Text("°C") },
                        isError = text.isNotEmpty() && !valid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = { step(5) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text("+5°", fontWeight = FontWeight.SemiBold)
                    }
                }
                Text(
                    text =
                        if (allowOff && minTemp == 0) {
                            stringResource(R.string.ps_range_temp_off, minTemp, maxTemp)
                        } else {
                            stringResource(R.string.ps_range_temp, minTemp, maxTemp)
                        },
                    fontSize = 12.sp,
                    color =
                        if (text.isNotEmpty() && !valid) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = { parsed?.let(onConfirm) },
            ) {
                Text(stringResource(R.string.set), fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

/**
 * Fan speeds. While printing the firmware drives them from the G-code (and Matrix
 * mirrors that by hiding the sliders), so the speeds are shown but not editable;
 * when idle the sliders follow the printer until the user drags one.
 */
@Composable
private fun FanControls(
    vm: AppViewModel,
    status: PrintStatus,
    printing: Boolean,
) {
    if (printing) {
        val shape = RoundedCornerShape(Radius.sm)
        Surface(
            shape = shape,
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Text(
                    stringResource(R.string.printer_controlled),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    stringResource(R.string.ps_fan_model_aux, status.partFanSpeed.pct(), status.auxFanSpeed.pct()),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        return
    }

    val modelPctFromStatus = (status.partFanSpeed.coerceIn(0, 255) * 100 + 127) / 255
    val auxPctFromStatus = (status.auxFanSpeed.coerceIn(0, 255) * 100 + 127) / 255
    var modelPct by remember { mutableIntStateOf(modelPctFromStatus) }
    var auxPct by remember { mutableIntStateOf(auxPctFromStatus) }
    LaunchedEffect(modelPctFromStatus) { modelPct = modelPctFromStatus }
    LaunchedEffect(auxPctFromStatus) { auxPct = auxPctFromStatus }

    FanSlider(
        label = stringResource(R.string.model_fan),
        percent = modelPct,
        onValueChange = { modelPct = it },
        onCommit = { vm.setFanSpeed(it) },
    )
    FanSlider(
        label = stringResource(R.string.aux_fan),
        percent = auxPct,
        onValueChange = { auxPct = it },
        onCommit = { vm.setAuxFanSpeed(it) },
    )
}

@Composable
private fun FanSlider(
    label: String,
    percent: Int,
    onValueChange: (Int) -> Unit,
    onCommit: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                label,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text("$percent%", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = percent.toFloat(),
            onValueChange = { onValueChange(it.toInt()) },
            onValueChangeFinished = { onCommit(percent) },
            valueRange = 0f..100f,
            colors = SliderDefaults.colors(thumbColor = BrandCyan, activeTrackColor = BrandCyan),
        )
    }
}

/** PWM 0-255 → "80%", the unit the firmware reports fan speeds in. */
private fun Int.pct(): String = "${(this * 100) / 255}%"

/** Whether a job occupies the printer (so its controls are locked to the firmware). */
internal val PrintStatus.printing: Boolean
    get() =
        state == PrintJobState.PRINTING || state == PrintJobState.PAUSING ||
            state == PrintJobState.PAUSED || state == PrintJobState.RESUMING ||
            state == PrintJobState.STOPPING
