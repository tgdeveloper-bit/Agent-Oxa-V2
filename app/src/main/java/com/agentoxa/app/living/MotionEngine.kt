package com.agentoxa.app.living

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** What the figure is doing with his body right now. */
enum class Behaviour {
    IDLE, WALK, RUN, SIT, SLEEP, WAVE, JUMP, CLIMB, REACH,
    WATCH_TYPING, LOOK_AROUND, STRETCH, SCRATCH_HEAD, DANGLE, FALL, GET_UP,
    // Generated vocabulary, round 2: every one is computed from joint
    // parameters + noise each frame, never a recorded clip.
    DANCE, YAWN, SNEEZE, SHIVER, CELEBRATE, SULK, PEEK, PUSH,
    HANG, SWING, ROLL, CRAWL, TIPTOE, STUMBLE, WAKE_UP, LIE_DOWN,
    HIDE, FOLLOW_FINGER, POKE_REACT, SIT_DANGLE, BALANCE, EXPLORE, WANDER
}

/**
 * Everything the motion generator needs for one frame. The brain fills
 * this in; the generator turns it into joint positions. Because motion
 * is computed from parameters + noise every frame, the same behaviour
 * never plays back identically — he generates his movement live.
 */
data class MotionInput(
    val behaviour: Behaviour,
    /** Seconds spent in this behaviour so far. */
    val behaviourTime: Float,
    /** Overall clock, seconds. */
    val time: Float,
    val facing: Float,
    /** Horizontal speed in px/s (signed). */
    val speedX: Float,
    val grounded: Boolean,
    /** Point he should look at, screen space, or null. */
    val lookTarget: Vec2? = null,
    /** Point a hand should reach toward, or null. */
    val reachTarget: Vec2? = null,
    /** 0 calm .. 1 very excited; speeds and enlarges movement. */
    val excitement: Float = 0f,
    /** 0 rested .. 1 exhausted; slows and droops movement. */
    val tiredness: Float = 0f,
    /** Typing speed 0..1 while watching the user type. */
    val typingSpeed: Float = 0f,
    /** Random-but-stable seed for this behaviour instance. */
    val variationSeed: Int = 1,
    /** 0 balanced .. 1 about to fall; drives recovery steps. */
    val imbalance: Float = 0f,
    /** Landing squash 0..1, decays in the overlay. */
    val squash: Float = 0f,
    /** User finger position to follow/look at, or null. */
    val fingerTarget: Vec2? = null,
    /** Personality shaping movement size/speed. */
    val personality: Personality = Personality.DEFAULT,
    /** Which part was poked, for POKE_REACT. */
    val pokedPart: BodyPart = BodyPart.NONE
)

/**
 * Procedural animation: gait cycles, breathing, weight shift, arm
 * swing, head tracking, sitting, sleeping, climbing, reaching — all
 * computed from joint maths each frame, blended between behaviours.
 */
class MotionEngine(figureHeight: Float) {
    private val proportions = BodyProportions.forHeight(figureHeight)
    private val builder = PoseBuilder(proportions)
    private var previousPose: Pose? = null
    private var gaitPhase: Float = 0f
    private var lastBehaviour: Behaviour = Behaviour.IDLE

    // Secondary motion state: parts of him lag behind the root like a
    // real body instead of moving as one rigid puppet.
    private var headLag = Vec2.ZERO
    private var headLagVelocity = Vec2.ZERO
    private var armPendulumL = 0f
    private var armPendulumR = 0f
    private var armPendulumVelL = 0f
    private var armPendulumVelR = 0f
    private var lastFeet = Vec2.ZERO
    private var squashSpring = 0f
    private var squashVelocity = 0f

    /** Footstep events for the brain/renderer: side +1 right, -1 left. */
    var lastFootstepSide: Int = 0
        private set
    var footstepCount: Long = 0L
        private set
    private var lastGaitHalfCycle: Long = 0L

    val height: Float get() = proportions.totalHeight

    /**
     * Produce this frame's pose. [feet] is the physics position of the
     * midpoint between his feet; the pose is built around it.
     */
    fun pose(feet: Vec2, input: MotionInput, dt: Float): Pose {
        val speedFactor = (abs(input.speedX) / 320f).clamp(0f, 1.6f)
        // Advance the gait by distance travelled so feet match the ground.
        gaitPhase += abs(input.speedX) * dt / (proportions.legLength * 0.62f) * PI.toFloat()
        if (input.behaviour != lastBehaviour) {
            lastBehaviour = input.behaviour
        }

        val raw = when (input.behaviour) {
            Behaviour.WALK, Behaviour.RUN -> locomotion(feet, input, speedFactor)
            Behaviour.SIT -> sitting(feet, input)
            Behaviour.SLEEP -> sleeping(feet, input)
            Behaviour.WAVE -> waving(feet, input)
            Behaviour.JUMP, Behaviour.FALL -> airborne(feet, input)
            Behaviour.CLIMB -> climbing(feet, input)
            Behaviour.REACH -> reaching(feet, input)
            Behaviour.WATCH_TYPING -> watchingTyping(feet, input)
            Behaviour.LOOK_AROUND -> lookingAround(feet, input)
            Behaviour.STRETCH -> stretching(feet, input)
            Behaviour.SCRATCH_HEAD -> scratching(feet, input)
            Behaviour.DANGLE -> dangling(feet, input)
            Behaviour.GET_UP -> gettingUp(feet, input)
            Behaviour.DANCE -> dancing(feet, input)
            Behaviour.YAWN -> yawning(feet, input)
            Behaviour.SNEEZE -> sneezing(feet, input)
            Behaviour.SHIVER -> shivering(feet, input)
            Behaviour.CELEBRATE -> celebrating(feet, input)
            Behaviour.SULK -> sulking(feet, input)
            Behaviour.PEEK -> peeking(feet, input)
            Behaviour.PUSH -> pushing(feet, input)
            Behaviour.HANG -> hanging(feet, input)
            Behaviour.SWING -> swinging(feet, input)
            Behaviour.ROLL -> rolling(feet, input)
            Behaviour.CRAWL -> crawling(feet, input)
            Behaviour.TIPTOE -> tiptoeing(feet, input, speedFactor)
            Behaviour.STUMBLE -> stumbling(feet, input)
            Behaviour.WAKE_UP -> wakingUp(feet, input)
            Behaviour.LIE_DOWN -> lyingDown(feet, input)
            Behaviour.HIDE -> hiding(feet, input)
            Behaviour.FOLLOW_FINGER -> followingFinger(feet, input)
            Behaviour.POKE_REACT -> pokeReacting(feet, input)
            Behaviour.SIT_DANGLE -> sitDangling(feet, input)
            Behaviour.BALANCE -> balancing(feet, input)
            Behaviour.EXPLORE -> lookingAround(feet, input)
            Behaviour.WANDER -> locomotion(feet, input, speedFactor)
            Behaviour.IDLE -> idle(feet, input)
        }

        applySecondaryMotion(raw, feet, input, dt)
        trackFootsteps(input)

        // Blend from the previous frame so behaviour changes never snap.
        val previous = previousPose
        val blended = if (previous == null) {
            raw
        } else {
            val copy = previous.copy()
            copy.blendToward(raw, smoothFactor(14f, dt))
            // Root must follow physics exactly, not lag behind it.
            val rootDelta = raw[Joint.PELVIS] - copy[Joint.PELVIS]
            copy.translate(rootDelta * 0.85f)
            copy
        }
        previousPose = blended.copy()
        return blended
    }

