package com.fire17.livecalltx.dialertest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScoringTest {
    private fun run(src: Int, a: List<Double>, b: List<Double>, c: List<Double> = emptyList()): SourceRun =
        SourceRun(src).apply {
            build = "OK"; initialized = true; start = "OK"; recording = true
            add(Step.SETTLE, -120.0)   // settle blocks never count toward medians
            a.forEach { add(Step.A, it) }; b.forEach { add(Step.B, it) }; c.forEach { add(Step.C, it) }
        }

    @Test fun rmsOfFullScaleSquareIsZeroDb() {
        val buf = ShortArray(1600) { if (it % 2 == 0) 32767 else -32767 }
        assertEquals(0.0, Scoring.rmsDb(buf, buf.size), 0.01)
    }

    @Test fun rmsHalfScaleIsMinusSix() {
        val buf = ShortArray(1600) { 16384 }
        assertEquals(-6.02, Scoring.rmsDb(buf, buf.size), 0.01)
    }

    @Test fun silenceAndEmptyAreFloored() {
        assertEquals(Scoring.FLOOR_DB, Scoring.rmsDb(ShortArray(1600), 1600), 0.0)
        assertEquals(Scoring.FLOOR_DB, Scoring.rmsDb(ShortArray(4), 0), 0.0)
        assertEquals(Scoring.FLOOR_DB, Scoring.rmsDb(ShortArray(4), -3), 0.0)
    }

    @Test fun rmsUsesOnlyFirstNSamples() {
        val buf = ShortArray(1600); for (i in 0 until 800) buf[i] = 16384
        assertEquals(-6.02, Scoring.rmsDb(buf, 800), 0.01)
    }

    @Test fun medianOddEvenEmpty() {
        assertEquals(2.0, Scoring.median(listOf(3.0, 1.0, 2.0))!!, 0.0)
        assertEquals(2.5, Scoring.median(listOf(4.0, 1.0, 2.0, 3.0))!!, 0.0)
        assertNull(Scoring.median(emptyList()))
    }

    @Test fun deltaIsMedianBMinusMedianA() {
        val r = run(6, a = listOf(-70.0, -72.0, -60.0), b = listOf(-50.0, -55.0, -45.0, -52.0))
        assertEquals(-70.0, Scoring.medianFor(r, Step.A)!!, 0.0)
        assertEquals(-51.0, Scoring.medianFor(r, Step.B)!!, 0.0)
        assertEquals(19.0, Scoring.delta(r)!!, 1e-9)
        assertEquals(CaptureClass.CAPTURE, Scoring.captureClass(Scoring.delta(r)))
    }

    @Test fun deltaNeedsBothSteps() {
        assertNull(Scoring.delta(run(6, a = listOf(-70.0), b = emptyList())))
        assertEquals(CaptureClass.NA, Scoring.captureClass(null))
    }

    @Test fun captureThresholdsFollowThePlan() {
        assertEquals(CaptureClass.CAPTURE, Scoring.captureClass(10.0))
        assertEquals(CaptureClass.WEAK, Scoring.captureClass(9.9))
        assertEquals(CaptureClass.WEAK, Scoring.captureClass(3.0))
        assertEquals(CaptureClass.NONE, Scoring.captureClass(2.9))
        assertEquals(CaptureClass.NONE, Scoring.captureClass(-4.0))
    }

    @Test fun verdicts() {
        assertEquals(Verdict.BLOCKED, Scoring.verdict(SourceRun(3).apply { build = "UnsupportedOperationException" }))
        assertEquals(Verdict.BLOCKED, Scoring.verdict(SourceRun(3).apply { build = "OK"; initialized = false }))
        assertEquals(Verdict.BLOCKED, Scoring.verdict(SourceRun(3).apply { build = "OK"; initialized = true; start = "SecurityException" }))
        assertEquals(Verdict.OPEN_SILENT, Scoring.verdict(run(6, a = listOf(-120.0), b = listOf(-110.0))))
        assertEquals(Verdict.OPEN_AUDIO, Scoring.verdict(run(6, a = listOf(-80.0), b = listOf(-40.0))))
    }

    @Test fun settleTagging() {
        assertEquals(Step.SETTLE, Scoring.tag(Step.B, 100))
        assertEquals(Step.B, Scoring.tag(Step.B, Scoring.SETTLE_MS))
        assertEquals(Step.PROBE, Scoring.tag(Step.PROBE, 0))
    }

    @Test fun sourceOrderAndSplit() {
        assertEquals(listOf(3, 2, 4, 6, 9, 7, 1), Sources.ALL)
        assertEquals(listOf(3, 2, 4), Sources.PROBE.take(3))   // call sources probed first
        assertEquals(Sources.ALL.toSet(), (Sources.PROBE + Sources.SCRIPT).toSet())
        assertEquals(listOf(6, 7), Sources.SCRIPT)
        assertEquals("SCRIPT_VOICE_CALL", Sources.name(104))
    }

    @Test fun labelsAreSanitised() {
        assertEquals("SecurityException", Scoring.label("SecurityException"))
        assertEquals("NA", Scoring.label(null))
        assertEquals("NA", Scoring.label("+972-50-123"))
        assertEquals("abc", Scoring.label("a:b/c 1"))
        assertTrue(Scoring.label("x".repeat(99)).length <= 40)
    }

    @Test fun shareTextIsNumbersAndLabelsOnly() {
        val runs = listOf(
            SourceRun(3).apply { build = "UnsupportedOperationException" },
            run(6, a = listOf(-70.0), b = listOf(-48.5), c = listOf(-30.0)).apply { silencedChecks = 4; silencedTrue = 1 },
            run(107, a = listOf(-90.0), b = listOf(-88.0)),
        )
        val meta = Meta(35, true, false, true, "+972 50-123-4567", intArrayOf(1, 1, 0), 1, true)
        val text = ShareText.build(meta, runs)
        val line = Regex("""^[a-z0-9_]{1,40}=(-?\d+(\.\d)?|\d+of\d+|v\d+|[A-Za-z_]{1,40})$""")
        text.lines().forEach { assertTrue(it, line.matches(it)) }
        assertFalse(text.contains("972")); assertFalse(text.contains("+")); assertFalse(text.contains(" "))
        assertFalse(text.contains("http")); assertFalse(text.contains(":"))
        assertTrue(text.contains("s6_delta_db=21.5")); assertTrue(text.contains("s6_class=CAPTURE"))
        assertTrue(text.contains("s3_verdict=BLOCKED")); assertTrue(text.contains("s3_delta_db=NA"))
        assertTrue(text.contains("s107_name=SCRIPT_VOICE_COMMUNICATION"))
        assertTrue(text.contains("speaker_request=NA"))   // a phone-number-like label collapses to NA
        assertEquals(6 to 21.5, ShareText.best(runs)!!.let { it.first to Math.round(it.second * 10) / 10.0 })
    }
}
