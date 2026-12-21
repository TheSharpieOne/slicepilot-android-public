//
//  SliceConfig.swift
//
//  Port of `android/app/src/main/java/world/yemyat/slicepilot/ui/AppViewModel.kt:54` (`SliceConfig`),
//  `:120` (`MaterialOption`), `:91` (`resolveSupportMachineProfile`) and `:108`
//  (`buildSupportFilamentOverrides`).
//
//  Print setup is the screen that *produces* a SliceConfig: every row on it writes one field, and
//  `startSlice` turns the result into native overrides. The type lived inside AppViewModel on Android
//  only because that file holds the whole view model; the port splits it the way this target already
//  splits Home and Library - the value in `SliceKit/Models`, the observable seam in
//  `SlicePilot/<Feature>/`.
//
//  One deliberate difference from Kotlin: `var` fields instead of `val` + `copy(...)`. Swift has no
//  `copy`, and `with { $0.x = … }` on every setter (the Browse port's habit) turns a 30-field config
//  into 30 hand-written mutators; `var` keeps the field list honest and the setters one line each.
//

import Foundation

/// Everything a print needs - the slicer presets plus the overrides the Advanced sheet exposes.
///
/// `AppViewModel.kt:54`. A `nil` number means "let the preset decide", which is different from 0:
/// the Advanced sheet shows those rows as `Preset`, and `startSlice` omits the key from the overrides.
public struct SliceConfig: Hashable, Sendable {
    // The three presets, chosen on the Print setup screen.
    public var printer: String?
    public var process: String?
    public var filament: String?
    // The spool the model prints with, when one was chosen.
    public var filamentColor: String?
    public var filamentTrayId: Int?
    public var filamentCanvasId: Int?
    // Support (Advanced sheet).
    public var supportEnabled: Bool = false
    public var supportStyle: String = "grid"
    public var supportFilament: String?
    /// Multi-material (Canvas / dual-nozzle): support material filament preset + Canvas spool.
    public var supportFilamentPreset: String?
    public var supportFilamentColor: String?
    public var supportFilamentTrayId: Int?
    public var supportFilamentCanvasId: Int?
    /// When true (default), use the support spool only on support interfaces to cut swaps & waste.
    public var supportInterfaceOnly: Bool = true
    // Surfaces and strength (Advanced sheet); nil = the preset's value.
    public var layerHeight: Float?
    public var wallLoops: Int?
    public var topShellLayers: Int?
    public var bottomShellLayers: Int?
    public var infillDensity: Int?
    public var infillPattern: String?
    // Adhesion and seam.
    public var adhesion: String = "auto"
    public var brimWidth: Int?
    public var seamPosition: String = "aligned"
    public var ironing: Bool = false
    public var supportOnPlateOnly: Bool = false
    public var supportThresholdAngle: Int?
    public var supportZDistance: Float?
    // Speeds (Advanced sheet); nil = the preset's values.
    public var wallSpeed: Int?
    public var infillSpeed: Int?
    public var travelSpeed: Int?
    // Temperatures (Advanced sheet); nil = the filament preset's values.
    public var nozzleTemp: Int?
    public var bedTemp: Int?
    // Colour changes (Advanced sheet), see FlushSettings.swift. nil multiplier = computed volumes.
    public var flushMultiplier: Float?
    /// Per-pair flush volume edits in mm³, keyed by `flushPairKey` (from colour -> to colour), so a
    /// tuned black -> yellow value follows those spools to the next model.
    public var flushPairs: [String: Int] = [:]

