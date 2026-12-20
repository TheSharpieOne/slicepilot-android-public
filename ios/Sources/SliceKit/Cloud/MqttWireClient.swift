//
//  MqttWireClient.swift
//
//  Zero-dependency native Swift MQTT wire codec + dual transport:
//  - MQTT 3.1.1 over raw TCP (`NWConnection`, port 1883) for Elegoo Centauri Carbon 2 LAN MQTT.
//  - MQTT 5.0 over WebSocket (`URLSessionWebSocketTask`, wss/ws with `Sec-WebSocket-Protocol: mqtt`)
//    for Elegoo Cloud MQTT live push.
//

import Foundation
import Network
import Security

public enum MqttProtocolVersion: UInt8, Sendable {
    case v311 = 4
    case v50 = 5
}

public enum MqttClientError: LocalizedError, Sendable {
    case invalidEndpoint(String)
    case connectionFailed(String)
    case authRejected(UInt8)
    case timedOut(String)
    case disconnected
    case protocolError(String)

    public var errorDescription: String? {
        switch self {
        case .invalidEndpoint(let s): "Invalid MQTT endpoint: \(s)"
        case .connectionFailed(let s): "MQTT connection failed: \(s)"
        case .authRejected(let code): "Not authorized (MQTT CONNACK code \(code))"
        case .timedOut(let op): "MQTT \(op) timed out"
        case .disconnected: "MQTT disconnected"
        case .protocolError(let s): "MQTT protocol error: \(s)"
        }
    }

    public var isAuthFailure: Bool {
        if case .authRejected = self { return true }
        return false
    }
}

public struct MqttIncomingMessage: Sendable {
    public let topic: String
    public let payload: Data

    public var text: String {
        String(data: payload, encoding: .utf8) ?? ""
    }
}

// MARK: - OASIS MQTT 3.1.1 / 5.0 Packet Codec

public enum MqttPacketCodec {
    public enum DecodedPacket: Sendable {
        case connack(sessionPresent: Bool, reasonCode: UInt8)
        case publish(topic: String, qos: UInt8, packetId: UInt16?, payload: Data)
        case puback(packetId: UInt16)
        case suback(packetId: UInt16, returnCodes: [UInt8])
        case pingresp
        case disconnect(reasonCode: UInt8)
        case other(type: UInt8)
    }

    public static func encodeConnect(
        version: MqttProtocolVersion,
        clientId: String,
        username: String?,
        password: String?,
        keepAlive: UInt16 = 30,
        cleanSession: Bool = true
    ) -> Data {
        var variable = Data()
        // Protocol Name "MQTT"
        appendUTF8("MQTT", to: &variable)
        // Protocol Level (4 = 3.1.1, 5 = 5.0)
        variable.append(version.rawValue)

        var flags: UInt8 = 0
        if cleanSession { flags |= 0x02 }
        if let u = username, !u.isEmpty { flags |= 0x80 }
        if let p = password, !p.isEmpty { flags |= 0x40 }
        variable.append(flags)

        variable.append(UInt8((keepAlive >> 8) & 0xFF))
        variable.append(UInt8(keepAlive & 0xFF))

        if version == .v50 {
            // CONNECT Properties length = 0
            variable.append(0x00)
        }

        // Payload: ClientId, optional Username, optional Password
        appendUTF8(clientId, to: &variable)
        if let u = username, !u.isEmpty {
            appendUTF8(u, to: &variable)
        }
        if let p = password, !p.isEmpty {
            appendBinary(Data(p.utf8), to: &variable)
        }

        return frame(typeAndFlags: 0x10, body: variable)
    }

    public static func encodeSubscribe(
        version: MqttProtocolVersion,
        packetId: UInt16,
        topics: [String],
        qos: UInt8 = 0
    ) -> Data {
        var body = Data()
        body.append(UInt8((packetId >> 8) & 0xFF))
        body.append(UInt8(packetId & 0xFF))
        if version == .v50 {
            // SUBSCRIBE Properties length = 0
            body.append(0x00)
        }
        for topic in topics {
            appendUTF8(topic, to: &body)
            body.append(qos & 0x03)
        }
        return frame(typeAndFlags: 0x82, body: body)
    }

