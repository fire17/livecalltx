/*
 * ShizuCallRecorder: FOSS Call recording powered through ADB/Shizuku!
 *  Copyright (C) 2026-present kitsumed (Med)
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
// Modified by fire17/livecalltx, 2026-12-09: reduced to a NO-OP with per-level counters. LiveCallTX logs nothing
// (no platform logger, no log file, no IPC log callback, no export), so call audio metadata never reaches a log.
// The v/d/i/w/e signatures are kept so the ported shell-side code compiles unchanged; messages are discarded.

package com.fire17.livecalltx.shizu.utils

import java.util.concurrent.atomic.AtomicLongArray

/**
 * Upstream: a unified, thread-safe, asynchronous logging utility with log rotation, redaction and an IPC bridge.
 * Here: every call is dropped; only how many calls happened per level is counted (in the calling process only).
 */
object AppLogger {
    private const val V = 0
    private const val D = 1
    private const val I = 2
    private const val W = 3
    private const val E = 4
    private val counts = AtomicLongArray(5)

    /** Number of discarded calls per level, in this process: [v, d, i, w, e]. Numbers only. */
    fun counters(): LongArray = LongArray(5) { counts.get(it) }

    fun v(tag: String, message: String, t: Throwable? = null) { counts.incrementAndGet(V) }
    fun v(message: String, t: Throwable? = null) { counts.incrementAndGet(V) }

    fun d(tag: String, message: String, t: Throwable? = null) { counts.incrementAndGet(D) }
    fun d(message: String, t: Throwable? = null) { counts.incrementAndGet(D) }

    fun i(tag: String, message: String, t: Throwable? = null) { counts.incrementAndGet(I) }
    fun i(message: String, t: Throwable? = null) { counts.incrementAndGet(I) }

    fun w(tag: String, message: String, t: Throwable? = null) { counts.incrementAndGet(W) }
    fun w(message: String, t: Throwable? = null) { counts.incrementAndGet(W) }

    fun e(tag: String, message: String, t: Throwable? = null) { counts.incrementAndGet(E) }
    fun e(message: String, t: Throwable? = null) { counts.incrementAndGet(E) }
}
