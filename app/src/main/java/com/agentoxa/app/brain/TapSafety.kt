package com.agentoxa.app.brain

import java.util.Locale

/**
 * Phone-side final say on server-requested taps. The brain server may
 * ask; this decides. A tap is allowed only when the label (the server's
 * label AND the label of the element actually under the point, when
 * known) and the foreground package contain nothing sensitive, and the
 * rate limit (max 3 taps/minute) has room. Pure Kotlin, unit-tested.
 *
 * Blocked on purpose, English + Bengali: password/PIN/OTP, payment /
 * banking / wallet, delete, send/post/publish, call, purchase/order,
 * confirm/submit/allow, install/uninstall, security settings, logout.
 * When in doubt, do not tap — reaching toward a thing without clicking
 * is always allowed and is what curiosity does instead.
 */
object TapSafety {

    const val MAX_TAPS_PER_MINUTE = 3
    const val TAP_WINDOW_MS = 60_000L

    private val BLOCKED_WORDS = listOf(
        // English
        "password", "passcode", "pin", "otp", "one-time", "verification code",
        "pay", "payment", "bank", "banking", "wallet", "transfer", "bkash",
        "nagad", "rocket", "upay", "balance", "withdraw", "deposit", "loan",
        "delete", "remove", "erase", "trash", "discard",
        "send", "post", "publish", "share", "submit", "confirm", "allow",
        "accept", "agree", "approve", "authorize", "authorise",
        "call", "dial", "video call", "voice call",
        "buy", "purchase", "order", "checkout", "cart", "price", "subscribe",
        "install", "uninstall", "download",
        "security", "privacy", "permission", "settings", "logout", "log out",
        "sign in", "sign up", "login", "register", "reset", "change password",
        "save", "apply", "yes", "ok", "continue", "next", "done", "finish",
        "unlock", "lock", "fingerprint", "face id",
        // Bengali
        "পাসওয়ার্ড", "পাসওয়ার্ড", "পিন", "ওটিপি", "কোড",
        "পেমেন্ট", "টাকা", "ব্যাংক", "বিকাশ", "নগদ", "রকেট", "ওয়ালেট", "ওয়ালেট",
        "মুছে", "ডিলিট", "সরান", "বাদ",
        "পাঠান", "পাঠাও", "পোস্ট", "প্রকাশ", "শেয়ার", "শেয়ার", "জমা",
        "নিশ্চিত", "অনুমতি", "সম্মতি", "গ্রহণ",
        "কল", "ফোন",
        "কিনুন", "কিনো", "কেনা", "অর্ডার", "দাম", "মূল্য",
        "ইনস্টল", "ডাউনলোড",
        "নিরাপত্তা", "গোপনীয়তা", "গোপনীয়তা", "সেটিংস", "লগআউট", "লগ আউট",
        "সাইন ইন", "লগইন", "নিবন্ধন",
        "সেভ", "সংরক্ষণ", "হ্যাঁ", "ঠিক আছে", "চালিয়ে", "চালিয়ে", "পরবর্তী", "শেষ"
    )

    /** Packages that are never tapped in, whatever the label says. */
    private val BLOCKED_PACKAGE_HINTS = listOf(
        "bank", "bkash", "nagad", "rocket", "wallet", "payment", "pay.",
        ".pay", "finance", "settings", "packageinstaller", "permissioncontroller"
    )

