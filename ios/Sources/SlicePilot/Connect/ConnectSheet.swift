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

private enum CloudSignInProvider: Hashable {
    case elegoo
    case bambu
}

struct ConnectSheet: View {
    @ObservedObject var home: HomeViewModel
    @ObservedObject var printerVM: PrinterViewModel
    var onDismiss: () -> Void

    @Environment(\.appColorScheme) private var colors

    @State private var selectedTab: Int = 0  // 0 = Cloud, 1 = Local Network
    @State private var activeSignInProvider: CloudSignInProvider? = nil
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

    @State private var bambuEmail: String = ""
    @State private var bambuPassword: String = ""
    @State private var bambuShowPassword: Bool = false
    @State private var bambuCode: String = ""
    @State private var bambuCodeSending: Bool = false
    @State private var bambuCodeCooldown: Int = 0
    @State private var bambuGoogleBusy: Bool = false
    @State private var showBambuWebSignIn: Bool = false
    @State private var bambuWebSignInFromCaptcha: Bool = false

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
                if let provider = activeSignInProvider {
                    switch provider {
                    case .elegoo:
                        elegooSignInView
                    case .bambu:
                        bambuSignInView
                    }
                } else {
                    if let connected = printerVM.selectedPrinter {
                        connectedHeader(connected)
                        Divider().overlay(colors.outlineVariant.opacity(0.6))
                    } else {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("Connect your printer")
                                .font(.system(size: 24, weight: .bold))
                                .foregroundStyle(colors.onSurface)
                            Text("Connect over a cloud account or directly on your local Wi-Fi.")
                                .font(.system(size: 14))
                                .foregroundStyle(colors.onSurfaceVariant)
                        }
                    }

                    SegmentedControl(
                        options: [String(localized: "Cloud"), String(localized: "Local Network")],
                        selectedIndex: selectedTab,
                        onSelect: { selectedTab = $0 }
                    )

