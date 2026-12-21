package world.yemyat.slicepilot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import world.yemyat.slicepilot.ui.theme.BrandButton
import world.yemyat.slicepilot.ui.theme.BrandCard
import world.yemyat.slicepilot.ui.theme.ButtonSize
import world.yemyat.slicepilot.ui.theme.DetailRow
import world.yemyat.slicepilot.ui.theme.SettingsRow
import world.yemyat.slicepilot.ui.theme.Space
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.res.stringResource
import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R

/**
 * The slice step: what was picked, and the only place the slicer's own settings live.
 *
 * This screen used to draw those settings as three hand-built cards - Support, Advanced, Speed -
 * with a "Custom slice settings" switch gating a wall of sliders, while Print setup offered the
 * quality preset and Home offered presets. Same `SliceConfig`, three UIs, three looks. The cards
 * and the switch are gone: the summary stays (as a [BrandCard] of [DetailRow]s), and the settings
 * open into the one [AdvancedSettingsSheet]. The switch had nothing left to say - clearing every
 * override, which the sheet's Reset does, *is* "follow the quality preset".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SliceScreen(vm: AppViewModel) {
    val config by vm.config.collectAsStateWithLifecycle()
    val mesh by vm.mesh.collectAsStateWithLifecycle()
    val quality by vm.setupQuality.collectAsStateWithLifecycle()
    val plate by vm.setupPlate.collectAsStateWithLifecycle()
    val material by vm.setupMaterial.collectAsStateWithLifecycle()
    val printer by vm.selectedPrinterState.collectAsStateWithLifecycle()
    val nozzle by vm.selectedNozzle.collectAsStateWithLifecycle()
    var showAdvanced by remember { mutableStateOf(false) }

    val multiAssignments = remember(config.printer) { vm.activeMultiColourAssignments() }
    val materialLabel =
        remember(material, multiAssignments) {
            if (multiAssignments.size > 1) {
                multiAssignments.count { it.used }.coerceAtLeast(multiAssignments.size).let {
                    AppStrings.plural(R.plurals.ui_multicolour_ams_spools, it, it)
                }
            } else {
                material?.let { key ->
                    vm.printSetupMaterials().firstOrNull { it.key == key }?.label
                } ?: "—"
            }
        }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.slice), fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = { vm.goBack() }) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Space.lg),
            verticalArrangement = Arrangement.spacedBy(Space.md),
        ) {
            BrandCard {
                Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                    DetailRow(
                        label = stringResource(R.string.printer),
                        value =
                            printer?.let {
                                "${it.name} · ${it.model}${if (it.isLocal) " (${stringResource(R.string.ui_local)})" else ""}"
                            } ?: "—",
                    )
                    DetailRow(label = stringResource(R.string.nozzle), value = "$nozzle mm")
                    DetailRow(label = stringResource(R.string.material), value = materialLabel)
                    DetailRow(label = stringResource(R.string.build_plate), value = plate)
                    DetailRow(label = stringResource(R.string.quality), value = quality)
                }
            }

            SettingsRow(
                icon = Icons.Filled.Tune,
                title = stringResource(R.string.advanced_settings),
                subtitle = advancedSummary(config),
                onClick = { showAdvanced = true },
            )

            BrandButton(
                text = stringResource(R.string.slice),
                onClick = { vm.startSlice(bedType = vm.bedTypeForPlate(plate), autoPrint = false) },
                enabled = vm.modelPath != null && printer != null && material != null && mesh != null,
                icon = {
                    Icon(
                        Icons.Filled.ContentCut,
                        contentDescription = null,
                        tint = Color.White,
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                height = ButtonSize.Large,
            )
        }
    }

    if (showAdvanced) {
        AdvancedSettingsSheet(
            vm = vm,
            onDismiss = { showAdvanced = false },
        )
    }
}
