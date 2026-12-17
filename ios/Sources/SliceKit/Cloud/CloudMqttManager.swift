//
//  CloudMqttManager.swift
//
//  Port of `android/app/src/main/java/world/yemyat/slicepilot/cloud/MqttManager.kt`.
//  Connects to Elegoo Cloud's MQTT 5.0 WebSocket broker, subscribes to the user's device topics,
//  and merges incremental print status deltas, live online/offline events, and filament updates.
//

import Foundation

public final class CloudMqttManager: @unchecked Sendable {
    private static let statusNodeKeys: Set<String> = [
        "machine_status",
        "print_status",
        "extruder",
        "heater_bed",
        "ztemperature_sensor",
        "chamber",
        "fans",
        "led",
        "gcode_move_inf",
        "gcode_move",
    ]

    private let lock = NSLock()
    private var activeClient: MqttWireClient?
    private var runTask: Task<Void, Never>?
    private var activeConfig: CloudMqttConfig?
    private var printStatusMap: [String: PrintStatus] = [:]
    private var onlineStatusMap: [String: Bool] = [:]
    private var filamentMap: [String: FilamentInfo] = [:]
    private var _connected: Bool = false

    public var connected: Bool {
        lock.withLock { _connected }
    }

    public var onStatusUpdate: (@Sendable (String, PrintStatus) -> Void)?
    public var onOnlineUpdate: (@Sendable (String, Bool) -> Void)?
    public var onFilamentUpdate: (@Sendable (String, FilamentInfo) -> Void)?
    public var onConnectionChange: (@Sendable (Bool) -> Void)?

    public init() {}

    public func status(for deviceCode: String) -> PrintStatus? {
        lock.withLock { printStatusMap[deviceCode] }
    }

    public func filament(for deviceCode: String) -> FilamentInfo? {
        lock.withLock { filamentMap[deviceCode] }
    }

    /// Seed or refresh the per-device baseline from a full REST report snapshot so incremental MQTT
    /// deltas (which omit `total_layer`, `filename`, targets, etc.) never clobber the full status.
    @discardableResult
    public func seedPrintStatus(deviceCode: String, snapshot: PrintStatus) -> PrintStatus {
        guard !deviceCode.isEmpty else { return snapshot }
        let merged: PrintStatus = lock.withLock {
            if let existing = printStatusMap[deviceCode], existing.live {
                let combined = Self.mergeSnapshotWithLive(snapshot: snapshot, live: existing)
                printStatusMap[deviceCode] = combined
                return combined
            } else {
                printStatusMap[deviceCode] = snapshot
                return snapshot
            }
        }
        return merged
    }

    /// Record a user-requested CC2 speed mode in the cached cloud status so routine MQTT deltas
    /// that omit `gcode_move_inf` keep the chosen mode until the printer reports `speed_mode`.
    public func applyOptimisticSpeedMode(deviceCode: String, mode: Int) {
        guard !deviceCode.isEmpty else { return }
        let clamped = min(3, max(0, mode))
        lock.withLock {
            guard var existing = printStatusMap[deviceCode] else { return }
            existing.speedMode = clamped
            existing.reportedSpeedPercent = nil
            existing.speedModeReported = false
            printStatusMap[deviceCode] = existing
        }
    }

    /// Resets any latched terminal state (`.error` / `.stopped` / `.completed`) in the live
    /// cloud status cache when starting a brand-new print job, preserving known temps/light/fans.
    public func resetForNewPrint(deviceCode: String, filename: String, totalLayers: Int, estimatedSeconds: Int?) {
        guard !deviceCode.isEmpty else { return }
        lock.withLock {
            var next = printStatusMap[deviceCode] ?? PrintStatus()
            next.state = .printing
            next.filename = filename
            next.progress = 0
            next.currentLayer = 0
            next.totalLayer = max(1, totalLayers)
            next.elapsedSec = 0
            next.remainingSec = estimatedSeconds
            next.isLeveling = false
            next.live = true
            printStatusMap[deviceCode] = next
        }
    }

    public func start(config: CloudMqttConfig) {
        stop()
        lock.withLock {
            activeConfig = config
        }
        let task = Task.detached(priority: .utility) { [weak self] in
            guard let self else { return }
            let backoffs: [Double] = [2, 4, 8, 15]
            var attempt = 0
            while !Task.isCancelled {
                let currentCfg = self.lock.withLock { self.activeConfig }
                guard let cfg = currentCfg, let wsURL = cfg.webSocketURL else { break }

                let client = MqttWireClient(
                    endpoint: .webSocket(url: wsURL),
                    version: .v50,
                    clientId: cfg.clientId,
                    username: cfg.username,
                    password: cfg.password,
                    keepAlive: 60
                )

                let disconnectedStream = AsyncStream<Void> { continuation in
                    client.onDisconnect = { _ in
                        continuation.yield()
                        continuation.finish()
                    }
                    client.onMessage = { [weak self] msg in
                        self?.handleMessage(topic: msg.topic, payload: msg.text)
                    }
                }

                self.lock.withLock { self.activeClient = client }
                do {
                    try await client.connect(timeoutSeconds: 12)
                    try await client.subscribe(topics: cfg.topicFilters, timeoutSeconds: 8)
                    attempt = 0
                    self.setConnected(true)
                    // Park until the broker drops or stop() cancels us.
                    for await _ in disconnectedStream { break }
                } catch {
                    client.disconnect()
                }
                self.setConnected(false)
                if Task.isCancelled { break }
                let waitSec = backoffs[min(attempt, backoffs.count - 1)]
                attempt += 1
                try? await Task.sleep(for: .seconds(waitSec))
            }
        }
        lock.withLock { runTask = task }
    }

