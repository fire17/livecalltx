/*
 * ShizuCallRecorder: FOSS Call recording powered through ADB/Shizuku!
 *  Copyright (C) 2026-present kitsumed (Med)
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
// Modified by fire17/livecalltx, 2026-12-09: package rename; class -> object; resolve() takes the source and the VoIP
// flags as parameters instead of reading AppPreferences / EnrichedCallData (not ported); codec, bitrate and
// isAudioChannelSplitEnabled removed from every plan (no encoder, no mixing). The source -> plan tables are unchanged.

package com.fire17.livecalltx.shizu.services.recording

import android.media.MediaRecorder
import com.fire17.livecalltx.shizu.data.recording.CapturePlan
import com.fire17.livecalltx.shizu.data.recording.RecordingPlan
import com.fire17.livecalltx.shizu.data.recording.RecordingSource
import com.fire17.livecalltx.shizu.utils.AppLogger

/**
 * Resolves the audio configuration that should be used for one recording session.
 *
 * Based on the call data and the user preferences.
 */
object RecordingPlanResolver {

    /**
     * Resolves the recording plan based on the requested source and the call's audio routing.
     * @param source The requested recording source (upstream: the user preference).
     * @param isCallAudioVoIpBased Whether the ongoing call uses VoIP audio routing (see AudioModeResolver).
     * @param isPlaybackCaptureAllowed Upstream preference; when false, VoIP calls use the normal plan.
     * @return The resolved recording plan.
     */
    fun resolve(source: RecordingSource, isCallAudioVoIpBased: Boolean = false, isPlaybackCaptureAllowed: Boolean = false): RecordingPlan {
        // For VoIP-based calls, a different plan is needed.
        val originalPlan = if (isCallAudioVoIpBased && isPlaybackCaptureAllowed) {
            AppLogger.v("Resolving VoIP-based recording plan.")
            resolveVoIpPlan(source)
        } else {
            AppLogger.v("Resolving normal recording plan.")
            resolveNormalPlan(source)
        }

        AppLogger.d("Resolved recording plan: $originalPlan")
        return originalPlan
    }

    /**
     * Resolves the generic recording plan, based on [CapturePlan.AudioRecord] only.
     */
    private fun resolveNormalPlan(
        source: RecordingSource
    ): RecordingPlan {
        return when (source) {
            RecordingSource.VOICE_CALL -> RecordingPlan(
                primary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.VOICE_CALL
                ),
                secondary = null
            )

            RecordingSource.UPLINK -> RecordingPlan(
                primary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.VOICE_UPLINK
                ),
                secondary = null
            )

            RecordingSource.DOWNLINK -> RecordingPlan(
                primary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.VOICE_DOWNLINK
                ),
                secondary = null
            )

            RecordingSource.MIC_VOICE_COMMUNICATION -> RecordingPlan(
                primary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION
                ),
                secondary = null
            )

            RecordingSource.MIC_VOICE_RECOGNITION -> RecordingPlan(
                primary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION
                ),
                secondary = null
            )

            RecordingSource.REMOTE_SUBMIX -> RecordingPlan(
                primary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.REMOTE_SUBMIX
                ),
                secondary = null
            )

            RecordingSource.UPLINK_DOWNLINK -> RecordingPlan(
                primary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.VOICE_UPLINK
                ),
                secondary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.VOICE_DOWNLINK
                )
            )

            RecordingSource.MIC_VOICE_COMMUNICATION_DOWNLINK -> RecordingPlan(
                primary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION
                ),
                secondary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.VOICE_DOWNLINK
                )
            )

            RecordingSource.MIC_VOICE_RECOGNITION_DOWNLINK -> RecordingPlan(
                primary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION
                ),
                secondary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.VOICE_DOWNLINK
                )
            )
        }
    }

    /**
     * Resolves the recording plan for VoIP-based calls, based on [CapturePlan.AudioRecord] and [CapturePlan.AudioPlayback].
     * This is needed for VoIP calls as they take different audio routes than standard telephony/VoLTE calls.
     */
    private fun resolveVoIpPlan(
        source: RecordingSource
    ): RecordingPlan {
        return when (source) {
            RecordingSource.VOICE_CALL -> RecordingPlan(
                primary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION
                ),
                secondary = CapturePlan.AudioPlayback
            )

            RecordingSource.UPLINK -> RecordingPlan(
                primary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION
                ),
                secondary = null
            )

            RecordingSource.DOWNLINK -> RecordingPlan(
                primary = CapturePlan.AudioPlayback,
                secondary = null
            )

            RecordingSource.MIC_VOICE_COMMUNICATION -> RecordingPlan(
                primary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION
                ),
                secondary = null
            )

            RecordingSource.MIC_VOICE_RECOGNITION -> RecordingPlan(
                primary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION
                ),
                secondary = null
            )

            // In this specific case, we don't capture downlink via playback because it is intended to capture the whole speaker audio, without any opt-out possibility from apps.
            RecordingSource.REMOTE_SUBMIX -> RecordingPlan(
                primary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.REMOTE_SUBMIX
                ),
                secondary = null
            )

            RecordingSource.UPLINK_DOWNLINK -> RecordingPlan(
                primary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION
                ),
                secondary = CapturePlan.AudioPlayback
            )

            RecordingSource.MIC_VOICE_COMMUNICATION_DOWNLINK -> RecordingPlan(
                primary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION
                ),
                secondary = CapturePlan.AudioPlayback
            )

            RecordingSource.MIC_VOICE_RECOGNITION_DOWNLINK -> RecordingPlan(
                primary = CapturePlan.AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION
                ),
                secondary = CapturePlan.AudioPlayback
            )
        }

    }

}