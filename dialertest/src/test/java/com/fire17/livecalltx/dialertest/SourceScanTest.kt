package com.fire17.livecalltx.dialertest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Source scans: no network, no logging, no files, never displays a phone number, safe dialer wiring. */
class SourceScanTest {
    private val project = File(System.getProperty("dialertest.project") ?: "dialertest")
    private val main = File(project, "src/main")
    private val code = main.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList()
    private val manifest = File(main, "AndroidManifest.xml").readText()
    private fun src(name: String) = code.first { it.name == name }.readText()

    @Test fun scansRealFiles() {
        assertTrue(code.size >= 9)
        assertTrue(code.any { it.name == "InCallActivity.kt" })
    }

    @Test fun noNetworkLoggingOrFiles() {
        val forbidden = listOf("java.net", "Socket", "URL", "Http", "Log.", "FileOutputStream", "FileWriter",
            "openFileOutput", "SharedPreferences", "getExternal", "MediaRecorder", "printStackTrace", "println")
        code.forEach { f -> val s = f.readText(); forbidden.forEach { assertFalse("${f.name} contains $it", s.contains(it)) } }
        assertFalse(manifest.contains("INTERNET"))
        assertTrue(File(project, "build.gradle.kts").readText().lines()
            .filter { it.trim().startsWith("implementation") }.isEmpty())   // no runtime libraries at all
    }

    @Test fun neverReadsOrShowsTheCallersNumberOrContacts() {
        val forbidden = listOf(Regex("""\bhandle\b"""), Regex("getHandle"), Regex("ContactsContract"), Regex("callerDisplayName"),
            Regex("CallerDisplayName"), Regex("gatewayInfo"), Regex("contactDisplayName"), Regex("READ_CONTACTS"), Regex("READ_CALL_LOG"))
        (code.map { it.name to it.readText() } + ("AndroidManifest.xml" to manifest)).forEach { (n, s) ->
            forbidden.forEach { assertFalse("$n matches ${it.pattern}", it.containsMatchIn(s)) }
        }
        assertTrue(src("InCallActivity.kt").contains("""Ui.text(this, col, "שיחה", 28f, bold = true)"""))
        assertFalse(src("InCallActivity.kt").contains("title.text ="))   // the caller label is never replaced
    }

    @Test fun placesCallsOnlyThroughTelecom() {
        code.forEach { f -> val s = f.readText()
            assertFalse("${f.name} uses ACTION_CALL", s.contains("ACTION_CALL"))
            assertFalse("${f.name} filters emergency numbers", s.contains("isEmergencyNumber"))
        }
        assertTrue(src("DialActivity.kt").contains("tm.placeCall(Uri.fromParts(\"tel\""))
    }

    @Test fun manifestDialerWiring() {
        assertTrue(manifest.contains("android:permission=\"android.permission.BIND_INCALL_SERVICE\""))
        assertTrue(manifest.contains("<meta-data android:name=\"android.telecom.IN_CALL_SERVICE_UI\" android:value=\"true\" />"))
        assertFalse(manifest.contains("IN_CALL_SERVICE_RINGING"))   // the system keeps ringing
        assertTrue(Regex("""DialerInCallService"\s+android:permission="[^"]+"\s+android:exported="true"""").containsMatchIn(manifest))
        assertTrue(manifest.contains("<action android:name=\"android.intent.action.DIAL\" />"))
        assertTrue(manifest.contains("android:canRetrieveWindowContent").not())
        val a11y = File(main, "res/xml/accessibility_config.xml").readText()
        assertTrue(a11y.contains("android:canRetrieveWindowContent=\"false\""))
        assertFalse(a11y.contains("accessibilityEventTypes"))
        val perms = Regex("""uses-permission android:name="([^"]+)"""").findAll(manifest).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("android.permission.RECORD_AUDIO", "android.permission.CALL_PHONE",
            "android.permission.POST_NOTIFICATIONS", "android.permission.USE_FULL_SCREEN_INTENT"), perms)
    }

    @Test fun handBackAndMuteRestore() {
        val mainUi = src("MainActivity.kt")
        assertTrue(mainUi.contains("\"החזר לחייגן של סמסונג\""))
        assertTrue(mainUi.contains("Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS"))
        assertTrue(mainUi.contains("RoleManager.ROLE_DIALER"))
        val m = src("Measurement.kt")
        assertTrue(m.contains("CallState.applyMute(true)")); assertTrue(m.contains("CallState.applyMute(wasMuted)"))
        assertTrue(m.contains("buf.fill(0)"))
        assertTrue(src("InCallActivity.kt").contains("measure.isEnabled = s == Call.STATE_ACTIVE"))
    }

    @Test fun shareIsPlainText() {
        val r = src("ResultActivity.kt")
        assertTrue(r.contains("Intent.ACTION_SEND")); assertTrue(r.contains("setType(\"text/plain\")"))
        assertTrue(r.contains("Measurement.shareText"))
        assertFalse(r.contains("EXTRA_STREAM"))
    }
}
