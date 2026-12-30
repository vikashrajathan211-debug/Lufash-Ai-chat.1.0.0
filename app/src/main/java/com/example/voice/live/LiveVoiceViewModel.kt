package com.example.voice.live

import android.app.Application
import android.media.MediaPlayer
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.PreferencesManager
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "LiveVoiceViewModel"

class LiveVoiceViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val preferences = PreferencesManager(appContext)
    private val permissionManager = VoicePermissionManager(appContext)
    private val audioDeviceManager = AudioDeviceManager(appContext)
    private val repository = VoiceRepository()
    private val liveVoiceManager = LiveVoiceManager(
        appContext = appContext,
        repository = repository,
        permissionManager = permissionManager,
        audioDeviceManager = audioDeviceManager
    )

    private val _previewState = MutableStateFlow(PreviewInternalState())
    private val _uiState = MutableStateFlow(
        LiveVoiceUiState(
            isMicPermissionGranted = permissionManager.hasMicrophonePermission(),
            isBluetoothPermissionGranted = permissionManager.hasBluetoothConnectPermission(),
            isBackendConfigured = repository.isBackendConfigured()
        )
    )
    val uiState: StateFlow<LiveVoiceUiState> = _uiState.asStateFlow()

    private var previewPlayer: MediaPlayer? = null
    private var previewTempFile: File? = null

    private data class PreviewInternalState(
        val previewingVoiceId: String? = null,
        val previewStatusMessage: String? = null,
        val localError: String? = null
    )

    init {
        viewModelScope.launch {
            combine(
                preferences.liveVoiceSettings,
                liveVoiceManager.state,
                _previewState
            ) { savedSettings, managerState, preview ->
                val micOk = permissionManager.hasMicrophonePermission()
                val btOk = permissionManager.hasBluetoothConnectPermission()
                val effectiveState = if (!micOk && managerState.connectionState == VoiceConnectionState.LISTENING) {
                    VoiceConnectionState.PERMISSION_REQUIRED
                } else {
                    managerState.connectionState
                }
                LiveVoiceUiState(
                    connectionState = effectiveState,
                    settings = savedSettings,
                    isMuted = managerState.isMuted,
                    isMicPermissionGranted = micOk,
                    isBluetoothPermissionGranted = btOk,
                    isBackendConfigured = repository.isBackendConfigured(),
                    isNetworkAvailable = managerState.isNetworkAvailable,
                    isAudioPlaying = managerState.isAudioPlaying,
                    sessionDurationSeconds = managerState.sessionDurationSeconds,
                    activeAudioRoute = managerState.activeAudioRoute,
                    availableAudioRoutes = managerState.availableAudioRoutes,
                    userCaption = managerState.userCaption,
                    assistantCaption = managerState.assistantCaption,
                    recentCaptions = managerState.recentCaptions,
                    previewingVoiceId = preview.previewingVoiceId,
                    previewStatusMessage = preview.previewStatusMessage,
                    errorMessage = managerState.errorMessage ?: preview.localError,
                    canRetry = managerState.canRetry,
                    activeModel = managerState.activeModel,
                    reconnectAttempt = managerState.reconnectAttempt
                )
            }.collect { combined ->
                _uiState.value = combined
            }
        }
    }

    fun refreshPermissionsAndRoutes() {
        liveVoiceManager.refreshAudioRoutes()
        _uiState.update {
            it.copy(
                isMicPermissionGranted = permissionManager.hasMicrophonePermission(),
                isBluetoothPermissionGranted = permissionManager.hasBluetoothConnectPermission(),
                isBackendConfigured = repository.isBackendConfigured()
            )
        }
    }

    fun startLiveConversation(systemInstructions: String) {
        stopPreview()
        refreshPermissionsAndRoutes()
        val currentSettings = _uiState.value.settings
        liveVoiceManager.startConversation(
            settings = currentSettings,
            instructions = systemInstructions,
            firebaseIdTokenProvider = { fetchFirebaseIdTokenOrNull() }
        )
    }

    fun endConversation() {
        liveVoiceManager.endConversation()
    }

    fun toggleMute() {
        liveVoiceManager.setMuted(!_uiState.value.isMuted)
    }

    fun interruptResponse() {
        liveVoiceManager.interruptAiResponse()
    }

    fun retryConversation() {
        liveVoiceManager.retry()
    }

    fun selectAudioRoute(route: AudioRouteType) {
        liveVoiceManager.setAudioRoute(route)
        viewModelScope.launch {
            preferences.updateLiveAudioRoute(route)
        }
    }

    fun selectVoice(preset: VoicePreset) {
        viewModelScope.launch {
            preferences.updateLiveVoiceId(preset)
        }
    }

    fun selectLanguage(language: VoiceLanguage) {
        viewModelScope.launch {
            preferences.updateLiveVoiceLanguage(language)
        }
    }

    fun setCaptionsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferences.updateLiveCaptionsEnabled(enabled)
        }
    }

    fun clearPreviewMessage() {
        _previewState.update { it.copy(previewStatusMessage = null, localError = null) }
    }

    /**
     * Plays a real voice preview fetched from POST /voice/preview on the configured backend.
     * Never plays fake placeholder audio.
     */
    fun previewVoice(preset: VoicePreset) {
        if (_previewState.value.previewingVoiceId == preset.id) {
            stopPreview()
            return
        }
        stopPreview()
        if (!repository.isBackendConfigured()) {
            _previewState.update {
                it.copy(
                    previewingVoiceId = null,
                    previewStatusMessage = null,
                    localError = "Voice preview requires VOICE_BACKEND_URL pointing to your deployed voice-session-server."
                )
            }
            return
        }
        _previewState.update {
            it.copy(
                previewingVoiceId = preset.id,
                previewStatusMessage = "Loading real ${preset.id} sample…",
                localError = null
            )
        }
        val language = _uiState.value.settings.language
        viewModelScope.launch {
            try {
                val idToken = fetchFirebaseIdTokenOrNull()
                val audioBytes = repository.fetchVoicePreviewAudio(preset, language, idToken)
                playMp3Bytes(preset, audioBytes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Voice preview failed for ${preset.id}", e)
                _previewState.update {
                    it.copy(
                        previewingVoiceId = null,
                        previewStatusMessage = null,
                        localError = e.message ?: "Unable to preview ${preset.displayName}."
                    )
                }
            }
        }
    }

    private suspend fun playMp3Bytes(preset: VoicePreset, bytes: ByteArray) = withContext(Dispatchers.Main) {
        val tempFile = withContext(Dispatchers.IO) {
            File.createTempFile("voice_preview_${preset.id}_", ".mp3", appContext.cacheDir).apply {
                writeBytes(bytes)
            }
        }
        previewTempFile?.delete()
        previewTempFile = tempFile
        val player = MediaPlayer()
        previewPlayer = player
        try {
            player.setDataSource(tempFile.absolutePath)
            player.setOnCompletionListener {
                stopPreview()
            }
            player.setOnErrorListener { _, _, _ ->
                _previewState.update {
                    it.copy(
                        previewingVoiceId = null,
                        previewStatusMessage = null,
                        localError = "Failed playing preview audio for ${preset.displayName}."
                    )
                }
                stopPreview()
                true
            }
            player.prepare()
            player.start()
            _previewState.update {
                it.copy(
                    previewingVoiceId = preset.id,
                    previewStatusMessage = "Playing ${preset.displayName} (${preset.id})",
                    localError = null
                )
            }
        } catch (e: Exception) {
            stopPreview()
            _previewState.update {
                it.copy(localError = e.message ?: "Unable to play preview audio.")
            }
        }
    }

    fun stopPreview() {
        try {
            previewPlayer?.stop()
        } catch (_: Exception) {
        }
        try {
            previewPlayer?.release()
        } catch (_: Exception) {
        }
        previewPlayer = null
        try {
            previewTempFile?.delete()
        } catch (_: Exception) {
        }
        previewTempFile = null
        _previewState.update { it.copy(previewingVoiceId = null, previewStatusMessage = null) }
    }

    private suspend fun fetchFirebaseIdTokenOrNull(): String? {
        return try {
            val user = Firebase.auth.currentUser ?: return null
            user.getIdToken(false).await().token
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Unable to fetch Firebase ID token", e)
            null
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopPreview()
        liveVoiceManager.release()
    }
}
