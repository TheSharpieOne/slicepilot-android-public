// swift-tools-version: 6.0
import Foundation
import PackageDescription

// SlicePilot iOS — built with `xtool` on Linux or Xcode (`ios/project.yml`) on macOS.
//
//   SlicePilot (SwiftUI app, @main)
//     └── SliceKit (Swift app logic: engine handle, models, cloud, repos, telemetry + bundled profiles/)
//           └── SliceCore (C++ boundary linked against ios/core/build/libslice_core_ios.a)
//
// See ios/README.md for both xtool (Linux) and Xcode / GitHub Actions (macOS) builds.

let packageRoot = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
let coreDir = packageRoot.appendingPathComponent("core")
let buildDir = coreDir.appendingPathComponent("build")
let prefixLibDir = coreDir.appendingPathComponent("prefix/ios-arm64/lib")

func archivePaths() -> [String] {
    let fm = FileManager.default
    var flags: [String] = []

    // 1. Core slicer static archives (libslic3r + slice_engine + preview_parse + CGAL).
    for name in ["libslice_core_ios.a", "liblibslic3r_cgal.a"] {
        let path = buildDir.appendingPathComponent(name).path
        if fm.fileExists(atPath: path) {
            flags.append(path)
        }
    }

    // 2. Vendored in-tree dependency archives (admesh, clipper, Clipper2, mcut, miniz, ...).
    for subdir in ["deps", "lib"] {
        let root = buildDir.appendingPathComponent(subdir)
        if let enumerator = fm.enumerator(at: root, includingPropertiesForKeys: nil) {
            var found: [String] = []
            for case let url as URL in enumerator where url.pathExtension == "a" {
                found.append(url.path)
            }
            flags.append(contentsOf: found.sorted())
        }
    }

    // 3. Cross-compiled arm64-apple-ios prefix archives (OCCT, Boost, OpenVDB, TBB, qhull, ...).
    //    `libqhullcpp.a` MUST precede `libqhullstatic_r.a` (and deprecated non-reentrant
    //    `libqhullstatic.a` MUST be excluded) so qhull's C++ qh_fprintf override resolves cleanly.
    let qhullCpp = prefixLibDir.appendingPathComponent("libqhullcpp.a").path
    let qhullR = prefixLibDir.appendingPathComponent("libqhullstatic_r.a").path
    if fm.fileExists(atPath: qhullCpp) { flags.append(qhullCpp) }
    if fm.fileExists(atPath: qhullR) { flags.append(qhullR) }

    let excluded = Set([
        "libqhullstatic.a",
        "libqhullcpp.a",
        "libqhullstatic_r.a",
        "libpng16.a",  // identical copy of libpng.a
    ])
    if let items = try? fm.contentsOfDirectory(at: prefixLibDir, includingPropertiesForKeys: nil) {
        let rest = items
            .filter { $0.pathExtension == "a" && !excluded.contains($0.lastPathComponent) }
            .map(\.path)
            .sorted()
        flags.append(contentsOf: rest)
    }

    return flags
}

let sliceCoreLinkerSettings: [LinkerSetting] = [
    .unsafeFlags(archivePaths()),
    .linkedLibrary("z"),
    .linkedLibrary("bz2"),
    .linkedLibrary("iconv"),
    .linkedLibrary("c++"),
]

