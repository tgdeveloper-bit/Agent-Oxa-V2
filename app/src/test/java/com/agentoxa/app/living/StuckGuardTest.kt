package com.agentoxa.app.living

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StuckGuardTest {

    private fun sample(
        guard: StuckGuard,
        nowMs: Long,
        behaviour: Behaviour,
        feet: Vec2 = Vec2(500f, 2000f),
        grounded: Boolean = true,
        target: Vec2? = null
    ) = guard.sample(nowMs, behaviour, feet, grounded, false, false, target)

    @Test
    fun sitTimesOutAtTwentySecondsAndSuppressesResit() {
        val guard = StuckGuard()
        assertEquals(StuckGuard.Verdict.NONE, sample(guard, 0L, Behaviour.SIT))
        assertEquals(StuckGuard.Verdict.NONE, sample(guard, 19_000L, Behaviour.SIT))
        assertEquals(
            StuckGuard.Verdict.GET_UP_AND_WALK,
            sample(guard, 20_000L, Behaviour.SIT)
        )
        assertTrue(guard.isSitSuppressed(21_000L))
        assertFalse(guard.isSitSuppressed(46_000L))
    }

    @Test
    fun dangleSitAndLieAlsoTimeOut() {
        for (behaviour in listOf(
            Behaviour.SIT_DANGLE, Behaviour.SWING,
            Behaviour.LIE_DOWN, Behaviour.SULK
        )) {
            val guard = StuckGuard()
            sample(guard, 0L, behaviour)
            assertEquals(
                behaviour.name,
                StuckGuard.Verdict.GET_UP_AND_WALK,
                sample(guard, 20_500L, behaviour)
            )
        }
    }

    @Test
    fun standingUpResetsSitClock() {
        val guard = StuckGuard()
        sample(guard, 0L, Behaviour.SIT)
        sample(guard, 10_000L, Behaviour.WALK)
        assertEquals(StuckGuard.Verdict.NONE, sample(guard, 15_000L, Behaviour.SIT))
        assertEquals(StuckGuard.Verdict.NONE, sample(guard, 30_000L, Behaviour.SIT))
    }

    @Test
    fun wedgedTravellerGetsUpThenResets() {
        val guard = StuckGuard()
        val feet = Vec2(100f, 2000f)
        val target = Vec2(900f, 2000f)
        sample(guard, 0L, Behaviour.WALK, feet, target = target)
        assertEquals(
            StuckGuard.Verdict.GET_UP_AND_WALK,
            sample(guard, 3_600L, Behaviour.WALK, feet, target = target)
        )
        sample(guard, 4_000L, Behaviour.WALK, feet, target = target)
        assertEquals(
            StuckGuard.Verdict.RESET_TO_FLOOR,
            sample(guard, 7_600L, Behaviour.WALK, feet, target = target)
        )
    }

    @Test
    fun movingTravellerIsNotStuck() {
        val guard = StuckGuard()
        val target = Vec2(900f, 2000f)
        sample(guard, 0L, Behaviour.WALK, Vec2(100f, 2000f), target = target)
        assertEquals(
            StuckGuard.Verdict.NONE,
            sample(guard, 3_600L, Behaviour.WALK, Vec2(500f, 2000f), target = target)
        )
    }

    @Test
    fun airborneTooLongResetsToFloor() {
        val guard = StuckGuard()
        sample(guard, 0L, Behaviour.FALL, grounded = false)
        assertEquals(
            StuckGuard.Verdict.RESET_TO_FLOOR,
            sample(guard, 3_000L, Behaviour.FALL, grounded = false)
        )
    }

    @Test
    fun endlessGetUpFinishes() {
        val guard = StuckGuard()
        sample(guard, 0L, Behaviour.GET_UP)
        assertEquals(
            StuckGuard.Verdict.GET_UP_AND_WALK,
            sample(guard, 2_600L, Behaviour.GET_UP)
        )
    }

    @Test
    fun draggedOrHangingNeverTriggers() {
        val guard = StuckGuard()
        assertEquals(
            StuckGuard.Verdict.NONE,
            guard.sample(0L, Behaviour.SIT, Vec2(0f, 0f), true, true, false, null)
        )
        assertEquals(
            StuckGuard.Verdict.NONE,
            guard.sample(30_000L, Behaviour.SIT, Vec2(0f, 0f), true, true, false, null)
        )
    }

    @Test
    fun physicsRecoverStandSnapsToFloorAndClearsMotion() {
        val world = WorldMap.empty(1080f, 2400f)
        val physics = FigurePhysics(300f, Vec2(540f, 500f))
        physics.recoverStand(world)
        assertTrue(physics.grounded)
        assertEquals(world.floorY, physics.feet.y, 0.01f)
        assertEquals(0f, physics.velocity.x, 0.01f)
        assertEquals(0f, physics.imbalance, 0.01f)
    }
}
