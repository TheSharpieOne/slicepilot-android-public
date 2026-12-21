//
//  LanPrinterClient.swift
//
//  Phase 5.2 port of `LanPrintManager.kt`, `LanPrintMonitor.kt`, and `LanPrintMonitorMoonraker.kt`:
//  - UDP broadcast discovery for Elegoo CC2 (UDP 52700) and CC1 SDCP (UDP 3000)
//  - HTTP probe, live status polling, job/temperature/fan/light controls, and multipart G-code
//    upload + print for OpenCentauri COSMOS and Klipper/Moonraker printers
//  - Shared CC2 & Moonraker PrintStatus mergers
//

import CommonCrypto
import Darwin
import Foundation

public struct DiscoveredPrinter: Hashable, Identifiable, Sendable {
    public let id: String
    public let ip: String
    public let port: Int
    public let serial: String
    public let model: String
    public let name: String
    public let lanMode: Bool
    public let needsAccessCode: Bool
    public let lanProtocol: PrinterProtocol
    public let apiKey: String

    public init(
        id: String,
        ip: String,
        port: Int = 80,
        serial: String = "",
        model: String = "",
        name: String = "",
        lanMode: Bool = true,
        needsAccessCode: Bool = false,
        lanProtocol: PrinterProtocol = .moonraker,
        apiKey: String = ""
    ) {
        self.id = id
        self.ip = ip
        self.port = port
        self.serial = serial
        self.model = model
        self.name = name
        self.lanMode = lanMode
        self.needsAccessCode = needsAccessCode
        self.lanProtocol = lanProtocol
        self.apiKey = apiKey
    }

    public func toConnectedPrinter() -> ConnectedPrinter {
        ConnectedPrinter(
            id: id,
            name: name.isEmpty ? (model.isEmpty ? ip : model) : name,
            model: model.isEmpty ? "Centauri Carbon 2" : model,
            online: true,
            isLocal: true,
            ip: ip,
            serial: serial.isEmpty ? nil : serial,
            port: port,
            lanProtocol: lanProtocol,
            apiKey: apiKey
        )
    }
}

public enum LanPrinterError: LocalizedError {
    case message(String)

    public var errorDescription: String? {
        switch self {
        case .message(let m): m
        }
    }
}

// MARK: - Status Mergers (`LanPrintMonitor.kt:640` & `LanPrintMonitorMoonraker.kt`)

public enum LanStatusMerger {
    /// Merges CC2 / Elegoo Cloud report JSON sections into a `PrintStatus` (`LanPrintMonitor.kt:631`).
    public static func mergeCC2Status(base: PrintStatus, json rawJson: [String: Any]) -> PrintStatus {
        var json = rawJson
        if let report = ModelBrowserHTTP.stringValue(json["reportValue"]), report.hasPrefix("{"),
           let data = report.data(using: .utf8),
           let parsed = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        {
            json = parsed
        }

        var s = base

        let ps = json["print_status"] as? [String: Any]
        var stateStr: String? = nil
        if let ps {
            let prevElapsed = s.elapsedSec
            if let file = ModelBrowserHTTP.stringValue(ps["filename"]) { s.filename = file }
            if let cur = ModelBrowserHTTP.intValue(ps["current_layer"]) { s.currentLayer = max(0, cur) }
            if let tot = ModelBrowserHTTP.intValue(ps["total_layer"]) { s.totalLayer = max(0, tot) }
            if let elapsed = floatVal(ps["print_duration"]) { s.elapsedSec = max(0, Int(elapsed)) }
            if let rem = ModelBrowserHTTP.intValue(ps["remaining_time_sec"]) {
                s.remainingSec = max(0, rem)
            } else if let totalDur = ModelBrowserHTTP.intValue(ps["total_duration"]), ps["print_duration"] != nil {
                s.remainingSec = max(0, totalDur - s.elapsedSec)
            } else if ps["print_duration"] != nil, let prevRem = s.remainingSec {
                let deltaElapsed = s.elapsedSec - prevElapsed
                if deltaElapsed > 0 {
                    s.remainingSec = max(0, prevRem - deltaElapsed)
                }
            }
            if let pct = ModelBrowserHTTP.intValue(ps["progress"]) { s.progress = min(100, max(0, pct)) }
            if let st = ModelBrowserHTTP.stringValue(ps["state"])?.lowercased(), !st.isEmpty {
                stateStr = st
            }
        }

        let ms = json["machine_status"] as? [String: Any]
        var machineCode: Int? = nil
        var subCode: Int? = nil
        if let ms {
            if let pct = ModelBrowserHTTP.intValue(ms["progress"]) { s.progress = min(100, max(0, pct)) }
            if ms["status"] != nil { machineCode = ModelBrowserHTTP.intValue(ms["status"]) }
            if ms["sub_status"] != nil { subCode = ModelBrowserHTTP.intValue(ms["sub_status"]) }
        }

        if let mapped = mapCC2State(stateStr: stateStr, machineStatus: machineCode, subStatus: subCode, previous: s.state) {
            s.state = mapped
        }
        if stateStr != nil || machineCode != nil || subCode != nil {
            if machineCode == 5 || subCode == 2901 {
                s.isLeveling = true
            } else if subCode == 2902 || s.state.isTerminal || stateStr == "standby" {
                s.isLeveling = false
            } else if let m = machineCode, m != 5, subCode != 2901 {
                s.isLeveling = false
            }
        }

        if let ex = json["extruder"] as? [String: Any] {
            if let t = floatVal(ex["temperature"]) { s.nozzleTemp = t }
            if let t = floatVal(ex["target"]) { s.nozzleTarget = t }
        }
        if let bed = json["heater_bed"] as? [String: Any] {
            if let t = floatVal(bed["temperature"]) { s.bedTemp = t }
            if let t = floatVal(bed["target"]) { s.bedTarget = t }
        }
        if let parsedMode = parseCC2SpeedMode(json: json, printStatus: ps) {
            s.speedMode = parsedMode
            s.speedModeReported = true
        }
        if let cz = (json["ztemperature_sensor"] as? [String: Any]) ?? (json["chamber"] as? [String: Any]) {
            if let t = floatVal(cz["temperature"]) { s.chamberTemp = t }
        }
        if let fans = json["fans"] as? [String: Any] {
            if let f = fans["fan"] as? [String: Any], let spd = ModelBrowserHTTP.intValue(f["speed"]) {
                s.partFanSpeed = spd
            }
            if let f = fans["aux_fan"] as? [String: Any], let spd = ModelBrowserHTTP.intValue(f["speed"]) {
                s.auxFanSpeed = spd
            }
            if let f = fans["box_fan"] as? [String: Any], let spd = ModelBrowserHTTP.intValue(f["speed"]) {
                s.boxFanSpeed = spd
            }
        }
        if let ledRaw = json["led"] as? [String: Any] {
            let led = (ledRaw["led"] as? [String: Any]) ?? ledRaw
            if let st = ModelBrowserHTTP.intValue(led["status"]) { s.lightOn = st != 0 }
            else if let p = ModelBrowserHTTP.intValue(led["power"]) { s.lightOn = p != 0 }
            else if let b = ModelBrowserHTTP.intValue(led["brightness"]) { s.lightOn = b > 0 }
        }
        s.live = true
        return s
    }

    private static func dictOrJSONString(_ raw: Any?) -> [String: Any]? {
        if let d = raw as? [String: Any] { return d }
        if let str = raw as? String {
            let trimmed = str.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.hasPrefix("{"),
               let data = trimmed.data(using: .utf8),
               let parsed = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
            {
                return parsed
            }
        }
        return nil
    }

    private static func parseCC2SpeedMode(json: [String: Any], printStatus: [String: Any]?) -> Int? {
        if let gmRaw = dictOrJSONString(json["gcode_move_inf"]) ?? dictOrJSONString(json["gcode_move"]) {
            let gm = dictOrJSONString(gmRaw["gcode_move_inf"])
                ?? dictOrJSONString(gmRaw["gcode_move"])
                ?? gmRaw
            if let mode = ModelBrowserHTTP.intValue(gm["speed_mode"]) {
                return min(3, max(0, mode))
            }
            if let sf = floatVal(gm["speed_factor"]), sf > 0 {
                if sf < 0.75 { return 0 }
                if sf < 1.25 { return 1 }
                if sf < 1.75 { return 2 }
                return 3
            }
        }
        if let ps = printStatus, let mode = ModelBrowserHTTP.intValue(ps["speed_mode"]) {
            return min(3, max(0, mode))
        }
        if let mode = ModelBrowserHTTP.intValue(json["speed_mode"]) {
            return min(3, max(0, mode))
        }
        return nil
    }

    /// Merges a CC1 SDCP `Data.Status` object into `PrintStatus` (`LanPrintMonitorCC1.kt:528`).
    public static func mergeCC1Status(base: PrintStatus, status: [String: Any]) -> PrintStatus {
        var s = base

        func extractTempPair(actualKey: String, targetKey: String) -> (target: Float?, actual: Float?) {
            if let arr = status[actualKey] as? [Any], arr.count >= 2 {
                return (floatVal(arr[0]), floatVal(arr[1]))
            }
            return (floatVal(status[targetKey]), floatVal(status[actualKey]))
        }

        if status["TempOfNozzle"] != nil || status["TempTargetNozzle"] != nil {
            let pair = extractTempPair(actualKey: "TempOfNozzle", targetKey: "TempTargetNozzle")
            if let a = pair.actual { s.nozzleTemp = a }
            if let t = pair.target { s.nozzleTarget = t }
        }
        if status["TempOfHotbed"] != nil || status["TempTargetHotbed"] != nil {
            let pair = extractTempPair(actualKey: "TempOfHotbed", targetKey: "TempTargetHotbed")
            if let a = pair.actual { s.bedTemp = a }
            if let t = pair.target { s.bedTarget = t }
        }
        if let box = floatVal(status["TempOfBox"]) {
            s.chamberTemp = box
        }
        if let fans = status["CurrentFanSpeed"] as? [String: Any] {
            if let m = ModelBrowserHTTP.intValue(fans["ModelFan"]) ?? ModelBrowserHTTP.intValue(fans["ModeFan"]) {
                s.partFanSpeed = m * 255 / 100
            }
            if let a = ModelBrowserHTTP.intValue(fans["AuxiliaryFan"]) { s.auxFanSpeed = a * 255 / 100 }
            if let b = ModelBrowserHTTP.intValue(fans["BoxFan"]) { s.boxFanSpeed = b * 255 / 100 }
        }
        if let light = status["LightStatus"] as? [String: Any],
           let second = ModelBrowserHTTP.intValue(light["SecondLight"])
        {
            s.lightOn = second != 0
        }
        if let info = status["PrintInfo"] as? [String: Any] {
            if let fn = ModelBrowserHTTP.stringValue(info["Filename"]) { s.filename = fn }
            if let cur = ModelBrowserHTTP.intValue(info["CurrentLayer"]) { s.currentLayer = max(0, cur) }
            if let tot = ModelBrowserHTTP.intValue(info["TotalLayer"]) { s.totalLayer = max(0, tot) }
            if let ticks = ModelBrowserHTTP.intValue(info["CurrentTicks"]) { s.elapsedSec = max(0, ticks) }
            if let pct = ModelBrowserHTTP.intValue(info["Progress"]) { s.progress = min(100, max(0, pct)) }
            if let spdPct = ModelBrowserHTTP.intValue(info["PrintSpeedPct"]) {
                s.reportedSpeedPercent = max(1, spdPct)
                s.speedModeReported = true
                if spdPct <= 75 { s.speedMode = 0 }
                else if spdPct <= 115 { s.speedMode = 1 }
                else if spdPct <= 145 { s.speedMode = 2 }
                else { s.speedMode = 3 }
            }
            if let code = ModelBrowserHTTP.intValue(info["Status"]) {
                s.isLeveling = (code == 15)
                if let mapped = mapCC1PrintState(code: code, previous: s.state) {
                    s.state = mapped
                }
            }
            if let totalTicks = ModelBrowserHTTP.intValue(info["TotalTicks"]),
               let currentTicks = ModelBrowserHTTP.intValue(info["CurrentTicks"])
            {
                s.remainingSec = max(0, totalTicks - currentTicks)
            }
        }
        if let cs = (status["CurrentStatus"] as? [Any]) ?? (status["CurrenStatus"] as? [Any]) {
            let machineLeveling = cs.contains { ModelBrowserHTTP.intValue($0) == 5 }
            if machineLeveling {
                s.isLeveling = true
            } else if status["PrintInfo"] == nil {
                s.isLeveling = false
            }
        }
        s.live = true
        return s
    }