let package = Package(
    name: "SlicePilot",
    defaultLocalization: "en",
    platforms: [
        .iOS(.v17),
    ],
    products: [
        .library(
            name: "SlicePilot",
            targets: ["SlicePilot"]
        ),
        .library(
            name: "SliceKit",
            targets: ["SliceKit"]
        ),
    ],
    dependencies: [
        .package(url: "https://github.com/firebase/firebase-ios-sdk.git", from: "11.10.0"),
    ],
    targets: [
        // Agora RTC 4.6.4 + RTM 2.3.0 both align on exact aosl 1.3.5 (matches Android fd5c4dc).
        .binaryTarget(
            name: "AgoraRtcKit",
            url: "https://download.agora.io/swiftpm/AgoraRtcEngine_iOS/4.6.4/AgoraRtcKit.xcframework.zip",
            checksum: "9584bb7ce6c1c03ccee6fd0e71ba563d94099dc3dcd5b96acd9be7ec817ce91b"
        ),
        .binaryTarget(
            name: "Agorafdkaac",
            url: "https://download.agora.io/swiftpm/AgoraRtcEngine_iOS/4.6.4/Agorafdkaac.xcframework.zip",
            checksum: "277ea54cc53de70a05ea7e08dd75037ab21936063ee2d32f1b004417d8305f77"
        ),
        .binaryTarget(
            name: "Agoraffmpeg",
            url: "https://download.agora.io/swiftpm/AgoraRtcEngine_iOS/4.6.4/Agoraffmpeg.xcframework.zip",
            checksum: "6dbbccd98e1ebb528df5ebdb7d5b532da194cc833431453debc03d736e238241"
        ),
        .binaryTarget(
            name: "AgoraSoundTouch",
            url: "https://download.agora.io/swiftpm/AgoraRtcEngine_iOS/4.6.4/AgoraSoundTouch.xcframework.zip",
            checksum: "613c26f96ae06bac3c03017b6492b32725a41557d42e89bacd17fb46d3ac0ba4"
        ),
        .binaryTarget(
            name: "video_dec",
            url: "https://download.agora.io/swiftpm/AgoraRtcEngine_iOS/4.6.4/video_dec.xcframework.zip",
            checksum: "eeeca29224eaa54a530cd4c7cd61860529d9b31d4d868f272bd4fda7244f184b"
        ),
        .binaryTarget(
            name: "aosl",
            url: "https://download.agora.io/rtm2/release/aosl.xcframework_1.3.5.zip",
            checksum: "74c15ef78794e3e97fbde705780e97a75f6ed184533f3d79fdf8091c1b62186b"
        ),
        .binaryTarget(
            name: "AgoraRtmKit",
            url: "https://download.agora.io/rtm2/release/AgoraRtmKit.xcframework_2.3.0.zip",
            checksum: "a789d38bf63c97ab9db6c6574fd17de3e820dae44b449ca680624a57fcebb3b3"
        ),
        .target(
            name: "SliceCore",
            path: "Sources/SliceCore",
            publicHeadersPath: "include",
            cxxSettings: [
                .unsafeFlags(["-std=c++17"])
            ],
            linkerSettings: sliceCoreLinkerSettings
        ),
        .target(
            name: "SliceKit",
            dependencies: [
                "SliceCore",
                "AgoraRtcKit",
                "Agorafdkaac",
                "Agoraffmpeg",
                "AgoraSoundTouch",
                "video_dec",
                "aosl",
                "AgoraRtmKit",
                .product(name: "FirebaseAnalyticsCore", package: "firebase-ios-sdk"),
                .product(name: "FirebaseCrashlytics", package: "firebase-ios-sdk"),
                .product(name: "FirebaseRemoteConfig", package: "firebase-ios-sdk"),
            ],
            path: "Sources/SliceKit",
            resources: [
                .copy("Resources/profiles"),
                .copy("Resources/demo"),
                .copy("Resources/config"),
                .copy("Resources/fonts"),
            ],
            swiftSettings: [.interoperabilityMode(.Cxx)]
        ),
        .target(
            name: "SlicePilot",
            dependencies: [
                "SliceKit",
                "AgoraRtcKit",
                "AgoraRtmKit",
            ],
            path: "Sources/SlicePilot",
            resources: [
                .process("Resources"),
            ],
            swiftSettings: [.interoperabilityMode(.Cxx)],
            linkerSettings: [
                .unsafeFlags(["-Xlinker", "-ObjC"]),
            ]
        ),
    ]
)
