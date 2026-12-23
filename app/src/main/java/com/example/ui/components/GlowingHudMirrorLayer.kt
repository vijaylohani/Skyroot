package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.BrainSource
import com.example.service.HudCommand
import com.example.service.HudOverlayBus
import com.example.service.HudState
import com.example.service.TopCircleMode
import com.example.service.WakeVoicePhase
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralVision
import com.example.ui.theme.CyanPulse
import com.example.ui.theme.IndigoCloud
import com.example.ui.theme.LimeLocal
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.SkyCloud
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun GlowingHudMirrorLayer(
    hud: HudState,
    showInAppTopCircle: Boolean = false,
    onStopHud: () -> Unit,
    modifier: Modifier = Modifier
) {
    val infinite = rememberInfiniteTransition(label = "hud_glow")
    val angle = infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "glow_angle"
    )
    val pulseAlpha = infinite.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 550, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dot_pulse"
    )

    val (primary, secondary) = when (hud.brainSource) {
        BrainSource.LOCAL -> CyanPulse to LimeLocal
        BrainSource.CLOUD -> SkyCloud to IndigoCloud
        BrainSource.VISION -> CoralVision to AmberWarn
        BrainSource.ROUTER -> CyanPulse to IndigoCloud
        BrainSource.SAFETY -> AmberWarn to CoralVision
    }

    val rippleProgress = remember { Animatable(1f) }
    LaunchedEffect(hud.latestRipple?.id) {
        if (hud.latestRipple != null) {
            rippleProgress.snapTo(0f)
            rippleProgress.animateTo(1f, animationSpec = tween(durationMillis = 760))
        }
    }

    val swipeProgress = remember { Animatable(1f) }
    LaunchedEffect(hud.latestSwipe?.id) {
        if (hud.latestSwipe != null) {
            swipeProgress.snapTo(0f)
            swipeProgress.animateTo(1f, animationSpec = tween(durationMillis = 1200))
        }
    }

    val pointerAlpha = remember { Animatable(0f) }
    LaunchedEffect(hud.latestPointer?.id) {
        if (hud.latestPointer != null) {
            pointerAlpha.snapTo(1f)
            pointerAlpha.animateTo(0f, animationSpec = tween(durationMillis = 1800))
        }
    }

    val density = LocalDensity.current

    val isGeminiVoice = hud.wakePhase == WakeVoicePhase.CAPTURING_COMMAND

    Box(modifier = modifier.fillMaxSize()) {
        if (hud.isHudVisible && (hud.glowingEdgeEnabled || isGeminiVoice)) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val strokeOuter = (if (isGeminiVoice) 18 else 10).dp.toPx()
                val strokeInner = (if (isGeminiVoice) 4.5 else 3.0).dp.toPx()
                val radius = CornerRadius(24.dp.toPx(), 24.dp.toPx())
                rotate(degrees = angle.value, pivot = center) {
                    val brush = if (isGeminiVoice) {
                        Brush.sweepGradient(
                            colors = listOf(
                                Color(0xFF4285F4),
                                Color(0xFFA855F7),
                                Color(0xFFEC4899),
                                CyanPulse,
                                LimeLocal,
                                Color(0xFF4285F4)
                            )
                        )
                    } else {
                        Brush.sweepGradient(
                            colors = listOf(primary, secondary, primary.copy(alpha = 0.25f), secondary, primary)
                        )
                    }
                    drawRoundRect(
                        brush = brush,
                        alpha = if (isGeminiVoice) 0.45f else 0.32f,
                        cornerRadius = radius,
                        style = Stroke(width = strokeOuter)
                    )
                    drawRoundRect(
                        brush = brush,
                        alpha = 0.92f,
                        cornerRadius = radius,
                        style = Stroke(width = strokeInner)
                    )
                }
            }
        }

        // Freefall Dry-Run / Guide Bounding Box Mirror
        val box = hud.targetBox
        if (hud.isHudVisible && box != null) {
            val boxColor = if (box.isDryRun) LimeLocal else CyanPulse
            Canvas(modifier = Modifier.fillMaxSize()) {
                val l = box.left.toFloat().coerceIn(8f, size.width - 60f)
                val t = box.top.toFloat().coerceIn(8f, size.height - 60f)
                val w = (box.right - box.left).toFloat().coerceAtLeast(48f).coerceAtMost(size.width - l)
                val h = (box.bottom - box.top).toFloat().coerceAtLeast(36f).coerceAtMost(size.height - t)
                drawRoundRect(
                    color = boxColor.copy(alpha = 0.14f),
                    topLeft = Offset(l, t),
                    size = Size(w, h),
                    cornerRadius = CornerRadius(12.dp.toPx(), 12.dp.toPx())
                )
                drawRoundRect(
                    color = boxColor,
                    topLeft = Offset(l, t),
                    size = Size(w, h),
                    cornerRadius = CornerRadius(12.dp.toPx(), 12.dp.toPx()),
                    style = Stroke(
                        width = 2.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 8f))
                    )
                )
            }
            val labelOffsetY = with(density) { (box.top - 32.dp.toPx()).toInt().coerceAtLeast(24) }
            val labelOffsetX = box.left.coerceAtLeast(12)
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = ObsidianBg.copy(alpha = 0.92f),
                border = BorderStroke(1.dp, boxColor),
                modifier = Modifier.offset { IntOffset(labelOffsetX, labelOffsetY) }
            ) {
                Text(
                    text = box.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = boxColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }

        // Animated Swipe Arrow Trail Mirror
        val swipe = hud.latestSwipe
        if (hud.isHudVisible && hud.tapRippleEnabled && swipe != null && swipeProgress.value < 0.99f) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val t = swipeProgress.value
                val fade = if (t < 0.7f) 1f else ((1f - t) / 0.3f).coerceIn(0f, 1f)
                val p1 = Offset(swipe.x1.toFloat(), swipe.y1.toFloat())
                val p2 = Offset(swipe.x2.toFloat(), swipe.y2.toFloat())
                drawLine(
                    color = primary.copy(alpha = fade * 0.9f),
                    start = p1,
                    end = p2,
                    strokeWidth = 4.dp.toPx(),
                    cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 10f))
                )
                val ang = atan2((p2.y - p1.y).toDouble(), (p2.x - p1.x).toDouble())
                val head = 15.dp.toPx()
                val spread = Math.toRadians(28.0)
                val arrow = Path().apply {
                    moveTo(p2.x, p2.y)
                    lineTo(
                        (p2.x - head * cos(ang - spread)).toFloat(),
                        (p2.y - head * sin(ang - spread)).toFloat()
                    )
                    lineTo(
                        (p2.x - head * cos(ang + spread)).toFloat(),
                        (p2.y - head * sin(ang + spread)).toFloat()
                    )
                    close()
                }
                drawPath(arrow, color = primary.copy(alpha = fade * 0.95f))

                val slideT = (t / 0.65f).coerceIn(0f, 1f)
                val cur = Offset(p1.x + (p2.x - p1.x) * slideT, p1.y + (p2.y - p1.y) * slideT)
                drawCircle(color = secondary.copy(alpha = fade * 0.4f), radius = 16.dp.toPx(), center = cur)
                drawCircle(color = Color.White.copy(alpha = fade), radius = 6.dp.toPx(), center = cur)
            }
        }

        // Expanding Tap Ring Mirror
        if (hud.isHudVisible && hud.tapRippleEnabled && hud.latestRipple != null && rippleProgress.value < 0.99f) {
            val ripple = hud.latestRipple
            Canvas(modifier = Modifier.fillMaxSize()) {
                val t = rippleProgress.value
                val rx = ripple.x.toFloat().coerceIn(24f, size.width - 24f)
                val ry = ripple.y.toFloat().coerceIn(24f, size.height - 24f)
                val ringRadius = (12.dp + 44.dp * t).toPx()
                val dotRadius = (9.dp * (1f - t * 0.35f)).toPx()
                drawCircle(
                    color = primary.copy(alpha = 1f - t),
                    radius = ringRadius,
                    center = Offset(rx, ry),
                    style = Stroke(width = 3.dp.toPx())
                )
                drawCircle(
                    color = secondary.copy(alpha = (1f - t) * 0.9f),
                    radius = dotRadius,
                    center = Offset(rx, ry)
                )
            }
        }

        // Persistent Cursor Dot + Coordinate Tag Mirror
        val ptr = hud.latestPointer
        if (hud.isHudVisible && hud.tapRippleEnabled && ptr != null && pointerAlpha.value > 0.02f) {
            val fade = pointerAlpha.value
            Canvas(modifier = Modifier.fillMaxSize()) {
                val px = ptr.x.toFloat().coerceIn(16f, size.width - 16f)
                val py = ptr.y.toFloat().coerceIn(16f, size.height - 16f)
                drawCircle(
                    color = secondary.copy(alpha = fade * 0.35f),
                    radius = 16.dp.toPx(),
                    center = Offset(px, py)
                )
                drawCircle(
                    color = primary.copy(alpha = fade),
                    radius = 7.dp.toPx(),
                    center = Offset(px, py)
                )
                val arm = 12.dp.toPx()
                drawLine(
                    color = Color.White.copy(alpha = fade),
                    start = Offset(px - arm, py),
                    end = Offset(px + arm, py),
                    strokeWidth = 2.dp.toPx()
                )
                drawLine(
                    color = Color.White.copy(alpha = fade),
                    start = Offset(px, py - arm),
                    end = Offset(px, py + arm),
                    strokeWidth = 2.dp.toPx()
                )
            }
            val labelText = ptr.label.ifBlank { "(${ptr.x},${ptr.y})" }
            val tagX = (ptr.x + with(density) { 14.dp.toPx().toInt() }).coerceAtLeast(12)
            val tagY = (ptr.y - with(density) { 26.dp.toPx().toInt() }).coerceAtLeast(24)
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = ObsidianBg.copy(alpha = 0.9f * fade),
                border = BorderStroke(1.dp, secondary.copy(alpha = fade)),
                modifier = Modifier.offset { IntOffset(tagX, tagY) }
            ) {
                Text(
                    text = labelText,
                    style = MaterialTheme.typography.labelSmall,
                    color = secondary.copy(alpha = fade),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        // Compact Tiny Status Dot + 48dp Accessible Stop Button (shrunk from wide pill)
        AnimatedVisibility(
            visible = (hud.agentActive || hud.previewActive) && hud.liveBrainPillEnabled,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 6.dp, end = 12.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = ObsidianBg.copy(alpha = 0.90f),
                border = BorderStroke(1.5.dp, primary),
                shadowElevation = 8.dp
            ) {
                Row(
                    modifier = Modifier.padding(start = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(secondary.copy(alpha = pulseAlpha.value))
                    )
                    IconButton(
                        onClick = onStopHud,
                        modifier = Modifier.testTag("hud_pill_stop_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Stop active HUD",
                            tint = CoralVision,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        // Top-right audiometer listening circle mirror when system overlay is off
        LaunchedEffect(showInAppTopCircle, hud.topCircleMode) {
            if (showInAppTopCircle && hud.topCircleMode == TopCircleMode.DIM_IDLE) {
                kotlinx.coroutines.delay(10_000L)
                if (HudOverlayBus.state.value.topCircleMode == TopCircleMode.DIM_IDLE) {
                    HudOverlayBus.setTopCircleMode(TopCircleMode.HIDDEN)
                    HudOverlayBus.sendCommand(HudCommand.HIDE_TOP_CIRCLE)
                }
            }
        }
        val showTopRightDot = (hud.agentActive || hud.previewActive) && hud.liveBrainPillEnabled
        val isDarkListening = hud.topCircleMode == TopCircleMode.LISTENING
        val meterTick = infinite.animateFloat(
            initialValue = 0f,
            targetValue = 62.8318f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2400, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "audiometer_tick"
        )
        AnimatedVisibility(
            visible = showInAppTopCircle && hud.wakeWordEnabled && hud.topCircleMode != TopCircleMode.HIDDEN,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 6.dp, end = if (showTopRightDot) 84.dp else 12.dp)
        ) {
            val vLevel = hud.voiceLevel.coerceIn(0f, 1f)
            val speaking = isDarkListening && vLevel > 0.08f
            val jitterPx = if (speaking) with(density) { (1.8.dp.toPx() * vLevel) } else 0f
            val jx = if (speaking) (cos(meterTick.value * 4.2f) * jitterPx).toInt() else 0
            val jy = if (speaking) (sin(meterTick.value * 3.5f) * jitterPx).toInt() else 0

            Surface(
                onClick = { HudOverlayBus.toggleTopCircleMode() },
                shape = CircleShape,
                color = Color.Transparent,
                modifier = Modifier
                    .size(48.dp)
                    .alpha(if (isDarkListening) 1f else 0.36f)
                    .testTag("top_mic_circle_button")
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .offset { IntOffset(jx, jy) }
                ) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val baseR = 11.5.dp.toPx()
                    if (isDarkListening) {
                        val pulseR = baseR * (1f + 0.14f * vLevel)
                        val wavePhase = (meterTick.value * 0.45f) % 1f
                        val waveColor = if (speaking) LimeLocal else CyanPulse
                        drawCircle(
                            color = waveColor.copy(alpha = (1f - wavePhase) * if (speaking) 0.8f else 0.35f),
                            radius = pulseR + (9.dp.toPx() * (0.25f + vLevel) * wavePhase),
                            center = Offset(cx, cy),
                            style = Stroke(width = (if (speaking) 2.2 else 1.3).dp.toPx())
                        )
                        drawCircle(
                            color = ObsidianBg.copy(alpha = 0.95f),
                            radius = pulseR,
                            center = Offset(cx, cy)
                        )
                        drawCircle(
                            color = waveColor,
                            radius = pulseR,
                            center = Offset(cx, cy),
                            style = Stroke(width = (if (speaking) 2.2 else 1.7).dp.toPx())
                        )
                        val spacing = 4.2.dp.toPx()
                        val maxHalf = 5.5.dp.toPx()
                        val minHalf = 1.6.dp.toPx()
                        val harmonics = floatArrayOf(0.82f, 1.0f, 0.78f)
                        for (i in -1..1) {
                            val bx = cx + i * spacing
                            val wave = 0.5f + 0.5f * sin(meterTick.value * (1.8f + (i + 1) * 0.5f))
                            val ratio = if (speaking) {
                                (0.28f + vLevel * harmonics[i + 1] * (0.45f + 0.55f * wave)).coerceIn(0.2f, 1f)
                            } else {
                                0.22f + 0.12f * wave
                            }
                            val halfH = minHalf + (maxHalf - minHalf) * ratio
                            drawLine(
                                color = waveColor,
                                start = Offset(bx, cy - halfH),
                                end = Offset(bx, cy + halfH),
                                strokeWidth = 2.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }
                    } else {
                        val dimR = 10.dp.toPx()
                        drawCircle(color = Color(0x88334155), radius = dimR, center = Offset(cx, cy))
                        drawCircle(
                            color = Color(0xFF94A3B8),
                            radius = dimR,
                            center = Offset(cx, cy),
                            style = Stroke(width = 1.4.dp.toPx())
                        )
                        drawCircle(color = Color(0xFF94A3B8), radius = 3.5.dp.toPx(), center = Offset(cx, cy))
                    }
                }
            }
        }

        // Gemini-style Chhotu listening pill when wake-word is triggered
        AnimatedVisibility(
            visible = isGeminiVoice,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 86.dp, start = 20.dp, end = 20.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = ObsidianBg.copy(alpha = 0.95f),
                border = BorderStroke(1.5.dp, Color(0xFF4285F4)),
                shadowElevation = 10.dp
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "✦ Chhotu listening…",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = CyanPulse
                    )
                    Text(
                        text = hud.wakeTranscript.ifBlank { "Speak your task…" },
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Non-intrusive floating pop-up notice (shown without forcing app switch)
        val notice = hud.activeNotice
        LaunchedEffect(notice?.id) {
            if (notice != null) {
                kotlinx.coroutines.delay(if (notice.isError) 4800L else 3600L)
                HudOverlayBus.clearNotice(notice.id)
            }
        }
        AnimatedVisibility(
            visible = !isGeminiVoice && notice != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 86.dp, start = 20.dp, end = 20.dp)
        ) {
            if (notice != null) {
                Surface(
                    onClick = { HudOverlayBus.clearNotice(notice.id) },
                    shape = RoundedCornerShape(18.dp),
                    color = ObsidianBg.copy(alpha = 0.95f),
                    border = BorderStroke(1.5.dp, if (notice.isError) AmberWarn else LimeLocal),
                    shadowElevation = 10.dp,
                    modifier = Modifier.widthIn(max = 360.dp)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text(
                            text = notice.title,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (notice.isError) AmberWarn else CyanPulse
                        )
                        Text(
                            text = notice.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
