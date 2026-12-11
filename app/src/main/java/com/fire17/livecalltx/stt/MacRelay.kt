package com.fire17.livecalltx.stt

import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * v0.3.7: the phone's side of the "Mac (Codex)" Live 1.1 route, over the existing Genie Link.
 *
 * Our link is genie-dials-phone request/response, so the Mac host (genie/live-host.py) keeps ONE session open and
 * long-polls: it sends `live_poll`; the phone answers with the next pending request (an SDP offer or a hang-up) or,
 * after [POLL_MS], with nothing. The host answers each offer with `live_answer` and pushes transcript events with
 * `live_event`. Memory only; nothing here is logged or stored. Pure JVM, unit-tested.
 *
 * What crosses the link: the SDP offer/answer (needed to set up WebRTC) and transcript text for the call screen.
 * Never the APIPlan key, never audio (media goes phone <-> OpenAI directly).
 */
object MacRelay {
    const val POLL_MS = 20_000L
    /** The host counts as reachable while it polled within this window. */
    const val ALIVE_MS = 45_000L
    const val MAX_SDP = 64 * 1024

    /** One outgoing request from a call side. */
    class Request(val id: String, val op: String, val side: Int, val sdp: String?, val instructions: String? = null)

    /** What a side waits for: the answer SDP, or a refusal (fixed reason label + HTTP-like status). */
    sealed interface Answer {
        class Ok(val sdp: String, val modality: String?, val home: String? = null) : Answer
        class Failed(val reason: String, val status: Int) : Answer
    }

    interface SideListener {
        fun onEvent(json: JSONObject)
    }

    private val outbox = LinkedBlockingQueue<Request>()
    private val waiting = ConcurrentHashMap<String, LinkedBlockingQueue<Answer>>()
    private val listeners = ConcurrentHashMap<String, SideListener>()
    @Volatile var lastPollAt = 0L; private set
    @Volatile internal var clock: () -> Long = System::currentTimeMillis

    val hostAlive: Boolean get() = lastPollAt > 0 && clock() - lastPollAt < ALIVE_MS

    // ---------------- phone side (MacLiveCall) ----------------

    /** Queues an offer and waits up to [timeoutMs] for the Mac's answer. Never throws. */
    fun offer(id: String, side: Int, sdp: String, timeoutMs: Long, listener: SideListener, instructions: String? = null): Answer {
        if (!sdp.startsWith("v=0") || sdp.length > MAX_SDP) return Answer.Failed("BAD_OFFER", 0)
        val box = LinkedBlockingQueue<Answer>(1)
        waiting[id] = box; listeners[id] = listener
        outbox.put(Request(id, "offer", side, sdp, instructions?.trim()?.take(LiveCall.MAX_INSTRUCTIONS)?.ifEmpty { null }))
        val a = try { box.poll(timeoutMs, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { null }
        waiting.remove(id)
        if (a == null) { outbox.removeIf { it.id == id }; listeners.remove(id); return Answer.Failed("MAC_TIMEOUT", 0) }
        if (a is Answer.Failed) listeners.remove(id)
        return a
    }

    /** The side ended: tell the Mac to stop that realtime session (fire and forget). */
    fun hangup(id: String) {
        listeners.remove(id)
        outbox.removeIf { it.id == id && it.op == "offer" }
        outbox.put(Request(id, "hangup", -1, null))
    }

    // ---------------- link verbs (the Mac host) ----------------

    /** `live_poll`: the next request, or {"op":"none"} after [waitMs]. */
    fun poll(waitMs: Long = POLL_MS): JSONObject {
        lastPollAt = clock()
        val r = try { outbox.poll(waitMs.coerceIn(0, POLL_MS), TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { null }
        lastPollAt = clock()
        val o = JSONObject().put("ok", true)
        if (r == null) return o.put("op", "none")
        o.put("op", r.op).put("id", r.id)
        if (r.side >= 0) o.put("side", if (r.side == 0) "me" else "far")
        if (r.sdp != null) o.put("sdp", r.sdp)
        if (r.instructions != null) o.put("instructions", r.instructions) // the person's own text, for the Mac's session start
        return o
    }

    /** `live_answer` {id, sdp | error,status, modality}. */
    fun answer(cmd: JSONObject): JSONObject {
        lastPollAt = clock()
        val id = cmd.optString("id")
        val box = waiting[id] ?: return JSONObject().put("ok", false).put("error", "unknown_id")
        val sdp = cmd.optString("sdp")
        val a = if (sdp.startsWith("v=0") && sdp.length <= MAX_SDP)
                Answer.Ok(sdp, label(cmd.optString("modality")), cmd.optString("home").takeIf { it == "1" || it == "2" })
            else Answer.Failed(label(cmd.optString("error")) ?: "MAC_ERROR", cmd.optInt("status", 0).coerceIn(0, 999))
        box.offer(a)
        return JSONObject().put("ok", true)
    }

    /** `live_event` {id, type, ...}: transcript / state events for one side. */
    fun event(cmd: JSONObject): JSONObject {
        lastPollAt = clock()
        val l = listeners[cmd.optString("id")] ?: return JSONObject().put("ok", false).put("error", "unknown_id")
        runCatching { l.onEvent(cmd) }
        return JSONObject().put("ok", true)
    }

    private val LABEL = Regex("^[A-Za-z0-9_]{1,32}$")
    fun label(s: String?): String? = s?.takeIf { LABEL.matches(it) }

    internal fun resetForTests() { outbox.clear(); waiting.clear(); listeners.clear(); lastPollAt = 0; clock = System::currentTimeMillis }
}
