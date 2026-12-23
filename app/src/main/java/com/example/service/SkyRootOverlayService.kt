package com.example.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import com.example.MainActivity
import com.example.R
import com.example.model.BrainSource
import com.example.model.NumberedBadgeOverlay
import com.example.model.TargetBoxOverlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

class SkyRootOverlayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var windowManager: WindowManager
    private lateinit var wakeEngine: WakeWordEngine
    private var voiceFeedback: VoiceFeedbackManager? = null
    private var lastWakePhase: WakeVoicePhase = WakeVoicePhase.OFF

    private var edgeRippleView: GlowAndPointerOverlayView? = null
    private var statusDotLayout: LinearLayout? = null
    private var statusDotView: View? = null
    private var micOrbView: DraggableMicOrbView? = null
    private var wakePillView: LinearLayout? = null
    private var wakeTitleView: TextView? = null
    private var wakeTranscriptView: TextView? = null
    private var noticeLayout: LinearLayout? = null
    private var noticeTitleView: TextView? = null
    private var noticeBodyView: TextView? = null
    private var topCircleHost: android.widget.FrameLayout? = null
    private var topCircleAudiometer: AudiometerCircleView? = null
    private var topCircleParams: WindowManager.LayoutParams? = null

    private var lastPointerId: Long = 0L
    private var lastRippleId: Long = 0L
    private var lastSwipeId: Long = 0L
    private var lastBoxId: Long = 0L
    private var lastNoticeId: Long = 0L
    private var noticeDismissRunnable: Runnable? = null
    private var dimAutoHideRunnable: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForegroundCompat()

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wakeEngine = WakeWordEngine(this)
        voiceFeedback = VoiceFeedbackManager(this)

        scope.launch {
            HudOverlayBus.state.collectLatest { hud ->
                voiceFeedback?.setEnabled(hud.voiceFeedbackEnabled)
                if (hud.wakePhase == WakeVoicePhase.CAPTURING_COMMAND &&
                    lastWakePhase != WakeVoicePhase.CAPTURING_COMMAND
                ) {
                    voiceFeedback?.playEarcon(Earcon.WAKE)
                }
                lastWakePhase = hud.wakePhase
                syncOverlays(hud)
                val shouldListen = hud.wakeWordEnabled && hud.topCircleMode == TopCircleMode.LISTENING
                wakeEngine.setEnabled(
                    shouldListen = shouldListen,
                    agentActive = hud.agentActive
                )
            }
        }
        scope.launch {
            HudOverlayBus.commands.collect { cmd ->
                if (cmd == HudCommand.VOICE_TRIGGER) {
                    voiceFeedback?.playEarcon(Earcon.WAKE)
                    wakeEngine.triggerDirectCommandCapture()
                }
            }
        }
    }

    private fun startForegroundCompat(): Boolean {
        val notification = buildNotification()
        val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val hasMic = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val preferredTypes = if (hasMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
            runCatching {
                startForeground(NOTIFICATION_ID, notification, preferredTypes)
            }.isSuccess || runCatching {
                // Fallback when Android 14+ restricts starting a microphone FGS during task transitions
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            }.isSuccess || runCatching {
                @Suppress("DEPRECATION")
                startForeground(NOTIFICATION_ID, notification)
            }.isSuccess
        } else {
            runCatching {
                startForeground(NOTIFICATION_ID, notification)
            }.isSuccess
        }

        synchronized(serviceSyncLock) {
            isForegroundActive = started
            isStartRequested = false
        }
        return started
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val promoted = startForegroundCompat()
        val shouldStopNow = synchronized(serviceSyncLock) {
            val stop = pendingStopRequested
            pendingStopRequested = false
            isStartRequested = false
            stop
        }
        if (!promoted || shouldStopNow) {
            shutdownOverlaysAndMic()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val hud = HudOverlayBus.state.value
        syncOverlays(hud)
        wakeEngine.setEnabled(
            shouldListen = hud.wakeWordEnabled && hud.topCircleMode == TopCircleMode.LISTENING,
            agentActive = hud.agentActive
        )
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        shutdownOverlaysAndMic()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    private fun shutdownOverlaysAndMic() {
        noticeDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        noticeDismissRunnable = null
        dimAutoHideRunnable?.let { mainHandler.removeCallbacks(it) }
        dimAutoHideRunnable = null
        if (::wakeEngine.isInitialized) {
            wakeEngine.destroy()
        }
        voiceFeedback?.release()
        voiceFeedback = null
        if (::windowManager.isInitialized) {
            removeAllOverlays()
        }
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        synchronized(serviceSyncLock) {
            isForegroundActive = false
            isStartRequested = false
            pendingStopRequested = false
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        shutdownOverlaysAndMic()
        scope.cancel()
        super.onDestroy()
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun syncOverlays(hud: HudState) {
        if (!Settings.canDrawOverlays(this)) {
            removeAllOverlays()
            return
        }

        val isGeminiVoiceGlow = hud.wakePhase == WakeVoicePhase.CAPTURING_COMMAND
        val hasBadges = hud.numberedBadges.isNotEmpty()
        val showCanvas = (hud.isHudVisible || hasBadges) && (
            hud.glowingEdgeEnabled ||
                isGeminiVoiceGlow ||
                hud.tapRippleEnabled ||
                hud.targetBox != null ||
                hud.latestPointer != null ||
                hud.latestSwipe != null ||
                hasBadges
            )
        if (showCanvas) {
            ensureEdgeView()
            edgeRippleView?.apply {
                showEdgeGlow = isGeminiVoiceGlow || (hud.glowingEdgeEnabled && (hud.agentActive || hud.previewActive))
                geminiVoiceGlow = isGeminiVoiceGlow
                setBrainColors(hud.brainSource)
                setNumberedBadges(hud.numberedBadges)

                if (hud.tapRippleEnabled) {
                    val ptr = hud.latestPointer
                    if (ptr != null && ptr.id != lastPointerId) {
                        lastPointerId = ptr.id
                        triggerPointer(ptr)
                    }
                    val ripple = hud.latestRipple
                    if (ripple != null && ripple.id != lastRippleId) {
                        lastRippleId = ripple.id
                        triggerRipple(ripple.x.toFloat(), ripple.y.toFloat(), ripple.brainSource, ripple.label)
                    }
                    val swipe = hud.latestSwipe
                    if (swipe != null && swipe.id != lastSwipeId) {
                        lastSwipeId = swipe.id
                        triggerSwipe(swipe)
                    }
                }

                val box = hud.targetBox
                if (box != null && box.id != lastBoxId) {
                    lastBoxId = box.id
                    triggerTargetBox(box)
                } else if (box == null) {
                    clearTargetBox()
                }
            }
        } else {
            removeEdgeView()
        }

        val showDot = (hud.agentActive || hud.previewActive) && hud.liveBrainPillEnabled
        if (showDot) {
            ensureStatusDot()
            updateStatusDot(hud.brainSource)
        } else {
            removeStatusDot()
        }

        if (isGeminiVoiceGlow) {
            ensureWakePill(hud.wakeTranscript)
        } else {
            removeWakePill()
        }

        val notice = hud.activeNotice
        if (notice != null) {
            if (notice.id != lastNoticeId) {
                lastNoticeId = notice.id
                showNoticePopup(notice)
                noticeDismissRunnable?.let { mainHandler.removeCallbacks(it) }
                val r = Runnable {
                    HudOverlayBus.clearNotice(notice.id)
                }
                noticeDismissRunnable = r
                mainHandler.postDelayed(r, if (notice.isError) 4800L else 3600L)
            }
        } else {
            removeNoticePopup()
        }

        if (hud.floatingMicOrbEnabled) {
            ensureMicOrb()
        } else {
            removeMicOrb()
        }

        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (hasMic && hud.wakeWordEnabled && hud.topCircleMode != TopCircleMode.HIDDEN) {
            ensureTopMicCircle(shiftLeftForDot = showDot)
            updateTopMicCircle(hud.topCircleMode, hud.voiceLevel, shiftLeftForDot = showDot)
            if (hud.topCircleMode == TopCircleMode.DIM_IDLE) {
                scheduleDimAutoHide()
            } else {
                cancelDimAutoHide()
            }
        } else {
            cancelDimAutoHide()
            removeTopMicCircle()
        }
    }

    private fun ensureEdgeView() {
        if (edgeRippleView != null) return
        val view = GlowAndPointerOverlayView(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        runCatching {
            windowManager.addView(view, params)
            edgeRippleView = view
        }
    }

    private fun removeEdgeView() {
        edgeRippleView?.let { runCatching { windowManager.removeView(it) } }
        edgeRippleView = null
    }

    /**
     * Compact status dot with accessible 48dp stop target instead of a wide top banner.
     */
    private fun ensureStatusDot() {
        if (statusDotLayout != null) return
        val density = resources.displayMetrics.density
        val dotSize = (12 * density).toInt()
        val hitSize = (48 * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding((10 * density).toInt(), 0, (4 * density).toInt(), 0)
            background = GradientDrawable().apply {
                cornerRadius = 999f
                setColor("#E60B1221".toColorInt())
                setStroke((1.5f * density).toInt(), "#22D3EE".toColorInt())
            }
            elevation = 10f * density
        }

        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dotSize, dotSize)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor("#A3E635".toColorInt())
            }
        }

        val stopBtn = TextView(this).apply {
            setText(R.string.hud_stop_symbol)
            contentDescription = getString(R.string.btn_stop_agent)
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor("#FB7185".toColorInt())
            layoutParams = LinearLayout.LayoutParams(hitSize, hitSize)
            setOnClickListener {
                HudOverlayBus.sendCommand(HudCommand.STOP_AGENT)
                HudOverlayBus.setPreviewActive(false)
            }
        }

        container.addView(dot)
        container.addView(stopBtn)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            hitSize,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = (12 * density).toInt()
            y = (36 * density).toInt()
        }

        runCatching {
            windowManager.addView(container, params)
            statusDotLayout = container
            statusDotView = dot
        }
    }

    private fun updateStatusDot(brain: BrainSource) {
        val accent = when (brain) {
            BrainSource.LOCAL -> "#A3E635".toColorInt()
            BrainSource.CLOUD -> "#38BDF8".toColorInt()
            BrainSource.VISION -> "#FB7185".toColorInt()
            BrainSource.ROUTER -> "#22D3EE".toColorInt()
            BrainSource.SAFETY -> "#F59E0B".toColorInt()
        }
        (statusDotView?.background as? GradientDrawable)?.setColor(accent)
        (statusDotLayout?.background as? GradientDrawable)?.setStroke(
            (1.5f * resources.displayMetrics.density).toInt(),
            accent
        )
    }

    private fun removeStatusDot() {
        statusDotLayout?.let { runCatching { windowManager.removeView(it) } }
        statusDotLayout = null
        statusDotView = null
    }

    private fun ensureMicOrb() {
        if (micOrbView != null) return
        val density = resources.displayMetrics.density
        val sizePx = (50 * density).toInt()
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            x = (14 * density).toInt()
            y = (120 * density).toInt()
        }

        val orb = DraggableMicOrbView(
            context = this,
            params = params,
            windowManager = windowManager,
            onOrbTapped = {
                val hasMic = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                if (hasMic) {
                    HudOverlayBus.sendCommand(HudCommand.VOICE_TRIGGER)
                } else {
                    val launch = Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra(SkyRootAccessibilityService.EXTRA_VOICE_TRIGGER, true)
                    }
                    startActivity(launch)
                }
            }
        ).apply {
            setText(R.string.hud_mic_label)
            contentDescription = getString(R.string.btn_voice_trigger)
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor("#070B14".toColorInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor("#22D3EE".toColorInt())
                setStroke((2 * density).toInt(), "#A3E635".toColorInt())
            }
            elevation = 16f * density
        }

        runCatching {
            windowManager.addView(orb, params)
            micOrbView = orb
        }
    }

    private fun removeMicOrb() {
        micOrbView?.let { runCatching { windowManager.removeView(it) } }
        micOrbView = null
    }

    private fun ensureWakePill(transcript: String) {
        val density = resources.displayMetrics.density
        if (wakePillView == null) {
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((18 * density).toInt(), (10 * density).toInt(), (18 * density).toInt(), (10 * density).toInt())
                background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf("#F00B1221".toColorInt(), "#F016102E".toColorInt())
                ).apply {
                    cornerRadius = 999f
                    setStroke((2f * density).toInt(), "#4285F4".toColorInt())
                }
                elevation = 18f * density
            }
            val title = TextView(this).apply {
                setText(R.string.wake_chhotu_listening)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor("#22D3EE".toColorInt())
            }
            val sub = TextView(this).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor("#F8FAFC".toColorInt())
                maxLines = 2
            }
            container.addView(title)
            container.addView(sub)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = (42 * density).toInt()
            }

            runCatching {
                windowManager.addView(container, params)
                wakePillView = container
                wakeTitleView = title
                wakeTranscriptView = sub
            }
        }
        wakeTranscriptView?.text = transcript.ifBlank { "Speak your task…" }
    }

    private fun removeWakePill() {
        wakePillView?.let { runCatching { windowManager.removeView(it) } }
        wakePillView = null
        wakeTitleView = null
        wakeTranscriptView = null
    }

    private fun showNoticePopup(notice: HudBannerNotice) {
        val density = resources.displayMetrics.density
        val accentHex = if (notice.isError) "#F59E0B" else "#A3E635"
        val titleHex = if (notice.isError) "#F59E0B" else "#22D3EE"
        if (noticeLayout == null) {
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((16 * density).toInt(), (10 * density).toInt(), (16 * density).toInt(), (10 * density).toInt())
                elevation = 16f * density
                setOnClickListener {
                    HudOverlayBus.clearNotice()
                    val openApp = Intent(this@SkyRootOverlayService, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    runCatching { startActivity(openApp) }
                }
            }
            val title = TextView(this).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
            }
            val body = TextView(this).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor("#F8FAFC".toColorInt())
                maxLines = 2
            }
            container.addView(title)
            container.addView(body)

            val maxW = (resources.displayMetrics.widthPixels * 0.88f).toInt()
            val params = WindowManager.LayoutParams(
                maxW,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = (44 * density).toInt()
            }

            runCatching {
                windowManager.addView(container, params)
                noticeLayout = container
                noticeTitleView = title
                noticeBodyView = body
            }
        }
        noticeLayout?.background = GradientDrawable().apply {
            cornerRadius = 18f * density
            setColor("#F20B1221".toColorInt())
            setStroke((1.5f * density).toInt(), accentHex.toColorInt())
        }
        noticeTitleView?.setTextColor(titleHex.toColorInt())
        noticeTitleView?.text = notice.title
        noticeBodyView?.text = notice.message
    }

    private fun removeNoticePopup() {
        noticeLayout?.let { runCatching { windowManager.removeView(it) } }
        noticeLayout = null
        noticeTitleView = null
        noticeBodyView = null
    }

    private fun ensureTopMicCircle(shiftLeftForDot: Boolean) {
        if (topCircleHost != null) return
        val density = resources.displayMetrics.density
        val hitSize = (48 * density).toInt()

        val meter = AudiometerCircleView(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(hitSize, hitSize, Gravity.CENTER)
        }
        val host = android.widget.FrameLayout(this).apply {
            contentDescription = getString(R.string.top_circle_desc)
            addView(meter)
            setOnClickListener {
                HudOverlayBus.toggleTopCircleMode()
            }
        }

        val params = WindowManager.LayoutParams(
            hitSize,
            hitSize,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = ((if (shiftLeftForDot) 92 else 12) * density).toInt()
            y = (36 * density).toInt()
        }

        runCatching {
            windowManager.addView(host, params)
            topCircleHost = host
            topCircleAudiometer = meter
            topCircleParams = params
        }
    }

    private fun updateTopMicCircle(mode: TopCircleMode, voiceLevel: Float, shiftLeftForDot: Boolean) {
        val host = topCircleHost ?: return
        val meter = topCircleAudiometer ?: return
        val params = topCircleParams
        val density = resources.displayMetrics.density
        val targetX = ((if (shiftLeftForDot) 92 else 12) * density).toInt()
        if (params != null && params.x != targetX) {
            params.x = targetX
            runCatching { windowManager.updateViewLayout(host, params) }
        }
        host.alpha = if (mode == TopCircleMode.LISTENING) 1f else 0.36f
        meter.updateAudioState(
            isListening = mode == TopCircleMode.LISTENING,
            voiceLevel = voiceLevel
        )
    }

    private fun scheduleDimAutoHide() {
        if (dimAutoHideRunnable != null) return
        val r = Runnable {
            dimAutoHideRunnable = null
            if (HudOverlayBus.state.value.topCircleMode == TopCircleMode.DIM_IDLE) {
                HudOverlayBus.setTopCircleMode(TopCircleMode.HIDDEN)
                HudOverlayBus.sendCommand(HudCommand.HIDE_TOP_CIRCLE)
            }
        }
        dimAutoHideRunnable = r
        mainHandler.postDelayed(r, 10_000L)
    }

    private fun cancelDimAutoHide() {
        dimAutoHideRunnable?.let { mainHandler.removeCallbacks(it) }
        dimAutoHideRunnable = null
    }

    private fun removeTopMicCircle() {
        topCircleHost?.let { runCatching { windowManager.removeView(it) } }
        topCircleHost = null
        topCircleAudiometer = null
        topCircleParams = null
    }

    private fun removeAllOverlays() {
        removeEdgeView()
        removeStatusDot()
        removeWakePill()
        removeNoticePopup()
        removeMicOrb()
        removeTopMicCircle()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "SkyRoot HUD & Wake Word",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Oye Chhotu standby listener, Gemini glow, touch pointers & pop-up notices"
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("SkyRoot · Chhotu Ready")
            .setContentText("Say \"Oye Chhotu\" anytime or control touch pointers")
            .setSmallIcon(R.drawable.img_launcher_fg)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "skyroot_hud_channel"
        private const val NOTIFICATION_ID = 4041

        private val serviceSyncLock = Any()

        @Volatile
        private var isForegroundActive = false

        @Volatile
        private var isStartRequested = false

        @Volatile
        private var pendingStopRequested = false

        fun syncService(context: Context, shouldRun: Boolean) {
            val hasOverlay = Settings.canDrawOverlays(context)
            val hasMic = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (shouldRun && !hasOverlay && !hasMic) return

            val intent = Intent(context, SkyRootOverlayService::class.java)
            synchronized(serviceSyncLock) {
                if (shouldRun) {
                    pendingStopRequested = false
                    if (isForegroundActive || isStartRequested) {
                        return
                    }
                    isStartRequested = true
                    val started = runCatching {
                        ContextCompat.startForegroundService(context, intent)
                    }.isSuccess
                    if (!started) {
                        isStartRequested = false
                    }
                } else {
                    if (isStartRequested && !isForegroundActive) {
                        // Defer stop until onStartCommand promotes to foreground to avoid
                        // ForegroundServiceDidNotStartInTimeException.
                        pendingStopRequested = true
                        return
                    }
                    pendingStopRequested = false
                    if (isForegroundActive) {
                        runCatching { context.stopService(intent) }
                    }
                }
            }
        }
    }
}

