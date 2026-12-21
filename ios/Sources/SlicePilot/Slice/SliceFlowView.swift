//
//  SliceFlowView.swift
//
//  Port of `SlicingScreen` and `SlicePreviewScreen` from
//  `android/app/src/main/java/world/yemyat/slicepilot/ui/SliceScreens.kt`.
//
//  Drives the real linked C++ `SliceEngine.sliceWithOverrides(...)` with live progress callbacks,
//  parses the exported G-code file with `GcodeStatsParser`, and lets the user archive the G-code
//  into `GcodeHistoryStore` or launch `PrintMonitorView`.
//

import SliceKit
import SwiftUI

enum SliceFlowPhase: Equatable {
    case slicing(progress: Double, stage: String)
    case preview(gcodePath: String, stats: GcodeStats, toolpath: GcodeToolpath)
    case failed(message: String)
}

@MainActor
final class SliceFlowViewModel: ObservableObject {
    private static let bedLevelingKey = "slicepilot.bed_leveling"

    @Published var phase: SliceFlowPhase = .slicing(progress: 0, stage: String(localized: "Preparing slice…"))
    @Published var bedLeveling: Bool = UserDefaults.standard.bool(forKey: bedLevelingKey) {
        didSet {
            UserDefaults.standard.set(bedLeveling, forKey: Self.bedLevelingKey)
        }
    }
    @Published var savedToHistory: Bool = false
    @Published var previewPrinterProfile: String? = nil

    // Preview viewport controls owned by the ViewModel so state persists reliably across SwiftUI updates.
    @Published var selectedLayer: Double = 1
    @Published var colorMode: GcodeColorMode = .filament
    @Published var hiddenParts: Set<GcodePart> = []
    @Published var showTravel: Bool = false
    @Published var isolateLayer: Bool = false
    @Published var pathProgress: Double = 1.0
    @Published var playingPath: Bool = false

    private var pollTask: Task<Void, Never>?
    private var playTask: Task<Void, Never>?

    private func resetPreviewControls(totalLayers: Int) {
        stopPlayback()
        selectedLayer = Double(max(1, totalLayers))
        colorMode = .filament
        hiddenParts = []
        showTravel = false
        isolateLayer = false
        pathProgress = 1.0
    }

    func togglePartVisibility(_ part: GcodePart) {
        if hiddenParts.contains(part) {
            hiddenParts.remove(part)
        } else {
            hiddenParts.insert(part)
        }
    }

