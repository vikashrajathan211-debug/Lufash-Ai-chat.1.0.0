package com.example.voice

import android.content.Context
import android.content.Intent
import android.media.AudioTrack
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID

private const val TAG = "VoiceController"

enum class VoiceEngineStatus(val label: String) {
    READY("Gemini TTS ready"),
    CONNECTING("Connecting to Gemini TTS…"),
    SPEAKING("Speaking"),
    PAUSED("Paused"),
    ERROR("Voice error")
}

data class DeviceVoiceOption(
    val name: String,
    val displayLabel: String,
    val localeTag: String,
    val looksFemale: Boolean
)

data class VoiceUiState(
    val isListening: Boolean = false,
    val isSynthesizing: Boolean = false,
    val isSpeaking: Boolean = false,
    val isPaused: Boolean = false,
    val speakingMessageId: String? = null,
    val partialTranscript: String = "",
    val finalTranscript: String = "",
    val amplitude: Float = 0f,
    val isRecognitionAvailable: Boolean = true,
    val isTtsReady: Boolean = true,
    val engineLabel: String = VoiceEngineType.GEMINI_TTS.displayLabel,
    val engineStatus: VoiceEngineStatus = VoiceEngineStatus.READY,
    val activeLanguageCode: String = "en-IN",
    val activeEmotion: VoiceEmotion = VoiceEmotion.WARM_CARING,
    val canReplay: Boolean = false,
    val playbackProgress: Float = 0f,
    val availableDeviceVoices: List<DeviceVoiceOption> = emptyList(),
    val activeDeviceVoiceLabel: String? = null,
    val error: String? = null
)

/**
 * Unified voice controller for CHAT LUFASH:
 * - Microphone input via Android SpeechRecognizer (Hindi/Hinglish/Indian English).
 * - Expressive Indian female voice output via Google Gemini TTS (`gemini-3.1-flash-tts-preview`)
 *   through Firebase AI Logic + App Check, streamed into low-latency AudioTrack PCM playback.
 * - Full Play / Pause / Resume / Stop / Replay controls with zero overlapping speech.
 */
class VoiceController(private val appContext: Context) {

    private val _state = MutableStateFlow(
        VoiceUiState(isRecognitionAvailable = SpeechRecognizer.isRecognitionAvailable(appContext))
    )
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val geminiVoiceEngine = GeminiExpressiveVoiceEngine(appContext)

    private var speechRecognizer: SpeechRecognizer? = null
    private var onFinalResultCallback: ((String) -> Unit)? = null
    private var deviceTts: TextToSpeech? = null
    @Volatile
    private var deviceTtsReady: Boolean = false
    private var pendingDeviceSpeak: (() -> Unit)? = null

    private var playbackJob: Job? = null
    @Volatile
    private var activeTrack: AudioTrack? = null
    @Volatile
    private var pausedFlag: Boolean = false
    @Volatile
    private var activeSessionToken: String = ""

    // In-memory replay cache for the most recent reply (zero disk waste, instant replay)
    private var lastReplayPcm: ByteArray? = null
    private var lastReplaySampleRate: Int = 24000
    private var lastReplayMessageId: String? = null
    private var lastReplayLanguageCode: String = "en-IN"
    private var lastReplayEmotion: VoiceEmotion = VoiceEmotion.WARM_CARING

