package com.fire17.livecalltx

/** SAFETY GATES: changed only by a reviewed SOURCE CHANGE; no settings/intent override.
 * v0.3.1: real call audio may stream (per side) to the pinned APIPlan route ONLY (stt/ApiPlanRoute.kt).
 * Enrollment stays off: keys arrive only as a sealed envelope v1 the person accepts on the phone. */
object ReleaseGate {
    const val REAL_AUDIO_NETWORK_ENABLED = true // v0.3.1: owner order AC95ACF5, MIND 4f6ed956
    const val ENROLLMENT_ENABLED = false
    const val LOCAL_CALIBRATION_ENABLED = true
}
