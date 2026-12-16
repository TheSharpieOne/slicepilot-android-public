//
//  AdvancedSettingsSheet.swift
//
//  Port of `android/app/src/main/java/world/yemyat/slicepilot/ui/AdvancedSettings.kt` (629 lines).
//
//  The per-print slicer settings, in one sheet: Support, Strength, Surfaces, Adhesion & seam,
//  and Speeds. Every value list, summary rule, and Reset behaviour matches Android verbatim.
//

import SliceKit
import SwiftUI

/// Concise summary of active overrides shown under the "Advanced settings" row on Print setup.
/// `AdvancedSettings.kt:362` — reports only what actually diverges from the preset.
func advancedSummary(_ config: SliceConfig) -> String {
    var overrides: [String] = []
    if let lh = config.layerHeight { overrides.append(formatMm(lh)) }
    if let wl = config.wallLoops { overrides.append("\(wl) walls") }
    if let infill = config.infillDensity { overrides.append("\(infill)% infill") }
    if let pattern = config.infillPattern { overrides.append(capitalizeFirst(pattern)) }
    if config.ironing { overrides.append("Ironing") }
    switch config.adhesion {
    case "brim": overrides.append("Brim \(config.brimWidth ?? 5) mm")
    case "skirt": overrides.append("Skirt")
    case "raft": overrides.append("Raft")
    case "none": overrides.append("No adhesion")
    default: break
    }
    if config.seamPosition != "aligned", let seamLabel = seamOptions.first(where: { $0.key == config.seamPosition })?.label {
        overrides.append(seamLabel)
    }
    if config.wallSpeed != nil || config.infillSpeed != nil || config.travelSpeed != nil {
        overrides.append("Custom speeds")
    }
    if let nt = config.nozzleTemp { overrides.append("Nozzle \(nt)°C") }
    if let bt = config.bedTemp { overrides.append(bt == 0 ? "Bed off" : "Bed \(bt)°C") }
    if config.supportEnabled {
        overrides.append("Support \(capitalizeFirst(config.supportStyle))")
    }
    if let m = config.flushMultiplier { overrides.append("Flush \(flushMultiplierLabel(m))") }
    if let pairs = flushPairsLabel(config.flushPairs.count) { overrides.append(pairs) }
    if overrides.isEmpty {
        return "Using preset defaults"
    }
    let noun = overrides.count == 1 ? "override" : "overrides"
    return "\(overrides.count) \(noun) · \(overrides.joined(separator: " · "))"
}

struct AdvancedSettingsSheet: View {
    @ObservedObject var vm: PrintSetupViewModel
    var onDismiss: () -> Void

    @Environment(\.appColorScheme) private var colors
    @State private var showSavePresetDialog = false
    @State private var presetNameInput = ""
    @State private var pendingDeletePreset: CustomSlicePreset? = nil
    @State private var flushEditorSet: FlushSwapSet? = nil

