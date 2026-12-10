package com.fire17.livecalltx

import com.fire17.livecalltx.stt.SessionConfig
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SessionConfigTest {
    @Test fun transcriptionOnly_exactFrozenShape() {
        val j = SessionConfig.transcriptionOnly()
        assertEquals("session.update", j.getString("type"))
        val s = j.getJSONObject("session")
        assertEquals("realtime", s.getString("type"))
        assertEquals("[\"text\"]", s.getJSONArray("output_modalities").toString())
        val input = s.getJSONObject("audio").getJSONObject("input")
        assertEquals("audio/pcm", input.getJSONObject("format").getString("type"))
        assertEquals(24000, input.getJSONObject("format").getInt("rate"))
        assertEquals("gpt-4o-transcribe", input.getJSONObject("transcription").getString("model"))
        assertEquals("he", input.getJSONObject("transcription").getString("language"))
        val vad = input.getJSONObject("turn_detection")
        assertEquals("server_vad", vad.getString("type")); assertFalse(vad.getBoolean("create_response")); assertFalse(vad.getBoolean("interrupt_response"))
        assertEquals(0.65, vad.getDouble("threshold"), 0.0001)
        assertEquals(300, vad.getInt("prefix_padding_ms")); assertEquals(500, vad.getInt("silence_duration_ms"))
        assertFalse(j.toString().contains("tools")); assertFalse(j.toString().contains("instructions"))
        assertEquals(setOf("type", "output_modalities", "audio"), s.keys().asSequence().toSet())
    }
    @Test fun customTranscriptionModel() {
        assertEquals("custom", SessionConfig.transcriptionOnly("custom").getJSONObject("session").getJSONObject("audio")
            .getJSONObject("input").getJSONObject("transcription").getString("model"))
    }
    @Test fun gatesAreTheApprovedValues() { // v0.3.1: real audio on (owner AC95ACF5, MIND 4f6ed956); enrollment stays off
        assertTrue(ReleaseGate.REAL_AUDIO_NETWORK_ENABLED); assertFalse(ReleaseGate.ENROLLMENT_ENABLED)
    }
}
