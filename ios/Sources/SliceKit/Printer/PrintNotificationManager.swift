//
//  PrintNotificationManager.swift
//
//  iOS counterpart of Android's `PrintForegroundService.kt` + `PrintNotificationTracker`:
//  - Tracks active print sessions across Cloud/LAN/Demo status ticks with the same 45 s start
//    grace window and per-minute deduplication so temperature-only ticks never spam alerts.
//  - Delivers local UserNotifications for print completion, stop, and printer errors (with sound
//    and banner), plus silent progress updates with Pause / Resume / Stop actions while backgrounded.
//

import Foundation
import UIKit
import UserNotifications

public enum PrintNotificationAction: String, Sendable {
    case pause = "SLICEPILOT_ACTION_PAUSE"
    case resume = "SLICEPILOT_ACTION_RESUME"
    case stop = "SLICEPILOT_ACTION_STOP"
}

private final class PrintNotificationDelegateProxy: NSObject, UNUserNotificationCenterDelegate, @unchecked Sendable {
    let resultId: String
    var onAction: (@Sendable (PrintNotificationAction) -> Void)?

    init(resultId: String) {
        self.resultId = resultId
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        if notification.request.identifier == resultId {
            completionHandler([.banner, .sound, .list])
        } else {
            completionHandler([.list])
        }
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        if let action = PrintNotificationAction(rawValue: response.actionIdentifier) {
            onAction?(action)
        }
        completionHandler()
    }
}

@MainActor
public final class PrintNotificationManager {
    private nonisolated static let progressNotificationId = "slicepilot.print.progress"
    private nonisolated static let resultNotificationId = "slicepilot.print.result"
    private static let activeCategoryId = "SLICEPILOT_PRINT_ACTIVE"
    private static let pausedCategoryId = "SLICEPILOT_PRINT_PAUSED"
    private static let graceSeconds: TimeInterval = 45

    public var onControlAction: ((PrintNotificationAction) -> Void)?

    private let delegateProxy = PrintNotificationDelegateProxy(resultId: PrintNotificationManager.resultNotificationId)
    private var active: Bool = false
    private var justStarted: Bool = false
    private var startedAt: Date = .distantPast
    private var sawActiveState: Bool = false
    private var lastActiveState: PrintJobState? = nil
    private var lastRenderedKey: String? = nil
    private var categoriesRegistered: Bool = false
    private var authorizationRequested: Bool = false

    public init() {
        delegateProxy.onAction = { [weak self] action in
            Task { @MainActor [weak self] in
                self?.onControlAction?(action)
            }
        }
        setupCategoriesIfNeeded()
    }

    private func setupCategoriesIfNeeded() {
        guard !categoriesRegistered else { return }
        categoriesRegistered = true
        let center = UNUserNotificationCenter.current()
        center.delegate = delegateProxy

        let pauseAction = UNNotificationAction(
            identifier: PrintNotificationAction.pause.rawValue,
            title: String(localized: "Pause"),
            options: []
        )
        let resumeAction = UNNotificationAction(
            identifier: PrintNotificationAction.resume.rawValue,
            title: String(localized: "Resume"),
            options: []
        )
        let stopAction = UNNotificationAction(
            identifier: PrintNotificationAction.stop.rawValue,
            title: String(localized: "Stop"),
            options: [.destructive]
        )

        let activeCat = UNNotificationCategory(
            identifier: Self.activeCategoryId,
            actions: [pauseAction, stopAction],
            intentIdentifiers: [],
            options: []
        )
        let pausedCat = UNNotificationCategory(
            identifier: Self.pausedCategoryId,
            actions: [resumeAction, stopAction],
            intentIdentifiers: [],
            options: []
        )
        center.setNotificationCategories([activeCat, pausedCat])
    }

