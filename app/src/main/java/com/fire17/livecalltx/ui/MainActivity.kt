package com.fire17.livecalltx.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.fire17.livecalltx.call.AutoStart
import com.fire17.livecalltx.call.CallScreenState
import com.fire17.livecalltx.call.CallScreenView
import com.fire17.livecalltx.call.CallWatchService
import com.fire17.livecalltx.shizu.integrations.shizuku.ShizukuConnectionManager
import com.fire17.livecalltx.shizu.tap.CallAudioTap

/**
 * v0.3.4 (owner AC098D7F: "the call screen IS the main screen"): the launcher shows the ONE app screen.
 * In a call: the live conversation, timer, "מתמלל" chip, Stop / "לא בשיחה הזו". No call: "מוכן – יתחיל לבד בשיחה
 * הבאה". A problem: one plain line + one fix button. A gear opens Settings (auto-start, אודות, כלים למפתחים).
 * The title text below is kept for the app's own name: "תמלול שיחה".
 */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var screen: CallScreenView.Handle
    private val update: () -> Unit = { main.post { screen.render() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.fire17.livecalltx.keyoffer.KeyOfferHost.attach(this) // knows when the app is on screen (key_offer)
        title = APP_TITLE
        screen = CallScreenView.build(this,
            onStop = { stopThisCall(CallWatchService.STOP_CALL) },
            onNotThisCall = { stopThisCall(CallWatchService.NOT_THIS_CALL) },
            onSettings = { startActivity(Intent(this, SettingsActivity::class.java)) },
            onFix = { fix(it) })
    }

    private fun stopThisCall(action: String) = startService(Intent(this, CallWatchService::class.java).setAction(action))

    override fun onStart() { super.onStart(); CallScreenState.listen(update) }
    override fun onStop() { CallScreenState.unlisten(update); super.onStop() }
    override fun onDestroy() { screen.web.destroy(); super.onDestroy() }

    override fun onResume() {
        super.onResume()
        autoStartSetup()
        refreshHealth()
        screen.render()
    }

    /** ONE plain problem line + ONE fix, or nothing. Never technical text. */
    private fun refreshHealth() {
        val phoneOk = checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        val shizuku = CallAudioTap.shizukuState(this)
        val h = when {
            !AutoStart.enabled(this) -> null
            shizuku == CallAudioTap.ShizukuState.NOT_INSTALLED -> "צריך את Shizuku כדי לשמוע את השיחה" to "shizuku"
            shizuku == CallAudioTap.ShizukuState.NOT_RUNNING -> "Shizuku לא פועל" to "shizuku"
            shizuku == CallAudioTap.ShizukuState.PERMISSION_NEEDED -> "צריך לאשר את Shizuku" to "shizuku"
            !phoneOk -> "צריך הרשאה לזהות שיחות" to "permission"
            else -> null
        }
        CallScreenState.health(if (CallScreenState.active) null else h)
    }

    private fun fix(kind: String) {
        when (kind) {
            "permission" -> requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), 2)
            "shizuku" -> {
                if (ShizukuConnectionManager.isAvailable()) runCatching { ShizukuConnectionManager.requestPermission() }
                else {
                    val pkg = ShizukuConnectionManager.getPackageName(this) ?: CallAudioTap.SHIZUKU_PACKAGE
                    val launch = packageManager.getLaunchIntentForPackage(pkg)
                    if (launch != null) startActivity(launch)
                    else runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=$pkg"))) }
                }
            }
        }
    }

    /** v0.3.0: start the call watcher (auto-start); ask once, in plain Hebrew, for phone-state access and notifications. */
    private var askedAutoStart = false
    private fun autoStartSetup() {
        CallWatchService.start(this)
        com.fire17.livecalltx.link.LinkService.start(this) // comes back if the person had enabled it
        if (askedAutoStart || !AutoStart.enabled(this)) return
        val missing = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) missing += Manifest.permission.READ_PHONE_STATE
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) missing += Manifest.permission.POST_NOTIFICATIONS
        // v0.4.0 CallContext (optional): who is calling. Denied = the screen shows the number or "מספר לא מזוהה".
        listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS).forEach {
            if (checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED) missing += it
        }
        if (missing.isEmpty()) return
        askedAutoStart = true
        AlertDialog.Builder(this).setTitle("הגנה בכל שיחה")
            .setMessage(AUTO_START_RATIONALE)
            .setNegativeButton("לא עכשיו", null)
            .setPositiveButton("אישור") { _, _ -> requestPermissions(missing.toTypedArray(), 2) }.show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 2) {
            // Tell the running watcher to register its phone-state callback. Never restart it: that would stop a
            // capture already running in a call (v0.3.0 bug).
            runCatching { startService(Intent(this, com.fire17.livecalltx.call.CallWatchService::class.java).setAction(com.fire17.livecalltx.call.CallWatchService.PHONE_GRANTED)) }
            refreshHealth()
        }
    }

    companion object {
        /** The app's own name in Hebrew (window title). */
        val APP_TITLE = run { val text = "מגן שיחות"; text }
        const val AUTO_START_RATIONALE = "כדי לשמור עליך בכל שיחה, מגן שיחות צריך לדעת מתי שיחה מתחילה ומתי היא נגמרת. " +
            "כדי להראות מי מתקשר ולהזהיר ממספרים לא מוכרים, הוא בודק את מספר המתקשר מול אנשי הקשר שלך. " +
            "שום דבר לא נשמר ולא נשלח. ההתראה מאפשרת לעצור בכל רגע."
    }
}
