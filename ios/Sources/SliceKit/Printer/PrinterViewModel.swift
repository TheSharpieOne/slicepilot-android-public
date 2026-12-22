import Foundation
import UIKit

/// `ui/AppViewModel.kt`'s printer group as one observable object: the printers the app knows, the
/// selected one, its last status, its filament, and the camera that belongs to it.
///
/// Wires all four real printer transports + live local/cloud camera streaming:
/// - **Elegoo Cloud**: REST auth/devices/report-data + live MQTT 5.0 WebSocket push (`CloudMqttManager`)
///   + Agora RTM commands (`CloudRtmManager`) + Agora RTC live camera (`CloudRtcCamera`)
/// - **Elegoo CC2 LAN**: UDP 52700 discovery + chunked HTTP PUT `/upload` + TCP MQTT 3.1.1 monitor (`CC2LanMonitor`) + `:8080/?action=stream` MJPEG camera (armed via method 1042)
/// - **Elegoo CC1 LAN**: UDP 3000 discovery + multipart HTTP POST `/uploadFile/upload` + SDCP WebSocket monitor (`CC1LanMonitor`) + `:3031/video` MJPEG camera
/// - **OpenCentauri COSMOS / Moonraker**: HTTP probe + status polling + controls + multipart `/server/files/upload` + `/server/webcams/list` MJPEG camera
/// - **Demo mode**: simulated Centauri Carbon 2 + 4-spool Canvas for offline slicing verification
/// Inline surfaces that can host the shared live camera view (`cameraRtcView` / `cameraFrameData`).
/// Agora RTC renders into one shared `UIView`, so only the active owner may attach it at a time.
public enum CameraSurface: Hashable, Sendable {
    case printerTab
    case printMonitor
}

@MainActor
public final class PrinterViewModel: ObservableObject {
    @Published public var availablePrinters: [ConnectedPrinter] = []
    @Published public var selectedPrinter: ConnectedPrinter?
    @Published public var printStatus: PrintStatus? {
        didSet {
            if let status = printStatus {
                let name = selectedPrinter.map { $0.name.isEmpty ? $0.model : $0.name } ?? String(localized: "Printer")
                printNotifications.onStatus(printerName: name, status: status)
                if status.live { selectedLanPrinterDidRespond() }
            }
        }
    }
    @Published public var demoMode: Bool = false

    @Published public var cameraOn: Bool = false
    @Published public private(set) var activeCameraSurface: CameraSurface? = nil
    @Published public private(set) var cameraFullscreenOwner: CameraSurface? = nil
    @Published public var cameraFrameData: Data?
    @Published public var cameraRtcView: UIView?
    @Published public var cameraVideoReady: Bool = false
    @Published public var cameraError: String?
    @Published public var activeCameraURL: String?
    @Published public var capturedPhotoCount: Int = 0

    public var cameraFullscreen: Bool {
        cameraFullscreenOwner != nil
    }

    public var hasLiveCameraPicture: Bool {
        cameraFrameData != nil || (cameraRtcView != nil && cameraVideoReady)
    }

    @Published public var filaments: [String: FilamentInfo] = [:]

    public let cloudClient: ElegooCloudClient
    public let cloudMqtt: CloudMqttManager
    public let cloudRtm: CloudRtmManager
    private let cloudRtc: CloudRtcCamera
    public let bambuCloud: BambuCloudClient
    public let bambuCloudMqtt: BambuCloudMqttManager
    public let bambuCloudPrint: BambuCloudPrintManager
    public let printNotifications: PrintNotificationManager

    @Published public var cloudLoggedIn: Bool = false {
        didSet { if cloudLoggedIn { cloudReconnectNeeded = false } }
    }
    /// One-shot notice for the shell to show (Android's `cloudMessage` snackbar).
    @Published public var cloudMessage: String?
    /// True when the Elegoo cloud evicted our session, so the notice offers a "Sign in" action.
    @Published public var cloudReconnectNeeded: Bool = false
    @Published public var cloudEmail: String = ""
    @Published public var cloudMqttConnected: Bool = false
    @Published public var cloudPrinters: [CloudPrinter] = []

    @Published public var bambuCloudLoggedIn: Bool = false
    @Published public var bambuCloudSigningIn: Bool = false
    @Published public var bambuCloudNeedsCode: Bool = false
    @Published public var bambuCloudPendingEmail: String = ""
    @Published public var bambuCloudPendingTfaKey: String = ""
    @Published public var bambuCloudNeedsWebChallenge: Bool = false
    @Published public var bambuCloudError: String?
    @Published public var bambuCloudRegion: String = BambuCloudClient.regionGlobal
    @Published public var bambuCloudUser: String = ""
    @Published public var bambuCloudMqttConnected: Bool = false
    @Published public var bambuCloudPrinters: [CloudPrinter] = []
    @Published public var bambuAuthControl: [String: Bool] = [:]

    @Published public var lanPrinters: [DiscoveredPrinter] = []
    @Published public var scanningLan: Bool = false

    private var pendingLight: (state: Bool, until: ContinuousClock.Instant)?
    private var pendingSpeed: (mode: Int, percent: Int?, until: ContinuousClock.Instant)?
    private var speedCommandTask: Task<Void, Never>?
    private var justStartedPrintUntil: Date? = nil
    private var remainingTimeEstimator = RemainingTimeEstimator()
    private var cameraClaimants: Set<CameraSurface> = []
    private var watchTask: Task<Void, Never>?
    private var watchingPrinterId: String?
    private var cameraTask: Task<Void, Never>?
    private var cameraHeartbeatTask: Task<Void, Never>?
    private var cameraGen: Int = 0
    private var cloudCameraRtcUid: Int?
    private var cloudCameraSerial: String?
    private var activeLanMonitor: LanLiveMonitor?
    private let savedLanStore = SavedLanPrinterStore()
    @Published public private(set) var savedLanPrinterIds: Set<String> = []

    public init(cloudClient: ElegooCloudClient = .shared, bambuCloud: BambuCloudClient = .shared) {
        self.cloudClient = cloudClient
        self.cloudMqtt = CloudMqttManager()
        self.cloudRtm = CloudRtmManager(cloud: cloudClient)
        self.cloudRtc = CloudRtcCamera()
        self.bambuCloud = bambuCloud
        self.bambuCloudMqtt = BambuCloudMqttManager()
        self.bambuCloudPrint = BambuCloudPrintManager(cloud: bambuCloud)
        self.printNotifications = PrintNotificationManager()
        self.cloudLoggedIn = cloudClient.isLoggedIn
        self.cloudEmail = cloudClient.email
        self.bambuCloudLoggedIn = bambuCloud.isLoggedIn
        self.bambuCloudRegion = bambuCloud.region
        self.bambuCloudUser = bambuCloud.displayName.isEmpty ? bambuCloud.email : bambuCloud.displayName
        self.capturedPhotoCount = Self.countSavedPhotos()
        self.printNotifications.onControlAction = { [weak self] action in
            switch action {
            case .pause: self?.pausePrint()
            case .resume: self?.resumePrint()
            case .stop: self?.stopPrintJob()
            }
        }
        wireCloudMqttCallbacks()
        wireBambuCloudMqttCallbacks()
        loadSavedLanPrinters()
        if cloudClient.isLoggedIn {
            Task { [weak self] in
                await self?.refreshCloudPrinters()
                await self?.startCloudMqttIfNeeded()
            }
        }
        if bambuCloud.isLoggedIn {
            Task { [weak self] in
                await self?.refreshBambuPrinters()
            }
        }
    }

    // MARK: - Selection & lifecycle

    public func selectPrinter(_ printer: ConnectedPrinter) {
        if let current = selectedPrinter, current.id == printer.id {
            // Same printer: only go on when its address or access code changed.
            guard printer.isLocal,
                  current.ip != printer.ip || current.port != printer.port || current.apiKey != printer.apiKey
            else { return }
        }
        stopCamera(force: true)
        stopActiveMonitor()
        remainingTimeEstimator.reset()
        if printer.id != "demo-cc2" { demoMode = false }
        selectedPrinter = printer
        printStatus = nil
        cameraError = nil
        cameraFrameData = nil
        activeCameraURL = nil
        if let idx = availablePrinters.firstIndex(where: { $0.id == printer.id }) {
            if printer.isLocal { availablePrinters[idx] = printer }
        } else {
            availablePrinters.insert(printer, at: 0)
        }
        if !demoMode { savedLanStore.lastSelectedId = printer.isLocal ? printer.id : nil }
        watchSelectedPrinter()
    }

    public func clearSelectedPrinter() {
        if !demoMode { savedLanStore.lastSelectedId = nil }
        stopCamera(force: true)
        stopActiveMonitor()
        remainingTimeEstimator.reset()
        printNotifications.reset(clearDelivered: true)
        selectedPrinter = nil
        printStatus = nil
        cameraError = nil
        cameraFrameData = nil
        activeCameraURL = nil
        demoMode = false
    }

    // MARK: - Saved LAN printers

    private func loadSavedLanPrinters() {
        lanPrinters = savedLanStore.printers
        savedLanPrinterIds = Set(lanPrinters.map(\.id))
        availablePrinters = lanPrinters.map {
            var printer = $0.toConnectedPrinter()
            printer.online = false  // until it answers
            return printer
        }
    }

    /// Reselects the LAN printer that was in use when the app last quit. It shows as offline until
    /// it answers.
    public func reconnectSavedLanPrinter() {
        guard selectedPrinter == nil, !demoMode,
              let id = savedLanStore.lastSelectedId,
              let saved = savedLanStore.printer(id: id),
              !saved.needsAccessCode || !saved.apiKey.isEmpty
        else { return }
        var printer = saved.toConnectedPrinter()
        printer.online = false
        selectPrinter(printer)
    }

    public func forgetLanPrinter(id: String) {
        if selectedPrinter?.id == id { clearSelectedPrinter() }
        savedLanStore.remove(id: id)
        savedLanPrinterIds.remove(id)
        lanPrinters.removeAll { $0.id == id }
        availablePrinters.removeAll { $0.id == id }
    }

    /// Saves the printer only now that it has answered, so a mistyped address or access code is
    /// never remembered (the CC2 UDP probe does not check the code).
    private func selectedLanPrinterDidRespond() {
        guard !demoMode, var printer = selectedPrinter, printer.isLocal else { return }
        if !printer.online {
            printer.online = true
            selectedPrinter = printer
            if let idx = availablePrinters.firstIndex(where: { $0.id == printer.id }) {
                availablePrinters[idx].online = true
            }
        }
        if savedLanStore.save(printer) {
            savedLanPrinterIds.insert(printer.id)
            if let saved = savedLanStore.printer(id: printer.id) {
                if let idx = lanPrinters.firstIndex(where: { $0.id == saved.id }) {
                    lanPrinters[idx] = saved
                } else {
                    lanPrinters.insert(saved, at: 0)
                }
            }
        }
    }

    /// Scan replies carry no credentials: fill in the saved ones, and keep saved printers that
    /// did not answer.
    private func mergeSavedLanPrinters(into found: [DiscoveredPrinter]) -> [DiscoveredPrinter] {
        let merged = found.map { dp -> DiscoveredPrinter in
            guard dp.apiKey.isEmpty, let saved = savedLanStore.printer(id: dp.id) else { return dp }
            return DiscoveredPrinter(
                id: dp.id, ip: dp.ip, port: dp.port, serial: dp.serial, model: dp.model, name: dp.name,
                lanMode: dp.lanMode, needsAccessCode: saved.needsAccessCode,
                lanProtocol: dp.lanProtocol, apiKey: saved.apiKey
            )
        }
        let foundIds = Set(found.map(\.id))
        return merged + savedLanStore.printers.filter { !foundIds.contains($0.id) }
    }

    private func stopActiveMonitor() {
        watchTask?.cancel()
        watchTask = nil
        watchingPrinterId = nil
        speedCommandTask?.cancel()
        speedCommandTask = nil
        pendingSpeed = nil
        activeLanMonitor?.shutdown()
        activeLanMonitor = nil
    }

    // MARK: - Elegoo Cloud Auth, Printers & MQTT 5.0 Live Push

