//
//  CameraStreamClient.swift
//
//  Reads LAN printer camera feeds across all supported protocols:
//  - Raw TCP HTTP/1.0 MJPEG reader (`NWConnection`) for `http://` streams, avoiding Apple
//    `URLSession`'s `multipart/x-mixed-replace` response-splitting quirk.
//  - `URLSession` fallback for `https://` MJPEG streams (with HTTP Digest 401 retry).
//  - `bambu6000://` TLSv1.2 framed JPEG stream for Bambu Lab P1 / A1 LAN cameras (port 6000).
//  - Single-frame JPEG snapshot polling with `Last-Modified` stale-frame detection (>18 s)
//    for Snapmaker U1 wake re-triggering and PrusaLink Digest-authenticated snapshots.
//

import CommonCrypto
import Foundation
import Network
import Security

public enum CameraStreamError: LocalizedError, Sendable {
    case invalidURL(String)
    case httpError(Int, String)
    case unsupportedContentType(String)
    case eofNoFrames
    case connectionFailed(String)

    public var errorDescription: String? {
        switch self {
        case .invalidURL(let raw):
            return String(localized: "Invalid camera stream URL (\(raw)).")
        case .httpError(let code, let detail):
            return detail.isEmpty ? String(localized: "Camera returned HTTP \(code).") : String(localized: "Camera HTTP \(code): \(detail)")
        case .unsupportedContentType(let ct):
            return String(localized: "Unsupported camera format (\(ct)).")
        case .eofNoFrames:
            return String(localized: "Camera stream closed before sending any frames.")
        case .connectionFailed(let msg):
            return msg
        }
    }
}

public enum CameraStreamClient {
    /// Safety cap on a single JPEG frame buffer (4 MiB), matching `CameraStream.kt:30`.
    private static let maxFrameBytes = 4 * 1024 * 1024

    /// Threshold after which an unchanged `Last-Modified` snapshot header triggers `onStaleFrame`.
    public static let staleSnapshotSeconds: TimeInterval = 18

    public static func isLikelyImageContentType(_ contentType: String?) -> Bool {
        let ct = contentType?.lowercased() ?? ""
        return ct.isEmpty
            || ct.contains("multipart/")
            || ct.contains("image/jpeg")
            || ct.contains("image/jpg")
            || ct.contains("application/octet-stream")
    }

    public static func appendCacheBuster(to urlString: String, token: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) -> String {
        let sep = urlString.contains("?") ? "&" : "?"
        return "\(urlString)\(sep)t=\(token)"
    }

    public static func buildBambu6000AuthPacket(accessCode: String) -> Data {
        var pkt = Data(count: 80)
        var le40 = UInt32(0x40).littleEndian
        var le3000 = UInt32(0x3000).littleEndian
        pkt.replaceSubrange(0..<4, with: Data(bytes: &le40, count: 4))
        pkt.replaceSubrange(4..<8, with: Data(bytes: &le3000, count: 4))
        let userBytes = Array("bblp".utf8)
        pkt.replaceSubrange(16..<(16 + min(32, userBytes.count)), with: userBytes.prefix(32))
        let codeBytes = Array(accessCode.utf8)
        pkt.replaceSubrange(48..<(48 + min(32, codeBytes.count)), with: codeBytes.prefix(32))
        return pkt
    }

