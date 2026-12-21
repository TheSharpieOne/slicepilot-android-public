//
//  ModelBrowserClient.swift
//
//  Phase 5 port of the four site HTTP clients from
//  `android/app/src/main/java/world/yemyat/slicepilot/repo/ModelBrowser.kt`:
//  - PrintablesApi  (GraphQL: popular, search, detail, downloadLink, commentsPage)
//  - MakerworldApi  (Bambu gateway: popular, search, detail, commentsPage, downloadUrl, bambuLogin)
//  - NexprintApi    (Elegoo gateway: popular, search, detail, flatComments, presignedDownloadUrl)
//  - ThingiverseApi (REST API: popular, search, detail, flatComments)
//

import CommonCrypto
import Foundation

enum ModelBrowserError: LocalizedError {
    case message(String)
    case bambuVerificationRequired(String)
    case bambuTfaRequired(tfaKey: String, message: String)
    case bambuCaptchaRequired(String)

    var errorDescription: String? {
        switch self {
        case .message(let m): m
        case .bambuVerificationRequired(let m): m
        case .bambuTfaRequired(_, let m): m
        case .bambuCaptchaRequired(let m): m
        }
    }
}

struct BambuSession: Sendable {
    let accessToken: String
    let refreshToken: String
    let uid: String
}

// MARK: - Shared HTTP & text helpers

