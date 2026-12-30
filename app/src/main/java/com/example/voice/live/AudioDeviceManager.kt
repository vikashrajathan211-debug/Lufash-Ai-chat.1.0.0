package com.example.voice.live

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.util.Log

private const val TAG = "AudioDeviceManager"

/**
 * Manages audio focus, communication mode, and speaker / earpiece / Bluetooth / wired routing
 * using modern Android APIs (`setCommunicationDevice` on API 31+, safe fallbacks on API 24-30).
 */
class AudioDeviceManager(private val context: Context) {

    private val audioManager: AudioManager? =
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private var previousMode: Int = AudioManager.MODE_NORMAL
    private var previousSpeakerOn: Boolean = false
    private var focusRequest: AudioFocusRequest? = null
    private var isActivated: Boolean = false

    fun getAvailableRoutes(hasBluetoothPermission: Boolean): List<AudioRouteType> {
        val am = audioManager ?: return listOf(AudioRouteType.SPEAKER)
        val routes = linkedSetOf(AudioRouteType.SPEAKER, AudioRouteType.EARPIECE)

        try {
            val devices = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.availableCommunicationDevices
            } else {
                am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
            }
            for (device in devices) {
                when (device.type) {
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_USB_HEADSET -> routes.add(AudioRouteType.WIRED)
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLE_HEADSET -> {
                        if (hasBluetoothPermission) routes.add(AudioRouteType.BLUETOOTH)
                    }
                    else -> Unit
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Bluetooth device enumeration skipped: missing permission", e)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to enumerate audio devices", e)
        }
        return routes.toList()
    }

    fun activateVoiceSession(
        preferredRoute: AudioRouteType,
        hasBluetoothPermission: Boolean,
        onFocusLost: () -> Unit = {}
    ): AudioRouteType {
        val am = audioManager ?: return AudioRouteType.SPEAKER
        if (!isActivated) {
            previousMode = am.mode
            @Suppress("DEPRECATION")
            previousSpeakerOn = am.isSpeakerphoneOn
            isActivated = true
        }

        requestAudioFocus(am, onFocusLost)
        try {
            am.mode = AudioManager.MODE_IN_COMMUNICATION
        } catch (e: Exception) {
            Log.w(TAG, "Unable to set MODE_IN_COMMUNICATION", e)
        }

        val available = getAvailableRoutes(hasBluetoothPermission)
        val chosen = if (preferredRoute in available) preferredRoute else AudioRouteType.SPEAKER
        return applyRoute(chosen, hasBluetoothPermission)
    }

    fun applyRoute(route: AudioRouteType, hasBluetoothPermission: Boolean): AudioRouteType {
        val am = audioManager ?: return AudioRouteType.SPEAKER
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val targetTypes = when (route) {
                AudioRouteType.SPEAKER -> listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
                AudioRouteType.EARPIECE -> listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
                AudioRouteType.BLUETOOTH -> {
                    if (!hasBluetoothPermission) return applyRoute(AudioRouteType.SPEAKER, false)
                    listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)
                }
                AudioRouteType.WIRED -> listOf(
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_USB_HEADSET
                )
            }
            val match = try {
                am.availableCommunicationDevices.firstOrNull { it.type in targetTypes }
            } catch (e: Exception) {
                Log.w(TAG, "Failed querying communication devices", e)
                null
            }
            if (match != null) {
                val ok = try {
                    am.setCommunicationDevice(match)
                } catch (e: SecurityException) {
                    Log.w(TAG, "SecurityException setting communication device", e)
                    false
                }
                if (ok) return route
            }
            return AudioRouteType.SPEAKER
        } else {
            @Suppress("DEPRECATION")
            return when (route) {
                AudioRouteType.SPEAKER -> {
                    try {
                        am.stopBluetoothSco()
                        am.isBluetoothScoOn = false
                        am.isSpeakerphoneOn = true
                    } catch (_: Exception) {}
                    AudioRouteType.SPEAKER
                }
                AudioRouteType.EARPIECE -> {
                    try {
                        am.stopBluetoothSco()
                        am.isBluetoothScoOn = false
                        am.isSpeakerphoneOn = false
                    } catch (_: Exception) {}
                    AudioRouteType.EARPIECE
                }
                AudioRouteType.BLUETOOTH -> {
                    if (!hasBluetoothPermission) return applyRoute(AudioRouteType.SPEAKER, false)
                    try {
                        am.isSpeakerphoneOn = false
                        am.startBluetoothSco()
                        am.isBluetoothScoOn = true
                        AudioRouteType.BLUETOOTH
                    } catch (e: Exception) {
                        Log.w(TAG, "Bluetooth SCO unavailable", e)
                        AudioRouteType.SPEAKER
                    }
                }
                AudioRouteType.WIRED -> {
                    try {
                        am.stopBluetoothSco()
                        am.isBluetoothScoOn = false
                        am.isSpeakerphoneOn = false
                    } catch (_: Exception) {}
                    AudioRouteType.WIRED
                }
            }
        }
    }

    fun release() {
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                am.stopBluetoothSco()
                @Suppress("DEPRECATION")
                am.isBluetoothScoOn = false
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = previousSpeakerOn
            }
            am.mode = previousMode
        } catch (e: Exception) {
            Log.w(TAG, "Error restoring audio mode", e)
        }
        abandonAudioFocus(am)
        isActivated = false
    }

    private fun requestAudioFocus(am: AudioManager, onFocusLost: () -> Unit) {
        val listener = AudioManager.OnAudioFocusChangeListener { change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                onFocusLost()
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener(listener)
                .build()
            focusRequest = req
            try {
                am.requestAudioFocus(req)
            } catch (e: Exception) {
                Log.w(TAG, "Failed requesting audio focus", e)
            }
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(listener, AudioManager.STREAM_VOICE_CALL, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        }
    }

    private fun abandonAudioFocus(am: AudioManager) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
                focusRequest = null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed abandoning audio focus", e)
        }
    }
}