                    if selectedTab == 0 {
                        cloudAccountsOverview
                    } else {
                        localNetworkSection
                    }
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
            if bambuEmail.isEmpty && !printerVM.bambuCloud.email.isEmpty {
                bambuEmail = printerVM.bambuCloud.email
            }
            printerVM.syncBambuAuthFromDefaults()
        }
        .onChange(of: printerVM.cloudLoggedIn) { _, logged in
            if logged && activeSignInProvider == .elegoo {
                activeSignInProvider = nil
            }
        }
        .onChange(of: printerVM.bambuCloudLoggedIn) { _, logged in
            if logged && activeSignInProvider == .bambu {
                activeSignInProvider = nil
            }
        }
        .onChange(of: printerVM.bambuCloudNeedsWebChallenge) { _, needs in
            if needs {
                printerVM.bambuCloudConsumeWebChallenge()
                bambuWebSignInFromCaptcha = true
                showBambuWebSignIn = true
            }
        }
        .fullScreenCover(isPresented: $showBambuWebSignIn) {
            MakerWorldWebViewScreen(
                url: printerVM.bambuCloud.signInPageURL,
                title: String(localized: "Sign in to Bambu Lab"),
                bannerHint: bambuWebSignInFromCaptcha
                    ? String(localized: "Bambu Lab requested a security check (CAPTCHA) — complete it and sign in below; your session is saved automatically.")
                    : String(localized: "Sign in to Bambu Lab with Google, Apple, or email — your printers load automatically."),
                signInMode: true,
                customizer: home.browser.customizer,
                onCookies: { home.browser.customizer.setWebCookies($0) },
                onWebSession: { access, refresh, uid in
                    printerVM.adoptBambuCloudSession(accessToken: access, refreshToken: refresh, uid: uid)
                    home.browser.setBambuWebSession(accessToken: access, refreshToken: refresh, uid: uid)
                    bambuWebSignInFromCaptcha = false
                    showBambuWebSignIn = false
                },
                onDismiss: {
                    bambuWebSignInFromCaptcha = false
                    showBambuWebSignIn = false
                }
            )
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
            Text(printer.isLocal
                ? "Connected over local Wi-Fi — switch printers or disconnect below."
                : "Connected over cloud — switch printers or disconnect below.")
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
                    text: String(localized: "Done"),
                    onClick: onDismiss,
                    role: .Primary,
                    height: ButtonSize.Medium,
                    fullWidth: true
                )
                BrandButton(
                    text: String(localized: "Disconnect"),
                    onClick: { printerVM.clearSelectedPrinter() },
                    role: .Secondary,
                    height: ButtonSize.Medium,
                    fullWidth: true
                )
            }

            if printer.isLocal {
                BrandButton(
                    text: String(localized: "Change loaded filament"),
                    onClick: { showFilamentPicker = true },
                    role: .Secondary,
                    icon: "slider.horizontal.3",
                    height: ButtonSize.Small,
                    fullWidth: true
                )
            }
        }
    }

    // MARK: - Cloud Accounts Overview (provider cards -> focused sign-in)

    private var cloudAccountsOverview: some View {
        let elegooSignedIn = printerVM.demoMode || printerVM.cloudLoggedIn
        let bambuSignedIn = printerVM.bambuCloudLoggedIn

        return VStack(alignment: .leading, spacing: 12) {
            // ---- Elegoo Cloud account card ----
            cloudProviderCard(
                monogram: "E",
                title: String(localized: "Elegoo Cloud"),
                subtitle: printerVM.demoMode
                    ? String(localized: "Demo mode — printing is simulated")
                    : (printerVM.cloudLoggedIn
                        ? (printerVM.cloudEmail.isEmpty ? String(localized: "Signed in") : printerVM.cloudEmail)
                        : "Centauri Carbon & Elegoo"),
                signedIn: elegooSignedIn,
                onSignIn: { activeSignInProvider = .elegoo },
                headerActions: {
                    if printerVM.cloudLoggedIn && !printerVM.demoMode {
                        Button {
                            showAddPrinter = true
                        } label: {
                            Image(systemName: "plus")
                                .font(.system(size: 15, weight: .semibold))
                                .foregroundStyle(colors.primary)
                                .frame(width: 32, height: 32)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Add Elegoo printer")

                        Button {
                            Task { await printerVM.refreshCloudPrinters() }
                        } label: {
                            Image(systemName: "arrow.clockwise")
                                .font(.system(size: 14, weight: .semibold))
                                .foregroundStyle(colors.onSurfaceVariant)
                                .frame(width: 32, height: 32)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Refresh Elegoo printers")
                    }
                }
            ) {
                if printerVM.demoMode {
                    Button {
                        printerVM.clearSelectedPrinter()
                    } label: {
                        Label("Exit demo", systemImage: "icloud.slash")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(colors.primary)
                    }
                    .buttonStyle(.plain)
                } else {
                    if printerVM.cloudPrinters.isEmpty {
                        Text("No printers bound to this account yet.")
                            .font(.system(size: 13))
                            .foregroundStyle(colors.onSurfaceVariant)
                        BrandButton(
                            text: String(localized: "Add printer (PIN / QR)"),
                            onClick: { showAddPrinter = true },
                            role: .Secondary,
                            icon: "qrcode.viewfinder",
                            height: ButtonSize.Small,
                            fullWidth: true
                        )
                    } else {
                        VStack(spacing: 8) {
                            ForEach(printerVM.cloudPrinters) { cp in
                                let isSelected = printerVM.selectedPrinter.map { !$0.isLocal && !$0.isBambuCloud && $0.id == cp.id } ?? false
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
                                            Text(verbatim: "\(cp.model) · \(cp.online ? String(localized: "Online") : String(localized: "Offline"))")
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
                                        isSelected ? colors.primaryContainer : colors.surface,
                                        in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                                    )
                                    .overlay(
                                        RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                                            .strokeBorder(
                                                isSelected ? colors.primary : colors.outlineVariant.opacity(0.5),
                                                lineWidth: isSelected ? 1.5 : 1
                                            )
                                    )
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }

                    HStack {
                        Button {
                            printerVM.cloudLogout()
                        } label: {
                            Label("Sign out", systemImage: "rectangle.portrait.and.arrow.right")
                                .font(.system(size: 13, weight: .semibold))
                                .foregroundStyle(colors.error)
                        }
                        .buttonStyle(.plain)

                        Spacer()

                        if !printerVM.cloudPrinters.isEmpty {
                            Button {
                                showAddPrinter = true
                            } label: {
                                Label("Add printer", systemImage: "plus")
                                    .font(.system(size: 13, weight: .semibold))
                                    .foregroundStyle(colors.primary)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.top, 2)
                }
            }

            // ---- Bambu Lab Cloud account card ----
            let regionLabel = printerVM.bambuCloudRegion == BambuCloudClient.regionChina ? String(localized: "China") : String(localized: "Global")
            let bambuSubtitle: String = {
                if bambuSignedIn {
                    let user = printerVM.bambuCloudUser.isEmpty ? String(localized: "Bambu Lab account") : printerVM.bambuCloudUser
                    return "\(user) · \(regionLabel)\(printerVM.bambuCloudMqttConnected ? " · " + String(localized: "Live") : "")"
                }
                return String(localized: "X1, P1, A1, P2S & H2D cloud printers")
            }()

            cloudProviderCard(
                monogram: "B",
                title: String(localized: "Bambu Lab Cloud"),
                subtitle: bambuSubtitle,
                signedIn: bambuSignedIn,
                onSignIn: { activeSignInProvider = .bambu },
                headerActions: {
                    if bambuSignedIn {
                        Button {
                            Task { await printerVM.refreshBambuPrinters() }
                        } label: {
                            Image(systemName: "arrow.clockwise")
                                .font(.system(size: 14, weight: .semibold))
                                .foregroundStyle(colors.onSurfaceVariant)
                                .frame(width: 32, height: 32)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Refresh Bambu printers")
                    }
                }
            ) {
                if let err = printerVM.bambuCloudError, !err.isEmpty {
                    Text(err)
                        .font(.system(size: 12))
                        .foregroundStyle(colors.error)
                }

                if printerVM.bambuCloudPrinters.isEmpty {
                    Text("No printers found in your Bambu Lab account yet. Bind your printer in Bambu Handy or Bambu Studio, then tap Refresh.")
                        .font(.system(size: 13))
                        .foregroundStyle(colors.onSurfaceVariant)
                } else {
                    VStack(spacing: 8) {
                        ForEach(printerVM.bambuCloudPrinters) { cp in
                            let isSelected = printerVM.selectedPrinter?.isBambuCloud == true && printerVM.selectedPrinter?.id == cp.id
                            let filament = printerVM.filaments[cp.id]
                            Button {
                                printerVM.selectPrinter(cp.toConnectedPrinter())
                                onDismiss()
                            } label: {
                                VStack(alignment: .leading, spacing: 8) {
                                    HStack(spacing: 12) {
                                        Image(systemName: "icloud.fill")
                                            .foregroundStyle(cp.online ? colors.primary : colors.onSurfaceVariant)
                                        VStack(alignment: .leading, spacing: 2) {
                                            Text(cp.name.isEmpty ? cp.model : cp.name)
                                                .font(.system(size: 15, weight: .semibold))
                                                .foregroundStyle(colors.onSurface)
                                            Text(verbatim: "\(cp.model) · \(cp.online ? String(localized: "Online") : String(localized: "Offline"))")
                                                .font(.system(size: 12))
                                                .foregroundStyle(colors.onSurfaceVariant)
                                        }
                                        Spacer()
                                        if isSelected {
                                            Image(systemName: "checkmark.circle.fill")
                                                .foregroundStyle(colors.primary)
                                        }
                                    }
                                    if cp.online, let filament, filament.present, !filament.trays.isEmpty {
                                        ScrollView(.horizontal, showsIndicators: false) {
                                            HStack(spacing: 10) {
                                                ForEach(Array(filament.trays.enumerated()), id: \.offset) { _, tray in
                                                    HStack(spacing: 5) {
                                                        Circle()
                                                            .fill(Color(hex: tray.colorHex ?? "") ?? colors.outline)
                                                            .frame(width: 12, height: 12)
                                                            .overlay(Circle().strokeBorder(colors.outlineVariant, lineWidth: 0.75))
                                                        Text(tray.type.isEmpty ? tray.name : tray.type)
                                                            .font(.system(size: 11, weight: .medium))
                                                            .foregroundStyle(colors.onSurface)
                                                    }
                                                }
                                            }
                                            .padding(.horizontal, 8)
                                            .padding(.vertical, 5)
                                            .background(colors.surfaceVariant.opacity(0.45), in: RoundedRectangle(cornerRadius: 8, style: .circular))
                                        }
                                    }
                                    if cp.online && printerVM.bambuAuthControl[cp.id] == true {
                                        HStack(alignment: .top, spacing: 6) {
                                            Image(systemName: "info.circle")
                                                .font(.system(size: 12))
                                                .foregroundStyle(colors.onSurfaceVariant)
                                                .padding(.top, 1)
                                            Text("Authorization Control active — live monitoring works over cloud; use LAN-Only Developer Mode for remote print & controls.")
                                                .font(.system(size: 11))
                                                .foregroundStyle(colors.onSurfaceVariant)
                                                .multilineTextAlignment(.leading)
                                        }
                                        .padding(.horizontal, 8)
                                        .padding(.vertical, 6)
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                        .background(colors.surfaceVariant.opacity(0.45), in: RoundedRectangle(cornerRadius: 8, style: .circular))
                                    }
                                }
                                .padding(12)
                                .background(
                                    isSelected ? colors.primaryContainer : colors.surface,
                                    in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                                )
                                .overlay(
                                    RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                                        .strokeBorder(
                                            isSelected ? colors.primary : colors.outlineVariant.opacity(0.5),
                                            lineWidth: isSelected ? 1.5 : 1
                                        )
                                )
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }

                Button {
                    printerVM.bambuCloudLogout()
                } label: {
                    Label("Sign out", systemImage: "rectangle.portrait.and.arrow.right")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(colors.error)
                }
                .buttonStyle(.plain)
                .padding(.top, 2)
            }

            if !elegooSignedIn && !bambuSignedIn {
                HStack(spacing: 8) {
                    Image(systemName: "wifi")
                        .font(.system(size: 14))
                        .foregroundStyle(colors.onSurfaceVariant)
                    Text("On local Wi-Fi? Connect directly without signing in.")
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
                .padding(.horizontal, 4)
                .padding(.top, 2)
            }
        }
        .sheet(isPresented: $showAddPrinter) {
            AddPrinterSheet(
                printerVM: printerVM,
                accountLabel: printerVM.cloudEmail.isEmpty ? String(localized: "your Elegoo account") : printerVM.cloudEmail,
                onPaired: {
                    showAddPrinter = false
                    onDismiss()
                },
                onDismiss: { showAddPrinter = false }
            )
        }
    }

    @ViewBuilder
    private func cloudProviderCard<Actions: View, Content: View>(
        monogram: String,
        title: String,
        subtitle: String,
        signedIn: Bool,
        onSignIn: @escaping () -> Void,
        @ViewBuilder headerActions: () -> Actions,
        @ViewBuilder content: () -> Content
    ) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 12) {
                ZStack {
                    Circle()
                        .fill(signedIn ? colors.primaryContainer : colors.surface)
                        .frame(width: 40, height: 40)
                        .overlay(
                            Circle().strokeBorder(
                                signedIn ? colors.primary.opacity(0.4) : colors.outlineVariant,
                                lineWidth: 1
                            )
                        )
                    Text(monogram)
                        .font(.system(size: 16, weight: .bold))
                        .foregroundStyle(signedIn ? colors.primary : colors.onSurface)
                }

                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundStyle(colors.onSurface)
                    Text(subtitle)
                        .font(.system(size: 12))
                        .foregroundStyle(colors.onSurfaceVariant)
                        .lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                if signedIn {
                    HStack(spacing: 2) {
                        headerActions()
                    }
                } else {
                    Button(action: onSignIn) {
                        Text("Sign in")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(colors.onPrimary)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 7)
                            .background(colors.primary, in: Capsule())
                    }
                    .buttonStyle(.plain)
                }
            }
            .contentShape(Rectangle())
            .onTapGesture {
                if !signedIn { onSignIn() }
            }

            if signedIn {
                content()
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(
            colors.surfaceVariant.opacity(0.42),
            in: RoundedRectangle(cornerRadius: Radius.lg, style: .circular)
        )
        .overlay(
            RoundedRectangle(cornerRadius: Radius.lg, style: .circular)
                .strokeBorder(colors.outlineVariant.opacity(0.65), lineWidth: 1)
        )
    }

    // MARK: - Focused Elegoo Cloud Sign-in

    private var elegooSignInView: some View {
        let canSignIn: Bool = {
            let trimmedEmail = email.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmedEmail.isEmpty else { return false }
            if loginMethod == 0 { return !password.isEmpty }
            return emailCode.count == 6
        }()

        return VStack(alignment: .leading, spacing: Space.sm) {
            HStack(spacing: 10) {
                Button {
                    activeSignInProvider = nil
                } label: {
                    Image(systemName: "chevron.left")
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundStyle(colors.onSurface)
                        .frame(width: 34, height: 34)
                        .background(colors.surfaceVariant.opacity(0.6), in: Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Back")

                VStack(alignment: .leading, spacing: 2) {
                    Text("Sign in to Elegoo")
                        .font(.system(size: 20, weight: .bold))
                        .foregroundStyle(colors.onSurface)
                    Text("View and print to your Elegoo Cloud printers")
                        .font(.system(size: 12))
                        .foregroundStyle(colors.onSurfaceVariant)
                }
            }
            .padding(.bottom, 4)

            if printerVM.socialSignInAvailable {
                GoogleSignInButton(
                    title: String(localized: "Sign in with Google"),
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

                HStack {
                    Button { rememberPassword.toggle() } label: {
                        HStack(spacing: 8) {
                            Image(systemName: rememberPassword ? "checkmark.square.fill" : "square")
                                .foregroundStyle(rememberPassword ? colors.primary : colors.onSurfaceVariant)
                            Text("Remember")
                                .font(.system(size: 13))
                                .foregroundStyle(colors.onSurface)
                        }
                    }
                    .buttonStyle(.plain)

                    Spacer()

                    Button("Use email code") {
                        loginMethod = 1
                        cloudError = nil
                        cloudInfo = nil
                    }
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(colors.primary)
                    .buttonStyle(.plain)
                }
            } else {
                HStack {
                    TextField("6-digit code", text: $emailCode)
                        .keyboardType(.numberPad)
                        .onChange(of: emailCode) { _, next in
                            emailCode = String(next.filter(\.isNumber).prefix(6))
                        }
                    Button(codeCooldown > 0 ? "Resend (\(codeCooldown)s)" : codeSending ? "Sending…" : "Send code") {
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

                HStack {
                    Spacer()
                    Button("Use password instead") {
                        loginMethod = 0
                        cloudError = nil
                        cloudInfo = nil
                    }
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(colors.primary)
                    .buttonStyle(.plain)
                }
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
                text: cloudBusy ? String(localized: "Signing in…") : String(localized: "Sign in"),
                onClick: { performCloudSignIn() },
                role: .Primary,
                enabled: canSignIn && agreedToTerms && !cloudBusy && !googleBusy,
                loading: cloudBusy,
                height: ButtonSize.Large,
                fullWidth: true
            )
        }
    }

    // MARK: - Focused Bambu Lab Cloud Sign-in

    private var bambuSignInView: some View {
        let isChina = printerVM.bambuCloudRegion == BambuCloudClient.regionChina

        return VStack(alignment: .leading, spacing: Space.sm) {
            HStack(spacing: 10) {
                Button {
                    activeSignInProvider = nil
                } label: {
                    Image(systemName: "chevron.left")
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundStyle(colors.onSurface)
                        .frame(width: 34, height: 34)
                        .background(colors.surfaceVariant.opacity(0.6), in: Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Back")

                VStack(alignment: .leading, spacing: 2) {
                    Text("Sign in to Bambu Lab")
                        .font(.system(size: 20, weight: .bold))
                        .foregroundStyle(colors.onSurface)
                    Text("Printers, AMS spools & live status")
                        .font(.system(size: 12))
                        .foregroundStyle(colors.onSurfaceVariant)
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                Menu {
                    Button {
                        printerVM.setBambuCloudRegion(BambuCloudClient.regionGlobal)
                    } label: {
                        if !isChina {
                            Label("Global", systemImage: "checkmark")
                        } else {
                            Text("Global")
                        }
                    }
                    Button {
                        printerVM.setBambuCloudRegion(BambuCloudClient.regionChina)
                    } label: {
                        if isChina {
                            Label("China", systemImage: "checkmark")
                        } else {
                            Text("China")
                        }
                    }
                } label: {
                    HStack(spacing: 4) {
                        Text(isChina ? "China" : "Global")
                            .font(.system(size: 12, weight: .medium))
                            .foregroundStyle(colors.onSurface)
                        Image(systemName: "chevron.down")
                            .font(.system(size: 10, weight: .semibold))
                            .foregroundStyle(colors.onSurfaceVariant)
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 6)
                    .background(colors.surfaceVariant.opacity(0.7), in: Capsule())
                }
            }
            .padding(.bottom, 4)

            if !printerVM.bambuCloudNeedsCode {
                if !isChina {
                    GoogleSignInButton(
                        title: String(localized: "Sign in with Google"),
                        loading: bambuGoogleBusy,
                        enabled: !printerVM.bambuCloudSigningIn && !bambuGoogleBusy
                    ) {
                        performBambuGoogleSignIn()
                    }
                    GoogleOrDivider()
                }

                TextField("Bambu Lab email", text: $bambuEmail)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .keyboardType(.emailAddress)
                    .padding(12)
                    .background(colors.surfaceVariant.opacity(0.45), in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
                    .overlay(
                        RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                            .strokeBorder(colors.outline.opacity(0.6), lineWidth: 1)
                    )

                HStack {
                    Group {
                        if bambuShowPassword {
                            TextField("Password", text: $bambuPassword)
                        } else {
                            SecureField("Password", text: $bambuPassword)
                        }
                    }
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()

                    Button { bambuShowPassword.toggle() } label: {
                        Image(systemName: bambuShowPassword ? "eye.slash" : "eye")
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

                if let err = printerVM.bambuCloudError, !err.isEmpty {
                    Text(err)
                        .font(.system(size: 12))
                        .foregroundStyle(colors.error)
                }

                BrandButton(
                    text: printerVM.bambuCloudSigningIn ? String(localized: "Signing in…") : String(localized: "Sign in"),
                    onClick: {
                        Task { await printerVM.bambuCloudLogin(email: bambuEmail, password: bambuPassword) }
                    },
                    role: .Primary,
                    enabled: !printerVM.bambuCloudSigningIn && !bambuGoogleBusy && !bambuEmail.trimmingCharacters(in: .whitespaces).isEmpty && !bambuPassword.isEmpty,
                    loading: printerVM.bambuCloudSigningIn,
                    height: ButtonSize.Large,
                    fullWidth: true
                )

                BrandButton(
                    text: String(localized: "Sign in via browser (Apple / Facebook / SSO)"),
                    onClick: {
                        bambuWebSignInFromCaptcha = false
                        showBambuWebSignIn = true
                    },
                    role: .Secondary,
                    enabled: !printerVM.bambuCloudSigningIn && !bambuGoogleBusy,
                    height: ButtonSize.Medium,
                    fullWidth: true
                )
            } else {
                let isTfa = !printerVM.bambuCloudPendingTfaKey.isEmpty
                Text(isTfa
                    ? "Enter the 6-digit code from your authenticator app for \(printerVM.bambuCloudPendingEmail)."
                    : "Enter the 6-digit verification code sent to \(printerVM.bambuCloudPendingEmail).")
                    .font(.system(size: 13))
                    .foregroundStyle(colors.onSurfaceVariant)

                HStack {
                    TextField(isTfa ? "Authenticator code" : "6-digit code", text: $bambuCode)
                        .keyboardType(.numberPad)
                        .onChange(of: bambuCode) { _, next in
                            bambuCode = String(next.filter(\.isNumber).prefix(8))
                        }
                    if !isTfa {
                        Button(bambuCodeCooldown > 0 ? "Resend (\(bambuCodeCooldown)s)" : bambuCodeSending ? "Sending…" : "Resend") {
                            sendBambuEmailCode()
                        }
                        .disabled(bambuCodeSending || bambuCodeCooldown > 0)
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(colors.primary)
                        .buttonStyle(.plain)
                    }
                }
                .padding(12)
                .background(colors.surfaceVariant.opacity(0.45), in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
                .overlay(
                    RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                        .strokeBorder(colors.outline.opacity(0.6), lineWidth: 1)
                )

                if let err = printerVM.bambuCloudError, !err.isEmpty {
                    Text(err)
                        .font(.system(size: 12))
                        .foregroundStyle(colors.error)
                }

                BrandButton(
                    text: printerVM.bambuCloudSigningIn ? String(localized: "Verifying…") : String(localized: "Verify & Sign in"),
                    onClick: {
                        Task { await printerVM.bambuCloudVerifyCode(bambuCode) }
                    },
                    role: .Primary,
                    enabled: !printerVM.bambuCloudSigningIn && bambuCode.count >= 6,
                    loading: printerVM.bambuCloudSigningIn,
                    height: ButtonSize.Large,
                    fullWidth: true
                )

                Button("Back to sign-in") {
                    bambuCode = ""
                    printerVM.bambuCloudCancelVerification()
                }
                .font(.system(size: 13, weight: .semibold))
                .foregroundStyle(colors.primary)
                .buttonStyle(.plain)
            }
        }
    }

    private func sendBambuEmailCode() {
        let target = printerVM.bambuCloudPendingEmail.isEmpty ? bambuEmail : printerVM.bambuCloudPendingEmail
        guard !bambuCodeSending, bambuCodeCooldown == 0, !target.trimmingCharacters(in: .whitespaces).isEmpty else { return }
        bambuCodeSending = true
        Task {
            let ok = await printerVM.bambuCloudSendEmailCode(email: target)
            bambuCodeSending = false
            if ok {
                bambuCodeCooldown = 60
                while bambuCodeCooldown > 0 {
                    try? await Task.sleep(for: .seconds(1))
                    bambuCodeCooldown -= 1
                }
            }
        }
    }

    private func performBambuGoogleSignIn() {
        guard !bambuGoogleBusy else { return }
        bambuGoogleBusy = true
        Task { @MainActor in
            defer { bambuGoogleBusy = false }
            let server: BambuLoopbackServer
            do {
                server = try BambuLoopbackServer()
            } catch {
                printerVM.bambuCloudError = error.localizedDescription
                return
            }
            defer { server.close() }

            guard let startURL = BambuSocialLogin.thirdPartySignInURL(loopbackBaseURL: server.baseURL) else {
                printerVM.bambuCloudError = String(localized: "Unable to build Bambu Google sign-in URL.")
                return
            }

            do {
                _ = try await WebAuthSession.authenticate(
                    url: startURL,
                    callbackURLScheme: BambuSocialLogin.appCallbackScheme
                )
                var captured = server.latestResult()
                for _ in 0..<10 where captured == nil {
                    try? await Task.sleep(for: .milliseconds(50))
                    captured = server.latestResult()
                }
                guard let result = captured else {
                    printerVM.bambuCloudError = String(localized: "Google sign-in didn't return a ticket. Please try again.")
                    return
                }
                await printerVM.bambuCompleteSocialCallback(result)
                if printerVM.bambuCloudLoggedIn {
                    home.browser.setBambuWebSession(
                        accessToken: printerVM.bambuCloud.accessToken,
                        refreshToken: printerVM.bambuCloud.refreshToken,
                        uid: printerVM.bambuCloud.uid
                    )
                }
            } catch WebAuthSessionError.cancelled {
                printerVM.bambuCloudError = nil
            } catch {
                printerVM.bambuCloudError = error.localizedDescription
            }
        }
    }

    // MARK: - Local Network section (`ConnectSheet.kt:257`)

    private var localNetworkSection: some View {
        VStack(alignment: .leading, spacing: Space.sm) {
            Text("Print without signing in when your phone and printer are on the same Wi-Fi.")
                .font(.system(size: 13))
                .foregroundStyle(colors.onSurfaceVariant)

            BrandButton(
                text: printerVM.scanningLan ? String(localized: "Scanning Wi-Fi…") : String(localized: "Scan for printers"),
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
                    HStack(spacing: 0) {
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
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        if printerVM.savedLanPrinterIds.contains(dp.id) {
                            Button {
                                printerVM.forgetLanPrinter(id: dp.id)
                            } label: {
                                Image(systemName: "trash")
                                    .font(.system(size: 14, weight: .semibold))
                                    .foregroundStyle(colors.onSurfaceVariant)
                                    .frame(width: 44, height: 44)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Forget printer")
                        }
                    }
                    .background(
                        isSelected ? colors.primaryContainer : colors.surfaceVariant.opacity(0.45),
                        in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                    )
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

            BrandSectionLabel(text: String(localized: "Connect by IP / Protocol"))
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
                        text: moonrakerBusy ? String(localized: "Connecting…") : String(localized: "Connect"),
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
        case .cc1Sdcp: return String(localized: "Mainboard ID")
        case .flashforge: return String(localized: "Serial number")
        case .bambuLan: return String(localized: "Serial number (optional — auto-detected)")
        default: return String(localized: "Serial number")
        }
    }

    private var directCredentialPlaceholder: String {
        switch selectedDirectProtocol {
        case .cc2Mqtt: return String(localized: "Access code (default 123456)")
        case .octoprint: return String(localized: "OctoPrint API key")
        case .prusalink: return String(localized: "PrusaLink password or API key")
        case .flashforge: return String(localized: "Check code")
        case .bambuLan: return String(localized: "LAN Access Code (8 chars)")
        default: return String(localized: "Moonraker API key (optional)")
        }
    }

    private var directProtocolHint: String {
        switch selectedDirectProtocol {
        case .cc2Mqtt:
            return String(localized: "Enter your Centauri Carbon 2 IP address and optional access code — serial number is detected automatically.")
        case .cc1Sdcp:
            return String(localized: "Connect directly to an Elegoo Centauri Carbon 1 over SDCP WebSocket (port 3030) and HTTP upload.")
        case .octoprint:
            return String(localized: "Connect to OctoPrint over HTTP (port 80 or 5000) using your Application API key.")
        case .prusalink:
            return String(localized: "Prusa MK4 / CORE One / XL / MINI+ with PrusaLink. Enter your PrusaLink password (or user:password).")
        case .flashforge:
            return String(localized: "FlashForge Adventurer 5M / 5M Pro / AD5X / Creator 5 LAN mode (port 8898). Enter Serial Number and Check Code.")
        case .crealityWs:
            return String(localized: "Unrooted Creality OS (K1 / K2 / Hi / Ender-3 V3 / K3) over WebSocket port 9999.")
        case .bambuLan:
            return String(localized: "Bambu Lab LAN-Only Developer Mode (P1 / A1 / X1 / H2 / P2S). Serial auto-detects from the printer if left blank.")
        case .anycubicLan:
            return String(localized: "Anycubic LAN Mode (Kobra 3 / S1 / X stock firmware) on port 18910.")
        case .moonraker:
            return String(localized: "OpenCentauri COSMOS, Snapmaker U1, or any Klipper / Moonraker printer (ports 80 or 7125).")
        }
    }

    private var directHostPlaceholder: String {
        let ip = "192.168.1.42"
        func or(_ alternative: String) -> String { String(localized: "\(ip) or \(alternative)") }
        func port(_ number: Int) -> String { String(localized: "\(ip) (port \(number))") }
        switch selectedDirectProtocol {
        case .cc2Mqtt: return or("\(ip):1883")
        case .cc1Sdcp: return or("\(ip):3030")
        case .octoprint: return or("octopi.local:5000")
        case .flashforge: return port(8898)
        case .crealityWs: return port(9999)
        case .bambuLan: return port(8883)
        case .anycubicLan: return port(18910)
        default: return or("printer.local")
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
                cloudInfo = String(localized: "Verification code sent to \(addr).")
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
            cloudError = String(localized: "Google sign-in is not configured for this region.")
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
        ("#FFFFFF", String(localized: "White")),
        ("#212121", String(localized: "Black")),
        ("#9E9E9E", String(localized: "Grey")),
        ("#E53935", String(localized: "Red")),
        ("#1E88E5", String(localized: "Blue")),
        ("#43A047", String(localized: "Green")),
        ("#FB8C00", String(localized: "Orange")),
        ("#FDD835", String(localized: "Yellow")),
        ("#8E24AA", String(localized: "Purple")),
        ("#00ACC1", String(localized: "Cyan")),
        ("#D4AF37", String(localized: "Gold")),
        ("#A1887F", String(localized: "Brown")),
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

                BrandSectionLabel(text: String(localized: "Material type"))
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

                BrandSectionLabel(text: String(localized: "Spool color"))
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

                BrandSectionLabel(text: String(localized: "Printer spool"))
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
                    text: String(localized: "Save"),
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
