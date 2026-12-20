//
//  PrintSetupViewModel.swift
//
//  The slice of `android/app/src/main/java/world/yemyat/slicepilot/ui/AppViewModel.kt` that
//  `ui/PrintSetupScreen.kt` and `ui/AdvancedSettings.kt` read and call: the five preset rows,
//  the Advanced-sheet overrides, the multi-colour/AMS state, the part poses, and the derived
//  answers the screen renders (`fits`, the plate colour, the process preset, the material list).
//
//  Android ships one 5,038-line view model and every screen subscribes to all of it; this target gives
//  each screen its own (`HomeViewModel`, `LibraryViewModel(home:)`, `PrinterViewModel`), so the port of
//  a screen is the port of *its slice*. The value types that slice returns - `SliceConfig`,
//  `MaterialOption`, `ModelTransform`, `MeshData`/`PartPlacement`, `MultiColourMapping`, `PrintSlot` -
//  live in `SliceKit/Models` (their Kotlin homes are `AppViewModel.kt`, `preview/ModelTransform.kt`,
//  `model/MeshData.kt` + `model/MeshPart.kt`, `ui/MultiColourMapping.kt`, `cloud/MqttManager.kt`);
//  this file is the observable seam over them.
//
//  Two things Kotlin does that this file cannot, both stated rather than faked:
//
//  * **prefs.** Kotlin reads `setup_quality` / `setup_process` / `setup_plate` / `nozzle_size` from
//    `SharedPreferences` and writes them back from each setter. No Swift type has a prefs layer yet
//    (nothing in this target persists anything), so the values are in-memory and each setter keeps the
//    Kotlin write where it belongs, ready for the day the layer exists. The alternative - inventing a
//    `UserDefaults` wrapper here - would give one screen a persistence mechanism the other four don't
//    have, which is how the two platforms end up disagreeing about what survives a restart.
//  * **analytics.** Every setter ends with `EventNotifier.trackEvent(...)`. `EventNotifier` (and its
//    Crashlytics backend) is Android-only and unported; the calls are kept as comments on the members
//    where they change behaviour (a profile selection, a slot mapping) so a future port finds them, and
//    omitted where they are pure telemetry.
//

import Combine
import Foundation
import SliceKit

/// A printer's build volume in millimetres. Kotlin spells this `Triple<Float, Float, Float>`, which
/// forces every caller to remember which slot is which; the fields are named because two callers use
/// the depth (the fit check and the "120×120×200 mm" line) and one of them had a bug about it.
public struct PrintVolume: Hashable, Sendable {
    public let width: Float
    public let depth: Float
    public let height: Float

    public init(width: Float, depth: Float, height: Float) {
        self.width = width
        self.depth = depth
        self.height = height
    }
}

/// The print-setup state `PrintSetupView` and `AdvancedSettingsSheet` render.
@MainActor
final class PrintSetupViewModel: ObservableObject {
    /// Shared app state owned by `RootView`: model path/loading/errors live on `HomeViewModel`,
    /// printer selection & filament reports live on `home.printer`, so Home, Printer and Print setup
    /// never disagree about the active model or machine.
    let home: HomeViewModel
    var printerVM: PrinterViewModel { home.printer }
    let customPresetStore = CustomSlicePresetStore()

    private var cancellables: Set<AnyCancellable> = []

    // MARK: - Native presets (AppViewModel.kt:2111-2160, :3025)

    /// `NativeLib.nativeGetPrinters()` - every machine profile the engine knows.
    @Published private(set) var printerProfiles: [String]
    /// `setupProcessOptions()` - `NativeLib.nativeGetCompatibleProcesses()`.
    @Published private(set) var processProfiles: [String]
    /// `NativeLib.nativeGetCompatibleFilaments()` for the selected printer.
    @Published private(set) var filamentProfiles: [String]

    // MARK: - The rows the screen drives (AppViewModel.kt:2841-2852)

    /// `setupMaterial` - Kotlin stores the *key* string; this stores the whole option because the
    /// Material row and `startSlice` both need its profile, colour and tray, and re-deriving them from
    /// a key means keeping the option list in step with the stored value.
    @Published private(set) var setupMaterial: MaterialOption?
    /// `setupQuality` - the Draft/Standard/Quality tier (Kotlin default `"Standard"`).
    @Published private(set) var setupQuality: String
    /// `setupProcess` - the explicit preset pick; `nil` means "derive it from the tier" (Kotlin default `null`).
    @Published private(set) var setupProcess: String?
    /// `setupPlate` - Smooth or Textured (Kotlin default `"Textured"`).
    @Published private(set) var setupPlate: String

    /// `selectedNozzle` - the nozzle the chosen printer profile carries (Kotlin default `"0.4"`).
    @Published private(set) var selectedNozzle: String

    // MARK: - Multi-colour / AMS (AppViewModel.kt:2855-2870)

    /// `modelFilamentInfo` - what the loaded file declares, parsed from the engine's inspect JSON.
    @Published private(set) var modelFilamentInfo: ModelFilamentInfo?
    /// `multiColourEnabled` - the "Print with AMS" switch (Kotlin default `true`).
    @Published private(set) var multiColourEnabled: Bool = true
    /// `amsSlotOverrides` - the user's spool choices; empty means "auto-match them".
    @Published private(set) var amsSlotOverrides: [Int: FilamentSlot] = [:]
    /// `spoolProfileOverrides` - Filament profiles picked for printer-reported spools, keyed by
    /// `spoolProfileKey`. Kept across launches: someone printing Rapid PETG from slot 2 should not
    /// re-pick it on every print.
    @Published private(set) var spoolProfileOverrides: [String: String] =
        UserDefaults.standard.dictionary(forKey: Prefs.spoolProfiles) as? [String: String] ?? [:]

    // MARK: - The config the rows produce (AppViewModel.kt:2841, :1181-1441)

    /// `config` - the whole `SliceConfig`. Kotlin keeps it in one `MutableStateFlow` and every override
    /// setter writes through `updateConfig`, so the Advanced sheet and the Print button can never disagree.
    @Published var config = SliceConfig()

    // MARK: - The model and its poses (AppViewModel.kt:366-470)

    /// `mesh` - the parsed model. Kotlin sets it in `loadModel`; the iOS mesh arrives with Phase 2's
    /// `SliceEngine` mesh API (`SliceEngine.parsePreview` has no Swift entry point yet), so it is nil
    /// today and the screen renders the same "no model yet" states Android renders before a file is chosen.
    @Published var mesh: MeshData?
    /// `partPoses` - one pose per part, or nil on a mesh too old to have a part table.
    @Published var partPoses: [ModelTransform]?
    /// True once the user moved a piece themselves. An auto-arranged layout (load, Arrange, plate
    /// switch) is ours to slide aside for the prime tower; a hand-placed one is not.
    private var partsUserPlaced = false

    /// Whether the slicer may slide the whole model to make room for the prime tower: only when
    /// nobody placed it by hand - an auto-arranged piece layout, or one centred model.
    var allowModelShift: Bool {
        if let poses = partPoses, !poses.isEmpty { return !partsUserPlaced }
        return abs(modelTransform.offsetX) < 1e-3 && abs(modelTransform.offsetY) < 1e-3
    }
    /// `selectedPart` - the part the full-screen pose sheet edits.
    @Published var selectedPart: Int = 0
    /// `partsSkipped` - parts the model contains but this print leaves off.
    @Published var partsSkipped: Set<Int> = []
    /// `modelTransform` - the whole-model pose for files with no per-part layout.
    @Published var modelTransform = ModelTransform()

    /// Plates defined in a multi-plate `.3mf` (`Metadata/model_settings.config`).
    @Published private(set) var modelPlates: [ThreeMFPlate] = []
    /// Active 0-based index into `modelPlates`, or `nil` when showing all parts across plates.
    @Published private(set) var selectedPlateIndex: Int? = nil
    /// Next unprinted plate of a multi-plate `.3mf`, surfaced on the Print Monitor / Finished screen.
    @Published private(set) var nextPlateAfterPrint: NextPlateAction? = NextPlateStore.restore()
    /// Plate index requested when reopening a multi-plate `.3mf` via `openNextPlateAfterPrint()`.
    private var pendingInitialPlateIndex: Int? = nil

    // MARK: - 3D text stamps (AppViewModel.kt:365-384)

    /// Active text engraving/embossing stamps anchored to the loaded model.
    @Published private(set) var textStamps: [TextStamp] = []
    /// Wrapped preview mesh (text-local mm) per stamp id.
    @Published private(set) var textMeshes: [Int64: MeshData] = [:]
    /// Bumped per stamp whenever its mesh is rebuilt, so the viewport re-uploads only what changed.
    @Published private(set) var textMeshRevisions: [Int64: Int] = [:]
    private var textMeshRevisionCounter = 0
    @Published private(set) var selectedTextStampId: Int64?
    /// How each stamp fits the surface under it (from the wrapped preview build).
    @Published private(set) var textFits: [Int64: TextFit] = [:]
    /// Bumped whenever `mesh` is replaced, so the native text surface is re-sent exactly once per model.
    private var meshGeneration = 0
    private var nextTextStampId: Int64 = 1
    private var textMeshTasks: [Int64: Task<Void, Never>] = [:]
    private let textPreviewBuilder = TextPreviewBuilder()

    // MARK: - Forwarded Home/Printer state

    var modelPath: String? { home.modelPath }
    var modelFileName: String? {
        home.modelPath.map { URL(fileURLWithPath: $0).lastPathComponent }
    }
    var modelLoading: Bool { home.modelLoading }
    var modelLoadProgress: Int? { home.modelLoadProgress }
    var modelError: ModelError? { home.modelError }
    var selectedPrinter: ConnectedPrinter? { printerVM.selectedPrinter }

    // MARK: - Persistence keys (`UserDefaults`)

