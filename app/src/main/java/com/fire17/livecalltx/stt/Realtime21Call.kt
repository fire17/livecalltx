package com.fire17.livecalltx.stt

import com.fire17.livecalltx.ReleaseGate
import com.fire17.livecalltx.audio.To24k
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v0.3.12 (owner AC6964BF / AC3CBB3F): ONE call side on Realtime 2.1 through APIPlan's generic realtime proxy
 * (`wss://<pinned host>/v1/realtime?model=gpt-realtime-2.1`, the serve key as Bearer; the proxy relays frames
 * verbatim, APIPlan api.ts:4035-4074). Two of these run per call (me, far): one socket per side, staggered dial.
 *
 *  - On open: [sessionUpdate] (modelled on mini-mouth rt_driver.py:1107-1170): text output only (no audio.output:
 *    nothing ever plays into the call), the person's instructions, 24 kHz PCM input + Hebrew gpt-4o-transcribe +
 *    server_vad, create_response = "הצג תשובות של Live", interrupt_response false, reasoning effort minimal, and
 *    tools[] when the [ToolRegistry] has any (ships with none). Re-sent when the replies switch changes mid-call.
 *  - Audio: input_audio_buffer.append, base64 PCM16 mono 24 kHz (resampled here from the 16 kHz capture; the proxy
 *    does not resample).
 *  - Events: input_audio_transcription.delta / completed -> this side's words (delta appends, completed replaces);
 *    response.output_text.delta / done -> [TranscriptEvent.Reply] (shown only when replies are on);
 *    response.function_call_arguments.done / output function_call -> the registry, the result back as
 *    function_call_output + response.create; error -> a fixed label only.
 *  - [sendImage]: an input_image user message (no UI yet).
 *  - The 5-minute cap is the only automatic hang-up; never a retry. Fixed state labels only (same vocabulary as
 *    [LiveCall]) + "live:frame:<label>:<role>:<len>" counters. Pure JVM (Conn seam), unit-tested.
 */
