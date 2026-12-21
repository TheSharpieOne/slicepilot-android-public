package world.yemyat.slicepilot

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Localized strings for code that has no [Context] of its own (cloud/repo clients, validators,
 * catalogs). [init] runs from every process entry point (MainActivity, the foreground services,
 * AppViewModel) with the application context.
 *
 * Plain JVM unit tests never call [init]; there the English `res/values/strings.xml` of the module
 * is read directly so message assertions keep working.
 */
object AppStrings {
    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        if (appContext == null) appContext = context.applicationContext ?: context
    }

    fun get(
        @StringRes id: Int,
        vararg args: Any?,
    ): String {
        val ctx = appContext
        if (ctx != null) return if (args.isEmpty()) ctx.getString(id) else ctx.getString(id, *args)
        val raw = JvmFallback.string(id) ?: return ""
        return if (args.isEmpty()) raw else String.format(Locale.US, raw, *args)
    }

    fun plural(
        @PluralsRes id: Int,
        count: Int,
        vararg args: Any?,
    ): String {
        val ctx = appContext
        if (ctx != null) return ctx.resources.getQuantityString(id, count, *args)
        val raw = JvmFallback.plural(id, count) ?: return ""
        return String.format(Locale.US, raw, *args)
    }

    /** English-only resolver for JVM unit tests (no Android resources on the classpath). */
    private object JvmFallback {
        private val strings = HashMap<String, String>()
        private val plurals = HashMap<String, Map<String, String>>()

        init {
            runCatching {
                val file = File("src/main/res/values/strings.xml")
                if (file.isFile) {
                    val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
                    val s = doc.getElementsByTagName("string")
                    for (i in 0 until s.length) {
                        val el = s.item(i) as org.w3c.dom.Element
                        strings[el.getAttribute("name")] = unescape(el.textContent)
                    }
                    val p = doc.getElementsByTagName("plurals")
                    for (i in 0 until p.length) {
                        val el = p.item(i) as org.w3c.dom.Element
                        val items = el.getElementsByTagName("item")
                        val m = HashMap<String, String>()
                        for (j in 0 until items.length) {
                            val it = items.item(j) as org.w3c.dom.Element
                            m[it.getAttribute("quantity")] = unescape(it.textContent)
                        }
                        plurals[el.getAttribute("name")] = m
                    }
                }
            }
        }

        private fun nameOf(
            cls: Class<*>,
            id: Int,
        ): String? =
            runCatching {
                cls.fields.firstOrNull { it.type == Int::class.javaPrimitiveType && it.getInt(null) == id }?.name
            }.getOrNull()

        fun string(id: Int): String? = nameOf(R.string::class.java, id)?.let { strings[it] }

        private val pluralsClass: Class<*>? =
            runCatching { Class.forName("world.yemyat.slicepilot.R\$plurals") }.getOrNull()

        fun plural(
            id: Int,
            count: Int,
        ): String? {
            val cls = pluralsClass ?: return null
            val m = nameOf(cls, id)?.let { plurals[it] } ?: return null
            return (if (count == 1) m["one"] else m["other"]) ?: m["other"]
        }

        private fun unescape(s: String): String {
            var t = s
            if (t.length >= 2 && t.startsWith('"') && t.endsWith('"')) t = t.substring(1, t.length - 1)
            return t.replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n").replace("\\@", "@")
        }
    }
}