    private enum Prefs {
        static let quality = "slicepilot.setup_quality"
        static let process = "slicepilot.setup_process"
        static let plate = "slicepilot.setup_plate"
        static let nozzle = "slicepilot.nozzle_size"
        static let printer = "slicepilot.setup_printer"
        static let multiColour = "slicepilot.multi_colour"
        static let supportEnabled = "slicepilot.support_enabled"
        static let supportStyle = "slicepilot.support_style"
        static let supportOnPlateOnly = "slicepilot.support_plate_only"
        static let adhesion = "slicepilot.adhesion"
        static let seamPosition = "slicepilot.seam_position"
        static let ironing = "slicepilot.ironing"
        static let nozzleTemp = "slicepilot.nozzle_temp"
        static let bedTemp = "slicepilot.bed_temp"
        static let flushMultiplier = "slicepilot.flush_multiplier"
        static let flushPairs = "slicepilot.flush_pairs"
        static let spoolProfiles = "slicepilot.spool_profile_overrides"
    }

    // MARK: - Initial state

    init(home: HomeViewModel) {
        self.home = home
        let defaults = UserDefaults.standard
        let allPrinters = Self.stringArray(fromJSON: SliceEngine.printers())
        printerProfiles = allPrinters
        setupQuality = defaults.string(forKey: Prefs.quality) ?? "Standard"
        setupProcess = defaults.string(forKey: Prefs.process)
        setupPlate = defaults.string(forKey: Prefs.plate) ?? "Textured"
        selectedNozzle = defaults.string(forKey: Prefs.nozzle) ?? "0.4"
        if defaults.object(forKey: Prefs.multiColour) != nil {
            multiColourEnabled = defaults.bool(forKey: Prefs.multiColour)
        }

        // Pick persisted or default Centauri Carbon 2 / Centauri Carbon 0.4 mm profile and select it natively.
        let savedPrinter = defaults.string(forKey: Prefs.printer)
        let preferredPrinter: String? = {
            if let savedPrinter, allPrinters.contains(savedPrinter) { return savedPrinter }
            return allPrinters.first(where: {
                $0.localizedCaseInsensitiveContains("Centauri Carbon 2") && $0.contains("0.4") && !$0.contains("+")
            }) ?? allPrinters.first(where: {
                $0.localizedCaseInsensitiveContains("Centauri Carbon") && $0.contains("0.4") && !$0.contains("C")
            }) ?? allPrinters.first
        }()
        if SliceEngine.isLoaded, let preferredPrinter {
            _ = SliceEngine.selectPrinter(preferredPrinter)
            home.slicerProfile = preferredPrinter
        }
        let compatProcs = Self.stringArray(fromJSON: SliceEngine.compatibleProcesses())
        processProfiles = compatProcs.isEmpty ? Self.stringArray(fromJSON: SliceEngine.processes()) : compatProcs
        let compatFils = Self.stringArray(fromJSON: SliceEngine.compatibleFilaments())
        filamentProfiles = compatFils.isEmpty ? Self.stringArray(fromJSON: SliceEngine.filaments()) : compatFils

        var initial = SliceConfig()
        if SliceEngine.isLoaded {
            initial.printer = preferredPrinter
        }
        if defaults.object(forKey: Prefs.supportEnabled) != nil {
            initial.supportEnabled = defaults.bool(forKey: Prefs.supportEnabled)
        }
        if let style = defaults.string(forKey: Prefs.supportStyle) {
            initial.supportStyle = style
        }
        if defaults.object(forKey: Prefs.supportOnPlateOnly) != nil {
            initial.supportOnPlateOnly = defaults.bool(forKey: Prefs.supportOnPlateOnly)
        }
        if let adhesion = defaults.string(forKey: Prefs.adhesion) {
            initial.adhesion = adhesion
        }
        if let seam = defaults.string(forKey: Prefs.seamPosition) {
            initial.seamPosition = seam
        }
        if defaults.object(forKey: Prefs.ironing) != nil {
            initial.ironing = defaults.bool(forKey: Prefs.ironing)
        }
        if defaults.object(forKey: Prefs.nozzleTemp) != nil {
            initial.nozzleTemp = defaults.integer(forKey: Prefs.nozzleTemp)
        }
        if defaults.object(forKey: Prefs.bedTemp) != nil {
            initial.bedTemp = defaults.integer(forKey: Prefs.bedTemp)
        }
        if defaults.object(forKey: Prefs.flushMultiplier) != nil {
            initial.flushMultiplier = defaults.float(forKey: Prefs.flushMultiplier)
        }
        initial.flushPairs = decodeFlushPairs(defaults.string(forKey: Prefs.flushPairs))
        config = initial

        // Keep PrintSetupView reactive to changes on the shared Home and Printer view models
        // without duplicating any of their state.
        home.objectWillChange
            .sink { [weak self] _ in self?.objectWillChange.send() }
            .store(in: &cancellables)
        home.$parsedMesh
            .sink { [weak self] nextMesh in
                guard let self else { return }
                self.clearTextStamps()
                self.meshGeneration += 1
                self.mesh = nextMesh
                self.modelTransform = ModelTransform()
                self.amsSlotOverrides = [:]
                self.partsSkipped = []
                self.selectedPart = 0
                self.modelPlates = []
                self.selectedPlateIndex = nil
                let vol = Self.printVolume(for: self.config.printer ?? "")
                    ?? PrintVolume(width: 256, depth: 256, height: 256)
                self.partsUserPlaced = false
                if let nextMesh, nextMesh.partsForRendering.count > 1 {
                    self.partPoses = PartPlacement.defaultPoses(nextMesh, plateW: vol.width, plateH: vol.depth)
                } else {
                    self.partPoses = nil
                }

                guard let nextMesh, let path = self.home.modelPath else { return }
                let fileURL = URL(fileURLWithPath: path)
                guard fileURL.pathExtension.lowercased() == "3mf" else {
                    self.pendingInitialPlateIndex = nil
                    return
                }
                let expectedParts = nextMesh.parts.count
                Task.detached(priority: .userInitiated) {
                    let plates = expectedParts > 1
                        ? ThreeMFPlateReader.read(url: fileURL, expectedPartCount: expectedParts)
                        : []
                    let projSettings = ProjectSettingsReader.read(url: fileURL)
                    await MainActor.run { [weak self] in
                        guard let self, self.home.modelPath == path else { return }
                        self.modelPlates = plates
                        if plates.count > 1 {
                            let initialIdx = self.pendingInitialPlateIndex.flatMap { plates.indices.contains($0) ? $0 : nil } ?? 0
                            self.pendingInitialPlateIndex = nil
                            self.selectModelPlate(initialIdx, plateW: vol.width, plateH: vol.depth)
                        } else {
                            self.pendingInitialPlateIndex = nil
                            self.selectedPlateIndex = nil
                        }
                        if let projSettings {
                            self.applyProjectPrintSettings(projSettings)
                        }
                    }
                }
            }
            .store(in: &cancellables)
        home.$inspectedFilamentJson
            .sink { [weak self] json in
                guard let self else { return }
                self.updateModelFilamentInfo(json: json, triExtruders: self.home.parsedMesh?.triExtruders)
            }
            .store(in: &cancellables)
        home.printer.$selectedPrinter
            .sink { [weak self] nextPrinter in
                guard let self, let nextPrinter else { return }
                self.syncPrinterProfile(for: nextPrinter, preferNozzle: false)
            }
            .store(in: &cancellables)
        home.printer.objectWillChange
            .sink { [weak self] _ in self?.objectWillChange.send() }
            .store(in: &cancellables)
        customPresetStore.objectWillChange
            .sink { [weak self] _ in self?.objectWillChange.send() }
            .store(in: &cancellables)
    }

    // MARK: - The five rows

    /// The materials the Material row offers. `printSetupMaterials()` (AppViewModel.kt:2878): the
    /// printer's real trays first, then a single loaded spool, then the engine's whole compatible list.
    var printSetupMaterials: [MaterialOption] {
        let compatible = filamentProfiles
        guard let selected = printerVM.selectedPrinter,
              let filament = printerVM.filament(for: selected)
        else {
            return compatible.map { MaterialOption(label: Self.friendly($0), profile: $0, colorHex: nil) }
        }
        let realTrays = filament.trays
        if !realTrays.isEmpty {
            let opts = realTrays
                .sorted { ($0.canvasId, $0.trayId) < ($1.canvasId, $1.trayId) }
                .compactMap { tray -> MaterialOption? in
                    let type = tray.type.isEmpty ? tray.name : tray.type
                    guard let profile = spoolProfile(compatible, trayId: tray.trayId, canvasId: tray.canvasId, name: tray.name, type: type)
                    else { return nil }
                    return MaterialOption(
                        label: type.isEmpty ? Self.friendly(profile) : type,
                        profile: profile,
                        colorHex: tray.colorHex,
                        trayId: tray.trayId,
                        canvasId: tray.canvasId,
                        spoolType: type
                    )
                }
                .reduce(into: [MaterialOption]()) { acc, option in
                    if !acc.contains(where: { $0.key == option.key }) { acc.append(option) }
                }
            if !opts.isEmpty { return opts }
        }
        if filament.present, !filament.name.isEmpty || filament.colorHex != nil {
            let name = filament.name.isEmpty ? "Filament" : filament.name
            if let profile = spoolProfile(compatible, trayId: nil, canvasId: nil, name: name, type: name) {
                return [MaterialOption(label: name, profile: profile, colorHex: filament.colorHex, spoolType: name)]
            }
        }
        return compatible.map { MaterialOption(label: Self.friendly($0), profile: $0, colorHex: nil) }
    }

    /// `spoolProfileKey` (AppViewModel.kt) - printer profile, canvas, tray and the spool's type.
    private func spoolProfileKey(trayId: Int?, canvasId: Int?, type: String) -> String {
        Self.spoolProfileKey(printer: config.printer ?? "", trayId: trayId, canvasId: canvasId, type: type)
    }

    private nonisolated static func spoolProfileKey(printer: String, trayId: Int?, canvasId: Int?, type: String) -> String {
        [printer, String(canvasId ?? -1), String(trayId ?? -1),
         type.trimmingCharacters(in: .whitespaces).uppercased()].joined(separator: "|")
    }

    /// The user's pick for this spool when it still applies, else the best match for what it reports.
    private func spoolProfile(_ compatible: [String], trayId: Int?, canvasId: Int?, name: String, type: String) -> String? {
        if let picked = spoolProfileOverrides[spoolProfileKey(trayId: trayId, canvasId: canvasId, type: type)],
           compatible.contains(picked) {
            return picked
        }
        return MultiColourMapping.matchTrayPreset(compatible, name: name, type: type)
    }

