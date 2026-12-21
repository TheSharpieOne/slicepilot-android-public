import SwiftUI
import SliceKit

//  `android/app/src/main/java/world/yemyat/slicepilot/ui/BrowseScreen.kt:92 ModelFindFeed` — the
//  Find tab's feed: the search field, the source filter, and one block per site. It used to live
//  in `Home/` as the "Home-embedded copy"; this is the full port of the shared composable, and
//  both `HomeView` and `BrowseView` now render this one file, the way Kotlin's HomeScreen.kt:274
//  and the Find tab render the one composable.
//
//  Everything drawn here comes from `ModelBrowser.state`. With the site clients unported (Phase 5)
//  that means four empty sections and the "Search all sites…" line, which is how Android renders a
//  browser that has not fetched yet — no sample listings are invented here.
//
//  The file carries the composables Kotlin declares beside the feed: `FeedLoadingCard` (:255),
//  `FeedStillLoading` (:274), `ThingiverseTokenField` (:470), `ModelCard` (:507) and
//  `SourceSectionBlock` (:358). `SourceListOverlay` (:399) and the detail screen live in their own
//  files because `MainActivity` hosts them, not the feed.

/// The Find tab's feed. Compose's signature is `ModelFindFeed(browser, onSeeMore)`, and this keeps
/// it: the browser is the single source of listings, and `onSeeMore` is how a host opens one
/// source's full list (`HomeViewModel.seeMore` sets `HomeRoute.browse`, `BrowseView` sets its own
/// `expanded`).
struct ModelFindFeed: View {
    @ObservedObject var browser: ModelBrowser
    var layoutSpec: FeedLayoutSpec = AdaptiveLayout.feedSpec(for: 390)
    let onSeeMore: (ModelSource) -> Void

