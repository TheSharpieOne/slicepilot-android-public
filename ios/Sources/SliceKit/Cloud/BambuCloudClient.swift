//
//  BambuCloudClient.swift
//
//  Port of `android/app/.../cloud/BambuCloudClient.kt`, `BambuCloudMqttManager.kt`,
//  and `BambuCloudPrintManager.kt`.
//
//  Handles Bambu Lab Cloud sign-in (shared token with MakerWorld), bound printer
//  listing (`/v1/iot-service/api/user/bind`), live MQTT 3.1.1 over system-CA TLS
//  (`us.mqtt.bambulab.com:8883` / `cn.mqtt.bambulab.com:8883`), and Bambu Cloud
//  printing (`POST /project` → S3 config PUT → `/notification` → S3 3MF PUT →
//  `PATCH /project` → `POST /v1/user-service/my/task`).
//

import CommonCrypto
import CryptoKit
import Foundation
import zlib

// MARK: - Bambu Cloud REST Client

public final class BambuCloudClient: @unchecked Sendable {
    public static let shared = BambuCloudClient()

    public static let regionGlobal = "global"
    public static let regionChina = "china"

    public static let apiHostGlobal = "https://api.bambulab.com"
    public static let apiHostChina = "https://api.bambulab.cn"
    public static let webHostGlobal = "https://bambulab.com"
    public static let webHostChina = "https://bambulab.cn"
    public static let mqttHostGlobal = "us.mqtt.bambulab.com"
    public static let mqttHostChina = "cn.mqtt.bambulab.com"
    public static let mqttPort: UInt16 = 8883

    public static let clientName = "BambuStudio"
    public static let clientVersion = "02.08.01.55"
    public static let osType = "linux"
    public static let userAgent = "bambu_network_agent/\(clientVersion)"

    private static let tokenKey = "slicepilot.bambu_access_token"
    private static let refreshTokenKey = "slicepilot.bambu_refresh_token"
    private static let uidKey = "slicepilot.bambu_uid"
    private static let emailKey = "slicepilot.bambu_cloud_email"
    private static let nameKey = "slicepilot.bambu_cloud_name"
    private static let regionKey = "slicepilot.bambu_cloud_region"
    private static let authExpiredPrefix = "[BAMBU_AUTH] "

    public enum LoginResult: Sendable {
        case signedIn(accessToken: String, refreshToken: String, uid: String)
        case verifyCodeRequired(email: String, message: String)
        case tfaRequired(email: String, tfaKey: String, message: String)
        case captchaRequired(message: String)
        case error(String)
    }

    private let defaults: UserDefaults
    private let apiHostOverride: String?
    private let session: URLSession

    public init(defaults: UserDefaults = .standard, apiHostOverride: String? = nil) {
        self.defaults = defaults
        self.apiHostOverride = apiHostOverride
        let cfg = URLSessionConfiguration.default
        cfg.timeoutIntervalForRequest = 25
        cfg.timeoutIntervalForResource = 180
        self.session = URLSession(configuration: cfg)
    }

    public var region: String {
        get {
            let v = defaults.string(forKey: Self.regionKey) ?? Self.regionGlobal
            return v.isEmpty ? Self.regionGlobal : v
        }
        set {
            let norm = newValue.lowercased() == Self.regionChina ? Self.regionChina : Self.regionGlobal
            defaults.set(norm, forKey: Self.regionKey)
        }
    }

    public var accessToken: String {
        defaults.string(forKey: Self.tokenKey) ?? ""
    }

    public var refreshToken: String {
        defaults.string(forKey: Self.refreshTokenKey) ?? ""
    }

    public var uid: String {
        defaults.string(forKey: Self.uidKey) ?? ""
    }

    public var email: String {
        defaults.string(forKey: Self.emailKey) ?? ""
    }

    public var displayName: String {
        defaults.string(forKey: Self.nameKey) ?? ""
    }

    public var isLoggedIn: Bool {
        !accessToken.isEmpty
    }

    public var apiHost: String {
        if let ov = apiHostOverride { return ov.hasSuffix("/") ? String(ov.dropLast()) : ov }
        return region == Self.regionChina ? Self.apiHostChina : Self.apiHostGlobal
    }

    public var webHost: String {
        region == Self.regionChina ? Self.webHostChina : Self.webHostGlobal
    }

    public var mqttHost: String {
        region == Self.regionChina ? Self.mqttHostChina : Self.mqttHostGlobal
    }

    public var signInPageURL: URL {
        let s = region == Self.regionChina ? "\(Self.webHostChina)/zh-cn/sign-in" : "\(Self.webHostGlobal)/en/sign-in"
        return URL(string: s)!
    }

    public func bblHeaders(
        token: String? = nil,
        userId: String? = nil,
        includeContentType: Bool = true
    ) -> [String: String] {
        let tok = token ?? accessToken
        let u = userId ?? uid
        var h: [String: String] = [
            "Accept": "application/json",
            "User-Agent": Self.userAgent,
            "X-BBL-Client-Name": Self.clientName,
            "X-BBL-Client-Type": "slicer",
            "X-BBL-Client-Version": Self.clientVersion,
            "X-BBL-OS-Type": Self.osType,
            "X-BBL-Agent-OS-Type": Self.osType,
            "X-BBL-Language": "en-US",
            "X-BBL-Executable-info": "{}",
        ]
        if includeContentType {
            h["Content-Type"] = "application/json"
        }
        if !tok.isEmpty {
            h["Authorization"] = "Bearer \(tok)"
        }
        if !u.isEmpty {
            h["X-BBL-Client-ID"] = "slicer:\(u):sp00"
        }
        return h
    }

    public func adoptSession(
        accessToken: String,
        refreshToken: String = "",
        uid: String = "",
        email: String = "",
        name: String = ""
    ) {
        let clean = accessToken.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        let resolvedUid = uid.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? (Self.extractUidFromJwt(clean) ?? "")
            : uid.trimmingCharacters(in: .whitespacesAndNewlines)
        defaults.set(clean, forKey: Self.tokenKey)
        if !refreshToken.isEmpty {
            defaults.set(refreshToken.trimmingCharacters(in: .whitespacesAndNewlines), forKey: Self.refreshTokenKey)
        }
        if !resolvedUid.isEmpty {
            defaults.set(resolvedUid, forKey: Self.uidKey)
        }
        if !email.isEmpty {
            defaults.set(email.trimmingCharacters(in: .whitespacesAndNewlines), forKey: Self.emailKey)
        }
        if !name.isEmpty {
            defaults.set(name.trimmingCharacters(in: .whitespacesAndNewlines), forKey: Self.nameKey)
        }
    }

    public func login(email: String, password: String) async -> LoginResult {
        let cleanEmail = email.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanEmail.isEmpty else { return .error("Enter your Bambu Lab email address.") }
        guard !password.isEmpty else { return .error("Enter your password.") }

        var attempts: [[String: Any]] = [
            ["account": cleanEmail, "password": password],
        ]
        let secrets = BuildSecrets.shared
        if !secrets.bambuLoginAesKey.isEmpty,
           let enc1 = Self.aes128CbcBase64(password, key: secrets.bambuLoginAesKey, iv: secrets.bambuLoginAesIv)
        {
            attempts.append(["account": cleanEmail, "password": enc1, "encrypted": true])
        }
        if !secrets.bambuLoginAesKeyAlt.isEmpty,
           let enc2 = Self.aes128CbcBase64(password, key: secrets.bambuLoginAesKeyAlt, iv: secrets.bambuLoginAesIv)
        {
            attempts.append(["account": cleanEmail, "password": enc2, "encrypted": true])
        }

        var lastError = String(localized: "Bambu Lab sign-in failed.")
        for body in attempts {
            let res = await loginRequest(body: body, email: cleanEmail)
            switch res {
            case .signedIn(let access, let refresh, let u):
                adoptSession(accessToken: access, refreshToken: refresh, uid: u, email: cleanEmail)
                let finalUid = await resolveUidAndProfile()
                return .signedIn(accessToken: access, refreshToken: refresh, uid: finalUid)
            case .verifyCodeRequired, .tfaRequired, .captchaRequired:
                return res
            case .error(let msg):
                lastError = msg
                if MakerworldAPI.isNonRetryableLoginError(msg) {
                    return res
                }
            }
        }
        return .error(lastError)
    }

