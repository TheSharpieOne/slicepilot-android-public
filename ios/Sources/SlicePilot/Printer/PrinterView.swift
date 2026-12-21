import SliceKit
import SwiftUI

/// `ui/PrinterScreen.kt` (739 lines) — "The Printer tab — the machine's home screen: identity, live
/// job, live camera and the controls sheet."
///
/// The port keeps Compose's structure and its wording, including the parts that only matter once a
/// printer exists: with no selection the tab shows `DiscoverySection` ("the discovery list, so the
/// tab always shows what it found on the network instead of one button stranded on an empty page"),
/// and with a selection but no status yet it renders the hero exactly as Android does for a printer
/// that has not answered — an idle line, no percentage, no bar, no job controls — because Compose
/// gates all three on `status` and defaults the state to `IDLE`.
///
/// Compose's signature is `PrinterScreen(vm, onOpenConnect)`; `vm` here is `PrinterViewModel`, the
/// printer group the port shares with Home's pill (see that file for why), and `onOpenConnect` is
/// the route into `ui/ConnectSheet.kt`.
///
/// Two of the screen's own children live in files the port has not reached, and are rendered as the
/// same `PortedPlaceholder` the other tabs use rather than being reimplemented from a guess:
/// `ui/PrinterControlsSheet.kt` (the Controls sheet, whose fan gating mirrors Matrix's rules) and
/// `ui/PrinterControlsSheet.kt`'s `CameraStage` (the Agora view the live camera card hosts).
struct PrinterView: View {
    @ObservedObject var vm: PrinterViewModel
    var isTabActive: Bool = true
    var darkTheme: Bool = false
    var animateBackground: Bool = true
    var selectedProfile: String? = nil
    var recommendedProfiles: [String] = []
    var allProfiles: [String] = []
    var nozzleSizes: [String]? = nil
    var selectedNozzle: String = "0.4"
    var onSelectProfile: (String) -> Void = { _ in }
    var onSelectNozzle: (String) -> Void = { _ in }
    var onOpenConnect: () -> Void = {}

    @Environment(\.appColorScheme) private var colors

    @State private var controlsOpen = false
    @State private var profilePickerOpen = false

