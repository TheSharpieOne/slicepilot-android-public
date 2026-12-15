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

    @Test
    fun matrixOverrideCarriesOnlyEditedPairsAsCells() {
        val colours = listOf("#000000", "#fff242", "#FFFFFF")
        val pairs = mapOf("#000000>#FFF242" to 1200, "#FFFFFF>#000000" to 300, "#123456>#654321" to 50)
        // row = from, column = to; -1 = let the engine compute it; diagonal always -1.
        assertEquals(
            "flush_volumes_matrix=-1,1200,-1,-1,-1,-1,300,-1,-1\n",
            buildFlushMatrixOverride(colours, pairs),
        )
    }

    @Test
    fun matrixOverrideIsEmptyWhenNoPairAppliesOrSingleColour() {
        assertEquals("", buildFlushMatrixOverride(listOf("#000000", "#FFFFFF"), mapOf("#FF0000>#00FF00" to 900)))
        assertEquals("", buildFlushMatrixOverride(listOf("#000000"), mapOf("#000000>#000000" to 900)))
        assertEquals("", buildFlushMatrixOverride(listOf("#000000", "#FFFFFF"), emptyMap()))
    }

    @Test
    fun matrixOverrideClampsToEngineMaximum() {
        assertEquals(
            "flush_volumes_matrix=-1,20000,-1,-1\n",
            buildFlushMatrixOverride(listOf("#000000", "#FFFFFF"), mapOf("#000000>#FFFFFF" to 99999)),
        )
    }

    @Test
    fun pairKeyIsCaseAndHashInsensitive() {
        assertEquals("#000000>#FFF242", flushPairKey("000000", "#fff242"))
        assertEquals(null, flushPairKey("black", "#FFFFFF"))
    }

    @Test
    fun persistedPairsRoundTripAndDropJunk() {
        val raw = """{"#000000>#FFF242":1200,"bad":5,"#FFFFFF>#000000":-3,"#111111>#222222":"x"}"""
        assertEquals(mapOf("#000000>#FFF242" to 1200), decodeFlushPairs(raw))
        assertEquals(emptyMap<String, Int>(), decodeFlushPairs(null))
        assertEquals(emptyMap<String, Int>(), decodeFlushPairs("not json"))
    }
}
