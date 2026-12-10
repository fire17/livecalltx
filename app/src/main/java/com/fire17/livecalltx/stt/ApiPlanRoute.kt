package com.fire17.livecalltx.stt

import java.net.URI
import java.security.MessageDigest

/**
 * v0.3.0: THE only place call audio may go. Real-call audio is sent only to the APIPlan live transcription route,
 * over TLS (wss), to the ONE host compiled in here (by SHA-256, so the host name is not in the public source), on
 * the fixed path, with the server's certificate chain pinned to the SPKI hashes below. No other host, no plain ws,
 * no fallback, no retry. The per-client key from the device store goes only in the upgrade's Authorization header.
 *
 * SPKI pins (SHA-256, base64), read from the live chain on 2026-12-10:
 *   Let's Encrypt YE1 (intermediate, to 2028-09-02), ISRG Root YE (to 2032-09-02), ISRG Root X2, ISRG Root X1.
 * The leaf is not pinned (it is renewed every ~90 days). A different CA => refused until a new reviewed build.
 */
object ApiPlanRoute : RealtimeTranscriber.Dialer {
    /** sha256(lowercase host) of the APIPlan live host. */
    const val HOST_SHA256 = "aeedaa046576dc8aa839f7d8c5f975d078b451c7296edf2918b0375e73cd95da"
    const val PATH = "/v1/audio/transcriptions/live"
    val SPKI_PINS: Set<String> = setOf(
        "brzvtCELCIZUo4sD/qPX0ccRtPsd3DY6RfmxpOU9oB4=", // Let's Encrypt YE1
        "sCkq5UWXjg+7mKu9lMhhYF5bGLsy7VI/UNW3tccdR7w=", // ISRG Root YE
        "diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI=", // ISRG Root X2
        "C5+lpZ7tcVwmwQIMcRtPbsQtWLABXhQzejna0wHFr8M=", // ISRG Root X1
    )

    private fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    /** True only for wss://<the APIPlan host>[:443]/v1/audio/transcriptions/live?... with no user info or fragment. */
    fun allows(url: String): Boolean = allowsFor(url, HOST_SHA256)

    /** Tests: the same rule for another host hash (the real host name is never written in this repository). */
    internal fun allowsFor(url: String, hostSha256: String): Boolean {
        val u = runCatching { URI(url) }.getOrNull() ?: return false
        val host = u.host?.lowercase() ?: return false
        return u.scheme == "wss" && u.userInfo == null && u.fragment == null && (u.port == -1 || u.port == 443) &&
            u.rawPath == PATH && sha256(host) == hostSha256
    }

    /** Opens the pinned socket, or refuses before any network for anything that is not the APIPlan route. */
    override fun dial(url: String, key: String): RealtimeTranscriber.Dial {
        if (!allows(url)) return RealtimeTranscriber.Dial.Failed
        return when (val open = LiveSocket.open(url, key, spkiPins = SPKI_PINS)) {
            is LiveSocket.Open.Ok -> RealtimeTranscriber.Dial.Ok(open.ws)
            is LiveSocket.Open.Refused -> RealtimeTranscriber.Dial.Refused(open.status)
            is LiveSocket.Open.Failed -> RealtimeTranscriber.Dial.Failed
        }
    }
}
