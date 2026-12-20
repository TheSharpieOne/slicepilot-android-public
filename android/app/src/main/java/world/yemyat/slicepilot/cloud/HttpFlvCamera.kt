package world.yemyat.slicepilot.cloud

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/**
 * HTTP-FLV (H.264) live camera -> [Bitmap] frames for the JPEG camera stage.
 *
 * Anycubic LAN Mode printers announce their camera in `info/report` `urls.rtspUrl`, which is in fact
 * `http://<printer>:18088/live/<token>`: FLV, H.264 High, ~720p, ~10 fps. The FLV tags are demuxed
 * here, fed to a `video/avc` [MediaCodec], and decoded YUV frames are converted to bitmaps
 * (rate-limited to [maxFps]).
 */
object HttpFlvCamera {
    private const val TAG = "HttpFlvCamera"
    private const val MAX_TAG_BYTES = 4 * 1024 * 1024

    sealed class FlvPacket {
        data class AvcConfig(val sps: ByteArray, val pps: ByteArray, val nalLengthSize: Int) : FlvPacket()
        class AvcFrame(val avcc: ByteArray, val keyframe: Boolean) : FlvPacket()
    }

    /** Incremental FLV demuxer over a blocking stream. */
    class FlvReader(private val ins: InputStream) {
        private var headerDone = false
        var bytesRead = 0L
            private set

        private fun readFully(buf: ByteArray, len: Int) {
            var off = 0
            while (off < len) {
                val n = ins.read(buf, off, len - off)
                if (n < 0) throw IOException("FLV stream ended")
                off += n
            }
            bytesRead += len
        }

        /** Next AVC packet, skipping audio/script tags; throws at end of stream. */
        fun next(): FlvPacket {
            if (!headerDone) {
                val hdr = ByteArray(9)
                readFully(hdr, 9)
                if (hdr[0] != 'F'.code.toByte() || hdr[1] != 'L'.code.toByte() || hdr[2] != 'V'.code.toByte()) {
                    throw IOException("Not an FLV stream")
                }
                val offset = u32(hdr, 5)
                val skip = (offset - 9).coerceAtLeast(0) + 4
                readFully(ByteArray(skip), skip)
                headerDone = true
            }
            val tagHdr = ByteArray(11)
            while (true) {
                readFully(tagHdr, 11)
                val type = tagHdr[0].toInt() and 0x1F
                val size = u24(tagHdr, 1)
                if (size > MAX_TAG_BYTES) throw IOException("FLV tag too large: $size")
                val data = ByteArray(size + 4)
                readFully(data, size + 4)
                if (type != 9 || size < 5) continue
                parseVideo(data, size)?.let { return it }
            }
        }

        companion object {
            fun u24(b: ByteArray, i: Int): Int =
                ((b[i].toInt() and 0xFF) shl 16) or ((b[i + 1].toInt() and 0xFF) shl 8) or (b[i + 2].toInt() and 0xFF)

            fun u32(b: ByteArray, i: Int): Int = ((b[i].toInt() and 0xFF) shl 24) or u24(b, i + 1)

            fun parseVideo(d: ByteArray, size: Int): FlvPacket? {
                val b0 = d[0].toInt() and 0xFF
                if (b0 and 0x80 != 0 || b0 and 0x0F != 7) return null // classic FLV AVC only
                val frameType = (b0 shr 4) and 0x07
                val body = d.copyOfRange(5, size)
                return when (d[1].toInt()) {
                    0 -> parseAvcConfig(body)
                    1 -> if (body.isEmpty()) null else FlvPacket.AvcFrame(body, frameType == 1)
                    else -> null
                }
            }

            /** `AVCDecoderConfigurationRecord` (ISO 14496-15 5.2.4.1), first SPS/PPS only. */
            fun parseAvcConfig(b: ByteArray): FlvPacket.AvcConfig? {
                if (b.size < 7) return null
                val nalLength = (b[4].toInt() and 0x03) + 1
                var i = 6
                fun readSets(count: Int): List<ByteArray>? {
                    val out = mutableListOf<ByteArray>()
                    repeat(count) {
                        if (i + 2 > b.size) return null
                        val len = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
                        i += 2
                        if (i + len > b.size) return null
                        out.add(b.copyOfRange(i, i + len))
                        i += len
                    }
                    return out
                }
                val sps = readSets(b[5].toInt() and 0x1F) ?: return null
                if (i >= b.size) return null
                val ppsCount = b[i].toInt() and 0xFF
                i++
                val pps = readSets(ppsCount) ?: return null
                if (sps.isEmpty() || pps.isEmpty()) return null
                return FlvPacket.AvcConfig(sps[0], pps[0], nalLength)
            }

            private val START_CODE = byteArrayOf(0, 0, 0, 1)

            /** AVCC (length-prefixed NAL units) -> Annex B (start codes), which MediaCodec expects. */
            fun avccToAnnexB(avcc: ByteArray, nalLengthSize: Int): ByteArray {
                val out = ByteArrayOutputStream(avcc.size + 16)
                var i = 0
                while (i + nalLengthSize <= avcc.size) {
                    var len = 0
                    for (k in 0 until nalLengthSize) len = (len shl 8) or (avcc[i + k].toInt() and 0xFF)
                    i += nalLengthSize
                    if (len <= 0 || i + len > avcc.size) break
                    out.write(START_CODE)
                    out.write(avcc, i, len)
                    i += len
                }
                return out.toByteArray()
            }
        }
    }

