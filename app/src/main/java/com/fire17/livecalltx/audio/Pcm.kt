package com.fire17.livecalltx.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** PCM16 little-endian helpers. */
object Pcm {
    fun shorts(b: ByteArray, off: Int, n: Int): ShortArray {
        val s = ShortArray(n / 2)
        ByteBuffer.wrap(b, off, s.size * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(s)
        return s
    }
    fun bytes(s: ShortArray, off: Int = 0, n: Int = s.size): ByteArray {
        val bb = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
        bb.asShortBuffer().put(s, off, n)
        return bb.array()
    }
}

/**
 * Streaming integer-factor downsampler (48k → 24k: low-pass FIR at 0.45 × output rate, keep every 2nd sample).
 * Feeding the stream in any pieces gives the same output as one block. Equal rates pass through.
 */
class Resampler(val fsIn: Int, val fsOut: Int = OUT) {
    init { require(fsIn >= fsOut && fsIn % fsOut == 0) { "unsupported rate $fsIn" } }
    private val m = fsIn / fsOut
    private val h: FloatArray = if (m == 1) floatArrayOf(1f) else design(m)
    private var tail = FloatArray(h.size - 1)          // the last L-1 input samples (zeros at the start)
    private var next = h.size - 1                      // where the next output sits in tail+input

    fun process(x: ShortArray, n: Int = x.size): ShortArray {
        if (m == 1) return x.copyOf(n)
        val l = h.size
        val buf = FloatArray(tail.size + n)
        tail.copyInto(buf); for (i in 0 until n) buf[tail.size + i] = x[i].toFloat()
        val count = if (next >= buf.size) 0 else (buf.size - 1 - next) / m + 1
        val out = ShortArray(count)
        var i = next
        for (k in 0 until count) {
            var acc = 0f
            for (j in 0 until l) acc += h[j] * buf[i - j]
            out[k] = acc.roundToInt().coerceIn(-32768, 32767).toShort()
            i += m
        }
        tail = buf.copyOfRange(buf.size - (l - 1), buf.size)
        next = i - (buf.size - (l - 1))
        return out
    }

    companion object {
        const val OUT = 24_000
        const val TAPS = 63
        /** Windowed-sinc (Blackman) low-pass, cutoff 0.45 × the output rate, unity gain at DC. */
        private fun design(m: Int): FloatArray {
            val fc = 0.45 / m                       // cycles per input sample
            val n = TAPS; val mid = (n - 1) / 2.0
            val h = DoubleArray(n) { i ->
                val t = i - mid
                val sinc = if (t == 0.0) 2 * fc else sin(2 * PI * fc * t) / (PI * t)
                val w = 0.42 - 0.5 * cos(2 * PI * i / (n - 1)) + 0.08 * cos(4 * PI * i / (n - 1))
                sinc * w
            }
            val sum = h.sum()
            return FloatArray(n) { (h[it] / sum).toFloat() }
        }
    }
}

/** The last [capacity] samples of a PCM stream, by absolute sample index (0 = the call's first sample). */
class Ring(val capacity: Int = 30 * Resampler.OUT) {
    private val a = ShortArray(capacity)
    /** Absolute index one past the newest sample. */
    var end = 0L; private set
    /** Oldest sample still held. */
    val start get() = maxOf(0L, end - capacity)

    @Synchronized fun write(s: ShortArray) {
        for (v in s) { a[(end % capacity).toInt()] = v; end++ }
    }

    /** Up to [n] samples from absolute [from] (clamped into what is held). */
    @Synchronized fun read(from: Long, n: Int): ShortArray {
        val f = from.coerceIn(start, end)
        val k = minOf(n.toLong(), end - f).toInt()
        return ShortArray(k) { a[((f + it) % capacity).toInt()] }
    }
}
