package com.fire17.livecalltx.call

import android.content.Context
import android.media.MediaRecorder
import com.fire17.livecalltx.diag.DiagStore
import com.fire17.livecalltx.shizu.services.shell.ShellPolicy
import com.fire17.livecalltx.shizu.tap.CallAudioTap
import com.fire17.livecalltx.shizu.tap.LevelMeter
import com.fire17.livecalltx.shizu.tap.PcmFrames
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.CopyOnWriteArraySet

/**
 * v0.3.1: the ONE owner of the Shizuku call capture. The shell engine runs one session at a time, so a second
 * CallAudioTap.start() is refused (v0.3.0 bug: the visualizer started its own capture during the watcher's call,
 * got IllegalStateException and fell back to the mic). Now every screen goes through [startOrAttach]:
 *  - no live session -> it starts one (the only CallAudioTap.start call in the app) and becomes the owner;
 *  - a live session -> it ATTACHES as a viewer and never starts a second one. If the call watcher arrives while the
 *    visualizer owns the session, the watcher adopts it (so leaving the visualizer cannot end the call's capture).
 * Viewers get each side's level (one number per 50 ms) and the end reason. Numbers only reach DiagStore.
 */
object CaptureHub {
    enum class Owner { WATCHER, VISUALIZER }
    enum class Outcome { STARTED, ATTACHED }

    fun interface Handle { fun stop() }

    interface Viewer {
        fun onLevel(side: Int, db: Double, silenced: Boolean)
        fun onEnded(reason: String) {}
    }

    /** How a session is chosen and started (Android: [AndroidStarter]; tests: a fake). */
    interface Starter {
        suspend fun choose(): CallAudioTap.Choice
        suspend fun start(choice: CallAudioTap.Choice, listener: CallAudioTap.Listener): Handle
    }

    private class Live(@Volatile var owner: Owner, val shape: ShellPolicy.Shape) {
        @Volatile var handle: Handle? = null
        @Volatile var stopRequested = false
        val meters = HashMap<Int, LevelMeter>()
        val seen = HashSet<Int>()
    }

    private val mutex = Mutex()
    @Volatile private var live: Live? = null
    private val viewers = CopyOnWriteArraySet<Viewer>()

    val isLive: Boolean get() = live != null
    val owner: Owner? get() = live?.owner
    val liveShape: ShellPolicy.Shape? get() = live?.shape

    /** (me, far side) source ids for DiagStore. */
    fun sources(shape: ShellPolicy.Shape): Pair<Int, Int> = when (shape) {
        ShellPolicy.Shape.UPLINK_DOWNLINK -> MediaRecorder.AudioSource.VOICE_UPLINK to MediaRecorder.AudioSource.VOICE_DOWNLINK
        ShellPolicy.Shape.VOICE_COMMUNICATION_PLAYBACK -> MediaRecorder.AudioSource.VOICE_COMMUNICATION to DiagStore.SOURCE_PLAYBACK
    }

    /** Starts the one capture session, or attaches [viewer] to the live one. Throws if starting failed. */
    suspend fun startOrAttach(owner: Owner, shizukuState: String, viewer: Viewer, starter: Starter): Outcome = mutex.withLock {
        viewers += viewer
        val current = live
        if (current != null) {
            if (owner == Owner.WATCHER && current.owner != Owner.WATCHER) { current.owner = Owner.WATCHER; DiagStore.vizOwner(Owner.WATCHER.name) }
            if (owner == Owner.VISUALIZER) DiagStore.vizViewer("VIEWER_ATTACHED")
            return@withLock Outcome.ATTACHED
        }
        val choice = try { starter.choose() } catch (t: Throwable) { viewers -= viewer; throw t }
        val token = Live(owner, choice.shape)
        live = token
        val (me, far) = sources(choice.shape)
        DiagStore.vizEnsure() // the call's own run (CallSessionCore) is kept; the visualizer alone opens a new one
        DiagStore.vizOwner(owner.name); DiagStore.vizPath("SHIZUKU_SHELL"); DiagStore.vizShizuku(shizukuState)
        DiagStore.vizCall(choice.shape.callKind, choice.shape.name)
        DiagStore.vizTry(me); DiagStore.vizTry(far)
        try {
            val h = starter.start(choice, Dispatch(token))
            token.handle = h
            if (live !== token || token.stopRequested) h.stop()
        } catch (t: Throwable) {
            if (live === token) live = null
            viewers -= viewer
            DiagStore.vizError(me, t.javaClass.simpleName); DiagStore.vizError(far, t.javaClass.simpleName)
            DiagStore.vizShizukuEnd(if (t is SecurityException) "PERMISSION_DENIED" else "START_FAILED")
            throw t
        }
        Outcome.STARTED
    }

    fun detach(viewer: Viewer) { viewers -= viewer }

    /** Stops the live session if [byOwner] owns it (null = whoever owns it). The end arrives via [Viewer.onEnded]. */
    fun stop(byOwner: Owner?) {
        val t = live ?: return
        if (byOwner != null && t.owner != byOwner) return
        t.stopRequested = true
        t.handle?.stop()
    }

    private class Dispatch(private val t: Live) : CallAudioTap.Listener {
        private val me = sources(t.shape).first
        private val far = sources(t.shape).second
        override fun onFrame(frame: PcmFrames.Frame) {
            val side = frame.side
            val src = if (side == PcmFrames.SIDE_FAR) far else me
            synchronized(t) {
                if (t.seen.add(side)) {
                    DiagStore.vizOpened(src)
                    if (side == PcmFrames.SIDE_FAR) DiagStore.vizChosen(far, true)
                }
                t.meters.getOrPut(side) { LevelMeter() }
            }.feed(frame.samples, frame.clientSilenced) { rms, silenced ->
                val db = DiagStore.db(rms)
                DiagStore.vizSourceLevel(src, db, silenced)
                if (side == PcmFrames.SIDE_FAR) DiagStore.vizLevel(db, silenced)
                viewers.forEach { runCatching { it.onLevel(side, db, silenced) } }
            }
        }
        override fun onEnded(reason: String) {
            if (live === t) live = null
            DiagStore.vizShizukuEnd(reason); DiagStore.vizEnd()
            val all = viewers.toList(); viewers.clear()
            all.forEach { runCatching { it.onEnded(reason) } }
        }
    }

    /** Production: upstream's plan choice + the single CallAudioTap.start in the app. */
    class AndroidStarter(private val ctx: Context) : Starter {
        override suspend fun choose() = CallAudioTap.choosePlan(ctx)
        override suspend fun start(choice: CallAudioTap.Choice, listener: CallAudioTap.Listener): Handle {
            val session = CallAudioTap.start(ctx, listener, choice)
            return Handle { session.stop() }
        }
    }

    /** Tests only. */
    @Synchronized fun resetForTests() { live = null; viewers.clear() }
}
