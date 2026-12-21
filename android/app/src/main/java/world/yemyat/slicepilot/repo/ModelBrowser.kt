package world.yemyat.slicepilot.repo

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import world.yemyat.slicepilot.tracking.EventNotifier
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R

/** A model as returned by a repository search. */
data class ModelListing(
    val source: String,
    val id: String,
    val name: String,
    val author: String?,
    val thumbnailUrl: String?,
    val downloads: Int?,
    /** True when the listing advertises parametric customization (MakerWorld MakerLab). */
    val customizable: Boolean = false,
)

/** A downloadable file (STL / 3MF / ZIP) belonging to a listing. */
data class ModelFile(
    val name: String,
    val url: String,
    val sizeBytes: Long?,
)

/**
 * A MakerWorld parametric (MakerLab) model: the downloadable 3MF is only the
 * default variant; customizations (engraved text, dimensions, fonts) are
 * rendered server-side by MakerWorld from the model's OpenSCAD or Fusion source.
 */
data class ParametricInfo(
    val designId: String,
    val unikey: String,
    val modelType: String, // "scad" | "f3d"
    val modelName: String,
    val modelUrl: String,
    val customizerUrl: String,
    val mobileUrl: String = "",
    /** Designer opted into MakerWorld's protected source (not publicly downloadable). */
    val isProtected: Boolean = false,
    val dirName: String = "",
    val modelFileName: String = "",
    /** Raw `fusionF3D.parameters` JSON string for Fusion `.f3d` models. */
    val fusionParameters: String = "",
    /** Optional `fusionF3D.fusionId` identifier for Fusion `.f3d` models. */
    val fusionId: String = "",
    /** Every customizable source file the design ships; the first entry matches the fields above. */
    val sourceFiles: List<SourceFile> = emptyList(),
) {
    /** Points this info at one specific [SourceFile] (used for multi-file parametric designs). */
    fun forFile(file: SourceFile): ParametricInfo {
        val modeSuffix =
            when {
                file.modelType == "f3d" -> "&isFusion=true"
                file.isProtected -> "&protected=true"
                else -> ""
            }
        return copy(
            unikey = file.unikey,
            modelType = file.modelType,
            modelName = file.modelName,
            modelUrl = file.modelUrl,
            isProtected = file.isProtected,
            dirName = file.dirName,
            modelFileName = file.modelFileName,
            fusionParameters = file.fusionParameters,
            fusionId = file.fusionId,
            customizerUrl =
                "https://makerworld.com/en/makerlab/parametricModelMaker?designId=$designId" +
                    "&modelName=" + URLEncoder.encode(file.modelName, "UTF-8") +
                    if (file.modelType == "f3d") {
                        "&unikey=${file.unikey}&isFusion=true"
                    } else if (file.isProtected) {
                        "&protected=true"
                    } else {
                        "&unikey=${file.unikey}"
                    },
            mobileUrl =
                "https://makerworld.com/en/makerlab-app/parametricModelMaker/edit?designId=$designId" +
                    "&unikey=${file.unikey}&local=en&source=model_page$modeSuffix",
        )
    }
}

/** One customizable source file (`.scad` or `.f3d`) inside a MakerWorld parametric design. */
data class SourceFile(
    val modelName: String,
    val modelFileName: String,
    val unikey: String,
    val modelType: String,
    val modelUrl: String = "",
    val isProtected: Boolean = false,
    val dirName: String = "",
    val fusionParameters: String = "",
    val fusionId: String = "",
)

/** One community comment on a model, as reported by the source site. */
data class ModelComment(
    val id: String,
    val author: String,
    val avatarUrl: String?,
    /** Source timestamp, e.g. "2023-10-18T12:59:39.766071+00:00". */
    val createdAt: String?,
    val text: String,
    /** Comments answering this one; empty on a reply itself. */
    val replies: List<ModelComment> = emptyList(),
    /** Photos the reviewer attached. Matrix renders them as a thumb strip with a "+N" tile,
     * and some Nexprint reviews are photos only. */
    val images: List<String> = emptyList(),
    /** Upvotes on this comment — Matrix prints "👍 0" under the body. */
    val likeCount: Int? = null,
    /** Answers it has — Matrix prints "💬 1". */
    val replyCount: Int? = null,
)

/**
 * One comments request's worth of rows, plus the comment count the source itself stated
 * when its response carries one. A live count from the comment list beats a counter cached
 * on the model: those keep counting deleted comments (Nexprint's `staticsModelCommentCount`
 * reported 6 on a model whose comment service returns 4).
 */
data class CommentPage(
    val rows: List<Pair<ModelComment, String?>> = emptyList(),
    /** What the source says it has, when its response says. */
    val total: Int? = null,
    /** Where the source's own numbering continues after this page, when rows carry more
     * comments than the source counts per row (Printables nests every reply inside its
     * root comment's row). Paged fetches use it instead of the cached row count. */
    val nextOffset: Int? = null,
)

/** Full detail of a model, shown when a search result is tapped. */
data class ModelDetail(
    val listing: ModelListing,
    val description: String,
    val images: List<String>,
    val likes: Int?,
    val published: String?,
    val files: List<ModelFile>,
    /**
     * Comments already fetched for this model. Sources that cannot report them yet
     * leave both defaults, so the UI can tell "none" (emptyList) from "unavailable" (null).
     */
    val comments: List<ModelComment> = emptyList(),
    /** Total on the site, which can be far larger than [comments]. */
    val commentsTotal: Int? = null,
    /** Present on MakerWorld parametric (MakerLab) models that can be customized before slicing. */
    val parametric: ParametricInfo? = null,
)

/** Per-source search results shown as one section in the combined results list. */
data class SourceSection(
    val source: ModelSource,
    val loading: Boolean = false,
    val results: List<ModelListing> = emptyList(),
    /** Last fetched page (page 1 is loaded by search/loadHome). */
    val page: Int = 1,
    /** More pages may exist: the list grid auto-fetches them while scrolling. */
    val hasMore: Boolean = false,
    val loadingMore: Boolean = false,
)