    func togglePathPlayback() {
        if playingPath {
            stopPlayback()
            return
        }
        playingPath = true
        if pathProgress >= 0.98 { pathProgress = 0.02 }
        playTask?.cancel()
        playTask = Task { @MainActor [weak self] in
            while let self, self.playingPath && !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(45))
                guard self.playingPath && !Task.isCancelled else { break }
                let next = self.pathProgress + 0.015
                if next >= 1.0 {
                    self.pathProgress = 1.0
                    self.playingPath = false
                    break
                } else {
                    self.pathProgress = next
                }
            }
        }
    }

    func stopPlayback() {
        playingPath = false
        playTask?.cancel()
        playTask = nil
    }

    /// Reopen an existing G-code file (from Files → G-code history or a local `.gcode` pick)
    /// directly in preview mode without running the slicer.
    func openExistingGcode(path: String, printerProfile: String?, isArchived: Bool = false) {
        pollTask?.cancel()
        previewPrinterProfile = printerProfile
        savedToHistory = isArchived
        phase = .slicing(progress: 0.5, stage: String(localized: "Loading G-code preview…"))
        let url = URL(fileURLWithPath: path)
        guard FileManager.default.fileExists(atPath: path) else {
            phase = .failed(message: String(localized: "G-code file no longer exists on disk."))
            return
        }
        pollTask = Task { [weak self] in
            let parsed: (GcodeStats, GcodeToolpath) = await Task.detached(priority: .userInitiated) {
                (GcodeStatsParser.parse(url: url), GcodeToolpathParser.parse(url: url))
            }.value
            guard let self, !Task.isCancelled else { return }
            let total = max(1, max(parsed.0.layerCount ?? 1, parsed.1.layers.count))
            self.resetPreviewControls(totalLayers: total)
            self.phase = .preview(gcodePath: path, stats: parsed.0, toolpath: parsed.1)
        }
    }

    func startSlice(
        modelPath: String,
        printerName: String,
        filamentPlan: (names: [String], multiColour: Bool),
        processName: String,
        overridesIni: String,
        modelTransform: ModelTransform,
        partPoseRows: [Float]?,
        partCount: Int,
        allowModelShift: Bool = false,
        gcodeHistory: GcodeHistoryStore? = nil
    ) {
        savedToHistory = false
        previewPrinterProfile = printerName
        phase = .slicing(progress: 0.02, stage: String(localized: "Loading model"))

        SliceEngine.setModelTransform(modelTransform)
        if let rows = partPoseRows, partCount > 1 {
            SliceEngine.setPartPoses(rows, rowCount: partCount)
        } else {
            SliceEngine.setPartPoses([], rowCount: 0)
        }
        SliceEngine.setAllowModelShift(allowModelShift)

        let modelStem = URL(fileURLWithPath: modelPath).deletingPathExtension().lastPathComponent
        let outURL = FileManager.default.temporaryDirectory
            .appendingPathComponent("\(modelStem)_slicepilot.gcode")
        try? FileManager.default.removeItem(at: outURL)

        let started = SliceEngine.sliceWithFilaments(
            modelPath: modelPath,
            printerName: printerName,
            filamentNames: filamentPlan.names,
            processName: processName,
            overridesIni: overridesIni,
            multiColour: filamentPlan.multiColour,
            outPath: outURL.path,
            onProgress: { [weak self] _, text, percent in
                Task { @MainActor [weak self] in
                    guard let self else { return }
                    if case .slicing = self.phase {
                        let frac = min(max(Double(percent) / 100.0, 0.0), 1.0)
                        self.phase = .slicing(progress: frac, stage: text.isEmpty ? String(localized: "Slicing…") : SliceStageText.localize(text))
                    }
                }
            }
        )

        guard started else {
            let err = SliceEngine.lastError
            phase = .failed(message: err.isEmpty ? String(localized: "Could not start slicer") : err)
            return
        }

        pollTask?.cancel()
        pollTask = Task { [weak self] in
            while SliceEngine.isRunning {
                if Task.isCancelled { return }
                try? await Task.sleep(for: .milliseconds(120))
            }
            guard let self, !Task.isCancelled else { return }
            let err = SliceEngine.lastError
            if !err.isEmpty {
                self.phase = .failed(message: err)
            } else if FileManager.default.fileExists(atPath: outURL.path) {
                let parsed: (GcodeStats, GcodeToolpath) = await Task.detached(priority: .userInitiated) {
                    let stats = GcodeStatsParser.parse(url: outURL)
                    let toolpath = GcodeToolpathParser.parse(url: outURL)
                    // Embed isometric PNG thumbnail directly in the G-code header for printer LCD screens
                    // (matching Android `GcodeThumbnail.inject`).
                    if let png = GcodePreviewImage.renderToolpaths(toolpath, maxPx: 220) {
                        GcodePreviewImage.injectThumbnail(fileURL: outURL, png: png, width: 220, height: 220)
                    }
                    return (stats, toolpath)
                }.value
                let total = max(1, max(parsed.0.layerCount ?? 1, parsed.1.layers.count))
                self.resetPreviewControls(totalLayers: total)
                // Automatically file every completed slice into the Files -> G-code history
                // (matching Android `AppViewModel.kt:4546 gcodeHistory.record(...)`), so
                // slices persist in the Files tab without an extra manual save tap.
                let finalPath: String
                if let archivedPath = gcodeHistory?.record(
                    gcodeFile: outURL,
                    modelPath: modelPath,
                    printer: printerName
                ) {
                    finalPath = archivedPath
                    self.savedToHistory = true
                } else {
                    finalPath = outURL.path
                }
                self.phase = .preview(gcodePath: finalPath, stats: parsed.0, toolpath: parsed.1)
            } else {
                self.phase = .failed(message: String(localized: "Slice cancelled"))
            }
        }
    }

    func cancelSlice() {
        SliceEngine.cancel()
        pollTask?.cancel()
    }
}

struct SliceFlowView: View {
    @ObservedObject var vm: SliceFlowViewModel
    @ObservedObject var setup: PrintSetupViewModel
    let gcodeHistory: GcodeHistoryStore
    var onClose: () -> Void
    var onStartPrint: (String, GcodeStats) -> Void

    @Environment(\.appColorScheme) private var colors
    @State private var showCancelConfirm = false
    @State private var showSafetyConfirm: Bool = false
    @State private var pendingPrintPayload: (path: String, stats: GcodeStats, warnings: [GcodeSafetyWarning])?
    @State private var progressStalled: Bool = false

