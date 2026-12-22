import SwiftUI
import SliceKit

//  `android/app/src/main/java/world/yemyat/slicepilot/ui/BrowseScreen.kt:298 ModelDetailHost` and
//  everything behind it: `ModelDetailScreen` (:584), `DescriptionCard` (:887),
//  `DownloadPickerDialog` (:941), `MakerworldSignInDialog` (:1110), `ElegooSignInDialog` (:1192),
//  `SignInDialog` (:1251), `AuthField` (:1463), `CommentsSection` (:1511), `CommentsMoreRow`
//  (:1613), `AllCommentsDialog` (:1650), `CommentRow` (:1730), `CommentAvatar` (:1896).
//
//  Kotlin's *host* owns one decision — spinner while the detail is being fetched, the page once it
//  arrives, nothing at all otherwise — and the port keeps that in `body` with everything else as
//  subviews, so the file's shape matches the Kotlin file's shape.

/// `ModelDetailHost` (:298) — the page a listing tap opens.
///
/// Kotlin's host signature is `(vm, browser, onModelDownloaded)`; the two AppViewModel hooks it
/// needs are closures here, because the rest of `AppViewModel` (cloud sign-in, model loading) is
/// ported per-screen and this screen must not have to wait for it:
///
/// * `onRequestLoadModel` is Kotlin's `vm.requestLoadModel(path)` — in the port that is
///   `HomeViewModel.selectModel(at:)`, which is what `RootView` passes.
/// * `nexprintSignedIn` / `onNexprintSignIn` are Kotlin's `vm.cloudLoggedIn` / `vm.nativeLogin`.
///   The cloud account lives in `cloud-auth` on Android and has no iOS counterpart yet, so the
///   default says so out loud instead of pretending a sign-in succeeded.
struct ModelDetailView: View {
    @ObservedObject var browser: ModelBrowser
    var onRequestLoadModel: (String) -> Void = { _ in }
    var nexprintSignedIn: Bool = false
    var nexprintGoogleAvailable: Bool = false
    var onNexprintSignIn: (String, String, @escaping (String?) -> Void) -> Void = { _, _, result in
        result(String(localized: "Elegoo cloud sign-in is not configured."))
    }
    var onNexprintSendEmailCode: ((String, @escaping (String?) -> Void) -> Void)? = nil
    var onNexprintSignInWithCode: ((String, String, @escaping (String?) -> Void) -> Void)? = nil
    var onNexprintGoogleSignIn: ((@escaping (String?) -> Void) -> Void)? = nil

    @Environment(\.appColorScheme) private var colors
    @State private var customizing = false
    @State private var showMakerWorldWebSignIn = false
    @State private var webSignInFromCaptcha = false
    @State private var resumeCustomizeAfterWebSignIn = false

    var body: some View {
        if browser.state.loadingDetail {
            ZStack {
                colors.background.ignoresSafeArea()
                ProgressView()
            }
        } else if let detail = browser.state.detail {
            ModelDetailScreen(
                detail: detail,
                downloadingFile: browser.state.downloadingFile,
                favoritingFile: browser.state.favoritingFile,
                favoritedKeys: Set(browser.favorites.map { $0.key }),
                fileKey: { browser.favoriteKey($0) },
                onFavorite: { file in browser.favoriteFile(detail, file: file) { _ in } },
                onUnfavorite: { key in browser.unfavoriteFile(key) },
                progress: browser.state.downloadProgress,
                error: browser.state.error,
                bambuSignedIn: browser.state.bambuSignedIn,
                bambuSigningIn: browser.state.bambuSigningIn,
                bambuNeedsCode: browser.state.bambuNeedsCode,
                bambuIsTfa: !browser.state.bambuPendingTfaKey.isEmpty,
                bambuNeedsWebChallenge: browser.state.bambuNeedsWebChallenge,
                onConsumeBambuWebChallenge: { browser.bambuConsumeWebChallenge() },
                bambuPendingEmail: browser.state.bambuPendingEmail,
                printablesSignedIn: browser.state.printablesSignedIn,
                printablesSigningIn: browser.state.printablesSigningIn,
                printablesEmail: browser.state.printablesEmail,
                nexprintSignedIn: nexprintSignedIn,
                onBack: { browser.closeDetail() },
                onDownload: { file in
                    browser.download(file) { path in
                        if let path {
                            onRequestLoadModel(path)
                            browser.closeDetail()
                        }
                    }
                },
                onBambuSignIn: { email, password, onDone in browser.bambuLogin(email, password: password, onDone: onDone) },
                onBambuGoogleSignIn: { onDone in startBambuGoogleSignIn(onDone: onDone) },
                onBambuWebSignIn: { forCustomize, fromCaptcha in
                    resumeCustomizeAfterWebSignIn = forCustomize
                    webSignInFromCaptcha = fromCaptcha
                    showMakerWorldWebSignIn = true
                },
                onCustomize: { customizing = true },
                onBambuVerify: { code, onDone in browser.bambuVerify(code, onDone: onDone) },
                onBambuUseAnotherAccount: { browser.bambuCancelVerification() },
                onPrintablesSignIn: { email, password, onDone in
                    browser.printablesLogin(email, password: password, onDone: onDone)
                },
                onPrintablesGoogleSignIn: browser.printablesOauthConfigured
                    ? { onDone in startPrintablesOAuthSignIn(service: "google", onDone: onDone) }
                    : nil,
                onPrintablesBrowserSignIn: browser.printablesOauthConfigured
                    ? { onDone in startPrintablesOAuthSignIn(service: nil, onDone: onDone) }
                    : nil,
                nexprintGoogleAvailable: nexprintGoogleAvailable,
                onNexprintSignIn: onNexprintSignIn,
                onNexprintSendEmailCode: onNexprintSendEmailCode,
                onNexprintSignInWithCode: onNexprintSignInWithCode,
                onNexprintGoogleSignIn: onNexprintGoogleSignIn,
                commentsLoading: browser.state.commentsLoading,
                commentsLoadingMore: browser.state.commentsLoadingMore,
                commentsExhausted: browser.state.commentsExhausted,
                commentsMoreError: browser.state.commentsMoreError,
                onLoadMoreComments: { browser.loadMoreComments() }
            )
            .id(detail.listing.key)
            .fullScreenCover(isPresented: $customizing) {
                if let pInfo = detail.parametric {
                    ParametricCustomizeView(
                        modelTitle: detail.listing.name,
                        coverImageUrl: detail.images.first ?? detail.listing.thumbnailUrl,
                        initialInfo: pInfo,
                        browser: browser,
                        onLoadModel: { path in
                            customizing = false
                            onRequestLoadModel(path)
                            browser.closeDetail()
                        },
                        onDismiss: { customizing = false }
                    )
                }
            }
            .fullScreenCover(isPresented: $showMakerWorldWebSignIn) {
                if let loginURL = URL(string: BambuSocialLogin.signInURL) {
                    MakerWorldWebViewScreen(
                        url: loginURL,
                        title: String(localized: "Sign in to MakerWorld"),
                        bannerHint: webSignInFromCaptcha
                            ? String(localized: "Bambu Lab requested a security check (CAPTCHA) — complete it and sign in below; your session is saved automatically.")
                            : String(localized: "Sign in to Bambu Lab with Google, Apple, or email — your session is saved automatically."),
                        signInMode: true,
                        customizer: browser.customizer,
                        onCookies: { browser.customizer.setWebCookies($0) },
                        onWebSession: { access, refresh, uid in
                            browser.setBambuWebSession(accessToken: access, refreshToken: refresh, uid: uid)
                            showMakerWorldWebSignIn = false
                            webSignInFromCaptcha = false
                            if resumeCustomizeAfterWebSignIn && detail.parametric != nil {
                                resumeCustomizeAfterWebSignIn = false
                                customizing = true
                            }
                        },
                        onDismiss: {
                            resumeCustomizeAfterWebSignIn = false
                            webSignInFromCaptcha = false
                            showMakerWorldWebSignIn = false
                        }
                    )
                }
            }
        }
    }

    /// Printables' browser/OAuth route (Android `printablesStartGoogleSignIn` /
    /// `printablesStartBrowserSignIn`): Prusa Account's `/login/google` (when `service == "google"`)
    /// or `/o/authorize/` (when `service == nil`) completes in `ASWebAuthenticationSession` and
    /// answers on the registered redirect scheme with a PKCE code.
    private func startPrintablesOAuthSignIn(service: String?, onDone: @escaping () -> Void) {
        let method = service ?? "browser"
        let url = (service == "google")
            ? browser.printablesGoogleSignInURL()
            : browser.printablesBrowserSignInURL()
        guard let url, let scheme = browser.printablesCallbackScheme else {
            browser.setPrintablesError(String(localized: "Browser sign-in for Printables isn't configured in this build."))
            return
        }
        Task { @MainActor in
            do {
                let callback = try await WebAuthSession.authenticate(url: url, callbackURLScheme: scheme)
                browser.printablesCompleteSignIn(callbackURL: callback, method: method, onDone: onDone)
            } catch WebAuthSessionError.cancelled {
                browser.setPrintablesError(nil)
            } catch {
                browser.setPrintablesError(error.localizedDescription)
            }
        }
    }

