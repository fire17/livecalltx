package com.fire17.livecalltx.call

import com.fire17.livecalltx.ReleaseGate
import com.fire17.livecalltx.shield.CallContext
import com.fire17.livecalltx.shield.Shield
import com.fire17.livecalltx.shield.ShieldTurn
import com.fire17.livecalltx.shield.Speaker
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
 * v0.3.3: both sides fold into ONE conversation ([ChatFolder]): one bubble per speaker turn, like the demo.
 */
object CallScreenState {
    const val PLACEHOLDER = "תמלול ממתין לאישור"
    /** v0.4.0-b2 (owner ACED184E): the call screen's big line when there is no transcription key. */
    const val NO_KEY = "אין מפתח תמלול – אין תמלול ואין שיפוט"
    const val CONNECTING = "מתחבר לתמלול…"
    /** b2: "התמלול נותק (הצד השני · HTTP_401)": the side + a fixed label (never free text from a server). */
    fun dropped(side: Int, reason: String): String {
        val label = reason.uppercase().replace(Regex("[^A-Z0-9_]"), "_").take(32).ifBlank { "ERROR" }
        return "התמלול נותק (" + (if (side == PcmFrames.SIDE_ME) "אני" else "הצד השני") + " · " + label + ")"
    }
    /** b2 (owner: Tami saw "ממתין" while his far side was dead): the feed's empty line during a problem. Never empty. */
    const val FEED_DEAD = "התמלול לא פעיל"
    const val FEED_FAR_DEAD = "הצד השני לא מחובר"
    const val FEED_ME_DEAD = "הצד שלי לא מחובר"
    /** b2: sides whose transcription failed in THIS call (Live keeps the other side running). */
    private val deadSides = HashSet<Int>()
    @Synchronized fun sideDead(side: Int) { if (side == PcmFrames.SIDE_ME || side == PcmFrames.SIDE_FAR) { if (deadSides.add(side)) changed() } }
    private fun calm(s: String) = s.isBlank() || s == CONNECTING || s == com.fire17.livecalltx.call.LiveBanner.RECONNECTING
    /** The feed's empty-state line: "" = the page's own "waiting for speech" (only when nothing is wrong). */
    private fun feedLine(gateOn: Boolean): String = when {
        !gateOn -> PLACEHOLDER
        !active || demo -> ""
        !calm(status) -> FEED_DEAD
        deadSides.size >= 2 -> FEED_DEAD
        PcmFrames.SIDE_FAR in deadSides -> FEED_FAR_DEAD
        PcmFrames.SIDE_ME in deadSides -> FEED_ME_DEAD
        else -> ""
    }
    /** v0.3.1 (owner's order AC95ACF5: no disclaimers): a small plain chip while transcription is live. */
    const val NOTICE_ON = "מתמלל"
    const val NOTICE_OFF = "התמלול כבוי"
    const val IDLE = "מוכן – יתחיל לבד בשיחה הבאה"
    const val WAITING = "מחכה שמישהו ידבר…"
    /** The one fix button per problem kind. */
    val FIX_LABELS = mapOf("shizuku" to "הפעל Shizuku", "permission" to "תן הרשאה", "key" to "חבר מפתח")
    const val ME = "אני"
    const val FAR = "הצד השני"

