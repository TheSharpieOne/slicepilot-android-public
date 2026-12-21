package world.yemyat.slicepilot.model

import org.junit.Assert.assertEquals
import org.junit.Test

class SliceStageTextTest {
    @Test
    fun mapsEngineStagesToPhasesAndKeepsCounter() {
        assertEquals("Generating infill 136 / 150", SliceStageText.localize("Generating infill toolpath 136 / 150"))
        assertEquals("Generating G-code", SliceStageText.localize("Generating G-code: seam occlusion raycast"))
        assertEquals("Generating supports", SliceStageText.localize("Support: generate contact points"))
        assertEquals("Slicing model", SliceStageText.localize("Applying colour regions "))
        assertEquals("Moved model to fit the prime tower", SliceStageText.localize("Shifted model to fit prime tower"))
    }

    @Test
    fun passesUnknownTextThrough() {
        assertEquals("Something new", SliceStageText.localize("Something new"))
    }
}