    private func startBambuGoogleSignIn(onDone: @escaping () -> Void) {
        browser.setBambuSigningIn(true, error: nil)
        Task { @MainActor in
            let server: BambuLoopbackServer
            do {
                server = try BambuLoopbackServer()
            } catch {
                browser.setBambuSigningIn(false, error: error.localizedDescription)
                return
            }
            defer { server.close() }

            guard let startURL = BambuSocialLogin.thirdPartySignInURL(loopbackBaseURL: server.baseURL) else {
                browser.setBambuSigningIn(false, error: String(localized: "Unable to build MakerWorld Google sign-in URL."))
                return
            }

            do {
                _ = try await WebAuthSession.authenticate(
                    url: startURL,
                    callbackURLScheme: BambuSocialLogin.appCallbackScheme
                )
                // Brief poll in case the 302 response completed just ahead of `capturedResult` write.
                var captured = server.latestResult()
                for _ in 0..<10 where captured == nil {
                    try? await Task.sleep(for: .milliseconds(50))
                    captured = server.latestResult()
                }
                guard let result = captured else {
                    browser.setBambuSigningIn(false, error: String(localized: "Google sign-in didn't return a ticket. Please try again."))
                    return
                }
                browser.bambuCompleteSocialCallback(result, onDone: onDone)
            } catch WebAuthSessionError.cancelled {
                browser.setBambuSigningIn(false, error: nil)
            } catch {
                browser.setBambuSigningIn(false, error: error.localizedDescription)
            }
        }
    }
}

// MARK: - ModelDetailScreen (BrowseScreen.kt:584)

/// The page itself: header, images, title and stats, description, comments, and the pinned
/// "Download & slice" bar.
///
/// Compose's `Scaffold(bottomBar = …)` keeps the action bar pinned above the home indicator while
/// the content scrolls under it; the port reproduces that with a `VStack` of scroll + bar rather
/// than a `.toolbar`, because the bar is a button row with a favourite toggle, not a nav bar.
private struct ModelDetailScreen: View {
    let detail: ModelDetail
    let downloadingFile: String?
    let favoritingFile: String?
    let favoritedKeys: Set<String>
    let fileKey: (ModelFile) -> String
    let onFavorite: (ModelFile) -> Void
    let onUnfavorite: (String) -> Void
    let progress: Int
    let error: String?
    let bambuSignedIn: Bool
    let bambuSigningIn: Bool
    let bambuNeedsCode: Bool
    let bambuIsTfa: Bool
    let bambuNeedsWebChallenge: Bool
    let onConsumeBambuWebChallenge: () -> Void
    let bambuPendingEmail: String
    let printablesSignedIn: Bool
    let printablesSigningIn: Bool
    let printablesEmail: String
    let nexprintSignedIn: Bool
    let onBack: () -> Void
    let onDownload: (ModelFile) -> Void
    let onBambuSignIn: (String, String, @escaping () -> Void) -> Void
    let onBambuGoogleSignIn: (@escaping () -> Void) -> Void
    let onBambuWebSignIn: (Bool, Bool) -> Void
    let onCustomize: () -> Void
    let onBambuVerify: (String, @escaping () -> Void) -> Void
    let onBambuUseAnotherAccount: () -> Void
    /// Prusa Account for Printables: a form (password grant) and, when configured, Google / browser OAuth.
    let onPrintablesSignIn: (String, String, @escaping () -> Void) -> Void
    let onPrintablesGoogleSignIn: ((@escaping () -> Void) -> Void)?
    let onPrintablesBrowserSignIn: ((@escaping () -> Void) -> Void)?
    let nexprintGoogleAvailable: Bool
    let onNexprintSignIn: (String, String, @escaping (String?) -> Void) -> Void
    let onNexprintSendEmailCode: ((String, @escaping (String?) -> Void) -> Void)?
    let onNexprintSignInWithCode: ((String, String, @escaping (String?) -> Void) -> Void)?
    let onNexprintGoogleSignIn: ((@escaping (String?) -> Void) -> Void)?
    let commentsLoading: Bool
    let commentsLoadingMore: Bool
    let commentsExhausted: Bool
    let commentsMoreError: String?
    let onLoadMoreComments: () -> Void

    /// "Download & slice" is one button, like Home's "Local model" pill, instead of a list of
    /// files: the files it offers live in a picker dialog, opened once the source's account
    /// requirement is met."
    @State private var pickingFile = false

    /// Which source's sign-in wall is open — Kotlin's `signingInFor`, keyed on the same
    /// `remember(listing.source, listing.id)` so switching models drops a stale dialog.
    @State private var signingInFor: ModelSource?
    @State private var pendingCustomize = false

    @Environment(\.appColorScheme) private var colors

    private var listing: ModelListing { detail.listing }
    private var downloading: Bool { downloadingFile != nil }

    /// `signedIn = when (listing.source) { MAKERWORLD -> bambuSignedIn; PRINTABLES ->
    /// printablesSignedIn; NEXPRINT -> nexprintSignedIn; else -> true }` — Printables joined the
    /// account-gated sources once its API stopped handing files to anonymous callers; Thingiverse is
    /// the one that still answers openly.
    private var signedIn: Bool {
        switch ModelSource.from(id: listing.source) {
        case .makerWorld: bambuSignedIn
        case .printables: printablesSignedIn
        case .nexprint: nexprintSignedIn
        case .thingiverse, .none: true
        }
    }

