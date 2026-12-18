//
//  MultiColourMapping.swift
//
//  Port of `android/app/src/main/java/world/yemyat/slicepilot/ui/MultiColourMapping.kt`, plus the
//  `PrintSlot` record from `android/app/src/main/java/world/yemyat/slicepilot/cloud/MqttManager.kt`
//  (which lives next to `LoadedTray` here, in `PrinterStatus.swift`, for the same reason it lives in
//  `cloud/` there).
//
//  Kotlin keeps this file deliberately context-free - "Pure multi-colour / AMS spool-mapping logic
//  (tested without an Android context)" - and this port keeps that property too: nothing in here
//  touches SwiftUI, Foundation's URL loading, or the slicer, so the mapping can be reasoned about
//  (and later unit-tested) on its own. Print setup's `AmsFilamentMapSection` is the only UI that
//  reads it, and the reason the file exists at all is the same as the Android one: a multi-colour
//  3MF declares its own filaments, and the machine answers with the spools it actually has loaded.
//  Something has to reconcile the two, and it must not guess.
//

import Foundation

/// A physical spool position: which Canvas/AMS (`canvasId`) and which tray in it.
///
/// `MultiColourMapping.kt:7` - `data class FilamentSlot(val canvasId: Int = 0, val trayId: Int = 0)`.
public struct FilamentSlot: Hashable, Sendable {
    public let canvasId: Int
    public let trayId: Int

    public init(canvasId: Int = 0, trayId: Int = 0) {
        self.canvasId = canvasId
        self.trayId = trayId
    }
}

/// One filament slot declared by a multi-colour 3MF project (Bambu Studio / OrcaSlicer / PrusaSlicer).
/// `index` is 0-based (G-code tool T<index>; 3MF extruder = index + 1).
///
/// `MultiColourMapping.kt:15`.
public struct ModelFilament: Hashable, Sendable {
    public let index: Int
    public let type: String
    public let colorHex: String
    public let preset: String
    public let used: Bool

    public init(
        index: Int,
        type: String,
        colorHex: String,
        preset: String = "",
        used: Bool = true
    ) {
        self.index = index
        self.type = type
        self.colorHex = colorHex
        self.preset = preset
        self.used = used
    }
}

/// Inspected filament metadata for the active model file. `MultiColourMapping.kt:25`.
public struct ModelFilamentInfo: Hashable, Sendable {
    public let filaments: [ModelFilament]

    public init(_ filaments: [ModelFilament]) {
        self.filaments = filaments
    }

    /// The filaments the model actually prints with, or all of them when none is flagged used.
    public var usedFilaments: [ModelFilament] {
        let used = filaments.filter { $0.used }
        return used.isEmpty ? filaments : used
    }

    /// True when the model actually uses more than one colour (or references an extruder > 1).
    ///
    /// Filters out single-colour MakerWorld 3MFs exported from a 4-slot AMS Bambu template where
    /// every triangle only uses extruder 1 - the file lists four filaments, the print uses one.
    public var isMultiColour: Bool {
        filaments.count > 1
            && (usedFilaments.count > 1 || usedFilaments.contains { $0.index > 0 })
    }
}

/// Resolved mapping from one model filament (tool T[modelIndex]) to an AMS/Canvas spool & preset.
/// `MultiColourMapping.kt:41`.
public struct ResolvedFilamentAssignment: Hashable, Sendable {
    public let modelIndex: Int
    public let modelType: String
    public let modelColorHex: String
    public let used: Bool
    public let slot: FilamentSlot
    public let preset: String
    public let spoolColorHex: String
    public let spoolType: String
    public let matchedTray: LoadedTray?

