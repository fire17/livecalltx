package com.fire17.livecalltx

/** FROZEN SAFETY GATE: this first APK is offline/synthetic only. A reviewed SOURCE CHANGE is required
 * before either enrollment or real audio capture/network streaming can run. No settings/intent override.
 * Owner must approve model proof, provider config/retention, notice and real-call consent first. */
object ReleaseGate {
    const val REAL_AUDIO_NETWORK_ENABLED = false
    const val ENROLLMENT_ENABLED = false
    const val LOCAL_CALIBRATION_ENABLED = true
}