    public static func buildDigestAuthHeader(
        method: String,
        uri: String,
        user: String,
        pass: String,
        wwwAuth: String
    ) -> String? {
        guard wwwAuth.lowercased().hasPrefix("digest") else { return nil }
        func param(_ key: String) -> String? {
            let pattern = #"(?i)\b\#(key)=(?:"([^"]*)"|([^\s,]+))"#
            guard let rx = try? NSRegularExpression(pattern: pattern),
                  let m = rx.firstMatch(in: wwwAuth, range: NSRange(wwwAuth.startIndex..., in: wwwAuth))
            else { return nil }
            for idx in [1, 2] {
                if let r = Range(m.range(at: idx), in: wwwAuth), !r.isEmpty {
                    return String(wwwAuth[r])
                }
            }
            return nil
        }
        guard let realm = param("realm"), let nonce = param("nonce") else { return nil }
        let qop = param("qop")
        let opaque = param("opaque")
        let algo = param("algorithm") ?? "MD5"
        func md5(_ s: String) -> String {
            let bytes = Array(s.utf8)
            var digest = [UInt8](repeating: 0, count: Int(CC_MD5_DIGEST_LENGTH))
            CC_MD5(bytes, CC_LONG(bytes.count), &digest)
            return digest.map { String(format: "%02x", $0) }.joined()
        }
        let ha1 = md5("\(user):\(realm):\(pass)")
        let ha2 = md5("\(method):\(uri)")
        let useQop = qop?.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.first { $0 == "auth" }
        let nc = "00000001"
        let cnonce = String(md5("\(Date().timeIntervalSince1970)-\(UUID().uuidString)").prefix(16))
        let response = if let useQop {
            md5("\(ha1):\(nonce):\(nc):\(cnonce):\(useQop):\(ha2)")
        } else {
            md5("\(ha1):\(nonce):\(ha2)")
        }
        var header = "Digest username=\"\(user)\", realm=\"\(realm)\", nonce=\"\(nonce)\", uri=\"\(uri)\", algorithm=\(algo), response=\"\(response)\""
        if let useQop {
            header += ", qop=\(useQop), nc=\(nc), cnonce=\"\(cnonce)\""
        }
        if let opaque, !opaque.isEmpty {
            header += ", opaque=\"\(opaque)\""
        }
        return header
    }

    private static func applyAuthHeaders(to req: inout URLRequest, apiKey: String) {
        let trimmed = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty && trimmed != LanPrinterClient.cc2DefaultToken {
            req.setValue(trimmed, forHTTPHeaderField: "X-Api-Key")
        }
    }

    /// Streams decoded JPEG byte frames from an MJPEG HTTP endpoint or `bambu6000://` TLS stream.
    public static func frames(
        from urlString: String,
        apiKey: String = "",
        digestCredentials: (user: String, pass: String)? = nil
    ) -> AsyncThrowingStream<Data, Error> {
        if urlString.lowercased().hasPrefix("bambu6000://") {
            return bambu6000Frames(from: urlString, accessCode: apiKey)
        }
        // `flv+http://...`: HTTP-FLV H.264 (Anycubic LAN camera), decoded to JPEG.
        if urlString.lowercased().hasPrefix("flv+") {
            return HttpFlvCamera.jpegFrames(from: String(urlString.dropFirst(4)))
        }
        if urlString.lowercased().hasPrefix("http://"), digestCredentials == nil {
            return rawHttpMjpegFrames(from: urlString, apiKey: apiKey)
        }
        return urlSessionMjpegFrames(from: urlString, apiKey: apiKey, digestCredentials: digestCredentials)
    }

