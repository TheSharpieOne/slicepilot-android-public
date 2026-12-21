package world.yemyat.slicepilot.repo

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R

/** Nexprint (nexprint.com, by Elegoo) gateway API. */
internal object NexprintApi {
    private const val BASE = "https://www.nexprint.com/gateway/api/v1/model-library-server"

    /** Nexprint returns HTTP 200 with an envelope: code 0 = ok, 401 = not logged in. */
    private fun getData(
        url: String,
        token: String? = null,
    ): JSONObject {
        val headers = if (token != null) mapOf("Authorization" to "Bearer $token") else emptyMap()
        val json = getJson(url, headers)
        when (val code = json.optInt("code", -1)) {
            0 -> {
                return when (val data = json.opt("data")) {
                    is JSONObject -> data
                    is org.json.JSONArray -> JSONObject().put("list", data)
                    is String -> JSONObject().put("url", data)
                    else -> JSONObject()
                }
            }

            401 -> {
                throw IOException(AppStrings.get(R.string.cl_nexprint_sign_in_to_download))
            }

            else -> {
                throw IOException(json.optString("msg", "Nexprint error (code $code)"))
            }
        }
    }

    fun search(
        q: String,
        page: Int = 1,
    ): List<ModelListing> {
        val url =
            "$BASE/model-base-info/search?keyword=" + URLEncoder.encode(q, "UTF-8") +
                "&pageNo=$page&pageSize=30"
        return parseList(getData(url))
    }

    /** Empty keyword returns the site's front-page (popular) model list. */
    fun popular(page: Int = 1): List<ModelListing> {
        val url = "$BASE/model-base-info/search?keyword=&pageNo=$page&pageSize=30"
        return parseList(getData(url))
    }

    private fun parseList(data: JSONObject): List<ModelListing> {
        val list = data.getJSONObject("pageResult").getJSONArray("list")
        val out = ArrayList<ModelListing>(list.length())
        for (i in 0 until list.length()) {
            val o = list.getJSONObject(i)
            if (!o.has("id")) continue
            out.add(
                ModelListing(
                    source = ModelSource.NEXPRINT.id,
                    id = o.getString("id"),
                    name = o.optString("modelName", AppStrings.get(R.string.cl_untitled_model)),
                    author = o.optString("authorName", "").takeIf { it.isNotBlank() },
                    thumbnailUrl = o.optString("coverImgUrl", "").takeIf { it.isNotBlank() },
                    downloads =
                        o
                            .optJSONObject("statistics")
                            ?.takeIf { it.has("staticsModelDownloadCount") }
                            ?.optInt("staticsModelDownloadCount"),
                ),
            )
        }
        return out
    }

