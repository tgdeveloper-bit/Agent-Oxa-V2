package com.agentoxa.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.agentoxa.app.brain.ElementSummary
import com.agentoxa.app.brain.InteractionElement
import com.agentoxa.app.brain.InteractionEvent
import com.agentoxa.app.brain.ScanSnapshot
import com.agentoxa.app.living.LivingOverlay
import com.agentoxa.app.living.LivingPermissions
import com.agentoxa.app.living.LivingPrefs
import com.agentoxa.app.living.WorldMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.math.max

/**
 * Oxa's eyes and hands.
 *
 * Eyes: the accessibility tree (labels/bounds/flags) is the primary
 * sense — scanned when the brain server asks (request_scan), plus a
 * counts-only stream of interaction events. A screenshot is taken only
 * as a rare fallback when the server explicitly requests one and the
 * eyes toggle is on. Password text and editable-field labels never
 * leave this service.
 * Hands: one safe tap at a time for the living figure (TapSafety has
 * already approved it), plus the task-engine gestures.
 * It also draws the floating status/stop pill and confirmation panel.
 */

/** One downscaled JPEG screenshot, base64, ready for /v1/brain/see. */
data class ScreenshotCapture(val jpegBase64: String, val width: Int, val height: Int)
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
        living = LivingOverlay(
            context = this,
            worldProvider = { WorldMap.fromSnapshot(snapshot()) },
            scanProvider = { scanElements() },
            screenshotProvider = { captureScreenshotJpeg() },
            tapPerformer = { x, y -> tapPixels(x, y) }
        )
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

    // Last foreground app seen, for app_change from/to.
    private var lastForegroundPackage: String = ""
    private var lastForegroundLabel: String = ""

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Forward activity signals only: exact interaction events with
        // counts/bounds/labels (contentDescription/hint only). Typed
        // content and passwords never reach the figure or the server.
        val figure = living ?: return
        val e = event ?: return
        val pkg = e.packageName?.toString().orEmpty()
        if (pkg.isBlank() || pkg == packageName) return
        val now = System.currentTimeMillis()
        val label = appLabel(pkg)
        when (e.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                if (e.source?.isPassword == true) return
                val changed = e.addedCount + e.removedCount
                figure.onUserTyping(if (changed > 0) changed else 1)
                figure.onInteraction(
                    InteractionEvent(
                        type = "typing", tsMs = now,
                        appPackage = pkg, appLabel = label,
                        count = if (changed > 0) changed else 1
                    )
                )
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED,
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> {
                if (e.source?.isPassword == true) return
                figure.onUserActivity()
                figure.onInteraction(
                    InteractionEvent(
                        type = "click", tsMs = now,
                        appPackage = pkg, appLabel = label,
                        element = eventElement(e)
                    )
                )
                figure.onInterestingEvent()
            }
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
                if (e.source?.isPassword == true) return
                figure.onInteraction(
                    InteractionEvent(
                        type = "focus", tsMs = now,
                        appPackage = pkg, appLabel = label,
                        element = eventElement(e)
                    )
                )
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                val deltaY = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    e.scrollDeltaY
                } else {
                    0
                }
                figure.onInteraction(
                    InteractionEvent(
                        type = "scroll", tsMs = now,
                        appPackage = pkg, appLabel = label,
                        element = eventElement(e),
                        count = 1,
                        direction = when {
                            deltaY > 0 -> "down"
                            deltaY < 0 -> "up"
                            else -> null
                        },
                        deltaY = if (deltaY != 0) deltaY else null
                    )
                )
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                figure.onUserActivity()
                if (lastForegroundPackage.isNotBlank() &&
                    lastForegroundPackage != pkg
                ) {
                    figure.onInteraction(
                        InteractionEvent(
                            type = "app_change", tsMs = now,
                            appPackage = pkg, appLabel = label,
                            fromApp = lastForegroundLabel.ifBlank {
                                lastForegroundPackage
                            },
                            toApp = label
                        )
                    )
                }
                lastForegroundPackage = pkg
                lastForegroundLabel = label
                figure.onInteraction(
                    InteractionEvent(
                        type = "window", tsMs = now,
                        appPackage = pkg, appLabel = label,
                        windowType = e.className?.toString()
                            ?.substringAfterLast('.')?.take(40),
                        elementCount = countNodesCapped(rootInActiveWindow, 300)
                    )
                )
                figure.onInterestingEvent()
            }
            // selected/content-change have no exact server type: dropped.
            else -> Unit
        }
    }

    /** App label for a package, falling back to the package name. */
    private fun appLabel(packageName: String): String = try {
        val pm = packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0))
            .toString().ifBlank { packageName }
    } catch (ex: Exception) {
        packageName
    }

    /**
     * Element for an interaction event: bounds + flags, label from
     * contentDescription/hint ONLY (never element text; editable
     * fields contribute their hint, password fields nothing).
     */
    private fun eventElement(event: AccessibilityEvent): InteractionElement? {
        val source = event.source ?: return null
        if (source.isPassword) return null
        val rect = Rect()
        source.getBoundsInScreen(rect)
        return InteractionElement(
            label = safeNodeLabel(source),
            x = rect.left,
            y = rect.top,
            w = rect.width().coerceAtLeast(0),
            h = rect.height().coerceAtLeast(0),
            clickable = source.isClickable,
            editable = source.isEditable,
            isPassword = false
        )
    }

    /** contentDescription, else hint — never the element's text. */
    private fun safeNodeLabel(node: AccessibilityNodeInfo): String {
        if (node.isPassword) return ""
        val label = node.contentDescription?.toString()?.trim().orEmpty()
            .ifBlank {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    node.hintText?.toString()?.trim().orEmpty()
                } else {
                    ""
                }
            }
        return label.replace(Regex("\\s+"), " ").take(80)
    }

    private fun countNodesCapped(
        node: AccessibilityNodeInfo?,
        cap: Int
    ): Int? {
        if (node == null) return null
        var count = 0
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(node)
        while (stack.isNotEmpty() && count < cap) {
            val current = stack.removeLast()
            count++
            for (i in 0 until current.childCount) {
                current.getChild(i)?.let { stack.addLast(it) }
            }
        }
        return count
    }

    /**
     * Full accessibility-tree scan for POST /v1/scan: labels
     * (contentDescription/hint only, never element text), pixel
     * bounds, role/view_id/flags/depth, capped at 300 elements with
     * truncated set when more were present. Oxa's own window is
     * never scanned (null).
     */
    fun scanElements(): ScanSnapshot? {
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels.coerceAtLeast(1)
        val height = metrics.heightPixels.coerceAtLeast(1)
        val root = rootInActiveWindow ?: return null
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg.isBlank() || pkg == packageName) return null
        val out = mutableListOf<ElementSummary>()
        var truncated = false
        fun collect(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 40) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val visible = node.isVisibleToUser &&
                rect.width() > 0 && rect.height() > 0 &&
                rect.bottom > 0 && rect.top < height &&
                rect.right > 0 && rect.left < width
            if (visible) {
                val label = safeNodeLabel(node)
                val interesting = label.isNotBlank() || node.isClickable ||
                    node.isEditable || node.isScrollable
                if (interesting) {
                    if (out.size >= 300) {
                        truncated = true
                        return
                    }
                    out += ElementSummary(
                        label = label,
                        x = rect.left.coerceIn(0, width),
                        y = rect.top.coerceIn(0, height),
                        w = rect.width(),
                        h = rect.height(),
                        clickable = node.isClickable,
                        editable = node.isEditable,
                        scrollable = node.isScrollable,
                        password = node.isPassword,
                        role = node.className?.toString().orEmpty().take(60),
                        viewId = node.viewIdResourceName.orEmpty().take(80),
                        enabled = node.isEnabled,
                        visible = node.isVisibleToUser,
                        depth = depth
                    )
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                collect(child, depth + 1)
            }
        }
        collect(root, 0)
        return ScanSnapshot(
            foregroundApp = appLabel(pkg),
            appPackage = pkg,
            elements = out,
            truncated = truncated
        )
    }

    /**
     * Rare screenshot fallback (API 30+ takeScreenshot). Downscaled to
     * at most 720px on the long side, JPEG-compressed, base64. Returns
     * null gracefully on old Android, secure windows, or Oxa's own
     * screen (settings may show codes).
     */
    suspend fun captureScreenshotJpeg(): ScreenshotCapture? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val rootPkg = rootInActiveWindow?.packageName?.toString().orEmpty()
        if (rootPkg == packageName) return null
        val result = suspendCancellableCoroutine<ScreenshotResult?> { continuation ->
            val executor = Executor { runnable ->
                Handler(Looper.getMainLooper()).post(runnable)
            }
            try {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    executor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            if (continuation.isActive) continuation.resume(screenshot)
                        }

                        override fun onFailure(errorCode: Int) {
                            if (continuation.isActive) continuation.resume(null)
                        }
                    }
                )
            } catch (e: Exception) {
                if (continuation.isActive) continuation.resume(null)
            }
        } ?: return null
        return try {
            val hardware = Bitmap.wrapHardwareBuffer(
                result.hardwareBuffer, result.colorSpace
            ) ?: return null
            val software = hardware.copy(Bitmap.Config.ARGB_8888, false)
            hardware.recycle()
            result.hardwareBuffer.close()
            if (software == null) return null
            val longest = max(software.width, software.height)
            val scaled = if (longest > 720) {
                val scale = 720f / longest
                Bitmap.createScaledBitmap(
                    software,
                    (software.width * scale).toInt().coerceAtLeast(1),
                    (software.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else {
                software
            }
            val bytes = ByteArrayOutputStream().use { stream ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 55, stream)
                stream.toByteArray()
            }
            val capture = ScreenshotCapture(
                jpegBase64 = Base64.encodeToString(bytes, Base64.NO_WRAP),
                width = scaled.width,
                height = scaled.height
            )
            if (scaled !== software) scaled.recycle()
            software.recycle()
            capture
        } catch (e: Exception) {
            try { result.hardwareBuffer.close() } catch (ignored: Exception) {}
            null
        }
    }

    /** One tap at exact pixels. Caller must have passed TapSafety. */
    suspend fun tapPixels(x: Float, y: Float): Boolean {
        val metrics = resources.displayMetrics
        val safeX = x.coerceIn(0f, metrics.widthPixels.toFloat())
        val safeY = y.coerceIn(0f, metrics.heightPixels.toFloat())
        return gesture(listOf(safeX to safeY), durationMs = 90)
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
