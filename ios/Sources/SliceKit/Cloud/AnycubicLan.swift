//
//  AnycubicLan.swift
//
//  Anycubic LAN Mode (Kobra X / Kobra S1 / Kobra 3 stock firmware), matched against what Anycubic
//  Slicer Next 2.0.0.7 itself does (strings of `AnycubicSlicerNext`, `libmach_mqtt.so`,
//  `libssdplib.so`) and the community clients verified on a Kobra X (kobracontrol, kobra-x-mcp,
//  kobra-lan-cli):
//
//  1. `GET http://<ip>:18910/info` -> `token` (32 chars), `ctrlInfoUrl`, `modelId`, `cn`, `ctrlType`.
//  2. `POST /ctrl?ts&nonce&sign&did`, `sign = md5(md5(token[0:16]) + ts + nonce)`, `did` random.
//  3. AES-128-CBC decrypt `data.info` (key `token[16:32]`, IV `data.token`) -> `broker`
//     (`mqtts://host:port`), `username`, `password`, `deviceId`, `modeId`, `devicecrt`, `devicepk`.
//  4. MQTT 3.1.1 over mutual TLS on the broker port (9883), client certificate = `devicecrt`/`devicepk`.
//     Topics: subscribe `anycubic/anycubicCloud/v1/printer/public/<modeId>/<deviceId>/#`,
//     publish `anycubic/anycubicCloud/v1/{slicer|web}/printer/<modeId>/<deviceId>/<type>`.
//  5. Upload: multipart POST to `info/report` `urls.fileUploadurl` (`http://<ip>:18910/gcode_upload?s=<token>`).
//  6. Camera: `info/report` `urls.rtspUrl` = HTTP-FLV `http://<ip>:18088/live/<token>`.
//  7. Discovery: SSDP `M-SEARCH` `ST: ac:3dprinter:fdm` (a Kobra X answers with an empty datagram),
//     plus a /24 sweep of `:18910/info` for networks where multicast does not get through.
//

import CommonCrypto
import CryptoKit
import Foundation
import Network

// MARK: - Handshake

public struct AnycubicLanCredentials: Sendable {
    public let host: String
    public let infoPort: Int
    public let mqttPort: UInt16
    public let username: String
    public let password: String
    /// Topic id: the decrypted `deviceId` (not `/info`'s `cn`).
    public let deviceId: String
    /// Topic model id: `/info` `modelId`, else the decrypted `modeId`.
    public let modelId: String
    /// Stable printer id for the app (`/info` `cn`, else `deviceId`).
    public let serial: String
    public let modelName: String
    public let deviceName: String
    public let deviceCertPEM: String?
    public let deviceKeyPEM: String?

    public var isKobraX: Bool {
        modelId == "20030" || modelName.localizedCaseInsensitiveContains("kobra x")
    }
}

public enum AnycubicLan {
    public static let infoPort = 18910
    public static let mqttPort: UInt16 = 9883
    static let topicBase = "anycubic/anycubicCloud/v1"

    static func md5Hex(_ s: String) -> String {
        md5Hex(Data(s.utf8))
    }

