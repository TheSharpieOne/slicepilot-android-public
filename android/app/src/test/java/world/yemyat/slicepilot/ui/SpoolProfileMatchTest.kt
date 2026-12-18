package world.yemyat.slicepilot.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import world.yemyat.slicepilot.cloud.LoadedTray

class SpoolProfileMatchTest {
    private val cc2 =
        listOf(
            "Elegoo PLA @EC2",
            "Elegoo PETG @EC2",
            "Elegoo PETG HF @EC2",
            "Elegoo PETG PRO @EC2",
            "Elegoo Rapid PETG @EC2",
            "Elegoo PETG-CF @EC2",
            "Elegoo ASA @EC2",
        )

    @Test
    fun `spool named Rapid PETG gets the Rapid PETG preset`() {
        assertEquals("Elegoo Rapid PETG @EC2", MultiColourMapping.matchTrayPreset(cc2, "Rapid PETG", "PETG"))
        assertEquals("Elegoo Rapid PETG @EC2", MultiColourMapping.matchTrayPreset(cc2, "ELEGOO Rapid PETG", "PETG"))
    }

    @Test
    fun `brand-only or type-only names fall back to the type`() {
        assertEquals("Elegoo PETG @EC2", MultiColourMapping.matchTrayPreset(cc2, "ELEGOO", "PETG"))
        assertEquals("Elegoo PETG @EC2", MultiColourMapping.matchTrayPreset(cc2, "PETG", "PETG"))
        assertEquals("Elegoo PETG @EC2", MultiColourMapping.matchTrayPreset(cc2, "", "PETG"))
    }

    @Test
    fun `profile options list the spool's family first and keep the rest`() {
        val opts = MultiColourMapping.presetsForType(cc2, "PETG")
        assertEquals(cc2.size, opts.size)
        assertEquals(
            listOf("Elegoo PETG @EC2", "Elegoo PETG HF @EC2", "Elegoo PETG PRO @EC2", "Elegoo Rapid PETG @EC2", "Elegoo PETG-CF @EC2"),
            opts.take(5),
        )
        assertEquals(cc2, MultiColourMapping.presetsForType(cc2, ""))
    }

    @Test
    fun `spool option key does not change with the picked profile`() {
        val a = MaterialOption("PETG", "Elegoo PETG @EC2", "#FFFFFF", 1, 0, spoolType = "PETG")
        val b = a.copy(profile = "Elegoo Rapid PETG @EC2")
        assertEquals(a.key, b.key)
        val single = MaterialOption("PETG", "Elegoo PETG @EC2", "#FFFFFF", spoolType = "PETG")
        assertEquals(single.key, single.copy(profile = "Elegoo Rapid PETG @EC2").key)
    }

    private val trays =
        listOf(
            LoadedTray(0, "PETG", "PETG", "#FFFFFF", 0),
            LoadedTray(1, "Rapid PETG", "PETG", "#000000", 0),
        )
    private val model =
        listOf(
            ModelFilament(0, "PETG", "#FFFFFF"),
            ModelFilament(1, "PETG", "#000000"),
        )

    @Test
    fun `multi-colour uses the spool name, then the user's pick`() {
        val auto = MultiColourMapping.resolveAssignments(model, trays, cc2)
        assertEquals("Elegoo PETG @EC2", auto[0].preset)
        assertEquals("Elegoo Rapid PETG @EC2", auto[1].preset)

        val picked =
            MultiColourMapping.resolveAssignments(model, trays, cc2) { t ->
                if (t.trayId == 0) "Elegoo PETG HF @EC2" else null
            }
        assertEquals("Elegoo PETG HF @EC2", picked[0].preset)
        assertEquals("Elegoo Rapid PETG @EC2", picked[1].preset)
    }

    @Test
    fun `a pick this printer cannot slice with is ignored`() {
        val res = MultiColourMapping.resolveAssignments(model, trays, cc2) { "Bambu PETG HF @BBL X1C" }
        assertEquals("Elegoo PETG @EC2", res[0].preset)
    }
}