data class BrowseState(
    val query: String = "",
    /** Recent searches (newest first, up to [SearchHistory.MAX_ENTRIES]), persisted in prefs. */
    val searchHistory: List<String> = emptyList(),
    /** Sections always in the fixed display order of [ModelSource]. */
    val sections: List<SourceSection> = emptyList(),
    /** True while the sections show each site's popular models (empty search bar). */
    val isHomeFeed: Boolean = false,
    val hasSearched: Boolean = false,
    val error: String? = null,
    val detail: ModelDetail? = null,
    val loadingDetail: Boolean = false,
    val downloadingFile: String? = null,
    /** File name whose star ("keep in My models") action is downloading. */
    val favoritingFile: String? = null,
    val downloadProgress: Int = 0,
    /** True while the first page of comments is being fetched for the open model. */
    val commentsLoading: Boolean = false,
    /** True while the next page of comments is being fetched. */
    val commentsLoadingMore: Boolean = false,
    /** The open model's comment source served its last page and has nothing more to
     * give, even though `commentsTotal` counts higher (deleted votes stay in site
     * counts, MakerWorld's pool ends below its header number). "Load more" is gone then. */
    val commentsExhausted: Boolean = false,
    /** Set when a comments page fails to load, so the section can offer a retry. */
    val commentsMoreError: String? = null,
    val bambuSignedIn: Boolean = false,
    val bambuSigningIn: Boolean = false,
    val bambuNeedsCode: Boolean = false,
    val bambuPendingEmail: String = "",
    val bambuPendingTfaKey: String = "",
    /** True when Bambu's login API asked for a CAPTCHA / web security check; UI hands off to the interactive WebView. */
    val bambuNeedsWebChallenge: Boolean = false,
    /**
     * Printables' account, in the same shape as the four fields above: the source is asked for its
     * credential when a download needs it, and the answer is a token rather than a session (repo/
     * PrintablesApi now refuses an anonymous `getDownloadLink`, so the bearer is what a file costs).
     */
    val printablesSignedIn: Boolean = false,
    val printablesSigningIn: Boolean = false,
    /** The Prusa Account last used, offered back by the form. The password is never kept. */
    val printablesEmail: String = "",
)

/** Declaration order is the fixed section display order. */
enum class ModelSource(
    val id: String,
    val label: String,
) {
    MAKERWORLD("makerworld", "MakerWorld"),
    PRINTABLES("printables", "Printables"),
    THINGIVERSE("thingiverse", "Thingiverse"),
    NEXPRINT("nexprint", "Nexprint"),
    ;

    companion object {
        fun from(id: String): ModelSource = entries.firstOrNull { it.id == id } ?: PRINTABLES
    }
}

/**
 * Searches model repositories (Printables, Thingiverse) through their web APIs
 * and downloads STL/3MF files into the app cache, feeding the existing
 * "open model" pipeline.
 */
