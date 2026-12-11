package com.fire17.livecalltx.stt

import android.content.Context
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.AudioTrackSink
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.Loggable
import org.webrtc.Logging
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * v0.3.5: the phone's WebRTC peer for ONE Live 1.1 session (io.github.webrtc-sdk:android, BSD-3-Clause).
 *  - Input: NEVER the microphone. The audio device's AudioRecord is switched off (setAudioRecordEnabled(false)) and every
 *    10 ms buffer comes from this side's Shizuku PCM ([LivePcmFeed], 16 kHz mono).
 *  - Output: Live's audio is never heard: the audio device's speaker is muted, so it writes only zeros. Playout stays
 *    on so WebRTC keeps decoding the remote track, which only feeds
 *    [SpeechGuard], which reports energy to [LiveCall] (cost guard: hang up).
 *  - No STUN/TURN servers are configured: ICE uses this phone's own candidates and the server's from its SDP answer.
 *  - WebRTC's own logging is replaced by a no-op logger at LS_NONE: nothing from it reaches logcat.
 * Every method is called off WebRTC's threads (LiveCall's own threads), so close() cannot deadlock a callback.
 */
class WebRtcPeer private constructor(private val ctx: Context, private val listener: LiveCall.Rtc.Listener) : LiveCall.Rtc {
    private val feed = LivePcmFeed()
    private val guard = SpeechGuard()
    @Volatile private var closed = false
    private var adm: JavaAudioDeviceModule? = null
    private var factory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var source: AudioSource? = null
    private var channel: DataChannel? = null
    @Volatile private var remote: AudioTrack? = null
    private val gathered = CountDownLatch(1)

    private val sink = AudioTrackSink { data, bits, rate, channels, frames, _ ->
        if (!closed && guard.feed(data, bits, rate, channels, frames)) listener.onRemoteSpeech()
    }

