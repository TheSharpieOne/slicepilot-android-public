import Foundation

// The printer-side value types Home renders, ported from the Kotlin classes they are read out
// of. Case names use Swift's lower-case spelling while `rawValue` keeps the Kotlin spelling, so
// a decoded status payload still compares equal to the name the Android app uses on the wire.

/// `ui/AppViewModel.kt:136 ConnectedPrinter` — the printer the app is connected to right now.
///
/// The Kotlin data class also carries `cloudPrinter` / `lanPrinter` back-references to
/// `cloud/ElegooCloudClient.kt` and `cloud/LanPrintManager.kt`. Those types arrive with the
/// cloud port (Phase 5); until then the Swift copy holds the fields the UI renders plus the
/// printer's identity, and gains the two references without the screens changing.
/// Transport protocol used to talk to a LAN printer (`LanPrintMonitor.kt`).
public enum PrinterProtocol: String, Hashable, Sendable, CaseIterable {
    case cc2Mqtt = "CC2_MQTT"
    case cc1Sdcp = "CC1_SDCP"
    case moonraker = "MOONRAKER"
    case octoprint = "OCTOPRINT"
    case prusalink = "PRUSALINK"
    case flashforge = "FLASHFORGE"
    case crealityWs = "CREALITY_WS"
    case bambuLan = "BAMBU_LAN"
    case anycubicLan = "ANYCUBIC_LAN"

    public var defaultPort: Int {
        switch self {
        case .cc2Mqtt, .cc1Sdcp, .moonraker, .octoprint, .prusalink: return 80
        case .flashforge: return 8898
        case .crealityWs: return 9999
        case .bambuLan: return 8883
        case .anycubicLan: return 18910
        }
    }

    public var displayName: String {
        switch self {
        case .cc2Mqtt: return "Elegoo CC2"
        case .cc1Sdcp: return "Elegoo CC1"
        case .moonraker: return "Klipper / Moonraker"
        case .octoprint: return "OctoPrint"
        case .prusalink: return "PrusaLink"
        case .flashforge: return "FlashForge"
        case .crealityWs: return "Creality OS"
        case .bambuLan: return "Bambu Lab"
        case .anycubicLan: return "Anycubic LAN"
        }
    }
}

public enum CloudProvider: String, Hashable, Codable, Sendable {
    case elegoo = "ELEGOO"
    case bambu = "BAMBU"
}

public struct ConnectedPrinter: Hashable, Identifiable, Sendable {
    public let id: String
    public let name: String

    /// Machine model, e.g. `Centauri Carbon 2` — the string Home's status pill prints when the
    /// name is not usable.
    public let model: String

    public var online: Bool
    public var isLocal: Bool
    public var ip: String?
    public var port: Int
    public var lanProtocol: PrinterProtocol
    public var apiKey: String
    public var cloudProvider: CloudProvider
    public var nozzleDiameter: Float?
    public var modelCode: String

    /// Cloud serial, the key the filament and status maps are actually indexed by.
    /// `AppViewModel.ConnectedPrinter.serial` — Kotlin looks filament up by `id`, then `serial`,
    /// then `ip`, which is why the port needs the field even though no row prints it.
    public var serial: String?

    public var isBambuCloud: Bool {
        !isLocal && cloudProvider == .bambu
    }

    /// The LAN protocol, or nil for a cloud printer (Kotlin `lanPrinter?.protocol`).
    /// `lanProtocol` defaults to `.moonraker`, so a cloud printer carries it too: reading it
    /// unguarded made a stock cloud CC2 slice with COSMOS Klipper start G-code.
    public var localProtocol: PrinterProtocol? {
        isLocal ? lanProtocol : nil
    }

    /// Telemetry label for how a print reaches this printer, e.g. `lan:CC2_MQTT` or `cloud:ELEGOO`.
    public var transportLabel: String {
        if let proto = localProtocol { return "lan:\(proto.rawValue)" }
        return "cloud:\(cloudProvider.rawValue)"
    }

