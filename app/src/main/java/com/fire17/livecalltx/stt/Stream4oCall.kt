package com.fire17.livecalltx.stt

import com.fire17.livecalltx.ReleaseGate
import com.fire17.livecalltx.audio.To24k
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v0.3.13 (owner AC86FF06): "4o Transcribe זורם": streaming, self-correcting gpt-4o-transcribe for ONE call side.
 *
 * APIPlan's /v1/audio/transcriptions/live fixes its own server-VAD session and refuses client frames other than stop
 * (APIPlan transcribe-live.ts:132-139), so text only appears after a pause. Instead this drives APIPlan's generic
 * realtime proxy (`wss://<pinned host>/v1/realtime?model=gpt-realtime-2.1`, the URL v0.3.12 already allows; the proxy
 * relays frames verbatim, api.ts:4035-4074; the model is in LIVE_MODELS, live-models.ts:69) with a CLIENT-controlled
 * transcription session: turn_detection null, input transcription gpt-4o-transcribe/he, text output, and no responses
 * are ever requested. This is the same session type APIPlan's own transcriber uses (transcribe-live.ts sessionUpdate:
 * type "realtime" + audio.input.transcription), with server VAD switched off so the app decides when to commit.
 *
 * [StreamPlanner] (pure JVM, deterministic, audio-time based):
 *  - TICK: every [TICK_MS] of audio with voice, commit what was appended since the last commit -> PROVISIONAL text.
 *  - WINDOW: every [WINDOW_MS], or at a pause (≥ [PAUSE_MS] below [VOICE_DB]), re-append the window's audio (≤ [MAX_WINDOW_MS],
 *    cut at the lowest-energy 100 ms frame so no word is split) as one item and commit it; when its transcript completes
 *    it REPLACES the provisional text of the ticks it covers and is shown final.
 * Display: completed windows are final items; all not-yet-corrected text is ONE provisional item after them.
 * Diag: engine "4o_stream", ticks / windows / replaced_chars counts only.
 */
