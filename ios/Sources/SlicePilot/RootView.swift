import SliceKit
import SwiftUI

@main
struct SlicePilotApp: App {
    /// Decided before any view model writes its settings, so a fresh install is not mistaken for
    /// an upgrade from 1.0.0 (which predates What's New tracking).
    private let whatsNew: WhatsNewPresentation?

    init() {
        FirebaseTelemetry.configure()
        FirebaseTelemetry.logEvent("app_open", parameters: ["platform": "ios"])
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
        whatsNew = version.isEmpty ? nil : WhatsNewStore().checkForLaunch(currentVersion: version)
    }

    var body: some Scene {
        WindowGroup {
            RootView(whatsNew: whatsNew)
        }
    }
}

/// The iOS counterpart of `MainActivity.kt`: one shell that hosts the tab bar.
/// `MainActivity` is a single-activity Compose host whose content is wrapped in
/// `ElegooSlicerTheme` and painted with the palette's `background` role; on iOS that role
/// is this `RootView`, so it applies `elegooSlicerTheme(...)` from DesignSystem.swift and
/// nothing else (MainActivity's animated `SpiritedBackground` is a screen-level component
/// of Phase 4, and the tab bar's own look comes from the theme's `primary` tint).
///
/// The three top-level tabs shipped by the Android shell (`AppTabBar.kt`: Home, Printer, Files).
/// Home embeds the model browse/search feed directly, and Print setup is a task flow presented
/// without the bottom tab bar whenever a model is picked, downloaded, or reopened from Home.
struct RootView: View {
    @StateObject private var home: HomeViewModel
    @StateObject private var library: LibraryViewModel
    @StateObject private var printSetup: PrintSetupViewModel
    @StateObject private var historySliceFlow = SliceFlowViewModel()

    @Environment(\.scenePhase) private var scenePhase

    @State private var selection: Tab = .home
    @State private var showPrintSetup = false
    @State private var expandedSource: ModelSource? = nil
    @State private var showHistoryGcodePreview = false
    @State private var historyPrintJob: PrintMonitorJob?
    /// Android `PREF_OWNED_PRINTER`: nil until the first-run question is answered or skipped.
    @State private var ownedPrinter: String? = OwnedPrinter.answer

    @State private var whatsNew: WhatsNewPresentation?

    init(home: HomeViewModel = HomeViewModel(), whatsNew: WhatsNewPresentation? = nil) {
        _whatsNew = State(initialValue: whatsNew)
        // Boot the linked C++ slicer core + bundled Elegoo profiles before view models read presets.
        SliceEngine.initializeBundledEngine()
        _home = StateObject(wrappedValue: home)
        _library = StateObject(wrappedValue: LibraryViewModel(home: home, favorites: home.browser.favoritesStore))
        _printSetup = StateObject(wrappedValue: PrintSetupViewModel(home: home))
    }

    var printer: PrinterViewModel { home.printer }