    /** Bengali reason the tap is blocked, or null when it may proceed. */
    fun blockReason(
        serverLabel: String?,
        elementLabelAtPoint: String?,
        foregroundPackage: String
    ): String? {
        val pkg = foregroundPackage.lowercase(Locale.US)
        if (BLOCKED_PACKAGE_HINTS.any { pkg.contains(it) }) {
            return "এই অ্যাপে Oxa নিজে চাপ দেবে না (ব্যাংক/পেমেন্ট/সেটিংস জাতীয় অ্যাপ)।"
        }
        for (label in listOf(serverLabel, elementLabelAtPoint)) {
            val text = label?.trim()?.lowercase(Locale.US).orEmpty()
            if (text.isEmpty()) continue
            val hit = BLOCKED_WORDS.firstOrNull { word ->
                text == word ||
                    text.startsWith("$word ") ||
                    text.endsWith(" $word") ||
                    text.contains(" $word ") ||
                    // Longer words may appear inside a label ("Delete photo").
                    (word.length > 3 && text.contains(word))
            }
            if (hit != null) {
                return "“${label?.trim()}” সংবেদনশীল মনে হচ্ছে, তাই Oxa চাপ দেয়নি।"
            }
        }
        return null
    }

    fun isAllowed(
        serverLabel: String?,
        elementLabelAtPoint: String?,
        foregroundPackage: String
    ): Boolean = blockReason(serverLabel, elementLabelAtPoint, foregroundPackage) == null
}

/** Sliding-window tap rate limiter: at most [TapSafety.MAX_TAPS_PER_MINUTE]. */
class TapRateLimiter {
    private val tapTimesMs = ArrayDeque<Long>()

    /** True (and records the tap) when a tap may happen at [nowMs]. */
    fun tryAcquire(nowMs: Long): Boolean {
        prune(nowMs)
        if (tapTimesMs.size >= TapSafety.MAX_TAPS_PER_MINUTE) return false
        tapTimesMs.addLast(nowMs)
        return true
    }

    fun remaining(nowMs: Long): Int {
        prune(nowMs)
        return (TapSafety.MAX_TAPS_PER_MINUTE - tapTimesMs.size).coerceAtLeast(0)
    }

    private fun prune(nowMs: Long) {
        while (tapTimesMs.isNotEmpty() &&
            nowMs - tapTimesMs.first() >= TapSafety.TAP_WINDOW_MS
        ) {
            tapTimesMs.removeFirst()
        }
    }
}

/**
 * Buffers accessibility interaction events for POST /v1/interactions.
 * Only the exact server event types are kept; typing is a count only,
 * password-field events never enter, and consecutive typing/scroll
 * events in the same app coalesce so a busy screen cannot flood the
 * batch. Batches drain at most
 * [BrainProtocol.MAX_INTERACTIONS_PER_BATCH] events.
 */
class InteractionBuffer(private val maxEvents: Int = 300) {
    private val events = ArrayDeque<InteractionEvent>()

    @Synchronized
    fun record(event: InteractionEvent) {
        if (event.type !in BrainProtocol.INTERACTION_TYPES) return
        if (event.element?.isPassword == true) return
        val last = events.lastOrNull()
        if (last != null && last.type == event.type &&
            last.appPackage == event.appPackage &&
            event.type in setOf("typing", "scroll")
        ) {
            events.removeLast()
            events.addLast(
                last.copy(
                    tsMs = event.tsMs,
                    count = (last.count ?: 0) + (event.count ?: 0),
                    deltaY = if (event.type == "scroll") {
                        (last.deltaY ?: 0) + (event.deltaY ?: 0)
                    } else {
                        last.deltaY
                    },
                    direction = event.direction ?: last.direction
                )
            )
            return
        }
        if (events.size >= maxEvents) events.removeFirst()
        events.addLast(event)
    }

    @Synchronized
    fun size(): Int = events.size

    /** Take up to one batch (oldest first) for a POST; rest stay queued. */
    @Synchronized
    fun drain(
        maxBatch: Int = BrainProtocol.MAX_INTERACTIONS_PER_BATCH
    ): List<InteractionEvent> {
        val out = mutableListOf<InteractionEvent>()
        while (events.isNotEmpty() && out.size < maxBatch) {
            out += events.removeFirst()
        }
        return out
    }

    /** Put a failed batch back at the front, order preserved. */
    @Synchronized
    fun restore(batch: List<InteractionEvent>) {
        for (event in batch.asReversed()) {
            if (events.size >= maxEvents) events.removeLast()
            events.addFirst(event)
        }
    }
}
