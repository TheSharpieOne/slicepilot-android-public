//
//  MakerworldCustomizer.swift
//
//  Port of `android/app/src/main/java/world/yemyat/slicepilot/repo/MakerworldCustomizer.kt`.
//  Handles MakerWorld Parametric Model Maker (OpenSCAD): loading source, submitting & polling
//  `creation-executor-service/scad/modelv2`, downloading STL/OBJ/3MF output, unwrapping
//  MakerWorld's 80-byte `MW 1.0` container header, and converting OBJ -> binary STL.
//

import Foundation

public enum MakerworldCustomizerError: LocalizedError, Sendable {
    case message(String)
    public var errorDescription: String? {
        switch self {
        case .message(let m): return m
        }
    }
}

public struct MakerworldRenderJob: Hashable, Sendable {
    public let id: String
    public let objUrl: String?
    public let stlUrl: String?
    public let mtlUrl: String?

    public init(id: String, objUrl: String?, stlUrl: String? = nil, mtlUrl: String? = nil) {
        self.id = id
        self.objUrl = objUrl
        self.stlUrl = stlUrl
        self.mtlUrl = mtlUrl
    }
}

public final class MakerworldCustomizer: @unchecked Sendable {
    private static let site = "https://makerworld.com"
    private static let gateway = "https://api.bambulab.com/v1"
    private static let userAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"
    private static let bambuTokenKey = "slicepilot.bambu_access_token"
    private static let bambuRefreshKey = "slicepilot.bambu_refresh_token"
    private static let bambuUidKey = "slicepilot.bambu_uid"
    private static let webCookiesKey = "slicepilot.mw_web_cookies"

    private let defaults: UserDefaults

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    public var accessToken: String {
        defaults.string(forKey: Self.bambuTokenKey) ?? ""
    }

    public var signedIn: Bool {
        !accessToken.isEmpty
    }

    /// Payload for MakerWorld's in-app token bridge (`request_user_token_from_app`),
    /// mirroring `MakerworldCustomizer.kt:appBridgePayload()`.
    public func appBridgePayload() async -> String {
        let tok = accessToken
        var uid = defaults.string(forKey: Self.bambuUidKey) ?? ""
        if uid.isEmpty, !tok.isEmpty,
           let raw = try? await authed(method: "GET", urlString: "\(Self.gateway)/user-service/my/profile", body: nil),
           let obj = Self.jsonObject(raw),
           let fetched = ModelBrowserHTTP.stringValue(obj["uidStr"]), !fetched.isEmpty
        {
            uid = fetched
            defaults.set(uid, forKey: Self.bambuUidKey)
        }
        let refresh = defaults.string(forKey: Self.bambuRefreshKey) ?? ""
        let payload: [String: Any] = [
            "token": tok,
            "accessToken": tok,
            "refreshToken": refresh,
            "expiresIn": 7200,
            "refreshExpiresIn": 2592000,
            "uidStr": uid,
            "uid": Int64(uid) ?? 0,
        ]
        guard let data = try? JSONSerialization.data(withJSONObject: payload),
              let json = String(data: data, encoding: .utf8)
        else { return "{}" }
        return json
    }

    public var webCookies: String? {
        defaults.string(forKey: Self.webCookiesKey).flatMap { $0.isEmpty ? nil : $0 }
    }

    public func setWebCookies(_ cookie: String) {
        let trimmed = cookie.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        defaults.set(trimmed, forKey: Self.webCookiesKey)
    }

    public func cacheScad(for info: ParametricInfo, text: String) {
        defaults.set(text, forKey: scadCacheKey(info))
    }

    public func cachedScad(for info: ParametricInfo) -> String? {
        defaults.string(forKey: scadCacheKey(info)).flatMap { $0.isEmpty ? nil : $0 }
    }

    public func cachePayload(for info: ParametricInfo, body: String) {
        defaults.set(body, forKey: payloadCacheKey(info))
    }

    public func cachedPayload(for info: ParametricInfo) -> String? {
        defaults.string(forKey: payloadCacheKey(info)).flatMap { $0.isEmpty ? nil : $0 }
    }

    private func scadCacheKey(_ info: ParametricInfo) -> String {
        "slicepilot.mw_scad.\(info.designId).\(info.unikey)"
    }

    private func payloadCacheKey(_ info: ParametricInfo) -> String {
        "slicepilot.mw_pmm_payload.\(info.designId).\(info.unikey)"
    }

    // MARK: - Loading OpenSCAD Source

    public func loadScad(info: ParametricInfo) async -> String? {
        guard info.modelType == "scad" else { return nil }
        if let cached = cachedScad(for: info), Self.looksLikeScad(cached) {
            return cached
        }
        if info.modelUrl.hasPrefix("http"),
           let text = try? await getRaw(urlString: info.modelUrl, html: false),
           Self.looksLikeScad(text) {
            return text
        }
        if let signed = try? await signModelFile(info: info),
           let text = try? await getRaw(urlString: signed, html: false),
           Self.looksLikeScad(text) {
            return text
        }
        if let raw = try? await authed(method: "GET", urlString: "\(Self.site)/api/v1/design-service/design/\(info.designId)", body: nil),
           let data = raw.data(using: .utf8),
           let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
           let ext = obj["designExtension"] as? [String: Any],
           let files = ext["model_files"] as? [[String: Any]] {
            for f in files {
                let mu = ModelBrowserHTTP.stringValue(f["modelUrl"]) ?? ""
                let ukey = ModelBrowserHTTP.stringValue(f["unikey"]) ?? ""
                let mtype = ModelBrowserHTTP.stringValue(f["modelType"]) ?? ""
                let matchesKey = info.unikey.isEmpty || ukey == info.unikey
                if mtype == "scad", matchesKey, mu.hasPrefix("http"),
                   let text = try? await getRaw(urlString: mu, html: false),
                   Self.looksLikeScad(text) {
                    return text
                }
            }
        }
        if let makeId = await makeIdFor(info: info) {
            if let h = try? await authed(method: "GET", urlString: "\(Self.gateway)/creation-executor-service/my/scad/history?makeId=\(makeId)", body: nil),
               let scad = Self.findScadInJSON(h) {
                return scad
            }
            if let mk = try? await authed(method: "GET", urlString: "\(Self.gateway)/creation-service/my/make/\(makeId)", body: nil),
               let scad = Self.findScadInJSON(mk) {
                return scad
            }
        }
        return await fetchScadSource(designId: info.designId, unikey: info.unikey, modelName: info.modelName)
    }

