package com.fire17.livecalltx.stt

import java.net.URI
import java.net.URLEncoder

object Endpoint {
    private fun host(raw: String): String {
        val text = raw.trim().trimEnd('/')
        val u = URI(if (text.contains("://")) text else "https://$text")
        require(u.scheme in setOf("https", "wss") && !u.host.isNullOrBlank() && u.userInfo == null) { "Host only, TLS required" }
        return u.rawAuthority
    }
    /** Accepts a bare host or a pasted https/wss URL (path/query dropped); returns host[:port] only. */
    fun normalizeHost(raw: String): String = if (raw.isBlank()) "" else host(raw)
    fun enroll(raw: String) = "https://${host(raw)}/v1/keys/enroll"
    /** v0.3.4: `rt` is ignored by the APIPlan route, so it is no longer sent by default (empty = omitted). */
    fun live(raw: String, model: String = "gpt-4o-transcribe", realtime: String = "", engine: String = ""): String {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        return "wss://${host(raw)}/v1/audio/transcriptions/live?language=he&model=${enc(model.trim())}" +
            (if (realtime.isBlank()) "" else "&rt=${enc(realtime.trim())}") +
            // v0.3.4: Live adds ONE query arg on the same pinned path; Realtime sends none.
            (if (engine.isBlank()) "" else "&engine=${enc(engine.trim())}")
    }
}