    public static func encodePublish(
        version: MqttProtocolVersion,
        topic: String,
        payload: Data,
        qos: UInt8 = 0,
        packetId: UInt16? = nil,
        retain: Bool = false
    ) -> Data {
        var body = Data()
        appendUTF8(topic, to: &body)
        if qos > 0, let pid = packetId {
            body.append(UInt8((pid >> 8) & 0xFF))
            body.append(UInt8(pid & 0xFF))
        }
        if version == .v50 {
            // PUBLISH Properties length = 0
            body.append(0x00)
        }
        body.append(payload)
        let flags: UInt8 = 0x30 | ((qos & 0x03) << 1) | (retain ? 0x01 : 0x00)
        return frame(typeAndFlags: flags, body: body)
    }

    public static func encodePuback(version: MqttProtocolVersion, packetId: UInt16) -> Data {
        var body = Data()
        body.append(UInt8((packetId >> 8) & 0xFF))
        body.append(UInt8(packetId & 0xFF))
        if version == .v50 {
            // Reason code 0x00 (Success) + empty properties omitted per spec
            body.append(0x00)
        }
        return frame(typeAndFlags: 0x40, body: body)
    }

    public static func encodePingReq() -> Data {
        Data([0xC0, 0x00])
    }

    public static func encodeDisconnect() -> Data {
        Data([0xE0, 0x00])
    }

    /// Consumes at most one complete packet from the front of `buffer`.
    /// Returns `nil` if more bytes are needed.
    public static func decodeNext(from buffer: inout Data, version: MqttProtocolVersion) throws -> DecodedPacket? {
        guard buffer.count >= 2 else { return nil }
        let bytes = [UInt8](buffer)
        let headerByte = bytes[0]
        let packetType = headerByte >> 4
        let flags = headerByte & 0x0F

        // Decode Remaining Length (1..4 variable-byte integer).
        var multiplier = 1
        var remainingLen = 0
        var idx = 1
        var completeVarInt = false
        while idx < bytes.count && idx <= 4 {
            let encoded = bytes[idx]
            remainingLen += Int(encoded & 0x7F) * multiplier
            idx += 1
            if (encoded & 0x80) == 0 {
                completeVarInt = true
                break
            }
            multiplier *= 128
        }
        if !completeVarInt {
            if idx > 4 { throw MqttClientError.protocolError("Malformed MQTT remaining length") }
            return nil
        }

        let totalLen = idx + remainingLen
        guard bytes.count >= totalLen else { return nil }

        let body = Array(bytes[idx..<totalLen])
        buffer.removeFirst(totalLen)

        switch packetType {
        case 2: // CONNACK
            guard body.count >= 2 else { throw MqttClientError.protocolError("Short CONNACK") }
            let sessionPresent = (body[0] & 0x01) != 0
            let reasonCode = body[1]
            return .connack(sessionPresent: sessionPresent, reasonCode: reasonCode)

        case 3: // PUBLISH
            var pos = 0
            guard let topic = readUTF8(body, pos: &pos) else {
                throw MqttClientError.protocolError("Short PUBLISH topic")
            }
            let qos = (flags >> 1) & 0x03
            var pid: UInt16? = nil
            if qos > 0 {
                guard pos + 2 <= body.count else { throw MqttClientError.protocolError("Short PUBLISH packet ID") }
                pid = (UInt16(body[pos]) << 8) | UInt16(body[pos + 1])
                pos += 2
            }
            if version == .v50 {
                guard let propsLen = readVarInt(body, pos: &pos) else {
                    throw MqttClientError.protocolError("Short MQTT 5 PUBLISH properties")
                }
                guard pos + propsLen <= body.count else {
                    throw MqttClientError.protocolError("Truncated MQTT 5 PUBLISH properties")
                }
                pos += propsLen
            }
            let payload = pos <= body.count ? Data(body[pos...]) : Data()
            return .publish(topic: topic, qos: qos, packetId: pid, payload: payload)

        case 4: // PUBACK
            guard body.count >= 2 else { return .other(type: 4) }
            let pid = (UInt16(body[0]) << 8) | UInt16(body[1])
            return .puback(packetId: pid)

        case 9: // SUBACK
            guard body.count >= 2 else { throw MqttClientError.protocolError("Short SUBACK") }
            var pos = 0
            let pid = (UInt16(body[0]) << 8) | UInt16(body[1])
            pos = 2
            if version == .v50 {
                if let propsLen = readVarInt(body, pos: &pos), pos + propsLen <= body.count {
                    pos += propsLen
                }
            }
            let codes = pos < body.count ? Array(body[pos...]) : []
            return .suback(packetId: pid, returnCodes: codes)

        case 13: // PINGRESP
            return .pingresp

        case 14: // DISCONNECT
            let code = body.first ?? 0
            return .disconnect(reasonCode: code)

        default:
            return .other(type: packetType)
        }
    }

