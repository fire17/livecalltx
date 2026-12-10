package com.fire17.livecalltx.call

import com.fire17.livecalltx.shizu.tap.TranscriberWiring
import com.fire17.livecalltx.stt.LiveTranscription
import com.fire17.livecalltx.stt.TranscriptEvent

/**
 * v0.3.0: one auto-started call, without Android types (unit-tested). Ties the call to the screen state and to
 * the per-side transcription, and closes the transcription on EVERY way a call session can end:
 *   [callEnded] -> CALL_ENDED, [captureEnded] with a failure -> CAPTURE_CRASHED, [stopped] -> STOPPED
 *   (Stop tap, service stop, onDestroy). A side's socket error closes both sides (LiveTranscription ERROR) and the
 *   JVM shutdown hook closes them on process death. Every end also wipes the screen's transcript from memory.
 */
class CallSessionCore(private val newTranscription: () -> LiveTranscription) {
    @Volatile var transcription: LiveTranscription? = null; private set

    fun callStarted(kind: CallScreenState.Kind?) {
        CallScreenState.begin(kind)
        val lt = newTranscription()
        transcription = lt
        val opened = lt.open(callActive = true) { side, e ->
            // Late words after the session ended are dropped (the screen was already cleared).
            if (transcription === lt && e is TranscriptEvent.Turn) CallScreenState.turn(side, e)
        }
        TranscriberWiring.sink = if (opened) ({ side: Int, samples: ShortArray -> lt.append(side, samples) }) else null
        if (!opened && lt.gateOn) CallScreenState.status("התמלול לא פעיל: אין מפתח APIPlan במכשיר")
    }

    /** The shell capture ended. A VoIP call ending is a normal end; anything else but our own Stop is a crash. */
    fun captureEnded(reason: String) = when (reason) {
        "STOPPED" -> Unit
        "VOIP_CALL_ENDED" -> end(LiveTranscription.Close.CALL_ENDED)
        else -> end(LiveTranscription.Close.CAPTURE_CRASHED)
    }

    fun callEnded() = end(LiveTranscription.Close.CALL_ENDED)
    fun stopped() = end(LiveTranscription.Close.STOPPED)

    private fun end(reason: LiveTranscription.Close) {
        TranscriberWiring.sink = null
        transcription?.close(reason)
        transcription = null
        CallScreenState.clear()
    }
}
