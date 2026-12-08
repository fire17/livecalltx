package com.fire17.livecalltx.stt

import java.util.ArrayDeque
import kotlin.math.sqrt

enum class Speaker(val id: String, val label: String) { ME("me", "אני"), THEM("them", "הצד השני"), UNKNOWN("unknown", "דובר לא ידוע") }
interface SpeakerAttributor {
    fun audio(samples: ShortArray, rate: Int)
    fun speaker(startMs: Long, endMs: Long? = null): Speaker
    /** Future dual-source mode: verified non-silent far-end samples. Not connected/enabled in v1. */
    fun farEnd(samples: ShortArray, rate: Int) = Unit
}

/** HEURISTIC ONLY, NOT diarization. Near-field often louder/brighter than a loudspeaker across the phone.
 * Device placement/volume can invert this. Overlapping speech cannot be separated from one mixed track.
 * Calibrate thresholds in Settings; attribution uses utterance audio time, not network-arrival time. */
class EnergySpeaker(private val nearRms: Double = 0.06, private val tiltThreshold: Double = 0.2, private val calibrated: Boolean = false) : SpeakerAttributor {
    private data class Window(val start: Long, val end: Long, val power: Double, val tilt: Double, val n: Int)
    private val windows = ArrayDeque<Window>()
    private var samplesSeen = 0L
    @Synchronized override fun audio(samples: ShortArray, rate: Int) {
        if (samples.isEmpty()) return
        var energy = 0.0; var difference = 0.0
        for (i in samples.indices) {
            val s = samples[i] / 32768.0; energy += s * s
            if (i > 0) { val d = (samples[i].toDouble() - samples[i - 1]) / 32768.0; difference += d * d }
        }
        val start = samplesSeen * 1000 / rate; samplesSeen += samples.size
        windows.addLast(Window(start, samplesSeen * 1000 / rate, energy / samples.size,
            if (energy > 1e-10) difference / energy else 0.0, samples.size))
        while (windows.size > 1200) windows.removeFirst() // two minutes of features only, not audio
    }
    @Synchronized override fun speaker(startMs: Long, endMs: Long?): Speaker {
        if (!calibrated) return Speaker.UNKNOWN
        val chosen = windows.filter { it.end > startMs && (endMs == null || it.start < endMs) && it.power > 0.00001 }
        val n = chosen.sumOf { it.n }
        if (n == 0) return Speaker.UNKNOWN // explicitly an uncertain heuristic, never claim true isolation
        val rms = sqrt(chosen.sumOf { it.power * it.n } / n)
        val tilt = chosen.sumOf { it.tilt * it.n } / n
        return if (rms >= nearRms && tilt >= tiltThreshold) Speaker.ME else Speaker.THEM
    }
}
