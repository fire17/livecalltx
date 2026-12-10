package com.fire17.livecalltx.envelope

import com.fire17.livecalltx.diag.DiagStore
import com.fire17.livecalltx.keyoffer.KeyOffer
import com.fire17.livecalltx.link.LinkStatus
import com.fire17.livecalltx.secure.KeyStorePort
import com.fire17.livecalltx.secure.Secret
import com.fire17.livecalltx.secure.SenderPin
import com.fire17.livecalltx.secure.envelope.Bytes
import com.fire17.livecalltx.secure.envelope.Unwrapper
import com.fire17.livecalltx.secure.envelope.Wire
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.KeyPair
import java.util.Base64
import javax.crypto.Cipher

/**
 * v0.3.1 sealed key_offer (envelope v1). Synthetic keys and fixtures ONLY (SyntheticSealer, ported from :cryptoprobe);
 * the production pin slot stays empty here. The phone verifies signature + bindings BEFORE asking, stores through the
 * ManualKey path on לקבל, and never echoes the key, its length or its host.
 */
class KeyOfferTest {
    private val host = "apiplan.synthetic.test"
    private val hostHash = KeyOffer.sha256Hex(host)
    private val origin = "https://$host"
    private val device: KeyPair = Synthetic.rsaDevice()
    private val sealer = SyntheticSealer(Synthetic.ecSender(), device.public.encoded)
    private val pinB64 = Base64.getEncoder().encodeToString(sealer.senderSpki)
    private val pinSha = Bytes.sha256Hex(sealer.senderSpki)

    private class Store : KeyStorePort() {
        var saved: Secret? = null; var clears = 0
        override fun key() = saved
        override fun saveKey(key: Secret) { saved = key }
        override fun clearKey() { clears++; saved = null }
    }

    private inner class Rig(var open: Boolean = true, pinB64: String = this@KeyOfferTest.pinB64, pinSha: String = this@KeyOfferTest.pinSha, hostSha: String = this@KeyOfferTest.hostHash) {
        var t = 1_000L
        var answer: ((Boolean) -> Unit)? = null
        val store = Store(); var configHost: String? = null
        val log = ArrayList<JSONObject>(); var asks = 0
        val unwraps = intArrayOf(0)
        val offer = KeyOffer(
            appOpen = { open }, now = { t }, ask = { a -> asks++; answer = a }, store = store,
            currentHost = { configHost ?: "" }, saveHostConfig = { configHost = it }, log = { log += it },
            deviceSpki = { device.public.encoded },
            unwrapper = Unwrapper { w -> unwraps[0]++; Cipher.getInstance("RSA/ECB/OAEPPadding").run { init(Cipher.DECRYPT_MODE, device.private, Wire.oaepSpec()); doFinal(w) } },
            senderSpkiB64 = pinB64, senderSpkiSha256 = pinSha, appId = Synthetic.APP_ID, hostSha256 = hostSha)
        fun requestId(): String = offer.deviceKey().getString("request_id")
        fun envelope(block: SealOpts.() -> Unit = {}): Sealed = sealer.seal(SealOpts(requestId = requestId(), origin = origin).apply(block))
        fun send(s: Sealed) = offer.offer(JSONObject().put("cmd", "key_offer").put("envelope", JSONObject(String(s.envelope, Charsets.UTF_8))))
    }

    private fun assertRejected(r: JSONObject, cls: String) { assertEquals("envelope_rejected", r.getString("error")); assertEquals(cls, r.getString("class")) }

    @Test fun productionPinSlotIsEmptyAndRefusesEverything() {
        assertEquals("", SenderPin.SENDER_SPKI_B64); assertEquals("", SenderPin.SENDER_SPKI_SHA256)
        val rig = Rig(pinB64 = SenderPin.SENDER_SPKI_B64, pinSha = SenderPin.SENDER_SPKI_SHA256)
        assertRejected(rig.send(rig.envelope()), "PIN_MISSING")
        assertEquals(0, rig.asks); assertEquals(0, rig.unwraps[0]); assertNull(rig.store.saved)
        // The synthetic interop fixture sender (notes/interop/sender-public.json, sha c28d1ce7…) is never the production pin.
        val src = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx/secure/SenderPin.kt").readText()
        assertFalse(src.contains("c28d1ce7")); assertFalse(src.contains("MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEOEoi"))
    }

