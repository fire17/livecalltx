package com.fire17.livecalltx.stt

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * v0.3.5: the ONE HTTPS client of the app, for exactly two Live 1.1 requests on the pinned APIPlan host:
 * POST /v1/live/calls (the SDP offer) and POST /v1/live/calls/clc_…/hangup. Same discipline as [LiveSocket]:
 * refused before any network unless [ApiPlanRoute.allowsLive] says yes; TLS with SNI + hostname check + the SPKI pins
 * BEFORE a single request byte (so the key is never sent to an unpinned server); `Connection: close`; nothing logged.
 * Errors return status 0 and never carry a message (it could hold the URL).
 */
object LiveHttp : LiveCall.Http {
    private const val MAX_BODY = 128 * 1024
    private val NONE = LiveCall.Resp(0, "", null)

    override fun post(url: String, key: String, contentType: String?, headers: Map<String, String>, body: ByteArray): LiveCall.Resp {
        if (!ApiPlanRoute.allowsLive(url, ApiPlanRoute.LivePath.CALLS) && !ApiPlanRoute.allowsLive(url, ApiPlanRoute.LivePath.HANGUP)) return NONE
        val u = runCatching { URI(url) }.getOrNull() ?: return NONE
        val host = u.host ?: return NONE
        val port = if (u.port > 0) u.port else 443
        val values = headers.keys + headers.values + key + (contentType ?: "")
        if (values.any { v -> v.any { it == '\r' || it == '\n' } }) return NONE
        var s: Socket? = null
        return try {
            val raw = Socket()
            s = raw
            raw.connect(InetSocketAddress(host, port), 10_000)
            raw.soTimeout = 15_000; raw.tcpNoDelay = true
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, port, true) as SSLSocket
            s = ssl
            ssl.sslParameters = ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            ssl.startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.session)) throw SSLPeerUnverifiedException("host")
            if (!LiveSocket.pinMatches(ssl.session.peerCertificates.map { it.publicKey.encoded }, ApiPlanRoute.SPKI_PINS)) {
                throw SSLPeerUnverifiedException("pin")
            }
            val req = StringBuilder()
                .append("POST ").append(u.rawPath).append(" HTTP/1.1\r\n")
                .append("Host: ").append(host).append(if (u.port > 0) ":$port" else "").append("\r\n")
                .append("Authorization: Bearer ").append(key).append("\r\n")
                .append("User-Agent: LiveCallTX\r\nConnection: close\r\n")
                .append("Content-Length: ").append(body.size).append("\r\n")
            if (contentType != null) req.append("Content-Type: ").append(contentType).append("\r\n")
            headers.forEach { (k, v) -> req.append(k).append(": ").append(v).append("\r\n") }
            req.append("\r\n")
            val out = BufferedOutputStream(ssl.outputStream)
            out.write(req.toString().toByteArray(Charsets.UTF_8)); out.write(body); out.flush()
            val inp = BufferedInputStream(ssl.inputStream, 1 shl 14)
            val status = readLine(inp).split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("status")
            val h = HashMap<String, String>()
            while (true) { val l = readLine(inp); if (l.isEmpty()) break; h[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':').trim() }
            val bytes = when {
                h["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true -> chunked(inp)
                h["content-length"] != null -> fixed(inp, h["content-length"]?.toIntOrNull() ?: throw IOException("length"))
                else -> untilClose(inp)
            }
            LiveCall.Resp(status, String(bytes, Charsets.UTF_8), h["location"], h["x-apiplan-live-engine"]?.take(32))
        } catch (_: Exception) {
            NONE
        } finally {
            runCatching { s?.close() }
        }
    }

    private fun fixed(inp: InputStream, n: Int): ByteArray {
        if (n < 0 || n > MAX_BODY) throw IOException("too large")
        val b = ByteArray(n); var o = 0
        while (o < n) { val r = inp.read(b, o, n - o); if (r < 0) throw EOFException(); o += r }
        return b
    }

    private fun untilClose(inp: InputStream): ByteArray {
        val out = ByteArrayOutputStream(); val buf = ByteArray(4096)
        while (true) { val r = inp.read(buf); if (r < 0) break; out.write(buf, 0, r); if (out.size() > MAX_BODY) throw IOException("too large") }
        return out.toByteArray()
    }

    private fun chunked(inp: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val n = readLine(inp).substringBefore(';').trim().toIntOrNull(16) ?: throw IOException("chunk")
            if (n == 0) { while (readLine(inp).isNotEmpty()) Unit; break }
            out.write(fixed(inp, n)); readLine(inp)
            if (out.size() > MAX_BODY) throw IOException("too large")
        }
        return out.toByteArray()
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
