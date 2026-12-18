import Foundation

/// Matches a connected printer's reported model/name/protocol against the bundled OrcaSlicer
/// machine profile catalog without trapping non-Elegoo printers on a hardcoded Elegoo fallback.
/// Mirrors Android `PrinterProfileMatcher.kt`.
public enum PrinterProfileMatcher {
    private static let genericModels: Set<String> = [
        "klipper",
        "moonraker",
        "klipper (moonraker)",
        "klipper moonraker",
        "octoprint",
        "marlin",
        "generic",
        "unknown",
        "printer",
        "3d printer",
        "lan printer",
        "bambu",
        "bambu lab",
        "creality",
        "creality os",
        "prusa",
        "prusalink",
        "flashforge",
        "anycubic",
        "elegoo",
        "snapmaker",
    ]

    /// Extract a standalone nozzle diameter (e.g. "0.4", "0.25") from a machine profile name.
    public static func extractNozzleSize(_ profileName: String) -> String? {
        guard let regex = try? NSRegularExpression(
            pattern: #"(?<![+.\d])(\d+\.\d+)\s+nozzle"#,
            options: [.caseInsensitive]
        ) else { return nil }
        let range = NSRange(profileName.startIndex..., in: profileName)
        guard let match = regex.firstMatch(in: profileName, options: [], range: range),
              match.numberOfRanges > 1,
              let r = Range(match.range(at: 1), in: profileName) else { return nil }
        return String(profileName[r])
    }

