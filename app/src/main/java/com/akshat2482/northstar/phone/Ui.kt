package com.akshat2482.northstar.phone

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.PathParser
import com.akshat2482.northstar.core.Lane

/** Colours and small view builders mirroring map.css. CSS px map to dp. */
object Palette {
    val BG = color("#090b0e")
    val BAR = color("#0b0d10")
    val SURFACE = color("#f50f1216")
    val TEXT = color("#f5f6f7")
    val MUTED = color("#8d939a")
    val SOFT = color("#a6abb0")
    val LINE = color("#17ffffff")
    val BORDER = color("#30343a")
    val RED = color("#e82127")
    val GREEN = color("#71bf94")
    fun color(hex: String): Int = Color.parseColor(hex)
}

/** The page's inline SVG icons, 24x24 stroke paths. */
object Icons {
    private fun circle(cx: Float, cy: Float, r: Float) =
        "M ${cx - r} $cy a $r $r 0 1 0 ${r * 2} 0 a $r $r 0 1 0 ${-r * 2} 0"

    val SEARCH = circle(10.8f, 10.8f, 6.8f) + " M16 16l5 5"
    val FULLSCREEN = "M8 4H4v4M16 4h4v4M20 16v4h-4M4 16v4h4"
    val LOCATE = circle(12f, 12f, 3f) + " M12 2v3m0 14v3M2 12h3m14 0h3 " + circle(12f, 12f, 8f)
    val PLUS = "M12 5v14M5 12h14"
    val MINUS = "M5 12h14"
    val ROTATE_LEFT = "M4 8V4m0 4h4m-4 0a8 8 0 1 1-1 8"
    val ROTATE_RIGHT = "M20 8V4m0 4h-4m4 0a8 8 0 1 0 1 8"
    val CAR = "M3 14l2-6a2 2 0 0 1 2-1.5h10A2 2 0 0 1 19 8l2 6M3 14h18v4H3zM6 18v2M18 18v2"
    val TILT = "M3 9l9-5 9 5-9 5-9-5ZM3 14l9 5 9-5"
    val SOUND = "M4 10v4h4l5 4V6l-5 4H4ZM17 9a5 5 0 0 1 0 6m2-9a9 9 0 0 1 0 12"
    val MIC = "M12 3a3 3 0 0 0-3 3v6a3 3 0 0 0 6 0V6a3 3 0 0 0-3-3ZM6 11a6 6 0 0 0 12 0M12 17v4M9 21h6"
    val PLAN = "M4 5h16M4 12h11M4 19h7"
}

fun Context.dp(value: Number): Int = (value.toFloat() * resources.displayMetrics.density + 0.5f).toInt()

class IconView(context: Context, data: String, color: Int, private val size: Int = 18) : View(context) {
    private val path = PathParser.createPathFromPathData(data)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        this.color = color
    }

    fun tint(color: Int) { paint.color = color; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val scale = context.dp(size) / 24f
        canvas.translate((width - 24 * scale) / 2, (height - 24 * scale) / 2)
        canvas.scale(scale, scale)
        canvas.drawPath(path, paint)
    }
}

private fun laneAngle(indication: String) = when (indication) {
    "straight" -> 0f
    "slight left" -> -40f
    "slight right" -> 40f
    "left" -> -90f
    "right" -> 90f
    "sharp left" -> -135f
    "sharp right" -> 135f
    else -> null
}

/** One lane arrow, as a stroked path in a box [h] tall centred on [cx]; [unit] is about 1dp. */
fun laneArrowPath(mark: String, cx: Float, h: Float, unit: Float): Path {
    val base = h * 0.88f
    val bend = h * 0.52f
    val reach = h * 0.4f
    val path = Path()
    val tipX: Float
    val tipY: Float
    val heading: Float // direction the arrowhead points, degrees clockwise from up
    if (mark == "uturn") {
        val side = 7 * unit
        path.moveTo(cx + side, base); path.lineTo(cx + side, h * 0.3f); path.lineTo(cx - side, h * 0.3f)
        path.lineTo(cx - side, h * 0.62f)
        tipX = cx - side; tipY = h * 0.62f; heading = 180f
    } else {
        val a = laneAngle(mark)
        if (a == null) { // "none": a plain straight lane
            path.moveTo(cx, base); path.lineTo(cx, h * 0.2f)
            tipX = cx; tipY = h * 0.2f; heading = 0f
        } else {
            val radians = Math.toRadians(a.toDouble())
            val sx = Math.sin(radians).toFloat()
            val sy = -Math.cos(radians).toFloat()
            path.moveTo(cx, base); path.lineTo(cx, bend)
            tipX = cx + sx * reach; tipY = bend + sy * reach
            path.lineTo(tipX, tipY)
            heading = a
        }
    }
    val head = 5 * unit
    for (turn in floatArrayOf(150f, -150f)) {
        val radians = Math.toRadians((heading + turn).toDouble())
        path.moveTo(tipX, tipY)
        path.lineTo(tipX + Math.sin(radians).toFloat() * head, tipY - Math.cos(radians).toFloat() * head)
    }
    return path
}

