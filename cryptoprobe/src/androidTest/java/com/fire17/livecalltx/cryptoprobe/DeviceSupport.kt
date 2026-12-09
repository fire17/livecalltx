// SYNTHETIC-ONLY device helpers for the instrumentation probe. Output = public values and reason codes only.
package com.fire17.livecalltx.cryptoprobe

import android.content.Context
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

object DeviceReport {
    private const val STATUS_CODE = 17   // distinct from AndroidJUnitRunner's own codes (-4..2)
    private const val TAG = "cryptoprobe"

    /** Prints "key=value" as INSTRUMENTATION_STATUS (with -r) AND as a stream line (without -r), plus logcat. */
    fun emit(key: String, value: String) {
        val b = Bundle()
        b.putString(key, value)
        b.putString("stream", "$key=$value\n")
        InstrumentationRegistry.getInstrumentation().sendStatus(STATUS_CODE, b)
        Log.i(TAG, "$key=$value")
    }

    fun install() { Report.sink = { k, v -> emit(k, v) } }
}

/** Stand-in for "the key goes straight to encrypted storage": AES-256-GCM under a TEST Keystore alias; ciphertext in
 *  app-private prefs. Never the production app's secure store. The plaintext is never logged or displayed. */
class SyntheticVault(context: Context) : SecretSink {
    private val prefs = context.getSharedPreferences("cryptoprobe_synthetic_vault", Context.MODE_PRIVATE)

    override fun store(keyId: String, secret: ByteArray) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val ct = c.doFinal(secret)
        check(prefs.edit().putString("ct_$keyId", Bytes.b64(ct)).putString("iv_$keyId", Bytes.b64(c.iv)).commit()) { "vault write" }
    }

    fun has(keyId: String) = prefs.contains("ct_$keyId")

    fun wipe() {
        prefs.edit().clear().commit()
        KeyStore.getInstance(KeystoreDevice.PROVIDER).apply { load(null) }.deleteEntry(ALIAS)
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(KeystoreDevice.PROVIDER).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KeystoreDevice.PROVIDER).apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }

    companion object { const val ALIAS = "cryptoprobe-synthetic-vault-v1" }
}
