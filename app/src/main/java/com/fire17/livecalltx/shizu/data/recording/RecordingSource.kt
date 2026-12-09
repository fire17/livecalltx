/*
 * ShizuCallRecorder: FOSS Call recording powered through ADB/Shizuku!
 *  Copyright (C) 2026-present kitsumed (Med)
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
// Modified by fire17/livecalltx, 2026-12-09: package rename; titleResId/descriptionResId replaced by the English
// title/description strings from upstream res/values/strings.xml (no string resources ported).

package com.fire17.livecalltx.shizu.data.recording;

import com.fire17.livecalltx.shizu.services.recording.RecordingPlanResolver

/**
 * All recording sources supported by the app, with metadata for the Settings UI.
 *
 * **Note**: Theses enums are mostly for UI/preference saving purposes. The real source/capture selection is done in [RecordingPlanResolver].
 * @param key The string key representing the recording source.
 * @param title The human-readable name shown in the dropdown.
 * @param description The one-line description shown below the dropdown.
 * @param minApi The minimum Android API level required for this source.
 * @param maxApi The maximum Android API level that supports this source, or null if not defined.
 * @param isDebugOnly When true, the entry should be hidden in the UI unless the debug mode is enabled
 * @param isChannelSplitAllowed When false, the audio channel split (stereo uplink/downlink) logic is not proposed to the user.
 */
enum class RecordingSource(
        val key: String,
        val title: String,
        val description: String,
        val minApi: Int,
        val maxApi: Int?,
        val isDebugOnly: Boolean,
        val isChannelSplitAllowed: Boolean
) {
    // Single Type Sources
    VOICE_CALL(
        key            = "voice-call",
        title             = "Voice call",
        description       = "Records both sides of a phone calls. The raw audio, with phone tones.",
        minApi            = 4,
        maxApi            = null,
        isDebugOnly       = false,
        isChannelSplitAllowed = false
    ),

    UPLINK(
        key            = "uplink",
        title             = "Voice call uplink",
        description       = "Records only your side of a phone call (uplink).",
        minApi            = 4,
        maxApi            = null,
        isDebugOnly       = false,
        isChannelSplitAllowed = false
    ),

    DOWNLINK(
        key            = "downlink",
        title             = "Voice call downlink",
        description       = "Records only the other person side of a phone call (downlink).",
        minApi            = 4,
        maxApi            = null,
        isDebugOnly       = false,
        isChannelSplitAllowed = false
    ),

    MIC_VOICE_COMMUNICATION(
        key            = "mic-voice-communication",
        title             = "Voice communication mic",
        description       = "Microphone audio source tuned for voice communications. Built-in echo cancellation.",
        minApi            = 11,
        maxApi            = null,
        isDebugOnly       = false,
        isChannelSplitAllowed = false
    ),

    MIC_VOICE_RECOGNITION(
        key            = "mic-voice-recognition",
        title             = "Voice recognition mic",
        description       = "Microphone audio source tuned for voice recognition.",
        minApi            = 7,
        maxApi            = null,
        isDebugOnly       = false,
        isChannelSplitAllowed = false
    ),

    REMOTE_SUBMIX(
        key            = "remote-submix",
        title             = "Remote submix",
        description       = "Captures audio exactly as it is sent to the speakers. The device will stop making sound.",
        minApi            = 19,
        maxApi            = null,
        isDebugOnly       = true,
        isChannelSplitAllowed = false
    ),

    // Dual Type Sources
    UPLINK_DOWNLINK(
        key            = "uplink-downlink",
        title             = "Uplink + Downlink",
        description       = "Records both sides of a phone call (mixing uplink + downlink) without any phone tones.",
        minApi            = 4,
        maxApi            = null,
        isDebugOnly       = false,
        isChannelSplitAllowed = true
    ),

    MIC_VOICE_COMMUNICATION_DOWNLINK(
        key            = "mic-voice-communication-downlink",
        title             = "Voice communication mic + Downlink",
        description       = "Records both sides of a phone call (mixing voice communication mic + downlink) without any phone tones.",
        minApi            = 11,
        maxApi            = null,
        isDebugOnly       = false,
        isChannelSplitAllowed = true
    ),

    MIC_VOICE_RECOGNITION_DOWNLINK(
        key            = "mic-voice-recognition-downlink",
        title             = "Voice recognition mic + Downlink",
        description       = "Records both sides of a phone call (mixing voice recognition mic + downlink) without any phone tones.",
        minApi            = 7,
        maxApi            = null,
        isDebugOnly       = false,
        isChannelSplitAllowed = true
    );

    companion object {
        /**
         * Parses a string key and returns the corresponding RecordingSource enum value.
         * @param key The string key representing the recording source.
         * @return The corresponding RecordingSource enum value, or null if no match is found.
         */
        fun fromKey(key: String): RecordingSource? {
            return entries.find { it.key == key }
        }
    }
}