/** Lane arrows for the approach to a turn: lanes you can use are bright, the others dim. */
class LaneStrip(context: Context) : View(context) {
    private var lanes: List<Lane> = emptyList()
    private val stroke = context.dp(2.5f).toFloat()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val divider = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#44ffffff")
        strokeWidth = context.dp(1).toFloat()
        pathEffect = DashPathEffect(floatArrayOf(context.dp(4).toFloat(), context.dp(4).toFloat()), 0f)
    }

    fun set(value: List<Lane>) {
        if (value == lanes) return
        lanes = value
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), if (lanes.isEmpty()) 0 else context.dp(42))
    }

    private fun angle(indication: String) = when (indication) {
        "straight" -> 0f
        "slight left" -> -40f
        "slight right" -> 40f
        "left" -> -90f
        "right" -> 90f
        "sharp left" -> -135f
        "sharp right" -> 135f
        else -> null
    }

    override fun onDraw(canvas: Canvas) {
        if (lanes.isEmpty()) return
        val cell = minOf(context.dp(38).toFloat(), width.toFloat() / lanes.size)
        val left = (width - cell * lanes.size) / 2
        val h = height.toFloat()
        lanes.forEachIndexed { index, lane ->
            val cx = left + cell * (index + 0.5f)
            if (index > 0) canvas.drawLine(left + cell * index, h * 0.1f, left + cell * index, h * 0.9f, divider)
            // Draw the dim marks first so the arrow the route uses ends up on top.
            lane.indications.sortedBy { it == lane.use }.forEach { mark ->
                paint.color = when {
                    !lane.valid -> Color.parseColor("#5d636b")
                    mark == lane.use || lane.use == null -> Color.WHITE
                    else -> Color.parseColor("#8d939a")
                }
                drawArrow(canvas, cx, h, mark)
            }
        }
    }

    private fun drawArrow(canvas: Canvas, cx: Float, h: Float, mark: String) {
        canvas.drawPath(laneArrowPath(mark, cx, h, context.dp(1).toFloat()), paint)
    }
}

/** The three skewed red bars of the brand mark. */
class BrandMark(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.RED }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(context.dp(28), context.dp(21))
    override fun onDraw(canvas: Canvas) {
        val d = context.dp(1).toFloat()
        canvas.translate(9 * d, 0f)
        canvas.skew(-0.42f, 0f)
        floatArrayOf(10f, 19f, 14f).forEachIndexed { i, tall ->
            val left = i * 7 * d
            val top = (21 - tall) / 2 * d
            canvas.drawRoundRect(left, top, left + 4 * d, top + tall * d, 2 * d, 2 * d, paint)
        }
    }
}

/** The compass in the empty route panel. */
class CompassArt(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        val s = width / 70f
        canvas.scale(s, s)
        paint.style = Paint.Style.FILL
        paint.color = Palette.color("#181b1f")
        canvas.drawCircle(35f, 35f, 34f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = Palette.color("#34383d")
        canvas.drawCircle(35f, 35f, 34f, paint)
        paint.color = Palette.color("#555b60")
        canvas.drawLine(35f, 13f, 35f, 57f, paint)
        canvas.drawLine(13f, 35f, 57f, 35f, paint)
        paint.style = Paint.Style.FILL
        paint.color = Palette.RED
        canvas.drawPath(PathParser.createPathFromPathData("M35 14l5 17h-10Z"), paint)
        paint.color = Palette.color("#aeb3b7")
        canvas.drawPath(PathParser.createPathFromPathData("M31 39h8l-4 12Z"), paint)
    }
}

fun Context.box(fill: Int, stroke: Int = 0, radius: Int = 5) = GradientDrawable().apply {
    setColor(fill)
    cornerRadius = dp(radius).toFloat()
    if (stroke != 0) setStroke(dp(1), stroke)
}

fun Context.clickable(fill: Int, stroke: Int = 0, radius: Int = 5) =
    RippleDrawable(ColorStateList.valueOf(Palette.color("#33ffffff")), box(fill, stroke, radius), box(Color.WHITE, 0, radius))

fun Context.label(
    value: String,
    size: Float,
    color: Int = Palette.TEXT,
    mono: Boolean = false,
    bold: Boolean = false,
    spacing: Float = 0f,
    singleLine: Boolean = false,
) = TextView(this).apply {
    text = value
    textSize = size
    setTextColor(color)
    typeface = if (mono) Typeface.MONOSPACE else Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
    letterSpacing = spacing
    includeFontPadding = false
    if (singleLine) {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
}

fun Context.row(vararg children: View) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    children.forEach { addView(it) }
}

fun Context.column(vararg children: View) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    children.forEach { addView(it) }
}

fun Context.rule() = View(this).apply {
    setBackgroundColor(Palette.LINE)
    layoutParams = LinearLayout.LayoutParams(-1, dp(1))
}

fun Context.pad(view: View, left: Int, top: Int, right: Int = left, bottom: Int = top) =
    view.setPadding(dp(left), dp(top), dp(right), dp(bottom))

fun Context.linear(
    width: Int = -1, height: Int = -2, weight: Float = 0f,
    left: Int = 0, top: Int = 0, right: Int = 0, bottom: Int = 0,
) = LinearLayout.LayoutParams(
    if (width > 0) dp(width) else width, if (height > 0) dp(height) else height, weight,
).apply { setMargins(dp(left), dp(top), dp(right), dp(bottom)) }

fun Context.frame(
    width: Int = -1, height: Int = -2, gravity: Int = Gravity.NO_GRAVITY,
    left: Int = 0, top: Int = 0, right: Int = 0, bottom: Int = 0,
) = FrameLayout.LayoutParams(
    if (width > 0) dp(width) else width, if (height > 0) dp(height) else height, gravity,
).apply { setMargins(dp(left), dp(top), dp(right), dp(bottom)) }

