package world.yemyat.slicepilot.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import world.yemyat.slicepilot.R
import world.yemyat.slicepilot.cloud.CloudPrinter
import world.yemyat.slicepilot.cloud.auth.CloudEmailCodeLogin
import world.yemyat.slicepilot.ui.theme.BrandButton
import world.yemyat.slicepilot.ui.theme.BrandSectionLabel
import world.yemyat.slicepilot.ui.theme.ButtonRole
import world.yemyat.slicepilot.ui.theme.ButtonSize
import world.yemyat.slicepilot.ui.theme.LanternGold
import world.yemyat.slicepilot.ui.theme.Radius
import world.yemyat.slicepilot.ui.theme.SegmentedControl
import world.yemyat.slicepilot.ui.theme.SwatchDot
import world.yemyat.slicepilot.ui.theme.filamentColor
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.res.stringResource

private const val ELEGOO_TERMS_URL = "https://www.elegoo.com/pages/terms-of-service"
private const val ELEGOO_PRIVACY_URL = "https://www.elegoo.com/pages/privacy-policy"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectSheet(
    vm: AppViewModel,
    onDismiss: () -> Unit,
    onAddPrinter: () -> Unit = {},
    onOpenBambuWebSignIn: () -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val printers by vm.printers.collectAsStateWithLifecycle()
    val bambuPrinters by vm.bambuPrinters.collectAsStateWithLifecycle()
    val filaments by vm.filaments.collectAsStateWithLifecycle()
    val selectedPrinter by vm.selectedPrinterState.collectAsStateWithLifecycle()
    val cloudMessage by vm.cloudMessage.collectAsStateWithLifecycle()
    val demoMode by vm.demoModeState.collectAsStateWithLifecycle()
    val bambuLoggedIn by vm.bambuCloudLoggedIn.collectAsStateWithLifecycle()
    val elegooLoggedIn = remember(printers, cloudMessage, demoMode, vm.cloudLoggedIn) { vm.cloudLoggedIn }

    var selectedTab by rememberSaveable {
        mutableIntStateOf(
            if (vm.selectedPrinter?.isLocal == true) 1 else 0,
        )
    }
    // Non-null ("elegoo" | "bambu") switches the sheet body into a focused single-provider sign-in
    // screen so the user never sees nested tab bars stacked on top of each other.
    var activeSignInProvider by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        vm.syncBambuAuthFromPrefs()
    }

    LaunchedEffect(elegooLoggedIn, bambuLoggedIn) {
        if (activeSignInProvider == "elegoo" && elegooLoggedIn) activeSignInProvider = null
        if (activeSignInProvider == "bambu" && bambuLoggedIn) activeSignInProvider = null
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
        dragHandle = { BottomSheetDefaults.DragHandle(color = LanternGold.copy(alpha = 0.45f)) },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (activeSignInProvider) {
                "elegoo" -> {
                    ElegooSignInView(
                        vm = vm,
                        onBack = { activeSignInProvider = null },
                        onSignedIn = { activeSignInProvider = null },
                    )
                }

                "bambu" -> {
                    BambuSignInView(
                        vm = vm,
                        onBack = { activeSignInProvider = null },
                        onOpenWebSignIn = onOpenBambuWebSignIn,
                    )
                }

                else -> {
                    val connectedPrinter = selectedPrinter
                    if (connectedPrinter != null) {
                        Text(stringResource(R.string.manage_printer), fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        Text(
                            if (connectedPrinter.isLocal) stringResource(R.string.cn_connected_over_local_wifi) else stringResource(R.string.cn_connected_over_cloud),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 14.sp,
                        )

                        Surface(
                            shape = RoundedCornerShape(Radius.md),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    if (connectedPrinter.isLocal) Icons.Filled.Wifi else Icons.Filled.CloudDone,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(connectedPrinter.name, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                    Text(
                                        buildString {
                                            append(connectedPrinter.model)
                                            if (connectedPrinter.isLocal && !connectedPrinter.ip.isNullOrBlank()) {
                                                append(" · ")
                                                append(connectedPrinter.ip)
                                            }
                                        },
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(Icons.Filled.Check, null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.connected), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            BrandButton(
                                text = stringResource(R.string.done),
                                onClick = onDismiss,
                                role = ButtonRole.Primary,
                                height = ButtonSize.Medium,
                                modifier = Modifier.weight(1f),
                            )
                            BrandButton(
                                text = stringResource(R.string.disconnect),
                                onClick = { vm.clearSelectedPrinter() },
                                role = ButtonRole.Secondary,
                                height = ButtonSize.Medium,
                                modifier = Modifier.weight(1f),
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                    } else {
                        Text(stringResource(R.string.connect_your_printer), fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        Text(
                            stringResource(R.string.connect_over_a_cloud_account_or_directly_on_your),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 14.sp,
                        )
                    }

                    SegmentedControl(
                        options = listOf(stringResource(R.string.ui_cloud), stringResource(R.string.cn_local_network)),
                        selectedIndex = selectedTab,
                        onSelect = { selectedTab = it },
                    )

                    if (selectedTab == 0) {
                        CloudAccountsOverview(
                            vm = vm,
                            elegooLoggedIn = elegooLoggedIn,
                            demoMode = demoMode,
                            elegooPrinters = printers,
                            bambuLoggedIn = bambuLoggedIn,
                            bambuPrinters = bambuPrinters,
                            filaments = filaments,
                            selectedPrinter = selectedPrinter,
                            onAddElegooPrinter = onAddPrinter,
                            onStartElegooSignIn = { activeSignInProvider = "elegoo" },
                            onStartBambuSignIn = { activeSignInProvider = "bambu" },
                            onSwitchToLocalNetwork = { selectedTab = 1 },
                        )
                    } else {
                        LocalNetworkSection(
                            vm = vm,
                            selectedPrinter = selectedPrinter,
                            filaments = filaments,
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun LocalNetworkSection(
    vm: AppViewModel,
    selectedPrinter: ConnectedPrinter?,
    filaments: Map<String, world.yemyat.slicepilot.cloud.FilamentInfo>,
) {
    val ctx = LocalContext.current
    val scanning by vm.lanScanning.collectAsStateWithLifecycle()
    val lanPrinters by vm.lanPrinters.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        if (lanPrinters.isEmpty()) {
            vm.scanLan(ctx)
        }
    }

    Text(
        stringResource(R.string.print_without_signing_in_when_your_phone_and_pri),
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    BrandButton(
        text = if (scanning) stringResource(R.string.cn_scanning_wifi) else stringResource(R.string.cn_scan_for_printers),
        onClick = { vm.scanLan(ctx) },
        enabled = !scanning,
        loading = scanning,
        icon = { Icon(Icons.Filled.Wifi, null) },
        height = ButtonSize.Medium,
        modifier = Modifier.fillMaxWidth(),
    )

    if (lanPrinters.isNotEmpty()) {
        BrandSectionLabel(stringResource(R.string.cn_found_printers))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            var showFilamentPicker by remember { mutableStateOf(false) }
            val curLanFilament =
                selectedPrinter?.let {
                    filaments[it.serial ?: ""] ?: filaments[it.ip ?: ""] ?: filaments[it.id]
                }

            lanPrinters.forEach { p ->
                val isSelected = selectedPrinter?.let { it.isLocal && (it.serial == p.serial || it.ip == p.ip) } == true
                val filament = filaments[p.serial] ?: filaments[p.ip] ?: (if (isSelected) curLanFilament else null)
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color =
                        if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                    border = if (isSelected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .alpha(if (p.lanMode) 1f else 0.55f)
                            .clickable(enabled = p.lanMode) { vm.selectLanPrinter(p) },
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(p.name.ifBlank { p.model }, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                Text(
                                    "${p.model} · ${p.ip}",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (!p.lanMode) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        stringResource(R.string.cloud_mode_switch_the_printer_to_lan_only_mode_t),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                            if (isSelected) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(Icons.Filled.Check, null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.connected), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                        if (filament != null && filament.present) {
                            Spacer(Modifier.height(10.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier =
                                    Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.surface)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                            ) {
                                val trays =
                                    filament.trays.ifEmpty {
                                        listOf(
                                            world.yemyat.slicepilot.cloud
                                                .LoadedTray(-1, filament.name, filament.name, filament.colorHex),
                                        )
                                    }
                                trays.forEachIndexed { idx, tray ->
                                    if (idx > 0) Spacer(Modifier.width(12.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        SwatchDot(filamentColor(tray.colorHex), Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            tray.type.ifBlank { tray.name }.ifBlank { stringResource(R.string.filament) },
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (selectedPrinter?.isLocal == true) {
                val proto = selectedPrinter.lanPrinter?.protocol
                val credLabel = when (proto) {
                    world.yemyat.slicepilot.cloud.PrinterProtocol.MOONRAKER -> stringResource(R.string.cn_api_key_optional)
                    world.yemyat.slicepilot.cloud.PrinterProtocol.OCTOPRINT -> stringResource(R.string.cn_api_key)
                    world.yemyat.slicepilot.cloud.PrinterProtocol.PRUSALINK -> stringResource(R.string.cn_password_or_api_key)
                    world.yemyat.slicepilot.cloud.PrinterProtocol.FLASHFORGE -> stringResource(R.string.cn_check_code)
                    else -> stringResource(R.string.access_code)
                }
                Spacer(Modifier.height(4.dp))
                BrandButton(
                    text = credLabel,
                    onClick = { vm.requestAccessCodeEntry() },
                    role = ButtonRole.Secondary,
                    icon = { Icon(Icons.Filled.Visibility, null, modifier = Modifier.size(16.dp)) },
                    height = ButtonSize.Small,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                BrandButton(
                    text = stringResource(R.string.change_loaded_filament),
                    onClick = { showFilamentPicker = true },
                    role = ButtonRole.Secondary,
                    icon = { Icon(Icons.Filled.Tune, null, modifier = Modifier.size(16.dp)) },
                    height = ButtonSize.Small,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (showFilamentPicker) {
                FilamentPickerDialog(
                    currentMaterial = curLanFilament?.name ?: "PLA",
                    currentColorHex = curLanFilament?.colorHex ?: "#E0E0E0",
                    spools = vm.lanSpools().map { it.trayId to it.colorHex },
                    currentTrayId = curLanFilament?.trays?.firstOrNull()?.trayId ?: 0,
                    onDismiss = { showFilamentPicker = false },
                    onConfirm = { mat, col, tray ->
                        vm.setLanPrinterFilament(mat, col, tray)
                        showFilamentPicker = false
                    },
                )
            }
        }
    } else if (!scanning) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Filled.Info, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    stringResource(R.string.no_local_printers_detected_yet_make_sure_your_pr),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    // Direct IP / hostname connect for Klipper/Moonraker, OctoPrint, PrusaLink, FlashForge,
    // Creality OS, Bambu Lab LAN, and Anycubic LAN printers.
    MoonrakerManualConnectCard(vm = vm)
}

@Composable
private fun MoonrakerManualConnectCard(vm: AppViewModel) {
    val connecting by vm.moonrakerConnecting.collectAsStateWithLifecycle()
    val error by vm.moonrakerConnectError.collectAsStateWithLifecycle()
    val manualProtocols = remember {
        listOf(
            world.yemyat.slicepilot.cloud.PrinterProtocol.MOONRAKER,
            world.yemyat.slicepilot.cloud.PrinterProtocol.OCTOPRINT,
            world.yemyat.slicepilot.cloud.PrinterProtocol.PRUSALINK,
            world.yemyat.slicepilot.cloud.PrinterProtocol.FLASHFORGE,
            world.yemyat.slicepilot.cloud.PrinterProtocol.CREALITY_WS,
            world.yemyat.slicepilot.cloud.PrinterProtocol.BAMBU_LAN,
            world.yemyat.slicepilot.cloud.PrinterProtocol.ANYCUBIC_LAN,
        )
    }
    var selectedProtoIdx by rememberSaveable { mutableIntStateOf(0) }
    val selectedProto = manualProtocols[selectedProtoIdx.coerceIn(0, manualProtocols.lastIndex)]
    var hostInput by rememberSaveable { mutableStateOf("") }
    var serialInput by rememberSaveable { mutableStateOf("") }
    var apiKeyInput by rememberSaveable { mutableStateOf("") }
    var showApiKey by rememberSaveable { mutableStateOf(false) }

    val needsSerialField =
        selectedProto == world.yemyat.slicepilot.cloud.PrinterProtocol.FLASHFORGE ||
            selectedProto == world.yemyat.slicepilot.cloud.PrinterProtocol.BAMBU_LAN
    val alwaysShowCredField =
        selectedProto == world.yemyat.slicepilot.cloud.PrinterProtocol.OCTOPRINT ||
            selectedProto == world.yemyat.slicepilot.cloud.PrinterProtocol.PRUSALINK ||
            selectedProto == world.yemyat.slicepilot.cloud.PrinterProtocol.FLASHFORGE ||
            selectedProto == world.yemyat.slicepilot.cloud.PrinterProtocol.BAMBU_LAN
    val canToggleOptionalCred = selectedProto == world.yemyat.slicepilot.cloud.PrinterProtocol.MOONRAKER

    val protocolHint = when (selectedProto) {
        world.yemyat.slicepilot.cloud.PrinterProtocol.MOONRAKER ->
            stringResource(R.string.cn_hint_moonraker)
        world.yemyat.slicepilot.cloud.PrinterProtocol.OCTOPRINT ->
            stringResource(R.string.cn_hint_octoprint)
        world.yemyat.slicepilot.cloud.PrinterProtocol.PRUSALINK ->
            stringResource(R.string.cn_hint_prusalink)
        world.yemyat.slicepilot.cloud.PrinterProtocol.FLASHFORGE ->
            stringResource(R.string.cn_hint_flashforge)
        world.yemyat.slicepilot.cloud.PrinterProtocol.CREALITY_WS ->
            stringResource(R.string.cn_hint_creality)
        world.yemyat.slicepilot.cloud.PrinterProtocol.BAMBU_LAN ->
            stringResource(R.string.cn_hint_bambu_lan)
        world.yemyat.slicepilot.cloud.PrinterProtocol.ANYCUBIC_LAN ->
            stringResource(R.string.cn_hint_anycubic)
        else -> ""
    }
    val hostPlaceholder = when (selectedProto) {
        world.yemyat.slicepilot.cloud.PrinterProtocol.OCTOPRINT -> stringResource(R.string.cn_host_hint_octoprint)
        world.yemyat.slicepilot.cloud.PrinterProtocol.FLASHFORGE -> stringResource(R.string.cn_host_hint_port, 8898)
        world.yemyat.slicepilot.cloud.PrinterProtocol.CREALITY_WS -> stringResource(R.string.cn_host_hint_port, 9999)
        world.yemyat.slicepilot.cloud.PrinterProtocol.BAMBU_LAN -> stringResource(R.string.cn_host_hint_port, 8883)
        world.yemyat.slicepilot.cloud.PrinterProtocol.ANYCUBIC_LAN -> stringResource(R.string.cn_host_hint_port, 18910)
        else -> stringResource(R.string.cn_host_hint_default)
    }
    val credLabel = when (selectedProto) {
        world.yemyat.slicepilot.cloud.PrinterProtocol.OCTOPRINT -> stringResource(R.string.cn_octoprint_api_key)
        world.yemyat.slicepilot.cloud.PrinterProtocol.PRUSALINK -> stringResource(R.string.cn_prusalink_password_or_api_key)
        world.yemyat.slicepilot.cloud.PrinterProtocol.FLASHFORGE -> stringResource(R.string.cn_check_code)
        world.yemyat.slicepilot.cloud.PrinterProtocol.BAMBU_LAN -> stringResource(R.string.cn_lan_access_code_8)
        else -> stringResource(R.string.cn_moonraker_api_key_optional)
    }

    Spacer(Modifier.height(4.dp))
    BrandSectionLabel(stringResource(R.string.cn_connect_by_ip))
    Surface(
        shape = RoundedCornerShape(Radius.md),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, LanternGold.copy(alpha = 0.18f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                manualProtocols.forEachIndexed { idx, proto ->
                    val active = idx == selectedProtoIdx
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                        contentColor = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                        border = if (active) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                        modifier = Modifier.clickable(enabled = !connecting) {
                            selectedProtoIdx = idx
                            if (error != null) vm.clearMoonrakerConnectError()
                        },
                    ) {
                        Text(
                            proto.displayName,
                            fontSize = 12.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
            Text(
                protocolHint,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = hostInput,
                onValueChange = {
                    hostInput = it
                    if (error != null) vm.clearMoonrakerConnectError()
                },
                label = { Text(stringResource(R.string.ip_address_or_hostname)) },
                placeholder = { Text(hostPlaceholder) },
                singleLine = true,
                enabled = !connecting,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions =
                    KeyboardActions(
                        onDone = {
                            if (hostInput.isNotBlank() && !connecting) {
                                vm.connectLanByProtocol(selectedProto, hostInput, serialInput, apiKeyInput)
                            }
                        },
                    ),
                modifier = Modifier.fillMaxWidth(),
            )
            if (needsSerialField) {
                OutlinedTextField(
                    value = serialInput,
                    onValueChange = {
                        serialInput = it
                        if (error != null) vm.clearMoonrakerConnectError()
                    },
                    label = {
                        Text(
                            if (selectedProto == world.yemyat.slicepilot.cloud.PrinterProtocol.BAMBU_LAN) {
                                stringResource(R.string.cn_serial_optional)
                            } else {
                                stringResource(R.string.cn_serial_number)
                            },
                        )
                    },
                    singleLine = true,
                    enabled = !connecting,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (alwaysShowCredField || (canToggleOptionalCred && showApiKey)) {
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = {
                        apiKeyInput = it
                        if (error != null) vm.clearMoonrakerConnectError()
                    },
                    label = { Text(credLabel) },
                    singleLine = true,
                    enabled = !connecting,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (error != null) {
                Text(
                    error.orEmpty(),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BrandButton(
                    text = if (connecting) stringResource(R.string.cn_connecting) else stringResource(R.string.connect),
                    onClick = { vm.connectLanByProtocol(selectedProto, hostInput, serialInput, apiKeyInput) },
                    enabled = hostInput.isNotBlank() && !connecting,
                    loading = connecting,
                    height = ButtonSize.Small,
                    modifier = Modifier.weight(1f),
                )
                if (canToggleOptionalCred) {
                    TextButton(onClick = { showApiKey = !showApiKey }) {
                        Text(if (showApiKey) stringResource(R.string.cn_hide_key) else stringResource(R.string.cn_api_key), fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudAccountsOverview(
    vm: AppViewModel,
    elegooLoggedIn: Boolean,
    demoMode: Boolean,
    elegooPrinters: List<CloudPrinter>,
    bambuLoggedIn: Boolean,
    bambuPrinters: List<CloudPrinter>,
    filaments: Map<String, world.yemyat.slicepilot.cloud.FilamentInfo>,
    selectedPrinter: ConnectedPrinter?,
    onAddElegooPrinter: () -> Unit,
    onStartElegooSignIn: () -> Unit,
    onStartBambuSignIn: () -> Unit,
    onSwitchToLocalNetwork: () -> Unit,
) {
    val bambuError by vm.bambuCloudError.collectAsStateWithLifecycle()
    val bambuRegion by vm.bambuCloudRegion.collectAsStateWithLifecycle()
    val bambuUser by vm.bambuCloudUser.collectAsStateWithLifecycle()
    val bambuAuthControl by vm.bambuAuthControl.collectAsStateWithLifecycle()

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // ---- Elegoo Cloud account card ----
        CloudProviderCard(
            monogram = "E",
            title = stringResource(R.string.elegoo_cloud),
            subtitle =
                when {
                    demoMode -> stringResource(R.string.cn_demo_mode_simulated)
                    elegooLoggedIn -> vm.cloudUser.ifEmpty { stringResource(R.string.cn_signed_in) }
                    else -> "Centauri Carbon & Elegoo"
                },
            signedIn = elegooLoggedIn,
            onSignInClick = onStartElegooSignIn,
            headerActions =
                if (elegooLoggedIn) {
                    {
                        if (!demoMode) {
                            IconButton(onClick = onAddElegooPrinter, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Filled.Add, stringResource(R.string.add_elegoo_printer), modifier = Modifier.size(20.dp))
                            }
                        }
                        IconButton(onClick = { vm.refreshPrinters() }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Filled.Refresh, stringResource(R.string.refresh_elegoo_printers), modifier = Modifier.size(20.dp))
                        }
                    }
                } else {
                    null
                },
        ) {
            if (elegooPrinters.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    elegooPrinters.forEach { p ->
                        val isSelected = selectedPrinter?.let { !it.isLocal && !it.isBambuCloud && it.id == p.id } == true
                        PrinterRow(
                            p = p,
                            filament = filaments[p.id],
                            isSelected = isSelected,
                            onClick = { vm.selectCloudPrinter(p) },
                        )
                    }
                }
            } else {
                Text(
                    stringResource(R.string.no_printers_found_yet_in_your_elegoo_account),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                BrandButton(
                    text = stringResource(R.string.add_printer),
                    onClick = onAddElegooPrinter,
                    role = ButtonRole.Secondary,
                    icon = { Icon(Icons.Filled.Add, null, modifier = Modifier.size(18.dp)) },
                    height = ButtonSize.Small,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { vm.signOut() },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                ) {
                    Icon(Icons.Filled.CloudOff, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (demoMode) stringResource(R.string.exit_demo) else stringResource(R.string.sign_out), fontSize = 13.sp)
                }
                if (!demoMode && elegooPrinters.isNotEmpty()) {
                    TextButton(
                        onClick = onAddElegooPrinter,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Icon(Icons.Filled.Add, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.add_printer), fontSize = 13.sp)
                    }
                }
            }
        }

        // ---- Bambu Lab Cloud account card ----
        val bambuRegionLabel =
            if (bambuRegion == world.yemyat.slicepilot.cloud.BambuCloudClient.REGION_CHINA) stringResource(R.string.china) else stringResource(R.string.global)
        CloudProviderCard(
            monogram = "B",
            title = stringResource(R.string.bambu_lab_cloud),
            subtitle =
                if (bambuLoggedIn) {
                    "${bambuUser.ifBlank { stringResource(R.string.cn_bambu_lab_account) }} · $bambuRegionLabel"
                } else {
                    stringResource(R.string.cn_bambu_cloud_printer_models)
                },
            signedIn = bambuLoggedIn,
            onSignInClick = onStartBambuSignIn,
            headerActions =
                if (bambuLoggedIn) {
                    {
                        IconButton(onClick = { vm.refreshBambuPrinters() }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Filled.Refresh, stringResource(R.string.refresh_bambu_printers), modifier = Modifier.size(20.dp))
                        }
                    }
                } else {
                    null
                },
        ) {
            if (!bambuError.isNullOrBlank()) {
                Text(
                    bambuError.orEmpty(),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (bambuPrinters.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    bambuPrinters.forEach { p ->
                        val isSelected = selectedPrinter?.let { it.isBambuCloud && it.id == p.id } == true
                        PrinterRow(
                            p = p,
                            filament = filaments[p.id],
                            isSelected = isSelected,
                            authControlActive = bambuAuthControl[p.id] == true,
                            onClick = { vm.selectCloudPrinter(p) },
                        )
                    }
                }
            } else {
                Text(
                    stringResource(R.string.no_printers_found_in_your_bambu_lab_account_yet),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { vm.bambuCloudSignOut() },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                ) {
                    Icon(Icons.Filled.CloudOff, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.sign_out), fontSize = 13.sp)
                }
            }
        }

        if (!elegooLoggedIn && !bambuLoggedIn) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Filled.Wifi,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    stringResource(R.string.on_local_wi_fi_connect_directly_without_signing),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onSwitchToLocalNetwork,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text(stringResource(R.string.use_wi_fi), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun CloudProviderCard(
    monogram: String,
    title: String,
    subtitle: String,
    signedIn: Boolean,
    onSignInClick: () -> Unit,
    headerActions: (@Composable RowScope.() -> Unit)? = null,
    signedInContent: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(Radius.lg),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
        modifier =
            Modifier
                .fillMaxWidth()
                .then(if (!signedIn) Modifier.clickable(onClick = onSignInClick) else Modifier),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(
                                if (signedIn) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surface
                                },
                            )
                            .border(
                                1.dp,
                                if (signedIn) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                },
                                CircleShape,
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        monogram,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (signedIn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        subtitle,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (signedIn) {
                    if (headerActions != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, content = headerActions)
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.clip(RoundedCornerShape(20.dp)).clickable(onClick = onSignInClick),
                    ) {
                        Text(
                            stringResource(R.string.sign_in),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        )
                    }
                }
            }
            if (signedIn) {
                signedInContent()
            }
        }
    }
}

@Composable
private fun ElegooSignInView(
    vm: AppViewModel,
    onBack: () -> Unit,
    onSignedIn: () -> Unit,
) {
    var loginMethod by rememberSaveable { mutableIntStateOf(0) } // 0 = Password, 1 = Email code
    var email by rememberSaveable { mutableStateOf(vm.savedCloudEmail) }
    var password by rememberSaveable { mutableStateOf(vm.savedCloudPassword) }
    var emailCode by rememberSaveable { mutableStateOf("") }
    var rememberPassword by rememberSaveable { mutableStateOf(vm.rememberCloudPassword) }
    var agreedToElegooTerms by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var sendingCode by remember { mutableStateOf(false) }
    var codeCooldown by rememberSaveable { mutableIntStateOf(0) }
    var codeSentTo by rememberSaveable { mutableStateOf<String?>(null) }
    var codeError by remember { mutableStateOf<String?>(null) }
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    var showTermsDialog by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(codeCooldown) {
        if (codeCooldown > 0) {
            delay(1000L)
            codeCooldown -= 1
        }
    }

    val linkStyle =
        SpanStyle(
            color = MaterialTheme.colorScheme.primary,
            textDecoration = TextDecoration.Underline,
        )
    // Written once, shown twice: beside the checkbox and inside the consent dialog.
    // One translatable sentence; the two link labels are located inside it and annotated.
    val termsLabel = stringResource(R.string.cn_elegoo_terms_of_service)
    val privacyLabel = stringResource(R.string.cn_privacy_policy)
    val termsSentence = stringResource(R.string.cn_terms_agree, termsLabel, privacyLabel)
    val termsColor = MaterialTheme.colorScheme.onSurfaceVariant
    val termsText =
        buildAnnotatedString {
            append(termsSentence)
            addStyle(SpanStyle(color = termsColor), 0, termsSentence.length)
            for ((label, url) in listOf(termsLabel to ELEGOO_TERMS_URL, privacyLabel to ELEGOO_PRIVACY_URL)) {
                val start = termsSentence.indexOf(label)
                if (start >= 0) {
                    addStyle(linkStyle, start, start + label.length)
                    addStringAnnotation(tag = "URL", annotation = url, start = start, end = start + label.length)
                }
            }
        }

    fun signInWithGoogle() {
        vm.startSocialSignIn(context)
    }

    fun sendCode() {
        if (sendingCode || codeCooldown > 0 || !CloudEmailCodeLogin.isValidEmail(email)) return
        sendingCode = true
        codeError = null
        val targetEmail = email.trim()
        vm.sendEmailLoginCode(targetEmail) { cooldown, err ->
            sendingCode = false
            if (cooldown != null) {
                codeCooldown = cooldown
                codeSentTo = targetEmail
            } else {
                codeError = err ?: context.getString(R.string.cl_send_code_failed)
            }
        }
    }

    val canSignIn =
        if (loginMethod == 0) {
            email.isNotBlank() && password.isNotBlank()
        } else {
            CloudEmailCodeLogin.isValidEmail(email) && CloudEmailCodeLogin.isCompleteCode(emailCode)
        }

    fun doSignIn() {
        if (busy || !canSignIn || !agreedToElegooTerms) return
        busy = true
        codeError = null
        if (loginMethod == 0) {
            vm.nativeLogin(email, password) { ok ->
                busy = false
                if (ok) {
                    vm.saveCloudCredentials(email, password, rememberPassword)
                    onSignedIn()
                }
            }
        } else {
            vm.loginWithEmailCode(email, emailCode) { ok ->
                busy = false
                if (ok) {
                    onSignedIn()
                } else {
                    codeError = vm.cloudMessage.value
                }
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
        }
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.sign_in_to_elegoo), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                stringResource(R.string.view_and_print_to_your_elegoo_cloud_printers),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (vm.socialSignInAvailable) {
        OutlinedButton(
            onClick = {
                if (agreedToElegooTerms) signInWithGoogle() else showTermsDialog = true
            },
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) {
            Image(
                painter = painterResource(R.drawable.ic_google),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.sign_in_with_google), fontSize = 16.sp)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            HorizontalDivider(
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.outlineVariant,
            )
            Text(stringResource(R.string.or), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider(
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.outlineVariant,
            )
        }
    }

    OutlinedTextField(
        value = email,
        onValueChange = {
            email = it
            codeError = null
        },
        label = { Text(stringResource(R.string.email)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth(),
    )

    if (loginMethod == 0) {
        var showPassword by rememberSaveable { mutableStateOf(false) }
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text(stringResource(R.string.password)) },
            singleLine = true,
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { doSignIn() }),
            trailingIcon = {
                IconButton(onClick = { showPassword = !showPassword }) {
                    Icon(
                        imageVector = if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = if (showPassword) stringResource(R.string.br_hide_password) else stringResource(R.string.br_show_password),
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clickable { rememberPassword = !rememberPassword },
            ) {
                Checkbox(
                    checked = rememberPassword,
                    onCheckedChange = { rememberPassword = it },
                )
                Text(stringResource(R.string.remember), fontSize = 13.sp)
            }
            TextButton(
                onClick = {
                    loginMethod = 1
                    codeError = null
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text(stringResource(R.string.use_email_code), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    } else {
        OutlinedTextField(
            value = emailCode,
            onValueChange = {
                emailCode = CloudEmailCodeLogin.sanitizeCode(it)
                codeError = null
            },
            label = { Text(stringResource(R.string.verification_code)) },
            placeholder = { Text(stringResource(R.string.str_6_digit_code)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { doSignIn() }),
            trailingIcon = {
                TextButton(
                    onClick = { sendCode() },
                    enabled = !sendingCode && codeCooldown == 0 && CloudEmailCodeLogin.isValidEmail(email),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                ) {
                    Text(
                        text =
                            when {
                                sendingCode -> stringResource(R.string.br_sending)
                                codeCooldown > 0 -> stringResource(R.string.cn_seconds_short, codeCooldown)
                                codeSentTo != null -> stringResource(R.string.br_resend)
                                else -> stringResource(R.string.br_send_code)
                            },
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        if (codeError != null) {
            Text(
                codeError.orEmpty(),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.error,
            )
        } else if (codeSentTo != null) {
            Text(
                stringResource(R.string.br_code_sent_to, codeSentTo.orEmpty()),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(
                onClick = {
                    loginMethod = 0
                    codeError = null
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text(stringResource(R.string.use_password_instead), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable { agreedToElegooTerms = !agreedToElegooTerms },
    ) {
        Checkbox(
            checked = agreedToElegooTerms,
            onCheckedChange = { agreedToElegooTerms = it },
        )
        Spacer(Modifier.width(4.dp))
        ClickableText(
            text = termsText,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
            onClick = { offset ->
                termsText
                    .getStringAnnotations(tag = "URL", start = offset, end = offset)
                    .firstOrNull()
                    ?.let { uriHandler.openUri(it.item) }
            },
        )
    }

    BrandButton(
        text = stringResource(R.string.sign_in),
        onClick = { doSignIn() },
        enabled = !busy && canSignIn && agreedToElegooTerms,
        loading = busy,
        height = ButtonSize.Large,
        modifier = Modifier.fillMaxWidth(),
    )

    if (showTermsDialog) {
        ElegooTermsDialog(
            termsText = termsText,
            onAgree = {
                agreedToElegooTerms = true
                showTermsDialog = false
                signInWithGoogle()
            },
            onDismiss = { showTermsDialog = false },
            onOpenLink = uriHandler::openUri,
        )
    }
}

@Composable
private fun BambuSignInView(
    vm: AppViewModel,
    onBack: () -> Unit,
    onOpenWebSignIn: () -> Unit,
) {
    val signingIn by vm.bambuCloudSigningIn.collectAsStateWithLifecycle()
    val needsCode by vm.bambuCloudNeedsCode.collectAsStateWithLifecycle()
    val pendingEmail by vm.bambuCloudPendingEmail.collectAsStateWithLifecycle()
    val pendingTfaKey by vm.bambuCloudPendingTfaKey.collectAsStateWithLifecycle()
    val needsWebChallenge by vm.bambuCloudNeedsWebChallenge.collectAsStateWithLifecycle()
    val error by vm.bambuCloudError.collectAsStateWithLifecycle()
    val region by vm.bambuCloudRegion.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var email by rememberSaveable { mutableStateOf(vm.bambuCloud.email) }
    var password by rememberSaveable { mutableStateOf("") }
    var showPassword by rememberSaveable { mutableStateOf(false) }
    var code by rememberSaveable { mutableStateOf("") }
    var sendingCode by remember { mutableStateOf(false) }
    var codeCooldown by rememberSaveable { mutableIntStateOf(0) }
    var regionMenuOpen by remember { mutableStateOf(false) }

    LaunchedEffect(needsWebChallenge) {
        if (needsWebChallenge) {
            vm.bambuCloudConsumeWebChallenge()
            onOpenWebSignIn()
        }
    }

    LaunchedEffect(codeCooldown) {
        if (codeCooldown > 0) {
            delay(1000L)
            codeCooldown -= 1
        }
    }

    val isChina = region == world.yemyat.slicepilot.cloud.BambuCloudClient.REGION_CHINA
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
        }
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.sign_in_to_bambu_lab), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                stringResource(R.string.printers_ams_spools_and_live_status),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable { regionMenuOpen = true },
            ) {
                Row(
                    modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (isChina) stringResource(R.string.china) else stringResource(R.string.global),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Icon(
                        Icons.Filled.ArrowDropDown,
                        contentDescription = stringResource(R.string.select_region),
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            DropdownMenu(
                expanded = regionMenuOpen,
                onDismissRequest = { regionMenuOpen = false },
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.global)) },
                    trailingIcon = if (!isChina) { { Icon(Icons.Filled.Check, null, modifier = Modifier.size(16.dp)) } } else null,
                    onClick = {
                        regionMenuOpen = false
                        vm.setBambuCloudRegion(world.yemyat.slicepilot.cloud.BambuCloudClient.REGION_GLOBAL)
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.china)) },
                    trailingIcon = if (isChina) { { Icon(Icons.Filled.Check, null, modifier = Modifier.size(16.dp)) } } else null,
                    onClick = {
                        regionMenuOpen = false
                        vm.setBambuCloudRegion(world.yemyat.slicepilot.cloud.BambuCloudClient.REGION_CHINA)
                    },
                )
            }
        }
    }

    if (!needsCode) {
        if (!isChina) {
            OutlinedButton(
                onClick = { vm.bambuCloudStartGoogleSignIn(context) },
                enabled = !signingIn,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_google),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.sign_in_with_google), fontSize = 16.sp)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                HorizontalDivider(
                    modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                Text(stringResource(R.string.or), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider(
                    modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
            }
        }

        OutlinedTextField(
            value = email,
            onValueChange = { email = it },
            label = { Text(stringResource(R.string.bambu_lab_email)) },
            singleLine = true,
            enabled = !signingIn,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text(stringResource(R.string.password)) },
            singleLine = true,
            enabled = !signingIn,
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions =
                KeyboardActions(
                    onDone = {
                        if (email.isNotBlank() && password.isNotBlank() && !signingIn) {
                            vm.bambuCloudLogin(email, password)
                        }
                    },
                ),
            trailingIcon = {
                IconButton(onClick = { showPassword = !showPassword }) {
                    Icon(
                        imageVector = if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = if (showPassword) stringResource(R.string.br_hide_password) else stringResource(R.string.br_show_password),
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        if (!error.isNullOrBlank()) {
            Text(
                error.orEmpty(),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.error,
            )
        }
        BrandButton(
            text = if (signingIn) stringResource(R.string.cn_signing_in) else stringResource(R.string.sign_in),
            onClick = { vm.bambuCloudLogin(email, password) },
            enabled = !signingIn && email.isNotBlank() && password.isNotBlank(),
            loading = signingIn,
            height = ButtonSize.Large,
            modifier = Modifier.fillMaxWidth(),
        )
        BrandButton(
            text = stringResource(R.string.sign_in_via_browser_apple_facebook_sso),
            onClick = onOpenWebSignIn,
            enabled = !signingIn,
            role = ButtonRole.Secondary,
            height = ButtonSize.Medium,
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        val isTfa = pendingTfaKey.isNotBlank()
        Text(
            if (isTfa) {
                stringResource(R.string.cn_enter_tfa_code_for, pendingEmail)
            } else {
                stringResource(R.string.cn_enter_email_code_for, pendingEmail)
            },
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = code,
            onValueChange = { code = it.filter(Char::isDigit).take(8) },
            label = { Text(if (isTfa) stringResource(R.string.cn_authenticator_code) else stringResource(R.string.verification_code)) },
            placeholder = { Text(stringResource(R.string.str_6_digit_code)) },
            singleLine = true,
            enabled = !signingIn,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions =
                KeyboardActions(
                    onDone = {
                        if (code.length >= 6 && !signingIn) {
                            vm.bambuCloudVerifyCode(code)
                        }
                    },
                ),
            trailingIcon =
                if (!isTfa) {
                    {
                        TextButton(
                            onClick = {
                                if (!sendingCode && codeCooldown == 0 && pendingEmail.isNotBlank()) {
                                    sendingCode = true
                                    vm.bambuCloudSendEmailCode(pendingEmail) { ok, _ ->
                                        sendingCode = false
                                        if (ok) codeCooldown = 60
                                    }
                                }
                            },
                            enabled = !sendingCode && codeCooldown == 0,
                            contentPadding = PaddingValues(horizontal = 12.dp),
                        ) {
                            Text(
                                when {
                                    sendingCode -> stringResource(R.string.br_sending)
                                    codeCooldown > 0 -> stringResource(R.string.cn_seconds_short, codeCooldown)
                                    else -> stringResource(R.string.br_resend)
                                },
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                } else {
                    null
                },
            modifier = Modifier.fillMaxWidth(),
        )
        if (!error.isNullOrBlank()) {
            Text(
                error.orEmpty(),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.error,
            )
        }
        BrandButton(
            text = if (signingIn) stringResource(R.string.cn_verifying) else stringResource(R.string.cn_verify_and_sign_in),
            onClick = { vm.bambuCloudVerifyCode(code) },
            enabled = !signingIn && code.length >= 6,
            loading = signingIn,
            height = ButtonSize.Large,
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(
            onClick = {
                code = ""
                vm.bambuCloudCancelVerification()
            },
            enabled = !signingIn,
        ) {
            Text(stringResource(R.string.back_to_sign_in))
        }
    }
}

/**
 * Consent asked at the moment it is actually needed, so a provider sign-in never has to be ticked
 * into place first. The same agreement the checkbox holds, with its links still clickable — "Agree"
 * stays an informed yes rather than a dismissal, and the box it replaces gets ticked as well.
 */
@Composable
private fun ElegooTermsDialog(
    termsText: AnnotatedString,
    onAgree: () -> Unit,
    onDismiss: () -> Unit,
    onOpenLink: (String) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.terms_and_privacy), fontWeight = FontWeight.Bold) },
        text = {
            ClickableText(
                text = termsText,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                onClick = { offset ->
                    termsText
                        .getStringAnnotations(tag = "URL", start = offset, end = offset)
                        .firstOrNull()
                        ?.let { onOpenLink(it.item) }
                },
            )
        },
        confirmButton = {
            Button(onClick = onAgree) {
                Text(stringResource(R.string.agree))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun PrinterRow(
    p: CloudPrinter,
    filament: world.yemyat.slicepilot.cloud.FilamentInfo?,
    isSelected: Boolean = false,
    authControlActive: Boolean = false,
    onClick: () -> Unit = {},
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        border =
            if (isSelected) {
                BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
            } else {
                BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            },
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.name, fontWeight = FontWeight.SemiBold)
                    if (p.model.isNotEmpty()) Text(p.model, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (isSelected) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(end = 6.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Filled.Check, null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.connected), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                AssistChip(
                    onClick = onClick,
                    label = { Text(if (p.online) stringResource(R.string.online) else stringResource(R.string.offline)) },
                    leadingIcon = {
                        Box(
                            Modifier
                                .size(8.dp)
                                .background(
                                    if (p.online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                    CircleShape,
                                ),
                        )
                    },
                )
            }
            if (p.online && filament != null && filament.present) {
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    val trays =
                        filament.trays.ifEmpty {
                            listOf(
                                world.yemyat.slicepilot.cloud
                                    .LoadedTray(-1, filament.name, filament.name, filament.colorHex),
                            )
                        }
                    trays.forEachIndexed { idx, tray ->
                        if (idx > 0) Spacer(Modifier.width(12.dp))
                        val swatchColor =
                            remember(tray.colorHex) {
                                tray.colorHex?.let {
                                    try {
                                        android.graphics.Color.parseColor(it)
                                    } catch (_: Exception) {
                                        null
                                    }
                                }
                            }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .size(16.dp)
                                    .background(
                                        swatchColor?.let { Color(it) } ?: MaterialTheme.colorScheme.outline,
                                        CircleShape,
                                    ).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                tray.type.ifBlank { tray.name }.ifBlank { stringResource(R.string.filament) },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
            if (p.online && authControlActive) {
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.72f))
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                ) {
                    Icon(
                        Icons.Filled.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        stringResource(R.string.authorization_control_active_live_monitoring_wor),
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
fun AccessCodeDialog(
    printerName: String,
    initialCode: String,
    isMoonraker: Boolean = false,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var code by rememberSaveable { mutableStateOf(initialCode) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (isMoonraker) stringResource(R.string.cn_moonraker_api_key) else stringResource(R.string.access_code),
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (isMoonraker) {
                        stringResource(R.string.cn_moonraker_key_optional_for, printerName)
                    } else {
                        stringResource(R.string.cn_enter_access_code_shown_on, printerName)
                    },
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = code,
                    onValueChange = { raw ->
                        code =
                            if (isMoonraker) {
                                raw.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(64)
                            } else {
                                raw.filter(Char::isLetterOrDigit).take(16)
                            }
                    },
                    label = { Text(if (isMoonraker) stringResource(R.string.cn_api_key) else stringResource(R.string.access_code)) },
                    singleLine = true,
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                    keyboardActions =
                        KeyboardActions(
                            onDone = { if (code.isNotBlank()) onSave(code.trim()) },
                        ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    if (isMoonraker) {
                        stringResource(R.string.cn_moonraker_key_only_needed)
                    } else {
                        stringResource(R.string.cn_no_code_on_screen)
                    },
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(code.trim()) },
                enabled = code.isNotBlank(),
            ) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilamentPickerDialog(
    currentMaterial: String,
    currentColorHex: String?,
    spools: List<Pair<Int, String?>>,
    currentTrayId: Int,
    onDismiss: () -> Unit,
    onConfirm: (String, String, Int) -> Unit,
) {
    val materials = listOf("PLA", "PETG", "ABS", "TPU", "PLA+", "PLA-CF", "PETG-CF", "ASA", "PC", "PA")
    val colors =
        listOf(
            "#FFFFFF" to R.string.cn_color_white,
            "#212121" to R.string.cn_color_black,
            "#9E9E9E" to R.string.cn_color_grey,
            "#E53935" to R.string.cn_color_red,
            "#1E88E5" to R.string.cn_color_blue,
            "#43A047" to R.string.cn_color_green,
            "#FB8C00" to R.string.cn_color_orange,
            "#FDD835" to R.string.cn_color_yellow,
            "#8E24AA" to R.string.cn_color_purple,
            "#00ACC1" to R.string.cn_color_cyan,
            "#D4AF37" to R.string.cn_color_gold,
            "#A1887F" to R.string.cn_color_brown,
        )
    var selectedMat by remember { mutableStateOf(currentMaterial.ifBlank { "PLA" }) }
    var selectedCol by remember { mutableStateOf(currentColorHex ?: "#FFFFFF") }
    var selectedTray by remember { mutableStateOf(currentTrayId) }
    // The printer's own slots when known; the CC2 has four when it never reported.
    val slotOptions = spools.ifEmpty { (0..3).map { it to null as String? } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.set_loaded_filament), fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    stringResource(R.string.material_type),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    materials.forEach { m ->
                        FilterChip(
                            selected = m.equals(selectedMat, ignoreCase = true),
                            onClick = { selectedMat = m },
                            label = { Text(m) },
                        )
                    }
                }

                Text(stringResource(R.string.spool_color), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    colors.forEach { (hex, name) ->
                        val isColSelected = selectedCol.equals(hex, ignoreCase = true)
                        val parsed =
                            try {
                                Color(android.graphics.Color.parseColor(hex))
                            } catch (_: Exception) {
                                Color.Gray
                            }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.clickable { selectedCol = hex },
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(36.dp)
                                        .background(parsed, CircleShape)
                                        .border(
                                            if (isColSelected) 3.dp else 1.dp,
                                            if (isColSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                            CircleShape,
                                        ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isColSelected) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = if (hex == "#FFFFFF" || hex == "#FDD835") Color.Black else Color.White,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(stringResource(name), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                Text(
                    stringResource(R.string.printer_spool),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    slotOptions.forEach { (trayId, trayColorHex) ->
                        FilterChip(
                            selected = selectedTray == trayId,
                            onClick = { selectedTray = trayId },
                            leadingIcon = {
                                val parsed =
                                    remember(trayColorHex) {
                                        trayColorHex?.let {
                                            try {
                                                android.graphics.Color.parseColor(it)
                                            } catch (_: Exception) {
                                                null
                                            }
                                        }
                                    }
                                Box(
                                    Modifier
                                        .size(14.dp)
                                        .background(
                                            parsed?.let { Color(it) } ?: MaterialTheme.colorScheme.outline,
                                            CircleShape,
                                        ).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                                )
                            },
                            label = { Text(stringResource(R.string.ps_slot_n, trayId + 1)) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(selectedMat, selectedCol, selectedTray) }) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
