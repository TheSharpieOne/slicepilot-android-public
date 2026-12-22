//
//  LanPrinterMonitors.swift
//
//  Phase 5.3 port of `LanPrintMonitor.kt` (Elegoo CC2 LAN MQTT 1883) and
//  `LanPrintMonitorCC1.kt` (Elegoo CC1 SDCP WebSocket 3030).
//

import Foundation

public protocol LanLiveMonitor: AnyObject, Sendable {
    var cameraNeedsArm: Bool { get }
    var cameraWarmupMs: Int { get }
    var cameraStreamURL: String { get }
    var cameraSnapshotURL: String? { get }
    var cameraApiKey: String { get }
    var cameraDigestCredentials: (user: String, pass: String)? { get }

    func start() async -> Bool
    func pausePrint()
    func resumePrint()
    func stopPrint()
    func setTemperature(extruder: Int?, bed: Int?)
    func setFanSpeed(target: String, speed: Int)
    func setPrintSpeed(mode: Int, percent: Int?)
    func setLight(on: Bool)
    func setCamera(enable: Bool)
    func excludeObject(_ name: String)
    func armAutoResume()
    func resetForNewPrint(filename: String, totalLayers: Int, estimatedSeconds: Int?)
    func shutdown()
}

public extension LanLiveMonitor {
    var cameraSnapshotURL: String? { nil }
    var cameraApiKey: String { "" }
    var cameraDigestCredentials: (user: String, pass: String)? { nil }
    func excludeObject(_ name: String) {}
}

// MARK: - Elegoo CC2 LAN MQTT Live Monitor (`LanPrintMonitor.kt`)

public final class CC2LanMonitor: LanLiveMonitor, @unchecked Sendable {
    public static let defaultMqttUser = "elegoo"
    public static let defaultAccessCode = "123456"

    private let ip: String
    private let serial: String
    private let accessCode: String
    private let mqttPort: UInt16

    private let lock = NSLock()
    private var client: MqttWireClient?
    private var clientId: String = ""
    private var requestId: String = ""
    private var currentStatus: PrintStatus = PrintStatus(state: .connecting)
    private var running: Bool = false
    private var mqttConnected: Bool = false
    private var lastRegisterError: String? = nil
    private var lastConnectError: String? = nil
    private var lastAuthFailure: Bool = false
    private var nextRpcId: Int = 3000
    private var pendingRpcReplies: [Int: LockedBox<[String: Any]?>] = [:]
    private var connectGeneration: Int = 0
    private var desiredCameraEnabled: Bool? = nil
    private var heartbeatTask: Task<Void, Never>?
    private var pollTask: Task<Void, Never>?
    private var reconnectTask: Task<Void, Never>?
    private var controlRetryTask: Task<Void, Never>?
    private var lightRetryTask: Task<Void, Never>?
    private var speedRetryTask: Task<Void, Never>?

    public var onStatus: (@Sendable (PrintStatus) -> Void)?
    public var onFilament: (@Sendable (FilamentInfo) -> Void)?

    public var cameraNeedsArm: Bool { true }
    public var cameraWarmupMs: Int { 2500 }
    public var cameraStreamURL: String { "http://\(ip):8080/?action=stream" }

    public init(ip: String, serial: String, accessCode: String = defaultAccessCode, mqttPort: UInt16 = 1883) {
        self.ip = ip
        self.serial = serial
        let trimmed = accessCode.trimmingCharacters(in: .whitespacesAndNewlines)
        self.accessCode = trimmed.isEmpty ? Self.defaultAccessCode : trimmed
        self.mqttPort = mqttPort
    }

    public func matches(ip: String, serial: String, accessCode: String) -> Bool {
        let trimmed = accessCode.trimmingCharacters(in: .whitespacesAndNewlines)
        let normalized = trimmed.isEmpty ? Self.defaultAccessCode : trimmed
        return self.ip == ip && self.serial == serial && self.accessCode == normalized
    }

    public var isConnected: Bool {
        lock.withLock { running && mqttConnected && client != nil }
    }

    /// True when the last connection attempt failed because the printer refused the access code.
    public var accessCodeRejected: Bool {
        lock.withLock { lastAuthFailure }
    }

    public func start() async -> Bool {
        if isConnected {
            requestStatus()
            requestCanvas()
            return true
        }
        shutdown()
        guard !ip.isEmpty, !serial.isEmpty else { return false }
        lock.withLock {
            running = true
            currentStatus = PrintStatus(state: .connecting)
        }
        onStatus?(PrintStatus(state: .connecting))
        let ok = await connectAndRegister()
        if !ok {
            shutdown()
        }
        return ok
    }

