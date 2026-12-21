//
//  MeshGeometry.swift
//
//  Port of `android/app/src/main/java/world/yemyat/slicepilot/model/MeshPart.kt` (the part record,
//  the packing rows, and `PartPlacement`) plus the *data* half of
//  `android/app/src/main/java/world/yemyat/slicepilot/model/MeshData.kt`.
//
//  Why Print setup cannot be ported without them: the tab's first card answers "what is this print"
//  with a bounding box, and every one of its numbers - `fits`, the "Model 62.4×62.4×10.0 mm" line,
//  the per-part dimensions in the parts sheet, the height the slicer will reach - comes from these two
//  files. Porting the UI without them would mean inventing the numbers on the SwiftUI side, which is
//  exactly the drift the port contract forbids.
//
//  Not ported here: the Kotlin STL/3MF *parsers* (`MeshData.kt:71`'s `ModelParser` dispatches to
//  `ThreeMFParser` / `StlParser`, ~430 lines). On iOS the mesh comes from the shared C++ core behind `SliceEngine`
//  (Phase 2), not from a Kotlin parser, so this file carries the type and the maths, and the engine
//  fills it. Until Phase 2 `SliceEngine` is a stub, so a view model hands the UI `mesh == nil` - which
//  is a real state this code already handles, the same one Android shows while a file is unchosen.
//

import Foundation

// MARK: - MeshData

/// A parsed model: the shared vertex/index buffers, the whole-model bounding box, and the parts the
/// file is made of.
///
/// `MeshData.kt:10`. A parsed file used to collapse into a single anonymous blob, which is why a 3MF
/// holding two small parts could only be printed as one lump; the part table is what let that be fixed,
/// and Print setup reads it to decide whether the plate can hold the layout.
public struct MeshData: Hashable, Sendable {
    public let positions: [Float]
    public let normals: [Float]
    public let indices: [Int]
    public let minX: Float
    public let minY: Float
    public let minZ: Float
    public let maxX: Float
    public let maxY: Float
    public let maxZ: Float

    /// The parts the file declares; empty means an older library, and `partsForRendering` answers with
    /// one anonymous part so no caller ever has to branch on "is this multi-part".
    public let parts: [MeshPart]

    /// Which extruder each triangle belongs to, when the file says (`triExtruders`); feeds
    /// ``MultiColourMapping/parseInspectJson(_:triExtruders:)``.
    public let triExtruders: [Int]?

    public init(
        positions: [Float],
        normals: [Float],
        indices: [Int],
        minX: Float,
        minY: Float,
        minZ: Float,
        maxX: Float,
        maxY: Float,
        maxZ: Float,
        parts: [MeshPart] = [],
        triExtruders: [Int]? = nil
    ) {
        self.positions = positions
        self.normals = normals
        self.indices = indices
        self.minX = minX
        self.minY = minY
        self.minZ = minZ
        self.maxX = maxX
        self.maxY = maxY
        self.maxZ = maxZ
        self.parts = parts
        self.triExtruders = triExtruders
    }

    public var centerX: Float { (minX + maxX) / 2 }
    public var centerY: Float { (minY + maxY) / 2 }
    public var centerZ: Float { (minZ + maxZ) / 2 }

    /// Always at least one part, so callers never branch on "is this a multi-part mesh".
    /// `MeshData.kt:36`.
    public var partsForRendering: [MeshPart] {
        guard parts.isEmpty else { return parts }
        return [
            MeshPart(
                name: String(localized: "Model"),
                vertexOffset: 0,
                vertexCount: positions.count / 3,
                indexOffset: 0,
                indexCount: indices.count,
                minX: minX, minY: minY, minZ: minZ,
                maxX: maxX, maxY: maxY, maxZ: maxZ
            ),
        ]
    }

    /// The 0-based filament indices (tool T<n>) each entry of ``partsForRendering`` prints with,
    /// ascending, so the UI can say what colour a piece or a plate gets. `nil` for a single-colour
    /// mesh. `MeshData.kt filamentsPerPart`.
    public func filamentsPerPart() -> [[Int]]? {
        guard let ext = triExtruders, ext.count * 3 == indices.count else { return nil }
        return partsForRendering.map { part in
            let first = min(max(part.indexOffset / 3, 0), ext.count)
            let last = min(max((part.indexOffset + part.indexCount) / 3, first), ext.count)
            var used = Set<Int>()
            for t in first..<last { used.insert(max(ext[t] - 1, 0)) }
            return used.sorted()
        }
    }

