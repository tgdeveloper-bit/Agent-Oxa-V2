package com.agentoxa.app.living

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Small 2-D vector type used by every part of the living figure.
 *
 * Screen coordinates: x grows to the right, y grows downwards. All body,
 * physics and world maths is expressed with this type so the rig, the
 * motion generator and the platform map agree about where things are.
 */
data class Vec2(val x: Float, val y: Float) {
    operator fun plus(other: Vec2) = Vec2(x + other.x, y + other.y)
    operator fun minus(other: Vec2) = Vec2(x - other.x, y - other.y)
    operator fun times(scale: Float) = Vec2(x * scale, y * scale)
    operator fun div(scale: Float) = Vec2(x / scale, y / scale)
    operator fun unaryMinus() = Vec2(-x, -y)

    val length: Float get() = hypot(x, y)
    val lengthSquared: Float get() = x * x + y * y

    fun normalized(): Vec2 {
        val len = length
        return if (len < 1e-5f) ZERO else Vec2(x / len, y / len)
    }

    fun dot(other: Vec2): Float = x * other.x + y * other.y

    /** Perpendicular vector (rotated 90 degrees clockwise on screen). */
    fun perpendicular(): Vec2 = Vec2(-y, x)

    fun distanceTo(other: Vec2): Float = (this - other).length

    /** Angle of this vector in radians, measured from the +x axis. */
    fun angle(): Float = atan2(y, x)

    fun rotated(radians: Float): Vec2 {
        val c = cos(radians)
        val s = sin(radians)
        return Vec2(x * c - y * s, x * s + y * c)
    }

    fun lerp(target: Vec2, t: Float): Vec2 {
        val k = t.coerceIn(0f, 1f)
        return Vec2(x + (target.x - x) * k, y + (target.y - y) * k)
    }

    /** Move toward [target] by at most [maxStep] pixels. */
    fun moveToward(target: Vec2, maxStep: Float): Vec2 {
        val delta = target - this
        val dist = delta.length
        if (dist <= maxStep || dist < 1e-5f) return target
        return this + delta * (maxStep / dist)
    }

    fun clampedLength(maxLength: Float): Vec2 {
        val len = length
        return if (len <= maxLength || len < 1e-5f) this else this * (maxLength / len)
    }

    companion object {
        val ZERO = Vec2(0f, 0f)
        val UP = Vec2(0f, -1f)
        val DOWN = Vec2(0f, 1f)
        val LEFT = Vec2(-1f, 0f)
        val RIGHT = Vec2(1f, 0f)

        fun fromAngle(radians: Float, length: Float = 1f): Vec2 =
            Vec2(cos(radians) * length, sin(radians) * length)
    }
}

fun Float.clamp(minValue: Float, maxValue: Float): Float = max(minValue, min(maxValue, this))

fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t.coerceIn(0f, 1f)

/** Frame-rate independent smoothing factor for exponential approach. */
fun smoothFactor(ratePerSecond: Float, dtSeconds: Float): Float =
    (1f - kotlin.math.exp(-ratePerSecond * dtSeconds)).coerceIn(0f, 1f)

/** Shortest signed angular difference from [from] to [to], in radians. */
fun angleDelta(from: Float, to: Float): Float {
    var delta = (to - from) % (2f * Math.PI.toFloat())
    if (delta > Math.PI) delta -= 2f * Math.PI.toFloat()
    if (delta < -Math.PI) delta += 2f * Math.PI.toFloat()
    return delta
}

fun lerpAngle(from: Float, to: Float, t: Float): Float =
    from + angleDelta(from, to) * t.coerceIn(0f, 1f)

/**
 * Deterministic smooth pseudo-noise in [-1, 1]. Used so generated motion
 * varies organically instead of repeating identical cycles, while staying
 * reproducible for a given seed (important for tests and debugging).
 */
object SmoothNoise {
    fun value(seed: Int, t: Float): Float {
        val s = seed * 127.1f
        return (
            sin(t * 1.7f + s) * 0.55f +
                sin(t * 3.9f + s * 1.3f) * 0.30f +
                sin(t * 8.3f + s * 2.1f) * 0.15f
            ).clamp(-1f, 1f)
    }

    fun range(seed: Int, t: Float, minValue: Float, maxValue: Float): Float {
        val mid = (minValue + maxValue) / 2f
        val half = (maxValue - minValue) / 2f
        return mid + value(seed, t) * half
    }
}

/** Tiny deterministic random source so behaviour is testable. */
class SeededRandom(seed: Long) {
    private var state: Long = if (seed == 0L) 0x2545F4914F6CDD1DL else seed

    fun nextLong(): Long {
        // xorshift64*
        var x = state
        x = x xor (x ushr 12)
        x = x xor (x shl 25)
        x = x xor (x ushr 27)
        state = x
        return x * 0x2545F4914F6CDD1DL
    }

    /** Uniform float in [0, 1). */
    fun nextFloat(): Float = ((nextLong() ushr 40).toFloat() / (1L shl 24).toFloat())

    fun nextFloat(minValue: Float, maxValue: Float): Float =
        minValue + nextFloat() * (maxValue - minValue)

    fun nextInt(until: Int): Int = if (until <= 0) 0 else (nextFloat() * until).toInt()
        .coerceAtMost(until - 1)

    fun chance(probability: Float): Boolean = nextFloat() < probability

    fun <T> pick(items: List<T>): T? =
        if (items.isEmpty()) null else items[nextInt(items.size)]
}

internal fun absF(value: Float): Float = abs(value)