    var body: some View {
        NavigationStack {
            GeometryReader { proxy in
                let width = proxy.size.width
                let isTwoPane = AdaptiveLayout.useTwoPane(for: width)
                let widthClass = AdaptiveLayout.widthClass(for: width)
                let spec = AdaptiveLayout.feedSpec(for: width)

                Group {
                    if isTwoPane {
                        HStack(alignment: .top, spacing: Space.lg) {
                            if !detail.images.isEmpty {
                                ScrollView {
                                    imagesView(height: 360, useAspectRatio: true)
                                        .padding(.bottom, Space.md)
                                }
                                .frame(maxWidth: .infinity)
                            }
                            VStack(spacing: 0) {
                                ScrollView {
                                    detailInfoColumn
                                        .padding(.bottom, Space.md)
                                }
                                actionBar(constrainWidth: false)
                            }
                            .frame(maxWidth: .infinity)
                        }
                        .padding(.horizontal, spec.horizontalPadding)
                        .padding(.top, Space.md)
                        .frame(maxWidth: spec.maxContentWidth, maxHeight: .infinity)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                    } else {
                        VStack(spacing: 0) {
                            ScrollView {
                                VStack(alignment: .leading, spacing: 14) {
                                    imagesView(
                                        height: widthClass == .medium ? 340 : 260,
                                        useAspectRatio: false
                                    )
                                    detailInfoColumn
                                }
                                .padding(.horizontal, spec.horizontalPadding)
                                .padding(.top, Space.xs)
                                .padding(.bottom, Space.md)
                                .frame(maxWidth: AdaptiveLayout.mediumSingleColumnMaxWidth, alignment: .leading)
                                .frame(maxWidth: .infinity)
                            }
                            actionBar(constrainWidth: widthClass != .compact)
                        }
                    }
                }
                .background(colors.background)
            }
            .navigationTitle(listing.name)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button(action: onBack) {
                        Image(systemName: "chevron.left")
                    }
                    .accessibilityLabel("Back")
                }
            }
        }
        .onChange(of: bambuNeedsWebChallenge) { _, needed in
            guard needed else { return }
            let forCustomize = pendingCustomize
            signingInFor = nil
            pendingCustomize = false
            onConsumeBambuWebChallenge()
            onBambuWebSignIn(forCustomize, true)
        }
        .overlay {
            if pickingFile {
                DownloadPickerDialog(
                    files: detail.files,
                    downloadingFile: downloadingFile,
                    progress: progress,
                    favoritingFile: favoritingFile,
                    favoritedKeys: favoritedKeys,
                    fileKey: fileKey,
                    error: error,
                    onPick: onDownload,
                    onFavorite: onFavorite,
                    onUnfavorite: onUnfavorite,
                    onDismiss: { pickingFile = false }
                )
            } else if let source = signingInFor {
                // The account walls, chosen by source — Kotlin's `when (signingInFor)`, whose
                // `else -> Unit` branch is why this is an if-else and not a sheet for everything.
                Group {
                    switch source {
                    case .makerWorld:
                        MakerworldSignInDialog(
                            signingIn: bambuSigningIn,
                            needsCode: bambuNeedsCode,
                            isTfa: bambuIsTfa,
                            pendingEmail: bambuPendingEmail,
                            error: error,
                            onSignIn: { mail, pass in onBambuSignIn(mail, pass) { completePostSignIn() } },
                            onGoogleSignIn: { onBambuGoogleSignIn { completePostSignIn() } },
                            onWebSignIn: {
                                let forCustomize = pendingCustomize
                                signingInFor = nil
                                pendingCustomize = false
                                onBambuWebSignIn(forCustomize, false)
                            },
                            onVerify: { code in onBambuVerify(code) { completePostSignIn() } },
                            onUseAnotherAccount: onBambuUseAnotherAccount,
                            onDismiss: {
                                signingInFor = nil
                                pendingCustomize = false
                            }
                        )
                    case .nexprint:
                        ElegooSignInDialog(
                            googleAvailable: nexprintGoogleAvailable && onNexprintGoogleSignIn != nil,
                            onSignIn: onNexprintSignIn,
                            onSendEmailCode: onNexprintSendEmailCode,
                            onSignInWithCode: onNexprintSignInWithCode,
                            onGoogleSignIn: onNexprintGoogleSignIn,
                            onSignedIn: { openFilePicker() },
                            onDismiss: { signingInFor = nil }
                        )
                    case .printables:
                        PrintablesSignInDialog(
                            signingIn: printablesSigningIn,
                            savedEmail: printablesEmail,
                            error: error,
                            onSignIn: { mail, pass in onPrintablesSignIn(mail, pass) { completePostSignIn() } },
                            onGoogleSignIn: onPrintablesGoogleSignIn.map { start in
                                { start { completePostSignIn() } }
                            },
                            onBrowserSignIn: onPrintablesBrowserSignIn.map { start in
                                { start { completePostSignIn() } }
                            },
                            onDismiss: {
                                signingInFor = nil
                                pendingCustomize = false
                            }
                        )
                    case .thingiverse:
                        EmptyView()
                    }
                }
            }
        }
    }

    private func completePostSignIn() {
        signingInFor = nil
        if pendingCustomize {
            pendingCustomize = false
            onCustomize()
        } else {
            pickingFile = true
        }
    }

    /// `fun openFilePicker() { signingInFor = null; pickingFile = true }` — the callback every
    /// sign-in path gets so the picker the user originally asked for opens when the sign-in lands.
    private func openFilePicker() {
        signingInFor = nil
        pickingFile = true
    }

    private func startCustomizeFlow() {
        if signedIn {
            onCustomize()
        } else {
            pendingCustomize = true
            signingInFor = ModelSource.from(id: listing.source)
        }
    }

    /// `fun startDownloadFlow()` — "A download is already running and its progress lives in the
    /// picker"; otherwise an authenticated source opens the picker, an unauthenticated one shows
    /// its sign-in wall.
    private func startDownloadFlow() {
        if downloading {
            pickingFile = true
        } else if signedIn {
            pickingFile = true
        } else {
            signingInFor = ModelSource.from(id: listing.source)
        }
    }

    private var detailInfoColumn: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(listing.name)
                .styled(Typography.titleLarge)
                .foregroundStyle(.primary)
            statsRow
            if !detail.description.isEmpty {
                DescriptionCard(detail: detail)
            }
            if let total = detail.commentsTotal {
                CommentsSection(
                    detail: detail,
                    total: total,
                    loadingFirstPage: commentsLoading,
                    loadingMore: commentsLoadingMore,
                    exhausted: commentsExhausted,
                    moreError: commentsMoreError,
                    onLoadMore: onLoadMoreComments
                )
            }
        }
    }

    // MARK: Images (Kotlin's HorizontalPager + thumbnail strip)

    /// The paged hero images plus the 90-pt strip beneath them, with the current page ringed in
    /// BrandCyan. Uses 4:3 aspect ratio on wide two-pane layouts (matching Android `BrowseScreen.kt`)
    /// and a generous height on portrait tablets so photos never look squished.
    @ViewBuilder private func imagesView(height: CGFloat, useAspectRatio: Bool) -> some View {
        if !detail.images.isEmpty {
            VStack(alignment: .leading, spacing: 12) {
                TabView(selection: pageSelection) {
                    ForEach(Array(detail.images.enumerated()), id: \.offset) { index, url in
                        RemoteImage(url: url, maxDimPx: 1200)
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                            .clipped()
                            .tag(index)
                    }
                }
                .tabViewStyle(.page(indexDisplayMode: .never))
                .modifier(HeroImageSizingModifier(height: height, useAspectRatio: useAspectRatio))
                .clipShape(RoundedRectangle(cornerRadius: Radius.md, style: .circular))

                if detail.images.count > 1 {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(Array(detail.images.enumerated()), id: \.offset) { index, url in
                                RemoteImage(url: url, maxDimPx: 192)
                                    .frame(width: 90, height: 90)
                                    .clipped()
                                    .clipShape(RoundedRectangle(cornerRadius: 12, style: .circular))
                                    .overlay {
                                        if selectedPage == index {
                                            RoundedRectangle(cornerRadius: 12, style: .circular)
                                                .stroke(Color.BrandCyan, lineWidth: 2)
                                        }
                                    }
                                    .onTapGesture { selectedPage = index }
                            }
                        }
                    }
                }
            }
        }
    }

    @State private var selectedPage: Int = 0

    /// The `TabView` binding, clamped whenever a new model has fewer images than the last one —
    /// Kotlin's pager keeps its page the same way, and an unclamped index would render a blank page.
    private var pageSelection: Binding<Int> {
        Binding(
            get: { min(selectedPage, max(detail.images.count - 1, 0)) },
            set: { selectedPage = $0 }
        )
    }

    /// The "by …", downloads and likes row. Each piece renders only when the source reported it,
    /// and the row exists whenever any of them does.
    @ViewBuilder private var statsRow: some View {
        HStack(spacing: 16) {
            if let author = listing.author, !author.isEmpty {
                Text("by \(author)")
                    .styled(Typography.bodySmall)
                    .foregroundStyle(colors.onSurfaceVariant)
            }
            if let downloads = listing.downloads {
                stat(symbol: "arrow.down.circle", value: "\(downloads)", label: String(localized: "Downloads"))
            }
            if let likes = detail.likes {
                stat(symbol: "heart", value: "\(likes)", label: String(localized: "Likes"))
            }
            if let published = detail.published {
                Text("Published \(published)")
                    .styled(Typography.bodySmall)
                    .foregroundStyle(colors.onSurfaceVariant)
            }
        }
    }

    private func stat(symbol: String, value: String, label: String) -> some View {
        HStack(spacing: 4) {
            Image(systemName: symbol)
                .font(.system(size: 11))
                .foregroundStyle(colors.onSurfaceVariant)
                .accessibilityLabel(label)
            Text(value)
                .styled(Typography.bodySmall)
                .foregroundStyle(colors.onSurfaceVariant)
        }
    }

    // MARK: Action bar (Kotlin's Scaffold bottomBar)

    /// "Pinned action bar matching Print setup, so the primary CTA never covers the description."
    ///
    /// The star's rule is worth restating because it is not obvious: with exactly one file, the
    /// star *is* the save action; with several it opens the picker, because "which file" has to be
    /// answered before a copy can be kept.
    private func actionBar(constrainWidth: Bool) -> some View {
        let anyFavorited = detail.files.contains { favoritedKeys.contains(fileKey($0)) }
        return VStack(spacing: 0) {
            Divider()
            HStack(spacing: Space.sm) {
                Button {
                    if signedIn, detail.files.count == 1, !downloading, favoritingFile == nil {
                        let sole = detail.files[0]
                        if favoritedKeys.contains(fileKey(sole)) {
                            onUnfavorite(fileKey(sole))
                        } else {
                            onFavorite(sole)
                        }
                    } else {
                        startDownloadFlow()
                    }
                } label: {
                    Image(systemName: anyFavorited ? "star.fill" : "star")
                        .font(.system(size: 18))
                        .foregroundStyle(anyFavorited ? Color.LanternGold : colors.primary)
                        .frame(width: ButtonSize.Large, height: ButtonSize.Large)
                        .background(
                            RoundedRectangle(cornerRadius: Radius.md, style: .circular)
                                .fill(anyFavorited ? colors.primary.opacity(0.14) : colors.surfaceVariant.opacity(0.65))
                        )
                }
                .buttonStyle(.plain)
                .accessibilityLabel(anyFavorited ? "Saved in Files" : "Save to Files")

                if detail.parametric != nil {
                    BrandButton(
                        text: String(localized: "Customize"),
                        onClick: startCustomizeFlow,
                        role: .Tonal,
                        icon: "slider.horizontal.3",
                        height: ButtonSize.Large
                    )
                }

                // Compose's `icon = { CircularProgressIndicator(progress) } else { Icon(Download) }`
                // is the pair `BrandButton` models as `loading` + `icon`, so the port passes those
                // two rather than a custom icon slot.
                BrandButton(
                    text: downloading ? String(localized: "Downloading \(progress)%") : (detail.parametric != nil ? String(localized: "Download") : String(localized: "Download & slice")),
                    onClick: startDownloadFlow,
                    icon: downloading ? nil : "arrow.down.circle",
                    loading: downloading,
                    height: ButtonSize.Large,
                    fullWidth: true
                )
            }
            .padding(.horizontal, Space.lg)
            .padding(.vertical, Space.sm)
            .frame(maxWidth: constrainWidth ? AdaptiveLayout.mediumSingleColumnMaxWidth : .infinity)
            .frame(maxWidth: .infinity)
            .background(colors.surface)
        }
    }
}

