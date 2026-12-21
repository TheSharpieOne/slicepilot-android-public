//
//  CloudRtmManager.swift
//
//  Swift port of `AgoraLifecycle.kt` and `CloudPrintManager.kt` RTM transport:
//  - Serializes Agora native create/destroy calls (`AgoraRtcEngineKit` and `AgoraRtmClientKit`)
//    onto one FIFO background queue so they never race on shared `aosl.framework`.
//  - Handles Elegoo Cloud RTM login, channel subscriptions (`userId` + `userId + serial`),
//    `publishRaw` (method 1054 camera start/heartbeat/stop), and `control` (pause 1021,
//    stop 1022, resume 1023, temperature 1028, light 1029, fan 1030).
//

import AgoraRtmKit
import Foundation

/// Explicit `@unchecked Sendable` wrapper for ObjC SDK handles (`AgoraRtmClientKit`,
/// `AgoraRtcEngineKit`, `UIView`) whose lifetimes are serialized across queues.
public struct AgoraSendableBox<T>: @unchecked Sendable {
    public let value: T
    public init(_ value: T) { self.value = value }
}

/// Serializes all Agora RTC & RTM native engine create/destroy calls onto one background queue
/// (`AgoraLifecycle.kt`), preventing races on shared `aosl.framework` MPQ state.
public enum AgoraLifecycle {
    public static let queue = DispatchQueue(
        label: "world.yemyat.slicepilot.agora-lifecycle",
        qos: .userInitiated
    )

    public static func run<T: Sendable>(_ work: @escaping @Sendable () throws -> T) async throws -> T {
        try await withCheckedThrowingContinuation { cont in
            queue.async {
                do {
                    cont.resume(returning: try work())
                } catch {
                    cont.resume(throwing: error)
                }
            }
        }
    }

    public static func post(_ work: @escaping @Sendable () -> Void) {
        queue.async {
            work()
        }
    }
}

public enum CloudRtmError: LocalizedError, Sendable {
    case message(String)

    public var errorDescription: String? {
        switch self {
        case .message(let text): return text
        }
    }
}

private final class ResumeOnce<Value: Sendable>: @unchecked Sendable {
    private let lock = NSLock()
    private var continuation: CheckedContinuation<Value, Never>?

    init(_ continuation: CheckedContinuation<Value, Never>) {
        self.continuation = continuation
    }

    func resume(_ value: Value) {
        let cont = lock.withLock { () -> CheckedContinuation<Value, Never>? in
            let current = continuation
            continuation = nil
            return current
        }
        cont?.resume(returning: value)
    }
}

private final class RtmDelegateProxy: NSObject, AgoraRtmClientDelegate, @unchecked Sendable {
    var onMessage: ((String) -> Void)?

    func rtmKit(_ rtmKit: AgoraRtmClientKit, didReceiveMessageEvent event: AgoraRtmMessageEvent) {
        if let text = event.message.stringData, !text.isEmpty {
            onMessage?(text)
        } else if let raw = event.message.rawData, let text = String(data: raw, encoding: .utf8), !text.isEmpty {
            onMessage?(text)
        }
    }
}

/// Manages Agora RTM v2 messaging for Elegoo Cloud printers (camera handshake + printer controls).
public final class CloudRtmManager: @unchecked Sendable {
    private let cloud: ElegooCloudClient
    private let stateLock = NSLock()

    // Serializes login/reconnect transitions so concurrent calls don't tear down RTM mid-login.
    private var loginInFlight: Task<Void, Error>?
    private var downloadWaiters: [String: ResumeOnce<Result<Void, CloudRtmError>>] = [:]
    private var downloadProgressHandler: (@Sendable (Int) -> Void)?

    private var client: AgoraRtmClientKit?
    private var currentRtmUser: String?
    private var currentRtmToken: String?
    private var subscribedChannels: Set<String> = []
    private var cachedCred: AgoraCredential?
    private var cachedCredAt: Date = .distantPast
    private var requestCounter: Int = 1000
    private var pendingReplies: [Int: ResumeOnce<Result<Void, CloudRtmError>>] = [:]