    var body: some View {
        let config = vm.config
        let quality = vm.setupQuality
        // Only printers that can swap spools (CC2, CC1 + Canvas, multi-extruder) ever purge.
        let flushModified = config.flushMultiplier != nil || !config.flushPairs.isEmpty
        let showFlush = vm.supportMaterialAvailable() || flushModified
        // What the next slice swaps between; nil for a one-filament slice (no pairs to edit).
        let swapSet = vm.flushSwapSet()
        let flushSummary: String = {
            var parts: [String] = []
            if let m = config.flushMultiplier { parts.append("Flush \(flushMultiplierLabel(m))") }
            if let pairs = flushPairsLabel(config.flushPairs.count) { parts.append(pairs) }
            return parts.isEmpty ? "Computed purge volumes" : parts.joined(separator: " · ")
        }()

        let supportModified = config.supportEnabled
        let strengthModified =
            config.wallLoops != nil || config.infillDensity != nil || config.infillPattern != nil
        let surfacesModified =
            config.layerHeight != nil
                || config.topShellLayers != nil
                || config.bottomShellLayers != nil
                || config.ironing
        let adhesionModified = config.adhesion != "auto" || config.seamPosition != "aligned"
        let speedsModified =
            config.wallSpeed != nil || config.infillSpeed != nil || config.travelSpeed != nil
        let temperaturesModified = config.nozzleTemp != nil || config.bedTemp != nil

        let supportSummary: String = {
            guard config.supportEnabled else { return "Off" }
            var parts = ["On", capitalizeFirst(config.supportStyle)]
            if config.supportFilamentPreset != nil && vm.supportMaterialAvailable() {
                parts.append(config.supportInterfaceOnly ? "interface spool" : "full spool")
            }
            if config.supportOnPlateOnly { parts.append("plate only") }
            return parts.joined(separator: " · ")
        }()

        let strengthSummary: String = {
            var parts: [String] = []
            if let wl = config.wallLoops { parts.append("\(wl) walls") }
            if let infill = config.infillDensity { parts.append("\(infill)% infill") }
            if let pattern = config.infillPattern { parts.append(capitalizeFirst(pattern)) }
            return parts.isEmpty ? "Preset defaults" : parts.joined(separator: " · ")
        }()

        let surfacesSummary: String = {
            var parts: [String] = []
            if let lh = config.layerHeight { parts.append(formatMm(lh)) }
            if let top = config.topShellLayers { parts.append("\(top) top") }
            if let bottom = config.bottomShellLayers { parts.append("\(bottom) bottom") }
            if config.ironing { parts.append("Ironing") }
            return parts.isEmpty ? "Preset defaults" : parts.joined(separator: " · ")
        }()

        let adhesionSummary: String = {
            let adh: String
            switch config.adhesion {
            case "brim": adh = "Brim \(config.brimWidth ?? 5) mm"
            case "skirt": adh = "Skirt"
            case "raft": adh = "Raft"
            case "none": adh = "No adhesion"
            default: adh = "Auto"
            }
            let seam = seamOptions.first(where: { $0.key == config.seamPosition })?.label ?? seamDefault
            return "\(adh) · \(seam)"
        }()

        let speedsSummary: String = {
            var parts: [String] = []
            if let w = config.wallSpeed { parts.append("Wall \(w)") }
            if let i = config.infillSpeed { parts.append("Infill \(i)") }
            if let t = config.travelSpeed { parts.append("Travel \(t)") }
            return parts.isEmpty ? "Preset defaults" : parts.joined(separator: " · ")
        }()

        let temperaturesSummary: String = {
            var parts: [String] = []
            if let nt = config.nozzleTemp { parts.append("Nozzle \(nt) °C") }
            if let bt = config.bedTemp { parts.append(bt == 0 ? "Bed Off" : "Bed \(bt) °C") }
            return parts.isEmpty ? "Filament defaults" : parts.joined(separator: " · ")
        }()

        ScrollView {
            VStack(alignment: .leading, spacing: Space.sm) {
                HStack(alignment: .center) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Advanced settings")
                            .styled(Typography.titleLarge)
                            .foregroundStyle(colors.onSurface)
                        let preset = vm.printSetupProcess(tier: quality)
                        Text("Overrides the \(quality) preset" + (preset.map { " (\($0))" } ?? "") + ".")
                            .styled(Typography.bodySmall)
                            .foregroundStyle(colors.onSurfaceVariant)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)

                    Button("Reset") { vm.resetOverrides() }
                        .buttonStyle(.plain)
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(colors.primary)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 6)
                }

                SavedPresetsStrip(
                    presets: vm.customPresets,
                    config: config,
                    onSaveClick: {
                        presetNameInput = ""
                        showSavePresetDialog = true
                    },
                    onApply: { vm.applyCustomPreset($0) },
                    onRequestDelete: { pendingDeletePreset = $0 }
                )

