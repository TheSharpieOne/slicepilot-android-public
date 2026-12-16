//
//  ConnectSheet.swift
//
//  Port of `android/app/src/main/java/world/yemyat/slicepilot/ui/ConnectSheet.kt`.
//
//  Manages printer connection over Elegoo Cloud (Password / Email code + Terms consent + live
//  cloud printer list) or Local Network (LAN UDP discovery + COSMOS / Klipper Moonraker direct IP
//  probe & connect), plus Demo mode (Centauri Carbon 2 + bundled demo cube).
//

import SliceKit
import SwiftUI

private let elegooTermsURL = URL(string: "https://www.elegoo.com/pages/terms-of-service")!
private let elegooPrivacyURL = URL(string: "https://www.elegoo.com/pages/privacy-policy")!

struct ConnectSheet: View {
    @ObservedObject var home: HomeViewModel
    @ObservedObject var printerVM: PrinterViewModel
    var onDismiss: () -> Void

    @Environment(\.appColorScheme) private var colors

    @State private var selectedTab: Int = 0  // 0 = Cloud, 1 = Local Network
    @State private var loginMethod: Int = 0  // 0 = Password, 1 = Email code
    @State private var email: String = ""
    @State private var password: String = ""
    @State private var emailCode: String = ""
    @State private var showPassword: Bool = false
    @State private var rememberPassword: Bool = true
    @State private var agreedToTerms: Bool = false
    @State private var showTermsDialog: Bool = false
    @State private var cloudBusy: Bool = false
    @State private var googleBusy: Bool = false
    @State private var codeSending: Bool = false
    @State private var codeCooldown: Int = 0
    @State private var cloudError: String?
    @State private var cloudInfo: String?
    @State private var showAddPrinter: Bool = false

    @State private var directProtocolIdx: Int = 0 // 0 = Moonraker, 1 = CC2 MQTT, 2 = CC1 SDCP
    @State private var moonrakerHost: String = ""
    @State private var directSerial: String = ""
    @State private var moonrakerApiKey: String = ""
    @State private var showApiKey: Bool = false
    @State private var moonrakerBusy: Bool = false
    @State private var lanError: String?
    @State private var lanHasScanned: Bool = false
    @State private var pendingAccessCodePrinter: DiscoveredPrinter?
    @State private var accessCodePromptText: String = ""
    @State private var showFilamentPicker: Bool = false

    init(home: HomeViewModel, onDismiss: @escaping () -> Void) {
        self.home = home
        self.printerVM = home.printer
        self.onDismiss = onDismiss
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Space.md) {
                if let connected = printerVM.selectedPrinter {
                    connectedHeader(connected)
                    Divider().overlay(colors.outlineVariant.opacity(0.6))
                } else {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Connect your printer")
                            .font(.system(size: 24, weight: .bold))
                            .foregroundStyle(colors.onSurface)
                        Text("Connect your Elegoo printer over Cloud or local Wi-Fi.")
                            .font(.system(size: 14))
                            .foregroundStyle(colors.onSurfaceVariant)
                    }
                }

                SegmentedControl(
                    options: ["Cloud", "Local Network"],
                    selectedIndex: selectedTab,
                    onSelect: { selectedTab = $0 }
                )

                if selectedTab == 0 {
                    cloudSection
                } else {
                    localNetworkSection
                }

