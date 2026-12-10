// v0.3.1: PORTED from :cryptoprobe sharedTest (package renamed). Runs in :app's JVM unit tests.
// SYNTHETIC-ONLY contract cases, shared by the JVM (software RSA device key) and the device (AndroidKeyStore key).
// Every case is a named @Test; every outcome is reported as "PASS|FAIL <label>.<name> ..." through Report.
// Reports carry reason codes and public values only: never the fake key, the AES key or the challenge.
package com.fire17.livecalltx.envelope

import com.fire17.livecalltx.secure.envelope.*
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runners.MethodSorters
import java.io.ByteArrayInputStream
import java.security.spec.MGF1ParameterSpec

object Report {
    /** JVM: stdout. Device: replaced by an Instrumentation.sendStatus sink (see DeviceReport). */
    @Volatile var sink: (key: String, value: String) -> Unit = { k, v -> println("$k=$v") }
    fun assertion(label: String, name: String, pass: Boolean, detail: String) =
        sink("cryptoprobe.assert", "${if (pass) "PASS" else "FAIL"} $label.$name $detail")
}

@FixMethodOrder(MethodSorters.NAME_ASCENDING)
abstract class EnvelopeContract {
    protected abstract val label: String
    protected abstract val deviceSpki: ByteArray
    protected abstract fun deviceUnwrapper(): Unwrapper

    protected val sealer by lazy { SyntheticSealer(Synthetic.ecSender(), deviceSpki) }
    private val otherSender by lazy { Synthetic.ecSender() }

    protected inner class Run(val requestId: String = Synthetic.requestId()) {
        val pending = InMemoryPendingRequests(requestId)
        var stored: ByteArray? = null
        fun opts(block: SealOpts.() -> Unit = {}) = SealOpts(requestId = requestId).apply(block)
        fun seal(block: SealOpts.() -> Unit = {}) = sealer.seal(opts(block))
        fun verifier(exp: Expectations = expectations(), unwrapper: Unwrapper = deviceUnwrapper()) =
            EnvelopeVerifier(exp, unwrapper, pending) { _, secret -> stored = secret.copyOf() }
    }

    protected fun expectations(appId: String = Synthetic.APP_ID, origin: String = Synthetic.ORIGIN,
                               pin: ByteArray = sealer.senderSpki) = Expectations(appId, origin, deviceSpki, pin)

    /** Passes only if import fails closed with EXACTLY [expected]; any other exception or a success is a failure. */
    protected fun expectReject(name: String, expected: Reject, block: () -> Unit) {
        val observed: String = try { block(); "ACCEPTED" }
            catch (e: EnvelopeRejected) { e.reason.name }
            catch (e: Throwable) { "UNCONTROLLED_" + e.javaClass.simpleName }
        val pass = observed == expected.name
        Report.assertion(label, name, pass, "expected=${expected.name} observed=$observed")
        if (!pass) fail("$name: expected ${expected.name}, observed $observed")
    }

    protected fun check(name: String, detail: String = "", cond: () -> Boolean) {
        val pass = try { cond() } catch (e: Throwable) { false }
        Report.assertion(label, name, pass, detail)
        assertTrue(name, pass)
    }

    private fun fakeKeyBytes() = Synthetic.FAKE_KEY.toByteArray(Charsets.UTF_8)
    private fun containsBytes(hay: ByteArray, needle: ByteArray) =
        (0..hay.size - needle.size).any { i -> needle.indices.all { hay[i + it] == needle[it] } }

    // ---------- positive ----------

    @Test fun p01_roundtrip_oaep_sha256_mgf1sha1_aesgcm_ecdsa_receipt_matches() {
        val r = Run(); val s = r.seal()
        val out = r.verifier().importEnvelope(s.envelope)
        check("p01_roundtrip_oaep_sha256_mgf1sha1_aesgcm_ecdsa_receipt_matches", "receipt=${out.receiptHex}") {
            out.receiptHex == s.expectedReceiptHex && out.requestId == r.requestId && out.keyId == Synthetic.KEY_ID
        }
        check("p02_decrypted_secret_reached_sink_only") { r.stored!!.contentEquals(fakeKeyBytes()) }
        r.stored!!.fill(0)
        check("p03_result_and_receipt_carry_no_key") {
            !out.toString().contains(Synthetic.FAKE_KEY) && !out.receiptHex.contains(Synthetic.FAKE_KEY)
        }
        check("p04_envelope_bytes_carry_no_plaintext_key") { !containsBytes(s.envelope, fakeKeyBytes()) }
        check("p05_pending_request_cleared_after_import") { r.pending.pending() == null }
    }

