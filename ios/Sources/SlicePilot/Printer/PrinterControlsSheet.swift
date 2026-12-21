import SliceKit
import SwiftUI

/// `ui/PrinterControlsSheet.kt` (421 lines) — "Everything that can be set on the machine, in one
/// sheet: the job actions, the case light, the temperature targets and the fans."
///
/// Compose's signature is `PrinterControlsSheet(vm, onDismiss)`, presented by the Printer tab's
/// "Controls" row. Its first rule is that it never shows a control it cannot read:
///
/// > Every control below needs a real answer from the printer — a slider at a made-up temperature is
/// > worse than no slider, so while the printer has not answered the sheet says so instead of showing
/// > empty fields.
///
/// so the port keeps exactly that: with no status yet the sheet is one line of text, not a form of
/// zeroes. What follows is Compose's own section order, each with the condition Compose gives it.
struct PrinterControlsSheet: View {
    @ObservedObject var vm: PrinterViewModel
    var onDismiss: () -> Void = {}
    @State private var confirmLevelBed = false
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text("Printer controls")
                    .font(.system(size: 18, weight: .bold))
                    .foregroundStyle(colors.onSurface)
                Spacer()
                Button("Done") { onDismiss() }
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(colors.primary)
                    .buttonStyle(.plain)
            }
            .padding(.horizontal, 20)
            .padding(.top, 16)
            .padding(.bottom, 10)

            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    if let status = vm.printStatus {
                        controls(status)
                    } else {
                        Text("Reading the printer… controls appear as soon as it answers.")
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.top, 8)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.top, 6)
                .padding(.bottom, 20)
                .frame(maxWidth: .infinity)
            }
        }
        .background(colors.background)
        .alert("Level bed?", isPresented: $confirmLevelBed) {
            Button("Level bed") {
                confirmLevelBed = false
                vm.levelBed()
            }
            Button("Cancel", role: .cancel) { confirmLevelBed = false }
        } message: {
            Text("The printer will home and run auto bed leveling (~3 min). Make sure the build plate is clear.")
        }
    }

    private func controls(_ status: PrintStatus) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            if status.printing {
                VStack(alignment: .leading, spacing: 6) {
                    BrandSectionLabel(text: String(localized: "Print job"))
                    PrinterJobActions(vm: vm, status: status)
                }
            }

            // Show Case light whenever the printer is live (even before `led` is first reported).
            if status.live || status.lightOn != nil {
                VStack(alignment: .leading, spacing: 6) {
                    BrandSectionLabel(text: String(localized: "Case light"))
                    CaseLightRow(vm: vm)
                }
            }

            if vm.supportsStandaloneBedLeveling() {
                VStack(alignment: .leading, spacing: 6) {
                    BrandSectionLabel(text: String(localized: "Calibration"))
                    if status.isLeveling {
                        HStack(spacing: 8) {
                            ProgressView().controlSize(.small).tint(colors.primary)
                            Text("Auto bed leveling in progress…")
                                .font(.system(size: 13, weight: .medium))
                                .foregroundStyle(colors.primary)
                        }
                        .padding(.horizontal, 12)
                        .padding(.vertical, 10)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(colors.surfaceVariant.opacity(0.45), in: RoundedRectangle(cornerRadius: 12, style: .circular))
                    } else {
                        BrandButton(
                            text: String(localized: "Level bed"),
                            onClick: { confirmLevelBed = true },
                            role: .Secondary,
                            enabled: !status.printing && status.live,
                            icon: "square.grid.3x3",
                            height: ButtonSize.Medium,
                            fullWidth: true
                        )
                    }
                }
            }

            if status.printing {
                VStack(alignment: .leading, spacing: 6) {
                    BrandSectionLabel(text: String(localized: "Print speed"))
                    PrintSpeedControls(vm: vm, status: status)
                }
            }

            VStack(alignment: .leading, spacing: 6) {
                BrandSectionLabel(text: String(localized: "Temperature targets"))
                HStack(spacing: 10) {
                    TargetPicker(vm: vm, setting: .nozzle)
                    TargetPicker(vm: vm, setting: .bed)
                }
            }

            VStack(alignment: .leading, spacing: 6) {
                BrandSectionLabel(text: String(localized: "Fans"))
                FanControls(vm: vm, status: status, printing: status.printing)
            }
        }
    }
}

