package com.example.voice.live

import org.json.JSONException
import org.json.JSONObject

/**
 * Strict JSON parser for OpenAI Realtime API DataChannel events.
 * Uses structured JSON field reads — never substring matching — and safely ignores
 * malformed or future event types.
 */
object RealtimeEventParser {

    fun parse(rawJson: String): RealtimeEvent? {
        if (rawJson.isBlank()) return null
        val json = try {
            JSONObject(rawJson)
        } catch (_: JSONException) {
            return RealtimeEvent.ErrorEvent(
                code = "malformed_event",
                message = "Received malformed Realtime event payload."
            )
        }

        val type = json.optString("type", "").trim()
        if (type.isEmpty()) return null

        return when (type) {
            "session.created" -> {
                val session = json.optJSONObject("session")
                RealtimeEvent.SessionCreated(
                    sessionId = session?.optString("id")?.takeIf(String::isNotBlank),
                    voice = extractVoice(session)
                )
            }
            "session.updated" -> {
                val session = json.optJSONObject("session")
                RealtimeEvent.SessionUpdated(
                    sessionId = session?.optString("id")?.takeIf(String::isNotBlank),
                    voice = extractVoice(session)
                )
            }
            "input_audio_buffer.speech_started" -> RealtimeEvent.SpeechStarted(
                itemId = json.optString("item_id").takeIf(String::isNotBlank),
                audioStartMs = if (json.has("audio_start_ms")) json.optLong("audio_start_ms") else null
            )
            "input_audio_buffer.speech_stopped" -> RealtimeEvent.SpeechStopped(
                itemId = json.optString("item_id").takeIf(String::isNotBlank),
                audioEndMs = if (json.has("audio_end_ms")) json.optLong("audio_end_ms") else null
            )
            "input_audio_buffer.committed" -> RealtimeEvent.AudioBufferCommitted(
                itemId = json.optString("item_id").takeIf(String::isNotBlank)
            )
            "conversation.item.input_audio_transcription.completed" -> RealtimeEvent.InputTranscriptCompleted(
                itemId = json.optString("item_id").takeIf(String::isNotBlank),
                transcript = json.optString("transcript", "").trim()
            )
            "response.created" -> {
                val response = json.optJSONObject("response")
                RealtimeEvent.ResponseCreated(
                    responseId = response?.optString("id")?.takeIf(String::isNotBlank)
                )
            }
            "response.output_audio.delta", "response.audio.delta" -> RealtimeEvent.OutputAudioDelta(
                responseId = json.optString("response_id").takeIf(String::isNotBlank),
                itemId = json.optString("item_id").takeIf(String::isNotBlank),
                deltaBase64 = json.optString("delta").takeIf(String::isNotBlank)
            )
            "response.output_audio_transcript.delta", "response.audio_transcript.delta" -> RealtimeEvent.OutputAudioTranscriptDelta(
                responseId = json.optString("response_id").takeIf(String::isNotBlank),
                delta = json.optString("delta", "")
            )
            "response.output_audio_transcript.done", "response.audio_transcript.done" -> RealtimeEvent.OutputAudioTranscriptDone(
                responseId = json.optString("response_id").takeIf(String::isNotBlank),
                transcript = json.optString("transcript", "").trim()
            )
            "response.done" -> {
                val response = json.optJSONObject("response")
                RealtimeEvent.ResponseDone(
                    responseId = response?.optString("id")?.takeIf(String::isNotBlank),
                    status = response?.optString("status")?.takeIf(String::isNotBlank)
                )
            }
            "error" -> {
                val errorObj = json.optJSONObject("error")
                val code = errorObj?.optString("code")?.takeIf(String::isNotBlank)
                    ?: json.optString("code").takeIf(String::isNotBlank)
                val message = errorObj?.optString("message")?.takeIf(String::isNotBlank)
                    ?: json.optString("message").takeIf(String::isNotBlank)
                    ?: "Realtime API reported an error."
                RealtimeEvent.ErrorEvent(
                    code = code,
                    message = sanitizeMessage(message)
                )
            }
            else -> RealtimeEvent.UnknownEvent(type = type)
        }
    }

    fun buildCancelResponseEvent(): String = JSONObject().put("type", "response.cancel").toString()

    fun buildClearOutputAudioBufferEvent(): String =
        JSONObject().put("type", "output_audio_buffer.clear").toString()

    fun buildSessionUpdateEvent(voice: VoicePreset, language: VoiceLanguage, instructions: String): String {
        val langHint = when (language) {
            VoiceLanguage.HINDI -> "Respond primarily in natural conversational Hindi."
            VoiceLanguage.ENGLISH -> "Respond in clear, natural conversational English."
            VoiceLanguage.AUTO -> "Detect the user's language (Hindi, Hinglish, or English) automatically and match it."
        }
        val audioInput = JSONObject()
            .put("transcription", JSONObject().put("model", "gpt-4o-mini-transcribe"))
            .put(
                "turn_detection",
                JSONObject()
                    .put("type", "server_vad")
                    .put("create_response", true)
                    .put("interrupt_response", true)
            )
        val audioOutput = JSONObject().put("voice", voice.id)
        val session = JSONObject()
            .put("type", "realtime")
            .put("instructions", listOf(instructions.trim(), langHint).filter { it.isNotBlank() }.joinToString("\n\n"))
            .put("audio", JSONObject().put("input", audioInput).put("output", audioOutput))

        return JSONObject()
            .put("type", "session.update")
            .put("session", session)
            .toString()
    }

    private fun extractVoice(session: JSONObject?): String? {
        if (session == null) return null
        val gaVoice = session.optJSONObject("audio")?.optJSONObject("output")?.optString("voice")
        if (!gaVoice.isNullOrBlank()) return gaVoice
        return session.optString("voice").takeIf(String::isNotBlank)
    }

    private fun sanitizeMessage(raw: String): String =
        raw.replace(Regex("sk-[A-Za-z0-9_-]{10,}"), "[redacted]")
            .replace(Regex("[A-Za-z0-9_-]{40,}"), "[redacted]")
            .take(240)
}