    var body: some View {
        Group {
            switch vm.phase {
            case let .slicing(progress, stage):
                slicingBody(progress: progress, stage: stage)
            case let .preview(gcodePath, stats, toolpath):
                previewBody(gcodePath: gcodePath, stats: stats, toolpath: toolpath)
            case let .failed(message):
                failedBody(message: message)
            }
        }
        .background(colors.background)
        .alert("Stop slicing?", isPresented: $showCancelConfirm) {
            Button("Stop slicing", role: .destructive) {
                vm.cancelSlice()
                onClose()
            }
            Button("Keep slicing", role: .cancel) {}
        } message: {
            Text("The slice in progress will be cancelled and the G-code will not be generated.")
        }
        .alert("Safety warnings detected", isPresented: $showSafetyConfirm) {
            Button("Print anyway", role: .destructive) {
                if let p = pendingPrintPayload {
                    pendingPrintPayload = nil
                    onStartPrint(p.path, p.stats)
                }
            }
            Button("Cancel", role: .cancel) {
                pendingPrintPayload = nil
            }
        } message: {
            if let warnings = pendingPrintPayload?.warnings {
                Text(warnings.map { "• \($0.title): \($0.detail)" }.joined(separator: "\n"))
            }
        }
        .onDisappear {
            vm.stopPlayback()
        }
    }

    // MARK: - Slicing in progress (`SliceScreens.kt:43`)

