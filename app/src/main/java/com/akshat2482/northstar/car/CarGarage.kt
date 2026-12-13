package com.akshat2482.northstar.car

import android.content.Context
import android.graphics.Color
import android.view.Choreographer
import android.view.TextureView
import com.google.android.filament.View
import android.widget.FrameLayout
import com.google.android.filament.EntityManager
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Renderer
import com.google.android.filament.utils.ModelViewer
import com.google.android.filament.utils.Manipulator
import com.google.android.filament.utils.Utils
import java.nio.ByteBuffer
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.tan

/**
 * The car-screen "garage": a real 3D model of the car on a dark backdrop, shown when you are parked or a trip is
 * over. When a trip starts the camera swings from the side view round behind the car, then the map takes over.
 */
class CarGarage(context: Context, private val useSurface: Boolean = false) : FrameLayout(context) {
    private val texture = TextureView(context)
    private val surface = android.view.SurfaceView(context)
    /** Progress / problem text for the phone test screen. */
    var onDebug: ((String) -> Unit)? = null
    private var frames = 0
    private var debugAt = 0L
    private var viewer: ModelViewer? = null
    private var ready = false
    private var failed = false
    // The bundled model, upright: 4.6 m long, 1.7 m tall, centred about here.
    private val center = floatArrayOf(3.515f, 0.84f, 0f)
    private val length = 4.61f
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
    private var clock = 0L

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(nanos: Long) {
            step(nanos)
            if (fade > 0.001f || fadeTarget > 0f || sweeping) Choreographer.getInstance().postFrameCallback(this)
            else running = false
        }
    }
    private var running = false

    init {
        setBackgroundColor(Color.parseColor("#0d1015"))
        if (useSurface) {
            surface.setZOrderMediaOverlay(true)
            addView(surface, LayoutParams(-1, -1))
        } else addView(texture, LayoutParams(-1, -1))
        addView(note, LayoutParams(-2, -2, android.view.Gravity.CENTER))
        visibility = GONE
        alpha = 0f
    }

    private fun say(text: String?) {
        onDebug?.invoke(text.orEmpty())
        note.text = text.orEmpty()
        note.visibility = if (text == null) GONE else VISIBLE
    }

    /** True while the garage is up or on its way up. */
    val wanted: Boolean get() = fadeTarget > 0f

    private fun ensureViewer() {
        if (viewer != null || failed) return
        try {
            Utils.init()
            val manipulator = Manipulator.Builder()
                .targetPosition(0f, 0f, 0f)
                .orbitHomePosition(0f, 0f, DISTANCE)
                .viewport(width.coerceAtLeast(1), height.coerceAtLeast(1))
                .build(Manipulator.Mode.ORBIT)
            val v = if (useSurface) ModelViewer(surface, manipulator = manipulator)
                else ModelViewer(texture, manipulator = manipulator)
            viewer = v
            v.renderer.clearOptions = Renderer.ClearOptions().apply {
                clear = true
                clearColor = floatArrayOf(0.05f, 0.063f, 0.082f, 1f)
            }
            // Keep the drawing cheap: no extras, so it runs smoothly on modest phones.
            v.view.ambientOcclusionOptions = View.AmbientOcclusionOptions().apply { enabled = false }
            v.view.bloomOptions = View.BloomOptions().apply { enabled = false }
            v.view.renderQuality = View.RenderQuality().apply { hdrColorBuffer = View.QualityLevel.LOW }
            // Soft light from all round plus a front fill, so the sides of the car are not black.
            v.scene.indirectLight = IndirectLight.Builder()
                .irradiance(1, floatArrayOf(1f, 1f, 1f))
                .intensity(42_000f)
                .build(v.engine)
            val fill = EntityManager.get().create()
            LightManager.Builder(LightManager.Type.DIRECTIONAL)
                .color(1f, 0.97f, 0.94f)
                .intensity(70_000f)
                .direction(-0.45f, -0.35f, -0.82f)
                .build(v.engine, fill)
            v.scene.addEntity(fill)
            say("Loading the car…")
            load(v)
        } catch (error: Throwable) {
            android.util.Log.w("Northstar", "Car model unavailable", error)
            say("3D car unavailable: " + error.javaClass.simpleName)
            failed = true
        }
    }

    private fun load(v: ModelViewer) {
        Thread {
            try {
                val data = context.assets.open("crv.glb").use { it.readBytes() }
                val bytes = ByteBuffer.allocateDirect(data.size).also { it.put(data); it.rewind() }
                post {
                    if (viewer !== v) return@post
                    v.loadModelGlb(bytes)
                    if (v.asset == null) { say("Car model could not be read"); failed = true; return@post }
                    say(null)
                    ready = true
                    applyPose()
                }
            } catch (error: Throwable) {
                android.util.Log.w("Northstar", "Could not load the car model", error)
                post { say("Car model error: " + error.javaClass.simpleName) }
                failed = true
            }
        }.start()
    }

    /** Fades the garage in showing the side view. */
    fun show() {
        if (failed) return
        ensureViewer()
        if (viewer == null) return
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
        ensureViewer()
        if (viewer == null) { done(); return }
        if (fade < 0.5f) { yaw = SIDE_YAW; pitch = SIDE_PITCH }
        visibility = VISIBLE
        fadeTarget = 1f
        onSweepDone = done
        sweepStart = 0L
        sweeping = true
        kick()
    }

    private fun kick() {
        if (running) return
        running = true
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun step(nanos: Long) {
        val dt = if (clock == 0L) 0.016f else ((nanos - clock) / 1e9f).coerceAtMost(0.05f)
        clock = nanos
        fade += (fadeTarget - fade) * (if (fadeTarget > fade) 0.14f else 0.1f)
        if (kotlin.math.abs(fade - fadeTarget) < 0.01f) fade = fadeTarget
        alpha = fade
        if (fade == 0f && fadeTarget == 0f) { visibility = GONE; clock = 0L }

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
        applyPose()
        frames++
        if (onDebug != null && nanos / 1_000_000 - debugAt > 500) {
            debugAt = nanos / 1_000_000
            val v = viewer
            onDebug?.invoke(
                "garage frames=$frames ready=$ready failed=$failed " +
                    (if (useSurface) "surface ${surface.width}x${surface.height} valid=${surface.holder.surface.isValid}"
                    else "texture ${texture.width}x${texture.height} avail=${texture.isAvailable}") +
                    " asset=${v?.asset != null} entities=${v?.asset?.entities?.size} " +
                    "pose yaw=${yaw.toInt()} pitch=${pitch.toInt()} fade=${"%.2f".format(fade)}",
            )
        }
    }

    private fun applyPose() {
        val v = viewer ?: return
        if (!ready) return
        val asset = v.asset ?: return
        val aspect = if (height > 0) width.toFloat() / height else 2f
        val visibleWidth = 2f * DISTANCE * tan(Math.toRadians(22.5)).toFloat() * aspect
        val s = visibleWidth * 0.5f / length
        val m = multiply(
            rotationX(pitch),
            multiply(rotationY(yaw), multiply(scale(s), translation(-center[0], -center[1], -center[2]))),
        )
        val tm = v.engine.transformManager
        tm.setTransform(tm.getInstance(asset.root), m)
    }

    // Column-major 4x4 matrices, as Filament expects.
    private fun multiply(a: FloatArray, b: FloatArray): FloatArray {
        val r = FloatArray(16)
        for (col in 0 until 4) for (row in 0 until 4) {
            var sum = 0f
            for (k in 0 until 4) sum += a[k * 4 + row] * b[col * 4 + k]
            r[col * 4 + row] = sum
        }
        return r
    }

    private fun identity() = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
    private fun translation(x: Float, y: Float, z: Float) = identity().also { it[12] = x; it[13] = y; it[14] = z }
    private fun scale(s: Float) = identity().also { it[0] = s; it[5] = s; it[10] = s }
    private fun rotationX(deg: Float): FloatArray {
        val r = Math.toRadians(deg.toDouble()); val c = cos(r).toFloat(); val s = sin(r).toFloat()
        return identity().also { it[5] = c; it[6] = s; it[9] = -s; it[10] = c }
    }
    private fun rotationY(deg: Float): FloatArray {
        val r = Math.toRadians(deg.toDouble()); val c = cos(r).toFloat(); val s = sin(r).toFloat()
        return identity().also { it[0] = c; it[2] = -s; it[8] = s; it[10] = c }
    }

    companion object {
        private const val DISTANCE = 6f
        private const val SIDE_YAW = 24f     // front quarter view, front to the left
        private const val SIDE_PITCH = 10f
        private const val REAR_YAW = -90f    // looking from behind, the way a drive view does
        private const val REAR_PITCH = 52f
        private const val HOLD = 0.8f        // seconds showing the side view before turning
        private const val SWEEP = 1.7f       // seconds for the camera to swing round
    }
}