    /// Parses CC1 SDCP `Cmd 324` canvas response (`LanPrintMonitorCC1.kt:536`).
    public static func parseCC1CanvasPayload(data: [String: Any]) -> FilamentInfo? {
        guard let payload = data["Data"] as? [String: Any] else { return nil }
        if (ModelBrowserHTTP.intValue(payload["Ack"]) ?? 0) != 0 { return nil }
        let canvas = (payload["canvas_info"] as? [String: Any]) ?? payload
        guard let canvasList = canvas["canvas_list"] as? [[String: Any]] else { return nil }
        var trays: [LoadedTray] = []
        var activeStatus2: LoadedTray?
        var activeStatus1: LoadedTray?
        for (i, cv) in canvasList.enumerated() {
            if let connected = ModelBrowserHTTP.intValue(cv["connected"]), connected == 0 { continue }
            let canvasId = ModelBrowserHTTP.intValue(cv["canvas_id"]) ?? i
            guard let trayList = cv["tray_list"] as? [[String: Any]] else { continue }
            for (j, t) in trayList.enumerated() {
                let type = ModelBrowserHTTP.stringValue(t["filament_type"])
                    ?? ModelBrowserHTTP.stringValue(t["filament_name"]) ?? ""
                let name = ModelBrowserHTTP.stringValue(t["filament_name"])
                    ?? (type.isEmpty ? String(localized: "Filament \(j + 1)") : type)
                let color = normalizeHexColor(ModelBrowserHTTP.stringValue(t["filament_color"]))
                let tray = LoadedTray(
                    trayId: ModelBrowserHTTP.intValue(t["tray_id"]) ?? j,
                    name: name,
                    type: type.isEmpty ? name : type,
                    colorHex: color,
                    canvasId: canvasId
                )
                trays.append(tray)
                switch ModelBrowserHTTP.intValue(t["status"]) ?? 0 {
                case 2: if activeStatus2 == nil { activeStatus2 = tray }
                case 1: if activeStatus1 == nil { activeStatus1 = tray }
                default: break
                }
            }
        }
        let activeCanvasId = ModelBrowserHTTP.intValue(canvas["active_canvas_id"]) ?? -1
        let activeTrayId = ModelBrowserHTTP.intValue(canvas["active_tray_id"]) ?? -1
        let active: LoadedTray? =
            ((activeCanvasId >= 0 && activeTrayId >= 0)
                ? trays.first(where: { $0.canvasId == activeCanvasId && $0.trayId == activeTrayId })
                : nil)
            ?? (activeTrayId >= 0 ? trays.first(where: { $0.trayId == activeTrayId }) : nil)
            ?? activeStatus2
            ?? activeStatus1
        guard !trays.isEmpty else { return nil }
        return FilamentInfo(
            present: active != nil,
            name: active?.name ?? "",
            colorHex: active?.colorHex,
            trays: trays
        )
    }

    /// Parses CC2 LAN MQTT filament/canvas messages (method 2005 / 1002; `LanPrintManager.kt:1012`).
    public static func parseLanFilamentMessage(json root: [String: Any]) -> FilamentInfo? {
        var result = (root["result"] as? [String: Any]) ?? (root["data"] as? [String: Any]) ?? root
        if let report = ModelBrowserHTTP.stringValue(result["reportValue"]), report.hasPrefix("{"),
           let d = report.data(using: .utf8),
           let parsed = try? JSONSerialization.jsonObject(with: d) as? [String: Any]
        {
            result = parsed
        }
        let canvas = (result["canvas_info"] as? [String: Any]) ?? result

        func trayFrom(_ obj: [String: Any], idx: Int, canvasId: Int) -> LoadedTray? {
            let trayId = ModelBrowserHTTP.intValue(obj["tray_id"]) ?? ModelBrowserHTTP.intValue(obj["trayId"]) ?? idx
            let fType = ModelBrowserHTTP.stringValue(obj["filament_type"]) ?? ModelBrowserHTTP.stringValue(obj["filamentType"]) ?? ""
            let fName = ModelBrowserHTTP.stringValue(obj["filament_name"]) ?? ModelBrowserHTTP.stringValue(obj["filamentName"]) ?? ""
            let fColor = ModelBrowserHTTP.stringValue(obj["filament_color"]) ?? ModelBrowserHTTP.stringValue(obj["filamentColor"]) ?? ""
            let status = ModelBrowserHTTP.intValue(obj["status"]) ?? 1
            if status == 0 && fType.isEmpty && fName.isEmpty && fColor.isEmpty { return nil }
            let name = !fName.isEmpty ? fName : (!fType.isEmpty ? fType : String(localized: "Filament \(trayId + 1)"))
            let type = !fType.isEmpty ? fType : (!fName.isEmpty ? fName : "PLA")
            return LoadedTray(trayId: trayId, name: name, type: type, colorHex: normalizeHexColor(fColor), canvasId: canvasId)
        }

        var trays: [LoadedTray] = []
        var loadedInExtruder: LoadedTray?
        if let canvasList = canvas["canvas_list"] as? [[String: Any]] {
            for (i, cv) in canvasList.enumerated() {
                if let connected = ModelBrowserHTTP.intValue(cv["connected"]), connected == 0 { continue }
                let cid = ModelBrowserHTTP.intValue(cv["canvas_id"]) ?? ModelBrowserHTTP.intValue(cv["canvasId"]) ?? i
                guard let trayList = cv["tray_list"] as? [[String: Any]] else { continue }
                for (j, t) in trayList.enumerated() {
                    if let tray = trayFrom(t, idx: j, canvasId: cid) {
                        trays.append(tray)
                        if (ModelBrowserHTTP.intValue(t["status"]) ?? 0) == 2 && loadedInExtruder == nil {
                            loadedInExtruder = tray
                        }
                    }
                }
            }
        }
        if trays.isEmpty, let trayList = canvas["tray_list"] as? [[String: Any]] {
            for (j, t) in trayList.enumerated() {
                if let tray = trayFrom(t, idx: j, canvasId: 0) {
                    trays.append(tray)
                    if (ModelBrowserHTTP.intValue(t["status"]) ?? 0) == 2 && loadedInExtruder == nil {
                        loadedInExtruder = tray
                    }
                }
            }
        }
        if !trays.isEmpty {
            let activeCanvasId = ModelBrowserHTTP.intValue(canvas["active_canvas_id"]) ?? ModelBrowserHTTP.intValue(result["active_canvas_id"]) ?? -1
            let activeId = ModelBrowserHTTP.intValue(canvas["active_tray_id"]) ?? ModelBrowserHTTP.intValue(result["active_tray_id"]) ?? -1
            let active: LoadedTray =
                ((activeCanvasId >= 0 && activeId >= 0)
                    ? trays.first(where: { $0.canvasId == activeCanvasId && $0.trayId == activeId })
                    : nil)
                ?? (activeId >= 0 ? trays.first(where: { $0.trayId == activeId }) : nil)
                ?? loadedInExtruder
                ?? trays[0]
            return FilamentInfo(present: true, name: active.type, colorHex: active.colorHex, trays: trays)
        }
        let mono = (canvas["mono_filament_info"] as? [String: Any])
            ?? (result["mono_filament_info"] as? [String: Any])
            ?? (canvas["mono_filament_info"] as? [[String: Any]])?.first
            ?? (result["mono_filament_info"] as? [[String: Any]])?.first
        if let mono, let t = trayFrom(mono, idx: 0, canvasId: 0) {
            return FilamentInfo(present: true, name: t.type, colorHex: t.colorHex, trays: [t])
        }
        return nil
    }

    private static func normalizeHexColor(_ raw: String?) -> String? {
        guard var s = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !s.isEmpty else { return nil }
        if s.hasPrefix("#") { s.removeFirst() }
        if s.count == 6, s.allSatisfy(\.isHexDigit) { return "#\(s)" }
        if s.count == 8, s.allSatisfy(\.isHexDigit) { return "#\(s.dropFirst(2))" }
        return nil
    }

    public static func latchState(_ mapped: PrintJobState, previous: PrintJobState) -> PrintJobState {
        if mapped == .idle { return .idle }
        if previous.isTerminal && mapped != previous { return previous }
        if previous == .stopping && mapped == .printing { return previous }
        return mapped
    }

    private static func mapCC1PrintState(code: Int, previous: PrintJobState) -> PrintJobState? {
        let mapped: PrintJobState?
        switch code {
        case 0: mapped = .idle
        case 1, 10, 11, 13, 15, 16, 17, 18, 19, 20, 21, 22: mapped = .printing
        case 5: mapped = .pausing
        case 6: mapped = .paused
        case 7: mapped = .stopping
        case 8: mapped = .stopped
        case 9: mapped = .completed
        case 12: mapped = .resuming
        case 14: mapped = .error
        default: mapped = nil
        }
        return mapped.map { latchState($0, previous: previous) }
    }

    /// Parses COSMOS CANVAS / AFC Klipper objects (`AFC` + `AFC_canvas_lane CANVAS_1..4` /
    /// `AFC_stepper ...`) into SlicePilot's `FilamentInfo` (`LanPrintMonitorMoonraker.parseAfcFilament`).
    public static func isAfcLaneObject(_ name: String) -> Bool {
        let lower = name.lowercased()
        return lower.hasPrefix("afc_canvas_lane ")
            || lower.hasPrefix("afc_stepper ")
            || lower.hasPrefix("afc_lane ")
    }