    var body: some View {
        GeometryReader { proxy in
            let width = proxy.size.width
            let isTwoPane = AdaptiveLayout.useTwoPane(for: width)
            let spec = AdaptiveLayout.feedSpec(for: width)
            let contentMaxWidth = isTwoPane ? spec.maxContentWidth : AdaptiveLayout.mediumSingleColumnMaxWidth

            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    headerRow

                    if let printer = vm.selectedPrinter {
                        let showBambuAuthControlHint =
                            printer.isBambuCloud &&
                            (vm.printStatus?.authorizationControl == true || vm.bambuAuthControl[printer.id] == true)
                        if isTwoPane {
                            HStack(alignment: .top, spacing: Space.lg) {
                                VStack(alignment: .leading, spacing: 18) {
                                    PrinterHero(
                                        vm: vm,
                                        printer: printer,
                                        status: vm.printStatus,
                                        filament: vm.filament(for: printer)
                                    )
                                    if showBambuAuthControlHint {
                                        BambuAuthControlNotice(onManage: onOpenConnect)
                                    }
                                    LiveCameraCard(vm: vm)
                                }
                                .frame(maxWidth: .infinity)

                                VStack(alignment: .leading, spacing: 18) {
                                    SetupCard(
                                        vm: vm,
                                        selectedProfile: selectedProfile,
                                        nozzleSizes: nozzleSizes,
                                        selectedNozzle: selectedNozzle,
                                        onSelectProfile: { profilePickerOpen = true },
                                        onSelectNozzle: onSelectNozzle,
                                        onControls: { controlsOpen = true }
                                    )
                                    if vm.availablePrinters.count > 1 {
                                        OtherPrinters(vm: vm)
                                    }
                                }
                                .frame(maxWidth: .infinity)
                            }
                        } else {
                            PrinterHero(
                                vm: vm,
                                printer: printer,
                                status: vm.printStatus,
                                filament: vm.filament(for: printer)
                            )
                            if showBambuAuthControlHint {
                                BambuAuthControlNotice(onManage: onOpenConnect)
                            }
                            LiveCameraCard(vm: vm)
                            SetupCard(
                                vm: vm,
                                selectedProfile: selectedProfile,
                                nozzleSizes: nozzleSizes,
                                selectedNozzle: selectedNozzle,
                                onSelectProfile: { profilePickerOpen = true },
                                onSelectNozzle: onSelectNozzle,
                                onControls: { controlsOpen = true }
                            )

                            if vm.availablePrinters.count > 1 {
                                OtherPrinters(vm: vm)
                            }
                        }
                    } else {
                        DiscoverySection(vm: vm, onOpenConnect: onOpenConnect)
                    }

                    Spacer().frame(height: 24)
                }
                .padding(.horizontal, spec.horizontalPadding)
                .padding(.top, spec.widthClass == .compact ? 4 : 12)
                .frame(maxWidth: contentMaxWidth, alignment: .leading)
                .frame(maxWidth: .infinity)
            }
            .background {
                SpiritedBackground(darkTheme: darkTheme, animate: animateBackground && isTabActive && !vm.cameraOn)
            }
        }
        .task(id: vm.selectedPrinter?.id) {
            vm.watchSelectedPrinter()
            if isTabActive, vm.selectedPrinter != nil {
                vm.claimCamera(.printerTab)
            } else {
                vm.releaseCamera(.printerTab)
            }
        }
        .onChange(of: isTabActive) { _, active in
            if active, vm.selectedPrinter != nil {
                vm.claimCamera(.printerTab)
            } else {
                vm.releaseCamera(.printerTab)
            }
        }
        .onDisappear { vm.releaseCamera(.printerTab) }
        .sheet(isPresented: $controlsOpen) {
            // Compose: `if (controlsOpen) PrinterControlsSheet(vm = vm, onDismiss = { controlsOpen = false })`.
            PrinterControlsSheet(vm: vm, onDismiss: { controlsOpen = false })
        }
        .sheet(isPresented: $profilePickerOpen) {
            PrinterProfilePickerSheet(
                selected: selectedProfile,
                recommended: recommendedProfiles,
                allProfiles: allProfiles.isEmpty ? recommendedProfiles : allProfiles,
                onSelect: { profile in
                    onSelectProfile(profile)
                    profilePickerOpen = false
                }
            )
        }
        .fullScreenCover(isPresented: Binding(
            get: { vm.cameraFullscreenOwner == .printerTab },
            set: { if !$0 { vm.closeCameraFull() } }
        )) {
            CameraFullscreenView(vm: vm, onDismiss: { vm.closeCameraFull() })
        }
    }

    /// Compose's header row: the 26sp title plus, only when a printer is selected, the "Manage"
    /// text button. Kotlin's comment is why that button exists: it "used to live only inside the
    /// 'Other printers' block, which needs a second printer to exist — with one connected there was
    /// no route back out of it at all."
    private var headerRow: some View {
        HStack {
            Text("Printer")
                .font(.system(size: 26, weight: .bold))                     // Compose: 26.sp Bold
                .foregroundStyle(colors.onBackground)
            Spacer()
            if vm.selectedPrinter != nil {
                Button("Manage") { onOpenConnect() }
                    .buttonStyle(.plain)
                    .foregroundStyle(colors.primary)
            }
        }
    }
}

// MARK: - Bambu Authorization Control notice

private struct BambuAuthControlNotice: View {
    let onManage: () -> Void
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        HStack(alignment: .center, spacing: 10) {
            Image(systemName: "info.circle")
                .font(.system(size: 16))
                .foregroundStyle(colors.onSurfaceVariant)
            Text("Authorization Control is enabled on this printer. Live monitoring works over Bambu Cloud; switch to LAN-Only Developer Mode for direct printing and controls.")
                .font(.system(size: 12))
                .foregroundStyle(colors.onSurfaceVariant)
                .frame(maxWidth: .infinity, alignment: .leading)
            Button("LAN setup") { onManage() }
                .font(.system(size: 12, weight: .semibold))
                .foregroundStyle(colors.primary)
                .buttonStyle(.plain)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(colors.surfaceVariant.opacity(0.65), in: RoundedRectangle(cornerRadius: Radius.md, style: .circular))
        .overlay(
            RoundedRectangle(cornerRadius: Radius.md, style: .circular)
                .strokeBorder(Color.LanternGold.opacity(0.25), lineWidth: 1)
        )
    }
}

