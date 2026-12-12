package com.akshat2482.northstar.map

import android.graphics.*
import androidx.core.graphics.PathParser
import kotlin.math.cos
import kotlin.math.sin

/** Map markers drawn to match the web page's CSS and SVG. */
object Markers {
    /** A lane's painted turn arrow: white when the lane can be used for the turn, grey when not. */
    fun laneArrow(indications: List<String>, on: Boolean): Bitmap {
        val bitmap = Bitmap.createBitmap(48, 80, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 8f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = if (on) android.graphics.Color.WHITE else android.graphics.Color.parseColor("#8d939a")
        }
        // Arrows for lanes with two uses are drawn on top of each other, as painted on real roads.
        indications.forEach { canvas.drawPath(com.akshat2482.northstar.phone.laneArrowPath(it, 24f, 80f, 2.6f), paint) }
        return bitmap
    }

    private fun bitmap(width: Float, height: Float, scale: Float, draw: Canvas.() -> Unit): Bitmap {
        val result = Bitmap.createBitmap((width * scale).toInt(), (height * scale).toInt(), Bitmap.Config.ARGB_8888)
        Canvas(result).apply { scale(scale, scale); draw() }
        return result
    }

    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private fun stroke(color: Int, width: Float) = fill(color).apply {
        style = Paint.Style.STROKE
        strokeWidth = width
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private fun c(hex: String) = Color.parseColor(hex)

    fun location(density: Float) = bitmap(32f, 32f, density) {
        drawCircle(16f, 16f, 16f, fill(c("#3245a5e8")))
        drawCircle(16f, 16f, 9f, fill(Color.WHITE))
        drawCircle(16f, 16f, 6f, fill(c("#45a5e8")))
    }

    fun origin(density: Float) = bitmap(22f, 22f, density) {
        drawCircle(11f, 11f, 10.5f, fill(c("#26f4f4f4")))
        drawCircle(11f, 11f, 6.5f, fill(c("#f3f4f4")))
        drawCircle(11f, 11f, 3.5f, fill(c("#14171b")))
    }

    /** Teardrop whose point sits at the bitmap's bottom centre. */
    fun destination(density: Float) = bitmap(34f, 34f, density) {
        val pin = Path().apply {
            moveTo(17f, 34f)
            cubicTo(15f, 29f, 5f, 21f, 5f, 13f)
            arcTo(RectF(5f, 1f, 29f, 25f), 180f, 180f)
            cubicTo(29f, 21f, 19f, 29f, 17f, 34f)
            close()
        }
        drawPath(pin, fill(c("#e82127")))
        drawPath(pin, stroke(Color.WHITE, 2f))
        drawCircle(17f, 13f, 4f, fill(Color.WHITE))
    }

    /** An amber pin for a stop on the way, to tell it apart from the red destination pin. */
    fun stop(density: Float) = bitmap(34f, 34f, density) {
        val pin = Path().apply {
            moveTo(17f, 34f)
            cubicTo(15f, 29f, 5f, 21f, 5f, 13f)
            arcTo(RectF(5f, 1f, 29f, 25f), 180f, 180f)
            cubicTo(29f, 21f, 19f, 29f, 17f, 34f)
            close()
        }
        drawPath(pin, fill(c("#ffc857")))
        drawPath(pin, stroke(Color.WHITE, 2f))
        drawCircle(17f, 13f, 4f, fill(c("#15181c")))
    }

    /** A traffic light: marks where one is, not which colour it is showing. */
    fun signal(density: Float) = bitmap(14f, 30f, density) {
        drawRoundRect(1f, 1f, 13f, 29f, 5f, 5f, fill(c("#15181c")))
        drawRoundRect(1f, 1f, 13f, 29f, 5f, 5f, stroke(c("#8d939a"), 1f))
        drawCircle(7f, 7f, 3.2f, fill(c("#ff5a5f")))
        drawCircle(7f, 15f, 3.2f, fill(c("#ffc857")))
        drawCircle(7f, 23f, 3.2f, fill(c("#5fd68a")))
    }

    private fun path(data: String): Path = PathParser.createPathFromPathData(data)

    /** The page's arrow: bevelled sides, tipped back in perspective, with a shadow and red glow. */
    fun vehicle(density: Float): Bitmap {
        val flat = flatVehicle(density)

        // CSS: transform: perspective(110px) rotateX(14deg); transform-origin: center 72%
        val originX = 28f
        val originY = 43.2f
        val sine = sin(Math.toRadians(14.0)).toFloat()
        val cosine = cos(Math.toRadians(14.0)).toFloat()
        val source = floatArrayOf(0f, 0f, 56f, 0f, 56f, 60f, 0f, 60f)
        val target = FloatArray(8)
        for (i in 0 until 8 step 2) {
            val x = source[i] - originX
            val y = source[i + 1] - originY
            val scale = 110f / (110f - y * sine)
            target[i] = (originX + x * scale) * density
            target[i + 1] = (originY + y * cosine * scale) * density
        }
        val pixels = FloatArray(8) { source[it] * density }
        val matrix = Matrix().apply { setPolyToPoly(pixels, 0, target, 0, 4) }

        val tilted = Bitmap.createBitmap(flat.width, flat.height, Bitmap.Config.ARGB_8888)
        Canvas(tilted).drawBitmap(flat, matrix, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))

        // Extra room for the shadows, keeping the arrow centred on its map position.
        return bitmap(96f, 100f, density) {
            scale(1f / density, 1f / density)
            val left = 20f * density
            val top = 20f * density
            fun shadow(color: Int, radius: Float, dropped: Float) {
                val offset = IntArray(2)
                val blur = Paint().apply { maskFilter = BlurMaskFilter(radius * density, BlurMaskFilter.Blur.NORMAL) }
                val alpha = tilted.extractAlpha(blur, offset)
                drawBitmap(alpha, left + offset[0], top + offset[1] + dropped * density, fill(color))
            }
            shadow(c("#66e82127"), 13f, 0f)
            shadow(c("#ee000000"), 7f, 7f)
            drawBitmap(tilted, left, top, null)
        }
    }

