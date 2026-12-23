package com.agentoxa.app.living

import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Every joint the figure is built from. */
enum class Joint {
    PELVIS, CHEST, NECK, HEAD,
    SHOULDER_L, ELBOW_L, WRIST_L,
    SHOULDER_R, ELBOW_R, WRIST_R,
    HIP_L, KNEE_L, ANKLE_L,
    HIP_R, KNEE_R, ANKLE_R
}

/** Bones connect two joints; the renderer draws exactly these segments. */
data class Bone(val from: Joint, val to: Joint)

val BONES: List<Bone> = listOf(
    Bone(Joint.PELVIS, Joint.CHEST),
    Bone(Joint.CHEST, Joint.NECK),
    Bone(Joint.NECK, Joint.HEAD),
    Bone(Joint.CHEST, Joint.SHOULDER_L),
    Bone(Joint.SHOULDER_L, Joint.ELBOW_L),
    Bone(Joint.ELBOW_L, Joint.WRIST_L),
    Bone(Joint.CHEST, Joint.SHOULDER_R),
    Bone(Joint.SHOULDER_R, Joint.ELBOW_R),
    Bone(Joint.ELBOW_R, Joint.WRIST_R),
    Bone(Joint.PELVIS, Joint.HIP_L),
    Bone(Joint.HIP_L, Joint.KNEE_L),
    Bone(Joint.KNEE_L, Joint.ANKLE_L),
    Bone(Joint.PELVIS, Joint.HIP_R),
    Bone(Joint.HIP_R, Joint.KNEE_R),
    Bone(Joint.KNEE_R, Joint.ANKLE_R)
)

/**
 * Body proportions in pixels for a figure whose standing height is
 * [totalHeight]. Proportions follow rough human ratios (head ~1/7 of
 * height, legs ~1/2) but slightly cartoonish, like a stick figure that
 * has to read clearly at small size on a phone screen.
 */
data class BodyProportions(
    val totalHeight: Float,
    val headRadius: Float,
    val neckLength: Float,
    val torsoLength: Float,
    val shoulderWidth: Float,
    val hipWidth: Float,
    val upperArm: Float,
    val forearm: Float,
    val thigh: Float,
    val shin: Float
) {
    val legLength: Float get() = thigh + shin
    val armLength: Float get() = upperArm + forearm
    /** Pelvis height above the feet when standing straight. */
    val standingPelvisHeight: Float get() = legLength * 0.97f

    companion object {
        fun forHeight(heightPx: Float): BodyProportions {
            val h = heightPx.coerceAtLeast(60f)
            return BodyProportions(
                totalHeight = h,
                // Alan Becker proportions: head clearly round but not
                // huge, long torso, legs about half the height.
                headRadius = h * 0.095f,
                neckLength = h * 0.030f,
                torsoLength = h * 0.32f,
                shoulderWidth = h * 0.08f, // side view: arms attach near one point
                hipWidth = h * 0.05f, // side view: legs attach near one point, no wide X
                upperArm = h * 0.16f,
                forearm = h * 0.15f,
                thigh = h * 0.26f,
                shin = h * 0.25f
            )
        }
    }
}

/**
 * A pose is just joint positions in screen space. The motion generator
 * produces poses; physics moves the root; the renderer draws bones
 * between joints. Nothing is a pre-recorded animation clip.
 */
class Pose {
    private val points = HashMap<Joint, Vec2>()

    operator fun get(joint: Joint): Vec2 = points[joint] ?: Vec2.ZERO
    operator fun set(joint: Joint, value: Vec2) {
        points[joint] = value
    }

    fun copy(): Pose {
        val result = Pose()
        result.points.putAll(points)
        return result
    }

    fun translate(delta: Vec2) {
        for (joint in Joint.values()) {
            points[joint]?.let { points[joint] = it + delta }
        }
    }

    /** Blend every joint toward [other]; used for smooth behaviour changes. */
    fun blendToward(other: Pose, t: Float) {
        val k = t.coerceIn(0f, 1f)
        for (joint in Joint.values()) {
            val a = points[joint] ?: continue
            val b = other.points[joint] ?: continue
            points[joint] = a.lerp(b, k)
        }
    }