    private func wireCloudMqttCallbacks() {
        cloudMqtt.onConnectionChange = { [weak self] connected in
            Task { @MainActor [weak self] in
                self?.cloudMqttConnected = connected
            }
        }
        cloudMqtt.onStatusUpdate = { [weak self] deviceCode, status in
            Task { @MainActor [weak self] in
                guard let self, let active = self.selectedPrinter, !active.isLocal, !self.demoMode else { return }
                if active.id == deviceCode || active.serial == deviceCode {
                    self.printStatus = self.applyIncomingStatus(status)
                }
            }
        }
        cloudMqtt.onOnlineUpdate = { [weak self] deviceCode, isOnline in
            Task { @MainActor [weak self] in
                guard let self else { return }
                for idx in self.availablePrinters.indices {
                    if self.availablePrinters[idx].id == deviceCode || self.availablePrinters[idx].serial == deviceCode {
                        self.availablePrinters[idx].online = isOnline
                    }
                }
                if let idx = self.cloudPrinters.firstIndex(where: { $0.id == deviceCode }) {
                    let old = self.cloudPrinters[idx]
                    self.cloudPrinters[idx] = CloudPrinter(id: old.id, name: old.name, model: old.model, online: isOnline)
                }
                if var sel = self.selectedPrinter, sel.id == deviceCode || sel.serial == deviceCode {
                    sel.online = isOnline
                    self.selectedPrinter = sel
                }
            }
        }
        cloudMqtt.onFilamentUpdate = { [weak self] deviceCode, info in
            Task { @MainActor [weak self] in
                guard let self else { return }
                self.filaments[deviceCode] = CloudMqttManager.mergeFilamentUpdate(
                    existing: self.filaments[deviceCode],
                    incoming: info
                )
            }
        }
    }

    public func startCloudMqttIfNeeded() async {
        guard cloudClient.isLoggedIn, !cloudMqtt.connected else { return }
        if let cfg = try? await cloudClient.getMqttConfig() {
            cloudMqtt.start(config: cfg)
        }
    }

    private static let lastAuthMethodKey = "slicepilot.last_cloud_auth_method"

    /// How the current cloud session was signed in ("password", "email_code", "google", ...).
    public var lastCloudAuthMethod: String {
        UserDefaults.standard.string(forKey: Self.lastAuthMethodKey) ?? "unknown"
    }

    private func recordCloudLogin(method: String) {
        UserDefaults.standard.set(method, forKey: Self.lastAuthMethodKey)
        cloudReconnectNeeded = false
        FirebaseTelemetry.logEvent("cloud_login_success", parameters: ["method": method, "platform": "ios"])
    }

    /// The social provider to reopen after Elegoo ended the session, or nil when the connect
    /// sheet should open instead. Google and Facebook accounts have no saved password to recover
    /// with, so "Sign in" goes straight back to that provider (Android `reconnectCloud`).
    public var reconnectSocialProvider: String? {
        let method = CloudSocialLogin.normalizeProvider(lastCloudAuthMethod)
        return CloudSocialLogin.isSupported(method) ? method : nil
    }

    public func cloudLogin(email: String, password: String) async throws {
        let user = try await cloudClient.login(email: email, password: password)
        recordCloudLogin(method: "password")
        cloudLoggedIn = true
        cloudEmail = user.email
        await refreshCloudPrinters()
        await startCloudMqttIfNeeded()
    }

    public func cloudSendEmailCode(email: String) async throws -> Int {
        try await cloudClient.sendEmailLoginCode(email: email)
    }

    public func cloudLoginWithEmailCode(email: String, code: String) async throws {
        let user = try await cloudClient.loginWithEmailCode(email: email, code: code)
        recordCloudLogin(method: "email_code")
        cloudLoggedIn = true
        cloudEmail = user.email
        await refreshCloudPrinters()
        await startCloudMqttIfNeeded()
    }

    public var socialSignInAvailable: Bool {
        cloudClient.socialSignInSupported
    }

    public func cloudSocialSignInURL(provider: String = CloudSocialLogin.providerGoogle) -> URL? {
        cloudClient.socialSignInURL(provider: provider)
    }

    public func cloudCompleteSocialLogin(
        callbackURL: URL,
        provider: String = CloudSocialLogin.providerGoogle
    ) async throws {
        if let err = CloudSocialLogin.error(from: callbackURL), !err.isEmpty {
            throw CloudClientError.message(err)
        }
        guard let token = CloudSocialLogin.token(from: callbackURL), !token.isEmpty else {
            throw CloudClientError.message(String(localized: "Google sign-in didn't return a token. Please try again."))
        }
        let user = try await cloudClient.loginWithSocial(provider: provider, providerToken: token)
        recordCloudLogin(method: CloudSocialLogin.normalizeProvider(provider))
        cloudLoggedIn = true
        cloudEmail = user.email
        await refreshCloudPrinters()
        await startCloudMqttIfNeeded()
    }

    public func refreshCloudPrinters() async {
        guard cloudClient.isLoggedIn else { return }
        do {
            let list = try await cloudClient.listPrinters()
            cloudPrinters = list
            for cp in list {
                let connected = cp.toConnectedPrinter()
                if let idx = availablePrinters.firstIndex(where: { $0.id == connected.id }) {
                    availablePrinters[idx] = connected
                } else {
                    availablePrinters.append(connected)
                }
                if let filament = await cloudClient.getFilament(deviceCode: cp.id) {
                    filaments[cp.id] = filament
                }
            }
            if selectedPrinter == nil, let first = list.first(where: \.online) ?? list.first {
                selectPrinter(first.toConnectedPrinter())
            }
            await startCloudMqttIfNeeded()
        } catch {
            // Keep prior state on transient network failure, but a dropped session is not transient.
            if ElegooCloudClient.isAuthFailure(error.localizedDescription) {
                handleCloudSessionEvicted()
            }
        }
    }

    /// Port of Android `handleCloudSessionEvicted`: Elegoo only allows one session per account, so
    /// signing in elsewhere (Matrix, desktop) kills this one. Sign out locally and say why.
    private func handleCloudSessionEvicted() {
        guard cloudClient.isLoggedIn, !demoMode else { return }
        let message = String(localized: "Elegoo ended your cloud session — sign in again to keep printing")
        FirebaseTelemetry.logEvent(
            "cloud_signed_out",
            parameters: [
                "message": message,
                "was_cloud_selected": String(selectedPrinter.map { !$0.isLocal } ?? false),
                "method": lastCloudAuthMethod,
                "client": cloudClient.sessionClientSlot(),
                "platform": "ios",
            ]
        )
        cloudLogout()
        cloudReconnectNeeded = true
        cloudMessage = message
    }

    public func consumeCloudMessage() {
        cloudMessage = nil
    }

    public func cloudLogout() {
        stopCamera(force: true)
        cloudMqtt.stop()
        cloudRtm.release()
        cloudClient.logout()
        cloudLoggedIn = false
        cloudEmail = ""
        cloudMqttConnected = false
        cloudPrinters = []
        if let sel = selectedPrinter, !sel.isLocal, !sel.isBambuCloud, !demoMode {
            clearSelectedPrinter()
        }
    }

    // MARK: - Bambu Lab Cloud Auth, Printers & Live MQTT

    private func wireBambuCloudMqttCallbacks() {
        bambuCloudMqtt.onConnectionChange = { [weak self] connected in
            Task { @MainActor [weak self] in
                self?.bambuCloudMqttConnected = connected
            }
        }
        bambuCloudMqtt.onStatusUpdate = { [weak self] serial, status in
            Task { @MainActor [weak self] in
                guard let self else { return }
                if let ac = status.authorizationControl, self.bambuAuthControl[serial] != ac {
                    self.bambuAuthControl[serial] = ac
                }
                guard let active = self.selectedPrinter, active.isBambuCloud, !self.demoMode else { return }
                if active.id == serial || active.serial == serial {
                    self.printStatus = self.applyIncomingStatus(status)
                }
            }
        }
        bambuCloudMqtt.onFilamentUpdate = { [weak self] serial, info in
            Task { @MainActor [weak self] in
                self?.filaments[serial] = info
            }
        }
        bambuCloudMqtt.onCommandError = { [weak self] err in
            Task { @MainActor [weak self] in
                self?.cloudMessage = err
            }
        }
    }

    public func setBambuCloudRegion(_ region: String) {
        bambuCloud.region = region
        bambuCloudRegion = bambuCloud.region
        bambuCloudError = nil
    }

    public func syncBambuAuthFromDefaults() {
        let logged = bambuCloud.isLoggedIn
        let changed = bambuCloudLoggedIn != logged
        bambuCloudLoggedIn = logged
        bambuCloudUser = bambuCloud.displayName.isEmpty ? bambuCloud.email : bambuCloud.displayName
        if logged && (changed || bambuCloudPrinters.isEmpty) {
            Task { [weak self] in
                await self?.refreshBambuPrinters()
            }
        }
    }

    public func adoptBambuCloudSession(accessToken: String, refreshToken: String = "", uid: String = "", email: String = "", name: String = "") {
        guard !accessToken.isEmpty else { return }
        bambuCloud.adoptSession(accessToken: accessToken, refreshToken: refreshToken, uid: uid, email: email, name: name)
        bambuCloudLoggedIn = true
        bambuCloudSigningIn = false
        bambuCloudNeedsCode = false
        bambuCloudPendingEmail = ""
        bambuCloudPendingTfaKey = ""
        bambuCloudNeedsWebChallenge = false
        bambuCloudError = nil
        bambuCloudUser = bambuCloud.displayName.isEmpty ? bambuCloud.email : bambuCloud.displayName
        Task { [weak self] in
            await self?.refreshBambuPrinters()
        }
    }

    public func bambuCloudLogin(email: String, password: String) async {
        guard !bambuCloudSigningIn else { return }
        bambuCloudSigningIn = true
        bambuCloudError = nil
        bambuCloudNeedsWebChallenge = false
        let res = await bambuCloud.login(email: email, password: password)
        bambuCloudSigningIn = false
        switch res {
        case .signedIn:
            bambuCloudLoggedIn = true
            bambuCloudNeedsCode = false
            bambuCloudPendingEmail = ""
            bambuCloudPendingTfaKey = ""
            bambuCloudUser = bambuCloud.displayName.isEmpty ? bambuCloud.email : bambuCloud.displayName
            await refreshBambuPrinters()
        case .verifyCodeRequired(let pending, _):
            bambuCloudNeedsCode = true
            bambuCloudPendingEmail = pending
            bambuCloudPendingTfaKey = ""
        case .tfaRequired(let pending, let key, _):
            bambuCloudNeedsCode = true
            bambuCloudPendingEmail = pending
            bambuCloudPendingTfaKey = key
        case .captchaRequired:
            bambuCloudNeedsCode = false
            bambuCloudPendingTfaKey = ""
            bambuCloudNeedsWebChallenge = true
        case .error(let msg):
            bambuCloudError = msg
        }
    }

    public func bambuCloudVerifyCode(_ code: String) async {
        guard !bambuCloudSigningIn else { return }
        let email = bambuCloudPendingEmail
        let tfaKey = bambuCloudPendingTfaKey
        bambuCloudSigningIn = true
        bambuCloudError = nil
        let res = tfaKey.isEmpty
            ? await bambuCloud.loginWithCode(email: email, code: code)
            : await bambuCloud.loginWithTfa(email: email, tfaKey: tfaKey, tfaCode: code)
        bambuCloudSigningIn = false
        switch res {
        case .signedIn:
            bambuCloudLoggedIn = true
            bambuCloudNeedsCode = false
            bambuCloudPendingEmail = ""
            bambuCloudPendingTfaKey = ""
            bambuCloudUser = bambuCloud.displayName.isEmpty ? bambuCloud.email : bambuCloud.displayName
            await refreshBambuPrinters()
        case .captchaRequired:
            bambuCloudNeedsCode = false
            bambuCloudPendingTfaKey = ""
            bambuCloudNeedsWebChallenge = true
        case .error(let msg):
            bambuCloudError = msg
        default:
            break
        }
    }

    public func bambuCloudSendEmailCode(email: String) async -> Bool {
        do {
            try await bambuCloud.sendEmailVerificationCode(email: email)
            bambuCloudPendingEmail = email.trimmingCharacters(in: .whitespacesAndNewlines)
            bambuCloudPendingTfaKey = ""
            bambuCloudNeedsCode = true
            bambuCloudError = nil
            return true
        } catch {
            bambuCloudError = error.localizedDescription
            return false
        }
    }

    public func bambuCloudCancelVerification() {
        bambuCloudNeedsCode = false
        bambuCloudPendingEmail = ""
        bambuCloudPendingTfaKey = ""
        bambuCloudNeedsWebChallenge = false
        bambuCloudError = nil
    }

