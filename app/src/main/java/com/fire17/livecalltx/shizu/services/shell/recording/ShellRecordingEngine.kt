/*
 * ShizuCallRecorder: FOSS Call recording powered through ADB/Shizuku!
 *  Copyright (C) 2026-present kitsumed (Med)
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
// Modified by fire17/livecalltx, 2026-12-09: the encoder/file sink is replaced by a PCM pipe sink. The capture loop,
// frame pool, load shedding, silence detection and isCaptureSilenced reporting are upstream's, unchanged, except that
// each source's client-silenced state is also sampled every SILENCED_SAMPLE_BLOCKS and carried in the frame flags.
// encoderLoop() became pipeLoop(): it writes each source as its OWN tagged frame (PcmFrames) to the app's pipe, never
// mixed or interleaved; the upstream PCM processor, ducking, clock and the hardware encoder are not ported (no file).
// Modified by fire17/livecalltx, 2026-12-10 (v0.2.1, all call types): accepts exactly the two ShellPolicy shapes; shape (b)
// (VOICE_COMMUNICATION + AudioPlayback, upstream's VoIP plan) starts only while the audio mode is a VoIP call, and a
// watchdog re-checks the mode every WATCHDOG_INTERVAL_MS, ending the session (VOIP_CALL_ENDED) the moment the call ends.
// Constructor seams (audio mode, sdk, sink, capture factory) let JVM tests drive the real engine with fakes.

package com.fire17.livecalltx.shizu.services.shell.recording

import android.media.AudioRecord
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import com.fire17.livecalltx.shizu.IRecordingCallback
import com.fire17.livecalltx.shizu.data.recording.RecordingFailure
import com.fire17.livecalltx.shizu.data.recording.RecordingPlan
import com.fire17.livecalltx.shizu.data.recording.CapturePlan
import com.fire17.livecalltx.shizu.services.shell.AudioModeSource
import com.fire17.livecalltx.shizu.services.shell.ShellAudioMode
import com.fire17.livecalltx.shizu.services.shell.ShellPolicy
import com.fire17.livecalltx.shizu.services.shell.VoipAudioMode
import com.fire17.livecalltx.shizu.services.shell.recording.capture.IAudioCapture
import com.fire17.livecalltx.shizu.tap.PcmFrames
import com.fire17.livecalltx.shizu.utils.AppLogger
import java.io.Closeable
import java.io.FileOutputStream
import java.nio.channels.WritableByteChannel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Owns the lifetime of one recording session, manage the recording state, and run the capture logic.
 *
 * On the app side, this may be referred as the "remote recording engine".
 */
