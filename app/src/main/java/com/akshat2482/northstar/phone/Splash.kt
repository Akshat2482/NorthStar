package com.akshat2482.northstar.phone

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The opening animation: the three red bars slide in and glow, the name is wiped on,
 * and a status line counts through start-up. It fades out once the map is ready.
 */
class SplashView(context: Context) : View(context) {
    private val start = System.nanoTime()
    private var ready = false
    private var leaving = false
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.RED }
    private val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.TEXT
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textSize = context.dp(26).toFloat()
        letterSpacing = 0.32f
    }
    private val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.MUTED
        typeface = Typeface.MONOSPACE
        textSize = context.dp(11).toFloat()
        letterSpacing = 0.6f
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dp(1.5f).toFloat()
        strokeCap = Paint.Cap.SQUARE
    }

    init {
        setBackgroundColor(Palette.BG)
        isClickable = true // keeps touches off the app while it opens
        setLayerType(LAYER_TYPE_SOFTWARE, null) // the glow uses a blur shadow
    }

    private fun seconds() = (System.nanoTime() - start) / 1e9f
    private fun ease(x: Float) = 1f - (1f - x.coerceIn(0f, 1f)).let { it * it * it }
    private fun span(t: Float, from: Float, length: Float) = ((t - from) / length).coerceIn(0f, 1f)

    /** Call when the map has loaded; the animation finishes its beat, then fades away. */
    fun ready() { ready = true }

    override fun onDraw(canvas: Canvas) {
        val t = seconds()
        val w = width.toFloat()
        val h = height.toFloat()
        val d = context.dp(1).toFloat()
        val cx = w / 2
        val cy = h / 2 - 28 * d

        // Corner brackets frame the screen like a HUD.
        val frame = ease(span(t, 0.05f, 0.6f))
        line.color = Color.argb((90 * frame).toInt(), 255, 255, 255)
        val inset = 24 * d
        val arm = 26 * d * frame
        for (sx in listOf(-1f, 1f)) for (sy in listOf(-1f, 1f)) {
            val x = if (sx < 0) inset else w - inset
            val y = if (sy < 0) inset + 24 * d else h - inset - 24 * d
            canvas.drawLine(x, y, x - sx * arm, y, line) // arms point inward
            canvas.drawLine(x, y, x, y - sy * arm, line)
        }

        // The three bars slide in from the left, one after another, then pulse.
        val scale = 3.4f * d
        val pulse = if (t > 1f) 0.55f + 0.45f * sin((t - 1f) * 3.2f) else 1f
        canvas.save()
        // The skew pushes the bars left as they go down; this offset puts the visible shape in the middle.
        canvas.translate(cx - 5 * scale, cy - 10.5f * scale)
        canvas.skew(-0.42f, 0f)
        floatArrayOf(10f, 19f, 14f).forEachIndexed { i, tall ->
            val p = ease(span(t, 0.25f + 0.13f * i, 0.55f))
            bar.alpha = (255 * p).toInt()
            bar.setShadowLayer(26 * d * p * pulse, 0f, 0f, Palette.RED)
            val left = i * 7 * scale - (1 - p) * 140 * d
            val top = (21 - tall) / 2 * scale
            canvas.drawRoundRect(left, top, left + 4 * scale, top + tall * scale, 2 * scale, 2 * scale, bar)
        }
        canvas.restore()

        // A line grows out from the middle under the mark.
        val ruleY = cy + 52 * d
        val grow = ease(span(t, 0.9f, 0.5f))
        line.color = Color.argb((200 * grow).toInt(), 232, 33, 39)
        canvas.drawLine(cx - 90 * d * grow, ruleY, cx + 90 * d * grow, ruleY, line)

        // The name wipes on from the left.
        val name = "NORTHSTAR"
        val nameWidth = title.measureText(name)
        val wipe = ease(span(t, 1.05f, 0.7f))
        val nameY = ruleY + 46 * d
        canvas.save()
        canvas.clipRect(cx - nameWidth / 2 - 4 * d, 0f, cx - nameWidth / 2 + nameWidth * wipe, h)
        canvas.drawText(name, cx - nameWidth / 2, nameY, title)
        canvas.restore()
        val driveAlpha = ease(span(t, 1.5f, 0.5f))
        sub.alpha = (255 * driveAlpha).toInt()
        val drive = "D R I V E"
        canvas.drawText(drive, cx - sub.measureText(drive) / 2, nameY + 24 * d, sub)

        // Status line and progress bar at the bottom.
        val status = when {
            t < 0.9f -> "STARTING"
            t < 1.5f -> "LOADING MAP"
            !ready -> "CONNECTING"
            else -> "READY"
        }
        sub.alpha = (200 * ease(span(t, 0.5f, 0.4f))).toInt()
        val blink = if ((t * 2.5f).toInt() % 2 == 0 || ready) "  ●" else "   "
        val label = status + blink
        canvas.drawText(label, cx - sub.measureText(label) / 2, h - 86 * d, sub)
        val barWidth = 170 * d
        val barY = h - 64 * d
        line.color = Color.argb(40, 255, 255, 255)
        canvas.drawLine(cx - barWidth / 2, barY, cx + barWidth / 2, barY, line)
        line.color = Palette.RED
        val fill = if (ready) 1f else min(0.92f, t / 2.6f)
        canvas.drawLine(cx - barWidth / 2, barY, cx - barWidth / 2 + barWidth * max(fill, ease(span(t, 0f, 2.2f)) * 0.9f), barY, line)

        // Leave once the map is up and the intro has had its moment.
        if (!leaving && ((ready && t > 2.3f) || t > 7f)) {
            leaving = true
            animate().alpha(0f).setDuration(450).withEndAction { (parent as? ViewGroup)?.removeView(this) }.start()
        }
        postInvalidateOnAnimation()
    }
}
