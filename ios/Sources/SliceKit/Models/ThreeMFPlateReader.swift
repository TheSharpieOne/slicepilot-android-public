//
//  ThreeMFPlateReader.swift
//
//  Port of `android/app/src/main/java/world/yemyat/slicepilot/model/ThreeMFPlateReader.kt`.
//  Reads multi-plate definitions from Bambu Studio / OrcaSlicer / ElegooSlicer `.3mf` archives
//  (`Metadata/model_settings.config`) and maps `<model_instance>` entries onto 0-based part indices.
//

import Foundation

public struct ThreeMFPlate: Hashable, Identifiable, Sendable {
    public let id: Int
    public let name: String
    public let partIndices: Set<Int>

    public init(id: Int, name: String, partIndices: Set<Int>) {
        self.id = id
        self.name = name
        self.partIndices = partIndices
    }
}

public enum ThreeMFPlateReader {
    private static let modelSettingsConfig = "Metadata/model_settings.config"

    private struct RawPlate {
        let id: Int
        let name: String
        let instances: [(Int, Int)]
    }

    public static func read(url: URL, expectedPartCount: Int) -> [ThreeMFPlate] {
        guard expectedPartCount >= 2,
              url.pathExtension.lowercased() == "3mf",
              let zip = ZipArchiveReader(url: url),
              let settingsEntry = zip.entry(named: modelSettingsConfig),
              let rootEntry = findRootModelEntry(zip),
              let rootData = zip.extract(rootEntry),
              let settingsData = zip.extract(settingsEntry)
        else { return [] }

        let buildObjectIds = parseBuildItemObjectIds(ZipArchiveReader.stripUtf8Bom(rootData))
        guard buildObjectIds.count == expectedPartCount else { return [] }

        let rawPlates = parseModelSettingsXml(ZipArchiveReader.stripUtf8Bom(settingsData))
        return resolvePlates(buildObjectIds: buildObjectIds, rawPlates: rawPlates)
    }

    private static func resolvePlates(buildObjectIds: [Int], rawPlates: [RawPlate]) -> [ThreeMFPlate] {
        guard rawPlates.count >= 2 else { return [] }

        struct Key: Hashable { let obj: Int; let inst: Int }
        var byObjAndInstance: [Key: Int] = [:]
        var byObj: [Int: [Int]] = [:]
        var counts: [Int: Int] = [:]
        for (partIndex, oid) in buildObjectIds.enumerated() {
            let inst = counts[oid, default: 0]
            counts[oid] = inst + 1
            byObjAndInstance[Key(obj: oid, inst: inst)] = partIndex
            byObj[oid, default: []].append(partIndex)
        }

        var claimed: Set<Int> = []
        var resolved: [ThreeMFPlate] = []
        for raw in rawPlates {
            var indices: Set<Int> = []
            for (oid, instId) in raw.instances {
                let exact = byObjAndInstance[Key(obj: oid, inst: instId)]
                let picked: Int?
                if let exact, !claimed.contains(exact) {
                    picked = exact
                } else {
                    picked = byObj[oid]?.first(where: { !claimed.contains($0) })
                }
                if let picked {
                    claimed.insert(picked)
                    indices.insert(picked)
                }
            }
            if !indices.isEmpty {
                let trimmed = raw.name.trimmingCharacters(in: .whitespacesAndNewlines)
                let label = trimmed.isEmpty ? String(localized: "Plate \(raw.id)") : trimmed
                resolved.append(ThreeMFPlate(id: raw.id, name: label, partIndices: indices))
            }
        }
        return resolved.count >= 2 ? resolved : []
    }

    private static func findRootModelEntry(_ zip: ZipArchiveReader) -> ZipArchiveReader.Entry? {
        if let relsEntry = zip.entry(named: "_rels/.rels"),
           let relsData = zip.extract(relsEntry) {
            let delegate = RelsParserDelegate()
            let parser = XMLParser(data: ZipArchiveReader.stripUtf8Bom(relsData))
            parser.delegate = delegate
            parser.parse()
            for target in delegate.modelTargets {
                if let entry = zip.entry(named: target) { return entry }
            }
        }
        if let standard = zip.entry(named: "3D/3dmodel.model") { return standard }
        return zip.entries.first(where: { $0.name.lowercased().hasSuffix(".model") })
    }

