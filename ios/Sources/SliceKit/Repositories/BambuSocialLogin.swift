//
//  BambuSocialLogin.swift
//
//  Port of `android/app/src/main/java/world/yemyat/slicepilot/repo/BambuSocialLogin.kt`.
//  Drives Bambu Lab / MakerWorld third-party OAuth (Google) via `ASWebAuthenticationSession` and a
//  short-lived `127.0.0.1` loopback HTTP server:
//    1. Start `BambuLoopbackServer` on `http://localhost:<port>` (prefers 13618, fallback ephemeral).
//    2. Open `BambuSocialLogin.thirdPartySignInURL(loopbackBaseURL:)` in `ASWebAuthenticationSession`.
//    3. Google completes and Bambu redirects to `http://localhost:<port>/?ticket=<T>&redirect_url=...`.
//    4. `BambuLoopbackServer` captures `<T>` and responds 302 to `world.yemyat.slicepilot://bambu/callback?status=ok`,
//       which cleanly dismisses `ASWebAuthenticationSession`.
//    5. Exchange `<T>` via `POST https://api.bambulab.com/v1/user-service/user/ticket/<T>` for a
//       normal Bambu bearer token.
//

import Darwin
import Foundation

public struct BambuSocialSession: Hashable, Sendable {
    public let accessToken: String
    public let refreshToken: String
    public let uid: String

    public init(accessToken: String, refreshToken: String, uid: String) {
        self.accessToken = accessToken
        self.refreshToken = refreshToken
        self.uid = uid
    }
}

public enum BambuCallbackResult: Sendable {
    case ticket(String)
    case directToken(accessToken: String, refreshToken: String)
    case error(String)
}

public enum BambuSocialLogin {
    /// Bambu Lab's global sign-in page (supports Google, Apple, Facebook, and email).
    public static let signInURL = "https://bambulab.com/en/sign-in"
    /// UA fragment Bambu's sign-in page checks before enabling `get_localhost_url` /
    /// `thirdparty_login` / `user_ticket_login` over the `wx` bridge.
    public static let slicerUserAgentToken = "BBL-Slicer/v02.08.01.55 (light) BBL-Language/en"
    public static let providerGoogle = "google"
    public static let defaultLoopbackPort: UInt16 = 13618
    public static let appCallbackScheme = "world.yemyat.slicepilot"
    public static let appCallbackHost = "bambu"
    public static let appCallbackURL = "\(appCallbackScheme)://\(appCallbackHost)/callback"

    private static let tpLoginURL = "https://bambulab.com/api/v1/user-service/user/tplogin"
    private static let authCallbackURL = "https://bambulab.com/api/auth/callback"
    private static let consentBody =
        #"{"version":1,"scene":"register_or_login","formList":[{"formId":"AccountTerms","op":"Opt-in"},{"formId":"PrivacyPolicy","op":"Opt-in"}]}"#
    private static let ticketAPIPrefix = "https://api.bambulab.com/v1/user-service/user/ticket/"
    private static let profileAPIURL = "https://api.bambulab.com/v1/user-service/my/profile"
    private static let slicerUserAgent = "BBL-Slicer/v02.08.01.55"

    /// Builds Bambu Lab's direct third-party OAuth URL (`BambuSocialLogin.kt:69`).
    public static func thirdPartySignInURL(
        loopbackBaseURL: String,
        provider: String = providerGoogle,
        locale: String = "en"
    ) -> URL? {
        let cleanProvider = provider.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let encodedRedirect = ModelBrowserHTTP.urlEncode(loopbackBaseURL)
        let callback =
            "\(authCallbackURL)?openBy=studio&from=studio&source=\(cleanProvider)"
            + "&locale=\(locale)&redirect_url=\(encodedRedirect)&slicerLoginType=ticket"
        let full =
            "\(tpLoginURL)?source=\(cleanProvider)&from=slicer"
            + "&callback=\(ModelBrowserHTTP.urlEncode(callback))"
            + "&consentBody=\(ModelBrowserHTTP.urlEncode(consentBody))"
        return URL(string: full)
    }

