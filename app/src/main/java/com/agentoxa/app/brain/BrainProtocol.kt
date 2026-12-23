package com.agentoxa.app.brain

import java.net.URI
import java.util.Locale

/**
 * Wire protocol with the Agent Oxa brain server (agent-oxa-brain-server).
 *
 * Pure Kotlin on purpose: no Android, no org.json, so every rule here is
 * unit-testable on the JVM. The server is the mind; it returns an INTENT
 * — {behaviour, target, emotion, speech, reason} — and may additionally
 * ask for an accessibility scan (request_scan), rarely a screenshot
 * (request_screenshot), or one safe tap (tap{label,x,y}). The phone
 * re-checks every tap against TapSafety before any gesture is made.
 *
 * Privacy contract: a situation snapshot carries mood/energy numbers,
 * typing COUNTS and speed bucket, the foreground package name, and a
 * capped list of visible element labels + bounds. Typed content and
 * passwords are never included; callers must not pass editable-field
 * labels (a field's text is what the user typed).
 */

/** One validated intent from the server. [speech] is almost always null. */
data class BrainIntent(
    val behaviour: String,
    val target: String?,
    val emotion: String,
    val speech: String?,
    val reason: String,
    val source: String,
    /** Optional safe-tap request; phone-side TapSafety has the final say.
     *  Only present when safety.tap_allowed was explicitly true. */
    val tap: TapRequest? = null,
    /** Server wants a fresh accessibility-tree scan (POST /v1/scan). */
    val requestScan: Boolean = false,
    /** Server wants a screenshot (rare fallback, POST /v1/brain/see). */
    val requestScreenshot: Boolean = false,
    val goal: String? = null,
    val scanReason: String? = null,
    val screenshotReason: String? = null,
    /** safety.tap_allowed from the server; false/absent means never tap. */
    val tapAllowed: Boolean = false,
    /** safety.blocked_reason from the server, when a tap was refused. */
    val blockedReason: String? = null,
    val promptVersion: String = "",
    val rateLimited: Boolean = false,
    val scanUsed: Boolean = false,
    val scanAgeSeconds: Double? = null
)

/**
 * One tap the server asked for. [x]/[y] are screen PIXELS (the centre
 * of the real element, server-validated); label-only taps resolve
 * against the visible element with that label. Anything malformed or
 * off-screen resolves to null and is never tapped.
 */
data class TapRequest(
    val label: String?,
    val x: Double?,
    val y: Double?
) {
    /** Pixel point on a [screenWidth]x[screenHeight] screen, or null. */
    fun resolvePixels(screenWidth: Float, screenHeight: Float): Pair<Float, Float>? {
        val rawX = x ?: return null
        val rawY = y ?: return null
        if (!rawX.isFinite() || !rawY.isFinite()) return null
        if (screenWidth <= 0f || screenHeight <= 0f) return null
        return if (rawX < 0.0 || rawY < 0.0 ||
            rawX > screenWidth || rawY > screenHeight
        ) null else rawX.toFloat() to rawY.toFloat()
    }
}

/** Tokens returned by register/refresh. Stored encrypted on the phone. */
data class BrainTokens(
    val deviceId: String,
    val accessToken: String,
    val refreshToken: String,
    val expiresInSeconds: Long
)

/**
 * One visible element summary: label + pixel bounds + flags.
 * For scans, [label] is contentDescription/hint ONLY — never element
 * text, and never anything from an editable/password field's content.
 */
data class ElementSummary(
    val label: String,
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    /** True for password fields: label is forced empty, never text. */
    val password: Boolean = false,
    val className: String = "",
    /** Accessibility class name, sent as scan element "role". */
    val role: String = "",
    val viewId: String = "",
    val enabled: Boolean = true,
    val visible: Boolean = true,
    val depth: Int = 0
)

/** Element attached to an interaction event (exact server fields). */
data class InteractionElement(
    /** contentDescription/hint only; "" for password fields. */
    val label: String,
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val isPassword: Boolean = false
)

