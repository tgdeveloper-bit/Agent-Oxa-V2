package com.agentoxa.app.living

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.sin

/**
 * Draws the stick figure from joint positions and reports touches.
 *
 * The view itself is a small transparent window that follows him; the
 * pose arrives in screen coordinates and is converted to view-local
 * coordinates for drawing. Eyes look toward his look target, blink,
 * and close when sleeping. A soft shadow grounds him on his surface.
 */
class LivingFigureView(context: Context) : View(context) {

    var pose: Pose? = null
    var lookTarget: Vec2? = null
    var sleeping: Boolean = false
    var excited: Float = 0f
    var headRadiusPx: Float = 26f
    var groundScreenY: Float = 0f
    /** Top-left of this window in screen coordinates. */
    var windowOrigin: Vec2 = Vec2.ZERO

    var onGrabbed: ((Vec2) -> Unit)? = null
    var onDraggedTo: ((Vec2) -> Unit)? = null
    var onReleased: (() -> Unit)? = null
    var onTapped: (() -> Unit)? = null
    /** Tap landed on a specific body part (poke reaction). */
    var onPoked: ((BodyPart, Vec2) -> Unit)? = null
    /** Finger hovering/moving near him without grabbing. */
    var onFingerNear: ((Vec2) -> Unit)? = null

    /** Orange hollow-head look by default, like Mr Dulal's avatar. */
    var appearance: Appearance = Appearance()
        set(value) {
            field = value
            bodyPaint.color = value.colour.argb
            eyePaint.color = value.colour.argb
        }
    var mood: Float = 0.65f
    var behaviour: Behaviour = Behaviour.IDLE

    // Motion trails: recent poses drawn faintly behind him.
    private val trailPoses = ArrayDeque<Pose>()
    private var trailTick: Int = 0

    private var downAtMs: Long = 0L
    private var downPoint: Vec2 = Vec2.ZERO
    private var moved: Boolean = false
    private var blinkPhase: Float = 0f

    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = FigureColour.ORANGE.argb
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = FigureColour.ORANGE.argb
        style = Paint.Style.FILL
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(70, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val zPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(90, 70, 200)
        textSize = 34f
        isFakeBoldText = true
    }

    fun tickBlink(dt: Float) {
        blinkPhase += dt
        if (blinkPhase > 4.2f) blinkPhase = 0f
    }

    private fun local(point: Vec2): Vec2 = point - windowOrigin

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val currentPose = pose ?: return
        val density = resources.displayMetrics.density
        // Stroke scales with the figure, not a fixed fat line: at the
        // 105dp default this is ~3.5dp, like the avatar's limbs.
        val lineWidth = (headRadiusPx * 0.36f).coerceIn(2.5f * density, 5f * density)

        // Shadow on the surface below him; shrinks as he rises.
        val feetLocal = local(
            Vec2(currentPose.centerX(), currentPose.lowestY())
        )
        val groundLocalY = groundScreenY - windowOrigin.y
        val heightAbove = (groundLocalY - feetLocal.y).coerceAtLeast(0f)
        val shadowScale = (1f - heightAbove / 700f).clamp(0.25f, 1f)
        canvas.drawOval(
            feetLocal.x - headRadiusPx * 1.15f * shadowScale,
            groundLocalY - 7f * density,
            feetLocal.x + headRadiusPx * 1.15f * shadowScale,
            groundLocalY + 7f * density,
            shadowPaint
        )

        // Motion trails (optional): ghost poses fading behind him.
        if (appearance.motionTrails) {
            trailTick++
            if (trailTick % 3 == 0) {
                trailPoses.addLast(currentPose.copy())
                while (trailPoses.size > 7) trailPoses.removeFirst()
            }
            val trailPaint = Paint(bodyPaint)
            trailPoses.forEachIndexed { index, ghost ->
                val alpha = ((index + 1) * 16).coerceAtMost(110)
                trailPaint.alpha = alpha
                trailPaint.strokeWidth = lineWidth * 0.8f
                for (bone in BONES) {
                    if (bone.to == Joint.HEAD) continue
                    val a = local(ghost[bone.from])
                    val b = local(ghost[bone.to])
                    canvas.drawLine(a.x, a.y, b.x, b.y, trailPaint)
                }
                val ghostHead = local(ghost[Joint.HEAD])
                canvas.drawCircle(ghostHead.x, ghostHead.y, headRadiusPx, trailPaint)
            }
            trailPaint.alpha = 255
        } else if (trailPoses.isNotEmpty()) {
            trailPoses.clear()
        }

