package com.agentoxa.app.brain

import com.agentoxa.app.living.Behaviour
import com.agentoxa.app.living.InnerState
import com.agentoxa.app.living.Intention
import com.agentoxa.app.living.Platform
import com.agentoxa.app.living.Vec2
import com.agentoxa.app.living.WorldMap
import java.util.Locale
import kotlin.math.abs

/**
 * Turns a server intent into something the body can do: a MotionEngine
 * [Behaviour], a target spot on a real screen element, and a gentle nudge
 * to the local inner state. A server tap request becomes a REACH toward
 * the point here; the actual gesture is decided later by TapSafety in
 * the overlay, after he has walked/reached there.
 */
object IntentMapping {

    /** Server behaviour name -> local behaviour. Every allowed name maps. */
    private val BEHAVIOUR_MAP: Map<String, Behaviour> = mapOf(
        "walk" to Behaviour.WALK,
        "run" to Behaviour.RUN,
        "sit" to Behaviour.SIT,
        "sleep" to Behaviour.SLEEP,
        "wave" to Behaviour.WAVE,
        "jump" to Behaviour.JUMP,
        "climb" to Behaviour.CLIMB,
        "reach" to Behaviour.REACH,
        "watch_typing" to Behaviour.WATCH_TYPING,
        "look_around" to Behaviour.LOOK_AROUND,
        "stretch" to Behaviour.STRETCH,
        "scratch_head" to Behaviour.SCRATCH_HEAD,
        // Server "dangle" = sit on an edge and swing legs. Local DANGLE is
        // the dragged-by-the-user pose, so it is never chosen by the brain.
        "dangle" to Behaviour.SIT_DANGLE,
        "dance" to Behaviour.DANCE,
        "yawn" to Behaviour.YAWN,
        "sneeze" to Behaviour.SNEEZE,
        "shiver" to Behaviour.SHIVER,
        "celebrate" to Behaviour.CELEBRATE,
        "sulk" to Behaviour.SULK,
        "peek" to Behaviour.PEEK,
        "push" to Behaviour.PUSH,
        "hang" to Behaviour.HANG,
        "swing" to Behaviour.SWING,
        "roll" to Behaviour.ROLL,
        "crawl" to Behaviour.CRAWL,
        "tiptoe" to Behaviour.TIPTOE,
        "stumble" to Behaviour.STUMBLE,
        "wake_up" to Behaviour.WAKE_UP,
        "lie_down" to Behaviour.LIE_DOWN,
        "hide" to Behaviour.HIDE,
        "follow_finger" to Behaviour.FOLLOW_FINGER,
        "idle" to Behaviour.IDLE,
        // V2 behaviours
        "explore" to Behaviour.EXPLORE,
        "wander" to Behaviour.WANDER,
        "get_up" to Behaviour.GET_UP,
        // A tap intention walks/reaches first; the gesture itself is
        // scheduled separately and only if safety allows it.
        "tap" to Behaviour.REACH
    )

    fun mapBehaviour(serverName: String): Behaviour? =
        BEHAVIOUR_MAP[serverName.trim().lowercase(Locale.US)]

    /** Local behaviour -> server-style name, for recent_behaviours. */
    fun serverName(behaviour: Behaviour): String = when (behaviour) {
        Behaviour.SIT_DANGLE -> "dangle"
        Behaviour.POKE_REACT -> "wave"
        Behaviour.GET_UP -> "get_up"
        Behaviour.FALL -> "stumble"
        Behaviour.BALANCE -> "tiptoe"
        Behaviour.EXPLORE -> "explore"
        Behaviour.WANDER -> "wander"
        Behaviour.DANGLE -> "dangle"
        else -> behaviour.name.lowercase(Locale.US)
    }

    /** How long a server intention holds before the reflex brain resumes. */
    fun durationSeconds(behaviour: Behaviour): Float = when (behaviour) {
        Behaviour.SLEEP -> 20f
        // Sit-like poses are capped well under the 20s watchdog so a
        // repeated "sit" from the server can never pin him down.
        Behaviour.SIT, Behaviour.SIT_DANGLE, Behaviour.SWING,
        Behaviour.LIE_DOWN, Behaviour.SULK -> 8f
        Behaviour.WALK, Behaviour.RUN, Behaviour.CLIMB,
        Behaviour.CRAWL, Behaviour.TIPTOE, Behaviour.WANDER -> 12f
        Behaviour.EXPLORE -> 10f
        Behaviour.GET_UP -> 1.6f
        Behaviour.WATCH_TYPING -> 6f
        Behaviour.DANCE -> 7f
        Behaviour.HANG -> 8f
        Behaviour.PEEK, Behaviour.HIDE -> 6f
        Behaviour.WAVE, Behaviour.JUMP, Behaviour.SNEEZE,
        Behaviour.STUMBLE, Behaviour.CELEBRATE -> 2.5f
        else -> 5f
    }

