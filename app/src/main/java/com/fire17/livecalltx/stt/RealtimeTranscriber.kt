package com.fire17.livecalltx.stt

import com.fire17.livecalltx.audio.Pcm
import com.fire17.livecalltx.ReleaseGate
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** APIPlan live protocol: binary 16 kHz PCM16; only outbound text is stop. APIPlan does the upstream
 * session.update and 24 kHz resampling. No tools, instructions, response creation, or agent bridge.
 * Lean v1 fails closed on disconnect/overflow; no replay and no silent gaps/reconnection. */
class RealtimeTranscriber(private val url: String, private val key: String,
    private val onEvent: (TranscriptEvent) -> Unit, private val onState: (String) -> Unit,
    private val onEnd: () -> Unit,
    /** v0.3.0 seam: how the socket is opened. Default = the pinned APIPlan route only ([ApiPlanRoute]). */
    private val dialer: Dialer = ApiPlanRoute,
    /** v0.3.0 seam: tests only. Production never passes it (scanned by LiveTranscriptionTest). */
    private val gate: () -> Boolean = { ReleaseGate.REAL_AUDIO_NETWORK_ENABLED },
    private val readyTimeoutMs: Long = 20_000, private val settleMs: Long = 12_000) {
    /** The live connection the transcriber needs (LiveSocket in production, a fake in tests). */
    interface Conn { fun sendBinary(b: ByteArray); fun sendText(s: String); fun read(): String?; fun shutdown() }
    sealed interface Dial { class Ok(val conn: Conn) : Dial; class Refused(val status: Int) : Dial; data object Failed : Dial }
    fun interface Dialer { fun dial(url: String, key: String): Dial }

    private val queue = ArrayBlockingQueue<ByteArray>(30) // max 3 seconds, memory only
    private val ended = AtomicBoolean(false)
    @Volatile private var finishing = false
    @Volatile private var ws: Conn? = null
    @Volatile private var ready = false
    private val parser = TranscriptParser()

    fun start() {
        if (!gate()) { terminate("socket:blocked_offline_release"); return }
        Thread({ run() }, "lctx-ws").start()
    }
    fun append(samples16k: ShortArray) {
        if (finishing || ended.get()) return
        if (!queue.offer(Pcm.bytes(samples16k))) fail("socket_error:audio_backpressure")
    }
    fun finish() { finishing = true }
    fun cancel() { terminate("socket:stopped"); finishing = true }
    private fun fail(code: String) { terminate(code) }
    private fun terminate(state: String) {
        if (!ended.compareAndSet(false, true)) return
        ws?.shutdown(); queue.clear(); onState(state); onEnd()
    }
    private fun run() {
        onState("socket:connecting")
        try {
            val socket = when (val open = dialer.dial(url, key)) {
                is Dial.Ok -> open.conn
                is Dial.Refused -> { fail("socket_error:http_${open.status}"); return }
                Dial.Failed -> { fail("socket_error:connect"); return }
            }
            ws = socket
            if (ended.get()) { socket.shutdown(); return }
            Thread({ read(socket) }, "lctx-reader").apply { isDaemon = true; start() }
            val deadline = System.nanoTime() + readyTimeoutMs * 1_000_000L
            while (!ready && !ended.get()) {
                if (System.nanoTime() > deadline) { fail("socket_error:ready_timeout"); return }
                Thread.sleep(20)
            }
            while (!ended.get()) {
                val bytes = queue.poll(100, TimeUnit.MILLISECONDS)
                if (bytes != null) socket.sendBinary(bytes)
                if (finishing && queue.isEmpty()) {
                    socket.sendText("{\"type\":\"stop\"}")
                    val settle = System.nanoTime() + settleMs * 1_000_000L
                    while (!ended.get() && System.nanoTime() < settle) Thread.sleep(50)
                    terminate("socket:stopped"); return
                }
            }
        } catch (_: Exception) { fail("socket_error:io") }
        finally { ws?.shutdown(); queue.clear() }
    }
    private fun read(socket: Conn) {
        try {
            while (!ended.get()) {
                val raw = socket.read() ?: break
                when (val event = parser.parse(raw)) {
                    TranscriptEvent.Ready -> { ready = true; onState("socket:live") }
                    TranscriptEvent.HandoffBlocked -> { onEvent(event); fail("socket_error:handoff_blocked"); return }
                    TranscriptEvent.Error -> { onEvent(event); fail("socket_error:server"); return }
                    TranscriptEvent.Done -> { onEvent(event); terminate("socket:done"); return }
                    null -> Unit
                    else -> onEvent(event)
                }
            }
        } catch (_: Exception) { fail("socket_error:protocol"); return }
        if (!ended.get()) terminate(if (finishing) "socket:stopped" else "socket_error:disconnected")
    }
    override fun toString() = "RealtimeTranscriber([redacted])"
}
