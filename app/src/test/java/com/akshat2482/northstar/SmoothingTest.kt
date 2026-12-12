package com.akshat2482.northstar

import com.akshat2482.northstar.core.*
import org.junit.Assert.*
import org.junit.Test

class SmoothingTest {
    @Test fun roundsAHardCornerAndKeepsEnds() {
        val line = listOf(LngLat(0.0, 0.0), LngLat(0.0, 0.001), LngLat(0.001, 0.001), LngLat(0.001, 0.002))
        val s = smoothCorners(line)
        assertEquals(line.first(), s.points.first())
        assertEquals(line.last(), s.points.last())
        assertTrue(s.points.size > line.size)
        assertEquals(s.points.size - 1, s.segmentSource.size)
        // No turn between neighbouring segments is sharper than the original 90 degrees.
        var worst = 0.0
        for (i in 1 until s.points.size - 1) {
            val d = Math.abs(bearingDifference(bearingBetween(s.points[i], s.points[i + 1]), bearingBetween(s.points[i - 1], s.points[i])))
            worst = maxOf(worst, d)
        }
        assertTrue("worst turn $worst", worst < 40.0)
        assertTrue(s.oldToNew.all { it in s.points.indices })
    }

    @Test fun straightLineIsUntouched() {
        val line = (0..5).map { LngLat(0.0, it * 0.001) }
        assertEquals(line.size, smoothCorners(line).points.size)
    }
}
