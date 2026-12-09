// SYNTHETIC-ONLY probe: AndroidKeyStore helpers for DEDICATED TEST ALIASES ONLY (prefix "cryptoprobe-synthetic-").
// Nothing here touches the production app's store, aliases or signer. Security level is REPORTED as observed,
// never assumed hardware-backed.
package com.fire17.livecalltx.cryptoprobe

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.RSAKeyGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec

object KeystoreDevice {
    const val PROVIDER = "AndroidKeyStore"
    const val ALIAS_PREFIX = "cryptoprobe-synthetic-"
    const val SELFTEST_ALIAS = "cryptoprobe-synthetic-selftest-v1"
    const val INTEROP_ALIAS = "cryptoprobe-synthetic-interop-v1"

    private fun ks(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }
    private fun testAlias(alias: String): String { require(alias.startsWith(ALIAS_PREFIX)) { "not a test alias" }; return alias }

    fun exists(alias: String): Boolean = ks().containsAlias(testAlias(alias))

    /** RSA-2048, PURPOSE_DECRYPT only, OAEP, digest SHA-256; MGF1 SHA-1 authorized explicitly only on API 35+.
     *  Replaces any previous key under the same TEST alias. Returns whether setMgf1Digests was applied. */
    fun generate(alias: String): Boolean {
        testAlias(alias)
        if (exists(alias)) delete(alias)
        val b = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(2048)
            .setAlgorithmParameterSpec(RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4))
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            .setDigests(KeyProperties.DIGEST_SHA256)
        // API 35+ only; below that the builder method does not exist and the Keystore default MGF1 is SHA-1.
        val mgf1Applied = if (Build.VERSION.SDK_INT >= 35) { b.setMgf1Digests(KeyProperties.DIGEST_SHA1); true } else false
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, PROVIDER).apply { initialize(b.build()) }.generateKeyPair()
        return mgf1Applied
    }

    /** DER SubjectPublicKeyInfo of the test key: getCertificate(alias).publicKey.encoded. Public value. */
    fun spki(alias: String): ByteArray =
        ks().getCertificate(testAlias(alias))?.publicKey?.encoded ?: error("test alias has no certificate")

    fun privateKey(alias: String): PrivateKey =
        ks().getKey(testAlias(alias), null) as? PrivateKey ?: error("test alias has no private key")

    fun keyInfo(alias: String): KeyInfo {
        val pk = privateKey(alias)
        return KeyFactory.getInstance(pk.algorithm, PROVIDER).getKeySpec(pk, KeyInfo::class.java)
    }

    /** As REPORTED by KeyInfo. On API < 31 only the deprecated insideSecureHardware flag exists. */
    @Suppress("DEPRECATION")
    fun securityLevelObserved(info: KeyInfo): String =
        if (Build.VERSION.SDK_INT >= 31) when (val l = info.securityLevel) {
            KeyProperties.SECURITY_LEVEL_SOFTWARE -> "SOFTWARE"
            KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> "TRUSTED_ENVIRONMENT"
            KeyProperties.SECURITY_LEVEL_STRONGBOX -> "STRONGBOX"
            KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE -> "UNKNOWN_SECURE"
            KeyProperties.SECURITY_LEVEL_UNKNOWN -> "UNKNOWN"
            else -> "OTHER($l)"
        } else "insideSecureHardware=${info.isInsideSecureHardware}"

    fun describe(alias: String): Map<String, String> {
        val i = keyInfo(alias)
        return linkedMapOf(
            "sdk_int" to Build.VERSION.SDK_INT.toString(),
            "security_level_observed" to securityLevelObserved(i),
            "key_size" to i.keySize.toString(),
            "purposes" to i.purposes.toString(),
            "paddings" to i.encryptionPaddings.joinToString(","),
            "digests" to i.digests.joinToString(","),
            "user_auth_required" to i.isUserAuthenticationRequired.toString(),
        )
    }

    /** Unwrap with the Keystore private key and an EXPLICIT OAEPParameterSpec (default: SHA-256 / MGF1 SHA-1 / empty). */
    fun unwrapper(alias: String, spec: OAEPParameterSpec = Wire.oaepSpec()): Unwrapper = Unwrapper { wrapped ->
        Cipher.getInstance("RSA/ECB/OAEPPadding").run {
            init(Cipher.DECRYPT_MODE, privateKey(alias), spec)
            doFinal(wrapped)
        }
    }

    fun delete(alias: String) { ks().deleteEntry(testAlias(alias)) }
}

/** HYGIENE (not security): the single pending request id persists between the two interop instrumentation runs. */
class PrefsPendingRequests(context: Context) : PendingRequestStore {
    private val prefs = context.getSharedPreferences("cryptoprobe_synthetic_pending", Context.MODE_PRIVATE)
    override fun pending(): String? = prefs.getString(KEY, null)
    override fun set(requestId: String) {
        require(Wire.REQUEST_ID_RE.matches(requestId)) { "request id shape" }
        check(prefs.edit().putString(KEY, requestId).commit()) { "pending request not saved" }
    }
    override fun clear(requestId: String) { if (pending() == requestId) check(prefs.edit().remove(KEY).commit()) }
    fun clearAll() { prefs.edit().clear().commit() }
    private companion object { const val KEY = "pending_request_id" }
}
