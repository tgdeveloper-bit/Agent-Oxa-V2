package com.agentoxa.app.living

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.util.Log
import com.agentoxa.app.ScreenshotCapture
import com.agentoxa.app.Speech
import com.agentoxa.app.brain.BrainIntent
import com.agentoxa.app.brain.BrainLinkStatus
import com.agentoxa.app.brain.BrainProtocol
import com.agentoxa.app.brain.BrainServerClient
import com.agentoxa.app.brain.BrainServerException
import com.agentoxa.app.brain.BrainSettings
import com.agentoxa.app.brain.BrainSettingsStore
import com.agentoxa.app.brain.ElementSummary
import com.agentoxa.app.brain.IntentMapping
import com.agentoxa.app.brain.InteractionBuffer
import com.agentoxa.app.brain.InteractionEvent
import com.agentoxa.app.brain.ScanSnapshot
import com.agentoxa.app.brain.SituationSnapshot
import com.agentoxa.app.brain.TapRateLimiter
import com.agentoxa.app.brain.TapSafety
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/**
 * Runs the living figure: owns the overlay window, the frame loop,
 * physics, motion generation, world map refresh and brain decisions.
 *
 * Brain-server wiring (0.4.0): when paired and enabled, a continuous
 * think loop (every 5s, sooner on interesting events, backoff on
 * failure) sends a situation snapshot — counts/labels/bounds only,
 * never typed content — and applies the returned intent. Eyes are the
 * accessibility tree: when the server sends request_scan the full tree
 * summary goes to /v1/scan; a screenshot is a rare fallback only on
 * request_screenshot with the eyes toggle on. Interaction events are
 * aggregated as counts and batched to /v1/interactions. A server tap
 * request makes him walk/reach to the point first, and the gesture
 * happens only if TapSafety approves and the rate limit allows.
 * The local instinct brain always runs underneath: offline, server
 * down, or intent expired, he keeps living on reflex, never frozen.
 * A StuckGuard watchdog guarantees sit/fall/stuck always recover.
 */
