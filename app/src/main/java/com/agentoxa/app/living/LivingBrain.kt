package com.agentoxa.app.living

import kotlin.math.abs

/**
 * His inner state. These numbers drift with what happens to him and
 * bias what he chooses to do next — the beginnings of a mind, without
 * pretending to be consciousness.
 */
data class InnerState(
    var energy: Float = 0.8f,       // 0 exhausted .. 1 full of energy
    var mood: Float = 0.65f,        // 0 grumpy .. 1 happy
    var curiosity: Float = 0.6f,    // 0 bored of everything .. 1 must explore
    var boredom: Float = 0.2f,      // grows while nothing happens
    var excitement: Float = 0f,     // spikes with typing/activity
    var affection: Float = 0.5f     // grows when user interacts gently
) {
    fun clampAll() {
        energy = energy.clamp(0f, 1f)
        mood = mood.clamp(0f, 1f)
        curiosity = curiosity.clamp(0f, 1f)
        boredom = boredom.clamp(0f, 1f)
        excitement = excitement.clamp(0f, 1f)
        affection = affection.clamp(0f, 1f)
    }
}

/** One remembered moment, in his own simple terms. No typed content, ever. */
data class MemoryEntry(
    val atMs: Long,
    val kind: String,
    val detail: String,
    val importance: Float
)

/** What the brain decided for now; the body/motion layers execute it. */
data class Intention(
    val behaviour: Behaviour,
    /** Where to go, screen pixels, or null to stay. */
    val target: Vec2? = null,
    /** Platform he is heading for / sitting on, if any. */
    val platform: Platform? = null,
    /** How long this intention should last before re-deciding. */
    val durationSeconds: Float = 4f,
    /** Desired walking speed px/s while travelling. */
    val travelSpeed: Float = 170f
)

/**
 * Brain interface. Version 1 ships the local instinct brain below;
 * a later version can ask the Groq model for higher-level goals
 * through this same interface without touching body or motion code.
 */
interface LivingBrain {
    val state: InnerState
    var personality: Personality
    fun onUserTyping(charsChanged: Int, nowMs: Long)
    fun onUserActivity(nowMs: Long)
    fun onDragged(nowMs: Long)
    fun onLandedHard(nowMs: Long)
    fun onPoked(part: BodyPart, nowMs: Long)
    fun onFingerNear(nowMs: Long)
    fun onAppChanged(nowMs: Long)
    fun onNewElement(nowMs: Long)
    fun decide(
        nowMs: Long,
        feet: Vec2,
        world: WorldMap,
        current: Intention?,
        behaviourTime: Float,
        wanderEnabled: Boolean,
        observeTypingEnabled: Boolean
    ): Intention
}

/**
 * Local instinct brain: needs, mood, memory and weighted choice.
 * He mostly acts silently; there is no dialogue in version 1 at all,
 * hardcoded or otherwise.
 */
class LocalInstinctBrain(seed: Long = System.nanoTime()) : LivingBrain {
    override val state = InnerState()
    override var personality: Personality = Personality.DEFAULT
    private val random = SeededRandom(seed)
    private val memories = ArrayDeque<MemoryEntry>()

    private var lastTypingAtMs: Long = 0L
    private var lastActivityAtMs: Long = System.currentTimeMillis()
    private var typingRate: Float = 0f // smoothed chars/sec, 0..1 normalised
    private var lastDecisionAtMs: Long = 0L
    private var visitedPlatforms = HashMap<String, Long>()

    // Habits: places he returns to, and hours he is usually active.
    // Geometry/labels only — never typed content, never messages.
    private val spotVisits = HashMap<String, Int>()
    private val spotComfort = HashMap<String, Float>()
    private val activeHours = IntArray(24)

    // Multi-step self plans, e.g. go to favourite spot -> sit -> watch
    // -> sleep. He makes these himself when bored or tired.
    private val planQueue = ArrayDeque<Intention>()