    public func sendEmailVerificationCode(email: String) async throws {
        let cleanEmail = email.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanEmail.isEmpty else {
            throw CloudClientError.message(String(localized: "Enter your email address."))
        }
        guard let url = URL(string: "\(apiHost)/v1/user-service/user/sendemail/code") else {
            throw CloudClientError.message(String(localized: "Invalid verification URL."))
        }
        var req = URLRequest(url: url, timeoutInterval: 20)
        req.httpMethod = "POST"
        req.setValue(Self.userAgent, forHTTPHeaderField: "User-Agent")
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.setValue("en-US", forHTTPHeaderField: "x-bbl-language")
        req.setValue(region != Self.regionChina ? "true" : "false", forHTTPHeaderField: "x-bbl-region-global")
        req.httpBody = try JSONSerialization.data(withJSONObject: ["email": cleanEmail, "type": "codeLogin"])
        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200...299).contains(code) else {
            throw CloudClientError.message(Self.extractErrorMessage(data: data, fallback: String(localized: "Failed to send verification code (HTTP \(code))")))
        }
    }

    public func loginWithCode(email: String, code: String) async -> LoginResult {
        let cleanEmail = email.trimmingCharacters(in: .whitespacesAndNewlines)
        let res = await loginRequest(body: ["account": cleanEmail, "code": code.trimmingCharacters(in: .whitespacesAndNewlines)], email: cleanEmail)
        if case .signedIn(let access, let refresh, let u) = res {
            adoptSession(accessToken: access, refreshToken: refresh, uid: u, email: cleanEmail)
            let finalUid = await resolveUidAndProfile()
            return .signedIn(accessToken: access, refreshToken: refresh, uid: finalUid)
        }
        return res
    }

    public func loginWithTfa(email: String, tfaKey: String, tfaCode: String) async -> LoginResult {
        guard let url = URL(string: "\(webHost)/api/sign-in/tfa") else {
            return .error("Invalid 2FA URL.")
        }
        do {
            var req = URLRequest(url: url, timeoutInterval: 20)
            req.httpMethod = "POST"
            req.setValue(Self.userAgent, forHTTPHeaderField: "User-Agent")
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.setValue("application/json", forHTTPHeaderField: "Accept")
            req.httpBody = try JSONSerialization.data(withJSONObject: [
                "tfaKey": tfaKey.trimmingCharacters(in: .whitespacesAndNewlines),
                "tfaCode": tfaCode.trimmingCharacters(in: .whitespacesAndNewlines),
            ])
            let (data, resp) = try await session.data(for: req)
            let http = resp as? HTTPURLResponse
            let statusCode = http?.statusCode ?? 0
            if let http, let fields = http.allHeaderFields as? [String: String], let respURL = http.url {
                let cookies = HTTPCookie.cookies(withResponseHeaderFields: fields, for: respURL)
                if let tok = cookies.first(where: { $0.name == "token" && !$0.value.isEmpty }) {
                    let ref = cookies.first(where: { $0.name == "refreshToken" })?.value ?? ""
                    adoptSession(accessToken: tok.value, refreshToken: ref, email: email)
                    let finalUid = await resolveUidAndProfile()
                    return .signedIn(accessToken: tok.value, refreshToken: ref, uid: finalUid)
                }
            }
            let parsed = parseLoginResponse(statusCode: statusCode, data: data, email: email)
            if case .signedIn(let access, let refresh, let u) = parsed {
                adoptSession(accessToken: access, refreshToken: refresh, uid: u, email: email)
                let finalUid = await resolveUidAndProfile()
                return .signedIn(accessToken: access, refreshToken: refresh, uid: finalUid)
            }
            return parsed
        } catch {
            return .error(error.localizedDescription)
        }
    }

    private func loginRequest(body: [String: Any], email: String) async -> LoginResult {
        guard let url = URL(string: "\(apiHost)/v1/user-service/user/login") else {
            return .error("Invalid Bambu sign-in URL.")
        }
        do {
            var req = URLRequest(url: url, timeoutInterval: 20)
            req.httpMethod = "POST"
            req.setValue(Self.userAgent, forHTTPHeaderField: "User-Agent")
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.setValue("application/json", forHTTPHeaderField: "Accept")
            req.setValue("en-US", forHTTPHeaderField: "x-bbl-language")
            req.setValue(region != Self.regionChina ? "true" : "false", forHTTPHeaderField: "x-bbl-region-global")
            req.httpBody = try JSONSerialization.data(withJSONObject: body)
            let (data, resp) = try await session.data(for: req)
            let statusCode = (resp as? HTTPURLResponse)?.statusCode ?? 0
            return parseLoginResponse(statusCode: statusCode, data: data, email: email)
        } catch {
            return .error(error.localizedDescription)
        }
    }

    private func parseLoginResponse(statusCode: Int, data: Data, email: String) -> LoginResult {
        do {
            let sess = try MakerworldAPI.parseBambuLoginResponse(statusCode: statusCode, data: data)
            return .signedIn(accessToken: sess.accessToken, refreshToken: sess.refreshToken, uid: sess.uid)
        } catch let err as ModelBrowserError {
            switch err {
            case .bambuVerificationRequired(let msg):
                return .verifyCodeRequired(email: email, message: msg)
            case .bambuTfaRequired(let tfaKey, let msg):
                return .tfaRequired(email: email, tfaKey: tfaKey, message: msg)
            case .bambuCaptchaRequired(let msg):
                return .captchaRequired(message: msg)
            case .message(let msg):
                return .error(msg)
            }
        } catch {
            return .error(error.localizedDescription)
        }
    }

    @discardableResult
    public func resolveUidAndProfile() async -> String {
        let token = accessToken
        guard !token.isEmpty else { return "" }
        var resolvedUid = uid.isEmpty ? (Self.extractUidFromJwt(token) ?? "") : uid
        if !resolvedUid.isEmpty && !displayName.isEmpty {
            defaults.set(resolvedUid, forKey: Self.uidKey)
            return resolvedUid
        }

        if let url = URL(string: "\(apiHost)/v1/user-service/my/profile") {
            var req = URLRequest(url: url, timeoutInterval: 15)
            req.httpMethod = "GET"
            for (k, v) in bblHeaders(token: token, userId: resolvedUid, includeContentType: false) {
                req.setValue(v, forHTTPHeaderField: k)
            }
            if let (data, resp) = try? await session.data(for: req),
               let code = (resp as? HTTPURLResponse)?.statusCode, (200...299).contains(code),
               let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
            {
                let u = ModelBrowserHTTP.stringValue(json["uidStr"]) ?? ModelBrowserHTTP.stringValue(json["uid"]) ?? ""
                let n = ModelBrowserHTTP.stringValue(json["name"]) ?? ModelBrowserHTTP.stringValue(json["handle"]) ?? ""
                let em = ModelBrowserHTTP.stringValue(json["email"]) ?? ModelBrowserHTTP.stringValue(json["account"]) ?? ""
                if !u.isEmpty { resolvedUid = u }
                if !resolvedUid.isEmpty { defaults.set(resolvedUid, forKey: Self.uidKey) }
                if !n.isEmpty { defaults.set(n, forKey: Self.nameKey) }
                if !em.isEmpty { defaults.set(em, forKey: Self.emailKey) }
            }
        }

        if resolvedUid.isEmpty, let url = URL(string: "\(apiHost)/v1/design-user-service/my/preference") {
            var req = URLRequest(url: url, timeoutInterval: 15)
            req.httpMethod = "GET"
            for (k, v) in bblHeaders(token: token, userId: "", includeContentType: false) {
                req.setValue(v, forHTTPHeaderField: k)
            }
            if let (data, resp) = try? await session.data(for: req),
               let code = (resp as? HTTPURLResponse)?.statusCode, (200...299).contains(code),
               let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
            {
                let u = ModelBrowserHTTP.stringValue(json["uid"]) ?? ""
                let n = ModelBrowserHTTP.stringValue(json["name"]) ?? ModelBrowserHTTP.stringValue(json["handle"]) ?? ""
                if !u.isEmpty && u != "0" { resolvedUid = u }
                if !resolvedUid.isEmpty { defaults.set(resolvedUid, forKey: Self.uidKey) }
                if !n.isEmpty && displayName.isEmpty { defaults.set(n, forKey: Self.nameKey) }
            }
        }
        return resolvedUid
    }

    public func listPrinters() async throws -> [CloudPrinter] {
        let token = accessToken
        guard !token.isEmpty else {
            throw CloudClientError.message(String(localized: "Not signed in to Bambu Lab Cloud"))
        }
        guard let url = URL(string: "\(apiHost)/v1/iot-service/api/user/bind") else {
            throw CloudClientError.message(String(localized: "Invalid Bambu bind URL"))
        }
        var req = URLRequest(url: url, timeoutInterval: 20)
        req.httpMethod = "GET"
        for (k, v) in bblHeaders(token: token, userId: uid, includeContentType: false) {
            req.setValue(v, forHTTPHeaderField: k)
        }
        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if code == 401 {
            throw CloudClientError.message(Self.authExpiredPrefix + String(localized: "Bambu Lab session expired. Sign in again."))
        }
        let bodyText = String(data: data, encoding: .utf8) ?? ""
        if code == 403 && !bodyText.lowercased().contains("cloudflare") {
            throw CloudClientError.message(Self.authExpiredPrefix + String(localized: "Bambu Lab rejected this session. Sign in again."))
        }
        guard (200...299).contains(code) else {
            throw CloudClientError.message(Self.extractErrorMessage(data: data, fallback: String(localized: "Could not load Bambu printers (HTTP \(code))")))
        }
        return try Self.parseBoundPrinters(data: data)
    }

    public static func isAuthFailure(_ message: String) -> Bool {
        let lower = message.lowercased()
        return message.hasPrefix(authExpiredPrefix) ||
            lower.contains("unauthorized") ||
            lower.contains("token expired") ||
            lower.contains("invalid token")
    }

    public func logout() {
        let token = accessToken
        defaults.removeObject(forKey: Self.tokenKey)
        defaults.removeObject(forKey: Self.refreshTokenKey)
        defaults.removeObject(forKey: Self.uidKey)
        defaults.removeObject(forKey: Self.nameKey)
        guard !token.isEmpty, let url = URL(string: "\(apiHost)/v1/user-service/my/logout") else { return }
        let hdrs = bblHeaders(token: token, userId: "")
        let sess = session
        Task.detached(priority: .utility) {
            var req = URLRequest(url: url, timeoutInterval: 10)
            req.httpMethod = "POST"
            for (k, v) in hdrs { req.setValue(v, forHTTPHeaderField: k) }
            req.httpBody = Data("{\"refreshtoken\":\"\"}".utf8)
            _ = try? await sess.data(for: req)
        }
    }

    // MARK: - Static Helpers

    public static func extractUidFromJwt(_ token: String) -> String? {
        let parts = token.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: ".")
        guard parts.count == 3 else { return nil }
        var b64 = String(parts[1]).replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        let rem = b64.count % 4
        if rem != 0 { b64 += String(repeating: "=", count: 4 - rem) }
        guard let data = Data(base64Encoded: b64),
              let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        else { return nil }
        let raw = (ModelBrowserHTTP.stringValue(json["username"])
            ?? ModelBrowserHTTP.stringValue(json["uid"])
            ?? ModelBrowserHTTP.stringValue(json["sub"]) ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let stripped = raw.hasPrefix("u_") ? String(raw.dropFirst(2)) : raw
        guard !stripped.isEmpty, stripped.allSatisfy(\.isNumber) else { return nil }
        return stripped
    }

    public static func normalizeBambuModelName(productName: String, modelName: String) -> String {
        let prod = productName.trimmingCharacters(in: .whitespacesAndNewlines)
        let code = modelName.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        switch code {
        case "BL-P001": return "Bambu Lab X1 Carbon"
        case "BL-P002": return "Bambu Lab X1"
        case "C11": return "Bambu Lab P1P"
        case "C12": return "Bambu Lab P1S"
        case "C13": return "Bambu Lab X1E"
        case "N1": return "Bambu Lab A1 mini"
        case "N2S": return "Bambu Lab A1"
        case "O1D": return "Bambu Lab H2D"
        case "O1S": return "Bambu Lab H2S"
        case "O1E": return "Bambu Lab H2D Pro"
        case "O1C", "O1C2": return "Bambu Lab H2C"
        case "N6": return "Bambu Lab X2D"
        case "N9": return "Bambu Lab A2L"
        case "N7", "P2S": return "Bambu Lab P2S"
        default:
            if !prod.isEmpty {
                return prod.lowercased().hasPrefix("bambu") ? prod : "Bambu Lab \(prod)"
            }
            let rawModel = modelName.trimmingCharacters(in: .whitespacesAndNewlines)
            if !rawModel.isEmpty {
                return rawModel.lowercased().hasPrefix("bambu") ? rawModel : "Bambu Lab \(rawModel)"
            }
            return "Bambu Lab"
        }
    }

    public static func parseBoundPrinters(data: Data) throws -> [CloudPrinter] {
        guard let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
            throw CloudClientError.message(String(localized: "Unexpected response from Bambu Lab Cloud"))
        }
        let msg = ModelBrowserHTTP.stringValue(root["message"]) ?? ""
        let err = ModelBrowserHTTP.stringValue(root["error"]) ?? ""
        if let code = ModelBrowserHTTP.intValue(root["code"]), code != 0, msg.lowercased() != "success" {
            throw CloudClientError.message(!err.isEmpty ? err : (!msg.isEmpty ? msg : String(localized: "Bambu Cloud error (\(code))")))
        }
        guard let devices = root["devices"] as? [[String: Any]] else { return [] }
        var out: [CloudPrinter] = []
        for d in devices {
            let devId = (ModelBrowserHTTP.stringValue(d["dev_id"]) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            guard !devId.isEmpty else { continue }
            let productName = ModelBrowserHTTP.stringValue(d["dev_product_name"]) ?? ""
            let modelCode = ModelBrowserHTTP.stringValue(d["dev_model_name"]) ?? ""
            let model = normalizeBambuModelName(productName: productName, modelName: modelCode)
            let rawName = (ModelBrowserHTTP.stringValue(d["name"]) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let online = (d["online"] as? Bool) ?? ((d["online"] as? NSNumber)?.boolValue ?? false)
            let accessCode = (ModelBrowserHTTP.stringValue(d["dev_access_code"]) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let nozzle: Float?
            if let num = d["nozzle_diameter"] as? NSNumber, num.floatValue > 0 {
                nozzle = num.floatValue
            } else if let str = d["nozzle_diameter"] as? String, let f = Float(str), f > 0 {
                nozzle = f
            } else {
                nozzle = nil
            }
            out.append(
                CloudPrinter(
                    id: devId,
                    name: rawName.isEmpty ? model : rawName,
                    model: model,
                    online: online,
                    provider: .bambu,
                    nozzleDiameter: nozzle,
                    accessCode: accessCode,
                    modelCode: modelCode
                )
            )
        }
        return out
    }

    static func extractErrorMessage(data: Data, fallback: String) -> String {
        guard let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
            return fallback
        }
        for k in ["message", "error", "msg"] {
            if let s = ModelBrowserHTTP.stringValue(json[k]), !s.isEmpty, s.lowercased() != "null" {
                return s
            }
        }
        return fallback
    }

    private static func aes128CbcBase64(_ plaintext: String, key: String, iv: String) -> String? {
        guard !key.isEmpty, !iv.isEmpty else { return nil }
        let data = Data(plaintext.utf8)
        let keyData = Data(key.utf8)
        let ivData = Data(iv.utf8)
        var outLength = 0
        let outCapacity = data.count + kCCBlockSizeAES128
        var outData = Data(count: outCapacity)
        let status: CCCryptorStatus = outData.withUnsafeMutableBytes { outBytes in
            data.withUnsafeBytes { inBytes in
                keyData.withUnsafeBytes { keyBytes in
                    ivData.withUnsafeBytes { ivBytes in
                        CCCrypt(
                            CCOperation(kCCEncrypt),
                            CCAlgorithm(kCCAlgorithmAES),
                            CCOptions(kCCOptionPKCS7Padding),
                            keyBytes.baseAddress, keyData.count,
                            ivBytes.baseAddress,
                            inBytes.baseAddress, data.count,
                            outBytes.baseAddress, outCapacity,
                            &outLength
                        )
                    }
                }
            }
        }
        guard status == kCCSuccess else { return nil }
        outData.removeSubrange(outLength..<outData.count)
        return outData.base64EncodedString()
    }
}

