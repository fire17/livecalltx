package com.fire17.livecalltx.secure

abstract class KeyStorePort {
    abstract fun key(): Secret?
    abstract fun saveKey(key: Secret)
    abstract fun clearKey()
    final override fun toString() = "KeyStorePort([redacted])"
}