    // One-shot reactions queued by events (poke, app change, ...).
    private var queuedReaction: Intention? = null
    private var lastReflectionAtMs: Long = 0L
    private var lastHourSeen: Int = -1

    val favouriteSpotCount: Int get() = spotVisits.size
    val plannedSteps: Int get() = planQueue.size

    val memorySnapshot: List<MemoryEntry> get() = memories.toList()
    val typingSpeedNorm: Float get() = typingRate
    val isUserTyping: Boolean
        get() = System.currentTimeMillis() - lastTypingAtMs < 2_500L

    override fun onUserTyping(charsChanged: Int, nowMs: Long) {
        // Only counts and timing are used. The typed content itself is
        // never received here, stored, or sent anywhere.
        val gapSeconds = ((nowMs - lastTypingAtMs).coerceAtLeast(1L)) / 1000f
        val instantRate = (charsChanged / gapSeconds / 14f).clamp(0f, 1f)
        typingRate = lerp(typingRate, instantRate, 0.45f)
        lastTypingAtMs = nowMs
        lastActivityAtMs = nowMs
        state.excitement = (state.excitement + 0.12f + typingRate * 0.25f).clamp(0f, 1f)
        state.boredom = (state.boredom - 0.2f).clamp(0f, 1f)
        state.curiosity = (state.curiosity + 0.05f).clamp(0f, 1f)
    }

    override fun onUserActivity(nowMs: Long) {
        lastActivityAtMs = nowMs
        state.boredom = (state.boredom - 0.08f).clamp(0f, 1f)
    }

    override fun onDragged(nowMs: Long) {
        lastActivityAtMs = nowMs
        state.excitement = (state.excitement + 0.35f).clamp(0f, 1f)
        state.affection = (state.affection + 0.04f).clamp(0f, 1f)
        remember(nowMs, "dragged", "user picked me up", 0.5f)
    }

    override fun onLandedHard(nowMs: Long) {
        state.mood = (state.mood - 0.12f).clamp(0f, 1f)
        state.energy = (state.energy - 0.05f).clamp(0f, 1f)
        remember(nowMs, "fell", "landed hard", 0.6f)
    }

    override fun onPoked(part: BodyPart, nowMs: Long) {
        lastActivityAtMs = nowMs
        val shy = personality.shyness
        state.excitement = (state.excitement + 0.18f + shy * 0.15f).clamp(0f, 1f)
        // Gentle pokes build affection; head pokes from a shy figure
        // make him hide instead.
        if (part == BodyPart.HEAD && shy > 0.62f) {
            state.mood = (state.mood - 0.05f).clamp(0f, 1f)
            queuedReaction = Intention(Behaviour.HIDE, durationSeconds = 3.2f)
        } else {
            state.affection = (state.affection +
                0.02f + personality.affectionTrait * 0.05f).clamp(0f, 1f)
            state.mood = (state.mood + 0.04f).clamp(0f, 1f)
            queuedReaction = Intention(Behaviour.POKE_REACT, durationSeconds = 1.5f)
        }
        remember(nowMs, "poke", part.name.lowercase(), 0.45f)
    }

    override fun onFingerNear(nowMs: Long) {
        lastActivityAtMs = nowMs
        state.curiosity = (state.curiosity + 0.10f).clamp(0f, 1f)
        if (personality.shyness > 0.75f) {
            queuedReaction = Intention(Behaviour.PEEK, durationSeconds = 2.8f)
        } else if (personality.curiosityTrait > 0.35f) {
            queuedReaction = Intention(Behaviour.FOLLOW_FINGER, durationSeconds = 4f)
        }
    }

    override fun onAppChanged(nowMs: Long) {
        // New app = new world. Look around, get curious, maybe peek.
        state.curiosity = (state.curiosity + 0.22f).clamp(0f, 1f)
        state.boredom = (state.boredom - 0.25f).clamp(0f, 1f)
        planQueue.clear()
        queuedReaction = Intention(
            if (personality.shyness > 0.6f) Behaviour.PEEK else Behaviour.LOOK_AROUND,
            durationSeconds = 3.6f
        )
        remember(nowMs, "app", "world changed", 0.5f)
    }