class Stream4oCall(
    private val side: Int,
    private val url: String,
    private val key: String,
    private val onEvent: (TranscriptEvent) -> Unit,
    private val onState: (String) -> Unit,
    private val onEnd: () -> Unit,
    private val dialer: RealtimeTranscriber.Dialer = ApiPlanRoute.realtime21,
    private val timer: LiveCall.Timer = LiveCall.Timer.DEFAULT,
    /** Tests only. Production never passes it (scanned by LiveTranscriptionTest). */
    private val gate: () -> Boolean = { ReleaseGate.REAL_AUDIO_NETWORK_ENABLED },
    private val waitTurn: LiveTurn? = null,
    private val releaseTurn: LiveTurn? = null,
    private val settleMs: Long = 3_000,
) : LiveTranscription.SideSession {

    private val ended = AtomicBoolean(false)
    @Volatile private var conn: RealtimeTranscriber.Conn? = null
    @Volatile private var finishing = false
    private val resampler = To24k(16_000)
    internal val planner = StreamPlanner(side)
    private val timers = ArrayList<() -> Unit>()
    private val sendLock = Any()

    override fun start() {
        if (!gate()) { terminate("socket:blocked_offline_release"); return }
        later(LiveCall.CAP_MS) { fail("GUARD_CAP") }
        Thread({ run() }, "lctx-4ostream").start()
    }

    override fun append(samples16k: ShortArray) {
        val c = conn ?: return
        if (ended.get() || finishing) return
        val outs = synchronized(planner) { planner.audio(synchronized(resampler) { resampler.process(samples16k) }) }
        apply(c, outs)
    }

    /** End of the call: commit what is left as one last window, let it settle, then close. */
    override fun finish() {
        val c = conn
        if (c == null || ended.get()) { terminate("socket:stopped"); return }
        finishing = true
        apply(c, synchronized(planner) { planner.flush() })
        Thread({
            val until = System.nanoTime() + settleMs * 1_000_000
            while (!ended.get() && System.nanoTime() < until && synchronized(planner) { planner.pending }) Thread.sleep(20)
            terminate("socket:stopped")
        }, "lctx-4ostream-settle").start()
    }

    override fun cancel() = terminate("socket:stopped")

    private fun run() {
        try {
            waitTurn?.await(LiveCall.STAGGER_MS)
            if (ended.get()) return
            onState(LiveCall.ENGINE + ENGINE)
            onState(LiveCall.STEP + "SOCKET")
            val c = when (val d = dialer.dial(url, key)) {
                is RealtimeTranscriber.Dial.Ok -> d.conn
                is RealtimeTranscriber.Dial.Refused -> { onState("live:http:${d.status}"); return fail("HTTP_${d.status}") }
                RealtimeTranscriber.Dial.Failed -> return fail("CONNECT_FAILED")
            }
            conn = c
            releaseTurn?.release()
            if (ended.get()) { c.shutdown(); return }
            onState("live:http:101")
            send(c, sessionUpdate().toString())
            onState(LiveCall.STEP + "UPDATE")
            while (!ended.get()) {
                val raw = c.read() ?: break
                onMessage(c, raw)
            }
            if (!ended.get()) fail("SOCKET_CLOSED")
        } catch (_: Exception) {
            fail("IO_ERROR")
        }
    }

    private fun onMessage(c: RealtimeTranscriber.Conn, raw: String) {
        if (ended.get()) return
        val j = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val type = j.optString("type")
        val text = when (type) { LiveCall.INPUT_DELTA -> j.optString("delta"); LiveCall.INPUT_DONE -> j.optString("transcript"); else -> "" }
        onState("${LiveCall.FRAME}${Realtime21Call.label(type)}:${if (type.startsWith("conversation.item.input")) "user" else "none"}:${text.length.coerceAtMost(99_999)}")
        val outs: List<StreamPlanner.Out> = synchronized(planner) {
            when (type) {
                "session.updated" -> { onState(LiveCall.UPDATED); onState(LiveCall.STEP + "OK"); onState(LiveCall.READY); emptyList() }
                "input_audio_buffer.committed" -> planner.committed(j.optString("item_id"))
                LiveCall.INPUT_DELTA -> planner.delta(j.optString("item_id"), text)
                LiveCall.INPUT_DONE -> planner.completed(j.optString("item_id"), text)
                "error" -> { onState(LiveCall.WARN + Realtime21Call.errorLabel(j.optJSONObject("error"))); emptyList() }
                else -> emptyList()
            }
        }
        apply(c, outs)
    }

    private fun apply(c: RealtimeTranscriber.Conn, outs: List<StreamPlanner.Out>) {
        for (o in outs) when (o) {
            is StreamPlanner.Out.Send -> send(c, o.json)
            is StreamPlanner.Out.Show -> onEvent(o.turn)
            is StreamPlanner.Out.Count -> onState("$COUNT${o.what}:${o.n}")
        }
    }

    private fun send(c: RealtimeTranscriber.Conn, text: String) {
        try { synchronized(sendLock) { c.sendText(text) } } catch (_: Exception) { fail("IO_ERROR") }
    }

    private fun later(ms: Long, task: () -> Unit) {
        val cancel = timer.after(ms) { if (!ended.get()) task() }
        synchronized(timers) { timers += cancel }
        if (ended.get()) cancel()
    }

    private fun fail(reason: String) {
        if (!ended.compareAndSet(false, true)) return
        onState("socket_error:$reason")
        stop()
    }

    private fun terminate(state: String) {
        if (!ended.compareAndSet(false, true)) return
        onState(state)
        stop()
    }

    private fun stop() {
        releaseTurn?.release()
        synchronized(timers) { timers.forEach { t -> runCatching { t() } }; timers.clear() }
        conn?.let { runCatching { it.shutdown() } }
        onEnd()
    }

    override fun toString() = "Stream4oCall([redacted])"

    companion object {
        const val ENGINE = "4o_stream"
        const val COUNT = "live:count:"
        const val TICK_MS = 1_500L
        const val WINDOW_MS = 6_000L
        const val MAX_WINDOW_MS = 8_000L
        const val PAUSE_MS = 500L
        const val VOICE_DB = -45.0

        /** A client-controlled transcription session: no server VAD, Hebrew gpt-4o-transcribe, text out, no responses. */
        fun sessionUpdate(): JSONObject = JSONObject().put("type", "session.update").put("session", JSONObject()
            .put("type", "realtime")
            .put("output_modalities", org.json.JSONArray().put("text"))
            .put("instructions", "Transcription only. Never respond.")
            .put("audio", JSONObject().put("input", JSONObject()
                .put("format", JSONObject().put("type", "audio/pcm").put("rate", 24_000))
                .put("transcription", JSONObject().put("model", "gpt-4o-transcribe").put("language", "he"))
                .put("turn_detection", JSONObject.NULL))))
    }
}

/**
 * v0.3.13: the per-side tick/window state machine of [Stream4oCall]. Pure JVM; driven by audio time (24 kHz samples),
 * so it is deterministic. Callers synchronize on it.
 */