    /// Raw TCP HTTP/1.0 MJPEG reader using `NWConnection`, avoiding Apple `URLSession`'s
    /// `multipart/x-mixed-replace` response-splitting issue on Klipper/uStreamer/OctoPrint/Creality.
    private static func rawHttpMjpegFrames(from urlString: String, apiKey: String) -> AsyncThrowingStream<Data, Error> {
        AsyncThrowingStream { continuation in
            let task = Task.detached(priority: .userInitiated) {
                guard let url = URL(string: urlString),
                      let host = url.host, !host.isEmpty
                else {
                    continuation.finish(throwing: CameraStreamError.invalidURL(urlString))
                    return
                }
                let port = url.port ?? 80
                guard let nwPort = NWEndpoint.Port(rawValue: UInt16(clamping: port)) else {
                    continuation.finish(throwing: CameraStreamError.invalidURL(urlString))
                    return
                }
                let path = url.path.isEmpty ? "/" : url.path
                let pathWithQuery = url.query.map { "\(path)?\($0)" } ?? path
                let hostHeader = port == 80 ? host : "\(host):\(port)"

                let sock = LanBlockingSocket(host: host, port: nwPort, useTLS: false, connectTimeoutSeconds: 6)
                defer { sock.close() }

                do {
                    try await sock.connect()
                    var reqStr = "GET \(pathWithQuery) HTTP/1.0\r\n"
                    reqStr += "Host: \(hostHeader)\r\n"
                    reqStr += "Accept: multipart/x-mixed-replace, image/jpeg, */*\r\n"
                    reqStr += "Connection: close\r\n"
                    let trimmedKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !trimmedKey.isEmpty && trimmedKey != LanPrinterClient.cc2DefaultToken {
                        reqStr += "X-Api-Key: \(trimmedKey)\r\n"
                    }
                    reqStr += "\r\n"
                    try sock.write(Data(reqStr.utf8))

                    // Read HTTP response headers up to \r\n\r\n
                    var headerBuf = Data()
                    let sep = Data([0x0D, 0x0A, 0x0D, 0x0A])
                    var bodyStart = Data()
                    while headerBuf.count < 16384 {
                        if Task.isCancelled {
                            continuation.finish()
                            return
                        }
                        let chunk = try sock.readSome(maxBytes: 8192, timeoutSeconds: 12)
                        headerBuf.append(chunk)
                        if let range = headerBuf.range(of: sep) {
                            bodyStart = Data(headerBuf[range.upperBound...])
                            headerBuf = Data(headerBuf[..<range.lowerBound])
                            break
                        }
                    }

                    let headerText = String(data: headerBuf, encoding: .utf8) ?? ""
                    let lines = headerText.components(separatedBy: "\r\n")
                    let statusLine = lines.first ?? ""
                    let statusParts = statusLine.split(separator: " ")
                    let statusCode = statusParts.count >= 2 ? (Int(statusParts[1]) ?? 0) : 0
                    if statusCode > 0 && !(200...299).contains(statusCode) {
                        continuation.finish(throwing: CameraStreamError.httpError(statusCode, ""))
                        return
                    }
                    var contentType: String?
                    for line in lines.dropFirst() {
                        if let colon = line.firstIndex(of: ":") {
                            let k = line[..<colon].trimmingCharacters(in: .whitespaces).lowercased()
                            if k == "content-type" {
                                contentType = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
                            }
                        }
                    }
                    guard isLikelyImageContentType(contentType) else {
                        continuation.finish(throwing: CameraStreamError.unsupportedContentType(contentType ?? String(localized: "unknown")))
                        return
                    }

                    var frameBuf = Data()
                    frameBuf.reserveCapacity(128 * 1024)
                    var prev: UInt8 = 0
                    var inFrame = false
                    var framesEmitted = 0

                    func feed(_ bytes: Data) {
                        for b in bytes {
                            if !inFrame {
                                if prev == 0xFF && b == 0xD8 {
                                    frameBuf.removeAll(keepingCapacity: true)
                                    frameBuf.append(0xFF)
                                    frameBuf.append(0xD8)
                                    inFrame = true
                                }
                            } else {
                                if frameBuf.count >= maxFrameBytes {
                                    inFrame = false
                                    frameBuf.removeAll(keepingCapacity: true)
                                } else {
                                    frameBuf.append(b)
                                    if prev == 0xFF && b == 0xD9 {
                                        inFrame = false
                                        framesEmitted += 1
                                        continuation.yield(frameBuf)
                                    }
                                }
                            }
                            prev = b
                        }
                    }

                    if !bodyStart.isEmpty { feed(bodyStart) }
                    while !Task.isCancelled {
                        do {
                            let chunk = try sock.readSome(maxBytes: 65536, timeoutSeconds: 15)
                            if chunk.isEmpty { break }
                            feed(chunk)
                        } catch {
                            break
                        }
                    }

                    if !Task.isCancelled && framesEmitted == 0 {
                        continuation.finish(throwing: CameraStreamError.eofNoFrames)
                    } else {
                        continuation.finish()
                    }
                } catch is CancellationError {
                    continuation.finish()
                } catch {
                    if Task.isCancelled {
                        continuation.finish()
                    } else {
                        continuation.finish(throwing: CameraStreamError.connectionFailed(error.localizedDescription))
                    }
                }
            }

            continuation.onTermination = { _ in
                task.cancel()
            }
        }
    }