    // ------------------------------------------------------------- helpers

    private fun breath(input: MotionInput): Float {
        val rate = lerp(0.55f, 1.5f, input.excitement) * lerp(1f, 0.6f, input.tiredness)
        return (sin(input.time * rate * 2f * PI.toFloat()) * 0.5f + 0.5f)
    }

    private fun headTurnToward(
        pelvis: Vec2,
        input: MotionInput,
        defaultTurn: Float = 0f
    ): Float {
        val target = input.lookTarget ?: return defaultTurn
        val headApprox = pelvis + Vec2(0f, -proportions.totalHeight * 0.82f)
        val dx = target.x - headApprox.x
        val dy = target.y - headApprox.y
        // Convert look direction into a head turn relative to facing.
        val forward = dx * input.facing
        val turn = kotlin.math.atan2(dy, forward.coerceAtLeast(1f))
        return JointLimits.clampHeadTurn(
            if (forward < 0f) {
                // Target is behind him: turn as far as the neck allows.
                (if (dy > 0f) 0.9f else -0.9f)
            } else {
                turn.clamp(-1f, 1f)
            }
        )
    }

    private fun standingParams(
        feet: Vec2,
        input: MotionInput,
        pelvisDrop: Float = 0f,
        torsoLean: Float = 0f,
        footSpread: Float = 0.16f,
        handL: Vec2? = null,
        handR: Vec2? = null,
        headTurn: Float? = null,
        headTilt: Float = 0f,
        shrug: Float = 0f
    ): PoseBuilder.Parameters {
        val p = proportions
        val pelvis = Vec2(feet.x, feet.y - p.standingPelvisHeight + pelvisDrop)
        val sway = SmoothNoise.value(input.variationSeed, input.time * 0.6f) *
            p.totalHeight * 0.012f
        val pelvisSwayed = Vec2(pelvis.x + sway, pelvis.y)
        val defaultHandY = pelvis.y + p.torsoLength * 0.55f
        return PoseBuilder.Parameters(
            pelvis = pelvisSwayed,
            facing = input.facing,
            torsoLean = torsoLean,
            headTurn = headTurn ?: headTurnToward(pelvisSwayed, input),
            headTilt = headTilt,
            breath = breath(input),
            footL = Vec2(feet.x - p.totalHeight * footSpread * 0.5f, feet.y),
            footR = Vec2(feet.x + p.totalHeight * footSpread * 0.5f, feet.y),
            handL = handL ?: Vec2(
                pelvisSwayed.x - p.totalHeight * 0.20f,
                defaultHandY
            ),
            handR = handR ?: Vec2(
                pelvisSwayed.x + p.totalHeight * 0.20f,
                defaultHandY
            ),
            shrug = shrug
        )
    }

    // ----------------------------------------------------------- behaviours

    private fun idle(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.time
        val weightShift = sin(t * 0.45f + input.variationSeed) * p.totalHeight * 0.03f
        val armSway = SmoothNoise.value(input.variationSeed + 3, t * 0.8f) *
            p.totalHeight * 0.03f
        val droop = input.tiredness * 0.22f
        return builder.build(
            standingParams(
                feet = Vec2(feet.x + weightShift, feet.y),
                input = input,
                pelvisDrop = droop * p.totalHeight * 0.05f,
                torsoLean = droop + SmoothNoise.value(input.variationSeed, t * 0.5f) * 0.05f,
                handL = Vec2(feet.x - p.totalHeight * 0.21f, feet.y - p.totalHeight * 0.38f + armSway),
                handR = Vec2(feet.x + p.totalHeight * 0.21f, feet.y - p.totalHeight * 0.38f - armSway),
                headTilt = SmoothNoise.value(input.variationSeed + 7, t * 0.35f) * 0.14f
            )
        )
    }

    private fun locomotion(feet: Vec2, input: MotionInput, speedFactor: Float): Pose {
        val p = proportions
        val running = input.behaviour == Behaviour.RUN || speedFactor > 0.85f
        // Modest stride/lift: the old values threw the passing knee
        // far forward of its foot, crossing the other leg into an X.
        val stride = p.legLength * lerp(0.30f, 0.62f, speedFactor.clamp(0f, 1f))
        val lift = p.legLength * lerp(0.025f, 0.10f, speedFactor.clamp(0f, 1f))
        val phase = gaitPhase
        val bob = abs(sin(phase)) * p.totalHeight * if (running) 0.055f else 0.028f
        val lean = lerp(0.06f, 0.34f, speedFactor.clamp(0f, 1f)) +
            input.excitement * 0.05f

        fun foot(phaseOffset: Float, side: Float): Vec2 {
            val swing = sin(phase + phaseOffset)
            val liftAmount = maxOf(0f, cos(phase + phaseOffset)) * lift
            // Each foot keeps its own side of the centreline, so legs
            // pass each other instead of crossing into an X.
            return Vec2(
                feet.x + swing * stride * input.facing + side * p.totalHeight * 0.045f,
                feet.y - liftAmount
            )
        }
        fun hand(phaseOffset: Float, side: Float): Vec2 {
            val swing = sin(phase + phaseOffset) * stride * 0.55f
            val pump = if (running) abs(cos(phase + phaseOffset)) * p.totalHeight * 0.08f else 0f
            return Vec2(
                feet.x + swing * input.facing + side * p.totalHeight * 0.11f,
                feet.y - p.totalHeight * lerp(0.40f, 0.52f, speedFactor.clamp(0f, 1f)) - pump
            )
        }
        return builder.build(
            standingParams(
                feet = feet,
                input = input,
                pelvisDrop = -bob - p.totalHeight * 0.01f,
                torsoLean = lean,
                footSpread = 0.10f,
                handL = hand(PI.toFloat(), -1f),
                handR = hand(0f, 1f)
            ).copy(footL = foot(0f, -1f), footR = foot(PI.toFloat(), 1f))
        )
    }

