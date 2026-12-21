//
//  NextPlateAction.swift
//
//  Port of `android/app/src/main/java/world/yemyat/slicepilot/model/NextPlateAction.kt`.
//  Persists the next unprinted build plate of a multi-plate `.3mf` across long prints.
//

import Foundation

public struct NextPlateAction: Codable, Hashable, Sendable {
    public let modelPath: String
    public let nextPlateIndex: Int
    public let nextPlateName: String
    public let totalPlates: Int

    public init(modelPath: String, nextPlateIndex: Int, nextPlateName: String, totalPlates: Int) {
        self.modelPath = modelPath
        self.nextPlateIndex = nextPlateIndex
        self.nextPlateName = nextPlateName
        self.totalPlates = totalPlates
    }

    public var displayProgress: String {
        "\(nextPlateIndex + 1)/\(totalPlates)"
    }
}

public enum NextPlateStore {
    private static let keyModelPath = "slicepilot.next_plate_model_path"
    private static let keyIndex = "slicepilot.next_plate_index"
    private static let keyName = "slicepilot.next_plate_name"
    private static let keyTotal = "slicepilot.next_plate_total"

    public static func computeNext(
        modelPath: String?,
        plates: [ThreeMFPlate],
        currentPlateIndex: Int?
    ) -> NextPlateAction? {
        guard let modelPath, !modelPath.isEmpty, plates.count >= 2, let current = currentPlateIndex else {
            return nil
        }
        let nextIdx = current + 1
        guard plates.indices.contains(nextIdx) else { return nil }
        return NextPlateAction(
            modelPath: modelPath,
            nextPlateIndex: nextIdx,
            nextPlateName: plates[nextIdx].name,
            totalPlates: plates.count
        )
    }

    public static func save(_ action: NextPlateAction?) {
        guard let action else {
            clear()
            return
        }
        let d = UserDefaults.standard
        d.set(action.modelPath, forKey: keyModelPath)
        d.set(action.nextPlateIndex, forKey: keyIndex)
        d.set(action.nextPlateName, forKey: keyName)
        d.set(action.totalPlates, forKey: keyTotal)
    }

    public static func restore() -> NextPlateAction? {
        let d = UserDefaults.standard
        guard let path = d.string(forKey: keyModelPath), !path.isEmpty else { return nil }
        let idx = d.object(forKey: keyIndex) != nil ? d.integer(forKey: keyIndex) : -1
        let total = d.integer(forKey: keyTotal)
        let name = d.string(forKey: keyName).flatMap { $0.isEmpty ? nil : $0 } ?? String(localized: "Plate \(idx + 1)")
        guard idx >= 1, total >= 2, idx < total else { return nil }
        guard FileManager.default.fileExists(atPath: path) else { return nil }
        return NextPlateAction(
            modelPath: path,
            nextPlateIndex: idx,
            nextPlateName: name,
            totalPlates: total
        )
    }

    public static func clear() {
        let d = UserDefaults.standard
        d.removeObject(forKey: keyModelPath)
        d.removeObject(forKey: keyIndex)
        d.removeObject(forKey: keyName)
        d.removeObject(forKey: keyTotal)
    }
}
