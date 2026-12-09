package com.fire17.livecalltx.calibration

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Latest calibration result (numbers-only report text, never audio) plus the "כלי בדיקה" switch.
 * The result lives in memory and, optionally, in app-private SharedPreferences encrypted with the same
 * AES/GCM + Android Keystore pattern as secure/DeviceStore (own file and alias, so Settings saves never
 * overwrite it). allowBackup=false already covers this file. No logs, no other files. */
class CalibrationStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("lctx_calibration", Context.MODE_PRIVATE)

    fun toolsEnabled(): Boolean = prefs.getBoolean(TOOLS, false)
    fun setToolsEnabled(on: Boolean): Boolean = prefs.edit().putBoolean(TOOLS, on).commit()

    fun latest(): String? = synchronized(LOCK) { memory ?: read()?.also { memory = it } }

    /** Keeps the result in memory; persist=true also writes the encrypted copy. False if that write failed. */
    fun save(report: String, persist: Boolean): Boolean = synchronized(LOCK) {
        memory = report
        if (persist) runCatching { write(report) }.isSuccess else true
    }

    /** Clears memory and the encrypted copy. */
    fun delete(): Boolean = synchronized(LOCK) {
        memory = null
        prefs.edit().remove(RESULT).commit()
    }

    private fun aes(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    private fun read(): String? {
        val blob = prefs.getString(RESULT, null) ?: return null
        return runCatching {
            val parts = blob.split(':'); require(parts.size == 2)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, aes(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrNull() // fails closed: a replaced Keystore key means no result, never plaintext
    }
    private fun write(value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, aes()) }
        val blob = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        check(prefs.edit().putString(RESULT, blob).commit()) { "Calibration storage unavailable" }
    }

    companion object {
        private const val ALIAS = "livecalltx-calibration-aes"
        private const val RESULT = "result"
        private const val TOOLS = "tools"
        private val LOCK = Any()
        @Volatile private var memory: String? = null
    }
}
