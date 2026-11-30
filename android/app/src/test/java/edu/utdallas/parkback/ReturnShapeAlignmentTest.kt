package edu.utdallas.parkback

import kotlin.math.hypot
import org.junit.Assert.*
import org.junit.Test

/** Synthetic geometry tests for the live display path. */
class ReturnShapeAlignmentTest {
    private val nodes = (0..140).map { i ->
        val metre = i * .5
        RouteNode((metre - 28.0).coerceAtLeast(0.0), metre.coerceAtMost(28.0),
            (metre - 20.0).coerceIn(0.0, 17.0) * .18)
    }
    private val route = ReturnRoute3D("synthetic", nodes, emptyList())
    private val raw = nodes.mapIndexed { i, node ->
        TrajectoryPoint(i * 500_000_000L, node.eastM + (i / 20.0).coerceAtMost(1.0) * 2.0, node.northM)
    }

    private fun heights(count: Int, inverted: Boolean = false, stale: Boolean = false): HeightTrace =
        HeightTrace(raw.take(count).mapIndexed { i, point ->
            HeightPoint(point.timestampNs, 5.0 + nodes[i].upM!! * if (inverted) -1 else 1)
        }, 1000.0, if (stale) 3.0 else 0.0, emptyList())

    @Test fun jointMatchLowersDriftWithoutRewritingAlreadyDisplayedPoints() {
        val live = ReturnPathAlignment(route)
        val prefix = live.update(raw.take(57), heights(57)).toList()
        val final = live.update(raw, heights(raw.size))
        val baseline = ReturnPathAlignment(route).update(raw)
        val goal = nodes.last()
        assertEquals(prefix, final.take(prefix.size))
        assertEquals(ReturnPathAlignment(route).update(raw, heights(raw.size)), final)
        val before = hypot(baseline.last().eastM - goal.eastM, baseline.last().northM - goal.northM)
        val after = hypot(final.last().eastM - goal.eastM, final.last().northM - goal.northM)
        assertTrue("Synthetic horizontal residual: $before to $after", after < before)
        assertTrue(final.zip(baseline).all { (a, b) -> hypot(a.eastM - b.eastM, a.northM - b.northM) <= 7.0 })
    }

    @Test fun unavailableOrContradictoryHeightKeepsTheExistingHeadingEstimate() {
        val baseline = ReturnPathAlignment(route).update(raw)
        assertEquals(baseline, ReturnPathAlignment(route).update(raw, null))
        assertEquals(baseline, ReturnPathAlignment(route).update(raw, heights(raw.size, stale = true)))
        assertEquals(baseline, ReturnPathAlignment(route).update(raw, heights(raw.size, inverted = true)))
    }
}
