import CxxStdlib
import Foundation
import SliceCore

/// Swift handle on the native slicer — the iOS counterpart of
/// `android/app/src/main/java/world/yemyat/slicepilot/NativeLib.kt`.
///
/// Backed by `core/src/slice_engine.cpp` compiled into `libslice_core_ios.a` and linked into
/// `SliceCore` (Phase 2 of ios/PORTING.md).
public enum SliceEngine {
    /// Mirrors `NativeLib.isLoaded`: true once the linked native engine has loaded the profiles.
    public static var isLoaded: Bool { slicepilot.isLoaded() }

    private static func swiftString(_ cxx: std.string) -> String {
        let copy = cxx
        return String(cString: copy.__c_strUnsafe())
    }

    /// Engine version string, i.e. `nativeGetVersion()`.
    public static var version: String { swiftString(slicepilot.version()) }

    /// `nativeGetError()` — the failure text of the last operation.
    public static var lastError: String { swiftString(slicepilot.lastError()) }

    /// `nativeInit(dataDir, resDir)`: point the engine at the writable data dir and the
    /// directory holding the bundled `profiles/` tree.
    @discardableResult
    public static func initialize(dataDirectory: URL, resourcesDirectory: URL) -> Bool {
        dataDirectory.withUnsafeFileSystemRepresentation { data in
            resourcesDirectory.withUnsafeFileSystemRepresentation { res in
                guard let data, let res else { return false }
                return slicepilot.initialize(std.string(data), std.string(res))
            }
        }
    }

    /// Locate the bundled `profiles/` resource directory inside `Bundle.module` (or `Bundle.main`),
    /// create the app's writable `Application Support/SlicePilot` data directory, and initialize
    /// the native `PresetBundle`. Safe to call multiple times (no-ops once loaded).
    @discardableResult
    public static func initializeBundledEngine() -> Bool {
        if isLoaded { return true }
        guard let resDir = bundledResourcesDirectory() else { return false }
        let baseDir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        let dataDir = baseDir.appendingPathComponent("SlicePilot", isDirectory: true)
        try? FileManager.default.createDirectory(at: dataDir, withIntermediateDirectories: true)
        return initialize(dataDirectory: dataDir, resourcesDirectory: resDir)
    }

    /// Returns the directory that contains the bundled `profiles/` subdirectory, if present.
    public static func bundledResourcesDirectory() -> URL? {
        let candidates: [URL?] = [
            Bundle.module.resourceURL,
            Bundle.main.resourceURL?.appendingPathComponent("SlicePilot_SliceKit.bundle", isDirectory: true),
            Bundle.main.resourceURL,
        ]
        let fm = FileManager.default
        for case let root? in candidates {
            let profiles = root.appendingPathComponent("profiles", isDirectory: true)
            var isDir: ObjCBool = false
            if fm.fileExists(atPath: profiles.path, isDirectory: &isDir), isDir.boolValue {
                return root
            }
        }
        return nil
    }

    /// Path to the bundled demo cube (`demo/test_cube.stl`), if present.
    public static var bundledDemoCubeURL: URL? {
        guard let root = bundledResourcesDirectory() else { return nil }
        let url = root.appendingPathComponent("demo/test_cube.stl")
        return FileManager.default.fileExists(atPath: url.path) ? url : nil
    }

    // Preset catalogs, as the JSON string arrays Android parses via ui/NativeJson.kt.
    public static func printers() -> String { swiftString(slicepilot.printersJson()) }
    public static func filaments() -> String { swiftString(slicepilot.filamentsJson()) }
    public static func processes() -> String { swiftString(slicepilot.processesJson()) }
    public static func compatiblePrinters() -> String { swiftString(slicepilot.compatiblePrintersJson()) }
    public static func compatibleProcesses() -> String { swiftString(slicepilot.compatibleProcessesJson()) }
    public static func compatibleFilaments() -> String { swiftString(slicepilot.compatibleFilamentsJson()) }

    @discardableResult
    public static func selectPrinter(_ name: String) -> Bool {
        name.withCString { slicepilot.selectPrinter(std.string($0)) }
    }

    @discardableResult
    public static func selectProcess(_ name: String) -> Bool {
        name.withCString { slicepilot.selectProcess(std.string($0)) }
    }

    public static func inspectModel(at path: String) -> String {
        path.withCString { swiftString(slicepilot.inspectModel(std.string($0))) }
    }

