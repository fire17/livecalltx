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
import com.fire17.livecalltx.shizu.Attribution

/**
 * v0.3.4: THE app screen (owner AC098D7F: "the call screen IS the main screen"). Full screen: the conversation
 * (local WebView, network blocked, memory-only state from CallScreenState), a gear to Settings, and, during a call, a
 * bottom bar with Stop and "לא בשיחה הזו". No call: a calm empty state; a problem: one line + one fix button (rendered
 * by the page). One tiny GPL attribution line at the bottom. Used by MainActivity (launcher) and CallScreenActivity.
 */
object CallScreenView {
    class Handle(val root: View, val web: WebView, val bar: View, val render: () -> Unit)
    private class Toggle(val view: View, val paint: () -> Unit)

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    /** Segmented "4o Transcribe | Realtime 2.1 | 4o Transcribe זורם | Live 1.1" (v0.3.13: four engines). Remembered
     * across calls; repainted on every render. */
    private fun modelToggle(a: Activity, dark: Boolean, ink: Int, sub: Int): Toggle {
        val accent = if (dark) 0xFF3D7DD8.toInt() else 0xFF16498C.toInt()
        val track = if (dark) 0xFF253140.toInt() else 0xFFDCE4F0.toInt()
        val box = LinearLayout(a).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR; setPadding(dp(a, 3), dp(a, 3), dp(a, 3), dp(a, 3))
            background = GradientDrawable().apply { cornerRadius = dp(a, 18).toFloat(); setColor(track) }
        }
        val segs = HashMap<ModelChoice, TextView>()
        fun paint() {
            val cur = ModelChoice.get(a)
            segs.forEach { (c, v) ->
                val on = c == cur
                v.setTextColor(if (on) Color.WHITE else if (c.available) ink else sub)
                v.alpha = if (c.available) 1f else 0.55f
                v.background = if (on) GradientDrawable().apply { cornerRadius = dp(a, 15).toFloat(); setColor(accent) } else null
            }
        }
        ModelChoice.values().forEach { c ->
            val v = TextView(a).apply {
                text = c.label
                textSize = 12.5f; setPadding(dp(a, 12), dp(a, 5), dp(a, 12), dp(a, 5))
                isEnabled = c.available; contentDescription = if (c.available) c.label else "${c.label}, בקרוב"
                setOnClickListener {
                    // v0.3.6: the one-line disclosure, once, on the first pick of Live (owner AC812DF3).
                    if (c == ModelChoice.LIVE && ModelChoice.needsDisclosure(a)) {
                        ModelChoice.disclosed(a)
                        runCatching { android.widget.Toast.makeText(a, ModelChoice.DISCLOSURE, android.widget.Toast.LENGTH_LONG).show() }
                    }
                    if (ModelChoice.set(a, c)) {
                        paint()
                        // Applies to the call now (both sides reconnect cleanly) or to a call starting right after.
                        runCatching { a.startService(android.content.Intent(a, CallWatchService::class.java).setAction(CallWatchService.ENGINE_CHANGED)) }
                    }
                }
            }
            segs[c] = v; box.addView(v)
        }
        paint()
        return Toggle(box) { paint() }
    }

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
        val bg = if (dark) 0xFF101923.toInt() else 0xFFEDF2FA.toInt()
        val ink = if (dark) 0xFFEDF2FA.toInt() else 0xFF17253A.toInt()
        val sub = if (dark) 0xFFA5B4C8.toInt() else 0xFF53647B.toInt()
        a.window.statusBarColor = bg
        a.window.navigationBarColor = bg

        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(bg); layoutDirection = View.LAYOUT_DIRECTION_RTL }
        val main = Handler(Looper.getMainLooper())
        var loaded = false
        lateinit var web: WebView

        // Top bar: app name + gear (Settings).
        val top = FrameLayout(a).apply { setPadding(dp(a, 16), dp(a, 10), dp(a, 8), dp(a, 4)) }
        top.addView(TextView(a).apply { text = "LiveCallTX"; textSize = 18f; setTextColor(ink); paint.isFakeBoldText = true },
            FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.START))
        // Right side: the model toggle "Realtime | Live" + the gear.
        val right = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        val toggle = modelToggle(a, dark, ink, sub)
        right.addView(toggle.view)
        right.addView(TextView(a).apply {
            text = "⚙"; textSize = 22f; setTextColor(sub); contentDescription = "הגדרות"
            setPadding(dp(a, 12), dp(a, 4), dp(a, 12), dp(a, 4)); setOnClickListener { onSettings() }
        })
        top.addView(right, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END))
        root.addView(top)

        web = WebView(a)
        web.setBackgroundColor(bg)
        web.settings.apply {
            javaScriptEnabled = true; allowFileAccess = false; allowContentAccess = false
            domStorageEnabled = false; blockNetworkLoads = true; cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
        }
        web.webViewClient = object : WebViewClient() {
            // The only "navigation" the page makes is the one fix button: lctx://fix/<kind>. Nothing loads.
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url
                if (u?.scheme == "lctx" && u.host == "fix") onFix(u.lastPathSegment ?: "")
                // v0.3.6 Live banner: "נתק Live" and ✕ (dismiss).
                if (u?.scheme == "lctx" && u.host == "live") when (u.lastPathSegment) {
                    "disconnect" -> runCatching { a.startService(android.content.Intent(a, CallWatchService::class.java).setAction(CallWatchService.DISCONNECT_LIVE)) }
                    "dismiss" -> CallScreenState.dismissBanner()
                }
                return true
            }
            override fun onPageFinished(view: WebView?, url: String?) { loaded = true; main.post { web.evaluateJavascript("window.CallScreen.render(${snapshot()});", null) } }
        }
        // v0.3.11 (owner AC7F4C41): "הצג תשובות של Live" (remembered; default OFF). Live's replies then appear as a
        // separate "Live" speaker in the same chat, never as אני / הצד השני.
        CallScreenState.showReplies = LiveInstructions.showReplies(a)
        root.addView(android.widget.Switch(a).apply {
            text = "הצג תשובות של Live"; textSize = 13f; setTextColor(sub); isChecked = CallScreenState.showReplies
            setPadding(dp(a, 16), 0, dp(a, 16), 0)
            setOnCheckedChangeListener { _, on -> LiveInstructions.setShowReplies(a, on); CallScreenState.showReplies = on }
        })
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))

        // Bottom bar (only during a call): two proper buttons.
        val bar = LinearLayout(a).apply { setPadding(dp(a, 12), dp(a, 8), dp(a, 12), dp(a, 8)); visibility = View.GONE }
        fun pill(label: String, fill: Int, text: Int, click: () -> Unit) = Button(a).apply {
            this.text = label; isAllCaps = false; textSize = 15f; setTextColor(text); stateListAnimator = null
            background = GradientDrawable().apply { cornerRadius = dp(a, 24).toFloat(); setColor(fill) }
            setOnClickListener { click() }
        }
        bar.addView(pill("עצור", 0xFFD93A3A.toInt(), Color.WHITE, onStop), LinearLayout.LayoutParams(0, dp(a, 48), 1f).apply { marginEnd = dp(a, 6) })
        bar.addView(pill("לא בשיחה הזו", if (dark) 0xFF253140.toInt() else 0xFFFFFFFF.toInt(), ink, onNotThisCall),
            LinearLayout.LayoutParams(0, dp(a, 48), 1f).apply { marginStart = dp(a, 6) })
        root.addView(bar)

        // GPL Section 7: one tiny attribution line (full text in Settings -> אודות).
        root.addView(TextView(a).apply {
            text = Attribution.CREDIT; textSize = 9f; setTextColor(sub); gravity = Gravity.CENTER
            setPadding(dp(a, 16), dp(a, 2), dp(a, 16), dp(a, 6))
        })
        a.setContentView(root)
        web.loadUrl("file:///android_asset/call/index.html")

        val render = {
            bar.visibility = if (CallScreenState.active) View.VISIBLE else View.GONE
            toggle.paint()
            if (loaded) web.evaluateJavascript("window.CallScreen.render(${snapshot()});", null)
        }
        return Handle(root, web, bar, render)
    }
}