    override fun onNewElement(nowMs: Long) {
        state.curiosity = (state.curiosity + 0.14f).clamp(0f, 1f)
        state.excitement = (state.excitement + 0.10f).clamp(0f, 1f)
        if (queuedReaction == null) {
            queuedReaction = Intention(Behaviour.LOOK_AROUND, durationSeconds = 2.6f)
        }
        remember(nowMs, "new-element", "something appeared", 0.4f)
    }

    /** Record that he spent time at a spot; comfort grows with visits. */
    fun noteSpotVisit(platform: Platform, nowMs: Long) {
        val key = platform.habitKey()
        spotVisits[key] = (spotVisits[key] ?: 0) + 1
        spotComfort[key] = ((spotComfort[key] ?: 0f) + 0.18f).clamp(0f, 1f)
        if (spotVisits.size > 60) {
            // Forget the least-visited places first.
            val weakest = spotVisits.minByOrNull { it.value }?.key
            if (weakest != null) {
                spotVisits.remove(weakest)
                spotComfort.remove(weakest)
            }
        }
        remember(nowMs, "spot", platform.label.ifBlank { "a place" }, 0.3f)
    }

    fun comfortAt(platform: Platform): Float = spotComfort[platform.habitKey()] ?: 0f

    /**
     * Memory consolidation: every few minutes, fold recent moments into
     * one reflection that biases mood/affection. No language model, no
     * dialogue — just his own summary of his day so far.
     */
    private fun reflect(nowMs: Long) {
        if (nowMs - lastReflectionAtMs < 180_000L) return
        lastReflectionAtMs = nowMs
        if (memories.isEmpty()) return
        val recent = memories.takeLast(30)
        val pokes = recent.count { it.kind == "poke" || it.kind == "dragged" }
        val falls = recent.count { it.kind == "fell" }
        val explores = recent.count { it.kind == "explore" || it.kind == "wander" }
        state.affection = (state.affection + pokes * 0.012f *
            personality.affectionTrait).clamp(0f, 1f)
        state.mood = (state.mood + explores * 0.006f - falls * 0.02f).clamp(0f, 1f)
        state.curiosity = (state.curiosity +
            (personality.curiosityTrait - state.curiosity) * 0.2f).clamp(0f, 1f)
        remember(
            nowMs, "reflection",
            "pokes=$pokes falls=$falls explores=$explores",
            0.55f
        )
        // Keep important memories, drop trivia when consolidating.
        val kept = memories.filter { it.importance >= 0.35f || it.kind == "reflection" }
        memories.clear()
        memories.addAll(kept.takeLast(90))
    }

    private fun remember(nowMs: Long, kind: String, detail: String, importance: Float) {
        memories.addLast(MemoryEntry(nowMs, kind, detail, importance))
        while (memories.size > 120) memories.removeFirst()
    }

    /** Slow drift of inner state; called from decide(). */
    private fun drift(nowMs: Long, dtSeconds: Float, current: Intention?) {
        val idleSeconds = (nowMs - lastActivityAtMs) / 1000f
        when (current?.behaviour) {
            Behaviour.SLEEP -> {
                state.energy += dtSeconds * 0.012f
                state.mood += dtSeconds * 0.004f
            }
            Behaviour.WALK, Behaviour.CLIMB, Behaviour.RUN -> {
                state.energy -= dtSeconds * 0.004f
                state.boredom -= dtSeconds * 0.02f
            }
            else -> {
                state.energy -= dtSeconds * 0.0012f
            }
        }
        if (idleSeconds > 20f) state.boredom += dtSeconds * 0.006f
        // Circadian pull: his body clock tugs energy toward the hour's
        // target, stronger at night. Activity can fight it, briefly.
        val hour = java.util.Calendar.getInstance()
            .get(java.util.Calendar.HOUR_OF_DAY)
        if (hour != lastHourSeen) {
            lastHourSeen = hour
            if (idleSeconds < 600f) activeHours[hour]++
        }
        val energyTarget = Circadian.energyTarget(hour, personality)
        val circadianRate = if (Circadian.isDeepNight(hour)) 0.010f else 0.004f
        if (current?.behaviour != Behaviour.SLEEP) {
            state.energy += (energyTarget - state.energy) * circadianRate * dtSeconds * 10f
        }
        state.excitement -= dtSeconds * 0.10f
        typingRate = lerp(typingRate, 0f, dtSeconds * 0.7f)
        state.curiosity += (0.55f - state.curiosity) * dtSeconds * 0.01f
        state.mood += (0.62f - state.mood) * dtSeconds * 0.008f
        state.clampAll()
    }

