package world.yemyat.slicepilot.repo

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import world.yemyat.slicepilot.ui.SliceConfig

class CustomSlicePresetStoreTest {
    @Test
    fun encodesAndDecodesAllOverridesCleanly() {
        val cfg =
            SliceConfig(
                printer = "Elegoo Centauri Carbon 2 0.4 nozzle",
                filament = "Elegoo PETG PRO",
                filamentColor = "#2288FF",
                filamentTrayId = 2,
                supportEnabled = true,
                supportStyle = "trees",
                supportOnPlateOnly = true,
                supportInterfaceOnly = false,
                supportThresholdAngle = 35,
                supportZDistance = 0.24f,
                layerHeight = 0.16f,
                wallLoops = 4,
                topShellLayers = 5,
                bottomShellLayers = 5,
                infillDensity = 30,
                infillPattern = "gyroid",
                adhesion = "brim",
                brimWidth = 8,
                seamPosition = "back",
                ironing = true,
                wallSpeed = 90,
                infillSpeed = 130,
                travelSpeed = 280,
            )
        val preset = CustomSlicePreset.fromConfig("Strong PETG", cfg, id = "p1", createdAt = 1234L)
        val decoded = CustomSlicePresetStore.decode(CustomSlicePresetStore.encode(listOf(preset)))
        assertEquals(listOf(preset), decoded)
        assertTrue(decoded.first().matches(cfg))
    }

    @Test
    fun applyToPreservesMachineAndSpoolWhileApplyingOverrides() {
        val saved =
            CustomSlicePreset.fromConfig(
                "Fast Draft",
                SliceConfig(
                    layerHeight = 0.28f,
                    wallLoops = 2,
                    infillDensity = 10,
                    infillPattern = "lightning",
                    adhesion = "none",
                ),
            )
        val base =
            SliceConfig(
                printer = "Elegoo Centauri Carbon 2 0.4 nozzle",
                process = "0.20mm Standard",
                filament = "Elegoo PLA",
                filamentColor = "#FF0000",
                filamentTrayId = 1,
                filamentCanvasId = 0,
                layerHeight = 0.20f,
                wallLoops = 3,
                infillDensity = 20,
                adhesion = "brim",
            )
        val applied = saved.applyTo(base)
        assertEquals(base.printer, applied.printer)
        assertEquals(base.process, applied.process)
        assertEquals(base.filament, applied.filament)
        assertEquals(base.filamentColor, applied.filamentColor)
        assertEquals(base.filamentTrayId, applied.filamentTrayId)
        assertEquals(base.filamentCanvasId, applied.filamentCanvasId)
        assertEquals(0.28f, applied.layerHeight)
        assertEquals(2, applied.wallLoops)
        assertEquals(10, applied.infillDensity)
        assertEquals("lightning", applied.infillPattern)
        assertEquals("none", applied.adhesion)
        assertTrue(saved.matches(applied))
        assertFalse(saved.matches(applied.copy(wallLoops = 5)))
    }

    @Test
    fun storeOverwritesSameNameCaseInsensitivelyAndDeletes() {
        val prefs = InMemoryPrefs()
        val store = CustomSlicePresetStore(prefs)

        assertNull(store.save("   ", SliceConfig()))

        val first = store.save("Strong", SliceConfig(wallLoops = 4, infillDensity = 25))
        assertNotNull(first)
        assertEquals(1, store.presets.value.size)

        // Updating with different casing overwrites in place instead of duplicating
        val updated = store.save("strong", SliceConfig(wallLoops = 6, infillDensity = 40))
        assertNotNull(updated)
        assertEquals(first!!.id, updated!!.id)
        assertEquals(1, store.presets.value.size)
        assertEquals(6, store.presets.value.first().wallLoops)

        // Reload from SharedPreferences verifies persistence
        val reloaded = CustomSlicePresetStore(prefs)
        assertEquals(1, reloaded.presets.value.size)
        assertEquals(40, reloaded.presets.value.first().infillDensity)

        reloaded.delete(updated.id)
        assertTrue(reloaded.presets.value.isEmpty())
    }

    @Test
    fun malformedJsonDegradesToEmptyList() {
        assertTrue(CustomSlicePresetStore.decode("{not-an-array").isEmpty())
        assertTrue(CustomSlicePresetStore.decode(null).isEmpty())
    }

    private class InMemoryPrefs : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()

        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? MutableSet<String>) ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor =
            object : SharedPreferences.Editor {
                private val pending = linkedMapOf<String, Any?>()
                private val removed = linkedSetOf<String>()
                private var cleared = false

                override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }

                override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }

                override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }

                override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }

                override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }

                override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }

                override fun remove(key: String?) = apply { if (key != null) removed.add(key) }

                override fun clear() = apply { cleared = true }

                override fun commit(): Boolean {
                    apply()
                    return true
                }

                override fun apply() {
                    if (cleared) data.clear()
                    removed.forEach { data.remove(it) }
                    pending.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
                }
            }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }
}
