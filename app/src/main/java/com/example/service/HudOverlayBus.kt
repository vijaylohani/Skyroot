package com.example.service

import com.example.model.BrainSource
import com.example.model.NumberedBadgeOverlay
import com.example.model.TargetBoxOverlay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

data class TapRippleEvent(
    val x: Int,
    val y: Int,
    val brainSource: BrainSource,
    val label: String = "",
    val id: Long = System.nanoTime()
)

data class PointerMoveEvent(
    val x: Int,
    val y: Int,
    val brainSource: BrainSource,
    val label: String = "",
    val id: Long = System.nanoTime()
)

data class SwipeTrailEvent(
    val x1: Int,
    val y1: Int,
    val x2: Int,
    val y2: Int,
    val brainSource: BrainSource,
    val label: String = "",
    val id: Long = System.nanoTime()
)

data class HudBannerNotice(
    val title: String,
    val message: String,
    val isError: Boolean,
    val id: Long = System.nanoTime()
)

enum class WakeVoicePhase {
    OFF,
    STANDBY_WAKE,
    CAPTURING_COMMAND
}

enum class TopCircleMode {
    LISTENING,
    DIM_IDLE,
    HIDDEN
}

data class HudState(
    val agentActive: Boolean = false,
    val previewActive: Boolean = false,
    val wakeWordEnabled: Boolean = true,
    val topCircleMode: TopCircleMode = TopCircleMode.LISTENING,
    val voiceLevel: Float = 0f,
    val wakePhase: WakeVoicePhase = WakeVoicePhase.OFF,
    val wakeTranscript: String = "",
    val brainSource: BrainSource = BrainSource.LOCAL,
    val statusText: String = "Standby",
    val glowingEdgeEnabled: Boolean = true,
    val liveBrainPillEnabled: Boolean = true,
    val tapRippleEnabled: Boolean = true,
    val floatingMicOrbEnabled: Boolean = false,
    val latestPointer: PointerMoveEvent? = null,
    val latestRipple: TapRippleEvent? = null,
    val latestSwipe: SwipeTrailEvent? = null,
    val targetBox: TargetBoxOverlay? = null,
    val numberedBadges: List<NumberedBadgeOverlay> = emptyList(),
    val voiceFeedbackEnabled: Boolean = true,
    val activeNotice: HudBannerNotice? = null
) {
    val isHudVisible: Boolean
        get() = agentActive || previewActive || wakePhase == WakeVoicePhase.CAPTURING_COMMAND || numberedBadges.isNotEmpty()
}

enum class HudCommand {
    STOP_AGENT,
    VOICE_TRIGGER,
    HIDE_TOP_CIRCLE
}

object HudOverlayBus {
    private val _state = MutableStateFlow(HudState())
    val state: StateFlow<HudState> = _state.asStateFlow()

    private val _commands = MutableSharedFlow<HudCommand>(extraBufferCapacity = 8)
    val commands: SharedFlow<HudCommand> = _commands.asSharedFlow()

    private val _spokenCommands = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val spokenCommands: SharedFlow<String> = _spokenCommands.asSharedFlow()

