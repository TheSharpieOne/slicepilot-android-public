//
//  MetalViewport3D.swift
//
//  Phase 6 Metal 3D viewport for SlicePilot iOS:
//  - `ModelPreview3DView`: interactive 3D build plate + posed STL/3MF mesh preview
//  - `GcodePreview3DView`: interactive 3D build plate + layer-scrubbed G-code toolpath preview
//
//  Uses `MTKView` with runtime-compiled MSL shaders (`MTLDevice.makeLibrary(source:options:)`) for
//  full hardware 60/120 fps rendering on iPhones/iPads and Metal-capable simulators, with a
//  transparent CoreGraphics/Canvas software-projected fallback if a Metal device or online shader
//  compiler is unavailable.
//

import Foundation
import Metal
import MetalKit
import simd
import SliceKit
import SwiftUI
import UIKit

// MARK: - Public SwiftUI Entry Points

struct ModelPreview3DView: View {
    let mesh: MeshData
    let volume: PrintVolume
    var poses: [ModelTransform]? = nil
    var skipped: Set<Int> = []
    var selectedPart: Int = 0
    var plateColorHex: String = "#2A2F38"
    var modelColorHex: String = "#D94F3D"
    var extruderColors: [String] = []
    var darkBackground: Bool = false
    /// When non-nil (`0...1`), clips the model above this Z fraction with a glowing golden
    /// laser scanline (matching Android's `LiveSliceView` during slicing).
    var revealFraction: Float? = nil
    /// Gently orbits the camera around the model (used while slicing).
    var autoRotate: Bool = false
    /// Posed 3D text stamps drawn over the model (`ModelPreviewView.setTextOverlays`).
    var textOverlays: [TextOverlay3D] = []
    /// When set, a single tap on the model reports where it landed (text tap-to-place,
    /// `ModelPreviewView.setOnSurfaceTapListener`).
    var onSurfaceTap: ((SurfaceHit) -> Void)? = nil

    @State private var metalUnavailable = false

    var body: some View {
        Group {
            if !metalUnavailable && MetalPipelineCache.isAvailable {
                MetalModelRepresentable(
                    mesh: mesh,
                    volume: volume,
                    poses: poses,
                    skipped: skipped,
                    selectedPart: selectedPart,
                    plateColorHex: plateColorHex,
                    modelColorHex: modelColorHex,
                    extruderColors: extruderColors,
                    darkBackground: darkBackground,
                    revealFraction: revealFraction,
                    autoRotate: autoRotate,
                    textOverlays: textOverlays,
                    onSurfaceTap: onSurfaceTap,
                    onUnavailable: { metalUnavailable = true }
                )
            } else {
                SoftwareModelViewport(
                    mesh: mesh,
                    volume: volume,
                    poses: poses,
                    skipped: skipped,
                    selectedPart: selectedPart,
                    plateColorHex: plateColorHex,
                    modelColorHex: modelColorHex,
                    extruderColors: extruderColors,
                    darkBackground: darkBackground,
                    revealFraction: revealFraction
                )
            }
        }
    }
}

struct GcodePreview3DView: View {
    let toolpath: GcodeToolpath
    let volume: PrintVolume
    let maxLayer: Int
    var colorMode: GcodeColorMode = .filament
    var hiddenParts: Set<GcodePart> = []
    var showTravel: Bool = false
    var isolateLayer: Bool = false
    var pathProgress: Float = 1.0
    var plateColorHex: String = "#2A2F38"
    var defaultFilamentColorHex: String = "#D94F3D"
    var darkBackground: Bool = false

    @State private var metalUnavailable = false

    var body: some View {
        Group {
            if !metalUnavailable && MetalPipelineCache.isAvailable {
                MetalGcodeRepresentable(
                    toolpath: toolpath,
                    volume: volume,
                    maxLayer: maxLayer,
                    colorMode: colorMode,
                    hiddenParts: hiddenParts,
                    showTravel: showTravel,
                    isolateLayer: isolateLayer,
                    pathProgress: pathProgress,
                    plateColorHex: plateColorHex,
                    defaultFilamentColorHex: defaultFilamentColorHex,
                    darkBackground: darkBackground,
                    onUnavailable: { metalUnavailable = true }
                )
            } else {
                SoftwareGcodeViewport(
                    toolpath: toolpath,
                    volume: volume,
                    maxLayer: maxLayer,
                    colorMode: colorMode,
                    hiddenParts: hiddenParts,
                    showTravel: showTravel,
                    isolateLayer: isolateLayer,
                    pathProgress: pathProgress,
                    plateColorHex: plateColorHex,
                    darkBackground: darkBackground
                )
            }
        }
    }
}

// MARK: - Shared Colour & Vertex Layouts

private struct MeshVertex {
    var position: SIMD3<Float>
    var normal: SIMD3<Float>
}

private struct LineVertex {
    var position: SIMD3<Float>
    var color: SIMD4<Float>
}

private struct RibbonVertex {
    var x: Float
    var y: Float
    var z: Float
    var r: UInt8
    var g: UInt8
    var b: UInt8
    var a: UInt8
}

private struct MeshUniforms {
    var model: simd_float4x4
    var viewProj: simd_float4x4
    var color: SIMD4<Float>
    var plateMinMax: SIMD4<Float> // (minX, minY, maxX, maxY)
    var cameraPos: SIMD4<Float> = .zero
    var plateEdge: Float
    var revealZ: Float = 1.0e9
    var _pad1: Float = 0
    var _pad2: Float = 0
}

/// Mirrors MSL `SegmentInstance` (32 bytes): segment end points, half line width and wall
/// height in micrometres, and the RGBA colour.
private struct SegmentInstance {
    var x0: Float
    var y0: Float
    var z0: Float
    var x1: Float
    var y1: Float
    var z1: Float
    var halfWidthUm: UInt16
    var wallHeightUm: UInt16
    var r: UInt8
    var g: UInt8
    var b: UInt8
    var a: UInt8
}

private struct RibbonUniforms {
    var viewProj: simd_float4x4
    var cameraPos: SIMD4<Float>
    var dimFactor: Float = 0
    var _pad1: Float = 0
    var _pad2: Float = 0
    var _pad3: Float = 0
}

private struct LineUniforms {
    var viewProj: simd_float4x4
}

enum ViewportColors {
    static func rgb(hex: String, fallback: SIMD3<Float>) -> SIMD3<Float> {
        let s = hex.trimmingCharacters(in: .whitespacesAndNewlines)
        let raw = s.hasPrefix("#") ? String(s.dropFirst()) : s
        let six = raw.count == 8 ? String(raw.dropFirst(2)) : raw
        guard six.count == 6, let v = UInt32(six, radix: 16) else { return fallback }
        return SIMD3<Float>(
            Float((v >> 16) & 0xFF) / 255.0,
            Float((v >> 8) & 0xFF) / 255.0,
            Float(v & 0xFF) / 255.0
        )
    }

    static func lineTypeColor(_ part: GcodePart) -> SIMD4<Float> {
        // Matches Android `GcodePreviewParser.lineTypeColor` high-contrast slicer palette.
        switch part {
        case .outerWall: return SIMD4<Float>(0.95, 0.49, 0.14, 1.0)        // Vivid orange
        case .innerWall: return SIMD4<Float>(0.91, 0.72, 0.29, 1.0)        // Warm gold
        case .topShell: return SIMD4<Float>(0.55, 0.36, 0.96, 1.0)         // Purple
        case .bottomShell: return SIMD4<Float>(0.08, 0.72, 0.65, 1.0)      // Teal
        case .infill: return SIMD4<Float>(0.85, 0.27, 0.24, 1.0)           // Brick red
        case .overhang: return SIMD4<Float>(0.15, 0.39, 0.92, 1.0)         // Royal blue
        case .bridge: return SIMD4<Float>(0.02, 0.71, 0.83, 1.0)           // Bright cyan
        case .support: return SIMD4<Float>(0.18, 0.72, 0.35, 1.0)          // Emerald green
        case .supportInterface: return SIMD4<Float>(0.95, 0.55, 0.15, 1.0) // Amber
        case .brim: return SIMD4<Float>(0.36, 0.74, 0.48, 1.0)             // Mint green
        case .other: return SIMD4<Float>(0.45, 0.52, 0.62, 1.0)            // Slate
        }
    }

    static func partColor(_ part: GcodePart) -> Color {
        let c = lineTypeColor(part)
        return Color(red: Double(c.x), green: Double(c.y), blue: Double(c.z))
    }

    static func speedColor(_ speedMmS: Float, minSpeed: Float, maxSpeed: Float) -> SIMD4<Float> {
        let span = max(maxSpeed - minSpeed, 1.0)
        let t = min(max((speedMmS - minSpeed) / span, 0), 1)
        // Blue (slow) -> Cyan -> Green -> Yellow -> Red (fast)
        let r: Float
        let g: Float
        let b: Float
        if t < 0.25 {
            let k = t / 0.25
            r = 0.16; g = 0.42 + 0.46 * k; b = 0.94
        } else if t < 0.5 {
            let k = (t - 0.25) / 0.25
            r = 0.16 + 0.12 * k; g = 0.88; b = 0.94 - 0.62 * k
        } else if t < 0.75 {
            let k = (t - 0.5) / 0.25
            r = 0.28 + 0.68 * k; g = 0.88 - 0.08 * k; b = 0.32 - 0.16 * k
        } else {
            let k = (t - 0.75) / 0.25
            r = 0.96; g = 0.80 - 0.54 * k; b = 0.16
        }
        return SIMD4<Float>(r, g, b, 1.0)
    }

    static func toolpathColor(
        segment: GcodeSegment,
        mode: GcodeColorMode,
        toolpath: GcodeToolpath,
        defaultFilamentRGB: SIMD3<Float> = SIMD3<Float>(0.85, 0.31, 0.24)
    ) -> SIMD4<Float> {
        switch mode {
        case .lineType:
            return lineTypeColor(segment.part)
        case .speed:
            return speedColor(segment.speedMmS, minSpeed: toolpath.minSpeedMmS, maxSpeed: toolpath.maxSpeedMmS)
        case .filament:
            // Matches Android `PreviewGeometry.colorFor`: supports stay distinctly tinted even in Filament mode.
            if segment.part == .support {
                return SIMD4<Float>(0.18, 0.72, 0.35, 1.0)
            }
            if segment.part == .supportInterface {
                return SIMD4<Float>(0.95, 0.55, 0.15, 1.0)
            }
            let c: SIMD3<Float>
            if !toolpath.filamentColors.isEmpty {
                let idx = min(Int(segment.tool), toolpath.filamentColors.count - 1)
                c = rgb(hex: toolpath.filamentColors[idx], fallback: defaultFilamentRGB)
            } else {
                c = defaultFilamentRGB
            }
            let shade: Float = segment.part == .infill ? 0.86 : 1.0
            return SIMD4<Float>(c.x * shade, c.y * shade, c.z * shade, 1.0)
        }
    }

    static func clearColor(darkBackground: Bool) -> MTLClearColor {
        if darkBackground {
            return MTLClearColor(red: 0.10, green: 0.11, blue: 0.13, alpha: 1.0)
        }
        return MTLClearColor(red: 0.965, green: 0.935, blue: 0.885, alpha: 1.0)
    }

    static func backgroundColor(darkBackground: Bool) -> Color {
        darkBackground ? Color(argb: 0xFF1A1C20) : Color(argb: 0xFFF6EFE2)
    }
}

// MARK: - Runtime-Compiled Metal Pipeline Cache

@MainActor
private final class MetalPipelineCache {
    static let shared = MetalPipelineCache()

    static var isAvailable: Bool {
        shared.device != nil
            && shared.meshPipeline != nil
            && shared.ribbonPipeline != nil
            && shared.segmentPipeline != nil
            && shared.linePipeline != nil
    }

