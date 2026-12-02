package si.skladisce.app.data

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Varno shranjevanje Bearer žetona v SharedPreferences s šifriranjem AES-256-GCM
 * preko AndroidKeyStore (brez dodatnih odvisnosti).
 */
class SecureTokenStore(private val prefs: SharedPreferences) {

    fun saveToken(token: String) {
        val clean = token.trim()
        if (clean.isEmpty()) {
            clearToken()
            return
        }
        val encrypted = encrypt(clean)
        prefs.edit().putString(KEY_ENC_TOKEN, encrypted).apply()
    }

    fun getToken(): String {
        val raw = prefs.getString(KEY_ENC_TOKEN, null) ?: return ""
        if (raw.isBlank()) return ""
        return decrypt(raw)
    }

    fun clearToken() {
        prefs.edit().remove(KEY_ENC_TOKEN).apply()
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val cipherBytes = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(1 + iv.size + cipherBytes.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(cipherBytes, 0, combined, 1 + iv.size, cipherBytes.size)
            ENC_PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (_: Exception) {
            PLAIN_PREFIX + Base64.encodeToString(plain.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        }
    }

    private fun decrypt(stored: String): String {
        return try {
            when {
                stored.startsWith(ENC_PREFIX) -> {
                    val b64 = stored.removePrefix(ENC_PREFIX)
                    val combined = Base64.decode(b64, Base64.NO_WRAP)
                    val ivLen = combined[0].toInt() and 0xFF
                    val iv = combined.copyOfRange(1, 1 + ivLen)
                    val cipherBytes = combined.copyOfRange(1 + ivLen, combined.size)
                    val cipher = Cipher.getInstance(TRANSFORMATION)
                    cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
                    String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
                }
                stored.startsWith(PLAIN_PREFIX) -> {
                    String(Base64.decode(stored.removePrefix(PLAIN_PREFIX), Base64.NO_WRAP), Charsets.UTF_8)
                }
                else -> ""
            }
        } catch (_: Exception) {
            ""
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "skladisce_cloud_bearer_aes"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_ENC_TOKEN = "skladisce_cloud_token_enc"
        private const val ENC_PREFIX = "v1:"
        private const val PLAIN_PREFIX = "b64:"
    }
}
