//
//  PrintablesAuth.swift
//
//  Port of Android `repo/PrintablesAuth.kt` (branch feature/printables-login): Prusa Account OAuth2
//  against `account.prusa3d.com`, the account Printables sits on. Printables' `getDownloadLink` now
//  answers `turnstile_verification_failed` to an anonymous caller; an account bearer is the other proof
//  it accepts, so a sign-in is what a Printables file costs.
//
//  Two routes, the same two the other account-gated sources offer:
//   - `login(email:password:)` - OAuth2 `password` grant, one request, no browser.
//   - `startSignIn(service:)` + `completeSignIn(callbackURL:)` - authorization code + PKCE through the
//     account's own page (opened in `ASWebAuthenticationSession`), which is the only way to get a token
//     from Google/Apple: the token endpoint trades `authorization_code`, `password` and `refresh_token`
//     and nothing else.
//
//  The client id and redirect come from `secrets/build.properties` (`PRINTABLES_OAUTH_CLIENT_ID`,
//  `PRINTABLES_OAUTH_REDIRECT_URI`) through `BuildSecrets`; nothing here names a Prusa client.
//

import CryptoKit
import Foundation
import Security

/// One token answer plus the moment the access token stops being usable (`PrintablesTokens`).
public struct PrintablesTokens: Sendable, Equatable {
    public let accessToken: String
    public let refreshToken: String?
    /// Epoch ms of expiry, or `PrintablesTokens.expiresUnknown`.
    public let expiresAt: Int64

    public static let expiresUnknown: Int64 = -1
    /// Refresh this early, so a request never starts with a token that dies mid-flight.
    public static let graceMs: Int64 = 60_000

    public init(accessToken: String, refreshToken: String?, expiresAt: Int64 = PrintablesTokens.expiresUnknown) {
        self.accessToken = accessToken
        self.refreshToken = refreshToken
        self.expiresAt = expiresAt
    }

    /// False for a token of unknown age: only a token that says it expires can be expired.
    public func isExpired(now: Int64, graceMs: Int64 = PrintablesTokens.graceMs) -> Bool {
        expiresAt != Self.expiresUnknown && now + graceMs >= expiresAt
    }

    /// Reads the token endpoint's JSON (`access_token` / `refresh_token` / `expires_in`).
    static func from(json: [String: Any], now: Int64) -> PrintablesTokens? {
        guard let access = nonBlank(json["access_token"]) else { return nil }
        let refresh = nonBlank(json["refresh_token"])
        let expiresIn = ModelBrowserHTTP.int64Value(json["expires_in"]) ?? -1
        return PrintablesTokens(
            accessToken: access,
            refreshToken: refresh,
            expiresAt: expiresIn >= 0 ? now + expiresIn * 1000 : expiresUnknown
        )
    }

    private static func nonBlank(_ any: Any?) -> String? {
        guard let s = any as? String, !s.trimmingCharacters(in: .whitespaces).isEmpty, s != "null" else { return nil }
        return s
    }
}

/// What a password sign-in answered: tokens, or the account's own reason (`Invalid credentials given.`).
public enum PrintablesLogin: Sendable {
    case success(PrintablesTokens)
    case failure(String)
}

public final class PrintablesAuth: @unchecked Sendable {
    public static let accountURL = "https://account.prusa3d.com"
    public static let authorizeURL = accountURL + "/o/authorize/"
    public static let tokenURL = accountURL + "/o/token/"

    private static let kEmail = "slicepilot.printables_email"
    private static let kAccess = "slicepilot.printables_token"
    private static let kRefresh = "slicepilot.printables_refresh_token"
    private static let kExpiresAt = "slicepilot.printables_token_expiry"
    private static let kVerifier = "slicepilot.printables_pkce_verifier"
    private static let kState = "slicepilot.printables_oauth_state"

    private let defaults: UserDefaults
    private let secrets: BuildSecrets
    private let now: @Sendable () -> Int64

    public init(
        defaults: UserDefaults = .standard,
        secrets: BuildSecrets = .shared,
        now: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
    ) {
        self.defaults = defaults
        self.secrets = secrets
        self.now = now
    }

    public var clientId: String { secrets.printablesOauthClientId }
    public var redirectUri: String { secrets.printablesOauthRedirectUri }

    /// False in a build with no OAuth client: no sign-in is offered.
    public var isConfigured: Bool { !clientId.isEmpty }

    /// The browser route is refused (`invalid_grant / session_unresolved`) unless the redirect is the
    /// one registered for the client, so it needs both configured.
    public var isBrowserSignInConfigured: Bool { isConfigured && !redirectUri.isEmpty }

    /// The scheme `ASWebAuthenticationSession` should wait for (the redirect's), or nil.
    public var callbackScheme: String? {
        guard isBrowserSignInConfigured, let r = redirectUri.range(of: "://") else { return nil }
        let scheme = String(redirectUri[..<r.lowerBound])
        return scheme.isEmpty ? nil : scheme
    }

    // MARK: Storage