    fun detail(
        listing: ModelListing,
        token: String? = null,
    ): ModelDetail {
        val d = getData("$BASE/model-base-info/get?id=${listing.id}", token)
        val files = ArrayList<ModelFile>()
        val seenFiles = HashSet<String>()
        d.optJSONArray("modelFileList")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val name = o.optString("fileName", "")
                val fileId = o.optLong("fileId").takeIf { it > 0 } ?: continue
                if (name.isBlank() || !isModelFile(name)) continue
                if (!seenFiles.add(fileId.toString())) continue // API lists files more than once
                files.add(
                    ModelFile(
                        name = name,
                        url = "nexprint://file/$fileId/${listing.id}",
                        sizeBytes = if (o.has("fileSize")) o.optLong("fileSize") else null,
                    ),
                )
            }
        }
        val images = ArrayList<String>()
        d.optJSONArray("modelPicList")?.let { arr ->
            for (i in 0 until arr.length().coerceAtMost(12)) {
                val url = arr.getJSONObject(i).optString("fileUrl", "")
                if (url.startsWith("http")) images.add(url)
            }
        }
        if (images.isEmpty()) {
            d.optString("coverImgUrl", "").takeIf { it.startsWith("http") }?.let { images.add(it) }
        }
        val stats = d.optJSONObject("statistics")
        val published =
            d.optLong("publishTime").takeIf { it > 0 }?.let {
                java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(it))
            }
        return ModelDetail(
            listing =
                listing.copy(
                    author = d.optString("authorName", "").takeIf { it.isNotBlank() } ?: listing.author,
                    downloads =
                        stats
                            ?.takeIf { it.has("staticsModelDownloadCount") }
                            ?.optInt("staticsModelDownloadCount") ?: listing.downloads,
                ),
            description = stripHtml(d.optString("modelDetail", "")),
            images = images,
            likes = stats?.takeIf { it.has("staticsModelFavoriteCount") }?.optInt("staticsModelFavoriteCount"),
            published = published,
            files = files,
            commentsTotal = stats?.takeIf { it.has("staticsModelCommentCount") }?.optInt("staticsModelCommentCount"),
        )
    }

    /**
     * Every comment on a model in one body — `library/model-comment/commentTree` answers
     * anonymously and nests replies under each node's `children`, so the body arrives
     * already threaded; each node's own `parentId` feeds the shared tree builder.
     */

    /**
     * [token] is the signed-in Elegoo account token: without it the comment service answers
     * for public models only, so an account with the model in its library sees an empty
     * thread where the site counts comments. Same gateway and same bearer as the download
     * url above.
     */
    fun flatComments(
        listing: ModelListing,
        token: String? = null,
    ): CommentPage {
        val data =
            getData("$BASE/library/model-comment/commentTree?modelId=${listing.id}&sortRule=2", token)
        val rows = ArrayList<Pair<ModelComment, String?>>()
        val seen = HashSet<String>()

        fun walk(nodes: org.json.JSONArray?) {
            if (nodes == null) return
            for (i in 0 until nodes.length()) {
                val node = nodes.optJSONObject(i) ?: continue
                val info = node.optJSONObject("info")
                // optString renders a JSON null as the *string* "null", and Nexprint leaves
                // replyCommentId null on every root comment: without the "null" guard each
                // comment looked like a reply, threadComments found no root to hang them on,
                // and a model the site counts at 6 rendered "No comments yet".
                val parentId =
                    node.optLong("parentId").takeIf { it > 0 }?.toString()
                        ?: info
                            ?.optString("replyCommentId", "")
                            ?.takeIf { it.isNotBlank() && it != "0" && it != "null" }
                info?.toNexprintComment()?.let { if (seen.add(it.id)) rows.add(it to parentId) }
                walk(node.optJSONArray("children"))
            }
        }
        walk(data.optJSONArray("treeList"))
        val page = CommentPage(rows, data.optInt("total", -1).takeIf { it >= 0 })
        android.util.Log.i(
            "Nexprint",
            "commentTree model=${listing.id} total=${page.total} rows=${page.rows.size} " +
                "roots=${page.rows.count { it.second == null }} " +
                "replyRows=${page.rows.count { it.second != null}}",
        )
        return page
    }

    /** Maps a `ModelCommentRespVO`; Nexprint stamps time in epoch millis, not ISO text. */
    private fun JSONObject.toNexprintComment(): ModelComment? {
        val id = optString("id", "").takeIf { it.isNotBlank() } ?: return null
        // `content` is null whenever the comment isn't in the reader's language: the text the
        // site shows lives in curLanguageContent, whose `content` holds the translation and
        // `originalContent` the author's own words. "Dragon - Dragon" counts 6 comments while
        // only 4 carry a plain `content`, so the rest vanished from the list.
        val cur = optJSONObject("curLanguageContent")
        val text =
            listOf(
                optString("content", ""),
                cur?.optString("content", "").orEmpty(),
                cur?.optString("originalContent", "").orEmpty(),
            ).firstOrNull { it.isNotBlank() }
                ?.trim() ?: return null
        val user = optJSONObject("userInfo")
        val pics = ArrayList<String>()
        optJSONArray("picList")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr
                    .optJSONObject(i)
                    ?.optString("fileUrl", "")
                    ?.takeIf { it.startsWith("http") }
                    ?.let(pics::add)
            }
        }
        return ModelComment(
            id = id,
            author =
                user?.optString("nickname", "")?.takeIf { it.isNotBlank() }
                    ?: user?.optString("userId", "")?.takeIf { it.isNotBlank() }
                    ?: AppStrings.get(R.string.cl_unknown_author),
            avatarUrl = user?.optString("avatarUrl", "")?.takeIf { it.startsWith("http") },
            createdAt =
                optLong("createTime").takeIf { it > 0 }?.let {
                    java.text
                        .SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
                        .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
                        .format(java.util.Date(it))
                },
            text = text,
            images = pics,
            likeCount = optInt("likeCount", -1).takeIf { it >= 0 },
            replyCount = optInt("commentCount", -1).takeIf { it >= 0 },
        )
    }

    /** Resolves a file id to a temporary direct download URL. Requires a logged-in Elegoo account. */
    fun presignedDownloadUrl(
        fileId: String,
        modelId: String,
        token: String?,
    ): String {
        if (token.isNullOrBlank()) {
            throw IOException(AppStrings.get(R.string.cl_nexprint_sign_in_to_download))
        }
        val fileInfo =
            JSONObject()
                .put("fileId", fileId)
                .put("type", "2") // 2 = MODEL_FILE
                .put("bizId", modelId)
        val body = JSONObject().put("fileInfoList", org.json.JSONArray().put(fileInfo))
        val json = postJson("$BASE/common/presigned-download-url", body, token)
        when (val code = json.optInt("code", -1)) {
            0 -> {}

            401 -> {
                throw IOException(AppStrings.get(R.string.cl_nexprint_sign_in_to_download))
            }

            else -> {
                throw IOException(json.optString("msg", "Nexprint error (code $code)"))
            }
        }
        val files = json.optJSONObject("data")?.optJSONArray("fileInfoList")
        for (i in 0 until (files?.length() ?: 0)) {
            files
                ?.optJSONObject(i)
                ?.optString("resultUrl", "")
                ?.takeIf { it.startsWith("http") }
                ?.let { return it }
        }
        android.util.Log.w("Nexprint", "presigned response contained no download url (code=${json.optInt("code", -1)})")
        throw IOException(AppStrings.get(R.string.cl_nexprint_no_download_link))
    }
}
