package com.akshat2482.northstar.car

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.akshat2482.northstar.core.Lane
import com.akshat2482.northstar.phone.LaneStrip

/**
 * Top right of the car map: your speed in a white box and, beside it, the posted limit on a
 * road-sign style plate. Only the speed digits change colour: blue just over the limit,
 * red once you are 5 mph or more over.
 */
class CarSpeed(context: Context) : LinearLayout(context) {
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()

    private val speed = text(34f, Color.BLACK)
    private val speedBox = LinearLayout(context)
    private val limit = text(40f, Color.BLACK)
    private val sign = LinearLayout(context)
    private var digitColor = Color.BLACK

    init {
        orientation = HORIZONTAL
        gravity = Gravity.TOP
        speedBox.apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            gravity = Gravity.CENTER
            minimumWidth = dp(72)
            minimumHeight = dp(84)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(speed)
            addView(text(11f, Color.parseColor("#5f6368")).apply { text = "MPH" })
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(2), Color.parseColor("#d0d3d6"))
            }
        }
        sign.apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            minimumWidth = dp(72)
            minimumHeight = dp(84)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(text(11f, Color.BLACK).apply { text = "SPEED" })
            addView(text(11f, Color.BLACK).apply { text = "LIMIT" })
            addView(limit, LayoutParams(-2, -2).apply { topMargin = dp(2) })
            background = signPlate()
            visibility = GONE
        }
        addView(speedBox)
        addView(sign, LayoutParams(-2, -2).apply { leftMargin = -dp(1) })
        visibility = GONE
    }

    /** A white plate with a thick black border and a thin black line inside it, like a real sign. */
    private fun signPlate(): LayerDrawable {
        val outer = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(8).toFloat()
            setStroke(dp(3), Color.BLACK)
        }
        val inner = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadius = dp(5).toFloat()
            setStroke(dp(1), Color.BLACK)
        }
        return LayerDrawable(arrayOf(outer, inner)).apply { setLayerInset(1, dp(5), dp(5), dp(5), dp(5)) }
    }

    private fun text(size: Float, color: Int) = TextView(context).apply {
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
    }

    /** Shows [mph] (null hides everything) and the posted [limitMph] when known. */
    fun show(mph: Int?, limitMph: Int?) {
        if (mph == null) { visibility = View.GONE; return }
        visibility = View.VISIBLE
        val value = mph.toString()
        if (speed.text != value) speed.text = value
        sign.visibility = if (limitMph != null) View.VISIBLE else View.GONE
        if (limitMph != null && limit.text != limitMph.toString()) limit.text = limitMph.toString()
        val over = if (limitMph != null) mph - limitMph else 0
        val color = when {
            over >= 5 -> Color.parseColor("#d93025") // red
            over >= 1 -> Color.parseColor("#1a73e8") // blue
            else -> Color.BLACK
        }
        if (color != digitColor) {
            digitColor = color
            speed.setTextColor(color)
        }
    }
}

/** Top left of the car map: lane arrows, shown only when the map can't draw the lanes itself. */
class CarLanes(context: Context) : FrameLayout(context) {
    private val density = context.resources.displayMetrics.density
    private val strip = LaneStrip(context)
    private var count = 0

    init {
        val pad = (10 * density).toInt()
        setPadding(pad, pad / 2, pad, pad / 2)
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#15181c"))
            cornerRadius = 10 * density
            setStroke((1 * density).toInt(), Color.parseColor("#3a3f45"))
        }
        addView(strip, LayoutParams(-1, -2))
        visibility = GONE
    }

    fun show(lanes: List<Lane>) {
        if (lanes.isEmpty()) { visibility = GONE; return }
        visibility = VISIBLE
        strip.set(lanes)
        if (lanes.size != count) {
            count = lanes.size
            val width = (lanes.size * 42 * density).toInt() + paddingLeft + paddingRight
            layoutParams = (layoutParams as? FrameLayout.LayoutParams)?.also { it.width = width } ?: layoutParams
        }
    }
}
