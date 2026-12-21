//
//  FlushMatrixEditor.swift
//
//  Port of `android/app/src/main/java/world/yemyat/slicepilot/ui/FlushMatrixEditor.kt`.
//
//  Per-pair flush volume editor: the n x n matrix for the colours the next slice swaps between,
//  row = the colour being purged out, column = the colour coming in. Each cell shows the volume the
//  engine computes (`SliceEngine.computeFlushMatrix`, the same code the slice runs) until the user
//  overrides it; overrides are stored per colour pair in `SliceConfig.flushPairs`.
//

import SliceKit
import SwiftUI

struct FlushMatrixEditor: View {
    @ObservedObject var vm: PrintSetupViewModel
    let swapSet: FlushSwapSet
    var onDismiss: () -> Void

    @Environment(\.appColorScheme) private var colors
    @State private var computed: [[Int]]? = nil
    @State private var failed = false
    @State private var editing: Cell? = nil
    @State private var input = ""

    private struct Cell: Identifiable, Equatable {
        let r: Int
        let c: Int
        var id: String { "\(r)-\(c)" }
    }

    private var colours: [String] { swapSet.colours }

    private func key(_ r: Int, _ c: Int) -> String? { flushPairKey(colours[r], colours[c]) }
    private func edited(_ r: Int, _ c: Int) -> Int? { key(r, c).flatMap { vm.config.flushPairs[$0] } }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: Space.md) {
                    Text(
                        String(localized: "mm³ purged when changing from a row colour to a column colour. Tap a value to change it.")
                            + (vm.config.flushMultiplier.map {
                                " " + String(localized: "The \(flushMultiplierLabel($0)) multiplier applies on top.")
                            } ?? "")
                    )
                    .styled(Typography.bodySmall)
                    .foregroundStyle(colors.onSurfaceVariant)

                    if failed {
                        Text("Couldn't compute the volumes for these filaments.")
                            .styled(Typography.bodySmall)
                            .foregroundStyle(colors.error)
                    } else if let computed {
                        grid(computed)
                    } else {
                        ProgressView().frame(maxWidth: .infinity, minHeight: 120)
                    }
                }
                .padding(Space.lg)
            }
            .background(colors.surface)
            .navigationTitle("Flushing volumes")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    if editedCount > 0 {
                        Button("Reset all") {
                            for r in colours.indices { for c in colours.indices where r != c {
                                vm.setFlushPair(from: colours[r], to: colours[c], volume: nil)
                            } }
                        }
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done", action: onDismiss)
                }
            }
        }
        .task(id: swapSet) {
            computed = await vm.computedFlushMatrix(swapSet)
            failed = computed == nil
        }
        .alert(
            "Flush volume",
            isPresented: Binding(get: { editing != nil }, set: { if !$0 { editing = nil } }),
            presenting: editing
        ) { cell in
            TextField("mm³", text: $input)
                .keyboardType(.numberPad)
            Button("Save") { save(cell) }
            if edited(cell.r, cell.c) != nil {
                Button("Use computed") {
                    vm.setFlushPair(from: colours[cell.r], to: colours[cell.c], volume: nil)
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: { cell in
            Text("Tool \(cell.r + 1) → tool \(cell.c + 1). Computed: \(computed?[cell.r][cell.c] ?? 0) mm³ (max \(maxFlushVolume)).")
        }
    }

    private var editedCount: Int {
        colours.indices.reduce(0) { sum, r in
            sum + colours.indices.filter { c in r != c && edited(r, c) != nil }.count
        }
    }

    /// Typing the computed value back in is the same as "use computed".
    private func save(_ cell: Cell) {
        guard let value = Int(input.filter(\.isNumber)), value <= maxFlushVolume else { return }
        let auto = computed?[cell.r][cell.c]
        vm.setFlushPair(from: colours[cell.r], to: colours[cell.c], volume: value == auto ? nil : value)
    }

    private func grid(_ computed: [[Int]]) -> some View {
        let cellWidth: CGFloat = 58
        let cellHeight: CGFloat = 44
        return ScrollView(.horizontal, showsIndicators: false) {
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 4) {
                    Text("from ↓ to →")
                        .font(.system(size: 10))
                        .foregroundStyle(colors.onSurfaceVariant)
                        .frame(width: cellWidth)
                    ForEach(colours.indices, id: \.self) { i in
                        swatch(colours[i], number: i + 1).frame(width: cellWidth)
                    }
                }
                ForEach(colours.indices, id: \.self) { r in
                    HStack(spacing: 4) {
                        swatch(colours[r], number: r + 1).frame(width: cellWidth)
                        ForEach(colours.indices, id: \.self) { c in
                            cell(r: r, c: c, computed: computed[r][c], width: cellWidth, height: cellHeight)
                        }
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func cell(r: Int, c: Int, computed: Int, width: CGFloat, height: CGFloat) -> some View {
        if r == c {
            Text("–")
                .font(.system(size: 13))
                .foregroundStyle(colors.onSurfaceVariant)
                .frame(width: width, height: height)
        } else {
            let override = edited(r, c)
            Button {
                input = String(override ?? computed)
                editing = Cell(r: r, c: c)
            } label: {
                Text(String(override ?? computed))
                    .font(.system(size: 13, weight: override != nil ? .bold : .medium))
                    .foregroundStyle(override != nil ? colors.primary : colors.onSurface)
                    .frame(width: width, height: height)
                    .background(
                        override != nil ? colors.primary.opacity(0.14) : colors.surfaceVariant.opacity(0.6),
                        in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                    )
            }
            .buttonStyle(.plain)
            .accessibilityLabel(
                override != nil
                    ? "Tool \(r + 1) to tool \(c + 1), \(override ?? computed) cubic millimetres, edited"
                    : "Tool \(r + 1) to tool \(c + 1), \(computed) cubic millimetres"
            )
        }
    }

    /// A spool chip: its colour, numbered like the tool (T1, T2, ...) the rest of the app shows.
    private func swatch(_ hex: String, number: Int) -> some View {
        let fill = filamentColor(hex) ?? colors.outline
        return Text("\(number)")
            .font(.system(size: 12, weight: .bold))
            .foregroundStyle(isLight(hex) ? Color.black : Color.white)
            .frame(width: 30, height: 30)
            .background(fill, in: Circle())
            .overlay(Circle().strokeBorder(colors.outline.opacity(0.5), lineWidth: 1))
    }

    private func isLight(_ hex: String) -> Bool {
        guard let norm = MultiColourMapping.normalizeHex(hex), let v = Int(norm.dropFirst(), radix: 16) else { return false }
        let r = Double((v >> 16) & 0xFF), g = Double((v >> 8) & 0xFF), b = Double(v & 0xFF)
        return (0.299 * r + 0.587 * g + 0.114 * b) / 255 > 0.6
    }
}
