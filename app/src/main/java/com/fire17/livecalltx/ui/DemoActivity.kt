package com.fire17.livecalltx.ui

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

/** v0.3.4: the synthetic Demo, moved out of sight (Settings → כלים למפתחים). No mic, no network. */
class DemoActivity : Activity() {
    private lateinit var web: WebView
    private val demo = Demo()
    private var loaded = false
    private val update: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.fire17.livecalltx.keyoffer.KeyOfferHost.attach(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true; allowFileAccess = false; allowContentAccess = false
            domStorageEnabled = false; blockNetworkLoads = true; cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) = true
            override fun onPageFinished(view: WebView?, url: String?) { loaded = true; demo.start() }
        }
        setContentView(web)
        web.loadUrl("file:///android_asset/web/index.html")
    }
    override fun onStart() { super.onStart(); UiState.listen(update) }
    override fun onStop() { UiState.unlisten(update); demo.stop(); super.onStop() }
    override fun onDestroy() { demo.stop(); web.destroy(); super.onDestroy() }
    private fun render() { if (loaded) web.evaluateJavascript("window.LiveCallTX.render(${UiState.snapshot()});", null) }
}