    private fun ensureDeviceTtsInitialized(onReady: (() -> Unit)? = null) {
        if (deviceTts != null && deviceTtsReady) {
            onReady?.invoke()
            return
        }
        if (onReady != null) pendingDeviceSpeak = onReady
        if (deviceTts != null) return
        try {
            deviceTts = TextToSpeech(appContext) { status ->
                deviceTtsReady = status == TextToSpeech.SUCCESS
                if (deviceTtsReady) {
                    deviceTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            _state.update {
                                it.copy(
                                    isSynthesizing = false,
                                    isSpeaking = true,
                                    isPaused = false,
                                    engineStatus = VoiceEngineStatus.SPEAKING,
                                    error = null
                                )
                            }
                        }

                        override fun onDone(utteranceId: String?) {
                            _state.update {
                                it.copy(
                                    isSynthesizing = false,
                                    isSpeaking = false,
                                    isPaused = false,
                                    speakingMessageId = null,
                                    engineStatus = VoiceEngineStatus.READY,
                                    playbackProgress = 1f
                                )
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            _state.update {
                                it.copy(
                                    isSynthesizing = false,
                                    isSpeaking = false,
                                    isPaused = false,
                                    speakingMessageId = null,
                                    engineStatus = VoiceEngineStatus.ERROR,
                                    error = "Device text-to-speech playback failed."
                                )
                            }
                        }
                    })
                    refreshInstalledDeviceVoices()
                    pendingDeviceSpeak?.invoke()
                    pendingDeviceSpeak = null
                } else {
                    pendingDeviceSpeak = null
                    _state.update {
                        it.copy(
                            isSynthesizing = false,
                            isSpeaking = false,
                            engineStatus = VoiceEngineStatus.ERROR,
                            error = "Android TextToSpeech is unavailable on this device."
                        )
                    }
                }
            }
        } catch (e: Exception) {
            pendingDeviceSpeak = null
            Log.e(TAG, "Failed to initialize Android TextToSpeech", e)
            _state.update {
                it.copy(
                    isSynthesizing = false,
                    isSpeaking = false,
                    engineStatus = VoiceEngineStatus.ERROR,
                    error = "Unable to initialize Android TextToSpeech."
                )
            }
        }
    }

    fun refreshInstalledDeviceVoices() {
        val tts = deviceTts ?: run {
            ensureDeviceTtsInitialized()
            return
        }
        val voices = try {
            tts.voices.orEmpty()
                .filter { v ->
                    val tag = v.locale?.toLanguageTag().orEmpty().lowercase()
                    tag.startsWith("en") || tag.startsWith("hi")
                }
                .sortedWith(compareByDescending<Voice> { isLikelyFemaleVoice(it) }.thenBy { it.locale?.toLanguageTag().orEmpty() }.thenBy { it.name })
                .take(24)
                .map { v ->
                    val femaleHint = isLikelyFemaleVoice(v)
                    val tag = v.locale?.toLanguageTag().orEmpty()
                    DeviceVoiceOption(
                        name = v.name,
                        displayLabel = buildString {
                            append(v.locale?.displayName?.ifBlank { tag } ?: tag)
                            if (femaleHint) append(" · Female tag")
                            if (v.isNetworkConnectionRequired) append(" · Online") else append(" · Offline")
                        },
                        localeTag = tag,
                        looksFemale = femaleHint
                    )
                }
        } catch (_: Exception) {
            emptyList()
        }
        _state.update { it.copy(availableDeviceVoices = voices) }
    }

    private fun isLikelyFemaleVoice(voice: Voice): Boolean {
        val nameLower = voice.name.lowercase()
        val features = voice.features.orEmpty().joinToString(" ").lowercase()
        return nameLower.contains("female") ||
            nameLower.contains("-f-") ||
            features.contains("female") ||
            nameLower.contains("hin-ind-x-hie") ||
            nameLower.contains("end-ind-x-end")
    }

    fun startListening(languageName: String = "English", onFinalResult: (String) -> Unit) {
        stopSpeaking()
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            _state.update {
                it.copy(
                    isRecognitionAvailable = false,
                    isListening = false,
                    error = "Speech recognition is not available on this device."
                )
            }
            return
        }

        onFinalResultCallback = onFinalResult
        _state.update {
            it.copy(
                isListening = true,
                partialTranscript = "",
                finalTranscript = "",
                error = null
            )
        }

        try {
            if (speechRecognizer == null) {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(appContext).apply {
                    setRecognitionListener(createListener())
                }
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeForLanguage(languageName).toLanguageTag())
            }
            speechRecognizer?.startListening(intent)
        } catch (e: Exception) {
            Log.e(TAG, "SpeechRecognizer startListening failed", e)
            _state.update {
                it.copy(
                    isListening = false,
                    amplitude = 0f,
                    error = e.localizedMessage ?: "Unable to start microphone."
                )
            }
        }
    }

    fun stopListening() {
        try {
            speechRecognizer?.stopListening()
        } catch (_: Exception) {
        }
        _state.update { it.copy(isListening = false, amplitude = 0f) }
    }

    fun cancelListening() {
        try {
            speechRecognizer?.cancel()
        } catch (_: Exception) {
        }
        _state.update { it.copy(isListening = false, partialTranscript = "", amplitude = 0f) }
    }

    /**
     * Speaks a response using either Google Gemini TTS (default cloud expressive Indian female voice)
     * or the installed Android TextToSpeech engine (supports offline playback, pitch, and installed voices).
     * Cancels any prior playback immediately to prevent overlapping audio.
     */
    fun speak(
        text: String,
        messageId: String? = null,
        languageName: String = "English",
        speechRate: Float = 1.0f,
        voicePitch: Float = 1.0f,
        preferFemaleVoice: Boolean = true,
        useDeviceTts: Boolean = false,
        selectedDeviceVoiceName: String = ""
    ) {
        val prepared = SpeechTextNormalizer.prepareForSpeech(
            rawText = text,
            preferredLanguageSetting = languageName
        )
        if (prepared.chunks.isEmpty()) return

        stopSpeaking(preserveReplay = false)
        val sessionToken = UUID.randomUUID().toString()
        activeSessionToken = sessionToken
        pausedFlag = false

        if (useDeviceTts) {
            speakWithDeviceTts(
                text = prepared.chunks.joinToString(" "),
                messageId = messageId,
                locale = localeForLanguage(languageName),
                speechRate = speechRate.coerceIn(0.6f, 1.8f),
                voicePitch = voicePitch.coerceIn(0.6f, 1.5f),
                preferFemaleVoice = preferFemaleVoice,
                selectedVoiceName = selectedDeviceVoiceName
            )
            return
        }

        _state.update {
            it.copy(
                isSynthesizing = true,
                isSpeaking = false,
                isPaused = false,
                speakingMessageId = messageId,
                engineLabel = VoiceEngineType.GEMINI_TTS.displayLabel,
                engineStatus = VoiceEngineStatus.CONNECTING,
                activeLanguageCode = prepared.detectedLanguage.languageCode,
                activeEmotion = prepared.emotion,
                activeDeviceVoiceLabel = null,
                playbackProgress = 0f,
                error = null
            )
        }

        val replayOut = ByteArrayOutputStream()
        var chosenSampleRate = 24000
        var localTrack: AudioTrack? = null

        playbackJob = scope.launch {
            try {
                for ((index, chunk) in prepared.chunks.withIndex()) {
                    if (activeSessionToken != sessionToken) break

                    geminiVoiceEngine.streamSynthesizeChunk(
                        chunkText = chunk,
                        language = prepared.detectedLanguage,
                        emotion = prepared.emotion,
                        speechRate = speechRate.coerceIn(0.7f, 1.5f)
                    ) { audioChunk ->
                        if (activeSessionToken != sessionToken) return@streamSynthesizeChunk

                        if (localTrack == null) {
                            chosenSampleRate = audioChunk.sampleRate
                            localTrack = geminiVoiceEngine.createAudioTrack(chosenSampleRate).also { t ->
                                activeTrack = t
                                t.play()
                            }
                            _state.update { st ->
                                if (activeSessionToken == sessionToken) {
                                    st.copy(
                                        isSynthesizing = false,
                                        isSpeaking = !pausedFlag,
                                        isPaused = pausedFlag,
                                        engineStatus = if (pausedFlag) VoiceEngineStatus.PAUSED else VoiceEngineStatus.SPEAKING
                                    )
                                } else st
                            }
                        }

                        localTrack.let { track ->
                            geminiVoiceEngine.writeChunkWithPauseSupport(
                                track = track,
                                bytes = audioChunk.pcmBytes,
                                isPausedCheck = { pausedFlag },
                                isCancelledCheck = { activeSessionToken != sessionToken },
                                replayBuffer = replayOut
                            )
                        }
                    }

                    if (activeSessionToken == sessionToken) {
                        val progress = (index + 1).toFloat() / prepared.chunks.size.toFloat()
                        _state.update { it.copy(playbackProgress = progress) }
                    }
                }

                if (activeSessionToken == sessionToken) {
                    val savedBytes = replayOut.toByteArray()
                    if (savedBytes.isNotEmpty()) {
                        lastReplayPcm = savedBytes
                        lastReplaySampleRate = chosenSampleRate
                        lastReplayMessageId = messageId
                        lastReplayLanguageCode = prepared.detectedLanguage.languageCode
                        lastReplayEmotion = prepared.emotion
                    }
                    _state.update {
                        it.copy(
                            isSynthesizing = false,
                            isSpeaking = false,
                            isPaused = false,
                            speakingMessageId = null,
                            engineStatus = VoiceEngineStatus.READY,
                            canReplay = savedBytes.isNotEmpty(),
                            playbackProgress = 1f
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Gemini TTS playback failed", e)
                if (activeSessionToken == sessionToken) {
                    _state.update {
                        it.copy(
                            isSynthesizing = false,
                            isSpeaking = false,
                            isPaused = false,
                            speakingMessageId = null,
                            engineStatus = VoiceEngineStatus.ERROR,
                            error = e.message ?: "Gemini TTS playback failed."
                        )
                    }
                }
            } finally {
                releaseTrack(localTrack)
                if (activeTrack === localTrack) activeTrack = null
            }
        }
    }

    private fun speakWithDeviceTts(
        text: String,
        messageId: String?,
        locale: Locale,
        speechRate: Float,
        voicePitch: Float,
        preferFemaleVoice: Boolean,
        selectedVoiceName: String
    ) {
        _state.update {
            it.copy(
                isSynthesizing = true,
                isSpeaking = false,
                isPaused = false,
                speakingMessageId = messageId,
                engineLabel = "Device Android TTS",
                engineStatus = VoiceEngineStatus.CONNECTING,
                activeLanguageCode = locale.toLanguageTag(),
                error = null
            )
        }
        ensureDeviceTtsInitialized {
            val tts = deviceTts ?: return@ensureDeviceTtsInitialized
            try {
                val langStatus = tts.setLanguage(locale)
                if (langStatus == TextToSpeech.LANG_MISSING_DATA || langStatus == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.setLanguage(Locale.forLanguageTag("en-IN"))
                }
                val installed = tts.voices.orEmpty()
                val explicit = selectedVoiceName.takeIf { it.isNotBlank() }?.let { name ->
                    installed.firstOrNull { it.name == name }
                }
                val chosen = explicit ?: installed
                    .filter { v -> v.locale?.language.equals(locale.language, ignoreCase = true) }
                    .let { matching ->
                        if (preferFemaleVoice) matching.firstOrNull { isLikelyFemaleVoice(it) } ?: matching.firstOrNull()
                        else matching.firstOrNull()
                    }
                if (chosen != null) {
                    tts.voice = chosen
                }
                tts.setSpeechRate(speechRate)
                tts.setPitch(voicePitch)
                val label = chosen?.let { v ->
                    "${v.locale?.toLanguageTag().orEmpty()}${if (isLikelyFemaleVoice(v)) " (female-tagged)" else " (engine default)"}"
                } ?: "Default device voice"
                _state.update { it.copy(activeDeviceVoiceLabel = label) }
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, messageId ?: UUID.randomUUID().toString())
            } catch (e: Exception) {
                Log.e(TAG, "Device TTS speak failed", e)
                _state.update {
                    it.copy(
                        isSynthesizing = false,
                        isSpeaking = false,
                        speakingMessageId = null,
                        engineStatus = VoiceEngineStatus.ERROR,
                        error = e.localizedMessage ?: "Device TTS failed."
                    )
                }
            }
        }
    }

    fun testVoice(
        languageName: String = "Hinglish",
        speechRate: Float = 1.0f,
        voicePitch: Float = 1.0f,
        preferFemaleVoice: Boolean = true,
        useDeviceTts: Boolean = false,
        selectedDeviceVoiceName: String = ""
    ) {
        val sample = SpeechTextNormalizer.TEST_SENTENCES[languageName]
            ?: SpeechTextNormalizer.TEST_SENTENCES.getValue("Hinglish")
        speak(
            text = sample,
            messageId = "voice_test_$languageName",
            languageName = languageName,
            speechRate = speechRate,
            voicePitch = voicePitch,
            preferFemaleVoice = preferFemaleVoice,
            useDeviceTts = useDeviceTts,
            selectedDeviceVoiceName = selectedDeviceVoiceName
        )
    }

    fun replayLast() {
        val bytes = lastReplayPcm ?: return
        if (bytes.isEmpty()) return

        stopSpeaking(preserveReplay = true)
        val sessionToken = UUID.randomUUID().toString()
        activeSessionToken = sessionToken
        pausedFlag = false

        _state.update {
            it.copy(
                isSynthesizing = false,
                isSpeaking = true,
                isPaused = false,
                speakingMessageId = lastReplayMessageId,
                activeLanguageCode = lastReplayLanguageCode,
                activeEmotion = lastReplayEmotion,
                engineStatus = VoiceEngineStatus.SPEAKING,
                playbackProgress = 0f,
                error = null
            )
        }

        var localTrack: AudioTrack? = null
        playbackJob = scope.launch {
            try {
                val track = geminiVoiceEngine.createAudioTrack(lastReplaySampleRate)
                localTrack = track
                activeTrack = track
                track.play()
                geminiVoiceEngine.writeChunkWithPauseSupport(
                    track = track,
                    bytes = bytes,
                    isPausedCheck = { pausedFlag },
                    isCancelledCheck = { activeSessionToken != sessionToken },
                    replayBuffer = null
                )
                if (activeSessionToken == sessionToken) {
                    _state.update {
                        it.copy(
                            isSpeaking = false,
                            isPaused = false,
                            speakingMessageId = null,
                            engineStatus = VoiceEngineStatus.READY,
                            playbackProgress = 1f
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (activeSessionToken == sessionToken) {
                    _state.update {
                        it.copy(
                            isSpeaking = false,
                            isPaused = false,
                            speakingMessageId = null,
                            engineStatus = VoiceEngineStatus.ERROR,
                            error = e.message ?: "Replay failed."
                        )
                    }
                }
            } finally {
                releaseTrack(localTrack)
                if (activeTrack === localTrack) activeTrack = null
            }
        }
    }

    fun pauseSpeaking() {
        if (!_state.value.isSpeaking || _state.value.isPaused) return
        pausedFlag = true
        try {
            activeTrack?.pause()
        } catch (_: Exception) {
        }
        _state.update {
            it.copy(
                isSpeaking = false,
                isPaused = true,
                engineStatus = VoiceEngineStatus.PAUSED
            )
        }
    }

    fun resumeSpeaking() {
        if (!_state.value.isPaused) return
        pausedFlag = false
        try {
            activeTrack?.play()
        } catch (_: Exception) {
        }
        _state.update {
            it.copy(
                isSpeaking = true,
                isPaused = false,
                engineStatus = VoiceEngineStatus.SPEAKING,
                error = null
            )
        }
    }

    fun stopSpeaking(preserveReplay: Boolean = true) {
        activeSessionToken = ""
        pausedFlag = false
        pendingDeviceSpeak = null
        playbackJob?.cancel()
        playbackJob = null
        try {
            deviceTts?.stop()
        } catch (_: Exception) {
        }
        releaseTrack(activeTrack)
        activeTrack = null
        if (!preserveReplay) {
            lastReplayPcm = null
        }
        _state.update {
            it.copy(
                isSynthesizing = false,
                isSpeaking = false,
                isPaused = false,
                speakingMessageId = null,
                engineStatus = VoiceEngineStatus.READY,
                canReplay = preserveReplay && (lastReplayPcm?.isNotEmpty() == true),
                playbackProgress = 0f
            )
        }
    }

    fun clearError() {
        _state.update {
            it.copy(
                error = null,
                engineStatus = if (it.isSpeaking) VoiceEngineStatus.SPEAKING else VoiceEngineStatus.READY
            )
        }
    }

    fun release() {
        stopSpeaking(preserveReplay = false)
        try {
            deviceTts?.shutdown()
        } catch (_: Exception) {
        }
        deviceTts = null
        deviceTtsReady = false
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
        scope.cancel()
    }

    private fun releaseTrack(track: AudioTrack?) {
        if (track == null) return
        try {
            track.pause()
            track.flush()
            track.stop()
            track.release()
        } catch (_: Exception) {
        }
    }

    private fun createListener() = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            _state.update { it.copy(isListening = true, error = null) }
        }

        override fun onBeginningOfSpeech() {}

        override fun onRmsChanged(rmsdB: Float) {
            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            _state.update { it.copy(amplitude = normalized) }
        }

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            _state.update { it.copy(isListening = false, amplitude = 0f) }
        }

        override fun onError(error: Int) {
            val msg = when (error) {
                SpeechRecognizer.ERROR_AUDIO -> "Audio recording error."
                SpeechRecognizer.ERROR_CLIENT -> null
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network error during voice recognition."
                SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that. Tap mic to try again."
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Voice recognizer is busy. Please retry."
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected."
                else -> "Voice recognition failed."
            }
            _state.update { it.copy(isListening = false, amplitude = 0f, error = msg) }
        }

        override fun onResults(results: Bundle?) {
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            _state.update {
                it.copy(
                    isListening = false,
                    amplitude = 0f,
                    finalTranscript = text,
                    partialTranscript = text,
                    error = if (text.isBlank()) "Didn't catch that." else null
                )
            }
            if (text.isNotBlank()) {
                onFinalResultCallback?.invoke(text)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                .orEmpty()
            if (partial.isNotBlank()) {
                _state.update { it.copy(partialTranscript = partial) }
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    internal fun localeForLanguage(languageName: String): Locale = when (languageName) {
        "Spanish" -> Locale.forLanguageTag("es-ES")
        "French" -> Locale.FRENCH
        "German" -> Locale.GERMAN
        "Hindi" -> Locale.forLanguageTag("hi-IN")
        "Hinglish" -> Locale.forLanguageTag("en-IN")
        "Japanese" -> Locale.JAPANESE
        "Portuguese" -> Locale.forLanguageTag("pt-BR")
        "Arabic" -> Locale.forLanguageTag("ar-SA")
        else -> Locale.forLanguageTag("en-IN")
    }
}