// MARK: - The hero (`PrinterScreen.kt:150 PrinterHero`)

/// "The machine: who it is, what it is doing, and how hot it is."
private struct PrinterHero: View {
    /// Compose's `vm: AppViewModel` — the hero needs the view model for the one thing it can act on:
    /// the job controls it shares with the controls sheet.
    let vm: PrinterViewModel
    let printer: ConnectedPrinter
    let status: PrintStatus?

    /// Compose resolves the filament with `remember(printer, filaments)` over the id/serial/ip keys;
    /// `PrinterViewModel.filament(for:)` is that lookup, ported.
    let filament: FilamentInfo?

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        BrandCard {
            VStack(alignment: .leading, spacing: Space.lg) {                 // Compose: spacedBy(16.dp)
                identityRow
                jobSection
                gaugeRow
                if let filament, filament.present {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("Loaded filament")
                            .font(.system(size: 12, weight: .bold))           // Compose: 12.sp, 1.2sp tracking
                            .tracking(1.2)
                            .foregroundStyle(colors.onSurfaceVariant)
                        FilamentSwatches(info: filament)
                    }
                }
            }
        }
    }

    /// The name/model line with the online dot and the LAN/Cloud pill.
    private var identityRow: some View {
        let online = printer.online
        return HStack(spacing: 10) {
            Circle()
                .fill(online ? Color.MossGreen : colors.outline)              // Compose: MossGreen / outline
                .overlay(Circle().strokeBorder(Color.LanternGold.opacity(0.35), lineWidth: 1))
                .frame(width: 12, height: 12)                                  // Compose: Modifier.size(12.dp)
            VStack(alignment: .leading, spacing: 2) {
                Text(printer.name.isEmpty ? printer.model : printer.name)
                    .font(.system(size: 19, weight: .bold))                    // Compose: 19.sp Bold
                    .lineLimit(1)
                Text(printer.model)
                    .font(.system(size: 13))
                    .foregroundStyle(colors.onSurfaceVariant)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)                   // Compose: Modifier.weight(1f)
            SourcePill(isLocal: printer.isLocal)
        }
    }

    /// "Live job: one line of wording for every state, including 'the printer has not answered
    /// yet'… Progress, detail text and the job controls only appear once there is a status to read
    /// them from." The port follows that gate exactly: with `status == nil` only the idle wording
    /// renders, and the Pause/Stop row appears only when a status exists and says the job is live. It
    /// is the very `PrinterJobActions` the controls sheet renders, because Compose shares one
    /// composable between the two — "the hero shows the same buttons in the same situation" — and two
    /// copies of it is the drift that file's header exists to prevent.
    private var jobSection: some View {
        let jobState = status?.state ?? .idle
        let progress = status?.progress ?? 0
        let leveling = status?.isLeveling == true
        return VStack(alignment: .leading, spacing: Space.sm) {
            HStack {
                Text(leveling ? String(localized: "Leveling bed…") : jobState.label)
                    .font(.system(size: 15, weight: .bold))
                    .foregroundStyle(leveling ? colors.primary : colors.onSurfaceVariant)
                Spacer()
                if (1...100).contains(progress) {
                    Text("\(progress)%")
                        .font(.system(size: 15, weight: .bold).monospacedDigit())
                        .foregroundStyle(colors.primary)
                }
            }
            if (1...100).contains(progress) {
                ProgressView(value: Double(progress), total: 100)             // Compose: LinearProgressIndicator 8.dp
                    .tint(colors.primary)
            }
            if let detail = status?.jobDetail {
                Text(detail)
                    .font(.system(size: 12))
                    .foregroundStyle(colors.onSurfaceVariant)
                    .lineLimit(1)
            }
            // Compose: `status?.let { if (it.printing) PrinterJobActions(vm = vm, status = it) }`.
            if let status = status, status.printing {
                PrinterJobActions(vm: vm, status: status)
            }
        }
    }

    /// "Gauges": nozzle and bed always, chamber only when the printer reported one (> 0), which is
    /// Kotlin's condition for the third tile.
    private var gaugeRow: some View {
        HStack(spacing: 10) {
            GaugeTile(label: String(localized: "Nozzle"), current: status?.nozzleTemp, target: status?.nozzleTarget)
            GaugeTile(label: String(localized: "Bed"), current: status?.bedTemp, target: status?.bedTarget)
            if let chamber = status?.chamberTemp, chamber > 0 {
                GaugeTile(label: String(localized: "Chamber"), current: chamber, target: nil)
            }
        }
    }
}