    fun travelSpeed(behaviour: Behaviour): Float = when (behaviour) {
        Behaviour.RUN -> 430f
        Behaviour.TIPTOE -> 95f
        Behaviour.CRAWL -> 85f
        Behaviour.ROLL -> 340f
        Behaviour.WATCH_TYPING -> 230f
        Behaviour.CLIMB -> 150f
        else -> 175f
    }

    /**
     * Find the element the server named. Exact label first, then
     * contains either way; editable fields never match by label (their
     * label would be typed content), except the generic typing spot.
     */
    fun findTargetPlatform(world: WorldMap, targetLabel: String?, feet: Vec2): Platform? {
        val query = targetLabel?.trim()?.lowercase(Locale.US).orEmpty()
        if (query.isEmpty()) return null
        if (query in TYPING_SPOT_NAMES) {
            return world.nearestPlatform(feet) { it.editable }
        }
        val labelled = world.platforms.filter { !it.editable && it.label.isNotBlank() }
        val exact = labelled.filter { it.label.trim().lowercase(Locale.US) == query }
        val contains = labelled.filter {
            val label = it.label.trim().lowercase(Locale.US)
            label.contains(query) || query.contains(label)
        }
        val pool = exact.ifEmpty { contains }
        // Prefer clickable, smaller (more specific), nearer elements.
        return pool.minWithOrNull(
            compareByDescending<Platform> { it.clickable }
                .thenBy { it.width * it.height }
                .thenBy { it.center.distanceTo(feet) }
        )
    }

    private val TYPING_SPOT_NAMES = setOf(
        "input-field", "input field", "text-field", "text field",
        "typing", "keyboard", "message box", "search box"
    )

    /**
     * Build the local intention for a server intent. With a matched
     * element he walks/climbs to it and settles in the asked behaviour;
     * without one, travelling behaviours cross the floor and the rest
     * happen where he stands. Targets avoid the keyboard area.
     */
    fun intentionFor(intent: BrainIntent, world: WorldMap, feet: Vec2): Intention? {
        val behaviour = mapBehaviour(intent.behaviour) ?: return null
        val platform = findTargetPlatform(world, intent.target, feet)
        val target: Vec2? = when {
            platform != null -> world.avoidKeyboard(spotOn(platform, behaviour, feet))
            behaviour == Behaviour.WATCH_TYPING ->
                world.nearestPlatform(feet) { it.editable }
                    ?.let { world.avoidKeyboard(it.standingSpot(it.centerX)) }
            behaviour in TRAVEL_WITHOUT_TARGET -> world.avoidKeyboard(
                Vec2(
                    if (feet.x < world.screenWidth / 2f) {
                        world.screenWidth * 0.78f
                    } else {
                        world.screenWidth * 0.22f
                    },
                    world.floorY
                )
            )
            else -> null
        }
        val resolvedPlatform = platform
            ?: if (behaviour == Behaviour.WATCH_TYPING) {
                world.nearestPlatform(feet) { it.editable }
            } else {
                null
            }
        return Intention(
            behaviour = behaviour,
            target = target,
            platform = resolvedPlatform,
            durationSeconds = durationSeconds(behaviour),
            travelSpeed = travelSpeed(behaviour)
        )
    }

    private fun spotOn(platform: Platform, behaviour: Behaviour, feet: Vec2): Vec2 =
        when (behaviour) {
            Behaviour.SIT, Behaviour.SIT_DANGLE, Behaviour.SWING,
            Behaviour.PEEK, Behaviour.HIDE -> {
                val left = platform.leftEdgeSpot()
                val right = platform.rightEdgeSpot()
                if (abs(left.x - feet.x) <= abs(right.x - feet.x)) left else right
            }
            Behaviour.HANG -> platform.hangSpot(platform.centerX)
            else -> platform.standingSpot(platform.centerX)
        }

    private val TRAVEL_WITHOUT_TARGET = setOf(
        Behaviour.WALK, Behaviour.RUN, Behaviour.TIPTOE,
        Behaviour.CRAWL, Behaviour.ROLL, Behaviour.CLIMB,
        Behaviour.EXPLORE, Behaviour.WANDER
    )

    /**
     * Nudge the local inner state toward the server's emotion. Gentle and
     * bounded: the body keeps its own drift, the mind just colours it.
     */
    fun applyEmotion(state: InnerState, emotion: String) {
        when (emotion.trim().lowercase(Locale.US)) {
            "happy" -> state.mood += 0.10f
            "excited" -> {
                state.mood += 0.06f
                state.excitement += 0.25f
            }
            "curious" -> state.curiosity += 0.15f
            "sleepy" -> state.energy -= 0.08f
            "bored" -> state.boredom += 0.15f
            "shy" -> {
                state.excitement += 0.08f
                state.mood -= 0.02f
            }
            "proud" -> state.mood += 0.08f
            "startled" -> state.excitement += 0.30f
            "affectionate" -> {
                state.affection += 0.08f
                state.mood += 0.05f
            }
            "mischievous" -> {
                state.excitement += 0.15f
                state.curiosity += 0.08f
            }
            else -> Unit // calm / unknown: leave him as he is
        }
        state.clampAll()
    }
}