    static func md5Hex(_ data: Data) -> String {
        Insecure.MD5.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    public static func sign(token: String, ts: String, nonce: String) -> String {
        md5Hex(md5Hex(String(token.prefix(16))) + ts + nonce)
    }

    static func randomAlnum(_ n: Int) -> String {
        let chars = Array("ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789")
        return String((0..<n).map { _ in chars.randomElement()! })
    }

    public static func decryptCtrlInfo(base64: String, token: String, ivString: String) -> String? {
        guard token.count >= 32,
              let cipherData = Data(base64Encoded: base64, options: .ignoreUnknownCharacters)
        else { return nil }
        let keyBytes = Array(String(token.dropFirst(16).prefix(16)).utf8)
        let ivBytes = Array(String(ivString.prefix(16)).padding(toLength: 16, withPad: "0", startingAt: 0).utf8)
        guard keyBytes.count == 16, ivBytes.count == 16 else { return nil }
        var outBuf = [UInt8](repeating: 0, count: cipherData.count + kCCBlockSizeAES128)
        var outLen = 0
        let status = cipherData.withUnsafeBytes { inPtr in
            CCCrypt(
                CCOperation(kCCDecrypt), CCAlgorithm(kCCAlgorithmAES), CCOptions(kCCOptionPKCS7Padding),
                keyBytes, kCCKeySizeAES128, ivBytes,
                inPtr.baseAddress, cipherData.count, &outBuf, outBuf.count, &outLen
            )
        }
        guard status == kCCSuccess else { return nil }
        return String(bytes: outBuf.prefix(outLen), encoding: .utf8)
    }

    /// `mqtts://192.168.1.5:9883` -> 9883. Only the port is used: the broker is always the printer itself.
    public static func brokerPort(_ broker: String?) -> UInt16? {
        guard let broker, let comps = URLComponents(string: broker.trimmingCharacters(in: .whitespacesAndNewlines)),
              let port = comps.port, (1...65535).contains(port)
        else { return nil }
        return UInt16(port)
    }

    static func string(_ any: Any?) -> String? { ModelBrowserHTTP.stringValue(any) }

    /// `GET /info` alone: answers whether `host:port` is an Anycubic LAN Mode printer.
    static func fetchInfo(host: String, port: Int, timeout: TimeInterval = 6) async -> [String: Any]? {
        guard let url = URL(string: "http://\(host):\(port)/info"),
              let (data, resp) = try? await URLSession.shared.data(for: URLRequest(url: url, timeoutInterval: timeout)),
              let http = resp as? HTTPURLResponse, (200...299).contains(http.statusCode),
              let info = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let token = info["token"] as? String, token.count >= 32
        else { return nil }
        return info
    }

    public static func fetchCredentials(host: String, infoPort: Int = AnycubicLan.infoPort) async throws -> AnycubicLanCredentials {
        guard let info = await fetchInfo(host: host, port: infoPort) else {
            throw LanPrinterError.message(String(localized: "No Anycubic LAN Mode printer answered on \(host):\(infoPort). Turn on LAN Mode on the printer screen."))
        }
        let token = info["token"] as? String ?? ""

        // `/ctrl` is always asked of the address we reached; only the path of `ctrlInfoUrl` is used.
        var path = "/ctrl"
        if let raw = string(info["ctrlInfoUrl"]), let comps = URLComponents(string: raw), !comps.path.isEmpty {
            path = comps.path
        }
        let ts = "\(Int64(Date().timeIntervalSince1970 * 1000))"
        let nonce = randomAlnum(6).lowercased()
        let did = randomAlnum(32)
        let signValue = sign(token: token, ts: ts, nonce: nonce)
        guard let ctrlURL = URL(string: "http://\(host):\(infoPort)\(path)?ts=\(ts)&nonce=\(nonce)&sign=\(signValue)&did=\(did)") else {
            throw LanPrinterError.message(String(localized: "Invalid Anycubic control URL."))
        }
        var req = URLRequest(url: ctrlURL, timeoutInterval: 8)
        req.httpMethod = "POST"
        let ctrlData: Data
        do {
            let (d, resp) = try await URLSession.shared.data(for: req)
            guard let http = resp as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
                throw LanPrinterError.message(String(localized: "Anycubic LAN handshake refused (HTTP \((resp as? HTTPURLResponse)?.statusCode ?? 0))."))
            }
            ctrlData = d
        } catch let e as LanPrinterError {
            throw e
        } catch {
            throw LanPrinterError.message(String(localized: "Anycubic LAN handshake failed: \(error.localizedDescription)"))
        }
        guard let root = try? JSONSerialization.jsonObject(with: ctrlData) as? [String: Any] else {
            throw LanPrinterError.message(String(localized: "Anycubic LAN handshake answered with unreadable data."))
        }
        let code = ModelBrowserHTTP.intValue(root["code"]) ?? 200
        if code == 19002 {
            throw LanPrinterError.message(String(localized: "The printer has too many LAN clients connected. Turn LAN Mode off and on again on the printer screen, then retry."))
        }
        guard let dObj = root["data"] as? [String: Any],
              let enc = dObj["info"] as? String, let iv = dObj["token"] as? String,
              let plain = decryptCtrlInfo(base64: enc, token: token, ivString: iv),
              let dec = try? JSONSerialization.jsonObject(with: Data(plain.utf8)) as? [String: Any]
        else {
            let msg = string(root["msg"]) ?? string(root["message"]) ?? String(localized: "code \(code)")
            throw LanPrinterError.message(String(localized: "Anycubic LAN handshake was rejected (\(msg))."))
        }

        let deviceId = string(dec["deviceId"]) ?? string(dec["device_id"]) ?? string(info["deviceId"]) ?? string(info["cn"]) ?? ""
        let modelId = string(info["modelId"]) ?? string(dec["modeId"]) ?? string(dec["modelId"]) ?? ""
        guard !deviceId.isEmpty, !modelId.isEmpty else {
            throw LanPrinterError.message(String(localized: "Anycubic LAN handshake did not name the printer (deviceId/modelId missing)."))
        }
        let modelName = string(info["modelName"]) ?? string(dec["modelName"]) ?? "Anycubic Kobra"
        return AnycubicLanCredentials(
            host: host,
            infoPort: infoPort,
            mqttPort: brokerPort(string(dec["broker"])) ?? string(dec["mqtt_port"]).flatMap { UInt16($0) } ?? mqttPort,
            username: string(dec["username"]) ?? "",
            password: string(dec["password"]) ?? "",
            deviceId: deviceId,
            modelId: modelId,
            serial: string(info["cn"]) ?? deviceId,
            modelName: modelName,
            deviceName: string(info["deviceName"]) ?? modelName,
            deviceCertPEM: string(dec["devicecrt"]),
            deviceKeyPEM: string(dec["devicepk"])
        )
    }

    // MARK: MQTT

    static func subscribeTopic(_ cr: AnycubicLanCredentials) -> String {
        "\(topicBase)/printer/public/\(cr.modelId)/\(cr.deviceId)/#"
    }

    static func publishTopic(_ cr: AnycubicLanCredentials, channel: String, type: String) -> String {
        "\(topicBase)/\(channel)/printer/\(cr.modelId)/\(cr.deviceId)/\(type)"
    }

    static func envelope(type: String, action: String, data: Any?) -> Data {
        var obj: [String: Any] = [
            "type": type, "action": action,
            "timestamp": Int64(Date().timeIntervalSince1970 * 1000),
            "msgid": UUID().uuidString.lowercased(),
        ]
        obj["data"] = data ?? NSNull()
        return (try? JSONSerialization.data(withJSONObject: obj)) ?? Data()
    }

    /// Opens the MQTT/TLS session. Presents the printer-issued client certificate when the handshake
    /// carried one, retries a refused port a few times (the broker can lag the handshake), and only
    /// as a last resort tries without a client certificate (older firmware).
    static func connect(
        _ cr: AnycubicLanCredentials,
        onMessage: @escaping @Sendable (MqttIncomingMessage) -> Void,
        onDisconnect: (@Sendable (Error?) -> Void)? = nil
    ) async throws -> MqttWireClient {
        var identity: MqttClientIdentity?
        var identityError: String?
        if let crt = cr.deviceCertPEM, let key = cr.deviceKeyPEM {
            do {
                identity = MqttClientIdentity(try PemClientIdentity.make(certPEM: crt, keyPEM: key, label: "anycubic-\(cr.deviceId)"))
            } catch {
                identityError = error.localizedDescription
                NSLog("[AnycubicLan] client identity unavailable: \(error.localizedDescription)")
            }
        }
        let clientId = "slicepilot-\(randomAlnum(12).lowercased())"
        var attempts: [MqttClientIdentity?] = [identity, identity, identity]
        if identity != nil { attempts.append(nil) }
        var lastError: Error?
        for (i, id) in attempts.enumerated() {
            let endpoint: MqttTransportEndpoint = id.map { .tlsClientIdentity(host: cr.host, port: cr.mqttPort, identity: $0) }
                ?? .tls(host: cr.host, port: cr.mqttPort)
            let mqtt = MqttWireClient(endpoint: endpoint, version: .v311, clientId: clientId,
                                      username: cr.username, password: cr.password, keepAlive: 30)
            mqtt.onMessage = onMessage
            do {
                try await mqtt.connect(timeoutSeconds: 10)
                try await mqtt.subscribe(topics: [subscribeTopic(cr)], timeoutSeconds: 8)
                mqtt.onDisconnect = onDisconnect
                NSLog("[AnycubicLan] MQTT connected to \(cr.host):\(cr.mqttPort) (client cert: \(id != nil))")
                return mqtt
            } catch {
                mqtt.disconnect()
                lastError = error
                let desc = error.localizedDescription.lowercased()
                NSLog("[AnycubicLan] MQTT attempt \(i + 1) on \(cr.host):\(cr.mqttPort) failed: \(error.localizedDescription)")
                if let e = error as? MqttClientError, case .authRejected = e { break }
                if desc.contains("refused") && i < 2 { try? await Task.sleep(for: .milliseconds(1500)) }
            }
        }
        let desc = lastError?.localizedDescription ?? String(localized: "unknown error")
        if desc.lowercased().contains("refused") {
            throw LanPrinterError.message(
                String(localized: "The printer refused the LAN connection on port \(Int(cr.mqttPort)). Close Anycubic Slicer Next or other LAN apps, turn LAN Mode off and on again on the printer, then retry. (\(desc))")
            )
        }
        if let identityError {
            throw LanPrinterError.message(String(localized: "Anycubic LAN connection failed: \(desc) (client certificate: \(identityError))"))
        }
        throw LanPrinterError.message(String(localized: "Anycubic LAN connection failed: \(desc)"))
    }

