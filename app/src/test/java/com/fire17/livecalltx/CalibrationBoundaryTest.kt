package com.fire17.livecalltx

import com.fire17.livecalltx.calibration.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Source scans: the calibration package is local-only, keeps no PCM, and nothing in the app asks to be the dialer. */
class CalibrationBoundaryTest {
    private val project = File(System.getProperty("lctx.project"))
    private val main = File(project, "src/main")
    private val calibration = File(main, "java/com/fire17/livecalltx/calibration")
    private fun calibrationSources() = calibration.listFiles { f -> f.extension == "kt" }.orEmpty().toList().also {
        assertTrue("calibration sources missing", it.size >= 5)
    }

    @Test fun calibrationPackageCannotReachTheNetworkOrWriteFiles() {
        val forbidden = listOf("java.net", "Socket", "URL", "Http", "LiveSocket", "RealtimeTranscriber", "Log.",
            "FileOutputStream", "okhttp", "com.fire17.livecalltx.stt", "openFileOutput", "File(", "println")
        calibrationSources().forEach { f ->
            val s = f.readText()
            forbidden.forEach { assertFalse("${f.name} contains $it", s.contains(it)) }
        }
    }

    @Test fun noPcmFieldOutlivesARead() {
        calibrationSources().forEach { f ->
            val s = f.readText()
            // No class-level sample storage: ShortArray/ByteArray/FloatArray only as locals inside a function body.
            assertFalse(f.name, Regex("""(?m)^[ ]{4}(private\s+|internal\s+|@Volatile\s+)*va[lr]\s+\w+\s*(:\s*)?[^\n=]*=\s*(ShortArray|ByteArray|FloatArray)""").containsMatchIn(s))
            assertFalse(f.name, Regex("""(?m)^[ ]{4}(private\s+|internal\s+|@Volatile\s+)*va[lr]\s+\w+\s*:\s*(ShortArray|ByteArray|FloatArray|List<Short>)""").containsMatchIn(s))
            assertFalse(f.name, s.contains("copyOf("))
            assertFalse(f.name, s.contains("ByteBuffer"))
        }
        val capture = File(calibration, "CalibrationCapture.kt").readText()
        assertTrue(capture.contains("bufR.fill(0); bufN.fill(0) // PCM is gone before the next read"))
        assertTrue(capture.contains("compareAndSet(false, true)")) // release exactly once
        assertTrue(capture.contains("MAX_RUN_MS = 75_000L"))
        val probe = File(calibration, "SourceProbe.kt").readText()
        assertTrue(probe.contains("buf.fill(0)")); assertTrue(probe.contains("it.release()"))
        // Block carries numbers only.
        assertEquals(setOf("step", "rmsR", "rmsN", "peakR", "silencedR", "silencedN"),
            Block::class.java.declaredFields.map { it.name }.filter { !it.startsWith("$") }.toSet())
    }

    @Test fun shareTextIsNumbersAndLabelsOnly() {
        val blocks = (1..3).flatMap { step -> (0 until 200).map { i ->
            Block(step, if (i % 4 == 0) 40.0 else 3000.0, if (step == 2) 60.0 else 1500.0, 6000, i == 7, false) } }
        val probes = listOf(
            ProbeResult(3, "VOICE_DOWNLINK", "UnsupportedOperationException", false, null, false, false, 0),
            ProbeResult(2, "VOICE_UPLINK", null, true, "Bad Name!\n=x:y", false, false, 0),
            ProbeResult(4, "VOICE_CALL", null, true, null, true, true, 1234))
        val text = Report.shareText(Scoring.score(blocks), probes, speakerOn = false)
        val line = Regex("""^[a-z0-9_]+=([0-9.\-]+|[A-Za-z0-9_.\-]+)$""")
        text.lines().forEach { assertTrue(it, line.matches(it)) }
        assertFalse(text.contains("http")); assertFalse(text.contains(":")); assertFalse(text.contains(" "))
        assertTrue(text.lines().all { it.substringAfter('=').length <= 64 })
        val values = text.lines().map { it.substringAfter('=') }.filter { it.any(Char::isLetter) }
        val labels = setOf("livecalltx_calibration_v1", "NA", "OK", "UnsupportedOperationException", "BadNamexy") +
            Verdict.values().map { it.name } + ProbeOutcome.values().map { it.name }
        values.forEach { assertTrue(it, it in labels) }
    }