    enum class Kind(val hebrew: String) { CELLULAR("שיחה רגילה"), VOIP("שיחת אפליקציה (וואטסאפ וכו')") }

    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val sides = setOf(PcmFrames.SIDE_ME, PcmFrames.SIDE_FAR, PcmFrames.SIDE_LIVE)
    const val LIVE = "Live"
    /** v0.3.11: "הוראות: …" while Live runs with the person's instructions. */
    @Volatile var instructionsChip: String = ""; private set
    /** v0.3.11: the call-screen switch "הצג תשובות של Live" mirrors this (set by the screen from LiveInstructions). */
    @Volatile var showReplies = false
    /** Tests may swap the clock. */
    @Volatile var clock: () -> Long = System::currentTimeMillis
    private val chat = ChatFolder { clock() }
    private val levelDb = HashMap<Int, Double>()
    /** v0.4.0: final turns already scored by the shield (side:itemId), so a repeated final is scored once. */
    private val scored = HashSet<String>()
    /** v0.4.0: the built-in demo (Settings → הדגמה) is running instead of a real call. */
    @Volatile var demo = false; private set
    /** b2: [SelfTestSetting] mirror (set by the service and by Settings). My turns are scored as the far side's. */
    @Volatile var selfTest = false
    init { Shield.onChange = { changed() } }
    var active = false; private set
    var kind: Kind? = null; private set
    var status = ""; private set
    /** v0.3.4: when the current call started (wall clock, for the header timer only). */
    var startedAt = 0L; private set
    /** v0.3.4: the engine ACTUALLY running (from the server's ready) + the one plain line when Live is not available. */
    @Volatile var engineLabel = "Realtime"; private set
    @Volatile var engineLine: String? = null; private set
    /** v0.3.4: ONE plain problem line + its ONE fix (null = all good). Set by the main screen; never technical text. */
    @Volatile var health: Pair<String, String>? = null
        private set
    /** v0.3.6: the persistent Live banner (plain-Hebrew lines per side + whether "נתק Live" is offered). Stays until
     * the person dismisses it or the call ends. Fixed text built by LiveBanner, never server text. */
    class Banner(val lines: List<String>, val canDisconnect: Boolean, val problem: Boolean)
    @Volatile var banner: Banner? = null; private set
    /** The banner text the person dismissed (a NEW text shows again). */
    @Volatile private var dismissedText: String? = null

    fun listen(f: () -> Unit) { listeners.add(f) }
    fun unlisten(f: () -> Unit) { listeners.remove(f) }
    private fun changed() = listeners.forEach { runCatching { it() } }

    /** The consent line shown on the call screen AND in the notification. */
    fun notice(gateOn: Boolean = ReleaseGate.REAL_AUDIO_NETWORK_ENABLED) = if (gateOn) NOTICE_ON else NOTICE_OFF

    @Synchronized fun begin(kind: Kind?, demo: Boolean = false, context: CallContext? = null) {
        clearLocked(); active = true; this.demo = demo; this.kind = kind; status = ""; startedAt = clock()
        Shield.begin(context ?: Shield.context); changed() // the receiver may already know the caller (RINGING)
    }
    @Synchronized fun kind(kind: Kind) { this.kind = kind; changed() }
    @Synchronized fun status(text: String) { status = text; changed() }
    /** v0.4.0-b2: the first word / ready arrived: the "מתחבר" line goes (a no-key or other line stays). */
    @Synchronized fun connected() { if (status == CONNECTING || status == com.fire17.livecalltx.call.LiveBanner.RECONNECTING) { status = ""; changed() } }
    @Synchronized fun level(side: Int, db: Double) { if (side in sides) { levelDb[side] = if (db.isFinite()) db.coerceIn(-90.0, 0.0) else -90.0; changed() } }

    /** One transcript event of ONE side (from that side's own session), folded into the conversation. */
    @Synchronized fun turn(side: Int, e: TranscriptEvent.Turn) {
        if (side !in sides) return
        chat.event(side, e)
        // v0.4.0: every FINAL turn of either person goes through the shield (never Live's own replies).
        if (e.final && side != PcmFrames.SIDE_LIVE && scored.add("$side:${e.itemId}"))
            Shield.onTurn(ShieldTurn(e.itemId, if (side == PcmFrames.SIDE_ME && !(selfTest && !demo)) Speaker.ME else Speaker.FAR, e.text, clock()))
        changed()
    }

