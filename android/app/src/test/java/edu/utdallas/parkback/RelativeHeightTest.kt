package edu.utdallas.parkback

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

/** Synthetic numeric/software cases only; no empirical height or floor accuracy claims. */
class RelativeHeightTest {
    private val base = 9_876_543_210_123_456L
    private fun pressure(heightM: Double, offset: Double = 0.0): Double {
        val absolute = RelativeHeightTracker.altitude(1000.0) + heightM
        return 1013.25 * (1 - absolute / 44330).pow(5.255) + offset
    }
    private fun samples(descending: Boolean = false, offset: Double = 0.0) = (0..100).map { i ->
        val seconds = i * .2
        val change = ((seconds - 5) * .5).coerceIn(0.0, 3.0)
        val height = if (descending) 3 - change else change
        ImuSample(base + i * 200_000_000L, doubleArrayOf(pressure(height, offset)))
    }

    @Test fun fixedPressureStaysAtRelativeZeroWithLargeNs() {
        val input = (0..30).map { ImuSample(base + it * 200_000_000L, doubleArrayOf(1000.0)) }
        val trace = RelativeHeightTracker.reconstruct(base, input)
        assertTrue(trace.calibrated)
        assertEquals(base + 3_000_000_000L, trace.points.first().timestampNs)
        assertTrue(trace.points.all { abs(it.relativeM) < 1e-10 })
    }

    @Test fun liveAndSavedReconstructionApplyTheSameGpsFreeThreeAxisSettings() {
        val calibration = ImuCalibration(90.0, 1.25)
        val input = samples()
        val time = base + 2_000_000_000L
        val orientation = doubleArrayOf(0.0, 0.0, 0.0, 1.0)
        val tracker = LivePdrTracker(base, .85, true, calibration = calibration)
        input.forEach { sample ->
            if (sample.timestampNs == time) {
                tracker.accept("rotation_vector", time, orientation, 3, time)
                tracker.accept("step_detector", time, doubleArrayOf(1.0), 3, time)
            }
            tracker.accept("pressure", sample.timestampNs, sample.values, 3, sample.timestampNs)
        }
        val saved = PdrRecording(base, listOf(ImuSample(time, orientation)), emptyList(), listOf(time), true,
            false, input, endNs = input.last().timestampNs, calibration = calibration)
        val replay = PdrReconstructor.reconstruct(saved, .85)
        val live = tracker.snapshot(input.last().timestampNs)
        assertEquals(.85, replay.points.last().eastM, 1e-10)
        assertEquals(0.0, replay.points.last().northM, 1e-10)
        assertEquals(replay.points.last(), live.result.points.last())
        assertEquals(3.75, replay.height!!.currentM!!, .003)
        assertEquals(replay.height!!.currentM!!, live.height!!.currentM!!, 1e-10)
    }

    @Test fun insufficientBaselineOrAbsentBarometerIsExplicit() {
        val tracker = RelativeHeightTracker(base)
        assertFalse(tracker.snapshot(base).calibrated)
        tracker.accept(base, 1000.0)
        tracker.accept(base + 200_000_000, 1000.0)
        val trace = tracker.snapshot(base + 200_000_000)
        assertFalse(trace.calibrated)
        assertNull(trace.currentM)
        assertTrue(trace.warnings.any { it.contains("Calibrating") })
    }

    @Test fun gapDuringBaselineStartsANewContinuousCalibrationWindow() {
        val tracker = RelativeHeightTracker(base)
        tracker.accept(base, 1000.0)
        tracker.accept(base + 200_000_000, 1000.0)
        for (i in 0..15) tracker.accept(base + 5_000_000_000L + i * 200_000_000L, 1001.0)
        val trace = tracker.snapshot(base + 8_000_000_000L)
        assertEquals(1001.0, trace.referencePressureHpa!!, 0.0)
        assertEquals(base + 8_000_000_000L, trace.points.first().timestampNs)
        assertTrue(trace.warnings.any { it.contains("reset baseline") })
    }

