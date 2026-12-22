//
//  TextEngravePanel.swift
//
//  Port of Android `ui/TextEngravePanel.kt`: the dark-glass dock inside Edit 3D for adding and
//  styling 3D text engravings and embossings directly on the model surface.
//

import SliceKit
import SwiftUI

struct TextEngravePanel: View {
    let stamps: [TextStamp]
    let selectedId: Int64?
    let warnings: [Int64: [TextFitWarning]]
    /// Spool colours of the active multi-colour assignments; emboss can pick one (slot = index + 1).
    let amsColorsHex: [String]
    let onSelectStamp: (Int64) -> Void
    let onAddStamp: () -> Void
    let onDeleteStamp: (Int64) -> Void
    let onUpdateStamp: (Int64, (inout TextStamp) -> Void) -> Void

    @FocusState private var textFocused: Bool

    private var active: TextStamp? {
        stamps.first { $0.id == selectedId } ?? stamps.last
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            header

            if stamps.count > 1 {
                stampStrip
            }

            if let active {
                editor(active)
            } else {
                Button(action: onAddStamp) {
                    Text("Tap + Add or touch the 3D model to engrave text")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(.white.opacity(0.85))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 14)
                        .background(.white.opacity(0.08), in: RoundedRectangle(cornerRadius: 10, style: .circular))
                }
                .buttonStyle(.plain)
            }
        }
    }

    // MARK: - Header: tap hint + Add / Delete

    private var header: some View {
        HStack(spacing: 6) {
            Image(systemName: "hand.tap.fill")
                .font(.system(size: 13))
                .foregroundStyle(Color.LanternGold)
            Text(active == nil ? "Tap model to place text" : "Tap any face to reposition")
                .font(.system(size: 11, weight: .medium))
                .foregroundStyle(.white.opacity(0.78))
                .lineLimit(1)
                .frame(maxWidth: .infinity, alignment: .leading)

            Button(action: onAddStamp) {
                HStack(spacing: 3) {
                    Image(systemName: "plus")
                        .font(.system(size: 11, weight: .bold))
                    Text("Add")
                        .font(.system(size: 11, weight: .bold))
                }
                .foregroundStyle(Color.LanternGold)
                .padding(.horizontal, 8)
                .padding(.vertical, 4)
                .background(Color.LanternGold.opacity(0.22), in: RoundedRectangle(cornerRadius: 8, style: .circular))
                .overlay(
                    RoundedRectangle(cornerRadius: 8, style: .circular)
                        .strokeBorder(Color.LanternGold.opacity(0.55), lineWidth: 1)
                )
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Add text")

            if let active {
                Button { onDeleteStamp(active.id) } label: {
                    Image(systemName: "trash")
                        .font(.system(size: 15))
                        .foregroundStyle(Color(argb: 0xFFFFB49E))
                        .frame(width: 28, height: 28)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Delete text")
            }
        }
    }

    private var stampStrip: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                ForEach(Array(stamps.enumerated()), id: \.element.id) { idx, stamp in
                    let isSel = stamp.id == active?.id
                    Button { onSelectStamp(stamp.id) } label: {
                        Text(stamp.text.isEmpty ? String(localized: "Text \(idx + 1)") : stamp.text)
                            .font(.system(size: 11, weight: isSel ? .bold : .medium))
                            .foregroundStyle(isSel ? Color(argb: 0xFF1A1C20) : .white)
                            .lineLimit(1)
                            .frame(maxWidth: 96)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 5)
                            .background(
                                isSel ? Color.LanternGold : .white.opacity(0.10),
                                in: RoundedRectangle(cornerRadius: 8, style: .circular)
                            )
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    // MARK: - Editor for the active stamp

    @ViewBuilder
    private func editor(_ stamp: TextStamp) -> some View {
        // Row 1: text input + Engrave | Emboss.
        HStack(spacing: 6) {
            TextField(
                "",
                text: Binding(
                    get: { stamp.text },
                    set: { raw in
                        let cleaned = String(raw.replacingOccurrences(of: "\r", with: "").prefix(48))
                        onUpdateStamp(stamp.id) { $0.text = cleaned }
                    }
                ),
                prompt: Text("Enter text…").foregroundColor(.white.opacity(0.45))
            )
            .font(.system(size: 13, weight: .semibold))
            .foregroundStyle(.white)
            .tint(Color.LanternGold)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .submitLabel(.done)
            .focused($textFocused)
            .onSubmit { textFocused = false }
            .padding(.horizontal, 10)
            .frame(minHeight: 36)
            .background(.white.opacity(0.12), in: RoundedRectangle(cornerRadius: 9, style: .circular))
            .overlay(
                RoundedRectangle(cornerRadius: 9, style: .circular)
                    .strokeBorder(.white.opacity(0.20), lineWidth: 1)
            )

            HStack(spacing: 2) {
                ForEach(TextStampMode.allCases, id: \.self) { mode in
                    let selected = stamp.mode == mode
                    Button { onUpdateStamp(stamp.id) { $0.mode = mode } } label: {
                        Text(mode.label)
                            .font(.system(size: 11, weight: selected ? .bold : .medium))
                            .foregroundStyle(
                                selected && mode == .emboss ? Color(argb: 0xFF1A1C20)
                                    : (selected ? .white : .white.opacity(0.78))
                            )
                            .padding(.horizontal, 9)
                            .padding(.vertical, 7)
                            .background(
                                selected
                                    ? (mode == .engrave ? Color(argb: 0xFFD84315) : Color.LanternGold)
                                    : Color.clear,
                                in: RoundedRectangle(cornerRadius: 7, style: .circular)
                            )
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(2)
            .background(.white.opacity(0.08), in: RoundedRectangle(cornerRadius: 9, style: .circular))
        }

        // Row 2: bundled print-friendly fonts.
        HStack(spacing: 5) {
            ForEach(TextFont.bundled) { font in
                let selected = stamp.fontId == font.id
                Button { onUpdateStamp(stamp.id) { $0.fontId = font.id } } label: {
                    Text(font.label)
                        .font(.system(size: 10, weight: selected ? .bold : .medium))
                        .foregroundStyle(selected ? Color(argb: 0xFF1A1C20) : .white.opacity(0.85))
                        .lineLimit(1)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 6)
                        .background(
                            selected ? Color.white : .white.opacity(0.10),
                            in: RoundedRectangle(cornerRadius: 8, style: .circular)
                        )
                }
                .buttonStyle(.plain)
            }
        }

        // Fit checks: past the edge, too steep a curve, engraving through the wall, raised text
        // facing the plate.
        ForEach(warnings[stamp.id] ?? [], id: \.self) { warning in
            TextFitWarningRow(warning: warning)
        }

        // Row 3: size & depth.
        HStack(spacing: 10) {
            CompactSlider(
                label: String(localized: "Size"),
                valueText: "\(Int(stamp.sizeMm.rounded())) mm",
                value: stamp.sizeMm,
                range: TextStamp.minSizeMm...40,
                onChange: { v in onUpdateStamp(stamp.id) { $0.sizeMm = (v * 2).rounded() / 2 } }
            )
            CompactSlider(
                label: String(localized: "Depth"),
                valueText: "\(displayDecimal(stamp.depthMm, digits: 1)) mm",
                value: stamp.depthMm,
                range: TextStamp.minDepthMm...4.0,
                onChange: { v in onUpdateStamp(stamp.id) { $0.depthMm = (v * 5).rounded() / 5 } }
            )
        }

        // Row 4: in-plane rotation + 1 mm tangent nudges.
        HStack(spacing: 8) {
            CompactSlider(
                label: String(localized: "Angle"),
                valueText: "\(Int(stamp.rotationDeg.rounded()))°",
                value: stamp.rotationDeg,
                range: -180...180,
                onChange: { v in
                    // Kotlin `roundToInt` (ties toward +inf), so -2.5 steps snap like Android.
                    onUpdateStamp(stamp.id) { $0.rotationDeg = (v / 5 + 0.5).rounded(.down) * 5 }
                }
            )
            HStack(spacing: 3) {
                nudgeButton("arrow.left", String(localized: "Nudge left")) { onUpdateStamp(stamp.id) { $0.shiftU -= 1 } }
                nudgeButton("arrow.up", String(localized: "Nudge up")) { onUpdateStamp(stamp.id) { $0.shiftV += 1 } }
                nudgeButton("arrow.down", String(localized: "Nudge down")) { onUpdateStamp(stamp.id) { $0.shiftV -= 1 } }
                nudgeButton("arrow.right", String(localized: "Nudge right")) { onUpdateStamp(stamp.id) { $0.shiftU += 1 } }
            }
        }

        // Filament for raised text when several spools are in play.
        if !stamp.isEngrave && amsColorsHex.count > 1 {
            HStack(spacing: 6) {
                Text("Text filament")
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(.white.opacity(0.72))
                ForEach(Array(amsColorsHex.enumerated()), id: \.offset) { idx, hex in
                    let slot = idx + 1
                    let selected = stamp.extruder == slot || (stamp.extruder == 0 && idx == 0)
                    Button { onUpdateStamp(stamp.id) { $0.extruder = slot } } label: {
                        Circle()
                            .fill(Self.swatch(hex))
                            .frame(width: 22, height: 22)
                            .overlay(
                                Circle().strokeBorder(
                                    selected ? Color.LanternGold : .white.opacity(0.35),
                                    lineWidth: selected ? 2 : 1
                                )
                            )
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Filament \(slot)")
                }
            }
        }
    }

    private func nudgeButton(_ icon: String, _ label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon)
                .font(.system(size: 13, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: 30, height: 30)
                .background(.white.opacity(0.12), in: RoundedRectangle(cornerRadius: 8, style: .circular))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }

    private static func swatch(_ hex: String) -> Color {
        let rgb = ViewportColors.rgb(hex: hex, fallback: SIMD3<Float>(0.565, 0.643, 0.682))
        return Color(red: Double(rgb.x), green: Double(rgb.y), blue: Double(rgb.z))
    }
}

private struct TextFitWarningRow: View {
    let warning: TextFitWarning

    var body: some View {
        let tint = warning.blocking ? Color(argb: 0xFFFF7043) : Color.LanternGold
        HStack(alignment: .center, spacing: 6) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.system(size: 12))
                .foregroundStyle(tint)
            Text(warning.message)
                .font(.system(size: 11))
                .foregroundStyle(.white.opacity(0.9))
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 6)
        .background(tint.opacity(0.14), in: RoundedRectangle(cornerRadius: 8, style: .circular))
    }
}

private struct CompactSlider: View {
    let label: String
    let valueText: String
    let value: Float
    let range: ClosedRange<Float>
    let onChange: (Float) -> Void

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text(label)
                    .font(.system(size: 10, weight: .medium))
                    .foregroundStyle(.white.opacity(0.72))
                Spacer()
                Text(valueText)
                    .font(.system(size: 11, weight: .semibold).monospacedDigit())
                    .foregroundStyle(.white)
            }
            Slider(
                value: Binding(
                    get: { min(max(value, range.lowerBound), range.upperBound) },
                    set: { onChange($0) }
                ),
                in: range
            )
            .tint(Color.LanternGold)
            .controlSize(.small)
        }
        .frame(maxWidth: .infinity)
    }
}
