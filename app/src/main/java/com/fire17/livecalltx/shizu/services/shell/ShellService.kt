/*
 * ShizuCallRecorder: FOSS Call recording powered through ADB/Shizuku!
 *  Copyright (C) 2026-present kitsumed (Med)
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
// Modified by fire17/livecalltx, 2026-12-09 (review gate, see NOTICE): package rename; removed setLogCallback,
// grantAppOpByPackage, grantAppOpByUid, grantRole and the ShellCommandExecutor (no shell commands, no grants, no roles);
// every call must come from this app's own uid (checked BEFORE clearIdentity); only VOICE_UPLINK/VOICE_DOWNLINK plans;
// the descriptor must be a pipe (FIFO), never a file. Workarounds are applied once on the first accepted call.
// Modified by fire17/livecalltx, 2026-12-10 (v0.2.1): accepts the two ShellPolicy plan shapes (cellular + VoIP).

package com.fire17.livecalltx.shizu.services.shell

import android.content.Context
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.annotation.Keep
import com.fire17.livecalltx.shizu.IRecordingCallback
import com.fire17.livecalltx.shizu.IShellService
import com.fire17.livecalltx.shizu.data.recording.RecordingPlan
import com.fire17.livecalltx.shizu.services.shell.recording.ShellRecordingEngine
import com.fire17.livecalltx.shizu.services.shell.utils.FakeContext
import com.fire17.livecalltx.shizu.services.shell.utils.ShellWorkarounds
import com.fire17.livecalltx.shizu.utils.AppLogger
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/**
 * ShellService runs inside the privileged shell process (UID 2000 or 0) managed by Shizuku.
 *
 * Shizuku requirements:
 *  - Must have a no-arg constructor AND a single-Context constructor (Shizuku v13+).
 *  - Must be annotated with [@Keep] so ProGuard/R8 does not remove/rename the class.
 *  - [destroy] must call [kotlin.system.exitProcess] to terminate the shell process when Shizuku asks.
 */
@Keep
class ShellService : IShellService.Stub {

    private val isInitialized = AtomicBoolean(false)
    private val recordingEngine by lazy { ShellRecordingEngine() }

    /** livecalltx: the uid of OUR app package (resolved once, in the shell process). -1 = unknown = nobody allowed. */
    private val ownAppUid: Int by lazy {
        runCatching { FakeContext.get().packageManager.getPackageUid(ShellPolicy.OWN_PACKAGE, 0) }.getOrDefault(-1)
    }

    /** livecalltx: the packages the system maps to [uid] (null if unknown). */
    private fun packagesOf(uid: Int): Array<String>? =
        runCatching { FakeContext.get().packageManager.getPackagesForUid(uid) }.getOrNull()

    // ---- Shizuku-required constructors

    /**
     * No-arg constructor required by older versions of Shizuku.
     */
    @Keep
    constructor() : this(null)

    /**
     * Context constructor required by Shizuku v13+ for user-service instantiation.
     *
     * @param context [android.content.Context] provided by Shizuku, or null on older versions.
     */
    @Keep
    constructor(context: Context?)

    /**
     * Ensure the shell service thread is initialized. Should generally be called in every method.
     */
    private fun ensureInitialized() {
        if (isInitialized.compareAndSet(false, true)) {
            AppLogger.d("ShellService is running its first initialization, running as UID ${android.os.Process.myUid()}")
            ShellWorkarounds.apply()
            AppLogger.d("Applied workarounds to replicate a valid app (shell) ActivityThread context")
        } else {
            AppLogger.d("ShellService already initialized")
        }
    }

    /**
     * livecalltx: refuse any caller that is not our own app. The calling uid is read before [clearIdentity], which
     * would hide it. Workarounds are applied first because resolving our uid uses the FakeContext package manager.
     */
    private fun enforceOwnApp() {
        val callingUid = Binder.getCallingUid() // read BEFORE clearIdentity hides it
        val allowed = clearIdentity {
            ensureInitialized()
            ShellPolicy.isAllowedCaller(callingUid, ownAppUid, packagesOf(callingUid))
        }
        if (!allowed) {
            throw SecurityException("Caller is not ${ShellPolicy.OWN_PACKAGE}")
        }
    }

    // -------- IShellService AIDL implementation

    override fun startRecording(
        pcmPipe: ParcelFileDescriptor,
        plan: RecordingPlan,
        callback: IRecordingCallback
    ) {
        try {
            enforceOwnApp()
            require(ShellPolicy.allows(plan)) { "Only the cellular (VOICE_UPLINK + VOICE_DOWNLINK) or VoIP (VOICE_COMMUNICATION + playback) plan is allowed" }
            // livecalltx: the only descriptor accepted is the pipe the app created; never a file on disk.
            require(OsConstants.S_ISFIFO(Os.fstat(pcmPipe.fileDescriptor).st_mode)) { "Descriptor is not a pipe" }
        } catch (e: Exception) {
            runCatching { pcmPipe.close() }
            throw e
        }
        clearIdentity {
            recordingEngine.start(
                outputFile = pcmPipe,
                plan = plan,
                callback = callback
            )
        }
    }

    override fun stopRecording() {
        enforceOwnApp()
        clearIdentity {
            recordingEngine.stop()
        }
    }

    override fun pauseRecording() {
        enforceOwnApp()
        clearIdentity {
            recordingEngine.pause()
        }
    }

    override fun resumeRecording() {
        enforceOwnApp()
        clearIdentity {
            recordingEngine.resume()
        }
    }

    /**
     * Called by Shizuku when it wants to shut down this user service.
     * @see IShellService.destroy
     */
    override fun destroy() {
        val callingUid = Binder.getCallingUid()
        // Shizuku's own process (shell/root) or this process (exit paths) may destroy; otherwise only our app.
        if (callingUid != android.os.Process.myUid() &&
            !ShellPolicy.isAllowedDestroyCaller(callingUid, ownAppUid, runCatching { packagesOf(callingUid) }.getOrNull())) {
            throw SecurityException("Caller may not destroy this service")
        }
        AppLogger.i("ShellService.destroy() – terminating shell process")
        clearIdentity { recordingEngine.stop() }
        exitProcess(0)
    }

    /**
     * Clears the calling identity and work source for the duration of the provided block, restoring them afterward.
     *
     * @param block The code block to execute with cleared identity and work source.
     * @return The result of the block execution.
     */
    private inline fun <T> clearIdentity(block: () -> T): T {
        /*
            NOTE: This is not always needed but here to be safe. Without it, AudioRecord createRecord() log warnings
            about mismatching UID ("createRecord uid 2000 tried to pass itself off as 10176") on AOSP, which may cause failure on other OEMs.
            In other cases, some permission checks fully fails, for example, for the AudioPlayback workaround via AudioPolicy, createAudioRecordSink
            checks the calling UID at a lower-level and fails.
         */
        val identityToken = Binder.clearCallingIdentity()
        val workSourceToken = Binder.clearCallingWorkSource()
        try {
            return block()
        } finally {
            Binder.restoreCallingWorkSource(workSourceToken)
            Binder.restoreCallingIdentity(identityToken)
        }
    }
}