    @Test fun riseAndDescentNeedNeitherStepsNorFloorHeight() {
        val up = RelativeHeightTracker.reconstruct(base, samples())
        val down = RelativeHeightTracker.reconstruct(base, samples(descending = true))
        assertEquals(3.0, up.currentM!!, .002)
        assertEquals(-3.0, down.currentM!!, .002)
    }

    @Test fun liveVerticalOnlyMotionDoesNotInventPlanarSteps() {
        val tracker = LivePdrTracker(base, .7, true)
        val input = samples()
        for (sample in input) tracker.accept("pressure", sample.timestampNs, sample.values, 3, sample.timestampNs)
        val snapshot = tracker.snapshot(input.last().timestampNs)
        assertEquals(0, snapshot.detectedSteps)
        assertEquals(0, snapshot.result.stepCount)
        assertEquals(3.0, snapshot.height!!.currentM!!, .002)
    }

    @Test fun reverseReferenceStartsAtZeroAndReversesRiseToDescent() {
        val trace = RelativeHeightTracker.reconstruct(base, samples())
        val reference = ReturnHeightReference("test", trace, emptyList())
        val reversed = reference.reversed()
        assertFalse(reference.usesSteps)
        assertEquals(0.0, reversed.first().progress, 0.0)
        assertEquals(0.0, reversed.first().heightM, 0.0)
        assertEquals(-3.0, reversed.last().heightM, .002)
        assertTrue(reversed.zipWithNext().all { (a, b) -> a.progress <= b.progress })
    }

    @Test fun differentSessionPressureBaselineDoesNotRequireBuildingHeight() {
        val out = RelativeHeightTracker.reconstruct(base, samples())
        val returning = RelativeHeightTracker.reconstruct(base, samples(descending = true, offset = 2.0))
        val target = ReturnHeightReference(null, out, emptyList()).reversed().last().heightM
        assertEquals(target, returning.currentM!!, .03)
        assertNotEquals(out.referencePressureHpa, returning.referencePressureHpa)
    }

    @Test fun verticalIntervalAtOneStepIsAnExpectedRangeNotUniquePosition() {
        val trace = HeightTrace(listOf(HeightPoint(base, 0.0), HeightPoint(base + 1, 3.0),
            HeightPoint(base + 3, 3.0)), 1000.0, 0.0, emptyList())
        val reference = ReturnHeightReference(null, trace, listOf(base + 2))
        val range = reference.expectedRange(1)!!
        assertEquals(-3.0, range.start, 0.0)
        assertEquals(0.0, range.endInclusive, 0.0)
        assertNull(reference.expectedRange(2))
    }

    @Test fun gapBreaksTraceAndReverseBreakIsPreserved() {
        val input = samples().take(30)
        val tracker = RelativeHeightTracker(base)
        input.forEach { tracker.accept(it.timestampNs, it.values[0]) }
        tracker.accept(base + 10_000_000_000, pressure(2.0))
        val trace = tracker.snapshot(base + 13_000_000_000)
        assertTrue(trace.points.last().breakBefore)
        assertTrue(trace.warnings.any { it.contains("stale") })
        assertTrue(ReturnHeightReference(null, trace, emptyList()).reversed()[1].breakBefore)
    }

    @Test fun invalidPressureAndDuplicatesDoNotChangeRawTimeOrigin() {
        val tracker = RelativeHeightTracker(base)
        tracker.accept(base, -1.0)
        samples().forEach { tracker.accept(it.timestampNs, it.values[0]) }
        tracker.accept(base, 1000.0)
        val trace = tracker.snapshot(base + 20_000_000_000)
        assertEquals(3.0, trace.currentM!!, .002)
        assertTrue(trace.warnings.any { it.contains("Invalid pressure") })
        assertTrue(trace.warnings.any { it.contains("out-of-order") })
    }
}
