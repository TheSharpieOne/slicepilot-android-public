package world.yemyat.slicepilot.model

import android.content.Context
import android.content.res.AssetManager
import org.json.JSONObject

/**
 * Reads machine metadata (bed build volume & extruder/multi-material count) across ALL bundled
 * vendor directories under `assets/profiles/<vendor>/machine/`, resolving OrcaSlicer `inherits`
 * chains so multi-vendor profiles (Snapmaker, Bambu Lab, Creality, Prusa, FlashForge, Anycubic,
 * Voron, Qidi, Custom, Elegoo) all report accurate dimensions and tool counts.
 */
object BundledProfileCatalog {
    data class MachineMetadata(
        val minX: Float,
        val minY: Float,
        val maxX: Float,
        val maxY: Float,
        val height: Float,
        val extruderCount: Int,
    ) {
        val volume: Triple<Float, Float, Float>?
            get() =
                if (maxX > minX && maxY > minY && height > 0f) {
                    Triple(maxX - minX, maxY - minY, height)
                } else {
                    null
                }
    }

    @Volatile
    private var cachedMetadata: Map<String, MachineMetadata>? = null

    fun printVolumeFor(
        context: Context,
        profileName: String,
    ): Triple<Float, Float, Float>? {
        if (profileName.isBlank()) return null
        return loadMetadata(context)[normalizeKey(profileName)]?.volume
    }

    fun extruderCountFor(
        context: Context,
        profileName: String,
    ): Int {
        if (profileName.isBlank()) return 1
        return loadMetadata(context)[normalizeKey(profileName)]?.extruderCount ?: 1
    }

    private fun loadMetadata(context: Context): Map<String, MachineMetadata> {
        cachedMetadata?.let { return it }
        synchronized(this) {
            cachedMetadata?.let { return it }
            val loaded = parseFromAssets(context.assets)
            cachedMetadata = loaded
            return loaded
        }
    }

    private fun parseFromAssets(assets: AssetManager): Map<String, MachineMetadata> {
        val result = mutableMapOf<String, MachineMetadata>()
        val topEntries = runCatching { assets.list("profiles") }.getOrNull() ?: return result
        for (entry in topEntries) {
            if (entry.endsWith(".json", ignoreCase = true)) continue
            val machineRoot = "profiles/$entry/machine"
            val rawJsons = mutableMapOf<String, String>()
            collectJsonFiles(assets, machineRoot, rawJsons)
            if (rawJsons.isNotEmpty()) {
                result.putAll(parseVendorMachineJsons(rawJsons))
            }
        }
        return result
    }

    private fun collectJsonFiles(
        assets: AssetManager,
        dirPath: String,
        out: MutableMap<String, String>,
    ) {
        val children = runCatching { assets.list(dirPath) }.getOrNull() ?: return
        for (child in children) {
            val childPath = "$dirPath/$child"
            if (child.endsWith(".json", ignoreCase = true)) {
                runCatching {
                    assets.open(childPath).bufferedReader().use { it.readText() }
                }.getOrNull()?.let { text -> out[childPath] = text }
            } else {
                collectJsonFiles(assets, childPath, out)
            }
        }
    }

    /**
     * Pure-JVM parser for a single vendor's machine JSON files (keyed by path/filename -> raw JSON).
     * Resolves `inherits` chains within that vendor so child profiles inherit `printable_area`,
     * `printable_height`, `nozzle_diameter`, `single_extruder_multi_material`, and `support_mms`.
     */
    fun parseVendorMachineJsons(rawFiles: Map<String, String>): Map<String, MachineMetadata> {
        val byName = mutableMapOf<String, JSONObject>()
        for ((_, text) in rawFiles) {
            val obj = runCatching { JSONObject(text) }.getOrNull() ?: continue
            val name = obj.optString("name", "").trim()
            if (name.isNotEmpty()) {
                byName[name] = obj
            }
        }

        fun resolveOpt(
            name: String,
            key: String,
            depth: Int = 0,
        ): Any? {
            if (depth > 12) return null
            val obj = byName[name] ?: return null
            if (obj.has(key) && !obj.isNull(key)) return obj.get(key)
            val parent = obj.optString("inherits", "").trim()
            return if (parent.isNotEmpty()) resolveOpt(parent, key, depth + 1) else null
        }

        val out = mutableMapOf<String, MachineMetadata>()
        for ((name, _) in byName) {
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE

            val area = resolveOpt(name, "printable_area") as? org.json.JSONArray
            if (area != null) {
                for (i in 0 until area.length()) {
                    val parts = area.optString(i, "").split("x", "X")
                    if (parts.size != 2) continue
                    val x = parts[0].trim().toFloatOrNull() ?: continue
                    val y = parts[1].trim().toFloatOrNull() ?: continue
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
            val heightVal = resolveOpt(name, "printable_height")
            val height = heightVal?.toString()?.toFloatOrNull() ?: 0f

            val singleMulti =
                resolveOpt(name, "single_extruder_multi_material")?.toString()?.trim() == "1" ||
                    resolveOpt(name, "support_mms")?.toString()?.trim() == "1"
            val nozzles = resolveOpt(name, "nozzle_diameter") as? org.json.JSONArray
            val nozzleCount = nozzles?.length() ?: 1
            val extruders =
                when {
                    nozzleCount > 1 -> nozzleCount
                    singleMulti -> 4
                    else -> 1
                }

            val hasBounds = maxX > minX && maxY > minY && height > 0f
            out[normalizeKey(name)] =
                MachineMetadata(
                    minX = if (hasBounds) minX else 0f,
                    minY = if (hasBounds) minY else 0f,
                    maxX = if (hasBounds) maxX else 0f,
                    maxY = if (hasBounds) maxY else 0f,
                    height = if (hasBounds) height else 0f,
                    extruderCount = extruders,
                )
        }
        return out
    }

    private fun normalizeKey(name: String): String = name.trim().lowercase()
}
