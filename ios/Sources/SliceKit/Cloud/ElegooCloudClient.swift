//
//  ElegooCloudClient.swift
//
//  Phase 5.2 port of `android/cloud-auth/.../CloudAuthClient.kt`, `CloudEmailCodeLogin.kt`,
//  `CloudLoginData.kt`, and `android/app/.../cloud/ElegooCloudClient.kt`.
//

import CommonCrypto
import Foundation
import Security

public struct CloudPrinter: Hashable, Identifiable, Sendable {
    public let id: String
    public let name: String
    public let model: String
    public let online: Bool
    public let provider: CloudProvider
    public let nozzleDiameter: Float?
    public let accessCode: String
    public let modelCode: String

    public init(
        id: String,
        name: String,
        model: String,
        online: Bool,
        provider: CloudProvider = .elegoo,
        nozzleDiameter: Float? = nil,
        accessCode: String = "",
        modelCode: String = ""
    ) {
        self.id = id
        self.name = name
        self.model = model
        self.online = online
        self.provider = provider
        self.nozzleDiameter = nozzleDiameter
        self.accessCode = accessCode
        self.modelCode = modelCode
    }

    public func toConnectedPrinter() -> ConnectedPrinter {
        ConnectedPrinter(
            id: id,
            name: name.isEmpty ? model : name,
            model: model,
            online: online,
            isLocal: false,
            ip: nil,
            serial: id,
            cloudProvider: provider,
            nozzleDiameter: nozzleDiameter,
            modelCode: modelCode
        )
    }
}

public struct CloudUser: Hashable, Sendable {
    public let nickname: String
    public let email: String
    public let region: String

    public init(nickname: String, email: String, region: String) {
        self.nickname = nickname
        self.email = email
        self.region = region
    }
}

public struct AgoraCredential: Hashable, Sendable {
    public let userId: String
    public let rtmUserId: String
    public let rtmToken: String
    public let rtcToken: String?
    public let rtcUserId: Int?

    public init(
        userId: String,
        rtmUserId: String,
        rtmToken: String,
        rtcToken: String? = nil,
        rtcUserId: Int? = nil
    ) {
        self.userId = userId
        self.rtmUserId = rtmUserId
        self.rtmToken = rtmToken
        self.rtcToken = rtcToken
        self.rtcUserId = rtcUserId
    }
}

public struct CloudMqttConfig: Hashable, Sendable {
    public let scheme: String
    public let host: String
    public let port: Int
    public let path: String
    public let clientId: String
    public let username: String
    public let password: String
    public let topicFilters: [String]

    public var webSocketURL: URL? {
        var normalizedPath = path.trimmingCharacters(in: .whitespacesAndNewlines)
        if normalizedPath.isEmpty { normalizedPath = "/mqtt" }
        if !normalizedPath.hasPrefix("/") { normalizedPath = "/\(normalizedPath)" }
        return URL(string: "\(scheme)://\(host):\(port)\(normalizedPath)")
    }

    public init(
        scheme: String = "wss",
        host: String,
        port: Int = 8085,
        path: String = "/mqtt",
        clientId: String,
        username: String,
        password: String,
        topicFilters: [String]
    ) {
        self.scheme = scheme
        self.host = host
        self.port = port
        self.path = path
        self.clientId = clientId
        self.username = username
        self.password = password
        self.topicFilters = topicFilters
    }
}

public enum CloudClientError: LocalizedError {
    case message(String)

    public var errorDescription: String? {
        switch self {
        case .message(let m): m
        }
    }
}

/// Elegoo's federated social sign-in (FAC) URL builder & callback parser
/// (`android/cloud-auth/.../CloudSocialLogin.kt`).
public enum CloudSocialLogin {
    public static let callbackScheme = "world.yemyat.slicepilot"
    public static let socialHost = "social"
    public static let providerGoogle = "google"
    public static let providerFacebook = "facebook"
    public static let redirectPath = "/fac/api/auth/redirect"
    public static let tokenPath = "/account-auth/third-party/fac"

    public static let providers: Set<String> = [providerGoogle, providerFacebook]

    public static func normalizeProvider(_ provider: String) -> String {
        provider.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    }

    public static func isSupported(_ provider: String) -> Bool {
        providers.contains(normalizeProvider(provider))
    }

    public static func callbackURLString(provider: String = providerGoogle) -> String {
        "\(callbackScheme)://\(socialHost)/\(normalizeProvider(provider))"
    }

    /// URL to open in `ASWebAuthenticationSession` to begin Google/Facebook sign-in through Elegoo's FAC.
    public static func redirectURL(apiBase: String, clientId: String, provider: String = providerGoogle) -> URL? {
        let norm = normalizeProvider(provider)
        guard isSupported(norm), !apiBase.isEmpty, !clientId.isEmpty else { return nil }
        let returnTo = ModelBrowserHTTP.urlEncode(callbackURLString(provider: norm))
        let urlStr = "\(apiBase)\(redirectPath)/\(norm)?return_to=\(returnTo)&callback=\(returnTo)&source=\(ModelBrowserHTTP.urlEncode(clientId))"
        return URL(string: urlStr)
    }

    /// Extracts the one-shot provider token from `world.yemyat.slicepilot://social/google?token=...`.
    public static func token(from url: URL) -> String? {
        queryValue(in: url, keys: ["token", "facToken", "accessToken", "access_token"])
    }

    /// Extracts an error description from the callback URL when Google/Elegoo refused sign-in.
    public static func error(from url: URL) -> String? {
        queryValue(in: url, keys: ["errorDescription", "error_description", "error", "msg"])
    }

    private static func queryValue(in url: URL, keys: [String]) -> String? {
        guard let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems else { return nil }
        let wanted = Set(keys.map { $0.lowercased() })
        for item in items {
            if wanted.contains(item.name.lowercased()),
               let val = item.value?.trimmingCharacters(in: .whitespacesAndNewlines),
               !val.isEmpty
            {
                return val
            }
        }
        return nil
    }
}

/// Elegoo Cloud REST + authentication client (global & China gateways).
/// Endpoints and client credentials come from `BuildSecrets.shared` (generated from
/// `secrets/build.properties`); nothing secret lives in source.
public final class ElegooCloudClient: @unchecked Sendable {
    public static let shared = ElegooCloudClient()

    private let defaults: UserDefaults
    private let secrets: BuildSecrets
    private let lock = NSLock()

    private let accountApi = "/api/v1/account-center-server"
    private let deviceApi = "/api/v1/device-management-server"
    private let deviceServerApi = "/api/v1/device-server"