                Spacer().frame(height: Space.md)
            }
            .padding(.horizontal, Space.lg)
            .padding(.top, Space.md)
        }
        .background(colors.surface)
        .onAppear {
            selectedTab = printerVM.selectedPrinter?.isLocal == true ? 1 : 0
            if email.isEmpty && !printerVM.cloudEmail.isEmpty {
                email = printerVM.cloudEmail
            }
        }
        .alert("Terms & Privacy Policy", isPresented: $showTermsDialog) {
            Button("Agree & continue") {
                agreedToTerms = true
                performGoogleCloudSignIn()
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("By continuing with Google, you agree to the ELEGOO Terms of Service and Privacy Policy.")
        }
        .sheet(isPresented: $showFilamentPicker) {
            let cur = printerVM.selectedPrinter.flatMap { printerVM.filament(for: $0) }
            FilamentPickerSheet(
                currentMaterial: cur?.name ?? "PLA",
                currentColorHex: cur?.colorHex ?? "#FFFFFF",
                spools: (cur?.trays ?? []).map { ($0.trayId, $0.colorHex) },
                currentTrayId: cur?.trays.first?.trayId ?? 0,
                onDismiss: { showFilamentPicker = false },
                onConfirm: { mat, hex, tray in
                    printerVM.setLanPrinterFilament(material: mat, colorHex: hex, trayId: tray)
                    showFilamentPicker = false
                }
            )
        }
    }

    // MARK: - Connected header (`ConnectSheet.kt:122`)

    private func connectedHeader(_ printer: ConnectedPrinter) -> some View {
        VStack(alignment: .leading, spacing: Space.sm) {
            Text("Manage printer")
                .font(.system(size: 24, weight: .bold))
                .foregroundStyle(colors.onSurface)
            Text("Connected over \(printer.isLocal ? "local Wi-Fi" : "cloud") — switch printers or disconnect below.")
                .font(.system(size: 14))
                .foregroundStyle(colors.onSurfaceVariant)

            HStack(spacing: 12) {
                Image(systemName: printer.isLocal ? "wifi" : "icloud.fill")
                    .font(.system(size: 20))
                    .foregroundStyle(colors.primary)
                VStack(alignment: .leading, spacing: 2) {
                    Text(printer.name.isEmpty ? printer.model : printer.name)
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(colors.onSurface)
                        .lineLimit(1)
                    let ipSuffix = (printer.isLocal && !(printer.ip ?? "").isEmpty)
                        ? " · \(printer.ip!)\(printer.port != 80 ? ":\(printer.port)" : "")"
                        : ""
                    Text("\(printer.model)\(ipSuffix)")
                        .font(.system(size: 12))
                        .foregroundStyle(colors.onSurfaceVariant)
                        .lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                HStack(spacing: 4) {
                    Image(systemName: "checkmark")
                        .font(.system(size: 11, weight: .bold))
                    Text("Connected")
                        .font(.system(size: 12, weight: .semibold))
                }
                .foregroundStyle(colors.onPrimary)
                .padding(.horizontal, 8)
                .padding(.vertical, 4)
                .background(colors.primary, in: RoundedRectangle(cornerRadius: 8, style: .circular))
            }
            .padding(14)
            .background(colors.primaryContainer, in: RoundedRectangle(cornerRadius: Radius.md, style: .circular))
            .overlay(
                RoundedRectangle(cornerRadius: Radius.md, style: .circular)
                    .strokeBorder(colors.primary, lineWidth: 1.5)
            )

            HStack(spacing: 10) {
                BrandButton(
                    text: "Done",
                    onClick: onDismiss,
                    role: .Primary,
                    height: ButtonSize.Medium,
                    fullWidth: true
                )
                BrandButton(
                    text: "Disconnect",
                    onClick: { printerVM.clearSelectedPrinter() },
                    role: .Secondary,
                    height: ButtonSize.Medium,
                    fullWidth: true
                )
            }

            if printer.isLocal {
                BrandButton(
                    text: "Change loaded filament",
                    onClick: { showFilamentPicker = true },
                    role: .Secondary,
                    icon: "slider.horizontal.3",
                    height: ButtonSize.Small,
                    fullWidth: true
                )
            }
        }
    }

    // MARK: - Cloud section (`ConnectSheet.kt:534`)

    private var cloudSection: some View {
        let canSignIn: Bool = {
            let trimmedEmail = email.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmedEmail.isEmpty else { return false }
            if loginMethod == 0 { return !password.isEmpty }
            return emailCode.count == 6
        }()

        return VStack(alignment: .leading, spacing: Space.sm) {
            if printerVM.demoMode {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Demo account")
                            .font(.system(size: 17, weight: .bold))
                            .foregroundStyle(colors.onSurface)
                        Text("Demo mode — printing is simulated")
                            .font(.system(size: 12))
                            .foregroundStyle(colors.onSurfaceVariant)
                    }
                    Spacer()
                }
                Button {
                    printerVM.clearSelectedPrinter()
                } label: {
                    Label("Exit demo", systemImage: "icloud.slash")
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(colors.primary)
                }
                .buttonStyle(.plain)
            } else if printerVM.cloudLoggedIn {
                signedInCloudSection
            } else {
                Text("Sign in with your Elegoo account to print over the cloud.")
                    .font(.system(size: 13))
                    .foregroundStyle(colors.onSurfaceVariant)

                HStack(spacing: 10) {
                    Image(systemName: "wifi")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(colors.primary)
                    Text("On home Wi-Fi? Print over Local Network without signing in.")
                        .font(.system(size: 12))
                        .foregroundStyle(colors.onSurfaceVariant)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    Button("Use Wi-Fi") {
                        selectedTab = 1
                    }
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(colors.primary)
                    .buttonStyle(.plain)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 10)
                .background(
                    colors.surfaceVariant.opacity(0.55),
                    in: RoundedRectangle(cornerRadius: Radius.md, style: .circular)
                )

                if printerVM.socialSignInAvailable {
                    GoogleSignInButton(
                        title: "Sign in with Google",
                        loading: googleBusy,
                        enabled: !cloudBusy && !googleBusy
                    ) {
                        if agreedToTerms {
                            performGoogleCloudSignIn()
                        } else {
                            showTermsDialog = true
                        }
                    }
                    GoogleOrDivider()
                }

                SegmentedControl(
                    options: ["Password", "Email code"],
                    selectedIndex: loginMethod,
                    onSelect: {
                        loginMethod = $0
                        cloudError = nil
                        cloudInfo = nil
                    }
                )

                TextField("Email", text: $email)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .keyboardType(.emailAddress)
                    .padding(12)
                    .background(colors.surfaceVariant.opacity(0.45), in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
                    .overlay(
                        RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                            .strokeBorder(colors.outline.opacity(0.6), lineWidth: 1)
                    )

                if loginMethod == 0 {
                    HStack {
                        Group {
                            if showPassword {
                                TextField("Password", text: $password)
                            } else {
                                SecureField("Password", text: $password)
                            }
                        }
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()

                        Button { showPassword.toggle() } label: {
                            Image(systemName: showPassword ? "eye.slash" : "eye")
                                .foregroundStyle(colors.onSurfaceVariant)
                        }
                        .buttonStyle(.plain)
                    }
                    .padding(12)
                    .background(colors.surfaceVariant.opacity(0.45), in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
                    .overlay(
                        RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                            .strokeBorder(colors.outline.opacity(0.6), lineWidth: 1)
                    )

                    Button { rememberPassword.toggle() } label: {
                        HStack(spacing: 8) {
                            Image(systemName: rememberPassword ? "checkmark.square.fill" : "square")
                                .foregroundStyle(rememberPassword ? colors.primary : colors.onSurfaceVariant)
                            Text("Remember password")
                                .font(.system(size: 14))
                                .foregroundStyle(colors.onSurface)
                        }
                    }
                    .buttonStyle(.plain)
                } else {
                    HStack {
                        TextField("6-digit code", text: $emailCode)
                            .keyboardType(.numberPad)
                            .onChange(of: emailCode) { _, next in
                                emailCode = String(next.filter(\.isNumber).prefix(6))
                            }
                        Button(codeCooldown > 0 ? "Resend (\(codeCooldown)s)" : (codeSending ? "Sending…" : "Send code")) {
                            sendEmailCode()
                        }
                        .disabled(codeSending || codeCooldown > 0 || email.trimmingCharacters(in: .whitespaces).isEmpty)
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(colors.primary)
                        .buttonStyle(.plain)
                    }
                    .padding(12)
                    .background(colors.surfaceVariant.opacity(0.45), in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
                    .overlay(
                        RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                            .strokeBorder(colors.outline.opacity(0.6), lineWidth: 1)
                    )
                }

                HStack(alignment: .top, spacing: 8) {
                    Button { agreedToTerms.toggle() } label: {
                        Image(systemName: agreedToTerms ? "checkmark.square.fill" : "square")
                            .font(.system(size: 18))
                            .foregroundStyle(agreedToTerms ? colors.primary : colors.onSurfaceVariant)
                    }
                    .buttonStyle(.plain)

                    Text("I agree to the [ELEGOO Terms of Service](\(elegooTermsURL.absoluteString)) and [Privacy Policy](\(elegooPrivacyURL.absoluteString)).")
                        .font(.system(size: 13))
                        .foregroundStyle(colors.onSurfaceVariant)
                        .tint(colors.primary)
                }

                if let cloudError {
                    Text(cloudError)
                        .font(.system(size: 12))
                        .foregroundStyle(colors.error)
                }
                if let cloudInfo {
                    Text(cloudInfo)
                        .font(.system(size: 12))
                        .foregroundStyle(colors.secondary)
                }

                BrandButton(
                    text: cloudBusy ? "Signing in…" : "Sign in",
                    onClick: { performCloudSignIn() },
                    role: .Primary,
                    enabled: canSignIn && agreedToTerms && !cloudBusy && !googleBusy,
                    loading: cloudBusy,
                    height: ButtonSize.Large,
                    fullWidth: true
                )
            }
        }
    }

    private var signedInCloudSection: some View {
        VStack(alignment: .leading, spacing: Space.sm) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(printerVM.cloudEmail.isEmpty ? "Elegoo Cloud" : printerVM.cloudEmail)
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(colors.onSurface)
                    Text("\(printerVM.cloudPrinters.count) cloud printer\(printerVM.cloudPrinters.count == 1 ? "" : "s")\(printerVM.cloudMqttConnected ? " · MQTT live" : "")")
                        .font(.system(size: 12))
                        .foregroundStyle(colors.onSurfaceVariant)
                }
                Spacer()
                Button("Refresh") {
                    Task { await printerVM.refreshCloudPrinters() }
                }
                .font(.system(size: 13, weight: .semibold))
                .foregroundStyle(colors.primary)
                .buttonStyle(.plain)
            }

            if printerVM.cloudPrinters.isEmpty {
                Text("No printers bound to this account yet.")
                    .font(.system(size: 13))
                    .foregroundStyle(colors.onSurfaceVariant)
                    .padding(12)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(colors.surfaceVariant.opacity(0.55), in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
            } else {
                ForEach(printerVM.cloudPrinters) { cp in
                    let isSelected = printerVM.selectedPrinter?.id == cp.id
                    Button {
                        printerVM.selectPrinter(cp.toConnectedPrinter())
                        onDismiss()
                    } label: {
                        HStack(spacing: 12) {
                            Image(systemName: "icloud.fill")
                                .foregroundStyle(cp.online ? colors.primary : colors.onSurfaceVariant)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(cp.name.isEmpty ? cp.model : cp.name)
                                    .font(.system(size: 15, weight: .semibold))
                                    .foregroundStyle(colors.onSurface)
                                Text("\(cp.model) · \(cp.online ? "Online" : "Offline")")
                                    .font(.system(size: 12))
                                    .foregroundStyle(colors.onSurfaceVariant)
                            }
                            Spacer()
                            if isSelected {
                                Image(systemName: "checkmark.circle.fill")
                                    .foregroundStyle(colors.primary)
                            }
                        }
                        .padding(12)
                        .background(
                            isSelected ? colors.primaryContainer : colors.surfaceVariant.opacity(0.45),
                            in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                        )
                    }
                    .buttonStyle(.plain)
                }
            }

            BrandButton(
                text: "Add printer (PIN / QR)",
                onClick: { showAddPrinter = true },
                role: .Secondary,
                icon: "qrcode.viewfinder",
                height: ButtonSize.Medium,
                fullWidth: true
            )

            Button {
                printerVM.cloudLogout()
            } label: {
                Label("Sign out", systemImage: "rectangle.portrait.and.arrow.right")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(colors.error)
            }
            .buttonStyle(.plain)
            .padding(.top, 4)
        }
        .sheet(isPresented: $showAddPrinter) {
            AddPrinterSheet(
                printerVM: printerVM,
                accountLabel: printerVM.cloudEmail.isEmpty ? "your Elegoo account" : printerVM.cloudEmail,
                onPaired: {
                    showAddPrinter = false
                    onDismiss()
                },
                onDismiss: { showAddPrinter = false }
            )
        }
    }

    // MARK: - Local Network section (`ConnectSheet.kt:257`)

    private var localNetworkSection: some View {
        VStack(alignment: .leading, spacing: Space.sm) {
            Text("Print without signing in when your phone and printer are on the same Wi-Fi.")
                .font(.system(size: 13))
                .foregroundStyle(colors.onSurfaceVariant)

            BrandButton(
                text: printerVM.scanningLan ? "Scanning Wi-Fi…" : "Scan for printers",
                onClick: {
                    lanError = nil
                    lanHasScanned = true
                    Task { await printerVM.scanLanPrinters() }
                },
                role: .Primary,
                enabled: !printerVM.scanningLan,
                icon: "wifi",
                loading: printerVM.scanningLan,
                height: ButtonSize.Medium,
                fullWidth: true
            )

            if !printerVM.lanPrinters.isEmpty {
                ForEach(printerVM.lanPrinters) { dp in
                    let isSelected = printerVM.selectedPrinter?.id == dp.id
                    Button {
                        if dp.lanProtocol == .cc2Mqtt && dp.needsAccessCode && dp.apiKey.isEmpty {
                            accessCodePromptText = ""
                            pendingAccessCodePrinter = dp
                        } else {
                            printerVM.selectPrinter(dp.toConnectedPrinter())
                            onDismiss()
                        }
                    } label: {
                        HStack(spacing: 12) {
                            Image(systemName: "wifi")
                                .foregroundStyle(colors.primary)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(dp.name.isEmpty ? dp.model : dp.name)
                                    .font(.system(size: 15, weight: .semibold))
                                    .foregroundStyle(colors.onSurface)
                                Text("\(dp.model) · \(dp.ip)\(dp.port != 80 ? ":\(dp.port)" : "")")
                                    .font(.system(size: 12))
                                    .foregroundStyle(colors.onSurfaceVariant)
                            }
                            Spacer()
                            if isSelected {
                                Image(systemName: "checkmark.circle.fill")
                                    .foregroundStyle(colors.primary)
                            }
                        }
                        .padding(12)
                        .background(
                            isSelected ? colors.primaryContainer : colors.surfaceVariant.opacity(0.45),
                            in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                        )
                    }
                    .buttonStyle(.plain)
                }
            } else {
                HStack(alignment: .center, spacing: 10) {
                    Image(systemName: "info.circle")
                        .foregroundStyle(colors.onSurfaceVariant)
                    Text(
                        lanHasScanned
                            ? "No local printers answered the Wi-Fi broadcast. You can enter your COSMOS or Moonraker IP address directly below."
                            : "No local printers detected yet. Make sure your printer and phone are connected to the same Wi-Fi, then tap Scan."
                    )
                    .font(.system(size: 13))
                    .foregroundStyle(colors.onSurfaceVariant)
                }
                .padding(14)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(colors.surfaceVariant.opacity(0.6), in: RoundedRectangle(cornerRadius: 14, style: .circular))
            }

            BrandSectionLabel(text: "Connect by IP / Protocol")
            VStack(alignment: .leading, spacing: 10) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(Array(Self.directProtocols.enumerated()), id: \.offset) { idx, proto in
                            let active = idx == directProtocolIdx
                            Button {
                                directProtocolIdx = idx
                                lanError = nil
                            } label: {
                                Text(proto.displayName)
                                    .font(.system(size: 12, weight: active ? .semibold : .medium))
                                    .foregroundStyle(active ? colors.onPrimary : colors.onSurface)
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 6)
                                    .background(
                                        active ? colors.primary : colors.surface,
                                        in: RoundedRectangle(cornerRadius: 10, style: .circular)
                                    )
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 10, style: .circular)
                                            .strokeBorder(active ? Color.clear : colors.outline.opacity(0.4), lineWidth: 1)
                                    )
                            }
                            .buttonStyle(.plain)
                            .disabled(moonrakerBusy)
                        }
                    }
                }

                Text(directProtocolHint)
                    .font(.system(size: 12))
                    .foregroundStyle(colors.onSurfaceVariant)

                TextField(directHostPlaceholder, text: $moonrakerHost)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .submitLabel(.go)
                    .onSubmit { connectDirectLan() }
                    .padding(12)
                    .background(colors.surface, in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
                    .overlay(
                        RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                            .strokeBorder(colors.outline.opacity(0.6), lineWidth: 1)
                    )

                if selectedDirectProtocol == .cc1Sdcp || selectedDirectProtocol == .flashforge || selectedDirectProtocol == .bambuLan {
                    TextField(directSerialPlaceholder, text: $directSerial)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .padding(12)
                        .background(colors.surface, in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
                        .overlay(
                            RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                                .strokeBorder(colors.outline.opacity(0.6), lineWidth: 1)
                        )
                }

                if alwaysShowsCredentialField || (selectedDirectProtocol == .moonraker && showApiKey) {
                    TextField(directCredentialPlaceholder, text: $moonrakerApiKey)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .padding(12)
                        .background(colors.surface, in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
                        .overlay(
                            RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                                .strokeBorder(colors.outline.opacity(0.6), lineWidth: 1)
                        )
                }

                if let lanError {
                    Text(lanError)
                        .font(.system(size: 12))
                        .foregroundStyle(colors.error)
                }

                HStack(spacing: 8) {
                    BrandButton(
                        text: moonrakerBusy ? "Connecting…" : "Connect",
                        onClick: { connectDirectLan() },
                        role: .Primary,
                        enabled: !moonrakerHost.trimmingCharacters(in: .whitespaces).isEmpty && !moonrakerBusy,
                        loading: moonrakerBusy,
                        height: ButtonSize.Small,
                        fullWidth: true
                    )
                    if selectedDirectProtocol == .moonraker {
                        Button(showApiKey ? "Hide key" : "API key") {
                            showApiKey.toggle()
                        }
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(colors.primary)
                        .buttonStyle(.plain)
                        .padding(.horizontal, 8)
                    }
                }
            }
            .padding(14)
            .background(colors.surfaceVariant.opacity(0.55), in: RoundedRectangle(cornerRadius: Radius.md, style: .circular))
            .overlay(
                RoundedRectangle(cornerRadius: Radius.md, style: .circular)
                    .strokeBorder(Color.LanternGold.opacity(0.18), lineWidth: 1)
            )
            .alert(
                "Printer access code",
                isPresented: Binding(
                    get: { pendingAccessCodePrinter != nil },
                    set: { if !$0 { pendingAccessCodePrinter = nil } }
                )
            ) {
                TextField("Access code", text: $accessCodePromptText)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                Button("Connect") {
                    if let dp = pendingAccessCodePrinter {
                        var conn = dp.toConnectedPrinter()
                        conn.apiKey = accessCodePromptText.trimmingCharacters(in: .whitespacesAndNewlines)
                        printerVM.selectPrinter(conn)
                        pendingAccessCodePrinter = nil
                        onDismiss()
                    }
                }
                Button("Cancel", role: .cancel) {
                    pendingAccessCodePrinter = nil
                }
            } message: {
                Text("Enter the LAN access code shown on the Centauri Carbon 2 screen (leave blank for default 123456).")
            }
        }
    }

    private static let directProtocols: [PrinterProtocol] = [
        .moonraker, .cc2Mqtt, .cc1Sdcp, .octoprint, .prusalink, .flashforge, .crealityWs, .bambuLan, .anycubicLan,
    ]

    private var selectedDirectProtocol: PrinterProtocol {
        Self.directProtocols[min(Self.directProtocols.count - 1, max(0, directProtocolIdx))]
    }

    private var alwaysShowsCredentialField: Bool {
        switch selectedDirectProtocol {
        case .cc2Mqtt, .octoprint, .prusalink, .flashforge, .bambuLan: return true
        default: return false
        }
    }

    private var directSerialPlaceholder: String {
        switch selectedDirectProtocol {
        case .cc1Sdcp: return "Mainboard ID"
        case .flashforge: return "Serial number"
        case .bambuLan: return "Serial number (optional — auto-detected)"
        default: return "Serial number"
        }
    }

    private var directCredentialPlaceholder: String {
        switch selectedDirectProtocol {
        case .cc2Mqtt: return "Access code (default 123456)"
        case .octoprint: return "OctoPrint API key"
        case .prusalink: return "PrusaLink password or API key"
        case .flashforge: return "Check code"
        case .bambuLan: return "LAN Access Code (8 chars)"
        default: return "Moonraker API key (optional)"
        }
    }

    private var directProtocolHint: String {
        switch selectedDirectProtocol {
        case .cc2Mqtt:
            return "Enter your Centauri Carbon 2 IP address and optional access code — serial number is detected automatically."
        case .cc1Sdcp:
            return "Connect directly to an Elegoo Centauri Carbon 1 over SDCP WebSocket (port 3030) and HTTP upload."
        case .octoprint:
            return "Connect to OctoPrint over HTTP (port 80 or 5000) using your Application API key."
        case .prusalink:
            return "Prusa MK4 / CORE One / XL / MINI+ with PrusaLink. Enter your PrusaLink password (or user:password)."
        case .flashforge:
            return "FlashForge Adventurer 5M / 5M Pro / AD5X / Creator 5 LAN mode (port 8898). Enter Serial Number and Check Code."
        case .crealityWs:
            return "Unrooted Creality OS (K1 / K2 / Hi / Ender-3 V3 / K3) over WebSocket port 9999."
        case .bambuLan:
            return "Bambu Lab LAN-Only Developer Mode (P1 / A1 / X1 / H2 / P2S). Serial auto-detects from the printer if left blank."
        case .anycubicLan:
            return "Anycubic LAN Mode (Kobra 3 / S1 / X stock firmware) on port 18910."
        case .moonraker:
            return "OpenCentauri COSMOS, Snapmaker U1, or any Klipper / Moonraker printer (ports 80 or 7125)."
        }
    }

    private var directHostPlaceholder: String {
        switch selectedDirectProtocol {
        case .cc2Mqtt: return "192.168.1.42 or 192.168.1.42:1883"
        case .cc1Sdcp: return "192.168.1.42 or 192.168.1.42:3030"
        case .octoprint: return "192.168.1.42 or octopi.local:5000"
        case .flashforge: return "192.168.1.42 (port 8898)"
        case .crealityWs: return "192.168.1.42 (port 9999)"
        case .bambuLan: return "192.168.1.42 (port 8883)"
        case .anycubicLan: return "192.168.1.42 (port 18910)"
        default: return "192.168.1.42 or printer.local"
        }
    }

    // MARK: - Actions

    private func sendEmailCode() {
        let addr = email.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !addr.isEmpty else { return }
        codeSending = true
        cloudError = nil
        cloudInfo = nil
        Task {
            do {
                let secs = try await printerVM.cloudSendEmailCode(email: addr)
                codeSending = false
                cloudInfo = "Verification code sent to \(addr)."
                codeCooldown = secs
                while codeCooldown > 0 {
                    try? await Task.sleep(for: .seconds(1))
                    codeCooldown -= 1
                }
            } catch {
                codeSending = false
                cloudError = error.localizedDescription
            }
        }
    }

    private func performGoogleCloudSignIn() {
        guard let url = printerVM.cloudSocialSignInURL() else {
            cloudError = "Google sign-in is not configured for this region."
            return
        }
        googleBusy = true
        cloudError = nil
        cloudInfo = nil
        Task {
            do {
                let callbackURL = try await WebAuthSession.authenticate(
                    url: url,
                    callbackURLScheme: CloudSocialLogin.callbackScheme
                )
                try await printerVM.cloudCompleteSocialLogin(callbackURL: callbackURL)
                googleBusy = false
            } catch WebAuthSessionError.cancelled {
                googleBusy = false
            } catch {
                googleBusy = false
                cloudError = error.localizedDescription
            }
        }
    }

    private func performCloudSignIn() {
        let addr = email.trimmingCharacters(in: .whitespacesAndNewlines)
        cloudBusy = true
        cloudError = nil
        cloudInfo = nil
        Task {
            do {
                if loginMethod == 0 {
                    try await printerVM.cloudLogin(email: addr, password: password)
                } else {
                    try await printerVM.cloudLoginWithEmailCode(email: addr, code: emailCode)
                }
                cloudBusy = false
            } catch {
                cloudBusy = false
                cloudError = error.localizedDescription
            }
        }
    }

    private func connectDirectLan() {
        let raw = moonrakerHost.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !raw.isEmpty else { return }
        moonrakerBusy = true
        lanError = nil
        let proto = selectedDirectProtocol
        let serial = (proto == .cc1Sdcp || proto == .flashforge || proto == .bambuLan) ? directSerial : ""
        let code = moonrakerApiKey
        Task {
            do {
                _ = try await printerVM.connectDirectLan(
                    protocolKind: proto,
                    rawHost: raw,
                    serial: serial,
                    accessCode: code
                )
                moonrakerBusy = false
                onDismiss()
            } catch {
                moonrakerBusy = false
                lanError = error.localizedDescription
            }
        }
    }
}

