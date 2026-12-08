package com.fire17.livecalltx

import com.fire17.livecalltx.audio.*
import com.fire17.livecalltx.stt.*
import org.junit.Assert.*
import org.junit.Test

class AudioTest {
    @Test fun resample48to24_lengthAndFrameContinuity() {
        val input = ShortArray(4800) { (it % 100).toShort() }
        val whole = Resampler(48000).process(input)
        assertEquals(2400, whole.size)
        val rs = Resampler(48000)
        val pieces = input.toList().chunked(71).flatMap { rs.process(it.toShortArray()).toList() }.toShortArray()
        assertArrayEquals(whole, pieces)
    }
    @Test fun apiPlanRequires16k() { assertEquals(1600, Resampler(48000, 16000).process(ShortArray(4800)).size) }
    @Test fun fallback16to24_isStateful() {
        val input = ShortArray(1600) { (it % 50).toShort() }
        val whole = To24k(16000).process(input)
        assertEquals(2400, whole.size)
        val rs = To24k(16000)
        assertArrayEquals(whole, input.toList().chunked(31).flatMap { rs.process(it.toShortArray()).toList() }.toShortArray())
    }
    @Test fun pcmIsLittleEndian() { assertArrayEquals(byteArrayOf(0x34,0x12), Pcm.bytes(shortArrayOf(0x1234))) }
    @Test fun defaultSpeakerUnknown_notFalseDiarization() {
        val a = EnergySpeaker(); a.audio(ShortArray(2400) { 20000 },24000)
        assertEquals(Speaker.UNKNOWN, a.speaker(0,100))
    }
}