    /// Compose's `var selectedSourceId by rememberSaveable { mutableStateOf<String?>(null) }` —
    /// the filter chip row's selection, which narrows the feed without opening anything. The two
    /// hosts keep their own, exactly as Compose remembers one per call site.
    @State private var selectedSourceId: String?
    @FocusState private var searchFocused: Bool

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: Space.md) {
            if layoutSpec.inlineSearchAndChips {
                HStack(spacing: Space.sm) {
                    searchField
                        .frame(maxWidth: 330)
                    filterChips
                }
                recentSearchesCard
                    .frame(maxWidth: 330)
            } else {
                searchField
                recentSearchesCard
                filterChips
            }
            if browser.thingiverseToken.isEmpty {
                ThingiverseTokenField(browser: browser)
            }
            states
        }
        .task { await browser.loadHome() }
    }

    private var filteredRecentSearches: [String] {
        let q = browser.state.query.trimmingCharacters(in: .whitespacesAndNewlines)
        if q.isEmpty { return browser.state.searchHistory }
        return browser.state.searchHistory.filter { $0.localizedCaseInsensitiveContains(q) }
    }

    @ViewBuilder private var recentSearchesCard: some View {
        let items = filteredRecentSearches
        if searchFocused && !items.isEmpty {
            VStack(alignment: .leading, spacing: 0) {
                HStack {
                    Text("Recent searches")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(colors.onSurfaceVariant)
                    Spacer()
                    Button("Clear") {
                        browser.clearSearchHistory()
                    }
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(colors.primary)
                    .buttonStyle(.plain)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 8)

                Divider().overlay(Color.LanternGold.opacity(0.16))

                ForEach(items.prefix(6), id: \.self) { item in
                    HStack(spacing: 10) {
                        Button {
                            searchFocused = false
                            browser.searchQuery(item)
                        } label: {
                            HStack(spacing: 8) {
                                Image(systemName: "clock.arrow.circlepath")
                                    .font(.system(size: 13))
                                    .foregroundStyle(colors.onSurfaceVariant)
                                Text(item)
                                    .font(.system(size: 14))
                                    .foregroundStyle(colors.onSurface)
                                    .lineLimit(1)
                                Spacer()
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)

                        Button {
                            browser.removeSearchHistory(item)
                        } label: {
                            Image(systemName: "xmark")
                                .font(.system(size: 11, weight: .semibold))
                                .foregroundStyle(colors.onSurfaceVariant)
                                .frame(width: 28, height: 28)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Remove \(item)")
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                }
            }
            .background(colors.surface, in: RoundedRectangle(cornerRadius: Radius.md, style: .circular))
            .overlay(
                RoundedRectangle(cornerRadius: Radius.md, style: .circular)
                    .strokeBorder(Color.LanternGold.opacity(0.22), lineWidth: 1)
            )
        }
    }

    // MARK: - Search field (BrowseScreen.kt's OutlinedTextField)

    private var searchField: some View {
        HStack(spacing: Space.sm) {
            Image(systemName: "magnifyingglass")
                .font(.system(size: 14))
                .foregroundStyle(.secondary)
            TextField(
                "Search all sites…",
                text: Binding(
                    get: { browser.state.query },
                    set: { browser.setQuery($0) }
                )
            )
            .font(Typography.bodyMedium.font)
            .focused($searchFocused)
            .submitLabel(.search)
            .onSubmit {
                searchFocused = false
                browser.search()
            }

            // Compose's trailingIcon block, which only exists once there is something to clear.
            if !browser.state.query.isEmpty {
                Button {
                    browser.setQuery("")
                } label: {
                    Image(systemName: "xmark.circle.fill").font(.system(size: 14))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Clear search")

                Button {
                    searchFocused = false
                    browser.search()
                } label: {
                    Image(systemName: "arrow.right")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(colors.primary)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Search")
            }
        }
        .padding(.horizontal, Space.md)
        .frame(height: 44)
        .background(
            colors.surfaceVariant.opacity(0.5),
            in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
        )
    }

    // MARK: - Filter chips (BrowseScreen.kt's FilterChip row)

    /// Compose's `Row(horizontalArrangement = spacedBy(8.dp), modifier = …horizontalScroll())` of
    /// `FilterChip`s: "All" plus one per source. SwiftUI has no chip, so the port uses the same
    /// bordered-label shape `PrinterView`'s `OtherPrinters` established for Compose chips.
    ///
    /// The set is `remember(browser.thingiverseToken) { ModelSource.entries.filter { it !=
    /// THINGIVERSE || browser.thingiverseToken.isNotBlank() } }` — Thingiverse is absent until a
    /// token exists, because a source that cannot answer has no place in the filter.
    private var filterChips: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                chip(label: String(localized: "All"), selected: selectedSourceId == nil) { selectedSourceId = nil }
                ForEach(filterSources, id: \.self) { source in
                    chip(label: source.label, selected: selectedSourceId == source.rawValue) {
                        // Tapping the selected chip again clears the filter, as Kotlin's
                        // `selectedSourceId = if (selectedSourceId == src.id) null else src.id` does.
                        selectedSourceId = selectedSourceId == source.rawValue ? nil : source.rawValue
                    }
                }
            }
            .padding(.vertical, 2)
        }
    }

    private var filterSources: [ModelSource] {
        ModelSource.allCases.filter {
            $0 != .thingiverse || !browser.thingiverseToken.isEmpty
        }
    }

    private func chip(label: String, selected: Bool, onClick: @escaping () -> Void) -> some View {
        Button(action: onClick) {
            Text(label)
                .font(.system(size: 13, weight: selected ? .bold : .regular))
                .lineLimit(1)
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .background(
                    Capsule().fill(selected ? colors.primary.opacity(0.12) : colors.surfaceVariant.opacity(0.5))
                )
                .overlay(Capsule().stroke(selected ? colors.primary : .clear, lineWidth: 1))
        }
        .buttonStyle(.plain)
    }

    // MARK: - The feed's three states (BrowseScreen.kt's `when`)

    /// Kotlin's comment on this block is the whole design: "One loading state for the whole feed,
    /// never one per source: each site used to draw its own spinner under its own header, so a cold
    /// start ran four animations at once on an otherwise empty page. Sources that are still in
    /// flight render nothing; the placeholder below covers the empty feed, and a single line reports
    /// what is left once some results are already on screen."
    @ViewBuilder private var states: some View {
        if let error = browser.state.error {
            Text(error)
                .styled(Typography.bodySmall)
                .foregroundStyle(colors.error)
        }

        let filteredSections = filteredSections()
        let loadingSections = filteredSections.filter { $0.loading }
        let readySections = filteredSections.filter { !$0.loading }
        // "The first frame happens before loadHome() has created its sections; without this the page
        // flashes its 'search these sites' hint and then jumps to the loaders."
        let starting = !browser.state.hasSearched && !browser.state.isHomeFeed
            && browser.state.sections.isEmpty && browser.state.error == nil

        if readySections.isEmpty && (!loadingSections.isEmpty || starting) {
            FeedLoadingCard(popular: browser.state.isHomeFeed)
        } else if readySections.isEmpty {
            Text(emptyFeedMessage)
                .styled(Typography.bodySmall)
                .foregroundStyle(colors.onSurfaceVariant)
                .padding(.vertical, Space.lg)
        } else {
            let favoritedListings = favoritedKeys
            ForEach(readySections, id: \.source) { section in
                SourceSectionBlock(
                    section: section,
                    popular: browser.state.isHomeFeed,
                    columns: layoutSpec.columns,
                    cardSpacing: layoutSpec.cardSpacing,
                    previewLimit: selectedSourceId != nil ? layoutSpec.previewLimitSingle : layoutSpec.previewLimitAll,
                    favoritedListings: favoritedListings,
                    onOpen: { browser.openDetail($0) },
                    onSeeMore: { onSeeMore(section.source) }
                )
            }
            if !loadingSections.isEmpty {
                FeedStillLoading(sources: loadingSections.map { $0.source.label })
            }
        }
    }

    /// `selectedSourceId?.let { id -> st.sections.filter { it.source.id == id } } ?: st.sections`
    private func filteredSections() -> [SourceSection] {
        guard let selectedSourceId else { return browser.state.sections }
        return browser.state.sections.filter { $0.source.rawValue == selectedSourceId }
    }

    /// The three empty-feed lines Kotlin picks between, in the same order.
    private var emptyFeedMessage: String {
        if browser.state.hasSearched { return String(localized: "No results.") }
        if browser.state.isHomeFeed { return String(localized: "Couldn't load popular models. Search above.") }
        return String(localized: "Search Printables, Thingiverse, Nexprint and MakerWorld without leaving the app.")
    }

    /// `favEntries.mapNotNull { e -> e.listingId.takeIf { it.isNotBlank() }
    /// ?.let { "${e.source}|$it" } }.toSet()` — the keys of every saved model, so a card that is
    /// already in Files shows a filled star instead of inviting a second copy.
    private var favoritedKeys: Set<String> {
        Set(browser.favorites.compactMap { favorite in
            favorite.listingId.isEmpty ? nil : "\(favorite.source)|\(favorite.listingId)"
        })
    }
}

// MARK: - FeedLoadingCard (BrowseScreen.kt:255)

/// "The feed's only loading animation: one card saying what is on its way, drawn until the first
/// source answers. It is deliberately the shared [WavyDots] gesture rather than a spinner, so the
/// wait reads as the same 'content will replace this' as every other fetch in the app."
private struct FeedLoadingCard: View {
    let popular: Bool

    var body: some View {
        BrandCard(contentPadding: Space.lg) {
            HStack(spacing: Space.sm) {
                WavyDots()
                Text(popular ? "Loading popular models…" : "Searching every site…")
                    .styled(Typography.bodySmall)
                    .foregroundStyle(.secondary)
            }
        }
    }
}

// MARK: - FeedStillLoading (BrowseScreen.kt:274)

/// "Sources still answering once results are on screen — named, so the wait is specific."
private struct FeedStillLoading: View {
    let sources: [String]

    var body: some View {
        HStack(spacing: Space.sm) {
            WavyDots(dotSize: 6, waveHeight: 3)
            Text("Still loading \(sources.joined(separator: ", "))…")
                .styled(Typography.bodySmall)
                .foregroundStyle(.secondary)
                .lineLimit(2)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.top, Space.xs)
        .padding(.bottom, Space.sm)
    }
}

// MARK: - ThingiverseTokenField (BrowseScreen.kt:470)

/// The card that asks for the one API key a source needs. Kotlin keeps the typed value in a local
/// `remember` and only commits it on Save, so a half-typed token never disables the chip row.
private struct ThingiverseTokenField: View {
    @ObservedObject var browser: ModelBrowser
    @State private var token: String = ""
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        BrandCard(contentPadding: Space.md) {
            VStack(alignment: .leading, spacing: 8) {
                Text("Thingiverse API token required")
                    .styled(Typography.bodyMedium)
                    .foregroundStyle(.primary)
                Text("Create a free app at thingiverse.com/developers, paste the Access Token here.")
                    .styled(Typography.bodySmall)
                    .foregroundStyle(colors.onSurfaceVariant)
                HStack(spacing: 8) {
                    TextField(
                        "Access token",
                        text: $token
                    )
                    .font(Typography.bodyMedium.font)
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                    .padding(.horizontal, Space.md)
                    .frame(height: 44)
                    .background(
                        colors.surfaceVariant.opacity(0.5),
                        in: RoundedRectangle(cornerRadius: 12, style: .circular)
                    )
                    BrandButton(
                        text: String(localized: "Save"),
                        onClick: { browser.setThingiverseToken(token) },
                        role: .Secondary,
                        height: ButtonSize.Small
                    )
                }
            }
        }
    }
}