    override fun decide(
        nowMs: Long,
        feet: Vec2,
        world: WorldMap,
        current: Intention?,
        behaviourTime: Float,
        wanderEnabled: Boolean,
        observeTypingEnabled: Boolean
    ): Intention {
        val dt = if (lastDecisionAtMs == 0L) {
            0.25f
        } else {
            ((nowMs - lastDecisionAtMs) / 1000f).clamp(0.01f, 2f)
        }
        lastDecisionAtMs = nowMs
        drift(nowMs, dt, current)
        reflect(nowMs)

        // One-shot reactions (poke/app change/finger) interrupt plans,
        // but never interrupt sleep unless the user is interacting.
        val reaction = queuedReaction
        if (reaction != null && current?.behaviour != Behaviour.SLEEP) {
            queuedReaction = null
            return reaction
        }

        val idleSeconds = (nowMs - lastActivityAtMs) / 1000f
        val typingNow = observeTypingEnabled && isUserTyping

        // Strong needs first: sleep when exhausted or long forgotten.
        if (state.energy < 0.16f || idleSeconds > 240f) {
            if (current?.behaviour == Behaviour.SLEEP && idleSeconds <= 240f &&
                state.energy < 0.85f
            ) {
                return current
            }
            if (current?.behaviour != Behaviour.SLEEP) {
                remember(nowMs, "sleep", "energy=${"%.2f".format(state.energy)}", 0.4f)
            }
            return Intention(Behaviour.SLEEP, durationSeconds = 30f)
        }
        if (current?.behaviour == Behaviour.SLEEP) {
            // Woken by activity/typing: full wake-up sequence, then a
            // yawn if he is still tired.
            if (state.energy < 0.45f && random.chance(0.6f)) {
                planQueue.addLast(Intention(Behaviour.YAWN, durationSeconds = 2.8f))
            }
            return Intention(Behaviour.WAKE_UP, durationSeconds = 3.6f)
        }

        // Typing is the most interesting thing in his world.
        if (typingNow) {
            val field = world.nearestPlatform(feet) { it.editable }
            val spot = field?.standingSpot(field.centerX)
            return Intention(
                behaviour = Behaviour.WATCH_TYPING,
                target = spot,
                platform = field,
                durationSeconds = 3f,
                travelSpeed = 230f
            )
        }

        // Keep doing the current thing until its time is up, unless a
        // travelling intention has arrived.
        if (current != null && behaviourTime < current.durationSeconds) {
            val arrived = current.target == null ||
                abs(current.target.x - feet.x) < 14f
            if (!arrived || current.behaviour !in TRAVEL_BEHAVIOURS) {
                return current
            }
        }

        // Follow his own multi-step plan before improvising.
        if (planQueue.isNotEmpty()) {
            return planQueue.removeFirst()
        }

        // Boredom or tiredness sometimes becomes a little plan of his
        // own: go somewhere he likes, settle, watch, maybe sleep.
        if ((state.boredom > 0.62f || state.energy < 0.38f) &&
            wanderEnabled && random.chance(0.45f)
        ) {
            makeSelfPlan(nowMs, feet, world)
            if (planQueue.isNotEmpty()) return planQueue.removeFirst()
        }

        // Weighted choice among things he might feel like doing.
        val options = mutableListOf<Pair<Float, () -> Intention>>()

        if (wanderEnabled) {
            options += (1.2f + state.curiosity * 2.2f + state.boredom * 1.6f) to {
                wanderIntention(nowMs, feet, world)
            }
            options += (0.7f + state.curiosity * 1.4f) to {
                explorePlatformIntention(nowMs, feet, world)
            }
            // Curiosity touch: walk to something interesting and reach a
            // hand toward it — touching/looking, never clicking.
            options += (0.55f + state.curiosity * 1.8f +
                personality.curiosityTrait * 0.9f) to {
                touchReachIntention(nowMs, feet, world)
            }
        }
        options += (0.8f + (1f - state.energy) * 1.2f) to {
            // Capped: sitting is a rest, never a stuck state.
            Intention(Behaviour.SIT, durationSeconds = random.nextFloat(4f, 8f))
        }
        options += (0.7f + state.curiosity) to {
            Intention(Behaviour.LOOK_AROUND, durationSeconds = random.nextFloat(3.5f, 6.5f))
        }
        options += (0.45f + state.mood * 0.7f) to {
            Intention(Behaviour.WAVE, durationSeconds = random.nextFloat(1.8f, 3f))
        }
        options += 0.55f to {
            Intention(Behaviour.SCRATCH_HEAD, durationSeconds = random.nextFloat(1.6f, 2.8f))
        }
        options += (0.35f + state.excitement * 1.5f + state.energy * 0.4f) to {
            Intention(Behaviour.JUMP, durationSeconds = 0.9f)
        }
        options += (0.4f + (1f - state.energy)) to {
            Intention(Behaviour.STRETCH, durationSeconds = 2.4f)
        }
        options += 0.9f to {
            Intention(Behaviour.IDLE, durationSeconds = random.nextFloat(2.5f, 5f))
        }
        // Round-2 vocabulary, weighted by personality and state.
        val playful = personality.playfulness
        options += (0.25f + playful * 1.3f + state.mood * 0.5f) to {
            Intention(Behaviour.DANCE, durationSeconds = random.nextFloat(4f, 8f))
        }
        options += (0.2f + playful + state.excitement * 1.2f) to {
            Intention(Behaviour.CELEBRATE, durationSeconds = random.nextFloat(1.8f, 3.2f))
        }
        options += (0.3f + (1f - state.energy) * 1.4f) to {
            Intention(Behaviour.YAWN, durationSeconds = 2.8f)
        }
        options += 0.16f to {
            Intention(Behaviour.SNEEZE, durationSeconds = 1.9f)
        }
        options += (0.18f + (1f - state.mood) * 0.8f) to {
            Intention(Behaviour.SULK, durationSeconds = random.nextFloat(5f, 10f))
        }
        options += (0.25f + personality.shyness * 1.1f) to {
            peekIntention(feet, world)
        }
        options += (0.3f + state.curiosity * 0.9f) to {
            Intention(Behaviour.PUSH, durationSeconds = random.nextFloat(2.5f, 4.5f))
        }
        options += (0.2f + playful * 0.8f + state.energy * 0.4f) to {
            Intention(Behaviour.ROLL, durationSeconds = 2.2f)
        }
        options += (0.25f + personality.shyness * 0.7f) to {
            Intention(
                Behaviour.TIPTOE,
                target = Vec2(
                    random.nextFloat(world.screenWidth * 0.15f, world.screenWidth * 0.85f),
                    world.floorY
                ),
                durationSeconds = 9f,
                travelSpeed = 95f
            )
        }
        options += (0.2f + (1f - state.energy) * 0.7f) to {
            Intention(Behaviour.LIE_DOWN, durationSeconds = random.nextFloat(6f, 12f))
        }
        options += (0.35f + state.boredom * 0.8f) to {
            edgeSitIntention(nowMs, feet, world)
        }
        if (wanderEnabled) {
            options += (0.22f + playful * 0.7f) to {
                hangIntention(nowMs, feet, world)
            }
            options += (0.2f + state.curiosity * 0.6f) to {
                Intention(
                    Behaviour.CRAWL,
                    target = Vec2(
                        random.nextFloat(world.screenWidth * 0.15f, world.screenWidth * 0.85f),
                        world.floorY
                    ),
                    durationSeconds = 10f,
                    travelSpeed = 80f
                )
            }
        }
        if (state.energy > 0.55f && wanderEnabled) {
            options += (0.4f + state.excitement) to {
                val targetX = random.nextFloat(
                    world.screenWidth * 0.12f,
                    world.screenWidth * 0.88f
                )
                Intention(
                    Behaviour.RUN,
                    target = Vec2(targetX, world.floorY),
                    durationSeconds = 6f,
                    travelSpeed = 430f
                )
            }
        }

        val totalWeight = options.sumOf { it.first.toDouble() }.toFloat()
        var roll = random.nextFloat() * totalWeight
        for ((weight, make) in options) {
            roll -= weight
            if (roll <= 0f) return make()
        }
        return options.last().second()
    }

