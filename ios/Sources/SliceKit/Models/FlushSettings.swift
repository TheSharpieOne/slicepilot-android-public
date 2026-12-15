//
//  FlushSettings.swift
//
//  Port of the flush controls in `android/app/src/main/java/world/yemyat/slicepilot/ui/AppModels.kt`
//  (`FlushMultipliers`, `buildFlushOverrides`, `flushPairKey`, `FlushSwapSet`,
//  `buildFlushMatrixOverride`, `decodeFlushPairs`), public GitHub issue #4.
//
//  The engine purges `flush_volumes_matrix[from][to] x flush_multiplier` mm³ on every colour change
//  (the CC2's M6211 purge length comes straight from it). The app exposes both knobs: a multiplier,
//  and per-colour-pair edits that the native side overlays onto the matrix it computes.
//

import Foundation

/// The multiplier ladder the Advanced sheet stepper walks (1.0 = computed volumes).
public let flushMultipliers: [Float] = [1.0, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0]

/// Upper bound for an edited pair; libslic3r clamps flush volumes to 20000 mm³ as well.
public let maxFlushVolume = 20000

/// `flush_multiplier=` override line. Empty unless the slice swaps filament and the multiplier is
/// above 1.0. POSIX-formatted: a "1,5" from a comma locale would not parse as a ConfigOptionFloats.
public func buildFlushOverrides(multiplier: Float?, swapsFilament: Bool) -> String {
    guard swapsFilament, let multiplier, multiplier > 1.0 else { return "" }
    let clamped = min(multiplier, flushMultipliers.last ?? 3.0)
    return String(format: "flush_multiplier=%.2f\n", locale: Locale(identifier: "en_US_POSIX"), clamped)
}

/// "1.0×", "1.25×", "1.5×": two decimals only when the rung needs them.
public func flushMultiplierLabel(_ v: Float) -> String {
    let pattern = Int((v * 100).rounded()) % 10 == 0 ? "%.1f×" : "%.2f×"
    return String(format: pattern, locale: Locale(identifier: "en_US_POSIX"), v)
}

/// Key for one edited flush pair: canonical `#RRGGBB>#RRGGBB`, or nil for an unreadable colour.
public func flushPairKey(_ fromHex: String, _ toHex: String) -> String? {
    guard let from = MultiColourMapping.normalizeHex(fromHex),
          let to = MultiColourMapping.normalizeHex(toHex) else { return nil }
    return "\(from)>\(to)"
}

/// The filaments a slice swaps between, in slice order (index = tool), as the flush editor and the
/// slice both see them. `colours` are the exact strings written to `filament_colour`.
public struct FlushSwapSet: Hashable, Sendable, Identifiable {
    public let printer: String
    public let presets: [String]
    public let colours: [String]

    /// Identified by what it swaps, so the editor sheet re-opens on a changed spool mapping.
    public var id: String { ([printer] + presets + colours).joined(separator: "|") }

    public init(printer: String, presets: [String], colours: [String]) {
        self.printer = printer
        self.presets = presets
        self.colours = colours
    }
}

/// `flush_volumes_matrix` override carrying only the user's edited pairs: one row-major n x n block
/// for `colours` with -1 for every cell the engine computes itself (the native side fills those and
/// applies an edited cell to every nozzle). Empty when no edited pair is in this slice.
public func buildFlushMatrixOverride(colours: [String], pairs: [String: Int]) -> String {
    guard colours.count >= 2, !pairs.isEmpty else { return "" }
    var edited = 0
    var cells: [String] = []
    for r in colours.indices {
        for c in colours.indices {
            var value = -1
            if r != c, let key = flushPairKey(colours[r], colours[c]), let v = pairs[key] {
                value = min(max(v, 0), maxFlushVolume)
                edited += 1
            }
            cells.append(String(value))
        }
    }
    return edited == 0 ? "" : "flush_volumes_matrix=\(cells.joined(separator: ","))\n"
}

/// Reads the persisted pair map (a JSON object); anything unreadable is dropped.
public func decodeFlushPairs(_ raw: String?) -> [String: Int] {
    guard let raw, let data = raw.data(using: .utf8),
          let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return [:] }
    var out: [String: Int] = [:]
    for (key, value) in object where key.contains(">") {
        guard let v = value as? Int, v >= 0 else { continue }
        out[key] = min(v, maxFlushVolume)
    }
    return out
}

/// The pair map as the JSON object `decodeFlushPairs` reads back; nil when empty.
public func encodeFlushPairs(_ pairs: [String: Int]) -> String? {
    guard !pairs.isEmpty,
          let data = try? JSONSerialization.data(withJSONObject: pairs, options: [.sortedKeys]) else { return nil }
    return String(data: data, encoding: .utf8)
}
