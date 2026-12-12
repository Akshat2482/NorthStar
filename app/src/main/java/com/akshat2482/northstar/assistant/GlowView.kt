package com.akshat2482.northstar.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.sin

/** A glowing red and black border that moves with your voice, like the old Siri. */
class GlowView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val matrix = Matrix()
    private val box = RectF()
    private var shader: SweepGradient? = null
    private var shown = 0f
    private var spin = 0f
    private var lastTime = 0L

    init { isClickable = false; isFocusable = false }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        shader = SweepGradient(
            w / 2f, h / 2f,
            intArrayOf(
                Color.parseColor("#ff1f2b"), Color.parseColor("#4a0006"), Color.BLACK,
                Color.parseColor("#ff3b30"), Color.parseColor("#7a000a"), Color.BLACK, Color.parseColor("#ff1f2b"),
            ),
            floatArrayOf(0f, 0.18f, 0.33f, 0.5f, 0.68f, 0.84f, 1f),
        )
    }

    override fun onDraw(canvas: Canvas) {
        val now = System.nanoTime()
        val dt = if (lastTime == 0L) 0.016f else ((now - lastTime) / 1e9f).coerceAtMost(0.05f)
        lastTime = now
        val state = Assistant.state
        val t = now / 1e9f
        val target = when (state) {
            Assistant.State.LISTENING -> 0.35f + Assistant.level * 0.65f
            Assistant.State.THINKING -> 0.45f + 0.25f * sin(t * 5f)
            Assistant.State.SPEAKING -> 0.5f + 0.2f * sin(t * 3f)
            Assistant.State.IDLE -> 0f
        }
        shown += (target - shown) * (if (target > shown) 0.35f else 0.12f)
        spin = (spin + dt * (60f + shown * 220f)) % 360f
        if (shown < 0.01f && state == Assistant.State.IDLE) { lastTime = 0L; return }

        val sweep = shader ?: return
        matrix.setRotate(spin, width / 2f, height / 2f)
        sweep.setLocalMatrix(matrix)
        paint.shader = sweep
        val reach = (14f + shown * 46f) * resources.displayMetrics.density / 2.6f
        val layers = if (com.akshat2482.northstar.Perf.lite) 6 else 14
        for (i in 0 until layers) {
            val f = i / (layers - 1f)
            val inset = f * reach
            paint.strokeWidth = (3f + f * reach * 0.55f) * resources.displayMetrics.density / 2.6f
            paint.alpha = ((1f - f) * (1f - f) * 235f * (0.35f + shown * 0.65f)).toInt().coerceIn(0, 255)
            box.set(inset, inset, width - inset, height - inset)
            canvas.drawRoundRect(box, 28f, 28f, paint)
        }
        postInvalidateOnAnimation()
    }
}

/** The glow plus a caption of what it heard or is saying, and yes / no buttons for confirmations. */
class AssistantOverlay(context: Context) : FrameLayout(context), Assistant.Listener {
    private val glow = GlowView(context)
    private val caption = TextView(context)
    private val yes = TextView(context)
    private val no = TextView(context)
    private val density = resources.displayMetrics.density

    init {
        isClickable = false
        addView(glow, LayoutParams(-1, -1))
        fun pill(view: TextView, text: String, fill: String) {
            view.text = text
            view.setTextColor(Color.WHITE)
            view.textSize = 16f
            view.typeface = android.graphics.Typeface.DEFAULT_BOLD
            view.gravity = Gravity.CENTER
            view.setPadding((22 * density).toInt(), (10 * density).toInt(), (22 * density).toInt(), (10 * density).toInt())
            view.background = GradientDrawable().apply { setColor(Color.parseColor(fill)); cornerRadius = 30 * density }
        }
        caption.apply {
            setTextColor(Color.WHITE)
            textSize = 17f
            gravity = Gravity.CENTER
            maxLines = 3
            setPadding((20 * density).toInt(), (12 * density).toInt(), (20 * density).toInt(), (12 * density).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#e6000000")); cornerRadius = 22 * density
                setStroke((1.5f * density).toInt(), Color.parseColor("#ff2a35"))
            }
        }
        pill(yes, "Yes", "#e82127")
        pill(no, "No", "#2a2e33")
        yes.setOnClickListener { Assistant.answer(true) }
        no.setOnClickListener { Assistant.answer(false) }
        val bottom = (46 * density).toInt()
        addView(caption, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = bottom + (58 * density).toInt(); leftMargin = (60 * density).toInt(); rightMargin = (60 * density).toInt()
        })
        addView(yes, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = bottom; rightMargin = (110 * density).toInt() })
        addView(no, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = bottom; leftMargin = (110 * density).toInt() })
        refresh()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Assistant.addListener(this)
        refresh()
    }

    override fun onDetachedFromWindow() {
        Assistant.removeListener(this)
        super.onDetachedFromWindow()
    }

    override fun onAssistantChanged() { post { refresh() } }

    private fun refresh() {
        val active = Assistant.state != Assistant.State.IDLE
        val text = Assistant.caption
        caption.text = text
        caption.visibility = if (active && text.isNotBlank()) VISIBLE else GONE
        val confirm = active && Assistant.confirming
        yes.visibility = if (confirm) VISIBLE else GONE
        no.visibility = if (confirm) VISIBLE else GONE
        glow.invalidate()
    }
}
