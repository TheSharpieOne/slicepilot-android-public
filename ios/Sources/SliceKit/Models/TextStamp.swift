//
//  TextStamp.swift
//
//  Port of Android `model/TextStamp.kt`: the text engraving / embossing stamp, the bundled fonts,
//  the surface-fit report decoded from the native preview build, and the fit advice the Text panel
//  and the slice gate show. Pure Foundation so the maths is testable off-device.
//

import Foundation

/// `TextStampMode` - carve the letters into the surface or raise them out of it.
public enum TextStampMode: String, CaseIterable, Hashable, Sendable {
    case engrave
    case emboss

    public var label: String {
        switch self {
        case .engrave: String(localized: "Engrave")
        case .emboss: String(localized: "Emboss")
        }
    }
}

/// `TextFont` - one of the four bundled DejaVu faces (`Resources/fonts`, the same files Android
/// ships in `assets/fonts`).
public struct TextFont: Hashable, Sendable, Identifiable {
    public let id: String
    public let label: String
    public let assetFile: String

    public static let defaultId = "sans_bold"

    public static let bundled: [TextFont] = [
        TextFont(id: "sans_bold", label: "Sans Bold", assetFile: "DejaVuSans-Bold.ttf"),
        TextFont(id: "sans", label: "Sans", assetFile: "DejaVuSans.ttf"),
        TextFont(id: "serif_bold", label: "Serif", assetFile: "DejaVuSerif-Bold.ttf"),
        TextFont(id: "mono_bold", label: "Mono", assetFile: "DejaVuSansMono-Bold.ttf"),
    ]

    public static func byId(_ id: String) -> TextFont {
        bundled.first { $0.id == id } ?? bundled[0]
    }
}

/// One text engraving or embossing stamp anchored to a model (or one part of a multi-part 3MF) in
/// centered object coordinates (relative to the target mesh's raw bounding-box center).
///
/// Storing the placement basis `(right, up, normal)` in centered object space means the text stays
/// undistorted when it was placed on an already scaled or mirrored model, and rides with the model
/// when it is rotated, mirrored, moved or resized afterwards - in the preview and in the G-code.
public struct TextStamp: Hashable, Sendable, Identifiable {
    public var id: Int64
    public var partIndex: Int = -1
    public var text: String = "SlicePilot"
    public var fontId: String = TextFont.defaultId
    public var sizeMm: Float = 10
    public var depthMm: Float = 1.0
    public var mode: TextStampMode = .engrave
    public var extruder: Int = 0
    public var originX: Float = 0
    public var originY: Float = 0
    public var originZ: Float = 0
    public var rightX: Float = 1
    public var rightY: Float = 0
    public var rightZ: Float = 0
    public var upX: Float = 0
    public var upY: Float = 1
    public var upZ: Float = 0
    public var normalX: Float = 0
    public var normalY: Float = 0
    public var normalZ: Float = 1
    public var rotationDeg: Float = 0
    public var shiftU: Float = 0
    public var shiftV: Float = 0

    public static let minSizeMm: Float = 3
    public static let maxSizeMm: Float = 60
    public static let minDepthMm: Float = 0.4
    public static let maxDepthMm: Float = 5.0

    public init(id: Int64) {
        self.id = id
    }

    public var isEngrave: Bool { mode == .engrave }

    /// Column-major 4x4 transform mapping text-local mm coordinates into centered object space
    /// (before the object's pose linear transform is applied).
    public func localCenteredMatrix() -> [Float] {
        let rad = Double(rotationDeg) * Double.pi / 180.0
        let c = Float(cos(rad))
        let s = Float(sin(rad))

        let ux = c * rightX + s * upX
        let uy = c * rightY + s * upY
        let uz = c * rightZ + s * upZ

        let vx = -s * rightX + c * upX
        let vy = -s * rightY + c * upY
        let vz = -s * rightZ + c * upZ

        let px = originX + shiftU * rightX + shiftV * upX
        let py = originY + shiftU * rightY + shiftV * upY
        let pz = originZ + shiftU * rightZ + shiftV * upZ

        return [
            ux, uy, uz, 0,
            vx, vy, vz, 0,
            normalX, normalY, normalZ, 0,
            px, py, pz, 1,
        ]
    }