    private let delegateProxy = RtmDelegateProxy()
    private static let credTTL: TimeInterval = 5 * 60

    public init(cloud: ElegooCloudClient) {
        self.cloud = cloud
        delegateProxy.onMessage = { [weak self] content in
            self?.handleIncomingMessage(content)
        }
    }

    /// Pre-connects RTM with `cred` before starting Agora RTC so `publishRaw(action="start")`
    /// does not recreate RTM over shared `aosl.framework` while RTC is initializing.
    public func ensureConnected(cred: AgoraCredential) async {
        stateLock.withLock {
            cachedCred = cred
            cachedCredAt = Date()
        }
        do {
            try await ensureLoggedIn(cred: cred, forceReconnect: false)
        } catch {
            print("CloudRtm: pre-connect failed: \(error.localizedDescription)")
        }
    }

    /// Sends an FDM command envelope (`{id, method: 1054, params: payload}`) over RTM USER channel
    /// (`CloudPrintManager.kt:242 publishRaw`) — used for cloud camera `start`, `heartbeat`, `stop`.
    public func publishRaw(serial: String, payloadJSON: String) async -> Result<Void, CloudRtmError> {
        guard let payloadObj = try? JSONSerialization.jsonObject(with: Data(payloadJSON.utf8)) else {
            return .failure(.message("Invalid RTM payload JSON"))
        }
        for attempt in 0...1 {
            let forceRefresh = attempt > 0
            do {
                let cred = try await getCredential(forceRefresh: forceRefresh)
                try await ensureLoggedIn(cred: cred, forceReconnect: forceRefresh)
                guard let kit = currentClient() else {
                    throw CloudRtmError.message("RTM not connected")
                }
                let channel = cred.userId + serial
                await subscribeChannel(kit: kit, channel: channel)

                let reqId = nextRequestId()
                let envelope: [String: Any] = [
                    "id": reqId,
                    "method": 1054,
                    "params": payloadObj,
                ]
                let data = try JSONSerialization.data(withJSONObject: envelope)
                let text = String(data: data, encoding: .utf8) ?? "{}"
                let err = await publishUserText(kit: kit, channel: channel, message: text, timeoutSec: 10)
                if err == nil {
                    return .success(())
                }
                if attempt == 0 {
                    print("CloudRtm: publishRaw failed (\(err ?? "")), reconnecting RTM")
                    clearCachedCredential()
                    continue
                }
                return .failure(.message(err ?? "publish failed"))
            } catch {
                if attempt == 0 {
                    clearCachedCredential()
                    continue
                }
                return .failure(.message(error.localizedDescription))
            }
        }
        return .failure(.message("publish failed"))
    }

    /// Sends a cloud printer control command (pause 1021 / stop 1022 / resume 1023 /
    /// temperature 1028 / case light 1029 / fan 1030) and awaits the printer's RTM reply.
    public func control(
        serial: String,
        method: Int,
        paramsJSON: String = "{}",
        timeoutSec: Double = 15
    ) async -> Result<Void, CloudRtmError> {
        let paramsObj = (try? JSONSerialization.jsonObject(with: Data(paramsJSON.utf8))) ?? [:]
        for attempt in 0...1 {
            let forceRefresh = attempt > 0
            do {
                let cred = try await getCredential(forceRefresh: forceRefresh)
                try await ensureLoggedIn(cred: cred, forceReconnect: forceRefresh)
                guard let kit = currentClient() else {
                    throw CloudRtmError.message("RTM not connected")
                }
                let channel = cred.userId + serial
                await subscribeChannel(kit: kit, channel: channel)

                let res = await sendAndAwaitReply(
                    kit: kit,
                    channel: channel,
                    method: method,
                    params: paramsObj,
                    timeoutSec: timeoutSec
                )
                switch res {
                case .success:
                    return .success(())
                case .failure(let err):
                    let msg = err.localizedDescription
                    if attempt == 0 && Self.isTransportError(msg) {
                        print("CloudRtm: control(\(method)) transport error (\(msg)), reconnecting")
                        clearCachedCredential()
                        continue
                    }
                    return .failure(err)
                }
            } catch {
                clearCachedCredential()
                if attempt == 0 { continue }
                return .failure(.message(error.localizedDescription))
            }
        }
        return .failure(.message("control failed"))
    }

