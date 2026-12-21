package world.yemyat.slicepilot.model

import world.yemyat.slicepilot.AppStrings
import world.yemyat.slicepilot.R
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * One build plate defined inside a multi-plate Bambu Studio / OrcaSlicer / ElegooSlicer `.3mf`
 * project (`Metadata/model_settings.config`).
 */
data class ThreeMFPlate(
    /** 1-based plate id (`plater_id`) as authored in the 3MF project. */
    val id: Int,
    /** Human-readable plate title (`plater_name`, or `"Plate <id>"` when blank). */
    val name: String,
    /** 0-based indices into [MeshData.parts] belonging to this plate. */
    val partIndices: Set<Int>,
)

/**
 * Reads multi-plate definitions from Bambu Studio / OrcaSlicer / ElegooSlicer `.3mf` archives.
 *
 * Maps each `<plate>`'s `<model_instance>` `(object_id, instance_id)` entries in
 * `Metadata/model_settings.config` onto the exact 0-based part indices emitted by
 * [ThreeMFParser] and native `preview_parse.cpp` (which both follow the file order of printable
 * `<build><item>` elements in the root `.model`).
 *
 * Returns an empty list for single-plate files, non-3MF files, or archives without usable
 * multi-plate metadata so single-plate flows remain untouched.
 */
object ThreeMFPlateReader {
    private const val MODEL_SETTINGS_CONFIG = "Metadata/model_settings.config"

    private data class RawPlate(
        val id: Int,
        val name: String,
        val instances: List<Pair<Int, Int>>,
    )

    private fun newPullParser(): XmlPullParser =
        try {
            Xml.newPullParser()
        } catch (_: Throwable) {
            XmlPullParserFactory.newInstance().newPullParser()
        }

