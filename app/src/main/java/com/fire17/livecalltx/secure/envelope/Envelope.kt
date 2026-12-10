// v0.3.1: PORTED UNCHANGED from :cryptoprobe Envelope.kt (interop-proven 2026-12-09, APIPlan verify-receipt MATCH), package
// renamed only. Used by keyoffer/KeyOffer.kt with the COMPILED-IN sender pin (secure/SenderPin.kt).
// SYNTHETIC-ONLY probe. Pure JVM code (java.* / javax.* / org.json): no Android classes, so the JVM tests run all of it.
// Mirrors APIPlan's WIRE FORMAT v1 (srv2/livecalltx-seal/seal-livecalltx-key.ts header). Not production code; :app does
// not depend on this module. Every rejection is fail-closed and carries ONLY a reason code, never input bytes.
package com.fire17.livecalltx.secure.envelope

import org.json.JSONObject
import org.json.JSONTokener
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

object Wire {
    const val MAX_ENVELOPE_BYTES = 16_384      // APIPlan: refuse BEFORE parsing. Real envelopes: 1679 B (RSA2048), 2131 B (RSA4096).
    const val MAX_BODY_BYTES = 12_288
    const val MAX_SIG_BYTES = 72               // DER ECDSA-P256 upper bound
    const val MAX_AAD_BYTES = 2_048
    const val MAX_WRAPPED_BYTES = 512          // RSA-4096
    const val MAX_CT_BYTES = 4_096
    const val IV_BYTES = 12
    const val TAG_BYTES = 16
    const val AES_KEY_BYTES = 32
    const val CHALLENGE_BYTES = 32
    const val SYNTHETIC_ORIGIN = "https://synthetic.example.invalid"

    fun domain(): ByteArray = "APIPlan/livecalltx/key-envelope/v1\u0000".toByteArray(StandardCharsets.US_ASCII)
    fun receiptDomain(): ByteArray = "APIPlan/livecalltx/receipt/v1\u0000".toByteArray(StandardCharsets.US_ASCII)
    /** The ONLY unwrap parameters: OAEP primary SHA-256, MGF1 SHA-1, empty label. Never provider defaults. */
    fun oaepSpec(): OAEPParameterSpec = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)

    val ENVELOPE_KEYS = setOf("v", "body_b64", "sig_b64")
    val BODY_KEYS = setOf("aad_b64", "wrapped_key_b64", "iv_b64", "ct_b64")
    val AAD_KEYS = setOf("v", "app_id", "key_id", "origin", "request_id", "device_spki_sha256", "sender_spki_sha256",
        "oaep", "mgf1", "created_at")
    val PLAINTEXT_KEYS = setOf("key", "challenge_b64")
    val REQUEST_ID_RE = Regex("^[A-Za-z0-9_-]{16,64}$")
    val ORIGIN_RE = Regex("^https://[a-z0-9.-]+(:[0-9]{1,5})?$")           // "https://" + normalized host[:port], no path
    val APP_ID_RE = Regex("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+$")
    val KEY_RE = Regex("^apk_([a-z0-9]{8})_([A-Za-z0-9_-]{32})$")
    val KEY_ID_RE = Regex("^[a-z0-9]{8}$")
    val HEX64_RE = Regex("^[0-9a-f]{64}$")
}

enum class Reject {
    TOO_LARGE, MALFORMED, UNSUPPORTED_PROTOCOL, BAD_PIN, SIGNATURE,
    BINDING_APP_ID, BINDING_ORIGIN, BINDING_DEVICE, BINDING_SENDER, BINDING_REQUEST_ID, NO_PENDING_REQUEST,
    BAD_PARAMETERS, UNWRAP, AES_KEY_SIZE, DECRYPT, BAD_PAYLOAD, STORE_FAILED
}

/** Message is the reason code only: no key, plaintext, ciphertext or input bytes ever reach an exception. */
class EnvelopeRejected(val reason: Reject) : Exception(reason.name)

internal fun reject(r: Reject): Nothing = throw EnvelopeRejected(r)

