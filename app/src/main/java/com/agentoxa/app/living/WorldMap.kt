package com.agentoxa.app.living

import com.agentoxa.app.ScreenSnapshot
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * One solid thing in the figure's world: a UI element he can stand on,
 * climb onto or reach toward. Bounds are real screen pixels.
 */
data class Platform(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val label: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val depth: Int
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val center: Vec2 get() = Vec2(centerX, centerY)

    fun containsX(x: Float, margin: Float = 0f): Boolean =
        x >= left - margin && x <= right + margin

    fun contains(point: Vec2): Boolean =
        point.x in left..right && point.y in top..bottom

    /** A place to stand on top of this element, kept away from its edges. */
    fun standingSpot(preferredX: Float): Vec2 {
        val inset = min(24f, width * 0.2f)
        return Vec2(preferredX.clamp(left + inset, right - inset), top)
    }

    /** Stable identity for habit memory: label + rough position bucket. */
    fun habitKey(): String =
        "${label.ifBlank { "element" }}@${(left / 80f).toInt()},${(top / 80f).toInt()}"

    /** Left edge top corner — a place to sit and dangle legs. */
    fun leftEdgeSpot(): Vec2 = Vec2(left + min(18f, width * 0.15f), top)

    /** Right edge top corner. */
    fun rightEdgeSpot(): Vec2 = Vec2(right - min(18f, width * 0.15f), top)

    /** Grip point under the bottom edge, for hanging. */
    fun hangSpot(preferredX: Float): Vec2 {
        val inset = min(30f, width * 0.2f)
        return Vec2(preferredX.clamp(left + inset, right - inset), bottom)
    }

    /** True when [x] is close enough to an edge that balance matters. */
    fun nearEdge(x: Float, margin: Float = 26f): Boolean =
        containsX(x) && (x - left < margin || right - x < margin)

    /** Narrow enough that standing on it is a balancing act. */
    fun isNarrow(figureHeight: Float): Boolean = width < figureHeight * 0.55f
}

/**
 * The figure's understanding of the current screen.
 *
 * Accessibility gives element bounds; this turns them into a physical
 * world: the top edge of every element is a floor, tall elements are
 * walls to climb, editable fields are places where typing happens.
 * It never stores typed text — only geometry and element kinds.
 */