    private fun sitting(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.time
        // Legs dangle and swing idly; hands rest beside him on the ledge.
        val swingL = sin(t * 1.9f + input.variationSeed) * p.totalHeight * 0.10f
        val swingR = sin(t * 1.9f + PI.toFloat() + input.variationSeed) * p.totalHeight * 0.10f
        val pelvis = Vec2(feet.x, feet.y - p.thigh * 0.55f)
        return builder.build(
            PoseBuilder.Parameters(
                pelvis = pelvis,
                facing = input.facing,
                torsoLean = 0.10f + SmoothNoise.value(input.variationSeed, t * 0.4f) * 0.06f,
                headTurn = headTurnToward(pelvis, input),
                headTilt = SmoothNoise.value(input.variationSeed + 5, t * 0.3f) * 0.18f,
                breath = breath(input),
                footL = Vec2(feet.x - p.totalHeight * 0.10f + swingL, feet.y + p.shin * 0.55f),
                footR = Vec2(feet.x + p.totalHeight * 0.10f + swingR, feet.y + p.shin * 0.55f),
                handL = Vec2(feet.x - p.totalHeight * 0.24f, feet.y - p.totalHeight * 0.04f),
                handR = Vec2(feet.x + p.totalHeight * 0.24f, feet.y - p.totalHeight * 0.04f)
            )
        )
    }

    private fun sleeping(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.time
        val curl = (sin(input.behaviourTime * 0.5f).coerceAtLeast(0f)) * 0.15f
        // Lying on his side, knees drawn up, slow breathing.
        val pelvis = Vec2(feet.x, feet.y - p.totalHeight * 0.13f)
        val headRest = Vec2(
            feet.x + input.facing * p.totalHeight * 0.34f,
            feet.y - p.totalHeight * 0.10f + sin(t * 0.8f) * 2f
        )
        return builder.build(
            PoseBuilder.Parameters(
                pelvis = pelvis,
                facing = input.facing,
                torsoLean = 1.25f + curl,
                headTurn = 0.5f,
                headTilt = 0.3f,
                breath = (sin(t * 0.8f) * 0.5f + 0.5f),
                footL = Vec2(feet.x - input.facing * p.totalHeight * 0.30f, feet.y - 4f),
                footR = Vec2(feet.x - input.facing * p.totalHeight * 0.22f, feet.y - p.totalHeight * 0.07f),
                handL = headRest + Vec2(-input.facing * 10f, 14f),
                handR = Vec2(feet.x + input.facing * p.totalHeight * 0.16f, feet.y - 6f),
                shrug = 0.2f
            )
        )
    }

    private fun waving(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.time
        val waveHand = Vec2(
            feet.x + input.facing * p.totalHeight * 0.30f +
                sin(t * 9f) * p.totalHeight * 0.09f,
            feet.y - p.totalHeight * 1.02f
        )
        val bounce = abs(sin(t * 4.5f)) * p.totalHeight * 0.03f *
            (0.4f + input.excitement)
        return builder.build(
            standingParams(
                feet = feet,
                input = input,
                pelvisDrop = -bounce,
                torsoLean = 0.05f,
                handL = Vec2(feet.x - input.facing * p.totalHeight * 0.20f, feet.y - p.totalHeight * 0.40f),
                handR = waveHand,
                headTilt = sin(t * 4.5f) * 0.12f
            )
        )
    }

    private fun airborne(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val falling = input.behaviour == Behaviour.FALL
        val t = input.time
        val flail = if (falling) sin(t * 14f) * p.totalHeight * 0.12f else 0f
        val legTrail = if (falling) p.totalHeight * 0.10f else p.totalHeight * 0.05f
        return builder.build(
            standingParams(
                feet = feet,
                input = input,
                pelvisDrop = p.totalHeight * 0.06f,
                torsoLean = if (falling) -0.25f else 0.18f,
                footSpread = 0.30f,
                handL = Vec2(feet.x - p.totalHeight * 0.34f, feet.y - p.totalHeight * 0.95f + flail),
                handR = Vec2(feet.x + p.totalHeight * 0.34f, feet.y - p.totalHeight * 0.95f - flail)
            ).copy(
                footL = Vec2(feet.x - p.totalHeight * 0.16f, feet.y + legTrail),
                footR = Vec2(feet.x + p.totalHeight * 0.20f, feet.y + legTrail * 0.6f)
            )
        )
    }

    private fun climbing(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val phase = input.time * 5.2f
        val reachUp = p.totalHeight * 0.98f
        fun hand(phaseOffset: Float, side: Float): Vec2 {
            val cycle = sin(phase + phaseOffset)
            return Vec2(
                feet.x + input.facing * p.totalHeight * 0.16f + side * p.totalHeight * 0.08f,
                feet.y - reachUp + (cycle * 0.5f + 0.5f) * p.totalHeight * 0.30f
            )
        }
        fun foot(phaseOffset: Float, side: Float): Vec2 {
            val cycle = sin(phase + phaseOffset + PI.toFloat())
            return Vec2(
                feet.x + input.facing * p.totalHeight * 0.10f + side * p.totalHeight * 0.09f,
                feet.y - (cycle * 0.5f + 0.5f) * p.totalHeight * 0.22f
            )
        }
        return builder.build(
            standingParams(
                feet = feet,
                input = input,
                pelvisDrop = p.totalHeight * 0.05f,
                torsoLean = 0.42f,
                handL = hand(0f, -1f),
                handR = hand(PI.toFloat(), 1f)
            ).copy(footL = foot(0f, -1f), footR = foot(PI.toFloat(), 1f))
        )
    }

    private fun reaching(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val target = input.reachTarget
            ?: Vec2(feet.x + input.facing * p.totalHeight * 0.4f, feet.y - p.totalHeight * 0.7f)
        // Lean toward the target; the far arm balances behind him.
        val lean = ((target.x - feet.x) * input.facing / (p.totalHeight * 1.2f))
            .clamp(-0.2f, 0.75f)
        val stretch = sin(input.behaviourTime * 2.4f) * p.totalHeight * 0.02f
        return builder.build(
            standingParams(
                feet = feet,
                input = input,
                pelvisDrop = p.totalHeight * 0.03f,
                torsoLean = lean,
                footSpread = 0.34f,
                handL = Vec2(feet.x - input.facing * p.totalHeight * 0.30f, feet.y - p.totalHeight * 0.45f),
                handR = target + Vec2(input.facing * stretch, 0f)
            )
        )
    }

    private fun watchingTyping(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.time
        val speed = input.typingSpeed.clamp(0f, 1f)
        // He mimes typing along, faster when the user types faster, and
        // bounces with excitement. He never sees what is typed.
        val tapRate = lerp(3f, 13f, speed)
        val bobL = sin(t * tapRate * 2f) * p.totalHeight * 0.035f
        val bobR = sin(t * tapRate * 2f + PI.toFloat()) * p.totalHeight * 0.035f
        val bounce = abs(sin(t * lerp(2f, 7f, speed))) * p.totalHeight * 0.035f * speed
        val keyboardY = feet.y - p.totalHeight * 0.46f
        return builder.build(
            standingParams(
                feet = feet,
                input = input,
                pelvisDrop = p.totalHeight * 0.04f - bounce,
                torsoLean = 0.28f + speed * 0.12f,
                handL = Vec2(feet.x + input.facing * p.totalHeight * 0.26f, keyboardY + bobL),
                handR = Vec2(feet.x + input.facing * p.totalHeight * 0.38f, keyboardY + bobR),
                headTurn = 0.55f,
                shrug = speed * 0.4f
            )
        )
    }