    public init(
        modelIndex: Int,
        modelType: String,
        modelColorHex: String,
        used: Bool,
        slot: FilamentSlot,
        preset: String,
        spoolColorHex: String,
        spoolType: String,
        matchedTray: LoadedTray?
    ) {
        self.modelIndex = modelIndex
        self.modelType = modelType
        self.modelColorHex = modelColorHex
        self.used = used
        self.slot = slot
        self.preset = preset
        self.spoolColorHex = spoolColorHex
        self.spoolType = spoolType
        self.matchedTray = matchedTray
    }
}

/// Multi-colour / AMS spool mapping: parse what the file asks for, match it to what the machine has,
/// and hand the slicer a slot list it can trust.
///
/// Every rule here is copied from `MultiColourMapping.kt`; the two places where the platform differs
/// are called out in place (JSON parsing and hex normalisation), because Kotlin used `org.json`
/// and `AppViewModel.normalizeHex` while this port uses `JSONSerialization` and a local implementation
/// that has to agree with the Android one byte for byte - the same colour string ends up in the
/// generated INI, in the preview, and in the slicer call.
public enum MultiColourMapping {
    /// `MultiColourMapping.kt:47`.
    public static let defaultAmsTrayCount = 4

    private static let prefSeparator: Character = ","
    private static let canvasSeparator: Character = ":"

    /// Colours used when a 3MF names a filament without a usable colour, in the file's own order.
    private static let fallbackPalette = [
        "#E53935", "#1E88E5", "#43A047", "#FDD835",
        "#8E24AA", "#FB8C00", "#00ACC1", "#F5F5F5",
    ]

    // MARK: - Parsing the file's own answer

    /// Filaments a model declares, from the slicer core's inspection JSON.
    ///
    /// Kotlin reads this with `org.json` (`MultiColourMapping.kt:73`); Swift uses
    /// `JSONSerialization`, and keeps Kotlin's exact tolerance: a malformed document, an `error`
    /// key, or a missing `filaments` array all mean "unknown", which the caller renders as
    /// single-colour rather than as a failure. An empty array is a real answer (`ModelFilamentInfo([])`),
    /// not an absence.
    public static func parseInspectJson(_ json: String?, triExtruders: [Int]? = nil) -> ModelFilamentInfo? {
        guard let json, !json.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        guard let data = json.data(using: .utf8),
              let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return nil }
        if root["error"] != nil { return nil }
        guard let array = root["filaments"] as? [Any] else { return nil }
        let count = array.count
        if count == 0 { return ModelFilamentInfo([]) }

        // Which extruders the triangles actually reference. Kotlin only accepts extruders in
        // 1...count, so a file that names extruder 9 in a 4-filament project cannot veto a slot.
        var usedSet: Set<Int>?
        if let triExtruders, !triExtruders.isEmpty {
            let candidates = Set(triExtruders.filter { (1...count).contains($0) })
            if !candidates.isEmpty { usedSet = candidates }
        }

