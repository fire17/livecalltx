package com.fire17.livecalltx.viz

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.fire17.livecalltx.ReleaseGate
import com.fire17.livecalltx.diag.DiagStore
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Local-only live level visualizer. No network, no files, no logs: PCM is reduced to one RMS level per
 * 50 ms block and the buffer is wiped. Tries the true far-side call sources first (VOICE_DOWNLINK, then
 * VOICE_CALL). Android documents those as system-only, so on a normal phone they are expected to be
 * refused; then it falls back to the microphone and SAYS SO on screen. It never claims a mic level is the far side.
 */
class FarSideVisualizerActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private var worker: Thread? = null
    private lateinit var meter: LevelView
    private lateinit var status: TextView
    private lateinit var startStop: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK); setPadding(24, 32, 24, 24) }
        root.addView(TextView(this).apply { text = "ויזואלייזר — הצד השני"; textSize = 22f; setTextColor(Color.WHITE) })
        status = TextView(this).apply { textSize = 15f; setTextColor(Color.LTGRAY); setPadding(0, 16, 0, 16); text = INTRO }
        root.addView(status)
        meter = LevelView(this)
        root.addView(meter, LinearLayout.LayoutParams(-1, 0, 1f))
        startStop = Button(this).apply { text = "התחל"; setOnClickListener { if (running.get()) stop() else start() } }
        root.addView(startStop)
        root.addView(TextView(this).apply {
            text = "שום שמע לא נשמר ולא נשלח. רק עוצמה מוצגת על המסך."; textSize = 12f; setTextColor(Color.GRAY)
        })
        setContentView(root)
    }

    private fun start() {
        if (!ReleaseGate.LOCAL_CALIBRATION_ENABLED) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7); return
        }
        if (!running.compareAndSet(false, true)) return
        startStop.text = "עצור"
        worker = Thread({ loop() }, "lctx-viz").also { it.start() }
    }

    private fun stop() {
        running.set(false)
        worker?.interrupt()
        startStop.text = "התחל"
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == 7 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) start()
        else status.text = "צריך הרשאת מיקרופון כדי להציג עוצמה."
    }

    override fun onPause() { stop(); super.onPause() }

    @SuppressLint("MissingPermission")
    private fun open(source: Int): AudioRecord? = try {
        DiagStore.vizTry(source)
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) null else {
            val fmt = AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            val ar = AudioRecord.Builder().setAudioSource(source).setAudioFormat(fmt).setBufferSizeInBytes(maxOf(min * 4, RATE)).build()
            if (ar.state != AudioRecord.STATE_INITIALIZED) { ar.release(); null }
            else {
                ar.startRecording()
                if (ar.recordingState != AudioRecord.RECORDSTATE_RECORDING) { ar.release(); null } else ar
            }
        }
    } catch (e: Exception) { DiagStore.vizError(source, e.javaClass.simpleName); null }

    private fun loop() {
        var ar: AudioRecord? = null
        var label = ""
        var farSide = false
        val buf = ShortArray(RATE / 20) // 50 ms
        DiagStore.vizBegin()
        try {
            for ((src, name) in listOf(MediaRecorder.AudioSource.VOICE_DOWNLINK to "VOICE_DOWNLINK", MediaRecorder.AudioSource.VOICE_CALL to "VOICE_CALL")) {
                ar = open(src)
                if (ar != null) { label = name; farSide = true; break }
            }
            if (ar == null) { ar = open(MediaRecorder.AudioSource.VOICE_RECOGNITION); label = "VOICE_RECOGNITION (מיקרופון)" }
            if (ar == null) { ar = open(MediaRecorder.AudioSource.MIC); label = "MIC (מיקרופון)" }
            val rec = ar ?: run { post("לא הצלחתי לפתוח שום מקור שמע.", Color.RED); return }
            DiagStore.vizChosen(rec.audioSource, farSide)
            post(if (farSide) "מחובר לאודיו של הצד השני ישירות ($label)." else
                "הטלפון חוסם אודיו ישיר של הצד השני (כמו שאנדרואיד מתעד). מוצג המיקרופון: $label.\nבמיוט/באוזנייה הצד השני כנראה לא יופיע. נסה רמקול.",
                if (farSide) Color.GREEN else Color.YELLOW)
            while (running.get()) {
                val n = rec.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
                if (n <= 0) { post("הקריאה נעצרה.", Color.RED); break }
                var sum = 0.0
                for (i in 0 until n) { val v = buf[i].toDouble(); sum += v * v }
                buf.fill(0)
                val silenced = rec.activeRecordingConfiguration?.isClientSilenced == true
                val db = if (sum <= 0.0) -90.0 else 20 * log10(sqrt(sum / n) / 32768.0)
                main.post { meter.push(db, silenced) }
                DiagStore.vizLevel(db, silenced)
            }
        } finally {
            DiagStore.vizEnd()
            buf.fill(0)
            ar?.let { runCatching { it.stop() }; runCatching { it.release() } }
            running.set(false)
            main.post { startStop.text = "התחל" }
        }
    }

    private fun post(text: String, color: Int) = main.post { status.text = text; status.setTextColor(color) }

    /** Scrolling level bars: newest on the right. Red = system silenced this app's capture. */
    class LevelView(context: Context) : View(context) {
        private val levels = ArrayDeque<Pair<Double, Boolean>>()
        private val bar = Paint().apply { color = Color.rgb(0, 200, 255) }
        private val muted = Paint().apply { color = Color.RED }
        fun push(db: Double, silenced: Boolean) {
            levels.addLast(db to silenced); while (levels.size > 120) levels.removeFirst(); invalidate()
        }
        override fun onDraw(canvas: Canvas) {
            if (levels.isEmpty()) return
            val w = width.toFloat() / 120; val h = height.toFloat()
            levels.forEachIndexed { i, (db, silenced) ->
                val frac = ((db + 70.0) / 70.0).coerceIn(0.02, 1.0).toFloat()
                val x = (120 - levels.size + i) * w
                canvas.drawRect(x, h * (1 - frac), x + w * 0.8f, h, if (silenced) muted else bar)
            }
        }
    }

    companion object {
        const val RATE = 16_000
        const val INTRO = "במהלך שיחה: לחץ התחל. אם הטלפון מאפשר, יוצג האודיו של הצד השני ישירות. אחרת יוצג המיקרופון, וזה ייכתב כאן."
    }
}
