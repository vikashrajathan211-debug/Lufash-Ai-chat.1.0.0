package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.BluetoothAudio
import androidx.compose.material.icons.outlined.CallEnd
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Headset
import androidx.compose.material.icons.outlined.Hearing
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.LufashLogo
import com.example.voice.live.AudioRouteType
import com.example.voice.live.LiveVoiceUiState
import com.example.voice.live.VoiceConnectionState
import java.util.Locale

private val LiveBgTop = Color(0xFF070B1E)
private val LiveBgMid = Color(0xFF13153A)
private val LiveBgBottom = Color(0xFF21113F)
private val GlassFill = Color(0x26FFFFFF)
private val GlassBorder = Color(0x38FFFFFF)
private val OrbBlue = Color(0xFF38BDF8)
private val OrbIndigo = Color(0xFF6366F1)
private val OrbViolet = Color(0xFFA855F7)
private val TextLight = Color(0xFFF4F6FF)
private val TextMuted = Color(0xFFB8C0E0)

@Composable
fun LiveVoiceScreen(
    uiState: LiveVoiceUiState,
    modeLabel: String,
    onStartConversation: () -> Unit,
    onEndConversation: () -> Unit,
    onToggleMute: () -> Unit,
    onInterrupt: () -> Unit,
    onRetry: () -> Unit,
    onSelectAudioRoute: (AudioRouteType) -> Unit,
    onRequestMicPermission: () -> Unit,
    onOpenVoiceSettings: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler {
        if (uiState.isSessionActive) {
            onEndConversation()
        }
        onBack()
    }

    val effectiveStatus = when {
        !uiState.isMicPermissionGranted && uiState.connectionState == VoiceConnectionState.IDLE ->
            VoiceConnectionState.PERMISSION_REQUIRED
        !uiState.isBackendConfigured && uiState.connectionState == VoiceConnectionState.IDLE ->
            VoiceConnectionState.IDLE
        uiState.connectionState == VoiceConnectionState.SPEAKING && !uiState.isAudioPlaying ->
            VoiceConnectionState.THINKING
        uiState.connectionState == VoiceConnectionState.LISTENING && (!uiState.isMicPermissionGranted || uiState.isMuted) ->
            VoiceConnectionState.CONNECTED
        else -> uiState.connectionState
    }

    val isOrbListening = effectiveStatus == VoiceConnectionState.LISTENING && uiState.isMicPermissionGranted && !uiState.isMuted
    val isOrbSpeaking = effectiveStatus == VoiceConnectionState.SPEAKING && uiState.isAudioPlaying
    val isOrbConnecting = effectiveStatus == VoiceConnectionState.CONNECTING || effectiveStatus == VoiceConnectionState.RECONNECTING
    val isOrbThinking = effectiveStatus == VoiceConnectionState.THINKING

    val transition = rememberInfiniteTransition(label = "live_voice_orb")
    val pulse by transition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isOrbSpeaking) 680 else 1400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_pulse"
    )
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 6000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_phase"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(LiveBgTop, LiveBgMid, LiveBgBottom)
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Soft ambient liquid-glass glow layers
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(OrbBlue.copy(alpha = 0.16f), Color.Transparent),
                    center = Offset(size.width * 0.15f, size.height * 0.18f),
                    radius = size.minDimension * 0.65f
                ),
                center = Offset(size.width * 0.15f, size.height * 0.18f),
                radius = size.minDimension * 0.65f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(OrbViolet.copy(alpha = 0.22f), Color.Transparent),
                    center = Offset(size.width * 0.85f, size.height * 0.72f),
                    radius = size.minDimension * 0.72f
                ),
                center = Offset(size.width * 0.85f, size.height * 0.72f),
                radius = size.minDimension * 0.72f
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp)
                .align(Alignment.Center)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(
                    onClick = {
                        if (uiState.isSessionActive) onEndConversation()
                        onBack()
                    },
                    modifier = Modifier.testTag("live_voice_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = stringResource(R.string.cd_back),
                        tint = TextLight
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    LufashLogo(size = 26.dp, showBorder = true)
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(horizontalAlignment = Alignment.Start) {
                        Text(
                            text = "CHAT LUFASH",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = TextLight
                        )
                        Text(
                            text = if (uiState.isSessionActive) formatTimer(uiState.sessionDurationSeconds) else modeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = TextMuted
                        )
                    }
                }

                IconButton(
                    onClick = onOpenVoiceSettings,
                    modifier = Modifier.testTag("live_voice_settings_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = stringResource(R.string.live_voice_settings_title),
                        tint = TextLight
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Preset + Audio Route pills
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GlassChip(
                    label = "${uiState.settings.selectedVoice.displayName} · ${uiState.settings.selectedVoice.id}",
                    icon = Icons.Outlined.GraphicEq,
                    selected = true,
                    onClick = onOpenVoiceSettings
                )
                GlassChip(
                    label = uiState.settings.language.displayName,
                    icon = null,
                    selected = false,
                    onClick = onOpenVoiceSettings
                )
                if (uiState.availableAudioRoutes.isNotEmpty()) {
                    uiState.availableAudioRoutes.forEach { route ->
                        val icon = when (route) {
                            AudioRouteType.SPEAKER -> Icons.Outlined.VolumeUp
                            AudioRouteType.EARPIECE -> Icons.Outlined.Hearing
                            AudioRouteType.BLUETOOTH -> Icons.Outlined.BluetoothAudio
                            AudioRouteType.WIRED -> Icons.Outlined.Headset
                        }
                        GlassChip(
                            label = route.label,
                            icon = icon,
                            selected = uiState.activeAudioRoute == route,
                            onClick = { onSelectAudioRoute(route) }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            // Central AI Orb (reflects strictly actual Live Voice state)
            Box(
                modifier = Modifier.size(240.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val baseR = size.minDimension * 0.34f
                    val animatedScale = when {
                        isOrbSpeaking -> pulse * 1.06f
                        isOrbListening -> pulse * 1.02f
                        isOrbThinking || isOrbConnecting -> pulse
                        else -> 0.96f
                    }
                    val radius = baseR * animatedScale

                    // Outer glass ring
                    drawCircle(
                        color = OrbBlue.copy(alpha = if (isOrbListening || isOrbSpeaking) 0.28f else 0.14f),
                        radius = radius * 1.48f,
                        center = center
                    )
                    drawCircle(
                        brush = Brush.sweepGradient(
                            colors = listOf(OrbBlue, OrbIndigo, OrbViolet, OrbBlue)
                        ),
                        radius = radius * 1.18f,
                        center = center,
                        style = Stroke(width = if (isOrbConnecting || isOrbThinking) 4.dp.toPx() else 2.dp.toPx()),
                        alpha = if (isOrbConnecting || isOrbThinking || isOrbSpeaking || isOrbListening) 0.72f else 0.25f
                    )

                    // Core liquid-glass sphere
                    val coreColors = when {
                        effectiveStatus == VoiceConnectionState.ERROR -> listOf(Color(0xFFFCA5A5), Color(0xFFDC2626), Color(0xFF450A0A))
                        isOrbSpeaking -> listOf(Color(0xFFE0F2FE), OrbBlue, OrbViolet)
                        isOrbListening -> listOf(Color(0xFFBAE6FD), OrbIndigo, Color(0xFF3B0764))
                        isOrbThinking || isOrbConnecting -> listOf(Color(0xFFDDD6FE), OrbIndigo, Color(0xFF1E1B4B))
                        else -> listOf(Color(0xFF93C5FD), Color(0xFF3730A3), Color(0xFF1E1B4B))
                    }
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = coreColors,
                            center = Offset(
                                center.x + (radius * 0.22f * kotlin.math.cos(Math.toRadians(phase.toDouble())).toFloat()),
                                center.y + (radius * 0.18f * kotlin.math.sin(Math.toRadians(phase.toDouble())).toFloat())
                            ),
                            radius = radius * 1.25f
                        ),
                        radius = radius,
                        center = center
                    )
                }

                when {
                    isOrbConnecting -> CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(36.dp)
                    )
                    isOrbSpeaking -> LiveWaveformBars(active = true, color = Color(0xFF0A0F2C), barCount = 7)
                    isOrbListening -> LiveWaveformBars(active = true, color = Color.White, barCount = 5)
                    isOrbThinking -> LiveWaveformBars(active = true, color = Color(0xFFE0E7FF), barCount = 3)
                    else -> Icon(
                        imageVector = if (uiState.isMicPermissionGranted) Icons.Outlined.PhoneInTalk else Icons.Outlined.MicOff,
                        contentDescription = effectiveStatus.label,
                        tint = Color.White.copy(alpha = 0.92f),
                        modifier = Modifier.size(36.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = effectiveStatus.label,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                color = TextLight,
                textAlign = TextAlign.Center
            )

            val subLabel = when {
                !uiState.isNetworkAvailable -> "No internet connection detected."
                uiState.activeModel != null && uiState.isSessionActive ->
                    "WebRTC · ${uiState.activeModel} · ${uiState.settings.selectedVoice.id}"
                !uiState.isBackendConfigured ->
                    "Set VOICE_BACKEND_URL to enable OpenAI Realtime WebRTC"
                uiState.isMuted && uiState.isSessionActive -> "Microphone muted"
                else -> "Real-time two-way audio with instant interruption"
            }
            Text(
                text = subLabel,
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp, start = 16.dp, end = 16.dp)
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Error or Setup Card
            AnimatedVisibility(
                visible = uiState.errorMessage != null || !uiState.isBackendConfigured || !uiState.isMicPermissionGranted,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Surface(
                    color = Color(0x331E1B4B),
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, GlassBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val message = when {
                            !uiState.isMicPermissionGranted ->
                                stringResource(R.string.voice_permission_needed)
                            uiState.errorMessage != null -> uiState.errorMessage
                            else -> stringResource(R.string.live_voice_backend_missing)
                        }
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (uiState.errorMessage != null) Color(0xFFFECACA) else TextLight,
                            textAlign = TextAlign.Center
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (!uiState.isMicPermissionGranted) {
                                Button(
                                    onClick = onRequestMicPermission,
                                    colors = ButtonDefaults.buttonColors(containerColor = OrbBlue, contentColor = Color(0xFF070B1E)),
                                    modifier = Modifier.testTag("live_voice_permission_button")
                                ) {
                                    Text("Allow Mic")
                                }
                            } else if (uiState.canRetry) {
                                Button(
                                    onClick = onRetry,
                                    colors = ButtonDefaults.buttonColors(containerColor = OrbIndigo, contentColor = Color.White),
                                    modifier = Modifier.testTag("live_voice_retry_button")
                                ) {
                                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.live_voice_retry))
                                }
                            }
                            if (!uiState.isBackendConfigured) {
                                OutlinedButton(
                                    onClick = onOpenVoiceSettings,
                                    border = BorderStroke(1.dp, GlassBorder),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TextLight)
                                ) {
                                    Text("Voice Settings")
                                }
                            }
                        }
                    }
                }
            }

            // Optional Live Captions Card
            if (uiState.settings.captionsEnabled && (uiState.assistantCaption.isNotBlank() || uiState.userCaption.isNotBlank())) {
                Surface(
                    color = GlassFill,
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, GlassBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (uiState.userCaption.isNotBlank()) {
                            Text(
                                text = "You: ${uiState.userCaption}",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextMuted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (uiState.assistantCaption.isNotBlank()) {
                            Text(
                                text = uiState.assistantCaption,
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextLight,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.weight(0.6f))

            // Bottom Liquid-Glass Control Dock
            Surface(
                color = Color(0x2E0F172A),
                shape = RoundedCornerShape(36.dp),
                border = BorderStroke(1.dp, GlassBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!uiState.isSessionActive) {
                        Button(
                            onClick = {
                                if (!uiState.isMicPermissionGranted) onRequestMicPermission()
                                else onStartConversation()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = OrbBlue,
                                contentColor = Color(0xFF070B1E)
                            ),
                            shape = RoundedCornerShape(28.dp),
                            modifier = Modifier
                                .height(56.dp)
                                .fillMaxWidth(0.75f)
                                .testTag("live_voice_start_button")
                        ) {
                            Icon(Icons.Outlined.Mic, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.live_voice_start),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                            )
                        }
                    } else {
                        // Mute / Unmute
                        IconButton(
                            onClick = onToggleMute,
                            modifier = Modifier
                                .size(60.dp)
                                .clip(CircleShape)
                                .background(if (uiState.isMuted) Color(0xFF475569) else Color.White)
                                .testTag("live_voice_mute_button")
                        ) {
                            Icon(
                                imageVector = if (uiState.isMuted) Icons.Outlined.MicOff else Icons.Outlined.Mic,
                                contentDescription = stringResource(
                                    if (uiState.isMuted) R.string.live_voice_unmute else R.string.live_voice_mute
                                ),
                                tint = if (uiState.isMuted) Color.White else Color(0xFF070B1E),
                                modifier = Modifier.size(26.dp)
                            )
                        }

                        // Interrupt AI while speaking
                        if (uiState.isAudioPlaying) {
                            IconButton(
                                onClick = onInterrupt,
                                modifier = Modifier
                                    .size(60.dp)
                                    .clip(CircleShape)
                                    .background(OrbViolet.copy(alpha = 0.35f))
                                    .border(1.dp, OrbViolet, CircleShape)
                                    .testTag("live_voice_interrupt_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.StopCircle,
                                    contentDescription = stringResource(R.string.live_voice_interrupt),
                                    tint = Color.White,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }

                        // End conversation
                        IconButton(
                            onClick = onEndConversation,
                            modifier = Modifier
                                .size(60.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFEF4444).copy(alpha = 0.88f))
                                .testTag("live_voice_end_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CallEnd,
                                contentDescription = stringResource(R.string.live_voice_end),
                                tint = Color.White,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        color = if (selected) OrbIndigo.copy(alpha = 0.45f) else GlassFill,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, if (selected) OrbBlue.copy(alpha = 0.85f) else GlassBorder),
        modifier = Modifier
            .height(48.dp)
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = TextLight,
                    modifier = Modifier.size(16.dp)
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = TextLight,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun LiveWaveformBars(
    active: Boolean,
    color: Color,
    barCount: Int
) {
    val transition = rememberInfiniteTransition(label = "live_waveform")
    Row(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(barCount) { idx ->
            val factor by transition.animateFloat(
                initialValue = 0.25f,
                targetValue = 1.0f,
                animationSpec = infiniteRepeatable(
                    animation = tween(
                        durationMillis = 360 + (idx % 4) * 110,
                        delayMillis = idx * 55,
                        easing = FastOutSlowInEasing
                    ),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "bar_$idx"
            )
            Box(
                modifier = Modifier
                    .width(5.dp)
                    .height(40.dp * if (active) factor else 0.25f)
                    .clip(RoundedCornerShape(50))
                    .background(color)
            )
        }
    }
}

private fun formatTimer(totalSeconds: Long): String {
    val mins = totalSeconds / 60L
    val secs = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}