    var body: some View {
        let animateAmbient = !showPrintSetup
            && expandedSource == nil
            && !showHistoryGcodePreview
            && historyPrintJob == nil
            && home.route == nil
            && home.browser.state.detail == nil
            && !home.browser.state.loadingDetail

        ZStack(alignment: .top) {
            TabView(selection: $selection) {
                HomeView(
                    vm: home,
                    animateBackground: animateAmbient && selection == .home
                )
                    .tabItem { Label(Tab.home.title, systemImage: Tab.home.symbol) }
                    .tag(Tab.home)

                PrinterView(
                    vm: printer,
                    isTabActive: !showPrintSetup
                        && expandedSource == nil
                        && !showHistoryGcodePreview
                        && historyPrintJob == nil
                        && home.route != .printMonitor
                        && selection == .printer,
                    darkTheme: home.darkTheme,
                    animateBackground: animateAmbient,
                    selectedProfile: printSetup.config.printer,
                    recommendedProfiles: printSetup.setupPrinterOptions(),
                    allProfiles: printSetup.allPrinterProfiles,
                    nozzleSizes: printSetup.nozzleSizesForSelectedPrinter(),
                    selectedNozzle: printSetup.selectedNozzle,
                    onSelectProfile: { printSetup.setSetupPrinter($0) },
                    onSelectNozzle: { printSetup.selectNozzle($0) },
                    onOpenConnect: { home.openConnect() }
                )
                .tabItem { Label(Tab.printer.title, systemImage: Tab.printer.symbol) }
                .tag(Tab.printer)

                LibraryView(
                    vm: library,
                    onFindModels: { selection = .home },
                    animateBackground: animateAmbient && selection == .files
                )
                    .tabItem { Label(Tab.files.title, systemImage: Tab.files.symbol) }
                    .tag(Tab.files)
            }
            .opacity((showPrintSetup || expandedSource != nil) ? 0 : 1)
            .allowsHitTesting(!showPrintSetup && expandedSource == nil)

            if let source = expandedSource, !showPrintSetup {
                LiveSourceListHost(
                    browser: home.browser,
                    source: source,
                    onBack: { expandedSource = nil }
                )
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .transition(.opacity)
            }

            if showPrintSetup {
                PrintSetupView(
                    vm: printSetup,
                    gcodeHistory: library.gcodeHistory,
                    onBack: { showPrintSetup = false }
                )
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .transition(.opacity)
            }

            GlobalDownloadBannerHost(browser: home.browser)

            CloudMessageBannerHost(printer: home.printer, onSignIn: { reconnectCloud() })

            if showOwnedPrinterQuestion {
                OwnedPrinterQuestion(
                    onAnswer: { answerOwnedPrinter($0) },
                    onSkip: { answerOwnedPrinter("skipped") }
                )
            }
        }
        .background(
            ModelDetailOverlayHost(
                browser: home.browser,
                printer: home.printer,
                onRequestLoadModel: { path in openDownloadedModel(path: path) }
            )
        )
        .sheet(item: $home.route) { route in
            HomeRouteDestination(
                route: route,
                vm: home,
                onLocalFilePicked: { url in openExternalURL(url) }
            )
        }
        .fullScreenCover(isPresented: $showHistoryGcodePreview) {
            SliceFlowView(
                vm: historySliceFlow,
                setup: printSetup,
                gcodeHistory: library.gcodeHistory,
                onClose: { showHistoryGcodePreview = false },
                onStartPrint: { gcodePath, stats in
                    let job = PrintMonitorJob(
                        fileName: URL(fileURLWithPath: gcodePath).lastPathComponent,
                        gcodePath: gcodePath,
                        totalLayers: max(1, stats.layerCount ?? 1),
                        estimatedSeconds: stats.estimatedSeconds,
                        bedLeveling: historySliceFlow.bedLeveling,
                        slots: printSetup.activePrintSlots()
                    )
                    showHistoryGcodePreview = false
                    Task { @MainActor in
                        try? await Task.sleep(for: .milliseconds(350))
                        historyPrintJob = job
                    }
                }
            )
        }
        .fullScreenCover(item: $historyPrintJob) { job in
            PrintMonitorView(
                printerVM: home.printer,
                gcodeFileName: job.fileName,
                gcodePath: job.gcodePath,
                totalLayers: job.totalLayers,
                estimatedSeconds: job.estimatedSeconds,
                bedLeveling: job.bedLeveling,
                slots: job.slots,
                onBack: { historyPrintJob = nil },
                onDone: {
                    historyPrintJob = nil
                    selection = .home
                }
            )
        }
        .onAppear {
            printer.reconnectSavedLanPrinter()
            wireNavigationCallbacks()
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .background {
                printer.onAppBackgrounded()
            } else if phase == .active {
                printer.onAppForegrounded()
            }
        }
        .onOpenURL { url in
            guard url.isFileURL else { return }
            openExternalURL(url)
        }
        .elegooSlicerTheme(darkTheme: home.darkTheme)
        .sheet(item: Binding(
            get: { whatsNew.map { WhatsNewItem(presentation: $0) } },
            set: { if $0 == nil { dismissWhatsNew() } }
        )) { item in
            WhatsNewSheet(presentation: item.presentation, onDismiss: { dismissWhatsNew() })
                .elegooSlicerTheme(darkTheme: home.darkTheme)
        }
        .onChange(of: home.route) { _, next in
            if next == .printSetup {
                home.route = nil
                expandedSource = nil
                ensureDefaultPrinterProfile()
                showPrintSetup = true
            } else if case let .browse(src) = next {
                home.route = nil
                expandedSource = src
            }
        }
    }