// MARK: - Bambu Cloud Live MQTT Manager

public final class BambuCloudMqttManager: @unchecked Sendable {
    private let lock = NSLock()
    private var running = false
    private var isConnected = false
    private var currentHost = ""
    private var currentUid = ""
    private var currentToken = ""
    private var subscribedSerials: Set<String> = []
    private var activeSerial: String?
    private var client: MqttWireClient?
    private var connectTask: Task<Void, Never>?
    private var pollTask: Task<Void, Never>?
    private var statuses: [String: PrintStatus] = [:]
    private var seq = 1

    public var onConnectionChange: (@Sendable (Bool) -> Void)?
    public var onStatusUpdate: (@Sendable (String, PrintStatus) -> Void)?
    public var onFilamentUpdate: (@Sendable (String, FilamentInfo) -> Void)?
    public var onCommandError: (@Sendable (String) -> Void)?

    public var connected: Bool { lock.withLock { isConnected } }

    public init() {}

    public func start(host: String, uid: String, accessToken: String, serials: [String] = []) {
        let cleanUid = uid.trimmingCharacters(in: .whitespacesAndNewlines)
        let strippedUid = cleanUid.hasPrefix("u_") ? String(cleanUid.dropFirst(2)) : cleanUid
        let cleanTok = accessToken.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !host.isEmpty, !strippedUid.isEmpty, !cleanTok.isEmpty else { return }

        let alreadyRunning: Bool = lock.withLock {
            for sn in serials where !sn.isEmpty { subscribedSerials.insert(sn) }
            if running && currentHost == host && currentUid == strippedUid && currentToken == cleanTok && client != nil {
                return true
            }
            return false
        }
        if alreadyRunning {
            if connected {
                Task.detached(priority: .utility) { [weak self] in await self?.applySubscriptions() }
            }
            return
        }

        stop(clearSubscriptions: false)
        lock.withLock {
            running = true
            currentHost = host
            currentUid = strippedUid
            currentToken = cleanTok
            for sn in serials where !sn.isEmpty { subscribedSerials.insert(sn) }
        }
        let task = Task<Void, Never>.detached(priority: .utility) { [weak self] in
            guard let self else { return }
            await self.runConnectLoop()
        }
        lock.withLock { connectTask = task }
    }