    public init(
        id: String,
        name: String,
        model: String,
        online: Bool = true,
        isLocal: Bool = false,
        ip: String? = nil,
        serial: String? = nil,
        port: Int = 80,
        lanProtocol: PrinterProtocol = .moonraker,
        apiKey: String = "",
        cloudProvider: CloudProvider = .elegoo,
        nozzleDiameter: Float? = nil,
        modelCode: String = ""
    ) {
        self.id = id
        self.name = name
        self.model = model
        self.online = online
        self.isLocal = isLocal
        self.ip = ip
        self.serial = serial
        self.port = port
        self.lanProtocol = lanProtocol
        self.apiKey = apiKey
        self.cloudProvider = cloudProvider
        self.nozzleDiameter = nozzleDiameter
        self.modelCode = modelCode
    }
}

/// `cloud/MqttManager.kt:15 LoadedTray` — one loaded filament tray, as the cloud reports it.
///
/// The Printer hero's swatch row renders these (`PrinterScreen.kt:690 FilamentSwatches`).
/// `colorHex` is the string Android feeds to `Color.parseColor` ("#RRGGBB"); the port keeps it a
/// string and resolves it through `Color(hex:)`, the ported counterpart of that parser.
/// One entry of the `slot_map` the cloud `start_print` payload sends: which tool (`t`) prints from
/// which spool. `cloud/MqttManager.kt:23` - built from the resolved multi-colour assignments by
/// ``MultiColourMapping/toPrintSlots(_:)``, so a 4-colour job tells the printer four spools to load.
public struct PrintSlot: Hashable, Sendable {
    public let t: Int
    public let canvasId: Int
    public let trayId: Int

    public init(t: Int, canvasId: Int, trayId: Int) {
        self.t = t
        self.canvasId = canvasId
        self.trayId = trayId
    }
}

public struct LoadedTray: Hashable, Sendable {
    public let trayId: Int
    public let name: String
    public let type: String
    public var colorHex: String?

    /// Compose `canvasId = 0` — the multi-material canvas this tray belongs to.
    public var canvasId: Int = 0

    public init(
        trayId: Int,
        name: String,
        type: String,
        colorHex: String?,
        canvasId: Int = 0
    ) {
        self.trayId = trayId
        self.name = name
        self.type = type
        self.colorHex = colorHex
        self.canvasId = canvasId
    }
}

/// `cloud/MqttManager.kt:29 FilamentInfo` — what the printer says is loaded, either the single
/// reported filament or, on a multi-material machine, the per-tray list.
///
/// `PrinterScreen.kt` reads it for the hero's "Loaded filament" block (`:512`) and for
/// `FilamentSwatches` (`:690`); `AppViewModel.filaments` (`:2945`) is the map keyed by printer id
/// that the screen looks itself up in.
public struct FilamentInfo: Hashable, Sendable {
    public var present: Bool = false
    public var name: String = ""
    public var colorHex: String?

    /// Spool remaining in percent; nil means the machine never reported it.
    public var remaining: Int?

    /// Per-tray contents, empty on a single-spool machine. `FilamentSwatches` falls back to the
    /// single `name`/`colorHex` when this is empty.
    public var trays: [LoadedTray] = []

    public init(
        present: Bool = false,
        name: String = "",
        colorHex: String? = nil,
        remaining: Int? = nil,
        trays: [LoadedTray] = []
    ) {
        self.present = present
        self.name = name
        self.colorHex = colorHex
        self.remaining = remaining
        self.trays = trays
    }
}