    private func wireNavigationCallbacks() {
        home.onOpenPrintSetup = {
            expandedSource = nil
            ensureDefaultPrinterProfile()
            showPrintSetup = true
        }
        home.onOpenSourceList = { source in
            expandedSource = source
        }
        home.onOpenGcodeFile = { path, printerProfile in
            openGcodePreview(path: path, printerProfile: printerProfile, isArchived: library.gcodeHistory.owns(path))
        }
        library.onOpenModel = { path in
            openDownloadedModel(path: path)
        }
        library.onOpenGcode = { entry in
            openGcodePreview(path: entry.gcodePath, printerProfile: entry.printer, isArchived: true)
        }
    }

    private func openGcodePreview(path: String, printerProfile: String?, isArchived: Bool) {
        historySliceFlow.openExistingGcode(path: path, printerProfile: printerProfile, isArchived: isArchived)
        showHistoryGcodePreview = true
    }

    private func openExternalURL(_ url: URL) {
        let ext = url.pathExtension.lowercased()
        if ext == "gcode" || ext == "gco" || ext == "g" {
            home.importExternalFile(from: url)
            return
        }
        expandedSource = nil
        ensureDefaultPrinterProfile()
        home.importExternalFile(from: url)
        showPrintSetup = true
    }

    /// Ensure a valid printer profile is active, load a downloaded STL/3MF, and open Print setup.
    private func openDownloadedModel(path: String) {
        expandedSource = nil
        ensureDefaultPrinterProfile()
        home.selectModel(at: URL(fileURLWithPath: path))
        showPrintSetup = true
    }

    private func dismissWhatsNew() {
        guard let shown = whatsNew else { return }
        WhatsNewStore().markSeen(shown.currentVersion)
        FirebaseTelemetry.logEvent("whats_new_dismissed", parameters: ["version": shown.currentVersion, "platform": "ios"])
        whatsNew = nil
    }

    /// First launch, Home on screen, no printer and nothing else in front: ask once.
    private var showOwnedPrinterQuestion: Bool {
        ownedPrinter == nil
            && whatsNew == nil
            && selection == .home
            && !showPrintSetup
            && expandedSource == nil
            && !showHistoryGcodePreview
            && historyPrintJob == nil
            && home.route == nil
            && home.browser.state.detail == nil
            && printer.selectedPrinter == nil
    }

    /// Android `answerOwnedPrinter`: remember the answer and, while no printer is connected, start
    /// slicing from the machine they named (a connected printer always sets its own profile).
    private func answerOwnedPrinter(_ key: String) {
        OwnedPrinter.record(key)
        withAnimation(.easeOut(duration: 0.2)) { ownedPrinter = key }
        guard printer.selectedPrinter == nil,
              let profile = OwnedPrinter.profile(for: key),
              printSetup.printerProfiles.contains(profile) else { return }
        printSetup.setSetupPrinter(profile)
    }

