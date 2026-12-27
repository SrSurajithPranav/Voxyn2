package com.voxyn.perception

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.voxyn.memory.MemoryRepository
import com.voxyn.utils.VoxynLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

class VoxynAccessibilityService : AccessibilityService() {

    companion object {
        var instance: VoxynAccessibilityService? = null
            private set
    }

    private val contextEngine: ContextEngine by inject()
    private val memory: MemoryRepository by inject()
    private val scope = CoroutineScope(Dispatchers.Default)

    override fun onServiceConnected() {
        instance = this
        serviceInfo = AccessibilityServiceInfo().apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            flags = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            notificationTimeout = 100
        }
        VoxynLogger.i("VoxynAccessibilityService connected & instance bound", "A11Y")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString() ?: return
            if (pkg != packageName) {
                contextEngine.updateCurrentApp(pkg)
            }
        }
    }

    override fun onInterrupt() {
        VoxynLogger.w("Accessibility Service interrupted", "A11Y")
    }

    override fun onDestroy() {
        if (instance == this) instance = null
        super.onDestroy()
    }

    // ─── Actions ──────────────────────────────────────────────────────

    fun performGoBack(): Boolean {
        VoxynLogger.i("A11Y: Performing GO_BACK", "A11Y")
        return performGlobalAction(GLOBAL_ACTION_BACK)
    }

    fun performGoHome(): Boolean {
        VoxynLogger.i("A11Y: Performing GO_HOME", "A11Y")
        return performGlobalAction(GLOBAL_ACTION_HOME)
    }

    fun performReadNotifications(): Boolean {
        VoxynLogger.i("A11Y: Opening Notifications shade", "A11Y")
        return performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    }

    fun performScrollDown(): Boolean {
        VoxynLogger.i("A11Y: Performing SCROLL_DOWN", "A11Y")
        val root = rootInActiveWindow ?: return false
        val scrollable = findScrollableNode(root)
        val success = scrollable?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            ?: root.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        return success
    }

    fun performScrollUp(): Boolean {
        VoxynLogger.i("A11Y: Performing SCROLL_UP", "A11Y")
        val root = rootInActiveWindow ?: return false
        val scrollable = findScrollableNode(root)
        val success = scrollable?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            ?: root.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        return success
    }

    fun performSendCurrentMessage(): Boolean {
        VoxynLogger.i("A11Y: Performing SEND_CURRENT_MESSAGE", "A11Y")
        val sendNode = findNodeWithRetry(listOf("send", "submit", "post")) ?: return false
        return clickNodeWithFallback(sendNode)
    }

    fun performLikeCurrent(): Boolean {
        VoxynLogger.i("A11Y: Performing LIKE_CURRENT", "A11Y")
        val likeNode = findNodeWithRetry(listOf("like", "thumbs up", "favorite", "upvote")) ?: return false
        return clickNodeWithFallback(likeNode)
    }

    /** Returns the visible screen text (first 200 chars, secrets redacted) or null when unavailable. */
    fun currentScreenText(): String? {
        val root = rootInActiveWindow ?: return null
        if (com.voxyn.security.SensitiveScreenGuard.isBlockedAutomationPackage(root.packageName?.toString())) {
            return null
        }
        val text = extractAllText(root).joinToString("\n").trim()
        return text.takeIf { it.isNotEmpty() }
            ?.let { com.voxyn.security.SensitiveScreenGuard.redactSensitiveText(it) }
            ?.take(200)
    }

    fun performRememberThis(): String {
        VoxynLogger.i("A11Y: Performing REMEMBER_THIS (scraping screen text)", "A11Y")
        val root = rootInActiveWindow
        if (root != null && com.voxyn.security.SensitiveScreenGuard.isBlockedAutomationPackage(root.packageName?.toString())) {
            VoxynLogger.w("A11Y: Blocked REMEMBER_THIS inside sensitive app", "A11Y")
            return "Skipped sensitive app screen"
        }
        val rawContent = if (root != null) extractAllText(root).joinToString("\n") else "No screen text captured"
        val textContent = com.voxyn.security.SensitiveScreenGuard.redactSensitiveText(rawContent)

        scope.launch {
            if (textContent.isNotBlank() && textContent != "No screen text captured") {
                memory.saveNote("Screen note: $textContent")
            }
            memory.recordOutcome("REMEMBER_THIS", true)
        }

        VoxynLogger.i("Remembered screen clip (${textContent.length} chars)", "A11Y")
        return textContent.take(200)
    }

    fun performOpenRecents(): Boolean {
        VoxynLogger.i("A11Y: Performing RECENTS", "A11Y")
        return performGlobalAction(GLOBAL_ACTION_RECENTS)
    }

    fun performQuickSettings(): Boolean {
        VoxynLogger.i("A11Y: Performing QUICK_SETTINGS", "A11Y")
        return performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
    }

    fun performLockScreen(): Boolean {
        VoxynLogger.i("A11Y: Performing LOCK_SCREEN", "A11Y")
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        } else {
            false
        }
    }

    fun performTakeScreenshot(): Boolean {
        VoxynLogger.i("A11Y: Performing TAKE_SCREENSHOT", "A11Y")
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
        } else {
            false
        }
    }

    fun performSplitScreen(): Boolean {
        VoxynLogger.i("A11Y: Performing SPLIT_SCREEN", "A11Y")
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
            performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
        } else {
            false
        }
    }

    fun performClickByText(query: String): Boolean {
        VoxynLogger.i("A11Y: Performing CLICK_BY_TEXT '$query'", "A11Y")
        val node = findNodeWithRetry(listOf(query.lowercase())) ?: return false
        return clickNodeWithFallback(node)
    }

    // ─── Helpers ──────────────────────────────────────────────────────

    private fun clickNodeWithFallback(node: AccessibilityNodeInfo): Boolean {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) {
            target = target.parent
        }
        val clicked = target?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            ?: node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (clicked) return true

        // Fallback: dispatch a tap gesture at the center of the node bounds.
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.N) return false
        val bounds = android.graphics.Rect()
        (target ?: node).getBoundsInScreen(bounds)
        if (bounds.isEmpty) return false
        val x = bounds.centerX().toFloat()
        val y = bounds.centerY().toFloat()
        val path = android.graphics.Path().apply { moveTo(x, y) }
        val stroke = android.accessibilityservice.GestureDescription.StrokeDescription(path, 0L, 50L)
        val gesture = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(stroke)
            .build()
        VoxynLogger.i("A11Y: ACTION_CLICK failed, falling back to gesture tap ($x, $y)", "A11Y")
        return dispatchGesture(gesture, null, null)
    }

    private fun findNodeWithRetry(
        terms: List<String>,
        delaysMs: LongArray = longArrayOf(0L, 50L, 100L, 200L, 300L, 500L)
    ): AccessibilityNodeInfo? {
        for (delay in delaysMs) {
            if (delay > 0L) {
                try { Thread.sleep(delay) } catch (_: InterruptedException) { return null }
            }
            val root = rootInActiveWindow ?: continue
            val match = findNodeByTextOrId(root, terms)
            if (match != null) return match
        }
        return null
    }

    private fun findScrollableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isScrollable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findScrollableNode(child)
            if (found != null) return found
        }
        return null
    }

    private fun findNodeByTextOrId(node: AccessibilityNodeInfo, terms: List<String>): AccessibilityNodeInfo? {
        // Ignore VOXYN's own overlay window nodes when scanning target apps.
        if (node.packageName?.toString() == packageName) return null

        val text = node.text?.toString()?.lowercase() ?: ""
        val desc = node.contentDescription?.toString()?.lowercase() ?: ""
        val viewId = node.viewIdResourceName?.lowercase() ?: ""

        for (term in terms) {
            if (text.contains(term) || desc.contains(term) || viewId.contains(term)) {
                return node
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findNodeByTextOrId(child, terms)
            if (found != null) return found
        }
        return null
    }

    private fun extractAllText(node: AccessibilityNodeInfo): List<String> {
        if (node.packageName?.toString() == packageName) return emptyList()

        val list = mutableListOf<String>()
        val text = node.text?.toString()?.trim()
        if (!text.isNullOrEmpty()) list.add(text)
        val desc = node.contentDescription?.toString()?.trim()
        if (!desc.isNullOrEmpty() && desc != text) list.add(desc)

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            list.addAll(extractAllText(child))
        }
        return list
    }

    fun performInputText(text: String): Boolean {
        VoxynLogger.i("A11Y: Performing INPUT_TEXT '$text'", "A11Y")
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findFirstEditText(root)
            ?: return false
        val args = android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findFirstEditText(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable || node.className?.contains("EditText", ignoreCase = true) == true) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findFirstEditText(child)
            if (found != null) return found
        }
        return null
    }

    /**
     * Captures a compact, secret-redacted summary of interactive and readable UI
     * nodes on the active screen for the autonomous Pilot agent.
     *
     * Returns Pair(packageName, snapshotText). Returns Pair(pkg, "") if blocked
     * inside a sensitive banking/UPI/password app.
     */
    fun captureScreenSnapshot(maxNodes: Int = 60): Pair<String?, String> {
        val root = rootInActiveWindow ?: return Pair(null, "")
        val pkg = root.packageName?.toString()
        if (com.voxyn.security.SensitiveScreenGuard.isBlockedAutomationPackage(pkg)) {
            VoxynLogger.w("A11Y: Refused Pilot snapshot inside sensitive app: $pkg", "A11Y")
            return Pair(pkg, "")
        }

        val lines = mutableListOf<String>()
        lines.add("App: ${pkg ?: "unknown"}")
        collectSnapshotNodes(root, lines, maxNodes)
        val raw = lines.joinToString("\n")
        return Pair(pkg, com.voxyn.security.SensitiveScreenGuard.redactSensitiveText(raw))
    }

    private fun collectSnapshotNodes(
        node: AccessibilityNodeInfo,
        out: MutableList<String>,
        maxNodes: Int
    ) {
        if (out.size >= maxNodes + 1) return
        if (node.packageName?.toString() == packageName) return

        val text = node.text?.toString()?.trim()?.replace("\n", " ")?.take(80).orEmpty()
        val desc = node.contentDescription?.toString()?.trim()?.replace("\n", " ")?.take(80).orEmpty()
        val label = text.ifEmpty { desc }
        val isInteractive = node.isClickable || node.isEditable || node.isScrollable

        if (label.isNotEmpty() || isInteractive) {
            val tags = buildList {
                if (node.isEditable) add("editable")
                if (node.isClickable) add("clickable")
                if (node.isScrollable) add("scrollable")
            }.joinToString(",")
            val tagPart = if (tags.isNotEmpty()) "($tags) " else ""
            if (label.isNotEmpty()) {
                out.add("[${out.size}] $tagPart\"$label\"")
            } else if (node.isEditable) {
                out.add("[${out.size}] ($tags) <input>")
            }
        }

        for (i in 0 until node.childCount) {
            if (out.size >= maxNodes + 1) return
            val child = node.getChild(i) ?: continue
            collectSnapshotNodes(child, out, maxNodes)
        }
    }

    /**
     * Captures a scaled-down JPEG screenshot of the current display on Android 11+ (API 30+),
     * refusing capture inside blocked banking/UPI/password apps.
     */
    suspend fun captureScreenJpegBytes(maxDimensionPx: Int = 960): ByteArray? {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return null
        val pkg = rootInActiveWindow?.packageName?.toString()
        if (com.voxyn.security.SensitiveScreenGuard.isBlockedAutomationPackage(pkg)) {
            VoxynLogger.w("A11Y: Refused screenshot inside sensitive app: $pkg", "A11Y")
            return null
        }
        return kotlinx.coroutines.withTimeoutOrNull(4_000L) {
            kotlinx.coroutines.suspendCancellableCoroutine<ByteArray?> { cont ->
                runCatching {
                    takeScreenshot(
                        android.view.Display.DEFAULT_DISPLAY,
                        mainExecutor,
                        object : TakeScreenshotCallback {
                            override fun onSuccess(screenshot: ScreenshotResult) {
                                val bytes = encodeScreenshotToJpeg(screenshot, maxDimensionPx)
                                if (cont.isActive) {
                                    cont.resumeWith(Result.success(bytes))
                                }
                            }

                            override fun onFailure(errorCode: Int) {
                                VoxynLogger.w("A11Y takeScreenshot failed errorCode=$errorCode", "A11Y")
                                if (cont.isActive) {
                                    cont.resumeWith(Result.success(null))
                                }
                            }
                        }
                    )
                }.onFailure {
                    if (cont.isActive) {
                        cont.resumeWith(Result.success(null))
                    }
                }
            }
        }
    }

    private fun encodeScreenshotToJpeg(
        screenshot: ScreenshotResult,
        maxDimensionPx: Int
    ): ByteArray? {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return null
        return runCatching {
            screenshot.hardwareBuffer.use { hb ->
                val hwBitmap = android.graphics.Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                    ?: return null
                val soft = hwBitmap.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                hwBitmap.recycle()
                if (soft == null) return null
                val w = soft.width
                val h = soft.height
                val scale = minOf(1f, maxDimensionPx.toFloat() / maxOf(w, h).coerceAtLeast(1))
                val outBitmap = if (scale < 0.99f) {
                    android.graphics.Bitmap.createScaledBitmap(
                        soft,
                        (w * scale).toInt().coerceAtLeast(1),
                        (h * scale).toInt().coerceAtLeast(1),
                        true
                    ).also { soft.recycle() }
                } else {
                    soft
                }
                java.io.ByteArrayOutputStream().use { baos ->
                    outBitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 78, baos)
                    outBitmap.recycle()
                    baos.toByteArray()
                }
            }
        }.getOrNull()
    }
}