    @Test fun p06_fresh_challenge_gives_different_receipts() {
        val a = Run().let { it.verifier().importEnvelope(it.seal().envelope).receiptHex }
        val b = Run().let { it.verifier().importEnvelope(it.seal().envelope).receiptHex }
        check("p06_fresh_challenge_gives_different_receipts") { a != b && a.length == 64 && b.length == 64 }
    }

    @Test fun p07_real_size_envelope_under_cap() {
        val s = Run().seal()
        check("p07_real_size_envelope_under_cap", "envelope_bytes=${s.envelope.size}") { s.envelope.size in 1200..Wire.MAX_ENVELOPE_BYTES }
    }

    // ---------- replay hygiene (NOT a security property: a copied envelope still decrypts on this device) ----------

    @Test fun n01_hygiene_reimport_after_success_refused() {
        val r = Run(); val s = r.seal(); val v = r.verifier()
        v.importEnvelope(s.envelope)
        expectReject("n01_hygiene_reimport_after_success_refused", Reject.NO_PENDING_REQUEST) { v.importEnvelope(s.envelope) }
    }

    @Test fun n02_no_pending_request_refused() {
        val r = Run(); val s = r.seal(); r.pending.clear(r.requestId)
        expectReject("n02_no_pending_request_refused", Reject.NO_PENDING_REQUEST) { r.verifier().importEnvelope(s.envelope) }
    }

    // ---------- sender authentication (pinned, never from the envelope) ----------

    @Test fun n03_signed_by_unpinned_sender() {
        val r = Run(); val s = r.seal { signWith = otherSender.private }
        expectReject("n03_signed_by_unpinned_sender", Reject.SIGNATURE) { r.verifier().importEnvelope(s.envelope) }
    }

    @Test fun n04_verifier_pinned_to_other_sender() {
        val r = Run(); val s = r.seal()
        expectReject("n04_verifier_pinned_to_other_sender", Reject.SIGNATURE) {
            r.verifier(expectations(pin = otherSender.public.encoded)).importEnvelope(s.envelope)
        }
    }

    @Test fun n05_signature_bitflip() {
        val r = Run(); val s = r.seal()
        val env = String(s.envelope, Charsets.UTF_8)
        val sig = SyntheticSealer.unb64(Regex("\"sig_b64\":\"([^\"]+)\"").find(env)!!.groupValues[1])
        sig[sig.size - 1] = (sig[sig.size - 1].toInt() xor 1).toByte()
        val bad = env.replace(Regex("\"sig_b64\":\"[^\"]+\""), "\"sig_b64\":\"${SyntheticSealer.b64(sig)}\"")
        expectReject("n05_signature_bitflip", Reject.SIGNATURE) { r.verifier().importEnvelope(bad.toByteArray()) }
    }

    @Test fun n06_reserialized_body_same_json_different_bytes() {
        val r = Run(); val s = r.seal()
        val body = String(s.body, Charsets.UTF_8)
        val reser = body.replace(",", ", ").replace(":", ": ")          // semantically identical JSON, different raw bytes
        assertNotEquals(body, reser)
        val env = String(s.envelope, Charsets.UTF_8)
            .replace(SyntheticSealer.b64(s.body), SyntheticSealer.b64(reser.toByteArray(Charsets.UTF_8)))
        expectReject("n06_reserialized_body_same_json_different_bytes", Reject.SIGNATURE) { r.verifier().importEnvelope(env.toByteArray()) }
    }

    @Test fun n07_unsigned_ciphertext_tamper() {
        val r = Run(); val s = r.seal()
        val bodyStr = String(s.body, Charsets.UTF_8)
        val ctB64 = Regex("\"ct_b64\":\"([^\"]+)\"").find(bodyStr)!!.groupValues[1]
        val ct = SyntheticSealer.unb64(ctB64); ct[0] = (ct[0].toInt() xor 1).toByte()
        val newBody = bodyStr.replace(ctB64, SyntheticSealer.b64(ct)).toByteArray()
        val env = String(s.envelope, Charsets.UTF_8).replace(SyntheticSealer.b64(s.body), SyntheticSealer.b64(newBody))
        expectReject("n07_unsigned_ciphertext_tamper", Reject.SIGNATURE) { r.verifier().importEnvelope(env.toByteArray()) }
    }

    @Test fun n08_sender_fp_in_aad_not_the_pin() {
        val r = Run(); val s = r.seal { senderFp = SyntheticSealer.sha256Hex(otherSender.public.encoded) }
        expectReject("n08_sender_fp_in_aad_not_the_pin", Reject.BINDING_SENDER) { r.verifier().importEnvelope(s.envelope) }
    }

    // ---------- AEAD (correctly re-signed tampering must still fail at GCM) ----------