/// `PrinterScreen.kt: SourcePill` — the LAN / Cloud badge next to the printer's name.
private struct SourcePill: View {
    let isLocal: Bool
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        HStack(spacing: 4) {
            Image(systemName: isLocal ? "wifi" : "icloud.fill")
                .font(.system(size: 11))
            Text(isLocal ? "LAN" : "Cloud")
                .font(.system(size: 11, weight: .bold))
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 5)
        .background(colors.surfaceVariant, in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
        .overlay(
            RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                .strokeBorder(Color.LanternGold.opacity(0.22), lineWidth: 1)
        )
        .foregroundStyle(colors.onSurfaceVariant)
    }
}

/// `PrinterScreen.kt: GaugeTile` — one temperature readout: current value with its target underneath.
/// "Only show the set-point row when the printer reported one, so an unread gauge stays a compact
/// two-line tile."
private struct GaugeTile: View {
    let label: String
    let current: Float?
    let target: Float?

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label)
                .font(.system(size: 11, weight: .bold))
                .tracking(0.6)
                .foregroundStyle(colors.onSurfaceVariant)
            Text(current.map { "\($0.round1()) °C" } ?? "—")                   // Compose: round1() or an em dash
                .font(.system(size: 17, weight: .bold).monospacedDigit())
                .lineLimit(1)
            if let target, target > 0 {
                Text("→ \(target.round1()) °C")
                    .font(.system(size: 11))
                    .foregroundStyle(colors.onSurfaceVariant)
                    .lineLimit(1)
            } else if target != nil {
                Text("off")
                    .font(.system(size: 11))
                    .foregroundStyle(colors.onSurfaceVariant)
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .frame(maxWidth: .infinity, alignment: .leading)                       // Compose: Modifier.weight(1f)
        .background(colors.surfaceVariant.opacity(0.6))
        .clipShape(RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
    }
}

/// `PrinterScreen.kt: FilamentSwatches` — "Coloured swatch per loaded tray (falls back to the
/// single reported filament)."
private struct FilamentSwatches: View {
    let info: FilamentInfo
    @Environment(\.appColorScheme) private var colors

    /// Kotlin: `filament.trays.ifEmpty { listOf(LoadedTray(0, filament.name, filament.name,
    /// filament.colorHex)) }`.
    private var trays: [LoadedTray] {
        info.trays.isEmpty
            ? [LoadedTray(trayId: 0, name: info.name, type: info.name, colorHex: info.colorHex)]
            : info.trays
    }