    /// Parses the HTTP request target from a loopback callback (e.g. `/?ticket=AM2PQ2&redirect_url=...`).
    /// Returns `nil` for non-callback browser probes such as `/favicon.ico`.
    public static func parseCallbackPath(_ requestTarget: String) -> BambuCallbackResult? {
        let pathPart = requestTarget.split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? ""
        if pathPart.lowercased().hasSuffix("/favicon.ico") { return nil }
        guard let qIdx = requestTarget.firstIndex(of: "?") else { return nil }
        let query = String(requestTarget[requestTarget.index(after: qIdx)...])
        guard !query.isEmpty else { return nil }

        let comps = URLComponents(string: "http://localhost/?\(query)")
        var params: [String: String] = [:]
        for item in comps?.queryItems ?? [] {
            if !item.name.isEmpty, params[item.name] == nil {
                params[item.name] = item.value ?? ""
            }
        }
        if let ticket = params["ticket"]?.trimmingCharacters(in: .whitespacesAndNewlines), !ticket.isEmpty {
            return .ticket(ticket)
        }
        if let access = (params["access_token"] ?? params["accessToken"])?.trimmingCharacters(in: .whitespacesAndNewlines),
           !access.isEmpty
        {
            let refresh = params["refresh_token"] ?? params["refreshToken"] ?? ""
            return .directToken(accessToken: access, refreshToken: refresh)
        }
        if let err = (params["error_description"] ?? params["error"])?.trimmingCharacters(in: .whitespacesAndNewlines),
           !err.isEmpty
        {
            return .error(err)
        }
        return nil
    }

    /// Rewrites Bambu's default port (`13618`) inside a third-party OAuth URL when our loopback
    /// server bound an ephemeral port instead (`BambuSocialLogin.kt:233`).
    public static func rewriteLoopbackURL(_ url: String, port: UInt16) -> String {
        guard port > 0, port != defaultLoopbackPort else { return url }
        let oldPort = String(defaultLoopbackPort)
        let newPort = String(port)
        return url
            .replacingOccurrences(of: "http://localhost:\(oldPort)", with: "http://localhost:\(newPort)")
            .replacingOccurrences(of: "http://127.0.0.1:\(oldPort)", with: "http://127.0.0.1:\(newPort)")
            .replacingOccurrences(of: "http%3A%2F%2Flocalhost%3A\(oldPort)", with: "http%3A%2F%2Flocalhost%3A\(newPort)")
            .replacingOccurrences(of: "http%3A%2F%2F127.0.0.1%3A\(oldPort)", with: "http%3A%2F%2F127.0.0.1%3A\(newPort)")
            .replacingOccurrences(of: "http%3a%2f%2flocalhost%3a\(oldPort)", with: "http%3a%2f%2flocalhost%3a\(newPort)")
            .replacingOccurrences(of: "http%3a%2f%2f127.0.0.1%3a\(oldPort)", with: "http%3a%2f%2f127.0.0.1%3a\(newPort)")
    }

