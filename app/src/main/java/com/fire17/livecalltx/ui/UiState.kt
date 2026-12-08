package com.fire17.livecalltx.ui

import android.os.Handler
import android.os.Looper
import com.fire17.livecalltx.stt.Speaker
import com.fire17.livecalltx.stt.TranscriptEvent
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet

/** Memory only, capped 200 turns. Native-to-WebView output only; credentials never enter this store. */
object UiState {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val turns = LinkedHashMap<String, JSONObject>()
    var active = false; private set
    var source = "—"; private set
    var socket = "offline"; private set
    var message = "גרסת הדגמה בלבד • שיחות אמיתיות חסומות"; private set
    fun listen(f: () -> Unit) { listeners.add(f); main.post { f() } }
    fun unlisten(f: () -> Unit) { listeners.remove(f) }
    private fun changed() { main.post { listeners.forEach { it() } } }
    @Synchronized fun begin(demo: Boolean) {
        turns.clear(); active = !demo; source = if (demo) "synthetic" else "opening"
        socket = if (demo) "demo / no network" else "connecting"
        message = if (demo) "הדגמה סינתטית • לא הוכחה לשיחה אמיתית" else "זיהוי דוברים משוער בלבד • ברירת מחדל: לא ידוע"
        changed()
    }
    @Synchronized fun status(value: String) {
        when {
            value.startsWith("source:") -> source = value.removePrefix("source:")
            value.startsWith("socket:") -> socket = value.removePrefix("socket:")
            else -> message = value
        }; changed()
    }
    @Synchronized fun turn(event: TranscriptEvent.Turn, speaker: Speaker, heuristic: Boolean = true) {
        turns[event.itemId] = JSONObject().put("itemId", event.itemId).put("text", event.text)
            .put("final", event.final).put("speaker", speaker.id).put("label", speaker.label)
            .put("heuristic", heuristic && speaker != Speaker.UNKNOWN)
        while (turns.size > 200) turns.remove(turns.keys.first())
        changed()
    }
    @Synchronized fun stopped() { active = false; changed() }
    @Synchronized fun snapshot(): String = JSONObject().put("source", source).put("socket", socket)
        .put("message", message).put("active", active).put("turns", JSONArray(turns.values.toList())).toString()
}
