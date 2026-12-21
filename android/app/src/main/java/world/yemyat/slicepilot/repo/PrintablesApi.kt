package world.yemyat.slicepilot.repo

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R

/** Printables.com GraphQL API (unofficial, used by the site's own frontend). */
internal object PrintablesApi {
    private const val ENDPOINT = "https://api.printables.com/graphql/"

    /**
     * The Prusa Account bearer sent on every call, empty until someone signs in (repo/PrintablesAuth).
     * Set by `ModelBrowser`, the way `MakerworldApi.dumpDir` is handed to that API: the token changes
     * while the app runs, and threading an argument through five call sites that mostly ignore it is noise.
     *
     * It matters for one call in particular: `getDownloadLink` answers
     * `{"ok":false,"errors":[{"field":"non_field_error","messages":["turnstile_verification_failed"]}]}`
     * to an anonymous request, because Printables moved that mutation behind a Cloudflare Turnstile
     * proof - the bearer from the account that owns the model is the other proof the endpoint accepts.
     */
    @Volatile var accessToken: String = ""

    /**
     * Asked for a replacement when the API refuses [accessToken] (`401 Token is invalid`), with the
     * token it refused; returns the bearer to retry with, or "" to retry anonymously. Prusa tokens
     * are short-lived, and the API rejects a stale bearer outright instead of treating the call as
     * anonymous - so without this, a sign-in left to expire took search, the home feed, detail and
     * comments down with it (HTTP 401 on every call), not just downloads.
     */
    @Volatile var onTokenRejected: ((rejected: String) -> String)? = null

    private fun headers(token: String): Map<String, String> =
        buildMap {
            put("Content-Type", "application/json")
            put("Origin", "https://www.printables.com")
            put("Referer", "https://www.printables.com/")
            if (token.isNotBlank()) put("Authorization", "Bearer $token")
        }

    private fun post(
        operation: String,
        query: String,
        variables: JSONObject,
    ): JSONObject {
        val body =
            JSONObject()
                .put("operationName", operation)
                .put("query", query)
                .put("variables", variables)
                .toString()
                .toByteArray(Charsets.UTF_8)
        val token = accessToken
        var (code, text) = send(body, token)
        if (code == HttpURLConnection.HTTP_UNAUTHORIZED && token.isNotBlank()) {
            val retryWith = onTokenRejected?.invoke(token) ?: ""
            if (retryWith != token) send(body, retryWith).let { code = it.first; text = it.second }
        }
        if (code !in 200..299 || text == null) throw IOException("Printables returned HTTP $code")
        val json = JSONObject(text)
        json.optJSONArray("errors")?.takeIf { it.length() > 0 }?.let {
            throw IOException("Printables: ${it.getJSONObject(0).optString("message", "query failed")}")
        }
        return json.getJSONObject("data")
    }