    /// The flush volumes (mm³) a slice would use for these filaments and colours before any user
    /// edit (`NativeLib.nativeComputeFlushMatrix`): row = from, column = to, first nozzle. Nil when
    /// the presets cannot be resolved or fewer than two colours are given.
    public static func computeFlushMatrix(printerName: String, filamentNames: [String], colours: [String]) -> [[Int]]? {
        let n = colours.count
        guard n >= 2 else { return nil }
        let names = filamentNames.joined(separator: "\n")
        let hexes = colours.joined(separator: "\n")
        let flat: [Float] = printerName.withCString { pn in
            names.withCString { fnStr in
                hexes.withCString { cs in
                    Array(slicepilot.computeFlushMatrix(std.string(pn), std.string(fnStr), std.string(cs)))
                }
            }
        }
        guard flat.count == n * n else { return nil }
        return (0..<n).map { r in (0..<n).map { c in Int(flat[r * n + c].rounded()) } }
    }

    public enum PrimeTowerFitStatus: Int, Sendable, Equatable {
        case ok = 0
        case willShift = 1
        case noRoom = 2
    }

    public struct PrimeTowerFit: Sendable, Equatable {
        public let status: PrimeTowerFitStatus
        public let shiftDx: Float
        public let shiftDy: Float
        public let towerW: Float
        public let towerD: Float

        public init(status: PrimeTowerFitStatus, shiftDx: Float = 0, shiftDy: Float = 0, towerW: Float = 0, towerD: Float = 0) {
            self.status = status
            self.shiftDx = shiftDx
            self.shiftDy = shiftDy
            self.towerW = towerW
            self.towerD = towerD
        }
    }

    /// Lightweight pre-slice estimate of whether the prime tower fits beside the placed model
    /// (no 3MF reload). Returns nil if presets cannot be resolved.
    public static func checkPrimeTowerFit(
        printerName: String,
        filamentNames: [String],
        processName: String,
        overridesIni: String,
        multiColour: Bool,
        modelW: Float,
        modelD: Float,
        modelH: Float,
        modelOffsetX: Float,
        modelOffsetY: Float,
        allowModelShift: Bool
    ) -> PrimeTowerFit? {
        let names = filamentNames.joined(separator: "\n")
        let raw: [Float] = printerName.withCString { pn in
            names.withCString { fnStr in
                processName.withCString { proc in
                    overridesIni.withCString { ov in
                        Array(slicepilot.checkPrimeTowerFit(
                            std.string(pn),
                            std.string(fnStr),
                            std.string(proc),
                            std.string(ov),
                            multiColour,
                            modelW, modelD, modelH,
                            modelOffsetX, modelOffsetY,
                            allowModelShift
                        ))
                    }
                }
            }
        }
        guard raw.count >= 5 else { return nil }
        let status = PrimeTowerFitStatus(rawValue: Int(raw[0])) ?? .ok
        return PrimeTowerFit(status: status, shiftDx: raw[1], shiftDy: raw[2], towerW: raw[3], towerD: raw[4])
    }

    /// Parse a local STL or 3MF file via the native streaming preview parser (`preview_parse.cpp`).
    public static func parsePreview(path: String, targetTriangles: Int = 150_000) -> MeshData? {
        let result = path.withCString {
            slicepilot.parsePreview(std.string($0), Int32(targetTriangles))
        }
        guard result.ok, result.bbox.size() >= 6 else { return nil }
        let positions = Array(result.positions)
        let normals = Array(result.normals)
        let indices = result.indices.map { Int($0) }
        let partRows = Array(result.partRows)
        let partNames = result.partNames.map { swiftString($0) }
        let parts = MeshPart.fromRows(partRows, names: partNames)
        let triExt: [Int]? = result.triExt.empty() ? nil : result.triExt.map { Int($0) }
        return MeshData(
            positions: positions,
            normals: normals,
            indices: indices,
            minX: result.bbox[0],
            minY: result.bbox[1],
            minZ: result.bbox[2],
            maxX: result.bbox[3],
            maxY: result.bbox[4],
            maxZ: result.bbox[5],
            parts: parts,
            triExtruders: triExt
        )
    }

    private final class ProgressCallbackBox: @unchecked Sendable {
        let handler: @Sendable (Int, String, Int) -> Void
        init(_ handler: @escaping @Sendable (Int, String, Int) -> Void) {
            self.handler = handler
        }
    }

    private static let progressLock = NSLock()
    private nonisolated(unsafe) static var activeProgressBox: ProgressCallbackBox?

    private static let cProgressTrampoline: slicepilot.SliceProgressFn = { step, textPtr, percent, ctx in
        guard let ctx else { return }
        let box = Unmanaged<ProgressCallbackBox>.fromOpaque(ctx).takeUnretainedValue()
        let text = textPtr.map { String(cString: $0) } ?? ""
        box.handler(Int(step), text, Int(percent))
    }