        var list: [ModelFilament] = []
        for i in 0..<count {
            let obj = array[i] as? [String: Any]
            let rawType = (obj?["type"] as? String)?.trimmingCharacters(in: .whitespaces) ?? ""
            let rawColor =
                normalizeHex(obj?["color"] as? String)
                ?? fallbackPalette[i % fallbackPalette.count]
            let rawPreset = (obj?["preset"] as? String)?.trimmingCharacters(in: .whitespaces) ?? ""
            list.append(
                ModelFilament(
                    index: i,
                    type: rawType.isEmpty ? "PLA" : rawType,
                    colorHex: rawColor,
                    preset: rawPreset,
                    used: usedSet == nil || usedSet!.contains(i + 1)
                )
            )
        }
        return ModelFilamentInfo(list)
    }

    // MARK: - Persisted slot assignments

    /// Decodes persisted "canvas:tray,..." (or legacy "tray,...") slot assignments.
    /// `MultiColourMapping.kt:106` - a token without a colon is a legacy tray-only entry on canvas 0.
    public static func decodeSlots(_ raw: String?) -> [FilamentSlot] {
        raw?
            .split(separator: prefSeparator)
            .reduce(into: [FilamentSlot]()) { acc, token in
                let t = token.trimmingCharacters(in: .whitespaces)
                guard !t.isEmpty else { return }
                if let colon = t.firstIndex(of: canvasSeparator) {
                    let canvasText = t[..<colon].trimmingCharacters(in: .whitespaces)
                    let trayText = t[t.index(after: colon)...].trimmingCharacters(in: .whitespaces)
                    guard let canvas = Int(canvasText), let tray = Int(trayText) else { return }
                    if canvas >= 0 && tray >= 0 { acc.append(FilamentSlot(canvasId: canvas, trayId: tray)) }
                } else {
                    guard let tray = Int(t) else { return }
                    if tray >= 0 { acc.append(FilamentSlot(canvasId: 0, trayId: tray)) }
                }
            } ?? []
    }

    /// The counterpart of ``decodeSlots`` - what `AppViewModel.amsSlotOverrides` persists.
    public static func encodeSlots(_ slots: [FilamentSlot]) -> String {
        slots.map { "\($0.canvasId)\(canvasSeparator)\($0.trayId)" }.joined(separator: String(prefSeparator))
    }

    // MARK: - Slots and labels

    /// Available physical AMS/Canvas slots: reported trays if present, else 4 fallback slots S1..S4.
    /// `MultiColourMapping.kt:129`.
    public static func availableSlots(reported: [LoadedTray]) -> [FilamentSlot] {
        let sorted = reported.sorted { ($0.canvasId, $0.trayId) < ($1.canvasId, $1.trayId) }
        let slots = Set(sorted.map { FilamentSlot(canvasId: $0.canvasId, trayId: $0.trayId) })
            .sorted { ($0.canvasId, $0.trayId) < ($1.canvasId, $1.trayId) }
        if !slots.isEmpty { return slots }
        return (0..<defaultAmsTrayCount).map { FilamentSlot(canvasId: 0, trayId: $0) }
    }

    /// Human label for a slot ("S1".."S4", or "C1·S1" when more than one Canvas is present).
    /// `MultiColourMapping.kt:139`.
    public static func formatSlotTag(_ slot: FilamentSlot, multiCanvas: Bool = false) -> String {
        multiCanvas
            ? "C\(slot.canvasId + 1)·S\(slot.trayId + 1)"
            : "S\(slot.trayId + 1)"
    }

    // MARK: - Resolving

    /// Resolves every model filament to an AMS/Canvas spool and local slicer filament preset.
    ///
    /// - Honours explicit `overrides` (index -> FilamentSlot) when that slot exists in `availableSlots`.
    /// - Otherwise auto-matches each filament to the closest unused loaded tray by material type + colour.
    /// - Falls back cleanly to S1..S4 with local type-matched presets when the printer reports no trays.
    ///
    /// `MultiColourMapping.kt:156`. Kotlin reserves overridden slots *first* so auto-matching can't
    /// steal one that the user picked, then matches used filaments before unused ones so an unused
    /// template slot doesn't take the best colour match away from a filament that prints.
    public static func resolveAssignments(
        modelFilaments: [ModelFilament],
        reportedTrays: [LoadedTray],
        compatiblePresets: [String],
        overrides: [Int: FilamentSlot] = [:],
        fallbackPreset: String = "",
        /// The profile the user picked for a reported spool, if any; it beats every guess.
        trayProfileOverride: (LoadedTray) -> String? = { _ in nil }
    ) -> [ResolvedFilamentAssignment] {
        if modelFilaments.isEmpty { return [] }
        let sortedTrays = reportedTrays.sorted { ($0.canvasId, $0.trayId) < ($1.canvasId, $1.trayId) }
        let trayBySlot = Dictionary(
            uniqueKeysWithValues: sortedTrays.map { (FilamentSlot(canvasId: $0.canvasId, trayId: $0.trayId), $0) }
        )
        let pool = availableSlots(reported: sortedTrays)
        var claimedSlots = Set<FilamentSlot>()

        var chosenSlots = [Int: FilamentSlot]()
        for mf in modelFilaments {
            if let ov = overrides[mf.index], pool.contains(ov) {
                chosenSlots[mf.index] = ov
                claimedSlots.insert(ov)
            }
        }

        // Used filaments first: an unused template slot must not take the best colour match.
        let remainingOrder = modelFilaments
            .filter { chosenSlots[$0.index] == nil }
            .sorted { a, b in
                if a.used != b.used { return a.used }
                return a.index < b.index
            }

        for mf in remainingOrder {
            let picked: FilamentSlot
            if !sortedTrays.isEmpty {
                picked = pickBestTraySlot(mf, sortedTrays, claimedSlots)
            } else {
                picked = pool[mf.index % pool.count]
            }
            chosenSlots[mf.index] = picked
            claimedSlots.insert(picked)
        }

        return modelFilaments.map { mf in
            let slot = chosenSlots[mf.index] ?? pool[mf.index % pool.count]
            let tray = trayBySlot[slot]
            let trayType = (tray?.type.isEmpty == false) ? tray!.type : mf.type
            // The user's pick for the spool, then the 3MF's own preset when this printer has it,
            // then the spool's reported name/type ("Rapid PETG" before "PETG"). `MultiColourMapping.kt:206`.
            let picked = tray.flatMap(trayProfileOverride).flatMap { compatiblePresets.contains($0) ? $0 : nil }
            let filePreset = mf.preset.isEmpty
                ? nil
                : compatiblePresets.first { $0.caseInsensitiveCompare(mf.preset) == .orderedSame }
            let guessed = tray.map { matchTrayPreset(compatiblePresets, name: $0.name, type: trayType) }
                ?? matchPreset(compatiblePresets, mf.preset, trayType)
            let preset =
                picked ?? filePreset ?? guessed
                ?? (fallbackPreset.isEmpty ? nil : fallbackPreset)
                ?? compatiblePresets.first ?? ""
            let spoolColor = normalizeHex(tray?.colorHex) ?? mf.colorHex
            return ResolvedFilamentAssignment(
                modelIndex: mf.index,
                modelType: mf.type,
                modelColorHex: mf.colorHex,
                used: mf.used,
                slot: slot,
                preset: preset,
                spoolColorHex: spoolColor,
                spoolType: trayType,
                matchedTray: tray
            )
        }
    }

    /// The nearest unclaimed tray for one filament: material compatibility dominates, RGB distance
    /// breaks ties. `MultiColourMapping.kt:212` - a type mismatch costs 1_000_000, more than any
    /// possible colour distance (3 × 255² ≈ 195_075), so a wrong material is never preferred.
    private static func pickBestTraySlot(
        _ mf: ModelFilament,
        _ trays: [LoadedTray],
        _ claimed: Set<FilamentSlot>
    ) -> FilamentSlot {
        let unclaimed = trays.filter { !claimed.contains(FilamentSlot(canvasId: $0.canvasId, trayId: $0.trayId)) }
        let candidates = unclaimed.isEmpty ? trays : unclaimed
        let best = candidates.min { a, b in
            score(a, mf) < score(b, mf)
        } ?? trays[0]
        return FilamentSlot(canvasId: best.canvasId, trayId: best.trayId)
    }

    private static func score(_ tray: LoadedTray, _ mf: ModelFilament) -> Int {
        let typePenalty = typesCompatible(mf.type, tray.type) ? 0 : 1_000_000
        return typePenalty + colorDistanceSq(mf.colorHex, tray.colorHex)
    }

    /// `MultiColourMapping.kt:226` - "PLA+", "PLA Basic", "PLA Matte", "PLA Silk" all count as PLA.
    static func typesCompatible(_ modelType: String, _ trayType: String) -> Bool {
        let a = modelType.trimmingCharacters(in: .whitespaces).uppercased()
        let b = trayType.trimmingCharacters(in: .whitespaces).uppercased()
        if a.isEmpty || b.isEmpty { return true }
        if a == b { return true }
        return baseType(a) == baseType(b)
    }

    private static func baseType(_ type: String) -> String {
        var s = type
        for sep in [" ", "-", "+"] {
            if let i = s.firstIndex(of: Character(sep)) { s = String(s[..<i]) }
        }
        return s
    }

    /// The local filament preset to slice with for a given type. `MultiColourMapping.kt:239`:
    /// prefer the file's own preset, then a friendly-name match ("Elegoo PLA Basic @0.4" → "PLA Basic"),
    /// then a substring match, then the type's base name, then anything.
    /// The preset for a spool the printer reported, trying its `filament_name` before its type: a spool
    /// can report `type = "PETG"` for Rapid PETG too, and matching on the type alone always landed on
    /// plain "Elegoo PETG". The name only counts when it names a preset outright (a bare brand like
    /// "ELEGOO" or "Generic" must not win); otherwise this is `matchPreset` on the type.
    /// `MultiColourMapping.kt:278`.
    public static func matchTrayPreset(_ compatible: [String], name: String, type: String) -> String? {
        var cleanName = name.trimmingCharacters(in: .whitespaces)
        if let r = cleanName.range(of: "^elegoo\\s+", options: [.regularExpression, .caseInsensitive]) {
            cleanName.removeSubrange(r)
        }
        let cleanType = type.trimmingCharacters(in: .whitespaces)
        if !cleanName.isEmpty, cleanName.caseInsensitiveCompare(cleanType) != .orderedSame,
           let named = compatible.first(where: { MaterialOption.friendlyMaterial($0).caseInsensitiveCompare(cleanName) == .orderedSame }) {
            return named
        }
        return matchPreset(compatible, "", cleanType.isEmpty ? name : type)
    }

    /// Every compatible preset, the spool's own material family first ("PETG" -> PETG, PETG HF,
    /// Rapid PETG, PETG-CF, ...), so the Filament profile menu opens on the useful part of a list that
    /// runs to dozens of presets per printer. `MultiColourMapping.kt:299`.
    public static func presetsForType(_ compatible: [String], type: String) -> [String] {
        let base = baseType(type.trimmingCharacters(in: .whitespaces))
        if base.isEmpty { return compatible }
        func inFamily(_ p: String) -> Bool {
            let name = p.range(of: " @").map { String(p[..<$0.lowerBound]) } ?? p
            return name.range(of: base, options: .caseInsensitive) != nil
        }
        return compatible.filter(inFamily) + compatible.filter { !inFamily($0) }
    }

    public static func matchPreset(_ compatible: [String], _ preferredPreset: String, _ type: String) -> String? {
        if compatible.isEmpty { return nil }
        if !preferredPreset.isEmpty {
            if let exact = compatible.first(where: { $0.caseInsensitiveCompare(preferredPreset) == .orderedSame }) {
                return exact
            }
        }
        let cleanType = type.trimmingCharacters(in: .whitespaces)
        if cleanType.isEmpty { return compatible.first }
        func friendly(_ p: String) -> String {
            var s = p
            if s.hasPrefix("Elegoo ") { s.removeFirst("Elegoo ".count) }
            if let i = s.range(of: " @") { s = String(s[..<i.lowerBound]) }
            return s.isEmpty ? p : s
        }
        if let exact = compatible.first(where: { friendly($0).caseInsensitiveCompare(cleanType) == .orderedSame }) {
            return exact
        }
        if let partial = compatible.first(where: { friendly($0).range(of: cleanType, options: .caseInsensitive) != nil }) {
            return partial
        }
        let base = baseType(cleanType.uppercased())
        if !base.isEmpty && base != cleanType {
            if let exact = compatible.first(where: { friendly($0).caseInsensitiveCompare(base) == .orderedSame }) {
                return exact
            }
            if let partial = compatible.first(where: { friendly($0).range(of: base, options: .caseInsensitive) != nil }) {
                return partial
            }
        }
        return compatible.first
    }

    /// Squared RGB distance; an unparseable colour is as far as possible (200_000, `MultiColourMapping.kt:266`).
    static func colorDistanceSq(_ hexA: String?, _ hexB: String?) -> Int {
        guard let a = parseRgb(hexA), let b = parseRgb(hexB) else { return 200_000 }
        let dr = a[0] - b[0], dg = a[1] - b[1], db = a[2] - b[2]
        return dr * dr + dg * dg + db * db
    }

    /// `#rrggbb` (or `#aarrggbb`) in upper case, or nil. Kotlin's `normalizeHex`, reimplemented here
    /// because the Android one sits behind an `AppViewModel` that this port does not have; it has to
    /// agree exactly, since the same string reaches the INI, the preview and the slicer.
    public static func normalizeHex(_ raw: String?) -> String? {
        guard let raw else { return nil }
        var cleaned = raw.trimmingCharacters(in: .whitespaces)
        if cleaned.hasPrefix("#") { cleaned.removeFirst() }
        let rgb: String
        switch cleaned.count {
        case 6: rgb = cleaned
        case 8: rgb = String(cleaned.dropFirst(2))
        default: return nil
        }
        guard rgb.allSatisfy({ $0.isNumber || ("a"..."f").contains($0.lowercased()) }) else { return nil }
        return "#\(rgb.uppercased())"
    }

    private static func parseRgb(_ hex: String?) -> [Int]? {
        guard let norm = normalizeHex(hex) else { return nil }
        let rgb = String(norm.dropFirst())
        return [
            Int(rgb.prefix(2), radix: 16),
            Int(rgb.dropFirst(2).prefix(2), radix: 16),
            Int(rgb.dropFirst(4).prefix(2), radix: 16),
        ].allSatisfy { $0 != nil } ? [
            Int(rgb.prefix(2), radix: 16)!,
            Int(rgb.dropFirst(2).prefix(2), radix: 16)!,
            Int(rgb.dropFirst(4).prefix(2), radix: 16)!,
        ] : nil
    }

    // MARK: - What the printer and the slicer are told

    /// Builds the printer `slot_map` entries (`t = 0..N-1`) from the active multi-colour assignments.
    /// `MultiColourMapping.kt:289` - the printer's own protocol shape, see `PrintSlot`.
    public static func toPrintSlots(_ assignments: [ResolvedFilamentAssignment]) -> [PrintSlot] {
        assignments.map { PrintSlot(t: $0.modelIndex, canvasId: $0.slot.canvasId, trayId: $0.slot.trayId) }
    }

    /// Builds multi-colour INI overrides (colours, wipe tower, single-extruder multi-material flag).
    /// `MultiColourMapping.kt:296` - the keys are what the slicer core reads, so the names are copied
    /// verbatim rather than renamed to Swift conventions.
    public static func buildIniOverrides(_ assignments: [ResolvedFilamentAssignment], singleNozzle: Bool = true) -> String {
        if assignments.isEmpty { return "" }
        let colours = assignments
            .map { normalizeHex($0.spoolColorHex) ?? "#26A69A" }
            .joined(separator: ";")
        var lines = ["filament_colour=\(colours)", "filament_multi_colour=\(colours)"]
        if singleNozzle && assignments.count > 1 { lines.append("single_extruder_multi_material=1") }
        if assignments.count > 1 {
            // Orca's prime-tower key (`wipe_tower` is not a libslic3r option and was dropped
            // silently). `purge_in_prime_tower` stays with the printer profile: 0 on CC2, which
            // purges via M6211 into the waste chute so the prime tower stays compact.
            lines.append("enable_prime_tower=1")
        }
        return lines.joined(separator: "\n") + "\n"
    }
}