    var body: some View {
        HStack(spacing: 14) {
            ForEach(trays.prefix(4), id: \.trayId) { tray in
                HStack(spacing: 6) {
                    Circle()
                        // Compose: `Color.parseColor(it)` with a runCatching fallback to `outline`.
                        .fill(Color(hex: tray.colorHex ?? "") ?? colors.outline)
                        .overlay(Circle().strokeBorder(colors.outlineVariant, lineWidth: 1))
                        .frame(width: 16, height: 16)
                    Text(tray.type.isEmpty ? tray.name : tray.type)
                        .font(.system(size: 13, weight: .medium))
                        .lineLimit(1)
                }
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(colors.surfaceVariant.opacity(0.6))
        .clipShape(RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
    }
}

// MARK: - The live camera card (`PrinterScreen.kt: LiveCameraCard`)

private struct LiveCameraCard: View {
    @ObservedObject var vm: PrinterViewModel
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            BrandSectionLabel(text: String(localized: "Live camera"))
            ZStack {
                content
            }
            .frame(maxWidth: .infinity)
            .aspectRatio(16.0 / 9.0, contentMode: .fit)
            .background(vm.demoMode ? colors.surfaceVariant : .black)
            .overlay(
                RoundedRectangle(cornerRadius: Radius.md, style: .circular)
                    .strokeBorder(
                        vm.demoMode ? Color.LanternGold.opacity(0.18) : Color.clear,
                        lineWidth: 1
                    )
            )
            .clipShape(RoundedRectangle(cornerRadius: Radius.md, style: .circular))
        }
    }

    @ViewBuilder
    private var content: some View {
        if vm.demoMode {
            VStack(spacing: 6) {
                Image(systemName: "wifi.slash").font(.system(size: 26))
                Text(
                    vm.capturedPhotoCount == 0
                        ? "Demo printer — no camera feed"
                        : "Demo printer — \(vm.capturedPhotoCount) photo(s), no live feed"
                )
                .font(.system(size: 12))
            }
            .foregroundStyle(colors.onSurfaceVariant)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else if vm.cameraOn && (vm.cameraFrameData != nil || vm.cameraRtcView != nil) {
            ZStack(alignment: .bottomTrailing) {
                CameraStageView(
                    frameData: vm.cameraFrameData,
                    rtcView: vm.activeCameraSurface == .printerTab ? vm.cameraRtcView : nil,
                    videoReady: vm.cameraVideoReady,
                    interactiveZoom: true
                )
                CameraOverlayControls(vm: vm, surface: .printerTab, showFullscreenButton: true)
                    .padding(8)
            }
        } else if vm.printStatus?.cameraConnected == false {
            VStack(spacing: 6) {
                Image(systemName: "video.slash")
                    .font(.system(size: 24))
                    .foregroundStyle(.white.opacity(0.75))
                Text("No camera detected on this printer")
                    .font(.system(size: 12))
                    .foregroundStyle(.white.opacity(0.8))
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 18)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else if let err = vm.cameraError {
            VStack(spacing: 8) {
                Image(systemName: "video.slash")
                    .font(.system(size: 22))
                    .foregroundStyle(.white.opacity(0.75))
                Text(err)
                    .font(.system(size: 12))
                    .foregroundStyle(.white.opacity(0.8))
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 18)
                Button("Retry camera") { vm.startCamera(force: true) }
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(Color.BrandCyan)
                    .buttonStyle(.plain)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            VStack(spacing: 8) {
                ProgressView()
                    .tint(colors.primary)
                    .controlSize(.small)
                Text("Starting the camera…")
                    .font(.system(size: 12))
                    .foregroundStyle(.white.opacity(0.8))
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }
}

// MARK: - Setup card (`PrinterScreen.kt: SetupCard`)

/// The card Compose draws for a selected printer: the nozzle-size segmented control. Its content is
/// the same `SegmentedControl` the Files tab uses, fed by the engine's printer catalogue through
/// `nozzleSizesFor(model:)` (ported from `AppViewModel.nozzleSizesFor`), so the segments a printer
/// really has are the ones offered.
private struct SetupCard: View {
    @ObservedObject var vm: PrinterViewModel
    let selectedProfile: String?
    let nozzleSizes: [String]?
    let selectedNozzle: String
    let onSelectProfile: () -> Void
    let onSelectNozzle: (String) -> Void
    let onControls: () -> Void
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: Space.md) {
            SettingsRow(
                icon: "slider.horizontal.3",
                title: String(localized: "Controls"),
                subtitle: String(localized: "Pause · light · temps · fans"),
                onClick: onControls
            )
            SettingsRow(
                icon: "printer.fill",
                title: String(localized: "Slicer profile"),
                subtitle: (selectedProfile?.isEmpty == false) ? selectedProfile! : String(localized: "Choose printer profile"),
                onClick: onSelectProfile
            )
            if let printer = vm.selectedPrinter {
                let sizes = nozzleSizes ?? nozzleSizesFor(
                    model: printer.model,
                    name: printer.name,
                    currentProfile: selectedProfile,
                    isKlipperProtocol: printer.localProtocol == .moonraker
                )
                let labels = sizes.map { "\($0) mm" }
                let idx = max(0, sizes.firstIndex(of: selectedNozzle) ?? sizes.firstIndex(of: "0.4") ?? 0)
                BrandCard {
                    VStack(alignment: .leading, spacing: 6) {
                        BrandSectionLabel(text: String(localized: "Nozzle size"))
                        SegmentedControl(options: labels, selectedIndex: idx) { picked in
                            if sizes.indices.contains(picked) {
                                onSelectNozzle(sizes[picked])
                            }
                        }
                    }
                }
            }
        }
    }
}

// MARK: - Discovery (`PrinterScreen.kt:170 DiscoverySection`)

private struct DiscoverySection: View {
    @ObservedObject var vm: PrinterViewModel
    let onOpenConnect: () -> Void
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: Space.md) {
            if vm.availablePrinters.isEmpty {
                BrandCard {
                    VStack(alignment: .leading, spacing: 14) {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("No printer found yet")
                                .font(.system(size: 17, weight: .bold))
                            Text("Wake the printer on your Wi-Fi, or sign in to the cloud — anything discovered shows up here, ready to connect.")
                                .font(.system(size: 13))
                                .foregroundStyle(colors.onSurfaceVariant)
                        }
                        BrandButton(text: String(localized: "Connect to printer"), onClick: onOpenConnect, fullWidth: true)
                    }
                }
            } else {
                BrandSectionLabel(text: String(localized: "Nearby printers"))
                ForEach(vm.availablePrinters) { printer in
                    Button { vm.selectPrinter(printer) } label: {
                        HStack(spacing: 10) {
                            Circle()
                                .fill(printer.online ? Color.MossGreen : colors.outline)
                                .frame(width: 10, height: 10)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(printer.name.isEmpty ? printer.id : printer.name)
                                    .font(.system(size: 15, weight: .semibold))
                                    .foregroundStyle(colors.onSurface)
                                    .lineLimit(1)
                                Text(printer.isLocal ? "\(printer.model) · \(printer.ip ?? String(localized: "Local"))" : "\(printer.model) · Cloud")
                                    .font(.system(size: 12))
                                    .foregroundStyle(colors.onSurfaceVariant)
                                    .lineLimit(1)
                            }
                            Spacer()
                            Text("Connect")
                                .font(.system(size: 13, weight: .semibold))
                                .foregroundStyle(colors.primary)
                            Image(systemName: "chevron.right")
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundStyle(colors.primary)
                        }
                        .padding(.horizontal, 14)
                        .padding(.vertical, 12)
                        .background(colors.surfaceVariant.opacity(0.6))
                        .clipShape(RoundedRectangle(cornerRadius: Radius.md, style: .circular))
                    }
                    .buttonStyle(.plain)
                }

                HStack {
                    Text("Searching Wi-Fi and cloud")
                        .font(.system(size: 12))
                        .foregroundStyle(colors.onSurfaceVariant)
                    Spacer()
                    Button("Add another") { onOpenConnect() }
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(colors.primary)
                        .buttonStyle(.plain)
                }
                .padding(.top, 4)
            }
        }
    }
}

/// `PrinterScreen.kt`'s "Other printers" row: the chips that switch between printers. Compose uses
/// `FilterChip`s; SwiftUI has no chip, so the port renders the same set as a wrapping row of
/// bordered labels, marking the selected one with the primary tint.
private struct OtherPrinters: View {
    @ObservedObject var vm: PrinterViewModel
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            BrandSectionLabel(text: String(localized: "Other printers"))
            ForEach(vm.availablePrinters) { printer in
                Button { vm.selectPrinter(printer) } label: {
                    HStack {
                        Text(printer.name.isEmpty ? printer.id : printer.name)
                            .font(.system(size: 13, weight: printer.id == vm.selectedPrinter?.id ? .bold : .regular))
                            .lineLimit(1)
                        Spacer()
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                    .background(
                        printer.id == vm.selectedPrinter?.id
                            ? colors.primary.opacity(0.12)
                            : colors.surfaceVariant.opacity(0.5)
                    )
                    .clipShape(Capsule())
                }
                .buttonStyle(.plain)
            }
        }
    }
}
