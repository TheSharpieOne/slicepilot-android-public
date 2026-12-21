import Combine
import Foundation

// `repo/ModelBrowser.kt` — the model-catalogue data types. Home's feed is the first screen to
// need them, so they land here (Package.swift: SliceKit is "Swift app logic: engine handle,
// models, cloud, repos") instead of waiting for the Browse screen to be ported.
//
// The Kotlin `ModelBrowser` class is a network engine built on an HTTP client, prefs and a
// favorites store. Its *types* are portable today and its *behaviour* is not, so this file
// ports the types in full and gives the class the same surface returning defaults — the same way
// `SliceCore` stubs the engine: fix the shape now, fill the body in Phase 5.

/// `repo/ModelBrowser.kt:134 ModelSource` — the model sites the app browses.
/// Kotlin's comment: "Declaration order is the fixed section display order."
public enum ModelSource: String, CaseIterable, Hashable, Sendable {
    case makerWorld = "makerworld"
    case printables = "printables"
    case thingiverse = "thingiverse"
    case nexprint = "nexprint"

    /// `ModelSource.label` — the brand spelling the UI prints (not the raw id).
    public var label: String {
        switch self {
        case .makerWorld: "MakerWorld"
        case .printables: "Printables"
        case .thingiverse: "Thingiverse"
        case .nexprint: "Nexprint"
        }
    }

    /// `ModelSource.Companion.from(id:)` — resolve a source from the id a site payload carries.
    public static func from(id: String) -> ModelSource? { ModelSource(rawValue: id.lowercased()) }
}

/// `repo/ModelBrowser.kt:23 ModelListing` — one searchable model on a source site.
public struct ModelListing: Hashable, Sendable, Identifiable {
    /// The source site's own id namespace, i.e. `"makerworld"`.
    public let source: String
    public let id: String
    public let name: String
    public let author: String?
    public let thumbnailUrl: String?
    public let downloads: Int?

    public init(
        source: String,
        id: String,
        name: String,
        author: String? = nil,
        thumbnailUrl: String? = nil,
        downloads: Int? = nil
    ) {
        self.source = source
        self.id = id
        self.name = name
        self.author = author
        self.thumbnailUrl = thumbnailUrl
        self.downloads = downloads
    }

    /// `"<source>|<id>"` — the key Kotlin uses to share a star across screens.
    public var key: String { "\(source)|\(id)" }
}

/// `repo/ModelBrowser.kt:33 ModelFile` — a downloadable file (STL / 3MF / ZIP) of a listing.
public struct ModelFile: Hashable, Sendable {
    public let name: String
    public let url: String
    public let sizeBytes: Int64?

    public init(name: String, url: String, sizeBytes: Int64? = nil) {
        self.name = name
        self.url = url
        self.sizeBytes = sizeBytes
    }
}

/// `repo/ModelBrowser.kt:40 ModelComment` — one community comment on a model.
public struct ModelComment: Hashable, Sendable, Identifiable {
    public let id: String
    public let author: String
    public let avatarUrl: String?

    /// Source timestamp, e.g. `"2023-10-18T12:59:39.766071+00:00"`.
    public let createdAt: String?
    public let text: String

    /// Comments answering this one; empty on a reply itself.
    public var replies: [ModelComment] = []

    /// Photos the reviewer attached — Matrix renders a thumb strip with a "+N" tile.
    public var images: [String] = []

    /// Upvotes on this comment — Matrix prints "👍 0" under the body.
    public var likeCount: Int?

    /// Answers it has — Matrix prints "💬 1".
    public var replyCount: Int?

    public init(
        id: String,
        author: String,
        avatarUrl: String? = nil,
        createdAt: String? = nil,
        text: String,
        replies: [ModelComment] = [],
        images: [String] = [],
        likeCount: Int? = nil,
        replyCount: Int? = nil
    ) {
        self.id = id
        self.author = author
        self.avatarUrl = avatarUrl
        self.createdAt = createdAt
        self.text = text
        self.replies = replies
        self.images = images
        self.likeCount = likeCount
        self.replyCount = replyCount
    }
}

/// `repo/ModelBrowser.kt:64 CommentPage` — one comments request's worth of rows plus the count
/// the source itself stated. A live count beats the one cached on the model, because sites keep
/// counting deleted comments.
public struct CommentPage: Hashable, Sendable {
    /// `rows` element type. Kotlin's `List<Pair<ModelComment, String?>>` becomes a named struct
    /// because tuple types cannot carry `Hashable`/`Codable` conformance — and the pair's second
    /// member is the label the source wants shown for the row, which differs from
    /// `comment.author` when a site nests every reply inside its root comment's row (Printables).
    public struct Row: Hashable, Sendable {
        public let comment: ModelComment
        public let label: String?

        public init(comment: ModelComment, label: String? = nil) {
            self.comment = comment
            self.label = label
        }
    }

    public var rows: [Row] = []

    /// What the source says it has, when its response says.
    public var total: Int?

    /// Where the source's numbering continues after this page, for sites that nest more comments
    /// in a row than it counts per page (Printables).
    public var nextOffset: Int?

    public init(
        rows: [Row] = [],
        total: Int? = nil,
        nextOffset: Int? = nil
    ) {
        self.rows = rows
        self.total = total
        self.nextOffset = nextOffset
    }
}

public struct ParametricSourceFile: Hashable, Identifiable, Sendable {
    public var id: String { unikey }
    public let modelName: String
    public let modelFileName: String
    public let unikey: String
    public let modelType: String
    public let modelUrl: String
    public let isProtected: Bool
    public let dirName: String
    public let fusionParameters: String
    public let fusionId: String

    public init(
        modelName: String,
        modelFileName: String,
        unikey: String,
        modelType: String,
        modelUrl: String,
        isProtected: Bool,
        dirName: String,
        fusionParameters: String = "",
        fusionId: String = ""
    ) {
        self.modelName = modelName
        self.modelFileName = modelFileName
        self.unikey = unikey
        self.modelType = modelType
        self.modelUrl = modelUrl
        self.isProtected = isProtected
        self.dirName = dirName
        self.fusionParameters = fusionParameters
        self.fusionId = fusionId
    }
}

public struct ParametricInfo: Hashable, Sendable {
    public let designId: String
    public let unikey: String
    public let modelType: String
    public let modelName: String
    public let modelUrl: String
    public let customizerUrl: String
    public let mobileUrl: String
    public let isProtected: Bool
    public let dirName: String
    public let modelFileName: String
    public let fusionParameters: String
    public let fusionId: String
    public let sourceFiles: [ParametricSourceFile]