    public func setActiveSerial(_ serial: String?) {
        let clean = serial?.trimmingCharacters(in: .whitespacesAndNewlines)
        let target = (clean?.isEmpty == false) ? clean : nil
        lock.withLock {
            activeSerial = target
            if let target { subscribedSerials.insert(target) }
        }
        if let target, connected {
            Task.detached(priority: .utility) { [weak self] in
                await self?.subscribeOne(target)
                self?.sendPushAll(serial: target)
            }
        }
    }

    public func resetForNewPrint(serial: String, filename: String, totalLayers: Int, estimatedSeconds: Int?) {
        let updated: PrintStatus = lock.withLock {
            var s = statuses[serial] ?? PrintStatus()
            s.state = .printing
            s.filename = filename
            s.progress = 0
            s.currentLayer = 0
            s.totalLayer = max(1, totalLayers)
            s.remainingSec = estimatedSeconds
            s.live = true
            statuses[serial] = s
            return s
        }
        onStatusUpdate?(serial, updated)
    }

    private func runConnectLoop() async {
        let backoffs: [UInt64] = [3, 6, 12, 20, 30]
        var attempt = 0
        while !Task.isCancelled {
            let stillRunning = lock.withLock { running }
            guard stillRunning else { return }
            if await connectOnce() {
                return
            }
            let wait = backoffs[min(attempt, backoffs.count - 1)]
            attempt += 1
            try? await Task.sleep(for: .seconds(wait))
        }
    }

    private func connectOnce() async -> Bool {
        let (host, uid, token) = lock.withLock { (currentHost, currentUid, currentToken) }
        guard !host.isEmpty, !uid.isEmpty, !token.isEmpty else { return false }

        let oldClient = lock.withLock { () -> MqttWireClient? in
            let c = client
            client = nil
            isConnected = false
            return c
        }
        oldClient?.disconnect()

        let rndHex = String(UInt64.random(in: 1...UInt64.max), radix: 16)
        let mqtt = MqttWireClient(
            endpoint: .tlsVerified(host: host, port: BambuCloudClient.mqttPort),
            version: .v311,
            clientId: "u_\(uid)_\(rndHex)",
            username: "u_\(uid)",
            password: token,
            keepAlive: 60
        )
        mqtt.onMessage = { [weak self] msg in
            self?.handleIncoming(topic: msg.topic, raw: msg.text)
        }
        mqtt.onDisconnect = { [weak self] _ in
            guard let self else { return }
            let shouldReconnect = self.lock.withLock { () -> Bool in
                self.isConnected = false
                return self.running
            }
            self.onConnectionChange?(false)
            if shouldReconnect {
                let task = Task<Void, Never>.detached(priority: .utility) { [weak self] in
                    try? await Task.sleep(for: .seconds(3))
                    guard let self else { return }
                    await self.runConnectLoop()
                }
                self.lock.withLock { self.connectTask = task }
            }
        }
        lock.withLock { client = mqtt }

        do {
            try await mqtt.connect(timeoutSeconds: 12)
            lock.withLock { isConnected = true }
            onConnectionChange?(true)
            await applySubscriptions()
            startPeriodicPushAll()
            return true
        } catch {
            mqtt.disconnect()
            lock.withLock {
                if client === mqtt { client = nil }
                isConnected = false
            }
            onConnectionChange?(false)
            return false
        }
    }

    private func applySubscriptions() async {
        let serials = lock.withLock { Array(subscribedSerials) }
        for sn in serials {
            await subscribeOne(sn)
            sendPushAll(serial: sn)
        }
    }

    private func subscribeOne(_ serial: String) async {
        let c = lock.withLock { isConnected ? client : nil }
        guard let c, !serial.isEmpty else { return }
        try? await c.subscribe(topics: ["device/\(serial)/report"], timeoutSeconds: 8)
    }

