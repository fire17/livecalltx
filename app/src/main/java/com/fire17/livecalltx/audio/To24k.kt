package com.fire17.livecalltx.audio

/** 48k downsampling reuses CallREC's anti-alias FIR. 16k fallback is linearly interpolated to 24k;
 * provider transport independently requires 16k. Direct 24k transport is NOT enabled in v1. */
class To24k(private val rate: Int) {
    private val down = if (rate == 48_000) Resampler(rate) else null
    private var previous: Short = 0
    private var inputCount = 0L
    private var nextOut = 0L
    init { require(rate == 48_000 || rate == 16_000 || rate == 24_000) }
    fun process(input: ShortArray): ShortArray {
        down?.let { return it.process(input) }
        if (rate == 24_000) return input.copyOf()
        val out = ArrayList<Short>(input.size * 3 / 2 + 2)
        for (s in input) {
            // Delayed causal interpolation, phase carried across arbitrary frame boundaries.
            while (nextOut * 16_000 < (inputCount + 1) * 24_000) {
                val phase = (nextOut * 16_000 - inputCount * 24_000).toDouble() / 24_000
                out.add((previous + (s.toDouble() - previous) * phase).toInt().coerceIn(-32768,32767).toShort())
                nextOut++
            }
            previous = s; inputCount++
        }
        return out.toShortArray()
    }
}