/// `AppViewModel.kt nozzleSizesFor(model)` — "the nozzle sizes the slicer offers for this
/// machine", read out of the native printer catalogue (`SliceEngine.printers()`, Kotlin's
/// `NativeLib.nativeGetPrinters()`) rather than hardcoded, because the string the catalogue uses
/// (`"Elegoo Centauri Carbon 2 0.4"`) is what a profile is actually named.
///
/// Kotlin returns `["0.4"]` for an unknown model and collects every `"N.N nozzle"` match from the
/// catalogue entries that name the machine, falling back to the CC2 spellings ("CC2", or
/// "Centauri" + "2") before giving up. The regex and the de-duplication are ported verbatim, so
/// the segmented control offers the same segments on both platforms.
public func nozzleSizesFor(
    model: String,
    name: String = "",
    currentProfile: String? = nil,
    isKlipperProtocol: Bool = false
) -> [String] {
    let catalog = stringArray(fromJSON: SliceEngine.printers())
    return PrinterProfileMatcher.nozzleSizesFor(
        model: model,
        catalog: catalog,
        name: name,
        currentProfile: currentProfile,
        isKlipperProtocol: isKlipperProtocol
    )
}

/// `AppViewModel.kt parseJsonStringArray(json)` — the array-of-strings reader Kotlin uses for
/// every `NativeLib.native*Json()` payload; `[]` for anything malformed.
func stringArray(fromJSON json: String) -> [String] {
    (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [String] ?? []
}

/// Kotlin's `Regex(...).find(it)?.groupValues?.get(1)` — capture group 1 of the first match.
private func firstMatch(_ pattern: String, in text: String) -> String? {
    guard let regex = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive]) else { return nil }
    let range = NSRange(text.startIndex..., in: text)
    guard let match = regex.firstMatch(in: text, options: [], range: range), match.numberOfRanges > 1,
          let group = Range(match.range(at: 1), in: text)
    else { return nil }
    return String(text[group])
}

/// `ui/HomeScreen.kt` / `PrinterScreen.kt:739 private fun Float.round1()` — "\"0.2\" style
/// temperature text without 0.12345678 noise". Kotlin truncates through `(this * 10).toInt()`
/// rather than rounding, which is what the printers' own readouts look like, so the port truncates
/// too (an extension here rather than a file-private helper, because both screens' gauges use it).
public extension Float {
    func round1() -> String {
        let tenths = Int(self * 10)
        return "\(tenths / 10).\(Swift.abs(tenths % 10))"
    }
}

/// `cloud/LanPrintMonitor.kt:24 PrintJobState` — every printer-side job state the app mirrors.
public enum PrintJobState: String, CaseIterable, Hashable, Sendable {
    case connecting = "CONNECTING"
    case idle = "IDLE"
    case printing = "PRINTING"
    case pausing = "PAUSING"
    case paused = "PAUSED"
    case resuming = "RESUMING"
    case stopping = "STOPPING"
    case stopped = "STOPPED"
    case completed = "COMPLETED"
    case error = "ERROR"

    /// `PrintJobState.isTerminal` — the job is over and nothing more will come for it.
    public var isTerminal: Bool { self == .stopped || self == .completed || self == .error }

    /// `PrintJobState.isPaused` — a user pause is active or in progress.
    public var isPaused: Bool { self == .paused || self == .pausing }

    /// `PrintJobState.isInProgress` — "is something printing?".
    ///
    /// Kotlin's docstring is the reason this is a property instead of an inline check: `live`
    /// alone is not enough, because a connected idle printer answers status probes too. Home's
    /// banner, the print-setup exit and the print monitor all asked this and each had its own
    /// copy; the Kotlin comment says the same.
    ///
    /// `STOPPING` is deliberately not in progress — it is not in Kotlin's set either.
    public var isInProgress: Bool {
        switch self {
        case .connecting, .printing, .pausing, .paused, .resuming: true
        case .idle, .stopping, .stopped, .completed, .error: false
        }
    }

