package com.akshat2482.northstar.core

import kotlin.math.abs
import kotlin.math.min

/** A route line with its sharp corners rounded off, and how it maps back to the original. */
class Smoothed(
    val points: List<LngLat>,
    /** For each segment of [points], the segment of the original line it came from. */
    val segmentSource: IntArray,
    /** For each original point, the index of the matching point in [points]. */
    val oldToNew: IntArray,
)

private fun blend(a: LngLat, b: LngLat, f: Double) = LngLat(a.lng + (b.lng - a.lng) * f, a.lat + (b.lat - a.lat) * f)

/**
 * Road data joins streets at hard angles that no car follows. This swaps each sharp corner for a
 * short curve so the route line and the arrow glide round it instead of snapping.
 */
fun smoothCorners(points: List<LngLat>, radius: Double = 16.0, minTurn: Double = 12.0): Smoothed {
    val n = points.size
    if (n < 3) return Smoothed(points, IntArray(maxOf(n - 1, 0)) { it }, IntArray(n) { it })
    val out = ArrayList<LngLat>(n + 32)
    val source = ArrayList<Int>(n + 32)
    val oldToNew = IntArray(n)
    out.add(points[0])
    for (i in 1 until n - 1) {
        val prev = points[i - 1]
        val v = points[i]
        val next = points[i + 1]
        val lenIn = distanceBetween(prev, v)
        val lenOut = distanceBetween(v, next)
        val turn = abs(bearingDifference(bearingBetween(v, next), bearingBetween(prev, v)))
        val r = min(radius, min(lenIn, lenOut) * 0.45)
        if (turn < minTurn || turn > 150 || r < 1.5) {
            out.add(v); source.add(i - 1)
            oldToNew[i] = out.size - 1
            continue
        }
        val a = blend(v, prev, r / lenIn)
        val b = blend(v, next, r / lenOut)
        out.add(a); source.add(i - 1)
        val steps = 6
        for (k in 1 until steps) {
            val t = k / steps.toDouble()
            val u = 1 - t
            out.add(LngLat(u * u * a.lng + 2 * u * t * v.lng + t * t * b.lng, u * u * a.lat + 2 * u * t * v.lat + t * t * b.lat))
            source.add(if (t <= 0.5) i - 1 else i)
            if (k == steps / 2) oldToNew[i] = out.size - 1
        }
        out.add(b); source.add(i)
    }
    out.add(points[n - 1]); source.add(n - 2)
    oldToNew[n - 1] = out.size - 1
    return Smoothed(out, source.toIntArray(), oldToNew)
}