    /// Bambu Lab P1 / A1 LAN TLS `:6000` framed JPEG camera stream (`bambu6000://<host>[:6000]`).
    private static func bambu6000Frames(from urlString: String, accessCode: String) -> AsyncThrowingStream<Data, Error> {
        AsyncThrowingStream { continuation in
            let task = Task.detached(priority: .userInitiated) {
                guard let url = URL(string: urlString),
                      let host = url.host, !host.isEmpty
                else {
                    continuation.finish(throwing: CameraStreamError.invalidURL(urlString))
                    return
                }
                let port = url.port ?? 6000
                guard let nwPort = NWEndpoint.Port(rawValue: UInt16(clamping: port)) else {
                    continuation.finish(throwing: CameraStreamError.invalidURL(urlString))
                    return
                }
                let sock = LanBlockingSocket(host: host, port: nwPort, useTLS: true, connectTimeoutSeconds: 6)
                defer { sock.close() }

                var framesEmitted = 0
                do {
                    try await sock.connect()
                    try sock.write(buildBambu6000AuthPacket(accessCode: accessCode))
                    while !Task.isCancelled {
                        let hdr = try sock.readExact(16, timeoutSeconds: 15)
                        let len = hdr.withUnsafeBytes { raw -> Int in
                            Int(UInt32(littleEndian: raw.load(as: UInt32.self)))
                        }
                        guard len >= 4 && len <= maxFrameBytes else {
                            continuation.finish(throwing: CameraStreamError.connectionFailed(String(localized: "Invalid Bambu camera frame length (\(len)).")))
                            return
                        }
                        let jpeg = try sock.readExact(len, timeoutSeconds: 15)
                        framesEmitted += 1
                        continuation.yield(jpeg)
                    }
                    continuation.finish()
                } catch is CancellationError {
                    continuation.finish()
                } catch {
                    if Task.isCancelled {
                        continuation.finish()
                    } else if framesEmitted > 0 {
                        continuation.finish()
                    } else {
                        continuation.finish(throwing: CameraStreamError.connectionFailed(error.localizedDescription))
                    }
                }
            }

            continuation.onTermination = { _ in
                task.cancel()
            }
        }
    }

