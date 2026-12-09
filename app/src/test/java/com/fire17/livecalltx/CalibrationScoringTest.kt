package com.fire17.livecalltx

import com.fire17.livecalltx.calibration.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class CalibrationScoringTest {
    /** Synthetic envelope: 200 blocks per step, a few silent gaps per step so the 20th percentile is room noise. */
    private fun run(
        me: Pair<Double, Double>, them: Pair<Double, Double>, both: Pair<Double, Double> = 2000.0 to 1000.0,
        silent: Boolean = false, silencedEvery: Int = 0,
    ): List<Block> {
        val out = ArrayList<Block>()
        for (step in 1..3) for (i in 0 until 200) {
            val gap = silent || i % 4 == 0
            val (r, n) = if (gap) 40.0 to 20.0 else when (step) { 1 -> me; 2 -> them; else -> both }
            val wobble = 1.0 + (i % 7) * 0.01 // deterministic, keeps medians stable
            val sil = silencedEvery > 0 && i % silencedEvery == 1
            out += Block(step, r * wobble, n * wobble, (r * 2).toInt(), sil, false)
        }
        return out
    }

    @Test fun cleanSeparation_isGood() {
        // me: N keeps ~half of R (-6 dB); them: AEC removes far end from N (-26 dB).
        val s = Scoring.score(run(me = 3000.0 to 1500.0, them = 1200.0 to 60.0))
        assertEquals(Verdict.GOOD, s.verdict)
        assertEquals(1.0, s.acc1!!, 1e-9); assertEquals(1.0, s.acc2!!, 1e-9); assertEquals(1.0, s.combined!!, 1e-9)
        assertTrue(s.medianGapDb!! >= Scoring.GOOD_GAP_DB)
        assertEquals(150, s.voiced1); assertEquals(150, s.voiced2)
        assertFalse(s.clientSilenced)
    }

    @Test fun overlap_isNotGood() {
        // Both sides give the same N/R ratio: nothing tells them apart.
        val s = Scoring.score(run(me = 3000.0 to 1500.0, them = 1200.0 to 600.0))
        assertNotEquals(Verdict.GOOD, s.verdict)
        assertTrue(s.medianGapDb!! < Scoring.GOOD_GAP_DB)
    }

    @Test fun smallGap_highAccuracy_isOnlyWeak() {
        val s = Scoring.score(run(me = 3000.0 to 1500.0, them = 1200.0 to 400.0)) // ~3.5 dB apart
        assertTrue(s.acc1!! >= 0.9 && s.acc2!! >= 0.9)
        assertEquals(Verdict.WEAK, s.verdict)
    }

    @Test fun allSilent_noVerdict() {
        val s = Scoring.score(run(me = 0.0 to 0.0, them = 0.0 to 0.0, silent = true))
        assertEquals(Verdict.NO_VERDICT, s.verdict)
        assertNull(s.acc1); assertNull(s.acc2); assertNull(s.thresholdDb)
        assertEquals(0, s.voiced1); assertEquals(0, s.voiced2)
        assertEquals(Verdict.NO_VERDICT, Scoring.score(emptyList()).verdict)
    }

    @Test fun silencedClient_isFlaggedAndExcluded() {
        val blocks = run(me = 3000.0 to 1500.0, them = 1200.0 to 60.0, silencedEvery = 10)
        val s = Scoring.score(blocks)
        assertTrue(s.clientSilenced); assertEquals(blocks.count { it.silencedR }, s.silencedR)
        assertTrue(s.voiced1 < 150) // silenced blocks never count as evidence
        val text = Report.shareText(s, emptyList(), speakerOn = true)
        assertTrue(text.contains("silenced_r=${s.silencedR}"))
        assertTrue(Report.screenLines(Report.parse(text)).any { it.startsWith("אזהרה") })
    }

    @Test fun fullySilencedClient_noVerdict() {
        val blocks = run(me = 3000.0 to 1500.0, them = 1200.0 to 60.0).map { it.copy(silencedN = true) }
        val s = Scoring.score(blocks)
        assertEquals(Verdict.NO_VERDICT, s.verdict); assertEquals(blocks.size, s.silencedN)
    }

    @Test fun verdictBoundaries() {
        assertEquals(Verdict.GOOD, Scoring.verdict(0.90, 0.90, 6.0))
        assertEquals(Verdict.WEAK, Scoring.verdict(0.90, 0.90, 5.99))
        assertEquals(Verdict.WEAK, Scoring.verdict(0.70, 0.95, 20.0))
        assertEquals(Verdict.NONE, Scoring.verdict(0.69, 0.95, 20.0))
    }

    @Test fun thresholdsAreFixedConstants() {
        assertEquals(0.90, Scoring.GOOD_ACCURACY, 0.0); assertEquals(0.70, Scoring.WEAK_ACCURACY, 0.0)
        assertEquals(6.0, Scoring.GOOD_GAP_DB, 0.0); assertEquals(0.20, Scoring.VOICED_PERCENTILE, 0.0)
        assertEquals(3.0, Scoring.VOICED_MULTIPLIER, 0.0); assertEquals(150.0, Scoring.VOICED_FLOOR_RMS, 0.0)
        assertEquals(20, Scoring.STEP_SECONDS); assertEquals(100, Scoring.BLOCK_MS)
        val src = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx/calibration/Scoring.kt").readText()
        listOf("GOOD_ACCURACY = 0.90", "WEAK_ACCURACY = 0.70", "GOOD_GAP_DB = 6.0").forEach { assertTrue(it, src.contains("const val $it")) }
        assertFalse("scoring must stay pure JVM", src.contains("import android."))
    }

    @Test fun energyHelpers() {
        val buf = shortArrayOf(3, -4, 0, 0)
        assertEquals(kotlin.math.sqrt(25.0 / 2), Energy.rms(buf, 2), 1e-9)
        assertEquals(4, Energy.peak(buf, 4)); assertEquals(0.0, Energy.rms(buf, 0), 0.0)
    }

    @Test fun probeOutcomes_andLabels() {
        fun p(build: String? = null, init: Boolean = true, start: String? = null, rec: Boolean = true, sil: Boolean = false, max: Int = 0) =
            ProbeResult(4, "VOICE_CALL", build, init, start, rec, sil, max)
        assertEquals(ProbeOutcome.BLOCKED, p(build = "UnsupportedOperationException", init = false, rec = false).outcome)
        assertEquals(ProbeOutcome.BLOCKED, p(init = false, rec = false).outcome)
        assertEquals(ProbeOutcome.BLOCKED, p(start = "IllegalStateException", rec = false).outcome)
        assertEquals(ProbeOutcome.OPEN_SILENT, p(max = 0).outcome)
        assertEquals(ProbeOutcome.OPEN_SILENT, p(sil = true, max = 9000).outcome)
        assertEquals(ProbeOutcome.OPEN_AUDIO, p(max = 9000).outcome)
        assertEquals(listOf(3, 2, 4), Probes.SOURCES.map { it.first })
        val lines = Report.screenLines(Report.parse(Report.shareText(Scoring.score(emptyList()),
            listOf(ProbeResult(3, "VOICE_DOWNLINK", "UnsupportedOperationException", false, null, false, false, 0),
                ProbeResult(2, "VOICE_UPLINK", null, true, null, true, false, 0),
                ProbeResult(4, "VOICE_CALL", null, true, null, true, false, 9000)), speakerOn = true)))
        assertTrue(lines.contains("VOICE_DOWNLINK: ${Report.PROBE_BLOCKED}"))
        assertTrue(lines.contains("VOICE_UPLINK: ${Report.PROBE_SILENT}"))
        assertTrue(lines.contains("VOICE_CALL: ${Report.PROBE_AUDIO}"))
        assertEquals(Report.VERDICT_NO_DATA, lines.first())
    }

    @Test fun goodRun_rendersVerdictLine() {
        val s = Scoring.score(run(me = 3000.0 to 1500.0, them = 1200.0 to 60.0))
        val lines = Report.screenLines(Report.parse(Report.shareText(s, emptyList(), speakerOn = true)))
        assertEquals(Report.VERDICT_GOOD, lines.first())
        assertTrue(lines.any { it.startsWith("דיוק: שלב 1 — 100.0%") })
    }
}