    @Test fun refusedWhenAppNotVisible() {
        val rig = Rig(open = false)
        val r = rig.send(rig.envelope())
        assertEquals("app_not_open", r.getString("error")); assertEquals(0, rig.asks)
    }

    @Test fun deviceKeyIsPublicAndAllowedInBackground() {
        val rig = Rig(open = false)
        val r = rig.offer.deviceKey()
        assertEquals(setOf("device_spki_b64", "device_spki_sha256", "request_id"), r.keys().asSequence().toSet())
        assertEquals(Bytes.sha256Hex(device.public.encoded), r.getString("device_spki_sha256"))
        assertTrue(Wire.REQUEST_ID_RE.matches(r.getString("request_id")))
    }

    @Test fun pendingThenAcceptedStoresViaManualPathWithReceipt() {
        val rig = Rig(); val s = rig.envelope()
        val r = rig.send(s)
        assertEquals(true, r.getBoolean("ok")); assertEquals("pending", r.getString("status"))
        assertEquals(1, rig.asks); assertEquals(0, rig.unwraps[0]) // verified, nothing decrypted before the person agrees
        assertEquals("pending", rig.offer.status().getString("status"))
        rig.answer!!(true)
        val st = rig.offer.status()
        assertEquals("accepted", st.getString("status")); assertEquals(s.expectedReceiptHex, st.getString("receipt"))
        assertEquals(Synthetic.FAKE_KEY, rig.store.saved!!.useValue { it }); assertEquals(host, rig.configHost)
        assertFalse(rig.offer.holdsEnvelope())
        assertEquals(listOf("accepted"), rig.log.map { it.getString("key_offer") })
        assertEquals(setOf("ts", "key_offer"), rig.log[0].keys().asSequence().toSet())
        // One envelope per request: replaying the same envelope is refused.
        assertRejected(rig.send(s), "NO_PENDING_REQUEST")
    }

    @Test fun declinedAndExpiredStoreNothingAndWipe() {
        val d = Rig(); d.send(d.envelope()); d.answer!!(false)
        assertEquals("declined", d.offer.status().getString("status")); assertNull(d.store.saved); assertFalse(d.offer.holdsEnvelope())
        assertEquals(0, d.unwraps[0])
        val e = Rig(); e.send(e.envelope()); e.t += 120_001
        assertEquals("expired", e.offer.status().getString("status")); assertFalse(e.offer.holdsEnvelope())
        e.answer!!(true) // a late tap does nothing
        assertNull(e.store.saved); assertEquals(0, e.unwraps[0])
        assertEquals(listOf("expired"), e.log.map { it.getString("key_offer") })
    }

    @Test fun rejectionsBeforeAnyDialog() {
        val other = Synthetic.ecSender()
        val cases: List<Pair<String, (Rig) -> Sealed>> = listOf(
            Pair("SIGNATURE") { r: Rig -> r.envelope { signWith = other.private } },
            Pair("BINDING_DEVICE") { r: Rig -> r.envelope { deviceFp = Bytes.sha256Hex(Synthetic.otherDevice.public.encoded) } },
            Pair("BINDING_SENDER") { r: Rig -> r.envelope { senderFp = Bytes.sha256Hex(other.public.encoded) } },
            Pair("BINDING_APP_ID") { r: Rig -> r.envelope { appId = "com.other.app" } },
            Pair("BINDING_REQUEST_ID") { r: Rig -> r.requestId(); sealer.seal(SealOpts(requestId = Synthetic.requestId(), origin = origin)) },
        )
        cases.forEach { (cls, make) ->
            val rig = Rig(); val r = rig.send(make(rig))
            assertRejected(r, cls); assertEquals(cls, 0, rig.asks); assertEquals(cls, 0, rig.unwraps[0]); assertNull(rig.store.saved)
        }
    }

