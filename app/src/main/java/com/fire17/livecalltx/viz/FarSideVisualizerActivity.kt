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
import com.fire17.livecalltx.shizu.Attribution
import com.fire17.livecalltx.shizu.services.shell.ShellPolicy
import com.fire17.livecalltx.shizu.tap.CallAudioTap
import com.fire17.livecalltx.shizu.tap.LevelMeter
import com.fire17.livecalltx.shizu.tap.PcmFrames
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Local-only live level visualizer. No network, no files, no logs: PCM is reduced to one RMS level per
 * 50 ms block and dropped.
 *
 * v0.2.0, path 1 (GREEN): the Shizuku shell capture ported from ShizuCallRecorder (GPLv3+, see LICENSE/NOTICE).
 * VOICE_UPLINK (me) and VOICE_DOWNLINK (far side) arrive as SEPARATE streams and get separate meters.
 * v0.2.1: app calls (WhatsApp etc., detected by the VoIP audio mode like upstream) use upstream's VoIP plan instead:
 * VOICE_COMMUNICATION (me) + playback capture (far side). The detected kind is shown in Hebrew.
 * Path 2 (YELLOW, unchanged from v0.1.6): a plain app. Tries VOICE_DOWNLINK / VOICE_CALL (system-only, expected to
 * be refused), then the microphone, and SAYS SO. It never claims a mic level is the far side.
 */
class FarSideVisualizerActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val running = AtomicBoolean(false)
    private var worker: Thread? = null
    private var shizuJob: Job? = null
    @Volatile private var session: CallAudioTap.Session? = null
    /** True while the Shizuku path delivers DOWNLINK frames: both meters (far side + me) are shown. */
    @Volatile private var twoSides = false
    /** The kind of call detected for the running Shizuku session (null before detection / app path). */
    @Volatile private var choice: CallAudioTap.Choice? = null
    private lateinit var meter: LevelView
    private lateinit var meMeter: LevelView
    private lateinit var farTitle: TextView
    private lateinit var meTitle: TextView
    private lateinit var shizukuLine: TextView
    private lateinit var callKindLine: TextView
    private lateinit var status: TextView
    private lateinit var startStop: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK); setPadding(24, 32, 24, 24) }
        root.addView(TextView(this).apply { text = "ויזואלייזר — הצד השני"; textSize = 22f; setTextColor(Color.WHITE) })
        shizukuLine = TextView(this).apply { textSize = 14f; setTextColor(Color.LTGRAY); text = "Shizuku: בודק…" }
        root.addView(shizukuLine)
        callKindLine = TextView(this).apply { textSize = 14f; setTextColor(Color.LTGRAY); text = "" }
        root.addView(callKindLine)
        status = TextView(this).apply { textSize = 15f; setTextColor(Color.LTGRAY); setPadding(0, 16, 0, 16); text = INTRO }
        root.addView(status)
        farTitle = TextView(this).apply { textSize = 14f; setTextColor(Color.WHITE); text = FAR_LABEL }
        root.addView(farTitle)
        meter = LevelView(this)
        root.addView(meter, LinearLayout.LayoutParams(-1, 0, 1f))
        meTitle = TextView(this).apply { textSize = 14f; setTextColor(Color.WHITE); text = ME_LABEL; visibility = View.GONE }
        root.addView(meTitle)
        meMeter = LevelView(this, Color.rgb(120, 220, 120)).apply { visibility = View.GONE }
        root.addView(meMeter, LinearLayout.LayoutParams(-1, 0, 1f))
        startStop = Button(this).apply { text = "התחל"; setOnClickListener { if (running.get()) stop() else start() } }
        root.addView(startStop)
        root.addView(TextView(this).apply {
            text = "שום שמע לא נשמר ולא נשלח. רק עוצמה מוצגת על המסך."; textSize = 12f; setTextColor(Color.GRAY)
        })
        root.addView(TextView(this).apply { text = Attribution.UI_TEXT; textSize = 10f; setTextColor(Color.GRAY); setPadding(0, 8, 0, 0) })
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        scope.launch { showShizuku(CallAudioTap.shizukuStateWaiting(this@FarSideVisualizerActivity)) }
    }

    private fun showShizuku(state: CallAudioTap.ShizukuState) {
        shizukuLine.text = "Shizuku: " + shizukuText(state)
        shizukuLine.setTextColor(if (state == CallAudioTap.ShizukuState.CONNECTED) Color.GREEN else Color.LTGRAY)
    }

    private fun start() {
        if (!ReleaseGate.LOCAL_CALIBRATION_ENABLED) return
        if (!running.compareAndSet(false, true)) return
        startStop.text = "עצור"
        DiagStore.vizBegin()
        twoSides = false
        choice = null
        callKindLine.text = ""
        shizuJob = scope.launch {
            val state = CallAudioTap.shizukuStateWaiting(this@FarSideVisualizerActivity)
            showShizuku(state)
            DiagStore.vizShizuku(state.name)
            if (!running.get()) return@launch
            if (state == CallAudioTap.ShizukuState.NOT_INSTALLED || state == CallAudioTap.ShizukuState.NOT_RUNNING) {
                startFallback(); return@launch
            }
            // CONNECTED, or PERMISSION_NEEDED: binding asks Shizuku for the permission (its own dialog).
            val picked = try { CallAudioTap.choosePlan(this@FarSideVisualizerActivity) } catch (e: Exception) { null }
            if (picked == null) { DiagStore.vizShizukuEnd("PLAN_FAILED"); startFallback(); return@launch }
            choice = picked
            DiagStore.vizCall(picked.shape.callKind, picked.shape.name)
            callKindLine.text = callKindText(picked.shape)
            val (meSrc, farSrc) = sources(picked.shape)
            DiagStore.vizTry(meSrc)
            DiagStore.vizTry(farSrc)
            try {
                session = CallAudioTap.start(this@FarSideVisualizerActivity, ShizuListener(meSrc, farSrc), picked)
                showShizuku(CallAudioTap.shizukuState(this@FarSideVisualizerActivity))
                DiagStore.vizPath(PATH_SHIZUKU)
                post("מתחבר לשמע השיחה דרך Shizuku…", Color.LTGRAY)
                if (!running.get()) session?.stop()
            } catch (e: Exception) {
                DiagStore.vizError(meSrc, e.javaClass.simpleName)
                DiagStore.vizError(farSrc, e.javaClass.simpleName)
                DiagStore.vizShizukuEnd(if (e is SecurityException) "PERMISSION_DENIED" else "START_FAILED")
                showShizuku(CallAudioTap.shizukuState(this@FarSideVisualizerActivity))
                startFallback()
            }
        }
    }

    /** Receives each side's frames on the pipe reader thread; reduces them to levels (other consumers get the same frame). */
    private inner class ShizuListener(private val meSrc: Int, private val farSrc: Int) : CallAudioTap.Listener {
        private val meters = HashMap<Int, LevelMeter>()
        private val seen = HashSet<Int>()

        override fun onFrame(frame: PcmFrames.Frame) {
            val side = frame.side
            if (seen.add(side)) firstFrame(side)
            meters.getOrPut(side) { LevelMeter() }.feed(frame.samples, frame.clientSilenced) { rms, silenced ->
                val db = DiagStore.db(rms)
                val source = if (side == PcmFrames.SIDE_FAR) farSrc else meSrc
                DiagStore.vizSourceLevel(source, db, silenced)
                if (side == PcmFrames.SIDE_FAR) DiagStore.vizLevel(db, silenced)
                main.post { (if (side == PcmFrames.SIDE_FAR) meter else meMeter).push(db, silenced) }
            }
        }

        private fun firstFrame(side: Int) {
            if (side == PcmFrames.SIDE_FAR) {
                DiagStore.vizOpened(farSrc)
                DiagStore.vizChosen(farSrc, true)
                twoSides = true
                post("מחובר לאודיו של הצד השני ישירות (${DiagStore.sourceLabel(farSrc)} דרך Shizuku). הצד שלי: ${DiagStore.sourceLabel(meSrc)}.", Color.GREEN)
            } else {
                DiagStore.vizOpened(meSrc)
            }
        }

        override fun onEnded(reason: String) {
            DiagStore.vizShizukuEnd(reason)
            DiagStore.vizEnd()
            session = null
            twoSides = false
            if (reason != CallAudioTap.END_STOPPED) post(endText(reason), Color.RED)
            running.set(false)
            main.post { startStop.text = "התחל" }
        }
    }

    private fun startFallback() {
        if (!running.get()) return
        DiagStore.vizPath(PATH_APP)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            running.set(false); startStop.text = "התחל"
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7); return
        }
        worker = Thread({ loop() }, "lctx-viz").also { it.start() }
    }

    private fun stop() {
        running.set(false)
        shizuJob?.cancel()
        session?.stop()
        worker?.interrupt()
        startStop.text = "התחל"
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == 7 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            if (running.compareAndSet(false, true)) { startStop.text = "עצור"; startFallback() }
        } else status.text = "צריך הרשאת מיקרופון כדי להציג עוצמה."
    }

    override fun onPause() { stop(); super.onPause() }

    override fun onDestroy() { stop(); scope.cancel(); super.onDestroy() }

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

    /** Path 2: the plain-app capture (unchanged from v0.1.6). */
    private fun loop() {
        var ar: AudioRecord? = null
        var label = ""
        var farSide = false
        val buf = ShortArray(RATE / 20) // 50 ms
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
                DiagStore.vizSourceLevel(rec.audioSource, db, silenced)
            }
        } finally {
            DiagStore.vizEnd()
            buf.fill(0)
            ar?.let { runCatching { it.stop() }; runCatching { it.release() } }
            running.set(false)
            main.post { startStop.text = "התחל" }
        }
    }

    private fun post(text: String, color: Int) = main.post {
        status.text = text; status.setTextColor(color)
        val both = twoSides
        meTitle.visibility = if (both) View.VISIBLE else View.GONE
        meMeter.visibility = if (both) View.VISIBLE else View.GONE
    }

    /** Scrolling level bars: newest on the right. Red = system silenced this capture. */
    class LevelView(context: Context, barColor: Int = Color.rgb(0, 200, 255)) : View(context) {
        private val levels = ArrayDeque<Pair<Double, Boolean>>()
        private val bar = Paint().apply { color = barColor }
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
        const val INTRO = "במהלך שיחה: לחץ התחל. אם Shizuku פועל, יוצגו שני מדים נפרדים: הצד השני ואני. אחרת יוצג המיקרופון, וזה ייכתב כאן."
        const val FAR_LABEL = "הצד השני"
        const val ME_LABEL = "אני"
        const val PATH_SHIZUKU = "SHIZUKU_SHELL"
        const val PATH_APP = "APP_FALLBACK"

        /** Shizuku state, in plain Hebrew. */
        fun shizukuText(state: CallAudioTap.ShizukuState): String = when (state) {
            CallAudioTap.ShizukuState.NOT_INSTALLED -> "לא מותקן"
            CallAudioTap.ShizukuState.NOT_RUNNING -> "מותקן אבל לא פועל"
            CallAudioTap.ShizukuState.PERMISSION_NEEDED -> "צריך אישור"
            CallAudioTap.ShizukuState.CONNECTED -> "מחובר"
        }

        /** The detected call kind, in plain Hebrew. */
        fun callKindText(shape: ShellPolicy.Shape): String = when (shape) {
            ShellPolicy.Shape.UPLINK_DOWNLINK -> "סוג שיחה: שיחה רגילה"
            ShellPolicy.Shape.VOICE_COMMUNICATION_PLAYBACK -> "סוג שיחה: שיחת אפליקציה (וואטסאפ וכו')"
        }

        /** (me, far side) source ids for DiagStore. */
        fun sources(shape: ShellPolicy.Shape): Pair<Int, Int> = when (shape) {
            ShellPolicy.Shape.UPLINK_DOWNLINK -> MediaRecorder.AudioSource.VOICE_UPLINK to MediaRecorder.AudioSource.VOICE_DOWNLINK
            ShellPolicy.Shape.VOICE_COMMUNICATION_PLAYBACK -> MediaRecorder.AudioSource.VOICE_COMMUNICATION to DiagStore.SOURCE_PLAYBACK
        }

        fun endText(reason: String): String = when (reason) {
            "NOT_IN_VOIP_CALL" -> "Shizuku: אין שיחת אפליקציה פעילה, לא נפתח שמע."
            "VOIP_CALL_ENDED" -> "שיחת האפליקציה הסתיימה. השמע נעצר."
            "AUDIO_MODE_UNREADABLE" -> "Shizuku: לא ניתן לקרוא את מצב השמע, השמע נעצר."
            "CAPTURE_IS_SILENT" -> "Shizuku: שני המקורות שקטים כבר 25 שניות. האם יש שיחה פעילה?"
            "CAPTURE_START_FAILED" -> "Shizuku: פתיחת שמע השיחה נכשלה."
            "CAPTURE_READ_FAILED" -> "Shizuku: קריאת שמע השיחה נכשלה."
            CallAudioTap.END_BINDER_DIED -> "Shizuku נעצר."
            else -> "שמע השיחה נעצר."
        }
    }
}
