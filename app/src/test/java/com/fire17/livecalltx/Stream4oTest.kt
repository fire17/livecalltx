package com.fire17.livecalltx

import com.fire17.livecalltx.call.ChatFolder
import com.fire17.livecalltx.shizu.tap.PcmFrames
import com.fire17.livecalltx.stt.LiveCall
import com.fire17.livecalltx.stt.RealtimeTranscriber
import com.fire17.livecalltx.stt.Stream4oCall
import com.fire17.livecalltx.stt.StreamPlanner
import com.fire17.livecalltx.stt.TranscriptEvent
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin

/** v0.3.13: "4o Transcribe זורם": ticks give provisional text during continuous speech; windows replace it. */
class Stream4oTest {

    /** 24 kHz synthetic "speech": loud tone with a quiet dip every 1.3 s (the lowest-energy frames). */
    private fun voice(ms: Int, startMs: Int = 0): ShortArray = ShortArray(ms * 24) { i ->
        val t = startMs * 24 + i
        val inDip = (t / 2_400) % 13 == 12                 // one quiet 100 ms frame in every 1.3 s, still above -45 dB
        val amp = if (inDip) 400.0 else 9_000.0
        (amp * sin(2 * PI * 220 * t / 24_000.0)).toInt().toShort()
    }

    /** Plays the proxy: answers each commit with committed + a completed transcript (window text says "W"). */
    private class Proxy(val p: StreamPlanner) {
        var n = 0
        val shown = ArrayList<TranscriptEvent.Turn>()
        val sent = ArrayList<String>()
        fun feed(outs: List<StreamPlanner.Out>) {
            for (o in outs) when (o) {
                is StreamPlanner.Out.Send -> { sent += o.json; if (JSONObject(o.json).getString("type") == "input_audio_buffer.commit") {
                    val id = "item${++n}"
                    feed(p.committed(id))
                    val audioSincePrev = appendedSamples(); val isWindow = audioSincePrev > 24_000 * 2   // windows re-append > 2 s at once
                    feed(p.delta(id, if (isWindow) "" else "t$n "))
                    feed(p.completed(id, if (isWindow) "W$n" else "t$n"))
                } }
                is StreamPlanner.Out.Show -> shown += o.turn
                is StreamPlanner.Out.Count -> Unit
            }
        }
        private var lastCountedAppend = 0
        private fun appendedSamples(): Int {
            var s = 0
            for (i in lastCountedAppend until sent.size) {
                val j = JSONObject(sent[i]); if (j.getString("type") == "input_audio_buffer.append") s += Base64.getDecoder().decode(j.getString("audio")).size / 2
            }
            lastCountedAppend = sent.size
            return s
        }
    }

    @Test fun twentySecondsOfContinuousVoice_provisionalBeforeAnyPause_windowsReplaceIt_cutsOnLowEnergy() {
        val p = StreamPlanner(PcmFrames.SIDE_FAR)
        val px = Proxy(p)
        var firstProvisionalAtMs = -1
        for (ms in 0 until 20_000 step 20) {                    // 20 ms blocks, no pause at all
            px.feed(p.audio(voice(20, ms)))
            if (firstProvisionalAtMs < 0 && px.shown.any { !it.final && it.text.isNotBlank() }) firstProvisionalAtMs = ms + 20
        }
        assertTrue("provisional text during continuous speech, before any pause (${firstProvisionalAtMs} ms)", firstProvisionalAtMs in 1..2_000)
        val finals = px.shown.filter { it.final && it.text.startsWith("W") }
        assertTrue("windows completed and shown final (${finals.size})", finals.size >= 2)
        // The provisional item was replaced: after each window a fresh provisional id is used and the old one is dropped.
        assertTrue(px.shown.any { it.final && it.text.isEmpty() && it.itemId.startsWith("p-") })
        // Cuts land on the quiet frames (every 13th 100 ms frame), never inside the loud part.
        assertTrue(p.cuts.isNotEmpty())
        p.cuts.forEach { cut -> val frame = cut / StreamPlanner.FRAME; assertEquals("cut at a low-energy frame: $cut", 12L, frame % 13) }
        p.cuts.zipWithNext().forEach { (a, b) -> assertTrue("window ≤ 8 s", b - a <= 8 * 24_000) }
        // End of call: everything left is one last window, and the side's last bubble ends final.
        px.feed(p.flush())
        val f = ChatFolder { 0L }
        px.shown.forEach { f.event(PcmFrames.SIDE_FAR, it) }
        assertTrue(f.all.isNotEmpty()); assertTrue("the side's bubble ends final", f.all.last().final)
        assertTrue(f.all.flatMap { it.texts.values }.none { it.matches(Regex("t\\d+")) })        // provisional text all replaced
    }

