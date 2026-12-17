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
import androidx.compose.material.icons.filled.Add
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

private data class PrinterBrand(
    val id: String,
    val label: String,
)

private val supportedPrinterBrands =
    listOf(
        PrinterBrand("elegoo", "Elegoo"),
        PrinterBrand("bambu", "Bambu Lab"),
    )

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

    var selectedBrand by rememberSaveable {
        mutableStateOf(
            if (vm.selectedPrinter?.isBambuCloud == true) "bambu" else supportedPrinterBrands.first().id,
        )
    }
    var selectedTab by rememberSaveable {
        mutableIntStateOf(
            if (vm.selectedPrinter?.isLocal == true) 1 else 0,
        )
    }

    LaunchedEffect(Unit) {
        vm.syncBambuAuthFromPrefs()
    }

    LaunchedEffect(selectedPrinter) {
        val sp = selectedPrinter
        if (sp != null && !sp.isLocal) {
            selectedBrand = if (sp.isBambuCloud) "bambu" else "elegoo"
        }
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
            val connectedPrinter = selectedPrinter
            if (connectedPrinter != null) {
                Text("Manage printer", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Connected over ${if (connectedPrinter.isLocal) "local Wi-Fi" else "cloud"} — switch printers or disconnect below.",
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
                                Text("Connected", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BrandButton(
                        text = "Done",
                        onClick = onDismiss,
                        role = ButtonRole.Primary,
                        height = ButtonSize.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    BrandButton(
                        text = "Disconnect",
                        onClick = { vm.clearSelectedPrinter() },
                        role = ButtonRole.Secondary,
                        height = ButtonSize.Medium,
                        modifier = Modifier.weight(1f),
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            } else {
                Text("Connect your printer", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Connect your printer over Cloud (Elegoo or Bambu Lab) or local Wi-Fi.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp,
                )
            }

            SegmentedControl(
                options = listOf("Cloud", "Local Network"),
                selectedIndex = selectedTab,
                onSelect = { selectedTab = it },
            )

            if (selectedTab == 0) {
                if (supportedPrinterBrands.size > 1) {
                    val brandIdx =
                        supportedPrinterBrands.indexOfFirst { it.id == selectedBrand }.coerceAtLeast(0)
                    SegmentedControl(
                        options = supportedPrinterBrands.map { it.label },
                        selectedIndex = brandIdx,
                        onSelect = { idx ->
                            selectedBrand = supportedPrinterBrands[idx].id
                        },
                    )
                }

                when (selectedBrand) {
                    "bambu" -> {
                        BambuCloudSection(
                            vm = vm,
                            printers = bambuPrinters,
                            filaments = filaments,
                            selectedPrinter = selectedPrinter,
                            onOpenWebSignIn = onOpenBambuWebSignIn,
                            onSwitchToLocalNetwork = { selectedTab = 1 },
                        )
                    }

                    else -> {
                        CloudSection(
                            vm = vm,
                            printers = printers,
                            filaments = filaments,
                            selectedPrinter = selectedPrinter,
                            onAddPrinter = onAddPrinter,
                            onSwitchToLocalNetwork = { selectedTab = 1 },
                        )
                    }
                }
            } else {
                LocalNetworkSection(
                    vm = vm,
                    selectedPrinter = selectedPrinter,
                    filaments = filaments,
                )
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
        "Print without signing in when your phone and printer are on the same Wi-Fi.",
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    BrandButton(
        text = if (scanning) "Scanning Wi-Fi…" else "Scan for printers",
        onClick = { vm.scanLan(ctx) },
        enabled = !scanning,
        loading = scanning,
        icon = { Icon(Icons.Filled.Wifi, null) },
        height = ButtonSize.Medium,
        modifier = Modifier.fillMaxWidth(),
    )

    if (lanPrinters.isNotEmpty()) {
        BrandSectionLabel("Found printers")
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
                                        "Cloud mode — switch the printer to LAN-only mode to connect",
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
                                        Text("Connected", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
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
                                            tray.type.ifBlank { tray.name }.ifBlank { "Filament" },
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
                    world.yemyat.slicepilot.cloud.PrinterProtocol.MOONRAKER -> "API key (optional)"
                    world.yemyat.slicepilot.cloud.PrinterProtocol.OCTOPRINT -> "API key"
                    world.yemyat.slicepilot.cloud.PrinterProtocol.PRUSALINK -> "Password / API key"
                    world.yemyat.slicepilot.cloud.PrinterProtocol.FLASHFORGE -> "Check code"
                    else -> "Access code"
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
                    text = "Change loaded filament",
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
                    "No local printers detected yet. Make sure your printer and phone are connected to the same Wi-Fi, then tap Scan.",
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
            "OpenCentauri COSMOS, Snapmaker U1, or any Klipper / Moonraker printer (ports 80 or 7125)."
        world.yemyat.slicepilot.cloud.PrinterProtocol.OCTOPRINT ->
            "Connect to OctoPrint over HTTP (port 80 or 5000) using your Application API key."
        world.yemyat.slicepilot.cloud.PrinterProtocol.PRUSALINK ->
            "Prusa MK4 / CORE One / XL / MINI+ with PrusaLink. Enter your PrusaLink password (or user:password)."
        world.yemyat.slicepilot.cloud.PrinterProtocol.FLASHFORGE ->
            "FlashForge Adventurer 5M / 5M Pro / AD5X / Creator 5 LAN mode (port 8898). Enter Serial Number and Check Code."
        world.yemyat.slicepilot.cloud.PrinterProtocol.CREALITY_WS ->
            "Unrooted Creality OS (K1 / K2 / Hi / Ender-3 V3 / K3) over WebSocket port 9999."
        world.yemyat.slicepilot.cloud.PrinterProtocol.BAMBU_LAN ->
            "Bambu Lab LAN-Only Developer Mode (P1 / A1 / X1 / H2 / P2S). Serial auto-detects from the printer if left blank."
        world.yemyat.slicepilot.cloud.PrinterProtocol.ANYCUBIC_LAN ->
            "Anycubic LAN Mode (Kobra 3 / S1 / X stock firmware) on port 18910."
        else -> ""
    }
    val hostPlaceholder = when (selectedProto) {
        world.yemyat.slicepilot.cloud.PrinterProtocol.OCTOPRINT -> "192.168.1.42 or octopi.local:5000"
        world.yemyat.slicepilot.cloud.PrinterProtocol.FLASHFORGE -> "192.168.1.42 (port 8898)"
        world.yemyat.slicepilot.cloud.PrinterProtocol.CREALITY_WS -> "192.168.1.42 (port 9999)"
        world.yemyat.slicepilot.cloud.PrinterProtocol.BAMBU_LAN -> "192.168.1.42 (port 8883)"
        world.yemyat.slicepilot.cloud.PrinterProtocol.ANYCUBIC_LAN -> "192.168.1.42 (port 18910)"
        else -> "192.168.1.42 or printer.local"
    }
    val credLabel = when (selectedProto) {
        world.yemyat.slicepilot.cloud.PrinterProtocol.OCTOPRINT -> "OctoPrint API key"
        world.yemyat.slicepilot.cloud.PrinterProtocol.PRUSALINK -> "PrusaLink password or API key"
        world.yemyat.slicepilot.cloud.PrinterProtocol.FLASHFORGE -> "Check code"
        world.yemyat.slicepilot.cloud.PrinterProtocol.BAMBU_LAN -> "LAN Access Code (8 chars)"
        else -> "Moonraker API key (optional)"
    }

    Spacer(Modifier.height(4.dp))
    BrandSectionLabel("Connect by IP / Protocol")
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
                label = { Text("IP address or hostname") },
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
                                "Serial number (optional — auto-detected)"
                            } else {
                                "Serial number"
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
                    text = if (connecting) "Connecting…" else "Connect",
                    onClick = { vm.connectLanByProtocol(selectedProto, hostInput, serialInput, apiKeyInput) },
                    enabled = hostInput.isNotBlank() && !connecting,
                    loading = connecting,
                    height = ButtonSize.Small,
                    modifier = Modifier.weight(1f),
                )
                if (canToggleOptionalCred) {
                    TextButton(onClick = { showApiKey = !showApiKey }) {
                        Text(if (showApiKey) "Hide key" else "API key", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudSection(
    vm: AppViewModel,
    printers: List<CloudPrinter>,
    filaments: Map<String, world.yemyat.slicepilot.cloud.FilamentInfo>,
    selectedPrinter: ConnectedPrinter?,
    onAddPrinter: () -> Unit = {},
    onSwitchToLocalNetwork: () -> Unit = {},
) {
    val demoMode by vm.demoModeState.collectAsStateWithLifecycle()
    if (!vm.cloudLoggedIn) {
        var loginMethod by rememberSaveable { mutableIntStateOf(0) }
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
        val termsText =
            buildAnnotatedString {
                withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) {
                    append("I agree to the ")
                }
                pushStringAnnotation(tag = "URL", annotation = ELEGOO_TERMS_URL)
                withStyle(linkStyle) { append("ELEGOO Terms of Service") }
                pop()
                withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) {
                    append(" and ")
                }
                pushStringAnnotation(tag = "URL", annotation = ELEGOO_PRIVACY_URL)
                withStyle(linkStyle) { append("Privacy Policy") }
                pop()
                withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) {
                    append(".")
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
                    codeError = err ?: "Failed to send verification code"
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
                    if (ok) vm.saveCloudCredentials(email, password, rememberPassword)
                }
            } else {
                vm.loginWithEmailCode(email, emailCode) { ok ->
                    busy = false
                    if (!ok) codeError = vm.cloudMessage.value
                }
            }
        }

        Text(
            "Sign in with your Elegoo account to print over the cloud.",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            shape = RoundedCornerShape(Radius.md),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    Icons.Filled.Wifi,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    "On home Wi-Fi? Print over Local Network without signing in.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onSwitchToLocalNetwork,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text("Use Wi-Fi", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (vm.socialSignInAvailable) {
            // Elegoo's own Google flow, opened in a browser tab: the token comes back on the
            // world.yemyat.slicepilot://social/google link (MainActivity → vm.completeSocialSignIn).
            OutlinedButton(
                // The box below no longer gates the provider flow: an untapped agreement asks in a
                // dialog instead, and agreeing there ticks the box for the email form too.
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
                Text("Sign in with Google", fontSize = 16.sp)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                HorizontalDivider(
                    modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                Text(" or ", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider(
                    modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
            }
        }
        SegmentedControl(
            options = listOf("Password", "Email code"),
            selectedIndex = loginMethod,
            onSelect = {
                loginMethod = it
                codeError = null
            },
        )
        OutlinedTextField(
            value = email,
            onValueChange = {
                email = it
                codeError = null
            },
            label = { Text("Email") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        if (loginMethod == 0) {
            var showPassword by rememberSaveable { mutableStateOf(false) }
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("Password") },
                singleLine = true,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { doSignIn() }),
                trailingIcon = {
                    IconButton(onClick = { showPassword = !showPassword }) {
                        Icon(
                            imageVector = if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = if (showPassword) "Hide password" else "Show password",
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable { rememberPassword = !rememberPassword },
            ) {
                Checkbox(
                    checked = rememberPassword,
                    onCheckedChange = { rememberPassword = it },
                )
                Spacer(Modifier.width(8.dp))
                Text("Remember password", fontSize = 14.sp)
            }
        } else {
            OutlinedTextField(
                value = emailCode,
                onValueChange = {
                    emailCode = CloudEmailCodeLogin.sanitizeCode(it)
                    codeError = null
                },
                label = { Text("Verification code") },
                placeholder = { Text("6-digit code") },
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
                                    sendingCode -> "Sending…"
                                    codeCooldown > 0 -> "${codeCooldown}s"
                                    codeSentTo != null -> "Resend"
                                    else -> "Send code"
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
                    "Verification code sent to $codeSentTo. Check your inbox.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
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
            Spacer(Modifier.width(8.dp))
            ClickableText(
                text = termsText,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                onClick = { offset ->
                    termsText
                        .getStringAnnotations(tag = "URL", start = offset, end = offset)
                        .firstOrNull()
                        ?.let { uriHandler.openUri(it.item) }
                },
            )
        }
        BrandButton(
            text = "Sign in",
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
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(vm.cloudUser.ifEmpty { "Signed in" }, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text(
                    if (demoMode) "Demo mode — printing is simulated" else vm.loginPageUrl,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // A printer already in the account used to be the only one this app could ever
            // offer; this is the door to the ones that have not been claimed yet. Demo mode has
            // no account to bind to, so pairing there is simulated the way demo printing is.
            TextButton(onClick = onAddPrinter) {
                Icon(Icons.Filled.Add, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add", fontSize = 14.sp)
            }
            IconButton(onClick = { vm.refreshPrinters() }) {
                Icon(Icons.Filled.Refresh, "Refresh")
            }
        }
        if (printers.isNotEmpty()) {
            BrandSectionLabel("Cloud printers")
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                printers.forEach { p ->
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
            Text("No printers found yet in your Elegoo account.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            BrandButton(
                text = "Add printer",
                onClick = onAddPrinter,
                icon = { Icon(Icons.Filled.Add, null, modifier = Modifier.size(18.dp)) },
                height = ButtonSize.Medium,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { vm.signOut() }) {
                Icon(Icons.Filled.CloudOff, null)
                Spacer(Modifier.width(6.dp))
                Text(if (demoMode) "Exit demo" else "Sign out")
            }
        }
    }
}

@Composable
private fun BambuCloudSection(
    vm: AppViewModel,
    printers: List<CloudPrinter>,
    filaments: Map<String, world.yemyat.slicepilot.cloud.FilamentInfo>,
    selectedPrinter: ConnectedPrinter?,
    onOpenWebSignIn: () -> Unit,
    onSwitchToLocalNetwork: () -> Unit,
) {
    val loggedIn by vm.bambuCloudLoggedIn.collectAsStateWithLifecycle()
    val signingIn by vm.bambuCloudSigningIn.collectAsStateWithLifecycle()
    val needsCode by vm.bambuCloudNeedsCode.collectAsStateWithLifecycle()
    val pendingEmail by vm.bambuCloudPendingEmail.collectAsStateWithLifecycle()
    val pendingTfaKey by vm.bambuCloudPendingTfaKey.collectAsStateWithLifecycle()
    val needsWebChallenge by vm.bambuCloudNeedsWebChallenge.collectAsStateWithLifecycle()
    val error by vm.bambuCloudError.collectAsStateWithLifecycle()
    val region by vm.bambuCloudRegion.collectAsStateWithLifecycle()
    val userLabel by vm.bambuCloudUser.collectAsStateWithLifecycle()
    val bambuAuthControl by vm.bambuAuthControl.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(needsWebChallenge) {
        if (needsWebChallenge) {
            vm.bambuCloudConsumeWebChallenge()
            onOpenWebSignIn()
        }
    }

    if (!loggedIn) {
        var email by rememberSaveable { mutableStateOf(vm.bambuCloud.email) }
        var password by rememberSaveable { mutableStateOf("") }
        var showPassword by rememberSaveable { mutableStateOf(false) }
        var code by rememberSaveable { mutableStateOf("") }
        var sendingCode by remember { mutableStateOf(false) }
        var codeCooldown by rememberSaveable { mutableIntStateOf(0) }

        LaunchedEffect(codeCooldown) {
            if (codeCooldown > 0) {
                delay(1000L)
                codeCooldown -= 1
            }
        }

        Text(
            "Sign in with your Bambu Lab account to view your printers and print over Bambu Cloud.",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            shape = RoundedCornerShape(Radius.md),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    Icons.Filled.Wifi,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    "Using LAN-Only Developer Mode? Connect directly over Wi-Fi without signing in.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onSwitchToLocalNetwork,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text("Use Wi-Fi", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        SegmentedControl(
            options = listOf("Global", "China"),
            selectedIndex = if (region == world.yemyat.slicepilot.cloud.BambuCloudClient.REGION_CHINA) 1 else 0,
            onSelect = { idx ->
                vm.setBambuCloudRegion(
                    if (idx == 1) {
                        world.yemyat.slicepilot.cloud.BambuCloudClient.REGION_CHINA
                    } else {
                        world.yemyat.slicepilot.cloud.BambuCloudClient.REGION_GLOBAL
                    },
                )
            },
        )

        if (!needsCode) {
            if (region != world.yemyat.slicepilot.cloud.BambuCloudClient.REGION_CHINA) {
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
                    Text("Sign in with Google", fontSize = 16.sp)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    HorizontalDivider(
                        modifier = Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                    Text(" or ", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    HorizontalDivider(
                        modifier = Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                }
            }

            OutlinedTextField(
                value = email,
                onValueChange = { email = it },
                label = { Text("Bambu Lab email") },
                singleLine = true,
                enabled = !signingIn,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("Password") },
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
                            contentDescription = if (showPassword) "Hide password" else "Show password",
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
                text = if (signingIn) "Signing in…" else "Sign in",
                onClick = { vm.bambuCloudLogin(email, password) },
                enabled = !signingIn && email.isNotBlank() && password.isNotBlank(),
                loading = signingIn,
                height = ButtonSize.Large,
                modifier = Modifier.fillMaxWidth(),
            )
            BrandButton(
                text = "Sign in via browser (Apple / Facebook / SSO)",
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
                    "Enter the 6-digit code from your authenticator app for $pendingEmail."
                } else {
                    "Enter the 6-digit verification code sent to $pendingEmail."
                },
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = code,
                onValueChange = { code = it.filter(Char::isDigit).take(8) },
                label = { Text(if (isTfa) "Authenticator code" else "Verification code") },
                placeholder = { Text("6-digit code") },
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
                                        sendingCode -> "Sending…"
                                        codeCooldown > 0 -> "${codeCooldown}s"
                                        else -> "Resend"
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
                text = if (signingIn) "Verifying…" else "Verify & Sign in",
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
                Text("Back to sign-in")
            }
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    userLabel.ifBlank { "Bambu Lab account" },
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                )
                Text(
                    "Bambu Cloud (${if (region == world.yemyat.slicepilot.cloud.BambuCloudClient.REGION_CHINA) "China" else "Global"})",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { vm.refreshBambuPrinters() }) {
                Icon(Icons.Filled.Refresh, "Refresh Bambu printers")
            }
        }
        if (!error.isNullOrBlank()) {
            Text(
                error.orEmpty(),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (printers.isNotEmpty()) {
            BrandSectionLabel("Bambu Cloud printers")
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                printers.forEach { p ->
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
                        "No printers found in your Bambu Lab account yet. Bind your printer in Bambu Handy or Bambu Studio, then tap Refresh.",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { vm.bambuCloudSignOut() }) {
                Icon(Icons.Filled.CloudOff, null)
                Spacer(Modifier.width(6.dp))
                Text("Sign out")
            }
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
        title = { Text("Terms & Privacy", fontWeight = FontWeight.Bold) },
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
                Text("Agree")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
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
        shape = RoundedCornerShape(16.dp),
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        border = if (isSelected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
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
                            Text("Connected", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                AssistChip(
                    onClick = onClick,
                    label = { Text(if (p.online) "Online" else "Offline") },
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
                                tray.type.ifBlank { tray.name }.ifBlank { "Filament" },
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
                        "Authorization Control active — live monitoring works over cloud; use LAN-Only Developer Mode for remote print & controls.",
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
                if (isMoonraker) "Moonraker API key" else "Access code",
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (isMoonraker) {
                        "Optional API key for $printerName. OpenCentauri COSMOS does not require an API key on your local Wi-Fi."
                    } else {
                        "Enter the access code shown on $printerName's screen (Settings → Network → LAN Only mode)."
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
                    label = { Text(if (isMoonraker) "API key" else "Access code") },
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
                        "Only needed if your Moonraker server has api_key authentication enabled."
                    } else {
                        "No code on the screen? Update the printer's firmware, then turn on " +
                            "LAN Only mode in its network settings."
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
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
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
            "#FFFFFF" to "White",
            "#212121" to "Black",
            "#9E9E9E" to "Grey",
            "#E53935" to "Red",
            "#1E88E5" to "Blue",
            "#43A047" to "Green",
            "#FB8C00" to "Orange",
            "#FDD835" to "Yellow",
            "#8E24AA" to "Purple",
            "#00ACC1" to "Cyan",
            "#D4AF37" to "Gold",
            "#A1887F" to "Brown",
        )
    var selectedMat by remember { mutableStateOf(currentMaterial.ifBlank { "PLA" }) }
    var selectedCol by remember { mutableStateOf(currentColorHex ?: "#FFFFFF") }
    var selectedTray by remember { mutableStateOf(currentTrayId) }
    // The printer's own slots when known; the CC2 has four when it never reported.
    val slotOptions = spools.ifEmpty { (0..3).map { it to null as String? } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Set Loaded Filament", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    "Material type",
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

                Text("Spool color", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                            Text(name, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                Text(
                    "Printer spool",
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
                            label = { Text("Slot ${trayId + 1}") },
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(selectedMat, selectedCol, selectedTray) }) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}
