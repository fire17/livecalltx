// From ShizuCallRecorder (https://github.com/kitsumed/ShizuCallRecorder), Copyright (C) 2026-present kitsumed (Med).
// GNU GPL v3 or later, with additional terms under Section 7. See LICENSE and NOTICE at the root of this repository.
// Modified by fire17/livecalltx, 2026-12-09 (review gate, see NOTICE):
//  - REMOVED setLogCallback (=1) + ILogCallback: this app logs nothing, so there is no log channel.
//  - REMOVED grantAppOpByPackage (=6), grantAppOpByUid (=7), grantRole (=8) and ShellCommandExecutor:
//    the shell-uid service runs no shell commands, grants nothing and assigns no roles.
//  - startRecording (=2): the descriptor is the WRITE end of a pipe the app created (the service refuses
//    anything that is not a FIFO); it carries framed raw PCM back to the app. No file, no encoder.
//  - The service accepts only VOICE_UPLINK / VOICE_DOWNLINK plans and only calls from this app's own uid.
package com.fire17.livecalltx.shizu;

import android.os.ParcelFileDescriptor;
import com.fire17.livecalltx.shizu.IRecordingCallback;
import com.fire17.livecalltx.shizu.data.recording.RecordingPlan;

interface IShellService {
    /**
     * Starts a capture session.
     *
     * The application provides the write end of a pipe it created (ParcelFileDescriptor.createPipe()).
     * The shell process owns the capture for the lifetime of the session and writes each captured
     * block to the pipe as one frame: [u8 side][u8 flags][u32 big-endian length][PCM16 LE mono 16 kHz].
     * UPLINK (me) and DOWNLINK (far side) stay separate frames; nothing is mixed or encoded.
     *
     * @param pcmPipe The write end of the app's PCM pipe (must be a FIFO).
     * @param plan The capture configuration (VOICE_UPLINK primary, optional VOICE_DOWNLINK secondary).
     * @param callback The callback interface for recording events.
     */
    void startRecording(
        in ParcelFileDescriptor pcmPipe,
        in RecordingPlan plan,
        in IRecordingCallback callback
    ) = 2;

    /**
     * Stops the active capture session and closes the pipe.
    */
    void stopRecording() = 3;

    /**
     * Pauses the active capture session.
    */
    void pauseRecording() = 4;

    /**
     * Resumes the active capture session.
    */
    void resumeRecording() = 5;

    /**
     * Called by Shizuku when it wants to shut down this user service.
     * MUST call [kotlin.system.exitProcess] so the entire shell process is terminated.
     * This is the special transaction code used by Shizuku to "destroy" the process.
     */
    void destroy() = 16777114;
}