    public func release() {
        clearCachedCredential()
        AgoraLifecycle.post { [weak self] in
            guard let self else { return }
            let existing: AgoraRtmClientKit? = self.stateLock.withLock {
                let prev = self.client
                self.client = nil
                self.currentRtmUser = nil
                self.currentRtmToken = nil
                self.subscribedChannels.removeAll()
                return prev
            }
            guard let existing else { return }
            let sem = DispatchSemaphore(value: 0)
            existing.logout { _, _ in sem.signal() }
            _ = sem.wait(timeout: .now() + .seconds(2))
            _ = existing.destroy()
        }
    }

    /// Dispatches a real Elegoo Cloud print job via Agora RTM:
    /// `method: 1057` (push OSS download link) -> await `method: 6006` (download status == 1, up to 180s)
    /// -> `method: 1020` (start print with `bedlevel_force` and `slot_map`).
    /// Mirrors Android `CloudPrintManager.kt:114-198`.
    public func sendPrintJob(
        serial: String,
        filename: String,
        accessUrl: String,
        md5Hex: String,
        bedLeveling: Bool,
        slots: [PrintSlot],
        onStatus: (@Sendable (String) -> Void)? = nil
    ) async throws {
        onStatus?(String(localized: "Preparing printer download…"))
        let downloadParams: [String: Any] = [
            "filename": filename,
            "url": accessUrl,
            "md5": md5Hex,
            "taskID": serial,
        ]
        guard let dlData = try? JSONSerialization.data(withJSONObject: downloadParams),
              let dlJSON = String(data: dlData, encoding: .utf8)
        else {
            throw CloudRtmError.message("Failed to encode cloud download request.")
        }

        // Register 6006 waiter before sending 1057 so fast downloads never race.
        let dlResult: Result<Void, CloudRtmError> = await withCheckedContinuation { cont in
            let once = ResumeOnce<Result<Void, CloudRtmError>>(cont)
            stateLock.withLock {
                downloadWaiters[serial] = once
                downloadProgressHandler = { pct in
                    onStatus?(String(localized: "Printer downloading… \(pct)%"))
                }
            }

            Task { [weak self] in
                guard let self else {
                    once.resume(.failure(.message("Cloud RTM released.")))
                    return
                }
                let res = await self.control(serial: serial, method: 1057, paramsJSON: dlJSON, timeoutSec: 20)
                if case .failure(let err) = res {
                    self.stateLock.withLock {
                        self.downloadWaiters.removeValue(forKey: serial)
                        self.downloadProgressHandler = nil
                    }
                    once.resume(.failure(err))
                    return
                }
                onStatus?(String(localized: "Printer downloading G-code…"))
                try? await Task.sleep(for: .seconds(180))
                let stale = self.stateLock.withLock { self.downloadWaiters.removeValue(forKey: serial) }
                if stale != nil {
                    self.stateLock.withLock { self.downloadProgressHandler = nil }
                    once.resume(.failure(.message(String(localized: "Timed out waiting for printer to download G-code."))))
                }
            }
        }
        if case .failure(let err) = dlResult {
            throw err
        }

        onStatus?(String(localized: "Starting print…"))
        let slotArr: [[String: Any]] = slots.map { slot in
            [
                "t": slot.t,
                "canvas_id": slot.canvasId,
                "tray_id": slot.trayId,
            ]
        }
        let configObj: [String: Any] = [
            "delay_video": false,
            "printer_check": bedLeveling,
            "print_layout": "A",
            "bedlevel_force": bedLeveling,
            "slot_map": slotArr,
        ]
        let startParams: [String: Any] = [
            "storage_media": "local",
            "filename": filename,
            "config": configObj,
        ]
        guard let stData = try? JSONSerialization.data(withJSONObject: startParams),
              let stJSON = String(data: stData, encoding: .utf8)
        else {
            throw CloudRtmError.message("Failed to encode cloud start print request.")
        }
        let startRes = await control(serial: serial, method: 1020, paramsJSON: stJSON, timeoutSec: 20)
        if case .failure(let err) = startRes {
            throw err
        }
    }

