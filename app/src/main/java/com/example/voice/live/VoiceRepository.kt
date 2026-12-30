package com.example.voice.live

import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.charset.StandardCharsets

sealed class VoiceBackendException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class NotConfigured(message: String) : VoiceBackendException(message)
    class InsecureUrl(message: String) : VoiceBackendException(message)
    class Unauthorized(message: String) : VoiceBackendException(message)
    class UnsupportedVoice(message: String) : VoiceBackendException(message)
    class RateLimited(message: String) : VoiceBackendException(message)
    class SessionExpired(message: String) : VoiceBackendException(message)
    class BackendUnavailable(message: String, cause: Throwable? = null) : VoiceBackendException(message, cause)
    class SdpExchangeFailed(message: String, cause: Throwable? = null) : VoiceBackendException(message, cause)
}

/**
 * Handles secure communication with the configured CHAT LUFASH voice backend
 * (`POST /voice/session`, `POST /voice/preview`) and direct WebRTC SDP exchange
 * using the short-lived ephemeral credential returned by the backend.
 *
 * Never embeds OPENAI_API_KEY in Android and never invents a backend URL.
 */
open class VoiceRepository(
    private val backendBaseUrlOverride: String? = null
) {
    open fun resolveBackendBaseUrl(): String {
        val raw = (backendBaseUrlOverride ?: BuildConfig.VOICE_BACKEND_URL).trim()
        return raw.trimEnd('/')
    }

    open fun isBackendConfigured(): Boolean = resolveBackendBaseUrl().isNotBlank()

    private fun validateAndBuildUrl(path: String): URL {
        val base = resolveBackendBaseUrl()
        if (base.isBlank()) {
            throw VoiceBackendException.NotConfigured(
                "Voice backend URL is not configured. Deploy backend/voice-session-server and set VOICE_BACKEND_URL in .env / Secrets."
            )
        }
        val full = "$base$path"
        val url = try {
            URL(full)
        } catch (e: Exception) {
            throw VoiceBackendException.BackendUnavailable("Invalid VOICE_BACKEND_URL format.", e)
        }
        val isHttps = url.protocol.equals("https", ignoreCase = true)
        val isLocalDebug = BuildConfig.DEBUG &&
            url.protocol.equals("http", ignoreCase = true) &&
            (url.host.equals("10.0.2.2", ignoreCase = true) ||
                url.host.equals("localhost", ignoreCase = true) ||
                url.host.equals("127.0.0.1", ignoreCase = true))
        if (!isHttps && !isLocalDebug) {
            throw VoiceBackendException.InsecureUrl(
                "VOICE_BACKEND_URL must use HTTPS in production builds."
            )
        }
        return url
    }

    open suspend fun requestRealtimeSession(
        voice: VoicePreset,
        language: VoiceLanguage,
        instructions: String,
        firebaseIdToken: String?
    ): RealtimeSessionCredential = withContext(Dispatchers.IO) {
        val url = validateAndBuildUrl("/voice/session")
        val payload = JSONObject()
            .put("voice", voice.id)
            .put("language", language.code)
            .put("instructions", instructions.take(2000))
            .toString()

        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12_000
            readTimeout = 20_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            if (!firebaseIdToken.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $firebaseIdToken")
                setRequestProperty("X-Firebase-Id-Token", firebaseIdToken)
            }
        }

        try {
            conn.outputStream.use { it.write(payload.toByteArray(StandardCharsets.UTF_8)) }
            val code = conn.responseCode
            val body = readStream(if (code in 200..299) conn.inputStream else conn.errorStream)
            if (code !in 200..299) {
                throw mapHttpError(code, body, "Failed to create voice session.")
            }
            val json = JSONObject(body)
            val value = json.optString("value", "").trim()
            val expiresAt = json.optLong("expires_at", 0L)
            val model = json.optString("model", "gpt-realtime").trim().ifBlank { "gpt-realtime" }
            val voiceId = json.optString("voice", voice.id).trim().ifBlank { voice.id }
            val sdpUrl = json.optString("sdp_url", "https://api.openai.com/v1/realtime/calls").trim()
                .ifBlank { "https://api.openai.com/v1/realtime/calls" }

            if (value.isBlank() || expiresAt <= 0L) {
                throw VoiceBackendException.BackendUnavailable("Backend returned an incomplete session credential.")
            }
            val parsedSdpUrl = try {
                URL(sdpUrl)
            } catch (e: Exception) {
                throw VoiceBackendException.SdpExchangeFailed("Invalid SDP endpoint returned by backend.", e)
            }
            if (!parsedSdpUrl.protocol.equals("https", ignoreCase = true) ||
                !parsedSdpUrl.host.equals("api.openai.com", ignoreCase = true)
            ) {
                throw VoiceBackendException.InsecureUrl("Refusing untrusted SDP endpoint returned by backend.")
            }

            val nowSec = System.currentTimeMillis() / 1000L
            if (expiresAt <= nowSec) {
                throw VoiceBackendException.SessionExpired("Returned session credential is already expired.")
            }

            RealtimeSessionCredential(
                ephemeralKey = value,
                expiresAtEpochSeconds = expiresAt,
                model = model,
                voiceId = voiceId,
                sdpUrl = sdpUrl
            )
        } catch (e: VoiceBackendException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw VoiceBackendException.BackendUnavailable("Voice backend request timed out. Please retry.", e)
        } catch (e: IOException) {
            throw VoiceBackendException.BackendUnavailable("Unable to reach voice backend. Check your connection.", e)
        } catch (e: Exception) {
            throw VoiceBackendException.BackendUnavailable(e.message ?: "Unexpected voice backend error.", e)
        } finally {
            conn.disconnect()
        }
    }

    open suspend fun exchangeSdpOffer(
        credential: RealtimeSessionCredential,
        sdpOffer: String
    ): String = withContext(Dispatchers.IO) {
        val nowSec = System.currentTimeMillis() / 1000L
        if (credential.expiresAtEpochSeconds <= nowSec) {
            throw VoiceBackendException.SessionExpired("Voice session credential expired before connecting.")
        }
        val url = try {
            URL(credential.sdpUrl)
        } catch (e: Exception) {
            throw VoiceBackendException.SdpExchangeFailed("Invalid Realtime SDP URL.", e)
        }
        if (!url.protocol.equals("https", ignoreCase = true)) {
            throw VoiceBackendException.InsecureUrl("Realtime SDP exchange requires HTTPS.")
        }

        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12_000
            readTimeout = 20_000
            doOutput = true
            setRequestProperty("Authorization", "Bearer ${credential.ephemeralKey}")
            setRequestProperty("Content-Type", "application/sdp")
            setRequestProperty("Accept", "application/sdp")
        }

        try {
            conn.outputStream.use { it.write(sdpOffer.toByteArray(StandardCharsets.UTF_8)) }
            val code = conn.responseCode
            val body = readStream(if (code in 200..299) conn.inputStream else conn.errorStream)
            if (code !in 200..299) {
                throw VoiceBackendException.SdpExchangeFailed(
                    extractErrorMessage(body) ?: "WebRTC SDP exchange failed (HTTP $code)."
                )
            }
            if (body.isBlank() || !body.contains("v=")) {
                throw VoiceBackendException.SdpExchangeFailed("Realtime server returned an invalid SDP answer.")
            }
            body
        } catch (e: VoiceBackendException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw VoiceBackendException.SdpExchangeFailed("SDP negotiation timed out. Please retry.", e)
        } catch (e: IOException) {
            throw VoiceBackendException.SdpExchangeFailed("Network error during SDP exchange.", e)
        } finally {
            conn.disconnect()
        }
    }

    open suspend fun fetchVoicePreviewAudio(
        voice: VoicePreset,
        language: VoiceLanguage,
        firebaseIdToken: String?
    ): ByteArray = withContext(Dispatchers.IO) {
        val url = validateAndBuildUrl("/voice/preview")
        val payload = JSONObject()
            .put("voice", voice.id)
            .put("language", language.code)
            .toString()

        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12_000
            readTimeout = 25_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "audio/mpeg")
            if (!firebaseIdToken.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $firebaseIdToken")
                setRequestProperty("X-Firebase-Id-Token", firebaseIdToken)
            }
        }

        try {
            conn.outputStream.use { it.write(payload.toByteArray(StandardCharsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = readStream(conn.errorStream)
                throw mapHttpError(code, errBody, "Voice preview failed.")
            }
            val bytes = readBytes(conn.inputStream, maxBytes = 4 * 1024 * 1024)
            if (bytes.isEmpty()) {
                throw VoiceBackendException.BackendUnavailable("Voice preview returned empty audio.")
            }
            bytes
        } catch (e: VoiceBackendException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw VoiceBackendException.BackendUnavailable("Voice preview timed out.", e)
        } catch (e: IOException) {
            throw VoiceBackendException.BackendUnavailable("Unable to reach voice preview service.", e)
        } finally {
            conn.disconnect()
        }
    }

    private fun mapHttpError(code: Int, body: String, fallback: String): VoiceBackendException {
        val serverMsg = extractErrorMessage(body)
        val serverCode = try {
            JSONObject(body).optString("error", "")
        } catch (_: Exception) {
            ""
        }
        return when {
            code == 401 || code == 403 -> VoiceBackendException.Unauthorized(
                serverMsg ?: "Voice session authorization failed. Sign in with Google or verify backend auth."
            )
            serverCode == "unsupported_voice" || (code == 400 && serverMsg?.contains("voice", ignoreCase = true) == true) ->
                VoiceBackendException.UnsupportedVoice(serverMsg ?: "Selected voice is not supported by the backend.")
            code == 429 -> VoiceBackendException.RateLimited(
                serverMsg ?: "Too many voice requests. Wait a moment and try again."
            )
            else -> VoiceBackendException.BackendUnavailable(
                serverMsg ?: "$fallback (HTTP $code)"
            )
        }
    }

    private fun extractErrorMessage(body: String): String? {
        if (body.isBlank()) return null
        return try {
            val json = JSONObject(body)
            val msg = json.optString("message").takeIf(String::isNotBlank)
                ?: json.optJSONObject("error")?.optString("message")?.takeIf(String::isNotBlank)
            msg?.replace(Regex("sk-[A-Za-z0-9_-]{10,}"), "[redacted]")?.take(220)
        } catch (_: Exception) {
            null
        }
    }

    private fun readStream(stream: java.io.InputStream?): String {
        if (stream == null) return ""
        return stream.use { s ->
            String(readBytes(s, maxBytes = 128 * 1024), StandardCharsets.UTF_8)
        }
    }

    private fun readBytes(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IOException("Response exceeds maximum allowed size.")
            }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }
}
