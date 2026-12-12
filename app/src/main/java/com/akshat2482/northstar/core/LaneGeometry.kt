package com.akshat2482.northstar.core

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

private const val M_PER_DEG = 111320.0
const val LANE_WIDTH = 3.6 // metres, a typical US lane

/** A road from OpenStreetMap, [points] in the direction traffic travels when [oneway]. */
data class RoadWay(
    val points: List<LngLat>,
    val highway: String,
    val oneway: Boolean,
    /** Lanes in the direction of the way. */
    val forward: Int,
    /** Lanes against it; 0 on one-way roads. */
    val backward: Int,
    /** False when OpenStreetMap has no lane count and the number is a guess. */
    val counted: Boolean,
)

/** One painted line: an [edge] of the road, a [divider] between lanes, or the [center] line. */
data class LaneLine(val points: List<LngLat>, val kind: String)

/** A painted turn arrow in one lane; [on] when that lane can be used for the route's turn. */
data class LaneArrow(val point: LngLat, val heading: Double, val indications: List<String>, val on: Boolean) {
    val image: String get() = "lane-" + indications.joinToString("+") + if (on) "-on" else "-off"
}

object LaneGeometry {
    /** Moves a line sideways: positive [meters] is to the right of the direction it runs. */
    fun offset(points: List<LngLat>, meters: Double): List<LngLat> {
        if (points.size < 2) return points
        val lat0 = points[points.size / 2].lat
        val lngScale = M_PER_DEG * max(0.01, cos(Math.toRadians(lat0)))
        // Unit direction of each segment in metres (x east, y north).
        val dirs = (1 until points.size).map { i ->
            val dx = (points[i].lng - points[i - 1].lng) * lngScale
            val dy = (points[i].lat - points[i - 1].lat) * M_PER_DEG
            val length = hypot(dx, dy)
            if (length > 0) Pair(dx / length, dy / length) else Pair(0.0, 0.0)
        }
        return points.mapIndexed { i, p ->
            val before = dirs[max(0, i - 1)]
            val after = dirs[min(dirs.size - 1, i)]
            // Right-hand normal of a direction (dx, dy) is (dy, -dx); average the two at a corner.
            var nx = before.second + after.second
            var ny = -(before.first + after.first)
            val length = hypot(nx, ny)
            if (length < 1e-9) {
                nx = after.second; ny = -after.first
            } else {
                nx /= length; ny /= length
                // Keep the offset width constant around a bend, but cap it on sharp corners.
                val cosHalf = nx * after.second + ny * -after.first
                val stretch = if (cosHalf > 0.5) 1.0 / cosHalf else 2.0
                nx *= stretch; ny *= stretch
            }
            LngLat(p.lng + nx * meters / lngScale, p.lat + ny * meters / M_PER_DEG)
        }
    }

    /** The painted lines of one road: edges, dividers between lanes, and a centre line if two-way. */
    fun lines(road: RoadWay): List<LaneLine> {
        val out = ArrayList<LaneLine>()
        val right = road.forward * LANE_WIDTH
        if (road.oneway) {
            // One-way roads are drawn centred on the way, so the route line runs down the middle.
            val half = right / 2
            out += LaneLine(offset(road.points, -half), "edge")
            out += LaneLine(offset(road.points, half), "edge")
            for (k in 1 until road.forward) out += LaneLine(offset(road.points, -half + k * LANE_WIDTH), "divider")
        } else {
            out += LaneLine(road.points, "center")
            out += LaneLine(offset(road.points, right), "edge")
            for (k in 1 until road.forward) out += LaneLine(offset(road.points, k * LANE_WIDTH), "divider")
            out += LaneLine(offset(road.points, -road.backward * LANE_WIDTH), "edge")
            for (k in 1 until road.backward) out += LaneLine(offset(road.points, -k * LANE_WIDTH), "divider")
        }
        return out
    }

    /** [points] with extra points so no two are more than [step] metres apart. */
    fun densify(points: List<LngLat>, step: Double = 4.0): List<LngLat> {
        if (points.size < 2) return points
        val out = ArrayList<LngLat>()
        for (i in 0 until points.size - 1) {
            val a = points[i]; val b = points[i + 1]
            val pieces = maxOf(1, Math.ceil(distanceBetween(a, b) / step).toInt())
            for (k in 0 until pieces) {
                val t = k.toDouble() / pieces
                out += LngLat(a.lng + (b.lng - a.lng) * t, a.lat + (b.lat - a.lat) * t)
            }
        }
        out += points.last()
        return out
    }

    /** Moves each point sideways (positive = to the right of travel) by its own distance in [meters]. */
    fun offsetEach(points: List<LngLat>, meters: List<Double>): List<LngLat> {
        if (points.size < 2) return points
        val ky = 111320.0
        val kx = 111320.0 * maxOf(0.01, Math.cos(Math.toRadians(points[0].lat)))
        return points.indices.map { i ->
            val a = points[maxOf(0, i - 1)]
            val b = points[minOf(points.size - 1, i + 1)]
            val dx = (b.lng - a.lng) * kx
            val dy = (b.lat - a.lat) * ky
            val len = Math.hypot(dx, dy)
            val m = meters[i]
            if (len < 1e-6 || m == 0.0) points[i]
            else LngLat(points[i].lng + dy / len * m / kx, points[i].lat - dx / len * m / ky)
        }
    }