    public init(
        designId: String,
        unikey: String,
        modelType: String,
        modelName: String,
        modelUrl: String,
        customizerUrl: String,
        mobileUrl: String,
        isProtected: Bool,
        dirName: String,
        modelFileName: String,
        fusionParameters: String = "",
        fusionId: String = "",
        sourceFiles: [ParametricSourceFile]
    ) {
        self.designId = designId
        self.unikey = unikey
        self.modelType = modelType
        self.modelName = modelName
        self.modelUrl = modelUrl
        self.customizerUrl = customizerUrl
        self.mobileUrl = mobileUrl
        self.isProtected = isProtected
        self.dirName = dirName
        self.modelFileName = modelFileName
        self.fusionParameters = fusionParameters
        self.fusionId = fusionId
        self.sourceFiles = sourceFiles
    }

    public func selecting(_ file: ParametricSourceFile) -> ParametricInfo {
        let site = "https://makerworld.com"
        let encName = ModelBrowserHTTP.urlEncode(file.modelName)
        let modeSuffix: String
        let custSuffix: String
        if file.modelType == "f3d" {
            modeSuffix = "&isFusion=true"
            custSuffix = "&unikey=\(file.unikey)&isFusion=true"
        } else if file.isProtected {
            modeSuffix = "&protected=true"
            custSuffix = "&protected=true"
        } else {
            modeSuffix = ""
            custSuffix = "&unikey=\(file.unikey)"
        }
        let custUrl = "\(site)/en/makerlab/parametricModelMaker?designId=\(designId)&modelName=\(encName)\(custSuffix)"
        let mobUrl = "\(site)/en/makerlab-app/parametricModelMaker/edit?designId=\(designId)&unikey=\(file.unikey)&local=en&source=model_page\(modeSuffix)"
        return ParametricInfo(
            designId: designId,
            unikey: file.unikey,
            modelType: file.modelType,
            modelName: file.modelName,
            modelUrl: file.modelUrl,
            customizerUrl: custUrl,
            mobileUrl: mobUrl,
            isProtected: file.isProtected,
            dirName: file.dirName,
            modelFileName: file.modelFileName,
            fusionParameters: file.fusionParameters,
            fusionId: file.fusionId,
            sourceFiles: sourceFiles
        )
    }
}

/// `repo/ModelBrowser.kt:75 ModelDetail` — everything shown when a search result is tapped.
public struct ModelDetail: Hashable, Sendable {
    public let listing: ModelListing
    public let description: String
    public let images: [String]
    public let likes: Int?
    public let published: String?
    public let files: [ModelFile]

    /// Comments already fetched. Sources that cannot report them leave both defaults, so the UI
    /// can tell "none" (empty) from "unavailable" (nil).
    public var comments: [ModelComment] = []

    /// Total on the site, which can be far larger than `comments`.
    public var commentsTotal: Int?

    /// Non-nil for MakerWorld MakerLab parametric/OpenSCAD models.
    public var parametric: ParametricInfo? = nil

    public init(
        listing: ModelListing,
        description: String,
        images: [String] = [],
        likes: Int? = nil,
        published: String? = nil,
        files: [ModelFile] = [],
        comments: [ModelComment] = [],
        commentsTotal: Int? = nil,
        parametric: ParametricInfo? = nil
    ) {
        self.listing = listing
        self.description = description
        self.images = images
        self.likes = likes
        self.published = published
        self.files = files
        self.comments = comments
        self.commentsTotal = commentsTotal
        self.parametric = parametric
    }
}

/// `repo/ModelBrowser.kt:92 SourceSection` — one source's results, as one block of the combined
/// results list.
public struct SourceSection: Hashable, Sendable {
    public let source: ModelSource
    public var loading: Bool = false
    public var results: [ModelListing] = []

    /// Last fetched page (page 1 is loaded by search / loadHome).
    public var page: Int = 1

    /// More pages may exist: the grid auto-fetches them while scrolling.
    public var hasMore: Bool = false
    public var loadingMore: Bool = false

    public init(
        source: ModelSource,
        loading: Bool = false,
        results: [ModelListing] = [],
        page: Int = 1,
        hasMore: Bool = false,
        loadingMore: Bool = false
    ) {
        self.source = source
        self.loading = loading
        self.results = results
        self.page = page
        self.hasMore = hasMore
        self.loadingMore = loadingMore
    }
}

/// `repo/ModelBrowser.kt:103 BrowseState` — everything the browse UI renders, in one value.
/// Ported whole (not just the fields Home reads) so the Browse screen does not have to reshape
/// it later.
public struct BrowseState: Hashable, Sendable {
    public var query: String = ""

    /// Sections always in the fixed display order of `ModelSource`.
    public var sections: [SourceSection] = []

    /// True while the sections show each site's popular models (empty search bar).
    public var isHomeFeed: Bool = false
    public var hasSearched: Bool = false
    public var error: String?

    public var detail: ModelDetail?
    public var loadingDetail: Bool = false
    public var downloadingFile: String?

    /// File name whose star ("keep in My models") action is downloading.
    public var favoritingFile: String?
    public var downloadProgress: Int = 0

    public var commentsLoading: Bool = false
    public var commentsLoadingMore: Bool = false

    /// Set when a comments page fails, so the section can offer a retry. The flag exists because
    /// some sites' own counters exceed what their paging returns (Nexprint / MakerWorld).
    public var commentsExhausted: Bool = false
    public var commentsMoreError: String?

    /// MakerWorld ("Bambu") sign-in state, drives the sign-in row in the feed.
    public var bambuSignedIn: Bool = false
    public var bambuSigningIn: Bool = false
    public var bambuNeedsCode: Bool = false
    public var bambuPendingEmail: String = ""
    public var bambuPendingTfaKey: String = ""
    public var bambuNeedsWebChallenge: Bool = false

    /// Printables' Prusa Account (Android `BrowseState.printablesSignedIn/SigningIn/Email`): a download
    /// needs the bearer since Printables stopped handing files to anonymous callers.
    public var printablesSignedIn: Bool = false
    public var printablesSigningIn: Bool = false
    /// The account last used, offered back by the form. The password is never kept.
    public var printablesEmail: String = ""