    let device: MTLDevice?
    let commandQueue: MTLCommandQueue?
    let meshPipeline: MTLRenderPipelineState?
    let ribbonPipeline: MTLRenderPipelineState?
    /// Instanced G-code extrusions: one `SegmentInstance` per segment, see `gcode_segment_vertex`.
    let segmentPipeline: MTLRenderPipelineState?
    let linePipeline: MTLRenderPipelineState?
    let depthState: MTLDepthStencilState?
    /// Depth as [depthState], plus stencil = reference wherever the drawn piece is visible.
    let stencilMarkState: MTLDepthStencilState?
    /// Depth test + write, drawn only where the stencil is not the reference: the gold
    /// outline around the selected multi-colour piece (Android `PreviewRenderer` outline pass).
    let outlineState: MTLDepthStencilState?
    let sampleCount: Int

    private static let shaderSource = """
    #include <metal_stdlib>
    using namespace metal;

    struct MeshVertexIn {
        float3 position [[attribute(0)]];
        float3 normal   [[attribute(1)]];
    };

    struct MeshUniforms {
        float4x4 model;
        float4x4 viewProj;
        float4 color;
        float4 plateMinMax;
        float4 cameraPos;
        float plateEdge;
        float revealZ;
        float pad1;
        float pad2;
    };

    struct MeshVertexOut {
        float4 clipPos [[position]];
        float3 worldPos;
        float3 worldNormal;
    };

    vertex MeshVertexOut mesh_vertex(
        const device packed_float3* positions [[buffer(0)]],
        const device packed_float3* normals   [[buffer(1)]],
        constant MeshUniforms& u              [[buffer(2)]],
        uint vid                              [[vertex_id]]
    ) {
        float4 wp = u.model * float4(float3(positions[vid]), 1.0);
        float3 c0 = u.model[0].xyz;
        float3 c1 = u.model[1].xyz;
        float3 c2 = u.model[2].xyz;
        float det = dot(c0, cross(c1, c2));
        float3x3 cof = float3x3(cross(c1, c2), cross(c2, c0), cross(c0, c1));
        float3 wn = cof * float3(normals[vid]);
        if (det < 0.0) { wn = -wn; }
        MeshVertexOut out;
        out.clipPos = u.viewProj * wp;
        out.worldPos = wp.xyz;
        out.worldNormal = wn;
        return out;
    }

    fragment float4 mesh_fragment(
        MeshVertexOut in [[stage_in]],
        constant MeshUniforms& u [[buffer(0)]],
        bool frontFacing [[front_facing]]
    ) {
        if (in.worldPos.z > u.revealZ) {
            discard_fragment();
        }
        float3 viewDir = normalize(u.cameraPos.xyz - in.worldPos);
        float3 n = in.worldNormal;
        if (dot(n, n) > 0.0001) {
            n = normalize(n);
            bool mirrored = dot(u.model[0].xyz, cross(u.model[1].xyz, u.model[2].xyz)) < 0.0;
            bool flip = mirrored ? frontFacing : !frontFacing;
            if (flip) { n = -n; }
        } else {
            // Metal screen-Y runs top-to-bottom, so dfdy x dfdx faces outward toward the viewer.
            float3 fn = cross(dfdy(in.worldPos), dfdx(in.worldPos));
            float len2 = dot(fn, fn);
            n = len2 > 1e-12 ? fn * rsqrt(len2) : float3(0.0, 0.0, 1.0);
            if (dot(n, viewDir) < 0.0) { n = -n; }
        }
        float3 keyDir = normalize(float3(0.55, 0.20, 0.85));
        float3 fillDir = normalize(float3(-0.45, -0.55, 0.40));
        float key = max(dot(n, keyDir), 0.0);
        float fill = max(dot(n, fillDir), 0.0);
        float hemi = 0.38 + 0.20 * (0.5 * n.z + 0.5);
        float3 lit = u.color.rgb * (hemi + key * 0.62 + fill * 0.25);

        if (u.plateEdge <= 0.0) {
            float3 halfVec = normalize(keyDir + viewDir);
            float spec = pow(max(dot(n, halfVec), 0.0), 28.0) * 0.10;
            lit += float3(spec);
        }

        if (u.revealZ < 1.0e8) {
            float band = smoothstep(u.revealZ - 1.2, u.revealZ, in.worldPos.z);
            lit = mix(lit, float3(1.0, 0.85, 0.32), band * 0.65);
        }

        if (u.plateEdge > 0.0) {
            float2 d = min(in.worldPos.xy - u.plateMinMax.xy, u.plateMinMax.zw - in.worldPos.xy);
            float border = 1.0 - smoothstep(0.0, u.plateEdge, min(d.x, d.y));
            lit = mix(lit, float3(0.84, 0.87, 0.93), border * 0.85);
        }
        return float4(min(lit, float3(1.0)), u.color.a);
    }

    // 3D shaded G-code extrusion ribbons: 16-byte vertex (packed_float3 + uchar4 color),
    // deriving crisp per-face prism normals in the fragment shader via dfdy/dfdx.
    struct RibbonVertexIn {
        packed_float3 position;
        uchar4 color;
    };

    struct RibbonUniforms {
        float4x4 viewProj;
        float4 cameraPos;
        float dimFactor;
        float pad1;
        float pad2;
        float pad3;
    };

    struct RibbonVertexOut {
        float4 clipPos [[position]];
        float3 worldPos;
        float4 color;
    };

    vertex RibbonVertexOut gcode_vertex(
        const device RibbonVertexIn* verts [[buffer(0)]],
        constant RibbonUniforms& u         [[buffer(1)]],
        uint vid                           [[vertex_id]]
    ) {
        float3 wp = float3(verts[vid].position);
        RibbonVertexOut out;
        out.clipPos = u.viewProj * float4(wp, 1.0);
        out.worldPos = wp;
        out.color = float4(verts[vid].color) / 255.0;
        return out;
    }

    // One 32-byte instance per extrusion segment; the vertex shader expands it into the same
    // prism (top face + two side walls) the CPU used to emit as 18 vertices. Corner index
    // (the vertex_id fed by the shared 18-entry index buffer): bit 1 = end point,
    // bit 0 = minus side, bit 2 = bottom edge.
    struct SegmentInstance {
        packed_float3 p0;
        packed_float3 p1;
        ushort halfWidthUm;
        ushort wallHeightUm;
        uchar4 color;
    };

    vertex RibbonVertexOut gcode_segment_vertex(
        const device SegmentInstance* segs [[buffer(0)]],
        constant RibbonUniforms& u         [[buffer(1)]],
        uint vid                           [[vertex_id]],
        uint iid                           [[instance_id]]
    ) {
        SegmentInstance s = segs[iid];
        float3 p0 = float3(s.p0);
        float3 p1 = float3(s.p1);
        float2 d = p1.xy - p0.xy;
        float len = length(d);
        float2 dir = len > 1e-6 ? d / len : float2(1.0, 0.0);
        float2 perp = float2(-dir.y, dir.x) * (float(s.halfWidthUm) * 0.001);
        float3 base = (vid & 2u) != 0u ? p1 : p0;
        float2 xy = base.xy + ((vid & 1u) != 0u ? -perp : perp);
        float z = (vid & 4u) != 0u ? max(0.0, base.z - float(s.wallHeightUm) * 0.001) : base.z;
        float3 wp = float3(xy, z);
        RibbonVertexOut out;
        out.clipPos = u.viewProj * float4(wp, 1.0);
        out.worldPos = wp;
        out.color = float4(s.color) / 255.0;
        return out;
    }

    fragment float4 gcode_fragment(
        RibbonVertexOut in [[stage_in]],
        constant RibbonUniforms& u [[buffer(0)]]
    ) {
        float3 viewDir = normalize(u.cameraPos.xyz - in.worldPos);
        float3 fn = cross(dfdy(in.worldPos), dfdx(in.worldPos));
        float len2 = dot(fn, fn);
        float3 n = len2 > 1e-12 ? fn * rsqrt(len2) : float3(0.0, 0.0, 1.0);
        if (dot(n, viewDir) < 0.0) { n = -n; }

        float3 keyDir = normalize(float3(0.55, 0.20, 0.85));
        float3 fillDir = normalize(float3(-0.45, -0.55, 0.40));
        float key = max(dot(n, keyDir), 0.0);
        float fill = max(dot(n, fillDir), 0.0);
        float hemi = 0.38 + 0.20 * (0.5 * n.z + 0.5);

        float3 base = mix(in.color.rgb, in.color.rgb * 0.45 + float3(0.16), u.dimFactor);
        float3 lit = base * (hemi + key * 0.62 + fill * 0.25);

        float3 halfVec = normalize(keyDir + viewDir);
        float spec = pow(max(dot(n, halfVec), 0.0), 24.0) * (0.12 * (1.0 - 0.7 * u.dimFactor));
        lit += float3(spec);

        return float4(min(lit, float3(1.0)), in.color.a);
    }

    struct LineVertexIn {
        packed_float3 position;
        packed_float4 color;
    };

    struct LineUniforms {
        float4x4 viewProj;
    };

    struct LineVertexOut {
        float4 clipPos [[position]];
        float4 color;
    };

    vertex LineVertexOut line_vertex(
        const device LineVertexIn* verts [[buffer(0)]],
        constant LineUniforms& u         [[buffer(1)]],
        uint vid                         [[vertex_id]]
    ) {
        LineVertexOut out;
        out.clipPos = u.viewProj * float4(float3(verts[vid].position), 1.0);
        out.color = float4(verts[vid].color);
        return out;
    }

    fragment float4 line_fragment(LineVertexOut in [[stage_in]]) {
        return in.color;
    }
    """