    // MARK: Probe / discovery

    public static func probe(rawHost: String) async throws -> DiscoveredPrinter {
        let (host, explicitPort) = LanPrinterClient.parseHostAndPort(rawHost)
        guard !host.isEmpty else { throw LanPrinterError.message(String(localized: "Enter a printer IP address or hostname.")) }
        let port = explicitPort ?? infoPort
        let cr = try await fetchCredentials(host: host, infoPort: port)
        return DiscoveredPrinter(
            id: cr.serial.isEmpty ? "anycubic:\(host):\(port)" : cr.serial,
            ip: host, port: port, serial: cr.serial, model: cr.modelName, name: cr.deviceName,
            lanMode: true, needsAccessCode: false, lanProtocol: .anycubicLan
        )
    }

    static func discoveredPrinter(host: String, info: [String: Any]) -> DiscoveredPrinter? {
        if let ctrlType = string(info["ctrlType"]), ctrlType.lowercased() != "lan" { return nil }
        let serial = string(info["cn"]) ?? string(info["deviceId"]) ?? ""
        let model = string(info["modelName"]) ?? "Anycubic Kobra"
        return DiscoveredPrinter(
            id: serial.isEmpty ? "anycubic:\(host):\(infoPort)" : serial,
            ip: host, port: infoPort, serial: serial, model: model, name: string(info["deviceName"]) ?? model,
            lanMode: true, needsAccessCode: false, lanProtocol: .anycubicLan
        )
    }

    /// SSDP (as Anycubic Slicer Next) plus a `/24` sweep of `:18910/info`, merged by address.
    public static func discover(timeoutSeconds: TimeInterval = 2.5) async -> [DiscoveredPrinter] {
        async let ssdpHosts = ssdpCandidates(timeoutSeconds: timeoutSeconds)
        async let sweepHosts = sweepCandidates(timeoutSeconds: min(2.0, timeoutSeconds))
        let hosts = Set(await ssdpHosts).union(await sweepHosts)
        return await withTaskGroup(of: DiscoveredPrinter?.self) { group in
            for host in hosts {
                group.addTask {
                    guard let info = await fetchInfo(host: host, port: infoPort, timeout: 2.5) else { return nil }
                    return discoveredPrinter(host: host, info: info)
                }
            }
            var out: [String: DiscoveredPrinter] = [:]
            for await p in group { if let p { out[p.id] = p } }
            return Array(out.values)
        }
    }

