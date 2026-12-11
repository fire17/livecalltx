package com.fire17.livecalltx.stt

import com.fire17.livecalltx.ReleaseGate
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v0.3.5: ONE Live 1.1 session for ONE call side, over WebRTC (notes/PHONE-LIVE-1.1-PROTOCOL.md, followed exactly).
 * Two of these run per call (me = UPLINK, far = DOWNLINK); [LiveTranscription] ends BOTH when either one ends.
 *
 *  1. Offer: our own RTCPeerConnection ([Rtc]): one sendrecv audio m-line fed ONLY with this side's Shizuku PCM (never
 *     the microphone) + the `oai-events` data channel. The remote audio is never played.
 *  2. POST https://<pinned host>/v1/live/calls (Bearer key, application/sdp, x-apiplan-live-session). 201 => answer SDP +
 *     `Location: /v1/live/calls/clc_…` (kept in memory only, never shown, logged or reported).
 *  3. IMMEDIATELY attach wss://<pinned host>/v1/live/calls/clc_…/sideband and send [SESSION_UPDATE] (text only, Hebrew
 *     gpt-4o-transcribe, semantic_vad low, no responses). Audio is fed to WebRTC after `session.updated` OR after 5 s,
 *     whichever comes first (v0.3.6, owner AC812DF3); the timeout raises the visible warning NO_UPDATE.
 *  4. Transcripts (`conversation.item.input_audio_transcription.delta/.completed`) from the sideband AND the data
 *     channel, deduped by item id, go to [onEvent] as the same [TranscriptEvent.Turn]s Realtime produces.
 *  5. v0.3.6 (owner ACD24339 + AC812DF3, MIND e6bf66db lifted the v0.3.5 conditions): the ONLY automatic hang-up is
 *     the 5-minute cap per session. Spoken output and a missing `session.updated` are WARNINGS shown to the person
 *     ("live:warn:SPOKE" / "live:warn:NO_UPDATE"), who can tap "נתק Live". NEVER retry. Every end hangs up:
 *     POST …/hangup, then close sideband and peer.
 *  6. v0.3.6 stagger: the far side's POST waits until the first side's sideband is attached (or it ended), at most
 *     [STAGGER_MS] ([turn]): the server account refused two simultaneous POSTs (srv2 ledger, 502 + 502).
 *
 * Fixed state strings only go to [onState]: "live:step:<POST|SIDEBAND|UPDATE|ICE|OK>", "live:http:<code>", [UPDATED],
 * [READY], "live:warn:<SPOKE|NO_UPDATE>", "socket_error:<REASON>", "socket:stopped". REASON is a fixed label
 * (GUARD_CAP, HTTP_<code>, SIDEBAND_TIMEOUT, SIDEBAND_CLOSED, ICE_FAILED, …). Never the key, the SDP, the clc handle or any text. Pure JVM (seams below), unit-tested with fakes.
 */
