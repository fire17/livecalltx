/*
 * LiveCallTX: a fork of ShizuCallRecorder (https://github.com/kitsumed/ShizuCallRecorder).
 *  Copyright (C) 2026 fire17. Part of a modified version of ShizuCallRecorder, Copyright (C) 2026-present kitsumed (Med).
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
// New in fire17/livecalltx, 2026-12-09: THE single wiring point from each call side to live transcription.
// Modified by fire17/livecalltx, 2026-12-10 (v0.3.0): when the gate is on, frames go to [sink] (the call session's
// LiveTranscription: one pinned APIPlan session per side). The gate is still off in this build.

package com.fire17.livecalltx.shizu.tap

import com.fire17.livecalltx.ReleaseGate
import java.util.concurrent.atomic.AtomicLong

/**
 * Every frame of every side passes through [route]. In v0.2.0 the gate is OFF, so nothing leaves this function:
 * no network, no file, no log. When the gate is opened by a reviewed source change, this is the ONE place where
 * each side gets its OWN transcription session (PcmFrames.SIDE_ME -> "me", PcmFrames.SIDE_FAR -> far side),
 * 16 kHz mono PCM16, exactly what the stt/ live client expects. Do not add a second path.
 */
object TranscriberWiring {
    /** Frames that reached [route] while the gate was off (a number only). */
    val droppedWhileGated = AtomicLong()

    /** The running call session's per-side transcription (set and cleared by CallSession). */
    @Volatile var sink: ((side: Int, samples: ShortArray) -> Unit)? = null

    fun route(side: Int, samples: ShortArray) {
        if (!ReleaseGate.REAL_AUDIO_NETWORK_ENABLED) { droppedWhileGated.incrementAndGet(); return }
        // Gate open (future, reviewed): each side's 16 kHz PCM16 goes to ITS OWN transcription session.
        sink?.invoke(side, samples)
    }
}
