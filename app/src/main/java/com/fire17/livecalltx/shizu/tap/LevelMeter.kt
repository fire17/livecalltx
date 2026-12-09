/*
 * LiveCallTX: a fork of ShizuCallRecorder (https://github.com/kitsumed/ShizuCallRecorder).
 *  Copyright (C) 2026 fire17. Part of a modified version of ShizuCallRecorder, Copyright (C) 2026-present kitsumed (Med).
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
// New in fire17/livecalltx, 2026-12-09: reduces one side's 20 ms PCM frames to one RMS number per 50 ms block.

package com.fire17.livecalltx.shizu.tap

/**
 * Pure JVM. Accumulates squared samples only (no sample is kept) and reports one RMS per [blockSamples]
 * (800 samples = 50 ms at 16 kHz, the block size the Genie Link reports), plus whether any frame in the
 * block was client-silenced by the platform.
 */
class LevelMeter(private val blockSamples: Int = 800) {
    private var sumSquares = 0.0
    private var count = 0
    private var silenced = false

    fun feed(samples: ShortArray, clientSilenced: Boolean, onBlock: (rms: Double, silenced: Boolean) -> Unit) {
        if (clientSilenced) silenced = true
        for (s in samples) {
            val v = s.toDouble()
            sumSquares += v * v
            count++
            if (count >= blockSamples) {
                onBlock(kotlin.math.sqrt(sumSquares / count), silenced)
                sumSquares = 0.0; count = 0; silenced = false
            }
        }
    }
}
