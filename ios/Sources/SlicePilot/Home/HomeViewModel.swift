import Combine
import Foundation
import SliceKit

/// The slice of `ui/AppViewModel.kt` that `ui/HomeScreen.kt` reads and calls.
///
/// Android ships one 5,038-line view model for the whole app, and every screen subscribes to all
/// of it. The port gives each screen a view model of its own instead of porting that god-object
/// before any UI can exist, so this type carries exactly Home's inputs — the seven
/// `collectAsState()` reads at the top of `HomeScreen` — and Home's callbacks. Every member names
/// the Kotlin member it comes from; behaviour that belongs to an unported layer (slicing, the
/// cloud client, prefs) routes through the seam that layer already has (`SliceEngine`,
/// `HomeRoute`) rather than being faked here.
@MainActor
final class HomeViewModel: ObservableObject {
    // MARK: State Home renders (one @Published per Kotlin StateFlow)

    /// `AppViewModel.modelPath` — the model this app currently holds; nil means none loaded.
    @Published var modelPath: String?

    /// `AppViewModel.modelLoading` and `AppViewModel.modelLoadProgress` (null until the parser
    /// reports a percentage).
    @Published var modelLoading: Bool = false
    @Published var modelLoadProgress: Int?

    /// `AppViewModel.modelError` — Home's error card; nil means nothing to dismiss.
    @Published var modelError: ModelError?

    /// Parsed preview mesh and 3MF filament inspect JSON produced by `SliceEngine` when a local
    /// model is opened (read by `PrintSetupViewModel`).
    @Published var parsedMesh: MeshData?
    @Published var inspectedFilamentJson: String?

    /// `AppViewModel.selectedPrinterState`, `AppViewModel.printStatus` and
    /// `AppViewModel.demoModeState` — Home reads the printer trio, but the printer group is owned by
    /// `PrinterViewModel` (see `printer`), so these are forwards rather than a second copy: Home's
    /// pill, the print-setup gate and the discard rules now read the very values the Printer tab
    /// renders, which is what `PrintJobState.isInProgress`'s Kotlin comment asks for.
    var selectedPrinter: ConnectedPrinter? { printer.selectedPrinter }
    var printStatus: PrintStatus? { printer.printStatus }
    var demoMode: Bool { printer.demoMode }

    /// The `print_session_active` prefs flag Kotlin folds into `printJobHoldsModel()`. Kotlin
    /// reads it from `prefs`; the port keeps it in memory until the settings layer is ported.
    @Published var printSessionActive: Bool = false

    private static let darkThemeKey = "slicepilot.ui_dark"

    /// `AppViewModel.toggleTheme()`'s state (`LocalIsDarkTheme`), persisted across launches.
    @Published var darkTheme: Bool = UserDefaults.standard.bool(forKey: darkThemeKey) {
        didSet {
            UserDefaults.standard.set(darkTheme, forKey: Self.darkThemeKey)
        }
    }

    /// `AppViewModel.config.printer` — the slicer profile name.
    @Published var slicerProfile: String?

    /// What Home is presenting (hosted at `RootView` so ConnectSheet works from any tab).
    @Published var route: HomeRoute?

    /// Navigation hooks wired by `RootView` so opening Print Setup, See more, or a `.gcode` file
    /// switches directly without flashing a sheet or colliding with `ModelDetailOverlayHost`.
    var onOpenPrintSetup: (() -> Void)?
    var onOpenGcodeFile: ((String, String?) -> Void)?
    var onOpenSourceList: ((ModelSource) -> Void)?

    // MARK: Collaborators

    let browser: ModelBrowser
    let printer: PrinterViewModel

    private var cancellables: Set<AnyCancellable> = []

    init(browser: ModelBrowser = ModelBrowser(), printer: PrinterViewModel = PrinterViewModel()) {
        self.browser = browser
        self.printer = printer
        self.browser.cloudTokenProvider = { [weak printer] in
            printer?.cloudClient.accessToken
        }
        // Forward printer changes so Home's PrinterStatusPill, PrintInProgressBanner, and
        // "Connect your printer" card re-render immediately when printer/job state changes.
        printer.objectWillChange
            .sink { [weak self] _ in self?.objectWillChange.send() }
            .store(in: &cancellables)
    }