    private static func parseBuildItemObjectIds(_ data: Data) -> [Int] {
        let delegate = BuildItemsParserDelegate()
        let parser = XMLParser(data: data)
        parser.delegate = delegate
        parser.parse()
        return delegate.objectIds
    }

    private static func parseModelSettingsXml(_ data: Data) -> [RawPlate] {
        let delegate = ModelSettingsParserDelegate()
        let parser = XMLParser(data: data)
        parser.delegate = delegate
        parser.parse()
        return delegate.plates.sorted { $0.id < $1.id }
    }

    private static func localName(_ raw: String) -> String {
        if let idx = raw.lastIndex(of: ":") {
            return String(raw[raw.index(after: idx)...])
        }
        return raw
    }

    private static func attr(_ attrs: [String: String], _ name: String) -> String? {
        if let v = attrs[name] { return v }
        for (k, v) in attrs where localName(k) == name { return v }
        return nil
    }

    private final class RelsParserDelegate: NSObject, XMLParserDelegate {
        var modelTargets: [String] = []
        func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName qName: String?, attributes attributeDict: [String: String]) {
            guard ThreeMFPlateReader.localName(elementName) == "Relationship" else { return }
            let type = ThreeMFPlateReader.attr(attributeDict, "Type") ?? ""
            guard let target = ThreeMFPlateReader.attr(attributeDict, "Target") else { return }
            if type.hasSuffix("/3dmodel") || target.lowercased().hasSuffix(".model") {
                modelTargets.append(target)
            }
        }
    }

    private final class BuildItemsParserDelegate: NSObject, XMLParserDelegate {
        var inBuild = false
        var objectIds: [Int] = []

        func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName qName: String?, attributes attributeDict: [String: String]) {
            let name = ThreeMFPlateReader.localName(elementName)
            if name == "build" {
                inBuild = true
            } else if name == "item", inBuild {
                let printable = ThreeMFPlateReader.attr(attributeDict, "printable")
                if printable == "0" || printable?.lowercased() == "false" { return }
                if let oidStr = ThreeMFPlateReader.attr(attributeDict, "objectid"),
                   let oid = Int(oidStr) {
                    objectIds.append(oid)
                }
            }
        }

        func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
            if ThreeMFPlateReader.localName(elementName) == "build" {
                inBuild = false
            }
        }
    }

    private final class ModelSettingsParserDelegate: NSObject, XMLParserDelegate {
        var plates: [RawPlate] = []
        private var inPlate = false
        private var inInstance = false
        private var plateId = 0
        private var plateName = ""
        private var nextAutoId = 1
        private var instances: [(Int, Int)] = []
        private var curObjId: Int?
        private var curInstId: Int?

        func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName qName: String?, attributes attributeDict: [String: String]) {
            let name = ThreeMFPlateReader.localName(elementName)
            switch name {
            case "plate":
                inPlate = true
                inInstance = false
                plateId = 0
                plateName = ""
                instances = []
            case "model_instance":
                if inPlate {
                    inInstance = true
                    curObjId = nil
                    curInstId = nil
                }
            case "metadata":
                guard inPlate else { return }
                let key = ThreeMFPlateReader.attr(attributeDict, "key") ?? ""
                let value = ThreeMFPlateReader.attr(attributeDict, "value") ?? ""
                if inInstance {
                    if key == "object_id" { curObjId = Int(value) }
                    else if key == "instance_id" { curInstId = Int(value) }
                } else {
                    if key == "plater_id", let v = Int(value) { plateId = v }
                    else if key == "plater_name" {
                        let t = value.trimmingCharacters(in: .whitespacesAndNewlines)
                        if !t.isEmpty { plateName = t }
                    }
                }
            default:
                break
            }
        }

        func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
            let name = ThreeMFPlateReader.localName(elementName)
            if name == "model_instance", inPlate, inInstance {
                if let oid = curObjId {
                    instances.append((oid, curInstId ?? 0))
                }
                inInstance = false
            } else if name == "plate", inPlate {
                let resolvedId = plateId > 0 ? plateId : nextAutoId
                nextAutoId = max(nextAutoId + 1, resolvedId + 1)
                if !instances.isEmpty {
                    plates.append(RawPlate(id: resolvedId, name: plateName, instances: instances))
                }
                inPlate = false
                inInstance = false
            }
        }
    }
}
