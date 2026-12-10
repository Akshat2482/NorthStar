package com.akshat2482.northstar

import com.akshat2482.northstar.core.*
import org.junit.Assert.*
import org.junit.Test

class GuidanceTest {
    private val points = listOf(LngLat(0.0, 0.0), LngLat(0.001, 0.0), LngLat(0.001, 0.001))
    private fun step(type: String, mod: String?, at: LngLat) = Step("Main St", 100.0, Maneuver(type, mod, at))
    private val route = Route(
        points, 222.4, 60.0,
        listOf(step("depart", null, points[0]), step("turn", "left", points[1]), step("arrive", null, points[2])),
    )

    @Test fun matchesSegmentsNotJustVertices() {
        val match = RouteMetrics(points).match(LngLat(0.0005, 0.00005))!!
        assertEquals(5.56, match.distance, 0.2)
        assertEquals(55.6, match.alongRoute, 0.2)
    }

    @Test fun advancesToNextManeuver() {
        val guidance = Guidance(route)
        assertEquals("turn", guidance.nextStep!!.maneuver.type)
        guidance.update(LngLat(0.001, 0.0002), 5.0)
        assertEquals("arrive", guidance.nextStep!!.maneuver.type)
        assertFalse(guidance.arrived)
        guidance.update(points[2], 5.0)
        assertTrue(guidance.arrived)
    }

    @Test fun needsTwoOffRouteFixesToReroute() {
        val guidance = Guidance(route)
        val away = LngLat(0.0, 0.002)
        assertFalse(guidance.update(away, 5.0))
        assertTrue(guidance.update(away, 5.0))
    }

    @Test fun snapsTheVehicleToTheRoad() {
        val guidance = Guidance(route)
        guidance.update(LngLat(0.0005, 0.0003), 5.0) // about 33 m to the side, as from indoors
        assertTrue(guidance.onRoute)
        assertEquals(0.0, guidance.pose.point.lat, 1e-6)
        assertEquals(90.0, guidance.pose.heading, 0.1)
        guidance.update(LngLat(0.0005, 0.002), 5.0)
        assertFalse(guidance.onRoute)
    }

    @Test fun reroutesSoonAfterAWrongTurn() {
        val guidance = Guidance(route)
        // Heading north, 22 m up a side street, while the route here runs east.
        val side = LngLat(0.0005, 0.0002)
        assertFalse(guidance.update(side, 5.0, 0.0))
        assertFalse(guidance.update(side, 5.0, 0.0))
        assertTrue(guidance.update(side, 5.0, 0.0))
    }

    @Test fun doesNotRerouteWhileFollowingTheRoad() {
        val guidance = Guidance(route)
        repeat(5) { assertFalse(guidance.update(LngLat(0.0005, 0.0002), 5.0, 90.0)) }
        assertTrue(guidance.onRoute)
    }

    @Test fun cameraTurnsLikeThePage() {
        val camera = TurnCamera()
        assertEquals(0.0, camera.follow(1.5, 0.42), 0.001)
        assertEquals(37.8, camera.follow(90.0, 0.42), 0.001)
        assertEquals(82.17, camera.follow(90.0, 0.85), 0.001)
    }

    @Test fun bearingsAndFormatting() {
        assertEquals(90.0, bearingBetween(points[0], points[1]), 0.01)
        assertEquals(-20.0, bearingDifference(350.0, 10.0), 0.001)
        assertEquals("1 hr 5 min", formatDuration(3900.0))
        assertEquals("Turn left onto Main St", maneuverLabel(route.steps[1].maneuver, "Main St"))
    }
}
