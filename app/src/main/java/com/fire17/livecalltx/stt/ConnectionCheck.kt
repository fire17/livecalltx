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
    data class Result(val outcome: Outcome, val status: Int? = null, val closeCode: Int? = null) {
        fun message(): String = when (outcome) {
            Outcome.ACCEPTED -> "החיבור והסשן התקבלו; לא נשלח שמע. מודל שאושר בשרת: לא ידוע. תמלול ובחירת Realtime 2.1 בשרת לא הוכחו."
            Outcome.HTTP_REFUSED -> (status?.takeIf { it in 100..599 } ?: 0).let { "החיבור נדחה (HTTP $it${httpHint(it)}); לא נשלח שמע." }
            Outcome.FAILED -> "החיבור נכשל או נסגר לפני ready${closeCode?.takeIf { it in 1000..4999 }?.let { " (קוד סגירה $it${closeHint(it)})" } ?: ""}; לא נשלח שמע."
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
        /** Server close code once read() returned null; a number only, never the reason text. */
        fun closeCode(): Int? = null
    }

    companion object {
        internal const val STOP = "{\"type\":\"stop\"}"
        /** APIPlan's documented meanings, shown as LIKELY causes only: the proxy or the account pool can return the
         *  same numbers, so the raw number is always shown too. Fixed text; server text is never shown. */
        fun httpHint(status: Int): String = when (status) {
            401 -> ": כנראה המפתח לא התקבל (שגוי או מבוטל)"
            403 -> ": כנראה מפתח ראשי או חסר. נדרש מפתח לקוח"
            426 -> ": כנראה החיבור לא הגיע כ-WebSocket"
            400 -> ": כנראה פרמטר מודל/שפה/rt לא תקין"
            429 -> ": כנראה אין כרגע חשבון זמין למפתח הזה"
            502 -> ": כנראה השרת לא הצליח לפתוח את ה-Realtime"
            else -> ""
        }
        fun closeHint(code: Int): String = when (code) {
            1011 -> ": כנראה הספק סירב לסשן התמלול"
            1012 -> ": כנראה השרת בהפעלה מחדש"
            1000 -> ": נסגר כרגיל"
            else -> ""
        }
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
                    val raw = transport.read() ?: run { complete(Result(Outcome.FAILED, closeCode = transport.closeCode())); return@Thread }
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
        override fun closeCode(): Int? = (socket?.end as? LiveEnd.Closed)?.code
        override fun stop() { socket?.sendText(STOP) }
        override fun close() {
            closed.set(true)
            // Close the raw socket first: it interrupts blocked TLS reads/writes too.
            runCatching { connecting.getAndSet(null)?.close() }
            socket?.shutdown()
        }
    }
}
