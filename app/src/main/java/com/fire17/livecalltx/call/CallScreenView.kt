package com.fire17.livecalltx.call

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * v0.3.4: THE app screen (owner AC098D7F: "the call screen IS the main screen").
 * v0.4.0 (מגן שיחות): rebuilt clean for live fraud protection. The local WebView draws everything that matters (caller
 * card, risk ring, "מה קורה עכשיו", asked/given chips, the conversation); the native chrome is only the app name, a
 * gear to Settings and, during a call, Stop / "לא בשיחה הזו". No engine picker, no attribution line, no dev text here:
 * those live in Settings (engine → תמלול, attribution → אודות).
 * Network blocked, no storage, FLAG_SECURE, memory-only state from CallScreenState.
 */
object CallScreenView {
    class Handle(val root: View, val web: WebView, val bar: View, val render: () -> Unit)

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun build(
        a: Activity,
        onStop: () -> Unit,
        onNotThisCall: () -> Unit,
        onSettings: () -> Unit,
        onFix: (String) -> Unit,
    ): Handle {
        val snapshot: () -> String = { CallScreenActivity.snapshotForScreen() }
        a.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val dark = (a.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val theme = if (dark) "dark" else "light"
        val bg = if (dark) 0xFF0B1220.toInt() else 0xFFF4F6FB.toInt()
        val ink = if (dark) 0xFFEEF2F8.toInt() else 0xFF111A2B.toInt()
        val sub = if (dark) 0xFF8D9AB0.toInt() else 0xFF5A6880.toInt()
        a.window.statusBarColor = bg
        a.window.navigationBarColor = bg

        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(bg); layoutDirection = View.LAYOUT_DIRECTION_RTL }
        val main = Handler(Looper.getMainLooper())
        var loaded = false
        lateinit var web: WebView

        // Top bar: the app name + the gear (Settings). Nothing else.
        val top = FrameLayout(a).apply { setPadding(dp(a, 18), dp(a, 12), dp(a, 6), dp(a, 2)) }
        top.addView(TextView(a).apply {
            text = "מגן שיחות"; textSize = 19f; setTextColor(ink); paint.isFakeBoldText = true; letterSpacing = 0.01f
        }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.START))
        top.addView(TextView(a).apply {
            text = "⚙"; textSize = 23f; setTextColor(sub); contentDescription = "הגדרות"
            setPadding(dp(a, 14), dp(a, 6), dp(a, 14), dp(a, 6)); setOnClickListener { onSettings() }
        }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END))
        root.addView(top)
        // v0.4.0: a fixed one-line note when "בדיקה חכמה" is on but can't run this call (e.g. no key). Hidden otherwise.
        val note = TextView(a).apply {
            textSize = 13f; setTextColor(sub); visibility = View.GONE; gravity = Gravity.CENTER
            setPadding(dp(a, 18), dp(a, 2), dp(a, 18), dp(a, 6))
        }
        root.addView(note)
        // v0.4.0-b2 (owner ACED184E): the transcription state, big and native, never silent: no key / connecting /
        // reconnecting / Shizuku / audio failure. Fixed Hebrew lines from CallScreenState (never call words).
        val sttLine = TextView(a).apply {
            textSize = 17f; paint.isFakeBoldText = true; gravity = Gravity.CENTER; visibility = View.GONE
            setPadding(dp(a, 16), dp(a, 12), dp(a, 16), dp(a, 12))
        }
        root.addView(sttLine, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(a, 14), dp(a, 2), dp(a, 14), dp(a, 6)) })

        web = WebView(a)
        web.setBackgroundColor(bg)
        web.settings.apply {
            javaScriptEnabled = true; allowFileAccess = false; allowContentAccess = false
            domStorageEnabled = false; blockNetworkLoads = true; cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
        }
        web.webViewClient = object : WebViewClient() {
            // The page's only "navigations" are taps: lctx://fix/<kind>, lctx://live/..., lctx://demo/stop. Nothing loads.
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url
                if (u?.scheme == "lctx" && u.host == "fix") onFix(u.lastPathSegment ?: "")
                if (u?.scheme == "lctx" && u.host == "live") when (u.lastPathSegment) {
                    "disconnect" -> runCatching { a.startService(android.content.Intent(a, CallWatchService::class.java).setAction(CallWatchService.DISCONNECT_LIVE)) }
                    "dismiss" -> CallScreenState.dismissBanner()
                }
                if (u?.scheme == "lctx" && u.host == "demo") DemoCall.stop()
                return true
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                loaded = true; main.post { web.evaluateJavascript("window.CallScreen.render(${snapshot()}, '$theme');", null) }
            }
        }
        CallScreenState.showReplies = LiveInstructions.showReplies(a)
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))

        // Bottom bar (only during a call / the demo): two proper buttons.
        val bar = LinearLayout(a).apply { setPadding(dp(a, 14), dp(a, 8), dp(a, 14), dp(a, 12)); visibility = View.GONE }
        fun pill(label: String, fill: Int, text: Int, click: () -> Unit) = Button(a).apply {
            this.text = label; isAllCaps = false; textSize = 16f; setTextColor(text); stateListAnimator = null
            paint.isFakeBoldText = true
            background = GradientDrawable().apply { cornerRadius = dp(a, 26).toFloat(); setColor(fill) }
            setOnClickListener { click() }
        }
        // During the demo both buttons simply end the demo.
        val stop = pill("עצור", 0xFFE5484D.toInt(), Color.WHITE) { if (CallScreenState.demo) DemoCall.stop() else onStop() }
        val notThis = pill("לא בשיחה הזו", if (dark) 0xFF1C2638.toInt() else 0xFFFFFFFF.toInt(), ink) {
            if (CallScreenState.demo) DemoCall.stop() else onNotThisCall()
        }
        bar.addView(stop, LinearLayout.LayoutParams(0, dp(a, 52), 1f).apply { marginEnd = dp(a, 6) })
        bar.addView(notThis, LinearLayout.LayoutParams(0, dp(a, 52), 1f).apply { marginStart = dp(a, 6) })
        root.addView(bar)

        a.setContentView(root)
        web.loadUrl("file:///android_asset/call/index.html")

        val render = {
            bar.visibility = if (CallScreenState.active) View.VISIBLE else View.GONE
            notThis.visibility = if (CallScreenState.demo) View.GONE else View.VISIBLE
            stop.text = if (CallScreenState.demo) "סיים הדגמה" else "עצור"
            val self = CallScreenState.active && !CallScreenState.demo && CallScreenState.selfTest
            val n = if (!CallScreenState.active) "" else listOfNotNull(if (self) "🧪 " + SelfTestSetting.CHIP else null,
                com.fire17.livecalltx.shield.Shield.judgeNote.ifBlank { null }).joinToString("  ·  ")
            note.text = n; note.visibility = if (n.isBlank()) View.GONE else View.VISIBLE
            val st = if (CallScreenState.active && !CallScreenState.demo) CallScreenState.status else ""
            sttLine.text = st; sttLine.visibility = if (st.isBlank()) View.GONE else View.VISIBLE
            if (st.isNotBlank()) {
                val calm = st == CallScreenState.CONNECTING || st == LiveBanner.RECONNECTING
                val fill = when { calm && dark -> 0xFF1C2638.toInt(); calm -> 0xFFEEF2F8.toInt(); dark -> 0xFF4A1518.toInt(); else -> 0xFFFDE8E8.toInt() }
                sttLine.setTextColor(if (calm) ink else if (dark) 0xFFFFB4B4.toInt() else 0xFFB4232A.toInt())
                sttLine.textSize = if (calm) 15f else 19f
                sttLine.background = GradientDrawable().apply { cornerRadius = dp(a, 16).toFloat(); setColor(fill) }
            }
            if (loaded) web.evaluateJavascript("window.CallScreen.render(${snapshot()}, '$theme');", null)
        }
        return Handle(root, web, bar, render)
    }
}