    private fun lookingAround(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.behaviourTime
        // Head sweeps side to side with pauses, hand shading eyes sometimes.
        val sweep = sin(t * 0.9f + input.variationSeed)
        val headTurn = (sweep * 1.05f).clamp(-1.1f, 1.1f)
        val shading = if (sin(t * 0.45f + input.variationSeed * 2f) > 0.55f) 1f else 0f
        return builder.build(
            standingParams(
                feet = feet,
                input = input,
                torsoLean = 0.04f,
                handL = Vec2(feet.x - p.totalHeight * 0.20f, feet.y - p.totalHeight * 0.40f),
                handR = Vec2(
                    feet.x + input.facing * p.totalHeight * lerp(0.20f, 0.24f, shading),
                    feet.y - p.totalHeight * lerp(0.40f, 0.94f, shading)
                ),
                headTurn = headTurn,
                headTilt = sin(t * 1.7f) * 0.10f
            )
        )
    }

    private fun stretching(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val progress = (input.behaviourTime / 2.2f).clamp(0f, 1f)
        val arc = sin(progress * PI.toFloat())
        return builder.build(
            standingParams(
                feet = feet,
                input = input,
                pelvisDrop = -arc * p.totalHeight * 0.05f,
                torsoLean = -arc * 0.22f,
                footSpread = 0.22f,
                handL = Vec2(feet.x - p.totalHeight * 0.16f, feet.y - p.totalHeight * (0.45f + arc * 0.62f)),
                handR = Vec2(feet.x + p.totalHeight * 0.16f, feet.y - p.totalHeight * (0.45f + arc * 0.62f)),
                headTurn = -arc * 0.4f,
                shrug = arc
            )
        )
    }

    private fun scratching(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.time
        val scratch = sin(t * 11f) * p.totalHeight * 0.045f
        return builder.build(
            standingParams(
                feet = feet,
                input = input,
                torsoLean = 0.08f,
                handL = Vec2(feet.x - p.totalHeight * 0.20f, feet.y - p.totalHeight * 0.40f),
                handR = Vec2(
                    feet.x + input.facing * p.totalHeight * 0.10f + scratch,
                    feet.y - p.totalHeight * 0.96f
                ),
                headTilt = 0.28f + sin(t * 11f) * 0.04f
            )
        )
    }

    private fun dangling(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.time
        val kickL = sin(t * 7f) * p.totalHeight * 0.14f
        val kickR = sin(t * 7f + PI.toFloat()) * p.totalHeight * 0.14f
        // Held by the user: arms up gripping, legs kicking.
        return builder.build(
            standingParams(
                feet = feet,
                input = input,
                pelvisDrop = p.totalHeight * 0.10f,
                torsoLean = sin(t * 3f) * 0.15f,
                handL = Vec2(feet.x - p.totalHeight * 0.14f, feet.y - p.totalHeight * 1.12f),
                handR = Vec2(feet.x + p.totalHeight * 0.14f, feet.y - p.totalHeight * 1.12f)
            ).copy(
                footL = Vec2(feet.x - p.totalHeight * 0.12f + kickL, feet.y + p.totalHeight * 0.06f),
                footR = Vec2(feet.x + p.totalHeight * 0.12f + kickR, feet.y + p.totalHeight * 0.06f)
            )
        )
    }

    private fun gettingUp(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val progress = (input.behaviourTime / 1.1f).clamp(0f, 1f)
        val eased = progress * progress * (3f - 2f * progress)
        return builder.build(
            standingParams(
                feet = feet,
                input = input,
                pelvisDrop = (1f - eased) * p.totalHeight * 0.34f,
                torsoLean = (1f - eased) * 0.7f,
                footSpread = lerp(0.42f, 0.16f, eased),
                handL = Vec2(
                    feet.x - p.totalHeight * 0.26f,
                    feet.y - p.totalHeight * lerp(0.08f, 0.40f, eased)
                ),
                handR = Vec2(
                    feet.x + p.totalHeight * 0.26f,
                    feet.y - p.totalHeight * lerp(0.08f, 0.40f, eased)
                )
            )
        )
    }
    // ------------------------------------------- secondary motion layer

    /**
     * Head lag, arm pendulum and squash/stretch springs. The root moves
     * first; head and hands trail behind and overshoot, which is most of
     * what makes a stick figure feel alive instead of puppet-like.
     */
    private fun applySecondaryMotion(pose: Pose, feet: Vec2, input: MotionInput, dt: Float) {
        val p = proportions
        val rootVelocity = if (dt > 0f) (feet - lastFeet) / dt else Vec2.ZERO
        lastFeet = feet

        // Head spring: pulled opposite root acceleration, damped.
        val headTarget = Vec2(
            (-rootVelocity.x * 0.018f).clamp(-p.totalHeight * 0.07f, p.totalHeight * 0.07f),
            (-rootVelocity.y * 0.010f).clamp(-p.totalHeight * 0.05f, p.totalHeight * 0.05f)
        )
        val headAccel = (headTarget - headLag) * 90f - headLagVelocity * 11f
        headLagVelocity += headAccel * dt
        headLag += headLagVelocity * dt
        pose[Joint.HEAD] = pose[Joint.HEAD] + headLag
        pose[Joint.NECK] = pose[Joint.NECK] + headLag * 0.45f

        // Arm pendulums swing from root motion when arms are free.
        val freeArms = input.behaviour in setOf(
            Behaviour.IDLE, Behaviour.WALK, Behaviour.RUN, Behaviour.TIPTOE,
            Behaviour.LOOK_AROUND, Behaviour.SULK, Behaviour.HIDE
        )
        if (freeArms) {
            val drive = (-rootVelocity.x * 0.00045f).clamp(-0.5f, 0.5f)
            armPendulumVelL += ((drive - armPendulumL) * 55f - armPendulumVelL * 6.5f) * dt
            armPendulumVelR += ((drive - armPendulumR) * 55f - armPendulumVelR * 6.5f) * dt
            armPendulumL += armPendulumVelL * dt
            armPendulumR += armPendulumVelR * dt
            val swingPx = p.totalHeight * 0.10f
            pose[Joint.WRIST_L] = pose[Joint.WRIST_L] + Vec2(armPendulumL * swingPx, 0f)
            pose[Joint.WRIST_R] = pose[Joint.WRIST_R] + Vec2(armPendulumR * swingPx, 0f)
            pose[Joint.ELBOW_L] = pose[Joint.ELBOW_L] + Vec2(armPendulumL * swingPx * 0.4f, 0f)
            pose[Joint.ELBOW_R] = pose[Joint.ELBOW_R] + Vec2(armPendulumR * swingPx * 0.4f, 0f)
        }

        // Squash spring: landing compresses him, then he boings back.
        val squashTarget = input.squash.clamp(0f, 1f)
        squashVelocity += ((squashTarget - squashSpring) * 160f - squashVelocity * 13f) * dt
        squashSpring = (squashSpring + squashVelocity * dt).clamp(-0.35f, 1f)
        if (abs(squashSpring) > 0.01f) {
            val feetY = pose.lowestY()
            for (joint in Joint.values()) {
                val point = pose[joint]
                val heightAboveFeet = feetY - point.y
                pose[joint] = Vec2(
                    point.x + (point.x - feet.x) * squashSpring * 0.10f,
                    feetY - heightAboveFeet * (1f - squashSpring * 0.16f)
                )
            }
        }
    }

