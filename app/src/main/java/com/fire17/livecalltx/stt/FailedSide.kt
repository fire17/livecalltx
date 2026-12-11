package com.fire17.livecalltx.stt

/**
 * v0.3.9: a Live side whose route cannot even start (e.g. no APIPlan key/host on the phone). It reports ONE fixed
 * reason for its own side only, so the other side keeps its own route (mixed mode) and the banner says why.
 */
class FailedSide(private val reason: String, private val onState: (String) -> Unit) : LiveTranscription.SideSession {
    override fun start() { onState("socket_error:$reason") }
    override fun append(samples16k: ShortArray) = Unit
    override fun finish() = Unit
    override fun cancel() = Unit
    override fun toString() = "FailedSide($reason)"
}