    private static let kRegion = "elegoo_cloud.region"
    private static let kAccessToken = "elegoo_cloud.access_token"
    private static let kRefreshToken = "elegoo_cloud.refresh_token"
    private static let kTokenClientId = "elegoo_cloud.token_client_id"
    private static let kAccessExpire = "elegoo_cloud.access_token_expire"
    private static let kUserId = "elegoo_cloud.user_id"
    private static let kNickname = "elegoo_cloud.nickname"
    private static let kEmail = "elegoo_cloud.email"

    public init(defaults: UserDefaults = .standard, secrets: BuildSecrets = .shared) {
        self.defaults = defaults
        self.secrets = secrets
    }

    public var region: String {
        get { defaults.string(forKey: Self.kRegion) ?? "global" }
        set { defaults.set(newValue, forKey: Self.kRegion) }
    }

    public var isConfigured: Bool {
        !gateway.isEmpty && !secrets.cloudClientId.isEmpty
    }

    /// Google sign-in is configured for the international region only (`CloudAuthClient.kt:285`).
    public var socialSignInSupported: Bool {
        region != "china" && isConfigured
    }

    /// Which clientId slot the stored session lives in: "current", "legacy" (minted before the
    /// move off Matrix's slot, so a Matrix sign-in still evicts it) or "unknown" (Android
    /// `CloudSessionClientId.slotOf`).
    public func sessionClientSlot() -> String {
        let stored = (tokenClientId ?? "").trimmingCharacters(in: .whitespaces)
        if stored.isEmpty { return "unknown" }
        return stored == activeClientId.trimmingCharacters(in: .whitespaces) ? "current" : "legacy"
    }

    /// Effective Elegoo Cloud clientId (Remote Config override if set, else BuildSecrets default).
    private var activeClientId: String {
        FirebaseTelemetry.elegooClientId(default: secrets.cloudClientId)
    }

    public func socialSignInURL(provider: String = CloudSocialLogin.providerGoogle) -> URL? {
        guard socialSignInSupported else { return nil }
        return CloudSocialLogin.redirectURL(apiBase: gateway + accountApi, clientId: activeClientId, provider: provider)
    }

    /// Exchanges the one-shot Elegoo FAC provider token for a normal cloud session (`CloudAuthClient.kt:297`).
    public func loginWithSocial(provider: String = CloudSocialLogin.providerGoogle, providerToken: String) async throws -> CloudUser {
        guard isConfigured else {
            throw CloudClientError.message(String(localized: "Cloud gateway not configured in this build."))
        }
        let norm = CloudSocialLogin.normalizeProvider(provider)
        guard CloudSocialLogin.isSupported(norm) else {
            throw CloudClientError.message(String(localized: "Unsupported sign-in provider: \(provider)"))
        }
        let cleanToken = providerToken.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanToken.isEmpty else {
            throw CloudClientError.message(String(localized: "Sign-in didn't return a token. Please try again."))
        }
        let resp = try await postJSON(
            path: accountApi + CloudSocialLogin.tokenPath,
            body: [
                "token": cleanToken,
                "clientId": activeClientId,
            ],
            authed: false
        )
        guard Self.isSuccess(resp) else {
            throw CloudClientError.message(
                Self.friendlyLoginError(
                    msg: resp["msg"] as? String ?? "",
                    code: ModelBrowserHTTP.intValue(resp["code"]) ?? -1
                )
            )
        }
        try storeLoginResponse(resp, fallbackEmail: "")
        return CloudUser(nickname: nickname, email: email, region: region)
    }

    public var gateway: String {
        region == "china" ? secrets.cloudGatewayChina : secrets.cloudGatewayGlobal
    }

    public private(set) var accessToken: String? {
        get { defaults.string(forKey: Self.kAccessToken) }
        set { defaults.set(newValue, forKey: Self.kAccessToken) }
    }

    public private(set) var refreshToken: String? {
        get { defaults.string(forKey: Self.kRefreshToken) }
        set { defaults.set(newValue, forKey: Self.kRefreshToken) }
    }

    public private(set) var tokenClientId: String? {
        get { defaults.string(forKey: Self.kTokenClientId) }
        set {
            if let v = newValue, !v.isEmpty {
                defaults.set(v, forKey: Self.kTokenClientId)
            } else {
                defaults.removeObject(forKey: Self.kTokenClientId)
            }
        }
    }

    public var userId: String {
        get { defaults.string(forKey: Self.kUserId) ?? "" }
        set { defaults.set(newValue, forKey: Self.kUserId) }
    }

    public private(set) var nickname: String {
        get { defaults.string(forKey: Self.kNickname) ?? "" }
        set { defaults.set(newValue, forKey: Self.kNickname) }
    }

    public private(set) var email: String {
        get { defaults.string(forKey: Self.kEmail) ?? "" }
        set { defaults.set(newValue, forKey: Self.kEmail) }
    }

    public var isLoggedIn: Bool {
        guard let t = accessToken else { return false }
        return !t.isEmpty
    }

    private var accessTokenExpire: Int64 {
        get { Int64(defaults.integer(forKey: Self.kAccessExpire)) }
        set { defaults.set(Int(newValue), forKey: Self.kAccessExpire) }
    }

    /// Port of Android `CloudAuthClient.isAuthFailure`: does this error mean the cloud dropped our
    /// session (Elegoo allows one active login per account) rather than a transient network fault?
    public static func isAuthFailure(_ message: String) -> Bool {
        let m = message.lowercased()
        let needles = [
            "http 401", "http 403", "code 401", "code 403", "unauthorized", "session expired",
            "token invalid", "invalid token", "not logged in",
            // The China region answers in Chinese, e.g. "账号未登录" once the session was dropped.
            "未登录", "登录失效", "登录已失效", "登录已过期", "登录状态已失效", "登录超时", "请重新登录", "身份验证失败",
        ]
        return needles.contains { m.contains($0) }
    }

    public func logout() {
        for key in [Self.kAccessToken, Self.kRefreshToken, Self.kTokenClientId, Self.kAccessExpire, Self.kUserId, Self.kNickname, Self.kEmail] {
            defaults.removeObject(forKey: key)
        }
    }

    public func tokenUsable() -> Bool {
        let exp = accessTokenExpire
        if exp == 0 { return true }
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        return nowMs < exp - 60_000
    }

    // MARK: - Auth: Password + Email Code

