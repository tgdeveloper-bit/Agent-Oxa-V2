package com.agentoxa.app

import org.json.JSONObject

/** One visible element on the current screen, as seen through Accessibility. */
data class ScreenNode(
    val id: Int,
    val text: String,
    val description: String,
    val className: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val password: Boolean,
    /** Bounds in 0..1000 relative coordinates: left, top, right, bottom. */
    val bounds: IntArray
) {
    val centreX: Int get() = (bounds[0] + bounds[2]) / 2
    val centreY: Int get() = (bounds[1] + bounds[3]) / 2
    val label: String get() = text.ifBlank { description }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        if (text.isNotBlank()) put("text", text.take(160))
        if (description.isNotBlank() && description != text) {
            put("desc", description.take(160))
        }
        put("class", className.substringAfterLast('.'))
        if (clickable) put("clickable", true)
        if (editable) put("editable", true)
        if (scrollable) put("scrollable", true)
        if (password) put("password", true)
        put("bounds", bounds.joinToString(",", "[", "]"))
    }
}

data class ScreenSnapshot(
    val packageName: String,
    val nodes: List<ScreenNode>,
    val screenWidth: Int,
    val screenHeight: Int
) {
    /** Stable fingerprint used to detect loops and unchanged screens. */
    val fingerprint: String
        get() = packageName + "|" + nodes.joinToString(";") {
            "${it.label}|${it.bounds.joinToString(",")}"
        }.hashCode().toString()

    fun toJson(): JSONObject = JSONObject().apply {
        put("app_package", packageName)
        put("coordinate_system", "0..1000 relative to screen width/height")
        put("nodes", org.json.JSONArray().apply { nodes.forEach { put(it.toJson()) } })
    }

    fun findByText(query: String): ScreenNode? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        return nodes.firstOrNull { it.label.trim().lowercase() == q }
            ?: nodes.filter { it.clickable }
                .firstOrNull { it.label.lowercase().contains(q) }
            ?: nodes.firstOrNull { it.label.lowercase().contains(q) }
    }
}

/** A single action chosen by the brain. Exactly one action per model reply. */
data class AgentAction(
    val say: String,
    val action: String,
    val text: String = "",
    val nodeId: Int? = null,
    val x: Int? = null,
    val y: Int? = null,
    val appName: String = "",
    val packageName: String = "",
    val direction: String = "",
    val waitMs: Long = 0,
    val question: String = "",
    val needsConfirmation: Boolean = false
) {
    fun describeForHistory(): String = buildString {
        append(action)
        if (text.isNotBlank()) append(" text=\"").append(text.take(80)).append('"')
        if (nodeId != null) append(" node=").append(nodeId)
        if (appName.isNotBlank()) append(" app=").append(appName)
        if (direction.isNotBlank()) append(" dir=").append(direction)
    }

    companion object {
        val ALLOWED = setOf(
            "tap_text", "tap_node", "tap_xy", "long_press_xy", "type_text",
            "scroll", "swipe", "back", "home", "recents", "open_app",
            "wait", "ask_user", "done", "fail"
        )

        /** Parse the model's reply, tolerating code fences or stray prose. */
        fun parse(raw: String): AgentAction {
            val start = raw.indexOf('{')
            val end = raw.lastIndexOf('}')
            require(start >= 0 && end > start) { "মডেলের উত্তর বোঝা যায়নি।" }
            val json = JSONObject(raw.substring(start, end + 1))
            val action = json.optString("action").trim().lowercase()
            require(action in ALLOWED) { "অজানা অ্যাকশন: $action" }
            return AgentAction(
                say = json.optString("say").trim(),
                action = action,
                text = json.optString("text"),
                nodeId = if (json.has("node_id") && !json.isNull("node_id")) {
                    json.optInt("node_id")
                } else null,
                x = if (json.has("x") && !json.isNull("x")) json.optInt("x") else null,
                y = if (json.has("y") && !json.isNull("y")) json.optInt("y") else null,
                appName = json.optString("app_name").trim(),
                packageName = json.optString("package").trim(),
                direction = json.optString("direction").trim().lowercase(),
                waitMs = json.optLong("wait_ms", 0).coerceIn(0, 10_000),
                question = json.optString("question").trim(),
                needsConfirmation = json.optBoolean("needs_confirmation", false)
            )
        }
    }
}
