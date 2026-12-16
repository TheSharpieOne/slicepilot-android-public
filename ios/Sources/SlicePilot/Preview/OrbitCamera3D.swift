//
//  OrbitCamera3D.swift
//
//  Phase 6 port of `OrbitCamera.kt` + `Mat4.kt` + `ModelTransform.worldMatrix` using Apple `simd`.
//

import Foundation
import simd
import SliceKit

struct OrbitCamera3D {
    var target: SIMD3<Float> = SIMD3<Float>(128, 128, 15)
    var distance: Float = 260
    var azimuth: Float = -0.68      // radians around Z (front-right 3/4 view)
    var elevation: Float = 0.50     // radians above XY bed plane (negative = below it)
    var minDistance: Float = 12
    var maxDistance: Float = 1200

    mutating func frame(center: SIMD3<Float>, radius: Float, aspect: Float = 1.0) {
        target = center
        let r = max(radius, 10)
        let fovV: Float = .pi / 4.2
        let safeAspect = max(aspect, 0.35)
        let fovH = 2.0 * atan(tan(fovV * 0.5) * safeAspect)
        let fovFit = min(fovV, fovH)
        let fitDist = (r / max(sin(fovFit * 0.5), 0.1)) * 1.22
        distance = min(maxDistance, max(minDistance, fitDist))
        azimuth = -0.68
        elevation = 0.48
    }

    /// Android `OrbitCamera.PHI_MIN/PHI_MAX` (0.08 rad off either pole), as an elevation: the
    /// camera can swing under the plate to look at a model's underside, stopping just short of
    /// straight up/down where the `lookAt` up vector would degenerate.
    static let maxElevation: Float = .pi / 2 - 0.08

    mutating func orbit(deltaX: Float, deltaY: Float) {
        azimuth -= deltaX * 0.009
        elevation = min(Self.maxElevation, max(-Self.maxElevation, elevation + deltaY * 0.009))
    }

    mutating func zoom(scale: Float) {
        guard scale > 0.01 else { return }
        distance = min(maxDistance, max(minDistance, distance / scale))
    }

    mutating func pan(deltaX: Float, deltaY: Float) {
        let factor = distance * 0.0014
        let right = SIMD3<Float>(-sin(azimuth), cos(azimuth), 0)
        // Screen-up's horizontal part points away from the camera above the plate and towards it
        // below, so the drag would invert under the plate without the flip (Android `plateDelta`).
        let below: Float = elevation < 0 ? -1 : 1
        let forward = SIMD3<Float>(-cos(azimuth), -sin(azimuth), 0) * below
        target += right * (-deltaX * factor) + forward * (deltaY * factor)
    }

    var eyePosition: SIMD3<Float> {
        let ce = cos(elevation)
        let se = sin(elevation)
        return target + SIMD3<Float>(
            distance * ce * cos(azimuth),
            distance * ce * sin(azimuth),
            distance * se
        )
    }

    func viewMatrix() -> simd_float4x4 {
        Self.lookAt(eye: eyePosition, center: target, up: SIMD3<Float>(0, 0, 1))
    }

    func projectionMatrix(aspect: Float, fovYRadians: Float = .pi / 4.2) -> simd_float4x4 {
        let safeAspect = max(aspect, 0.1)
        let near = max(0.15, distance * 0.008)
        let far = max(1600, distance * 8)
        return Self.perspectiveMetal(fovY: fovYRadians, aspect: safeAspect, near: near, far: far)
    }

    func viewProjectionMatrix(aspect: Float) -> simd_float4x4 {
        projectionMatrix(aspect: aspect) * viewMatrix()
    }

    // MARK: - Matrix builders (right-handed, Metal Z in [0, 1])

    static func lookAt(eye: SIMD3<Float>, center: SIMD3<Float>, up: SIMD3<Float>) -> simd_float4x4 {
        let f = simd_normalize(center - eye)
        let s = simd_normalize(simd_cross(f, up))
        let u = simd_cross(s, f)
        return simd_float4x4(
            SIMD4<Float>(s.x, u.x, -f.x, 0),
            SIMD4<Float>(s.y, u.y, -f.y, 0),
            SIMD4<Float>(s.z, u.z, -f.z, 0),
            SIMD4<Float>(-simd_dot(s, eye), -simd_dot(u, eye), simd_dot(f, eye), 1)
        )
    }