    private static func frame(typeAndFlags: UInt8, body: Data) -> Data {
        var out = Data()
        out.append(typeAndFlags)
        var x = body.count
        repeat {
            var encoded = UInt8(x & 0x7F)
            x >>= 7
            if x > 0 { encoded |= 0x80 }
            out.append(encoded)
        } while x > 0
        out.append(body)
        return out
    }

    private static func appendUTF8(_ string: String, to data: inout Data) {
        appendBinary(Data(string.utf8), to: &data)
    }

    private static func appendBinary(_ bytes: Data, to data: inout Data) {
        let len = UInt16(clamping: bytes.count)
        data.append(UInt8((len >> 8) & 0xFF))
        data.append(UInt8(len & 0xFF))
        data.append(bytes.prefix(Int(len)))
    }

    private static func readUTF8(_ body: [UInt8], pos: inout Int) -> String? {
        guard pos + 2 <= body.count else { return nil }
        let len = (Int(body[pos]) << 8) | Int(body[pos + 1])
        pos += 2
        guard pos + len <= body.count else { return nil }
        let str = String(decoding: body[pos..<(pos + len)], as: UTF8.self)
        pos += len
        return str
    }

    private static func readVarInt(_ body: [UInt8], pos: inout Int) -> Int? {
        var multiplier = 1
        var value = 0
        var count = 0
        while pos < body.count && count < 4 {
            let encoded = body[pos]
            pos += 1
            count += 1
            value += Int(encoded & 0x7F) * multiplier
            if (encoded & 0x80) == 0 {
                return value
            }
            multiplier *= 128
        }
        return nil
    }
}

// MARK: - Transport Abstraction

public enum MqttTransportEndpoint: Sendable {
    /// Raw TCP MQTT (used by Elegoo CC2 LAN on port 1883).
    case tcp(host: String, port: UInt16)
    /// TLSv1.2 MQTT accepting LAN self-signed certs (Bambu Lab :8883, Anycubic LAN :9883).
    case tls(host: String, port: UInt16)
    /// Same as `.tls`, presenting a client certificate (Anycubic LAN :9883 mutual TLS).
    case tlsClientIdentity(host: String, port: UInt16, identity: MqttClientIdentity)
    /// System-CA verified TLS MQTT (Bambu Lab Cloud `us.mqtt.bambulab.com:8883` / `cn.mqtt.bambulab.com:8883`).
    case tlsVerified(host: String, port: UInt16)
    /// WebSocket MQTT (`wss://` or `ws://`, used by Elegoo Cloud MQTT).
    case webSocket(url: URL)
}

/// A TLS client identity carried through the `Sendable` endpoint enum (SecIdentity is an immutable CF type).
public struct MqttClientIdentity: @unchecked Sendable {
    public let identity: SecIdentity
    public init(_ identity: SecIdentity) { self.identity = identity }
}

/// Async MQTT 3.1.1 / 5.0 client supporting raw TCP (`NWConnection`) and WebSocket (`URLSessionWebSocketTask`).
public final class MqttWireClient: @unchecked Sendable {
    public let version: MqttProtocolVersion
    private let endpoint: MqttTransportEndpoint
    private let clientId: String
    private let username: String?
    private let password: String?
    private let keepAlive: UInt16

    private let lock = NSLock()
    private var nwConnection: NWConnection?
    private var wsTask: URLSessionWebSocketTask?
    private var wsSession: URLSession?
    private var rxBuffer = Data()
    private var nextPacketId: UInt16 = 1
    private var closed = false
    private var readLoopTask: Task<Void, Never>?
    private var pingTask: Task<Void, Never>?

    private var connackContinuation: CheckedContinuation<UInt8, Error>?
    private var pendingSubacks: [UInt16: CheckedContinuation<[UInt8], Error>] = [:]

    public var onMessage: (@Sendable (MqttIncomingMessage) -> Void)?
    public var onDisconnect: (@Sendable (Error?) -> Void)?
    public private(set) var peerCommonName: String?

    public init(
        endpoint: MqttTransportEndpoint,
        version: MqttProtocolVersion,
        clientId: String,
        username: String? = nil,
        password: String? = nil,
        keepAlive: UInt16 = 30
    ) {
        self.endpoint = endpoint
        self.version = version
        self.clientId = clientId
        self.username = username
        self.password = password
        self.keepAlive = keepAlive
    }