    public var stored: PrintablesTokens? {
        let access = defaults.string(forKey: Self.kAccess) ?? ""
        guard !access.isEmpty else { return nil }
        let refresh = defaults.string(forKey: Self.kRefresh) ?? ""
        let expires = defaults.object(forKey: Self.kExpiresAt) as? NSNumber
        return PrintablesTokens(
            accessToken: access,
            refreshToken: refresh.isEmpty ? nil : refresh,
            expiresAt: expires?.int64Value ?? PrintablesTokens.expiresUnknown
        )
    }

    /// The bearer to use now, or empty when signed out or expired.
    public var accessToken: String {
        guard let s = stored, !s.isExpired(now: now()) else { return "" }
        return s.accessToken
    }

    public var savedEmail: String { defaults.string(forKey: Self.kEmail) ?? "" }

    /// Persists a token set; nil signs out (and forgets the email).
    public func save(_ tokens: PrintablesTokens?) {
        if let tokens {
            defaults.set(tokens.accessToken, forKey: Self.kAccess)
            defaults.set(tokens.refreshToken ?? "", forKey: Self.kRefresh)
            defaults.set(NSNumber(value: tokens.expiresAt), forKey: Self.kExpiresAt)
        } else {
            for k in [Self.kAccess, Self.kRefresh, Self.kExpiresAt, Self.kEmail] {
                defaults.removeObject(forKey: k)
            }
        }
    }

    // MARK: Password grant

    /// Email + password sign-in. A success is stored; a failure leaves the previous token alone, so a
    /// mistyped password never signs anyone out.
    public func login(email: String, password: String) async -> PrintablesLogin {
        guard isConfigured else {
            return .failure("No Prusa Account client is configured (PRINTABLES_OAUTH_CLIENT_ID).")
        }
        let result: PrintablesLogin
        do {
            let (status, body) = try await Self.postForm(Self.tokenURL, Self.passwordForm(clientId: clientId, email: email, password: password))
            result = Self.loginResult(status: status, body: body, now: now())
        } catch {
            result = .failure(error.localizedDescription.isEmpty ? String(localized: "account.prusa3d.com could not be reached") : error.localizedDescription)
        }
        if case let .success(tokens) = result {
            save(tokens)
            defaults.set(email.trimmingCharacters(in: .whitespacesAndNewlines), forKey: Self.kEmail)
        }
        return result
    }

    // MARK: Authorization code + PKCE

    /// Step 1: the URL to open for a brand-new flow. `service` ("google", "apple", "facebook") enters
    /// through Prusa Account's `/login/<service>` so the provider hop happens first; nil opens the plain
    /// authorize page. Verifier and state persist, because the round trip can outlive the screen.
    public func startSignIn(service: String? = nil) -> URL? {
        guard isBrowserSignInConfigured else { return nil }
        let verifier = Self.newCodeVerifier()
        let state = Self.newCodeVerifier()
        defaults.set(verifier, forKey: Self.kVerifier)
        defaults.set(state, forKey: Self.kState)
        let s: String
        if let service, !service.isEmpty {
            s = Self.socialLoginURL(service: service, clientId: clientId, redirectUri: redirectUri, verifier: verifier, state: state)
        } else {
            s = Self.authorizeURL(clientId: clientId, redirectUri: redirectUri, verifier: verifier, state: state)
        }
        return URL(string: s)
    }

    /// Step 3: the redirect came back - check the state, spend the code, store the tokens. Nil when the
    /// URL is not an answer to the flow we started (wrong state, no code, an `error=` answer).
    public func completeSignIn(callbackURL url: String) async -> PrintablesTokens? {
        let verifier = defaults.string(forKey: Self.kVerifier) ?? ""
        guard !verifier.isEmpty else { return nil }
        if Self.param(from: url, key: "error") != nil { return nil }
        let expectedState = defaults.string(forKey: Self.kState) ?? ""
        let returnedState = Self.param(from: url, key: "state") ?? ""
        if !expectedState.isEmpty, returnedState != expectedState { return nil }
        guard let code = Self.param(from: url, key: "code") else { return nil }
        let form = [
            "grant_type": "authorization_code",
            "code": code,
            "client_id": clientId,
            "redirect_uri": redirectUri,
            "code_verifier": verifier,
        ]
        guard let tokens = await tokens(from: form) else { return nil }
        // Single-use verifier: a replayed redirect becomes a no-op.
        defaults.removeObject(forKey: Self.kVerifier)
        defaults.removeObject(forKey: Self.kState)
        save(tokens)
        return tokens
    }

    /// Steps the token forward with the stored refresh token; nil when there is nothing to refresh.
    public func refresh() async -> PrintablesTokens? {
        guard let rt = stored?.refreshToken else { return nil }
        let form = ["grant_type": "refresh_token", "refresh_token": rt, "client_id": clientId]
        guard let tokens = await tokens(from: form) else { return nil }
        save(tokens)
        return tokens
    }