    public init(
        printer: String? = nil,
        process: String? = nil,
        filament: String? = nil,
        filamentColor: String? = nil,
        filamentTrayId: Int? = nil,
        filamentCanvasId: Int? = nil,
        supportEnabled: Bool = false,
        supportStyle: String = "grid",
        supportFilament: String? = nil,
        supportFilamentPreset: String? = nil,
        supportFilamentColor: String? = nil,
        supportFilamentTrayId: Int? = nil,
        supportFilamentCanvasId: Int? = nil,
        supportInterfaceOnly: Bool = true,
        layerHeight: Float? = nil,
        wallLoops: Int? = nil,
        topShellLayers: Int? = nil,
        bottomShellLayers: Int? = nil,
        infillDensity: Int? = nil,
        infillPattern: String? = nil,
        adhesion: String = "auto",
        brimWidth: Int? = nil,
        seamPosition: String = "aligned",
        ironing: Bool = false,
        supportOnPlateOnly: Bool = false,
        supportThresholdAngle: Int? = nil,
        supportZDistance: Float? = nil,
        wallSpeed: Int? = nil,
        infillSpeed: Int? = nil,
        travelSpeed: Int? = nil,
        nozzleTemp: Int? = nil,
        bedTemp: Int? = nil,
        flushMultiplier: Float? = nil,
        flushPairs: [String: Int] = [:]
    ) {
        self.printer = printer
        self.process = process
        self.filament = filament
        self.filamentColor = filamentColor
        self.filamentTrayId = filamentTrayId
        self.filamentCanvasId = filamentCanvasId
        self.supportEnabled = supportEnabled
        self.supportStyle = supportStyle
        self.supportFilament = supportFilament
        self.supportFilamentPreset = supportFilamentPreset
        self.supportFilamentColor = supportFilamentColor
        self.supportFilamentTrayId = supportFilamentTrayId
        self.supportFilamentCanvasId = supportFilamentCanvasId
        self.supportInterfaceOnly = supportInterfaceOnly
        self.layerHeight = layerHeight
        self.wallLoops = wallLoops
        self.topShellLayers = topShellLayers
        self.bottomShellLayers = bottomShellLayers
        self.infillDensity = infillDensity
        self.infillPattern = infillPattern
        self.adhesion = adhesion
        self.brimWidth = brimWidth
        self.seamPosition = seamPosition
        self.ironing = ironing
        self.supportOnPlateOnly = supportOnPlateOnly
        self.supportThresholdAngle = supportThresholdAngle
        self.supportZDistance = supportZDistance
        self.wallSpeed = wallSpeed
        self.infillSpeed = infillSpeed
        self.travelSpeed = travelSpeed
        self.nozzleTemp = nozzleTemp
        self.bedTemp = bedTemp
        self.flushMultiplier = flushMultiplier
        self.flushPairs = flushPairs
    }
}

/// A material the app can offer: the friendly name on screen, the native preset it slices with, and
/// the spool it comes from. `AppViewModel.kt:120`.
public struct MaterialOption: Hashable, Sendable {
    public let label: String
    public let profile: String
    public let colorHex: String?
    public let trayId: Int?
    public let canvasId: Int?
    /// The material type of a spool the printer reported (nil for a plain preset from the list).
    /// Such a spool's `profile` is only a guess from that type, so Print setup offers a Filament
    /// profile row to swap it - "PETG" covers Rapid PETG, PETG HF, PETG PRO, ... `AppModels.kt:248`.
    public let spoolType: String?

    public init(
        label: String,
        profile: String,
        colorHex: String?,
        trayId: Int? = nil,
        canvasId: Int? = nil,
        spoolType: String? = nil
    ) {
        self.label = label
        self.profile = profile
        self.colorHex = colorHex
        self.trayId = trayId
        self.canvasId = canvasId
        self.spoolType = spoolType
    }

    /// Identity, and why two options with the same preset are still different rows: the same "PLA
    /// Basic" on two trays is two spools. A reported spool is keyed by the spool, not its preset, so
    /// picking another Filament profile keeps the selection. `AppModels.kt:255`.
    public var key: String {
        if let trayId {
            return "tray:\(trayId)|canvas:\(canvasId ?? 0)"
        }
        if spoolType != nil {
            return "spool|" + (colorHex ?? "")
        }
        return "\(profile)|" + (colorHex ?? "")
    }

    /// A spool as the app writes it everywhere: "PLA · Tray 2", or "Same as model" for no spool.
    /// `AdvancedSettings.kt:539`.
    public static func materialLabel(_ option: MaterialOption?) -> String {
        guard let option else { return String(localized: "Same as model") }
        return option.trayId.map { String(localized: "\(option.label) · Tray \($0 + 1)") } ?? option.label
    }

