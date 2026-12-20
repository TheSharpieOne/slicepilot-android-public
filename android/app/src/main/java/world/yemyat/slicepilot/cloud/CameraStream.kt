package world.yemyat.slicepilot.cloud

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Minimal MJPEG reader for LAN printer cameras (Elegoo CC2/CC1 and OpenCentauri COSMOS uStreamer):
 * serves `multipart/x-mixed-replace` or single-frame JPEG streams, scanning JPEG SOI/EOI markers
 * and emitting decoded bitmaps on [frames].
 *
 * Every stream attempt reports a structured [StreamOutcome] via `onFinished` so callers can log
 * actionable Crashlytics / analytics diagnostics (HTTP status, content type, decode counts,
 * failure reason) instead of silently swallowing playback failures.
 */
object CameraStream {

    /** Safety cap on a single JPEG frame buffer so a corrupt/non-JPEG stream cannot OOM the app. */
    private const val MAX_FRAME_BYTES = 4 * 1024 * 1024

    private fun logInfo(msg: String) {
        try { Log.i("CameraStream", msg) } catch (_: RuntimeException) {}
    }

    private fun logWarn(msg: String) {
        try { Log.w("CameraStream", msg) } catch (_: RuntimeException) {}
    }

    enum class StreamFailureReason {
        /** Normal cancellation by caller (screen closed / user toggled camera off). */
        CANCELLED,
        /** Non-2xx HTTP status (e.g. 404 wrong path, 401/403 auth, 502/503 streamer down). */
        HTTP_ERROR,
        /** HTTP 2xx, 0 frames decoded, and Content-Type is not MJPEG/JPEG (e.g. HTML or HLS/WebRTC). */
        UNEXPECTED_CONTENT_TYPE,
        /** Timed out connecting to the camera server. */
        CONNECT_TIMEOUT,
        /** Connected, but timed out waiting for bytes/frames. */
        READ_TIMEOUT,
        /** TCP connection refused (uStreamer / camera service not running on that port). */
        CONNECTION_REFUSED,
        /** Hostname could not be resolved or host unreachable on LAN. */
        HOST_UNREACHABLE,
        /** Received SOI/EOI-framed payloads, but BitmapFactory failed to decode any frame. */
        DECODE_FAILED,
        /** Server returned HTTP 200 and closed the connection before delivering any frame. */
        EOF_NO_FRAMES,
        /** At least one frame decoded, then the stream closed or errored mid-playback. */
        STREAM_DROPPED,
        /** Any other I/O error. */
        IO_ERROR,
        ;

        /** True when retrying the exact same URL immediately is unlikely to succeed. */
        val isLikelyPermanent: Boolean
            get() = this == UNEXPECTED_CONTENT_TYPE || this == DECODE_FAILED

        /**
         * True when the failure is a routine LAN reachability issue (port closed, host offline,
         * or connect timeout — e.g. a printer without a camera or with port 8080 stopped)
         * rather than a format, HTTP, or decoding bug in the app.
         */
        val isExpectedNetworkUnreachable: Boolean
            get() = this == CONNECTION_REFUSED || this == CONNECT_TIMEOUT || this == HOST_UNREACHABLE
    }

    data class StreamOutcome(
        val url: String,
        val httpCode: Int? = null,
        val contentType: String? = null,
        val framesDecoded: Int = 0,
        val decodeFailures: Int = 0,
        val bytesRead: Long = 0L,
        val durationMs: Long = 0L,
        val firstFrameMs: Long? = null,
        val reason: StreamFailureReason,
        val errorMessage: String? = null,
        val throwable: Throwable? = null,
    )

    /** Threshold after which an unchanged `Last-Modified` snapshot header triggers `onStaleFrame`. */
    internal const val STALE_SNAPSHOT_MS = 18_000L

