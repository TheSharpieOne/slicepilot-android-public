package world.yemyat.slicepilot.model

/**
 * Zero-regex, zero-JNI ASCII float parser for hot loops (G-code, 3MF, STL, OBJ).
 *
 * Kotlin's `String.toFloatOrNull()` pre-screens every call through `ScreenFloatValueRegEx`,
 * which calls `java.util.regex.Matcher.matches()` -> native ICU `icu::RegexMatcher` ->
 * `UVector64::expandCapacity`. Calling it millions of times per file (or on long/malformed
 * tokens) hammers Android's Scudo allocator, causing native `SIGABRT` (`scudo::reportMapError`)
 * and main-thread `scudo::HybridMutex::lockSlow()` ANRs.
 *
 * This parser scans ASCII digits directly with zero object allocations for standard decimal
 * numbers, and falls back to pure-Java `java.lang.Float.parseFloat` (no regex, no JNI) only
 * for exponent notation or very high-precision numbers after validating bounded ASCII syntax.
 */
object FastFloatParser {
    private const val MAX_TOKEN_LEN = 64

    private val POW10 =
        doubleArrayOf(
            1e0, 1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7, 1e8, 1e9,
            1e10, 1e11, 1e12, 1e13, 1e14, 1e15, 1e16, 1e17, 1e18,
        )

    fun parseOrNull(
        s: CharSequence,
        start: Int = 0,
        end: Int = s.length,
    ): Float? {
        val v = parseOrNaN(s, start, end)
        return if (v.isNaN()) null else v
    }

    /**
     * Parses a finite ASCII floating-point number from `s[start until end]`.
     * Returns [Float.NaN] if invalid, empty, non-finite, or longer than [MAX_TOKEN_LEN].
     */
    fun parseOrNaN(
        s: CharSequence,
        start: Int = 0,
        end: Int = s.length,
    ): Float {
        var i = start
        var hi = end
        while (i < hi && s[i] <= ' ') i++
        while (hi > i && s[hi - 1] <= ' ') hi--
        val len = hi - i
        if (len <= 0 || len > MAX_TOKEN_LEN) return Float.NaN

        val tokStart = i
        var negative = false
        val first = s[i]
        if (first == '-') {
            negative = true
            i++
        } else if (first == '+') {
            i++
        }
        if (i >= hi) return Float.NaN

        var mantissa = 0L
        var digits = 0
        var anyDigit = false
        var fracDigits = 0
        var seenDot = false
        var needsFallback = false

        while (i < hi) {
            val c = s[i]
            if (c in '0'..'9') {
                anyDigit = true
                val d = c - '0'
                if (digits == 0 && d == 0) {
                    // Leading zero doesn't consume mantissa precision.
                    if (seenDot) fracDigits++
                } else {
                    digits++
                    if (digits <= 15) {
                        mantissa = mantissa * 10L + d
                    } else {
                        needsFallback = true
                    }
                    if (seenDot) fracDigits++
                }
                i++
            } else if (c == '.' && !seenDot) {
                seenDot = true
                i++
            } else if (c == 'e' || c == 'E') {
                if (!anyDigit) return Float.NaN
                needsFallback = true
                // Validate exponent syntax before falling back to Float.parseFloat.
                i++
                if (i < hi && (s[i] == '+' || s[i] == '-')) i++
                var expDigits = 0
                while (i < hi && s[i] in '0'..'9') {
                    expDigits++
                    i++
                }
                if (expDigits == 0 || i != hi) return Float.NaN
                break
            } else {
                return Float.NaN
            }
        }

        if (!anyDigit) return Float.NaN

        if (!needsFallback && fracDigits < POW10.size) {
            val value =
                if (mantissa == 0L) {
                    if (negative) -0.0f else 0.0f
                } else {
                    val d = if (fracDigits == 0) mantissa.toDouble() else mantissa.toDouble() / POW10[fracDigits]
                    val signed = if (negative) -d else d
                    signed.toFloat()
                }
            return if (value.isFinite()) value else Float.NaN
        }

        // Pure-Java FloatingDecimal fallback for exponent notation or >15 digits (no regex/ICU).
        return try {
            val v = java.lang.Float.parseFloat(s.subSequence(tokStart, hi).toString())
            if (v.isFinite()) v else Float.NaN
        } catch (_: NumberFormatException) {
            Float.NaN
        }
    }
}