    private fun flatVehicle(density: Float) = bitmap(56f, 60f, density) {
        translate(3f, 0f)
        scale(1.25f, 1.25f)
        drawOval(6f, 36f, 34f, 44f, fill(c("#aa000000")))

        val side = path("M20 9c1.3 0 2.2.7 2.8 2L36 39.5c1.2 2.6-1 4.8-3.5 2.8L20 36.5 7.5 42.3c-2.5 2-4.7-.2-3.5-2.8L17.2 11c.6-1.3 1.5-2 2.8-2Z")
        drawPath(side, fill(Color.BLACK).apply {
            shader = LinearGradient(0f, 9f, 0f, 43f, c("#aa1016"), c("#410609"), Shader.TileMode.CLAMP)
        })
        drawPath(path("m8 36 12-5.5v6L7.5 42.3c-2.5 1.1-4.7-.2-3.5-2.8l1-2.2c.8.2 1.9.1 3-.3Z"), fill(c("#e82127")))
        drawPath(path("m20 30.5 12 5.5c1.1.4 2.2.5 3 .3l1 2.2c1.2 2.6-1 3.9-3.5 2.8L20 36.5Z"), fill(c("#65090e")))

        val top = path("M20 2c1.3 0 2.2.7 2.8 2l12.7 28.7c1.2 2.6-1 4.7-3.5 3.5L20 30.5 8 36.2c-2.5 1.2-4.7-.9-3.5-3.5L17.2 4c.6-1.3 1.5-2 2.8-2Z")
        drawPath(top, fill(Color.BLACK).apply {
            shader = LinearGradient(
                4f, 2f, 36f, 36f,
                intArrayOf(c("#ff8c90"), c("#ed252b"), c("#ab1016")), floatArrayOf(0f, 0.4f, 1f),
                Shader.TileMode.CLAMP,
            )
        })
        drawPath(top, stroke(c("#ffe4e4"), 1.5f))
        drawPath(
            path("M20 4c.8 0 1.5.5 1.9 1.4l8.4 27.1-10.3-4.8-10.3 4.8 8.4-27.1C18.5 4.5 19.2 4 20 4Z"),
            fill(c("#75ff777b")),
        )
        drawPath(path("M20 7q.2 10.5 0 19"), stroke(c("#e6ffd5d6"), 1.1f))
    }
}
