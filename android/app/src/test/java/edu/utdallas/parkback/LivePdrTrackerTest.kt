package edu.utdallas.parkback

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.*

class LivePdrTrackerTest {
    @get:Rule val temporary = TemporaryFolder()
    private val base = 9_876_543_210_123_456L
    private fun vector(degrees: Double): DoubleArray {
        val half = Math.toRadians(degrees) / 2
        return doubleArrayOf(0.0, 0.0, -sin(half), cos(half), 0.1)
    }
    private fun rotation(tracker: LivePdrTracker, offset: Long, degrees: Double = 0.0) =
        tracker.accept("rotation_vector", base + offset, vector(degrees), 3, base + offset)
    private fun step(tracker: LivePdrTracker, offset: Long, receipt: Long = offset) =
        tracker.accept("step_detector", base + offset, doubleArrayOf(1.0), 3, base + receipt)

    private fun fixture(): PdrRecording {
        val file = temporary.newFile()
        file.outputStream().use { output ->
            requireNotNull(LivePdrTrackerTest::class.java.getResourceAsStream("/synthetic_l.zip")).use { it.copyTo(output) }
        }
        return RecordingReader.read(file, forceAccelerometer = true)
    }

    private fun replay(recording: PdrRecording, forceAccel: Boolean = false, recoverStartup: Boolean = false,
                       stepLength: Double = .7, lengthConfig: StepLengthConfig = StepLengthConfig(),
                       weightStartup: Boolean = false, garageHeading: Boolean = false,
                       learnedModel: LearnedStepModel? = null): LivePdrSnapshot {
        data class Event(val type: String, val sample: ImuSample)
        val tracker = LivePdrTracker(recording.startNs, stepLength, recording.detectorRegistered, forceAccel,
            lengthConfig, recording.calibration, recoverStartup, weightStartup, garageHeading, learnedModel)
        val events = (recording.rotation.map { Event("rotation_vector", it) } +
            recording.gameRotation.map { Event("game_rotation_vector", it) } +
            recording.accelerometer.map { Event("accelerometer", it) } +
            recording.pressure.map { Event("pressure", it) } +
            recording.steps.map { Event("step_detector", ImuSample(it, doubleArrayOf(1.0))) }).sortedBy { it.sample.timestampNs }
        for ((type, sample) in events) tracker.accept(type, sample.timestampNs, sample.values, sample.accuracy, sample.timestampNs)
        return tracker.snapshot(events.last().sample.timestampNs + 250_000_000L)
    }

    @Test fun garageHeadingUsesRelativeTurnsAfterStableCadenceInLiveAndHistory() {
        val times = (1..6).map { base + it * 500_000_000L }
        val compass = (0..30).map { i -> ImuSample(base + i * 100_000_000L, vector(if (i <= 20) 0.0 else 25.0)) }
        val game = compass.map { it.copy(values = vector(70.0)) }
        val rec = PdrRecording(base, compass, emptyList(), times, true, gameRotation = game)
        val magneticOnly = replay(rec).result
        val fused = replay(rec, garageHeading = true).result
        val saved = PdrReconstructor.reconstruct(rec)
        assertTrue(magneticOnly.points.last().eastM > .5)
        assertEquals(0.0, fused.points.last().eastM, 1e-8)
        assertEquals(saved.points.last().eastM, fused.points.last().eastM, 1e-8)
        assertEquals(saved.points.last().northM, fused.points.last().northM, 1e-8)
        assertEquals(magneticOnly.points, replay(rec.copy(gameRotation = emptyList()), garageHeading = true).result.points)
        assertEquals(magneticOnly.points, replay(rec.copy(gameRotation = game.take(21)), garageHeading = true).result.points)
    }

