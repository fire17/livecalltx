package com.fire17.livecalltx.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import com.fire17.livecalltx.ReleaseGate
import com.fire17.livecalltx.call.CallAccessibilityService
import com.fire17.livecalltx.service.CallTxService

class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var status: TextView
    private lateinit var start: Button
    private lateinit var notice: Notice
    private val demo = Demo()
    private var loaded = false
    private var lastActive = false
    private val update: () -> Unit = { render() }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) // no transcript in screenshots/recents
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFFF6F8FC.toInt()) }
        root.addView(TextView(this).apply { text = "LiveCallTX"; textSize = 23f; setTextColor(0xFF14263E.toInt()); setPadding(24, 20, 24, 4) })
        root.addView(TextView(this).apply { text = "תמלול שיחה • מעבדה"; textSize = 13f; setPadding(24, 0, 24, 8) })
        status = TextView(this).apply { textSize = 11f; setPadding(24, 4, 24, 8); setTextColor(0xFF42536B.toInt()) }
        root.addView(status)
        val controls = LinearLayout(this)
        start = Button(this).apply { text = "התחל תמלול"; setOnClickListener { requestStart() }; isEnabled = ReleaseGate.REAL_AUDIO_NETWORK_ENABLED }
        controls.addView(start, LinearLayout.LayoutParams(0, -2, 1f))
        controls.addView(Button(this).apply { text = "Demo"; setOnClickListener {
            if (!UiState.active) { notice.remind(); demo.start() }
        } }, LinearLayout.LayoutParams(0, -2, 1f))
        controls.addView(Button(this).apply { text = "הגדרות"; setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) } }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(controls)
        root.addView(Button(this).apply { text = "ויזואלייזר — הצד השני"; setOnClickListener { startActivity(Intent(this@MainActivity, com.fire17.livecalltx.viz.FarSideVisualizerActivity::class.java)) } })
        // v0.3.0: the live call screen (also opened from the call notification).
        root.addView(Button(this).apply { text = "מסך שיחה"; setOnClickListener { startActivity(Intent(this@MainActivity, com.fire17.livecalltx.call.CallScreenActivity::class.java)) } })
        // Global auto-start switch (on by default). Turning it off stops the watcher; per call, use "לא בשיחה הזו".
        root.addView(Button(this).apply {
            fun label() { text = if (com.fire17.livecalltx.call.AutoStart.enabled(this@MainActivity)) "הפעלה אוטומטית: פועלת" else "הפעלה אוטומטית: כבויה" }
            label()
            setOnClickListener {
                val on = com.fire17.livecalltx.call.AutoStart.enabled(this@MainActivity)
                com.fire17.livecalltx.call.AutoStart.setEnabled(this@MainActivity, !on)
                if (on) stopService(Intent(this@MainActivity, com.fire17.livecalltx.call.CallWatchService::class.java))
                else com.fire17.livecalltx.call.CallWatchService.start(this@MainActivity)
                label()
            }
        })
        // GPLv3 Section 7 (b)/(c): visible attribution + FORK notice (this app contains ShizuCallRecorder code).
        root.addView(TextView(this).apply { text = com.fire17.livecalltx.shizu.Attribution.UI_TEXT; textSize = 10f; setPadding(24, 0, 24, 4); setTextColor(0xFF5A6B82.toInt()) })
        notice = Notice(this); root.addView(notice)
        web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true; allowFileAccess = false; allowContentAccess = false
            domStorageEnabled = false; blockNetworkLoads = true; cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
            @Suppress("DEPRECATION") run { allowFileAccessFromFileURLs = false; allowUniversalAccessFromFileURLs = false }
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) = true
            override fun onPageFinished(view: WebView?, url: String?) { loaded = true; render() }
        }
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f)); setContentView(root)
        web.loadUrl("file:///android_asset/web/index.html")
    }
    override fun onStart() { super.onStart(); UiState.listen(update) }
    override fun onResume() {
        super.onResume(); if (::status.isInitialized) render()
        autoStartSetup()
    }

    /** v0.3.0: start the call watcher (auto-start); ask once, in plain Hebrew, for phone-state access and notifications. */
    private var askedAutoStart = false
    private fun autoStartSetup() {
        com.fire17.livecalltx.call.CallWatchService.start(this)
        com.fire17.livecalltx.link.LinkService.start(this) // comes back if the person had enabled it
        if (askedAutoStart || !com.fire17.livecalltx.call.AutoStart.enabled(this)) return
        val missing = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) missing += Manifest.permission.READ_PHONE_STATE
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) missing += Manifest.permission.POST_NOTIFICATIONS
        if (missing.isEmpty()) return
        askedAutoStart = true
        AlertDialog.Builder(this).setTitle("הפעלה אוטומטית בכל שיחה")
            .setMessage(AUTO_START_RATIONALE)
            .setNegativeButton("לא עכשיו", null)
            .setPositiveButton("אישור") { _, _ -> requestPermissions(missing.toTypedArray(), 2) }.show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 2) {
            // The watcher registers its phone-state listener when it starts: restart it with the new permission.
            stopService(Intent(this, com.fire17.livecalltx.call.CallWatchService::class.java))
            com.fire17.livecalltx.call.CallWatchService.start(this)
        }
    }

    companion object {
        const val AUTO_START_RATIONALE = "כדי שהאפליקציה תתחיל לבד בכל שיחה, היא צריכה לדעת מתי שיחה מתחילה ומתי היא נגמרת. " +
            "האפליקציה לא קוראת את מספר הטלפון, לא את אנשי הקשר ולא את יומן השיחות. ההתראה מאפשרת לעצור בכל רגע."
    }
    override fun onStop() { UiState.unlisten(update); demo.stop(); super.onStop() }
    override fun onDestroy() { demo.stop(); web.destroy(); super.onDestroy() }
    private fun render() {
        status.text = "${UiState.source} · ${UiState.socket} · A11Y: ${if (CallAccessibilityService.bound) "bound" else "off"}"
        start.text = if (UiState.active) "עצור תמלול" else if (!ReleaseGate.REAL_AUDIO_NETWORK_ENABLED) "שמע אמיתי חסום" else "התחל תמלול"
        if (UiState.active && !lastActive) notice.remind()
        lastActive = UiState.active
        if (loaded) web.evaluateJavascript("window.LiveCallTX.render(${UiState.snapshot()});", null)
    }
    private fun requestStart() {
        if (!ReleaseGate.REAL_AUDIO_NETWORK_ENABLED) return
        if (UiState.active) { startService(Intent(this, CallTxService::class.java).setAction(CallTxService.STOP)); return }
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_PHONE_STATE)
        if (Build.VERSION.SDK_INT >= 33) needed.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) { requestPermissions(missing.toTypedArray(), 1); return } // tap again; no auto-start after grant
        if (!CallAccessibilityService.bound) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); return }
        AlertDialog.Builder(this).setTitle("להתחיל תמלול לשיחה הזו?")
            .setMessage("שמע יישלח לשרת המוגדר. עליך ליידע את הצד השני. זיהוי דוברים אינו מובטח; אין מדידת עלות עדיין.")
            .setNegativeButton("ביטול", null).setPositiveButton("התחל לשיחה זו") { _, _ ->
                demo.stop(); notice.remind(); startForegroundService(Intent(this, CallTxService::class.java).setAction(CallTxService.START))
            }.show()
    }
}
