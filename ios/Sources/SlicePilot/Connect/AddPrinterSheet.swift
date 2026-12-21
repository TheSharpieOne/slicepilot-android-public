//
//  AddPrinterSheet.swift
//
//  Port of `AddPrinterDialog.kt` + `QrScannerDialog.kt` from Android:
//  lets a cloud-signed-in user bind a new printer by entering the PIN shown on its settings screen
//  or scanning the panel QR code with AVFoundation.
//

import AVFoundation
import SliceKit
import SwiftUI
import UIKit

struct AddPrinterSheet: View {
    @ObservedObject var printerVM: PrinterViewModel
    let accountLabel: String
    let onPaired: () -> Void
    let onDismiss: () -> Void

    @Environment(\.appColorScheme) private var colors
    @State private var pincode: String = ""
    @State private var pcode: String = ""
    @State private var serialNo: String = ""
    @State private var busy: Bool = false
    @State private var errorText: String? = nil
    @State private var showQrScanner: Bool = false

    private var machineIdentity: String {
        if !serialNo.isEmpty { return serialNo }
        return pcode
    }

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: Space.md) {
                Text("Claim a printer for \(accountLabel) — type the PIN its settings screen shows, or scan the QR code on the panel.")
                    .font(.system(size: 14))
                    .foregroundStyle(colors.onSurfaceVariant)

                if !machineIdentity.isEmpty {
                    HStack(spacing: 6) {
                        Image(systemName: "printer.fill")
                            .font(.system(size: 13))
                            .foregroundStyle(colors.primary)
                        Text("Machine · \(machineIdentity)")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(colors.onSurface)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                    .background(colors.surfaceVariant.opacity(0.6), in: RoundedRectangle(cornerRadius: 10, style: .circular))
                }

                VStack(alignment: .leading, spacing: 6) {
                    BrandSectionLabel(text: String(localized: "PIN code"))
                    TextField("Enter PIN (e.g. 4A8K29)", text: $pincode)
                        .textInputAutocapitalization(.characters)
                        .autocorrectionDisabled()
                        .submitLabel(.done)
                        .disabled(busy)
                        .onSubmit { submitPairing() }
                        .padding(12)
                        .background(colors.surfaceVariant.opacity(0.45), in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
                        .overlay(
                            RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                                .strokeBorder(colors.outline.opacity(0.6), lineWidth: 1)
                        )
                    Text("Shown on the printer's settings screen")
                        .font(.system(size: 12))
                        .foregroundStyle(colors.onSurfaceVariant)
                }

                if busy {
                    HStack(spacing: 8) {
                        ProgressView().controlSize(.small).tint(colors.primary)
                        Text("Pairing…")
                            .font(.system(size: 13))
                            .foregroundStyle(colors.onSurfaceVariant)
                    }
                }

                if let errorText {
                    Text(errorText)
                        .font(.system(size: 13))
                        .foregroundStyle(colors.error)
                }

                BrandButton(
                    text: String(localized: "Scan QR code"),
                    onClick: { showQrScanner = true },
                    role: .Secondary,
                    enabled: !busy,
                    icon: "qrcode.viewfinder",
                    height: ButtonSize.Medium,
                    fullWidth: true
                )

                BrandButton(
                    text: String(localized: "Pair"),
                    onClick: { submitPairing() },
                    role: .Primary,
                    enabled: !pincode.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && !busy,
                    icon: "link",
                    loading: busy,
                    height: ButtonSize.Medium,
                    fullWidth: true
                )

                Spacer()
            }
            .padding(Space.lg)
            .background(colors.background)
            .navigationTitle("Add printer")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { onDismiss() }
                        .disabled(busy)
                }
            }
        }
        .fullScreenCover(isPresented: $showQrScanner) {
            QrScannerSheet(
                onCode: { raw in
                    showQrScanner = false
                    applyScannedCode(raw)
                },
                onDismiss: { showQrScanner = false }
            )
        }
    }

    private func applyScannedCode(_ raw: String) {
        errorText = nil
        guard let parsed = PairingCode.fromQr(raw) else {
            errorText = String(localized: "That QR code doesn't contain a valid Elegoo pairing code.")
            return
        }
        if !parsed.pcode.isEmpty { pcode = parsed.pcode }
        if !parsed.serialNo.isEmpty { serialNo = parsed.serialNo }
        if !parsed.pincode.isEmpty { pincode = parsed.pincode }
        if parsed.isComplete || !pincode.isEmpty {
            submitPairing()
        }
    }

    private func submitPairing() {
        let trimmedPin = pincode.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedPin.isEmpty, !busy else { return }
        busy = true
        errorText = nil
        Task {
            do {
                _ = try await printerVM.pairCloudPrinter(
                    pincode: trimmedPin,
                    pcode: pcode,
                    serialNo: serialNo
                )
                busy = false
                onPaired()
            } catch {
                busy = false
                errorText = error.localizedDescription
            }
        }
    }
}

// MARK: - AVFoundation QR Code Scanner

struct QrScannerSheet: View {
    let onCode: (String) -> Void
    let onDismiss: () -> Void

    @State private var authStatus: AVAuthorizationStatus = AVCaptureDevice.authorizationStatus(for: .video)
    @State private var cameraUnavailable: Bool = false

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()