    @Test fun learnedStepPredictionUsesOnlyPastAccelerometerSamples() {
        val model = LearnedStepModel.fromJson("""{
            "algorithm":"supervised_ridge_v1", "features":["cadence_hz","amplitude_quarter_power"],
            "defaults":[1.9,1.5], "scales":[0.3,0.25], "weights":[0.62,0.05,0.04], "bounds_m":[0.35,1.1]
        }""")
        val acceleration = (0..140).map { i ->
            ImuSample(base + i * 20_000_000L, doubleArrayOf(0.0, 0.0, 9.8 + (2 + i / 75.0) * sin(i.toDouble())))
        }
        val headings = acceleration.map { it.copy(values = vector(0.0)) }
        val times = listOf(500_000_000L, 1_140_000_000L, 1_630_000_000L, 2_020_000_000L).map { base + it }
        val rec = PdrRecording(base, headings, acceleration, times, true)
        val live = replay(rec, learnedModel = model).result
        val saved = PdrReconstructor.reconstruct(rec, learnedModel = model)
        assertEquals(saved.stepLengthsM, live.stepLengthsM)
        assertEquals(.7, live.stepLengthsM.first(), 1e-8)
        assertTrue(live.stepLengthsM.drop(1).distinct().size > 1)
        val prefix = replay(rec.copy(steps = times.take(2), accelerometer = acceleration.filter { it.timestampNs <= times[1] }),
            learnedModel = model).result
        assertEquals(prefix.points, live.points.take(3))
    }

    @Test fun directionUpdatesWithoutWalkingAndDoesNotInventDisplacement() {
        val tracker = LivePdrTracker(base, .7, true)
        rotation(tracker, 0, 0.0)
        assertEquals(0.0, tracker.snapshot(base).headingDeg!!, 1e-8)
        rotation(tracker, 10_000_000, 90.0)
        val snapshot = tracker.snapshot(base + 10_000_000)
        assertEquals(90.0, snapshot.headingDeg!!, 1e-8)
        assertEquals(0, snapshot.detectedSteps)
        assertEquals(1, snapshot.result.points.size)
    }

    @Test fun stepsAppearBeforeStopAfterNextOrientationArrives() {
        val tracker = LivePdrTracker(base, .7, true)
        rotation(tracker, 0, 0.0)
        step(tracker, 100_000_000)
        assertEquals(1, tracker.snapshot(base + 100_000_000).pendingSteps)
        rotation(tracker, 200_000_000, 90.0)
        val snapshot = tracker.snapshot(base + 200_000_000)
        assertEquals(1, snapshot.result.stepCount)
        assertEquals(0, snapshot.pendingSteps)
        assertEquals(.7 / sqrt(2.0), snapshot.result.points.last().eastM, 1e-10)
        assertEquals(.7 / sqrt(2.0), snapshot.result.points.last().northM, 1e-10)
    }

    @Test fun interpolationPreservesOneNsAndWrapsAcrossNorth() {
        val tracker = LivePdrTracker(base, 1.0, true)
        rotation(tracker, 0, 359.0)
        step(tracker, 1)
        rotation(tracker, 2, 1.0)
        val endpoint = tracker.snapshot(base + 2).result.points.last()
        assertEquals(0.0, endpoint.eastM, 1e-12)
        assertEquals(1.0, endpoint.northM, 1e-12)
    }

    @Test fun delayedDetectorUsesStepTimestampRatherThanCurrentPhoneDirection() {
        val tracker = LivePdrTracker(base, .7, true)
        for (index in 0..30) rotation(tracker, index * 100_000_000L, if (index < 10) 0.0 else 90.0)
        step(tracker, 500_000_000, 3_000_000_000)
        val snapshot = tracker.snapshot(base + 3_000_000_000)
        assertEquals(0.0, snapshot.result.points.last().eastM, 1e-10)
        assertEquals(.7, snapshot.result.points.last().northM, 1e-10)
        assertEquals(90.0, snapshot.headingDeg!!, 1e-8)
        assertEquals(2.5, snapshot.lastStepAgeS!!, 1e-8)
    }

    @Test fun boundedWaitCanHoldRecentHeadingWithoutWaitingForStop() {
        val tracker = LivePdrTracker(base, .7, true)
        rotation(tracker, 0)
        step(tracker, 100_000_000)
        assertEquals(0, tracker.snapshot(base + 349_000_000).result.stepCount)
        assertEquals(1, tracker.snapshot(base + 350_000_000).result.stepCount)
    }