/**
 * One interaction event for POST /v1/interactions (exact server
 * fields). Typing carries a count only — never text.
 */
data class InteractionEvent(
    /** app_change | click | focus | scroll | typing | window */
    val type: String,
    val tsMs: Long,
    val appPackage: String = "",
    val appLabel: String = "",
    val fromApp: String? = null,
    val toApp: String? = null,
    val element: InteractionElement? = null,
    val count: Int? = null,
    val direction: String? = null,
    val deltaY: Int? = null,
    val windowType: String? = null,
    val elementCount: Int? = null
)

/** One accessibility scan snapshot for POST /v1/scan. */
data class ScanSnapshot(
    /** Foreground app label (same form as think foreground_app). */
    val foregroundApp: String,
    val appPackage: String,
    val elements: List<ElementSummary>,
    val truncated: Boolean = false
)

/** Situation snapshot sent to POST /v1/brain/think. Counts only, no text typed. */
data class SituationSnapshot(
    val mood: String,
    val energy: Float,
    val curiosity: Float,
    /** none | slow | medium | fast — a speed bucket, never content. */
    val typingActivity: String,
    /** Characters changed in the recent window (a count, not the text). */
    val typingCharsWindow: Int,
    /** Normalised typing speed 0..1. */
    val typingSpeedNorm: Float,
    val timeIso: String,
    val foregroundApp: String,
    val visibleElements: List<ElementSummary>,
    val recentBehaviours: List<String>,
    val foregroundAppPackage: String = "",
    /** standing | sitting | lying | fallen | ... */
    val posture: String = "standing",
    val fallen: Boolean = false,
    val stillSeconds: Float = 0f,
    val sittingSeconds: Float = 0f,
    val screenWidth: Int = 0,
    val screenHeight: Int = 0,
    /** Tap toggle on the phone; server may only propose taps if true. */
    val allowTap: Boolean = false,
    /** Eyes toggle on the phone; gates scan + rare screenshot. */
    val visionEnabled: Boolean = false,
    val speechesLastHour: Int = 0
)

object BrainProtocol {

    /** Mirrors ALLOWED_BEHAVIOURS in the server's app/brain.py. */
    val ALLOWED_BEHAVIOURS: Set<String> = setOf(
        "walk", "run", "sit", "sleep", "wave", "jump", "climb", "reach",
        "watch_typing", "look_around", "stretch", "scratch_head", "dangle",
        "dance", "yawn", "sneeze", "shiver", "celebrate", "sulk", "peek",
        "push", "hang", "swing", "roll", "crawl", "tiptoe", "stumble",
        "wake_up", "lie_down", "hide", "follow_finger", "idle",
        // V2: curiosity / recovery / touch
        "explore", "wander", "get_up", "tap"
    )

    /** Mirrors ALLOWED_EMOTIONS in the server's app/brain.py. */
    val ALLOWED_EMOTIONS: Set<String> = setOf(
        "curious", "happy", "sleepy", "excited", "shy", "bored", "calm",
        "proud", "startled", "affectionate", "mischievous"
    )

    const val MAX_ELEMENTS = 20
    const val MAX_LABEL_CHARS = 40
    const val MAX_RECENT_BEHAVIOURS = 6
    const val MAX_SPEECH_CHARS = 80
    const val MAX_TARGET_CHARS = 80

    /** Regular think cadence: continuous, every 5s (4-6s band). */
    const val THINK_INTERVAL_MS = 5_000L

    /** Interesting events (typing burst, app change, click) may think
     *  sooner, but never more often than this. */
    const val EVENT_MIN_GAP_MS = 3_500L

    /** Server-requested accessibility scans: at most one per this gap,
     *  so a server that always asks cannot loop the phone. */
    const val SCAN_MIN_GAP_MS = 8_000L

    /** Screenshots are a rare fallback only: at most one per minute. */
    const val SCREENSHOT_MIN_GAP_MS = 60_000L

    /** Interaction aggregates are batched and flushed at this cadence. */
    const val INTERACTION_FLUSH_MS = 15_000L
    const val MAX_SCAN_ELEMENTS = 300
    const val MAX_INTERACTIONS_PER_BATCH = 100