                ExpandableFieldCard(
                    label: "Support",
                    summary: supportSummary,
                    modified: supportModified,
                    initiallyExpanded: supportModified
                ) {
                    SwitchRow(
                        icon: "wrench.and.screwdriver.fill",
                        title: "Support",
                        subtitle: supportSummary,
                        checked: config.supportEnabled,
                        onCheckedChange: { enabled in
                            Task { @MainActor in vm.setSupportEnabled(enabled) }
                        }
                    )
                    if config.supportEnabled {
                        OptionRow(
                            label: "Style",
                            options: supportStyles.map(capitalizeFirst),
                            current: capitalizeFirst(config.supportStyle),
                            onSelect: { vm.setSupportStyle($0.lowercased()) }
                        )
                        if vm.supportMaterialAvailable() {
                            let materials = vm.printSetupMaterials
                            let options: [MaterialOption?] = [nil] + materials
                            let menuOptions: [MenuOption<MaterialOption?>] = options.map { opt in
                                MenuOption(
                                    label: MaterialOption.materialLabel(opt),
                                    value: opt,
                                    swatch: filamentColor(opt?.colorHex)
                                )
                            }
                            let selected: MaterialOption? = options.first(where: {
                                $0?.profile == config.supportFilamentPreset
                                    && $0?.trayId == config.supportFilamentTrayId
                            }) ?? nil
                            DropdownRow(
                                label: "Support material",
                                options: menuOptions,
                                selected: selected,
                                onSelect: { vm.setSupportMaterial($0) }
                            )
                            if config.supportFilamentPreset != nil {
                                OptionRow(
                                    label: "Support material on",
                                    options: ["Interface only", "Full support"],
                                    current: config.supportInterfaceOnly ? "Interface only" : "Full support",
                                    onSelect: { vm.setSupportInterfaceOnly($0 == "Interface only") }
                                )
                            }
                        }
                        StepperRow(
                            label: "Threshold angle",
                            options: supportAngles,
                            current: config.supportThresholdAngle,
                            format: { "\($0)°" },
                            onPick: { vm.setSupportThresholdAngle($0) }
                        )
                        StepperRow(
                            label: "Nozzle Z distance",
                            options: supportZDistances,
                            current: config.supportZDistance,
                            format: formatMm,
                            onPick: { vm.setSupportZDistance($0) }
                        )
                        SwitchRow(
                            icon: "wrench.and.screwdriver.fill",
                            title: "On build plate only",
                            subtitle: config.supportOnPlateOnly
                                ? "Supports the bed, not the model"
                                : "Supports overhangs anywhere",
                            checked: config.supportOnPlateOnly,
                            onCheckedChange: { plateOnly in
                                Task { @MainActor in vm.setSupportOnPlateOnly(plateOnly) }
                            }
                        )
                    }
                }

                ExpandableFieldCard(
                    label: "Strength",
                    summary: strengthSummary,
                    modified: strengthModified,
                    initiallyExpanded: strengthModified
                ) {
                    StepperRow(
                        label: "Wall loops",
                        options: wallLoopsOptions,
                        current: config.wallLoops,
                        format: { "\($0)" },
                        onPick: { vm.setWallLoops($0) }
                    )
                    StepperRow(
                        label: "Infill density",
                        options: infillPercents,
                        current: config.infillDensity,
                        format: { "\($0)%" },
                        onPick: { vm.setInfillDensity($0) }
                    )
                    DropdownRow(
                        label: "Infill pattern",
                        options: infillPatterns.map { MenuOption(label: capitalizeFirst($0), value: $0) },
                        selected: config.infillPattern,
                        onSelect: { vm.setInfillPattern($0) },
                        placeholder: "Preset"
                    )
                }

                ExpandableFieldCard(
                    label: "Surfaces",
                    summary: surfacesSummary,
                    modified: surfacesModified,
                    initiallyExpanded: surfacesModified
                ) {
                    StepperRow(
                        label: "Layer height",
                        options: layerHeights,
                        current: config.layerHeight,
                        format: formatMm,
                        onPick: { vm.setLayerHeight($0) }
                    )
                    StepperRow(
                        label: "Top shells",
                        options: shellLayers,
                        current: config.topShellLayers,
                        format: { "\($0)" },
                        onPick: { vm.setTopShellLayers($0) }
                    )
                    StepperRow(
                        label: "Bottom shells",
                        options: shellLayers,
                        current: config.bottomShellLayers,
                        format: { "\($0)" },
                        onPick: { vm.setBottomShellLayers($0) }
                    )
                    SwitchRow(
                        icon: "wrench.and.screwdriver.fill",
                        title: "Top surface ironing",
                        subtitle: config.ironing ? "On" : "Off",
                        checked: config.ironing,
                        onCheckedChange: { ironing in
                            Task { @MainActor in vm.setIroning(ironing) }
                        }
                    )
                }