    @Test fun missingHeadingSkipsDisplacementButStillShowsDetectedStepsAndStaleness() {
        val tracker = LivePdrTracker(base, .7, true)
        rotation(tracker, 0)
        rotation(tracker, 2_000_000_000)
        step(tracker, 1_000_000_000, 2_000_000_000)
        val snapshot = tracker.snapshot(base + 4_000_000_000)
        assertEquals(1, snapshot.detectedSteps)
        assertEquals(1, snapshot.skippedSteps)
        assertEquals(0, snapshot.result.stepCount)
        assertNull(snapshot.headingDeg)
        assertTrue(snapshot.result.warnings.any { it.contains("incomplete") })
    }

    @Test fun invalidPoseDoesNotBridgeStepsAcrossInvalidSamples() {
        val tracker = LivePdrTracker(base, .7, true)
        rotation(tracker, 0)
        tracker.accept("rotation_vector", base + 100_000_000,
            doubleArrayOf(sqrt(.5), 0.0, 0.0, sqrt(.5)), 0, base + 100_000_000)
        step(tracker, 100_000_000)
        val snapshot = tracker.snapshot(base + 100_000_000)
        assertEquals(1, snapshot.skippedSteps)
        assertEquals(0, snapshot.result.stepCount)
        assertNull(snapshot.headingDeg)
    }

    @Test fun snapshotsRemainImmutableAsWorkerAdvancesAndDuplicatesAreReported() {
        val tracker = LivePdrTracker(base, .7, true)
        rotation(tracker, 0)
        val old = tracker.snapshot(base)
        step(tracker, 0)
        step(tracker, 0)
        val current = tracker.snapshot(base)
        assertEquals(0, old.result.stepCount)
        assertEquals(1, current.result.stepCount)
        assertEquals(2, current.detectedSteps)
        assertEquals(1, current.skippedSteps)
    }

    @Test fun detectorLiveReplayMatchesSharedSyntheticLWithoutStop() {
        val snapshot = replay(fixture())
        assertEquals(20, snapshot.detectedSteps)
        assertEquals(20, snapshot.result.stepCount)
        assertEquals(0, snapshot.skippedSteps)
        assertEquals(7.0, snapshot.result.points.last().eastM, 1e-8)
        assertEquals(7.0, snapshot.result.points.last().northM, 1e-8)
        assertEquals(19, snapshot.accelerometerCheckSteps!!)
    }

    @Test fun causalFallbackStartupMissIsExplicitAndHardwareOverrideIsRespected() {
        val recording = fixture()
        val snapshot = replay(recording, forceAccel = true)
        assertEquals("accelerometer_causal", snapshot.result.stepSource)
        // Independent forward SOS diagnosis: first peak rises only 0.744726 < 0.8.
        // Do not silently tune the live threshold to make this match zero-phase processing.
        assertEquals(19, snapshot.detectedSteps)
        assertEquals(0, snapshot.skippedSteps)
        assertEquals(recording.steps[1] + 60_000_000L, snapshot.result.points[1].timestampNs)
    }

    @Test fun stationaryCausalFallbackDoesNotInventStepsAndMissingStreamWarns() {
        val tracker = LivePdrTracker(base, .7, false)
        for (index in 0..100) {
            val time = base + index * 20_000_000L
            tracker.accept("accelerometer", time, doubleArrayOf(0.0, 0.0, 9.80665), 3, time)
        }
        assertEquals(0, tracker.snapshot(base + 2_000_000_000).detectedSteps)
        assertTrue(tracker.snapshot(base + 3_000_000_000).result.warnings.any { it.contains("No recent accelerometer") })
    }

    @Test fun slowAccelerationResetsFilterAndWarns() {
        val tracker = LivePdrTracker(base, .7, false)
        tracker.accept("accelerometer", base, doubleArrayOf(0.0, 0.0, 9.8), 3, base)
        tracker.accept("accelerometer", base + 1_000_000_000, doubleArrayOf(0.0, 0.0, 10.0), 3, base + 1_000_000_000)
        val snapshot = tracker.snapshot(base + 1_000_000_000)
        assertEquals(0, snapshot.detectedSteps)
        assertTrue(snapshot.result.warnings.any { it.contains("reset") })
    }

