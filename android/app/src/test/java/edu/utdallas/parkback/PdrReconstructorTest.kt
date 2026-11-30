package edu.utdallas.parkback

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class PdrReconstructorTest {
    private val base = 9_876_543_210_123_456L

    @Test fun preservesOneNanosecondDuringInterpolation() {
        val headings = PdrReconstructor.synchronize(listOf(base + 1), listOf(base, base + 2), doubleArrayOf(0.0, PI / 2))
        assertEquals(PI / 4, headings.single(), 1e-12)
    }

    @Test fun interpolatesAcrossMagneticNorthAndHoldsNearbyEdge() {
        val headings = PdrReconstructor.synchronize(listOf(base - 10_000_000, base + 50_000_000),
            listOf(base, base + 100_000_000), doubleArrayOf(Math.toRadians(359.0), Math.toRadians(1.0)))
        assertEquals(sin(Math.toRadians(-1.0)), sin(headings[0]), 1e-12)
        assertEquals(0.0, sin(headings[1]), 1e-12)
    }

    @Test fun exactSampleIsAllowedBesideLongGap() {
        assertEquals(PI / 2, PdrReconstructor.synchronize(listOf(base + 1_000_000_000),
            listOf(base, base + 1_000_000_000), doubleArrayOf(0.0, PI / 2)).single(), 0.0)
    }

    @Test fun rejectsStaleAndGappedHeadings() {
        assertThrows(IllegalArgumentException::class.java) {
            PdrReconstructor.synchronize(listOf(base + 600_000_000), listOf(base), doubleArrayOf(0.0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PdrReconstructor.synchronize(listOf(base + 100_000_000), listOf(base, base + 1_000_000_000), doubleArrayOf(0.0, 0.0))
        }
    }

    @Test fun headingProjectsPhysicalTopEdgeWithThreeOrFiveComponents() {
        assertEquals(0.0, PdrReconstructor.heading(doubleArrayOf(0.0, 0.0, 0.0)), 1e-12)
        assertEquals(PI / 2, PdrReconstructor.heading(doubleArrayOf(0.0, 0.0, -sqrt(.5), sqrt(.5), .1)), 1e-12)
    }

    @Test fun rejectsInvalidQuaternionAndVerticalPose() {
        assertThrows(IllegalArgumentException::class.java) { PdrReconstructor.heading(doubleArrayOf(0.0, 0.0, 0.0, 0.0)) }
        assertThrows(IllegalArgumentException::class.java) { PdrReconstructor.heading(doubleArrayOf(sqrt(.5), 0.0, 0.0, sqrt(.5))) }
    }

    @Test fun integratesCardinalStepsAndStepLength() {
        val rotations = (0..3).map { i ->
            val heading = i * PI / 2
            ImuSample(base + i * 100_000_000, doubleArrayOf(0.0, 0.0, -sin(heading / 2), cos(heading / 2)))
        }
        val result = PdrReconstructor.reconstruct(PdrRecording(base, rotations, emptyList(), rotations.map { it.timestampNs }, true), 1.0)
        assertEquals(4, result.stepCount)
        assertEquals(4.0, result.distanceM, 0.0)
        result.points.zip(listOf(0.0 to 0.0, 0.0 to 1.0, 1.0 to 1.0, 1.0 to 0.0, 0.0 to 0.0)).forEach { (actual, expected) ->
            assertEquals(expected.first, actual.eastM, 1e-12)
            assertEquals(expected.second, actual.northM, 1e-12)
        }
    }

    @Test fun rejectsMissingHeadingAndInvalidStepLength() {
        val empty = PdrRecording(base, emptyList(), emptyList(), emptyList(), true)
        assertThrows(IllegalArgumentException::class.java) { PdrReconstructor.reconstruct(empty) }
        for (length in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { PdrReconstructor.reconstruct(empty, length) }
        }
    }

    @Test fun registeredSilentDetectorDoesNotInventSteps() {
        val recording = PdrRecording(base, listOf(ImuSample(base, doubleArrayOf(0.0, 0.0, 0.0, 1.0))), emptyList(), emptyList(), true)
        val result = PdrReconstructor.reconstruct(recording)
        assertEquals(0, result.stepCount)
        assertTrue(result.warnings.any { it.contains("No steps") })
        assertThrows(IllegalArgumentException::class.java) { PdrReconstructor.reconstruct(recording, forceAccelerometer = true) }
    }

    @Test fun rejectsDuplicateStepTimes() {
        val recording = PdrRecording(base, listOf(ImuSample(base, doubleArrayOf(0.0, 0.0, 0.0, 1.0))),
            emptyList(), listOf(base, base), true)
        assertThrows(IllegalArgumentException::class.java) { PdrReconstructor.reconstruct(recording) }
    }

    @Test fun zeroPhaseFilterDoesNotDetectConstantGravityAsSteps() {
        assertTrue(AccelerationFilter.peaks(DoubleArray(701) { 9.80665 }).isEmpty())
    }
}