    /// `MeshData.kt:57` - the circumradius of the authored box (clamped to 1 mm so a degenerate mesh
    /// still gives the preview a usable radius).
    public var maxRadius: Float {
        let hx = (maxX - minX) / 2
        let hy = (maxY - minY) / 2
        let hz = (maxZ - minZ) / 2
        return max(1, (hx * hx + hy * hy + hz * hz).squareRoot())
    }
}

// MARK: - MeshPart

/// One printable part inside a ``MeshData``.
///
/// `MeshPart.kt:19`. A part is a *range* of the shared vertex/index buffers (not a copy of them): the
/// renderer draws each range with its own matrix, the slicer rebuilds one model object per range, and
/// the UI can address parts by name.
public struct MeshPart: Hashable, Sendable {
    /// Floats per part in a pose row (11 ``ModelTransform`` values including scale + the print flag).
    public static let poseRowFloats = 12

    /// Floats per part in the native parser's row table: the four range values followed by the authored
    /// bounding box, so one array carries the whole table while the names travel in a parallel string
    /// array. `MeshPart.kt:80`.
    public static let rowFloats = 10

    public let name: String
    /// First vertex of this part in ``MeshData/positions`` / 3.
    public let vertexOffset: Int
    public let vertexCount: Int
    /// First index of this part in ``MeshData/indices`` (indices, not bytes).
    public let indexOffset: Int
    /// Number of indices, i.e. triangles * 3.
    public let indexCount: Int
    /// Authored bounding box - where the file put the part, before any user pose.
    public let minX: Float
    public let minY: Float
    public let minZ: Float
    public let maxX: Float
    public let maxY: Float
    public let maxZ: Float

    public init(
        name: String,
        vertexOffset: Int,
        vertexCount: Int,
        indexOffset: Int,
        indexCount: Int,
        minX: Float,
        minY: Float,
        minZ: Float,
        maxX: Float,
        maxY: Float,
        maxZ: Float
    ) {
        self.name = name
        self.vertexOffset = vertexOffset
        self.vertexCount = vertexCount
        self.indexOffset = indexOffset
        self.indexCount = indexCount
        self.minX = minX
        self.minY = minY
        self.minZ = minZ
        self.maxX = maxX
        self.maxY = maxY
        self.maxZ = maxZ
    }

    public var halfX: Float { max(0, (maxX - minX) / 2) }
    public var halfY: Float { max(0, (maxY - minY) / 2) }
    public var halfZ: Float { max(0, (maxZ - minZ) / 2) }
    public var centerX: Float { (minX + maxX) / 2 }
    public var centerY: Float { (minY + maxY) / 2 }
    public var width: Float { maxX - minX }
    public var depth: Float { maxY - minY }
    public var height: Float { maxZ - minZ }

    /// The pose that leaves this part where the file authored it, on a W×H plate. `MeshPart.kt:50`.
    public func poseAt(plateW: Float, plateH: Float) -> ModelTransform {
        ModelTransform(offsetX: centerX - plateW / 2, offsetY: centerY - plateH / 2)
    }

    /// What the plate has to hold when the part sits in `pose`: width, depth, height (mm).
    /// `MeshPart.kt:57`.
    public func footprint(_ pose: ModelTransform) -> [Float] {
        pose.extents(halfX, halfY, halfZ)
    }

    /// This part's row for the native `setPartPoses` call: the pose plus whether it is printed.
    /// `MeshPart.kt:62`.
    public func poseRow(_ pose: ModelTransform, print: Bool) -> [Float] {
        pose.toArray() + [print ? 1 : 0]
    }