    /** The outline of the road's paved width as a closed ring, for painting the surface. */
    fun surface(road: RoadWay): List<LngLat> {
        if (road.points.size < 2) return emptyList()
        val left: Double
        val right: Double
        if (road.oneway) { left = -road.forward * LANE_WIDTH / 2; right = road.forward * LANE_WIDTH / 2 }
        else { left = -road.backward * LANE_WIDTH; right = road.forward * LANE_WIDTH }
        val l = offset(road.points, left)
        val r = offset(road.points, right)
        return l + r.reversed() + l.first()
    }

    /** Convex outline of [points]; used to fill the square of road where two roads meet. */
    fun hull(points: List<LngLat>): List<LngLat> {
        if (points.size < 3) return emptyList()
        val sorted = points.sortedWith(compareBy({ it.lng }, { it.lat }))
        fun cross(o: LngLat, a: LngLat, b: LngLat) = (a.lng - o.lng) * (b.lat - o.lat) - (a.lat - o.lat) * (b.lng - o.lng)
        val lower = ArrayList<LngLat>()
        for (p in sorted) { while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), p) <= 0) lower.removeAt(lower.size - 1); lower.add(p) }
        val upper = ArrayList<LngLat>()
        for (p in sorted.reversed()) { while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), p) <= 0) upper.removeAt(upper.size - 1); upper.add(p) }
        val ring = lower.dropLast(1) + upper.dropLast(1)
        return if (ring.size >= 3) ring + ring.first() else emptyList()
    }

    /** The road the route is on at [point], heading [heading]; null when none is close enough. */
    fun roadAt(point: LngLat, heading: Double, roads: List<RoadWay>): RoadWay? =
        roads.mapNotNull { road ->
            val metrics = RouteMetrics(road.points)
            val match = metrics.match(point) ?: return@mapNotNull null
            val along = metrics.poseAt(match.alongRoute).heading
            val against = kotlin.math.abs(bearingDifference(heading, along)) > 90
            // One-way roads only count when they run the way the route does.
            if (match.distance > 15 || (road.oneway && against)) null else Pair(road, match.distance)
        }.minByOrNull { it.second }?.first

    /**
     * One line along each lane the route can use for its next manoeuvre ([lanes] run left to right),
     * offset sideways from [approach], the route's own line on the road.
     */
    fun usableLanes(approach: List<LngLat>, lanes: List<Lane>, oneway: Boolean): List<List<LngLat>> =
        lanes.withIndex().filter { it.value.valid }.map { (i, _) -> offset(approach, laneShift(i, lanes.size, oneway)) }

    /** How far lane [index] (counted from the left) sits to the right of the route line. */
    fun laneShift(index: Int, count: Int, oneway: Boolean): Double =
        // One-way roads are drawn centred on the route line; two-way lanes start at the centre line.
        if (oneway) (index - (count - 1) / 2.0) * LANE_WIDTH else (index + 0.5) * LANE_WIDTH

    /**
     * The lane carpet to follow through a turn: along the lane on the approach ([approach], offset by
     * [shifts]), across the corner, and onto the exit road ([exit], offset by [exitShift]).
     */
    fun carpet(approach: List<LngLat>, exit: List<LngLat>, shift: Double, exitShift: Double): List<LngLat> {
        val a = offset(approach, shift)
        if (exit.size < 2) return a
        return a + offset(exit, exitShift)
    }

    /** The turn arrow painted in each lane, [at] metres along the route, just before the junction. */
    fun arrows(metrics: RouteMetrics, at: Double, lanes: List<Lane>, oneway: Boolean): List<LaneArrow> {
        val before = metrics.poseAt(at - 2).point
        val after = metrics.poseAt(at + 2).point
        val heading = metrics.poseAt(at).heading
        return lanes.mapIndexedNotNull { i, lane ->
            val marks = lane.indications.filter { it != "none" }
            if (marks.isEmpty()) return@mapIndexedNotNull null
            val moved = offset(listOf(before, after), laneShift(i, lanes.size, oneway))
            LaneArrow(LngLat((moved[0].lng + moved[1].lng) / 2, (moved[0].lat + moved[1].lat) / 2), heading, marks, lane.valid)
        }
    }

    fun lines(roads: List<RoadWay>): List<LaneLine> = roads.flatMap { lines(it) }

    /** Lane counts from OpenStreetMap tags; guesses by road type when the tags are missing. */
    fun counts(highway: String, oneway: Boolean, lanes: Int?, forward: Int?, backward: Int?): Triple<Int, Int, Boolean> {
        if (oneway) {
            val count = lanes ?: forward
            return if (count != null) Triple(count.coerceIn(1, 8), 0, true)
            else Triple(if (highway == "motorway" || highway == "trunk") 2 else 1, 0, false)
        }
        if (forward != null && backward != null) return Triple(forward.coerceIn(1, 6), backward.coerceIn(1, 6), true)
        if (lanes != null) {
            val f = forward ?: (lanes + 1) / 2
            return Triple(f.coerceIn(1, 6), (backward ?: (lanes - f)).coerceIn(1, 6), true)
        }
        return Triple(1, 1, false)
    }
}