    /// Sends CC2 `method: 1020` START_PRINT over this monitor's single shared MQTT session,
    /// avoiding a second `api_register` client slot on the printer's ~4-client broker.
    public func startPrint(
        fileName: String,
        slots: [PrintSlot],
        bedLeveling: Bool,
        onStatus: (@Sendable (String) -> Void)? = nil
    ) async throws {
        let reusedExisting = isConnected
        if !reusedExisting {
            try await ensureConnectedForStartPrint(onStatus: onStatus)
        }

        do {
            try await sendStartPrintRpc(fileName: fileName, slots: slots, bedLeveling: bedLeveling)
        } catch let err as StartPrintSendError {
            guard reusedExisting else {
                throw LanPrinterError.message(LanPrinterClient.friendlyLanError(ip: ip, raw: err.reason))
            }
            shutdown()
            try await ensureConnectedForStartPrint(onStatus: onStatus)
            do {
                try await sendStartPrintRpc(fileName: fileName, slots: slots, bedLeveling: bedLeveling)
            } catch let retryErr as StartPrintSendError {
                throw LanPrinterError.message(LanPrinterClient.friendlyLanError(ip: ip, raw: retryErr.reason))
            }
        }
    }

    private struct StartPrintSendError: Error {
        let reason: String
    }

    private func ensureConnectedForStartPrint(onStatus: (@Sendable (String) -> Void)?) async throws {
        let retryDelaysSec: [Double] = [3, 5, 8, 10]
        for attempt in 0...retryDelaysSec.count {
            if await start() { return }
            let (authFail, regErr, connErr) = lock.withLock {
                (lastAuthFailure, lastRegisterError, lastConnectError)
            }
            if authFail {
                throw LanPrinterError.message(LanPrinterClient.accessCodeRejectedMessage)
            }
            let isSlotFull = regErr.map { LanPrinterClient.isTransientRegistrationSlotError($0) } ?? false
            if !isSlotFull || attempt == retryDelaysSec.count {
                let raw: String
                if let regErr {
                    raw = String(localized: "Printer registration failed: \(regErr)")
                } else if let connErr, !connErr.isEmpty {
                    raw = connErr
                } else {
                    raw = "failed to connect"
                }
                throw LanPrinterError.message(LanPrinterClient.friendlyLanError(ip: ip, raw: raw))
            }
            onStatus?(String(localized: "Waiting for a printer connection slot…"))
            try? await Task.sleep(for: .seconds(retryDelaysSec[attempt]))
            onStatus?(String(localized: "Starting print…"))
        }
    }