    @Test fun n09_resigned_ciphertext_tamper() {
        val r = Run(); val s = r.seal { mutateCt = { it[0] = (it[0].toInt() xor 1).toByte() } }
        expectReject("n09_resigned_ciphertext_tamper", Reject.DECRYPT) { r.verifier().importEnvelope(s.envelope) }
    }

    @Test fun n10_resigned_tag_tamper() {
        val r = Run(); val s = r.seal { mutateCt = { it[it.size - 1] = (it[it.size - 1].toInt() xor 0x80).toByte() } }
        expectReject("n10_resigned_tag_tamper", Reject.DECRYPT) { r.verifier().importEnvelope(s.envelope) }
    }

    @Test fun n11_resigned_aad_changed_after_encryption() {
        val r = Run(); val s = r.seal { aadInBody = { it.replace(Regex("\"created_at\":\"[^\"]+\""), "\"created_at\":\"2000-01-01T00:00:00.000Z\"") } }
        expectReject("n11_resigned_aad_changed_after_encryption", Reject.DECRYPT) { r.verifier().importEnvelope(s.envelope) }
    }

    // ---------- metadata bindings ----------

    @Test fun n12_wrong_app_id() {
        val r = Run(); val s = r.seal { appId = "com.fire17.livecalltx" }
        expectReject("n12_wrong_app_id", Reject.BINDING_APP_ID) { r.verifier().importEnvelope(s.envelope) }
    }

    @Test fun n13_wrong_origin_byte_for_byte() {
        for ((i, o) in listOf("https://other.example.invalid", "https://synthetic.example.invalid:443",
                "https://synthetic.example.invalid/", "http://synthetic.example.invalid", "https://SYNTHETIC.example.invalid").withIndex()) {
            val r = Run(); val s = r.seal { origin = o }
            expectReject("n13_wrong_origin_byte_for_byte_v$i", Reject.BINDING_ORIGIN) { r.verifier().importEnvelope(s.envelope) }
        }
    }

    @Test fun n14_wrong_request_id() {
        val r = Run(); val s = r.seal { requestId = Synthetic.requestId() }
        expectReject("n14_wrong_request_id", Reject.BINDING_REQUEST_ID) { r.verifier().importEnvelope(s.envelope) }
    }

    @Test fun n15_wrong_device_fp() {
        val r = Run(); val s = r.seal { deviceFp = SyntheticSealer.sha256Hex(Synthetic.otherDevice.public.encoded) }
        expectReject("n15_wrong_device_fp", Reject.BINDING_DEVICE) { r.verifier().importEnvelope(s.envelope) }
    }

    @Test fun n16_wrapped_to_other_device_key() {
        val r = Run()
        val s = r.seal { wrapTo = Synthetic.otherDevice.public.encoded; deviceFp = SyntheticSealer.sha256Hex(deviceSpki) }
        expectReject("n16_wrapped_to_other_device_key", Reject.UNWRAP) { r.verifier().importEnvelope(s.envelope) }
    }

    // ---------- OAEP / AES parameters ----------

    @Test fun n17_wrap_used_mgf1_sha256() {
        val r = Run(); val s = r.seal { wrapMgf1 = MGF1ParameterSpec.SHA256 }
        expectReject("n17_wrap_used_mgf1_sha256", Reject.UNWRAP) { r.verifier().importEnvelope(s.envelope) }
    }

    @Test fun n18_wrong_size_aes_key() {
        // AES-128/192 keys produce a valid GCM ciphertext, so only the 32-byte rule can reject them.
        for (n in listOf(16, 24)) {
            val r = Run(); val s = r.seal { aesLen = n }
            expectReject("n18_wrong_size_aes_key_$n", Reject.AES_KEY_SIZE) { r.verifier().importEnvelope(s.envelope) }
        }
    }

    @Test fun n19_iv_not_12_bytes() {
        val r = Run(); val s = r.seal { ivLen = 8 }
        expectReject("n19_iv_not_12_bytes", Reject.BAD_PARAMETERS) { r.verifier().importEnvelope(s.envelope) }
    }

    // ---------- protocol versions ----------

    @Test fun n20_unsupported_versions_and_labels() {
        Run().let { r -> val s = r.seal { envV = 2 }; expectReject("n20_envelope_v2", Reject.UNSUPPORTED_PROTOCOL) { r.verifier().importEnvelope(s.envelope) } }
        Run().let { r -> val s = r.seal { aadV = 2 }; expectReject("n20_aad_v2", Reject.UNSUPPORTED_PROTOCOL) { r.verifier().importEnvelope(s.envelope) } }
        Run().let { r -> val s = r.seal { aadMgf1Label = "SHA-256" }; expectReject("n20_aad_mgf1_label_sha256", Reject.UNSUPPORTED_PROTOCOL) { r.verifier().importEnvelope(s.envelope) } }
    }

