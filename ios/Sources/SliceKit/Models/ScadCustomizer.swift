//
//  ScadCustomizer.swift
//
//  Port of `android/app/src/main/java/world/yemyat/slicepilot/repo/ScadCustomizer.kt`.
//  Parses standard OpenSCAD Customizer declarations used by MakerWorld's Parametric Model Maker
//  out of a `.scad` source and applies edited values back while preserving comments & formatting.
//

import Foundation

public enum ScadCustomizer {
    public struct ChoiceOption: Hashable, Sendable {
        public let value: String
        public let label: String

        public init(value: String, label: String) {
            self.value = value
            self.label = label
        }
    }

    public struct Param: Hashable, Identifiable, Sendable {
        public enum Kind: Hashable, Sendable {
            case text(isQuoted: Bool, isFont: Bool, isColor: Bool)
            case choice(options: [ChoiceOption], isQuoted: Bool)
            case slider(min: Double, max: Double, step: Double, isInt: Bool)
            case number(isInt: Bool)
            case bool
            case raw
        }

        public var id: String { name }
        public let name: String
        public var value: String
        public let section: String
        public let kind: Kind

        public init(name: String, value: String, section: String = "", kind: Kind) {
            self.name = name
            self.value = value
            self.section = section
            self.kind = kind
        }

        public var boolValue: Bool {
            get { value.caseInsensitiveCompare("true") == .orderedSame }
            set { value = newValue ? "true" : "false" }
        }

        public var isVisibleInForm: Bool {
            if case .raw = kind { return false }
            return true
        }
    }

