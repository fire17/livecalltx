package com.fire17.livecalltx

import com.fire17.livecalltx.secure.KeyStorePort
import com.fire17.livecalltx.secure.ManualKey
import com.fire17.livecalltx.secure.Secret
import org.junit.Assert.*
import org.junit.Test

class ManualKeyTest {
    private class Store : KeyStorePort() {
        var saved: Secret? = Secret.of("fixture-old-not-a-real-key")
        val actions = mutableListOf<String>()
        override fun key() = saved
        override fun clearKey() { actions.add("clear"); saved = null }
        override fun saveKey(key: Secret) { actions.add("key"); saved = key }
    }
    @Test fun validKeyIsBoundAfterValidatedHostBecomesActive() {
        val store = Store()
        val plan = ManualKey.prepare("old.invalid", "new.invalid", "fixture-new-not-a-real-key")
        plan.save(store) { store.actions.add("config"); assertNull(store.key()) }
        assertEquals("new.invalid", plan.host)
        assertEquals(listOf("clear", "config", "key"), store.actions)
        assertEquals("fixture-new-not-a-real-key", store.key()!!.useValue { it })
    }
    @Test fun blankInputPreservesKeyWhenHostUnchanged() {
        val store = Store(); val old = store.key()
        ManualKey.prepare("same.invalid", "same.invalid", "  ").save(store) { store.actions.add("config") }
        assertSame(old, store.key()); assertEquals(listOf("config"), store.actions)
    }
    @Test fun hostChangeWithoutReplacementClearsBeforeConfig() {
        val store = Store()
        ManualKey.prepare("old.invalid", "new.invalid", "").save(store) {
            assertNull(store.key()); store.actions.add("config")
        }
        assertNull(store.key()); assertEquals(listOf("clear", "config"), store.actions)
    }
    @Test fun emptyHostAndNewKeyRejectBeforeMutatingExistingBinding() {
        val store = Store(); val old = store.key(); var activeHost = "old.invalid"
        try {
            ManualKey.prepare(activeHost, " ", "fixture-new-not-a-real-key").save(store) { activeHost = "" }
            fail("must reject")
        } catch (_: IllegalArgumentException) { }
        assertEquals("old.invalid", activeHost); assertSame(old, store.key()); assertTrue(store.actions.isEmpty())
    }
    @Test fun invalidKeyRejectsBeforeHostOrKeyChanges() {
        val store = Store(); val old = store.key()
        try {
            ManualKey.prepare("old.invalid", "new.invalid", "fixture\ninvalid").save(store) { fail("no config write") }
            fail("must reject")
        } catch (e: IllegalArgumentException) { assertFalse(e.message.orEmpty().contains("fixture")) }
        assertSame(old, store.key()); assertTrue(store.actions.isEmpty())
    }
    @Test fun invalidTlsHostPreservesOldKey() {
        val store = Store(); val old = store.key()
        try {
            ManualKey.prepare("old.invalid", "http://new.invalid", "fixture-new-not-a-real-key").save(store) { fail("no config write") }
            fail("must reject")
        } catch (_: IllegalArgumentException) { }
        assertSame(old, store.key()); assertTrue(store.actions.isEmpty())
    }
    @Test fun invalidPortRejectsBeforeClearingStoredKey() {
        listOf("example.invalid:0", "example.invalid:65536").forEach { host ->
            val store = Store(); val old = store.key()
            try {
                ManualKey.prepare("old.invalid", host, "fixture-new-not-a-real-key").save(store) { fail("no config write") }
                fail("must reject")
            } catch (_: IllegalArgumentException) { }
            assertSame(old, store.key()); assertTrue(store.actions.isEmpty())
        }
    }
    @Test fun replacementOnSameHostIsExplicitAndRedacted() {
        val store = Store(); val value = "fixture-new-not-a-real-key"
        val plan = ManualKey.prepare("same.invalid", "same.invalid", value)
        assertFalse(plan.clearOldKey); assertFalse(plan.toString().contains(value))
        plan.save(store) { store.actions.add("config") }
        assertEquals(listOf("config", "key"), store.actions)
        assertFalse(store.key().toString().contains(value))
    }
    @Test fun configWriteFailureCannotAttachOldKeyToNewHost() {
        val store = Store()
        try {
            ManualKey.prepare("old.invalid", "new.invalid", "fixture-new-not-a-real-key").save(store) { throw IllegalStateException("fixture") }
            fail("must fail")
        } catch (_: IllegalStateException) { }
        assertNull(store.key()); assertEquals(listOf("clear"), store.actions)
    }
}