// MARK: - Job actions (`ui/PrinterControlsSheet.kt:146 PrinterJobActions`)

/// "Pause / Resume and Stop for a running job, with the two confirmations. Shared by the tab hero
/// (where a job is on screen, so the buttons belong there) and the controls sheet."
///
/// The port shares it the same way — `PrinterView`'s hero renders this same view instead of drawing
/// its own pair of buttons — because the reason `PrinterScreen.kt` gives for its own header ("it used
/// to live only inside the 'Other printers' block… with one connected there was no route back out of
/// it at all") is the same failure mode duplicated controls produce.
struct PrinterJobActions: View {
    @ObservedObject var vm: PrinterViewModel
    let status: PrintStatus

    /// Compose's `var confirmPause / confirmStop by remember { mutableStateOf(false) }`.
    @State private var confirmPause = false
    @State private var confirmStop = false

    var body: some View {
        // "Both actions used to be plain M3 buttons with hand-picked container colours; they now ask
        // for their role, so 'resume' and 'stop' look the way they look everywhere else in the app."
        let paused = status.state.isPaused
        HStack(spacing: 10) {
            // Resuming needs no confirmation — the printer is already stopped — so it goes straight
            // through, while pausing asks first.
            BrandButton(
                text: paused ? String(localized: "Resume") : String(localized: "Pause"),
                onClick: { paused ? vm.resumePrint() : (confirmPause = true) },
                role: paused ? .Primary : .Tonal,
                icon: paused ? "play.fill" : "pause.fill"                     // Compose: PlayArrow / Pause
            )
            BrandButton(
                text: String(localized: "Stop"),
                onClick: { confirmStop = true },
                role: .Destructive,
                icon: "stop.fill"                                              // Compose: Icons.Filled.Stop
            )
        }
        // Compose's two AlertDialogs, word for word.
        .alert(
            "Pause print?",
            isPresented: $confirmPause,
            actions: {
                Button("Pause") { confirmPause = false; vm.pausePrint() }
                Button("Keep printing", role: .cancel) { confirmPause = false }
            },
            message: {
                Text("The printer will pause at the current position. You can resume from the Printer tab.")
            }
        )
        .alert(
            "Stop print?",
            isPresented: $confirmStop,
            actions: {
                // Compose colours this label with `colorScheme.error`; SwiftUI gets that from the
                // `.destructive` role instead of a colour.
                Button("Stop print", role: .destructive) { confirmStop = false; vm.stopPrintJob() }
                Button("Keep printing", role: .cancel) { confirmStop = false }
            },
            message: {
                Text("The print will be stopped and the printer will cool down. A stopped print cannot be resumed — the file has to be started again.")
            }
        )
    }
}

// MARK: - Case light (`ui/PrinterControlsSheet.kt:206 CaseLightToggle`)

/// "Case light as a labeled pill, so it doesn't read like a notification badge."
///
/// Compose's caller passes `on = current.lightOn == true`; this row reads the state from the view
/// model instead, so the pill the user toggles and the value the command sends cannot drift apart —
/// the class of bug `PrintJobState.isInProgress` exists to prevent.
struct CaseLightRow: View {
    @ObservedObject var vm: PrinterViewModel
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        let on = vm.printStatus?.lightOn ?? false
        Button {
            vm.setCaseLight(!on)                                               // Compose: onClick = { vm.setCaseLight(!on) }
        } label: {
            HStack(spacing: 8) {
                Image(systemName: on ? "lightbulb.fill" : "lightbulb")        // Compose: Icons.Filled.Lightbulb
                    .font(.system(size: 14))
                    .foregroundStyle(on ? Color.LanternGold : colors.onSurfaceVariant)
                Text(on ? "On" : "Off")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(colors.onSurfaceVariant)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .frame(maxWidth: .infinity)
            .background(on ? colors.secondaryContainer : colors.surfaceVariant)
            .overlay(
                // Compose: `BorderStroke(1.dp, LanternGold.copy(alpha = if (on) 0.45f else 0.18f))`.
                RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                    .strokeBorder(Color.LanternGold.opacity(on ? 0.45 : 0.18), lineWidth: 1)
            )
            .clipShape(RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
        }
        .buttonStyle(.plain)
    }
}

// MARK: - Print speed (`ui/PrinterControlsSheet.kt: PrintSpeedControls`)

struct PrintSpeedControls: View {
    @ObservedObject var vm: PrinterViewModel
    let status: PrintStatus