class ModelBrowser(
    private val prefs: SharedPreferences,
    private val cacheDir: File,
    private val cloudTokenProvider: () -> String? = { null },
    val favorites: FavoritesStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow(BrowseState())
    val state: StateFlow<BrowseState> = _state.asStateFlow()

    /** MakerWorld parametric-model customization (see [MakerworldCustomizer]). */
    val customizer = MakerworldCustomizer(prefs, cacheDir)

    // Results cache keyed by "source|query", so re-visiting a tab is instant.
    private val resultsCache = HashMap<String, List<ModelListing>>()

    // Comment rows fetched per "source|id" (each with its parent id), so the next page
    // can be appended and the threads rebuilt. See loadComments / loadMoreComments.
    private val commentsCache = HashMap<String, MutableList<Pair<ModelComment, String?>>>()

    // The source's next-page offset per "source|id", where its rows hold more comments
    // than the source's own paging counts (see CommentPage.nextOffset); cached row size
    // would overshoot there.
    private val commentsOffsets = HashMap<String, Int>()

    // "source|id" whose thread is finished: every page the source can serve has arrived,
    // even where that is fewer rows than `commentsTotal` — sites keep deleted comments in
    // their counts, and MakerWorld's comment pool ends below its header number. A fetch
    // that adds nothing marks the thread complete, so "Load more" disappears instead of
    // offering pages that add nothing.
    private val commentThreadsComplete = HashSet<String>()

    // "source|id" whose first comments page is in flight, so a tab switch can't
    // start the same request twice.
    private var commentsFetching: String? = null

    // Comment rows asked for per Printables request — Load-more advances its thread list
    // 10 roots at a time. The other sources fetch at their own size (see commentFetcher).
    private val commentsPageSize = 10
    private var searchGeneration = 0
    private var detailGeneration = 0
    private var homeLoaded = false

    // Active loopback HTTP server waiting for a Bambu third-party OAuth callback from Custom Tabs.
    private var bambuLoopbackServer: BambuLoopbackServer? = null

    /** Cache key for each source's popular-models (home feed) list. */
    private fun homeKey(source: ModelSource) = "${source.id}|@home"

    val bambuToken: String
        get() = world.yemyat.slicepilot.cloud.auth.SecureTokenStore.getString(prefs, "bambu_token").orEmpty()

    /**
     * Adopts a sign-in completed inside the in-app MakerWorld WebView so one
     * sign-in covers API downloads, native customization, and protected pages.
     */
    fun bambuAdoptSession(
        access: String,
        refresh: String,
        uid: String,
    ) {
        if (access.isBlank()) return
        prefs
            .edit()
            .apply {
                world.yemyat.slicepilot.cloud.auth.SecureTokenStore.putString(this, "bambu_token", access)
                if (refresh.isNotBlank()) {
                    world.yemyat.slicepilot.cloud.auth.SecureTokenStore.putString(this, "bambu_refresh_token", refresh)
                }
                if (uid.isNotBlank()) putString("bambu_uid", uid)
            }.apply()
        _state.value =
            _state.value.copy(
                bambuSignedIn = true,
                bambuSigningIn = false,
                bambuNeedsCode = false,
                bambuPendingEmail = "",
                bambuPendingTfaKey = "",
                bambuNeedsWebChallenge = false,
                error = null,
            )
    }

    /** The Prusa Account credential Printables needs, and the source of [printablesToken]. Declared here
     * because [init] reads it before the members that use it are reached. */
    private val printablesAuth = PrintablesAuth(prefs)

    init {
        val savedHistory = SearchHistory.decode(prefs.getString(SearchHistory.PREFS_KEY, null))
        _state.value =
            _state.value.copy(
                searchHistory = savedHistory,
                bambuSignedIn = bambuToken.isNotBlank(),
                // An expired token still counts as signed in: resolveUrl refreshes it before a download.
                printablesSignedIn = printablesAuth.stored != null,
                printablesEmail = printablesAuth.savedEmail,
            )
        PrintablesApi.accessToken = printablesAuth.stored?.accessToken.orEmpty()
        PrintablesApi.onTokenRejected = ::printablesTokenRejected
        // A Google sign-in whose answer arrived after the process was recreated.
        PrintablesAuth.takeStashedCallback()?.let { onPrintablesCallback(it) }
        // Debug aid: `touch cache/dump-html` to capture scraped MakerWorld pages.
        MakerworldApi.dumpDir = File(cacheDir, "dump").takeIf { File(cacheDir, "dump-html").exists() }
    }

    fun bambuLogin(
        email: String,
        password: String,
        onDone: () -> Unit,
    ) {
        if (_state.value.bambuSigningIn) return
        _state.value = _state.value.copy(bambuSigningIn = true, bambuNeedsWebChallenge = false, error = null)
        scope.launch {
            try {
                val session = withContext(Dispatchers.IO) { MakerworldApi.bambuLogin(email.trim(), password) }
                bambuAdoptSession(session.accessToken, session.refreshToken, session.uid)
                onDone()
            } catch (e: MakerworldApi.BambuVerificationRequired) {
                _state.value =
                    _state.value.copy(
                        bambuSigningIn = false,
                        bambuNeedsCode = true,
                        bambuPendingEmail = email.trim(),
                        bambuPendingTfaKey = "",
                        error = null,
                    )
            } catch (e: MakerworldApi.BambuTfaRequired) {
                _state.value =
                    _state.value.copy(
                        bambuSigningIn = false,
                        bambuNeedsCode = true,
                        bambuPendingEmail = email.trim(),
                        bambuPendingTfaKey = e.tfaKey,
                        error = null,
                    )
            } catch (e: MakerworldApi.BambuCaptchaRequired) {
                _state.value =
                    _state.value.copy(
                        bambuSigningIn = false,
                        bambuNeedsCode = false,
                        bambuPendingTfaKey = "",
                        bambuNeedsWebChallenge = true,
                        error = null,
                    )
            } catch (e: Exception) {
                _state.value = _state.value.copy(bambuSigningIn = false, error = readable(e))
            }
        }
    }

    /** Clears the one-shot CAPTCHA handoff flag once the interactive WebView opens. */
    fun bambuConsumeWebChallenge() {
        if (!_state.value.bambuNeedsWebChallenge) return
        _state.value = _state.value.copy(bambuNeedsWebChallenge = false)
    }

    /**
     * Drops a pending emailed/TFA code without using it — returns to the email + password step.
     */
    fun bambuCancelVerification() {
        if (!_state.value.bambuNeedsCode && !_state.value.bambuNeedsWebChallenge) return
        _state.value =
            _state.value.copy(
                bambuNeedsCode = false,
                bambuPendingEmail = "",
                bambuPendingTfaKey = "",
                bambuNeedsWebChallenge = false,
                error = null,
            )
    }

    fun bambuVerify(
        code: String,
        onDone: () -> Unit,
    ) {
        if (_state.value.bambuSigningIn) return
        val email = _state.value.bambuPendingEmail
        val tfaKey = _state.value.bambuPendingTfaKey
        _state.value = _state.value.copy(bambuSigningIn = true, error = null)
        scope.launch {
            try {
                val session =
                    withContext(Dispatchers.IO) {
                        if (tfaKey.isNotBlank()) {
                            MakerworldApi.bambuLoginWithTfa(tfaKey, code.trim())
                        } else {
                            MakerworldApi.bambuLoginWithCode(email, code.trim())
                        }
                    }
                bambuAdoptSession(session.accessToken, session.refreshToken, session.uid)
                onDone()
            } catch (e: MakerworldApi.BambuCaptchaRequired) {
                _state.value =
                    _state.value.copy(
                        bambuSigningIn = false,
                        bambuNeedsCode = false,
                        bambuPendingTfaKey = "",
                        bambuNeedsWebChallenge = true,
                        error = null,
                    )
            } catch (e: Exception) {
                _state.value = _state.value.copy(bambuSigningIn = false, error = readable(e))
            }
        }
    }

    /**
     * One-tap "Sign in with Google" for MakerWorld: spins up a loopback listener on `127.0.0.1`,
     * opens Bambu Lab's third-party Google OAuth URL in a Chrome Custom Tab, and exchanges the
     * returned single-use ticket for a normal Bambu bearer token.
     */
    fun bambuStartGoogleSignIn(context: Context) {
        if (_state.value.bambuSigningIn) return
        bambuLoopbackServer?.close()
        val server =
            try {
                BambuLoopbackServer { result ->
                    bambuLoopbackServer = null
                    scope.launch {
                        when (result) {
                            is BambuSocialLogin.CallbackResult.Ticket -> {
                                _state.value = _state.value.copy(bambuSigningIn = true, error = null)
                                try {
                                    val session = BambuSocialLogin.exchangeTicketWithRetry(result.ticket)
                                    bambuAdoptSession(session.accessToken, session.refreshToken, session.uid)
                                    EventNotifier.trackEvent("makerworld_login_success", mapOf("method" to "google"))
                                } catch (e: Exception) {
                                    _state.value = _state.value.copy(bambuSigningIn = false, error = readable(e))
                                }
                            }

                            is BambuSocialLogin.CallbackResult.DirectToken -> {
                                _state.value = _state.value.copy(bambuSigningIn = true, error = null)
                                BambuSocialLogin.awaitAppReturn()
                                val uid =
                                    withContext(Dispatchers.IO) {
                                        BambuSocialLogin.fetchProfileUid(result.accessToken)
                                    }
                                bambuAdoptSession(result.accessToken, result.refreshToken, uid)
                                EventNotifier.trackEvent("makerworld_login_success", mapOf("method" to "google"))
                            }

                            is BambuSocialLogin.CallbackResult.Error -> {
                                _state.value =
                                    _state.value.copy(
                                        bambuSigningIn = false,
                                        error = result.message,
                                    )
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                _state.value = _state.value.copy(error = AppStrings.get(R.string.cl_google_sign_in_start_failed, readable(e)))
                return
            }
        bambuLoopbackServer = server
        val authUrl = BambuSocialLogin.thirdPartySignInUrl(server.baseUrl, BambuSocialLogin.PROVIDER_GOOGLE)
        try {
            BambuSocialLogin.armAppReturnSignal()
            CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(authUrl))
            EventNotifier.trackEvent("makerworld_social_sign_in_started", mapOf("provider" to "google"))
        } catch (_: ActivityNotFoundException) {
            BambuSocialLogin.notifyAppReturned()
            server.close()
            bambuLoopbackServer = null
            _state.value =
                _state.value.copy(
                    error = AppStrings.get(R.string.cl_no_browser_google_sign_in),
                )
        }
    }

    val thingiverseToken: String
        get() =
            world.yemyat.slicepilot.cloud.auth.SecureTokenStore
                .getString(prefs, "thingiverse_token")
                ?.takeIf { it.isNotBlank() }
                ?: DEFAULT_THINGIVERSE_TOKEN

    fun setThingiverseToken(token: String) {
        world.yemyat.slicepilot.cloud.auth.SecureTokenStore.putString(prefs, "thingiverse_token", token.trim())
        _state.value = _state.value.copy(error = null)
    }

    // --- Printables: one credential, then every call carries it --------------------------------------
    // MakerWorld answers with a Bambu bearer and Nexprint with an Elegoo one; Printables answers with a
    // Prusa Account bearer (repo/PrintablesAuth). The account can be asked in two ways and the app uses
    // both, exactly as those two sources are asked: [printablesLogin] types it (OAuth2's `password`
    // grant), and [printablesStartGoogleSignIn] hands the provider's own page to a Chrome Custom Tab the
    // way [bambuStartGoogleSignIn] does - the page does the Google/Apple/Facebook hop and comes back with
    // an authorization code, because the token endpoint cannot trade a Google id_token we got ourselves.

    /** True when this build can run the browser (OAuth/Google) sign-in: a client id plus its registered redirect. */
    val printablesOauthConfigured: Boolean
        get() = printablesAuth.isBrowserSignInConfigured

    /** Which OAuth button launched the in-flight Custom Tab (`"google"` or `"browser"`). */
    private var printablesPendingAuthMethod: String = "browser"

    /** The bearer Printables' API is called with; empty when signed out, which still leaves search open. */
    val printablesToken: String
        get() = printablesAuth.accessToken

    /** Keeps storage, the API and the UI on one token, whichever route produced it. */
    private fun printablesAdopt(tokens: PrintablesTokens?) {
        printablesAuth.save(tokens)
        PrintablesApi.accessToken = tokens?.accessToken.orEmpty()
        _state.value =
            _state.value.copy(
                printablesSignedIn = !tokens?.accessToken.isNullOrBlank(),
                printablesSigningIn = false,
                error = null,
            )
    }

    /**
     * Signs in with an email and a password, then calls [onDone] so the file picker the user asked for can
     * open - the same contract as [bampoline] and Nexprint's sign-in dialog use. A wrong password shows
     * the account's own sentence and keeps the previous token: a typo must not sign anyone out.
     */
    fun printablesLogin(
        email: String,
        password: String,
        onDone: () -> Unit = {},
    ) {
        if (_state.value.printablesSigningIn) return
        _state.value = _state.value.copy(printablesSigningIn = true, error = null)
        scope.launch {
            when (val result = withContext(Dispatchers.IO) { printablesAuth.loginBlocking(email, password) }) {
                is PrintablesLogin.Success -> {
                    printablesAdopt(result.tokens)
                    _state.value = _state.value.copy(printablesEmail = email.trim())
                    EventNotifier.trackEvent("printables_login_success", mapOf("method" to "password"))
                    onDone()
                }

                is PrintablesLogin.Failure ->
                    _state.value = _state.value.copy(printablesSigningIn = false, error = result.message)
            }
        }
    }

    /**
     * One-tap "Continue with Google" (opens Prusa Account's `/login/google` social entry in a
     * Chrome Custom Tab with a fresh PKCE verifier).
     */
    fun printablesStartGoogleSignIn(context: Context) {
        printablesStartOAuthSignIn(context, service = "google")
    }

    /**
     * "Sign in via browser" (opens Prusa Account's `/o/authorize/` page directly in a Chrome Custom
     * Tab with a fresh PKCE verifier), offering email/password, 2FA, Apple, Google, and SSO on
     * Prusa's own web login page.
     */
    fun printablesStartBrowserSignIn(context: Context) {
        printablesStartOAuthSignIn(context, service = null)
    }

    private fun printablesStartOAuthSignIn(
        context: Context,
        service: String?,
    ) {
        if (_state.value.printablesSigningIn) return
        val url = printablesAuth.startSignIn(service = service) ?: return
        val method = if (service.isNullOrBlank()) "browser" else service
        printablesPendingAuthMethod = method
        PrintablesAuth.armCallback { callback -> onPrintablesCallback(callback) }
        try {
            CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(url))
            // Not marked as signing in: backing out of the tab sends no answer, and a busy flag nobody
            // clears would lock the form. The dialog resumes on its own once printablesSignedIn flips.
            _state.value = _state.value.copy(error = null)
            if (service.isNullOrBlank()) {
                EventNotifier.trackEvent("printables_browser_sign_in_started")
            } else {
                EventNotifier.trackEvent("printables_social_sign_in_started", mapOf("provider" to service))
            }
        } catch (_: ActivityNotFoundException) {
            PrintablesAuth.clearCallback()
            _state.value =
                _state.value.copy(
                    printablesSigningIn = false,
                    error =
                        if (service.isNullOrBlank()) {
                            AppStrings.get(R.string.cl_no_browser_sign_in)
                        } else {
                            AppStrings.get(R.string.cl_no_browser_google_sign_in)
                        },
                )
        }
    }

    /**
     * The Custom Tab's answer, routed here by `MainActivity.handleAuthLink` through the one-shot handler
     * [printablesStartOAuthSignIn] armed. Spends the code at `/o/token/` and adopts the token.
     */
    fun onPrintablesCallback(url: String) {
        val method = printablesPendingAuthMethod
        scope.launch {
            val tokens = withContext(Dispatchers.IO) { printablesAuth.completeSignIn(url) }
            if (tokens == null) {
                _state.value =
                    _state.value.copy(
                        printablesSigningIn = false,
                        error = AppStrings.get(R.string.cl_prusa_sign_in_unfinished),
                    )
            } else {
                printablesAdopt(tokens)
                _state.value = _state.value.copy(printablesEmail = printablesAuth.savedEmail)
                EventNotifier.trackEvent("printables_login_success", mapOf("method" to method))
            }
        }
    }

    /** Forgets the Prusa Account. The source stays browsable; only downloads need the credential again. */
    fun printablesSignOut() {
        printablesAdopt(null)
        _state.value = _state.value.copy(printablesEmail = "")
    }

    fun setQuery(q: String) {
        _state.value = _state.value.copy(query = q)
        // Clearing the search bar goes back to the popular-models home feed.
        if (q.isBlank() && _state.value.hasSearched) loadHome()
    }

    private fun searchSource(
        source: ModelSource,
        q: String,
        page: Int = 1,
    ): List<ModelListing> =
        when (source) {
            ModelSource.PRINTABLES -> {
                PrintablesApi.search(q, page)
            }

            ModelSource.THINGIVERSE -> {
                if (thingiverseToken.isBlank()) {
                    emptyList()
                } else {
                    ThingiverseApi.search(q, thingiverseToken, page)
                }
            }

            ModelSource.NEXPRINT -> {
                NexprintApi.search(q, page)
            }

            ModelSource.MAKERWORLD -> {
                MakerworldApi.search(q, page, bambuToken.takeIf { it.isNotBlank() })
            }
        }

    private fun popularSource(
        source: ModelSource,
        page: Int = 1,
    ): List<ModelListing> =
        when (source) {
            ModelSource.PRINTABLES -> {
                PrintablesApi.popular(page)
            }

            ModelSource.THINGIVERSE -> {
                if (thingiverseToken.isBlank()) {
                    emptyList()
                } else {
                    ThingiverseApi.popular(thingiverseToken, page)
                }
            }

            ModelSource.NEXPRINT -> {
                NexprintApi.popular(page)
            }

            ModelSource.MAKERWORLD -> {
                MakerworldApi.popular(page, bambuToken.takeIf { it.isNotBlank() })
            }
        }

    /**
     * Shows each source's popular models (the home feed shown with an empty search bar).
     * Sources that fail or return nothing are hidden, same as empty searches.
     */
    fun loadHome() {
        val st = _state.value
        if (st.query.isNotBlank()) return
        val cached =
            ModelSource.entries.mapNotNull { src ->
                resultsCache[homeKey(src)]?.let {
                    SourceSection(src, results = it, hasMore = it.isNotEmpty())
                }
            }
        if (cached.isNotEmpty()) {
            _state.value = st.copy(sections = cached, isHomeFeed = true, hasSearched = false, error = null)
            return
        }
        if (homeLoaded) return
        homeLoaded = true
        val generation = ++searchGeneration
        _state.value = st.copy(sections = emptyList(), isHomeFeed = true, hasSearched = false, error = null)
        for (src in ModelSource.entries) {
            if (src == ModelSource.THINGIVERSE && thingiverseToken.isBlank()) continue
            updateSection(src) { SourceSection(src, loading = true) }
            scope.launch {
                val outcome: Result<List<ModelListing>> =
                    try {
                        Result.success(withContext(Dispatchers.IO) { popularSource(src) })
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                if (generation != searchGeneration) return@launch
                outcome
                    .onSuccess { results ->
                        if (results.isEmpty()) {
                            updateSection(src) { null }
                        } else {
                            resultsCache[homeKey(src)] = results
                            updateSection(src) {
                                SourceSection(src, results = results, hasMore = results.isNotEmpty())
                            }
                        }
                    }.onFailure {
                        android.util.Log.w("ModelBrowser", "${src.id} popular failed", it)
                        updateSection(src) { null }
                    }
            }
        }
    }

    /** Sets [query] and immediately runs [search] (used when tapping a recent search entry). */
    fun searchQuery(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        _state.value = _state.value.copy(query = q)
        search()
    }

    fun removeSearchHistory(query: String) {
        val updated = SearchHistory.remove(_state.value.searchHistory, query)
        _state.value = _state.value.copy(searchHistory = updated)
        persistSearchHistory(updated)
    }

    fun clearSearchHistory() {
        if (_state.value.searchHistory.isEmpty()) return
        _state.value = _state.value.copy(searchHistory = emptyList())
        prefs.edit().remove(SearchHistory.PREFS_KEY).apply()
    }

    private fun persistSearchHistory(history: List<String>) {
        if (history.isEmpty()) {
            prefs.edit().remove(SearchHistory.PREFS_KEY).apply()
        } else {
            prefs.edit().putString(SearchHistory.PREFS_KEY, SearchHistory.encode(history)).apply()
        }
    }

    /** Searches every source in parallel; each completes into its own section. */
    fun search() {
        val st = _state.value
        val q = st.query.trim()
        if (q.isEmpty()) return
        val updatedHistory = SearchHistory.record(st.searchHistory, q)
        persistSearchHistory(updatedHistory)
        val generation = ++searchGeneration
        EventNotifier.trackEvent("model_search", mapOf("sources" to "all", "query" to q))
        // Cached results show instantly; the rest stream in as they arrive.
        val cached =
            ModelSource.entries.mapNotNull { src ->
                resultsCache["${src.id}|$q"]?.let {
                    SourceSection(src, results = it, hasMore = it.isNotEmpty())
                }
            }
        _state.value =
            st.copy(
                searchHistory = updatedHistory,
                sections = cached,
                hasSearched = true,
                isHomeFeed = false,
                error = null,
            )
        for (src in ModelSource.entries) {
            if (src == ModelSource.THINGIVERSE && thingiverseToken.isBlank()) continue
            if (cached.any { it.source == src }) continue
            updateSection(src) { SourceSection(src, loading = true) }
            scope.launch {
                val outcome: Result<List<ModelListing>> =
                    try {
                        Result.success(withContext(Dispatchers.IO) { searchSource(src, q) })
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                if (generation != searchGeneration) return@launch
                outcome
                    .onSuccess { results ->
                        if (results.isEmpty()) {
                            updateSection(src) { null } // empty → section disappears
                        } else {
                            resultsCache["${src.id}|$q"] = results
                            updateSection(src) {
                                SourceSection(src, results = results, hasMore = results.isNotEmpty())
                            }
                        }
                    }.onFailure {
                        android.util.Log.w("ModelBrowser", "${src.id} search failed", it)
                        updateSection(src) { null } // failed → section is hidden
                    }
            }
        }
    }

    /** Fetches the next results page for a section and appends it (scroll pagination). */
    fun loadMore(source: ModelSource) {
        val st = _state.value
        val section = st.sections.firstOrNull { it.source == source } ?: return
        if (section.loading || section.loadingMore || !section.hasMore) return
        val generation = searchGeneration
        val page = section.page + 1
        val q = st.query.trim()
        val home = st.isHomeFeed
        updateSection(source) { it?.copy(loadingMore = true) }
        scope.launch {
            val outcome: Result<List<ModelListing>> =
                try {
                    Result.success(
                        withContext(Dispatchers.IO) {
                            if (home) popularSource(source, page) else searchSource(source, q, page)
                        },
                    )
                } catch (e: Exception) {
                    Result.failure(e)
                }
            if (generation != searchGeneration) return@launch
            updateSection(source) { cur ->
                cur ?: return@updateSection null
                val more = outcome.getOrNull()
                val merged =
                    if (more == null) {
                        cur.results
                    } else {
                        cur.results + more.filter { n -> cur.results.none { it.id == n.id } }
                    }
                when {
                    more.isNullOrEmpty() || merged.size == cur.results.size -> {
                        // Empty, failed, or a repeat of page 1 (sources whose API
                        // ignores paging): stop, don't spin forever.
                        cur.copy(loadingMore = false, hasMore = false)
                    }

                    else -> {
                        cur.copy(results = merged, page = page, loadingMore = false)
                    }
                }
            }
        }
    }

    /** Replaces, inserts (in fixed [ModelSource] order) or removes (transform → null) a section. */
    private fun updateSection(
        source: ModelSource,
        transform: (SourceSection?) -> SourceSection?,
    ) {
        val current = _state.value.sections.toMutableList()
        val idx = current.indexOfFirst { it.source == source }
        val updated = transform(current.getOrNull(idx))
        if (idx >= 0) current.removeAt(idx)
        if (updated != null) current.add(updated)
        current.sortBy { it.source.ordinal }
        _state.value = _state.value.copy(sections = current)
    }

    fun openDetail(listing: ModelListing) {
        val gen = ++detailGeneration
        _state.update {
            it.copy(
                detail = null,
                loadingDetail = true,
                error = null,
                commentsLoading = false,
                commentsLoadingMore = false,
                commentsExhausted = "${listing.source}|${listing.id}" in commentThreadsComplete,
                commentsMoreError = null,
            )
        }
        EventNotifier.trackEvent("model_detail_opened", mapOf("source" to listing.source, "name" to listing.name))
        scope.launch {
            try {
                val detail =
                    withContext(Dispatchers.IO) {
                        when (listing.source) {
                            ModelSource.PRINTABLES.id -> PrintablesApi.detail(listing)
                            ModelSource.NEXPRINT.id -> NexprintApi.detail(listing, cloudTokenProvider())
                            ModelSource.MAKERWORLD.id -> MakerworldApi.detail(listing, bambuToken)
                            else -> ThingiverseApi.detail(listing, thingiverseToken)
                        }
                    }
                if (gen != detailGeneration) return@launch
                _state.update { it.copy(detail = detail, loadingDetail = false) }
                loadComments(detail.listing)
            } catch (e: Exception) {
                if (gen != detailGeneration) return@launch
                _state.update { it.copy(loadingDetail = false, error = readable(e)) }
            }
        }
    }

    /**
     * Where a model's comments come from, or null when the source has no comment API.
     * Only Printables paginates (`comments(limit:, offset:)`); MakerWorld, Thingiverse
     * and Nexprint answer the whole thread in one body, so their offset and limit are
     * ignored (MakerWorld's endpoint has no working offset — see its commentsPage).
     * Only Thingiverse needs a token.
     */
    private fun commentFetcher(listing: ModelListing): ((offset: Int, limit: Int) -> CommentPage)? =
        when (listing.source) {
            ModelSource.PRINTABLES.id -> {
                { offset, limit -> PrintablesApi.commentsPage(listing, offset, limit) }
            }

            ModelSource.MAKERWORLD.id -> {
                { _, _ -> MakerworldApi.commentsPage(listing) }
            }

            ModelSource.NEXPRINT.id -> {
                { _, _ -> NexprintApi.flatComments(listing, cloudTokenProvider()) }
            }

            ModelSource.THINGIVERSE.id -> {
                if (thingiverseToken.isBlank()) {
                    null
                } else {
                    { _, _ -> ThingiverseApi.flatComments(listing, thingiverseToken) }
                }
            }

            else -> {
                null
            }
        }

    /**
     * Fetches the first comments page of [listing] right after the detail is on screen,
     * so the extra request never delays the page itself. The rest is fetched by
     * [loadMoreComments], and every row is cached per source|id.
     */

    /**
     * Fetches the first comments page for [listing]. A failed fetch is remembered as
     * [BrowseState.commentsMoreError] instead of being swallowed, so the section can say
     * the truth rather than claiming a model with 400 comments has none.
     */
    fun loadComments(listing: ModelListing) {
        val fetcher = commentFetcher(listing) ?: return
        val key = "${listing.source}|${listing.id}"
        if (key in commentsCache || key == commentsFetching) return
        commentsFetching = key
        _state.update { it.copy(commentsLoading = true, commentsMoreError = null) }
        scope.launch {
            val page = runCatching { withContext(Dispatchers.IO) { fetcher(0, commentsPageSize) } }
            android.util.Log.i(
                "ModelBrowser",
                "comments first page $key -> " +
                    page.getOrNull()?.let { "${it.rows.size} rows next=${it.nextOffset} total=${it.total}" }
                    ?: "failed ${page.exceptionOrNull()}",
            )
            if (commentsFetching == key) {
                commentsFetching = null
                _state.update { it.copy(commentsLoading = false) }
            }
            if (page.isFailure) {
                _state.update { st ->
                    if (st.detail?.let { "${it.listing.source}|${it.listing.id}" == key } == true) {
                        st.copy(commentsMoreError = page.exceptionOrNull()?.message)
                    } else {
                        st
                    }
                }
            } else {
                saveComments(key, page.getOrThrow())
            }
        }
    }

    /** Fetches the next comments page of the open model and appends it. */
    fun loadMoreComments() {
        val st = _state.value
        val detail = st.detail ?: return
        if (st.commentsLoadingMore) return
        val fetcher = commentFetcher(detail.listing) ?: return
        val key = "${detail.listing.source}|${detail.listing.id}"
        val cached = commentsCache[key]
        if (cached == null) {
            android.util.Log.i("ModelBrowser", "comments more: nothing cached for $key — refetching first page")
            loadComments(detail.listing) // nothing cached — that is what a retry means
            return
        }
        val known = detail.commentsTotal ?: 0
        if (known > 0 && cached.size >= known) {
            android.util.Log.i("ModelBrowser", "comments more: $key cached ${cached.size} >= known $known — exhausted")
            commentThreadsComplete += key
            _state.value = st.copy(commentsExhausted = true)
            return // nothing left to ask for
        }
        _state.value = st.copy(commentsLoadingMore = true, commentsMoreError = null)
        scope.launch {
            val askOffset = commentsOffsets[key] ?: cached.size
            val page = runCatching { withContext(Dispatchers.IO) { fetcher(askOffset, commentsPageSize) } }
            val fresh = page.getOrNull()
            if (fresh != null) {
                val knownIds = cached.mapTo(HashSet()) { it.first.id }
                val added = cached.addAll(fresh.rows.filterNot { it.first.id in knownIds })
                fresh.nextOffset?.let { commentsOffsets[key] = it }
                // A page that adds nothing ends the thread — the source has served fewer
                // rows than its own count (deleted comments stay counted, MakerWorld's
                // pool stops below its header number), so no further page exists.
                if (!added) commentThreadsComplete += key
                android.util.Log.i(
                    "ModelBrowser",
                    "comments more $key offset=$askOffset -> ${fresh.rows.size} rows, $added new, " +
                        "cache=${cached.size} threads=${threadComments(cached).size}",
                )
            } else {
                android.util.Log.i("ModelBrowser", "comments more $key offset=$askOffset failed: ${page.exceptionOrNull()}")
            }
            _state.update { st ->
                val open = st.detail?.takeIf { "${it.listing.source}|${it.listing.id}" == key }
                st.copy(
                    commentsLoadingMore = false,
                    commentsExhausted = key in commentThreadsComplete,
                    commentsMoreError = page.exceptionOrNull()?.message,
                    detail =
                        open?.copy(
                            comments = threadComments(cached),
                            commentsTotal = page.getOrNull()?.total ?: open.commentsTotal,
                        ) ?: st.detail,
                )
            }
        }
    }

    /** Caches comment rows and republishes them on the detail that is still open. */
    private fun saveComments(
        key: String,
        page: CommentPage,
    ) {
        commentsCache[key] = page.rows.toMutableList()
        page.nextOffset?.let { commentsOffsets[key] = it }
        _state.update { st ->
            val detail = st.detail ?: return@update st
            if ("${detail.listing.source}|${detail.listing.id}" != key) return@update st
            val effectiveTotal =
                page.total?.takeIf { it > 0 }
                    ?: detail.commentsTotal
                    ?: page.rows.size
            if (page.rows.isEmpty() || page.rows.size >= effectiveTotal) {
                commentThreadsComplete += key
            }
            st.copy(
                commentsExhausted = key in commentThreadsComplete,
                commentsMoreError = null,
                detail = detail.copy(comments = threadComments(page.rows), commentsTotal = effectiveTotal),
            )
        }
    }

    /** Stable library key for a file: the name alone, so the star is shared everywhere the
     * file shows (browse detail, home preview) and matches already-stored favorites. */
    fun favoriteKey(file: ModelFile): String = "file|${file.name}"

    /**
     * "Keep in My models": download the file and copy it into private storage
     * so it survives cache eviction, with a thumbnail for the library screen.
     */
    fun favoriteFile(
        detail: ModelDetail,
        file: ModelFile,
        onDone: (Boolean) -> Unit,
    ) {
        val key = favoriteKey(file)
        if (favorites.isFavorited(key)) {
            onDone(true)
            return
        }
        if (_state.value.favoritingFile != null) return
        _state.update { it.copy(favoritingFile = file.name, downloadProgress = 0, error = null) }
        scope.launch {
            try {
                val path = withContext(Dispatchers.IO) { downloadToCache(file) }
                val entry = favorites.add(File(path), file.name, detail.listing.source, key, detail.listing.id)
                favorites.setThumb(entry, detail.listing.thumbnailUrl ?: detail.images.firstOrNull())
                android.util.Log.i("ModelBrowser", "favorited ${file.name} (${entry.path})")
                _state.update { it.copy(favoritingFile = null) }
                onDone(true)
            } catch (e: Exception) {
                android.util.Log.w("ModelBrowser", "favorite failed", e)
                _state.update { it.copy(favoritingFile = null, error = readable(e)) }
                onDone(false)
            }
        }
    }

    fun unfavoriteFile(key: String) {
        favorites.entries.value
            .firstOrNull { it.key == key }
            ?.let { favorites.remove(it.id) }
    }

    fun closeDetail() {
        detailGeneration++
        _state.update { it.copy(detail = null, loadingDetail = false) }
    }

    fun download(
        file: ModelFile,
        onDone: (String) -> Unit,
    ) {
        android.util.Log.i("ModelBrowser", "download tapped: ${file.name} busy=${_state.value.downloadingFile}")
        if (_state.value.downloadingFile != null) return
        val provider = modelProviderIdFor(file.url, _state.value.detail?.listing?.source)
        _state.update { it.copy(downloadingFile = file.name, downloadProgress = 0, error = null) }
        scope.launch {
            try {
                val path =
                    withContext(Dispatchers.IO) {
                        downloadToCache(file)
                    }
                EventNotifier.trackEvent(
                    "model_downloaded",
                    mapOf("source" to provider),
                )
                _state.update { it.copy(downloadingFile = null, downloadProgress = 100) }
                onDone(path)
            } catch (e: kotlinx.coroutines.CancellationException) {
                _state.update { it.copy(downloadingFile = null, downloadProgress = 0) }
                throw e
            } catch (e: Exception) {
                val msg = readable(e)
                android.util.Log.w("ModelBrowser", "download failed: $msg", e)
                EventNotifier.trackError(
                    "model_download_failed",
                    null,
                    mapOf("source" to provider, "message" to msg),
                )
                _state.update {
                    it.copy(
                        downloadingFile = null,
                        downloadProgress = 0,
                        error = msg,
                        // Token expired: show the MakerWorld sign-in card again.
                        bambuSignedIn =
                            it.bambuSignedIn &&
                                !(
                                    file.url.startsWith("makerworld://") &&
                                        (msg.contains("Sign in") || msg == AppStrings.get(R.string.cl_mw_sign_in_to_download))
                                ),
                    )
                }
            }
        }
    }

    /**
     * Prusa Account access tokens are short-lived, so a download (the one call that needs the bearer)
     * refreshes an expired one first. Blocking; [resolveUrl] runs off the main thread. When the refresh
     * token is gone or refused, the account is dropped so the model sheet asks for it again.
     */
    private fun printablesEnsureFreshToken(): Unit =
        synchronized(printablesAuth) {
            val stored = printablesAuth.stored ?: return
            // A blank API token with a stored sign-in means a browse call was refused it and could not renew it.
            if (!stored.isExpired(System.currentTimeMillis()) && PrintablesApi.accessToken.isNotBlank()) return
            val fresh = runCatching { printablesAuth.refresh() }.getOrNull()
            if (fresh == null) {
                printablesAdopt(null)
                throw IOException(AppStrings.get(R.string.cl_printables_sign_in_expired))
            }
            PrintablesApi.accessToken = fresh.accessToken
        }

    /**
     * [PrintablesApi.onTokenRejected]: the API answered 401 to [rejected]. Renew it once - the home feed
     * fires several Printables calls at once, so whoever gets the lock second just picks up the token
     * the first one minted, instead of spending the refresh token again. When renewal fails, browsing
     * carries on anonymously for this run; the stored sign-in stays, and the next download either
     * renews it or asks for a new sign-in ([printablesEnsureFreshToken]).
     */
    private fun printablesTokenRejected(rejected: String): String =
        synchronized(printablesAuth) {
            val current = PrintablesApi.accessToken
            if (current != rejected) return current
            val fresh = runCatching { printablesAuth.refresh() }.getOrNull()
            PrintablesApi.accessToken = fresh?.accessToken.orEmpty()
            android.util.Log.w("ModelBrowser", "printables token rejected; refresh ${if (fresh != null) "ok" else "failed, browsing anonymously"}")
            PrintablesApi.accessToken
        }

    /** Resolves printables:// file references to fresh https download URLs at click time. */
    private fun resolveUrl(file: ModelFile): String {
        if (file.url.startsWith("printables://")) {
            val parts = file.url.removePrefix("printables://file/").split("/")
            if (parts.size < 3) throw IOException("Bad Printables file reference.")
            printablesEnsureFreshToken()
            return PrintablesApi.downloadLink(parts[0], parts[1], parts[2])
        }
        if (file.url.startsWith("nexprint://")) {
            val parts = file.url.removePrefix("nexprint://file/").split("/")
            if (parts.size < 2) throw IOException("Bad Nexprint file reference.")
            return NexprintApi.presignedDownloadUrl(parts[0], parts[1], cloudTokenProvider())
        }
        if (file.url.startsWith("makerworld://")) {
            // The sub-scheme (instance/ or profile/) is part of the reference: MakerWorld moved the
            // 3mf off the profile record, so which one we hold decides which endpoint answers.
            return MakerworldApi.downloadUrl(file.url.removePrefix("makerworld://"), bambuToken)
        }
        return file.url
    }

    private fun downloadToCache(file: ModelFile): String {
        val dir = File(cacheDir, "downloads").apply { mkdirs() }
        val safeName = file.name.replace(Regex("[/\\\\:*?\"<>|\\x00-\\x1F]"), "_")
        val target = File(dir, safeName)
        val url = resolveUrl(file)
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", USER_AGENT)
        try {
            if (conn.responseCode !in 200..299) {
                throw IOException("HTTP ${conn.responseCode} downloading ${file.name}")
            }
            val total = conn.contentLength.toLong()
            conn.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = ((done * 100) / total).toInt()
                            if (pct != _state.value.downloadProgress) {
                                _state.update { it.copy(downloadProgress = pct) }
                            }
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        return target.absolutePath
    }

    fun dispose() {
        bambuLoopbackServer?.close()
        bambuLoopbackServer = null
        PrintablesAuth.clearCallback()
        scope.cancel()
    }

    private fun readable(e: Exception): String =
        when {
            e is java.net.SocketTimeoutException -> AppStrings.get(R.string.cl_site_timeout)
            e is java.net.UnknownHostException -> AppStrings.get(R.string.cl_no_network)
            e is IOException -> e.message ?: AppStrings.get(R.string.cl_network_request_failed)
            else -> e.message ?: e.javaClass.simpleName
        }
}


internal fun modelProviderIdFor(
    url: String,
    fallbackSource: String? = null,
): String {
    val lower = url.lowercase()
    return when {
        lower.startsWith("makerworld://") || lower.contains("makerworld.com") || lower.contains("bambulab") || lower.contains("bblmw.com") ->
            ModelSource.MAKERWORLD.id
        lower.startsWith("printables://") || lower.contains("printables.com") ->
            ModelSource.PRINTABLES.id
        lower.startsWith("nexprint://") || lower.contains("nexprint") ->
            ModelSource.NEXPRINT.id
        lower.contains("thingiverse") ->
            ModelSource.THINGIVERSE.id
        !fallbackSource.isNullOrBlank() ->
            fallbackSource.lowercase()
        else -> "unknown"
    }
}