    /** Peek from behind the nearest element edge, or just peek in place. */
    private fun peekIntention(feet: Vec2, world: WorldMap): Intention {
        val edge = world.nearestEdgeSpot(feet)
        return if (edge != null && edge.second.distanceTo(feet) < world.screenWidth * 0.7f) {
            Intention(
                Behaviour.PEEK,
                target = edge.second,
                platform = edge.first,
                durationSeconds = random.nextFloat(3.5f, 6f),
                travelSpeed = 150f
            )
        } else {
            Intention(Behaviour.PEEK, durationSeconds = random.nextFloat(3f, 5f))
        }
    }

    /** Sit on an element edge and swing legs; favourite spots preferred. */
    private fun edgeSitIntention(nowMs: Long, feet: Vec2, world: WorldMap): Intention {
        val edges = world.edgeSpots()
            .filter { !world.isOnKeyboard(it.second) }
        if (edges.isEmpty()) {
            return Intention(Behaviour.SIT_DANGLE, durationSeconds = random.nextFloat(4f, 8f))
        }
        // Comfort bias: places he has sat before feel like his spots.
        val scored = edges.map { (platform, spot) ->
            val comfort = comfortAt(platform)
            val distancePenalty = spot.distanceTo(feet) / world.screenWidth
            Triple(platform, spot, comfort * 1.6f - distancePenalty + random.nextFloat() * 0.5f)
        }
        val best = scored.maxByOrNull { it.third }!!
        noteSpotVisit(best.first, nowMs)
        return Intention(
            behaviour = if (random.chance(0.55f)) Behaviour.SWING else Behaviour.SIT_DANGLE,
            target = world.avoidKeyboard(best.second),
            platform = best.first,
            durationSeconds = random.nextFloat(5f, 9f),
            travelSpeed = 170f
        )
    }