    /** A footstep lands each half gait cycle while actually moving. */
    private fun trackFootsteps(input: MotionInput) {
        if (abs(input.speedX) < 25f || !input.grounded) return
        val halfCycle = (gaitPhase / PI.toFloat()).toLong()
        if (halfCycle != lastGaitHalfCycle) {
            lastGaitHalfCycle = halfCycle
            footstepCount++
            lastFootstepSide = if (halfCycle % 2L == 0L) -1 else 1
        }
    }

    // --------------------------------------------- round-2 behaviours

    private fun dancing(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.time
        val tempo = lerp(2.2f, 4.2f, input.personality.playfulness) *
            (0.8f + input.excitement * 0.6f)
        val beat = sin(t * tempo * PI.toFloat())
        val bounce = abs(beat) * p.totalHeight * 0.055f
        val sway = sin(t * tempo * PI.toFloat() * 0.5f + input.variationSeed) *
            p.totalHeight * 0.07f
        // Arms trace generated circles, opposite phases, never identical
        // because noise bends the radius.
        fun danceHand(phase: Float, side: Float): Vec2 {
            val radius = p.totalHeight * (0.26f +
                SmoothNoise.value(input.variationSeed, t * 0.9f + phase) * 0.05f)
            return Vec2(
                feet.x + sway + side * p.totalHeight * 0.10f +
                    cos(t * tempo * PI.toFloat() + phase) * radius,
                feet.y - p.totalHeight * 0.78f +
                    sin(t * tempo * PI.toFloat() + phase) * radius * 0.8f
            )
        }
        val stepOut = (sin(t * tempo * PI.toFloat()) * 0.5f + 0.5f) *
            p.totalHeight * 0.16f
        return builder.build(
            standingParams(
                feet = Vec2(feet.x + sway, feet.y),
                input = input,
                pelvisDrop = -bounce,
                torsoLean = sin(t * tempo * PI.toFloat() * 0.5f) * 0.20f,
                handL = danceHand(0f, -1f),
                handR = danceHand(PI.toFloat(), 1f),
                headTilt = sin(t * tempo * PI.toFloat()) * 0.22f,
                shrug = abs(beat) * 0.5f
            ).copy(
                footL = Vec2(feet.x + sway - p.totalHeight * 0.10f - stepOut, feet.y),
                footR = Vec2(feet.x + sway + p.totalHeight * 0.10f + stepOut, feet.y -
                    maxOf(0f, sin(t * tempo * PI.toFloat() * 2f)) * p.totalHeight * 0.05f)
            )
        )
    }

    private fun yawning(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        // One slow arc: inhale, hand to mouth, head back, shudder, done.
        val progress = (input.behaviourTime / 2.6f).clamp(0f, 1f)
        val arc = sin(progress * PI.toFloat())
        val shudder = if (progress in 0.55f..0.8f) {
            sin(input.time * 26f) * p.totalHeight * 0.008f
        } else 0f
        return builder.build(
            standingParams(
                feet = Vec2(feet.x + shudder, feet.y),
                input = input,
                pelvisDrop = arc * p.totalHeight * 0.02f,
                torsoLean = -arc * 0.16f,
                handL = Vec2(feet.x - p.totalHeight * 0.20f, feet.y - p.totalHeight * 0.40f),
                handR = Vec2(
                    feet.x + input.facing * p.totalHeight * lerp(0.20f, 0.13f, arc),
                    feet.y - p.totalHeight * lerp(0.40f, 0.88f, arc)
                ),
                headTurn = -arc * 0.35f,
                shrug = arc * 0.7f
            )
        )
    }

    private fun sneezing(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        // Build-up lean back with fluttering hands, then a violent fold.
        val t = input.behaviourTime
        val build = (t / 0.9f).clamp(0f, 1f)
        val blast = if (t > 0.9f) {
            val since = t - 0.9f
            kotlin.math.exp(-since * 7f) * sin(since * 22f).coerceAtLeast(0f)
        } else 0f
        val flutter = sin(input.time * 30f) * build * p.totalHeight * 0.02f
        return builder.build(
            standingParams(
                feet = feet,
                input = input,
                pelvisDrop = blast * p.totalHeight * 0.07f,
                torsoLean = -build * 0.30f + blast * 0.85f,
                footSpread = 0.30f,
                handL = Vec2(feet.x - p.totalHeight * 0.24f + flutter, feet.y - p.totalHeight * 0.62f),
                handR = Vec2(
                    feet.x + input.facing * p.totalHeight * lerp(0.24f, 0.16f, blast),
                    feet.y - p.totalHeight * lerp(0.62f, 0.84f, blast)
                ),
                headTurn = -build * 0.5f + blast * 0.7f,
                shrug = build
            )
        )
    }

    private fun shivering(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.time
        val tremble = sin(t * 34f + input.variationSeed) * p.totalHeight * 0.010f +
            SmoothNoise.value(input.variationSeed, t * 6f) * p.totalHeight * 0.008f
        // Arms wrapped around himself, knees together, head tucked.
        return builder.build(
            standingParams(
                feet = Vec2(feet.x + tremble, feet.y),
                input = input,
                pelvisDrop = p.totalHeight * 0.07f,
                torsoLean = 0.34f,
                footSpread = 0.07f,
                handL = Vec2(feet.x + p.totalHeight * 0.13f, feet.y - p.totalHeight * 0.58f),
                handR = Vec2(feet.x - p.totalHeight * 0.13f, feet.y - p.totalHeight * 0.52f),
                headTurn = 0.45f,
                headTilt = 0.2f,
                shrug = 1f
            )
        )
    }

    private fun celebrating(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.time
        val hop = abs(sin(t * 6.5f)) * p.totalHeight * 0.10f
        val fistPump = sin(t * 13f) * p.totalHeight * 0.05f
        return builder.build(
            standingParams(
                feet = feet,
                input = input,
                pelvisDrop = -hop,
                torsoLean = -0.10f,
                footSpread = 0.34f,
                handL = Vec2(feet.x - p.totalHeight * 0.30f, feet.y - p.totalHeight * 1.06f + fistPump),
                handR = Vec2(feet.x + p.totalHeight * 0.30f, feet.y - p.totalHeight * 1.06f - fistPump),
                headTurn = -0.3f,
                shrug = 0.6f
            )
        )
    }