class StreamPlanner(private val side: Int) {
    sealed interface Out {
        class Send(val json: String) : Out
        class Show(val turn: TranscriptEvent.Turn) : Out
        class Count(val what: String, val n: Int = 1) : Out
    }

    private class Tick(val start: Long, val end: Long) { var text = ""; var covered = false }
    private class Window(val cut: Long, val ticks: List<Tick>) { var text: String? = null; var shown = false; var seq = 0 }

    private val pendingCommits = ArrayDeque<Any>()   // Tick or Window, in commit order
    private val byItem = HashMap<String, Any>()
    private val ticks = ArrayList<Tick>()            // not yet covered by a window
    private val windows = ArrayList<Window>()        // committed, in order; removed once shown
    private var total = 0L
    private var lastCommit = 0L
    private var voicedSinceCommit = false
    private var windowStart = 0L
    private var voiceInWindow = false
    private var silentFrames = 0
    private var pauseFired = false
    private val buf = ArrayList<Short>()             // samples from windowStart
    private val frames = ArrayList<Double>()         // complete 100 ms frame energies (dB) from windowStart
    private var sumSq = 0.0
    private var inFrame = 0
    private var provGen = 0
    private var provShown = ""
    private var winSeq = 0
    /** Tests: absolute cut positions (24 kHz samples) of every window. */
    internal val cuts = ArrayList<Long>()
    /** Tests: the kind of every commit sent, in order ("tick" / "window"). */
    internal val commitKinds = ArrayList<String>()

    val pending: Boolean get() = pendingCommits.isNotEmpty() || windows.any { it.text == null }

    /** One block of 24 kHz PCM16 (already resampled). */
    fun audio(pcm24: ShortArray): List<Out> {
        if (pcm24.isEmpty()) return emptyList()
        val out = ArrayList<Out>()
        out += append(pcm24)
        for (s in pcm24) {
            buf += s; total++
            sumSq += s.toDouble() * s; inFrame++
            if (inFrame == FRAME) {
                val rms = Math.sqrt(sumSq / FRAME)
                val db = if (rms <= 0) -90.0 else 20 * Math.log10(rms / 32768.0)
                frames += db; sumSq = 0.0; inFrame = 0
                if (db > Stream4oCall.VOICE_DB) { voicedSinceCommit = true; voiceInWindow = true; silentFrames = 0; pauseFired = false }
                else silentFrames++
            }
        }
        if (total - lastCommit >= ms(Stream4oCall.TICK_MS) && voicedSinceCommit) tick(out)
        val pause = voiceInWindow && !pauseFired && silentFrames * 100L >= Stream4oCall.PAUSE_MS
        if (voiceInWindow && (total - windowStart >= ms(Stream4oCall.WINDOW_MS) || pause)) { if (pause) pauseFired = true; window(out, chooseCut()) }
        else if (!voiceInWindow && total - windowStart >= ms(Stream4oCall.WINDOW_MS)) clearSilence(out)
        return out
    }

    /** Commit everything left as one final window (end of the call). */
    fun flush(): List<Out> {
        val out = ArrayList<Out>()
        if (voiceInWindow && total > windowStart) window(out, total)
        return out
    }

    fun committed(itemId: String): List<Out> {
        val k = pendingCommits.removeFirstOrNull() ?: return emptyList()
        if (itemId.isNotBlank()) byItem[itemId] = k
        while (byItem.size > 400) byItem.remove(byItem.keys.first())
        return emptyList()
    }

    fun delta(itemId: String, text: String): List<Out> {
        val t = byItem[itemId] as? Tick ?: return emptyList()   // windows use their final text only
        if (t.covered) return provisional()
        t.text = (t.text + text).take(16_000)
        return provisional()
    }

    fun completed(itemId: String, text: String): List<Out> {
        return when (val k = byItem.remove(itemId)) {
            is Tick -> { if (!k.covered || windows.any { k in it.ticks && it.text == null }) k.text = text.take(16_000); provisional() }
            is Window -> { k.text = text.take(16_000); showWindows() }
            else -> emptyList()
        }
    }

    // ---------------- internals ----------------

    private fun ms(v: Long) = v * 24L
    private fun append(s: ShortArray): Out = Out.Send(JSONObject().put("type", "input_audio_buffer.append").put("audio", b64(s, 0, s.size)).toString())

