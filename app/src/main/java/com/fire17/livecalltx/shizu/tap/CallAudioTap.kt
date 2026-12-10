/*
 * LiveCallTX: a fork of ShizuCallRecorder (https://github.com/kitsumed/ShizuCallRecorder).
 *  Copyright (C) 2026 fire17. Part of a modified version of ShizuCallRecorder, Copyright (C) 2026-present kitsumed (Med).
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
// New in fire17/livecalltx, 2026-12-09: the app side of the ported capture. It replaces upstream's
// RecordingSession/RecordingForegroundService file sink with a pipe reader. Bind, permission and binder death are
// upstream's ShizukuConnectionManager, unchanged.
// Modified by fire17/livecalltx, 2026-12-10 (v0.2.1, all call types): the plan is chosen like upstream: AudioModeResolver
// .isVoipAudioModeWithRetry() (700 ms bound) -> RecordingPlanResolver.resolve(UPLINK_DOWNLINK, isVoip, playback allowed
// = CapturePlan.AudioPlayback.isSupportedForAndroidVersion(), upstream's default). Only the FIRST failure label is kept.

package com.fire17.livecalltx.shizu.tap

import android.content.Context
import android.os.ParcelFileDescriptor
import com.fire17.livecalltx.shizu.IRecordingCallback
import com.fire17.livecalltx.shizu.IShellService
import com.fire17.livecalltx.shizu.data.recording.CapturePlan
import com.fire17.livecalltx.shizu.data.recording.RecordingFailure
import com.fire17.livecalltx.shizu.data.recording.RecordingPlan
import com.fire17.livecalltx.shizu.data.recording.RecordingSource
import com.fire17.livecalltx.shizu.integrations.shizuku.ShizukuConnectionManager
import com.fire17.livecalltx.shizu.services.recording.RecordingPlanResolver
import com.fire17.livecalltx.shizu.services.shell.ShellPolicy
import com.fire17.livecalltx.shizu.system.audio.AudioModeResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds

/**
 * Live call audio, one stream per side, from the Shizuku shell service:
 *  - [frames] (SIDE_ME = VOICE_UPLINK, SIDE_FAR = VOICE_DOWNLINK): 16 kHz mono PCM16 blocks, as a Flow per side.
 *  - [Listener.onFrame]: the same frames as a callback (on the reader thread).
 *  - every frame also passes [TranscriberWiring.route] (gated OFF in this build).
 * Nothing is written to disk, logged or sent anywhere. Frames live in memory only while being consumed.
 */
object CallAudioTap {
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

    enum class ShizukuState { NOT_INSTALLED, NOT_RUNNING, PERMISSION_NEEDED, CONNECTED }

    /** Fixed end labels (never free text). */
    const val END_PIPE_CLOSED = "PIPE_ENDED"
    const val END_READ_ERROR = "PIPE_READ_ERROR"
    const val END_BINDER_DIED = "BINDER_DIED"
    const val END_STOPPED = "STOPPED"

    private val flows = Array(3) {
        MutableSharedFlow<PcmFrames.Frame>(replay = 0, extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    }

    /** Frames of one side (PcmFrames.SIDE_ME / SIDE_FAR / SIDE_MIXED). Hot; drops the oldest if a collector lags. */
    fun frames(side: Int): SharedFlow<PcmFrames.Frame> = flows[side].asSharedFlow()

    fun isInstalled(ctx: Context): Boolean =
        ShizukuConnectionManager.getPackageName(ctx) != null ||
            runCatching { ctx.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0) }.isSuccess

    fun shizukuState(ctx: Context): ShizukuState = when {
        ShizukuConnectionManager.isAvailable() ->
            if (ShizukuConnectionManager.hasPermission(ctx)) ShizukuState.CONNECTED else ShizukuState.PERMISSION_NEEDED
        isInstalled(ctx) -> ShizukuState.NOT_RUNNING
        else -> ShizukuState.NOT_INSTALLED
    }

    /** Same, but if Shizuku is installed, first waits briefly for its binder (it arrives shortly after app start). */
    suspend fun shizukuStateWaiting(ctx: Context): ShizukuState {
        if (!ShizukuConnectionManager.isAvailable() && isInstalled(ctx)) {
            ShizukuConnectionManager.waitForServer(timeout = 1500.milliseconds)
        }
        return shizukuState(ctx)
    }