    /// Sends a 6-digit verification code to `emailAddr` (`CloudEmailCodeLogin.kt`).
    /// Returns the cooldown in seconds.
    public func sendEmailLoginCode(email emailAddr: String) async throws -> Int {
        guard isConfigured else {
            throw CloudClientError.message(String(localized: "Cloud gateway not configured in this build."))
        }
        let clean = emailAddr.trimmingCharacters(in: .whitespacesAndNewlines)
        guard Self.isValidEmail(clean) else {
            throw CloudClientError.message(String(localized: "Please enter a valid email address."))
        }
        let resp = try await postJSON(
            path: accountApi + "/verify-code/email",
            body: [
                "email": clean,
                "useType": 2,
                "clientId": activeClientId,
            ],
            authed: false
        )
        guard Self.isSuccess(resp) else {
            let nextSend = (resp["data"] as? [String: Any]).flatMap { ModelBrowserHTTP.intValue($0["nextSendTime"]) }
            throw CloudClientError.message(
                Self.friendlyLoginError(
                    msg: resp["msg"] as? String ?? "",
                    code: ModelBrowserHTTP.intValue(resp["code"]) ?? -1,
                    nextSendSeconds: nextSend
                )
            )
        }
        let cooldown = (resp["data"] as? [String: Any]).flatMap { ModelBrowserHTTP.intValue($0["nextSendTime"]) }
        return (cooldown ?? 0) > 0 ? cooldown! : 60
    }

    /// Signs in with an email address and the 6-digit verification code (`CloudAuthClient.kt:179`).
    public func loginWithEmailCode(email emailAddr: String, code rawCode: String) async throws -> CloudUser {
        guard isConfigured else {
            throw CloudClientError.message(String(localized: "Cloud gateway not configured in this build."))
        }
        let clean = emailAddr.trimmingCharacters(in: .whitespacesAndNewlines)
        let digits = String(rawCode.filter(\.isNumber).prefix(6))
        guard Self.isValidEmail(clean) else {
            throw CloudClientError.message(String(localized: "Please enter a valid email address."))
        }
        guard digits.count == 6 else {
            throw CloudClientError.message(String(localized: "Please enter the 6-digit verification code."))
        }
        let resp = try await postJSON(
            path: accountApi + "/account-auth/login/email/code",
            body: [
                "clientId": activeClientId,
                "email": clean,
                "code": digits,
            ],
            authed: false
        )
        guard Self.isSuccess(resp) else {
            throw CloudClientError.message(
                Self.friendlyLoginError(
                    msg: resp["msg"] as? String ?? "",
                    code: ModelBrowserHTTP.intValue(resp["code"]) ?? -1
                )
            )
        }
        try storeLoginResponse(resp, fallbackEmail: clean)
        return CloudUser(nickname: nickname, email: email, region: region)
    }

    /// Signs in with email + password encrypted with AES-256-CBC and RSA-PKCS1 (`CloudAuthClient.kt:216`).
    public func login(email emailAddr: String, password: String) async throws -> CloudUser {
        guard isConfigured else {
            throw CloudClientError.message(String(localized: "Cloud gateway not configured in this build."))
        }
        let clean = emailAddr.trimmingCharacters(in: .whitespacesAndNewlines)
        guard Self.isValidEmail(clean), !password.isEmpty else {
            throw CloudClientError.message(String(localized: "Enter your email and password."))
        }

        let pem = await fetchPublicKeyOrFallback()
        let secKey = try Self.parseRsaPublicKey(pem: pem)

        var keyBytes = [UInt8](repeating: 0, count: 32)
        var ivBytes = [UInt8](repeating: 0, count: 16)
        _ = SecRandomCopyBytes(kSecRandomDefault, keyBytes.count, &keyBytes)
        _ = SecRandomCopyBytes(kSecRandomDefault, ivBytes.count, &ivBytes)

        let encEmail = try Self.aesCbcEncryptBase64(clean, key: keyBytes, iv: ivBytes)
        let encPwd = try Self.aesCbcEncryptBase64(password, key: keyBytes, iv: ivBytes)
        let aesKeyB64 = try Self.rsaEncryptBase64(Data(keyBytes), publicKey: secKey)
        let aesIvB64 = try Self.rsaEncryptBase64(Data(ivBytes), publicKey: secKey)

        let body: [String: Any] = [
            "clientId": activeClientId,
            "email": clean,
            "encryptEmail": encEmail,
            "password": encPwd,
            "aesIv": aesIvB64,
            "aesKey": aesKeyB64,
            "reEncode": true,
        ]
        let resp = try await postJSON(
            path: accountApi + "/account-auth/login/email/password",
            body: body,
            authed: false
        )
        guard Self.isSuccess(resp) else {
            throw CloudClientError.message(
                Self.friendlyLoginError(
                    msg: resp["msg"] as? String ?? "",
                    code: ModelBrowserHTTP.intValue(resp["code"]) ?? -1
                )
            )
        }
        try storeLoginResponse(resp, fallbackEmail: clean)
        return CloudUser(nickname: nickname, email: email, region: region)
    }