    private func startPeriodicPushAll() {
        let prev = lock.withLock { pollTask }
        prev?.cancel()
        let task = Task.detached(priority: .utility) { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(60))
                guard let self else { break }
                let (alive, target) = self.lock.withLock { (self.running && self.isConnected, self.activeSerial) }
                if !alive { continue }
                if let target { self.sendPushAll(serial: target) }
            }
        }
        lock.withLock { pollTask = task }
    }

    private func handleIncoming(topic: String, raw: String) {
        let prefix = "device/"
        let suffix = "/report"
        guard topic.hasPrefix(prefix), topic.hasSuffix(suffix) else { return }
        let serial = String(topic.dropFirst(prefix.count).dropLast(suffix.count))
        guard !serial.isEmpty,
              let data = raw.data(using: .utf8),
              let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let pr = root["print"] as? [String: Any]
        else { return }

        if let err = Self.detectCommandRejection(pr) {
            onCommandError?(err)
        }
        if let fil = BambuLanMonitor.parseAmsFilament(pr) {
            onFilamentUpdate?(serial, fil)
        }
        let next: PrintStatus = lock.withLock {
            let base = statuses[serial] ?? PrintStatus()
            let merged = BambuLanMonitor.mergeStatus(base: base, pr: pr)
            statuses[serial] = merged
            return merged
        }
        onStatusUpdate?(serial, next)
    }

    private func nextSeq() -> String {
        lock.withLock {
            seq += 1
            return "\(seq)"
        }
    }

    private func publishRequest(serial: String, payload: [String: Any]) {
        let c = lock.withLock { isConnected ? client : nil }
        guard let c, !serial.isEmpty, let data = try? JSONSerialization.data(withJSONObject: payload) else { return }
        Task.detached(priority: .utility) {
            try? await c.publish(topic: "device/\(serial)/request", payload: data)
        }
    }

    private func sendPushAll(serial: String) {
        publishRequest(serial: serial, payload: [
            "pushing": ["sequence_id": nextSeq(), "command": "pushall", "version": 1, "push_target": 1],
        ])
    }

    private func publishPrintCmd(serial: String, cmd: String, param: String) {
        publishRequest(serial: serial, payload: [
            "print": ["sequence_id": nextSeq(), "command": cmd, "param": param],
        ])
    }

    public func pausePrint(serial: String) { publishPrintCmd(serial: serial, cmd: "pause", param: "") }
    public func resumePrint(serial: String) { publishPrintCmd(serial: serial, cmd: "resume", param: "") }
    public func stopPrint(serial: String) { publishPrintCmd(serial: serial, cmd: "stop", param: "") }

    public func setTemperature(serial: String, extruder: Int?, bed: Int?) {
        var lines: [String] = []
        if let extruder { lines.append("M104 S\(max(0, extruder))") }
        if let bed { lines.append("M140 S\(max(0, bed))") }
        guard !lines.isEmpty else { return }
        publishPrintCmd(serial: serial, cmd: "gcode_line", param: lines.joined(separator: "\n") + "\n")
    }

    public func setFanSpeed(serial: String, target: String, speed: Int) {
        let p = target == "fan" ? 1 : (target == "aux_fan" ? 2 : (target == "box_fan" ? 3 : 0))
        guard p > 0 else { return }
        publishPrintCmd(serial: serial, cmd: "gcode_line", param: "M106 P\(p) S\(min(255, max(0, speed)))\n")
    }

    public func setPrintSpeed(serial: String, mode: Int, percent: Int? = nil) {
        let lvl: Int
        if let p = percent {
            lvl = p <= 75 ? 1 : (p <= 112 ? 2 : (p <= 145 ? 3 : 4))
        } else {
            lvl = min(4, max(1, mode + 1))
        }
        publishPrintCmd(serial: serial, cmd: "print_speed", param: "\(lvl)")
    }

    public func setLight(serial: String, on: Bool) {
        publishRequest(serial: serial, payload: [
            "system": [
                "sequence_id": nextSeq(),
                "command": "ledctrl",
                "led_node": "chamber_light",
                "led_mode": on ? "on" : "off",
                "led_on_time": 500,
                "led_off_time": 500,
                "loop_times": 0,
                "interval_time": 0,
            ],
        ])
    }

    public func stop(clearSubscriptions: Bool = true) {
        let (ct, pt, c) = lock.withLock { () -> (Task<Void, Never>?, Task<Void, Never>?, MqttWireClient?) in
            running = false
            isConnected = false
            let out = (connectTask, pollTask, client)
            connectTask = nil
            pollTask = nil
            client = nil
            if clearSubscriptions {
                subscribedSerials.removeAll()
                activeSerial = nil
                statuses.removeAll()
            }
            return out
        }
        ct?.cancel()
        pt?.cancel()
        c?.disconnect()
        onConnectionChange?(false)
    }

    public static func detectCommandRejection(_ pr: [String: Any]) -> String? {
        let result = (ModelBrowserHTTP.stringValue(pr["result"]) ?? "").lowercased()
        guard result == "failed" || result == "fail" else { return nil }
        let reason = ModelBrowserHTTP.stringValue(pr["reason"]) ?? ""
        let errCode = (pr["err_code"] as? NSNumber)?.int64Value ?? 0
        if errCode == 0x05024007 || errCode == 0x05024009 ||
            reason.lowercased().contains("verify") || reason.lowercased().contains("auth")
        {
            return String(localized: "Printer firmware requires Bambu Authorization Control for cloud controls. Enable LAN Developer Mode for direct control.")
        }
        if !reason.isEmpty && reason.lowercased() != "success" {
            return String(localized: "Printer rejected command: \(reason)")
        }
        return nil
    }
}

// MARK: - Bambu Cloud Print Manager

public final class BambuCloudPrintManager: @unchecked Sendable {
    private let cloud: BambuCloudClient
    private let session: URLSession

    public init(cloud: BambuCloudClient = .shared) {
        self.cloud = cloud
        let cfg = URLSessionConfiguration.default
        cfg.timeoutIntervalForRequest = 60
        cfg.timeoutIntervalForResource = 240
        self.session = URLSession(configuration: cfg)
    }