    // MARK: - Internal helpers

    private func handleIncomingMessage(_ content: String) {
        guard let data = content.data(using: .utf8),
              let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        else { return }

        // Handle printer file-download progress / completion pushes (`method: 6006`).
        if ModelBrowserHTTP.intValue(json["method"]) == 6006,
           let params = (json["params"] as? [String: Any]) ?? (json["result"] as? [String: Any])
        {
            let status = ModelBrowserHTTP.intValue(params["status"]) ?? -1
            let progress = ModelBrowserHTTP.intValue(params["progress"])
                ?? ModelBrowserHTTP.intValue(params["percent"])
            let taskId = ModelBrowserHTTP.stringValue(params["taskID"])
                ?? ModelBrowserHTTP.stringValue(json["serial"])
            let progressCb = stateLock.withLock { downloadProgressHandler }
            if let progress, progress >= 0 {
                progressCb?(min(100, progress))
            }
            if status == 1 {
                let waiter: ResumeOnce<Result<Void, CloudRtmError>>? = stateLock.withLock {
                    downloadProgressHandler = nil
                    if let taskId, let w = downloadWaiters.removeValue(forKey: taskId) { return w }
                    if let firstKey = downloadWaiters.keys.first { return downloadWaiters.removeValue(forKey: firstKey) }
                    return nil
                }
                waiter?.resume(.success(()))
            } else if status == 2 || status == 3 {
                let msg = ModelBrowserHTTP.stringValue(params["error_msg"])
                    ?? String(localized: "Printer failed to download G-code (status \(status)).")
                let waiter: ResumeOnce<Result<Void, CloudRtmError>>? = stateLock.withLock {
                    downloadProgressHandler = nil
                    if let taskId, let w = downloadWaiters.removeValue(forKey: taskId) { return w }
                    if let firstKey = downloadWaiters.keys.first { return downloadWaiters.removeValue(forKey: firstKey) }
                    return nil
                }
                waiter?.resume(.failure(.message(msg)))
            }
            return
        }

        guard let id = ModelBrowserHTTP.intValue(json["id"]), id >= 0 else { return }

        let waiter = stateLock.withLock { pendingReplies.removeValue(forKey: id) }
        guard let waiter else { return }

        let result = json["result"] as? [String: Any]
        let code: Int
        if let result {
            if let ec = ModelBrowserHTTP.intValue(result["error_code"]) {
                code = ec
            } else if let c = ModelBrowserHTTP.intValue(result["code"]) {
                code = c
            } else {
                code = 0
            }
        } else {
            code = -1
        }
        if code == 0 {
            waiter.resume(.success(()))
        } else {
            let friendly: String? = {
                switch code {
                case 1003: return String(localized: "Printer rejected parameters (error 1003).")
                case 1009: return String(localized: "Printer is busy — wait for the current operation to finish.")
                case 1010: return String(localized: "Printer cannot accept that command in its current state.")
                default: return nil
                }
            }()
            let errMsg = friendly
                ?? ModelBrowserHTTP.stringValue(result?["error_msg"])
                ?? ModelBrowserHTTP.stringValue(json["message"])
                ?? String(localized: "printer error code \(code)")
            waiter.resume(.failure(.message(errMsg)))
        }
    }

    private func getCredential(forceRefresh: Bool) async throws -> AgoraCredential {
        let cached: AgoraCredential? = stateLock.withLock {
            if !forceRefresh, let c = cachedCred, Date().timeIntervalSince(cachedCredAt) < Self.credTTL {
                return c
            }
            return nil
        }
        if let cached { return cached }

        let cred = try await cloud.getAgoraCredential()
        stateLock.withLock {
            cachedCred = cred
            cachedCredAt = Date()
        }
        return cred
    }

