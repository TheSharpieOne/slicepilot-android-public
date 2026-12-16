package world.yemyat.slicepilot.model

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PrinterProfileMatcherTest {
    private fun profilesDir(): File {
        val candidates =
            listOf(
                File("src/main/assets/profiles"),
                File("app/src/main/assets/profiles"),
                File("android/app/src/main/assets/profiles"),
            )
        return candidates.first { it.isDirectory }
    }

    private fun loadBundledMachineCatalog(): List<String> {
        val root = profilesDir()
        val machines = mutableListOf<String>()
        root.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.sortedBy { it.name }
            ?.forEach { idxFile ->
                val vendor = idxFile.name.removeSuffix(".json")
                if (vendor == "OrcaFilamentLibrary") return@forEach
                val idx = JSONObject(idxFile.readText())
                val list = idx.optJSONArray("machine_list") ?: return@forEach
                for (i in 0 until list.length()) {
                    val entry = list.getJSONObject(i)
                    val sub = File(File(root, vendor), entry.getString("sub_path"))
                    val preset = JSONObject(sub.readText())
                    if (preset.optString("instantiation") == "true") {
                        machines.add(preset.optString("name", entry.getString("name")))
                    }
                }
            }
        return machines
    }

    @Test
    fun allBundledVendorProfilesPassPresetBundleInvariants() {
        val root = profilesDir()
        val vendorFiles = root.listFiles { f -> f.isFile && f.name.endsWith(".json") }?.sortedBy { it.name }.orEmpty()
        val vendorNames = vendorFiles.map { it.name.removeSuffix(".json") }.toSet()

        for (expected in listOf("Elegoo", "Snapmaker", "BBL", "Creality", "Prusa", "Flashforge", "Anycubic", "Voron", "Qidi", "Custom", "OrcaFilamentLibrary")) {
            assertTrue("Expected bundled vendor $expected", expected in vendorNames)
        }

        // Load OrcaFilamentLibrary first (mirrors PresetBundle.cpp)
        val libSeen = mutableMapOf<String, JSONObject>()
        val libFilIds = mutableMapOf<String, String>()
        val globalInst =
            mapOf(
                "machine" to mutableMapOf<String, String>(),
                "process" to mutableMapOf<String, String>(),
                "filament" to mutableMapOf<String, String>(),
            )

        val libIdx = JSONObject(File(root, "OrcaFilamentLibrary.json").readText())
        val libFils = libIdx.getJSONArray("filament_list")
        for (i in 0 until libFils.length()) {
            val item = libFils.getJSONObject(i)
            val f = File(File(root, "OrcaFilamentLibrary"), item.getString("sub_path"))
            assertTrue("Missing OrcaFilamentLibrary sub_path ${item.getString("sub_path")}", f.isFile)
            val d = JSONObject(f.readText())
            val name = d.optString("name", item.getString("name"))
            val inh = d.optString("inherits", "")
            if (inh.isNotEmpty()) {
                assertTrue("OrcaFilamentLibrary $name missing parent $inh", inh in libSeen)
            }
            val fid = d.optString("filament_id", "").ifEmpty { libFilIds[inh].orEmpty() }
            libSeen[name] = d
            if (fid.isNotEmpty()) libFilIds[name] = fid
            if (d.optString("instantiation") == "true") {
                assertTrue("OrcaFilamentLibrary $name missing filament_id", fid.isNotEmpty())
                globalInst["filament"]!![name] = "OrcaFilamentLibrary"
            }
        }

        for (idxFile in vendorFiles) {
            val vendor = idxFile.name.removeSuffix(".json")
            if (vendor == "OrcaFilamentLibrary") continue
            val vDir = File(root, vendor)
            val idx = JSONObject(idxFile.readText())

            val models = mutableMapOf<String, Set<String>>()
            val modelArr = idx.optJSONArray("machine_model_list")
            if (modelArr != null) {
                for (i in 0 until modelArr.length()) {
                    val m = modelArr.getJSONObject(i)
                    val mf = File(vDir, m.getString("sub_path"))
                    assertTrue("$vendor missing model ${m.getString("sub_path")}", mf.isFile)
                    val md = JSONObject(mf.readText())
                    val variants =
                        md.optString("nozzle_diameter", "")
                            .split(";")
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .toSet()
                    models[m.getString("name")] = variants
                }
            }

            for ((kind, key) in listOf("process" to "process_list", "filament" to "filament_list", "machine" to "machine_list")) {
                val arr = idx.optJSONArray(key) ?: continue
                val seen = mutableMapOf<String, MutableMap<String, Any?>>()
                val filIds = mutableMapOf<String, String>()
                for (i in 0 until arr.length()) {
                    val item = arr.getJSONObject(i)
                    val sf = File(vDir, item.getString("sub_path"))
                    assertTrue("$vendor $kind missing ${item.getString("sub_path")}", sf.isFile)
                    val d = JSONObject(sf.readText())
                    val name = d.optString("name", item.getString("name"))
                    val inst = d.optString("instantiation", "")
                    assertTrue("$vendor $kind $name invalid instantiation=$inst", inst == "true" || inst == "false")

                    val inh = d.optString("inherits", "")
                    val merged = mutableMapOf<String, Any?>()
                    if (inh.isNotEmpty()) {
                        val parent = seen[inh]
                        val inLib = kind == "filament" && inh in libSeen
                        assertTrue("$vendor $kind $name inherits missing/out-of-order '$inh'", parent != null || inLib)
                        if (parent != null) merged.putAll(parent)
                    }
                    val keys = d.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        merged[k] = d.get(k)
                    }
                    seen[name] = merged
                    val fid = d.optString("filament_id", "").ifEmpty { filIds[inh] ?: libFilIds[inh].orEmpty() }
                    if (fid.isNotEmpty()) filIds[name] = fid

                    if (inst == "true") {
                        val prev = globalInst[kind]!!.put(name, vendor)
                        assertEquals("Duplicate $kind '$name' across $prev and $vendor", null, prev)
                        if (kind == "filament") {
                            assertTrue("$vendor filament $name missing filament_id", fid.isNotEmpty())
                        }
                        if (kind == "machine") {
                            val pm = merged["printer_model"]?.toString().orEmpty()
                            val pv = merged["printer_variant"]?.toString().orEmpty()
                            assertTrue("$vendor machine $name unknown printer_model='$pm'", pm in models)
                            assertTrue("$vendor machine $name unknown variant='$pv' for $pm", pv in models[pm].orEmpty())
                        }
                    }
                }
            }
        }

        assertTrue("Expected >300 bundled machines", globalInst["machine"]!!.size > 300)
    }

    @Test
    fun bundledProfileCatalogParsesMultiVendorVolumesAndExtruderCounts() {
        val root = profilesDir()

        fun loadVendor(vendor: String): Map<String, BundledProfileCatalog.MachineMetadata> {
            val dir = File(root, "$vendor/machine")
            val jsons =
                dir
                    .walkTopDown()
                    .filter { it.isFile && it.extension.equals("json", ignoreCase = true) }
                    .associate { it.relativeTo(dir).path to it.readText() }
            return BundledProfileCatalog.parseVendorMachineJsons(jsons)
        }

        val snap = loadVendor("Snapmaker")
        val u1 = snap["snapmaker u1 (0.4 nozzle)"]
        assertNotNull("Snapmaker U1 metadata missing", u1)
        assertEquals(270f, u1!!.volume!!.first, 0.5f)
        assertEquals(270f, u1.volume!!.second, 0.5f)
        assertEquals(270.05f, u1.volume!!.third, 0.5f)
        assertEquals(4, u1.extruderCount)

        val bbl = loadVendor("BBL")
        val a1Mini = bbl["bambu lab a1 mini 0.4 nozzle"]
        assertNotNull(a1Mini)
        assertEquals(180f, a1Mini!!.volume!!.first, 0.5f)
        assertEquals(180f, a1Mini.volume!!.third, 0.5f)

        val creality = loadVendor("Creality")
        val k2Plus = creality["creality k2 plus 0.4 nozzle"]
        assertNotNull(k2Plus)
        assertEquals(350f, k2Plus!!.volume!!.first, 0.5f)
        assertEquals(350f, k2Plus.volume!!.third, 0.5f)

        val prusa = loadVendor("Prusa")
        val xl5t = prusa["prusa xl 5t 0.4 nozzle"]
        assertNotNull(xl5t)
        assertEquals(360f, xl5t!!.volume!!.first, 0.5f)
        assertEquals(5, xl5t.extruderCount)

        val elegoo = loadVendor("Elegoo")
        val cc2 = elegoo["elegoo centauri carbon 2 0.4 nozzle"]
        assertNotNull(cc2)
        assertEquals(256f, cc2!!.volume!!.first, 0.5f)
        assertEquals(4, cc2.extruderCount)
    }

    @Test
    fun snapmakerU1MatchesRealProfilesAndNozzles() {
        val catalog = loadBundledMachineCatalog()

        assertEquals(
            listOf("0.2", "0.4", "0.6", "0.8"),
            PrinterProfileMatcher.nozzleSizesFor("Snapmaker U1", catalog),
        )
        assertEquals(
            "Snapmaker U1 (0.4 nozzle)",
            PrinterProfileMatcher.findProfile("Snapmaker U1", "0.4", catalog),
        )
        assertEquals(
            "Snapmaker U1 (0.6 nozzle)",
            PrinterProfileMatcher.findProfile("Snapmaker U1", "0.6", catalog),
        )
        val opts = PrinterProfileMatcher.setupPrinterOptions("Snapmaker U1", catalog)
        assertTrue(opts.contains("Snapmaker U1 (0.4 nozzle)"))
        assertFalse("Snapmaker U1 must never fall back to Centauri Carbon 2", opts.any { it.contains("Centauri Carbon 2") })

        // Moonraker reporting generic model "Klipper (Moonraker)" with name "Snapmaker U1"
        assertEquals(
            "Snapmaker U1 (0.4 nozzle)",
            PrinterProfileMatcher.findProfile(
                model = "Klipper (Moonraker)",
                nozzle = "0.4",
                catalog = catalog,
                name = "Snapmaker U1",
                isKlipperProtocol = true,
            ),
        )
    }

    @Test
    fun genericKlipperAndUnknownPrintersAreNeverTrappedOnCentauriCarbon2() {
        val catalog = loadBundledMachineCatalog()

        val klipperDefault =
            PrinterProfileMatcher.findProfile(
                model = "Klipper (Moonraker)",
                nozzle = "0.4",
                catalog = catalog,
                name = "My Workshop Printer",
                isKlipperProtocol = true,
            )
        assertEquals("MyKlipper 0.4 nozzle", klipperDefault)

        val klipperOpts =
            PrinterProfileMatcher.setupPrinterOptions(
                model = "Klipper (Moonraker)",
                catalog = catalog,
                name = "My Workshop Printer",
                currentProfile = klipperDefault,
                isKlipperProtocol = true,
            )
        assertTrue("Generic Klipper must offer all bundled profiles, got ${klipperOpts.size}", klipperOpts.size > 200)
        assertTrue(klipperOpts.contains("Snapmaker U1 (0.4 nozzle)"))
        assertTrue(klipperOpts.contains("Voron 2.4 300 0.4 nozzle"))

        // Once user picks Snapmaker U1 on a generic Moonraker printer, nozzle changes stay in Snapmaker U1 family
        assertEquals(
            listOf("0.2", "0.4", "0.6", "0.8"),
            PrinterProfileMatcher.nozzleSizesFor(
                model = "Klipper (Moonraker)",
                catalog = catalog,
                name = "My Workshop Printer",
                currentProfile = "Snapmaker U1 (0.4 nozzle)",
                isKlipperProtocol = true,
            ),
        )
        assertEquals(
            "Snapmaker U1 (0.8 nozzle)",
            PrinterProfileMatcher.findProfile(
                model = "Klipper (Moonraker)",
                nozzle = "0.8",
                catalog = catalog,
                name = "My Workshop Printer",
                currentProfile = "Snapmaker U1 (0.4 nozzle)",
                isKlipperProtocol = true,
            ),
        )

        // Unknown DIY printer gets all bundled options, never locked to 1 CC2 entry
        val unknownOpts = PrinterProfileMatcher.setupPrinterOptions("DIY CoreXY 300", catalog)
        assertEquals(catalog.size, unknownOpts.size)
    }

    @Test
    fun multiVendorAliasesMatchExactMachineFamilies() {
        val catalog = loadBundledMachineCatalog()

        assertEquals("Elegoo Centauri Carbon 2 0.4 nozzle", PrinterProfileMatcher.findProfile("CC2", "0.4", catalog))
        assertEquals("Elegoo Centauri Carbon 0.4 nozzle", PrinterProfileMatcher.findProfile("Centauri Carbon", "0.4", catalog))
        assertEquals("Bambu Lab X1 Carbon 0.4 nozzle", PrinterProfileMatcher.findProfile("Bambu Lab X1C", "0.4", catalog))
        assertEquals("Bambu Lab A1 mini 0.4 nozzle", PrinterProfileMatcher.findProfile("A1 mini", "0.4", catalog))
        assertEquals("Bambu Lab A1 0.4 nozzle", PrinterProfileMatcher.findProfile("Bambu Lab A1", "0.4", catalog))
        assertEquals("Creality K1 (0.4 nozzle)", PrinterProfileMatcher.findProfile("Creality K1", "0.4", catalog))
        assertEquals("Creality K1C 0.4 nozzle", PrinterProfileMatcher.findProfile("Creality K1C", "0.4", catalog))
        assertEquals("Creality K2 Plus 0.4 nozzle", PrinterProfileMatcher.findProfile("Creality K2 Plus", "0.4", catalog))
        assertEquals("Prusa MK4S 0.4 nozzle", PrinterProfileMatcher.findProfile("Original Prusa MK4S", "0.4", catalog))
        assertEquals("Prusa CORE One 0.4 nozzle", PrinterProfileMatcher.findProfile("Prusa CORE One", "0.4", catalog))
        assertEquals("Flashforge Adventurer 5M 0.4 Nozzle", PrinterProfileMatcher.findProfile("Adventurer 5M", "0.4", catalog))
        assertEquals("Flashforge Adventurer 5M Pro 0.4 Nozzle", PrinterProfileMatcher.findProfile("Adventurer 5M Pro", "0.4", catalog))
        assertEquals("Anycubic Kobra 3 0.4 nozzle", PrinterProfileMatcher.findProfile("Anycubic Kobra 3", "0.4", catalog))
        assertEquals("Anycubic Kobra S1 0.4 nozzle", PrinterProfileMatcher.findProfile("Anycubic Kobra S1", "0.4", catalog))
        assertEquals("Qidi Q1 Pro 0.4 nozzle", PrinterProfileMatcher.findProfile("Qidi Q1 Pro", "0.4", catalog))
    }
}
