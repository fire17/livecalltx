package com.fire17.livecalltx.keyoffer

import com.fire17.livecalltx.secure.KeyStorePort
import com.fire17.livecalltx.secure.ManualKey
import com.fire17.livecalltx.secure.envelope.Bytes
import com.fire17.livecalltx.secure.envelope.EnvelopeRejected
import com.fire17.livecalltx.secure.envelope.EnvelopeVerifier
import com.fire17.livecalltx.secure.envelope.Expectations
import com.fire17.livecalltx.secure.envelope.InMemoryPendingRequests
import com.fire17.livecalltx.secure.envelope.PhoneRequest
import com.fire17.livecalltx.secure.envelope.Reject
import com.fire17.livecalltx.secure.envelope.Unwrapper
import com.fire17.livecalltx.secure.envelope.Wire
import com.fire17.livecalltx.stt.ApiPlanRoute
import com.fire17.livecalltx.stt.Endpoint
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.util.Base64

/**
 * v0.3.1 Genie Link key delivery (MIND c6ecf127): NO raw key ever crosses the link. srv2 seals the APIPlan key for
 * THIS phone's AndroidKeyStore key with envelope v1 (secure/envelope, interop-proven); the phone verifies it BEFORE
 * showing anything, then the person accepts in one dialog. Pure JVM (seams), unit-tested.
 *
 *  device_key  -> {"device_spki_b64","device_spki_sha256","request_id"}   public values; allowed in the background.
 *                 request_id is the ONE pending request a sealed envelope must be bound to (v1 AAD).
 *  key_offer   {"cmd":"key_offer","envelope":{"v","body_b64","sig_b64"}}
 *    -> {"error":"app_not_open"}                         unless one of the app's screens is on top
 *    -> {"error":"envelope_rejected","class":"<Label>"}  PIN_MISSING (empty pin slot), SIGNATURE, BINDING_DEVICE,
 *                                                        BINDING_ORIGIN (host != pinned APIPlan host), ... ; nothing shown
 *    -> {"ok":true,"status":"pending"}                   and ONE dialog "לקבל מפתח מהג'יני?" (לקבל / לא), <= 120 s
 *  key_status  -> {"status":"none|pending|accepted|declined|expired"} (+ "receipt" hex once accepted)
 *
 * v0.3.2 PREP (branch v032-plainkey, pending MIND OK; owner voice ACA4D6C4): key_offer ALSO accepts
 *  {"cmd":"key_offer","plain":{"host":"…","key":"…"}} with the same guards: app on screen, sha256(host) == the pinned
 *  APIPlan host (else host_not_allowed), the ManualKey validation, ONE dialog, store via ManualKey, wipe, outcome-only
 *  log. No signature: anyone who can reach the paired Genie Link can OFFER a key; the person still decides on screen.
 *
 * Verify-then-ask: signature (pinned sender), domain + AAD bindings (app id, origin, device SPKI, sender, request id)
 * are checked by [EnvelopeVerifier] with a NO-OP unwrapper first (a "dry run" stops right after the bindings, before
 * the device key is touched). Only on לקבל is the envelope imported for real: RSA-OAEP unwrap -> AES-GCM -> the key goes
 * through the existing ManualKey path into the encrypted store, and the plaintext is wiped. The receipt (HMAC over the
 * sealer's fresh challenge, v1) is returned in key_status. Nothing records the key, its length, prefix or host.
 */