    @discardableResult
    public func sendPrintJob(
        printer: ConnectedPrinter,
        gcodeURL: URL,
        slots: [PrintSlot],
        bedLeveling: Bool,
        estimatedSeconds: Int = 0,
        estimatedGrams: Float = 0,
        filamentInfo: FilamentInfo? = nil,
        onStatus: (@MainActor @Sendable (String) -> Void)? = nil
    ) async throws -> String {
        guard FileManager.default.fileExists(atPath: gcodeURL.path) else {
            throw LanPrinterError.message(String(localized: "Sliced file not found — please slice again."))
        }
        let token = cloud.accessToken
        guard !token.isEmpty else {
            throw LanPrinterError.message(String(localized: "Sign in to Bambu Lab Cloud to print on \(printer.name)."))
        }
        let serial = (printer.serial?.isEmpty == false ? printer.serial! : printer.id)
        guard !serial.isEmpty else {
            throw LanPrinterError.message(String(localized: "Printer serial number missing."))
        }

        let uid = await cloud.resolveUidAndProfile()
        let api = cloud.apiHost

        var baseName = gcodeURL.lastPathComponent
        for ext in [".gcode.3mf", ".gcode", ".gco", ".g", ".3mf"] {
            if baseName.lowercased().hasSuffix(ext) {
                baseName = String(baseName.dropLast(ext.count))
                break
            }
        }
        baseName = String(baseName.prefix(60)).trimmingCharacters(in: .whitespacesAndNewlines)
        if baseName.isEmpty { baseName = "SlicePilot_Print" }

        await onStatus?(String(localized: "Preparing 3MF package…"))
        let rawBytes = try Data(contentsOf: gcodeURL)
        guard !rawBytes.isEmpty else {
            throw LanPrinterError.message(String(localized: "Sliced G-code file is empty — please slice again."))
        }
        let modelCode = printer.modelCode.isEmpty ? "BL-P001" : printer.modelCode
        let nozzle = printer.nozzleDiameter ?? 0.4
        let sliceInfo = Self.buildSliceInfoXml(
            modelCode: modelCode,
            nozzleDiameter: nozzle,
            estimatedSeconds: estimatedSeconds,
            estimatedGrams: estimatedGrams,
            slots: slots,
            filamentInfo: filamentInfo
        )
        let configData = Self.buildMultiEntryZip([
            ("[Content_Types].xml", Data(Self.contentTypesXml.utf8)),
            ("_rels/.rels", Data(Self.relsXml.utf8)),
            ("3D/3dmodel.model", Data(Self.minimalModelXml.utf8)),
            ("Metadata/slice_info.config", Data(sliceInfo.utf8)),
        ])
        let mainData: Data
        if gcodeURL.lastPathComponent.lowercased().hasSuffix(".3mf") {
            mainData = rawBytes
        } else {
            let gcodeMd5 = Self.md5HexUpper(rawBytes)
            mainData = Self.buildMultiEntryZip([
                ("[Content_Types].xml", Data(Self.contentTypesXml.utf8)),
                ("_rels/.rels", Data(Self.relsXml.utf8)),
                ("3D/3dmodel.model", Data(Self.minimalModelXml.utf8)),
                ("Metadata/slice_info.config", Data(sliceInfo.utf8)),
                ("Metadata/plate_1.gcode", rawBytes),
                ("Metadata/plate_1.gcode.md5", Data(gcodeMd5.utf8)),
            ])
        }
        let mainMd5 = Self.md5HexUpper(mainData)

        // [A] Create project
        await onStatus?(String(localized: "Creating Bambu Cloud project…"))
        let project = try await createProject(api: api, token: token, uid: uid, name: baseName)

        // [B] Upload config 3MF (SigV2: omit Content-Type)
        await onStatus?(String(localized: "Uploading project metadata…"))
        try await s3Put(url: project.uploadUrl, data: configData)

        // [C/D] Notify + poll
        if !project.uploadTicket.isEmpty {
            try await notifyUpload(api: api, token: token, uid: uid, ticket: project.uploadTicket, originFileName: "\(baseName)_cfg.3mf")
            try await pollUpload(api: api, token: token, uid: uid, ticket: project.uploadTicket)
        }

        // [G] Request presigned S3 URL for full sliced 3MF
        await onStatus?(String(localized: "Uploading sliced file to Bambu Cloud…"))
        let modelSlot = "\(project.modelId)_\(project.profileId)_1.3mf"
        let mainS3Url = try await getUploadUrl(api: api, token: token, uid: uid, modelSlot: modelSlot)

        // [H] Upload full .gcode.3mf (SigV2: omit Content-Type)
        try await s3Put(url: mainS3Url, data: mainData)

        // [I] Register S3 URL + MD5 on project
        await onStatus?(String(localized: "Registering print job…"))
        try await patchProject(
            api: api,
            token: token,
            uid: uid,
            projectId: project.projectId,
            profileId: project.profileId,
            md5Upper: mainMd5,
            url: mainS3Url
        )

        // [J] Dispatch cloud task
        await onStatus?(String(localized: "Starting print on \(printer.name)…"))
        let bodyData = try Self.buildTaskBody(
            deviceId: serial,
            modelId: project.modelId,
            profileId: project.profileId,
            title: baseName,
            slots: slots,
            bedLeveling: bedLeveling
        )
        return try await createTask(api: api, token: token, uid: uid, body: bodyData)
    }

    private struct ProjectInfo {
        let projectId: String
        let modelId: String
        let profileId: String
        let uploadUrl: String
        let uploadTicket: String
    }