    private func ensureLoggedIn(cred: AgoraCredential, forceReconnect: Bool) async throws {
        let appId = BuildSecrets.shared.agoraAppId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !appId.isEmpty else {
            throw CloudRtmError.message(String(localized: "Agora App ID is not configured in this build."))
        }

        // Atomically join an existing login transition or install a new one under `stateLock`
        // so concurrent callers never race to tear down/recreate AgoraRtmClientKit.
        while true {
            let (existingTask, createdTask): (Task<Void, Error>?, Task<Void, Error>?) = stateLock.withLock {
                if let pending = loginInFlight {
                    return (pending, nil)
                }
                let t = Task<Void, Error> { [self] in
                    let (existing, existingUser, existingToken) = self.stateLock.withLock {
                        (self.client, self.currentRtmUser, self.currentRtmToken)
                    }

                    if !forceReconnect, let existing, existingUser == cred.rtmUserId {
                        // Already logged in with this exact token — avoid redundant renewToken()
                        // or tearing down AgoraRtmClientKit while AgoraRtcEngineKit shares aosl.
                        if existingToken == cred.rtmToken {
                            return
                        }
                        let renewErr = await self.awaitRtmOp(timeoutSec: 10) { completion in
                            existing.renewToken(cred.rtmToken, completion: completion)
                        }
                        if renewErr == nil {
                            self.stateLock.withLock { self.currentRtmToken = cred.rtmToken }
                            return
                        }
                        print("CloudRtm: renewToken failed (\(renewErr ?? "")), re-logging in place")
                    }

                    // Same user: prefer in-place logout + login on the existing client so we never
                    // destroy AgoraRtmClientKit while RTC may be active on shared aosl.framework.
                    if let existing, existingUser == cred.rtmUserId {
                        _ = await self.awaitRtmOp(timeoutSec: 5) { completion in
                            existing.logout(completion)
                        }
                        self.stateLock.withLock {
                            self.subscribedChannels.removeAll()
                            self.currentRtmToken = nil
                        }
                        let reloginErr = await self.awaitRtmOp(timeoutSec: 15) { completion in
                            existing.login(cred.rtmToken, completion: completion)
                        }
                        if reloginErr == nil {
                            self.stateLock.withLock { self.currentRtmToken = cred.rtmToken }
                            await self.subscribeChannel(kit: existing, channel: cred.userId)
                            return
                        }
                        print("CloudRtm: in-place re-login failed (\(reloginErr ?? "")), recreating client")
                    } else if let existing {
                        _ = await self.awaitRtmOp(timeoutSec: 5) { completion in
                            existing.logout(completion)
                        }
                    }

                    let existingBox = AgoraSendableBox(existing)
                    let delegate = self.delegateProxy
                    let newKitBox: AgoraSendableBox<AgoraRtmClientKit> = try await AgoraLifecycle.run { [self] in
                        if let prev = existingBox.value {
                            _ = prev.destroy()
                        }
                        self.stateLock.withLock {
                            self.client = nil
                            self.currentRtmUser = nil
                            self.currentRtmToken = nil
                            self.subscribedChannels.removeAll()
                        }

                        let config = AgoraRtmClientConfig(appId: appId, userId: cred.rtmUserId)
                        let kit = try AgoraRtmClientKit(config, delegate: delegate)
                        return AgoraSendableBox(kit)
                    }
                    let newKit = newKitBox.value

                    let loginErr = await self.awaitRtmOp(timeoutSec: 15) { completion in
                        newKit.login(cred.rtmToken, completion: completion)
                    }
                    if let loginErr {
                        AgoraLifecycle.post { _ = newKitBox.value.destroy() }
                        throw CloudRtmError.message(String(localized: "RTM login failed: \(loginErr)"))
                    }

                    self.stateLock.withLock {
                        self.client = newKit
                        self.currentRtmUser = cred.rtmUserId
                        self.currentRtmToken = cred.rtmToken
                    }

                    await self.subscribeChannel(kit: newKit, channel: cred.userId)
                }
                loginInFlight = t
                return (nil, t)
            }

            if let existingTask {
                _ = try? await existingTask.value
                continue
            }
            if let createdTask {
                defer { stateLock.withLock { loginInFlight = nil } }
                try await createdTask.value
                return
            }
        }
    }