    @Test fun refusedForAWrongHost() {
        // The origin is authenticated by the signature, but it must also be the PINNED APIPlan host.
        val rig = Rig(hostSha = KeyOffer.sha256Hex("the-real-apiplan.example"))
        assertRejected(rig.send(rig.envelope()), "BINDING_ORIGIN")
        assertEquals(0, rig.asks)
        val rig2 = Rig(); assertRejected(rig2.send(rig2.envelope { this.origin = "https://evil.example" }), "BINDING_ORIGIN")
    }

    @Test fun keyAndHostNeverAppearInRepliesLogsOrDiag() {
        val rig = Rig(); DiagStore.reset()
        val replies = ArrayList<JSONObject>()
        replies += rig.offer.deviceKey()
        val s = rig.envelope(); replies += rig.send(s); replies += rig.offer.status()
        rig.answer!!(true); replies += rig.offer.status()
        replies += rig.send(s)
        replies += Rig(open = false).let { it.send(it.envelope()) }
        val all = replies.joinToString("\n") + rig.log.joinToString("\n") + LinkStatus.recent(DiagStore.snapshot()).toString()
        listOf(Synthetic.FAKE_KEY, Synthetic.FAKE_SUFFIX, host, "apk_").forEach { assertFalse("leak: $it", all.contains(it)) }
        replies.forEach { r -> assertFalse(r.toString(), r.has("key") || r.has("host") || r.has("length")) }
        assertFalse(rig.offer.toString().contains(Synthetic.FAKE_KEY))
    }

    // ---------------- v0.3.2 PREP: plain key path (branch v032-plainkey, pending MIND OK) ----------------

    private val plainKey = Synthetic.FAKE_KEY
    private fun plain(host: String = this.host, key: String = plainKey) =
        JSONObject().put("cmd", "key_offer").put("plain", JSONObject().put("host", host).put("key", key))

    @Test fun plainRefusedWhenAppNotVisible() {
        val rig = Rig(open = false)
        assertEquals("app_not_open", rig.offer.offer(plain()).getString("error"))
        assertEquals(0, rig.asks); assertNull(rig.store.saved); assertFalse(rig.offer.holdsPlain())
    }

    @Test fun plainRefusedForAWrongHost() {
        listOf("evil.example", "https://evil.example/", "", "apiplan.synthetic.test.evil.example").forEach { h ->
            val rig = Rig()
            assertEquals(h, "host_not_allowed", rig.offer.offer(plain(host = h)).getString("error"))
            assertEquals(0, rig.asks); assertFalse(rig.offer.holdsPlain())
        }
        // The pinned host given as a pasted https URL is the same host.
        val ok = Rig(); assertEquals("pending", ok.offer.offer(plain(host = "https://$host/")).getString("status"))
        val bad = Rig(); assertEquals("bad_offer", bad.offer.offer(plain(key = "line1\nline2")).getString("error"))
        val blank = Rig(); assertEquals("bad_offer", blank.offer.offer(plain(key = "  ")).getString("error"))
    }

    @Test fun plainAcceptedStoresViaManualPath() {
        val rig = Rig()
        val r = rig.offer.offer(plain())
        assertTrue(r.getBoolean("ok")); assertEquals("pending", r.getString("status")); assertEquals(1, rig.asks)
        assertNull(rig.store.saved) // nothing stored before the tap
        rig.answer!!(true)
        assertEquals("accepted", rig.offer.status().getString("status"))
        assertEquals(plainKey, rig.store.saved!!.useValue { it }); assertEquals(host, rig.configHost)
        assertFalse(rig.offer.holdsPlain())
        assertEquals(listOf("accepted"), rig.log.map { it.getString("key_offer") })
        assertEquals(setOf("ts", "key_offer"), rig.log[0].keys().asSequence().toSet())
    }

    @Test fun plainDeclinedAndExpiredWipe() {
        val d = Rig(); d.offer.offer(plain()); d.answer!!(false)
        assertEquals("declined", d.offer.status().getString("status")); assertNull(d.store.saved); assertFalse(d.offer.holdsPlain())
        val e = Rig(); e.offer.offer(plain()); e.t += 120_001
        assertEquals("expired", e.offer.status().getString("status")); assertFalse(e.offer.holdsPlain())
        e.answer!!(true) // a late tap does nothing
        assertNull(e.store.saved)
        assertEquals(listOf("declined"), d.log.map { it.getString("key_offer") })
        assertEquals(listOf("expired"), e.log.map { it.getString("key_offer") })
    }

