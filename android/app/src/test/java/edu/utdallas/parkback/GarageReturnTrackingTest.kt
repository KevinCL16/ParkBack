package edu.utdallas.parkback

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class GarageReturnTrackingTest {
    private val reference = ReturnRoute3D("test", listOf(RouteNode(0.0, 0.0, null), RouteNode(0.0, 80.0, null)), emptyList())

    private fun walk(metres: Int, degrees: Double): List<TrajectoryPoint> {
        val a = Math.toRadians(degrees)
        return (0..metres).map { i -> TrajectoryPoint(i * 500_000_000L, i * sin(a), i * cos(a)) }
    }

    @Test fun onlySelectsAfterTwoAgreeingPrefixesAndNeverUsesFutureSteps() {
        val tracking = GarageReturnTracking(reference, reference)
        assertFalse(tracking.update(walk(15, 15.0), walk(15, 0.0), null).usesRelative)
        assertNull(tracking.decisionM)
        assertTrue(tracking.update(walk(20, 15.0), walk(20, 0.0), null).usesRelative)
        assertEquals(20, tracking.decisionM)
        val inBatch = GarageReturnTracking(reference, reference)
        assertEquals(tracking.update(walk(64, 15.0), walk(64, 0.0), null).points,
            inBatch.update(walk(64, 15.0), walk(64, 0.0), null).points)
        assertEquals(20, inBatch.decisionM)
    }

    @Test fun keepsCompassForAWellMatchedCompassRouteAndAnOffRouteWalk() {
        val goodCompass = GarageReturnTracking(reference, reference)
        assertFalse(goodCompass.update(walk(65, 0.0), walk(65, 15.0), null).usesRelative)
        assertEquals(20, goodCompass.decisionM)
        val offRoute = GarageReturnTracking(reference, reference)
        assertFalse(offRoute.update(walk(65, 85.0), walk(65, 115.0), null).usesRelative)
        assertNull(offRoute.decisionM)
        assertNull(GarageReturnTracking(reference, null).also {
            assertFalse(it.update(walk(65, 0.0), null, null).usesRelative)
        }.decisionM)
    }
}