    // MARK: - Render via `scad/modelv2`

    /// MakerWorld only accepts its own machine names; the mesh is sliced locally with the user's profile.
    private static let makerWorldPrinter = "Bambu Lab A1 mini"
    private static let makerWorldNozzle = 0.4
    private static let maxSavedVersions = 20

    /// POSTs the edited OpenSCAD source for rendering and polls to completion
    /// (`MakerworldCustomizer.kt:render` - keep the request shape identical).
    public func render(
        scad: String,
        info: ParametricInfo,
        onStatus: @escaping @Sendable (String) -> Void
    ) async throws -> MakerworldRenderJob {
        onStatus(String(localized: "Submitting to MakerWorld…"))
        let makeId = await makeIdFor(info: info)
        if info.isProtected, let makeId {
            await saveCustomization(makeId: makeId, paramsJson: Self.paramsJsonFromScad(scad))
        }

        // MakerWorld keys its render cache by source hash and can answer a cache hit
        // with an empty mesh URL, so append a harmless timestamp comment.
        let freshScad = "\(scad)\n// generated \(Int64(Date().timeIntervalSince1970 * 1000))\n"
        let encodedCode = Data(freshScad.utf8).base64EncodedString()
        let baseFlags = "--backend=manifold\n--enable=fast-csg\n--enable=textmetrics\n--enable=roof\n--colorscheme=AllWhite"
        let encodedProtectedParams = Data(Self.buildProtectedOpenScadParams(baseFlags: baseFlags, scad: scad).utf8)
            .base64EncodedString()
        let designIdValue: Any = Int64(info.designId) ?? info.designId

        var payload: [String: Any]
        if info.isProtected,
           let cached = cachedPayload(for: info),
           let d = cached.data(using: .utf8),
           var parsed = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any] {
            parsed["code"] = encodedCode
            parsed["params"] = encodedProtectedParams
            // MakerWorld's mobile WebView can send the first template's uniqueKey for secondary files.
            if !info.unikey.isEmpty { parsed["uniqueKey"] = info.unikey }
            payload = parsed
        } else if info.isProtected {
            payload = [
                "code": encodedCode,
                "params": encodedProtectedParams,
                "type": "obj",
                "color": "#ffffff",
                "designId": designIdValue,
                "isClosedSource": true,
                "uniqueKey": info.unikey,
            ]
        } else {
            // OBJ + MTL keeps OpenSCAD color(...) parts apart, so they can become a multi-colour 3MF.
            payload = [
                "code": encodedCode,
                "params": Data(baseFlags.utf8).base64EncodedString(),
                "designId": designIdValue,
                "key": info.unikey,
                "isProtected": false,
                "isFusion": false,
                "type": "obj",
                "color": "#ffffff",
                "devProductName": Self.makerWorldPrinter,
                "nozzle": Self.makerWorldNozzle,
            ]
        }
        if let makeId { payload["makeId"] = Int64(makeId) ?? makeId }

        let bodyData = try JSONSerialization.data(withJSONObject: payload)
        let submitText = try await authed(
            method: "POST",
            urlString: "\(Self.gateway)/creation-executor-service/scad/modelv2",
            body: String(data: bodyData, encoding: .utf8) ?? "{}"
        )
        guard let first = Self.jsonObject(submitText) else {
            throw MakerworldCustomizerError.message(String(localized: "Unexpected response from MakerWorld customizer."))
        }
        guard let jobId = ModelBrowserHTTP.stringValue(first["id"]), !jobId.isEmpty else {
            throw MakerworldCustomizerError.message(String(localized: "MakerWorld did not accept the model for rendering."))
        }

