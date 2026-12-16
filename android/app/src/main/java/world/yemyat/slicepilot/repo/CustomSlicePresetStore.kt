package world.yemyat.slicepilot.repo

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import world.yemyat.slicepilot.ui.SliceConfig
import java.util.UUID

/**
 * A user-saved named print-settings preset capturing the per-print slicer overrides from
 * [SliceConfig] without tying them to a specific printer, filament, or Canvas/AMS spool.
 */
data class CustomSlicePreset(
    val id: String,
    val name: String,
    val createdAt: Long,
    val supportEnabled: Boolean = false,
    val supportStyle: String = "grid",
    val supportOnPlateOnly: Boolean = false,
    val supportInterfaceOnly: Boolean = true,
    val supportThresholdAngle: Int? = null,
    val supportZDistance: Float? = null,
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
    val wallSpeed: Int? = null,
    val infillSpeed: Int? = null,
    val travelSpeed: Int? = null,
    val nozzleTemp: Int? = null,
    val bedTemp: Int? = null,
) {
    /** Applies this preset's overrides onto [base], preserving machine/filament/spool selection. */
    fun applyTo(base: SliceConfig): SliceConfig =
        base.copy(
            supportEnabled = supportEnabled,
            supportStyle = supportStyle,
            supportOnPlateOnly = supportOnPlateOnly,
            supportInterfaceOnly = supportInterfaceOnly,
            supportThresholdAngle = supportThresholdAngle,
            supportZDistance = supportZDistance,
            layerHeight = layerHeight,
            wallLoops = wallLoops,
            topShellLayers = topShellLayers,
            bottomShellLayers = bottomShellLayers,
            infillDensity = infillDensity,
            infillPattern = infillPattern,
            adhesion = adhesion,
            brimWidth = brimWidth,
            seamPosition = seamPosition,
            ironing = ironing,
            wallSpeed = wallSpeed,
            infillSpeed = infillSpeed,
            travelSpeed = travelSpeed,
            nozzleTemp = nozzleTemp,
            bedTemp = bedTemp,
        )

    /** True when [config] currently matches every override saved in this preset. */
    fun matches(config: SliceConfig): Boolean =
        config.supportEnabled == supportEnabled &&
            config.supportStyle == supportStyle &&
            config.supportOnPlateOnly == supportOnPlateOnly &&
            config.supportInterfaceOnly == supportInterfaceOnly &&
            config.supportThresholdAngle == supportThresholdAngle &&
            config.supportZDistance == supportZDistance &&
            config.layerHeight == layerHeight &&
            config.wallLoops == wallLoops &&
            config.topShellLayers == topShellLayers &&
            config.bottomShellLayers == bottomShellLayers &&
            config.infillDensity == infillDensity &&
            config.infillPattern == infillPattern &&
            config.adhesion == adhesion &&
            config.brimWidth == brimWidth &&
            config.seamPosition == seamPosition &&
            config.ironing == ironing &&
            config.wallSpeed == wallSpeed &&
            config.infillSpeed == infillSpeed &&
            config.travelSpeed == travelSpeed &&
            config.nozzleTemp == nozzleTemp &&
            config.bedTemp == bedTemp

    companion object {
        fun fromConfig(
            name: String,
            config: SliceConfig,
            id: String = UUID.randomUUID().toString(),
            createdAt: Long = System.currentTimeMillis(),
        ): CustomSlicePreset =
            CustomSlicePreset(
                id = id,
                name = name.trim(),
                createdAt = createdAt,
                supportEnabled = config.supportEnabled,
                supportStyle = config.supportStyle,
                supportOnPlateOnly = config.supportOnPlateOnly,
                supportInterfaceOnly = config.supportInterfaceOnly,
                supportThresholdAngle = config.supportThresholdAngle,
                supportZDistance = config.supportZDistance,
                layerHeight = config.layerHeight,
                wallLoops = config.wallLoops,
                topShellLayers = config.topShellLayers,
                bottomShellLayers = config.bottomShellLayers,
                infillDensity = config.infillDensity,
                infillPattern = config.infillPattern,
                adhesion = config.adhesion,
                brimWidth = config.brimWidth,
                seamPosition = config.seamPosition,
                ironing = config.ironing,
                wallSpeed = config.wallSpeed,
                infillSpeed = config.infillSpeed,
                travelSpeed = config.travelSpeed,
                nozzleTemp = config.nozzleTemp,
                bedTemp = config.bedTemp,
            )
    }
}