    /// "Sign in" on the eviction banner: reopen Google/Facebook sign-in directly (the new session
    /// lands in the current clientId slot, which a Matrix sign-in no longer evicts); password and
    /// email-code accounts get the connect sheet.
    private func reconnectCloud() {
        let printer = home.printer
        guard let provider = printer.reconnectSocialProvider,
              let url = printer.cloudSocialSignInURL(provider: provider) else {
            home.openConnect()
            return
        }
        FirebaseTelemetry.logEvent("cloud_reconnect_social", parameters: ["provider": provider, "platform": "ios"])
        Task { @MainActor in
            do {
                let callbackURL = try await WebAuthSession.authenticate(
                    url: url,
                    callbackURLScheme: CloudSocialLogin.callbackScheme
                )
                try await printer.cloudCompleteSocialLogin(callbackURL: callbackURL, provider: provider)
            } catch WebAuthSessionError.cancelled {
                // The user closed the sheet: leave them signed out, nothing to report.
            } catch {
                printer.cloudMessage = error.localizedDescription
            }
        }
    }

    private func ensureDefaultPrinterProfile() {
        if let current = printSetup.config.printer, !current.isEmpty {
            if home.slicerProfile == nil {
                home.slicerProfile = current
            }
            return
        }
        if let cc2 = printSetup.printerProfiles.first(where: {
            $0.localizedCaseInsensitiveContains("Centauri Carbon 2") && $0.contains("0.4") && !$0.contains("+")
        }) ?? printSetup.printerProfiles.first(where: {
            $0.localizedCaseInsensitiveContains("Centauri Carbon") && $0.contains("0.4") && !$0.contains("C")
        }) ?? printSetup.printerProfiles.first {
            printSetup.setSetupPrinter(cc2)
            home.slicerProfile = cc2
        }
    }
}

private struct LiveSourceListHost: View {
    @ObservedObject var browser: ModelBrowser
    let source: ModelSource
    let onBack: () -> Void

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        let section = browser.state.sections.first(where: { $0.source == source })
            ?? SourceSection(source: source, loading: true, results: [])
        let favorited = Set(browser.favorites.compactMap { fav in
            fav.listingId.isEmpty ? nil : "\(fav.source)|\(fav.listingId)"
        })
        SourceListOverlay(
            section: section,
            onBack: onBack,
            favoritedListings: favorited,
            onLoadMore: { browser.loadMore(source) },
            onOpen: { browser.openDetail($0) }
        )
        .background(colors.background)
    }
}

/// Port of Android `MainActivity`'s `cloudMessage` snackbar: a short notice, and when Elegoo
/// evicted our session (`cloudReconnectNeeded`) a "Sign in" action that reopens the connect sheet.
private struct CloudMessageBannerHost: View {
    @ObservedObject var printer: PrinterViewModel
    var onSignIn: () -> Void

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        // The ZStack this sits in is stretched under the status bar by the TabView, so a plain
        // top-aligned banner lands behind the Dynamic Island. Pin to the real top inset instead.
        GeometryReader { proxy in
            banner
                .padding(.top, max(proxy.safeAreaInsets.top, Self.windowTopInset))
                .frame(maxWidth: .infinity, alignment: .top)
        }
        .ignoresSafeArea(edges: .top)
    }

    /// The key window's top inset, for hosts where SwiftUI reports none to this layer.
    private static var windowTopInset: CGFloat {
        UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows)
            .first(where: \.isKeyWindow)?
            .safeAreaInsets.top ?? 0
    }

    private var banner: some View {
        Group {
            if let message = printer.cloudMessage {
                HStack(spacing: Space.sm) {
                    Image(systemName: "exclamationmark.triangle.fill")
                        .foregroundStyle(colors.onErrorContainer)
                    Text(message)
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(colors.onErrorContainer)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    if printer.cloudReconnectNeeded {
                        Button("Sign in") {
                            printer.consumeCloudMessage()
                            onSignIn()
                        }
                        .font(.system(size: 13, weight: .bold))
                        .foregroundStyle(colors.primary)
                    }
                    Button {
                        printer.consumeCloudMessage()
                    } label: {
                        Image(systemName: "xmark").font(.system(size: 12, weight: .bold))
                    }
                    .foregroundStyle(colors.onErrorContainer)
                    .accessibilityLabel("Dismiss")
                }
                .padding(.horizontal, Space.md)
                .padding(.vertical, Space.sm)
                .background(colors.errorContainer, in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
                .padding(.horizontal, Space.md)
                .padding(.top, Space.xs)
                .transition(.move(edge: .top).combined(with: .opacity))
                .task(id: message) {
                    try? await Task.sleep(nanoseconds: 10_000_000_000)
                    if !Task.isCancelled { printer.consumeCloudMessage() }
                }
            }
        }
        .animation(.easeInOut(duration: 0.2), value: printer.cloudMessage)
    }
}

