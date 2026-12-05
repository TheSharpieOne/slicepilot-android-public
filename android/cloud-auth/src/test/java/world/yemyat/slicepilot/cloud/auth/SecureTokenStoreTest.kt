package world.yemyat.slicepilot.cloud.auth

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator

class SecureTokenStoreTest {
    private fun newTestCipher(): AesGcmTokenCipher {
        val key =
            KeyGenerator
                .getInstance("AES")
                .apply { init(256) }
                .generateKey()
        return AesGcmTokenCipher(keyProvider = { key }, provideExplicitIv = true)
    }

    @Test
    fun encryptsAtRestAndRoundTrips() {
        val prefs = InMemorySharedPreferences()
        val cipher = newTestCipher()

        SecureTokenStore.putString(prefs, "access_token", "eyJhbGciOiJSUzI1NiJ9.secret", cipher)
        val storedRaw = prefs.getString("access_token", null)
        assertTrue(SecureTokenStore.isEncrypted(storedRaw))
        assertFalse(storedRaw!!.contains("eyJhbGciOiJSUzI1NiJ9"))

        assertEquals(
            "eyJhbGciOiJSUzI1NiJ9.secret",
            SecureTokenStore.getString(prefs, "access_token", cipher),
        )
    }

    @Test
    fun usesFreshRandomIvPerWrite() {
        val prefs = InMemorySharedPreferences()
        val cipher = newTestCipher()

        SecureTokenStore.putString(prefs, "k1", "same-secret-value", cipher)
        SecureTokenStore.putString(prefs, "k2", "same-secret-value", cipher)

        assertNotEquals(prefs.getString("k1", null), prefs.getString("k2", null))
        assertEquals("same-secret-value", SecureTokenStore.getString(prefs, "k1", cipher))
        assertEquals("same-secret-value", SecureTokenStore.getString(prefs, "k2", cipher))
    }

    @Test
    fun transparentlyMigratesLegacyPlaintextOnFirstRead() {
        val prefs = InMemorySharedPreferences()
        val cipher = newTestCipher()
        // Simulate pre-hardening SharedPreferences value
        prefs.edit().putString("refresh_token", "legacy-plain-token-123").apply()
        assertFalse(SecureTokenStore.isEncrypted(prefs.getString("refresh_token", null)))

        // First read returns the exact plaintext and rewrites it encrypted
        assertEquals("legacy-plain-token-123", SecureTokenStore.getString(prefs, "refresh_token", cipher))
        val migratedRaw = prefs.getString("refresh_token", null)
        assertTrue(SecureTokenStore.isEncrypted(migratedRaw))
        assertFalse(migratedRaw!!.contains("legacy-plain-token-123"))

        // Subsequent reads decrypt cleanly
        assertEquals("legacy-plain-token-123", SecureTokenStore.getString(prefs, "refresh_token", cipher))
    }

    @Test
    fun recoversCleanlyFromTamperedOrWrongKeyCiphertext() {
        val prefs = InMemorySharedPreferences()
        val cipherA = newTestCipher()
        val cipherB = newTestCipher()

        SecureTokenStore.putString(prefs, "access_token", "super-secret", cipherA)
        // Wrong key simulates an AndroidKeyStore key invalidation or restored backup
        assertNull(SecureTokenStore.getString(prefs, "access_token", cipherB))
        // Corrupted entry must be removed so subsequent reads don't loop on failures
        assertNull(prefs.getString("access_token", null))

        // Corrupted base64 payload also recovers cleanly
        prefs.edit().putString("access_token", SecureTokenStore.PREFIX + "not-valid-base64!!!").apply()
        assertNull(SecureTokenStore.getString(prefs, "access_token", cipherA))
        assertNull(prefs.getString("access_token", null))
    }

    @Test
    fun handlesNullAndEmptyValues() {
        val prefs = InMemorySharedPreferences()
        val cipher = newTestCipher()

        SecureTokenStore.putString(prefs, "token", "", cipher)
        assertEquals("", SecureTokenStore.getString(prefs, "token", cipher))
        assertEquals("", prefs.getString("token", null))

        SecureTokenStore.putString(prefs, "token", "abc", cipher)
        assertTrue(SecureTokenStore.isEncrypted(prefs.getString("token", null)))

        SecureTokenStore.putString(prefs, "token", null, cipher)
        assertNull(prefs.getString("token", null))
        assertNull(SecureTokenStore.getString(prefs, "token", cipher))
    }

    @Test
    fun fallsBackGracefullyWhenCipherThrowsOnEncrypt() {
        val prefs = InMemorySharedPreferences()
        val brokenCipher =
            object : TokenCipher {
                override fun encrypt(plaintext: String): String = throw RuntimeException("Keystore unavailable")

                override fun decrypt(ciphertext: String): String = throw RuntimeException("Keystore unavailable")
            }

        SecureTokenStore.putString(prefs, "token", "fallback-token", brokenCipher)
        assertEquals("fallback-token", SecureTokenStore.getString(prefs, "token", brokenCipher))
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val map = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = map.toMutableMap()

        override fun getString(key: String?, defValue: String?): String? =
            (map[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? MutableSet<String>) ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = map.containsKey(key)

        override fun edit(): SharedPreferences.Editor = EditorImpl()

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        private inner class EditorImpl : SharedPreferences.Editor {
            private val updates = linkedMapOf<String, Any?>()
            private val removals = linkedSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) {
                    updates[key] = value
                    removals.remove(key)
                }
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = values
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) {
                    removals.add(key)
                    updates.remove(key)
                }
            }

            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) map.clear()
                removals.forEach { map.remove(it) }
                updates.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
    }
}