            if cameraUnavailable {
                VStack(spacing: 14) {
                    Image(systemName: "camera.fill")
                        .font(.system(size: 36))
                        .foregroundStyle(.white.opacity(0.75))
                    Text("No camera is available on this device.")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(.white)
                    Text("Close the scanner and type the printer's PIN code instead.")
                        .font(.system(size: 13))
                        .foregroundStyle(.white.opacity(0.75))
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, Space.lg)
                }
            } else if authStatus == .authorized {
                QrCameraPreviewRepresentable(
                    onCode: onCode,
                    onUnavailable: { cameraUnavailable = true }
                )
                .ignoresSafeArea()

                // Framing reticle
                RoundedRectangle(cornerRadius: 20, style: .circular)
                    .strokeBorder(Color.LanternGold, lineWidth: 2.5)
                    .frame(width: 240, height: 240)
                    .allowsHitTesting(false)
            } else {
                VStack(spacing: Space.md) {
                    Image(systemName: "qrcode.viewfinder")
                        .font(.system(size: 44))
                        .foregroundStyle(Color.LanternGold)
                    Text("SlicePilot needs the camera to read the printer's QR code.")
                        .font(.system(size: 15))
                        .foregroundStyle(.white)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, Space.lg)
                    Button("Allow camera access") {
                        AVCaptureDevice.requestAccess(for: .video) { granted in
                            Task { @MainActor in
                                authStatus = granted ? .authorized : .denied
                            }
                        }
                    }
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(Color.LanternGold)
                }
            }

            VStack {
                HStack {
                    Spacer()
                    Button(action: onDismiss) {
                        Image(systemName: "xmark")
                            .font(.system(size: 16, weight: .bold))
                            .foregroundStyle(.white)
                            .frame(width: 40, height: 40)
                            .background(Color.black.opacity(0.6), in: Circle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Close scanner")
                }
                .padding(.horizontal, Space.md)
                .padding(.top, 14)

                Spacer()

                Text("Line up the QR code shown on the printer's screen")
                    .font(.system(size: 13, weight: .medium))
                    .foregroundStyle(.white.opacity(0.88))
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, Space.lg)
                    .padding(.bottom, Space.xl)
            }
        }
        .onAppear {
            if AVCaptureDevice.default(for: .video) == nil {
                cameraUnavailable = true
            } else if authStatus == .notDetermined {
                AVCaptureDevice.requestAccess(for: .video) { granted in
                    Task { @MainActor in
                        authStatus = granted ? .authorized : .denied
                    }
                }
            }
        }
    }
}

private struct QrCameraPreviewRepresentable: UIViewRepresentable {
    let onCode: (String) -> Void
    let onUnavailable: () -> Void

    func makeCoordinator() -> QrScannerCoordinator {
        QrScannerCoordinator(onCode: onCode, onUnavailable: onUnavailable)
    }

    func makeUIView(context: Context) -> QrPreviewUIView {
        let view = QrPreviewUIView()
        context.coordinator.start(in: view)
        return view
    }

    func updateUIView(_ uiView: QrPreviewUIView, context: Context) {}

    static func dismantleUIView(_ uiView: QrPreviewUIView, coordinator: QrScannerCoordinator) {
        coordinator.stop()
    }
}

private final class QrPreviewUIView: UIView {
    var previewLayer: AVCaptureVideoPreviewLayer?

    override func layoutSubviews() {
        super.layoutSubviews()
        previewLayer?.frame = bounds
    }
}

private final class QrScannerCoordinator: NSObject, AVCaptureMetadataOutputObjectsDelegate, @unchecked Sendable {
    private let onCode: (String) -> Void
    private let onUnavailable: () -> Void
    private let session = AVCaptureSession()
    private let queue = DispatchQueue(label: "world.yemyat.slicepilot.qr")
    private var delivered = false

    init(onCode: @escaping (String) -> Void, onUnavailable: @escaping () -> Void) {
        self.onCode = onCode
        self.onUnavailable = onUnavailable
    }

    @MainActor
    func start(in view: QrPreviewUIView) {
        guard let device = AVCaptureDevice.default(for: .video),
              let input = try? AVCaptureDeviceInput(device: device)
        else {
            onUnavailable()
            return
        }
        let preview = AVCaptureVideoPreviewLayer(session: session)
        preview.videoGravity = .resizeAspectFill
        preview.frame = view.bounds
        view.layer.addSublayer(preview)
        view.previewLayer = preview

        queue.async { [weak self] in
            guard let self else { return }
            self.session.beginConfiguration()
            if self.session.canAddInput(input) { self.session.addInput(input) }
            let output = AVCaptureMetadataOutput()
            if self.session.canAddOutput(output) {
                self.session.addOutput(output)
                output.setMetadataObjectsDelegate(self, queue: self.queue)
                if output.availableMetadataObjectTypes.contains(.qr) {
                    output.metadataObjectTypes = [.qr]
                }
            }
            self.session.commitConfiguration()
            self.session.startRunning()
        }
    }

    func stop() {
        queue.async { [weak self] in
            guard let self else { return }
            if self.session.isRunning {
                self.session.stopRunning()
            }
        }
    }

    func metadataOutput(
        _ output: AVCaptureMetadataOutput,
        didOutput metadataObjects: [AVMetadataObject],
        from connection: AVCaptureConnection
    ) {
        guard !delivered else { return }
        for obj in metadataObjects {
            if let readable = obj as? AVMetadataMachineReadableCodeObject,
               let text = readable.stringValue,
               !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            {
                delivered = true
                session.stopRunning()
                DispatchQueue.main.async { [onCode] in
                    onCode(text)
                }
                return
            }
        }
    }
}