    /// Exchanges a single-use Bambu OAuth ticket for an access/refresh token pair (`BambuSocialLogin.kt:171`).
    public static func exchangeTicket(_ ticket: String) async throws -> BambuSocialSession {
        let clean = ticket.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else {
            throw ModelBrowserError.message(String(localized: "Bambu sign-in returned an empty ticket."))
        }
        let encoded = ModelBrowserHTTP.urlEncode(clean)
        guard let url = URL(string: "\(ticketAPIPrefix)\(encoded)") else {
            throw ModelBrowserError.message(String(localized: "Invalid Bambu ticket URL."))
        }

        var req = URLRequest(url: url, timeoutInterval: 20)
        req.httpMethod = "POST"
        req.setValue(slicerUserAgent, forHTTPHeaderField: "User-Agent")
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.setValue("en-US", forHTTPHeaderField: "x-bbl-language")
        req.setValue("true", forHTTPHeaderField: "x-bbl-region-global")
        req.httpBody = try JSONSerialization.data(withJSONObject: ["ticket": clean])

        let data = try await sendWithTransientRetry(req)
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw ModelBrowserError.message(String(localized: "Bambu sign-in returned an unexpected response."))
        }
        let access = ModelBrowserHTTP.stringValue(json["accessToken"]) ?? ""
        guard !access.isEmpty else {
            let err = ModelBrowserHTTP.stringValue(json["error"])
                ?? ModelBrowserHTTP.stringValue(json["message"])
                ?? String(localized: "Bambu sign-in could not complete. Please try again.")
            throw ModelBrowserError.message(err)
        }
        let refresh = ModelBrowserHTTP.stringValue(json["refreshToken"]) ?? ""
        var uid = ModelBrowserHTTP.stringValue(json["uidStr"])
            ?? ModelBrowserHTTP.stringValue(json["uid"])
            ?? ""
        if uid.isEmpty {
            uid = await fetchProfileUid(accessToken: access)
        }
        return BambuSocialSession(accessToken: access, refreshToken: refresh, uid: uid)
    }

    /// Retries transient DNS/socket errors right after returning from `ASWebAuthenticationSession`
    /// (mirrors Android commit `2c0b12b` `exchangeTicketWithRetry`).
    private static func sendWithTransientRetry(_ request: URLRequest) async throws -> Data {
        let backoffMs: [UInt64] = [300, 700, 1500, 2500]
        var lastError: Error?
        for attempt in 0...backoffMs.count {
            do {
                let (data, _) = try await URLSession.shared.data(for: request)
                return data
            } catch let err as URLError where isTransientNetworkError(err) {
                lastError = err
                if attempt < backoffMs.count {
                    try? await Task.sleep(nanoseconds: backoffMs[attempt] * 1_000_000)
                }
            } catch {
                throw error
            }
        }
        throw lastError ?? ModelBrowserError.message(String(localized: "No network connection. Please try again."))
    }

    private static func isTransientNetworkError(_ error: URLError) -> Bool {
        switch error.code {
        case .cannotFindHost, .dnsLookupFailed, .cannotConnectToHost,
             .networkConnectionLost, .notConnectedToInternet, .timedOut,
             .internationalRoamingOff, .dataNotAllowed:
            return true
        default:
            return false
        }
    }

    public static func fetchProfileUid(accessToken: String) async -> String {
        guard !accessToken.isEmpty, let url = URL(string: profileAPIURL) else { return "" }
        var req = URLRequest(url: url, timeoutInterval: 12)
        req.httpMethod = "GET"
        req.setValue(slicerUserAgent, forHTTPHeaderField: "User-Agent")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.setValue("Bearer \(accessToken)", forHTTPHeaderField: "Authorization")
        guard let (data, resp) = try? await URLSession.shared.data(for: req),
              let http = resp as? HTTPURLResponse,
              (200...299).contains(http.statusCode),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        else { return "" }
        return ModelBrowserHTTP.stringValue(json["uidStr"])
            ?? ModelBrowserHTTP.stringValue(json["uid"])
            ?? ""
    }
}

/// Short-lived `127.0.0.1` HTTP server that receives Bambu Lab's third-party OAuth loopback redirect
/// from `ASWebAuthenticationSession`, 302-bounces Safari back into SlicePilot via
/// `world.yemyat.slicepilot://bambu/callback`, and returns the captured ticket/token.
public final class BambuLoopbackServer: @unchecked Sendable {
    public let port: UInt16
    public var baseURL: String { "http://localhost:\(port)" }

    private let serverFD: Int32
    private let appReturnURL: String
    private let lock = NSLock()
    private var closed = false
    private var delivered = false
    private var capturedResult: BambuCallbackResult?
    private var onResult: (@Sendable (BambuCallbackResult) -> Void)?

    public init(
        preferredPort: UInt16 = BambuSocialLogin.defaultLoopbackPort,
        appReturnURL: String = BambuSocialLogin.appCallbackURL,
        onResult: (@Sendable (BambuCallbackResult) -> Void)? = nil
    ) throws {
        self.appReturnURL = appReturnURL
        self.onResult = onResult
        let (fd, boundPort) = try Self.openLoopbackSocket(preferredPort: preferredPort)
        self.serverFD = fd
        self.port = boundPort

        Task.detached(priority: .userInitiated) { [weak self] in
            self?.acceptLoop()
        }
    }

    public func latestResult() -> BambuCallbackResult? {
        lock.withLock { capturedResult }
    }

    public func close() {
        let shouldClose = lock.withLock { () -> Bool in
            if closed { return false }
            closed = true
            return true
        }
        if shouldClose {
            Darwin.shutdown(serverFD, SHUT_RDWR)
            Darwin.close(serverFD)
        }
    }

    deinit {
        close()
    }

