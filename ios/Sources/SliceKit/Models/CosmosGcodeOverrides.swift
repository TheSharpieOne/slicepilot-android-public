//
//  CosmosGcodeOverrides.swift
//  SliceKit
//
//  Generates libslic3r INI overrides for OpenCentauri COSMOS (and Klipper/Moonraker) printers.
//  Mirrors Android `CosmosGcodeOverrides.kt`.
//

import Foundation

public enum CosmosGcodeOverrides {
    /// True when the selected printer/profile combination should use COSMOS Klipper macros
    /// instead of stock Elegoo SDCP/MQTT machine G-code.
    public static func isCosmosTarget(
        lanProtocol: PrinterProtocol?,
        printerModel: String,
        machineProfile: String
    ) -> Bool {
        guard lanProtocol == .moonraker else { return false }
        return printerModel.range(of: "cosmos", options: .caseInsensitive) != nil
            || printerModel.range(of: "centauri", options: .caseInsensitive) != nil
            || machineProfile.range(of: "centauri", options: .caseInsensitive) != nil
    }

    /// Build the Moonraker/COSMOS INI override snippet appended to libslic3r overrides.
    ///
    /// Stock Elegoo Centauri machine profiles emit proprietary commands (`M729`, `M8213` on CC1;
    /// `M6211`, `G180` on CC2) that intentionally trigger `action_emergency_stop()` in COSMOS.
    /// Replacing start, end, layer-change, and toolchange G-code with COSMOS macros (`PRINT_START`,
    /// `PRINT_END`, and AFC `T<n> PURGE_LENGTH=[flush_length]`) prevents Klipper shutdowns on both
    /// single-filament and CANVAS/AFC setups.
    public static func buildIniOverrides(
        isCosmos: Bool,
        hasAfc: Bool,
        multiColour: Bool,
        dualSupport: Bool,
        slots: [PrintSlot] = [],
        filamentCount: Int = 1
    ) -> String {
        var lines: [String] = ["exclude_object=1"]
        guard isCosmos else {
            return lines.joined(separator: "\n") + "\n"
        }

        let useAfc = hasAfc || multiColour || dualSupport || !slots.isEmpty
        let validSlots = slots.filter { $0.t >= 0 && $0.trayId >= 0 }.sorted { $0.t < $1.t }
        let hasRemap = (multiColour || dualSupport) && validSlots.contains { $0.t != $0.trayId }

        let initialToolExpr: String
        if !multiColour && !dualSupport && validSlots.count == 1 {
            initialToolExpr = "\(validSlots[0].trayId)"
        } else if hasRemap {
            initialToolExpr = buildConditionalExpr(
                variable: "initial_no_support_extruder",
                slots: validSlots,
                valuePrefix: "",
                fallback: "[initial_no_support_extruder]"
            )
        } else {
            initialToolExpr = "[initial_no_support_extruder]"
        }

        let startLines = [
            "M104 S0",
            "M140 S0",
            "SET_PRINT_STATS_INFO TOTAL_LAYER=[total_layer_count]",
            "PRINT_START EXTRUDER={nozzle_temperature_initial_layer[initial_extruder]} BED=[bed_temperature_initial_layer_single] CHAMBER={chamber_temperature[initial_extruder]} TOOL=\(initialToolExpr)",
            "{if enable_pressure_advance[initial_extruder] == \"true\"}",
            "SET_PRESSURE_ADVANCE ADVANCE=[pressure_advance]",
            "{endif}",
            "SET_PRINT_STATS_INFO TOTAL_LAYER=[total_layer_count] CURRENT_LAYER=0",
        ]
        lines.append("machine_start_gcode=\(startLines.joined(separator: "\\n"))")
        lines.append("machine_end_gcode=PRINT_END")
        lines.append("layer_change_gcode=SET_PRINT_STATS_INFO TOTAL_LAYER=[total_layer_count] CURRENT_LAYER={layer_num+1}")
        lines.append("auto_toolchange_command=0")

        if useAfc {
            let nextToolCmd: String
            if hasRemap {
                nextToolCmd = buildConditionalExpr(
                    variable: "next_extruder",
                    slots: validSlots,
                    valuePrefix: "T",
                    fallback: "T[next_extruder]"
                )
            } else {
                nextToolCmd = "T[next_extruder]"
            }
            let changeLines = [
                "M106 S0",
                "M106 P2 S0",
                "\(nextToolCmd) PURGE_LENGTH=[flush_length]",
            ]
            lines.append("change_filament_gcode=\(changeLines.joined(separator: "\\n"))")
            if multiColour || dualSupport {
                lines.append("purge_in_prime_tower=0")
            }
        } else {
            lines.append("change_filament_gcode=M600")
        }

        let count = max(1, filamentCount)
        let emptyFilaments = Array(repeating: "\"\"", count: count).joined(separator: ";")
        lines.append("filament_start_gcode=\(emptyFilaments)")

        return lines.joined(separator: "\n") + "\n"
    }

    private static func buildConditionalExpr(
        variable: String,
        slots: [PrintSlot],
        valuePrefix: String,
        fallback: String
    ) -> String {
        guard !slots.isEmpty else { return fallback }
        var out = ""
        for (idx, slot) in slots.enumerated() {
            if idx == 0 {
                out += "{if \(variable) == \(slot.t)}"
            } else {
                out += "{elsif \(variable) == \(slot.t)}"
            }
            out += "\(valuePrefix)\(slot.trayId)"
        }
        out += "{else}\(fallback){endif}"
        return out
    }
}
