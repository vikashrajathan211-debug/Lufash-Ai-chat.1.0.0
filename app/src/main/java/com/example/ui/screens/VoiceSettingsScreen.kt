package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.voice.live.AudioRouteType
import com.example.voice.live.LiveVoiceUiState
import com.example.voice.live.VoiceLanguage
import com.example.voice.live.VoicePreset

private val SettingsBgTop = Color(0xFF070B1E)
private val SettingsBgMid = Color(0xFF13153A)
private val SettingsBgBottom = Color(0xFF21113F)
private val SettingsGlassFill = Color(0x24FFFFFF)
private val SettingsGlassBorder = Color(0x36FFFFFF)
private val SettingsAccentBlue = Color(0xFF38BDF8)
private val SettingsAccentIndigo = Color(0xFF6366F1)
private val SettingsTextPrimary = Color(0xFFF4F6FF)
private val SettingsTextSecondary = Color(0xFFB8C0E0)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceSettingsScreen(
    uiState: LiveVoiceUiState,
    onBack: () -> Unit,
    onSelectVoice: (VoicePreset) -> Unit,
    onPreviewVoice: (VoicePreset) -> Unit,
    onSelectLanguage: (VoiceLanguage) -> Unit,
    onToggleCaptions: (Boolean) -> Unit,
    onSelectAudioRoute: (AudioRouteType) -> Unit,
    onRequestMicPermission: () -> Unit
) {
    BackHandler(onBack = onBack)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(SettingsBgTop, SettingsBgMid, SettingsBgBottom)
                )
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp)
                .align(Alignment.Center)
        ) {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.live_voice_settings_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = SettingsTextPrimary
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("voice_settings_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back),
                            tint = SettingsTextPrimary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    titleContentColor = SettingsTextPrimary,
                    navigationIconContentColor = SettingsTextPrimary
                ),
                modifier = Modifier.statusBarsPadding()
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    SectionLabel("Premium Voice Selection")
                    Text(
                        text = "Four distinct OpenAI Realtime voices. Preview fetches a real audio sample from your configured backend.",
                        style = MaterialTheme.typography.bodySmall,
                        color = SettingsTextSecondary,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                    if (uiState.previewStatusMessage != null || uiState.errorMessage != null) {
                        Surface(
                            color = Color(0x331E1B4B),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, SettingsGlassBorder),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp)
                        ) {
                            Text(
                                text = uiState.errorMessage ?: uiState.previewStatusMessage.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (uiState.errorMessage != null) Color(0xFFFECACA) else SettingsAccentBlue,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }

                items(VoicePreset.entries, key = { it.id }) { preset ->
                    val isSelected = uiState.settings.selectedVoice == preset
                    val isPreviewing = uiState.previewingVoiceId == preset.id
                    VoicePresetCard(
                        preset = preset,
                        selected = isSelected,
                        isPreviewing = isPreviewing,
                        onSelect = { onSelectVoice(preset) },
                        onPreview = { onPreviewVoice(preset) }
                    )
                }

                item {
                    Spacer(modifier = Modifier.height(6.dp))
                    SectionLabel("Language Preference")
                    GlassCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            VoiceLanguage.entries.forEach { lang ->
                                val selected = uiState.settings.language == lang
                                FilterChip(
                                    selected = selected,
                                    onClick = { onSelectLanguage(lang) },
                                    label = { Text(lang.displayName, style = MaterialTheme.typography.labelMedium) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = SettingsAccentIndigo.copy(alpha = 0.65f),
                                        selectedLabelColor = Color.White,
                                        labelColor = SettingsTextSecondary
                                    ),
                                    modifier = Modifier.testTag("voice_lang_${lang.code}_chip")
                                )
                            }
                        }
                        Text(
                            text = uiState.settings.language.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = SettingsTextSecondary
                        )
                    }
                }

                item {
                    SectionLabel("Captions & Audio Routing")
                    GlassCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.live_voice_captions_label),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = SettingsTextPrimary
                                )
                                Text(
                                    text = "Show live speech transcripts on screen during Live Voice",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SettingsTextSecondary
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Switch(
                                checked = uiState.settings.captionsEnabled,
                                onCheckedChange = onToggleCaptions,
                                modifier = Modifier.testTag("voice_captions_switch")
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Preferred audio device",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = SettingsTextPrimary
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            uiState.availableAudioRoutes.forEach { route ->
                                FilterChip(
                                    selected = uiState.settings.preferredAudioRoute == route,
                                    onClick = { onSelectAudioRoute(route) },
                                    label = { Text(route.label, style = MaterialTheme.typography.labelSmall) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = SettingsAccentIndigo.copy(alpha = 0.65f),
                                        selectedLabelColor = Color.White,
                                        labelColor = SettingsTextSecondary
                                    )
                                )
                            }
                        }
                    }
                }

                item {
                    SectionLabel("Permissions & Backend Status")
                    GlassCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = if (uiState.isMicPermissionGranted) Icons.Outlined.Mic else Icons.Outlined.MicOff,
                                    contentDescription = null,
                                    tint = if (uiState.isMicPermissionGranted) Color(0xFF4ADE80) else Color(0xFFFCA5A5)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = if (uiState.isMicPermissionGranted) "Microphone allowed" else "Microphone permission required",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = SettingsTextPrimary
                                    )
                                    Text(
                                        text = if (uiState.isBluetoothPermissionGranted) {
                                            "Bluetooth audio routing permitted"
                                        } else {
                                            "Grant Bluetooth permission for headset routing"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = SettingsTextSecondary
                                    )
                                }
                            }
                            if (!uiState.isMicPermissionGranted || !uiState.isBluetoothPermissionGranted) {
                                OutlinedButton(
                                    onClick = onRequestMicPermission,
                                    border = BorderStroke(1.dp, SettingsGlassBorder),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = SettingsTextPrimary)
                                ) {
                                    Text("Allow")
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (uiState.isBackendConfigured) Icons.Outlined.CloudDone else Icons.Outlined.CloudOff,
                                contentDescription = null,
                                tint = if (uiState.isBackendConfigured) Color(0xFF4ADE80) else Color(0xFFFBBF24)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = if (uiState.isBackendConfigured) {
                                        "Voice backend URL configured"
                                    } else {
                                        "Voice backend URL not configured"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = SettingsTextPrimary
                                )
                                Text(
                                    text = "Deploy backend/voice-session-server with OPENAI_API_KEY, PORT, and CHAT_LUFASH_AUTH_SECRET or FIREBASE_PROJECT_ID. Then set VOICE_BACKEND_URL in .env / Secrets.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SettingsTextSecondary
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun VoicePresetCard(
    preset: VoicePreset,
    selected: Boolean,
    isPreviewing: Boolean,
    onSelect: () -> Unit,
    onPreview: () -> Unit
) {
    Surface(
        color = if (selected) SettingsAccentIndigo.copy(alpha = 0.28f) else SettingsGlassFill,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) SettingsAccentBlue else SettingsGlassBorder
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("voice_card_${preset.id}")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = preset.displayName,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = SettingsTextPrimary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            color = Color(0x3338BDF8),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                text = preset.accentTag,
                                style = MaterialTheme.typography.labelSmall,
                                color = SettingsAccentBlue,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = preset.subtitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = SettingsAccentBlue
                    )
                }
                if (selected) {
                    Icon(
                        imageVector = Icons.Outlined.CheckCircle,
                        contentDescription = "Selected voice",
                        tint = SettingsAccentBlue,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Text(
                text = preset.description,
                style = MaterialTheme.typography.bodySmall,
                color = SettingsTextSecondary
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onPreview,
                    border = BorderStroke(1.dp, SettingsGlassBorder),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = SettingsTextPrimary),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("voice_preview_${preset.id}")
                ) {
                    Icon(
                        imageVector = if (isPreviewing) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (isPreviewing) "Stop" else "Preview")
                }

                Button(
                    onClick = onSelect,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (selected) SettingsAccentBlue else SettingsAccentIndigo,
                        contentColor = if (selected) Color(0xFF070B1E) else Color.White
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("voice_select_${preset.id}")
                ) {
                    Text(if (selected) "Selected" else "Select")
                }
            }
        }
    }
}

@Composable
private fun GlassCard(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Surface(
        color = SettingsGlassFill,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, SettingsGlassBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = SettingsTextPrimary,
        modifier = Modifier.padding(vertical = 4.dp)
    )
}