    // MARK: Derived state — all three are computed in HomeScreen.kt, not stored

    /// `val hasModel = modelPath != null`
    var hasModel: Bool { modelPath != nil }

    /// `val printerReady = selectedPrinter != null`
    var printerReady: Bool { selectedPrinter != nil }

    /// `val printLive = printStatus?.live == true && printStatus?.state?.isInProgress == true`.
    /// Kotlin's comment is the whole point: state alone is not enough — an idle printer that
    /// answers status probes is not printing.
    var printLive: Bool { printStatus?.live == true && printStatus?.state.isInProgress == true }

    // MARK: HomeScreen's callbacks

    /// `onOpenConnect` — opens the connect sheet (`ui/ConnectSheet.kt`).
    func openConnect() {
        route = .connect
    }

    /// `AppViewModel.openPrintSetup()` (AppViewModel.kt:3077) including its guard: with no
    /// selected printer *or* no slicer profile there is nothing to print on, so Kotlin routes the
    /// tap to "connect first" instead of opening an un-openable page. The profile is handed to the
    /// engine first, exactly as Kotlin's `NativeLib.nativeSelectPrinter(profile)` does.
    func openPrintSetup() {
        guard let profile = slicerProfile, selectedPrinter != nil else {
            route = .connect
            return
        }
        _ = SliceEngine.selectPrinter(profile)
        if let onOpenPrintSetup {
            onOpenPrintSetup()
        } else {
            route = .printSetup
        }
    }

    /// `AppViewModel.openPrintMonitor()` — Kotlin switches `Screen` to `Printing`; the port sets
    /// the route (and `printJobHoldsModel()` reads it back, as Kotlin's `printMonitorActive` does).
    func openPrintMonitor() {
        route = .printMonitor
    }

    /// `AppViewModel.printJobHoldsModel()` (AppViewModel.kt:3952) — "true while a started print
    /// still needs the loaded model and the g-code cut from it". Kotlin's four-term check, with
    /// the two terms this view model owns (`screen == Printing` → the print-monitor route, and the
    /// prefs flag) held here instead of in prefs.
    func printJobHoldsModel() -> Bool {
        if route == .printMonitor { return true }
        if let printStatus, printStatus.live, printStatus.state.isInProgress { return true }
        return printSessionActive
    }

    /// `AppViewModel.discardModel()` (AppViewModel.kt:3991) — `abandonSlice()`, drop the pending
    /// path and cloud message, `clearModel(discardFiles = true)`, back to Home. The file itself is
    /// owned by the storage layer (Phase 2), so the port drops the state that refers to it and
    /// ends the print session; the deletion follows when the storage port owns the path.
    func discardModel() {
        modelPath = nil
        modelLoading = false
        modelLoadProgress = nil
        modelError = nil
        parsedMesh = nil
        inspectedFilamentJson = nil
        printSessionActive = false
        if route == .printMonitor || route == .printSetup { route = nil }
    }

    /// `AppViewModel.dismissModelError()` — Kotlin logs it, then clears it.
    func dismissModelError() {
        modelError = nil
    }

    /// `AppViewModel.reportModelLoadError(code, message)` (AppViewModel.kt:282) — the entry point
    /// the loader (and, from Phase 2, `SliceEngine`) uses to fail a load.
    func reportModelLoadError(code: String, message: String) {
        modelLoading = false
        modelLoadProgress = nil
        modelError = ModelError(code: code, message: message)
    }

    /// `AppViewModel.toggleTheme()` — flips light/dark; `RootView` applies it through
    /// `.elegooSlicerTheme(darkTheme:)`, the port of Theme.kt's `ElegooSlicerTheme`.
    func toggleTheme() {
        darkTheme.toggle()
    }

    /// `onPickLocalFile` — on Android a SAF picker; here a `UIDocumentPickerViewController`, and
    /// the only action Compose's header comment says deserves a floating button.
    func pickLocalFile() {
        route = .localFilePicker
    }