    /** Session over: forget every word and level. */
    @Synchronized fun clear() { clearLocked(); Shield.end(); active = false; demo = false; kind = null; status = ""; startedAt = 0L; engineLabel = "Realtime"; engineLine = null
        banner = null; dismissedText = null; instructionsChip = ""; changed() }
    @Synchronized fun health(h: Pair<String, String>?) { health = h; changed() }
    @Synchronized fun engine(label: String, line: String?) { engineLabel = label; engineLine = line; changed() }
    @Synchronized fun banner(b: Banner?) { banner = b; changed() }
    @Synchronized fun instructionsChip(text: String) { instructionsChip = text; changed() }
    /** The banner's ✕: hidden until its text changes (or the call ends). */
    @Synchronized fun dismissBanner() { dismissedText = banner?.lines?.joinToString("\n"); changed() }
    private fun clearLocked() { chat.clear(); levelDb.clear(); scored.clear(); deadSides.clear() }

    /** For the call screen's WebView only. With no transcript yet (gate off), each side shows the fixed placeholder. */
    @Synchronized fun snapshot(gateOn: Boolean = ReleaseGate.REAL_AUDIO_NETWORK_ENABLED): String {
        fun side(id: Int, label: String, cls: String) = JSONObject().put("label", label).put("cls", cls)
            .put("levelDb", levelDb[id] ?: -90.0)
            .put("turns", JSONArray(chat.all.filter { it.side == id }.map { bubble(it) }))
            .put("placeholder", feedLine(gateOn))
        return JSONObject().put("active", active).put("kind", kind?.hebrew ?: "").put("notice", notice(gateOn))
            .put("status", status)
            .put("far", side(PcmFrames.SIDE_FAR, FAR, "them")).put("me", side(PcmFrames.SIDE_ME, ME, "me"))
            // v0.3.3: the conversation, in order (newest last): one bubble per speaker turn.
            .put("chat", JSONArray(chat.all.map { bubble(it) }))
            .put("placeholder", feedLine(gateOn))
            .put("startedAt", startedAt).put("idle", IDLE)
            .put("engine", engineLabel).put("engineLine", engineLine ?: "")
            .put("liveBanner", JSONArray(visibleBanner()?.lines ?: emptyList<String>()))
            .put("instructions", if (active) instructionsChip else "").put("showReplies", showReplies)
            .put("liveCanDisconnect", visibleBanner()?.canDisconnect == true)
            .put("liveProblem", visibleBanner()?.problem == true)
            // v0.4.0: the caller card + the shield (risk ring, "מה קורה עכשיו", asked/given chips).
            .put("demo", demo).put("caller", Shield.context.toJson()).put("shield", Shield.json())
            .put("problem", health?.first ?: "").put("fix", health?.second ?: "").put("fixLabel", health?.let { FIX_LABELS[it.second] } ?: "")
            .toString()
    }

    private fun visibleBanner(): Banner? = banner?.takeIf { active && it.lines.joinToString("\n") != dismissedText }

    private fun bubble(b: ChatFolder.Bubble) = JSONObject().put("itemId", b.id).put("text", b.text).put("final", b.final)
        .put("speaker", when (b.side) { PcmFrames.SIDE_ME -> "me"; PcmFrames.SIDE_LIVE -> "live"; else -> "them" })
        .put("label", when (b.side) { PcmFrames.SIDE_ME -> ME; PcmFrames.SIDE_LIVE -> LIVE; else -> farLabel() })

    /** v0.4.0: the other side by contact name, else their number, else "הצד השני". */
    private fun farLabel(): String = Shield.context.let { c -> c.displayName?.takeIf { it.isNotBlank() } ?: c.number?.let { CallContext.format(it) }?.takeIf { it.isNotBlank() && c.kind != CallContext.NumberKind.HIDDEN } ?: FAR }

    /** Tests only: number of bubbles in the conversation. */
    @Synchronized fun turnCount(): Int = chat.all.size
}