    private fun sulking(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.time
        // Sitting, knees hugged, chin down, occasional heavy sigh droop.
        val sigh = (sin(t * 0.55f + input.variationSeed) * 0.5f + 0.5f)
        val pelvis = Vec2(feet.x, feet.y - p.thigh * 0.42f)
        return builder.build(
            PoseBuilder.Parameters(
                pelvis = pelvis,
                facing = input.facing,
                torsoLean = 0.48f + sigh * 0.14f,
                headTurn = 0.55f,
                headTilt = 0.24f,
                breath = breath(input),
                footL = Vec2(feet.x - p.totalHeight * 0.13f, feet.y),
                footR = Vec2(feet.x + p.totalHeight * 0.13f, feet.y),
                handL = Vec2(feet.x - p.totalHeight * 0.15f, feet.y - p.totalHeight * 0.16f),
                handR = Vec2(feet.x + p.totalHeight * 0.15f, feet.y - p.totalHeight * 0.16f),
                shrug = 0.55f
            )
        )
    }

    private fun peeking(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.behaviourTime
        // Lean out from behind an edge, look, duck back, lean further.
        val leanOut = (sin(t * 1.15f + input.variationSeed) * 0.5f + 0.5f)
        val eased = leanOut * leanOut * (3f - 2f * leanOut)
        return builder.build(
            standingParams(
                feet = feet,
                input = input,
                pelvisDrop = p.totalHeight * 0.05f,
                torsoLean = eased * 0.62f,
                footSpread = 0.20f,
                handL = Vec2(
                    feet.x + input.facing * p.totalHeight * 0.20f,
                    feet.y - p.totalHeight * 0.72f
                ),
                handR = Vec2(
                    feet.x + input.facing * p.totalHeight * 0.22f,
                    feet.y - p.totalHeight * 0.40f
                ),
                headTurn = eased * 0.5f,
                headTilt = 0.3f * eased
            )
        )
    }

    private fun pushing(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.time
        // Both hands on the element, body angled, legs driving, strain
        // tremble. He pushes against UI, he never activates it.
        val strain = sin(t * 17f) * p.totalHeight * 0.008f
        val drive = sin(t * 2.6f) * p.totalHeight * 0.03f
        val wallX = feet.x + input.facing * p.totalHeight * 0.42f
        return builder.build(
            standingParams(
                feet = Vec2(feet.x + drive, feet.y),
                input = input,
                pelvisDrop = p.totalHeight * 0.06f,
                torsoLean = 0.58f,
                footSpread = 0.44f,
                handL = Vec2(wallX, feet.y - p.totalHeight * 0.66f + strain),
                handR = Vec2(wallX, feet.y - p.totalHeight * 0.52f - strain),
                headTurn = 0.25f,
                shrug = 0.8f
            ).copy(
                footL = Vec2(feet.x - input.facing * p.totalHeight * 0.26f, feet.y),
                footR = Vec2(feet.x + input.facing * p.totalHeight * 0.10f, feet.y)
            )
        )
    }

    private fun hanging(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.time
        // Hanging by both hands from an element's bottom edge; feet here
        // is the grip point, body swings below it like a pendulum.
        val swing = sin(t * 1.9f + input.variationSeed) * 0.34f
        val gripY = feet.y
        val pelvis = Vec2(
            feet.x + sin(swing) * p.totalHeight * 0.72f,
            gripY + cos(swing) * p.totalHeight * 0.72f
        )
        val kick = sin(t * 3.8f) * p.totalHeight * 0.08f
        return builder.build(
            PoseBuilder.Parameters(
                pelvis = pelvis,
                facing = input.facing,
                torsoLean = -swing * 0.7f,
                headTurn = headTurnToward(pelvis, input),
                breath = breath(input),
                footL = Vec2(pelvis.x - p.totalHeight * 0.10f + kick, pelvis.y + p.legLength * 0.92f),
                footR = Vec2(pelvis.x + p.totalHeight * 0.10f - kick, pelvis.y + p.legLength * 0.92f),
                handL = Vec2(feet.x - p.totalHeight * 0.09f, gripY),
                handR = Vec2(feet.x + p.totalHeight * 0.09f, gripY),
                shrug = 1f
            )
        )
    }

    private fun swinging(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.time
        // Sitting on an edge swinging legs with real pendulum timing:
        // legs lag the body sway, amplitude grows then settles.
        val energy = (sin(input.behaviourTime * 0.35f) * 0.5f + 0.5f)
        val amplitude = lerp(0.35f, 1f, energy) * p.totalHeight * 0.20f
        val legSwing = sin(t * 2.35f) * amplitude
        val legSwingLag = sin(t * 2.35f - 0.55f) * amplitude
        val pelvis = Vec2(
            feet.x + sin(t * 2.35f - 0.3f) * p.totalHeight * 0.02f,
            feet.y - p.thigh * 0.5f
        )
        return builder.build(
            PoseBuilder.Parameters(
                pelvis = pelvis,
                facing = input.facing,
                torsoLean = 0.06f + sin(t * 2.35f - 0.8f) * 0.10f,
                headTurn = headTurnToward(pelvis, input),
                headTilt = SmoothNoise.value(input.variationSeed, t * 0.4f) * 0.16f,
                breath = breath(input),
                footL = Vec2(feet.x - p.totalHeight * 0.09f + legSwing, feet.y + p.shin * 0.62f),
                footR = Vec2(feet.x + p.totalHeight * 0.09f + legSwingLag, feet.y + p.shin * 0.62f),
                handL = Vec2(feet.x - p.totalHeight * 0.25f, feet.y - p.totalHeight * 0.03f),
                handR = Vec2(feet.x + p.totalHeight * 0.25f, feet.y - p.totalHeight * 0.03f)
            )
        )
    }

    private fun rolling(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        // Tucked ball rolling: whole pose rotates around the pelvis.
        val rollAngle = input.time * 5.5f * input.facing
        val pelvis = Vec2(feet.x, feet.y - p.totalHeight * 0.24f)
        val tucked = builder.build(
            PoseBuilder.Parameters(
                pelvis = pelvis,
                facing = input.facing,
                torsoLean = 0.9f,
                headTurn = 0.6f,
                breath = breath(input),
                footL = Vec2(pelvis.x - p.totalHeight * 0.10f, pelvis.y + p.totalHeight * 0.16f),
                footR = Vec2(pelvis.x + p.totalHeight * 0.06f, pelvis.y + p.totalHeight * 0.20f),
                handL = Vec2(pelvis.x - p.totalHeight * 0.14f, pelvis.y + p.totalHeight * 0.10f),
                handR = Vec2(pelvis.x + p.totalHeight * 0.14f, pelvis.y + p.totalHeight * 0.06f),
                shrug = 0.8f
            )
        )
        for (joint in Joint.values()) {
            val point = tucked[joint]
            tucked[joint] = pelvis + (point - pelvis).rotated(rollAngle)
        }
        return tucked
    }