                ExpandableFieldCard(
                    label: "Adhesion & seam",
                    summary: adhesionSummary,
                    modified: adhesionModified,
                    initiallyExpanded: adhesionModified
                ) {
                    DropdownRow(
                        label: "Adhesion",
                        options: adhesionOptions.map { MenuOption(label: capitalizeFirst($0), value: $0) },
                        selected: config.adhesion,
                        onSelect: { vm.setAdhesion($0) }
                    )
                    if config.adhesion == "brim" {
                        StepperRow(
                            label: "Brim width",
                            options: brimWidths,
                            current: config.brimWidth,
                            format: { "\($0) mm" },
                            onPick: { vm.setBrimWidth($0) }
                        )
                    }
                    DropdownRow(
                        label: "Seam position",
                        options: seamOptions.map { MenuOption(label: $0.label, value: $0.key) },
                        selected: config.seamPosition,
                        onSelect: { vm.setSeamPosition($0) },
                        placeholder: seamDefault
                    )
                }

                ExpandableFieldCard(
                    label: "Speeds",
                    summary: speedsSummary,
                    modified: speedsModified,
                    initiallyExpanded: speedsModified
                ) {
                    StepperRow(
                        label: "Wall speed",
                        options: wallSpeeds,
                        current: config.wallSpeed,
                        format: { "\($0) mm/s" },
                        onPick: { vm.setWallSpeed($0) }
                    )
                    StepperRow(
                        label: "Infill speed",
                        options: infillSpeeds,
                        current: config.infillSpeed,
                        format: { "\($0) mm/s" },
                        onPick: { vm.setInfillSpeed($0) }
                    )
                    StepperRow(
                        label: "Travel speed",
                        options: travelSpeeds,
                        current: config.travelSpeed,
                        format: { "\($0) mm/s" },
                        onPick: { vm.setTravelSpeed($0) }
                    )
                }

                ExpandableFieldCard(
                    label: "Temperatures",
                    summary: temperaturesSummary,
                    modified: temperaturesModified,
                    initiallyExpanded: temperaturesModified
                ) {
                    TemperatureOverrideRow(
                        label: "Nozzle temperature",
                        current: config.nozzleTemp,
                        presets: [190, 200, 210, 220, 240, 260],
                        minTemp: TemperatureBounds.sliceNozzleMin,
                        maxTemp: TemperatureBounds.nozzleMax,
                        defaultCustomTemp: 210,
                        allowOff: false,
                        onChange: { vm.setNozzleTemp($0) }
                    )
                    TemperatureOverrideRow(
                        label: "Bed temperature",
                        current: config.bedTemp,
                        presets: [0, 45, 60, 70, 80, 100],
                        minTemp: TemperatureBounds.bedMin,
                        maxTemp: TemperatureBounds.bedMax,
                        defaultCustomTemp: 60,
                        allowOff: true,
                        onChange: { vm.setBedTemp($0) }
                    )
                    Text("Leave on Auto to use the selected filament preset's temperatures.")
                        .styled(Typography.bodySmall)
                        .foregroundStyle(colors.onSurfaceVariant)
                }

                if showFlush {
                    ExpandableFieldCard(
                        label: "Colour changes",
                        summary: flushSummary,
                        modified: flushModified,
                        initiallyExpanded: flushModified
                    ) {
                        // 1.0 is the floor and the default, so the stepper starts there instead of
                        // jumping to the middle of the ladder the way an unset field does.
                        StepperRow(
                            label: "Flush multiplier",
                            options: flushMultipliers,
                            current: config.flushMultiplier ?? flushMultipliers[0],
                            format: { flushMultiplierLabel($0) },
                            onPick: { vm.setFlushMultiplier($0) }
                        )
                        Text("Purges more filament after each colour change. Raise it if a dark colour bleeds into a lighter one; it uses more filament and time.")
                            .styled(Typography.bodySmall)
                            .foregroundStyle(colors.onSurfaceVariant)
                        HStack(spacing: Space.sm) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Per-colour volumes")
                                    .font(.system(size: 14, weight: .medium))
                                    .foregroundStyle(colors.onSurface)
                                Text(swapSet == nil
                                    ? "Pick a multi-colour model or a support spool to edit pairs"
                                    : (flushPairsLabel(config.flushPairs.count) ?? "Computed for each colour pair"))
                                    .font(.system(size: 12))
                                    .foregroundStyle(colors.onSurfaceVariant)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                            Button("Edit") { flushEditorSet = swapSet }
                                .buttonStyle(.plain)
                                .font(.system(size: 14, weight: .semibold))
                                .foregroundStyle(swapSet == nil ? colors.onSurfaceVariant : colors.primary)
                                .disabled(swapSet == nil)
                        }
                        .frame(minHeight: 52)
                    }
                }

                Spacer().frame(height: Space.xs)

                BrandButton(
                    text: "Done",
                    onClick: onDismiss,
                    role: .Primary,
                    height: ButtonSize.Large,
                    fullWidth: true
                )

                Spacer().frame(height: Space.sm)
            }
            .padding(.horizontal, Space.lg)
            .padding(.vertical, Space.md)
        }
        .background(colors.surface)
        .sheet(item: $flushEditorSet) { set in
            FlushMatrixEditor(vm: vm, swapSet: set, onDismiss: { flushEditorSet = nil })
        }
        .alert("Save preset", isPresented: $showSavePresetDialog) {
            TextField("e.g. Strong PLA, Miniatures", text: $presetNameInput)
            Button("Save") {
                let trimmed = presetNameInput.trimmingCharacters(in: .whitespacesAndNewlines)
                if !trimmed.isEmpty {
                    vm.saveCustomPreset(name: trimmed)
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Saves all current support, strength, surface, adhesion, and speed overrides.")
        }
        .alert(
            "Delete preset?",
            isPresented: Binding(
                get: { pendingDeletePreset != nil },
                set: { if !$0 { pendingDeletePreset = nil } }
            ),
            presenting: pendingDeletePreset
        ) { toDelete in
            Button("Delete", role: .destructive) {
                vm.deleteCustomPreset(toDelete)
                pendingDeletePreset = nil
            }
            Button("Cancel", role: .cancel) {
                pendingDeletePreset = nil
            }
        } message: { toDelete in
            Text("Remove \"\(toDelete.name)\" from your saved presets?")
        }
    }
}

