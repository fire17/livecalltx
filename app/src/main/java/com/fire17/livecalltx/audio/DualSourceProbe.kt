package com.fire17.livecalltx.audio

import android.annotation.SuppressLint
import com.fire17.livecalltx.ReleaseGate
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder

/** EXPERIMENTAL hook, deliberately NOT enabled in v1: VOICE_CALL normally requires a privileged permission.
 * No CAPTURE_AUDIO_OUTPUT permission is requested. A non-silent probe is only a candidate far-end track,
 * not proof of clean speaker isolation. A future dual-source adapter may feed this to SpeakerAttributor. */
object DualSourceProbe {
    @SuppressLint("MissingPermission")
    fun tryOpen(): AudioRecord? {
        if (!ReleaseGate.REAL_AUDIO_NETWORK_ENABLED) return null
        var ar: AudioRecord? = null
        return try {
            val min = AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) return null
            ar = AudioRecord(MediaRecorder.AudioSource.VOICE_CALL, 16_000, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 4, 16_000))
            if (ar.state != AudioRecord.STATE_INITIALIZED) { ar.release(); return null }
            ar.startRecording(); ar
        } catch (_: Exception) { runCatching { ar?.release() }; null }
    }
    fun nonSilent(samples: ShortArray): Boolean = samples.isNotEmpty() && samples.any { kotlin.math.abs(it.toInt()) > 64 }
}