    private fun crawling(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val phase = gaitPhase * 1.4f
        val pelvis = Vec2(feet.x, feet.y - p.totalHeight * 0.30f)
        fun limb(phaseOffset: Float, reach: Float, side: Float): Vec2 {
            val cycle = sin(phase + phaseOffset)
            val lift = maxOf(0f, cos(phase + phaseOffset)) * p.totalHeight * 0.07f
            return Vec2(
                feet.x + input.facing * reach + cycle * p.totalHeight * 0.14f,
                feet.y - lift + side * 2f
            )
        }
        return builder.build(
            PoseBuilder.Parameters(
                pelvis = pelvis,
                facing = input.facing,
                torsoLean = 1.05f,
                headTurn = -0.55f,
                breath = breath(input),
                footL = limb(PI.toFloat(), -p.totalHeight * 0.34f, -1f),
                footR = limb(0f, -p.totalHeight * 0.34f, 1f),
                handL = limb(0f, p.totalHeight * 0.36f, -1f),
                handR = limb(PI.toFloat(), p.totalHeight * 0.36f, 1f)
            )
        )
    }

    private fun tiptoeing(feet: Vec2, input: MotionInput, speedFactor: Float): Pose {
        val p = proportions
        // Sneaking: high slow steps, arms out for balance, head swivelling
        // to check nobody is watching. Shy figures tiptoe more.
        val phase = gaitPhase * 0.85f
        fun foot(phaseOffset: Float): Vec2 {
            val swing = sin(phase + phaseOffset)
            val lift = maxOf(0f, cos(phase + phaseOffset)) * p.legLength * 0.30f
            return Vec2(feet.x + swing * p.legLength * 0.34f * input.facing, feet.y - lift)
        }
        val balanceWobble = sin(input.time * 2.2f) * p.totalHeight * 0.05f
        return builder.build(
            standingParams(
                feet = feet,
                input = input,
                pelvisDrop = -p.totalHeight * 0.035f,
                torsoLean = 0.30f,
                handL = Vec2(feet.x - p.totalHeight * 0.36f, feet.y - p.totalHeight * 0.62f + balanceWobble),
                handR = Vec2(feet.x + p.totalHeight * 0.36f, feet.y - p.totalHeight * 0.62f - balanceWobble),
                headTurn = sin(input.time * 1.4f + input.variationSeed) * 0.85f
            ).copy(footL = foot(0f), footR = foot(PI.toFloat()))
        )
    }

    private fun stumbling(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.behaviourTime
        // Trip: pitch forward, windmill arms, recovery steps, straighten.
        val progress = (t / 1.3f).clamp(0f, 1f)
        val pitch = sin(progress * PI.toFloat()) * (0.55f + input.imbalance * 0.4f)
        val windmill = input.time * 16f
        fun windmillHand(phase: Float): Vec2 = Vec2(
            feet.x + cos(windmill + phase) * p.totalHeight * 0.34f,
            feet.y - p.totalHeight * 0.72f + sin(windmill + phase) * p.totalHeight * 0.30f
        )
        val recoveryStep = sin(progress * PI.toFloat() * 3f) * p.totalHeight * 0.18f
        return builder.build(
            standingParams(
                feet = feet,
                input = input,
                pelvisDrop = pitch * p.totalHeight * 0.10f,
                torsoLean = pitch,
                handL = windmillHand(0f),
                handR = windmillHand(PI.toFloat()),
                headTurn = -pitch * 0.5f,
                shrug = pitch
            ).copy(
                footL = Vec2(feet.x - p.totalHeight * 0.12f + recoveryStep * input.facing, feet.y),
                footR = Vec2(feet.x + p.totalHeight * 0.12f - recoveryStep * input.facing, feet.y)
            )
        )
    }

    private fun wakingUp(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        // Sequence: stir, sit up rubbing eyes, big stretch, shake awake.
        val t = input.behaviourTime
        val sitUp = (t / 1.2f).clamp(0f, 1f)
        val stretchPhase = ((t - 1.2f) / 1.6f).clamp(0f, 1f)
        val stretchArc = sin(stretchPhase * PI.toFloat())
        val shake = if (t > 2.8f) sin(input.time * 24f) * p.totalHeight * 0.012f else 0f
        val pelvisDrop = lerp(p.totalHeight * 0.42f, 0f, sitUp * sitUp) -
            stretchArc * p.totalHeight * 0.04f
        val rubEyes = (1f - stretchPhase) * sitUp
        return builder.build(
            standingParams(
                feet = Vec2(feet.x + shake, feet.y),
                input = input,
                pelvisDrop = pelvisDrop,
                torsoLean = lerp(0.85f, -0.14f, stretchArc),
                handL = Vec2(
                    feet.x - p.totalHeight * lerp(0.10f, 0.18f, stretchArc),
                    feet.y - p.totalHeight * lerp(0.82f, 1.10f, stretchArc) +
                        sin(input.time * 9f) * rubEyes * p.totalHeight * 0.02f
                ),
                handR = Vec2(
                    feet.x + p.totalHeight * lerp(0.10f, 0.18f, stretchArc),
                    feet.y - p.totalHeight * lerp(0.82f, 1.10f, stretchArc) -
                        sin(input.time * 9f) * rubEyes * p.totalHeight * 0.02f
                ),
                headTurn = lerp(0.5f, -0.3f, stretchArc),
                shrug = stretchArc
            )
        )
    }

    private fun lyingDown(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.time
        // Awake lying: head propped on one hand, top leg swinging,
        // watching the world go by. Not sleep — daydreaming.
        val pelvis = Vec2(feet.x, feet.y - p.totalHeight * 0.12f)
        val legSwing = sin(t * 2.1f + input.variationSeed) * p.totalHeight * 0.12f
        return builder.build(
            PoseBuilder.Parameters(
                pelvis = pelvis,
                facing = input.facing,
                torsoLean = 1.18f,
                headTurn = headTurnToward(pelvis, input, defaultTurn = 0.2f),
                headTilt = 0.35f,
                breath = breath(input),
                footL = Vec2(feet.x - input.facing * p.totalHeight * 0.38f, feet.y - 3f),
                footR = Vec2(
                    feet.x - input.facing * p.totalHeight * 0.30f + legSwing,
                    feet.y - p.totalHeight * 0.20f
                ),
                handL = Vec2(
                    feet.x + input.facing * p.totalHeight * 0.30f,
                    feet.y - p.totalHeight * 0.20f
                ),
                handR = Vec2(feet.x + input.facing * p.totalHeight * 0.10f, feet.y - 5f),
                shrug = 0.3f
            )
        )
    }

    private fun hiding(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.time
        // Crouched small behind an edge, hands over head, trembling a
        // little, one eye peeking out now and then.
        val tremble = sin(t * 21f) * input.personality.shyness * p.totalHeight * 0.008f
        val peekEye = (sin(t * 0.7f + input.variationSeed) * 0.5f + 0.5f)
        return builder.build(
            standingParams(
                feet = Vec2(feet.x + tremble, feet.y),
                input = input,
                pelvisDrop = p.totalHeight * 0.30f,
                torsoLean = 0.62f,
                footSpread = 0.26f,
                handL = Vec2(feet.x - p.totalHeight * 0.08f, feet.y - p.totalHeight * 0.62f),
                handR = Vec2(feet.x + p.totalHeight * 0.08f, feet.y - p.totalHeight * 0.62f),
                headTurn = 0.35f + peekEye * 0.45f,
                headTilt = 0.3f,
                shrug = 1f
            )
        )
    }