    public func stop() {
        let (task, client) = lock.withLock { () -> (Task<Void, Never>?, MqttWireClient?) in
            activeConfig = nil
            let t = runTask
            let c = activeClient
            runTask = nil
            activeClient = nil
            _connected = false
            return (t, c)
        }
        task?.cancel()
        client?.disconnect()
        onConnectionChange?(false)
    }

    // MARK: - Payload parsing (`MqttManager.kt:196-416`)

    public func handleMessage(topic _: String, payload: String) {
        guard let data = payload.data(using: .utf8),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let deviceCode = Self.extractDeviceCode(json), !deviceCode.isEmpty
        else { return }

        if let onlineRaw = json["onlineStatus"] {
            let isOnline = Self.parseOnline(onlineRaw)
            lock.withLock { onlineStatusMap[deviceCode] = isOnline }
            onOnlineUpdate?(deviceCode, isOnline)
        }

        if let node = Self.findStatusNode(json, depth: 0) {
            let merged: PrintStatus = lock.withLock {
                let prev = printStatusMap[deviceCode] ?? PrintStatus()
                let next = LanStatusMerger.mergeCC2Status(base: prev, json: node)
                printStatusMap[deviceCode] = next
                return next
            }
            onStatusUpdate?(deviceCode, merged)
        }

        if let filament = Self.extractFilament(json) {
            let merged: FilamentInfo = lock.withLock {
                let next = Self.mergeFilamentUpdate(existing: filamentMap[deviceCode], incoming: filament)
                filamentMap[deviceCode] = next
                return next
            }
            onFilamentUpdate?(deviceCode, merged)
        }
    }

    private func setConnected(_ value: Bool) {
        let changed = lock.withLock { () -> Bool in
            if _connected == value { return false }
            _connected = value
            return true
        }
        if changed {
            onConnectionChange?(value)
        }
    }

    /// Combine a full REST snapshot with live MQTT delta state (`MqttManager.kt:281`).
    public static func mergeSnapshotWithLive(snapshot: PrintStatus, live: PrintStatus) -> PrintStatus {
        let sameActiveJob =
            snapshot.state.isInProgress
            && live.state.isInProgress
            && (snapshot.filename.isEmpty || live.filename.isEmpty || snapshot.filename == live.filename)
        var out = snapshot
        if out.filename.isEmpty, sameActiveJob { out.filename = live.filename }
        if out.totalLayer <= 0, sameActiveJob { out.totalLayer = live.totalLayer }
        if sameActiveJob {
            let liveAhead = live.elapsedSec > snapshot.elapsedSec
                || live.progress > snapshot.progress
                || live.currentLayer > snapshot.currentLayer
            out.currentLayer = max(snapshot.currentLayer, live.currentLayer)
            out.progress = max(snapshot.progress, live.progress)
            out.elapsedSec = max(snapshot.elapsedSec, live.elapsedSec)
            if liveAhead, let liveRem = live.remainingSec {
                out.remainingSec = liveRem
            } else if out.remainingSec == nil {
                out.remainingSec = live.remainingSec
            }
        }
        if !snapshot.speedModeReported {
            out.speedMode = live.speedMode
            out.reportedSpeedPercent = live.reportedSpeedPercent
            out.speedModeReported = live.speedModeReported
        }
        if out.lightOn == nil { out.lightOn = live.lightOn }
        out.live = true
        return out
    }

    private static func findStatusNode(_ json: [String: Any], depth: Int) -> [String: Any]? {
        guard depth <= 6 else { return nil }
        if statusNodeKeys.contains(where: { json[$0] != nil }) {
            return flattenReportArrays(json)
        }
        for (_, value) in json {
            if let dict = value as? [String: Any] {
                if let found = findStatusNode(dict, depth: depth + 1) { return found }
            } else if let arr = value as? [Any] {
                for elem in arr {
                    if let dict = elem as? [String: Any],
                       let found = findStatusNode(dict, depth: depth + 1)
                    {
                        return found
                    }
                }
            } else if let str = value as? String, str.hasPrefix("{"),
                      let d = str.data(using: .utf8),
                      let nested = try? JSONSerialization.jsonObject(with: d) as? [String: Any],
                      let found = findStatusNode(nested, depth: depth + 1)
            {
                return found
            }
        }
        return nil
    }

