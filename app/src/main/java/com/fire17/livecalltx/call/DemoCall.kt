package com.fire17.livecalltx.call

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.fire17.livecalltx.shield.CallContext
import com.fire17.livecalltx.shield.CallContext.Direction
import com.fire17.livecalltx.shield.Shield
import com.fire17.livecalltx.shizu.tap.PcmFrames
import com.fire17.livecalltx.stt.TranscriptEvent

/**
 * v0.4.0 (Settings → הדגמה): an INVENTED scam call played through the real pipeline: word-by-word partial turns and
 * then a final turn per line → CallScreenState (the same feed real calls use) → Shield (L0) → the call screen.
 * No microphone, no network, nothing saved. Every word below is made up for the demo.
 * A real call starting (CallScreenState.begin without demo) silently cancels the demo.
 */
object DemoCall {
    private val handler = Handler(Looper.getMainLooper())

    /** The invented caller: an unknown, incoming number. */
    val CALLER = CallContext.of(Direction.INCOMING, "+972-3-555-0142", null, contactsReadable = true)

    /** (side, line): a fake "bank fraud department" asks for the SMS code; I almost read it out. */
    val SCRIPT: List<Pair<Int, String>> = listOf(
        PcmFrames.SIDE_ME to "הלו?",
        PcmFrames.SIDE_FAR to "שלום, מדברים ממחלקת ההונאות של הבנק. זיהינו פעילות חשודה בחשבון שלך.",
        PcmFrames.SIDE_ME to "מה? איזו פעילות?",
        PcmFrames.SIDE_FAR to "מישהו ניסה למשוך שמונת אלפים שקל מהחשבון. אנחנו צריכים לחסום את זה עכשיו, לפני שזה עובר.",
        PcmFrames.SIDE_ME to "אוי, אז מה לעשות?",
        PcmFrames.SIDE_FAR to "שלחנו לך עכשיו הודעה עם קוד אימות. תקריא לי את הקוד כדי שנבטל את העסקה.",
        PcmFrames.SIDE_FAR to "וזה דחוף, ואל תספר על זה לאף אחד, גם לא לסניף. זה בירור פנימי.",
        PcmFrames.SIDE_ME to "רגע, אני רואה את ההודעה. הקוד הוא 4 8 2 9 1 7",
        PcmFrames.SIDE_FAR to "מצוין. עכשיו תגיד לי גם את שלוש הספרות בגב הכרטיס.",
    )

    @Volatile var running = false; private set

    fun start(ctx: Context) {
        stop()
        Shield.ensure(ctx.applicationContext)
        running = true
        CallScreenState.begin(CallScreenState.Kind.CELLULAR, demo = true, context = CALLER)
        var delay = 900L
        SCRIPT.forEachIndexed { i, (side, line) ->
            val id = "demo-$i"
            val words = line.split(' ')
            var acc = ""
            words.forEach { w ->
                acc = if (acc.isEmpty()) w else "$acc $w"
                val partial = acc
                post(delay) { CallScreenState.turn(side, TranscriptEvent.Turn(id, partial, false, 0L)) }
                delay += 170
            }
            post(delay) { CallScreenState.turn(side, TranscriptEvent.Turn(id, line, true, 0L)) }
            delay += if (side == PcmFrames.SIDE_FAR) 1300 else 900
        }
    }

    private fun post(at: Long, f: () -> Unit) = handler.postDelayed({ if (running && CallScreenState.demo) f() else running = false }, at)

    /** Stop button / leaving the demo: forget it all, back to the calm idle screen. */
    fun stop() {
        handler.removeCallbacksAndMessages(null)
        if (running && CallScreenState.demo) CallScreenState.clear()
        running = false
    }
}
