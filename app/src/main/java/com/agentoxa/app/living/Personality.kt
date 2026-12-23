package com.agentoxa.app.living

/**
 * Who he is, as editable traits. Mr Dulal sets these from settings;
 * the brain reads them to bias choices, the motion layer reads them
 * to shape how big/fast/shy his movement looks. He can never edit
 * his own traits or permissions.
 */
data class Personality(
    /** 0 calm .. 1 very playful: dance/celebrate/jump more often. */
    val playfulness: Float = 0.65f,
    /** 0 bold .. 1 very shy: hides/peeks, startles at pokes. */
    val shyness: Float = 0.35f,
    /** 0 homebody .. 1 explorer: visits new elements, follows finger. */
    val curiosityTrait: Float = 0.7f,
    /** 0 sleepy .. 1 tireless: circadian energy floor/ceiling. */
    val energyTrait: Float = 0.6f,
    /** 0 independent .. 1 cuddly: affection grows faster, waves more. */
    val affectionTrait: Float = 0.65f,
    /** 0 graceful .. 1 clumsy: stumbles, imbalance, squash. */
    val clumsiness: Float = 0.4f
) {
    fun clamped(): Personality = copy(
        playfulness = playfulness.clamp(0f, 1f),
        shyness = shyness.clamp(0f, 1f),
        curiosityTrait = curiosityTrait.clamp(0f, 1f),
        energyTrait = energyTrait.clamp(0f, 1f),
        affectionTrait = affectionTrait.clamp(0f, 1f),
        clumsiness = clumsiness.clamp(0f, 1f)
    )

    companion object {
        val DEFAULT = Personality()
    }
}

/** Body colours Mr Dulal can pick. Orange hollow-head is the default look. */
enum class FigureColour(val argb: Int, val bengaliName: String) {
    ORANGE(0xFFF57C00.toInt(), "কমলা"),
    BLACK(0xFF1A1A1A.toInt(), "কালো"),
    BLUE(0xFF1E88E5.toInt(), "নীল"),
    GREEN(0xFF43A047.toInt(), "সবুজ"),
    RED(0xFFE53935.toInt(), "লাল"),
    PURPLE(0xFF8E24AA.toInt(), "বেগুনি");

    companion object {
        fun fromName(name: String?): FigureColour =
            values().firstOrNull { it.name == name } ?: ORANGE
    }
}

/** How he looks: colour, size and optional motion trails. */
data class Appearance(
    val colour: FigureColour = FigureColour.ORANGE,
    /** 0.65 small .. 1.25 big, relative to the default height. */
    val sizeScale: Float = 1f,
    val motionTrails: Boolean = false
) {
    // One look everywhere: orange hollow head, in his own app and
    // over other apps alike. A saved non-orange colour from an
    // earlier build is normalised back to orange on load.
    fun clamped(): Appearance = copy(
        colour = FigureColour.ORANGE,
        sizeScale = sizeScale.clamp(0.65f, 1.25f)
    )
}

/** Which part of him the user touched, for poke reactions. */
enum class BodyPart { HEAD, TORSO, ARM, LEG, NONE }

/**
 * Circadian rhythm: energy naturally dips late at night and rises in
 * the morning, scaled by his energy trait. Pure function of hour so
 * it is testable without a clock.
 */
object Circadian {
    /** Target energy 0..1 for a given hour of day (0..23). */
    fun energyTarget(hour: Int, personality: Personality): Float {
        val base = when (hour) {
            in 0..4 -> 0.12f          // deep night: wants sleep
            5 -> 0.30f
            6 -> 0.48f
            in 7..10 -> 0.82f         // morning fresh
            in 11..13 -> 0.74f
            in 14..16 -> 0.62f        // afternoon dip
            in 17..20 -> 0.78f        // evening lively
            21 -> 0.60f
            22 -> 0.42f
            else -> 0.25f             // 23: winding down
        }
        val traitLift = (personality.energyTrait - 0.5f) * 0.30f
        return (base + traitLift).clamp(0.05f, 0.97f)
    }

    /** True in the small hours, when sleep wins over almost everything. */
    fun isDeepNight(hour: Int): Boolean = hour in 0..4
}