private struct HeroImageSizingModifier: ViewModifier {
    let height: CGFloat
    let useAspectRatio: Bool

    func body(content: Content) -> some View {
        if useAspectRatio {
            content.aspectRatio(4.0 / 3.0, contentMode: .fit)
        } else {
            content.frame(height: height)
        }
    }
}

// MARK: - DescriptionCard (BrowseScreen.kt:887)

/// "The model's blurb, clamped to 6 lines until tapped… The toggle only appears when the text is
/// genuinely longer than the preview (400 characters or more than 6 lines), because Compose cannot
/// report 'this was truncated' once `maxLines` caps the layout… A one-line Printables summary
/// therefore stays a plain card with no dead control."
private struct DescriptionCard: View {
    let detail: ModelDetail

    /// Keyed on the model in Compose (`rememberSaveable(detail.listing.id)`), so opening a
    /// different model starts collapsed again; SwiftUI gets the same behaviour from the view's
    /// identity being rebuilt for the new detail.
    @State private var expanded = false

    @Environment(\.appColorScheme) private var colors

    static let collapsibleMinChars = 400
    static let collapsedDescriptionLines = 6

    var body: some View {
        BrandCard(contentPadding: Space.md) {
            VStack(alignment: .leading, spacing: 6) {
                Text(text)
                    .styled(Typography.bodyMedium)
                    .foregroundStyle(colors.onSurface)
                    .lineLimit(showFull ? nil : Self.collapsedDescriptionLines)
                    .truncationMode(.tail)
                if collapsible {
                    // Kotlin sets this inline (`fontSize = 12.sp, FontWeight.SemiBold`) rather than
                    // naming a Type.kt style, so the port repeats the numbers instead of picking
                    // the nearest `Typography` entry.
                    Text(expanded ? "Show less" : "Show more")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(colors.primary)
                }
            }
            .contentShape(Rectangle())
            .onTapGesture { if collapsible { withAnimation { expanded.toggle() } } }
        }
    }

    private var text: String { detail.description }

    /// "Character-based because sources pad descriptions with markup-derived newlines, so a short
    /// MakerWorld blurb can already be several lines without being long."
    private var collapsible: Bool {
        text.count > Self.collapsibleMinChars
            || text.newlineCount + 1 > Self.collapsedDescriptionLines
    }

    private var showFull: Bool { expanded || !collapsible }
}

extension String {
    fileprivate var newlineCount: Int {
        reduce(into: 0) { count, character in if character == "\n" { count += 1 } }
    }
}

// MARK: - DownloadPickerDialog (BrowseScreen.kt:941)