private struct SavedPresetsStrip: View {
    let presets: [CustomSlicePreset]
    let config: SliceConfig
    let onSaveClick: () -> Void
    let onApply: (CustomSlicePreset) -> Void
    let onRequestDelete: (CustomSlicePreset) -> Void

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: Space.xs) {
            HStack(alignment: .center) {
                BrandSectionLabel(text: "Saved presets")
                Spacer()
                Button(action: onSaveClick) {
                    HStack(spacing: 4) {
                        Image(systemName: "bookmark.fill")
                            .font(.system(size: 12, weight: .semibold))
                        Text("Save current")
                            .font(.system(size: 12, weight: .semibold))
                    }
                    .foregroundStyle(colors.primary)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
            if !presets.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(presets) { preset in
                            let active = preset.matches(config)
                            HStack(spacing: 6) {
                                Button {
                                    onApply(preset)
                                } label: {
                                    Text(preset.name)
                                        .font(.system(size: 12, weight: active ? .semibold : .medium))
                                        .foregroundStyle(active ? colors.onPrimaryContainer : colors.onSurface)
                                        .lineLimit(1)
                                }
                                .buttonStyle(.plain)

                                Button {
                                    onRequestDelete(preset)
                                } label: {
                                    Image(systemName: "xmark")
                                        .font(.system(size: 10, weight: .bold))
                                        .foregroundStyle(active ? colors.onPrimaryContainer.opacity(0.8) : colors.onSurfaceVariant)
                                        .frame(width: 18, height: 18)
                                        .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                                .accessibilityLabel("Delete \(preset.name)")
                            }
                            .padding(.leading, 12)
                            .padding(.trailing, 8)
                            .padding(.vertical, 6)
                            .background(
                                active ? colors.primaryContainer : colors.surfaceVariant,
                                in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                            )
                            .overlay(
                                RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                                    .strokeBorder(active ? colors.primary : colors.outlineVariant, lineWidth: 1)
                            )
                        }
                    }
                }
            }
        }
    }
}

// MARK: - Ladder constants (AdvancedSettings.kt:416-452)

private let layerHeights: [Float] = [0.08, 0.10, 0.12, 0.16, 0.20, 0.24, 0.28, 0.32]
private let shellLayers: [Int] = [1, 2, 3, 4, 5, 6, 7, 8]
private let wallLoopsOptions: [Int] = [1, 2, 3, 4, 5, 6]
private let infillPercents: [Int] = [3, 5, 8, 10, 12, 15, 20, 25, 30, 40, 50, 60, 80, 100]
private let wallSpeeds: [Int] = [20, 40, 60, 80, 100, 120, 150, 180, 200, 250, 300]
private let infillSpeeds: [Int] = [20, 40, 60, 80, 100, 120, 150, 180, 200, 250, 300, 350, 400]
private let travelSpeeds: [Int] = [50, 80, 100, 120, 150, 200, 250, 300, 350, 400, 500, 600]
private let brimWidths: [Int] = [2, 3, 4, 5, 6, 8, 10, 12, 15]
private let supportAngles: [Int] = [10, 15, 20, 25, 30, 35, 40, 45, 50, 55, 60, 65, 70, 75, 80]
private let supportZDistances: [Float] = [0.00, 0.05, 0.10, 0.15, 0.20, 0.25, 0.30, 0.35, 0.40]

