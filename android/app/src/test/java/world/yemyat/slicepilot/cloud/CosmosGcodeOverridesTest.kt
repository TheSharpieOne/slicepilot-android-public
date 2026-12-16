package world.yemyat.slicepilot.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CosmosGcodeOverridesTest {
    @Test
    fun isCosmosTargetMatchesCosmosAndCentauriOnMoonrakerOnly() {
        assertTrue(
            CosmosGcodeOverrides.isCosmosTarget(
                protocol = PrinterProtocol.MOONRAKER,
                printerModel = "Centauri Carbon (COSMOS)",
                machineProfile = "Elegoo Centauri Carbon 0.4 nozzle",
            ),
        )
        assertTrue(
            CosmosGcodeOverrides.isCosmosTarget(
                protocol = PrinterProtocol.MOONRAKER,
                printerModel = "Klipper (Moonraker)",
                machineProfile = "Elegoo Centauri Carbon 0.4 nozzle",
            ),
        )
        assertFalse(
            CosmosGcodeOverrides.isCosmosTarget(
                protocol = PrinterProtocol.CC1_SDCP,
                printerModel = "Centauri Carbon",
                machineProfile = "Elegoo Centauri Carbon 0.4 nozzle",
            ),
        )
        assertFalse(
            CosmosGcodeOverrides.isCosmosTarget(
                protocol = PrinterProtocol.MOONRAKER,
                printerModel = "Klipper (Moonraker)",
                machineProfile = "Voron 2.4 0.4 nozzle",
            ),
        )
    }

    @Test
    fun singleFilamentCosmosReplacesElegooEmergencyStopMacros() {
        val ini =
            CosmosGcodeOverrides.buildIniOverrides(
                isCosmos = true,
                hasAfc = false,
                multiColour = false,
                dualSupport = false,
                slots = emptyList(),
                filamentCount = 1,
            )
        assertTrue(ini.contains("exclude_object=1"))
        assertTrue(ini.contains("machine_start_gcode=M104 S0\\nM140 S0\\n"))
        assertTrue(ini.contains("PRINT_START EXTRUDER={nozzle_temperature_initial_layer[initial_extruder]} BED=[bed_temperature_initial_layer_single] CHAMBER={chamber_temperature[initial_extruder]} TOOL=[initial_no_support_extruder]"))
        assertTrue(ini.contains("machine_end_gcode=PRINT_END"))
        assertTrue(ini.contains("change_filament_gcode=M600"))
        assertTrue(ini.contains("filament_start_gcode=\"\""))
        assertFalse(ini.contains("M729"))
        assertFalse(ini.contains("M8213"))
        assertFalse(ini.contains("M6211"))
        assertFalse(ini.contains("G180"))
    }

    @Test
    fun cosmosCanvasSingleColourPassesSelectedSlotAsTool() {
        val ini =
            CosmosGcodeOverrides.buildIniOverrides(
                isCosmos = true,
                hasAfc = true,
                multiColour = false,
                dualSupport = false,
                slots = listOf(PrintSlot(t = 0, canvasId = 0, trayId = 2)),
                filamentCount = 1,
            )
        assertTrue(ini.contains("TOOL=2"))
        assertTrue(ini.contains("change_filament_gcode=M106 S0\\nM106 P2 S0\\nT[next_extruder] PURGE_LENGTH=[flush_length]"))
    }

    @Test
    fun cosmosCanvasMultiColourWithSlotRemapEmitsConditionalTools() {
        val ini =
            CosmosGcodeOverrides.buildIniOverrides(
                isCosmos = true,
                hasAfc = true,
                multiColour = true,
                dualSupport = false,
                slots = listOf(
                    PrintSlot(t = 0, canvasId = 0, trayId = 2),
                    PrintSlot(t = 1, canvasId = 0, trayId = 0),
                ),
                filamentCount = 2,
            )
        assertTrue(ini.contains("TOOL={if initial_no_support_extruder == 0}2{elsif initial_no_support_extruder == 1}0{else}[initial_no_support_extruder]{endif}"))
        assertTrue(ini.contains("{if next_extruder == 0}T2{elsif next_extruder == 1}T0{else}T[next_extruder]{endif} PURGE_LENGTH=[flush_length]"))
        assertTrue(ini.contains("purge_in_prime_tower=0"))
        assertTrue(ini.contains("filament_start_gcode=\"\";\"\""))
    }

    @Test
    fun nonCosmosMoonrakerOnlyEmitsExcludeObject() {
        val ini =
            CosmosGcodeOverrides.buildIniOverrides(
                isCosmos = false,
                hasAfc = false,
                multiColour = false,
                dualSupport = false,
            )
        assertEquals("exclude_object=1\n", ini)
    }
}
