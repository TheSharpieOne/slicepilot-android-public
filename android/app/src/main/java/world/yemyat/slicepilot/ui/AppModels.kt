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
    /** Custom slicer nozzle temperature override (°C); null = filament profile default. */
    val nozzleTemp: Int? = null,
    /** Custom slicer bed temperature override (°C; 0 = unheated); null = filament profile default. */
    val bedTemp: Int? = null,
    /**
     * Scales every colour-change purge (`flush_multiplier`); null = the computed volumes as-is (1.0).
     * On CC2 the M6211 purge length is flush volume x multiplier, so this is the knob for dark
     * pigment bleeding into a lighter colour after a swap (public issue #4).
     */
    val flushMultiplier: Float? = null,
    /**
     * Per-pair flush volume edits in mm³, keyed by [flushPairKey] (from colour -> to colour), so a
     * tuned black -> yellow value follows those spools to the next model. Pairs not in the map use
     * the computed volume; the multiplier still applies on top.
     */
    val flushPairs: Map<String, Int> = emptyMap(),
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

internal const val NOZZLE_TEMP_MIN = 150
internal const val NOZZLE_TEMP_MAX = 320
internal const val LIVE_NOZZLE_TEMP_MAX = 320
internal const val BED_TEMP_MIN = 0
internal const val BED_TEMP_MAX = 120

/**
 * Emit libslic3r per-filament temperature overrides repeated for every active filament slot so
 * multi-colour vectors keep their expected length and every plate type honors a custom bed temp.
 */
internal fun buildTemperatureOverrides(
    nozzleTemp: Int?,
    bedTemp: Int?,
    filamentCount: Int = 1,
): String {
    if (nozzleTemp == null && bedTemp == null) return ""
    val count = filamentCount.coerceAtLeast(1)
    return buildString {
        nozzleTemp?.let { raw ->
            val clamped = raw.coerceIn(NOZZLE_TEMP_MIN, NOZZLE_TEMP_MAX)
            val vec = List(count) { clamped }.joinToString(",")
            appendLine("nozzle_temperature=$vec")
            appendLine("nozzle_temperature_initial_layer=$vec")
        }
        bedTemp?.let { raw ->
            val clamped = raw.coerceIn(BED_TEMP_MIN, BED_TEMP_MAX)
            val vec = List(count) { clamped }.joinToString(",")
            appendLine("textured_plate_temp=$vec")
            appendLine("textured_plate_temp_initial_layer=$vec")
            appendLine("hot_plate_temp=$vec")
            appendLine("hot_plate_temp_initial_layer=$vec")
            appendLine("cool_plate_temp=$vec")
            appendLine("cool_plate_temp_initial_layer=$vec")
            appendLine("eng_plate_temp=$vec")
            appendLine("eng_plate_temp_initial_layer=$vec")
        }
    }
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

/** The multiplier ladder the Advanced settings stepper walks (1.0 = computed volumes). */
internal val FlushMultipliers = listOf(1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)

/**
 * INI override for the flush multiplier. Empty unless the slice swaps filament and the user raised
 * the multiplier above 1.0. Formatted with [java.util.Locale.US]: a German-locale "1,5" would not
 * parse as a ConfigOptionFloats value.
 */
internal fun buildFlushOverrides(
    multiplier: Float?,
    swapsFilament: Boolean,
): String {
    if (!swapsFilament || multiplier == null || multiplier <= 1.0f) return ""
    val clamped = multiplier.coerceAtMost(FlushMultipliers.last())
    return String.format(java.util.Locale.US, "flush_multiplier=%.2f\n", clamped)
}

/** Upper bound for an edited pair; libslic3r clamps flush volumes to 20000 mm³ as well. */
internal const val MAX_FLUSH_VOLUME = 20000

/** Key for one edited flush pair: canonical `#RRGGBB>#RRGGBB`, or null for an unreadable colour. */
internal fun flushPairKey(
    fromHex: String,
    toHex: String,
): String? {
    val from = MultiColourMapping.normalizeHex(fromHex) ?: return null
    val to = MultiColourMapping.normalizeHex(toHex) ?: return null
    return "$from>$to"
}

/** Reads the persisted `cfg_flush_pairs` JSON object; anything unreadable is dropped. */
internal fun decodeFlushPairs(raw: String?): Map<String, Int> {
    if (raw.isNullOrBlank()) return emptyMap()
    return runCatching {
        val json = org.json.JSONObject(raw)
        json.keys().asSequence().mapNotNull { key ->
            val v = json.optInt(key, -1)
            if (v >= 0 && key.contains('>')) key to v.coerceAtMost(MAX_FLUSH_VOLUME) else null
        }.toMap()
    }.getOrDefault(emptyMap())
}

/**
 * The filaments a slice swaps between, in slice order (index = tool), as the flush editor and the
 * slice both see them. [colours] are the exact strings written to `filament_colour`.
 */
data class FlushSwapSet(
    val printer: String,
    val presets: List<String>,
    val colours: List<String>,
)

enum class PrimeTowerFitStatus {
    Ok,
    WillShift,
    NoRoom,
}

data class PrimeTowerFit(
    val status: PrimeTowerFitStatus,
    val shiftDx: Float = 0f,
    val shiftDy: Float = 0f,
    val towerW: Float = 0f,
    val towerD: Float = 0f,
)

/**
 * `flush_volumes_matrix` override carrying only the user's edited pairs: one row-major n x n block
 * for [colours] with -1 for every cell the engine should compute itself (the native side fills
 * those and applies an edited cell to every nozzle). Empty when no edited pair is in this slice.
 */
internal fun buildFlushMatrixOverride(
    colours: List<String>,
    pairs: Map<String, Int>,
): String {
    if (colours.size < 2 || pairs.isEmpty()) return ""
    var edited = 0
    val cells =
        colours.indices.flatMap { r ->
            colours.indices.map { c ->
                val v = if (r == c) null else flushPairKey(colours[r], colours[c])?.let(pairs::get)
                if (v != null) edited++
                v?.coerceIn(0, MAX_FLUSH_VOLUME) ?: -1
            }
        }
    return if (edited == 0) "" else "flush_volumes_matrix=${cells.joinToString(",")}\n"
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
    /**
     * The material type of a spool the printer reported (null for a plain preset from the list).
     * Such a spool's [profile] is only a guess from that type, so Print setup offers a Filament
     * profile row to swap it - "PETG" covers Rapid PETG, PETG HF, PETG PRO, ...
     */
    val spoolType: String? = null,
) {
    /** Identifies the spool, not the preset, so picking another profile keeps the selection. */
    val key: String
        get() =
            when {
                trayId != null -> "tray:$trayId|canvas:$canvasId"
                spoolType != null -> "spool|" + (colorHex ?: "")
                else -> "$profile|" + (colorHex ?: "")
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
    val cloudProvider: world.yemyat.slicepilot.cloud.CloudProvider = world.yemyat.slicepilot.cloud.CloudProvider.ELEGOO,
) {
    val isBambuCloud: Boolean
        get() =
            !isLocal &&
                (cloudProvider == world.yemyat.slicepilot.cloud.CloudProvider.BAMBU ||
                    cloudPrinter?.provider == world.yemyat.slicepilot.cloud.CloudProvider.BAMBU)
}

fun CloudPrinter.toConnectedPrinter(): ConnectedPrinter =
    ConnectedPrinter(
        id = this.id,
        name = this.name,
        model = this.model,
        online = this.online,
        isLocal = false,
        serial = this.id,
        cloudPrinter = this,
        cloudProvider = this.provider,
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