    private static func flattenReportArrays(_ json: [String: Any]) -> [String: Any] {
        var out: [String: Any] = [:]
        for (key, value) in json {
            if let arr = value as? [[String: Any]], !arr.isEmpty {
                var obj: [String: Any] = [:]
                var allReportEntries = true
                for entry in arr {
                    guard let linkKey = ModelBrowserHTTP.stringValue(entry["reportLinkKey"]) else {
                        allReportEntries = false
                        break
                    }
                    var rv: Any = entry["reportValue"] ?? NSNull()
                    if let s = rv as? String, s.hasPrefix("{"),
                       let d = s.data(using: .utf8),
                       let parsed = try? JSONSerialization.jsonObject(with: d) as? [String: Any]
                    {
                        rv = parsed
                    }
                    obj[linkKey] = rv
                }
                if allReportEntries && !obj.isEmpty {
                    out[key] = obj
                    continue
                }
            }
            out[key] = value
        }
        return out
    }

    private static func extractDeviceCode(_ json: [String: Any]) -> String? {
        let keys = ["deviceCode", "serialNo", "sn", "deviceId", "device_id"]
        for k in keys {
            if let v = ModelBrowserHTTP.stringValue(json[k]), !v.isEmpty { return v }
        }
        if let d = json["data"] as? [String: Any] {
            for k in keys {
                if let v = ModelBrowserHTTP.stringValue(d[k]), !v.isEmpty { return v }
            }
        }
        return nil
    }

    private static func parseOnline(_ v: Any) -> Bool {
        if let b = v as? Bool { return b }
        if let n = v as? NSNumber { return n.intValue == 1 }
        if let s = v as? String {
            let l = s.lowercased()
            return l == "1" || l == "online" || l == "true"
        }
        return false
    }

    /// Merge a live MQTT filament update onto any existing filament snapshot without wiping
    /// out known Canvas/AMS trays when a single-field MQTT message omits tray metadata.
    public static func mergeFilamentUpdate(existing: FilamentInfo?, incoming: FilamentInfo) -> FilamentInfo {
        if let existing, !existing.trays.isEmpty, incoming.trays.isEmpty {
            return FilamentInfo(
                present: existing.present || incoming.present,
                name: incoming.name.isEmpty ? existing.name : incoming.name,
                colorHex: incoming.colorHex ?? existing.colorHex,
                remaining: incoming.remaining ?? existing.remaining,
                trays: existing.trays
            )
        }
        return incoming
    }

    public static func extractFilament(_ json: [String: Any]) -> FilamentInfo? {
        if let parsed = ElegooCloudClient.parseFilament(json) { return parsed }
        if let data = json["data"] as? [String: Any], let parsed = ElegooCloudClient.parseFilament(data) {
            return parsed
        }
        if let lan = LanStatusMerger.parseLanFilamentMessage(json: json), !lan.trays.isEmpty {
            return lan
        }
        let name = firstString(json, keys: ["filamentType", "resinType", "materialName", "material", "filament", "resin"])
        let color = firstString(json, keys: ["filamentColor", "resinColor", "color", "colour"])
        let remaining = firstInt(json, keys: ["remaining", "remain", "remainAmount", "remainingPercent", "resinRemaining", "filamentRemaining"])
        guard name != nil || color != nil || remaining != nil else { return nil }
        return FilamentInfo(
            present: true,
            name: name ?? "",
            colorHex: normalizeColor(color),
            remaining: remaining.map { min(100, max(0, $0)) }
        )
    }

    private static func normalizeColor(_ raw: String?) -> String? {
        guard let raw else { return nil }
        let s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !s.isEmpty else { return nil }
        if s.hasPrefix("#") { return s }
        if s.count == 6, s.allSatisfy(\.isHexDigit) { return "#\(s)" }
        if s.count == 8, s.allSatisfy(\.isHexDigit) { return "#\(s.dropFirst(2))" }
        return nil
    }

    private static func firstString(_ root: [String: Any], keys: [String]) -> String? {
        for k in keys {
            if let s = ModelBrowserHTTP.stringValue(root[k]), !s.isEmpty { return s }
        }
        for (_, v) in root {
            if let dict = v as? [String: Any], let found = firstString(dict, keys: keys) {
                return found
            }
        }
        return nil
    }

    private static func firstInt(_ root: [String: Any], keys: [String]) -> Int? {
        for k in keys {
            if let i = ModelBrowserHTTP.intValue(root[k]) { return i }
        }
        for (_, v) in root {
            if let dict = v as? [String: Any], let found = firstInt(dict, keys: keys) {
                return found
            }
        }
        return nil
    }
}