class KeyOffer(
    private val appOpen: () -> Boolean,
    private val now: () -> Long,
    /** Shows the one dialog and calls [answer] with true (לקבל) or false (לא). Never shown the key. */
    private val ask: (answer: (Boolean) -> Unit) -> Unit,
    private val store: KeyStorePort,
    private val currentHost: () -> String,
    private val saveHostConfig: (host: String) -> Unit,
    private val log: (JSONObject) -> Unit,
    /** This device's key: SPKI (public) + the unwrapper (AndroidKeyStore in production). */
    private val deviceSpki: () -> ByteArray,
    private val unwrapper: Unwrapper,
    /** The compiled-in sender pin (secure/SenderPin.kt). Empty => every envelope is refused (PIN_MISSING). */
    private val senderSpkiB64: String,
    private val senderSpkiSha256: String,
    private val appId: String = "com.fire17.livecalltx",
    private val hostSha256: String = ApiPlanRoute.HOST_SHA256,
    private val ttlMs: Long = 120_000,
) {
    enum class Status(val label: String) { NONE("none"), PENDING("pending"), ACCEPTED("accepted"), DECLINED("declined"), EXPIRED("expired") }

    private var requestId: String? = null
    private var envelope: ByteArray? = null
    /** v0.3.2 plain path: the validated ManualKey plan (holds the key) and its host, in memory until answered. */
    private var plainPlan: ManualKey.Plan? = null
    private var plainHost: String? = null
    private var origin: String? = null
    private var expiresAt = 0L
    private var offerId = 0L
    private var receipt: String? = null
    @Volatile var status: Status = Status.NONE; private set

    /** Public values only. Issues a fresh request id (replaces any older one). */
    @Synchronized fun deviceKey(): JSONObject {
        val spki = deviceSpki()
        val id = PhoneRequest.newRequestId()
        requestId = id
        return JSONObject().put("device_spki_b64", Base64.getEncoder().encodeToString(spki))
            .put("device_spki_sha256", Bytes.sha256Hex(spki)).put("request_id", id)
    }

    @Synchronized fun offer(cmd: JSONObject): JSONObject {
        expireIfDue()
        if (!appOpen()) return err("app_not_open")
        cmd.optJSONObject("plain")?.let { return offerPlain(it) }
        val pinB64 = senderSpkiB64; val pinSha = senderSpkiSha256
        if (pinB64.isEmpty() || pinSha.isEmpty()) return rejected("PIN_MISSING")
        val pin = runCatching { Base64.getDecoder().decode(pinB64) }.getOrNull()
        if (pin == null || Bytes.sha256Hex(pin) != pinSha) return rejected("PIN_MISSING")
        val env = cmd.optJSONObject("envelope") ?: return rejected("MALFORMED")
        val raw = env.toString().toByteArray(Charsets.UTF_8)
        if (raw.size > Wire.MAX_ENVELOPE_BYTES) return rejected("TOO_LARGE")
        val id = requestId ?: return rejected("NO_PENDING_REQUEST")
        // The origin inside the AAD must be "https://<the pinned APIPlan host>": read it, check its hash, then let the
        // verifier bind it byte-for-byte (and authenticate it with the pinned signature).
        val o = runCatching { originOf(raw) }.getOrNull() ?: return rejected("MALFORMED")
        val host = runCatching { URI(o).host?.lowercase() }.getOrNull()
        if (host == null || !o.matches(Wire.ORIGIN_RE) || sha256Hex(host) != hostSha256) return rejected("BINDING_ORIGIN")
        // Dry run: signature + every binding, BEFORE showing anything. The unwrapper throws, so the device key is
        // never used and nothing is stored; the dry run passes iff it stops at exactly UNWRAP.
        val dryReason = try {
            verifier(o, pin, id, Unwrapper { throw DryRun() }) { _, _ -> error("unreachable") }.importEnvelope(raw); null
        } catch (e: EnvelopeRejected) { e.reason } catch (_: Exception) { Reject.MALFORMED }
        if (dryReason != Reject.UNWRAP) return rejected(dryReason?.name ?: "MALFORMED")
        envelope = raw; origin = o; expiresAt = now() + ttlMs; status = Status.PENDING; receipt = null
        val myId = ++offerId
        ask { yes -> answer(myId, yes, pin, id) }
        return JSONObject().put("ok", true).put("status", Status.PENDING.label)
    }

    /** v0.3.2 plain path. Same guards as the envelope path except the signature (there is none). */
    private fun offerPlain(p: JSONObject): JSONObject {
        val host = runCatching { Endpoint.normalizeHost(p.optString("host")) }.getOrNull()
        if (host.isNullOrEmpty() || sha256Hex(host.lowercase()) != hostSha256) return err("host_not_allowed")
        val key = p.optString("key")
        if (key.isBlank()) return err("bad_offer")
        val plan = try { ManualKey.prepare(currentHost(), host, key) } catch (_: Exception) { return err("bad_offer") }
        wipe()
        plainPlan = plan; plainHost = host; expiresAt = now() + ttlMs; status = Status.PENDING; receipt = null
        val myId = ++offerId
        ask { yes -> answerPlain(myId, yes) }
        return JSONObject().put("ok", true).put("status", Status.PENDING.label)
    }

    @Synchronized private fun answerPlain(id: Long, yes: Boolean) {
        if (id != offerId || status != Status.PENDING) return
        if (expireIfDue()) return
        val plan = plainPlan; val host = plainHost
        status = if (!yes || plan == null || host == null) Status.DECLINED
            else try { plan.save(store) { saveHostConfig(host) }; Status.ACCEPTED } catch (_: Exception) { Status.DECLINED }
        wipe(); record(status)
    }

    @Synchronized fun status(): JSONObject {
        expireIfDue()
        val r = JSONObject().put("status", status.label)
        if (status == Status.ACCEPTED) receipt?.let { r.put("receipt", it) }
        return r
    }

    @Synchronized private fun answer(id: Long, yes: Boolean, pin: ByteArray, reqId: String) {
        if (id != offerId || status != Status.PENDING) return
        if (expireIfDue()) return
        val raw = envelope; val o = origin
        if (!yes || raw == null || o == null) { status = Status.DECLINED; wipe(); record(status); return }
        status = try {
            val host = URI(o).host
            // Real import: unwrap (device key) -> AES-GCM -> sink. The sink stores via the existing ManualKey path.
            val out = verifier(o, pin, reqId, unwrapper) { _, secret ->
                val text = String(secret, Charsets.UTF_8)
                ManualKey.prepare(currentHost(), host, text).save(store) { saveHostConfig(host) }
            }.importEnvelope(raw)
            receipt = out.receiptHex
            requestId = null // one envelope per request
            Status.ACCEPTED
        } catch (_: Exception) { Status.DECLINED }
        wipe(); record(status)
    }

    private fun verifier(o: String, pin: ByteArray, reqId: String, u: Unwrapper, sink: (String, ByteArray) -> Unit) =
        EnvelopeVerifier(Expectations(appId, o, deviceSpki(), pin), u, InMemoryPendingRequests(reqId)) { k, s -> sink(k, s) }

    /** True if the pending offer just expired. */
    private fun expireIfDue(): Boolean {
        if (status == Status.PENDING && now() >= expiresAt) { status = Status.EXPIRED; wipe(); record(Status.EXPIRED); return true }
        return false
    }

    /** Drops every in-memory copy. The plain key lives in an immutable String inside ManualKey.Plan/Secret: it cannot be
     * zeroed, only dropped (unlike the envelope bytes, which are zero-filled). */
    private fun wipe() { envelope?.fill(0); envelope = null; origin = null; plainPlan = null; plainHost = null; expiresAt = 0 }
    private fun record(s: Status) { runCatching { log(JSONObject().put("ts", now()).put("key_offer", s.label)) } }
    private fun err(code: String) = JSONObject().put("error", code)
    private fun rejected(cls: String) = JSONObject().put("error", "envelope_rejected").put("class", cls)

    /** Tests only: whether the envelope (which carries the sealed key) is still held. */
    @Synchronized fun holdsEnvelope(): Boolean = envelope != null
    /** Tests only: whether a plain key offer is still held. */
    @Synchronized fun holdsPlain(): Boolean = plainPlan != null || plainHost != null

    private class DryRun : Exception("dry run")

    override fun toString() = "KeyOffer([redacted])"

    companion object {
        fun sha256Hex(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

        /** The (not yet authenticated) origin string in the AAD; the verifier authenticates it afterwards. */
        internal fun originOf(raw: ByteArray): String {
            val env = JSONObject(String(raw, Charsets.UTF_8))
            val body = JSONObject(String(Base64.getDecoder().decode(env.getString("body_b64")), Charsets.UTF_8))
            val aad = JSONObject(String(Base64.getDecoder().decode(body.getString("aad_b64")), Charsets.UTF_8))
            return aad.getString("origin")
        }
    }
}
