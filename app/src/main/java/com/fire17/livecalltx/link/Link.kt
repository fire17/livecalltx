package com.fire17.livecalltx.link

import android.content.Context
import computer.iroh.Endpoint
import computer.iroh.EndpointOptions
import computer.iroh.presetN0
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * The phone's end of the READ-ONLY Genie Link — copied from Storage Genie's Link.kt (proven on a real
 * phone); only TAG, ALPN, the hello fields and the verb table changed. The phone is an iroh node with a
 * stable id; the person's ONE genie dials it.
 *
 * Frames: 4-byte big-endian length + payload. Replies: type byte 0 (json) + body.
 * Verbs: ping, status, recent, device_key (read-only) + key_offer/key_status (v0.3.1: a SEALED envelope v1 the
 * person accepts on the phone; no raw key crosses the link) + live_poll/live_answer/live_event (v0.3.7: the
 * "Mac (Codex)" Live 1.1 route: SDP offer/answer and transcript events only).
 * No control, no file push, no updater, no unbind.
 * Every reply is built by [LinkStatus] from numbers and fixed labels only.
 */
object Link {
    private const val TAG = "LctxLink"
    /** Last link failure as an exception CLASS name only (never a message). Read by the pair screen. */
    @Volatile var lastError: String? = null
    val ALPN: ByteArray = "livecalltx/1".toByteArray(Charsets.UTF_8)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var running = false
    @Volatile var lastHeardAt = 0L
        private set
    @Volatile var online = false
        private set
    /** When the link was switched on (for status.link_uptime_s); 0 while stopped. */
    @Volatile var startedAt = 0L
        private set
    /** UI refresh hook (set by GenieLinkActivity while visible). */
    @Volatile var onChange: (() -> Unit)? = null
    @Volatile private var endpoint: Endpoint? = null

    fun start(ctx: Context) {
        if (running) return
        running = true
        startedAt = System.currentTimeMillis()
        val app = ctx.applicationContext
        scope.launch {
            while (running) {
                try {
                    val ep = Endpoint.bind(
                        EndpointOptions(preset = presetN0(), secretKey = Binding.secretKey(app).toBytes(), alpns = listOf(ALPN)),
                    )
                    endpoint = ep
                    online = true; onChange?.invoke()
                    acceptLoop(app, ep)
                    endpoint = null
                    try { ep.close() } catch (_: Throwable) {}
                } catch (t: Throwable) {
                    lastError = t.javaClass.simpleName // no logging in this app (EnrollmentTest); shown via status
                }
                online = false; onChange?.invoke()
                delay(3000)
            }
        }
    }

    /** The person pressed Stop: close the endpoint so the genie can no longer reach the phone. */
    fun stop() {
        running = false
        startedAt = 0L
        val ep = endpoint; endpoint = null
        scope.launch { try { ep?.close() } catch (_: Throwable) {} }
        online = false
    }

    private suspend fun acceptLoop(ctx: Context, ep: Endpoint) {
        while (running) {
            val inc = try { ep.acceptNext() } catch (_: Throwable) { delay(200); continue }
            if (inc == null) { delay(200); continue }
            scope.launch {
                try {
                    val accepting = inc.accept()
                    if (!accepting.alpn().contentEquals(ALPN)) return@launch
                    val conn = accepting.connect()
                    val bi = conn.acceptBi()
                    val recv = bi.recv()
                    val send = bi.send()

                    suspend fun readFrame(): ByteArray {
                        val h = recv.readExact(4u)
                        val n = ((h[0].toInt() and 0xff) shl 24) or ((h[1].toInt() and 0xff) shl 16) or
                            ((h[2].toInt() and 0xff) shl 8) or (h[3].toInt() and 0xff)
                        if (n > 1_000_000) throw IllegalStateException("frame too big")
                        return if (n <= 0) ByteArray(0) else recv.readExact(n.toUInt())
                    }
                    suspend fun writeJson(o: JSONObject) {
                        val payload = byteArrayOf(0) + o.toString().toByteArray()
                        val n = payload.size
                        send.writeAll(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()) + payload)
                    }

                    val hello = try { JSONObject(String(readFrame())) } catch (_: Throwable) { JSONObject() }
                    when (val a = Binding.authenticate(ctx, hello.optString("auth"), hello.optString("genie"))) {
                        is Binding.Auth.Refused -> {
                            writeJson(JSONObject().put("error", a.error))
                            delay(300); return@launch
                        }
                        is Binding.Auth.Ok -> {
                            val v = DeviceFacts.version(ctx)
                            val r = LinkStatus.hello(v.first, v.second, a.genie)
                            // The token goes ONLY into this one reply frame; it is never logged or shown.
                            if (a.newToken != null) r.put("paired", true).put("token", a.newToken)
                            writeJson(r)
                            onChange?.invoke()
                        }
                    }
                    lastHeardAt = System.currentTimeMillis()
                    while (running) {
                        val cmd = try { JSONObject(String(readFrame())) } catch (e: Throwable) {
                            if (e is org.json.JSONException) { writeJson(JSONObject().put("error", "bad json")); continue }
                            throw e
                        }
                        lastHeardAt = System.currentTimeMillis()
                        // A forget in the app ends every session on the next command.
                        if (!Binding.isBound(ctx)) { writeJson(JSONObject().put("error", "unpaired")); break }
                        writeJson(run(ctx, cmd))
                        onChange?.invoke()
                    }
                } catch (t: Throwable) {
                    lastError = t.javaClass.simpleName
                }
            }
        }
    }

    /** Verb table. Adding a verb here is a reviewed source change (GenieLinkForbiddenFieldTest pins this set).
     * ping/status/recent/device_key are read-only. v0.3.1 (MIND-approved): key_offer/key_status, the ONE write path: a
     * sealed envelope v1, verified first, then accepted by the person in a dialog (keyoffer/KeyOffer.kt). */
    private fun run(ctx: Context, cmd: JSONObject): JSONObject = try {
        when (cmd.optString("cmd")) {
            "ping" -> DeviceFacts.version(ctx).let { LinkStatus.ping(it.first, it.second, Binding.genie(ctx)) }
            "status" -> LinkStatus.status(DeviceFacts.read(ctx, startedAt))
            "recent" -> LinkStatus.recent(com.fire17.livecalltx.diag.DiagStore.snapshot())
            "device_key" -> com.fire17.livecalltx.keyoffer.KeyOfferHost.get(ctx).deviceKey()
            "key_offer" -> com.fire17.livecalltx.keyoffer.KeyOfferHost.get(ctx).offer(cmd)
            "key_status" -> com.fire17.livecalltx.keyoffer.KeyOfferHost.get(ctx).status()
            // v0.3.7 (owner ACC4D8B5): the "Mac (Codex)" Live route. The Mac host long-polls for this phone's SDP
            // offers and returns the answer + transcript events (stt/MacRelay.kt). No key, no audio, no settings.
            "live_poll" -> com.fire17.livecalltx.stt.MacRelay.poll(cmd.optLong("wait_ms", com.fire17.livecalltx.stt.MacRelay.POLL_MS))
            "live_answer" -> com.fire17.livecalltx.stt.MacRelay.answer(cmd)
            "live_event" -> com.fire17.livecalltx.stt.MacRelay.event(cmd)
            else -> LinkStatus.unknownCommand()
        }
    } catch (t: Throwable) {
        LinkStatus.failure(t)
    }
}