    /** Even if the server speaks, the phone enforces rarity. */
    const val SPEECH_MIN_GAP_MS = 90_000L

    // ------------------------------------------------------------ URL rules

    private val STRIPPABLE_SUFFIXES = listOf(
        "/v1/devices/register", "/v1/devices/revoke", "/v1/auth/refresh",
        "/v1/brain/think", "/v1/brain/see", "/v1/scan", "/v1/interactions",
        "/v1/events", "/v1/memory",
        "/v1/personality", "/v1/tts", "/v1/config", "/health", "/v1"
    )

    /**
     * Normalise whatever Mr Dulal pastes into a base URL, or null if it is
     * not a usable http(s) address. Accepts a bare host (https assumed),
     * a trailing slash, or a full endpoint URL pasted by mistake.
     * URLs carrying credentials are rejected — secrets never ride in a URL.
     */
    fun normalizeBaseUrl(raw: String): String? {
        var text = raw.trim()
        if (text.isEmpty() || text.any { it.isWhitespace() }) return null
        if (!text.contains("://")) text = "https://$text"
        val uri = try {
            URI(text)
        } catch (e: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "https" && scheme != "http") return null
        if (uri.userInfo != null) return null
        val host = uri.host?.lowercase(Locale.US) ?: return null
        if (host.isBlank()) return null
        var path = (uri.path ?: "").trimEnd('/')
        var stripped = true
        while (stripped) {
            stripped = false
            for (suffix in STRIPPABLE_SUFFIXES) {
                if (path.lowercase(Locale.US).endsWith(suffix)) {
                    path = path.dropLast(suffix.length).trimEnd('/')
                    stripped = true
                }
            }
        }
        val port = if (uri.port > 0) ":${uri.port}" else ""
        return "$scheme://$host$port$path"
    }

    /** Join a normalised base URL with an API path such as /v1/brain/think. */
    fun endpointUrl(baseUrl: String, path: String): String =
        baseUrl.trimEnd('/') + "/" + path.trimStart('/')

    // ---------------------------------------------------------- intent parse

    /**
     * Parse and validate an intent reply. Unknown behaviour -> null (the
     * local reflex brain keeps the figure alive). Unknown emotion falls
     * back to "calm", matching the server's own validation.
     */
    fun parseIntent(raw: String): BrainIntent? {
        var fields = parseJsonObject(raw) ?: return null
        // Tolerate {"ok":true,"intent":{...}} wrappers (scan/see replies).
        (fields["intent"] as? Map<*, *>)?.let { nested ->
            @Suppress("UNCHECKED_CAST")
            fields = nested as Map<String, Any?>
        }
        val behaviour = (fields["behaviour"] as? String)
            ?.trim()?.lowercase(Locale.US).orEmpty()
        if (behaviour !in ALLOWED_BEHAVIOURS) return null
        val emotionRaw = (fields["emotion"] as? String)
            ?.trim()?.lowercase(Locale.US).orEmpty()
        val emotion = if (emotionRaw in ALLOWED_EMOTIONS) emotionRaw else "calm"
        val speech = (fields["speech"] as? String)
            ?.trim()?.take(MAX_SPEECH_CHARS)?.ifBlank { null }
        val target = (fields["target"] as? String)
            ?.trim()?.take(MAX_TARGET_CHARS)?.ifBlank { null }
        @Suppress("UNCHECKED_CAST")
        val safety = fields["safety"] as? Map<String, Any?>
        // Respect safety.tap_allowed exactly: only an explicit true
        // keeps the tap. False or missing safety means reach, never tap.
        val tapAllowed = truthy(safety?.get("tap_allowed"))
        return BrainIntent(
            behaviour = behaviour,
            target = target,
            emotion = emotion,
            speech = speech,
            reason = (fields["reason"] as? String).orEmpty().take(200),
            source = (fields["source"] as? String).orEmpty().ifBlank { "server" },
            tap = if (tapAllowed) parseTap(fields) else null,
            requestScan = truthy(fields["request_scan"]) ||
                truthy(fields["requestScan"]),
            requestScreenshot = truthy(fields["request_screenshot"]) ||
                truthy(fields["requestScreenshot"]),
            goal = (fields["goal"] as? String)
                ?.trim()?.take(160)?.ifBlank { null },
            scanReason = (fields["scan_reason"] as? String)
                ?.trim()?.take(80)?.ifBlank { null },
            screenshotReason = (fields["screenshot_reason"] as? String)
                ?.trim()?.take(80)?.ifBlank { null },
            tapAllowed = tapAllowed,
            blockedReason = (safety?.get("blocked_reason") as? String)
                ?.trim()?.take(120)?.ifBlank { null },
            promptVersion = (fields["prompt_version"] as? String)
                .orEmpty().trim().take(32),
            rateLimited = truthy(fields["rate_limited"]),
            scanUsed = truthy(fields["scan_used"]),
            scanAgeSeconds = (fields["scan_age_seconds"] as? Number)?.toDouble()
        )
    }