    public static func parseMoonrakerAfcFilament(
        status: [String: Any],
        laneObjects: [String]
    ) -> FilamentInfo? {
        func cleanString(_ raw: Any?) -> String {
            let s = (ModelBrowserHTTP.stringValue(raw) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            if s.caseInsensitiveCompare("null") == .orderedSame || s.caseInsensitiveCompare("none") == .orderedSame {
                return ""
            }
            return s
        }
        func parseToolIndex(_ raw: Any?) -> Int? {
            let s = cleanString(raw)
            guard s.count >= 2, s.first == "T" || s.first == "t" else { return nil }
            return Int(s.dropFirst())
        }
        func boolVal(_ raw: Any?) -> Bool {
            if let b = raw as? Bool { return b }
            if let n = raw as? NSNumber { return n.intValue != 0 }
            if let s = raw as? String { return s.lowercased() == "true" || s == "1" }
            return false
        }

        let afcObj = status["AFC"] as? [String: Any]
        let currentLoad = cleanString(afcObj?["current_load"])

        var trays: [LoadedTray] = []
        var active: LoadedTray? = nil

        for (idx, laneKey) in laneObjects.enumerated() {
            guard let lane = status[laneKey] as? [String: Any] else { continue }
            let defaultName = laneKey.split(separator: " ", maxSplits: 1).dropFirst().first.map(String.init) ?? laneKey
            let laneName = cleanString(lane["name"]).isEmpty ? defaultName : cleanString(lane["name"])
            let prep = boolVal(lane["prep"])
            let load = boolVal(lane["load"])
            let toolLoaded = boolVal(lane["tool_loaded"])
            let material = cleanString(lane["material"])
            let filamentName = cleanString(lane["filament_name"])
            let color = normalizeHexColor(cleanString(lane["color"]))

            guard prep || load || toolLoaded || !material.isEmpty || !filamentName.isEmpty else { continue }

            let mapIdx = parseToolIndex(lane["current_map"]) ?? parseToolIndex(lane["map"])
            let laneNum = ModelBrowserHTTP.intValue(lane["lane"]) ?? -1
            let trayId = mapIdx ?? (laneNum > 0 ? laneNum - 1 : idx)

            let resolvedType = !material.isEmpty ? material : (!filamentName.isEmpty ? filamentName : "PLA")
            let resolvedName: String = {
                if !filamentName.isEmpty { return filamentName }
                if !material.isEmpty { return material }
                return String(localized: "Slot \(trayId + 1)")
            }()

            let tray = LoadedTray(
                trayId: trayId,
                name: resolvedName,
                type: resolvedType,
                colorHex: color,
                canvasId: 0
            )
            trays.append(tray)
            if toolLoaded || (!currentLoad.isEmpty && laneName.caseInsensitiveCompare(currentLoad) == .orderedSame) {
                active = tray
            }
        }

        guard !trays.isEmpty else { return nil }
        let sorted = trays.sorted { $0.trayId < $1.trayId }
        let chosen = active ?? sorted[0]
        return FilamentInfo(
            present: true,
            name: chosen.name,
            colorHex: chosen.colorHex,
            trays: sorted
        )
    }

    /// Merges a Moonraker `printer.objects.query` `status` dictionary into a `PrintStatus`.
    public static func mergeMoonrakerStatus(
        base: PrintStatus,
        status: [String: Any],
        auxFanObject: String? = "fan_generic aux_fan",
        boxFanObject: String? = "fan_generic case_fan",
        lightObject: String? = "led case",
        chamberObject: String? = "temperature_sensor chamber"
    ) -> PrintStatus {
        var s = base

        if let ps = status["print_stats"] as? [String: Any] {
            if let state = ModelBrowserHTTP.stringValue(ps["state"])?.lowercased() {
                switch state {
                case "printing": s.state = .printing
                case "paused": s.state = .paused
                case "complete": s.state = .completed
                case "cancelled": s.state = .stopped
                case "error": s.state = .error
                case "standby": s.state = .idle
                default: break
                }
            }
            if let file = ModelBrowserHTTP.stringValue(ps["filename"]) { s.filename = file }
            if let dur = floatVal(ps["print_duration"]) { s.elapsedSec = max(0, Int(dur)) }
            if let info = ps["info"] as? [String: Any] {
                if let cur = ModelBrowserHTTP.intValue(info["current_layer"]) { s.currentLayer = max(0, cur) }
                if let tot = ModelBrowserHTTP.intValue(info["total_layer"]) { s.totalLayer = max(0, tot) }
            }
        }
        if let sd = status["virtual_sdcard"] as? [String: Any], let prog = floatVal(sd["progress"]) {
            let pct = min(100, max(0, Int((prog * 100).rounded())))
            s.progress = pct
            if prog >= 0.05 && s.elapsedSec >= 60 && s.state == .printing {
                let totalEst = Int((Double(s.elapsedSec) / Double(prog)).rounded())
                s.remainingSec = min(48 * 3600, max(0, totalEst - s.elapsedSec))
            }
        }
        if let ds = status["display_status"] as? [String: Any], let prog = floatVal(ds["progress"]), s.progress == 0 {
            s.progress = min(100, max(0, Int((prog * 100).rounded())))
        }
        if let ex = status["extruder"] as? [String: Any] {
            if let t = floatVal(ex["temperature"]) { s.nozzleTemp = t }
            if let t = floatVal(ex["target"]) { s.nozzleTarget = t }
        }
        if let bed = status["heater_bed"] as? [String: Any] {
            if let t = floatVal(bed["temperature"]) { s.bedTemp = t }
            if let t = floatVal(bed["target"]) { s.bedTarget = t }
        }
        if let chamberKey = chamberObject, let ch = status[chamberKey] as? [String: Any],
           let t = floatVal(ch["temperature"])
        {
            s.chamberTemp = t
        }
        if let fan = status["fan"] as? [String: Any], let spd = floatVal(fan["speed"]) {
            s.partFanSpeed = min(255, max(0, Int((spd * 255).rounded())))
        }
        if let auxKey = auxFanObject, let aux = status[auxKey] as? [String: Any], let spd = floatVal(aux["speed"]) {
            s.auxFanSpeed = min(255, max(0, Int((spd * 255).rounded())))
        }
        if let boxKey = boxFanObject, let box = status[boxKey] as? [String: Any], let spd = floatVal(box["speed"]) {
            s.boxFanSpeed = min(255, max(0, Int((spd * 255).rounded())))
        }
        if let lightKey = lightObject, let light = status[lightKey] as? [String: Any] {
            if let val = floatVal(light["value"]) {
                s.lightOn = val > 0.01
            } else if let arr = light["color_data"] as? [[Any]], let first = arr.first {
                let sum = first.compactMap(floatVal).reduce(0, +)
                s.lightOn = sum > 0.01
            }
        }
        if let eo = status["exclude_object"] as? [String: Any] {
            if let rawObjs = eo["objects"] as? [[String: Any]] {
                var parsed: [PrintObject] = []
                for item in rawObjs {
                    guard let name = ModelBrowserHTTP.stringValue(item["name"])?.trimmingCharacters(in: .whitespacesAndNewlines),
                          !name.isEmpty
                    else { continue }
                    var center: PrintObject.Point2D? = nil
                    if let cArr = item["center"] as? [Any], cArr.count >= 2,
                       let cx = floatVal(cArr[0]), let cy = floatVal(cArr[1]) {
                        center = PrintObject.Point2D(x: cx, y: cy)
                    }
                    var poly: [PrintObject.Point2D] = []
                    if let pArr = item["polygon"] as? [[Any]] {
                        for pt in pArr where pt.count >= 2 {
                            if let px = floatVal(pt[0]), let py = floatVal(pt[1]) {
                                poly.append(PrintObject.Point2D(x: px, y: py))
                            }
                        }
                    }
                    parsed.append(PrintObject(name: name, center: center, polygon: poly))
                }
                s.objects = parsed
            }
            if let rawExcluded = eo["excluded_objects"] as? [Any] {
                s.excludedObjects = Set(rawExcluded.compactMap { ModelBrowserHTTP.stringValue($0) })
            }
            if eo.keys.contains("current_object") {
                s.currentObject = ModelBrowserHTTP.stringValue(eo["current_object"])
            }
        }
        if let gm = status["gcode_move"] as? [String: Any],
           let sf = floatVal(gm["speed_factor"])
        {
            let pct = max(1, Int((Double(sf) * 100.0).rounded()))
            s.reportedSpeedPercent = pct
            s.speedModeReported = true
            if sf < 0.75 { s.speedMode = 0 }
            else if sf < 1.25 { s.speedMode = 1 }
            else if sf < 1.75 { s.speedMode = 2 }
            else { s.speedMode = 3 }
        }
        s.live = true
        return s
    }

    private static func mapCC2State(
        stateStr: String?,
        machineStatus: Int?,
        subStatus: Int?,
        previous: PrintJobState
    ) -> PrintJobState? {
        if let s = stateStr {
            let mapped: PrintJobState?
            switch s {
            case "printing": mapped = .printing
            case "paused": mapped = .paused
            case "complete": mapped = .completed
            case "cancelled": mapped = .stopped
            case "error": mapped = .error
            case "standby": mapped = .idle
            default: mapped = nil
            }
            if let mapped { return latchState(mapped, previous: previous) }
        }
        if let sub = subStatus {
            let mapped: PrintJobState?
            switch sub {
            case 2075, 2402, 2802, 2902, 1045, 1096, 1405, 1906: mapped = .printing
            case 2901: mapped = machineStatus == 5 ? .idle : .printing
            case 2401: mapped = .resuming
            case 2501: mapped = .pausing
            case 2502, 2505: mapped = .paused
            case 2503: mapped = .stopping
            case 2504: mapped = (machineStatus == 1 || machineStatus == 26) ? .idle : .stopped
            case 2077: mapped = .completed
            default: mapped = nil
            }
            if let mapped { return latchState(mapped, previous: previous) }
        }
        if let m = machineStatus {
            let mapped: PrintJobState?
            switch m {
            case 2, 15: mapped = .printing
            case 14: mapped = .error
            case 1, 26: mapped = .idle
            default: mapped = nil
            }
            if let mapped { return latchState(mapped, previous: previous) }
        }
        return nil
    }

    private static func floatVal(_ any: Any?) -> Float? {
        if let f = any as? Float { return f }
        if let d = any as? Double { return Float(d) }
        if let n = any as? NSNumber { return n.floatValue }
        if let s = any as? String { return Float(s) }
        return nil
    }
}

// MARK: - LAN Discovery, Probe, Upload & Moonraker Live Control

public enum LanPrinterClient {
    private static let cc2DiscoveryPort: UInt16 = 52700
    private static let cc1DiscoveryPort: UInt16 = 3000

    /// Parses `"192.168.1.42"`, `"192.168.1.42:7125"`, `"http://cosmos.local:80/"` → `(host, port?)`.
    public static func parseHostAndPort(_ raw: String) -> (host: String, port: Int?) {
        var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !s.isEmpty else { return ("", nil) }
        for prefix in ["http://", "https://", "ws://", "wss://"] where s.lowercased().hasPrefix(prefix) {
            s = String(s.dropFirst(prefix.count))
        }
        if let slash = s.firstIndex(of: "/") { s = String(s[..<slash]) }
        let parts = s.split(separator: ":", maxSplits: 1).map(String.init)
        if parts.count == 2, let p = Int(parts[1]), (1...65535).contains(p) {
            return (parts[0].trimmingCharacters(in: .whitespaces), p)
        }
        return (s.trimmingCharacters(in: .whitespaces), nil)
    }

