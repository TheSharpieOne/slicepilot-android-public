package world.yemyat.slicepilot.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import world.yemyat.slicepilot.repo.CustomSlicePreset
import world.yemyat.slicepilot.repo.CustomSlicePresetStore

class TemperatureOverridesTest {

    @Test
    fun nullTemperaturesEmitNoOverrides() {
        assertEquals("", buildTemperatureOverrides(nozzleTemp = null, bedTemp = null))
    }

    @Test
    fun singleFilamentEmitsNozzleAndAllPlateBedTemps() {
        val ini = buildTemperatureOverrides(nozzleTemp = 215, bedTemp = 65, filamentCount = 1)
        assertTrue(ini.contains("nozzle_temperature=215\n"))
        assertTrue(ini.contains("nozzle_temperature_initial_layer=215\n"))
        assertTrue(ini.contains("textured_plate_temp=65\n"))
        assertTrue(ini.contains("textured_plate_temp_initial_layer=65\n"))
        assertTrue(ini.contains("hot_plate_temp=65\n"))
        assertTrue(ini.contains("hot_plate_temp_initial_layer=65\n"))
        assertTrue(ini.contains("cool_plate_temp=65\n"))
        assertTrue(ini.contains("cool_plate_temp_initial_layer=65\n"))
        assertTrue(ini.contains("eng_plate_temp=65\n"))
        assertTrue(ini.contains("eng_plate_temp_initial_layer=65\n"))
    }

    @Test
    fun multiFilamentRepeatsValuesForEverySlot() {
        val ini = buildTemperatureOverrides(nozzleTemp = 235, bedTemp = 80, filamentCount = 4)
        assertTrue(ini.contains("nozzle_temperature=235,235,235,235\n"))
        assertTrue(ini.contains("nozzle_temperature_initial_layer=235,235,235,235\n"))
        assertTrue(ini.contains("textured_plate_temp=80,80,80,80\n"))
        assertTrue(ini.contains("hot_plate_temp_initial_layer=80,80,80,80\n"))
    }

    @Test
    fun clampsOutOfRangeValuesAndAllowsZeroBedTemp() {
        val low = buildTemperatureOverrides(nozzleTemp = 100, bedTemp = 0, filamentCount = 1)
        assertTrue(low.contains("nozzle_temperature=$NOZZLE_TEMP_MIN\n"))
        assertTrue(low.contains("textured_plate_temp=0\n"))

        val high = buildTemperatureOverrides(nozzleTemp = 999, bedTemp = 250, filamentCount = 1)
        assertTrue(high.contains("nozzle_temperature=$NOZZLE_TEMP_MAX\n"))
        assertTrue(high.contains("textured_plate_temp=$BED_TEMP_MAX\n"))
    }

    @Test
    fun advancedSummaryReportsCustomNozzleAndBedTemps() {
        assertEquals(
            "2 overrides · Nozzle 215°C · Bed 65°C",
            advancedSummary(SliceConfig(nozzleTemp = 215, bedTemp = 65)),
        )
        assertEquals(
            "1 override · Bed off",
            advancedSummary(SliceConfig(bedTemp = 0)),
        )
    }

    @Test
    fun customSlicePresetRoundTripsTemperatureOverrides() {
        val cfg = SliceConfig(nozzleTemp = 245, bedTemp = 85)
        val preset = CustomSlicePreset.fromConfig("PETG hot", cfg, id = "p1", createdAt = 100L)
        assertTrue(preset.matches(cfg))
        assertFalse(preset.matches(cfg.copy(nozzleTemp = 240)))

        val encoded = CustomSlicePresetStore.encode(listOf(preset))
        val decoded = CustomSlicePresetStore.decode(encoded).single()
        assertEquals(245, decoded.nozzleTemp)
        assertEquals(85, decoded.bedTemp)

        val applied = decoded.applyTo(SliceConfig())
        assertEquals(245, applied.nozzleTemp)
        assertEquals(85, applied.bedTemp)
    }
}
