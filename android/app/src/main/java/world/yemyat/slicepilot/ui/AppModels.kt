package world.yemyat.slicepilot.ui

import world.yemyat.slicepilot.cloud.CloudPrinter

data class SliceConfig(
    val printer: String? = null,
    val process: String? = null,
    val filament: String? = null,
    val filamentColor: String? = null,
    val filamentTrayId: Int? = null,
    val filamentCanvasId: Int? = null,
    val supportEnabled: Boolean = false,
    val supportStyle: String = "grid",
    val supportFilament: String? = null,
    /** Multi-material (Canvas / dual-nozzle): support material filament preset + Canvas spool. */
    val supportFilamentPreset: String? = null,
    val supportFilamentColor: String? = null,
    val supportFilamentTrayId: Int? = null,
    val supportFilamentCanvasId: Int? = null,
    /** When true (default), use the support spool only on support interfaces to cut swaps & waste. */
    val supportInterfaceOnly: Boolean = true,
    val layerHeight: Float? = null,
    val wallLoops: Int? = null,
    val topShellLayers: Int? = null,
    val bottomShellLayers: Int? = null,
    val infillDensity: Int? = null,
    val infillPattern: String? = null,
    val adhesion: String = "auto",
    val brimWidth: Int? = null,
    val seamPosition: String = "aligned",
    val ironing: Boolean = false,
    val supportOnPlateOnly: Boolean = false,
    val supportThresholdAngle: Int? = null,
    val supportZDistance: Float? = null,
    val wallSpeed: Int? = null,
    val infillSpeed: Int? = null,
    val travelSpeed: Int? = null,
)

internal fun resolveSupportMachineProfile(
    profile: String,
    model: String,
    availablePresets: Collection<String>,
): String {
    val isCC2 =
        model.contains("Carbon 2", true) || model.contains("CC2", true) ||
            profile.contains("Carbon 2", true)
    if (isCC2) {
        val single = profile.replace(Regex("(\\d\\.\\d)(\\+\\d\\.\\d|C) nozzle"), "$1 nozzle")
        return if (single in availablePresets) single else profile
    }
    val m = Regex("(\\d\\.\\d) nozzle").find(profile) ?: return profile
    val target = profile.replace(m.value, "${m.groupValues[1]}C nozzle")
    return if (target in availablePresets) target else profile
}

internal fun buildSupportFilamentOverrides(interfaceOnly: Boolean): String =
    buildString {
        if (interfaceOnly) {
            appendLine("support_filament=0")
            appendLine("support_interface_filament=2")
        } else {
            appendLine("support_filament=2")
            appendLine("support_interface_filament=2")
        }
        // Prime tower stabilizes nozzle pressure after material swaps; let the printer profile
        // govern `purge_in_prime_tower` (0 on CC2, which flushes via M6211 into the waste chute).
        appendLine("enable_prime_tower=1")
    }

/**
 * INI overrides for the Adhesion setting.
 *
 * libslic3r defaults `brim_type` to `auto_brim`, which ignores `brim_width=0` and still
 * generates a brim for tall or small-footprint parts (`Print.hpp::has_brim` / `Brim.cpp`).
 * Every non-auto mode therefore sets `brim_type` explicitly, and `"skirt"` also sets
 * `skirt_loops` because the Elegoo base presets default `skirt_loops=0`.
 */
internal fun buildAdhesionOverrides(
    adhesion: String,
    brimWidth: Int?,
): String =
    buildString {
        when (adhesion) {
            "none" -> {
                appendLine("brim_type=no_brim")
                appendLine("brim_width=0")
                appendLine("raft_layers=0")
                appendLine("skirt_loops=0")
                appendLine("skirt_height=0")
            }

            "skirt" -> {
                appendLine("brim_type=no_brim")
                appendLine("brim_width=0")
                appendLine("raft_layers=0")
                appendLine("skirt_loops=2")
                appendLine("skirt_height=2")
            }

            "brim" -> {
                appendLine("brim_type=outer_only")
                appendLine("brim_width=${brimWidth ?: 5}")
                appendLine("raft_layers=0")
                appendLine("skirt_loops=0")
                appendLine("skirt_height=0")
            }

            "raft" -> {
                appendLine("brim_type=no_brim")
                appendLine("brim_width=0")
                appendLine("raft_layers=2")
                appendLine("skirt_loops=0")
                appendLine("skirt_height=0")
            }
        }
    }

data class MaterialOption(
    val label: String,
    val profile: String,
    val colorHex: String?,
    val trayId: Int? = null,
    val canvasId: Int? = null,
) {
    val key: String
        get() =
            if (trayId != null) {
                "$profile|tray:$trayId|canvas:$canvasId"
            } else {
                "$profile|" + (colorHex ?: "")
            }
}

data class ConnectedPrinter(
    val id: String,
    val name: String,
    val model: String,
    val online: Boolean = true,
    val isLocal: Boolean = false,
    val ip: String? = null,
    val serial: String? = null,
    val cloudPrinter: CloudPrinter? = null,
    val lanPrinter: world.yemyat.slicepilot.cloud.LanPrintManager.DiscoveredPrinter? = null,
)

fun CloudPrinter.toConnectedPrinter(): ConnectedPrinter =
    ConnectedPrinter(
        id = this.id,
        name = this.name,
        model = this.model,
        online = this.online,
        isLocal = false,
        cloudPrinter = this,
    )

fun world.yemyat.slicepilot.cloud.LanPrintManager.DiscoveredPrinter.toConnectedPrinter(): ConnectedPrinter =
    ConnectedPrinter(
        id = this.serial.ifBlank { this.ip },
        name = this.name.ifBlank { this.model.ifBlank { "Centauri Carbon 2" } },
        model = this.model.ifBlank { "Centauri Carbon 2" },
        online = true,
        isLocal = true,
        ip = this.ip,
        serial = this.serial,
        lanPrinter = this,
    )

sealed class Screen {
    data object Home : Screen()

    data object Library : Screen()

    data object Printer : Screen()

    data object PrintSetup : Screen()

    data object Slice : Screen()

    data object Slicing : Screen()

    data object Preview : Screen()

    data object Printing : Screen()

    data object DeviceStatus : Screen()

    data object CameraFull : Screen()
}

/** Explicit, R8-safe screen name for GA4 `screen_view` reporting. */
val Screen.analyticsName: String
    get() =
        when (this) {
            Screen.Home -> "Home"
            Screen.Library -> "Files"
            Screen.Printer -> "Printer"
            Screen.PrintSetup -> "PrintSetup"
            Screen.Slice -> "Slice"
            Screen.Slicing -> "Slicing"
            Screen.Preview -> "Preview"
            Screen.Printing -> "Printing"
            Screen.DeviceStatus -> "DeviceStatus"
            Screen.CameraFull -> "CameraFull"
        }

/** What a screen is called when another screen offers to go back to it. */
val Screen.backLabel: String
    get() =
        when (this) {
            Screen.Library -> "Files"
            Screen.Printer -> "Printer"
            Screen.PrintSetup -> "print setup"
            Screen.Slice -> "slice"
            Screen.Home -> "home"
            else -> "back"
        }

/** The Files tab's two shelves: models the app kept, and pictures it took. */
enum class LibraryTab(
    val label: String,
) {
    MODELS("Models"),
    GCODE("G-code"),
    PHOTOS("Photos"),
}

