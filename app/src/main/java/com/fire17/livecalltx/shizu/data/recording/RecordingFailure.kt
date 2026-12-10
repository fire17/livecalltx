/*
 * ShizuCallRecorder: FOSS Call recording powered through ADB/Shizuku!
 *  Copyright (C) 2026-present kitsumed (Med)
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
// Modified by fire17/livecalltx, 2026-12-09: package rename; removed descriptionResId (string resources not ported).
// Modified by fire17/livecalltx, 2026-12-10: added NOT_IN_VOIP_CALL, VOIP_CALL_ENDED, AUDIO_MODE_UNREADABLE (VoIP gate).

package com.fire17.livecalltx.shizu.data.recording

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * Enum class representing the possible failure reasons for a recording session.
 *
 * This enum is used to communicate specific failure reasons from the recording engine (shell-side) to the application.
 */
@Parcelize
enum class RecordingFailure : Parcelable {
    /** Fatal error during initialization of the recording engine. */
    CAPTURE_START_FAILED,
    /** Fatal error while reading audio data in the capture loop, or writing it to the app's PCM pipe. */
    CAPTURE_READ_FAILED,
    /** Fatal error when all captured audio sources are silent */
    CAPTURE_IS_SILENT,
    /** livecalltx: a VoIP (playback) capture was refused because the phone is not in a VoIP call. */
    NOT_IN_VOIP_CALL,
    /** livecalltx: the VoIP call ended (audio mode left IN_COMMUNICATION / COMMUNICATION_REDIRECT); capture stopped. */
    VOIP_CALL_ENDED,
    /** livecalltx: the audio mode could not be read, so the VoIP capture was refused or stopped (fail closed). */
    AUDIO_MODE_UNREADABLE,
}
