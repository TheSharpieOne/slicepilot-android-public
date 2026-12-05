package world.yemyat.slicepilot.model

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NextPlateStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val threePlates =
        listOf(
            ThreeMFPlate(1, "Base", setOf(0, 1)),
            ThreeMFPlate(2, "Lid", setOf(2)),
            ThreeMFPlate(3, "Handle", setOf(3)),
        )

    @Test
    fun computesNextPlateAcrossSequenceAndStopsOnLastPlate() {
        val next1 = NextPlateStore.computeNext("/tmp/box.3mf", threePlates, currentPlateIndex = 0)
        assertEquals(NextPlateAction("/tmp/box.3mf", 1, "Lid", 3), next1)
        assertEquals("2/3", next1!!.displayProgress)

        val next2 = NextPlateStore.computeNext("/tmp/box.3mf", threePlates, currentPlateIndex = 1)
        assertEquals(NextPlateAction("/tmp/box.3mf", 2, "Handle", 3), next2)
        assertEquals("3/3", next2!!.displayProgress)

        // Last plate has no next plate
        assertNull(NextPlateStore.computeNext("/tmp/box.3mf", threePlates, currentPlateIndex = 2))
        // "All" mode (null plate index) has no next plate
        assertNull(NextPlateStore.computeNext("/tmp/box.3mf", threePlates, currentPlateIndex = null))
        // Single-plate project has no next plate
        assertNull(NextPlateStore.computeNext("/tmp/box.3mf", threePlates.take(1), currentPlateIndex = 0))
    }

    @Test
    fun persistsAndRestoresOnlyWhenModelFileStillExists() {
        val prefs = InMemoryPrefs()
        val file = File(temp.root, "box.3mf").apply { writeText("3mf") }
        val action = NextPlateAction(file.absolutePath, 1, "Lid", 2)

        NextPlateStore.save(prefs, action)
        assertEquals(action, NextPlateStore.restore(prefs))

        // If Android evicted the cached 3MF, restore returns null cleanly
        file.delete()
        assertNull(NextPlateStore.restore(prefs))

        // Clear removes persisted keys
        file.writeText("3mf")
        NextPlateStore.save(prefs, action)
        NextPlateStore.clear(prefs)
        assertNull(NextPlateStore.restore(prefs))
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