    /// `PrinterScreen.kt:714 jobLabel(state)` — "The job state as one line, worded like the print
    /// monitor does. Every screen that names a job uses this, so "no status yet" (reported as
    /// IDLE) and a printer that answered "idle" cannot drift apart." Kotlin keeps it as a
    /// file-private function in PrinterScreen; the port puts the same wording on the enum so every
    /// screen that needs a job label (Home's banner, the Printer hero, the print monitor) reads it
    /// from the one place Kotlin says it should come from.
    public var label: String {
        switch self {
        case .connecting: String(localized: "Connecting…")
        case .idle: String(localized: "Idle — nothing printing right now")
        case .printing: String(localized: "Printing")
        case .pausing: String(localized: "Pausing…")
        case .paused: String(localized: "Paused")
        case .resuming: String(localized: "Resuming…")
        case .stopping: String(localized: "Stopping…")
        case .stopped: String(localized: "Stopped")
        case .completed: String(localized: "Completed")
        case .error: String(localized: "Error")
        }
    }
}

/// A printable object reported by Klipper's `[exclude_object]` status module (`MqttManager.kt`).
public struct PrintObject: Hashable, Identifiable, Sendable {
    public struct Point2D: Hashable, Sendable {
        public let x: Float
        public let y: Float
        public init(x: Float, y: Float) { self.x = x; self.y = y }
    }

    public var id: String { name }
    public let name: String
    public let center: Point2D?
    public let polygon: [Point2D]

    public init(name: String, center: Point2D? = nil, polygon: [Point2D] = []) {
        self.name = name
        self.center = center
        self.polygon = polygon
    }
}

/// `cloud/LanPrintMonitor.kt:55 PrintStatus` — one snapshot of a running print, merged from the
/// CC2 status stream (method 1002 / 6000 pushes).
public struct PrintStatus: Hashable, Sendable {
    public var state: PrintJobState = .connecting
    public var filename: String = ""
    public var progress: Int = 0
    public var currentLayer: Int = 0
    public var totalLayer: Int = 0
    public var elapsedSec: Int = 0
    public var remainingSec: Int?

    public var nozzleTemp: Float = 0
    public var nozzleTarget: Float = 0
    public var bedTemp: Float = 0
    public var bedTarget: Float = 0

    /// CC2 speed mode: 0=Silent 50%, 1=Balanced 100%, 2=Sport 150%, 3=Ludicrous 200%.
    public var speedMode: Int = 1

    /// Exact speed percentage reported by Moonraker (`speed_factor`) or CC1 (`PrintSpeedPct`); nil on CC2.
    public var reportedSpeedPercent: Int? = nil

    /// True once a status payload from the printer has explicitly reported print speed.
    public var speedModeReported: Bool = false

    /// Enclosure (chamber) temperature from `ztemperature_sensor` (°C); 0 until seen.
    public var chamberTemp: Float = 0

    /// Fan PWM 0-255 from `fans.<name>.speed`; -1 = never reported.
    public var partFanSpeed: Int = -1
    public var auxFanSpeed: Int = -1
    public var boxFanSpeed: Int = -1

    /// Case light from `led.status`; nil = never reported.
    public var lightOn: Bool?

    /// True once the printer has sent at least one real status message.
    public var live: Bool = false

    /// True while auto bed leveling is running (CC2 machine==5/sub==2901, CC1 status==15, Moonraker leveling).
    public var isLeveling: Bool = false

    /// Whether the printer reports a connected camera (nil = unknown).
    public var cameraConnected: Bool? = nil

    /// Bambu Lab firmware Authorization Control state parsed from MQTT `print.fun` bit 29.
    /// `true` = Authorization Control active (Developer Mode OFF); `false` = Developer Mode ON; `nil` = unreported.
    public var authorizationControl: Bool? = nil

    /// Klipper `[exclude_object]` active/excluded objects during a multi-part print.
    public var objects: [PrintObject] = []
    public var excludedObjects: Set<String> = []
    public var currentObject: String? = nil

    public var canExcludeObjects: Bool {
        printing && objects.count >= 2
    }