    private func slicingBody(progress: Double, stage: String) -> some View {
        let volume = PrintSetupViewModel.printVolume(for: vm.previewPrinterProfile ?? setup.config.printer ?? "")
            ?? PrintVolume(width: 256, depth: 256, height: 256)
        let darkViewport = colors.background == .NightBackground
        let parts = setup.mesh?.partsForRendering ?? []
        let activePoses: [ModelTransform] = {
            if let pp = setup.partPoses, pp.count == parts.count, parts.count > 1 { return pp }
            return [setup.modelTransform]
        }()
        let extruderColors = setup.previewExtruderColors(multiAssignments: setup.activeMultiColourAssignments())

        return GeometryReader { proxy in
            let isTwoPane = AdaptiveLayout.useTwoPane(for: proxy.size.width)
            let viewport = ZStack {
                if let mesh = setup.mesh {
                    ModelPreview3DView(
                        mesh: mesh,
                        volume: volume,
                        poses: activePoses,
                        skipped: setup.partsSkipped,
                        selectedPart: -1,
                        plateColorHex: setup.plateColorHex(for: setup.setupPlate),
                        modelColorHex: setup.config.filamentColor ?? "#D94F3D",
                        extruderColors: extruderColors,
                        darkBackground: darkViewport,
                        revealFraction: Float(max(0.03, progress)),
                        autoRotate: true
                    )
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    VStack(spacing: Space.md) {
                        Spacer()
                        Image(systemName: "cube.transparent")
                            .font(.system(size: 64))
                            .foregroundStyle(colors.primary.opacity(0.85))
                        Text(setup.modelFileName ?? String(localized: "Model"))
                            .styled(Typography.titleMedium)
                            .foregroundStyle(colors.onBackground)
                        Text("Generating toolpaths on-device with ElegooSlicer \(SliceEngine.version)")
                            .styled(Typography.bodySmall)
                            .foregroundStyle(colors.onSurfaceVariant)
                            .multilineTextAlignment(.center)
                            .padding(.horizontal, Space.lg)
                        Spacer()
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            let progressCard = VStack(alignment: .leading, spacing: 14) {
                HStack {
                    Text("Slicing")
                        .font(.system(size: 20, weight: .bold))
                        .foregroundStyle(colors.onSurface)
                    Spacer()
                    Text("\(Int(progress * 100))%")
                        .font(.system(size: 20, weight: .bold).monospacedDigit())
                        .foregroundStyle(colors.primary)
                }

                if progressStalled {
                    IndeterminateProgressBar(tint: colors.primary, track: colors.surfaceVariant)
                        .frame(height: 8)
                } else {
                    ProgressView(value: progress, total: 1.0)
                        .tint(colors.primary)
                }

                Text(stage)
                    .font(.system(size: 13))
                    .foregroundStyle(colors.onSurfaceVariant)
                    .lineLimit(1)

                BrandButton(
                    text: String(localized: "Cancel"),
                    onClick: { showCancelConfirm = true },
                    role: .Secondary,
                    height: ButtonSize.Medium,
                    fullWidth: true
                )
            }
            .padding(.horizontal, 24)
            .padding(.vertical, 22)
            .frame(maxWidth: .infinity)
            .background(
                colors.surface,
                in: RoundedRectangle(cornerRadius: Radius.lg, style: .circular)
            )
            .overlay(
                RoundedRectangle(cornerRadius: Radius.lg, style: .circular)
                    .strokeBorder(Color.LanternGold.opacity(0.2), lineWidth: 1)
            )
            .task(id: Int((progress * 100).rounded())) {
                progressStalled = false
                try? await Task.sleep(for: .seconds(2.5))
                if !Task.isCancelled {
                    progressStalled = true
                }
            }

            if isTwoPane {
                HStack(spacing: 0) {
                    viewport
                    VStack {
                        Spacer()
                        progressCard
                            .padding(Space.lg)
                        Spacer()
                    }
                    .frame(width: min(400, proxy.size.width * 0.38))
                    .background(colors.background)
                }
            } else {
                VStack(spacing: 0) {
                    viewport
                    progressCard
                        .frame(maxWidth: AdaptiveLayout.mediumSingleColumnMaxWidth)
                        .frame(maxWidth: .infinity)
                }
            }
        }
    }

    // MARK: - G-code preview (`SliceScreens.kt:236`)

    private func previewBody(gcodePath: String, stats: GcodeStats, toolpath: GcodeToolpath) -> some View {
        let totalLayers = max(1, max(stats.layerCount ?? 1, toolpath.layers.count))
        let currentLayer = min(max(Int(vm.selectedLayer.rounded()), 1), totalLayers)
        let fileName = URL(fileURLWithPath: gcodePath).lastPathComponent
        let sizeText = ByteCountFormatter.string(fromByteCount: stats.fileSizeBytes, countStyle: .file)
        let volume = PrintSetupViewModel.printVolume(for: vm.previewPrinterProfile ?? setup.config.printer ?? "")
            ?? PrintVolume(width: 256, depth: 256, height: 256)
        let activeLayerZ: Float? = toolpath.layers.indices.contains(currentLayer - 1)
            ? toolpath.layers[currentLayer - 1].z
            : nil
        let safetyWarnings = GcodeSafetyValidator.validate(
            toolpath: toolpath,
            plateWidth: volume.width,
            plateDepth: volume.depth,
            plateHeight: volume.height
        )
        let hasCriticalWarning = safetyWarnings.contains { $0.severity == .critical }
        let darkViewport = colors.background == .NightBackground

        return GeometryReader { proxy in
            let isTwoPane = AdaptiveLayout.useTwoPane(for: proxy.size.width)
            let viewport = VStack(spacing: 0) {
                // Top bar + color mode / Travel / 1 layer HUD cleanly above the Metal viewport (never occluded by MTKView gestures)
                VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 8) {
                    Button(action: {
                        vm.stopPlayback()
                        onClose()
                    }) {
                        Image(systemName: "chevron.left")
                            .font(.system(size: 17, weight: .semibold))
                            .foregroundStyle(colors.onSurface)
                            .frame(width: 40, height: 40)
                            .background(colors.surface.opacity(0.95), in: Circle())
                            .overlay(Circle().strokeBorder(Color.LanternGold.opacity(0.22), lineWidth: 1))
                            .contentShape(Circle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Back")

                    Spacer()

                    Text("\(fileName) · \(sizeText)")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(colors.onSurface)
                        .lineLimit(1)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 7)
                        .background(colors.surface.opacity(0.95), in: Capsule())
                        .overlay(Capsule().strokeBorder(Color.LanternGold.opacity(0.22), lineWidth: 1))

                    if FileManager.default.fileExists(atPath: gcodePath) {
                        ShareLink(item: URL(fileURLWithPath: gcodePath)) {
                            Image(systemName: "square.and.arrow.up")
                                .font(.system(size: 15, weight: .semibold))
                                .foregroundStyle(colors.onSurface)
                                .frame(width: 40, height: 40)
                                .background(colors.surface.opacity(0.95), in: Circle())
                                .overlay(Circle().strokeBorder(Color.LanternGold.opacity(0.22), lineWidth: 1))
                                .contentShape(Circle())
                        }
                        .accessibilityLabel("Share G-code")
                    }
                }

                // HUD: color mode + Travel + 1 layer toggles (single-line scrollable)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(GcodeColorMode.allCases, id: \.self) { mode in
                            let active = vm.colorMode == mode
                            Button { vm.colorMode = mode } label: {
                                Text(LocalizedStringKey(mode.rawValue))
                                    .font(.system(size: 11, weight: active ? .bold : .medium))
                                    .lineLimit(1)
                                    .fixedSize()
                                    .foregroundStyle(active ? colors.onPrimary : colors.onSurface)
                                    .padding(.horizontal, 11)
                                    .padding(.vertical, 7)
                                    .background(
                                        active ? colors.primary : colors.surface.opacity(0.95),
                                        in: Capsule()
                                    )
                                    .overlay(
                                        Capsule().strokeBorder(Color.LanternGold.opacity(active ? 0 : 0.25), lineWidth: 1)
                                    )
                                    .contentShape(Capsule())
                            }
                            .buttonStyle(.plain)
                        }

                        hudTogglePill(label: String(localized: "Travel"), icon: "point.topleft.down.curvedto.point.bottomright.up", active: vm.showTravel) {
                            vm.showTravel.toggle()
                        }

                        hudTogglePill(label: String(localized: "1 layer"), icon: "square.stack.3d.up.slash", active: vm.isolateLayer) {
                            vm.isolateLayer.toggle()
                        }
                    }
                }

                if vm.colorMode == .lineType && !toolpath.presentParts.isEmpty {
                    lineTypeLegendBar(present: toolpath.presentParts)
                } else if vm.colorMode == .speed {
                    speedLegendBar(minSpeed: toolpath.minSpeedMmS, maxSpeed: toolpath.maxSpeedMmS)
                }
            }
            .padding(.horizontal, 14)
            .padding(.top, 10)
            .padding(.bottom, 8)
            .background(ViewportColors.backgroundColor(darkBackground: darkViewport))

            // Interactive 3D G-code toolpath viewport
            GcodePreview3DView(
                toolpath: toolpath,
                volume: volume,
                maxLayer: currentLayer,
                colorMode: vm.colorMode,
                hiddenParts: vm.hiddenParts,
                showTravel: vm.showTravel,
                isolateLayer: vm.isolateLayer,
                pathProgress: Float(vm.pathProgress),
                plateColorHex: setup.plateColorHex(for: setup.setupPlate),
                defaultFilamentColorHex: setup.config.filamentColor ?? "#D94F3D",
                darkBackground: darkViewport
            )
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            }

            // Bottom/side stats + safety banner + layer & path scrubbers + Bed leveling + Save / Print sheet
            let controlsPanel = VStack(alignment: .leading, spacing: 10) {
                if let firstWarning = safetyWarnings.first {
                    safetyBanner(warnings: safetyWarnings, first: firstWarning, critical: hasCriticalWarning)
                }

                HStack {
                    StatCell(label: String(localized: "Time"), value: stats.estimatedTimeLabel ?? "—")
                    Spacer()
                    StatCell(
                        label: String(localized: "Filament"),
                        value: stats.filamentGrams.map { String(format: "%.1f g", locale: Locale(identifier: "en_US_POSIX"), $0) } ?? "—"
                    )
                    Spacer()
                    StatCell(
                        label: String(localized: "Length"),
                        value: stats.filamentMm.map { String(format: "%.1f m", locale: Locale(identifier: "en_US_POSIX"), $0 / 1000) } ?? "—"
                    )
                    Spacer()
                    StatCell(label: String(localized: "Layers"), value: "\(totalLayers)")
                }

                if stats.filamentColors.count > 1 && vm.colorMode == .filament {
                    HStack(spacing: 8) {
                        ForEach(Array(stats.filamentColors.prefix(8).enumerated()), id: \.offset) { idx, hex in
                            HStack(spacing: 5) {
                                Circle()
                                    .fill(filamentColor(hex) ?? colors.primary)
                                    .frame(width: 10, height: 10)
                                Text(verbatim: "T\(idx + 1)")
                                    .font(.system(size: 11, weight: .semibold))
                                    .foregroundStyle(colors.onSurface)
                            }
                            .padding(.horizontal, 8)
                            .padding(.vertical, 4)
                            .background(colors.surfaceVariant.opacity(0.65), in: RoundedRectangle(cornerRadius: 8, style: .circular))
                        }
                    }
                }

                HStack {
                    Text("Layer \(currentLayer) of \(totalLayers)")
                        .font(.system(size: 14, weight: .semibold).monospacedDigit())
                        .foregroundStyle(colors.onSurface)
                    Spacer()
                    if let z = activeLayerZ, z > 0 {
                        Text(String(format: "Z %.2f mm", locale: Locale(identifier: "en_US_POSIX"), z))
                            .font(.system(size: 12, weight: .medium).monospacedDigit())
                            .foregroundStyle(colors.onSurfaceVariant)
                    }
                }

                if totalLayers > 1 {
                    HStack(spacing: 8) {
                        BrandIconButton(
                            icon: "minus",
                            contentDescription: String(localized: "Previous layer"),
                            onClick: {
                                vm.stopPlayback()
                                vm.selectedLayer = Double(max(1, currentLayer - 1))
                                vm.pathProgress = 1.0
                            },
                            size: 36,
                            role: .Secondary,
                            enabled: currentLayer > 1
                        )
                        Slider(value: $vm.selectedLayer, in: 1...Double(totalLayers), step: 1)
                            .tint(colors.primary)
                            .onChange(of: vm.selectedLayer) { _, _ in
                                if !vm.playingPath { vm.pathProgress = 1.0 }
                            }
                        BrandIconButton(
                            icon: "plus",
                            contentDescription: String(localized: "Next layer"),
                            onClick: {
                                vm.stopPlayback()
                                vm.selectedLayer = Double(min(totalLayers, currentLayer + 1))
                                vm.pathProgress = 1.0
                            },
                            size: 36,
                            role: .Secondary,
                            enabled: currentLayer < totalLayers
                        )
                    }
                }

                // Within-layer chronological nozzle path scrubber + Play/Pause
                HStack(spacing: 8) {
                    BrandIconButton(
                        icon: vm.playingPath ? "pause.fill" : "play.fill",
                        contentDescription: vm.playingPath ? String(localized: "Pause path playback") : String(localized: "Play layer path"),
                        onClick: { vm.togglePathPlayback() },
                        size: 34,
                        role: .Secondary
                    )
                    Text("Path")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(colors.onSurfaceVariant)
                    Slider(value: $vm.pathProgress, in: 0.01...1.0)
                        .tint(Color.LanternGold)
                    Text("\(Int((vm.pathProgress * 100).rounded()))%")
                        .font(.system(size: 11, weight: .semibold).monospacedDigit())
                        .foregroundStyle(colors.onSurfaceVariant)
                        .frame(width: 34, alignment: .trailing)
                }

                // Bed leveling toggle (`SliceScreens.kt:411`)
                Button { vm.bedLeveling.toggle() } label: {
                    HStack(spacing: 10) {
                        Image(systemName: "square.grid.3x3")
                            .font(.system(size: 17))
                            .foregroundStyle(vm.bedLeveling ? colors.primary : colors.onSurfaceVariant)
                        VStack(alignment: .leading, spacing: 1) {
                            Text("Bed leveling")
                                .font(.system(size: 13, weight: .semibold))
                                .foregroundStyle(colors.onSurface)
                            Text(vm.bedLeveling ? "Probe bed before printing (~3 min)" : "Skip · use saved bed mesh")
                                .font(.system(size: 11))
                                .foregroundStyle(colors.onSurfaceVariant)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        Toggle("", isOn: $vm.bedLeveling)
                            .labelsHidden()
                            .allowsHitTesting(false)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                    .background(colors.surfaceVariant.opacity(0.45), in: RoundedRectangle(cornerRadius: 12, style: .circular))
                }
                .buttonStyle(.plain)

                BambuAuthControlPrePrintBanner(
                    printerVM: setup.printerVM,
                    gcodePath: gcodePath,
                    slots: setup.activePrintSlots(),
                    estimatedSeconds: stats.estimatedSeconds ?? 0,
                    estimatedGrams: stats.filamentGrams ?? 0
                )

                HStack(spacing: 12) {
                    if vm.savedToHistory && FileManager.default.fileExists(atPath: gcodePath) {
                        ShareLink(item: URL(fileURLWithPath: gcodePath)) {
                            HStack(spacing: 8) {
                                Image(systemName: "square.and.arrow.down")
                                    .font(.system(size: 16, weight: .semibold))
                                Text("Save G-code")
                                    .font(.system(size: 15, weight: .semibold))
                                    .lineLimit(1)
                            }
                            .foregroundStyle(colors.onSurface)
                            .frame(maxWidth: .infinity)
                            .frame(height: ButtonSize.Large)
                            .background(colors.surfaceVariant, in: Capsule())
                            .overlay(Capsule().strokeBorder(colors.outline.opacity(0.25), lineWidth: 1))
                        }
                        .buttonStyle(.plain)
                    } else {
                        BrandButton(
                            text: String(localized: "Save G-code"),
                            onClick: {
                                saveToHistory(gcodePath: gcodePath, stats: stats, toolpath: toolpath)
                            },
                            role: .Secondary,
                            icon: "square.and.arrow.down",
                            height: ButtonSize.Large,
                            fullWidth: true
                        )
                    }
                    BrandButton(
                        text: String(localized: "Print"),
                        onClick: {
                            vm.stopPlayback()
                            if hasCriticalWarning {
                                pendingPrintPayload = (gcodePath, stats, safetyWarnings)
                                showSafetyConfirm = true
                            } else {
                                onStartPrint(gcodePath, stats)
                            }
                        },
                        role: .Primary,
                        icon: "printer.fill",
                        height: ButtonSize.Large,
                        fullWidth: true
                    )
                }
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 14)
            .frame(maxWidth: .infinity)
            .background(colors.surface, in: RoundedRectangle(cornerRadius: Radius.lg, style: .circular))
            .overlay(
                RoundedRectangle(cornerRadius: Radius.lg, style: .circular)
                    .strokeBorder(Color.LanternGold.opacity(0.2), lineWidth: 1)
            )
            .onAppear {
                if gcodeHistory.owns(gcodePath) {
                    vm.savedToHistory = true
                }
            }

            if isTwoPane {
                HStack(spacing: 0) {
                    viewport
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                    ScrollView {
                        controlsPanel
                            .padding(Space.md)
                    }
                    .frame(width: min(420, proxy.size.width * 0.40))
                    .background(colors.background)
                }
            } else {
                VStack(spacing: 0) {
                    viewport
                    controlsPanel
                        .frame(maxWidth: AdaptiveLayout.mediumSingleColumnMaxWidth)
                        .frame(maxWidth: .infinity)
                }
            }
        }
    }

    private func hudTogglePill(label: String, icon: String, active: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 4) {
                Image(systemName: icon)
                    .font(.system(size: 11, weight: .semibold))
                Text(label)
                    .font(.system(size: 11, weight: active ? .bold : .medium))
                    .lineLimit(1)
                    .fixedSize()
            }
            .foregroundStyle(active ? Color(argb: 0xFF1A1C20) : colors.onSurface)
            .padding(.horizontal, 11)
            .padding(.vertical, 7)
            .background(
                active ? Color.LanternGold : colors.surface.opacity(0.95),
                in: Capsule()
            )
            .overlay(
                Capsule().strokeBorder(Color.LanternGold.opacity(active ? 0 : 0.25), lineWidth: 1)
            )
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
    }