    /// `setupFilamentProfileOptions(spoolType)` - what a Filament profile row offers: the family first.
    func setupFilamentProfileOptions(spoolType: String) -> [String] {
        MultiColourMapping.presetsForType(filamentProfiles, type: spoolType)
    }

    /// `setSpoolProfile(...)` - remember `profile` for the spool in (canvas, tray) holding `spoolType`;
    /// nil ids are the single reported spool. The Material row keeps its selection (the key names the
    /// spool), but the stored option carries the old preset, so it is swapped for the fresh one.
    func setSpoolProfile(trayId: Int?, canvasId: Int?, spoolType: String, profile: String) {
        spoolProfileOverrides[spoolProfileKey(trayId: trayId, canvasId: canvasId, type: spoolType)] = profile
        UserDefaults.standard.set(spoolProfileOverrides, forKey: Prefs.spoolProfiles)
        if let current = setupMaterial, let fresh = printSetupMaterials.first(where: { $0.key == current.key }) {
            setSetupMaterial(fresh)
        }
    }

    /// `setupProcessOptions()` - every preset the selected printer offers; the Process row's list.
    var setupProcessOptions: [String] { processProfiles }

    /// `printSetupProcess(tier:procs:)` (AppViewModel.kt:3013) - the preset a slice uses for a tier:
    /// the explicit Process pick when it still exists, otherwise the preset named after the tier
    /// (Draft → "Draft", Quality → "Optimal", Standard → "Standard"), otherwise anything. One answer
    /// serves the row, the Advanced sheet header, the slice and the print, so a label cannot disagree
    /// with what gets sliced.
    func printSetupProcess(tier: String? = nil, procs: [String]? = nil) -> String? {
        let tier = tier ?? setupQuality
        let procs = procs ?? setupProcessOptions
        let word: String
        switch tier {
        case "Draft": word = "Draft"
        case "Quality": word = "Optimal"
        default: word = "Standard"
        }
        if let picked = setupProcess, procs.contains(picked) { return picked }
        if let byWord = procs.first(where: { $0.range(of: word, options: .caseInsensitive) != nil }) { return byWord }
        return procs.first
    }

    /// `bedTypeForPlate(plate)` - the slicer's bed name for a plate surface.
    func bedType(for plate: String) -> String {
        plate == "Smooth" ? "High Temp Plate" : "Textured PEI Plate"
    }

    /// `plateColorHex(plate)` - the swatch the plate row and the preview both paint with.
    func plateColorHex(for plate: String) -> String {
        plate == "Smooth" ? "#8C93A0" : "#2A2E36"
    }

    /// Machine profiles the Printer row offers: strict matches for the connected printer, or all
    /// bundled profiles (prioritizing current / Klipper profiles) when unmatched or generic.
    func setupPrinterOptions() -> [String] {
        let all = printerProfiles
        guard let printer = printerVM.selectedPrinter else { return all.sorted() }
        return PrinterProfileMatcher.setupPrinterOptions(
            model: printer.model,
            catalog: all,
            name: printer.name,
            currentProfile: config.printer,
            dualizedCurrent: config.printer.flatMap { Self.dualizeProfile($0, model: printer.model) },
            isKlipperProtocol: printer.localProtocol == .moonraker
        )
    }

    var allPrinterProfiles: [String] {
        printerProfiles.sorted()
    }

    func nozzleSizesForSelectedPrinter() -> [String] {
        guard let printer = printerVM.selectedPrinter else { return ["0.4"] }
        return PrinterProfileMatcher.nozzleSizesFor(
            model: printer.model,
            catalog: printerProfiles,
            name: printer.name,
            currentProfile: config.printer,
            isKlipperProtocol: printer.localProtocol == .moonraker
        )
    }

    private func printerProfilePrefKey(for printer: ConnectedPrinter) -> String {
        "slicepilot.printer_profile.\(printer.id)"
    }

    private func syncPrinterProfile(for printer: ConnectedPrinter, preferNozzle: Bool) {
        guard !printerProfiles.isEmpty else { return }
        let prefKey = printerProfilePrefKey(for: printer)
        let saved = UserDefaults.standard.string(forKey: prefKey)
            .flatMap { printerProfiles.contains($0) ? $0 : nil }
        let resolved: String?
        if let saved, !preferNozzle {
            resolved = saved
        } else {
            resolved = PrinterProfileMatcher.findProfile(
                model: printer.model,
                nozzle: selectedNozzle,
                catalog: printerProfiles,
                name: printer.name,
                currentProfile: saved ?? config.printer,
                isKlipperProtocol: printer.localProtocol == .moonraker,
                isOctoPrintProtocol: printer.lanProtocol == .octoprint
            )
        }
        guard let target = resolved else { return }
        if preferNozzle, saved != nil {
            UserDefaults.standard.set(target, forKey: prefKey)
        }
        if config.printer != target {
            setSetupPrinter(target, persistForPrinter: false)
        }
    }

    /// `lanSpools()` (AppViewModel.kt:2442) - spools the connected local printer reported (sorted).
    func lanSpools() -> [LoadedTray] {
        guard let p = printerVM.selectedPrinter,
              let filament = printerVM.filament(for: p)
        else { return [] }
        return filament.trays.sorted { ($0.canvasId, $0.trayId) < ($1.canvasId, $1.trayId) }
    }

    /// `setPrintSlot(canvasId, trayId)` (AppViewModel.kt:2452) - manual slot pick when a local
    /// printer reported no spools.
    func setPrintSlot(canvasId: Int, trayId: Int) {
        mutate {
            $0.filamentCanvasId = canvasId
            $0.filamentTrayId = trayId
        }
    }

    /// `requestAccessCodeEntry()` (AppViewModel.kt:2570) - routes to the connect sheet so the user
    /// can supply the printer's access code.
    func requestAccessCodeEntry() {
        home.openConnect()
    }

    // MARK: - Row setters (AppViewModel.kt:3039-3060)

    /// `setSetupMaterial(key)` + `setFilamentFor(...)` collapsed: choosing a material row sets the
    /// filament preset, its colour and its spool on the config in one step, which is what the Android
    /// sheet ends up doing across its two calls.
    func setSetupMaterial(_ option: MaterialOption?) {
        setupMaterial = option
        var updated = config
        updated.filament = option?.profile
        updated.filamentColor = option?.colorHex
        updated.filamentTrayId = option?.trayId
        updated.filamentCanvasId = option?.canvasId
        updateConfig(updated)
    }

    /// `setSetupQuality(tier)` - and hands the preset choice back to the tier, because the tier is what
    /// names the preset.
    func setSetupQuality(_ tier: String) {
        setupQuality = tier
        UserDefaults.standard.set(tier, forKey: Prefs.quality)
        setSetupProcess(nil)
    }

    /// `setSetupProcess(_:)` - the Process row's pick; `nil` means "derive it from the Quality tier".
    func setSetupProcess(_ process: String?) {
        guard setupProcess != process else { return }
        setupProcess = process
        if let process {
            UserDefaults.standard.set(process, forKey: Prefs.process)
        } else {
            UserDefaults.standard.removeObject(forKey: Prefs.process)
        }
    }

    /// `setSetupPlate(plate)`
    func setSetupPlate(_ plate: String) {
        setupPlate = plate
        UserDefaults.standard.set(plate, forKey: Prefs.plate)
    }

    /// `setSetupPrinter(profile)` - select natively, remember per connected printer, sync nozzle
    /// diameter, and refresh compatible processes/filaments for the new machine.
    func setSetupPrinter(_ profile: String, persistForPrinter: Bool = true) {
        guard SliceEngine.selectPrinter(profile) else { return }
        home.slicerProfile = profile
        UserDefaults.standard.set(profile, forKey: Prefs.printer)
        if persistForPrinter, let printer = printerVM.selectedPrinter {
            UserDefaults.standard.set(profile, forKey: printerProfilePrefKey(for: printer))
        }
        let compatProcs = Self.stringArray(fromJSON: SliceEngine.compatibleProcesses())
        processProfiles = compatProcs.isEmpty ? Self.stringArray(fromJSON: SliceEngine.processes()) : compatProcs
        let compatFils = Self.stringArray(fromJSON: SliceEngine.compatibleFilaments())
        filamentProfiles = compatFils.isEmpty ? Self.stringArray(fromJSON: SliceEngine.filaments()) : compatFils
        if let currentProc = setupProcess, !processProfiles.contains(currentProc) {
            setSetupProcess(nil)
        }
        if let nozzle = PrinterProfileMatcher.extractNozzleSize(profile) ?? Self.nozzleDiameter(in: profile),
           nozzle != selectedNozzle {
            selectedNozzle = nozzle
            UserDefaults.standard.set(nozzle, forKey: Prefs.nozzle)
        }
        var updated = config
        updated.printer = profile
        updateConfig(updated)
        let opts = printSetupMaterials
        if setupMaterial == nil || !opts.contains(where: { $0.key == setupMaterial?.key }) {
            setupMaterial = opts.first
        }
    }

    /// Select a nozzle size for the active printer model (wired from Printer tab's Nozzle selector).
    func selectNozzle(_ nozzle: String) {
        selectedNozzle = nozzle
        UserDefaults.standard.set(nozzle, forKey: Prefs.nozzle)
        if let printer = printerVM.selectedPrinter {
            syncPrinterProfile(for: printer, preferNozzle: true)
        }
    }

    // MARK: - Multi-colour (AppViewModel.kt:2872-2925)

    /// `amsCapablePrinter()` - demo mode always has an AMS; otherwise the printer must have a filament
    /// report to read spools from (`supportMaterialAvailable()`).
    func amsCapablePrinter() -> Bool {
        if printerVM.demoMode { return true }
        guard let selected = printerVM.selectedPrinter else { return false }
        return printerVM.filament(for: selected) != nil
    }