    fun lowestY(): Float = maxOf(this[Joint.ANKLE_L].y, this[Joint.ANKLE_R].y)
    fun centerX(): Float = (this[Joint.PELVIS].x + this[Joint.CHEST].x) / 2f
}

/**
 * Two-bone inverse kinematics: given a shoulder/hip, segment lengths and
 * a target for the wrist/ankle, find the elbow/knee position.
 * [bendDirection] is +1 or -1 and decides which way the middle joint
 * folds (knees forward, elbows backward, like a real body).
 */
object TwoBoneIk {
    data class Solution(val middle: Vec2, val end: Vec2, val reached: Boolean)

    fun solve(
        root: Vec2,
        lengthA: Float,
        lengthB: Float,
        target: Vec2,
        bendDirection: Float
    ): Solution {
        val toTarget = target - root
        val maxReach = (lengthA + lengthB) * 0.999f
        val minReach = absF(lengthA - lengthB) * 1.001f + 0.01f
        val dist = toTarget.length.clamp(minReach, maxReach)
        val dir = if (toTarget.length < 1e-4f) Vec2.DOWN else toTarget.normalized()
        val end = root + dir * dist
        // Law of cosines for the angle at the root joint.
        val cosRoot = ((lengthA * lengthA + dist * dist - lengthB * lengthB) /
            (2f * lengthA * dist)).clamp(-1f, 1f)
        val rootAngle = acos(cosRoot)
        val baseAngle = atan2(dir.y, dir.x)
        val middleAngle = baseAngle + bendDirection * rootAngle
        val middle = root + Vec2(cos(middleAngle), sin(middleAngle)) * lengthA
        return Solution(middle, end, reached = toTarget.length <= maxReach + 0.5f)
    }
}

/**
 * Joint limits keep generated motion inside what a body can do: elbows
 * and knees only fold one way, the head cannot spin around, the torso
 * cannot fold in half. The motion generator clamps through here.
 */
object JointLimits {
    const val HEAD_TURN_MAX = 1.15f          // radians either way
    const val HEAD_TILT_MAX = 0.65f
    const val TORSO_LEAN_MAX = 0.85f
    const val SHOULDER_SWING_MAX = 2.9f
    const val ELBOW_BEND_MIN = 0.05f
    const val ELBOW_BEND_MAX = 2.65f
    const val HIP_SWING_MAX = 1.9f
    const val KNEE_BEND_MIN = 0.02f
    const val KNEE_BEND_MAX = 2.45f

    fun clampHeadTurn(value: Float): Float = value.clamp(-HEAD_TURN_MAX, HEAD_TURN_MAX)
    fun clampTorsoLean(value: Float): Float = value.clamp(-TORSO_LEAN_MAX, TORSO_LEAN_MAX)
    fun clampElbowBend(value: Float): Float = value.clamp(ELBOW_BEND_MIN, ELBOW_BEND_MAX)
    fun clampKneeBend(value: Float): Float = value.clamp(KNEE_BEND_MIN, KNEE_BEND_MAX)
}

/**
 * Builds a full pose from high-level body parameters. This is the heart
 * of the "he generates his own animation" idea: the brain/motion layer
 * decides parameters (lean, crouch, arm targets, foot targets, head
 * look direction) every frame, and this builder turns them into joints
 * with real segment lengths and IK. No two frames need to be alike.
 */
class PoseBuilder(private val proportions: BodyProportions) {

    data class Parameters(
        /** Pelvis position in screen space. */
        val pelvis: Vec2,
        /** +1 facing right, -1 facing left. */
        val facing: Float = 1f,
        /** Torso lean in radians; positive leans toward facing. */
        val torsoLean: Float = 0f,
        /** Head turn relative to torso, radians; positive toward facing. */
        val headTurn: Float = 0f,
        /** Head tilt sideways, radians (curiosity). */
        val headTilt: Float = 0f,
        /** Breathing amount 0..1, expands chest slightly. */
        val breath: Float = 0f,
        /** Where the left/right feet should be (ankle targets). */
        val footL: Vec2,
        val footR: Vec2,
        /** Where the left/right hands should be (wrist targets). */
        val handL: Vec2,
        val handR: Vec2,
        /** Shoulder shrug 0..1. */
        val shrug: Float = 0f
    )

