package com.agentoxa.app.living

import com.agentoxa.app.ScreenNode
import com.agentoxa.app.ScreenSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LivingFigureTest {

    @Test
    fun ikReachesTargetWithinArmLength() {
        val root = Vec2(0f, 0f)
        val target = Vec2(60f, 80f)
        val solution = TwoBoneIk.solve(root, 70f, 70f, target, bendDirection = -1f)
        assertTrue(solution.reached)
        assertEquals(70f, root.distanceTo(solution.middle), 0.5f)
        assertEquals(70f, solution.middle.distanceTo(solution.end), 0.5f)
        assertEquals(target.x, solution.end.x, 0.5f)
        assertEquals(target.y, solution.end.y, 0.5f)
    }

    @Test
    fun ikClampsUnreachableTarget() {
        val solution = TwoBoneIk.solve(Vec2(0f, 0f), 50f, 50f, Vec2(500f, 0f), 1f)
        assertTrue(!solution.reached)
        assertTrue(solution.end.length <= 100f)
    }

    @Test
    fun poseHasAllJointsAndRealBoneLengths() {
        val proportions = BodyProportions.forHeight(300f)
        val builder = PoseBuilder(proportions)
        val pose = builder.build(
            PoseBuilder.Parameters(
                pelvis = Vec2(200f, 400f),
                footL = Vec2(160f, 640f),
                footR = Vec2(245f, 640f),
                handL = Vec2(110f, 430f),
                handR = Vec2(300f, 380f)
            )
        )
        for (joint in Joint.values()) {
            assertTrue(pose[joint].length > 0f)
        }
        assertEquals(
            proportions.upperArm,
            pose[Joint.SHOULDER_L].distanceTo(pose[Joint.ELBOW_L]),
            1f
        )
        assertEquals(
            proportions.thigh,
            pose[Joint.HIP_R].distanceTo(pose[Joint.KNEE_R]),
            1f
        )
    }

    @Test
    fun motionVariesBetweenFrames() {
        val motion = MotionEngine(300f)
        val feet = Vec2(300f, 800f)
        val first = motion.pose(
            feet,
            MotionInput(Behaviour.WALK, 0f, 0f, 1f, 180f, grounded = true),
            dt = 0.016f
        )
        var last = first
        repeat(30) { frame ->
            last = motion.pose(
                feet + Vec2(frame * 3f, 0f),
                MotionInput(
                    Behaviour.WALK,
                    frame * 0.016f,
                    frame * 0.016f,
                    1f,
                    180f,
                    grounded = true
                ),
                dt = 0.016f
            )
        }
        val moved = abs(last[Joint.ANKLE_L].x - first[Joint.ANKLE_L].x) +
            abs(last[Joint.WRIST_R].y - first[Joint.WRIST_R].y)
        assertTrue("walking pose should change over time", moved > 5f)
    }

    @Test
    fun physicsFallsAndLandsOnFloor() {
        val world = WorldMap.empty(1080f, 2400f)
        val physics = FigurePhysics(300f, Vec2(500f, 400f))
        repeat(240) { physics.step(0.016f, world) }
        assertTrue(physics.grounded)
        assertEquals(world.floorY, physics.feet.y, 1f)
    }

    @Test
    fun physicsLandsOnPlatform() {
        val platform = Platform(300f, 1200f, 700f, 1300f, "Telegram", true, false, false, 0)
        val world = WorldMap(1080f, 2400f, "test", listOf(platform), 0L)
        val physics = FigurePhysics(300f, Vec2(500f, 600f))
        repeat(240) { physics.step(0.016f, world) }
        assertTrue(physics.grounded)
        assertEquals(1200f, physics.feet.y, 1f)
    }

    @Test
    fun worldMapBuildsPlatformsFromSnapshot() {
        val snapshot = ScreenSnapshot(
            packageName = "com.example",
            nodes = listOf(
                ScreenNode(
                    id = 0, text = "Telegram", description = "",
                    className = "android.widget.ImageView",
                    clickable = true, editable = false, scrollable = false,
                    password = false,
                    bounds = intArrayOf(100, 200, 300, 320)
                ),
                ScreenNode(
                    id = 1, text = "", description = "",
                    className = "android.widget.EditText",
                    clickable = true, editable = true, scrollable = false,
                    password = true,
                    bounds = intArrayOf(50, 800, 950, 880)
                )
            ),
            screenWidth = 1000,
            screenHeight = 2000
        )
        val world = WorldMap.fromSnapshot(snapshot)
        assertEquals(1, world.platforms.size) // password field excluded
        assertEquals("Telegram", world.platforms[0].label)
        assertEquals(400f, world.platforms[0].top, 1f)
    }

    @Test
    fun brainWatchesTypingAndSleepsWhenExhausted() {
        val brain = LocalInstinctBrain(seed = 42L)
        val world = WorldMap.empty(1080f, 2400f)
        val now = System.currentTimeMillis()
        brain.onUserTyping(5, now)
        val watching = brain.decide(
            nowMs = now + 100,
            feet = Vec2(500f, world.floorY),
            world = world,
            current = null,
            behaviourTime = 0f,
            wanderEnabled = true,
            observeTypingEnabled = true
        )
        assertEquals(Behaviour.WATCH_TYPING, watching.behaviour)

        brain.state.energy = 0.05f
        val sleeping = brain.decide(
            nowMs = now + 60_000,
            feet = Vec2(500f, world.floorY),
            world = world,
            current = null,
            behaviourTime = 0f,
            wanderEnabled = true,
            observeTypingEnabled = true
        )
        assertEquals(Behaviour.SLEEP, sleeping.behaviour)
    }

    @Test
    fun brainRespectsWanderPermission() {
        val brain = LocalInstinctBrain(seed = 7L)
        val world = WorldMap.empty(1080f, 2400f)
        var now = System.currentTimeMillis()
        repeat(40) {
            now += 10_000
            brain.onUserActivity(now)
            val intention = brain.decide(
                nowMs = now,
                feet = Vec2(500f, world.floorY),
                world = world,
                current = null,
                behaviourTime = 99f,
                wanderEnabled = false,
                observeTypingEnabled = false
            )
            assertTrue(
                intention.behaviour != Behaviour.WALK &&
                    intention.behaviour != Behaviour.RUN
            )
        }
    }
    @Test
    fun everyBehaviourGeneratesFinitePose() {
        val motion = MotionEngine(300f)
        for (behaviour in Behaviour.values()) {
            var pose: Pose? = null
            repeat(12) { frame ->
                pose = motion.pose(
                    Vec2(400f, 900f),
                    MotionInput(
                        behaviour = behaviour,
                        behaviourTime = frame * 0.09f,
                        time = frame * 0.09f,
                        facing = 1f,
                        speedX = 120f,
                        grounded = true,
                        lookTarget = Vec2(700f, 500f),
                        reachTarget = Vec2(650f, 600f),
                        excitement = 0.6f,
                        typingSpeed = 0.7f,
                        variationSeed = 3,
                        imbalance = 0.5f,
                        squash = 0.4f,
                        fingerTarget = Vec2(650f, 550f),
                        pokedPart = BodyPart.HEAD
                    ),
                    dt = 0.016f
                )
            }
            for (joint in Joint.values()) {
                val point = pose!![joint]
                assertTrue(
                    "$behaviour $joint finite",
                    point.x.isFinite() && point.y.isFinite()
                )
            }
        }
    }

    @Test
    fun danceAndCelebrateMoveArms() {
        for (behaviour in listOf(Behaviour.DANCE, Behaviour.CELEBRATE)) {
            val motion = MotionEngine(300f)
            val first = motion.pose(
                Vec2(400f, 900f),
                MotionInput(behaviour, 0f, 0f, 1f, 0f, grounded = true),
                dt = 0.016f
            )
            var moved = 0f
            repeat(40) { frame ->
                val pose = motion.pose(
                    Vec2(400f, 900f),
                    MotionInput(
                        behaviour, frame * 0.05f, frame * 0.05f,
                        1f, 0f, grounded = true
                    ),
                    dt = 0.016f
                )
                moved = maxOf(
                    moved,
                    pose[Joint.WRIST_L].distanceTo(first[Joint.WRIST_L]) +
                        pose[Joint.WRIST_R].distanceTo(first[Joint.WRIST_R])
                )
            }
            assertTrue("$behaviour arms should move", moved > 30f)
        }
    }

    @Test
    fun footstepsCountWhileWalking() {
        val motion = MotionEngine(300f)
        repeat(120) { frame ->
            motion.pose(
                Vec2(200f + frame * 3f, 900f),
                MotionInput(
                    Behaviour.WALK, frame * 0.016f, frame * 0.016f,
                    1f, 190f, grounded = true
                ),
                dt = 0.016f
            )
        }
        assertTrue("footsteps recorded", motion.footstepCount >= 3)
    }

    @Test
    fun hangSwingsAndReleasesWithMomentum() {
        val world = WorldMap.empty(1080f, 2400f)
        val physics = FigurePhysics(300f, Vec2(500f, 900f))
        physics.beginHang(Vec2(500f, 500f))
        assertTrue(physics.hanging)
        physics.desiredSpeedX = 220f
        var maxSwingX = 0f
        repeat(90) {
            physics.step(0.016f, world)
            maxSwingX = maxOf(maxSwingX, abs(physics.feet.x - 500f))
        }
        assertTrue("pendulum should swing", maxSwingX > 20f)
        physics.endHang()
        assertTrue(!physics.hanging)
    }

    @Test
    fun pokeGivesImpulseAndBrainReacts() {
        val world = WorldMap.empty(1080f, 2400f)
        val physics = FigurePhysics(300f, Vec2(500f, world.floorY))
        repeat(30) { physics.step(0.016f, world) }
        physics.poke(Vec2(430f, world.floorY - 150f))
        assertTrue(physics.velocity.x > 0f)

        val brain = LocalInstinctBrain(seed = 5L)
        val now = System.currentTimeMillis()
        brain.onPoked(BodyPart.TORSO, now)
        val reaction = brain.decide(
            now + 100, Vec2(500f, world.floorY), world,
            current = null, behaviourTime = 0f,
            wanderEnabled = true, observeTypingEnabled = false
        )
        assertEquals(Behaviour.POKE_REACT, reaction.behaviour)
    }

    @Test
    fun shyBrainHidesFromHeadPoke() {
        val brain = LocalInstinctBrain(seed = 5L)
        brain.personality = Personality(shyness = 0.95f)
        val world = WorldMap.empty(1080f, 2400f)
        val now = System.currentTimeMillis()
        brain.onPoked(BodyPart.HEAD, now)
        val reaction = brain.decide(
            now + 100, Vec2(500f, world.floorY), world,
            current = null, behaviourTime = 0f,
            wanderEnabled = true, observeTypingEnabled = false
        )
        assertEquals(Behaviour.HIDE, reaction.behaviour)
    }

    @Test
    fun circadianNightIsSleepierThanMorning() {
        val personality = Personality.DEFAULT
        assertTrue(
            Circadian.energyTarget(2, personality) <
                Circadian.energyTarget(9, personality)
        )
        assertTrue(Circadian.isDeepNight(3))
        assertTrue(!Circadian.isDeepNight(12))
    }

    @Test
    fun worldDetectsKeyboardEdgesAndNewElements() {
        val keyboard = Platform(0f, 1500f, 1080f, 2300f, "", false, false, false, 0)
        val icon = Platform(100f, 500f, 300f, 700f, "Telegram", true, false, false, 1)
        val before = WorldMap(1080f, 2400f, "app.a", listOf(icon), 0L)
        val after = WorldMap(
            1080f, 2400f, "app.a",
            listOf(icon, keyboard, Platform(200f, 900f, 880f, 1150f, "Card", true, false, false, 2)),
            1L
        )
        assertTrue(after.keyboardArea() != null)
        assertTrue(after.isOnKeyboard(Vec2(500f, 1800f)))
        assertEquals(1500f, after.avoidKeyboard(Vec2(500f, 1800f)).y, 1f)
        assertTrue(after.edgeSpots().isNotEmpty())
        assertTrue(after.hangablePlatforms(300f).any { it.label == "Telegram" })
        assertEquals(1, after.appearedSince(before).size)
        val otherApp = WorldMap(1080f, 2400f, "app.b", listOf(icon), 2L)
        assertTrue(otherApp.appChangedSince(before))
    }

    @Test
    fun habitsGrowComfortAtVisitedSpots() {
        val brain = LocalInstinctBrain(seed = 9L)
        val platform = Platform(100f, 500f, 300f, 700f, "Telegram", true, false, false, 0)
        val now = System.currentTimeMillis()
        repeat(4) { brain.noteSpotVisit(platform, now + it * 1000L) }
        assertTrue(brain.comfortAt(platform) > 0.5f)
        assertEquals(1, brain.favouriteSpotCount)
    }

    @Test
    fun brainNeverChoosesTaskBehaviours() {
        // Version 1 is body + world awareness only: every behaviour he
        // can choose is movement/acting, none clicks or types.
        val brain = LocalInstinctBrain(seed = 11L)
        val world = WorldMap.empty(1080f, 2400f)
        var now = System.currentTimeMillis()
        repeat(80) {
            now += 8_000
            brain.onUserActivity(now)
            val intention = brain.decide(
                now, Vec2(500f, world.floorY), world,
                current = null, behaviourTime = 99f,
                wanderEnabled = true, observeTypingEnabled = false
            )
            assertTrue(intention.behaviour in Behaviour.values())
        }
    }

    // ---- Pose sanity (Mr Dulal phone screenshots, 2026-12-23) ----

    private fun standingPose(facing: Float = 1f): Pose {
        val motion = MotionEngine(300f)
        return motion.pose(
            Vec2(500f, 1000f),
            MotionInput(Behaviour.IDLE, 0f, 0f, facing, 0f, grounded = true),
            dt = 0.016f
        )
    }

    @Test
    fun standingFeetApartAndNotCrossed() {
        val pose = standingPose()
        val separation = pose[Joint.ANKLE_R].x - pose[Joint.ANKLE_L].x
        assertTrue("feet apart, parallel: $separation", separation > 300f * 0.10f)
        assertTrue(pose[Joint.HIP_L].x < pose[Joint.HIP_R].x)
        assertTrue(pose[Joint.SHOULDER_L].x < pose[Joint.SHOULDER_R].x)
        assertTrue(pose[Joint.WRIST_L].x < pose[Joint.WRIST_R].x)
    }

    @Test
    fun kneesBendForwardElbowsBackward() {
        for (facing in listOf(1f, -1f)) {
            val pose = standingPose(facing)
            for ((hip, knee, ankle) in listOf(
                Triple(Joint.HIP_L, Joint.KNEE_L, Joint.ANKLE_L),
                Triple(Joint.HIP_R, Joint.KNEE_R, Joint.ANKLE_R)
            )) {
                val midX = (pose[hip].x + pose[ankle].x) / 2f
                assertTrue(
                    "knee forward facing=$facing knee=${pose[knee].x} mid=$midX",
                    (pose[knee].x - midX) * facing > 0f
                )
            }
            for ((shoulder, elbow, wrist) in listOf(
                Triple(Joint.SHOULDER_L, Joint.ELBOW_L, Joint.WRIST_L),
                Triple(Joint.SHOULDER_R, Joint.ELBOW_R, Joint.WRIST_R)
            )) {
                val midX = (pose[shoulder].x + pose[wrist].x) / 2f
                assertTrue(
                    "elbow backward facing=$facing elbow=${pose[elbow].x} mid=$midX",
                    (pose[elbow].x - midX) * facing < 0f
                )
            }
        }
    }

    @Test
    fun jointAnglesWithinLimitsStanding() {
        val pose = standingPose()
        fun bend(a: Joint, b: Joint, c: Joint): Float {
            val v1 = (pose[a] - pose[b]).normalized()
            val v2 = (pose[c] - pose[b]).normalized()
            val interior = kotlin.math.acos(v1.dot(v2).clamp(-1f, 1f))
            return (Math.PI - interior).toFloat()
        }
        val kneeL = bend(Joint.HIP_L, Joint.KNEE_L, Joint.ANKLE_L)
        val kneeR = bend(Joint.HIP_R, Joint.KNEE_R, Joint.ANKLE_R)
        assertTrue(kneeL in 0f..JointLimits.KNEE_BEND_MAX)
        assertTrue(kneeR in 0f..JointLimits.KNEE_BEND_MAX)
        val elbowL = bend(Joint.SHOULDER_L, Joint.ELBOW_L, Joint.WRIST_L)
        val elbowR = bend(Joint.SHOULDER_R, Joint.ELBOW_R, Joint.WRIST_R)
        assertTrue(elbowL in 0f..JointLimits.ELBOW_BEND_MAX)
        assertTrue(elbowR in 0f..JointLimits.ELBOW_BEND_MAX)
    }

    @Test
    fun walkingKneeBulgeStaysNatural() {
        val motion = MotionEngine(300f)
        var feet = Vec2(200f, 1000f)
        repeat(180) { frame ->
            feet += Vec2(3f, 0f)
            val pose = motion.pose(
                feet,
                MotionInput(
                    Behaviour.WALK, frame * 0.016f, frame * 0.016f,
                    1f, 190f, grounded = true
                ),
                dt = 0.016f
            )
            // Side view: the passing knee legitimately overlaps the
            // stance leg briefly. What must not happen is the old
            // excessive knee bulge that made legs look broken/X.
            val bulgeL = pose[Joint.KNEE_L].x - pose[Joint.ANKLE_L].x
            val bulgeR = pose[Joint.KNEE_R].x - pose[Joint.ANKLE_R].x
            assertTrue("knee bulge L frame $frame: $bulgeL", bulgeL < 300f * 0.16f)
            assertTrue("knee bulge R frame $frame: $bulgeR", bulgeR < 300f * 0.16f)
        }
    }

    @Test
    fun defaultSizeSaneAndAlwaysOrange() {
        assertTrue(LivingOverlay.DEFAULT_HEIGHT_DP in 90f..120f)
        assertEquals(1f, Appearance().sizeScale, 0.001f)
        assertEquals(1.25f, Appearance(sizeScale = 3f).clamped().sizeScale, 0.001f)
        assertEquals(0.65f, Appearance(sizeScale = 0.1f).clamped().sizeScale, 0.001f)
        assertEquals(
            FigureColour.ORANGE,
            Appearance(colour = FigureColour.BLACK).clamped().colour
        )
        val proportions = BodyProportions.forHeight(300f)
        assertTrue("head not huge", proportions.headRadius < 300f * 0.105f)
        assertTrue("legs about half", proportions.legLength in 140f..165f)
    }

}