    /// `supportMaterialAvailable()` (AppViewModel.kt:3204) - true when the current printer can print
    /// supports from a separate filament (CC2 single-nozzle + Canvas, multi-extruder profiles, or
    /// CC1 reporting Canvas trays).
    func supportMaterialAvailable() -> Bool {
        let model = printerVM.selectedPrinter?.model ?? ""
        let printer = config.printer ?? ""
        let multiCapable =
            Self.extruderCount(for: printer) > 1
                || model.range(of: "Carbon 2", options: .caseInsensitive) != nil
                || model.range(of: "CC2", options: .caseInsensitive) != nil
                || printer.range(of: "Carbon 2", options: .caseInsensitive) != nil
        if multiCapable { return true }
        let isCarbon1 =
            (model.range(of: "Centauri Carbon", options: .caseInsensitive) != nil && !model.contains("2"))
                || (printer.range(of: "Centauri Carbon", options: .caseInsensitive) != nil && !printer.contains("2"))
        let isMoonraker = printerVM.selectedPrinter?.localProtocol == .moonraker
        return (isCarbon1 || isMoonraker) && printSetupMaterials.contains { $0.trayId != nil }
    }

    /// `isMultiColourActive()` - the model is multi-colour, the switch is on, and the printer can do it.
    func isMultiColourActive() -> Bool {
        modelFilamentInfo?.isMultiColour == true && multiColourEnabled && amsCapablePrinter()
    }

    /// `reportedPrinterTrays()` - every Canvas/AMS tray the selected printer reports, sorted.
    func reportedPrinterTrays() -> [LoadedTray] {
        guard let selected = printerVM.selectedPrinter else { return [] }
        return printerVM.filament(for: selected)?.trays ?? []
    }

    /// `activeMultiColourAssignments()` - the resolved model-filament → spool table the mapping layer
    /// produces for the current file, printer and overrides.
    func activeMultiColourAssignments() -> [ResolvedFilamentAssignment] {
        guard let info = modelFilamentInfo, isMultiColourActive() else { return [] }
        let compatible = filamentProfiles
        let fallback = config.filament ?? compatible.first ?? ""
        return MultiColourMapping.resolveAssignments(
            modelFilaments: info.filaments,
            reportedTrays: reportedPrinterTrays(),
            compatiblePresets: compatible,
            overrides: amsSlotOverrides,
            fallbackPreset: fallback,
            trayProfileOverride: { [printer = config.printer ?? "", picks = spoolProfileOverrides] tray in
                picks[Self.spoolProfileKey(printer: printer, trayId: tray.trayId, canvasId: tray.canvasId,
                                           type: tray.type.isEmpty ? tray.name : tray.type)]
            }
        )
    }

    /// `setMultiColourEnabled(_:)` (`multi_colour_mode_toggled`)
    func setMultiColourEnabled(_ enabled: Bool) {
        multiColourEnabled = enabled
        UserDefaults.standard.set(enabled, forKey: Prefs.multiColour)
    }

    /// `setAmsSlotForModelFilament(modelIndex:slot:)` (`ams_slot_mapped`) - one row of the mapping.
    func setAmsSlotForModelFilament(_ modelIndex: Int, slot: FilamentSlot) {
        amsSlotOverrides[modelIndex] = slot
    }

    /// `autoMatchAmsSlots()` - drop every override and let the mapping match colours again.
    func autoMatchAmsSlots() {
        amsSlotOverrides = [:]
    }

    /// `setModelFilamentInfo(_:)` / `updateModelFilamentInfo(json)` - the file's declared filaments.
    func setModelFilamentInfo(_ info: ModelFilamentInfo?) {
        modelFilamentInfo = info
    }