    private val _voiceDiagnostics = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 16)
    val voiceDiagnostics: SharedFlow<Pair<String, String>> = _voiceDiagnostics.asSharedFlow()

    private val _bargeInEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val bargeInEvents: SharedFlow<String> = _bargeInEvents.asSharedFlow()

    fun emitBargeIn(transcript: String) {
        val clean = transcript.trim()
        if (clean.isNotEmpty()) {
            _bargeInEvents.tryEmit(clean)
        }
    }

    fun emitVoiceDiagnostic(level: String, message: String) {
        _voiceDiagnostics.tryEmit(level to message)
    }

    fun updateHudFlags(
        glowingEdge: Boolean,
        brainPill: Boolean,
        tapRipple: Boolean,
        floatingMicOrb: Boolean,
        wakeWordEnabled: Boolean = _state.value.wakeWordEnabled,
        voiceFeedbackEnabled: Boolean = _state.value.voiceFeedbackEnabled
    ) {
        val currentMode = _state.value.topCircleMode
        val nextMode = when {
            !wakeWordEnabled -> TopCircleMode.HIDDEN
            currentMode == TopCircleMode.HIDDEN -> TopCircleMode.LISTENING
            else -> currentMode
        }
        _state.value = _state.value.copy(
            glowingEdgeEnabled = glowingEdge,
            liveBrainPillEnabled = brainPill,
            tapRippleEnabled = tapRipple,
            floatingMicOrbEnabled = floatingMicOrb,
            wakeWordEnabled = wakeWordEnabled,
            voiceFeedbackEnabled = voiceFeedbackEnabled,
            topCircleMode = nextMode
        )
    }

    fun setTopCircleMode(mode: TopCircleMode) {
        _state.value = _state.value.copy(topCircleMode = mode)
    }

    fun toggleTopCircleMode() {
        val next = when (_state.value.topCircleMode) {
            TopCircleMode.LISTENING -> TopCircleMode.DIM_IDLE
            TopCircleMode.DIM_IDLE, TopCircleMode.HIDDEN -> TopCircleMode.LISTENING
        }
        _state.value = _state.value.copy(topCircleMode = next)
    }

    fun setVoiceLevel(level: Float) {
        _state.value = _state.value.copy(voiceLevel = level.coerceIn(0f, 1f))
    }

    fun setWakePhase(phase: WakeVoicePhase, transcript: String = "") {
        _state.value = _state.value.copy(
            wakePhase = phase,
            wakeTranscript = transcript
        )
    }

    fun emitNotice(title: String, message: String, isError: Boolean) {
        _state.value = _state.value.copy(
            activeNotice = HudBannerNotice(
                title = title,
                message = message,
                isError = isError
            )
        )
    }

    fun clearNotice(id: Long? = null) {
        val current = _state.value.activeNotice ?: return
        if (id == null || current.id == id) {
            _state.value = _state.value.copy(activeNotice = null)
        }
    }

    fun emitSpokenCommand(goal: String) {
        val clean = goal.trim()
        if (clean.isNotEmpty()) {
            _spokenCommands.tryEmit(clean)
        }
    }

    fun setAgentStatus(active: Boolean, brain: BrainSource, text: String) {
        _state.value = _state.value.copy(
            agentActive = active,
            brainSource = brain,
            statusText = text,
            targetBox = if (!active) null else _state.value.targetBox,
            latestPointer = if (!active) null else _state.value.latestPointer,
            latestSwipe = if (!active) null else _state.value.latestSwipe
        )
    }

    fun setPreviewActive(active: Boolean, brain: BrainSource = BrainSource.LOCAL, text: String = "Previewing HUD") {
        _state.value = _state.value.copy(
            previewActive = active,
            brainSource = brain,
            statusText = text,
            targetBox = if (!active) null else _state.value.targetBox,
            latestPointer = if (!active) null else _state.value.latestPointer,
            latestSwipe = if (!active) null else _state.value.latestSwipe
        )
    }

    fun emitPointerMove(x: Int, y: Int, brain: BrainSource, label: String = "") {
        _state.value = _state.value.copy(
            latestPointer = PointerMoveEvent(x = x, y = y, brainSource = brain, label = label)
        )
    }

    fun emitTapRipple(x: Int, y: Int, brain: BrainSource, label: String = "") {
        _state.value = _state.value.copy(
            latestPointer = PointerMoveEvent(x = x, y = y, brainSource = brain, label = label),
            latestRipple = TapRippleEvent(x = x, y = y, brainSource = brain, label = label)
        )
    }

    fun emitSwipeTrail(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        brain: BrainSource,
        label: String = ""
    ) {
        _state.value = _state.value.copy(
            latestPointer = PointerMoveEvent(x = x2, y = y2, brainSource = brain, label = label),
            latestSwipe = SwipeTrailEvent(x1 = x1, y1 = y1, x2 = x2, y2 = y2, brainSource = brain, label = label)
        )
    }

    fun emitTargetBox(box: TargetBoxOverlay?) {
        _state.value = _state.value.copy(targetBox = box)
    }

    fun emitNumberedBadges(badges: List<NumberedBadgeOverlay>) {
        _state.value = _state.value.copy(numberedBadges = badges)
    }

    fun clearNumberedBadges() {
        if (_state.value.numberedBadges.isNotEmpty()) {
            _state.value = _state.value.copy(numberedBadges = emptyList())
        }
    }

    fun sendCommand(cmd: HudCommand) {
        _commands.tryEmit(cmd)
    }
}