    /// What the picker hands back. Kotlin stores the copied path in `modelPath` and starts the
    /// native parse; with the engine still a stub (`SliceEngine.isLoaded == false`) the honest
    /// result is the failure Kotlin would report, so the file becomes the model *and* the error
    /// card appears rather than the UI pretending the load succeeded.
    /// Copies a security-scoped external URL (from `UIDocumentPicker` or `.onOpenURL`) into app
    /// temporary storage, releasing the security-scoped handle immediately, then opens it.
    func importExternalFile(from url: URL) {
        let accessing = url.startAccessingSecurityScopedResource()
        defer {
            if accessing { url.stopAccessingSecurityScopedResource() }
        }
        let fm = FileManager.default
        let importDir = fm.temporaryDirectory.appendingPathComponent("imported", isDirectory: true)
        try? fm.createDirectory(at: importDir, withIntermediateDirectories: true)
        let dest = importDir.appendingPathComponent(url.lastPathComponent)
        if url.path != dest.path {
            try? fm.removeItem(at: dest)
            do {
                try fm.copyItem(at: url, to: dest)
            } catch {
                reportModelLoadError(code: "import_failed", message: error.localizedDescription)
                return
            }
        }
        selectModel(at: dest)
    }

    func selectModel(at url: URL) {
        let ext = url.pathExtension.lowercased()
        if ext == "gcode" || ext == "gco" || ext == "g" {
            onOpenGcodeFile?(url.path, nil)
            return
        }
        modelPath = url.path
        modelError = nil
        parsedMesh = nil
        inspectedFilamentJson = nil
        guard SliceEngine.isLoaded else {
            reportModelLoadError(code: "engine_unavailable", message: SliceEngine.lastError)
            return
        }
        modelLoading = true
        let path = url.path
        Task.detached(priority: .userInitiated) {
            let mesh = SliceEngine.parsePreview(path: path)
            let inspect = SliceEngine.inspectModel(at: path)
            await MainActor.run { [weak self] in
                guard let self, self.modelPath == path else { return }
                self.modelLoading = false
                self.modelLoadProgress = nil
                if let mesh {
                    self.parsedMesh = mesh
                    self.inspectedFilamentJson = inspect
                } else {
                    self.reportModelLoadError(code: "parse_failed", message: String(localized: "Could not parse model geometry"))
                }
            }
        }
    }

    /// `onSeeMore(source)` — the feed's per-source action; opens that source's full list
    /// (`ui/BrowseScreen.kt`).
    func seeMore(_ source: ModelSource) {
        if let onOpenSourceList {
            onOpenSourceList(source)
        } else {
            route = .browse(source)
        }
    }
}

/// The destinations a screen can navigate to. Each case names the Android source file that
/// currently answers it, so a not-yet-ported destination is visible in the code and in the UI as
/// unported instead of being a button that does nothing.
enum HomeRoute: Hashable, Identifiable {
    case localFilePicker
    case connect
    case printSetup
    case printMonitor
    case browse(ModelSource)

    var id: String {
        switch self {
        case .localFilePicker: "localFilePicker"
        case .connect: "connect"
        case .printSetup: "printSetup"
        case .printMonitor: "printMonitor"
        case let .browse(source): "browse/\(source.rawValue)"
        }
    }

    /// The Kotlin file that implements this destination.
    var sourceFile: String {
        switch self {
        case .localFilePicker: "android/app/src/main/java/world/yemyat/slicepilot/ui/HomeScreen.kt (SAF picker)"
        case .connect: "android/app/src/main/java/world/yemyat/slicepilot/ui/ConnectSheet.kt"
        case .printSetup: "android/app/src/main/java/world/yemyat/slicepilot/ui/PrintSetupScreen.kt"
        case .printMonitor: "android/app/src/main/java/world/yemyat/slicepilot/ui/PrintScreens.kt"
        case .browse: "android/app/src/main/java/world/yemyat/slicepilot/ui/BrowseScreen.kt"
        }
    }
}
