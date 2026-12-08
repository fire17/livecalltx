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

    /** Which field made Save fail, so the UI can say exactly what to fix (never echoes values). */
    enum class Problem { HOST_MISSING, HOST_INVALID, KEY_INVALID }
    class Invalid(val problem: Problem) : IllegalArgumentException(problem.name)

    fun prepare(oldHost: String, newHost: String, input: String): Plan {
        val host = try { Endpoint.normalizeHost(newHost) } catch (_: Exception) { throw Invalid(Problem.HOST_INVALID) }
        if (host.isNotEmpty()) {
            val port = try { URI(Endpoint.enroll(host)).port } catch (_: Exception) { throw Invalid(Problem.HOST_INVALID) }
            if (!(port == -1 || port in 1..65535)) throw Invalid(Problem.HOST_INVALID)
        }
        val replacement = if (input.isBlank()) null else try { Secret.of(input) } catch (_: Exception) { throw Invalid(Problem.KEY_INVALID) }
        if (replacement != null && host.isEmpty()) throw Invalid(Problem.HOST_MISSING)
        return Plan(host, host != oldHost, replacement)
    }
}
