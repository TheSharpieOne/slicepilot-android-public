package world.yemyat.slicepilot.update

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.StringRes
import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R

enum class WhatsNewIcon {
    TEXT_ENGRAVE,
    GCODE_PREVIEW,
    SAFETY_CHECK,
    MULTI_PLATE,
    AUTO_ORIENT_PRESETS,
    MODEL_RESIZE,
    BED_LEVELING,
    PRINTABLES_SIGN_IN,
    SLICE_WITHOUT_PRINTER,
    FLUSH_COLOURS,
    MULTI_PRINTER_LAN,
    MULTI_VENDOR_PROFILES,
    LIVE_TEMP_SPEED,
    CAMERA_AND_SIGNIN,
    BAMBU_CLOUD,
    LAN_UPLOAD_PROGRESS,
    FILAMENT_PROFILE,
    PARAMETRIC_CUSTOMIZER,
}

data class WhatsNewEntry(
    val versionCode: Int,
    val versionLabel: String,
    @StringRes val titleRes: Int,
    @StringRes val descriptionRes: Int,
    val icon: WhatsNewIcon,
    val badgeRes: Int? = null,
) {
    /** Resolved on every read so the dialog follows the current app language. */
    val title: String get() = AppStrings.get(titleRes)
    val description: String get() = AppStrings.get(descriptionRes)
    val badge: String? get() = badgeRes?.let { AppStrings.get(it) }
}

data class WhatsNewPresentation(
    val currentVersionName: String,
    val previousVersionName: String?,
    val entries: List<WhatsNewEntry>,
    val isRecentHighlightsFallback: Boolean,
)

/**
 * Curated changelog entries ordered newest-first, covering main features starting from v1.12.
 *
 * When a user upgrades from a tracked version (`whats_new_last_version_code`), SlicePilot shows
 * every feature added strictly between their previous version and the current build. When a user
 * upgrades from an older version before tracking existed, we show the main features from v1.12
 * onward ([MIN_HIGHLIGHT_VERSION_CODE]) so they discover everything major they may have missed.
 */
object WhatsNewCatalog {
    /** Earliest versionCode included in the recent-highlights fallback (v1.12.0). */
    const val MIN_HIGHLIGHT_VERSION_CODE = 60