    private val observer = object : PeerConnection.Observer {
        override fun onSignalingChange(s: PeerConnection.SignalingState?) = Unit
        override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {
            if (s == PeerConnection.IceConnectionState.FAILED) failed()
        }
        override fun onConnectionChange(s: PeerConnection.PeerConnectionState?) {
            when (s) {
                PeerConnection.PeerConnectionState.CONNECTED -> if (!closed) listener.onConnected()
                PeerConnection.PeerConnectionState.FAILED -> failed()
                else -> Unit
            }
        }
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {
            if (s == PeerConnection.IceGatheringState.COMPLETE) gathered.countDown()
        }
        override fun onIceCandidate(c: IceCandidate?) = Unit
        override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) = Unit
        override fun onAddStream(s: MediaStream?) = Unit
        override fun onRemoveStream(s: MediaStream?) = Unit
        override fun onDataChannel(d: DataChannel?) = Unit
        override fun onRenegotiationNeeded() = Unit
        override fun onTrack(t: RtpTransceiver?) {
            val track = t?.receiver?.track() as? AudioTrack ?: return
            remote = track
            track.addSink(sink)
        }
    }

    private fun failed() { if (!closed) listener.onFailed() }

    private fun open(): Boolean {
        ensureInit(ctx)
        val a = JavaAudioDeviceModule.builder(ctx)
            .setInputSampleRate(LivePcmFeed.RATE)
            .setUseStereoInput(false)
            .setUseHardwareAcousticEchoCanceler(false)
            .setUseHardwareNoiseSuppressor(false)
            .setAudioBufferCallback { buffer, _, channels, _, _, captureNs -> feed.fill(buffer, channels); captureNs }
            .createAudioDeviceModule()
        adm = a
        a.setAudioRecordEnabled(false) // = WebRtcAudioRecord.setUseAudioRecord(false): never the microphone: the input is ONLY this side's Shizuku PCM
        a.setSpeakerMute(true)     // never play Live's audio on the phone
        val f = PeerConnectionFactory.builder().setAudioDeviceModule(a).createPeerConnectionFactory()
        factory = f
        val cfg = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        }
        val p = f.createPeerConnection(cfg, observer) ?: return false
        pc = p
        // The call audio as captured: no echo canceller, gain control, noise suppression or high-pass on top.
        val constraints = MediaConstraints().apply {
            listOf("googEchoCancellation", "googAutoGainControl", "googNoiseSuppression", "googHighpassFilter")
                .forEach { mandatory.add(MediaConstraints.KeyValuePair(it, "false")) }
        }
        val s = f.createAudioSource(constraints)
        source = s
        val track = f.createAudioTrack("lctx-audio", s)
        p.addTrack(track, listOf("lctx")) ?: return false
        val c = p.createDataChannel("oai-events", DataChannel.Init()) ?: return false
        channel = c
        c.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previous: Long) = Unit
            override fun onStateChange() = Unit
            override fun onMessage(b: DataChannel.Buffer?) {
                val buf = b ?: return
                if (buf.binary || closed) return
                val n = buf.data.remaining()
                if (n <= 0 || n > MAX_MSG) return
                val bytes = ByteArray(n).also { buf.data.get(it) }
                listener.onChannelText(String(bytes, Charsets.UTF_8))
            }
        })
        return true
    }

    override fun offer(): String? {
        val p = pc ?: return null
        val made = CountDownLatch(1)
        var created: SessionDescription? = null
        p.createOffer(object : SdpObserver {
            override fun onCreateSuccess(d: SessionDescription?) { created = d; made.countDown() }
            override fun onSetSuccess() = Unit
            override fun onCreateFailure(e: String?) { made.countDown() }
            override fun onSetFailure(e: String?) = Unit
        }, MediaConstraints())
        if (!made.await(5, TimeUnit.SECONDS)) return null
        val local = created ?: return null
        val set = CountDownLatch(1)
        var ok = false
        p.setLocalDescription(object : SdpObserver {
            override fun onCreateSuccess(d: SessionDescription?) = Unit
            override fun onSetSuccess() { ok = true; set.countDown() }
            override fun onCreateFailure(e: String?) = Unit
            override fun onSetFailure(e: String?) { set.countDown() }
        }, local)
        if (!set.await(5, TimeUnit.SECONDS) || !ok) return null
        // New Live's iceComplete(conn, 1500): the offer goes out after full gathering or 1.5 s, whichever is first.
        gathered.await(1500, TimeUnit.MILLISECONDS)
        return p.localDescription?.description ?: local.description
    }

    override fun answer(sdp: String): Boolean {
        val p = pc ?: return false
        p.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(d: SessionDescription?) = Unit
            override fun onSetSuccess() = Unit
            override fun onCreateFailure(e: String?) = Unit
            override fun onSetFailure(e: String?) = failed()
        }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
        return true
    }

    override fun push(samples16k: ShortArray) { if (!closed) feed.push(samples16k) }

    /** The order of the WebRTC Android sample (AppRTC): channel, peer, source, factory, then the audio device. */
    override fun close() {
        if (closed) return
        closed = true
        runCatching { remote?.removeSink(sink) }
        runCatching { channel?.unregisterObserver() }
        runCatching { channel?.dispose() }
        runCatching { pc?.dispose() }
        runCatching { source?.dispose() }
        runCatching { factory?.dispose() }
        runCatching { adm?.release() }
        feed.clear()
    }

    override fun toString() = "WebRtcPeer([redacted])"

    companion object {
        private const val MAX_MSG = 1 shl 20
        @Volatile private var initialized = false

        @Synchronized private fun ensureInit(ctx: Context) {
            if (initialized) return
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(ctx.applicationContext)
                    .setInjectableLogger(Loggable { _, _, _ -> }, Logging.Severity.LS_NONE)
                    .createInitializationOptions())
            initialized = true
        }

        /** The factory [LiveCall] uses on the phone: one peer per call side, or null when WebRTC could not start. */
        fun factory(ctx: Context): LiveCall.Rtc.Factory = LiveCall.Rtc.Factory { _, listener ->
            val peer = WebRtcPeer(ctx.applicationContext, listener)
            if (runCatching { peer.open() }.getOrDefault(false)) peer else { peer.close(); null }
        }
    }
}
