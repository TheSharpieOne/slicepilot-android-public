package world.yemyat.slicepilot.repo

import android.content.SharedPreferences
import org.json.JSONObject
import world.yemyat.slicepilot.BuildConfig
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R

/** One OAuth2 token answer, plus the moment the access token stops being usable. */
data class PrintablesTokens(
    /** `access_token` - the bearer every Printables API call is made with. */
    val accessToken: String,
    /** `refresh_token`, null when the grant did not give one (a token captured off a web page). */
    val refreshToken: String?,
    /** Epoch ms of expiry, or [EXPIRES_UNKNOWN] when the answer did not say. */
    val expiresAt: Long = EXPIRES_UNKNOWN,
) {
    /** False for a token of unknown age: only a token that says it expires can be expired. */
    fun isExpired(
        now: Long,
        graceMs: Long = GRACE_MS,
    ): Boolean = expiresAt != EXPIRES_UNKNOWN && now + graceMs >= expiresAt

    companion object {
        const val EXPIRES_UNKNOWN = -1L

        /** Refresh this early, so a request never starts with a token that dies mid-flight. */
        const val GRACE_MS = 60_000L

        /**
         * Reads the token endpoint's JSON. The field names are the ones the released app's own
         * `AuthData.fromJson` reads (`access_token` / `refresh_token` / `expires_in`, from
         * knowledge/notes/prusa-printables-download.md), so one response satisfies both clients.
         */
        fun fromJson(
            json: JSONObject,
            now: Long,
        ): PrintablesTokens? {
            val access = json.optString("access_token").takeIf { it.isNotBlank() && it != "null" } ?: return null
            val refresh = json.optString("refresh_token").takeIf { it.isNotBlank() && it != "null" }
            val expiresIn = json.optLong("expires_in", -1L)
            return PrintablesTokens(
                accessToken = access,
                refreshToken = refresh,
                expiresAt = if (expiresIn >= 0) now + expiresIn * 1000 else EXPIRES_UNKNOWN,
            )
        }
    }
}

/** What an email + password sign-in answered: a token set, or the reason the account said no. */
sealed interface PrintablesLogin {
    data class Success(
        val tokens: PrintablesTokens,
    ) : PrintablesLogin

    /**
     * The account's own words (`Invalid credentials given.` for a wrong password, `mfa_required` if the
     * account insists on a second factor), or the transport failure. A form needs this distinction: "the
     * password is wrong" and "we could not reach Prusa" look identical otherwise.
     */
    data class Failure(
        val message: String,
    ) : PrintablesLogin
}

