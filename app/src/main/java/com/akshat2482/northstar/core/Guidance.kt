package com.akshat2482.northstar.core

/** Tracks progress along one route and which maneuver comes next. */
class Guidance(val route: Route) {
    val metrics = RouteMetrics(route.points)
    private val stepAlong: List<Double>

    var progress = 0.0
        private set
    var stepIndex = if (route.steps.size > 1) 1 else 0
        private set
    private var offRouteFixes = 0

    /** True when the last GPS fix was close enough to be drawn on the route's road. */
    var onRoute = false
        private set

    init {
        // Where each maneuver sits along the line, searched forward so loops stay in order.
        var from = 0
        stepAlong = route.steps.map { step ->
            var best = from
            var bestDistance = Double.MAX_VALUE
            for (i in from until route.points.size) {
                val d = distanceBetween(route.points[i], step.maneuver.location)
                if (d < bestDistance) { bestDistance = d; best = i }
                if (d < 1.0) break
            }
            from = best
            if (route.points.isEmpty()) 0.0 else metrics.cumulative[best]
        }
    }

    val nextStep: Step? get() = route.steps.getOrNull(stepIndex)

    val distanceToNext: Double
        get() = if (route.steps.isEmpty()) 0.0 else (stepAlong[stepIndex] - progress).coerceAtLeast(0.0)

    private val fractionLeft: Double
        get() = if (metrics.total > 0) 1.0 - progress / metrics.total else 0.0

    val remainingMeters: Double get() = route.distance * fractionLeft
    val remainingSeconds: Double get() = route.duration * fractionLeft
    val arrived: Boolean get() = metrics.total > 0 && metrics.total - progress < 30

    /** Where the vehicle is along the road, and which way the road points there. */
    val pose: Pose get() = metrics.poseAt(progress)

    fun advanceTo(distance: Double) {
        progress = maxOf(progress, distance.coerceAtMost(metrics.total))
        while (stepIndex < route.steps.size - 1 && stepAlong[stepIndex] - progress < 15) stepIndex++
    }

    /** Feeds a GPS fix. Returns true when two fixes in a row are off the route. */
    fun update(location: LngLat, accuracy: Double): Boolean {
        val match = metrics.match(location) ?: return false
        onRoute = match.distance <= maxOf(45.0, accuracy * 1.5)
        if (!onRoute) {
            offRouteFixes++
            return offRouteFixes >= 2
        }
        offRouteFixes = 0
        advanceTo(match.alongRoute)
        return false
    }
}
