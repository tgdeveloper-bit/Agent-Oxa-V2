package com.agentoxa.app.living

import android.content.Context

/**
 * User-editable permissions for the living figure. He can never change
 * these himself; only Mr Dulal can, from the Agent Oxa settings screen.
 */
data class LivingPermissions(
    /** Show the floating figure at all. */
    val overlayEnabled: Boolean = true,
    /** React to typing speed/counts (content is never stored). */
    val observeTypingEnabled: Boolean = true,
    /** Wander/explore on his own when idle. */
    val wanderEnabled: Boolean = true,
    /** Personality traits, set by Mr Dulal with sliders. */
    val personality: Personality = Personality.DEFAULT,
    /** Colour/size/trails, set by Mr Dulal. */
    val appearance: Appearance = Appearance()
)

object LivingPrefs {
    private const val PREFS = "oxa_living"
    private const val KEY_OVERLAY = "overlay_enabled"
    private const val KEY_TYPING = "observe_typing_enabled"
    private const val KEY_WANDER = "wander_enabled"
    private const val KEY_PLAYFUL = "trait_playfulness"
    private const val KEY_SHY = "trait_shyness"
    private const val KEY_CURIOUS = "trait_curiosity"
    private const val KEY_ENERGY = "trait_energy"
    private const val KEY_AFFECTION = "trait_affection"
    private const val KEY_CLUMSY = "trait_clumsiness"
    private const val KEY_COLOUR = "appearance_colour"
    private const val KEY_SIZE = "appearance_size"
    private const val KEY_TRAILS = "appearance_trails"

    fun load(context: Context): LivingPermissions {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val d = Personality.DEFAULT
        return LivingPermissions(
            overlayEnabled = prefs.getBoolean(KEY_OVERLAY, true),
            observeTypingEnabled = prefs.getBoolean(KEY_TYPING, true),
            wanderEnabled = prefs.getBoolean(KEY_WANDER, true),
            personality = Personality(
                playfulness = prefs.getFloat(KEY_PLAYFUL, d.playfulness),
                shyness = prefs.getFloat(KEY_SHY, d.shyness),
                curiosityTrait = prefs.getFloat(KEY_CURIOUS, d.curiosityTrait),
                energyTrait = prefs.getFloat(KEY_ENERGY, d.energyTrait),
                affectionTrait = prefs.getFloat(KEY_AFFECTION, d.affectionTrait),
                clumsiness = prefs.getFloat(KEY_CLUMSY, d.clumsiness)
            ).clamped(),
            appearance = Appearance(
                colour = FigureColour.fromName(prefs.getString(KEY_COLOUR, null)),
                sizeScale = prefs.getFloat(KEY_SIZE, 1f),
                motionTrails = prefs.getBoolean(KEY_TRAILS, false)
            ).clamped()
        )
    }

    fun save(context: Context, permissions: LivingPermissions) {
        val p = permissions.personality.clamped()
        val a = permissions.appearance.clamped()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_OVERLAY, permissions.overlayEnabled)
            .putBoolean(KEY_TYPING, permissions.observeTypingEnabled)
            .putBoolean(KEY_WANDER, permissions.wanderEnabled)
            .putFloat(KEY_PLAYFUL, p.playfulness)
            .putFloat(KEY_SHY, p.shyness)
            .putFloat(KEY_CURIOUS, p.curiosityTrait)
            .putFloat(KEY_ENERGY, p.energyTrait)
            .putFloat(KEY_AFFECTION, p.affectionTrait)
            .putFloat(KEY_CLUMSY, p.clumsiness)
            .putString(KEY_COLOUR, a.colour.name)
            .putFloat(KEY_SIZE, a.sizeScale)
            .putBoolean(KEY_TRAILS, a.motionTrails)
            .apply()
    }
}
