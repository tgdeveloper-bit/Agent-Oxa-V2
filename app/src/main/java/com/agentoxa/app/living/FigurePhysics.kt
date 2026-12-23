package com.agentoxa.app.living

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Simple, believable body physics for the figure.
 *
 * He has a position (his feet), velocity, gravity, ground/platform
 * collision, balance (leaning too far while moving makes him stumble),
 * and a dragged state for when the user picks him up and throws him.
 * Units are pixels and seconds; gravity is tuned for a phone screen,
 * not the real world, so falls feel snappy but readable.
 */
class FigurePhysics(
    val figureHeight: Float,
    start: Vec2
) {
    /** Position of the midpoint between his feet. */
    var feet: Vec2 = start
        private set
    var velocity: Vec2 = Vec2.ZERO
        private set
    var grounded: Boolean = false
        private set
    var groundY: Float = start.y
        private set
    var facing: Float = 1f
        private set

    /** 0 = perfectly balanced, 1 = about to fall over. */
    var imbalance: Float = 0f
        private set

    var dragged: Boolean = false
        private set

    private var dragTarget: Vec2 = start
    private var lastDragTarget: Vec2 = start
    private var dragVelocity: Vec2 = Vec2.ZERO

    /** Horizontal speed the motion layer wants; physics eases toward it. */
    var desiredSpeedX: Float = 0f

    /** Extra upward velocity queued by a jump/climb this frame. */
    private var queuedJumpVelocity: Float = 0f

    /** Hanging from an element's bottom edge by both hands. */
    var hanging: Boolean = false
        private set
    private var hangGrip: Vec2 = start
    private var hangAngle: Float = 0f
    private var hangAngularVelocity: Float = 0f

    /** Landing squash amount 0..1 for the motion layer; decays here. */
    var squash: Float = 0f
        private set

    val isFalling: Boolean get() = !grounded && velocity.y > 60f
    val speed: Float get() = velocity.length
    val horizontalSpeed: Float get() = abs(velocity.x)

    fun jump(strength: Float = 1f) {
        if (grounded && !dragged) {
            queuedJumpVelocity = -jumpVelocity * strength.clamp(0.4f, 1.6f)
        }
    }

    fun beginDrag(at: Vec2) {
        dragged = true
        dragTarget = at
        lastDragTarget = at
        dragVelocity = Vec2.ZERO
        velocity = Vec2.ZERO
        grounded = false
    }

    fun dragTo(at: Vec2) {
        if (!dragged) return
        dragTarget = at
    }

    fun endDrag() {
        if (!dragged) return
        dragged = false
        // Throw him with the speed the finger was moving.
        velocity = dragVelocity.clampedLength(2600f)
        grounded = false
    }

    /** Grab an edge and swing from it like a pendulum. */
    fun beginHang(grip: Vec2) {
        if (dragged) return
        hanging = true
        hangGrip = grip
        grounded = false
        // Start the swing from wherever his body already is.
        val bodyCentre = Vec2(feet.x, feet.y - figureHeight * 0.5f)
        val offset = bodyCentre - grip
        hangAngle = kotlin.math.atan2(offset.x, -offset.y + 1f)
            .clamp(-1.1f, 1.1f)
        hangAngularVelocity = velocity.x / (figureHeight * 1.4f)
    }

    /** Let go of the edge, keeping swing momentum as flight velocity. */
    fun endHang() {
        if (!hanging) return
        hanging = false
        val length = figureHeight * 1.05f
        velocity = Vec2(
            cos(hangAngle) * hangAngularVelocity * length,
            -sin(hangAngle) * hangAngularVelocity * length * 0.4f
        )
        grounded = false
    }

    val hangGripPoint: Vec2 get() = hangGrip

    /** A gentle poke: small impulse away from the touch, plus wobble. */
    fun poke(from: Vec2, strength: Float = 1f) {
        if (dragged || hanging) return
        val direction = if (feet.x >= from.x) 1f else -1f
        velocity = Vec2(
            velocity.x + direction * 150f * strength.clamp(0.3f, 2f),
            velocity.y - 60f * strength.clamp(0.3f, 2f)
        )
        grounded = false
        imbalance = max(imbalance, 0.35f * strength.clamp(0.3f, 1.6f))
    }

    fun teleport(to: Vec2) {
        feet = to
        velocity = Vec2.ZERO
        grounded = false
    }

    /**
     * Reliable stand-up/reset: stop all motion, clear imbalance and
     * hanging, and snap onto the surface under his feet. Used by the
     * stuck watchdog so he can never stay fallen or wedged.
     */
    fun recoverStand(world: WorldMap) {
        hanging = false
        velocity = Vec2.ZERO
        desiredSpeedX = 0f
        imbalance = 0f
        squash = 0f
        queuedJumpVelocity = 0f
        val margin = figureHeight * 0.22f
        val safeX = feet.x.clamp(margin, world.screenWidth - margin)
        val surfaceY = world.groundYAt(safeX, feet.y)
        feet = Vec2(safeX, surfaceY)
        groundY = surfaceY
        grounded = true
    }

    /**
     * Advance one frame. [world] supplies platform collision; the
     * figure lands on the highest surface under his feet.
     */
    fun step(dtRaw: Float, world: WorldMap) {
        val dt = dtRaw.clamp(0.001f, 0.05f)
        squash = (squash - dt * 3.2f).clamp(0f, 1f)
        if (hanging) {
            // Pendulum: gravity restores toward straight-down, slight
            // damping, and his own kicking can pump the swing.
            val length = figureHeight * 1.05f
            val angularAccel = -(gravity / length) * sin(hangAngle) -
                hangAngularVelocity * 0.25f +
                desiredSpeedX / (figureHeight * 6f)
            hangAngularVelocity += angularAccel * dt
            hangAngle += hangAngularVelocity * dt
            val bodyCentre = Vec2(
                hangGrip.x + sin(hangAngle) * length,
                hangGrip.y + cos(hangAngle) * length
            )
            feet = Vec2(bodyCentre.x, bodyCentre.y + figureHeight * 0.5f)
            velocity = Vec2(
                cos(hangAngle) * hangAngularVelocity * length,
                -sin(hangAngle) * hangAngularVelocity * length
            )
            if (abs(velocity.x) > 60f) {
                facing = if (velocity.x > 0f) 1f else -1f
            }
            imbalance = (abs(hangAngle) * 0.7f).clamp(0f, 1f)
            groundY = world.groundYAt(feet.x, feet.y)
            return
        }
        if (dragged) {
            dragVelocity = (dragTarget - lastDragTarget) / dt
            lastDragTarget = dragTarget
            // Feet trail below the finger: he dangles from where held.
            val dangle = Vec2(dragTarget.x, dragTarget.y + figureHeight * 0.55f)
            feet = feet.lerp(dangle, smoothFactor(18f, dt))
            velocity = dragVelocity
            facing = when {
                dragVelocity.x > 40f -> 1f
                dragVelocity.x < -40f -> -1f
                else -> facing
            }
            imbalance = (abs(dragVelocity.x) / 1600f).clamp(0f, 1f)
            return
        }

        if (queuedJumpVelocity != 0f) {
            velocity = Vec2(velocity.x, queuedJumpVelocity)
            queuedJumpVelocity = 0f
            grounded = false
        }

        // Horizontal: ease toward the speed the brain/motion asked for,
        // with less control in the air than on the ground.
        val control = if (grounded) 10f else 2.2f
        var newVx = lerp(velocity.x, desiredSpeedX, smoothFactor(control, dt))
        var newVy = velocity.y + gravity * dt
        newVy = newVy.clamp(-2400f, terminalVelocity)

        var next = Vec2(feet.x + newVx * dt, feet.y + newVy * dt)

        // Screen edges are walls.
        val margin = figureHeight * 0.22f
        if (next.x < margin) {
            next = Vec2(margin, next.y)
        } else if (next.x > world.screenWidth - margin) {
            next = Vec2(world.screenWidth - margin, next.y)
        }

        val surfaceY = world.groundYAt(next.x, feet.y)
        groundY = surfaceY

        if (newVy >= 0f && next.y >= surfaceY) {
            // Landing. Hard landings unbalance him.
            val impact = newVy
            next = Vec2(next.x, surfaceY)
            newVy = 0f
            if (!grounded && impact > 500f) {
                squash = max(squash, ((impact - 500f) / 1700f).clamp(0.15f, 1f))
            }
            if (!grounded && impact > 900f) {
                imbalance = max(imbalance, ((impact - 900f) / 1600f).clamp(0f, 1f))
            }
            // Hard landing kills sideways slide so he settles and can
            // get up instead of skidding into an edge and falling again.
            if (!grounded && impact > 700f) {
                newVx *= 0.35f
            }
            grounded = true
        } else if (next.y < surfaceY - 1f) {
            grounded = false
        }

        // Walking up a small step: if the surface just ahead is a little
        // higher and he is grounded, lift him onto it smoothly. Bigger
        // rises are climbs, handled by the motion layer, not physics.
        if (grounded && abs(desiredSpeedX) > 5f) {
            val aheadX = next.x + facing * figureHeight * 0.18f
            val aheadY = world.groundYAt(aheadX, feet.y - figureHeight * 0.3f)
            val rise = feet.y - aheadY
            if (rise in 1f..figureHeight * 0.20f) {
                next = Vec2(next.x, aheadY)
                groundY = aheadY
            }
        }

        feet = next
        velocity = Vec2(newVx, newVy)

        if (abs(desiredSpeedX) > 8f) {
            facing = if (desiredSpeedX > 0f) 1f else -1f
        } else if (abs(velocity.x) > 120f) {
            facing = if (velocity.x > 0f) 1f else -1f
        }

        // Balance recovers on the ground, worsens with sharp turns.
        val turnStress = if (grounded && abs(desiredSpeedX - velocity.x) > 260f) {
            0.5f * dt
        } else {
            0f
        }
        imbalance = (imbalance + turnStress - (if (grounded) 2.4f else 0.25f) * dt)
            .clamp(0f, 1f)
    }

    companion object {
        const val gravity = 2600f          // px/s^2, screen-tuned
        const val terminalVelocity = 2100f // px/s
        const val jumpVelocity = 980f      // px/s upward
    }
}