    /** The capture plan for the call happening now, and its shape (CELLULAR or VOIP). */
    class Choice(val plan: RecordingPlan, val shape: ShellPolicy.Shape)

    /**
     * Upstream's selection: a VoIP audio mode (checked with upstream's 700 ms retry) and playback capture supported
     * (Android 14+) -> the VoIP plan VOICE_COMMUNICATION (me) + AudioPlayback (far side); otherwise the cellular plan
     * VOICE_UPLINK (me) + VOICE_DOWNLINK (far side).
     */
    suspend fun choosePlan(ctx: Context): Choice {
        val isVoip = AudioModeResolver(ctx.applicationContext).isVoipAudioModeWithRetry()
        val plan = RecordingPlanResolver.resolve(RecordingSource.UPLINK_DOWNLINK, isVoip, CapturePlan.AudioPlayback.isSupportedForAndroidVersion())
        return Choice(plan, checkNotNull(ShellPolicy.shapeOf(plan)) { "unexpected plan shape" })
    }

    interface Listener {
        /** One frame of one side, on the reader thread. Do not keep [PcmFrames.Frame.samples] past the call. */
        fun onFrame(frame: PcmFrames.Frame)
        /** The session ended: a RecordingFailure name or one of the END_ labels. Called once. */
        fun onEnded(reason: String)
    }

    /**
     * Binds the shell service (asking for the Shizuku permission if needed), creates the pipe and starts the
     * [choice] plan (see [choosePlan]): upstream's UPLINK_DOWNLINK plan, cellular or VoIP.
     * Throws on bind/permission/start refusal. Capture-start failures inside the shell arrive via [Listener.onEnded].
     */
    suspend fun start(ctx: Context, listener: Listener, choice: Choice): Session {
        val app = ctx.applicationContext
        val ended = AtomicBoolean(false)
        val endOnce: (String) -> Unit = { r -> if (ended.compareAndSet(false, true)) listener.onEnded(r) }
        val manager = ShizukuConnectionManager(app) { endOnce(END_BINDER_DIED) }
        val service = manager.getShellService()
        val plan = choice.plan
        val pipe = ParcelFileDescriptor.createPipe()
        val session = Session(manager, service, pipe[0], endOnce)
        try {
            withContext(Dispatchers.IO) { service.startRecording(pipe[1], plan, session.callback) }
        } catch (t: Throwable) {
            runCatching { pipe[0].close() }
            manager.unbind()
            throw t
        } finally {
            runCatching { pipe[1].close() } // the shell process holds its own copy of the write end
        }
        session.startReader(listener)
        return session
    }

    class Session internal constructor(
        private val manager: ShizukuConnectionManager,
        private val service: IShellService,
        private val readEnd: ParcelFileDescriptor,
        private val endOnce: (String) -> Unit,
    ) {
        private val stopped = AtomicBoolean(false)
        @Volatile private var failure: String? = null

        internal val callback = object : IRecordingCallback.Stub() {
            override fun onRecordingFailure(error: RecordingFailure) { if (failure == null) failure = error.name }
        }

        internal fun startReader(listener: Listener) {
            thread(name = "lctx-shizu-pipe", isDaemon = true) {
                var end = END_PIPE_CLOSED
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(readEnd).use { input ->
                        val reader = PcmFrames.Reader(BufferedInputStream(input, 8192))
                        while (true) {
                            val frame = reader.next() ?: break
                            flows[frame.side].tryEmit(frame)
                            listener.onFrame(frame)
                            TranscriberWiring.route(frame.side, frame.samples)
                        }
                    }
                } catch (t: Throwable) {
                    if (!stopped.get()) end = END_READ_ERROR
                }
                // Give the failure callback (sent just before the shell closes the pipe) a moment to land.
                if (failure == null && !stopped.get()) runCatching { Thread.sleep(150) }
                endOnce(if (stopped.get()) END_STOPPED else failure ?: end)
            }
        }

        /** Stops the shell capture, closes the pipe and unbinds. Safe to call more than once, from any thread. */
        fun stop() {
            if (!stopped.compareAndSet(false, true)) return
            thread(name = "lctx-shizu-stop", isDaemon = true) {
                runCatching { service.stopRecording() }
                runCatching { readEnd.close() }
                manager.unbind()
            }
        }
    }
}
