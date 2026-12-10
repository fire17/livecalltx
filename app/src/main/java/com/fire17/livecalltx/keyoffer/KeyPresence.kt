package com.fire17.livecalltx.keyoffer

import android.content.Context

/** v0.3.1: whether an APIPlan key is stored on the device. A boolean ONLY (Genie Link status "apiplan_key_present"). */
object KeyPresence {
    fun present(ctx: Context): Boolean = runCatching { com.fire17.livecalltx.secure.DeviceStore(ctx).hasKeyStored() }.getOrDefault(false)
}