    /// Senders that answer an `ac:3dprinter` M-SEARCH. A Kobra X (fw 2.0.2.8) answers with one empty
    /// datagram, so an empty reply, or a reply naming `ac:3dprinter` / `:18910/`, makes a candidate.
    static func ssdpCandidates(timeoutSeconds: TimeInterval) async -> [String] {
        await Task.detached(priority: .userInitiated) { () -> [String] in
            let fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)
            guard fd >= 0 else { return [] }
            defer { close(fd) }
            var tv = timeval(tv_sec: 0, tv_usec: 300_000)
            setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))
            var ttl: UInt8 = 2
            setsockopt(fd, IPPROTO_IP, IP_MULTICAST_TTL, &ttl, socklen_t(MemoryLayout<UInt8>.size))

            func send(_ st: String) {
                let msg = "M-SEARCH * HTTP/1.1\r\nHost: 239.255.255.250:1900\r\nST: \(st)\r\nMan: \"ssdp:discover\"\r\nMX: 2\r\n\r\n"
                var dst = sockaddr_in()
                dst.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
                dst.sin_family = sa_family_t(AF_INET)
                dst.sin_port = UInt16(1900).bigEndian
                inet_pton(AF_INET, "239.255.255.250", &dst.sin_addr)
                let bytes = Array(msg.utf8)
                _ = withUnsafePointer(to: &dst) { ptr in
                    ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                        sendto(fd, bytes, bytes.count, 0, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
                    }
                }
            }

            var found = Set<String>()
            var buf = [UInt8](repeating: 0, count: 2048)
            let deadline = Date().addingTimeInterval(timeoutSeconds)
            var sends = 0
            var lastSend = Date.distantPast
            while Date() < deadline {
                if sends < 3, Date().timeIntervalSince(lastSend) > 0.6 {
                    send("ac:3dprinter:fdm")
                    send("ac:3dprinter:")
                    sends += 1
                    lastSend = Date()
                }
                var sender = sockaddr_in()
                var senderLen = socklen_t(MemoryLayout<sockaddr_in>.size)
                let n = withUnsafeMutablePointer(to: &sender) { ptr in
                    ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { recvfrom(fd, &buf, buf.count, 0, $0, &senderLen) }
                }
                guard n >= 0 else { continue }
                let text = String(decoding: buf.prefix(n), as: UTF8.self)
                guard n == 0 || text.contains("ac:3dprinter") || text.contains(":18910/") else { continue }
                var addr = sender.sin_addr
                var ipBuf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
                inet_ntop(AF_INET, &addr, &ipBuf, socklen_t(INET_ADDRSTRLEN))
                let ip = String(decoding: ipBuf.prefix(while: { $0 != 0 }).map { UInt8(bitPattern: $0) }, as: UTF8.self)
                if !ip.isEmpty, found.count < 16 { found.insert(ip) }
            }
            return Array(found)
        }.value
    }

    /// Hosts of this device's own /24 (Wi-Fi/Ethernet IPv4 only) with port 18910 open.
    static func sweepCandidates(timeoutSeconds: TimeInterval) async -> [String] {
        let hosts = localSubnetHosts()
        guard !hosts.isEmpty else { return [] }
        return await withTaskGroup(of: String?.self) { group in
            for host in hosts {
                group.addTask { await tcpPortOpen(host: host, port: UInt16(infoPort), timeout: timeoutSeconds) ? host : nil }
            }
            var out: [String] = []
            for await h in group { if let h { out.append(h) } }
            return out
        }
    }

    static func localSubnetHosts() -> [String] {
        var ifaddrPtr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddrPtr) == 0, let first = ifaddrPtr else { return [] }
        defer { freeifaddrs(ifaddrPtr) }
        var hosts: [String] = []
        var seen = Set<UInt32>()
        for ptr in sequence(first: first, next: { $0.pointee.ifa_next }) {
            let ifa = ptr.pointee
            guard let addr = ifa.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET),
                  ifa.ifa_flags & UInt32(IFF_UP) != 0, ifa.ifa_flags & UInt32(IFF_LOOPBACK) == 0
            else { continue }
            let name = String(cString: ifa.ifa_name)
            guard name.hasPrefix("en") || name.hasPrefix("eth") || name.hasPrefix("wlan") else { continue }
            let ip = addr.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { UInt32(bigEndian: $0.pointee.sin_addr.s_addr) }
            // Private ranges only.
            let a = ip >> 24, b = (ip >> 16) & 0xFF
            guard a == 10 || (a == 172 && (16...31).contains(b)) || (a == 192 && b == 168) else { continue }
            let net = ip & 0xFFFF_FF00
            guard seen.insert(net).inserted else { continue }
            for h in UInt32(1)...254 where net | h != ip {
                let v = net | h
                hosts.append("\(v >> 24).\((v >> 16) & 0xFF).\((v >> 8) & 0xFF).\(v & 0xFF)")
            }
        }
        return hosts
    }

    static func tcpPortOpen(host: String, port: UInt16, timeout: TimeInterval) async -> Bool {
        guard let nwPort = NWEndpoint.Port(rawValue: port) else { return false }
        let conn = NWConnection(host: NWEndpoint.Host(host), port: nwPort, using: .tcp)
        let result = LockedBox<Bool?>(nil)
        return await withCheckedContinuation { cont in
            let finish: @Sendable (Bool) -> Void = { ok in
                if result.get() != nil { return }
                result.set(ok)
                conn.cancel()
                cont.resume(returning: ok)
            }
            let q = DispatchQueue(label: "slicepilot.anycubic.sweep")
            conn.stateUpdateHandler = { state in
                q.async {
                    switch state {
                    case .ready: finish(true)
                    case .failed, .cancelled: finish(false)
                    case .waiting: finish(false)
                    default: break
                    }
                }
            }
            conn.start(queue: q)
            q.asyncAfter(deadline: .now() + timeout) { finish(false) }
        }
    }

    // MARK: Status

    public static func parseAceFilament(_ data: [String: Any]) -> FilamentInfo? {
        guard let boxes = data["multi_color_box"] as? [[String: Any]] else { return nil }
        var trays: [LoadedTray] = []
        for (b, box) in boxes.enumerated() {
            let boxId = ModelBrowserHTTP.intValue(box["id"]) ?? b
            for (i, slot) in ((box["slots"] as? [[String: Any]]) ?? []).enumerated() {
                let status = ModelBrowserHTTP.intValue(slot["status"]) ?? ModelBrowserHTTP.intValue(slot["slot_status"])
                if status == 4 { continue } // 4 = empty
                let type = string(slot["type"]) ?? string(slot["material_name"]) ?? "PLA"
                var colorHex: String? = nil
                if let c = slot["color"] as? [NSNumber], c.count >= 3 {
                    colorHex = String(format: "#%02X%02X%02X", min(255, max(0, c[0].intValue)), min(255, max(0, c[1].intValue)), min(255, max(0, c[2].intValue)))
                }
                trays.append(LoadedTray(trayId: ModelBrowserHTTP.intValue(slot["index"]) ?? i, name: type, type: type, colorHex: colorHex, canvasId: boxId))
            }
        }
        guard let first = trays.first else { return nil }
        return FilamentInfo(present: true, name: first.name, colorHex: first.colorHex, trays: trays)
    }

    static let preparingStates: Set<String> = [
        "checking", "preheating", "heating", "hotbed_heating", "nozzle_heating", "leveling", "auto_leveling",
        "ace_filament_unfeeding", "ace_filament_feeding", "nozzle_purging", "nozzle_wiping", "nozzle_cooling",
        "z_offset_calibrating", "frequency_sweeping", "flow_calibrating", "init", "downloading",
    ]

    public static func mergeStatus(base: PrintStatus, msgType: String, data: [String: Any], code: Int? = nil) -> PrintStatus {
        var s = base
        let project = data["project"] as? [String: Any]
        let proj = project ?? data
        let raw = (string(proj["state"]) ?? string(data["state"]) ?? "").lowercased()
        switch raw {
        case "printing", "resumed": s.state = .printing
        case "resuming": s.state = .resuming
        case "pausing": s.state = .pausing
        case "pause", "paused": s.state = .paused
        case "finished", "completed", "complete": s.state = .completed
        case "stoped", "stopped", "cancelled", "canceled":
            s.state = (code == nil || code == 0 || code == 200) ? .stopped : .error
        case "stoping", "stopping": s.state = .stopping
        case "failed", "error": if msgType == "print" { s.state = .error }
        case "free", "idle": s.state = .idle
        case "busy": s.state = project != nil ? .printing : (s.state == .connecting ? .idle : s.state)
        default:
            if preparingStates.contains(raw) { s.state = .printing }
        }
        if s.state == .connecting, msgType == "info" { s.state = .idle }
        s.isLeveling = raw == "leveling" || raw == "auto_leveling"
        let preparing = preparingStates.contains(raw)
        if let fn = string(proj["filename"]) { s.filename = (fn as NSString).lastPathComponent }
        if !preparing {
            if let p = ModelBrowserHTTP.intValue(proj["progress"]) { s.progress = min(100, max(0, p)) }
            if let l = ModelBrowserHTTP.intValue(proj["curr_layer"]) { s.currentLayer = max(0, l) }
            if let tl = ModelBrowserHTTP.intValue(proj["total_layers"]) { s.totalLayer = max(0, tl) }
            if let pt = ModelBrowserHTTP.intValue(proj["print_time"]) { s.elapsedSec = max(0, pt * 60) }
            if let rem = ModelBrowserHTTP.intValue(proj["remain_time"]) { s.remainingSec = max(0, rem * 60) }
        }
        let temp = (data["temp"] as? [String: Any]) ?? (msgType == "tempature" ? data : [:])
        if let v = (temp["curr_nozzle_temp"] as? NSNumber)?.floatValue { s.nozzleTemp = v }
        if let v = (temp["target_nozzle_temp"] as? NSNumber)?.floatValue { s.nozzleTarget = v }
        if let v = (temp["curr_hotbed_temp"] as? NSNumber)?.floatValue { s.bedTemp = v }
        if let v = (temp["target_hotbed_temp"] as? NSNumber)?.floatValue { s.bedTarget = v }
        if let v = (temp["curr_chamber_temp"] as? NSNumber)?.floatValue, v > 0 { s.chamberTemp = v }
        let settings = (data["settings"] as? [String: Any]) ?? (proj["settings"] as? [String: Any]) ?? [:]
        if let f = ModelBrowserHTTP.intValue(data["fan_speed_pct"] ?? settings["fan_speed_pct"]) { s.partFanSpeed = min(255, max(0, f * 255 / 100)) }
        if let f = ModelBrowserHTTP.intValue(data["aux_fan_speed_pct"] ?? settings["aux_fan_speed_pct"]) { s.auxFanSpeed = min(255, max(0, f * 255 / 100)) }
        if let f = ModelBrowserHTTP.intValue(data["box_fan_level"] ?? settings["box_fan_level"]) { s.boxFanSpeed = min(255, max(0, f * 255 / 100)) }
        if msgType == "light" {
            if let list = data["lights"] as? [[String: Any]], let l = list.first {
                s.lightOn = ModelBrowserHTTP.intValue(l["status"]) == 1
            } else if data["status"] != nil {
                s.lightOn = ModelBrowserHTTP.intValue(data["status"]) == 1
            }
        }
        if let sm = ModelBrowserHTTP.intValue(settings["print_speed_mode"] ?? data["print_speed_mode"]), sm > 0 {
            s.speedMode = min(2, max(0, sm - 1))
            s.reportedSpeedPercent = sm == 1 ? 50 : (sm == 3 ? 150 : 100)
            s.speedModeReported = true
        }
        if s.state == .idle { s.progress = 0; s.elapsedSec = 0; s.remainingSec = nil }
        s.live = true
        return s
    }

    // MARK: Upload + print

    /// `ams_index` per KX-Bridge / Kobralink: with the head hub (box -1) present, ACE slots start at 4.
    static func amsIndex(canvasId: Int, trayId: Int, hubPresent: Bool) -> Int {
        if canvasId < 0 { return trayId }
        return (hubPresent ? 4 : 0) + canvasId * 4 + trayId
    }

    struct PrintStartReply: Sendable {
        let state: String
        let code: Int
    }

    /// Picks the upload address and `print/start` answers out of any report.
    static func notePrintJobMessage(_ j: [String: Any], uploadURL: LockedBox<String?>, printReply: LockedBox<PrintStartReply?>) {
        let data = (j["data"] as? [String: Any]) ?? [:]
        if let u = (data["urls"] as? [String: Any])?["fileUploadurl"] as? String, !u.isEmpty { uploadURL.set(u) }
        if (j["type"] as? String) == "print", (j["action"] as? String) == "start" {
            let code = ModelBrowserHTTP.intValue(j["code"]) ?? 200
            let state = (string(j["state"]) ?? string(data["state"]) ?? "").lowercased()
            if !state.isEmpty || (code != 0 && code != 200) { printReply.set(PrintStartReply(state: state, code: code)) }
        }
    }

    /// One-off session: handshake, MQTT, upload, start. Used when no live monitor is connected.
    public static func uploadAndPrint(
        printer: ConnectedPrinter, gcodeURL: URL, slots: [PrintSlot], bedLeveling: Bool,
        onStatus: (@Sendable (String) -> Void)? = nil
    ) async throws {
        guard let ip = printer.ip, !ip.isEmpty else { throw LanPrinterError.message(String(localized: "Missing Anycubic IP.")) }
        let port = (printer.port == 80 || printer.port <= 0) ? infoPort : printer.port
        let cr = try await fetchCredentials(host: ip, infoPort: port)
        let uploadURL = LockedBox<String?>(nil)
        let printReply = LockedBox<PrintStartReply?>(nil)
        let mqtt = try await connect(cr, onMessage: { msg in
            guard let d = msg.text.data(using: .utf8),
                  let j = try? JSONSerialization.jsonObject(with: d) as? [String: Any]
            else { return }
            notePrintJobMessage(j, uploadURL: uploadURL, printReply: printReply)
        })
        defer { mqtt.disconnect() }
        try await runPrint(cr: cr, mqtt: mqtt, uploadURL: uploadURL, printReply: printReply,
                           gcodeURL: gcodeURL, slots: slots, bedLeveling: bedLeveling, onStatus: onStatus)
    }

    static func runPrint(
        cr: AnycubicLanCredentials, mqtt: MqttWireClient,
        uploadURL: LockedBox<String?>, printReply: LockedBox<PrintStartReply?>,
        gcodeURL: URL, slots: [PrintSlot], bedLeveling: Bool,
        onStatus: (@Sendable (String) -> Void)?
    ) async throws {
        let fileData = try Data(contentsOf: gcodeURL)
        guard !fileData.isEmpty else { throw LanPrinterError.message(String(localized: "Sliced G-code file is empty.")) }
        let infoTopic = publishTopic(cr, channel: "slicer", type: "info")
        if uploadURL.get() == nil {
            try await mqtt.publish(topic: infoTopic, payload: envelope(type: "info", action: "query", data: nil))
        }
        let deadline = Date().addingTimeInterval(10)
        var nextQuery = Date().addingTimeInterval(3)
        while Date() < deadline && uploadURL.get() == nil {
            try? await Task.sleep(for: .milliseconds(200))
            if Date() > nextQuery {
                nextQuery = Date().addingTimeInterval(3)
                try? await mqtt.publish(topic: infoTopic, payload: envelope(type: "info", action: "query", data: nil))
            }
        }
        guard let rawUp = uploadURL.get(), var comps = URLComponents(string: rawUp) else {
            throw LanPrinterError.message(String(localized: "The Anycubic printer did not send its upload address. Make sure it is idle and in LAN Mode, then retry."))
        }
        comps.scheme = "http"
        comps.host = cr.host
        guard let target = comps.url else { throw LanPrinterError.message(String(localized: "Invalid Anycubic upload URL.")) }

        onStatus?(String(localized: "Uploading G-code to Anycubic LAN…"))
        let fname = gcodeURL.lastPathComponent.replacingOccurrences(of: " ", with: "_")
        let boundary = "----SlicePilot\(randomAlnum(16))"
        var body = Data()
        body.append(Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"filename\"\r\n\r\n\(fname)\r\n".utf8))
        body.append(Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"gcode\"; filename=\"\(fname)\"\r\nContent-Type: application/octet-stream\r\n\r\n".utf8))
        body.append(fileData)
        body.append(Data("\r\n--\(boundary)--\r\n".utf8))
        var req = URLRequest(url: target, timeoutInterval: 300)
        req.httpMethod = "POST"
        req.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        req.setValue("\(fileData.count)", forHTTPHeaderField: "X-File-Length")
        req.setValue("AnycubicSlicerNext/2.0.0.7", forHTTPHeaderField: "User-Agent")
        let (rData, rResp) = try await URLSession.shared.upload(for: req, from: body)
        let httpCode = (rResp as? HTTPURLResponse)?.statusCode ?? 0
        let j = try? JSONSerialization.jsonObject(with: rData) as? [String: Any]
        let jCode = ModelBrowserHTTP.intValue(j?["code"]) ?? httpCode
        guard (200...299).contains(httpCode), jCode == 0 || jCode == 200 else {
            let msg = string(j?["message"]) ?? string(j?["msg"]) ?? ""
            throw LanPrinterError.message(String(localized: "Anycubic upload failed (HTTP \(httpCode), code \(jCode))\(msg.isEmpty ? "" : ": \(msg)")."))
        }

        onStatus?(String(localized: "Starting print…"))
        let hubPresent = slots.contains { $0.canvasId < 0 }
        let amsMap: [[String: Any]] = slots.map { s -> [String: Any] in
            let col = cr.isKobraX ? [255, 255, 255, 255] : [255, 255, 255]
            return ["paint_index": s.t, "ams_index": amsIndex(canvasId: s.canvasId, trayId: s.trayId, hubPresent: hubPresent),
                    "paint_color": col, "ams_color": col, "material_type": "PLA"]
        }
        let startData: [String: Any] = [
            "taskid": "-1", "url": "", "filename": fname, "md5": md5Hex(fileData), "filepath": "/",
            "filetype": 1, "project_type": 1, "filesize": fileData.count,
            "ams_settings": ["use_ams": !amsMap.isEmpty, "ams_box_mapping": amsMap] as [String: Any],
            "task_settings": [
                "auto_leveling": bedLeveling ? 1 : 0, "vibration_compensation": 0, "flow_calibration": 0,
                "dry_mode": 0,
                "ai_settings": ["status": 0, "count": 0, "type": 1] as [String: Any],
                "timelapse": ["status": 0, "count": 0, "type": 64] as [String: Any],
                "drying_settings": ["status": 0, "target_temp": 0, "duration": 0, "remain_time": 0] as [String: Any],
                "model_objects_skip_parts": [Any](),
            ] as [String: Any],
        ]
        printReply.set(nil)
        try await mqtt.publish(topic: publishTopic(cr, channel: "slicer", type: "print"),
                               payload: envelope(type: "print", action: "start", data: startData))
        // The printer refuses a bad start within a second or two (e.g. code 10111); wait briefly for it.
        let replyDeadline = Date().addingTimeInterval(5)
        while Date() < replyDeadline {
            if let r = printReply.get() {
                if r.state == "failed" || (r.code != 0 && r.code != 200) {
                    throw LanPrinterError.message(String(localized: "The Anycubic printer refused the print (code \(r.code)\(r.state.isEmpty ? "" : ", \(r.state)"))."))
                }
                if r.state != "stoped" { break }
            }
            try? await Task.sleep(for: .milliseconds(200))
        }
        NSLog("[AnycubicLan] print/start sent for \(fname) (\(fileData.count) B), reply: \(printReply.get().map { "\($0.state) \($0.code)" } ?? "none")")
    }
}

