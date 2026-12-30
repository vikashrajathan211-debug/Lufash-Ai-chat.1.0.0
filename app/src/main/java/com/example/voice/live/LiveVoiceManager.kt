package com.example.voice.live

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

private const val TAG = "LiveVoiceManager"
private const val DATA_CHANNEL_LABEL = "oai-events"
private const val MAX_RECONNECT_ATTEMPTS = 2

data class LiveVoiceEventState(
    val connectionState: VoiceConnectionState = VoiceConnectionState.IDLE,
    val isMuted: Boolean = false,
    val isAudioPlaying: Boolean = false,
    val isNetworkAvailable: Boolean = true,
    val sessionDurationSeconds: Long = 0L,
    val activeAudioRoute: AudioRouteType = AudioRouteType.SPEAKER,
    val availableAudioRoutes: List<AudioRouteType> = listOf(AudioRouteType.SPEAKER, AudioRouteType.EARPIECE),
    val userCaption: String = "",
    val assistantCaption: String = "",
    val recentCaptions: List<LiveCaptionTurn> = emptyList(),
    val activeModel: String? = null,
    val reconnectAttempt: Int = 0,
    val errorMessage: String? = null,
    val canRetry: Boolean = false
)

/**
 * Production-oriented WebRTC manager for real-time two-way voice conversations
 * with the OpenAI Realtime API via a secure backend-minted ephemeral credential.
 *
 * Manages:
 * - PeerConnectionFactory / PeerConnection / AudioSource / AudioTrack / DataChannel
 * - SDP offer/answer exchange
 * - Strict JSON Realtime event parsing & interruption (response.cancel + output_audio_buffer.clear)
 * - Live disconnect detection & bounded reconnect recovery
 * - Audio focus, speaker/earpiece/Bluetooth routing, and clean resource disposal
 */
