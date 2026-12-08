package com.fire17.livecalltx.audio

import android.annotation.SuppressLint
import com.fire17.livecalltx.ReleaseGate
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import java.util.concurrent.atomic.AtomicBoolean

/** Pilot/CallREC capture: one source, VR then MIC, immediate frames. No AEC/NS is created.
 * Accessibility binding may permit concurrent mic capture, but OEM/carrier policy can still silence it. */
class Capture(private val onFrame: (ShortArray, Int, String) -> Unit, private val onEvent: (String) -> Unit) {
    private val running = AtomicBoolean(false)
    @Volatile private var record: AudioRecord? = null
    private var worker: Thread? = null

    @Synchronized fun start() {
        if (!ReleaseGate.REAL_AUDIO_NETWORK_ENABLED) { onEvent("capture_error:blocked_offline_release"); return }
        if (worker?.isAlive == true) return
        running.set(true)
        worker = Thread({ run() }, "lctx-capture").also { it.start() }
    }
    fun stop() { running.set(false); runCatching { record?.stop() }; worker?.interrupt() }

    @SuppressLint("MissingPermission")
    private fun open(source: Int, hz: Int): AudioRecord? {
        var ar: AudioRecord? = null
        return try {
            val min = AudioRecord.getMinBufferSize(hz, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) return null
            val format = AudioFormat.Builder().setSampleRate(hz).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            val builder = AudioRecord.Builder().setAudioSource(source).setAudioFormat(format).setBufferSizeInBytes(maxOf(min * 4, hz))
            if (Build.VERSION.SDK_INT >= 30) builder.setPrivacySensitive(false)
            val input = builder.build(); ar = input
            if (input.state != AudioRecord.STATE_INITIALIZED) { input.release(); return null }
            input.startRecording()
            if (input.recordingState != AudioRecord.RECORDSTATE_RECORDING) { input.release(); return null }
            input
        } catch (_: Exception) { runCatching { ar?.release() }; null }
    }
    private fun run() {
        var input: AudioRecord? = null
        try {
            var hz = 48_000; var source = "VOICE_RECOGNITION"
            outer@ for ((candidate, label) in listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION to "VOICE_RECOGNITION", MediaRecorder.AudioSource.MIC to "MIC")) {
                for (rate in listOf(48_000, 16_000)) {
                    if (!running.get()) return
                    input = open(candidate, rate)
                    if (input != null) { hz = rate; source = label; break@outer }
                }
            }
            val ar = input ?: run { onEvent("capture_error:source_refused"); return }
            record = ar; onEvent("source:$source@$hz")
            val buf = ShortArray(hz / 10)
            var wasSilenced = false
            while (running.get() && !Thread.currentThread().isInterrupted) {
                val n = ar.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
                if (!running.get()) break
                if (n <= 0) { onEvent("discontinuity:read_error"); onEvent("capture_error:read"); break }
                val silenced = ar.activeRecordingConfiguration?.isClientSilenced == true
                if (silenced != wasSilenced) { onEvent("discontinuity:${if (silenced) "silenced" else "resumed"}"); wasSilenced = silenced }
                // Silenced frames do not masquerade as proof of working in-call capture.
                if (!silenced) onFrame(buf.copyOf(n), hz, source)
            }
        } catch (_: Exception) { if (running.get()) onEvent("capture_error:failed") }
        finally {
            runCatching { input?.stop() }; runCatching { input?.release() }
            record = null; running.set(false); onEvent("capture:stopped")
        }
    }
}
