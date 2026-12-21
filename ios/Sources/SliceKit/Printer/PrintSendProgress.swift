//
//  PrintSendProgress.swift
//
//  Maps the upload/print status lines a transport reports onto the print screen's step + bar
//  (Android `AppViewModel.applyPrintStatus`). An "Uploading G-code… N%" line moves the bar
//  through the upload step's share in proportion to the bytes sent, so a slow upload visibly
//  advances instead of sitting on one fixed value, and "Upload complete" parks it at the end
//  of that share while the printer processes the file.
//

import Foundation

public enum PrintSendProgress {
    /// Where the bar sits when the upload step starts, and where a finished upload leaves it.
    public static let uploadStart = 0.20
    public static let uploadEnd = 0.78

    /// The step index and bar value after `text`. Neither ever moves backwards.
    public static func apply(text: String, stepIndex: Int, progress: Double) -> (stepIndex: Int, progress: Double) {
        let english = englishEquivalent(text)
        let lower = english.lowercased()
        let step: Int
        let target: Double
        if lower.contains("start") {
            step = 3
            target = 0.92
        } else if lower.contains("download") || lower.contains("prepar") || lower.contains("send") {
            step = 2
            target = 0.80
        } else if lower.contains("upload") {
            step = 1
            if lower.contains("upload complete") {
                target = uploadEnd
            } else if let pct = uploadPercent(english) {
                target = uploadStart + (uploadEnd - uploadStart) * Double(pct) / 100.0
            } else {
                target = uploadStart
            }
        } else {
            return (stepIndex, progress)
        }
        return (max(stepIndex, step), max(progress, target))
    }

    /// Status lines the transports report, as their `Localizable.strings` keys. The lines arrive
    /// localized (`String(localized:)`), so `apply` maps a line back to its English key before the
    /// keyword rules above run; a line not listed here is matched as-is (fine in English).
    static let statusKeys: [String] = [
        "Preparing G-code…",
        "Uploading to printer…",
        "Sending print job…",
        "Starting print…",
        "Starting print on %@…",
        "Uploading G-code…",
        "Uploading G-code… %lld%%",
        "Uploading G-code to %@…",
        "Uploading G-code to OctoPrint…",
        "Uploading G-code to PrusaLink…",
        "Uploading G-code to FlashForge…",
        "Uploading G-code to Creality OS…",
        "Uploading G-code via FTPS to Bambu Lab…",
        "Uploading G-code to Anycubic LAN…",
        "Upload complete — waiting for the printer to process the file…",
        "Waiting for a printer connection slot…",
        "Requesting Elegoo Cloud credentials…",
        "Requesting Elegoo Cloud upload slot…",
        "Uploading to Elegoo Cloud… %lld%%",
        "Upload complete — waiting for Elegoo Cloud…",
        "Preparing printer download…",
        "Printer downloading… %lld%%",
        "Printer downloading G-code…",
        "Preparing 3MF package…",
        "Creating Bambu Cloud project…",
        "Uploading project metadata…",
        "Uploading sliced file to Bambu Cloud…",
        "Registering print job…",
    ]

    /// `text` rewritten as the English status line it was localized from (numbers kept), or `text`
    /// itself when it is English already or not a known status line.
    static func englishEquivalent(_ text: String) -> String {
        for key in statusKeys {
            let localized = Bundle.main.localizedString(forKey: key, value: nil, table: nil)
            guard localized != key, let captures = match(text, format: localized) else { continue }
            var english = key.replacingOccurrences(of: "%%", with: "%")
            if let number = captures.number {
                english = english.replacingOccurrences(of: "%lld", with: number)
            }
            return english.replacingOccurrences(of: "%@", with: "…")
        }
        return text
    }

    private struct FormatMatch {
        let number: String?
    }

    /// Matches `text` against a localized format (`%lld`, `%@`, positional `%1$lld`, `%%`);
    /// returns the integer argument when there is one.
    private static func match(_ text: String, format: String) -> FormatMatch? {
        var pattern = "^"
        var rest = Substring(format)
        var numberGroup: Int?
        var groups = 0
        while let r = rest.range(of: #"%(\d+\$)?(lld|@)|%%"#, options: .regularExpression) {
            pattern += NSRegularExpression.escapedPattern(for: String(rest[..<r.lowerBound]))
            let spec = rest[r]
            if spec == "%%" {
                pattern += "%"
            } else if spec.hasSuffix("lld") {
                groups += 1
                numberGroup = groups
                pattern += #"(\d+)"#
            } else {
                groups += 1
                pattern += "(.+?)"
            }
            rest = rest[r.upperBound...]
        }
        pattern += NSRegularExpression.escapedPattern(for: String(rest)) + "$"
        guard let regex = try? NSRegularExpression(pattern: pattern),
              let m = regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text))
        else { return nil }
        guard let g = numberGroup, let range = Range(m.range(at: g), in: text) else { return FormatMatch(number: nil) }
        return FormatMatch(number: String(text[range]))
    }

    /// The `N` of an "… N%" status line, clamped to 0...100.
    public static func uploadPercent(_ text: String) -> Int? {
        guard let match = text.firstMatch(of: #/(\d{1,3})\s*%/#), let n = Int(match.1) else { return nil }
        return min(100, max(0, n))
    }
}