    private init() {
        guard let dev = MTLCreateSystemDefaultDevice(),
              let queue = dev.makeCommandQueue(),
              let lib = try? dev.makeLibrary(source: Self.shaderSource, options: nil),
              let mv = lib.makeFunction(name: "mesh_vertex"),
              let mf = lib.makeFunction(name: "mesh_fragment"),
              let gv = lib.makeFunction(name: "gcode_vertex"),
              let gsv = lib.makeFunction(name: "gcode_segment_vertex"),
              let gf = lib.makeFunction(name: "gcode_fragment"),
              let lv = lib.makeFunction(name: "line_vertex"),
              let lf = lib.makeFunction(name: "line_fragment")
        else {
            self.device = nil
            self.commandQueue = nil
            self.meshPipeline = nil
            self.ribbonPipeline = nil
            self.segmentPipeline = nil
            self.linePipeline = nil
            self.depthState = nil
            self.stencilMarkState = nil
            self.outlineState = nil
            self.sampleCount = 1
            return
        }

        let msaa = dev.supportsTextureSampleCount(4) ? 4 : 1

        let meshDesc = MTLRenderPipelineDescriptor()
        meshDesc.vertexFunction = mv
        meshDesc.fragmentFunction = mf
        meshDesc.rasterSampleCount = msaa
        meshDesc.colorAttachments[0].pixelFormat = .bgra8Unorm
        meshDesc.colorAttachments[0].isBlendingEnabled = true
        meshDesc.colorAttachments[0].rgbBlendOperation = .add
        meshDesc.colorAttachments[0].alphaBlendOperation = .add
        meshDesc.colorAttachments[0].sourceRGBBlendFactor = .sourceAlpha
        meshDesc.colorAttachments[0].destinationRGBBlendFactor = .oneMinusSourceAlpha
        meshDesc.colorAttachments[0].sourceAlphaBlendFactor = .one
        meshDesc.colorAttachments[0].destinationAlphaBlendFactor = .oneMinusSourceAlpha
        meshDesc.depthAttachmentPixelFormat = .depth32Float_stencil8
        meshDesc.stencilAttachmentPixelFormat = .depth32Float_stencil8

        let ribbonDesc = MTLRenderPipelineDescriptor()
        ribbonDesc.vertexFunction = gv
        ribbonDesc.fragmentFunction = gf
        ribbonDesc.rasterSampleCount = msaa
        ribbonDesc.colorAttachments[0].pixelFormat = .bgra8Unorm
        ribbonDesc.colorAttachments[0].isBlendingEnabled = false
        ribbonDesc.depthAttachmentPixelFormat = .depth32Float_stencil8
        ribbonDesc.stencilAttachmentPixelFormat = .depth32Float_stencil8

        let segmentDesc = MTLRenderPipelineDescriptor()
        segmentDesc.vertexFunction = gsv
        segmentDesc.fragmentFunction = gf
        segmentDesc.rasterSampleCount = msaa
        segmentDesc.colorAttachments[0].pixelFormat = .bgra8Unorm
        segmentDesc.colorAttachments[0].isBlendingEnabled = false
        segmentDesc.depthAttachmentPixelFormat = .depth32Float_stencil8
        segmentDesc.stencilAttachmentPixelFormat = .depth32Float_stencil8

        let lineDesc = MTLRenderPipelineDescriptor()
        lineDesc.vertexFunction = lv
        lineDesc.fragmentFunction = lf
        lineDesc.rasterSampleCount = msaa
        lineDesc.colorAttachments[0].pixelFormat = .bgra8Unorm
        lineDesc.colorAttachments[0].isBlendingEnabled = true
        lineDesc.colorAttachments[0].sourceRGBBlendFactor = .sourceAlpha
        lineDesc.colorAttachments[0].destinationRGBBlendFactor = .oneMinusSourceAlpha
        lineDesc.depthAttachmentPixelFormat = .depth32Float_stencil8
        lineDesc.stencilAttachmentPixelFormat = .depth32Float_stencil8

        let dsDesc = MTLDepthStencilDescriptor()
        dsDesc.depthCompareFunction = .lessEqual
        dsDesc.isDepthWriteEnabled = true

        self.device = dev
        self.commandQueue = queue
        self.sampleCount = msaa
        self.meshPipeline = try? dev.makeRenderPipelineState(descriptor: meshDesc)
        self.ribbonPipeline = try? dev.makeRenderPipelineState(descriptor: ribbonDesc)
        self.segmentPipeline = try? dev.makeRenderPipelineState(descriptor: segmentDesc)
        self.linePipeline = try? dev.makeRenderPipelineState(descriptor: lineDesc)
        self.depthState = dev.makeDepthStencilState(descriptor: dsDesc)

        let mark = MTLStencilDescriptor()
        mark.stencilCompareFunction = .always
        mark.depthStencilPassOperation = .replace
        let markDesc = MTLDepthStencilDescriptor()
        markDesc.depthCompareFunction = .lessEqual
        markDesc.isDepthWriteEnabled = true
        markDesc.frontFaceStencil = mark
        markDesc.backFaceStencil = mark
        self.stencilMarkState = dev.makeDepthStencilState(descriptor: markDesc)

        let outside = MTLStencilDescriptor()
        outside.stencilCompareFunction = .notEqual
        outside.writeMask = 0
        let outlineDesc = MTLDepthStencilDescriptor()
        outlineDesc.depthCompareFunction = .lessEqual
        outlineDesc.isDepthWriteEnabled = true
        outlineDesc.frontFaceStencil = outside
        outlineDesc.backFaceStencil = outside
        self.outlineState = dev.makeDepthStencilState(descriptor: outlineDesc)
    }
}

// MARK: - Build Plate Geometry Builder

private enum BuildPlateGeometry {
    static func plateQuad(width: Float, depth: Float) -> (positions: [SIMD3<Float>], normals: [SIMD3<Float>]) {
        let z: Float = -0.15
        let p0 = SIMD3<Float>(0, 0, z)
        let p1 = SIMD3<Float>(width, 0, z)
        let p2 = SIMD3<Float>(width, depth, z)
        let p3 = SIMD3<Float>(0, depth, z)
        let n = SIMD3<Float>(0, 0, 1)
        return ([p0, p1, p2, p0, p2, p3], [n, n, n, n, n, n])
    }

    static func gridLines(width: Float, depth: Float) -> [LineVertex] {
        var verts: [LineVertex] = []
        let z: Float = -0.05
        let minor = SIMD4<Float>(1, 1, 1, 0.12)
        let major = SIMD4<Float>(1, 1, 1, 0.26)
        let step: Float = 10

        var x: Float = step
        while x < width - 0.5 {
            let isMajor = Int(x.rounded()) % 50 == 0
            let col = isMajor ? major : minor
            verts.append(LineVertex(position: SIMD3<Float>(x, 0, z), color: col))
            verts.append(LineVertex(position: SIMD3<Float>(x, depth, z), color: col))
            x += step
        }
        var y: Float = step
        while y < depth - 0.5 {
            let isMajor = Int(y.rounded()) % 50 == 0
            let col = isMajor ? major : minor
            verts.append(LineVertex(position: SIMD3<Float>(0, y, z), color: col))
            verts.append(LineVertex(position: SIMD3<Float>(width, y, z), color: col))
            y += step
        }
        return verts
    }
}

// MARK: - Metal Model Representable (`MTKView`)

private struct MetalModelRepresentable: UIViewRepresentable {
    let mesh: MeshData
    let volume: PrintVolume
    let poses: [ModelTransform]?
    let skipped: Set<Int>
    let selectedPart: Int
    let plateColorHex: String
    let modelColorHex: String
    let extruderColors: [String]
    let darkBackground: Bool
    let revealFraction: Float?
    let autoRotate: Bool
    var textOverlays: [TextOverlay3D] = []
    var onSurfaceTap: ((SurfaceHit) -> Void)? = nil
    let onUnavailable: () -> Void

    func makeCoordinator() -> MetalModelCoordinator {
        MetalModelCoordinator(volume: volume, onUnavailable: onUnavailable)
    }

    func makeUIView(context: Context) -> MTKView {
        let view = MTKView(frame: .zero, device: MetalPipelineCache.shared.device)
        view.colorPixelFormat = .bgra8Unorm
        view.depthStencilPixelFormat = .depth32Float_stencil8
        view.clearStencil = 0
        view.sampleCount = MetalPipelineCache.shared.sampleCount
        view.clearColor = ViewportColors.clearColor(darkBackground: darkBackground)
        view.preferredFramesPerSecond = 60
        view.enableSetNeedsDisplay = !autoRotate
        view.isPaused = !autoRotate
        view.delegate = context.coordinator
        context.coordinator.attachGestures(to: view)
        context.coordinator.update(
            mesh: mesh,
            volume: volume,
            poses: poses,
            skipped: skipped,
            selectedPart: selectedPart,
            plateColorHex: plateColorHex,
            modelColorHex: modelColorHex,
            extruderColors: extruderColors,
            darkBackground: darkBackground,
            revealFraction: revealFraction,
            autoRotate: autoRotate,
            textOverlays: textOverlays,
            onSurfaceTap: onSurfaceTap,
            view: view
        )
        return view
    }

    func updateUIView(_ uiView: MTKView, context: Context) {
        context.coordinator.update(
            mesh: mesh,
            volume: volume,
            poses: poses,
            skipped: skipped,
            selectedPart: selectedPart,
            plateColorHex: plateColorHex,
            modelColorHex: modelColorHex,
            extruderColors: extruderColors,
            darkBackground: darkBackground,
            revealFraction: revealFraction,
            autoRotate: autoRotate,
            textOverlays: textOverlays,
            onSurfaceTap: onSurfaceTap,
            view: uiView
        )
    }
}

@MainActor
private final class MetalModelCoordinator: NSObject, MTKViewDelegate {
    private struct ToolDrawBatch {
        /// 0-based filament index (tool T<n>); `MeshData.triExtruders` is 1-based.
        let filament: Int
        let indexOffset: Int
        let indexCount: Int
    }

    private var camera = OrbitCamera3D()
    private var volume: PrintVolume
    private var mesh: MeshData?
    private var poses: [ModelTransform]?
    private var skipped: Set<Int> = []
    private var selectedPart: Int = 0
    private var plateColor = SIMD3<Float>(0.18, 0.21, 0.25)
    private var modelColor = SIMD3<Float>(0.85, 0.31, 0.24)
    private var extruderPalette: [SIMD3<Float>] = []
    private var darkBackground = false
    private var targetRevealFraction: Float? = nil
    private var displayedRevealFraction: Float = 0.04
    private var autoRotate: Bool = false
    private let onUnavailable: () -> Void

    private var posBuffer: MTLBuffer?
    private var normBuffer: MTLBuffer?
    private var idxBuffer: MTLBuffer?
    private var indexCount: Int = 0
    private var toolIdxBuffer: MTLBuffer?
    private var partToolDraws: [[ToolDrawBatch]] = []
    private var platePosBuffer: MTLBuffer?
    private var plateNormBuffer: MTLBuffer?
    private var gridBuffer: MTLBuffer?
    private var gridVertCount: Int = 0
    private var cachedMeshId: Int = 0
    private var cachedVolume: PrintVolume?
    private var needsInitialFrame: Bool = true
    private weak var mtkView: MTKView?
    private var lastPanPoint: CGPoint = .zero

    private struct GpuTextOverlay {
        let revision: Int
        let posBuffer: MTLBuffer
        let normBuffer: MTLBuffer
        let idxBuffer: MTLBuffer
        let indexCount: Int
    }
    private var textOverlays: [TextOverlay3D] = []
    private var gpuTextOverlays: [Int64: GpuTextOverlay] = [:]
    private var onSurfaceTap: ((SurfaceHit) -> Void)?

    init(volume: PrintVolume, onUnavailable: @escaping () -> Void) {
        self.volume = volume
        self.onUnavailable = onUnavailable
        super.init()
    }