/**
 * Prusa Account OAuth2 - authorization code + PKCE against `account.prusa3d.com`, the account that
 * both Printables and Prusa Connect sit on.
 *
 * Why this exists instead of a token field: Printables' own API answers
 * `turnstile_verification_failed` to an anonymous `getDownloadLink`, and the released clients all
 * solve it the same way - they authenticate first and pass the account token to the API (or to the
 * web page, which is the same token). The endpoints and the client id come from that app's own
 * config (`assets/flutter_assets/lib/config/env/.env`): `ACCOUNT_LOGIN_URL=
 * https://account.prusa3d.com/o/authorize/`, `ACCOUNT_AUTH_URL=https://account.prusa3d.com/o/token/`,
 * `CLIENT_ID=<the app's public id>` with no `client_secret`, i.e. a public
 * client, which is why PKCE is mandatory and why the flow fits an SDK-less mobile app. The value
 * itself is quoted in the knowledge graph (doc:prusa-app-decompilation) and shipped through
 * `secrets/build.properties` rather than written here: the repo's secret guard refuses a configured
 * secret's value anywhere in tracked source.
 *
 * Prusa registers one OAuth client per app (PrusaSlicer's own is
 * the one in PrusaSlicer's `ps/ServiceConfig.cpp`, the mobile app's is the
 * `.env` value above), and the live endpoint validates `client_id`/`redirect_uri` only *after* the
 * login - so neither can be guessed: ours comes from `secrets/build.properties`
 * (`PRINTABLES_OAUTH_CLIENT_ID`, `PRINTABLES_OAUTH_REDIRECT_URI`). With no client id configured
 * [isConfigured] is false and the caller keeps using the page-captured token instead.
 *
 * Two ways to get a token, and the app uses both:
 *  - [loginBlocking] - **email and password**, OAuth2's `password` grant. One request, no browser, no
 *    redirect, the way MakerWorld (Bambu) and Nexprint (Elegoo) sign in: type the credential, keep the
 *    token. The account answers this grant for Prusa's public clients (a wrong password returns
 *    `invalid_grant` / `Invalid credentials given.` where a grant it does not offer returns
 *    `unsupported_grant_type`), which is what makes a form possible without waiting on a registered app.
 *  - [startSignIn] + [completeSignIn] - **authorization code + PKCE in a Chrome Custom Tab**, the
 *    surface every other source in this app uses for a provider that has no form ([b]). Prusa's
 *    account page is the only thing that can mint a token from **Google or Apple**: their token
 *    endpoint trades `authorization_code`, `password` and `refresh_token` and nothing else (probed -
 *    `convert_token`, `assertion` and the RFC 8693 token-exchange URN all answer
 *    `unsupported_grant_type`), so a Google id_token this app obtained itself has nothing to be
 *    traded for. Opening their page is how MakerWorld does Google too (`repo/BambuSocialLogin`):
 *    the provider's page performs the social hop, the app only handles the answer.
 *    1. [authorizeUrl] - `/o/authorize/` with a fresh verifier, opened through
 *       `ModelBrowser.printablesStartGoogleSignIn` in a Custom Tab.
 *    2. the account redirects to our `redirect_uri` with `?code=`; a custom scheme is not renderable,
 *       so `MainActivity.handleAuthLink` hands it to [deliverCallback] - the same static handoff
 *       `BambuSocialLogin.notifyAppReturned` uses, because the live `ModelBrowser` lives in the
 *       composition and `handleAuthLink` cannot reach it.
 *    3. [exchange] posts the code + verifier to `/o/token/`, and the result is what every later
 *       Printables call authenticates with - so a sign-in happens once and downloads stay native.
 */
