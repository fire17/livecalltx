package com.fire17.livecalltx.secure

import com.fire17.livecalltx.stt.Endpoint
import java.net.URI

/** Validate everything before touching storage. A changed host can never inherit the old key. */
object ManualKey {
    class Plan internal constructor(val host: String, val clearOldKey: Boolean, private val replacement: Secret?) {
        fun save(store: KeyStorePort, saveConfig: () -> Unit) {
            if (clearOldKey) store.clearKey() // MUST precede activation of a different host
            saveConfig()
            replacement?.let { store.saveKey(it) }
        }
        override fun toString() = "ManualKey.Plan([redacted])"
    }

    fun prepare(oldHost: String, newHost: String, input: String): Plan {
        val host = newHost.trim()
        if (host.isNotEmpty()) {
            val port = URI(Endpoint.enroll(host)).port // host-only TLS validation, no request
            require(port == -1 || port in 1..65535) { "Invalid port" }
        }
        val replacement = if (input.isBlank()) null else Secret.of(input)
        require(replacement == null || host.isNotEmpty()) { "Host required" }
        return Plan(host, host != oldHost, replacement)
    }
}
