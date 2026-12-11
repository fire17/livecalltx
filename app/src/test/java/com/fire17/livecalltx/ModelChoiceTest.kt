package com.fire17.livecalltx

import android.content.SharedPreferences
import com.fire17.livecalltx.call.CallScreenState
import com.fire17.livecalltx.call.CallSessionCore
import com.fire17.livecalltx.call.ModelChoice
import com.fire17.livecalltx.diag.DiagStore
import com.fire17.livecalltx.stt.LiveTranscription
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * v0.3.6 (owner's order, voices ACD24339 + AC812DF3; MIND e6bf66db lifted the v0.3.5 rule): the toggle REMEMBERS the
 * pick across calls and restarts. A LIVE pick starts every call in Live. The disclosure shows once, on the first Live pick.
 * (Replaces the v0.3.5 "never persisted / every call starts Realtime" tests, by the owner's order.)
 */
class ModelChoiceTest {
    @After fun clean() { CallScreenState.clear(); DiagStore.reset() }

    /** A minimal in-memory SharedPreferences. */
    private class Prefs(val map: MutableMap<String, Any?> = HashMap()) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(k: String?, d: String?): String? = map[k] as String? ?: d
        override fun getStringSet(k: String?, d: MutableSet<String>?): MutableSet<String>? = d
        override fun getInt(k: String?, d: Int) = d
        override fun getLong(k: String?, d: Long) = d
        override fun getFloat(k: String?, d: Float) = d
        override fun getBoolean(k: String?, d: Boolean) = map[k] as Boolean? ?: d
        override fun contains(k: String?) = map.containsKey(k)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = Ed(map)
    }
    private class Ed(val map: MutableMap<String, Any?>) : SharedPreferences.Editor {
        override fun putString(k: String?, v: String?): SharedPreferences.Editor { map[k!!] = v; return this }
        override fun putStringSet(k: String?, v: MutableSet<String>?): SharedPreferences.Editor = this
        override fun putInt(k: String?, v: Int): SharedPreferences.Editor = this
        override fun putLong(k: String?, v: Long): SharedPreferences.Editor = this
        override fun putFloat(k: String?, v: Float): SharedPreferences.Editor = this
        override fun putBoolean(k: String?, v: Boolean): SharedPreferences.Editor { map[k!!] = v; return this }
        override fun remove(k: String?): SharedPreferences.Editor { map.remove(k); return this }
        override fun clear(): SharedPreferences.Editor { map.clear(); return this }
        override fun commit(): Boolean = true
        override fun apply() = Unit
    }

    private fun core(p: SharedPreferences) = CallSessionCore({ ModelChoice.get(p) == ModelChoice.LIVE }) {
        LiveTranscription(gate = { true }) { _, _, _ -> null }
    }

    @Test fun threeEngines_oldRealtimePickMigratesTo4oTranscribe_andStaysRemembered() {
        assertEquals(listOf("4o Transcribe", "Realtime 2.1", "4o Transcribe זורם", "Live 1.1"), ModelChoice.values().map { it.label })   // v0.3.13: 4 engines
        val old = Prefs(mutableMapOf("choice" to "REALTIME"))                       // a v0.3.11 phone
        assertEquals(ModelChoice.TRANSCRIBE_4O, ModelChoice.get(old))
        assertEquals("TRANSCRIBE_4O", old.map["choice"])                             // migrated in place
        val p = Prefs(); ModelChoice.set(p, ModelChoice.REALTIME21)
        assertEquals(ModelChoice.REALTIME21, ModelChoice.get(Prefs(p.map)))
        assertEquals(ModelChoice.LIVE, ModelChoice.get(Prefs(mutableMapOf("choice" to "LIVE"))))
    }

    @Test fun defaultIsRealtimeAndThePickIsRemembered() {
        val p = Prefs()
        assertEquals(ModelChoice.TRANSCRIBE_4O, ModelChoice.get(p))
        assertTrue(ModelChoice.set(p, ModelChoice.LIVE))
        assertEquals(ModelChoice.LIVE, ModelChoice.get(Prefs(p.map)))            // survives a restart (same stored prefs)
        assertTrue(ModelChoice.set(p, ModelChoice.TRANSCRIBE_4O))
        assertEquals(ModelChoice.TRANSCRIBE_4O, ModelChoice.get(p))
        assertEquals(ModelChoice.TRANSCRIBE_4O, ModelChoice.get(Prefs(mutableMapOf("choice" to "garbage"))))
    }

    @Test fun aLivePickStartsEveryCallInLive() {
        val p = Prefs(); ModelChoice.set(p, ModelChoice.LIVE)
        val c = core(p)
        repeat(3) {
            c.callStarted(CallScreenState.Kind.CELLULAR)
            assertTrue("call ${it + 1} starts in Live", c.transcription!!.wantLive)
            c.callEnded()
            assertEquals("the end of a call keeps the pick", ModelChoice.LIVE, ModelChoice.get(p))
        }
        ModelChoice.set(p, ModelChoice.TRANSCRIBE_4O)
        c.callStarted(CallScreenState.Kind.CELLULAR); assertFalse(c.transcription!!.wantLive); c.callEnded()
    }

    @Test fun theToggleMidCallSwitchesThisCall() {
        val p = Prefs(); val c = core(p)
        c.callStarted(CallScreenState.Kind.VOIP)
        assertFalse(c.transcription!!.wantLive)
        ModelChoice.set(p, ModelChoice.LIVE); c.engineChanged()
        assertTrue(c.transcription!!.wantLive)
        ModelChoice.set(p, ModelChoice.TRANSCRIBE_4O); c.engineChanged()
        assertFalse(c.transcription!!.wantLive)
        c.callEnded()
    }

    @Test fun disclosureShowsOnceOnTheFirstLivePick() {
        val p = Prefs()
        assertTrue(ModelChoice.needsDisclosure(p))
        ModelChoice.disclosed(p)
        assertFalse(ModelChoice.needsDisclosure(p))
        assertFalse(ModelChoice.needsDisclosure(Prefs(p.map)))
        assertEquals("ב-Live הקול של השיחה עובר ישר ל-OpenAI ועלול להישמר שם.", ModelChoice.DISCLOSURE)
        val main = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx")
        // v0.4.0: the engine picker moved off the call screen into Settings → תמלול (call/EnginePicker.kt).
        val view = File(main, "call/EnginePicker.kt").readText()
        assertFalse(File(main, "call/CallScreenView.kt").readText().contains("ModelChoice"))
        assertTrue(view.contains("if (c == ModelChoice.LIVE && ModelChoice.needsDisclosure(a))"))
        assertTrue(view.contains("ModelChoice.DISCLOSURE"))
        val svc = File(main, "call/CallWatchService.kt").readText()
        // v0.3.7/v0.3.9: the service also passes each side's Live route label; the pick itself is still ModelChoice.get(this).
        // v0.3.12 label move: Live-style engines are Live 1.1 AND Realtime 2.1; the pick is still ModelChoice.get(this).
        assertTrue(svc.contains("CallSessionCore({ ModelChoice.get(this).let { it == ModelChoice.LIVE || it == ModelChoice.REALTIME21 || it == ModelChoice.TRANSCRIBE_4O_STREAM } }, { side -> LiveRoute.get(this, side).label },"))
        assertFalse(svc.contains("ModelChoice.migrate"))
    }
}
