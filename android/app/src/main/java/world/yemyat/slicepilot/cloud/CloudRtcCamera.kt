package world.yemyat.slicepilot.cloud

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.TextureView
import io.agora.rtc2.ChannelMediaOptions
import io.agora.rtc2.Constants
import io.agora.rtc2.IRtcEngineEventHandler
import io.agora.rtc2.RtcEngine
import io.agora.rtc2.video.VideoCanvas
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * Cloud camera preview: the CC2 streams its camera through Agora RTC (same Agora project
 * as RTM, rtc credentials from `/device/list/agora-token`, and an RTM method 1054
 * `{action:"start", client_rtc_uid}` handshake so the printer publishes video).
 *
 * Uses [TextureView] (not `SurfaceView`) so Jetpack Compose clipping, pinch-zoom
 * `graphicsLayer` transforms, and moving the view between the Printer card and
 * full-screen route never lose or hide the video behind a black background.
 *
 * All native `RtcEngine` create/destroy transitions run on [AgoraLifecycle.dispatcher]
 * so teardown never blocks the Main thread and never races with [CloudPrintManager]'s
 * shared `libaosl.so` RTM lifecycle.
 */
class CloudRtcCamera(private val context: Context) {

    @Volatile private var engine: RtcEngine? = null
    @Volatile private var eventHandler: IRtcEngineEventHandler? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sessionGen = AtomicLong(0)
    @Volatile private var boundRemoteUid: Int? = null
    @Volatile private var statsLogged = 0

    /** @return true when the engine started and joined the channel. */
    suspend fun start(
        appId: String,
        token: String,
        channel: String,
        uid: Int,
        view: TextureView,
        onRemoteJoined: (Int) -> Unit = {},
        onFirstFrame: () -> Unit = {},
    ): Boolean {
        val myGen = sessionGen.incrementAndGet()
        boundRemoteUid = null
        statsLogged = 0
        mainHandler.removeCallbacksAndMessages(null)

        return withContext(AgoraLifecycle.dispatcher) {
            if (sessionGen.get() != myGen) return@withContext false
            try {
                // Only tear down if an engine is actually alive; never call RtcEngine.destroy()
                // unconditionally on cold start.
                destroyEngineLocked()
                if (sessionGen.get() != myGen) return@withContext false

                fun bindRemote(remoteUid: Int, source: String) {
                    if (remoteUid == 0 || sessionGen.get() != myGen) return
                    val alreadyBound = boundRemoteUid == remoteUid
                    boundRemoteUid = remoteUid
                    if (!alreadyBound) {
                        mainHandler.post {
                            if (sessionGen.get() != myGen) return@post
                            val activeEngine = engine ?: return@post
                            try {
                                val rc = activeEngine.setupRemoteVideo(VideoCanvas(view, VideoCanvas.RENDER_MODE_FIT, remoteUid))
                                Log.i(TAG, "setupRemoteVideo(uid=$remoteUid via $source) -> $rc")
                            } catch (ex: Exception) {
                                Log.w(TAG, "setupRemoteVideo failed", ex)
                            }
                        }
                        onRemoteJoined(remoteUid)
                    }
                }

                val handler = object : IRtcEngineEventHandler() {
                    override fun onUserJoined(remoteUid: Int, elapsed: Int) {
                        if (sessionGen.get() != myGen) return
                        Log.i(TAG, "remote video user joined: $remoteUid (elapsed=${elapsed}ms)")
                        bindRemote(remoteUid, "onUserJoined")
                    }

                    override fun onRemoteVideoStateChanged(uid: Int, state: Int, reason: Int, elapsed: Int) {
                        if (sessionGen.get() != myGen) return
                        Log.i(TAG, "remote video state uid=$uid state=$state reason=$reason elapsed=${elapsed}ms")
                        if (state == Constants.REMOTE_VIDEO_STATE_STARTING || state == Constants.REMOTE_VIDEO_STATE_DECODING) {
                            bindRemote(uid, "onRemoteVideoStateChanged")
                        }
                    }

                    override fun onFirstRemoteVideoFrame(uid: Int, width: Int, height: Int, elapsed: Int) {
                        if (sessionGen.get() != myGen) return
                        Log.i(TAG, "first remote video frame uid=$uid ${width}x$height elapsed=${elapsed}ms")
                        bindRemote(uid, "onFirstRemoteVideoFrame")
                        onFirstFrame()
                    }

                    override fun onUserOffline(remoteUid: Int, reason: Int) {
                        if (sessionGen.get() != myGen) return
                        Log.i(TAG, "remote video user offline: $remoteUid reason=$reason")
                        if (boundRemoteUid == remoteUid) boundRemoteUid = null
                    }

                    override fun onJoinChannelSuccess(channel: String?, uid: Int, elapsed: Int) {
                        if (sessionGen.get() != myGen) return
                        Log.i(TAG, "joined channel $channel as uid=$uid")
                    }

                    override fun onConnectionStateChanged(state: Int, reason: Int) {
                        if (sessionGen.get() != myGen) return
                        Log.i(TAG, "connection state=$state reason=$reason")
                    }

                    override fun onError(err: Int) {
                        if (sessionGen.get() != myGen) return
                        Log.w(TAG, "rtc error=$err")
                    }

                    override fun onRtcStats(stats: RtcStats?) {
                        if (sessionGen.get() != myGen) return
                        if (stats != null && statsLogged < 3) {
                            statsLogged++
                            Log.i(TAG, "rtc stats: users=${stats.users} rxKbps=${stats.rxKBitRate} rxVideoKbps=${stats.rxVideoKBitRate}")
                        }
                    }

                    override fun onTokenPrivilegeWillExpire(token: String?) {
                        if (sessionGen.get() != myGen) return
                        Log.i(TAG, "rtc token privileges expiring")
                    }
                }

                val e = RtcEngine.create(context.applicationContext, appId, handler)
                engine = e
                eventHandler = handler
                if (sessionGen.get() != myGen) {
                    destroyEngineLocked()
                    return@withContext false
                }
                e.setChannelProfile(Constants.CHANNEL_PROFILE_LIVE_BROADCASTING)
                e.enableVideo()
                e.disableAudio()
                val options = ChannelMediaOptions().apply {
                    channelProfile = Constants.CHANNEL_PROFILE_LIVE_BROADCASTING
                    clientRoleType = Constants.CLIENT_ROLE_AUDIENCE
                    autoSubscribeVideo = true
                    autoSubscribeAudio = false
                    publishCameraTrack = false
                    publishMicrophoneTrack = false
                }
                val rc = e.joinChannel(token, channel, uid, options)
                Log.i(TAG, "joinChannel($channel, uid=$uid, AUDIENCE) -> $rc")
                rc == 0
            } catch (ex: Exception) {
                Log.e(TAG, "rtc start failed", ex)
                destroyEngineLocked()
                false
            }
        }
    }

