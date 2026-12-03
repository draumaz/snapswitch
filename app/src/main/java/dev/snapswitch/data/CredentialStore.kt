package dev.snapswitch.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The server and the refresh token from signing in (adapted from Hearth's store). */
data class Credentials(val baseUrl: String, val token: String) {
    val isValid: Boolean get() = baseUrl.isNotBlank() && token.isNotBlank()
}

/**
 * Where the Home Assistant URL and refresh token live. The token is sealed with an
 * AES-GCM key that never leaves the Android Keystore (security-crypto's EncryptedSharedPreferences
 * is deprecated, and this is all it did for us), and the file is excluded from backups, since
 * the key can't follow it to another device anyway.
 */
class CredentialStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("credentials", Context.MODE_PRIVATE)

    fun load(): Credentials? {
        val url = prefs.getString(KEY_URL, null) ?: return null
        val sealed = prefs.getString(KEY_TOKEN, null) ?: return null
        val token = runCatching { open(sealed) }.getOrNull() ?: return null
        return Credentials(url, token).takeIf { it.isValid }
    }

    fun save(credentials: Credentials) {
        prefs.edit {
            putString(KEY_URL, credentials.baseUrl)
            putString(KEY_TOKEN, seal(credentials.token))
        }
    }

    fun clear() {
        prefs.edit { clear() }
        runCatching { keyStore().deleteEntry(KEY_ALIAS) }
    }

    private fun keyStore() = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun key(): SecretKey {
        (keyStore().getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private fun seal(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun open(sealed: String): String {
        val bytes = Base64.decode(sealed, Base64.NO_WRAP)
        val iv = bytes.copyOfRange(0, IV_BYTES)
        val cipher = Cipher.getInstance(TRANSFORM).apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        }
        return String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "snapswitch_token_key"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val KEY_URL = "base_url"
        const val KEY_TOKEN = "token"
    }
}