    /// "Elegoo PLA Basic @0.4" → "PLA Basic" - the brand and the nozzle are noise on screen.
    /// `AppViewModel.kt:2925`.
    public static func friendlyMaterial(_ profile: String) -> String {
        var s = profile
        if s.hasPrefix("Elegoo ") { s.removeFirst("Elegoo ".count) }
        if let i = s.range(of: " @") { s = String(s[..<i.lowerBound]) }
        return s.isEmpty ? profile : s
    }
}

// MARK: - Support material plumbing the Advanced sheet drives

/// The machine profile a support spool prints with. `AppViewModel.kt:91`.
///
/// A CC2 has one nozzle, so the support spool is the plain profile (an "0.4+0.4 nozzle" name collapses
/// to "0.4 nozzle"); a dual-nozzle CC1 answers with the Cool-PLA ("0.4C") variant when one exists.
/// An unknown profile is returned unchanged rather than guessed at.
public func resolveSupportMachineProfile(
    profile: String,
    model: String,
    availablePresets: [String]
) -> String {
    let isCC2 =
        model.range(of: "Carbon 2", options: .caseInsensitive) != nil
            || model.range(of: "CC2", options: .caseInsensitive) != nil
            || profile.range(of: "Carbon 2", options: .caseInsensitive) != nil
    if isCC2 {
        let single = rewritingNozzleToken(in: profile, suffix: "")
        return availablePresets.contains(single) ? single : profile
    }
    guard nozzleDiameter(in: profile) != nil else { return profile }
    let target = rewritingNozzleToken(in: profile, suffix: "C")
    return availablePresets.contains(target) ? target : profile
}

/// The first `d.d` nozzle diameter written in a profile name (`"Elegoo PLA 0.4+0.4 nozzle"` → `"0.4"`).
///
/// Kotlin spells this `Regex("(\\d\\.\\d) nozzle")` (`AppViewModel.kt:99`); the Swift toolchain this
/// target builds with predates the Swift 5.7 regex-result API the port would need (`firstMatch` throws
/// and has no `replacingMatches`), so the two patterns are done as explicit string work instead of a
/// regex - same answers, and `NozzleSizeTests` can cover them without a pattern engine.
public func nozzleDiameter(in text: String) -> String? {
    let c = Array(text)
    var i = 0
    while i + 2 < c.count {
        if c[i].isNumber, c[i + 1] == ".", c[i + 2].isNumber { return "\(c[i]).\(c[i + 2])" }
        i += 1
    }
    return nil
}

/// Rewrite the profile's nozzle token (`"0.4+0.4 nozzle"`, `"0.4C nozzle"`, `"0.4 nozzle"`) as
/// `"<diameter><suffix> nozzle"` - Kotlin's `replace(Regex(...), "$1<suffix> nozzle")`.
func rewritingNozzleToken(in text: String, suffix: String) -> String {
    guard let diameter = nozzleDiameter(in: text), let range = text.range(of: diameter) else { return text }
    var end = range.upperBound
    let c = Array(text)
    let head = text.distance(from: text.startIndex, to: range.upperBound)
    // Consume the rest of the token: "+0.4" or "C" after the diameter.
    if head + 4 < c.count, c[head] == "+", c[head + 1].isNumber, c[head + 2] == ".", c[head + 3].isNumber {
        end = text.index(range.upperBound, offsetBy: 4)
    } else if head < c.count, c[head] == "C" {
        end = text.index(after: range.upperBound)
    }
    let suffixRange = Range(uncheckedBounds: (end, text.endIndex))
    guard text[suffixRange].hasPrefix(" nozzle") else { return text }
    let tail = text.index(end, offsetBy: " nozzle".count)
    return text[..<range.lowerBound] + "\(diameter)\(suffix) nozzle" + text[tail...]
}