    /// Recent search queries, newest first (persisted in `UserDefaults`).
    public var searchHistory: [String] = []

    public init(
        query: String = "",
        sections: [SourceSection] = [],
        isHomeFeed: Bool = false,
        hasSearched: Bool = false,
        error: String? = nil,
        detail: ModelDetail? = nil,
        loadingDetail: Bool = false,
        downloadingFile: String? = nil,
        favoritingFile: String? = nil,
        downloadProgress: Int = 0,
        commentsLoading: Bool = false,
        commentsLoadingMore: Bool = false,
        commentsExhausted: Bool = false,
        commentsMoreError: String? = nil,
        bambuSignedIn: Bool = false,
        bambuSigningIn: Bool = false,
        bambuNeedsCode: Bool = false,
        bambuPendingEmail: String = "",
        searchHistory: [String] = []
    ) {
        self.query = query
        self.sections = sections
        self.isHomeFeed = isHomeFeed
        self.hasSearched = hasSearched
        self.error = error
        self.detail = detail
        self.loadingDetail = loadingDetail
        self.downloadingFile = downloadingFile
        self.favoritingFile = favoritingFile
        self.downloadProgress = downloadProgress
        self.commentsLoading = commentsLoading
        self.commentsLoadingMore = commentsLoadingMore
        self.commentsExhausted = commentsExhausted
        self.commentsMoreError = commentsMoreError
        self.bambuSignedIn = bambuSignedIn
        self.bambuSigningIn = bambuSigningIn
        self.bambuNeedsCode = bambuNeedsCode
        self.bambuPendingEmail = bambuPendingEmail
        self.searchHistory = searchHistory
    }
}

/// `repo/FavoritesStore.kt:18 FavoriteModel` — a model the user kept ("My models").
public struct FavoriteModel: Hashable, Sendable, Identifiable {
    public let id: String
    public let name: String
    public let source: String

    /// `"file|<name>"` — dedupe key so the star is shared across screens.
    public let key: String

    /// Source listing id when the favorite came from browse; powers card badges.
    public var listingId: String = ""

    public let path: String
    public let thumbPath: String?
    public let sizeBytes: Int64
    public let addedAt: Int64

    public init(
        id: String,
        name: String,
        source: String,
        key: String,
        listingId: String = "",
        path: String,
        thumbPath: String?,
        sizeBytes: Int64,
        addedAt: Int64
    ) {
        self.id = id
        self.name = name
        self.source = source
        self.key = key
        self.listingId = listingId
        self.path = path
        self.thumbPath = thumbPath
        self.sizeBytes = sizeBytes
        self.addedAt = addedAt
    }
}

/// `repo/ModelBrowser.kt:154 ModelBrowser` — the live search / detail / download engine behind
/// every listing screen (MakerWorld, Printables, Thingiverse, Nexprint).
@MainActor
public final class ModelBrowser: ObservableObject {
    /// `ModelBrowser.state` — the browse UI's whole render state.
    @Published public var state = BrowseState()

    /// `ModelBrowser.favorites` — mirrored from `favoritesStore.entries` so every browse card and
    /// detail screen sees the same saved models as the Files tab.
    @Published public var favorites: [FavoriteModel] = []

    /// Backing favorites repository shared with `LibraryViewModel`.
    public let favoritesStore: FavoritesStore

    /// Optional Elegoo cloud token provider for Nexprint downloads & private comments.
    public var cloudTokenProvider: () -> String? = { nil }

    /// `ModelBrowser.thingiverseToken` (`repo/ModelBrowser.kt:279`) — persisted in `UserDefaults`.
    @Published public var thingiverseToken: String = ""

    private let defaults: UserDefaults
    private var bambuToken: String = ""
    private let printablesAuth: PrintablesAuth
    public let customizer: MakerworldCustomizer
    private var favoritesCancellable: AnyCancellable?

    private var resultsCache: [String: [ModelListing]] = [:]
    private var commentsCache: [String: [CommentPage.Row]] = [:]
    private var commentsOffsets: [String: Int] = [:]
    private var commentThreadsComplete: Set<String> = []
    private var commentsFetchingKey: String?

    private var homeLoaded = false
    private var searchGeneration = 0
    private var detailGeneration = 0
    private var activeTasks: [Task<Void, Never>] = []

    private static let thingiverseTokenKey = "slicepilot.thingiverse_token"
    private static let bambuTokenKey = "slicepilot.bambu_access_token"
    private static let searchHistoryKey = "slicepilot.search_history"
    private static let maxSearchHistory = 10
    private static let commentPageSize = 30

    public init(
        favoritesStore: FavoritesStore = FavoritesStore(),
        defaults: UserDefaults = .standard
    ) {
        self.favoritesStore = favoritesStore
        self.defaults = defaults
        self.customizer = MakerworldCustomizer(defaults: defaults)
        self.printablesAuth = PrintablesAuth(defaults: defaults)
        let savedTv = (defaults.string(forKey: Self.thingiverseTokenKey) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        self.thingiverseToken = savedTv.isEmpty ? BuildSecrets.shared.thingiverseToken : savedTv
        self.bambuToken = defaults.string(forKey: Self.bambuTokenKey) ?? ""
        self.state.bambuSignedIn = !self.bambuToken.isEmpty
        // An expired token still counts as signed in: a download refreshes it first.
        self.state.printablesSignedIn = self.printablesAuth.stored != nil
        self.state.printablesEmail = self.printablesAuth.savedEmail
        self.state.searchHistory = defaults.stringArray(forKey: Self.searchHistoryKey) ?? []
        self.favorites = favoritesStore.entries
        self.favoritesCancellable = favoritesStore.$entries
            .receive(on: DispatchQueue.main)
            .sink { [weak self] entries in
                self?.favorites = entries
            }
    }

    /// `ModelBrowser.setThingiverseToken(token)` (`repo/ModelBrowser.kt:284`).
    public func setThingiverseToken(_ token: String) {
        let trimmed = token.trimmingCharacters(in: .whitespacesAndNewlines)
        thingiverseToken = trimmed
        defaults.set(trimmed, forKey: Self.thingiverseTokenKey)
        if !trimmed.isEmpty {
            homeLoaded = false
            if state.query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                Task { await loadHome() }
            } else {
                search()
            }
        }
    }

    // --- search & popular feeds ----------------------------------------------