object Bytes {
    fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)
    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    fun sha256Hex(b: ByteArray): String = hex(sha256(b))
    fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)

    /** Strict standard base64: bounded length, alphabet-only, canonical (re-encodes to the identical string). */
    fun b64Strict(s: String, maxBytes: Int): ByteArray {
        if (s.length > ((maxBytes + 2) / 3) * 4) reject(Reject.MALFORMED)
        val out = try { Base64.getDecoder().decode(s) } catch (e: IllegalArgumentException) { reject(Reject.MALFORMED) }
        if (out.size > maxBytes || Base64.getEncoder().encodeToString(out) != s) reject(Reject.MALFORMED)
        return out
    }

    /** Reads at most [Wire.MAX_ENVELOPE_BYTES]; one byte more = TOO_LARGE, before any parsing. For files/picker/shell. */
    fun readCapped(input: InputStream, cap: Int = Wire.MAX_ENVELOPE_BYTES): ByteArray {
        val buf = ByteArray(cap + 1)
        var n = 0
        while (n < buf.size) { val r = input.read(buf, n, buf.size - n); if (r < 0) break; n += r }
        if (n > cap) reject(Reject.TOO_LARGE)
        return buf.copyOf(n)
    }
}

internal object StrictJson {
    fun utf8(b: ByteArray): String = try {
        StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString()
    } catch (e: CharacterCodingException) { reject(Reject.MALFORMED) }

    /** One JSON object, nothing trailing, EXACTLY the expected key set (unknown or missing fields fail closed). */
    fun obj(b: ByteArray, keys: Set<String>, onError: Reject = Reject.MALFORMED): JSONObject {
        val s = try { utf8(b) } catch (e: EnvelopeRejected) { reject(onError) }
        if (!shallow(s, MAX_DEPTH)) reject(onError)          // org.json recurses: bound nesting before parsing
        val o: JSONObject = try {
            val t = JSONTokener(s)
            val v = t.nextValue()
            if (v !is JSONObject) reject(onError)
            if (t.nextClean() != 0.toChar()) reject(onError)      // nothing may follow the object
            v
        } catch (e: EnvelopeRejected) { throw e } catch (e: Exception) { reject(onError) }
        val seen = HashSet<String>()
        val it = o.keys()
        while (it.hasNext()) seen.add(it.next())
        if (seen != keys) reject(onError)
        return o
    }

    private const val MAX_DEPTH = 4

    /** Nesting depth of objects/arrays outside strings stays within [max]. Every v1 structure is depth 1. */
    fun shallow(s: String, max: Int): Boolean {
        var depth = 0; var inStr = false; var esc = false
        for (c in s) {
            if (inStr) {
                when {
                    esc -> esc = false
                    c == '\\' -> esc = true
                    c == '"' -> inStr = false
                }
                continue
            }
            when (c) {
                '"' -> inStr = true
                '{', '[' -> { depth++; if (depth > max) return false }
                '}', ']' -> depth--
            }
        }
        return true
    }

    fun str(o: JSONObject, k: String, onError: Reject = Reject.MALFORMED): String = (o.opt(k) as? String) ?: reject(onError)
    fun isV1(o: JSONObject): Boolean { val v = o.opt("v"); return v is Int && v == 1 }
}

object Receipt {
    /** hex(HMAC-SHA256(key = challenge, RECEIPT_DOMAIN || SHA-256(raw body bytes))). Never involves the API key. */
    fun hex(challenge: ByteArray, rawBody: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(challenge, "HmacSHA256"))
        mac.update(Wire.receiptDomain())
        mac.update(Bytes.sha256(rawBody))
        return Bytes.hex(mac.doFinal())
    }
}

object PhoneRequest {
    /** Request id: 24 random bytes as base64url without padding = 32 chars of [A-Za-z0-9_-]. */
    fun newRequestId(rng: SecureRandom = SecureRandom()): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(24).also { rng.nextBytes(it) })

    /** {"v":1,"app_id","request_id","device_spki_b64"} — public values only. */
    fun json(appId: String, requestId: String, deviceSpkiDer: ByteArray): String {
        require(Wire.APP_ID_RE.matches(appId)) { "app id shape" }
        require(Wire.REQUEST_ID_RE.matches(requestId)) { "request id shape" }
        return "{\"v\":1,\"app_id\":\"$appId\",\"request_id\":\"$requestId\",\"device_spki_b64\":\"${Bytes.b64(deviceSpkiDer)}\"}"
    }
}