    val ENTRIES: List<WhatsNewEntry> =
        listOf(
            WhatsNewEntry(
                versionCode = 89,
                versionLabel = "v1.22.1",
                titleRes = R.string.sys_wn_v89_fixes_title,
                descriptionRes = R.string.sys_wn_v89_fixes_body,
                icon = WhatsNewIcon.FLUSH_COLOURS,
                badgeRes = R.string.sys_wn_badge_fix,
            ),
            WhatsNewEntry(
                versionCode = 88,
                versionLabel = "v1.22.0",
                titleRes = R.string.sys_wn_v88_orca25_title,
                descriptionRes = R.string.sys_wn_v88_orca25_body,
                icon = WhatsNewIcon.MULTI_VENDOR_PROFILES,
                badgeRes = R.string.sys_wn_badge_new,
            ),
            WhatsNewEntry(
                versionCode = 87,
                versionLabel = "v1.21.4",
                titleRes = R.string.sys_wn_v87_printables_browser_title,
                descriptionRes = R.string.sys_wn_v87_printables_browser_body,
                icon = WhatsNewIcon.PRINTABLES_SIGN_IN,
                badgeRes = R.string.sys_wn_badge_new,
            ),
            WhatsNewEntry(
                versionCode = 86,
                versionLabel = "v1.21.3",
                titleRes = R.string.sys_wn_v86_mw_customizer_title,
                descriptionRes = R.string.sys_wn_v86_mw_customizer_body,
                icon = WhatsNewIcon.PARAMETRIC_CUSTOMIZER,
                badgeRes = R.string.sys_wn_badge_fixed,
            ),
            WhatsNewEntry(
                versionCode = 86,
                versionLabel = "v1.21.3",
                titleRes = R.string.sys_wn_v86_fusion_title,
                descriptionRes = R.string.sys_wn_v86_fusion_body,
                icon = WhatsNewIcon.PARAMETRIC_CUSTOMIZER,
                badgeRes = R.string.sys_wn_badge_new,
            ),
            WhatsNewEntry(
                versionCode = 85,
                versionLabel = "v1.21.2",
                titleRes = R.string.sys_wn_v85_filament_profile_title,
                descriptionRes = R.string.sys_wn_v85_filament_profile_body,
                icon = WhatsNewIcon.FILAMENT_PROFILE,
                badgeRes = R.string.sys_wn_badge_fixed,
            ),
            WhatsNewEntry(
                versionCode = 85,
                versionLabel = "v1.21.2",
                titleRes = R.string.sys_wn_v85_bambu_cloud_prints_title,
                descriptionRes = R.string.sys_wn_v85_bambu_cloud_prints_body,
                icon = WhatsNewIcon.BAMBU_CLOUD,
                badgeRes = R.string.sys_wn_badge_fixed,
            ),
            WhatsNewEntry(
                versionCode = 83,
                versionLabel = "v1.21",
                titleRes = R.string.sys_wn_v83_bambu_cloud_title,
                descriptionRes = R.string.sys_wn_v83_bambu_cloud_body,
                icon = WhatsNewIcon.BAMBU_CLOUD,
                badgeRes = R.string.sys_wn_badge_new,
            ),
            WhatsNewEntry(
                versionCode = 83,
                versionLabel = "v1.21",
                titleRes = R.string.sys_wn_v83_wifi_uploads_title,
                descriptionRes = R.string.sys_wn_v83_wifi_uploads_body,
                icon = WhatsNewIcon.LAN_UPLOAD_PROGRESS,
                badgeRes = R.string.sys_wn_badge_fixed,
            ),
            WhatsNewEntry(
                versionCode = 82,
                versionLabel = "v1.20",
                titleRes = R.string.sys_wn_v82_multi_printer_title,
                descriptionRes = R.string.sys_wn_v82_multi_printer_body,
                icon = WhatsNewIcon.MULTI_PRINTER_LAN,
                badgeRes = R.string.sys_wn_badge_new,
            ),
            WhatsNewEntry(
                versionCode = 82,
                versionLabel = "v1.20",
                titleRes = R.string.sys_wn_v82_multi_vendor_title,
                descriptionRes = R.string.sys_wn_v82_multi_vendor_body,
                icon = WhatsNewIcon.MULTI_VENDOR_PROFILES,
                badgeRes = R.string.sys_wn_badge_new,
            ),
            WhatsNewEntry(
                versionCode = 82,
                versionLabel = "v1.20",
                titleRes = R.string.sys_wn_v82_temps_speed_title,
                descriptionRes = R.string.sys_wn_v82_temps_speed_body,
                icon = WhatsNewIcon.LIVE_TEMP_SPEED,
                badgeRes = R.string.sys_wn_badge_new,
            ),
            WhatsNewEntry(
                versionCode = 82,
                versionLabel = "v1.20",
                titleRes = R.string.sys_wn_v82_klipper_cams_title,
                descriptionRes = R.string.sys_wn_v82_klipper_cams_body,
                icon = WhatsNewIcon.CAMERA_AND_SIGNIN,
                badgeRes = R.string.sys_wn_badge_improved,
            ),
            WhatsNewEntry(
                versionCode = 79,
                versionLabel = "v1.19",
                titleRes = R.string.sys_wn_v79_colour_changes_title,
                descriptionRes = R.string.sys_wn_v79_colour_changes_body,
                icon = WhatsNewIcon.FLUSH_COLOURS,
                badgeRes = R.string.sys_wn_badge_new,
            ),
            WhatsNewEntry(
                versionCode = 75,
                versionLabel = "v1.18",
                titleRes = R.string.sys_wn_v75_slice_no_printer_title,
                descriptionRes = R.string.sys_wn_v75_slice_no_printer_body,
                icon = WhatsNewIcon.SLICE_WITHOUT_PRINTER,
                badgeRes = R.string.sys_wn_badge_new,
            ),
            WhatsNewEntry(
                versionCode = 74,
                versionLabel = "v1.17",
                titleRes = R.string.sys_wn_v74_curved_text_title,
                descriptionRes = R.string.sys_wn_v74_curved_text_body,
                icon = WhatsNewIcon.TEXT_ENGRAVE,
                badgeRes = R.string.sys_wn_badge_improved,
            ),
            WhatsNewEntry(
                versionCode = 73,
                versionLabel = "v1.16",
                titleRes = R.string.sys_wn_v73_printables_back_title,
                descriptionRes = R.string.sys_wn_v73_printables_back_body,
                icon = WhatsNewIcon.PRINTABLES_SIGN_IN,
                badgeRes = R.string.sys_wn_badge_fixed,
            ),
            WhatsNewEntry(
                versionCode = 69,
                versionLabel = "v1.15",
                titleRes = R.string.str_3d_text_engraving_and_embossing,
                descriptionRes = R.string.sys_wn_v69_text_engraving_body,
                icon = WhatsNewIcon.TEXT_ENGRAVE,
                badgeRes = R.string.sys_wn_badge_new_pro_free,
            ),
            WhatsNewEntry(
                versionCode = 66,
                versionLabel = "v1.14",
                titleRes = R.string.sys_wn_v66_gcode_preview_title,
                descriptionRes = R.string.sys_wn_v66_gcode_preview_body,
                icon = WhatsNewIcon.GCODE_PREVIEW,
            ),
            WhatsNewEntry(
                versionCode = 66,
                versionLabel = "v1.14",
                titleRes = R.string.sys_wn_v66_safety_checks_title,
                descriptionRes = R.string.sys_wn_v66_safety_checks_body,
                icon = WhatsNewIcon.SAFETY_CHECK,
            ),
            WhatsNewEntry(
                versionCode = 63,
                versionLabel = "v1.13",
                titleRes = R.string.sys_wn_v63_multi_plate_title,
                descriptionRes = R.string.sys_wn_v63_multi_plate_body,
                icon = WhatsNewIcon.MULTI_PLATE,
            ),
            WhatsNewEntry(
                versionCode = 63,
                versionLabel = "v1.13",
                titleRes = R.string.sys_wn_v63_auto_orient_title,
                descriptionRes = R.string.sys_wn_v63_auto_orient_body,
                icon = WhatsNewIcon.AUTO_ORIENT_PRESETS,
            ),
            WhatsNewEntry(
                versionCode = 60,
                versionLabel = "v1.12",
                titleRes = R.string.sys_wn_v60_resizing_title,
                descriptionRes = R.string.sys_wn_v60_resizing_body,
                icon = WhatsNewIcon.MODEL_RESIZE,
            ),
            WhatsNewEntry(
                versionCode = 60,
                versionLabel = "v1.12",
                titleRes = R.string.sys_wn_v60_bed_leveling_title,
                descriptionRes = R.string.sys_wn_v60_bed_leveling_body,
                icon = WhatsNewIcon.BED_LEVELING,
            ),
        )

