package world.yemyat.slicepilot.repo

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import java.io.File

/**
 * Helpers for exporting and sharing sliced `.gcode` files via Android's [androidx.core.content.FileProvider].
 */
internal object GcodeShareHelper {
    const val MIME_TYPE = "application/octet-stream"

    /** Produces a clean `.gcode` filename suitable for share sheets and document savers. */
    fun suggestedFileName(rawName: String?): String {
        val trimmed = rawName.orEmpty().trim()
        val base =
            if (trimmed.isEmpty()) {
                "model"
            } else {
                trimmed
                    .substringAfterLast('/')
                    .substringAfterLast('\\')
                    .replace(Regex("[/\\\\:*?\"<>|\\x00-\\x1F]"), "_")
                    .removeSuffix(".gcode")
                    .removeSuffix(".GCODE")
                    .removeSuffix(".3mf")
                    .removeSuffix(".3MF")
                    .removeSuffix(".stl")
                    .removeSuffix(".STL")
                    .trim()
                    .ifEmpty { "model" }
            }
        return "$base.gcode"
    }

    /**
     * Verifies [file] exists, is non-empty, and resides inside one of the directories
     * declared in `res/xml/file_paths.xml` (`cacheDir` or `filesDir/gcodes`) so
     * `FileProvider.getUriForFile` cannot fail with `IllegalArgumentException`.
     */
    fun isShareableFile(
        file: File,
        cacheDir: File,
        filesDir: File,
    ): Boolean {
        if (!file.isFile || file.length() <= 0L) return false
        val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: return false
        val gcodesDir = runCatching { File(filesDir, "gcodes").canonicalFile }.getOrNull()
        val canonicalCache = runCatching { cacheDir.canonicalFile }.getOrNull()
        return isUnder(canonicalFile, gcodesDir) || isUnder(canonicalFile, canonicalCache)
    }

    private fun isUnder(
        file: File,
        dir: File?,
    ): Boolean {
        if (dir == null) return false
        val filePath = file.path
        val dirPath = dir.path.trimEnd(File.separatorChar)
        return filePath.startsWith(dirPath + File.separatorChar)
    }

    fun buildShareChooserIntent(
        uri: Uri,
        displayName: String,
    ): Intent {
        val send =
            Intent(Intent.ACTION_SEND).apply {
                type = MIME_TYPE
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, displayName)
                putExtra(Intent.EXTRA_TITLE, displayName)
                clipData = ClipData.newRawUri(displayName, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        return Intent.createChooser(send, "Share $displayName").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