    public func connect(timeoutSeconds: TimeInterval = 10) async throws {
        switch endpoint {
        case .tcp(let host, let port):
            try await openTCP(host: host, port: port, useTLS: false, verifyTLS: false, timeoutSeconds: timeoutSeconds)
        case .tls(let host, let port):
            try await openTCP(host: host, port: port, useTLS: true, verifyTLS: false, timeoutSeconds: timeoutSeconds)
        case .tlsClientIdentity(let host, let port, let identity):
            try await openTCP(host: host, port: port, useTLS: true, verifyTLS: false, clientIdentity: identity.identity, timeoutSeconds: timeoutSeconds)
        case .tlsVerified(let host, let port):
            try await openTCP(host: host, port: port, useTLS: true, verifyTLS: true, timeoutSeconds: timeoutSeconds)
        case .webSocket(let url):
            try openWebSocket(url: url)
        }

        startReadLoop()

        let connectPacket = MqttPacketCodec.encodeConnect(
            version: version,
            clientId: clientId,
            username: username,
            password: password,
            keepAlive: keepAlive,
            cleanSession: true
        )

        let connackCode: UInt8 = try await withTimeout(seconds: timeoutSeconds, operation: "CONNECT") { [self] in
            try await withCheckedThrowingContinuation { cont in
                lock.lock()
                connackContinuation = cont
                lock.unlock()
                Task { [weak self] in
                    do {
                        try await self?.sendRaw(connectPacket)
                    } catch {
                        self?.failPending(with: error)
                    }
                }
            }
        }

        guard connackCode == 0 else {
            disconnect()
            // MQTT 3.1.1: 4 = Bad User Name or Password, 5 = Not Authorized
            // MQTT 5.0: 0x86 = Bad User Name or Password, 0x87 = Not Authorized
            if connackCode == 4 || connackCode == 5 || connackCode == 0x86 || connackCode == 0x87 {
                throw MqttClientError.authRejected(connackCode)
            }
            throw MqttClientError.connectionFailed("CONNACK rejected (code \(connackCode))")
        }

        startKeepAlive()
    }

    public func subscribe(topics: [String], timeoutSeconds: TimeInterval = 8) async throws {
        guard !topics.isEmpty else { return }
        let pid = allocatePacketId()
        let packet = MqttPacketCodec.encodeSubscribe(version: version, packetId: pid, topics: topics, qos: 0)
        _ = try await withTimeout(seconds: timeoutSeconds, operation: "SUBSCRIBE") { [self] in
            try await withCheckedThrowingContinuation { (cont: CheckedContinuation<[UInt8], Error>) in
                lock.lock()
                pendingSubacks[pid] = cont
                lock.unlock()
                Task { [weak self] in
                    do {
                        try await self?.sendRaw(packet)
                    } catch {
                        self?.failSuback(packetId: pid, with: error)
                    }
                }
            }
        }
    }

    public func publish(topic: String, text: String) async throws {
        try await publish(topic: topic, payload: Data(text.utf8))
    }

    public func publish(topic: String, payload: Data) async throws {
        let packet = MqttPacketCodec.encodePublish(version: version, topic: topic, payload: payload, qos: 0)
        try await sendRaw(packet)
    }

    public func disconnect() {
        let (wasClosed, conn, ws, sess, rTask, pTask) = lock.withLock { () -> (Bool, NWConnection?, URLSessionWebSocketTask?, URLSession?, Task<Void, Never>?, Task<Void, Never>?) in
            let prev = closed
            closed = true
            let c = nwConnection
            let w = wsTask
            let s = wsSession
            let rt = readLoopTask
            let pt = pingTask
            nwConnection = nil
            wsTask = nil
            wsSession = nil
            readLoopTask = nil
            pingTask = nil
            return (prev, c, w, s, rt, pt)
        }
        if wasClosed { return }

        rTask?.cancel()
        pTask?.cancel()

        if let conn {
            let pkt = MqttPacketCodec.encodeDisconnect()
            conn.send(content: pkt, completion: .contentProcessed { _ in
                conn.cancel()
            })
        }
        if let ws {
            ws.cancel(with: .goingAway, reason: nil)
        }
        sess?.invalidateAndCancel()
        failPending(with: MqttClientError.disconnected)
    }

    // MARK: - Transport open & send

