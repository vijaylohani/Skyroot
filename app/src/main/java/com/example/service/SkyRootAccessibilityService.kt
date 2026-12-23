package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.MainActivity
import com.example.model.UiNode
import com.example.model.UiTreeSnapshot
import com.example.root.PersistentRootShell
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.system.measureTimeMillis

private const val TAG = "SkyRootA11y"

class SkyRootAccessibilityService : AccessibilityService() {

    private var volumeDownStartMs: Long = 0L
    private var lastVolumeDownTapMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        _instance = this
        _isConnected.value = true
        Log.i(TAG, "SkyRoot Fast UI Bridge connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString()?.takeIf { it.isNotBlank() }
        if (pkg != null && "inputmethod" !in pkg.lowercase() && pkg != packageName) {
            lastKnownPackage = pkg
        }
        val type = event.eventType
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            type == AccessibilityEvent.TYPE_VIEW_SCROLLED
        ) {
            val now = SystemClock.uptimeMillis()
            if (now - lastUiEventEmitMs >= 50L) {
                lastUiEventEmitMs = now
                lastUiChangeUptimeMs = now
                _uiChangedEvents.tryEmit(now)
            }
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "Accessibility service interrupted")
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return super.onKeyEvent(event)
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    val now = SystemClock.uptimeMillis()
                    if (event.repeatCount == 0) {
                        // Freefall Esc-Twice Kill Switch: double-press Volume Down within 850ms stops agent
                        if (volumeDoublePressStopEnabled &&
                            HudOverlayBus.state.value.agentActive &&
                            now - lastVolumeDownTapMs <= 850L
                        ) {
                            lastVolumeDownTapMs = 0L
                            volumeDownStartMs = 0L
                            HudOverlayBus.sendCommand(HudCommand.STOP_AGENT)
                            return true
                        }
                        lastVolumeDownTapMs = now
                        volumeDownStartMs = now
                    } else if (
                        volumeVoiceTriggerEnabled &&
                        volumeDownStartMs > 0L &&
                        now - volumeDownStartMs >= 650L
                    ) {
                        volumeDownStartMs = 0L
                        _hardwareVoiceTriggers.tryEmit(Unit)
                        val launch = Intent(this, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            putExtra(EXTRA_VOICE_TRIGGER, true)
                        }
                        startActivity(launch)
                        return true
                    }
                }
                KeyEvent.ACTION_UP -> {
                    volumeDownStartMs = 0L
                }
            }
        }
        return super.onKeyEvent(event)
    }

    override fun onDestroy() {
        if (_instance === this) _instance = null
        _isConnected.value = false
        super.onDestroy()
    }

    fun captureFastUiTree(screenWidth: Int, screenHeight: Int): UiTreeSnapshot? {
        val activeRoot = rootInActiveWindow
        val activePkg = activeRoot?.packageName?.toString()?.lowercase().orEmpty()
        val isImeRoot = "inputmethod" in activePkg || "gboard" in activePkg || "keyboard" in activePkg
        val root = if (activeRoot != null && !isImeRoot) {
            activeRoot
        } else {
            findTopApplicationWindowRoot() ?: activeRoot
        } ?: return null
        val nodes = mutableListOf<UiNode>()
        var pkg = root.packageName?.toString().orEmpty()
        var nextId = 1

        val elapsed = measureTimeMillis {
            fun traverse(node: AccessibilityNodeInfo?, depth: Int) {
                if (node == null || depth > 30 || nodes.size >= 130) return
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val visible = node.isVisibleToUser &&
                    rect.width() > 4 &&
                    rect.height() > 4 &&
                    rect.right > 0 &&
                    rect.bottom > 0 &&
                    rect.left < screenWidth &&
                    rect.top < screenHeight

                if (visible) {
                    val rawText = node.text?.toString().orEmpty()
                    val desc = node.contentDescription?.toString().orEmpty()
                    val resId = node.viewIdResourceName.orEmpty()
                    val cls = node.className?.toString().orEmpty()
                    val clickable = node.isClickable
                    val editable = node.isEditable
                    val scrollable = node.isScrollable
                    val isPass = node.isPassword
                    val text = if (isPass && rawText.isNotBlank()) "[REDACTED_PASSWORD]" else rawText

                    if (pkg.isEmpty() && !node.packageName.isNullOrBlank()) {
                        pkg = node.packageName.toString()
                    }

                    val include = clickable || editable || scrollable || text.isNotBlank() || desc.isNotBlank() || isPass
                    if (include) {
                        nodes.add(
                            UiNode(
                                id = nextId++,
                                text = text,
                                contentDesc = desc,
                                resourceId = resId,
                                className = cls,
                                left = rect.left.coerceIn(0, screenWidth),
                                top = rect.top.coerceIn(0, screenHeight),
                                right = rect.right.coerceIn(0, screenWidth),
                                bottom = rect.bottom.coerceIn(0, screenHeight),
                                centerX = rect.centerX().coerceIn(0, screenWidth),
                                centerY = rect.centerY().coerceIn(0, screenHeight),
                                clickable = clickable,
                                editable = editable,
                                scrollable = scrollable,
                                bounds = "[${rect.left},${rect.top}][${rect.right},${rect.bottom}]",
                                isPassword = isPass
                            )
                        )
                    }
                }

                for (i in 0 until node.childCount) {
                    val child = node.getChild(i)
                    if (child != null) {
                        traverse(child, depth + 1)
                    }
                }
            }
            traverse(root, 0)
        }

        return UiTreeSnapshot(
            packageName = pkg.ifEmpty { "unknown" },
            nodes = nodes,
            source = "Accessibility Memory",
            captureMs = elapsed,
            screenWidth = screenWidth,
            screenHeight = screenHeight
        )
    }

    /**
     * Freefall Background-Mode equivalent: clicks matching node via AccessibilityNodeInfo
     * without injecting a screen-touch pointer event.
     */
    fun clickNodeInBackground(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val q = query.trim().lowercase()
        if (q.isBlank()) return false
        val target = findMatchingNode(root, q) ?: return false
        var clickableNode: AccessibilityNodeInfo? = target
        while (clickableNode != null && !clickableNode.isClickable) {
            clickableNode = clickableNode.parent
        }
        return (clickableNode ?: target).performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    fun performScrollForwardInActiveWindow(): Boolean {
        val root = rootInActiveWindow ?: findTopApplicationWindowRoot() ?: return false
        val scrollable = findFirstScrollable(root) ?: return false
        return scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    }

    private fun findFirstScrollable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isScrollable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val found = findFirstScrollable(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun findMatchingNode(node: AccessibilityNodeInfo?, q: String): AccessibilityNodeInfo? {
        if (node == null) return null
        val text = node.text?.toString()?.lowercase().orEmpty()
        val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
        if (text == q || desc == q || text.contains(q) || desc.contains(q)) {
            if (node.isVisibleToUser) return node
        }
        for (i in 0 until node.childCount) {
            val found = findMatchingNode(node.getChild(i), q)
            if (found != null) return found
        }
        return null
    }

    suspend fun dispatchTapGesture(x: Int, y: Int): Boolean = suspendCancellableCoroutine { cont ->
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            },
            null
        )
        if (!dispatched && cont.isActive) {
            cont.resume(false)
        }
    }

    suspend fun dispatchSwipeGesture(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long = 280L
    ): Boolean = suspendCancellableCoroutine { cont ->
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(80L, 1200L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            },
            null
        )
        if (!dispatched && cont.isActive) {
            cont.resume(false)
        }
    }

    fun setTextOnFocusedNode(text: String): Boolean {
        val root = rootInActiveWindow ?: findTopApplicationWindowRoot() ?: return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditable(root) ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun pressEnterOnFocusedNode(): Boolean {
        val root = rootInActiveWindow ?: findTopApplicationWindowRoot() ?: return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditable(root) ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        } else {
            false
        }
    }

    private fun findTopApplicationWindowRoot(): AccessibilityNodeInfo? {
        val appWindows = runCatching { windows }.getOrNull()
            ?.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            ?.sortedByDescending { it.layer }
            .orEmpty()
        val externalFirst = appWindows.firstOrNull { win ->
            val r = win.root
            r != null && r.packageName?.toString() != packageName
        }?.root
        return externalFirst ?: appWindows.firstNotNullOfOrNull { it.root }
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val found = findFirstEditable(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    suspend fun take540pScreenshot(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { cont ->
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        try {
                            val hwBitmap = Bitmap.wrapHardwareBuffer(
                                screenshot.hardwareBuffer,
                                screenshot.colorSpace
                            )
                            screenshot.hardwareBuffer.close()
                            val soft = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                            hwBitmap?.recycle()
                            val scaled = soft?.let { PersistentRootShell.downscaleBitmapTo540p(it) }
                            if (cont.isActive) cont.resume(scaled)
                        } catch (e: Exception) {
                            Log.e(TAG, "Screenshot conversion failed", e)
                            if (cont.isActive) cont.resume(null)
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        Log.w(TAG, "takeScreenshot failed with errorCode=$errorCode")
                        if (cont.isActive) cont.resume(null)
                    }
                }
            )
        }
    }

    companion object {
        const val EXTRA_VOICE_TRIGGER = "skyroot_voice_trigger"

        @Volatile
        var volumeVoiceTriggerEnabled: Boolean = true

        @Volatile
        var volumeDoublePressStopEnabled: Boolean = true

        @Volatile
        var lastKnownPackage: String = ""

        @Volatile
        private var lastUiEventEmitMs: Long = 0L

        @Volatile
        var lastUiChangeUptimeMs: Long = 0L

        @Volatile
        private var _instance: SkyRootAccessibilityService? = null

        val instance: SkyRootAccessibilityService?
            get() = _instance

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _hardwareVoiceTriggers = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        val hardwareVoiceTriggers: SharedFlow<Unit> = _hardwareVoiceTriggers.asSharedFlow()

        private val _uiChangedEvents = MutableSharedFlow<Long>(extraBufferCapacity = 32)
        val uiChangedEvents: SharedFlow<Long> = _uiChangedEvents.asSharedFlow()

        suspend fun awaitUiChange(afterUptimeMs: Long = lastUiChangeUptimeMs, timeoutMs: Long = 350L): Boolean {
            if (_instance == null) return false
            if (lastUiChangeUptimeMs > afterUptimeMs) return true
            return withTimeoutOrNull(timeoutMs) {
                uiChangedEvents.first { it > afterUptimeMs }
                true
            } ?: false
        }
    }
}
