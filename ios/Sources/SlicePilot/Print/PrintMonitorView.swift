//
//  PrintMonitorView.swift
//
//  Port of `PrintingScreen` (`PrintStartScreen` + `DeviceStatusScreen(printMode = true)`) from
//  `android/app/src/main/java/world/yemyat/slicepilot/ui/PrintScreens.kt`.
//

import SliceKit
import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

struct BambuExportSheetHelper {
    @MainActor
    static func exportAndShare(
        printer: ConnectedPrinter?,
        gcodePath: String,
        displayName: String? = nil,
        slots: [PrintSlot],
        filamentInfo: FilamentInfo?,
        estimatedSeconds: Int = 0,
        estimatedGrams: Float = 0
    ) {
        let gcodeURL = URL(fileURLWithPath: gcodePath)
        guard FileManager.default.fileExists(atPath: gcodeURL.path) else { return }
        guard let exported = try? BambuCloudPrintManager.exportGcode3mf(
            gcodeURL: gcodeURL,
            baseName: displayName ?? gcodeURL.lastPathComponent,
            modelCode: printer?.modelCode.isEmpty == false ? printer!.modelCode : "BL-P001",
            nozzleDiameter: printer?.nozzleDiameter ?? 0.4,
            estimatedSeconds: estimatedSeconds,
            estimatedGrams: estimatedGrams,
            slots: slots,
            filamentInfo: filamentInfo
        ) else { return }
        #if canImport(UIKit)
        let activity = UIActivityViewController(activityItems: [exported], applicationActivities: nil)
        guard let scene = UIApplication.shared.connectedScenes.first(where: { $0.activationState == .foregroundActive }) as? UIWindowScene,
              let root = scene.windows.first(where: { $0.isKeyWindow })?.rootViewController
        else { return }
        var presenter = root
        while let presented = presenter.presentedViewController {
            presenter = presented
        }
        if let pop = activity.popoverPresentationController {
            pop.sourceView = presenter.view
            pop.sourceRect = CGRect(x: presenter.view.bounds.midX, y: presenter.view.bounds.midY, width: 1, height: 1)
        }
        presenter.present(activity, animated: true)
        #endif
    }
}

struct PrintMonitorView: View {
    @ObservedObject var printerVM: PrinterViewModel
    let gcodeFileName: String
    var gcodePath: String? = nil
    let totalLayers: Int
    var estimatedSeconds: Int? = nil
    var bedLeveling: Bool = false
    var slots: [PrintSlot] = []
    var nextPlate: NextPlateAction? = nil
    var onNextPlate: (() -> Void)? = nil
    var onBack: () -> Void
    var onDone: () -> Void

    @Environment(\.appColorScheme) private var colors

    @State private var stepIndex: Int = 0
    @State private var progress: Double = 0.18
    @State private var statusText: String? = nil
    @State private var sendComplete: Bool
    @State private var sendError: String? = nil
    @State private var skipSheetOpen: Bool = false
    @State private var pulse: Bool = false

    private let steps = [
        String(localized: "Preparing G-code"),
        String(localized: "Uploading to printer"),
        String(localized: "Sending print job"),
        String(localized: "Starting print"),
    ]

    init(
        printerVM: PrinterViewModel,
        gcodeFileName: String,
        gcodePath: String? = nil,
        totalLayers: Int,
        estimatedSeconds: Int? = nil,
        bedLeveling: Bool = false,
        slots: [PrintSlot] = [],
        nextPlate: NextPlateAction? = nil,
        onNextPlate: (() -> Void)? = nil,
        onBack: @escaping () -> Void,
        onDone: @escaping () -> Void
    ) {
        self.printerVM = printerVM
        self.gcodeFileName = gcodeFileName
        self.gcodePath = gcodePath
        self.totalLayers = totalLayers
        self.estimatedSeconds = estimatedSeconds
        self.bedLeveling = bedLeveling
        self.slots = slots
        self.nextPlate = nextPlate
        self.onNextPlate = onNextPlate
        self.onBack = onBack
        self.onDone = onDone
        // Opening PrintMonitor without a new file to send jumps straight to the live monitor.
        _sendComplete = State(initialValue: gcodePath == nil)
    }

