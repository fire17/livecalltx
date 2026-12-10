package com.fire17.livecalltx.stt

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * v0.3.5: one call side's Shizuku PCM on its way into WebRTC (Live 1.1). Pure JVM, unit-tested.
 * The WebRTC audio device never opens the microphone: every 10 ms it asks [fill] for one buffer, which is paced here
 * (the device thread does not wait on any hardware) and filled from this ring of 16 kHz mono PCM16. WebRTC runs its
 * input at 16 kHz, so no resampling is needed. Memory only; ~1 s kept, the oldest dropped first; silence when empty.
 */
class LivePcmFeed(
    private val nanos: () -> Long = System::nanoTime,
    private val sleep: (Long) -> Unit = { ns -> if (ns > 0) Thread.sleep(ns / 1_000_000, (ns % 1_000_000).toInt()) },
) {
    private val ring = ShortArray(CAPACITY)
    private var head = 0
    private var size = 0
    private var next = 0L

    @Synchronized fun push(samples: ShortArray) {
        for (x in samples) {
            ring[(head + size) % CAPACITY] = x
            if (size < CAPACITY) size++ else head = (head + 1) % CAPACITY
        }
    }

    /** Up to [n] samples into [dst] (zeros after the last available one); returns how many were real. */
    @Synchronized fun take(dst: ShortArray, n: Int): Int {
        val k = min(n, size)
        for (i in 0 until k) { dst[i] = ring[head]; head = (head + 1) % CAPACITY }
        size -= k
        for (i in k until n) dst[i] = 0
        return k
    }

    @Synchronized fun clear() { head = 0; size = 0 }
    val buffered: Int
        @Synchronized get() = size

    /** One 10 ms device buffer (16-bit little-endian, [channels] interleaved copies of the mono sample). */
    fun fill(buffer: ByteBuffer, channels: Int) {
        pace()
        val ch = max(1, channels)
        val b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        b.clear()
        val frames = b.capacity() / (2 * ch)
        val tmp = ShortArray(frames)
        take(tmp, frames)
        for (s in tmp) repeat(ch) { b.putShort(s) }
    }

    /** Blocks until this buffer's 10 ms slot; resyncs after a stall instead of bursting. */
    private fun pace() {
        val now = nanos()
        if (next == 0L || now - next > RESYNC_NS) next = now
        sleep(next - now)
        next += TICK_NS
    }

    companion object {
        const val RATE = 16_000
        const val CAPACITY = RATE // ~1 s
        const val TICK_NS = 10_000_000L
        const val RESYNC_NS = 100_000_000L
    }
}

/**
 * v0.3.5 cost guard (protocol §4.2): energy on Live's remote audio track means it is speaking. Text-only Live sends
 * silence; [THRESHOLD_DB] for [NEED_MS] in a row trips the guard (latched). Pure JVM, unit-tested.
 */
class SpeechGuard(private val thresholdDb: Double = THRESHOLD_DB, private val needMs: Double = NEED_MS) {
    private var runMs = 0.0
    @Volatile var tripped = false; private set

    /** One remote block's level; true once (the moment it trips). */
    @Synchronized fun level(db: Double, ms: Double): Boolean {
        if (tripped) return false
        runMs = if (db > thresholdDb) runMs + ms else 0.0
        if (runMs >= needMs) { tripped = true; return true }
        return false
    }

    /** One AudioTrackSink block (16-bit PCM, native little-endian). */
    fun feed(data: ByteBuffer, bitsPerSample: Int, sampleRate: Int, channels: Int, frames: Int): Boolean {
        if (bitsPerSample != 16 || sampleRate <= 0 || frames <= 0) return false
        return level(rmsDb(data, channels, frames), frames * 1000.0 / sampleRate)
    }

    companion object {
        const val THRESHOLD_DB = -45.0
        const val NEED_MS = 200.0

        fun rmsDb(data: ByteBuffer, channels: Int, frames: Int): Double {
            val b = data.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val base = b.position()
            val n = min(frames * max(1, channels), (b.limit() - base) / 2)
            if (n <= 0) return -90.0
            var sq = 0.0
            for (i in 0 until n) { val v = b.getShort(base + 2 * i).toDouble(); sq += v * v }
            val rms = sqrt(sq / n)
            return if (rms <= 0.0) -90.0 else (20 * log10(rms / 32768.0)).coerceIn(-90.0, 0.0)
        }
    }
}