        // White outline pass first so he reads on any app background,
        // then the coloured body. Head is a hollow circle: stroke only,
        // empty inside, exactly like the orange avatar.
        for (paint in listOf(outlinePaint, bodyPaint)) {
            paint.strokeWidth = if (paint === outlinePaint) lineWidth + 1.8f * density else lineWidth
            paint.style = Paint.Style.STROKE
            for (bone in BONES) {
                if (bone.to == Joint.HEAD) continue // head is a hollow circle
                val a = local(currentPose[bone.from])
                val b = local(currentPose[bone.to])
                canvas.drawLine(a.x, a.y, b.x, b.y, paint)
            }
            val head = local(currentPose[Joint.HEAD])
            canvas.drawCircle(head.x, head.y, headRadiusPx, paint)
        }

        drawFace(canvas, currentPose, density)

        if (sleeping) {
            val head = local(currentPose[Joint.HEAD])
            val floatY = sin(System.currentTimeMillis() / 420.0).toFloat() * 6f
            canvas.drawText("Z", head.x + headRadiusPx * 0.9f, head.y - headRadiusPx * 0.7f + floatY, zPaint)
            zPaint.textSize = 24f
            canvas.drawText("z", head.x + headRadiusPx * 1.45f, head.y - headRadiusPx * 1.25f - floatY, zPaint)
            zPaint.textSize = 34f
        }
    }

    private fun drawFace(canvas: Canvas, currentPose: Pose, density: Float) {
        val head = local(currentPose[Joint.HEAD])
        val neck = local(currentPose[Joint.NECK])
        // Facing direction from neck to head, for eye placement.
        val headDir = (head - neck).normalized()
        val side = headDir.perpendicular()
        val eyeOffset = headRadiusPx * 0.34f
        val eyeForward = headRadiusPx * 0.30f
        val eyeRadius = (3.2f * density).coerceAtLeast(3.5f)

        val blinking = blinkPhase in 4.0f..4.2f
        if (sleeping || blinking) {
            // Closed eyes: two short curved lines.
            val paint = Paint(bodyPaint).apply { strokeWidth = 3.5f * density }
            for (sign in listOf(-1f, 1f)) {
                val centre = head + side * (eyeOffset * sign) + headDir * eyeForward
                val a = centre - side * eyeRadius * 1.5f
                val b = centre + side * eyeRadius * 1.5f
                canvas.drawLine(a.x, a.y, b.x, b.y, paint)
            }
            return
        }

        // Pupils shift toward whatever he is looking at.
        var pupilShift = Vec2.ZERO
        lookTarget?.let { target ->
            val toTarget = (target - currentPose[Joint.HEAD]).normalized()
            pupilShift = toTarget * headRadiusPx * 0.16f
        }
        // No mouth — expression is eyes only, like the avatar. Happy
        // arcs when celebrating/dancing, wide dots when startled,
        // half-lidded when sulky/tired, normal dots otherwise.
        val arcPaint = Paint(bodyPaint).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.5f * density
        }
        when (behaviour) {
            Behaviour.CELEBRATE, Behaviour.DANCE, Behaviour.WAVE -> {
                for (sign in listOf(-1f, 1f)) {
                    val centre = head + side * (eyeOffset * sign) +
                        headDir * eyeForward + pupilShift
                    val rect = android.graphics.RectF(
                        centre.x - eyeRadius * 1.7f, centre.y - eyeRadius * 1.7f,
                        centre.x + eyeRadius * 1.7f, centre.y + eyeRadius * 1.7f
                    )
                    canvas.drawArc(rect, 200f, 140f, false, arcPaint)
                }
            }
            Behaviour.SNEEZE, Behaviour.STUMBLE, Behaviour.FALL,
            Behaviour.POKE_REACT -> {
                for (sign in listOf(-1f, 1f)) {
                    val centre = head + side * (eyeOffset * sign) +
                        headDir * eyeForward + pupilShift
                    canvas.drawCircle(centre.x, centre.y, eyeRadius * 1.55f, eyePaint)
                }
            }
            Behaviour.SULK, Behaviour.YAWN, Behaviour.SHIVER -> {
                for (sign in listOf(-1f, 1f)) {
                    val centre = head + side * (eyeOffset * sign) +
                        headDir * eyeForward + pupilShift
                    val a = centre - side * eyeRadius * 1.6f - headDir * eyeRadius * 0.4f
                    val b = centre + side * eyeRadius * 1.6f - headDir * eyeRadius * 0.4f
                    canvas.drawLine(a.x, a.y, b.x, b.y, arcPaint)
                    canvas.drawCircle(
                        centre.x, centre.y + eyeRadius * 0.5f, eyeRadius * 0.8f, eyePaint
                    )
                }
            }
            else -> {
                val radius = eyeRadius * (0.9f + excited * 0.35f + mood * 0.15f)
                for (sign in listOf(-1f, 1f)) {
                    val centre = head + side * (eyeOffset * sign) +
                        headDir * eyeForward + pupilShift
                    canvas.drawCircle(centre.x, centre.y, radius, eyePaint)
                }
            }
        }
    }

    /** True when the touch is on/near his body, so the rest of the
     *  transparent window does not block the app underneath. */
    private fun hitsBody(screenPoint: Vec2): Boolean {
        val currentPose = pose ?: return false
        val reach = headRadiusPx * 2.4f
        for (bone in BONES) {
            val a = currentPose[bone.from]
            val b = currentPose[bone.to]
            if (distanceToSegment(screenPoint, a, b) <= reach) return true
        }
        return screenPoint.distanceTo(currentPose[Joint.HEAD]) <= reach * 1.2f
    }

    private fun distanceToSegment(point: Vec2, a: Vec2, b: Vec2): Float {
        val ab = b - a
        val lengthSquared = ab.lengthSquared
        if (lengthSquared < 1e-4f) return point.distanceTo(a)
        val t = ((point - a).dot(ab) / lengthSquared).coerceIn(0f, 1f)
        return point.distanceTo(a + ab * t)
    }

    /** Which part of him a touch landed on, nearest joint group wins. */
    fun bodyPartAt(screenPoint: Vec2): BodyPart {
        val currentPose = pose ?: return BodyPart.NONE
        if (screenPoint.distanceTo(currentPose[Joint.HEAD]) <= headRadiusPx * 1.5f) {
            return BodyPart.HEAD
        }
        fun nearestDistance(joints: List<Joint>): Float =
            joints.minOf { screenPoint.distanceTo(currentPose[it]) }
        val arm = nearestDistance(
            listOf(Joint.SHOULDER_L, Joint.ELBOW_L, Joint.WRIST_L,
                Joint.SHOULDER_R, Joint.ELBOW_R, Joint.WRIST_R)
        )
        val leg = nearestDistance(
            listOf(Joint.HIP_L, Joint.KNEE_L, Joint.ANKLE_L,
                Joint.HIP_R, Joint.KNEE_R, Joint.ANKLE_R)
        )
        val torso = nearestDistance(listOf(Joint.PELVIS, Joint.CHEST, Joint.NECK))
        val reach = headRadiusPx * 2.2f
        return when (minOf(arm, leg, torso)) {
            arm -> if (arm <= reach) BodyPart.ARM else BodyPart.NONE
            leg -> if (leg <= reach) BodyPart.LEG else BodyPart.NONE
            else -> if (torso <= reach) BodyPart.TORSO else BodyPart.NONE
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val screenPoint = Vec2(event.rawX, event.rawY)
        if (event.actionMasked == MotionEvent.ACTION_DOWN && !hitsBody(screenPoint)) {
            // Finger near but not on him: he notices and gets curious.
            onFingerNear?.invoke(screenPoint)
            return false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downAtMs = System.currentTimeMillis()
                downPoint = screenPoint
                moved = false
                onGrabbed?.invoke(screenPoint)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (screenPoint.distanceTo(downPoint) > 18f) moved = true
                onDraggedTo?.invoke(screenPoint)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val quickTap = !moved &&
                    System.currentTimeMillis() - downAtMs < 280L
                onReleased?.invoke()
                if (quickTap) {
                    val part = bodyPartAt(screenPoint)
                    if (part != BodyPart.NONE) {
                        onPoked?.invoke(part, screenPoint)
                    } else {
                        onTapped?.invoke()
                    }
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    companion object {
        /** Window size needed around him so limbs/head never clip. */
        fun windowSizePx(figureHeight: Float): Int =
            (figureHeight * 2.1f).toInt()
    }
}