class Realtime21Call(
    private val side: Int,
    private val url: String,
    private val key: String,
    private val onEvent: (TranscriptEvent) -> Unit,
    private val onState: (String) -> Unit,
    private val onEnd: () -> Unit,
    private val dialer: RealtimeTranscriber.Dialer = ApiPlanRoute,
    private val instructions: String = LiveCall.INSTRUCTIONS,
    private val showReplies: () -> Boolean = { false },
    private val tools: ToolRegistry = ToolRegistry.NONE,
    private val timer: LiveCall.Timer = LiveCall.Timer.DEFAULT,
    /** Tests only. Production never passes it (scanned by LiveTranscriptionTest). */
    private val gate: () -> Boolean = { ReleaseGate.REAL_AUDIO_NETWORK_ENABLED },
    private val waitTurn: LiveTurn? = null,
    private val releaseTurn: LiveTurn? = null,
) : LiveTranscription.SideSession {

    private val ended = AtomicBoolean(false)
    @Volatile private var conn: RealtimeTranscriber.Conn? = null
    @Volatile private var updated = false
    @Volatile private var sentReplies: Boolean? = null
    private val resampler = To24k(16_000)
    private val timers = ArrayList<() -> Unit>()
    private val folds = HashMap<String, String>()
    private val replyFolds = HashMap<String, String>()
    private var genSeq = 0
    private val sendLock = Any()

    override fun start() {
        if (!gate()) { terminate("socket:blocked_offline_release"); return }
        later(LiveCall.CAP_MS) { fail("GUARD_CAP") }
        Thread({ run() }, "lctx-rt21").start()
    }

    /** 16 kHz capture -> 24 kHz PCM16 -> input_audio_buffer.append (only once the socket is open). */
    override fun append(samples16k: ShortArray) {
        val c = conn ?: return
        if (ended.get()) return
        val pcm24 = synchronized(resampler) { resampler.process(samples16k) }
        if (pcm24.isEmpty()) return
        val bytes = ByteArray(pcm24.size * 2)
        for (i in pcm24.indices) { val v = pcm24[i].toInt(); bytes[2 * i] = v.toByte(); bytes[2 * i + 1] = (v shr 8).toByte() }
        send(c, JSONObject().put("type", "input_audio_buffer.append").put("audio", Base64.getEncoder().encodeToString(bytes)).toString())
        // The replies switch changed mid-call: re-send the session (create_response follows it).
        if (updated && sentReplies != showReplies()) sendSession(c)
    }

    override fun finish() = terminate("socket:stopped")
    override fun cancel() = terminate("socket:stopped")

    /** An image as a user message (input_image). True when it was sent. */
    fun sendImage(bytes: ByteArray, mime: String): Boolean {
        val c = conn ?: return false
        if (ended.get() || bytes.isEmpty() || bytes.size > MAX_IMAGE || !mime.startsWith("image/")) return false
        send(c, imageItem(bytes, mime).toString())
        return true
    }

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
            sendSession(c)
            onState(LiveCall.STEP + "UPDATE")
            while (!ended.get()) {
                val raw = c.read() ?: break
                onMessage(raw)
            }
            if (!ended.get()) fail("SOCKET_CLOSED")
        } catch (_: Exception) {
            fail("IO_ERROR")
        }
    }

    private fun sendSession(c: RealtimeTranscriber.Conn) {
        val r = showReplies()
        sentReplies = r
        send(c, sessionUpdate(instructions, r, tools.specs()).toString())
    }

    private fun send(c: RealtimeTranscriber.Conn, text: String) {
        try { synchronized(sendLock) { c.sendText(text) } } catch (_: Exception) { fail("IO_ERROR") }
    }

    private fun onMessage(raw: String) {
        if (ended.get()) return
        val j = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val type = j.optString("type")
        val text = when (type) {
            INPUT_DELTA, OUTPUT_TEXT_DELTA -> j.optString("delta")
            INPUT_DONE -> j.optString("transcript")
            OUTPUT_TEXT_DONE -> j.optString("text")
            else -> ""
        }
        onState("${LiveCall.FRAME}${label(type)}:${if (type.startsWith("conversation.item.input")) "user" else if (type.startsWith("response.output_text")) "assistant" else "none"}:${text.length.coerceAtMost(99_999)}")
        when (type) {
            "session.created" -> Unit
            "session.updated" -> if (!updated) { updated = true; onState(LiveCall.UPDATED); onState(LiveCall.STEP + "OK"); onState(LiveCall.READY) }
            INPUT_DELTA -> input(j.optString("item_id"), text, false)
            INPUT_DONE -> input(j.optString("item_id"), text, true)
            OUTPUT_TEXT_DELTA -> reply(j.optString("item_id").ifBlank { j.optString("response_id") }, text, false)
            OUTPUT_TEXT_DONE -> reply(j.optString("item_id").ifBlank { j.optString("response_id") }, text, true)
            "response.function_call_arguments.done" -> toolCall(j.optString("call_id"), j.optString("name"), j.optString("arguments"))
            "error" -> errorLabel(j.optJSONObject("error")).let { onState(LiveCall.WARN + it) }
        }
    }

    private fun input(itemId: String, text: String, final: Boolean) {
        val e = synchronized(folds) {
            val item = itemId.take(80).ifBlank { "gen-$side-$genSeq" }
            val t = if (final) text.ifEmpty { folds[item].orEmpty() } else (folds[item].orEmpty() + text).take(16_000)
            if (final) { folds.remove(item); if (itemId.isBlank()) genSeq++ } else folds[item] = t
            while (folds.size > 400) folds.remove(folds.keys.first())
            TranscriptEvent.Turn(item, t.take(16_000), final, 0L)
        }
        onEvent(e)
    }

    private fun reply(itemId: String, text: String, final: Boolean) {
        val e = synchronized(replyFolds) {
            val item = "rt21-$side-" + itemId.take(80).ifBlank { "r$genSeq" }
            val t = if (final) text.ifEmpty { replyFolds[item].orEmpty() } else (replyFolds[item].orEmpty() + text).take(16_000)
            if (final) replyFolds.remove(item) else replyFolds[item] = t
            while (replyFolds.size > 200) replyFolds.remove(replyFolds.keys.first())
            TranscriptEvent.Reply(item, t.take(16_000), final)
        }
        onState(REPLY_DELTA)
        onEvent(e)
    }

    /** A function call: the registry answers (unknown tool -> {"error":"unknown_tool"}), then response.create. */
    private fun toolCall(callId: String, name: String, arguments: String) {
        val c = conn ?: return
        if (callId.isBlank()) return
        onState(TOOL_CALL)
        val output = tools.call(name, arguments)
        send(c, JSONObject().put("type", "conversation.item.create").put("item", JSONObject()
            .put("type", "function_call_output").put("call_id", callId).put("output", output)).toString())
        send(c, JSONObject().put("type", "response.create").toString())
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
        conn?.let { c -> runCatching { c.shutdown() } }
        onEnd()
    }

    override fun toString() = "Realtime21Call([redacted])"

    companion object {
        const val ENGINE = "realtime21"
        const val MODEL = "gpt-realtime-2.1"
        const val REPLY_DELTA = "live:reply"
        const val TOOL_CALL = "live:tool"
        const val MAX_IMAGE = 8 * 1024 * 1024
        const val INPUT_DELTA = LiveCall.INPUT_DELTA
        const val INPUT_DONE = LiveCall.INPUT_DONE
        const val OUTPUT_TEXT_DELTA = "response.output_text.delta"
        const val OUTPUT_TEXT_DONE = "response.output_text.done"

        /** The session (mini-mouth rt_driver.py:1107-1170 shape): text out only, no audio.output, Hebrew transcription. */
        fun sessionUpdate(instructions: String, createResponse: Boolean, tools: JSONArray = JSONArray()): JSONObject {
            val session = JSONObject()
                .put("type", "realtime")
                .put("output_modalities", JSONArray().put("text"))
                .put("instructions", instructions.trim().take(LiveCall.MAX_INSTRUCTIONS).ifEmpty { LiveCall.INSTRUCTIONS })
                .put("audio", JSONObject().put("input", JSONObject()
                    .put("format", JSONObject().put("type", "audio/pcm").put("rate", 24_000))
                    .put("transcription", JSONObject().put("model", "gpt-4o-transcribe").put("language", "he"))
                    .put("turn_detection", JSONObject().put("type", "server_vad")
                        .put("create_response", createResponse).put("interrupt_response", false))))
                .put("reasoning", JSONObject().put("effort", "minimal"))
            if (tools.length() > 0) session.put("tools", tools).put("tool_choice", "auto")
            return JSONObject().put("type", "session.update").put("session", session)
        }

        /** rt_vision_probe.py image_item shape: a user message with one input_image (a data URL). */
        fun imageItem(bytes: ByteArray, mime: String): JSONObject = JSONObject().put("type", "conversation.item.create")
            .put("item", JSONObject().put("type", "message").put("role", "user").put("content", JSONArray().put(JSONObject()
                .put("type", "input_image").put("image_url", "data:$mime;base64," + Base64.getEncoder().encodeToString(bytes))
                .put("detail", "auto"))))

        /** A realtime event type as a FIXED label (never free text). */
        fun label(type: String): String = when (type) {
            "session.created", "session.updated", "error",
            "input_audio_buffer.speech_started", "input_audio_buffer.speech_stopped", "input_audio_buffer.committed",
            "response.created", "response.done", "response.function_call_arguments.done" -> type.replace('.', '_')
            INPUT_DELTA -> "input_delta"; INPUT_DONE -> "input_done"
            OUTPUT_TEXT_DELTA -> "reply_delta"; OUTPUT_TEXT_DONE -> "reply_done"
            else -> "other"
        }

        /** The provider's error as a fixed label ("RT_<CODE>"); never its message. */
        fun errorLabel(e: JSONObject?): String {
            val code = (e?.optString("code").orEmpty().ifBlank { e?.optString("type").orEmpty() })
                .uppercase().replace(Regex("[^A-Z0-9_]"), "_").trim('_').take(28)
            return "RT_" + code.ifEmpty { "ERROR" }
        }
    }
}

/**
 * v0.3.12: the tools Realtime 2.1 may call. Ships with ZERO tools enabled; [specs] is sent as session.tools only when
 * non-empty. An unknown tool answers {"error":"unknown_tool"}.
 */
class ToolRegistry(private val tools: Map<String, Tool> = emptyMap()) {
    class Tool(val description: String, val parameters: JSONObject, val handler: (JSONObject) -> JSONObject)

    fun specs(): JSONArray = JSONArray().also { a ->
        tools.forEach { (name, t) -> a.put(JSONObject().put("type", "function").put("name", name).put("description", t.description).put("parameters", t.parameters)) }
    }

    /** The function_call_output string for [name] with [arguments] (a JSON string). */
    fun call(name: String, arguments: String): String {
        val t = tools[name] ?: return JSONObject().put("error", "unknown_tool").toString()
        val args = runCatching { JSONObject(arguments.ifBlank { "{}" }) }.getOrNull() ?: return JSONObject().put("error", "bad_arguments").toString()
        return runCatching { t.handler(args).toString() }.getOrElse { JSONObject().put("error", "tool_failed").toString() }
    }

    companion object { val NONE = ToolRegistry() }
}
