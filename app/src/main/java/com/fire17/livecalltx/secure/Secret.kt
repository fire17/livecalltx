package com.fire17.livecalltx.secure

/** Not a data class: generated toString/component/copy must never expose a credential. */
class Secret private constructor(private val raw: String) {
    fun <T> useValue(block: (String) -> T): T = block(raw)
    override fun toString() = "Secret([redacted])"
    companion object {
        fun of(value: String): Secret {
            val clean = value.trim()
            require(clean.isNotEmpty() && clean.none { it == '\r' || it == '\n' }) { "Invalid credential" }
            return Secret(clean)
        }
    }
}
