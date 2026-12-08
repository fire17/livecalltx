package com.fire17.livecalltx.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/** CallEngine.speaker pattern: force loudspeaker during opted-in transcription, release our override after. */
class SpeakerRoute(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var forced = false
    private var previousSpeaker = false
    fun enable(): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 31) {
            val spk = audio.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            forced = spk != null && audio.setCommunicationDevice(spk)
        } else {
            @Suppress("DEPRECATION") run { previousSpeaker = audio.isSpeakerphoneOn; audio.isSpeakerphoneOn = true }
            forced = true
        }
        forced
    }.getOrDefault(false)
    fun restore() {
        if (!forced) return
        runCatching {
            if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice()
            else @Suppress("DEPRECATION") run { audio.isSpeakerphoneOn = previousSpeaker }
        }
        forced = false
    }
}