    /// Probes an IP/hostname for an OpenCentauri COSMOS or Klipper/Moonraker server (`LanPrintManager.kt:397`).
    public static func probeMoonraker(rawHost: String, apiKey: String = "") async throws -> DiscoveredPrinter {
        let (host, explicitPort) = parseHostAndPort(rawHost)
        guard !host.isEmpty else {
            throw LanPrinterError.message(String(localized: "Enter a printer IP address or hostname."))
        }
        let ports = explicitPort.map { [$0] } ?? [80, 7125]
        let trimmedKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        var authRequired = false
        var lastError = String(localized: "No Moonraker or COSMOS printer answered at \(host).")

        for port in ports {
            let base = baseURL(host: host, port: port)
            do {
                let (data, code) = try await moonrakerRequest(
                    urlString: "\(base)/server/info",
                    method: "GET",
                    apiKey: trimmedKey,
                    timeout: 4
                )
                if code == 401 || code == 403 {
                    authRequired = true
                    lastError = String(localized: "Moonraker at \(host):\(port) requires an API key.")
                    continue
                }
                guard (200...299).contains(code) else {
                    lastError = String(localized: "HTTP \(code) from \(host):\(port)")
                    continue
                }
                guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                      let serverResult = json["result"] as? [String: Any],
                      (serverResult["klippy_state"] != nil || serverResult["moonraker_version"] != nil)
                else {
                    continue
                }
                let printerInfo = await fetchOptionalJSON("\(base)/printer/info", apiKey: trimmedKey)?["result"] as? [String: Any]
                let hostname = ModelBrowserHTTP.stringValue(printerInfo?["hostname"]) ?? ""
                let objects = (await fetchOptionalJSON("\(base)/printer/objects/list", apiKey: trimmedKey)?["result"] as? [String: Any])?["objects"] as? [String] ?? []
                let components = serverResult["components"] as? [String] ?? []
                let isCosmos = components.contains(where: { $0.range(of: "swu", options: .caseInsensitive) != nil })
                    || hostname.localizedCaseInsensitiveContains("cosmos")
                    || hostname.localizedCaseInsensitiveContains("centauri")
                    || objects.contains(where: {
                        $0.localizedCaseInsensitiveContains("cosmos")
                            || $0.localizedCaseInsensitiveContains("canvas_filament_sensor")
                            || $0 == "servo case_servo"
                            || $0.lowercased().hasPrefix("afc_canvas")
                    })
                let isCc2 = hostname.localizedCaseInsensitiveContains("cc2")
                    || hostname.localizedCaseInsensitiveContains("carbon-2")
                    || hostname.localizedCaseInsensitiveContains("carbon2")
                    || hostname.localizedCaseInsensitiveContains("carbon 2")
                    || objects.contains(where: { $0 == "servo case_servo" || $0 == "canvas_filament_sensor" })
                let isU1 = isSnapmakerU1Objects(objects)
                let displayName = hostname.isEmpty ? (isU1 ? "Snapmaker U1" : (isCosmos ? (isCc2 ? "Centauri Carbon 2 (COSMOS)" : "Centauri Carbon (COSMOS)") : "Klipper (\(host))")) : hostname
                let model: String = {
                    if isU1 { return "Snapmaker U1" }
                    if isCosmos && isCc2 { return "Centauri Carbon 2 (COSMOS)" }
                    if isCosmos { return "Centauri Carbon (COSMOS)" }
                    if isCc2 { return "Centauri Carbon 2" }
                    return "Klipper / Moonraker"
                }()
                return DiscoveredPrinter(
                    id: "moonraker-\(host):\(port)",
                    ip: host,
                    port: port,
                    serial: hostname.isEmpty ? host : hostname,
                    model: model,
                    name: displayName,
                    lanMode: true,
                    needsAccessCode: false,
                    lanProtocol: .moonraker,
                    apiKey: trimmedKey
                )
            } catch {
                lastError = String(localized: "Couldn't reach \(host):\(port) — \(error.localizedDescription)")
            }
        }
        if authRequired {
            throw LanPrinterError.message(String(localized: "API key rejected by \(host). Check your Moonraker API key."))
        }
        throw LanPrinterError.message(lastError)
    }

    /// Broadcasts UDP discovery probes for Elegoo CC2 (UDP 52700) and CC1 SDCP (UDP 3000) (`LanPrintManager.kt:472`).
    public static func discoverAll(timeoutSeconds: TimeInterval = 2.5) async -> [DiscoveredPrinter] {
        await Task.detached(priority: .userInitiated) {
            var found: [String: DiscoveredPrinter] = [:]
            let fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)
            guard fd >= 0 else { return [] }
            defer { close(fd) }

            var yes: Int32 = 1
            setsockopt(fd, SOL_SOCKET, SO_BROADCAST, &yes, socklen_t(MemoryLayout<Int32>.size))
            var tv = timeval(tv_sec: 0, tv_usec: 350_000)
            setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))

