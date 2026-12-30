package com.example.voice.live

import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LiveVoiceTest {

    @Test
    fun voicePresets_haveFourGenuinelyDistinctVoices() {
        val ids = VoicePreset.entries.map { it.id }
        assertEquals(4, ids.size)
        assertEquals(4, ids.toSet().size)
        assertEquals(listOf("marin", "coral", "cedar", "ash"), ids)
        assertEquals(VoicePreset.FEMALE_NATURAL, VoicePreset.fromId("unknown-voice"))
        assertEquals(VoicePreset.MALE_NATURAL, VoicePreset.fromId("cedar"))
    }

    @Test
    fun eventParser_parsesAllRequiredRealtimeEventsStrictly() {
        val created = RealtimeEventParser.parse(
            """{"type":"session.created","session":{"id":"sess_1","audio":{"output":{"voice":"marin"}}}}"""
        ) as RealtimeEvent.SessionCreated
        assertEquals("sess_1", created.sessionId)
        assertEquals("marin", created.voice)

        val updated = RealtimeEventParser.parse(
            """{"type":"session.updated","session":{"id":"sess_1","audio":{"output":{"voice":"cedar"}}}}"""
        ) as RealtimeEvent.SessionUpdated
        assertEquals("cedar", updated.voice)

        val speechStart = RealtimeEventParser.parse(
            """{"type":"input_audio_buffer.speech_started","item_id":"item_1","audio_start_ms":1200}"""
        ) as RealtimeEvent.SpeechStarted
        assertEquals("item_1", speechStart.itemId)
        assertEquals(1200L, speechStart.audioStartMs)

        val speechStop = RealtimeEventParser.parse(
            """{"type":"input_audio_buffer.speech_stopped","item_id":"item_1","audio_end_ms":2400}"""
        ) as RealtimeEvent.SpeechStopped
        assertEquals(2400L, speechStop.audioEndMs)

        val committed = RealtimeEventParser.parse(
            """{"type":"input_audio_buffer.committed","item_id":"item_1"}"""
        ) as RealtimeEvent.AudioBufferCommitted
        assertEquals("item_1", committed.itemId)

        val inputTranscript = RealtimeEventParser.parse(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item_1","transcript":"Namaste"}"""
        ) as RealtimeEvent.InputTranscriptCompleted
        assertEquals("Namaste", inputTranscript.transcript)

        val respCreated = RealtimeEventParser.parse(
            """{"type":"response.created","response":{"id":"resp_1"}}"""
        ) as RealtimeEvent.ResponseCreated
        assertEquals("resp_1", respCreated.responseId)

        val audioDelta = RealtimeEventParser.parse(
            """{"type":"response.output_audio.delta","response_id":"resp_1","item_id":"item_2","delta":"AAAA"}"""
        ) as RealtimeEvent.OutputAudioDelta
        assertEquals("AAAA", audioDelta.deltaBase64)

        val transcriptDelta = RealtimeEventParser.parse(
            """{"type":"response.output_audio_transcript.delta","response_id":"resp_1","delta":"Hello "}"""
        ) as RealtimeEvent.OutputAudioTranscriptDelta
        assertEquals("Hello ", transcriptDelta.delta)

        val transcriptDone = RealtimeEventParser.parse(
            """{"type":"response.output_audio_transcript.done","response_id":"resp_1","transcript":"Hello world"}"""
        ) as RealtimeEvent.OutputAudioTranscriptDone
        assertEquals("Hello world", transcriptDone.transcript)

        val respDone = RealtimeEventParser.parse(
            """{"type":"response.done","response":{"id":"resp_1","status":"cancelled"}}"""
        ) as RealtimeEvent.ResponseDone
        assertEquals("cancelled", respDone.status)

        val unknown = RealtimeEventParser.parse("""{"type":"future.event.v99"}""")
        assertTrue(unknown is RealtimeEvent.UnknownEvent)
    }

    @Test
    fun eventParser_handlesMalformedJsonAndSanitizesSecrets() {
        val malformed = RealtimeEventParser.parse("{not-json")
        assertTrue(malformed is RealtimeEvent.ErrorEvent)

        val err = RealtimeEventParser.parse(
            """{"type":"error","error":{"code":"auth_failed","message":"Bad key sk-1234567890abcdef123456"}}"""
        ) as RealtimeEvent.ErrorEvent
        assertEquals("auth_failed", err.code)
        assertFalse(err.message.contains("sk-123456"))
        assertTrue(err.message.contains("[redacted]"))

        assertNull(RealtimeEventParser.parse("   "))
    }

    @Test
    fun eventBuilders_emitValidJsonForInterruptionAndSessionUpdate() {
        val cancelJson = JSONObject(RealtimeEventParser.buildCancelResponseEvent())
        assertEquals("response.cancel", cancelJson.getString("type"))

        val clearJson = JSONObject(RealtimeEventParser.buildClearOutputAudioBufferEvent())
        assertEquals("output_audio_buffer.clear", clearJson.getString("type"))

        val updateJson = JSONObject(
            RealtimeEventParser.buildSessionUpdateEvent(
                voice = VoicePreset.FEMALE_EXPRESSIVE,
                language = VoiceLanguage.HINDI,
                instructions = "Be helpful."
            )
        )
        assertEquals("session.update", updateJson.getString("type"))
        val session = updateJson.getJSONObject("session")
        assertEquals("coral", session.getJSONObject("audio").getJSONObject("output").getString("voice"))
        assertTrue(session.getJSONObject("audio").getJSONObject("input").getJSONObject("turn_detection").getBoolean("interrupt_response"))
    }

    @Test
    fun voiceRepository_failsClosedWhenMissingOrInsecureUrl() = runTest {
        val missingRepo = VoiceRepository(backendBaseUrlOverride = "")
        assertFalse(missingRepo.isBackendConfigured())
        var caughtMissing = false
        try {
            missingRepo.requestRealtimeSession(VoicePreset.FEMALE_NATURAL, VoiceLanguage.AUTO, "Hi", null)
        } catch (_: VoiceBackendException.NotConfigured) {
            caughtMissing = true
        }
        assertTrue(caughtMissing)

        val insecureRepo = VoiceRepository(backendBaseUrlOverride = "http://example.com")
        var caughtInsecure = false
        try {
            insecureRepo.requestRealtimeSession(VoicePreset.FEMALE_NATURAL, VoiceLanguage.AUTO, "Hi", null)
        } catch (_: VoiceBackendException.InsecureUrl) {
            caughtInsecure = true
        }
        assertTrue(caughtInsecure)
    }
}