    private static let sectionRegex = try! NSRegularExpression(pattern: #"^\s*/\*\s*\[([^\]]+)\]\s*\*/\s*$"#)
    private static let declRegex = try! NSRegularExpression(pattern: #"^([A-Za-z_$][\w$]*)\s*=\s*(.+?);(.*)$"#)
    private static let rangeRegex = try! NSRegularExpression(pattern: #"\[\s*(-?[\d.]+)\s*:\s*(-?[\d.]+)(?:\s*:\s*(-?[\d.]+))?\s*\]"#)
    private static let bracketListRegex = try! NSRegularExpression(pattern: #"\[([^\]]+)\]"#)
    private static let hexColorRegex = try! NSRegularExpression(pattern: #"^#(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$"#)
    private static let moduleOrFnRegex = try! NSRegularExpression(pattern: #"^\s*(?:module|function)\s+[A-Za-z_$]"#)

    /// Parses top-level OpenSCAD customizer parameters from `scad`.
    public static func parse(_ scad: String) -> [Param] {
        var out: [Param] = []
        var currentSection = ""
        var hidden = false
        var braceDepth = 0
        var inBlockComment = false

        for rawLine in scad.components(separatedBy: .newlines) {
            let trimmed = rawLine.trimmingCharacters(in: .whitespaces)

            if let secMatch = firstMatch(sectionRegex, in: trimmed),
               let secRange = Range(secMatch.range(at: 1), in: trimmed) {
                let secName = trimmed[secRange].trimmingCharacters(in: .whitespaces)
                hidden = secName.caseInsensitiveCompare("Hidden") == .orderedSame
                currentSection = hidden ? "" : secName
                continue
            }

            if inBlockComment {
                if trimmed.contains("*/") { inBlockComment = false }
                continue
            }
            if trimmed.hasPrefix("/*") && !trimmed.contains("*/") {
                inBlockComment = true
                continue
            }

            if braceDepth == 0 && firstMatch(moduleOrFnRegex, in: rawLine) != nil {
                break
            }

            let codeBeforeComment = stripLineComment(rawLine)
            let prevDepth = braceDepth
            let opens = codeBeforeComment.filter { $0 == "{" }.count
            let closes = codeBeforeComment.filter { $0 == "}" }.count
            braceDepth = max(0, braceDepth + opens - closes)
            if prevDepth > 0 || hidden { continue }

            if let first = rawLine.first, first.isWhitespace { continue }
            let rTrimmed = rawLine.replacingOccurrences(of: #"\s+$"#, with: "", options: .regularExpression)
            guard let m = firstMatch(declRegex, in: rTrimmed),
                  let rName = Range(m.range(at: 1), in: rTrimmed),
                  let rExpr = Range(m.range(at: 2), in: rTrimmed),
                  let rTrail = Range(m.range(at: 3), in: rTrimmed)
            else { continue }

            let name = String(rTrimmed[rName])
            let expr = String(rTrimmed[rExpr])
            let trailing = String(rTrimmed[rTrail])

            let comment = trailing.trimmingCharacters(in: .whitespaces)
            if name.hasPrefix("$") && !comment.contains("//") { continue }

            let raw = expr.trimmingCharacters(in: .whitespaces)
            let inlineComment: String = {
                if let range = comment.range(of: "//") {
                    return String(comment[range.lowerBound...])
                }
                return ""
            }()

            if let param = classifyParam(name: name, raw: raw, inlineComment: inlineComment, section: currentSection) {
                out.append(param)
            }
        }
        return out
    }

    /// Rewrites `scad` with the updated parameter values while preserving comments and layout.
    public static func apply(_ scad: String, params: [Param]) -> String {
        // A design can declare the same name twice; the last one wins, as in OpenSCAD.
        let byName = Dictionary(params.map { ($0.name, $0.value) }, uniquingKeysWith: { _, last in last })
        var lines = scad.components(separatedBy: "\n")
        var braceDepth = 0
        var inBlockComment = false

        for i in lines.indices {
            let rawLine = lines[i]
            let trimmed = rawLine.trimmingCharacters(in: .whitespaces)
            if inBlockComment {
                if trimmed.contains("*/") { inBlockComment = false }
                continue
            }
            if trimmed.hasPrefix("/*") && !trimmed.contains("*/") {
                inBlockComment = true
                continue
            }
            if braceDepth == 0 && firstMatch(moduleOrFnRegex, in: rawLine) != nil {
                break
            }
            let code = stripLineComment(rawLine)
            let prevDepth = braceDepth
            braceDepth = max(0, braceDepth + code.filter { $0 == "{" }.count - code.filter { $0 == "}" }.count)
            if prevDepth > 0 { continue }
            if let first = rawLine.first, first.isWhitespace { continue }

            let rTrimmed = rawLine.replacingOccurrences(of: #"\s+$"#, with: "", options: .regularExpression)
            guard let m = firstMatch(declRegex, in: rTrimmed),
                  let rName = Range(m.range(at: 1), in: rTrimmed),
                  let rTrail = Range(m.range(at: 3), in: rTrimmed)
            else { continue }
            let name = String(rTrimmed[rName])
            guard let updated = byName[name] else { continue }
            let trailing = String(rTrimmed[rTrail])
            lines[i] = "\(name) = \(updated);\(trailing)"
        }
        return lines.joined(separator: "\n")
    }

    private static func classifyParam(name: String, raw: String, inlineComment: String, section: String) -> Param? {
        let num = Double(raw)
        if let rMatch = firstMatch(rangeRegex, in: inlineComment), let num {
            guard let r1 = Range(rMatch.range(at: 1), in: inlineComment),
                  let r2 = Range(rMatch.range(at: 2), in: inlineComment),
                  let a = Double(inlineComment[r1])
            else { return nil }
            let hasStep = rMatch.range(at: 3).location != NSNotFound
            let step: Double
            let b: Double
            if hasStep, let r3 = Range(rMatch.range(at: 3), in: inlineComment),
               let s = Double(inlineComment[r2]), let maxV = Double(inlineComment[r3]) {
                step = s
                b = maxV
            } else if let maxV = Double(inlineComment[r2]) {
                step = 1.0
                b = maxV
            } else {
                return nil
            }
            let lo = min(a, b)
            let hi = max(a, b)
            let isInt = isWhole(lo) && isWhole(hi) && isWhole(step) && isWhole(num)
            return Param(
                name: name,
                value: raw,
                section: section,
                kind: .slider(min: lo, max: hi, step: max(abs(step), isInt ? 1.0 : 0.01), isInt: isInt)
            )
        }

        if let bMatch = firstMatch(bracketListRegex, in: inlineComment),
           firstMatch(rangeRegex, in: inlineComment) == nil,
           let rInner = Range(bMatch.range(at: 1), in: inlineComment) {
            let inner = inlineComment[rInner].trimmingCharacters(in: .whitespaces)
            if inner.contains(",") || inner.contains(":") {
                let isQuoted = raw.hasPrefix("\"") && raw.hasSuffix("\"")
                let options = parseChoiceOptions(inner: inner, isQuoted: isQuoted)
                if options.count >= 2 {
                    return Param(name: name, value: raw, section: section, kind: .choice(options: options, isQuoted: isQuoted))
                }
            }
        }

        if raw == "true" || raw == "false" {
            return Param(name: name, value: raw, section: section, kind: .bool)
        }

        if raw.hasPrefix("\"") && raw.hasSuffix("\"") && raw.count >= 2 {
            let unquoted = unquoteScadString(raw)
            let lowerComment = inlineComment.lowercased()
            let lowerName = name.lowercased()
            let isColor = lowerComment.contains("//color")
                || lowerComment.contains("// color")
                || firstMatch(hexColorRegex, in: unquoted) != nil
            let nameLooksLikeFont = lowerName.contains("font")
                && !lowerName.contains("size")
                && !lowerName.contains("color")
                && !lowerName.contains("colour")
                && !lowerName.contains("height")
                && !lowerName.contains("weight")
                && !lowerName.contains("spacing")
                && !lowerName.contains("scale")
                && !lowerName.contains("offset")
            let isFont = !isColor && (lowerComment.contains("//font") || lowerComment.contains("// font") || nameLooksLikeFont)
            return Param(name: name, value: raw, section: section, kind: .text(isQuoted: true, isFont: isFont, isColor: isColor))
        }

        if let num {
            return Param(name: name, value: raw, section: section, kind: .number(isInt: isWhole(num) && !raw.contains(".")))
        }

        return Param(name: name, value: raw, section: section, kind: .raw)
    }

    private static func parseChoiceOptions(inner: String, isQuoted: Bool) -> [ChoiceOption] {
        var out: [ChoiceOption] = []
        for part in inner.split(separator: ",") {
            let item = part.trimmingCharacters(in: .whitespaces)
            guard !item.isEmpty else { continue }
            if let colon = item.firstIndex(of: ":"), colon > item.startIndex {
                let rawVal = item[..<colon].trimmingCharacters(in: .whitespaces).trimmingCharacters(in: CharacterSet(charactersIn: "\""))
                let label = item[item.index(after: colon)...].trimmingCharacters(in: .whitespaces).trimmingCharacters(in: CharacterSet(charactersIn: "\""))
                let scadVal = isQuoted ? quoteScadString(rawVal) : rawVal
                out.append(ChoiceOption(value: scadVal, label: label.isEmpty ? rawVal : label))
            } else {
                let clean = item.trimmingCharacters(in: CharacterSet(charactersIn: "\""))
                let scadVal = isQuoted ? quoteScadString(clean) : clean
                out.append(ChoiceOption(value: scadVal, label: clean))
            }
        }
        return out
    }

    public static func quoteScadString(_ text: String) -> String {
        var out = "\""
        for ch in text {
            switch ch {
            case "\\": out += "\\\\"
            case "\"": out += "\\\""
            case "\n": out += "\\n"
            case "\r": break
            case "\t": out += "\\t"
            default: out.append(ch)
            }
        }
        out += "\""
        return out
    }

    public static func unquoteScadString(_ literal: String) -> String {
        let inner: Substring
        if literal.count >= 2 && literal.hasPrefix("\"") && literal.hasSuffix("\"") {
            inner = literal.dropFirst().dropLast()
        } else {
            inner = literal[...]
        }
        var out = ""
        var i = inner.startIndex
        while i < inner.endIndex {
            let ch = inner[i]
            let nextIdx = inner.index(after: i)
            if ch == "\\" && nextIdx < inner.endIndex {
                switch inner[nextIdx] {
                case "\\": out.append("\\")
                case "\"": out.append("\"")
                case "n": out.append("\n")
                case "t": out.append("\t")
                case let other: out.append(other)
                }
                i = inner.index(after: nextIdx)
            } else {
                out.append(ch)
                i = nextIdx
            }
        }
        return out
    }

    public static func formatSliderValue(_ value: Double, step: Double, isInt: Bool) -> String {
        if isInt { return "\(Int(value.rounded()))" }
        let safeStep = step > 0 ? step : 0.01
        let snapped = (value / safeStep).rounded() * safeStep
        let decs = min(4, max(1, decimalPlaces(safeStep)))
        let formatted = String(format: "%.\(decs)f", locale: Locale(identifier: "en_US_POSIX"), snapped)
        let trimmed = formatted.replacingOccurrences(of: #"0+$"#, with: "", options: .regularExpression)
            .replacingOccurrences(of: #"\.$"#, with: "", options: .regularExpression)
        return trimmed.isEmpty ? "0" : trimmed
    }

    public static func label(in scad: String, for name: String) -> String {
        let lines = scad.components(separatedBy: .newlines)
        let escaped = NSRegularExpression.escapedPattern(for: name)
        guard let re = try? NSRegularExpression(pattern: "^\(escaped)\\s*=") else {
            return humanizeName(name)
        }
        if let idx = lines.firstIndex(where: {
            !($0.first?.isWhitespace ?? false) && firstMatch(re, in: $0) != nil
        }), idx > 0 {
            var i = idx - 1
            while i >= 0 {
                let t = lines[i].trimmingCharacters(in: .whitespaces)
                guard t.hasPrefix("//") else { break }
                let clean = t.dropFirst(2).trimmingCharacters(in: .whitespaces)
                if !clean.isEmpty && !clean.hasPrefix("[") { return clean }
                i -= 1
            }
        }
        return humanizeName(name)
    }

    public static func humanizeName(_ name: String) -> String {
        let stripped = name.trimmingCharacters(in: CharacterSet(charactersIn: "$_"))
            .replacingOccurrences(of: "_", with: " ")
        let spaced = stripped.replacingOccurrences(
            of: #"([a-z0-9])([A-Z])"#,
            with: "$1 $2",
            options: .regularExpression
        ).replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespaces)
        guard let first = spaced.first else { return name }
        return first.uppercased() + spaced.dropFirst().lowercased()
    }

    private static func stripLineComment(_ line: String) -> String {
        var inQuotes = false
        var escaped = false
        let chars = Array(line)
        for i in chars.indices {
            let c = chars[i]
            if inQuotes {
                if escaped { escaped = false }
                else if c == "\\" { escaped = true }
                else if c == "\"" { inQuotes = false }
            } else {
                if c == "\"" { inQuotes = true }
                else if c == "/" && i + 1 < chars.count && chars[i + 1] == "/" {
                    return String(chars[..<i])
                }
            }
        }
        return line
    }

    private static func isWhole(_ v: Double) -> Bool {
        abs(v - v.rounded()) < 1e-9
    }

    private static func decimalPlaces(_ step: Double) -> Int {
        let s = String(format: "%.6f", locale: Locale(identifier: "en_US_POSIX"), step)
            .replacingOccurrences(of: #"0+$"#, with: "", options: .regularExpression)
        guard let dot = s.firstIndex(of: ".") else { return 0 }
        return s.distance(from: s.index(after: dot), to: s.endIndex)
    }

    private static func firstMatch(_ regex: NSRegularExpression, in text: String) -> NSTextCheckingResult? {
        regex.firstMatch(in: text, range: NSRange(text.startIndex..<text.endIndex, in: text))
    }
}