    private func createProject(api: String, token: String, uid: String, name: String) async throws -> ProjectInfo {
        guard let url = URL(string: "\(api)/v1/iot-service/api/user/project") else {
            throw LanPrinterError.message(String(localized: "Invalid Bambu project URL."))
        }
        var req = URLRequest(url: url, timeoutInterval: 30)
        req.httpMethod = "POST"
        for (k, v) in cloud.bblHeaders(token: token, userId: uid) { req.setValue(v, forHTTPHeaderField: k) }
        req.httpBody = try JSONSerialization.data(withJSONObject: ["name": name])
        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200...299).contains(code) else {
            throw LanPrinterError.message(BambuCloudClient.extractErrorMessage(data: data, fallback: String(localized: "Could not create Bambu Cloud project (HTTP \(code))")))
        }
        guard let j = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
            throw LanPrinterError.message(String(localized: "Invalid response creating Bambu project."))
        }
        let pid = ModelBrowserHTTP.stringValue(j["project_id"]) ?? ""
        let mid = ModelBrowserHTTP.stringValue(j["model_id"]) ?? ""
        let prof = ModelBrowserHTTP.stringValue(j["profile_id"]) ?? ""
        let upUrl = ModelBrowserHTTP.stringValue(j["upload_url"]) ?? ""
        let tkt = ModelBrowserHTTP.stringValue(j["upload_ticket"]) ?? ""
        guard !pid.isEmpty, !upUrl.isEmpty else {
            throw LanPrinterError.message(String(localized: "Bambu Cloud did not return an upload URL for this project."))
        }
        return ProjectInfo(projectId: pid, modelId: mid, profileId: prof, uploadUrl: upUrl, uploadTicket: tkt)
    }

    private func s3Put(url urlString: String, data: Data) async throws {
        guard let url = URL(string: urlString) else {
            throw LanPrinterError.message(String(localized: "Invalid Bambu S3 upload URL."))
        }
        var req = URLRequest(url: url, timeoutInterval: 180)
        req.httpMethod = "PUT"
        // Do NOT set Content-Type: Bambu's SigV2 presigner signs an empty Content-Type.
        let (respData, resp) = try await session.upload(for: req, from: data)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200...299).contains(code) else {
            let err = String(data: respData, encoding: .utf8)?.prefix(160) ?? ""
            throw LanPrinterError.message(String(localized: "Bambu Cloud upload failed (HTTP \(code))\(err.isEmpty ? "" : ": \(err)")"))
        }
    }

    private func notifyUpload(api: String, token: String, uid: String, ticket: String, originFileName: String) async throws {
        guard let url = URL(string: "\(api)/v1/iot-service/api/user/notification") else { return }
        var req = URLRequest(url: url, timeoutInterval: 30)
        req.httpMethod = "PUT"
        for (k, v) in cloud.bblHeaders(token: token, userId: uid) { req.setValue(v, forHTTPHeaderField: k) }
        req.httpBody = try JSONSerialization.data(withJSONObject: [
            "upload": ["origin_file_name": originFileName, "ticket": ticket],
        ])
        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200...299).contains(code) else {
            throw LanPrinterError.message(BambuCloudClient.extractErrorMessage(data: data, fallback: String(localized: "Bambu upload notification failed (HTTP \(code))")))
        }
    }

    private func pollUpload(api: String, token: String, uid: String, ticket: String) async throws {
        let encoded = ticket.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? ticket
        guard let url = URL(string: "\(api)/v1/iot-service/api/user/notification?action=upload&ticket=\(encoded)") else { return }
        for _ in 0..<20 {
            var req = URLRequest(url: url, timeoutInterval: 20)
            req.httpMethod = "GET"
            for (k, v) in cloud.bblHeaders(token: token, userId: uid, includeContentType: false) { req.setValue(v, forHTTPHeaderField: k) }
            if let (data, resp) = try? await session.data(for: req),
               let code = (resp as? HTTPURLResponse)?.statusCode, (200...299).contains(code),
               let j = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
            {
                let msg = (ModelBrowserHTTP.stringValue(j["message"]) ?? "").lowercased()
                if msg == "success" { return }
                if !msg.isEmpty && msg != "running" {
                    throw LanPrinterError.message(String(localized: "Bambu Cloud upload processing failed: \(msg)"))
                }
            }
            try await Task.sleep(for: .milliseconds(500))
        }
        throw LanPrinterError.message(String(localized: "Timed out waiting for Bambu Cloud to process the uploaded file."))
    }

    private func getUploadUrl(api: String, token: String, uid: String, modelSlot: String) async throws -> String {
        let encoded = modelSlot.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? modelSlot
        guard let url = URL(string: "\(api)/v1/iot-service/api/user/upload?models=\(encoded)") else {
            throw LanPrinterError.message(String(localized: "Invalid upload slot URL."))
        }
        var req = URLRequest(url: url, timeoutInterval: 25)
        req.httpMethod = "GET"
        for (k, v) in cloud.bblHeaders(token: token, userId: uid, includeContentType: false) { req.setValue(v, forHTTPHeaderField: k) }
        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200...299).contains(code) else {
            throw LanPrinterError.message(BambuCloudClient.extractErrorMessage(data: data, fallback: String(localized: "Could not request Bambu upload slot (HTTP \(code))")))
        }
        guard let j = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let urls = j["urls"] as? [[String: Any]],
              let first = urls.first?["url"] as? String, !first.isEmpty
        else {
            throw LanPrinterError.message(String(localized: "Bambu Cloud did not return a file upload URL."))
        }
        return first
    }

    private func patchProject(api: String, token: String, uid: String, projectId: String, profileId: String, md5Upper: String, url fileUrl: String) async throws {
        guard let url = URL(string: "\(api)/v1/iot-service/api/user/project/\(projectId)") else { return }
        var req = URLRequest(url: url, timeoutInterval: 30)
        req.httpMethod = "PATCH"
        for (k, v) in cloud.bblHeaders(token: token, userId: uid) { req.setValue(v, forHTTPHeaderField: k) }
        req.httpBody = try JSONSerialization.data(withJSONObject: [
            "profile_id": profileId,
            "profile_print_3mf": [
                ["md5": md5Upper, "plate_idx": 1, "url": fileUrl],
            ],
        ])
        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200...299).contains(code) else {
            throw LanPrinterError.message(BambuCloudClient.extractErrorMessage(data: data, fallback: String(localized: "Failed to register print file (HTTP \(code))")))
        }
    }

    private func createTask(api: String, token: String, uid: String, body: Data) async throws -> String {
        guard let url = URL(string: "\(api)/v1/user-service/my/task") else {
            throw LanPrinterError.message(String(localized: "Invalid Bambu task URL."))
        }
        var req = URLRequest(url: url, timeoutInterval: 60)
        req.httpMethod = "POST"
        for (k, v) in cloud.bblHeaders(token: token, userId: uid) { req.setValue(v, forHTTPHeaderField: k) }
        req.httpBody = body
        let (data, resp) = try await session.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if code == 403 {
            throw LanPrinterError.message(String(localized: "Bambu Cloud rejected the remote print start (HTTP 403). Newer Bambu firmware with Authorization Control requires Bambu Connect or LAN-Only Developer Mode."))
        }
        guard (200...299).contains(code) else {
            throw LanPrinterError.message(BambuCloudClient.extractErrorMessage(data: data, fallback: String(localized: "Bambu Cloud could not start the print (HTTP \(code))")))
        }
        if let j = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
           let idStr = ModelBrowserHTTP.stringValue(j["id"]), !idStr.isEmpty
        {
            return idStr
        }
        return "0"
    }

    // MARK: - Packaging & Payload Builders

    private static let contentTypesXml =
        """
        <?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/><Default Extension="gcode" ContentType="text/x.gcode"/><Default Extension="config" ContentType="text/xml"/><Default Extension="md5" ContentType="text/plain"/></Types>
        """
    private static let relsXml =
        """
        <?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Target="/3D/3dmodel.model" Id="rel-1" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"/></Relationships>
        """
    private static let minimalModelXml =
        """
        <?xml version="1.0" encoding="UTF-8"?><model unit="millimeter" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02"><resources/><build/></model>
        """

    public static func isAuthorizationControlError(_ message: String?) -> Bool {
        guard let message, !message.isEmpty else { return false }
        let lower = message.lowercased()
        return lower.contains("authorization control") || lower.contains("bambu connect") || lower.contains("http 403")
    }

    private static func sanitizeBaseName(_ rawName: String) -> String {
        var name = rawName
        for ext in [".gcode.3mf", ".gcode", ".gco", ".g", ".3mf"] {
            if name.lowercased().hasSuffix(ext) {
                name = String(name.dropLast(ext.count))
                break
            }
        }
        name = String(name.prefix(60)).trimmingCharacters(in: .whitespacesAndNewlines)
        return name.isEmpty ? "SlicePilot_Print" : name
    }

    private static func escapeXmlAttr(_ raw: String) -> String {
        raw
            .replacingOccurrences(of: "&", with: "&amp;")
            .replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;")
            .replacingOccurrences(of: "\"", with: "&quot;")
            .replacingOccurrences(of: "'", with: "&apos;")
    }

    private static func normalizeHexColor(_ raw: String?) -> String {
        let cleaned = (raw ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "#", with: "")
            .uppercased()
        let isHex = cleaned.unicodeScalars.allSatisfy {
            (48...57).contains($0.value) || (65...70).contains($0.value)
        }
        if cleaned.count == 6 && isHex { return "#\(cleaned)" }
        if cleaned.count == 8 && isHex { return "#\(cleaned.prefix(6))" }
        return "#FFFFFF"
    }

    private static func normalizeFilamentType(_ raw: String?) -> String {
        let first = (raw ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            .split(separator: " ", maxSplits: 1).first.map(String.init) ?? ""
        return first.isEmpty ? "PLA" : String(first.prefix(16))
    }

    /// Exports a sliced `.gcode` (or copies an existing `.3mf`) as a Bambu-formatted `.gcode.3mf`
    /// ready for Bambu Connect or Bambu Studio.
    public static func exportGcode3mf(
        gcodeURL: URL,
        baseName: String? = nil,
        modelCode: String = "BL-P001",
        nozzleDiameter: Float = 0.4,
        estimatedSeconds: Int = 0,
        estimatedGrams: Float = 0,
        slots: [PrintSlot] = [],
        filamentInfo: FilamentInfo? = nil
    ) throws -> URL {
        let cleanBase = sanitizeBaseName(baseName ?? gcodeURL.lastPathComponent)
        let exportDir = FileManager.default.temporaryDirectory.appendingPathComponent("bambu_exports", isDirectory: true)
        try FileManager.default.createDirectory(at: exportDir, withIntermediateDirectories: true)
        let target = exportDir.appendingPathComponent("\(cleanBase).gcode.3mf")
        if gcodeURL.lastPathComponent.lowercased().hasSuffix(".3mf") {
            if FileManager.default.fileExists(atPath: target.path) {
                try FileManager.default.removeItem(at: target)
            }
            try FileManager.default.copyItem(at: gcodeURL, to: target)
            return target
        }
        let rawBytes = try Data(contentsOf: gcodeURL)
        guard !rawBytes.isEmpty else {
            throw LanPrinterError.message(String(localized: "Sliced G-code file is empty — please slice again."))
        }
        let sliceInfo = buildSliceInfoXml(
            modelCode: modelCode,
            nozzleDiameter: nozzleDiameter,
            estimatedSeconds: estimatedSeconds,
            estimatedGrams: estimatedGrams,
            slots: slots,
            filamentInfo: filamentInfo
        )
        let gcodeMd5 = md5HexUpper(rawBytes)
        let zipData = buildMultiEntryZip([
            ("[Content_Types].xml", Data(contentTypesXml.utf8)),
            ("_rels/.rels", Data(relsXml.utf8)),
            ("3D/3dmodel.model", Data(minimalModelXml.utf8)),
            ("Metadata/slice_info.config", Data(sliceInfo.utf8)),
            ("Metadata/plate_1.gcode", rawBytes),
            ("Metadata/plate_1.gcode.md5", Data(gcodeMd5.utf8)),
        ])
        try zipData.write(to: target, options: .atomic)
        return target
    }

    static func buildSliceInfoXml(
        modelCode: String,
        nozzleDiameter: Float,
        estimatedSeconds: Int,
        estimatedGrams: Float = 0,
        slots: [PrintSlot] = [],
        filamentInfo: FilamentInfo? = nil
    ) -> String {
        let locale = Locale(identifier: "en_US_POSIX")
        let cleanModel = escapeXmlAttr(modelCode.isEmpty ? "BL-P001" : modelCode)
        let nozzleStr = String(format: "%.1f", locale: locale, nozzleDiameter > 0 ? nozzleDiameter : 0.4)
        let pred = max(0, estimatedSeconds)
        let totalGrams = max(0, estimatedGrams)
        let gramsStr = String(format: "%.2f", locale: locale, totalGrams)

        var seen = Set<Int>()
        let orderedSlots = slots.sorted { $0.t < $1.t }.filter { seen.insert($0.t).inserted }
        var filamentsXml = ""
        if !orderedSlots.isEmpty {
            let perSlotStr = String(format: "%.2f", locale: locale, totalGrams / Float(orderedSlots.count))
            for slot in orderedSlots {
                let tray = filamentInfo?.trays.first { $0.canvasId == slot.canvasId && $0.trayId == slot.trayId }
                let rawType = (tray?.type.isEmpty == false ? tray?.type : tray?.name) ?? filamentInfo?.name
                let type = escapeXmlAttr(normalizeFilamentType(rawType))
                let color = normalizeHexColor(tray?.colorHex ?? filamentInfo?.colorHex)
                filamentsXml += "<filament id=\"\(slot.t + 1)\" type=\"\(type)\" color=\"\(color)\" used_m=\"0.00\" used_g=\"\(perSlotStr)\"/>"
            }
        } else {
            let type = escapeXmlAttr(normalizeFilamentType(filamentInfo?.name))
            let color = normalizeHexColor(filamentInfo?.colorHex)
            filamentsXml = "<filament id=\"1\" type=\"\(type)\" color=\"\(color)\" used_m=\"0.00\" used_g=\"\(gramsStr)\"/>"
        }

        return """
        <?xml version="1.0" encoding="UTF-8"?><config><header><header_item key="X-BBL-Client-Type" value="slicer"/><header_item key="X-BBL-Client-Version" value="\(BambuCloudClient.clientVersion)"/></header><plate><metadata key="index" value="1"/><metadata key="printer_model_id" value="\(cleanModel)"/><metadata key="nozzle_diameters" value="\(nozzleStr)"/><metadata key="prediction" value="\(pred)"/><metadata key="weight" value="\(gramsStr)"/>\(filamentsXml)</plate></config>
        """
    }

    static func buildTaskBody(
        deviceId: String,
        modelId: String,
        profileId: String,
        title: String,
        slots: [PrintSlot],
        bedLeveling: Bool
    ) throws -> Data {
        let useAms = !slots.isEmpty
        var body: [String: Any] = [
            "amsDetailMapping": [] as [Any],
            "autoBedLeveling": bedLeveling ? 1 : 0,
            "bedLeveling": bedLeveling,
            "bedType": "auto",
            "cfg": "0",
            "cover": "",
            "deviceId": deviceId,
            "extrudeCaliFlag": 0,
            "filamentSettingIds": [] as [Any],
            "flowCali": false,
            "layerInspect": false,
            "mode": "cloud_file",
            "modelId": modelId,
            "nozzleInfos": [] as [Any],
            "nozzleOffsetCali": 0,
            "oriModelId": "",
            "oriProfileId": 0,
            "plateIndex": 1,
            "profileId": Int64(profileId.trimmingCharacters(in: .whitespacesAndNewlines)) ?? 0,
            "sequence_id": "20001",
            "timelapse": false,
            "title": title,
            "useAms": useAms,
            "vibrationCali": false,
        ]
        if useAms {
            let maxTool = (slots.map(\.t).max() ?? 0) + 1
            var amsMap = Array(repeating: -1, count: maxTool)
            var amsMap2: [[String: Int]] = Array(repeating: ["amsId": 255, "slotId": 0], count: maxTool)
            for s in slots where s.t >= 0 && s.t < maxTool {
                amsMap[s.t] = s.canvasId * 4 + s.trayId
                amsMap2[s.t] = ["amsId": s.canvasId, "slotId": s.trayId]
            }
            body["amsMapping"] = amsMap
            body["amsMapping2"] = amsMap2
        }
        return try JSONSerialization.data(withJSONObject: body)
    }

    static func md5HexUpper(_ data: Data) -> String {
        Insecure.MD5.hash(data: data).map { String(format: "%02X", $0) }.joined()
    }

    static func buildMultiEntryZip(_ entries: [(String, Data)]) -> Data {
        func appendU16(_ v: UInt16, to d: inout Data) {
            var le = v.littleEndian
            d.append(Data(bytes: &le, count: 2))
        }
        func appendU32(_ v: UInt32, to d: inout Data) {
            var le = v.littleEndian
            d.append(Data(bytes: &le, count: 4))
        }

        var out = Data()
        var cd = Data()
        for (name, content) in entries {
            let nameData = Data(name.utf8)
            let crc: UInt32 = content.withUnsafeBytes { ptr in
                guard let base = ptr.baseAddress else { return 0 }
                return UInt32(zlib.crc32(0, base.assumingMemoryBound(to: Bytef.self), uInt(content.count)))
            }
            let size = UInt32(content.count)
            let localOffset = UInt32(out.count)

            appendU32(0x04034B50, to: &out)
            appendU16(20, to: &out)
            appendU16(0, to: &out)
            appendU16(0, to: &out)
            appendU16(0, to: &out)
            appendU16(0, to: &out)
            appendU32(crc, to: &out)
            appendU32(size, to: &out)
            appendU32(size, to: &out)
            appendU16(UInt16(nameData.count), to: &out)
            appendU16(0, to: &out)
            out.append(nameData)
            out.append(content)

            appendU32(0x02014B50, to: &cd)
            appendU16(20, to: &cd)
            appendU16(20, to: &cd)
            appendU16(0, to: &cd)
            appendU16(0, to: &cd)
            appendU16(0, to: &cd)
            appendU16(0, to: &cd)
            appendU32(crc, to: &cd)
            appendU32(size, to: &cd)
            appendU32(size, to: &cd)
            appendU16(UInt16(nameData.count), to: &cd)
            appendU16(0, to: &cd)
            appendU16(0, to: &cd)
            appendU16(0, to: &cd)
            appendU16(0, to: &cd)
            appendU32(0, to: &cd)
            appendU32(localOffset, to: &cd)
            cd.append(nameData)
        }

        let cdOffset = UInt32(out.count)
        let cdSize = UInt32(cd.count)
        out.append(cd)
        appendU32(0x06054B50, to: &out)
        appendU16(0, to: &out)
        appendU16(0, to: &out)
        appendU16(UInt16(entries.count), to: &out)
        appendU16(UInt16(entries.count), to: &out)
        appendU32(cdSize, to: &out)
        appendU32(cdOffset, to: &out)
        appendU16(0, to: &out)
        return out
    }
}
