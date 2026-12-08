package com.fire17.livecalltx.ui

import android.content.Context
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Reminder to the owner, NOT a spoken notice and not evidence the other caller has consented. */
class Notice(context: Context) : LinearLayout(context) {
    init {
        orientation = HORIZONTAL; setPadding(20, 10, 20, 10); setBackgroundColor(0xFFFFEFCA.toInt())
        addView(TextView(context).apply {
            text = "אל תשכח לומר שהשיחה מתומללת ע״י AI"; setTextColor(0xFF604700.toInt()); textSize = 13f
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(Button(context).apply { text = "הבנתי"; setOnClickListener { this@Notice.visibility = View.GONE } })
        visibility = View.GONE
    }
    fun remind() { visibility = View.VISIBLE }
}
