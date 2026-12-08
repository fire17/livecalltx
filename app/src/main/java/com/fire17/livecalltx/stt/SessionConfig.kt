package com.fire17.livecalltx.stt

import org.json.JSONArray
import org.json.JSONObject

/** Asserted upstream shape. APIPlan owns the upstream session and rejects session.update from clients.
 * This pure function is documentation + a regression guard; it is NOT sent to the APIPlan route. */
object SessionConfig {
    fun transcriptionOnly(model: String = "gpt-4o-transcribe"): JSONObject = JSONObject()
        .put("type", "session.update").put("session", JSONObject()
            .put("type", "realtime").put("output_modalities", JSONArray().put("text"))
            .put("audio", JSONObject().put("input", JSONObject()
                .put("format", JSONObject().put("type", "audio/pcm").put("rate", 24000))
                .put("transcription", JSONObject().put("model", model).put("language", "he"))
                .put("turn_detection", JSONObject().put("type", "server_vad").put("threshold", 0.65)
                    .put("prefix_padding_ms", 300).put("silence_duration_ms", 500)
                    .put("create_response", false).put("interrupt_response", false)))))
}