// MARK: - Set Loaded Filament Sheet (`ConnectSheet.kt:1102 FilamentPickerDialog`)

private struct FilamentPickerSheet: View {
    let spools: [(Int, String?)]
    let onDismiss: () -> Void
    let onConfirm: (String, String, Int) -> Void

    @Environment(\.appColorScheme) private var colors
    @State private var selectedMaterial: String
    @State private var selectedColorHex: String
    @State private var selectedTrayId: Int

    private let materials = ["PLA", "PETG", "ABS", "TPU", "PLA+", "PLA-CF", "PETG-CF", "ASA", "PC", "PA"]
    private let palette: [(hex: String, name: String)] = [
        ("#FFFFFF", "White"),
        ("#212121", "Black"),
        ("#9E9E9E", "Grey"),
        ("#E53935", "Red"),
        ("#1E88E5", "Blue"),
        ("#43A047", "Green"),
        ("#FB8C00", "Orange"),
        ("#FDD835", "Yellow"),
        ("#8E24AA", "Purple"),
        ("#00ACC1", "Cyan"),
        ("#D4AF37", "Gold"),
        ("#A1887F", "Brown"),
    ]

    init(
        currentMaterial: String,
        currentColorHex: String?,
        spools: [(Int, String?)],
        currentTrayId: Int,
        onDismiss: @escaping () -> Void,
        onConfirm: @escaping (String, String, Int) -> Void
    ) {
        self.spools = spools
        self.onDismiss = onDismiss
        self.onConfirm = onConfirm
        _selectedMaterial = State(initialValue: currentMaterial.isEmpty ? "PLA" : currentMaterial)
        _selectedColorHex = State(initialValue: currentColorHex ?? "#FFFFFF")
        _selectedTrayId = State(initialValue: currentTrayId)
    }

