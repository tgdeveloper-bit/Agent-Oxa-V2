package com.agentoxa.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class OxaSettings(
    /** One proxy base URL per line, up to six. */
    val endpoints: List<String>,
    val model: String,
    val apiKey: String
)

/**
 * Stores proxy settings on the phone only. The API key is encrypted with a
 * key held in the Android KeyStore and never leaves the device except as the
 * Authorization header to the user's own proxy.
 */
object SettingsStore {
    private const val PREFS = "oxa_settings"
    private const val KEY_ALIAS = "oxa_api_key"
    const val DEFAULT_MODEL = "openai/gpt-oss-120b"

    fun load(context: Context): OxaSettings {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val endpoints = prefs.getString("endpoints", "")
            .orEmpty()
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(6)
        return OxaSettings(
            endpoints = endpoints,
            model = prefs.getString("model", DEFAULT_MODEL).orEmpty()
                .ifBlank { DEFAULT_MODEL },
            apiKey = decrypt(prefs.getString("api_key_enc", "").orEmpty())
        )
    }

    fun save(context: Context, endpointsText: String, model: String, apiKey: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("endpoints", endpointsText.trim())
            .putString("model", model.trim().ifBlank { DEFAULT_MODEL })
            .putString("api_key_enc", encrypt(apiKey.trim()))
            .apply()
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return generator.generateKey()
    }

    /** Shared with BrainSettingsStore: same KeyStore key, same format. */
    internal fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val cipherText = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(cipherText, Base64.NO_WRAP)
    }

    internal fun decrypt(stored: String): String {
        if (stored.isEmpty() || !stored.contains(":")) return ""
        return try {
            val (ivPart, dataPart) = stored.split(":", limit = 2)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey(),
                GCMParameterSpec(128, Base64.decode(ivPart, Base64.NO_WRAP))
            )
            String(
                cipher.doFinal(Base64.decode(dataPart, Base64.NO_WRAP)),
                Charsets.UTF_8
            )
        } catch (e: Exception) {
            ""
        }
    }
}
