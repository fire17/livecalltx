package com.fire17.livecalltx

import com.fire17.livecalltx.calibration.ProbeResult
import com.fire17.livecalltx.calibration.Scoring
import com.fire17.livecalltx.calibration.Block
import com.fire17.livecalltx.diag.DiagStore
import com.fire17.livecalltx.link.LinkStatus
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * The read-only Genie Link must never leak call content or credentials. Every reply type is built from fake
 * data loaded with sentinel values (a phone number, an API key, a transcript line, a contact name, a host),
 * pushed through every free-text input the reply builders accept; none may appear in any serialized reply.
 * Plus source scans: the link package never touches the key store, secrets, transcripts or the UI turn list.
 */
/** org.json in Android unit tests has keys() but no keySet(); this works on both. */
private fun org.json.JSONObject.keyNames(): Set<String> = keys().asSequence().toSet()

class GenieLinkForbiddenFieldTest {
    private val phone = "+972541234567"
    // Deliberately NOT shaped like any real provider key, so secret scanners never flag the test itself.
    private val key = "SENTINEL_FAKE_KEY_9f8e7d6c5b4a"
    private val transcript = "SENTINEL TRANSCRIPT shalom what did you say"
    private val contact = "SentinelContactMoshe"
    private val host = "sentinel-host.example.org"
    private val sentinels = listOf(phone, "0541234567", "541234567", key, "SENTINELKEY", transcript, "SENTINEL TRANSCRIPT",
        contact, host, "sentinel")

    @After fun clean() = DiagStore.reset()

    /** Free-text slots get a sentinel-bearing string; numbers get extreme values. */
    private fun loaded(s: String) = "$s|$phone|$key|$contact|$host|$transcript"

    private fun allReplies(): List<JSONObject> {
        DiagStore.reset()
        // Visualizer: sources tried, one refused with a sentinel "exception class", levels incl. NaN/inf.
        DiagStore.vizBegin(1000)
        DiagStore.vizTry(3); DiagStore.vizError(3, loaded("SecurityException"))
        DiagStore.vizTry(4); DiagStore.vizError(4, "$contact Exception")
        DiagStore.vizTry(6); DiagStore.vizChosen(6, false)
        repeat(5000) { i -> DiagStore.vizLevel(if (i % 97 == 0) Double.NaN else -40.0 + (i % 30), i % 50 == 0) }
        DiagStore.vizEnd(2000)
        // Calibration: probe names and error strings are sentinel-loaded; only ints/booleans may survive.
        DiagStore.probeBegin()
        DiagStore.probeLevel(2, 1234.0); DiagStore.probeLevel(4, Double.POSITIVE_INFINITY)
        val blocks = (1..3).flatMap { step -> (0 until 200).map { i ->
            Block(step, if (i % 4 == 0) 40.0 else 3000.0, if (step == 2) 60.0 else 1500.0, 6000, i == 7, false) } }
        DiagStore.calibrationDone(Scoring.score(blocks), listOf(
            ProbeResult(3, loaded("VOICE_DOWNLINK"), loaded("UnsupportedOperationException"), false, null, false, false, 0),
            ProbeResult(2, contact, null, true, "$phone Exception", true, false, 9000),
            ProbeResult(99, transcript, null, true, null, true, true, 32767)), now = 3000)
        val snap = DiagStore.snapshot()
        val facts = LinkStatus.Facts(loaded("0.1.7"), 8, true, false, true, 2, true, 123_456)
        return listOf(
            LinkStatus.hello("0.1.7", 8, "agent:mag21"),
            LinkStatus.hello(loaded("0.1.7"), 8, loaded("agent:x")),
            LinkStatus.ping("0.1.7", 8, loaded("agent:mag21")),
            LinkStatus.ping("0.1.7", 8, null),
            LinkStatus.status(facts),
            LinkStatus.status(facts.copy(versionName = "0.1.7", callState = null)),
            LinkStatus.recent(snap),
            LinkStatus.recent(DiagStore.Snapshot(null, null)),
            LinkStatus.unknownCommand(),
            LinkStatus.failure(IllegalStateException(loaded("boom"))),
            LinkStatus.failure(object : RuntimeException(transcript) {}),
        )
    }

