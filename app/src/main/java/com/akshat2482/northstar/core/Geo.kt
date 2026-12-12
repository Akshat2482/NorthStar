package com.akshat2482.northstar.core

import kotlin.math.*

private const val EARTH_RADIUS = 6371000.0
private const val METERS_PER_DEGREE = 111320.0

fun distanceBetween(a: LngLat, b: LngLat): Double {
    val lat1 = Math.toRadians(a.lat)
    val lat2 = Math.toRadians(b.lat)
    val dLat = lat2 - lat1
    val dLng = Math.toRadians(b.lng - a.lng)
    val h = sin(dLat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLng / 2).pow(2)
    return EARTH_RADIUS * 2 * atan2(sqrt(h), sqrt(1 - h))
}

fun bearingBetween(from: LngLat, to: LngLat): Double {
    val lat1 = Math.toRadians(from.lat)
    val lat2 = Math.toRadians(to.lat)
    val dLng = Math.toRadians(to.lng - from.lng)
    val y = sin(dLng) * cos(lat2)
    val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLng)
    return normalizeBearing(Math.toDegrees(atan2(y, x)))
}

fun normalizeBearing(bearing: Double): Double = (bearing % 360 + 360) % 360

fun bearingDifference(target: Double, current: Double): Double =
    normalizeBearing(target - current + 180) - 180

fun smoothBearing(current: Double, target: Double, weight: Double): Double =
    normalizeBearing(current + bearingDifference(target, current) * weight)

/** Point [meters] ahead of [from] along [bearing]; used to keep the vehicle low on screen. */
fun offsetPoint(from: LngLat, bearing: Double, meters: Double): LngLat {
    val radians = Math.toRadians(bearing)
    val lngScale = METERS_PER_DEGREE * max(0.01, cos(Math.toRadians(from.lat)))
    return LngLat(
        from.lng + meters * sin(radians) / lngScale,
        from.lat + meters * cos(radians) / METERS_PER_DEGREE,
    )
}

data class RouteMatch(val distance: Double, val alongRoute: Double)
data class Pose(val point: LngLat, val heading: Double, val segmentEnd: Int)

class RouteMetrics(val points: List<LngLat>) {
    val cumulative = DoubleArray(points.size).also {
        for (i in 1 until points.size) it[i] = it[i - 1] + distanceBetween(points[i - 1], points[i])
    }
    val total: Double get() = if (cumulative.isEmpty()) 0.0 else cumulative.last()

    fun poseAt(distance: Double): Pose {
        if (points.size < 2) return Pose(points.firstOrNull() ?: LngLat(0.0, 0.0), 0.0, 0)
        val along = distance.coerceIn(0.0, total)
        var low = 1
        var high = cumulative.size - 1
        while (low < high) {
            val middle = (low + high) / 2
            if (cumulative[middle] <= along) low = middle + 1 else high = middle
        }
        val from = points[low - 1]
        val to = points[low]
        val length = cumulative[low] - cumulative[low - 1]
        val fraction = if (length > 0) (along - cumulative[low - 1]) / length else 0.0
        val point = LngLat(from.lng + (to.lng - from.lng) * fraction, from.lat + (to.lat - from.lat) * fraction)
        return Pose(point, bearingBetween(from, to), low)
    }

    fun match(location: LngLat): RouteMatch? {
        if (points.size < 2) return null
        val lngScale = METERS_PER_DEGREE * cos(Math.toRadians(location.lat))
        var closest = Double.MAX_VALUE
        var along = 0.0
        for (i in 1 until points.size) {
            val from = points[i - 1]
            val to = points[i]
            val sx = (to.lng - from.lng) * lngScale
            val sy = (to.lat - from.lat) * METERS_PER_DEGREE
            val px = (location.lng - from.lng) * lngScale
            val py = (location.lat - from.lat) * METERS_PER_DEGREE
            val lengthSquared = sx * sx + sy * sy
            val fraction = if (lengthSquared > 0) ((px * sx + py * sy) / lengthSquared).coerceIn(0.0, 1.0) else 0.0
            val distance = hypot(px - sx * fraction, py - sy * fraction)
            if (distance < closest) {
                closest = distance
                along = cumulative[i - 1] + (cumulative[i] - cumulative[i - 1]) * fraction
            }
        }
        return RouteMatch(closest, along)
    }

    /** The stretch of the route between two distances along it. */
    fun slice(from: Double, to: Double): List<LngLat> {
        if (points.size < 2 || to <= from) return emptyList()
        val start = poseAt(from)
        val end = poseAt(to)
        return listOf(start.point) + points.subList(start.segmentEnd, end.segmentEnd) + end.point
    }

    /** The part of the route still ahead of [distance]. */
    fun remainingFrom(distance: Double): List<LngLat> {
        if (points.size < 2) return points
        val pose = poseAt(distance)
        return listOf(pose.point) + points.subList(pose.segmentEnd, points.size)
    }
}

/** The page's drive-camera turning: ignore wobble under 2 degrees, then ease into the turn. */
class TurnCamera(var bearing: Double = 0.0) {
    private var turning = false

    fun reset(heading: Double) {
        bearing = normalizeBearing(heading)
        turning = false
    }

    fun follow(heading: Double, rate: Double): Double {
        if (kotlin.math.abs(bearingDifference(heading, bearing)) > 2.0) turning = true
        if (turning) {
            val remaining = bearingDifference(heading, bearing)
            bearing = normalizeBearing(bearing + remaining * rate)
            if (kotlin.math.abs(remaining) < 2.0) turning = false
        }
        return bearing
    }
}

/** Shortest distance in metres from [p] to the polyline [line]. */
fun distanceToLine(p: LngLat, line: List<LngLat>): Double {
    if (line.size < 2) return Double.MAX_VALUE
    val kx = METERS_PER_DEGREE * cos(Math.toRadians(p.lat))
    var best = Double.MAX_VALUE
    for (i in 0 until line.size - 1) {
        val ax = (line[i].lng - p.lng) * kx
        val ay = (line[i].lat - p.lat) * METERS_PER_DEGREE
        val bx = (line[i + 1].lng - p.lng) * kx
        val by = (line[i + 1].lat - p.lat) * METERS_PER_DEGREE
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else ((-ax * dx - ay * dy) / len2).coerceIn(0.0, 1.0)
        best = min(best, hypot(ax + t * dx, ay + t * dy))
    }
    return best
}