    @Environment(\.appColorScheme) private var colors
    @State private var customOpen = false
    @State private var customInput = ""

    var body: some View {
        let presets = vm.speedModePresets()
        let customRange = vm.customSpeedPercentRange()
        let currentPct = status.speedPercent
        let matchedIdx = presets.firstIndex { $0.percent == currentPct }
        let activeMode = matchedIdx ?? min(3, max(0, status.speedMode))
        let isCustom = status.reportedSpeedPercent != nil && matchedIdx == nil

        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 8) {
                Text(isCustom
                    ? "Speed · \(currentPct)% (Custom)"
                    : "Speed · \(speedModeLabel(presets[activeMode].name)) (\(currentPct)%)")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(colors.onSurfaceVariant)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if customRange != nil {
                    Button("Custom…") {
                        customInput = String(currentPct)
                        customOpen = true
                    }
                    .buttonStyle(.plain)
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(colors.primary)
                }
            }

            HStack(spacing: 6) {
                ForEach(Array(presets.enumerated()), id: \.offset) { idx, preset in
                    let selected = !isCustom && activeMode == idx
                    Button(action: { vm.setPrintSpeedMode(idx) }) {
                        VStack(spacing: 2) {
                            Text(speedModeLabel(preset.name))
                                .font(.system(size: 11, weight: selected ? .bold : .medium))
                                .foregroundStyle(selected ? Color.BrandCyan : colors.onSurface)
                                .lineLimit(1)
                                .minimumScaleFactor(0.7)
                            Text("\(preset.percent)%")
                                .font(.system(size: 10))
                                .foregroundStyle(selected ? Color.BrandCyan : colors.onSurfaceVariant)
                                .lineLimit(1)
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.horizontal, 4)
                        .padding(.vertical, 8)
                        .background(selected ? Color.BrandCyan.opacity(0.16) : colors.surfaceVariant)
                        .overlay(
                            RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                                .strokeBorder(selected ? Color.BrandCyan : Color.LanternGold.opacity(0.18), lineWidth: 1)
                        )
                        .clipShape(RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
                    }
                    .buttonStyle(.plain)
                }
            }
        }
        .alert("Print speed", isPresented: $customOpen) {
            TextField(
                customRange.map { "\($0.lowerBound)–\($0.upperBound)%" } ?? "100%",
                text: $customInput
            )
            .keyboardType(.numberPad)
            Button("Set") {
                if let range = customRange,
                   let parsed = Int(customInput.trimmingCharacters(in: .whitespacesAndNewlines)),
                   range.contains(parsed)
                {
                    vm.setPrintSpeedPercent(parsed)
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            if let range = customRange {
                Text("Enter a speed between \(range.lowerBound)% and \(range.upperBound)%.")
            }
        }
    }
}

// MARK: - Temperature targets (`ui/PrinterControlsSheet.kt:239 TargetPicker`)

/// Which heater the picker sets. Compose's two call sites are the only two heaters the app can set —
/// cloud method 1028 takes `extruder` and `heater_bed`, and
/// `AppViewModel.setNozzleTarget` / `setBedTarget` are thin wrappers over it.
enum HeaterSetting {
    case nozzle
    case bed

    var label: String {
        switch self {
        case .nozzle: String(localized: "Nozzle")
        case .bed: String(localized: "Bed")
        }
    }

    /// Title of the custom set-point alert ("Nozzle temperature" reads better than "<label> temperature" in every language).
    var temperatureTitle: String {
        switch self {
        case .nozzle: String(localized: "Nozzle temperature")
        case .bed: String(localized: "Bed temperature")
        }
    }

    var maxTemp: Int {
        switch self {
        case .nozzle: TemperatureBounds.nozzleMax
        case .bed: TemperatureBounds.bedMax
        }
    }

    var defaultCustomTemp: Int {
        switch self {
        case .nozzle: 210
        case .bed: 60
        }
    }

