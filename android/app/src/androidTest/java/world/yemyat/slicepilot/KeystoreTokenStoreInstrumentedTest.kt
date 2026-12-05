package world.yemyat.slicepilot

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import world.yemyat.slicepilot.cloud.auth.AndroidKeystoreTokenCipher
import world.yemyat.slicepilot.cloud.auth.SecureTokenStore
import java.security.KeyStore

/**
 * On-device verification of [SecureTokenStore] backed by real AndroidKeyStore AES-256-GCM.
 * Uses an isolated SharedPreferences file and test key alias so user state is untouched.
 */
@RunWith(AndroidJUnit4::class)
class KeystoreTokenStoreInstrumentedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val testPrefsName = "slicepilot_keystore_instrumented_test"
    private val testAlias = "slicepilot_test_token_aes256_gcm"
    private val cipher = AndroidKeystoreTokenCipher(keyAlias = testAlias)

    @Before
    @After
    fun cleanUp() {
        context.getSharedPreferences(testPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
        runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(testAlias)) ks.deleteEntry(testAlias)
        }
    }

    @Test
    fun encryptsRoundTripsAndMigratesWithRealAndroidKeystore() {
        val prefs = context.getSharedPreferences(testPrefsName, Context.MODE_PRIVATE)

        // 1. Fresh write encrypts at rest under AndroidKeyStore
        SecureTokenStore.putString(prefs, "access_token", "real-device-secret-token", cipher)
        val raw = prefs.getString("access_token", null)
        assertTrue("Expected enc:v1: prefix in SharedPreferences", SecureTokenStore.isEncrypted(raw))
        assertFalse("Plaintext must not appear in SharedPreferences", raw!!.contains("real-device-secret-token"))
        assertEquals("real-device-secret-token", SecureTokenStore.getString(prefs, "access_token", cipher))

        // 2. Legacy plaintext entry migrates transparently on first read
        prefs.edit().putString("legacy_token", "pre-hardening-plain-value").commit()
        assertEquals("pre-hardening-plain-value", SecureTokenStore.getString(prefs, "legacy_token", cipher))
        val migrated = prefs.getString("legacy_token", null)
        assertTrue("Legacy entry should be migrated to encrypted form", SecureTokenStore.isEncrypted(migrated))
        assertEquals("pre-hardening-plain-value", SecureTokenStore.getString(prefs, "legacy_token", cipher))

        // 3. Corrupted ciphertext recovers cleanly without throwing
        prefs.edit().putString("corrupt_token", SecureTokenStore.PREFIX + "AAAA").commit()
        assertNull(SecureTokenStore.getString(prefs, "corrupt_token", cipher))
        assertNull(prefs.getString("corrupt_token", null))
    }
}