    /**
     * Go and touch something with a hand out of curiosity: reach toward
     * an element's centre and hold a moment. No click ever happens here;
     * only a server tap request that passes TapSafety can tap.
     */
    private fun touchReachIntention(
        nowMs: Long,
        feet: Vec2,
        world: WorldMap
    ): Intention {
        val spots = world.interestingSpots()
            .filter { !it.editable && !world.isOnKeyboard(it.center) }
        val platform = random.pick(spots)
            ?: return wanderIntention(nowMs, feet, world)
        remember(nowMs, "touch", platform.label.ifBlank { "something" }, 0.35f)
        state.curiosity = (state.curiosity - 0.06f).clamp(0f, 1f)
        return Intention(
            behaviour = Behaviour.REACH,
            target = platform.center,
            platform = platform,
            durationSeconds = random.nextFloat(6f, 10f),
            travelSpeed = random.nextFloat(160f, 240f)
        )
    }

    /** Go hang from an element's bottom edge and swing. */
    private fun hangIntention(nowMs: Long, feet: Vec2, world: WorldMap): Intention {
        val hangable = world.hangablePlatforms(220f)
        val platform = random.pick(hangable)
            ?: return wanderIntention(nowMs, feet, world)
        remember(nowMs, "hang", platform.label.ifBlank { "an edge" }, 0.4f)
        return Intention(
            behaviour = Behaviour.HANG,
            target = platform.hangSpot(platform.centerX),
            platform = platform,
            durationSeconds = random.nextFloat(5f, 9f),
            travelSpeed = 180f
        )
    }

