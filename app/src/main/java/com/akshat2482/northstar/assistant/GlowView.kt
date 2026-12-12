package com.akshat2482.northstar.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.sin

/** A glowing red and black border on all four sides that flows and swells with your voice. */
class GlowView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val matrix = Matrix()
    private val box = RectF()
    private var sweep: SweepGradient? = null
    private var shown = 0f
    private var spin = 0f
    private var lastTime = 0L
    private val d = resources.displayMetrics.density

    init { isClickable = false; isFocusable = false }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        // Siri's colours, red included, flowing round the screen.
        sweep = SweepGradient(
            w / 2f, h / 2f,
            intArrayOf(
                Color.parseColor("#ff375f"), Color.parseColor("#ff9f0a"), Color.parseColor("#ff375f"),
                Color.parseColor("#bf5af2"), Color.parseColor("#0a84ff"), Color.parseColor("#64d2ff"),
                Color.parseColor("#bf5af2"), Color.parseColor("#ff375f"),
            ),
            null,
        )
    }

    private fun red(alpha: Float) = Color.argb((alpha * 255).toInt().coerceIn(0, 255), 255, 36, 52)
    private fun deep(alpha: Float) = Color.argb((alpha * 255).toInt().coerceIn(0, 255), 150, 0, 22)

    /** One edge: a gradient from the edge inward, black underneath then red on top. */
    private fun edge(canvas: Canvas, side: Int, size: Float, strength: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        val x0: Float; val y0: Float; val x1: Float; val y1: Float
        when (side) {
            0 -> { x0 = 0f; y0 = 0f; x1 = 0f; y1 = size }          // top
            1 -> { x0 = 0f; y0 = h; x1 = 0f; y1 = h - size }       // bottom
            2 -> { x0 = 0f; y0 = 0f; x1 = size; y1 = 0f }          // left
            else -> { x0 = w; y0 = 0f; x1 = w - size; y1 = 0f }    // right
        }
        // Black shade first so the red stands out, then the red glow.
        paint.shader = LinearGradient(x0, y0, x1, y1, Color.argb((strength * 150).toInt(), 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = LinearGradient(
            x0, y0, x1, y1,
            intArrayOf(red(strength), deep(strength * 0.55f), deep(0f)),
            floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, paint)
    }

    override fun onDraw(canvas: Canvas) {
        val now = System.nanoTime()
        val dt = if (lastTime == 0L) 0.016f else ((now - lastTime) / 1e9f).coerceAtMost(0.05f)
        lastTime = now
        val state = Assistant.state
        val t = now / 1e9f
        val target = when (state) {
            Assistant.State.LISTENING -> 0.3f + Assistant.level * 0.7f
            Assistant.State.THINKING -> 0.5f + 0.2f * sin(t * 4.5f)
            Assistant.State.SPEAKING -> 0.55f + 0.2f * sin(t * 3f)
            Assistant.State.IDLE -> 0f
        }
        shown += (target - shown) * (if (target > shown) 0.3f else 0.03f)
        spin = (spin + dt * (70f + shown * 260f)) % 360f
        if (shown < 0.01f && state == Assistant.State.IDLE) { lastTime = 0L; return }

        // Dim the map a little so the glow and the words stand out, but keep it clearly visible.
        canvas.drawColor(Color.argb((shown * 100).toInt().coerceIn(0, 100), 0, 0, 0))

        val arc = sweep ?: return
        matrix.setRotate(spin, width / 2f, height / 2f)
        arc.setLocalMatrix(matrix)
        rim.shader = arc
        val reach = (30f + shown * 70f) * d
        val layers = 18
        for (i in 0 until layers) {
            val f = i / (layers - 1f)
            rim.strokeWidth = (3f * d) + f * reach * 0.7f
            val inset = f * reach * 0.55f + rim.strokeWidth / 2
            rim.alpha = ((1f - f) * (1f - f) * 255f * (0.4f + shown * 0.6f)).toInt().coerceIn(0, 255)
            box.set(inset, inset, width - inset, height - inset)
            canvas.drawRoundRect(box, 26f * d / 2.6f, 26f * d / 2.6f, rim)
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
            textSize = 22f
            gravity = Gravity.CENTER
            maxLines = 4
            setShadowLayer(8f * density, 0f, 2f * density, Color.BLACK)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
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

    private var shownText = ""

    private fun refresh() {
        val active = Assistant.state != Assistant.State.IDLE
        val text = Assistant.caption
        if (active && text.isNotBlank()) {
            shownText = text
            caption.text = text
            caption.animate().cancel()
            caption.alpha = 1f
            caption.visibility = VISIBLE
        } else if (!active && caption.visibility == VISIBLE && caption.alpha > 0f) {
            // Fade the words out slowly along with the glow instead of cutting them off.
            caption.animate().alpha(0f).setDuration(1600).withEndAction { caption.visibility = GONE }.start()
        }
        val confirm = active && Assistant.confirming
        yes.visibility = if (confirm) VISIBLE else GONE
        no.visibility = if (confirm) VISIBLE else GONE
        glow.invalidate()
    }
}
