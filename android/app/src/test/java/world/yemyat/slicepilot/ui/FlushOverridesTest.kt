package world.yemyat.slicepilot.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class FlushOverridesTest {
    @Test
    fun raisedMultiplierIsWrittenForFilamentSwaps() {
        assertEquals("flush_multiplier=1.50\n", buildFlushOverrides(1.5f, swapsFilament = true))
    }

    @Test
    fun nothingIsWrittenWithoutSwapsOrAtDefault() {
        assertEquals("", buildFlushOverrides(2.0f, swapsFilament = false))
        assertEquals("", buildFlushOverrides(null, swapsFilament = true))
        assertEquals("", buildFlushOverrides(1.0f, swapsFilament = true))
    }

    @Test
    fun multiplierIsClampedToLadderTop() {
        assertEquals("flush_multiplier=3.00\n", buildFlushOverrides(9f, swapsFilament = true))
    }

    @Test
    fun decimalPointSurvivesCommaLocales() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("flush_multiplier=1.25\n", buildFlushOverrides(1.25f, swapsFilament = true))
        } finally {
            Locale.setDefault(previous)
        }
    }
}