/** What THIS app expects. The sender pin is supplied here (compiled-in in a real app), NEVER read from the envelope. */
class Expectations(val appId: String, val origin: String, deviceSpkiDer: ByteArray, pinnedSenderSpkiDer: ByteArray) {
    val deviceSpkiSha256: String = Bytes.sha256Hex(deviceSpkiDer)
    val deviceModulusBytes: Int
    val pinnedSender: PublicKey
    val senderSpkiSha256: String = Bytes.sha256Hex(pinnedSenderSpkiDer)

    init {
        require(Wire.APP_ID_RE.matches(appId)) { "app id shape" }
        require(Wire.ORIGIN_RE.matches(origin)) { "origin must be https://host[:port]" }
        val dev = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(deviceSpkiDer)) as RSAPublicKey
        val bits = dev.modulus.bitLength()
        require(bits in 2048..4096) { "device key must be RSA 2048..4096" }
        deviceModulusBytes = (bits + 7) / 8
        val pin = try { KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(pinnedSenderSpkiDer)) }
                  catch (e: Exception) { reject(Reject.BAD_PIN) }
        if (pin !is ECPublicKey || pin.params.curve.field.fieldSize != 256) reject(Reject.BAD_PIN)
        pinnedSender = pin
    }
}

/** RSA-OAEP unwrap with the device's private key. Device: AndroidKeyStore. JVM tests: a software key. */
fun interface Unwrapper { fun unwrap(wrapped: ByteArray): ByteArray }

/** Receives the decrypted key bytes; must move them into encrypted storage. Never display or log them. */
fun interface SecretSink { fun store(keyId: String, secret: ByteArray) }

/** HYGIENE, not security: one pending request at a time; cleared after one successful import; re-import refused. */
interface PendingRequestStore { fun pending(): String?; fun set(requestId: String); fun clear(requestId: String) }

class InMemoryPendingRequests(initial: String? = null) : PendingRequestStore {
    private var id: String? = initial
    override fun pending(): String? = id
    override fun set(requestId: String) { id = requestId }
    override fun clear(requestId: String) { if (id == requestId) id = null }
}

/** Public outcome only: the receipt proves decryption; the key itself is never returned. */
data class Imported(val requestId: String, val keyId: String, val receiptHex: String)