/// "The file picker behind 'Download & slice': the model's downloadable files, where tapping a
/// row starts the download that feeds the slicer. The star still keeps a permanent copy in
/// 'My models', so keeping and slicing stay separate choices."
private struct DownloadPickerDialog: View {
    let files: [ModelFile]
    let downloadingFile: String?
    let progress: Int
    let favoritingFile: String?
    let favoritedKeys: Set<String>
    let fileKey: (ModelFile) -> String
    let error: String?
    let onPick: (ModelFile) -> Void
    let onFavorite: (ModelFile) -> Void
    let onUnfavorite: (String) -> Void
    let onDismiss: () -> Void

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        GeometryReader { proxy in
            let maxListHeight = min(440, max(220, proxy.size.height * 0.56))
            ZStack {
                Color.black.opacity(0.45)
                    .ignoresSafeArea()
                    // "A download in flight owns the dialog until it lands (it closes the model page
                    // when the file is handed to the slicer)." The scrim carries that rule: tapping
                    // outside dismisses only while nothing is downloading.
                    .onTapGesture { if downloadingFile == nil { onDismiss() } }

                VStack(alignment: .leading, spacing: 0) {
                    header
                    Divider().overlay(Color.LanternGold.opacity(0.18))
                    if files.isEmpty {
                        Text("No downloadable STL/3MF files found for this model.")
                            .styled(Typography.bodySmall)
                            .foregroundStyle(colors.onSurfaceVariant)
                            .padding(.horizontal, Space.lg)
                            .padding(.vertical, Space.lg)
                    } else if files.count > 5 {
                        ScrollView {
                            fileRows
                        }
                        .frame(maxHeight: maxListHeight)
                    } else {
                        fileRows
                    }
                    if let error {
                        Text(error)
                            .styled(Typography.bodySmall)
                            .foregroundStyle(colors.error)
                            .padding(.horizontal, Space.lg)
                            .padding(.bottom, Space.md)
                    }
                }
                .background(colors.surface, in: RoundedRectangle(cornerRadius: Radius.lg, style: .circular))
                .overlay(
                    RoundedRectangle(cornerRadius: Radius.lg, style: .circular)
                        .strokeBorder(Color.LanternGold.opacity(0.24), lineWidth: 1)
                )
                .shadow(color: .black.opacity(0.22), radius: 24, y: 10)
                .frame(maxWidth: AdaptiveLayout.dialogMaxWidth)
                .padding(.horizontal, Space.lg)
                .padding(.vertical, Space.lg)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    private var fileRows: some View {
        VStack(spacing: 0) {
            ForEach(Array(files.enumerated()), id: \.offset) { idx, file in
                if idx > 0 {
                    Divider()
                        .overlay(colors.outline.opacity(0.16))
                        .padding(.horizontal, Space.lg)
                }
                row(file)
            }
        }
        .padding(.vertical, Space.xs)
    }

    private var header: some View {
        HStack(spacing: Space.sm) {
            Text("Download & slice")
                .font(.system(size: 18, weight: .bold))
                .foregroundStyle(colors.onSurface)
                .frame(maxWidth: .infinity, alignment: .leading)
            Button(action: onDismiss) {
                Image(systemName: "xmark")
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(colors.onSurfaceVariant)
                    .frame(width: 36, height: 36)
                    .background(colors.surfaceVariant.opacity(0.55), in: Circle())
                    .contentShape(Circle())
            }
            .buttonStyle(.plain)
            .disabled(downloadingFile != nil)
            .accessibilityLabel("Close")
        }
        .padding(.horizontal, Space.lg)
        .padding(.vertical, Space.md)
    }

    private func row(_ file: ModelFile) -> some View {
        let isDownloading = downloadingFile == file.name
        let favorited = favoritedKeys.contains(fileKey(file))
        return HStack(spacing: Space.sm) {
            VStack(alignment: .leading, spacing: 4) {
                Text(file.name)
                    .font(.system(size: 15, weight: .medium))
                    .foregroundStyle(colors.onSurface)
                    .lineLimit(2)
                Text(file.sizeBytes.map { "\(displayDecimal(Double($0) / 1024 / 1024, digits: 1)) MB" }
                    ?? String(localized: "Tap to slice"))
                    .styled(Typography.bodySmall)
                    .foregroundStyle(colors.onSurfaceVariant)
                if isDownloading {
                    ProgressView(value: Double(progress), total: 100)
                        .tint(Color.BrandCyan)
                        .padding(.top, 2)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            // The star: keep a permanent copy in "My models", distinct from downloading to slice
            // now. While a favourite request is in flight it becomes a spinner, and both actions
            // are disabled until it lands.
            Button {
                if favorited {
                    onUnfavorite(fileKey(file))
                } else {
                    onFavorite(file)
                }
            } label: {
                if favoritingFile == file.name {
                    ProgressView()
                        .controlSize(.small)
                        .frame(width: 40, height: 40)
                } else {
                    Image(systemName: favorited ? "star.fill" : "star")
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(favorited ? Color.LanternGold : colors.onSurfaceVariant)
                        .frame(width: 40, height: 40)
                        .background(
                            Circle().fill(favorited ? Color.LanternGold.opacity(0.14) : colors.surfaceVariant.opacity(0.5))
                        )
                        .contentShape(Circle())
                }
            }
            .buttonStyle(.plain)
            .disabled(downloadingFile != nil || favoritingFile != nil)
            .accessibilityLabel(favorited ? "Remove from My models" : "Keep in My models")

            Button {
                if downloadingFile == nil { onPick(file) }
            } label: {
                HStack(spacing: 6) {
                    if isDownloading {
                        ProgressView()
                            .controlSize(.small)
                            .tint(colors.onPrimary)
                        Text("\(progress)%")
                            .font(.system(size: 13, weight: .semibold).monospacedDigit())
                    } else {
                        Image(systemName: "arrow.down.circle.fill")
                            .font(.system(size: 16, weight: .semibold))
                        Text("Download")
                            .font(.system(size: 13, weight: .semibold))
                    }
                }
                .foregroundStyle(colors.onPrimary)
                .padding(.horizontal, 14)
                .frame(height: 40)
                .background(
                    (downloadingFile == nil || isDownloading) ? colors.primary : colors.onSurface.opacity(0.18),
                    in: Capsule()
                )
            }
            .buttonStyle(.plain)
            .disabled(downloadingFile != nil)
            .accessibilityLabel("Download \(file.name)")
        }
        .padding(.horizontal, Space.lg)
        .padding(.vertical, 12)
        .contentShape(Rectangle())
        .onTapGesture { if downloadingFile == nil { onPick(file) } }
    }
}

// MARK: - Sign-in (BrowseScreen.kt:1110, :1192, :1251, :1463)

/// MakerWorld's wall: the same `SignInDialog` shell, in two stages — credentials, then the
/// six-digit code Bambu Lab mails when the account has MFA on.
private struct MakerworldSignInDialog: View {
    let signingIn: Bool
    let needsCode: Bool
    let isTfa: Bool
    let pendingEmail: String
    let error: String?
    let onSignIn: (String, String) -> Void
    let onGoogleSignIn: () -> Void
    var onWebSignIn: (() -> Void)? = nil
    let onVerify: (String) -> Void
    let onUseAnotherAccount: () -> Void
    let onDismiss: () -> Void

    @State private var email = ""
    @State private var password = ""
    @State private var code = ""

    /// "A failure only after an attempt: the shared channel can still be holding an older one (a
    /// failed search), which used to greet the user as a red line on an untouched form."
    @State private var attempted = false

    static let bambuCodeDigits = 6

    var body: some View {
        SignInDialog(
            title: needsCode ? (isTfa ? String(localized: "Enter 2FA code") : String(localized: "Check your email")) : String(localized: "Sign in to MakerWorld"),
            symbol: needsCode ? (isTfa ? "lock.shield.fill" : "envelope.fill") : "person.fill",
            message: needsCode
                ? (isTfa ? String(localized: "Enter the 6-digit code from your authenticator app.") : codeMessage)
                : String(localized: "MakerWorld downloads need a free Bambu Lab account."),
            stage: needsCode ? .emailedCode : .credentials,
            emailLabel: String(localized: "Bambu Lab email"),
            email: email,
            onEmail: { email = $0 },
            password: password,
            onPassword: { password = $0 },
            busy: signingIn,
            // Kotlin's `error?.takeIf { attempted || needsCode }`.
            error: error.flatMap { attempted || needsCode ? $0 : nil },
            submitLabel: needsCode ? String(localized: "Verify code") : String(localized: "Sign in"),
            canSubmit: needsCode ? !code.isEmpty : !(email.isEmpty || password.isEmpty),
            onSubmit: {
                attempted = true
                if needsCode { onVerify(code) } else { onSignIn(email, password) }
            },
            onDismiss: onDismiss,
            code: code,
            onCode: { next in
                let digits = String(next.filter(\.isNumber).prefix(Self.bambuCodeDigits))
                code = digits
                // "The sixth digit is a complete answer, so it submits itself… a wrong code leaves
                // the field as it was and flips `signingIn` back to false, and an effect keyed on
                // that would resubmit the same wrong code forever." Hence: trigger from the edit,
                // guarded on `signingIn`, never from an effect on `code`.
                if digits.count == Self.bambuCodeDigits, !signingIn {
                    attempted = true
                    onVerify(digits)
                }
            },
            onBackToCredentials: needsCode ? onUseAnotherAccount : nil,
            onGoogleSignIn: needsCode ? nil : {
                attempted = true
                onGoogleSignIn()
            },
            onWebSignIn: needsCode ? nil : onWebSignIn
        )
    }

    /// `makerworldCodeMessage(pendingEmail)` — names the address the code went to when we know it.
    private var codeMessage: String {
        pendingEmail.isEmpty
            ? String(localized: "Bambu Lab has emailed a \(Self.bambuCodeDigits)-digit sign-in code to your account. Enter it below.")
            : String(localized: "Bambu Lab has emailed a \(Self.bambuCodeDigits)-digit sign-in code to \(pendingEmail). Enter it below.")
    }
}

/// Printables' wall (Android `PrintablesSignInDialog`): the credentials stage of `SignInDialog` with
/// nothing to switch to - the Prusa Account has no emailed-code sign-in, only a password or the
/// provider's own browser/Google page.
private struct PrintablesSignInDialog: View {
    let signingIn: Bool
    let savedEmail: String
    let error: String?
    let onSignIn: (String, String) -> Void
    let onGoogleSignIn: (() -> Void)?
    let onBrowserSignIn: (() -> Void)?
    let onDismiss: () -> Void

    @State private var email: String
    @State private var password = ""
    /// The shared error channel can still hold an older failure, so show it only after an attempt.
    @State private var attempted = false

    init(
        signingIn: Bool,
        savedEmail: String,
        error: String?,
        onSignIn: @escaping (String, String) -> Void,
        onGoogleSignIn: (() -> Void)?,
        onBrowserSignIn: (() -> Void)?,
        onDismiss: @escaping () -> Void
    ) {
        self.signingIn = signingIn
        self.savedEmail = savedEmail
        self.error = error
        self.onSignIn = onSignIn
        self.onGoogleSignIn = onGoogleSignIn
        self.onBrowserSignIn = onBrowserSignIn
        self.onDismiss = onDismiss
        _email = State(initialValue: savedEmail)
    }

    var body: some View {
        SignInDialog(
            title: String(localized: "Sign in to Printables"),
            symbol: "person.fill",
            message: String(localized: "Printables now asks for a Prusa Account before it hands out files - sign in once and downloads stop asking."),
            stage: .credentials,
            emailLabel: String(localized: "Prusa Account email"),
            email: email,
            onEmail: { email = $0 },
            password: password,
            onPassword: { password = $0 },
            busy: signingIn,
            error: attempted ? error : nil,
            submitLabel: String(localized: "Sign in"),
            canSubmit: !email.trimmingCharacters(in: .whitespaces).isEmpty && !password.isEmpty,
            onSubmit: {
                attempted = true
                onSignIn(email, password)
            },
            onDismiss: onDismiss,
            onGoogleSignIn: onGoogleSignIn.map { start in
                {
                    attempted = true
                    start()
                }
            },
            onWebSignIn: onBrowserSignIn.map { start in
                {
                    attempted = true
                    start()
                }
            },
            webSignInLabel: String(localized: "Sign in via browser")
        )
    }
}

/// Nexprint's wall: Elegoo cloud credentials, drawn through the same shell so the two account
/// walls are one size and shape instead of one per file.
private struct ElegooSignInDialog: View {
    let googleAvailable: Bool
    let onSignIn: (String, String, @escaping (String?) -> Void) -> Void
    let onSendEmailCode: ((String, @escaping (String?) -> Void) -> Void)?
    let onSignInWithCode: ((String, String, @escaping (String?) -> Void) -> Void)?
    let onGoogleSignIn: ((@escaping (String?) -> Void) -> Void)?
    let onSignedIn: () -> Void
    let onDismiss: () -> Void

    @State private var useEmailCode = false
    @State private var email = ""
    @State private var password = ""
    @State private var emailCode = ""
    @State private var codeSent = false
    @State private var sendingCode = false
    @State private var cooldownSec = 0
    @State private var cooldownTask: Task<Void, Never>?
    @State private var busy = false
    @State private var failure: String?

    @Environment(\.appColorScheme) private var colors

    private var canEmailCodeMode: Bool {
        onSendEmailCode != nil && onSignInWithCode != nil
    }

    private var validEmail: Bool {
        let e = email.trimmingCharacters(in: .whitespacesAndNewlines)
        return e.contains("@") && e.contains(".") && e.count >= 5
    }

    var body: some View {
        ZStack {
            colors.background.ignoresSafeArea()
            VStack(spacing: 0) {
                HStack(spacing: 10) {
                    Image(systemName: "person.fill")
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundStyle(colors.primary)
                        .frame(width: 34, height: 34)
                        .background(colors.primary.opacity(0.12), in: Circle())
                    Text("Sign in to Nexprint")
                        .styled(Typography.titleLarge)
                        .foregroundStyle(colors.onSurface)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    Button(action: onDismiss) {
                        Image(systemName: "xmark")
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundStyle(colors.onSurfaceVariant)
                            .frame(width: 34, height: 34)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Close")
                }
                .padding(.horizontal, Space.lg)
                .padding(.top, Space.md)
                .padding(.bottom, Space.sm)

                ScrollView {
                    VStack(alignment: .leading, spacing: Space.md) {
                        Text("Nexprint downloads need a free Elegoo account.")
                            .styled(Typography.bodySmall)
                            .foregroundStyle(colors.onSurfaceVariant)

                        if canEmailCodeMode {
                            SegmentedControl(
                                options: [String(localized: "Password"), String(localized: "Email code")],
                                selectedIndex: useEmailCode ? 1 : 0,
                                onSelect: { idx in
                                    useEmailCode = (idx == 1)
                                    failure = nil
                                }
                            )
                        }

                        VStack(alignment: .leading, spacing: Space.sm) {
                            TextField("Elegoo email", text: $email)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .keyboardType(.emailAddress)
                                .padding(.horizontal, 12)
                                .frame(height: 44)
                                .background(colors.surfaceVariant.opacity(0.5), in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular))

                            if useEmailCode {
                                HStack(spacing: 8) {
                                    TextField("6-digit code", text: $emailCode)
                                        .keyboardType(.numberPad)
                                        .padding(.horizontal, 12)
                                        .frame(height: 44)
                                        .background(colors.surfaceVariant.opacity(0.5), in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular))

                                    BrandButton(
                                        text: cooldownSec > 0 ? "\(cooldownSec)s" : (codeSent ? String(localized: "Resend") : String(localized: "Send code")),
                                        onClick: { sendCode() },
                                        role: .Secondary,
                                        enabled: validEmail && !sendingCode && cooldownSec == 0,
                                        loading: sendingCode,
                                        height: 44
                                    )
                                }
                                if codeSent {
                                    Text("We emailed a 6-digit verification code to \(email.trimmingCharacters(in: .whitespacesAndNewlines)).")
                                        .styled(Typography.bodySmall)
                                        .foregroundStyle(colors.onSurfaceVariant)
                                }
                            } else {
                                SecureField("Password", text: $password)
                                    .padding(.horizontal, 12)
                                    .frame(height: 44)
                                    .background(colors.surfaceVariant.opacity(0.5), in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
                            }
                        }

                        if let failure {
                            Text(failure)
                                .styled(Typography.bodySmall)
                                .foregroundStyle(colors.error)
                        }

                        BrandButton(
                            text: String(localized: "Sign in"),
                            onClick: { submit() },
                            role: .Primary,
                            enabled: !busy && (useEmailCode
                                ? (validEmail && emailCode.trimmingCharacters(in: .whitespaces).count >= 4)
                                : (!email.isEmpty && !password.isEmpty)),
                            loading: busy,
                            height: ButtonSize.Medium,
                            fullWidth: true
                        )

                        if googleAvailable, let onGoogleSignIn {
                            HStack(spacing: 10) {
                                Divider().overlay(Color.LanternGold.opacity(0.25))
                                Text("or")
                                    .font(.system(size: 12))
                                    .foregroundStyle(colors.onSurfaceVariant)
                                Divider().overlay(Color.LanternGold.opacity(0.25))
                            }
                            BrandButton(
                                text: String(localized: "Continue with Google"),
                                onClick: {
                                    guard !busy else { return }
                                    busy = true
                                    failure = nil
                                    onGoogleSignIn { message in
                                        busy = false
                                        if let message {
                                            if !message.isEmpty { failure = message }
                                        } else {
                                            onSignedIn()
                                        }
                                    }
                                },
                                role: .Secondary,
                                enabled: !busy,
                                icon: "globe",
                                height: ButtonSize.Medium,
                                fullWidth: true
                            )
                        }
                    }
                    .padding(.horizontal, Space.lg)
                    .padding(.vertical, Space.sm)
                }
            }
            .frame(maxWidth: 460)
        }
        .onDisappear { cooldownTask?.cancel() }
    }

    private func sendCode() {
        guard let onSendEmailCode, validEmail, !sendingCode, cooldownSec == 0 else { return }
        sendingCode = true
        failure = nil
        onSendEmailCode(email.trimmingCharacters(in: .whitespacesAndNewlines)) { err in
            sendingCode = false
            if let err {
                failure = err
            } else {
                codeSent = true
                cooldownSec = 60
                cooldownTask?.cancel()
                cooldownTask = Task { @MainActor in
                    while cooldownSec > 0 && !Task.isCancelled {
                        try? await Task.sleep(for: .seconds(1))
                        if !Task.isCancelled { cooldownSec -= 1 }
                    }
                }
            }
        }
    }

    private func submit() {
        guard !busy else { return }
        busy = true
        failure = nil
        let cleanEmail = email.trimmingCharacters(in: .whitespacesAndNewlines)
        if useEmailCode, let onSignInWithCode {
            onSignInWithCode(cleanEmail, emailCode.trimmingCharacters(in: .whitespacesAndNewlines)) { message in
                busy = false
                if let message { failure = message } else { onSignedIn() }
            }
        } else {
            onSignIn(cleanEmail, password) { message in
                busy = false
                if let message { failure = message } else { onSignedIn() }
            }
        }
    }
}

/// Which half of an account sign-in the shell is drawing (`SignInStage`, :1104).
private enum SignInStage {
    case credentials
    case emailedCode
}

/// The shared shell of the two account walls: source mark, title, close, the one line saying what
/// the source wants, the fields, the failure line, and the action.
///
/// Kotlin's note on its size is the reason this is one component: the dialog used to be a bare
/// wrap-content `Surface` clamped to the platform's narrow width, "so every field became a sliver"
/// — it now sizes itself to the window up to 460 pt, which on iOS is the same rule as
/// `.presentationCompactAdaptation` sheets capped by the readable width.
///
/// "Going full width also removes the notion of tapping 'outside' to close it — the window *is* the
/// screen… For this dialog that is the safer half of the trade: an errant tap used to be able to
/// throw away a password that had just been typed." The port keeps that: only ✕ and Back close it.
private struct SignInDialog: View {
    let title: String
    /// The header glyph: a person for credentials, an envelope for the emailed code.
    let symbol: String
    let message: String
    let stage: SignInStage
    let emailLabel: String
    let email: String
    let onEmail: (String) -> Void
    let password: String
    let onPassword: (String) -> Void
    let busy: Bool
    /// A failure from the source, drawn under the fields in the error colour.
    let error: String?
    let submitLabel: String
    let canSubmit: Bool
    let onSubmit: () -> Void
    let onDismiss: () -> Void
    var code: String = ""
    var onCode: (String) -> Void = { _ in }
    /// Offered in the code stage to return to the credentials form.
    var onBackToCredentials: (() -> Void)?
    /// Optional Google sign-in button rendered above email/password credentials (`BrowseScreen.kt:1877`).
    var onGoogleSignIn: (() -> Void)? = nil
    /// Optional in-app/browser sign-in action (MakerWorld WebView or Printables Prusa Account OAuth).
    var onWebSignIn: (() -> Void)? = nil
    var webSignInLabel: String = String(localized: "Sign in via MakerWorld browser")

    @State private var showPassword = false
    @Environment(\.appColorScheme) private var colors

    /// "One gate for every way the form can be submitted — the button, the keyboard's Done key,
    /// and the code field's auto-submit — so `canSubmit` cannot be bypassed by one of them."
    private var submit: () -> Void {
        { if !busy && canSubmit { onSubmit() } }
    }

    var body: some View {
        ZStack {
            Color.black.opacity(0.5).ignoresSafeArea()
            ScrollView {
                BrandCard(contentPadding: Space.lg) {
                    VStack(alignment: .leading, spacing: Space.md) {
                        HStack(spacing: Space.sm) {
                            // "The same gradient tile the wordmark and ConnectPrinterDialog use, so
                            // an account wall looks like it belongs to this app before it says
                            // whose account it is."
                            Image(systemName: symbol)
                                .font(.system(size: 16))
                                .foregroundStyle(.white)
                                .frame(width: 40, height: 40)
                                .background(Circle().fill(AnyShapeStyle(brandPrimaryGradient)))
                            Text(title)
                                .styled(Typography.titleLarge)
                                .foregroundStyle(colors.onSurface)
                                .frame(maxWidth: .infinity, alignment: .leading)
                            Button(action: onDismiss) {
                                Image(systemName: "xmark")
                                    .font(.system(size: 14))
                                    .foregroundStyle(colors.onSurface)
                                    .frame(width: 36, height: 36)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .disabled(busy)
                            .accessibilityLabel("Close")
                        }

                        Text(message)
                            .styled(Typography.bodyMedium)
                            .foregroundStyle(colors.onSurfaceVariant)

                        if stage == .credentials, (onGoogleSignIn != nil || onWebSignIn != nil) {
                            if let onGoogleSignIn {
                                GoogleSignInButton(
                                    title: String(localized: "Sign in with Google"),
                                    loading: busy,
                                    enabled: !busy,
                                    height: 48,
                                    action: onGoogleSignIn
                                )
                            }
                            if let onWebSignIn {
                                BrandButton(
                                    text: webSignInLabel,
                                    onClick: onWebSignIn,
                                    role: .Secondary,
                                    enabled: !busy,
                                    icon: "safari",
                                    height: ButtonSize.Small,
                                    fullWidth: true
                                )
                            }
                            GoogleOrDivider()
                        }

                        switch stage {
                        case .emailedCode:
                            AuthField(
                                value: code,
                                onValueChange: onCode,
                                label: String(localized: "Verification code"),
                                // "Digits only and capped at the real length: copying a code out of
                                // a mail app usually drags a space or a line break with it" — the
                                // cap itself lives in MakerworldSignInDialog.onCode, which also
                                // owns the auto-submit.
                                numeric: true,
                                onSubmit: submit,
                                large: true
                            )
                        case .credentials:
                            AuthField(value: email, onValueChange: onEmail, label: emailLabel,
                                      numeric: false, onSubmit: submit)
                            AuthField(
                                value: password,
                                onValueChange: onPassword,
                                label: String(localized: "Password"),
                                numeric: false,
                                onSubmit: submit,
                                secure: !showPassword,
                                trailing: AnyView(
                                    Button {
                                        showPassword.toggle()
                                    } label: {
                                        Image(systemName: showPassword ? "eye.slash" : "eye")
                                            .font(.system(size: 14))
                                            .foregroundStyle(colors.onSurface)
                                            .frame(width: 32, height: 32)
                                            .contentShape(Rectangle())
                                    }
                                    .buttonStyle(.plain)
                                    .accessibilityLabel(showPassword ? "Hide password" : "Show password")
                                )
                            )
                        }

                        if let error {
                            Text(error)
                                .styled(Typography.bodySmall)
                                .foregroundStyle(colors.error)
                        }

                        BrandButton(
                            text: submitLabel,
                            onClick: submit,
                            role: .Primary,
                            enabled: !busy && canSubmit,
                            loading: busy,
                            height: ButtonSize.Medium,
                            fullWidth: true
                        )

                        if let back = onBackToCredentials {
                            Button(action: back) {
                                Text("Use a different account")
                                    .styled(Typography.labelLarge)
                                    .foregroundStyle(colors.onSurfaceVariant)
                                    .frame(maxWidth: .infinity)
                            }
                            .buttonStyle(.plain)
                            .disabled(busy)
                        }
                    }
                }
                .frame(maxWidth: 460)
                .padding(.horizontal, Space.lg)
                .padding(.vertical, Space.md)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }
}

/// `AuthField` (:1463) — "One labelled input at the size every other field in the app uses — the
/// app's 14 dp corner, the same width as the search field — with the keyboard's action wired to
/// the dialog's own action. The fields this replaces declared no `keyboardActions` at all, so the
/// keyboard's 'next' and 'done' keys did nothing and the only way forward was to find the button."
private struct AuthField: View {
    let value: String
    let onValueChange: (String) -> Void
    let label: String
    let numeric: Bool
    let onSubmit: () -> Void
    var secure = false
    var large = false

    /// `AuthField.trailingIcon` — Kotlin's optional composable slot (`(@Composable () -> Unit)? =
    /// null`). SwiftUI's non-generic properties cannot carry a `@ViewBuilder` closure, so the port
    /// erases the slot to `AnyView?`: `nil` means the same "no trailing icon" as Kotlin's default.
    var trailing: AnyView? = nil

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        HStack(spacing: Space.sm) {
            if secure {
                SecureField(label, text: binding)
            } else if large {
                // The code field's size is its own (Kotlin: 20pt semibold, 8pt tracking, centred)
                // rather than the shared field style, because it is the one field meant to be read
                // at a glance.
                TextField(label, text: binding)
                    .font(.system(size: 20, weight: .semibold))
                    .tracking(8)
                    .multilineTextAlignment(.center)
            } else {
                TextField(label, text: binding)
                    .font(Typography.bodyMedium.font)
            }
            // Kotlin's `trailingIcon` slot: the password field's eye, and nothing anywhere else.
            if let trailing {
                trailing
            }
        }
        .textFieldStyle(.plain)
        .submitLabel(.done)
        .onSubmit(onSubmit)
        .padding(.horizontal, Space.md)
        .frame(height: 44)
        .background(
            colors.surfaceVariant.opacity(0.5),
            in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
        )
    }

    /// The field's value route. SwiftUI needs a two-way binding, and Kotlin's
    /// `value`/`onValueChange` pair is exactly that pair.
    private var binding: Binding<String> {
        Binding(get: { value }, set: { onValueChange($0) })
    }
}

// MARK: - Comments (BrowseScreen.kt:1511, :1613, :1650, :1730, :1896)

/// "Community comments of a model. A source that cannot report them leaves
/// `ModelDetail.commentsTotal` null, so the section is not rendered at all; an empty list renders
/// 'No comments yet' instead — while a fetch is in flight it shows [WavyDots] instead of either,
/// so a model is never called empty mid-load."
///
/// "The header never shows a count: sources count differently (some include replies, some keep
/// deleted comments, some serve fewer than they advertise), so no single number is honest
/// everywhere. The list itself is the truth. 'Show more' opens [AllCommentsDialog] rather than
/// expanding the card inline."
private struct CommentsSection: View {
    let detail: ModelDetail
    /// `detail.commentsTotal`, passed in so the caller's null-check stays visible at the call site.
    let total: Int
    let loadingFirstPage: Bool
    let loadingMore: Bool
    /// The source has served every comment it has; no "Load more" is offered.
    let exhausted: Bool
    let moreError: String?
    let onLoadMore: () -> Void

    @State private var showAll = false
    @Environment(\.appColorScheme) private var colors

    /// Comments previewed in the card before the "Show more" action.
    static let collapsedCount = 3

    var body: some View {
        let all = detail.comments
        // "Another page the source can still serve: while the site counts more than we hold, and
        // until a fetch proves it has nothing left." Replies count, because the site counts them.
        let hasMore = !exhausted
            && (all.count + all.reduce(0) { $0 + $1.replies.count }) < max(total, all.count)
        let fetching = loadingFirstPage || loadingMore

        VStack(alignment: .leading, spacing: 6) {
            BrandSectionLabel(text: String(localized: "Comments"))
            if all.isEmpty {
                if fetching {
                    // "The text is on its way — dots, never a premature 'No comments yet.'".
                    BrandCard(contentPadding: 14) {
                        HStack(spacing: 10) {
                            WavyDots()
                            Text("Loading comments…")
                                .styled(Typography.bodySmall)
                                .foregroundStyle(colors.onSurfaceVariant)
                        }
                    }
                } else if total > 0, moreError != nil {
                    // "The site counts comments we could not fetch — that is a failure, not an
                    // empty thread, and tapping asks for the first page again."
                    BrandCard(contentPadding: 14) {
                        Button(action: onLoadMore) {
                            Text("Couldn't load comments — tap to retry")
                                .styled(Typography.bodySmall)
                                .foregroundStyle(colors.error)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                    }
                } else {
                    BrandCard(contentPadding: 14) {
                        Text("No comments yet.")
                            .styled(Typography.bodySmall)
                            .foregroundStyle(colors.onSurfaceVariant)
                    }
                }
            } else {
                BrandCard(contentPadding: 16) {
                    VStack(alignment: .leading, spacing: 14) {
                        ForEach(Array(all.prefix(Self.collapsedCount))) { comment in
                            CommentRow(comment: comment)
                        }
                        if all.count > Self.collapsedCount {
                            Button {
                                showAll = true
                            } label: {
                                Text("Show more")
                                    .styled(Typography.labelLarge)
                                    .foregroundStyle(colors.primary)
                                    .padding(.vertical, 6)
                                    .padding(.trailing, 12)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                        } else if hasMore {
                            // "Nothing hidden on the card, but the source still has more: offer the
                            // next page right here — a dialog of the same comments would be empty."
                            CommentsMoreRow(
                                loadingMore: loadingMore,
                                moreError: moreError,
                                onLoadMore: onLoadMore
                            )
                        }
                    }
                }
            }
        }
        .fullScreenCover(isPresented: $showAll) {
            AllCommentsDialog(
                detail: detail,
                hasMore: hasMore,
                loadingMore: loadingMore,
                moreError: moreError,
                onLoadMore: onLoadMore,
                onDismiss: { showAll = false }
            )
        }
    }
}

/// The next-page offer — dots while fetching, a button otherwise, plus the failure line.
private struct CommentsMoreRow: View {
    let loadingMore: Bool
    let moreError: String?
    let onLoadMore: () -> Void

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            if loadingMore {
                HStack(spacing: 10) {
                    WavyDots()
                    Text("Loading more comments…")
                        .styled(Typography.bodySmall)
                        .foregroundStyle(colors.onSurfaceVariant)
                }
            } else {
                Button(action: onLoadMore) {
                    Text("Load more comments")
                        .styled(Typography.labelLarge)
                        .foregroundStyle(colors.primary)
                }
                .buttonStyle(.plain)
            }
            if let moreError {
                Text("Couldn't load more comments: \(moreError)")
                    .styled(Typography.bodySmall)
                    .foregroundStyle(colors.error)
            }
        }
    }
}

/// "Every fetched comment of the model on a full screen — the card's 'Show more' opens this instead
/// of expanding in place, so long threads read page by page like the sites themselves. Its foot
/// offers the next page while the source has one."
private struct AllCommentsDialog: View {
    let detail: ModelDetail
    let hasMore: Bool
    let loadingMore: Bool
    let moreError: String?
    let onLoadMore: () -> Void
    let onDismiss: () -> Void

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        ZStack {
            colors.background.ignoresSafeArea()
            VStack(spacing: 0) {
                HStack(spacing: 4) {
                    Button(action: onDismiss) {
                        Image(systemName: "chevron.left").font(.system(size: 14))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Close")
                    Text("Comments")
                        .styled(Typography.titleLarge)
                        .foregroundStyle(.primary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    // Kotlin balances the back button with a 48-pt spacer so the title stays
                    // optically centred; the port keeps that instead of an empty trailing item.
                    Color.clear.frame(width: 48, height: 1)
                }
                .padding(.horizontal, 4)

                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        ForEach(detail.comments) { comment in
                            CommentRow(comment: comment)
                        }
                        // "The thread's end: the next page, or silence when everything is here."
                        if hasMore {
                            CommentsMoreRow(
                                loadingMore: loadingMore,
                                moreError: moreError,
                                onLoadMore: onLoadMore
                            )
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 12)
                    .frame(maxWidth: AdaptiveLayout.mediumSingleColumnMaxWidth, alignment: .leading)
                    .frame(maxWidth: .infinity)
                }
            }
        }
    }
}

private struct CommentPhotoViewerPayload: Identifiable {
    let id = UUID()
    let photos: [String]
    let start: Int
}

private struct CommentPhotoViewerModal: View {
    let payload: CommentPhotoViewerPayload
    let onClose: () -> Void
    @State private var currentPage: Int

    init(payload: CommentPhotoViewerPayload, onClose: @escaping () -> Void) {
        self.payload = payload
        self.onClose = onClose
        self._currentPage = State(initialValue: payload.start)
    }

    var body: some View {
        ZStack(alignment: .top) {
            Color.black.ignoresSafeArea()
            TabView(selection: $currentPage) {
                ForEach(Array(payload.photos.enumerated()), id: \.offset) { index, url in
                    RemoteImage(url: url, contentMode: .fit, maxDimPx: 1600)
                        .onTapGesture { onClose() }
                        .tag(index)
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))

            HStack {
                Color.clear.frame(width: 40, height: 40)
                Spacer()
                if payload.photos.count > 1 {
                    Text("\(currentPage + 1)/\(payload.photos.count)")
                        .font(.system(size: 13, weight: .semibold).monospacedDigit())
                        .foregroundStyle(.white)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 6)
                        .background(.black.opacity(0.5), in: Capsule())
                }
                Spacer()
                Button(action: onClose) {
                    Image(systemName: "xmark")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(.white)
                        .frame(width: 40, height: 40)
                        .background(.white.opacity(0.16), in: Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Close")
            }
            .padding(.horizontal, 16)
            .padding(.top, 16)
        }
    }
}

/// "One top-level comment, with its replies listed indented below the body."
private struct CommentRow: View {
    let comment: ModelComment

    @State private var viewer: CommentPhotoViewerPayload?

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 8) {
                CommentAvatar(name: comment.author, url: comment.avatarUrl)
                Text(comment.author)
                    .styled(Typography.bodySmall)
                    .foregroundStyle(colors.onSurface)
                    .lineLimit(1)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if let createdAt = comment.createdAt {
                    // The source sends a full ISO timestamp; a comment row only ever shows the date.
                    Text(String(createdAt.prefix(10)))
                        .styled(Typography.labelSmall)
                        .foregroundStyle(colors.onSurfaceVariant)
                }
            }
            Text(comment.text)
                .styled(Typography.bodyMedium)
                .foregroundStyle(colors.onSurface)
                .padding(.leading, 36)
                .padding(.top, 3)

            // "Photos the reviewer attached. Matrix shows three thumbs plus a '+N' tile, and a
            // Nexprint print review is often unreadable without them (some are photos only)."
            if !comment.images.isEmpty {
                HStack(spacing: 6) {
                    ForEach(Array(comment.images.prefix(3)), id: \.self) { url in
                        RemoteImage(url: url, maxDimPx: 192)
                            .frame(width: 56, height: 56)
                            .clipped()
                            .clipShape(RoundedRectangle(cornerRadius: SpiritedShapes.small, style: .circular))
                            .onTapGesture {
                                viewer = CommentPhotoViewerPayload(
                                    photos: comment.images,
                                    start: comment.images.firstIndex(of: url) ?? 0
                                )
                            }
                    }
                    if comment.images.count > 3 {
                        Button {
                            viewer = CommentPhotoViewerPayload(photos: comment.images, start: 3)
                        } label: {
                            Text("+\(comment.images.count - 3)")
                                .font(.system(size: 11))
                                .foregroundStyle(colors.onSurfaceVariant)
                                .frame(width: 56, height: 56)
                                .background(
                                    RoundedRectangle(cornerRadius: SpiritedShapes.small, style: .circular)
                                        .fill(colors.surfaceVariant)
                                )
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.leading, 36)
                .padding(.top, 8)
            }

            // "The vote and answer counts Matrix prints under the body ('👍 0  💬 1')."
            if comment.likeCount != nil || comment.replyCount != nil {
                HStack(spacing: 12) {
                    if let likeCount = comment.likeCount {
                        Text("👍 \(likeCount)")
                            .font(.system(size: 11))
                            .foregroundStyle(colors.onSurfaceVariant)
                    }
                    if let replyCount = comment.replyCount {
                        Text("💬 \(replyCount)")
                            .font(.system(size: 11))
                            .foregroundStyle(colors.onSurfaceVariant)
                    }
                }
                .padding(.leading, 36)
                .padding(.top, 6)
            }

            // "Replies are counted here and listed below, exactly like the site's thread page."
            ForEach(comment.replies) { reply in
                HStack(alignment: .top, spacing: 6) {
                    Text("↳")
                        .font(.system(size: 12))
                        .foregroundStyle(colors.onSurfaceVariant)
                    Text(reply.author)
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(colors.onSurfaceVariant)
                    Text(reply.text)
                        .styled(Typography.bodySmall)
                        .foregroundStyle(colors.onSurface)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(.leading, 36)
                .padding(.top, 6)
            }
        }
        .fullScreenCover(item: $viewer) { payload in
            CommentPhotoViewerModal(payload: payload) {
                viewer = nil
            }
        }
    }
}

/// "Round avatar, falling back to the author's initial when the site has no image."
private struct CommentAvatar: View {
    let name: String
    let url: String?
    var size: CGFloat = 28

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        Group {
            if let url {
                RemoteImage(url: url, maxDimPx: 96)
            } else {
                Text(String((name.trimmingCharacters(in: .whitespaces).first.map(String.init) ?? "?").uppercased()))
                    .font(.system(size: 12, weight: .bold))
                    .foregroundStyle(colors.onSurfaceVariant)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .background(Circle().fill(colors.surfaceVariant))
            }
        }
        .frame(width: size, height: size)
        .clipShape(Circle())
    }
}