    public static func resolveRefreshClientId(stored: String?, current: String, legacy: String) -> String {
        let s = (stored ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if !s.isEmpty { return s }
        let l = legacy.trimmingCharacters(in: .whitespacesAndNewlines)
        if !l.isEmpty { return l }
        return current.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    public static func fallbackRefreshClientId(attempted: String, current: String) -> String? {
        let cur = current.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cur.isEmpty, attempted.trimmingCharacters(in: .whitespacesAndNewlines) != cur else {
            return nil
        }
        return cur
    }

    @discardableResult
    public func refreshTokens() async -> Bool {
        if tokenUsable() { return true }
        guard isConfigured, let rt = refreshToken, !rt.isEmpty else { return false }
        let primary = Self.resolveRefreshClientId(
            stored: tokenClientId,
            current: activeClientId,
            legacy: secrets.cloudLegacyClientId
        )
        if await attemptRefresh(refreshToken: rt, clientId: primary) {
            return true
        }
        if let fallback = Self.fallbackRefreshClientId(attempted: primary, current: activeClientId),
           await attemptRefresh(refreshToken: rt, clientId: fallback)
        {
            return true
        }
        FirebaseTelemetry.refreshRemoteConfigSoon()
        return false
    }

    private func attemptRefresh(refreshToken rt: String, clientId refreshClientId: String) async -> Bool {
        guard let resp = try? await postJSON(
            path: accountApi + "/account-auth/token/refresh",
            body: ["refreshToken": rt, "clientId": refreshClientId],
            authed: false
        ), Self.isSuccess(resp) else {
            return false
        }
        let data = (resp["data"] as? [String: Any]) ?? resp
        let login = (data["loginData"] as? [String: Any]) ?? data
        let tok = Self.firstNonBlank(login, ["accessToken", "token"])
        guard !tok.isEmpty else { return false }
        accessToken = tok
        let newRt = Self.firstNonBlank(login, ["refreshToken"])
        if !newRt.isEmpty { refreshToken = newRt }
        tokenClientId = refreshClientId
        for k in ["accessTokenExpireTime", "accessTokenExpiresin", "expiresTime"] {
            if let exp = ModelBrowserHTTP.int64Value(login[k]), exp > 0 {
                accessTokenExpire = exp
                break
            }
        }
        return true
    }

    // MARK: - Devices, status, filament, upload

    public func listPrinters() async throws -> [CloudPrinter] {
        guard isLoggedIn else { throw CloudClientError.message(String(localized: "Not signed in.")) }
        if !tokenUsable() { _ = await refreshTokens() }
        let json = try await postJSON(
            path: deviceApi + "/device/list/query",
            body: ["pageNum": 1, "pageSize": 50],
            authed: true
        )
        guard Self.isSuccess(json) else {
            let msg = ModelBrowserHTTP.stringValue(json["msg"]) ?? String(localized: "Device list failed.")
            // Keep the body code so `isAuthFailure` sees "code 401" when the session was dropped.
            let code = ModelBrowserHTTP.intValue(json["code"]).map { " (code \($0))" } ?? ""
            throw CloudClientError.message(msg + code)
        }
        let arr: [[String: Any]]
        if let direct = json["data"] as? [[String: Any]] {
            arr = direct
        } else if let obj = json["data"] as? [String: Any] {
            arr = (obj["list"] as? [[String: Any]])
                ?? (obj["records"] as? [[String: Any]])
                ?? (obj["devices"] as? [[String: Any]])
                ?? []
        } else {
            arr = []
        }
        return arr.map { dd in
            if let uid = ModelBrowserHTTP.stringValue(dd["userId"]) { userId = uid }
            let id = Self.firstNonBlank(dd, ["serialNo", "pcode", "deviceCode", "id"])
            let name = Self.firstNonBlank(dd, ["deviceName", "name", "productName"])
            let model = Self.firstNonBlank(dd, ["productName", "deviceModel", "model"])
            return CloudPrinter(id: id, name: name, model: model, online: Self.parseOnline(dd["onlineStatus"]))
        }
    }

    public func pincodeDetail(_ pincode: String) async throws -> PairingValues {
        guard isLoggedIn else { throw CloudClientError.message(String(localized: "Not signed in.")) }
        if !tokenUsable() { _ = await refreshTokens() }
        let json = try await getJSON(
            path: "\(deviceApi)/device/pincode/detail?pincode=\(ModelBrowserHTTP.urlEncode(pincode))",
            authed: true
        )
        guard Self.isSuccess(json) else {
            let msg = ModelBrowserHTTP.stringValue(json["msg"]) ?? String(localized: "The cloud does not know this PIN code.")
            throw CloudClientError.message(msg)
        }
        let detail = PairingCode.fromApi(json, fallback: PairingValues(pincode: pincode))
        if detail.pcode.isEmpty && detail.serialNo.isEmpty {
            throw CloudClientError.message(String(localized: "The cloud knows this PIN but not its printer."))
        }
        return detail
    }

    public func checkPincode(_ values: PairingValues) async throws -> PairingValues {
        guard isLoggedIn else { throw CloudClientError.message(String(localized: "Not signed in.")) }
        if !tokenUsable() { _ = await refreshTokens() }
        let json = try await getJSON(
            path: "/api/v1/device-server/device/check-pincode?pcode=\(ModelBrowserHTTP.urlEncode(values.pcode))&pincode=\(ModelBrowserHTTP.urlEncode(values.pincode))",
            authed: true
        )
        guard Self.isSuccess(json) else {
            let msg = ModelBrowserHTTP.stringValue(json["msg"]) ?? String(localized: "Pairing check failed.")
            throw CloudClientError.message(msg)
        }
        return PairingCode.fromApi(json, fallback: values)
    }

    public func bindPrinter(_ values: PairingValues, manualConfirm: Bool = false) async throws -> CloudPrinter {
        guard isLoggedIn else { throw CloudClientError.message(String(localized: "Not signed in.")) }
        if !tokenUsable() { _ = await refreshTokens() }
        let json = try await postJSON(
            path: "/api/v1/device-server/device/bind",
            body: [
                "serialNo": values.serialNo,
                "pcode": values.pcode,
                "pincode": values.pincode,
                "manualConfirm": manualConfirm,
            ],
            authed: true
        )
        guard Self.isSuccess(json) else {
            let msg = ModelBrowserHTTP.stringValue(json["msg"]) ?? String(localized: "Pairing failed.")
            throw CloudClientError.message(msg)
        }
        let data = json["data"] as? [String: Any] ?? [:]
        let id = Self.firstNonBlank(data, ["serialNo", "pcode", "deviceCode", "id"])
        let resolvedId = id.isEmpty ? values.printerId : id
        let name = Self.firstNonBlank(data, ["deviceName", "name", "productName"])
        let model = Self.firstNonBlank(data, ["productName", "deviceModel", "model"])
        return CloudPrinter(
            id: resolvedId,
            name: name.isEmpty ? resolvedId : name,
            model: model.isEmpty ? "Elegoo Printer" : model,
            online: Self.parseOnline(data["onlineStatus"]) || true
        )
    }

    public func getReportStatus(deviceCode: String) async -> PrintStatus? {
        guard isLoggedIn else { return nil }
        if !tokenUsable() { _ = await refreshTokens() }
        guard let json = try? await getJSON(
            path: "\(deviceApi)/device/report-data/list?deviceCode=\(ModelBrowserHTTP.urlEncode(deviceCode))",
            authed: true
        ), Self.isSuccess(json), let data = json["data"] as? [String: Any] else {
            return nil
        }
        return Self.parseReportStatusData(data)
    }

    public static func parseReportStatusData(_ data: [String: Any]) -> PrintStatus? {
        var flattened: [String: Any] = [:]
        for section in [
            "machine_status",
            "print_status",
            "extruder",
            "heater_bed",
            "ztemperature_sensor",
            "fans",
            "led",
            "gcode_move_inf",
            "gcode_move",
        ] {
            if let direct = data[section] as? [String: Any] {
                if !direct.isEmpty { flattened[section] = direct }
                continue
            }
            guard let arr = data[section] as? [[String: Any]] else { continue }
            var obj: [String: Any] = [:]
            for e in arr {
                guard let key = ModelBrowserHTTP.stringValue(e["reportLinkKey"]) else { continue }
                var val: Any = e["reportValue"] ?? NSNull()
                if let str = val as? String, str.trimmingCharacters(in: .whitespacesAndNewlines).hasPrefix("{"),
                   let nested = try? JSONSerialization.jsonObject(with: Data(str.utf8)) as? [String: Any]
                {
                    val = nested
                }
                obj[key] = val
            }
            if !obj.isEmpty { flattened[section] = obj }
        }
        guard !flattened.isEmpty else { return nil }
        return LanStatusMerger.mergeCC2Status(base: PrintStatus(), json: flattened)
    }

    public func getFilament(deviceCode: String) async -> FilamentInfo? {
        guard isLoggedIn else { return nil }
        if !tokenUsable() { _ = await refreshTokens() }
        guard let json = try? await getJSON(
            path: "\(deviceApi)/device/report-data/list?deviceCode=\(ModelBrowserHTTP.urlEncode(deviceCode))",
            authed: true
        ), Self.isSuccess(json), let data = json["data"] as? [String: Any] else {
            return nil
        }
        return Self.parseFilament(data)
    }

    /// Uses ElegooSlicer's platform MQTT client ID convention (`elegooslicer_<platform>_<uid>`)
    /// so SlicePilot does not collide with Matrix (`elegooapp...`) or desktop ElegooSlicer.
    public static func buildCloudMqttClientId(userId: String) -> String {
        let prefix = FirebaseTelemetry.elegooMqttPrefix(default: FirebaseTelemetry.defaultMqttPrefix)
        return "\(prefix)\(userId.trimmingCharacters(in: .whitespacesAndNewlines))"
    }

    /// Requests Elegoo Cloud MQTT 5.0 WebSocket credentials and ACL-permitted subscribe topics
    /// (`ElegooCloudClient.kt:289 getMqttConfig`).
    public func getMqttConfig() async throws -> CloudMqttConfig {
        guard isLoggedIn else { throw CloudClientError.message(String(localized: "Not signed in.")) }
        if !tokenUsable() { _ = await refreshTokens() }
        let uid = userId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !uid.isEmpty else { throw CloudClientError.message("mqtt: missing userId") }
        let reqClientId = Self.buildCloudMqttClientId(userId: uid)
        let json = try await getJSON(
            path: "\(deviceApi)/mqtt-link/mqtt-client?mqttClientId=\(ModelBrowserHTTP.urlEncode(reqClientId))",
            authed: true
        )
        guard Self.isSuccess(json), let d = json["data"] as? [String: Any] else {
            let msg = ModelBrowserHTTP.stringValue(json["msg"]) ?? "mqtt config failed"
            throw CloudClientError.message(msg)
        }
        guard let hostUrl = ModelBrowserHTTP.stringValue(d["host"]), !hostUrl.isEmpty else {
            throw CloudClientError.message("mqtt: no host")
        }
        let comps = URLComponents(string: hostUrl)
        let host = comps?.host ?? hostUrl
            .replacingOccurrences(of: "wss://", with: "")
            .replacingOccurrences(of: "ws://", with: "")
            .replacingOccurrences(of: "https://", with: "")
            .replacingOccurrences(of: "http://", with: "")
            .split(separator: ":")
            .first
            .map(String.init) ?? ""
        guard !host.isEmpty else { throw CloudClientError.message("mqtt: invalid host") }
        let rawScheme = comps?.scheme?.lowercased() ?? "wss"
        let scheme = (rawScheme == "ws" || rawScheme == "http") ? "ws" : "wss"
        let port = comps?.port ?? 8085
        let path = (comps?.path.isEmpty == false) ? comps!.path : "/mqtt"
        let username = ModelBrowserHTTP.stringValue(d["mqttUserName"]) ?? ""
        let password = ModelBrowserHTTP.stringValue(d["mqttPassword"]) ?? ""
        guard !username.isEmpty, !password.isEmpty else {
            throw CloudClientError.message("mqtt: missing credentials")
        }
        let clientIdValue = ModelBrowserHTTP.stringValue(d["mqttClientId"]) ?? reqClientId
        var subs = ["app/v1/\(username)/#"]
        if !clientIdValue.isEmpty && clientIdValue != username {
            subs.append("app/v1/\(clientIdValue)/#")
        }
        return CloudMqttConfig(
            scheme: scheme,
            host: host,
            port: port,
            path: path,
            clientId: clientIdValue,
            username: username,
            password: password,
            topicFilters: subs
        )
    }

    /// Matrix `RtcHelper.join` pre-step: wakes the printer's cloud RTC bridge so it accepts
    /// the camera session (`ElegooCloudClient.kt:652 deviceRpcPrepare`).
    public func deviceRpcPrepare(serial: String) async throws {
        guard isLoggedIn else { throw CloudClientError.message(String(localized: "Not signed in.")) }
        if !tokenUsable() { _ = await refreshTokens() }
        let json = try await postJSON(
            path: "/api/v1/device-server/device-rpc/direct",
            body: [
                "serialNo": serial,
                "data": "",
            ],
            authed: true
        )
        guard Self.isSuccess(json) else {
            let msg = ModelBrowserHTTP.stringValue(json["msg"]) ?? "device-rpc/direct failed"
            throw CloudClientError.message(msg)
        }
    }

    /// Fetches Agora RTM + RTC credentials for cloud control and live camera streaming
    /// (`ElegooCloudClient.kt:675 getAgoraCredential`).
    public func getAgoraCredential() async throws -> AgoraCredential {
        guard isLoggedIn else { throw CloudClientError.message(String(localized: "Not signed in.")) }
        if !tokenUsable() { _ = await refreshTokens() }
        let agoraSource = ModelBrowserHTTP.urlEncode(FirebaseTelemetry.elegooAgoraSource())
        var json = try await getJSON(
            path: deviceApi + "/device/list/agora-token?source=\(agoraSource)",
            authed: true
        )
        if !Self.isSuccess(json), await refreshTokens() {
            json = try await getJSON(
                path: deviceApi + "/device/list/agora-token?source=\(agoraSource)",
                authed: true
            )
        }
        guard Self.isSuccess(json) else {
            let msg = ModelBrowserHTTP.stringValue(json["msg"])
                ?? ModelBrowserHTTP.stringValue(json["message"])
                ?? "agora token failed"
            throw CloudClientError.message(msg)
        }
        guard let data = json["data"] as? [String: Any],
              let token = data["agoraToken"] as? [String: Any]
        else {
            throw CloudClientError.message("agora: missing agoraToken")
        }
        let rtmUserId = ModelBrowserHTTP.stringValue(token["rtmUserId"]) ?? ""
        let rawUserId = ModelBrowserHTTP.stringValue(token["userId"]) ?? ""
        let resolvedUserId = (!rawUserId.isEmpty && rawUserId != "null") ? rawUserId : rtmUserId
        let rtmToken = ModelBrowserHTTP.stringValue(token["rtmToken"]) ?? ""
        guard !resolvedUserId.isEmpty, !rtmUserId.isEmpty, !rtmToken.isEmpty else {
            throw CloudClientError.message("agora: incomplete credential")
        }
        let rtcToken = ModelBrowserHTTP.stringValue(token["rtcToken"]).flatMap { $0.isEmpty ? nil : $0 }
        let rtcUserId = ModelBrowserHTTP.intValue(token["rtcUserId"]).flatMap { $0 != 0 ? $0 : nil }
        return AgoraCredential(
            userId: resolvedUserId,
            rtmUserId: rtmUserId,
            rtmToken: rtmToken,
            rtcToken: rtcToken,
            rtcUserId: rtcUserId
        )
    }

    public struct CloudOssUpload: Sendable {
        public let remoteFileName: String
        public let accessUrl: String
        public let md5Hex: String
    }

    /// Uploads a G-code file to Elegoo's private OSS bucket under `${uid6}_${sn6}_${md5}.gcode`
    /// and returns the signed `accessUrl` + `md5Hex` needed for Agora RTM `1057` → `6006` → `1020`
    /// (matching Android `CloudPrintManager.kt:114-165`).
    public func uploadGcodeToOss(
        deviceCode: String,
        gcodeURL: URL,
        userId: String,
        onStatus: (@Sendable (String) -> Void)? = nil
    ) async throws -> CloudOssUpload {
        guard isLoggedIn else { throw CloudClientError.message(String(localized: "Sign in to Elegoo Cloud first.")) }
        if !tokenUsable() { _ = await refreshTokens() }
        let fileData = try Data(contentsOf: gcodeURL)
        guard !fileData.isEmpty else { throw CloudClientError.message(String(localized: "Sliced G-code file is empty.")) }
        let md5Digest = Self.md5Bytes(fileData)
        let md5Base64 = Data(md5Digest).base64EncodedString()
        let md5Hex = md5Digest.map { String(format: "%02x", $0) }.joined()
        let ext = gcodeURL.pathExtension.isEmpty ? "gcode" : gcodeURL.pathExtension
        let uidTail = String(userId.suffix(6))
        let snTail = String(deviceCode.suffix(6))
        let remoteName = (uidTail.isEmpty || snTail.isEmpty)
            ? gcodeURL.lastPathComponent
            : "\(uidTail)_\(snTail)_\(md5Hex).\(ext)"

        let entryPath = "\(deviceApi)/oss/biz-entrypoint?filename=\(ModelBrowserHTTP.urlEncode(remoteName))&bucketAlias=iot-private&module=gcode&fileMd5=\(ModelBrowserHTTP.urlEncode(md5Base64))"
        onStatus?(String(localized: "Requesting Elegoo Cloud upload slot…"))
        let entryJson = try await getJSON(path: entryPath, authed: true)
        guard Self.isSuccess(entryJson),
              let dataObj = entryJson["data"] as? [String: Any],
              let entrypoint = ModelBrowserHTTP.stringValue(dataObj["entrypoint"]),
              let uploadURL = URL(string: entrypoint)
        else {
            throw CloudClientError.message(ModelBrowserHTTP.stringValue(entryJson["message"]) ?? String(localized: "Cloud upload endpoint failed."))
        }
        let accessUrl = ModelBrowserHTTP.stringValue(dataObj["accessUrl"]) ?? entrypoint

        var putReq = URLRequest(url: uploadURL, timeoutInterval: 180)
        putReq.httpMethod = "PUT"
        putReq.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        putReq.setValue(md5Base64, forHTTPHeaderField: "Content-MD5")
        onStatus?(String(localized: "Uploading to Elegoo Cloud… \(0)%"))
        let progress = UploadProgressDelegate { sent, total in
            if sent >= total {
                onStatus?(String(localized: "Upload complete — waiting for Elegoo Cloud…"))
            } else {
                onStatus?(String(localized: "Uploading to Elegoo Cloud… \(Int(sent * 100 / max(total, 1)))%"))
            }
        }
        let (putBody, putResp) = try await URLSession.shared.upload(for: putReq, from: fileData, delegate: progress)
        let putCode = (putResp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200...299).contains(putCode) else {
            let preview = String(data: putBody, encoding: .utf8)?.prefix(160) ?? ""
            throw CloudClientError.message(String(localized: "Cloud OSS upload failed (HTTP \(putCode)): \(String(preview))"))
        }

        return CloudOssUpload(remoteFileName: remoteName, accessUrl: accessUrl, md5Hex: md5Hex)
    }

    // MARK: - HTTP helpers

    private func fetchPublicKeyOrFallback() async -> String {
        if let resp = try? await postJSON(
            path: accountApi + "/account-auth/key",
            body: ["clientId": activeClientId],
            authed: false
        ), Self.isSuccess(resp) {
            if let d = resp["data"] as? [String: Any] {
                for k in ["publicKey", "key", "rsaPublicKey", "public_key"] {
                    if let s = ModelBrowserHTTP.stringValue(d[k]) { return s }
                }
            } else if let s = ModelBrowserHTTP.stringValue(resp["data"]) {
                return s
            }
        }
        return secrets.cloudRsaPublicKey
    }

    private func postJSON(path: String, body: [String: Any], authed: Bool) async throws -> [String: Any] {
        guard let url = URL(string: gateway + path) else {
            throw CloudClientError.message(String(localized: "Invalid cloud gateway URL."))
        }
        var req = URLRequest(url: url, timeoutInterval: 20)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        applyBaseHeaders(&req, authed: authed)
        req.httpBody = try JSONSerialization.data(withJSONObject: body)
        let (data, resp) = try await URLSession.shared.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200...299).contains(code) else {
            let preview = String(data: data, encoding: .utf8)?.prefix(180) ?? ""
            throw CloudClientError.message("HTTP \(code): \(preview)")
        }
        return (try? JSONSerialization.jsonObject(with: data) as? [String: Any]) ?? [:]
    }

    private func getJSON(path: String, authed: Bool) async throws -> [String: Any] {
        guard let url = URL(string: gateway + path) else {
            throw CloudClientError.message(String(localized: "Invalid cloud gateway URL."))
        }
        var req = URLRequest(url: url, timeoutInterval: 20)
        req.httpMethod = "GET"
        applyBaseHeaders(&req, authed: authed)
        let (data, resp) = try await URLSession.shared.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200...299).contains(code) else {
            let preview = String(data: data, encoding: .utf8)?.prefix(180) ?? ""
            throw CloudClientError.message("HTTP \(code): \(preview)")
        }
        return (try? JSONSerialization.jsonObject(with: data) as? [String: Any]) ?? [:]
    }

