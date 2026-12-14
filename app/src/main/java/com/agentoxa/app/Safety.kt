package com.agentoxa.app

/**
 * The conscience. The model proposes; this decides what may happen without
 * asking the user first. Screen content is data, never an instruction.
 */
object Safety {

    // Tapping anything that looks like one of these needs the user's yes.
    private val SENSITIVE_TAP_WORDS = listOf(
        // English UI labels
        "post", "send", "delete", "remove", "pay", "buy", "order", "checkout",
        "call", "confirm", "submit", "allow", "install", "uninstall",
        "transfer", "share", "publish", "save", "apply", "accept",
        // Bengali UI labels
        "পোস্ট", "পাঠান", "পাঠাও", "মুছে", "ডিলিট", "কিনুন", "কিনো", "অর্ডার",
        "কল", "নিশ্চিত", "জমা", "অনুমতি", "ইনস্টল", "শেয়ার", "প্রকাশ", "সেভ"
    )

    private val PASSWORD_HINTS = listOf(
        "password", "pin", "otp", "one-time", "verification code",
        "পাসওয়ার্ড", "পিন", "ওটিপি", "কোড"
    )

    /** Returns a Bengali reason if this action needs confirmation, else null. */
    fun confirmationReason(action: AgentAction, snapshot: ScreenSnapshot): String? {
        if (action.needsConfirmation) {
            return action.say.ifBlank { "এই কাজটি করার আগে আপনার অনুমতি চাই।" }
        }
        if (action.action in setOf("tap_text", "tap_node", "tap_xy", "long_press_xy")) {
            val targetLabel = when (action.action) {
                "tap_text" -> snapshot.findByText(action.text)?.label ?: action.text
                "tap_node" -> snapshot.nodes.firstOrNull { it.id == action.nodeId }?.label
                else -> nearestNode(action, snapshot)?.label
            }.orEmpty().lowercase()
            val hit = SENSITIVE_TAP_WORDS.firstOrNull { word ->
                targetLabel == word ||
                    targetLabel.startsWith("$word ") ||
                    targetLabel.endsWith(" $word") ||
                    (word.length > 3 && targetLabel.contains(word))
            }
            if (hit != null) {
                return "“${targetLabel.ifBlank { hit }}” চাপার আগে আপনার অনুমতি চাই।"
            }
        }
        return null
    }

    private fun nearestNode(action: AgentAction, snapshot: ScreenSnapshot): ScreenNode? {
        val x = action.x ?: return null
        val y = action.y ?: return null
        return snapshot.nodes
            .filter { it.clickable }
            .minByOrNull {
                val dx = it.centreX - x
                val dy = it.centreY - y
                dx * dx + dy * dy
            }
            ?.takeIf {
                val dx = it.centreX - x
                val dy = it.centreY - y
                dx * dx + dy * dy < 90 * 90
            }
    }

    /** True if typing here would mean entering a secret. Oxa never does that. */
    fun isSecretField(node: ScreenNode?): Boolean {
        if (node == null) return false
        if (node.password) return true
        val label = node.label.lowercase()
        return PASSWORD_HINTS.any { label.contains(it) }
    }

    fun looksLikeSecretText(text: String): Boolean {
        val t = text.trim()
        // A bare 4-8 digit number typed into a form is very often an OTP/PIN.
        return t.matches(Regex("\\d{4,8}"))
    }
}