    /// URLSession MJPEG stream reader (used for `https://` and Digest-authenticated streams).
    private static func urlSessionMjpegFrames(
        from urlString: String,
        apiKey: String,
        digestCredentials: (user: String, pass: String)?
    ) -> AsyncThrowingStream<Data, Error> {
        AsyncThrowingStream { continuation in
            let task = Task.detached(priority: .userInitiated) {
                guard let url = URL(string: urlString) else {
                    continuation.finish(throwing: CameraStreamError.invalidURL(urlString))
                    return
                }
                let config = URLSessionConfiguration.ephemeral
                config.timeoutIntervalForRequest = 12
                config.timeoutIntervalForResource = 0
                let session = URLSession(configuration: config)
                defer { session.invalidateAndCancel() }

                func makeReq(auth: String? = nil) -> URLRequest {
                    var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalAndRemoteCacheData, timeoutInterval: 12)
                    req.setValue("multipart/x-mixed-replace, image/jpeg, */*", forHTTPHeaderField: "Accept")
                    applyAuthHeaders(to: &req, apiKey: apiKey)
                    if let auth { req.setValue(auth, forHTTPHeaderField: "Authorization") }
                    return req
                }

                var framesEmitted = 0
                do {
                    var (bytes, response) = try await session.bytes(for: makeReq())
                    if let http = response as? HTTPURLResponse, http.statusCode == 401, let digest = digestCredentials,
                       let wwwAuth = http.value(forHTTPHeaderField: "WWW-Authenticate")
                    {
                        let uri = (url.path.isEmpty ? "/" : url.path) + (url.query.map { "?\($0)" } ?? "")
                        if let auth = buildDigestAuthHeader(method: "GET", uri: uri, user: digest.user, pass: digest.pass, wwwAuth: wwwAuth) {
                            (bytes, response) = try await session.bytes(for: makeReq(auth: auth))
                        }
                    }
                    guard let http = response as? HTTPURLResponse else {
                        continuation.finish(throwing: CameraStreamError.connectionFailed(String(localized: "No HTTP response from camera.")))
                        return
                    }
                    guard (200...299).contains(http.statusCode) else {
                        continuation.finish(throwing: CameraStreamError.httpError(http.statusCode, ""))
                        return
                    }
                    let ct = http.value(forHTTPHeaderField: "Content-Type")
                    guard isLikelyImageContentType(ct) else {
                        continuation.finish(throwing: CameraStreamError.unsupportedContentType(ct ?? String(localized: "unknown")))
                        return
                    }

                    var frameBuf = Data()
                    frameBuf.reserveCapacity(128 * 1024)
                    var prev: UInt8 = 0
                    var inFrame = false

                    for try await b in bytes {
                        if Task.isCancelled { break }
                        if !inFrame {
                            if prev == 0xFF && b == 0xD8 {
                                frameBuf.removeAll(keepingCapacity: true)
                                frameBuf.append(0xFF)
                                frameBuf.append(0xD8)
                                inFrame = true
                            }
                        } else {
                            if frameBuf.count >= maxFrameBytes {
                                inFrame = false
                                frameBuf.removeAll(keepingCapacity: true)
                            } else {
                                frameBuf.append(b)
                                if prev == 0xFF && b == 0xD9 {
                                    inFrame = false
                                    let jpeg = frameBuf
                                    framesEmitted += 1
                                    continuation.yield(jpeg)
                                }
                            }
                        }
                        prev = b
                    }

                    if !Task.isCancelled && framesEmitted == 0 {
                        continuation.finish(throwing: CameraStreamError.eofNoFrames)
                    } else {
                        continuation.finish()
                    }
                } catch is CancellationError {
                    continuation.finish()
                } catch {
                    if Task.isCancelled {
                        continuation.finish()
                    } else {
                        continuation.finish(throwing: CameraStreamError.connectionFailed(error.localizedDescription))
                    }
                }
            }

            continuation.onTermination = { _ in
                task.cancel()
            }
        }
    }

    /// Polls a single-frame JPEG snapshot endpoint (e.g. Moonraker `snapshot_url`, Snapmaker U1
    /// `/server/files/camera/monitor.jpg`, or PrusaLink `/api/v1/cameras/snap`).
    public static func snapshotFrames(
        from urlString: String,
        intervalMs: Int = 500,
        apiKey: String = "",
        digestCredentials: (user: String, pass: String)? = nil,
        onStaleFrame: (@Sendable () -> Void)? = nil
    ) -> AsyncThrowingStream<Data, Error> {
        AsyncThrowingStream { continuation in
            let task = Task.detached(priority: .userInitiated) {
                let config = URLSessionConfiguration.ephemeral
                config.timeoutIntervalForRequest = 8
                config.timeoutIntervalForResource = 12
                let session = URLSession(configuration: config)
                defer { session.invalidateAndCancel() }

                var framesEmitted = 0
                var consecutiveErrors = 0
                var lastModifiedHeader: String?
                var lastModifiedChangedAt = Date()
                var lastStaleNotifyAt = Date.distantPast

                while !Task.isCancelled {
                    let startedAt = Date()
                    let busted = appendCacheBuster(to: urlString)
                    guard let url = URL(string: busted) else {
                        continuation.finish(throwing: CameraStreamError.invalidURL(urlString))
                        return
                    }
                    func makeReq(auth: String? = nil) -> URLRequest {
                        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalAndRemoteCacheData, timeoutInterval: 8)
                        req.setValue("no-cache", forHTTPHeaderField: "Cache-Control")
                        applyAuthHeaders(to: &req, apiKey: apiKey)
                        if let auth { req.setValue(auth, forHTTPHeaderField: "Authorization") }
                        return req
                    }

                    do {
                        var (data, response) = try await session.data(for: makeReq())
                        if let http = response as? HTTPURLResponse, http.statusCode == 401, let digest = digestCredentials,
                           let wwwAuth = http.value(forHTTPHeaderField: "WWW-Authenticate")
                        {
                            let uri = (url.path.isEmpty ? "/" : url.path) + (url.query.map { "?\($0)" } ?? "")
                            if let auth = buildDigestAuthHeader(method: "GET", uri: uri, user: digest.user, pass: digest.pass, wwwAuth: wwwAuth) {
                                (data, response) = try await session.data(for: makeReq(auth: auth))
                            }
                        }
                        guard let http = response as? HTTPURLResponse else {
                            continuation.finish(throwing: CameraStreamError.connectionFailed(String(localized: "No HTTP response from camera.")))
                            return
                        }
                        guard (200...299).contains(http.statusCode) else {
                            continuation.finish(throwing: CameraStreamError.httpError(http.statusCode, ""))
                            return
                        }
                        let ct = http.value(forHTTPHeaderField: "Content-Type")
                        guard isLikelyImageContentType(ct) else {
                            continuation.finish(throwing: CameraStreamError.unsupportedContentType(ct ?? String(localized: "unknown")))
                            return
                        }
                        if let lastMod = http.value(forHTTPHeaderField: "Last-Modified")?.trimmingCharacters(in: .whitespacesAndNewlines),
                           !lastMod.isEmpty
                        {
                            let now = Date()
                            if lastMod != lastModifiedHeader {
                                lastModifiedHeader = lastMod
                                lastModifiedChangedAt = now
                            } else if now.timeIntervalSince(lastModifiedChangedAt) >= staleSnapshotSeconds,
                                      now.timeIntervalSince(lastStaleNotifyAt) >= staleSnapshotSeconds
                            {
                                lastStaleNotifyAt = now
                                onStaleFrame?()
                            }
                        }
                        let isValidJpeg = data.count >= 4 && data.count <= maxFrameBytes
                            && data[data.startIndex] == 0xFF
                            && data[data.index(after: data.startIndex)] == 0xD8
                        if isValidJpeg {
                            consecutiveErrors = 0
                            framesEmitted += 1
                            continuation.yield(data)
                        } else {
                            consecutiveErrors += 1
                            if consecutiveErrors >= 3 {
                                continuation.finish(throwing: CameraStreamError.eofNoFrames)
                                return
                            }
                        }
                    } catch is CancellationError {
                        continuation.finish()
                        return
                    } catch {
                        if Task.isCancelled {
                            continuation.finish()
                            return
                        }
                        consecutiveErrors += 1
                        if framesEmitted == 0 || consecutiveErrors >= 3 {
                            continuation.finish(throwing: CameraStreamError.connectionFailed(error.localizedDescription))
                            return
                        }
                    }

                    let elapsedMs = Int(Date().timeIntervalSince(startedAt) * 1000)
                    let sleepMs = max(50, intervalMs - elapsedMs)
                    try? await Task.sleep(for: .milliseconds(sleepMs))
                }
                continuation.finish()
            }

            continuation.onTermination = { _ in
                task.cancel()
            }
        }
    }
}