    static func perspectiveMetal(fovY: Float, aspect: Float, near: Float, far: Float) -> simd_float4x4 {
        let ys = 1.0 / tan(fovY * 0.5)
        let xs = ys / aspect
        let zs = far / (near - far)
        return simd_float4x4(
            SIMD4<Float>(xs, 0, 0, 0),
            SIMD4<Float>(0, ys, 0, 0),
            SIMD4<Float>(0, 0, zs, -1),
            SIMD4<Float>(0, 0, near * zs, 0)
        )
    }

    /// Builds the 4x4 world matrix placing a mesh/part onto the build plate (centered on the bed
    /// + user pose offset, bottom resting flush at `z = 0`).
    static func modelMatrix(
        for pose: ModelTransform,
        boundsMin: SIMD3<Float>,
        boundsMax: SIMD3<Float>,
        plateCenter: SIMD2<Float>
    ) -> simd_float4x4 {
        let m3 = pose.matrix3() // row-major 3x3
        let c = (boundsMin + boundsMax) * 0.5
        let h = (boundsMax - boundsMin) * 0.5
        let ext = pose.extents(h.x, h.y, h.z)
        let halfZ = ext[2]

        // Columns of the 3x3 rotation+mirror matrix
        let col0 = SIMD4<Float>(m3[0], m3[3], m3[6], 0)
        let col1 = SIMD4<Float>(m3[1], m3[4], m3[7], 0)
        let col2 = SIMD4<Float>(m3[2], m3[5], m3[8], 0)
        let rot = simd_float4x4(col0, col1, col2, SIMD4<Float>(0, 0, 0, 1))

        let toOrigin = translation(SIMD3<Float>(-c.x, -c.y, -c.z))
        let toPlate = translation(SIMD3<Float>(
            plateCenter.x + pose.offsetX,
            plateCenter.y + pose.offsetY,
            halfZ
        ))
        return toPlate * rot * toOrigin
    }

    /// `partMatrix` with the piece grown about its own centre so it sticks out by the outline rim
    /// on every side, measured on the plate (per axis, so flat or long pieces get an even rim).
    /// Drawn outside a stencil of the piece itself it leaves a gold outline (Android
    /// `PreviewGeometry.outlineMatrix`). The growth is divided by the scale `partMatrix` gives each
    /// axis; growing by the authored size alone let the pose's scale blow the rim up into a gold
    /// shell around the whole piece.
    static func outlineMatrix(_ partMatrix: simd_float4x4, part: MeshPart, thicknessMm: Float) -> simd_float4x4 {
        let c = SIMD3<Float>((part.minX + part.maxX) * 0.5, (part.minY + part.maxY) * 0.5, (part.minZ + part.maxZ) * 0.5)
        let h = SIMD3<Float>(part.maxX - part.minX, part.maxY - part.minY, part.maxZ - part.minZ) * 0.5
        let axisScale = SIMD3<Float>(
            simd_length(SIMD3<Float>(partMatrix.columns.0.x, partMatrix.columns.0.y, partMatrix.columns.0.z)),
            simd_length(SIMD3<Float>(partMatrix.columns.1.x, partMatrix.columns.1.y, partMatrix.columns.1.z)),
            simd_length(SIMD3<Float>(partMatrix.columns.2.x, partMatrix.columns.2.y, partMatrix.columns.2.z))
        )
        let posed = h * axisScale
        // Android `outlineRimMm`: at most a quarter of the smallest posed half-size, never below 0.4 mm.
        let rim = min(thicknessMm, max(0.4, min(posed.x, min(posed.y, posed.z)) * 0.25))
        let s = SIMD3<Float>(1, 1, 1) + SIMD3<Float>(repeating: rim) / simd_max(posed, SIMD3<Float>(repeating: 0.05))
        let scale = simd_float4x4(diagonal: SIMD4<Float>(s.x, s.y, s.z, 1))
        return partMatrix * translation(c) * scale * translation(-c)
    }

    static func translation(_ t: SIMD3<Float>) -> simd_float4x4 {
        simd_float4x4(
            SIMD4<Float>(1, 0, 0, 0),
            SIMD4<Float>(0, 1, 0, 0),
            SIMD4<Float>(0, 0, 1, 0),
            SIMD4<Float>(t.x, t.y, t.z, 1)
        )
    }
}