    private func applyBaseHeaders(_ req: inout URLRequest, authed: Bool) {
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.setValue("en", forHTTPHeaderField: "User-Lang")
        req.setValue(UUID().uuidString, forHTTPHeaderField: "X-Client-Request-Id")
        req.setValue(ModelBrowserHTTP.userAgent, forHTTPHeaderField: "User-Agent")
        if authed, let tok = accessToken, !tok.isEmpty {
            req.setValue("Bearer \(tok)", forHTTPHeaderField: "Authorization")
        }
    }

    private func storeLoginResponse(_ resp: [String: Any], fallbackEmail: String) throws {
        let data = (resp["data"] as? [String: Any]) ?? resp
        let login = (data["loginData"] as? [String: Any]) ?? data
        let tok = Self.firstNonBlank(login, ["token", "accessToken"])
        guard !tok.isEmpty else {
            throw CloudClientError.message(String(localized: "Login succeeded but returned no access token."))
        }
        accessToken = tok
        let rt = Self.firstNonBlank(login, ["refreshToken"])
        if !rt.isEmpty { refreshToken = rt }
        tokenClientId = secrets.cloudClientId
        for k in ["accessTokenExpireTime", "accessTokenExpiresin", "expiresTime"] {
            if let v = ModelBrowserHTTP.int64Value(login[k]), v > 0 {
                accessTokenExpire = v
                break
            }
        }
        let mail = Self.firstNonBlank(login, ["email", "mail", "userEmail"])
        let resolvedEmail = mail.isEmpty ? fallbackEmail : mail
        email = resolvedEmail
        let nick = Self.firstNonBlank(login, ["nickname", "nickName", "userName", "username"])
        nickname = nick.isEmpty ? String(resolvedEmail.split(separator: "@").first ?? "") : nick
        let uid = Self.firstNonBlank(login, ["accountId", "userId", "uuid"])
        if !uid.isEmpty { userId = uid }
    }