class ShellRecordingEngine(
    /** livecalltx seam: the phone's audio mode (shell process). */
    private val modeSource: AudioModeSource = ShellAudioMode,
    /** livecalltx seam: Build.VERSION.SDK_INT. */
    private val sdkInt: Int = Build.VERSION.SDK_INT,
    /** livecalltx seam: how often a VoIP (shape b) session re-checks the audio mode. */
    private val watchdogIntervalMs: Long = WATCHDOG_INTERVAL_MS,
    /** livecalltx seam: opens the pipe for writing. */
    private val openSink: (ParcelFileDescriptor) -> WritableByteChannel = { outputFile: ParcelFileDescriptor -> FileOutputStream(outputFile.fileDescriptor).channel },
    /** livecalltx seam: builds a capture for a plan (upstream: plan.createCapture()). */
    private val captureFactory: (CapturePlan) -> IAudioCapture<*> = { it.createCapture() },
) {

    companion object {
        /**
         * Translates native [AudioRecord.read] error codes into human-readable strings.
         */
        private fun parseAudioRecordError(errorCode: Int): String {
            return when (errorCode) {
                AudioRecord.ERROR_INVALID_OPERATION -> "ERROR_INVALID_OPERATION"
                AudioRecord.ERROR_BAD_VALUE -> "ERROR_BAD_VALUE"
                AudioRecord.ERROR_DEAD_OBJECT -> "ERROR_DEAD_OBJECT"
                AudioRecord.ERROR -> "ERROR (GENERIC)"
                else -> "UNKNOWN_ERROR ($errorCode)"
            } + " ($errorCode)"
        }

        /** livecalltx: how often (in 20 ms blocks) each source's client-silenced state is sampled for the frame flags. */
        private const val SILENCED_SAMPLE_BLOCKS = 25L

        /** livecalltx: the VoIP-call watchdog period (shape b only). */
        const val WATCHDOG_INTERVAL_MS = 250L

        /** livecalltx: AudioPlayback (the playback-capture AudioPolicy) needs Android 14 (CapturePlan.AudioPlayback). */
        const val MIN_SDK_PLAYBACK_CAPTURE = 34

        /** livecalltx: which side a capture plan is (VOICE_UPLINK = me, VOICE_DOWNLINK / playback = far side). */
        fun sideOf(plan: CapturePlan): Int = when (plan) {
            is CapturePlan.AudioRecord -> PcmFrames.sideOfAudioSource(plan.audioSource)
            is CapturePlan.AudioPlayback -> PcmFrames.SIDE_FAR
        }
    }
    // Thread-safe flags for recording / paused state.
    private val recordingActive = AtomicBoolean(false)
    private val recordingPaused = AtomicBoolean(false)

    private var outputFile: Closeable? = null // livecalltx: the write end of the app's PCM pipe
    private var currentPlan: RecordingPlan? = null

    private var primaryCapture: IAudioCapture<*>? = null
    private var secondaryCapture: IAudioCapture<*>? = null

    private var captureThread: Thread? = null
    private var encoderThread: Thread? = null // livecalltx: runs pipeLoop()
    private var watchdogThread: Thread? = null // livecalltx: VoIP-call watchdog (shape b only)
    /**
     * Shutdown hook to finalize the recording session if the shell process exits unexpectedly.
     * Prevents leaving a corrupted recording file. (livecalltx: closes the pipe so the app sees the end.)
     */
    private val shutdownHookThread = Thread({
        if (recordingActive.get()) {
            // This lambda caller cannot be resolved from the stack trace on release builds.
            AppLogger.w("SCR:ShellRecordingEngine", "Shell process died unexpectedly with an active recording session. Finalizing recording...")
            stop()
        }
    }, "ShellRecordingEngine-ShutdownHook")

    /** livecalltx: replaces the encoder. Writes into the pipe only; nothing is written to disk. */
    private var pipeChannel: WritableByteChannel? = null

    /** livecalltx: latest client-silenced sample per source, carried in frame flags. */
    @Volatile private var primarySilencedFlag = false
    @Volatile private var secondarySilencedFlag = false

    private var recordingCallback: IRecordingCallback? = null

    // Make the pool size 2 second worth of audio frames (blocks). Calculation is in milliseconds.
    private val poolSize: Int = (2_000L / AudioConfig.BLOCK_DURATION_MS).toInt()
    private val emptyQueue = ArrayBlockingQueue<AudioFrame>(poolSize)
    private val readyQueue = ArrayBlockingQueue<AudioFrame>(poolSize)

    /**
     * Represents a single audio frame, containing the primary and secondary audio buffers.
     * @param hasSecondary Whether the frame should include a secondary buffer.
     */
    private class AudioFrame(hasSecondary: Boolean) {
        val primaryBuffer: ByteBuffer = ByteBuffer.allocateDirect(AudioConfig.BLOCK_SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
        val secondaryBuffer: ByteBuffer? = if (hasSecondary) {
            ByteBuffer.allocateDirect(AudioConfig.BLOCK_SIZE_BYTES).order(ByteOrder.nativeOrder())
        } else null

        var primaryRead: Int = 0
        var secondaryRead: Int = 0
    }

    fun start(outputFile: ParcelFileDescriptor, plan: RecordingPlan, callback: IRecordingCallback) =
        startSession(outputFile, { openSink(outputFile) }, plan, callback)

    /** livecalltx: [start] with the pipe as a Closeable + channel opener, so JVM tests can run the real engine. */
    internal fun startSession(outputFile: Closeable, sink: () -> WritableByteChannel, plan: RecordingPlan, callback: IRecordingCallback) {
        synchronized(this) {
            if (!recordingActive.compareAndSet(false, true)) {
                throw IllegalStateException("A recording session is already active.")
            }

            try {
                this.recordingCallback = callback
                this.outputFile = outputFile
                this.currentPlan = plan
                this.recordingPaused.set(false)

                // livecalltx: only the two allowed shapes; the VoIP shape only while the phone is in a VoIP call.
                // Checked BEFORE any capture (and so any AudioPolicy) is created.
                val shape = ShellPolicy.shapeOf(plan)
                val refusal = when {
                    shape == null -> RecordingFailure.CAPTURE_START_FAILED
                    shape == ShellPolicy.Shape.VOICE_COMMUNICATION_PLAYBACK && sdkInt < MIN_SDK_PLAYBACK_CAPTURE -> RecordingFailure.CAPTURE_START_FAILED
                    shape == ShellPolicy.Shape.VOICE_COMMUNICATION_PLAYBACK -> voipRefusal()
                    else -> null
                }
                if (refusal != null) {
                    reportFailure(refusal)
                    stop()
                    return
                }

                AppLogger.i(
                    "Recording session accepted. " +
                            "primary=${plan.primary}, " +
                            "secondary=${plan.secondary}, " +
                            "poolSize=$poolSize"
                )

                // Pre-allocate the object pool
                emptyQueue.clear()
                readyQueue.clear()
                repeat(poolSize) {
                    emptyQueue.add(AudioFrame(hasSecondary = plan.secondary != null))
                }

                // We create the capture objects
                primaryCapture = captureFactory(plan.primary)
                // Secondary capture is optional, so we only create it if the plan specifies a secondary source.
                secondaryCapture = plan.secondary?.let(captureFactory)

                // livecalltx: no encoder. Each source goes to the app's pipe as its own tagged PCM frames.
                pipeChannel = sink()
                primarySilencedFlag = false
                secondarySilencedFlag = false


                // We start both captures before starting to process the audio.
                // For dual-source (secondary), this help avoid mis-aligned audio streams.
                primaryCapture!!.start()
                secondaryCapture?.start()

                encoderThread = thread(name = "ShellRecordingEngine-PipeThread", isDaemon = true) {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND)
                    pipeLoop()
                }

                captureThread = thread(name = "ShellRecordingEngine-CaptureThread", isDaemon = true) {
                    // Set thread priority to reduce logging "RecordThread: buffer overflow" and audio glitches.
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                    captureLoop()
                }

                // Register the shutdown hook to finalize the recording session if the shell process exits unexpectedly.
                attachShutdownHook()

                // livecalltx: playback (media + voice) is captured ONLY while the VoIP call lasts.
                if (shape == ShellPolicy.Shape.VOICE_COMMUNICATION_PLAYBACK) {
                    watchdogThread = thread(name = "ShellRecordingEngine-VoipWatchdog", isDaemon = true) { watchdogLoop() }
                }

                AppLogger.i("Native audio capture started.")
            } catch (e: Throwable) { // Catch ALL (include low-level exceptions) that may occur.
                AppLogger.e("Failed to start native recording session.", e)
                reportFailure(RecordingFailure.CAPTURE_START_FAILED)
                // Stop the recording session to clean up resources and reset the state.
                stop()
            }
        }
    }

    /** livecalltx: null when the phone is in a VoIP call now, else the fixed refusal label. */
    private fun voipRefusal(): RecordingFailure? {
        val mode = modeSource.mode() ?: return RecordingFailure.AUDIO_MODE_UNREADABLE
        return if (VoipAudioMode.isVoip(mode, sdkInt)) null else RecordingFailure.NOT_IN_VOIP_CALL
    }

    /**
     * livecalltx: re-checks the audio mode every [watchdogIntervalMs] while a VoIP (shape b) session runs. The moment
     * the phone leaves IN_COMMUNICATION / COMMUNICATION_REDIRECT (or the mode becomes unreadable), the session ends:
     * stop() stops the playback capture and unregisters its AudioPolicy.
     */
    private fun watchdogLoop() {
        try {
            while (recordingActive.get()) {
                Thread.sleep(watchdogIntervalMs)
                if (!recordingActive.get()) return
                val refusal = voipRefusal() ?: continue
                reportFailure(if (refusal == RecordingFailure.NOT_IN_VOIP_CALL) RecordingFailure.VOIP_CALL_ENDED else refusal)
                stop()
                return
            }
        } catch (_: InterruptedException) {
            // stop() interrupts the watchdog.
        }
    }

    private fun captureLoop() {
        val primary = checkNotNull(primaryCapture)
        val secondary = secondaryCapture

        // Trash buffers for shedding load when the encoder is backed up
        // NOTE: WE MUST use allocateDirect() here because AudioRecord.read(ByteBuffer) requires a direct buffer. Else read() will always return 0.
        val trashPrimaryBuffer = ByteBuffer.allocateDirect(AudioConfig.BLOCK_SIZE_BYTES).order(ByteOrder.nativeOrder())
        val trashSecondaryBuffer = secondary?.let { ByteBuffer.allocateDirect(AudioConfig.BLOCK_SIZE_BYTES).order(ByteOrder.nativeOrder()) }

        var consecutivePrimarySilentBlocks = 0L
        var consecutiveSecondarySilentBlocks = 0L
        var primarySilenceWarned = false
        var secondarySilenceWarned = false
        var hasCapturedNonSilentAudio = false
        var droppedFrames = 0L
        var blockCounter = 0L // livecalltx

        try {
            while (recordingActive.get()) {
                // Try to get a clean buffer. If null, the encoder is lagging.
                val frame = emptyQueue.poll(5, TimeUnit.MILLISECONDS)

                val pBuffer = frame?.primaryBuffer ?: trashPrimaryBuffer
                val sBuffer = frame?.secondaryBuffer ?: trashSecondaryBuffer

                // [Primary Capture]
                // Clear the buffers before each read to ensure we don't have leftover data from previous reads.
                pBuffer.clear()
                val primaryRead = primary.read(pBuffer, AudioConfig.BLOCK_SIZE_BYTES)
                if (primaryRead < 0) throw IllegalStateException("Primary audio capture failed: ${parseAudioRecordError(primaryRead)}")
                blockCounter++
                if (blockCounter % SILENCED_SAMPLE_BLOCKS == 1L) {
                    primarySilencedFlag = primary.isCaptureSilenced() // livecalltx: carried in the frame flags
                    if (secondary != null) secondarySilencedFlag = secondary.isCaptureSilenced()
                }

                // We set the limit of the buffer to the number of bytes read, and reset the position to 0 so that the processor can read from the start of the buffer.
                if (primaryRead > 0) {
                    pBuffer.limit(primaryRead)
                    pBuffer.position(0)

                    if (isBufferSilent(pBuffer, primaryRead)) {
                        consecutivePrimarySilentBlocks++
                        if (consecutivePrimarySilentBlocks % AudioConfig.SILENCE_WARNING_INTERVAL_BLOCKS == 0L && !primarySilenceWarned) {
                            primarySilenceWarned = true
                            AppLogger.w("Primary capture (${primary.plan}) has been silent for the last $consecutivePrimarySilentBlocks blocks. Was Silenced By Android? --> ${primary.isCaptureSilenced()}")
                        }
                    } else {
                        hasCapturedNonSilentAudio = true
                        if (primarySilenceWarned) {
                            AppLogger.i("Primary capture (${primary.plan}) resumed audio after $consecutivePrimarySilentBlocks silent blocks.")
                            primarySilenceWarned = false
                        }
                        consecutivePrimarySilentBlocks = 0L
                    }
                }

                // [Secondary capture]
                var secondaryRead = 0
                if (secondary != null && sBuffer != null) {
                    sBuffer.clear()
                    secondaryRead = secondary.read(sBuffer, AudioConfig.BLOCK_SIZE_BYTES)

                    if (secondaryRead < 0) throw IllegalStateException("Secondary audio capture failed: ${parseAudioRecordError(secondaryRead)}")

                    if (secondaryRead > 0) {
                        sBuffer.limit(secondaryRead)
                        sBuffer.position(0)

                        if (isBufferSilent(sBuffer, secondaryRead)) {
                            consecutiveSecondarySilentBlocks++
                            if (consecutiveSecondarySilentBlocks % AudioConfig.SILENCE_WARNING_INTERVAL_BLOCKS == 0L && !secondarySilenceWarned) {
                                secondarySilenceWarned = true
                                AppLogger.w("Secondary capture (${secondary.plan}) has been silent for the last $consecutiveSecondarySilentBlocks blocks. Was Silenced By Android? --> ${secondary.isCaptureSilenced()}")
                            }
                        } else {
                            hasCapturedNonSilentAudio = true
                            if (secondarySilenceWarned) {
                                AppLogger.i("Secondary capture (${secondary.plan}) resumed audio after $consecutiveSecondarySilentBlocks silent blocks.")
                                secondarySilenceWarned = false
                            }
                            consecutiveSecondarySilentBlocks = 0L
                        }
                    }
                }

                // If both capture have been silent for X amount of time, and we never captured any audio before they became silent, consider the session as failed.
                if (!hasCapturedNonSilentAudio) {
                    val primaryFailed = consecutivePrimarySilentBlocks >= AudioConfig.SILENCE_FAILURE_INTERVAL_BLOCKS
                    val secondaryFailed = secondary == null || consecutiveSecondarySilentBlocks >= AudioConfig.SILENCE_FAILURE_INTERVAL_BLOCKS
                    if (primaryFailed && secondaryFailed) {
                        AppLogger.e("Both primary (${primary.plan}) and secondary (${secondary?.plan}) audio captures have been silent for over ${AudioConfig.SILENCE_FAILURE_INTERVAL_BLOCKS} blocks without ever capturing any audio. Stopping recording.")
                        reportFailure(RecordingFailure.CAPTURE_IS_SILENT)
                        stop()
                        return
                    }
                }

                // If we couldn't get a clean buffer from the pool, we drop the frame to prevent OS buffer overflow.
                if (frame == null) {
                    droppedFrames++
                    if (droppedFrames % 10 == 0L) AppLogger.w("Pipe reader is lagging behind. Capture loop dropped $droppedFrames frames to prevent OS overflow.")
                    continue
                }

                // If paused, recycle the frame without processing/adding to queue as to not advance the recording clock.
                if (recordingPaused.get()) {
                    emptyQueue.put(frame)
                    continue
                }

                frame.primaryRead = primaryRead
                frame.secondaryRead = secondaryRead
                readyQueue.put(frame) // Send to the pipe thread
            }
        } catch (t: Throwable) {
            if (recordingActive.get()) AppLogger.e("Audio capture loop failed.", t)
            reportFailure(RecordingFailure.CAPTURE_READ_FAILED)
            stop()
        }
    }

    /**
     * livecalltx: replaces upstream's encoderLoop(). Writes each source of each frame to the app's pipe as its OWN
     * tagged frame ([PcmFrames] header + the PCM16 samples exactly as AudioRecord returned them). No mixing, no
     * interleaving, no gain, no file. A closed/broken pipe (the app stopped reading) ends the session.
     */
    private fun pipeLoop() {
        val plan = currentPlan ?: return
        val channel = pipeChannel ?: return
        val primarySide = sideOf(plan.primary)
        val secondarySide = plan.secondary?.let { sideOf(it) }
        val header = ByteBuffer.allocateDirect(PcmFrames.HEADER_BYTES)

        var blocksRead = 0L

        fun writeFrame(side: Int, silenced: Boolean, pcm: ByteBuffer, bytes: Int) {
            // PCM16 samples are 2 bytes; never send half a sample.
            val usableBytes = bytes and -AudioConfig.PCM_BYTES_PER_SAMPLE
            if (usableBytes <= 0) return
            header.clear()
            PcmFrames.putHeader(header, side, if (silenced) PcmFrames.FLAG_CLIENT_SILENCED else 0, usableBytes)
            header.flip()
            pcm.limit(usableBytes)
            pcm.position(0)
            // Android ABIs are little-endian, so the nativeOrder() capture buffer IS PCM16 little-endian.
            while (header.hasRemaining()) channel.write(header)
            while (pcm.hasRemaining()) channel.write(pcm)
        }

        try {
            while (recordingActive.get() || !readyQueue.isEmpty()) {
                // Use poll with a timeout so it doesn't block forever if the session ends abruptly
                val frame = readyQueue.poll(100, TimeUnit.MILLISECONDS) ?: continue

                blocksRead++
                writeFrame(primarySide, primarySilencedFlag, frame.primaryBuffer, frame.primaryRead)
                val secondaryBuffer = frame.secondaryBuffer
                if (secondarySide != null && secondaryBuffer != null) {
                    writeFrame(secondarySide, secondarySilencedFlag, secondaryBuffer, frame.secondaryRead)
                }

                if (blocksRead % AudioConfig.LOG_INTERVAL_BLOCKS == 0L) {
                    AppLogger.d("Audio pipe running. blocks=$blocksRead")
                }

                // Return buffer to pool
                emptyQueue.put(frame)
            }
        } catch (t: Throwable) {
            if (recordingActive.get()) {
                AppLogger.e("Audio pipe loop failed.", t)
                reportFailure(RecordingFailure.CAPTURE_READ_FAILED)
            }
            stop()
        }
    }

    private fun isBufferSilent(buffer: ByteBuffer, byteCount: Int): Boolean {
        val sampleCount = byteCount / AudioConfig.PCM_BYTES_PER_SAMPLE
        if (sampleCount <= 0) return true

        // Process each sample in the buffer / block.
        val baseOffset = buffer.position()
        for (i in 0 until sampleCount) {
            // We read the sample as a short (16-bit PCM) and convert it to an int for comparison.
            val sample = buffer.getShort(baseOffset + i * AudioConfig.PCM_BYTES_PER_SAMPLE).toInt()
            val absSample = if (sample == Int.MIN_VALUE) Int.MAX_VALUE else abs(sample)
            // As soon as we find audio in any sample, stop checking the block and return.
            if (absSample > AudioConfig.SILENCE_FAILURE_AMPLITUDE) {
                return false
            }
        }
        return true
    }

    fun pause() {
        synchronized(this) {
            if (!recordingActive.get()) {
                AppLogger.w("pause() called without an active session.")
                return
            }

            if (!recordingPaused.compareAndSet(false, true)) {
                AppLogger.d("pause() ignored because session is already paused.")
                return
            }

            AppLogger.i("Native recording session paused.")
        }
    }

    fun resume() {
        synchronized(this) {
            if (!recordingActive.get()) {
                AppLogger.w("resume() called without an active session.")
                return
            }

            if (!recordingPaused.compareAndSet(true, false)) {
                AppLogger.d("resume() ignored because session is not paused.")
                return
            }

            AppLogger.i("Native recording session resumed.")
        }
    }

    fun stop() {
        synchronized(this) {
            val isActive = recordingActive.compareAndSet(true, false)
            val hasResources = primaryCapture != null || secondaryCapture != null || pipeChannel != null || outputFile != null

            if (!isActive && !hasResources) {
                AppLogger.d("stop() called without an active session and without resources.")
                return
            } else if (!isActive && hasResources) {
                AppLogger.w("stop() called without an active session, but resources are still allocated. Cleaning up resources.")
            }

            AppLogger.i("Stopping native recording session...")

            /*
             * Stop the audio captures first so blocking read() calls can return on the captureThread loop.
             */
            runCatching {
                primaryCapture?.stop()
            }.onFailure {
                AppLogger.w("Failed to stop primary audio capture.", it)
            }
            primaryCapture = null

            runCatching {
                secondaryCapture?.stop()
            }.onFailure {
                AppLogger.w("Failed to stop secondary audio capture.", it)
            }
            secondaryCapture = null

            val cThread = captureThread
            if (cThread != null && cThread !== Thread.currentThread()) {
                runCatching {
                    // Wait for up to 2 seconds for the capture thread to finish processing read.
                    cThread.join(2_000L)
                }.onFailure {
                    AppLogger.w("Failed waiting for capture thread shutdown.", it)
                }
            }
            captureThread = null

            val wThread = watchdogThread
            if (wThread != null && wThread !== Thread.currentThread()) wThread.interrupt()
            watchdogThread = null

            val eThread = encoderThread
            if (eThread != null && eThread !== Thread.currentThread()) {
                runCatching {
                    eThread.join(4_000L)
                }.onFailure {
                    AppLogger.w("Failed waiting for pipe thread shutdown.", it)
                }
            }
            encoderThread = null

            /*
             * livecalltx: at this point no more PCM is being written to the pipe (no encoder to finalize).
             */
            runCatching {
                pipeChannel?.close()
            }.onFailure {
                AppLogger.w("Failed to close the PCM pipe channel.", it)
            }

            pipeChannel = null
            currentPlan = null

            // We close the pipe descriptor last; the app's reader then sees end-of-stream.
            runCatching {
                outputFile?.close()
            }.onFailure {
                AppLogger.w("Failed to close the PCM pipe descriptor.", it)
            }

            outputFile = null
            recordingCallback = null
            recordingPaused.set(false)
            detachShutdownHook()

            AppLogger.i("Native recording session stopped.")
        }
    }

    /**
     * Register [shutdownHookThread] from the current VM/process.
     */
    private fun attachShutdownHook() {
        runCatching {
            Runtime.getRuntime().addShutdownHook(shutdownHookThread)
        }.onFailure {
            AppLogger.w("Failed to attach the recording shutdown hook. An unexpected process death may leave the pipe open.", it)
        }
    }

    /**
     * Unregister [shutdownHookThread] from the current VM/process.
     *
     * @returns true if the hook was previously registered and is now successfully removed, false otherwise, including for errors.
     */
    private fun detachShutdownHook(): Boolean {
        return runCatching { Runtime.getRuntime().removeShutdownHook(shutdownHookThread) }.getOrDefault(false)
    }

    /**
     * Reports a recording failure to the registered callback, if any.
     *
     * @param error The [RecordingFailure] to report.
     */
    private fun reportFailure(error: RecordingFailure) {
        runCatching {
            recordingCallback?.onRecordingFailure(error)
        }.onFailure {
            AppLogger.w("Failed to deliver recording failure callback.", it)
        }
    }
}