class LiveCall(
    private val side: Int,
    /** host[:port] of the APIPlan server (Endpoint.normalizeHost); every URL is checked against the pinned route. */
    private val host: String,
    private val key: String,
    private val onEvent: (TranscriptEvent) -> Unit,
    private val onState: (String) -> Unit,
    private val onEnd: () -> Unit,
    private val rtcFactory: Rtc.Factory,
    private val http: Http = LiveHttp,
    private val sideband: RealtimeTranscriber.Dialer = RealtimeTranscriber.Dialer { u, k -> ApiPlanRoute.dialLive(u, k) },
    private val allow: (String, ApiPlanRoute.LivePath) -> Boolean = ApiPlanRoute::allowsLive,
    private val timer: Timer = Timer.DEFAULT,
    /** Tests only. Production never passes it (scanned by LiveTranscriptionTest). */
    private val gate: () -> Boolean = { ReleaseGate.REAL_AUDIO_NETWORK_ENABLED },
    /** v0.3.6 stagger: wait for this turn before the POST (the far side), or release it once attached (the first side). */
    private val waitTurn: LiveTurn? = null,
    private val releaseTurn: LiveTurn? = null,
    /** v0.3.11: the person's instructions (LiveInstructions), sent as `instructions` in the session header. */
    private val instructions: String = INSTRUCTIONS,
) : LiveTranscription.SideSession {

    /** The peer connection (WebRtcPeer on the phone, a fake in tests). Never plays the remote audio. */
    interface Rtc {
        /** Builds the offer (audio sendrecv + `oai-events` channel) and returns its SDP, or null. Blocking. */
        fun offer(): String?
        /** Applies the answer SDP (non-blocking). False when it was refused at once. */
        fun answer(sdp: String): Boolean
        /** One block of this side's 16 kHz mono PCM16 into the WebRTC audio track. */
        fun push(samples16k: ShortArray)
        fun close()
        interface Listener {
            fun onConnected()
            fun onFailed()
            fun onChannelText(text: String)
            /** Non-silent energy on the remote (Live's) audio track: it is speaking. */
            fun onRemoteSpeech()
        }
        fun interface Factory { fun create(side: Int, listener: Listener): Rtc? }
    }

    /** One HTTPS POST to the pinned host (LiveHttp on the phone). status 0 = no connection. */
    fun interface Http {
        fun post(url: String, key: String, contentType: String?, headers: Map<String, String>, body: ByteArray): Resp
    }
    /** [engine]: the `x-apiplan-live-engine` header of the 201 (e.g. "appserver", protocol §8), or null. */
    class Resp(val status: Int, val body: String, val location: String?, val engine: String? = null) { override fun toString() = "Resp($status)" }

    fun interface Timer {
        /** Runs [task] after [ms]; returns its cancel. */
        fun after(ms: Long, task: () -> Unit): () -> Unit
        companion object {
            val DEFAULT = Timer { ms, task ->
                val f = TimerPool.pool.schedule(Runnable { runCatching { task() } }, ms, TimeUnit.MILLISECONDS)
                val cancel: () -> Unit = { f.cancel(false) }
                cancel
            }
        }
    }

    private enum class Channel { SIDEBAND, DATA }

    private val ended = AtomicBoolean(false)
    @Volatile private var rtc: Rtc? = null
    @Volatile private var ws: RealtimeTranscriber.Conn? = null
    /** The opaque `/v1/live/calls/clc_…` path. Memory only. */
    @Volatile private var handle: String? = null
    @Volatile private var connected = false
    @Volatile private var updated = false
    /** v0.3.8: srv2's Codex app-server engine (protocol §8): READ-ONLY sideband, no session.update, audio on connect. */
    @Volatile private var appserver = false
    private val folds = HashMap<String, String>()
    private val assistantItems = HashSet<String>()
    /** v0.3.10: transcript frames seen on this side's sideband, and ms of voiced audio fed after `started`. */
    @Volatile private var transcriptFrames = 0
    @Volatile private var voicedMs = 0L
    @Volatile private var startedSeen = false
    private var genSeq = 0
    /** Audio flows to WebRTC: after session.updated, or after [UPDATE_MS] without it. */
    @Volatile private var feeding = false
    private val warned = HashSet<String>()
    @Volatile private var readySent = false
    private val timers = ArrayList<() -> Unit>()
    private val parser = TranscriptParser()
    private val owners = LinkedHashMap<String, Channel>()
    private var hungUp = false; private var wsClosed = false; private var rtcClosed = false

    override fun start() {
        if (!gate()) { terminate("socket:blocked_offline_release"); return }
        Thread({ run() }, "lctx-live").start()
    }

    /** Audio reaches WebRTC once Live confirmed text-only (session.updated) or 5 s passed without it. */
    override fun append(samples16k: ShortArray) {
        if (ended.get()) return
        if (startedSeen && voiced(samples16k)) voicedMs += samples16k.size / 16L
        if (feeding) rtc?.push(samples16k)
    }
    override fun finish() = terminate("socket:stopped")
    override fun cancel() = terminate("socket:stopped")

    private val listener = object : Rtc.Listener {
        override fun onConnected() { connected = true; if (appserver) feeding = true; maybeReady() }
        override fun onFailed() = fail("ICE_FAILED")
        override fun onChannelText(text: String) = onMessage(text, Channel.DATA)
        override fun onRemoteSpeech() = warn("SPOKE")
    }

    private fun run() {
        try {
            val peer = rtcFactory.create(side, listener) ?: return fail("RTC_FAILED")
            rtc = peer
            if (ended.get()) return cleanup()
            val offer = peer.offer()
            if (offer == null || !offer.startsWith("v=0") || offer.length > MAX_SDP) return fail("RTC_FAILED")
            if (ended.get()) return cleanup()

            waitTurn?.await(STAGGER_MS) // never two POSTs at once on the same account
            if (ended.get()) return cleanup()
            val calls = callsUrl(host)
            if (!allow(calls, ApiPlanRoute.LivePath.CALLS)) return fail("ROUTE_REFUSED")
            onState(STEP + "POST")
            val resp = http.post(calls, key, "application/sdp", mapOf(SESSION_HEADER to sessionHeader(newSessionId(), instructions)),
                offer.toByteArray(Charsets.UTF_8))
            onState("live:http:${resp.status}")
            if (resp.status == 0) return fail("CONNECT_FAILED")
            if (resp.status != 201) return fail("HTTP_${resp.status}")
            val loc = callPath(resp.location) ?: return fail("BAD_ANSWER")
            handle = loc
            appserver = resp.engine?.trim()?.equals(APPSERVER, ignoreCase = true) == true
            if (appserver) onState(ENGINE + APPSERVER)
            if (ended.get()) return cleanup() // the call ended while the POST was in flight: hang up what was opened
            if (!resp.body.startsWith("v=0")) return fail("BAD_ANSWER")

            // §2: the sideband right after the 201, in parallel with ICE; srv2 ends the call if it is not attached in 30 s.
            onState(STEP + "SIDEBAND")
            later(SIDEBAND_MS) { if (ws == null) fail("SIDEBAND_TIMEOUT") }
            later(ICE_MS) { if (!connected) fail("ICE_FAILED") }
            if (!peer.answer(resp.body)) return fail("ICE_FAILED")
            val sb = "wss://$host$loc/sideband"
            if (!allow(sb, ApiPlanRoute.LivePath.SIDEBAND)) return fail("ROUTE_REFUSED")
            val conn = when (val d = sideband.dial(sb, key)) {
                is RealtimeTranscriber.Dial.Ok -> d.conn
                is RealtimeTranscriber.Dial.Refused -> return fail("HTTP_${d.status}")
                RealtimeTranscriber.Dial.Failed -> return fail("SIDEBAND_TIMEOUT")
            }
            ws = conn
            releaseTurn?.release() // the far side may POST now
            if (ended.get()) return cleanup()
            if (appserver) {
                // §8: the sideband is a READ-ONLY feed; Codex holds the provider's control channel. No session.update,
                // no waiting for session.updated: audio flows as soon as ICE connects.
                if (connected) feeding = true
                maybeReady()
                sidebandKeepalive(conn)
            } else {
                // §3: text-only + input transcription, at once. No session.updated within 5 s => a visible warning, and
                // the audio starts anyway (owner AC812DF3: otherwise nothing would ever be sent).
                conn.sendText(SESSION_UPDATE)
                onState(STEP + "UPDATE")
                later(UPDATE_MS) { if (!updated) { warn("NO_UPDATE"); feeding = true; maybeReady() } }
            }
            while (!ended.get()) {
                val raw = conn.read() ?: break
                onMessage(raw, Channel.SIDEBAND)
            }
            if (!ended.get()) fail("SIDEBAND_CLOSED")
        } catch (_: Exception) {
            fail("IO_ERROR")
        }
    }

    /** One event from the sideband or the data channel: guards first, then session.updated, then transcripts. */
    private fun onMessage(raw: String, channel: Channel) {
        if (ended.get()) return
        val j = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val type = j.optString("type")
        if (appserver && channel == Channel.SIDEBAND) return appserverFrame(type, j)
        if (spoke(type, j)) warn("SPOKE")
        when {
            type == "session.updated" -> if (!updated) { updated = true; feeding = true; onState(UPDATED); maybeReady() }
            // The update was refused: Live may act as a voice agent (billed). Shown to the person, who decides.
            type == "error" -> if (!updated) warn("NO_UPDATE")
            type.startsWith(TRANSCRIPTION) -> transcript(j, type, raw, channel)
        }
    }

    /** Dedupe by item id: deltas only from the channel that delivered the item first; a final from either (once). */
    private fun transcript(j: JSONObject, type: String, raw: String, channel: Channel) {
        val id = j.optString("item_id").takeIf { it.isNotBlank() } ?: return
        val e = synchronized(owners) {
            val owner = owners.getOrPut(id) { channel }
            if (type.endsWith(".delta") && owner != channel) return
            while (owners.size > 400) owners.remove(owners.keys.first())
            parser.parse(raw)
        }
        if (e != null && (e is TranscriptEvent.Turn || e is TranscriptEvent.Failed)) onEvent(e)
    }

    /**
     * §8 frames: {"type":"started"}, {"type":"transcript","role","itemId","text","final"}, {"type":"ended","reason"}.
     * Non-final texts are deltas of their item; the final text replaces them. The model's own speech (role assistant)
     * is never shown as the caller's words: it is the visible, non-fatal "Live מדבר" warning (TEXT-ONLY-FINDINGS:
     * Live 1.1 answers in audio; the phone keeps it muted).
     */
    private fun appserverFrame(type: String, j: JSONObject) {
        // v0.3.10: count EVERY frame (fixed type label, role, text length: numbers only) so the Genie Link proves where
        // transcripts stop. Never the text itself.
        val role = j.optString("role", "\u0000").let { if (it == "\u0000") "none" else if (it.isEmpty()) "empty" else if (it == "user" || it == "assistant") it else "other" }
        val text = when (type) {
            "transcript" -> j.optString("text")
            INPUT_DELTA, OUTPUT_DELTA -> j.optString("delta")
            INPUT_DONE, OUTPUT_DONE -> j.optString("transcript")
            else -> ""
        }
        onState("$FRAME${frameLabel(type)}:$role:${text.length.coerceAtMost(99_999)}")
        when (type) {
            "started" -> { startedSeen = true; onState(STEP + "STARTED"); watchForTranscripts() }
            // §8: role user (or empty / absent) is THIS session's input = this side's speech; role assistant is Live
            // talking (a visible, non-fatal warning, never shown as the caller's words).
            "transcript" -> if (role == "assistant") { synchronized(folds) { assistantItems += j.optString("itemId") }; reply(j.optString("itemId"), text, j.optBoolean("final"), delta = !j.optBoolean("final")) }
                else input(j.optString("itemId"), text, j.optBoolean("final"))
            INPUT_DELTA -> input(j.optString("item_id"), text, false)
            INPUT_DONE -> input(j.optString("item_id"), text, true)
            OUTPUT_DELTA -> reply(j.optString("item_id").ifBlank { j.optString("response_id") }, text, false, delta = true)
            OUTPUT_DONE -> reply(j.optString("item_id").ifBlank { j.optString("response_id") }, text, true, delta = false)
            "ended" -> fail(endLabel(j.optString("reason")))
        }
    }

    /** v0.3.14: the sideband idles out after 600 s with no traffic (PHONE-LIVE-1.1-PROTOCOL.md §2; APIPlan api.ts:3749
     * idleTimeout 600). On the appserver engine anything sent on it is ignored (§8), so a tiny frame every 4 min keeps a
     * silent side's sideband open. */
    private fun sidebandKeepalive(conn: RealtimeTranscriber.Conn) {
        later(SIDEBAND_KEEPALIVE_MS) {
            runCatching { conn.sendText("{\"type\":\"keepalive\"}") }
            sidebandKeepalive(conn)
        }
    }

    /** v0.3.11: Live's own reply: always the visible "Live מדבר" warning (not a fault), and a [TranscriptEvent.Reply]
     * the session shows as the separate "Live" speaker only when the person turned that on. */
    private val replyFolds = HashMap<String, String>()
    private fun reply(itemId: String, text: String, final: Boolean, delta: Boolean) {
        warn("SPOKE")
        val e = synchronized(replyFolds) {
            val item = "live-$side-" + itemId.take(80).ifBlank { "r$genSeq" }
            val t = if (final) text.ifEmpty { replyFolds[item].orEmpty() } else if (delta) (replyFolds[item].orEmpty() + text).take(16_000) else text
            if (final) replyFolds.remove(item) else replyFolds[item] = t
            while (replyFolds.size > 200) replyFolds.remove(replyFolds.keys.first())
            TranscriptEvent.Reply(item, t.take(16_000), final)
        }
        onEvent(e)
    }

    /** One input-transcript piece of this side. Deltas fold per item, the final replaces; a missing id gets one. */
    private fun input(itemId: String, text: String, final: Boolean) {
        val e = synchronized(folds) {
            val item = itemId.take(80).ifBlank { "gen-$side-$genSeq" }
            if (item in assistantItems) return
            transcriptFrames++
            val t = if (final) text.ifEmpty { folds[item].orEmpty() } else (folds[item].orEmpty() + text).take(16_000)
            if (final) { folds.remove(item); if (itemId.isBlank()) genSeq++ } else folds[item] = t
            while (folds.size > 400) folds.remove(folds.keys.first())
            TranscriptEvent.Turn(item, t.take(16_000), final, 0L)
        }
        onState(UNWARN + "NO_TRANSCRIPT")
        onEvent(e)
    }

    /** v0.3.10: `started` but no transcript for 10 s while this side's audio has speech => one plain line. Rechecked
     * every 10 s; cleared as soon as a transcript arrives. */
    private fun watchForTranscripts() {
        val v0 = voicedMs
        later(NO_TRANSCRIPT_MS) {
            if (transcriptFrames == 0 && voicedMs - v0 >= VOICED_MS) warn("NO_TRANSCRIPT", once = false)
            if (transcriptFrames == 0) watchForTranscripts()
        }
    }

    /** `Location`: the path `/v1/live/calls/clc_…`, or the same as an absolute URL on OUR host. Anything else: refused. */
    private fun callPath(location: String?): String? {
        val l = location?.trim() ?: return null
        val path = if (l.startsWith("/")) l else runCatching { java.net.URI(l) }.getOrNull()
            ?.takeIf { it.scheme == "https" && it.rawAuthority.equals(host, ignoreCase = true) && it.rawQuery == null && it.fragment == null }
            ?.rawPath ?: return null
        return path.takeIf { CLC_PATH.matches(it) }
    }

    private fun maybeReady() {
        if (ended.get() || readySent) return
        if (feeding && !connected) { onState(STEP + "ICE"); return }
        if (connected && feeding) { readySent = true; onState(STEP + "OK"); onState(READY) }
    }

    /** A visible warning, once per kind. Never a hang-up (v0.3.6). */
    private fun warn(kind: String, once: Boolean = true) {
        if (ended.get()) return
        if (synchronized(warned) { warned.add(kind) } || !once) onState(WARN + kind)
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
        releaseTurn?.release() // the first side ended: the far side need not wait any more
        synchronized(timers) { timers.forEach { c -> runCatching { c() } }; timers.clear() }
        cleanup()
        onEnd()
    }

    /** §5: POST …/hangup, then close the sideband and the peer. Idempotent; safe to call again as resources appear. */
    private fun cleanup() {
        val (h, w, r) = synchronized(this) {
            Triple(handle?.takeIf { !hungUp }?.also { hungUp = true },
                ws?.takeIf { !wsClosed }?.also { wsClosed = true },
                rtc?.takeIf { !rtcClosed }?.also { rtcClosed = true })
        }
        if (h == null && w == null && r == null) return
        Thread({
            if (h != null) {
                val url = "https://$host$h/hangup"
                if (allow(url, ApiPlanRoute.LivePath.HANGUP)) runCatching { http.post(url, key, null, emptyMap(), ByteArray(0)) }
            }
            runCatching { w?.shutdown() }
            runCatching { r?.close() }
        }, "lctx-live-hangup").start()
    }

    override fun toString() = "LiveCall([redacted])"

    companion object {
        /** Third-party notice for the bundled WebRTC library (io.github.webrtc-sdk:android, BSD-3-Clause). */
        const val WEBRTC_CREDIT = "Live 1.1 משתמש ב-WebRTC: Copyright (c) 2011, The WebRTC project authors. All rights reserved. " +
            "רישיון BSD-3-Clause (io.github.webrtc-sdk:android)."
        const val STEP = "live:step:"
        const val ENGINE = "live:engine:"
        const val FRAME = "live:frame:"
        const val UNWARN = "live:unwarn:"
        const val NO_TRANSCRIPT_MS = 10_000L
        const val VOICED_MS = 1_000L
        const val INPUT_DELTA = "conversation.item.input_audio_transcription.delta"
        const val INPUT_DONE = "conversation.item.input_audio_transcription.completed"
        const val OUTPUT_DELTA = "response.output_audio_transcript.delta"
        const val OUTPUT_DONE = "response.output_audio_transcript.done"
        /** A sideband frame type as a FIXED label (never free text). */
        fun frameLabel(type: String): String = when (type) {
            "started" -> "started"; "transcript" -> "transcript"; "ended" -> "ended"
            INPUT_DELTA -> "input_delta"; INPUT_DONE -> "input_done"
            OUTPUT_DELTA, OUTPUT_DONE -> "output_transcript"
            else -> "other"
        }
        /** 20 ms of 16 kHz PCM16 above -45 dBFS counts as speech. */
        fun voiced(s: ShortArray): Boolean {
            if (s.isEmpty()) return false
            var sq = 0.0; for (x in s) sq += x.toDouble() * x
            val rms = Math.sqrt(sq / s.size)
            return rms > 0 && 20 * Math.log10(rms / 32768.0) > -45.0
        }
        const val APPSERVER = "appserver"
        /** A server end reason as a fixed label ("END_<REASON>"); free text never reaches the screen or the diag. */
        fun endLabel(reason: String?): String {
            val r = reason.orEmpty().uppercase().replace(Regex("[^A-Z0-9_]"), "_").trim('_').take(27)
            return if (r.isEmpty()) "END_UNKNOWN" else "END_$r"
        }
        const val WARN = "live:warn:"
        const val STAGGER_MS = 3_000L
        const val SIDEBAND_KEEPALIVE_MS = 240_000L
        const val UPDATED = "live:updated"
        const val READY = "live:ready"
        const val UPDATE_MS = 5_000L
        const val SIDEBAND_MS = 30_000L
        const val ICE_MS = 20_000L
        const val MAX_SDP = 64 * 1024
        const val SESSION_HEADER = "x-apiplan-live-session"
        /** Protocol §1: `instructions` is at most 24,000 characters. */
        const val MAX_INSTRUCTIONS = 24_000
        const val MODEL = "gpt-live-1.1"
        const val VOICE = "alloy"
        /** Hebrew, transcribe-only: never speak, never answer. */
        const val INSTRUCTIONS = "אתה מתמלל בלבד. לעולם אל תדבר, אל תענה ואל תגיב בשום צורה. רק תמלל בעברית את מה שנאמר."
        /** Protocol §3, exactly. */
        const val SESSION_UPDATE = "{\"type\":\"session.update\",\"session\":{\"type\":\"realtime\",\"output_modalities\":[\"text\"]," +
            "\"audio\":{\"input\":{\"transcription\":{\"model\":\"gpt-4o-transcribe\",\"language\":\"he\"}," +
            "\"turn_detection\":{\"type\":\"semantic_vad\",\"eagerness\":\"low\",\"create_response\":false,\"interrupt_response\":false}}}}}"
        private const val TRANSCRIPTION = "conversation.item.input_audio_transcription."
        private val CLC_PATH = Regex("^${ApiPlanRoute.LIVE_CALLS}/clc_[A-Za-z0-9_-]{1,128}$")
        private val rnd = SecureRandom()

        fun callsUrl(host: String) = "https://$host${ApiPlanRoute.LIVE_CALLS}"

        /** A fresh voice_session_id per session: [A-Za-z0-9_-]{1,128}. */
        fun newSessionId(): String = "lctx_" + ByteArray(16).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }

        /** The one-line session header (§1): exactly the five fields, all non-ASCII escaped so the header is ASCII. */
        fun sessionHeader(voiceSessionId: String, instructions: String = INSTRUCTIONS): String {
            val json = JSONObject()
                .put("model", MODEL)
                .put("instructions", instructions.trim().take(MAX_INSTRUCTIONS).ifEmpty { INSTRUCTIONS })
                .put("audio", JSONObject().put("output", JSONObject().put("voice", VOICE)))
                .put("delegation", JSONObject().put("type", "client"))
                .put("voice_session_id", voiceSessionId)
                .toString()
            val out = StringBuilder(json.length * 2)
            for (c in json) if (c.code in 0x20..0x7E) out.append(c) else out.append("\\u%04x".format(c.code))
            return out.toString()
        }

        /** §4.2: any spoken output. response.output_audio.* / response.audio.*, or a response.created/done carrying audio. */
        fun spoke(type: String, j: JSONObject): Boolean =
            type.startsWith("response.output_audio") || type.startsWith("response.audio") ||
                // WebRTC: the server announces audio it starts sending on the media track.
                type == "output_audio_buffer.started" ||
                ((type == "response.created" || type == "response.done") && carriesAudio(j.opt("response")))

        private fun carriesAudio(v: Any?): Boolean = when (v) {
            is JSONObject -> v.keys().asSequence().any { k ->
                val x = v.opt(k)
                (k == "type" && (x == "output_audio" || x == "audio")) ||
                    ((k == "output_modalities" || k == "modalities") && x is JSONArray && (0 until x.length()).any { x.opt(it) == "audio" }) ||
                    carriesAudio(x)
            }
            is JSONArray -> (0 until v.length()).any { carriesAudio(v.opt(it)) }
            else -> false
        }
    }
}

/** One daemon thread for every Live timer (cap, update, sideband, ICE). */
private object TimerPool {
    val pool: ScheduledExecutorService by lazy {
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "lctx-live-timer").apply { isDaemon = true } }
    }
}

/** v0.3.6: one call's "the first side is attached" signal, so the two Live POSTs never go out together. */
class LiveTurn {
    private val latch = java.util.concurrent.CountDownLatch(1)
    fun release() = latch.countDown()
    /** Waits until released, at most [ms]. */
    fun await(ms: Long) { runCatching { latch.await(ms, TimeUnit.MILLISECONDS) } }
    val released: Boolean get() = latch.count == 0L
}
