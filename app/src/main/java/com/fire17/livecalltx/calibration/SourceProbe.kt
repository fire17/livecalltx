package com.fire17.livecalltx.calibration

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import com.fire17.livecalltx.ReleaseGate
import com.fire17.livecalltx.diag.DiagStore
import java.util.concurrent.atomic.AtomicBoolean

/** Tries VOICE_DOWNLINK, VOICE_UPLINK and VOICE_CALL for 3 s each with plain RECORD_AUDIO and no special app role.
 * Keeps only: build exception class, STATE_INITIALIZED, start exception class, RECORDSTATE_RECORDING,
 * isClientSilenced and max |sample|. Every AudioRecord is released before the next source; the read buffer is wiped. */
class SourceProbe(private val onDone: (List<ProbeResult>) -> Unit) {
    private val running = AtomicBoolean(false)
    @Volatile private var current: AudioRecord? = null
    private var worker: Thread? = null

    @Synchronized fun start(): Boolean {
        if (!ReleaseGate.LOCAL_CALIBRATION_ENABLED) return false
        if (worker != null) return false
        running.set(true)
        worker = Thread({ loop() }, "lctx-source-probe").also { it.start() }
        return true
    }

    fun cancel() {
        if (!running.getAndSet(false)) return
        runCatching { current?.stop() }
        worker?.interrupt()
    }

    private fun loop() {
        val out = ArrayList<ProbeResult>()
        DiagStore.probeBegin()
        try {
            for ((source, name) in Probes.SOURCES) {
                if (!running.get()) break
                out += probe(source, name)
            }
        } finally {
            if (running.getAndSet(false)) onDone(out.toList())
        }
    }

    @SuppressLint("MissingPermission")
    private fun probe(source: Int, name: String): ProbeResult {
        var ar: AudioRecord? = null
        val buf = ShortArray(CalibrationCapture.BLOCK_SAMPLES)
        try {
            val input: AudioRecord = try {
                val min = AudioRecord.getMinBufferSize(CalibrationCapture.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val format = AudioFormat.Builder().setSampleRate(CalibrationCapture.RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
                AudioRecord.Builder().setAudioSource(source).setAudioFormat(format)
                    .setBufferSizeInBytes(maxOf(min * 4, CalibrationCapture.RATE)).build()
            } catch (e: Exception) {
                return ProbeResult(source, name, e.javaClass.simpleName, false, null, false, false, 0)
            }
            ar = input
            current = input
            val initialized = input.state == AudioRecord.STATE_INITIALIZED
            if (!initialized) return ProbeResult(source, name, null, false, null, false, false, 0)
            val startError = try { input.startRecording(); null } catch (e: Exception) { e.javaClass.simpleName }
            val recording = startError == null && input.recordingState == AudioRecord.RECORDSTATE_RECORDING
            var silenced = false
            var maxAbs = 0
            if (recording) {
                val end = System.nanoTime() + PROBE_MS * 1_000_000L
                while (running.get() && System.nanoTime() < end) {
                    val n = try { input.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING) } catch (_: Exception) { -1 }
                    if (n <= 0) break
                    DiagStore.probeLevel(source, Energy.rms(buf, n))
                    val p = Energy.peak(buf, n); if (p > maxAbs) maxAbs = p
                    buf.fill(0)
                    if (input.activeRecordingConfiguration?.isClientSilenced == true) silenced = true
                }
            }
            return ProbeResult(source, name, null, true, startError, recording, silenced, maxAbs)
        } finally {
            buf.fill(0)
            ar?.let { runCatching { it.stop() }; runCatching { it.release() } }
            current = null
        }
    }

    companion object { const val PROBE_MS = 3_000L }
}
