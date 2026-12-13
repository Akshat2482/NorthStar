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
    private var fadeTarget = 0f

    private var sweepStart = 0L
    private var sweeping = false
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
                post { gl.setModel(data); say(null) }
            } catch (error: Throwable) {
                failed = true
                post { say("Car model error: " + error.javaClass.simpleName) }
            }
        }.start()
    }

    /** Fades the garage in showing the side view. */
    fun show() {
        if (failed) return
        ensureModel()
        sweeping = false
        yaw = SIDE_YAW; pitch = SIDE_PITCH
        visibility = VISIBLE
        fadeTarget = 1f
        kick()
    }

    fun hide() {
        sweeping = false
        fadeTarget = 0f
        kick()
    }

    /** Trip start: bring the car up if needed, swing the camera round behind it, then call [done]. */
    fun launch(done: () -> Unit) {
        if (failed) { done(); return }
        ensureModel()
        if (fade < 0.5f) { yaw = SIDE_YAW; pitch = SIDE_PITCH }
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
                yaw = REAR_YAW; pitch = REAR_PITCH
                sweeping = false
                fadeTarget = 0f
                onSweepDone?.invoke()
                onSweepDone = null
            } else if (t > 0f) {
                val e = t * t * (3f - 2f * t)
                yaw = SIDE_YAW + (REAR_YAW - SIDE_YAW) * e
                pitch = SIDE_PITCH + (REAR_PITCH - SIDE_PITCH) * e
            }
        } else if (fadeTarget > 0f) {
            // A slow sway while parked.
            yaw = SIDE_YAW + 7f * sin(nanos / 1e9f * 0.6f)
        }
        gl.yaw = yaw; gl.pitch = pitch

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
        private const val REAR_YAW = -90f    // looking from behind, the way a drive view does
        private const val REAR_PITCH = 52f
        private const val HOLD = 0.8f        // seconds showing the side view before turning
        private const val SWEEP = 1.7f       // seconds for the camera to swing round
    }
}