    /**
     * Strip the printer's LAN IP/hostname so analytics/Crashlytics keys capture the
     * scheme, port, and path (e.g. `http://<host>:8080/stream`) without PII or high cardinality.
     */
    fun sanitizeEndpoint(rawUrl: String): String =
        try {
            if (rawUrl.startsWith("bambu6000://", ignoreCase = true)) {
                val u = URI(rawUrl)
                val portPart = if (u.port > 0) ":${u.port}" else ":6000"
                "bambu6000://<host>$portPart"
            } else if (rawUrl.startsWith("flv+", ignoreCase = true)) {
                // Anycubic: the path is `/live/<LAN token>` - keep the token out of telemetry.
                val u = URL(rawUrl.substring(4))
                "flv+${u.protocol}://<host>:${if (u.port > 0) u.port else 80}/live/<token>"
            } else {
                val u = URL(rawUrl)
                val portPart = if (u.port > 0) ":${u.port}" else ""
                val queryPart = if (!u.query.isNullOrBlank()) "?${u.query}" else ""
                "${u.protocol}://<host>$portPart${u.path.ifEmpty { "/" }}$queryPart"
            }
        } catch (_: Exception) {
            "<invalid-url>"
        }

    internal fun buildBambu6000AuthPacket(accessCode: String): ByteArray {
        val pkt = ByteArray(80)
        val bb = ByteBuffer.wrap(pkt).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0, 0x40)
        bb.putInt(4, 0x3000)
        val user = "bblp".toByteArray(Charsets.US_ASCII)
        System.arraycopy(user, 0, pkt, 16, minOf(user.size, 32))
        val code = accessCode.toByteArray(Charsets.UTF_8)
        System.arraycopy(code, 0, pkt, 48, minOf(code.size, 32))
        return pkt
    }

    internal fun buildDigestAuthHeader(
        method: String,
        uri: String,
        user: String,
        pass: String,
        wwwAuth: String,
    ): String? {
        if (!wwwAuth.startsWith("Digest", ignoreCase = true)) return null
        fun param(key: String): String? {
            val m = Regex("""(?i)\b$key=(?:"([^"]*)"|([^\s,]+))""").find(wwwAuth) ?: return null
            return m.groupValues[1].ifEmpty { m.groupValues[2] }
        }
        val realm = param("realm") ?: return null
        val nonce = param("nonce") ?: return null
        val qop = param("qop")
        val opaque = param("opaque")
        val algo = param("algorithm") ?: "MD5"
        fun md5(s: String): String =
            MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        val ha1 = md5("$user:$realm:$pass")
        val ha2 = md5("$method:$uri")
        val useQop = qop?.split(",")?.map { it.trim() }?.firstOrNull { it == "auth" }
        val nc = "00000001"
        val cnonce = md5("${System.nanoTime()}").take(16)
        val response = if (useQop != null) {
            md5("$ha1:$nonce:$nc:$cnonce:$useQop:$ha2")
        } else {
            md5("$ha1:$nonce:$ha2")
        }
        return buildString {
            append("Digest username=\"").append(user).append('"')
            append(", realm=\"").append(realm).append('"')
            append(", nonce=\"").append(nonce).append('"')
            append(", uri=\"").append(uri).append('"')
            append(", algorithm=").append(algo)
            append(", response=\"").append(response).append('"')
            if (useQop != null) {
                append(", qop=").append(useQop)
                append(", nc=").append(nc)
                append(", cnonce=\"").append(cnonce).append('"')
            }
            if (!opaque.isNullOrBlank()) {
                append(", opaque=\"").append(opaque).append('"')
            }
        }
    }

    private fun readFully(ins: InputStream, buf: ByteArray, len: Int) {
        var off = 0
        while (off < len) {
            val n = ins.read(buf, off, len - off)
            if (n < 0) throw EOFException("Unexpected EOF")
            off += n
        }
    }

    private fun trustAllLanSslContext(): SSLContext {
        val tm = arrayOf<TrustManager>(
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            },
        )
        return SSLContext.getInstance("TLSv1.2").apply {
            init(null, tm, SecureRandom())
        }
    }

    internal fun isLikelyImageContentType(contentType: String?): Boolean {
        val ct = contentType?.lowercase().orEmpty()
        return ct.isEmpty() ||
            ct.contains("multipart/") ||
            ct.contains("image/jpeg") ||
            ct.contains("image/jpg") ||
            ct.contains("application/octet-stream")
    }

    internal fun appendCacheBuster(url: String, token: Long = System.currentTimeMillis()): String {
        val sep = if (url.contains('?')) '&' else '?'
        return "$url${sep}t=$token"
    }

    private fun applyAuthHeaders(conn: HttpURLConnection, apiKey: String) {
        val trimmed = apiKey.trim()
        if (trimmed.isNotBlank() && trimmed != LanPrintManager.CC2_DEFAULT_TOKEN) {
            conn.setRequestProperty("X-Api-Key", trimmed)
        }
    }

    fun frames(
        url: String,
        apiKey: String = "",
        digestCredentials: Pair<String, String>? = null,
        onFinished: (StreamOutcome) -> Unit = {},
    ): Flow<Bitmap> = flow {
        if (url.startsWith("bambu6000://", ignoreCase = true)) {
            bambu6000Frames(url, apiKey, onFinished).collect { emit(it) }
            return@flow
        }
        if (url.startsWith("flv+", ignoreCase = true)) {
            // Anycubic LAN Mode: HTTP-FLV (H.264) on :18088, decoded by MediaCodec.
            HttpFlvCamera.frames(url.substring(4), onFinished = onFinished).collect { emit(it) }
            return@flow
        }
        val startedAt = System.currentTimeMillis()
        var httpCode: Int? = null
        var contentType: String? = null
        var framesDecoded = 0
        var decodeFailures = 0
        var bytesRead = 0L
        var firstFrameMs: Long? = null
        var connected = false
        var finishedReported = false

        fun report(reason: StreamFailureReason, errorMessage: String? = null, throwable: Throwable? = null) {
            if (finishedReported) return
            finishedReported = true
            onFinished(
                StreamOutcome(
                    url = url,
                    httpCode = httpCode,
                    contentType = contentType,
                    framesDecoded = framesDecoded,
                    decodeFailures = decodeFailures,
                    bytesRead = bytesRead,
                    durationMs = System.currentTimeMillis() - startedAt,
                    firstFrameMs = firstFrameMs,
                    reason = reason,
                    errorMessage = errorMessage,
                    throwable = throwable,
                ),
            )
        }

        fun openConn(authHeader: String? = null): HttpURLConnection {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 5000
            c.readTimeout = 15000
            c.useCaches = false
            c.setRequestProperty("Accept", "multipart/x-mixed-replace, image/jpeg, */*")
            applyAuthHeaders(c, apiKey)
            if (authHeader != null) c.setRequestProperty("Authorization", authHeader)
            return c
        }

        var conn = try {
            openConn()
        } catch (e: Exception) {
            report(StreamFailureReason.IO_ERROR, "Invalid camera URL: ${e.message}", e)
            return@flow
        }
        try {
            conn.connect()
            connected = true
            httpCode = conn.responseCode
            if (httpCode == 401 && digestCredentials != null) {
                val wwwAuth = conn.getHeaderField("WWW-Authenticate").orEmpty()
                val parsed = URL(url)
                val reqUri = parsed.path.ifEmpty { "/" } + (parsed.query?.let { "?$it" }.orEmpty())
                val auth = buildDigestAuthHeader("GET", reqUri, digestCredentials.first, digestCredentials.second, wwwAuth)
                if (auth != null) {
                    try { conn.disconnect() } catch (_: Exception) {}
                    conn = openConn(auth)
                    conn.connect()
                    httpCode = conn.responseCode
                }
            }
            contentType = conn.contentType
            logInfo("stream connected from $url (http $httpCode, type=$contentType)")

            if (httpCode !in 200..299) {
                val errSnippet = try {
                    conn.errorStream?.bufferedReader()?.use { it.readText() }?.take(160)
                } catch (_: Exception) {
                    null
                }
                val msg = buildString {
                    append("HTTP $httpCode")
                    if (!errSnippet.isNullOrBlank()) append(": ").append(errSnippet.replace('\n', ' '))
                }
                logWarn("stream HTTP error from $url: $msg")
                report(StreamFailureReason.HTTP_ERROR, msg)
                return@flow
            }

            if (!isLikelyImageContentType(contentType)) {
                val msg = "Unsupported Content-Type: $contentType"
                logWarn("$msg ($url)")
                report(StreamFailureReason.UNEXPECTED_CONTENT_TYPE, msg)
                return@flow
            }

            val input = conn.inputStream
            val buf = ByteArrayOutputStream(256 * 1024)
            val chunk = ByteArray(64 * 1024)
            var prev = 0
            var inFrame = false
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                bytesRead += n
                for (i in 0 until n) {
                    val b = chunk[i].toInt() and 0xFF
                    if (!inFrame) {
                        if (prev == 0xFF && b == 0xD8) {
                            buf.reset()
                            buf.write(0xFF)
                            buf.write(0xD8)
                            inFrame = true
                        }
                    } else {
                        if (buf.size() >= MAX_FRAME_BYTES) {
                            inFrame = false
                            buf.reset()
                            decodeFailures++
                        } else {
                            buf.write(b)
                            if (prev == 0xFF && b == 0xD9) {
                                inFrame = false
                                val bytes = buf.toByteArray()
                                val bmp = try {
                                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                } catch (_: Exception) {
                                    null
                                }
                                if (bmp != null) {
                                    if (firstFrameMs == null) {
                                        firstFrameMs = System.currentTimeMillis() - startedAt
                                    }
                                    framesDecoded++
                                    emit(bmp)
                                } else {
                                    decodeFailures++
                                }
                            }
                        }
                    }
                    prev = b
                }
            }
            logInfo("stream EOF (frames=$framesDecoded, decodeFailures=$decodeFailures, bytes=$bytesRead)")
            val eofReason = when {
                framesDecoded > 0 -> StreamFailureReason.STREAM_DROPPED
                decodeFailures > 0 -> StreamFailureReason.DECODE_FAILED
                !isLikelyImageContentType(contentType) -> StreamFailureReason.UNEXPECTED_CONTENT_TYPE
                else -> StreamFailureReason.EOF_NO_FRAMES
            }
            report(eofReason, "EOF after $framesDecoded frames ($bytesRead bytes)")
        } catch (e: kotlinx.coroutines.CancellationException) {
            report(StreamFailureReason.CANCELLED)
            throw e
        } catch (e: java.io.IOException) {
            // Stream ended: read timeouts, connection resets when the preview is closed
            // (the printer yanks the socket), printer rebooting, ... End the flow quietly;
            // letting these escape kills the app (uncaught in the collecting coroutine).
            logInfo("stream ended: ${e.javaClass.simpleName}: ${e.message}")
            val reason = when {
                framesDecoded > 0 -> StreamFailureReason.STREAM_DROPPED
                e is ConnectException -> StreamFailureReason.CONNECTION_REFUSED
                e is UnknownHostException || e is NoRouteToHostException -> StreamFailureReason.HOST_UNREACHABLE
                e is SocketTimeoutException ->
                    if (connected) StreamFailureReason.READ_TIMEOUT else StreamFailureReason.CONNECT_TIMEOUT
                else -> StreamFailureReason.IO_ERROR
            }
            report(reason, "${e.javaClass.simpleName}: ${e.message.orEmpty()}", e)
        } finally {
            try { conn.disconnect() } catch (_: Exception) {}
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Bambu Lab P1 / A1 LAN TLS `:6000` framed JPEG camera stream (`bambu6000://<host>[:6000]`).
     * Sends an 80-byte binary auth packet (`0x40`, `0x3000`, `"bblp"`, access code) then reads
     * repeating 16-byte little-endian frame headers (`len` at byte 0) followed by raw JPEG bytes.
     */
    private fun bambu6000Frames(
        url: String,
        accessCode: String,
        onFinished: (StreamOutcome) -> Unit,
    ): Flow<Bitmap> = flow {
        val startedAt = System.currentTimeMillis()
        var framesDecoded = 0
        var decodeFailures = 0
        var bytesRead = 0L
        var firstFrameMs: Long? = null
        var connected = false
        var finishedReported = false

        fun report(reason: StreamFailureReason, errorMessage: String? = null, throwable: Throwable? = null) {
            if (finishedReported) return
            finishedReported = true
            onFinished(
                StreamOutcome(
                    url = url,
                    contentType = "image/jpeg",
                    framesDecoded = framesDecoded,
                    decodeFailures = decodeFailures,
                    bytesRead = bytesRead,
                    durationMs = System.currentTimeMillis() - startedAt,
                    firstFrameMs = firstFrameMs,
                    reason = reason,
                    errorMessage = errorMessage,
                    throwable = throwable,
                ),
            )
        }

        val parsed = try {
            URI(url)
        } catch (e: Exception) {
            report(StreamFailureReason.IO_ERROR, "Invalid Bambu camera URL: ${e.message}", e)
            return@flow
        }
        val host = parsed.host?.trim().orEmpty()
        val port = if (parsed.port > 0) parsed.port else 6000
        if (host.isEmpty()) {
            report(StreamFailureReason.IO_ERROR, "Missing host in Bambu camera URL")
            return@flow
        }

        var sock: SSLSocket? = null
        try {
            val ctx = trustAllLanSslContext()
            val s = ctx.socketFactory.createSocket() as SSLSocket
            sock = s
            s.enabledProtocols = arrayOf("TLSv1.2")
            s.connect(InetSocketAddress(host, port), 6000)
            s.soTimeout = 15000
            s.startHandshake()
            connected = true

            val out = s.outputStream
            out.write(buildBambu6000AuthPacket(accessCode))
            out.flush()

            val ins = s.inputStream
            val hdr = ByteArray(16)
            while (true) {
                readFully(ins, hdr, 16)
                bytesRead += 16
                val len = ByteBuffer.wrap(hdr, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
                if (len !in 4..MAX_FRAME_BYTES) {
                    report(StreamFailureReason.IO_ERROR, "Invalid Bambu frame length: $len")
                    return@flow
                }
                val jpeg = ByteArray(len)
                readFully(ins, jpeg, len)
                bytesRead += len
                val bmp = try {
                    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                } catch (_: Exception) {
                    null
                }
                if (bmp != null) {
                    if (firstFrameMs == null) firstFrameMs = System.currentTimeMillis() - startedAt
                    framesDecoded++
                    emit(bmp)
                } else {
                    decodeFailures++
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            report(StreamFailureReason.CANCELLED)
            throw e
        } catch (e: java.io.IOException) {
            val reason = when {
                framesDecoded > 0 -> StreamFailureReason.STREAM_DROPPED
                e is ConnectException -> StreamFailureReason.CONNECTION_REFUSED
                e is UnknownHostException || e is NoRouteToHostException -> StreamFailureReason.HOST_UNREACHABLE
                e is SocketTimeoutException ->
                    if (connected) StreamFailureReason.READ_TIMEOUT else StreamFailureReason.CONNECT_TIMEOUT
                else -> StreamFailureReason.IO_ERROR
            }
            report(reason, "${e.javaClass.simpleName}: ${e.message.orEmpty()}", e)
        } finally {
            try { sock?.close() } catch (_: Exception) {}
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Poll a single-frame JPEG snapshot endpoint (e.g. Moonraker's `snapshot_url`, Snapmaker U1
     * `monitor.jpg`, or PrusaLink `/api/v1/cameras/snap`) when no continuous MJPEG stream works.
     */
    fun snapshotFrames(
        url: String,
        intervalMs: Long = 500L,
        apiKey: String = "",
        digestCredentials: Pair<String, String>? = null,
        onStaleFrame: () -> Unit = {},
        onFinished: (StreamOutcome) -> Unit = {},
    ): Flow<Bitmap> = flow {
        val startedAt = System.currentTimeMillis()
        var httpCode: Int? = null
        var contentType: String? = null
        var framesDecoded = 0
        var decodeFailures = 0
        var bytesRead = 0L
        var firstFrameMs: Long? = null
        var consecutiveErrors = 0
        var finishedReported = false
        var lastModifiedHeader: String? = null
        var lastModifiedChangedAt = System.currentTimeMillis()
        var lastStaleNotifyAt = 0L

        fun report(reason: StreamFailureReason, errorMessage: String? = null, throwable: Throwable? = null) {
            if (finishedReported) return
            finishedReported = true
            onFinished(
                StreamOutcome(
                    url = url,
                    httpCode = httpCode,
                    contentType = contentType,
                    framesDecoded = framesDecoded,
                    decodeFailures = decodeFailures,
                    bytesRead = bytesRead,
                    durationMs = System.currentTimeMillis() - startedAt,
                    firstFrameMs = firstFrameMs,
                    reason = reason,
                    errorMessage = errorMessage,
                    throwable = throwable,
                ),
            )
        }

        try {
            while (true) {
                val frameStarted = System.currentTimeMillis()
                val reqUrl = appendCacheBuster(url, frameStarted)
                fun openSnapConn(authHeader: String? = null): HttpURLConnection {
                    val c = URL(reqUrl).openConnection() as HttpURLConnection
                    c.connectTimeout = 5000
                    c.readTimeout = 8000
                    c.useCaches = false
                    c.setRequestProperty("Cache-Control", "no-cache")
                    applyAuthHeaders(c, apiKey)
                    if (authHeader != null) c.setRequestProperty("Authorization", authHeader)
                    return c
                }

                var conn = try {
                    openSnapConn()
                } catch (e: Exception) {
                    report(StreamFailureReason.IO_ERROR, "Invalid snapshot URL: ${e.message}", e)
                    return@flow
                }
                var connected = false
                try {
                    conn.connect()
                    connected = true
                    httpCode = conn.responseCode
                    if (httpCode == 401 && digestCredentials != null) {
                        val wwwAuth = conn.getHeaderField("WWW-Authenticate").orEmpty()
                        val parsed = URL(reqUrl)
                        val reqUri = parsed.path.ifEmpty { "/" } + (parsed.query?.let { "?$it" }.orEmpty())
                        val auth = buildDigestAuthHeader("GET", reqUri, digestCredentials.first, digestCredentials.second, wwwAuth)
                        if (auth != null) {
                            try { conn.disconnect() } catch (_: Exception) {}
                            conn = openSnapConn(auth)
                            conn.connect()
                            httpCode = conn.responseCode
                        }
                    }
                    contentType = conn.contentType
                    if (httpCode !in 200..299) {
                        report(StreamFailureReason.HTTP_ERROR, "HTTP $httpCode")
                        return@flow
                    }
                    if (!isLikelyImageContentType(contentType)) {
                        report(StreamFailureReason.UNEXPECTED_CONTENT_TYPE, "Unsupported Content-Type: $contentType")
                        return@flow
                    }
                    val lastMod = conn.getHeaderField("Last-Modified")?.trim().orEmpty()
                    if (lastMod.isNotEmpty()) {
                        val now = System.currentTimeMillis()
                        if (lastMod != lastModifiedHeader) {
                            lastModifiedHeader = lastMod
                            lastModifiedChangedAt = now
                        } else if (now - lastModifiedChangedAt >= STALE_SNAPSHOT_MS &&
                            now - lastStaleNotifyAt >= STALE_SNAPSHOT_MS
                        ) {
                            lastStaleNotifyAt = now
                            onStaleFrame()
                        }
                    }
                    val bytes = conn.inputStream.use { ins ->
                        val out = ByteArrayOutputStream(64 * 1024)
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            if (out.size() + n > MAX_FRAME_BYTES) break
                            out.write(buf, 0, n)
                        }
                        out.toByteArray()
                    }
                    bytesRead += bytes.size
                    val bmp = try {
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    } catch (_: Exception) {
                        null
                    }
                    if (bmp != null) {
                        consecutiveErrors = 0
                        if (firstFrameMs == null) firstFrameMs = System.currentTimeMillis() - startedAt
                        framesDecoded++
                        emit(bmp)
                    } else {
                        decodeFailures++
                        consecutiveErrors++
                        if (consecutiveErrors >= 3) {
                            report(StreamFailureReason.DECODE_FAILED, "Failed to decode snapshot JPEG")
                            return@flow
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    report(StreamFailureReason.CANCELLED)
                    throw e
                } catch (e: java.io.IOException) {
                    consecutiveErrors++
                    if (framesDecoded == 0 || consecutiveErrors >= 3) {
                        val reason = when {
                            framesDecoded > 0 -> StreamFailureReason.STREAM_DROPPED
                            e is ConnectException -> StreamFailureReason.CONNECTION_REFUSED
                            e is UnknownHostException || e is NoRouteToHostException -> StreamFailureReason.HOST_UNREACHABLE
                            e is SocketTimeoutException ->
                                if (connected) StreamFailureReason.READ_TIMEOUT else StreamFailureReason.CONNECT_TIMEOUT
                            else -> StreamFailureReason.IO_ERROR
                        }
                        report(reason, "${e.javaClass.simpleName}: ${e.message.orEmpty()}", e)
                        return@flow
                    }
                } finally {
                    try { conn.disconnect() } catch (_: Exception) {}
                }
                val elapsed = System.currentTimeMillis() - frameStarted
                val waitMs = (intervalMs - elapsed).coerceAtLeast(50L)
                delay(waitMs)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            report(StreamFailureReason.CANCELLED)
            throw e
        }
    }.flowOn(Dispatchers.IO)
}
