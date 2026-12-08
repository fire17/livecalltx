package com.fire17.livecalltx.stt

sealed interface LiveEnd {
    data class Http(val status: Int) : LiveEnd
    data class Closed(val code: Int) : LiveEnd
    data object Dropped : LiveEnd
}