class WorldMap(
    val screenWidth: Float,
    val screenHeight: Float,
    val packageName: String,
    val platforms: List<Platform>,
    val builtAtMs: Long
) {
    /** Y of the invisible floor at the bottom of the screen. */
    val floorY: Float get() = screenHeight - floorInset

    private val floorInset: Float = min(90f, screenHeight * 0.06f)

    /**
     * Highest surface at or below [fromY] under horizontal position [x]:
     * the ground the figure would land on if dropped from there.
     */
    fun groundYAt(x: Float, fromY: Float): Float {
        var best = floorY
        for (platform in platforms) {
            if (!platform.containsX(x)) continue
            if (platform.top >= fromY - 2f && platform.top < best) {
                best = platform.top
            }
        }
        return best
    }

    /** Platform whose top surface is at [y] under [x], if any. */
    fun platformAt(x: Float, y: Float, tolerance: Float = 6f): Platform? =
        platforms.firstOrNull { it.containsX(x) && abs(it.top - y) <= tolerance }

    /** All surfaces reachable by walking/climbing from a point. */
    fun surfacesNear(point: Vec2, radius: Float): List<Platform> =
        platforms.filter { platform ->
            val dx = max(0f, max(platform.left - point.x, point.x - platform.right))
            val dy = abs(platform.top - point.y)
            dx <= radius && dy <= radius
        }.sortedBy { it.center.distanceTo(point) }

    fun editableFields(): List<Platform> = platforms.filter { it.editable }

    fun clickableThings(): List<Platform> = platforms.filter { it.clickable }

    /** Interesting places to wander to: icons/buttons with a label first. */
    fun interestingSpots(): List<Platform> =
        platforms.filter { platform ->
            platform.width in 40f..screenWidth * 0.92f &&
                platform.height in 28f..screenHeight * 0.5f &&
                platform.top > screenHeight * 0.04f &&
                platform.top < floorY - 10f
        }.sortedWith(
            compareByDescending<Platform> { it.label.isNotBlank() }
                .thenByDescending { it.clickable }
                .thenBy { it.width * it.height }
        )

    fun nearestPlatform(point: Vec2, filter: (Platform) -> Boolean = { true }): Platform? =
        platforms.filter(filter).minByOrNull { it.center.distanceTo(point) }

    /**
     * The on-screen keyboard, guessed from geometry only: a very wide,
     * tall block hugging the bottom of the screen. He avoids standing
     * where the user's thumbs are working.
     */
    fun keyboardArea(): Platform? = platforms
        .filter { platform ->
            platform.width > screenWidth * 0.82f &&
                platform.height > screenHeight * 0.16f &&
                platform.bottom > screenHeight * 0.90f &&
                platform.top > screenHeight * 0.45f
        }
        .maxByOrNull { it.width * it.height }

    /** True when a point sits inside the guessed keyboard area. */
    fun isOnKeyboard(point: Vec2): Boolean =
        keyboardArea()?.contains(point) == true

    /** Move a target spot out of the keyboard area if it landed there. */
    fun avoidKeyboard(spot: Vec2): Vec2 {
        val keyboard = keyboardArea() ?: return spot
        if (!keyboard.contains(spot)) return spot
        return Vec2(spot.x, keyboard.top)
    }

    /** Edge spots of every platform, for sitting/dangling/peeking. */
    fun edgeSpots(): List<Pair<Platform, Vec2>> =
        interestingSpots().flatMap { platform ->
            listOf(platform to platform.leftEdgeSpot(), platform to platform.rightEdgeSpot())
        }

    /** Nearest edge spot he could sit on and dangle his legs. */
    fun nearestEdgeSpot(point: Vec2): Pair<Platform, Vec2>? =
        edgeSpots().minByOrNull { it.second.distanceTo(point) }

    /** Platforms tall enough to hang from their bottom edge. */
    fun hangablePlatforms(figureHeight: Float): List<Platform> =
        platforms.filter { platform ->
            platform.width > figureHeight * 0.5f &&
                platform.bottom < floorY - figureHeight * 0.9f &&
                platform.bottom > figureHeight * 0.6f
        }

    /**
     * Platforms that appeared since [previous] — a dialog opening, a
     * notification-ish card, a new button. Geometry only; he reacts
     * to the change, never to any text inside.
     */
    fun appearedSince(previous: WorldMap): List<Platform> {
        if (previous.packageName != packageName) return emptyList()
        return platforms.filter { candidate ->
            previous.platforms.none { old ->
                abs(old.left - candidate.left) < 14f &&
                    abs(old.top - candidate.top) < 14f &&
                    abs(old.right - candidate.right) < 14f &&
                    abs(old.bottom - candidate.bottom) < 14f
            }
        }.filter { candidate ->
            candidate.width > 70f && candidate.height > 44f &&
                // The keyboard opening is not a curious new element.
                !(candidate.width > screenWidth * 0.82f &&
                    candidate.bottom > screenHeight * 0.90f)
        }
    }

    /** True when the foreground app changed since [previous]. */
    fun appChangedSince(previous: WorldMap): Boolean =
        packageName.isNotBlank() && previous.packageName.isNotBlank() &&
            packageName != previous.packageName

    /**
     * Can the figure step from [from] onto [target] without jumping?
     * Small height differences are steps; bigger ones need a climb/jump.
     */
    fun stepKind(from: Vec2, target: Platform, figureHeight: Float): StepKind {
        val rise = from.y - target.top
        val horizontalGap = max(
            0f,
            max(target.left - from.x, from.x - target.right)
        )
        return when {
            horizontalGap > figureHeight * 1.6f -> StepKind.TOO_FAR
            rise in -figureHeight * 0.18f..figureHeight * 0.22f -> StepKind.WALK
            rise > figureHeight * 0.22f && rise <= figureHeight * 0.85f -> StepKind.CLIMB
            rise > figureHeight * 0.85f -> StepKind.TOO_HIGH
            else -> StepKind.DROP
        }
    }

    enum class StepKind { WALK, CLIMB, DROP, TOO_HIGH, TOO_FAR }

    companion object {
        fun empty(width: Float, height: Float): WorldMap =
            WorldMap(width, height, "", emptyList(), System.currentTimeMillis())

        /**
         * Build from an accessibility snapshot. Snapshot bounds are
         * normalised 0..1000; convert back to pixels and drop elements
         * that are useless as physical surfaces (full-screen containers,
         * hairlines, things mostly off-screen).
         */
        fun fromSnapshot(snapshot: ScreenSnapshot): WorldMap {
            val w = snapshot.screenWidth.toFloat().coerceAtLeast(1f)
            val h = snapshot.screenHeight.toFloat().coerceAtLeast(1f)
            val platforms = mutableListOf<Platform>()
            for ((index, node) in snapshot.nodes.withIndex()) {
                if (node.password) continue
                val left = node.bounds[0] * w / 1000f
                val top = node.bounds[1] * h / 1000f
                val right = node.bounds[2] * w / 1000f
                val bottom = node.bounds[3] * h / 1000f
                val width = right - left
                val height = bottom - top
                if (width < 36f || height < 24f) continue
                if (width > w * 0.98f && height > h * 0.7f) continue
                if (bottom < 0f || top > h || right < 0f || left > w) continue
                val label = node.text.ifBlank { node.description }
                    .take(40)
                platforms += Platform(
                    left = left.coerceIn(0f, w),
                    top = top.coerceIn(0f, h),
                    right = right.coerceIn(0f, w),
                    bottom = bottom.coerceIn(0f, h),
                    label = label,
                    clickable = node.clickable,
                    editable = node.editable,
                    scrollable = node.scrollable,
                    depth = index
                )
            }
            // De-duplicate near-identical boxes (parents wrapping children),
            // keeping the smaller, more specific one.
            val deduped = platforms.sortedBy { it.width * it.height }
                .filter { candidate ->
                    platforms.none { other ->
                        other !== candidate &&
                            other.width * other.height < candidate.width * candidate.height &&
                            abs(other.left - candidate.left) < 8f &&
                            abs(other.top - candidate.top) < 8f &&
                            abs(other.right - candidate.right) < 8f &&
                            abs(other.bottom - candidate.bottom) < 8f
                    }
                }
                .take(90)
            return WorldMap(w, h, snapshot.packageName, deduped, System.currentTimeMillis())
        }
    }
}