    @Test fun noSentinelInAnySerializedReply() {
        val replies = allReplies()
        replies.forEach { r ->
            val text = r.toString()
            sentinels.forEach { s -> assertFalse("reply leaks '$s': $text", text.contains(s, ignoreCase = true)) }
            assertFalse(text, text.contains("token"))
        }
    }

    /** Every string value in every reply is a fixed label from a closed vocabulary (or a version / genie id). */
    @Test fun everyStringValueIsAFixedLabel() {
        val label = Regex("""^[A-Za-z0-9_]{1,64}$""")
        fun walk(v: Any?, path: String) {
            when (v) {
                is JSONObject -> v.keys().forEach { k -> assertTrue("key $k", label.matches(k)); walk(v.get(k), "$path.$k") }
                is JSONArray -> for (i in 0 until v.length()) walk(v.get(i), "$path[$i]")
                is String -> assertTrue("$path = '$v'", label.matches(v) || v == "0.1.7" || v == "agent:mag21")
                is Number -> assertTrue("$path = $v", v.toDouble().isFinite())
                else -> Unit // booleans, JSONObject.NULL
            }
        }
        allReplies().forEach { walk(it, "") }
    }

    @Test fun replyShapes() {
        val r = allReplies()
        assertEquals(setOf("ok", "app", "version", "versionCode", "genie", "read_only", "verbs"), r[0].keyNames())
        assertEquals("livecalltx", r[0].getString("app"))
        // v0.3.1 explicit allow-list: three read-only status verbs, device_key (PUBLIC key material only), and the
        // sealed key_offer/key_status (keyoffer/KeyOffer.kt, KeyOfferTest).
        assertEquals(listOf("ping", "status", "recent"), LinkStatus.READ_VERBS)
        assertEquals(listOf("device_key", "key_offer", "key_status"), LinkStatus.KEY_VERBS)
        // v0.3.7 (owner ACC4D8B5): + the "Mac (Codex)" Live route verbs, exactly these three (MacRelayTest).
        assertEquals(listOf("live_poll", "live_answer", "live_event"), LinkStatus.LIVE_VERBS)
        assertEquals(LinkStatus.READ_VERBS + LinkStatus.KEY_VERBS + LinkStatus.LIVE_VERBS, LinkStatus.VERBS)
        assertEquals(JSONObject.NULL, r[2].get("genie")) // sentinel-bearing genie id is dropped, not echoed
        val st = r[4]
        assertEquals(setOf("ok", "app", "version", "versionCode", "gates", "permissions", "accessibility_bound",
            "call_state", "speakerphone_on", "link_uptime_s", "apiplan_key_present", "shield"), st.keyNames())
        // v0.4.0-b5 (lead: shield chain on the link): numbers, booleans and fixed [A-Za-z0-9_] labels only, never words
        for (o in listOf(st.getJSONObject("shield"), r[6].getJSONObject("shield"))) o.keys().forEach { k ->
            assertTrue(k, k.startsWith("shield_"))
            val v = o.get(k)
            assertTrue("$k=$v", v is Number || v is Boolean || (v is String && Regex("^[A-Za-z0-9_]{1,48}$").matches(v)))  // b10: judge error codes up to 48 (conversation_already_has_active_response = 40)
        }
        // v0.3.1: a boolean ONLY (never the key, its length, prefix or host).
        assertTrue(st.get("apiplan_key_present") is Boolean)
        assertEquals("unknown", st.getString("version"))
        assertEquals("OFFHOOK", st.getString("call_state"))
        assertEquals("UNKNOWN", r[5].getString("call_state"))
        assertEquals(setOf("REAL_AUDIO_NETWORK_ENABLED", "ENROLLMENT_ENABLED", "LOCAL_CALIBRATION_ENABLED"), st.getJSONObject("gates").keyNames())
        assertEquals(setOf("RECORD_AUDIO", "READ_PHONE_STATE"), st.getJSONObject("permissions").keyNames())
        assertEquals(123L, st.getLong("link_uptime_s"))
        val viz = r[6].getJSONObject("visualizer")
        assertEquals("VOICE_RECOGNITION", viz.getString("chosen_source"))
        assertTrue(viz.getJSONArray("levels_db").length() in 1..DiagStore.MAX_LEVELS)
        assertEquals("OTHER_ERROR", viz.getJSONArray("sources_tried").getJSONObject(0).getString("error_class"))
        val src = r[6].getJSONObject("calibration").getJSONArray("sources")
        assertEquals(listOf("VOICE_DOWNLINK", "VOICE_UPLINK", "OTHER"), (0 until src.length()).map { src.getJSONObject(it).getString("source") })
        assertEquals(JSONObject.NULL, r[7].get("visualizer"))
        assertEquals(setOf("error", "class"), r[9].keyNames())
    }

