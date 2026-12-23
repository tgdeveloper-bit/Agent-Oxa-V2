package com.agentoxa.app.living

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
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
import com.agentoxa.app.brain.SituationSnapshot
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
 * Version 1 scope is body + world awareness only. He walks, climbs,
 * sits, sleeps, watches typing and reacts — he does not click, type,
 * open apps or perform tasks. Those come in a later version behind
 * permission gates.
 *
 * Brain-server wiring (0.3.0): when paired and enabled, a think loop
 * sends a situation snapshot (counts/labels/bounds only, never typed
 * content) every ~8s or on an interesting event, and applies the
 * returned intent to the figure. The local instinct brain always runs
 * underneath: offline, server down, or intent expired, he simply keeps
 * living on reflex. Server intents move the body only.
 */
class LivingOverlay(
    private val context: Context,
    private val worldProvider: () -> WorldMap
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
    private var lastPokeOrDragAtMs: Long = 0L
    /** (time, charsChanged) — counts only, for the typing window. */
    private val typingEvents = ArrayDeque<Pair<Long, Int>>()
    private var lastTypingAtMs: Long = 0L
    private val recentBehaviours = ArrayDeque<String>()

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
            val server = serverIntention
            val localUrgent = decided.behaviour == Behaviour.WAKE_UP ||
                (decided.behaviour == Behaviour.SLEEP && brain.state.energy < 0.12f)
            val useServer = server != null &&
                brainSettings.brainEnabled &&
                nowMs < serverIntentionUntilMs &&
                nowMs - lastPokeOrDragAtMs > 1_800L &&
                !localUrgent
            if (useServer) {
                if (serverIntentionFresh || intention !== server) {
                    intention = server
                    behaviourTime = 0f
                    variationSeed++
                }
                serverIntentionFresh = false
            } else {
                if (server != null && nowMs >= serverIntentionUntilMs) {
                    serverIntention = null
                }
                val previous = intention
                val changed = previous == null ||
                    decided.behaviour != previous.behaviour ||
                    decided.platform !== previous.platform ||
                    (decided.target?.distanceTo(previous.target ?: decided.target) ?: 0f) > 24f
                if (changed) {
                    intention = decided
                    behaviourTime = 0f
                    variationSeed++
                } else {
                    // Same intention refreshed (e.g. still watching typing):
                    // keep the clock and variation so motion stays smooth.
                    intention = decided
                }
            }
            intention?.behaviour?.let { noteRecentBehaviour(it) }
        }

        val current = intention ?: Intention(Behaviour.IDLE, durationSeconds = 3f)
        val behaviour = effectiveBehaviour(nowMs, body, current)

        // Translate intention into physics goals. He walks to targets;
        // he never teleports and never clicks anything in version 1.
        body.desiredSpeedX = desiredSpeed(body, current, behaviour)
        maybeClimbOrJump(body, current, behaviour)

        val wasFalling = !body.grounded && body.velocity.y > 500f
        body.step(dt, world)
        if (wasFalling && body.grounded) {
            brain.onLandedHard(nowMs)
            getUpUntilMs = nowMs + 900L
            behaviourTime = 0f
        }
        wasGrounded = body.grounded

        val lookTarget = lookTargetFor(body, current, behaviour)
        val reachTarget = if (behaviour == Behaviour.REACH) {
            current.platform?.center ?: current.target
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
                val eventDue = interestingEventPending &&
                    consecutiveThinkFailures == 0 &&
                    now - lastThinkAtMs >= BrainProtocol.EVENT_MIN_GAP_MS
                if (now < nextThinkAtMs && !eventDue) {
                    delay(400L)
                    continue
                }
                interestingEventPending = false
                lastThinkAtMs = now
                try {
                    val intent = brainClient.think(buildSituation(now))
                    consecutiveThinkFailures = 0
                    nextThinkAtMs =
                        System.currentTimeMillis() + BrainProtocol.THINK_INTERVAL_MS
                    applyServerIntent(intent, settings)
                    BrainLinkStatus.paired.value = true
                    BrainLinkStatus.statusBn.value =
                        "সার্ভার মস্তিষ্ক: চলছে — শেষ ভাবনা ${intent.behaviour} (${intent.emotion})।"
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
                    h = platform.height.toInt()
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
                h = field.height.toInt()
            )
        }
        val foreground = world.packageName
            .takeIf { it.isNotBlank() && it != context.packageName }
            ?: "unknown"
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
            recentBehaviours = recentBehaviours.toList()
        )
    }

    /** Apply one server intent to the body. Movement and rare speech only. */
    private fun applyServerIntent(intent: BrainIntent, settings: BrainSettings) {
        val feet = physics?.feet ?: Vec2(world.screenWidth / 2f, world.floorY)
        val mapped = IntentMapping.intentionFor(intent, world, feet) ?: return
        IntentMapping.applyEmotion(brain.state, intent.emotion)
        serverIntention = mapped
        serverIntentionUntilMs = System.currentTimeMillis() +
            (mapped.durationSeconds * 1000f).toLong()
        serverIntentionFresh = true
        noteRecentBehaviour(mapped.behaviour)
        // Vision toggle is stored only in this version: no screenshot is
        // captured or sent, whatever the toggle says.
        val now = System.currentTimeMillis()
        if (BrainProtocol.shouldSpeak(
                intent, settings.speechEnabled, lastSpokeAtMs, now
            )
        ) {
            Speech.init(context)
            Speech.speakBengali(intent.speech.orEmpty())
            lastSpokeAtMs = now
        }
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
    }
}