    @Test fun neverRequestsTheDefaultDialerRole() {
        val forbidden = listOf("ROLE_DIALER", "InCallService", "createRequestRoleIntent", "android.intent.action.DIAL",
            "RoleManager", "ACTION_DIAL", "BIND_INCALL_SERVICE")
        val files = main.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java", "xml", "js", "html") }.toList()
        assertTrue(files.any { it.name == "AndroidManifest.xml" })
        files.forEach { f -> val s = f.readText(); forbidden.forEach { assertFalse("${f.name} contains $it", s.contains(it)) } }
    }

    @Test fun gatesAndRegistration() {
        assertTrue(ReleaseGate.LOCAL_CALIBRATION_ENABLED)
        assertTrue(ReleaseGate.REAL_AUDIO_NETWORK_ENABLED); assertFalse(ReleaseGate.ENROLLMENT_ENABLED) // v0.3.1 approved gate
        val manifest = File(main, "AndroidManifest.xml").readText()
        assertTrue(manifest.contains("""<activity android:name=".calibration.CalibrationActivity" android:exported="false" />"""))
        val perms = Regex("""uses-permission android:name="([^"]+)"""").findAll(manifest).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("android.permission.RECORD_AUDIO", "android.permission.INTERNET", "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_MICROPHONE", "android.permission.READ_PHONE_STATE",
            "android.permission.MODIFY_AUDIO_SETTINGS", "android.permission.POST_NOTIFICATIONS",
            // v0.1.7 read-only Genie Link (exactly these three, nothing else):
            "android.permission.ACCESS_NETWORK_STATE", "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
            "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
            // v0.4.0 CallContext (the shield's caller card): the other side's number + whether it is a saved contact.
            "android.permission.READ_CALL_LOG", "android.permission.READ_CONTACTS"), perms)
        // 12 declared here; the merged APK has 13 (+ moe.shizuku.manager.permission.API_V23 from the Shizuku AAR), pinned in apk.yml.
        assertEquals(12, perms.size)
        val settings = File(main, "java/com/fire17/livecalltx/ui/SettingsActivity.kt").readText()
        assertTrue(settings.contains("text = \"כלי בדיקה\"")); assertTrue(settings.contains("if (tools.toolsEnabled()) startActivity"))
        val activity = File(calibration, "CalibrationActivity.kt").readText()
        assertTrue(activity.contains("!ReleaseGate.LOCAL_CALIBRATION_ENABLED || !store.toolsEnabled()"))
        assertTrue(activity.contains("FLAG_SECURE")); assertTrue(activity.contains("Intent.ACTION_SEND"))
        assertTrue(File(calibration, "CalibrationStore.kt").readText().contains("getBoolean(TOOLS, false)")) // default off
    }

    @Test fun onScreenScriptIsTheApprovedText() {
        assertEquals("בדיקה של 2 דקות: האפליקציה לומדת להבדיל בין הקול שלך לקול של הצד השני. שום שמע לא נשמר ולא נשלח.", CalibrationActivity.SCRIPT_INTRO)
        assertEquals("התקשר למישהו שיודע שזו בדיקה, והפעל רמקול.", CalibrationActivity.SCRIPT_CALL)
        assertEquals("כשהשיחה מחוברת, לחץ 'התחל בדיקה'.", CalibrationActivity.SCRIPT_START)
        assertEquals("רק אתה מדבר. הצד השני שותק.", CalibrationActivity.STEP_1)
        assertEquals("רק הצד השני מדבר. אתה שותק.", CalibrationActivity.STEP_2)
        assertEquals("שניכם מדברים יחד.", CalibrationActivity.STEP_3)
        assertEquals("הבדיקה הסתיימה. לא נשמר ולא נשלח שמע.", CalibrationActivity.RESULT_DONE)
        assertEquals(listOf("הפרדה טובה", "הפרדה חלשה", "אין הפרדה", "נחסם", "נפתח אבל שקט", "נפתח עם שמע"),
            listOf(Report.VERDICT_GOOD, Report.VERDICT_WEAK, Report.VERDICT_NONE, Report.PROBE_BLOCKED, Report.PROBE_SILENT, Report.PROBE_AUDIO))
    }

    @Test fun versionIs015() {
        val gradle = File(project, "build.gradle.kts").readText()
        // v0.4.0-b12 (b1 = vc100, b2 = vc101, b3 = vc102, b4 = vc103, b5 = vc104, b6 = vc105, b7 = vc106, b8 = vc107, b9 = vc108, b10 = vc109, b11 = vc110): מגן שיחות, a separate app (own applicationId) so it installs beside LiveCallTX.
        assertTrue(gradle.contains("versionCode = 111; versionName = \"0.4.0-b12\""))
        assertTrue(gradle.contains("applicationId = \"com.fire17.livecalltx.shield\""))
    }
}