    public func requestAuthorizationIfNeeded() {
        guard !authorizationRequested else { return }
        authorizationRequested = true
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge]) { _, _ in }
    }

    public func begin(justStarted: Bool) {
        setupCategoriesIfNeeded()
        requestAuthorizationIfNeeded()
        active = true
        self.justStarted = justStarted
        startedAt = Date()
        sawActiveState = false
        lastActiveState = nil
        lastRenderedKey = nil
    }

    public func reset(clearDelivered: Bool = false) {
        active = false
        justStarted = false
        startedAt = .distantPast
        sawActiveState = false
        lastActiveState = nil
        lastRenderedKey = nil
        if clearDelivered {
            UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: [Self.progressNotificationId])
        }
    }

    public func onStatus(printerName: String, status: PrintStatus) {
        let state = status.state

        // Auto-arm tracking when an active print is discovered on a connected printer.
        if !active && status.live && (state == .printing || state == .paused || state == .pausing || state == .resuming || state == .stopping) {
            begin(justStarted: false)
        }
        guard active else { return }

        if state.isTerminal {
            let text: String = switch state {
            case .completed: String(localized: "Print completed")
            case .stopped: String(localized: "Print stopped")
            default: String(localized: "Printer reported an error")
            }
            reset(clearDelivered: true)
            postResult(title: String(localized: "Printing on \(printerName)"), body: text)
            return
        }

        if state == .idle {
            guard status.live else { return }
            if sawActiveState {
                let text = (lastActiveState == .stopping) ? String(localized: "Print stopped") : String(localized: "Print completed")
                reset(clearDelivered: true)
                postResult(title: String(localized: "Printing on \(printerName)"), body: text)
            } else if !justStarted || Date().timeIntervalSince(startedAt) >= Self.graceSeconds {
                reset(clearDelivered: true)
            }
            return
        }

        if state == .connecting {
            guard !sawActiveState && justStarted else { return }
            let key = "\(printerName)|CONNECTING"
            guard key != lastRenderedKey else { return }
            lastRenderedKey = key
            return
        }

        // Active print states: printing, paused, pausing, resuming, stopping.
        sawActiveState = true
        justStarted = false
        lastActiveState = state

        let remainingBucket = (status.remainingSec ?? -1) > 0 ? (status.remainingSec! / 60) : -1
        let key = "\(printerName)|\(state.rawValue)|\(status.progress)|\(status.currentLayer)|\(status.totalLayer)|\(remainingBucket)"
        guard key != lastRenderedKey else { return }
        lastRenderedKey = key

        // Only post ongoing progress notifications when the app is backgrounded so foreground
        // monitoring isn't interrupted by banners.
        guard UIApplication.shared.applicationState != .active else { return }
        postProgress(printerName: printerName, status: status)
    }

    private func postProgress(printerName: String, status: PrintStatus) {
        let content = UNMutableNotificationContent()
        content.title = String(localized: "Printing on \(printerName)")
        content.body = formatBody(status)
        content.categoryIdentifier = status.state.isPaused ? Self.pausedCategoryId : Self.activeCategoryId
        content.interruptionLevel = .passive

        let req = UNNotificationRequest(
            identifier: Self.progressNotificationId,
            content: content,
            trigger: nil
        )
        UNUserNotificationCenter.current().add(req, withCompletionHandler: nil)
    }

    private func postResult(title: String, body: String) {
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        content.sound = .default
        content.interruptionLevel = .active

        let req = UNNotificationRequest(
            identifier: Self.resultNotificationId,
            content: content,
            trigger: nil
        )
        UNUserNotificationCenter.current().add(req, withCompletionHandler: nil)
    }

    private func formatBody(_ st: PrintStatus) -> String {
        var parts: [String] = []
        if st.state.isPaused {
            parts.append(String(localized: "Paused"))
        }
        parts.append("\(st.progress)%")
        if st.totalLayer > 0 {
            parts.append(String(localized: "Layer \(st.currentLayer)/\(st.totalLayer)"))
        }
        if let rem = st.remainingSec, rem > 0 {
            let h = rem / 3600
            let m = (rem % 3600) / 60
            parts.append(h > 0 ? String(localized: "\(h)h \(m)m left") : String(localized: "\(max(1, m))m left"))
        }
        return parts.joined(separator: " · ")
    }
}
