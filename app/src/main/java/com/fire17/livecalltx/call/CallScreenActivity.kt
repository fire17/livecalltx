package com.fire17.livecalltx.call

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.fire17.livecalltx.shizu.Attribution

/**
 * v0.3.0 live call screen (opened from the call notification). The NewLive-style chat UI from ui/, split into two
 * labelled speakers, "הצד השני" and "אני", each with its own level meter and its own bubble stream. Local WebView
 * with network blocked, FLAG_SECURE (no screenshots/recents), state from CallScreenState (memory only).
 * The consent line and a one-tap Stop are always visible.
 */
class CallScreenActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var web: WebView
    private var loaded = false
    private val update: () -> Unit = { main.post { render() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.fire17.livecalltx.keyoffer.KeyOfferHost.attach(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFFF6F8FC.toInt()) }
        // The screen's only Intent: a stop action to its own service. Both stop THIS call only; the next call starts by
        // itself. Two actions so the end reason says which button (STOP_TAP / NOT_THIS_CALL).
        val stopThisCall = { action: String -> startService(Intent(this@CallScreenActivity, CallWatchService::class.java).setAction(action)) }
        val bar = LinearLayout(this)
        bar.addView(Button(this).apply { text = "עצור"; setOnClickListener { stopThisCall(CallWatchService.STOP_CALL) } }, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(Button(this).apply { text = "לא בשיחה הזו"; setOnClickListener { stopThisCall(CallWatchService.NOT_THIS_CALL) } }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar)
        web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true; allowFileAccess = false; allowContentAccess = false
            domStorageEnabled = false; blockNetworkLoads = true; cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) = true
            override fun onPageFinished(view: WebView?, url: String?) { loaded = true; render() }
        }
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(TextView(this).apply { text = Attribution.UI_TEXT; textSize = 9f; setPadding(16, 2, 16, 4); setTextColor(0xFF5A6B82.toInt()) })
        setContentView(root)
        web.loadUrl("file:///android_asset/call/index.html")
    }

    override fun onStart() { super.onStart(); CallScreenState.listen(update); render() }
    override fun onStop() { CallScreenState.unlisten(update); super.onStop() }
    override fun onDestroy() { web.destroy(); super.onDestroy() }

    private fun render() {
        if (loaded) web.evaluateJavascript("window.CallScreen.render(${CallScreenState.snapshot()});", null)
    }
}