    private func tokens(from form: [String: String]) async -> PrintablesTokens? {
        guard let (status, body) = try? await Self.postForm(Self.tokenURL, form), (200...299).contains(status),
              let json = try? JSONSerialization.jsonObject(with: body) as? [String: Any]
        else { return nil }
        return PrintablesTokens.from(json: json, now: now())
    }

    // MARK: Pure helpers (mirrors PrintablesAuth.kt's companion)

    /// RFC 7636 verifier: 48 random bytes, base64url without padding = 64 legal characters.
    static func newCodeVerifier() -> String {
        var bytes = [UInt8](repeating: 0, count: 48)
        if SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) != errSecSuccess {
            var rng = SystemRandomNumberGenerator()
            bytes = bytes.map { _ in UInt8.random(in: .min ... .max, using: &rng) }
        }
        return base64url(Data(bytes))
    }

    /// `code_challenge = BASE64URL(SHA-256(code_verifier))` (S256).
    static func pkceChallenge(_ verifier: String) -> String {
        base64url(Data(SHA256.hash(data: Data(verifier.utf8))))
    }

    static func authorizeURL(clientId: String, redirectUri: String, verifier: String, state: String) -> String {
        authorizeURL + "?" + authorizeQuery(clientId: clientId, redirectUri: redirectUri, verifier: verifier, state: state)
    }

    /// The same authorize request entered through a social button: `/login/<service>?next=<authorize>`,
    /// the URL PrusaSlicer builds for "Continue with Google". `next` is escaped whole.
    static func socialLoginURL(service: String, clientId: String, redirectUri: String, verifier: String, state: String) -> String {
        accountURL + "/login/" + escape(service) + "?next="
            + escape("/o/authorize/?" + authorizeQuery(clientId: clientId, redirectUri: redirectUri, verifier: verifier, state: state))
    }

    private static func authorizeQuery(clientId: String, redirectUri: String, verifier: String, state: String) -> String {
        "response_type=code"
            + "&client_id=" + escape(clientId)
            + "&redirect_uri=" + escape(redirectUri)
            + "&code_challenge=" + escape(pkceChallenge(verifier))
            + "&code_challenge_method=S256"
            + "&state=" + escape(state)
    }

    static func passwordForm(clientId: String, email: String, password: String) -> [String: String] {
        [
            "grant_type": "password",
            "username": email.trimmingCharacters(in: .whitespacesAndNewlines),
            "password": password,
            "client_id": clientId,
        ]
    }

    /// A token-endpoint answer as a login result; the account's wording wins over the status code.
    static func loginResult(status: Int, body: Data, now: Int64) -> PrintablesLogin {
        let json = (try? JSONSerialization.jsonObject(with: body)) as? [String: Any]
        if (200...299).contains(status), let json, let tokens = PrintablesTokens.from(json: json, now: now) {
            return .success(tokens)
        }
        let reason = [json?["error_description"], json?["error"]]
            .compactMap { $0 as? String }
            .first { !$0.isEmpty && $0 != "null" }
        return .failure(reason ?? String(localized: "account.prusa3d.com answered HTTP \(status)"))
    }

    /// One query or fragment parameter, percent-decoded.
    static func param(from url: String, key: String) -> String? {
        let afterQ = url.split(separator: "?", maxSplits: 1).dropFirst().first.map(String.init) ?? ""
        let query = afterQ.split(separator: "#", maxSplits: 1).first.map(String.init) ?? ""
        let fragment = url.split(separator: "#", maxSplits: 1).dropFirst().first.map(String.init) ?? ""
        for part in [query, fragment] {
            for pair in part.split(separator: "&") {
                let kv = pair.split(separator: "=", maxSplits: 1).map(String.init)
                guard kv.count == 2, kv[0] == key, !kv[1].isEmpty else { continue }
                let raw = kv[1].replacingOccurrences(of: "+", with: " ")
                return raw.removingPercentEncoding ?? raw
            }
        }
        return nil
    }

    /// `application/x-www-form-urlencoded` POST returning status and body for any code: a wrong
    /// password is a 400 whose explanation is in the body.
    static func postForm(_ endpoint: String, _ form: [String: String]) async throws -> (Int, Data) {
        guard let url = URL(string: endpoint) else { throw ModelBrowserError.message(String(localized: "Bad Prusa Account URL.")) }
        var req = URLRequest(url: url, timeoutInterval: 20)
        req.httpMethod = "POST"
        req.setValue("application/x-www-form-urlencoded;charset=UTF-8", forHTTPHeaderField: "Content-Type")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.httpBody = form.map { escape($0.key) + "=" + escape($0.value) }.joined(separator: "&").data(using: .utf8)
        let (data, resp) = try await URLSession.shared.data(for: req)
        return ((resp as? HTTPURLResponse)?.statusCode ?? 0, data)
    }

    private static let unreserved = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")

    static func escape(_ value: String) -> String {
        value.addingPercentEncoding(withAllowedCharacters: unreserved) ?? value
    }

    private static func base64url(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}