    public var printing: Bool {
        switch state {
        case .printing, .pausing, .paused, .resuming, .stopping: true
        case .connecting, .idle, .stopped, .completed, .error: false
        }
    }

    public init(
        state: PrintJobState = .connecting,
        filename: String = "",
        progress: Int = 0,
        currentLayer: Int = 0,
        totalLayer: Int = 0,
        elapsedSec: Int = 0,
        remainingSec: Int? = nil,
        nozzleTemp: Float = 0,
        nozzleTarget: Float = 0,
        bedTemp: Float = 0,
        bedTarget: Float = 0,
        speedMode: Int = 1,
        reportedSpeedPercent: Int? = nil,
        speedModeReported: Bool = false,
        chamberTemp: Float = 0,
        partFanSpeed: Int = -1,
        auxFanSpeed: Int = -1,
        boxFanSpeed: Int = -1,
        lightOn: Bool? = nil,
        live: Bool = false,
        isLeveling: Bool = false,
        cameraConnected: Bool? = nil,
        authorizationControl: Bool? = nil,
        objects: [PrintObject] = [],
        excludedObjects: Set<String> = [],
        currentObject: String? = nil
    ) {
        self.state = state
        self.filename = filename
        self.progress = progress
        self.currentLayer = currentLayer
        self.totalLayer = totalLayer
        self.elapsedSec = elapsedSec
        self.remainingSec = remainingSec
        self.nozzleTemp = nozzleTemp
        self.nozzleTarget = nozzleTarget
        self.bedTemp = bedTemp
        self.bedTarget = bedTarget
        self.speedMode = speedMode
        self.reportedSpeedPercent = reportedSpeedPercent
        self.speedModeReported = speedModeReported
        self.chamberTemp = chamberTemp
        self.partFanSpeed = partFanSpeed
        self.auxFanSpeed = auxFanSpeed
        self.boxFanSpeed = boxFanSpeed
        self.lightOn = lightOn
        self.live = live
        self.isLeveling = isLeveling
        self.cameraConnected = cameraConnected
        self.authorizationControl = authorizationControl
        self.objects = objects
        self.excludedObjects = excludedObjects
        self.currentObject = currentObject
    }

    /// `PrintStatus.speedPercent` — exact reported % when available, else the `speedMode` preset.
    public var speedPercent: Int {
        if let reportedSpeedPercent { return reportedSpeedPercent }
        switch speedMode {
        case 0: return 50
        case 2: return 150
        case 3: return 200
        default: return 100
        }
    }

    /// `PrinterScreen.kt:730 jobDetail(status)` — "\"Layer 184/297 · 1h 12m left\" — whichever parts
    /// are known." Kotlin joins the layer counter, the remaining-time estimate and the filename with
    /// " · ", omitting whichever pieces the printer has not reported; nil when it knows nothing
    /// (the hero then draws no detail line at all).
    public var jobDetail: String? {
        var parts: [String] = []
        if currentLayer > 0 && totalLayer > 0 { parts.append(String(localized: "Layer \(currentLayer)/\(totalLayer)")) }
        if let remainingSec, remainingSec > 0 {
            let roundedMin = (remainingSec + 30) / 60
            if roundedMin <= 0 {
                parts.append(String(localized: "< 1m left"))
            } else if roundedMin >= 60 {
                parts.append(String(localized: "\(roundedMin / 60)h \(roundedMin % 60)m left"))
            } else {
                parts.append(String(localized: "\(roundedMin)m left"))
            }
        }
        if !filename.isEmpty { parts.append(filename) }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }
}

/// `ui/AppViewModel.kt:274 AppViewModel.ModelError` — why a model failed to load, shown by
/// Home's error card. Kotlin nests it inside `AppViewModel`; Swift hoists it to module scope so
/// every screen's view model can report one without redeclaring it.
public struct ModelError: Hashable, Sendable {
    public let code: String
    public let message: String

    public init(code: String, message: String) {
        self.code = code
        self.message = message
    }
}