    @Test fun livePointLimitKeepsCountsWithoutGrowingTrailIndefinitely() {
        val tracker = LivePdrTracker(base, .7, true)
        for (index in 0..10_005) {
            val offset = index * 100_000_000L
            rotation(tracker, offset)
            step(tracker, offset)
        }
        val snapshot = tracker.snapshot(base + 10_005 * 100_000_000L)
        assertEquals(10_006, snapshot.detectedSteps)
        assertEquals(10_000, snapshot.result.stepCount)
        assertEquals(6, snapshot.skippedSteps)
    }

    @Test fun optionalUserFieldRecordingTimestampReplayMatchesExistingOfflineBaseline() {
        val path = System.getProperty("parkback.fieldRecording").orEmpty()
        assumeTrue("Pass -PfieldRecording=<ZIP> for local real-data compatibility check", path.isNotEmpty())
        val recording = RecordingReader.read(File(path), forceAccelerometer = true)
        val expected = PdrReconstructor.reconstruct(recording)
        val actual = replay(recording)
        assertEquals(expected.stepCount, actual.result.stepCount)
        assertEquals(0, actual.skippedSteps)
        expected.points.zip(actual.result.points).forEach { (a, b) ->
            assertEquals(a.timestampNs, b.timestampNs)
            assertEquals(a.eastM, b.eastM, 1e-8)
            assertEquals(a.northM, b.northM, 1e-8)
        }
        if (expected.height?.calibrated == true) {
            assertEquals(expected.height.currentM!!, actual.height!!.currentM!!, 1e-8)
        }
        println("FIELD_TIMESTAMP_REPLAY software check only: detector=${actual.detectedSteps}, " +
            "causal_acceleration_check=${actual.accelerometerCheckSteps}, relative_height_m=${actual.height?.currentM}")
    }

    @Test fun startupRecoveryRequiresContinuousCadenceAtHardwareHandoff() {
        val interval = 520_000_000L
        val first = base + 8_000_000_000L
        val recovery = StartupStepRecovery()
        val early = (8 downTo 1).map { first - it * interval - 40_000_000L }
        (early + (first - 40_000_000L)).forEach { recovery.accept(AccelerationPeak(it, 1.0)) }
        assertEquals(early, recovery.before(first, first + interval).map { it.timeNs })
        assertTrue(recovery.before(first + 260_000_000L, first + 260_000_000L + interval).isEmpty())
        assertTrue(recovery.before(first, first + 250_000_000L).isEmpty())
        recovery.reset()
        early.take(5).forEach { recovery.accept(AccelerationPeak(it, 1.0)) }
        recovery.accept(AccelerationPeak(first - 40_000_000L, 1.0))
        assertTrue(recovery.before(first, first + interval).isEmpty())
    }

    @Test fun weakStartupPeakHasLessDistanceAndStrongPeakCannotInflateIt() {
        val first = base + 4_000_000_000L
        val interval = 500_000_000L
        val recovery = StartupStepRecovery(weightDistance = true)
        for ((index, amplitude) in listOf(2.0, 8.0, 3.0, 4.0, 4.0).withIndex()) {
            recovery.accept(AccelerationPeak(first + (index - 4) * interval, amplitude))
        }
        val prefix = recovery.before(first, first + interval)
        assertEquals(listOf(0.25, 1.0, 0.5625, 1.0), prefix.map { it.fixedDistanceScale })
        val hardware = listOf(first, first + interval)
        val timestamps = prefix.map { it.timeNs } + hardware
        val recording = PdrRecording(base, timestamps.map { ImuSample(it, vector(0.0)) }, emptyList(),
            hardware, true, startupSteps = prefix)
        val result = PdrReconstructor.reconstruct(recording, stepLengthM = 0.8)
        assertEquals(3.85, result.distanceM, 1e-8)
        assertEquals(listOf(0.8, 0.8), result.stepLengthsM.takeLast(2))
        val automatic = PdrReconstructor.reconstruct(recording, 0.8, lengthConfig = StepLengthConfig(automatic = true))
        assertEquals(4.8, automatic.distanceM, 1e-8)
    }