    private fun tick(out: MutableList<Out>) {
        out += Out.Send(COMMIT); commitKinds += "tick"
        val t = Tick(lastCommit, total)
        pendingCommits.addLast(t); ticks += t
        lastCommit = total; voicedSinceCommit = false
        out += Out.Count("ticks")
    }

    /** The lowest-energy 100 ms frame boundary in [1 s, min(now, 8 s)] after the window start, so no word is split. */
    private fun chooseCut(): Long {
        val minF = 10
        val maxF = minOf(frames.size - 1, (Stream4oCall.MAX_WINDOW_MS / 100).toInt() - 1)
        if (maxF < minF) return windowStart + frames.size.toLong() * FRAME
        var best = minF
        for (i in minF..maxF) if (frames[i] < frames[best]) best = i
        return windowStart + best.toLong() * FRAME
    }

    private fun window(out: MutableList<Out>, cut: Long) {
        if (cut <= windowStart) return
        if (total > lastCommit) tick(out)                       // live audio first, so it never merges into the window item
        val n = (cut - windowStart).toInt()
        var o = 0
        while (o < n) { val m = minOf(CHUNK, n - o); out += Out.Send(JSONObject().put("type", "input_audio_buffer.append").put("audio", b64(buf, o, m)).toString()); o += m }
        out += Out.Send(COMMIT); commitKinds += "window"
        val covered = ticks.filter { it.start < cut }
        covered.forEach { it.covered = true }
        ticks.removeAll(covered)
        val w = Window(cut, covered).also { it.seq = ++winSeq }
        windows += w; pendingCommits.addLast(w)
        cuts += cut
        repeat(n) { buf.removeAt(0) }
        val dropFrames = n / FRAME
        repeat(minOf(dropFrames, frames.size)) { frames.removeAt(0) }
        windowStart = cut
        voiceInWindow = frames.any { it > Stream4oCall.VOICE_DB }
        out += Out.Count("windows")
    }

    private fun clearSilence(out: MutableList<Out>) {
        if (total > lastCommit) out += Out.Send(CLEAR)
        lastCommit = total; voicedSinceCommit = false
        val keep = (total % FRAME).toInt()
        val drop = buf.size - keep
        repeat(drop) { buf.removeAt(0) }
        frames.clear()
        windowStart = total - keep
    }

    /** Leading completed windows become final items (in commit order), then the provisional item is rebuilt. */
    private fun showWindows(): List<Out> {
        val out = ArrayList<Out>()
        while (windows.isNotEmpty() && windows[0].text != null) {
            val w = windows.removeAt(0)
            val replaced = w.ticks.sumOf { it.text.length }
            if (provShown.isNotEmpty()) out += Out.Show(TranscriptEvent.Turn(provId(), "", true, 0L))   // drop the old provisional item
            provGen++; provShown = ""
            out += Out.Show(TranscriptEvent.Turn("w-$side-${w.seq}", w.text!!, true, 0L))
            if (replaced > 0) out += Out.Count("replaced_chars", replaced)
        }
        out += provisional()
        return out
    }

    /** ONE provisional item: the text of ticks not yet replaced (inside pending windows first, then the newest). */
    private fun provisional(): List<Out> {
        val text = (windows.flatMap { it.ticks } + ticks).joinToString(" ") { it.text.trim() }.replace(Regex("\\s+"), " ").trim()
        if (text == provShown) return emptyList()
        provShown = text
        return listOf(Out.Show(TranscriptEvent.Turn(provId(), text, false, 0L)))
    }

    private fun provId() = "p-$side-$provGen"

    companion object {
        const val FRAME = 2_400                         // 100 ms at 24 kHz
        private const val CHUNK = 12_000                // 0.5 s per append frame
        private val COMMIT = JSONObject().put("type", "input_audio_buffer.commit").toString()
        private val CLEAR = JSONObject().put("type", "input_audio_buffer.clear").toString()

        fun b64(s: ShortArray, off: Int, n: Int): String {
            val b = ByteArray(n * 2)
            for (i in 0 until n) { val v = s[off + i].toInt(); b[2 * i] = v.toByte(); b[2 * i + 1] = (v shr 8).toByte() }
            return Base64.getEncoder().encodeToString(b)
        }
        fun b64(s: List<Short>, off: Int, n: Int): String {
            val b = ByteArray(n * 2)
            for (i in 0 until n) { val v = s[off + i].toInt(); b[2 * i] = v.toByte(); b[2 * i + 1] = (v shr 8).toByte() }
            return Base64.getEncoder().encodeToString(b)
        }
    }
}
