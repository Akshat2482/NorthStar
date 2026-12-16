package com.akshat2482.northstar.car

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.tan

/**
 * A small OpenGL ES 3 renderer for the garage car. It draws the bundled car model (a .glb file with vertex colours)
 * on its own thread into a TextureView's surface, so it works on the phone and inside the car's display alike.
 */
class GarageGl {
    private val thread = HandlerThread("garage-gl").apply { start() }
    private val handler = Handler(thread.looper)

    @Volatile var yaw = 24f
    @Volatile var pitch = 10f
    @Volatile var zoom = 1f
    @Volatile var plateBmp: android.graphics.Bitmap? = null
    @Volatile var weather = 0   // 0 clear, 1 rain, 2 snow
    @Volatile var shiftX = 0f
    @Volatile var shiftY = 0f
    @Volatile var active = false
    @Volatile var status = "starting"
    @Volatile var frames = 0

    private var display: EGLDisplay? = null
    private var context: EGLContext? = null
    private var eglSurface: EGLSurface? = null
    private var surface: Surface? = null
    private var ready = false
    private var looping = false
    private var width = 1
    private var height = 1

    private var modelData: ByteArray? = null
    private var program = 0
    private var parts = emptyList<Part>()
    private var base = FloatArray(16)

    private class Part(
        val pos: Int, val nrm: Int, val col: Int, val idx: Int, val count: Int,
        val emit: FloatArray, val spec: Float, val env: Float, val glass: Boolean,
    )

    fun setModel(data: ByteArray) = handler.post { modelData = data; upload(); wake() }
    fun start(st: SurfaceTexture, w: Int, h: Int) = handler.post {
        width = w; height = h
        try { initEgl(st); upload(); kick() } catch (e: Throwable) { status = "GL error: ${e.message}" }
    }
    fun resize(w: Int, h: Int) { handler.post { width = w; height = h } }
    fun stop() { handler.post { release() } }
    fun wake() { handler.post { kick() } }

    private fun kick() {
        if (looping || !ready) return
        looping = true
        handler.post(loop)
    }

    private val loop = object : Runnable {
        override fun run() {
            if (!active || !ready) { looping = false; return }
            try { draw() } catch (e: Throwable) { status = "draw error: ${e.message}"; looping = false; return }
            handler.postDelayed(this, 8)
        }
    }