    /// Decodes a native row table (and its names) into parts; a partial row at the tail is dropped
    /// rather than guessed at. `MeshPart.kt:86`.
    public static func fromRows(_ rows: [Float], names: [String]) -> [MeshPart] {
        var out: [MeshPart] = []
        var i = 0
        while (i + 1) * rowFloats <= rows.count {
            let o = i * rowFloats
            out.append(
                MeshPart(
                    name: names.indices.contains(i)
                        ? (names[i].trimmingCharacters(in: .whitespaces).isEmpty ? String(localized: "Part \(i + 1)") : names[i])
                        : String(localized: "Part \(i + 1)"),
                    vertexOffset: Int(rows[o]),
                    vertexCount: Int(rows[o + 1]),
                    indexOffset: Int(rows[o + 2]),
                    indexCount: Int(rows[o + 3]),
                    minX: rows[o + 4],
                    minY: rows[o + 5],
                    minZ: rows[o + 6],
                    maxX: rows[o + 7],
                    maxY: rows[o + 8],
                    maxZ: rows[o + 9]
                )
            )
            i += 1
        }
        return out
    }
}

// MARK: - PackRow

/// One row ("shelf") of a packed layout: which parts sit in it, and how big it is. `MeshPart.kt:100`.
struct PackRow {
    let partIndices: [Int]
    /// X of each entry's cell, measured from the left edge of the row.
    let cellLeft: [Float]
    let width: Float
    let depth: Float
}

// MARK: - PartPlacement

/// Where the parts of a model sit on a plate, and whether they will fit there.
///
/// `MeshPart.kt:116`. Three rules keep the answer honest instead of "optimistic":
/// - a single part stays centred on the plate (the behaviour every release before parts existed had,
///   and what an STL authored around the origin needs),
/// - several parts keep the layout the file authored whenever that layout fits, and
/// - only when it does not fit do they get packed tighter - the "two small models on one 3MF are too
///   wide for the plate" complaint.
public enum PartPlacement {
    /// Gap kept between parts when packing, in mm. `MeshPart.kt:118`.
    public static let packMarginMm: Float = 3

    /// The flat payload the native `setPartPoses` wants for `poses` and `included`, in part order, or
    /// nil when `mesh` has no pieces of its own (a plain STL, or a decimated copy) so the caller keeps
    /// using the single transform. `MeshPart.kt:125`.
    public static func poseRows(
        _ mesh: MeshData,
        poses: [ModelTransform],
        skipped: Set<Int> = []
    ) -> [Float]? {
        let parts = mesh.partsForRendering
        guard parts.count >= 2, !mesh.parts.isEmpty else { return nil }
        var rows = [Float](repeating: 0, count: parts.count * MeshPart.poseRowFloats)
        for i in 0..<parts.count {
            let pose = poses.indices.contains(i) ? poses[i] : ModelTransform()
            let row = parts[i].poseRow(pose, print: !skipped.contains(i))
            for (j, value) in row.enumerated() {
                rows[i * MeshPart.poseRowFloats + j] = value
            }
        }
        return rows
    }

    /// The pose that centres a part on the plate - the pre-parts behaviour. `MeshPart.kt:143`.
    public static var centeredPose: ModelTransform { ModelTransform() }

    /// Default poses for every part of `mesh` on a `plateW`×`plateH` plate: the authored layout when it
    /// fits, otherwise the tightest shelf packing that does. `MeshPart.kt:150`.
    public static func defaultPoses(_ mesh: MeshData, plateW: Float, plateH: Float) -> [ModelTransform] {
        let parts = mesh.partsForRendering
        let single = parts.count < 2
        let authored = single ? [centeredPose] : parts.map { $0.poseAt(plateW: plateW, plateH: plateH) }
        if single { return authored }
        let f = unionFootprint(parts, authored)
        if f.width <= plateW && f.depth <= plateH { return authored }
        return packedPoses(parts, plateW: plateW, plateH: plateH) ?? authored
    }

