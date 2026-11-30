package world.yemyat.slicepilot.model

import android.util.Base64
import java.io.File

object GcodeThumbnail {
    const val MARKER = "THUMBNAIL_BLOCK_START"

    private const val ROW_LENGTH = 78
    private const val ANCHOR = "; EXECUTABLE_BLOCK_START"

    /** The preview is worth reading up to this size; a bigger payload is not worth a tile. */
    private const val MAX_ENCODED_CHARS = 6 * 1024 * 1024

    /** How far into a g-code to look for a thumbnail header before giving up. */
    private const val HEADER_SCAN_LINES = 400

    /**
     * Parses the comment every slicer writes: `; thumbnail begin 144x144 5123` (or
     * `; thumbnail 144x144 5123`), returning the declared base64 length or null.
     * Pure ASCII parsing — avoids ICU regex allocations across thumbnail/header lines.
     */
    private fun parseHeaderLength(line: String): Int? {
        if (line.length > 128 || !line.startsWith(";")) return null
        val parts = line.substring(1).trim().split(' ', '\t').filter { it.isNotEmpty() }
        if (parts.isEmpty() || !parts[0].equals("thumbnail", ignoreCase = true)) return null
        val dimIdx = if (parts.size >= 2 && parts[1].equals("begin", ignoreCase = true)) 2 else 1
        if (parts.size != dimIdx + 2) return null
        val dims = parts[dimIdx]
        val xPos = dims.indexOf('x').let { if (it >= 0) it else dims.indexOf('X') }
        if (xPos <= 0 || xPos >= dims.lastIndex) return null
        val w = dims.substring(0, xPos).toIntOrNull() ?: return null
        val h = dims.substring(xPos + 1).toIntOrNull() ?: return null
        if (w <= 0 || h <= 0) return null
        return parts[dimIdx + 1].toIntOrNull()
    }

    private fun isFooterLine(trimmed: String): Boolean {
        if (trimmed.length > 64 || !trimmed.startsWith(";")) return false
        val body = trimmed.substring(1).trim()
        if (!body.startsWith("thumbnail", ignoreCase = true)) return false
        val rest = body.substring("thumbnail".length)
        if (rest.isEmpty() || (rest[0] != ' ' && rest[0] != '\t')) return false
        return rest.trim().equals("end", ignoreCase = true)
    }

    /**
     * The picture embedded in [file] — the slicer's render of the print, base64'd into a
     * comment block (the same block [buildBlock] writes, and the same one Prusa and Bambu
     * emit) — or null when there is none or it is not a PNG.
     *
     * The scan stops at the first block, and only the header is read: a g-code can be
     * hundreds of megabytes, and the whole file is overkill for a 60 dp list tile.
     */
    fun readPng(file: File): ByteArray? {
        return try {
            file.bufferedReader().use { reader ->
                var declared: Int? = null
                var scanned = 0
                while (declared == null && scanned < HEADER_SCAN_LINES) {
                    val line = reader.readLine() ?: return null
                    scanned++
                    declared = parseHeaderLength(line.trimEnd())
                }
                val expected = declared ?: return null
                if (expected <= 0 || expected > MAX_ENCODED_CHARS) return null

                val encoded = StringBuilder(expected)
                while (encoded.length < expected) {
                    val line = reader.readLine() ?: break
                    val trimmed = line.trimEnd()
                    if (isFooterLine(trimmed) || !trimmed.startsWith(";")) break
                    encoded.append(trimmed.drop(1).trim())
                }
                val bytes =
                    runCatching { Base64.decode(encoded.toString(), Base64.NO_WRAP) }.getOrNull()
                        ?: return null
                bytes.takeIf { looksLikePng(it) }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun looksLikePng(bytes: ByteArray): Boolean =
        bytes.size > 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'N'.code.toByte() &&
            bytes[3] == 'G'.code.toByte()

    fun buildBlock(
        png: ByteArray,
        width: Int,
        height: Int,
    ): String {
        val encoded = Base64.encodeToString(png, Base64.NO_WRAP)
        val sb = StringBuilder(encoded.length + 256)
        sb.append("\n\n")
        sb.append("; ").append(MARKER).append('\n')
        sb.append("\n;\n")
        sb
            .append("; thumbnail begin ")
            .append(width)
            .append('x')
            .append(height)
            .append(' ')
            .append(encoded.length)
            .append('\n')
        var i = 0
        while (i < encoded.length) {
            val end = minOf(i + ROW_LENGTH, encoded.length)
            sb.append("; ").append(encoded, i, end).append('\n')
            i = end
        }
        sb.append("; thumbnail end\n")
        sb.append("; THUMBNAIL_BLOCK_END\n\n")
        return sb.toString()
    }

    fun hasThumbnail(file: File): Boolean =
        try {
            file.bufferedReader().useLines { lines ->
                lines
                    .take(HEADER_SCAN_LINES)
                    .any { it.contains(MARKER) || parseHeaderLength(it.trimEnd()) != null }
            }
        } catch (_: Exception) {
            false
        }

    fun inject(
        file: File,
        png: ByteArray,
        width: Int,
        height: Int,
    ): Boolean {
        if (file.length() == 0L || hasThumbnail(file)) return false
        val block = buildBlock(png, width, height).toByteArray(Charsets.US_ASCII)
        val tmp = File(file.parentFile, file.name + ".thumb.tmp")
        return try {
            val anchorFound =
                try {
                    file.bufferedReader().useLines { lines ->
                        lines.any { it.startsWith(ANCHOR) }
                    }
                } catch (_: Exception) {
                    false
                }

            tmp.outputStream().buffered().use { raw ->
                val out = java.io.BufferedOutputStream(raw, 1 shl 16)
                var inserted = !anchorFound
                if (inserted) out.write(block)
                file.bufferedReader().use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (!inserted && line.startsWith(ANCHOR)) {
                            out.write(block)
                            inserted = true
                        }
                        out.write(line.toByteArray(Charsets.UTF_8))
                        out.write('\n'.code)
                    }
                }
                out.flush()
            }

            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            true
        } catch (_: Exception) {
            tmp.delete()
            false
        }
    }
}
