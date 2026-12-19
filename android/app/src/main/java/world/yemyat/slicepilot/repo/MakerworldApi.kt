package world.yemyat.slicepilot.repo

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** MakerWorld (makerworld.com, by Bambu Lab) access. Primary route is the Bambu
 *  gateway Bambu Handy itself uses (`api.bambulab.com/v1/search-service/...`,
 *  offset-paginated, anonymous; Bambu bearer token attached when signed in).
 *  Scraping the web frontend mirrors it: CSRF cookie handshake, then reading
 *  the Next.js flight payload. Cloudflare blocks datacenter IPs; residential/mobile
 *  networks pass without a JS challenge. */
internal object MakerworldApi {
    private const val SITE = "https://makerworld.com"
    private const val GATEWAY = "https://api.bambulab.com/v1/design-service"
    private const val SEARCH_SERVICE = "https://api.bambulab.com/v1/search-service"

    /**
     * Comment list for a design. Answers anonymously (no Bambu bearer needed) and refuses
     * any `limit` above [MAX_COMMENT_PAGE] with HTTP 400, unlike Printables/Thingiverse.
     */
    private const val COMMENT_SERVICE = "https://api.bambulab.com/v1/comment-service"

    /**
     * Widest `limit` the endpoint accepts — its own hard page size. Verified live: 64 answers
     * (even on designs with larger pools), 65 and above answer HTTP 400. The old 60 was an
     * earlier guess at the cap; 64 is what the server itself enforces.
     */
    private const val MAX_COMMENT_PAGE = 64

    @Volatile private var cookieHeader: String? = null

    /** When set (debug), scrape() writes the last fetched page into this directory. */
    @Volatile var dumpDir: File? = null