@SuppressLint("ViewConstructor")
private class DraggableMicOrbView(
    context: Context,
    private val params: WindowManager.LayoutParams,
    private val windowManager: WindowManager,
    private val onOrbTapped: () -> Unit
) : TextView(context) {
    private var startX = 0
    private var startY = 0
    private var touchX = 0f
    private var touchY = 0f
    private var moved = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                startX = params.x
                startY = params.y
                touchX = event.rawX
                touchY = event.rawY
                moved = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (touchX - event.rawX).toInt()
                val dy = (event.rawY - touchY).toInt()
                if (abs(dx) > 8 || abs(dy) > 8) moved = true
                params.x = startX + dx
                params.y = startY + dy
                runCatching { windowManager.updateViewLayout(this, params) }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) {
                    performClick()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        onOrbTapped()
        return true
    }
}

private class GlowAndPointerOverlayView(context: Context) : View(context) {
    var showEdgeGlow: Boolean = true
    var geminiVoiceGlow: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                shader = null
                invalidate()
            }
        }
    private var primaryColor = "#22D3EE".toColorInt()
    private var secondaryColor = "#A3E635".toColorInt()
    private var phase = 0f

    // Persistent visible cursor pointer
    private var pointerX = -1f
    private var pointerY = -1f
    private var pointerStartMs = 0L
    private var pointerLabel = ""
    private var pointerColor = "#22D3EE".toColorInt()

    // Expanding tap ring
    private var rippleX = -1f
    private var rippleY = -1f
    private var rippleStartMs = 0L
    private var rippleColor = "#A3E635".toColorInt()

    // Animated swipe arrow trail
    private var activeSwipe: SwipeTrailEvent? = null
    private var swipeStartMs = 0L
    private var swipeColor = "#38BDF8".toColorInt()

    private var activeBox: TargetBoxOverlay? = null
    private var boxStartMs = 0L
    private var activeBadges: List<NumberedBadgeOverlay> = emptyList()

    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private val pointerHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pointerCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pointerCrossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
        color = "#FFFFFFFF".toColorInt()
    }

    private val rippleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }
    private val rippleDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val swipeLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 7f
        strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(18f, 10f), 0f)
    }
    private val swipeArrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE
        strokeWidth = 4f
    }

    private val boxBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        pathEffect = DashPathEffect(floatArrayOf(16f, 10f), 0f)
    }
    private val boxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val tagBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = "#E6070B14".toColorInt()
    }
    private val tagTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = "#A3E635".toColorInt()
        typeface = Typeface.MONOSPACE
        textSize = 28f
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = "#F00B1221".toColorInt()
    }
    private val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        color = "#22D3EE".toColorInt()
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = "#A3E635".toColorInt()
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    // Preallocated objects to avoid DrawAllocation lint warnings
    private val rect = RectF()
    private val boxRect = RectF()
    private val labelRect = RectF()
    private val arrowPath = Path()
    private val matrix = Matrix()
    private var shader: LinearGradient? = null

    private fun accentFor(brain: BrainSource): Int = when (brain) {
        BrainSource.LOCAL -> "#A3E635".toColorInt()
        BrainSource.CLOUD -> "#38BDF8".toColorInt()
        BrainSource.VISION -> "#FB7185".toColorInt()
        BrainSource.ROUTER -> "#22D3EE".toColorInt()
        BrainSource.SAFETY -> "#F59E0B".toColorInt()
    }

    fun setBrainColors(brain: BrainSource) {
        val (c1, c2) = when (brain) {
            BrainSource.LOCAL -> "#22D3EE".toColorInt() to "#A3E635".toColorInt()
            BrainSource.CLOUD -> "#38BDF8".toColorInt() to "#818CF8".toColorInt()
            BrainSource.VISION -> "#FB7185".toColorInt() to "#F59E0B".toColorInt()
            BrainSource.ROUTER -> "#22D3EE".toColorInt() to "#818CF8".toColorInt()
            BrainSource.SAFETY -> "#F59E0B".toColorInt() to "#FB7185".toColorInt()
        }
        if (c1 != primaryColor || c2 != secondaryColor) {
            primaryColor = c1
            secondaryColor = c2
            shader = null
        }
    }

    fun triggerPointer(ptr: PointerMoveEvent) {
        pointerX = ptr.x.toFloat()
        pointerY = ptr.y.toFloat()
        pointerStartMs = System.currentTimeMillis()
        pointerColor = accentFor(ptr.brainSource)
        pointerLabel = ptr.label.ifBlank { "(${ptr.x},${ptr.y})" }
        invalidate()
    }

    fun triggerRipple(x: Float, y: Float, brain: BrainSource, label: String) {
        rippleX = x
        rippleY = y
        rippleStartMs = System.currentTimeMillis()
        rippleColor = accentFor(brain)
        pointerX = x
        pointerY = y
        pointerStartMs = rippleStartMs
        pointerColor = rippleColor
        if (label.isNotBlank()) pointerLabel = label
        invalidate()
    }

    fun triggerSwipe(swipe: SwipeTrailEvent) {
        activeSwipe = swipe
        swipeStartMs = System.currentTimeMillis()
        swipeColor = accentFor(swipe.brainSource)
        pointerX = swipe.x2.toFloat()
        pointerY = swipe.y2.toFloat()
        pointerStartMs = swipeStartMs
        pointerColor = swipeColor
        pointerLabel = swipe.label.ifBlank { "SWIPE" }
        invalidate()
    }

    fun triggerTargetBox(box: TargetBoxOverlay) {
        activeBox = box
        boxStartMs = System.currentTimeMillis()
        invalidate()
    }

    fun clearTargetBox() {
        activeBox = null
        boxStartMs = 0L
        invalidate()
    }

    fun setNumberedBadges(badges: List<NumberedBadgeOverlay>) {
        if (activeBadges != badges) {
            activeBadges = badges
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val density = resources.displayMetrics.density
        val now = System.currentTimeMillis()
        var keepAnimating = false

        if (showEdgeGlow) {
            if (shader == null) {
                shader = if (geminiVoiceGlow) {
                    LinearGradient(
                        0f, 0f, w, h,
                        intArrayOf(
                            "#4285F4".toColorInt(),
                            "#A855F7".toColorInt(),
                            "#EC4899".toColorInt(),
                            "#22D3EE".toColorInt(),
                            "#A3E635".toColorInt()
                        ),
                        floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f),
                        Shader.TileMode.MIRROR
                    )
                } else {
                    LinearGradient(
                        0f, 0f, w, h,
                        intArrayOf(primaryColor, secondaryColor, primaryColor),
                        floatArrayOf(0f, 0.5f, 1f),
                        Shader.TileMode.MIRROR
                    )
                }
            }
            phase = (phase + if (geminiVoiceGlow) 5.5f else 3.5f) % 360f
            matrix.reset()
            matrix.setRotate(phase, w / 2f, h / 2f)
            shader?.setLocalMatrix(matrix)

            val corner = 24f * density
            glowPaint.shader = shader
            glowPaint.strokeWidth = (if (geminiVoiceGlow) 18f else 10f) * density
            glowPaint.alpha = if (geminiVoiceGlow) 120 else 80
            rect.set(4f * density, 4f * density, w - 4f * density, h - 4f * density)
            canvas.drawRoundRect(rect, corner, corner, glowPaint)

            edgePaint.shader = shader
            edgePaint.strokeWidth = (if (geminiVoiceGlow) 4.5f else 3f) * density
            edgePaint.alpha = 235
            rect.set(2f * density, 2f * density, w - 2f * density, h - 2f * density)
            canvas.drawRoundRect(rect, corner, corner, edgePaint)
            keepAnimating = true
        }

        // 1. Target Bounding Box
        val box = activeBox
        if (box != null && boxStartMs > 0L) {
            val age = now - boxStartMs
            if (age <= 1600L) {
                val color = if (box.isDryRun) "#A3E635".toColorInt() else "#22D3EE".toColorInt()
                boxBorderPaint.color = color
                boxFillPaint.color = color
                boxFillPaint.alpha = 32
                boxRect.set(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat())
                canvas.drawRoundRect(boxRect, 12f * density, 12f * density, boxFillPaint)
                canvas.drawRoundRect(boxRect, 12f * density, 12f * density, boxBorderPaint)

                tagTextPaint.textSize = 11f * density
                tagTextPaint.color = color
                val tagW = tagTextPaint.measureText(box.label) + 16f * density
                val tagH = 22f * density
                val tagTop = (box.top - tagH - 4f * density).coerceAtLeast(16f * density)
                val tagLeft = box.left.toFloat().coerceAtMost(w - tagW - 8f * density)
                labelRect.set(tagLeft, tagTop, tagLeft + tagW, tagTop + tagH)
                canvas.drawRoundRect(labelRect, 8f * density, 8f * density, tagBgPaint)
                canvas.drawText(box.label, tagLeft + 8f * density, tagTop + 15f * density, tagTextPaint)
                keepAnimating = true
            } else {
                activeBox = null
            }
        }

        // 2. Animated Swipe Arrow Trail
        val swipe = activeSwipe
        if (swipe != null && swipeStartMs > 0L) {
            val elapsed = now - swipeStartMs
            val duration = 1200f
            if (elapsed <= duration) {
                val t = (elapsed / duration).coerceIn(0f, 1f)
                val fade = if (t < 0.7f) 1f else ((1f - t) / 0.3f)
                val alpha = (fade * 240).toInt().coerceIn(0, 255)
                val x1 = swipe.x1.toFloat()
                val y1 = swipe.y1.toFloat()
                val x2 = swipe.x2.toFloat()
                val y2 = swipe.y2.toFloat()

                swipeLinePaint.color = swipeColor
                swipeLinePaint.alpha = alpha
                canvas.drawLine(x1, y1, x2, y2, swipeLinePaint)

                // Arrowhead at (x2, y2)
                val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
                val headLen = 16f * density
                val spread = Math.toRadians(28.0)
                arrowPath.reset()
                arrowPath.moveTo(x2, y2)
                arrowPath.lineTo(
                    (x2 - headLen * cos(angle - spread)).toFloat(),
                    (y2 - headLen * sin(angle - spread)).toFloat()
                )
                arrowPath.lineTo(
                    (x2 - headLen * cos(angle + spread)).toFloat(),
                    (y2 - headLen * sin(angle + spread)).toFloat()
                )
                arrowPath.close()
                swipeArrowPaint.color = swipeColor
                swipeArrowPaint.alpha = alpha
                canvas.drawPath(arrowPath, swipeArrowPaint)

                // Animated moving pointer sliding along path during first 65%
                val slideT = (t / 0.65f).coerceIn(0f, 1f)
                val curX = x1 + (x2 - x1) * slideT
                val curY = y1 + (y2 - y1) * slideT
                pointerHaloPaint.color = swipeColor
                pointerHaloPaint.alpha = (fade * 110).toInt().coerceIn(0, 255)
                canvas.drawCircle(curX, curY, 18f * density, pointerHaloPaint)
                pointerCorePaint.color = "#FFFFFFFF".toColorInt()
                pointerCorePaint.alpha = alpha
                canvas.drawCircle(curX, curY, 7f * density, pointerCorePaint)

                keepAnimating = true
            } else {
                activeSwipe = null
            }
        }

        // 3. Expanding Tap Ring
        if (rippleStartMs > 0L) {
            val elapsed = now - rippleStartMs
            val duration = 760f
            if (elapsed <= duration) {
                val t = elapsed / duration
                val radius = (14f + 50f * t) * density
                val alpha = ((1f - t) * 255).toInt().coerceIn(0, 255)
                rippleStrokePaint.color = rippleColor
                rippleStrokePaint.alpha = alpha
                canvas.drawCircle(rippleX, rippleY, radius, rippleStrokePaint)

                rippleDotPaint.color = rippleColor
                rippleDotPaint.alpha = ((1f - t * 0.6f) * 230).toInt().coerceIn(0, 255)
                canvas.drawCircle(rippleX, rippleY, 10f * density * (1f - t * 0.35f), rippleDotPaint)
                keepAnimating = true
            } else {
                rippleStartMs = 0L
            }
        }

        // 4. Persistent Cursor Dot + Coordinate Crosshair
        if (pointerStartMs > 0L && pointerX >= 0f && pointerY >= 0f) {
            val elapsed = now - pointerStartMs
            val duration = 1800f
            if (elapsed <= duration) {
                val fade = if (elapsed < 1250f) 1f else ((duration - elapsed) / 550f).coerceIn(0f, 1f)
                val alpha = (fade * 255).toInt().coerceIn(0, 255)

                pointerHaloPaint.color = pointerColor
                pointerHaloPaint.alpha = (fade * 95).toInt().coerceIn(0, 255)
                canvas.drawCircle(pointerX, pointerY, 17f * density, pointerHaloPaint)

                pointerCorePaint.color = pointerColor
                pointerCorePaint.alpha = alpha
                canvas.drawCircle(pointerX, pointerY, 7.5f * density, pointerCorePaint)

                val arm = 13f * density
                pointerCrossPaint.alpha = alpha
                canvas.drawLine(pointerX - arm, pointerY, pointerX + arm, pointerY, pointerCrossPaint)
                canvas.drawLine(pointerX, pointerY - arm, pointerX, pointerY + arm, pointerCrossPaint)

                if (pointerLabel.isNotBlank()) {
                    tagTextPaint.textSize = 10.5f * density
                    tagTextPaint.color = pointerColor
                    val tagW = tagTextPaint.measureText(pointerLabel) + 14f * density
                    val tagH = 20f * density
                    val tx = (pointerX + 14f * density).coerceAtMost(w - tagW - 8f * density)
                    val ty = (pointerY - 26f * density).coerceAtLeast(16f * density)
                    labelRect.set(tx, ty, tx + tagW, ty + tagH)
                    canvas.drawRoundRect(labelRect, 6f * density, 6f * density, tagBgPaint)
                    canvas.drawText(pointerLabel, tx + 7f * density, ty + 14f * density, tagTextPaint)
                }
                keepAnimating = true
            } else {
                pointerStartMs = 0L
            }
        }

        // 5. Numbered Overlay Badges ([1], [2], [3]) for duplicate/disambiguation voice taps
        if (activeBadges.isNotEmpty()) {
            val pillW = 30f * density
            val pillH = 26f * density
            badgeTextPaint.textSize = 13.5f * density
            for (badge in activeBadges) {
                val bx = badge.left.toFloat().coerceIn(6f * density, w - pillW - 6f * density)
                val by = badge.top.toFloat().coerceIn(18f * density, h - pillH - 6f * density)
                labelRect.set(bx, by, bx + pillW, by + pillH)
                canvas.drawRoundRect(labelRect, 10f * density, 10f * density, badgeBgPaint)
                canvas.drawRoundRect(labelRect, 10f * density, 10f * density, badgeBorderPaint)
                val textY = by + pillH * 0.68f
                canvas.drawText(badge.number.toString(), bx + pillW / 2f, textY, badgeTextPaint)
            }
        }

        if (keepAnimating) {
            postInvalidateOnAnimation()
        }
    }
}

