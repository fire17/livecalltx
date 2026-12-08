package com.fire17.livecalltx.stt

import com.fire17.livecalltx.secure.Secret
import org.json.JSONObject
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** An explicit, single-use NO-AUDIO probe. No capture dependency and no audio send API. */
class ConnectionCheck(
    private val transport: Transport = SocketTransport(),
    private val overallMs: Long = 15_000
) {
    enum class Outcome { ACCEPTED, HTTP_REFUSED, FAILED, TIMEOUT, HANDOFF_BLOCKED, CANCELLED }
    data class Result(val outcome: Outcome, val status: Int? = null) {
        fun message(): String = when (outcome) {
            Outcome.ACCEPTED -> "החיבור והסשן התקבלו; לא נשלח שמע. מודל שאושר בשרת: לא ידוע. תמלול ובחירת Realtime 2.1 בשרת לא הוכחו."
            Outcome.HTTP_REFUSED -> "החיבור נדחה (HTTP ${status?.takeIf { it in 100..599 } ?: 0}); לא נשלח שמע."
            Outcome.FAILED -> "החיבור נכשל או נסגר לפני ready (כולל זמן המתנה לקריאה); לא נשלח שמע."
            Outcome.TIMEOUT -> "זמן בדיקת החיבור הסתיים; לא נשלח שמע."
            Outcome.HANDOFF_BLOCKED -> "הבדיקה נעצרה: פרוטוקול כלים או העברה אסור; לא נשלח שמע."
            Outcome.CANCELLED -> "בדיקת החיבור בוטלה; לא נשלח שמע."
        }
    }

    sealed interface Open {
        data object Connected : Open
        data class Refused(val status: Int) : Open
        data object Failed : Open
    }
    /** Deliberately cannot send arbitrary text or binary. Fakeable without network or credentials. */
    interface Transport {
        fun open(url: String, key: Secret): Open
        fun read(): String?
        fun stop()
        fun close()
    }

    private val started = AtomicBoolean(false)
    private val ended = AtomicBoolean(false)
    private val timer = Timer("lctx-check-deadline", true)
    @Volatile private var onResult: ((Result) -> Unit)? = null

    init { require(overallMs in 1..15_000) }

    /** Host/config validation happens before opening anything. Results contain no server data. */
    fun start(host: String, model: String, realtime: String, key: Secret, callback: (Result) -> Unit) {
        check(started.compareAndSet(false, true))
        onResult = callback
        if (ended.get()) { callback(Result(Outcome.CANCELLED)); return }
        val url = try {
            require(host.isNotBlank() && model.isNotBlank())
            Endpoint.live(host, model, realtime)
        } catch (_: Exception) { complete(Result(Outcome.FAILED)); return }
        timer.schedule(object : TimerTask() {
            override fun run() { complete(Result(Outcome.TIMEOUT)) }
        }, overallMs)
        Thread({
            try {
                if (ended.get()) return@Thread
                when (val open = transport.open(url, key)) {
                    is Open.Refused -> { complete(Result(Outcome.HTTP_REFUSED, open.status)); return@Thread }
                    Open.Failed -> { complete(Result(Outcome.FAILED)); return@Thread }
                    Open.Connected -> Unit
                }
                repeat(32) {
                    if (ended.get()) return@Thread
                    val raw = transport.read() ?: run { complete(Result(Outcome.FAILED)); return@Thread }
                    val event = JSONObject(raw)
                    if (HandoffGuard.forbidden(event)) {
                        complete(Result(Outcome.HANDOFF_BLOCKED)); return@Thread
                    }
                    when (event.optString("type")) {
                        "ready" -> {
                            if (!ended.get()) transport.stop()
                            complete(Result(Outcome.ACCEPTED)); return@Thread
                        }
                        "error", "done" -> { complete(Result(Outcome.FAILED)); return@Thread }
                    }
                }
                complete(Result(Outcome.FAILED)) // bounded events, no busy retry loop
            } catch (_: SocketTimeoutException) { complete(Result(Outcome.TIMEOUT)) }
            catch (_: Exception) { complete(Result(Outcome.FAILED)) }
            finally { transport.close() }
        }, "lctx-no-audio-check").apply { isDaemon = true; start() }
    }

    fun cancel() { complete(Result(Outcome.CANCELLED)) }
    private fun complete(result: Result) {
        if (!ended.compareAndSet(false, true)) return
        timer.cancel()
        runCatching { transport.close() }
        onResult?.invoke(result)
        onResult = null
    }
    override fun toString() = "ConnectionCheck([redacted])"

    private class SocketTransport : Transport {
        private val closed = AtomicBoolean(false)
        private val connecting = AtomicReference<Socket?>()
        @Volatile private var socket: LiveSocket? = null
        override fun open(url: String, key: Secret): Open {
            if (closed.get()) return Open.Failed
            val opened = key.useValue { value -> LiveSocket.open(url, value, 8_000) { raw ->
                connecting.set(raw)
                if (closed.get()) raw.close()
            } }
            return when (opened) {
                is LiveSocket.Open.Ok -> {
                    socket = opened.ws
                    if (closed.get()) { opened.ws.shutdown(); Open.Failed }
                    else { opened.ws.setReadTimeout(8_000); Open.Connected }
                }
                is LiveSocket.Open.Refused -> Open.Refused(opened.status)
                is LiveSocket.Open.Failed -> Open.Failed
            }
        }
        override fun read(): String? = socket?.read()
        override fun stop() { socket?.sendText(STOP) }
        override fun close() {
            closed.set(true)
            // Close the raw socket first: it interrupts blocked TLS reads/writes too.
            runCatching { connecting.getAndSet(null)?.close() }
            socket?.shutdown()
        }
    }
    companion object { internal const val STOP = "{\"type\":\"stop\"}" }
}
