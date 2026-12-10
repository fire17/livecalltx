package com.fire17.livecalltx.secure

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Device-only AES/GCM; Android Keystore owns the AES key. No backup, no key in BuildConfig/log/clipboard.
 * Endpoint/config are encrypted too. install_id deliberately survives Disconnect. */
class DeviceStore(context: Context) : KeyStorePort() {
    private val prefs = context.applicationContext.getSharedPreferences("lctx_device", Context.MODE_PRIVATE)
    private val lock = LOCK
    private fun aes(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    private fun read(name: String): String? {
        val blob = prefs.getString(name, null) ?: return null
        return runCatching {
            val parts = blob.split(':'); require(parts.size == 2)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, aes(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrNull() // corrupted/replaced Keystore key fails closed, no plaintext fallback
    }
    private fun write(name: String, value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, aes()) }
        val blob = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        check(prefs.edit().putString(name, blob).commit()) { "Device storage unavailable" }
    }
    override fun key(): Secret? = synchronized(lock) { read("key")?.let { runCatching { Secret.of(it) }.getOrNull() } }
    /** v0.3.1: presence only (the key is decrypted and dropped here; only the boolean leaves). */
    fun hasKeyStored(): Boolean = key() != null
    override fun saveKey(key: Secret) = synchronized(lock) { key.useValue { write("key", it) } }
    override fun clearKey() = synchronized(lock) { check(prefs.edit().remove("key").commit()) { "Device storage unavailable" } }
    fun config(): JSONObject = synchronized(lock) { runCatching { JSONObject(read("config") ?: "{}") }.getOrDefault(JSONObject()) }
    fun saveConfig(config: JSONObject) = synchronized(lock) { write("config", config.toString()) }
    fun installId(): String = synchronized(lock) {
        prefs.getString("install_id", null) ?: UUID.randomUUID().toString().also {
            check(prefs.edit().putString("install_id", it).commit()) { "Device storage unavailable" }
        }
    }
    companion object { private const val ALIAS = "livecalltx-device-aes"; private val LOCK = Any() }
}
