//
//  SkipPartSheet.swift
//
//  Port of `android/app/src/main/java/world/yemyat/slicepilot/ui/SkipPartSheet.kt`.
//  Mid-print object cancellation sheet for Klipper/COSMOS printers running `[exclude_object]`:
//  renders a top-down bed footprint map alongside the list of parts so the user can cancel
//  a failed part without aborting the whole print.
//

import SliceKit
import SwiftUI

struct SkipPartSheet: View {
    let status: PrintStatus
    let onExclude: (String) -> Void
    let onDismiss: () -> Void

    @Environment(\.appColorScheme) private var colors
    @State private var pendingSkip: PrintObject? = nil

    private var remainingCount: Int {
        status.objects.filter { !status.excludedObjects.contains($0.name) }.count
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Space.md) {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Skip part")
                            .font(.system(size: 20, weight: .bold))
                            .foregroundStyle(colors.onSurface)
                        Text("\(remainingCount) of \(status.objects.count) active")
                            .font(.system(size: 13))
                            .foregroundStyle(colors.onSurfaceVariant)
                    }
                    Spacer()
                    Button("Done", action: onDismiss)
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(colors.primary)
                        .buttonStyle(.plain)
                }

                let hasGeometry = status.objects.contains { $0.center != nil || $0.polygon.count >= 3 }
                if hasGeometry {
                    ExcludeObjectBedMap(
                        objects: status.objects,
                        excluded: status.excludedObjects,
                        current: status.currentObject
                    )
                    .frame(maxWidth: .infinity)
                    .aspectRatio(1.0, contentMode: .fit)
                }

                BrandSectionLabel(text: String(localized: "Objects on plate"))

                VStack(spacing: Space.xs) {
                    ForEach(status.objects) { obj in
                        let isExcluded = status.excludedObjects.contains(obj.name)
                        let isCurrent = status.currentObject == obj.name
                        let canSkip = !isExcluded && remainingCount > 1

                        HStack(spacing: 12) {
                            Image(systemName: isExcluded ? "nosign" : "cube.fill")
                                .font(.system(size: 16))
                                .foregroundStyle(
                                    isExcluded ? colors.error : (isCurrent ? Color.BrandCyan : Color.LanternGold)
                                )
                                .frame(width: 24)

                            VStack(alignment: .leading, spacing: 2) {
                                Text(obj.name)
                                    .font(.system(size: 14, weight: .semibold))
                                    .foregroundStyle(isExcluded ? colors.onSurfaceVariant : colors.onSurface)
                                    .strikethrough(isExcluded)
                                    .lineLimit(1)
                                if isExcluded {
                                    Text("Skipped")
                                        .font(.system(size: 11, weight: .medium))
                                        .foregroundStyle(colors.error)
                                } else if isCurrent {
                                    Text("Printing now")
                                        .font(.system(size: 11, weight: .medium))
                                        .foregroundStyle(Color.BrandCyan)
                                }
                            }

                            Spacer()

                            if !isExcluded {
                                Button {
                                    pendingSkip = obj
                                } label: {
                                    Text("Skip")
                                        .font(.system(size: 12, weight: .semibold))
                                        .foregroundStyle(canSkip ? colors.error : colors.onSurfaceVariant)
                                        .padding(.horizontal, 12)
                                        .padding(.vertical, 6)
                                        .overlay(
                                            RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                                                .strokeBorder(
                                                    canSkip ? colors.error.opacity(0.6) : colors.outlineVariant,
                                                    lineWidth: 1
                                                )
                                        )
                                }
                                .buttonStyle(.plain)
                                .disabled(!canSkip)
                            }
                        }
                        .padding(.horizontal, 14)
                        .padding(.vertical, 10)
                        .background(colors.surfaceVariant.opacity(0.55), in: RoundedRectangle(cornerRadius: Radius.md, style: .circular))
                    }
                }

                if remainingCount <= 1 {
                    Text("Only one active part remains — use Stop print if you want to cancel the entire job.")
                        .font(.system(size: 12))
                        .foregroundStyle(colors.onSurfaceVariant)
                }
            }
            .padding(.horizontal, Space.lg)
            .padding(.vertical, Space.md)
        }
        .background(colors.surface)
        .alert(
            "Skip this part?",
            isPresented: Binding(
                get: { pendingSkip != nil },
                set: { if !$0 { pendingSkip = nil } }
            ),
            presenting: pendingSkip
        ) { target in
            Button("Skip part", role: .destructive) {
                pendingSkip = nil
                onExclude(target.name)
            }
            Button("Keep printing", role: .cancel) {
                pendingSkip = nil
            }
        } message: { target in
            Text("The printer will stop printing \"\(target.name)\" and continue with the remaining parts. A skipped part cannot be resumed during this print.")
        }
    }
}