// MARK: - SourceSectionBlock (BrowseScreen.kt:358)

/// One source's header plus its preview cards, two per row — the feed's unit of content.
///
/// Kotlin's `section.results.take(previewLimit).chunked(2).forEach { rowItems → Row(spacedBy 12) }`
/// with `if (rowItems.size == 1) Spacer(Modifier.weight(1f))`: an odd last card keeps the half-width
/// slot instead of stretching across the page, which is what keeps the grid aligned.
private struct SourceSectionBlock: View {
    let section: SourceSection
    let popular: Bool
    var columns: Int = 2
    var cardSpacing: CGFloat = 12
    var previewLimit: Int = 4
    var favoritedListings: Set<String> = []
    let onOpen: (ModelListing) -> Void
    let onSeeMore: () -> Void

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        let cols = max(1, columns)
        VStack(alignment: .leading, spacing: Space.sm) {
            HStack {
                BrandSectionLabel(
                    text: popular ? String(localized: "Popular on \(section.source.label)") : section.source.label
                )
                Spacer()
                // Kotlin shows the action when there are hidden results *or* another page to fetch,
                // so a source that paged out but rendered nothing yet still offers "See more".
                if section.results.count > previewLimit || section.hasMore {
                    Button(action: onSeeMore) {
                        Text("See more")
                            .styled(Typography.titleSmall)
                            .foregroundStyle(colors.primary)
                            .padding(.vertical, 6)
                            .padding(.leading, 12)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
            .zIndex(1)

            // "A source still fetching is simply absent: the feed owns the one loading animation
            // (see ModelFindFeed), so a half-arrived search never shows a spinner per site."
            ForEach(rows(columns: cols), id: \.self) { row in
                HStack(spacing: cardSpacing) {
                    ForEach(row, id: \.key) { listing in
                        ModelCard(
                            item: listing,
                            favorited: favoritedListings.contains(listing.key),
                            onClick: { onOpen(listing) }
                        )
                    }
                    if row.count < cols {
                        ForEach(0 ..< (cols - row.count), id: \.self) { _ in
                            Color.clear.frame(maxWidth: .infinity)
                        }
                    }
                }
            }
        }
    }

    private func rows(columns: Int) -> [[ModelListing]] {
        Array(section.results.prefix(previewLimit)).chunked(into: columns)
    }
}

// MARK: - ModelCard (BrowseScreen.kt:507)

/// A listing's card: thumbnail, name, author, download count.
///
/// "Always render author/downloads rows (empty when absent) so cards stay equal height" — the
/// blank-`Text` branches below are that rule, not an oversight: SwiftUI collapses an empty `Text`,
/// so the placeholder string is what keeps two cards in a row the same height.
struct ModelCard: View {
    let item: ModelListing
    var favorited: Bool = false
    let onClick: () -> Void

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        Button(action: onClick) {
            BrandCard(contentPadding: 0) {
                VStack(alignment: .leading, spacing: 0) {
                    thumbnail
                    VStack(alignment: .leading, spacing: 2) {
                        Text(item.name)
                            .styled(Typography.bodyMedium)
                            .foregroundStyle(.primary)
                            .lineLimit(2, reservesSpace: true)
                        Text(item.author?.isEmpty == false ? item.author! : " ")
                            .styled(Typography.bodySmall)
                            .foregroundStyle(colors.onSurfaceVariant)
                            .lineLimit(1)
                        downloadsRow
                    }
                    .padding(12)
                }
            }
            .contentShape(RoundedRectangle(cornerRadius: Radius.lg, style: .circular))
        }
        .buttonStyle(.plain)
    }

    /// The 120-pt image slot with the "In My models" star floated over its top-right corner on a
    /// translucent black disc — Compose's `Box` + `Alignment.TopEnd` with
    /// `padding(Space.xs).size(22.dp).background(Color.Black.copy(alpha: 0.6f), CircleShape)`.
    private var thumbnail: some View {
        ZStack(alignment: .topTrailing) {
            Color.clear
                .aspectRatio(4.0 / 3.0, contentMode: .fit)
                .overlay {
                    RemoteImage(url: item.thumbnailUrl, maxDimPx: 512)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
                .clipped()
                .contentShape(Rectangle())
            if favorited {
                Image(systemName: "star.fill")
                    .font(.system(size: 10))
                    .foregroundStyle(Color.LanternGold)
                    .padding(3)
                    .frame(width: 22, height: 22)
                    .background(Circle().fill(Color.black.opacity(0.6)))
                    .padding(.top, Space.xs)
                    .padding(.trailing, Space.xs)
                    .accessibilityLabel("In My models")
            }
        }
    }

    @ViewBuilder private var downloadsRow: some View {
        if let downloads = item.downloads {
            HStack(spacing: 3) {
                Image(systemName: "arrow.down.circle")
                    .font(.system(size: 10))
                    .foregroundStyle(colors.onSurfaceVariant)
                Text("\(downloads)")
                    .styled(Typography.labelSmall)
                    .foregroundStyle(colors.onSurfaceVariant)
            }
        } else {
            // The blank line that keeps the card's height; Kotlin renders " " at 11.sp for the
            // same reason.
            Text(" ")
                .styled(Typography.labelSmall)
                .foregroundStyle(colors.onSurfaceVariant)
        }
    }
}

extension Array {
    /// Kotlin's `List.chunked(2)` — SwiftUI has no equivalent, and the feed's two-per-row grid is
    /// the only thing that needs it here.
    fileprivate func chunked(into size: Int) -> [[Element]] {
        stride(from: 0, to: count, by: size).map {
            Array(self[$0 ..< Swift.min($0 + size, count)])
        }
    }
}