    public func bambuCloudConsumeWebChallenge() {
        bambuCloudNeedsWebChallenge = false
    }

    public func bambuCompleteSocialCallback(_ result: BambuCallbackResult) async {
        bambuCloudSigningIn = true
        bambuCloudError = nil
        switch result {
        case .ticket(let ticket):
            do {
                let sess = try await BambuSocialLogin.exchangeTicket(ticket)
                adoptBambuCloudSession(accessToken: sess.accessToken, refreshToken: sess.refreshToken, uid: sess.uid)
            } catch {
                bambuCloudSigningIn = false
                bambuCloudError = error.localizedDescription
            }
        case .directToken(let access, let refresh):
            let uid = await BambuSocialLogin.fetchProfileUid(accessToken: access)
            adoptBambuCloudSession(accessToken: access, refreshToken: refresh, uid: uid)
        case .error(let msg):
            bambuCloudSigningIn = false
            bambuCloudError = msg
        }
    }

    public func refreshBambuPrinters() async {
        guard bambuCloud.isLoggedIn else {
            bambuCloudLoggedIn = false
            bambuCloudPrinters = []
            return
        }
        _ = await bambuCloud.resolveUidAndProfile()
        bambuCloudUser = bambuCloud.displayName.isEmpty ? bambuCloud.email : bambuCloud.displayName
        do {
            let list = try await bambuCloud.listPrinters()
            bambuCloudPrinters = list
            bambuCloudError = nil
            for cp in list {
                let connected = cp.toConnectedPrinter()
                if let idx = availablePrinters.firstIndex(where: { $0.id == connected.id }) {
                    availablePrinters[idx] = connected
                } else {
                    availablePrinters.append(connected)
                }
            }
            if selectedPrinter == nil, let first = list.first(where: \.online) ?? list.first {
                selectPrinter(first.toConnectedPrinter())
            }
            await startBambuCloudMqttIfNeeded()
        } catch {
            if BambuCloudClient.isAuthFailure(error.localizedDescription) {
                bambuCloudLogout()
                cloudMessage = String(localized: "Bambu Lab session expired — please sign in again.")
            } else {
                bambuCloudError = error.localizedDescription
            }
        }
    }

    public func startBambuCloudMqttIfNeeded() async {
        guard bambuCloud.isLoggedIn else { return }
        let uid = await bambuCloud.resolveUidAndProfile()
        guard !uid.isEmpty else { return }
        var serials = bambuCloudPrinters.map(\.id)
        if let sel = selectedPrinter, sel.isBambuCloud {
            let sn = (sel.serial?.isEmpty == false ? sel.serial! : sel.id)
            if !serials.contains(sn) { serials.append(sn) }
            bambuCloudMqtt.setActiveSerial(sn)
        }
        bambuCloudMqtt.start(host: bambuCloud.mqttHost, uid: uid, accessToken: bambuCloud.accessToken, serials: serials)
    }

    public func bambuCloudLogout() {
        bambuCloudMqtt.stop()
        bambuCloud.logout()
        bambuCloudLoggedIn = false
        bambuCloudSigningIn = false
        bambuCloudNeedsCode = false
        bambuCloudPendingEmail = ""
        bambuCloudPendingTfaKey = ""
        bambuCloudNeedsWebChallenge = false
        bambuCloudError = nil
        bambuCloudUser = ""
        bambuCloudMqttConnected = false
        let removedIds = Set(bambuCloudPrinters.map(\.id))
        bambuCloudPrinters = []
        bambuAuthControl = [:]
        availablePrinters.removeAll { !$0.isLocal && removedIds.contains($0.id) }
        if let sel = selectedPrinter, sel.isBambuCloud, !demoMode {
            clearSelectedPrinter()
        }
    }

    // MARK: - Local Network (LAN) Discovery & Direct Connect (Moonraker / CC2 / CC1)

    public func scanLanPrinters() async {
        guard !scanningLan else { return }
        scanningLan = true
        defer { scanningLan = false }
        async let elegoo = LanPrinterClient.discoverAll(timeoutSeconds: 2.5)
        async let anycubic = AnycubicLan.discover(timeoutSeconds: 2.5)
        let found = await elegoo + anycubic
        let foundIds = Set(found.map(\.id))
        lanPrinters = mergeSavedLanPrinters(into: found)
        for dp in lanPrinters where foundIds.contains(dp.id) {
            let connected = dp.toConnectedPrinter()
            if let idx = availablePrinters.firstIndex(where: { $0.id == connected.id }) {
                availablePrinters[idx] = connected
            } else {
                availablePrinters.append(connected)
            }
        }
    }

    /// Pairs a new Elegoo Cloud printer using the PIN from its settings screen (or a scanned QR
    /// payload carrying `pcode` / `serialNo` / `pincode`), matching Android's `AppViewModel.pairPrinter`.
    @discardableResult
    public func pairCloudPrinter(
        pincode: String,
        pcode: String = "",
        serialNo: String = ""
    ) async throws -> CloudPrinter {
        guard let initial = PairingCode.typed(pincode: pincode, pcode: pcode, serialNo: serialNo) else {
            throw CloudClientError.message(String(localized: "Enter a valid 4–8 character PIN code."))
        }
        var resolved = initial
        if resolved.pcode.isEmpty || resolved.serialNo.isEmpty {
            let detail = try await cloudClient.pincodeDetail(resolved.pincode)
            resolved = detail.orElse(resolved)
        }
        if resolved.isComplete {
            let checked = try await cloudClient.checkPincode(resolved)
            resolved = checked.orElse(resolved)
        }
        let bound = try await cloudClient.bindPrinter(resolved)
        await refreshCloudPrinters()
        if let fresh = cloudPrinters.first(where: { $0.id == bound.id }) {
            selectPrinter(fresh.toConnectedPrinter())
            return fresh
        }
        selectPrinter(bound.toConnectedPrinter())
        return bound
    }

    @discardableResult
    public func connectMoonraker(host: String, apiKey: String = "") async throws -> ConnectedPrinter {
        let discovered = try await LanPrinterClient.probeMoonraker(rawHost: host, apiKey: apiKey)
        if let idx = lanPrinters.firstIndex(where: { $0.id == discovered.id }) {
            lanPrinters[idx] = discovered
        } else {
            lanPrinters.insert(discovered, at: 0)
        }
        let connected = discovered.toConnectedPrinter()
        selectPrinter(connected)
        if let status = await LanPrinterClient.queryMoonrakerStatus(printer: connected) {
            printStatus = applyIncomingStatus(status, applyGrace: false)
        }
        if let afc = await LanPrinterClient.queryMoonrakerAfcFilament(printer: connected) {
            filaments[connected.id] = afc
            if let ip = connected.ip { filaments[ip] = afc }
        }
        return connected
    }

    /// Direct manual LAN connect for an Elegoo Centauri Carbon 2 (MQTT 1883) or Centauri Carbon 1
    /// (SDCP WS 3030) when UDP broadcast isn't available (across subnets, VPN, or simulator).
    @discardableResult
    public func connectDirectLan(
        protocolKind: PrinterProtocol,
        rawHost: String,
        serial: String,
        accessCode: String = ""
    ) async throws -> ConnectedPrinter {
        let (host, explicitPort) = LanPrinterClient.parseHostAndPort(rawHost)
        guard !host.isEmpty else {
            throw LanPrinterError.message(String(localized: "Enter a printer IP address or hostname."))
        }
        let cleanSerial = serial.trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedSerial = cleanSerial.isEmpty ? host : cleanSerial

        switch protocolKind {
        case .moonraker:
            return try await connectMoonraker(host: rawHost, apiKey: accessCode)

        case .cc2Mqtt:
            let mqttPort = UInt16(clamping: explicitPort ?? 1883)
            let token = accessCode.trimmingCharacters(in: .whitespacesAndNewlines)
            let discovered: DiscoveredPrinter
            if cleanSerial.isEmpty {
                discovered = try await LanPrinterClient.probeCC2(host: host, mqttPort: mqttPort, accessCode: token)
            } else {
                discovered = DiscoveredPrinter(
                    id: cleanSerial,
                    ip: host,
                    port: Int(mqttPort),
                    serial: cleanSerial,
                    model: "Centauri Carbon 2",
                    name: "Centauri Carbon 2 (\(host))",
                    lanMode: true,
                    needsAccessCode: !token.isEmpty && token != CC2LanMonitor.defaultAccessCode,
                    lanProtocol: .cc2Mqtt,
                    apiKey: token
                )
            }
            let connected = discovered.toConnectedPrinter()
            if let idx = lanPrinters.firstIndex(where: { $0.id == discovered.id }) {
                lanPrinters[idx] = discovered
            } else {
                lanPrinters.insert(discovered, at: 0)
            }
            selectPrinter(connected)
            return connected

        case .cc1Sdcp:
            let wsPort = explicitPort ?? CC1LanMonitor.wsPort
            let discovered = DiscoveredPrinter(
                id: "cc1-\(resolvedSerial)",
                ip: host,
                port: wsPort,
                serial: resolvedSerial,
                model: "Centauri Carbon",
                name: "Centauri Carbon (\(host))",
                lanMode: true,
                needsAccessCode: false,
                lanProtocol: .cc1Sdcp,
                apiKey: ""
            )
            let connected = discovered.toConnectedPrinter()
            let probe = CC1LanMonitor(ip: host, serial: resolvedSerial, wsPort: wsPort)
            let ok = await probe.start()
            probe.shutdown()
            guard ok else {
                throw LanPrinterError.message(String(localized: "Couldn't connect to CC1 SDCP WebSocket on \(host):\(String(wsPort))."))
            }
            if let idx = lanPrinters.firstIndex(where: { $0.id == discovered.id }) {
                lanPrinters[idx] = discovered
            } else {
                lanPrinters.insert(discovered, at: 0)
            }
            selectPrinter(connected)
            return connected

        case .octoprint, .prusalink, .flashforge, .crealityWs, .bambuLan, .anycubicLan:
            let discovered: DiscoveredPrinter
            switch protocolKind {
            case .octoprint:
                discovered = try await OctoPrintLanMonitor.probe(rawHost: rawHost, apiKey: accessCode)
            case .prusalink:
                discovered = try await PrusaLinkLanMonitor.probe(rawHost: rawHost, credential: accessCode)
            case .flashforge:
                discovered = try await FlashForgeLanMonitor.probe(rawHost: rawHost, serial: cleanSerial, checkCode: accessCode)
            case .crealityWs:
                discovered = try await CrealityLanMonitor.probe(rawHost: rawHost)
            case .bambuLan:
                discovered = try await BambuLanMonitor.probe(rawHost: rawHost, serial: cleanSerial, accessCode: accessCode)
            case .anycubicLan:
                discovered = try await AnycubicLanMonitor.probe(rawHost: rawHost)
            default:
                throw LanPrinterError.message(String(localized: "Unsupported protocol."))
            }
            if let idx = lanPrinters.firstIndex(where: { $0.id == discovered.id }) {
                lanPrinters[idx] = discovered
            } else {
                lanPrinters.insert(discovered, at: 0)
            }
            let connected = discovered.toConnectedPrinter()
            selectPrinter(connected)
            return connected
        }
    }

    // MARK: - Upload & Start Print (All 4 Transports + Demo)

