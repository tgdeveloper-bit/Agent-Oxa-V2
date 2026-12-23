package com.agentoxa.app.brain

import java.net.URI
import java.util.Locale

/**
 * Wire protocol with the Agent Oxa brain server (agent-oxa-brain-server).
 *
 * Pure Kotlin on purpose: no Android, no org.json, so every rule here is
 * unit-testable on the JVM. The server is the mind; it returns an INTENT
 * only — {behaviour, target, emotion, speech, reason}. There is no task
 * execution in this version: an intent can move the figure, never click,
 * type or open an app.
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
    val source: String
)

/** Tokens returned by register/refresh. Stored encrypted on the phone. */
data class BrainTokens(
    val deviceId: String,
    val accessToken: String,
    val refreshToken: String,
    val expiresInSeconds: Long
)

/** One visible element summary: label + pixel bounds, nothing else. */
data class ElementSummary(
    val label: String,
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int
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
    val recentBehaviours: List<String>
)

object BrainProtocol {

    /** Mirrors ALLOWED_BEHAVIOURS in the server's app/brain.py. */
    val ALLOWED_BEHAVIOURS: Set<String> = setOf(
        "walk", "run", "sit", "sleep", "wave", "jump", "climb", "reach",
        "watch_typing", "look_around", "stretch", "scratch_head", "dangle",
        "dance", "yawn", "sneeze", "shiver", "celebrate", "sulk", "peek",
        "push", "hang", "swing", "roll", "crawl", "tiptoe", "stumble",
        "wake_up", "lie_down", "hide", "follow_finger", "idle"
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

    /** Regular think cadence; ~7.5/min, inside the server's 12/min budget. */
    const val THINK_INTERVAL_MS = 8_000L

    /** Interesting events (typing burst, app change) may think sooner, but
     *  never more often than this, so the budget still holds. */
    const val EVENT_MIN_GAP_MS = 6_000L

    /** Even if the server speaks, the phone enforces rarity. */
    const val SPEECH_MIN_GAP_MS = 90_000L

    // ------------------------------------------------------------ URL rules

    private val STRIPPABLE_SUFFIXES = listOf(
        "/v1/devices/register", "/v1/devices/revoke", "/v1/auth/refresh",
        "/v1/brain/think", "/v1/brain/see", "/v1/events", "/v1/memory",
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
        val fields = parseJsonObject(raw) ?: return null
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
        return BrainIntent(
            behaviour = behaviour,
            target = target,
            emotion = emotion,
            speech = speech,
            reason = (fields["reason"] as? String).orEmpty().take(200),
            source = (fields["source"] as? String).orEmpty().ifBlank { "server" }
        )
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
            // Extra count/speed fields: current server ignores unknown
            // fields; they document that only counts are ever sent.
            append("\"typing_chars_window\":")
                .append(situation.typingCharsWindow.coerceIn(0, 500)).append(',')
            append("\"typing_speed_norm\":")
                .append(jsonFloat(situation.typingSpeedNorm)).append(',')
            append("\"time\":").append(jsonString(situation.timeIso.take(40))).append(',')
            append("\"foreground_app\":")
                .append(jsonString(situation.foregroundApp.take(80))).append(',')
            append("\"visible_elements\":[")
            elements.forEachIndexed { index, element ->
                if (index > 0) append(',')
                append("{\"label\":").append(jsonString(element.label))
                append(",\"x\":").append(element.x)
                append(",\"y\":").append(element.y)
                append(",\"w\":").append(element.w.coerceAtLeast(0))
                append(",\"h\":").append(element.h.coerceAtLeast(0))
                append('}')
            }
            append("],\"recent_behaviours\":[")
            recent.forEachIndexed { index, behaviour ->
                if (index > 0) append(',')
                append(jsonString(behaviour.take(32)))
            }
            append("]}")
        }
    }

    fun buildRegisterJson(pairingCode: String, deviceName: String): String =
        "{\"pairing_code\":${jsonString(pairingCode)}," +
            "\"device_name\":${jsonString(deviceName.take(80))}}"

    fun buildRefreshJson(refreshToken: String): String =
        "{\"refresh_token\":${jsonString(refreshToken)}}"

    // ------------------------------------------------------------- scheduling

    /**
     * Delay before the next think after [consecutiveFailures] failures.
     * The local reflex brain runs throughout; this only paces retries so a
     * sleeping/down server is never hammered.
     */
    fun thinkBackoffMs(consecutiveFailures: Int): Long = when {
        consecutiveFailures <= 0 -> THINK_INTERVAL_MS
        consecutiveFailures == 1 -> 12_000L
        consecutiveFailures == 2 -> 24_000L
        consecutiveFailures == 3 -> 45_000L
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
