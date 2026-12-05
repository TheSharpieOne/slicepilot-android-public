package world.yemyat.slicepilot.cloud.auth

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Symmetric string cipher for encrypting sensitive values stored in [SharedPreferences].
 * Abstracted so JVM unit tests can exercise real AES-GCM encryption without AndroidKeyStore.
 */
interface TokenCipher {
    fun encrypt(plaintext: String): String

    fun decrypt(ciphertext: String): String
}

/**
 * Pure AES-256-GCM cipher using `enc:v1:<base64(iv12 || ciphertext+tag16)>`.
 * Shared by [AndroidKeystoreTokenCipher] and JVM unit tests.
 */
class AesGcmTokenCipher(
    private val keyProvider: () -> SecretKey,
    private val provideExplicitIv: Boolean = true,
) : TokenCipher {
    override fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val key = keyProvider()
        if (provideExplicitIv) {
            val iv = ByteArray(IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_LENGTH_BITS, iv))
            val encrypted = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(iv.size + encrypted.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
            return SecureTokenStore.PREFIX + Base64.getEncoder().encodeToString(combined)
        } else {
            // AndroidKeyStore with setRandomizedEncryptionRequired(true) generates its own IV.
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            require(iv != null && iv.size == IV_LENGTH_BYTES) {
                "Unexpected GCM IV length: ${iv?.size}"
            }
            val encrypted = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(iv.size + encrypted.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
            return SecureTokenStore.PREFIX + Base64.getEncoder().encodeToString(combined)
        }
    }

    override fun decrypt(ciphertext: String): String {
        require(ciphertext.startsWith(SecureTokenStore.PREFIX)) { "Missing encrypted token prefix" }
        val raw = Base64.getDecoder().decode(ciphertext.substring(SecureTokenStore.PREFIX.length))
        if (raw.size < IV_LENGTH_BYTES + TAG_LENGTH_BYTES) {
            throw GeneralSecurityException("Encrypted token payload is truncated")
        }
        val iv = raw.copyOfRange(0, IV_LENGTH_BYTES)
        val body = raw.copyOfRange(IV_LENGTH_BYTES, raw.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(TAG_LENGTH_BITS, iv))
        val plain = cipher.doFinal(body)
        return String(plain, StandardCharsets.UTF_8)
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH_BYTES = 12
        private const val TAG_LENGTH_BITS = 128
        private const val TAG_LENGTH_BYTES = TAG_LENGTH_BITS / 8
        private val secureRandom = SecureRandom()
    }
}

/**
 * Hardware/TEE-backed AES-256-GCM cipher stored in AndroidKeyStore (minSdk 28+).
 */
class AndroidKeystoreTokenCipher(
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) : TokenCipher {
    private val delegate =
        AesGcmTokenCipher(
            keyProvider = { getOrCreateKey() },
            provideExplicitIv = false,
        )

    override fun encrypt(plaintext: String): String = delegate.encrypt(plaintext)

    override fun decrypt(ciphertext: String): String = delegate.decrypt(ciphertext)

    @Synchronized
    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing
        val spec =
            KeyGenParameterSpec
                .Builder(
                    keyAlias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val DEFAULT_KEY_ALIAS = "slicepilot_token_aes256_gcm_v1"
    }
}

/**
 * Encrypts sensitive [SharedPreferences] values at rest using [AndroidKeystoreTokenCipher]
 * while transparently migrating legacy plaintext entries from older app versions on first read.
 */
object SecureTokenStore {
    const val PREFIX = "enc:v1:"
    private const val TAG = "SecureTokenStore"

    private val defaultKeystoreCipher: TokenCipher? by lazy {
        try {
            // Probe AndroidKeyStore availability once; desktop JVM unit tests return null cleanly.
            KeyStore.getInstance("AndroidKeyStore")
            AndroidKeystoreTokenCipher()
        } catch (_: Throwable) {
            null
        }
    }

    fun isEncrypted(raw: String?): Boolean = raw != null && raw.startsWith(PREFIX)

    fun getString(
        prefs: SharedPreferences,
        key: String,
        cipher: TokenCipher? = defaultKeystoreCipher,
    ): String? {
        val raw = prefs.getString(key, null) ?: return null
        if (raw.isEmpty()) return ""
        if (raw.startsWith(PREFIX)) {
            if (cipher == null) return null
            return try {
                cipher.decrypt(raw)
            } catch (e: Exception) {
                // Key invalidated (e.g. OEM keystore reset or restored backup): drop the
                // unreadable ciphertext rather than crash-looping on launch.
                safeLogWarn("Failed to decrypt preference '$key' (${e.javaClass.simpleName}); clearing value")
                runCatching { prefs.edit().remove(key).apply() }
                null
            }
        }
        // Legacy plaintext entry from <= v1.12.2: migrate transparently on read so existing
        // signed-in users are never logged out on update.
        if (cipher != null) {
            runCatching {
                val encrypted = cipher.encrypt(raw)
                prefs.edit().putString(key, encrypted).apply()
            }.onFailure { e ->
                safeLogWarn("Legacy migration encrypt failed for '$key' (${e.javaClass.simpleName})")
            }
        }
        return raw
    }

    fun putString(
        prefs: SharedPreferences,
        key: String,
        value: String?,
        cipher: TokenCipher? = defaultKeystoreCipher,
    ) {
        val editor = prefs.edit()
        putString(editor, key, value, cipher)
        editor.apply()
    }

    fun putString(
        editor: SharedPreferences.Editor,
        key: String,
        value: String?,
        cipher: TokenCipher? = defaultKeystoreCipher,
    ): SharedPreferences.Editor {
        if (value == null) {
            return editor.remove(key)
        }
        if (value.isEmpty()) {
            return editor.putString(key, "")
        }
        val toStore =
            if (cipher != null) {
                try {
                    cipher.encrypt(value)
                } catch (e: Exception) {
                    safeLogWarn("Failed to encrypt preference '$key' (${e.javaClass.simpleName}); storing fallback")
                    value
                }
            } else {
                value
            }
        return editor.putString(key, toStore)
    }

    private fun safeLogWarn(message: String) {
        runCatching { Log.w(TAG, message) }
    }
}
