package dev.allhands.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class TokenVault(context: Context) {
    private val preferences = context.getSharedPreferences("all_hands_session", Context.MODE_PRIVATE)

    fun serverUrl(): String = preferences.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL) ?: DEFAULT_SERVER_URL

    fun token(): String? {
        val encrypted = preferences.getString(KEY_TOKEN, null) ?: return null
        val packed = Base64.decode(encrypted, Base64.NO_WRAP)
        require(packed.size > GCM_IV_SIZE) { "Saved token data is invalid." }
        val iv = packed.copyOfRange(0, GCM_IV_SIZE)
        val ciphertext = packed.copyOfRange(GCM_IV_SIZE, packed.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(GCM_TAG_SIZE, iv))
        return cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
    }

    fun save(serverUrl: String, token: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.iv + cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        preferences.edit()
            .putString(KEY_SERVER_URL, serverUrl)
            .putString(KEY_TOKEN, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .apply()
    }

    fun clear() {
        preferences.edit().remove(KEY_TOKEN).apply()
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        const val DEFAULT_SERVER_URL = "https://app.all-hands.dev"
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "all-hands-api-token"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_TOKEN = "encrypted_token"
        private const val GCM_IV_SIZE = 12
        private const val GCM_TAG_SIZE = 128
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