// MARK: - Live monitor

public final class AnycubicLanMonitor: LanLiveMonitor, @unchecked Sendable {
    public typealias Credentials = AnycubicLanCredentials

    private let ip: String
    private let infoPort: Int

    private let lock = NSLock()
    private var running = false
    /// Bumped by `shutdown()`: a connect that a newer `start()` superseded mid-flight drops its session
    /// instead of leaking it (one of the printer's few LAN client slots, `/ctrl` code 19002).
    private var generation = 0
    private var client: MqttWireClient?
    private var creds: AnycubicLanCredentials?
    private var pollTask: Task<Void, Never>?
    private var reconnectTask: Task<Void, Never>?
    private var currentStatus = PrintStatus(state: .connecting)
    private var activeTaskId = "-1"
    private var cameraURL: String?
    private var lightType = 3
    private var cameraWanted = false
    private let uploadURL = LockedBox<String?>(nil)
    private let printReply = LockedBox<AnycubicLan.PrintStartReply?>(nil)

    public var onStatus: (@Sendable (PrintStatus) -> Void)?
    public var onFilament: (@Sendable (FilamentInfo) -> Void)?
    /// Last connection error, for the UI (handshake refused, MQTT refused, ...).
    public private(set) var lastError: String?

    public var cameraNeedsArm: Bool { true }
    public var cameraWarmupMs: Int { 0 }
    /// `flv+http://<ip>:18088/live/<token>` once `info/report` announced it, else empty.
    public var cameraStreamURL: String { lock.withLock { cameraURL.map { "flv+\($0)" } ?? "" } }