    private fun truthy(value: Any?): Boolean =
        value == true || (value as? String)?.trim()?.lowercase(Locale.US) == "true"

    /** tap{label,x,y} object, or flat tap_label/tap_x/tap_y fields. */
    private fun parseTap(fields: Map<String, Any?>): TapRequest? {
        @Suppress("UNCHECKED_CAST")
        val tapMap = (fields["tap"] as? Map<String, Any?>)
            ?: (fields["tap_suggestion"] as? Map<String, Any?>)
        val label = ((tapMap?.get("label") as? String)
            ?: (fields["tap_label"] as? String))
            ?.trim()?.take(MAX_TARGET_CHARS)?.ifBlank { null }
        val x = (tapMap?.get("x") as? Number)?.toDouble()
            ?: (fields["tap_x"] as? Number)?.toDouble()
        val y = (tapMap?.get("y") as? Number)?.toDouble()
            ?: (fields["tap_y"] as? Number)?.toDouble()
        if (label == null && (x == null || y == null)) return null
        if ((x == null) != (y == null)) return label?.let { TapRequest(it, null, null) }
        return TapRequest(label, x, y)
    }

    /** Parse register/refresh token replies; null if anything is missing. */
    fun parseTokens(raw: String): BrainTokens? {
        val fields = parseJsonObject(raw) ?: return null
        val deviceId = (fields["device_id"] as? String)?.trim().orEmpty()
        val access = (fields["access_token"] as? String)?.trim().orEmpty()
        val refresh = (fields["refresh_token"] as? String)?.trim().orEmpty()
        if (deviceId.isEmpty() || access.isEmpty() || refresh.isEmpty()) return null
        val expires = (fields["expires_in"] as? Number)?.toLong() ?: 3600L
        return BrainTokens(deviceId, access, refresh, expires.coerceAtLeast(60L))
    }

    // -------------------------------------------------------- situation build

    /** Typing speed bucket from counts/speed only. */
    fun typingActivityBucket(
        speedNorm: Float,
        charsInWindow: Int,
        secondsSinceTyping: Float
    ): String = when {
        charsInWindow <= 0 || secondsSinceTyping > 4f -> "none"
        speedNorm >= 0.55f || charsInWindow >= 40 -> "fast"
        speedNorm >= 0.25f || charsInWindow >= 15 -> "medium"
        else -> "slow"
    }

    /** One mood word for the server, from the local inner state numbers. */
    fun moodWord(mood: Float, energy: Float, excitement: Float, boredom: Float): String =
        when {
            energy < 0.18f -> "sleepy"
            excitement > 0.65f -> "excited"
            mood > 0.75f -> "happy"
            mood < 0.35f -> "grumpy"
            boredom > 0.65f -> "bored"
            else -> "calm"
        }

