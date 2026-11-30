package edu.utdallas.parkback

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

/** Deterministic software inputs only; no walking accuracy claims. */
class StepLengthEstimatorTest {
    private val base=9_876_543_210_123_456L
    private fun recording(amplitude: Double=2.0): PdrRecording {
        val acceleration=(0..800).map { i -> ImuSample(base+i*10_000_000L,
            doubleArrayOf(0.0,0.0,9.81+amplitude*sin(4*PI*i/100))) }
        return PdrRecording(base, (0..800).map { i -> ImuSample(base+i*10_000_000L,doubleArrayOf(0.0,0.0,0.0,1.0)) },
            acceleration,(2..14).map { base+it*500_000_000L },true, synthetic=true, sessionId="synthetic")
    }
    @Test fun fixedModeDoesNotNeedAcceleration() {
        val estimate=StepLengthEstimator(StepLengthConfig(),0.73).estimate(base)
        assertEquals(0.73,estimate.metres,0.0); assertFalse(estimate.fallback)
    }
    @Test fun automaticLengthsRespondToAmplitude() {
        val a=recording(1.0); val b=recording(4.0)
        val short=StepLengthEstimator.estimates(a,a.steps,StepLengthConfig(true),.7)
        val long=StepLengthEstimator.estimates(b,b.steps,StepLengthConfig(true),.7)
        assertTrue(short.none { it.fallback }); assertTrue(long.first().metres>short.first().metres)
        assertEquals(sqrt(2.0),long.first().metres/short.first().metres,1e-10)
    }
    @Test fun onlyTrailingEventTimesAreUsedAboveFloatPrecision() {
        val r=recording()
        val e=StepLengthEstimator(StepLengthConfig(true),.7)
        r.accelerometer.filter { it.timestampNs<=base+2_000_000_000L }.forEach(e::accept)
        val before=e.estimate(base+1_000_000_000L)
        e.accept(ImuSample(base+2_000_000_001L,doubleArrayOf(0.0,0.0,500.0)))
        assertEquals(before,e.estimate(base+1_000_000_000L))
    }
    @Test fun weakMissingOrGappedAccelerationFallsBack() {
        val missing=StepLengthEstimator(StepLengthConfig(true),.72)
        assertTrue(missing.estimate(base).fallback)
        val weak=recording(0.0)
        assertTrue(StepLengthEstimator.estimates(weak,weak.steps,StepLengthConfig(true),.72).all { it.fallback })
        val gap=recording().copy(accelerometer=recording().accelerometer.filter { it.timestampNs !in base+500_000_000L..base+800_000_000L })
        assertTrue(StepLengthEstimator.estimates(gap,gap.steps,StepLengthConfig(true),.72).first().fallback)
    }
    @Test fun unsafeEstimatesAreClippedAndFlagged() {
        val r=recording(8.0)
        val values=StepLengthEstimator.estimates(r,r.steps,StepLengthConfig(true,1.2),.7)
        assertTrue(values.all { it.clamped && it.metres==1.2 })
    }
    @Test fun knownDistanceCalibrationUsesDetectedStepsWithoutManualCount() {
        val r=recording()
        val c=StepLengthEstimator.calibrate(r,8.45,false)
        val estimates=StepLengthEstimator.estimates(r,r.steps,StepLengthConfig(true,c.coefficient,"separate"),.7)
        assertEquals(13,c.steps); assertEquals(8.45,estimates.sumOf { it.metres },1e-10)
    }
    @Test fun badCalibrationIsRejected() {
        for(r in listOf(recording().copy(steps=emptyList()),recording().copy(accelerometer=emptyList()))) {
            try { StepLengthEstimator.calibrate(r,10.0,false); fail("Must reject missing calibration inputs") }
            catch(_:IllegalArgumentException) { }
        }
    }
    @Test fun automaticLiveHardwareAndSavedReconstructionAgree() {
        val r=recording()
        val config=StepLengthConfig(true)
        val expected=PdrReconstructor.reconstruct(r,.7,false,config)
        val live=LivePdrTracker(base,.7,true,lengthConfig=config)
        data class Event(val time: Long,val type: String,val values: DoubleArray)
        val events=r.rotation.map { Event(it.timestampNs,"rotation_vector",it.values) }+
            r.accelerometer.map { Event(it.timestampNs,"accelerometer",it.values) }+
            r.steps.map { Event(it,"step_detector",doubleArrayOf(1.0)) }
        events.sortedBy { it.time }.forEach { live.accept(it.type,it.time,it.values,3,it.time) }
        val actual=live.snapshot(base+8_000_000_000L)
        assertEquals(0,actual.skippedSteps)
        assertEquals(expected.distanceM,actual.result.distanceM,1e-10)
        assertEquals(expected.stepLengthsM,actual.result.stepLengthsM)
    }
}
