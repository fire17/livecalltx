// From ShizuCallRecorder (https://github.com/kitsumed/ShizuCallRecorder), Copyright (C) 2026-present kitsumed (Med).
// GNU GPL v3 or later, with additional terms under Section 7. See LICENSE and NOTICE at the root of this repository.
// Modified by fire17/livecalltx, 2026-12-09: package rename only.
package com.fire17.livecalltx.shizu;
import com.fire17.livecalltx.shizu.data.recording.RecordingFailure;

/**
 * Callback interface for receiving recording session events on the shell-side.
 */
interface IRecordingCallback {

    /**
     * Reports a failure of the active recording session. The session should be considered invalid/ended if received.
     *
     * This callback is associated with the recording session that supplied it
     * to startRecording().
     */
    void onRecordingFailure(
        in RecordingFailure error
    );
}
