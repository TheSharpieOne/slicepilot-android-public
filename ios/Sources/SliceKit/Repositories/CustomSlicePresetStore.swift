//
//  CustomSlicePresetStore.swift
//
//  Port of `android/app/src/main/java/world/yemyat/slicepilot/repo/CustomSlicePresetStore.kt`:
//  persists user-named slicer override presets (support, strength, surfaces, adhesion, speeds)
//  for one-tap reuse in `AdvancedSettingsSheet`.
//

import Foundation

public struct CustomSlicePreset: Codable, Hashable, Identifiable, Sendable {
    public let id: String
    public let name: String
    public let createdAt: Int64

    public let supportEnabled: Bool
    public let supportStyle: String
    public let supportOnPlateOnly: Bool
    public let supportInterfaceOnly: Bool
    public let layerHeight: Float?
    public let wallLoops: Int?
    public let topShellLayers: Int?
    public let bottomShellLayers: Int?
    public let infillDensity: Int?
    public let infillPattern: String?
    public let adhesion: String
    public let brimWidth: Int?
    public let seamPosition: String
    public let ironing: Bool
    public let wallSpeed: Int?
    public let infillSpeed: Int?
    public let travelSpeed: Int?
    public let nozzleTemp: Int?
    public let bedTemp: Int?

    public init(
        id: String = UUID().uuidString,
        name: String,
        createdAt: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        from config: SliceConfig
    ) {
        self.id = id
        self.name = String(name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(CustomSlicePresetStore.maxNameLength))
        self.createdAt = createdAt
        self.supportEnabled = config.supportEnabled
        self.supportStyle = config.supportStyle
        self.supportOnPlateOnly = config.supportOnPlateOnly
        self.supportInterfaceOnly = config.supportInterfaceOnly
        self.layerHeight = config.layerHeight
        self.wallLoops = config.wallLoops
        self.topShellLayers = config.topShellLayers
        self.bottomShellLayers = config.bottomShellLayers
        self.infillDensity = config.infillDensity
        self.infillPattern = config.infillPattern
        self.adhesion = config.adhesion
        self.brimWidth = config.brimWidth
        self.seamPosition = config.seamPosition
        self.ironing = config.ironing
        self.wallSpeed = config.wallSpeed
        self.infillSpeed = config.infillSpeed
        self.travelSpeed = config.travelSpeed
        self.nozzleTemp = config.nozzleTemp
        self.bedTemp = config.bedTemp
    }

    public func matches(_ config: SliceConfig) -> Bool {
        supportEnabled == config.supportEnabled &&
        supportStyle == config.supportStyle &&
        supportOnPlateOnly == config.supportOnPlateOnly &&
        supportInterfaceOnly == config.supportInterfaceOnly &&
        layerHeight == config.layerHeight &&
        wallLoops == config.wallLoops &&
        topShellLayers == config.topShellLayers &&
        bottomShellLayers == config.bottomShellLayers &&
        infillDensity == config.infillDensity &&
        infillPattern == config.infillPattern &&
        adhesion == config.adhesion &&
        brimWidth == config.brimWidth &&
        seamPosition == config.seamPosition &&
        ironing == config.ironing &&
        wallSpeed == config.wallSpeed &&
        infillSpeed == config.infillSpeed &&
        travelSpeed == config.travelSpeed &&
        nozzleTemp == config.nozzleTemp &&
        bedTemp == config.bedTemp
    }

    public func applied(to config: SliceConfig) -> SliceConfig {
        var next = config
        next.supportEnabled = supportEnabled
        next.supportStyle = supportStyle
        next.supportOnPlateOnly = supportOnPlateOnly
        next.supportInterfaceOnly = supportInterfaceOnly
        next.layerHeight = layerHeight
        next.wallLoops = wallLoops
        next.topShellLayers = topShellLayers
        next.bottomShellLayers = bottomShellLayers
        next.infillDensity = infillDensity
        next.infillPattern = infillPattern
        next.adhesion = adhesion
        next.brimWidth = brimWidth
        next.seamPosition = seamPosition
        next.ironing = ironing
        next.wallSpeed = wallSpeed
        next.infillSpeed = infillSpeed
        next.travelSpeed = travelSpeed
        next.nozzleTemp = nozzleTemp
        next.bedTemp = bedTemp
        return next
    }
}

@MainActor
public final class CustomSlicePresetStore: ObservableObject {
    public nonisolated static let maxPresets = 20
    public nonisolated static let maxNameLength = 40
    private static let storageKey = "slicepilot.custom_slice_presets_v1"

    @Published public private(set) var presets: [CustomSlicePreset] = []

    public init() {
        load()
    }

    public func save(name: String, config: SliceConfig) {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        let preset = CustomSlicePreset(name: trimmed, from: config)
        var next = presets.filter { $0.name.caseInsensitiveCompare(preset.name) != .orderedSame }
        next.insert(preset, at: 0)
        if next.count > Self.maxPresets {
            next = Array(next.prefix(Self.maxPresets))
        }
        presets = next
        persist()
    }

    public func delete(_ id: String) {
        presets.removeAll { $0.id == id }
        persist()
    }

    private func load() {
        guard let data = UserDefaults.standard.data(forKey: Self.storageKey),
              let decoded = try? JSONDecoder().decode([CustomSlicePreset].self, from: data)
        else {
            presets = []
            return
        }
        presets = Array(decoded.prefix(Self.maxPresets))
    }

    private func persist() {
        guard let data = try? JSONEncoder().encode(presets) else { return }
        UserDefaults.standard.set(data, forKey: Self.storageKey)
    }
}