    /// Pack `parts` into rows across the plate, widest first, and return one pose per part in the
    /// original part order, or nil when even the tightest packing is bigger than the plate.
    /// `MeshPart.kt:163`.
    public static func packedPoses(
        _ parts: [MeshPart],
        plateW: Float,
        plateH: Float,
        margin: Float = packMarginMm
    ) -> [ModelTransform]? {
        if parts.isEmpty { return [] }
        let order = parts.indices.sorted { a, b in
            (parts[a].width, parts[a].depth) > (parts[b].width, parts[b].depth)
        }
        let cellW = order.map { parts[$0].width + margin }
        let cellD = order.map { parts[$0].depth + margin }
        guard let widest = cellW.max(), let deepest = cellD.max(),
              widest <= plateW, deepest <= plateH else { return nil }

        var rows: [PackRow] = []
        var rowParts: [Int] = []
        var rowLeft: [Float] = []
        var rowW: Float = 0
        var rowD: Float = 0
        for (slot, partIndex) in order.enumerated() {
            if !rowParts.isEmpty && rowW + cellW[slot] > plateW {
                rows.append(PackRow(partIndices: rowParts, cellLeft: rowLeft, width: rowW, depth: rowD))
                rowParts = []
                rowLeft = []
                rowW = 0
                rowD = 0
            }
            rowParts.append(partIndex)
            rowLeft.append(rowW)
            rowW += cellW[slot]
            rowD = max(rowD, cellD[slot])
        }
        if !rowParts.isEmpty {
            rows.append(PackRow(partIndices: rowParts, cellLeft: rowLeft, width: rowW, depth: rowD))
        }

        let blockW = rows.map(\.width).max() ?? 0
        let blockD = rows.reduce(0) { $0 + $1.depth }
        if blockW > plateW || blockD > plateH { return nil }

        // A pose places the part's centre at (plate centre + offset), so a target centre is expressed
        // as offset = target − plate centre; the padding centres the block.
        var poses = [ModelTransform?](repeating: nil, count: parts.count)
        let padX = (plateW - blockW) / 2
        var curY = (plateH - blockD) / 2
        for row in rows {
            for (slot, partIndex) in row.partIndices.enumerated() {
                let part = parts[partIndex]
                poses[partIndex] = ModelTransform(
                    offsetX: padX + row.cellLeft[slot] + part.width / 2 - plateW / 2,
                    offsetY: curY + row.depth / 2 - plateH / 2
                )
            }
            curY += row.depth
        }
        return poses.contains(nil) ? nil : poses.compactMap { $0 }
    }

    /// Pack only `includedIndices` into rows across the plate, keeping skipped parts at their
    /// existing poses. `MeshPart.kt:packedSubsetPoses`.
    public static func packedSubsetPoses(
        _ parts: [MeshPart],
        includedIndices: Set<Int>,
        plateW: Float,
        plateH: Float,
        currentPoses: [ModelTransform]? = nil,
        margin: Float = packMarginMm
    ) -> [ModelTransform]? {
        let active = parts.indices.filter { includedIndices.contains($0) }
        guard !active.isEmpty else {
            return currentPoses ?? Array(repeating: ModelTransform(), count: parts.count)
        }
        let subParts = active.map { parts[$0] }
        guard let packedSub = packedPoses(subParts, plateW: plateW, plateH: plateH, margin: margin) else {
            return nil
        }
        var out = (0..<parts.count).map { i in
            currentPoses.flatMap { $0.indices.contains(i) ? $0[i] : nil } ?? ModelTransform()
        }
        for (slot, partIdx) in active.enumerated() {
            var next = out[partIdx]
            next.offsetX = packedSub[slot].offsetX
            next.offsetY = packedSub[slot].offsetY
            out[partIdx] = next
        }
        return out
    }

    /// Centre the authored layout of `includedIndices` onto the build plate (falling back to
    /// `packedSubsetPoses` if the combined footprint exceeds `plateW × plateH`). `MeshPart.kt:279`.
    public static func centerPartsOnPlate(
        _ parts: [MeshPart],
        includedIndices: Set<Int>,
        plateW: Float,
        plateH: Float,
        currentPoses: [ModelTransform]? = nil
    ) -> [ModelTransform] {
        var out = (0..<parts.count).map { i in
            currentPoses.flatMap { $0.indices.contains(i) ? $0[i] : nil } ?? ModelTransform()
        }
        let active = parts.indices.filter { includedIndices.contains($0) }
        guard !active.isEmpty else { return out }

        var minX = Float.greatestFiniteMagnitude
        var minY = Float.greatestFiniteMagnitude
        var maxX = -Float.greatestFiniteMagnitude
        var maxY = -Float.greatestFiniteMagnitude
        for idx in active {
            let p = parts[idx]
            minX = min(minX, p.minX)
            maxX = max(maxX, p.maxX)
            minY = min(minY, p.minY)
            maxY = max(maxY, p.maxY)
        }
        let cx = (minX + maxX) * 0.5
        let cy = (minY + maxY) * 0.5
        for idx in active {
            let p = parts[idx]
            var next = out[idx]
            next.offsetX = p.centerX - cx
            next.offsetY = p.centerY - cy
            out[idx] = next
        }
        let width = maxX - minX
        let depth = maxY - minY
        if width <= plateW && depth <= plateH { return out }
        return packedSubsetPoses(parts, includedIndices: includedIndices, plateW: plateW, plateH: plateH, currentPoses: out) ?? out
    }

