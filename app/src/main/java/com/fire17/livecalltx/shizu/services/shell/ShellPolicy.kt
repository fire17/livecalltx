/*
 * LiveCallTX: a fork of ShizuCallRecorder (https://github.com/kitsumed/ShizuCallRecorder).
 *  Copyright (C) 2026 fire17. Part of a modified version of ShizuCallRecorder, Copyright (C) 2026-present kitsumed (Med).
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
// New in fire17/livecalltx, 2026-12-09 (review gate): what the shell-uid ShellService accepts. Pure JVM, unit-tested.

package com.fire17.livecalltx.shizu.services.shell

import com.fire17.livecalltx.shizu.data.recording.CapturePlan
import com.fire17.livecalltx.shizu.data.recording.RecordingPlan

object ShellPolicy {
    /** The only package whose uid may drive the capture. */
    const val OWN_PACKAGE = "com.fire17.livecalltx"
    /** Process.FIRST_APPLICATION_UID: app uids (any user) are at or above it. */
    const val FIRST_APPLICATION_UID = 10_000
    /** MediaRecorder.AudioSource.VOICE_UPLINK / VOICE_DOWNLINK. */
    const val VOICE_UPLINK = 2
    const val VOICE_DOWNLINK = 3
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

    private fun isCallLink(plan: CapturePlan?): Boolean =
        plan is CapturePlan.AudioRecord && (plan.audioSource == VOICE_UPLINK || plan.audioSource == VOICE_DOWNLINK)

    /** Only VOICE_UPLINK / VOICE_DOWNLINK captures, primary required, optional secondary. */
    fun allows(plan: RecordingPlan): Boolean = isCallLink(plan.primary) && (plan.secondary == null || isCallLink(plan.secondary))
}