    public func sendGcodeToPrinter(
        gcodeURL: URL,
        totalLayers: Int,
        estimatedSeconds: Int?,
        slots: [PrintSlot] = [],
        bedLeveling: Bool = false,
        onStatus: (@Sendable (String) -> Void)? = nil
    ) async throws {
        guard let printer = selectedPrinter else {
            throw LanPrinterError.message(String(localized: "No printer connected."))
        }
        printNotifications.begin(justStarted: true)
        if demoMode {
            startDemoPrint(
                filename: gcodeURL.lastPathComponent,
                totalLayers: totalLayers,
                estimatedSeconds: estimatedSeconds
            )
            return
        }
        if printer.isLocal {
            switch printer.lanProtocol {
            case .moonraker:
                onStatus?(String(localized: "Uploading G-code…"))
                try await LanPrinterClient.uploadAndPrintMoonraker(
                    printer: printer,
                    gcodeURL: gcodeURL,
                    slots: slots,
                    bedLeveling: bedLeveling,
                    onStatus: onStatus
                )
                justStartedPrintUntil = Date().addingTimeInterval(30)
                remainingTimeEstimator.reset(filename: gcodeURL.lastPathComponent, estimatedSeconds: estimatedSeconds)
                printStatus = optimisticPrintStatus(file: gcodeURL.lastPathComponent, totalLayers: totalLayers, estimatedSeconds: estimatedSeconds)
                if let fresh = await LanPrinterClient.queryMoonrakerStatus(printer: printer) {
                    printStatus = applyIncomingStatus(fresh)
                }

            case .cc2Mqtt:
                let mqttPort = UInt16(clamping: printer.port == 80 ? 1883 : printer.port)
                try await LanPrinterClient.uploadAndPrintCC2(
                    printer: printer,
                    gcodeURL: gcodeURL,
                    slots: slots,
                    bedLeveling: bedLeveling,
                    httpPort: 80,
                    mqttPort: mqttPort,
                    monitor: activeLanMonitor as? CC2LanMonitor,
                    onStatus: onStatus
                )
                justStartedPrintUntil = Date().addingTimeInterval(30)
                remainingTimeEstimator.reset(filename: gcodeURL.lastPathComponent, estimatedSeconds: estimatedSeconds)
                activeLanMonitor?.resetForNewPrint(
                    filename: gcodeURL.lastPathComponent,
                    totalLayers: totalLayers,
                    estimatedSeconds: estimatedSeconds
                )
                printStatus = optimisticPrintStatus(file: gcodeURL.lastPathComponent, totalLayers: totalLayers, estimatedSeconds: estimatedSeconds)

            case .cc1Sdcp:
                let wsPort = printer.port == 80 ? CC1LanMonitor.wsPort : printer.port
                try await LanPrinterClient.uploadAndPrintCC1(
                    printer: printer,
                    gcodeURL: gcodeURL,
                    slots: slots,
                    bedLeveling: bedLeveling,
                    httpPort: 80,
                    wsPort: wsPort,
                    onStatus: onStatus
                )
                justStartedPrintUntil = Date().addingTimeInterval(30)
                remainingTimeEstimator.reset(filename: gcodeURL.lastPathComponent, estimatedSeconds: estimatedSeconds)
                activeLanMonitor?.armAutoResume()
                activeLanMonitor?.resetForNewPrint(
                    filename: gcodeURL.lastPathComponent,
                    totalLayers: totalLayers,
                    estimatedSeconds: estimatedSeconds
                )
                printStatus = optimisticPrintStatus(file: gcodeURL.lastPathComponent, totalLayers: totalLayers, estimatedSeconds: estimatedSeconds)

            case .octoprint:
                onStatus?(String(localized: "Uploading G-code to OctoPrint…"))
                try await OctoPrintLanMonitor.uploadAndPrint(printer: printer, gcodeURL: gcodeURL)
                justStartedPrintUntil = Date().addingTimeInterval(30)
                remainingTimeEstimator.reset(filename: gcodeURL.lastPathComponent, estimatedSeconds: estimatedSeconds)
                activeLanMonitor?.resetForNewPrint(filename: gcodeURL.lastPathComponent, totalLayers: totalLayers, estimatedSeconds: estimatedSeconds)
                printStatus = optimisticPrintStatus(file: gcodeURL.lastPathComponent, totalLayers: totalLayers, estimatedSeconds: estimatedSeconds)

            case .prusalink:
                onStatus?(String(localized: "Uploading G-code to PrusaLink…"))
                try await PrusaLinkLanMonitor.uploadAndPrint(printer: printer, gcodeURL: gcodeURL)
                justStartedPrintUntil = Date().addingTimeInterval(30)
                remainingTimeEstimator.reset(filename: gcodeURL.lastPathComponent, estimatedSeconds: estimatedSeconds)
                activeLanMonitor?.resetForNewPrint(filename: gcodeURL.lastPathComponent, totalLayers: totalLayers, estimatedSeconds: estimatedSeconds)
                printStatus = optimisticPrintStatus(file: gcodeURL.lastPathComponent, totalLayers: totalLayers, estimatedSeconds: estimatedSeconds)

            case .flashforge:
                onStatus?(String(localized: "Uploading G-code to FlashForge…"))
                try await FlashForgeLanMonitor.uploadAndPrint(printer: printer, gcodeURL: gcodeURL, slots: slots, bedLeveling: bedLeveling)
                justStartedPrintUntil = Date().addingTimeInterval(30)
                remainingTimeEstimator.reset(filename: gcodeURL.lastPathComponent, estimatedSeconds: estimatedSeconds)
                activeLanMonitor?.resetForNewPrint(filename: gcodeURL.lastPathComponent, totalLayers: totalLayers, estimatedSeconds: estimatedSeconds)
                printStatus = optimisticPrintStatus(file: gcodeURL.lastPathComponent, totalLayers: totalLayers, estimatedSeconds: estimatedSeconds)

            case .crealityWs:
                onStatus?(String(localized: "Uploading G-code to Creality OS…"))
                try await CrealityLanMonitor.uploadAndPrint(printer: printer, gcodeURL: gcodeURL)
                justStartedPrintUntil = Date().addingTimeInterval(30)
                remainingTimeEstimator.reset(filename: gcodeURL.lastPathComponent, estimatedSeconds: estimatedSeconds)
                activeLanMonitor?.resetForNewPrint(filename: gcodeURL.lastPathComponent, totalLayers: totalLayers, estimatedSeconds: estimatedSeconds)
                printStatus = optimisticPrintStatus(file: gcodeURL.lastPathComponent, totalLayers: totalLayers, estimatedSeconds: estimatedSeconds)

            case .bambuLan:
                onStatus?(String(localized: "Uploading G-code via FTPS to Bambu Lab…"))
                try await BambuLanMonitor.uploadAndPrint(printer: printer, gcodeURL: gcodeURL, slots: slots, bedLeveling: bedLeveling)
                justStartedPrintUntil = Date().addingTimeInterval(30)
                remainingTimeEstimator.reset(filename: gcodeURL.lastPathComponent, estimatedSeconds: estimatedSeconds)
                activeLanMonitor?.resetForNewPrint(filename: gcodeURL.lastPathComponent, totalLayers: totalLayers, estimatedSeconds: estimatedSeconds)
                printStatus = optimisticPrintStatus(file: gcodeURL.lastPathComponent, totalLayers: totalLayers, estimatedSeconds: estimatedSeconds)

            case .anycubicLan:
                onStatus?(String(localized: "Uploading G-code to Anycubic LAN…"))
                var sentOverLiveSession = false
                if let monitor = activeLanMonitor as? AnycubicLanMonitor {
                    sentOverLiveSession = try await monitor.uploadAndPrint(
                        gcodeURL: gcodeURL, slots: slots, bedLeveling: bedLeveling, onStatus: onStatus
                    )
                }
                if !sentOverLiveSession {
                    try await AnycubicLan.uploadAndPrint(printer: printer, gcodeURL: gcodeURL, slots: slots, bedLeveling: bedLeveling, onStatus: onStatus)
                }
                justStartedPrintUntil = Date().addingTimeInterval(30)
                remainingTimeEstimator.reset(filename: gcodeURL.lastPathComponent, estimatedSeconds: estimatedSeconds)
                activeLanMonitor?.resetForNewPrint(filename: gcodeURL.lastPathComponent, totalLayers: totalLayers, estimatedSeconds: estimatedSeconds)
                printStatus = optimisticPrintStatus(file: gcodeURL.lastPathComponent, totalLayers: totalLayers, estimatedSeconds: estimatedSeconds)
            }
        } else if printer.isBambuCloud {
            guard bambuCloud.isLoggedIn else {
                throw LanPrinterError.message(String(localized: "Sign in to Bambu Lab Cloud to print on \(printer.name)."))
            }
            guard printer.online else {
                throw LanPrinterError.message(String(localized: "Printer is offline — power it on and wait for it to reconnect."))
            }
            let serial = (printer.serial?.isEmpty == false ? printer.serial! : printer.id)
            _ = try await bambuCloudPrint.sendPrintJob(
                printer: printer,
                gcodeURL: gcodeURL,
                slots: slots,
                bedLeveling: bedLeveling,
                estimatedSeconds: estimatedSeconds ?? 0,
                filamentInfo: filaments[printer.id],
                onStatus: onStatus
            )
            justStartedPrintUntil = Date().addingTimeInterval(30)
            remainingTimeEstimator.reset(filename: gcodeURL.lastPathComponent, estimatedSeconds: estimatedSeconds)
            bambuCloudMqtt.resetForNewPrint(
                serial: serial,
                filename: gcodeURL.lastPathComponent,
                totalLayers: totalLayers,
                estimatedSeconds: estimatedSeconds
            )
            printStatus = optimisticPrintStatus(
                file: gcodeURL.lastPathComponent,
                totalLayers: totalLayers,
                estimatedSeconds: estimatedSeconds
            )
        } else {
            guard printer.online else {
                throw LanPrinterError.message(String(localized: "Printer is offline — power it on and wait for it to reconnect."))
            }
            guard let serial = printer.serial, !serial.isEmpty else {
                throw LanPrinterError.message(String(localized: "Printer serial number missing."))
            }
            onStatus?(String(localized: "Requesting Elegoo Cloud credentials…"))
            let cred = try await cloudClient.getAgoraCredential()
            let oss = try await cloudClient.uploadGcodeToOss(
                deviceCode: serial,
                gcodeURL: gcodeURL,
                userId: cred.userId,
                onStatus: onStatus
            )
            try await cloudRtm.sendPrintJob(
                serial: serial,
                filename: gcodeURL.lastPathComponent,
                accessUrl: oss.accessUrl,
                md5Hex: oss.md5Hex,
                bedLeveling: bedLeveling,
                slots: slots,
                onStatus: onStatus
            )
            justStartedPrintUntil = Date().addingTimeInterval(30)
            remainingTimeEstimator.reset(filename: gcodeURL.lastPathComponent, estimatedSeconds: estimatedSeconds)
            cloudMqtt.resetForNewPrint(
                deviceCode: serial,
                filename: gcodeURL.lastPathComponent,
                totalLayers: totalLayers,
                estimatedSeconds: estimatedSeconds
            )
            printStatus = optimisticPrintStatus(
                file: gcodeURL.lastPathComponent,
                totalLayers: totalLayers,
                estimatedSeconds: estimatedSeconds
            )
            if let fresh = await cloudClient.getReportStatus(deviceCode: serial) {
                let merged = cloudMqtt.seedPrintStatus(deviceCode: serial, snapshot: fresh)
                printStatus = applyIncomingStatus(merged)
            }
        }
    }

    private func optimisticPrintStatus(file: String, totalLayers: Int, estimatedSeconds: Int?) -> PrintStatus {
        var next = printStatus ?? PrintStatus()
        next.state = .printing
        next.filename = file
        next.progress = 0
        next.currentLayer = 0
        next.totalLayer = max(1, totalLayers)
        next.elapsedSec = 0
        next.remainingSec = estimatedSeconds
        next.isLeveling = false
        next.live = true
        return next
    }

    // MARK: - Demo Mode

    public func enterDemoMode() {
        stopCamera(force: true)
        stopActiveMonitor()
        remainingTimeEstimator.reset()
        let demo = ConnectedPrinter(
            id: "demo-cc2",
            name: "Centauri Carbon 2 (Demo)",
            model: "Centauri Carbon 2",
            online: true,
            isLocal: false,
            serial: "DEMO-CC2-001"
        )
        demoMode = true
        if !availablePrinters.contains(where: { $0.id == demo.id }) {
            availablePrinters.insert(demo, at: 0)
        }
        selectedPrinter = demo
        filaments[demo.id] = FilamentInfo(
            present: true,
            name: "PLA",
            colorHex: "#F5F5F5",
            remaining: 84,
            trays: [
                LoadedTray(trayId: 0, name: "PLA White", type: "PLA", colorHex: "#F5F5F5", canvasId: 0),
                LoadedTray(trayId: 1, name: "PLA Black", type: "PLA", colorHex: "#222428", canvasId: 0),
                LoadedTray(trayId: 2, name: "PLA Vermillion", type: "PLA", colorHex: "#D94F3D", canvasId: 0),
                LoadedTray(trayId: 3, name: "PLA Teal", type: "PLA", colorHex: "#2E7D74", canvasId: 0),
            ]
        )
        printStatus = PrintStatus(
            state: .idle,
            nozzleTemp: 28,
            nozzleTarget: 0,
            bedTemp: 25,
            bedTarget: 0,
            chamberTemp: 26,
            partFanSpeed: 0,
            auxFanSpeed: 0,
            lightOn: true,
            live: true
        )
    }