    var body: some View {
        Group {
            if sendComplete {
                liveMonitorBody(printerVM.printStatus ?? PrintStatus(state: .connecting, filename: gcodeFileName, totalLayer: totalLayers))
            } else {
                sendingBody
            }
        }
        .background(colors.background)
        .task {
            await runSendFlow()
        }
        .onDisappear {
            printerVM.releaseCamera(.printMonitor)
        }
        .sheet(isPresented: $skipSheetOpen) {
            if let st = printerVM.printStatus {
                SkipPartSheet(
                    status: st,
                    onExclude: { printerVM.excludePrintObject($0) },
                    onDismiss: { skipSheetOpen = false }
                )
            }
        }
        .fullScreenCover(isPresented: Binding(
            get: { printerVM.cameraFullscreenOwner == .printMonitor },
            set: { if !$0 { printerVM.closeCameraFull() } }
        )) {
            CameraFullscreenView(vm: printerVM, onDismiss: { printerVM.closeCameraFull() })
        }
    }

    // MARK: - Sending to printer (`PrintScreens.kt:173`)

    private var sendingBody: some View {
        let accent: Color = {
            if sendError != nil { return colors.error }
            if sendComplete { return Color.MossGreen }
            return Color.BrandCyan
        }()

        return VStack(spacing: 0) {
            HStack(spacing: 8) {
                Button(action: onBack) {
                    Image(systemName: "chevron.left")
                        .font(.system(size: 18, weight: .semibold))
                        .foregroundStyle(colors.onBackground)
                        .frame(width: 36, height: 36)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Back")

                Text(sendError != nil ? "Print failed" : sendComplete ? "Print started" : "Sending to printer")
                    .font(.system(size: 20, weight: .bold))
                    .foregroundStyle(colors.onBackground)

                Spacer()
            }
            .padding(.horizontal, 20)
            .padding(.top, 12)

            Spacer()

            VStack(spacing: 16) {
                ZStack {
                    if sendError != nil {
                        Circle()
                            .fill(colors.error.opacity(0.16))
                            .frame(width: 172, height: 172)
                        Circle()
                            .fill(colors.error.opacity(0.26))
                            .frame(width: 120, height: 120)
                        Image(systemName: "exclamationmark.circle.fill")
                            .font(.system(size: 62))
                            .foregroundStyle(colors.error)
                    } else {
                        Circle()
                            .fill(accent.opacity(pulse ? 0.22 : 0.10))
                            .frame(width: 176, height: 176)
                            .scaleEffect(pulse ? 1.05 : 0.95)
                            .animation(.easeInOut(duration: 1.0).repeatForever(autoreverses: true), value: pulse)
                        SendingProgressRing(
                            progress: max(0.05, progress),
                            accent: accent,
                            track: colors.surfaceVariant
                        )
                        .frame(width: 162, height: 162)
                        .animation(.easeInOut(duration: 0.45), value: progress)

                        Image(systemName: sendComplete ? "checkmark.circle.fill" : "arrow.up.circle.fill")
                            .font(.system(size: 52))
                            .foregroundStyle(accent)
                    }
                }
                .frame(width: 184, height: 184)
                .onAppear { pulse = true }

                Text(sendError ?? (sendComplete ? String(localized: "Print started") : (statusText ?? steps[min(stepIndex, steps.count - 1)])))
                    .font(.system(size: 20, weight: .bold))
                    .foregroundStyle(colors.onBackground)
                    .multilineTextAlignment(.center)

                Text(gcodeFileName)
                    .font(.system(size: 14))
                    .foregroundStyle(colors.onSurfaceVariant)
                    .lineLimit(1)

                if let printer = printerVM.selectedPrinter {
                    Text(verbatim: "\(printer.name.isEmpty ? printer.model : printer.name) · \(printer.isLocal ? String(localized: "Local Wi-Fi") : String(localized: "Cloud"))")
                        .font(.system(size: 13))
                        .foregroundStyle(colors.onSurfaceVariant)
                }
            }
            .padding(.horizontal, 24)

            Spacer()

            BrandCard(contentPadding: 18) {
                VStack(spacing: 12) {
                    ForEach(Array(steps.enumerated()), id: \.offset) { idx, label in
                        let done = sendComplete || idx < stepIndex
                        let active = !sendComplete && idx == stepIndex
                        if done || active {
                            HStack(spacing: 12) {
                                if done {
                                    Image(systemName: "checkmark.circle.fill")
                                        .font(.system(size: 20))
                                        .foregroundStyle(Color.MossGreen)
                                        .frame(width: 22, height: 22)
                                } else if sendError != nil {
                                    Image(systemName: "exclamationmark.circle.fill")
                                        .font(.system(size: 20))
                                        .foregroundStyle(colors.error)
                                        .frame(width: 22, height: 22)
                                } else {
                                    ProgressView()
                                        .controlSize(.small)
                                        .tint(Color.BrandCyan)
                                        .frame(width: 22, height: 22)
                                }
                                Text(label)
                                    .font(.system(size: 15, weight: active ? .semibold : .regular))
                                    .foregroundStyle(colors.onSurface)
                                Spacer()
                                Text(done ? "Done" : sendError != nil ? "Failed" : "Working…")
                                    .font(.system(size: 12, weight: .medium))
                                    .foregroundStyle(done ? Color.MossGreen : (sendError != nil ? colors.error : Color.BrandCyan))
                            }
                        }
                    }
                }
            }
            .frame(maxWidth: AdaptiveLayout.dialogMaxWidth)
            .padding(.horizontal, 22)

            Spacer().frame(height: 18)

            if !sendComplete,
               let err = sendError,
               let printer = printerVM.selectedPrinter,
               printer.isBambuCloud,
               let gp = gcodePath,
               BambuCloudPrintManager.isAuthorizationControlError(err) || printerVM.bambuAuthControl[printer.id] == true {
                VStack(spacing: 10) {
                    BrandButton(
                        text: String(localized: "Export .gcode.3mf"),
                        onClick: {
                            BambuExportSheetHelper.exportAndShare(
                                printer: printer,
                                gcodePath: gp,
                                displayName: gcodeFileName,
                                slots: slots,
                                filamentInfo: printerVM.filaments[printer.id],
                                estimatedSeconds: estimatedSeconds ?? 0
                            )
                        },
                        role: .Primary,
                        height: ButtonSize.Large,
                        fullWidth: true
                    )
                    BrandButton(
                        text: String(localized: "Back"),
                        onClick: onBack,
                        role: .Secondary,
                        height: ButtonSize.Medium,
                        fullWidth: true
                    )
                }
                .frame(maxWidth: AdaptiveLayout.dialogMaxWidth)
                .padding(.horizontal, 22)
                .padding(.bottom, 16)
            } else {
                BrandButton(
                    text: sendComplete ? String(localized: "Done") : (sendError != nil ? String(localized: "Back") : String(localized: "Cancel")),
                    onClick: sendComplete ? onDone : onBack,
                    role: sendComplete ? .Primary : (sendError != nil ? .Destructive : .Secondary),
                    height: ButtonSize.Large,
                    fullWidth: true
                )
                .frame(maxWidth: AdaptiveLayout.dialogMaxWidth)
                .padding(.horizontal, 22)
                .padding(.bottom, 16)
            }
        }
    }

    // MARK: - Live print monitor (`PrintScreens.kt:449`)

    private func liveMonitorBody(_ status: PrintStatus) -> some View {
        GeometryReader { proxy in
            let width = proxy.size.width
            let isTwoPane = AdaptiveLayout.useTwoPane(for: width)
            let spec = AdaptiveLayout.feedSpec(for: width)
            let contentMaxWidth = isTwoPane ? spec.maxContentWidth : AdaptiveLayout.mediumSingleColumnMaxWidth

            ScrollView {
                VStack(alignment: .leading, spacing: Space.md) {
                    HStack(spacing: 8) {
                        Button(action: onBack) {
                            Image(systemName: "chevron.left")
                                .font(.system(size: 18, weight: .semibold))
                                .foregroundStyle(colors.onBackground)
                                .frame(width: 36, height: 36)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Back")

                        Text("Print monitor")
                            .font(.system(size: 22, weight: .bold))
                            .foregroundStyle(colors.onBackground)

                        Spacer()

                        if !status.state.isInProgress {
                            Button("Done", action: onDone)
                                .font(.system(size: 15, weight: .semibold))
                                .foregroundStyle(colors.primary)
                                .buttonStyle(.plain)
                        }
                    }

                    if isTwoPane {
                        HStack(alignment: .top, spacing: Space.lg) {
                            VStack(alignment: .leading, spacing: Space.md) {
                                monitorCameraCard(status)
                                monitorJobCard(status)
                            }
                            .frame(maxWidth: .infinity)

                            VStack(alignment: .leading, spacing: Space.md) {
                                monitorControlsCard(status)
                                if !status.state.isInProgress, let next = nextPlate, let onNextPlate {
                                    BrandButton(
                                        text: String(localized: "Next plate: \(next.nextPlateName) (\(next.displayProgress))"),
                                        onClick: onNextPlate,
                                        role: .Primary,
                                        icon: "square.stack.3d.up.fill",
                                        height: ButtonSize.Large,
                                        fullWidth: true
                                    )
                                }
                            }
                            .frame(maxWidth: .infinity)
                        }
                    } else {
                        monitorCameraCard(status)
                        monitorJobCard(status)
                        monitorControlsCard(status)

                        if !status.state.isInProgress, let next = nextPlate, let onNextPlate {
                            BrandButton(
                                text: String(localized: "Next plate: \(next.nextPlateName) (\(next.displayProgress))"),
                                onClick: onNextPlate,
                                role: .Primary,
                                icon: "square.stack.3d.up.fill",
                                height: ButtonSize.Large,
                                fullWidth: true
                            )
                        }
                    }
                }
                .padding(.horizontal, spec.horizontalPadding)
                .padding(.vertical, Space.md)
                .frame(maxWidth: contentMaxWidth, alignment: .leading)
                .frame(maxWidth: .infinity)
            }
            .onAppear {
                printerVM.claimCamera(.printMonitor)
            }
            .onDisappear {
                printerVM.releaseCamera(.printMonitor)
            }
        }
    }

    private func monitorJobCard(_ status: PrintStatus) -> some View {
        BrandCard {
            VStack(alignment: .leading, spacing: Space.md) {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        let headline: String = {
                            if status.isLeveling { return String(localized: "Leveling bed…") }
                            switch status.state {
                            case .connecting: return String(localized: "Connecting to printer…")
                            case .printing: return String(localized: "Printing")
                            case .pausing: return String(localized: "Pausing…")
                            case .paused: return String(localized: "Paused")
                            case .resuming: return String(localized: "Resuming…")
                            case .stopping: return String(localized: "Stopping…")
                            case .stopped: return String(localized: "Print stopped")
                            case .completed: return String(localized: "Print completed")
                            case .error: return String(localized: "Printer reported an error")
                            case .idle: return String(localized: "Idle")
                            }
                        }()
                        Text(headline)
                            .font(.system(size: 18, weight: .bold))
                            .foregroundStyle(
                                status.state == .error
                                    ? colors.error
                                    : (status.isLeveling ? colors.primary : colors.onSurface)
                            )
                        Text(status.filename.isEmpty ? gcodeFileName : status.filename)
                            .font(.system(size: 13))
                            .foregroundStyle(colors.onSurfaceVariant)
                            .lineLimit(1)
                    }
                    Spacer()
                    if status.state != .connecting {
                        Text("\(status.progress)%")
                            .font(.system(size: 22, weight: .bold).monospacedDigit())
                            .foregroundStyle(status.state == .error ? colors.error : colors.primary)
                    }
                }

                if status.state == .connecting {
                    ProgressView()
                        .progressViewStyle(.linear)
                        .tint(colors.primary)
                } else {
                    ProgressView(value: Double(status.progress), total: 100)
                        .tint(status.state == .error ? colors.error : colors.primary)
                }

                if status.totalLayer > 0 {
                    DetailRow(label: String(localized: "Layer"), value: "\(status.currentLayer) / \(status.totalLayer)")
                }
                if status.elapsedSec > 0 {
                    DetailRow(label: String(localized: "Elapsed"), value: Self.formatDuration(status.elapsedSec))
                }
                if let rem = status.remainingSec {
                    DetailRow(label: String(localized: "Remaining"), value: rem < 60 ? String(localized: "< 1 min") : "~\(Self.formatDuration(rem))")
                }

                if status.printing {
                    PrinterJobActions(vm: printerVM, status: status)
                }

                if status.canExcludeObjects {
                    let activeCount = status.objects.filter { !status.excludedObjects.contains($0.name) }.count
                    BrandButton(
                        text: String(localized: "Skip part (\(activeCount)/\(status.objects.count) active)"),
                        onClick: { skipSheetOpen = true },
                        role: .Secondary,
                        icon: "square.slash",
                        height: ButtonSize.Small,
                        fullWidth: true
                    )
                }
            }
        }
    }

