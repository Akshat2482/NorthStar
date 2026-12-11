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

    @Test fun readsTheSpeedLimitForTheCurrentRoad() {
        val limited = route.copy(speedLimits = listOf(25, 45))
        val guidance = Guidance(limited)
        assertEquals(25, guidance.speedLimit)
        guidance.update(LngLat(0.001, 0.0005), 5.0)
        assertEquals(45, guidance.speedLimit)
        assertNull(Guidance(route).speedLimit)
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

class LaneGeometryTest {
    private val east = listOf(LngLat(0.0, 0.0), LngLat(0.001, 0.0), LngLat(0.002, 0.0))

    @Test fun offsetsToTheRightOfTravel() {
        // Heading east, right is south: the latitude drops by 3.6 m.
        val moved = LaneGeometry.offset(east, 3.6)
        assertEquals(-3.6 / 111320.0, moved[1].lat, 1e-9)
        assertEquals(east[1].lng, moved[1].lng, 1e-9)
        assertEquals(3.6 / 111320.0, LaneGeometry.offset(east, -3.6)[0].lat, 1e-9)
    }

    @Test fun drawsOneLineMoreThanLanesOnAOneWayRoad() {
        val road = RoadWay(east, "motorway", true, 3, 0, true)
        val lines = LaneGeometry.lines(road)
        assertEquals(2, lines.count { it.kind == "edge" })
        assertEquals(2, lines.count { it.kind == "divider" })
    }

    @Test fun twoWayRoadsGetACentreLine() {
        val lines = LaneGeometry.lines(RoadWay(east, "primary", false, 2, 2, true))
        assertEquals(1, lines.count { it.kind == "center" })
        assertEquals(2, lines.count { it.kind == "divider" })
        assertEquals(2, lines.count { it.kind == "edge" })
    }

    @Test fun readsLaneCounts() {
        assertEquals(Triple(3, 0, true), LaneGeometry.counts("motorway", true, 3, null, null))
        assertEquals(Triple(2, 2, true), LaneGeometry.counts("primary", false, 4, null, null))
        assertEquals(Triple(2, 0, false), LaneGeometry.counts("motorway", true, null, null, null))
    }
}

class LaneHighlightTest {
    private val east = listOf(LngLat(0.0, 0.0), LngLat(0.001, 0.0), LngLat(0.002, 0.0))

    @Test fun highlightsOnlyTheUsableLanes() {
        val lanes = listOf(Lane(listOf("left"), true, "left"), Lane(listOf("straight"), false, null), Lane(listOf("straight"), false, null))
        val lines = LaneGeometry.usableLanes(east, lanes, true)
        assertEquals(1, lines.size)
        // Left of an eastbound road is north: the leftmost of three lanes sits one lane width up.
        assertEquals(3.6 / 111320.0, lines[0][1].lat, 1e-9)
    }

    @Test fun twoWayLanesStartAtTheCentreLine() {
        val lanes = listOf(Lane(listOf("straight"), true, null), Lane(listOf("right"), true, "right"))
        val lines = LaneGeometry.usableLanes(east, lanes, false)
        assertEquals(-1.8 / 111320.0, lines[0][1].lat, 1e-9)
        assertEquals(-5.4 / 111320.0, lines[1][1].lat, 1e-9)
    }

    @Test fun findsTheRoadTheRouteIsOn() {
        val north = RoadWay(listOf(LngLat(0.0005, -0.001), LngLat(0.0005, 0.001)), "primary", true, 2, 0, true)
        val along = RoadWay(east, "primary", true, 2, 0, true)
        assertEquals(along, LaneGeometry.roadAt(LngLat(0.001, 0.00002), 90.0, listOf(north, along)))
        // A one-way road running the other way is not the road being driven.
        assertNull(LaneGeometry.roadAt(LngLat(0.001, 0.00002), 270.0, listOf(along)))
    }

    @Test fun slicesTheRoute() {
        val metrics = RouteMetrics(east)
        val part = metrics.slice(50.0, 150.0)
        assertEquals(3, part.size)
        assertEquals(0.001, part[1].lng, 1e-9)
    }
}

class LaneArrowTest {
    private val east = RouteMetrics(listOf(LngLat(0.0, 0.0), LngLat(0.002, 0.0)))

    @Test fun paintsAnArrowInEveryLaneThatHasOne() {
        val lanes = listOf(
            Lane(listOf("left"), true, "left"),
            Lane(listOf("straight", "right"), false, null),
            Lane(listOf("none"), false, null),
        )
        val arrows = LaneGeometry.arrows(east, 100.0, lanes, true)
        assertEquals(2, arrows.size)
        assertEquals(90.0, arrows[0].heading, 0.1)
        assertEquals("lane-left-on", arrows[0].image)
        assertEquals("lane-straight+right-off", arrows[1].image)
        // The left lane of an eastbound one-way road is the northern one.
        assertTrue(arrows[0].point.lat > arrows[1].point.lat)
    }
}
