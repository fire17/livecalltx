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

    // ---------------- v0.3.5: Live 1.1 over WebRTC (notes/PHONE-LIVE-1.1-PROTOCOL.md) ----------------
    // Signaling, sideband and hang-up go ONLY to these three paths on the SAME pinned host, with the same SPKI pins.
    // The media (ICE/RTP) goes wherever the server's SDP answer says: the one exception the MIND confirmed.

    const val LIVE_CALLS = "/v1/live/calls"
    enum class LivePath { CALLS, SIDEBAND, HANGUP }
    private const val CLC = "clc_[A-Za-z0-9_-]{1,128}"
    private val SIDEBAND_PATH = Regex("^$LIVE_CALLS/$CLC/sideband$")
    private val HANGUP_PATH = Regex("^$LIVE_CALLS/$CLC/hangup$")

    /** True only for: https POST /v1/live/calls, wss /v1/live/calls/clc_…/sideband, https POST /v1/live/calls/clc_…/hangup
     * on the pinned host (port 443, no user info, query or fragment). */
    fun allowsLive(url: String, path: LivePath): Boolean = allowsLiveFor(url, HOST_SHA256, path)

    /** Tests: the same rule for another host hash. */
    internal fun allowsLiveFor(url: String, hostSha256: String, path: LivePath): Boolean {
        val u = runCatching { URI(url) }.getOrNull() ?: return false
        val host = u.host?.lowercase() ?: return false
        val p = u.rawPath ?: return false
        val pathOk = when (path) {
            LivePath.CALLS -> p == LIVE_CALLS
            LivePath.SIDEBAND -> SIDEBAND_PATH.matches(p)
            LivePath.HANGUP -> HANGUP_PATH.matches(p)
        }
        val scheme = if (path == LivePath.SIDEBAND) "wss" else "https"
        return u.scheme == scheme && u.userInfo == null && u.rawQuery == null && u.fragment == null &&
            (u.port == -1 || u.port == 443) && pathOk && sha256(host) == hostSha256
    }

    /** The Live sideband WebSocket: pinned TLS, or refused before any network. */
    fun dialLive(url: String, key: String): RealtimeTranscriber.Dial {
        if (!allowsLive(url, LivePath.SIDEBAND)) return RealtimeTranscriber.Dial.Failed
        return when (val open = LiveSocket.open(url, key, spkiPins = SPKI_PINS)) {
            is LiveSocket.Open.Ok -> RealtimeTranscriber.Dial.Ok(open.ws)
            is LiveSocket.Open.Refused -> RealtimeTranscriber.Dial.Refused(open.status)
            is LiveSocket.Open.Failed -> RealtimeTranscriber.Dial.Failed
        }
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
