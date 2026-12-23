package com.agentoxa.app.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TapSafetyTest {

    @Test
    fun safeLabelsAllowed() {
        assertTrue(TapSafety.isAllowed("Photos", "Photos", "com.example.gallery"))
        assertTrue(TapSafety.isAllowed("গান", "গান", "com.example.music"))
        assertTrue(TapSafety.isAllowed(null, "Home", "com.example.app"))
    }

    @Test
    fun sensitiveEnglishBlocked() {
        for (label in listOf(
            "Password", "Pay now", "Delete photo", "Send", "Call Mom",
            "Buy", "Confirm", "Banking", "Security settings", "Checkout"
        )) {
            assertFalse(label, TapSafety.isAllowed(label, label, "com.example.app"))
        }
    }

    @Test
    fun sensitiveBengaliBlocked() {
        for (label in listOf(
            "পাসওয়ার্ড", "টাকা পাঠান", "মুছে ফেলুন", "কল করুন",
            "কিনুন", "নিশ্চিত করুন", "বিকাশ", "সেটিংস"
        )) {
            assertFalse(label, TapSafety.isAllowed(label, label, "com.example.app"))
        }
    }

    @Test
    fun elementLabelUnderPointCannotBeTalkedPast() {
        // Server claims "Photos" but the real element says "Delete".
        assertFalse(TapSafety.isAllowed("Photos", "Delete", "com.example.app"))
        assertNotNull(TapSafety.blockReason("Photos", "Delete", "com.example.app"))
    }

    @Test
    fun bankingAndSettingsPackagesBlocked() {
        assertFalse(TapSafety.isAllowed("Home", "Home", "com.bKash.customerapp"))
        assertFalse(TapSafety.isAllowed("Home", "Home", "com.android.settings"))
        assertFalse(TapSafety.isAllowed("Home", "Home", "com.example.bankapp"))
    }

    @Test
    fun rateLimiterAllowsThreePerMinute() {
        val limiter = TapRateLimiter()
        assertTrue(limiter.tryAcquire(0L))
        assertTrue(limiter.tryAcquire(10_000L))
        assertTrue(limiter.tryAcquire(20_000L))
        assertFalse(limiter.tryAcquire(30_000L))
        assertEquals(0, limiter.remaining(30_000L))
        // Window slides: after a minute the first tap expires.
        assertTrue(limiter.tryAcquire(60_001L))
    }

    @Test
    fun tapCoordinatesArePixels() {
        val pixels = TapRequest("Photos", 540.0, 600.0)
        assertEquals(540f to 600f, pixels.resolvePixels(1080f, 2400f))
        // Small values are pixels too, never normalised fractions.
        assertEquals(
            1f to 1f,
            TapRequest("Photos", 1.0, 1.0).resolvePixels(1080f, 2400f)
        )
        assertNull(TapRequest("x", -1.0, 50.0).resolvePixels(1080f, 2400f))
        assertNull(TapRequest("x", 5000.0, 10.0).resolvePixels(1080f, 2400f))
        assertNull(TapRequest("x", null, null).resolvePixels(1080f, 2400f))
    }

    @Test
    fun intentParsesTapAndScanRequests() {
        val intent = BrainProtocol.parseIntent(
            """{"behaviour":"reach","target":"Photos","emotion":"curious",""" +
                """"speech":null,"reason":"look","source":"llm",""" +
                """"request_scan":true,"scan_reason":"no_scan",""" +
                """"request_screenshot":false,""" +
                """"safety":{"tap_allowed":true,"blocked_reason":null},""" +
                """"tap":{"label":"Photos","x":540,"y":720}}"""
        )
        assertTrue(intent!!.requestScan)
        assertFalse(intent.requestScreenshot)
        assertEquals("Photos", intent.tap?.label)
        assertEquals(540.0, intent.tap?.x)
        assertEquals("no_scan", intent.scanReason)
    }

    @Test
    fun wrappedIntentAndFlatTapParse() {
        val intent = BrainProtocol.parseIntent(
            """{"ok":true,"intent":{"behaviour":"walk","emotion":"calm",""" +
                """"tap_label":"Music","tap_x":200,"tap_y":400,""" +
                """"safety":{"tap_allowed":true,"blocked_reason":null},""" +
                """"request_screenshot":true}}"""
        )
        assertEquals("walk", intent?.behaviour)
        assertEquals("Music", intent?.tap?.label)
        assertTrue(intent!!.requestScreenshot)
    }

    @Test
    fun scanJsonExactShapeAndNeverLeaksEditableOrPasswordLabels() {
        val json = BrainProtocol.buildScanJson(
            reason = "stale_scan",
            foregroundApp = "Example",
            appPackage = "com.example.app",
            screenWidth = 1080,
            screenHeight = 2400,
            truncated = false,
            elements = listOf(
                ElementSummary(
                    "secret typed text", 0, 0, 100, 50,
                    editable = true, role = "android.widget.EditText",
                    viewId = "com.example:id/input", depth = 2
                ),
                ElementSummary(
                    "Search", 0, 55, 100, 50,
                    editable = true, role = "android.widget.EditText"
                ),
                ElementSummary(
                    "hunter2", 0, 110, 100, 50,
                    editable = true, password = true
                ),
                ElementSummary(
                    "Photos", 0, 165, 100, 50,
                    clickable = true, role = "android.widget.Button",
                    viewId = "com.example:id/photos", depth = 3
                )
            )
        )
        assertFalse(json.contains("secret typed text"))
        assertFalse(json.contains("hunter2"))
        val parsed = BrainProtocol.parseJsonObject(json)!!
        assertEquals(
            setOf(
                "reason", "foreground_app", "app_package", "screen_width",
                "screen_height", "truncated", "elements"
            ),
            parsed.keys
        )
        assertEquals("requested", parsed["reason"])
        assertEquals("Example", parsed["foreground_app"])
        assertEquals("com.example.app", parsed["app_package"])
        assertEquals(false, parsed["truncated"])
        val elements = parsed["elements"] as List<*>
        val first = elements[0] as Map<*, *>
        assertEquals(
            setOf(
                "label", "x", "y", "w", "h", "role", "view_id", "clickable",
                "editable", "is_password", "enabled", "visible", "depth"
            ),
            first.keys
        )
        assertEquals("", first["label"])
        assertEquals("Search", (elements[1] as Map<*, *>)["label"])
        assertEquals("", (elements[2] as Map<*, *>)["label"])
        assertEquals(true, (elements[2] as Map<*, *>)["is_password"])
        assertEquals("Photos", (elements[3] as Map<*, *>)["label"])
        assertEquals("android.widget.Button", (elements[3] as Map<*, *>)["role"])
    }

    @Test
    fun scanJsonCapsAt300AndMarksTruncated() {
        val many = (1..350).map { ElementSummary("Item $it", 0, it, 10, 10) }
        val json = BrainProtocol.buildScanJson(
            "app_changed", "Example", "com.example.app", 1080, 2400,
            truncated = false, elements = many
        )
        val parsed = BrainProtocol.parseJsonObject(json)!!
        assertEquals("app_change", parsed["reason"])
        assertEquals(true, parsed["truncated"])
        assertEquals(300, (parsed["elements"] as List<*>).size)
    }

    @Test
    fun interactionsExactShapeCountsOnlyAndMax100() {
        val buffer = InteractionBuffer()
        buffer.record(
            InteractionEvent(
                "click", 100L, "com.example.app", "Example",
                element = InteractionElement("Photos", 0, 0, 100, 50, clickable = true)
            )
        )
        buffer.record(
            InteractionEvent("typing", 200L, "com.example.app", "Example", count = 5)
        )
        buffer.record(
            InteractionEvent("typing", 300L, "com.example.app", "Example", count = 7)
        )
        buffer.record(
            InteractionEvent(
                "focus", 400L, "com.example.app", "Example",
                element = InteractionElement(
                    "typed secret", 0, 60, 100, 50, editable = true
                )
            )
        )
        // Password events and unknown types never enter the buffer.
        buffer.record(
            InteractionEvent(
                "click", 500L, "com.example.app", "Example",
                element = InteractionElement(
                    "hunter2", 0, 120, 100, 50,
                    editable = true, isPassword = true
                )
            )
        )
        buffer.record(InteractionEvent("text_change", 600L, "com.example.app", "Example"))
        val batch = buffer.drain()
        assertEquals(3, batch.size)
        assertEquals(12, batch.first { it.type == "typing" }.count)

        val json = BrainProtocol.buildInteractionsJson(batch)
        assertFalse(json.contains("typed secret"))
        assertFalse(json.contains("hunter2"))
        val parsed = BrainProtocol.parseJsonObject(json)!!
        assertEquals(setOf("events"), parsed.keys)
        val events = parsed["events"] as List<*>
        val click = events[0] as Map<*, *>
        assertEquals(
            setOf(
                "type", "ts_ms", "app_package", "app_label", "from_app",
                "to_app", "element", "count", "direction", "delta_y",
                "window_type", "element_count"
            ),
            click.keys
        )
        val element = click["element"] as Map<*, *>
        assertEquals(
            setOf(
                "label", "x", "y", "w", "h", "clickable", "editable",
                "is_password"
            ),
            element.keys
        )
        assertEquals("Photos", element["label"])
        // Failed batch can be restored without losing events.
        buffer.restore(batch)
        assertEquals(3, buffer.size())

        val many = (1..150).map {
            InteractionEvent("window", it.toLong(), "com.example.app", "Example")
        }
        val capped = BrainProtocol.parseJsonObject(
            BrainProtocol.buildInteractionsJson(many)
        )!!
        assertEquals(100, (capped["events"] as List<*>).size)
    }

    @Test
    fun seeJsonExactShape() {
        val situation = SituationSnapshot(
            mood = "curious", energy = 0.8f, curiosity = 0.9f,
            typingActivity = "none", typingCharsWindow = 0,
            typingSpeedNorm = 0f, timeIso = "14:30",
            foregroundApp = "Example", visibleElements = emptyList(),
            recentBehaviours = listOf("explore"),
            foregroundAppPackage = "com.example.app",
            screenWidth = 1080, screenHeight = 2400,
            allowTap = true, visionEnabled = true
        )
        val json = BrainProtocol.buildSeeJson(
            jpegBase64 = "QUJD",
            permissionGranted = true,
            visionEnabled = true,
            situation = situation
        )
        val parsed = BrainProtocol.parseJsonObject(json)!!
        assertEquals(
            setOf(
                "image_data_uri", "permission_granted", "vision_enabled",
                "situation"
            ),
            parsed.keys
        )
        assertEquals("data:image/jpeg;base64,QUJD", parsed["image_data_uri"])
        assertEquals(true, parsed["permission_granted"])
        assertEquals(true, parsed["vision_enabled"])
        val nested = parsed["situation"] as Map<*, *>
        assertEquals(true, nested["vision_enabled"])
        assertEquals("com.example.app", nested["foreground_app_package"])
    }

    @Test
    fun thinkCadenceIsFourToSixSeconds() {
        assertTrue(BrainProtocol.THINK_INTERVAL_MS in 4_000L..6_000L)
        assertTrue(BrainProtocol.EVENT_MIN_GAP_MS < BrainProtocol.THINK_INTERVAL_MS)
    }
}