        var last = first
        var objUrl = Self.httpString(first["objUrl"])
        var stlUrl = Self.httpString(first["stlUrl"]) ?? Self.firstStlUrl(first)
        var status = ModelBrowserHTTP.stringValue(first["status"]) ?? "waiting"
        var tries = 0
        while !["success", "failed", "error"].contains(status) && tries < 150 {
            try await Task.sleep(for: .seconds(2))
            let pollText = try await authed(
                method: "GET",
                urlString: "\(Self.gateway)/creation-executor-service/scad/modelv2?id=\(ModelBrowserHTTP.urlEncode(jobId))",
                body: nil
            )
            tries += 1
            guard let j = Self.jsonObject(pollText) else { continue }
            last = j
            status = ModelBrowserHTTP.stringValue(j["status"]) ?? "waiting"
            objUrl = Self.httpString(j["objUrl"]) ?? objUrl
            stlUrl = Self.httpString(j["stlUrl"]) ?? Self.firstStlUrl(j) ?? stlUrl
            onStatus(status == "waiting" ? String(localized: "Queued at MakerWorld…") : String(localized: "Generating model…"))
        }
        guard status == "success" else {
            if !["failed", "error"].contains(status) {
                throw MakerworldCustomizerError.message(String(localized: "MakerWorld customizer timed out. Please try again."))
            }
            let why = ModelBrowserHTTP.stringValue(last["errMsg"]).flatMap { $0.isEmpty ? nil : $0 } ?? status
            if why.range(of: "top level object is empty", options: .caseInsensitive) != nil {
                throw MakerworldCustomizerError.message(
                    String(localized: "MakerWorld produced an empty model — with these values nothing is left to print (e.g. text set to empty, a size of 0, or everything unchecked).")
                )
            }
            throw MakerworldCustomizerError.message(String(localized: "MakerWorld failed to generate the model (\(why))."))
        }
        guard objUrl != nil || stlUrl != nil else {
            throw MakerworldCustomizerError.message(String(localized: "MakerWorld returned no model link."))
        }
        return MakerworldRenderJob(id: jobId, objUrl: objUrl, stlUrl: stlUrl, mtlUrl: Self.httpString(last["mtlUrl"]))
    }

    /// Submits Fusion 360 (`.f3d`) parameter values to MakerWorld's `creation-service/fusion/stl`
    /// endpoint and polls until the STL URL is ready (mirrors `MakerworldCustomizer.kt:renderFusion`).
    public func renderFusion(
        parametersJson: String,
        info: ParametricInfo,
        onStatus: @escaping @Sendable (String) -> Void
    ) async throws -> MakerworldRenderJob {
        let designIdValue: Any = Int64(info.designId) ?? info.designId
        let body: [String: Any] = [
            "designId": designIdValue,
            "uniqueKey": info.unikey,
            "parameters": parametersJson,
        ]
        let bodyData = try JSONSerialization.data(withJSONObject: body)
        onStatus(String(localized: "Submitting to MakerWorld…"))
        let submitText = try await authed(
            method: "POST",
            urlString: "\(Self.gateway)/creation-service/fusion/stl",
            body: String(data: bodyData, encoding: .utf8) ?? "{}"
        )
        guard let first = Self.jsonObject(submitText) else {
            throw MakerworldCustomizerError.message(String(localized: "Unexpected response from MakerWorld customizer."))
        }
        let jobId = ModelBrowserHTTP.stringValue(first["id"]) ?? ""
        if let stl = Self.httpString(first["stlUrl"]) {
            return MakerworldRenderJob(id: jobId.isEmpty ? "fusion" : jobId, objUrl: nil, stlUrl: stl, mtlUrl: nil)
        }
        guard !jobId.isEmpty else {
            throw MakerworldCustomizerError.message(String(localized: "MakerWorld did not accept the model for rendering."))
        }

        let encodedId = ModelBrowserHTTP.urlEncode(jobId)
        var tries = 0
        while tries < 120 {
            try await Task.sleep(for: .seconds(2))
            let pollText = try await authed(
                method: "GET",
                urlString: "\(Self.gateway)/creation-service/fusion/stl?id=\(encodedId)",
                body: nil
            )
            tries += 1
            guard let j = Self.jsonObject(pollText) else { continue }
            let status = ModelBrowserHTTP.stringValue(j["status"]) ?? ""
            let stl = Self.httpString(j["stlUrl"])
            if status == "success", let stl {
                return MakerworldRenderJob(id: jobId, objUrl: nil, stlUrl: stl, mtlUrl: nil)
            }
            if ["failed", "error", "timeout"].contains(status) {
                let why = ModelBrowserHTTP.stringValue(j["errMsg"]).flatMap { $0.isEmpty ? nil : $0 } ?? status
                throw MakerworldCustomizerError.message(
                    String(localized: "MakerWorld could not generate this Fusion variant (\(why)). Try adjusting values closer to the defaults or open the MakerWorld editor.")
                )
            }
            onStatus(tries < 4 ? String(localized: "Generating model…") : String(localized: "Generating model… (\(tries * 2)s)"))
        }
        throw MakerworldCustomizerError.message(String(localized: "MakerWorld timed out while generating this Fusion model."))
    }

    // MARK: - Download + Unwrap + OBJ -> STL / multi-colour 3MF

    /// Downloads the generated mesh (`MakerworldCustomizer.kt:downloadMesh`): OBJ + MTL is preferred
    /// so multi-colour OpenSCAD models become multi-colour 3MFs.
    public func downloadResult(job: MakerworldRenderJob, stem: String) async throws -> URL {
        guard let downloadUrl = job.objUrl ?? job.stlUrl else {
            throw MakerworldCustomizerError.message(String(localized: "MakerWorld returned no model link."))
        }
        let raw = try await downloadBytes(downloadUrl)
        var mtlText: String?
        if job.objUrl != nil, let mtl = job.mtlUrl, let mtlData = try? await downloadBytes(mtl) {
            mtlText = String(data: mtlData, encoding: .utf8)
        }

        let (finalData, ext) = try Self.normalizeMesh(raw, mtlText: mtlText, modelName: stem)
        let dir = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first!
            .appendingPathComponent("downloads", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let safeStem = stem.replacingOccurrences(of: #"[^A-Za-z0-9._-]"#, with: "_", options: .regularExpression)
        let baseName = safeStem.isEmpty ? "customized" : String(safeStem.prefix(48))
        let outURL = dir.appendingPathComponent("\(baseName)_custom_\(Int(Date().timeIntervalSince1970)).\(ext)")
        try finalData.write(to: outURL, options: .atomic)
        return outURL
    }

    private func downloadBytes(_ urlString: String) async throws -> Data {
        guard let url = URL(string: urlString) else {
            throw MakerworldCustomizerError.message(String(localized: "Invalid generated model URL."))
        }
        var req = URLRequest(url: url)
        req.timeoutInterval = 180
        req.setValue(Self.userAgent, forHTTPHeaderField: "User-Agent")
        if let c = webCookies { req.setValue(c, forHTTPHeaderField: "Cookie") }
        if !accessToken.isEmpty, urlString.hasPrefix(Self.site) || urlString.contains("bambulab.com") {
            req.setValue("Bearer \(accessToken)", forHTTPHeaderField: "Authorization")
        }
        let (data, resp) = try await URLSession.shared.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200...299).contains(code), !data.isEmpty else {
            throw MakerworldCustomizerError.message(String(localized: "Downloading the model failed (HTTP \(code))."))
        }
        return data
    }

    /// ZIP -> `.3mf` as is; `MW 1.0` envelope unwrapped; OBJ with 2+ materials -> multi-colour
    /// `.3mf`; other OBJ -> binary STL; anything else -> `.stl` (`MakerworldCustomizer.kt:writeNormalizedMesh`).
    static func normalizeMesh(_ raw: Data, mtlText: String?, modelName: String) throws -> (Data, String) {
        if raw.count >= 4, raw[raw.startIndex] == 0x50, raw[raw.startIndex + 1] == 0x4B,
           raw[raw.startIndex + 2] == 0x03, raw[raw.startIndex + 3] == 0x04 {
            return (raw, "3mf")
        }
        let bytes = unwrapMakerWorldContainer(raw)
        guard looksLikeObj(bytes) else { return (bytes, "stl") }
        guard let objText = String(data: bytes, encoding: .utf8) else {
            throw MakerworldCustomizerError.message(String(localized: "MakerWorld's mesh could not be converted to STL."))
        }
        if let multi = objToMultiColour3mf(objText, mtl: mtlText, modelName: modelName) {
            return (multi, "3mf")
        }
        guard let stl = objToStlBytes(objText) else {
            throw MakerworldCustomizerError.message(String(localized: "MakerWorld's mesh could not be converted to STL."))
        }
        return (stl, "stl")
    }

    /// Parses a `scad/modelv2` JSON response captured by `MakerWorldWebViewScreen`.
    public static func parseJobFromJSONString(_ text: String) -> MakerworldRenderJob? {
        guard let obj = jsonObject(text) else { return nil }
        return parseJobFromResponse(obj)
    }

    private static func parseJobFromResponse(_ obj: [String: Any]) -> MakerworldRenderJob? {
        let dataObj = (obj["data"] as? [String: Any]) ?? obj
        if let status = ModelBrowserHTTP.stringValue(dataObj["status"]), !status.isEmpty, status != "success" {
            return nil
        }
        let id = ModelBrowserHTTP.stringValue(dataObj["id"]) ?? ModelBrowserHTTP.stringValue(obj["id"]) ?? "web"
        let stl = httpString(dataObj["stlUrl"]) ?? firstStlUrl(dataObj)
            ?? httpString(dataObj["stl_url"]) ?? httpString(dataObj["threemfUrl"])
        let objUrl = httpString(dataObj["objUrl"]) ?? httpString(dataObj["obj_url"])
        guard stl != nil || objUrl != nil else { return nil }
        return MakerworldRenderJob(id: id, objUrl: objUrl, stlUrl: stl, mtlUrl: httpString(dataObj["mtlUrl"]))
    }

    /// MakerWorld returns `stlUrl` on older responses and a `stlUrls` array on newer ones.
    private static func firstStlUrl(_ obj: [String: Any]) -> String? {
        (obj["stlUrls"] as? [Any])?.lazy.compactMap { httpString($0) }.first
    }

    private static func httpString(_ v: Any?) -> String? {
        guard let s = ModelBrowserHTTP.stringValue(v), s.hasPrefix("http") else { return nil }
        return s
    }

    private static func jsonObject(_ text: String) -> [String: Any]? {
        guard let d = text.data(using: .utf8) else { return nil }
        return (try? JSONSerialization.jsonObject(with: d)) as? [String: Any]
    }

    // MARK: - Private Network Helpers

    private func authed(method: String, urlString: String, body: String?) async throws -> String {
        let tok = accessToken
        guard !tok.isEmpty else {
            throw MakerworldCustomizerError.message(String(localized: "Sign in with your Bambu Lab account to customize this model."))
        }
        guard let url = URL(string: urlString) else {
            throw MakerworldCustomizerError.message(String(localized: "Invalid MakerWorld URL."))
        }
        var req = URLRequest(url: url)
        req.httpMethod = method
        req.timeoutInterval = 45
        req.setValue(Self.userAgent, forHTTPHeaderField: "User-Agent")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.setValue("Bearer \(tok)", forHTTPHeaderField: "Authorization")
        req.setValue("MakerWorld", forHTTPHeaderField: "x-bbl-client-name")
        req.setValue("web", forHTTPHeaderField: "x-bbl-client-type")
        req.setValue("makerworld", forHTTPHeaderField: "x-bbl-app-source")
        req.setValue("en-US", forHTTPHeaderField: "x-bbl-language")
        req.setValue("true", forHTTPHeaderField: "x-bbl-region-global")
        if let c = webCookies { req.setValue(c, forHTTPHeaderField: "Cookie") }
        if let body {
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.httpBody = Data(body.utf8)
        }
        let (data, resp) = try await URLSession.shared.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        let text = String(data: data, encoding: .utf8) ?? ""
        if code == 401 || code == 403 {
            throw MakerworldCustomizerError.message(String(localized: "MakerWorld refused the request (HTTP \(code)). Sign in again with your Bambu Lab account."))
        }
        guard (200...299).contains(code) else {
            throw MakerworldCustomizerError.message(String(localized: "MakerWorld returned HTTP \(code)."))
        }
        return text
    }

    private func getRaw(urlString: String, html: Bool) async throws -> String {
        guard let url = URL(string: urlString) else { throw URLError(.badURL) }
        var req = URLRequest(url: url)
        req.timeoutInterval = 35
        req.setValue(Self.userAgent, forHTTPHeaderField: "User-Agent")
        req.setValue(html ? "text/html" : "*/*", forHTTPHeaderField: "Accept")
        if let c = webCookies { req.setValue(c, forHTTPHeaderField: "Cookie") }
        if !accessToken.isEmpty && urlString.hasPrefix(Self.site) {
            req.setValue("Bearer \(accessToken)", forHTTPHeaderField: "Authorization")
        }
        let (data, resp) = try await URLSession.shared.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200...299).contains(code) else { throw URLError(.badServerResponse) }
        return String(data: data, encoding: .utf8) ?? ""
    }

    private func signModelFile(info: ParametricInfo) async throws -> String? {
        let q = "key=\(ModelBrowserHTTP.urlEncode(info.unikey))"
            + "&modelFileName=\(ModelBrowserHTTP.urlEncode(info.modelFileName))"
            + "&modelType=scad&type=preview"
            + "&modelName=\(ModelBrowserHTTP.urlEncode(info.modelName))"
            + "&dirName=\(ModelBrowserHTTP.urlEncode(info.dirName))"
        let body = try await authed(method: "GET", urlString: "\(Self.site)/api/v1/design-service/design/\(info.designId)/model?\(q)", body: nil)
        guard let d = body.data(using: .utf8),
              let obj = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any],
              let url = ModelBrowserHTTP.stringValue(obj["url"]),
              url.hasPrefix("http")
        else { return nil }
        return url
    }

    private func makeIdFor(info: ParametricInfo) async -> String? {
        if let raw = try? await authed(method: "GET", urlString: "\(Self.gateway)/creation-service/scad/gethistoryid?uniqueKey=\(ModelBrowserHTTP.urlEncode(info.unikey))", body: nil),
           let d = raw.data(using: .utf8),
           let obj = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any],
           let id = ModelBrowserHTTP.stringValue(obj["makeId"]) ?? ModelBrowserHTTP.stringValue(obj["id"]),
           !id.isEmpty {
            return id
        }
        let bodyStr = #"{"uniqueKey":"\#(info.unikey)","category":6}"#
        if let raw = try? await authed(method: "POST", urlString: "\(Self.gateway)/creation-service/my/createfromdesign/\(info.designId)", body: bodyStr),
           let d = raw.data(using: .utf8),
           let obj = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any],
           let id = ModelBrowserHTTP.stringValue(obj["makeId"]) ?? ModelBrowserHTTP.stringValue(obj["id"]),
           !id.isEmpty {
            return id
        }
        return nil
    }

    /// Saves the edited values onto a make via `PUT creation-executor-service/my/scad/history`
    /// (POST returns 405). `history` is a JSON-encoded string holding the array of saved entries.
    private func saveCustomization(makeId: String, paramsJson: String) async {
        let fmt = DateFormatter()
        fmt.locale = Locale(identifier: "en_US_POSIX")
        fmt.dateFormat = "yyyy-MM-dd HH:mm"
        let entry: [String: Any] = [
            "isCollected": false,
            "name": fmt.string(from: Date()),
            "time": Int64(Date().timeIntervalSince1970 * 1000),
            "params": paramsJson,
        ]
        var previous: [Any] = []
        if let raw = try? await authed(method: "GET", urlString: "\(Self.gateway)/creation-executor-service/my/scad/history?makeId=\(makeId)", body: nil),
           let stored = Self.jsonObject(raw).flatMap({ ModelBrowserHTTP.stringValue($0["history"]) }),
           let d = stored.data(using: .utf8),
           let arr = (try? JSONSerialization.jsonObject(with: d)) as? [Any] {
            previous = Array(arr.prefix(Self.maxSavedVersions))
        }
        guard let mergedData = try? JSONSerialization.data(withJSONObject: [entry] + previous),
              let mergedStr = String(data: mergedData, encoding: .utf8)
        else { return }
        let makeVal: Any = Int64(makeId) ?? makeId
        let reqObj: [String: Any] = ["makeId": makeVal, "history": mergedStr]
        guard let reqData = try? JSONSerialization.data(withJSONObject: reqObj),
              let reqStr = String(data: reqData, encoding: .utf8)
        else { return }
        _ = try? await authed(method: "PUT", urlString: "\(Self.gateway)/creation-executor-service/my/scad/history", body: reqStr)
    }

    private func fetchScadSource(designId: String, unikey: String, modelName: String) async -> String? {
        let url = "\(Self.site)/en/makerlab/parametricModelMaker?designId=\(designId)"
            + "&modelName=\(ModelBrowserHTTP.urlEncode(modelName))&protected=true&unikey=\(ModelBrowserHTTP.urlEncode(unikey))"
        guard let html = try? await getRaw(urlString: url, html: true) else { return nil }
        for pattern in [#""scadContent":"((?:\\.|[^"\\])*)""#, #""scad":"((?:\\.|[^"\\])*)""#] {
            if let re = try? NSRegularExpression(pattern: pattern),
               let m = re.firstMatch(in: html, range: NSRange(html.startIndex..<html.endIndex, in: html)),
               let r = Range(m.range(at: 1), in: html) {
                let literal = "\"\(html[r])\""
                if let d = literal.data(using: .utf8),
                   let decoded = (try? JSONSerialization.jsonObject(with: d, options: .fragmentsAllowed)) as? String,
                   Self.looksLikeScad(decoded) {
                    return decoded
                }
            }
        }
        return nil
    }

    /// Newline-delimited OpenSCAD CLI args (`params` in `modelv2`) for closed-source designs:
    /// every edited customizer value is passed as `-Dname=value` (MakerWorld rejects a newline
    /// between `-D` and `name=value` with HTTP 400).
    static func buildProtectedOpenScadParams(baseFlags: String, scad: String) -> String {
        var out = baseFlags.replacingOccurrences(of: #"\s+$"#, with: "", options: .regularExpression)
        for p in ScadCustomizer.parse(scad) where p.isVisibleInForm {
            out += "\n-D\(p.name)=\(p.value)"
        }
        return out
    }

    /// The values in `scad` the way a MakerWorld make stores them: `name -> value` strings,
    /// with quoted strings unquoted (`MakerworldCustomizer.kt:paramsJsonFromScad`).
    static func paramsJsonFromScad(_ scad: String) -> String {
        var dict: [String: String] = [:]
        for p in ScadCustomizer.parse(scad) where p.isVisibleInForm {
            switch p.kind {
            case .text(let quoted, _, _), .choice(_, let quoted):
                dict[p.name] = quoted ? ScadCustomizer.unquoteScadString(p.value) : p.value
            default:
                dict[p.name] = p.value
            }
        }
        guard let d = try? JSONSerialization.data(withJSONObject: dict),
              let s = String(data: d, encoding: .utf8)
        else { return "{}" }
        return s
    }

    private static func looksLikeScad(_ text: String) -> Bool {
        guard text.count >= 40 else { return false }
        let head = String(text.prefix(64))
        if head.hasPrefix("MW 1.0") { return false }
        if head.trimmingCharacters(in: .whitespacesAndNewlines).hasPrefix("<") { return false }
        return text.contains("=") && text.contains(";")
    }

    private static func findScadInJSON(_ raw: String) -> String? {
        guard let d = raw.data(using: .utf8),
              let obj = try? JSONSerialization.jsonObject(with: d)
        else { return nil }
        func scan(_ v: Any) -> String? {
            if let s = v as? String, s.count > 100, looksLikeScad(s) { return s }
            if let dict = v as? [String: Any] {
                for val in dict.values { if let hit = scan(val) { return hit } }
            }
            if let arr = v as? [Any] {
                for val in arr { if let hit = scan(val) { return hit } }
            }
            return nil
        }
        return scan(obj)
    }

    private static func looksLikeObj(_ data: Data) -> Bool {
        let head = String(decoding: data.prefix(4096), as: UTF8.self)
        return head.contains("mtllib")
            || head.range(of: #"(?m)^\s*v\s+[0-9.-]"#, options: .regularExpression) != nil
    }

    /// Unwraps MakerWorld's 80-byte `MW 1.0 ...` container header (`MakerworldCustomizer.kt:unwrapMakerWorldContainer`).
    public static func unwrapMakerWorldContainer(_ data: Data) -> Data {
        guard data.count >= 84,
              let prefix = String(data: data.prefix(3), encoding: .ascii),
              prefix == "MW "
        else { return data }

        let triCount = UInt32(data[80])
            | (UInt32(data[81]) << 8)
            | (UInt32(data[82]) << 16)
            | (UInt32(data[83]) << 24)
        if triCount > 0 && UInt64(84) + UInt64(triCount) * 50 == UInt64(data.count) {
            return data
        }
        let body = data.subdata(in: 80..<data.count)
        let trimmed = (String(data: body, encoding: .utf8) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.hasPrefix("outer loop") {
            return Data(("solid Model\nfacet normal 0 0 0\n" + trimmed).utf8)
        } else if trimmed.hasPrefix("vertex ") {
            return Data(("solid Model\nfacet normal 0 0 0\nouter loop\n" + trimmed).utf8)
        } else if trimmed.hasPrefix("facet ") {
            return Data(("solid Model\n" + trimmed).utf8)
        }
        return body
    }

    /// Parses an OpenSCAD `.mtl` into `materialName -> #RRGGBB`.
    static func parseMtlColors(_ mtl: String?) -> [String: String] {
        guard let mtl, !mtl.isEmpty else { return [:] }
        var out: [String: String] = [:]
        var current: String?
        for rawLine in mtl.components(separatedBy: .newlines) {
            let line = rawLine.trimmingCharacters(in: .whitespaces)
            if line.lowercased().hasPrefix("newmtl ") {
                current = String(line.dropFirst(7)).trimmingCharacters(in: .whitespaces)
            } else if let cur = current, line.lowercased().hasPrefix("kd ") {
                let parts = line.dropFirst(3).split(whereSeparator: { $0 == " " || $0 == "\t" })
                guard parts.count >= 3 else { continue }
                let c = parts.prefix(3).map { Int(((Double($0) ?? 0).clamped01 * 255).rounded()) }
                out[cur] = String(format: "#%02X%02X%02X", c[0], c[1], c[2])
            }
        }
        return out
    }

    /// Multi-material OBJ (+ MTL) -> Bambu/Orca multi-colour `.3mf`: one component per `usemtl`
    /// group, each on its own extruder, colours in `filament_colour`. Nil for fewer than 2 materials
    /// (`MakerworldCustomizer.kt:objToMultiColour3mfBytes`).
    static func objToMultiColour3mf(_ obj: String, mtl: String?, modelName: String) -> Data? {
        var verts: [(Float, Float, Float)] = []
        var order: [String] = []
        var groups: [String: [(Int, Int, Int)]] = [:]
        var currentMat = "default"
        for rawLine in obj.components(separatedBy: .newlines) {
            let line = rawLine.trimmingCharacters(in: .whitespaces)
            if line.lowercased().hasPrefix("usemtl ") {
                let m = String(line.dropFirst(7)).trimmingCharacters(in: .whitespaces)
                currentMat = m.isEmpty ? "default" : m
            } else if line.hasPrefix("v ") || line.hasPrefix("v\t") {
                let p = line.dropFirst().split(whereSeparator: { $0 == " " || $0 == "\t" })
                guard p.count >= 3, let x = Float(p[0]), let y = Float(p[1]), let z = Float(p[2]) else { return nil }
                verts.append((x, y, z))
            } else if line.hasPrefix("f ") || line.hasPrefix("f\t") {
                let tokens = line.dropFirst().split(whereSeparator: { $0 == " " || $0 == "\t" })
                guard tokens.count >= 3 else { return nil }
                var idx: [Int] = []
                for tok in tokens {
                    guard let rawIdx = Int(tok.split(separator: "/", omittingEmptySubsequences: false).first ?? "") else { return nil }
                    let resolved = rawIdx < 0 ? verts.count + rawIdx + 1 : rawIdx
                    guard resolved >= 1, resolved <= verts.count else { return nil }
                    idx.append(resolved - 1)
                }
                if groups[currentMat] == nil { order.append(currentMat) }
                for i in 1..<(idx.count - 1) {
                    groups[currentMat, default: []].append((idx[0], idx[i], idx[i + 1]))
                }
            }
        }
        let nonEmpty = order.filter { !(groups[$0]?.isEmpty ?? true) }
        guard !verts.isEmpty, nonEmpty.count >= 2 else { return nil }

        let mtlColors = parseMtlColors(mtl)
        let palette = ["#F5F5F5", "#E53935", "#1E88E5", "#43A047", "#FDD835", "#8E24AA"]
        let colours = nonEmpty.enumerated().map { i, mat -> String in
            if let c = mtlColors[mat] { return c }
            if mat.range(of: #"^#[0-9a-fA-F]{6}$"#, options: .regularExpression) != nil { return mat.uppercased() }
            return palette[i % palette.count]
        }
        let safeName = xmlEscape(modelName.isEmpty ? "Custom Model" : modelName)
        let assemblyId = nonEmpty.count + 1

        var xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
        xml += "<model unit=\"millimeter\" xml:lang=\"en-US\" xmlns=\"http://schemas.microsoft.com/3dmanufacturing/core/2015/02\" "
        xml += "xmlns:BambuStudio=\"http://schemas.bambulab.com/package/2021\" xmlns:p=\"http://schemas.microsoft.com/3dmanufacturing/production/2015/06\">\n"
        xml += " <metadata name=\"Application\">BambuStudio-01.09.03.50</metadata>\n <resources>\n"
        for (i, mat) in nonEmpty.enumerated() {
            var remap: [Int: Int] = [:]
            var local: [(Float, Float, Float)] = []
            var tris: [(Int, Int, Int)] = []
            func li(_ g: Int) -> Int {
                if let l = remap[g] { return l }
                remap[g] = local.count
                local.append(verts[g])
                return local.count - 1
            }
            for t in groups[mat] ?? [] { tris.append((li(t.0), li(t.1), li(t.2))) }
            xml += "  <object id=\"\(i + 1)\" type=\"model\" name=\"\(xmlEscape("Color \(i + 1) (\(mat))"))\">\n   <mesh>\n    <vertices>\n"
            for v in local { xml += "     <vertex x=\"\(v.0)\" y=\"\(v.1)\" z=\"\(v.2)\"/>\n" }
            xml += "    </vertices>\n    <triangles>\n"
            for t in tris { xml += "     <triangle v1=\"\(t.0)\" v2=\"\(t.1)\" v3=\"\(t.2)\"/>\n" }
            xml += "    </triangles>\n   </mesh>\n  </object>\n"
        }
        // One assembly keeps every colour part locked at its exact relative position.
        xml += "  <object id=\"\(assemblyId)\" type=\"model\" name=\"\(safeName)\">\n   <components>\n"
        for i in 1...nonEmpty.count {
            xml += "    <component objectid=\"\(i)\" transform=\"1 0 0 0 1 0 0 0 1 0 0 0\"/>\n"
        }
        xml += "   </components>\n  </object>\n </resources>\n <build>\n"
        xml += "  <item objectid=\"\(assemblyId)\" printable=\"1\"/>\n </build>\n</model>\n"

        var settings = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<config>\n  <object id=\"\(assemblyId)\">\n"
        settings += "    <metadata key=\"name\" value=\"\(safeName)\"/>\n    <metadata key=\"extruder\" value=\"1\"/>\n"
        for (i, mat) in nonEmpty.enumerated() {
            settings += "    <part id=\"\(i + 1)\" subtype=\"normal_part\">\n"
            settings += "      <metadata key=\"name\" value=\"\(xmlEscape("Color \(i + 1) (\(mat))"))\"/>\n"
            settings += "      <metadata key=\"extruder\" value=\"\(i + 1)\"/>\n    </part>\n"
        }
        settings += "  </object>\n</config>\n"

        let project: [String: Any] = [
            "filament_colour": colours,
            "filament_type": Array(repeating: "PLA", count: colours.count),
            "filament_settings_id": Array(repeating: "Generic PLA", count: colours.count),
        ]
        guard let projectData = try? JSONSerialization.data(withJSONObject: project, options: [.prettyPrinted]) else { return nil }

        let contentTypes = """
        <?xml version="1.0" encoding="UTF-8"?>
        <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
         <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
         <Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/>
         <Default Extension="config" ContentType="text/plain"/>
        </Types>

        """
        let rels = """
        <?xml version="1.0" encoding="UTF-8"?>
        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
         <Relationship Target="/3D/3dmodel.model" Id="rel-1" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"/>
        </Relationships>

        """
        return BambuCloudPrintManager.buildMultiEntryZip([
            ("[Content_Types].xml", Data(contentTypes.utf8)),
            ("_rels/.rels", Data(rels.utf8)),
            ("3D/3dmodel.model", Data(xml.utf8)),
            ("Metadata/model_settings.config", Data(settings.utf8)),
            ("Metadata/project_settings.config", projectData),
        ])
    }

    private static func xmlEscape(_ s: String) -> String {
        s.replacingOccurrences(of: "&", with: "&amp;")
            .replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;")
            .replacingOccurrences(of: "\"", with: "&quot;")
            .replacingOccurrences(of: "'", with: "&apos;")
    }

    /// Converts Wavefront OBJ text to binary STL bytes (`MakerworldCustomizer.kt:objToStlBytes`).
    public static func objToStlBytes(_ obj: String) -> Data? {
        var verts: [(Float, Float, Float)] = []
        verts.reserveCapacity(4096)
        var faces: [(Int, Int, Int)] = []
        faces.reserveCapacity(4096)

        for rawLine in obj.components(separatedBy: .newlines) {
            let line = rawLine.trimmingCharacters(in: .whitespaces)
            if line.hasPrefix("v ") || line.hasPrefix("v\t") {
                let parts = line.dropFirst().split(whereSeparator: { $0 == " " || $0 == "\t" })
                guard parts.count >= 3,
                      let x = Float(parts[0]), let y = Float(parts[1]), let z = Float(parts[2])
                else { continue }
                verts.append((x, y, z))
            } else if line.hasPrefix("f ") || line.hasPrefix("f\t") {
                let tokens = line.dropFirst().split(whereSeparator: { $0 == " " || $0 == "\t" })
                guard tokens.count >= 3 else { continue }
                var idx: [Int] = []
                idx.reserveCapacity(tokens.count)
                var valid = true
                for tok in tokens {
                    let first = tok.split(separator: "/").first.map(String.init) ?? ""
                    guard let rawIdx = Int(first) else { valid = false; break }
                    let resolved = rawIdx < 0 ? verts.count + rawIdx + 1 : rawIdx
                    guard resolved >= 1 && resolved <= verts.count else { valid = false; break }
                    idx.append(resolved - 1)
                }
                guard valid else { continue }
                for i in 1..<(idx.count - 1) {
                    faces.append((idx[0], idx[i], idx[i + 1]))
                }
            }
        }
        guard !verts.isEmpty, !faces.isEmpty else { return nil }

        var out = Data(capacity: 84 + faces.count * 50)
        out.append(Data(count: 80))
        var countLE = UInt32(faces.count).littleEndian
        withUnsafeBytes(of: &countLE) { out.append(contentsOf: $0) }

        @inline(__always)
        func appendFloat(_ v: Float) {
            var bits = v.bitPattern.littleEndian
            withUnsafeBytes(of: &bits) { out.append(contentsOf: $0) }
        }

        var zeroAttr: UInt16 = 0
        for (i0, i1, i2) in faces {
            let v0 = verts[i0], v1 = verts[i1], v2 = verts[i2]
            let ux = v1.0 - v0.0, uy = v1.1 - v0.1, uz = v1.2 - v0.2
            let wx = v2.0 - v0.0, wy = v2.1 - v0.1, wz = v2.2 - v0.2
            var nx = uy * wz - uz * wy
            var ny = uz * wx - ux * wz
            var nz = ux * wy - uy * wx
            let len = (nx * nx + ny * ny + nz * nz).squareRoot()
            if len > 1e-6 { nx /= len; ny /= len; nz /= len }
            appendFloat(nx); appendFloat(ny); appendFloat(nz)
            appendFloat(v0.0); appendFloat(v0.1); appendFloat(v0.2)
            appendFloat(v1.0); appendFloat(v1.1); appendFloat(v1.2)
            appendFloat(v2.0); appendFloat(v2.1); appendFloat(v2.2)
            withUnsafeBytes(of: &zeroAttr) { out.append(contentsOf: $0) }
        }
        return out
    }
}

private extension Double {
    var clamped01: Double { Swift.min(Swift.max(self, 0), 1) }
}
