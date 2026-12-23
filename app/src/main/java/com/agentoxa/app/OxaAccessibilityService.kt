package com.agentoxa.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.agentoxa.app.living.LivingOverlay
import com.agentoxa.app.living.LivingPermissions
import com.agentoxa.app.living.LivingPrefs
import com.agentoxa.app.living.WorldMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Oxa's eyes and hands.
 *
 * Eyes: turns the accessibility tree into a compact list of visible nodes.
 * Hands: taps, swipes, typing and global actions through gestures.
 * It also draws the floating status/stop pill and confirmation panel using
 * the accessibility overlay window, so the user can always interrupt.
 */
class OxaAccessibilityService : AccessibilityService() {

    private var overlayView: LinearLayout? = null
    private var overlayStatus: TextView? = null
    private var confirmationView: LinearLayout? = null

    /** The living stick figure (version 1: body + world awareness). */
    private var living: LivingOverlay? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Speech.init(this)
        living = LivingOverlay(this) { WorldMap.fromSnapshot(snapshot()) }
        living?.start()
    }

    fun applyLivingPermissions(permissions: LivingPermissions) {
        LivingPrefs.save(this, permissions)
        living?.applyPermissions(permissions)
    }

    fun livingPermissions(): LivingPermissions =
        living?.permissions ?: LivingPrefs.load(this)

    /** Brain-server settings changed in the app; apply them live. */
    fun refreshBrainSettings() {
        living?.refreshBrainSettings()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // The task engine polls a fresh snapshot each step. For the
        // living figure we only forward activity signals: typing counts
        // and timing, never typed content and never passwords.
        val figure = living ?: return
        when (event?.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                val source = event.source
                if (source?.isPassword == true) return
                val changed = event.addedCount + event.removedCount
                figure.onUserTyping(if (changed > 0) changed else 1)
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> figure.onUserActivity()
        }
    }

    override fun onInterrupt() {
        AgentEngine.stop("সিস্টেম বাধা দিয়েছে, কাজ থামানো হলো।")
    }

    override fun onDestroy() {
        living?.stop()
        living = null
        hideOverlay()
        if (instance === this) instance = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ eyes

    fun snapshot(): ScreenSnapshot {
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels.coerceAtLeast(1)
        val height = metrics.heightPixels.coerceAtLeast(1)
        val root = rootInActiveWindow
        val nodes = mutableListOf<ScreenNode>()
        // Never send Oxa's own screen (settings, keys, commands) to the brain.
        if (root != null && root.packageName?.toString() != packageName) {
            collect(root, nodes, width, height)
        }
        return ScreenSnapshot(
            packageName = root?.packageName?.toString().orEmpty(),
            nodes = nodes.take(140),
            screenWidth = width,
            screenHeight = height
        )
    }

    private fun collect(
        node: AccessibilityNodeInfo,
        out: MutableList<ScreenNode>,
        screenWidth: Int,
        screenHeight: Int
    ) {
        if (out.size >= 180) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val visible = node.isVisibleToUser && rect.width() > 0 && rect.height() > 0 &&
            rect.bottom > 0 && rect.top < screenHeight &&
            rect.right > 0 && rect.left < screenWidth
        val text = if (node.isPassword) "" else node.text?.toString().orEmpty().trim()
        val description = node.contentDescription?.toString().orEmpty().trim()
        val interesting = visible && (
            text.isNotBlank() || description.isNotBlank() ||
                node.isClickable || node.isEditable || node.isScrollable
            )
        if (interesting) {
            out += ScreenNode(
                id = out.size,
                text = text,
                description = description,
                className = node.className?.toString().orEmpty(),
                clickable = node.isClickable,
                editable = node.isEditable,
                scrollable = node.isScrollable,
                password = node.isPassword,
                bounds = intArrayOf(
                    (rect.left * 1000 / screenWidth).coerceIn(0, 1000),
                    (rect.top * 1000 / screenHeight).coerceIn(0, 1000),
                    (rect.right * 1000 / screenWidth).coerceIn(0, 1000),
                    (rect.bottom * 1000 / screenHeight).coerceIn(0, 1000)
                )
            )
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, out, screenWidth, screenHeight)
        }
    }

    // ----------------------------------------------------------------- hands

    suspend fun tapRelative(x1000: Int, y1000: Int, longPress: Boolean = false): Boolean {
        val metrics = resources.displayMetrics
        val x = x1000.coerceIn(0, 1000) * metrics.widthPixels / 1000f
        val y = y1000.coerceIn(0, 1000) * metrics.heightPixels / 1000f
        return gesture(
            listOf(x to y),
            durationMs = if (longPress) 650 else 90
        )
    }

    suspend fun swipe(direction: String): Boolean {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat()
        val h = metrics.heightPixels.toFloat()
        val points = when (direction) {
            "up" -> listOf(w * 0.5f to h * 0.32f, w * 0.5f to h * 0.72f)
            "left" -> listOf(w * 0.22f to h * 0.5f, w * 0.78f to h * 0.5f)
            "right" -> listOf(w * 0.78f to h * 0.5f, w * 0.22f to h * 0.5f)
            else -> listOf(w * 0.5f to h * 0.72f, w * 0.5f to h * 0.32f) // down
        }
        return gesture(points, durationMs = 320)
    }

    private suspend fun gesture(
        points: List<Pair<Float, Float>>,
        durationMs: Long
    ): Boolean = suspendCancellableCoroutine { continuation ->
        val path = Path().apply {
            moveTo(points.first().first, points.first().second)
            points.drop(1).forEach { lineTo(it.first, it.second) }
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
        val dispatched = dispatchGesture(
            GestureDescription.Builder().addStroke(stroke).build(),
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (continuation.isActive) continuation.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (continuation.isActive) continuation.resume(false)
                }
            },
            null
        )
        if (!dispatched && continuation.isActive) continuation.resume(false)
    }

    /** Type into the focused editable field, or the first editable field. */
    fun typeText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = findEditable(root, focusedOnly = true)
            ?: findEditable(root, focusedOnly = false)
            ?: return false
        if (target.isPassword) return false
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text
            )
        }
        if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return true
        }
        // Fallback: clipboard + paste, for apps that reject ACTION_SET_TEXT.
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("oxa", text))
        return target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    fun focusedEditableLabel(): ScreenNode? {
        val snapshot = snapshot()
        return snapshot.nodes.firstOrNull { it.editable }
    }

    private fun findEditable(
        node: AccessibilityNodeInfo,
        focusedOnly: Boolean
    ): AccessibilityNodeInfo? {
        if (node.isEditable && node.isVisibleToUser &&
            (!focusedOnly || node.isFocused)
        ) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findEditable(child, focusedOnly)?.let { return it }
        }
        return null
    }

    fun openApp(appName: String, packageName: String): Boolean {
        val pm = packageManager
        if (packageName.isNotBlank()) {
            pm.getLaunchIntentForPackage(packageName)?.let {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(it)
                return true
            }
        }
        val query = appName.trim().lowercase()
        if (query.isEmpty()) return false
        val launcherIntent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
        val candidates = pm.queryIntentActivities(launcherIntent, 0)
        val match = candidates.firstOrNull {
            it.loadLabel(pm).toString().lowercase() == query
        } ?: candidates.firstOrNull {
            it.loadLabel(pm).toString().lowercase().contains(query) ||
                it.activityInfo.packageName.lowercase().contains(query.replace(" ", ""))
        } ?: return false
        val launch = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(match.activityInfo.packageName, match.activityInfo.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launch)
        return true
    }

    fun global(action: String): Boolean = performGlobalAction(
        when (action) {
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            else -> GLOBAL_ACTION_BACK
        }
    )

    // --------------------------------------------------------------- overlay

    fun showStatus(statusBn: String) {
        val windowManager = getSystemService(WindowManager::class.java)
        if (overlayView == null) {
            val status = TextView(this).apply {
                setTextColor(Color.WHITE)
                textSize = 13f
                maxLines = 2
            }
            val stop = Button(this).apply {
                text = "থামাও"
                setOnClickListener { AgentEngine.stop("আপনি কাজটি থামিয়েছেন।") }
            }
            val layout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setBackgroundColor(Color.argb(225, 20, 16, 48))
                setPadding(24, 10, 10, 10)
                // Compact pill: it must not cover the app's own top bar,
                // where buttons such as Post usually live.
                addView(
                    status,
                    LinearLayout.LayoutParams(
                        (220 * resources.displayMetrics.density).toInt(),
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                )
                addView(stop)
            }
            overlayStatus = status
            overlayView = layout
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                x = 16
                y = 120
            }
            try {
                windowManager.addView(layout, params)
            } catch (e: Exception) {
                overlayView = null
                overlayStatus = null
                return
            }
        }
        overlayStatus?.text = statusBn
    }

    fun hideOverlay() {
        val windowManager = getSystemService(WindowManager::class.java)
        overlayView?.let { try { windowManager.removeView(it) } catch (e: Exception) {} }
        confirmationView?.let { try { windowManager.removeView(it) } catch (e: Exception) {} }
        overlayView = null
        overlayStatus = null
        confirmationView = null
    }

    /** Bengali yes/no panel drawn over the current app. */
    suspend fun askConfirmation(questionBn: String): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        val windowManager = getSystemService(WindowManager::class.java)
        val title = TextView(this).apply {
            text = questionBn
            setTextColor(Color.WHITE)
            textSize = 17f
            setPadding(8, 8, 8, 20)
        }
        lateinit var layout: LinearLayout
        fun answer(value: Boolean) {
            try { windowManager.removeView(layout) } catch (e: Exception) {}
            if (confirmationView === layout) confirmationView = null
            if (!deferred.isCompleted) deferred.complete(value)
        }
        val yes = Button(this).apply {
            text = "হ্যাঁ, করো"
            setOnClickListener { answer(true) }
        }
        val no = Button(this).apply {
            text = "না, থামাও"
            setOnClickListener { answer(false) }
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(yes, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(no, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(242, 24, 18, 58))
            setPadding(36, 30, 36, 30)
            addView(title)
            addView(buttons)
        }
        confirmationView = layout
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.CENTER }
        return try {
            windowManager.addView(layout, params)
            deferred.await()
        } catch (e: Exception) {
            false
        }
    }

    companion object {
        @Volatile
        var instance: OxaAccessibilityService? = null
            private set

        val isConnected: Boolean get() = instance != null
    }
}