    private func sendStartPrintRpc(
        fileName: String,
        slots: [PrintSlot],
        bedLeveling: Bool
    ) async throws {
        let (mqtt, cid, sn, reqNum) = lock.withLock { () -> (MqttWireClient?, String, String, Int) in
            let next = nextRpcId
            nextRpcId = next >= 9999 ? 3000 : next + 1
            return (client, clientId, serial, next)
        }
        guard let mqtt, !cid.isEmpty, !sn.isEmpty else {
            throw StartPrintSendError(reason: "MQTT session not connected")
        }

        let replyBox = LockedBox<[String: Any]?>(nil)
        lock.withLock { pendingRpcReplies[reqNum] = replyBox }
        defer { _ = lock.withLock { pendingRpcReplies.removeValue(forKey: reqNum) } }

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
        do {
            try await mqtt.publish(topic: "elegoo/\(sn)/\(cid)/api_request", payload: startData)
        } catch {
            throw StartPrintSendError(reason: error.localizedDescription)
        }

        let deadline = Date().addingTimeInterval(20)
        while Date() < deadline {
            if let obj = replyBox.get() {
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
            if !isConnected {
                throw LanPrinterError.message(String(localized: "Printer disconnected while starting print."))
            }
            try? await Task.sleep(for: .milliseconds(100))
        }
        throw LanPrinterError.message(String(localized: "Printer did not respond to start command."))
    }

    private func connectAndRegister() async -> Bool {
        stopTimersAndClient()
        let myGen: Int = lock.withLock {
            connectGeneration += 1
            mqttConnected = false
            lastRegisterError = nil
            lastConnectError = nil
            lastAuthFailure = false
            return connectGeneration
        }
        let cid = "1_PC_\(Int.random(in: 100_000...999_999))"
        let rid = "\(cid)_req"
        lock.withLock {
            clientId = cid
            requestId = rid
        }

        let mqtt = MqttWireClient(
            endpoint: .tcp(host: ip, port: mqttPort),
            version: .v311,
            clientId: cid,
            username: Self.defaultMqttUser,
            password: accessCode,
            keepAlive: 30
        )

        let regBox = LockedBox<String?>(nil)
        mqtt.onMessage = { [weak self] msg in
            guard let self else { return }
            if msg.topic.hasSuffix("/register_response") {
                regBox.set(msg.text)
            } else {
                self.handlePayload(msg.text)
            }
        }
        mqtt.onDisconnect = { [weak self] _ in
            guard let self else { return }
            let shouldReconnect = self.lock.withLock { () -> Bool in
                if self.connectGeneration != myGen || self.clientId != cid { return false }
                self.mqttConnected = false
                self.currentStatus.live = false
                return self.running
            }
            if shouldReconnect {
                self.onStatus?(self.lock.withLock { self.currentStatus })
                self.scheduleReconnect()
            }
        }

        lock.withLock { client = mqtt }

        do {
            try await mqtt.connect(timeoutSeconds: 8)
            guard !Task.isCancelled, lock.withLock({ running && connectGeneration == myGen }) else {
                mqtt.disconnect()
                return false
            }
            try await mqtt.subscribe(topics: [
                "elegoo/\(serial)/\(cid)/api_response",
                "elegoo/\(serial)/\(rid)/register_response",
                "elegoo/\(serial)/api_status",
            ], timeoutSeconds: 6)

            let regPayload = Self.jsonString(["client_id": cid, "request_id": rid])
            try await mqtt.publish(topic: "elegoo/\(serial)/api_register", text: regPayload)

            let regDeadline = Date().addingTimeInterval(4.0)
            while Date() < regDeadline && regBox.get() == nil {
                guard !Task.isCancelled, lock.withLock({ running && connectGeneration == myGen }) else {
                    mqtt.disconnect()
                    return false
                }
                try? await Task.sleep(for: .milliseconds(100))
            }
            guard !Task.isCancelled, lock.withLock({ running && connectGeneration == myGen }) else {
                mqtt.disconnect()
                return false
            }
            if let regText = regBox.get(),
               let data = regText.data(using: .utf8),
               let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               let err = ModelBrowserHTTP.stringValue(obj["error"]),
               !err.isEmpty && err.lowercased() != "ok"
            {
                lock.withLock {
                    lastRegisterError = err
                    mqttConnected = false
                }
                mqtt.disconnect()
                return false
            }

            lock.withLock {
                if running && connectGeneration == myGen {
                    mqttConnected = true
                }
            }
            requestStatus()
            requestCanvas()
            if let camDesired = lock.withLock({ desiredCameraEnabled }) {
                publishMethod(1042, params: ["enable": camDesired])
            }

            let hb = Task.detached(priority: .utility) { [weak self] in
                while !Task.isCancelled {
                    try? await Task.sleep(for: .seconds(10))
                    guard let self, !Task.isCancelled else { break }
                    self.publishRawRequest(#"{"type":"PING"}"#)
                }
            }
            let poll = Task.detached(priority: .utility) { [weak self] in
                while !Task.isCancelled {
                    try? await Task.sleep(for: .seconds(30))
                    guard let self, !Task.isCancelled else { break }
                    self.requestStatus()
                }
            }
            let accepted: Bool = lock.withLock {
                guard running && connectGeneration == myGen else { return false }
                heartbeatTask = hb
                pollTask = poll
                return true
            }
            if !accepted {
                hb.cancel()
                poll.cancel()
                mqtt.disconnect()
                return false
            }
            return true
        } catch {
            mqtt.disconnect()
            lock.withLock {
                mqttConnected = false
                if let mqttErr = error as? MqttClientError, mqttErr.isAuthFailure {
                    lastAuthFailure = true
                }
                lastConnectError = error.localizedDescription
                if client === mqtt { client = nil }
            }
            return false
        }
    }

    private func scheduleReconnect() {
        let alreadyScheduled = lock.withLock { reconnectTask != nil }
        if alreadyScheduled { return }
        let task = Task.detached(priority: .utility) { [weak self] in
            let backoffs: [Double] = [2, 4, 8, 15]
            var attempt = 0
            while !Task.isCancelled {
                let waitSec = backoffs[min(attempt, backoffs.count - 1)]
                try? await Task.sleep(for: .seconds(waitSec))
                guard let self, !Task.isCancelled else { break }
                let stillRunning = self.lock.withLock { self.running }
                if !stillRunning { break }
                if await self.connectAndRegister() { break }
                attempt += 1
            }
            self?.lock.withLock { self?.reconnectTask = nil }
        }
        lock.withLock { reconnectTask = task }
    }

    public func pausePrint() {
        updateOptimistic { $0.state = .pausing }
        publishMethod(1021, params: [:])
        resendControl(method: 1021) { $0 == .paused }
    }

    public func resumePrint() {
        updateOptimistic { $0.state = .resuming }
        publishMethod(1023, params: [:])
        resendControl(method: 1023) { $0 == .printing }
    }

    public func stopPrint() {
        updateOptimistic { $0.state = .stopping }
        publishMethod(1022, params: [:])
        resendControl(method: 1022) { $0 == .stopped || $0 == .completed }
    }

    public func setTemperature(extruder: Int?, bed: Int?) {
        var params: [String: Any] = [:]
        if let extruder { params["extruder"] = max(0, extruder) }
        if let bed { params["heater_bed"] = max(0, bed) }
        guard !params.isEmpty else { return }
        publishMethod(1028, params: params)
    }

    public func setFanSpeed(target: String, speed: Int) {
        let clamped = min(255, max(0, speed))
        publishMethod(1030, params: [target: clamped])
    }

    public func setPrintSpeed(mode: Int, percent: Int?) {
        let resolved: Int
        if let percent {
            if percent <= 75 { resolved = 0 }
            else if percent <= 125 { resolved = 1 }
            else if percent <= 175 { resolved = 2 }
            else { resolved = 3 }
        } else {
            resolved = min(3, max(0, mode))
        }
        updateOptimistic {
            $0.speedMode = resolved
            $0.reportedSpeedPercent = nil
            $0.speedModeReported = false
        }
        publishMethod(1031, params: ["mode": resolved])
        lock.withLock { speedRetryTask?.cancel() }
        let retry = Task.detached(priority: .utility) { [weak self] in
            try? await Task.sleep(for: .milliseconds(1000))
            guard let self, !Task.isCancelled else { return }
            let confirmedQuickly = self.lock.withLock {
                self.currentStatus.speedModeReported && self.currentStatus.speedMode == resolved
            }
            if confirmedQuickly { return }
            self.requestStatus()
            try? await Task.sleep(for: .milliseconds(2500))
            guard !Task.isCancelled else { return }
            let confirmedAfterPoll = self.lock.withLock {
                self.currentStatus.speedModeReported && self.currentStatus.speedMode == resolved
            }
            if confirmedAfterPoll { return }
            self.publishMethod(1031, params: ["mode": resolved])
            self.requestStatus()
        }
        lock.withLock { speedRetryTask = retry }
    }

    public func setLight(on: Bool) {
        let params: [String: Any] = ["power": on ? 1 : 0, "brightness": on ? 255 : 0]
        publishMethod(1029, params: params)
        lock.withLock { lightRetryTask?.cancel() }
        let retry = Task.detached(priority: .utility) { [weak self] in
            for _ in 0..<2 {
                try? await Task.sleep(for: .milliseconds(2500))
                guard let self, !Task.isCancelled else { return }
                let confirmed = self.lock.withLock { self.currentStatus.lightOn == on }
                if confirmed { return }
                self.publishMethod(1029, params: ["power": on ? 1 : 0, "brightness": on ? 255 : 0])
                self.requestStatus()
            }
        }
        lock.withLock { lightRetryTask = retry }
    }

    public func setCamera(enable: Bool) {
        lock.withLock { desiredCameraEnabled = enable }
        publishMethod(1042, params: ["enable": enable])
    }

    public func armAutoResume() {}

    public func resetForNewPrint(filename: String, totalLayers: Int, estimatedSeconds: Int?) {
        let updated: PrintStatus = lock.withLock {
            var next = currentStatus
            next.state = .printing
            next.filename = filename
            next.progress = 0
            next.currentLayer = 0
            next.totalLayer = max(1, totalLayers)
            next.elapsedSec = 0
            next.remainingSec = estimatedSeconds
            next.isLeveling = false
            next.live = true
            currentStatus = next
            return next
        }
        onStatus?(updated)
    }

    public func shutdown() {
        let tasks = lock.withLock { () -> [Task<Void, Never>?] in
            running = false
            let t = [reconnectTask, controlRetryTask, lightRetryTask, speedRetryTask]
            reconnectTask = nil
            controlRetryTask = nil
            lightRetryTask = nil
            speedRetryTask = nil
            return t
        }
        for t in tasks { t?.cancel() }
        stopTimersAndClient()
    }

    private func stopTimersAndClient() {
        let (hb, poll, c) = lock.withLock { () -> (Task<Void, Never>?, Task<Void, Never>?, MqttWireClient?) in
            mqttConnected = false
            let h = heartbeatTask
            let p = pollTask
            let cl = client
            heartbeatTask = nil
            pollTask = nil
            client = nil
            return (h, p, cl)
        }
        hb?.cancel()
        poll?.cancel()
        c?.disconnect()
    }

    private func requestStatus() {
        publishMethod(1002, params: [:])
    }

    private func requestCanvas() {
        publishMethod(2005, params: [:])
    }

    private func publishMethod(_ method: Int, params: [String: Any]) {
        let msg = Self.jsonString([
            "id": Int.random(in: 1000...9999),
            "method": method,
            "params": params,
        ])
        publishRawRequest(msg)
    }

    private func publishRawRequest(_ text: String) {
        let (c, cid, sn) = lock.withLock { (client, clientId, serial) }
        guard let c, !cid.isEmpty, !sn.isEmpty else { return }
        let topic = "elegoo/\(sn)/\(cid)/api_request"
        Task.detached(priority: .utility) {
            try? await c.publish(topic: topic, text: text)
        }
    }

    private func resendControl(method: Int, confirmed: @escaping @Sendable (PrintJobState) -> Bool) {
        lock.withLock { controlRetryTask?.cancel() }
        let task = Task.detached(priority: .utility) { [weak self] in
            for _ in 0..<2 {
                try? await Task.sleep(for: .seconds(6))
                guard let self, !Task.isCancelled else { return }
                let state = self.lock.withLock { self.currentStatus.state }
                if confirmed(state) { return }
                self.publishMethod(method, params: [:])
            }
        }
        lock.withLock { controlRetryTask = task }
    }

    private func updateOptimistic(_ transform: (inout PrintStatus) -> Void) {
        let updated: PrintStatus = lock.withLock {
            transform(&currentStatus)
            return currentStatus
        }
        onStatus?(updated)
    }

    private func handlePayload(_ text: String) {
        guard let data = text.data(using: .utf8),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        else { return }

        if let replyId = ModelBrowserHTTP.intValue(json["id"]),
           let box = lock.withLock({ pendingRpcReplies[replyId] })
        {
            box.set(json)
        }

        if let filament = LanStatusMerger.parseLanFilamentMessage(json: json),
           filament.present || !filament.trays.isEmpty
        {
            onFilament?(filament)
        }

        let method = ModelBrowserHTTP.intValue(json["method"]) ?? -1
        if method == 1002 || method == 6000 {
            if let result = json["result"] as? [String: Any] {
                let merged: PrintStatus = lock.withLock {
                    currentStatus = LanStatusMerger.mergeCC2Status(base: currentStatus, json: result)
                    return currentStatus
                }
                onStatus?(merged)
            }
        }
    }

    private static func jsonString(_ dict: [String: Any]) -> String {
        guard let data = try? JSONSerialization.data(withJSONObject: dict),
              let s = String(data: data, encoding: .utf8)
        else { return "{}" }
        return s
    }
}

// MARK: - Elegoo CC1 SDCP WebSocket Live Monitor (`LanPrintMonitorCC1.kt`)

public final class CC1LanMonitor: LanLiveMonitor, @unchecked Sendable {
    public static let wsPort: Int = 3030
    public static let cmdGetStatus = 0
    public static let cmdGetAttributes = 1
    public static let cmdGetCanvas = 324
    public static let cmdVideoStream = 386
    public static let cmdStartPrint = 128
    public static let cmdPause = 129
    public static let cmdStop = 130
    public static let cmdResume = 131
    public static let cmdChangeParams = 403
    public static let cmdSubscribe = 512

    private let ip: String
    private var mainboardId: String
    private let port: Int

    private let lock = NSLock()
    private var session: URLSession?
    private var wsTask: URLSessionWebSocketTask?
    private var readTask: Task<Void, Never>?
    private var pollTask: Task<Void, Never>?
    private var controlRetryTask: Task<Void, Never>?
    private var reconnectTask: Task<Void, Never>?
    private var reconnectAttempt: Int = 0
    private var running: Bool = false
    private var canvasSupported: Bool = false
    private var discoveredVideoURL: String? = nil
    private var autoResumeStart: Bool = false
    private var autoResumeEnd: Bool = false
    private var autoResumeDeadline: Date = .distantPast
    private var currentStatus: PrintStatus = PrintStatus(state: .connecting)

    public var onStatus: (@Sendable (PrintStatus) -> Void)?
    public var onFilament: (@Sendable (FilamentInfo) -> Void)?

    public var cameraNeedsArm: Bool { false }
    public var cameraWarmupMs: Int { 0 }
    public var cameraStreamURL: String {
        lock.withLock { discoveredVideoURL } ?? "http://\(ip):3031/video"
    }

    public init(ip: String, serial: String, wsPort: Int = CC1LanMonitor.wsPort) {
        self.ip = ip
        self.mainboardId = serial
        self.port = wsPort
    }

    public func armAutoResume() {
        lock.withLock {
            autoResumeStart = true
            autoResumeEnd = true
            autoResumeDeadline = Date().addingTimeInterval(60)
        }
    }

    public func resetForNewPrint(filename: String, totalLayers: Int, estimatedSeconds: Int?) {
        let updated: PrintStatus = lock.withLock {
            var next = currentStatus
            next.state = .printing
            next.filename = filename
            next.progress = 0
            next.currentLayer = 0
            next.totalLayer = max(1, totalLayers)
            next.elapsedSec = 0
            next.remainingSec = estimatedSeconds
            next.isLeveling = false
            next.live = true
            currentStatus = next
            return next
        }
        onStatus?(updated)
    }

    /// Back-off between reconnect attempts while the printer is unreachable (Android
    /// `LanPrintMonitorCC1.RECONNECT_BACKOFF_MS`): a printer that is off or asleep keeps being
    /// retried instead of the monitor giving up after a few tries.
    static let reconnectBackoffSeconds: [Double] = [2, 4, 8, 15, 30]

    /// Start monitoring. Returns whether the first connection opened; when it did not, the
    /// monitor stays running and keeps reconnecting on its own until [shutdown].
    public func start() async -> Bool {
        shutdown()
        guard !ip.isEmpty, URL(string: "ws://\(ip):\(port)/websocket") != nil else { return false }
        lock.withLock {
            running = true
            reconnectAttempt = 0
            currentStatus = PrintStatus(state: .connecting)
        }
        onStatus?(PrintStatus(state: .connecting))
        return await connect()
    }

    /// One connection attempt. On failure the socket is torn down (the monitor keeps running)
    /// and a reconnect is scheduled.
    private func connect() async -> Bool {
        guard let url = URL(string: "ws://\(ip):\(port)/websocket") else { return false }
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 8
        let sess = URLSession(configuration: config)
        let ws = sess.webSocketTask(with: url)

        let stillRunning: Bool = lock.withLock {
            guard running else { return false }
            session = sess
            wsTask = ws
            return true
        }
        guard stillRunning else {
            sess.invalidateAndCancel()
            return false
        }
        ws.resume()

        // Verify socket opens by sending initial subscribe + attributes commands.
        do {
            try await sendCmdAsync(Self.cmdSubscribe, data: ["TimePeriod": 1000])
            try await sendCmdAsync(Self.cmdGetAttributes, data: [:])
            try? await sendCmdAsync(Self.cmdVideoStream, data: ["Enable": 1])
        } catch {
            dropSocket(ws)
            return false
        }
        lock.withLock { reconnectAttempt = 0 }

        let reader = Task.detached(priority: .utility) { [weak self] in
            guard let self else { return }
            while !Task.isCancelled {
                guard let socket = self.lock.withLock({ self.wsTask }) else { break }
                do {
                    let message = try await socket.receive()
                    switch message {
                    case .string(let text):
                        self.handleFrame(text)
                    case .data(let data):
                        if let text = String(data: data, encoding: .utf8) {
                            self.handleFrame(text)
                        }
                    @unknown default:
                        break
                    }
                } catch {
                    self.dropSocket(socket)
                    break
                }
            }
        }

        let poller = Task.detached(priority: .utility) { [weak self] in
            var tick = 0
            while !Task.isCancelled {
                guard let self else { break }
                self.sendCmd(Self.cmdGetStatus, data: [:])
                if tick % 7 == 0, let ws = self.lock.withLock({ self.wsTask }) {
                    ws.sendPing { _ in }
                }
                let canCanvas = self.lock.withLock { self.canvasSupported }
                if canCanvas && tick % 10 == 0 {
                    self.sendCmd(Self.cmdGetCanvas, data: [:])
                }
                tick += 1
                try? await Task.sleep(for: .seconds(3))
            }
        }

        let keep: Bool = lock.withLock {
            guard running, wsTask === ws else { return false }
            readTask = reader
            pollTask = poller
            return true
        }
        if !keep {
            reader.cancel()
            poller.cancel()
            return false
        }
        return true
    }

    /// Tear down [socket] if it is still the current one, report the printer as not live, and
    /// schedule a reconnect while the monitor is running.
    private func dropSocket(_ socket: URLSessionWebSocketTask) {
        let dropped: (Task<Void, Never>?, Task<Void, Never>?, URLSession?)? = lock.withLock {
            guard wsTask === socket else { return nil }
            let r = readTask, p = pollTask, sess = session
            readTask = nil
            pollTask = nil
            wsTask = nil
            session = nil
            currentStatus.live = false
            return (r, p, sess)
        }
        guard let dropped else { return }
        dropped.0?.cancel()
        dropped.1?.cancel()
        socket.cancel(with: .goingAway, reason: nil)
        dropped.2?.invalidateAndCancel()
        if lock.withLock({ running }) {
            onStatus?(lock.withLock { currentStatus })
            scheduleReconnect()
        }
    }

    private func scheduleReconnect() {
        let task: Task<Void, Never>? = lock.withLock {
            guard running, reconnectTask == nil else { return nil }
            let backoffs = Self.reconnectBackoffSeconds
            let wait = backoffs[min(reconnectAttempt, backoffs.count - 1)]
            reconnectAttempt += 1
            let t = Task.detached(priority: .utility) { [weak self] in
                try? await Task.sleep(for: .seconds(wait))
                guard let self else { return }
                self.lock.withLock { self.reconnectTask = nil }
                guard !Task.isCancelled, self.lock.withLock({ self.running }) else { return }
                _ = await self.connect()
            }
            reconnectTask = t
            return t
        }
        _ = task
    }

    public func pausePrint() {
        updateOptimistic { $0.state = .pausing }
        sendCmd(Self.cmdPause, data: [:])
        resendControl(cmd: Self.cmdPause) { $0 == .paused }
    }

    public func resumePrint() {
        updateOptimistic { $0.state = .resuming }
        sendCmd(Self.cmdResume, data: [:])
        resendControl(cmd: Self.cmdResume) { $0 == .printing }
    }

    public func stopPrint() {
        updateOptimistic { $0.state = .stopping }
        sendCmd(Self.cmdStop, data: [:])
        resendControl(cmd: Self.cmdStop) { $0 == .stopped || $0 == .completed }
    }

    public func setTemperature(extruder: Int?, bed: Int?) {
        var params: [String: Any] = [:]
        if let extruder { params["TempTargetNozzle"] = max(0, extruder) }
        if let bed { params["TempTargetHotbed"] = max(0, bed) }
        guard !params.isEmpty else { return }
        sendCmd(Self.cmdChangeParams, data: params)
    }

    public func setFanSpeed(target: String, speed: Int) {
        let cc1Key: String
        switch target {
        case "fan": cc1Key = "ModelFan"
        case "aux_fan": cc1Key = "AuxiliaryFan"
        case "box_fan": cc1Key = "BoxFan"
        default: return
        }
        let pct = min(100, max(0, speed * 100 / 255))
        sendCmd(Self.cmdChangeParams, data: ["TargetFanSpeed": [cc1Key: pct]])
    }

    public func setPrintSpeed(mode: Int, percent: Int?) {
        let presets = [50, 100, 130, 160]
        let raw = percent ?? presets[min(3, max(0, mode))]
        let pct = min(160, max(50, raw))
        sendCmd(Self.cmdChangeParams, data: ["PrintSpeedPct": pct])
    }

    public func setLight(on: Bool) {
        sendCmd(Self.cmdChangeParams, data: ["LightStatus": ["SecondLight": on ? 1 : 0]])
    }

    public func setCamera(enable: Bool) {
        sendCmd(Self.cmdVideoStream, data: ["Enable": enable ? 1 : 0])
    }

    public func shutdown() {
        let (r, p, cr, ws, sess) = lock.withLock { () -> (Task<Void, Never>?, Task<Void, Never>?, Task<Void, Never>?, URLSessionWebSocketTask?, URLSession?) in
            running = false
            reconnectTask?.cancel()
            reconnectTask = nil
            autoResumeStart = false
            autoResumeEnd = false
            let rt = readTask
            let pt = pollTask
            let crt = controlRetryTask
            let w = wsTask
            let s = session
            readTask = nil
            pollTask = nil
            controlRetryTask = nil
            wsTask = nil
            session = nil
            return (rt, pt, crt, w, s)
        }
        r?.cancel()
        p?.cancel()
        cr?.cancel()
        ws?.cancel(with: .normalClosure, reason: nil)
        sess?.invalidateAndCancel()
    }

    private func handleFrame(_ text: String) {
        guard let data = text.data(using: .utf8),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        else { return }
        let topic = ModelBrowserHTTP.stringValue(json["Topic"]) ?? ""
        let payloadData = json["Data"] as? [String: Any]
        if let discoveredId = ModelBrowserHTTP.stringValue(json["MainboardID"])
            ?? ModelBrowserHTTP.stringValue(payloadData?["MainboardID"]),
           !discoveredId.isEmpty
        {
            lock.withLock {
                if mainboardId.isEmpty { mainboardId = discoveredId }
            }
        }

        if topic.contains("/attributes/") || json["Attributes"] != nil {
            let attrs = Self.extractAttributesObject(from: json)
            if let attrId = ModelBrowserHTTP.stringValue(attrs?["MainboardID"]), !attrId.isEmpty {
                lock.withLock {
                    if mainboardId.isEmpty { mainboardId = attrId }
                }
            }
            let fw = ModelBrowserHTTP.stringValue(attrs?["FirmwareVersion"]) ?? ""
            if Self.supportsCanvas(firmwareVersion: fw) {
                lock.withLock { canvasSupported = true }
                sendCmd(Self.cmdGetCanvas, data: [:])
            }
            return
        }
        if topic.contains("/response/") {
            if let payloadData {
                let cmd = ModelBrowserHTTP.intValue(payloadData["Cmd"])
                if cmd == Self.cmdGetCanvas, let info = LanStatusMerger.parseCC1CanvasPayload(data: payloadData) {
                    onFilament?(info)
                } else if cmd == Self.cmdVideoStream, let url = Self.parseVideoUrlResponse(data: payloadData, ip: ip) {
                    lock.withLock { discoveredVideoURL = url }
                }
            }
            return
        }
        guard (topic.contains("/status/") || json["Status"] != nil),
              let statusObj = Self.extractStatusObject(from: json)
        else { return }

        let (merged, shouldAutoResume): (PrintStatus, Bool) = lock.withLock {
            let next = LanStatusMerger.mergeCC1Status(base: currentStatus, status: statusObj)
            currentStatus = next
            var resume = false
            if next.state == .paused {
                if autoResumeStart && next.progress <= 1 && Date() < autoResumeDeadline {
                    autoResumeStart = false
                    autoResumeEnd = false
                    resume = true
                } else if autoResumeEnd && next.progress >= 99 {
                    autoResumeEnd = false
                    resume = true
                }
            }
            return (next, resume)
        }
        onStatus?(merged)
        if shouldAutoResume {
            sendCmd(Self.cmdResume, data: [:])
        }
    }

    /// Extracts the SDCP `Status` dictionary from either the real CC1 wire shape (top-level
    /// `{"Status": {...}, "Topic": "sdcp/status/..."}`) or the wrapped `{"Data": {"Status": {...}}}` form.
    public static func extractStatusObject(from json: [String: Any]) -> [String: Any]? {
        if let top = json["Status"] as? [String: Any] { return top }
        return (json["Data"] as? [String: Any])?["Status"] as? [String: Any]
    }

    /// Extracts the SDCP `Attributes` dictionary from either top-level `{"Attributes": {...}}`
    /// or wrapped `{"Data": {"Attributes": {...}}}`.
    public static func extractAttributesObject(from json: [String: Any]) -> [String: Any]? {
        if let top = json["Attributes"] as? [String: Any] { return top }
        return (json["Data"] as? [String: Any])?["Attributes"] as? [String: Any]
    }

    private func sendCmd(_ cmd: Int, data: [String: Any]) {
        let mbId = lock.withLock { mainboardId }
        let envelope = Self.buildSdcpEnvelope(mainboardId: mbId, cmd: cmd, data: data)
        Task.detached(priority: .utility) { [weak self] in
            try? await self?.sendRawEnvelopeAsync(envelope)
        }
    }

    private func sendCmdAsync(_ cmd: Int, data: [String: Any]) async throws {
        let mbId = lock.withLock { mainboardId }
        let envelope = Self.buildSdcpEnvelope(mainboardId: mbId, cmd: cmd, data: data)
        try await sendRawEnvelopeAsync(envelope)
    }

    private func sendRawEnvelopeAsync(_ envelope: String) async throws {
        guard let ws = lock.withLock({ wsTask }) else { return }
        try await ws.send(.string(envelope))
    }

    private func resendControl(cmd: Int, confirmed: @escaping @Sendable (PrintJobState) -> Bool) {
        lock.withLock { controlRetryTask?.cancel() }
        let task = Task.detached(priority: .utility) { [weak self] in
            for _ in 0..<2 {
                try? await Task.sleep(for: .seconds(6))
                guard let self, !Task.isCancelled else { return }
                let state = self.lock.withLock { self.currentStatus.state }
                if confirmed(state) { return }
                self.sendCmd(cmd, data: [:])
            }
        }
        lock.withLock { controlRetryTask = task }
    }

    private func updateOptimistic(_ transform: (inout PrintStatus) -> Void) {
        let updated: PrintStatus = lock.withLock {
            transform(&currentStatus)
            return currentStatus
        }
        onStatus?(updated)
    }

    public static func buildSdcpEnvelope(mainboardId: String, cmd: Int, data: [String: Any]) -> String {
        let reqId = String(UUID().uuidString.replacingOccurrences(of: "-", with: "").prefix(16))
        let msg: [String: Any] = [
            "Id": mainboardId,
            "Topic": "sdcp/request/\(mainboardId)",
            "Data": [
                "Cmd": cmd,
                "Data": data,
                "RequestID": reqId,
                "MainboardID": mainboardId,
                "TimeStamp": Int64(Date().timeIntervalSince1970 * 1000),
                "From": 1,
            ],
        ]
        guard let d = try? JSONSerialization.data(withJSONObject: msg),
              let s = String(data: d, encoding: .utf8)
        else { return "{}" }
        return s
    }

    /// Parses SDCP `Cmd 386` dynamic camera `VideoUrl`, falling back cleanly on relative/bare strings.
    public static func parseVideoUrlResponse(data: [String: Any], ip: String) -> String? {
        let inner = (data["Data"] as? [String: Any]) ?? data
        let raw = (inner["VideoUrl"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard !raw.isEmpty else { return nil }
        let lower = raw.lowercased()
        if lower.hasPrefix("http://") || lower.hasPrefix("https://") { return raw }
        if raw.hasPrefix("/") { return "http://\(ip):3031\(raw)" }
        if raw.hasPrefix(":") { return "http://\(ip)\(raw)" }
        return "http://\(raw)"
    }

    /// SDK gate (`elegoo-link`): Canvas/AMS Cmd 324 exists for firmware > 1.1.x.
    /// Never probe older firmware with unknown Cmd codes.
    public static func supportsCanvas(firmwareVersion: String) -> Bool {
        let parts = firmwareVersion.split(whereSeparator: { !$0.isNumber }).compactMap { Int($0) }
        guard parts.count >= 2 else { return false }
        return parts[0] > 1 || (parts[0] == 1 && parts[1] > 1)
    }

    /// One-shot SDCP WebSocket command (used for `CMD_START_PRINT` 128 after HTTP upload).
    public static func oneShotCommand(
        ip: String,
        mainboard: String,
        cmd: Int,
        data: [String: Any],
        port: Int = CC1LanMonitor.wsPort,
        timeoutSeconds: TimeInterval = 12
    ) async -> Bool {
        guard let url = URL(string: "ws://\(ip):\(port)/websocket") else { return false }
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 8
        let session = URLSession(configuration: config)
        let ws = session.webSocketTask(with: url)
        ws.resume()
        defer {
            ws.cancel(with: .normalClosure, reason: nil)
            session.invalidateAndCancel()
        }

        let envelope = buildSdcpEnvelope(mainboardId: mainboard, cmd: cmd, data: data)
        do {
            try await ws.send(.string(envelope))
            let deadline = Date().addingTimeInterval(timeoutSeconds)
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
                      let topic = ModelBrowserHTTP.stringValue(json["Topic"]),
                      topic.contains("/response/"),
                      let outer = json["Data"] as? [String: Any],
                      let inner = outer["Data"] as? [String: Any],
                      let ack = ModelBrowserHTTP.intValue(inner["Ack"])
                else { continue }
                return ack == 0
            }
        } catch {
            return false
        }
        return false
    }
}

final class LockedBox<T>: @unchecked Sendable {
    private let lock = NSLock()
    private var value: T
    init(_ value: T) { self.value = value }
    func get() -> T { lock.withLock { value } }
    func set(_ next: T) { lock.withLock { value = next } }
}
