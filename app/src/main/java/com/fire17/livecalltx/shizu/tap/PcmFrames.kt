/*
 * LiveCallTX: a fork of ShizuCallRecorder (https://github.com/kitsumed/ShizuCallRecorder).
 *  Copyright (C) 2026 fire17. Part of a modified version of ShizuCallRecorder, Copyright (C) 2026-present kitsumed (Med).
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
// New in fire17/livecalltx, 2026-12-09: the wire format of the PCM pipe that replaces upstream's encoder/file sink.

package com.fire17.livecalltx.shizu.tap

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * One pipe, framed and tagged blocks, so UPLINK (me) and DOWNLINK (far side) stay SEPARATE end to end:
 *
 *     [u8 side][u8 flags][u32 big-endian payload length][payload: PCM16 little-endian, mono, 16 kHz]
 *
 * side: [SIDE_ME] (VOICE_UPLINK / mic), [SIDE_FAR] (VOICE_DOWNLINK / playback), [SIDE_MIXED] (platform-mixed sources).
 * flags: bit 0 = the platform reported the capture as client-silenced (AudioRecordingConfiguration.isClientSilenced).
 * The shell process never mixes or interleaves the two sides. Pure JVM: unit-tested with synthetic PCM.
 */
object PcmFrames {
    const val HEADER_BYTES = 6
    const val SIDE_ME = 0
    const val SIDE_FAR = 1
    const val SIDE_MIXED = 2
    /** v0.3.11: not a capture side: Live's own replies in the chat (a third, separate speaker). */
    const val SIDE_LIVE = 3
    const val FLAG_CLIENT_SILENCED = 0x01
    /** Upstream blocks are 640 bytes (20 ms at 16 kHz). Anything above this is a corrupt stream. */
    const val MAX_PAYLOAD_BYTES = 64 * 1024

    /** MediaRecorder.AudioSource value -> side. VOICE_UPLINK=2, VOICE_DOWNLINK=3, VOICE_CALL=4, REMOTE_SUBMIX=8. */
    fun sideOfAudioSource(audioSource: Int): Int = when (audioSource) {
        3 -> SIDE_FAR
        4, 8 -> SIDE_MIXED
        else -> SIDE_ME // VOICE_UPLINK (2) and the microphone sources
    }

    private fun check(side: Int, flags: Int, length: Int) {
        require(side in SIDE_ME..SIDE_MIXED) { "bad side" }
        require(flags in 0..0xFF) { "bad flags" }
        require(length in 0..MAX_PAYLOAD_BYTES && length % 2 == 0) { "bad length" }
    }

    /** Writes the 6-byte header at [dst]'s position (relative puts), whatever [dst]'s byte order is. */
    fun putHeader(dst: ByteBuffer, side: Int, flags: Int, length: Int) {
        check(side, flags, length)
        dst.put(side.toByte()).put(flags.toByte())
        dst.put((length ushr 24).toByte()).put((length ushr 16).toByte()).put((length ushr 8).toByte()).put(length.toByte())
    }

    /** One complete frame (header + payload) as bytes. [pcm] are samples; they are written little-endian. */
    fun encode(side: Int, flags: Int, pcm: ShortArray): ByteArray {
        val out = ByteBuffer.allocate(HEADER_BYTES + pcm.size * 2)
        putHeader(out, side, flags, pcm.size * 2)
        out.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm)
        return out.array()
    }

    /** One received block: 16 kHz mono PCM16 samples of ONE side. */
    class Frame(val side: Int, val flags: Int, val samples: ShortArray) {
        val clientSilenced: Boolean get() = flags and FLAG_CLIENT_SILENCED != 0
    }

    /** Reads frames until EOF. A corrupt header throws (the caller stops the session). */
    class Reader(input: InputStream) {
        private val din = DataInputStream(input)
        private val header = ByteArray(HEADER_BYTES)

        /** The next frame, or null on a clean end of stream (EOF exactly between frames). */
        fun next(): Frame? {
            val first = din.read()
            if (first < 0) return null
            header[0] = first.toByte()
            din.readFully(header, 1, HEADER_BYTES - 1)
            val side = header[0].toInt() and 0xFF
            val flags = header[1].toInt() and 0xFF
            val length = ByteBuffer.wrap(header, 2, 4).order(ByteOrder.BIG_ENDIAN).int
            check(side, flags, length)
            val payload = ByteArray(length)
            din.readFully(payload)
            val samples = ShortArray(length / 2)
            ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
            payload.fill(0)
            return Frame(side, flags, samples)
        }
    }

    /** Thrown type for a stream that ends inside a frame (kept explicit for tests). */
    fun isTruncation(t: Throwable): Boolean = t is EOFException
}