    fun read(
        file: File,
        expectedPartCount: Int,
    ): List<ThreeMFPlate> {
        if (expectedPartCount < 2 || !file.name.endsWith(".3mf", ignoreCase = true) || !file.isFile) {
            return emptyList()
        }
        return try {
            ZipFile(file).use { zip ->
                val settingsEntry = findEntry(zip, MODEL_SETTINGS_CONFIG) ?: return emptyList()
                val rootEntry = findRootModelEntry(zip) ?: return emptyList()
                val buildObjectIds =
                    zip.getInputStream(rootEntry).use { parseBuildItemObjectIds(it) }
                if (buildObjectIds.size != expectedPartCount) return emptyList()

                val rawPlates =
                    zip.getInputStream(settingsEntry).use { parseModelSettingsXml(it) }
                resolvePlates(buildObjectIds, rawPlates)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Resolves [rawPlates] against the ordered printable `<build><item objectid="..."/>` list.
     * Each duplicate `objectid` in `<build>` increments its 0-based `instance_id`.
     */
    private fun resolvePlates(
        buildObjectIds: List<Int>,
        rawPlates: List<RawPlate>,
    ): List<ThreeMFPlate> {
        if (rawPlates.size < 2) return emptyList()

        // Map (objectId, instanceIdx) -> partIndex, plus ordered indices per objectId as fallback.
        val byObjAndInstance = HashMap<Pair<Int, Int>, Int>()
        val byObj = HashMap<Int, MutableList<Int>>()
        val counts = HashMap<Int, Int>()
        for ((partIndex, oid) in buildObjectIds.withIndex()) {
            val inst = counts.getOrDefault(oid, 0)
            counts[oid] = inst + 1
            byObjAndInstance[oid to inst] = partIndex
            byObj.getOrPut(oid) { mutableListOf() }.add(partIndex)
        }

        val claimed = HashSet<Int>()
        val resolved = ArrayList<ThreeMFPlate>(rawPlates.size)
        for (raw in rawPlates) {
            val indices = LinkedHashSet<Int>()
            for ((oid, instId) in raw.instances) {
                val exact = byObjAndInstance[oid to instId]
                val picked =
                    when {
                        exact != null && exact !in claimed -> exact
                        else -> byObj[oid]?.firstOrNull { it !in claimed }
                    }
                if (picked != null) {
                    claimed.add(picked)
                    indices.add(picked)
                }
            }
            if (indices.isNotEmpty()) {
                val label = raw.name.trim().ifEmpty { AppStrings.get(R.string.sys_plate_n, raw.id) }
                resolved.add(ThreeMFPlate(id = raw.id, name = label, partIndices = indices))
            }
        }
        return if (resolved.size >= 2) resolved else emptyList()
    }

    /** Parses printable `<build><item objectid="..."/>` elements in exact file order. */
    internal fun parseBuildItemObjectIds(ins: InputStream): List<Int> {
        val all = ArrayList<Pair<Int, Boolean>>()
        val p = newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(stripUtf8Bom(ins), null)
        var inBuild = false
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (localName(p.name)) {
                        "build" -> inBuild = true
                        "item" -> {
                            if (inBuild) {
                                val oid = attr(p, "objectid")?.toIntOrNull()
                                if (oid != null) {
                                    val printable = attr(p, "printable") != "0"
                                    all.add(oid to printable)
                                }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (localName(p.name) == "build") inBuild = false
                }
            }
            event = p.next()
        }
        val printableOnly = all.filter { it.second }.map { it.first }
        return printableOnly.ifEmpty { all.map { it.first } }
    }

    /** Parses `<plate>` blocks and their `<model_instance>` metadata from `Metadata/model_settings.config`. */
    internal fun parseModelSettingsPlatesForTest(ins: InputStream): List<Triple<Int, String, List<Pair<Int, Int>>>> =
        parseModelSettingsXml(ins).map { Triple(it.id, it.name, it.instances) }

    private fun parseModelSettingsXml(ins: InputStream): List<RawPlate> {
        val plates = ArrayList<RawPlate>()
        val p = newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(stripUtf8Bom(ins), null)

        var inPlate = false
        var inInstance = false
        var plateId = 0
        var plateName = ""
        var instances = ArrayList<Pair<Int, Int>>()
        var curObjId: Int? = null
        var curInstId: Int? = null
        var nextAutoId = 1

        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (localName(p.name)) {
                        "plate" -> {
                            inPlate = true
                            inInstance = false
                            plateId = 0
                            plateName = ""
                            instances = ArrayList()
                        }
                        "model_instance" -> {
                            if (inPlate) {
                                inInstance = true
                                curObjId = null
                                curInstId = null
                            }
                        }
                        "metadata" -> {
                            if (inPlate) {
                                val key = attr(p, "key").orEmpty()
                                val value = attr(p, "value").orEmpty()
                                if (inInstance) {
                                    when (key) {
                                        "object_id" -> curObjId = value.toIntOrNull()
                                        "instance_id" -> curInstId = value.toIntOrNull()
                                    }
                                } else {
                                    when (key) {
                                        "plater_id" -> plateId = value.toIntOrNull() ?: plateId
                                        "plater_name" -> if (value.isNotBlank()) plateName = value.trim()
                                    }
                                }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (localName(p.name)) {
                        "model_instance" -> {
                            if (inPlate && inInstance) {
                                val oid = curObjId
                                if (oid != null) {
                                    instances.add(oid to (curInstId ?: 0))
                                }
                                inInstance = false
                            }
                        }
                        "plate" -> {
                            if (inPlate) {
                                val resolvedId = if (plateId > 0) plateId else nextAutoId
                                nextAutoId = maxOf(nextAutoId + 1, resolvedId + 1)
                                if (instances.isNotEmpty()) {
                                    plates.add(RawPlate(resolvedId, plateName, instances))
                                }
                                inPlate = false
                                inInstance = false
                            }
                        }
                    }
                }
            }
            event = p.next()
        }
        return plates.sortedBy { it.id }
    }

    private fun findRootModelEntry(zip: ZipFile): ZipEntry? {
        findEntry(zip, "_rels/.rels")?.let { rels ->
            try {
                val p = newPullParser()
                p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                zip.getInputStream(rels).use { ins ->
                    p.setInput(stripUtf8Bom(ins), null)
                    var event = p.eventType
                    while (event != XmlPullParser.END_DOCUMENT) {
                        if (event == XmlPullParser.START_TAG && localName(p.name) == "Relationship") {
                            val type = attr(p, "Type").orEmpty()
                            val target = attr(p, "Target")
                            if (target != null && (type.endsWith("/3dmodel") || target.endsWith(".model", ignoreCase = true))) {
                                findEntry(zip, target)?.let { return it }
                            }
                        }
                        event = p.next()
                    }
                }
            } catch (_: Exception) {
            }
        }
        findEntry(zip, "3D/3dmodel.model")?.let { return it }
        return zip.entries().asSequence().firstOrNull { it.name.endsWith(".model", ignoreCase = true) }
    }

    private fun findEntry(
        zip: ZipFile,
        path: String,
    ): ZipEntry? {
        val norm = ThreeMFParser.normalizePath(path)
        zip.getEntry(norm)?.let { return it }
        zip.getEntry("/$norm")?.let { return it }
        return zip.entries().asSequence().firstOrNull {
            ThreeMFParser.normalizePath(it.name).equals(norm, ignoreCase = true)
        }
    }

    private fun stripUtf8Bom(ins: InputStream): BufferedInputStream {
        val bis = if (ins is BufferedInputStream) ins else BufferedInputStream(ins)
        bis.mark(3)
        val b0 = bis.read()
        val b1 = bis.read()
        val b2 = bis.read()
        if (!(b0 == 0xEF && b1 == 0xBB && b2 == 0xBF)) bis.reset()
        return bis
    }

    private fun localName(raw: String?): String = raw?.substringAfter(':') ?: ""

    private fun attr(
        p: XmlPullParser,
        name: String,
    ): String? {
        for (i in 0 until p.attributeCount) {
            if (localName(p.getAttributeName(i)) == name) return p.getAttributeValue(i)
        }
        return null
    }
}