class EnvelopeVerifier(
    private val expect: Expectations,
    private val unwrapper: Unwrapper,
    private val pending: PendingRequestStore,
    private val sink: SecretSink,
) {
    fun importEnvelope(raw: ByteArray): Imported {
        // 0. Size cap before any parsing.
        if (raw.size > Wire.MAX_ENVELOPE_BYTES) reject(Reject.TOO_LARGE)
        val env = StrictJson.obj(raw, Wire.ENVELOPE_KEYS)
        if (!StrictJson.isV1(env)) reject(Reject.UNSUPPORTED_PROTOCOL)
        val body = Bytes.b64Strict(StrictJson.str(env, "body_b64"), Wire.MAX_BODY_BYTES)
        val sig = Bytes.b64Strict(StrictJson.str(env, "sig_b64"), Wire.MAX_SIG_BYTES)

        // 1. Sender authentication with the PINNED key over DOMAIN || RAW body bytes (never re-serialized JSON).
        val sigOk = try {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(expect.pinnedSender); update(Wire.domain()); update(body); verify(sig)
            }
        } catch (e: Exception) { false }
        if (!sigOk) reject(Reject.SIGNATURE)

        // 2. Authenticated body + metadata bindings, all before touching the device key.
        val b = StrictJson.obj(body, Wire.BODY_KEYS)
        val aad = Bytes.b64Strict(StrictJson.str(b, "aad_b64"), Wire.MAX_AAD_BYTES)
        val wrapped = Bytes.b64Strict(StrictJson.str(b, "wrapped_key_b64"), Wire.MAX_WRAPPED_BYTES)
        val iv = Bytes.b64Strict(StrictJson.str(b, "iv_b64"), Wire.IV_BYTES)
        val ct = Bytes.b64Strict(StrictJson.str(b, "ct_b64"), Wire.MAX_CT_BYTES)
        val meta = StrictJson.obj(aad, Wire.AAD_KEYS)
        if (!StrictJson.isV1(meta) || StrictJson.str(meta, "oaep") != "SHA-256" || StrictJson.str(meta, "mgf1") != "SHA-1")
            reject(Reject.UNSUPPORTED_PROTOCOL)
        if (StrictJson.str(meta, "app_id") != expect.appId) reject(Reject.BINDING_APP_ID)
        if (StrictJson.str(meta, "origin") != expect.origin) reject(Reject.BINDING_ORIGIN)            // byte-for-byte
        if (StrictJson.str(meta, "device_spki_sha256") != expect.deviceSpkiSha256) reject(Reject.BINDING_DEVICE)
        if (StrictJson.str(meta, "sender_spki_sha256") != expect.senderSpkiSha256) reject(Reject.BINDING_SENDER)
        val requestId = StrictJson.str(meta, "request_id")
        val pendingId = pending.pending() ?: reject(Reject.NO_PENDING_REQUEST)
        if (!Wire.REQUEST_ID_RE.matches(requestId) || requestId != pendingId) reject(Reject.BINDING_REQUEST_ID)
        val keyId = StrictJson.str(meta, "key_id")
        if (!Wire.KEY_ID_RE.matches(keyId)) reject(Reject.MALFORMED)
        if (StrictJson.str(meta, "created_at").length !in 1..40) reject(Reject.MALFORMED)  // informational; no expiry claim
        if (wrapped.size != expect.deviceModulusBytes || iv.size != Wire.IV_BYTES || ct.size <= Wire.TAG_BYTES)
            reject(Reject.BAD_PARAMETERS)

        // 3. Unwrap the AES key with the device key (explicit OAEP SHA-256 / MGF1 SHA-1 / empty label).
        val aes = try { unwrapper.unwrap(wrapped) } catch (e: Exception) { reject(Reject.UNWRAP) }
        return try {
            if (aes.size != Wire.AES_KEY_BYTES) reject(Reject.AES_KEY_SIZE)
            val pt = try {
                Cipher.getInstance("AES/GCM/NoPadding").run {
                    init(Cipher.DECRYPT_MODE, SecretKeySpec(aes, "AES"), GCMParameterSpec(Wire.TAG_BYTES * 8, iv))
                    updateAAD(aad)
                    doFinal(ct)
                }
            } catch (e: Exception) { reject(Reject.DECRYPT) }
            try {
                decoded(pt, keyId, body, requestId)
            } finally { pt.fill(0) }
        } finally { aes.fill(0) }
    }

    private fun decoded(pt: ByteArray, keyId: String, body: ByteArray, requestId: String): Imported {
        val p = StrictJson.obj(pt, Wire.PLAINTEXT_KEYS, Reject.BAD_PAYLOAD)
        val key = StrictJson.str(p, "key", Reject.BAD_PAYLOAD)
        val m = Wire.KEY_RE.matchEntire(key) ?: reject(Reject.BAD_PAYLOAD)
        if (m.groupValues[1] != keyId) reject(Reject.BAD_PAYLOAD)
        val challenge = try { Bytes.b64Strict(StrictJson.str(p, "challenge_b64", Reject.BAD_PAYLOAD), Wire.CHALLENGE_BYTES) }
                        catch (e: EnvelopeRejected) { reject(Reject.BAD_PAYLOAD) }
        if (challenge.size != Wire.CHALLENGE_BYTES) reject(Reject.BAD_PAYLOAD)
        val receipt = Receipt.hex(challenge, body)
        val secret = key.toByteArray(StandardCharsets.UTF_8)
        try { sink.store(keyId, secret) } catch (e: Exception) { reject(Reject.STORE_FAILED) }
        finally { secret.fill(0); challenge.fill(0) }
        pending.clear(requestId)          // hygiene: a second import of this (or any copied) envelope is refused
        return Imported(requestId, keyId, receipt)
    }
}
