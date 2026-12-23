package com.agentoxa.app.living

import kotlin.math.abs

/**
 * Watchdog that guarantees the figure never sits/falls/stays stuck.
 *
 * Pure Kotlin so the rules are unit-tested without Android. The overlay
 * feeds it one sample per brain tick and acts on the verdict:
 * stand up, get up, or (last resort) reset onto the floor.
 *
 * Rules:
 * - Sit-like poses (sit, dangle-sit, swing, lie, sulk) may last at most
 *   [SIT_MAX_MS] continuously, however often the server re-asks.
 * - Travelling toward a far target with almost no movement for
 *   [STUCK_WINDOW_MS] means he is wedged (platform moved, edge, wall).
 * - Airborne for [AIRBORNE_MAX_MS] means physics lost the floor.
 * - A get-up/fall pose held grounded for [GET_UP_MAX_MS] is finished.
 */
class StuckGuard {

    enum class Verdict { NONE, GET_UP_AND_WALK, RESET_TO_FLOOR }

    private var sitSinceMs: Long = -1L
    private var airborneSinceMs: Long = -1L
    private var getUpSinceMs: Long = -1L
    private var sampleAtMs: Long = 0L
    private var sampleFeet: Vec2? = null
    private var stuckResets: Int = 0

    /** Sit-like behaviours are suppressed until this time after a timeout. */
    var sitSuppressedUntilMs: Long = 0L
        private set

    fun isSitSuppressed(nowMs: Long): Boolean = nowMs < sitSuppressedUntilMs

    fun sample(
        nowMs: Long,
        behaviour: Behaviour,
        feet: Vec2,
        grounded: Boolean,
        dragged: Boolean,
        hanging: Boolean,
        target: Vec2?
    ): Verdict {
        if (dragged || hanging) {
            sitSinceMs = -1L
            airborneSinceMs = -1L
            sampleFeet = feet
            sampleAtMs = nowMs
            return Verdict.NONE
        }

        // Sit timeout: reliable get-up, then no sitting again for a while
        // so a server that keeps saying "sit" cannot pin him down.
        if (behaviour in SIT_LIKE && grounded) {
            if (sitSinceMs < 0L) sitSinceMs = nowMs
            if (nowMs - sitSinceMs >= SIT_MAX_MS) {
                sitSinceMs = -1L
                sitSuppressedUntilMs = nowMs + SIT_SUPPRESS_MS
                return Verdict.GET_UP_AND_WALK
            }
        } else {
            sitSinceMs = -1L
        }

        // Fallen/get-up pose that never finishes.
        if (grounded && (behaviour == Behaviour.GET_UP || behaviour == Behaviour.FALL)) {
            if (getUpSinceMs < 0L) getUpSinceMs = nowMs
            if (nowMs - getUpSinceMs >= GET_UP_MAX_MS) {
                getUpSinceMs = -1L
                return Verdict.GET_UP_AND_WALK
            }
        } else {
            getUpSinceMs = -1L
        }

        // Airborne far too long: the floor was lost (element vanished).
        if (!grounded) {
            if (airborneSinceMs < 0L) airborneSinceMs = nowMs
            if (nowMs - airborneSinceMs >= AIRBORNE_MAX_MS) {
                airborneSinceMs = -1L
                return Verdict.RESET_TO_FLOOR
            }
        } else {
            airborneSinceMs = -1L
        }

        // Wedged while trying to travel: target is far, feet barely move.
        val travelling = target != null && abs(target.x - feet.x) > 48f &&
            behaviour !in SIT_LIKE && behaviour != Behaviour.SLEEP
        val previous = sampleFeet
        if (travelling && previous != null && nowMs - sampleAtMs >= STUCK_WINDOW_MS) {
            val moved = feet.distanceTo(previous)
            sampleFeet = feet
            sampleAtMs = nowMs
            if (moved < STUCK_MIN_MOVE_PX) {
                stuckResets++
                // First wedge: stand and re-decide. Repeated: floor reset.
                return if (stuckResets >= 2) {
                    stuckResets = 0
                    Verdict.RESET_TO_FLOOR
                } else {
                    Verdict.GET_UP_AND_WALK
                }
            }
            stuckResets = 0
        } else if (!travelling || previous == null) {
            sampleFeet = feet
            sampleAtMs = nowMs
            if (!travelling) stuckResets = 0
        }
        return Verdict.NONE
    }

    companion object {
        val SIT_LIKE: Set<Behaviour> = setOf(
            Behaviour.SIT, Behaviour.SIT_DANGLE, Behaviour.SWING,
            Behaviour.LIE_DOWN, Behaviour.SULK
        )
        const val SIT_MAX_MS = 20_000L
        const val SIT_SUPPRESS_MS = 25_000L
        const val GET_UP_MAX_MS = 2_500L
        const val AIRBORNE_MAX_MS = 2_800L
        const val STUCK_WINDOW_MS = 3_500L
        const val STUCK_MIN_MOVE_PX = 8f
    }
}
