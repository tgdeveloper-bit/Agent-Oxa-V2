package com.agentoxa.app.brain

import com.agentoxa.app.living.Behaviour
import com.agentoxa.app.living.InnerState
import com.agentoxa.app.living.Platform
import com.agentoxa.app.living.Vec2
import com.agentoxa.app.living.WorldMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntentMappingTest {

    private fun platform(
        label: String,
        left: Float = 100f,
        top: Float = 400f,
        right: Float = 300f,
        bottom: Float = 500f,
        clickable: Boolean = true,
        editable: Boolean = false
    ) = Platform(left, top, right, bottom, label, clickable, editable, false, 0)

    private fun world(platforms: List<Platform>) =
        WorldMap(1080f, 2400f, "com.example.app", platforms, 0L)

    private fun intent(behaviour: String, target: String? = null) =
        BrainIntent(behaviour, target, "curious", null, "", "llm")

    @Test
    fun everyServerBehaviourMapsToABodyBehaviour() {
        for (name in BrainProtocol.ALLOWED_BEHAVIOURS) {
            assertNotNull("no mapping for $name", IntentMapping.mapBehaviour(name))
        }
        assertEquals(Behaviour.SIT_DANGLE, IntentMapping.mapBehaviour("dangle"))
        assertEquals(Behaviour.EXPLORE, IntentMapping.mapBehaviour("explore"))
        assertEquals(Behaviour.WANDER, IntentMapping.mapBehaviour("wander"))
        assertEquals(Behaviour.GET_UP, IntentMapping.mapBehaviour("get_up"))
        assertEquals(Behaviour.REACH, IntentMapping.mapBehaviour("tap"))
        assertEquals(Behaviour.WATCH_TYPING, IntentMapping.mapBehaviour("watch_typing"))
        assertNull(IntentMapping.mapBehaviour("click_button"))
        assertNull(IntentMapping.mapBehaviour(""))
    }

    @Test
    fun serverNamesRoundTripForRecentBehaviours() {
        assertEquals("dangle", IntentMapping.serverName(Behaviour.SIT_DANGLE))
        assertEquals("watch_typing", IntentMapping.serverName(Behaviour.WATCH_TYPING))
        assertEquals("walk", IntentMapping.serverName(Behaviour.WALK))
        assertEquals("explore", IntentMapping.serverName(Behaviour.EXPLORE))
        assertEquals("wander", IntentMapping.serverName(Behaviour.WANDER))
        assertEquals("get_up", IntentMapping.serverName(Behaviour.GET_UP))
    }

    @Test
    fun targetMatchingExactThenContains() {
        val settings = platform("Settings")
        val camera = platform("Camera", left = 400f, right = 600f)
        val world = world(listOf(settings, camera))
        val feet = Vec2(540f, 2300f)
        assertEquals(settings, IntentMapping.findTargetPlatform(world, "settings", feet))
        assertEquals(camera, IntentMapping.findTargetPlatform(world, "Cam", feet))
        assertNull(IntentMapping.findTargetPlatform(world, "Gallery", feet))
        assertNull(IntentMapping.findTargetPlatform(world, null, feet))
    }

    @Test
    fun editableFieldsNeverMatchByLabel() {
        // An editable field's label would be typed content; it must not
        // be matchable (or sent) by name. The generic spot still works.
        val field = platform("my secret draft", editable = true, clickable = false)
        val world = world(listOf(field))
        val feet = Vec2(540f, 2300f)
        assertNull(IntentMapping.findTargetPlatform(world, "my secret draft", feet))
        assertEquals(field, IntentMapping.findTargetPlatform(world, "input-field", feet))
    }

    @Test
    fun sitIntentTargetsElementEdge() {
        val card = platform("Card", left = 200f, top = 800f, right = 800f, bottom = 1000f)
        val intention = IntentMapping.intentionFor(
            intent("sit", "Card"), world(listOf(card)), Vec2(240f, 2300f)
        )
        assertEquals(Behaviour.SIT, intention?.behaviour)
        assertEquals(card, intention?.platform)
        assertEquals(800f, intention?.target?.y ?: -1f, 0.1f)
        assertTrue((intention?.target?.x ?: 9999f) < 300f) // nearer (left) edge
    }

    @Test
    fun hangIntentTargetsBottomEdge() {
        val bar = platform("Bar", left = 0f, top = 200f, right = 1080f, bottom = 320f)
        val intention = IntentMapping.intentionFor(
            intent("hang", "Bar"), world(listOf(bar)), Vec2(540f, 2300f)
        )
        assertEquals(Behaviour.HANG, intention?.behaviour)
        assertEquals(320f, intention?.target?.y ?: -1f, 0.1f)
    }

    @Test
    fun walkWithoutTargetCrossesTheFloor() {
        val intention = IntentMapping.intentionFor(
            intent("walk"), world(emptyList()), Vec2(200f, 2300f)
        )
        assertEquals(Behaviour.WALK, intention?.behaviour)
        assertTrue((intention?.target?.x ?: 0f) > 540f)
    }

    @Test
    fun watchTypingFindsEditableField() {
        val field = platform("", top = 1800f, bottom = 1900f, editable = true, clickable = false)
        val intention = IntentMapping.intentionFor(
            intent("watch_typing"), world(listOf(field)), Vec2(540f, 2300f)
        )
        assertEquals(Behaviour.WATCH_TYPING, intention?.behaviour)
        assertEquals(field, intention?.platform)
    }

    @Test
    fun exploreAndWanderTravelWithoutTarget() {
        val feet = Vec2(200f, 2300f)
        val explore = IntentMapping.intentionFor(
            intent("explore"), world(emptyList()), feet
        )
        assertEquals(Behaviour.EXPLORE, explore?.behaviour)
        assertTrue((explore?.target?.x ?: 0f) > 540f)
        val wander = IntentMapping.intentionFor(
            intent("wander", "Camera"),
            world(listOf(platform("Camera", left = 400f, right = 600f))),
            feet
        )
        assertEquals(Behaviour.WANDER, wander?.behaviour)
        assertEquals("Camera", wander?.platform?.label)
        val getUp = IntentMapping.intentionFor(
            intent("get_up"), world(emptyList()), feet
        )
        assertEquals(Behaviour.GET_UP, getUp?.behaviour)
    }

    @Test
    fun unknownBehaviourProducesNoIntention() {
        assertNull(
            IntentMapping.intentionFor(
                intent("open_app", "Facebook"), world(emptyList()), Vec2(0f, 0f)
            )
        )
    }

    @Test
    fun emotionsNudgeInnerStateWithinBounds() {
        val state = InnerState(mood = 0.95f, excitement = 0.9f)
        IntentMapping.applyEmotion(state, "excited")
        assertTrue(state.mood <= 1f)
        assertTrue(state.excitement <= 1f)
        val calm = InnerState()
        val before = calm.mood
        IntentMapping.applyEmotion(calm, "calm")
        assertEquals(before, calm.mood, 0.0001f)
        val curious = InnerState(curiosity = 0.5f)
        IntentMapping.applyEmotion(curious, "curious")
        assertTrue(curious.curiosity > 0.5f)
    }
}
