package world.yemyat.slicepilot.cloud

import okhttp3.MediaType
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import java.io.File

/**
 * File request body that reports bytes written to the socket, so a single-POST upload
 * (Moonraker) can show real progress instead of a frozen "Uploading…" line.
 * [onProgress] fires at most once per whole percent, and once more when every byte is sent.
 */
internal class ProgressFileRequestBody(
    private val file: File,
    private val mediaType: MediaType?,
    private val onProgress: (sentBytes: Long) -> Unit,
) : RequestBody() {
    override fun contentType(): MediaType? = mediaType

    override fun contentLength(): Long = file.length()

    override fun writeTo(sink: BufferedSink) {
        val total = contentLength()
        var sent = 0L
        var lastPercent = -1
        file.source().use { source ->
            while (true) {
                val read = source.read(sink.buffer, SEGMENT_BYTES)
                if (read < 0) break
                sink.emit()
                sent += read
                val percent = if (total > 0) (sent * 100 / total).toInt() else 100
                if (percent != lastPercent && sent < total) {
                    lastPercent = percent
                    onProgress(sent)
                }
            }
        }
        sink.flush()
        onProgress(sent)
    }

    private companion object {
        const val SEGMENT_BYTES = 64L * 1024
    }
}
