package com.fire17.livecalltx.call

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.fire17.livecalltx.link.LinkService

/**
 * v0.3.0: after an app update, bring back what the person had turned on: the call watcher (auto-start, on by
 * default) and the Genie Link (only if they had enabled it; its binding and token are unchanged). Nothing new is
 * enabled here; both services show their own notification with Stop.
 * MY_PACKAGE_REPLACED needs no permission. Reboot is NOT handled: it needs RECEIVE_BOOT_COMPLETED, which the
 * existing GenieLinkForbiddenFieldTest.linkIsOffByDefaultAndVisible forbids in the manifest (and the review rule
 * allows no new permission). After a reboot, opening the app once restarts both. Owner/MIND decision pending.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        CallWatchService.start(context)
        LinkService.start(context) // no-op unless the person enabled the link
    }
}
