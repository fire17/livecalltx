package com.fire17.livecalltx.secure

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.fire17.livecalltx.secure.envelope.Bytes
import com.fire17.livecalltx.secure.envelope.Unwrapper
import com.fire17.livecalltx.secure.envelope.Wire
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.RSAKeyGenParameterSpec
import javax.crypto.Cipher

/**
 * v0.3.1: the device's key-envelope key in AndroidKeyStore. Generated EXACTLY as :cryptoprobe KeystoreDevice.generate
 * (interop-proven): RSA-2048, PURPOSE_DECRYPT only, OAEP, digest SHA-256, MGF1 SHA-1 (setMgf1Digests only on API 35+;
 * below that the Keystore default is SHA-1). Production alias; created once, never replaced. Only the PUBLIC SPKI
 * leaves this object (device_key verb); the private key never leaves the Keystore.
 */
object DeviceKey {
    private const val PROVIDER = "AndroidKeyStore"
    const val ALIAS = "livecalltx-key-envelope-v1"

    private fun ks(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    @Synchronized fun ensure() {
        if (ks().containsAlias(ALIAS)) return
        val b = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(2048)
            .setAlgorithmParameterSpec(RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4))
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            .setDigests(KeyProperties.DIGEST_SHA256)
        if (Build.VERSION.SDK_INT >= 35) b.setMgf1Digests(KeyProperties.DIGEST_SHA1)
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, PROVIDER).apply { initialize(b.build()) }.generateKeyPair()
    }

    /** DER SubjectPublicKeyInfo (public value). */
    fun spki(): ByteArray { ensure(); return ks().getCertificate(ALIAS)?.publicKey?.encoded ?: error("no device key") }
    fun spkiSha256(): String = Bytes.sha256Hex(spki())

    private fun privateKey(): PrivateKey = ks().getKey(ALIAS, null) as? PrivateKey ?: error("no device key")

    /** RSA-OAEP unwrap with the EXPLICIT v1 parameters (SHA-256 / MGF1 SHA-1 / empty label). */
    val unwrapper = Unwrapper { wrapped ->
        Cipher.getInstance("RSA/ECB/OAEPPadding").run { init(Cipher.DECRYPT_MODE, privateKey(), Wire.oaepSpec()); doFinal(wrapped) }
    }
}