    @Test fun aRealPauseClosesTheWindowEarly() {
        val p = StreamPlanner(PcmFrames.SIDE_ME); val px = Proxy(p)
        for (ms in 0 until 3_000 step 20) px.feed(p.audio(voice(20, ms)))
        assertTrue(p.cuts.isEmpty())
        for (ms in 0 until 700 step 20) px.feed(p.audio(ShortArray(480)))                 // 700 ms of silence
        assertEquals(1, p.cuts.size)
        assertTrue(px.shown.any { it.final && it.text.startsWith("W") })
    }

    @Test fun silenceAloneNeverCommits() {
        val p = StreamPlanner(PcmFrames.SIDE_ME); val px = Proxy(p)
        for (ms in 0 until 10_000 step 20) px.feed(p.audio(ShortArray(480)))
        assertEquals(0, px.sent.count { JSONObject(it).getString("type") == "input_audio_buffer.commit" })
        assertTrue(px.shown.isEmpty())
    }

    @Test fun sessionIsClientControlled_noServerVad_noResponses_overTheFakeProxy() {
        val conn = object : RealtimeTranscriber.Conn {
            val sent = CopyOnWriteArrayList<String>(); val inbox = LinkedBlockingQueue<String>(); @Volatile var shut = false
            override fun sendBinary(b: ByteArray) { throw AssertionError("text frames only") }
            override fun sendText(s: String) { sent += s }
            override fun read(): String? { while (!shut) { inbox.poll(10, TimeUnit.MILLISECONDS)?.let { return it } }; return null }
            override fun shutdown() { shut = true }
        }
        val states = CopyOnWriteArrayList<String>()
        val c = Stream4oCall(PcmFrames.SIDE_ME, "wss://apiplan.example.test/v1/realtime?model=gpt-realtime-2.1", "fixture", {}, { states += it }, {},
            RealtimeTranscriber.Dialer { _, _ -> RealtimeTranscriber.Dial.Ok(conn) }, LiveCall.Timer { _, _ -> {} }, gate = { true })
        c.start()
        val end = System.nanoTime() + 3_000_000_000; while (conn.sent.isEmpty() && System.nanoTime() < end) Thread.sleep(5)
        val s = JSONObject(conn.sent.first()).getJSONObject("session")
        assertEquals(JSONObject.NULL, s.getJSONObject("audio").getJSONObject("input").get("turn_detection"))
        assertEquals("gpt-4o-transcribe", s.getJSONObject("audio").getJSONObject("input").getJSONObject("transcription").getString("model"))
        assertEquals("he", s.getJSONObject("audio").getJSONObject("input").getJSONObject("transcription").getString("language"))
        assertFalse(s.getJSONObject("audio").has("output"))
        assertTrue(states.contains(LiveCall.ENGINE + "4o_stream"))
        repeat(100) { c.append(ShortArray(320) { (8_000 * sin(2 * PI * 220 * it / 16_000.0)).toInt().toShort() }) }   // 2 s at 16 kHz
        val types = conn.sent.map { JSONObject(it).getString("type") }
        assertTrue(types.contains("input_audio_buffer.append")); assertTrue(types.contains("input_audio_buffer.commit"))
        assertFalse("never asks for a response", types.contains("response.create"))
        c.cancel()
    }
}
