package com.fire17.livecalltx

import com.fire17.livecalltx.secure.*
import com.fire17.livecalltx.stt.Endpoint
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class EnrollmentTest {
    @Test fun requestShape() {
        val j = Enrollment.request("test-device", "00000000-0000-0000-0000-000000000000", "0.1.0")
        assertEquals(setOf("app","name","install_id","version"), j.keys().asSequence().toSet())
        assertEquals("livecalltx",j.getString("app")); assertEquals("test-device",j.getString("name"))
        assertEquals("0.1.0",j.getString("version")); assertEquals("00000000-0000-0000-0000-000000000000",j.getString("install_id"))
    }
    @Test fun statusMessages() {
        assertEquals("ההרשמה עוד לא פתוחה", Enrollment.message(403, """{"error":{"message":"enrollment is closed for livecalltx"}}"""))
        assertEquals("יותר מדי ניסיונות, נסה שוב עוד רגע", Enrollment.message(429))
        assertEquals("השרת לא זמין", Enrollment.message(503))
        assertEquals("החיבור נכשל (401)", Enrollment.message(401, "never display this"))
        assertEquals("החיבור נכשל (403)", Enrollment.message(403, """{"error":{"message":"private internal detail"}}"""))
    }
    @Test fun responseExtractsKeyButNothingPrintsIt() {
        val fake = "test-only-not-a-real-key"
        val secret = Enrollment.key("""{"key":"$fake","id":"ignored","label":"ignored"}""")
        assertEquals(fake, secret.useValue { it }); assertFalse(secret.toString().contains(fake))
        val store = object : KeyStorePort() {
            private var saved: Secret? = null
            override fun key() = saved
            override fun saveKey(key: Secret) { saved = key }
            override fun clearKey() { saved = null }
        }
        store.saveKey(secret); assertFalse(store.toString().contains(fake)); assertTrue(store.toString().contains("redacted"))
        store.clearKey(); assertNull(store.key())
    }
    @Test fun liveUrlIncludesRtOnlyWhenNonblank() {
        // v0.3.4: the ignored `rt` parameter is no longer sent by default (research: the server ignores it).
        assertEquals("wss://example.invalid/v1/audio/transcriptions/live?language=he&model=gpt-4o-transcribe", Endpoint.live("example.invalid"))
        assertEquals("wss://example.invalid/v1/audio/transcriptions/live?language=he&model=gpt-4o-transcribe&rt=x", Endpoint.live("example.invalid", realtime = "x"))
        val blank = Endpoint.live("https://example.invalid/", realtime = " ")
        assertEquals("wss://example.invalid/v1/audio/transcriptions/live?language=he&model=gpt-4o-transcribe", blank)
        assertFalse(blank.contains("rt="))
    }
    @Test(expected = IllegalArgumentException::class) fun rejectNonTlsHost() { Endpoint.enroll("http://example.invalid") }
    @Test fun sourcesNeverLogSecretsAudioOrTranscript() {
        val root = File(System.getProperty("lctx.project"), "src/main")
        val source = root.walkTopDown().filter { it.extension in setOf("kt","js") }.toList()
        assertTrue(source.isNotEmpty())
        source.forEach { file ->
            val s = file.readText()
            assertFalse(file.name, Regex("\\b(?:Log\\.[vdiew]|println|print|console\\.(?:log|debug|warn|error))\\s*\\(").containsMatchIn(s))
        }
        val store = File(root, "java/com/fire17/livecalltx/secure/DeviceStore.kt").readText()
        assertTrue(store.contains(": KeyStorePort()")); assertFalse(store.contains("override fun toString")) // final redaction on tested base
    }
}