    /// Right-handed orthonormal basis `(right, up, normal)` in world space for a surface with
    /// outward normal `(nx, ny, nz)` (matching `Slic3r::Emboss::suggest_up`): top/bottom faces read
    /// left-to-right from the front of the bed (+Y up), side walls stand upright (+Z up).
    public static func worldBasisFromNormal(
        _ nx: Float,
        _ ny: Float,
        _ nz: Float
    ) -> (right: [Float], up: [Float], normal: [Float]) {
        let nLen = max((nx * nx + ny * ny + nz * nz).squareRoot(), 1e-6)
        let ux = nx / nLen
        let uy = ny / nLen
        let uz = nz / nLen

        let refX: Float = 0
        let refY: Float = abs(uz) > 0.9 ? 1 : 0
        let refZ: Float = abs(uz) > 0.9 ? 0 : 1

        // up = normalize(ref - (ref·n)n)
        let dot = refX * ux + refY * uy + refZ * uz
        var upX = refX - dot * ux
        var upY = refY - dot * uy
        var upZ = refZ - dot * uz
        let upLen = max((upX * upX + upY * upY + upZ * upZ).squareRoot(), 1e-6)
        upX /= upLen
        upY /= upLen
        upZ /= upLen

        // right = up x normal, so right x up = normal (right-handed).
        var rx = upY * uz - upZ * uy
        var ry = upZ * ux - upX * uz
        var rz = upX * uy - upY * ux
        let rLen = max((rx * rx + ry * ry + rz * rz).squareRoot(), 1e-6)
        rx /= rLen
        ry /= rLen
        rz /= rLen

        // Recompute up = normal x right for strict orthogonality.
        let fx = uy * rz - uz * ry
        let fy = uz * rx - ux * rz
        let fz = ux * ry - uy * rx

        return ([rx, ry, rz], [fx, fy, fz], [ux, uy, uz])
    }
}

/// How well a stamp fits the surface it sits on, measured natively by the same rays that wrap the
/// text onto the model (`TextFitReport` in `text_emboss.h`). Lengths are in mm.
public struct TextFit: Hashable, Sendable {
    /// The surface under the text is curved and the text was wrapped onto it.
    public var wrapped: Bool = false
    /// Share (0..1) of the text with no surface under it: it hangs past the edge of the face.
    public var offEdgeFraction: Float = 0
    /// Largest gap between the surface and the flat plane the text was placed on.
    public var maxSagMm: Float = 0
    /// Steepest surface under the text, in degrees away from the text plane (0 = flat).
    public var steepestDeg: Float = 0
    /// Thinnest wall under the text along its normal, or nil when it could not be measured.
    public var minWallMm: Float? = nil

    public init(
        wrapped: Bool = false,
        offEdgeFraction: Float = 0,
        maxSagMm: Float = 0,
        steepestDeg: Float = 0,
        minWallMm: Float? = nil
    ) {
        self.wrapped = wrapped
        self.offEdgeFraction = offEdgeFraction
        self.maxSagMm = maxSagMm
        self.steepestDeg = steepestDeg
        self.minWallMm = minWallMm
    }

    /// Decode the 6-float array from the native preview build (`TextFitReport::to_array`).
    public static func fromNative(_ a: [Float]?) -> TextFit? {
        guard let a, a.count >= 6 else { return nil }
        let samples = a[1]
        let minNz = min(max(a[4], -1), 1)
        return TextFit(
            wrapped: a[0] > 0.5,
            offEdgeFraction: samples > 0 ? min(max(a[2] / samples, 0), 1) : 0,
            maxSagMm: a[3],
            steepestDeg: Float(acos(Double(minNz)) * 180.0 / Double.pi),
            minWallMm: a[5] >= 0 ? a[5] : nil
        )
    }
}

/// One fit problem for the panel; `blocking` ones will visibly ruin the print.
public struct TextFitWarning: Hashable, Sendable {
    public let message: String
    public let blocking: Bool

    public init(message: String, blocking: Bool) {
        self.message = message
        self.blocking = blocking
    }
}

