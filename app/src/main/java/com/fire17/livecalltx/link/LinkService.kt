package com.fire17.livecalltx.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Keeps the read-only link to the person's genie alive while the app is in the background — copied from
 * Storage Genie's LinkService (proven on a real phone).
 *
 * Differences from SG: the link is OFF by default. It runs only after the person taps "חבר ג'יני" in
 * Settings ([enable]); the notification's Stop turns it off again ([disable]) until the next tap.
 * Nothing about this is hidden: while it runs there is a persistent notification with a Stop button.
 * No boot autostart (no RECEIVE_BOOT_COMPLETED).
 */
class LinkService : Service() {
    companion object {
        private const val CH = "lctx-link"
        private const val ID = 17
        private const val STOP = "com.fire17.livecalltx.link.STOP"
        private const val PREFS = "livecalltx.linkservice"
        @Volatile var running = false
            private set

        private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        fun enabled(ctx: Context) = prefs(ctx).getBoolean("enabled", false)

        /** Only from the person's tap on "חבר ג'יני". */
        fun enable(ctx: Context) { prefs(ctx).edit().putBoolean("enabled", true).commit(); start(ctx) }

        /** The person's Stop (notification or in-app). */
        fun disable(ctx: Context) {
            prefs(ctx).edit().putBoolean("enabled", false).commit()
            Link.stop()
            try { ctx.startService(Intent(ctx, LinkService::class.java).setAction(STOP)) } catch (_: Throwable) {}
        }

        /** Start only if the person turned the link on. */
        fun start(ctx: Context) {
            if (!enabled(ctx)) return
            val i = Intent(ctx, LinkService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            } catch (_: Throwable) { /* background-start refused: the pair screen starts it on resume */ }
        }

        private fun build(ctx: Context): Notification {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH, "חיבור לג'יני", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, GenieLinkActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
            val stop = PendingIntent.getService(ctx, 1, Intent(ctx, LinkService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
            return Notification.Builder(ctx, CH).setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("הג'יני שלך מחובר")
                .setContentText("הג'יני רואה מצב ומספרי בדיקה בלבד. בלי שמע, בלי תמלול. מפתח נכנס רק אם תאשר על המסך.")
                .setContentIntent(open).setOngoing(true)
                .addAction(Notification.Action.Builder(null, "עצור", stop).build())
                .build()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun goForeground() {
        val n = build(this)
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(ID, n)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Stop tap, or a sticky restart after the person had turned the link off: stay down.
        if (intent?.action == STOP || !enabled(this)) {
            if (intent?.action == STOP) prefs(this).edit().putBoolean("enabled", false).commit()
            // A start that arrived via startForegroundService MUST call startForeground before stopping, or
            // Android 12+ throws ForegroundServiceDidNotStartInTimeException. Post it, then remove it at once.
            runCatching { goForeground() }
            Link.stop()
            running = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            Link.onChange?.invoke()
            return START_NOT_STICKY
        }
        goForeground()
        running = true
        Link.start(this)
        Link.onChange?.invoke()
        return START_STICKY
    }

    override fun onDestroy() { running = false; super.onDestroy() }
}
