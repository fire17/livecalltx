package com.fire17.livecalltx

import com.fire17.livecalltx.stt.RealtimeTranscriber
import com.fire17.livecalltx.stt.TranscriptEvent
import com.fire17.livecalltx.stt.TranscriptParser
import org.junit.Assert.*
import org.junit.Test
import java.util.Collections
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** v0.3.4 research fixes: no short utterance is silently lost; a network hiccup no longer ends the call. */
class ReliabilityTest {
    @Test fun reusedApiPlanStartAfterAFinalGetsAFreshIdAndIsNeverDropped() {
        val p = TranscriptParser()
        val a = p.parse("""{"type":"final","text":"שלום","start_ms":1000,"end_ms":1800}""") as TranscriptEvent.Turn
        assertEquals("ap-1000", a.itemId)
        // The server falls back to lastEnd for a NEW utterance: same start_ms as the finalized one.
        val b1 = p.parse("""{"type":"interim","text":"כן","start_ms":1000}""") as TranscriptEvent.Turn
        val b2 = p.parse("""{"type":"final","text":"כן בטח","start_ms":1000,"end_ms":2500}""") as TranscriptEvent.Turn
        assertEquals("ap-1000-2", b1.itemId); assertEquals("ap-1000-2", b2.itemId)
        assertEquals("כן בטח", b2.text); assertTrue(b2.final)
        // A third reuse gets -3; a distinct start is untouched.
        val c = p.parse("""{"type":"final","text":"תודה","start_ms":1000,"end_ms":2900}""") as TranscriptEvent.Turn
        assertEquals("ap-1000-3", c.itemId)
        assertEquals("ap-4000", (p.parse("""{"type":"interim","text":"אוקיי","start_ms":4000}""") as TranscriptEvent.Turn).itemId)
        // Interim updates of a not-yet-final item keep its id (no false split).
        val d = p.parse("""{"type":"interim","text":"אוקיי אז","start_ms":4000}""") as TranscriptEvent.Turn
        assertEquals("ap-4000", d.itemId)
    }

    private class Conn : RealtimeTranscriber.Conn {
        val inbox = LinkedBlockingQueue<String>().apply { add("""{"type":"ready"}""") }
        val chunks: MutableList<Int> = Collections.synchronizedList(ArrayList())
        val stall = AtomicBoolean(true); val closed = AtomicBoolean(false)
        override fun sendBinary(b: ByteArray) { while (stall.get() && !closed.get()) Thread.sleep(5); chunks += b.size }
        override fun sendText(s: String) {}
        override fun read(): String? { while (!closed.get()) { val m = inbox.poll(10, TimeUnit.MILLISECONDS); if (m != null) return m }; return null }
        override fun shutdown() { closed.set(true) }
    }

    @Test fun framesAreBatchedTo100msAndAHiccupDropsOldestInsteadOfEndingTheCall() {
        val conn = Conn(); val ended = AtomicInteger(); val states = Collections.synchronizedList(ArrayList<String>())
        val tx = RealtimeTranscriber("wss://x.invalid/v1/audio/transcriptions/live", "fixture-not-a-real-key", {}, { states += it }, { ended.incrementAndGet() },
            { _, _ -> RealtimeTranscriber.Dial.Ok(conn) }, gate = { true }, readyTimeoutMs = 2_000, settleMs = 100)
        tx.start()
        val end = System.currentTimeMillis() + 2_000
        while (!states.contains("socket:live") && System.currentTimeMillis() < end) Thread.sleep(5)
        // The network stalls: 10 s of 20 ms frames (500 frames) arrive while nothing can be sent.
        repeat(500) { tx.append(ShortArray(320) { 7 }) }
        Thread.sleep(50)
        assertEquals("a hiccup must not end the call", 0, ended.get())
        assertFalse(states.any { it.startsWith("socket_error") })
        assertTrue("the oldest audio was dropped, not queued without bound", tx.droppedChunks > 0)
        // The network recovers: every chunk sent is exactly 100 ms (3200 bytes), and the queue held ~3 s at most.
        conn.stall.set(false)
        val until = System.currentTimeMillis() + 2_000
        while (conn.chunks.size < RealtimeTranscriber.QUEUE_CHUNKS && System.currentTimeMillis() < until) Thread.sleep(5)
        assertTrue(conn.chunks.isNotEmpty()); assertTrue(conn.chunks.all { it == RealtimeTranscriber.BATCH_BYTES })
        assertTrue(conn.chunks.size <= RealtimeTranscriber.QUEUE_CHUNKS + 2)
        assertEquals(3_200, RealtimeTranscriber.BATCH_BYTES); assertEquals(30, RealtimeTranscriber.QUEUE_CHUNKS) // 30 x 100 ms = 3 s
        tx.cancel()
        // A real socket error still closes it.
        val c2 = Conn(); c2.stall.set(false); val e2 = AtomicInteger()
        RealtimeTranscriber("wss://x.invalid/v1/audio/transcriptions/live", "k", {}, {}, { e2.incrementAndGet() },
            { _, _ -> RealtimeTranscriber.Dial.Ok(c2) }, gate = { true }, readyTimeoutMs = 2_000, settleMs = 100).start()
        Thread.sleep(100); c2.inbox.add("""{"type":"error"}""")
        val u2 = System.currentTimeMillis() + 2_000
        while (e2.get() == 0 && System.currentTimeMillis() < u2) Thread.sleep(5)
        assertEquals(1, e2.get())
    }
}
