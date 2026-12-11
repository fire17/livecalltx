/*
 * LiveCallTX: a fork of ShizuCallRecorder (https://github.com/kitsumed/ShizuCallRecorder).
 *  Copyright (C) 2026 fire17. Part of a modified version of ShizuCallRecorder, Copyright (C) 2026-present kitsumed (Med).
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
// New in fire17/livecalltx, 2026-12-09 (review gate): what the shell-uid ShellService accepts. Pure JVM, unit-tested.
// Modified by fire17/livecalltx, 2026-12-10 (v0.2.1, all call types): exactly TWO plan shapes are accepted, (a) cellular
// VOICE_UPLINK + VOICE_DOWNLINK and (b) VoIP VOICE_COMMUNICATION + AudioPlayback; plus the audio-mode seam used to
// allow shape (b) only while the phone is in a VoIP call (checked at start and every 250 ms by the shell engine).

package com.fire17.livecalltx.shizu.services.shell

import android.content.Context
import android.media.AudioManager
import com.fire17.livecalltx.shizu.data.recording.CapturePlan
import com.fire17.livecalltx.shizu.data.recording.RecordingPlan
import com.fire17.livecalltx.shizu.services.shell.utils.FakeContext

object ShellPolicy {
    /** The only package whose uid may drive the capture. */
    const val OWN_PACKAGE = "com.fire17.livecalltx.shield"
    /** Process.FIRST_APPLICATION_UID: app uids (any user) are at or above it. */
    const val FIRST_APPLICATION_UID = 10_000
    /** MediaRecorder.AudioSource.VOICE_UPLINK / VOICE_DOWNLINK / VOICE_COMMUNICATION. */
    const val VOICE_UPLINK = 2
    const val VOICE_DOWNLINK = 3
    const val VOICE_COMMUNICATION = 7
    /** Shizuku's server runs as shell (2000) or root (0); it may ask the service to destroy itself. */
    private val SHIZUKU_SERVER_UIDS = setOf(0, 2000)

    /** Android multi-user: uid = userId * 100000 + appId. */
    private const val PER_USER_RANGE = 100_000

    /**
     * Capture start/stop/pause/resume: our own app only. The caller's uid must be an app uid AND either equal our
     * package's uid (resolved in the shell process) or be a uid the system maps to our package (another user of the
     * same device). Unknown uid / no packages = refused (fail closed).
     */
    fun isAllowedCaller(callingUid: Int, ownAppUid: Int, packagesOfCaller: Array<String>?): Boolean {
        if (callingUid % PER_USER_RANGE < FIRST_APPLICATION_UID) return false
        if (ownAppUid >= FIRST_APPLICATION_UID && callingUid == ownAppUid) return true
        return packagesOfCaller != null && packagesOfCaller.contains(OWN_PACKAGE)
    }

    /** destroy(): our app, or the Shizuku server that hosts this process. */
    fun isAllowedDestroyCaller(callingUid: Int, ownAppUid: Int, packagesOfCaller: Array<String>?): Boolean =
        callingUid in SHIZUKU_SERVER_UIDS || isAllowedCaller(callingUid, ownAppUid, packagesOfCaller)

    /** The only two capture plans the shell service runs. */
    enum class Shape(val callKind: String) {
        /** (a) upstream UPLINK_DOWNLINK normal plan: AudioRecord(VOICE_UPLINK) = me + AudioRecord(VOICE_DOWNLINK) = far side. */
        UPLINK_DOWNLINK("CELLULAR"),
        /** (b) upstream UPLINK_DOWNLINK VoIP plan: AudioRecord(VOICE_COMMUNICATION) = me + AudioPlayback = far side. */
        VOICE_COMMUNICATION_PLAYBACK("VOIP"),
    }

    private fun isRecord(plan: CapturePlan?, source: Int): Boolean = plan is CapturePlan.AudioRecord && plan.audioSource == source

    /** The shape of [plan], or null when it is anything else (refused). AudioPlayback has no fields: its TYPE is checked. */
    fun shapeOf(plan: RecordingPlan): Shape? = when {
        isRecord(plan.primary, VOICE_UPLINK) && isRecord(plan.secondary, VOICE_DOWNLINK) -> Shape.UPLINK_DOWNLINK
        isRecord(plan.primary, VOICE_COMMUNICATION) && plan.secondary is CapturePlan.AudioPlayback -> Shape.VOICE_COMMUNICATION_PLAYBACK
        else -> null
    }

    /** Exactly the two shapes above; nothing else (no single source, no MIC/VOICE_RECOGNITION/REMOTE_SUBMIX/VOICE_CALL). */
    fun allows(plan: RecordingPlan): Boolean = shapeOf(plan) != null
}

/** Seam: reads AudioManager.getMode() (null = could not be read). Faked in JVM tests. */
fun interface AudioModeSource {
    fun mode(): Int?
}

/** Same rule as upstream AudioModeResolver.isVoipAudioMode(): MODE_IN_COMMUNICATION, or MODE_COMMUNICATION_REDIRECT on API 33+. */
object VoipAudioMode {
    const val MODE_NORMAL = 0
    const val MODE_IN_CALL = 2
    const val MODE_IN_COMMUNICATION = 3
    const val MODE_COMMUNICATION_REDIRECT = 6
    private const val TIRAMISU = 33

    fun isVoip(mode: Int?, sdkInt: Int): Boolean =
        mode == MODE_IN_COMMUNICATION || (sdkInt >= TIRAMISU && mode == MODE_COMMUNICATION_REDIRECT)
}


/** livecalltx, 2026-12-10: AudioManager.getMode() read in the shell process; null when unreadable (callers fail closed). */
object ShellAudioMode : AudioModeSource {
    override fun mode(): Int? = runCatching {
        (FakeContext.get().getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.mode
    }.getOrNull()
}
