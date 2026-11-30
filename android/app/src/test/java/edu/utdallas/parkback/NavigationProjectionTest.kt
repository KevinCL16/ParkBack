package edu.utdallas.parkback

import org.junit.Assert.*
import org.junit.Test

class NavigationProjectionTest {
    @Test fun identicalAislesAtDifferentHeightsStaySeparateOnAPhone() {
        val lower = (0..180 step 20).map { RouteNode(it.toDouble(), 12.0, 0.0) }
        val upper = lower.map { it.copy(upM = 3.2) }
        val view = NavigationViewport.fit(lower + upper, 330.0, 360.0, 1.0, true)

        lower.zip(upper).forEach { (a, b) ->
            assertEquals(view.x(a), view.x(b), 1e-9)
            // Both markers can be seen separately even at the whole-route zoom.
            assertTrue(view.y(a) - view.y(b) >= 30)
        }
    }

    @Test fun verticalRoutesAndTheirExitPlaneFitInTheSameView() {
        val route = listOf(RouteNode(-65.0, -60.0, -8.0), RouteNode(0.0, 0.0, 0.0),
            RouteNode(55.0, 90.0, 21.0), RouteNode(55.0, 90.0, 28.0))
        val view = NavigationViewport.fit(route, 320.0, 290.0, 1.0, true)
        for (point in route + route.map { it.copy(upM = 0.0) }) {
            assertTrue(view.x(point) in 0.0..320.0)
            assertTrue(view.y(point) in 0.0..290.0)
        }
        assertTrue(view.y(route.last()) < view.y(route[2]))
    }

    @Test fun missingLiveHeightNeverPlacesAUserAtExitLevelIn3D() {
        val unknown = RouteNode(8.0, -4.0, null)
        val exitLevel = unknown.copy(upM = 0.0)
        assertNull(NavigationProjection.visiblePosition(unknown, true))
        assertEquals(exitLevel, NavigationProjection.visiblePosition(exitLevel, true))
        assertEquals(unknown, NavigationProjection.visiblePosition(exitLevel, false))
        val flat = NavigationViewport.fit(listOf(unknown, RouteNode(0.0, 0.0, null)), 330.0, 360.0, 1.0, false)
        assertEquals(flat.y(unknown), flat.y(unknown.copy(upM = 5.0)), 0.0)
    }

    @Test fun terminalClimbCannotBeCancelledByGroundDepth() {
        val stairs = (0..15).map { RouteNode(-it.toDouble(), -it.toDouble(), it * .12) }
        val background = listOf(RouteNode(-30.0, 30.0, 0.0), RouteNode(30.0, -30.0, 0.0))
        val axes = NavigationProjection.axesForRoute(stairs)
        val chosen = NavigationViewport.fit(background + stairs, 330.0, 360.0, 1.0, true, axes)
        val start = stairs[10]
        val end = stairs.last()
        // Holding altitude fixed expresses the projected vertical motion from XY alone.
        assertEquals(chosen.y(start), chosen.y(end.copy(upM = start.upM)), 1e-9)
        assertTrue(chosen.y(start) - chosen.y(end) >= 8.0)
        assertEquals(NavigationProjection.defaultAxes, NavigationProjection.axesForRoute(stairs.map { it.copy(upM = 0.0) }))
    }

    @Test fun recentRiseStopsAtGapsAndRejectsOscillatingHeights() {
        val points = (0..10).map { RouteNode(it.toDouble(), 0.0, it * .2) }
        val rise = NavigationProjection.recentRise(points, points.last())
        assertNotNull(rise)
        assertEquals(1.2, rise!!.changeM, 1e-9)
        assertNull(NavigationProjection.recentRise(points.take(9) + listOf(null, points.last()), points.last()))
        val noise = (0..9).map { RouteNode(it.toDouble(), 0.0, if (it % 2 == 0) 0.0 else .55) }
        assertNull(NavigationProjection.recentRise(noise, noise.last()))
    }

    @Test fun headingUpKeepsTheWalkerInPlaceAndShowsTheAscentAhead() {
        val walker = RouteNode(5.0, 5.0, 0.0)
        val northeast = RouteNode(9.0, 9.0, 0.0)
        val southwest = RouteNode(1.0, 1.0, 1.0)
        val following = NavigationViewport.follow(walker, 330.0, 360.0, 1.0, true, 225.0)
        val reversed = NavigationViewport.follow(walker, 330.0, 360.0, 1.0, true, 45.0)
        assertEquals(following.y(walker), reversed.y(walker), 1e-9)
        assertEquals(165.0, following.x(walker), 1e-9)
        assertEquals(following.x(walker), following.x(southwest), 1e-9)
        assertTrue(following.y(walker) - following.y(southwest) > 20.0)
        assertTrue(following.y(northeast) > following.y(walker))
        assertTrue(reversed.y(northeast) < reversed.y(walker))
        assertEquals(1.0, NavigationProjection.smoothHeading(350.0, 10.0), 1e-9)
    }
}
