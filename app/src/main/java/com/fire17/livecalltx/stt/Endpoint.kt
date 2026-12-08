package com.fire17.livecalltx.stt

import java.net.URI
import java.net.URLEncoder

object Endpoint {
    private fun host(raw: String): String {
        val text = raw.trim().trimEnd('/')
        val u = URI(if (text.contains("://")) text else "https://$text")
        require(u.scheme in setOf("https", "wss") && !u.host.isNullOrBlank() && u.userInfo == null && u.query == null && u.fragment == null && u.path.orEmpty() in setOf("", "/")) { "Host only, TLS required" }
        return u.rawAuthority
    }
    fun enroll(raw: String) = "https://${host(raw)}/v1/keys/enroll"
    fun live(raw: String, model: String = "gpt-4o-transcribe", realtime: String = "gpt-realtime-2.1"): String {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        return "wss://${host(raw)}/v1/audio/transcriptions/live?language=he&model=${enc(model.trim())}" +
            if (realtime.isBlank()) "" else "&rt=${enc(realtime.trim())}"
    }
}
