package com.akshat2482.northstar.car

import android.content.Context
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.view.Choreographer
import android.view.TextureView
import android.widget.FrameLayout
import kotlin.math.sin

/**
 * The car-screen "garage": a real 3D model of the car on a dark backdrop, shown when you are parked or a trip is
 * over. When a trip starts the camera swings from the side view round behind the car, then the map takes over.
 */
class CarGarage(context: Context, @Suppress("UNUSED_PARAMETER") useSurface: Boolean = false) : FrameLayout(context) {
    private val texture = TextureView(context)
    private val gl = GarageGl()
    /** Progress / problem text for the phone test screen. */
    var onDebug: ((String) -> Unit)? = null
    private var loadedModel = false
    private var failed = false
    private val note = android.widget.TextView(context).apply {
        setTextColor(Color.parseColor("#8a9099")); textSize = 13f; gravity = android.view.Gravity.CENTER
    }

    // Camera pose of the model: yaw turns the car, pitch looks down on it.
    private var yaw = SIDE_YAW
    private var pitch = SIDE_PITCH
    private var fade = 0f
    private var zoom = 1f
    private var shiftX = 0f
    private var shiftY = 0f
    // How far the user has turned the car with a finger.
    private var userYaw = 0f
    private var userPitch = 0f
    private var touchX = 0f
    private var touchY = 0f
    private var fadeTarget = 0f