private struct ExcludeObjectBedMap: View {
    let objects: [PrintObject]
    let excluded: Set<String>
    let current: String?

    @Environment(\.appColorScheme) private var colors

    private var maxCoord: CGFloat {
        var maxVal: Float = 256
        for o in objects {
            if let c = o.center {
                maxVal = max(maxVal, max(c.x, c.y) + 12)
            }
            for pt in o.polygon {
                maxVal = max(maxVal, max(pt.x, pt.y) + 12)
            }
        }
        return CGFloat(maxVal)
    }

    var body: some View {
        Canvas { ctx, size in
            let inset: CGFloat = 12
            let side = max(1, min(size.width, size.height) - inset * 2)
            let ox = (size.width - side) / 2
            let oy = (size.height - side) / 2
            let scaleMax = maxCoord

            func mapPt(_ pt: PrintObject.Point2D) -> CGPoint {
                let nx = min(max(CGFloat(pt.x) / scaleMax, 0), 1)
                let ny = 1 - min(max(CGFloat(pt.y) / scaleMax, 0), 1)
                return CGPoint(x: ox + nx * side, y: oy + ny * side)
            }

            let gridColor = colors.outlineVariant.opacity(0.35)
            for i in 0...4 {
                let f = CGFloat(i) / 4.0
                var vLine = Path()
                vLine.move(to: CGPoint(x: ox + f * side, y: oy))
                vLine.addLine(to: CGPoint(x: ox + f * side, y: oy + side))
                ctx.stroke(vLine, with: .color(gridColor), lineWidth: 1)

                var hLine = Path()
                hLine.move(to: CGPoint(x: ox, y: oy + f * side))
                hLine.addLine(to: CGPoint(x: ox + side, y: oy + f * side))
                ctx.stroke(hLine, with: .color(gridColor), lineWidth: 1)
            }

            for obj in objects {
                let isExcluded = excluded.contains(obj.name)
                let isCurrent = obj.name == current
                let fill: Color = isExcluded ? colors.error.opacity(0.16)
                    : (isCurrent ? Color.BrandCyan.opacity(0.36) : Color.LanternGold.opacity(0.26))
                let stroke: Color = isExcluded ? colors.error.opacity(0.7)
                    : (isCurrent ? Color.BrandCyan : Color.LanternGold)

                if obj.polygon.count >= 3 {
                    var path = Path()
                    path.move(to: mapPt(obj.polygon[0]))
                    for pt in obj.polygon.dropFirst() {
                        path.addLine(to: mapPt(pt))
                    }
                    path.closeSubpath()
                    ctx.fill(path, with: .color(fill))
                    ctx.stroke(path, with: .color(stroke), lineWidth: isCurrent ? 3 : 2)
                } else if let c = obj.center {
                    let center = mapPt(c)
                    let rect = CGRect(x: center.x - 10, y: center.y - 10, width: 20, height: 20)
                    let circle = Path(ellipseIn: rect)
                    ctx.fill(circle, with: .color(fill))
                    ctx.stroke(circle, with: .color(stroke), lineWidth: 2.5)
                }
            }
        }
        .background(colors.surfaceVariant.opacity(0.5), in: RoundedRectangle(cornerRadius: Radius.md, style: .circular))
        .overlay(
            RoundedRectangle(cornerRadius: Radius.md, style: .circular)
                .strokeBorder(Color.LanternGold.opacity(0.22), lineWidth: 1)
        )
    }
}