    private func monitorControlsCard(_ status: PrintStatus) -> some View {
        BrandCard {
            VStack(alignment: .leading, spacing: Space.md) {
                if status.lightOn != nil {
                    BrandSectionLabel(text: String(localized: "Case light"))
                    CaseLightRow(vm: printerVM)
                }

                if status.printing {
                    BrandSectionLabel(text: String(localized: "Print speed"))
                    PrintSpeedControls(vm: printerVM, status: status)
                }

                BrandSectionLabel(text: String(localized: "Temperature targets"))
                HStack(spacing: Space.sm) {
                    TargetPicker(vm: printerVM, setting: .nozzle)
                    TargetPicker(vm: printerVM, setting: .bed)
                }
                if status.chamberTemp > 0 {
                    DetailRow(label: String(localized: "Chamber"), value: "\(status.chamberTemp.round1())°C")
                }

                BrandSectionLabel(text: String(localized: "Fans"))
                FanControls(vm: printerVM, status: status)
            }
        }
    }

    @ViewBuilder
    private func monitorCameraCard(_ status: PrintStatus) -> some View {
        ZStack {
            if printerVM.demoMode {
                VStack(spacing: 6) {
                    Image(systemName: "wifi.slash").font(.system(size: 24))
                    Text("Demo printer — no camera feed")
                        .font(.system(size: 12))
                }
                .foregroundStyle(colors.onSurfaceVariant)
            } else if printerVM.cameraOn && (printerVM.cameraFrameData != nil || printerVM.cameraRtcView != nil) {
                ZStack(alignment: .bottomTrailing) {
                    CameraStageView(
                        frameData: printerVM.cameraFrameData,
                        rtcView: printerVM.activeCameraSurface == .printMonitor ? printerVM.cameraRtcView : nil,
                        videoReady: printerVM.cameraVideoReady,
                        interactiveZoom: true
                    )
                    CameraOverlayControls(vm: printerVM, surface: .printMonitor, showFullscreenButton: true)
                        .padding(8)
                }
            } else if status.cameraConnected == false {
                VStack(spacing: 6) {
                    Image(systemName: "video.slash").font(.system(size: 22)).foregroundStyle(.white.opacity(0.75))
                    Text("No camera detected on this printer")
                        .font(.system(size: 12))
                        .foregroundStyle(.white.opacity(0.8))
                }
            } else if let err = printerVM.cameraError {
                VStack(spacing: 8) {
                    Image(systemName: "video.slash").font(.system(size: 22)).foregroundStyle(.white.opacity(0.75))
                    Text(err)
                        .font(.system(size: 12))
                        .foregroundStyle(.white.opacity(0.8))
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 16)
                    Button("Retry camera") { printerVM.startCamera(force: true) }
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(Color.BrandCyan)
                        .buttonStyle(.plain)
                }
            } else {
                VStack(spacing: 8) {
                    ProgressView().tint(colors.primary).controlSize(.small)
                    Text("Starting the camera…")
                        .font(.system(size: 12))
                        .foregroundStyle(.white.opacity(0.8))
                }
            }
        }
        .frame(maxWidth: .infinity)
        .aspectRatio(16.0 / 9.0, contentMode: .fit)
        .background(printerVM.demoMode ? colors.surfaceVariant : .black)
        .clipShape(RoundedRectangle(cornerRadius: Radius.md, style: .circular))
    }

    private func runSendFlow() async {
        // Already viewing live monitor (opened from Home banner with no new file to send).
        if sendComplete || gcodePath == nil {
            sendComplete = true
            return
        }
        sendError = nil
        guard printerVM.selectedPrinter != nil else {
            sendError = String(localized: "No printer connected")
            return
        }
        stepIndex = 0
        progress = 0.18
        statusText = String(localized: "Preparing G-code…")
        if printerVM.demoMode {
            try? await Task.sleep(for: .milliseconds(350))
            stepIndex = 1
            progress = 0.55
            statusText = String(localized: "Uploading to printer…")
            try? await Task.sleep(for: .milliseconds(350))
            stepIndex = 2
            progress = 0.80
            statusText = String(localized: "Sending print job…")
            try? await Task.sleep(for: .milliseconds(350))
            stepIndex = 3
            progress = 1.0
            statusText = String(localized: "Starting print…")
            printerVM.startDemoPrint(
                filename: gcodeFileName,
                totalLayers: totalLayers,
                estimatedSeconds: estimatedSeconds
            )
            try? await Task.sleep(for: .milliseconds(250))
            sendComplete = true
            return
        }
        guard let gcodePath else {
            sendComplete = true
            return
        }
        let sendStartedAt = Date()
        let transport = printerVM.selectedPrinter?.transportLabel ?? "none"
        // Where the send was when it ended: the last status line the transport reported.
        func outcome(_ extra: [String: String] = [:]) -> [String: String] {
            var props = [
                "stage": statusText ?? "",
                "transport": transport,
                "duration_ms": String(Int(Date().timeIntervalSince(sendStartedAt) * 1000)),
                "platform": "ios",
            ]
            props.merge(extra) { _, new in new }
            return props
        }
        do {
            let url = URL(fileURLWithPath: gcodePath)
            stepIndex = 1
            progress = PrintSendProgress.uploadStart
            statusText = String(localized: "Uploading G-code…")
            try await printerVM.sendGcodeToPrinter(
                gcodeURL: url,
                totalLayers: totalLayers,
                estimatedSeconds: estimatedSeconds,
                slots: slots,
                bedLeveling: bedLeveling,
                onStatus: { text in
                    Task { @MainActor in
                        statusText = text
                        let next = PrintSendProgress.apply(text: text, stepIndex: stepIndex, progress: progress)
                        stepIndex = next.stepIndex
                        progress = next.progress
                    }
                }
            )
            FirebaseTelemetry.logEvent("print_sent", parameters: outcome())
            stepIndex = 3
            progress = 1.0
            statusText = String(localized: "Print started")
            try? await Task.sleep(for: .milliseconds(250))
            sendComplete = true
        } catch is CancellationError {
            FirebaseTelemetry.logEvent("print_send_cancelled", parameters: outcome())
            return
        } catch let urlErr as URLError where urlErr.code == .cancelled {
            FirebaseTelemetry.logEvent("print_send_cancelled", parameters: outcome())
            return
        } catch {
            let message = error.localizedDescription
            FirebaseTelemetry.recordError("print_failed", message: message, properties: outcome(["message": message]))
            sendError = message
        }
    }

    private static func formatDuration(_ sec: Int) -> String {
        let clamped = max(0, sec)
        let totalMin = (clamped + 30) / 60
        let h = totalMin / 60
        let m = totalMin % 60
        if h > 0 { return String(localized: "\(h)h \(m)m") }
        return String(localized: "\(max(1, m)) min")
    }
}

private struct SendingProgressRing: View, @MainActor Animatable {
    var progress: Double
    let accent: Color
    let track: Color

    var animatableData: Double {
        get { progress }
        set { progress = newValue }
    }

    var body: some View {
        Canvas { ctx, size in
            let lineWidth: CGFloat = 10
            let center = CGPoint(x: size.width / 2, y: size.height / 2)
            let radius = min(size.width, size.height) / 2 - lineWidth / 2
            let clamped = min(1.0, max(0.0, progress))

            var trackPath = Path()
            trackPath.addArc(
                center: center,
                radius: radius,
                startAngle: .degrees(0),
                endAngle: .degrees(360),
                clockwise: false
            )
            ctx.stroke(trackPath, with: .color(track), style: StrokeStyle(lineWidth: lineWidth, lineCap: .round))

            if clamped > 0 {
                var arcPath = Path()
                arcPath.addArc(
                    center: center,
                    radius: radius,
                    startAngle: .degrees(-90),
                    endAngle: .degrees(-90 + 360 * clamped),
                    clockwise: false
                )
                ctx.stroke(arcPath, with: .color(accent), style: StrokeStyle(lineWidth: lineWidth, lineCap: .round))
            }
        }
    }
}
