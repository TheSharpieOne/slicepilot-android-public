//
//  CloudRtcCamera.swift
//
//  Swift port of `android/app/.../cloud/CloudRtcCamera.kt`:
//  - Audience-only Agora RTC viewer for Elegoo Cloud printers.
//  - Serializes AgoraRtcEngineKit create/destroy onto `AgoraLifecycle.queue` so it never
//    races with `CloudRtmManager` over shared `aosl.framework`.
//  - Binds remote printer video onto a shared UIView (`AgoraRtcVideoCanvas` with `.fit`)
//    and supports native full-resolution frame snapshots via `takeSnapshot`.
//

import AgoraRtcKit
import Foundation
import UIKit

private final class RtcDelegateProxy: NSObject, AgoraRtcEngineDelegate, @unchecked Sendable {
    var onDidJoinChannel: ((String, UInt) -> Void)?
    var onRemoteUidActive: ((UInt) -> Void)?
    var onFirstFrame: ((UInt) -> Void)?
    var onRemoteOffline: ((UInt) -> Void)?
    var onError: ((AgoraErrorCode) -> Void)?
    var onSnapshotTaken: ((UInt, String, Int) -> Void)?

    func rtcEngine(_ engine: AgoraRtcEngineKit, didJoinChannel channel: String, withUid uid: UInt, elapsed: Int) {
        onDidJoinChannel?(channel, uid)
    }

    func rtcEngine(_ engine: AgoraRtcEngineKit, didJoinedOfUid uid: UInt, elapsed: Int) {
        onRemoteUidActive?(uid)
    }

    func rtcEngine(_ engine: AgoraRtcEngineKit, didOfflineOfUid uid: UInt, reason: AgoraUserOfflineReason) {
        onRemoteOffline?(uid)
    }

    func rtcEngine(
        _ engine: AgoraRtcEngineKit,
        remoteVideoStateChangedOfUid uid: UInt,
        state: AgoraVideoRemoteState,
        reason: AgoraVideoRemoteReason,
        elapsed: Int
    ) {
        if state == .starting || state == .decoding {
            onRemoteUidActive?(uid)
        }
        if state == .decoding {
            onFirstFrame?(uid)
        }
    }

    func rtcEngine(_ engine: AgoraRtcEngineKit, firstRemoteVideoFrameOfUid uid: UInt, size: CGSize, elapsed: Int) {
        onRemoteUidActive?(uid)
        onFirstFrame?(uid)
    }

    func rtcEngine(_ engine: AgoraRtcEngineKit, didOccurError errorCode: AgoraErrorCode) {
        onError?(errorCode)
    }

    func rtcEngine(
        _ engine: AgoraRtcEngineKit,
        snapshotTaken uid: UInt,
        filePath: String,
        width: Int,
        height: Int,
        errCode: Int
    ) {
        onSnapshotTaken?(uid, filePath, errCode)
    }
}

/// Manages one Agora RTC audience session for a cloud printer's live camera stream.
public final class CloudRtcCamera: @unchecked Sendable {
    private let lock = NSLock()
    private var engine: AgoraRtcEngineKit?
    private var generation: Int = 0
    private var boundRemoteUid: UInt?
    private var firstFrameDelivered: Bool = false
    private var snapshotCallback: ((Bool) -> Void)?

    // Owned and read on the MainActor when setting up AgoraRtcVideoCanvas.
    private var targetView: UIView?
    private let delegateProxy = RtcDelegateProxy()

    public init() {}

    /// Joins `channel` as an audience subscriber and binds incoming remote video onto `view`.
    public func start(
        appId: String,
        token: String,
        channel: String,
        uid: Int,
        view: UIView,
        onFirstFrame: @escaping @Sendable () -> Void,
        onError: @escaping @Sendable (String) -> Void
    ) async -> Bool {
        let cleanAppId = appId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanAppId.isEmpty else {
            onError(String(localized: "Agora App ID is not configured in this build."))
            return false
        }

        let gen: Int = lock.withLock {
            generation += 1
            boundRemoteUid = nil
            firstFrameDelivered = false
            targetView = view
            return generation
        }

        delegateProxy.onDidJoinChannel = { ch, joinedUid in
            print("CloudRtc: joined channel=\(ch) uid=\(joinedUid)")
        }
        delegateProxy.onRemoteUidActive = { [weak self] remoteUid in
            self?.bindRemoteVideo(uid: remoteUid, generation: gen)
        }
        delegateProxy.onFirstFrame = { [weak self] remoteUid in
            guard let self else { return }
            self.bindRemoteVideo(uid: remoteUid, generation: gen)
            let shouldFire: Bool = self.lock.withLock {
                guard self.generation == gen && !self.firstFrameDelivered else { return false }
                self.firstFrameDelivered = true
                return true
            }
            if shouldFire {
                onFirstFrame()
            }
        }
        delegateProxy.onRemoteOffline = { [weak self] remoteUid in
            guard let self else { return }
            self.lock.withLock {
                if self.generation == gen && self.boundRemoteUid == remoteUid {
                    self.boundRemoteUid = nil
                }
            }
        }
        delegateProxy.onError = { [weak self] code in
            guard let self else { return }
            let active = self.lock.withLock { self.generation == gen }
            guard active else { return }
            print("CloudRtc: error code=\(code.rawValue)")
            switch code {
            case .invalidAppId:
                onError(String(localized: "Invalid Agora App ID (\(Int(code.rawValue)))"))
            case .invalidToken, .tokenExpired:
                onError(String(localized: "Camera token expired — tap Retry camera (\(Int(code.rawValue)))"))
            default:
                break
            }
        }
        delegateProxy.onSnapshotTaken = { [weak self] _, _, errCode in
            guard let self else { return }
            let cb = self.lock.withLock { () -> ((Bool) -> Void)? in
                let prev = self.snapshotCallback
                self.snapshotCallback = nil
                return prev
            }
            cb?(errCode == 0)
        }

        let proxy = delegateProxy
        do {
            let joined: Bool = try await AgoraLifecycle.run { [weak self] in
                guard let self else { return false }
                self.teardownEngineLocked()

                let stillCurrent = self.lock.withLock { self.generation == gen }
                guard stillCurrent else { return false }

                let kit = AgoraRtcEngineKit.sharedEngine(withAppId: cleanAppId, delegate: proxy)
                kit.setChannelProfile(.liveBroadcasting)
                kit.setClientRole(.audience)
                kit.enableVideo()
                kit.disableAudio()

                let mediaOpts = AgoraRtcChannelMediaOptions()
                mediaOpts.channelProfile = .liveBroadcasting
                mediaOpts.clientRoleType = .audience
                mediaOpts.autoSubscribeVideo = true
                mediaOpts.autoSubscribeAudio = false
                mediaOpts.publishCameraTrack = false
                mediaOpts.publishMicrophoneTrack = false

                let rc = kit.joinChannel(
                    byToken: token,
                    channelId: channel,
                    uid: UInt(max(0, uid)),
                    mediaOptions: mediaOpts,
                    joinSuccess: nil
                )
                print("CloudRtc: joinChannel channel=\(channel) uid=\(uid) rc=\(rc)")
                if rc != 0 {
                    kit.leaveChannel(nil)
                    AgoraRtcEngineKit.destroy()
                    return false
                }

                let accepted = self.lock.withLock { () -> Bool in
                    guard self.generation == gen else { return false }
                    self.engine = kit
                    return true
                }
                if !accepted {
                    kit.leaveChannel(nil)
                    AgoraRtcEngineKit.destroy()
                    return false
                }
                return true
            }
            if !joined {
                onError(String(localized: "Couldn't join printer camera channel."))
            }
            return joined
        } catch {
            onError(error.localizedDescription)
            return false
        }
    }

