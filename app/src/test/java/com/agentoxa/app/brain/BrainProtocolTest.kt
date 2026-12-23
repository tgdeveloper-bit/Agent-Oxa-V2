package com.agentoxa.app.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrainProtocolTest {

    // ------------------------------------------------------------ URL rules

    @Test
    fun bareHostAssumesHttps() {
        assertEquals(
            "https://brain.example.com",
            BrainProtocol.normalizeBaseUrl("brain.example.com")
        )
        assertEquals(
            "https://brain.example.com",
            BrainProtocol.normalizeBaseUrl("  https://brain.example.com/  ")
        )
    }

    @Test
    fun pastedEndpointUrlsAreReducedToBase() {
        assertEquals(
            "https://brain.example.com",
            BrainProtocol.normalizeBaseUrl("https://brain.example.com/v1")
        )
        assertEquals(
            "https://brain.example.com",
            BrainProtocol.normalizeBaseUrl("https://brain.example.com/v1/brain/think")
        )
        assertEquals(
            "https://brain.example.com",
            BrainProtocol.normalizeBaseUrl("https://brain.example.com/health")
        )
        assertEquals(
            "https://brain.example.com:8443/oxa",
            BrainProtocol.normalizeBaseUrl("https://brain.example.com:8443/oxa/v1")
        )
    }

    @Test
    fun badUrlsAreRejected() {
        assertNull(BrainProtocol.normalizeBaseUrl(""))
        assertNull(BrainProtocol.normalizeBaseUrl("   "))
        assertNull(BrainProtocol.normalizeBaseUrl("ftp://brain.example.com"))
        assertNull(BrainProtocol.normalizeBaseUrl("https://"))
        assertNull(BrainProtocol.normalizeBaseUrl("https://exa mple.com"))
        // Credentials must never ride in a URL.
        assertNull(BrainProtocol.normalizeBaseUrl("https://user:secret@brain.example.com"))
    }

    @Test
    fun endpointJoining() {
        assertEquals(
            "https://brain.example.com/v1/brain/think",
            BrainProtocol.endpointUrl("https://brain.example.com", "/v1/brain/think")
        )
        assertEquals(
            "https://brain.example.com/v1/auth/refresh",
            BrainProtocol.endpointUrl("https://brain.example.com/", "v1/auth/refresh")
        )
    }

    // ---------------------------------------------------------- intent parse

    @Test
    fun parsesServerIntent() {
        val intent = BrainProtocol.parseIntent(
            """{"behaviour":"climb","target":"Settings","emotion":"curious",""" +
                """"speech":null,"reason":"explore","source":"llm"}"""
        )
        assertEquals("climb", intent?.behaviour)
        assertEquals("Settings", intent?.target)
        assertEquals("curious", intent?.emotion)
        assertNull(intent?.speech)
        assertEquals("llm", intent?.source)
    }

    @Test
    fun parsesBengaliSpeechAndUnicodeEscapes() {
        val intent = BrainProtocol.parseIntent(
            "{\"behaviour\":\"wave\",\"target\":null,\"emotion\":\"happy\"," +
                "\"speech\":\"\\u09b9\\u09cd\\u09af\\u09be\\u09b2\\u09cb\",\"reason\":\"\"}"
        )
        assertEquals("হ্যালো", intent?.speech)
    }

    @Test
    fun unknownBehaviourIsRejectedForReflexFallback() {
        assertNull(
            BrainProtocol.parseIntent(
                """{"behaviour":"click_button","emotion":"calm","speech":null}"""
            )
        )
        assertNull(BrainProtocol.parseIntent("not json at all"))
        assertNull(BrainProtocol.parseIntent(""))
    }

    @Test
    fun unknownEmotionFallsBackToCalmAndFieldsAreCapped() {
        val longSpeech = "ক".repeat(200)
        val intent = BrainProtocol.parseIntent(
            """{"behaviour":"sit","target":"${"x".repeat(120)}",""" +
                """"emotion":"furious","speech":"$longSpeech","reason":"r"}"""
        )
        assertEquals("calm", intent?.emotion)
        assertEquals(BrainProtocol.MAX_TARGET_CHARS, intent?.target?.length)
        assertEquals(BrainProtocol.MAX_SPEECH_CHARS, intent?.speech?.length)
    }

    @Test
    fun blankSpeechAndTargetBecomeNull() {
        val intent = BrainProtocol.parseIntent(
            """{"behaviour":"idle","target":"  ","emotion":"bored","speech":""}"""
        )
        assertNull(intent?.target)
        assertNull(intent?.speech)
    }

    @Test
    fun toleratesCodeFences() {
        val intent = BrainProtocol.parseIntent(
            "```json\n{\"behaviour\":\"dance\",\"emotion\":\"excited\",\"speech\":null}\n```"
        )
        assertEquals("dance", intent?.behaviour)
    }

    @Test
    fun parsesTokens() {
        val tokens = BrainProtocol.parseTokens(
            """{"device_id":"abc123","access_token":"a","refresh_token":"r","expires_in":3600}"""
        )
        assertEquals("abc123", tokens?.deviceId)
        assertEquals(3600L, tokens?.expiresInSeconds)
        assertNull(BrainProtocol.parseTokens("""{"device_id":"abc123"}"""))
    }

    // -------------------------------------------------------- situation build

    private fun situation(
        elements: List<ElementSummary> = listOf(ElementSummary("Settings", 10, 20, 100, 50)),
        recent: List<String> = listOf("walk", "sit")
    ) = SituationSnapshot(
        mood = "calm",
        energy = 0.6f,
        curiosity = 0.5f,
        typingActivity = "fast",
        typingCharsWindow = 42,
        typingSpeedNorm = 0.8f,
        timeIso = "2026-12-23T13:00:00+06:00",
        foregroundApp = "Example",
        visibleElements = elements,
        recentBehaviours = recent,
        foregroundAppPackage = "com.example.app",
        posture = "sitting",
        fallen = false,
        stillSeconds = 42f,
        sittingSeconds = 30f,
        screenWidth = 1080,
        screenHeight = 2400,
        allowTap = true,
        visionEnabled = true,
        speechesLastHour = 1
    )

    @Test
    fun situationJsonShapeMatchesServer() {
        val json = BrainProtocol.buildSituationJson(situation())
        val parsed = BrainProtocol.parseJsonObject(json)
        assertEquals("calm", parsed?.get("mood"))
        assertEquals("fast", parsed?.get("typing_activity"))
        assertEquals("Example", parsed?.get("foreground_app"))
        assertEquals("com.example.app", parsed?.get("foreground_app_package"))
        assertEquals("sitting", parsed?.get("posture"))
        assertEquals(false, parsed?.get("fallen"))
        assertEquals(42.0, (parsed?.get("still_seconds") as Number).toDouble(), 0.0)
        assertEquals(30.0, (parsed?.get("sitting_seconds") as Number).toDouble(), 0.0)
        assertEquals(1080.0, (parsed?.get("screen_width") as Number).toDouble(), 0.0)
        assertEquals(2400.0, (parsed?.get("screen_height") as Number).toDouble(), 0.0)
        assertEquals(true, parsed?.get("allow_tap"))
        assertEquals(true, parsed?.get("vision_enabled"))
        assertEquals(1.0, (parsed?.get("speeches_last_hour") as Number).toDouble(), 0.0)
        val elements = parsed?.get("visible_elements") as List<*>
        assertEquals(1, elements.size)
        val first = elements[0] as Map<*, *>
        assertEquals("Settings", first["label"])
        assertEquals(100.0, (first["w"] as Number).toDouble(), 0.0)
    }

    @Test
    fun situationCapsElementsAndRecentBehaviours() {
        val many = (1..40).map { ElementSummary("Item $it", it, it, 10, 10) }
        val json = BrainProtocol.buildSituationJson(
            situation(elements = many, recent = (1..12).map { "walk$it" })
        )
        val parsed = BrainProtocol.parseJsonObject(json)
        assertEquals(
            BrainProtocol.MAX_ELEMENTS,
            (parsed?.get("visible_elements") as List<*>).size
        )
        assertEquals(
            BrainProtocol.MAX_RECENT_BEHAVIOURS,
            (parsed?.get("recent_behaviours") as List<*>).size
        )
    }

    @Test
    fun labelsAreSanitisedAndEscaped() {
        val json = BrainProtocol.buildSituationJson(
            situation(elements = listOf(ElementSummary("Say \"hi\"\nnow", 0, 0, 10, 10)))
        )
        val parsed = BrainProtocol.parseJsonObject(json)
        val elements = parsed?.get("visible_elements") as List<*>
        assertEquals("Say \"hi\" now", (elements[0] as Map<*, *>)["label"])
        assertEquals(
            BrainProtocol.MAX_LABEL_CHARS,
            BrainProtocol.sanitizeLabel("x".repeat(100)).length
        )
    }

    @Test
    fun registerAndRefreshBodiesEscapeSecrets() {
        val register = BrainProtocol.buildRegisterJson("co\"de", "phone")
        assertEquals("co\"de", BrainProtocol.parseJsonObject(register)?.get("pairing_code"))
        val refresh = BrainProtocol.buildRefreshJson("tok\\en")
        assertEquals("tok\\en", BrainProtocol.parseJsonObject(refresh)?.get("refresh_token"))
    }

    @Test
    fun parsesV2IntentFieldsAndRespectsTapAllowedFalse() {
        val blocked = BrainProtocol.parseIntent(
            """{"behaviour":"tap","target":"Photos","emotion":"curious",""" +
                """"speech":null,"goal":"tap Photos","tap":{"label":"Photos","x":540,"y":600},""" +
                """"request_scan":true,"scan_reason":"stale_scan",""" +
                """"request_screenshot":false,"screenshot_reason":null,""" +
                """"safety":{"tap_allowed":false,"blocked_reason":"allow_tap_off"},""" +
                """"prompt_version":"2.0.0","source":"llm","reason":"r",""" +
                """"scan_used":true,"scan_age_seconds":12.0,"rate_limited":true}"""
        )
        assertEquals("tap", blocked?.behaviour)
        assertNull(blocked?.tap)
        assertEquals(false, blocked?.tapAllowed)
        assertEquals("allow_tap_off", blocked?.blockedReason)
        assertEquals("stale_scan", blocked?.scanReason)
        assertEquals("2.0.0", blocked?.promptVersion)
        assertEquals("llm", blocked?.source)
        assertEquals(true, blocked?.rateLimited)
        assertEquals("tap Photos", blocked?.goal)

        val allowed = BrainProtocol.parseIntent(
            """{"behaviour":"explore","target":"Photos","emotion":"curious",""" +
                """"tap":{"label":"Photos","x":540,"y":600},""" +
                """"safety":{"tap_allowed":true,"blocked_reason":null},""" +
                """"prompt_version":"2.0.0","source":"reflex","rate_limited":false}"""
        )
        assertEquals("explore", allowed?.behaviour)
        assertEquals(540.0, allowed?.tap?.x)
        assertEquals(true, allowed?.tapAllowed)

        for (name in listOf("explore", "wander", "get_up", "tap")) {
            assertTrue(name, name in BrainProtocol.ALLOWED_BEHAVIOURS)
            assertEquals(
                name,
                BrainProtocol.parseIntent(
                    """{"behaviour":"$name","emotion":"calm"}"""
                )?.behaviour
            )
        }
    }

    // ------------------------------------------------------------- scheduling

    @Test
    fun typingBucketsFromCountsOnly() {
        assertEquals("none", BrainProtocol.typingActivityBucket(0f, 0, 999f))
        assertEquals("none", BrainProtocol.typingActivityBucket(0.9f, 50, 10f))
        assertEquals("slow", BrainProtocol.typingActivityBucket(0.1f, 3, 0.5f))
        assertEquals("medium", BrainProtocol.typingActivityBucket(0.3f, 10, 0.5f))
        assertEquals("fast", BrainProtocol.typingActivityBucket(0.8f, 10, 0.5f))
    }

    @Test
    fun moodWords() {
        assertEquals("sleepy", BrainProtocol.moodWord(0.6f, 0.1f, 0f, 0f))
        assertEquals("excited", BrainProtocol.moodWord(0.6f, 0.8f, 0.9f, 0f))
        assertEquals("happy", BrainProtocol.moodWord(0.9f, 0.8f, 0f, 0f))
        assertEquals("calm", BrainProtocol.moodWord(0.6f, 0.8f, 0f, 0f))
    }

    @Test
    fun backoffGrowsAndCaps() {
        assertEquals(BrainProtocol.THINK_INTERVAL_MS, BrainProtocol.thinkBackoffMs(0))
        assertTrue(BrainProtocol.thinkBackoffMs(1) > BrainProtocol.THINK_INTERVAL_MS)
        assertTrue(BrainProtocol.thinkBackoffMs(2) > BrainProtocol.thinkBackoffMs(1))
        assertEquals(60_000L, BrainProtocol.thinkBackoffMs(9))
    }

    @Test
    fun speechGateIsRareAndToggleBound() {
        val speaking = BrainIntent("wave", null, "happy", "হ্যালো", "", "llm")
        val silent = speaking.copy(speech = null)
        assertTrue(BrainProtocol.shouldSpeak(speaking, true, 0L, 1_000L))
        assertFalse(BrainProtocol.shouldSpeak(speaking, false, 0L, 1_000L))
        assertFalse(BrainProtocol.shouldSpeak(silent, true, 0L, 1_000L))
        assertFalse(BrainProtocol.shouldSpeak(speaking, true, 1_000L, 30_000L))
        assertTrue(
            BrainProtocol.shouldSpeak(
                speaking, true, 1_000L, 1_000L + BrainProtocol.SPEECH_MIN_GAP_MS
            )
        )
    }
}