/// Small blocking TCP / TLSv1.2 socket wrapper over `NWConnection` (for raw HTTP MJPEG,
/// Bambu `:6000` camera, and implicit FTPS `:990` on LAN printers with self-signed certs).
public final class LanBlockingSocket: @unchecked Sendable {
    private let conn: NWConnection
    private let cond = NSCondition()
    private var buf = Data()
    private var closed = false
    private var failure: String?
    private let queue = DispatchQueue(label: "slicepilot.lan.sock")
    private let connectTimeoutSeconds: TimeInterval
    public private(set) var peerCommonName: String?

    public init(host: String, port: NWEndpoint.Port, useTLS: Bool, connectTimeoutSeconds: TimeInterval = 8) {
        self.connectTimeoutSeconds = connectTimeoutSeconds
        let tcp = NWProtocolTCP.Options()
        tcp.connectionTimeout = max(1, Int(connectTimeoutSeconds))
        tcp.noDelay = true
        if useTLS {
            let tls = NWProtocolTLS.Options()
            let so = tls.securityProtocolOptions
            sec_protocol_options_set_min_tls_protocol_version(so, .TLSv12)
            sec_protocol_options_set_max_tls_protocol_version(so, .TLSv12)
            let cnBox = LockedBox<String?>(nil)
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
            let params = NWParameters(tls: tls, tcp: tcp)
            self.conn = NWConnection(host: NWEndpoint.Host(host), port: port, using: params)
            self._cnBox = cnBox
        } else {
            let params = NWParameters(tls: nil, tcp: tcp)
            self.conn = NWConnection(host: NWEndpoint.Host(host), port: port, using: params)
            self._cnBox = nil
        }
    }

