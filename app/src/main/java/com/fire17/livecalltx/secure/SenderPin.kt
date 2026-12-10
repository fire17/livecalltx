package com.fire17.livecalltx.secure

/**
 * v0.3.1 PIN SLOT: the ONE sender (srv2 APIPlan sealer) whose ECDSA-P256 signature key_offer accepts.
 * Compile-time constants, NEVER read from an envelope or a setting.
 *
 * EMPTY in this commit: with an empty pin, key_offer refuses every envelope (class PIN_MISSING). The real sender
 * SPKI and its SHA-256 are added by the MIND in one separate, reviewed commit. The synthetic test fixture key must
 * never be placed here.
 */
object SenderPin {
    const val SENDER_SPKI_B64 = ""
    const val SENDER_SPKI_SHA256 = ""
}
