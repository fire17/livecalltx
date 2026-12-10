// v0.3.1: PORTED from :cryptoprobe test (package renamed).
// SYNTHETIC-ONLY JVM run of the shared contract: the device key is a SOFTWARE RSA-2048 key generated here, so these
// tests prove the codec/verifier logic only — NOT Android Keystore behaviour (that is the androidTest run).
package com.fire17.livecalltx.envelope

import com.fire17.livecalltx.secure.envelope.*
import org.junit.Assert.assertEquals
import org.junit.Test
import java.security.KeyPair
import javax.crypto.Cipher

class JvmEnvelopeTest : EnvelopeContract() {
    private companion object { val device: KeyPair = Synthetic.rsaDevice() }
    override val label = "jvm"
    override val deviceSpki: ByteArray get() = device.public.encoded
    override fun deviceUnwrapper() = Unwrapper { w ->
        Cipher.getInstance("RSA/ECB/OAEPPadding").run { init(Cipher.DECRYPT_MODE, device.private, Wire.oaepSpec()); doFinal(w) }
    }

    /** Fixed synthetic vector, computed independently with Python hmac/hashlib (2026-12-09):
     *  challenge = bytes 0x00..0x1f, body = {"synthetic":"receipt-vector-v1"}. */
    @Test fun v01_receipt_fixed_synthetic_vector() {
        val challenge = ByteArray(32) { it.toByte() }
        val body = "{\"synthetic\":\"receipt-vector-v1\"}".toByteArray(Charsets.UTF_8)
        assertEquals("72f08bbd95747622b232e7d5124fcc5098353f32f749a60a8f0ad2f3cc5fa04d", Bytes.sha256Hex(body))
        val want = "be43d5ece3330a8047bd05f5feba621ed8863b303055aa64dcdceb2774ad8ba5"
        check("v01_receipt_fixed_synthetic_vector", "receipt=$want") {
            Receipt.hex(challenge, body) == want && SyntheticSealer.receipt(challenge, body) == want
        }
    }

    @Test fun v02_rsa4096_device_accepted() {
        val big = Synthetic.rsaDevice(4096)
        val s = SyntheticSealer(Synthetic.ecSender(), big.public.encoded)
        val id = Synthetic.requestId()
        val sealed = s.seal(SealOpts(requestId = id))
        val v = EnvelopeVerifier(Expectations(Synthetic.APP_ID, Synthetic.ORIGIN, big.public.encoded, s.senderSpki),
            { w -> Cipher.getInstance("RSA/ECB/OAEPPadding").run { init(Cipher.DECRYPT_MODE, big.private, Wire.oaepSpec()); doFinal(w) } },
            InMemoryPendingRequests(id)) { _, secret -> secret.fill(0) }
        check("v02_rsa4096_device_accepted", "envelope_bytes=${sealed.envelope.size}") {
            v.importEnvelope(sealed.envelope).receiptHex == sealed.expectedReceiptHex && sealed.envelope.size < Wire.MAX_ENVELOPE_BYTES
        }
    }
}