    func attachGestures(to view: MTKView) {
        self.mtkView = view
        let pan = UIPanGestureRecognizer(target: self, action: #selector(handlePan(_:)))
        pan.minimumNumberOfTouches = 1
        pan.maximumNumberOfTouches = 2
        view.addGestureRecognizer(pan)

        let pinch = UIPinchGestureRecognizer(target: self, action: #selector(handlePinch(_:)))
        view.addGestureRecognizer(pinch)

        let dbl = UITapGestureRecognizer(target: self, action: #selector(handleDoubleTap))
        dbl.numberOfTapsRequired = 2
        view.addGestureRecognizer(dbl)

        // Text tap-to-place (`ModelPreviewView.onSingleTapConfirmed`): waits for the double tap
        // to fail so re-framing still works, and does nothing unless a tap listener is set.
        let single = UITapGestureRecognizer(target: self, action: #selector(handleSingleTap(_:)))
        single.numberOfTapsRequired = 1
        single.require(toFail: dbl)
        view.addGestureRecognizer(single)
    }

    @objc private func handlePan(_ g: UIPanGestureRecognizer) {
        guard let view = mtkView else { return }
        let pt = g.translation(in: view)
        if g.state == .began {
            lastPanPoint = pt
            return
        }
        let dx = Float(pt.x - lastPanPoint.x)
        let dy = Float(pt.y - lastPanPoint.y)
        lastPanPoint = pt
        if g.numberOfTouches >= 2 {
            camera.pan(deltaX: dx, deltaY: dy)
        } else {
            camera.orbit(deltaX: dx, deltaY: dy)
        }
        view.setNeedsDisplay()
    }

    @objc private func handlePinch(_ g: UIPinchGestureRecognizer) {
        guard let view = mtkView else { return }
        if g.state == .changed {
            camera.zoom(scale: Float(g.scale))
            g.scale = 1
            view.setNeedsDisplay()
        }
    }

    @objc private func handleDoubleTap() {
        frameCurrentMesh()
        mtkView?.setNeedsDisplay()
    }

    /// `ModelPreviewView.raycastTap`: unproject the tap with the camera the frame was drawn with
    /// and pick the nearest printed part under it.
    @objc private func handleSingleTap(_ g: UITapGestureRecognizer) {
        guard let listener = onSurfaceTap, let view = mtkView, let mesh else { return }
        let size = view.bounds.size
        guard size.width > 1, size.height > 1 else { return }
        let pt = g.location(in: view)
        let aspect = Float(size.width / size.height)
        let vp = camera.viewProjectionMatrix(aspect: aspect)
        let targets = TextOverlayGeometry.pickTargets(mesh: mesh, poses: poses, skipped: skipped, volume: volume)
        guard let hit = MeshRaycaster.raycastScreenTap(
            mesh: mesh,
            targets: targets,
            screenX: Float(pt.x),
            screenY: Float(pt.y),
            viewportWidth: Float(size.width),
            viewportHeight: Float(size.height),
            viewProjection: TextOverlayGeometry.columnMajor(vp),
            ndcNearZ: 0
        ) else { return }
        listener(hit)
    }

    private func syncTextOverlayBuffers() {
        guard let dev = MetalPipelineCache.shared.device else { return }
        var active = Set<Int64>()
        for ov in textOverlays {
            active.insert(ov.id)
            if let existing = gpuTextOverlays[ov.id], existing.revision == ov.revision { continue }
            let m = ov.mesh
            let u32 = m.indices.map { UInt32(max(0, $0)) }
            guard !m.positions.isEmpty, !u32.isEmpty,
                  m.normals.count == m.positions.count,
                  let pos = dev.makeBuffer(bytes: m.positions, length: m.positions.count * MemoryLayout<Float>.size),
                  let norm = dev.makeBuffer(bytes: m.normals, length: m.normals.count * MemoryLayout<Float>.size),
                  let idx = dev.makeBuffer(bytes: u32, length: u32.count * MemoryLayout<UInt32>.size)
            else {
                gpuTextOverlays.removeValue(forKey: ov.id)
                continue
            }
            gpuTextOverlays[ov.id] = GpuTextOverlay(
                revision: ov.revision,
                posBuffer: pos,
                normBuffer: norm,
                idxBuffer: idx,
                indexCount: u32.count
            )
        }
        gpuTextOverlays = gpuTextOverlays.filter { active.contains($0.key) }
    }

    func update(
        mesh: MeshData,
        volume: PrintVolume,
        poses: [ModelTransform]?,
        skipped: Set<Int>,
        selectedPart: Int,
        plateColorHex: String,
        modelColorHex: String,
        extruderColors: [String],
        darkBackground: Bool,
        revealFraction: Float?,
        autoRotate: Bool,
        textOverlays: [TextOverlay3D] = [],
        onSurfaceTap: ((SurfaceHit) -> Void)? = nil,
        view: MTKView
    ) {
        self.textOverlays = textOverlays
        self.onSurfaceTap = onSurfaceTap
        syncTextOverlayBuffers()
        self.mesh = mesh
        self.volume = volume
        self.poses = poses
        self.skipped = skipped
        self.selectedPart = selectedPart
        self.plateColor = ViewportColors.rgb(hex: plateColorHex, fallback: SIMD3<Float>(0.20, 0.22, 0.26))
        self.modelColor = ViewportColors.rgb(hex: modelColorHex, fallback: SIMD3<Float>(0.85, 0.31, 0.24))
        self.extruderPalette = extruderColors.map { ViewportColors.rgb(hex: $0, fallback: self.modelColor) }
        self.darkBackground = darkBackground
        if revealFraction == nil {
            self.targetRevealFraction = nil
            self.displayedRevealFraction = 1.0
        } else {
            let clamped = min(max(revealFraction!, 0.02), 1.0)
            if self.targetRevealFraction == nil {
                self.displayedRevealFraction = clamped
            }
            self.targetRevealFraction = clamped
        }
        self.autoRotate = autoRotate
        view.clearColor = ViewportColors.clearColor(darkBackground: darkBackground)
        view.enableSetNeedsDisplay = !autoRotate
        view.isPaused = !autoRotate

        if cachedVolume != volume {
            rebuildPlateBuffers()
            cachedVolume = volume
        }
        let meshHash = mesh.positions.count ^ (mesh.indices.count << 4) ^ (mesh.triExtruders?.count ?? 0) ^ Int(truncatingIfNeeded: mesh.maxZ.bitPattern) ^ Int(truncatingIfNeeded: mesh.minX.bitPattern)
        if meshHash != cachedMeshId {
            rebuildMeshBuffers(mesh: mesh)
            cachedMeshId = meshHash
            frameCurrentMesh()
        }
        if !autoRotate {
            view.setNeedsDisplay()
        }
    }

    private func frameCurrentMesh(aspect: Float? = nil) {
        guard let mesh else { return }
        let plateCenter = SIMD3<Float>(volume.width * 0.5, volume.depth * 0.5, (mesh.maxZ - mesh.minZ) * 0.5)
        let modelR = max(mesh.maxRadius, 18)
        let resolvedAspect: Float = {
            if let aspect, aspect > 0.1 { return aspect }
            if let v = mtkView, v.drawableSize.width > 1, v.drawableSize.height > 1 {
                return Float(v.drawableSize.width / v.drawableSize.height)
            }
            return 1.0
        }()
        camera.frame(
            center: plateCenter,
            radius: max(modelR * 1.05, min(volume.width, volume.depth) * 0.22),
            aspect: resolvedAspect
        )
        needsInitialFrame = (mtkView?.drawableSize.width ?? 0) <= 1
    }

    private func rebuildPlateBuffers() {
        guard let dev = MetalPipelineCache.shared.device else { return }
        let (pos, norm) = BuildPlateGeometry.plateQuad(width: volume.width, depth: volume.depth)
        let packedPos = pos.flatMap { [$0.x, $0.y, $0.z] }
        let packedNorm = norm.flatMap { [$0.x, $0.y, $0.z] }
        platePosBuffer = dev.makeBuffer(bytes: packedPos, length: packedPos.count * MemoryLayout<Float>.size)
        plateNormBuffer = dev.makeBuffer(bytes: packedNorm, length: packedNorm.count * MemoryLayout<Float>.size)

        let grid = BuildPlateGeometry.gridLines(width: volume.width, depth: volume.depth)
        gridVertCount = grid.count
        var packedGrid: [Float] = []
        packedGrid.reserveCapacity(grid.count * 7)
        for v in grid {
            packedGrid.append(contentsOf: [v.position.x, v.position.y, v.position.z, v.color.x, v.color.y, v.color.z, v.color.w])
        }
        if !packedGrid.isEmpty {
            gridBuffer = dev.makeBuffer(bytes: packedGrid, length: packedGrid.count * MemoryLayout<Float>.size)
        }
    }

    private func rebuildMeshBuffers(mesh: MeshData) {
        guard let dev = MetalPipelineCache.shared.device else { return }
        guard !mesh.positions.isEmpty, !mesh.indices.isEmpty else {
            posBuffer = nil; normBuffer = nil; idxBuffer = nil; indexCount = 0
            return
        }
        posBuffer = dev.makeBuffer(bytes: mesh.positions, length: mesh.positions.count * MemoryLayout<Float>.size)
        let norms: [Float] = mesh.normals.count == mesh.positions.count
            ? mesh.normals
            : [Float](repeating: 0, count: mesh.positions.count)
        normBuffer = dev.makeBuffer(bytes: norms, length: norms.count * MemoryLayout<Float>.size)
        let u32Indices = mesh.indices.map { UInt32(max(0, $0)) }
        idxBuffer = dev.makeBuffer(bytes: u32Indices, length: u32Indices.count * MemoryLayout<UInt32>.size)
        indexCount = u32Indices.count

        toolIdxBuffer = nil
        partToolDraws = []
        if let triExt = mesh.triExtruders, triExt.count == mesh.indices.count / 3 {
            // triExtruders are 1-based 3MF extruder ids (0/1 both mean the first filament).
            let distinct = Set(triExt.map { max($0 - 1, 0) })
            if distinct.count > 1 || (distinct.first ?? 0) > 0 {
                let parts = mesh.partsForRendering
                var packed: [UInt32] = []
                packed.reserveCapacity(u32Indices.count)
                var drawsPerPart: [[ToolDrawBatch]] = []
                drawsPerPart.reserveCapacity(parts.count)
                for part in parts {
                    var buckets: [Int: [UInt32]] = [:]
                    let triStart = part.indexOffset / 3
                    let triEnd = min(triExt.count, (part.indexOffset + part.indexCount) / 3)
                    if triStart < triEnd {
                        for t in triStart..<triEnd {
                            let filament = max(triExt[t] - 1, 0)
                            let iBase = t * 3
                            buckets[filament, default: []].append(contentsOf: [
                                u32Indices[iBase], u32Indices[iBase + 1], u32Indices[iBase + 2]
                            ])
                        }
                    }
                    var batches: [ToolDrawBatch] = []
                    for filament in buckets.keys.sorted() {
                        guard let inds = buckets[filament], !inds.isEmpty else { continue }
                        let offset = packed.count
                        packed.append(contentsOf: inds)
                        batches.append(ToolDrawBatch(filament: filament, indexOffset: offset, indexCount: inds.count))
                    }
                    drawsPerPart.append(batches)
                }
                if !packed.isEmpty {
                    toolIdxBuffer = dev.makeBuffer(bytes: packed, length: packed.count * MemoryLayout<UInt32>.size)
                    partToolDraws = drawsPerPart
                }
            }
        }
    }

    func mtkView(_ view: MTKView, drawableSizeWillChange size: CGSize) {
        if needsInitialFrame && size.width > 1 && size.height > 1 {
            frameCurrentMesh(aspect: Float(size.width / size.height))
        }
        view.setNeedsDisplay()
    }

    func draw(in view: MTKView) {
        let cache = MetalPipelineCache.shared
        guard let queue = cache.commandQueue,
              let meshPipe = cache.meshPipeline,
              let linePipe = cache.linePipeline,
              let depthState = cache.depthState
        else {
            onUnavailable()
            return
        }
        // Transient nil drawable/passDesc happens during initial layout or backgrounding; skip frame without disabling Metal.
        guard let passDesc = view.currentRenderPassDescriptor,
              let drawable = view.currentDrawable,
              let cmd = queue.makeCommandBuffer(),
              let enc = cmd.makeRenderCommandEncoder(descriptor: passDesc)
        else {
            return
        }

        if autoRotate {
            camera.orbit(deltaX: 0.75, deltaY: 0)
            if let target = targetRevealFraction {
                // Smoothly chase slicer progress so the Z-reveal scanline glides continuously.
                displayedRevealFraction += (target - displayedRevealFraction) * 0.08
            }
        } else if let target = targetRevealFraction {
            displayedRevealFraction = target
        }

        let aspect = Float(max(view.drawableSize.width, 1) / max(view.drawableSize.height, 1))
        let vp = camera.viewProjectionMatrix(aspect: aspect)
        let eye = camera.eyePosition
        let camPos4 = SIMD4<Float>(eye.x, eye.y, eye.z, 1.0)
        enc.setDepthStencilState(depthState)

        // 1. Build plate. Opaque and first from above; from below (the orbit reaches under the
        // plate, as on Android) that would hide the model, so it is drawn last at Android's
        // `PreviewRenderer.PLATE_ALPHA` instead and the underside shows through.
        let plateFromBelow = eye.z < 0
        func drawPlate(alpha: Float) {
            guard let pPos = platePosBuffer, let pNorm = plateNormBuffer else { return }
            var u = MeshUniforms(
                model: matrix_identity_float4x4,
                viewProj: vp,
                color: SIMD4<Float>(plateColor.x, plateColor.y, plateColor.z, alpha),
                plateMinMax: SIMD4<Float>(0, 0, volume.width, volume.depth),
                cameraPos: camPos4,
                plateEdge: 3.0
            )
            enc.setRenderPipelineState(meshPipe)
            enc.setDepthStencilState(depthState)
            enc.setVertexBuffer(pPos, offset: 0, index: 0)
            enc.setVertexBuffer(pNorm, offset: 0, index: 1)
            enc.setVertexBytes(&u, length: MemoryLayout<MeshUniforms>.size, index: 2)
            enc.setFragmentBytes(&u, length: MemoryLayout<MeshUniforms>.size, index: 0)
            enc.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 6)
        }
        if !plateFromBelow { drawPlate(alpha: 1.0) }

        // 2. Grid lines
        if let gBuf = gridBuffer, gridVertCount > 0 {
            var lu = LineUniforms(viewProj: vp)
            enc.setRenderPipelineState(linePipe)
            enc.setVertexBuffer(gBuf, offset: 0, index: 0)
            enc.setVertexBytes(&lu, length: MemoryLayout<LineUniforms>.size, index: 1)
            enc.drawPrimitives(type: .line, vertexStart: 0, vertexCount: gridVertCount)
        }

        // 3. Model parts
        if let mesh, let vPos = posBuffer, let vNorm = normBuffer, let iBuf = idxBuffer, indexCount > 0 {
            let parts = mesh.partsForRendering
            let plateCenter = SIMD2<Float>(volume.width * 0.5, volume.depth * 0.5)
            // Compute active Z reveal cutoff across posed parts when slicing animation is active.
            let revealCutoffZ: Float = {
                guard targetRevealFraction != nil else { return 1.0e9 }
                var maxTall: Float = 1.0
                for (idx, part) in parts.enumerated() where !skipped.contains(idx) {
                    let pose = (poses != nil && idx < poses!.count) ? poses![idx] : ModelTransform()
                    let ext = pose.extents(
                        (part.maxX - part.minX) * 0.5,
                        (part.maxY - part.minY) * 0.5,
                        (part.maxZ - part.minZ) * 0.5
                    )
                    maxTall = max(maxTall, ext[2] * 2.0)
                }
                return max(0.3, maxTall * displayedRevealFraction)
            }()
            enc.setRenderPipelineState(meshPipe)
            enc.setVertexBuffer(vPos, offset: 0, index: 0)
            enc.setVertexBuffer(vNorm, offset: 0, index: 1)
            var outlined: (part: MeshPart, matrix: simd_float4x4, revealZ: Float)? = nil

            for (idx, part) in parts.enumerated() {
                guard part.indexCount > 0, part.indexOffset + part.indexCount <= indexCount else { continue }
                let pose = (poses != nil && idx < poses!.count) ? poses![idx] : ModelTransform()
                let isSkipped = skipped.contains(idx)
                let modelMat = OrbitCamera3D.modelMatrix(
                    for: pose,
                    boundsMin: SIMD3<Float>(part.minX, part.minY, part.minZ),
                    boundsMax: SIMD3<Float>(part.maxX, part.maxY, part.maxZ),
                    plateCenter: plateCenter
                )
                let isHighlighted = targetRevealFraction == nil && parts.count > 1 && idx == selectedPart
                if !isSkipped,
                   let tBuf = toolIdxBuffer,
                   !extruderPalette.isEmpty,
                   idx < partToolDraws.count,
                   !partToolDraws[idx].isEmpty
                {
                    // A selected multi-colour piece keeps its filament colours (a gold fill would
                    // hide what the user is checking); it is stencil-marked and outlined below.
                    if isHighlighted, let markState = cache.stencilMarkState, cache.outlineState != nil {
                        enc.setDepthStencilState(markState)
                        enc.setStencilReferenceValue(1)
                        outlined = (
                            part,
                            OrbitCamera3D.outlineMatrix(modelMat, part: part, thicknessMm: max(1, min(volume.width, volume.depth) * 0.01)),
                            revealCutoffZ
                        )
                    }
                    defer { enc.setDepthStencilState(depthState) }
                    for batch in partToolDraws[idx] {
                        // Android `rebuildPartDraws`: `(ext - 1).coerceIn(0, k - 1)`.
                        let rgb = extruderPalette[min(batch.filament, extruderPalette.count - 1)]
                        var u = MeshUniforms(
                            model: modelMat,
                            viewProj: vp,
                            color: SIMD4<Float>(rgb.x, rgb.y, rgb.z, 1.0),
                            plateMinMax: .zero,
                            cameraPos: camPos4,
                            plateEdge: 0,
                            revealZ: revealCutoffZ
                        )
                        enc.setVertexBytes(&u, length: MemoryLayout<MeshUniforms>.size, index: 2)
                        enc.setFragmentBytes(&u, length: MemoryLayout<MeshUniforms>.size, index: 0)
                        enc.drawIndexedPrimitives(
                            type: .triangle,
                            indexCount: batch.indexCount,
                            indexType: .uint32,
                            indexBuffer: tBuf,
                            indexBufferOffset: batch.indexOffset * MemoryLayout<UInt32>.size
                        )
                    }
                } else {
                    // A selected single-colour piece is outlined like a multi-colour one, keeping
                    // its filament colour; the gold fill is only a fallback without stencil states.
                    let outlineSelected = !isSkipped && isHighlighted
                        && cache.stencilMarkState != nil && cache.outlineState != nil
                    if outlineSelected, let markState = cache.stencilMarkState {
                        enc.setDepthStencilState(markState)
                        enc.setStencilReferenceValue(1)
                        outlined = (
                            part,
                            OrbitCamera3D.outlineMatrix(modelMat, part: part, thicknessMm: max(1, min(volume.width, volume.depth) * 0.01)),
                            revealCutoffZ
                        )
                    }
                    defer { if outlineSelected { enc.setDepthStencilState(depthState) } }
                    let col: SIMD4<Float>
                    if isSkipped {
                        col = SIMD4<Float>(0.55, 0.55, 0.58, 0.32)
                    } else if isHighlighted && !outlineSelected {
                        col = SIMD4<Float>(0.91, 0.72, 0.29, 1.0) // LanternGold highlight
                    } else {
                        col = SIMD4<Float>(modelColor.x, modelColor.y, modelColor.z, 1.0)
                    }
                    var u = MeshUniforms(
                        model: modelMat,
                        viewProj: vp,
                        color: col,
                        plateMinMax: .zero,
                        cameraPos: camPos4,
                        plateEdge: 0,
                        revealZ: revealCutoffZ
                    )
                    enc.setVertexBytes(&u, length: MemoryLayout<MeshUniforms>.size, index: 2)
                    enc.setFragmentBytes(&u, length: MemoryLayout<MeshUniforms>.size, index: 0)
                    enc.drawIndexedPrimitives(
                        type: .triangle,
                        indexCount: part.indexCount,
                        indexType: .uint32,
                        indexBuffer: iBuf,
                        indexBufferOffset: part.indexOffset * MemoryLayout<UInt32>.size
                    )
                }
            }

            // Outline pass for the selected piece: the enlarged piece in gold, only
            // where the piece itself did not draw (stencil != 1), still hidden behind nearer pieces.
            if let o = outlined, let outlineState = cache.outlineState {
                enc.setDepthStencilState(outlineState)
                enc.setStencilReferenceValue(1)
                var u = MeshUniforms(
                    model: o.matrix,
                    viewProj: vp,
                    color: SIMD4<Float>(0.91, 0.72, 0.29, 1.0), // LanternGold
                    plateMinMax: .zero,
                    cameraPos: camPos4,
                    plateEdge: 0,
                    revealZ: o.revealZ
                )
                enc.setVertexBytes(&u, length: MemoryLayout<MeshUniforms>.size, index: 2)
                enc.setFragmentBytes(&u, length: MemoryLayout<MeshUniforms>.size, index: 0)
                enc.drawIndexedPrimitives(
                    type: .triangle,
                    indexCount: o.part.indexCount,
                    indexType: .uint32,
                    indexBuffer: iBuf,
                    indexBufferOffset: o.part.indexOffset * MemoryLayout<UInt32>.size
                )
                enc.setDepthStencilState(depthState)
            }
        }

        // 4. Text stamps on top of the model (`PreviewRenderer.drawTextOverlays`).
        if !textOverlays.isEmpty {
            enc.setRenderPipelineState(meshPipe)
            for ov in textOverlays {
                guard let gpu = gpuTextOverlays[ov.id], gpu.indexCount > 0 else { continue }
                var u = MeshUniforms(
                    model: ov.matrix,
                    viewProj: vp,
                    color: SIMD4<Float>(ov.color.x, ov.color.y, ov.color.z, ov.alpha),
                    plateMinMax: .zero,
                    cameraPos: camPos4,
                    plateEdge: 0
                )
                enc.setVertexBuffer(gpu.posBuffer, offset: 0, index: 0)
                enc.setVertexBuffer(gpu.normBuffer, offset: 0, index: 1)
                enc.setVertexBytes(&u, length: MemoryLayout<MeshUniforms>.size, index: 2)
                enc.setFragmentBytes(&u, length: MemoryLayout<MeshUniforms>.size, index: 0)
                if ov.depthBias {
                    // glPolygonOffset(-2, -2): pull the carved footprint toward the camera.
                    enc.setDepthBias(-2, slopeScale: -2, clamp: 0)
                }
                enc.drawIndexedPrimitives(
                    type: .triangle,
                    indexCount: gpu.indexCount,
                    indexType: .uint32,
                    indexBuffer: gpu.idxBuffer,
                    indexBufferOffset: 0
                )
                if ov.depthBias {
                    enc.setDepthBias(0, slopeScale: 0, clamp: 0)
                }
            }
        }

        if plateFromBelow { drawPlate(alpha: 0.5) }

        enc.endEncoding()
        cmd.present(drawable)
        cmd.commit()
    }
}

// MARK: - Metal G-code Toolpath Representable (`MTKView`)

private struct MetalGcodeRepresentable: UIViewRepresentable {
    let toolpath: GcodeToolpath
    let volume: PrintVolume
    let maxLayer: Int
    let colorMode: GcodeColorMode
    let hiddenParts: Set<GcodePart>
    let showTravel: Bool
    let isolateLayer: Bool
    let pathProgress: Float
    let plateColorHex: String
    let defaultFilamentColorHex: String
    let darkBackground: Bool
    let onUnavailable: () -> Void

    func makeCoordinator() -> MetalGcodeCoordinator {
        MetalGcodeCoordinator(volume: volume, onUnavailable: onUnavailable)
    }

    func makeUIView(context: Context) -> MTKView {
        let view = MTKView(frame: .zero, device: MetalPipelineCache.shared.device)
        view.colorPixelFormat = .bgra8Unorm
        view.depthStencilPixelFormat = .depth32Float_stencil8
        view.clearStencil = 0
        view.sampleCount = MetalPipelineCache.shared.sampleCount
        view.clearColor = ViewportColors.clearColor(darkBackground: darkBackground)
        view.enableSetNeedsDisplay = true
        view.isPaused = true
        view.delegate = context.coordinator
        context.coordinator.attachGestures(to: view)
        context.coordinator.update(
            toolpath: toolpath,
            volume: volume,
            maxLayer: maxLayer,
            colorMode: colorMode,
            hiddenParts: hiddenParts,
            showTravel: showTravel,
            isolateLayer: isolateLayer,
            pathProgress: pathProgress,
            plateColorHex: plateColorHex,
            defaultFilamentColorHex: defaultFilamentColorHex,
            darkBackground: darkBackground,
            view: view
        )
        return view
    }

    func updateUIView(_ uiView: MTKView, context: Context) {
        context.coordinator.update(
            toolpath: toolpath,
            volume: volume,
            maxLayer: maxLayer,
            colorMode: colorMode,
            hiddenParts: hiddenParts,
            showTravel: showTravel,
            isolateLayer: isolateLayer,
            pathProgress: pathProgress,
            plateColorHex: plateColorHex,
            defaultFilamentColorHex: defaultFilamentColorHex,
            darkBackground: darkBackground,
            view: uiView
        )
    }
}

@MainActor
private final class MetalGcodeCoordinator: NSObject, MTKViewDelegate {
    /// Prism corners per segment, as indices into the 8 corners `gcode_segment_vertex` derives
    /// (6 triangles: top face, +side wall, -side wall).
    private static let segmentIndices: [UInt16] = [0, 1, 2, 1, 3, 2, 0, 2, 6, 0, 6, 4, 1, 7, 3, 1, 5, 7]

    private var camera = OrbitCamera3D()
    private var volume: PrintVolume
    private var maxLayer: Int = 1
    private var colorMode: GcodeColorMode = .filament
    private var hiddenParts: Set<GcodePart> = []
    private var showTravel: Bool = false
    private var isolateLayer: Bool = false
    private var pathProgress: Float = 1.0
    private var plateColor = SIMD3<Float>(0.18, 0.21, 0.25)
    private var defaultFilamentRGB = SIMD3<Float>(0.85, 0.31, 0.24)
    private let onUnavailable: () -> Void

    private var platePosBuffer: MTLBuffer?
    private var plateNormBuffer: MTLBuffer?
    private var gridBuffer: MTLBuffer?
    private var gridVertCount: Int = 0
    private var segmentBuffer: MTLBuffer?
    private var segmentIndexBuffer: MTLBuffer?
    /// Instance range (into `segmentBuffer`) of each layer.
    private var layerSegmentRanges: [(start: Int, count: Int)] = []
    private var travelBuffer: MTLBuffer?
    private var travelVertexCount: Int = 0
    private var cachedTravelLayer: Int = -1
    private var nozzleMarkerBuffer: MTLBuffer?
    private var nozzleMarkerVertCount: Int = 0
    private var cachedRenderKey: String = ""
    private var cachedPathIdentity: Int = 0
    private var cachedVolume: PrintVolume?
    private var needsInitialFrame: Bool = true
    private var toolpath: GcodeToolpath?
    private weak var mtkView: MTKView?
    private var lastPanPoint: CGPoint = .zero

    init(volume: PrintVolume, onUnavailable: @escaping () -> Void) {
        self.volume = volume
        self.onUnavailable = onUnavailable
        super.init()
    }

    func attachGestures(to view: MTKView) {
        self.mtkView = view
        let pan = UIPanGestureRecognizer(target: self, action: #selector(handlePan(_:)))
        pan.minimumNumberOfTouches = 1
        pan.maximumNumberOfTouches = 2
        view.addGestureRecognizer(pan)

        let pinch = UIPinchGestureRecognizer(target: self, action: #selector(handlePinch(_:)))
        view.addGestureRecognizer(pinch)

        let dbl = UITapGestureRecognizer(target: self, action: #selector(handleDoubleTap))
        dbl.numberOfTapsRequired = 2
        view.addGestureRecognizer(dbl)
    }

    @objc private func handlePan(_ g: UIPanGestureRecognizer) {
        guard let view = mtkView else { return }
        let pt = g.translation(in: view)
        if g.state == .began { lastPanPoint = pt; return }
        let dx = Float(pt.x - lastPanPoint.x)
        let dy = Float(pt.y - lastPanPoint.y)
        lastPanPoint = pt
        if g.numberOfTouches >= 2 { camera.pan(deltaX: dx, deltaY: dy) }
        else { camera.orbit(deltaX: dx, deltaY: dy) }
        view.setNeedsDisplay()
    }

    @objc private func handlePinch(_ g: UIPinchGestureRecognizer) {
        guard let view = mtkView else { return }
        if g.state == .changed {
            camera.zoom(scale: Float(g.scale))
            g.scale = 1
            view.setNeedsDisplay()
        }
    }

    @objc private func handleDoubleTap() {
        frameToolpath()
        mtkView?.setNeedsDisplay()
    }

    func update(
        toolpath: GcodeToolpath,
        volume: PrintVolume,
        maxLayer: Int,
        colorMode: GcodeColorMode,
        hiddenParts: Set<GcodePart>,
        showTravel: Bool,
        isolateLayer: Bool,
        pathProgress: Float,
        plateColorHex: String,
        defaultFilamentColorHex: String,
        darkBackground: Bool,
        view: MTKView
    ) {
        self.toolpath = toolpath
        self.volume = volume
        self.maxLayer = maxLayer
        self.colorMode = colorMode
        self.hiddenParts = hiddenParts
        self.showTravel = showTravel
        self.isolateLayer = isolateLayer
        self.pathProgress = pathProgress
        self.plateColor = ViewportColors.rgb(hex: plateColorHex, fallback: SIMD3<Float>(0.20, 0.22, 0.26))
        self.defaultFilamentRGB = ViewportColors.rgb(hex: defaultFilamentColorHex, fallback: SIMD3<Float>(0.85, 0.31, 0.24))
        view.clearColor = ViewportColors.clearColor(darkBackground: darkBackground)

        if cachedVolume != volume {
            rebuildPlateBuffers()
            cachedVolume = volume
        }
        let pathId = toolpath.layers.count ^ Int(truncatingIfNeeded: toolpath.maxZ.bitPattern) ^ (toolpath.layers.first?.segments.count ?? 0)
        let hiddenMask = hiddenParts.reduce(0) { $0 | (1 << Int($1.rawValue)) }
        // The tool colours are part of the key: re-slicing with other spools gives the same
        // geometry, and the buffers would otherwise keep the previous slice's colours.
        let renderKey = "\(pathId)|\(colorMode.rawValue)|\(hiddenMask)|\(defaultFilamentColorHex)|\(toolpath.filamentColors.joined(separator: ","))"
        if renderKey != cachedRenderKey {
            rebuildToolpathBuffer(toolpath, colorMode: colorMode, hiddenParts: hiddenParts)
            cachedRenderKey = renderKey
            if pathId != cachedPathIdentity {
                cachedPathIdentity = pathId
                frameToolpath()
            }
            cachedTravelLayer = -1
        }
        let activeLayerIdx = min(max(maxLayer, 1), max(toolpath.layers.count, 1)) - 1
        if showTravel && activeLayerIdx != cachedTravelLayer {
            rebuildTravelBuffer(toolpath: toolpath, layerIndex: activeLayerIdx)
            cachedTravelLayer = activeLayerIdx
        }
        rebuildNozzleMarker(toolpath: toolpath, layerIndex: activeLayerIdx, progress: pathProgress)
        view.setNeedsDisplay()
    }

    private func frameToolpath(aspect: Float? = nil) {
        guard let tp = toolpath else { return }
        let resolvedAspect: Float = {
            if let aspect, aspect > 0.1 { return aspect }
            if let v = mtkView, v.drawableSize.width > 1, v.drawableSize.height > 1 {
                return Float(v.drawableSize.width / v.drawableSize.height)
            }
            return 1.0
        }()
        camera.frame(
            center: SIMD3<Float>(tp.centerX, tp.centerY, tp.centerZ),
            radius: max(tp.maxRadius * 1.05, 18),
            aspect: resolvedAspect
        )
        needsInitialFrame = (mtkView?.drawableSize.width ?? 0) <= 1
    }

    private func rebuildPlateBuffers() {
        guard let dev = MetalPipelineCache.shared.device else { return }
        let (pos, norm) = BuildPlateGeometry.plateQuad(width: volume.width, depth: volume.depth)
        let packedPos = pos.flatMap { [$0.x, $0.y, $0.z] }
        let packedNorm = norm.flatMap { [$0.x, $0.y, $0.z] }
        platePosBuffer = dev.makeBuffer(bytes: packedPos, length: packedPos.count * MemoryLayout<Float>.size)
        plateNormBuffer = dev.makeBuffer(bytes: packedNorm, length: packedNorm.count * MemoryLayout<Float>.size)

        let grid = BuildPlateGeometry.gridLines(width: volume.width, depth: volume.depth)
        gridVertCount = grid.count
        var packedGrid: [Float] = []
        packedGrid.reserveCapacity(grid.count * 7)
        for v in grid {
            packedGrid.append(contentsOf: [v.position.x, v.position.y, v.position.z, v.color.x, v.color.y, v.color.z, v.color.w])
        }
        if !packedGrid.isEmpty {
            gridBuffer = dev.makeBuffer(bytes: packedGrid, length: packedGrid.count * MemoryLayout<Float>.size)
        }
    }

    private static func quantizeByte(_ v: Float) -> UInt8 {
        UInt8(min(255, max(0, Int((v * 255.0).rounded()))))
    }

    /// Builds one `SegmentInstance` per visible extrusion; `gcode_segment_vertex` expands each into
    /// the solid ribbon (top face + side walls with true line width & layer height) that Android's
    /// `GcodePreviewParser.emitSegment` emits. 32 bytes per segment instead of 18 x 16-byte
    /// vertices, which is what lets the parser keep big files at full detail.
    private func rebuildToolpathBuffer(
        _ tp: GcodeToolpath,
        colorMode: GcodeColorMode,
        hiddenParts: Set<GcodePart>
    ) {
        guard let dev = MetalPipelineCache.shared.device else { return }
        if segmentIndexBuffer == nil {
            segmentIndexBuffer = dev.makeBuffer(
                bytes: Self.segmentIndices,
                length: Self.segmentIndices.count * MemoryLayout<UInt16>.size
            )
        }
        // A bitmask instead of `Set.contains` keeps the two passes over ~1M segments cheap on the main actor.
        let hiddenMask = hiddenParts.reduce(UInt32(0)) { $0 | (1 << UInt32($1.rawValue)) }
        @inline(__always)
        func isHidden(_ part: GcodePart) -> Bool { hiddenMask & (1 << UInt32(part.rawValue)) != 0 }
        var totalVisibleSegs = 0
        for layer in tp.layers {
            for seg in layer.segments where !isHidden(seg.part) {
                totalVisibleSegs += 1
            }
        }
        var ranges: [(start: Int, count: Int)] = []
        ranges.reserveCapacity(tp.layers.count)
        guard totalVisibleSegs > 0,
              let buffer = dev.makeBuffer(
                  length: totalVisibleSegs * MemoryLayout<SegmentInstance>.stride,
                  options: .storageModeShared
              )
        else {
            layerSegmentRanges = tp.layers.map { _ in (start: 0, count: 0) }
            segmentBuffer = nil
            return
        }
        let out = buffer.contents().bindMemory(to: SegmentInstance.self, capacity: totalVisibleSegs)

        // Filament / line-type colours depend only on (part, tool): resolve each pair once
        // instead of re-parsing the filament hex string for every segment. 0 = not resolved yet.
        var colorCache = [UInt32](repeating: 0, count: GcodePart.allCases.count << 8)
        @inline(__always)
        func um(_ mm: Float) -> UInt16 { UInt16(min(65_535, max(0, Int((mm * 1000).rounded())))) }

        var n = 0
        for layer in tp.layers {
            let start = n
            for seg in layer.segments {
                if isHidden(seg.part) { continue }
                let dx = seg.x1 - seg.x0
                let dy = seg.y1 - seg.y0
                if dx * dx + dy * dy <= 1e-8 { continue }

                let rgb: (UInt8, UInt8, UInt8)
                if colorMode == .speed {
                    let c = ViewportColors.toolpathColor(segment: seg, mode: colorMode, toolpath: tp, defaultFilamentRGB: defaultFilamentRGB)
                    rgb = (Self.quantizeByte(c.x), Self.quantizeByte(c.y), Self.quantizeByte(c.z))
                } else {
                    let key = Int(seg.part.rawValue) << 8 | Int(seg.tool)
                    var packed = colorCache[key]
                    if packed == 0 {
                        let c = ViewportColors.toolpathColor(segment: seg, mode: colorMode, toolpath: tp, defaultFilamentRGB: defaultFilamentRGB)
                        packed = 1 << 24 | UInt32(Self.quantizeByte(c.x)) << 16 | UInt32(Self.quantizeByte(c.y)) << 8 | UInt32(Self.quantizeByte(c.z))
                        colorCache[key] = packed
                    }
                    rgb = (UInt8(truncatingIfNeeded: packed >> 16), UInt8(truncatingIfNeeded: packed >> 8), UInt8(truncatingIfNeeded: packed))
                }
                out[n] = SegmentInstance(
                    x0: seg.x0, y0: seg.y0, z0: seg.z0,
                    x1: seg.x1, y1: seg.y1, z1: seg.z1,
                    halfWidthUm: um(max(0.08, seg.width) * 0.5),
                    wallHeightUm: um(max(0.06, seg.height)),
                    r: rgb.0, g: rgb.1, b: rgb.2, a: 255
                )
                n += 1
            }
            ranges.append((start: start, count: n - start))
        }
        layerSegmentRanges = ranges
        segmentBuffer = n > 0 ? buffer : nil
    }

    private func rebuildTravelBuffer(toolpath tp: GcodeToolpath, layerIndex: Int) {
        guard let dev = MetalPipelineCache.shared.device, tp.layers.indices.contains(layerIndex) else {
            travelBuffer = nil
            travelVertexCount = 0
            return
        }
        let travels = tp.layers[layerIndex].travelSegments
        guard !travels.isEmpty else {
            travelBuffer = nil
            travelVertexCount = 0
            return
        }
        var floats: [Float] = []
        floats.reserveCapacity(travels.count * 14)
        let c = SIMD4<Float>(0.22, 0.74, 0.97, 0.72)
        for t in travels {
            floats.append(contentsOf: [t.x0, t.y0, t.z0 + 0.06, c.x, c.y, c.z, c.w])
            floats.append(contentsOf: [t.x1, t.y1, t.z1 + 0.06, c.x, c.y, c.z, c.w])
        }
        travelVertexCount = travels.count * 2
        travelBuffer = dev.makeBuffer(bytes: floats, length: floats.count * MemoryLayout<Float>.size)
    }

    /// Solid 3D shaded inverted pyramid nozzle indicator at the active extrusion endpoint
    /// (matching Android `PreviewGeometry.nozzleMarkerVertices()`).
    private func rebuildNozzleMarker(toolpath tp: GcodeToolpath, layerIndex: Int, progress: Float) {
        guard progress < 0.999,
              let dev = MetalPipelineCache.shared.device,
              tp.layers.indices.contains(layerIndex)
        else {
            nozzleMarkerBuffer = nil
            nozzleMarkerVertCount = 0
            return
        }
        let visible = tp.layers[layerIndex].segments.filter {
            !hiddenParts.contains($0.part) && hypot($0.x1 - $0.x0, $0.y1 - $0.y0) > 1e-4
        }
        guard !visible.isEmpty else {
            nozzleMarkerBuffer = nil
            nozzleMarkerVertCount = 0
            return
        }
        let idx = min(visible.count - 1, max(0, Int((Float(visible.count) * progress).rounded(.down)) - 1))
        let seg = visible[idx]
        let tx = seg.x1
        let ty = seg.y1
        let tz = seg.z1
        let r: Float = 2.0
        let h: Float = 6.5
        // Brand LanternGold (#E8B84B)
        let cr: UInt8 = 232
        let cg: UInt8 = 184
        let cb: UInt8 = 75
        let ca: UInt8 = 255

        let pts: [(Float, Float, Float)] = [
            // 4 side faces meeting at tip (tx, ty, tz)
            (tx, ty, tz), (tx + r, ty + r, tz + h), (tx - r, ty + r, tz + h),
            (tx, ty, tz), (tx - r, ty + r, tz + h), (tx - r, ty - r, tz + h),
            (tx, ty, tz), (tx - r, ty - r, tz + h), (tx + r, ty - r, tz + h),
            (tx, ty, tz), (tx + r, ty - r, tz + h), (tx + r, ty + r, tz + h),
            // Top cap at z = tz + h
            (tx - r, ty - r, tz + h), (tx + r, ty - r, tz + h), (tx + r, ty + r, tz + h),
            (tx - r, ty - r, tz + h), (tx + r, ty + r, tz + h), (tx - r, ty + r, tz + h),
        ]
        let verts = pts.map { RibbonVertex(x: $0.0, y: $0.1, z: $0.2, r: cr, g: cg, b: cb, a: ca) }
        nozzleMarkerVertCount = verts.count
        nozzleMarkerBuffer = dev.makeBuffer(bytes: verts, length: verts.count * MemoryLayout<RibbonVertex>.stride)
    }

    func mtkView(_ view: MTKView, drawableSizeWillChange size: CGSize) {
        if needsInitialFrame && size.width > 1 && size.height > 1 {
            frameToolpath(aspect: Float(size.width / size.height))
        }
        view.setNeedsDisplay()
    }

    func draw(in view: MTKView) {
        let cache = MetalPipelineCache.shared
        guard let queue = cache.commandQueue,
              let meshPipe = cache.meshPipeline,
              let ribbonPipe = cache.ribbonPipeline,
              let segmentPipe = cache.segmentPipeline,
              let linePipe = cache.linePipeline,
              let depthState = cache.depthState
        else {
            onUnavailable()
            return
        }
        // Transient nil drawable/passDesc happens during initial layout or backgrounding; skip frame without disabling Metal.
        guard let passDesc = view.currentRenderPassDescriptor,
              let drawable = view.currentDrawable,
              let cmd = queue.makeCommandBuffer(),
              let enc = cmd.makeRenderCommandEncoder(descriptor: passDesc)
        else {
            return
        }

        let aspect = Float(max(view.drawableSize.width, 1) / max(view.drawableSize.height, 1))
        let vp = camera.viewProjectionMatrix(aspect: aspect)
        let eye = camera.eyePosition
        let camPos4 = SIMD4<Float>(eye.x, eye.y, eye.z, 1.0)
        enc.setDepthStencilState(depthState)

        // 1. Build plate. Opaque and first from above; from below (the orbit reaches under the
        // plate, as on Android) that would hide the model, so it is drawn last at Android's
        // `PreviewRenderer.PLATE_ALPHA` instead and the underside shows through.
        let plateFromBelow = eye.z < 0
        func drawPlate(alpha: Float) {
            guard let pPos = platePosBuffer, let pNorm = plateNormBuffer else { return }
            var u = MeshUniforms(
                model: matrix_identity_float4x4,
                viewProj: vp,
                color: SIMD4<Float>(plateColor.x, plateColor.y, plateColor.z, alpha),
                plateMinMax: SIMD4<Float>(0, 0, volume.width, volume.depth),
                cameraPos: camPos4,
                plateEdge: 3.0
            )
            enc.setRenderPipelineState(meshPipe)
            enc.setDepthStencilState(depthState)
            enc.setVertexBuffer(pPos, offset: 0, index: 0)
            enc.setVertexBuffer(pNorm, offset: 0, index: 1)
            enc.setVertexBytes(&u, length: MemoryLayout<MeshUniforms>.size, index: 2)
            enc.setFragmentBytes(&u, length: MemoryLayout<MeshUniforms>.size, index: 0)
            enc.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 6)
        }
        if !plateFromBelow { drawPlate(alpha: 1.0) }

        // 2. Grid lines
        if let gBuf = gridBuffer, gridVertCount > 0 {
            var lu = LineUniforms(viewProj: vp)
            enc.setRenderPipelineState(linePipe)
            enc.setVertexBuffer(gBuf, offset: 0, index: 0)
            enc.setVertexBytes(&lu, length: MemoryLayout<LineUniforms>.size, index: 1)
            enc.drawPrimitives(type: .line, vertexStart: 0, vertexCount: gridVertCount)
        }

        // 3. Solid 3D-shaded extrusion ribbons up to `maxLayer` (supporting 1-layer isolation and nozzle scrub)
        if let sBuf = segmentBuffer, let iBuf = segmentIndexBuffer, !layerSegmentRanges.isEmpty {
            let clamped = min(max(maxLayer, 1), layerSegmentRanges.count)
            let activeRange = layerSegmentRanges[clamped - 1]
            let scrubbing = pathProgress < 0.999
            let visibleActiveSegs = scrubbing
                ? max(0, Int((Float(activeRange.count) * pathProgress).rounded(.down)))
                : activeRange.count

            enc.setRenderPipelineState(segmentPipe)
            enc.setVertexBuffer(sBuf, offset: 0, index: 0)

            func drawSegments(start: Int, count: Int, dim: Float) {
                guard count > 0 else { return }
                var ru = RibbonUniforms(viewProj: vp, cameraPos: camPos4, dimFactor: dim)
                enc.setVertexBufferOffset(start * MemoryLayout<SegmentInstance>.stride, index: 0)
                enc.setVertexBytes(&ru, length: MemoryLayout<RibbonUniforms>.size, index: 1)
                enc.setFragmentBytes(&ru, length: MemoryLayout<RibbonUniforms>.size, index: 0)
                enc.drawIndexedPrimitives(
                    type: .triangle,
                    indexCount: Self.segmentIndices.count,
                    indexType: .uint16,
                    indexBuffer: iBuf,
                    indexBufferOffset: 0,
                    instanceCount: count
                )
            }

            if isolateLayer {
                drawSegments(start: activeRange.start, count: visibleActiveSegs, dim: 0.0)
            } else {
                // Dim layers below the active layer while scrubbing nozzle moves so the active path pops.
                drawSegments(start: 0, count: activeRange.start, dim: scrubbing ? 1.0 : 0.0)
                drawSegments(start: activeRange.start, count: visibleActiveSegs, dim: 0.0)
            }

            // 4. Solid 3D gold nozzle cone at the active extrusion tip when scrubbing
            if let mBuf = nozzleMarkerBuffer, nozzleMarkerVertCount > 0 {
                enc.setRenderPipelineState(ribbonPipe)
                var ruNozzle = RibbonUniforms(viewProj: vp, cameraPos: camPos4, dimFactor: 0.0)
                enc.setVertexBuffer(mBuf, offset: 0, index: 0)
                enc.setVertexBytes(&ruNozzle, length: MemoryLayout<RibbonUniforms>.size, index: 1)
                enc.setFragmentBytes(&ruNozzle, length: MemoryLayout<RibbonUniforms>.size, index: 0)
                enc.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: nozzleMarkerVertCount)
            }

            // 5. Optional active-layer travel moves overlay
            if showTravel, let tBuf = travelBuffer, travelVertexCount > 0 {
                var lu = LineUniforms(viewProj: vp)
                enc.setRenderPipelineState(linePipe)
                enc.setVertexBuffer(tBuf, offset: 0, index: 0)
                enc.setVertexBytes(&lu, length: MemoryLayout<LineUniforms>.size, index: 1)
                enc.drawPrimitives(type: .line, vertexStart: 0, vertexCount: travelVertexCount)
            }
        }

        if plateFromBelow { drawPlate(alpha: 0.5) }

        enc.endEncoding()
        cmd.present(drawable)
        cmd.commit()
    }
}

// MARK: - Software-Projected 3D Fallback (used only if Metal device/compiler is unavailable)

private struct SoftwareModelViewport: View {
    let mesh: MeshData
    let volume: PrintVolume
    let poses: [ModelTransform]?
    let skipped: Set<Int>
    let selectedPart: Int
    let plateColorHex: String
    let modelColorHex: String
    var extruderColors: [String] = []
    let darkBackground: Bool
    var revealFraction: Float? = nil

    @State private var camera = OrbitCamera3D()
    @State private var lastDrag: CGSize = .zero
    @State private var lastMag: CGFloat = 1.0

    var body: some View {
        Canvas { ctx, size in
            guard size.width > 2, size.height > 2 else { return }
            let aspect = Float(size.width / size.height)
            let vp = camera.viewProjectionMatrix(aspect: aspect)
            let w = Float(size.width)
            let h = Float(size.height)

            func project(_ p: SIMD3<Float>) -> (CGPoint, Float)? {
                let clip = vp * SIMD4<Float>(p.x, p.y, p.z, 1)
                guard clip.w > 0.05 else { return nil }
                let inv = 1.0 / clip.w
                let sx = (clip.x * inv * 0.5 + 0.5) * w
                let sy = (0.5 - clip.y * inv * 0.5) * h
                return (CGPoint(x: CGFloat(sx), y: CGFloat(sy)), clip.z * inv)
            }

            // Build plate quad
            let pColor = ViewportColors.rgb(hex: plateColorHex, fallback: SIMD3<Float>(0.20, 0.22, 0.26))
            let corners = [
                SIMD3<Float>(0, 0, 0),
                SIMD3<Float>(volume.width, 0, 0),
                SIMD3<Float>(volume.width, volume.depth, 0),
                SIMD3<Float>(0, volume.depth, 0),
            ]
            let projCorners = corners.compactMap { project($0)?.0 }
            if projCorners.count == 4 {
                var path = Path()
                path.move(to: projCorners[0])
                for pt in projCorners.dropFirst() { path.addLine(to: pt) }
                path.closeSubpath()
                ctx.fill(path, with: .color(Color(red: Double(pColor.x), green: Double(pColor.y), blue: Double(pColor.z))))
                ctx.stroke(path, with: .color(.white.opacity(0.45)), lineWidth: 1.2)
            }

            // Grid lines (every 32 mm for clean software rendering)
            var gridPath = Path()
            let step: Float = 32
            var gx: Float = step
            while gx < volume.width - 1 {
                if let a = project(SIMD3<Float>(gx, 0, 0))?.0, let b = project(SIMD3<Float>(gx, volume.depth, 0))?.0 {
                    gridPath.move(to: a); gridPath.addLine(to: b)
                }
                gx += step
            }
            var gy: Float = step
            while gy < volume.depth - 1 {
                if let a = project(SIMD3<Float>(0, gy, 0))?.0, let b = project(SIMD3<Float>(volume.width, gy, 0))?.0 {
                    gridPath.move(to: a); gridPath.addLine(to: b)
                }
                gy += step
            }
            ctx.stroke(gridPath, with: .color(.white.opacity(0.16)), lineWidth: 0.75)

            // Shaded triangles (painter's sort, stride-capped to 6,000 tris for instant frame rate)
            let baseColor = ViewportColors.rgb(hex: modelColorHex, fallback: SIMD3<Float>(0.85, 0.31, 0.24))
            let extPalette = extruderColors.map { ViewportColors.rgb(hex: $0, fallback: baseColor) }
            let triExt = mesh.triExtruders
            let keyDir = simd_normalize(SIMD3<Float>(0.55, 0.20, 0.85))
            let fillDir = simd_normalize(SIMD3<Float>(-0.45, -0.55, 0.40))
            let parts = mesh.partsForRendering
            let plateCenter = SIMD2<Float>(volume.width * 0.5, volume.depth * 0.5)

            struct ProjectedTri {
                let p0: CGPoint; let p1: CGPoint; let p2: CGPoint
                let depth: Float
                let color: Color
            }
            let totalTris = mesh.indices.count / 3
            let strideStep = max(1, totalTris / 5500)
            var tris: [ProjectedTri] = []
            tris.reserveCapacity(min(totalTris, 6000))

            for (pIdx, part) in parts.enumerated() {
                let pose = (poses != nil && pIdx < poses!.count) ? poses![pIdx] : ModelTransform()
                let isSkipped = skipped.contains(pIdx)
                let mat = OrbitCamera3D.modelMatrix(
                    for: pose,
                    boundsMin: SIMD3<Float>(part.minX, part.minY, part.minZ),
                    boundsMax: SIMD3<Float>(part.maxX, part.maxY, part.maxZ),
                    plateCenter: plateCenter
                )
                let triCount = part.indexCount / 3
                var t = 0
                while t < triCount {
                    let baseIdx = part.indexOffset + t * 3
                    t += strideStep
                    guard baseIdx + 2 < mesh.indices.count else { break }
                    let i0 = mesh.indices[baseIdx] * 3
                    let i1 = mesh.indices[baseIdx + 1] * 3
                    let i2 = mesh.indices[baseIdx + 2] * 3
                    guard i0 + 2 < mesh.positions.count, i1 + 2 < mesh.positions.count, i2 + 2 < mesh.positions.count else { continue }
                    let v0 = (mat * SIMD4<Float>(mesh.positions[i0], mesh.positions[i0 + 1], mesh.positions[i0 + 2], 1))
                    let v1 = (mat * SIMD4<Float>(mesh.positions[i1], mesh.positions[i1 + 1], mesh.positions[i1 + 2], 1))
                    let v2 = (mat * SIMD4<Float>(mesh.positions[i2], mesh.positions[i2 + 1], mesh.positions[i2 + 2], 1))
                    let w0 = SIMD3<Float>(v0.x, v0.y, v0.z)
                    let w1 = SIMD3<Float>(v1.x, v1.y, v1.z)
                    let w2 = SIMD3<Float>(v2.x, v2.y, v2.z)
                    guard let s0 = project(w0), let s1 = project(w1), let s2 = project(w2) else { continue }

                    var n = simd_cross(w1 - w0, w2 - w0)
                    let len = simd_length(n)
                    n = len > 1e-6 ? n / len : SIMD3<Float>(0, 0, 1)
                    if simd_dot(n, camera.eyePosition - w0) < 0 { n = -n }
                    let key = max(simd_dot(n, keyDir), 0)
                    let fill = max(simd_dot(n, fillDir), 0)
                    let hemi = 0.38 + 0.20 * (0.5 * n.z + 0.5)
                    let triColor: SIMD3<Float> = {
                        if !extPalette.isEmpty, let triExt {
                            let triIdx = baseIdx / 3
                            if triIdx < triExt.count {
                                let filament = max(triExt[triIdx] - 1, 0)
                                return extPalette[min(filament, extPalette.count - 1)]
                            }
                        }
                        return baseColor
                    }()
                    let lit = simd_min(triColor * (hemi + key * 0.62 + fill * 0.25), SIMD3<Float>(repeating: 1))
                    let col = isSkipped
                        ? Color.gray.opacity(0.32)
                        : Color(red: Double(lit.x), green: Double(lit.y), blue: Double(lit.z))
                    tris.append(ProjectedTri(p0: s0.0, p1: s1.0, p2: s2.0, depth: (s0.1 + s1.1 + s2.1) / 3, color: col))
                }
            }

            tris.sort { $0.depth > $1.depth }
            for tri in tris {
                var path = Path()
                path.move(to: tri.p0)
                path.addLine(to: tri.p1)
                path.addLine(to: tri.p2)
                path.closeSubpath()
                ctx.fill(path, with: .color(tri.color))
            }
        }
        .background(ViewportColors.backgroundColor(darkBackground: darkBackground))
        .onAppear { frameMesh() }
        .onChange(of: mesh.positions.count) { _, _ in frameMesh() }
        .gesture(
            DragGesture()
                .onChanged { val in
                    let dx = Float(val.translation.width - lastDrag.width)
                    let dy = Float(val.translation.height - lastDrag.height)
                    lastDrag = val.translation
                    camera.orbit(deltaX: dx, deltaY: dy)
                }
                .onEnded { _ in lastDrag = .zero }
        )
        .simultaneousGesture(
            MagnificationGesture()
                .onChanged { scale in
                    let delta = Float(scale / max(lastMag, 0.01))
                    lastMag = scale
                    camera.zoom(scale: delta)
                }
                .onEnded { _ in lastMag = 1.0 }
        )
    }

    private func frameMesh() {
        let plateCenter = SIMD3<Float>(volume.width * 0.5, volume.depth * 0.5, (mesh.maxZ - mesh.minZ) * 0.5)
        camera.frame(center: plateCenter, radius: max(mesh.maxRadius * 1.15, min(volume.width, volume.depth) * 0.22))
    }
}

private struct SoftwareGcodeViewport: View {
    let toolpath: GcodeToolpath
    let volume: PrintVolume
    let maxLayer: Int
    var colorMode: GcodeColorMode = .filament
    var hiddenParts: Set<GcodePart> = []
    var showTravel: Bool = false
    var isolateLayer: Bool = false
    var pathProgress: Float = 1.0
    let plateColorHex: String
    let darkBackground: Bool

    @State private var camera = OrbitCamera3D()
    @State private var lastDrag: CGSize = .zero
    @State private var lastMag: CGFloat = 1.0

    var body: some View {
        Canvas { ctx, size in
            guard size.width > 2, size.height > 2 else { return }
            let aspect = Float(size.width / size.height)
            let vp = camera.viewProjectionMatrix(aspect: aspect)
            let w = Float(size.width)
            let h = Float(size.height)

            func project(_ p: SIMD3<Float>) -> CGPoint? {
                let clip = vp * SIMD4<Float>(p.x, p.y, p.z, 1)
                guard clip.w > 0.05 else { return nil }
                let inv = 1.0 / clip.w
                return CGPoint(
                    x: CGFloat((clip.x * inv * 0.5 + 0.5) * w),
                    y: CGFloat((0.5 - clip.y * inv * 0.5) * h)
                )
            }

            // Build plate
            let pColor = ViewportColors.rgb(hex: plateColorHex, fallback: SIMD3<Float>(0.20, 0.22, 0.26))
            let corners = [
                SIMD3<Float>(0, 0, 0),
                SIMD3<Float>(volume.width, 0, 0),
                SIMD3<Float>(volume.width, volume.depth, 0),
                SIMD3<Float>(0, volume.depth, 0),
            ].compactMap(project)
            if corners.count == 4 {
                var plate = Path()
                plate.move(to: corners[0])
                for pt in corners.dropFirst() { plate.addLine(to: pt) }
                plate.closeSubpath()
                ctx.fill(plate, with: .color(Color(red: Double(pColor.x), green: Double(pColor.y), blue: Double(pColor.z))))
                ctx.stroke(plate, with: .color(.white.opacity(0.4)), lineWidth: 1.2)
            }

            guard !toolpath.layers.isEmpty else { return }
            let clamped = min(max(maxLayer, 1), toolpath.layers.count)
            let startIdx = isolateLayer ? (clamped - 1) : 0
            let visibleSlice = toolpath.layers[startIdx..<clamped]
            let totalSegs = visibleSlice.reduce(0) { $0 + $1.segments.count }
            let step = max(1, totalSegs / 14_000)

            var byPart: [GcodePart: Path] = [:]
            var topLayerPath = Path()

            for (offset, layer) in visibleSlice.enumerated() {
                let isTop = (startIdx + offset == clamped - 1)
                let limit = isTop && pathProgress < 0.999
                    ? Int((Float(layer.segments.count) * pathProgress).rounded(.down))
                    : layer.segments.count
                var s = 0
                while s < limit {
                    let seg = layer.segments[s]
                    s += isTop ? 1 : step
                    if hiddenParts.contains(seg.part) { continue }
                    guard let a = project(SIMD3<Float>(seg.x0, seg.y0, seg.z0)),
                          let b = project(SIMD3<Float>(seg.x1, seg.y1, seg.z1))
                    else { continue }
                    if isTop {
                        topLayerPath.move(to: a); topLayerPath.addLine(to: b)
                    } else {
                        byPart[seg.part, default: Path()].move(to: a)
                        byPart[seg.part, default: Path()].addLine(to: b)
                    }
                }
            }

            for part in GcodePart.allCases {
                guard let path = byPart[part], !path.isEmpty else { continue }
                let c = ViewportColors.lineTypeColor(part)
                ctx.stroke(
                    path,
                    with: .color(Color(red: Double(c.x), green: Double(c.y), blue: Double(c.z), opacity: Double(c.w))),
                    lineWidth: part == .outerWall ? 1.4 : 1.0
                )
            }
            if !topLayerPath.isEmpty {
                ctx.stroke(topLayerPath, with: .color(Color.LanternGold), lineWidth: 2.0)
            }
            if showTravel {
                var travelPath = Path()
                for t in toolpath.layers[clamped - 1].travelSegments {
                    if let a = project(SIMD3<Float>(t.x0, t.y0, t.z0)),
                       let b = project(SIMD3<Float>(t.x1, t.y1, t.z1)) {
                        travelPath.move(to: a); travelPath.addLine(to: b)
                    }
                }
                if !travelPath.isEmpty {
                    ctx.stroke(travelPath, with: .color(Color.BrandCyan.opacity(0.65)), lineWidth: 1.0)
                }
            }
        }
        .background(ViewportColors.backgroundColor(darkBackground: darkBackground))
        .onAppear { framePath() }
        .onChange(of: toolpath.layers.count) { _, _ in framePath() }
        .gesture(
            DragGesture()
                .onChanged { val in
                    let dx = Float(val.translation.width - lastDrag.width)
                    let dy = Float(val.translation.height - lastDrag.height)
                    lastDrag = val.translation
                    camera.orbit(deltaX: dx, deltaY: dy)
                }
                .onEnded { _ in lastDrag = .zero }
        )
        .simultaneousGesture(
            MagnificationGesture()
                .onChanged { scale in
                    let delta = Float(scale / max(lastMag, 0.01))
                    lastMag = scale
                    camera.zoom(scale: delta)
                }
                .onEnded { _ in lastMag = 1.0 }
        )
    }

    private func framePath() {
        camera.frame(
            center: SIMD3<Float>(toolpath.centerX, toolpath.centerY, toolpath.centerZ),
            radius: max(toolpath.maxRadius * 1.15, 22)
        )
    }
}
