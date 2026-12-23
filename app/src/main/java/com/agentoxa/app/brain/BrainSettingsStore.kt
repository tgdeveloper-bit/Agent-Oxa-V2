package com.agentoxa.app.brain

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import com.agentoxa.app.SettingsStore

/**
 * Brain-server settings, entered by Mr Dulal in the app and stored only
 * on this phone. The pairing code and both tokens are encrypted with the
 * Android KeyStore key (same pattern as the proxy API key in
 * [SettingsStore]); nothing is hardcoded and nothing leaves the phone
 * except to the brain server he typed in.
 *
 * Defaults: brain ON (inactive until paired), speech OFF, eyes/vision
 * ON (accessibility scan when the server asks; screenshot only as a
 * rare server-requested fallback), safe-tap ON (TapSafety + rate limit
 * always apply). Both are one switch away in the app, explained in
 * Bengali next to the switch.
 */
data class BrainSettings(
    /** Normalised base URL, or "" before Mr Dulal enters one. */
    val baseUrl: String = "",
    /** Pairing code as typed; kept encrypted so re-pairing is one tap. */
    val pairingCode: String = "",
    val brainEnabled: Boolean = true,
    val speechEnabled: Boolean = false,
    val visionEnabled: Boolean = true,
    /** Server may ask for one safe tap; TapSafety still decides. */
    val tapEnabled: Boolean = true,
    val deviceId: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    /** Epoch ms when the access token stops being trusted locally. */
    val accessExpiresAtMs: Long = 0L
) {
    val isPaired: Boolean
        get() = baseUrl.isNotBlank() && deviceId.isNotBlank() &&
            refreshToken.isNotBlank()

    /** Short device id for display; never show tokens. */
    val deviceShortId: String get() = deviceId.take(8)
}

object BrainSettingsStore {
    private const val PREFS = "oxa_brain_server"

    fun load(context: Context): BrainSettings {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return BrainSettings(
            baseUrl = prefs.getString("base_url", "").orEmpty(),
            pairingCode = SettingsStore.decrypt(
                prefs.getString("pairing_code_enc", "").orEmpty()
            ),
            brainEnabled = prefs.getBoolean("brain_enabled", true),
            speechEnabled = prefs.getBoolean("speech_enabled", false),
            visionEnabled = prefs.getBoolean("vision_enabled", true),
            tapEnabled = prefs.getBoolean("tap_enabled", true),
            deviceId = prefs.getString("device_id", "").orEmpty(),
            accessToken = SettingsStore.decrypt(
                prefs.getString("access_token_enc", "").orEmpty()
            ),
            refreshToken = SettingsStore.decrypt(
                prefs.getString("refresh_token_enc", "").orEmpty()
            ),
            accessExpiresAtMs = prefs.getLong("access_expires_at_ms", 0L)
        )
    }

    /** Save URL + pairing code + toggles (what the settings screen edits). */
    fun saveUserSettings(
        context: Context,
        baseUrl: String,
        pairingCode: String,
        brainEnabled: Boolean,
        speechEnabled: Boolean,
        visionEnabled: Boolean,
        tapEnabled: Boolean = true
    ) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("base_url", baseUrl.trim())
            .putString("pairing_code_enc", SettingsStore.encrypt(pairingCode.trim()))
            .putBoolean("brain_enabled", brainEnabled)
            .putBoolean("speech_enabled", speechEnabled)
            .putBoolean("vision_enabled", visionEnabled)
            .putBoolean("tap_enabled", tapEnabled)
            .apply()
    }

    /** Save tokens after register/refresh. */
    fun saveTokens(context: Context, tokens: BrainTokens) {
        // Refresh a little early so a think never races the expiry edge.
        val expiresAt = System.currentTimeMillis() +
            (tokens.expiresInSeconds - 60L).coerceAtLeast(30L) * 1000L
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("device_id", tokens.deviceId)
            .putString("access_token_enc", SettingsStore.encrypt(tokens.accessToken))
            .putString("refresh_token_enc", SettingsStore.encrypt(tokens.refreshToken))
            .putLong("access_expires_at_ms", expiresAt)
            .apply()
    }

    /**
     * Unpair: forget device, tokens and pairing code on this phone.
     * The server URL and toggles stay, so pairing again is quick.
     */
    fun clearPairing(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove("device_id")
            .remove("access_token_enc")
            .remove("refresh_token_enc")
            .remove("access_expires_at_ms")
            .remove("pairing_code_enc")
            .apply()
    }
}

/**
 * Live brain-link status for the settings screen. Bengali, one line,
 * updated by the pairing actions and the think loop. Never contains
 * tokens, the pairing code, or screen content.
 */
object BrainLinkStatus {
    val statusBn = mutableStateOf("সার্ভার মস্তিষ্ক: এখনো জোড়া দেওয়া হয়নি।")
    /** Last successful think, Bengali, with wall-clock time. */
    val lastThinkBn = mutableStateOf("শেষ ভাবনা: এখনো হয়নি।")
    /** Last tap decision (done or blocked, and why), Bengali. */
    val lastTapBn = mutableStateOf("শেষ চাপ (tap): এখনো হয়নি।")
    val paired = mutableStateOf(false)
    val busy = mutableStateOf(false)

    fun refreshFromSettings(context: Context) {
        val settings = BrainSettingsStore.load(context)
        paired.value = settings.isPaired
        if (!busy.value) {
            statusBn.value = when {
                settings.isPaired && settings.brainEnabled ->
                    "সার্ভার মস্তিষ্ক: জোড়া দেওয়া আছে (ডিভাইস ${settings.deviceShortId})।"
                settings.isPaired ->
                    "সার্ভার মস্তিষ্ক: জোড়া দেওয়া আছে, কিন্তু বন্ধ রাখা হয়েছে।"
                else -> "সার্ভার মস্তিষ্ক: এখনো জোড়া দেওয়া হয়নি।"
            }
        }
    }
}
