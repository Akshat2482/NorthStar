package com.akshat2482.northstar.car

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Rain and snow as real 3D particles in the car's own space (metres, y up, ground at y=0, car about x 1.1..5.9).
 * Drops fall in a box around the car, land on its roof, bonnet and sides (from a coarse height map of the model)
 * or on the ground, and splash / settle there.
 */
class GarageWeather(private val heights: ByteArray?) {
    private val rnd = Random(5)
    private val maxDrops = 700
    private val dx = FloatArray(maxDrops); private val dy = FloatArray(maxDrops); private val dz = FloatArray(maxDrops)
    private val dv = FloatArray(maxDrops); private val dph = FloatArray(maxDrops)
    private val maxP = 900
    private val px = FloatArray(maxP); private val py = FloatArray(maxP); private val pz = FloatArray(maxP)
    private val pvx = FloatArray(maxP); private val pvy = FloatArray(maxP); private val pvz = FloatArray(maxP)
    private val plife = FloatArray(maxP); private val pmax = FloatArray(maxP)
    private var pn = 0
    private val maxR = 36
    private val rx = FloatArray(maxR); private val rz = FloatArray(maxR); private val rage = FloatArray(maxR)
    private var rn = 0
    private var kind = 0

    val lines: java.nio.FloatBuffer = ByteBuffer.allocateDirect((maxDrops * 2 + maxR * 24) * 16).order(ByteOrder.nativeOrder()).asFloatBuffer()
    val points: java.nio.FloatBuffer = ByteBuffer.allocateDirect((maxP + maxDrops) * 16).order(ByteOrder.nativeOrder()).asFloatBuffer()
    var lineCount = 0; private set
    var pointCount = 0; private set

    private fun surface(x: Float, z: Float): Float {
        val h = heights ?: return 0f
        val ix = ((x - 1.1f) / 0.1f).toInt(); val iz = ((z + 1.1f) / 0.1f).toInt()   // grid is stored by the model's y = -z
        if (ix !in 0..47 || iz !in 0..21) return 0f
        val v = h[ix * 22 + (21 - iz)].toInt() and 0xff
        return v / 100f
    }

    private fun respawn(i: Int, anywhere: Boolean) {
        dx[i] = 0.3f + rnd.nextFloat() * 6.6f
        dz[i] = (rnd.nextFloat() - 0.5f) * 6.4f
        dy[i] = if (anywhere) rnd.nextFloat() * 5.5f else 5.5f + rnd.nextFloat() * 0.5f
        dv[i] = 0.7f + rnd.nextFloat() * 0.6f
        dph[i] = rnd.nextFloat() * 6.28f
    }

    private fun spawn(x: Float, y: Float, z: Float, vx: Float, vy: Float, vz: Float, life: Float) {
        if (pn >= maxP) return
        px[pn] = x; py[pn] = y; pz[pn] = z; pvx[pn] = vx; pvy[pn] = vy; pvz[pn] = vz
        plife[pn] = life; pmax[pn] = life; pn++
    }

    fun step(dt: Float, weather: Int, t: Float) {
        if (weather != kind) {
            kind = weather; pn = 0; rn = 0
            for (i in 0 until maxDrops) respawn(i, true)
        }
        lines.clear(); points.clear(); lineCount = 0; pointCount = 0
        if (kind == 0) return
        val rain = kind == 1
        val count = if (rain) maxDrops else 480
        for (i in 0 until count) {
            if (rain) {
                dy[i] -= dt * (8f + dv[i] * 3f); dx[i] -= dt * 0.8f
            } else {
                dy[i] -= dt * (0.55f + dv[i] * 0.5f)
                dx[i] += dt * (0.25f * sin(t * 0.8f + dph[i]) - 0.15f); dz[i] += dt * 0.25f * cos(t * 0.7f + dph[i])
            }
            val ground = surface(dx[i], dz[i])
            if (dy[i] <= ground) {
                val onCar = ground > 0.05f
                if (rain) {
                    for (k in 0 until if (onCar) 2 else 1) {
                        if (rnd.nextFloat() < 0.45f) continue
                        val a = rnd.nextFloat() * (2 * PI).toFloat(); val sp = 0.12f + rnd.nextFloat() * 0.25f
                        spawn(dx[i], ground + 0.01f, dz[i], cos(a) * sp, 0.45f + rnd.nextFloat() * 0.6f, sin(a) * sp, 0.14f + rnd.nextFloat() * 0.1f)
                    }
                    if (!onCar && rn < maxR && rnd.nextFloat() < 0.35f) { rx[rn] = dx[i]; rz[rn] = dz[i]; rage[rn] = 0f; rn++ }
                } else {
                    spawn(dx[i], ground + 0.015f, dz[i], 0f, 0f, 0f, if (onCar) 3.5f else 5f)   // the flake settles, then melts away
                }
                respawn(i, false)
                continue
            }
            if (dy[i] > 7f) continue
            if (rain) {
                lines.put(dx[i]).put(dy[i]).put(dz[i]).put(0.5f)
                lines.put(dx[i] + 0.8f * 0.045f).put(dy[i] + 0.38f).put(dz[i]).put(0.05f)
                lineCount += 2
            } else {
                points.put(dx[i]).put(dy[i]).put(dz[i]).put(0.95f); pointCount++
            }
        }
        // splashes / settled flakes
        var w = 0
        for (i in 0 until pn) {
            plife[i] -= dt
            if (plife[i] <= 0f) continue
            if (rain) {
                pvy[i] -= 9.8f * dt
                px[i] += pvx[i] * dt; py[i] += pvy[i] * dt; pz[i] += pvz[i] * dt
                if (py[i] < 0f) continue
            }
            if (w != i) {
                px[w] = px[i]; py[w] = py[i]; pz[w] = pz[i]; pvx[w] = pvx[i]; pvy[w] = pvy[i]; pvz[w] = pvz[i]
                plife[w] = plife[i]; pmax[w] = pmax[i]
            }
            val a = (plife[w] / pmax[w]).coerceIn(0f, 1f)
            if (pointCount < maxP + maxDrops) { points.put(px[w]).put(py[w]).put(pz[w]).put(if (rain) a * 0.8f else minOf(1f, a * 2.5f) * 0.95f); pointCount++ }
            w++
        }
        pn = w
        // ripples on the wet ground
        var rw = 0
        for (i in 0 until rn) {
            rage[i] += dt
            if (rage[i] > 0.7f) continue
            rx[rw] = rx[i]; rz[rw] = rz[i]; rage[rw] = rage[i]
            val rad = 0.05f + rage[rw] * 0.55f; val a = (1f - rage[rw] / 0.7f) * 0.45f
            for (s in 0 until 12) {
                val a0 = s * (2 * PI).toFloat() / 12f; val a1 = (s + 1) * (2 * PI).toFloat() / 12f
                lines.put(rx[rw] + cos(a0) * rad).put(0.012f).put(rz[rw] + sin(a0) * rad).put(a)
                lines.put(rx[rw] + cos(a1) * rad).put(0.012f).put(rz[rw] + sin(a1) * rad).put(a)
                lineCount += 2
            }
            rw++
        }
        rn = rw
        lines.position(0); points.position(0)
    }
}