    private fun followingFinger(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val finger = input.fingerTarget
            ?: Vec2(feet.x + input.facing * p.totalHeight, feet.y - p.totalHeight * 0.6f)
        // Reaches toward the finger with the nearer hand, other arm
        // trailing, body leaning after it like a curious cat.
        val reach = finger + Vec2(0f, p.totalHeight * 0.04f)
        val lean = ((finger.x - feet.x) * input.facing / (p.totalHeight * 1.4f))
            .clamp(-0.25f, 0.65f)
        return builder.build(
            standingParams(
                feet = feet,
                input = input,
                pelvisDrop = p.totalHeight * 0.03f,
                torsoLean = lean,
                footSpread = 0.26f,
                handL = Vec2(feet.x - input.facing * p.totalHeight * 0.28f, feet.y - p.totalHeight * 0.42f),
                handR = reach,
                headTurn = headTurnToward(feet, input.copy(lookTarget = finger))
            )
        )
    }

    private fun pokeReacting(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.behaviourTime
        val recoil = kotlin.math.exp(-t * 5f) * sin(t * 18f)
        val shy = input.personality.shyness
        // Reaction depends on where he was poked: head poke = duck and
        // cover, torso = giggle squirm, arm = shake it, leg = hop.
        return when (input.pokedPart) {
            BodyPart.HEAD -> builder.build(
                standingParams(
                    feet = feet,
                    input = input,
                    pelvisDrop = (0.10f + recoil * 0.05f) * p.totalHeight,
                    torsoLean = 0.30f + recoil * 0.15f,
                    handL = Vec2(feet.x - p.totalHeight * 0.12f, feet.y - p.totalHeight * 0.92f),
                    handR = Vec2(feet.x + p.totalHeight * 0.12f, feet.y - p.totalHeight * 0.92f),
                    headTilt = 0.35f,
                    shrug = 1f
                )
            )
            BodyPart.LEG -> builder.build(
                standingParams(
                    feet = feet,
                    input = input,
                    pelvisDrop = -abs(sin(t * 9f)) * p.totalHeight * 0.06f,
                    torsoLean = 0.12f,
                    handL = Vec2(feet.x - p.totalHeight * 0.32f, feet.y - p.totalHeight * 0.70f),
                    handR = Vec2(feet.x + p.totalHeight * 0.32f, feet.y - p.totalHeight * 0.70f)
                ).copy(
                    footL = Vec2(feet.x - p.totalHeight * 0.10f, feet.y),
                    footR = Vec2(
                        feet.x + p.totalHeight * 0.16f,
                        feet.y - abs(sin(t * 9f)) * p.totalHeight * 0.22f
                    )
                )
            )
            BodyPart.ARM -> builder.build(
                standingParams(
                    feet = feet,
                    input = input,
                    torsoLean = -0.12f,
                    handL = Vec2(feet.x - p.totalHeight * 0.20f, feet.y - p.totalHeight * 0.40f),
                    handR = Vec2(
                        feet.x + input.facing * p.totalHeight * 0.34f +
                            sin(input.time * 22f) * p.totalHeight * 0.06f,
                        feet.y - p.totalHeight * 0.58f
                    ),
                    headTurn = 0.6f
                )
            )
            else -> builder.build(
                standingParams(
                    feet = Vec2(feet.x + recoil * p.totalHeight * 0.05f * (0.5f + shy), feet.y),
                    input = input,
                    pelvisDrop = p.totalHeight * 0.05f,
                    torsoLean = recoil * 0.28f,
                    handL = Vec2(feet.x - p.totalHeight * 0.16f, feet.y - p.totalHeight * 0.50f),
                    handR = Vec2(feet.x + p.totalHeight * 0.16f, feet.y - p.totalHeight * 0.50f),
                    headTilt = recoil * 0.25f,
                    shrug = 0.7f
                )
            )
        }
    }

    private fun sitDangling(feet: Vec2, input: MotionInput): Pose {
        // Edge sitting with leg-swing physics lives in swinging(); this
        // variant is calmer, for long sits watching the user.
        val p = proportions
        val t = input.time
        val swing = sin(t * 1.7f + input.variationSeed) * p.totalHeight * 0.13f
        val swingLag = sin(t * 1.7f - 0.7f + input.variationSeed) * p.totalHeight * 0.13f
        val pelvis = Vec2(feet.x, feet.y - p.thigh * 0.52f)
        return builder.build(
            PoseBuilder.Parameters(
                pelvis = pelvis,
                facing = input.facing,
                torsoLean = 0.08f + SmoothNoise.value(input.variationSeed, t * 0.35f) * 0.07f,
                headTurn = headTurnToward(pelvis, input),
                headTilt = SmoothNoise.value(input.variationSeed + 4, t * 0.3f) * 0.20f,
                breath = breath(input),
                footL = Vec2(feet.x - p.totalHeight * 0.10f + swing, feet.y + p.shin * 0.58f),
                footR = Vec2(feet.x + p.totalHeight * 0.10f + swingLag, feet.y + p.shin * 0.58f),
                handL = Vec2(feet.x - p.totalHeight * 0.24f, feet.y - p.totalHeight * 0.04f),
                handR = Vec2(feet.x + p.totalHeight * 0.24f, feet.y - p.totalHeight * 0.04f)
            )
        )
    }

    private fun balancing(feet: Vec2, input: MotionInput): Pose {
        val p = proportions
        val t = input.time
        // Standing on a narrow edge: arms windmilling slowly, body
        // swaying against imbalance, one foot testing ahead.
        val sway = sin(t * 2.4f) * (0.10f + input.imbalance * 0.22f)
        val armAngle = sin(t * 2.4f + 0.6f) * p.totalHeight * 0.16f
        return builder.build(
            standingParams(
                feet = feet,
                input = input,
                pelvisDrop = p.totalHeight * 0.02f,
                torsoLean = sway,
                footSpread = 0.06f,
                handL = Vec2(feet.x - p.totalHeight * 0.40f, feet.y - p.totalHeight * 0.74f + armAngle),
                handR = Vec2(feet.x + p.totalHeight * 0.40f, feet.y - p.totalHeight * 0.74f - armAngle),
                headTurn = -sway * 0.6f,
                shrug = 0.4f
            ).copy(
                footL = Vec2(feet.x - p.totalHeight * 0.03f, feet.y),
                footR = Vec2(
                    feet.x + input.facing * p.totalHeight * 0.20f,
                    feet.y - maxOf(0f, sin(t * 1.8f)) * p.totalHeight * 0.06f
                )
            )
        )
    }

}
