package com.fire17.livecalltx.ui

import android.os.Handler
import android.os.Looper
import com.fire17.livecalltx.stt.Speaker
import com.fire17.livecalltx.stt.TranscriptEvent
import com.fire17.livecalltx.stt.TranscriptParser
import org.json.JSONObject

/** Synthetic text only, through the same parser -> UiState -> evaluateJavascript -> bubbles pipeline. */
class Demo {
    private val handler = Handler(Looper.getMainLooper())
    fun stop() { handler.removeCallbacksAndMessages(null) }
    fun start() {
        stop(); UiState.begin(true)
        val parser = TranscriptParser()
        val lines = listOf(
            Speaker.ME to "שלום, זו הדגמה של תמלול שיחה בזמן אמת.",
            Speaker.THEM to "אני רואה את המילים מופיעות בתוך הבועה.",
            Speaker.ME to "נכון. אלה משפטים סינתטיים בלבד, בלי מיקרופון ובלי רשת.",
            Speaker.THEM to "זיהוי שני דוברים בשיחה אמיתית עדיין לא הוכח."
        )
        var delay = 250L
        lines.forEachIndexed { index, (speaker, line) ->
            val id = "demo-$index"
            line.split(' ').forEachIndexed { wordIndex, word ->
                val delta = (if (wordIndex == 0) "" else " ") + word
                handler.postDelayed({
                    val event = parser.parse(JSONObject().put("type", "conversation.item.input_audio_transcription.delta")
                        .put("item_id", id).put("delta", delta).toString())
                    if (event is TranscriptEvent.Turn) UiState.turn(event, speaker, heuristic = false)
                }, delay)
                delay += 180
            }
            handler.postDelayed({
                val event = parser.parse(JSONObject().put("type", "conversation.item.input_audio_transcription.completed")
                    .put("item_id", id).put("transcript", line).toString())
                if (event is TranscriptEvent.Turn) UiState.turn(event, speaker, heuristic = false)
            }, delay)
            delay += 500
        }
    }
}
