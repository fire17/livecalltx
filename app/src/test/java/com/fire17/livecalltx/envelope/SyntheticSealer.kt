// v0.3.1: PORTED from :cryptoprobe sharedTest (package renamed). TESTS ONLY: synthetic keys, never a production pin.
// SYNTHETIC-ONLY test sealer: an independent Kotlin re-implementation of the SENDER side of APIPlan wire format v1
// (seal-livecalltx-key.ts). It only ever seals the fake key below, with in-test generated keys. Shared by the JVM tests
// (software RSA device key) and androidTest (AndroidKeyStore device key). The attack knobs exist to build negative cases.
package com.fire17.livecalltx.envelope

import com.fire17.livecalltx.secure.envelope.*
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

object Synthetic {
    const val APP_ID = "com.fire17.livecalltx.cryptoprobe"
    const val KEY_ID = "ab12cd34"
    /** 32 chars of [A-Za-z0-9_-]: the APIPlan key SHAPE only. Not a real key. Never printed. */
    const val FAKE_SUFFIX = "SYNTHETICxONLYxNOTxAxREALxKEY000"
    const val FAKE_KEY = "apk_" + KEY_ID + "_" + FAKE_SUFFIX
    val ORIGIN = Wire.SYNTHETIC_ORIGIN
    private val rng = SecureRandom()

    fun ecSender(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), rng) }.generateKeyPair()
    fun rsaDevice(bits: Int = 2048): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(bits, rng) }.generateKeyPair()
    fun random(n: Int): ByteArray = ByteArray(n).also { rng.nextBytes(it) }
    fun requestId(): String = PhoneRequest.newRequestId(rng)
    /** A second synthetic RSA device key, for wrong-device and wrong-pin-type cases. */
    val otherDevice: KeyPair by lazy { rsaDevice() }
}

class SealOpts(
    var appId: String = Synthetic.APP_ID,
    var keyId: String = Synthetic.KEY_ID,
    var origin: String = Synthetic.ORIGIN,
    var requestId: String,
    var deviceFp: String? = null,          // null = sha256(wrapTo SPKI)
    var senderFp: String? = null,          // null = sha256(sender SPKI)
    var aadV: Int = 1,
    var envV: Int = 1,
    var aadMgf1Label: String = "SHA-1",
    var wrapMgf1: MGF1ParameterSpec = MGF1ParameterSpec.SHA1,
    var aesLen: Int = 32,
    var ivLen: Int = 12,
    var key: String = Synthetic.FAKE_KEY,
    var challengeLen: Int = 32,
    var wrapTo: ByteArray? = null,         // null = the expected device SPKI
    var signWith: PrivateKey? = null,      // null = the synthetic sender
    var mutateCt: ((ByteArray) -> Unit)? = null,   // applied AFTER encryption, then body is (re)signed
    var aadInBody: ((String) -> String)? = null,   // AAD bytes placed in the body AFTER encryption (AEAD-binding test)
)

class Sealed(val envelope: ByteArray, val body: ByteArray, val expectedReceiptHex: String)

class SyntheticSealer(val sender: KeyPair, private val deviceSpki: ByteArray) {
    val senderSpki: ByteArray get() = sender.public.encoded

    fun seal(o: SealOpts): Sealed {
        val wrapSpki = o.wrapTo ?: deviceSpki
        val aes = Synthetic.random(o.aesLen)
        val iv = Synthetic.random(o.ivLen)
        val challenge = Synthetic.random(o.challengeLen)
        val aad = obj("v" to o.aadV, "app_id" to o.appId, "key_id" to o.keyId, "origin" to o.origin, "request_id" to o.requestId,
            "device_spki_sha256" to (o.deviceFp ?: sha256Hex(wrapSpki)), "sender_spki_sha256" to (o.senderFp ?: sha256Hex(senderSpki)),
            "oaep" to "SHA-256", "mgf1" to o.aadMgf1Label, "created_at" to Instant.now().toString())
        val aadBytes = aad.toByteArray(Charsets.UTF_8)

        val devicePub = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(wrapSpki))   // software public key
        val wrap = Cipher.getInstance("RSA/ECB/OAEPPadding").run {
            init(Cipher.ENCRYPT_MODE, devicePub, OAEPParameterSpec("SHA-256", "MGF1", o.wrapMgf1, PSource.PSpecified.DEFAULT))
            doFinal(aes)
        }
        val pt = obj("key" to o.key, "challenge_b64" to b64(challenge)).toByteArray(Charsets.UTF_8)
        val ivForCipher = if (o.ivLen == 12) iv else Synthetic.random(12)   // bad IV length is only a wire-level lie
        val ct = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(aes, "AES"), GCMParameterSpec(128, ivForCipher))
            updateAAD(aadBytes)
            doFinal(pt)
        }
        o.mutateCt?.invoke(ct)
        val aadOnWire = o.aadInBody?.invoke(aad) ?: aad
        val body = obj("aad_b64" to b64(aadOnWire.toByteArray(Charsets.UTF_8)), "wrapped_key_b64" to b64(wrap),
            "iv_b64" to b64(iv), "ct_b64" to b64(ct)).toByteArray(Charsets.UTF_8)
        val sig = sign(body, o.signWith ?: sender.private)
        val env = (obj("v" to o.envV, "body_b64" to b64(body), "sig_b64" to b64(sig)) + "\n").toByteArray(Charsets.UTF_8)
        return Sealed(env, body, receipt(challenge, body))
    }

    /** Wraps a hand-made body in a correctly signed envelope (attack arm: even signed bodies must pass every check). */
    fun envelopeFor(body: ByteArray, signWith: PrivateKey = sender.private, v: Int = 1): ByteArray =
        (obj("v" to v, "body_b64" to b64(body), "sig_b64" to b64(sign(body, signWith))) + "\n").toByteArray(Charsets.UTF_8)

    companion object {
        private val DOMAIN = "APIPlan/livecalltx/key-envelope/v1\u0000".toByteArray(Charsets.US_ASCII)
        private val RECEIPT_DOMAIN = "APIPlan/livecalltx/receipt/v1\u0000".toByteArray(Charsets.US_ASCII)

        fun sign(body: ByteArray, key: PrivateKey): ByteArray =
            Signature.getInstance("SHA256withECDSA").run { initSign(key); update(DOMAIN); update(body); sign() }

        /** Independent receipt computation (does not call the verifier's Receipt object). */
        fun receipt(challenge: ByteArray, body: ByteArray): String = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(challenge, "HmacSHA256")); update(RECEIPT_DOMAIN)
            update(MessageDigest.getInstance("SHA-256").digest(body))
            doFinal().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }

        fun sha256Hex(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
        fun unb64(s: String): ByteArray = Base64.getDecoder().decode(s)

        /** Compact JSON in insertion order, like JSON.stringify. Values are controlled synthetic strings/ints only. */
        fun obj(vararg kv: Pair<String, Any>): String = kv.joinToString(",", "{", "}") { (k, v) ->
            val value = when (v) {
                is Int -> v.toString()
                is String -> { require('"' !in v && '\\' !in v && v.none { it < ' ' }) { "synthetic values only" }; "\"$v\"" }
                else -> error("unsupported")
            }
            "\"$k\":$value"
        }
    }
}