    /// Width and depth (mm) the plate has to hold for these poses. `MeshPart.kt:212`.
    ///
    /// A pose says where the part's centre sits relative to the plate centre, so the plate centre
    /// cancels out of a relative footprint and offsets are enough.
    public static func unionFootprint(
        _ parts: [MeshPart],
        _ poses: [ModelTransform],
        included: [Bool] = []
    ) -> (width: Float, depth: Float) {
        guard let b = unionBounds(parts, poses, included: included) else { return (0, 0) }
        return (b.maxX - b.minX, b.maxY - b.minY)
    }

    /// The box (mm, relative to the plate centre) the included pieces cover in `poses`, or nil
    /// when no piece is included. `PartPlacement.unionBounds` in `MeshPart.kt`.
    public static func unionBounds(
        _ parts: [MeshPart],
        _ poses: [ModelTransform],
        included: [Bool] = []
    ) -> (minX: Float, minY: Float, maxX: Float, maxY: Float)? {
        guard !parts.isEmpty else { return nil }
        var minX = Float.greatestFiniteMagnitude
        var minY = Float.greatestFiniteMagnitude
        var maxX = -Float.greatestFiniteMagnitude
        var maxY = -Float.greatestFiniteMagnitude
        var seen = false
        for i in 0..<parts.count {
            if !included.isEmpty && !(included.indices.contains(i) ? included[i] : true) { continue }
            let pose = poses.indices.contains(i) ? poses[i] : ModelTransform()
            let ext = parts[i].footprint(pose)
            let x = pose.offsetX
            let y = pose.offsetY
            minX = min(minX, x - ext[0])
            maxX = max(maxX, x + ext[0])
            minY = min(minY, y - ext[1])
            maxY = max(maxY, y + ext[1])
            seen = true
        }
        guard seen else { return nil }
        return (minX, minY, maxX, maxY)
    }

    /// Full height (mm) the printed pieces reach in `poses`. `MeshPart.kt:239`.
    ///
    /// ``MeshPart/footprint(_:)`` reports the half-height (the same value doubles to a piece's real
    /// height), so the answer is twice the tallest printed piece - or 0 when every piece is skipped,
    /// which is a real state the UI offers and would make `max` throw. One copy of that maths now
    /// serves the setup sheet's height readout, the plate check and the slicing view's reveal band.
    public static func printedHeightMm(
        _ parts: [MeshPart],
        _ poses: [ModelTransform],
        skipped: Set<Int> = []
    ) -> Float {
        let printed = parts.indices.filter { !skipped.contains($0) }
        guard let tallest = printed.max(by: { a, b in
            partHeight(parts, poses, a) < partHeight(parts, poses, b)
        }) else { return 0 }
        return partHeight(parts, poses, tallest) * 2
    }

    private static func partHeight(_ parts: [MeshPart], _ poses: [ModelTransform], _ index: Int) -> Float {
        let pose = poses.indices.contains(index) ? poses[index] : ModelTransform()
        return parts[index].footprint(pose)[2]
    }

    /// True when every included part lies inside the plate and under the plate height. `MeshPart.kt:253`.
    public static func fits(
        _ mesh: MeshData,
        poses: [ModelTransform],
        included: [Bool],
        plateW: Float,
        plateH: Float,
        plateZ: Float
    ) -> Bool {
        let parts = mesh.partsForRendering
        guard !parts.isEmpty else { return false }
        let f = unionFootprint(parts, poses, included: included)
        let skipped = Set(parts.indices.filter { !included.isEmpty && !($0 < included.count ? included[$0] : true) })
        return f.width <= plateW && f.depth <= plateH && printedHeightMm(parts, poses, skipped: skipped) <= plateZ
    }
}
