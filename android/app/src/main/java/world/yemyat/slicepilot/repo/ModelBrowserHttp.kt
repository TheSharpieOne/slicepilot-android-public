package world.yemyat.slicepilot.repo

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal const val USER_AGENT =
    "Mozilla/5.0 (Linux; Android 13) SlicePilot/1.0 AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"

// The Thingiverse app token (thingiverse.com/developers) comes from
// secrets/build.properties through BuildConfig.THINGIVERSE_TOKEN instead of living in
// source; a token entered in the app still overrides it, and an empty value leaves the
// source signed out. See ModelBrowser.thingiverseToken.
internal const val DEFAULT_THINGIVERSE_TOKEN =
    world.yemyat.slicepilot.BuildConfig.THINGIVERSE_TOKEN

private val MODEL_EXTENSIONS = listOf(".stl", ".3mf", ".zip")

internal fun isModelFile(name: String): Boolean {
    val lower = name.lowercase()
    return MODEL_EXTENSIONS.firstOrNull { lower.endsWith(it) } != null
}

internal fun extOf(name: String): String {
    val lower = name.lowercase()
    return MODEL_EXTENSIONS.firstOrNull { lower.endsWith(it) } ?: ".stl"
}

internal fun getJson(
    url: String,
    headers: Map<String, String> = emptyMap(),
): JSONObject {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.connectTimeout = 15_000
    conn.readTimeout = 20_000
    conn.instanceFollowRedirects = true
    conn.setRequestProperty("User-Agent", USER_AGENT)
    conn.setRequestProperty("Accept", "application/json")
    headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
    try {
        val code = conn.responseCode
        if (code == 401 || code == 403) {
            throw IOException("Access denied (HTTP $code). Check the API token.")
        }
        if (code == 429) throw IOException("Rate limited by the site. Try again in a minute.")
        if (code !in 200..299) throw IOException("HTTP $code from ${URL(url).host}")
        return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
    } finally {
        conn.disconnect()
    }
}

internal fun postJson(
    url: String,
    body: JSONObject,
    token: String? = null,
): JSONObject {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.requestMethod = "POST"
    conn.connectTimeout = 15_000
    conn.readTimeout = 20_000
    conn.doOutput = true
    conn.setRequestProperty("User-Agent", USER_AGENT)
    conn.setRequestProperty("Accept", "application/json")
    conn.setRequestProperty("Content-Type", "application/json")
    if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
    try {
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        android.util.Log.i("Nexprint", "POST $url -> HTTP $code")
        val text =
            (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()
                ?.use { it.readText() } ?: ""
        android.util.Log.i("Nexprint", "POST body=" + text.take(300))
        if (code == 401 || code == 403) throw IOException("Access denied (HTTP $code). Sign in again.")
        if (code !in 200..299) throw IOException("HTTP $code from ${URL(url).host}")
        return JSONObject(text)
    } finally {
        conn.disconnect()
    }
}

internal fun getJsonArray(
    url: String,
    headers: Map<String, String> = emptyMap(),
): org.json.JSONArray {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.connectTimeout = 15_000
    conn.readTimeout = 20_000
    conn.setRequestProperty("User-Agent", USER_AGENT)
    conn.setRequestProperty("Accept", "application/json")
    headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
    try {
        val code = conn.responseCode
        if (code !in 200..299) throw IOException("HTTP $code from ${URL(url).host}")
        return org.json.JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
    } finally {
        conn.disconnect()
    }
}

/** Picks the best render URL from a Thingiverse image `sizes` array. */
internal fun pickImageSize(sizes: org.json.JSONArray?): String? {
    if (sizes == null) return null
    val rank = mapOf("preview" to 3, "file" to 2, "thumb" to 1)
    var best: String? = null
    var bestScore = -1
    for (i in 0 until sizes.length()) {
        val s = sizes.optJSONObject(i) ?: continue
        val url = s.optString("url", "")
        if (!url.startsWith("http")) continue
        val typeScore = rank[s.optString("type", "")] ?: 0
        val sizeScore =
            when (s.optString("size", "")) {
                "large" -> 2
                "medium" -> 1
                else -> 0
            }
        val score = typeScore * 10 + sizeScore
        if (score > bestScore) {
            bestScore = score
            best = url
        }
    }
    return best
}

/**
 * Rebuilds threads from flat comment rows: every top-level comment in the source's own
 * order with its replies (oldest first) nested inside. A reply whose root is not in
 * [rows] is dropped, which only matters while a paginated list is still arriving.
 *
 * Roots keep the order [rows] lists them in rather than being sorted by date: Printables'
 * comment paging is not date-ordered (live: offset 10 served 2026 comments whose offset
 * 0 ended at 2025-05-12), so a date sort scattered each Load-more batch through the
 * middle of the list instead of appending new threads where the reader is looking.
 */
internal fun threadComments(rows: List<Pair<ModelComment, String?>>): List<ModelComment> {
    val repliesByParent = rows.filter { it.second != null }.groupBy { it.second }
    return rows
        .filter { it.second == null }
        .map { (top, _) ->
            top.copy(
                replies =
                    repliesByParent[top.id]
                        .orEmpty()
                        .map { it.first }
                        .sortedBy { it.createdAt.orEmpty() },
            )
        }
}


internal fun stripHtml(html: String): String =
    html
        .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("<hr\\s*/?>", RegexOption.IGNORE_CASE), "\n\n")
        .replace(Regex("<li[^>]*>", RegexOption.IGNORE_CASE), "• ")
        .replace(Regex("</(?:li|tr)>", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("</(?:p|div|h[1-6]|blockquote|pre|section|article|ul|ol|table)>", RegexOption.IGNORE_CASE), "\n\n")
        .replace(Regex("<[^>]+>"), "")
        .replace("&amp;", "&")
        // Non-breaking spaces arrive as &nbsp; (or &#160;/&#032;), and a double-escaped
        // &amp;nbsp; has just become &nbsp; after the pass above, so they are collapsed here
        // instead of rendering as literal "&nbsp;" runs in the description.
        .replace(Regex("&nbsp;|&#0*160;|&#0?32;", RegexOption.IGNORE_CASE), " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace(Regex("&quot;|&#0?34;", RegexOption.IGNORE_CASE), "\"")
        .replace(Regex("&apos;|&#0?39;", RegexOption.IGNORE_CASE), "'")
        .replace("\\n", "\n")
        .replace(Regex("^#{1,6}(?![0-9])[ \\t]*", RegexOption.MULTILINE), "") // Thingiverse writes markdown
        .replace(Regex("!\\[[^\\]]*]\\([^)]+\\)"), "") // images: no inline render
        .replace(Regex("\\[([^\\]]+)]\\(([^)]+)\\)"), "$1 ($2)") // keep the text, keep the url
        .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
        .replace(Regex("~~([^~]+)~~"), "$1")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()