/// The native override lines that point support printing at a support spool. `AppViewModel.kt:108`.
///
/// Kotlin appends `support_filament=0` / `support_interface_filament=2` / `enable_prime_tower=1`
/// and then **removes** `support_material` and `support_interface` because
/// the new slicer rejects those keys outright. In Swift that pattern needs no comment: the two
/// removed keys were never fields on `SliceConfig`, so there is nothing stale to delete.
public func buildSupportFilamentOverrides(interfaceOnly: Bool) -> String {
    var lines: [String]
    if interfaceOnly {
        lines = ["support_filament=0", "support_interface_filament=2"]
    } else {
        lines = ["support_filament=2", "support_interface_filament=2"]
    }
    // Prime tower stabilises nozzle pressure after material swaps; `purge_in_prime_tower` stays
    // with the printer profile (0 on CC2, which flushes via M6211 into the waste chute).
    lines.append("enable_prime_tower=1")
    return lines.joined(separator: "\n") + "\n"
}

/// Port of Android `buildAdhesionOverrides(adhesion, brimWidth)` (`ui/AppModels.kt:79-116`).
/// Explicitly sets `brim_type=no_brim` when `adhesion == "none"` (or `"skirt"` / `"raft"`) so
/// Orca/ElegooSlicer's default `"auto"` brim does not add a brim when the user chose None.
public func buildAdhesionOverrides(adhesion: String, brimWidth: Int?) -> String {
    var lines: [String] = []
    switch adhesion {
    case "none":
        lines = [
            "brim_type=no_brim",
            "brim_width=0",
            "raft_layers=0",
            "skirt_loops=0",
            "skirt_height=0",
        ]
    case "skirt":
        lines = [
            "brim_type=no_brim",
            "brim_width=0",
            "raft_layers=0",
            "skirt_loops=2",
            "skirt_height=2",
        ]
    case "brim":
        lines = [
            "brim_type=outer_only",
            "brim_width=\(brimWidth ?? 5)",
            "raft_layers=0",
            "skirt_loops=0",
            "skirt_height=0",
        ]
    case "raft":
        lines = [
            "brim_type=no_brim",
            "brim_width=0",
            "raft_layers=2",
            "skirt_loops=0",
            "skirt_height=0",
        ]
    default:
        return ""
    }
    return lines.joined(separator: "\n") + "\n"
}

public enum TemperatureBounds {
    public static let sliceNozzleMin = 150
    public static let nozzleMax = 320
    public static let bedMin = 0
    public static let bedMax = 120
}

/// Port of Android `buildTemperatureOverrides(nozzleTemp, bedTemp, filamentCount)` (`ui/AppModels.kt`).
/// Repeats per-filament vector entries for every active filament slot and covers every plate type.
public func buildTemperatureOverrides(nozzleTemp: Int?, bedTemp: Int?, filamentCount: Int = 1) -> String {
    guard nozzleTemp != nil || bedTemp != nil else { return "" }
    let count = max(1, filamentCount)
    var lines: [String] = []
    if let raw = nozzleTemp {
        let clamped = min(max(raw, TemperatureBounds.sliceNozzleMin), TemperatureBounds.nozzleMax)
        let vec = Array(repeating: String(clamped), count: count).joined(separator: ",")
        lines.append("nozzle_temperature=\(vec)")
        lines.append("nozzle_temperature_initial_layer=\(vec)")
    }
    if let raw = bedTemp {
        let clamped = min(max(raw, TemperatureBounds.bedMin), TemperatureBounds.bedMax)
        let vec = Array(repeating: String(clamped), count: count).joined(separator: ",")
        lines.append("textured_plate_temp=\(vec)")
        lines.append("textured_plate_temp_initial_layer=\(vec)")
        lines.append("hot_plate_temp=\(vec)")
        lines.append("hot_plate_temp_initial_layer=\(vec)")
        lines.append("cool_plate_temp=\(vec)")
        lines.append("cool_plate_temp_initial_layer=\(vec)")
        lines.append("eng_plate_temp=\(vec)")
        lines.append("eng_plate_temp_initial_layer=\(vec)")
    }
    return lines.joined(separator: "\n") + "\n"
}
