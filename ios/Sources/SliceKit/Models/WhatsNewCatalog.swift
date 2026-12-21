import Foundation

/// Port of Android `update/WhatsNewCatalog.kt`. iOS keys entries by marketing version
/// (`CFBundleShortVersionString`) instead of Android's integer `versionCode`, because the iOS
/// build number is the CI run number and says nothing about features.
public struct WhatsNewEntry: Equatable, Sendable {
    public let version: String
    public let title: String
    public let description: String
    /// SF Symbol name.
    public let symbol: String
    public let badge: String?

    public init(version: String, title: String, description: String, symbol: String, badge: String? = nil) {
        self.version = version
        self.title = title
        self.description = description
        self.symbol = symbol
        self.badge = badge
    }
}

public struct WhatsNewPresentation: Equatable, Sendable {
    public let currentVersion: String
    public let previousVersion: String?
    public let entries: [WhatsNewEntry]
}

public enum WhatsNewCatalog {
    /// Newest first.
    public static let entries: [WhatsNewEntry] = [
        WhatsNewEntry(
            version: "1.22.1",
            title: String(localized: "Slicing Progress & Prime Tower Fixes"),
            description: String(localized: "Added live progress updates while slicing large multi-colour models instead of pausing at 5%, and improved prime tower sizing and automatic placement inside the printable area."),
            symbol: "gauge.with.dots.needle.67percent",
            badge: String(localized: "FIX")
        ),
        WhatsNewEntry(
            version: "1.22.0",
            title: String(localized: "OrcaSlicer 2.5 Engine"),
            description: String(localized: "The slicing engine moved to OrcaSlicer 2.5.4, adding Bambu Lab H2C, H2D Pro, A2L and X2D profiles and a sturdier prime tower for multi-colour prints."),
            symbol: "cpu",
            badge: String(localized: "NEW")
        ),
        WhatsNewEntry(
            version: "1.1.4",
            title: String(localized: "Printables Browser Sign-In"),
            description: String(localized: "Added a Sign in via browser option for Printables, so you can sign in through your browser with email, 2FA, Apple, Google, or SSO just like MakerWorld."),
            symbol: "safari",
            badge: String(localized: "NEW")
        ),
        WhatsNewEntry(
            version: "1.1.4",
            title: String(localized: "Live 3D Customizer Preview"),
            description: String(localized: "Preview your customized MakerWorld model in interactive 3D with filament colours right above the form, then reuse it to slice in one tap."),
            symbol: "cube.transparent",
            badge: String(localized: "NEW")
        ),
        WhatsNewEntry(
            version: "1.1.4",
            title: String(localized: "MakerWorld Customizer & Fusion Support"),
            description: String(localized: "Fixed customization errors, stale multi-file templates, and sign-in/source handoff in the web editor. Fusion (.f3d) designs now open in a native form."),
            symbol: "wand.and.stars",
            badge: String(localized: "FIXED")
        ),
        WhatsNewEntry(
            version: "1.1.3",
            title: String(localized: "Pick Your Filament Profile"),
            description: String(localized: "When your printer reports its spools, a new Filament profile row lets you choose the exact preset for each one - Rapid PETG, PETG HF, Silk PLA and more - in single- and multi-colour prints. Your pick is remembered per slot."),
            symbol: "slider.horizontal.3",
            badge: String(localized: "FIXED")
        ),
        WhatsNewEntry(
            version: "1.1.3",
            title: String(localized: "Clearer Cloud Printing"),
            description: String(localized: "Elegoo Cloud uploads now show real progress. Bambu Cloud prints send the filaments they really use, and if the cloud refuses a job you can export it as a .gcode.3mf instead."),
            symbol: "icloud.and.arrow.up",
            badge: String(localized: "IMPROVED")
        ),
        WhatsNewEntry(
            version: "1.1.0",
            title: String(localized: "Cleaner Colour Changes"),
            description: String(localized: "Dark filament bleeding into light colours? In Advanced settings \u{2192} Colour changes, raise the flush multiplier or set how much to purge between any two colours."),
            symbol: "paintpalette",
            badge: String(localized: "NEW")
        ),
        WhatsNewEntry(
            version: "1.1.0",
            title: String(localized: "3D Text Engraving & Embossing"),
            description: String(localized: "Carve or raise your own text on any face in Edit 3D. Text wraps onto curved surfaces, and SlicePilot warns you before slicing if it hangs off an edge, cuts through a thin wall or would print badly."),
            symbol: "textformat",
            badge: String(localized: "NEW")
        ),
        WhatsNewEntry(
            version: "1.1.0",
            title: String(localized: "Slice Without a Printer"),
            description: String(localized: "No printer connected yet? Open a model, slice it and save the G-code. Tell us which printer you have and slicing is set up for it."),
            symbol: "scissors",
            badge: String(localized: "NEW")
        ),
        WhatsNewEntry(
            version: "1.1.0",
            title: String(localized: "Steadier Printer Connections"),
            description: String(localized: "Centauri Carbon monitoring keeps reconnecting when the printer goes offline, and signing back in to Elegoo Cloud with Google takes one tap."),
            symbol: "wifi",
            badge: String(localized: "IMPROVED")
        ),
    ]