    private var sweepStart = 0L
    private var sweeping = false
    /** Where the map's arrow is on screen, as [x, y] in -1..1 units; the car shrinks away to there. */
    var arrowTarget: (() -> FloatArray?)? = null
    private var onSweepDone: (() -> Unit)? = null
    private var debugAt = 0L

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(nanos: Long) {
            step(nanos)
            if (fade > 0.001f || fadeTarget > 0f || sweeping) Choreographer.getInstance().postFrameCallback(this)
            else { running = false; gl.active = false }
        }
    }
    private var running = false

    init {
        setBackgroundColor(Color.parseColor("#0d1015"))
        addView(texture, LayoutParams(-1, -1))
        addView(note, LayoutParams(-2, -2, android.view.Gravity.CENTER))
        visibility = GONE
        alpha = 0f
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { gl.start(st, w, h) }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) { gl.resize(w, h) }
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { gl.stop(); return true }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
    }

    private fun say(text: String?) {
        onDebug?.invoke(text.orEmpty())
        note.text = text.orEmpty()
        note.visibility = if (text == null) GONE else VISIBLE
    }

    /** True while the garage is up or on its way up. */
    val wanted: Boolean get() = fadeTarget > 0f

    private fun ensureModel() {
        if (loadedModel || failed) return
        loadedModel = true
        say("Loading the car…")
        Thread {
            try {
                val data = context.assets.open("crv.glb").use { it.readBytes() }
                val hm = runCatching { context.assets.open("crv_h.bin").use { it.readBytes() } }.getOrNull()
                val plate = runCatching { context.assets.open("plate.png").use { android.graphics.BitmapFactory.decodeStream(it) } }.getOrNull()
                post { gl.plateBmp = plate; gl.heightMap = hm; gl.setModel(data); say(null) }
            } catch (error: Throwable) {
                failed = true
                post { say("Car model error: " + error.javaClass.simpleName) }
            }
        }.start()
    }

    /** Fades the garage in showing the side view. */
    fun show() {
        if (failed) return
        Weather.refresh(com.akshat2482.northstar.NavEngine.origin)
        ensureModel()
        sweeping = false
        yaw = SIDE_YAW; pitch = SIDE_PITCH; zoom = 1f; shiftX = 0f; shiftY = 0f; userYaw = 0f; userPitch = 0f
        visibility = VISIBLE
        fadeTarget = 1f
        kick()
    }

    /** Turn the car by a finger drag (pixels), from the phone touch or the car screen's scroll. */
    fun drag(dx: Float, dy: Float) {
        if (sweeping) return
        userYaw -= dx * 0.35f
        userPitch = (userPitch - dy * 0.15f).coerceIn(-SIDE_PITCH, 45f)
    }

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { touchX = e.x; touchY = e.y }
            android.view.MotionEvent.ACTION_MOVE -> { drag(touchX - e.x, touchY - e.y); touchX = e.x; touchY = e.y }
        }
        return true
    }

    fun hide() {
        sweeping = false
        fadeTarget = 0f
        kick()
    }

    /** Trip start: bring the car up if needed, swing the camera round behind it, then call [done]. */
    fun launch(done: () -> Unit) {
        Weather.refresh(com.akshat2482.northstar.NavEngine.origin)
        if (failed) { done(); return }
        ensureModel()
        if (fade < 0.5f) { yaw = SIDE_YAW; pitch = SIDE_PITCH; zoom = 1f; shiftX = 0f; shiftY = 0f; userYaw = 0f; userPitch = 0f }
        visibility = VISIBLE
        fadeTarget = 1f
        onSweepDone = done
        sweepStart = 0L
        sweeping = true
        kick()
    }

    private fun kick() {
        gl.active = true
        gl.wake()
        if (running) return
        running = true
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun step(nanos: Long) {
        fade += (fadeTarget - fade) * (if (fadeTarget > fade) 0.14f else 0.1f)
        if (kotlin.math.abs(fade - fadeTarget) < 0.01f) fade = fadeTarget
        alpha = fade
        if (fade == 0f && fadeTarget == 0f) visibility = GONE

        if (sweeping) {
            if (sweepStart == 0L) sweepStart = nanos
            val t = ((nanos - sweepStart) / 1e9f - HOLD) / SWEEP
            if (t >= 1f) {
                zoom = END_ZOOM
                arrowTarget?.invoke()?.let { shiftX = it[0]; shiftY = it[1] }
                sweeping = false
                fadeTarget = 0f
                onSweepDone?.invoke()
                onSweepDone = null
            } else if (t > 0f) {
                val e = t * t * (3f - 2f * t)
                // 1) turn the car to point straight up the screen, 2) rise to look down on it from above,
                // 3) pull back until it is the size of the arrow, with the map fading in underneath.
                fun ease(x: Float): Float { val c = x.coerceIn(0f, 1f); return c * c * (3f - 2f * c) }
                val turn = ease(t / 0.28f); val rise = ease((t - 0.26f) / 0.3f); val back = ease((t - 0.45f) / 0.4f)
                val yaw0 = SIDE_YAW + userYaw; val pitch0 = SIDE_PITCH + userPitch
                yaw = yaw0 + (HEAD_YAW - yaw0) * turn
                val tilted = pitch0 + (HEAD_PITCH - pitch0) * turn
                pitch = tilted + (TOP_PITCH - tilted) * rise
                zoom = 1f + (END_ZOOM - 1f) * back
                val tgt = arrowTarget?.invoke(); shiftX = (tgt?.get(0) ?: ARROW_X) * back; shiftY = (tgt?.get(1) ?: ARROW_Y) * back
                if (t > 0.88f) fadeTarget = 0f
            }
        } else if (fadeTarget > 0f) {
            // A slow sway while parked; a finger drag adds to it.
            yaw = SIDE_YAW + userYaw + 7f * sin(nanos / 1e9f * 0.6f)
            pitch = SIDE_PITCH + userPitch
        }
        gl.weather = Weather.shown
        gl.yaw = yaw; gl.pitch = pitch; gl.zoom = zoom; gl.shiftX = shiftX; gl.shiftY = shiftY

        if (onDebug != null && nanos / 1_000_000 - debugAt > 500) {
            debugAt = nanos / 1_000_000
            onDebug?.invoke("${gl.status} | frames=${gl.frames} texture=${texture.width}x${texture.height} " +
                "avail=${texture.isAvailable} fade=${"%.2f".format(fade)}")
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        gl.stop()
    }

    companion object {
        private const val SIDE_YAW = 24f     // front quarter view, front to the left
        private const val SIDE_PITCH = 10f
        private const val HEAD_YAW = -90f    // the car turned to point straight up the screen
        private const val HEAD_PITCH = 14f
        private const val TOP_PITCH = 88f    // looking straight down on it
        private const val ARROW_X = 0.38f    // where the arrow sits on the car's map, in screen units
        private const val ARROW_Y = -0.34f
        private const val HOLD = 0.8f        // seconds showing the side view before turning
        private const val END_ZOOM = 0.1f   // how small the car ends up when the map takes over
        private const val SWEEP = 2.8f       // seconds for the camera to swing round
    }
}
