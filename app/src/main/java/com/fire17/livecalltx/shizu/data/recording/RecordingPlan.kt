/*
 * ShizuCallRecorder: FOSS Call recording powered through ADB/Shizuku!
 *  Copyright (C) 2026-present kitsumed (Med)
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
// Modified by fire17/livecalltx, 2026-12-09: package rename; removed codec, bitrate and isAudioChannelSplitEnabled
// (no encoder and no mixing in this build: each capture stream goes to the app as its own tagged PCM frames).

package com.fire17.livecalltx.shizu.data.recording

import android.os.Parcelable
import kotlinx.parcelize.Parcelize


/**
 * Represents a plan for recording audio during a call recording session. (What will be the recording configuration? What will be our sources?)
 *
 * One object represents a single recording session, along with its configuration.
 */
@Parcelize
data class RecordingPlan(
    /**
     * First capture stream.
     */
    val primary: CapturePlan,

    /**
     * Second capture stream.
     *
     * **If null, only the primary capture stream/plan will be used.**
     */
    val secondary: CapturePlan?,
) : Parcelable
