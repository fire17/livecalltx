/*
 * LiveCallTX: a fork of ShizuCallRecorder (https://github.com/kitsumed/ShizuCallRecorder).
 *  Copyright (C) 2026 fire17. Part of a modified version of ShizuCallRecorder, Copyright (C) 2026-present kitsumed (Med).
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
// New in fire17/livecalltx, 2026-12-09: GPLv3 Section 7 (b)/(c) attribution and FORK notice shown in the app UI.

package com.fire17.livecalltx.shizu

/** Shown on the main screen and on the visualizer. LiveCallTX never uses the original project's name as its own name. */
object Attribution {
    const val UPSTREAM_URL = "https://github.com/kitsumed/ShizuCallRecorder"
    const val SOURCE_COMMIT = "0205f73d92d91db3bc3572906e1899e717d7807d"
    const val CREDIT = "This software is a fork of ShizuCallRecorder, available at https://github.com/kitsumed/ShizuCallRecorder"
    const val FORK_NOTICE = "FORK: LiveCallTX is a modified fork (an edited clone) of ShizuCallRecorder by kitsumed. " +
        "It is not the original app. License: GNU GPL v3 or later with Section 7 terms. Source: https://github.com/fire17/livecalltx"
    const val UI_TEXT = "$CREDIT.\n$FORK_NOTICE"
}