    public init(ip: String, infoPort: Int = AnycubicLan.infoPort) {
        self.ip = ip
        self.infoPort = infoPort
    }

    public static func probe(rawHost: String) async throws -> DiscoveredPrinter {
        try await AnycubicLan.probe(rawHost: rawHost)
    }

    public static func uploadAndPrint(printer: ConnectedPrinter, gcodeURL: URL, slots: [PrintSlot], bedLeveling: Bool) async throws {
        try await AnycubicLan.uploadAndPrint(printer: printer, gcodeURL: gcodeURL, slots: slots, bedLeveling: bedLeveling)
    }

    public func start() async -> Bool {
        shutdown()
        let gen = lock.withLock { running = true; currentStatus = PrintStatus(state: .connecting); return generation }
        onStatus?(PrintStatus(state: .connecting))
        let ok = await connectOnce(gen: gen)
        if !ok, isCurrent(gen) { scheduleReconnect() }
        return ok
    }

    private func isCurrent(_ gen: Int) -> Bool { lock.withLock { running && generation == gen } }

    private func connectOnce(gen: Int) async -> Bool {
        do {
            let cr = try await AnycubicLan.fetchCredentials(host: ip, infoPort: infoPort)
            guard isCurrent(gen) else { return false }
            let mqtt = try await AnycubicLan.connect(cr, onMessage: { [weak self] msg in
                guard let self, self.lock.withLock({ self.generation == gen }) else { return }
                self.handleMessage(topic: msg.topic, raw: msg.text)
            }, onDisconnect: { [weak self] _ in
                guard let self, self.isCurrent(gen) else { return }
                let s: PrintStatus = self.lock.withLock { self.currentStatus.live = false; self.client = nil; return self.currentStatus }
                self.onStatus?(s)
                self.scheduleReconnect()
            })
            let stillRunning = lock.withLock { () -> Bool in
                guard running, generation == gen else { return false }
                creds = cr
                client = mqtt
                lightType = cr.isKobraX ? 3 : 2
                lastError = nil
                return true
            }
            guard stillRunning else { mqtt.disconnect(); return false }
            sendCommand(type: "info", action: "query")
            sendCommand(type: "tempature", action: "query")
            sendCommand(type: "multiColorBox", action: "getInfo")
            sendCommand(type: "light", action: "query")
            sendCommand(type: "fan", action: "query")
            if lock.withLock({ cameraWanted }) { sendCommand(type: "video", action: "startCapture") }
            startPolling(gen: gen)
            return true
        } catch {
            lock.withLock { lastError = error.localizedDescription }
            NSLog("[AnycubicLan] connect failed: \(error.localizedDescription)")
            return false
        }
    }