class LiveVoiceManager(
    private val appContext: Context,
    private val repository: VoiceRepository,
    private val permissionManager: VoicePermissionManager,
    private val audioDeviceManager: AudioDeviceManager
) {
    private val _state = MutableStateFlow(
        LiveVoiceEventState(
            isNetworkAvailable = isNetworkConnected(),
            availableAudioRoutes = audioDeviceManager.getAvailableRoutes(
                permissionManager.hasBluetoothConnectPermission()
            )
        )
    )
    val state: StateFlow<LiveVoiceEventState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var peerConnectionFactory: PeerConnectionFactory? = null
    @Volatile
    private var peerConnection: PeerConnection? = null
    @Volatile
    private var audioSource: AudioSource? = null
    @Volatile
    private var localAudioTrack: AudioTrack? = null
    @Volatile
    private var dataChannel: DataChannel? = null

    private var activeJob: Job? = null
    private var timerJob: Job? = null
    private var reconnectJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var userRequestedStop: Boolean = false
    @Volatile
    private var lastSettings: LiveVoiceSettings = LiveVoiceSettings()
    @Volatile
    private var lastInstructions: String = ""
    @Volatile
    private var tokenProvider: (suspend () -> String?)? = null
    @Volatile
    private var currentSessionExpiresAtSec: Long = 0L

    private val assistantTranscriptBuffer = StringBuilder()

    init {
        registerNetworkCallback()
    }

    fun startConversation(
        settings: LiveVoiceSettings,
        instructions: String,
        firebaseIdTokenProvider: suspend () -> String?
    ) {
        if (!permissionManager.hasMicrophonePermission()) {
            _state.update {
                it.copy(
                    connectionState = VoiceConnectionState.PERMISSION_REQUIRED,
                    errorMessage = "Microphone permission is required to start Live Voice.",
                    canRetry = true,
                    isAudioPlaying = false
                )
            }
            return
        }

        if (!isNetworkConnected()) {
            _state.update {
                it.copy(
                    connectionState = VoiceConnectionState.ERROR,
                    isNetworkAvailable = false,
                    errorMessage = "No internet connection. Connect to Wi-Fi or mobile data and retry.",
                    canRetry = true,
                    isAudioPlaying = false
                )
            }
            return
        }

        if (!repository.isBackendConfigured()) {
            _state.update {
                it.copy(
                    connectionState = VoiceConnectionState.ERROR,
                    errorMessage = "OpenAI Realtime WebRTC backend is not configured. Deploy backend/voice-session-server and set VOICE_BACKEND_URL.",
                    canRetry = false,
                    isAudioPlaying = false
                )
            }
            return
        }

        lastSettings = settings
        lastInstructions = instructions
        tokenProvider = firebaseIdTokenProvider
        userRequestedStop = false
        assistantTranscriptBuffer.clear()

        teardownWebRtcOnly()
        activeJob?.cancel()
        reconnectJob?.cancel()

        val hasBt = permissionManager.hasBluetoothConnectPermission()
        val availableRoutes = audioDeviceManager.getAvailableRoutes(hasBt)
        val activeRoute = audioDeviceManager.activateVoiceSession(
            preferredRoute = settings.preferredAudioRoute,
            hasBluetoothPermission = hasBt,
            onFocusLost = {
                if (!_state.value.isMuted) {
                    setMuted(true)
                }
            }
        )

        _state.update {
            LiveVoiceEventState(
                connectionState = VoiceConnectionState.CONNECTING,
                isMuted = false,
                isAudioPlaying = false,
                isNetworkAvailable = true,
                sessionDurationSeconds = 0L,
                activeAudioRoute = activeRoute,
                availableAudioRoutes = availableRoutes,
                reconnectAttempt = 0
            )
        }

        activeJob = scope.launch {
            try {
                connectInternal(settings, instructions, firebaseIdTokenProvider)
            } catch (e: CancellationException) {
                throw e
            } catch (e: VoiceBackendException) {
                Log.e(TAG, "Live Voice backend/SDP failure", e)
                failSession(e.message ?: "Unable to connect Live Voice session.", canRetry = e !is VoiceBackendException.NotConfigured)
            } catch (e: Exception) {
                Log.e(TAG, "Live Voice WebRTC failure", e)
                failSession(e.message ?: "WebRTC connection failed. Please retry.", canRetry = true)
            }
        }
    }

    private suspend fun connectInternal(
        settings: LiveVoiceSettings,
        instructions: String,
        firebaseIdTokenProvider: suspend () -> String?
    ) {
        val idToken = firebaseIdTokenProvider()
        val credential = repository.requestRealtimeSession(
            voice = settings.selectedVoice,
            language = settings.language,
            instructions = instructions,
            firebaseIdToken = idToken
        )
        currentSessionExpiresAtSec = credential.expiresAtEpochSeconds

        _state.update { it.copy(activeModel = credential.model) }

        val factory = ensurePeerConnectionFactory()
        val iceServers = listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
        )
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }

        val pc = factory.createPeerConnection(rtcConfig, createPeerObserver())
            ?: throw IllegalStateException("Unable to initialize WebRTC PeerConnection.")
        peerConnection = pc

        val audioConstraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
        }
        val source = factory.createAudioSource(audioConstraints)
        audioSource = source
        val track = factory.createAudioTrack("lufash-mic-track", source).apply {
            setEnabled(!_state.value.isMuted)
        }
        localAudioTrack = track
        pc.addTrack(track, listOf("lufash-audio-stream"))

        val dcInit = DataChannel.Init().apply { ordered = true }
        val dc = pc.createDataChannel(DATA_CHANNEL_LABEL, dcInit)
        dataChannel = dc
        dc.registerObserver(createDataChannelObserver())

        val offer = createOffer(pc)
        setLocalDescription(pc, offer)
        waitForIceGatheringComplete(pc)

        val localSdp = pc.localDescription?.description ?: offer.description
        val answerSdp = repository.exchangeSdpOffer(credential, localSdp)
        setRemoteDescription(pc, SessionDescription(SessionDescription.Type.ANSWER, answerSdp))
    }

    fun setMuted(muted: Boolean) {
        localAudioTrack?.setEnabled(!muted)
        _state.update { st ->
            st.copy(
                isMuted = muted,
                connectionState = if (muted && st.connectionState == VoiceConnectionState.LISTENING) {
                    VoiceConnectionState.CONNECTED
                } else if (!muted && st.connectionState == VoiceConnectionState.CONNECTED && permissionManager.hasMicrophonePermission()) {
                    VoiceConnectionState.LISTENING
                } else {
                    st.connectionState
                }
            )
        }
    }

    fun setAudioRoute(route: AudioRouteType) {
        val hasBt = permissionManager.hasBluetoothConnectPermission()
        val applied = audioDeviceManager.applyRoute(route, hasBt)
        _state.update {
            it.copy(
                activeAudioRoute = applied,
                availableAudioRoutes = audioDeviceManager.getAvailableRoutes(hasBt)
            )
        }
    }

    fun refreshAudioRoutes() {
        val hasBt = permissionManager.hasBluetoothConnectPermission()
        _state.update {
            it.copy(availableAudioRoutes = audioDeviceManager.getAvailableRoutes(hasBt))
        }
    }

    /**
     * Immediately interrupts active AI speech and clears the Realtime output audio buffer.
     */
    fun interruptAiResponse() {
        sendDataChannelJson(RealtimeEventParser.buildCancelResponseEvent())
        sendDataChannelJson(RealtimeEventParser.buildClearOutputAudioBufferEvent())
        assistantTranscriptBuffer.clear()
        _state.update {
            it.copy(
                isAudioPlaying = false,
                connectionState = if (it.isMuted) VoiceConnectionState.CONNECTED else VoiceConnectionState.INTERRUPTED
            )
        }
    }

    fun retry() {
        val provider = tokenProvider ?: return
        startConversation(lastSettings, lastInstructions, provider)
    }

    fun endConversation() {
        userRequestedStop = true
        timerJob?.cancel()
        timerJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        activeJob?.cancel()
        activeJob = null
        teardownWebRtcOnly()
        audioDeviceManager.release()
        _state.update {
            it.copy(
                connectionState = VoiceConnectionState.ENDED,
                isAudioPlaying = false,
                reconnectAttempt = 0,
                errorMessage = null,
                canRetry = false
            )
        }
    }

    fun release() {
        userRequestedStop = true
        unregisterNetworkCallback()
        timerJob?.cancel()
        reconnectJob?.cancel()
        activeJob?.cancel()
        teardownWebRtcOnly()
        audioDeviceManager.release()
        try {
            peerConnectionFactory?.dispose()
        } catch (_: Exception) {
        }
        peerConnectionFactory = null
        scope.cancel()
    }

    private fun handleRealtimeEvent(event: RealtimeEvent) {
        when (event) {
            is RealtimeEvent.SessionCreated -> {
                _state.update {
                    it.copy(
                        connectionState = if (it.isMuted) VoiceConnectionState.CONNECTED else VoiceConnectionState.LISTENING,
                        reconnectAttempt = 0,
                        errorMessage = null
                    )
                }
                startSessionTimerIfNeeded()
                sendDataChannelJson(
                    RealtimeEventParser.buildSessionUpdateEvent(
                        voice = lastSettings.selectedVoice,
                        language = lastSettings.language,
                        instructions = lastInstructions
                    )
                )
            }
            is RealtimeEvent.SessionUpdated -> Unit
            is RealtimeEvent.SpeechStarted -> {
                val wasSpeaking = _state.value.isAudioPlaying || _state.value.connectionState == VoiceConnectionState.SPEAKING
                if (wasSpeaking) {
                    sendDataChannelJson(RealtimeEventParser.buildCancelResponseEvent())
                    sendDataChannelJson(RealtimeEventParser.buildClearOutputAudioBufferEvent())
                    assistantTranscriptBuffer.clear()
                }
                _state.update {
                    it.copy(
                        isAudioPlaying = false,
                        connectionState = if (permissionManager.hasMicrophonePermission() && !it.isMuted) {
                            VoiceConnectionState.LISTENING
                        } else {
                            VoiceConnectionState.CONNECTED
                        }
                    )
                }
            }
            is RealtimeEvent.SpeechStopped -> {
                _state.update {
                    it.copy(
                        connectionState = if (it.isAudioPlaying) VoiceConnectionState.SPEAKING else VoiceConnectionState.THINKING
                    )
                }
            }
            is RealtimeEvent.AudioBufferCommitted -> {
                _state.update { it.copy(connectionState = VoiceConnectionState.THINKING) }
            }
            is RealtimeEvent.InputTranscriptCompleted -> {
                if (event.transcript.isNotBlank()) {
                    appendCaptionTurn(isUser = true, text = event.transcript)
                    _state.update { it.copy(userCaption = event.transcript) }
                }
            }
            is RealtimeEvent.ResponseCreated -> {
                assistantTranscriptBuffer.clear()
                _state.update { it.copy(connectionState = VoiceConnectionState.THINKING, assistantCaption = "") }
            }
            is RealtimeEvent.OutputAudioDelta -> {
                _state.update { it.copy(isAudioPlaying = true, connectionState = VoiceConnectionState.SPEAKING) }
            }
            is RealtimeEvent.OutputAudioTranscriptDelta -> {
                if (event.delta.isNotEmpty()) {
                    assistantTranscriptBuffer.append(event.delta)
                    _state.update {
                        it.copy(
                            isAudioPlaying = true,
                            connectionState = VoiceConnectionState.SPEAKING,
                            assistantCaption = assistantTranscriptBuffer.toString()
                        )
                    }
                }
            }
            is RealtimeEvent.OutputAudioTranscriptDone -> {
                val full = event.transcript.ifBlank { assistantTranscriptBuffer.toString().trim() }
                if (full.isNotBlank()) {
                    appendCaptionTurn(isUser = false, text = full)
                    _state.update { it.copy(assistantCaption = full) }
                }
                assistantTranscriptBuffer.clear()
            }
            is RealtimeEvent.ResponseDone -> {
                _state.update { st ->
                    val nextState = when {
                        event.status == "cancelled" -> VoiceConnectionState.INTERRUPTED
                        permissionManager.hasMicrophonePermission() && !st.isMuted -> VoiceConnectionState.LISTENING
                        else -> VoiceConnectionState.CONNECTED
                    }
                    st.copy(isAudioPlaying = false, connectionState = nextState)
                }
            }
            is RealtimeEvent.ErrorEvent -> {
                Log.w(TAG, "Realtime API error code=${event.code} message=${event.message}")
                _state.update {
                    it.copy(
                        isAudioPlaying = false,
                        connectionState = VoiceConnectionState.ERROR,
                        errorMessage = event.message,
                        canRetry = true
                    )
                }
            }
            is RealtimeEvent.UnknownEvent -> Unit
        }
    }

    private fun appendCaptionTurn(isUser: Boolean, text: String) {
        _state.update { st ->
            val updated = (st.recentCaptions + LiveCaptionTurn(UUID.randomUUID().toString(), isUser, text)).takeLast(12)
            st.copy(recentCaptions = updated)
        }
    }

    private fun startSessionTimerIfNeeded() {
        if (timerJob?.isActive == true) return
        timerJob = scope.launch {
            while (!userRequestedStop) {
                delay(1000L)
                val st = _state.value.connectionState
                if (st in setOf(
                        VoiceConnectionState.CONNECTED,
                        VoiceConnectionState.LISTENING,
                        VoiceConnectionState.THINKING,
                        VoiceConnectionState.SPEAKING,
                        VoiceConnectionState.INTERRUPTED
                    )
                ) {
                    _state.update { it.copy(sessionDurationSeconds = it.sessionDurationSeconds + 1L) }
                }
            }
        }
    }

    private fun scheduleReconnectIfAllowed(reason: String) {
        if (userRequestedStop) return
        val provider = tokenProvider ?: return
        val currentAttempt = _state.value.reconnectAttempt
        if (currentAttempt >= MAX_RECONNECT_ATTEMPTS) {
            failSession("$reason Tap Retry to start a new Live Voice session.", canRetry = true)
            return
        }
        val nextAttempt = currentAttempt + 1
        _state.update {
            it.copy(
                connectionState = VoiceConnectionState.RECONNECTING,
                isAudioPlaying = false,
                reconnectAttempt = nextAttempt,
                errorMessage = "$reason Reconnecting ($nextAttempt/$MAX_RECONNECT_ATTEMPTS)…"
            )
        }
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(1500L * nextAttempt)
            if (userRequestedStop) return@launch
            if (!isNetworkConnected()) {
                failSession("Network disconnected. Check internet and tap Retry.", canRetry = true)
                return@launch
            }
            teardownWebRtcOnly()
            try {
                connectInternal(lastSettings, lastInstructions, provider)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failSession(e.message ?: "Reconnect failed. Please retry.", canRetry = true)
            }
        }
    }

    private fun failSession(message: String, canRetry: Boolean) {
        timerJob?.cancel()
        timerJob = null
        teardownWebRtcOnly()
        audioDeviceManager.release()
        _state.update {
            it.copy(
                connectionState = VoiceConnectionState.ERROR,
                isAudioPlaying = false,
                errorMessage = message,
                canRetry = canRetry
            )
        }
    }

    private fun sendDataChannelJson(json: String) {
        val dc = dataChannel ?: return
        if (dc.state() != DataChannel.State.OPEN) return
        try {
            val buffer = ByteBuffer.wrap(json.toByteArray(StandardCharsets.UTF_8))
            dc.send(DataChannel.Buffer(buffer, false))
        } catch (e: Exception) {
            Log.w(TAG, "Failed sending DataChannel event", e)
        }
    }

    private fun ensurePeerConnectionFactory(): PeerConnectionFactory {
        peerConnectionFactory?.let { return it }
        synchronized(this) {
            peerConnectionFactory?.let { return it }
            val initOptions = PeerConnectionFactory.InitializationOptions.builder(appContext)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
            PeerConnectionFactory.initialize(initOptions)
            val factory = PeerConnectionFactory.builder()
                .createPeerConnectionFactory()
            peerConnectionFactory = factory
            return factory
        }
    }

    private fun teardownWebRtcOnly() {
        try {
            dataChannel?.unregisterObserver()
            dataChannel?.close()
            dataChannel?.dispose()
        } catch (_: Exception) {
        }
        dataChannel = null

        try {
            localAudioTrack?.setEnabled(false)
            localAudioTrack?.dispose()
        } catch (_: Exception) {
        }
        localAudioTrack = null

        try {
            audioSource?.dispose()
        } catch (_: Exception) {
        }
        audioSource = null

        try {
            peerConnection?.close()
            peerConnection?.dispose()
        } catch (_: Exception) {
        }
        peerConnection = null
    }

    private fun createDataChannelObserver() = object : DataChannel.Observer {
        override fun onBufferedAmountChange(previousAmount: Long) {}
        override fun onStateChange() {
            val st = dataChannel?.state()
            Log.d(TAG, "DataChannel state=$st")
            if (st == DataChannel.State.OPEN && !userRequestedStop) {
                _state.update {
                    it.copy(
                        connectionState = if (it.isMuted) VoiceConnectionState.CONNECTED else VoiceConnectionState.LISTENING,
                        errorMessage = null
                    )
                }
                startSessionTimerIfNeeded()
            }
        }

        override fun onMessage(buffer: DataChannel.Buffer) {
            if (buffer.binary) return
            val bytes = ByteArray(buffer.data.remaining())
            buffer.data.get(bytes)
            val json = String(bytes, StandardCharsets.UTF_8)
            val event = RealtimeEventParser.parse(json) ?: return
            handleRealtimeEvent(event)
        }
    }

    private fun createPeerObserver() = object : PeerConnection.Observer {
        override fun onSignalingChange(newState: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
            Log.d(TAG, "ICE state=$newState")
            when (newState) {
                PeerConnection.IceConnectionState.DISCONNECTED ->
                    scheduleReconnectIfAllowed("Connection interrupted.")
                PeerConnection.IceConnectionState.FAILED ->
                    scheduleReconnectIfAllowed("WebRTC connection lost.")
                PeerConnection.IceConnectionState.CONNECTED,
                PeerConnection.IceConnectionState.COMPLETED -> {
                    _state.update { st ->
                        if (st.connectionState == VoiceConnectionState.CONNECTING ||
                            st.connectionState == VoiceConnectionState.RECONNECTING
                        ) {
                            st.copy(
                                connectionState = if (st.isMuted) VoiceConnectionState.CONNECTED else VoiceConnectionState.LISTENING,
                                errorMessage = null,
                                reconnectAttempt = 0
                            )
                        } else st
                    }
                    startSessionTimerIfNeeded()
                }
                else -> Unit
            }
        }

        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {}
        override fun onIceCandidate(candidate: IceCandidate?) {}
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
        override fun onAddStream(stream: MediaStream?) {}
        override fun onRemoveStream(stream: MediaStream?) {}
        override fun onDataChannel(dc: DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {
            val remoteTrack = receiver?.track()
            if (remoteTrack is AudioTrack) {
                remoteTrack.setEnabled(true)
            }
        }
        override fun onTrack(transceiver: RtpTransceiver?) {
            val remoteTrack = transceiver?.receiver?.track()
            if (remoteTrack is AudioTrack) {
                remoteTrack.setEnabled(true)
            }
        }
    }

    private suspend fun createOffer(pc: PeerConnection): SessionDescription =
        suspendCancellableCoroutine { cont ->
            val constraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
            }
            pc.createOffer(object : SdpObserver {
                override fun onCreateSuccess(sdp: SessionDescription?) {
                    if (sdp != null && cont.isActive) cont.resume(sdp)
                    else if (cont.isActive) cont.resumeWithException(IllegalStateException("SDP offer creation returned null."))
                }
                override fun onSetSuccess() {}
                override fun onCreateFailure(error: String?) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException(error ?: "SDP offer creation failed."))
                }
                override fun onSetFailure(error: String?) {}
            }, constraints)
        }

    private suspend fun setLocalDescription(pc: PeerConnection, sdp: SessionDescription) =
        suspendCancellableCoroutine { cont ->
            pc.setLocalDescription(object : SdpObserver {
                override fun onCreateSuccess(p0: SessionDescription?) {}
                override fun onSetSuccess() {
                    if (cont.isActive) cont.resume(Unit)
                }
                override fun onCreateFailure(p0: String?) {}
                override fun onSetFailure(error: String?) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException(error ?: "Failed setting local SDP."))
                }
            }, sdp)
        }

    private suspend fun setRemoteDescription(pc: PeerConnection, sdp: SessionDescription) =
        suspendCancellableCoroutine { cont ->
            pc.setRemoteDescription(object : SdpObserver {
                override fun onCreateSuccess(p0: SessionDescription?) {}
                override fun onSetSuccess() {
                    if (cont.isActive) cont.resume(Unit)
                }
                override fun onCreateFailure(p0: String?) {}
                override fun onSetFailure(error: String?) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException(error ?: "Failed setting remote SDP answer."))
                }
            }, sdp)
        }

    private suspend fun waitForIceGatheringComplete(pc: PeerConnection) {
        var waitedMs = 0L
        while (pc.iceGatheringState() != PeerConnection.IceGatheringState.COMPLETE && waitedMs < 3500L) {
            delay(100L)
            waitedMs += 100L
        }
    }

    private fun isNetworkConnected(): Boolean {
        return try {
            val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return true
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

    private fun registerNetworkCallback() {
        try {
            val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    _state.update { it.copy(isNetworkAvailable = true) }
                }
                override fun onLost(network: Network) {
                    _state.update { it.copy(isNetworkAvailable = false) }
                    if (_state.value.connectionState in setOf(
                            VoiceConnectionState.CONNECTED,
                            VoiceConnectionState.LISTENING,
                            VoiceConnectionState.THINKING,
                            VoiceConnectionState.SPEAKING
                        )
                    ) {
                        scheduleReconnectIfAllowed("Internet connection lost.")
                    }
                }
            }
            networkCallback = callback
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, callback)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to register NetworkCallback", e)
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        try {
            val cm = appContext.getSystemService(ConnectivityManager::class.java)
            cm?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
        networkCallback = null
    }
}