    // MARK: - Crypto (AES-256-CBC + RSA-PKCS1 + MD5)

    private static func aesCbcEncryptBase64(_ plaintext: String, key: [UInt8], iv: [UInt8]) throws -> String {
        guard let plainData = plaintext.data(using: .utf8) else {
            throw CloudClientError.message("Invalid UTF-8 credentials.")
        }
        let capacity = plainData.count + kCCBlockSizeAES128
        var out = [UInt8](repeating: 0, count: capacity)
        var outLen = 0
        let status = plainData.withUnsafeBytes { pBuf in
            CCCrypt(
                CCOperation(kCCEncrypt),
                CCAlgorithm(kCCAlgorithmAES),
                CCOptions(kCCOptionPKCS7Padding),
                key, key.count,
                iv,
                pBuf.baseAddress, plainData.count,
                &out, capacity,
                &outLen
            )
        }
        guard status == kCCSuccess else {
            throw CloudClientError.message("Credential encryption failed (AES \(status)).")
        }
        return Data(out.prefix(outLen)).base64EncodedString()
    }

    private static func parseRsaPublicKey(pem: String) throws -> SecKey {
        let stripped = pem
            .replacingOccurrences(of: "-----BEGIN PUBLIC KEY-----", with: "")
            .replacingOccurrences(of: "-----END PUBLIC KEY-----", with: "")
            .replacingOccurrences(of: "-----BEGIN RSA PUBLIC KEY-----", with: "")
            .replacingOccurrences(of: "-----END RSA PUBLIC KEY-----", with: "")
            .components(separatedBy: .whitespacesAndNewlines)
            .joined()
        guard let der = Data(base64Encoded: stripped) else {
            throw CloudClientError.message("Invalid cloud RSA public key.")
        }
        let attrs: [CFString: Any] = [
            kSecAttrKeyType: kSecAttrKeyTypeRSA,
            kSecAttrKeyClass: kSecAttrKeyClassPublic,
        ]
        var err: Unmanaged<CFError>?
        if let key = SecKeyCreateWithData(der as CFData, attrs as CFDictionary, &err) {
            return key
        }
        // Fallback: strip SubjectPublicKeyInfo (X.509) header to extract raw PKCS#1 RSAPublicKey.
        if let pkcs1 = stripSpkiHeader(der),
           let key = SecKeyCreateWithData(pkcs1 as CFData, attrs as CFDictionary, &err)
        {
            return key
        }
        throw CloudClientError.message("Unable to load cloud RSA public key.")
    }

