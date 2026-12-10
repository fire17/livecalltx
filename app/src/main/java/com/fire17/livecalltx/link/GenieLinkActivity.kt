package com.fire17.livecalltx.link

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The pair screen (pair-screen parts of Storage Genie's MainActivity): the share line, a "send to my genie"
 * button, the link state, Stop, Forget, and a one-time neutral battery chip.
 * Opened from Settings' "חבר ג'יני" tap, which is also what turns the link on.
 */
class GenieLinkActivity : Activity() {
    private lateinit var root: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.fire17.livecalltx.keyoffer.KeyOfferHost.attach(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) // the pairing code is not for screenshots/recents
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        Link.onChange = { runOnUiThread { if (!isFinishing) render() } }
        Binding.freshCodeIfStale(this)
        LinkService.start(this) // no-op unless the person turned the link on
        render()
    }

    override fun onPause() { Link.onChange = null; super.onPause() }

    private fun text(s: String, size: Float = 15f) = TextView(this).apply { text = s; textSize = size; setPadding(0, 8, 0, 8) }
    private fun button(s: String, onTap: () -> Unit) = Button(this).apply { text = s; setOnClickListener { onTap() } }

    private fun render() {
        root.removeAllViews()
        root.addView(text("חיבור לג'יני — קריאה בלבד", 21f))
        root.addView(text("הג'יני יכול לראות: גרסה, הרשאות, מצב שיחה (בלי מספר), רמקול, ומספרי הבדיקות האחרונות. " +
            "לא שמע, לא תמלול, לא מפתח, לא אנשי קשר. הוא לא יכול לשנות כלום."))
        val on = LinkService.enabled(this)
        if (!on) {
            root.addView(text("החיבור כבוי."))
            root.addView(button("חבר ג'יני") { LinkService.enable(this); render() })
        } else {
            root.addView(text(when {
                Link.online -> "החיבור פעיל. ההתראה עם \"עצור\" מופיעה כל עוד הוא פועל."
                else -> "מתחבר…"
            }))
            root.addView(button("עצור חיבור") { LinkService.disable(this); render() })
        }
        if (!Binding.isBound(this)) {
            val line = Binding.pairingLine(this)
            root.addView(text("שלח את השורה הזו לג'יני שלך בצ'אט שלכם. הקוד תקף 30 דקות ולחיבור אחד בלבד."))
            root.addView(TextView(this).apply {
                text = line; textSize = 13f; setTextIsSelectable(true); textDirection = View.TEXT_DIRECTION_LTR; setPadding(0, 8, 0, 8)
            })
            root.addView(button("שתף עם הג'יני שלי") { share(line) })
        } else {
            root.addView(text("מחובר לג'יני: ${Binding.genie(this) ?: "ג'יני"}"))
            root.addView(button("שכח את הג'יני שלי") {
                AlertDialog.Builder(this).setTitle("לשכוח את הג'יני?")
                    .setMessage("הג'יני לא יוכל להתחבר יותר עד שתשלחי לו קוד חדש.")
                    .setNegativeButton("ביטול", null)
                    .setPositiveButton("שכח") { _, _ -> Binding.forget(this); render() }.show()
            })
        }
        if (on && batteryChipWanted()) {
            root.addView(button("אפשר פעולה ברקע") { askBattery() })
        }
        root.addView(button("חזרה") { finish() })
    }

    private fun share(line: String) {
        runCatching {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, line), "שתף עם הג'יני שלי"))
        }
    }

    // ---------- one-time, neutral battery chip ----------
    // mobilecodex measured the link dropping ~2 min after screen-off under battery optimization. The chip is
    // shown once (until tapped), never when the app is already exempt, and nothing re-asks after that: no nagging.
    private fun prefs() = getSharedPreferences("livecalltx.linkui", Context.MODE_PRIVATE)

    private fun ignoringBattery() = runCatching {
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    }.getOrDefault(false)

    private fun batteryChipWanted() = !prefs().getBoolean("battery_chip_used", false) && !ignoringBattery()

    /**
     * Uses REQUEST_IGNORE_BATTERY_OPTIMIZATIONS: the system shows its own allow/deny dialog for THIS app only.
     * Why: without the exemption Android dozes the iroh socket and the genie loses the read-only link a couple
     * of minutes after screen-off, while the visible foreground notification is still up.
     */
    private fun askBattery() {
        prefs().edit().putBoolean("battery_chip_used", true).apply()
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Throwable) {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
        render()
    }
}