    // ---------- decrypted payload ----------

    @Test fun n21_bad_payload() {
        Run().let { r -> val s = r.seal { key = "not_an_apiplan_key" }; expectReject("n21_payload_key_shape", Reject.BAD_PAYLOAD) { r.verifier().importEnvelope(s.envelope) } }
        Run().let { r -> val s = r.seal { key = "apk_zz99zz99_" + Synthetic.FAKE_SUFFIX }; expectReject("n21_payload_key_id_differs_from_aad", Reject.BAD_PAYLOAD) { r.verifier().importEnvelope(s.envelope) } }
        Run().let { r -> val s = r.seal { challengeLen = 16 }; expectReject("n21_challenge_16_bytes", Reject.BAD_PAYLOAD) { r.verifier().importEnvelope(s.envelope) } }
    }

    // ---------- malformed / oversized (before or without any crypto) ----------

    @Test fun n22_oversized_and_malformed() {
        val r = Run(); val v = r.verifier()
        expectReject("n22_oversized_16385_bytes", Reject.TOO_LARGE) { v.importEnvelope(ByteArray(Wire.MAX_ENVELOPE_BYTES + 1) { '{'.code.toByte() }) }
        expectReject("n22_stream_cap_16385_bytes", Reject.TOO_LARGE) { Bytes.readCapped(ByteArrayInputStream(ByteArray(Wire.MAX_ENVELOPE_BYTES + 1))) }
        expectReject("n22_exactly_16384_garbage_is_malformed_not_too_large", Reject.MALFORMED) { v.importEnvelope(ByteArray(Wire.MAX_ENVELOPE_BYTES) { 'x'.code.toByte() }) }
        expectReject("n22_not_json", Reject.MALFORMED) { v.importEnvelope("!bad".toByteArray()) }
        expectReject("n22_json_array", Reject.MALFORMED) { v.importEnvelope("[1]".toByteArray()) }
        expectReject("n22_invalid_utf8", Reject.MALFORMED) { v.importEnvelope(byteArrayOf(0x7b, 0xff.toByte(), 0x7d)) }
        expectReject("n22_deeply_nested", Reject.MALFORMED) { v.importEnvelope(("{\"v\":" + "[".repeat(16_000)).toByteArray()) }
        val good = String(r.seal().envelope, Charsets.UTF_8).trim()
        expectReject("n22_trailing_garbage", Reject.MALFORMED) { v.importEnvelope("$good x".toByteArray()) }
        expectReject("n22_extra_field", Reject.MALFORMED) { v.importEnvelope(good.replaceFirst("{", "{\"extra\":1,").toByteArray()) }
        expectReject("n22_missing_field", Reject.MALFORMED) { v.importEnvelope(good.replace(Regex(",\"sig_b64\":\"[^\"]+\""), "").toByteArray()) }
        expectReject("n22_noncanonical_base64", Reject.MALFORMED) { v.importEnvelope(good.replace("\"sig_b64\":\"", "\"sig_b64\":\" ").toByteArray()) }
        expectReject("n22_signed_body_not_json", Reject.MALFORMED) { v.importEnvelope(sealer.envelopeFor("not json".toByteArray())) }
        expectReject("n22_signed_body_extra_field", Reject.MALFORMED) {
            val body = String(r.seal().body, Charsets.UTF_8).replaceFirst("{", "{\"x\":\"y\",")
            v.importEnvelope(sealer.envelopeFor(body.toByteArray()))
        }
        check("n22_verifier_state_untouched_by_rejections") { r.pending.pending() == r.requestId && r.stored == null }
    }

    @Test fun n23_expectations_reject_bad_pins() {
        expectReject("n23_pin_is_rsa_not_ec", Reject.BAD_PIN) { expectations(pin = Synthetic.otherDevice.public.encoded) }
        expectReject("n23_pin_is_garbage", Reject.BAD_PIN) { expectations(pin = byteArrayOf(1, 2, 3)) }
    }

    @Test fun x01_request_json_shape() {
        val id = Synthetic.requestId()
        val j = PhoneRequest.json(Synthetic.APP_ID, id, deviceSpki)
        check("x01_request_json_shape") {
            Wire.REQUEST_ID_RE.matches(id) &&
                j == "{\"v\":1,\"app_id\":\"${Synthetic.APP_ID}\",\"request_id\":\"$id\",\"device_spki_b64\":\"${SyntheticSealer.b64(deviceSpki)}\"}"
        }
        assertFalse(j.contains("PRIVATE"))
        assertArrayEquals(deviceSpki, SyntheticSealer.unb64(SyntheticSealer.b64(deviceSpki)))
        assertEquals(64, Bytes.sha256Hex(deviceSpki).length)
    }
}
