package world.yemyat.slicepilot.update

import android.content.Context
import android.content.SharedPreferences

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
    val title: String,
    val description: String,
    val icon: WhatsNewIcon,
    val badge: String? = null,
)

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
                title = "Slicing Progress & Prime Tower Fixes",
                description =
                    "Added live progress updates while slicing large multi-colour models instead of pausing at 5%, " +
                        "and improved prime tower sizing and automatic placement inside the printable area.",
                icon = WhatsNewIcon.FLUSH_COLOURS,
                badge = "FIX",
            ),
            WhatsNewEntry(
                versionCode = 88,
                versionLabel = "v1.22.0",
                title = "OrcaSlicer 2.5 Engine",
                description =
                    "The slicing engine moved to OrcaSlicer 2.5.4, adding Bambu Lab H2C, H2D Pro, A2L and X2D " +
                        "profiles and a sturdier prime tower for multi-colour prints.",
                icon = WhatsNewIcon.MULTI_VENDOR_PROFILES,
                badge = "NEW",
            ),
            WhatsNewEntry(
                versionCode = 87,
                versionLabel = "v1.21.4",
                title = "Printables Browser Sign-In",
                description =
                    "Added a Sign in via browser option for Printables, so you can sign in through your " +
                        "browser with email, 2FA, Apple, Google, or SSO just like MakerWorld.",
                icon = WhatsNewIcon.PRINTABLES_SIGN_IN,
                badge = "NEW",
            ),
            WhatsNewEntry(
                versionCode = 86,
                versionLabel = "v1.21.3",
                title = "MakerWorld Customizer Fixed",
                description =
                    "Fixed 400 errors when generating customized OpenSCAD designs, stopped multi-file templates " +
                        "from downloading the wrong model, and fixed the blank web editor.",
                icon = WhatsNewIcon.PARAMETRIC_CUSTOMIZER,
                badge = "FIXED",
            ),
            WhatsNewEntry(
                versionCode = 86,
                versionLabel = "v1.21.3",
                title = "Native Fusion Customizer",
                description =
                    "Parametric Fusion (.f3d) designs now open with a native parameter form, live 3D preview, " +
                        "and a web editor fallback.",
                icon = WhatsNewIcon.PARAMETRIC_CUSTOMIZER,
                badge = "NEW",
            ),
            WhatsNewEntry(
                versionCode = 85,
                versionLabel = "v1.21.2",
                title = "Pick Your Filament Profile",
                description =
                    "When your printer reports its spools, a new Filament profile row lets you choose the exact " +
                        "preset for each one - Rapid PETG, PETG HF, Silk PLA and more - in single- and multi-colour " +
                        "prints. Your pick is remembered per slot.",
                icon = WhatsNewIcon.FILAMENT_PROFILE,
                badge = "FIXED",
            ),
            WhatsNewEntry(
                versionCode = 85,
                versionLabel = "v1.21.2",
                title = "Smoother Bambu Cloud Prints",
                description =
                    "Bambu Cloud prints now send the filaments they really use, and if the cloud refuses a job you " +
                        "can export it as a .gcode.3mf to print from Bambu Handy or an SD card instead.",
                icon = WhatsNewIcon.BAMBU_CLOUD,
                badge = "FIXED",
            ),
            WhatsNewEntry(
                versionCode = 83,
                versionLabel = "v1.21",
                title = "Bambu Lab Cloud Printing",
                description =
                    "Sign in with your Bambu Lab account to see your printers, follow live status, and send " +
                        "prints over Bambu Cloud from anywhere. One sign-in also covers MakerWorld downloads.",
                icon = WhatsNewIcon.BAMBU_CLOUD,
                badge = "NEW",
            ),
            WhatsNewEntry(
                versionCode = 83,
                versionLabel = "v1.21",
                title = "Clearer Wi-Fi Uploads",
                description =
                    "Local uploads now show real progress, and Klipper / OpenCentauri COSMOS and Centauri Carbon 1 " +
                        "printers get more time to process large files instead of looking stuck.",
                icon = WhatsNewIcon.LAN_UPLOAD_PROGRESS,
                badge = "FIXED",
            ),
            WhatsNewEntry(
                versionCode = 82,
                versionLabel = "v1.20",
                title = "Multi-Printer Wi-Fi Support",
                description =
                    "Connect directly over Wi-Fi to Bambu Lab, Creality OS, PrusaLink, FlashForge, Anycubic, " +
                        "OctoPrint, and Klipper/Moonraker printers including Snapmaker U1.",
                icon = WhatsNewIcon.MULTI_PRINTER_LAN,
                badge = "NEW",
            ),
            WhatsNewEntry(
                versionCode = 82,
                versionLabel = "v1.20",
                title = "Multi-Vendor Slicer Profiles",
                description =
                    "Bundled OrcaSlicer profiles for Snapmaker U1, Bambu Lab, Creality, Prusa, FlashForge, " +
                        "Anycubic, Voron, Qidi, and Generic Klipper — with a searchable Slicer profile picker " +
                        "and accurate nozzle sizes on the Printer tab and Print setup.",
                icon = WhatsNewIcon.MULTI_VENDOR_PROFILES,
                badge = "NEW",
            ),
            WhatsNewEntry(
                versionCode = 82,
                versionLabel = "v1.20",
                title = "Custom Temps & Live Speed",
                description =
                    "Dial in exact custom nozzle and bed temperatures during a print or in slice settings, " +
                        "and adjust print speed percentage live without pausing.",
                icon = WhatsNewIcon.LIVE_TEMP_SPEED,
                badge = "NEW",
            ),
            WhatsNewEntry(
                versionCode = 82,
                versionLabel = "v1.20",
                title = "Klipper Cameras & MakerWorld 2FA",
                description =
                    "Live camera feeds now work across Snapmaker U1 and Klipper/Moonraker setups, and " +
                        "MakerWorld sign-in smoothly handles CAPTCHA challenges and 2FA codes.",
                icon = WhatsNewIcon.CAMERA_AND_SIGNIN,
                badge = "IMPROVED",
            ),
            WhatsNewEntry(
                versionCode = 79,
                versionLabel = "v1.19",
                title = "Cleaner Colour Changes",
                description =
                    "Dark filament bleeding into light colours? In Advanced settings \u2192 Colour changes, " +
                        "raise the flush multiplier or set how much to purge between any two colours.",
                icon = WhatsNewIcon.FLUSH_COLOURS,
                badge = "NEW",
            ),
            WhatsNewEntry(
                versionCode = 75,
                versionLabel = "v1.18",
                title = "Slice Without a Printer",
                description =
                    "No printer connected yet? Tap \"Just slice it\" when you open a model to slice it and save " +
                        "the G-code. Tell us which printer you have and slicing is set up for it.",
                icon = WhatsNewIcon.SLICE_WITHOUT_PRINTER,
                badge = "NEW",
            ),
            WhatsNewEntry(
                versionCode = 74,
                versionLabel = "v1.17",
                title = "Text That Fits Curved Models",
                description =
                    "3D text now wraps onto rounded surfaces like cups and cylinders, and warns you before " +
                        "slicing if it runs off the edge or an engraving would cut through a thin wall.",
                icon = WhatsNewIcon.TEXT_ENGRAVE,
                badge = "IMPROVED",
            ),
            WhatsNewEntry(
                versionCode = 73,
                versionLabel = "v1.16",
                title = "Printables Downloads Are Back",
                description =
                    "Printables now requires a Prusa Account to download files. Sign in once from any " +
                        "Printables model with email and password or with Google, and downloads keep working.",
                icon = WhatsNewIcon.PRINTABLES_SIGN_IN,
                badge = "FIXED",
            ),
            WhatsNewEntry(
                versionCode = 69,
                versionLabel = "v1.15",
                title = "3D Text Engraving & Embossing",
                description =
                    "Tap any surface in Edit 3D to carve or raise custom text with 4 print-ready fonts, " +
                        "Size/Depth/Angle sliders, 1 mm surface nudging, and AMS filament colors.",
                icon = WhatsNewIcon.TEXT_ENGRAVE,
                badge = "NEW · PRO FREE",
            ),
            WhatsNewEntry(
                versionCode = 66,
                versionLabel = "v1.14",
                title = "Upgraded 3D G-code Preview",
                description =
                    "Inspect Line Type & Speed heatmaps, active-layer travel lines, 1-layer isolation, " +
                        "and chronological nozzle path scrubbing.",
                icon = WhatsNewIcon.GCODE_PREVIEW,
            ),
            WhatsNewEntry(
                versionCode = 66,
                versionLabel = "v1.14",
                title = "Pre-Print G-code Safety Checks",
                description =
                    "Automatic checks for build plate bounds, nozzle/bed temperatures, and malformed " +
                        "coordinates before sending a print.",
                icon = WhatsNewIcon.SAFETY_CHECK,
            ),
            WhatsNewEntry(
                versionCode = 63,
                versionLabel = "v1.13",
                title = "Multi-Plate 3MF & Next Plate",
                description =
                    "Pick plates inside multi-plate 3MF projects, auto-fit each plate in 3D preview, " +
                        "and jump straight to the next plate in one tap after printing finishes.",
                icon = WhatsNewIcon.MULTI_PLATE,
            ),
            WhatsNewEntry(
                versionCode = 63,
                versionLabel = "v1.13",
                title = "Auto-Orient, Custom Presets & Sharing",
                description =
                    "Lay models flat on their best base in one tap, save custom slicer presets in " +
                        "Advanced settings, and share sliced G-code from Preview or Files.",
                icon = WhatsNewIcon.AUTO_ORIENT_PRESETS,
            ),
            WhatsNewEntry(
                versionCode = 60,
                versionLabel = "v1.12",
                title = "Model & Part Resizing",
                description =
                    "Scale whole models or individual 3MF parts uniformly or per axis (X/Y/Z in mm or %) " +
                        "with aspect-ratio lock and one-tap Fit to plate.",
                icon = WhatsNewIcon.MODEL_RESIZE,
            ),
            WhatsNewEntry(
                versionCode = 60,
                versionLabel = "v1.12",
                title = "Bed Leveling & Live Calibration Status",
                description =
                    "Pre-print bed leveling toggle for Centauri Carbon 1 & 2, standalone Level bed for " +
                        "COSMOS/Moonraker, and live leveling status during prints.",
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