    private let _cnBox: LockedBox<String?>?

    public func connect() async throws {
        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            let done = LockedBox<Bool>(false)
            let timer = DispatchSource.makeTimerSource(queue: queue)
            timer.schedule(deadline: .now() + connectTimeoutSeconds)
            timer.setEventHandler { [weak self] in
                guard !done.get() else { return }
                done.set(true)
                self?.close()
                cont.resume(throwing: CameraStreamError.connectionFailed(String(localized: "Connection timed out")))
            }
            timer.resume()

            conn.stateUpdateHandler = { [weak self] st in
                switch st {
                case .ready:
                    if let cn = self?._cnBox?.get() { self?.peerCommonName = cn }
                    if !done.get() {
                        done.set(true)
                        timer.cancel()
                        self?.startReceiving()
                        cont.resume()
                    }
                case .failed(let e):
                    self?.markClosed("\(e)")
                    if !done.get() {
                        done.set(true)
                        timer.cancel()
                        cont.resume(throwing: CameraStreamError.connectionFailed("\(e)"))
                    }
                case .waiting(let e):
                    self?.markClosed("\(e)")
                    if !done.get() {
                        done.set(true)
                        timer.cancel()
                        self?.conn.cancel()
                        cont.resume(throwing: CameraStreamError.connectionFailed("\(e)"))
                    }
                case .cancelled:
                    self?.markClosed("closed")
                    if !done.get() {
                        done.set(true)
                        timer.cancel()
                        cont.resume(throwing: CancellationError())
                    }
                default:
                    break
                }
            }
            conn.start(queue: queue)
        }
    }

    private func startReceiving() {
        conn.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, complete, error in
            guard let self else { return }
            self.cond.lock()
            if let data, !data.isEmpty { self.buf.append(data) }
            if complete || error != nil {
                self.closed = true
                if self.failure == nil {
                    self.failure = error.map { "\($0)" } ?? "closed"
                }
            }
            self.cond.broadcast()
            self.cond.unlock()
            if !(complete || error != nil) {
                self.startReceiving()
            }
        }
    }

    private func markClosed(_ why: String) {
        cond.lock()
        closed = true
        if failure == nil { failure = why }
        cond.broadcast()
        cond.unlock()
    }

    public func readSome(maxBytes: Int, timeoutSeconds: TimeInterval = 15) throws -> Data {
        cond.lock()
        defer { cond.unlock() }
        while buf.isEmpty {
            if closed { throw CameraStreamError.connectionFailed(failure ?? String(localized: "closed")) }
            if !cond.wait(until: Date().addingTimeInterval(timeoutSeconds)), buf.isEmpty {
                throw CameraStreamError.connectionFailed(String(localized: "Read timed out"))
            }
        }
        let n = min(maxBytes, buf.count)
        let d = Data(buf.prefix(n))
        buf.removeFirst(n)
        return d
    }

    public func readExact(_ count: Int, timeoutSeconds: TimeInterval = 15) throws -> Data {
        cond.lock()
        defer { cond.unlock() }
        while buf.count < count {
            if closed { throw CameraStreamError.connectionFailed(failure ?? String(localized: "closed")) }
            let before = buf.count
            if !cond.wait(until: Date().addingTimeInterval(timeoutSeconds)), buf.count == before {
                throw CameraStreamError.connectionFailed(String(localized: "Read timed out"))
            }
        }
        let d = Data(buf.prefix(count))
        buf.removeFirst(count)
        return d
    }

    public func write(_ data: Data) throws {
        let sem = DispatchSemaphore(value: 0)
        let errBox = LockedBox<NWError?>(nil)
        conn.send(content: data, completion: .contentProcessed { e in
            errBox.set(e)
            sem.signal()
        })
        if sem.wait(timeout: .now() + 30) == .timedOut {
            throw CameraStreamError.connectionFailed(String(localized: "Write timed out"))
        }
        if let e = errBox.get() {
            throw CameraStreamError.connectionFailed("\(e)")
        }
    }

    public func close() {
        markClosed("closed")
        conn.cancel()
    }
}
