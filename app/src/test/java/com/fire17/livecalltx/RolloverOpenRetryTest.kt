package com.fire17.livecalltx

import com.fire17.livecalltx.stt.LiveCall
import com.fire17.livecalltx.stt.LiveTranscription
import com.fire17.livecalltx.stt.RolloverSide
import com.fire17.livecalltx.shizu.tap.PcmFrames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** b2: a failed FIRST open retries on the reconnect ladder for 502 (another upstream member); 401/403/429 are final. */
class RolloverOpenRetryTest {
    private class FakeTimer : LiveCall.Timer {
        val tasks = ArrayList<Pair<Long, () -> Unit>>()
        override fun after(ms: Long, task: () -> Unit): () -> Unit { val t = ms to task; tasks += t; return { tasks.remove(t) } }
        /** Runs the earliest pending task with exactly [ms] delay. */
        fun fire(ms: Long) { val t = tasks.first { it.first == ms }; tasks.remove(t); t.second() }
    }

    private fun run(firstError: String): Triple<Int, List<String>, FakeTimer> {
        val timer = FakeTimer(); val states = ArrayList<String>(); var gens = 0; var ended = 0
        val side = RolloverSide(PcmFrames.SIDE_FAR, LiveTranscription.SideFactory { _, gen, _, _, onState ->
            gens++
            object : LiveTranscription.SideSession {
                override fun start() { if (gen == 0) onState("socket_error:$firstError") else onState("socket:live") }
                override fun append(samples16k: ShortArray) {}
                override fun finish() {}
                override fun cancel() {}
            }
        }, {}, { states += it }, { ended++ }, timer, 60_000L, true)
        assertTrue(side.create()); side.start()
        if (ended == 0 && timer.tasks.any { it.first == 1_000L }) timer.fire(1_000L)
        states += "ended=$ended"
        return Triple(gens, states, timer)
    }

    @Test fun firstOpen502RetriesAfterOneSecond() {
        val (gens, states, _) = run("http_502")
        assertEquals(2, gens)
        assertTrue(states.toString(), RolloverSide.ROLL + "reconnecting" in states)
        assertTrue(states.toString(), RolloverSide.ROLL + "reconnected" in states)
        assertTrue(states.toString(), "ended=0" in states)
    }

    @Test fun refusalsAreFinal() {
        for (code in listOf("http_401", "http_403", "http_429")) {
            val (gens, states, _) = run(code)
            assertEquals(code, 1, gens)
            assertTrue("$code $states", RolloverSide.ROLL + "refused:" + code.uppercase() in states)
            assertTrue("$code $states", "ended=1" in states)
        }
    }
}