    private func startPolling(gen: Int) {
        let task = Task.detached(priority: .utility) { [weak self] in
            var tick = 0
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(8))
                guard let self, self.lock.withLock({ self.running && self.generation == gen && self.client != nil }) else { break }
                self.sendCommand(type: "info", action: "query")
                self.sendCommand(type: "tempature", action: "query")
                if tick % 4 == 0 { self.sendCommand(type: "multiColorBox", action: "getInfo") }
                tick += 1
            }
        }
        let old = lock.withLock { () -> Task<Void, Never>? in let o = pollTask; pollTask = task; return o }
        old?.cancel()
    }

    private func scheduleReconnect() {
        let task: Task<Void, Never>? = lock.withLock {
            guard running, reconnectTask == nil else { return nil }
            let gen = generation
            let t = Task.detached(priority: .utility) { [weak self] in
                let backoff: [UInt64] = [3, 6, 12, 20]
                var attempt = 0
                while !Task.isCancelled {
                    try? await Task.sleep(for: .seconds(Int(backoff[min(attempt, backoff.count - 1)])))
                    guard let self, self.isCurrent(gen) else { break }
                    if await self.connectOnce(gen: gen) { break }
                    attempt += 1
                }
                self?.lock.withLock { self?.reconnectTask = nil }
            }
            reconnectTask = t
            return t
        }
        _ = task
    }

    private func sendCommand(type: String, action: String, data: [String: Any]? = nil, channel: String = "slicer") {
        let (c, cr) = lock.withLock { (client, creds) }
        guard let c, let cr else { return }
        let payload = AnycubicLan.envelope(type: type, action: action, data: data)
        let topic = AnycubicLan.publishTopic(cr, channel: channel, type: type)
        Task.detached(priority: .utility) {
            try? await c.publish(topic: topic, payload: payload)
        }
    }

    private func handleMessage(topic: String, raw: String) {
        guard let d = raw.data(using: .utf8),
              let root = try? JSONSerialization.jsonObject(with: d) as? [String: Any]
        else { return }
        let data = (root["data"] as? [String: Any]) ?? [:]
        AnycubicLan.notePrintJobMessage(root, uploadURL: uploadURL, printReply: printReply)
        let parts = topic.split(separator: "/")
        let msgType = (root["type"] as? String).flatMap { $0.isEmpty ? nil : $0 }
            ?? (parts.count >= 2 && parts.last == "report" ? String(parts[parts.count - 2]) : String(parts.last ?? ""))
        if msgType == "multiColorBox" {
            if let fil = AnycubicLan.parseAceFilament(data) { onFilament?(fil) }
            return
        }
        if msgType.isEmpty || msgType == "response" { return }
        if let urls = data["urls"] as? [String: Any], let cam = urls["rtspUrl"] as? String,
           var comps = URLComponents(string: cam), comps.scheme?.hasPrefix("http") == true
        {
            comps.host = ip
            lock.withLock { cameraURL = comps.string }
        }
        if msgType == "light", let list = data["lights"] as? [[String: Any]],
           let t = list.first.flatMap({ ModelBrowserHTTP.intValue($0["type"]) })
        {
            lock.withLock { lightType = t }
        }
        let project = data["project"] as? [String: Any]
        if let tid = ModelBrowserHTTP.stringValue(data["taskid"]) ?? ModelBrowserHTTP.stringValue(project?["taskid"]), tid != "-1" {
            lock.withLock { activeTaskId = tid }
        }
        let code = ModelBrowserHTTP.intValue(root["code"])
        var merged = data
        if merged["state"] == nil, let st = root["state"] { merged["state"] = st }
        let next: PrintStatus = lock.withLock {
            let m = AnycubicLan.mergeStatus(base: currentStatus, msgType: msgType, data: merged, code: code)
            currentStatus = m
            return m
        }
        onStatus?(next)
    }

    private var isPrintingNow: Bool {
        lock.withLock { [.printing, .paused, .pausing, .resuming].contains(currentStatus.state) }
    }

    private var taskId: String { lock.withLock { activeTaskId } }

    public func pausePrint() { sendCommand(type: "print", action: "pause", data: ["taskid": taskId]) }
    public func resumePrint() { sendCommand(type: "print", action: "resume", data: ["taskid": taskId]) }
    public func stopPrint() { sendCommand(type: "print", action: "stop", data: ["taskid": taskId]) }

    public func setTemperature(extruder: Int?, bed: Int?) {
        if isPrintingNow {
            var settings: [String: Any] = [:]
            if let extruder { settings["target_nozzle_temp"] = max(0, extruder) }
            if let bed { settings["target_hotbed_temp"] = max(0, bed) }
            guard !settings.isEmpty else { return }
            sendCommand(type: "print", action: "update", data: ["taskid": taskId, "settings": settings], channel: "web")
            return
        }
        // Idle: tempature/set, type 0 nozzle / 1 bed / 2 both (kobracontrol, Slicer Next Workbench).
        let current = lock.withLock { currentStatus }
        let kind = extruder != nil && bed != nil ? 2 : (extruder != nil ? 0 : 1)
        guard extruder != nil || bed != nil else { return }
        sendCommand(type: "tempature", action: "set", data: [
            "type": kind,
            "target_nozzle_temp": max(0, extruder ?? Int(current.nozzleTarget)),
            "target_hotbed_temp": max(0, bed ?? Int(current.bedTarget)),
        ], channel: "web")
    }

    public func setFanSpeed(target: String, speed: Int) {
        let pct = min(100, max(0, speed * 100 / 255))
        switch target {
        case "fan":
            sendCommand(type: "fan", action: "setSpeed", data: ["fan_speed_pct": pct])
            if isPrintingNow {
                sendCommand(type: "print", action: "update", data: ["taskid": taskId, "settings": ["fan_speed_pct": pct]], channel: "web")
            }
        case "aux_fan":
            sendCommand(type: "print", action: "update", data: ["taskid": taskId, "settings": ["aux_fan_speed_pct": pct]], channel: "web")
        case "box_fan":
            sendCommand(type: "print", action: "update", data: ["taskid": taskId, "settings": ["box_fan_level": pct]], channel: "web")
        default:
            return
        }
    }

    public func setPrintSpeed(mode: Int, percent: Int?) {
        let acMode = percent.map { $0 <= 75 ? 1 : ($0 <= 120 ? 2 : 3) } ?? min(3, max(1, mode + 1))
        sendCommand(type: "print", action: "update", data: ["taskid": taskId, "settings": ["print_speed_mode": acMode]], channel: "web")
    }

    public func setLight(on: Bool) {
        let t = lock.withLock { lightType }
        sendCommand(type: "light", action: "control", data: ["type": t, "status": on ? 1 : 0, "brightness": on ? 100 : 0])
        sendCommand(type: "light", action: "query")
    }

    /// Camera on: `video/startCapture` and an `info/query` so `urls.rtspUrl` arrives; off: `stopCapture`.
    public func setCamera(enable: Bool) {
        lock.withLock { cameraWanted = enable }
        sendCommand(type: "video", action: enable ? "startCapture" : "stopCapture")
        if enable { sendCommand(type: "info", action: "query") }
    }

    /// Waits up to `timeout` for the camera URL from `info/report`.
    public func awaitCameraURL(timeout: TimeInterval = 6) async -> String? {
        let deadline = Date().addingTimeInterval(timeout)
        var nextQuery = Date().addingTimeInterval(2)
        while Date() < deadline {
            let url = cameraStreamURL
            if !url.isEmpty { return url }
            if Date() > nextQuery {
                sendCommand(type: "info", action: "query")
                nextQuery = Date().addingTimeInterval(2)
            }
            try? await Task.sleep(for: .milliseconds(200))
        }
        return nil
    }

    /// Upload + start over this monitor's own MQTT session (the printer may accept only one LAN session).
    /// Returns false when the monitor is not connected, so the caller can fall back to a one-off session.
    public func uploadAndPrint(gcodeURL: URL, slots: [PrintSlot], bedLeveling: Bool,
                               onStatus: (@Sendable (String) -> Void)? = nil) async throws -> Bool {
        let (c, cr) = lock.withLock { (client, creds) }
        guard let c, let cr else { return false }
        try await AnycubicLan.runPrint(cr: cr, mqtt: c, uploadURL: uploadURL, printReply: printReply,
                                       gcodeURL: gcodeURL, slots: slots, bedLeveling: bedLeveling, onStatus: onStatus)
        return true
    }

    public func armAutoResume() {}

    public func resetForNewPrint(filename: String, totalLayers: Int, estimatedSeconds: Int?) {
        let updated: PrintStatus = lock.withLock {
            currentStatus.state = .printing
            currentStatus.filename = filename
            currentStatus.progress = 0
            currentStatus.totalLayer = max(1, totalLayers)
            currentStatus.remainingSec = estimatedSeconds
            currentStatus.live = true
            return currentStatus
        }
        onStatus?(updated)
    }

    public func shutdown() {
        let (t, r, c) = lock.withLock { () -> (Task<Void, Never>?, Task<Void, Never>?, MqttWireClient?) in
            running = false
            generation += 1
            let out = (pollTask, reconnectTask, client)
            pollTask = nil
            reconnectTask = nil
            client = nil
            return out
        }
        t?.cancel()
        r?.cancel()
        c?.onDisconnect = nil
        c?.disconnect()
    }
}
