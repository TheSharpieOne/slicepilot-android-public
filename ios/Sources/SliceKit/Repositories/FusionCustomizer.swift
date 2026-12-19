//
//  FusionCustomizer.swift
//
//  Port of `android/app/src/main/java/world/yemyat/slicepilot/repo/FusionCustomizer.kt`.
//  Parses and serializes MakerWorld Fusion 360 (`.f3d`) parametric schemas from
//  `designExtension.model_files[].fusionF3D.parameters`.
//

import Foundation

public enum FusionCustomizer {
    public struct Param: Hashable, Identifiable, Sendable {
        public var id: String { name }
        public let name: String
        public let defaultValue: String
        public let unit: String
        public let comment: String
        public let min: Double?
        public let max: Double?
        public let step: Double?
        public let isInt: Bool
        public let isString: Bool

        public var hasSlider: Bool {
            guard !isString, let min, let max else { return false }
            return max > min
        }
    }

    /// Parses `fusionF3D.parameters` (`parametersObject:{...}`) into editable `Param` entries.
    public static func parse(_ raw: String) -> [Param] {
        var text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if text.hasPrefix("parametersObject:") {
            text = String(text.dropFirst("parametersObject:".count)).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        guard text.hasPrefix("{"),
              let data = text.data(using: .utf8),
              let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        else { return [] }

        let all = root["allParameters"] as? [String: Any]
        let user = root["userParameters"] as? [String: Any]
        guard let source = (all?.isEmpty == false ? all : user), !source.isEmpty else {
            return []
        }

        // Prefer favorite/user parameter order when available, then any remaining keys sorted.
        var orderedKeys: [String] = []
        var seen = Set<String>()
        if let user {
            for k in user.keys.sorted() where source[k] != nil && seen.insert(k).inserted {
                orderedKeys.append(k)
            }
        }
        for k in source.keys.sorted() where seen.insert(k).inserted {
            orderedKeys.append(k)
        }

        var out: [Param] = []
        out.reserveCapacity(orderedKeys.count)
        for key in orderedKeys {
            guard let obj = source[key] as? [String: Any] else { continue }
            let fallback = user?[key] as? [String: Any]
            let name = (ModelBrowserHTTP.stringValue(obj["name"]) ?? key).trimmingCharacters(in: .whitespacesAndNewlines)
            let resolvedName = name.isEmpty ? key : name
            let unit = (ModelBrowserHTTP.stringValue(obj["unit"]) ?? ModelBrowserHTTP.stringValue(fallback?["unit"]) ?? "")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            let comment = (ModelBrowserHTTP.stringValue(obj["comment"]) ?? "")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            let rawExpr = (ModelBrowserHTTP.stringValue(obj["expression"]) ?? ModelBrowserHTTP.stringValue(fallback?["expression"]) ?? "")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            let stripped = stripUnit(rawExpr, unit: unit)
            let isQuoted = stripped.count >= 2 && (
                (stripped.hasPrefix("\"") && stripped.hasSuffix("\"")) ||
                    (stripped.hasPrefix("'") && stripped.hasSuffix("'"))
            )
            let num = isQuoted ? nil : Double(stripped)
            let minVal = doubleValue(obj["min"])
            let maxVal = doubleValue(obj["max"])
            let stepVal = doubleValue(obj["step"]).flatMap { $0 > 0 ? abs($0) : nil }
            let isString = isQuoted || num == nil
            let isInt = !isString
                && num.map(isWhole) == true
                && (stepVal.map(isWhole) ?? true)
                && (minVal.map(isWhole) ?? true)
                && (maxVal.map(isWhole) ?? true)
            let value: String
            if isQuoted {
                value = String(stripped.dropFirst().dropLast())
            } else if let num {
                value = formatNumber(num, isInt: isInt)
            } else {
                value = stripped
            }
            out.append(Param(
                name: resolvedName,
                defaultValue: value,
                unit: unit,
                comment: comment,
                min: minVal,
                max: maxVal,
                step: stepVal,
                isInt: isInt,
                isString: isString
            ))
        }
        return out
    }

    /// Serializes parameter values into MakerWorld's `POST creation-service/fusion/stl`
    /// `parameters` JSON string: keys strictly sorted alphabetically, numeric expressions as
    /// JSON numbers (whole numbers without `.0`), and strings wrapped in single quotes.
    public static func toParametersJson(params: [Param], values: [String: String]) -> String {
        let sortedParams = params.sorted { $0.name < $1.name }
        var pairs: [String] = []
        pairs.reserveCapacity(sortedParams.count)
        for p in sortedParams {
            let raw = (values[p.name] ?? p.defaultValue).trimmingCharacters(in: .whitespacesAndNewlines)
            let encodedKey = jsonString(p.name)
            if p.isString {
                let unquoted: String
                if raw.count >= 2 && (
                    (raw.hasPrefix("\"") && raw.hasSuffix("\"")) ||
                        (raw.hasPrefix("'") && raw.hasSuffix("'"))
                ) {
                    unquoted = String(raw.dropFirst().dropLast())
                } else {
                    unquoted = raw
                }
                pairs.append("\(encodedKey):\(jsonString("'\(unquoted)'"))")
            } else {
                let stripped = stripUnit(raw, unit: p.unit)
                let num = Double(stripped) ?? Double(stripUnit(p.defaultValue, unit: p.unit))
                if let num, num.isFinite {
                    let rendered = isWhole(num) ? String(Int64(num.rounded())) : formatNumber(num, isInt: false)
                    pairs.append("\(encodedKey):\(rendered)")
                } else {
                    pairs.append("\(encodedKey):\(jsonString("'\(stripped)'"))")
                }
            }
        }
        return "{\(pairs.joined(separator: ","))}"
    }

    static func stripUnit(_ expression: String, unit: String) -> String {
        let trimmed = expression.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !unit.isEmpty else { return trimmed }
        let pattern = "\\s*\(NSRegularExpression.escapedPattern(for: unit))\\s*$"
        guard let re = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive]) else {
            return trimmed
        }
        let range = NSRange(trimmed.startIndex..<trimmed.endIndex, in: trimmed)
        return re.stringByReplacingMatches(in: trimmed, range: range, withTemplate: "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func doubleValue(_ any: Any?) -> Double? {
        if let d = any as? Double, d.isFinite { return d }
        if let i = any as? Int { return Double(i) }
        if let i = any as? Int64 { return Double(i) }
        if let n = any as? NSNumber {
            let d = n.doubleValue
            return d.isFinite ? d : nil
        }
        if let s = any as? String { return Double(s.trimmingCharacters(in: .whitespacesAndNewlines)) }
        return nil
    }

    private static func isWhole(_ v: Double) -> Bool {
        abs(v - floor(v + 1e-9)) < 1e-6
    }

    private static func formatNumber(_ v: Double, isInt: Bool) -> String {
        if isInt || isWhole(v) {
            return String(Int64(v.rounded()))
        }
        var s = String(format: "%.4f", locale: Locale(identifier: "en_US_POSIX"), v)
        while s.contains(".") && s.hasSuffix("0") { s.removeLast() }
        if s.hasSuffix(".") { s.removeLast() }
        return s
    }

    private static func jsonString(_ value: String) -> String {
        guard let data = try? JSONSerialization.data(withJSONObject: [value]),
              let arr = String(data: data, encoding: .utf8),
              arr.count >= 2
        else { return "\"\"" }
        return String(arr.dropFirst().dropLast())
    }
}