    var body: some View {
        let slotOptions: [(Int, String?)] = spools.isEmpty ? (0...3).map { ($0, nil) } : spools

        ScrollView {
            VStack(alignment: .leading, spacing: Space.md) {
                HStack {
                    Text("Set Loaded Filament")
                        .font(.system(size: 20, weight: .bold))
                        .foregroundStyle(colors.onSurface)
                    Spacer()
                    Button("Cancel", action: onDismiss)
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(colors.onSurfaceVariant)
                        .buttonStyle(.plain)
                }

                BrandSectionLabel(text: "Material type")
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 74), spacing: 8)], spacing: 8) {
                    ForEach(materials, id: \.self) { mat in
                        let active = selectedMaterial.caseInsensitiveCompare(mat) == .orderedSame
                        Button {
                            selectedMaterial = mat
                        } label: {
                            Text(mat)
                                .font(.system(size: 13, weight: active ? .bold : .medium))
                                .foregroundStyle(active ? colors.onPrimaryContainer : colors.onSurface)
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 8)
                                .background(
                                    active ? colors.primaryContainer : colors.surfaceVariant,
                                    in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                                )
                                .overlay(
                                    RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                                        .strokeBorder(active ? colors.primary : colors.outlineVariant, lineWidth: 1)
                                )
                        }
                        .buttonStyle(.plain)
                    }
                }

                BrandSectionLabel(text: "Spool color")
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 56), spacing: 10)], spacing: 12) {
                    ForEach(palette, id: \.hex) { swatch in
                        let active = selectedColorHex.caseInsensitiveCompare(swatch.hex) == .orderedSame
                        Button {
                            selectedColorHex = swatch.hex
                        } label: {
                            VStack(spacing: 4) {
                                ZStack {
                                    Circle()
                                        .fill(Color(hex: swatch.hex) ?? .gray)
                                        .frame(width: 36, height: 36)
                                        .overlay(
                                            Circle().strokeBorder(
                                                active ? colors.primary : colors.outlineVariant,
                                                lineWidth: active ? 3 : 1
                                            )
                                        )
                                    if active {
                                        Image(systemName: "checkmark")
                                            .font(.system(size: 14, weight: .bold))
                                            .foregroundStyle(
                                                (swatch.hex == "#FFFFFF" || swatch.hex == "#FDD835") ? .black : .white
                                            )
                                    }
                                }
                                Text(swatch.name)
                                    .font(.system(size: 11))
                                    .foregroundStyle(colors.onSurfaceVariant)
                                    .lineLimit(1)
                            }
                        }
                        .buttonStyle(.plain)
                    }
                }

                BrandSectionLabel(text: "Printer spool")
                HStack(spacing: 8) {
                    ForEach(slotOptions, id: \.0) { trayId, trayColor in
                        let active = selectedTrayId == trayId
                        Button {
                            selectedTrayId = trayId
                        } label: {
                            HStack(spacing: 6) {
                                Circle()
                                    .fill(Color(hex: trayColor ?? "") ?? colors.outline)
                                    .frame(width: 12, height: 12)
                                Text("Slot \(trayId + 1)")
                                    .font(.system(size: 12, weight: active ? .bold : .medium))
                            }
                            .foregroundStyle(active ? colors.onPrimaryContainer : colors.onSurface)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 8)
                            .background(
                                active ? colors.primaryContainer : colors.surfaceVariant,
                                in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                            )
                            .overlay(
                                RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                                    .strokeBorder(active ? colors.primary : colors.outlineVariant, lineWidth: 1)
                            )
                        }
                        .buttonStyle(.plain)
                    }
                }

                BrandButton(
                    text: "Save",
                    onClick: { onConfirm(selectedMaterial, selectedColorHex, selectedTrayId) },
                    role: .Primary,
                    height: ButtonSize.Large,
                    fullWidth: true
                )
            }
            .padding(.horizontal, Space.lg)
            .padding(.vertical, Space.md)
        }
        .background(colors.surface)
    }
}
