package edu.utdallas.parkback

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

/** Synthetic geometry and event-time tests. Not physical garage/arrival validation. */
class ReturnNavigatorTest {
    private fun route(vararg points: RouteNode)=ReturnRoute3D("synthetic",points.toList(),emptyList())

    @Test fun visualAlignmentAdjustsFutureStepsOnlyWhenStraightLegsAgree() {
        val reference = route(RouteNode(0.0,0.0,null), RouteNode(0.0,60.0,null))
        val bias = Math.toRadians(10.0)
        val raw = (0..100).map { i -> TrajectoryPoint(i.toLong(), .5*i*sin(bias), .5*i*cos(bias)) }
        val alignment = ReturnPathAlignment(reference)
        val prefix = alignment.update(raw.take(31)).toList()
        val visual = alignment.update(raw)
        assertEquals(prefix, visual.take(prefix.size))
        assertEquals(raw.take(31), prefix)
        assertTrue(alignment.adjusted)
        assertTrue(abs(visual.last().eastM) < abs(raw.last().eastM))
        assertEquals(hypot(raw.last().eastM, raw.last().northM),
            visual.zipWithNext().sumOf { (a,b) -> hypot(a.eastM-b.eastM, a.northM-b.northM) }, 1e-9)

        val unrelated = (0..100).map { i -> TrajectoryPoint(i.toLong(), .5*i, 0.0) }
        val fallback = ReturnPathAlignment(reference)
        assertEquals(unrelated, fallback.update(unrelated))
        assertFalse(fallback.adjusted)
    }

    @Test fun projectedFlatTurnsPreserveLeftAndRight() {
        val start = RouteNode(0.0, 0.0, 0.0)
        val corner = RouteNode(0.0, 1.0, 0.0)
        val eastEnd = RouteNode(1.0, 1.0, 0.0)
        val westEnd = RouteNode(-1.0, 1.0, 0.0)
        fun screenTurn(end: RouteNode): Double {
            val incomingX = NavigationProjection.x(corner) - NavigationProjection.x(start)
            val incomingY = NavigationProjection.y(corner) - NavigationProjection.y(start)
            val outgoingX = NavigationProjection.x(end) - NavigationProjection.x(corner)
            val outgoingY = NavigationProjection.y(end) - NavigationProjection.y(corner)
            // Android canvas has a downward Y axis, so clockwise has a positive determinant.
            return incomingX * outgoingY - incomingY * outgoingX
        }
        assertTrue("North to east should be clockwise on screen", screenTurn(eastEnd) > 0)
        assertTrue("North to west should be counterclockwise on screen", screenTurn(westEnd) < 0)
        assertTrue(NavigationProjection.y(corner.copy(upM = 1.0)) < NavigationProjection.y(corner))
    }

    @Test fun rightTurnAndRemainingDistanceFollowLRoute() {
        val nav=ReturnNavigator(route(RouteNode(0.0,0.0,0.0),RouteNode(0.0,5.0,0.0),RouteNode(5.0,5.0,0.0)))
        var update=nav.update(RouteNode(0.0,0.0,0.0),0.0)
        for(i in 1..18) update=nav.update(RouteNode(0.0,i*.25,0.0),0.0)
        assertEquals(5.5,update.remainingM,1e-8)
        assertTrue(update.turnDeg!!>25); assertTrue(update.status.contains("right"))
        assertEquals(NavigationCue.RIGHT, update.cue)
    }
    @Test fun verticalMotionAdvancesWithoutWalkingSteps() {
        val nav=ReturnNavigator(route(RouteNode(0.0,0.0,0.0),RouteNode(0.0,0.0,3.0),RouteNode(3.0,0.0,3.0)))
        var update=nav.update(RouteNode(0.0,0.0,0.0),0.0)
        for(i in 1..4) update=nav.update(RouteNode(0.0,0.0,i*.25),0.0)
        assertEquals(1.0,update.progressM,1e-8)
        assertNull(update.bearingDeg); assertTrue(update.status.contains("upward"))
    }
    @Test fun missingHeightOrStaleSensorsPauseProgress() {
        val nav=ReturnNavigator(route(RouteNode(0.0,0.0,0.0),RouteNode(0.0,5.0,0.0)))
        assertEquals(0.0,nav.update(RouteNode(0.0,1.0,null),0.0).progressM,0.0)
        val update=nav.update(RouteNode(0.0,1.0,0.0),null,false)
        assertEquals(0.0,update.progressM,0.0); assertNull(update.bearingDeg)
    }
    @Test fun overlapOnAnotherLevelDoesNotJumpToCar() {
        val nav=ReturnNavigator(route(RouteNode(0.0,0.0,0.0),RouteNode(0.0,5.0,0.0),
            RouteNode(0.0,5.0,3.0),RouteNode(0.0,0.0,3.0)))
        val update=nav.update(RouteNode(0.0,0.0,3.0),0.0)
        assertFalse(update.nearCar); assertTrue(update.progressM<1)
        assertTrue(update.status.contains("disagreement"))
    }
    @Test fun offRoutePositionIsNotSnappedOrSilentlyCorrected() {
        val nav=ReturnNavigator(route(RouteNode(0.0,0.0,0.0),RouteNode(0.0,5.0,0.0)))
        val p=RouteNode(20.0,2.0,0.0); val update=nav.update(p,0.0)
        assertEquals(p,update.position); assertEquals(0.0,update.progressM,0.0)
        assertTrue(update.crossTrackM>=20); assertFalse(update.nearCar)
    }

