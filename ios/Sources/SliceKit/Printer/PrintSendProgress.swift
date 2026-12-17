//
//  PrintSendProgress.swift
//
//  Maps the upload/print status lines a transport reports onto the print screen's step + bar
//  (Android `AppViewModel.applyPrintStatus`). An "Uploading G-code… N%" line moves the bar
//  through the upload step's share in proportion to the bytes sent, so a slow upload visibly
//  advances instead of sitting on one fixed value, and "Upload complete" parks it at the end
//  of that share while the printer processes the file.
//

import Foundation

public enum PrintSendProgress {
    /// Where the bar sits when the upload step starts, and where a finished upload leaves it.
    public static let uploadStart = 0.20
    public static let uploadEnd = 0.78

    /// The step index and bar value after `text`. Neither ever moves backwards.
    public static func apply(text: String, stepIndex: Int, progress: Double) -> (stepIndex: Int, progress: Double) {
        let lower = text.lowercased()
        let step: Int
        let target: Double
        if lower.contains("start") {
            step = 3
            target = 0.92
        } else if lower.contains("download") || lower.contains("prepar") || lower.contains("send") {
            step = 2
            target = 0.80
        } else if lower.contains("upload") {
            step = 1
            if lower.contains("upload complete") {
                target = uploadEnd
            } else if let pct = uploadPercent(text) {
                target = uploadStart + (uploadEnd - uploadStart) * Double(pct) / 100.0
            } else {
                target = uploadStart
            }
        } else {
            return (stepIndex, progress)
        }
        return (max(stepIndex, step), max(progress, target))
    }

    /// The `N` of an "… N%" status line, clamped to 0...100.
    public static func uploadPercent(_ text: String) -> Int? {
        guard let match = text.firstMatch(of: #/(\d{1,3})\s*%/#), let n = Int(match.1) else { return nil }
        return min(100, max(0, n))
    }
}