    fun frames(
        url: String,
        maxFps: Int = 8,
        onFinished: (CameraStream.StreamOutcome) -> Unit = {},
    ): Flow<Bitmap> = flow {
        val startedAt = System.currentTimeMillis()
        var framesDecoded = 0
        var decodeFailures = 0
        var firstFrameMs: Long? = null
        var httpCode: Int? = null
        var connected = false
        var reported = false
        var reader: FlvReader? = null

        fun report(reason: CameraStream.StreamFailureReason, msg: String? = null, t: Throwable? = null) {
            if (reported) return
            reported = true
            onFinished(
                CameraStream.StreamOutcome(
                    url = url,
                    httpCode = httpCode,
                    contentType = "video/x-flv",
                    framesDecoded = framesDecoded,
                    decodeFailures = decodeFailures,
                    bytesRead = reader?.bytesRead ?: 0L,
                    durationMs = System.currentTimeMillis() - startedAt,
                    firstFrameMs = firstFrameMs,
                    reason = reason,
                    errorMessage = msg,
                    throwable = t,
                ),
            )
        }

        var conn: HttpURLConnection? = null
        var codec: MediaCodec? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 15000
                useCaches = false
            }
            httpCode = conn.responseCode
            if (httpCode !in 200..299) {
                report(CameraStream.StreamFailureReason.HTTP_ERROR, "HTTP $httpCode")
                return@flow
            }
            connected = true
            val r = FlvReader(conn.inputStream.buffered(64 * 1024))
            reader = r
            var nalLength = 4
            var sawKeyframe = false
            var configured: Pair<ByteArray, ByteArray>? = null
            val minIntervalMs = 1000L / maxFps.coerceAtLeast(1)
            var lastEmit = 0L
            var pts = 0L
            val info = MediaCodec.BufferInfo()
            while (true) {
                when (val p = r.next()) {
                    is FlvPacket.AvcConfig -> {
                        nalLength = p.nalLengthSize
                        val cfg = configured
                        if (cfg == null || !cfg.first.contentEquals(p.sps) || !cfg.second.contentEquals(p.pps)) {
                            try { codec?.stop() } catch (_: Exception) {}
                            try { codec?.release() } catch (_: Exception) {}
                            val start = byteArrayOf(0, 0, 0, 1)
                            val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1280, 720).apply {
                                setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(start + p.sps))
                                setByteBuffer("csd-1", java.nio.ByteBuffer.wrap(start + p.pps))
                            }
                            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).also {
                                it.configure(fmt, null, null, 0)
                                it.start()
                            }
                            configured = p.sps to p.pps
                            sawKeyframe = false
                        }
                    }
                    is FlvPacket.AvcFrame -> {
                        val c = codec ?: continue
                        if (p.keyframe) sawKeyframe = true
                        if (!sawKeyframe) continue
                        val annexB = FlvReader.avccToAnnexB(p.avcc, nalLength)
                        val inIdx = c.dequeueInputBuffer(20_000)
                        if (inIdx >= 0) {
                            val buf = c.getInputBuffer(inIdx) ?: continue
                            buf.clear()
                            if (annexB.size > buf.capacity()) {
                                c.queueInputBuffer(inIdx, 0, 0, pts, 0)
                                continue
                            }
                            buf.put(annexB)
                            pts += 100_000
                            c.queueInputBuffer(inIdx, 0, annexB.size, pts, if (p.keyframe) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        }
                        while (true) {
                            val outIdx = c.dequeueOutputBuffer(info, 0)
                            if (outIdx < 0) break
                            val now = System.currentTimeMillis()
                            var bmp: Bitmap? = null
                            if (now - lastEmit >= minIntervalMs) {
                                bmp = try {
                                    c.getOutputImage(outIdx)?.use { imageToBitmap(it) }
                                } catch (e: Exception) {
                                    null
                                }
                                if (bmp == null) decodeFailures++
                            }
                            c.releaseOutputBuffer(outIdx, false)
                            if (bmp != null) {
                                lastEmit = now
                                if (firstFrameMs == null) firstFrameMs = now - startedAt
                                framesDecoded++
                                emit(bmp)
                            }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            report(CameraStream.StreamFailureReason.CANCELLED)
            throw e
        } catch (e: IOException) {
            val reason = when {
                framesDecoded > 0 -> CameraStream.StreamFailureReason.STREAM_DROPPED
                e is ConnectException -> CameraStream.StreamFailureReason.CONNECTION_REFUSED
                e is UnknownHostException || e is NoRouteToHostException -> CameraStream.StreamFailureReason.HOST_UNREACHABLE
                e is SocketTimeoutException ->
                    if (connected) CameraStream.StreamFailureReason.READ_TIMEOUT else CameraStream.StreamFailureReason.CONNECT_TIMEOUT
                e.message == "Not an FLV stream" -> CameraStream.StreamFailureReason.UNEXPECTED_CONTENT_TYPE
                connected && framesDecoded == 0 -> CameraStream.StreamFailureReason.EOF_NO_FRAMES
                else -> CameraStream.StreamFailureReason.IO_ERROR
            }
            report(reason, "${e.javaClass.simpleName}: ${e.message.orEmpty()}", e)
        } catch (e: Exception) {
            try { Log.w(TAG, "FLV decode failed: ${e.message}") } catch (_: RuntimeException) {}
            report(CameraStream.StreamFailureReason.DECODE_FAILED, "${e.javaClass.simpleName}: ${e.message.orEmpty()}", e)
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }.flowOn(Dispatchers.IO)

    /** YUV_420_888 [Image] -> NV21 -> JPEG -> [Bitmap]. */
    private fun imageToBitmap(image: Image): Bitmap? {
        val w = image.width
        val h = image.height
        val crop = image.cropRect ?: Rect(0, 0, w, h)
        val nv21 = ByteArray(w * h * 3 / 2)
        val y = image.planes[0]
        val u = image.planes[1]
        val v = image.planes[2]
        var pos = 0
        val yBuf = y.buffer
        for (row in 0 until h) {
            val rowStart = row * y.rowStride
            if (y.pixelStride == 1) {
                yBuf.position(rowStart)
                yBuf.get(nv21, pos, w)
                pos += w
            } else {
                for (col in 0 until w) {
                    nv21[pos++] = yBuf.get(rowStart + col * y.pixelStride)
                }
            }
        }
        val uBuf = u.buffer
        val vBuf = v.buffer
        for (row in 0 until h / 2) {
            for (col in 0 until w / 2) {
                nv21[pos++] = vBuf.get(row * v.rowStride + col * v.pixelStride)
                nv21[pos++] = uBuf.get(row * u.rowStride + col * u.pixelStride)
            }
        }
        val out = ByteArrayOutputStream(w * h / 4)
        if (!YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(crop, 75, out)) return null
        val jpeg = out.toByteArray()
        return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
    }
}
