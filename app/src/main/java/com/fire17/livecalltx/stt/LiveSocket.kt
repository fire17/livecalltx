package com.fire17.livecalltx.stt

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.SecureRandom
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * A minimal RFC 6455 WebSocket client (no network library in the app, the same rule as APIPlan):
 * TLS with SNI + hostname check, `Authorization: Bearer` on the upgrade, masked client frames, ping → pong,
 * close codes, and the HTTP status of a refused upgrade. Plain `ws://` only to 127.0.0.1 (the tests' fake server).
 * The key is sent only in the upgrade header and never logged.
 */
class LiveSocket private constructor(private val sock: Socket, private val inp: InputStream, private val out: OutputStream) : RealtimeTranscriber.Conn {
    sealed interface Open {
        data class Ok(val ws: LiveSocket) : Open
        /** The server answered the upgrade with this HTTP status (401, 403, 400, 426, 429, 502…). */
        data class Refused(val status: Int) : Open
        /** No connection (DNS, TCP, TLS, timeout, bad handshake). */
        data class Failed(val why: String) : Open
    }

    private val rnd = SecureRandom()
    @Volatile private var closeSent = false
    /** Set once [read] returns null. */
    @Volatile var end: LiveEnd = LiveEnd.Dropped; private set

    fun sendBinary(b: ByteArray, off: Int, n: Int) = frame(OP_BIN, b, off, n)
    override fun sendBinary(b: ByteArray) = frame(OP_BIN, b, 0, b.size)
    override fun sendText(s: String) = s.toByteArray(Charsets.UTF_8).let { frame(OP_TEXT, it, 0, it.size) }

    /** Next text message; null when the socket ended ([end] says how). Binary messages are ignored; pings answered. */
    override fun read(): String? {
        val msg = ByteArrayOutputStream(); var msgOp = -1
        try {
            while (true) {
                val b0 = inp.read(); if (b0 < 0) throw EOFException()
                val b1 = inp.read(); if (b1 < 0) throw EOFException()
                val fin = b0 and 0x80 != 0; val op = b0 and 0x0F
                var len = (b1 and 0x7F).toLong()
                if (len == 126L) len = ((u8() shl 8) or u8()).toLong()
                else if (len == 127L) { len = 0; repeat(8) { len = (len shl 8) or u8().toLong() } }
                if (len < 0 || len > MAX_MSG) throw IOException("frame too large")
                val mask = if (b1 and 0x80 != 0) ByteArray(4).also { full(it) } else null
                val p = ByteArray(len.toInt()).also { full(it) }
                if (mask != null) for (i in p.indices) p[i] = (p[i].toInt() xor mask[i and 3].toInt()).toByte()
                when (op) {
                    OP_PING -> frame(OP_PONG, p, 0, p.size)
                    OP_PONG -> {}
                    OP_CLOSE -> {
                        val code = if (p.size >= 2) ((p[0].toInt() and 0xFF) shl 8) or (p[1].toInt() and 0xFF) else 1005
                        end = LiveEnd.Closed(code)
                        runCatching { close(code.takeIf { it in 1000..4999 && it != 1005 } ?: 1000) }
                        return null
                    }
                    OP_TEXT, OP_BIN, OP_CONT -> {
                        if (op != OP_CONT) { msg.reset(); msgOp = op }
                        msg.write(p)
                        if (msg.size() > MAX_MSG) throw IOException("message too large")
                        if (fin) { if (msgOp == OP_TEXT) return msg.toString("UTF-8"); msg.reset(); msgOp = -1 }
                    }
                    else -> throw IOException("bad opcode")
                }
            }
        } catch (e: IOException) {
            end = LiveEnd.Dropped; shutdown(); return null
        }
    }

    /** Sends a close frame once (code 1000 = normal), then the reader sees the server's echo or EOF. */
    fun close(code: Int = 1000) {
        if (closeSent) return
        closeSent = true
        runCatching { frame(OP_CLOSE, byteArrayOf((code shr 8).toByte(), code.toByte()), 0, 2) }
    }

    /** Probe-only opt-in. Streaming keeps the existing infinite-read default. */
    fun setReadTimeout(milliseconds: Int) { require(milliseconds > 0); sock.soTimeout = milliseconds }

    /** Hard stop: unblocks a pending [read]. */
    override fun shutdown() { runCatching { sock.close() } }

    private fun u8(): Int { val x = inp.read(); if (x < 0) throw EOFException(); return x }
    private fun full(b: ByteArray) { var o = 0; while (o < b.size) { val n = inp.read(b, o, b.size - o); if (n < 0) throw EOFException(); o += n } }

    private fun frame(op: Int, p: ByteArray, off: Int, n: Int) {
        val head = ByteArrayOutputStream(14)
        head.write(0x80 or op)
        when {
            n < 126 -> head.write(0x80 or n)
            n < 65536 -> { head.write(0x80 or 126); head.write(n shr 8); head.write(n and 0xFF) }
            else -> { head.write(0x80 or 127); for (s in 56 downTo 0 step 8) head.write(((n.toLong() shr s) and 0xFF).toInt()) }
        }
        val mask = ByteArray(4).also { rnd.nextBytes(it) }
        head.write(mask)
        val body = ByteArray(n) { (p[off + it].toInt() xor mask[it and 3].toInt()).toByte() }
        synchronized(out) { out.write(head.toByteArray()); out.write(body); out.flush() }
    }

    companion object {
        const val OP_CONT = 0; const val OP_TEXT = 1; const val OP_BIN = 2; const val OP_CLOSE = 8; const val OP_PING = 9; const val OP_PONG = 10
        private const val MAX_MSG = 1L shl 20
        private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        fun accept(key: String): String = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + GUID).toByteArray()))

        /** [onConnecting] exposes the raw socket before DNS/connect for probe cancellation.
         * Closing it prevents a late DNS result from connecting; platform DNS itself is not interruptible. */
        /** SHA-256 (base64) of each certificate's SubjectPublicKeyInfo; true if any is in [pins] (OkHttp CertificatePinner rule). */
        fun pinMatches(spkiDers: List<ByteArray>, pins: Set<String>): Boolean = spkiDers.any { der ->
            Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(der)) in pins
        }

        /** [spkiPins] non-null: after the normal TLS + hostname checks, the verified chain must contain one pinned key. */
        fun open(url: String, key: String, connectMs: Int = 10_000, spkiPins: Set<String>? = null, onConnecting: (Socket) -> Unit = {}): Open {
            val u = runCatching { URI(url) }.getOrNull() ?: return Open.Failed("bad url")
            if (u.userInfo != null || u.fragment != null || key.any { it == '\r' || it == '\n' }) return Open.Failed("invalid config")
            val tls = u.scheme == "wss"
            if (spkiPins != null && !tls) return Open.Failed("pinned route needs TLS") // before any network
            val host = u.host ?: return Open.Failed("bad url")
            if (!tls && !(u.scheme == "ws" && host == "127.0.0.1")) return Open.Failed("plain ws only to 127.0.0.1")
            val port = if (u.port > 0) u.port else if (tls) 443 else 80
            val path = (u.rawPath?.takeIf { it.isNotEmpty() } ?: "/") + (u.rawQuery?.let { "?$it" } ?: "")
            var s: Socket? = null
            return try {
                val raw = Socket()
                s = raw
                onConnecting(raw)
                raw.connect(InetSocketAddress(host, port), connectMs)
                raw.soTimeout = connectMs; raw.tcpNoDelay = true
                if (tls) {
                    val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, port, true) as SSLSocket
                    s = ssl
                    ssl.sslParameters = ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                    ssl.startHandshake()
                    if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.session)) throw SSLPeerUnverifiedException("host")
                    if (spkiPins != null) {
                        val chain: Array<Certificate> = ssl.session.peerCertificates
                        if (!pinMatches(chain.map { it.publicKey.encoded }, spkiPins)) throw SSLPeerUnverifiedException("pin")
                    }
                }
                val inp = BufferedInputStream(s.getInputStream(), 1 shl 14); val out = s.getOutputStream()
                val nonce = Base64.getEncoder().encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) })
                val req = "GET $path HTTP/1.1\r\nHost: $host${if (u.port > 0) ":$port" else ""}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: $nonce\r\nSec-WebSocket-Version: 13\r\nAuthorization: Bearer $key\r\n" +
                    "User-Agent: LiveCallTX\r\n\r\n"
                out.write(req.toByteArray(Charsets.UTF_8)); out.flush()
                val status = readLine(inp)
                val code = status.split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("bad status line")
                val h = HashMap<String, String>()
                while (true) { val l = readLine(inp); if (l.isEmpty()) break; h[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':').trim() }
                if (code != 101) { runCatching { s.close() }; return Open.Refused(code) }
                if (!h["upgrade"].equals("websocket", true) || h["sec-websocket-accept"] != accept(nonce)) throw IOException("bad upgrade")
                s.soTimeout = 0       // the server is quiet while nobody talks; a dead link shows up as a failed send
                Open.Ok(LiveSocket(s, inp, out))
            } catch (e: Exception) {
                runCatching { s?.close() }
                Open.Failed(e.javaClass.simpleName)            // never the message: it could carry the URL
            }
        }

        private fun readLine(inp: InputStream): String {
            val b = StringBuilder()
            while (true) {
                val x = inp.read(); if (x < 0) throw EOFException()
                if (x == '\n'.code) return b.toString()
                if (x != '\r'.code) b.append(x.toChar())
                if (b.length > 8192) throw IOException("header too long")
            }
        }
    }
}
