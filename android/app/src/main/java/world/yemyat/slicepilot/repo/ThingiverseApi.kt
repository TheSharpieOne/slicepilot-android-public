package world.yemyat.slicepilot.repo

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R

/** Thingiverse REST API (official, requires a user-supplied app token). */
internal object ThingiverseApi {
    private const val BASE = "https://api.thingiverse.com"

    private fun auth(token: String) = mapOf("Authorization" to "Bearer $token")

    private fun thumbnail(o: JSONObject): String? {
        o
            .optJSONObject("preview_image")
            ?.optJSONObject("default_file")
            ?.optString("url", "")
            ?.takeIf { it.startsWith("http") }
            ?.let { return it }
        o
            .optString("preview_image", "")
            .takeIf { it.startsWith("http") }
            ?.let { return it }
        return o
            .optJSONObject("thumbnail")
            ?.optString("default", "")
            ?.takeIf { it.isNotBlank() && it != "null" && it.startsWith("http") }
    }

    private fun listing(o: JSONObject): ModelListing? {
        if (!o.has("id")) return null
        return ModelListing(
            source = ModelSource.THINGIVERSE.id,
            id = o.getString("id"),
            name = o.optString("name", AppStrings.get(R.string.cl_untitled_model)),
            author = o.optJSONObject("creator")?.optString("name", "")?.takeIf { it.isNotBlank() },
            thumbnailUrl = thumbnail(o),
            downloads = if (o.has("download_count")) o.optInt("download_count") else null,
        )
    }

    fun search(
        q: String,
        token: String,
        page: Int = 1,
    ): List<ModelListing> {
        // NOTE: /search?q=... is accepted but ignored (always returns the same generic list);
        // the term must go in the path.
        val term = URLEncoder.encode(q, "UTF-8").replace("+", "%20")
        val url =
            "$BASE/search/$term?type=things&per_page=30&page=$page&access_token=" +
                URLEncoder.encode(token, "UTF-8")
        val json = getJson(url, auth(token))
        val hits = json.optJSONArray("hits") ?: return emptyList()
        val out = ArrayList<ModelListing>(hits.length())
        for (i in 0 until hits.length()) {
            listing(hits.getJSONObject(i))?.let { out.add(it) }
        }
        return out
    }

    /** Popular things (the site's home feed). */
    fun popular(
        token: String,
        page: Int = 1,
    ): List<ModelListing> {
        val url =
            "$BASE/popular?per_page=30&page=$page&access_token=" +
                URLEncoder.encode(token, "UTF-8")
        val arr = getJsonArray(url, auth(token))
        val out = ArrayList<ModelListing>(arr.length())
        for (i in 0 until arr.length()) {
            listing(arr.getJSONObject(i))?.let { out.add(it) }
        }
        return out
    }

    fun detail(
        listing: ModelListing,
        token: String,
    ): ModelDetail {
        val tok = URLEncoder.encode(token, "UTF-8")
        val thing = getJson("$BASE/things/${listing.id}?access_token=$tok", auth(token))

        // Files live at /things/{id}/files; /things/{id} has no files array.
        val files = ArrayList<ModelFile>()
        try {
            val arr =
                getJsonArray(
                    "$BASE/things/${listing.id}/files?connection_type=stl,3mf&access_token=$tok",
                    auth(token),
                )
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val name = o.optString("name", "")
                val downloadUrl = o.optString("download_url", "")
                if (name.isBlank() || downloadUrl.isBlank() || !isModelFile(name)) continue
                files.add(
                    ModelFile(
                        name = if (name.lowercase().endsWith(extOf(name))) name else name + extOf(name),
                        url = downloadUrl + "?access_token=" + tok,
                        sizeBytes = if (o.has("size")) o.optLong("size") else null,
                    ),
                )
            }
        } catch (_: Exception) {
        }

        // Gallery images live at /things/{id}/images.
        val images = ArrayList<String>()
        try {
            val arr = getJsonArray("$BASE/things/${listing.id}/images?access_token=$tok", auth(token))
            for (i in 0 until arr.length().coerceAtMost(12)) {
                val best = pickImageSize(arr.getJSONObject(i).optJSONArray("sizes"))
                if (best != null) images.add(best)
            }
        } catch (_: Exception) {
        }
        if (images.isEmpty()) {
            listOfNotNull(thumbnail(thing), listing.thumbnailUrl).distinct().forEach { images.add(it) }
        }
        val description =
            listOf(
                thing.optString("description", ""),
                thing.optString("details", ""),
            ).filter { it.isNotBlank() }.joinToString("\n\n") { stripHtml(it) }
        return ModelDetail(
            listing =
                listing.copy(
                    author =
                        thing.optJSONObject("creator")?.optString("name", "")?.takeIf { it.isNotBlank() }
                            ?: listing.author,
                    downloads = if (thing.has("download_count")) thing.optInt("download_count") else listing.downloads,
                ),
            description = description,
            images = images,
            likes = if (thing.has("like_count")) thing.optInt("like_count") else null,
            // The new API schema names this "added" (an ISO timestamp); "date" never appears,
            // so reading it left every Thingiverse detail without a publish date.
            published =
                listOf(
                    thing.optString("date", ""),
                    thing.optString("added", ""),
                    thing.optString("created_at", ""),
                ).firstOrNull { it.isNotBlank() }?.take(10)?.takeIf { it.isNotBlank() },
            files = files,
            // The two counts differ by design (V29: comment_count 932 vs root_comment_count
            // 608, matching its 608 root comments exactly): the UI advertises top-level
            // comments like every other source, so prefer the root count and fall back to
            // the combined one where the API predates it.
            commentsTotal =
                if (thing.has("root_comment_count")) {
                    thing.optInt("root_comment_count")
                } else if (thing.has("comment_count")) {
                    thing.optInt("comment_count")
                } else {
                    null
                },
        )
    }

    /**
     * Every comment row of a thing, each paired with its parent id. One request returns
     * the whole thread list (the endpoint ignores paging: 1.9 MB for 1 017 comments),
     * and deleted or empty rows are skipped. Thread the result with [threadComments].
     */
    fun flatComments(
        listing: ModelListing,
        token: String,
    ): CommentPage {
        val url = "$BASE/things/${listing.id}/comments?access_token=" + URLEncoder.encode(token, "UTF-8")
        val arr =
            try {
                getJsonArray(url, auth(token))
            } catch (_: Exception) {
                return CommentPage()
            }
        val flat = ArrayList<Pair<ModelComment, String?>>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val id = o.optString("id", "").takeIf { it.isNotBlank() } ?: continue
            if (o.optBoolean("is_deleted")) continue
            val body = o.optString("body", "").trim()
            if (body.isBlank()) continue
            val user = o.optJSONObject("user")
            val parentId =
                if (o.optBoolean("is_root_comment", true)) {
                    null
                } else {
                    o.optString("parent_id", "").takeIf { it.isNotBlank() }
                }
            flat.add(
                ModelComment(
                    id = id,
                    author = user?.optString("name", "").orEmpty().takeIf { it.isNotBlank() } ?: AppStrings.get(R.string.cl_unknown_author),
                    avatarUrl = user?.optString("thumbnail", "")?.takeIf { it.startsWith("http") },
                    createdAt = o.optString("added", "").takeIf { it.isNotBlank() },
                    text = body,
                ) to parentId,
            )
        }
        return CommentPage(flat)
    }
}