    // ---------------- source scans ----------------
    private val main = File(File(System.getProperty("lctx.project")), "src/main/java/com/fire17/livecalltx")
    private fun linkSources() = File(main, "link").listFiles { f -> f.extension == "kt" }.orEmpty().toList().also {
        assertTrue("link sources missing", it.size >= 5)
    } + File(main, "diag/DiagStore.kt")

    @Test fun linkPackageNeverTouchesSecretsTranscriptsOrCallLabels() {
        // Regexes, so iroh's SecretKey and plain-English comments do not trip the scan.
        val forbidden = listOf("""DeviceStore""", """\.key\(\)""", """\bSecret\b""", """livecalltx\.secure""", """\bUiState\b""",
            """\.turns?\b""", """TranscriptParser""", """TranscriptEvent""", """\bManualKey\b""", """\bEnrollment\b""",
            """\bCallStateMachine\b""", """\bCallAction\b""", """\.label\b""", """\bSpeaker\b""", """LiveSocket""",
            """RealtimeTranscriber""", """saveConfig""", """\.config\(\)""", """"host"""", """INCOMING_NUMBER""", """incoming_number""",
            """ContactsContract""", """READ_CONTACTS""", """ShortArray""", """\bAudioRecord\b""", """openFileOutput""", """FileOutputStream""")
            .map { Regex(it) }
        linkSources().forEach { f ->
            val s = f.readText()
            forbidden.forEach { assertFalse("${f.name} references ${it.pattern}", it.containsMatchIn(s)) }
        }
    }

    @Test fun linkIsReadOnlyAndNeverLogsSecrets() {
        val link = File(main, "link/Link.kt").readText()
        assertTrue(link.contains("\"livecalltx/1\""))
        val verbs = Regex(""""([a-z_]+)" ->""").findAll(link).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("ping", "status", "recent", "device_key", "key_offer", "key_status", "live_poll", "live_answer", "live_event"), verbs)
        linkSources().forEach { f ->
            val s = f.readText()
            Regex("""Log\.[a-z]\([^\n]*""").findAll(s).forEach { m ->
                assertFalse("${f.name} logs a secret: ${m.value}", Regex("code|token|auth|given|line", RegexOption.IGNORE_CASE)
                    .containsMatchIn(m.value.substringAfter(",")))
            }
            assertFalse(f.name, s.contains("println"))
        }
        val binding = File(main, "link/Binding.kt").readText()
        assertTrue(binding.contains("\"livecalltx.binding\"")); assertTrue(binding.contains("\"LIVECALLTX \${nodeId(ctx)}:\${code(ctx)}\""))
        assertTrue(binding.contains("MessageDigest.isEqual"))
    }

    @Test fun linkIsOffByDefaultAndVisible() {
        val svc = File(main, "link/LinkService.kt").readText()
        assertTrue(svc.contains("getBoolean(\"enabled\", false)"))
        assertTrue(svc.contains("FOREGROUND_SERVICE_TYPE_SPECIAL_USE")); assertTrue(svc.contains("\"עצור\""))
        val settings = File(main, "ui/SettingsActivity.kt").readText()
        assertTrue(settings.contains("text = \"חבר ג'יני\"")); assertTrue(settings.contains("LinkService.enable(this)"))
        val pair = File(main, "link/GenieLinkActivity.kt").readText()
        assertTrue(pair.contains("\"שתף עם הג'יני שלי\"")); assertTrue(pair.contains("\"אפשר פעולה ברקע\""))
        assertTrue(pair.contains("ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS")); assertTrue(pair.contains("FLAG_SECURE"))
        val manifest = File(main.parentFile.parentFile.parentFile.parentFile, "AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:name=\".link.LinkService\" android:exported=\"false\""))
        assertTrue(manifest.contains("android:foregroundServiceType=\"specialUse\""))
        assertFalse(manifest.contains("uses-permission android:name=\"android.permission.RECEIVE_BOOT_COMPLETED\""))
        assertFalse(manifest.contains("uses-permission android:name=\"android.permission.CAPTURE_AUDIO_OUTPUT\""))
    }
}