    func updateModelFilamentInfo(json: String?, triExtruders: [Int]? = nil) {
        guard let json, !json.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            modelFilamentInfo = nil
            return
        }
        modelFilamentInfo = MultiColourMapping.parseInspectJson(json, triExtruders: triExtruders)
    }

    // MARK: - The Advanced sheet's overrides (AppViewModel.kt:1181-1441)

    /// `updateConfig(next)` - the single write path every config mutation goes through.
    func updateConfig(_ next: SliceConfig) {
        config = next
        let d = UserDefaults.standard
        d.set(next.supportEnabled, forKey: Prefs.supportEnabled)
        d.set(next.supportStyle, forKey: Prefs.supportStyle)
        d.set(next.supportOnPlateOnly, forKey: Prefs.supportOnPlateOnly)
        d.set(next.adhesion, forKey: Prefs.adhesion)
        d.set(next.seamPosition, forKey: Prefs.seamPosition)
        d.set(next.ironing, forKey: Prefs.ironing)
        if let nt = next.nozzleTemp { d.set(nt, forKey: Prefs.nozzleTemp) } else { d.removeObject(forKey: Prefs.nozzleTemp) }
        if let bt = next.bedTemp { d.set(bt, forKey: Prefs.bedTemp) } else { d.removeObject(forKey: Prefs.bedTemp) }
        if let m = next.flushMultiplier { d.set(m, forKey: Prefs.flushMultiplier) } else { d.removeObject(forKey: Prefs.flushMultiplier) }
        if let pairs = encodeFlushPairs(next.flushPairs) { d.set(pairs, forKey: Prefs.flushPairs) } else { d.removeObject(forKey: Prefs.flushPairs) }
    }

    func setLayerHeight(_ value: Float?) { mutate { $0.layerHeight = value } }
    func setWallLoops(_ value: Int?) { mutate { $0.wallLoops = value } }
    func setTopShellLayers(_ value: Int?) { mutate { $0.topShellLayers = value } }
    func setBottomShellLayers(_ value: Int?) { mutate { $0.bottomShellLayers = value } }
    func setInfillDensity(_ value: Int?) { mutate { $0.infillDensity = value } }
    func setInfillPattern(_ value: String?) { mutate { $0.infillPattern = value } }
    func setAdhesion(_ value: String) { mutate { $0.adhesion = value } }
    func setBrimWidth(_ value: Int?) { mutate { $0.brimWidth = value } }
    func setSeamPosition(_ value: String) { mutate { $0.seamPosition = value } }
    func setIroning(_ value: Bool) { mutate { $0.ironing = value } }
    func setSupportEnabled(_ value: Bool) { mutate { $0.supportEnabled = value } }
    func setSupportStyle(_ value: String) { mutate { $0.supportStyle = value } }
    func setSupportOnPlateOnly(_ value: Bool) { mutate { $0.supportOnPlateOnly = value } }
    func setSupportThresholdAngle(_ value: Int?) { mutate { $0.supportThresholdAngle = value } }
    func setSupportZDistance(_ value: Float?) { mutate { $0.supportZDistance = value } }
    func setWallSpeed(_ value: Int?) { mutate { $0.wallSpeed = value } }
    func setInfillSpeed(_ value: Int?) { mutate { $0.infillSpeed = value } }
    func setTravelSpeed(_ value: Int?) { mutate { $0.travelSpeed = value } }
    func setNozzleTemp(_ value: Int?) {
        mutate { $0.nozzleTemp = value.map { min(max($0, TemperatureBounds.sliceNozzleMin), TemperatureBounds.nozzleMax) } }
    }
    func setBedTemp(_ value: Int?) {
        mutate { $0.bedTemp = value.map { min(max($0, TemperatureBounds.bedMin), TemperatureBounds.bedMax) } }
    }
    /// 1.0 (or less) clears the override, so the computed flush volumes apply unscaled.
    func setFlushMultiplier(_ value: Float?) { mutate { $0.flushMultiplier = value.flatMap { $0 > 1.0 ? $0 : nil } } }

    /// Edit one flush pair (mm³); nil puts the pair back on the computed volume.
    func setFlushPair(from fromHex: String, to toHex: String, volume: Int?) {
        guard let key = flushPairKey(fromHex, toHex) else { return }
        mutate {
            if let volume { $0.flushPairs[key] = min(max(volume, 0), maxFlushVolume) } else { $0.flushPairs.removeValue(forKey: key) }
        }
    }

    func clearFlushPairs() { mutate { $0.flushPairs = [:] } }

    /// The filaments the next slice would swap between, resolved with the same printer, filament plan
    /// and colours `startLiveSlice` / `buildSliceOverridesIni` use, or nil when it would print one
    /// filament (nothing to flush) or the colours are unknown.
    func flushSwapSet() -> FlushSwapSet? {
        let multi = activeMultiColourAssignments()
        guard let colours = swapColours(config, multiAssignments: multi) else { return nil }
        let printer = config.printer ?? printerProfiles.first ?? ""
        let primary = (setupMaterial ?? printSetupMaterials.first)?.profile ?? config.filament ?? filamentProfiles.first ?? ""
        guard !printer.isEmpty, !primary.isEmpty else { return nil }
        let plan = sliceFilamentPlan(primary: primary)
        guard plan.names.count == colours.count else { return nil }
        return FlushSwapSet(printer: printer, presets: plan.names, colours: colours)
    }

    /// The volumes the engine computes for `set` before edits (row = from, column = to), off the main actor.
    func computedFlushMatrix(_ set: FlushSwapSet) async -> [[Int]]? {
        await Task.detached(priority: .userInitiated) {
            SliceEngine.computeFlushMatrix(printerName: set.printer, filamentNames: set.presets, colours: set.colours)
        }.value
    }

    /// Lightweight pre-slice estimate of whether the prime tower fits beside the placed model
    /// (runs in < 1 ms without re-parsing the 3MF). Returns nil when presets or mesh are unavailable.
    func checkPrimeTowerFit() async -> SliceEngine.PrimeTowerFit? {
        guard let mesh else { return nil }
        guard let set = flushSwapSet() else { return SliceEngine.PrimeTowerFit(status: .ok) }
        let t = modelTransform
        let parts = mesh.partsForRendering
        let placedPoses: [ModelTransform]? = {
            guard let poses = partPoses, poses.count == parts.count, parts.count > 1 else { return nil }
            return poses
        }()
        let allowModelShift = self.allowModelShift
        let modelW: Float
        let modelD: Float
        let modelH: Float
        let offsetX: Float
        let offsetY: Float
        if let placedPoses {
            let included = parts.indices.map { !partsSkipped.contains($0) }
            guard let b = PartPlacement.unionBounds(parts, placedPoses, included: included) else { return nil }
            modelW = b.maxX - b.minX
            modelD = b.maxY - b.minY
            modelH = PartPlacement.printedHeightMm(parts, placedPoses, skipped: partsSkipped)
            // The layout is not centred on the plate in general; the check needs where it sits.
            offsetX = (b.minX + b.maxX) / 2
            offsetY = (b.minY + b.maxY) / 2
        } else {
            let ext = t.extents((mesh.maxX - mesh.minX) / 2, (mesh.maxY - mesh.minY) / 2, (mesh.maxZ - mesh.minZ) / 2)
            modelW = ext[0] * 2
            modelD = ext[1] * 2
            modelH = ext[2] * 2
            offsetX = t.offsetX
            offsetY = t.offsetY
        }
        let process = setupProcess ?? printSetupProcess(tier: setupQuality) ?? ""
        let overrides = buildSliceOverridesIni(printerName: set.printer)

        return await Task.detached(priority: .userInitiated) {
            SliceEngine.checkPrimeTowerFit(
                printerName: set.printer,
                filamentNames: set.presets,
                processName: process,
                overridesIni: overrides,
                multiColour: true,
                modelW: modelW,
                modelD: modelD,
                modelH: modelH,
                modelOffsetX: offsetX,
                modelOffsetY: offsetY,
                allowModelShift: allowModelShift
            )
        }.value
    }

    /// The `filament_colour` entries `buildSliceOverridesIni` writes for a swapping slice, in tool
    /// order: the flush editor keys its pairs by these. Nil for a one-filament slice, or a support
    /// slice with no colour for either spool (the slice writes none and the presets' colours apply).
    private func swapColours(_ cfg: SliceConfig, multiAssignments: [ResolvedFilamentAssignment]) -> [String]? {
        if multiAssignments.count > 1 {
            return multiAssignments.map { MultiColourMapping.normalizeHex($0.spoolColorHex) ?? "#26A69A" }
        }
        let dualSupport = cfg.supportEnabled && (cfg.supportFilamentPreset?.isEmpty == false)
        guard dualSupport else { return nil }
        func normHex(_ raw: String?) -> String? {
            guard let raw, !raw.isEmpty else { return nil }
            return raw.hasPrefix("#") ? raw : "#\(raw)"
        }
        let modelC = normHex(cfg.filamentColor)
        let supportC = normHex(cfg.supportFilamentColor)
        if modelC == nil && supportC == nil { return nil }
        return [modelC ?? "#26A69A", supportC ?? "#B0BEC5"]
    }

    /// `setSupportMaterial(MaterialOption?)` - the spool support prints with.
    func setSupportMaterial(_ option: MaterialOption?) {
        mutate {
            if let option {
                $0.supportFilament = "2"
                $0.supportFilamentPreset = option.profile
                $0.supportFilamentColor = option.colorHex
                $0.supportFilamentTrayId = option.trayId
                $0.supportFilamentCanvasId = option.canvasId
            } else {
                $0.supportFilament = nil
                $0.supportFilamentPreset = nil
                $0.supportFilamentColor = nil
                $0.supportFilamentTrayId = nil
                $0.supportFilamentCanvasId = nil
            }
        }
    }

    /// `setSupportInterfaceOnly(_:)` - "Interface only" vs "Full support".
    func setSupportInterfaceOnly(_ value: Bool) {
        mutate { $0.supportInterfaceOnly = value }
    }

    /// `resetOverrides(vm)` (`AdvancedSettings.kt:393`) - back to "the preset decides everything".
    /// Support stays as it was: switching it is a decision, not a default to clear.
    var customPresets: [CustomSlicePreset] { customPresetStore.presets }

    func saveCustomPreset(name: String) {
        customPresetStore.save(name: name, config: config)
    }

    func applyCustomPreset(_ preset: CustomSlicePreset) {
        updateConfig(preset.applied(to: config))
    }

    func deleteCustomPreset(_ preset: CustomSlicePreset) {
        customPresetStore.delete(preset.id)
    }

    func resetOverrides() {
        let style = config.supportStyle
        setLayerHeight(nil)
        setWallLoops(nil)
        setTopShellLayers(nil)
        setBottomShellLayers(nil)
        setInfillDensity(nil)
        setInfillPattern(nil)
        setAdhesion("auto")
        setBrimWidth(nil)
        setSeamPosition("aligned")
        setIroning(false)
        setWallSpeed(nil)
        setInfillSpeed(nil)
        setTravelSpeed(nil)
        setNozzleTemp(nil)
        setBedTemp(nil)
        setFlushMultiplier(nil)
        clearFlushPairs()
        setSupportStyle(style)
    }

    /// One mutation of the config, applied through the single write path.
    private func mutate(_ body: (inout SliceConfig) -> Void) {
        var next = config
        body(&next)
        updateConfig(next)
    }

    // MARK: - Poses (AppViewModel.kt:366-470)

    /// `setModelTransform(_:)` - the pose the preview accepted for a model with no part table.
    func setModelTransform(_ transform: ModelTransform) {
        modelTransform = transform
    }

    /// `resetModelTransform()` (AppViewModel.kt:390)
    func resetModelTransform() {
        modelTransform = ModelTransform()
        clearPartPoses()
    }

    /// `arrangeParts(plateW, plateH)` (AppViewModel.kt:415)
    func arrangeParts(plateW: Float, plateH: Float) {
        guard let mesh, mesh.parts.count >= 2 else { return }
        let existing = partPoses.flatMap { $0.count == mesh.parts.count ? $0 : nil }
        let active = Set(mesh.parts.indices.filter { !partsSkipped.contains($0) })
        partsUserPlaced = false
        if !active.isEmpty && active.count < mesh.parts.count {
            partPoses = PartPlacement.packedSubsetPoses(mesh.parts, includedIndices: active, plateW: plateW, plateH: plateH, currentPoses: existing)
                ?? PartPlacement.centerPartsOnPlate(mesh.parts, includedIndices: active, plateW: plateW, plateH: plateH, currentPoses: existing)
        } else {
            partPoses = PartPlacement.defaultPoses(mesh, plateW: plateW, plateH: plateH)
        }
    }

    /// Switches which build plate of a multi-plate `.3mf` is active (passing `nil` includes all parts).
    func selectModelPlate(_ plateIndex: Int?, plateW: Float, plateH: Float) {
        guard let mesh, modelPlates.count >= 2, mesh.parts.count >= 2 else { return }
        guard let plateIndex else {
            selectedPlateIndex = nil
            partsSkipped = []
            selectedPart = 0
            arrangeParts(plateW: plateW, plateH: plateH)
            return
        }
        guard modelPlates.indices.contains(plateIndex) else { return }
        let plate = modelPlates[plateIndex]
        selectedPlateIndex = plateIndex
        partsSkipped = Set(mesh.parts.indices.filter { !plate.partIndices.contains($0) })
        selectedPart = plate.partIndices.min() ?? 0
        let existing = partPoses.flatMap { $0.count == mesh.parts.count ? $0 : nil }
        partsUserPlaced = false
        partPoses = PartPlacement.centerPartsOnPlate(
            mesh.parts,
            includedIndices: plate.partIndices,
            plateW: plateW,
            plateH: plateH,
            currentPoses: existing
        )
    }

    /// Computes & persists the next plate action when starting a print of a multi-plate `.3mf`.
    func recordNextPlateForActivePrint() {
        let next = NextPlateStore.computeNext(
            modelPath: modelPath,
            plates: modelPlates,
            currentPlateIndex: selectedPlateIndex
        )
        nextPlateAfterPrint = next
        NextPlateStore.save(next)
    }

    /// Reopens the multi-plate `.3mf` with the next plate pre-selected.
    func openNextPlateAfterPrint() {
        guard let next = nextPlateAfterPrint,
              FileManager.default.fileExists(atPath: next.modelPath)
        else { return }
        pendingInitialPlateIndex = next.nextPlateIndex
        clearNextPlate()
        if home.modelPath == next.modelPath, modelPlates.indices.contains(next.nextPlateIndex) {
            let vol = Self.printVolume(for: config.printer ?? "")
                ?? PrintVolume(width: 256, depth: 256, height: 256)
            pendingInitialPlateIndex = nil
            selectModelPlate(next.nextPlateIndex, plateW: vol.width, plateH: vol.depth)
        } else {
            home.selectModel(at: URL(fileURLWithPath: next.modelPath))
        }
    }

    func clearNextPlate() {
        nextPlateAfterPrint = nil
        NextPlateStore.clear()
    }

    /// Applies embedded `.3mf` project print settings (`AppViewModel.kt:4040`).
    func applyProjectPrintSettings(_ ps: ProjectPrintSettings) {
        mutate { cfg in
            cfg.supportEnabled = ps.supportEnabled ?? false
            cfg.supportStyle = ps.supportStyle ?? "grid"
            cfg.layerHeight = ps.layerHeight
            cfg.wallLoops = ps.wallLoops
            cfg.topShellLayers = ps.topShellLayers
            cfg.bottomShellLayers = ps.bottomShellLayers
            cfg.infillDensity = ps.infillDensity
            cfg.infillPattern = ps.infillPattern
            cfg.adhesion = ps.adhesion ?? "auto"
            cfg.brimWidth = ps.brimWidth.map { Int($0) }
            cfg.seamPosition = ps.seamPosition ?? "aligned"
            cfg.ironing = ps.ironing ?? false
            cfg.supportOnPlateOnly = ps.supportOnPlateOnly ?? false
            cfg.supportThresholdAngle = ps.supportThresholdAngle
            cfg.supportZDistance = ps.supportZDistance
            cfg.wallSpeed = ps.wallSpeed
            cfg.infillSpeed = ps.infillSpeed
            cfg.travelSpeed = ps.travelSpeed
        }
        if let rawBed = ps.bedType {
            if rawBed.localizedCaseInsensitiveContains("textured") {
                setSetupPlate("Textured")
            } else if rawBed.localizedCaseInsensitiveContains("smooth")
                || rawBed.localizedCaseInsensitiveContains("high temp")
                || rawBed.localizedCaseInsensitiveContains("engineering")
                || rawBed.localizedCaseInsensitiveContains("cool") {
                setSetupPlate("Smooth")
            }
        }
    }

    /// `setPartPose(_:_:)` - pose one piece.
    func setPartPose(_ index: Int, _ pose: ModelTransform) {
        guard var poses = partPoses ?? mesh.map({ Self.defaultPoses(for: $0, plateW: 256, plateH: 256) }),
              poses.indices.contains(index)
        else { return }
        if poses[index].offsetX != pose.offsetX || poses[index].offsetY != pose.offsetY {
            partsUserPlaced = true
        }
        poses[index] = pose
        partPoses = poses
    }

    /// `selectPart(_:)` (AppViewModel.kt:458)
    func selectPart(_ index: Int) {
        selectedPart = index
        if let poses = partPoses, poses.indices.contains(index) {
            modelTransform = poses[index]
        }
    }

    /// `setPartPrinted(_:_:)` (AppViewModel.kt:437)
    func setPartPrinted(_ index: Int, _ printed: Bool) {
        guard let mesh, mesh.parts.indices.contains(index) else { return }
        var next = partsSkipped
        if printed { next.remove(index) } else { next.insert(index) }
        partsSkipped = next
    }

    /// `setAllPartsPrinted(_:)` (AppViewModel.kt:452)
    func setAllPartsPrinted(_ printed: Bool) {
        guard let mesh, !mesh.parts.isEmpty else { return }
        partsSkipped = printed ? [] : Set(mesh.parts.indices)
    }

    /// `clearPartPoses()` (AppViewModel.kt:463)
    func clearPartPoses() {
        partPoses = nil
        partsUserPlaced = false
        partsSkipped = []
        selectedPart = 0
    }

    /// `defaultPoses(mesh, plateW, plateH)` (`model/MeshPart.kt`)
    static func defaultPoses(for mesh: MeshData, plateW: Float, plateH: Float) -> [ModelTransform] {
        PartPlacement.defaultPoses(mesh, plateW: plateW, plateH: plateH)
    }

    // MARK: - 3D text stamps (AppViewModel.kt:386-568)

    @discardableResult
    func addTextStampFromHit(_ hit: SurfaceHit, defaultText: String = "TEXT", suggestedSizeMm: Float = 10) -> TextStamp {
        var stamp = TextStamp(id: nextTextStampId)
        nextTextStampId += 1
        stamp.partIndex = hit.partIndex
        stamp.text = defaultText
        stamp.fontId = TextFont.defaultId
        stamp.sizeMm = min(max(suggestedSizeMm, TextStamp.minSizeMm), 28)
        stamp.depthMm = 1.0
        stamp.mode = .engrave
        Self.applyHit(hit, to: &stamp)
        textStamps.append(stamp)
        selectedTextStampId = stamp.id
        rebuildTextStampMesh(stamp, debounceMs: 0)
        return stamp
    }

    func moveTextStampToHit(_ id: Int64, _ hit: SurfaceHit) {
        updateTextStamp(id) {
            Self.applyHit(hit, to: &$0)
            $0.shiftU = 0
            $0.shiftV = 0
        }
    }

    func updateTextStamp(_ id: Int64, _ transform: (inout TextStamp) -> Void) {
        guard let index = textStamps.firstIndex(where: { $0.id == id }) else { return }
        let prev = textStamps[index]
        var next = prev
        transform(&next)
        guard next != prev else { return }
        textStamps[index] = next
        // Everything but the filament changes the mesh: the text is wrapped onto the surface under
        // it, so moving, turning or nudging it reshapes it as well.
        var sameButFilament = prev
        sameButFilament.extruder = next.extruder
        if sameButFilament != next {
            rebuildTextStampMesh(next, debounceMs: 45)
        }
    }

    func selectTextStamp(_ id: Int64?) {
        selectedTextStampId = id
    }

    func removeTextStamp(_ id: Int64) {
        textMeshTasks.removeValue(forKey: id)?.cancel()
        textStamps.removeAll { $0.id == id }
        textMeshes.removeValue(forKey: id)
        textFits.removeValue(forKey: id)
        if selectedTextStampId == id {
            selectedTextStampId = textStamps.last?.id
        }
    }

    func clearTextStamps() {
        textMeshTasks.values.forEach { $0.cancel() }
        textMeshTasks.removeAll()
        let hadStamps = !textStamps.isEmpty || !textMeshes.isEmpty
        textStamps = []
        textMeshes = [:]
        textFits = [:]
        selectedTextStampId = nil
        if hadStamps {
            let builder = textPreviewBuilder
            Task.detached { await builder.clearSurface() }
        }
    }

    /// World-space Z of the direction `stamp`'s letters stick out in, under the current pose.
    func textStampWorldNormalZ(_ stamp: TextStamp) -> Float? {
        let pose: ModelTransform
        if let poses = partPoses, poses.indices.contains(stamp.partIndex) {
            pose = poses[stamp.partIndex]
        } else {
            pose = modelTransform
        }
        return TextFitAdvice.worldNormalZ(stamp: stamp, poseLinearRowMajor: pose.matrix3())
    }

    /// Fit warnings per stamp id, as the Text panel lists them.
    func textWarnings() -> [Int64: [TextFitWarning]] {
        var out: [Int64: [TextFitWarning]] = [:]
        for stamp in textStamps {
            out[stamp.id] = TextFitAdvice.warnings(
                stamp: stamp,
                fit: textFits[stamp.id],
                worldNormalZ: textStampWorldNormalZ(stamp)
            )
        }
        return out
    }

    /// Text problems that would visibly ruin the print (an engraving through the wall, raised letters
    /// the model would stand on, text mostly off its face): asked about before slicing, because the
    /// warnings in the Text panel are easy to miss once the panel is closed. `PrintSetupScreen.kt:156`.
    func blockingTextWarnings() -> [String] {
        textStamps.flatMap { stamp in
            TextFitAdvice.warnings(stamp: stamp, fit: textFits[stamp.id], worldNormalZ: textStampWorldNormalZ(stamp))
                .filter(\.blocking)
                .map { "\"\(stamp.text)\": \($0.message)" }
        }
    }

    /// Posed overlay draws for the stamps on `mesh` (`ModelPreviewView.setTextOverlays`): the
    /// emboss filament colours are the spool colours of the active multi-colour assignments.
    func textOverlays(mesh: MeshData, poses: [ModelTransform], volume: PrintVolume) -> [TextOverlay3D] {
        guard !textStamps.isEmpty else { return [] }
        return TextOverlayGeometry.overlays(
            mesh: mesh,
            poses: poses,
            skipped: partsSkipped,
            volume: volume,
            stamps: textStamps,
            meshes: textMeshes,
            revisions: textMeshRevisions,
            selectedId: selectedTextStampId,
            modelColorHex: config.filamentColor ?? "#D94F3D",
            filamentPaletteHex: activeMultiColourAssignments().map(\.spoolColorHex)
        )
    }

    /// Hand the current stamps to the engine for the slice about to start (`PackedTextModifiers`).
    func applyTextModifiersForSlice() {
        SliceEngine.setTextModifiers(textStamps)
        let active = textStamps.filter { !$0.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
        if !active.isEmpty {
            FirebaseTelemetry.logEvent(
                "slice_with_text",
                parameters: [
                    "stamp_count": String(active.count),
                    "has_engrave": String(active.contains { $0.isEngrave }),
                    "has_emboss": String(active.contains { !$0.isEngrave }),
                ]
            )
        }
    }

    /// Where `stamp` sits on the loaded preview mesh, in the frame the preview draws it in: its
    /// part's pivot and triangles when it belongs to one, else the whole mesh.
    private func textPlacement(for stamp: TextStamp, mesh: MeshData) -> SliceEngine.TextPlacement {
        let matrix = stamp.localCenteredMatrix()
        if partPoses != nil, mesh.parts.indices.contains(stamp.partIndex) {
            let part = mesh.parts[stamp.partIndex]
            return SliceEngine.TextPlacement(
                localMatrix: matrix,
                pivotX: (part.minX + part.maxX) / 2,
                pivotY: (part.minY + part.maxY) / 2,
                pivotZ: (part.minZ + part.maxZ) / 2,
                indexOffset: part.indexOffset,
                indexCount: part.indexCount
            )
        }
        return SliceEngine.TextPlacement(
            localMatrix: matrix,
            pivotX: mesh.centerX,
            pivotY: mesh.centerY,
            pivotZ: mesh.centerZ,
            indexOffset: 0,
            indexCount: -1
        )
    }

    private func rebuildTextStampMesh(_ stamp: TextStamp, debounceMs: UInt64) {
        textMeshTasks.removeValue(forKey: stamp.id)?.cancel()
        if stamp.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            textMeshes.removeValue(forKey: stamp.id)
            textFits.removeValue(forKey: stamp.id)
            return
        }
        let surface = mesh
        let generation = meshGeneration
        let placement = surface.map { textPlacement(for: stamp, mesh: $0) }
        let builder = textPreviewBuilder
        textMeshTasks[stamp.id] = Task { [weak self] in
            if debounceMs > 0 {
                try? await Task.sleep(nanoseconds: debounceMs * 1_000_000)
                if Task.isCancelled { return }
            }
            let built = await builder.build(stamp: stamp, surface: surface, generation: generation, placement: placement)
            guard let self, !Task.isCancelled, self.textStamps.contains(where: { $0.id == stamp.id }) else { return }
            if let built {
                self.textMeshRevisionCounter += 1
                self.textMeshRevisions[stamp.id] = self.textMeshRevisionCounter
                self.textMeshes[stamp.id] = built.mesh
            } else {
                self.textMeshes.removeValue(forKey: stamp.id)
            }
            if let fit = built?.fit {
                self.textFits[stamp.id] = fit
            } else {
                self.textFits.removeValue(forKey: stamp.id)
            }
        }
    }

    private static func applyHit(_ hit: SurfaceHit, to stamp: inout TextStamp) {
        stamp.partIndex = hit.partIndex
        stamp.originX = hit.originX
        stamp.originY = hit.originY
        stamp.originZ = hit.originZ
        stamp.rightX = hit.rightX
        stamp.rightY = hit.rightY
        stamp.rightZ = hit.rightZ
        stamp.upX = hit.upX
        stamp.upY = hit.upY
        stamp.upZ = hit.upZ
        stamp.normalX = hit.normalX
        stamp.normalY = hit.normalY
        stamp.normalZ = hit.normalZ
    }

    // MARK: - Print volume and nozzle metadata (PrintSetupScreen.kt:1147-1224, AppViewModel.kt:2384-2460)

    /// Cached machine metadata (bed volume + extruder count) parsed across ALL bundled vendor
    /// directories under `profiles/*/machine/**/*.json`, resolving OrcaSlicer `inherits` chains.
    private struct BundledMachineMetadata: Sendable {
        let volume: PrintVolume?
        let extruderCount: Int
    }

    private static let bundledMachineMetadata: [String: BundledMachineMetadata] = {
        var result: [String: BundledMachineMetadata] = [
            "cc1-0.4xnozzle": BundledMachineMetadata(volume: PrintVolume(width: 256, depth: 256, height: 256), extruderCount: 1),
            "cc1-0.4+0.4nozzle": BundledMachineMetadata(volume: PrintVolume(width: 256, depth: 256, height: 256), extruderCount: 4),
        ]
        guard let resDir = SliceEngine.bundledResourcesDirectory() else { return result }
        let profilesRoot = resDir.appendingPathComponent("profiles", isDirectory: true)
        let fm = FileManager.default
        guard let vendorEntries = try? fm.contentsOfDirectory(
            at: profilesRoot,
            includingPropertiesForKeys: [.isDirectoryKey],
            options: [.skipsHiddenFiles]
        ) else { return result }

        for vendorURL in vendorEntries {
            let machineDir = vendorURL.appendingPathComponent("machine", isDirectory: true)
            var isDir: ObjCBool = false
            guard fm.fileExists(atPath: machineDir.path, isDirectory: &isDir), isDir.boolValue,
                  let enumerator = fm.enumerator(at: machineDir, includingPropertiesForKeys: nil) else { continue }

            var rawByName: [String: [String: Any]] = [:]
            for case let fileURL as URL in enumerator where fileURL.pathExtension.lowercased() == "json" {
                guard let data = try? Data(contentsOf: fileURL),
                      let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                      let name = obj["name"] as? String else { continue }
                rawByName[name] = obj
            }

            func resolve(_ name: String, key: String, depth: Int = 0) -> Any? {
                guard depth < 12, let obj = rawByName[name] else { return nil }
                if let val = obj[key] { return val }
                if let parent = obj["inherits"] as? String {
                    return resolve(parent, key: key, depth: depth + 1)
                }
                return nil
            }

            for (name, _) in rawByName {
                var volume: PrintVolume? = nil
                if let area = resolve(name, key: "printable_area") as? [String], !area.isEmpty {
                    var minX: Float = .greatestFiniteMagnitude
                    var minY: Float = .greatestFiniteMagnitude
                    var maxX: Float = -.greatestFiniteMagnitude
                    var maxY: Float = -.greatestFiniteMagnitude
                    for pt in area {
                        let parts = pt.split(whereSeparator: { $0 == "x" || $0 == "X" })
                        if parts.count == 2,
                           let x = Float(parts[0].trimmingCharacters(in: .whitespaces)),
                           let y = Float(parts[1].trimmingCharacters(in: .whitespaces)) {
                            minX = min(minX, x)
                            maxX = max(maxX, x)
                            minY = min(minY, y)
                            maxY = max(maxY, y)
                        }
                    }
                    let hStr = (resolve(name, key: "printable_height") as? String)
                        ?? (resolve(name, key: "printable_height") as? NSNumber)?.stringValue
                        ?? "256"
                    let maxZ = Float(hStr) ?? 256
                    if maxX > minX && maxY > minY && maxZ > 0 {
                        volume = PrintVolume(width: maxX - minX, depth: maxY - minY, height: maxZ)
                    }
                }

                let singleMulti =
                    "\(resolve(name, key: "single_extruder_multi_material") ?? "")" == "1"
                        || "\(resolve(name, key: "support_mms") ?? "")" == "1"
                let nozzleCount = (resolve(name, key: "nozzle_diameter") as? [Any])?.count ?? 1
                let extruders: Int
                if nozzleCount > 1 {
                    extruders = nozzleCount
                } else if singleMulti {
                    extruders = 4
                } else {
                    extruders = 1
                }
                result[normalizeProfileName(name)] = BundledMachineMetadata(volume: volume, extruderCount: extruders)
            }
        }
        return result
    }()

    /// Reads the bundled machine JSON across all vendors (with inheritance resolution) and falls
    /// back to 256×256×256 in callers when unknown.
    static func printVolume(for profile: String) -> PrintVolume? {
        bundledMachineMetadata[Self.normalizeProfileName(profile)]?.volume
    }

    /// Extruder / multi-material count from bundled machine metadata (e.g. 4 for Snapmaker U1 /
    /// Centauri Carbon 2 / AMS, 5 for Prusa XL 5T), with string fallback when metadata is absent.
    static func extruderCount(for profile: String) -> Int {
        let key = Self.normalizeProfileName(profile)
        if let meta = bundledMachineMetadata[key], meta.extruderCount > 1 {
            return meta.extruderCount
        }
        if key.contains("+") || key.contains("carbon 2") || key.contains("cc2") {
            return 4
        }
        if let d = nozzleDiameter(in: key), key.contains("\(d)c nozzle") {
            return 4
        }
        return 1
    }

    /// `supportedNozzleSizes(model)` - the nozzles bundled profiles offer for a model.
    static func nozzleSizes(forModel model: String, in profiles: [String]? = nil) -> [String] {
        let all = profiles ?? stringArray(fromJSON: SliceEngine.printers())
        return PrinterProfileMatcher.nozzleSizesFor(model: model, catalog: all)
    }

    /// `findLocalProfile(model, nozzle)` - the engine profile for a machine + nozzle.
    static func localProfile(forModel model: String, nozzle: String, in profiles: [String]? = nil) -> String? {
        let all = profiles ?? stringArray(fromJSON: SliceEngine.printers())
        return PrinterProfileMatcher.findProfile(model: model, nozzle: nozzle, catalog: all)
    }

    /// `dualizeProfile(profile, model)` (AppViewModel.kt:3227) - the multi-material variant of a profile.
    static func dualizeProfile(_ profile: String, model: String) -> String? {
        let all = stringArray(fromJSON: SliceEngine.printers())
        let resolved = resolveSupportMachineProfile(profile: profile, model: model, availablePresets: all)
        return resolved == profile ? nil : resolved
    }

    // MARK: - Slicing (AppViewModel.kt:3125, :4182-4265)

    /// Full INI overrides assembled from `config`, `setupPlate`, multi-colour assignments, and
    /// printer protocol — matching Android `AppViewModel.kt:4182-4265` field for field.
    /// The engine's filament preset bundle for a slice (`AppViewModel.startSlice` `filamentArray`):
    /// one preset per model colour for a multi-colour print, model + support for dual-material
    /// support, otherwise just the model filament.
    func sliceFilamentPlan(primary: String) -> (names: [String], multiColour: Bool) {
        let cfg = config
        let multi = activeMultiColourAssignments()
        let multiColourActive = multi.count > 1
        if multiColourActive {
            return (multi.map { $0.preset.isEmpty ? primary : $0.preset }, true)
        }
        let dualSupport = cfg.supportEnabled && (cfg.supportFilamentPreset?.isEmpty == false)
        if dualSupport, let support = cfg.supportFilamentPreset {
            return ([primary, support], false)
        }
        return ([primary], false)
    }

    func buildSliceOverridesIni(printerName: String) -> String {
        let cfg = config
        let multiAssignments = activeMultiColourAssignments()
        let multiColourActive = multiAssignments.count > 1
        let dualSupport = cfg.supportEnabled && (cfg.supportFilamentPreset?.isEmpty == false) && !multiColourActive

        var lines: [String] = []

        if cfg.supportEnabled {
            lines.append("enable_support=1")
            if cfg.supportStyle == "trees" {
                lines.append("support_type=tree(auto)")
                lines.append("support_style=organic")
                lines.append("tree_support_branch_distance_organic=2")
                lines.append("tree_support_branch_distance=2.5")
                lines.append("tree_support_wall_count=1")
                lines.append("tree_support_top_rate=20%")
                lines.append("tree_support_auto_brim=0")
            } else {
                lines.append("support_type=normal(auto)")
                if cfg.supportStyle == "snug" {
                    lines.append("support_style=snug")
                }
            }
            if dualSupport {
                let sup = buildSupportFilamentOverrides(interfaceOnly: cfg.supportInterfaceOnly)
                    .trimmingCharacters(in: .newlines)
                if !sup.isEmpty { lines.append(sup) }
            } else {
                lines.append("support_filament=0")
                lines.append("support_interface_filament=0")
            }
            if let angle = cfg.supportThresholdAngle {
                lines.append("support_threshold_angle=\(angle)")
            }
            if let zDist = cfg.supportZDistance {
                lines.append("support_top_z_distance=\(zDist)")
                lines.append("support_bottom_z_distance=\(zDist)")
            }
            if cfg.supportOnPlateOnly {
                lines.append("support_on_build_plate_only=1")
            }
        } else {
            lines.append("enable_support=0")
        }

        if multiColourActive {
            let mc = MultiColourMapping.buildIniOverrides(
                multiAssignments,
                singleNozzle: true
            ).trimmingCharacters(in: .newlines)
            if !mc.isEmpty { lines.append(mc) }
        } else {
            func normHex(_ raw: String?) -> String? {
                guard let raw, !raw.isEmpty else { return nil }
                return raw.hasPrefix("#") ? raw : "#\(raw)"
            }
            let modelC = normHex(cfg.filamentColor)
            let supportC = dualSupport ? normHex(cfg.supportFilamentColor) : nil
            if dualSupport && (modelC != nil || supportC != nil) {
                let m = modelC ?? "#26A69A"
                let s = supportC ?? "#B0BEC5"
                lines.append("filament_colour=\(m);\(s)")
                lines.append("filament_multi_colour=\(m);\(s)")
            } else if let modelC {
                lines.append("filament_colour=\(modelC)")
                lines.append("filament_multi_colour=\(modelC)")
            }
        }

        if let lh = cfg.layerHeight { lines.append("layer_height=\(lh)") }
        if let wl = cfg.wallLoops { lines.append("wall_loops=\(wl)") }
        if let ts = cfg.topShellLayers { lines.append("top_shell_layers=\(ts)") }
        if let bs = cfg.bottomShellLayers { lines.append("bottom_shell_layers=\(bs)") }
        if let inf = cfg.infillDensity { lines.append("sparse_infill_density=\(inf)%") }
        if let pat = cfg.infillPattern { lines.append("sparse_infill_pattern=\(pat)") }

        let adhesion = buildAdhesionOverrides(adhesion: cfg.adhesion, brimWidth: cfg.brimWidth)
            .trimmingCharacters(in: .newlines)
        if !adhesion.isEmpty { lines.append(adhesion) }

        lines.append("seam_position=\(cfg.seamPosition)")
        lines.append("ironing_type=\(cfg.ironing ? "top" : "no ironing")")

        if let ws = cfg.wallSpeed {
            lines.append("outer_wall_speed=\(ws)")
            lines.append("inner_wall_speed=\(ws)")
        }
        if let ispd = cfg.infillSpeed { lines.append("sparse_infill_speed=\(ispd)") }
        if let tspd = cfg.travelSpeed { lines.append("travel_speed=\(tspd)") }

        let activeFilamentCount = multiColourActive ? multiAssignments.count : (dualSupport ? 2 : 1)
        let temps = buildTemperatureOverrides(
            nozzleTemp: cfg.nozzleTemp,
            bedTemp: cfg.bedTemp,
            filamentCount: activeFilamentCount
        ).trimmingCharacters(in: .newlines)
        if !temps.isEmpty { lines.append(temps) }

        let flush = buildFlushOverrides(multiplier: cfg.flushMultiplier, swapsFilament: multiColourActive || dualSupport)
            .trimmingCharacters(in: .newlines)
        if !flush.isEmpty { lines.append(flush) }
        if let colours = swapColours(cfg, multiAssignments: multiAssignments) {
            let matrix = buildFlushMatrixOverride(colours: colours, pairs: cfg.flushPairs)
                .trimmingCharacters(in: .newlines)
            if !matrix.isEmpty { lines.append(matrix) }
        }

        lines.append("curr_bed_type=\(bedType(for: setupPlate))")

        if let sel = printerVM.selectedPrinter, sel.localProtocol == .moonraker {
            let isCosmos = CosmosGcodeOverrides.isCosmosTarget(
                lanProtocol: sel.lanProtocol,
                printerModel: sel.model,
                machineProfile: printerName
            )
            let hasAfc = !reportedPrinterTrays().isEmpty
            let slots = (hasAfc || multiColourActive || dualSupport) ? activePrintSlots() : []
            let filamentCount = multiColourActive ? multiAssignments.count : (dualSupport ? 2 : 1)
            let cosmosIni = CosmosGcodeOverrides.buildIniOverrides(
                isCosmos: isCosmos,
                hasAfc: hasAfc,
                multiColour: multiColourActive,
                dualSupport: dualSupport,
                slots: slots,
                filamentCount: filamentCount
            ).trimmingCharacters(in: .newlines)
            if !cosmosIni.isEmpty { lines.append(cosmosIni) }
        }

        return lines.joined(separator: "\n") + "\n"
    }

    /// Per-extruder hex colours for 3D preview (`[T0, T1, ...]`). Uses each mapped AMS/Canvas spool
    /// colour when multi-colour mapping is active, or the model's authored multi-filament colours.
    func previewExtruderColors(multiAssignments: [ResolvedFilamentAssignment]) -> [String] {
        if !multiAssignments.isEmpty {
            let maxIdx = multiAssignments.map(\.modelIndex).max() ?? 0
            var palette = [String](repeating: config.filamentColor ?? "#D94F3D", count: maxIdx + 1)
            for a in multiAssignments where a.modelIndex >= 0 && a.modelIndex < palette.count {
                let hex = a.spoolColorHex.isEmpty ? a.modelColorHex : a.spoolColorHex
                if !hex.isEmpty { palette[a.modelIndex] = hex }
            }
            return palette
        }
        if let info = modelFilamentInfo, info.isMultiColour {
            return info.filaments.map { $0.colorHex.isEmpty ? (config.filamentColor ?? "#D94F3D") : $0.colorHex }
        }
        return []
    }

    /// Physical AMS/Canvas slot mapping (`slot_map`) to hand to the printer when starting a print.
    /// Mirrors Android `AppViewModel.kt:2317 currentPrintSlots()`.
    func activePrintSlots() -> [PrintSlot] {
        let multi = activeMultiColourAssignments()
        if multi.count > 1 {
            return MultiColourMapping.toPrintSlots(multi)
        }
        let canvas = config.filamentCanvasId ?? 0
        // Local prints default to spool slot 0 when the user never picked a tray.
        guard let trayId = config.filamentTrayId ?? (selectedPrinter?.isLocal == true ? 0 : nil) else {
            return []
        }
        var slots: [PrintSlot] = [
            PrintSlot(t: 0, canvasId: canvas, trayId: trayId),
        ]
        if config.supportEnabled,
           config.supportFilamentPreset?.isEmpty == false,
           supportMaterialAvailable() {
            slots.append(PrintSlot(
                t: 1,
                canvasId: config.supportFilamentCanvasId ?? canvas,
                trayId: config.supportFilamentTrayId ?? 1
            ))
        }
        return slots
    }

    /// The native slice call this screen would start: the selected presets plus every override, exactly
    /// as `startSlice()` assembles them.
    var nativeSliceArguments: [String] {
        let printerName = config.printer ?? ""
        return [
            printerName,
            printSetupProcess() ?? "",
            config.filament ?? "",
            buildSliceOverridesIni(printerName: printerName),
        ]
    }

    /// `sliceFromSetup()` - commits the current Print setup choices and launches the real native
    /// slicer via `SliceEngine.sliceWithOverrides(...)`.
    @Published private(set) var lastSliceRequest: [String]?
    @Published private(set) var lastSliceOutputPath: String?

    func sliceFromSetup() {
        let process = setupProcess ?? printSetupProcess(tier: setupQuality)
        let selected = setupMaterial ?? printSetupMaterials.first
        if let selected {
            setupMaterial = selected
            mutate {
                $0.filament = selected.profile
                $0.filamentColor = selected.colorHex
                $0.filamentTrayId = selected.trayId
                $0.filamentCanvasId = selected.canvasId
                $0.process = process
            }
        }
        let args = nativeSliceArguments
        lastSliceRequest = args

        guard SliceEngine.isLoaded,
              let modelPath,
              let printerName = config.printer, !printerName.isEmpty,
              let filamentName = config.filament, !filamentName.isEmpty,
              let processName = process, !processName.isEmpty
        else { return }

        SliceEngine.setModelTransform(modelTransform)
        applyTextModifiersForSlice()
        if let mesh, let poses = partPoses,
           let rows = PartPlacement.poseRows(mesh, poses: poses, skipped: partsSkipped) {
            SliceEngine.setPartPoses(rows, rowCount: mesh.partsForRendering.count)
        } else {
            SliceEngine.setPartPoses([], rowCount: 0)
        }

        let outURL = FileManager.default.temporaryDirectory
            .appendingPathComponent("slicepilot_out.gcode")
        let overrides = buildSliceOverridesIni(printerName: printerName)
        let plan = sliceFilamentPlan(primary: filamentName)
        if SliceEngine.sliceWithFilaments(
            modelPath: modelPath,
            printerName: printerName,
            filamentNames: plan.names,
            processName: processName,
            overridesIni: overrides,
            multiColour: plan.multiColour,
            outPath: outURL.path
        ) {
            lastSliceOutputPath = outURL.path
        }
    }

    // MARK: - Navigation (AppViewModel.kt:4502-4506)

    /// `leavePrintSetup()` - return to the home flow and release any model not held by an active print.
    @Published private(set) var leftPrintSetup = false

    func leavePrintSetup() {
        leftPrintSetup = true
        if !home.printJobHoldsModel() {
            home.discardModel()
        }
    }

    // MARK: - Shared string/asset helpers

    static func normalizeProfileName(_ profile: String) -> String {
        profile.trimmingCharacters(in: .whitespaces).lowercased()
    }

    static func friendly(_ profile: String) -> String {
        MaterialOption.friendlyMaterial(profile)
    }

    static func nozzleDiameter(in profile: String) -> String? {
        SliceKit.nozzleDiameter(in: profile)
    }

    /// Parses the JSON string array returned by `SliceEngine.printers()` / `processes()` /
    /// `compatibleFilaments()` (the iOS counterpart of Android's `ui/NativeJson.kt`).
    /// While `SliceCore` is a stub it returns `"{}"`, which cleanly yields `[]`.
    static func stringArray(fromJSON json: String) -> [String] {
        guard let data = json.data(using: .utf8),
              let arr = try? JSONSerialization.jsonObject(with: data) as? [String]
        else { return [] }
        return arr
    }

    static func deduplicate(_ values: [String]) -> [String] {
        var seen = Set<String>()
        return values.filter { seen.insert($0).inserted }
    }
}

/// Serialises the native text work off the main thread: the surface copy (once per model) and each
/// stamp's wrapped preview build share one native surface, so they must not interleave
/// (`AppViewModel.rebuildTextStampMesh` + `textSurfaceMesh`).
private actor TextPreviewBuilder {
    private var surfaceGeneration = -1

    func build(
        stamp: TextStamp,
        surface: MeshData?,
        generation: Int,
        placement: SliceEngine.TextPlacement?
    ) -> SliceEngine.TextPreview? {
        SliceEngine.initializeBundledEngine()
        if generation != surfaceGeneration {
            // Copied once per loaded model, and only once text is actually used.
            SliceEngine.setTextSurface(surface)
            surfaceGeneration = generation
        }
        return SliceEngine.buildTextPreviewMesh(
            text: stamp.text,
            fontId: stamp.fontId,
            sizeMm: stamp.sizeMm,
            depthMm: stamp.depthMm,
            engrave: stamp.isEngrave,
            placement: placement
        )
    }

    func clearSurface() {
        SliceEngine.setTextSurface(nil)
        surfaceGeneration = -1
    }
}
