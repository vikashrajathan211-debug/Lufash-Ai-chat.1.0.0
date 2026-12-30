package com.example.voice.live

/**
 * Genuinely distinct voices verified against OpenAI Realtime API (`gpt-realtime`).
 * OpenAI does not strictly lock gender metadata for every voice; descriptions state
 * perceived vocal character honestly without assigning duplicate IDs.
 */
enum class VoicePreset(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val description: String,
    val accentTag: String
) {
    FEMALE_NATURAL(
        id = "marin",
        displayName = "Female Natural",
        subtitle = "marin · Natural & Clear",
        description = "Clear, warm, natural-sounding female-leaning voice suited for everyday conversations.",
        accentTag = "Recommended"
    ),
    FEMALE_EXPRESSIVE(
        id = "coral",
        displayName = "Female Expressive",
        subtitle = "coral · Bright & Expressive",
        description = "Bright, warm, expressive voice that adapts naturally to conversational tone and emotion.",
        accentTag = "Expressive"
    ),
    MALE_NATURAL(
        id = "cedar",
        displayName = "Male Natural",
        subtitle = "cedar · Steady & Conversational",
        description = "Grounded, steady, natural male-leaning voice with smooth pacing for long discussions.",
        accentTag = "Natural"
    ),
    MALE_DEEP(
        id = "ash",
        displayName = "Male Deep",
        subtitle = "ash · Calm & Lower Register",
        description = "Clear, composed, lower-register voice for focused, calm back-and-forth conversations.",
        accentTag = "Deep"
    );

    companion object {
        fun fromId(raw: String?): VoicePreset =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: FEMALE_NATURAL
    }
}

enum class VoiceLanguage(
    val code: String,
    val displayName: String,
    val description: String
) {
    AUTO("auto", "Auto Detect", "Detects Hindi, Hinglish, or English automatically"),
    HINDI("hi", "Hindi", "Responds primarily in natural Hindi"),
    ENGLISH("en", "English", "Responds in clear conversational English");

    companion object {
        fun fromCode(raw: String?): VoiceLanguage =
            entries.firstOrNull { it.code.equals(raw?.trim(), ignoreCase = true) } ?: AUTO
    }
}

enum class AudioRouteType(val label: String) {
    SPEAKER("Speaker"),
    EARPIECE("Earpiece"),
    BLUETOOTH("Bluetooth"),
    WIRED("Wired Headset");

    companion object {
        fun fromName(raw: String?): AudioRouteType =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: SPEAKER
    }
}

enum class VoiceConnectionState(val label: String) {
    IDLE("Ready"),
    PERMISSION_REQUIRED("Microphone permission needed"),
    CONNECTING("Connecting…"),
    CONNECTED("Connected"),
    LISTENING("Listening"),
    THINKING("Thinking…"),
    SPEAKING("Speaking"),
    RECONNECTING("Reconnecting…"),
    INTERRUPTED("Interrupted"),
    ERROR("Connection error"),
    ENDED("Conversation ended")
}

data class LiveVoiceSettings(
    val selectedVoice: VoicePreset = VoicePreset.FEMALE_NATURAL,
    val language: VoiceLanguage = VoiceLanguage.AUTO,
    val captionsEnabled: Boolean = true,
    val preferredAudioRoute: AudioRouteType = AudioRouteType.SPEAKER
)

data class RealtimeSessionCredential(
    val ephemeralKey: String,
    val expiresAtEpochSeconds: Long,
    val model: String,
    val voiceId: String,
    val sdpUrl: String
)

data class LiveCaptionTurn(
    val id: String,
    val isUser: Boolean,
    val text: String
)

data class LiveVoiceUiState(
    val connectionState: VoiceConnectionState = VoiceConnectionState.IDLE,
    val settings: LiveVoiceSettings = LiveVoiceSettings(),
    val isMuted: Boolean = false,
    val isMicPermissionGranted: Boolean = false,
    val isBluetoothPermissionGranted: Boolean = false,
    val isBackendConfigured: Boolean = false,
    val isNetworkAvailable: Boolean = true,
    val isAudioPlaying: Boolean = false,
    val sessionDurationSeconds: Long = 0L,
    val activeAudioRoute: AudioRouteType = AudioRouteType.SPEAKER,
    val availableAudioRoutes: List<AudioRouteType> = listOf(AudioRouteType.SPEAKER, AudioRouteType.EARPIECE),
    val userCaption: String = "",
    val assistantCaption: String = "",
    val recentCaptions: List<LiveCaptionTurn> = emptyList(),
    val previewingVoiceId: String? = null,
    val previewStatusMessage: String? = null,
    val errorMessage: String? = null,
    val canRetry: Boolean = false,
    val activeModel: String? = null,
    val reconnectAttempt: Int = 0
) {
    val isSessionActive: Boolean
        get() = connectionState in setOf(
            VoiceConnectionState.CONNECTING,
            VoiceConnectionState.CONNECTED,
            VoiceConnectionState.LISTENING,
            VoiceConnectionState.THINKING,
            VoiceConnectionState.SPEAKING,
            VoiceConnectionState.RECONNECTING,
            VoiceConnectionState.INTERRUPTED
        )
}

sealed interface RealtimeEvent {
    data class SessionCreated(val sessionId: String?, val voice: String?) : RealtimeEvent
    data class SessionUpdated(val sessionId: String?, val voice: String?) : RealtimeEvent
    data class SpeechStarted(val itemId: String?, val audioStartMs: Long?) : RealtimeEvent
    data class SpeechStopped(val itemId: String?, val audioEndMs: Long?) : RealtimeEvent
    data class AudioBufferCommitted(val itemId: String?) : RealtimeEvent
    data class InputTranscriptCompleted(val itemId: String?, val transcript: String) : RealtimeEvent
    data class ResponseCreated(val responseId: String?) : RealtimeEvent
    data class OutputAudioDelta(val responseId: String?, val itemId: String?, val deltaBase64: String?) : RealtimeEvent
    data class OutputAudioTranscriptDelta(val responseId: String?, val delta: String) : RealtimeEvent
    data class OutputAudioTranscriptDone(val responseId: String?, val transcript: String) : RealtimeEvent
    data class ResponseDone(val responseId: String?, val status: String?) : RealtimeEvent
    data class ErrorEvent(val code: String?, val message: String) : RealtimeEvent
    data class UnknownEvent(val type: String) : RealtimeEvent
}