    /// Strip the trailing nozzle token to recover the base printer model family name.
    public static func profileModelFamily(_ profileName: String) -> String? {
        guard let regex = try? NSRegularExpression(
            pattern: #"\s*\(?\d+\.\d+(?:\+\d+\.\d+|c)?\s+nozzle\)?\s*$"#,
            options: [.caseInsensitive]
        ) else { return nil }
        let range = NSRange(profileName.startIndex..., in: profileName)
        let stripped = regex.stringByReplacingMatches(in: profileName, options: [], range: range, withTemplate: "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let orig = profileName.trimmingCharacters(in: .whitespacesAndNewlines)
        return (!stripped.isEmpty && stripped != orig) ? stripped : nil
    }

    /// True when `model` is blank or only names a generic transport/protocol rather than a machine.
    public static func isGenericModel(_ model: String) -> Bool {
        let clean = normalizeText(model)
        return clean.isEmpty || genericModels.contains(clean)
    }

    /// Strict matches in `catalog` for a printer's `model` (falling back to `name` when `model` is
    /// generic, e.g. a Snapmaker U1 over Moonraker whose model is "Klipper (Moonraker)").
    public static func strictMatches(
        model: String,
        catalog: [String],
        name: String = ""
    ) -> [String] {
        guard !catalog.isEmpty else { return [] }
        var candidates: [String] = []
        if !isGenericModel(model) { candidates.append(model) }
        if !isGenericModel(name), name.caseInsensitiveCompare(model) != .orderedSame {
            candidates.append(name)
        }
        for raw in candidates {
            let matched = matchSingleQuery(raw, catalog: catalog)
            if !matched.isEmpty { return matched }
        }
        return []
    }

    /// Available single-nozzle diameters for a connected printer, sorted numerically.
    public static func nozzleSizesFor(
        model: String,
        catalog: [String],
        name: String = "",
        currentProfile: String? = nil,
        isKlipperProtocol: Bool = false
    ) -> [String] {
        var matched = strictMatches(model: model, catalog: catalog, name: name)
        if matched.isEmpty,
           let currentProfile,
           catalog.contains(currentProfile),
           let family = profileModelFamily(currentProfile)
        {
            matched = familyMatches(family, catalog: catalog)
        }
        if matched.isEmpty, isKlipperProtocol {
            matched = familyMatches("MyKlipper", catalog: catalog)
        }

        var seen = Set<String>()
        let sizes = matched
            .compactMap { extractNozzleSize($0) }
            .filter { seen.insert($0).inserted }
            .sorted { (Double($0) ?? .greatestFiniteMagnitude) < (Double($1) ?? .greatestFiniteMagnitude) }
        return sizes.isEmpty ? ["0.4"] : sizes
    }

    /// Resolve the best bundled machine profile for a connected printer + desired `nozzle`.
    public static func findProfile(
        model: String,
        nozzle: String,
        catalog: [String],
        name: String = "",
        currentProfile: String? = nil,
        isKlipperProtocol: Bool = false,
        isOctoPrintProtocol: Bool = false
    ) -> String? {
        guard !catalog.isEmpty else { return nil }

        let strict = strictMatches(model: model, catalog: catalog, name: name)
        if !strict.isEmpty {
            return pickForNozzle(strict, nozzle: nozzle)
        }

        if let currentProfile, catalog.contains(currentProfile) {
            if let family = profileModelFamily(currentProfile) {
                let famProfiles = familyMatches(family, catalog: catalog)
                if !famProfiles.isEmpty {
                    return pickForNozzle(famProfiles, nozzle: nozzle)
                }
            }
            return currentProfile
        }

        if isKlipperProtocol {
            let klipper = familyMatches("MyKlipper", catalog: catalog)
            if !klipper.isEmpty { return pickForNozzle(klipper, nozzle: nozzle) }
        }
        if isOctoPrintProtocol {
            let marlin = familyMatches("MyMarlin", catalog: catalog)
            if !marlin.isEmpty { return pickForNozzle(marlin, nozzle: nozzle) }
            let klipper = familyMatches("MyKlipper", catalog: catalog)
            if !klipper.isEmpty { return pickForNozzle(klipper, nozzle: nozzle) }
        }

        let genericKlipper = familyMatches("MyKlipper", catalog: catalog)
        if !genericKlipper.isEmpty { return pickForNozzle(genericKlipper, nozzle: nozzle) }
        return catalog.first {
            $0.localizedCaseInsensitiveContains("Centauri Carbon 2") && extractNozzleSize($0) == "0.4"
        } ?? catalog.first
    }

    /// Machine profiles shown in the Printer selector.
    public static func setupPrinterOptions(
        model: String,
        catalog: [String],
        name: String = "",
        currentProfile: String? = nil,
        dualizedCurrent: String? = nil,
        isKlipperProtocol: Bool = false
    ) -> [String] {
        guard !catalog.isEmpty else { return [] }
        let strict = strictMatches(model: model, catalog: catalog, name: name)
        if !strict.isEmpty {
            let sorted = strict.sorted { a, b in
                let na = extractNozzleSize(a).flatMap(Double.init) ?? .greatestFiniteMagnitude
                let nb = extractNozzleSize(b).flatMap(Double.init) ?? .greatestFiniteMagnitude
                if na != nb { return na < nb }
                let ma = a.contains("+") || a.localizedCaseInsensitiveContains("C nozzle")
                let mb = b.contains("+") || b.localizedCaseInsensitiveContains("C nozzle")
                if ma != mb { return !ma }
                return a < b
            }
            let combined = sorted + [currentProfile, dualizedCurrent].compactMap { $0 }
            let out = deduplicate(combined.filter { catalog.contains($0) })
            if !out.isEmpty { return out }
        }

        var prioritized: [String] = []
        if let currentProfile, catalog.contains(currentProfile) {
            prioritized.append(currentProfile)
            if let fam = profileModelFamily(currentProfile) {
                prioritized.append(contentsOf: familyMatches(fam, catalog: catalog))
            }
        }
        if let dualizedCurrent, catalog.contains(dualizedCurrent) {
            prioritized.append(dualizedCurrent)
        }
        if isKlipperProtocol {
            prioritized.append(contentsOf: familyMatches("MyKlipper", catalog: catalog))
        }
        prioritized.append(contentsOf: catalog.sorted())
        return deduplicate(prioritized)
    }

    private static func familyMatches(_ family: String, catalog: [String]) -> [String] {
        catalog.filter {
            guard let fam = profileModelFamily($0) else { return false }
            return fam.caseInsensitiveCompare(family) == .orderedSame
        }
    }

    private static func pickForNozzle(_ candidates: [String], nozzle: String) -> String {
        let single = candidates.filter {
            !$0.contains("+") && !$0.localizedCaseInsensitiveContains("C nozzle")
        }
        let pool = single.isEmpty ? candidates : single
        return pool.first { extractNozzleSize($0) == nozzle }
            ?? pool.first { extractNozzleSize($0) == "0.4" }
            ?? pool[0]
    }

    private static func matchSingleQuery(_ rawQuery: String, catalog: [String]) -> [String] {
        let canonical = canonicalizeAlias(rawQuery)
        let norm = normalizeText(canonical)
        guard !norm.isEmpty else { return [] }

        let exactFamily = catalog.filter { profile in
            let fam = normalizeText(profileModelFamily(profile) ?? profile)
            return fam == norm || fam.hasSuffix(" \(norm)")
        }
        if !exactFamily.isEmpty { return exactFamily }

        let withoutOriginal: String = {
            if norm.hasPrefix("original ") {
                return String(norm.dropFirst("original ".count)).trimmingCharacters(in: .whitespaces)
            }
            return norm
        }()
        if withoutOriginal != norm, !withoutOriginal.isEmpty {
            let origFamily = catalog.filter { profile in
                let fam = normalizeText(profileModelFamily(profile) ?? profile)
                return fam == withoutOriginal || fam.hasSuffix(" \(withoutOriginal)")
            }
            if !origFamily.isEmpty { return origFamily }
        }

        let tokens = withoutOriginal.split(separator: " ").map(String.init).filter { !$0.isEmpty }
        guard !tokens.isEmpty else { return [] }

        let tokenMatched = catalog.filter { profile in
            let famTokens = normalizeText(profileModelFamily(profile) ?? profile)
                .split(separator: " ")
                .map(String.init)
            return tokens.allSatisfy { famTokens.contains($0) }
        }
        if !tokenMatched.isEmpty {
            let minWords = tokenMatched.map {
                normalizeText(profileModelFamily($0) ?? $0).split(separator: " ").count
            }.min() ?? Int.max
            return tokenMatched.filter {
                normalizeText(profileModelFamily($0) ?? $0).split(separator: " ").count == minWords
            }
        }

        let compact = withoutOriginal.replacingOccurrences(of: " ", with: "")
        if compact.count >= 3 {
            let compactMatched = catalog.filter { profile in
                let famCompact = normalizeText(profileModelFamily(profile) ?? profile)
                    .replacingOccurrences(of: " ", with: "")
                return famCompact == compact || famCompact.hasSuffix(compact)
            }
            if !compactMatched.isEmpty { return compactMatched }
        }

        return []
    }

    private static func canonicalizeAlias(_ raw: String) -> String {
        let norm = normalizeText(raw)
        switch norm {
        case "cc2", "elegoo cc2", "ecc2": return "Elegoo Centauri Carbon 2"
        case "cc1", "cc", "elegoo cc", "ecc": return "Elegoo Centauri Carbon"
        case "c2", "ec2": return "Elegoo Centauri 2"
        case "x1c", "bambu x1c", "bambu lab x1c": return "Bambu Lab X1 Carbon"
        case "a1m", "a1 mini", "bambu a1 mini": return "Bambu Lab A1 mini"
        case "a1", "bambu a1": return "Bambu Lab A1"
        case "p1s", "bambu p1s": return "Bambu Lab P1S"
        case "p1p", "bambu p1p": return "Bambu Lab P1P"
        case "p2s", "bambu p2s": return "Bambu Lab P2S"
        case "x1e", "bambu x1e": return "Bambu Lab X1E"
        case "h2d", "bambu h2d": return "Bambu Lab H2D"
        case "h2s", "bambu h2s": return "Bambu Lab H2S"
        case "h2d pro", "bambu h2d pro": return "Bambu Lab H2D Pro"
        case "h2c", "bambu h2c": return "Bambu Lab H2C"
        case "x2d", "bambu x2d": return "Bambu Lab X2D"
        case "a2l", "bambu a2l": return "Bambu Lab A2L"
        case "u1", "snapmaker u1": return "Snapmaker U1"
        case "ad5m", "a5m": return "Flashforge Adventurer 5M"
        case "ad5m pro", "a5m pro": return "Flashforge Adventurer 5M Pro"
        case "ad5x": return "Flashforge AD5X"
        default:
            if norm.contains("centauri") && norm.contains("carbon") && norm.contains("2") {
                return "Elegoo Centauri Carbon 2"
            }
            if norm.contains("centauri") && norm.contains("carbon") {
                return "Elegoo Centauri Carbon"
            }
            if norm.contains("centauri") && norm.contains("2") {
                return "Elegoo Centauri 2"
            }
            return raw
        }
    }

    private static func normalizeText(_ s: String) -> String {
        s.trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
            .replacingOccurrences(of: "_", with: " ")
            .replacingOccurrences(of: "-", with: " ")
            .split(whereSeparator: { $0.isWhitespace })
            .joined(separator: " ")
    }

    private static func deduplicate(_ items: [String]) -> [String] {
        var seen = Set<String>()
        return items.filter { seen.insert($0).inserted }
    }
}
