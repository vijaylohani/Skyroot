package com.example.agent

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.KeyEvent
import android.view.WindowManager
import androidx.core.net.toUri
import com.example.model.AgentAction
import com.example.model.AgentSettings
import com.example.model.ExecutionMode
import com.example.model.TargetBoxOverlay
import com.example.model.UiNode
import com.example.model.UiTreeSnapshot
import com.example.root.PersistentRootShell
import com.example.service.SkyRootAccessibilityService
import com.example.ui.UiXmlParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.system.measureTimeMillis

data class ExecutionOutcome(
    val success: Boolean,
    val summary: String,
    val executionMs: Long,
    val tapX: Int? = null,
    val tapY: Int? = null,
    val targetBox: TargetBoxOverlay? = null
)

class AgentExecutionEngine(private val context: Context) {

    fun getScreenDimensions(): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            return bounds.width().coerceAtLeast(720) to bounds.height().coerceAtLeast(1280)
        }
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        return metrics.widthPixels.coerceAtLeast(720) to metrics.heightPixels.coerceAtLeast(1280)
    }

    suspend fun captureUiTree(settings: AgentSettings): UiTreeSnapshot {
        val (w, h) = getScreenDimensions()

        // 1. Zero-lag in-memory Accessibility UI Tree
        SkyRootAccessibilityService.instance?.captureFastUiTree(w, h)?.let { snap ->
            if (snap.nodes.isNotEmpty() || !PersistentRootShell.isAlive) {
                return snap
            }
        }

        // 2. Fallback: persistent root `su` uiautomator dump (when rooted)
        if (settings.usePersistentSuShell && PersistentRootShell.isAlive) {
            var xml: String? = null
            val ms = measureTimeMillis {
                xml = PersistentRootShell.dumpUiXml()
            }
            val dumpXml = xml
            if (!dumpXml.isNullOrBlank()) {
                val (pkg, nodes) = UiXmlParser.parseHierarchyXml(dumpXml)
                return UiTreeSnapshot(
                    packageName = pkg.ifEmpty { "root_window" },
                    nodes = nodes,
                    source = "Root uiautomator",
                    captureMs = ms,
                    screenWidth = w,
                    screenHeight = h
                )
            }
        }

        val a11yPkg = SkyRootAccessibilityService.instance
        return UiTreeSnapshot(
            packageName = if (a11yPkg == null) "no_a11y_bridge" else "transitioning_window",
            nodes = emptyList(),
            source = if (a11yPkg == null) "No UI Bridge (enable Accessibility or use Dry-Run)" else "Window transitioning...",
            captureMs = 0L,
            screenWidth = w,
            screenHeight = h
        )
    }

    suspend fun capture540pFallback(settings: AgentSettings): Bitmap? {
        SkyRootAccessibilityService.instance?.take540pScreenshot()?.let { return it }
        if (settings.usePersistentSuShell && PersistentRootShell.isAlive) {
            return PersistentRootShell.captureScreen540p()
        }
        return null
    }

    suspend fun executeAction(
        action: AgentAction,
        snapshot: UiTreeSnapshot,
        settings: AgentSettings,
        onTargetBox: (TargetBoxOverlay) -> Unit,
        onPointerMove: (Int, Int, String) -> Unit,
        onTapHighlight: (Int, Int, String) -> Unit,
        onSwipeHighlight: (Int, Int, Int, Int, String) -> Unit
    ): ExecutionOutcome {
        val (w, h) = getScreenDimensions()
        val useRoot = settings.usePersistentSuShell && PersistentRootShell.isAlive
        val a11y = SkyRootAccessibilityService.instance
        val mode = settings.executionMode

        // Resolve "find" query into concrete node + coordinates
        val matchedNode = action.targetQuery?.let { snapshot.findBestMatch(it) }
        val resolvedX = action.x ?: matchedNode?.centerX
        val resolvedY = action.y ?: matchedNode?.centerY

        val computedBox = when {
            matchedNode != null -> TargetBoxOverlay(
                left = matchedNode.left,
                top = matchedNode.top,
                right = matchedNode.right,
                bottom = matchedNode.bottom,
                label = "${action.action}: ${matchedNode.bestLabel()}",
                isDryRun = mode == ExecutionMode.DRY_RUN || mode == ExecutionMode.GUIDE
            )
            resolvedX != null && resolvedY != null -> TargetBoxOverlay(
                left = (resolvedX - 75).coerceAtLeast(0),
                top = (resolvedY - 42).coerceAtLeast(0),
                right = (resolvedX + 75).coerceAtMost(w),
                bottom = (resolvedY + 42).coerceAtMost(h),
                label = action.reason.ifBlank { "${action.action} ($resolvedX,$resolvedY)" },
                isDryRun = mode == ExecutionMode.DRY_RUN || mode == ExecutionMode.GUIDE
            )
            else -> null
        }

        if (computedBox != null) {
            onTargetBox(computedBox)
        }

        // Dry-Run & Guide Modes: preview target box, cursor, tap ring & swipe arrow without injecting real clicks
        if (mode == ExecutionMode.DRY_RUN || mode == ExecutionMode.GUIDE) {
            if (action.action == "swipe" || action.action == "scroll") {
                val (x1, y1, x2, y2) = resolveSwipeCoords(action, w, h)
                onSwipeHighlight(x1, y1, x2, y2, "SWIPE ($x1,$y1)->($x2,$y2)")
            } else if (resolvedX != null && resolvedY != null) {
                onPointerMove(resolvedX, resolvedY, "($resolvedX,$resolvedY)")
                delay(180)
                onTapHighlight(resolvedX, resolvedY, "TAP ($resolvedX,$resolvedY)")
            }
            delay(360)
            val prefix = if (mode == ExecutionMode.DRY_RUN) "[DRY-RUN]" else "[GUIDE]"
            return ExecutionOutcome(
                success = true,
                summary = "$prefix ${action.reason.ifBlank { action.action }}",
                executionMs = 12L,
                tapX = resolvedX,
                tapY = resolvedY,
                targetBox = computedBox
            )
        }

        var ok = false
        var summary = action.reason.ifBlank { action.action }
        var tapX: Int? = null
        var tapY: Int? = null

        val execMs = measureTimeMillis {
            when (action.action) {
                "find" -> {
                    val q = action.targetQuery.orEmpty()
                    if (mode == ExecutionMode.BACKGROUND && a11y != null) {
                        ok = a11y.clickNodeInBackground(q)
                        summary = if (ok) "Bg-click \"$q\"" else "Bg-click failed: \"$q\" not clickable"
                    } else if (resolvedX != null && resolvedY != null) {
                        tapX = resolvedX
                        tapY = resolvedY
                        onPointerMove(resolvedX, resolvedY, q.ifBlank { "($resolvedX,$resolvedY)" })
                        delay(160)
                        onTapHighlight(resolvedX, resolvedY, "TAP \"$q\"")
                        delay(90)
                        ok = dispatchTap(resolvedX, resolvedY, useRoot, a11y)
                        delay(140)
                        summary = if (ok) {
                            "Find & tap \"$q\" ($resolvedX,$resolvedY)"
                        } else {
                            "Tap failed ($resolvedX,$resolvedY): enable Accessibility or Root"
                        }
                    } else {
                        ok = false
                        summary = "Element \"$q\" not found in ${snapshot.nodes.size} UI nodes"
                    }
                }

                "find_or_scroll" -> {
                    val q = action.targetQuery.orEmpty()
                    var currentSnap = snapshot
                    var hit = currentSnap.findBestMatch(q)
                    var scrollAttempts = 0
                    while (hit == null && scrollAttempts < 4) {
                        scrollAttempts++
                        val marker = SkyRootAccessibilityService.lastUiChangeUptimeMs
                        val scrolled = if (a11y != null && a11y.performScrollForwardInActiveWindow()) {
                            true
                        } else {
                            dispatchSwipe(w / 2, (h * 0.74f).toInt(), w / 2, (h * 0.28f).toInt(), useRoot, a11y)
                        }
                        if (!scrolled) break
                        SkyRootAccessibilityService.awaitUiChange(afterUptimeMs = marker, timeoutMs = 280L)
                        delay(80)
                        currentSnap = captureUiTree(settings)
                        hit = currentSnap.findBestMatch(q)
                    }
                    if (hit != null) {
                        tapX = hit.centerX
                        tapY = hit.centerY
                        onTargetBox(
                            TargetBoxOverlay(
                                left = hit.left,
                                top = hit.top,
                                right = hit.right,
                                bottom = hit.bottom,
                                label = "find_or_scroll: ${hit.bestLabel()}",
                                isDryRun = false
                            )
                        )
                        onPointerMove(hit.centerX, hit.centerY, q)
                        delay(90)
                        onTapHighlight(hit.centerX, hit.centerY, "TAP \"$q\"")
                        ok = if (mode == ExecutionMode.BACKGROUND && a11y != null) {
                            a11y.clickNodeInBackground(q)
                        } else {
                            dispatchTap(hit.centerX, hit.centerY, useRoot, a11y)
                        }
                        summary = if (ok) {
                            "Found \"$q\" after $scrollAttempts scroll(s) & tapped (${hit.centerX},${hit.centerY})"
                        } else {
                            "Found \"$q\" but tap failed (${hit.centerX},${hit.centerY})"
                        }
                    } else {
                        ok = false
                        summary = "\"$q\" not found after $scrollAttempts local scroll(s)"
                    }
                }

                "tap" -> {
                    val x = (resolvedX ?: (w / 2)).coerceIn(0, w)
                    val y = (resolvedY ?: (h / 2)).coerceIn(0, h)
                    tapX = x
                    tapY = y
                    onPointerMove(x, y, "($x,$y)")
                    delay(160)
                    onTapHighlight(x, y, "TAP ($x,$y)")
                    delay(90)
                    ok = dispatchTap(x, y, useRoot, a11y)
                    delay(140)
                    summary = if (ok) {
                        "Tap ($x, $y)"
                    } else {
                        "Tap failed ($x,$y): enable Accessibility or Root"
                    }
                }

                "long_press" -> {
                    val x = (resolvedX ?: (w / 2)).coerceIn(0, w)
                    val y = (resolvedY ?: (h / 2)).coerceIn(0, h)
                    tapX = x
                    tapY = y
                    onPointerMove(x, y, "HOLD ($x,$y)")
                    delay(140)
                    onTapHighlight(x, y, "HOLD ($x,$y)")
                    ok = if (useRoot) {
                        PersistentRootShell.longPress(x, y).success
                    } else {
                        a11y?.dispatchSwipeGesture(x, y, x, y, 650L) == true
                    }
                    summary = if (ok) "Long press ($x, $y)" else "Long press failed: no Accessibility/Root"
                }

                "swipe", "scroll" -> {
                    val (x1, y1, x2, y2) = resolveSwipeCoords(action, w, h)
                    tapX = x1
                    tapY = y1
                    val swipeLabel = if (action.action == "scroll") {
                        "SCROLL ${action.text.orEmpty().uppercase()}"
                    } else {
                        "SWIPE ($x1,$y1)->($x2,$y2)"
                    }
                    onSwipeHighlight(x1, y1, x2, y2, swipeLabel)
                    delay(120)
                    ok = dispatchSwipe(x1, y1, x2, y2, useRoot, a11y)
                    delay(220)
                    summary = if (ok) {
                        if (action.action == "scroll") "Scroll ${action.text ?: "down"} ($x1,$y1)->($x2,$y2)"
                        else "Swipe ($x1,$y1)->($x2,$y2)"
                    } else {
                        "Swipe failed: no Accessibility/Root"
                    }
                }

                "type" -> {
                    val txt = action.text.orEmpty()
                    ok = if (a11y?.setTextOnFocusedNode(txt) == true) {
                        true
                    } else if (useRoot) {
                        PersistentRootShell.inputText(txt).success
                    } else {
                        false
                    }
                    summary = if (ok) "Type \"${txt.take(24)}\"" else "Type failed: focus input or enable A11y/Root"
                }

                "back" -> {
                    ok = if (useRoot) {
                        PersistentRootShell.keyEvent(KeyEvent.KEYCODE_BACK).success
                    } else {
                        a11y?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) == true
                    }
                    summary = if (ok) "Navigate Back" else "Back failed: no Accessibility/Root"
                }

                "home" -> {
                    ok = if (useRoot) {
                        PersistentRootShell.keyEvent(KeyEvent.KEYCODE_HOME).success
                    } else {
                        a11y?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) == true
                    }
                    summary = if (ok) "Go Home" else "Home failed: no Accessibility/Root"
                }

                "enter" -> {
                    val sendNode = findChatSendButton(snapshot, h)
                    val pkgLower = snapshot.packageName.lowercase()
                    val isBrowser = "chrome" in pkgLower || "browser" in pkgLower || "firefox" in pkgLower
                    if (sendNode != null && !isBrowser) {
                        tapX = sendNode.centerX
                        tapY = sendNode.centerY
                        onPointerMove(sendNode.centerX, sendNode.centerY, sendNode.bestLabel().ifBlank { "Send" })
                        delay(140)
                        onTapHighlight(sendNode.centerX, sendNode.centerY, "SEND")
                        delay(80)
                        ok = dispatchTap(sendNode.centerX, sendNode.centerY, useRoot, a11y)
                        delay(180)
                        summary = if (ok) "Tap Send (${sendNode.centerX}, ${sendNode.centerY})" else "Tap Send failed"
                    } else {
                        ok = if (useRoot) {
                            PersistentRootShell.keyEvent(KeyEvent.KEYCODE_ENTER).success
                        } else {
                            a11y?.pressEnterOnFocusedNode() == true
                        }
                        if (!ok && sendNode != null) {
                            tapX = sendNode.centerX
                            tapY = sendNode.centerY
                            onPointerMove(sendNode.centerX, sendNode.centerY, "Send")
                            delay(140)
                            onTapHighlight(sendNode.centerX, sendNode.centerY, "SEND")
                            ok = dispatchTap(sendNode.centerX, sendNode.centerY, useRoot, a11y)
                            summary = if (ok) "Tap Send fallback (${sendNode.centerX}, ${sendNode.centerY})" else "Enter/Send failed"
                        } else {
                            summary = if (ok) "Press Enter" else "Enter failed: no focused input or Send button"
                        }
                    }
                }

                "open_app" -> {
                    val query = action.appName.orEmpty()
                    val result = launchAppVisuallyOrIntent(
                        appNameOrPkg = query,
                        settings = settings,
                        useRoot = useRoot,
                        a11y = a11y,
                        w = w,
                        h = h,
                        onTargetBox = onTargetBox,
                        onPointerMove = onPointerMove,
                        onTapHighlight = onTapHighlight,
                        onSwipeHighlight = onSwipeHighlight
                    )
                    ok = result.first
                    summary = result.second
                }

                "wait" -> {
                    val ms = (action.x ?: 600).coerceIn(150, 3000).toLong()
                    delay(ms)
                    ok = true
                    summary = "Wait ${ms}ms"
                }

                "milestone_done" -> {
                    ok = true
                    summary = "Milestone ✓: ${action.reason.ifBlank { "Subtask completed" }}"
                }

                "done" -> {
                    ok = true
                    summary = action.reason.ifBlank { "Task completed" }
                }

                "noop" -> {
                    ok = true
                    summary = action.reason.ifBlank { "No action taken (not visible on screen)" }
                }

                "stuck" -> {
                    ok = false
                    summary = action.reason.ifBlank { "Stuck on ${snapshot.packageName}" }
                }

                else -> {
                    ok = false
                    summary = "Unsupported command: ${action.action}"
                }
            }
        }

        return ExecutionOutcome(
            success = ok,
            summary = summary,
            executionMs = execMs,
            tapX = tapX,
            tapY = tapY,
            targetBox = computedBox
        )
    }

    private fun resolveSwipeCoords(action: AgentAction, w: Int, h: Int): List<Int> {
        return if (action.action == "scroll") {
            val up = action.text?.lowercase() == "up"
            val x = w / 2
            val y1 = if (up) (h * 0.28f).toInt() else (h * 0.74f).toInt()
            val y2 = if (up) (h * 0.74f).toInt() else (h * 0.28f).toInt()
            listOf(x, y1, x, y2)
        } else {
            val x1 = (action.x ?: (w / 2)).coerceIn(24, w - 24)
            val y1 = (action.y ?: (h * 3 / 4)).coerceIn(48, h - 48)
            val x2 = (action.endX ?: (w / 2)).coerceIn(24, w - 24)
            val y2 = (action.endY ?: (h / 4)).coerceIn(48, h - 48)
            listOf(x1, y1, x2, y2)
        }
    }

    /**
     * Visual Home-screen & App-Drawer launching:
     * 1. Press Home visually and wait until launcher window is active
     * 2. Scan home screen icons for the app label (e.g. "Settings")
     * 3. Swipe up to open App Drawer and scroll up to 4 pages (covers A-Z e.g. Settings)
     * 4. Tap the icon visually with cursor pointer + tap ring
     * 5. Fall back to Root `su` / AccessibilityService launch (BAL-exempt) and VERIFY app opened.
     */
    private suspend fun launchAppVisuallyOrIntent(
        appNameOrPkg: String,
        settings: AgentSettings,
        useRoot: Boolean,
        a11y: SkyRootAccessibilityService?,
        w: Int,
        h: Int,
        onTargetBox: (TargetBoxOverlay) -> Unit,
        onPointerMove: (Int, Int, String) -> Unit,
        onTapHighlight: (Int, Int, String) -> Unit,
        onSwipeHighlight: (Int, Int, Int, Int, String) -> Unit
    ): Pair<Boolean, String> {
        val targetPkg = resolveLaunchablePackage(appNameOrPkg)
        val hasBackgroundLaunchPrivilege = useRoot || Settings.canDrawOverlays(context)

        // If the requested service isn't installed as a native APK (e.g. Flipkart, Amazon, Zomato),
        // skip scrolling 7 pages of App Drawer and open its live website in the browser directly.
        if (targetPkg == null && "setting" !in appNameOrPkg.lowercase()) {
            val webUrl = resolveWebFallbackUrl(appNameOrPkg)
            if (webUrl != null) {
                return launchWebFallbackInBrowser(appNameOrPkg, webUrl, settings, useRoot, a11y)
            }
        }

        // When neither Overlay nor Root is active, launch directly while SkyRoot is still foreground
        // so Android's Background Activity Launch (BAL) blocker does not drop the intent after pressing Home.
        if (!hasBackgroundLaunchPrivilege) {
            return launchAppViaIntentFallback(appNameOrPkg, targetPkg, settings, useRoot = false, a11y = a11y)
        }

        if (a11y != null && settings.executionMode != ExecutionMode.BACKGROUND) {
            val wentHome = if (useRoot) {
                PersistentRootShell.keyEvent(KeyEvent.KEYCODE_HOME).success
            } else {
                a11y.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            }
            if (wentHome) {
                val homeSnap = waitForWindowLeaveSelf(settings, timeoutMs = 1500L)
                val iconOnHome = findLauncherIconNode(homeSnap, appNameOrPkg)
                if (iconOnHome != null) {
                    val tapped = tapVisualNode(iconOnHome, "Home", useRoot, a11y, onTargetBox, onPointerMove, onTapHighlight)
                    if (tapped) {
                        val openedSnap = waitForOpenedApp(settings, appNameOrPkg, targetPkg, timeoutMs = 3200L)
                        if (openedSnap != null) {
                            return true to "Opened \"${iconOnHome.bestLabel()}\" (${openedSnap.packageName})"
                        }
                    }
                }

                // Swipe up to open Android App Drawer visually
                val sx = w / 2
                val sy1 = (h * 0.85f).toInt()
                val sy2 = (h * 0.22f).toInt()
                onSwipeHighlight(sx, sy1, sx, sy2, "Open App Drawer")
                delay(120)
                dispatchSwipe(sx, sy1, sx, sy2, useRoot, a11y)
                delay(750)

                var drawerSnap = captureUiTree(settings)
                var iconInDrawer = findLauncherIconNode(drawerSnap, appNameOrPkg)

                // Scroll alphabetical App Drawer up to 7 times (covers A-Z e.g. Settings & YouTube)
                var scrollIdx = 0
                while (iconInDrawer == null && scrollIdx < 7) {
                    scrollIdx++
                    val prevFirst = drawerSnap.nodes.take(6).map { it.bestLabel() }
                    val dy1 = (h * 0.74f).toInt()
                    val dy2 = (h * 0.24f).toInt()
                    onSwipeHighlight(sx, dy1, sx, dy2, "Find $appNameOrPkg")
                    delay(120)
                    dispatchSwipe(sx, dy1, sx, dy2, useRoot, a11y)
                    delay(650)
                    drawerSnap = captureUiTree(settings)
                    iconInDrawer = findLauncherIconNode(drawerSnap, appNameOrPkg)
                    val newFirst = drawerSnap.nodes.take(6).map { it.bestLabel() }
                    if (iconInDrawer == null && newFirst == prevFirst && prevFirst.isNotEmpty()) {
                        break
                    }
                }

                if (iconInDrawer != null) {
                    val tapped = tapVisualNode(iconInDrawer, "Drawer", useRoot, a11y, onTargetBox, onPointerMove, onTapHighlight)
                    if (tapped) {
                        val openedSnap = waitForOpenedApp(settings, appNameOrPkg, targetPkg, timeoutMs = 3200L)
                        if (openedSnap != null) {
                            return true to "Opened \"${iconInDrawer.bestLabel()}\" (${openedSnap.packageName})"
                        }
                    }
                }
            }
        }

        // Launch via Root `su` or AccessibilityService context (BAL-exempt when Overlay/Root is active) + verify
        return launchAppViaIntentFallback(appNameOrPkg, targetPkg, settings, useRoot, a11y)
    }

    private suspend fun waitForWindowLeaveSelf(settings: AgentSettings, timeoutMs: Long): UiTreeSnapshot {
        val start = System.currentTimeMillis()
        var snap = captureUiTree(settings)
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (snap.packageName != context.packageName &&
                snap.packageName != "transitioning_window" &&
                snap.nodes.isNotEmpty()
            ) {
                return snap
            }
            delay(220)
            snap = captureUiTree(settings)
        }
        return snap
    }

    private suspend fun waitForOpenedApp(
        settings: AgentSettings,
        appNameOrPkg: String,
        targetPkg: String?,
        timeoutMs: Long
    ): UiTreeSnapshot? {
        val start = System.currentTimeMillis()
        var chooserTapAttempted = false
        while (System.currentTimeMillis() - start < timeoutMs) {
            val snap = captureUiTree(settings)
            if (isTargetWindowActive(snap.packageName, appNameOrPkg, targetPkg)) {
                return snap
            }
            if (!chooserTapAttempted && isAppChooserPackage(snap.packageName)) {
                val choice = snap.findBestMatch(appNameOrPkg)
                    ?: snap.nodes.firstOrNull { it.clickable && it.text.isNotBlank() }
                if (choice != null) {
                    chooserTapAttempted = true
                    val useRoot = settings.usePersistentSuShell && PersistentRootShell.isAlive
                    dispatchTap(choice.centerX, choice.centerY, useRoot, SkyRootAccessibilityService.instance)
                    delay(450)
                    continue
                }
            }
            delay(250)
        }
        return null
    }

    private fun isAppChooserPackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        return "doubleinstance" in p || "dualapp" in p || "appclone" in p || "resolver" in p || "chooser" in p
    }

    private fun isTargetWindowActive(pkg: String, appNameOrPkg: String, targetPkg: String?): Boolean {
        val p = pkg.trim().lowercase()
        if (p.isBlank() ||
            p == "unknown" ||
            p == "transitioning_window" ||
            p == "no_a11y_bridge" ||
            p == "com.android.systemui" ||
            p == context.packageName.lowercase()
        ) {
            return false
        }
        if (isLauncherPackage(p)) return false
        val q = appNameOrPkg.trim().lowercase()
        if ("setting" in q) return "setting" in p
        if ("youtube" in q) return "youtube" in p
        if ("gemini" in q) return "bard" in p || "googlequicksearchbox" in p
        if ("google" in q) return "googlequicksearchbox" in p
        if ("chatgpt" in q) return "openai" in p || "chatgpt" in p
        if (targetPkg != null) return p == targetPkg.lowercase()
        return true
    }

    private fun isLauncherPackage(pkgLower: String): Boolean =
        "launcher" in pkgLower || "nexuslauncher" in pkgLower || "trebuchet" in pkgLower || "home" in pkgLower

    private suspend fun tapVisualNode(
        node: UiNode,
        origin: String,
        useRoot: Boolean,
        a11y: SkyRootAccessibilityService?,
        onTargetBox: (TargetBoxOverlay) -> Unit,
        onPointerMove: (Int, Int, String) -> Unit,
        onTapHighlight: (Int, Int, String) -> Unit
    ): Boolean {
        onTargetBox(
            TargetBoxOverlay(
                left = node.left,
                top = node.top,
                right = node.right,
                bottom = node.bottom,
                label = "$origin: ${node.bestLabel()}",
                isDryRun = false
            )
        )
        onPointerMove(node.centerX, node.centerY, node.bestLabel())
        delay(180)
        onTapHighlight(node.centerX, node.centerY, "TAP ${node.bestLabel()}")
        delay(90)
        return dispatchTap(node.centerX, node.centerY, useRoot, a11y)
    }

    private fun findLauncherIconNode(snapshot: UiTreeSnapshot, appName: String): UiNode? {
        if (snapshot.packageName == context.packageName) return null
        val q = appName.trim().lowercase()
        val queries = buildList {
            add(q)
            if ("setting" in q) add("settings")
            if ("calc" in q) add("calculator")
            if ("chrome" in q || "browser" in q) add("chrome")
            if ("message" in q) add("messages")
            if ("phone" in q || "dial" in q) add("phone")
        }
        val candidates = snapshot.nodes.filter { node ->
            val lbl = node.bestLabel().lowercase()
            "quick setting" !in lbl && "search" !in lbl
        }
        for (candidate in queries) {
            val match = candidates.firstOrNull {
                val txt = it.text.trim().lowercase()
                val desc = it.contentDesc.trim().lowercase()
                txt == candidate || desc == candidate
            } ?: candidates.firstOrNull {
                val lbl = it.bestLabel().lowercase()
                lbl.contains(candidate)
            }
            if (match != null) return match
        }
        return null
    }

    private suspend fun dispatchTap(
        x: Int,
        y: Int,
        useRoot: Boolean,
        a11y: SkyRootAccessibilityService?
    ): Boolean {
        if (useRoot && PersistentRootShell.tap(x, y).success) return true
        return a11y?.dispatchTapGesture(x, y) == true
    }

    private suspend fun dispatchSwipe(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        useRoot: Boolean,
        a11y: SkyRootAccessibilityService?
    ): Boolean {
        if (useRoot && PersistentRootShell.swipe(x1, y1, x2, y2).success) return true
        return a11y?.dispatchSwipeGesture(x1, y1, x2, y2) == true
    }

    private suspend fun launchAppViaIntentFallback(
        appNameOrPkg: String,
        resolvedPkg: String?,
        settings: AgentSettings,
        useRoot: Boolean,
        a11y: SkyRootAccessibilityService?
    ): Pair<Boolean, String> {
        val q = appNameOrPkg.trim().lowercase()

        if (useRoot) {
            if ("setting" in q) {
                val rootSettings = PersistentRootShell.execute("am start -a android.settings.SETTINGS")
                if (rootSettings.success) {
                    delay(750)
                    return true to "Opened Settings via root shell"
                }
            } else if (resolvedPkg != null && PersistentRootShell.launchPackage(resolvedPkg).success) {
                delay(750)
                return true to "Launched $resolvedPkg via root su"
            }
        }

        val specialIntent: Intent? = when {
            "setting" in q -> Intent(Settings.ACTION_SETTINGS)
            "wifi" in q || "wi-fi" in q -> Intent(Settings.ACTION_WIFI_SETTINGS)
            "bluetooth" in q -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            "battery" in q -> Intent(Intent.ACTION_POWER_USAGE_SUMMARY)
            "display" in q -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
            else -> null
        }

        val intentToStart: Intent? = when {
            specialIntent != null -> specialIntent
            resolvedPkg != null -> context.packageManager.getLaunchIntentForPackage(resolvedPkg)
            else -> null
        }

        if (intentToStart == null) {
            val webUrl = resolveWebFallbackUrl(appNameOrPkg)
            if (webUrl != null) {
                return launchWebFallbackInBrowser(appNameOrPkg, webUrl, settings, useRoot, a11y)
            }
            return false to "App \"$appNameOrPkg\" not found on device"
        }

        intentToStart.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        // Use active AccessibilityService context when available because it holds BAL exemption
        val launcherCtx: Context = a11y ?: context
        val started = withContext(Dispatchers.Main.immediate) {
            runCatching {
                launcherCtx.startActivity(intentToStart)
                true
            }.getOrDefault(false)
        }
        if (!started) {
            return false to "Android declined launching \"$appNameOrPkg\""
        }

        if (a11y != null) {
            val openedSnap = waitForOpenedApp(settings, appNameOrPkg, resolvedPkg, timeoutMs = 3500L)
            if (openedSnap != null) {
                return true to "Opened \"$appNameOrPkg\" (${openedSnap.packageName})"
            }
            val currentSnap = captureUiTree(settings)
            if (currentSnap.packageName == "transitioning_window") {
                return true to "Launched \"$appNameOrPkg\" (loading splash screen)"
            }
            if (isAppChooserPackage(currentSnap.packageName)) {
                return false to "Select which \"$appNameOrPkg\" account to open on the Dual Apps popup"
            }
            return false to "Could not open \"$appNameOrPkg\" (still on ${currentSnap.packageName}; enable Overlay or try again)"
        }

        return true to "Launched \"$appNameOrPkg\" via Android Intent"
    }

    private fun resolveLaunchablePackage(appNameOrPkg: String): String? {
        val query = appNameOrPkg.trim().lowercase()
        if (query.isBlank()) return null
        val pm = context.packageManager
        if (query.contains('.') && pm.getLaunchIntentForPackage(query) != null) {
            return query
        }
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
        val exact = apps.firstOrNull { it.loadLabel(pm).toString().lowercase() == query }
        val partial = exact ?: apps.firstOrNull {
            it.loadLabel(pm).toString().lowercase().contains(query) ||
                it.activityInfo.packageName.lowercase().contains(query)
        }
        if (partial != null) return partial.activityInfo.packageName

        val aliases = when {
            "gemini" in query -> listOf("com.google.android.apps.bard", "com.google.android.googlequicksearchbox")
            "chatgpt" in query -> listOf("com.openai.chatgpt")
            "claude" in query -> listOf("com.anthropic.claude")
            "youtube" in query -> listOf("com.google.android.youtube")
            "whatsapp" in query -> listOf("com.whatsapp", "com.whatsapp.w4b")
            "spotify" in query -> listOf("com.spotify.music")
            "maps" in query -> listOf("com.google.android.apps.maps")
            "gmail" in query -> listOf("com.google.android.gm")
            "play store" in query || "playstore" in query -> listOf("com.android.vending")
            "instagram" in query -> listOf("com.instagram.android")
            "telegram" in query -> listOf("org.telegram.messenger")
            "calc" in query -> listOf("com.google.android.calculator", "com.android.calculator2")
            "chrome" in query || "browser" in query -> listOf("com.android.chrome", "org.mozilla.firefox", "com.android.browser")
            "camera" in query -> listOf("com.android.camera2", "com.google.android.GoogleCamera", "com.android.camera")
            "clock" in query || "alarm" in query -> listOf("com.google.android.deskclock", "com.android.deskclock")
            "message" in query -> listOf("com.google.android.apps.messaging", "com.android.messaging")
            "phone" in query || "dial" in query -> listOf("com.google.android.dialer", "com.android.dialer")
            else -> emptyList()
        }
        return aliases.firstOrNull { pm.getLaunchIntentForPackage(it) != null }
    }

    suspend fun bringAppToForeground(activityClassName: String) {
        if (PersistentRootShell.isAlive) {
            val res = PersistentRootShell.execute("am start -n ${context.packageName}/$activityClassName")
            if (res.success) return
        }
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        } ?: return
        val launcherCtx: Context = SkyRootAccessibilityService.instance ?: context
        withContext(Dispatchers.Main.immediate) {
            runCatching { launcherCtx.startActivity(launch) }
        }
    }

    companion object {
        fun findChatSendButton(snapshot: UiTreeSnapshot, screenHeight: Int = snapshot.screenHeight): UiNode? {
            val explicitNames = listOf("send prompt", "send message", "send", "submit", "ask")
            val excludedWords = listOf("voice", "mic", "dictate", "record", "audio", "headphone", "attach", "camera", "gallery", "new chat")
            val explicit = snapshot.nodes.firstOrNull { node ->
                if (!node.clickable) return@firstOrNull false
                val lbl = node.bestLabel().lowercase()
                val res = node.resourceId.lowercase()
                if (excludedWords.any { it in lbl || it in res }) return@firstOrNull false
                explicitNames.any { kw -> lbl == kw || lbl.startsWith("$kw ") || res.endsWith(kw.replace(" ", "_")) || "send_button" in res }
            }
            if (explicit != null) return explicit

            // For unlabeled Compose Send arrow buttons (e.g. ChatGPT blue ↑ to the right/bottom of the input box):
            val editable = snapshot.nodes.lastOrNull { it.editable && it.centerY > (screenHeight * 0.24f).toInt() }
                ?: return null
            val rowBelowPx = (screenHeight * 0.12f).toInt().coerceAtLeast(160)
            val rowAbovePx = (screenHeight * 0.05f).toInt().coerceAtLeast(60)
            val minRightX = editable.left + ((editable.right - editable.left) * 0.45f).toInt()
            val rowCandidates = snapshot.nodes.filter { node ->
                node.clickable &&
                    !node.editable &&
                    node.centerY in (editable.top - rowAbovePx)..(editable.bottom + rowBelowPx) &&
                    node.centerX > minRightX
            }.filterNot { node ->
                val lbl = node.bestLabel().lowercase()
                val res = node.resourceId.lowercase()
                excludedWords.any { it in lbl || it in res }
            }
            return rowCandidates.maxByOrNull { it.centerX }
        }

        fun resolveWebFallbackUrl(appNameOrPkg: String): String? {
            val q = appNameOrPkg.trim().lowercase()
            if (q.isBlank()) return null
            if (Regex("""^[a-z0-9.-]+\.(com|in|org|net|io|ai|co)\b.*""").matches(q)) {
                return if (q.startsWith("http")) q else "https://$q"
            }
            return when {
                "flipkart" in q -> "https://www.flipkart.com"
                "amazon" in q -> "https://www.amazon.in"
                "myntra" in q -> "https://www.myntra.com"
                "meesho" in q -> "https://www.meesho.com"
                "ajio" in q -> "https://www.ajio.com"
                "nykaa" in q -> "https://www.nykaa.com"
                "zomato" in q -> "https://www.zomato.com"
                "swiggy" in q -> "https://www.swiggy.com"
                "blinkit" in q -> "https://blinkit.com"
                "zepto" in q -> "https://www.zeptonow.com"
                "bigbasket" in q -> "https://www.bigbasket.com"
                "bookmyshow" in q -> "https://in.bookmyshow.com"
                "makemytrip" in q -> "https://www.makemytrip.com"
                "irctc" in q -> "https://www.irctc.co.in"
                "redbus" in q -> "https://www.redbus.in"
                "olx" in q -> "https://www.olx.in"
                "cricbuzz" in q -> "https://www.cricbuzz.com"
                "youtube" in q -> "https://m.youtube.com"
                "chatgpt" in q -> "https://chatgpt.com"
                "gemini" in q -> "https://gemini.google.com"
                "perplexity" in q -> "https://www.perplexity.ai"
                "claude" in q -> "https://claude.ai"
                "instagram" in q -> "https://www.instagram.com"
                "facebook" in q -> "https://m.facebook.com"
                "reddit" in q -> "https://www.reddit.com"
                "wikipedia" in q || "wiki" in q -> "https://en.wikipedia.org"
                "github" in q -> "https://github.com"
                "linkedin" in q -> "https://www.linkedin.com"
                "twitter" in q || q == "x" -> "https://x.com"
                "spotify" in q -> "https://open.spotify.com"
                "netflix" in q -> "https://www.netflix.com"
                "hotstar" in q || "jiohotstar" in q -> "https://www.hotstar.com"
                else -> "https://www.google.com/search?q=${Uri.encode(appNameOrPkg.trim())}"
            }
        }
    }

    private suspend fun launchWebFallbackInBrowser(
        appNameOrPkg: String,
        url: String,
        settings: AgentSettings,
        useRoot: Boolean,
        a11y: SkyRootAccessibilityService?
    ): Pair<Boolean, String> {
        val pm = context.packageManager
        val browserPkg = listOf("com.android.chrome", "org.mozilla.firefox", "com.sec.android.app.sbrowser", "com.android.browser")
            .firstOrNull { pm.getLaunchIntentForPackage(it) != null }

        if (useRoot) {
            val rootRes = PersistentRootShell.execute("am start -a android.intent.action.VIEW -d \"$url\"")
            if (rootRes.success) {
                delay(900)
                return true to "App \"$appNameOrPkg\" not installed — opened $url in browser"
            }
        }

        val viewIntent = Intent(Intent.ACTION_VIEW, url.toUri()).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            if (browserPkg != null) setPackage(browserPkg)
        }
        val launcherCtx: Context = a11y ?: context
        val started = withContext(Dispatchers.Main.immediate) {
            runCatching {
                launcherCtx.startActivity(viewIntent)
                true
            }.getOrDefault(false)
        }
        if (!started) {
            return false to "App \"$appNameOrPkg\" not installed and no browser available"
        }

        if (a11y != null) {
            val openedSnap = waitForOpenedApp(settings, browserPkg ?: "browser", browserPkg, timeoutMs = 3500L)
            if (openedSnap != null) {
                return true to "App \"$appNameOrPkg\" not installed — opened $url (${openedSnap.packageName})"
            }
        }
        return true to "App \"$appNameOrPkg\" not installed — opened $url in browser"
    }
}