    static func presets(_ setting: HeaterSetting) -> [Int] {
        switch setting {
        case .nozzle: [0, 180, 200, 220, 240, 260]
        case .bed: [0, 45, 60, 80, 100]
        }
    }
}

/// "A temperature set-point picker: current value, quick presets, and a custom °C alert."
struct TargetPicker: View {
    @ObservedObject var vm: PrinterViewModel
    let setting: HeaterSetting

    @Environment(\.appColorScheme) private var colors
    @State private var customOpen = false
    @State private var customInput = ""

    var body: some View {
        let presets = HeaterSetting.presets(setting)
        Menu {
            ForEach(presets, id: \.self) { temp in
                Button(
                    presets.count > 1 && temp == 0 ? "Off" : "\(temp) °C",
                    action: { pick(temp) }
                )
            }
            Divider()
            Button("Custom…") {
                let current = currentTargetInt
                customInput = String(current > 0 ? current : setting.defaultCustomTemp)
                customOpen = true
            }
        } label: {
            HStack(spacing: 4) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(setting.label)
                        .font(.system(size: 11, weight: .bold))
                        .tracking(0.6)
                        .foregroundStyle(colors.onSurfaceVariant)
                    Text(currentText)
                        .font(.system(size: 14, weight: .bold))
                        .lineLimit(1)
                        .foregroundStyle(colors.onSurface)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Image(systemName: "chevron.down")
                    .font(.system(size: 13))
                    .foregroundStyle(colors.onSurfaceVariant)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .background(colors.surfaceVariant)
            .overlay(
                RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                    .strokeBorder(Color.LanternGold.opacity(0.18), lineWidth: 1)
            )
            .clipShape(RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
        }
        .buttonStyle(.plain)
        .alert(setting.temperatureTitle, isPresented: $customOpen) {
            TextField("0–\(setting.maxTemp) °C", text: $customInput)
                .keyboardType(.numberPad)
            Button("Set") {
                if let parsed = Int(customInput.trimmingCharacters(in: .whitespacesAndNewlines)),
                   (0...setting.maxTemp).contains(parsed)
                {
                    pick(parsed)
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Enter a value between 0 and \(setting.maxTemp) °C (0 = Off).")
        }
    }

    private var currentTargetInt: Int {
        switch setting {
        case .nozzle: Int(vm.printStatus?.nozzleTarget ?? 0)
        case .bed: Int(vm.printStatus?.bedTarget ?? 0)
        }
    }

    /// `if (currentTemp <= 0) "Off" else "$currentTemp °C"` — Compose renders an unset target as
    /// "Off", the same way it renders the 0 entry in the preset list.
    private var currentText: String {
        let target: Float?
        switch setting {
        case .nozzle: target = vm.printStatus?.nozzleTarget
        case .bed: target = vm.printStatus?.bedTarget
        }
        guard let target, target > 0 else { return String(localized: "Off") }
        return "\(Int(target)) °C"
    }

    private func pick(_ temp: Int) {
        switch setting {
        case .nozzle: vm.setNozzleTarget(temp)
        case .bed: vm.setBedTarget(temp)
        }
    }
}

// MARK: - Fans (`ui/PrinterControlsSheet.kt:286 FanControls`)

/// "Fan speeds. While printing the firmware drives them from the G-code (and Matrix mirrors that by
/// hiding the sliders), so the speeds are shown but not editable; when idle the sliders follow the
/// printer until the user drags one."
///
/// That is two widgets with two data flows, and the port keeps both: a read-only row while a job runs
/// (Compose `return`s after drawing it, so nothing else in the sheet claims the fans are editable),
/// and two sliders whose local value is re-seeded only when the printer's number changes — Compose's
/// `LaunchedEffect(modelPctFromStatus)` — never mid-drag.
struct FanControls: View {
    @ObservedObject var vm: PrinterViewModel
    let status: PrintStatus

    /// Compose's `printing` parameter — `AppViewModel.setFanSpeed`'s doc spells the rule out:
    /// "While printing the firmware drives them from the G-code … so the speeds are shown but not
    /// editable". The port derives it from `status.printing` rather than trusting the caller, so a
    /// second call site cannot pass a value that contradicts the status.
    var printing: Bool

    init(vm: PrinterViewModel, status: PrintStatus, printing: Bool? = nil) {
        self.vm = vm
        self.status = status
        self.printing = printing ?? status.printing
    }

    var body: some View {
        if printing {
            FanReadoutRow(status: status)
        } else {
            FanSlider(label: String(localized: "Model fan"), source: status.partFanSpeed) { vm.setFanSpeed($0) }
            FanSlider(label: String(localized: "Aux fan"), source: status.auxFanSpeed) { vm.setAuxFanSpeed($0) }
        }
    }
}

/// The read-only variant: `"Printer-controlled"` and `"Model 80% · Aux 45%"` in one flat row.
private struct FanReadoutRow: View {
    let status: PrintStatus
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        HStack(spacing: 8) {
            Text("Printer-controlled")
                .font(.system(size: 13))
                .foregroundStyle(colors.onSurfaceVariant)
                .frame(maxWidth: .infinity, alignment: .leading)               // Compose: Modifier.weight(1f)
            Text("Model \(status.partFanSpeed.pct()) · Aux \(status.auxFanSpeed.pct())")
                .font(.system(size: 13, weight: .semibold))
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
        .frame(maxWidth: .infinity)
        .background(colors.surfaceVariant)
        .clipShape(RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
    }
}

/// `ui/PrinterControlsSheet.kt:322 FanSlider` — "the label and percent above a slider whose commit is
/// the command." Compose builds the row by hand (`Row { Text(label).weight(1f); Text("$percent%") }`)
/// rather than using Slider's label slot, and adds them at `spacedBy(0.dp)`; the port keeps both.
struct FanSlider: View {
    let label: String
    /// The printer's PWM value (0-255) — the only source of truth when the user has not touched it.
    let source: Int
    let onCommit: (Int) -> Void

    @Environment(\.appColorScheme) private var colors
    /// Compose's `var modelPct by remember { mutableIntStateOf(...) }`, seeded from the status and
    /// refreshed by `LaunchedEffect(modelPctFromStatus)`: a poll that arrives mid-drag must not fight
    /// the finger, so the value is only re-seeded when the printer's own number changed.
    @State private var percent: Int = 0
    @State private var seededFrom: Int?
    @State private var isDragging: Bool = false

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text(label)
                    .font(.system(size: 13))
                    .foregroundStyle(colors.onSurfaceVariant)
                    .frame(maxWidth: .infinity, alignment: .leading)
                Text("\(percent)%")
                    .font(.system(size: 13, weight: .semibold))
            }
            Slider(
                value: Binding(get: { Double(percent) }, set: { percent = Int($0) }),
                in: 0...100
            ) { editing in
                isDragging = editing
                if !editing { onCommit(percent) }
            }
            .tint(Color.BrandCyan)
        }
        .onAppear { seed() }
        .onChange(of: source) { _, _ in
            if !isDragging { seed() }
        }
    }

    /// The guard Compose needs for the same reason: follow the printer, never overwrite a value the
    /// user just dragged to.
    private func seed() {
        guard seededFrom != source else { return }
        seededFrom = source
        percent = FanSlider.percent(fromPWM: source)
    }

    /// The idle-branch conversion Compose uses to seed the sliders: `(v * 100 + 127) / 255`, which
    /// rounds where `Int.pct()` truncates. Both spellings exist in Kotlin; both are kept here.
    static func percent(fromPWM pwm: Int) -> Int {
        (min(max(pwm, 0), 255) * 100 + 127) / 255
    }
}
// MARK: - PWM → percent (`ui/PrinterControlsSheet.kt:412`)

extension Int {
    /// "PWM 0-255 → \"80%\", the unit the firmware reports fan speeds in." Compose's file-private
    /// `private fun Int.pct(): String`; the port makes it an extension so the read-only row and the
    /// slider ask one conversion instead of each computing its own — the same fix
    /// `PrintJobState.isInProgress` documents for the job states.
    func pct() -> String { "\(self * 100 / 255)%" }
}

/// Speed-mode names come from `PrinterViewModel.speedModePresets()` as plain English data
/// ("Silent", "Standard", "Balanced", "Sport", "Ludicrous"); translate them for display only.
private func speedModeLabel(_ name: String) -> String {
    Bundle.main.localizedString(forKey: name, value: name, table: nil)
}