    private fun initEgl(st: SurfaceTexture) {
        release()
        val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        check(EGL14.eglInitialize(d, ver, 0, ver, 1)) { "eglInitialize" }
        fun choose(samples: Int): EGLConfig? {
            val attrs = ArrayList<Int>().apply {
                addAll(listOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_DEPTH_SIZE, 16))
                if (samples > 0) addAll(listOf(EGL14.EGL_SAMPLE_BUFFERS, 1, EGL14.EGL_SAMPLES, samples))
                add(EGL14.EGL_NONE)
            }.toIntArray()
            val cfg = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
            return if (EGL14.eglChooseConfig(d, attrs, 0, cfg, 0, 1, n, 0) && n[0] > 0) cfg[0] else null
        }
        val config = choose(4) ?: choose(0) ?: error("no EGL config")
        val ctx = EGL14.eglCreateContext(d, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(ctx != EGL14.EGL_NO_CONTEXT) { "eglCreateContext" }
        val s = Surface(st)
        val es = EGL14.eglCreateWindowSurface(d, config, s, intArrayOf(EGL14.EGL_NONE), 0)
        check(es != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface" }
        check(EGL14.eglMakeCurrent(d, es, es, ctx)) { "eglMakeCurrent" }
        display = d; context = ctx; eglSurface = es; surface = s
        program = buildProgram()
        pProgram = buildParticleProgram()
        plProgram = buildPlateProgram()
        ready = true
        status = "GL ready"
    }

    private fun release() {
        ready = false; looping = false
        val d = display
        if (d != null) {
            EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            eglSurface?.let { EGL14.eglDestroySurface(d, it) }
            context?.let { EGL14.eglDestroyContext(d, it) }
            EGL14.eglTerminate(d)
        }
        surface?.release()
        display = null; context = null; eglSurface = null; surface = null
        parts = emptyList()
    }

    private fun shader(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
        val ok = IntArray(1); GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { "shader: " + GLES30.glGetShaderInfoLog(s) }
        return s
    }

    private fun buildProgram(): Int {
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, shader(GLES30.GL_VERTEX_SHADER, VERTEX))
        GLES30.glAttachShader(p, shader(GLES30.GL_FRAGMENT_SHADER, FRAGMENT))
        GLES30.glLinkProgram(p)
        val ok = IntArray(1); GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "link: " + GLES30.glGetProgramInfoLog(p) }
        return p
    }

    private fun direct(src: ByteBuffer, offset: Int, length: Int): ByteBuffer {
        val out = ByteBuffer.allocateDirect(length).order(ByteOrder.nativeOrder())
        val dup = src.duplicate(); dup.position(offset); dup.limit(offset + length)
        out.put(dup); out.rewind()
        return out
    }

    /** Reads the .glb (JSON + binary chunks) and puts every piece of the car on the graphics card. */
    private fun upload() {
        val data = modelData ?: return
        if (!ready) return
        try {
            val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val jsonLen = bb.getInt(12)
            val json = JSONObject(String(data, 20, jsonLen, Charsets.UTF_8))
            val binStart = 20 + jsonLen + 8
            val accessors = json.getJSONArray("accessors")
            val views = json.getJSONArray("bufferViews")
            fun range(i: Int): Pair<Int, Int> {
                val a = accessors.getJSONObject(i); val v = views.getJSONObject(a.getInt("bufferView"))
                return Pair(binStart + v.optInt("byteOffset", 0) + a.optInt("byteOffset", 0), a.getInt("count"))
            }
            fun buffer(target: Int, buf: ByteBuffer): Int {
                val id = IntArray(1); GLES30.glGenBuffers(1, id, 0)
                GLES30.glBindBuffer(target, id[0])
                GLES30.glBufferData(target, buf.remaining(), buf, GLES30.GL_STATIC_DRAW)
                return id[0]
            }
            val list = ArrayList<Part>()
            val prims = json.getJSONArray("meshes").getJSONObject(0).getJSONArray("primitives")
            for (k in 0 until prims.length()) {
                val p = prims.getJSONObject(k); val at = p.getJSONObject("attributes")
                val (po, pc) = range(at.getInt("POSITION"))
                val (no, _) = range(at.getInt("NORMAL"))
                val (co, _) = range(at.getInt("COLOR_0"))
                val (io, ic) = range(p.getInt("indices"))
                val kind = p.optInt("material", 1)
                list += Part(
                    buffer(GLES30.GL_ARRAY_BUFFER, direct(bb, po, pc * 12)),
                    buffer(GLES30.GL_ARRAY_BUFFER, direct(bb, no, pc * 12)),
                    buffer(GLES30.GL_ARRAY_BUFFER, direct(bb, co, pc * 4)),
                    buffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, direct(bb, io, ic * 4)),
                    ic,
                    when (kind) { 2 -> floatArrayOf(0.9f, 0.88f, 0.8f); 3 -> floatArrayOf(0.65f, 0.02f, 0.03f); else -> floatArrayOf(0f, 0f, 0f) },
                    when (kind) { 0 -> 0.5f; 1 -> 0.1f; 5 -> 0.4f; else -> 0f },
                    when (kind) { 0 -> 0.3f; 5 -> 0.3f; else -> 0f },
                    kind == 4,
                )
            }
            parts = list
            // The model's own placement: it is stored lying on its back and is turned upright here.
            val node = json.getJSONArray("nodes").getJSONObject(0)
            val q = node.getJSONArray("rotation"); val t = node.getJSONArray("translation")
            base = quaternionMatrix(q.getDouble(0).toFloat(), q.getDouble(1).toFloat(), q.getDouble(2).toFloat(), q.getDouble(3).toFloat(),
                t.getDouble(0).toFloat(), t.getDouble(1).toFloat(), t.getDouble(2).toFloat())
            status = "model ready: ${list.size} parts, ${list.sumOf { it.count } / 3} triangles"
        } catch (e: Throwable) {
            status = "model error: ${e.javaClass.simpleName} ${e.message}"
        }
    }

    private fun quaternionMatrix(x: Float, y: Float, z: Float, w: Float, tx: Float, ty: Float, tz: Float): FloatArray {
        val m = FloatArray(16)
        m[0] = 1 - 2 * (y * y + z * z); m[1] = 2 * (x * y + z * w); m[2] = 2 * (x * z - y * w)
        m[4] = 2 * (x * y - z * w); m[5] = 1 - 2 * (x * x + z * z); m[6] = 2 * (y * z + x * w)
        m[8] = 2 * (x * z + y * w); m[9] = 2 * (y * z - x * w); m[10] = 1 - 2 * (x * x + y * y)
        m[12] = tx; m[13] = ty; m[14] = tz; m[15] = 1f
        return m
    }

    private fun draw() {
        val d = display ?: return; val es = eglSurface ?: return
        GLES30.glViewport(0, 0, width, height)
        when (weather) {
            1 -> GLES30.glClearColor(0.035f, 0.05f, 0.072f, 1f)
            2 -> GLES30.glClearColor(0.075f, 0.088f, 0.108f, 1f)
            else -> GLES30.glClearColor(0.05f, 0.063f, 0.082f, 1f)
        }
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        if (parts.isNotEmpty()) {
            GLES30.glEnable(GLES30.GL_DEPTH_TEST)
            GLES30.glUseProgram(program)
            val aspect = width.toFloat() / height
            val distance = 6f
            val visibleWidth = 2f * distance * tan(Math.toRadians(20.0)).toFloat() * aspect
            val s = visibleWidth * 0.5f / 4.61f * zoom
            val proj = FloatArray(16); Matrix.perspectiveM(proj, 0, 40f, aspect, 2.2f, 14f)
            if (shiftX != 0f || shiftY != 0f) {   // slide the car across the screen (towards where the arrow is)
                val shifted = FloatArray(16); val slide = FloatArray(16)
                Matrix.setIdentityM(slide, 0); Matrix.translateM(slide, 0, shiftX, shiftY, 0f)
                Matrix.multiplyMM(shifted, 0, slide, 0, proj, 0)
                System.arraycopy(shifted, 0, proj, 0, 16)
            }
            val uEmit = GLES30.glGetUniformLocation(program, "uEmit"); val uSpec = GLES30.glGetUniformLocation(program, "uSpec")
            val uEnv = GLES30.glGetUniformLocation(program, "uEnv"); val uGlass = GLES30.glGetUniformLocation(program, "uGlass")
            val uRefl = GLES30.glGetUniformLocation(program, "uRefl")
            val view = FloatArray(16); Matrix.setIdentityM(view, 0); Matrix.translateM(view, 0, 0f, 0f, -distance)
            val mirror = FloatArray(16); Matrix.setIdentityM(mirror, 0); mirror[5] = -1f   // flips the car upside down about the ground
            val mirrored = FloatArray(16); Matrix.multiplyMM(mirrored, 0, mirror, 0, base, 0)

            // The reflection is drawn first (the car upside down under the ground, fading with height), then the car.
            for (round in 0..1) {
                val reflected = round == 0
                GLES30.glUseProgram(program)
                val model = FloatArray(16); val tmp = FloatArray(16); val tmp2 = FloatArray(16)
                // model = Rx(pitch) * Ry(yaw) * S * T(-centre) * [mirror] * base
                Matrix.setIdentityM(tmp, 0); Matrix.translateM(tmp, 0, -3.515f, -0.84f, 0f)
                Matrix.multiplyMM(tmp2, 0, tmp, 0, if (reflected) mirrored else base, 0)
                Matrix.setIdentityM(tmp, 0); Matrix.scaleM(tmp, 0, s, s, s)
                Matrix.multiplyMM(model, 0, tmp, 0, tmp2, 0)
                Matrix.setRotateM(tmp, 0, yaw, 0f, 1f, 0f)
                Matrix.multiplyMM(tmp2, 0, tmp, 0, model, 0)
                Matrix.setRotateM(tmp, 0, pitch, 1f, 0f, 0f)
                Matrix.multiplyMM(model, 0, tmp, 0, tmp2, 0)
                val mv = FloatArray(16); Matrix.multiplyMM(mv, 0, view, 0, model, 0)
                val mvp = FloatArray(16); Matrix.multiplyMM(mvp, 0, proj, 0, mv, 0)
                GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(program, "uMvp"), 1, false, mvp, 0)
                GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(program, "uMv"), 1, false, mv, 0)
                GLES30.glUniform1f(uRefl, if (reflected) 1f else 0f)
                GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uWet"), if (weather == 1) 1f else 0f)
                if (reflected) { GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA) }
                // Solid parts first, then the windows blended over them so you can see in.
                for (pass in 0..1) for (p in parts) {
                    if (p.glass != (pass == 1)) continue
                    if (reflected && p.glass) continue
                    if (p.glass) { GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA); GLES30.glDepthMask(false) }
                    else { if (!reflected) GLES30.glDisable(GLES30.GL_BLEND); GLES30.glDepthMask(true) }
                    GLES30.glUniform3fv(uEmit, 1, p.emit, 0); GLES30.glUniform1f(uSpec, p.spec)
                    GLES30.glUniform1f(uEnv, p.env); GLES30.glUniform1f(uGlass, if (p.glass) 1f else 0f)
                    GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, p.pos)
                    GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)
                    GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, p.nrm)
                    GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 0, 0)
                    GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, p.col)
                    GLES30.glEnableVertexAttribArray(2); GLES30.glVertexAttribPointer(2, 4, GLES30.GL_UNSIGNED_BYTE, true, 0, 0)
                    GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, p.idx)
                    GLES30.glDrawElements(GLES30.GL_TRIANGLES, p.count, GLES30.GL_UNSIGNED_INT, 0)
                }
                drawPlates(mvp, reflected)
                if (reflected) { GLES30.glDisable(GLES30.GL_BLEND); GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT) }
            }
            if (weather != 0) {
                val m1 = FloatArray(16); val m2 = FloatArray(16); val m3 = FloatArray(16); val t1 = FloatArray(16)
                Matrix.setIdentityM(t1, 0); Matrix.translateM(t1, 0, -3.515f, -0.84f, 0f)
                Matrix.setIdentityM(m1, 0); Matrix.scaleM(m1, 0, s, s, s)
                Matrix.multiplyMM(m2, 0, m1, 0, t1, 0)
                Matrix.setRotateM(m1, 0, yaw, 0f, 1f, 0f); Matrix.multiplyMM(m3, 0, m1, 0, m2, 0)
                Matrix.setRotateM(m1, 0, pitch, 1f, 0f, 0f); Matrix.multiplyMM(m2, 0, m1, 0, m3, 0)
                Matrix.multiplyMM(m3, 0, view, 0, m2, 0)
                Matrix.multiplyMM(m1, 0, proj, 0, m3, 0)
                drawWeather(m1)
            }
        }
        GLES30.glDepthMask(true); GLES30.glDisable(GLES30.GL_BLEND)
        EGL14.eglSwapBuffers(d, es)
        frames++
    }


    // ---- number plates: a textured quad on the front and back, in the model's own coordinates ----
    private var plProgram = 0
    private var plTex = 0
    private val plQuad = java.nio.ByteBuffer.allocateDirect(12 * 5 * 4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer().also { b ->
        fun v(x: Float, y: Float, z: Float, u: Float, t: Float) { b.put(x).put(y).put(z).put(u).put(t) }
        fun quad(tl: FloatArray, tr: FloatArray, br: FloatArray, bl: FloatArray) {
            v(tl[0], tl[1], tl[2], 0f, 0f); v(tr[0], tr[1], tr[2], 1f, 0f); v(br[0], br[1], br[2], 1f, 1f)
            v(tl[0], tl[1], tl[2], 0f, 0f); v(br[0], br[1], br[2], 1f, 1f); v(bl[0], bl[1], bl[2], 0f, 1f)
        }
        // Face of each plate, set into its black case (matches the case built into crv.glb)
        quad(floatArrayOf(5.7457f, -0.1901f, 1.1058f), floatArrayOf(5.7457f, 0.1531f, 1.1058f), floatArrayOf(5.7943f, 0.1531f, 0.9412f), floatArrayOf(5.7943f, -0.1901f, 0.9412f))
        quad(floatArrayOf(1.2095f, 0.2015f, 0.634f), floatArrayOf(1.2095f, -0.2385f, 0.634f), floatArrayOf(1.2095f, -0.2385f, 0.414f), floatArrayOf(1.2095f, 0.2015f, 0.414f))
        b.position(0)
    }

    private fun buildPlateProgram(): Int {
        fun sh(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type); GLES30.glShaderSource(s, src); GLES30.glCompileShader(s); return s
        }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, sh(GLES30.GL_VERTEX_SHADER, "#version 300 es\nuniform mat4 uMvp; layout(location=0) in vec3 aP; layout(location=1) in vec2 aT; out vec2 vT; out float vH; void main(){ gl_Position = uMvp * vec4(aP, 1.0); vT = aT; vH = aP.z; }"))
        GLES30.glAttachShader(p, sh(GLES30.GL_FRAGMENT_SHADER, "#version 300 es\nprecision mediump float; in vec2 vT; in float vH; uniform sampler2D uTex; uniform float uRefl; out vec4 o; void main(){ vec4 c = texture(uTex, vT); float a = 1.0; if (uRefl > 0.5) a = (0.42 + 0.25 * 0.0) * clamp(1.0 - vH / 0.95, 0.0, 1.0); o = vec4(c.rgb * 0.92, a); }"))
        GLES30.glLinkProgram(p)
        return p
    }

    private fun drawPlates(mvp: FloatArray, reflected: Boolean) {
        val bmp = plateBmp ?: return
        if (plProgram == 0) return
        if (plTex == 0) {
            val t = IntArray(1); GLES30.glGenTextures(1, t, 0); plTex = t[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, plTex)
            android.opengl.GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        }
        GLES30.glUseProgram(plProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, plTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(plProgram, "uTex"), 0)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(plProgram, "uMvp"), 1, false, mvp, 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(plProgram, "uRefl"), if (reflected) 1f else 0f)
        if (reflected) { GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA) } else GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        plQuad.position(0)
        GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 20, plQuad)
        plQuad.position(3)
        GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 20, plQuad)
        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL); GLES30.glPolygonOffset(-2f, -4f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 12)
        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)
        plQuad.position(0)
    }

    // ---- weather: real 3D rain / snow in the car's space, landing on the car and ground ----
    private var pProgram = 0
    private var fx: GarageWeather? = null
    private var lastNs = 0L
    @Volatile var heightMap: ByteArray? = null

    private fun buildParticleProgram(): Int {
        fun sh(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type); GLES30.glShaderSource(s, src); GLES30.glCompileShader(s); return s
        }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, sh(GLES30.GL_VERTEX_SHADER, "#version 300 es\nuniform mat4 uMvp; uniform float uSize; layout(location=0) in vec3 aP; layout(location=1) in float aA; out float vA; void main(){ gl_Position = uMvp * vec4(aP, 1.0); vA = aA; gl_PointSize = uSize / gl_Position.w; }"))
        GLES30.glAttachShader(p, sh(GLES30.GL_FRAGMENT_SHADER, "#version 300 es\nprecision mediump float; in float vA; uniform vec3 uCol; uniform float uRound; out vec4 o; void main(){ float a = vA; if (uRound > 0.5) a *= smoothstep(0.5, 0.2, length(gl_PointCoord - 0.5)); o = vec4(uCol, a); }"))
        GLES30.glLinkProgram(p)
        return p
    }

    /** [mvp] maps the car's own space (y up, ground y=0) to the screen. */
    private fun drawWeather(mvp: FloatArray) {
        val w = weather
        if (w == 0 || pProgram == 0) { lastNs = 0L; return }
        val system = fx ?: GarageWeather(heightMap).also { fx = it }
        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 0.016f else ((now - lastNs) / 1e9f).coerceAtMost(0.05f)
        lastNs = now
        system.step(dt, w, now / 1e9f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST); GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(pProgram)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(pProgram, "uMvp"), 1, false, mvp, 0)
        val uCol = GLES30.glGetUniformLocation(pProgram, "uCol"); val uRound = GLES30.glGetUniformLocation(pProgram, "uRound")
        val uSize = GLES30.glGetUniformLocation(pProgram, "uSize")
        GLES30.glEnableVertexAttribArray(0); GLES30.glEnableVertexAttribArray(1)
        val rain = w == 1
        if (system.lineCount > 0) {
            GLES30.glUniform3f(uCol, 0.75f, 0.85f, 0.98f); GLES30.glUniform1f(uRound, 0f)
            system.lines.position(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 16, system.lines)
            system.lines.position(3)
            GLES30.glVertexAttribPointer(1, 1, GLES30.GL_FLOAT, false, 16, system.lines)
            GLES30.glLineWidth(2f)
            GLES30.glDrawArrays(GLES30.GL_LINES, 0, system.lineCount)
        }
        if (system.pointCount > 0) {
            GLES30.glUniform3f(uCol, 1f, 1f, 1f); GLES30.glUniform1f(uRound, 1f)
            GLES30.glUniform1f(uSize, (if (rain) 0.0045f else 0.011f) * height * 6f)
            system.points.position(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 16, system.points)
            system.points.position(3)
            GLES30.glVertexAttribPointer(1, 1, GLES30.GL_FLOAT, false, 16, system.points)
            GLES30.glDrawArrays(GLES30.GL_POINTS, 0, system.pointCount)
        }
        GLES30.glDisableVertexAttribArray(0); GLES30.glDisableVertexAttribArray(1)
        GLES30.glDepthMask(true)
    }

    companion object {
        private const val VERTEX = """#version 300 es
uniform mat4 uMvp; uniform mat4 uMv;
layout(location=0) in vec3 aPos; layout(location=1) in vec3 aNrm; layout(location=2) in vec4 aCol;
out vec3 vN; out vec4 vC; out float vH;
void main() { gl_Position = uMvp * vec4(aPos, 1.0); vN = mat3(uMv) * aNrm; vC = aCol; vH = aPos.z; }"""
        private const val FRAGMENT = """#version 300 es
precision mediump float;
in vec3 vN; in vec4 vC; in float vH; out vec4 o;
uniform vec3 uEmit; uniform float uSpec; uniform float uEnv; uniform float uGlass; uniform float uRefl; uniform float uWet;
void main() {
    vec3 n = normalize(vN);
    vec3 l1 = normalize(vec3(-0.45, 0.75, 0.65));
    vec3 l2 = normalize(vec3(0.7, 0.25, 0.35));
    vec3 l3 = normalize(vec3(0.0, 0.3, -0.9));
    float d = max(dot(n, l1), 0.0) * 0.85 + max(dot(n, l2), 0.0) * 0.35 + max(dot(n, l3), 0.0) * 0.25;
    float amb = mix(0.18, 0.42, n.y * 0.5 + 0.5);
    vec3 h = normalize(l1 + vec3(0.0, 0.0, 1.0));
    float sp = pow(max(dot(n, h), 0.0), 48.0) * uSpec;
    vec3 env = mix(vec3(0.02, 0.03, 0.05), vec3(0.55, 0.65, 0.8), n.y * 0.5 + 0.5);
    float fres = pow(1.0 - clamp(n.z, 0.0, 1.0), 3.0);
    vec3 c = vC.rgb * (amb + d) + vec3(sp) + uEmit + env * uEnv * (0.3 + 0.7 * fres);
    float a = 1.0;
    if (uGlass > 0.5) {   // tinted window: reflects the sky, mostly clear in the middle
        c = vec3(0.015, 0.025, 0.04) + env * (0.2 + 0.7 * fres) + vec3(sp) * 1.6;
        a = 0.35 + 0.55 * fres;
    }
    if (uRefl > 0.5) a = (0.42 + 0.25 * uWet) * clamp(1.0 - vH / 0.95, 0.0, 1.0);   // the reflection fades out as it rises
    o = vec4(pow(clamp(c, 0.0, 1.0), vec3(1.0 / 2.2)), a);
}"""
    }
}