    fun build(params: Parameters): Pose {
        val p = proportions
        val pose = Pose()
        val facing = if (params.facing >= 0f) 1f else -1f
        val lean = JointLimits.clampTorsoLean(params.torsoLean)

        // Torso: pelvis -> chest -> neck -> head centre.
        val torsoDir = Vec2(sin(lean) * facing, -cos(lean))
        val chest = params.pelvis + torsoDir * p.torsoLength
        val neck = chest + torsoDir * p.neckLength
        val headTurn = JointLimits.clampHeadTurn(params.headTurn)
        val headDirAngle = atan2(torsoDir.y, torsoDir.x) + headTurn * facing +
            params.headTilt.clamp(-JointLimits.HEAD_TILT_MAX, JointLimits.HEAD_TILT_MAX)
        val head = neck + Vec2(cos(headDirAngle), sin(headDirAngle)) * (p.headRadius * 0.92f)

        pose[Joint.PELVIS] = params.pelvis
        pose[Joint.CHEST] = chest
        pose[Joint.NECK] = neck
        pose[Joint.HEAD] = head

        // Shoulders sit perpendicular to the torso, lifted by shrug/breath.
        val shoulderAxis = torsoDir.perpendicular()
        val shoulderLift = torsoDir * (params.shrug.clamp(0f, 1f) * p.totalHeight * 0.03f)
        val breathExpand = 1f + params.breath.clamp(0f, 1f) * 0.06f
        // Screen-side convention: L is the -x side, R is the +x side,
        // matching handL/footL targets in the motion layer. The old
        // assignment put SHOULDER_L/HIP_L on +x while targets were -x,
        // so every limb crossed the body into an X (phone screenshot).
        val shoulderL = chest - shoulderAxis * (p.shoulderWidth * 0.5f * breathExpand) + shoulderLift
        val shoulderR = chest + shoulderAxis * (p.shoulderWidth * 0.5f * breathExpand) + shoulderLift
        pose[Joint.SHOULDER_L] = shoulderL
        pose[Joint.SHOULDER_R] = shoulderR

        // Arms: elbows bend backward relative to facing. In screen
        // coords (y down) a downward limb with bend +facing puts the
        // middle joint behind the body; -facing folds it forward.
        val armL = TwoBoneIk.solve(shoulderL, p.upperArm, p.forearm, params.handL, bendDirection = facing)
        val armR = TwoBoneIk.solve(shoulderR, p.upperArm, p.forearm, params.handR, bendDirection = facing)
        pose[Joint.ELBOW_L] = armL.middle
        pose[Joint.WRIST_L] = armL.end
        pose[Joint.ELBOW_R] = armR.middle
        pose[Joint.WRIST_R] = armR.end

        // Hips and legs: knees bend forward relative to facing.
        val hipAxis = Vec2(1f, 0f)
        val hipL = params.pelvis - hipAxis * (p.hipWidth * 0.5f)
        val hipR = params.pelvis + hipAxis * (p.hipWidth * 0.5f)
        pose[Joint.HIP_L] = hipL
        pose[Joint.HIP_R] = hipR
        // Knees bend forward: -facing in y-down screen coords.
        val legL = TwoBoneIk.solve(hipL, p.thigh, p.shin, params.footL, bendDirection = -facing)
        val legR = TwoBoneIk.solve(hipR, p.thigh, p.shin, params.footR, bendDirection = -facing)
        pose[Joint.KNEE_L] = legL.middle
        pose[Joint.ANKLE_L] = legL.end
        pose[Joint.KNEE_R] = legR.middle
        pose[Joint.ANKLE_R] = legR.end
        return pose
    }

    companion object {
        const val HALF_PI = (PI / 2).toFloat()
    }
}