    /** One POST to the endpoint; the body is read only on success. */
    private fun send(
        body: ByteArray,
        token: String,
    ): Pair<Int, String?> {
        val conn = URL(ENDPOINT).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.doOutput = true
        headers(token).forEach { (k, v) -> conn.setRequestProperty(k, v) }
        conn.setRequestProperty("User-Agent", USER_AGENT)
        try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (code !in 200..299) return code to null
            return code to conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    /** Media-relative path to absolute URL; already-absolute URLs pass through. */
    private fun mediaUrl(path: String?): String? =
        path
            ?.takeIf { it.isNotBlank() && it != "null" }
            ?.let { if (it.startsWith("http")) it else "https://media.printables.com/" + it.trimStart('/') }

    /**
     * One page of the model's comments. `comments(limit:, offset:)` is the only paging
     * the field offers (no cursor, and the REST form of it 404s), and its offset counts
     * root comments only — replies ride inside each root comment's `replies` field, never
     * as rows of the field itself — so [CommentPage.nextOffset] continues after the roots
     * this page held, and [flatComments] expands both kinds of row.
     */
    fun commentsPage(
        listing: ModelListing,
        offset: Int,
        limit: Int,
    ): CommentPage {
        val query =
            """
            query PrintComments(${'$'}id: ID!, ${'$'}off: Int!, ${'$'}limit: Int!) {
              print(id: ${'$'}id) {
                id
                comments(limit: ${'$'}limit, offset: ${'$'}off) {
                  id text created
                  author { publicUsername avatarFilePath }
                  parent { id }
                  images { filePath }
                  replies { id text created author { publicUsername avatarFilePath } images { filePath } }
                }
                __typename
              }
            }
            """.trimIndent()
        val print =
            post("PrintComments", query, JSONObject().put("id", listing.id).put("off", offset).put("limit", limit))
                .getJSONObject("print")
        val arr = print.optJSONArray("comments")
        return CommentPage(
            flatComments(arr),
            nextOffset = arr?.let { offset + it.length() },
        )
    }

    /** Comment rows of a `comments` array in the source's order, each paired with its
     * parent id (null for a top-level comment). A root comment's nested `replies` become
     * rows too, paired with the root's id — threadComments nests them back into the
     * thread. */
    private fun flatComments(arr: org.json.JSONArray?): List<Pair<ModelComment, String?>> {
        if (arr == null) return emptyList()
        val flat = ArrayList<Pair<ModelComment, String?>>(arr.length())

        fun row(
            o: JSONObject,
            inheritedParentId: String?,
        ): Pair<ModelComment, String?>? {
            val id = o.optString("id", "").takeIf { it.isNotBlank() } ?: return null
            val text = o.optString("text", "").trim()
            val author = o.optJSONObject("author")
            val pics = ArrayList<String>()
            o.optJSONArray("images")?.let { imgs ->
                for (j in 0 until imgs.length()) {
                    mediaUrl(imgs.optJSONObject(j)?.optString("filePath"))?.let(pics::add)
                }
            }
            // Text-less comments with attached photos (the site's photo-only reviews)
            // stay as image rows: dropping them would hide their root and orphan every
            // reply under it. Only entries with neither text nor photos are skipped.
            if (text.isEmpty() && pics.isEmpty()) return null
            return ModelComment(
                id = id,
                author = author?.optString("publicUsername", "").orEmpty().takeIf { it.isNotBlank() } ?: AppStrings.get(R.string.cl_unknown_author),
                avatarUrl = mediaUrl(author?.optString("avatarFilePath")),
                createdAt = o.optString("created", "").takeIf { it.isNotBlank() },
                text = text,
                images = pics,
            ) to (o.optJSONObject("parent")?.optString("id", "")?.takeIf { it.isNotBlank() } ?: inheritedParentId)
        }

        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            row(o, null)?.let(flat::add)
            // Replies nest only under roots; the API echoes nothing here for a reply row.
            o.optJSONArray("replies")?.let { rs ->
                for (j in 0 until rs.length()) {
                    row(rs.optJSONObject(j) ?: continue, o.optString("id", "").takeIf { it.isNotBlank() })
                        ?.let(flat::add)
                }
            }
        }
        return flat
    }

    fun search(
        q: String,
        page: Int = 1,
    ): List<ModelListing> = querySearch(q, "best_match", page)

    /** Popular prints (empty query + popularity ordering), used for the home feed. */
    fun popular(page: Int = 1): List<ModelListing> = querySearch("", "popular", page)

    private fun querySearch(
        q: String,
        ordering: String,
        page: Int = 1,
    ): List<ModelListing> {
        val query =
            """
            query SearchModels(${'$'}q: String!, ${'$'}off: Int!) {
              result: searchPrints2(query: ${'$'}q, printType: print, limit: 30, ordering: $ordering, offset: ${'$'}off) {
                items {
                  id name slug downloadCount
                  user { publicUsername }
                  image { filePath }
                  __typename
                }
              }
            }
            """.trimIndent()
        val data = post("SearchModels", query, JSONObject().put("q", q).put("off", (page - 1) * 30))
        val items = data.getJSONObject("result").getJSONArray("items")
        val out = ArrayList<ModelListing>(items.length())
        for (i in 0 until items.length()) {
            val o = items.getJSONObject(i)
            val image =
                o
                    .optString("image", "")
                    .takeIf { it.isNotBlank() && it != "null" }
                    ?.let { JSONObject(it) }
                    .let { img ->
                        val path = img?.optString("filePath")?.takeIf { it.isNotBlank() }
                        if (path != null) "https://media.printables.com/$path" else null
                    }
            out.add(
                ModelListing(
                    source = ModelSource.PRINTABLES.id,
                    id = o.getString("id"),
                    name = o.optString("name", AppStrings.get(R.string.cl_untitled_model)),
                    author = o.optJSONObject("user")?.optString("publicUsername", "")?.takeIf { it.isNotBlank() },
                    thumbnailUrl = image,
                    downloads = if (o.has("downloadCount")) o.optInt("downloadCount") else null,
                ),
            )
        }
        return out
    }