enum ModelBrowserHTTP {
    static let userAgent =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) SlicePilot/1.0 AppleWebKit/605.1.15 Mobile/15E148 Safari/604.1"

    static let modelExtensions = [".stl", ".3mf", ".zip"]

    /// Thrown when a MakerWorld download needs a Bambu Lab session. `ModelBrowser` compares against
    /// this exact (localized) text to flip `bambuSignedIn` off, so keep both sides on this one value.
    static var makerWorldSignInRequired: String {
        String(localized: "Sign in with your Bambu Lab account below to download from MakerWorld.")
    }

    static func isModelFile(_ name: String) -> Bool {
        let lower = name.lowercased()
        return modelExtensions.contains { lower.hasSuffix($0) }
    }

    static func extOf(_ name: String) -> String {
        let lower = name.lowercased()
        return modelExtensions.first { lower.hasSuffix($0) } ?? ".stl"
    }

    static func urlEncode(_ s: String) -> String {
        var allowed = CharacterSet.urlQueryAllowed
        allowed.remove(charactersIn: "&+=?#/")
        return s.addingPercentEncoding(withAllowedCharacters: allowed) ?? s
    }

    static func getData(
        urlString: String,
        headers: [String: String] = [:],
        timeout: TimeInterval = 20
    ) async throws -> (Data, Int) {
        guard let url = URL(string: urlString) else {
            throw ModelBrowserError.message(String(localized: "Invalid URL."))
        }
        var req = URLRequest(url: url, timeoutInterval: timeout)
        req.httpMethod = "GET"
        req.setValue(userAgent, forHTTPHeaderField: "User-Agent")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        for (k, v) in headers { req.setValue(v, forHTTPHeaderField: k) }
        let (data, resp) = try await URLSession.shared.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        return (data, code)
    }

    static func postJSON(
        urlString: String,
        body: [String: Any],
        headers: [String: String] = [:],
        timeout: TimeInterval = 20
    ) async throws -> (Data, Int) {
        guard let url = URL(string: urlString) else {
            throw ModelBrowserError.message(String(localized: "Invalid URL."))
        }
        var req = URLRequest(url: url, timeoutInterval: timeout)
        req.httpMethod = "POST"
        req.setValue(userAgent, forHTTPHeaderField: "User-Agent")
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        for (k, v) in headers { req.setValue(v, forHTTPHeaderField: k) }
        req.httpBody = try JSONSerialization.data(withJSONObject: body)
        let (data, resp) = try await URLSession.shared.data(for: req)
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        return (data, code)
    }

    static func getJSONObject(
        urlString: String,
        headers: [String: String] = [:]
    ) async throws -> [String: Any] {
        let (data, code) = try await getData(urlString: urlString, headers: headers)
        guard (200...299).contains(code) else {
            throw ModelBrowserError.message("HTTP \(code)")
        }
        guard let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw ModelBrowserError.message(String(localized: "Unexpected JSON response."))
        }
        return obj
    }

    static func getJSONArray(
        urlString: String,
        headers: [String: String] = [:]
    ) async throws -> [[String: Any]] {
        let (data, code) = try await getData(urlString: urlString, headers: headers)
        guard (200...299).contains(code) else {
            throw ModelBrowserError.message("HTTP \(code)")
        }
        guard let arr = try JSONSerialization.jsonObject(with: data) as? [[String: Any]] else {
            throw ModelBrowserError.message(String(localized: "Unexpected JSON array response."))
        }
        return arr
    }

    static func downloadFile(
        from urlString: String,
        to destination: URL,
        onProgress: @escaping @Sendable (Int) -> Void
    ) async throws -> URL {
        guard let url = URL(string: urlString) else {
            throw ModelBrowserError.message(String(localized: "Invalid download URL."))
        }
        var req = URLRequest(url: url, timeoutInterval: 60)
        req.setValue(userAgent, forHTTPHeaderField: "User-Agent")

        let delegate = DownloadTaskDelegate(destination: destination, onProgress: onProgress)
        let session = URLSession(configuration: .default, delegate: delegate, delegateQueue: nil)
        defer { session.finishTasksAndInvalidate() }

        return try await withCheckedThrowingContinuation { cont in
            delegate.start(session: session, request: req, continuation: cont)
        }
    }

    static func sanitizeFilename(_ name: String) -> String {
        let forbidden = CharacterSet(charactersIn: "/\\:*?\"<>|").union(.controlCharacters)
        return name.unicodeScalars.map { forbidden.contains($0) ? "_" : String($0) }.joined()
    }

    static func stripHtml(_ html: String) -> String {
        var s = html
        let replacements: [(String, String, NSRegularExpression.Options)] = [
            (#"<br\s*/?>"#, "\n", [.caseInsensitive]),
            (#"<hr\s*/?>"#, "\n\n", [.caseInsensitive]),
            (#"<li[^>]*>"#, "• ", [.caseInsensitive]),
            (#"</(?:li|tr)>"#, "\n", [.caseInsensitive]),
            (#"</(?:p|div|h[1-6]|blockquote|pre|section|article|ul|ol|table)>"#, "\n\n", [.caseInsensitive]),
            (#"<[^>]+>"#, "", []),
            (#"&nbsp;|&#0*160;|&#0?32;"#, " ", [.caseInsensitive]),
            (#"&quot;|&#0?34;"#, "\"", [.caseInsensitive]),
            (#"&apos;|&#0?39;"#, "'", [.caseInsensitive]),
            (#"^#{1,6}(?![0-9])[ \t]*"#, "", [.anchorsMatchLines]),
            (#"!\[[^\]]*\]\([^)]+\)"#, "", []),
            (#"\[([^\]]+)\]\(([^)]+)\)"#, "$1 ($2)", []),
            (#"\*\*([^*]+)\*\*"#, "$1", []),
            (#"~~([^~]+)~~"#, "$1", []),
        ]
        for (pattern, template, opts) in replacements {
            if let rx = try? NSRegularExpression(pattern: pattern, options: opts) {
                let range = NSRange(s.startIndex..<s.endIndex, in: s)
                s = rx.stringByReplacingMatches(in: s, range: range, withTemplate: template)
            }
        }
        s = s
            .replacingOccurrences(of: "&amp;", with: "&")
            .replacingOccurrences(of: "&lt;", with: "<")
            .replacingOccurrences(of: "&gt;", with: ">")
            .replacingOccurrences(of: "\\n", with: "\n")
        if let rx = try? NSRegularExpression(pattern: "\n{3,}") {
            let range = NSRange(s.startIndex..<s.endIndex, in: s)
            s = rx.stringByReplacingMatches(in: s, range: range, withTemplate: "\n\n")
        }
        return s.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// Port of `threadComments` (`ModelBrowser.kt:1195`): attaches reply rows under their root
    /// comment while keeping source ordering intact.
    static func threadComments(_ rows: [CommentPage.Row]) -> [ModelComment] {
        var rootOrder: [String] = []
        var byId: [String: ModelComment] = [:]
        var parentById: [String: String] = [:]

        for row in rows {
            let c = row.comment
            if byId[c.id] == nil {
                byId[c.id] = c
                if let parent = row.label, !parent.isEmpty {
                    parentById[c.id] = parent
                } else {
                    rootOrder.append(c.id)
                }
            }
        }

        // Resolve replies to their top-level root (handles 2-level and deeper reply chains).
        var repliesByRoot: [String: [ModelComment]] = [:]
        var orphans: [ModelComment] = []

        for row in rows {
            let c = row.comment
            guard let firstParent = parentById[c.id] else { continue }
            var rootId = firstParent
            var visited: Set<String> = [c.id]
            while let next = parentById[rootId], !visited.contains(next) {
                visited.insert(rootId)
                rootId = next
            }
            if byId[rootId] != nil {
                repliesByRoot[rootId, default: []].append(c)
            } else {
                orphans.append(c)
            }
        }

        var result: [ModelComment] = rootOrder.compactMap { id in
            guard var root = byId[id] else { return nil }
            if let replies = repliesByRoot[id], !replies.isEmpty {
                root.replies = replies
            }
            return root
        }
        result.append(contentsOf: orphans)
        return result
    }

    static func stringValue(_ any: Any?) -> String? {
        if let s = any as? String {
            let t = s.trimmingCharacters(in: .whitespacesAndNewlines)
            return (t.isEmpty || t == "null") ? nil : t
        }
        if let n = any as? NSNumber {
            let s = n.stringValue
            return s.isEmpty ? nil : s
        }
        return nil
    }

    static func intValue(_ any: Any?) -> Int? {
        if let i = any as? Int { return i }
        if let n = any as? NSNumber { return n.intValue }
        if let s = any as? String { return Int(s) }
        return nil
    }

    static func int64Value(_ any: Any?) -> Int64? {
        if let i = any as? Int64 { return i }
        if let n = any as? NSNumber { return n.int64Value }
        if let s = any as? String { return Int64(s) }
        return nil
    }

    static func boolValue(_ any: Any?) -> Bool {
        if let b = any as? Bool { return b }
        if let n = any as? NSNumber { return n.boolValue }
        return false
    }

    static func readableError(_ error: Error) -> String {
        if let e = error as? ModelBrowserError {
            return e.localizedDescription
        }
        if let urlErr = error as? URLError {
            switch urlErr.code {
            case .timedOut: return String(localized: "The site took too long to respond.")
            case .notConnectedToInternet, .cannotFindHost, .cannotConnectToHost, .networkConnectionLost:
                return String(localized: "No network connection.")
            default: return urlErr.localizedDescription
            }
        }
        return error.localizedDescription
    }
}

private final class DownloadTaskDelegate: NSObject, URLSessionDownloadDelegate, @unchecked Sendable {
    private let destination: URL
    private let onProgress: @Sendable (Int) -> Void
    private let lock = NSLock()
    private var continuation: CheckedContinuation<URL, Error>?
    private var lastReportedPct: Int = -1

    init(destination: URL, onProgress: @escaping @Sendable (Int) -> Void) {
        self.destination = destination
        self.onProgress = onProgress
    }

    func start(session: URLSession, request: URLRequest, continuation: CheckedContinuation<URL, Error>) {
        lock.lock()
        self.continuation = continuation
        lock.unlock()
        session.downloadTask(with: request).resume()
    }

    private func finish(_ result: Result<URL, Error>) {
        lock.lock()
        let cont = continuation
        continuation = nil
        lock.unlock()
        cont?.resume(with: result)
    }

    func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didWriteData bytesWritten: Int64,
        totalBytesWritten: Int64,
        totalBytesExpectedToWrite: Int64
    ) {
        guard totalBytesExpectedToWrite > 0 else { return }
        let pct = min(100, max(0, Int((totalBytesWritten * 100) / totalBytesExpectedToWrite)))
        lock.lock()
        let shouldReport = pct != lastReportedPct
        if shouldReport { lastReportedPct = pct }
        lock.unlock()
        if shouldReport { onProgress(pct) }
    }

    func urlSession(
        _ session: URLSession,
        downloadTask: URLSessionDownloadTask,
        didFinishDownloadingTo location: URL
    ) {
        if let http = downloadTask.response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            finish(.failure(ModelBrowserError.message(String(localized: "HTTP \(http.statusCode) downloading file."))))
            return
        }
        let fm = FileManager.default
        do {
            try fm.createDirectory(at: destination.deletingLastPathComponent(), withIntermediateDirectories: true)
            if fm.fileExists(atPath: destination.path) {
                try fm.removeItem(at: destination)
            }
            try fm.moveItem(at: location, to: destination)
            finish(.success(destination))
        } catch {
            finish(.failure(error))
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        if let error {
            finish(.failure(error))
        }
    }
}

// MARK: - Printables GraphQL API (`ModelBrowser.kt:1210`)

enum PrintablesAPI {
    private static let endpoint = "https://api.printables.com/graphql/"
    private static let headers = [
        "Origin": "https://www.printables.com",
        "Referer": "https://www.printables.com/",
    ]

    private static func post(
        operation: String,
        query: String,
        variables: [String: Any],
        token: String = ""
    ) async throws -> [String: Any] {
        let body: [String: Any] = [
            "operationName": operation,
            "query": query,
            "variables": variables,
        ]
        let (data, code) = try await ModelBrowserHTTP.postJSON(
            urlString: endpoint,
            body: body,
            headers: token.isEmpty ? headers : headers.merging(["Authorization": "Bearer \(token)"]) { _, new in new }
        )
        guard (200...299).contains(code) else {
            throw ModelBrowserError.message(String(localized: "Printables returned HTTP \(code)"))
        }
        guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw ModelBrowserError.message(String(localized: "Printables returned invalid JSON."))
        }
        if let errors = json["errors"] as? [[String: Any]], let first = errors.first {
            let msg = (first["message"] as? String) ?? "query failed"
            throw ModelBrowserError.message("Printables: \(msg)")
        }
        guard let dataObj = json["data"] as? [String: Any] else {
            throw ModelBrowserError.message(String(localized: "Printables returned no data."))
        }
        return dataObj
    }

    private static func mediaUrl(_ path: String?) -> String? {
        guard let p = ModelBrowserHTTP.stringValue(path) else { return nil }
        if p.hasPrefix("http") { return p }
        return "https://media.printables.com/" + p.drop(while: { $0 == "/" })
    }

    static func popular(page: Int = 1) async throws -> [ModelListing] {
        try await querySearch(query: "", ordering: "popular", page: page)
    }

    static func search(_ q: String, page: Int = 1) async throws -> [ModelListing] {
        try await querySearch(query: q, ordering: "best_match", page: page)
    }

    private static func querySearch(
        query q: String,
        ordering: String,
        page: Int
    ) async throws -> [ModelListing] {
        let gql = """
        query SearchModels($q: String!, $off: Int!) {
          result: searchPrints2(query: $q, printType: print, limit: 30, ordering: \(ordering), offset: $off) {
            items {
              id name slug downloadCount
              user { publicUsername }
              image { filePath }
              __typename
            }
          }
        }
        """
        let data = try await post(
            operation: "SearchModels",
            query: gql,
            variables: ["q": q, "off": (page - 1) * 30]
        )
        let items = (data["result"] as? [String: Any])?["items"] as? [[String: Any]] ?? []
        return items.compactMap { o in
            guard let id = ModelBrowserHTTP.stringValue(o["id"]) else { return nil }
            let imgObj = o["image"] as? [String: Any]
            let imgPath = imgObj?["filePath"] as? String
            let userObj = o["user"] as? [String: Any]
            return ModelListing(
                source: ModelSource.printables.rawValue,
                id: id,
                name: ModelBrowserHTTP.stringValue(o["name"]) ?? String(localized: "Untitled"),
                author: ModelBrowserHTTP.stringValue(userObj?["publicUsername"]),
                thumbnailUrl: mediaUrl(imgPath),
                downloads: ModelBrowserHTTP.intValue(o["downloadCount"])
            )
        }
    }

    static func detail(_ listing: ModelListing) async throws -> ModelDetail {
        let gql = """
        query PrintDetail($id: ID!) {
          print(id: $id) {
            id name summary likesCount downloadCount datePublished
            user { publicUsername }
            images { filePath rotation }
            stls { id name fileSize }
            slas { id name fileSize }
            commentCount
            __typename
          }
        }
        """
        let data = try await post(operation: "PrintDetail", query: gql, variables: ["id": listing.id])
        guard let printObj = data["print"] as? [String: Any] else {
            throw ModelBrowserError.message(String(localized: "Printables model not found."))
        }
        var images: [String] = []
        if let arr = printObj["images"] as? [[String: Any]] {
            for item in arr {
                if let url = mediaUrl(item["filePath"] as? String) { images.append(url) }
            }
        }
        var files: [ModelFile] = []
        for (key, fileType) in [("stls", "stl"), ("slas", "sla")] {
            guard let arr = printObj[key] as? [[String: Any]] else { continue }
            for o in arr {
                guard let name = ModelBrowserHTTP.stringValue(o["name"]),
                      let fileId = ModelBrowserHTTP.stringValue(o["id"]),
                      ModelBrowserHTTP.isModelFile(name)
                else { continue }
                files.append(
                    ModelFile(
                        name: name,
                        url: "printables://file/\(listing.id)/\(fileId)/\(fileType)",
                        sizeBytes: ModelBrowserHTTP.int64Value(o["fileSize"])
                    )
                )
            }
        }
        let userObj = printObj["user"] as? [String: Any]
        let updatedListing = ModelListing(
            source: listing.source,
            id: listing.id,
            name: listing.name,
            author: ModelBrowserHTTP.stringValue(userObj?["publicUsername"]) ?? listing.author,
            thumbnailUrl: listing.thumbnailUrl,
            downloads: ModelBrowserHTTP.intValue(printObj["downloadCount"]) ?? listing.downloads
        )
        let published = ModelBrowserHTTP.stringValue(printObj["datePublished"]).map { String($0.prefix(10)) }
        let commentCount = ModelBrowserHTTP.intValue(printObj["commentCount"])
        return ModelDetail(
            listing: updatedListing,
            description: (printObj["summary"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines),
            images: images,
            likes: ModelBrowserHTTP.intValue(printObj["likesCount"]),
            published: published,
            files: files,
            commentsTotal: commentCount.flatMap { $0 >= 0 ? $0 : nil }
        )
    }

    /// `getDownloadLink` answers `turnstile_verification_failed` to an anonymous caller; the Prusa
    /// Account bearer (`PrintablesAuth`) is the other proof it accepts. The turnstile arguments are in
    /// the schema now, so they are declared (and left null) like Android's `PrintablesApi.kt`.
    static func downloadLink(printId: String, fileId: String, fileType: String, token: String = "") async throws -> String {
        let mutation = """
        mutation GetDownloadLink($id: ID!, $modelId: ID!, $fileType: DownloadFileTypeEnum!, $source: DownloadSourceEnum!, $turnstileToken: String, $turnstileError: String) {
          getDownloadLink(id: $id, printId: $modelId, fileType: $fileType, source: $source, turnstileToken: $turnstileToken, turnstileError: $turnstileError) {
            ok
            errors { field messages }
            output { link }
            __typename
          }
        }
        """
        let data = try await post(
            operation: "GetDownloadLink",
            query: mutation,
            variables: [
                "id": fileId,
                "modelId": printId,
                "fileType": fileType,
                "source": "model_detail",
            ],
            token: token
        )
        let res = data["getDownloadLink"] as? [String: Any]
        let ok = ModelBrowserHTTP.boolValue(res?["ok"])
        let link = ModelBrowserHTTP.stringValue((res?["output"] as? [String: Any])?["link"])
        if !ok || link == nil {
            let errs = res?["errors"] as? [[String: Any]]
            let msgs = errs?.first?["messages"] as? [String]
            throw ModelBrowserError.message(msgs?.first ?? String(localized: "Printables has no download link for this file."))
        }
        return link!
    }

    static func commentsPage(_ listing: ModelListing, offset: Int, limit: Int) async throws -> CommentPage {
        let gql = """
        query PrintComments($id: ID!, $off: Int!, $limit: Int!) {
          print(id: $id) {
            id
            comments(limit: $limit, offset: $off) {
              id text created
              author { publicUsername avatarFilePath }
              parent { id }
              images { filePath }
              replies { id text created author { publicUsername avatarFilePath } images { filePath } }
            }
            __typename
          }
        }
        """
        let data = try await post(
            operation: "PrintComments",
            query: gql,
            variables: ["id": listing.id, "off": offset, "limit": limit]
        )
        let arr = (data["print"] as? [String: Any])?["comments"] as? [[String: Any]] ?? []
        var rows: [CommentPage.Row] = []

        func makeRow(_ o: [String: Any], inheritedParent: String?) -> CommentPage.Row? {
            guard let id = ModelBrowserHTTP.stringValue(o["id"]) else { return nil }
            let text = (o["text"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let author = o["author"] as? [String: Any]
            var pics: [String] = []
            if let imgs = o["images"] as? [[String: Any]] {
                for img in imgs {
                    if let url = mediaUrl(img["filePath"] as? String) { pics.append(url) }
                }
            }
            if text.isEmpty && pics.isEmpty { return nil }
            let parentId = ModelBrowserHTTP.stringValue((o["parent"] as? [String: Any])?["id"]) ?? inheritedParent
            let comment = ModelComment(
                id: id,
                author: ModelBrowserHTTP.stringValue(author?["publicUsername"]) ?? String(localized: "Unknown"),
                avatarUrl: mediaUrl(author?["avatarFilePath"] as? String),
                createdAt: ModelBrowserHTTP.stringValue(o["created"]),
                text: text,
                images: pics
            )
            return CommentPage.Row(comment: comment, label: parentId)
        }

        for o in arr {
            if let r = makeRow(o, inheritedParent: nil) { rows.append(r) }
            let rootId = ModelBrowserHTTP.stringValue(o["id"])
            if let replies = o["replies"] as? [[String: Any]] {
                for rep in replies {
                    if let r = makeRow(rep, inheritedParent: rootId) { rows.append(r) }
                }
            }
        }
        return CommentPage(rows: rows, nextOffset: offset + arr.count)
    }
}

// MARK: - MakerWorld / Bambu Lab API (`ModelBrowser.kt:1991`)

enum MakerworldAPI {
    private static let gateway = "https://api.bambulab.com/v1/design-service"
    private static let searchService = "https://api.bambulab.com/v1/search-service"
    private static let commentService = "https://api.bambulab.com/v1/comment-service"
    private static let maxCommentPage = 64

    static func popular(page: Int = 1, token: String? = nil) async throws -> [ModelListing] {
        let url = "\(searchService)/select/design/nav?navKey=Trending&offset=\((page - 1) * 30)&limit=30"
        let headers = authHeaders(token)
        let obj = try await ModelBrowserHTTP.getJSONObject(urlString: url, headers: headers)
        return parseDesignHits(obj)
    }

    static func search(_ q: String, page: Int = 1, token: String? = nil) async throws -> [ModelListing] {
        let encoded = ModelBrowserHTTP.urlEncode(q)
        let url = "\(searchService)/select/design2?keyword=\(encoded)&offset=\((page - 1) * 30)&limit=30"
        let headers = authHeaders(token)
        let obj = try await ModelBrowserHTTP.getJSONObject(urlString: url, headers: headers)
        return parseDesignHits(obj)
    }

    private static func authHeaders(_ token: String?) -> [String: String] {
        guard let t = token, !t.isEmpty else { return [:] }
        return ["Authorization": "Bearer \(t)"]
    }

    private static func parseDesignHits(_ obj: [String: Any]) -> [ModelListing] {
        let hits = obj["hits"] as? [[String: Any]] ?? []
        return hits.compactMap { o in
            guard let id = ModelBrowserHTTP.stringValue(o["id"]), id != "0" else { return nil }
            let creator = o["designCreator"] as? [String: Any]
            let cover = ModelBrowserHTTP.stringValue(o["cover"]).flatMap { $0.hasPrefix("http") ? $0 : nil }
            let dl = ModelBrowserHTTP.intValue(o["downloadCount"]).flatMap { $0 > 0 ? $0 : nil }
            return ModelListing(
                source: ModelSource.makerWorld.rawValue,
                id: id,
                name: ModelBrowserHTTP.stringValue(o["title"]) ?? String(localized: "Untitled"),
                author: ModelBrowserHTTP.stringValue(creator?["name"]),
                thumbnailUrl: cover,
                downloads: dl
            )
        }
    }

    static func detail(_ listing: ModelListing, token: String? = nil) async throws -> ModelDetail {
        let d = try await ModelBrowserHTTP.getJSONObject(
            urlString: "\(gateway)/design/\(listing.id)",
            headers: authHeaders(token)
        )
        let modelId = ModelBrowserHTTP.stringValue(d["modelId"]) ?? ""
        var files: [ModelFile] = []
        if let instances = d["instances"] as? [[String: Any]] {
            let title = ModelBrowserHTTP.stringValue(d["title"]) ?? "model"
            for (idx, inst) in instances.enumerated() {
                guard let profileId = ModelBrowserHTTP.int64Value(inst["profileId"]), profileId > 0 else { continue }
                let instanceId = ModelBrowserHTTP.int64Value(inst["id"]).flatMap { $0 > 0 ? $0 : nil }
                let plateTitle = ModelBrowserHTTP.stringValue(inst["title"]) ?? "plate \(idx + 1)"
                let ext = inst["extention"] as? [String: Any]
                let mi = ext?["modelInfo"] as? [String: Any]
                let f3mf = mi?["f3mf"] as? [String: Any]
                let size = ModelBrowserHTTP.int64Value(f3mf?["size"]).flatMap { $0 > 0 ? $0 : nil }
                let urlRef = instanceId.map { "makerworld://instance/\($0)" }
                    ?? "makerworld://profile/\(profileId)/\(modelId)"
                files.append(ModelFile(name: "\(title) - \(plateTitle).3mf", url: urlRef, sizeBytes: size))
            }
        }
        var images: [String] = []
        if let pics = (d["designExtension"] as? [String: Any])?["design_pictures"] as? [[String: Any]] {
            for p in pics.prefix(12) {
                if let u = ModelBrowserHTTP.stringValue(p["url"]), u.hasPrefix("http") { images.append(u) }
            }
        }
        if images.isEmpty, let cover = ModelBrowserHTTP.stringValue(d["coverUrl"]), cover.hasPrefix("http") {
            images.append(cover)
        }
        let creator = d["designCreator"] as? [String: Any]
        let updatedListing = ModelListing(
            source: listing.source,
            id: listing.id,
            name: listing.name,
            author: ModelBrowserHTTP.stringValue(creator?["name"]) ?? listing.author,
            thumbnailUrl: listing.thumbnailUrl,
            downloads: ModelBrowserHTTP.intValue(d["downloadCount"]) ?? listing.downloads
        )
        let likes = ModelBrowserHTTP.intValue(d["collectionCount"]).flatMap { $0 > 0 ? $0 : nil }
        let published = ModelBrowserHTTP.stringValue(d["createTime"]).map { String($0.prefix(10)) }
        let commentsTotal = ModelBrowserHTTP.intValue(d["commentCount"]).flatMap { $0 >= 0 ? $0 : nil }
        let parametric = parseParametric(designId: listing.id, d: d)
        return ModelDetail(
            listing: updatedListing,
            description: ModelBrowserHTTP.stripHtml(d["summary"] as? String ?? ""),
            images: images,
            likes: likes,
            published: published,
            files: files,
            commentsTotal: commentsTotal,
            parametric: parametric
        )
    }

    private static func parseParametric(designId: String, d: [String: Any]) -> ParametricInfo? {
        let customByLab = (d["customizedByMakerLab"] as? Bool) ?? false
        let catByLab = ModelBrowserHTTP.stringValue(d["categoryByMakerLab"]) ?? ""
        guard customByLab || catByLab.localizedCaseInsensitiveContains("Parametric") else { return nil }

        guard let ext = d["designExtension"] as? [String: Any],
              let rawFiles = ext["model_files"] as? [[String: Any]]
        else { return nil }

        var sourceFiles: [ParametricSourceFile] = []
        for f in rawFiles {
            let type = ModelBrowserHTTP.stringValue(f["modelType"]) ?? ""
            let unikey = ModelBrowserHTTP.stringValue(f["unikey"]) ?? ""
            if (type == "scad" || type == "f3d") && !unikey.isEmpty {
                let fusion = f["fusionF3D"] as? [String: Any]
                sourceFiles.append(ParametricSourceFile(
                    modelName: ModelBrowserHTTP.stringValue(f["modelName"]) ?? "",
                    modelFileName: ModelBrowserHTTP.stringValue(f["modelFileName"]) ?? "",
                    unikey: unikey,
                    modelType: type,
                    modelUrl: ModelBrowserHTTP.stringValue(f["modelUrl"]) ?? "",
                    isProtected: (f["protected"] as? Bool) ?? false,
                    dirName: ModelBrowserHTTP.stringValue(f["dirName"]) ?? "",
                    fusionParameters: fusion.flatMap { ModelBrowserHTTP.stringValue($0["parameters"]) } ?? "",
                    fusionId: fusion.flatMap { ModelBrowserHTTP.stringValue($0["fusionId"]) } ?? ""
                ))
            }
        }
        guard !sourceFiles.isEmpty else { return nil }
        let ordered = sourceFiles.sorted { ($0.modelType == "scad" ? 0 : 1) < ($1.modelType == "scad" ? 0 : 1) }
        let first = ordered[0]
        let site = "https://makerworld.com"
        let encName = ModelBrowserHTTP.urlEncode(first.modelName)
        let modeSuffix: String
        let custSuffix: String
        if first.modelType == "f3d" {
            modeSuffix = "&isFusion=true"
            custSuffix = "&unikey=\(first.unikey)&isFusion=true"
        } else if first.isProtected {
            modeSuffix = "&protected=true"
            custSuffix = "&protected=true"
        } else {
            modeSuffix = ""
            custSuffix = "&unikey=\(first.unikey)"
        }
        let customizerUrl = "\(site)/en/makerlab/parametricModelMaker?designId=\(designId)&modelName=\(encName)\(custSuffix)"
        let mobileUrl = "\(site)/en/makerlab-app/parametricModelMaker/edit?designId=\(designId)&unikey=\(first.unikey)&local=en&source=model_page\(modeSuffix)"
        return ParametricInfo(
            designId: designId,
            unikey: first.unikey,
            modelType: first.modelType,
            modelName: first.modelName,
            modelUrl: first.modelUrl,
            customizerUrl: customizerUrl,
            mobileUrl: mobileUrl,
            isProtected: first.isProtected,
            dirName: first.dirName,
            modelFileName: first.modelFileName,
            fusionParameters: first.fusionParameters,
            fusionId: first.fusionId,
            sourceFiles: ordered
        )
    }

    static func commentsPage(_ listing: ModelListing) async throws -> CommentPage {
        let url = "\(commentService)/comment?designId=\(listing.id)&limit=\(maxCommentPage)&offset=0"
        let obj = try await ModelBrowserHTTP.getJSONObject(urlString: url)
        let arr = obj["comments"] as? [[String: Any]] ?? []
        var rows: [CommentPage.Row] = []
        var seen: Set<String> = []
        for o in arr {
            if let parentObj = o["commentReply"] as? [String: Any],
               let parent = parseComment(parentObj),
               seen.insert(parent.id).inserted
            {
                rows.append(CommentPage.Row(comment: parent, label: nil))
            }
            guard let comment = parseComment(o), seen.insert(comment.id).inserted else { continue }
            let atId = ModelBrowserHTTP.int64Value(o["atCommentId"]).flatMap { $0 > 0 ? String($0) : nil }
            rows.append(CommentPage.Row(comment: comment, label: atId))
        }
        return CommentPage(rows: rows, total: rows.count)
    }

    private static func parseComment(_ o: [String: Any]) -> ModelComment? {
        guard let id = ModelBrowserHTTP.stringValue(o["id"]) else { return nil }
        let text = ModelBrowserHTTP.stringValue(o["content"])
            ?? ModelBrowserHTTP.stringValue(o["contentTranslated"])
            ?? ""
        guard !text.isEmpty else { return nil }
        let user = o["user"] as? [String: Any]
        var pics: [String] = []
        if let rawImgs = o["images"] as? [Any] {
            for item in rawImgs {
                if let s = item as? String, s.hasPrefix("http") {
                    pics.append(s)
                } else if let obj = item as? [String: Any] {
                    if let u = ModelBrowserHTTP.stringValue(obj["url"]), u.hasPrefix("http") {
                        pics.append(u)
                    } else if let u = ModelBrowserHTTP.stringValue(obj["fileUrl"]), u.hasPrefix("http") {
                        pics.append(u)
                    }
                }
            }
        }
        let likes = ModelBrowserHTTP.intValue(o["likeCount"]).flatMap { $0 >= 0 ? $0 : nil }
            ?? ModelBrowserHTTP.intValue(o["totalReactions"]).flatMap { $0 >= 0 ? $0 : nil }
        let replies = ModelBrowserHTTP.intValue(o["replyCount"]).flatMap { $0 >= 0 ? $0 : nil }
        return ModelComment(
            id: id,
            author: ModelBrowserHTTP.stringValue(user?["name"])
                ?? ModelBrowserHTTP.stringValue(user?["handle"])
                ?? String(localized: "Unknown"),
            avatarUrl: ModelBrowserHTTP.stringValue(user?["avatar"]).flatMap { $0.hasPrefix("http") ? $0 : nil },
            createdAt: ModelBrowserHTTP.stringValue(o["createTime"]),
            text: text,
            images: pics,
            likeCount: likes,
            replyCount: replies
        )
    }

    static func downloadUrl(ref: String, token: String?) async throws -> String {
        guard let token, !token.isEmpty else {
            throw ModelBrowserError.message(ModelBrowserHTTP.makerWorldSignInRequired)
        }
        let url: String
        if ref.hasPrefix("instance/") {
            let id = ref.dropFirst("instance/".count)
            url = "\(gateway)/instance/\(id)/f3mf?type=download"
        } else if ref.hasPrefix("profile/") {
            let parts = ref.dropFirst("profile/".count).split(separator: "/").map(String.init)
            guard parts.count >= 2 else { throw ModelBrowserError.message(String(localized: "Bad MakerWorld file reference.")) }
            url = "https://api.bambulab.com/v1/iot-service/api/user/profile/\(parts[0])?model_id=\(ModelBrowserHTTP.urlEncode(parts[1]))"
        } else {
            throw ModelBrowserError.message(String(localized: "Bad MakerWorld file reference."))
        }
        let (data, code) = try await ModelBrowserHTTP.getData(
            urlString: url,
            headers: [
                "Authorization": "Bearer \(token)",
                "x-bbl-language": "en-US",
                "x-bbl-region-global": "true",
            ],
            timeout: 30
        )
        if code == 401 || code == 403 {
            throw ModelBrowserError.message(ModelBrowserHTTP.makerWorldSignInRequired)
        }
        guard (200...299).contains(code) else {
            throw ModelBrowserError.message(String(localized: "MakerWorld download returned HTTP \(code)"))
        }
        let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        guard let link = ModelBrowserHTTP.stringValue(json?["url"]), link.hasPrefix("http") else {
            throw ModelBrowserError.message(String(localized: "MakerWorld returned no download link for this file."))
        }
        return link
    }

    static func bambuLogin(email: String, password: String) async throws -> BambuSession {
        var attempts: [[String: Any]] = [
            ["account": email, "password": password],
        ]
        let secrets = BuildSecrets.shared
        if !secrets.bambuLoginAesKey.isEmpty,
           let enc1 = aes128CbcBase64(password, key: secrets.bambuLoginAesKey, iv: secrets.bambuLoginAesIv) {
            attempts.append(["account": email, "password": enc1, "encrypted": true])
        }
        if !secrets.bambuLoginAesKeyAlt.isEmpty,
           let enc2 = aes128CbcBase64(password, key: secrets.bambuLoginAesKeyAlt, iv: secrets.bambuLoginAesIv) {
            attempts.append(["account": email, "password": enc2, "encrypted": true])
        }
        var lastError: Error = ModelBrowserError.message(String(localized: "Bambu sign-in failed."))
        for body in attempts {
            do {
                return try await bambuLoginOnce(body: body)
            } catch let e as ModelBrowserError {
                switch e {
                case .bambuVerificationRequired, .bambuTfaRequired, .bambuCaptchaRequired:
                    throw e
                case .message(let msg):
                    lastError = e
                    if isNonRetryableLoginError(msg) { throw e }
                }
            } catch {
                lastError = error
            }
        }
        throw lastError
    }

    static func bambuLoginWithCode(email: String, code: String) async throws -> BambuSession {
        try await bambuLoginOnce(body: ["account": email, "code": code])
    }

    static func bambuLoginWithTfa(tfaKey: String, tfaCode: String) async throws -> BambuSession {
        guard let url = URL(string: "https://bambulab.com/api/sign-in/tfa") else {
            throw ModelBrowserError.message(String(localized: "Invalid 2FA sign-in URL."))
        }
        var req = URLRequest(url: url, timeoutInterval: 20)
        req.httpMethod = "POST"
        req.setValue(ModelBrowserHTTP.userAgent, forHTTPHeaderField: "User-Agent")
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.httpBody = try JSONSerialization.data(withJSONObject: ["tfaKey": tfaKey, "tfaCode": tfaCode])
        let (data, resp) = try await URLSession.shared.data(for: req)
        let http = resp as? HTTPURLResponse
        let statusCode = http?.statusCode ?? 0
        if let http, let fields = http.allHeaderFields as? [String: String], let respURL = http.url {
            let cookies = HTTPCookie.cookies(withResponseHeaderFields: fields, for: respURL)
            if let tokenCookie = cookies.first(where: { $0.name == "token" && !$0.value.isEmpty }) {
                let refresh = cookies.first(where: { $0.name == "refreshToken" })?.value ?? ""
                return BambuSession(accessToken: tokenCookie.value, refreshToken: refresh, uid: "")
            }
        }
        return try parseBambuLoginResponse(statusCode: statusCode, data: data)
    }

    static func isCaptchaLikeError(statusCode: Int, loginType: String, errorText: String) -> Bool {
        let lt = loginType.lowercased()
        if lt.contains("captcha") || lt.contains("slider") || lt == "web" { return true }
        let lower = errorText.lowercased()
        let keywords = [
            "captcha", "verify you are human", "human verification", "turnstile",
            "geetest", "slider", "cloudflare", "attention required",
            "security check", "robot", "challenge",
        ]
        if keywords.contains(where: { lower.contains($0) }) { return true }
        return statusCode == 403 || statusCode == 429
    }

    static func isNonRetryableLoginError(_ message: String) -> Bool {
        let lower = message.lowercased()
        return [
            "too many", "locked", "frozen", "suspended",
            "account does not exist", "user not found", "account not found", "not registered",
        ].contains(where: { lower.contains($0) })
    }

    static func parseBambuLoginResponse(statusCode: Int, data: Data) throws -> BambuSession {
        guard !data.isEmpty,
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        else {
            throw ModelBrowserError.bambuCaptchaRequired(String(localized: "Bambu Lab requested a security check. Complete sign-in in the web view."))
        }
        if let access = ModelBrowserHTTP.stringValue(json["accessToken"]) ?? ModelBrowserHTTP.stringValue(json["token"]),
           !access.isEmpty
        {
            return BambuSession(
                accessToken: access,
                refreshToken: ModelBrowserHTTP.stringValue(json["refreshToken"]) ?? "",
                uid: ModelBrowserHTTP.stringValue(json["uidStr"]) ?? ModelBrowserHTTP.stringValue(json["uid"]) ?? ""
            )
        }
        let loginType = ModelBrowserHTTP.stringValue(json["loginType"]) ?? ""
        if loginType.lowercased() == "verifycode" {
            throw ModelBrowserError.bambuVerificationRequired(String(localized: "A sign-in code was emailed to your address."))
        }
        if loginType.lowercased() == "tfa" {
            let tfaKey = (ModelBrowserHTTP.stringValue(json["tfaKey"]) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            if !tfaKey.isEmpty {
                throw ModelBrowserError.bambuTfaRequired(tfaKey: tfaKey, message: String(localized: "Enter the 6-digit code from your authenticator app."))
            }
            throw ModelBrowserError.bambuCaptchaRequired(String(localized: "Two-factor sign-in requires completing verification in the web view."))
        }
        let errMsg = ModelBrowserHTTP.stringValue(json["error"])
            ?? ModelBrowserHTTP.stringValue(json["message"])
            ?? ModelBrowserHTTP.stringValue(json["errorDescription"])
            ?? ""
        if isCaptchaLikeError(statusCode: statusCode, loginType: loginType, errorText: errMsg) {
            throw ModelBrowserError.bambuCaptchaRequired(String(localized: "Bambu Lab requested a security check. Complete sign-in in the web view."))
        }
        throw ModelBrowserError.message(errMsg.isEmpty ? String(localized: "Bambu sign-in failed. Check the email and password.") : errMsg)
    }

    private static func bambuLoginOnce(body: [String: Any]) async throws -> BambuSession {
        let (data, statusCode) = try await ModelBrowserHTTP.postJSON(
            urlString: "https://api.bambulab.com/v1/user-service/user/login",
            body: body,
            headers: [
                "x-bbl-language": "en-US",
                "x-bbl-region-global": "true",
            ]
        )
        return try parseBambuLoginResponse(statusCode: statusCode, data: data)
    }

    private static func aes128CbcBase64(_ plaintext: String, key keyStr: String, iv ivStr: String) -> String? {
        guard !keyStr.isEmpty, !ivStr.isEmpty,
              let plainData = plaintext.data(using: .utf8),
              let keyData = keyStr.data(using: .utf8),
              let ivData = ivStr.data(using: .utf8)
        else { return nil }

        let outCapacity = plainData.count + kCCBlockSizeAES128
        var outBytes = [UInt8](repeating: 0, count: outCapacity)
        var outLength = 0

        let status = plainData.withUnsafeBytes { plainBuf in
            keyData.withUnsafeBytes { keyBuf in
                ivData.withUnsafeBytes { ivBuf in
                    CCCrypt(
                        CCOperation(kCCEncrypt),
                        CCAlgorithm(kCCAlgorithmAES),
                        CCOptions(kCCOptionPKCS7Padding),
                        keyBuf.baseAddress,
                        keyData.count,
                        ivBuf.baseAddress,
                        plainBuf.baseAddress,
                        plainData.count,
                        &outBytes,
                        outCapacity,
                        &outLength
                    )
                }
            }
        }
        guard status == kCCSuccess else { return nil }
        return Data(outBytes.prefix(outLength)).base64EncodedString()
    }
}

// MARK: - Nexprint API (`ModelBrowser.kt:1721`)

enum NexprintAPI {
    private static let base = "https://www.nexprint.com/gateway/api/v1/model-library-server"

    private static func getData(_ url: String, token: String? = nil) async throws -> [String: Any] {
        var headers: [String: String] = [:]
        if let token, !token.isEmpty { headers["Authorization"] = "Bearer \(token)" }
        let json = try await ModelBrowserHTTP.getJSONObject(urlString: url, headers: headers)
        let code = ModelBrowserHTTP.intValue(json["code"]) ?? -1
        switch code {
        case 0:
            if let d = json["data"] as? [String: Any] { return d }
            if let arr = json["data"] as? [Any] { return ["list": arr] }
            if let s = json["data"] as? String { return ["url": s] }
            return [:]
        case 401:
            throw ModelBrowserError.message(String(localized: "Sign in with your Elegoo account to download from Nexprint."))
        default:
            throw ModelBrowserError.message(ModelBrowserHTTP.stringValue(json["msg"]) ?? String(localized: "Nexprint error (code \(code))"))
        }
    }

    static func popular(page: Int = 1) async throws -> [ModelListing] {
        let d = try await getData("\(base)/model-base-info/search?keyword=&pageNo=\(page)&pageSize=30")
        return parseList(d)
    }

    static func search(_ q: String, page: Int = 1) async throws -> [ModelListing] {
        let url = "\(base)/model-base-info/search?keyword=\(ModelBrowserHTTP.urlEncode(q))&pageNo=\(page)&pageSize=30"
        return parseList(try await getData(url))
    }

    private static func parseList(_ data: [String: Any]) -> [ModelListing] {
        let list = (data["pageResult"] as? [String: Any])?["list"] as? [[String: Any]] ?? []
        return list.compactMap { o in
            guard let id = ModelBrowserHTTP.stringValue(o["id"]) else { return nil }
            let stats = o["statistics"] as? [String: Any]
            return ModelListing(
                source: ModelSource.nexprint.rawValue,
                id: id,
                name: ModelBrowserHTTP.stringValue(o["modelName"]) ?? String(localized: "Untitled"),
                author: ModelBrowserHTTP.stringValue(o["authorName"]),
                thumbnailUrl: ModelBrowserHTTP.stringValue(o["coverImgUrl"]),
                downloads: ModelBrowserHTTP.intValue(stats?["staticsModelDownloadCount"])
            )
        }
    }

    static func detail(_ listing: ModelListing, token: String? = nil) async throws -> ModelDetail {
        let d = try await getData("\(base)/model-base-info/get?id=\(listing.id)", token: token)
        var files: [ModelFile] = []
        var seen: Set<String> = []
        if let arr = d["modelFileList"] as? [[String: Any]] {
            for o in arr {
                guard let name = ModelBrowserHTTP.stringValue(o["fileName"]),
                      let fileId = ModelBrowserHTTP.int64Value(o["fileId"]), fileId > 0,
                      ModelBrowserHTTP.isModelFile(name),
                      seen.insert(String(fileId)).inserted
                else { continue }
                files.append(
                    ModelFile(
                        name: name,
                        url: "nexprint://file/\(fileId)/\(listing.id)",
                        sizeBytes: ModelBrowserHTTP.int64Value(o["fileSize"])
                    )
                )
            }
        }
        var images: [String] = []
        if let arr = d["modelPicList"] as? [[String: Any]] {
            for o in arr.prefix(12) {
                if let u = ModelBrowserHTTP.stringValue(o["fileUrl"]), u.hasPrefix("http") {
                    images.append(u)
                }
            }
        }
        if images.isEmpty, let cover = ModelBrowserHTTP.stringValue(d["coverImgUrl"]), cover.hasPrefix("http") {
            images.append(cover)
        }
        let stats = d["statistics"] as? [String: Any]
        let published: String? = ModelBrowserHTTP.int64Value(d["publishTime"]).flatMap { ms in
            guard ms > 0 else { return nil }
            let fmt = DateFormatter()
            fmt.locale = Locale(identifier: "en_US_POSIX")
            fmt.dateFormat = "yyyy-MM-dd"
            return fmt.string(from: Date(timeIntervalSince1970: TimeInterval(ms) / 1000))
        }
        let updatedListing = ModelListing(
            source: listing.source,
            id: listing.id,
            name: listing.name,
            author: ModelBrowserHTTP.stringValue(d["authorName"]) ?? listing.author,
            thumbnailUrl: listing.thumbnailUrl,
            downloads: ModelBrowserHTTP.intValue(stats?["staticsModelDownloadCount"]) ?? listing.downloads
        )
        return ModelDetail(
            listing: updatedListing,
            description: ModelBrowserHTTP.stripHtml(d["modelDetail"] as? String ?? ""),
            images: images,
            likes: ModelBrowserHTTP.intValue(stats?["staticsModelFavoriteCount"]),
            published: published,
            files: files,
            commentsTotal: ModelBrowserHTTP.intValue(stats?["staticsModelCommentCount"])
        )
    }

    static func flatComments(_ listing: ModelListing, token: String? = nil) async throws -> CommentPage {
        let data = try await getData(
            "\(base)/library/model-comment/commentTree?modelId=\(listing.id)&sortRule=2",
            token: token
        )
        var rows: [CommentPage.Row] = []
        var seen: Set<String> = []

        func walk(_ nodes: [[String: Any]]?) {
            guard let nodes else { return }
            for node in nodes {
                let info = node["info"] as? [String: Any]
                let parentLong = ModelBrowserHTTP.int64Value(node["parentId"]).flatMap { $0 > 0 ? String($0) : nil }
                let replyId = ModelBrowserHTTP.stringValue(info?["replyCommentId"]).flatMap { $0 == "0" ? nil : $0 }
                let parentId = parentLong ?? replyId
                if let info, let comment = parseComment(info), seen.insert(comment.id).inserted {
                    rows.append(CommentPage.Row(comment: comment, label: parentId))
                }
                walk(node["children"] as? [[String: Any]])
            }
        }
        walk(data["treeList"] as? [[String: Any]])
        let total = ModelBrowserHTTP.intValue(data["total"]).flatMap { $0 >= 0 ? $0 : nil }
        return CommentPage(rows: rows, total: total)
    }

    private static func parseComment(_ o: [String: Any]) -> ModelComment? {
        guard let id = ModelBrowserHTTP.stringValue(o["id"]) else { return nil }
        let cur = o["curLanguageContent"] as? [String: Any]
        let text = ModelBrowserHTTP.stringValue(o["content"])
            ?? ModelBrowserHTTP.stringValue(cur?["content"])
            ?? ModelBrowserHTTP.stringValue(cur?["originalContent"])
            ?? ""
        guard !text.isEmpty else { return nil }
        let user = o["userInfo"] as? [String: Any]
        var pics: [String] = []
        if let arr = o["picList"] as? [[String: Any]] {
            for item in arr {
                if let u = ModelBrowserHTTP.stringValue(item["fileUrl"]), u.hasPrefix("http") {
                    pics.append(u)
                }
            }
        }
        let created: String? = ModelBrowserHTTP.int64Value(o["createTime"]).flatMap { ms in
            guard ms > 0 else { return nil }
            let fmt = ISO8601DateFormatter()
            return fmt.string(from: Date(timeIntervalSince1970: TimeInterval(ms) / 1000))
        }
        return ModelComment(
            id: id,
            author: ModelBrowserHTTP.stringValue(user?["nickname"])
                ?? ModelBrowserHTTP.stringValue(user?["userId"])
                ?? String(localized: "Unknown"),
            avatarUrl: ModelBrowserHTTP.stringValue(user?["avatarUrl"]).flatMap { $0.hasPrefix("http") ? $0 : nil },
            createdAt: created,
            text: text,
            images: pics,
            likeCount: ModelBrowserHTTP.intValue(o["likeCount"]).flatMap { $0 >= 0 ? $0 : nil },
            replyCount: ModelBrowserHTTP.intValue(o["commentCount"]).flatMap { $0 >= 0 ? $0 : nil }
        )
    }

    static func presignedDownloadUrl(fileId: String, modelId: String, token: String?) async throws -> String {
        guard let token, !token.isEmpty else {
            throw ModelBrowserError.message(String(localized: "Sign in with your Elegoo account to download from Nexprint."))
        }
        let body: [String: Any] = [
            "fileInfoList": [
                ["fileId": fileId, "type": "2", "bizId": modelId],
            ],
        ]
        let (data, _) = try await ModelBrowserHTTP.postJSON(
            urlString: "\(base)/common/presigned-download-url",
            body: body,
            headers: ["Authorization": "Bearer \(token)"]
        )
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw ModelBrowserError.message(String(localized: "Nexprint returned invalid response."))
        }
        let code = ModelBrowserHTTP.intValue(json["code"]) ?? -1
        if code == 401 {
            throw ModelBrowserError.message(String(localized: "Sign in with your Elegoo account to download from Nexprint."))
        }
        if code != 0 {
            throw ModelBrowserError.message(ModelBrowserHTTP.stringValue(json["msg"]) ?? String(localized: "Nexprint error (code \(code))"))
        }
        let files = (json["data"] as? [String: Any])?["fileInfoList"] as? [[String: Any]] ?? []
        for f in files {
            if let u = ModelBrowserHTTP.stringValue(f["resultUrl"]), u.hasPrefix("http") {
                return u
            }
        }
        throw ModelBrowserError.message(String(localized: "Nexprint returned no download link for this file."))
    }
}

// MARK: - Thingiverse REST API (`ModelBrowser.kt:1496`)

enum ThingiverseAPI {
    private static let base = "https://api.thingiverse.com"

    private static func auth(_ token: String) -> [String: String] {
        ["Authorization": "Bearer \(token)"]
    }

    private static func thumbnail(_ o: [String: Any]) -> String? {
        if let prevObj = o["preview_image"] as? [String: Any],
           let defObj = prevObj["default_file"] as? [String: Any],
           let u = ModelBrowserHTTP.stringValue(defObj["url"]), u.hasPrefix("http")
        {
            return u
        }
        if let s = ModelBrowserHTTP.stringValue(o["preview_image"]), s.hasPrefix("http") {
            return s
        }
        if let thumb = o["thumbnail"] as? [String: Any],
           let u = ModelBrowserHTTP.stringValue(thumb["default"]), u.hasPrefix("http")
        {
            return u
        }
        return nil
    }

    private static func listing(_ o: [String: Any]) -> ModelListing? {
        guard let id = ModelBrowserHTTP.stringValue(o["id"]) else { return nil }
        let creator = o["creator"] as? [String: Any]
        return ModelListing(
            source: ModelSource.thingiverse.rawValue,
            id: id,
            name: ModelBrowserHTTP.stringValue(o["name"]) ?? String(localized: "Untitled"),
            author: ModelBrowserHTTP.stringValue(creator?["name"]),
            thumbnailUrl: thumbnail(o),
            downloads: ModelBrowserHTTP.intValue(o["download_count"])
        )
    }

    static func popular(token: String, page: Int = 1) async throws -> [ModelListing] {
        let tok = ModelBrowserHTTP.urlEncode(token)
        let arr = try await ModelBrowserHTTP.getJSONArray(
            urlString: "\(base)/popular?per_page=30&page=\(page)&access_token=\(tok)",
            headers: auth(token)
        )
        return arr.compactMap(listing)
    }

    static func search(_ q: String, token: String, page: Int = 1) async throws -> [ModelListing] {
        let term = ModelBrowserHTTP.urlEncode(q).replacingOccurrences(of: "+", with: "%20")
        let tok = ModelBrowserHTTP.urlEncode(token)
        let obj = try await ModelBrowserHTTP.getJSONObject(
            urlString: "\(base)/search/\(term)?type=things&per_page=30&page=\(page)&access_token=\(tok)",
            headers: auth(token)
        )
        let hits = obj["hits"] as? [[String: Any]] ?? []
        return hits.compactMap(listing)
    }

    static func detail(_ item: ModelListing, token: String) async throws -> ModelDetail {
        let tok = ModelBrowserHTTP.urlEncode(token)
        let thing = try await ModelBrowserHTTP.getJSONObject(
            urlString: "\(base)/things/\(item.id)?access_token=\(tok)",
            headers: auth(token)
        )
        var files: [ModelFile] = []
        if let arr = try? await ModelBrowserHTTP.getJSONArray(
            urlString: "\(base)/things/\(item.id)/files?connection_type=stl,3mf&access_token=\(tok)",
            headers: auth(token)
        ) {
            for o in arr {
                guard let name = ModelBrowserHTTP.stringValue(o["name"]),
                      let downloadUrl = ModelBrowserHTTP.stringValue(o["download_url"]),
                      ModelBrowserHTTP.isModelFile(name)
                else { continue }
                let ext = ModelBrowserHTTP.extOf(name)
                let finalName = name.lowercased().hasSuffix(ext) ? name : (name + ext)
                files.append(
                    ModelFile(
                        name: finalName,
                        url: "\(downloadUrl)?access_token=\(tok)",
                        sizeBytes: ModelBrowserHTTP.int64Value(o["size"])
                    )
                )
            }
        }
        var images: [String] = []
        if let arr = try? await ModelBrowserHTTP.getJSONArray(
            urlString: "\(base)/things/\(item.id)/images?access_token=\(tok)",
            headers: auth(token)
        ) {
            for o in arr.prefix(12) {
                if let sizes = o["sizes"] as? [[String: Any]], let best = pickImageSize(sizes) {
                    images.append(best)
                }
            }
        }
        if images.isEmpty {
            for u in [thumbnail(thing), item.thumbnailUrl].compactMap({ $0 }) where !images.contains(u) {
                images.append(u)
            }
        }
        let descParts = [
            ModelBrowserHTTP.stringValue(thing["description"]),
            ModelBrowserHTTP.stringValue(thing["details"]),
        ].compactMap { $0 }.map(ModelBrowserHTTP.stripHtml)

        let creator = thing["creator"] as? [String: Any]
        let updatedListing = ModelListing(
            source: item.source,
            id: item.id,
            name: item.name,
            author: ModelBrowserHTTP.stringValue(creator?["name"]) ?? item.author,
            thumbnailUrl: item.thumbnailUrl,
            downloads: ModelBrowserHTTP.intValue(thing["download_count"]) ?? item.downloads
        )
        let published = [
            ModelBrowserHTTP.stringValue(thing["date"]),
            ModelBrowserHTTP.stringValue(thing["added"]),
            ModelBrowserHTTP.stringValue(thing["created_at"]),
        ].compactMap { $0 }.first.map { String($0.prefix(10)) }
        let commentsTotal = ModelBrowserHTTP.intValue(thing["root_comment_count"])
            ?? ModelBrowserHTTP.intValue(thing["comment_count"])

        return ModelDetail(
            listing: updatedListing,
            description: descParts.joined(separator: "\n\n"),
            images: images,
            likes: ModelBrowserHTTP.intValue(thing["like_count"]),
            published: published,
            files: files,
            commentsTotal: commentsTotal
        )
    }

    static func flatComments(_ item: ModelListing, token: String) async throws -> CommentPage {
        let tok = ModelBrowserHTTP.urlEncode(token)
        guard let arr = try? await ModelBrowserHTTP.getJSONArray(
            urlString: "\(base)/things/\(item.id)/comments?access_token=\(tok)",
            headers: auth(token)
        ) else {
            return CommentPage()
        }
        var rows: [CommentPage.Row] = []
        for o in arr {
            guard let id = ModelBrowserHTTP.stringValue(o["id"]),
                  !ModelBrowserHTTP.boolValue(o["is_deleted"]),
                  let body = ModelBrowserHTTP.stringValue(o["body"])
            else { continue }
            let user = o["user"] as? [String: Any]
            let isRoot = (o["is_root_comment"] as? Bool) ?? true
            let parentId = isRoot ? nil : ModelBrowserHTTP.stringValue(o["parent_id"])
            let comment = ModelComment(
                id: id,
                author: ModelBrowserHTTP.stringValue(user?["name"]) ?? String(localized: "Unknown"),
                avatarUrl: ModelBrowserHTTP.stringValue(user?["thumbnail"]).flatMap { $0.hasPrefix("http") ? $0 : nil },
                createdAt: ModelBrowserHTTP.stringValue(o["added"]),
                text: body
            )
            rows.append(CommentPage.Row(comment: comment, label: parentId))
        }
        return CommentPage(rows: rows)
    }

    private static func pickImageSize(_ sizes: [[String: Any]]) -> String? {
        for wanted in [("display", "large"), ("preview", "featured"), ("display", "medium")] {
            if let match = sizes.first(where: {
                ($0["type"] as? String) == wanted.0 && ($0["size"] as? String) == wanted.1
            }), let url = ModelBrowserHTTP.stringValue(match["url"]), url.hasPrefix("http") {
                return url
            }
        }
        return sizes.compactMap { ModelBrowserHTTP.stringValue($0["url"]) }.first { $0.hasPrefix("http") }
    }
}