    /** Clean one element label: single line, capped, no control characters. */
    fun sanitizeLabel(label: String): String =
        label.replace(Regex("[\\p{Cc}\\p{Cf}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(MAX_LABEL_CHARS)

    /**
     * Build the think request body. Element list is capped and labels are
     * sanitised here as a second line of defence; the caller additionally
     * excludes editable fields so typed content can never appear.
     */
    fun buildSituationJson(situation: SituationSnapshot): String {
        val elements = situation.visibleElements
            .map { it.copy(label = sanitizeLabel(it.label)) }
            .filter { it.label.isNotBlank() }
            .distinctBy { "${it.label}@${it.x},${it.y},${it.w}x${it.h}" }
            .take(MAX_ELEMENTS)
        val recent = situation.recentBehaviours
            .map { it.trim().lowercase(Locale.US) }
            .filter { it.isNotBlank() }
            .takeLast(MAX_RECENT_BEHAVIOURS)
        return buildString {
            append('{')
            append("\"mood\":").append(jsonString(situation.mood.take(24))).append(',')
            append("\"energy\":").append(jsonFloat(situation.energy)).append(',')
            append("\"curiosity\":").append(jsonFloat(situation.curiosity)).append(',')
            append("\"typing_activity\":")
                .append(jsonString(situation.typingActivity.take(12))).append(',')
            append("\"time\":").append(jsonString(situation.timeIso.take(40))).append(',')
            append("\"foreground_app\":")
                .append(jsonString(situation.foregroundApp.take(80))).append(',')
            append("\"foreground_app_package\":")
                .append(jsonString(situation.foregroundAppPackage.take(120))).append(',')
            append("\"visible_elements\":[")
            elements.forEachIndexed { index, element ->
                if (index > 0) append(',')
                append("{\"label\":").append(jsonString(element.label))
                append(",\"x\":").append(element.x)
                append(",\"y\":").append(element.y)
                append(",\"w\":").append(element.w.coerceAtLeast(0))
                append(",\"h\":").append(element.h.coerceAtLeast(0))
                append(",\"clickable\":").append(element.clickable)
                append(",\"editable\":").append(element.editable)
                append('}')
            }
            append("],\"recent_behaviours\":[")
            recent.forEachIndexed { index, behaviour ->
                if (index > 0) append(',')
                append(jsonString(behaviour.take(32)))
            }
            append("],")
            append("\"posture\":")
                .append(jsonString(situation.posture.take(32))).append(',')
            append("\"fallen\":").append(situation.fallen).append(',')
            append("\"still_seconds\":")
                .append(jsonSeconds(situation.stillSeconds)).append(',')
            append("\"sitting_seconds\":")
                .append(jsonSeconds(situation.sittingSeconds)).append(',')
            append("\"screen_width\":")
                .append(situation.screenWidth.coerceAtLeast(0)).append(',')
            append("\"screen_height\":")
                .append(situation.screenHeight.coerceAtLeast(0)).append(',')
            append("\"allow_tap\":").append(situation.allowTap).append(',')
            append("\"vision_enabled\":").append(situation.visionEnabled).append(',')
            append("\"speeches_last_hour\":")
                .append(situation.speechesLastHour.coerceAtLeast(0))
            append('}')
        }
    }

    private fun jsonSeconds(value: Float): String =
        String.format(Locale.US, "%.1f", value.coerceIn(0f, 86_400f))

    fun buildRegisterJson(pairingCode: String, deviceName: String): String =
        "{\"pairing_code\":${jsonString(pairingCode)}," +
            "\"device_name\":${jsonString(deviceName.take(80))}}"

    fun buildRefreshJson(refreshToken: String): String =
        "{\"refresh_token\":${jsonString(refreshToken)}}"


    // ------------------------------------------------------- scan / see / taps

    /** Generic editable-field hints the server also keeps as labels. */
    private val SAFE_EDITABLE_HINTS = setOf(
        "search", "search…", "search...", "খুঁজুন", "অনুসন্ধান"
    )

    /**
     * Label safe to send for one element. Callers pass
     * contentDescription/hint only — never element text. As a second
     * defence: password labels are always empty, and editable labels
     * survive only when they are a generic hint (anything else could
     * be typed content).
     */
    fun safeLabel(label: String, editable: Boolean, isPassword: Boolean): String =
        when {
            isPassword -> ""
            editable -> sanitizeLabel(label).takeIf {
                it.lowercase(Locale.US) in SAFE_EDITABLE_HINTS
            }.orEmpty()
            else -> sanitizeLabel(label)
        }

    fun safeElementLabel(element: ElementSummary): String =
        safeLabel(element.label, element.editable, element.password)

    /** Server scan-reason allowlist; map think scan_reason onto it. */
    fun normalizeScanReason(reason: String?): String = when (
        reason?.trim()?.lowercase(Locale.US)
    ) {
        "app_changed", "app_change" -> "app_change"
        "manual" -> "manual"
        "startup" -> "startup"
        else -> "requested"
    }

    /**
     * POST /v1/scan body (exact server fields): accessibility-tree
     * snapshot, labels contentDescription/hint only, capped at
     * [MAX_SCAN_ELEMENTS] with [truncated] set when the cap bites.
     */
    fun buildScanJson(
        reason: String?,
        foregroundApp: String,
        appPackage: String,
        screenWidth: Int,
        screenHeight: Int,
        truncated: Boolean,
        elements: List<ElementSummary>
    ): String {
        val safe = elements
            .map { it.copy(label = safeElementLabel(it)) }
            .filter { it.w > 0 && it.h > 0 }
        val capped = safe.take(MAX_SCAN_ELEMENTS)
        return buildString {
            append("{\"reason\":")
                .append(jsonString(normalizeScanReason(reason))).append(',')
            append("\"foreground_app\":")
                .append(jsonString(foregroundApp.take(120))).append(',')
            append("\"app_package\":")
                .append(jsonString(appPackage.take(120))).append(',')
            append("\"screen_width\":").append(screenWidth.coerceAtLeast(0)).append(',')
            append("\"screen_height\":").append(screenHeight.coerceAtLeast(0)).append(',')
            append("\"truncated\":")
                .append(truncated || safe.size > MAX_SCAN_ELEMENTS).append(',')
            append("\"elements\":[")
            capped.forEachIndexed { index, element ->
                if (index > 0) append(',')
                append("{\"label\":").append(jsonString(element.label))
                append(",\"x\":").append(element.x)
                append(",\"y\":").append(element.y)
                append(",\"w\":").append(element.w.coerceAtLeast(0))
                append(",\"h\":").append(element.h.coerceAtLeast(0))
                append(",\"role\":").append(
                    jsonString(element.role.ifBlank { element.className }.take(60))
                )
                append(",\"view_id\":").append(jsonString(element.viewId.take(80)))
                append(",\"clickable\":").append(element.clickable)
                append(",\"editable\":").append(element.editable)
                append(",\"is_password\":").append(element.password)
                append(",\"enabled\":").append(element.enabled)
                append(",\"visible\":").append(element.visible)
                append(",\"depth\":").append(element.depth.coerceIn(0, 64))
                append('}')
            }
            append("]}")
        }
    }

    /**
     * POST /v1/brain/see body (exact server fields): one screenshot as
     * a data URI, rare fallback only. Both permission flags must be
     * true or the server refuses (403) — callers check the eyes toggle
     * before capturing; this builder just states it honestly.
     */
    fun buildSeeJson(
        jpegBase64: String,
        permissionGranted: Boolean,
        visionEnabled: Boolean,
        situation: SituationSnapshot
    ): String {
        val dataUri = if (jpegBase64.startsWith("data:image/")) {
            jpegBase64
        } else {
            "data:image/jpeg;base64,$jpegBase64"
        }
        return buildString {
            append("{\"image_data_uri\":").append(jsonString(dataUri)).append(',')
            append("\"permission_granted\":").append(permissionGranted).append(',')
            append("\"vision_enabled\":").append(visionEnabled).append(',')
            append("\"situation\":").append(buildSituationJson(situation))
            append('}')
        }
    }

    val INTERACTION_TYPES: Set<String> = setOf(
        "app_change", "click", "focus", "scroll", "typing", "window"
    )

    /**
     * POST /v1/interactions body (exact server fields): at most
     * [MAX_INTERACTIONS_PER_BATCH] events. Typing is a count only;
     * password-field click/focus events are dropped entirely, and
     * element labels are re-vetted here (hint/contentDescription only,
     * editable only as a generic hint).
     */
    fun buildInteractionsJson(events: List<InteractionEvent>): String {
        val safe = events
            .filter { it.type in INTERACTION_TYPES }
            .filterNot {
                it.element?.isPassword == true && it.type in setOf("click", "focus")
            }
            .take(MAX_INTERACTIONS_PER_BATCH)
        return buildString {
            append("{\"events\":[")
            safe.forEachIndexed { index, event ->
                if (index > 0) append(',')
                append("{\"type\":").append(jsonString(event.type))
                append(",\"ts_ms\":").append(event.tsMs.coerceAtLeast(0L))
                append(",\"app_package\":")
                    .append(jsonString(event.appPackage.take(120)))
                append(",\"app_label\":")
                    .append(jsonString(event.appLabel.take(120)))
                append(",\"from_app\":").append(jsonNullableString(event.fromApp, 120))
                append(",\"to_app\":").append(jsonNullableString(event.toApp, 120))
                append(",\"element\":")
                val element = event.element?.takeIf { !it.isPassword }
                if (element == null) {
                    append("null")
                } else {
                    append("{\"label\":").append(
                        jsonString(
                            safeLabel(element.label, element.editable, false)
                        )
                    )
                    append(",\"x\":").append(element.x)
                    append(",\"y\":").append(element.y)
                    append(",\"w\":").append(element.w.coerceAtLeast(0))
                    append(",\"h\":").append(element.h.coerceAtLeast(0))
                    append(",\"clickable\":").append(element.clickable)
                    append(",\"editable\":").append(element.editable)
                    append(",\"is_password\":false}")
                }
                append(",\"count\":")
                    .append(event.count?.coerceIn(0, 100_000)?.toString() ?: "null")
                append(",\"direction\":").append(
                    jsonNullableString(
                        event.direction?.lowercase(Locale.US)
                            ?.takeIf { it in setOf("up", "down", "left", "right") },
                        12
                    )
                )
                append(",\"delta_y\":")
                    .append(event.deltaY?.coerceIn(-100_000, 100_000)?.toString() ?: "null")
                append(",\"window_type\":")
                    .append(jsonNullableString(event.windowType, 40))
                append(",\"element_count\":")
                    .append(event.elementCount?.coerceIn(0, 100_000)?.toString() ?: "null")
                append('}')
            }
            append("]}")
        }
    }

    private fun jsonNullableString(value: String?, maxChars: Int): String =
        value?.trim()?.take(maxChars)?.ifBlank { null }
            ?.let { jsonString(it) } ?: "null"

    // ------------------------------------------------------------- scheduling

    /**
     * Delay before the next think after [consecutiveFailures] failures.
     * The local reflex brain runs throughout; this only paces retries so a
     * sleeping/down server is never hammered.
     */
    fun thinkBackoffMs(consecutiveFailures: Int): Long = when {
        consecutiveFailures <= 0 -> THINK_INTERVAL_MS
        consecutiveFailures == 1 -> 10_000L
        consecutiveFailures == 2 -> 20_000L
        consecutiveFailures == 3 -> 40_000L
        else -> 60_000L
    }

    /** Speech gate: toggle on, speech present, and rare on the phone too. */
    fun shouldSpeak(
        intent: BrainIntent,
        speechEnabled: Boolean,
        lastSpokeAtMs: Long,
        nowMs: Long
    ): Boolean =
        speechEnabled &&
            !intent.speech.isNullOrBlank() &&
            (lastSpokeAtMs == 0L || nowMs - lastSpokeAtMs >= SPEECH_MIN_GAP_MS)

    // --------------------------------------------------------------- JSON bits

    fun jsonString(value: String): String = buildString {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (ch < ' ') {
                    append(String.format(Locale.US, "\\u%04x", ch.code))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    private fun jsonFloat(value: Float): String =
        String.format(Locale.US, "%.3f", value.coerceIn(0f, 1f))

    /**
     * Parse a JSON object, tolerating code fences or stray prose around it
     * (a model-backed server should not send those, but a reflex reply or
     * proxy error page must fail soft, not crash the figure).
     */
    internal fun parseJsonObject(raw: String): Map<String, Any?>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val candidates = listOf(trimmed, extractBraced(trimmed)).distinct()
        for (candidate in candidates) {
            if (candidate.isNullOrBlank()) continue
            try {
                val value = MiniJson(candidate).parse()
                if (value is Map<*, *>) {
                    @Suppress("UNCHECKED_CAST")
                    return value as Map<String, Any?>
                }
            } catch (e: Exception) {
                // Try the next candidate shape.
            }
        }
        return null
    }

    private fun extractBraced(text: String): String? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        return if (start >= 0 && end > start) text.substring(start, end + 1) else null
    }
}

/** Minimal JSON reader: objects, arrays, strings, numbers, booleans, null. */
private class MiniJson(private val text: String) {
    private var pos = 0

    fun parse(): Any? {
        val value = readValue()
        skipWhitespace()
        require(pos >= text.length) { "trailing characters" }
        return value
    }

    private fun skipWhitespace() {
        while (pos < text.length && text[pos].isWhitespace()) pos++
    }

    private fun peek(): Char {
        skipWhitespace()
        require(pos < text.length) { "unexpected end" }
        return text[pos]
    }

    private fun readValue(): Any? = when (peek()) {
        '{' -> readObject()
        '[' -> readArray()
        '"' -> readString()
        't' -> readLiteral("true", true)
        'f' -> readLiteral("false", false)
        'n' -> readLiteral("null", null)
        else -> readNumber()
    }

    private fun readObject(): Map<String, Any?> {
        expect('{')
        val out = LinkedHashMap<String, Any?>()
        if (peek() == '}') {
            pos++
            return out
        }
        while (true) {
            val key = readString()
            expect(':')
            out[key] = readValue()
            when (peek()) {
                ',' -> pos++
                '}' -> {
                    pos++
                    return out
                }
                else -> throw IllegalArgumentException("expected , or }")
            }
        }
    }

    private fun readArray(): List<Any?> {
        expect('[')
        val out = mutableListOf<Any?>()
        if (peek() == ']') {
            pos++
            return out
        }
        while (true) {
            out += readValue()
            when (peek()) {
                ',' -> pos++
                ']' -> {
                    pos++
                    return out
                }
                else -> throw IllegalArgumentException("expected , or ]")
            }
        }
    }

    private fun readString(): String {
        expect('"')
        val out = StringBuilder()
        while (pos < text.length) {
            val ch = text[pos++]
            when (ch) {
                '"' -> return out.toString()
                '\\' -> {
                    require(pos < text.length) { "bad escape" }
                    when (val esc = text[pos++]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            require(pos + 4 <= text.length) { "bad unicode escape" }
                            val hex = text.substring(pos, pos + 4)
                            pos += 4
                            out.append(hex.toInt(16).toChar())
                        }
                        else -> throw IllegalArgumentException("bad escape $esc")
                    }
                }
                else -> out.append(ch)
            }
        }
        throw IllegalArgumentException("unterminated string")
    }

    private fun readNumber(): Double {
        skipWhitespace()
        val start = pos
        if (pos < text.length && text[pos] == '-') pos++
        while (pos < text.length && text[pos] in "0123456789.eE+-") pos++
        require(pos > start) { "bad value" }
        return text.substring(start, pos).toDouble()
    }

    private fun readLiteral(word: String, value: Any?): Any? {
        skipWhitespace()
        require(text.startsWith(word, pos)) { "bad literal" }
        pos += word.length
        return value
    }

    private fun expect(ch: Char) {
        skipWhitespace()
        require(pos < text.length && text[pos] == ch) { "expected $ch" }
        pos++
    }
}