    public func startDemoPrint(filename: String, totalLayers: Int, estimatedSeconds: Int? = nil) {
        let layers = max(1, totalLayers)
        let totalSecs = max(60, estimatedSeconds ?? 1500)
        let progressPct = 12
        let elapsed = max(1, (totalSecs * progressPct) / 100)
        let remaining = max(60, totalSecs - elapsed)
        printStatus = PrintStatus(
            state: .printing,
            filename: filename,
            progress: progressPct,
            currentLayer: max(1, (layers * progressPct) / 100),
            totalLayer: layers,
            elapsedSec: elapsed,
            remainingSec: remaining,
            nozzleTemp: 220,
            nozzleTarget: 220,
            bedTemp: 60,
            bedTarget: 60,
            chamberTemp: 34,
            partFanSpeed: 180,
            auxFanSpeed: 102,
            lightOn: true,
            live: true
        )
    }

    // MARK: - Live Printer Status Watcher (CC2 MQTT / CC1 SDCP / Moonraker / Cloud MQTT + REST)

    public func watchSelectedPrinter() {
        guard let printer = selectedPrinter, !demoMode else {
            stopActiveMonitor()
            return
        }
        if watchingPrinterId == printer.id && watchTask != nil { return }
        stopActiveMonitor()
        watchingPrinterId = printer.id

        if printer.isLocal {
            switch printer.lanProtocol {
            case .cc2Mqtt:
                guard let ip = printer.ip, !ip.isEmpty, let serial = printer.serial, !serial.isEmpty else { return }
                let mqttPort = UInt16(clamping: printer.port == 80 ? 1883 : printer.port)
                let monitor = CC2LanMonitor(ip: ip, serial: serial, accessCode: printer.apiKey, mqttPort: mqttPort)
                monitor.onStatus = { [weak self] status in
                    Task { @MainActor [weak self] in
                        guard let self, self.selectedPrinter?.id == printer.id else { return }
                        self.printStatus = self.applyIncomingStatus(status)
                    }
                }
                monitor.onFilament = { [weak self] info in
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        self.filaments[printer.id] = info
                        self.filaments[serial] = info
                    }
                }
                activeLanMonitor = monitor
                // Keep trying while the printer is unreachable, but not with a refused access code.
                watchTask = Task { [weak self] in
                    let delays: [Double] = [3, 5, 9, 15, 30]
                    var attempt = 0
                    while !Task.isCancelled {
                        if await monitor.start() { return }
                        if Task.isCancelled { return }
                        if monitor.accessCodeRejected {
                            self?.cloudMessage = LanPrinterClient.accessCodeRejectedMessage
                            return
                        }
                        try? await Task.sleep(for: .seconds(delays[min(attempt, delays.count - 1)]))
                        attempt += 1
                    }
                }

            case .cc1Sdcp:
                guard let ip = printer.ip, !ip.isEmpty, let serial = printer.serial, !serial.isEmpty else { return }
                let wsPort = printer.port == 80 ? CC1LanMonitor.wsPort : printer.port
                let monitor = CC1LanMonitor(ip: ip, serial: serial, wsPort: wsPort)
                monitor.onStatus = { [weak self] status in
                    Task { @MainActor [weak self] in
                        guard let self, self.selectedPrinter?.id == printer.id else { return }
                        self.printStatus = self.applyIncomingStatus(status)
                    }
                }
                monitor.onFilament = { [weak self] info in
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        self.filaments[printer.id] = info
                        self.filaments[serial] = info
                    }
                }
                activeLanMonitor = monitor
                // The CC1 monitor reconnects on its own (2–30 s backoff) until it is shut down,
                // so a printer that is off when monitoring starts is picked up once it is back.
                watchTask = Task { _ = await monitor.start() }

            case .moonraker:
                watchTask = Task { [weak self] in
                    var tick = 0
                    while !Task.isCancelled {
                        guard let self, let active = self.selectedPrinter, active.id == printer.id else { break }
                        let base = self.printStatus ?? PrintStatus()
                        if let status = await LanPrinterClient.queryMoonrakerStatus(printer: active, base: base) {
                            self.printStatus = self.applyIncomingStatus(status)
                        }
                        if tick % 10 == 0,
                           let afc = await LanPrinterClient.queryMoonrakerAfcFilament(printer: active)
                        {
                            self.filaments[active.id] = afc
                            if let ip = active.ip { self.filaments[ip] = afc }
                        }
                        tick += 1
                        try? await Task.sleep(for: .seconds(2))
                    }
                }

            case .octoprint:
                guard let ip = printer.ip, !ip.isEmpty else { return }
                let monitor = OctoPrintLanMonitor(ip: ip, port: printer.port, apiKey: printer.apiKey)
                monitor.onStatus = { [weak self] status in
                    Task { @MainActor [weak self] in
                        guard let self, self.selectedPrinter?.id == printer.id else { return }
                        self.printStatus = self.applyIncomingStatus(status)
                    }
                }
                activeLanMonitor = monitor
                watchTask = Task { _ = await monitor.start() }

            case .prusalink:
                guard let ip = printer.ip, !ip.isEmpty else { return }
                let monitor = PrusaLinkLanMonitor(ip: ip, port: printer.port, credential: printer.apiKey)
                monitor.onStatus = { [weak self] status in
                    Task { @MainActor [weak self] in
                        guard let self, self.selectedPrinter?.id == printer.id else { return }
                        self.printStatus = self.applyIncomingStatus(status)
                    }
                }
                activeLanMonitor = monitor
                watchTask = Task { _ = await monitor.start() }

            case .flashforge:
                guard let ip = printer.ip, !ip.isEmpty, let serial = printer.serial, !serial.isEmpty else { return }
                let port = printer.port == 80 ? 8898 : printer.port
                let monitor = FlashForgeLanMonitor(ip: ip, port: port, serial: serial, checkCode: printer.apiKey)
                monitor.onStatus = { [weak self] status in
                    Task { @MainActor [weak self] in
                        guard let self, self.selectedPrinter?.id == printer.id else { return }
                        self.printStatus = self.applyIncomingStatus(status)
                    }
                }
                monitor.onFilament = { [weak self] info in
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        self.filaments[printer.id] = info
                        self.filaments[serial] = info
                    }
                }
                activeLanMonitor = monitor
                watchTask = Task { _ = await monitor.start() }