class CustomSlicePresetStore(
    private val prefs: SharedPreferences,
) {
    private val _presets = MutableStateFlow(decode(prefs.getString(PREFS_KEY, null)))
    val presets: StateFlow<List<CustomSlicePreset>> = _presets.asStateFlow()

    /**
     * Saves [config] under [name] (updating any existing preset with the same case-insensitive name).
     * Returns null when [name] is blank.
     */
    fun save(
        name: String,
        config: SliceConfig,
    ): CustomSlicePreset? {
        val clean = name.trim().take(MAX_NAME_LENGTH)
        if (clean.isEmpty()) return null
        val existing = _presets.value.firstOrNull { it.name.equals(clean, ignoreCase = true) }
        val entry =
            CustomSlicePreset.fromConfig(
                name = clean,
                config = config,
                id = existing?.id ?: UUID.randomUUID().toString(),
            )
        val updated =
            (listOf(entry) + _presets.value.filterNot { it.id == entry.id })
                .take(MAX_PRESETS)
        _presets.value = updated
        prefs.edit().putString(PREFS_KEY, encode(updated)).apply()
        return entry
    }

    fun delete(id: String) {
        val updated = _presets.value.filterNot { it.id == id }
        if (updated.size == _presets.value.size) return
        _presets.value = updated
        prefs.edit().putString(PREFS_KEY, encode(updated)).apply()
    }

    companion object {
        const val PREFS_KEY = "custom_slice_presets_v1"
        const val MAX_PRESETS = 20
        const val MAX_NAME_LENGTH = 40

        fun encode(list: List<CustomSlicePreset>): String {
            val arr = JSONArray()
            for (p in list) {
                val o =
                    JSONObject()
                        .put("id", p.id)
                        .put("name", p.name)
                        .put("createdAt", p.createdAt)
                        .put("supportEnabled", p.supportEnabled)
                        .put("supportStyle", p.supportStyle)
                        .put("supportOnPlateOnly", p.supportOnPlateOnly)
                        .put("supportInterfaceOnly", p.supportInterfaceOnly)
                        .put("adhesion", p.adhesion)
                        .put("seamPosition", p.seamPosition)
                        .put("ironing", p.ironing)
                p.supportThresholdAngle?.let { o.put("supportThresholdAngle", it) }
                p.supportZDistance?.let { o.put("supportZDistance", it.toDouble()) }
                p.layerHeight?.let { o.put("layerHeight", it.toDouble()) }
                p.wallLoops?.let { o.put("wallLoops", it) }
                p.topShellLayers?.let { o.put("topShellLayers", it) }
                p.bottomShellLayers?.let { o.put("bottomShellLayers", it) }
                p.infillDensity?.let { o.put("infillDensity", it) }
                p.infillPattern?.let { o.put("infillPattern", it) }
                p.brimWidth?.let { o.put("brimWidth", it) }
                p.wallSpeed?.let { o.put("wallSpeed", it) }
                p.infillSpeed?.let { o.put("infillSpeed", it) }
                p.travelSpeed?.let { o.put("travelSpeed", it) }
                p.nozzleTemp?.let { o.put("nozzleTemp", it) }
                p.bedTemp?.let { o.put("bedTemp", it) }
                arr.put(o)
            }
            return arr.toString()
        }

        fun decode(raw: String?): List<CustomSlicePreset> {
            if (raw.isNullOrBlank()) return emptyList()
            return try {
                val arr = JSONArray(raw)
                val out = ArrayList<CustomSlicePreset>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "").trim()
                    val name = o.optString("name", "").trim()
                    if (id.isEmpty() || name.isEmpty()) continue
                    out.add(
                        CustomSlicePreset(
                            id = id,
                            name = name,
                            createdAt = o.optLong("createdAt", 0L),
                            supportEnabled = o.optBoolean("supportEnabled", false),
                            supportStyle = o.optString("supportStyle", "grid").ifBlank { "grid" },
                            supportOnPlateOnly = o.optBoolean("supportOnPlateOnly", false),
                            supportInterfaceOnly = o.optBoolean("supportInterfaceOnly", true),
                            supportThresholdAngle = o.optIntOrNull("supportThresholdAngle"),
                            supportZDistance = o.optFloatOrNull("supportZDistance"),
                            layerHeight = o.optFloatOrNull("layerHeight"),
                            wallLoops = o.optIntOrNull("wallLoops"),
                            topShellLayers = o.optIntOrNull("topShellLayers"),
                            bottomShellLayers = o.optIntOrNull("bottomShellLayers"),
                            infillDensity = o.optIntOrNull("infillDensity"),
                            infillPattern = o.optStringOrNull("infillPattern"),
                            adhesion = o.optString("adhesion", "auto").ifBlank { "auto" },
                            brimWidth = o.optIntOrNull("brimWidth"),
                            seamPosition = o.optString("seamPosition", "aligned").ifBlank { "aligned" },
                            ironing = o.optBoolean("ironing", false),
                            wallSpeed = o.optIntOrNull("wallSpeed"),
                            infillSpeed = o.optIntOrNull("infillSpeed"),
                            travelSpeed = o.optIntOrNull("travelSpeed"),
                            nozzleTemp = o.optIntOrNull("nozzleTemp"),
                            bedTemp = o.optIntOrNull("bedTemp"),
                        ),
                    )
                }
                out.take(MAX_PRESETS)
            } catch (_: Exception) {
                emptyList()
            }
        }

        private fun JSONObject.optIntOrNull(key: String): Int? =
            if (has(key) && !isNull(key)) optInt(key) else null

        private fun JSONObject.optFloatOrNull(key: String): Float? =
            if (has(key) && !isNull(key)) {
                optDouble(key).toFloat().takeIf { it.isFinite() }
            } else {
                null
            }

        private fun JSONObject.optStringOrNull(key: String): String? =
            if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotBlank() } else null
    }
}