    /**
     * Build a small plan of his own: travel to a comfortable/favourite
     * spot, settle there, watch the world, and sleep if tired.
     */
    private fun makeSelfPlan(nowMs: Long, feet: Vec2, world: WorldMap) {
        planQueue.clear()
        val settle = edgeSitIntention(nowMs, feet, world)
        planQueue.addLast(settle)
        planQueue.addLast(
            Intention(Behaviour.LOOK_AROUND, durationSeconds = random.nextFloat(3f, 5f))
        )
        if (state.energy < 0.38f) {
            planQueue.addLast(Intention(Behaviour.YAWN, durationSeconds = 2.8f))
            planQueue.addLast(Intention(Behaviour.SLEEP, durationSeconds = 30f))
        } else if (personality.playfulness > 0.55f && random.chance(0.5f)) {
            planQueue.addLast(
                Intention(Behaviour.DANCE, durationSeconds = random.nextFloat(4f, 7f))
            )
        }
        remember(nowMs, "plan", "steps=${planQueue.size}", 0.45f)
        state.boredom = (state.boredom - 0.3f).clamp(0f, 1f)
    }

    private fun wanderIntention(nowMs: Long, feet: Vec2, world: WorldMap): Intention {
        val targetX = random.nextFloat(
            world.screenWidth * 0.08f,
            world.screenWidth * 0.92f
        )
        val groundY = world.groundYAt(targetX, feet.y)
        remember(nowMs, "wander", "to x=${targetX.toInt()}", 0.2f)
        return Intention(
            behaviour = Behaviour.WALK,
            target = Vec2(targetX, groundY),
            durationSeconds = 14f,
            travelSpeed = random.nextFloat(130f, 210f) * (0.7f + state.energy * 0.5f)
        )
    }

    private fun explorePlatformIntention(
        nowMs: Long,
        feet: Vec2,
        world: WorldMap
    ): Intention {
        val spots = world.interestingSpots()
            .filter { platform ->
                val key = "${platform.label}@${platform.left.toInt()},${platform.top.toInt()}"
                val lastVisit = visitedPlatforms[key] ?: 0L
                nowMs - lastVisit > 45_000L &&
                    world.stepKind(feet, platform, 220f) != WorldMap.StepKind.TOO_FAR
            }
        val platform = random.pick(spots)
            ?: return wanderIntention(nowMs, feet, world)
        val key = "${platform.label}@${platform.left.toInt()},${platform.top.toInt()}"
        visitedPlatforms[key] = nowMs
        if (visitedPlatforms.size > 80) visitedPlatforms.clear()
        val spot = platform.standingSpot(
            platform.centerX + random.nextFloat(-platform.width * 0.25f, platform.width * 0.25f)
        )
        remember(nowMs, "explore", platform.label.ifBlank { "an element" }, 0.45f)
        state.curiosity = (state.curiosity - 0.08f).clamp(0f, 1f)
        return Intention(
            behaviour = Behaviour.WALK,
            target = spot,
            platform = platform,
            durationSeconds = 16f,
            travelSpeed = random.nextFloat(150f, 230f)
        )
    }

    companion object {
        private val TRAVEL_BEHAVIOURS = setOf(
            Behaviour.WALK, Behaviour.RUN, Behaviour.TIPTOE, Behaviour.CRAWL,
            Behaviour.PEEK, Behaviour.SWING, Behaviour.SIT_DANGLE, Behaviour.HANG
        )
    }
}
