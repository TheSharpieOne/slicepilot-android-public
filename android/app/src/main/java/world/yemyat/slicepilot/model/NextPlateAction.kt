package world.yemyat.slicepilot.model

import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R
import android.content.SharedPreferences
import java.io.File

/**
 * The next unprinted build plate of a multi-plate `.3mf` after the current plate finishes printing.
 */
data class NextPlateAction(
    val modelPath: String,
    /** 0-based index into [ThreeMFPlate] list. */
    val nextPlateIndex: Int,
    val nextPlateName: String,
    val totalPlates: Int,
) {
    /** 1-based human progress tag, e.g. `"2/3"`. */
    val displayProgress: String get() = "${nextPlateIndex + 1}/$totalPlates"
}

/**
 * Computes and persists [NextPlateAction] across long prints so tapping "Print next plate"
 * on the Print Finished screen (or after tapping the "Print finished" notification following
 * Android process death) jumps straight to Print setup with Plate N+1 selected.
 */
object NextPlateStore {
    private const val KEY_MODEL_PATH = "next_plate_model_path"
    private const val KEY_INDEX = "next_plate_index"
    private const val KEY_NAME = "next_plate_name"
    private const val KEY_TOTAL = "next_plate_total"

    fun computeNext(
        modelPath: String?,
        plates: List<ThreeMFPlate>,
        currentPlateIndex: Int?,
    ): NextPlateAction? {
        if (modelPath.isNullOrBlank() || plates.size < 2 || currentPlateIndex == null) return null
        val nextIdx = currentPlateIndex + 1
        val nextPlate = plates.getOrNull(nextIdx) ?: return null
        return NextPlateAction(
            modelPath = modelPath,
            nextPlateIndex = nextIdx,
            nextPlateName = nextPlate.name,
            totalPlates = plates.size,
        )
    }

    fun save(
        prefs: SharedPreferences,
        action: NextPlateAction?,
    ) {
        if (action == null) {
            clear(prefs)
            return
        }
        prefs
            .edit()
            .putString(KEY_MODEL_PATH, action.modelPath)
            .putInt(KEY_INDEX, action.nextPlateIndex)
            .putString(KEY_NAME, action.nextPlateName)
            .putInt(KEY_TOTAL, action.totalPlates)
            .apply()
    }

    fun restore(prefs: SharedPreferences): NextPlateAction? {
        val path = prefs.getString(KEY_MODEL_PATH, null)?.takeIf { it.isNotBlank() } ?: return null
        val idx = prefs.getInt(KEY_INDEX, -1)
        val total = prefs.getInt(KEY_TOTAL, 0)
        val name = prefs.getString(KEY_NAME, null)?.takeIf { it.isNotBlank() } ?: AppStrings.get(R.string.sys_plate_n, idx + 1)
        if (idx < 1 || total < 2 || idx >= total) return null
        if (!File(path).isFile) return null
        return NextPlateAction(
            modelPath = path,
            nextPlateIndex = idx,
            nextPlateName = name,
            totalPlates = total,
        )
    }

    fun clear(prefs: SharedPreferences) {
        prefs
            .edit()
            .remove(KEY_MODEL_PATH)
            .remove(KEY_INDEX)
            .remove(KEY_NAME)
            .remove(KEY_TOTAL)
            .apply()
    }
}
