package com.fire17.livecalltx.calibration

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import com.fire17.livecalltx.ReleaseGate
import java.util.concurrent.atomic.AtomicBoolean

/** Calibration only. R = VOICE_RECOGNITION (raw: no effect is attached), N = VOICE_COMMUNICATION (platform AEC/NS), both 16 kHz mono,
 * opened together for the whole run. Per 100 ms block only RMS(R), RMS(N), peak(R) and the silenced flags are
 * kept; the two reused read buffers are wiped right after each block and at the end. Nothing is written anywhere.
 * The run is three 20 s steps, hard-capped at MAX_RUN_MS wall time. Stop/cancel releases everything exactly once. */
class CalibrationCapture(private val listener: Listener) {
    interface Listener {
        /** step 1..3, whole seconds left in that step. Called from the worker thread. */
        fun onTick(step: Int, secondsLeft: Int)
        fun onDone(blocks: List<Block>)
        fun onError(reason: String)
    }

    private val running = AtomicBoolean(false)
    private val released = AtomicBoolean(false)
    @Volatile private var recR: AudioRecord? = null
    @Volatile private var recN: AudioRecord? = null
    private var worker: Thread? = null

    @Synchronized fun start(): Boolean {
        if (!ReleaseGate.LOCAL_CALIBRATION_ENABLED) return false
        if (worker != null) return false // one run per instance
        running.set(true)
        worker = Thread({ loop() }, "lctx-calibration").also { it.start() }
        return true
    }

    /** Ends the run early; the worker releases both records and reports nothing further. */
    fun cancel() {
        if (!running.getAndSet(false)) return
        runCatching { recR?.stop() }; runCatching { recN?.stop() }
        worker?.interrupt()
    }

    @SuppressLint("MissingPermission")
    private fun open(source: Int): AudioRecord? {
        var ar: AudioRecord? = null
        return try {
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) return null
            val format = AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            val input = AudioRecord.Builder().setAudioSource(source).setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(min * 4, RATE)).build()
            ar = input
            if (input.state != AudioRecord.STATE_INITIALIZED) { input.release(); return null }
            input
        } catch (_: Exception) { runCatching { ar?.release() }; null }
    }

    private fun readFull(ar: AudioRecord, buf: ShortArray): Int {
        var got = 0
        while (got < buf.size && running.get()) {
            val n = ar.read(buf, got, buf.size - got, AudioRecord.READ_BLOCKING)
            if (n <= 0) return if (got > 0) got else n
            got += n
        }
        return got
    }

    private fun loop() {
        val blocks = ArrayList<Block>(STEPS * BLOCKS_PER_STEP)
        val bufR = ShortArray(BLOCK_SAMPLES)
        val bufN = ShortArray(BLOCK_SAMPLES)
        var failure: String? = null
        try {
            val r = open(MediaRecorder.AudioSource.VOICE_RECOGNITION) ?: run { failure = "source_r"; return }
            recR = r
            val n = open(MediaRecorder.AudioSource.VOICE_COMMUNICATION) ?: run { failure = "source_n"; return }
            recN = n
            r.startRecording(); n.startRecording()
            if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) { failure = "start_r"; return }
            if (n.recordingState != AudioRecord.RECORDSTATE_RECORDING) { failure = "start_n"; return }
            val began = SystemClock.elapsedRealtime()
            var lastTick = -1
            while (running.get() && blocks.size < STEPS * BLOCKS_PER_STEP) {
                if (SystemClock.elapsedRealtime() - began > MAX_RUN_MS) { failure = "timeout"; break }
                val step = blocks.size / BLOCKS_PER_STEP + 1
                val left = (BLOCKS_PER_STEP - blocks.size % BLOCKS_PER_STEP + 9) / 10
                val tick = step * 1000 + left
                if (tick != lastTick) { lastTick = tick; listener.onTick(step, left) }
                val gotR = readFull(r, bufR)
                val gotN = readFull(n, bufN)
                if (!running.get()) break
                if (gotR <= 0 || gotN <= 0) { failure = "read"; break }
                val silencedR = r.activeRecordingConfiguration?.isClientSilenced == true
                val silencedN = n.activeRecordingConfiguration?.isClientSilenced == true
                blocks += Block(step, Energy.rms(bufR, gotR), Energy.rms(bufN, gotN), Energy.peak(bufR, gotR), silencedR, silencedN)
                bufR.fill(0); bufN.fill(0) // PCM is gone before the next read
            }
        } catch (_: Exception) {
            failure = "failed"
        } finally {
            bufR.fill(0); bufN.fill(0)
            releaseOnce()
            val wasRunning = running.getAndSet(false)
            if (wasRunning) {
                val f = failure
                if (f == null || (f == "timeout" && blocks.isNotEmpty())) listener.onDone(blocks.toList()) else listener.onError(f)
            }
        }
    }

    private fun releaseOnce() {
        if (!released.compareAndSet(false, true)) return
        recR?.let { runCatching { it.stop() }; runCatching { it.release() } }
        recN?.let { runCatching { it.stop() }; runCatching { it.release() } }
        recR = null; recN = null
    }

    companion object {
        const val RATE = 16_000
        const val BLOCK_SAMPLES = RATE / 10 // 100 ms
        const val STEPS = 3
        const val BLOCKS_PER_STEP = Scoring.STEP_SECONDS * 10
        const val MAX_RUN_MS = 75_000L
    }
}