class LivingOverlay(
    private val context: Context,
    private val worldProvider: () -> WorldMap,
    /** Full accessibility scan snapshot, or null for Oxa's own screen. */
    private val scanProvider: () -> ScanSnapshot? = { null },
    /** Rare screenshot fallback; null when unavailable/old Android. */
    private val screenshotProvider: suspend () -> ScreenshotCapture? = { null },
    /** Dispatch one tap gesture at pixels; TapSafety already approved. */
    private val tapPerformer: suspend (Float, Float) -> Boolean = { _, _ -> false }
) {
    private val handler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private var figureHeight = DEFAULT_HEIGHT_DP * density

    private val brain: LocalInstinctBrain = LocalInstinctBrain()
    private var motion = MotionEngine(figureHeight)
    private var physics: FigurePhysics? = null
    private var view: LivingFigureView? = null
    private var windowParams: WindowManager.LayoutParams? = null

    private var world: WorldMap = WorldMap.empty(1080f, 2400f)
    private var intention: Intention? = null
    private var behaviourTime: Float = 0f
    private var clock: Float = 0f
    private var lastFrameMs: Long = 0L
    private var lastWorldRefreshMs: Long = 0L
    private var lastBrainTickMs: Long = 0L
    private var variationSeed: Int = 1
    private var running: Boolean = false
    private var wasGrounded: Boolean = true
    private var getUpUntilMs: Long = 0L
    private var fingerTarget: Vec2? = null
    private var fingerSeenAtMs: Long = 0L
    private var pokedPart: BodyPart = BodyPart.NONE
    private var hangStartedAtMs: Long = 0L
    private var previousWorld: WorldMap? = null

    // -- brain server link -------------------------------------------------
    private val brainClient = BrainServerClient(context)
    private var brainSettings: BrainSettings = BrainSettingsStore.load(context)
    private var thinkJob: Job? = null
    private var serverIntention: Intention? = null
    private var serverIntentionUntilMs: Long = 0L
    private var serverIntentionFresh: Boolean = false
    private var lastThinkAtMs: Long = 0L
    private var nextThinkAtMs: Long = 0L
    private var consecutiveThinkFailures: Int = 0
    private var interestingEventPending: Boolean = false
    private var lastSpokeAtMs: Long = 0L
    /** Speech timestamps (last hour) for speeches_last_hour. */
    private val speechTimesMs = ArrayDeque<Long>()
    // Body-state tracking for the think situation.
    private var lastEffectiveBehaviour: Behaviour = Behaviour.IDLE
    private var stillAnchor: Vec2? = null
    private var stillSinceMs: Long = 0L
    private var sittingSinceMs: Long = 0L
    private val appLabelCache = mutableMapOf<String, String>()
    private var lastPokeOrDragAtMs: Long = 0L
    /** (time, charsChanged) — counts only, for the typing window. */
    private val typingEvents = ArrayDeque<Pair<Long, Int>>()
    private var lastTypingAtMs: Long = 0L
    private val recentBehaviours = ArrayDeque<String>()

    // -- eyes / interactions / tap / watchdog ------------------------------
    private val interactionBuffer = InteractionBuffer()
    private var lastInteractionFlushMs: Long = 0L
    private var interactionFlushBackoffUntilMs: Long = 0L
    private var lastScanAtMs: Long = 0L
    private var lastScreenshotAtMs: Long = 0L
    private val tapLimiter = TapRateLimiter()
    private var pendingTap: PendingTap? = null
    private val stuckGuard = StuckGuard()
    private val overlayScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** A server tap he is walking/reaching toward; not yet gestured. */
    private data class PendingTap(
        val label: String?,
        val point: Vec2,
        val startedAtMs: Long,
        var reachSinceMs: Long = 0L,
        var dispatched: Boolean = false
    )

    var permissions: LivingPermissions = LivingPrefs.load(context)

    val isRunning: Boolean get() = running
    val innerState: InnerState get() = brain.state
    val currentBehaviour: Behaviour? get() = intention?.behaviour

    fun start() {
        if (running || !permissions.overlayEnabled) return
        brain.personality = permissions.personality
        figureHeight = DEFAULT_HEIGHT_DP * density * permissions.appearance.sizeScale
        motion = MotionEngine(figureHeight)
        val metrics = context.resources.displayMetrics
        world = WorldMap.empty(
            metrics.widthPixels.toFloat(),
            metrics.heightPixels.toFloat()
        )
        refreshWorld(force = true)
        val startFeet = Vec2(world.screenWidth * 0.5f, world.floorY)
        physics = FigurePhysics(figureHeight, startFeet)

        val figureView = LivingFigureView(context).apply {
            headRadiusPx = BodyProportions.forHeight(figureHeight).headRadius
            onGrabbed = { point ->
                physics?.beginDrag(point)
                lastPokeOrDragAtMs = System.currentTimeMillis()
                brain.onDragged(System.currentTimeMillis())
                behaviourTime = 0f
            }
            onDraggedTo = { point -> physics?.dragTo(point) }
            onReleased = {
                physics?.endDrag()
                behaviourTime = 0f
            }
            onTapped = {
                // A gentle tap: he waves back. No dialogue, just acting.
                intention = Intention(Behaviour.WAVE, durationSeconds = 2.2f)
                behaviourTime = 0f
                variationSeed++
                brain.onUserActivity(System.currentTimeMillis())
            }
            onPoked = { part, point ->
                pokedPart = part
                lastPokeOrDragAtMs = System.currentTimeMillis()
                physics?.poke(point)
                brain.onPoked(part, System.currentTimeMillis())
                behaviourTime = 0f
                variationSeed++
            }
            onFingerNear = { point ->
                fingerTarget = point
                fingerSeenAtMs = System.currentTimeMillis()
                brain.onFingerNear(fingerSeenAtMs)
            }
            appearance = permissions.appearance
        }
        view = figureView

        val size = LivingFigureView.windowSizePx(figureHeight)
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (startFeet.x - size / 2f).toInt()
            y = (startFeet.y - size * 0.82f).toInt()
        }
        windowParams = params
        try {
            windowManager().addView(figureView, params)
        } catch (e: Exception) {
            view = null
            return
        }
        running = true
        lastFrameMs = System.currentTimeMillis()
        handler.post(frameRunnable)
        Speech.init(context)
        brainSettings = BrainSettingsStore.load(context)
        BrainLinkStatus.refreshFromSettings(context)
        startThinkLoop()
    }

    fun stop() {
        running = false
        thinkJob?.cancel()
        thinkJob = null
        serverIntention = null
        pendingTap = null
        handler.removeCallbacks(frameRunnable)
        view?.let { figureView ->
            try {
                windowManager().removeView(figureView)
            } catch (e: Exception) {
                // Already removed by the system; nothing to do.
            }
        }
        view = null
        windowParams = null
    }

    fun applyPermissions(updated: LivingPermissions) {
        val sizeChanged = updated.appearance.sizeScale !=
            permissions.appearance.sizeScale
        permissions = updated
        brain.personality = updated.personality
        view?.appearance = updated.appearance
        if (!updated.overlayEnabled && running) {
            stop()
        } else if (updated.overlayEnabled && !running) {
            start()
        } else if (sizeChanged && running) {
            // Rebuild body at the new size, keeping him where he is.
            stop()
            start()
        }
    }

    /** Called by the accessibility service on text-change events. */
    fun onUserTyping(charsChanged: Int) {
        if (!permissions.observeTypingEnabled) return
        val now = System.currentTimeMillis()
        val count = charsChanged.coerceIn(1, 40)
        brain.onUserTyping(count, now)
        // Counts and timing only — the typed text never reaches here.
        lastTypingAtMs = now
        typingEvents.addLast(now to count)
        pruneTypingEvents(now)
        val burstChars = typingEvents
            .filter { now - it.first <= 3_000L }
            .sumOf { it.second }
        if (burstChars >= 14) interestingEventPending = true
    }

    /** Re-read brain settings after the settings screen changes them. */
    fun refreshBrainSettings() {
        brainSettings = BrainSettingsStore.load(context)
        if (!brainSettings.brainEnabled || !brainSettings.isPaired) {
            serverIntention = null
        }
        BrainLinkStatus.refreshFromSettings(context)
    }

    fun onUserActivity() {
        brain.onUserActivity(System.currentTimeMillis())
    }

    /**
     * One accessibility interaction, already privacy-vetted by the
     * service (kind + app + safe label; text changes carry no label).
     * Aggregated as counts and batched to the brain server.
     */
    fun onInteraction(event: InteractionEvent) {
        interactionBuffer.record(event)
    }

    /** Something interesting happened: think sooner (still rate-capped). */
    fun onInterestingEvent() {
        interestingEventPending = true
    }

    // -------------------------------------------------------------- internals

    private fun windowManager(): WindowManager =
        context.getSystemService(WindowManager::class.java)

    private fun refreshWorld(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastWorldRefreshMs < WORLD_REFRESH_MS) return
        lastWorldRefreshMs = now
        try {
            val fresh = worldProvider()
            if (fresh.screenWidth > 0f && fresh.screenHeight > 0f) {
                val previous = previousWorld
                if (previous != null && running) {
                    when {
                        fresh.appChangedSince(previous) -> {
                            brain.onAppChanged(now)
                            interestingEventPending = true
                        }
                        fresh.appearedSince(previous).isNotEmpty() ->
                            brain.onNewElement(now)
                    }
                }
                previousWorld = fresh
                world = fresh
            }
        } catch (e: Exception) {
            // Keep the previous world; he can still walk on the floor.
        }
    }

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            val dt = ((now - lastFrameMs) / 1000f).clamp(0.001f, 0.05f)
            lastFrameMs = now
            frame(now, dt)
            // ~60fps while awake; slower while sleeping to save battery.
            val delay = if (intention?.behaviour == Behaviour.SLEEP) 66L else 16L
            handler.postDelayed(this, delay)
        }
    }

    private fun frame(nowMs: Long, dt: Float) {
        val body = physics ?: return
        val figureView = view ?: return
        clock += dt
        behaviourTime += dt
        refreshWorld()

        // Brain thinks a few times per second, not every frame.
        if (nowMs - lastBrainTickMs >= BRAIN_TICK_MS) {
            lastBrainTickMs = nowMs
            val decided = brain.decide(
                nowMs = nowMs,
                feet = body.feet,
                world = world,
                current = intention,
                behaviourTime = behaviourTime,
                wanderEnabled = permissions.wanderEnabled,
                observeTypingEnabled = permissions.observeTypingEnabled
            )
            // After a sit timeout he must move for a while, even if the
            // reflex brain feels like sitting again straight away.
            val decidedFinal = if (decided.behaviour in StuckGuard.SIT_LIKE &&
                stuckGuard.isSitSuppressed(nowMs)
            ) {
                Intention(
                    Behaviour.WALK,
                    target = Vec2(
                        if (body.feet.x < world.screenWidth / 2f) {
                            world.screenWidth * 0.78f
                        } else {
                            world.screenWidth * 0.22f
                        },
                        world.floorY
                    ),
                    durationSeconds = 7f,
                    travelSpeed = 190f
                )
            } else {
                decided
            }
            val server = serverIntention
            val localUrgent = decided.behaviour == Behaviour.WAKE_UP ||
                (decided.behaviour == Behaviour.SLEEP && brain.state.energy < 0.12f)
            val useServer = server != null &&
                brainSettings.brainEnabled &&
                nowMs < serverIntentionUntilMs &&
                nowMs - lastPokeOrDragAtMs > 1_800L &&
                !localUrgent
            if (useServer) {
                val sameAsCurrent = intention?.behaviour == server.behaviour &&
                    ((intention?.target == null && server.target == null) ||
                        (intention?.target != null && server.target != null &&
                            intention!!.target!!.distanceTo(server.target!!) < 32f))
                if (serverIntentionFresh && !sameAsCurrent) {
                    behaviourTime = 0f
                    variationSeed++
                }
                // Same behaviour re-asked (e.g. "sit" every think): keep
                // the behaviour clock running so the sit timeout fires.
                intention = server
                serverIntentionFresh = false
            } else {
                if (server != null && nowMs >= serverIntentionUntilMs) {
                    serverIntention = null
                }
                val previous = intention
                val changed = previous == null ||
                    decidedFinal.behaviour != previous.behaviour ||
                    decidedFinal.platform !== previous.platform ||
                    (decidedFinal.target?.distanceTo(
                        previous.target ?: decidedFinal.target
                    ) ?: 0f) > 24f
                if (changed) {
                    intention = decidedFinal
                    behaviourTime = 0f
                    variationSeed++
                } else {
                    // Same intention refreshed (e.g. still watching typing):
                    // keep the clock and variation so motion stays smooth.
                    intention = decidedFinal
                }
            }
            intention?.behaviour?.let { noteRecentBehaviour(it) }
        }

        val current = intention ?: Intention(Behaviour.IDLE, durationSeconds = 3f)
        val behaviour = effectiveBehaviour(nowMs, body, current)
        lastEffectiveBehaviour = behaviour
        // Still/sitting clocks for the server's anti-stuck logic.
        val anchor = stillAnchor
        if (anchor == null || body.feet.distanceTo(anchor) > 10f ||
            body.dragged || !body.grounded
        ) {
            stillAnchor = body.feet
            stillSinceMs = nowMs
        }
        if (behaviour in StuckGuard.SIT_LIKE && body.grounded) {
            if (sittingSinceMs == 0L) sittingSinceMs = nowMs
        } else {
            sittingSinceMs = 0L
        }

        // Translate intention into physics goals. He walks to targets;
        // taps happen only via updatePendingTap after TapSafety approval.
        body.desiredSpeedX = desiredSpeed(body, current, behaviour)
        maybeClimbOrJump(body, current, behaviour)

        val wasFalling = !body.grounded && body.velocity.y > 500f
        body.step(dt, world)
        if (wasFalling && body.grounded) {
            brain.onLandedHard(nowMs)
            getUpUntilMs = nowMs + 1_100L
            behaviourTime = 0f
            // A hard landing cancels a sit/lie order: he gets up and
            // moves instead of staying sprawled in a sitting pose.
            if (serverIntention?.behaviour in StuckGuard.SIT_LIKE) {
                serverIntention = null
            }
            if (intention?.behaviour in StuckGuard.SIT_LIKE) {
                intention = Intention(Behaviour.GET_UP, durationSeconds = 1.6f)
            }
        }
        wasGrounded = body.grounded

        // Watchdog: sit timeout, wedged travel, lost floor, endless
        // get-up. Whatever happens, he stands and moves again.
        when (stuckGuard.sample(
            nowMs = nowMs,
            behaviour = behaviour,
            feet = body.feet,
            grounded = body.grounded,
            dragged = body.dragged,
            hanging = body.hanging,
            target = current.target
        )) {
            StuckGuard.Verdict.GET_UP_AND_WALK -> {
                Log.i(TAG, "watchdog: get up and walk (was $behaviour)")
                serverIntention = null
                pendingTap = null
                body.recoverStand(world)
                getUpUntilMs = nowMs + 1_100L
                intention = Intention(
                    Behaviour.WALK,
                    target = Vec2(
                        if (body.feet.x < world.screenWidth / 2f) {
                            world.screenWidth * 0.75f
                        } else {
                            world.screenWidth * 0.25f
                        },
                        world.floorY
                    ),
                    durationSeconds = 7f,
                    travelSpeed = 200f
                )
                behaviourTime = 0f
                variationSeed++
            }
            StuckGuard.Verdict.RESET_TO_FLOOR -> {
                Log.i(TAG, "watchdog: reset to floor (was $behaviour)")
                serverIntention = null
                pendingTap = null
                body.teleport(
                    Vec2(
                        body.feet.x.coerceIn(
                            world.screenWidth * 0.15f, world.screenWidth * 0.85f
                        ),
                        world.floorY
                    )
                )
                body.recoverStand(world)
                getUpUntilMs = nowMs + 1_100L
                intention = Intention(Behaviour.IDLE, durationSeconds = 2.5f)
                behaviourTime = 0f
                variationSeed++
            }
            StuckGuard.Verdict.NONE -> Unit
        }

        updatePendingTap(nowMs, body)

        val lookTarget = lookTargetFor(body, current, behaviour)
        val reachTarget = if (behaviour == Behaviour.REACH) {
            pendingTap?.point ?: current.platform?.center ?: current.target
        } else {
            null
        }
        val pose = motion.pose(
            // While hanging, the motion layer wants the grip point.
            feet = if (body.hanging) body.hangGripPoint else body.feet,
            input = MotionInput(
                behaviour = behaviour,
                behaviourTime = behaviourTime,
                time = clock,
                facing = body.facing,
                speedX = body.velocity.x,
                grounded = body.grounded,
                lookTarget = lookTarget,
                reachTarget = reachTarget,
                excitement = brain.state.excitement,
                tiredness = 1f - brain.state.energy,
                typingSpeed = brain.typingSpeedNorm,
                variationSeed = variationSeed,
                imbalance = body.imbalance,
                squash = body.squash,
                fingerTarget = if (nowMs - fingerSeenAtMs < 4_000L) fingerTarget else null,
                personality = permissions.personality,
                pokedPart = pokedPart
            ),
            dt = dt
        )

        // Move the small overlay window so he stays inside it.
        val params = windowParams ?: return
        val size = params.width
        val originX = (body.feet.x - size / 2f).toInt()
        val originY = (body.feet.y - size * 0.82f).toInt()
        if (params.x != originX || params.y != originY) {
            params.x = originX
            params.y = originY
            try {
                windowManager().updateViewLayout(figureView, params)
            } catch (e: Exception) {
                stop()
                return
            }
        }
        figureView.windowOrigin = Vec2(originX.toFloat(), originY.toFloat())
        figureView.pose = pose
        figureView.lookTarget = lookTarget
        figureView.sleeping = behaviour == Behaviour.SLEEP
        figureView.excited = brain.state.excitement
        figureView.mood = brain.state.mood
        figureView.behaviour = behaviour
        figureView.groundScreenY = body.groundY
        figureView.tickBlink(dt)
        figureView.invalidate()
    }

    private fun effectiveBehaviour(
        nowMs: Long,
        body: FigurePhysics,
        current: Intention
    ): Behaviour {
        if (body.dragged) return Behaviour.DANGLE
        if (body.hanging) return Behaviour.HANG
        if (!body.grounded) {
            // Rolling when thrown sideways fast, falling otherwise.
            return when {
                abs(body.velocity.x) > 900f && body.velocity.y > 120f ->
                    Behaviour.ROLL
                body.velocity.y > 260f -> Behaviour.FALL
                else -> Behaviour.JUMP
            }
        }
        if (nowMs < getUpUntilMs) return Behaviour.GET_UP
        // Losing balance on the ground becomes a stumble recovery.
        if (body.imbalance > 0.72f &&
            current.behaviour !in setOf(Behaviour.SLEEP, Behaviour.SIT,
                Behaviour.SIT_DANGLE, Behaviour.SWING, Behaviour.SULK)
        ) {
            return Behaviour.STUMBLE
        }
        // Standing near a narrow element's edge: balancing act.
        val standingOn = world.platformAt(body.feet.x, body.feet.y)
        if (standingOn != null && standingOn.isNarrow(figureHeight) &&
            standingOn.nearEdge(body.feet.x) &&
            current.behaviour in setOf(Behaviour.IDLE, Behaviour.LOOK_AROUND)
        ) {
            return Behaviour.BALANCE
        }
        // Travelling intentions show walk/run/climb while en route and
        // settle into their end behaviour on arrival.
        val target = current.target
        if (target != null && abs(target.x - body.feet.x) > 16f) {
            val rise = body.feet.y - target.y
            return when {
                rise > figureHeight * 0.30f &&
                    abs(target.x - body.feet.x) < figureHeight * 0.55f -> Behaviour.CLIMB
                current.behaviour == Behaviour.RUN -> Behaviour.RUN
                current.behaviour == Behaviour.TIPTOE -> Behaviour.TIPTOE
                current.behaviour == Behaviour.CRAWL -> Behaviour.CRAWL
                current.behaviour == Behaviour.HANG -> Behaviour.WALK
                else -> Behaviour.WALK
            }
        }
        return current.behaviour
    }

    private fun desiredSpeed(
        body: FigurePhysics,
        current: Intention,
        behaviour: Behaviour
    ): Float {
        if (body.dragged) return 0f
        val target = current.target ?: return 0f
        val dx = target.x - body.feet.x
        if (abs(dx) <= 12f) return 0f
        val direction = if (dx > 0f) 1f else -1f
        // Ease in as he arrives so he does not overshoot and jitter.
        val approach = (abs(dx) / (figureHeight * 0.9f)).clamp(0.25f, 1f)
        val base = when (behaviour) {
            Behaviour.RUN -> maxOf(current.travelSpeed, 400f)
            Behaviour.CLIMB -> current.travelSpeed * 0.45f
            Behaviour.TIPTOE -> minOf(current.travelSpeed, 105f)
            Behaviour.CRAWL -> minOf(current.travelSpeed, 90f)
            Behaviour.ROLL -> maxOf(current.travelSpeed, 320f)
            else -> current.travelSpeed
        }
        return direction * base * approach
    }

    private fun maybeClimbOrJump(
        body: FigurePhysics,
        current: Intention,
        behaviour: Behaviour
    ) {
        // Hanging: grab the edge on arrival, let go when time is up.
        if (current.behaviour == Behaviour.HANG && current.target != null) {
            val grip = current.target
            if (!body.hanging && !body.dragged &&
                abs(grip.x - body.feet.x) < figureHeight * 0.45f &&
                body.feet.y > grip.y
            ) {
                body.beginHang(grip)
                hangStartedAtMs = System.currentTimeMillis()
                return
            }
            if (body.hanging &&
                behaviourTime > current.durationSeconds
            ) {
                body.endHang()
                return
            }
            if (body.hanging) return
        } else if (body.hanging) {
            body.endHang()
        }
        if (!body.grounded || body.dragged) return
        val target = current.target ?: return
        val dx = abs(target.x - body.feet.x)
        val rise = body.feet.y - target.y
        when {
            behaviour == Behaviour.JUMP && behaviourTime < 0.1f -> body.jump(1f)
            rise > figureHeight * 0.22f && dx < figureHeight * 0.6f -> {
                // Hop/climb up onto the element he is heading for.
                body.jump((rise / (figureHeight * 0.9f)).clamp(0.55f, 1.35f))
            }
            current.platform != null && dx < figureHeight * 0.4f &&
                rise > figureHeight * 0.12f -> body.jump(0.8f)
        }
    }

    private fun lookTargetFor(
        body: FigurePhysics,
        current: Intention,
        behaviour: Behaviour
    ): Vec2? {
        return when (behaviour) {
            Behaviour.WATCH_TYPING -> current.platform?.center
                ?: Vec2(body.feet.x + body.facing * figureHeight, body.feet.y - figureHeight * 0.4f)
            Behaviour.WALK, Behaviour.RUN, Behaviour.CLIMB -> current.target
                ?: Vec2(body.feet.x + body.facing * figureHeight * 2f, body.feet.y - figureHeight * 0.7f)
            Behaviour.REACH -> current.platform?.center ?: current.target
            Behaviour.FOLLOW_FINGER -> fingerTarget
            Behaviour.SLEEP -> null
            else -> current.platform?.center ?: current.target
        }
    }


    // ------------------------------------------------------ brain think loop

    /**
     * Polls for think due-times on the main thread; the HTTP call itself
     * runs on IO inside the client. The frame loop and local reflex brain
     * never wait for this — a slow or dead server just means reflex life
     * plus backoff, never a frozen figure.
     */
    private fun startThinkLoop() {
        thinkJob?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        thinkJob = scope.launch {
            var settingsLoadedAtMs = 0L
            while (running) {
                // Reload at most every 2s: loading decrypts tokens, and
                // the settings screen also pushes changes immediately.
                val loadNow = System.currentTimeMillis()
                if (loadNow - settingsLoadedAtMs >= 2_000L) {
                    brainSettings = BrainSettingsStore.load(context)
                    settingsLoadedAtMs = loadNow
                }
                val settings = brainSettings
                if (!settings.brainEnabled || !settings.isPaired) {
                    if (serverIntention != null) serverIntention = null
                    delay(2_000L)
                    continue
                }
                val now = System.currentTimeMillis()
                flushInteractionsIfDue(now)
                val eventDue = interestingEventPending &&
                    consecutiveThinkFailures == 0 &&
                    now - lastThinkAtMs >= BrainProtocol.EVENT_MIN_GAP_MS
                if (now < nextThinkAtMs && !eventDue) {
                    delay(300L)
                    continue
                }
                interestingEventPending = false
                lastThinkAtMs = now
                try {
                    val intent = brainClient.think(buildSituation(now))
                    consecutiveThinkFailures = 0
                    nextThinkAtMs = System.currentTimeMillis() +
                        if (intent.rateLimited) {
                            // Server budget spent: reflex intent, slow down.
                            maxOf(BrainProtocol.THINK_INTERVAL_MS, 15_000L)
                        } else {
                            BrainProtocol.THINK_INTERVAL_MS
                        }
                    applyServerIntent(intent, settings)
                    val timeText = formatClockTime(System.currentTimeMillis())
                    BrainLinkStatus.paired.value = true
                    BrainLinkStatus.lastThinkBn.value =
                        "শেষ ভাবনা: $timeText — ${intent.behaviour} (${intent.emotion})" +
                            " · ${intent.source}" +
                            if (intent.promptVersion.isNotBlank()) {
                                " · prompt ${intent.promptVersion}"
                            } else {
                                ""
                            } +
                            if (intent.rateLimited) " · rate-limited" else "" +
                            if (intent.requestScan) {
                                " · চোখে দেখতে চেয়েছে (${intent.scanReason ?: "requested"})"
                            } else {
                                ""
                            }
                    BrainLinkStatus.statusBn.value =
                        "সার্ভার মস্তিষ্ক: চলছে — শেষ ভাবনা ${intent.behaviour} (${intent.emotion})।"
                    // Eyes: accessibility scan when asked; screenshot
                    // only as the rare explicit fallback. Both may
                    // return a follow-up intent, applied the same way.
                    handleScanRequest(intent, settings)
                    handleScreenshotRequest(intent, settings)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    consecutiveThinkFailures++
                    nextThinkAtMs = System.currentTimeMillis() +
                        BrainProtocol.thinkBackoffMs(consecutiveThinkFailures)
                    val message = (e as? BrainServerException)?.message
                        ?: "সার্ভার মস্তিষ্কে পৌঁছানো যাচ্ছে না। নিজের বুদ্ধিতে চলছে।"
                    BrainLinkStatus.statusBn.value = "$message আবার চেষ্টা হবে।"
                    // serverIntention expires on its own; reflex takes over.
                }
            }
        }
    }

    /** Server asked for eyes: scan the accessibility tree, POST /v1/scan. */
    private suspend fun handleScanRequest(intent: BrainIntent, settings: BrainSettings) {
        if (!intent.requestScan) return
        val now = System.currentTimeMillis()
        if (!settings.visionEnabled) {
            Log.i(TAG, "scan requested but eyes toggle is off")
            return
        }
        if (now - lastScanAtMs < BrainProtocol.SCAN_MIN_GAP_MS) return
        lastScanAtMs = now
        try {
            val snapshot = scanProvider() ?: return
            val followUp = brainClient.scan(
                snapshot = snapshot,
                reason = intent.scanReason,
                screenWidth = world.screenWidth.toInt(),
                screenHeight = world.screenHeight.toInt()
            )
            Log.i(
                TAG,
                "scan sent: ${snapshot.elements.size} elements" +
                    " reason=${intent.scanReason} truncated=${snapshot.truncated}"
            )
            if (followUp != null) applyServerIntent(followUp, settings)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "scan failed: ${e.message}")
        }
    }

    /** Rare screenshot fallback: only on explicit server request. */
    private suspend fun handleScreenshotRequest(
        intent: BrainIntent,
        settings: BrainSettings
    ) {
        if (!intent.requestScreenshot) return
        val now = System.currentTimeMillis()
        if (!settings.visionEnabled) {
            Log.i(TAG, "screenshot requested but eyes toggle is off")
            return
        }
        if (now - lastScreenshotAtMs < BrainProtocol.SCREENSHOT_MIN_GAP_MS) return
        lastScreenshotAtMs = now
        try {
            val capture = screenshotProvider() ?: run {
                Log.i(TAG, "screenshot unavailable (old Android/secure/own screen)")
                return
            }
            val followUp = brainClient.see(
                jpegBase64 = capture.jpegBase64,
                situation = buildSituation(now),
                visionEnabled = settings.visionEnabled
            )
            Log.i(TAG, "screenshot sent: ${capture.width}x${capture.height}")
            if (followUp != null) applyServerIntent(followUp, settings)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "see failed: ${e.message}")
        }
    }

    /** Batch aggregated interaction counts to /v1/interactions. */
    private suspend fun flushInteractionsIfDue(nowMs: Long) {
        if (nowMs < interactionFlushBackoffUntilMs) return
        val due = nowMs - lastInteractionFlushMs >=
            BrainProtocol.INTERACTION_FLUSH_MS
        if (!due && interactionBuffer.size() <
            BrainProtocol.MAX_INTERACTIONS_PER_BATCH
        ) {
            return
        }
        val batch = interactionBuffer.drain()
        if (batch.isEmpty()) {
            lastInteractionFlushMs = nowMs
            return
        }
        lastInteractionFlushMs = nowMs
        try {
            brainClient.sendInteractions(batch)
            // More than one batch queued: flush the rest promptly.
            if (interactionBuffer.size() > 0) lastInteractionFlushMs = 0L
        } catch (e: CancellationException) {
            interactionBuffer.restore(batch)
            throw e
        } catch (e: Exception) {
            // Keep the counts, retry later; never block thinking on this.
            interactionBuffer.restore(batch)
            interactionFlushBackoffUntilMs = nowMs + 30_000L
            Log.i(TAG, "interactions flush failed, will retry")
        }
    }

    /** Situation snapshot: numbers, typing counts, labels+bounds capped. */
    private fun buildSituation(nowMs: Long): SituationSnapshot {
        pruneTypingEvents(nowMs)
        val charsWindow = typingEvents.sumOf { it.second }
        val secondsSinceTyping = if (lastTypingAtMs == 0L) {
            999f
        } else {
            (nowMs - lastTypingAtMs) / 1000f
        }
        // Editable fields are excluded by label: a field's text is what
        // Mr Dulal typed. One generic "input-field" spot (bounds only)
        // lets the server ask to watch typing without seeing any text.
        val elements = world.interestingSpots()
            .filter { !it.editable && it.label.isNotBlank() }
            .take(BrainProtocol.MAX_ELEMENTS)
            .map { platform ->
                ElementSummary(
                    label = platform.label,
                    x = platform.left.toInt(),
                    y = platform.top.toInt(),
                    w = platform.width.toInt(),
                    h = platform.height.toInt(),
                    clickable = platform.clickable,
                    editable = false,
                    scrollable = platform.scrollable
                )
            }
            .toMutableList()
        val feet = physics?.feet ?: Vec2(world.screenWidth / 2f, world.floorY)
        world.nearestPlatform(feet) { it.editable }?.let { field ->
            elements += ElementSummary(
                label = "input-field",
                x = field.left.toInt(),
                y = field.top.toInt(),
                w = field.width.toInt(),
                h = field.height.toInt(),
                clickable = field.clickable,
                editable = true,
                scrollable = field.scrollable
            )
        }
        val foregroundPackage = world.packageName
            .takeIf { it.isNotBlank() && it != context.packageName }
            .orEmpty()
        val foreground = if (foregroundPackage.isBlank()) {
            "unknown"
        } else {
            appLabel(foregroundPackage)
        }
        val settings = brainSettings
        val posture = postureNow()
        while (speechTimesMs.isNotEmpty() &&
            nowMs - speechTimesMs.first() > 3_600_000L
        ) {
            speechTimesMs.removeFirst()
        }
        return SituationSnapshot(
            mood = BrainProtocol.moodWord(
                brain.state.mood, brain.state.energy,
                brain.state.excitement, brain.state.boredom
            ),
            energy = brain.state.energy,
            curiosity = brain.state.curiosity,
            typingActivity = BrainProtocol.typingActivityBucket(
                brain.typingSpeedNorm, charsWindow, secondsSinceTyping
            ),
            typingCharsWindow = charsWindow,
            typingSpeedNorm = brain.typingSpeedNorm,
            timeIso = formatIsoTime(nowMs),
            foregroundApp = foreground,
            visibleElements = elements,
            recentBehaviours = recentBehaviours.toList(),
            foregroundAppPackage = foregroundPackage,
            posture = posture,
            fallen = posture == "fallen",
            stillSeconds = if (stillSinceMs == 0L) {
                0f
            } else {
                ((nowMs - stillSinceMs) / 1000f).coerceAtLeast(0f)
            },
            sittingSeconds = if (sittingSinceMs == 0L) {
                0f
            } else {
                ((nowMs - sittingSinceMs) / 1000f).coerceAtLeast(0f)
            },
            screenWidth = world.screenWidth.toInt(),
            screenHeight = world.screenHeight.toInt(),
            allowTap = settings.tapEnabled,
            visionEnabled = settings.visionEnabled,
            speechesLastHour = speechTimesMs.size
        )
    }

    /** App label for a package (cached), falling back to the package. */
    private fun appLabel(packageName: String): String =
        appLabelCache.getOrPut(packageName) {
            try {
                val pm = context.packageManager
                pm.getApplicationLabel(
                    pm.getApplicationInfo(packageName, 0)
                ).toString().ifBlank { packageName }
            } catch (e: Exception) {
                packageName
            }
        }

    /** Posture word for the server, from the effective body behaviour. */
    private fun postureNow(): String {
        val body = physics
        return when {
            body?.dragged == true -> "dragged"
            body?.hanging == true -> "hanging"
            lastEffectiveBehaviour == Behaviour.FALL ||
                lastEffectiveBehaviour == Behaviour.GET_UP -> "fallen"
            lastEffectiveBehaviour in StuckGuard.SIT_LIKE &&
                lastEffectiveBehaviour != Behaviour.LIE_DOWN -> "sitting"
            lastEffectiveBehaviour == Behaviour.LIE_DOWN ||
                lastEffectiveBehaviour == Behaviour.SLEEP -> "lying"
            body != null && !body.grounded -> "airborne"
            else -> "standing"
        }
    }

    /**
     * Apply one server intent to the body: movement, rare speech, and
     * scheduling a safe tap (walk/reach first, gesture later if
     * TapSafety and the rate limit allow).
     */
    private fun applyServerIntent(intent: BrainIntent, settings: BrainSettings) {
        val feet = physics?.feet ?: Vec2(world.screenWidth / 2f, world.floorY)
        val mapped = IntentMapping.intentionFor(intent, world, feet) ?: return
        IntentMapping.applyEmotion(brain.state, intent.emotion)
        val now = System.currentTimeMillis()
        serverIntention = if (mapped.behaviour in StuckGuard.SIT_LIKE &&
            stuckGuard.isSitSuppressed(now)
        ) {
            // He just timed out of sitting; a repeated "sit" becomes a
            // walk instead of pinning him down again.
            Intention(
                Behaviour.WALK,
                target = Vec2(
                    if (feet.x < world.screenWidth / 2f) {
                        world.screenWidth * 0.78f
                    } else {
                        world.screenWidth * 0.22f
                    },
                    world.floorY
                ),
                durationSeconds = 7f,
                travelSpeed = 200f
            )
        } else {
            mapped
        }
        serverIntentionUntilMs = now +
            (serverIntention!!.durationSeconds * 1000f).toLong()
        serverIntentionFresh = true
        noteRecentBehaviour(serverIntention!!.behaviour)
        if (intent.tap != null) {
            scheduleTap(intent.tap, settings, now, intent.tapAllowed)
        } else if (!intent.tapAllowed && intent.blockedReason != null) {
            // Server refused the tap (safety.tap_allowed=false): reach
            // only via the mapped behaviour, never gesture.
            BrainLinkStatus.lastTapBn.value =
                "শেষ চাপ (tap): ${formatClockTime(now)} — সার্ভার অনুমতি দেয়নি" +
                    " (${intent.blockedReason}), চাপ দেওয়া হয়নি।"
            Log.i(TAG, "tap blocked by server: ${intent.blockedReason}")
        }
        if (BrainProtocol.shouldSpeak(
                intent, settings.speechEnabled, lastSpokeAtMs, now
            )
        ) {
            Speech.init(context)
            Speech.speakBengali(intent.speech.orEmpty())
            lastSpokeAtMs = now
            speechTimesMs.addLast(now)
        }
    }

    /**
     * Vet a server tap request and, if allowed, send him walking/
     * reaching toward the point. The gesture itself happens in
     * [updatePendingTap] once his hand is there.
     */
    private fun scheduleTap(
        tap: com.agentoxa.app.brain.TapRequest,
        settings: BrainSettings,
        nowMs: Long,
        serverTapAllowed: Boolean
    ) {
        fun logTap(messageBn: String) {
            BrainLinkStatus.lastTapBn.value =
                "শেষ চাপ (tap): ${formatClockTime(nowMs)} — $messageBn"
            Log.i(TAG, "tap: $messageBn")
        }
        if (!serverTapAllowed) {
            logTap("সার্ভার অনুমতি দেয়নি (tap_allowed=false), চাপ দেওয়া হয়নি।")
            return
        }
        if (!settings.tapEnabled) {
            logTap("চাপ দেওয়ার সুইচ বন্ধ, তাই চাপ দেওয়া হয়নি।")
            return
        }
        val platform = IntentMapping.findTargetPlatform(world, tap.label, physics?.feet
            ?: Vec2(world.screenWidth / 2f, world.floorY))
        val point = tap.resolvePixels(world.screenWidth, world.screenHeight)
            ?.let { Vec2(it.first, it.second) }
            ?: platform?.center
        if (point == null) {
            logTap("জায়গাটা বোঝা যায়নি, তাই চাপ দেওয়া হয়নি।")
            return
        }
        // Label of the smallest non-editable element actually under the
        // point: the server cannot talk its way past what is really there.
        val elementLabel = world.platforms
            .filter { !it.editable && it.contains(point) && it.label.isNotBlank() }
            .minByOrNull { it.width * it.height }
            ?.label ?: platform?.label
        val block = TapSafety.blockReason(tap.label, elementLabel, world.packageName)
        if (block != null) {
            logTap(block)
            // Curiosity without clicking: reach toward it, touch nothing.
            serverIntention = Intention(
                Behaviour.REACH,
                target = point,
                platform = platform,
                durationSeconds = 4f,
                travelSpeed = 220f
            )
            serverIntentionUntilMs = nowMs + 4_000L
            serverIntentionFresh = true
            return
        }
        if (tapLimiter.remaining(nowMs) <= 0) {
            logTap("মিনিটে সর্বোচ্চ ৩ বার চাপের সীমা শেষ, অপেক্ষা করছে।")
            return
        }
        pendingTap = PendingTap(tap.label ?: elementLabel, point, nowMs)
        serverIntention = Intention(
            Behaviour.REACH,
            target = point,
            platform = platform,
            durationSeconds = 14f,
            travelSpeed = 270f
        )
        serverIntentionUntilMs = nowMs + 14_000L
        serverIntentionFresh = true
        logTap("“${tap.label ?: elementLabel ?: "জায়গাটার"}” দিকে হেঁটে হাত বাড়াচ্ছে…")
    }

    /** Arrive, reach with the hand, then (only then) dispatch the tap. */
    private fun updatePendingTap(nowMs: Long, body: FigurePhysics) {
        val pending = pendingTap ?: return
        if (pending.dispatched) return
        if (nowMs - pending.startedAtMs > TAP_TIMEOUT_MS) {
            pendingTap = null
            BrainLinkStatus.lastTapBn.value =
                "শেষ চাপ (tap): ${formatClockTime(nowMs)} — পৌঁছাতে পারেনি, চাপ দেওয়া হয়নি।"
            Log.i(TAG, "tap timed out before arrival")
            return
        }
        val nearX = abs(body.feet.x - pending.point.x) <= figureHeight * 0.85f
        if (!nearX || !body.grounded || body.dragged) {
            pending.reachSinceMs = 0L
            return
        }
        if (pending.reachSinceMs == 0L) {
            pending.reachSinceMs = nowMs
            return
        }
        // Hand has been reaching toward the point for a beat: tap now,
        // re-checking safety and the rate limit at gesture time.
        if (nowMs - pending.reachSinceMs < 500L) return
        pending.dispatched = true
        pendingTap = null
        val elementLabel = world.platforms
            .filter { !it.editable && it.contains(pending.point) && it.label.isNotBlank() }
            .minByOrNull { it.width * it.height }
            ?.label
        val block = TapSafety.blockReason(pending.label, elementLabel, world.packageName)
        if (block != null || !brainSettings.tapEnabled) {
            BrainLinkStatus.lastTapBn.value =
                "শেষ চাপ (tap): ${formatClockTime(nowMs)} — " +
                    (block ?: "চাপ দেওয়ার সুইচ বন্ধ।")
            Log.i(TAG, "tap blocked at gesture time")
            return
        }
        if (!tapLimiter.tryAcquire(nowMs)) {
            BrainLinkStatus.lastTapBn.value =
                "শেষ চাপ (tap): ${formatClockTime(nowMs)} — মিনিটে ৩ বারের সীমা শেষ।"
            return
        }
        val point = pending.point
        val label = pending.label
        overlayScope.launch {
            val done = try {
                tapPerformer(point.x, point.y)
            } catch (e: Exception) {
                false
            }
            val message = if (done) {
                "“${label ?: "জায়গাটায়"}” হাত দিয়ে চাপ দিয়েছে।"
            } else {
                "চাপ দেওয়া যায়নি।"
            }
            BrainLinkStatus.lastTapBn.value =
                "শেষ চাপ (tap): ${formatClockTime(System.currentTimeMillis())} — $message"
            Log.i(TAG, "tap dispatched=$done label=$label")
            serverIntention = null
            if (done) {
                intention = Intention(Behaviour.CELEBRATE, durationSeconds = 1.8f)
                behaviourTime = 0f
                interestingEventPending = true
            }
        }
    }

    private fun formatClockTime(nowMs: Long): String {
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = nowMs
        return String.format(
            Locale.US, "%02d:%02d:%02d",
            calendar.get(Calendar.HOUR_OF_DAY),
            calendar.get(Calendar.MINUTE),
            calendar.get(Calendar.SECOND)
        )
    }

    private fun pruneTypingEvents(nowMs: Long) {
        while (typingEvents.isNotEmpty() &&
            nowMs - typingEvents.first().first > 10_000L
        ) {
            typingEvents.removeFirst()
        }
    }

    private fun noteRecentBehaviour(behaviour: Behaviour) {
        val name = IntentMapping.serverName(behaviour)
        if (recentBehaviours.lastOrNull() == name) return
        recentBehaviours.addLast(name)
        while (recentBehaviours.size > BrainProtocol.MAX_RECENT_BEHAVIOURS) {
            recentBehaviours.removeFirst()
        }
    }

    private fun formatIsoTime(nowMs: Long): String {
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = nowMs
        val offsetMs = TimeZone.getDefault().getOffset(nowMs)
        val sign = if (offsetMs < 0) "-" else "+"
        val absMinutes = kotlin.math.abs(offsetMs) / 60_000
        return String.format(
            Locale.US,
            "%04d-%02d-%02dT%02d:%02d:%02d%s%02d:%02d",
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH),
            calendar.get(Calendar.HOUR_OF_DAY),
            calendar.get(Calendar.MINUTE),
            calendar.get(Calendar.SECOND),
            sign, absMinutes / 60, absMinutes % 60
        )
    }

    companion object {
        /** Default standing height. 150dp filled a quarter of the
         *  phone screen in Mr Dulal's screenshot; ~105dp reads as a
         *  small living figure standing on the UI. */
        const val DEFAULT_HEIGHT_DP = 105f
        private const val WORLD_REFRESH_MS = 700L
        private const val BRAIN_TICK_MS = 280L
        private const val TAP_TIMEOUT_MS = 12_000L
        private const val TAG = "AgentOxaLiving"
    }
}