private let infillPatterns: [String] = [
    "grid", "gyroid", "lines", "triangles", "honeycomb", "cubic", "concentric", "lightning",
]

private let adhesionOptions: [String] = ["auto", "brim", "skirt", "raft", "none"]

private let seamOptions: [(key: String, label: String)] = [
    ("aligned", "Aligned"),
    ("aligned_back", "Aligned back"),
    ("back", "Back"),
    ("nearest", "Nearest"),
    ("random", "Random"),
]

private let seamDefault = "Aligned"
private let supportStyles: [String] = ["grid", "snug", "trees"]

private func formatMm(_ v: Float) -> String {
    String(format: "%.2f mm", locale: Locale(identifier: "en_US_POSIX"), v)
}

/// "2 flush pairs edited", or nil when none are.
private func flushPairsLabel(_ count: Int) -> String? {
    switch count {
    case 0: return nil
    case 1: return "1 flush pair edited"
    default: return "\(count) flush pairs edited"
    }
}

private func capitalizeFirst(_ value: String) -> String {
    guard let first = value.first else { return value }
    return first.uppercased() + value.dropFirst()
}

// MARK: - Subcomponents (AdvancedSettings.kt:468-629)

private struct TemperatureOverrideRow: View {
    let label: String
    let current: Int?
    let presets: [Int]
    let minTemp: Int
    let maxTemp: Int
    let defaultCustomTemp: Int
    let allowOff: Bool
    let onChange: (Int?) -> Void

    @Environment(\.appColorScheme) private var colors
    @State private var customOpen = false
    @State private var customInput = ""

    private var valueText: String {
        guard let current else { return "Auto" }
        if allowOff && current == 0 { return "Off (0 °C)" }
        return "\(current) °C"
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Space.xs) {
            HStack(spacing: Space.sm) {
                Text(label)
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(colors.onSurface)
                    .frame(maxWidth: .infinity, alignment: .leading)
                Text(valueText)
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(current != nil ? colors.primary : colors.onSurfaceVariant)
                Button("Custom") {
                    customInput = String(current ?? defaultCustomTemp)
                    customOpen = true
                }
                .buttonStyle(.plain)
                .font(.system(size: 12, weight: .semibold))
                .foregroundStyle(colors.primary)
            }
            .frame(minHeight: 36)

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    chip(title: "Auto", selected: current == nil) { onChange(nil) }
                    ForEach(presets, id: \.self) { temp in
                        chip(
                            title: allowOff && temp == 0 ? "Off" : "\(temp)°",
                            selected: current == temp
                        ) { onChange(temp) }
                    }
                }
            }
        }
        .alert(label, isPresented: $customOpen) {
            TextField("\(minTemp)–\(maxTemp) °C", text: $customInput)
                .keyboardType(.numberPad)
            Button("Set") {
                if let parsed = Int(customInput.trimmingCharacters(in: .whitespacesAndNewlines)),
                   (minTemp...maxTemp).contains(parsed)
                {
                    onChange(parsed)
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(allowOff && minTemp == 0
                ? "Enter a value between \(minTemp) and \(maxTemp) °C (0 = Off)."
                : "Enter a value between \(minTemp) and \(maxTemp) °C.")
        }
    }

    private func chip(title: String, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.system(size: 12, weight: selected ? .semibold : .regular))
                .foregroundStyle(selected ? colors.primary : colors.onSurface)
                .padding(.horizontal, 10)
                .padding(.vertical, 6)
                .background(selected ? colors.primary.opacity(0.14) : colors.surfaceVariant)
                .overlay(
                    RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                        .strokeBorder(selected ? colors.primary.opacity(0.6) : colors.outline.opacity(0.25), lineWidth: 1)
                )
                .clipShape(RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
        }
        .buttonStyle(.plain)
    }
}

