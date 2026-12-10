package com.fire17.livecalltx.call

import com.fire17.livecalltx.ReleaseGate
import com.fire17.livecalltx.shizu.tap.PcmFrames
import com.fire17.livecalltx.stt.TranscriptEvent
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet

/**
 * v0.3.0: the live call screen's state, IN MEMORY ONLY. Two speakers ("הצד השני" / "אני"), each with its own level
 * and its own bubble stream. Never saved (no prefs, no files, no database), never logged, never sent to the Genie
 * Link or another process: the only reader is CallScreenActivity's local WebView. [clear] wipes every word when the
 * call session ends. Pure JVM (org.json only) so it is unit-tested.
 */
object CallScreenState {
    const val PLACEHOLDER = "תמלול ממתין לאישור"
    /** v0.3.1 (owner's order AC95ACF5: no disclaimers): a small plain chip while transcription is live. */
    const val NOTICE_ON = "מתמלל"
    const val NOTICE_OFF = "התמלול כבוי"
    const val ME = "אני"
    const val FAR = "הצד השני"
    private const val MAX_TURNS_PER_SIDE = 100

    enum class Kind(val hebrew: String) { CELLULAR("שיחה רגילה"), VOIP("שיחת אפליקציה (וואטסאפ וכו')") }

    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val turns = mapOf(PcmFrames.SIDE_ME to LinkedHashMap<String, JSONObject>(), PcmFrames.SIDE_FAR to LinkedHashMap<String, JSONObject>())
    private val levelDb = HashMap<Int, Double>()
    var active = false; private set
    var kind: Kind? = null; private set
    var status = ""; private set

    fun listen(f: () -> Unit) { listeners.add(f) }
    fun unlisten(f: () -> Unit) { listeners.remove(f) }
    private fun changed() = listeners.forEach { runCatching { it() } }

    /** The consent line shown on the call screen AND in the notification. */
    fun notice(gateOn: Boolean = ReleaseGate.REAL_AUDIO_NETWORK_ENABLED) = if (gateOn) NOTICE_ON else NOTICE_OFF

    @Synchronized fun begin(kind: Kind?) { clearLocked(); active = true; this.kind = kind; status = ""; changed() }
    @Synchronized fun kind(kind: Kind) { this.kind = kind; changed() }
    @Synchronized fun status(text: String) { status = text; changed() }
    @Synchronized fun level(side: Int, db: Double) { if (side in turns.keys) { levelDb[side] = if (db.isFinite()) db.coerceIn(-90.0, 0.0) else -90.0; changed() } }

    /** One transcript turn of ONE side (from that side's own session). */
    @Synchronized fun turn(side: Int, e: TranscriptEvent.Turn) {
        val list = turns[side] ?: return
        list[e.itemId] = JSONObject().put("itemId", "$side-${e.itemId}").put("text", e.text).put("final", e.final)
        while (list.size > MAX_TURNS_PER_SIDE) list.remove(list.keys.first())
        changed()
    }

    /** Session over: forget every word and level. */
    @Synchronized fun clear() { clearLocked(); active = false; kind = null; status = ""; changed() }
    private fun clearLocked() { turns.values.forEach { it.clear() }; levelDb.clear() }

    /** For the call screen's WebView only. With no transcript yet (gate off), each side shows the fixed placeholder. */
    @Synchronized fun snapshot(gateOn: Boolean = ReleaseGate.REAL_AUDIO_NETWORK_ENABLED): String {
        fun side(id: Int, label: String, cls: String) = JSONObject().put("label", label).put("cls", cls)
            .put("levelDb", levelDb[id] ?: -90.0)
            .put("turns", JSONArray(turns.getValue(id).values.toList()))
            .put("placeholder", if (gateOn) "" else PLACEHOLDER)
        return JSONObject().put("active", active).put("kind", kind?.hebrew ?: "").put("notice", notice(gateOn))
            .put("status", status)
            .put("far", side(PcmFrames.SIDE_FAR, FAR, "them")).put("me", side(PcmFrames.SIDE_ME, ME, "me")).toString()
    }

    /** Tests only. */
    @Synchronized fun turnCount(): Int = turns.values.sumOf { it.size }
}
