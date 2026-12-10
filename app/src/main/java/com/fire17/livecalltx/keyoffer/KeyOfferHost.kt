package com.fire17.livecalltx.keyoffer

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.fire17.livecalltx.secure.DeviceStore
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference

/**
 * Android side of [KeyOffer]: knows whether one of the app's screens is on top (resumed), shows the ONE dialog on
 * it, and keeps the on-device action log (outcome + time only, last 50, app-private prefs). Registered from the
 * first Activity; no Application subclass, no new manifest entry.
 */
object KeyOfferHost {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var top: WeakReference<Activity>? = null
    @Volatile private var registered = false
    @Volatile private var offer: KeyOffer? = null

    fun appOpen(): Boolean = top?.get()?.let { !it.isFinishing && !it.isDestroyed } == true

    /** Call from any Activity's onCreate: tracks which of OUR screens is resumed. */
    fun attach(activity: Activity) {
        if (registered) return
        registered = true
        activity.application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { top = WeakReference(a) }
            override fun onActivityPaused(a: Activity) { if (top?.get() === a) top = null }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        top = WeakReference(activity)
    }

    @Synchronized fun get(ctx: Context): KeyOffer = offer ?: run {
        val app = ctx.applicationContext
        val store = DeviceStore(app)
        KeyOffer(
            appOpen = ::appOpen,
            now = System::currentTimeMillis,
            ask = { answer -> main.post { dialog(answer) } },
            store = store,
            currentHost = { store.config().optString("host") },
            saveHostConfig = { host -> store.saveConfig(store.config().put("host", host)) },
            log = { entry -> appendLog(app, entry) },
            deviceSpki = { com.fire17.livecalltx.secure.DeviceKey.spki() },
            unwrapper = com.fire17.livecalltx.secure.DeviceKey.unwrapper,
            senderSpkiB64 = com.fire17.livecalltx.secure.SenderPin.SENDER_SPKI_B64,
            senderSpkiSha256 = com.fire17.livecalltx.secure.SenderPin.SENDER_SPKI_SHA256,
        ).also { offer = it }
    }

    private fun dialog(answer: (Boolean) -> Unit) {
        val a = top?.get()
        if (a == null || a.isFinishing) { answer(false); return }
        var answered = false
        AlertDialog.Builder(a).setTitle("לקבל מפתח מהג'יני?")
            .setPositiveButton("לקבל") { _, _ -> if (!answered) { answered = true; answer(true) } }
            .setNegativeButton("לא") { _, _ -> if (!answered) { answered = true; answer(false) } }
            .setOnCancelListener { if (!answered) { answered = true; answer(false) } }
            .show()
    }

    private fun appendLog(ctx: Context, entry: JSONObject) {
        val prefs = ctx.getSharedPreferences("livecalltx.actionlog", Context.MODE_PRIVATE)
        val arr = runCatching { JSONArray(prefs.getString("log", "[]")) }.getOrDefault(JSONArray())
        arr.put(JSONObject().put("ts", entry.optLong("ts")).put("key_offer", entry.optString("key_offer")))
        val keep = JSONArray(); val from = maxOf(0, arr.length() - 50)
        for (i in from until arr.length()) keep.put(arr.get(i))
        prefs.edit().putString("log", keep.toString()).apply()
    }
}