private struct ExpandableFieldCard<Content: View>: View {
    let label: String
    let summary: String
    let modified: Bool
    @State private var expanded: Bool
    @ViewBuilder let content: () -> Content

    @Environment(\.appColorScheme) private var colors
    @State private var showSavePresetDialog = false
    @State private var presetNameInput = ""
    @State private var pendingDeletePreset: CustomSlicePreset? = nil

    init(
        label: String,
        summary: String,
        modified: Bool,
        initiallyExpanded: Bool,
        @ViewBuilder content: @escaping () -> Content
    ) {
        self.label = label
        self.summary = summary
        self.modified = modified
        _expanded = State(initialValue: initiallyExpanded)
        self.content = content
    }

    var body: some View {
        BrandCard(contentPadding: 0) {
            VStack(alignment: .leading, spacing: 0) {
                Button {
                    withAnimation(.easeInOut(duration: 0.2)) { expanded.toggle() }
                } label: {
                    HStack(alignment: .center, spacing: Space.sm) {
                        VStack(alignment: .leading, spacing: 2) {
                            HStack(spacing: 6) {
                                BrandSectionLabel(text: label)
                                if modified {
                                    Circle()
                                        .fill(colors.primary)
                                        .frame(width: 7, height: 7)
                                }
                            }
                            Text(summary)
                                .font(.system(size: 12))
                                .foregroundStyle(colors.onSurfaceVariant)
                                .lineLimit(1)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)

                        Image(systemName: expanded ? "chevron.up" : "chevron.down")
                            .font(.system(size: 14, weight: .medium))
                            .foregroundStyle(colors.onSurfaceVariant)
                    }
                    .padding(.horizontal, Space.md)
                    .padding(.vertical, 14)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)

                if expanded {
                    VStack(alignment: .leading, spacing: Space.sm) {
                        content()
                    }
                    .padding(.horizontal, Space.md)
                    .padding(.bottom, Space.md)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

private struct StepperRow<T: Equatable>: View {
    let label: String
    let options: [T]
    let current: T?
    let format: (T) -> String
    let onPick: (T) -> Void

    @Environment(\.appColorScheme) private var colors
    @State private var showSavePresetDialog = false
    @State private var presetNameInput = ""
    @State private var pendingDeletePreset: CustomSlicePreset? = nil

    var body: some View {
        let index = current.flatMap { options.firstIndex(of: $0) } ?? -1
        HStack(spacing: Space.sm) {
            Text(label)
                .font(.system(size: 14, weight: .medium))
                .foregroundStyle(colors.onSurface)
                .lineLimit(1)
                .frame(maxWidth: .infinity, alignment: .leading)

            HStack(spacing: 0) {
                StepButton(icon: "minus") {
                    onPick(options[stepIndex(index, delta: -1, size: options.count)])
                }
                Text(current.map(format) ?? "Preset")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(colors.onSurface)
                    .multilineTextAlignment(.center)
                    .frame(minWidth: 62)
                StepButton(icon: "plus") {
                    onPick(options[stepIndex(index, delta: +1, size: options.count)])
                }
            }
            .padding(.horizontal, Space.xs)
            .background(
                colors.surfaceVariant.opacity(0.6),
                in: RoundedRectangle(cornerRadius: Radius.md, style: .circular)
            )
        }
        .frame(minHeight: 52)
    }

    private func stepIndex(_ index: Int, delta: Int, size: Int) -> Int {
        if index < 0 { return size / 2 }
        return min(max(index + delta, 0), size - 1)
    }
}

private struct StepButton: View {
    let icon: String
    let onClick: () -> Void
    @Environment(\.appColorScheme) private var colors
    @State private var showSavePresetDialog = false
    @State private var presetNameInput = ""
    @State private var pendingDeletePreset: CustomSlicePreset? = nil

    var body: some View {
        Button(action: onClick) {
            Image(systemName: icon)
                .font(.system(size: 15, weight: .semibold))
                .foregroundStyle(colors.primary)
                .frame(width: 40, height: 40)
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
    }
}

private struct OptionRow: View {
    let label: String
    let options: [String]
    let current: String?
    let onSelect: (String) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: Space.xs) {
            BrandSectionLabel(text: label)
            SegmentedControl(
                options: options,
                selectedIndex: max(0, current.flatMap { options.firstIndex(of: $0) } ?? 0),
                onSelect: { onSelect(options[$0]) }
            )
        }
    }
}