    fun detail(listing: ModelListing): ModelDetail {
        val query =
            """
            query PrintDetail(${'$'}id: ID!) {
              print(id: ${'$'}id) {
                id name summary likesCount downloadCount datePublished
                user { publicUsername }
                images { filePath rotation }
                stls { id name fileSize }
                slas { id name fileSize }
                commentCount
                __typename
              }
            }
            """.trimIndent()
        val print = post("PrintDetail", query, JSONObject().put("id", listing.id)).getJSONObject("print")
        val images = ArrayList<String>()
        print.optJSONArray("images")?.let { arr ->
            for (i in 0 until arr.length()) {
                val path = arr.getJSONObject(i).optString("filePath", "")
                if (path.isNotBlank()) images.add("https://media.printables.com/" + path.trimStart('/'))
            }
        }
        val files = ArrayList<ModelFile>()
        for ((key, type) in listOf("stls" to "stl", "slas" to "sla")) {
            val arr = print.optJSONArray(key) ?: continue
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val name = o.optString("name", "")
                val fileId = o.optString("id", "")
                if (name.isBlank() || fileId.isBlank() || !isModelFile(name)) continue
                // Resolved to a temporary direct URL via getDownloadLink when downloading.
                files.add(
                    ModelFile(
                        name = name,
                        url = "printables://file/${listing.id}/$fileId/$type",
                        sizeBytes = if (o.has("fileSize")) o.optLong("fileSize") else null,
                    ),
                )
            }
        }
        return ModelDetail(
            listing =
                listing.copy(
                    author =
                        print.optJSONObject("user")?.optString("publicUsername", "")?.takeIf { it.isNotBlank() }
                            ?: listing.author,
                    downloads = if (print.has("downloadCount")) print.optInt("downloadCount") else listing.downloads,
                ),
            description = print.optString("summary", "").trim(),
            images = images,
            likes = if (print.has("likesCount")) print.optInt("likesCount") else null,
            published = print.optString("datePublished", "").take(10).takeIf { it.isNotBlank() },
            files = files,
            commentsTotal = print.optInt("commentCount", -1).takeIf { it >= 0 },
        )
    }

    /** Resolves the temporary (24 h) direct download link for one model file. */
    fun downloadLink(
        printId: String,
        fileId: String,
        fileType: String,
    ): String {
        val mutation =
            """
            mutation GetDownloadLink(${'$'}id: ID!, ${'$'}modelId: ID!, ${'$'}fileType: DownloadFileTypeEnum!, ${'$'}source: DownloadSourceEnum!, ${'$'}turnstileToken: String, ${'$'}turnstileError: String) {
              getDownloadLink(
                id: ${'$'}id,
                printId: ${'$'}modelId,
                fileType: ${'$'}fileType,
                source: ${'$'}source,
                turnstileToken: ${'$'}turnstileToken,
                turnstileError: ${'$'}turnstileError,
              ) {
                ok
                errors { field messages }
                output { link }
                __typename
              }
            }
            """.trimIndent()
        val vars =
            JSONObject()
                .put("id", fileId)
                .put("modelId", printId)
                .put("fileType", fileType)
                .put("source", "model_detail")
        val res = post("GetDownloadLink", mutation, vars).getJSONObject("getDownloadLink")
        val link = res.optJSONObject("output")?.optString("link", "").orEmpty()
        if (!res.optBoolean("ok") || link.isBlank()) {
            val msg =
                res
                    .optJSONArray("errors")
                    ?.optJSONObject(0)
                    ?.optJSONArray("messages")
                    ?.optString(0)
            throw IOException(msg?.takeIf { it.isNotBlank() } ?: AppStrings.get(R.string.cl_printables_no_download_link))
        }
        return link
    }
}