            case .crealityWs:
                guard let ip = printer.ip, !ip.isEmpty else { return }
                let port = printer.port == 80 ? 9999 : printer.port
                let monitor = CrealityLanMonitor(ip: ip, port: port)
                monitor.onStatus = { [weak self] status in
                    Task { @MainActor [weak self] in
                        guard let self, self.selectedPrinter?.id == printer.id else { return }
                        self.printStatus = self.applyIncomingStatus(status)
                    }
                }
                monitor.onFilament = { [weak self] info in
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        self.filaments[printer.id] = info
                        self.filaments[ip] = info
                    }
                }
                activeLanMonitor = monitor
                watchTask = Task { _ = await monitor.start() }

            case .bambuLan:
                guard let ip = printer.ip, !ip.isEmpty else { return }
                let mqttPort = UInt16(clamping: printer.port == 80 ? 8883 : printer.port)
                let serial = printer.serial ?? ""
                let monitor = BambuLanMonitor(ip: ip, serial: serial, accessCode: printer.apiKey, mqttPort: mqttPort)
                monitor.onStatus = { [weak self] status in
                    Task { @MainActor [weak self] in
                        guard let self, self.selectedPrinter?.id == printer.id else { return }
                        self.printStatus = self.applyIncomingStatus(status)
                    }
                }
                monitor.onFilament = { [weak self] info in
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        self.filaments[printer.id] = info
                        if !serial.isEmpty { self.filaments[serial] = info }
                        self.filaments[ip] = info
                    }
                }
                activeLanMonitor = monitor
                watchTask = Task { _ = await monitor.start() }

            case .anycubicLan:
                guard let ip = printer.ip, !ip.isEmpty else { return }
                let infoPort = printer.port == 80 ? 18910 : printer.port
                let monitor = AnycubicLanMonitor(ip: ip, infoPort: infoPort)
                monitor.onStatus = { [weak self] status in
                    Task { @MainActor [weak self] in
                        guard let self, self.selectedPrinter?.id == printer.id else { return }
                        self.printStatus = self.applyIncomingStatus(status)
                    }
                }
                monitor.onFilament = { [weak self] info in
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        self.filaments[printer.id] = info
                        self.filaments[ip] = info
                    }
                }
                activeLanMonitor = monitor
                watchTask = Task { _ = await monitor.start() }
            }
        } else if printer.isBambuCloud, let serial = printer.serial ?? Optional(printer.id), !serial.isEmpty {
            bambuCloudMqtt.setActiveSerial(serial)
            watchTask = Task { [weak self] in
                await self?.startBambuCloudMqttIfNeeded()
            }
        } else if let serial = printer.serial, !serial.isEmpty {
            // Cloud printer: combine live MQTT 5.0 push with periodic REST full-snapshot resync
            // so deltas never clobber totalLayer / filename / light state.
            watchTask = Task { [weak self] in
                guard let self else { return }
                await self.startCloudMqttIfNeeded()
                while !Task.isCancelled {
                    guard let active = self.selectedPrinter, active.id == printer.id else { break }
                    if let snapshot = await self.cloudClient.getReportStatus(deviceCode: serial) {
                        let merged = self.cloudMqtt.seedPrintStatus(deviceCode: serial, snapshot: snapshot)
                        self.printStatus = self.applyIncomingStatus(merged)
                    }
                    if let filament = await self.cloudClient.getFilament(deviceCode: serial) {
                        self.filaments[active.id] = filament
                    }
                    // When cloud MQTT live push is connected, back off REST snapshot resync to 10s.
                    let interval = self.cloudMqtt.connected ? 10 : 4
                    try? await Task.sleep(for: .seconds(interval))
                }
            }
        }
    }

    /// Stops live camera cleanly when the app moves to the background while remembering active surfaces.
    public func onAppBackgrounded() {
        stopCamera(force: true)
    }

    /// Re-syncs active monitor and restarts camera if any surface (`printerTab` or `printMonitor`) is visible.
    public func onAppForegrounded(cameraVisible: Bool = false) {
        if cloudClient.isLoggedIn, !demoMode {
            Task { [weak self] in await self?.refreshCloudPrinters() }
        }
        if bambuCloud.isLoggedIn, !demoMode {
            Task { [weak self] in await self?.refreshBambuPrinters() }
        }
        if selectedPrinter != nil {
            if printStatus?.live != true {
                watchingPrinterId = nil
                watchSelectedPrinter()
            }
            if cameraVisible || !cameraClaimants.isEmpty {
                recomputeActiveCameraSurface()
                startCamera()
            }
        }
    }

    public func supportsStandaloneBedLeveling() -> Bool {
        guard let printer = selectedPrinter else { return false }
        if demoMode { return true }
        return printer.isLocal && printer.lanProtocol == .moonraker
    }

    public func levelBed() {
        guard let printer = selectedPrinter else { return }
        if var s = printStatus {
            s.isLeveling = true
            printStatus = s
        }
        if demoMode {
            Task { @MainActor [weak self] in
                try? await Task.sleep(for: .seconds(5))
                guard let self, var s = self.printStatus else { return }
                s.isLeveling = false
                self.printStatus = s
            }
            return
        }
        if printer.isLocal && printer.lanProtocol == .moonraker {
            Task {
                await LanPrinterClient.levelBedMoonraker(printer: printer)
                await MainActor.run { [weak self] in
                    guard let self, var s = self.printStatus else { return }
                    s.isLeveling = false
                    self.printStatus = s
                }
            }
        }
    }

    /// Cancels a single object mid-print on Klipper/Moonraker printers with `[exclude_object]`.
    public func excludePrintObject(_ name: String) {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, let printer = selectedPrinter else { return }
        if var status = printStatus {
            status.excludedObjects.insert(trimmed)
            printStatus = status
        }
        if demoMode { return }
        if printer.isLocal && printer.lanProtocol == .moonraker {
            Task {
                await LanPrinterClient.excludeMoonrakerObject(printer: printer, name: trimmed)
            }
        } else if printer.isLocal, let monitor = activeLanMonitor {
            monitor.excludeObject(trimmed)
        }
    }

    // MARK: - Live Camera Lifecycle (LAN MJPEG + Cloud Agora RTC/RTM)

    /// Claims ownership of the shared camera view for `surface` and ensures the stream is running.
    /// `printMonitor` takes priority over `printerTab` so an inactive Printer tab never steals `cameraRtcView`.
    public func claimCamera(_ surface: CameraSurface) {
        cameraClaimants.insert(surface)
        recomputeActiveCameraSurface()
        startCamera()
    }

    /// Releases `surface`'s claim on the shared camera view; stops the stream only when no surface remains.
    public func releaseCamera(_ surface: CameraSurface) {
        // Presenting `.fullScreenCover` fires `.onDisappear` on the presenting view in UIKit/SwiftUI.
        // Keep the claim alive while this surface owns fullscreen so closing fullscreen restores it directly.
        if cameraFullscreenOwner == surface {
            return
        }
        cameraClaimants.remove(surface)
        recomputeActiveCameraSurface()
        if cameraClaimants.isEmpty {
            stopCamera()
        }
    }

    private func recomputeActiveCameraSurface() {
        let next: CameraSurface?
        if cameraFullscreenOwner != nil {
            next = nil
        } else if cameraClaimants.contains(.printMonitor) {
            next = .printMonitor
        } else if cameraClaimants.contains(.printerTab) {
            next = .printerTab
        } else {
            next = nil
        }
        if activeCameraSurface != next {
            activeCameraSurface = next
        }
    }

    public func startCamera(force: Bool = false) {
        guard let printer = selectedPrinter, !demoMode else { return }
        if !force && printStatus?.cameraConnected == false { return }
        if !force && (cameraTask != nil || (cameraOn && (cameraFrameData != nil || cameraRtcView != nil))) {
            return
        }

        cameraTask?.cancel()
        cameraTask = nil
        cameraHeartbeatTask?.cancel()
        cameraHeartbeatTask = nil
        cameraGen += 1
        let gen = cameraGen
        cameraError = nil
        cameraFrameData = nil
        cameraRtcView = nil
        cameraVideoReady = false
        cameraOn = true

        if printer.isLocal {
            guard let ip = printer.ip, !ip.isEmpty else {
                cameraOn = false
                cameraError = String(localized: "Printer IP address is missing.")
                return
            }
            let monitor = activeLanMonitor
            cameraTask = Task { [weak self] in
                guard let self else { return }
                defer {
                    if self.cameraGen == gen {
                        self.cameraTask = nil
                    }
                }
                switch printer.lanProtocol {
                case .moonraker:
                    await self.runMoonrakerCameraLoop(printer: printer, gen: gen)
                    return
                case .cc2Mqtt:
                    monitor?.setCamera(enable: true)
                    let streamURL = monitor?.cameraStreamURL ?? "http://\(ip):8080/?action=stream"
                    if monitor?.cameraNeedsArm == true {
                        try? await Task.sleep(for: .milliseconds(monitor?.cameraWarmupMs ?? 2500))
                    }
                    await self.runSingleLanStream(url: streamURL, apiKey: "", gen: gen)
                    return
                case .cc1Sdcp:
                    let streamURL = monitor?.cameraStreamURL ?? "http://\(ip):3031/video"
                    await self.runSingleLanStream(url: streamURL, apiKey: "", gen: gen)
                    return
                case .prusalink:
                    let snapURL = monitor?.cameraSnapshotURL ?? "http://\(ip)/api/v1/cameras/snap"
                    await self.runSingleLanSnapshot(
                        url: snapURL,
                        apiKey: monitor?.cameraApiKey ?? printer.apiKey,
                        digestCredentials: monitor?.cameraDigestCredentials,
                        gen: gen
                    )
                    return
                case .anycubicLan:
                    guard let anycubic = monitor as? AnycubicLanMonitor else {
                        self.cameraOn = false
                        self.cameraError = String(localized: "Printer is not connected yet.")
                        return
                    }
                    anycubic.setCamera(enable: true)
                    guard let streamURL = await anycubic.awaitCameraURL(timeout: 8) else {
                        if !Task.isCancelled && self.cameraGen == gen {
                            self.cameraOn = false
                            self.cameraError = anycubic.lastError ?? String(localized: "The printer did not announce a camera stream.")
                        }
                        return
                    }
                    await self.runSingleLanStream(url: streamURL, apiKey: "", gen: gen)
                    return
                case .octoprint, .flashforge, .crealityWs, .bambuLan:
                    let streamURL = monitor?.cameraStreamURL ?? (printer.lanProtocol == .bambuLan ? "bambu6000://\(ip):6000" : "http://\(ip):8080/?action=stream")
                    let key = monitor?.cameraApiKey ?? printer.apiKey
                    await self.runSingleLanStream(url: streamURL, apiKey: key, gen: gen)
                    return
                }
            }
        } else if printer.isBambuCloud {
            cameraOn = false
            cameraError = String(localized: "Live camera is not supported over Bambu Cloud. Use LAN Developer Mode for camera streaming.")
        } else {
            startCloudCamera(printer: printer, gen: gen)
        }
    }

    private func runSingleLanSnapshot(
        url snapURL: String,
        apiKey: String,
        digestCredentials: (user: String, pass: String)?,
        gen: Int
    ) async {
        guard !Task.isCancelled, cameraGen == gen, cameraOn else { return }
        activeCameraURL = snapURL
        do {
            for try await jpeg in CameraStreamClient.snapshotFrames(
                from: snapURL,
                intervalMs: 1000,
                apiKey: apiKey,
                digestCredentials: digestCredentials
            ) {
                if Task.isCancelled || cameraGen != gen { break }
                cameraFrameData = jpeg
                cameraError = nil
            }
            if !Task.isCancelled && cameraGen == gen && cameraFrameData == nil {
                cameraOn = false
                cameraError = String(localized: "Camera snapshot closed before delivering a frame.")
            }
        } catch {
            if !Task.isCancelled && cameraGen == gen {
                cameraOn = false
                cameraError = error.localizedDescription
            }
        }
    }

    private func runSingleLanStream(url streamURL: String, apiKey: String, gen: Int) async {
        guard !Task.isCancelled, cameraGen == gen, cameraOn else { return }
        activeCameraURL = streamURL
        do {
            for try await jpeg in CameraStreamClient.frames(from: streamURL, apiKey: apiKey) {
                if Task.isCancelled || cameraGen != gen { break }
                cameraFrameData = jpeg
                cameraError = nil
            }
            if !Task.isCancelled && cameraGen == gen && cameraFrameData == nil {
                cameraOn = false
                cameraError = String(localized: "Camera stream closed before delivering a frame.")
            }
        } catch {
            if !Task.isCancelled && cameraGen == gen {
                cameraOn = false
                cameraError = error.localizedDescription
            }
        }
    }

    private func startSnapmakerWakeHeartbeatIfNeeded(printer: ConnectedPrinter, gen: Int) {
        guard cameraHeartbeatTask == nil else { return }
        cameraHeartbeatTask = Task { [weak self] in
            guard let self else { return }
            let supported = await LanPrinterClient.wakeSnapmakerCamera(printer: printer)
            if !supported { return }
            while !Task.isCancelled && self.cameraGen == gen && self.cameraOn {
                try? await Task.sleep(for: .seconds(8))
                if Task.isCancelled || self.cameraGen != gen || !self.cameraOn { break }
                _ = await LanPrinterClient.wakeSnapmakerCamera(printer: printer)
            }
        }
    }

    private func runMoonrakerCameraLoop(printer: ConnectedPrinter, gen: Int) async {
        let plan = await LanPrinterClient.resolveMoonrakerCameraPlan(printer: printer)
        guard !Task.isCancelled, cameraGen == gen, cameraOn else { return }

        var targets: [(url: String, isSnapshot: Bool)] = []
        var seen = Set<String>()
        for u in plan.streamURLs where seen.insert(u).inserted {
            targets.append((u, LanPrinterClient.isSnapshotLikeCameraURL(u)))
        }
        for u in plan.snapshotURLs where seen.insert(u).inserted {
            targets.append((u, true))
        }
        if targets.isEmpty, let ip = printer.ip, !ip.isEmpty {
            targets.append(("http://\(ip):8080/stream", false))
        }

        if plan.needsSnapmakerWake {
            startSnapmakerWakeHeartbeatIfNeeded(printer: printer, gen: gen)
        }

        var lastError: String = String(localized: "Couldn't load camera stream.")
        var snapmakerMonitorWarmupRetries = 0
        var targetIndex = 0
        var pass = 0

        while !Task.isCancelled && cameraGen == gen && cameraOn && pass < 2 {
            guard targetIndex < targets.count else {
                pass += 1
                if pass >= 2 { break }
                targetIndex = 0
                try? await Task.sleep(for: .seconds(2))
                continue
            }
            let target = targets[targetIndex]
            activeCameraURL = target.url
            if LanPrinterClient.isSnapmakerMonitorURL(target.url) {
                startSnapmakerWakeHeartbeatIfNeeded(printer: printer, gen: gen)
            }

            var attemptFrames = 0
            var attemptError: Error? = nil
            do {
                let stream: AsyncThrowingStream<Data, Error> = target.isSnapshot
                    ? CameraStreamClient.snapshotFrames(
                        from: target.url,
                        intervalMs: LanPrinterClient.isSnapmakerMonitorURL(target.url) ? 1000 : 500,
                        apiKey: printer.apiKey,
                        onStaleFrame: {
                            Task.detached(priority: .utility) {
                                _ = await LanPrinterClient.wakeSnapmakerCamera(printer: printer)
                            }
                        }
                    )
                    : CameraStreamClient.frames(from: target.url, apiKey: printer.apiKey)
                for try await jpeg in stream {
                    if Task.isCancelled || cameraGen != gen { break }
                    attemptFrames += 1
                    cameraFrameData = jpeg
                    cameraError = nil
                }
            } catch {
                attemptError = error
                lastError = error.localizedDescription
            }

            if Task.isCancelled || cameraGen != gen || !cameraOn { return }

            if attemptFrames > 0 {
                // Working target dropped mid-stream; retry the same target briefly.
                try? await Task.sleep(for: .seconds(2))
                continue
            }

            if target.isSnapshot,
               LanPrinterClient.isSnapmakerMonitorURL(target.url),
               case .httpError(let code, _) = (attemptError as? CameraStreamError),
               code == 404,
               snapmakerMonitorWarmupRetries < 2
            {
                snapmakerMonitorWarmupRetries += 1
                try? await Task.sleep(for: .milliseconds(1200))
                continue
            }

            targetIndex += 1
        }

        if !Task.isCancelled && cameraGen == gen && cameraOn {
            cameraHeartbeatTask?.cancel()
            cameraHeartbeatTask = nil
            cameraOn = false
            cameraError = lastError
        }
    }

    /// Cloud camera: Agora RTC audience stream + RTM method 1054 start / 30 s heartbeat / stop
    /// (`AppViewModel.kt:1993 startCloudCamera`).
    private func startCloudCamera(printer: ConnectedPrinter, gen: Int) {
        let serial = (printer.serial?.isEmpty == false ? printer.serial! : printer.id)
        guard !serial.isEmpty else {
            cameraOn = false
            cameraError = String(localized: "Cloud printer serial is missing.")
            return
        }
        let appId = BuildSecrets.shared.agoraAppId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !appId.isEmpty else {
            cameraOn = false
            cameraError = String(localized: "Agora App ID is not configured in this build.")
            return
        }
        activeCameraURL = "agora://\(serial)"

        cameraTask = Task { [weak self] in
            guard let self else { return }
            defer {
                if self.cameraGen == gen {
                    self.cameraTask = nil
                }
            }
            let cred: AgoraCredential
            do {
                cred = try await self.cloudClient.getAgoraCredential()
            } catch {
                guard !Task.isCancelled, self.cameraGen == gen, self.cameraOn else { return }
                self.cameraOn = false
                self.cameraError = String(localized: "Couldn't get cloud camera credentials — \(error.localizedDescription)")
                return
            }
            guard !Task.isCancelled, self.cameraGen == gen, self.cameraOn else { return }
            guard let rtcToken = cred.rtcToken, !rtcToken.isEmpty, let rtcUid = cred.rtcUserId else {
                self.cameraOn = false
                self.cameraError = String(localized: "Cloud camera credentials are missing RTC access — try again.")
                return
            }

            // Matrix RtcHelper (CC2): device-rpc/direct prepare → RTM connect → RTC join →
            // RTM method 1054 {action:"start"} → 30 s {action:"heartbeat"} loop.
            do {
                try await self.cloudClient.deviceRpcPrepare(serial: serial)
            } catch {
                print("CloudRtc: device-rpc prepare warning: \(error.localizedDescription)")
            }
            guard !Task.isCancelled, self.cameraGen == gen, self.cameraOn else { return }

            // Connect RTM before starting RTC so publishRaw doesn't recreate RTM over shared aosl.
            await self.cloudRtm.ensureConnected(cred: cred)
            guard !Task.isCancelled, self.cameraGen == gen, self.cameraOn else { return }

            let hostView = UIView()
            hostView.backgroundColor = .black
            hostView.clipsToBounds = true
            self.cameraVideoReady = false
            self.cameraRtcView = hostView
            self.cloudCameraRtcUid = rtcUid
            self.cloudCameraSerial = serial

            let started = await self.cloudRtc.start(
                appId: appId,
                token: rtcToken,
                channel: serial,
                uid: rtcUid,
                view: hostView,
                onFirstFrame: { [weak self] in
                    Task { @MainActor [weak self] in
                        guard let self, self.cameraGen == gen, self.cameraOn else { return }
                        self.cameraVideoReady = true
                        self.cameraError = nil
                    }
                },
                onError: { [weak self] msg in
                    Task { @MainActor [weak self] in
                        guard let self, self.cameraGen == gen else { return }
                        self.stopCamera(force: true)
                        self.cameraError = msg
                    }
                }
            )
            guard started, !Task.isCancelled, self.cameraGen == gen, self.cameraOn else {
                self.cloudRtc.stop()
                if self.cameraGen == gen {
                    self.cameraRtcView = nil
                    self.cameraVideoReady = false
                    self.cameraOn = false
                    if self.cameraError == nil {
                        self.cameraError = String(localized: "Couldn't start cloud camera — try again.")
                    }
                }
                return
            }

            let startPayload = Self.encodeJSON(["action": "start", "client_rtc_uid": rtcUid])
            let pubRes = await self.cloudRtm.publishRaw(serial: serial, payloadJSON: startPayload)
            if case .failure(let err) = pubRes {
                print("CloudRtc: start publish warning: \(err.localizedDescription)")
            }
            guard !Task.isCancelled, self.cameraGen == gen, self.cameraOn else {
                self.cloudRtc.stop()
                let stopPayload = Self.encodeJSON(["action": "stop", "client_rtc_uid": rtcUid])
                let rtm = self.cloudRtm
                Task { _ = await rtm.publishRaw(serial: serial, payloadJSON: stopPayload) }
                return
            }

            self.cameraHeartbeatTask?.cancel()
            self.cameraHeartbeatTask = Task { [weak self] in
                let hbPayload = Self.encodeJSON(["action": "heartbeat", "client_rtc_uid": rtcUid])
                while !Task.isCancelled {
                    try? await Task.sleep(for: .seconds(30))
                    guard let self, !Task.isCancelled, self.cameraGen == gen, self.cameraOn else { break }
                    _ = await self.cloudRtm.publishRaw(serial: serial, payloadJSON: hbPayload)
                }
            }
        }
    }

    public func stopCamera(force: Bool = false) {
        if !force && cameraFullscreen { return }
        if force && cameraFullscreenOwner != nil {
            cameraFullscreenOwner = nil
        }
        cameraGen += 1
        cameraTask?.cancel()
        cameraTask = nil
        cameraHeartbeatTask?.cancel()
        cameraHeartbeatTask = nil
        let wasCloudSerial = cloudCameraSerial
        let wasCloudUid = cloudCameraRtcUid
        cloudCameraSerial = nil
        cloudCameraRtcUid = nil

        if let monitor = activeLanMonitor, monitor.cameraNeedsArm {
            monitor.setCamera(enable: false)
        }
        if cameraRtcView != nil || wasCloudSerial != nil {
            cloudRtc.stop()
            if let serial = wasCloudSerial {
                var stopMap: [String: Any] = ["action": "stop"]
                if let uid = wasCloudUid { stopMap["client_rtc_uid"] = uid }
                let stopPayload = Self.encodeJSON(stopMap)
                let rtm = cloudRtm
                Task {
                    _ = await rtm.publishRaw(serial: serial, payloadJSON: stopPayload)
                }
            }
        }
        cameraFrameData = nil
        cameraRtcView = nil
        cameraVideoReady = false
        cameraOn = false
        recomputeActiveCameraSurface()
    }

    public func openCameraFull(from surface: CameraSurface? = nil) {
        let owner = surface ?? activeCameraSurface ?? (cameraClaimants.contains(.printMonitor) ? .printMonitor : .printerTab)
        cameraClaimants.insert(owner)
        cameraFullscreenOwner = owner
        recomputeActiveCameraSurface()
    }

    public func closeCameraFull() {
        guard cameraFullscreenOwner != nil else { return }
        cameraFullscreenOwner = nil
        recomputeActiveCameraSurface()
        if cameraClaimants.isEmpty {
            stopCamera()
        }
    }

    public func refreshPhotoCount() {
        capturedPhotoCount = Self.countSavedPhotos()
    }

    @discardableResult
    public func captureCameraSnapshot(onSaved: (@MainActor (URL?) -> Void)? = nil) -> URL? {
        let dir = Self.photosDirectory()
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let stamp = ISO8601DateFormatter().string(from: Date()).replacingOccurrences(of: ":", with: "-")
        let dest = dir.appendingPathComponent("camera_\(stamp).jpg")

        if let data = cameraFrameData {
            do {
                try data.write(to: dest, options: .atomic)
                capturedPhotoCount = Self.countSavedPhotos()
                onSaved?(dest)
                return dest
            } catch {
                onSaved?(nil)
                return nil
            }
        }

        if cameraRtcView != nil && cameraVideoReady {
            let started = cloudRtc.captureSnapshot(to: dest) { [weak self] ok in
                Task { @MainActor [weak self] in
                    guard let self else { return }
                    if ok {
                        self.capturedPhotoCount = Self.countSavedPhotos()
                        onSaved?(dest)
                    } else {
                        onSaved?(nil)
                    }
                }
            }
            if started {
                return dest
            }
        }

        onSaved?(nil)
        return nil
    }

    private static func photosDirectory() -> URL {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return docs.appendingPathComponent("PrinterPhotos", isDirectory: true)
    }

    private static func countSavedPhotos() -> Int {
        let items = try? FileManager.default.contentsOfDirectory(atPath: photosDirectory().path)
        return items?.filter { $0.hasSuffix(".jpg") || $0.hasSuffix(".jpeg") || $0.hasSuffix(".png") }.count ?? 0
    }

    // MARK: - Filament lookup

    public func filament(for printer: ConnectedPrinter) -> FilamentInfo? {
        if let info = filaments[printer.id] { return info }
        if let serial = printer.serial, let info = filaments[serial] { return info }
        if let ip = printer.ip, let info = filaments[ip] { return info }
        if let serial = printer.serial, let info = cloudMqtt.filament(for: serial) { return info }
        // Fallback to any manually saved LAN filament choice.
        let keyPrefix = "slicepilot.lan_filament.\(printer.id)"
        if let mat = UserDefaults.standard.string(forKey: "\(keyPrefix).mat"), !mat.isEmpty {
            let hex = UserDefaults.standard.string(forKey: "\(keyPrefix).hex") ?? "#FFFFFF"
            let tray = UserDefaults.standard.integer(forKey: "\(keyPrefix).tray")
            return FilamentInfo(
                present: true,
                name: mat,
                colorHex: hex,
                trays: [LoadedTray(trayId: tray, name: mat, type: mat, colorHex: hex, canvasId: 0)]
            )
        }
        return nil
    }

    /// Manually sets the loaded filament material, colour, and spool slot for a LAN printer
    /// (`ConnectSheet.kt: setLanPrinterFilament`) and persists it in `UserDefaults`.
    public func setLanPrinterFilament(material: String, colorHex: String, trayId: Int) {
        guard let printer = selectedPrinter else { return }
        let cleanMat = material.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? "PLA"
            : material.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanHex = colorHex.hasPrefix("#") ? colorHex : "#\(colorHex)"
        var updatedTrays = filament(for: printer)?.trays ?? []
        let replacement = LoadedTray(trayId: trayId, name: cleanMat, type: cleanMat, colorHex: cleanHex, canvasId: 0)
        if let idx = updatedTrays.firstIndex(where: { $0.trayId == trayId }) {
            updatedTrays[idx] = replacement
        } else {
            updatedTrays.append(replacement)
            updatedTrays.sort { $0.trayId < $1.trayId }
        }
        let info = FilamentInfo(
            present: true,
            name: cleanMat,
            colorHex: cleanHex,
            trays: updatedTrays
        )
        filaments[printer.id] = info
        if let serial = printer.serial, !serial.isEmpty { filaments[serial] = info }
        if let ip = printer.ip, !ip.isEmpty { filaments[ip] = info }

        let keyPrefix = "slicepilot.lan_filament.\(printer.id)"
        UserDefaults.standard.set(cleanMat, forKey: "\(keyPrefix).mat")
        UserDefaults.standard.set(cleanHex, forKey: "\(keyPrefix).hex")
        UserDefaults.standard.set(trayId, forKey: "\(keyPrefix).tray")
    }

    // MARK: - Control surface

    public func pausePrint() { control(job: .pause) }
    public func resumePrint() { control(job: .resume) }
    public func stopPrintJob() { control(job: .stop) }

    private enum JobCommand {
        case pause, resume, stop
        var method: Int {
            switch self {
            case .pause: 1021
            case .stop: 1022
            case .resume: 1023
            }
        }
    }

    private func control(job command: JobCommand) {
        guard let printer = selectedPrinter else { return }
        if demoMode {
            switch command {
            case .pause: printStatus?.state = .paused
            case .resume: printStatus?.state = .printing
            case .stop: printStatus?.state = .stopped
            }
            return
        }
        if printer.isLocal {
            if let monitor = activeLanMonitor {
                switch command {
                case .pause: monitor.pausePrint()
                case .resume: monitor.resumePrint()
                case .stop: monitor.stopPrint()
                }
                return
            }
            if printer.lanProtocol == .moonraker {
                switch command {
                case .pause:
                    printStatus?.state = .pausing
                    Task { await LanPrinterClient.sendMoonrakerJobCommand(printer: printer, action: "pause") }
                case .resume:
                    printStatus?.state = .resuming
                    Task { await LanPrinterClient.sendMoonrakerJobCommand(printer: printer, action: "resume") }
                case .stop:
                    printStatus?.state = .stopping
                    Task { await LanPrinterClient.sendMoonrakerJobCommand(printer: printer, action: "cancel") }
                }
                return
            }
        }
        if !printer.isLocal, !demoMode {
            let serial = (printer.serial?.isEmpty == false ? printer.serial! : printer.id)
            if !serial.isEmpty {
                switch command {
                case .pause: printStatus?.state = .pausing
                case .resume: printStatus?.state = .resuming
                case .stop: printStatus?.state = .stopping
                }
                if printer.isBambuCloud {
                    switch command {
                    case .pause: bambuCloudMqtt.pausePrint(serial: serial)
                    case .resume: bambuCloudMqtt.resumePrint(serial: serial)
                    case .stop: bambuCloudMqtt.stopPrint(serial: serial)
                    }
                    return
                }
                let rtm = cloudRtm
                let method = command.method
                Task {
                    let res = await rtm.control(serial: serial, method: method)
                    if case .failure(let err) = res {
                        print("CloudRtm: job control(\(method)) failed: \(err.localizedDescription)")
                    }
                }
                return
            }
        }
        logUnported(command == .pause ? "print_paused" : command == .resume ? "print_resumed" : "print_stopped", method: command.method)
    }

    public func setNozzleTarget(_ tempC: Int) { setTemperature(extruder: tempC, bed: nil) }
    public func setBedTarget(_ tempC: Int) { setTemperature(extruder: nil, bed: tempC) }

    public func setTemperature(extruder: Int?, bed: Int?) {
        guard let printer = selectedPrinter else { return }
        if var status = printStatus {
            if let extruder { status.nozzleTarget = Float(extruder) }
            if let bed { status.bedTarget = Float(bed) }
            printStatus = status
        }
        if printer.isLocal {
            if let monitor = activeLanMonitor {
                monitor.setTemperature(extruder: extruder, bed: bed)
                return
            }
            if printer.lanProtocol == .moonraker {
                var cmds: [String] = []
                if let extruder { cmds.append("M104 S\(max(0, extruder))") }
                if let bed { cmds.append("M140 S\(max(0, bed))") }
                if !cmds.isEmpty {
                    let script = cmds.joined(separator: "\n")
                    Task { await LanPrinterClient.sendMoonrakerGcode(printer: printer, script: script) }
                }
                return
            }
        }
        if !demoMode {
            let serial = (printer.serial?.isEmpty == false ? printer.serial! : printer.id)
            if !serial.isEmpty {
                if printer.isBambuCloud {
                    bambuCloudMqtt.setTemperature(serial: serial, extruder: extruder, bed: bed)
                    return
                }
                var params: [String: Any] = [:]
                if let extruder { params["extruder"] = extruder }
                if let bed { params["heater_bed"] = bed }
                let payload = Self.encodeJSON(params)
                let rtm = cloudRtm
                Task {
                    let res = await rtm.control(serial: serial, method: 1028, paramsJSON: payload)
                    if case .failure(let err) = res {
                        print("CloudRtm: setTemperature failed: \(err.localizedDescription)")
                    }
                }
            }
        }
    }

    public func setFanSpeed(_ percent: Int) { setFan(kind: "fan", percent: percent) }
    public func setAuxFanSpeed(_ percent: Int) { setFan(kind: "aux_fan", percent: percent) }

    public func speedModePresets() -> [(name: String, percent: Int)] {
        if selectedPrinter?.isBambuCloud == true {
            return [("Silent", 50), ("Standard", 100), ("Sport", 124), ("Ludicrous", 166)]
        }
        guard selectedPrinter?.isLocal == true, let proto = selectedPrinter?.lanProtocol else {
            return [("Silent", 50), ("Balanced", 100), ("Sport", 150), ("Ludicrous", 200)]
        }
        switch proto {
        case .cc1Sdcp:
            return [("Silent", 50), ("Balanced", 100), ("Sport", 130), ("Ludicrous", 160)]
        case .bambuLan:
            return [("Silent", 50), ("Standard", 100), ("Sport", 124), ("Ludicrous", 166)]
        case .anycubicLan:
            return [("Silent", 50), ("Standard", 100), ("Sport", 150)]
        default:
            return [("Silent", 50), ("Balanced", 100), ("Sport", 150), ("Ludicrous", 200)]
        }
    }

    public func customSpeedPercentRange() -> ClosedRange<Int>? {
        guard let printer = selectedPrinter else { return nil }
        if demoMode { return 50...200 }
        guard printer.isLocal else { return nil }
        switch printer.lanProtocol {
        case .moonraker, .octoprint: return 10...300
        case .cc1Sdcp: return 50...160
        case .crealityWs, .flashforge: return 50...200
        case .cc2Mqtt, .bambuLan, .anycubicLan, .prusalink: return nil
        }
    }

    public func setPrintSpeedMode(_ mode: Int) {
        guard let printer = selectedPrinter else { return }
        let presets = speedModePresets()
        let clamped = min(presets.count - 1, max(0, mode))
        let pct = presets[clamped].percent
        let optimisticPct: Int? = customSpeedPercentRange() != nil ? pct : nil
        pendingSpeed = (clamped, optimisticPct, ContinuousClock.now + .seconds(12))
        if var status = printStatus {
            status.speedMode = clamped
            status.reportedSpeedPercent = optimisticPct
            status.speedModeReported = false
            printStatus = status
        }
        if demoMode { return }
        if printer.isLocal {
            if let monitor = activeLanMonitor {
                monitor.setPrintSpeed(mode: clamped, percent: nil)
                return
            }
            if printer.lanProtocol == .moonraker {
                Task { await LanPrinterClient.sendMoonrakerGcode(printer: printer, script: "M220 S\(pct)") }
                return
            }
        } else {
            let serial = (printer.serial?.isEmpty == false ? printer.serial! : printer.id)
            if !serial.isEmpty {
                if printer.isBambuCloud {
                    bambuCloudMqtt.setPrintSpeed(serial: serial, mode: clamped)
                    return
                }
                cloudMqtt.applyOptimisticSpeedMode(deviceCode: serial, mode: clamped)
                let payload = Self.encodeJSON(["mode": clamped])
                let rtm = cloudRtm
                speedCommandTask?.cancel()
                speedCommandTask = Task { [weak self] in
                    let res = await rtm.control(serial: serial, method: 1031, paramsJSON: payload)
                    if case .failure(let err) = res {
                        await MainActor.run {
                            if self?.pendingSpeed?.mode == clamped {
                                self?.pendingSpeed = nil
                            }
                        }
                        print("CloudRtm: setPrintSpeedMode failed: \(err.localizedDescription)")
                        return
                    }
                    try? await Task.sleep(for: .seconds(2))
                    guard let self, !Task.isCancelled else { return }
                    let stillPending = await MainActor.run { self.pendingSpeed?.mode == clamped }
                    guard stillPending else { return }
                    if let refreshed = await self.cloudClient.getReportStatus(deviceCode: serial),
                       refreshed.speedModeReported,
                       refreshed.speedMode == clamped
                    {
                        let merged = self.cloudMqtt.seedPrintStatus(deviceCode: serial, snapshot: refreshed)
                        await MainActor.run {
                            guard self.selectedPrinter?.id == printer.id else { return }
                            self.printStatus = self.applyIncomingStatus(merged)
                        }
                    }
                }
            }
        }
    }

    public func setPrintSpeedPercent(_ percent: Int) {
        guard let printer = selectedPrinter, let range = customSpeedPercentRange() else { return }
        let clamped = min(range.upperBound, max(range.lowerBound, percent))
        let mappedMode: Int
        if printer.lanProtocol == .cc1Sdcp {
            if clamped <= 75 { mappedMode = 0 }
            else if clamped <= 115 { mappedMode = 1 }
            else if clamped <= 145 { mappedMode = 2 }
            else { mappedMode = 3 }
        } else {
            if clamped <= 75 { mappedMode = 0 }
            else if clamped <= 125 { mappedMode = 1 }
            else if clamped <= 175 { mappedMode = 2 }
            else { mappedMode = 3 }
        }
        pendingSpeed = (mappedMode, clamped, ContinuousClock.now + .seconds(12))
        if var status = printStatus {
            status.speedMode = mappedMode
            status.reportedSpeedPercent = clamped
            status.speedModeReported = false
            printStatus = status
        }
        if demoMode { return }
        if printer.isLocal {
            if let monitor = activeLanMonitor {
                monitor.setPrintSpeed(mode: mappedMode, percent: clamped)
                return
            }
            if printer.lanProtocol == .moonraker {
                Task { await LanPrinterClient.sendMoonrakerGcode(printer: printer, script: "M220 S\(clamped)") }
            }
        }
    }

    public func setFan(kind: String, percent: Int) {
        guard let printer = selectedPrinter else { return }
        let clamped = min(max(percent, 0), 100)
        let speed = clamped * 255 / 100
        if var status = printStatus {
            if kind == "aux_fan" { status.auxFanSpeed = speed } else { status.partFanSpeed = speed }
            printStatus = status
        }
        if printer.isLocal {
            if let monitor = activeLanMonitor {
                monitor.setFanSpeed(target: kind, speed: speed)
                return
            }
            if printer.lanProtocol == .moonraker {
                let script: String
                if kind == "aux_fan" {
                    let frac = String(format: "%.2f", locale: Locale(identifier: "en_US_POSIX"), Double(clamped) / 100.0)
                    script = "SET_FAN_SPEED FAN=aux_fan SPEED=\(frac)"
                } else {
                    script = "M106 S\(speed)"
                }
                Task { await LanPrinterClient.sendMoonrakerGcode(printer: printer, script: script) }
                return
            }
        }
        if !demoMode {
            let serial = (printer.serial?.isEmpty == false ? printer.serial! : printer.id)
            if !serial.isEmpty {
                if printer.isBambuCloud {
                    bambuCloudMqtt.setFanSpeed(serial: serial, target: kind, speed: speed)
                    return
                }
                let payload = Self.encodeJSON([kind: speed])
                let rtm = cloudRtm
                Task {
                    let res = await rtm.control(serial: serial, method: 1030, paramsJSON: payload)
                    if case .failure(let err) = res {
                        print("CloudRtm: setFan failed: \(err.localizedDescription)")
                    }
                }
            }
        }
    }

    public func setCaseLight(_ on: Bool) {
        guard let printer = selectedPrinter else { return }
        pendingLight = (on, ContinuousClock.now + .seconds(12))
        if var status = printStatus {
            status.lightOn = on
            printStatus = status
        }
        if printer.isLocal {
            if let monitor = activeLanMonitor {
                monitor.setLight(on: on)
                return
            }
            if printer.lanProtocol == .moonraker {
                let v = on ? 1 : 0
                Task { await LanPrinterClient.sendMoonrakerGcode(printer: printer, script: "SET_LED LED=case WHITE=\(v)") }
                return
            }
        }
        if !demoMode {
            let serial = (printer.serial?.isEmpty == false ? printer.serial! : printer.id)
            if !serial.isEmpty {
                if printer.isBambuCloud {
                    bambuCloudMqtt.setLight(serial: serial, on: on)
                    return
                }
                let payload = Self.encodeJSON([
                    "power": on ? 1 : 0,
                    "brightness": on ? 255 : 0,
                ])
                let rtm = cloudRtm
                Task {
                    let res = await rtm.control(serial: serial, method: 1029, paramsJSON: payload)
                    if case .failure(let err) = res {
                        print("CloudRtm: setCaseLight failed: \(err.localizedDescription)")
                    }
                }
            }
        }
    }

    private static func encodeJSON(_ dict: [String: Any]) -> String {
        guard let data = try? JSONSerialization.data(withJSONObject: dict),
              let text = String(data: data, encoding: .utf8)
        else { return "{}" }
        return text
    }

    private func applyIncomingStatus(_ incoming: PrintStatus, applyGrace: Bool = true) -> PrintStatus {
        let afterLightAndGrace = applyGrace
            ? applyGraceAndLightHold(prev: printStatus, incoming: incoming)
            : applyLightHold(prev: printStatus, incoming: incoming)
        let held = applySpeedHold(prev: printStatus, incoming: afterLightAndGrace)
        return remainingTimeEstimator.smooth(held)
    }

    private func applyGraceAndLightHold(prev: PrintStatus?, incoming: PrintStatus) -> PrintStatus {
        var result = applyLightHold(prev: prev, incoming: incoming)
        // Guard against stale previous-job COMPLETED/STOPPED/ERROR/IDLE snapshots arriving right after starting a new print.
        if let until = justStartedPrintUntil {
            if Date() < until && (result.state == .completed || result.state == .stopped || result.state == .idle || result.state == .error) {
                if let prev, prev.state.isInProgress {
                    result.state = prev.state
                    result.filename = prev.filename
                    result.totalLayer = prev.totalLayer
                }
            } else if result.state == .printing || Date() >= until {
                justStartedPrintUntil = nil
            }
        }
        return result
    }

    public func applyLightHold(prev: PrintStatus?, incoming: PrintStatus) -> PrintStatus {
        if let pending = pendingLight {
            if incoming.lightOn == pending.state {
                pendingLight = nil
                return incoming
            }
            if ContinuousClock.now < pending.until {
                var held = incoming
                held.lightOn = pending.state
                return held
            }
            pendingLight = nil
        }
        if incoming.lightOn == nil, let previous = prev?.lightOn {
            var carried = incoming
            carried.lightOn = previous
            return carried
        }
        return incoming
    }

    public func applySpeedHold(prev: PrintStatus?, incoming: PrintStatus) -> PrintStatus {
        if let pending = pendingSpeed {
            let confirmed = incoming.speedModeReported
                && incoming.speedMode == pending.mode
                && (pending.percent == nil || incoming.reportedSpeedPercent == pending.percent)
            if confirmed {
                pendingSpeed = nil
                return incoming
            }
            if ContinuousClock.now < pending.until {
                var held = incoming
                held.speedMode = pending.mode
                held.reportedSpeedPercent = pending.percent
                held.speedModeReported = false
                return held
            }
            pendingSpeed = nil
        }
        if !incoming.speedModeReported, let prev {
            var carried = incoming
            carried.speedMode = prev.speedMode
            carried.reportedSpeedPercent = prev.reportedSpeedPercent
            carried.speedModeReported = prev.speedModeReported
            return carried
        }
        return incoming
    }

    private func logUnported(_ event: String, method: Int, _ detail: String = "") {
        print("SliceCore/\(event) method=\(method) \(detail)".trimmingCharacters(in: .whitespaces))
    }
}
