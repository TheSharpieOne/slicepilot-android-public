package world.yemyat.slicepilot.cloud

/**
 * Generates libslic3r INI overrides for OpenCentauri COSMOS (and Klipper/Moonraker) printers.
 *
 * Stock Elegoo Centauri machine profiles emit Elegoo-proprietary commands (`M729`, `M8213` on CC1;
 * `M6211`, `G180` on CC2) that intentionally trigger `action_emergency_stop()` in COSMOS
 * (`centauri-carbon-{1,2}/macros.cfg`). Replacing the machine start, end, layer-change, and
 * toolchange G-code with COSMOS macros (`PRINT_START`, `PRINT_END`, and AFC
 * `T<n> PURGE_LENGTH=[flush_length]`) prevents Klipper shutdowns on both single-filament and
 * CANVAS/AFC setups.
 */
object CosmosGcodeOverrides {
    /**
     * True when the selected printer/profile combination should use COSMOS Klipper macros instead
     * of stock Elegoo SDCP/MQTT machine G-code.
     */
    fun isCosmosTarget(
        protocol: PrinterProtocol?,
        printerModel: String,
        machineProfile: String,
    ): Boolean {
        if (protocol != PrinterProtocol.MOONRAKER) return false
        return printerModel.contains("cosmos", ignoreCase = true) ||
            printerModel.contains("centauri", ignoreCase = true) ||
            machineProfile.contains("centauri", ignoreCase = true)
    }

    /**
     * Build the Moonraker/COSMOS INI override snippet appended to libslic3r overrides.
     *
     * Always emits `exclude_object=1` for Moonraker printers (COSMOS disables Moonraker's
     * on-printer object processor to save RAM). For COSMOS targets, also overrides machine
     * start/end/layer/toolchange G-code and clears stock Elegoo `filament_start_gcode`
     * (`M106 P3` right after start can trigger `Timer too close` on COSMOS + CANVAS).
     */
    fun buildIniOverrides(
        isCosmos: Boolean,
        hasAfc: Boolean,
        multiColour: Boolean,
        dualSupport: Boolean,
        slots: List<PrintSlot> = emptyList(),
        filamentCount: Int = 1,
    ): String =
        buildString {
            appendLine("exclude_object=1")
            if (!isCosmos) return@buildString

            val useAfc = hasAfc || multiColour || dualSupport || slots.isNotEmpty()
            val validSlots = slots.filter { it.t >= 0 && it.trayId >= 0 }.sortedBy { it.t }
            val hasRemap = (multiColour || dualSupport) && validSlots.any { it.t != it.trayId }

            val initialToolExpr =
                when {
                    !multiColour && !dualSupport && validSlots.size == 1 ->
                        validSlots.first().trayId.toString()

                    hasRemap ->
                        buildConditionalExpr(
                            variable = "initial_no_support_extruder",
                            slots = validSlots,
                            valuePrefix = "",
                            fallback = "[initial_no_support_extruder]",
                        )

                    else -> "[initial_no_support_extruder]"
                }

            val startLines =
                listOf(
                    "M104 S0",
                    "M140 S0",
                    "SET_PRINT_STATS_INFO TOTAL_LAYER=[total_layer_count]",
                    "PRINT_START EXTRUDER={nozzle_temperature_initial_layer[initial_extruder]} BED=[bed_temperature_initial_layer_single] CHAMBER={chamber_temperature[initial_extruder]} TOOL=$initialToolExpr",
                    "{if enable_pressure_advance[initial_extruder] == \"true\"}",
                    "SET_PRESSURE_ADVANCE ADVANCE=[pressure_advance]",
                    "{endif}",
                    "SET_PRINT_STATS_INFO TOTAL_LAYER=[total_layer_count] CURRENT_LAYER=0",
                )
            appendLine("machine_start_gcode=${startLines.joinToString("\\n")}")
            appendLine("machine_end_gcode=PRINT_END")
            appendLine("layer_change_gcode=SET_PRINT_STATS_INFO TOTAL_LAYER=[total_layer_count] CURRENT_LAYER={layer_num+1}")
            appendLine("auto_toolchange_command=0")

            if (useAfc) {
                val nextToolCmd =
                    if (hasRemap) {
                        buildConditionalExpr(
                            variable = "next_extruder",
                            slots = validSlots,
                            valuePrefix = "T",
                            fallback = "T[next_extruder]",
                        )
                    } else {
                        "T[next_extruder]"
                    }
                val changeLines =
                    listOf(
                        "M106 S0",
                        "M106 P2 S0",
                        "$nextToolCmd PURGE_LENGTH=[flush_length]",
                    )
                appendLine("change_filament_gcode=${changeLines.joinToString("\\n")}")
                if (multiColour || dualSupport) {
                    appendLine("purge_in_prime_tower=0")
                }
            } else {
                appendLine("change_filament_gcode=M600")
            }

            // Clear Elegoo stock filament_start_gcode (which runs M106 P3 immediately after
            // PRINT_START and can trigger Kalico/Klipper "Timer too close" on COSMOS + CANVAS).
            val count = maxOf(1, filamentCount)
            val emptyFilaments = (0 until count).joinToString(";") { "\"\"" }
            appendLine("filament_start_gcode=$emptyFilaments")
        }

    private fun buildConditionalExpr(
        variable: String,
        slots: List<PrintSlot>,
        valuePrefix: String,
        fallback: String,
    ): String {
        if (slots.isEmpty()) return fallback
        val sb = StringBuilder()
        slots.forEachIndexed { idx, slot ->
            if (idx == 0) {
                sb.append("{if $variable == ${slot.t}}")
            } else {
                sb.append("{elsif $variable == ${slot.t}}")
            }
            sb.append(valuePrefix).append(slot.trayId)
        }
        sb.append("{else}").append(fallback).append("{endif}")
        return sb.toString()
    }
}