    @Test fun plainKeyNeverAppearsInRepliesLogsOrDiag() {
        DiagStore.reset()
        val replies = ArrayList<JSONObject>()
        val rig = Rig()
        replies += rig.offer.offer(plain()); replies += rig.offer.status(); rig.answer!!(true); replies += rig.offer.status()
        replies += Rig(open = false).offer.offer(plain())
        replies += Rig().offer.offer(plain(host = "evil.example"))
        replies += Rig().offer.offer(plain(key = "bad\nkey"))
        val all = replies.joinToString("\n") + rig.log.joinToString("\n") + LinkStatus.recent(DiagStore.snapshot()).toString()
        listOf(plainKey, Synthetic.FAKE_SUFFIX, host, "apk_", plainKey.length.toString() + ",").forEach { assertFalse("leak: $it", all.contains(it)) }
        replies.forEach { r -> assertFalse(r.toString(), r.has("key") || r.has("host") || r.has("length")) }
    }

    @Test fun keyOfferSourceRefusesRawKeysAndLogsNothing() {
        val main = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx")
        val ko = File(main, "keyoffer/KeyOffer.kt").readText()
        // MIND e45facba approved the plain key path: raw key/host fields are read ONLY inside offerPlain, nowhere else.
        val plainFn = ko.substringAfter("private fun offerPlain(").substringBefore("@Synchronized private fun answerPlain(")
        assertTrue(plainFn.contains("optString(\"key\")")); assertTrue(plainFn.contains("optString(\"host\")"))
        val outside = ko.replace(plainFn, "")
        assertFalse(outside.contains("optString(\"key\")")); assertFalse(outside.contains("optString(\"host\")"))
        (File(main, "keyoffer").listFiles().orEmpty().filter { it.name != "KeyOffer.kt" } + File(main, "link").listFiles().orEmpty().toList())
            .filter { it.extension == "kt" }.forEach { f ->
                val t = f.readText()
                assertFalse("${f.name} reads a raw key", t.contains("optString(\"key\")"))
                assertFalse("${f.name} reads a raw host from a command", Regex("""cmd\.optString\("host"\)""").containsMatchIn(t))
            }
        assertTrue(ko.contains("cmd.optJSONObject(\"envelope\")"))
        assertTrue(ko.contains("if (dryReason != Reject.UNWRAP) return rejected("))
        assertTrue(ko.contains("ManualKey.prepare(currentHost(), host, text).save(store)"))
        listOf("Log.", "println", "ClipboardManager", "sendBroadcast", "DiagStore").forEach { w ->
            listOf("keyoffer/KeyOffer.kt", "keyoffer/KeyOfferHost.kt").forEach { f -> assertFalse("$f has $w", File(main, f).readText().contains(w)) }
        }
        val host = File(main, "keyoffer/KeyOfferHost.kt").readText()
        assertTrue(host.contains("setTitle(\"לקבל מפתח מהג'יני?\")"))
        assertTrue(host.contains("senderSpkiB64 = com.fire17.livecalltx.secure.SenderPin.SENDER_SPKI_B64"))
        val link = File(main, "link/Link.kt").readText()
        assertTrue(link.contains("\"key_offer\" -> com.fire17.livecalltx.keyoffer.KeyOfferHost.get(ctx).offer(cmd)"))
        // The plain-HTTP enrollment client is gone; enrollment stays off.
        val enroll = File(main, "secure/Enrollment.kt").readText()
        assertFalse(enroll.contains("class EnrollmentClient")); assertFalse(enroll.contains("HttpsURLConnection")); assertFalse(enroll.contains("openConnection"))
        main.walkTopDown().filter { it.extension == "kt" }.forEach { assertFalse(it.name, it.readText().contains("EnrollmentClient(")) }
        assertFalse(com.fire17.livecalltx.ReleaseGate.ENROLLMENT_ENABLED)
    }

}