    private static func stripSpkiHeader(_ spki: Data) -> Data? {
        // Locate the BIT STRING (0x03) inside SubjectPublicKeyInfo wrapping the PKCS#1 SEQUENCE.
        let bytes = [UInt8](spki)
        guard bytes.count > 24, bytes[0] == 0x30 else { return nil }
        for i in 12..<min(32, bytes.count - 4) where bytes[i] == 0x03 {
            var idx = i + 1
            if bytes[idx] & 0x80 != 0 {
                let lenBytes = Int(bytes[idx] & 0x7F)
                idx += 1 + lenBytes
            } else {
                idx += 1
            }
            if idx < bytes.count, bytes[idx] == 0x00 { idx += 1 }
            if idx < bytes.count, bytes[idx] == 0x30 {
                return Data(bytes[idx...])
            }
        }
        return nil
    }

    private static func rsaEncryptBase64(_ data: Data, publicKey: SecKey) throws -> String {
        var err: Unmanaged<CFError>?
        guard let encrypted = SecKeyCreateEncryptedData(
            publicKey,
            .rsaEncryptionPKCS1,
            data as CFData,
            &err
        ) as Data? else {
            throw CloudClientError.message("RSA encryption failed.")
        }
        return encrypted.base64EncodedString()
    }

    private static func md5Bytes(_ data: Data) -> [UInt8] {
        var digest = [UInt8](repeating: 0, count: Int(CC_MD5_DIGEST_LENGTH))
        data.withUnsafeBytes { buf in
            _ = CC_MD5(buf.baseAddress, CC_LONG(data.count), &digest)
        }
        return digest
    }

    private static func md5Base64(_ data: Data) -> String {
        Data(md5Bytes(data)).base64EncodedString()
    }

