package com.fire17.livecalltx

import android.content.SharedPreferences
import com.fire17.livecalltx.call.CallScreenState
import com.fire17.livecalltx.call.CallSessionCore
import com.fire17.livecalltx.call.ModelChoice
import com.fire17.livecalltx.diag.DiagStore
import com.fire17.livecalltx.stt.LiveTranscription
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

/** v0.3.5 (MIND b4a82c36): Live is OFF by default every call; the choice is never persisted. */
class ModelChoiceTest {
    private var now = 1_000_000L

    @Before fun setUp() { ModelChoice.resetForTests(); ModelChoice.clock = { now } }
    @After fun clean() { ModelChoice.resetForTests(); CallScreenState.clear(); DiagStore.reset() }

    private fun core() = CallSessionCore({ ModelChoice.current() == ModelChoice.LIVE }) {
        LiveTranscription(gate = { true }) { _, _, _ -> null }
    }

    /** A minimal in-memory SharedPreferences holding what v0.3.4 saved. */
    private class Prefs(val map: MutableMap<String, Any?>) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(k: String?, d: String?): String? = map[k] as String? ?: d
        override fun getStringSet(k: String?, d: MutableSet<String>?): MutableSet<String>? = d
        override fun getInt(k: String?, d: Int) = d
        override fun getLong(k: String?, d: Long) = d
        override fun getFloat(k: String?, d: Float) = d
        override fun getBoolean(k: String?, d: Boolean) = d
        override fun contains(k: String?) = map.containsKey(k)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = Ed(map)
    }
    private class Ed(val map: MutableMap<String, Any?>) : SharedPreferences.Editor {
        var wipe = false
        override fun putString(k: String?, v: String?): SharedPreferences.Editor { map[k!!] = v; return this }
        override fun putStringSet(k: String?, v: MutableSet<String>?): SharedPreferences.Editor = this
        override fun putInt(k: String?, v: Int): SharedPreferences.Editor = this
        override fun putLong(k: String?, v: Long): SharedPreferences.Editor = this
        override fun putFloat(k: String?, v: Float): SharedPreferences.Editor = this
        override fun putBoolean(k: String?, v: Boolean): SharedPreferences.Editor = this
        override fun remove(k: String?): SharedPreferences.Editor { map.remove(k); return this }
        override fun clear(): SharedPreferences.Editor { wipe = true; return this }
        override fun commit(): Boolean { apply(); return true }
        override fun apply() { if (wipe) map.clear() }
    }

    @Test fun storedLiveIsMigratedAwayAndTheNextCallStartsRealtime() {
        val old = Prefs(mutableMapOf("choice" to "LIVE"))
        ModelChoice.migrate(old)
        assertTrue("the v0.3.4 LIVE pref is deleted", old.map.isEmpty())
        assertEquals(ModelChoice.REALTIME, ModelChoice.current())
        val c = core()
        c.callStarted(CallScreenState.Kind.CELLULAR)
        assertFalse(c.transcription!!.wantLive)
    }

    @Test fun liveTappedMidCallSwitchesOnlyThatCall() {
        val c = core()
        c.callStarted(CallScreenState.Kind.CELLULAR)
        assertFalse(c.transcription!!.wantLive)
        assertTrue(ModelChoice.pick(ModelChoice.LIVE)) // the tap
        c.engineChanged()                                // what ENGINE_CHANGED does during a call
        assertTrue(c.transcription!!.wantLive)
        c.callEnded()
        assertEquals("the end of the call resets the choice", ModelChoice.REALTIME, ModelChoice.current())
        now += 5_000
        c.callStarted(CallScreenState.Kind.CELLULAR)
        assertFalse("the following call starts Realtime again", c.transcription!!.wantLive)
    }

    @Test fun everyWayACallEndsResetsToRealtime() {
        val ends: List<(CallSessionCore) -> Unit> = listOf({ it.callEnded() }, { it.stopped() },
            { it.captureEnded("VOIP_CALL_ENDED") }, { it.captureEnded("BINDER_DIED") })
        ends.forEach { end ->
            val c = core()
            c.callStarted(CallScreenState.Kind.VOIP)
            ModelChoice.pick(ModelChoice.LIVE); c.engineChanged()
            assertTrue(c.transcription!!.wantLive)
            end(c)
            assertEquals(ModelChoice.REALTIME, ModelChoice.current())
        }
    }

    @Test fun onlyATapRightBeforeTheCallCountsForIt() {
        ModelChoice.pick(ModelChoice.LIVE)
        now += ModelChoice.PRE_CALL_WINDOW_MS + 1
        val stale = core(); stale.callStarted(CallScreenState.Kind.CELLULAR)
        assertFalse("an old Live tap does not carry into a call", stale.transcription!!.wantLive)
        stale.callEnded()

        ModelChoice.pick(ModelChoice.LIVE)
        now += 2_000
        val fresh = core(); fresh.callStarted(CallScreenState.Kind.CELLULAR)
        assertTrue("Live tapped in the call screen right before the call", fresh.transcription!!.wantLive)
    }

    @Test fun theChoiceIsNeverWrittenToDisk() {
        val main = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx")
        val src = File(main, "call/ModelChoice.kt").readText()
        listOf("putString", "putInt", "putBoolean", "getString").forEach { assertFalse(it, src.contains(it)) }
        val svc = File(main, "call/CallWatchService.kt").readText()
        assertTrue(svc.contains("CallSessionCore({ ModelChoice.current() == ModelChoice.LIVE })"))
        assertTrue(svc.contains("ModelChoice.migrate(this)"))
    }
}