    @Test fun startupRecoveryReplaysDevelopmentLoopWhenProvided() {
        val path = System.getenv("PARKBACK_STARTUP_LOOP_ZIP").orEmpty()
        assumeTrue(path.isNotEmpty())
        val baseline = RecordingReader.read(File(path), recoverStartup = false)
        val candidate = RecordingReader.read(File(path), recoverStartup = true)
        assertEquals(baseline.steps, candidate.steps)
        assertTrue(candidate.startupSteps.size >= 4)
        assertTrue(candidate.startupSteps.all { it.timeNs < candidate.steps.min() })
        val fixedLength = .6836
        for ((arm, input, length, config) in listOf(
            ReplayArm("original", baseline, baseline.recordedStepLengthM, baseline.recordedLengthConfig),
            ReplayArm("startup", candidate, candidate.recordedStepLengthM, candidate.recordedLengthConfig),
            ReplayArm("fixed", baseline, fixedLength, StepLengthConfig()),
            ReplayArm("fixed_startup", candidate, fixedLength, StepLengthConfig())
        )) {
            val rebuilt = PdrReconstructor.reconstruct(input, length, lengthConfig = config)
            val live = replay(input, recoverStartup = input === candidate, stepLength = length, lengthConfig = config)
            assertEquals(0, live.skippedSteps)
            assertEquals(rebuilt.stepCount, live.result.stepCount)
            assertEquals(rebuilt.points.map { it.timestampNs }, live.result.points.map { it.timestampNs })
            assertEquals(input.startupSteps.size, live.recoveredStartupSteps)
            println("LOOP_ARM $arm ${rebuilt.stepCount} ${rebuilt.distanceM} ${live.result.distanceM}")
            for (point in rebuilt.points) {
                println("LOOP_POINT $arm ${point.timestampNs - input.startNs} ${point.eastM} ${point.northM}")
            }
        }
    }

    @Test fun replaysWeightedStartupOnLocalDevelopmentRecordings() {
        val files = System.getenv("PARKBACK_STARTUP_WEIGHT_ZIPS").orEmpty()
            .split(File.pathSeparatorChar).filter { it.isNotBlank() }
        assumeTrue(files.isNotEmpty())
        for (path in files) {
            val file = File(path)
            val original = RecordingReader.read(file, true, recoverStartup = false)
            val legacy = RecordingReader.read(file, true, recoverStartup = true, weightStartup = false)
            val weighted = RecordingReader.read(file, true, recoverStartup = true, weightStartup = true)
            assertEquals(original.steps, weighted.steps)
            assertEquals(legacy.startupSteps.map { it.timeNs }, weighted.startupSteps.map { it.timeNs })
            val configs = mutableListOf(Triple("recorded", original.recordedStepLengthM, original.recordedLengthConfig))
            if (original.recordedLengthConfig.automatic) configs += Triple("fixed", .6836, StepLengthConfig())
            for ((setting, length, config) in configs) {
                for ((name, input) in listOf("original" to original, "full" to legacy, "weighted" to weighted)) {
                    val result = PdrReconstructor.reconstruct(input, length, lengthConfig = config)
                    val live = replay(input, recoverStartup = name != "original", stepLength = length,
                        lengthConfig = config, weightStartup = name == "weighted")
                    assertEquals(0, live.skippedSteps)
                    assertEquals(result.stepCount, live.result.stepCount)
                    result.points.zip(live.result.points).forEach { (a, b) ->
                        assertEquals(a.timestampNs, b.timestampNs)
                        assertEquals(a.eastM, b.eastM, 1e-7)
                        assertEquals(a.northM, b.northM, 1e-7)
                    }
                    result.stepLengthsM.zip(live.result.stepLengthsM).forEach { (saved, current) ->
                        assertEquals(saved, current, 1e-7)
                    }
                    if (!config.automatic) {
                        result.stepLengthsM.takeLast(input.steps.size).forEach { assertEquals(length, it, 1e-7) }
                    }
                    val tag = "${input.sessionId} $setting $name"
                    println("WEIGHT_ARM $tag ${result.stepCount} ${input.startupSteps.size} " +
                        "${result.distanceM} ${result.stepLengthsM.take(input.startupSteps.size).sum()}")
                    for (point in result.points) {
                        println("WEIGHT_POINT $tag ${point.timestampNs - input.startNs} ${point.eastM} ${point.northM}")
                    }
                }
            }
        }
    }

    private data class ReplayArm(val name: String, val recording: PdrRecording, val length: Double,
                                 val config: StepLengthConfig)
}