    /**
     * Invalidate callbacks immediately and enqueue native teardown on [AgoraLifecycle].
     * Safe to call from the Main thread; FIFO ordering ensures any subsequent [start]
     * waits for this teardown to finish before creating a new engine.
     */
    fun stop() {
        val stopGen = sessionGen.incrementAndGet()
        boundRemoteUid = null
        mainHandler.removeCallbacksAndMessages(null)
        AgoraLifecycle.post {
            // If a newer start() already incremented sessionGen, let that start() own lifecycle.
            if (sessionGen.get() != stopGen) return@post
            destroyEngineLocked()
        }
    }

    /** Must be called exclusively on [AgoraLifecycle]'s single worker thread. */
    private fun destroyEngineLocked() {
        val e = engine ?: return
        val h = eventHandler
        val remoteUid = boundRemoteUid
        boundRemoteUid = null
        mainHandler.removeCallbacksAndMessages(null)
        if (remoteUid != null) {
            try {
                e.setupRemoteVideo(VideoCanvas(null, VideoCanvas.RENDER_MODE_FIT, remoteUid))
            } catch (_: Exception) {
            }
        }
        try { e.disableVideo() } catch (_: Exception) {}
        if (h != null) {
            try { e.removeHandler(h) } catch (_: Exception) {}
        }
        try { e.leaveChannel() } catch (_: Exception) {}
        engine = null
        eventHandler = null
        try { RtcEngine.destroy() } catch (_: Exception) {}
    }

    private companion object {
        const val TAG = "CloudRtc"
    }
}