/**
 * Top-right compact audiometer listening circle:
 * Dark obsidian core with subtle breathing ring when standby, and tactile vibration +
 * concentric shockwave + 3 live audiometer bars when hearing voice.
 */
private class AudiometerCircleView(context: Context) : View(context) {
    private var isListening: Boolean = true
    private var voiceLevel: Float = 0f
    private var smoothedLevel: Float = 0f
    private var phase: Float = 0f

    private val coreFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    fun updateAudioState(isListening: Boolean, voiceLevel: Float) {
        this.isListening = isListening
        this.voiceLevel = voiceLevel.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val density = resources.displayMetrics.density
        // Fast attack, smooth release for lively audiometer motion
        smoothedLevel = if (voiceLevel > smoothedLevel) {
            smoothedLevel * 0.35f + voiceLevel * 0.65f
        } else {
            smoothedLevel * 0.72f + voiceLevel * 0.28f
        }
        phase = (phase + if (smoothedLevel > 0.08f) 0.42f else 0.07f) % 628f

        val speaking = isListening && smoothedLevel > 0.08f
        val jitterAmp = if (speaking) (2.1f * density * smoothedLevel) else 0f
        val jitterX = if (speaking) (cos(phase * 3.1f) * jitterAmp) else 0f
        val jitterY = if (speaking) (sin(phase * 2.4f) * jitterAmp) else 0f
        val cx = w / 2f + jitterX
        val cy = h / 2f + jitterY

        val baseRadius = 11.5f * density
        val radius = if (isListening) {
            baseRadius * (1f + 0.14f * smoothedLevel + if (!speaking) 0.03f * sin(phase) else 0f)
        } else {
            10f * density
        }

        if (isListening) {
            // Outer audiometer pulse wave ring
            val waveProgress = (phase * 0.32f) % 1f
            val waveRadius = radius + (10f * density * (0.25f + smoothedLevel) * waveProgress)
            wavePaint.color = (if (speaking) "#A3E635" else "#22D3EE").toColorInt()
            wavePaint.strokeWidth = (if (speaking) 2.2f else 1.3f) * density
            wavePaint.alpha = (((1f - waveProgress) * (if (speaking) 210 else 95))).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, waveRadius, wavePaint)

            // Dark circle core + cyan/lime border
            coreFillPaint.color = "#F205080F".toColorInt()
            canvas.drawCircle(cx, cy, radius, coreFillPaint)

            ringStrokePaint.color = (if (speaking) "#A3E635" else "#22D3EE").toColorInt()
            ringStrokePaint.strokeWidth = (if (speaking) 2.2f else 1.7f) * density
            canvas.drawCircle(cx, cy, radius, ringStrokePaint)

            // 3 tiny vertical audiometer bars inside core
            barPaint.color = (if (speaking) "#A3E635" else "#22D3EE").toColorInt()
            barPaint.strokeWidth = 2.0f * density
            val spacing = 4.2f * density
            val maxHalfH = 5.6f * density
            val minHalfH = 1.6f * density
            val harmonics = floatArrayOf(0.82f, 1.0f, 0.78f)
            for (i in -1..1) {
                val bx = cx + i * spacing
                val wave = 0.5f + 0.5f * sin(phase * (1.7f + (i + 1) * 0.45f))
                val barRatio = if (speaking) {
                    (0.28f + smoothedLevel * harmonics[i + 1] * (0.45f + 0.55f * wave)).coerceIn(0.2f, 1f)
                } else {
                    0.22f + 0.12f * wave
                }
                val halfH = minHalfH + (maxHalfH - minHalfH) * barRatio
                canvas.drawLine(bx, cy - halfH, bx, cy + halfH, barPaint)
            }
            postInvalidateOnAnimation()
        } else {
            // Dim idle circle
            coreFillPaint.color = "#88334155".toColorInt()
            canvas.drawCircle(cx, cy, radius, coreFillPaint)
            ringStrokePaint.color = "#94A3B8".toColorInt()
            ringStrokePaint.strokeWidth = 1.4f * density
            canvas.drawCircle(cx, cy, radius, ringStrokePaint)
            coreFillPaint.color = "#94A3B8".toColorInt()
            canvas.drawCircle(cx, cy, 3.5f * density, coreFillPaint)
        }
    }
}