    private func acceptLoop() {
        while !lock.withLock({ closed }) {
            var addr = sockaddr_in()
            var addrLen = socklen_t(MemoryLayout<sockaddr_in>.size)
            let clientFD = withUnsafeMutablePointer(to: &addr) { ptr in
                ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                    Darwin.accept(serverFD, sa, &addrLen)
                }
            }
            if clientFD < 0 {
                if lock.withLock({ closed }) { break }
                continue
            }

            handleClient(clientFD)
        }
    }

    private func handleClient(_ fd: Int32) {
        defer { Darwin.close(fd) }
        var tv = timeval(tv_sec: 5, tv_usec: 0)
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))

        var requestData = Data()
        var buf = [UInt8](repeating: 0, count: 4096)
        while requestData.count < 32768 {
            let n = Darwin.recv(fd, &buf, buf.count, 0)
            if n <= 0 { break }
            requestData.append(buf, count: n)
            if requestData.range(of: Data("\r\n\r\n".utf8)) != nil { break }
        }
        guard let text = String(data: requestData, encoding: .utf8),
              let firstLine = text.components(separatedBy: "\r\n").first
        else { return }

        let parts = firstLine.split(separator: " ").map(String.init)
        let method = parts.first ?? ""
        let target = parts.count > 1 ? parts[1] : ""

        if method.uppercased() == "OPTIONS" {
            Self.sendAll(fd, Data("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".utf8))
            return
        }

        guard let parsed = BambuSocialLogin.parseCallbackPath(target) else {
            Self.sendAll(fd, Data("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".utf8))
            return
        }

        let status: String = if case .error = parsed { "error" } else { "ok" }
        let location = "\(appReturnURL)?status=\(status)"
        let pageTitle = String(localized: "Returning to SlicePilot")
        let pageHeading = String(localized: "Sign-in complete")
        let pageLink = String(localized: "Return to SlicePilot")
        let html =
            "<!doctype html><html><head><meta charset=\"utf-8\">"
            + "<meta http-equiv=\"refresh\" content=\"0;url=\(location)\">"
            + "<title>\(pageTitle)</title></head>"
            + "<body style=\"font-family:-apple-system,sans-serif;padding:24px;text-align:center\">"
            + "<h3>\(pageHeading)</h3>"
            + "<p><a href=\"\(location)\">\(pageLink)</a></p>"
            + "<script>window.location.replace(\"\(location)\");</script>"
            + "</body></html>"
        let bodyData = Data(html.utf8)
        let header =
            "HTTP/1.1 302 Found\r\n"
            + "Location: \(location)\r\n"
            + "Content-Type: text/html; charset=utf-8\r\n"
            + "Content-Length: \(bodyData.count)\r\n"
            + "Cache-Control: no-store\r\n"
            + "Connection: close\r\n\r\n"
        Self.sendAll(fd, Data(header.utf8) + bodyData)

        let callback: (@Sendable (BambuCallbackResult) -> Void)? = lock.withLock {
            capturedResult = parsed
            if delivered { return nil }
            delivered = true
            return onResult
        }
        callback?(parsed)
        close()
    }

    private static func sendAll(_ fd: Int32, _ data: Data) {
        data.withUnsafeBytes { raw in
            guard let base = raw.baseAddress else { return }
            var sent = 0
            while sent < data.count {
                let n = Darwin.send(fd, base.advanced(by: sent), data.count - sent, 0)
                if n <= 0 { break }
                sent += n
            }
        }
    }

    private static func openLoopbackSocket(preferredPort: UInt16) throws -> (Int32, UInt16) {
        let portsToTry: [UInt16] = preferredPort > 0 ? [preferredPort, 0] : [0]
        for candidate in portsToTry {
            let fd = Darwin.socket(AF_INET, SOCK_STREAM, IPPROTO_TCP)
            guard fd >= 0 else { continue }
            var yes: Int32 = 1
            setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &yes, socklen_t(MemoryLayout<Int32>.size))

            var addr = sockaddr_in()
            addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
            addr.sin_family = sa_family_t(AF_INET)
            addr.sin_port = candidate.bigEndian
            addr.sin_addr.s_addr = inet_addr("127.0.0.1")

            let bindRes = withUnsafePointer(to: &addr) { ptr in
                ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                    Darwin.bind(fd, sa, socklen_t(MemoryLayout<sockaddr_in>.size))
                }
            }
            if bindRes == 0 && Darwin.listen(fd, 4) == 0 {
                var bound = sockaddr_in()
                var len = socklen_t(MemoryLayout<sockaddr_in>.size)
                _ = withUnsafeMutablePointer(to: &bound) { ptr in
                    ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                        Darwin.getsockname(fd, sa, &len)
                    }
                }
                return (fd, UInt16(bigEndian: bound.sin_port))
            }
            Darwin.close(fd)
        }
        throw ModelBrowserError.message(String(localized: "Couldn't start local sign-in callback listener."))
    }
}
