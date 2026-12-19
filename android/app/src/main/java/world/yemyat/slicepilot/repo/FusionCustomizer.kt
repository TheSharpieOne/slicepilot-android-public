package world.yemyat.slicepilot.repo

import org.json.JSONObject
import java.util.Locale
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.floor

/**
 * Parses and serializes MakerWorld Fusion 360 (`.f3d`) parametric schemas from
 * `designExtension.model_files[].fusionF3D.parameters`.
 *
 * The raw payload is prefixed with `parametersObject:` and carries:
 * - `userParameters`: `{ name: { expression, unit, isFavorite } }`
 * - `allParameters`:  `{ name: { expression, unit, name, comment, isFavorite, min, max, step } }`
 */
object FusionCustomizer {
    data class Param(
        val name: String,
        val defaultValue: String,
        val unit: String,
        val comment: String,
        val min: Double?,
        val max: Double?,
        val step: Double?,
        val isInt: Boolean,
        val isString: Boolean,
    ) {
        val hasSlider: Boolean get() = !isString && min != null && max != null && max > min
    }

    /** Parses `fusionF3D.parameters` into editable [Param] entries (empty if unavailable/invalid). */
    fun parse(raw: String): List<Param> {
        val jsonText = raw.trim().removePrefix("parametersObject:").trim()
        if (!jsonText.startsWith("{")) return emptyList()
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return emptyList()
        val all = root.optJSONObject("allParameters")
        val user = root.optJSONObject("userParameters")
        val source = if (all != null && all.length() > 0) all else user ?: return emptyList()

        // Prefer favorite/user parameter order when available, then any remaining entries.
        val keys = LinkedHashSet<String>()
        user?.keys()?.forEach { if (source.has(it)) keys.add(it) }
        source.keys().forEach { keys.add(it) }

        val out = ArrayList<Param>(keys.size)
        for (key in keys) {
            val obj = source.optJSONObject(key) ?: continue
            val fallback = user?.optJSONObject(key)
            val name = obj.optString("name", key).ifBlank { key }
            val unit = obj.optString("unit", fallback?.optString("unit", "").orEmpty()).trim()
            val comment = obj.optString("comment", "").trim()
            val rawExpr = obj.optString("expression", fallback?.optString("expression", "").orEmpty()).trim()
            val stripped = stripUnit(rawExpr, unit)
            val isQuoted =
                stripped.length >= 2 &&
                    ((stripped.startsWith('"') && stripped.endsWith('"')) ||
                        (stripped.startsWith('\'') && stripped.endsWith('\'')))
            val num = if (isQuoted) null else stripped.toDoubleOrNull()
            val min = obj.optDouble("min").takeIf { !it.isNaN() }
            val max = obj.optDouble("max").takeIf { !it.isNaN() }
            val step = obj.optDouble("step").takeIf { !it.isNaN() && it > 0.0 }?.let(::abs)
            val isString = isQuoted || num == null
            val isInt =
                !isString &&
                    isWhole(num!!) &&
                    (step == null || isWhole(step)) &&
                    (min == null || isWhole(min)) &&
                    (max == null || isWhole(max))
            val value =
                when {
                    isQuoted -> stripped.substring(1, stripped.length - 1)
                    num != null -> formatNumber(num, isInt)
                    else -> stripped
                }
            out.add(
                Param(
                    name = name,
                    defaultValue = value,
                    unit = unit,
                    comment = comment,
                    min = min,
                    max = max,
                    step = step,
                    isInt = isInt,
                    isString = isString,
                ),
            )
        }
        return out
    }

    /**
     * Serializes parameter values into MakerWorld's `POST creation-service/fusion/stl`
     * `parameters` JSON string: keys sorted alphabetically, numeric expressions as JSON
     * numbers (whole numbers without `.0`), and strings wrapped in single quotes —
     * matching MakerWorld's web client verbatim.
     */
    fun toParametersJson(
        params: List<Param>,
        values: Map<String, String>,
    ): String {
        val sorted = TreeMap<String, Any>()
        for (p in params) {
            val raw = (values[p.name] ?: p.defaultValue).trim()
            if (p.isString) {
                val unquoted =
                    if (raw.length >= 2 &&
                        ((raw.startsWith('"') && raw.endsWith('"')) ||
                            (raw.startsWith('\'') && raw.endsWith('\'')))
                    ) {
                        raw.substring(1, raw.length - 1)
                    } else {
                        raw
                    }
                sorted[p.name] = "'$unquoted'"
            } else {
                val stripped = stripUnit(raw, p.unit)
                val num = stripped.toDoubleOrNull() ?: stripUnit(p.defaultValue, p.unit).toDoubleOrNull()
                if (num != null) {
                    sorted[p.name] = if (isWhole(num)) num.toLong() else num
                } else {
                    sorted[p.name] = "'$stripped'"
                }
            }
        }
        // Build directly from the sorted TreeMap so key order stays strictly alphabetical
        // across both Android's org.json and JVM test runtimes (matching MakerWorld's cache key).
        val sb = StringBuilder("{")
        var first = true
        for ((k, v) in sorted) {
            if (!first) sb.append(',')
            first = false
            sb.append(JSONObject.quote(k)).append(':')
            when (v) {
                is Number -> sb.append(v.toString())
                is Boolean -> sb.append(v.toString())
                else -> sb.append(JSONObject.quote(v.toString()))
            }
        }
        sb.append('}')
        return sb.toString()
    }

    internal fun stripUnit(
        expression: String,
        unit: String,
    ): String {
        val trimmed = expression.trim()
        if (unit.isBlank()) return trimmed
        val pattern = Regex("""\s*${Regex.escape(unit)}\s*$""", RegexOption.IGNORE_CASE)
        return trimmed.replace(pattern, "").trim()
    }

    private fun isWhole(v: Double): Boolean = abs(v - floor(v + 1e-9)) < 1e-6

    internal fun formatNumber(
        v: Double,
        isInt: Boolean,
    ): String =
        if (isInt || isWhole(v)) {
            kotlin.math.round(v).toLong().toString()
        } else {
            String.format(Locale.US, "%.4f", v).trimEnd('0').trimEnd('.')
        }
}
