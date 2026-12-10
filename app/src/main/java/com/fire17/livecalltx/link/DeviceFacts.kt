package com.fire17.livecalltx.link

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.telephony.TelephonyManager
import com.fire17.livecalltx.call.CallAccessibilityService

/**
 * Reads the few device facts `status` reports — booleans and the call-state INT only.
 * Never reads the incoming number, contacts, the settings/key store, or the call state machine's labels.
 */
object DeviceFacts {
    fun version(ctx: Context): Pair<String, Long> = try {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        (pi.versionName ?: "unknown") to pi.longVersionCode
    } catch (_: Throwable) { "unknown" to 0L }

    private fun granted(ctx: Context, p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    fun read(ctx: Context, linkStartedAt: Long): LinkStatus.Facts {
        val (vn, vc) = version(ctx)
        val phone = granted(ctx, Manifest.permission.READ_PHONE_STATE)
        // callState is a 0/1/2 int; on API 31+ it needs READ_PHONE_STATE, so it is only read when granted.
        @Suppress("DEPRECATION")
        val state = if (!phone) null else runCatching { ctx.getSystemService(TelephonyManager::class.java)?.callState }.getOrNull()
        val audio = ctx.getSystemService(AudioManager::class.java)
        val speaker = runCatching {
            if (audio == null) false
            else if (Build.VERSION.SDK_INT >= 31) audio.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            else audio.isSpeakerphoneOn // deprecated on 31+, only read below 31
        }.getOrDefault(false)
        return LinkStatus.Facts(vn, vc, granted(ctx, Manifest.permission.RECORD_AUDIO), phone, CallAccessibilityService.bound,
            state, speaker, if (linkStartedAt > 0) System.currentTimeMillis() - linkStartedAt else 0L,
            apiplanKeyPresent = com.fire17.livecalltx.keyoffer.KeyPresence.present(ctx))
    }
}
