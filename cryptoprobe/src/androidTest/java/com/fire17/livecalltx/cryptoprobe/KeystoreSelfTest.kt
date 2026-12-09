// SYNTHETIC-ONLY on-device self-test: the full shared contract (positive + every negative case) against a REAL
// AndroidKeyStore RSA-2048 decrypt-only key under a dedicated test alias, plus Keystore-specific checks (d01..d06).
// The synthetic sender and envelopes are generated in-test. The test alias is deleted at the end of the class.
package com.fire17.livecalltx.cryptoprobe

import android.os.Build
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyFactory
import java.security.interfaces.RSAPublicKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

@RunWith(AndroidJUnit4::class)
class KeystoreSelfTest : EnvelopeContract() {
    companion object {
        private const val ALIAS = KeystoreDevice.SELFTEST_ALIAS
        private var mgf1Applied = false

        @BeforeClass @JvmStatic fun generate() {
            DeviceReport.install()
            mgf1Applied = KeystoreDevice.generate(ALIAS)
        }

        @AfterClass @JvmStatic fun deleteTestAliasOnly() {
            KeystoreDevice.delete(ALIAS)
            DeviceReport.emit("cryptoprobe.cleanup", "selftest_alias_deleted=${!KeystoreDevice.exists(ALIAS)}")
        }
    }

    override val label = "device"
    override val deviceSpki: ByteArray get() = KeystoreDevice.spki(ALIAS)
    override fun deviceUnwrapper() = KeystoreDevice.unwrapper(ALIAS)

    @Test fun d01_keystore_key_profile_as_reported() {
        val d = KeystoreDevice.describe(ALIAS)
        for ((k, v) in d) DeviceReport.emit("cryptoprobe.keyinfo.$k", v)       // security level: AS REPORTED, not assumed
        DeviceReport.emit("cryptoprobe.keyinfo.set_mgf1_digests_sha1_applied", mgf1Applied.toString())
        val i = KeystoreDevice.keyInfo(ALIAS)
        check("d01_keystore_key_profile_as_reported", "sdk=${Build.VERSION.SDK_INT} level=${d["security_level_observed"]}") {
            i.keySize == 2048 && i.purposes == KeyProperties.PURPOSE_DECRYPT &&
                i.encryptionPaddings.contentEquals(arrayOf(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)) &&
                KeyProperties.DIGEST_SHA256 in i.digests && mgf1Applied == (Build.VERSION.SDK_INT >= 35)
        }
    }

    @Test fun d02_spki_der_rsa2048_and_fingerprint() {
        val spki = KeystoreDevice.spki(ALIAS)
        val pub = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(spki)) as RSAPublicKey
        DeviceReport.emit("cryptoprobe.selftest.device_spki_sha256", Bytes.sha256Hex(spki))
        check("d02_spki_der_rsa2048_and_fingerprint", "spki_bytes=${spki.size}") {
            pub.modulus.bitLength() == 2048 && pub.encoded.contentEquals(spki) && Bytes.sha256Hex(spki).length == 64
        }
    }

    @Test fun d03_private_key_not_exportable() {
        check("d03_private_key_not_exportable") { KeystoreDevice.privateKey(ALIAS).encoded == null }
    }

    @Test fun d04_keystore_refuses_unwrap_with_mgf1_sha256_spec() {
        val wrap = Cipher.getInstance("RSA/ECB/OAEPPadding").run {
            init(Cipher.ENCRYPT_MODE, KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(deviceSpki)), Wire.oaepSpec())
            doFinal(Synthetic.random(32))
        }
        val wrongSpec = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)
        val outcome = try { KeystoreDevice.unwrapper(ALIAS, wrongSpec).unwrap(wrap); "ACCEPTED" } catch (e: Exception) { "REFUSED_" + e.javaClass.simpleName }
        check("d04_keystore_refuses_unwrap_with_mgf1_sha256_spec", "observed=$outcome") { outcome != "ACCEPTED" }
    }

    @Test fun d05_keystore_refuses_sign_purpose() {
        // Decrypt-only key: the Keystore private key must not be usable for anything else (here: signing).
        val outcome = try {
            java.security.Signature.getInstance("SHA256withRSA").run { initSign(KeystoreDevice.privateKey(ALIAS)); update(byteArrayOf(1)); sign() }
            "ACCEPTED"
        } catch (e: Exception) { "REFUSED_" + e.javaClass.simpleName }
        check("d05_keystore_refuses_sign_purpose", "observed=$outcome") { outcome != "ACCEPTED" }
    }

    @Test fun d06_pending_request_store_persists_and_clears() {
        val p = PrefsPendingRequests(InstrumentationRegistry.getInstrumentation().targetContext)
        val saved = p.pending()
        val id = Synthetic.requestId()
        try {
            p.set(id)
            val readBack = PrefsPendingRequests(InstrumentationRegistry.getInstrumentation().targetContext).pending()
            p.clear(id)
            check("d06_pending_request_store_persists_and_clears") { readBack == id && p.pending() == null }
        } finally { if (saved != null) p.set(saved) }   // never disturb an in-flight interop request
    }
}
