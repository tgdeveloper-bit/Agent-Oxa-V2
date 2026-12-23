package com.agentoxa.app

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Task-command entry point. The old per-phone proxy brain is gone
 * (0.4.0): all thinking happens on Mr Dulal's main brain server, which
 * drives the living figure (think/scan/safe-tap). Direct task commands
 * typed here are therefore answered honestly in Bengali instead of
 * silently calling a proxy that no longer has settings UI. The legacy
 * loop below is kept compiling for reference but is not started.
 */
object AgentEngine {

    val isRunning = mutableStateOf(false)
    val statusBn = mutableStateOf("আমি প্রস্তুত। বাংলায় আপনার কাজটি বলুন।")
    val log = mutableStateListOf<String>()
    val pendingQuestionBn = mutableStateOf<String?>(null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var answerDeferred: CompletableDeferred<String>? = null

    private const val MAX_STEPS = 40

    fun start(context: Context, goalBn: String) {
        val goal = goalBn.trim()
        if (goal.isEmpty() || isRunning.value) return
        val service = OxaAccessibilityService.instance
        if (service == null) {
            report("আগে Accessibility অনুমতি চালু করুন, তারপর আবার বলুন।")
            return
        }
        Speech.init(context)
        val brain = com.agentoxa.app.brain.BrainSettingsStore.load(context)
        report(
            if (brain.isPaired && brain.brainEnabled) {
                "এখন সব ভাবনা আপনার মূল brain server-এ হয় — প্রক্সি আর নেই। " +
                    "Oxa সার্ভারের মন নিয়ে স্ক্রিনে ঘুরবে, দেখবে, নিরাপদ জায়গায় " +
                    "হাত দিয়ে চাপও দিতে পারবে। সরাসরি কাজের নির্দেশ " +
                    "(যেমন পোস্ট করা) brain server দিয়ে চালু করা পরের ধাপে আসবে।"
            } else {
                "আগে উপরে brain server-এর ঠিকানা আর জোড়া দেওয়ার কোড দিয়ে " +
                    "জোড়া দিন। এখন সব ভাবনা ওই মূল সার্ভারেই হয়, প্রক্সি আর নেই।"
            }
        )
        // Legacy proxy loop intentionally not started (see class doc).
    }

    fun stop(reasonBn: String) {
        if (!isRunning.value) return
        job?.cancel()
        answerDeferred?.cancel()
        isRunning.value = false
        pendingQuestionBn.value = null
        OxaAccessibilityService.instance?.hideOverlay()
        Speech.stop()
        report(reasonBn)
    }

    fun answerQuestion(answerBn: String) {
        val answer = answerBn.trim()
        if (answer.isEmpty()) return
        pendingQuestionBn.value = null
        answerDeferred?.complete(answer)
    }

    private suspend fun runLoop(
        settings: OxaSettings,
        service: OxaAccessibilityService,
        goalBn: String
    ) {
        val history = mutableListOf<String>()
        var userAnswer: String? = null
        var lastFingerprint = ""
        var sameScreenCount = 0
        var lastActionKey = ""
        var repeatedActionCount = 0

        report("ঠিক আছে, কাজ শুরু করছি: $goalBn")
        service.showStatus("Oxa কাজ করছে…")

        for (step in 1..MAX_STEPS) {
            delay(650) // let the previous screen settle
            val snapshot = service.snapshot()

            if (snapshot.fingerprint == lastFingerprint) {
                sameScreenCount++
            } else {
                sameScreenCount = 0
                lastFingerprint = snapshot.fingerprint
            }
            if (sameScreenCount >= 4) {
                report("স্ক্রিন বদলাচ্ছে না, তাই আমি থেমে গেলাম। আপনি দেখে আবার বলুন।")
                return
            }

            val action = BrainClient.nextAction(
                settings, goalBn, history, snapshot, userAnswer
            )
            userAnswer = null

            val actionKey = action.describeForHistory() + "@" + snapshot.fingerprint
            if (actionKey == lastActionKey) repeatedActionCount++ else {
                repeatedActionCount = 0
                lastActionKey = actionKey
            }
            if (repeatedActionCount >= 2) {
                report("একই কাজ বারবার হচ্ছে, তাই থেমে গেলাম। অন্যভাবে বলে দেখুন।")
                return
            }

            if (action.say.isNotBlank()) {
                report(action.say)
                service.showStatus(action.say)
            }

            when (action.action) {
                "done" -> {
                    report(action.say.ifBlank { "কাজটি শেষ হয়েছে।" })
                    return
                }
                "fail" -> {
                    report(action.say.ifBlank { "দুঃখিত, কাজটি করা যায়নি।" })
                    return
                }
                "ask_user" -> {
                    val question = action.question.ifBlank {
                        action.say.ifBlank { "আপনার সাহায্য দরকার।" }
                    }
                    report(question)
                    service.showStatus(question)
                    pendingQuestionBn.value = question
                    val deferred = CompletableDeferred<String>()
                    answerDeferred = deferred
                    userAnswer = deferred.await()
                    history += "user answered a question"
                    continue
                }
            }

            val confirmation = Safety.confirmationReason(action, snapshot)
            if (confirmation != null) {
                report(confirmation)
                val approved = service.askConfirmation(confirmation)
                if (!approved) {
                    report("ঠিক আছে, আমি থেমে গেলাম।")
                    return
                }
                history += "user approved: ${action.describeForHistory()}"
            }

            val outcome = execute(service, snapshot, action)
            history += "${action.describeForHistory()} -> $outcome"
            addLog("ধাপ $step: ${action.describeForHistory()} ($outcome)")
        }
        report("অনেক ধাপ হয়ে গেছে, তাই থামলাম। কাজটি আবার ছোট করে বলুন।")
    }

    private suspend fun execute(
        service: OxaAccessibilityService,
        snapshot: ScreenSnapshot,
        action: AgentAction
    ): String = when (action.action) {
        "tap_node" -> {
            val node = snapshot.nodes.firstOrNull { it.id == action.nodeId }
            if (node == null) "node not found"
            else if (service.tapRelative(node.centreX, node.centreY)) "tapped"
            else "tap failed"
        }
        "tap_text" -> {
            val node = snapshot.findByText(action.text)
            if (node == null) "text not found: ${action.text}"
            else if (service.tapRelative(node.centreX, node.centreY)) "tapped"
            else "tap failed"
        }
        "tap_xy" -> {
            if (service.tapRelative(action.x ?: 500, action.y ?: 500)) "tapped"
            else "tap failed"
        }
        "long_press_xy" -> {
            if (service.tapRelative(action.x ?: 500, action.y ?: 500, longPress = true)) {
                "long pressed"
            } else "long press failed"
        }
        "type_text" -> {
            val field = snapshot.nodes.firstOrNull { it.editable }
            when {
                Safety.isSecretField(field) ->
                    "refused: secret field"
                Safety.looksLikeSecretText(action.text) ->
                    "refused: looks like a code"
                service.typeText(action.text) -> "typed"
                else -> "no editable field"
            }
        }
        "scroll", "swipe" -> {
            val direction = action.direction.ifBlank { "down" }
            if (service.swipe(direction)) "swiped $direction" else "swipe failed"
        }
        "back", "home", "recents" -> {
            if (service.global(action.action)) action.action else "global action failed"
        }
        "open_app" -> {
            if (service.openApp(action.appName, action.packageName)) {
                "opened ${action.appName}"
            } else "app not found: ${action.appName}"
        }
        "wait" -> {
            delay(action.waitMs.coerceIn(300, 10_000))
            "waited"
        }
        else -> "unsupported"
    }

    private fun report(messageBn: String) {
        statusBn.value = messageBn
        // Same line again (e.g. pressing start with no proxy saved):
        // do not spam the work log or repeat the speech.
        if (!addLog(messageBn)) return
        Speech.speakBengali(messageBn)
    }

    /** Adds a log line unless it repeats the newest one. */
    private fun addLog(message: String): Boolean {
        if (log.firstOrNull() == message) return false
        log.add(0, message)
        trimLog()
        return true
    }

    private fun trimLog() {
        while (log.size > 80) log.removeAt(log.lastIndex)
    }
}