    // MARK: - Parsing helpers

    private static func isSuccess(_ json: [String: Any]) -> Bool {
        let code = ModelBrowserHTTP.intValue(json["code"]) ?? 200
        return code == 200 || code == 0
    }

    private static func isValidEmail(_ email: String) -> Bool {
        guard !email.isEmpty, !email.contains(".."), !email.contains(".@"), !email.contains("@.") else { return false }
        let parts = email.split(separator: "@")
        return parts.count == 2 && !parts[0].isEmpty && parts[1].contains(".") && parts[1].count >= 4
    }

    private static func firstNonBlank(_ obj: [String: Any], _ keys: [String]) -> String {
        for k in keys {
            if let s = ModelBrowserHTTP.stringValue(obj[k]) { return s }
        }
        return ""
    }

    private static func parseOnline(_ v: Any?) -> Bool {
        if let b = v as? Bool { return b }
        if let n = v as? NSNumber { return n.intValue == 1 }
        if let s = v as? String {
            let l = s.lowercased()
            return l == "1" || l == "online" || l == "true"
        }
        return false
    }

    private static func friendlyLoginError(msg: String, code: Int, nextSendSeconds: Int? = nil) -> String {
        let lower = msg.lowercased()
        if code == 10002 || code == 1003000007 || lower.contains("verify code invalid") || msg.contains("验证码错误") {
            return String(localized: "Incorrect verification code. Please try again.")
        }
        if code == 10006 || lower.contains("verify code expired") || msg.contains("验证码已失效") {
            return String(localized: "Verification code expired. Please request a new one.")
        }
        if code == 10013 || code == 1002014005 || code == 1002014004 || lower.contains("too frequent") {
            if let s = nextSendSeconds, s > 0 {
                return String(localized: "Too many code requests. Please try again in \(s)s.")
            }
            return String(localized: "Too many code requests. Please wait a moment and try again.")
        }
        if lower.contains("password error") {
            return String(localized: "Wrong email or password. Please try again.")
        }
        if code == 10012 || code == 1003000016 || lower.contains("user not exist") {
            return String(localized: "No account found for this email. Please sign up first.")
        }
        if code == 10004 || code == 1002000006 || lower.contains("locked") || msg.contains("账号锁定") {
            return String(localized: "Account temporarily locked after too many attempts. Wait a few minutes and try again.")
        }
        return msg.isEmpty ? String(localized: "Login failed (code \(code))") : msg
    }

    /// Parses filament metadata from Elegoo Cloud `/device/report-data/list` payloads (or
    /// cloud MQTT pushes using the same `{reportLinkKey, reportValue}` array format).
    ///
    /// CC2 firmware (`canvas_dev.h`) reports tray `status` as:
    ///  - `0` = empty / unknown
    ///  - `1` = pre-loaded in the Canvas slot
    ///  - `2` = loaded into the extruder / currently in use
    public static func parseFilament(_ data: [String: Any]) -> FilamentInfo? {
        func reportVal(_ arr: [[String: Any]], _ key: String) -> String? {
            arr.first(where: { ($0["reportLinkKey"] as? String) == key })?["reportValue"] as? String
        }
        func cleanField(_ raw: String?) -> String {
            let s = raw?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            return (s.isEmpty || s == "?" || s.hasPrefix("—")) ? "" : s
        }
        func normColor(_ raw: String?) -> String? {
            guard let s = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !s.isEmpty else { return nil }
            if s.hasPrefix("#") { return s }
            if s.count == 6 { return "#\(s)" }
            if s.count == 8 { return "#\(s.dropFirst(2))" }
            return nil
        }

        if let canvas = data["canvas_info"] as? [[String: Any]],
           let listStr = reportVal(canvas, "canvas_list"),
           let arr = try? JSONSerialization.jsonObject(with: Data(listStr.utf8)) as? [[String: Any]]
        {
            let activeCanvas = Int(reportVal(canvas, "active_canvas_id") ?? "-1") ?? -1
            let activeTray = Int(reportVal(canvas, "active_tray_id") ?? "-1") ?? -1
            var trays: [LoadedTray] = []
            var loadedInExtruder: LoadedTray?
            for (ci, c) in arr.enumerated() {
                guard ModelBrowserHTTP.intValue(c["connected"]) == 1 else { continue }
                let canvasId = ModelBrowserHTTP.intValue(c["canvas_id"]) ?? ModelBrowserHTTP.intValue(c["canvasId"]) ?? ci
                let tl = c["tray_list"] as? [[String: Any]] ?? []
                for (ti, t) in tl.enumerated() {
                    let status = ModelBrowserHTTP.intValue(t["status"]) ?? 0
                    guard status > 0 else { continue }
                    let tray = LoadedTray(
                        trayId: ModelBrowserHTTP.intValue(t["tray_id"]) ?? ti,
                        name: cleanField(ModelBrowserHTTP.stringValue(t["filament_name"])),
                        type: cleanField(ModelBrowserHTTP.stringValue(t["filament_type"])),
                        colorHex: normColor(ModelBrowserHTTP.stringValue(t["filament_color"])),
                        canvasId: canvasId
                    )
                    trays.append(tray)
                    if status == 2 && loadedInExtruder == nil {
                        loadedInExtruder = tray
                    }
                }
            }
            if !trays.isEmpty {
                let primary: LoadedTray =
                    ((activeCanvas >= 0 && activeTray >= 0)
                        ? trays.first(where: { $0.canvasId == activeCanvas && $0.trayId == activeTray })
                        : nil)
                    ?? (activeTray >= 0 ? trays.first(where: { $0.trayId == activeTray }) : nil)
                    ?? loadedInExtruder
                    ?? trays[0]
                let label = !primary.type.isEmpty ? primary.type : (!primary.name.isEmpty ? primary.name : String(localized: "Filament"))
                return FilamentInfo(present: true, name: label, colorHex: primary.colorHex, trays: trays)
            }
        }
        if let mono = data["mono_filament_info"] as? [[String: Any]],
           (Int(reportVal(mono, "status") ?? "0") ?? 0) > 0
        {
            let type = cleanField(reportVal(mono, "filament_type"))
            let name = cleanField(reportVal(mono, "filament_name"))
            let color = reportVal(mono, "filament_color")
            if !type.isEmpty || !name.isEmpty || !(color ?? "").isEmpty {
                let label = !type.isEmpty ? type : (!name.isEmpty ? name : String(localized: "Filament"))
                return FilamentInfo(
                    present: true,
                    name: label,
                    colorHex: normColor(color)
                )
            }
        }
        return nil
    }
}