    /// Numeric dotted-version comparison ("1.10.0" > "1.9.2"); non-numeric parts count as 0.
    public static func compare(_ a: String, _ b: String) -> ComparisonResult {
        let pa = a.split(separator: ".").map { Int($0) ?? 0 }
        let pb = b.split(separator: ".").map { Int($0) ?? 0 }
        for i in 0..<max(pa.count, pb.count) {
            let x = i < pa.count ? pa[i] : 0
            let y = i < pb.count ? pb[i] : 0
            if x != y { return x < y ? .orderedAscending : .orderedDescending }
        }
        return .orderedSame
    }

    /// - Known previous version: every entry newer than it, up to and including the current one.
    /// - No stored version but the app was used before (tracking arrived in 1.1.0): every entry
    ///   up to the current version.
    /// - Fresh install: nil.
    public static func resolve(
        currentVersion: String,
        previousVersion: String?,
        usedBefore: Bool,
        catalog: [WhatsNewEntry] = entries
    ) -> WhatsNewPresentation? {
        let notNewer = catalog.filter { compare($0.version, currentVersion) != .orderedDescending }
        if let previousVersion, !previousVersion.isEmpty {
            guard compare(previousVersion, currentVersion) == .orderedAscending else { return nil }
            let delta = notNewer.filter { compare($0.version, previousVersion) == .orderedDescending }
            return delta.isEmpty ? nil : WhatsNewPresentation(
                currentVersion: currentVersion, previousVersion: previousVersion, entries: delta
            )
        }
        guard usedBefore, !notNewer.isEmpty else { return nil }
        return WhatsNewPresentation(currentVersion: currentVersion, previousVersion: nil, entries: notNewer)
    }
}

/// Android `WhatsNewStore`: remembers the last version the user saw.
public struct WhatsNewStore {
    public static let lastVersionKey = "slicepilot.whats_new_last_version"
    private let defaults: UserDefaults

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    /// What to show on this launch. Fresh installs (and launches with nothing new) are stamped
    /// silently so the next update knows exactly which version it came from.
    public func checkForLaunch(currentVersion: String) -> WhatsNewPresentation? {
        let previous = defaults.string(forKey: Self.lastVersionKey)
        let presentation = WhatsNewCatalog.resolve(
            currentVersion: currentVersion,
            previousVersion: previous,
            usedBefore: previous == nil && hasPriorUserDefaults()
        )
        if presentation == nil && previous != currentVersion {
            markSeen(currentVersion)
        }
        return presentation
    }

    public func markSeen(_ version: String) {
        defaults.set(version, forKey: Self.lastVersionKey)
    }

    /// Any of the app's own settings means 1.0.0 ran here before tracking existed.
    private func hasPriorUserDefaults() -> Bool {
        defaults.dictionaryRepresentation().keys.contains { key in
            key.hasPrefix("slicepilot.") && key != Self.lastVersionKey
                || key.hasPrefix("elegoo_cloud.")
        }
    }
}