    private func subscribeChannel(kit: AgoraRtmClientKit, channel: String) async {
        let already = stateLock.withLock { subscribedChannels.contains(channel) }
        if already { return }

        let opts = AgoraRtmSubscribeOptions()
        opts.features = .message
        let err = await awaitRtmOp(timeoutSec: 10) { completion in
            kit.subscribe(channelName: channel, option: opts, completion: completion)
        }
        if let err {
            print("CloudRtm: subscribe \(channel) failed: \(err)")
        } else {
            stateLock.withLock {
                _ = subscribedChannels.insert(channel)
            }
        }
    }

    private func sendAndAwaitReply(
        kit: AgoraRtmClientKit,
        channel: String,
        method: Int,
        params: Any,
        timeoutSec: Double
    ) async -> Result<Void, CloudRtmError> {
        let reqId = nextRequestId()
        let envelope: [String: Any] = [
            "id": reqId,
            "method": method,
            "params": params,
        ]
        guard let data = try? JSONSerialization.data(withJSONObject: envelope),
              let text = String(data: data, encoding: .utf8)
        else {
            return .failure(.message("Failed to encode RTM command"))
        }

        return await withCheckedContinuation { cont in
            let box = ResumeOnce<Result<Void, CloudRtmError>>(cont)
            stateLock.withLock { pendingReplies[reqId] = box }

            DispatchQueue.global().asyncAfter(deadline: .now() + timeoutSec) { [weak self] in
                _ = self?.stateLock.withLock { self?.pendingReplies.removeValue(forKey: reqId) }
                box.resume(.failure(.message("printer response timed out")))
            }

            let opts = AgoraRtmPublishOptions()
            opts.customType = "PlainText"
            opts.channelType = .user
            kit.publish(channelName: channel, message: text, option: opts) { [weak self] _, errorInfo in
                if let err = Self.formatError(errorInfo) {
                    _ = self?.stateLock.withLock { self?.pendingReplies.removeValue(forKey: reqId) }
                    box.resume(.failure(.message(err)))
                }
            }
        }
    }

    private func publishUserText(
        kit: AgoraRtmClientKit,
        channel: String,
        message: String,
        timeoutSec: Double
    ) async -> String? {
        let opts = AgoraRtmPublishOptions()
        opts.customType = "PlainText"
        opts.channelType = .user
        return await awaitRtmOp(timeoutSec: timeoutSec) { completion in
            kit.publish(channelName: channel, message: message, option: opts, completion: completion)
        }
    }

    private func awaitRtmOp(
        timeoutSec: Double,
        _ invoke: @escaping (@escaping @Sendable (AgoraRtmCommonResponse?, AgoraRtmErrorInfo?) -> Void) -> Void
    ) async -> String? {
        await withCheckedContinuation { cont in
            let box = ResumeOnce<String?>(cont)
            DispatchQueue.global().asyncAfter(deadline: .now() + timeoutSec) {
                box.resume("timed out")
            }
            invoke { _, errorInfo in
                box.resume(Self.formatError(errorInfo))
            }
        }
    }

    private static func formatError(_ errorInfo: AgoraRtmErrorInfo?) -> String? {
        guard let errorInfo, errorInfo.errorCode != .ok else { return nil }
        let reason = errorInfo.reason.trimmingCharacters(in: .whitespacesAndNewlines)
        if reason.isEmpty {
            return "RTM error \(errorInfo.errorCode.rawValue)"
        }
        return "\(reason) (\(errorInfo.errorCode.rawValue))"
    }

    private func currentClient() -> AgoraRtmClientKit? {
        stateLock.withLock { client }
    }

    private func nextRequestId() -> Int {
        stateLock.withLock {
            requestCounter += 1
            return requestCounter
        }
    }

    private func clearCachedCredential() {
        stateLock.withLock {
            cachedCred = nil
            cachedCredAt = .distantPast
        }
    }

    private static func isTransportError(_ msg: String) -> Bool {
        let m = msg.lowercased()
        return m.contains("timed out")
            || m.contains("not connected")
            || m.contains("not logged in")
            || m.contains("token")
            || m.contains("publish")
            || m.contains("connection")
    }
}