    fun cleanVersionName(raw: String): String =
        raw.trim().removeSuffix("-android").removePrefix("v").ifBlank { raw.trim() }

    /**
     * Resolve what (if anything) to show on launch.
     *
     * - Known previous version (`previousVersionCode > 0`): returns all entries with
     *   `versionCode in (previousVersionCode + 1)..currentVersionCode`, or null if none.
     * - Unknown previous version (`previousVersionCode <= 0`) on an upgraded install: returns all
     *   main highlights from v1.12 ([MIN_HIGHLIGHT_VERSION_CODE]) up to [currentVersionCode].
     * - Brand-new fresh install: returns null (caller persists current version so future upgrades work).
     */
    fun resolve(
        currentVersionCode: Int,
        currentVersionName: String,
        previousVersionCode: Int,
        previousVersionName: String?,
        isUpgradedFromUntrackedVersion: Boolean,
        catalog: List<WhatsNewEntry> = ENTRIES,
    ): WhatsNewPresentation? {
        val currentClean = cleanVersionName(currentVersionName)
        if (previousVersionCode > 0) {
            if (previousVersionCode >= currentVersionCode) return null
            val delta =
                catalog.filter { it.versionCode in (previousVersionCode + 1)..currentVersionCode }
            if (delta.isEmpty()) return null
            val prevClean = previousVersionName?.let(::cleanVersionName)?.takeIf { it.isNotBlank() }
            return WhatsNewPresentation(
                currentVersionName = currentClean,
                previousVersionName = prevClean,
                entries = delta,
                isRecentHighlightsFallback = false,
            )
        }

        if (!isUpgradedFromUntrackedVersion) return null
        val highlights =
            catalog.filter { it.versionCode in MIN_HIGHLIGHT_VERSION_CODE..currentVersionCode }
        if (highlights.isEmpty()) return null
        return WhatsNewPresentation(
            currentVersionName = currentClean,
            previousVersionName = null,
            entries = highlights,
            isRecentHighlightsFallback = true,
        )
    }
}

class WhatsNewStore(
    private val prefs: SharedPreferences,
) {
    /**
     * Inspect stored version + package install/update timestamps to decide whether to show the
     * What's New dialog. Fresh installs are silently stamped with the current version so their
     * next update knows the exact version they upgraded from.
     */
    fun checkForLaunch(
        context: Context,
        currentVersionCode: Int,
        currentVersionName: String,
    ): WhatsNewPresentation? {
        val prevCode = prefs.getInt(KEY_LAST_VERSION_CODE, -1)
        val prevName = prefs.getString(KEY_LAST_VERSION_NAME, null)
        val upgradedUntracked =
            if (prevCode <= 0) {
                hasPriorUserPrefs() || packageWasUpdated(context)
            } else {
                false
            }
        val presentation =
            WhatsNewCatalog.resolve(
                currentVersionCode = currentVersionCode,
                currentVersionName = currentVersionName,
                previousVersionCode = prevCode,
                previousVersionName = prevName,
                isUpgradedFromUntrackedVersion = upgradedUntracked,
            )
        if (presentation == null && prevCode != currentVersionCode) {
            markSeen(currentVersionCode, currentVersionName)
        }
        return presentation
    }

    fun markSeen(
        currentVersionCode: Int,
        currentVersionName: String,
    ) {
        prefs
            .edit()
            .putInt(KEY_LAST_VERSION_CODE, currentVersionCode)
            .putString(KEY_LAST_VERSION_NAME, WhatsNewCatalog.cleanVersionName(currentVersionName))
            .apply()
    }

    private fun hasPriorUserPrefs(): Boolean {
        val keys = prefs.all.keys
        return keys.any { key ->
            key != KEY_LAST_VERSION_CODE &&
                key != KEY_LAST_VERSION_NAME &&
                key != "notifications_asked" &&
                key != "notifications_denied"
        }
    }

    private fun packageWasUpdated(context: Context): Boolean =
        try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.lastUpdateTime > info.firstInstallTime + 60_000L
        } catch (_: Exception) {
            false
        }

    companion object {
        internal const val KEY_LAST_VERSION_CODE = "whats_new_last_version_code"
        internal const val KEY_LAST_VERSION_NAME = "whats_new_last_version_name"
    }
}