    /// Leaves the channel and tears down the native Agora RTC engine off the main thread.
    public func stop() {
        let pendingSnap = lock.withLock { () -> ((Bool) -> Void)? in
            generation += 1
            boundRemoteUid = nil
            firstFrameDelivered = false
            targetView = nil
            let prev = snapshotCallback
            snapshotCallback = nil
            return prev
        }
        pendingSnap?(false)

        AgoraLifecycle.post { [weak self] in
            self?.teardownEngineLocked()
        }
    }

    /// Captures a snapshot of the active remote video stream into `destURL`.
    /// Uses Agora's native `takeSnapshot` for full frame resolution (invoking `onComplete`
    /// once Agora finishes writing the file), falling back to rendering the mounted `UIView`.
    @MainActor
    public func captureSnapshot(to destURL: URL, onComplete: (@Sendable (Bool) -> Void)? = nil) -> Bool {
        let (kit, uid, view) = lock.withLock { (engine, boundRemoteUid, targetView) }

        if let kit, let uid {
            lock.withLock {
                snapshotCallback = onComplete
            }
            let rc = kit.takeSnapshot(Int(uid), filePath: destURL.path)
            if rc == 0 {
                return true
            }
            lock.withLock {
                snapshotCallback = nil
            }
        }

        // Fallback: render the active UIView hierarchy to JPEG synchronously.
        guard let view, view.bounds.width > 1, view.bounds.height > 1 else {
            onComplete?(false)
            return false
        }
        let renderer = UIGraphicsImageRenderer(bounds: view.bounds)
        let image = renderer.image { _ in
            view.drawHierarchy(in: view.bounds, afterScreenUpdates: false)
        }
        guard let jpeg = image.jpegData(compressionQuality: 0.92) else {
            onComplete?(false)
            return false
        }
        do {
            try jpeg.write(to: destURL, options: .atomic)
            onComplete?(true)
            return true
        } catch {
            onComplete?(false)
            return false
        }
    }

    private func bindRemoteVideo(uid: UInt, generation gen: Int) {
        let pair: (AgoraSendableBox<AgoraRtcEngineKit>, AgoraSendableBox<UIView>)? = lock.withLock {
            guard self.generation == gen,
                  let kit = engine,
                  let view = targetView,
                  boundRemoteUid != uid
            else {
                return nil
            }
            boundRemoteUid = uid
            return (AgoraSendableBox(kit), AgoraSendableBox(view))
        }
        guard let (kitBox, viewBox) = pair else { return }

        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            let stillCurrent = self.lock.withLock { self.generation == gen }
            guard stillCurrent else { return }

            let canvas = AgoraRtcVideoCanvas()
            canvas.uid = uid
            canvas.view = viewBox.value
            canvas.renderMode = .fit
            let rc = kitBox.value.setupRemoteVideo(canvas)
            print("CloudRtc: setupRemoteVideo uid=\(uid) rc=\(rc)")
        }
    }

    private func teardownEngineLocked() {
        let (existing, uid) = lock.withLock { () -> (AgoraRtcEngineKit?, UInt?) in
            let prev = engine
            let prevUid = boundRemoteUid
            engine = nil
            boundRemoteUid = nil
            return (prev, prevUid)
        }
        guard let existing else { return }
        if let uid {
            let clearCanvas = AgoraRtcVideoCanvas()
            clearCanvas.uid = uid
            clearCanvas.view = nil
            existing.setupRemoteVideo(clearCanvas)
        }
        existing.disableVideo()
        existing.delegate = nil
        existing.leaveChannel(nil)
        AgoraRtcEngineKit.destroy()
    }
}