    @Test fun repeatedAlignedStepsRecoverProgressAfterModerateDisagreement() {
        val nav = ReturnNavigator(route(RouteNode(0.0, 0.0, 0.0), RouteNode(0.0, 40.0, 0.0)))
        for (i in 1..8) nav.update(RouteNode(0.0, i * 0.5, 0.0), 0.0)
        val lost = nav.update(RouteNode(5.5, 4.0, 0.0), 0.0)
        assertEquals(4.0, lost.progressM, 1e-8)
        repeat(5) {
            assertEquals(lost.progressM, nav.update(lost.position, 0.0).progressM, 1e-8)
        }
        val updates = (1..5).map { nav.update(RouteNode(5.5, 4 + it * 0.7, 0.0), 0.0) }
        assertTrue(updates.last().progressM > lost.progressM + 2.0)
        assertTrue(updates.all { it.position.eastM == 5.5 && !it.nearCar })
    }

    @Test fun recoveryRejectsASimilarPathOnAnotherLevel() {
        val nav = ReturnNavigator(route(RouteNode(0.0, 0.0, 0.0), RouteNode(0.0, 40.0, 0.0)))
        for (i in 1..8) nav.update(RouteNode(0.0, i * 0.5, 0.0), 0.0)
        val first = nav.update(RouteNode(5.0, 4.0, 3.0), 0.0)
        val updates = (1..12).map { nav.update(RouteNode(5.0, 4 + it * 0.7, 3.0), 0.0) }
        assertTrue(updates.all { it.progressM == first.progressM && !it.nearCar })
    }
    @Test fun stationaryPositionDoesNotCreepAlongRoute() {
        val nav=ReturnNavigator(route(RouteNode(0.0,0.0,0.0),RouteNode(0.0,5.0,0.0)))
        var update=nav.update(RouteNode(0.0,1.0,0.0),0.0)
        repeat(100) { update=nav.update(RouteNode(0.0,1.0,0.0),0.0) }
        assertEquals(1.0,update.progressM,1e-8)
    }
    @Test fun nearCarRequiresRouteProgressAndThreeDimensionalProximity() {
        val nav=ReturnNavigator(route(RouteNode(0.0,0.0,0.0),RouteNode(0.0,5.0,0.0)))
        assertFalse(nav.update(RouteNode(0.0,0.0,0.0),0.0).nearCar)
        var update=nav.update(RouteNode(0.0,0.0,0.0),0.0)
        for(i in 1..20) update=nav.update(RouteNode(0.0,i*.25,0.0),0.0)
        assertTrue(update.nearCar); assertTrue(update.status.contains("Confirm visually"))
    }
    @Test fun closedLoopAtStartCannotTriggerArrival() {
        val nav=ReturnNavigator(route(RouteNode(0.0,0.0,0.0),RouteNode(0.0,5.0,0.0),
            RouteNode(5.0,5.0,0.0),RouteNode(5.0,0.0,0.0),RouteNode(0.0,0.0,0.0)))
        repeat(20) { assertFalse(nav.update(RouteNode(0.0,0.0,0.0),0.0).nearCar) }
    }
    @Test fun referenceReverseUsesRecordedScaleAndEndpointOrigin() {
        val base=9_876_543_210_123_456L
        val recording=PdrRecording(base,listOf(ImuSample(base,doubleArrayOf(0.0,0.0,0.0,1.0)),
            ImuSample(base+2_000_000_000L,doubleArrayOf(0.0,0.0,0.0,1.0))),emptyList(),
            listOf(base,base+2_000_000_000L),true,sessionId="synthetic",recordedStepLengthM=.8)
        val ref=ReturnRoute3D.from(recording)
        assertFalse(ref.hasHeight); assertEquals(RouteNode(0.0,0.0,null),ref.nodes.first())
        assertEquals(-1.6,ref.nodes.last().northM,1e-8)
    }
    @Test fun heightEventsDuringElevatorPauseDoNotInterpolateHorizontalSteps() {
        val base=9_876_543_210_123_456L
        val pressure=(0..100).map { i ->
            val altitude=RelativeHeightTracker.altitude(1000.0)+((i*.2-5)*.5).coerceIn(0.0,3.0)
            ImuSample(base+i*200_000_000L,doubleArrayOf(1013.25*(1-altitude/44330).pow(5.255)))
        }
        val rotation=(0..200).map { ImuSample(base+it*100_000_000L,doubleArrayOf(0.0,0.0,0.0,1.0)) }
        val ref=ReturnRoute3D.from(PdrRecording(base,rotation,emptyList(),
            listOf(base+4_000_000_000L,base+18_000_000_000L),true,
            pressure=pressure,sessionId="synthetic",endNs=base+20_000_000_000L))
        val vertical=ref.nodes.filter { it.upM!! in -2.8..-0.2 }
        assertTrue(vertical.isNotEmpty())
        assertTrue(vertical.all { abs(it.northM+0.7)<1e-8 })
    }
    @Test fun pressureOnlyElevatorCreatesAThreeDimensionalReference() {
        val base=9_876_543_210_123_456L
        val pressure=(0..100).map { i ->
            val altitude=RelativeHeightTracker.altitude(1000.0)+((i*.2-4)*.5).coerceIn(0.0,3.0)
            ImuSample(base+i*200_000_000L,doubleArrayOf(1013.25*(1-altitude/44330).pow(5.255)))
        }
        val ref=ReturnRoute3D.from(PdrRecording(base,emptyList(),emptyList(),emptyList(),true,
            pressure=pressure,sessionId="synthetic",endNs=base+20_000_000_000L))
        assertTrue(ref.hasHeight); assertEquals(0.0,ref.nodes.first().upM!!,1e-8)
        assertTrue(ref.nodes.last().upM!!< -2.9)
        assertTrue(ref.nodes.all { it.eastM==0.0 && it.northM==0.0 })
    }
}