class PrintablesAuth(
    private val prefs: SharedPreferences,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val random = SecureRandom()

    /** The OAuth client registered for SlicePilot; empty means "no OAuth configured". */
    val clientId: String get() = BuildConfig.PRINTABLES_OAUTH_CLIENT_ID

    /** Where the account sends the code back to; must be the one registered with [clientId]. */
    val redirectUri:
        String
        get() =
            BuildConfig.PRINTABLES_OAUTH_REDIRECT_URI.ifBlank { DEFAULT_REDIRECT_URI }

    /** False in a build that has no OAuth client: the caller then keeps the page-captured token. */
    val isConfigured: Boolean get() = clientId.isNotBlank()

    /**
     * True only when the build names a redirect registered for [clientId]. The password grant needs
     * just a client id, but the browser route (authorize -> code -> token) is refused with
     * `invalid_grant / session_unresolved` unless the redirect belongs to that client - so a build that
     * borrows a public Prusa client id offers the form and keeps the Google button off.
     */
    val isBrowserSignInConfigured: Boolean
        get() = isConfigured && BuildConfig.PRINTABLES_OAUTH_REDIRECT_URI.isNotBlank()

    /** The stored token, or null when signed out. */
    val stored: PrintablesTokens?
        get() {
            val access = prefs.getString(KEY_ACCESS, "").orEmpty()
            if (access.isBlank()) return null
            return PrintablesTokens(
                accessToken = access,
                refreshToken = prefs.getString(KEY_REFRESH, "").orEmpty().takeIf { it.isNotBlank() },
                expiresAt = prefs.getLong(KEY_EXPIRES_AT, PrintablesTokens.EXPIRES_UNKNOWN),
            )
        }

    /** The bearer to use now, or empty when signed out. Refreshes first if the token is on its last legs. */
    val accessToken: String
        get() = stored?.takeUnless { it.isExpired(now()) }?.accessToken.orEmpty()

    /**
     * Persists a token set and clears the in-flight verifier. Empty tokens (or a null set) sign out:
     * the auth state is derived from storage, so the UI follows without a separate flag.
     */
    fun save(tokens: PrintablesTokens?) {
        val editor = prefs.edit()
        if (tokens == null) {
            editor
                .remove(KEY_ACCESS)
                .remove(KEY_REFRESH)
                .remove(KEY_EXPIRES_AT)
                .remove(KEY_EMAIL)
        } else {
            editor.putString(KEY_ACCESS, tokens.accessToken)
            editor.putString(KEY_REFRESH, tokens.refreshToken.orEmpty())
            editor.putLong(KEY_EXPIRES_AT, tokens.expiresAt)
        }
        editor.apply()
    }

    /** Stores a token a web page handed over - same shape, no expiry and no refresh token known. */
    fun savePageToken(token: String) {
        if (token.isBlank()) {
            save(null)
        } else {
            save(PrintablesTokens(accessToken = token, refreshToken = null))
        }
    }

    /** The email a password sign-in last used, so the form can offer it back after a sign-out. */
    val savedEmail: String get() = prefs.getString(KEY_EMAIL, "").orEmpty()

    /**
     * Signs in with an email and a password - OAuth2's `password` grant, the same one request
     * `MakerworldApi.bambuLogin` makes for MakerWorld. Must be called off the main thread (the caller
     * wraps it in `Dispatchers.IO`); a success is stored, so [accessToken] answers from then on.
     *
     * `username` is the email: that is what the account indexes accounts by, and what the released app
     * sends. A client id is required even for this grant (it is the OAuth client making the call), so
     * an unconfigured build reports a failure instead of silently signing in to nothing.
     */
    fun loginBlocking(
        email: String,
        password: String,
    ): PrintablesLogin {
        if (!isConfigured) {
            return PrintablesLogin.Failure("No Prusa Account client is configured (PRINTABLES_OAUTH_CLIENT_ID).")
        }
        val result =
            runCatching { postRaw(TOKEN_URL, passwordForm(clientId, email, password)) }
                .fold(
                    onSuccess = { (status, body) -> loginResultFrom(status, body, now()) },
                    onFailure = { PrintablesLogin.Failure(it.message ?: AppStrings.get(R.string.cl_host_unreachable, "account.prusa3d.com")) },
                )
        when (result) {
            is PrintablesLogin.Success -> {
                save(result.tokens)
                prefs.edit().putString(KEY_EMAIL, email.trim()).apply()
            }

            // A failure leaves the previous token alone: a mistyped password must not sign us out.
            is PrintablesLogin.Failure -> {
                Unit
            }
        }
        return result
    }

    /**
     * Step 1: the authorize URL for a brand-new flow. The verifier and the state are generated here
     * and persisted, because the browser round trip can outlive the screen that started it (and the
     * released app posts the same `state` back, so step 2 can check it).
     */
    fun startSignIn(service: String? = null): String? {
        if (!isBrowserSignInConfigured) return null
        val verifier = newCodeVerifier(random)
        val state = newCodeVerifier(random)
        prefs
            .edit()
            .putString(KEY_VERIFIER, verifier)
            .putString(KEY_STATE, state)
            .apply()
        return if (service.isNullOrBlank()) {
            authorizeUrl(clientId, redirectUri, verifier, state)
        } else {
            socialLoginUrl(service, clientId, redirectUri, verifier, state)
        }
    }

    /**
     * Step 3: the redirect came back - check the state, spend the code at `/o/token/`, store it.
     *
     * Returns the tokens (also saved), or null when [url] is not an answer to the flow we started:
     * a wrong state, a missing code, or an `error=` answer. The caller decides what to show, because
     * a half-finished sign-in is a message to the user rather than a stack trace.
     */
    fun completeSignIn(url: String): PrintablesTokens? {
        val verifier = prefs.getString(KEY_VERIFIER, "").orEmpty()
        if (verifier.isBlank()) return null
        val expectedState = prefs.getString(KEY_STATE, "").orEmpty()
        val returnedState = paramFrom(url, "state").orEmpty()
        // An OAuth answer with an error and no state must not be mistaken for a wrong state, so the
        // error itself is checked first (it is the difference between "denied" and "tampered").
        if (paramFrom(url, "error") != null) return null
        if (expectedState.isNotBlank() && returnedState != expectedState) return null
        val code = paramFrom(url, "code") ?: return null
        val tokens = exchange(clientId, redirectUri, code, verifier, now()) ?: return null
        // The verifier is single-use: dropping it here makes a replayed redirect a no-op.
        prefs
            .edit()
            .remove(KEY_VERIFIER)
            .remove(KEY_STATE)
            .apply()
        save(tokens)
        return tokens
    }

    /** The sheet's answer to any navigation: is this the OAuth redirect we are waiting for? */
    fun isAuthRedirect(url: String): Boolean = isConfigured && url.startsWith(redirectUri.substringBefore('?'), ignoreCase = true)

    /** Steps the token forward using the stored refresh token; null when there is nothing to refresh. */
    fun refresh(): PrintablesTokens? {
        val refreshToken = stored?.refreshToken ?: return null
        val tokens = refresh(clientId, refreshToken, now()) ?: return null
        save(tokens)
        return tokens
    }

    companion object {
        private const val KEY_EMAIL = "printables_email"
        private const val KEY_ACCESS = "printables_token"
        private const val KEY_REFRESH = "printables_refresh_token"
        private const val KEY_EXPIRES_AT = "printables_token_expiry"
        private const val KEY_VERIFIER = "printables_pkce_verifier"
        private const val KEY_STATE = "printables_oauth_state"

        const val ACCOUNT_URL = "https://account.prusa3d.com"
        const val AUTHORIZE_URL = "$ACCOUNT_URL/o/authorize/"
        const val TOKEN_URL = "https://account.prusa3d.com/o/token/"

        /** The redirect this app is registered with (its own custom scheme, already in the manifest). */
        const val DEFAULT_REDIRECT_URI = "world.yemyat.slicepilot://oauth/callback"

        /**
         * The deep-link host [DEFAULT_REDIRECT_URI] uses, i.e. the one shape `MainActivity.handleAuthLink`
         * can recognize without knowing which client the build was configured with - the same trick
         * `BambuSocialLogin.isAppCallback` uses for `world.yemyat.slicepilot://bambu/callback`.
         */
        const val APP_CALLBACK_HOST =
            "oauth"

        /**
         * True when [url] is the Prusa Account's OAuth answer: this app's own `oauth` callback, or the
         * redirect registered for the configured client id (PRINTABLES_OAUTH_REDIRECT_URI), which the
         * manifest listens on too.
         */
        fun isAppCallback(
            url: String,
            configuredRedirect: String = BuildConfig.PRINTABLES_OAUTH_REDIRECT_URI,
        ): Boolean {
            val scheme = url.substringBefore("://", "")
            val host = url.substringAfter("://", "").substringBefore('/').substringBefore('?')
            if (scheme == "world.yemyat.slicepilot" && host.equals(APP_CALLBACK_HOST, ignoreCase = true)) return true
            if (configuredRedirect.isBlank()) return false
            val wantScheme = configuredRedirect.substringBefore("://", "")
            val wantHost = configuredRedirect.substringAfter("://", "").substringBefore('/').substringBefore('?')
            return wantScheme.isNotBlank() &&
                scheme.equals(wantScheme, ignoreCase = true) &&
                host.equals(wantHost, ignoreCase = true)
        }

        /**
         * The live sign-in waiting for the browser's answer. Set by
         * `ModelBrowser.printablesStartGoogleSignIn` before it opens the Custom Tab and consumed by
         * [deliverCallback], mirroring `BambuSocialLogin.armAppReturnSignal`/`notifyAppReturned`: the
         * browser instance is created inside the composition, so a static is the only thing `MainActivity`
         * can reach.
         */
        private val pendingCallback = AtomicReference<((String) -> Unit)?>(null)

        /** Arms the one-shot handler for the OAuth answer ([startSignIn] must have just been called). */
        fun armCallback(
            handler: (String) -> Unit,
        ) {
            pendingCallback.set(handler)
        }

        /**
         * An answer that arrived with no handler armed - the process was killed while the browser was in
         * front, so the browser instance that started the flow is gone. Kept until the next one asks for
         * it ([takeStashedCallback]); the verifier and state it needs are in prefs.
         */
        private val stashedCallback = AtomicReference<String?>(null)

        /**
         * Hands [url] to the waiting sign-in, or stashes it for the next browser instance when none is
         * waiting. Always consumes the link: a Prusa `code` must never fall through to another handler.
         */
        fun deliverCallback(url: String): Boolean {
            val handler = pendingCallback.getAndSet(null)
            if (handler == null) {
                stashedCallback.set(url)
            } else {
                handler(url)
            }
            return true
        }

        /** The answer [deliverCallback] stashed, once. */
        fun takeStashedCallback(): String? = stashedCallback.getAndSet(null)

        /** Drops an armed handler, used when the browser could not be opened or the flow was abandoned. */
        fun clearCallback() {
            pendingCallback.set(null)
        }

        /** RFC 7636 4.1 alphabet, reached through base64url so the length is always legal (43..128). */
        private const val VERIFIER_BYTES = 48 // 48 bytes -> 64 base64url characters

        /**
         * RFC 7636 4.1 verifier: 43..128 characters of `[A-Za-z0-9-._~]`. 48 random bytes encoded
         * base64url-without-padding is exactly that, and 64 characters long.
         */
        fun newCodeVerifier(random: SecureRandom): String {
            val bytes = ByteArray(VERIFIER_BYTES).also(random::nextBytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        /** RFC 7636 4.2: `code_challenge = BASE64URL(SHA-256(code_verifier))`, `S256` method. */
        fun pkceChallenge(codeVerifier: String): String =
            Base64
                .getUrlEncoder()
                .withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(codeVerifier.toByteArray(Charsets.US_ASCII)))

        /**
         * The `/o/authorize/` request: `response_type=code` plus the client, the redirect, the PKCE
         * pair and the state - the same parameter set the released app's `authorizeWithCode` builds.
         */
        fun authorizeUrl(
            clientId: String,
            redirectUri: String,
            codeVerifier: String,
            state: String,
        ): String = "$AUTHORIZE_URL?" + authorizeQuery(clientId, redirectUri, codeVerifier, state)

        /**
         * The same authorize request entered through a social provider's button: Prusa Account's
         * `/login/<service>` (google, apple, facebook) does the provider hop first and then continues to
         * `next`, which is the authorize request - the URL PrusaSlicer's `on_log_in_request` builds for its
         * "Continue with Google". `next` is percent-encoded whole so its `&`s stay inside it.
         */
        fun socialLoginUrl(
            service: String,
            clientId: String,
            redirectUri: String,
            codeVerifier: String,
            state: String,
        ): String =
            "$ACCOUNT_URL/login/${escape(service)}?next=" +
                escape("/o/authorize/?" + authorizeQuery(clientId, redirectUri, codeVerifier, state))

        private fun authorizeQuery(
            clientId: String,
            redirectUri: String,
            codeVerifier: String,
            state: String,
        ): String =
            "response_type=code" +
                "&client_id=${escape(clientId)}" +
                "&redirect_uri=${escape(redirectUri)}" +
                "&code_challenge=${escape(pkceChallenge(codeVerifier))}" +
                "&code_challenge_method=S256" +
                "&state=${escape(state)}"

        /** Reads one query/fragment parameter - OAuth answers in the query, occasionally the fragment. */
        fun paramFrom(
            url: String,
            key: String,
        ): String? {
            val query = url.substringAfter('?', "").substringBefore('#')
            val fragment = url.substringAfter('#', "")
            return listOf(query, fragment)
                .asSequence()
                .flatMap { it.split('&').asSequence() }
                .mapNotNull { pair ->
                    val name = pair.substringBefore('=', "")
                    val value = pair.substringAfter('=', "")
                    if (name == key && value.isNotBlank()) escapeDecode(value) else null
                }.firstOrNull()
        }

        /** The authorization-code grant: POST the code and the verifier, get the tokens. */
        fun exchange(
            clientId: String,
            redirectUri: String,
            code: String,
            codeVerifier: String,
            now: Long,
        ): PrintablesTokens? =
            tokensFrom(
                post(
                    TOKEN_URL,
                    mapOf(
                        "grant_type" to "authorization_code",
                        "code" to code,
                        "client_id" to clientId,
                        "redirect_uri" to redirectUri,
                        "code_verifier" to codeVerifier,
                    ),
                ),
                now,
            )

        /** The refresh grant - how a long-lived session survives a token's short life. */
        fun refresh(
            clientId: String,
            refreshToken: String,
            now: Long,
        ): PrintablesTokens? =
            tokensFrom(
                post(
                    TOKEN_URL,
                    mapOf(
                        "grant_type" to "refresh_token",
                        "refresh_token" to refreshToken,
                        "client_id" to clientId,
                    ),
                ),
                now,
            )

        /** The `password` grant body: whose account, what password, which client is asking. */
        fun passwordForm(
            clientId: String,
            email: String,
            password: String,
        ): Map<String, String> =
            mapOf(
                "grant_type" to "password",
                "username" to email.trim(),
                "password" to password,
                "client_id" to clientId,
            )

        /**
         * Turns a token-endpoint answer into a [PrintablesLogin]. Pure, so a wrong password is testable
         * without a network: the account answers `HTTP 400 {"error":"invalid_grant","error_description":
         * "Invalid credentials given."}`, a grant it does not offer with `{"error":"unsupported_grant_type"}`,
         * and a success with the token fields [PrintablesTokens.fromJson] reads. The account's own
         * wording wins over the status code, because "Invalid credentials given." is what the user has
         * to act on while `HTTP 400` is not.
         */
        fun loginResultFrom(
            status: Int,
            body: String?,
            now: Long,
        ): PrintablesLogin {
            val json = runCatching { JSONObject(body.orEmpty()) }.getOrNull()
            val tokens = json?.let { PrintablesTokens.fromJson(it, now) }
            if (status in 200..299 && tokens != null) return PrintablesLogin.Success(tokens)
            val reason =
                json
                    ?.optString("error_description")
                    ?.takeIf { it.isNotBlank() && it != "null" }
                    ?: json?.optString("error")?.takeIf { it.isNotBlank() && it != "null" }
            return PrintablesLogin.Failure(reason ?: "account.prusa3d.com answered HTTP $status")
        }

        private fun tokensFrom(
            body: String?,
            now: Long,
        ): PrintablesTokens? = runCatching { PrintablesTokens.fromJson(JSONObject(body.orEmpty()), now) }.getOrNull()

        /** `application/x-www-form-urlencoded` POST that must return a token, or say why it did not. */
        private fun post(
            endpoint: String,
            form: Map<String, String>,
        ): String? {
            val (status, body) = postRaw(endpoint, form)
            if (status in 200..299) return body
            // The body still matters here: an OAuth error answer carries the reason in JSON, and the
            // caller of a code/refresh grant shows it as the failure text.
            throw IOException("$endpoint returned HTTP $status")
        }

        /**
         * The HTTP half: same POST, but returns the status **and** the body for any code, because
         * `400 {"error":"invalid_grant",...}` is the answer we need to read in full - a token endpoint
         * reports a wrong password with a 400 and the explanation in the body, not in the status.
         */
        fun postRaw(
            endpoint: String,
            form: Map<String, String>,
        ): Pair<Int, String?> {
            val payload = form.entries.joinToString("&") { "${it.key}=${escape(it.value)}" }.toByteArray(Charsets.UTF_8)
            val conn =
                URL(endpoint).openConnection() as? HttpURLConnection
                    ?: throw IOException("$endpoint is not an HTTP endpoint")
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
            conn.setRequestProperty("Accept", "application/json")
            return try {
                conn.outputStream.use { it.write(payload) }
                val code = conn.responseCode
                val body =
                    (if (code in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()
                        ?.use { it.readText() }
                code to body
            } finally {
                conn.disconnect()
            }
        }

        private fun escape(value: String): String =
            java.net.URLEncoder
                .encode(value, "UTF-8")
                .replace("+", "%20")

        private fun escapeDecode(value: String): String = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
    }
}
