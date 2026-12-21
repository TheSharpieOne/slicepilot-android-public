//
//  GcodeStats.swift
//
//  Port of `GcodeStats` and `GcodePreviewParser.parseStats` from
//  `android/app/src/main/java/world/yemyat/slicepilot/model/GcodePreview.kt`.
//

import Foundation

public struct GcodeStats: Hashable, Sendable {
    public let estimatedSeconds: Int?
    public let filamentMm: Float?
    public let filamentGrams: Float?
    public let layerCount: Int?
    public let filamentType: String?
    public let filamentColor: String?
    public let filamentColors: [String]
    public let nozzleDiameter: Float?
    public let fileSizeBytes: Int64

    public init(
        estimatedSeconds: Int? = nil,
        filamentMm: Float? = nil,
        filamentGrams: Float? = nil,
        layerCount: Int? = nil,
        filamentType: String? = nil,
        filamentColor: String? = nil,
        filamentColors: [String] = [],
        nozzleDiameter: Float? = nil,
        fileSizeBytes: Int64 = 0
    ) {
        self.estimatedSeconds = estimatedSeconds
        self.filamentMm = filamentMm
        self.filamentGrams = filamentGrams
        self.layerCount = layerCount
        self.filamentType = filamentType
        self.filamentColor = filamentColor
        self.filamentColors = filamentColors
        self.nozzleDiameter = nozzleDiameter
        self.fileSizeBytes = fileSizeBytes
    }

    public var estimatedTimeLabel: String? {
        guard let s = estimatedSeconds, s > 0 else { return nil }
        let h = s / 3600
        let m = (s % 3600) / 60
        let sec = s % 60
        if h > 0 { return String(localized: "\(h)h \(m)m \(sec)s") }
        if m > 0 { return String(localized: "\(m)m \(sec)s") }
        return String(localized: "\(sec)s")
    }
}

public enum GcodeStatsParser {
    /// Parses ElegooSlicer / OrcaSlicer / PrusaSlicer comment metadata from a sliced G-code file.
    public static func parse(url: URL) -> GcodeStats {
        let size = (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?.int64Value ?? 0
        guard let text = try? String(contentsOf: url, encoding: .utf8) else {
            return GcodeStats(fileSizeBytes: size)
        }

        var est: Int?
        var mm: Float?
        var grams: Float?
        var layers: Int?
        var countedLayers = 0
        var ftype: String?
        var fcolor: String?
        var fcolors: [String] = []
        var nozzle: Float?

        text.enumerateLines { raw, _ in
            guard raw.hasPrefix(";") else { return }
            let line = raw.drop(while: { $0 == ";" || $0 == " " })
            if line.hasPrefix("LAYER_CHANGE") {
                countedLayers += 1
            } else if line.hasPrefix("LAYER_COUNT:") {
                let val = line.dropFirst("LAYER_COUNT:".count).trimmingCharacters(in: .whitespaces)
                if let n = Int(val) { layers = n }
            } else if line.hasPrefix("total layer number:"), layers == nil {
                let val = line.dropFirst("total layer number:".count).trimmingCharacters(in: .whitespaces)
                if let n = Int(val) { layers = n }
            } else if line.hasPrefix("estimated printing time") {
                if let eq = line.firstIndex(of: "=") {
                    let val = line[line.index(after: eq)...].trimmingCharacters(in: .whitespaces)
                    if let secs = parseTimeLabel(val) { est = secs }
                }
            } else if line.hasPrefix("model printing time:"), est == nil {
                let str = String(line)
                let tail: String
                if let r = str.range(of: "total estimated time:") {
                    tail = String(str[r.upperBound...])
                } else {
                    tail = String(str.dropFirst("model printing time:".count))
                }
                let beforeSemi = tail.split(separator: ";").first.map(String.init) ?? tail
                if let secs = parseTimeLabel(beforeSemi.trimmingCharacters(in: .whitespaces)) { est = secs }
            } else if line.hasPrefix("filament used [mm]") {
                if let eq = line.firstIndex(of: "=") {
                    mm = parseFloatSum(String(line[line.index(after: eq)...]))
                }
            } else if line.hasPrefix("total filament used [g]") {
                if let eq = line.firstIndex(of: "=") {
                    grams = parseFloatSum(String(line[line.index(after: eq)...]))
                }
            } else if line.hasPrefix("filament used [g]"), grams == nil {
                if let eq = line.firstIndex(of: "=") {
                    grams = parseFloatSum(String(line[line.index(after: eq)...]))
                }
            } else if line.hasPrefix("filament_type") {
                if let eq = line.firstIndex(of: "=") {
                    ftype = line[line.index(after: eq)...].trimmingCharacters(in: .whitespaces)
                }
            } else if line.hasPrefix("filament_colour"),
                      line.split(separator: "=", maxSplits: 1).first?.trimmingCharacters(in: .whitespaces) == "filament_colour" {
                // Exact key: `filament_colour_type = 1;1` follows in the config footer.
                if let eq = line.firstIndex(of: "=") {
                    let val = line[line.index(after: eq)...].trimmingCharacters(in: .whitespaces)
                    if !val.isEmpty {
                        fcolor = val
                        fcolors = val
                            .split(whereSeparator: { $0 == ";" || $0 == "|" || $0 == "," })
                            .map { $0.trimmingCharacters(in: CharacterSet(charactersIn: " \"")) }
                            .filter { !$0.isEmpty }
                    }
                }
            } else if line.hasPrefix("nozzle_diameter") {
                if let eq = line.firstIndex(of: "=") {
                    let val = line[line.index(after: eq)...]
                        .trimmingCharacters(in: .whitespaces)
                        .split(whereSeparator: { $0 == "," || $0 == ";" })
                        .first
                        .map(String.init) ?? ""
                    nozzle = Float(val)
                }
            }
        }

        let finalLayers = layers ?? (countedLayers > 0 ? countedLayers : nil)
        return GcodeStats(
            estimatedSeconds: est,
            filamentMm: mm,
            filamentGrams: grams,
            layerCount: finalLayers,
            filamentType: ftype,
            filamentColor: fcolor,
            filamentColors: fcolors,
            nozzleDiameter: nozzle,
            fileSizeBytes: size
        )
    }

    private static func parseFloatSum(_ raw: String) -> Float? {
        let vals = raw
            .split(whereSeparator: { $0 == "," || $0 == ";" || $0 == "|" })
            .compactMap { Float($0.trimmingCharacters(in: .whitespaces)) }
        return vals.isEmpty ? nil : vals.reduce(0, +)
    }

    static func parseTimeLabel(_ s: String) -> Int? {
        var total = 0
        var num = ""
        for ch in s {
            if ch.isNumber {
                num.append(ch)
            } else if !num.isEmpty {
                guard let v = Int(num) else { return nil }
                switch ch {
                case "d": total += v * 86400
                case "h": total += v * 3600
                case "m": total += v * 60
                case "s": total += v
                default: break
                }
                num = ""
            }
        }
        return total > 0 ? total : nil
    }
}
