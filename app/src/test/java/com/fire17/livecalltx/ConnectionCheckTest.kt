package com.fire17.livecalltx

import com.fire17.livecalltx.secure.Secret
import com.fire17.livecalltx.stt.ConnectionCheck
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class ConnectionCheckTest {
    private class Fake(
        var answer: ConnectionCheck.Open = ConnectionCheck.Open.Connected,
        events: List<String> = listOf("""{"type":"ready"}"""),
        val blockRead: Boolean = false,
        val blockOpen: Boolean = false,
        val timeout: Boolean = false
    ) : ConnectionCheck.Transport {
        val incoming = ConcurrentLinkedQueue(events)
        val sent = ConcurrentLinkedQueue<String>()
        val opened = CountDownLatch(1)
        val reading = CountDownLatch(1)
        val released = CountDownLatch(1)
        val closes = AtomicInteger()
        val opens = AtomicInteger()
        val reads = AtomicInteger()
        var requestedUrl = ""
        override fun open(url: String, key: Secret): ConnectionCheck.Open {
            opens.incrementAndGet(); requestedUrl = url; opened.countDown()
            if (blockOpen) released.await(5, TimeUnit.SECONDS)
            return answer
        }
        override fun read(): String? {
            reads.incrementAndGet(); reading.countDown()
            if (blockRead) released.await(5, TimeUnit.SECONDS)
            if (timeout) throw SocketTimeoutException("fixture-server-detail-never-display")
            return incoming.poll()
        }
        override fun stop() { sent.add(ConnectionCheck.STOP) }
        override fun close() { closes.incrementAndGet(); released.countDown() }
    }
    private class Run(val fake: Fake, timeoutMs: Long = 15_000) {
        val result = AtomicReference<ConnectionCheck.Result>()
        val calls = AtomicInteger()
        val done = CountDownLatch(1)
        val check = ConnectionCheck(fake, timeoutMs)
        init {
            check.start("example.invalid", "gpt-4o-transcribe", "gpt-realtime-2.1", Secret.of("fixture-not-a-real-key")) {
                result.set(it); calls.incrementAndGet(); done.countDown()
            }
        }
        fun await(): ConnectionCheck.Result {
            assertTrue("bounded completion", done.await(5, TimeUnit.SECONDS))
            return result.get()
        }
    }
    @Test fun readySendsOnlyStopThenClosesAndMakesLimitedClaim() {
        val fake = Fake(); val run = Run(fake)
        val result = run.await()
        assertEquals(ConnectionCheck.Outcome.ACCEPTED, result.outcome)
        assertEquals(listOf("{\"type\":\"stop\"}"), fake.sent.toList())
        assertTrue(fake.closes.get() >= 1); assertEquals(1, run.calls.get())
        assertTrue(fake.requestedUrl.startsWith("wss://example.invalid/v1/audio/transcriptions/live?"))
        assertFalse(fake.requestedUrl.contains("fixture-not-a-real-key"))
        assertTrue(result.message().contains("לא נשלח שמע"))
        assertTrue(result.message().contains("לא הוכחו"))
        assertTrue(result.message().contains("מודל שאושר בשרת: לא ידוע"))
    }
    @Test fun httpRefusalsExposeOnlyStatus() {
        listOf(400, 401, 403, 426, 429, 502).forEach { status ->
            val fake = Fake(answer = ConnectionCheck.Open.Refused(status)); val result = Run(fake).await()
            assertEquals(ConnectionCheck.Outcome.HTTP_REFUSED, result.outcome)
            assertTrue(result.message().contains("HTTP $status")); assertTrue(fake.sent.isEmpty())
            assertEquals(0, fake.reads.get()); assertTrue(fake.closes.get() >= 1)
        }
    }
    @Test fun statusAndCloseHintsAreFixedTextOnly() {
        val refused = ConnectionCheck.Result(ConnectionCheck.Outcome.HTTP_REFUSED, 403).message()
        assertTrue(refused.contains("HTTP 403")); assertTrue(refused.contains("כנראה")); assertTrue(refused.contains("נדרש מפתח לקוח"))
        assertTrue(ConnectionCheck.Result(ConnectionCheck.Outcome.HTTP_REFUSED, 401).message().contains("HTTP 401"))
        assertTrue(ConnectionCheck.Result(ConnectionCheck.Outcome.HTTP_REFUSED, 418).message().contains("HTTP 418);"))
        val closed = ConnectionCheck.Result(ConnectionCheck.Outcome.FAILED, closeCode = 1011).message()
        assertTrue(closed.contains("קוד סגירה 1011")); assertTrue(closed.contains("כנראה הספק סירב"))
        assertFalse(ConnectionCheck.Result(ConnectionCheck.Outcome.FAILED, closeCode = 99999).message().contains("99999"))
        assertFalse(ConnectionCheck.Result(ConnectionCheck.Outcome.FAILED).message().contains("קוד סגירה"))
    }
    @Test fun serverCloseCodeReachesFailureResult() {
        val fake = object : ConnectionCheck.Transport {
            override fun open(url: String, key: Secret) = ConnectionCheck.Open.Connected
            override fun read(): String? = null
            override fun stop() = Unit
            override fun close() = Unit
            override fun closeCode() = 1012
        }
        val done = CountDownLatch(1); val got = AtomicReference<ConnectionCheck.Result>()
        ConnectionCheck(fake).start("example.invalid", "gpt-4o-transcribe", "", Secret.of("fixture-not-a-real-key")) { got.set(it); done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(1012, got.get().closeCode); assertTrue(got.get().message().contains("בהפעלה מחדש"))
    }
    @Test fun connectFailureDoesNotSendStop() {
        val fake = Fake(answer = ConnectionCheck.Open.Failed)
        assertEquals(ConnectionCheck.Outcome.FAILED, Run(fake).await().outcome)
        assertTrue(fake.sent.isEmpty()); assertTrue(fake.closes.get() >= 1)
    }
    @Test fun serverErrorTextNeverReachesResult() {
        val fake = Fake(events = listOf("""{"type":"error","message":"fixture-private-server-detail"}"""))
        val result = Run(fake).await()
        assertEquals(ConnectionCheck.Outcome.FAILED, result.outcome)
        assertFalse(result.message().contains("fixture-private")); assertTrue(fake.sent.isEmpty())
    }
    @Test fun handoffGuardTakesPrecedenceEvenOnReady() {
        listOf("""{"type":"response.created"}""", """{"type":"ready","tools":[]}""",
            """{"type":"ready","nested":{"handoff":true}}""").forEach { event ->
            val fake = Fake(events = listOf(event))
            assertEquals(ConnectionCheck.Outcome.HANDOFF_BLOCKED, Run(fake).await().outcome)
            assertTrue(fake.sent.isEmpty()); assertTrue(fake.closes.get() >= 1)
        }
    }
    @Test fun malformedEventClosesWithoutExposingText() {
        val fake = Fake(events = listOf("fixture-invalid-json"))
        assertEquals(ConnectionCheck.Outcome.FAILED, Run(fake).await().outcome)
        assertTrue(fake.sent.isEmpty()); assertTrue(fake.closes.get() >= 1)
    }
    @Test fun readTimeoutIsSanitizedAndClosed() {
        val fake = Fake(timeout = true); val result = Run(fake).await()
        assertEquals(ConnectionCheck.Outcome.TIMEOUT, result.outcome)
        assertFalse(result.message().contains("fixture-server")); assertTrue(fake.closes.get() >= 1)
    }
    @Test fun overallTimeoutClosesBlockedRead() {
        val fake = Fake(blockRead = true); val run = Run(fake, 100)
        assertEquals(ConnectionCheck.Outcome.TIMEOUT, run.await().outcome)
        assertEquals(1, run.calls.get()); assertTrue(fake.sent.isEmpty()); assertTrue(fake.closes.get() >= 1)
    }
    @Test fun cancelClosesReadAndCannotReportLateSuccess() {
        val fake = Fake(blockRead = true); val run = Run(fake)
        assertTrue(fake.reading.await(5, TimeUnit.SECONDS)); run.check.cancel()
        assertEquals(ConnectionCheck.Outcome.CANCELLED, run.await().outcome)
        run.check.cancel()
        assertEquals(1, run.calls.get()); assertTrue(fake.sent.isEmpty()); assertTrue(fake.closes.get() >= 1)
    }
    @Test fun cancelDuringConnectClosesTransport() {
        val fake = Fake(blockOpen = true); val run = Run(fake)
        assertTrue(fake.opened.await(5, TimeUnit.SECONDS)); run.check.cancel()
        assertEquals(ConnectionCheck.Outcome.CANCELLED, run.await().outcome)
        assertTrue(fake.sent.isEmpty()); assertTrue(fake.closes.get() >= 1)
    }
    @Test fun eventLimitIsBounded() {
        val fake = Fake(events = List(40) { """{"type":"unknown"}""" })
        assertEquals(ConnectionCheck.Outcome.FAILED, Run(fake).await().outcome)
        assertEquals(32, fake.reads.get()); assertTrue(fake.sent.isEmpty())
    }
    @Test fun invalidHostNeverOpensTransport() {
        val fake = Fake(); val check = ConnectionCheck(fake)
        var result: ConnectionCheck.Result? = null
        check.start("http://example.invalid", "gpt-4o-transcribe", "", Secret.of("fixture-not-a-real-key")) { result = it }
        assertEquals(ConnectionCheck.Outcome.FAILED, result!!.outcome)
        assertEquals(0, fake.opens.get()); assertTrue(fake.sent.isEmpty())
    }
    @Test fun outboundSurfaceHasNoCaptureOrArbitraryAudioMessagePath() {
        assertEquals(setOf("type"), JSONObject(ConnectionCheck.STOP).keys().asSequence().toSet())
        assertEquals("stop", JSONObject(ConnectionCheck.STOP).getString("type"))
        val source = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx/stt/ConnectionCheck.kt").readText()
        listOf("AudioRecord", "RealtimeTranscriber", "sendBinary", "input_audio_buffer", "session.update", "Live1", "audio.Pcm").forEach {
            assertFalse(it, source.contains(it))
        }
        assertEquals(1, Regex("sendText\\(").findAll(source).count())
        assertTrue(source.contains("sendText(STOP)")); assertTrue(source.contains("HandoffGuard.forbidden"))
    }
    @Test fun nativeKeyFieldNeverPrefillsOrUsesClipboardOrSavedState() {
        val source = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx/ui/SettingsActivity.kt").readText()
        assertTrue(source.contains("TYPE_TEXT_VARIATION_PASSWORD")); assertTrue(source.contains("TYPE_TEXT_FLAG_NO_SUGGESTIONS"))
        assertTrue(source.contains("IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS")); assertTrue(source.contains("isSaveEnabled = false"))
        assertTrue(source.contains("FLAG_SECURE")); assertTrue(source.contains("keyInput.text.clear()"))
        assertFalse(source.contains("ClipboardManager")); assertFalse(source.contains("useValue"))
        assertFalse(source.contains("מחובר ✓")); assertTrue(source.contains("מפתח שמור במכשיר"))
        assertTrue(source.contains("connectionCheck !== probe")); assertTrue(source.contains("override fun onDestroy"))
        assertTrue(ReleaseGate.REAL_AUDIO_NETWORK_ENABLED); assertFalse(ReleaseGate.ENROLLMENT_ENABLED) // v0.3.1 approved gate
    }
}