    public static func sliceWithOverrides(
        modelPath: String,
        printerName: String,
        filamentName: String,
        processName: String,
        overridesIni: String = "",
        supportFilamentName: String = "",
        outPath: String,
        onProgress: (@Sendable (Int, String, Int) -> Void)? = nil
    ) -> Bool {
        var ctxPtr: UnsafeMutableRawPointer? = nil
        var fn: slicepilot.SliceProgressFn? = nil
        if let onProgress {
            let box = ProgressCallbackBox(onProgress)
            progressLock.lock()
            activeProgressBox = box
            progressLock.unlock()
            ctxPtr = Unmanaged.passUnretained(box).toOpaque()
            fn = cProgressTrampoline
        } else {
            progressLock.lock()
            activeProgressBox = nil
            progressLock.unlock()
        }
        return modelPath.withCString { mp in
            printerName.withCString { pn in
                filamentName.withCString { fnStr in
                    processName.withCString { pr in
                        overridesIni.withCString { ov in
                            supportFilamentName.withCString { sf in
                                outPath.withCString { op in
                                    slicepilot.sliceWithOverrides(
                                        std.string(mp),
                                        std.string(pn),
                                        std.string(fnStr),
                                        std.string(pr),
                                        std.string(ov),
                                        std.string(sf),
                                        std.string(op),
                                        fn,
                                        ctxPtr
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /// One filament preset per model colour, as Android's `nativeSliceWithOverrides(filamentNames,
    /// multiColour)`: a multi-colour print needs every colour in the engine's preset bundle, or it
    /// slices with one filament whatever the colour map says.
    public static func sliceWithFilaments(
        modelPath: String,
        printerName: String,
        filamentNames: [String],
        processName: String,
        overridesIni: String = "",
        multiColour: Bool,
        outPath: String,
        onProgress: (@Sendable (Int, String, Int) -> Void)? = nil
    ) -> Bool {
        var ctxPtr: UnsafeMutableRawPointer? = nil
        var fn: slicepilot.SliceProgressFn? = nil
        if let onProgress {
            let box = ProgressCallbackBox(onProgress)
            progressLock.lock()
            activeProgressBox = box
            progressLock.unlock()
            ctxPtr = Unmanaged.passUnretained(box).toOpaque()
            fn = cProgressTrampoline
        } else {
            progressLock.lock()
            activeProgressBox = nil
            progressLock.unlock()
        }
        let names = filamentNames.filter { !$0.isEmpty }.joined(separator: "\n")
        return modelPath.withCString { mp in
            printerName.withCString { pn in
                names.withCString { fnStr in
                    processName.withCString { pr in
                        overridesIni.withCString { ov in
                            outPath.withCString { op in
                                slicepilot.sliceWithFilamentList(
                                    std.string(mp),
                                    std.string(pn),
                                    std.string(fnStr),
                                    std.string(pr),
                                    std.string(ov),
                                    multiColour,
                                    std.string(op),
                                    fn,
                                    ctxPtr
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    public static func setModelTransform(_ t: ModelTransform) {
        slicepilot.setModelTransformWithScale(
            t.rotX, t.rotY, t.rotZ,
            t.mirrorX, t.mirrorY, t.mirrorZ,
            t.offsetX, t.offsetY,
            t.scaleX, t.scaleY, t.scaleZ
        )
    }

    public static func setPartPoses(_ rows: [Float], rowCount: Int) {
        if rows.isEmpty || rowCount <= 0 {
            slicepilot.setPartPosesWithScale(nil, 0)
            return
        }
        rows.withUnsafeBufferPointer { buf in
            slicepilot.setPartPosesWithScale(buf.baseAddress, Int32(rowCount))
        }
    }

    /// `NativeLib.nativeSetAllowModelShift`: true only for a layout nobody placed by hand.
    public static func setAllowModelShift(_ allow: Bool) {
        slicepilot.setAllowModelShift(allow)
    }

    // MARK: - Text engraving / embossing (`NativeLib.kt` text externs)

    /// `NativeLib.fontPathFor`: absolute path of a bundled font (`Resources/fonts`), or "" when the
    /// resource bundle has no fonts directory.
    public static func fontPath(for fontId: String) -> String {
        guard let root = bundledResourcesDirectory() else { return "" }
        let url = root.appendingPathComponent("fonts", isDirectory: true)
            .appendingPathComponent(TextFont.byId(fontId).assetFile)
        return FileManager.default.fileExists(atPath: url.path) ? url.path : ""
    }

    /// `nativeSetTextModifiers`: the stamps the next slice attaches. Blank stamps are dropped (as
    /// `PackedTextModifiers.from` does); an empty list clears them.
    public static func setTextModifiers(_ stamps: [TextStamp]) {
        slicepilot.clearTextModifiers()
        for stamp in stamps where !stamp.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            let font = fontPath(for: stamp.fontId)
            guard !font.isEmpty else { continue }
            let matrix = stamp.localCenteredMatrix()
            _ = stamp.text.withCString { t in
                font.withCString { f in
                    matrix.withUnsafeBufferPointer { m in
                        slicepilot.addTextModifier(
                            Int32(stamp.partIndex),
                            std.string(t),
                            std.string(f),
                            stamp.sizeMm,
                            stamp.depthMm,
                            stamp.isEngrave,
                            Int32(stamp.extruder),
                            m.baseAddress
                        )
                    }
                }
            }
        }
    }

    /// `NativeLib.setTextSurface`: hand the native side the model mesh text stamps are wrapped onto
    /// (raw positions + triangle indices, the buffers the preview renders). nil clears it.
    public static func setTextSurface(_ mesh: MeshData?) {
        guard let mesh else {
            slicepilot.setTextSurface(nil, 0, nil, 0)
            return
        }
        let indices = mesh.indices.map { Int32(truncatingIfNeeded: $0) }
        mesh.positions.withUnsafeBufferPointer { p in
            indices.withUnsafeBufferPointer { i in
                slicepilot.setTextSurface(p.baseAddress, Int32(p.count), i.baseAddress, Int32(i.count))
            }
        }
    }

    /// Where a stamp sits on the surface set by ``setTextSurface(_:)``: its centered-object matrix
    /// (``TextStamp/localCenteredMatrix()``), the raw-mesh pivot it is centered on, and the triangle
    /// index range of its part (`indexCount < 0` = whole mesh). `NativeLib.TextPlacement`.
    public struct TextPlacement: Sendable {
        public let localMatrix: [Float]
        public let pivotX: Float
        public let pivotY: Float
        public let pivotZ: Float
        public let indexOffset: Int
        public let indexCount: Int

        public init(localMatrix: [Float], pivotX: Float, pivotY: Float, pivotZ: Float, indexOffset: Int, indexCount: Int) {
            self.localMatrix = localMatrix
            self.pivotX = pivotX
            self.pivotY = pivotY
            self.pivotZ = pivotZ
            self.indexOffset = indexOffset
            self.indexCount = indexCount
        }
    }

    /// Preview mesh of one stamp (text-local mm) and how well it fits the surface under it.
    public struct TextPreview: Sendable {
        public let mesh: MeshData
        public let fit: TextFit?
    }

    /// `NativeLib.buildTextPreviewMesh`.
    public static func buildTextPreviewMesh(
        text: String,
        fontId: String,
        sizeMm: Float,
        depthMm: Float,
        engrave: Bool,
        placement: TextPlacement? = nil
    ) -> TextPreview? {
        guard isLoaded, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        let font = fontPath(for: fontId)
        guard !font.isEmpty else { return nil }
        let matrix: [Float]? = placement.flatMap { $0.localMatrix.count == 16 ? $0.localMatrix : nil }
        let pivotX = placement?.pivotX ?? 0
        let pivotY = placement?.pivotY ?? 0
        let pivotZ = placement?.pivotZ ?? 0
        let indexOffset = Int32(clamping: placement?.indexOffset ?? 0)
        let indexCount = Int32(clamping: placement?.indexCount ?? -1)
        let result: slicepilot.TextPreviewResult = text.withCString { t in
            font.withCString { f in
                let call = { (m: UnsafePointer<Float>?) -> slicepilot.TextPreviewResult in
                    slicepilot.buildTextPreview(
                        std.string(t), std.string(f),
                        sizeMm, depthMm, engrave,
                        m, pivotX, pivotY, pivotZ,
                        indexOffset, indexCount
                    )
                }
                if let matrix {
                    return matrix.withUnsafeBufferPointer { call($0.baseAddress) }
                }
                return call(nil)
            }
        }
        guard result.ok, result.bbox.size() >= 6 else { return nil }
        let mesh = MeshData(
            positions: Array(result.positions),
            normals: Array(result.normals),
            indices: result.indices.map { Int($0) },
            minX: result.bbox[0],
            minY: result.bbox[1],
            minZ: result.bbox[2],
            maxX: result.bbox[3],
            maxY: result.bbox[4],
            maxZ: result.bbox[5]
        )
        let fit = placement != nil ? TextFit.fromNative(Array(result.fit)) : nil
        return TextPreview(mesh: mesh, fit: fit)
    }

    public static var isRunning: Bool { slicepilot.isRunning() }

    public static func cancel() { slicepilot.cancel() }
}