            let cc2Payload = Array(#"{"id":0,"method":7000}"#.utf8)
            let cc1Payload = Array("M99999".utf8)
            let deadline = Date().addingTimeInterval(timeoutSeconds)
            var lastSend = Date.distantPast

            var buf = [UInt8](repeating: 0, count: 8192)
            while Date() < deadline {
                if Date().timeIntervalSince(lastSend) > 0.7 {
                    sendBroadcast(fd: fd, payload: cc2Payload, port: cc2DiscoveryPort)
                    sendBroadcast(fd: fd, payload: cc1Payload, port: cc1DiscoveryPort)
                    lastSend = Date()
                }
                var sender = sockaddr_in()
                var senderLen = socklen_t(MemoryLayout<sockaddr_in>.size)
                let n = withUnsafeMutablePointer(to: &sender) { ptr in
                    ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                        recvfrom(fd, &buf, buf.count, 0, sa, &senderLen)
                    }
                }
                if n <= 0 { continue }
                var ipBuf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
                var addr = sender.sin_addr
                inet_ntop(AF_INET, &addr, &ipBuf, socklen_t(INET_ADDRSTRLEN))
                let nulIndex = ipBuf.firstIndex(of: 0) ?? ipBuf.count
                let ip = String(decoding: ipBuf[..<nulIndex].map { UInt8(bitPattern: $0) }, as: UTF8.self)
                guard let obj = try? JSONSerialization.jsonObject(with: Data(buf.prefix(n))) as? [String: Any] else {
                    continue
                }
                // CC1 SDCP reply: {"Id", "Data": {Name, MachineName, MainboardID}}
                if let data = obj["Data"] as? [String: Any],
                   let mainboard = ModelBrowserHTTP.stringValue(data["MainboardID"])
                {
                    found["cc1-\(mainboard)"] = DiscoveredPrinter(
                        id: "cc1-\(mainboard)",
                        ip: ip,
                        port: 80,
                        serial: mainboard,
                        model: ModelBrowserHTTP.stringValue(data["MachineName"]) ?? "Centauri Carbon",
                        name: ModelBrowserHTTP.stringValue(data["Name"]) ?? "Centauri Carbon",
                        lanMode: true,
                        needsAccessCode: false,
                        lanProtocol: .cc1Sdcp
                    )
                    continue
                }
                // CC2 reply: {"result": {sn, machine_model, host_name, lan_status, token_status}}
                if let res = obj["result"] as? [String: Any],
                   let serial = ModelBrowserHTTP.stringValue(res["sn"])
                {
                    found[serial] = DiscoveredPrinter(
                        id: serial,
                        ip: ip,
                        port: 80,
                        serial: serial,
                        model: ModelBrowserHTTP.stringValue(res["machine_model"]) ?? "Centauri Carbon 2",
                        name: ModelBrowserHTTP.stringValue(res["host_name"]) ?? "Centauri Carbon 2",
                        lanMode: (ModelBrowserHTTP.intValue(res["lan_status"]) ?? 0) == 1,
                        needsAccessCode: (ModelBrowserHTTP.intValue(res["token_status"]) ?? 0) != 0,
                        lanProtocol: .cc2Mqtt
                    )
                }
            }
            return Array(found.values).sorted { $0.name < $1.name }
        }.value
    }

    private static func sendBroadcast(fd: Int32, payload: [UInt8], port: UInt16) {
        var dst = sockaddr_in()
        dst.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        dst.sin_family = sa_family_t(AF_INET)
        dst.sin_port = port.bigEndian
        dst.sin_addr.s_addr = INADDR_BROADCAST
        _ = withUnsafePointer(to: &dst) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                sendto(fd, payload, payload.count, 0, sa, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
    }

    /// Probes a Centauri Carbon 2 directly by IP/hostname without requiring the user to type its
    /// serial number:
    /// 1. Unicast UDP `{"id":0,"method":7000}` to `<host>:52700` (doesn't touch the single-slot MQTT broker).
    /// 2. Fallback: brief MQTT subscribe to `elegoo/#` on `<host>:<mqttPort>` to read `elegoo/<sn>/...`.
    public static func probeCC2(
        host: String,
        mqttPort: UInt16 = 1883,
        accessCode: String = ""
    ) async throws -> DiscoveredPrinter {
        let token = accessCode.trimmingCharacters(in: .whitespacesAndNewlines)

        // 1. Unicast UDP 52700 discovery (returns sn, model, host_name, lan_status, token_status).
        if let udpFound = await probeCC2UnicastUDP(host: host, mqttPort: mqttPort, token: token) {
            if !udpFound.lanMode {
                throw LanPrinterError.message(String(localized: "Centauri Carbon 2 at \(host) is in Cloud mode — switch the printer to LAN-only mode to connect."))
            }
            return udpFound
        }

        // 2. Fallback: connect to MQTT broker directly and read `<sn>` from `elegoo/<sn>/...` topic.
        let mqtt = MqttWireClient(
            endpoint: .tcp(host: host, port: mqttPort),
            version: .v311,
            clientId: "1_PC_probe_\(Int.random(in: 10_000...99_999))",
            username: CC2LanMonitor.defaultMqttUser,
            password: token.isEmpty ? CC2LanMonitor.defaultAccessCode : token,
            keepAlive: 15
        )
        let serialBox = LockedBox<String?>(nil)
        mqtt.onMessage = { msg in
            let parts = msg.topic.split(separator: "/")
            if parts.count >= 2 && parts[0] == "elegoo" {
                let candidate = String(parts[1])
                if !candidate.isEmpty && candidate != "+" && candidate != "#" {
                    serialBox.set(candidate)
                }
            }
        }
        do {
            try await mqtt.connect(timeoutSeconds: 6)
            try await mqtt.subscribe(topics: ["elegoo/+/api_status", "elegoo/#"], timeoutSeconds: 4)
            let deadline = Date().addingTimeInterval(3.5)
            while Date() < deadline && serialBox.get() == nil {
                try? await Task.sleep(for: .milliseconds(100))
            }
            mqtt.disconnect()
            // Give CC2's single-slot broker a brief moment to release the probe connection.
            try? await Task.sleep(for: .milliseconds(300))
        } catch {
            mqtt.disconnect()
            throw LanPrinterError.message(String(localized: "Could not reach Centauri Carbon 2 at \(host):\(Int(mqttPort)) (\(error.localizedDescription)). Check the IP, access code, and LAN-only mode."))
        }

        guard let serial = serialBox.get(), !serial.isEmpty else {
            throw LanPrinterError.message(String(localized: "Connected to \(host):\(Int(mqttPort)) but did not receive printer status. Make sure LAN-only mode is enabled on the printer."))
        }
        return DiscoveredPrinter(
            id: serial,
            ip: host,
            port: Int(mqttPort),
            serial: serial,
            model: "Centauri Carbon 2",
            name: "Centauri Carbon 2 (\(host))",
            lanMode: true,
            needsAccessCode: !token.isEmpty && token != CC2LanMonitor.defaultAccessCode,
            lanProtocol: .cc2Mqtt,
            apiKey: token
        )
    }

    private static func probeCC2UnicastUDP(host: String, mqttPort: UInt16, token: String) async -> DiscoveredPrinter? {
        await Task.detached(priority: .userInitiated) {
            var hints = addrinfo()
            hints.ai_family = AF_INET
            hints.ai_socktype = SOCK_DGRAM
            var resPtr: UnsafeMutablePointer<addrinfo>?
            guard getaddrinfo(host, nil, &hints, &resPtr) == 0, let info = resPtr else {
                return nil
            }
            defer { freeaddrinfo(resPtr) }
            var dst = info.pointee.ai_addr.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { $0.pointee }
            dst.sin_port = cc2DiscoveryPort.bigEndian

            let fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)
            guard fd >= 0 else { return nil }
            defer { close(fd) }

            var tv = timeval(tv_sec: 0, tv_usec: 400_000)
            setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))

            let payload = Array(#"{"id":0,"method":7000}"#.utf8)
            var buf = [UInt8](repeating: 0, count: 4096)

            for _ in 0..<3 {
                _ = withUnsafePointer(to: &dst) { ptr in
                    ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                        sendto(fd, payload, payload.count, 0, sa, socklen_t(MemoryLayout<sockaddr_in>.size))
                    }
                }
                var sender = sockaddr_in()
                var senderLen = socklen_t(MemoryLayout<sockaddr_in>.size)
                let n = withUnsafeMutablePointer(to: &sender) { ptr in
                    ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                        recvfrom(fd, &buf, buf.count, 0, sa, &senderLen)
                    }
                }
                guard n > 0,
                      let obj = try? JSONSerialization.jsonObject(with: Data(buf.prefix(n))) as? [String: Any],
                      let res = obj["result"] as? [String: Any],
                      let serial = ModelBrowserHTTP.stringValue(res["sn"]),
                      !serial.isEmpty
                else { continue }

                var ipBuf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
                var addr = sender.sin_addr
                inet_ntop(AF_INET, &addr, &ipBuf, socklen_t(INET_ADDRSTRLEN))
                let nulIndex = ipBuf.firstIndex(of: 0) ?? ipBuf.count
                let resolvedIp = String(decoding: ipBuf[..<nulIndex].map { UInt8(bitPattern: $0) }, as: UTF8.self)
                let finalIp = resolvedIp.isEmpty ? host : resolvedIp

                return DiscoveredPrinter(
                    id: serial,
                    ip: finalIp,
                    port: Int(mqttPort),
                    serial: serial,
                    model: ModelBrowserHTTP.stringValue(res["machine_model"]) ?? "Centauri Carbon 2",
                    name: ModelBrowserHTTP.stringValue(res["host_name"]) ?? "Centauri Carbon 2",
                    lanMode: (ModelBrowserHTTP.intValue(res["lan_status"]) ?? 0) == 1,
                    needsAccessCode: (ModelBrowserHTTP.intValue(res["token_status"]) ?? 0) != 0,
                    lanProtocol: .cc2Mqtt,
                    apiKey: token
                )
            }
            return nil
        }.value
    }

    // MARK: - Moonraker Status, Controls, and G-code Upload

    public static func queryMoonrakerStatus(printer: ConnectedPrinter, base: PrintStatus = PrintStatus()) async -> PrintStatus? {
        guard let ip = printer.ip, !ip.isEmpty else { return nil }
        let baseUrl = baseURL(host: ip, port: printer.port)
        let query = "print_stats&virtual_sdcard&display_status&extruder&heater_bed&fan&gcode_move&fan_generic%20aux_fan&fan_generic%20case_fan&led%20case&temperature_sensor%20chamber&exclude_object"
        guard let obj = await fetchOptionalJSON("\(baseUrl)/printer/objects/query?\(query)", apiKey: printer.apiKey),
              let result = obj["result"] as? [String: Any],
              let status = result["status"] as? [String: Any]
        else { return nil }
        return LanStatusMerger.mergeMoonrakerStatus(base: base, status: status)
    }

    /// Queries COSMOS CANVAS / AFC lanes from Moonraker (`/printer/objects/list` + `/printer/objects/query`).
    public static func queryMoonrakerAfcFilament(printer: ConnectedPrinter) async -> FilamentInfo? {
        guard let ip = printer.ip, !ip.isEmpty else { return nil }
        let baseUrl = baseURL(host: ip, port: printer.port)
        guard let listObj = await fetchOptionalJSON("\(baseUrl)/printer/objects/list", apiKey: printer.apiKey),
              let listResult = listObj["result"] as? [String: Any],
              let objects = listResult["objects"] as? [String]
        else { return nil }

        let laneObjects = objects
            .filter { LanStatusMerger.isAfcLaneObject($0) }
            .sorted { a, b in
                let na = Int(a.split(whereSeparator: { !$0.isNumber }).last ?? "") ?? Int.max
                let nb = Int(b.split(whereSeparator: { !$0.isNumber }).last ?? "") ?? Int.max
                return na != nb ? na < nb : a < b
            }
        if !laneObjects.isEmpty {
            let queryKeys = (["AFC"] + laneObjects)
                .map { $0.replacingOccurrences(of: " ", with: "%20") }
                .joined(separator: "&")
            guard let qObj = await fetchOptionalJSON("\(baseUrl)/printer/objects/query?\(queryKeys)", apiKey: printer.apiKey),
                  let qResult = qObj["result"] as? [String: Any],
                  let status = qResult["status"] as? [String: Any]
            else { return nil }
            return LanStatusMerger.parseMoonrakerAfcFilament(status: status, laneObjects: laneObjects)
        }
        if isSnapmakerU1Objects(objects), objects.contains("print_task_config") {
            guard let qObj = await fetchOptionalJSON("\(baseUrl)/printer/objects/query?print_task_config", apiKey: printer.apiKey),
                  let qResult = qObj["result"] as? [String: Any],
                  let status = qResult["status"] as? [String: Any]
            else { return nil }
            return parseSnapmakerU1Filament(status: status)
        }
        return nil
    }

    public static func parseSnapmakerU1Filament(status: [String: Any]) -> FilamentInfo? {
        guard let cfg = status["print_task_config"] as? [String: Any] else { return nil }
        let types = cfg["filament_type"] as? [Any] ?? []
        let vendors = cfg["filament_vendor"] as? [Any] ?? []
        let colors = (cfg["filament_color"] as? [Any]) ?? (cfg["filament_color_rgba"] as? [Any]) ?? []
        let exists = cfg["filament_exist"] as? [Any]
        let count = max(types.count, colors.count, exists?.count ?? 0)
        guard count > 0 else { return nil }
        var trays: [LoadedTray] = []
        for i in 0..<min(count, 8) {
            if let exists, i < exists.count {
                if let b = exists[i] as? Bool, !b { continue }
                if let n = exists[i] as? Int, n == 0 { continue }
            }
            let rawType = (i < types.count ? (types[i] as? String) : nil)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let type = ["none", "unknown", "null"].contains(rawType.lowercased()) ? "" : rawType
            let rawVendor = (i < vendors.count ? (vendors[i] as? String) : nil)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let vendor = ["none", "generic", "null"].contains(rawVendor.lowercased()) ? "" : rawVendor
            let rawColor = (i < colors.count ? (colors[i] as? String) : nil)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let cleanColor = rawColor.hasPrefix("#") ? String(rawColor.dropFirst()) : rawColor
            let colorHex: String?
            if cleanColor.count == 8 {
                colorHex = "#\(cleanColor.prefix(6))"
            } else if cleanColor.count == 6 {
                colorHex = "#\(cleanColor)"
            } else {
                colorHex = nil
            }
            if type.isEmpty && colorHex == nil { continue }
            let mat = type.isEmpty ? "PLA" : type
            let label = (!vendor.isEmpty && !mat.lowercased().hasPrefix(vendor.lowercased())) ? "\(vendor) \(mat)" : mat
            trays.append(LoadedTray(trayId: i, name: label, type: mat, colorHex: colorHex, canvasId: 0))
        }
        guard let first = trays.first else { return nil }
        return FilamentInfo(present: true, name: first.name, colorHex: first.colorHex, trays: trays)
    }

    public static func levelBedMoonraker(printer: ConnectedPrinter) async {
        await sendMoonrakerGcode(printer: printer, script: "G28\nBED_MESH_CALIBRATE")
    }

    public static func excludeMoonrakerObject(printer: ConnectedPrinter, name: String) async {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        await sendMoonrakerGcode(printer: printer, script: "EXCLUDE_OBJECT NAME=\(trimmed)")
    }

    public static func sendMoonrakerJobCommand(printer: ConnectedPrinter, action: String) async {
        guard let ip = printer.ip, !ip.isEmpty else { return }
        let base = baseURL(host: ip, port: printer.port)
        _ = try? await moonrakerRequest(urlString: "\(base)/printer/print/\(action)", method: "POST", apiKey: printer.apiKey, timeout: 6)
    }

    public static func sendMoonrakerGcode(printer: ConnectedPrinter, script: String) async {
        guard let ip = printer.ip, !ip.isEmpty else { return }
        let base = baseURL(host: ip, port: printer.port)
        let encoded = ModelBrowserHTTP.urlEncode(script)
        _ = try? await moonrakerRequest(
            urlString: "\(base)/printer/gcode/script?script=\(encoded)",
            method: "POST",
            apiKey: printer.apiKey,
            timeout: 8
        )
    }

    /// Uploads a G-code file to Moonraker/COSMOS/Snapmaker U1 and starts printing.
    public static func uploadAndPrintMoonraker(
        printer: ConnectedPrinter,
        gcodeURL: URL,
        slots: [PrintSlot] = [],
        bedLeveling: Bool = false,
        onStatus: (@Sendable (String) -> Void)? = nil
    ) async throws {
        guard let ip = printer.ip, !ip.isEmpty else {
            throw LanPrinterError.message(String(localized: "Missing printer IP address."))
        }
        let fileData = try Data(contentsOf: gcodeURL)
        guard !fileData.isEmpty else {
            throw LanPrinterError.message(String(localized: "Sliced G-code file is empty."))
        }
        let base = baseURL(host: ip, port: printer.port)
        guard let url = URL(string: "\(base)/server/files/upload") else {
            throw LanPrinterError.message(String(localized: "Invalid Moonraker upload URL."))
        }
        let isU1 = printer.model.lowercased().contains("snapmaker u1")

        let boundary = "SlicePilot-\(UUID().uuidString)"
        var body = Data()
        func appendField(_ name: String, _ value: String) {
            body.append(Data("--\(boundary)\r\n".utf8))
            body.append(Data("Content-Disposition: form-data; name=\"\(name)\"\r\n\r\n".utf8))
            body.append(Data("\(value)\r\n".utf8))
        }
        appendField("root", "gcodes")
        appendField("print", isU1 ? "false" : "true")
        body.append(Data("--\(boundary)\r\n".utf8))
        body.append(Data("Content-Disposition: form-data; name=\"file\"; filename=\"\(gcodeURL.lastPathComponent)\"\r\n".utf8))
        body.append(Data("Content-Type: application/octet-stream\r\n\r\n".utf8))
        body.append(fileData)
        body.append(Data("\r\n--\(boundary)--\r\n".utf8))

        // With print=true Moonraker answers only after it has parsed the file's metadata (and run
        // object processing when enabled), which takes minutes for a large file on COSMOS' CC1
        // SoC; a shorter idle timeout failed uploads that had actually landed.
        var req = URLRequest(url: url, timeoutInterval: moonrakerUploadResponseTimeout)
        req.httpMethod = "POST"
        req.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        if !printer.apiKey.isEmpty {
            req.setValue(printer.apiKey, forHTTPHeaderField: "X-Api-Key")
        }

        let progress = UploadProgressDelegate { sent, total in
            if sent >= total {
                onStatus?(String(localized: "Upload complete — waiting for the printer to process the file…"))
            } else {
                onStatus?(String(localized: "Uploading G-code… \(Int(sent * 100 / max(total, 1)))%"))
            }
        }
        let (respData, resp) = try await URLSession.shared.upload(for: req, from: body, delegate: progress)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if code == 401 || code == 403 {
            throw LanPrinterError.message(String(localized: "API key rejected by \(ip). Check your Moonraker API key."))
        }
        guard (200...299).contains(code) else {
            let preview = String(data: respData, encoding: .utf8)?.prefix(140) ?? ""
            throw LanPrinterError.message(String(localized: "Moonraker upload failed (HTTP \(code)): \(String(preview))"))
        }

        if isU1 {
            var uploadedName = gcodeURL.lastPathComponent
            if let j = try? JSONSerialization.jsonObject(with: respData) as? [String: Any] {
                let root = (j["result"] as? [String: Any]) ?? j
                if let item = root["item"] as? [String: Any], let p = item["path"] as? String, !p.isEmpty {
                    uploadedName = p
                }
            }
            for slot in slots where (0...3).contains(slot.t) && (0...3).contains(slot.trayId) && slot.t != slot.trayId {
                await sendMoonrakerGcode(printer: printer, script: "SET_PRINT_EXTRUDER_MAP CONFIG_EXTRUDER=\(slot.t) MAP_EXTRUDER=\(slot.trayId)")
            }
            await sendMoonrakerGcode(printer: printer, script: "SET_PRINT_PREFERENCES BED_LEVEL=\(bedLeveling ? 1 : 0)")
            let enc = ModelBrowserHTTP.urlEncode(uploadedName)
            _ = try await moonrakerRequest(urlString: "\(base)/printer/print/start?filename=\(enc)", method: "POST", apiKey: printer.apiKey, timeout: 15)
        }
    }

    public struct MoonrakerCameraPlan: Sendable, Equatable {
        public let streamURLs: [String]
        public let snapshotURLs: [String]
        public let needsSnapmakerWake: Bool

        public init(streamURLs: [String], snapshotURLs: [String], needsSnapmakerWake: Bool = false) {
            self.streamURLs = streamURLs
            self.snapshotURLs = snapshotURLs
            self.needsSnapmakerWake = needsSnapmakerWake
        }
    }

    public static let snapmakerMonitorPath = "/server/files/camera/monitor.jpg"

    public static func isSnapmakerU1Objects(_ objects: [String]) -> Bool {
        let set = Set(objects)
        return set.contains("print_task_config")
            || set.contains("machine_state_manager")
            || set.contains("filament_feed left")
            || set.contains("filament_feed right")
            || set.contains("led cavity_led")
    }

    public static func isMjpegWebcamService(_ service: String) -> Bool {
        let s = service.lowercased()
        return s.isEmpty || s.contains("mjpeg") || s.contains("uv4l") || s.contains("ipstream") || s.contains("ustreamer")
    }

    public static func isSnapshotLikeCameraURL(_ url: String) -> Bool {
        let trimmed = url.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }
        let parts = trimmed.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false)
        let path = String(parts[0]).lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let query = parts.count > 1 ? String(parts[1]).lowercased() : ""
        return path.hasSuffix(".jpg")
            || path.hasSuffix(".jpeg")
            || path.hasSuffix("/snapshot")
            || path == "snapshot"
            || query.contains("action=snapshot")
    }

    public static func isSnapmakerMonitorURL(_ url: String) -> Bool {
        url.lowercased().contains(snapmakerMonitorPath)
    }

    public static func rewriteLoopbackCameraHost(_ urlString: String, host: String) -> String {
        let cleanHost = host.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanHost.isEmpty, var comps = URLComponents(string: urlString),
              let rawHost = comps.host?.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        else { return urlString }
        guard rawHost == "localhost" || rawHost == "127.0.0.1" || rawHost == "::1" || rawHost == "0.0.0.0" else {
            return urlString
        }
        comps.host = cleanHost
        return comps.string ?? urlString
    }

    public static func deriveMjpegSiblingURLs(_ resolvedUrl: String) -> [String] {
        var clean = resolvedUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        while clean.hasSuffix("/") { clean.removeLast() }
        let lower = clean.lowercased()
        var out: [String] = []
        for suffix in ["/webrtc", "/player", "/hls", "/stream.m3u8"] {
            if lower.hasSuffix(suffix) {
                let base = String(clean.dropLast(suffix.count))
                for candidate in ["\(base)/stream", "\(base)/stream.mjpg", "\(base)/?action=stream"] {
                    if !out.contains(candidate) { out.append(candidate) }
                }
                break
            }
        }
        for suffix in ["/snapshot.jpg", "/snapshot.jpeg", "/snapshot"] {
            if lower.hasSuffix(suffix) {
                let base = String(clean.dropLast(suffix.count))
                for candidate in ["\(base)/stream.mjpg", "\(base)/stream"] {
                    if !out.contains(candidate) { out.append(candidate) }
                }
                break
            }
        }
        return out
    }

    public static func resolveMoonrakerWebcamURLs(host: String, moonrakerPort: Int, rawUrl: String?) -> [String] {
        let clean = rawUrl?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if clean.isEmpty { return ["http://\(host):8080/stream"] }
        let lower = clean.lowercased()
        if lower.hasPrefix("http://") || lower.hasPrefix("https://") {
            return [rewriteLoopbackCameraHost(clean, host: host)]
        }
        if clean.hasPrefix(":") {
            return ["http://\(host)\(clean)"]
        }
        let path = clean.hasPrefix("/") ? clean : "/\(clean)"
        if moonrakerPort == 80 || !(1...65535).contains(moonrakerPort) {
            return ["http://\(host)\(path)"]
        }
        if path.lowercased().hasPrefix("/server/") {
            return ["http://\(host):\(moonrakerPort)\(path)", "http://\(host)\(path)"]
        }
        return ["http://\(host)\(path)", "http://\(host):\(moonrakerPort)\(path)"]
    }

    public static func buildMoonrakerCameraPlan(
        host: String,
        moonrakerPort: Int,
        cams: [[String: Any]]?,
        isSnapmakerU1: Bool = false
    ) -> MoonrakerCameraPlan {
        let cleanHost = host.trimmingCharacters(in: .whitespacesAndNewlines)
        var streams: [String] = []
        var snapshots: [String] = []
        func appendUnique(_ list: inout [String], _ items: [String]) {
            for item in items where !item.isEmpty && !list.contains(item) {
                list.append(item)
            }
        }

        let enabled = (cams ?? []).filter { ($0["enabled"] as? Bool) ?? true }
        var picked: (stream: String, service: String, snapshot: String?)? = nil
        var fallback: (stream: String, service: String, snapshot: String?)? = nil
        for cam in enabled {
            let raw = (cam["stream_url"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let snapRaw = (cam["snapshot_url"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
            let snap = (snapRaw?.isEmpty == false) ? snapRaw : nil
            if raw.isEmpty && snap == nil { continue }
            let service = (cam["service"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let candidate = (raw.isEmpty ? snap! : raw, service, snap)
            if !raw.isEmpty && isMjpegWebcamService(service) {
                picked = candidate
                break
            }
            if fallback == nil || (fallback?.snapshot == nil && snap != nil) {
                fallback = candidate
            }
        }
        let selected = picked ?? fallback
        let snapmakerMonitorURLs = resolveMoonrakerWebcamURLs(host: cleanHost, moonrakerPort: moonrakerPort, rawUrl: snapmakerMonitorPath)
        var needsWake = isSnapmakerU1

        if let sel = selected {
            let streamResolved = resolveMoonrakerWebcamURLs(host: cleanHost, moonrakerPort: moonrakerPort, rawUrl: sel.stream)
            let snapResolved = sel.snapshot.map {
                resolveMoonrakerWebcamURLs(host: cleanHost, moonrakerPort: moonrakerPort, rawUrl: $0)
            } ?? []
            let streamIsSnapshot = !streamResolved.isEmpty && streamResolved.allSatisfy({ isSnapshotLikeCameraURL($0) })
            if streamIsSnapshot {
                if isSnapmakerU1 {
                    for url in streamResolved where !isSnapmakerMonitorURL(url) {
                        appendUnique(&streams, deriveMjpegSiblingURLs(url))
                    }
                }
                appendUnique(&snapshots, streamResolved)
            } else if isMjpegWebcamService(sel.service) {
                appendUnique(&streams, streamResolved)
            } else {
                for url in streamResolved {
                    appendUnique(&streams, deriveMjpegSiblingURLs(url))
                }
                appendUnique(&streams, streamResolved)
            }
            if isSnapmakerU1 || !streamIsSnapshot {
                for url in snapResolved where !isSnapmakerMonitorURL(url) {
                    appendUnique(&streams, deriveMjpegSiblingURLs(url))
                }
            }
            appendUnique(&snapshots, snapResolved)
            if streamResolved.contains(where: { isSnapmakerMonitorURL($0) })
                || snapResolved.contains(where: { isSnapmakerMonitorURL($0) })
            {
                needsWake = true
            }
            if isSnapmakerU1 {
                appendUnique(&snapshots, snapmakerMonitorURLs)
            }
        } else if isSnapmakerU1 {
            appendUnique(&streams, [
                "http://\(cleanHost)/webcam/stream.mjpg",
                "http://\(cleanHost)/webcam/?action=stream",
                "http://\(cleanHost)/webcam/stream",
                "http://\(cleanHost):8080/stream",
            ])
            appendUnique(&snapshots, snapmakerMonitorURLs)
            appendUnique(&snapshots, ["http://\(cleanHost)/webcam/snapshot.jpg"])
            needsWake = true
        } else {
            appendUnique(&streams, [
                "http://\(cleanHost):8080/stream",
                "http://\(cleanHost)/webcam/?action=stream",
                "http://\(cleanHost)/webcam/stream",
                "http://\(cleanHost)/webcam/stream.mjpg",
                "http://\(cleanHost):8080/?action=stream",
            ])
            appendUnique(&snapshots, [
                "http://\(cleanHost)/webcam/?action=snapshot",
                "http://\(cleanHost)/webcam/snapshot.jpg",
            ])
            appendUnique(&snapshots, snapmakerMonitorURLs)
        }

        return MoonrakerCameraPlan(streamURLs: streams, snapshotURLs: snapshots, needsSnapmakerWake: needsWake)
    }

    /// Queries Moonraker `/server/webcams/list` and `/printer/objects/list` and builds the full
    /// camera candidate plan (COSMOS, generic Klipper/Mainsail/Fluidd, and Snapmaker U1 stock/extended).
    public static func resolveMoonrakerCameraPlan(printer: ConnectedPrinter) async -> MoonrakerCameraPlan {
        guard let ip = printer.ip, !ip.isEmpty else {
            return MoonrakerCameraPlan(streamURLs: [], snapshotURLs: [], needsSnapmakerWake: false)
        }
        let base = baseURL(host: ip, port: printer.port)
        async let webcamsTask = fetchOptionalJSON("\(base)/server/webcams/list", apiKey: printer.apiKey)
        async let objectsTask = fetchOptionalJSON("\(base)/printer/objects/list", apiKey: printer.apiKey)
        let webcamsObj = await webcamsTask
        let objectsObj = await objectsTask
        let cams = (webcamsObj?["result"] as? [String: Any])?["webcams"] as? [[String: Any]]
        let objects = ((objectsObj?["result"] as? [String: Any])?["objects"] as? [String]) ?? []
        let isSnapmaker = isSnapmakerU1Objects(objects)
        return buildMoonrakerCameraPlan(host: ip, moonrakerPort: printer.port, cams: cams, isSnapmakerU1: isSnapmaker)
    }

    /// Queries Moonraker `/server/webcams/list` and resolves the preferred MJPEG stream URL,
    /// falling back to `http://<host>:8080/stream` (`LanPrintMonitorMoonraker.kt`).
    public static func resolveMoonrakerCameraURL(printer: ConnectedPrinter) async -> String? {
        guard let ip = printer.ip, !ip.isEmpty else { return nil }
        let plan = await resolveMoonrakerCameraPlan(printer: printer)
        return plan.streamURLs.first ?? plan.snapshotURLs.first ?? "http://\(ip):8080/stream"
    }

    /// Sends Snapmaker U1 stock firmware's `camera.start_monitor` JSON-RPC command over Moonraker's
    /// WebSocket so `/server/files/camera/monitor.jpg` wakes and stays fresh. Returns `false` if the
    /// server rejects the method (e.g. `-32601 Method not found` on non-Snapmaker Moonraker).
    @discardableResult
    public static func wakeSnapmakerCamera(printer: ConnectedPrinter) async -> Bool {
        guard let ip = printer.ip, !ip.isEmpty else { return false }
        let hostPart = (printer.port == 80 || !(1...65535).contains(printer.port)) ? ip : "\(ip):\(printer.port)"
        guard let wsURL = URL(string: "ws://\(hostPart)/websocket") else { return false }
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 4
        let session = URLSession(configuration: config)
        var req = URLRequest(url: wsURL, timeoutInterval: 4)
        let trimmedKey = printer.apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmedKey.isEmpty && trimmedKey != cc2DefaultToken {
            req.setValue(trimmedKey, forHTTPHeaderField: "X-Api-Key")
        }
        let ws = session.webSocketTask(with: req)
        ws.resume()
        defer {
            ws.cancel(with: .normalClosure, reason: nil)
            session.invalidateAndCancel()
        }

        let payload = #"{"jsonrpc":"2.0","method":"camera.start_monitor","params":{"domain":"lan","interval":0},"id":4242}"#
        do {
            try await ws.send(.string(payload))
            let deadline = Date().addingTimeInterval(3.0)
            while Date() < deadline {
                let remaining = max(0.2, deadline.timeIntervalSinceNow)
                let msg = try await withThrowingTaskGroup(of: URLSessionWebSocketTask.Message.self) { group in
                    group.addTask { try await ws.receive() }
                    group.addTask {
                        try await Task.sleep(for: .milliseconds(Int(remaining * 1000)))
                        throw URLError(.timedOut)
                    }
                    guard let first = try await group.next() else { throw URLError(.timedOut) }
                    group.cancelAll()
                    return first
                }
                let text: String
                switch msg {
                case .string(let s): text = s
                case .data(let d): text = String(data: d, encoding: .utf8) ?? ""
                @unknown default: continue
                }
                guard let raw = text.data(using: .utf8),
                      let json = try? JSONSerialization.jsonObject(with: raw) as? [String: Any],
                      let id = json["id"] as? Int, id == 4242
                else { continue }
                return json["error"] == nil
            }
        } catch {
            return false
        }
        return false
    }

    // MARK: - Elegoo CC2 LAN Upload (`PUT /upload`) + Start Print (MQTT 1883 method 1020)

    public static let cc2DefaultToken = "123456"
    public static let accessCodeRejectedMessage =
        String(localized: "The printer rejected the access code. Enter the code shown on its screen.")

    public static func isTransientRegistrationSlotError(_ raw: String) -> Bool {
        let lower = raw.lowercased()
        return lower.contains("too many clients") ||
            lower.contains("already registered") ||
            lower.contains("max lan connections")
    }

    public static func friendlyLanError(ip: String, raw: String) -> String {
        let lower = raw.lowercased()
        if lower.contains("too many clients") {
            return String(localized: "Printer reached its max LAN connections (too many clients). Close ElegooSlicer or Matrix on other devices, or restart the printer.")
        }
        if lower.contains("failed to connect") || lower.contains("timed out") || lower.contains("econnrefused") || lower.contains("connection refused") {
            return String(localized: "Couldn't reach printer on Wi-Fi (\(ip)). Check that your device and printer are on the same network.")
        }
        return raw
    }

    /// Chunked 1 MiB HTTP PUT `/upload` + LAN MQTT 3.1.1 registration & `method: 1020` start print
    /// (`LanPrintManager.kt:865-1031`).
    public static func uploadAndPrintCC2(
        printer: ConnectedPrinter,
        gcodeURL: URL,
        slots: [PrintSlot] = [],
        bedLeveling: Bool = false,
        httpPort: Int? = nil,
        mqttPort: UInt16 = 1883,
        monitor: CC2LanMonitor? = nil,
        onStatus: (@Sendable (String) -> Void)? = nil
    ) async throws {
        guard let ip = printer.ip, !ip.isEmpty else {
            throw LanPrinterError.message(String(localized: "Missing printer IP address."))
        }
        guard let serial = printer.serial, !serial.isEmpty else {
            throw LanPrinterError.message(String(localized: "Missing printer serial number."))
        }
        let fileData = try Data(contentsOf: gcodeURL)
        guard !fileData.isEmpty else {
            throw LanPrinterError.message(String(localized: "Sliced G-code file is empty."))
        }
        let token = printer.apiKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? cc2DefaultToken
            : printer.apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        let md5 = md5Hex(fileData)
        let fileName = gcodeURL.lastPathComponent
        let total = fileData.count
        let chunkSize = 1024 * 1024
        let uploadBase = baseURL(host: ip, port: httpPort ?? printer.port)
        guard let uploadURL = URL(string: "\(uploadBase)/upload") else {
            throw LanPrinterError.message(String(localized: "Invalid CC2 upload URL."))
        }

        onStatus?(String(localized: "Uploading G-code to \(printer.name.isEmpty ? ip : printer.name)…"))
        var offset = 0
        while offset < total {
            let len = min(chunkSize, total - offset)
            let chunk = fileData.subdata(in: offset..<(offset + len))
            var chunkErr: String? = nil

            for attempt in 0..<3 {
                var req = URLRequest(url: uploadURL, timeoutInterval: 120)
                req.httpMethod = "PUT"
                req.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
                req.setValue("bytes \(offset)-\(offset + len - 1)/\(total)", forHTTPHeaderField: "Content-Range")
                req.setValue(fileName, forHTTPHeaderField: "X-File-Name")
                req.setValue(md5, forHTTPHeaderField: "X-File-MD5")
                req.setValue(token, forHTTPHeaderField: "X-Token")
                req.httpBody = chunk

                do {
                    let (respData, resp) = try await URLSession.shared.data(for: req)
                    let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
                    if code == 401 {
                        throw LanPrinterError.message(accessCodeRejectedMessage)
                    }
                    if (200...299).contains(code) {
                        chunkErr = nil
                        break
                    }
                    let body = String(data: respData, encoding: .utf8)?.prefix(180) ?? ""
                    chunkErr = String(localized: "CC2 upload failed (HTTP \(code)): \(String(body))")
                    if (400...499).contains(code) {
                        throw LanPrinterError.message(chunkErr!)
                    }
                } catch let e as LanPrinterError {
                    throw e
                } catch {
                    chunkErr = String(localized: "Couldn't reach printer on Wi-Fi (\(ip)): \(error.localizedDescription)")
                }
                if attempt < 2 {
                    try? await Task.sleep(for: .milliseconds(500 * (attempt + 1)))
                }
            }
            if let chunkErr {
                throw LanPrinterError.message(chunkErr)
            }
            offset += len
            let pct = Int(Double(offset) * 100.0 / Double(total))
            onStatus?(String(localized: "Uploading G-code… \(pct)%"))
        }

        onStatus?(String(localized: "Starting print…"))
        if let monitor, monitor.matches(ip: ip, serial: serial, accessCode: token) {
            try await monitor.startPrint(
                fileName: fileName,
                slots: slots,
                bedLeveling: bedLeveling,
                onStatus: onStatus
            )
            return
        }
        let retryDelaysSec: [Double] = [3, 5, 8, 10]
        for attempt in 0...retryDelaysSec.count {
            do {
                try await startPrintCC2(
                    ip: ip,
                    serial: serial,
                    fileName: fileName,
                    slots: slots,
                    token: token,
                    bedLeveling: bedLeveling,
                    mqttPort: mqttPort
                )
                return
            } catch let e as LanPrinterError {
                let msg = e.localizedDescription
                if !isTransientRegistrationSlotError(msg) || attempt == retryDelaysSec.count {
                    throw LanPrinterError.message(friendlyLanError(ip: ip, raw: msg))
                }
                onStatus?(String(localized: "Waiting for a printer connection slot…"))
                try? await Task.sleep(for: .seconds(retryDelaysSec[attempt]))
                onStatus?(String(localized: "Starting print…"))
            }
        }
    }

    private static func startPrintCC2(
        ip: String,
        serial: String,
        fileName: String,
        slots: [PrintSlot],
        token: String,
        bedLeveling: Bool,
        mqttPort: UInt16
    ) async throws {
        let clientId = "1_PC_\(Int.random(in: 100_000...999_999))"
        let requestId = "\(clientId)_req"
        let mqtt = MqttWireClient(
            endpoint: .tcp(host: ip, port: mqttPort),
            version: .v311,
            clientId: clientId,
            username: CC2LanMonitor.defaultMqttUser,
            password: token,
            keepAlive: 30
        )

        let registrations = LockedStringQueue()
        let responses = LockedStringQueue()
        mqtt.onMessage = { msg in
            if msg.topic.hasSuffix("/register_response") {
                registrations.append(msg.text)
            } else {
                responses.append(msg.text)
            }
        }

        defer { mqtt.disconnect() }

        do {
            try await mqtt.connect(timeoutSeconds: 12)
        } catch let e as MqttClientError where e.isAuthFailure {
            throw LanPrinterError.message(accessCodeRejectedMessage)
        }

        try await mqtt.subscribe(topics: [
            "elegoo/\(serial)/\(clientId)/api_response",
            "elegoo/\(serial)/\(requestId)/register_response",
        ], timeoutSeconds: 8)

        let regData = try JSONSerialization.data(withJSONObject: [
            "client_id": clientId,
            "request_id": requestId,
        ])
        try await mqtt.publish(topic: "elegoo/\(serial)/api_register", payload: regData)

        let regDeadline = Date().addingTimeInterval(8)
        while Date() < regDeadline {
            if let regMsg = registrations.popFirst() {
                if let d = regMsg.data(using: .utf8),
                   let obj = try? JSONSerialization.jsonObject(with: d) as? [String: Any],
                   let err = ModelBrowserHTTP.stringValue(obj["error"]),
                   !err.isEmpty && err.lowercased() != "ok"
                {
                    throw LanPrinterError.message(String(localized: "Printer registration failed: \(err)"))
                }
                break
            }
            try? await Task.sleep(for: .milliseconds(150))
        }

        let reqNum = Int.random(in: 1000...9999)
        let slotArr: [[String: Any]] = slots.map { ["t": $0.t, "canvas_id": $0.canvasId, "tray_id": $0.trayId] }
        let startObj: [String: Any] = [
            "id": reqNum,
            "method": 1020,
            "params": [
                "storage_media": "local",
                "filename": fileName,
                "config": [
                    "delay_video": false,
                    "printer_check": bedLeveling,
                    "print_layout": "A",
                    "bedlevel_force": bedLeveling,
                    "slot_map": slotArr,
                ],
            ],
        ]
        let startData = try JSONSerialization.data(withJSONObject: startObj)
        try await mqtt.publish(topic: "elegoo/\(serial)/\(clientId)/api_request", payload: startData)

        let deadline = Date().addingTimeInterval(20)
        while Date() < deadline {
            if let msg = responses.popFirst() {
                guard let d = msg.data(using: .utf8),
                      let obj = try? JSONSerialization.jsonObject(with: d) as? [String: Any],
                      ModelBrowserHTTP.intValue(obj["id"]) == reqNum
                else { continue }
                let resultObj = obj["result"] as? [String: Any]
                let code: Int
                if let resultObj {
                    if let ec = ModelBrowserHTTP.intValue(resultObj["error_code"]) {
                        code = ec
                    } else if let c = ModelBrowserHTTP.intValue(resultObj["code"]) {
                        code = c
                    } else {
                        code = 0
                    }
                } else {
                    code = -1
                }
                if code == 0 { return }
                throw LanPrinterError.message(String(localized: "Printer rejected start (error \(code))."))
            }
            try? await Task.sleep(for: .milliseconds(150))
        }
        throw LanPrinterError.message(String(localized: "Printer did not respond to start command."))
    }

    // MARK: - Elegoo CC1 SDCP Upload (`POST /uploadFile/upload`) + Start Print (`Cmd 128`)

    /// Chunked 1 MiB multipart `POST /uploadFile/upload` + one-shot SDCP `Cmd 128` (`LanPrintManager.kt:153-273`).
    public static func uploadAndPrintCC1(
        printer: ConnectedPrinter,
        gcodeURL: URL,
        slots: [PrintSlot] = [],
        bedLeveling: Bool = false,
        httpPort: Int? = nil,
        wsPort: Int = CC1LanMonitor.wsPort,
        onStatus: (@Sendable (String) -> Void)? = nil
    ) async throws {
        guard let ip = printer.ip, !ip.isEmpty else {
            throw LanPrinterError.message(String(localized: "Missing printer IP address."))
        }
        guard let serial = printer.serial, !serial.isEmpty else {
            throw LanPrinterError.message(String(localized: "Missing CC1 mainboard serial."))
        }
        let fileData = try Data(contentsOf: gcodeURL)
        guard !fileData.isEmpty else {
            throw LanPrinterError.message(String(localized: "Sliced G-code file is empty."))
        }
        let md5 = md5Hex(fileData)
        let uuid = UUID().uuidString
        let total = fileData.count
        let chunkSize = 1024 * 1024
        let fileName = gcodeURL.lastPathComponent
        let ports = cc1UploadPorts(httpPort ?? printer.port)
        var portIndex = 0

        onStatus?(String(localized: "Uploading G-code to \(printer.name.isEmpty ? ip : printer.name)…"))
        var offset = 0
        while offset < total {
            let len = min(chunkSize, total - offset)
            let chunk = fileData.subdata(in: offset..<(offset + len))
            let boundary = "SlicePilotCC1-\(UUID().uuidString)"
            var body = Data()
            func addField(_ name: String, _ value: String) {
                body.append(Data("--\(boundary)\r\n".utf8))
                body.append(Data("Content-Disposition: form-data; name=\"\(name)\"\r\n\r\n".utf8))
                body.append(Data("\(value)\r\n".utf8))
            }
            addField("Check", "1")
            addField("S-File-MD5", md5)
            addField("Offset", "\(offset)")
            addField("Uuid", uuid)
            addField("TotalSize", "\(total)")
            body.append(Data("--\(boundary)\r\n".utf8))
            body.append(Data("Content-Disposition: form-data; name=\"File\"; filename=\"\(fileName)\"\r\n".utf8))
            body.append(Data("Content-Type: application/octet-stream\r\n\r\n".utf8))
            body.append(chunk)
            body.append(Data("\r\n--\(boundary)--\r\n".utf8))

            guard let uploadURL = URL(string: "\(baseURL(host: ip, port: ports[portIndex]))/uploadFile/upload") else {
                throw LanPrinterError.message(String(localized: "Invalid CC1 upload URL."))
            }
            // The last chunk is answered only after the printer has MD5-checked the whole file.
            var req = URLRequest(url: uploadURL, timeoutInterval: 120)
            req.httpMethod = "POST"
            req.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
            req.httpBody = body

            let respData: Data
            let resp: URLResponse
            do {
                (respData, resp) = try await URLSession.shared.data(for: req)
            } catch let err as URLError where err.code == .cannotConnectToHost && offset == 0 && portIndex + 1 < ports.count {
                // Nothing listening on this port: SDCP v3 documents the upload on 3030, while stock
                // CC1 also serves it on 80. Only switch before the first chunk landed.
                portIndex += 1
                continue
            }
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            let text = String(data: respData, encoding: .utf8) ?? ""
            guard (200...299).contains(code), text.contains("000000") else {
                throw LanPrinterError.message(String(localized: "CC1 upload failed (HTTP \(code)): \(String(text.prefix(120)))"))
            }
            offset += len
            let pct = Int(Double(offset) * 100.0 / Double(total))
            onStatus?(String(localized: "Uploading G-code… \(pct)%"))
        }

        onStatus?(String(localized: "Starting print…"))
        let slotArr: [[String: Any]] = slots.map { ["t": $0.t, "canvas_id": $0.canvasId, "tray_id": $0.trayId] }
        let params: [String: Any] = [
            "Filename": "/local/\(fileName)",
            "StartLayer": 0,
            "Calibration_switch": bedLeveling ? 1 : 0,
            "PrintPlatformType": 0,
            "Tlp_Switch": 0,
            "slot_map": slotArr,
        ]
        let ok = await CC1LanMonitor.oneShotCommand(
            ip: ip,
            mainboard: serial,
            cmd: CC1LanMonitor.cmdStartPrint,
            data: params,
            port: wsPort
        )
        guard ok else {
            throw LanPrinterError.message(String(localized: "The printer rejected the print command."))
        }
    }

    /// Idle timeout for the Moonraker upload POST (Android `MOONRAKER_UPLOAD_RESPONSE_TIMEOUT_S`).
    static let moonrakerUploadResponseTimeout: TimeInterval = 300

    /// HTTP ports to try for the CC1 upload: the configured one (default 80), then SDCP's 3030
    /// (Android `LanPrintManager.cc1UploadPorts`).
    public static func cc1UploadPorts(_ configuredPort: Int) -> [Int] {
        let first = (1...65535).contains(configuredPort) ? configuredPort : 80
        return first == 3030 ? [3030] : [first, 3030]
    }

    public static func md5Hex(_ data: Data) -> String {
        var digest = [UInt8](repeating: 0, count: Int(CC_MD5_DIGEST_LENGTH))
        data.withUnsafeBytes { buf in
            _ = CC_MD5(buf.baseAddress, CC_LONG(data.count), &digest)
        }
        return digest.map { String(format: "%02x", $0) }.joined()
    }

    private static func baseURL(host: String, port: Int) -> String {
        port == 80 ? "http://\(host)" : "http://\(host):\(port)"
    }

    private static func moonrakerRequest(
        urlString: String,
        method: String,
        apiKey: String,
        timeout: TimeInterval
    ) async throws -> (Data, Int) {
        guard let url = URL(string: urlString) else {
            throw LanPrinterError.message(String(localized: "Invalid LAN printer URL."))
        }
        var req = URLRequest(url: url, timeoutInterval: timeout)
        req.httpMethod = method
        if !apiKey.isEmpty {
            req.setValue(apiKey, forHTTPHeaderField: "X-Api-Key")
        }
        let (data, resp) = try await URLSession.shared.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        return (data, code)
    }

    private static func fetchOptionalJSON(_ urlString: String, apiKey: String) async -> [String: Any]? {
        guard let (data, code) = try? await moonrakerRequest(urlString: urlString, method: "GET", apiKey: apiKey, timeout: 4),
              (200...299).contains(code),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        else { return nil }
        return obj
    }
}

private final class LockedStringQueue: @unchecked Sendable {
    private let lock = NSLock()
    private var items: [String] = []

    func append(_ value: String) {
        lock.withLock { items.append(value) }
    }

    func popFirst() -> String? {
        lock.withLock { items.isEmpty ? nil : items.removeFirst() }
    }
}

/// Reports bytes written for one upload task, at most once per whole percent plus once when the
/// whole body is sent (Android `ProgressFileRequestBody`).
final class UploadProgressDelegate: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    private let lock = NSLock()
    private var lastPercent = -1
    private var finished = false
    private let onProgress: @Sendable (_ sent: Int64, _ total: Int64) -> Void

    init(onProgress: @escaping @Sendable (_ sent: Int64, _ total: Int64) -> Void) {
        self.onProgress = onProgress
    }

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        didSendBodyData bytesSent: Int64,
        totalBytesSent: Int64,
        totalBytesExpectedToSend: Int64
    ) {
        let total = max(totalBytesExpectedToSend, 1)
        let percent = Int(totalBytesSent * 100 / total)
        let report: Bool = lock.withLock {
            if finished { return false }
            if totalBytesSent >= total { finished = true; return true }
            guard percent != lastPercent else { return false }
            lastPercent = percent
            return true
        }
        if report { onProgress(totalBytesSent, total) }
    }
}
