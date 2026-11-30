package world.yemyat.slicepilot.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FastFloatParserTest {
    @Test
    fun parsesStandardDecimals() {
        assertEquals(0f, FastFloatParser.parseOrNull("0")!!, 0f)
        assertEquals(0f, FastFloatParser.parseOrNull("-0.0")!!, 0f)
        assertEquals(123.456f, FastFloatParser.parseOrNull("123.456")!!, 1e-5f)
        assertEquals(-0.025f, FastFloatParser.parseOrNull("-0.025")!!, 1e-6f)
        assertEquals(42f, FastFloatParser.parseOrNull("+42")!!, 0f)
        assertEquals(0.5f, FastFloatParser.parseOrNull(".5")!!, 1e-6f)
        assertEquals(-0.5f, FastFloatParser.parseOrNull("-.5")!!, 1e-6f)
        assertEquals(5f, FastFloatParser.parseOrNull("5.")!!, 0f)
        assertEquals(12.34f, FastFloatParser.parseOrNull("  12.34\t ")!!, 1e-5f)
        assertEquals(0.0000123f, FastFloatParser.parseOrNull("0.0000123")!!, 1e-9f)
    }

    @Test
    fun parsesScientificAndHighPrecision() {
        assertEquals(1.5e-4f, FastFloatParser.parseOrNull("1.5e-4")!!, 1e-8f)
        assertEquals(-2.5e3f, FastFloatParser.parseOrNull("-2.5E+3")!!, 1e-3f)
        assertEquals(1e2f, FastFloatParser.parseOrNull("1e2")!!, 0f)
        assertEquals(
            123.45678901234567f,
            FastFloatParser.parseOrNull("123.4567890123456789")!!,
            1e-4f,
        )
    }

    @Test
    fun parsesSubrangesWithoutAllocatingSubstring() {
        val line = "G1 X125.75 Y-42.125 E0.04512 F3000"
        assertEquals(125.75f, FastFloatParser.parseOrNaN(line, 4, 10), 1e-5f)
        assertEquals(-42.125f, FastFloatParser.parseOrNaN(line, 12, 19), 1e-5f)
        assertEquals(0.04512f, FastFloatParser.parseOrNaN(line, 21, 28), 1e-6f)
    }

    @Test
    fun rejectsMalformedNonFiniteAndHugeTokens() {
        val invalid =
            listOf(
                "",
                "   ",
                ".",
                "-",
                "+",
                "-.",
                "e5",
                ".e5",
                "1.2.3",
                "1e",
                "1e+",
                "1e-",
                "12abc",
                "NaN",
                "Infinity",
                "-Infinity",
                "1e500",
                "1".repeat(100_000) + "Z",
            )
        for (s in invalid) {
            assertNull("Expected null for ${s.take(24)}", FastFloatParser.parseOrNull(s))
            assertTrue("Expected NaN for ${s.take(24)}", FastFloatParser.parseOrNaN(s).isNaN())
        }
    }
}
