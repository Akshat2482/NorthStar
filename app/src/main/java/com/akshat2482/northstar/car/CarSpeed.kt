package com.akshat2482.northstar.car

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** Your speed, and the posted limit when known, drawn over the map on the car screen. */
class CarSpeed(context: Context) : LinearLayout(context) {
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()

    private val speed = text(34f, Color.WHITE)
    private val speedBox = LinearLayout(context)
    private val limit = text(30f, Color.BLACK)
    private val sign = LinearLayout(context)
    private var over = false

    init {
        orientation = HORIZONTAL
        gravity = Gravity.TOP
        speedBox.apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
            addView(speed)
            addView(text(11f, Color.parseColor("#9aa0a6"), bold = false).apply { text = "MPH" })
            background = card(Color.parseColor("#15181c"), Color.parseColor("#3a3f45"))
        }
        sign.apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
            addView(text(9f, Color.BLACK).apply { text = "SPEED" })
            addView(text(9f, Color.BLACK).apply { text = "LIMIT" })
            addView(limit)
            background = card(Color.WHITE, Color.BLACK)
            visibility = GONE
        }
        addView(speedBox)
        addView(sign, LayoutParams(-2, -2).apply { leftMargin = dp(8) })
        visibility = GONE
    }

    private fun text(size: Float, color: Int, bold: Boolean = true) = TextView(context).apply {
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private fun card(fill: Int, stroke: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(8).toFloat()
        setStroke(dp(1), stroke)
    }

    /** Shows [mph] (null hides the card) and the posted [limitMph] when known. */
    fun show(mph: Int?, limitMph: Int?) {
        if (mph == null) { visibility = View.GONE; return }
        visibility = View.VISIBLE
        val value = mph.toString()
        if (speed.text != value) speed.text = value
        sign.visibility = if (limitMph != null) View.VISIBLE else View.GONE
        if (limitMph != null && limit.text != limitMph.toString()) limit.text = limitMph.toString()
        val nowOver = limitMph != null && mph > limitMph
        if (nowOver != over) {
            over = nowOver
            speedBox.background = if (nowOver) card(Color.parseColor("#e82127"), Color.parseColor("#e82127"))
            else card(Color.parseColor("#15181c"), Color.parseColor("#3a3f45"))
        }
    }
}