    /// `ModelBrowser.loadHome()` — fetch each source's popular-models page in parallel.
    public func loadHome() async {
        if !state.query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return }
        let cached: [SourceSection] = ModelSource.allCases.compactMap { src in
            guard let items = resultsCache[homeKey(src)] else { return nil }
            return SourceSection(source: src, results: items, hasMore: !items.isEmpty)
        }
        if !cached.isEmpty {
            state.sections = cached
            state.isHomeFeed = true
            state.hasSearched = false
            state.error = nil
            return
        }
        if homeLoaded { return }
        homeLoaded = true
        searchGeneration += 1
        let gen = searchGeneration
        state.sections = []
        state.isHomeFeed = true
        state.hasSearched = false
        state.error = nil

        let tvToken = thingiverseToken
        let bToken = bambuToken

        for src in ModelSource.allCases {
            if src == .thingiverse && tvToken.isEmpty { continue }
            replaceSection(src) { _ in SourceSection(source: src, loading: true) }
            let task = Task { [weak self] in
                do {
                    let results = try await Self.fetchPopular(src, page: 1, tvToken: tvToken, bambuToken: bToken)
                    await MainActor.run {
                        guard let self, self.searchGeneration == gen else { return }
                        if results.isEmpty {
                            self.replaceSection(src) { _ in nil }
                        } else {
                            self.resultsCache[self.homeKey(src)] = results
                            self.replaceSection(src) { _ in
                                SourceSection(source: src, results: results, page: 1, hasMore: !results.isEmpty)
                            }
                        }
                    }
                } catch {
                    await MainActor.run {
                        guard let self, self.searchGeneration == gen else { return }
                        self.replaceSection(src) { _ in nil }
                    }
                }
            }
            activeTasks.append(task)
        }
    }

    /// `ModelBrowser.setQuery(q)` (`repo/ModelBrowser.kt:458`) — clearing the bar after a search
    /// restores the popular home feed automatically.
    public func setQuery(_ query: String) {
        state.query = query
        if query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && state.hasSearched {
            homeLoaded = false
            Task { await loadHome() }
        }
    }

    public func searchQuery(_ query: String) {
        state.query = query
        search()
    }

    public func removeSearchHistory(_ query: String) {
        let next = state.searchHistory.filter { $0.caseInsensitiveCompare(query) != .orderedSame }
        state.searchHistory = next
        defaults.set(next, forKey: Self.searchHistoryKey)
    }

    public func clearSearchHistory() {
        state.searchHistory = []
        defaults.removeObject(forKey: Self.searchHistoryKey)
    }

    private func recordSearchHistory(_ query: String) {
        let clean = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        var next = state.searchHistory.filter { $0.caseInsensitiveCompare(clean) != .orderedSame }
        next.insert(clean, at: 0)
        if next.count > Self.maxSearchHistory {
            next = Array(next.prefix(Self.maxSearchHistory))
        }
        state.searchHistory = next
        defaults.set(next, forKey: Self.searchHistoryKey)
    }

    /// `ModelBrowser.search()` (`repo/ModelBrowser.kt:589`) — search every source in parallel.
    public func search() {
        let q = state.query.trimmingCharacters(in: .whitespacesAndNewlines)
        if q.isEmpty {
            homeLoaded = false
            Task { await loadHome() }
            return
        }
        recordSearchHistory(q)
        searchGeneration += 1
        let gen = searchGeneration

        let cached: [SourceSection] = ModelSource.allCases.compactMap { src in
            guard let items = resultsCache["\(src.rawValue)|\(q)"] else { return nil }
            return SourceSection(source: src, results: items, hasMore: !items.isEmpty)
        }
        state.sections = cached
        state.hasSearched = true
        state.isHomeFeed = false
        state.error = nil

        let tvToken = thingiverseToken
        let bToken = bambuToken

        for src in ModelSource.allCases {
            if src == .thingiverse && tvToken.isEmpty { continue }
            if cached.contains(where: { $0.source == src }) { continue }
            replaceSection(src) { _ in SourceSection(source: src, loading: true) }
            let task = Task { [weak self] in
                do {
                    let results = try await Self.fetchSearch(src, query: q, page: 1, tvToken: tvToken, bambuToken: bToken)
                    await MainActor.run {
                        guard let self, self.searchGeneration == gen else { return }
                        if results.isEmpty {
                            self.replaceSection(src) { _ in nil }
                        } else {
                            self.resultsCache["\(src.rawValue)|\(q)"] = results
                            self.replaceSection(src) { _ in
                                SourceSection(source: src, results: results, page: 1, hasMore: !results.isEmpty)
                            }
                        }
                    }
                } catch {
                    await MainActor.run {
                        guard let self, self.searchGeneration == gen else { return }
                        self.replaceSection(src) { _ in nil }
                    }
                }
            }
            activeTasks.append(task)
        }
    }

    public func search(_ query: String) async {
        setQuery(query)
        search()
    }

    /// `ModelBrowser.loadMore(source:)` (`repo/ModelBrowser.kt:643`).
    public func loadMore(_ source: ModelSource) {
        guard let section = state.sections.first(where: { $0.source == source }),
              !section.loading, !section.loadingMore, section.hasMore
        else { return }
        let gen = searchGeneration
        let nextPage = section.page + 1
        let q = state.query.trimmingCharacters(in: .whitespacesAndNewlines)
        let isHome = state.isHomeFeed
        let tvToken = thingiverseToken
        let bToken = bambuToken

        mutateSection(source) { $0.loadingMore = true }
        let task = Task { [weak self] in
            let fetched: [ModelListing]? = try? await (
                isHome
                    ? Self.fetchPopular(source, page: nextPage, tvToken: tvToken, bambuToken: bToken)
                    : Self.fetchSearch(source, query: q, page: nextPage, tvToken: tvToken, bambuToken: bToken)
            )
            await MainActor.run {
                guard let self, self.searchGeneration == gen else { return }
                self.mutateSection(source) { cur in
                    guard let more = fetched, !more.isEmpty else {
                        cur.loadingMore = false
                        cur.hasMore = false
                        return
                    }
                    let existingIds = Set(cur.results.map(\.id))
                    let fresh = more.filter { !existingIds.contains($0.id) }
                    if fresh.isEmpty {
                        cur.loadingMore = false
                        cur.hasMore = false
                    } else {
                        cur.results.append(contentsOf: fresh)
                        cur.page = nextPage
                        cur.loadingMore = false
                    }
                }
            }
        }
        activeTasks.append(task)
    }

    // --- detail & comments ---------------------------------------------------

    /// `ModelBrowser.openDetail(listing:)` (`repo/ModelBrowser.kt:702`).
    public func openDetail(_ listing: ModelListing) {
        detailGeneration += 1
        let gen = detailGeneration
        let key = listing.key
        state.detail = nil
        state.loadingDetail = true
        state.error = nil
        state.commentsLoading = false
        state.commentsLoadingMore = false
        state.commentsExhausted = commentThreadsComplete.contains(key)
        state.commentsMoreError = nil

        let tvToken = thingiverseToken
        let bToken = bambuToken
        let cToken = cloudTokenProvider()

        let task = Task { [weak self] in
            do {
                let detail = try await Self.fetchDetail(
                    listing,
                    tvToken: tvToken,
                    bambuToken: bToken,
                    cloudToken: cToken
                )
                await MainActor.run {
                    guard let self, self.detailGeneration == gen else { return }
                    self.state.detail = detail
                    self.state.loadingDetail = false
                    self.loadComments(detail.listing)
                }
            } catch {
                await MainActor.run {
                    guard let self, self.detailGeneration == gen else { return }
                    self.state.loadingDetail = false
                    self.state.error = ModelBrowserHTTP.readableError(error)
                }
            }
        }
        activeTasks.append(task)
    }

    /// `ModelBrowser.closeDetail()` (`repo/ModelBrowser.kt:938`).
    public func closeDetail() {
        detailGeneration += 1
        state.detail = nil
        state.loadingDetail = false
    }

    /// `ModelBrowser.loadComments(listing:)` (`repo/ModelBrowser.kt:782`).
    public func loadComments(_ listing: ModelListing) {
        let key = listing.key
        if let cached = commentsCache[key] {
            applyComments(for: listing, rows: cached, total: nil)
            return
        }
        if commentsFetchingKey == key { return }
        if listing.source == ModelSource.thingiverse.rawValue && thingiverseToken.isEmpty { return }

        commentsFetchingKey = key
        state.commentsLoading = true
        state.commentsMoreError = nil

        let tvToken = thingiverseToken
        let cToken = cloudTokenProvider()

        let task = Task { [weak self] in
            do {
                let page = try await Self.fetchComments(
                    listing,
                    offset: 0,
                    limit: Self.commentPageSize,
                    tvToken: tvToken,
                    cloudToken: cToken
                )
                await MainActor.run {
                    guard let self else { return }
                    if self.commentsFetchingKey == key { self.commentsFetchingKey = nil }
                    self.commentsCache[key] = page.rows
                    if let next = page.nextOffset {
                        self.commentsOffsets[key] = next
                    }
                    let exhausted = listing.source != ModelSource.printables.rawValue
                        || page.rows.isEmpty
                        || (page.nextOffset ?? 0) < Self.commentPageSize
                    if exhausted { self.commentThreadsComplete.insert(key) }
                    self.state.commentsLoading = false
                    self.state.commentsExhausted = exhausted
                    self.applyComments(for: listing, rows: page.rows, total: page.total)
                }
            } catch {
                await MainActor.run {
                    guard let self else { return }
                    if self.commentsFetchingKey == key { self.commentsFetchingKey = nil }
                    self.state.commentsLoading = false
                    self.state.commentsMoreError = ModelBrowserHTTP.readableError(error)
                }
            }
        }
        activeTasks.append(task)
    }

    public func loadMoreComments() {
        guard let detail = state.detail else { return }
        let listing = detail.listing
        let key = listing.key
        guard !state.commentsLoading, !state.commentsLoadingMore, !commentThreadsComplete.contains(key) else {
            state.commentsLoadingMore = false
            return
        }
        let offset = commentsOffsets[key] ?? (commentsCache[key]?.count ?? 0)
        state.commentsLoadingMore = true
        state.commentsMoreError = nil

        let tvToken = thingiverseToken
        let cToken = cloudTokenProvider()

        let task = Task { [weak self] in
            do {
                let page = try await Self.fetchComments(
                    listing,
                    offset: offset,
                    limit: Self.commentPageSize,
                    tvToken: tvToken,
                    cloudToken: cToken
                )
                await MainActor.run {
                    guard let self else { return }
                    var existing = self.commentsCache[key] ?? []
                    let seenIds = Set(existing.map(\.comment.id))
                    let fresh = page.rows.filter { !seenIds.contains($0.comment.id) }
                    existing.append(contentsOf: fresh)
                    self.commentsCache[key] = existing
                    if let next = page.nextOffset { self.commentsOffsets[key] = next }
                    let exhausted = fresh.isEmpty || listing.source != ModelSource.printables.rawValue
                    if exhausted { self.commentThreadsComplete.insert(key) }
                    self.state.commentsLoadingMore = false
                    self.state.commentsExhausted = exhausted
                    self.applyComments(for: listing, rows: existing, total: page.total)
                }
            } catch {
                await MainActor.run {
                    guard let self else { return }
                    self.state.commentsLoadingMore = false
                    self.state.commentsMoreError = ModelBrowserHTTP.readableError(error)
                }
            }
        }
        activeTasks.append(task)
    }

    private func applyComments(for listing: ModelListing, rows: [CommentPage.Row], total: Int?) {
        guard var detail = state.detail, detail.listing.key == listing.key else { return }
        detail.comments = ModelBrowserHTTP.threadComments(rows)
        if let total { detail.commentsTotal = total }
        state.detail = detail
    }

    // --- downloads and "My models" -------------------------------------------

    public func favoriteKey(_ file: ModelFile) -> String { "file|\(file.name)" }

    public func favoriteFile(
        _ detail: ModelDetail,
        file: ModelFile,
        onDone: @escaping (Bool) -> Void = { _ in }
    ) {
        guard state.favoritingFile == nil else {
            onDone(false)
            return
        }
        state.favoritingFile = file.name
        state.error = nil
        let key = favoriteKey(file)
        let bToken = bambuToken
        let cToken = cloudTokenProvider()

        let task = Task { [weak self] in
            do {
                let pToken = try await self?.printablesBearer(for: file) ?? ""
                let localURL = try await Self.downloadToCache(
                    file,
                    bambuToken: bToken,
                    cloudToken: cToken,
                    printablesToken: pToken,
                    onProgress: { _ in }
                )
                await MainActor.run {
                    guard let self else { return }
                    let saved = self.favoritesStore.add(
                        sourceFile: localURL,
                        name: file.name,
                        source: detail.listing.source,
                        key: key,
                        listingId: detail.listing.id
                    ) != nil
                    self.state.favoritingFile = nil
                    onDone(saved)
                }
            } catch {
                await MainActor.run {
                    guard let self else { return }
                    self.state.favoritingFile = nil
                    self.state.error = ModelBrowserHTTP.readableError(error)
                    onDone(false)
                }
            }
        }
        activeTasks.append(task)
    }

    public func unfavoriteFile(_ key: String) {
        if let entry = favoritesStore.entries.first(where: { $0.key == key }) {
            favoritesStore.remove(entry.id)
        }
    }

    public func download(_ file: ModelFile, onDone: @escaping (String?) -> Void = { _ in }) {
        guard state.downloadingFile == nil else { return }
        state.downloadingFile = file.name
        state.downloadProgress = 0
        state.error = nil

        let bToken = bambuToken
        let cToken = cloudTokenProvider()

        let task = Task { [weak self] in
            do {
                let pToken = try await self?.printablesBearer(for: file) ?? ""
                let localURL = try await Self.downloadToCache(
                    file,
                    bambuToken: bToken,
                    cloudToken: cToken,
                    printablesToken: pToken,
                    onProgress: { [weak self] pct in
                        Task { @MainActor [weak self] in
                            guard let self, self.state.downloadingFile == file.name else { return }
                            self.state.downloadProgress = pct
                        }
                    }
                )
                await MainActor.run {
                    guard let self else { return }
                    self.state.downloadingFile = nil
                    self.state.downloadProgress = 100
                    onDone(localURL.path)
                }
            } catch {
                await MainActor.run {
                    guard let self else { return }
                    let msg = ModelBrowserHTTP.readableError(error)
                    self.state.downloadingFile = nil
                    self.state.downloadProgress = 0
                    self.state.error = msg
                    if file.url.hasPrefix("makerworld://"), msg == ModelBrowserHTTP.makerWorldSignInRequired {
                        self.state.bambuSignedIn = false
                    }
                    onDone(nil)
                }
            }
        }
        activeTasks.append(task)
    }

    // --- MakerWorld (Bambu Lab) sign-in --------------------------------------

    public func bambuLogin(_ email: String, password: String, onDone: @escaping () -> Void = {}) {
        let trimmed = email.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, !password.isEmpty else { return }
        state.bambuSigningIn = true
        state.bambuNeedsWebChallenge = false
        state.error = nil

        let task = Task { [weak self] in
            do {
                let session = try await MakerworldAPI.bambuLogin(email: trimmed, password: password)
                await MainActor.run {
                    guard let self else { return }
                    self.bambuToken = session.accessToken
                    self.defaults.set(session.accessToken, forKey: Self.bambuTokenKey)
                    self.state.bambuSigningIn = false
                    self.state.bambuSignedIn = true
                    self.state.bambuNeedsCode = false
                    self.state.bambuPendingEmail = ""
                    self.state.bambuPendingTfaKey = ""
                    self.state.bambuNeedsWebChallenge = false
                    onDone()
                }
            } catch let e as ModelBrowserError {
                await MainActor.run {
                    guard let self else { return }
                    self.state.bambuSigningIn = false
                    switch e {
                    case .bambuVerificationRequired:
                        self.state.bambuNeedsCode = true
                        self.state.bambuPendingEmail = trimmed
                        self.state.bambuPendingTfaKey = ""
                        self.state.error = nil
                    case .bambuTfaRequired(let tfaKey, _):
                        self.state.bambuNeedsCode = true
                        self.state.bambuPendingEmail = trimmed
                        self.state.bambuPendingTfaKey = tfaKey
                        self.state.error = nil
                    case .bambuCaptchaRequired:
                        self.state.bambuNeedsCode = false
                        self.state.bambuPendingTfaKey = ""
                        self.state.bambuNeedsWebChallenge = true
                        self.state.error = nil
                    case .message(let msg):
                        self.state.error = msg
                    }
                }
            } catch {
                await MainActor.run {
                    guard let self else { return }
                    self.state.bambuSigningIn = false
                    self.state.error = ModelBrowserHTTP.readableError(error)
                }
            }
        }
        activeTasks.append(task)
    }

    public func bambuConsumeWebChallenge() {
        state.bambuNeedsWebChallenge = false
    }

    public func bambuVerify(_ code: String, onDone: @escaping () -> Void = {}) {
        let email = state.bambuPendingEmail
        let tfaKey = state.bambuPendingTfaKey
        let trimmed = code.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (!email.isEmpty || !tfaKey.isEmpty), !trimmed.isEmpty else { return }
        state.bambuSigningIn = true
        state.error = nil

        let task = Task { [weak self] in
            do {
                let session: BambuSession
                if !tfaKey.isEmpty {
                    session = try await MakerworldAPI.bambuLoginWithTfa(tfaKey: tfaKey, tfaCode: trimmed)
                } else {
                    session = try await MakerworldAPI.bambuLoginWithCode(email: email, code: trimmed)
                }
                await MainActor.run {
                    guard let self else { return }
                    self.bambuToken = session.accessToken
                    self.defaults.set(session.accessToken, forKey: Self.bambuTokenKey)
                    self.state.bambuSigningIn = false
                    self.state.bambuSignedIn = true
                    self.state.bambuNeedsCode = false
                    self.state.bambuPendingEmail = ""
                    self.state.bambuPendingTfaKey = ""
                    self.state.bambuNeedsWebChallenge = false
                    onDone()
                }
            } catch let e as ModelBrowserError {
                await MainActor.run {
                    guard let self else { return }
                    self.state.bambuSigningIn = false
                    if case .bambuCaptchaRequired = e {
                        self.state.bambuNeedsCode = false
                        self.state.bambuPendingTfaKey = ""
                        self.state.bambuNeedsWebChallenge = true
                        self.state.error = nil
                    } else {
                        self.state.error = e.localizedDescription
                    }
                }
            } catch {
                await MainActor.run {
                    guard let self else { return }
                    self.state.bambuSigningIn = false
                    self.state.error = ModelBrowserHTTP.readableError(error)
                }
            }
        }
        activeTasks.append(task)
    }

    public func bambuCancelVerification() {
        state.bambuNeedsCode = false
        state.bambuPendingEmail = ""
        state.bambuPendingTfaKey = ""
        state.bambuNeedsWebChallenge = false
    }

    // --- Printables: one Prusa Account credential (Android `ModelBrowser.printables*`) ---------

    /// True when this build can run the browser (Google) sign-in: a client id and its redirect.
    public var printablesOauthConfigured: Bool { printablesAuth.isBrowserSignInConfigured }

    /// The scheme `ASWebAuthenticationSession` waits for on the Prusa redirect.
    public var printablesCallbackScheme: String? { printablesAuth.callbackScheme }

    private func printablesAdopt(_ tokens: PrintablesTokens?) {
        printablesAuth.save(tokens)
        state.printablesSignedIn = !(tokens?.accessToken.isEmpty ?? true)
        state.printablesSigningIn = false
        state.error = nil
    }

    /// Email + password. `onDone` runs after a success so the picker the user asked for opens; a
    /// wrong password shows the account's own sentence and keeps the previous token.
    public func printablesLogin(_ email: String, password: String, onDone: @escaping () -> Void = {}) {
        guard !state.printablesSigningIn else { return }
        state.printablesSigningIn = true
        state.error = nil
        let auth = printablesAuth
        Task { [weak self] in
            let result = await auth.login(email: email, password: password)
            guard let self else { return }
            switch result {
            case let .success(tokens):
                self.printablesAdopt(tokens)
                self.state.printablesEmail = email.trimmingCharacters(in: .whitespacesAndNewlines)
                FirebaseTelemetry.logEvent("printables_login_success", parameters: ["method": "password"])
                onDone()
            case let .failure(message):
                self.state.printablesSigningIn = false
                self.state.error = message
            }
        }
    }

    /// Step 1 of the Google route: a fresh PKCE authorize URL entered through Prusa Account's
    /// `/login/google`. The caller opens it in `ASWebAuthenticationSession`.
    public func printablesGoogleSignInURL() -> URL? {
        guard !state.printablesSigningIn else { return nil }
        state.error = nil
        return printablesAuth.startSignIn(service: "google")
    }

    /// Step 1 of the browser route: a fresh PKCE authorize URL at Prusa Account's `/o/authorize/`,
    /// letting the user sign in with email/password, 2FA, Apple, Google, or SSO in the browser.
    public func printablesBrowserSignInURL() -> URL? {
        guard !state.printablesSigningIn else { return nil }
        state.error = nil
        return printablesAuth.startSignIn(service: nil)
    }

    /// The browser's answer: spend the code at `/o/token/` and adopt the token.
    public func printablesCompleteSignIn(callbackURL: URL, method: String = "google", onDone: @escaping () -> Void = {}) {
        state.printablesSigningIn = true
        let auth = printablesAuth
        Task { [weak self] in
            let tokens = await auth.completeSignIn(callbackURL: callbackURL.absoluteString)
            guard let self else { return }
            if let tokens {
                self.printablesAdopt(tokens)
                self.state.printablesEmail = auth.savedEmail
                FirebaseTelemetry.logEvent("printables_login_success", parameters: ["method": method])
                onDone()
            } else {
                self.state.printablesSigningIn = false
                self.state.error = String(localized: "Prusa Account did not finish the sign-in.")
            }
        }
    }

    public func setPrintablesError(_ error: String?) {
        state.printablesSigningIn = false
        state.error = error
    }

    /// Forgets the Prusa Account; the source stays browsable, only downloads ask again.
    public func printablesSignOut() {
        printablesAdopt(nil)
        state.printablesEmail = ""
    }

    /// The bearer a Printables download needs (`printablesEnsureFreshToken`): Prusa access tokens are
    /// short-lived, so an expired one is refreshed first; a refused refresh signs out so the sheet asks again.
    fileprivate func printablesBearer(for file: ModelFile) async throws -> String {
        guard file.url.hasPrefix("printables://"), let stored = printablesAuth.stored else { return "" }
        if !stored.isExpired(now: Int64(Date().timeIntervalSince1970 * 1000)) { return stored.accessToken }
        if let fresh = await printablesAuth.refresh() { return fresh.accessToken }
        printablesAdopt(nil)
        throw ModelBrowserError.message(String(localized: "Your Printables sign-in expired - sign in again to download."))
    }

    public func setBambuSigningIn(_ signingIn: Bool, error: String? = nil) {
        state.bambuSigningIn = signingIn
        if signingIn {
            state.error = nil
        } else if let error {
            state.error = error
        }
    }

    /// Saves tokens/cookies captured from `MakerWorldWebViewScreen` so one web sign-in covers
    /// both WebView Cloudflare clearance and native MakerWorld API / Customizer calls.
    public func setBambuWebSession(accessToken: String, refreshToken: String = "", uid: String = "", cookies: String = "") {
        if !cookies.isEmpty {
            customizer.setWebCookies(cookies)
        }
        let clean = accessToken.trimmingCharacters(in: .whitespacesAndNewlines)
        if !clean.isEmpty {
            bambuToken = clean
            defaults.set(clean, forKey: Self.bambuTokenKey)
            if !refreshToken.isEmpty {
                defaults.set(refreshToken, forKey: "slicepilot.bambu_refresh_token")
            }
            if !uid.isEmpty {
                defaults.set(uid, forKey: "slicepilot.bambu_uid")
            }
            state.bambuSignedIn = true
            state.bambuSigningIn = false
            state.error = nil
            state.bambuNeedsCode = false
            state.bambuPendingTfaKey = ""
            state.bambuNeedsWebChallenge = false
        }
    }

    /// Completes MakerWorld / Bambu Lab Google OAuth from the `BambuLoopbackServer` callback result
    /// (`BambuSocialLogin.kt:171 exchangeTicket`).
    public func bambuCompleteSocialCallback(
        _ result: BambuCallbackResult,
        onDone: @escaping () -> Void = {}
    ) {
        state.bambuSigningIn = true
        state.error = nil

        let task = Task { [weak self] in
            do {
                let session: BambuSocialSession
                switch result {
                case .ticket(let ticket):
                    session = try await BambuSocialLogin.exchangeTicket(ticket)
                case .directToken(let access, let refresh):
                    let uid = await BambuSocialLogin.fetchProfileUid(accessToken: access)
                    session = BambuSocialSession(accessToken: access, refreshToken: refresh, uid: uid)
                case .error(let msg):
                    throw ModelBrowserError.message(msg)
                }
                await MainActor.run {
                    guard let self else { return }
                    self.bambuToken = session.accessToken
                    self.defaults.set(session.accessToken, forKey: Self.bambuTokenKey)
                    self.state.bambuSigningIn = false
                    self.state.bambuSignedIn = true
                    self.state.bambuNeedsCode = false
                    self.state.bambuPendingEmail = ""
                    self.state.error = nil
                    onDone()
                }
            } catch {
                await MainActor.run {
                    guard let self else { return }
                    self.state.bambuSigningIn = false
                    self.state.error = ModelBrowserHTTP.readableError(error)
                }
            }
        }
        activeTasks.append(task)
    }

    public func dispose() {
        for t in activeTasks { t.cancel() }
        activeTasks.removeAll()
    }

    // MARK: - Helpers

    private func homeKey(_ source: ModelSource) -> String { "\(source.rawValue)|@home" }

    private func mutateSection(_ source: ModelSource, _ edit: (inout SourceSection) -> Void) {
        guard let index = state.sections.firstIndex(where: { $0.source == source }) else { return }
        edit(&state.sections[index])
    }

    private func replaceSection(_ source: ModelSource, _ transform: (SourceSection?) -> SourceSection?) {
        var current = state.sections
        let idx = current.firstIndex(where: { $0.source == source })
        let existing = idx.map { current[$0] }
        let updated = transform(existing)
        if let idx { current.remove(at: idx) }
        if let updated { current.append(updated) }
        let order = ModelSource.allCases
        current.sort {
            (order.firstIndex(of: $0.source) ?? 0) < (order.firstIndex(of: $1.source) ?? 0)
        }
        state.sections = current
    }

    private nonisolated static func fetchPopular(
        _ source: ModelSource,
        page: Int,
        tvToken: String,
        bambuToken: String
    ) async throws -> [ModelListing] {
        switch source {
        case .printables: return try await PrintablesAPI.popular(page: page)
        case .makerWorld: return try await MakerworldAPI.popular(page: page, token: bambuToken.isEmpty ? nil : bambuToken)
        case .nexprint: return try await NexprintAPI.popular(page: page)
        case .thingiverse:
            guard !tvToken.isEmpty else { return [] }
            return try await ThingiverseAPI.popular(token: tvToken, page: page)
        }
    }

    private nonisolated static func fetchSearch(
        _ source: ModelSource,
        query: String,
        page: Int,
        tvToken: String,
        bambuToken: String
    ) async throws -> [ModelListing] {
        switch source {
        case .printables: return try await PrintablesAPI.search(query, page: page)
        case .makerWorld: return try await MakerworldAPI.search(query, page: page, token: bambuToken.isEmpty ? nil : bambuToken)
        case .nexprint: return try await NexprintAPI.search(query, page: page)
        case .thingiverse:
            guard !tvToken.isEmpty else { return [] }
            return try await ThingiverseAPI.search(query, token: tvToken, page: page)
        }
    }

    private nonisolated static func fetchDetail(
        _ listing: ModelListing,
        tvToken: String,
        bambuToken: String,
        cloudToken: String?
    ) async throws -> ModelDetail {
        switch listing.source {
        case ModelSource.printables.rawValue:
            return try await PrintablesAPI.detail(listing)
        case ModelSource.makerWorld.rawValue:
            return try await MakerworldAPI.detail(listing, token: bambuToken.isEmpty ? nil : bambuToken)
        case ModelSource.nexprint.rawValue:
            return try await NexprintAPI.detail(listing, token: cloudToken)
        default:
            return try await ThingiverseAPI.detail(listing, token: tvToken)
        }
    }

    private nonisolated static func fetchComments(
        _ listing: ModelListing,
        offset: Int,
        limit: Int,
        tvToken: String,
        cloudToken: String?
    ) async throws -> CommentPage {
        switch listing.source {
        case ModelSource.printables.rawValue:
            return try await PrintablesAPI.commentsPage(listing, offset: offset, limit: limit)
        case ModelSource.makerWorld.rawValue:
            return try await MakerworldAPI.commentsPage(listing)
        case ModelSource.nexprint.rawValue:
            return try await NexprintAPI.flatComments(listing, token: cloudToken)
        case ModelSource.thingiverse.rawValue:
            guard !tvToken.isEmpty else { return CommentPage() }
            return try await ThingiverseAPI.flatComments(listing, token: tvToken)
        default:
            return CommentPage()
        }
    }

    private nonisolated static func resolveDownloadURL(
        _ file: ModelFile,
        bambuToken: String,
        cloudToken: String?,
        printablesToken: String = ""
    ) async throws -> String {
        if file.url.hasPrefix("printables://file/") {
            let parts = file.url.dropFirst("printables://file/".count).split(separator: "/").map(String.init)
            guard parts.count >= 3 else { throw ModelBrowserError.message(String(localized: "Bad Printables file reference.")) }
            return try await PrintablesAPI.downloadLink(printId: parts[0], fileId: parts[1], fileType: parts[2], token: printablesToken)
        }
        if file.url.hasPrefix("nexprint://file/") {
            let parts = file.url.dropFirst("nexprint://file/".count).split(separator: "/").map(String.init)
            guard parts.count >= 2 else { throw ModelBrowserError.message(String(localized: "Bad Nexprint file reference.")) }
            return try await NexprintAPI.presignedDownloadUrl(fileId: parts[0], modelId: parts[1], token: cloudToken)
        }
        if file.url.hasPrefix("makerworld://") {
            let ref = String(file.url.dropFirst("makerworld://".count))
            return try await MakerworldAPI.downloadUrl(ref: ref, token: bambuToken.isEmpty ? nil : bambuToken)
        }
        return file.url
    }

    private nonisolated static func downloadToCache(
        _ file: ModelFile,
        bambuToken: String,
        cloudToken: String?,
        printablesToken: String = "",
        onProgress: @escaping @Sendable (Int) -> Void
    ) async throws -> URL {
        let resolved = try await resolveDownloadURL(
            file, bambuToken: bambuToken, cloudToken: cloudToken, printablesToken: printablesToken
        )
        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        let downloadsDir = caches.appendingPathComponent("downloads", isDirectory: true)
        let safeName = ModelBrowserHTTP.sanitizeFilename(file.name)
        let dest = downloadsDir.appendingPathComponent(safeName)
        return try await ModelBrowserHTTP.downloadFile(from: resolved, to: dest, onProgress: onProgress)
    }
}