/// `TextFitAdvice` - what to tell the user about a stamp where it sits now.
public enum TextFitAdvice {
    /// Text hanging past the edge beyond this share of samples is worth telling the user about.
    public static let offEdgeTolerance: Float = 0.03
    /// Past this angle the wrapped letters visibly stretch at the ends.
    public static let maxWrapDeg: Float = 60
    /// Engravings should leave at least this much wall behind them.
    public static let minWallBehindMm: Float = 0.4
    /// Raised text on a face whose normal points this far down prints its letter faces as overhangs.
    public static let overhangNormalZ: Float = -0.7
    /// Normal pointing this far down means the face sits on (or right above) the plate.
    public static let onPlateNormalZ: Float = -0.95

    /// Problems with `stamp` where it sits now. `fit` comes from the wrapped preview mesh;
    /// `worldNormalZ` is the stamp's outward normal after the model's current pose (z = up), or nil.
    public static func warnings(stamp: TextStamp, fit: TextFit?, worldNormalZ: Float?) -> [TextFitWarning] {
        if stamp.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return [] }
        var out: [TextFitWarning] = []
        if let fit {
            if fit.offEdgeFraction > offEdgeTolerance {
                let pct = max(roundToIntSafe(fit.offEdgeFraction * 100), 1)
                out.append(TextFitWarning(
                    message: String(localized: "About \(pct)% of the text hangs past the edge of this face. Move it or make it smaller."),
                    blocking: fit.offEdgeFraction > 0.15
                ))
            }
            if fit.steepestDeg > maxWrapDeg {
                out.append(TextFitWarning(
                    message: String(localized: "The surface curves away too steeply under the text, so the ends will stretch. Make it smaller or turn it to run along the curve."),
                    blocking: false
                ))
            }
            if stamp.isEngrave, let wall = fit.minWallMm {
                let left = wall - stamp.depthMm
                if left <= 0 {
                    out.append(TextFitWarning(
                        message: String(localized: "The wall here is only \(fmt(wall)) mm thick: a \(fmt(stamp.depthMm)) mm engraving cuts right through it. Reduce the depth."),
                        blocking: true
                    ))
                } else if left < minWallBehindMm {
                    out.append(TextFitWarning(
                        message: String(localized: "Only \(fmt(left)) mm of wall is left behind the engraving (wall \(fmt(wall)) mm). Reduce the depth to keep it solid."),
                        blocking: false
                    ))
                }
            }
        }
        if !stamp.isEngrave, let worldNormalZ {
            if worldNormalZ < onPlateNormalZ {
                out.append(TextFitWarning(
                    message: String(localized: "This face points at the plate, so the model would stand on the raised letters. Engrave instead, or turn the model."),
                    blocking: true
                ))
            } else if worldNormalZ < overhangNormalZ {
                out.append(TextFitWarning(
                    message: String(localized: "Raised text on a face pointing down prints as overhangs. Turn on supports or engrave instead."),
                    blocking: false
                ))
            }
        }
        return out
    }

    /// World-space Z of the direction `stamp` points out of the surface, given the row-major 3x3
    /// pose linear transform of its object (`ModelTransform.matrix3()`). The stored normal is the
    /// text's Z axis in centered object space (built as `invLin * n` when placed), so the pose maps
    /// it forward to the direction the letters stick out in now.
    public static func worldNormalZ(stamp: TextStamp, poseLinearRowMajor m: [Float]) -> Float? {
        guard m.count >= 9 else { return nil }
        let nx = stamp.normalX
        let ny = stamp.normalY
        let nz = stamp.normalZ
        let wx = m[0] * nx + m[1] * ny + m[2] * nz
        let wy = m[3] * nx + m[4] * ny + m[5] * nz
        let wz = m[6] * nx + m[7] * ny + m[8] * nz
        let len = (wx * wx + wy * wy + wz * wz).squareRoot()
        guard len.isFinite, len >= 1e-6 else { return nil }
        return wz / len
    }

    private static func fmt(_ v: Float) -> String {
        String(format: "%.1f", locale: Locale(identifier: "en_US_POSIX"), Double(v))
    }

    private static func roundToIntSafe(_ v: Float) -> Int {
        // Kotlin `round` is half-to-even.
        v.isFinite ? Int(v.rounded(.toNearestOrEven)) : 0
    }
}