    private func lineTypeLegendBar(present: Set<GcodePart>) -> some View {
        let ordered = GcodePart.allCases.filter { present.contains($0) }
        return ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                ForEach(ordered, id: \.self) { part in
                    let hidden = vm.hiddenParts.contains(part)
                    Button {
                        vm.togglePartVisibility(part)
                    } label: {
                        HStack(spacing: 5) {
                            Circle()
                                .fill(ViewportColors.partColor(part).opacity(hidden ? 0.3 : 1.0))
                                .frame(width: 8, height: 8)
                            Text(part.label)
                                .font(.system(size: 11, weight: .medium))
                                .lineLimit(1)
                                .fixedSize()
                                .strikethrough(hidden)
                                .foregroundStyle(hidden ? colors.onSurfaceVariant : colors.onSurface)
                        }
                        .padding(.horizontal, 8)
                        .padding(.vertical, 4)
                        .background(
                            colors.surface.opacity(hidden ? 0.55 : 0.95),
                            in: Capsule()
                        )
                        .overlay(Capsule().strokeBorder(Color.LanternGold.opacity(0.2), lineWidth: 1))
                        .contentShape(Capsule())
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private func speedLegendBar(minSpeed: Float, maxSpeed: Float) -> some View {
        HStack(spacing: 8) {
            Text(verbatim: "\(Int(minSpeed.rounded())) mm/s")
                .font(.system(size: 10, weight: .semibold).monospacedDigit())
                .foregroundStyle(colors.onSurface)
            LinearGradient(
                colors: [
                    Color(red: 0.16, green: 0.42, blue: 0.94),
                    Color(red: 0.16, green: 0.88, blue: 0.94),
                    Color(red: 0.28, green: 0.88, blue: 0.32),
                    Color(red: 0.96, green: 0.80, blue: 0.16),
                    Color(red: 0.96, green: 0.26, blue: 0.16),
                ],
                startPoint: .leading,
                endPoint: .trailing
            )
            .frame(height: 8)
            .clipShape(Capsule())
            Text(verbatim: "\(Int(maxSpeed.rounded())) mm/s")
                .font(.system(size: 10, weight: .semibold).monospacedDigit())
                .foregroundStyle(colors.onSurface)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .background(colors.surface.opacity(0.92), in: Capsule())
        .overlay(Capsule().strokeBorder(Color.LanternGold.opacity(0.2), lineWidth: 1))
    }

    private func safetyBanner(warnings: [GcodeSafetyWarning], first: GcodeSafetyWarning, critical: Bool) -> some View {
        HStack(alignment: .top, spacing: 8) {
            Image(systemName: critical ? "exclamationmark.octagon.fill" : "exclamationmark.triangle.fill")
                .font(.system(size: 15, weight: .semibold))
                .foregroundStyle(critical ? colors.error : Color.LanternGold)
                .padding(.top, 1)
            VStack(alignment: .leading, spacing: 2) {
                Text(warnings.count > 1 ? String(localized: "\(first.title) (+\(warnings.count - 1) more)") : first.title)
                    .font(.system(size: 12, weight: .bold))
                    .foregroundStyle(critical ? colors.onErrorContainer : colors.onSurface)
                Text(first.detail)
                    .font(.system(size: 11))
                    .foregroundStyle(critical ? colors.onErrorContainer.opacity(0.85) : colors.onSurfaceVariant)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(
            critical ? colors.errorContainer : Color.LanternGold.opacity(0.16),
            in: RoundedRectangle(cornerRadius: 12, style: .circular)
        )
    }

    private func failedBody(message: String) -> some View {
        VStack(spacing: Space.md) {
            Spacer()
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.system(size: 48))
                .foregroundStyle(colors.error)
            Text("Slicing failed")
                .styled(Typography.headlineSmall)
                .foregroundStyle(colors.onBackground)
            Text(message)
                .styled(Typography.bodyMedium)
                .foregroundStyle(colors.onSurfaceVariant)
                .multilineTextAlignment(.center)
                .padding(.horizontal, Space.lg)
            Spacer()
            BrandButton(
                text: String(localized: "Back"),
                onClick: onClose,
                role: .Secondary,
                height: ButtonSize.Large,
                fullWidth: true
            )
            .padding(.horizontal, Space.lg)
            .padding(.bottom, Space.lg)
        }
    }

    private func saveToHistory(gcodePath: String, stats: GcodeStats, toolpath: GcodeToolpath) {
        if let archivedPath = gcodeHistory.record(
            gcodeFile: URL(fileURLWithPath: gcodePath),
            modelPath: setup.modelPath,
            printer: vm.previewPrinterProfile ?? setup.config.printer ?? setup.selectedPrinter?.model
        ) {
            // Point the preview phase at the archived path because `record()` moves tmp files in.
            vm.phase = .preview(gcodePath: archivedPath, stats: stats, toolpath: toolpath)
            vm.savedToHistory = true
        }
    }
}

private struct IndeterminateProgressBar: View {
    let tint: Color
    let track: Color
    @State private var phase: CGFloat = -0.35

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                Capsule().fill(track)
                Capsule()
                    .fill(tint)
                    .frame(width: geo.size.width * 0.35)
                    .offset(x: phase * geo.size.width)
            }
            .clipped()
            .clipShape(Capsule())
        }
        .onAppear {
            withAnimation(.easeInOut(duration: 1.1).repeatForever(autoreverses: false)) {
                phase = 1.05
            }
        }
    }
}

private struct StatCell: View {
    let label: String
    let value: String
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        VStack(spacing: 2) {
            Text(value)
                .font(.system(size: 15, weight: .bold).monospacedDigit())
                .foregroundStyle(colors.onSurface)
                .lineLimit(1)
            Text(label)
                .font(.system(size: 11))
                .foregroundStyle(colors.onSurfaceVariant)
        }
    }
}

private struct BambuAuthControlPrePrintBanner: View {
    @ObservedObject var printerVM: PrinterViewModel
    var gcodePath: String
    var slots: [PrintSlot]
    var estimatedSeconds: Int
    var estimatedGrams: Float
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        if let printer = printerVM.selectedPrinter,
           printer.isBambuCloud,
           printerVM.printStatus?.authorizationControl == true || printerVM.bambuAuthControl[printer.id] == true {
            let label = printer.name.isEmpty ? String(localized: "this printer") : printer.name
            HStack(alignment: .top, spacing: 8) {
                Image(systemName: "info.circle")
                    .font(.system(size: 13))
                    .foregroundStyle(colors.onSurfaceVariant)
                    .padding(.top, 1)
                VStack(alignment: .leading, spacing: 4) {
                    Text("Bambu Authorization Control is active on \(label) — cloud printing may be rejected unless LAN-Only Developer Mode is enabled.")
                        .font(.system(size: 11))
                        .foregroundStyle(colors.onSurfaceVariant)
                        .multilineTextAlignment(.leading)
                    Button("Export .gcode.3mf for Bambu Connect / Studio") {
                        BambuExportSheetHelper.exportAndShare(
                            printer: printer,
                            gcodePath: gcodePath,
                            slots: slots,
                            filamentInfo: printerVM.filaments[printer.id],
                            estimatedSeconds: estimatedSeconds,
                            estimatedGrams: estimatedGrams
                        )
                    }
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundStyle(colors.primary)
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 8)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(colors.surfaceVariant.opacity(0.65), in: RoundedRectangle(cornerRadius: 10, style: .circular))
            .overlay(
                RoundedRectangle(cornerRadius: 10, style: .circular)
                    .strokeBorder(Color.LanternGold.opacity(0.25), lineWidth: 1)
            )
        }
    }
}