    private func openTCP(host: String, port: UInt16, useTLS: Bool = false, verifyTLS: Bool = false, clientIdentity: SecIdentity? = nil, timeoutSeconds: TimeInterval) async throws {
        guard !host.isEmpty, let nwPort = NWEndpoint.Port(rawValue: port) else {
            throw MqttClientError.invalidEndpoint("\(host):\(port)")
        }
        let nwHost = NWEndpoint.Host(host)
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        let params: NWParameters
        let cnBox = LockedBox<String?>(nil)
        if useTLS {
            let tls = NWProtocolTLS.Options()
            let so = tls.securityProtocolOptions
            sec_protocol_options_set_min_tls_protocol_version(so, .TLSv12)
            if let clientIdentity, let secIdentity = sec_identity_create(clientIdentity) {
                sec_protocol_options_set_local_identity(so, secIdentity)
            }
            if !verifyTLS {
                sec_protocol_options_set_max_tls_protocol_version(so, .TLSv12)
                sec_protocol_options_set_verify_block(so, { _, trust, done in
                    let secTrust = sec_trust_copy_ref(trust).takeRetainedValue()
                    if let chain = SecTrustCopyCertificateChain(secTrust) as? [SecCertificate],
                       let leaf = chain.first
                    {
                        var name: CFString?
                        if SecCertificateCopyCommonName(leaf, &name) == errSecSuccess, let n = name as String? {
                            cnBox.set(n)
                        }
                    }
                    done(true)
                }, DispatchQueue.global(qos: .userInitiated))
            }
            params = NWParameters(tls: tls, tcp: tcp)
        } else {
            params = NWParameters(tls: nil, tcp: tcp)
        }
        let conn = NWConnection(host: nwHost, port: nwPort, using: params)
        lock.withLock { nwConnection = conn }

        try await withTimeout(seconds: timeoutSeconds, operation: useTLS ? "TLS connect" : "TCP connect") { [self] in
            try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
                let once = OnceFlag()
                conn.stateUpdateHandler = { [weak owner = self] state in
                    switch state {
                    case .ready:
                        if let cn = cnBox.get() { owner?.peerCommonName = cn }
                        if once.trySet() { cont.resume() }
                    case .failed(let err):
                        if once.trySet() {
                            cont.resume(throwing: MqttClientError.connectionFailed(err.localizedDescription))
                        } else {
                            owner?.handleTransportDrop(err)
                        }
                    case .waiting(let err):
                        // Surface connection refused quickly rather than hanging until timeout.
                        let desc = err.localizedDescription.lowercased()
                        if desc.contains("refused") || desc.contains("unreachable") {
                            if once.trySet() {
                                cont.resume(throwing: MqttClientError.connectionFailed(err.localizedDescription))
                            }
                        }
                    case .cancelled:
                        if once.trySet() {
                            cont.resume(throwing: MqttClientError.disconnected)
                        }
                    default:
                        break
                    }
                }
                conn.start(queue: DispatchQueue(label: "slicepilot.mqtt.tcp.\(UUID().uuidString)"))
            }
        }
    }

    private func openWebSocket(url: URL) throws {
        var req = URLRequest(url: url, timeoutInterval: 15)
        req.setValue("mqtt", forHTTPHeaderField: "Sec-WebSocket-Protocol")
        let config = URLSessionConfiguration.ephemeral
        let session = URLSession(configuration: config)
        let task = session.webSocketTask(with: req)
        lock.withLock {
            wsSession = session
            wsTask = task
        }
        task.resume()
    }

    private func sendRaw(_ data: Data) async throws {
        let (isClosed, conn, ws) = lock.withLock { (closed, nwConnection, wsTask) }
        guard !isClosed else { throw MqttClientError.disconnected }

        if let conn {
            try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
                conn.send(content: data, completion: .contentProcessed { err in
                    if let err {
                        cont.resume(throwing: MqttClientError.connectionFailed(err.localizedDescription))
                    } else {
                        cont.resume()
                    }
                })
            }
        } else if let ws {
            try await ws.send(.data(data))
        } else {
            throw MqttClientError.disconnected
        }
    }

    // MARK: - Read Loop & Keepalive

    private func startReadLoop() {
        let task = Task.detached(priority: .utility) { [weak self] in
            guard let self else { return }
            do {
                while !Task.isCancelled {
                    let chunk = try await self.receiveChunk()
                    if chunk.isEmpty { break }
                    try await self.ingest(chunk)
                }
                self.handleTransportDrop(nil)
            } catch {
                self.handleTransportDrop(error)
            }
        }
        lock.withLock { readLoopTask = task }
    }

    private func receiveChunk() async throws -> Data {
        let (isClosed, conn, ws) = lock.withLock { (closed, nwConnection, wsTask) }
        guard !isClosed else { throw MqttClientError.disconnected }

        if let conn {
            return try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Data, Error>) in
                conn.receive(minimumIncompleteLength: 1, maximumLength: 65536) { content, _, isComplete, err in
                    if let err {
                        cont.resume(throwing: err)
                    } else if let content, !content.isEmpty {
                        cont.resume(returning: content)
                    } else if isComplete {
                        cont.resume(returning: Data())
                    } else {
                        cont.resume(returning: Data())
                    }
                }
            }
        } else if let ws {
            let msg = try await ws.receive()
            switch msg {
            case .data(let d): return d
            case .string(let s): return Data(s.utf8)
            @unknown default: return Data()
            }
        } else {
            throw MqttClientError.disconnected
        }
    }

    private func ingest(_ chunk: Data) async throws {
        var packets: [MqttPacketCodec.DecodedPacket] = []
        try lock.withLock {
            rxBuffer.append(chunk)
            while let pkt = try MqttPacketCodec.decodeNext(from: &rxBuffer, version: version) {
                packets.append(pkt)
            }
        }

        for pkt in packets {
            switch pkt {
            case .connack(_, let code):
                let cont = lock.withLock { () -> CheckedContinuation<UInt8, Error>? in
                    let c = connackContinuation
                    connackContinuation = nil
                    return c
                }
                cont?.resume(returning: code)

            case .suback(let pid, let codes):
                let cont = lock.withLock { pendingSubacks.removeValue(forKey: pid) }
                cont?.resume(returning: codes)

            case .publish(let topic, let qos, let pid, let payload):
                if qos == 1, let pid {
                    let ack = MqttPacketCodec.encodePuback(version: version, packetId: pid)
                    try? await sendRaw(ack)
                }
                let handler = onMessage
                handler?(MqttIncomingMessage(topic: topic, payload: payload))

            case .disconnect(let code):
                throw MqttClientError.connectionFailed("Broker sent DISCONNECT (code \(code))")

            case .pingresp, .puback, .other:
                break
            }
        }
    }

    private func startKeepAlive() {
        let interval = max(10, Int(keepAlive) / 2)
        let task = Task.detached(priority: .utility) { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(interval))
                guard let self, !Task.isCancelled else { break }
                let isClosed = self.lock.withLock { self.closed }
                if isClosed { break }
                try? await self.sendRaw(MqttPacketCodec.encodePingReq())
            }
        }
        lock.withLock { pingTask = task }
    }

    private func handleTransportDrop(_ error: Error?) {
        let shouldNotify = lock.withLock { () -> Bool in
            if closed { return false }
            closed = true
            pingTask?.cancel()
            pingTask = nil
            return true
        }
        failPending(with: error ?? MqttClientError.disconnected)
        if shouldNotify {
            onDisconnect?(error)
        }
    }

    private func allocatePacketId() -> UInt16 {
        lock.withLock {
            let id = nextPacketId
            nextPacketId = nextPacketId == UInt16.max ? 1 : nextPacketId + 1
            return id
        }
    }

    private func failPending(with error: Error) {
        let (connCont, subConts) = lock.withLock { () -> (CheckedContinuation<UInt8, Error>?, [CheckedContinuation<[UInt8], Error>]) in
            let c = connackContinuation
            connackContinuation = nil
            let s = Array(pendingSubacks.values)
            pendingSubacks.removeAll()
            return (c, s)
        }
        connCont?.resume(throwing: error)
        for s in subConts { s.resume(throwing: error) }
    }

    private func failSuback(packetId: UInt16, with error: Error) {
        let cont = lock.withLock { pendingSubacks.removeValue(forKey: packetId) }
        cont?.resume(throwing: error)
    }
}

private final class OnceFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var set = false
    func trySet() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        if set { return false }
        set = true
        return true
    }
}

private func withTimeout<T: Sendable>(
    seconds: TimeInterval,
    operation: String,
    work: @escaping @Sendable () async throws -> T
) async throws -> T {
    try await withCheckedThrowingContinuation { cont in
        let done = OnceFlag()
        let workTask = Task {
            do {
                let value = try await work()
                if done.trySet() { cont.resume(returning: value) }
            } catch {
                if done.trySet() { cont.resume(throwing: error) }
            }
        }
        Task {
            try? await Task.sleep(for: .milliseconds(max(100, Int(seconds * 1000))))
            if done.trySet() {
                workTask.cancel()
                cont.resume(throwing: MqttClientError.timedOut(operation))
            }
        }
    }
}