private struct GlobalDownloadBannerHost: View {
    @ObservedObject var browser: ModelBrowser

    var body: some View {
        if let file = browser.state.downloadingFile {
            DownloadProgressBanner(name: file, progress: browser.state.downloadProgress)
                .padding(.horizontal, Space.md)
                .padding(.top, Space.xs)
        }
    }
}

/// App-wide overlay host mirroring Android `MainActivity`'s `ModelDetailHost` above `Scaffold`, so
/// tapping any model listing from Home, Browse, or `SourceListOverlay` opens one shared detail sheet.
private struct ModelDetailOverlayHost: View {
    @ObservedObject var browser: ModelBrowser
    @ObservedObject var printer: PrinterViewModel
    var onRequestLoadModel: (String) -> Void

    private var presented: Binding<Bool> {
        Binding(
            get: { browser.state.detail != nil || browser.state.loadingDetail },
            set: { if !$0 { browser.closeDetail() } }
        )
    }

    var body: some View {
        Color.clear
            .fullScreenCover(isPresented: presented) {
                ModelDetailView(
                    browser: browser,
                    onRequestLoadModel: onRequestLoadModel,
                    nexprintSignedIn: printer.cloudLoggedIn,
                    nexprintGoogleAvailable: printer.socialSignInAvailable,
                    onNexprintSignIn: { email, password, done in
                        Task { @MainActor in
                            do {
                                try await printer.cloudLogin(email: email, password: password)
                                done(nil)
                            } catch {
                                done(error.localizedDescription)
                            }
                        }
                    },
                    onNexprintSendEmailCode: { email, done in
                        Task { @MainActor in
                            do {
                                _ = try await printer.cloudSendEmailCode(email: email)
                                done(nil)
                            } catch {
                                done(error.localizedDescription)
                            }
                        }
                    },
                    onNexprintSignInWithCode: { email, code, done in
                        Task { @MainActor in
                            do {
                                try await printer.cloudLoginWithEmailCode(email: email, code: code)
                                done(nil)
                            } catch {
                                done(error.localizedDescription)
                            }
                        }
                    },
                    onNexprintGoogleSignIn: { done in
                        Task { @MainActor in
                            guard let url = printer.cloudSocialSignInURL() else {
                                done(String(localized: "Google sign-in is not configured for this region."))
                                return
                            }
                            do {
                                let callbackURL = try await WebAuthSession.authenticate(
                                    url: url,
                                    callbackURLScheme: CloudSocialLogin.callbackScheme
                                )
                                try await printer.cloudCompleteSocialLogin(callbackURL: callbackURL)
                                done(nil)
                            } catch WebAuthSessionError.cancelled {
                                done("")
                            } catch {
                                done(error.localizedDescription)
                            }
                        }
                    }
                )
            }
    }
}

/// Top-level bottom bar destinations matching Android's `AppTabBar` (Home, Printer, Files).
enum Tab: String, CaseIterable {
    case home, printer, files

    var title: String {
        switch self {
        case .home: String(localized: "Home")
        case .printer: String(localized: "Printer")
        case .files: String(localized: "Files")
        }
    }

    var symbol: String {
        switch self {
        case .home: "house.fill"
        case .printer: "printer.fill"
        case .files: "folder.fill"
        }
    }
}

private struct WhatsNewItem: Identifiable {
    let presentation: WhatsNewPresentation
    var id: String { presentation.currentVersion }
}