    /** Visits makerworld.com to pass the Cloudflare check and collect session cookies. */
    private fun refreshSession() {
        val conn = URL("$SITE/en").openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Accept", "text/html")
        try {
            val code = conn.responseCode
            val body =
                (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()
                    ?.use { it.readText() } ?: ""
            if (body.contains("Just a moment")) {
                throw IOException("MakerWorld is blocking this network (Cloudflare check). Try mobile data or Wi-Fi and retry.")
            }
            val keep = LinkedHashMap<String, String>()
            conn.headerFields["Set-Cookie"]?.forEach { sc ->
                val pair = sc.substringBefore(';')
                val name = pair.substringBefore('=').trim()
                if (name.isNotBlank() && !keep.containsKey(name)) keep[name] = pair
            }
            cookieHeader = keep.values.joinToString("; ").takeIf { it.isNotBlank() }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Searches by scraping the SSR search page: MakerWorld's data APIs sit behind
     * Cloudflare/signed-request gates, but the Next.js HTML response embeds the
     * full result list in its flight payload.
     */

    /**
     * Keyword search: the gateway design search Bambu Handy uses
     * (`search-service/select/design2`, offset-paginated, works anonymously),
     * then the signed-in `design-service/design/search`, and the SSR scrape
     * (page 1 only) as the last resort.
     */
    fun search(
        q: String,
        page: Int = 1,
        token: String? = null,
    ): List<ModelListing> {
        runCatching { return designSearch(q, page, token) }
            .onFailure { android.util.Log.w("Makerworld", "design2 search failed", it) }
        if (!token.isNullOrBlank()) {
            runCatching { return searchApi(q, page, token) }
                .onFailure { android.util.Log.w("Makerworld", "search API failed, falling back to scrape", it) }
        }
        return if (page > 1) {
            emptyList()
        } else {
            scrape("$SITE/en/search/models?keyword=" + URLEncoder.encode(q, "UTF-8") + "&page=1", SEARCH_ENTRY)
        }
    }

    /** `search-service/select/design2` — Bambu Handy's design search; offset-paginated. */
    private fun designSearch(
        q: String,
        page: Int,
        token: String?,
    ): List<ModelListing> {
        val url =
            "$SEARCH_SERVICE/select/design2?keyword=" + URLEncoder.encode(q, "UTF-8") +
                "&offset=${(page - 1) * 30}&limit=30"
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        token?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException(
                    "MakerWorld search returned HTTP $code " + conn.errorStream?.bufferedReader()?.use { it.readText().take(200) },
                )
            }
            return parseDesignHits(conn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }

    private fun searchApi(
        q: String,
        page: Int,
        token: String,
    ): List<ModelListing> {
        val url =
            "$GATEWAY/design/search?keyword=" + URLEncoder.encode(q, "UTF-8") +
                "&sortValue=relevant&sortState=0&type=0&offset=${(page - 1) * 30}&limit=30"
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Authorization", "Bearer $token")
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("Bambu search returned HTTP $code")
            return parseDesignHits(conn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Popular feed: the gateway's Trending nav (offset-paginated, works
     * anonymously) that Bambu Handy browses; the scraped home-page "For You"
     * feed (page 1 only) as fallback.
     */
    fun popular(
        page: Int = 1,
        token: String? = null,
    ): List<ModelListing> {
        runCatching { return navFeed(page, token) }
            .onFailure { android.util.Log.w("Makerworld", "nav feed failed, falling back to scrape", it) }
        return if (page > 1) emptyList() else scrape("$SITE/en/", FORYOU_ENTRY)
    }

    private fun navFeed(
        page: Int,
        token: String?,
    ): List<ModelListing> {
        val url = "$SEARCH_SERVICE/select/design/nav?navKey=Trending&offset=${(page - 1) * 30}&limit=30"
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        token?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException(
                    "MakerWorld feed returned HTTP $code " + conn.errorStream?.bufferedReader()?.use { it.readText().take(200) },
                )
            }
            return parseDesignHits(conn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }

    /** Shared `{total, hits[]}` design-list shape of the Bambu gateway feeds. */
    private fun parseDesignHits(text: String): List<ModelListing> {
        val hits = JSONObject(text).optJSONArray("hits") ?: return emptyList()
        val out = ArrayList<ModelListing>(hits.length())
        for (i in 0 until hits.length()) {
            val o = hits.getJSONObject(i)
            val id = o.opt("id")?.toString()?.takeIf { it.isNotBlank() && it != "0" } ?: continue
            out.add(
                ModelListing(
                    source = ModelSource.MAKERWORLD.id,
                    id = id,
                    name = o.optString("title", "Untitled").ifBlank { "Untitled" },
                    author = o.optJSONObject("designCreator")?.optString("name", "")?.takeIf { it.isNotBlank() },
                    thumbnailUrl = o.optString("cover", "").takeIf { it.startsWith("http") },
                    downloads = o.optInt("downloadCount").takeIf { it > 0 },
                    customizable =
                        o.optBoolean("customizedByMakerLab", false) ||
                            o.optString("categoryByMakerLab", "").contains("Parametric", ignoreCase = true),
                ),
            )
        }
        return out
    }

    /** Design entry as embedded in the search results flight payload. */
    private val SEARCH_ENTRY =
        Regex(""""id":(\d+),"title":"([^"]*)","slug":"[^"]*","titleTranslated":"[^"]*","cover":"([^"]*)"""")

    /** Design entry nested under "design" in the home page's foryouData payload. */
    private val FORYOU_ENTRY =
        Regex(""""design":\{"id":(\d+),"designType":\d+,"title":"([^"]*)","slug":"[^"]*","titleTranslated":"[^"]*","cover":"([^"]*)"""")

    private fun scrape(
        url: String,
        entry: Regex,
    ): List<ModelListing> {
        if (cookieHeader == null) refreshSession()
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Accept", "text/html")
        cookieHeader?.let { conn.setRequestProperty("Cookie", it) }
        val html =
            try {
                val code = conn.responseCode
                if (code == 403) throw IOException("MakerWorld is blocking this network (Cloudflare check).")
                if (code !in 200..299) throw IOException("MakerWorld returned HTTP $code")
                conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
        if (html.contains("Just a moment")) {
            throw IOException("MakerWorld is blocking this network (Cloudflare check).")
        }
        dumpDir?.let { dir ->
            runCatching {
                dir.mkdirs()
                val name = "mw_" + url.substringAfter("/en/").substringBefore("?").replace('/', '_') + ".html"
                java.io.File(dir, name).writeText(html)
            }
        }
        val out = ArrayList<ModelListing>()
        android.util.Log.i(
            "MakerWorld",
            "scrape len=${html.length} marker=${html.indexOf("\"title\":\"")} matches=${entry.findAll(html).count()}",
        )
        for (m in entry.findAll(html)) {
            if (out.size >= 30) break
            val window = html.substring(m.range.last, minOf(m.range.last + 3000, html.length))
            val downloads =
                Regex(""""downloadCount":(\d+)""")
                    .find(window)
                    ?.groupValues
                    ?.get(1)
                    ?.toIntOrNull()
            val author =
                Regex(""""designCreator":\{"uid":\d+,"name":"([^"]*)"""")
                    .find(window)
                    ?.groupValues
                    ?.get(1)
                    ?.let { jsonUnescape(it) }
            val cover = jsonUnescape(m.groupValues[3])
            out.add(
                ModelListing(
                    source = ModelSource.MAKERWORLD.id,
                    id = m.groupValues[1],
                    name = jsonUnescape(m.groupValues[2]),
                    author = author,
                    thumbnailUrl = cover.takeIf { it.startsWith("http") },
                    downloads = downloads,
                ),
            )
        }
        return out
    }

    /** Model detail from the public Bambu cloud design-service API. */
    fun detail(
        listing: ModelListing,
        token: String = "",
    ): ModelDetail {
        val conn = URL("$GATEWAY/design/${listing.id}").openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Accept", "application/json")
        if (token.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $token")
        val d =
            try {
                val code = conn.responseCode
                if (code !in 200..299) throw IOException("MakerWorld detail returned HTTP $code")
                JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            } finally {
                conn.disconnect()
            }
        val modelId = d.optString("modelId", "")
        val files = ArrayList<ModelFile>()
        d.optJSONArray("instances")?.let { arr ->
            for (i in 0 until arr.length()) {
                val inst = arr.getJSONObject(i)
                val profileId = inst.optLong("profileId").takeIf { it > 0 } ?: continue
                val instanceId = inst.optLong("id").takeIf { it > 0 }
                val plateTitle = inst.optString("title", "plate ${i + 1}")
                val size =
                    inst
                        .optJSONObject("extention")
                        ?.optJSONObject("modelInfo")
                        ?.optJSONObject("f3mf")
                        ?.optLong("size")
                        ?.takeIf { it > 0 }
                files.add(
                    ModelFile(
                        name = d.optString("title", "model") + " - " + plateTitle + ".3mf",
                        // The instance id is what the f3mf endpoint wants (see downloadUrl); the old
                        // profile pair is kept for the rare instance that carries no id.
                        url =
                            instanceId?.let { "makerworld://instance/$it" }
                                ?: "makerworld://profile/$profileId/$modelId",
                        sizeBytes = size,
                    ),
                )
            }
        }
        val images = ArrayList<String>()
        d.optJSONObject("designExtension")?.optJSONArray("design_pictures")?.let { arr ->
            for (i in 0 until arr.length().coerceAtMost(12)) {
                val url = arr.getJSONObject(i).optString("url", "")
                if (url.startsWith("http")) images.add(url)
            }
        }
        if (images.isEmpty()) d.optString("coverUrl", "").takeIf { it.startsWith("http") }?.let { images.add(it) }
        val parametric = parseMakerworldParametric(listing.id, d)
        return ModelDetail(
            listing =
                listing.copy(
                    author =
                        d.optJSONObject("designCreator")?.optString("name", "")?.takeIf { it.isNotBlank() }
                            ?: listing.author,
                    downloads = d.optInt("downloadCount", listing.downloads ?: 0),
                    customizable = listing.customizable || parametric != null,
                ),
            description = stripHtml(d.optString("summary", "")),
            images = images,
            likes = d.optInt("collectionCount").takeIf { it > 0 },
            published = d.optString("createTime", "").take(10).takeIf { it.isNotBlank() },
            files = files,
            commentsTotal = d.optInt("commentCount", -1).takeIf { it >= 0 },
            parametric = parametric,
        )
    }

    /**
     * The model's comment thread in one request. The endpoint's `offset` is ignored (any
     * offset answers with the same newest-first comments, verified live), so paging it
     * with a small limit would show one page forever and "Load more" would only ever
     * re-fetch duplicates — the fetch always asks the native page ([MAX_COMMENT_PAGE]),
     * and the rows it serves become the thread's truth ([CommentPage.total]). A reply
     * also carries its parent inline in `commentReply`, so both the reply and that
     * parent become rows and the thread survives.
     */
    fun commentsPage(listing: ModelListing): CommentPage {
        val url = "$COMMENT_SERVICE/comment?designId=${listing.id}&limit=$MAX_COMMENT_PAGE&offset=0"
        val arr = getJson(url).optJSONArray("comments") ?: return CommentPage()
        val rows = ArrayList<Pair<ModelComment, String?>>(arr.length())
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val parent = o.optJSONObject("commentReply")?.toMakerworldComment()
            if (parent != null && seen.add(parent.id)) rows.add(parent to null)
            val comment = o.toMakerworldComment() ?: continue
            if (!seen.add(comment.id)) continue
            rows.add(comment to o.optLong("atCommentId").takeIf { it > 0 }?.toString())
        }

        // The response carries no count of its own, so the rows served are the truth —
        // they beat the model-row counter (design 3465138 counts 117 where its comment
        // service holds 47; see CommentPage).
        return CommentPage(rows, total = rows.size)
    }

    /** Maps a comment-service comment (or its inline `commentReply` parent) to [ModelComment]. */
    private fun JSONObject.toMakerworldComment(): ModelComment? {
        val id = optString("id", "").takeIf { it.isNotBlank() } ?: return null
        val text =
            optString("content", "")
                .trim()
                .ifBlank { optString("contentTranslated", "").trim() }
        if (text.isBlank()) return null
        val user = optJSONObject("user")
        val pics = ArrayList<String>()
        // The Bambu comment service answers `images` as a plain array of url strings
        // ("images": ["https://makerworld.bblmw.com/.../83e85dfa96718fbb.jpeg"]). Object
        // entries are accepted too, because reading only objects silently dropped every
        // photo the moment the shape turned out to be strings.
        optJSONArray("images")?.let { arr ->
            for (i in 0 until arr.length()) {
                (
                    arr.optString(i, "").takeIf { it.startsWith("http") }
                        ?: arr.optJSONObject(i)?.optString("url", "")?.takeIf { it.startsWith("http") }
                        ?: arr.optJSONObject(i)?.optString("fileUrl", "")?.takeIf { it.startsWith("http") }
                )?.let(pics::add)
            }
        }
        return ModelComment(
            id = id,
            author =
                user?.optString("name", "")?.takeIf { it.isNotBlank() }
                    ?: user?.optString("handle", "")?.takeIf { it.isNotBlank() }
                    ?: "Unknown",
            avatarUrl = user?.optString("avatar", "")?.takeIf { it.startsWith("http") },
            createdAt = optString("createTime", "").takeIf { it.isNotBlank() },
            text = text,
            images = pics,
            // Votes and answers are plain ints on the comment ("likeCount": 1, "replyCount": 1);
            // the earlier totalReactions guesses never matched, so cards showed no counts.
            likeCount =
                optInt("likeCount", -1).takeIf { it >= 0 }
                    ?: optInt("totalReactions", -1).takeIf { it >= 0 },
            replyCount = optInt("replyCount", -1).takeIf { it >= 0 },
        )
    }

    /**
     * Signs in to the Bambu cloud gateway (AES-encrypted password, like Bambu Studio).
     * Returns the access token (valid ~90 days).
     */
    data class BambuSession(
        val accessToken: String,
        val refreshToken: String = "",
        val uid: String = "",
    )

    class BambuVerificationRequired(
        message: String,
    ) : IOException(message)

    class BambuTfaRequired(
        val tfaKey: String,
        message: String,
    ) : IOException(message)

    class BambuCaptchaRequired(
        message: String,
    ) : IOException(message)

    fun bambuLogin(
        email: String,
        password: String,
    ): BambuSession {
        // The gateway accepts several password encodings depending on region/version;
        // try the documented ones in order, but stop immediately on CAPTCHA/WAF, MFA,
        // or definitive credential/rate-limit rejections so we never spam extra POSTs.
        var lastError = IOException("Bambu sign-in failed.")
        val attempts =
            buildList {
                add(JSONObject().put("account", email).put("password", password))
                bambuEncrypt(password, world.yemyat.slicepilot.BuildConfig.BAMBU_LOGIN_AES_KEY)?.let { enc ->
                    add(JSONObject().put("account", email).put("password", enc).put("encrypted", true))
                }
                bambuEncrypt(password, world.yemyat.slicepilot.BuildConfig.BAMBU_LOGIN_AES_KEY_ALT)?.let { enc ->
                    add(JSONObject().put("account", email).put("password", enc).put("encrypted", true))
                }
            }
        for (body in attempts) {
            try {
                return bambuLoginOnce(body)
            } catch (e: BambuVerificationRequired) {
                throw e
            } catch (e: BambuTfaRequired) {
                throw e
            } catch (e: BambuCaptchaRequired) {
                throw e
            } catch (e: IOException) {
                lastError = e
                if (isNonRetryableLoginError(e.message.orEmpty())) {
                    throw e
                }
            }
        }
        throw lastError
    }

    fun bambuLoginWithCode(
        email: String,
        code: String,
    ): BambuSession = bambuLoginOnce(JSONObject().put("account", email).put("code", code))

    fun bambuLoginWithTfa(
        tfaKey: String,
        tfaCode: String,
    ): BambuSession {
        val conn = URL("https://bambulab.com/api/sign-in/tfa").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.doOutput = true
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Accept", "application/json")
        val payload = JSONObject().put("tfaKey", tfaKey).put("tfaCode", tfaCode).toString()
        val httpCode: Int
        val cookies: List<String>
        val text =
            try {
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                httpCode = conn.responseCode
                cookies = conn.headerFields["Set-Cookie"].orEmpty() + conn.headerFields["set-cookie"].orEmpty()
                (if (httpCode in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()
                    ?.use { it.readText() } ?: ""
            } finally {
                conn.disconnect()
            }
        extractCookieValue(cookies, "token")?.let { cookieToken ->
            val refresh = extractCookieValue(cookies, "refreshToken").orEmpty()
            return BambuSession(accessToken = cookieToken, refreshToken = refresh)
        }
        return parseBambuLoginResponse(httpCode, text)
    }

    internal fun extractCookieValue(
        setCookieHeaders: List<String>,
        name: String,
    ): String? {
        val prefix = "$name="
        for (raw in setCookieHeaders) {
            val pair = raw.substringBefore(';').trim()
            if (pair.startsWith(prefix)) {
                val value = pair.removePrefix(prefix).trim()
                if (value.isNotEmpty()) return value
            }
        }
        return null
    }

    internal fun isCaptchaLikeError(
        httpCode: Int,
        loginType: String,
        errorText: String,
    ): Boolean {
        val lt = loginType.lowercase()
        if (lt.contains("captcha") || lt.contains("slider") || lt == "web") return true
        val lower = errorText.lowercase()
        val keywords =
            listOf(
                "captcha",
                "verify you are human",
                "human verification",
                "turnstile",
                "geetest",
                "slider",
                "cloudflare",
                "attention required",
                "security check",
                "robot",
                "challenge",
            )
        if (keywords.any { lower.contains(it) }) return true
        return httpCode == 403 || httpCode == 429
    }

    internal fun isNonRetryableLoginError(message: String): Boolean {
        val lower = message.lowercase()
        return listOf(
            "too many",
            "locked",
            "frozen",
            "suspended",
            "account does not exist",
            "user not found",
            "account not found",
            "not registered",
        ).any { lower.contains(it) }
    }

    internal fun parseBambuLoginResponse(
        httpCode: Int,
        rawText: String,
        encryptedAttempt: Boolean = false,
    ): BambuSession {
        val trimmed = rawText.trim()
        val json =
            try {
                if (trimmed.isEmpty()) throw org.json.JSONException("empty")
                JSONObject(trimmed)
            } catch (_: org.json.JSONException) {
                try {
                    android.util.Log.w("MakerWorld", "bambu login HTTP $httpCode: non-JSON response")
                } catch (_: RuntimeException) {}
                throw BambuCaptchaRequired("Bambu Lab requested a security check. Complete sign-in in the web view.")
            }
        val access = json.optString("accessToken", "").ifBlank { json.optString("token", "") }
        val loginType = json.optString("loginType", "")
        try {
            android.util.Log.i(
                "MakerWorld",
                "bambu login HTTP $httpCode (encrypted=$encryptedAttempt, token=${access.isNotBlank()}, loginType=$loginType)",
            )
        } catch (_: RuntimeException) {}
        if (access.isNotBlank()) {
            return BambuSession(
                accessToken = access,
                refreshToken = json.optString("refreshToken", ""),
                uid = json.optString("uidStr", "").ifBlank { json.optString("uid", "") },
            )
        }
        if (loginType.equals("verifyCode", ignoreCase = true)) {
            throw BambuVerificationRequired("A sign-in code was emailed to your address.")
        }
        if (loginType.equals("tfa", ignoreCase = true)) {
            val tfaKey = json.optString("tfaKey", "").trim()
            if (tfaKey.isNotBlank()) {
                throw BambuTfaRequired(tfaKey, "Enter the 6-digit code from your authenticator app.")
            }
            throw BambuCaptchaRequired("Two-factor sign-in requires completing verification in the web view.")
        }
        val errText =
            json.optString("error", "")
                .ifBlank { json.optString("message", "") }
                .ifBlank { json.optString("errorDescription", "") }
        if (isCaptchaLikeError(httpCode, loginType, errText)) {
            throw BambuCaptchaRequired("Bambu Lab requested a security check. Complete sign-in in the web view.")
        }
        throw IOException(
            errText.ifBlank { "Bambu sign-in failed. Check the email and password." },
        )
    }

    private fun bambuLoginOnce(body: JSONObject): BambuSession {
        val conn = URL("https://api.bambulab.com/v1/user-service/user/login").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.doOutput = true
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("x-bbl-language", "en-US")
        conn.setRequestProperty("x-bbl-region-global", "true")
        val httpCode: Int
        val text =
            try {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                httpCode = conn.responseCode
                (if (httpCode in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()
                    ?.use { it.readText() } ?: ""
            } finally {
                conn.disconnect()
            }
        return parseBambuLoginResponse(httpCode, text, body.optBoolean("encrypted", false))
    }

    /** AES-128-CBC with the Bambu gateway's configured key/IV (injected from `secrets/build.properties`). */
    private fun bambuEncrypt(
        password: String,
        keyStr: String,
        ivStr: String = world.yemyat.slicepilot.BuildConfig.BAMBU_LOGIN_AES_IV,
    ): String? {
        if (keyStr.isBlank() || ivStr.isBlank()) return null
        val key = javax.crypto.spec.SecretKeySpec(keyStr.toByteArray(Charsets.UTF_8), "AES")
        val iv = javax.crypto.spec.IvParameterSpec(ivStr.toByteArray(Charsets.UTF_8))
        val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS7Padding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key, iv)
        return android.util.Base64.encodeToString(
            cipher.doFinal(password.toByteArray(Charsets.UTF_8)),
            android.util.Base64.NO_WRAP,
        )
    }

    /** Resolves a plate (profile id) to a short-lived presigned 3MF URL. */
    fun downloadUrl(
        ref: String,
        token: String?,
    ): String {
        if (token.isNullOrBlank()) {
            throw IOException("Sign in with your Bambu Lab account below to download from MakerWorld.")
        }
        // Two reference forms, because MakerWorld moved the 3mf off the profile record:
        //   instance/{id} → design-service f3mf route: {"name":…, "url":"https://…bblmw.com/…
        //                   {uuid}.3mf?at=…&exp=…&key=…"} — the signed link the site itself uses.
        //   profile/{pid}/{modelId} → the older iot-service route (documented by OpenBambuAPI),
        //                   which now answers "url": "" for files in the newer layout. Reading only
        //                   that empty string is what made every searchable model fail with
        //                   "MakerWorld returned no download link for this file."
        val url =
            when {
                ref.startsWith("instance/") -> {
                    "$GATEWAY/instance/${ref.removePrefix("instance/")}/f3mf?type=download"
                }

                ref.startsWith("profile/") -> {
                    val parts = ref.removePrefix("profile/").split("/")
                    if (parts.size < 2) throw IOException("Bad MakerWorld file reference.")
                    "https://api.bambulab.com/v1/iot-service/api/user/profile/${parts[0]}" +
                        "?model_id=" + URLEncoder.encode(parts[1], "UTF-8")
                }

                else -> {
                    throw IOException("Bad MakerWorld file reference.")
                }
            }
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.setRequestProperty("x-bbl-language", "en-US")
        conn.setRequestProperty("x-bbl-region-global", "true")
        val text =
            try {
                val code = conn.responseCode
                when (code) {
                    401, 403 -> throw IOException("Sign in with your Bambu Lab account below to download from MakerWorld.")
                    in 200..299 -> conn.inputStream.bufferedReader().use { it.readText() }
                    else -> throw IOException("MakerWorld download returned HTTP $code")
                }
            } finally {
                conn.disconnect()
            }
        val json = JSONObject(text)
        return json.optString("url", "").takeIf { it.startsWith("http") }
            ?: throw IOException("MakerWorld returned no download link for this file.")
    }

    /** Decodes a JSON string literal body (handles \" \\ \n \uXXXX). */
    private fun jsonUnescape(s: String): String =
        try {
            org.json.JSONTokener("\"$s\"").nextValue() as String
        } catch (e: Exception) {
            s
        }
}

internal fun parseMakerworldParametric(
    designId: String,
    d: JSONObject,
): ParametricInfo? {
    val isParametric =
        d.optBoolean("customizedByMakerLab", false) ||
            d.optString("categoryByMakerLab", "").contains("Parametric", ignoreCase = true)
    if (!isParametric) return null

    val sourceFiles = mutableListOf<SourceFile>()
    d.optJSONObject("designExtension")?.optJSONArray("model_files")?.let { arr ->
        for (i in 0 until arr.length()) {
            val f = arr.getJSONObject(i)
            val type = f.optString("modelType", "")
            val unikey = f.optString("unikey", "")
            if ((type == "scad" || type == "f3d") && unikey.isNotBlank()) {
                val fusionObj = f.optJSONObject("fusionF3D")
                sourceFiles.add(
                    SourceFile(
                        modelName = f.optString("modelName", ""),
                        modelFileName = f.optString("modelFileName", ""),
                        unikey = unikey,
                        modelType = type,
                        modelUrl = f.optString("modelUrl", ""),
                        isProtected = f.optBoolean("protected", false),
                        dirName = f.optString("dirName", ""),
                        fusionParameters = fusionObj?.optString("parameters", "").orEmpty(),
                        fusionId = fusionObj?.optString("fusionId", "").orEmpty(),
                    ),
                )
            }
        }
    }
    if (sourceFiles.isEmpty()) return null

    // Prefer OpenSCAD files first when a design ships mixed types.
    val ordered = sourceFiles.sortedBy { if (it.modelType == "scad") 0 else 1 }
    val first = ordered.first()
    val site = "https://makerworld.com"
    val modeSuffix =
        when {
            first.modelType == "f3d" -> "&isFusion=true"
            first.isProtected -> "&protected=true"
            else -> ""
        }
    return ParametricInfo(
        designId = designId,
        unikey = first.unikey,
        modelType = first.modelType,
        modelName = first.modelName,
        modelUrl = first.modelUrl,
        customizerUrl =
            "$site/en/makerlab/parametricModelMaker?designId=$designId" +
                "&modelName=" + URLEncoder.encode(first.modelName, "UTF-8") +
                if (first.modelType == "f3d") {
                    "&unikey=${first.unikey}&isFusion=true"
                } else if (first.isProtected) {
                    "&protected=true"
                } else {
                    "&unikey=${first.unikey}"
                },
        mobileUrl =
            "$site/en/makerlab-app/parametricModelMaker/edit?designId=$designId" +
                "&unikey=${first.unikey}&local=en&source=model_page$modeSuffix",
        isProtected = first.isProtected,
        dirName = first.dirName,
        modelFileName = first.modelFileName,
        fusionParameters = first.fusionParameters,
        fusionId = first.fusionId,
        sourceFiles = ordered,
    )
}
