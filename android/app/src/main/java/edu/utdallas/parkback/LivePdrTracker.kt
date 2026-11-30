package edu.utdallas.parkback

import java.util.ArrayDeque
import kotlin.math.*

data class LivePdrSnapshot(
    val result: PdrResult,
    val detectedSteps: Int,
    val pendingSteps: Int,
    val skippedSteps: Int,
    val headingDeg: Double?,
    val headingAgeS: Double?,
    val headingAccuracy: Int?,
    val lastStepAgeS: Double?,
    val height: HeightTrace? = null,
    val stepTimes: List<Long> = emptyList(),
    val accelerometerCheckSteps: Int? = null,
    val accelerometerCheckReset: Boolean = false,
    val recoveredStartupSteps: Int = 0,
    val compassPoints: List<TrajectoryPoint>? = null,
    val compassHeadingDeg: Double? = null,
)

/** Incremental, single-worker preview. No ZIP reads, full-session replay or future samples. */
class LivePdrTracker @JvmOverloads constructor(
    private val startNs: Long,
    private val stepLengthM: Double,
    detectorRegistered: Boolean,
    forceAccelerometer: Boolean = false,
    private val lengthConfig: StepLengthConfig = StepLengthConfig(),
    private val calibration: ImuCalibration = ImuCalibration(),
    recoverStartup: Boolean = false,
    weightStartup: Boolean = false,
    garageHeading: Boolean = false,
    private val learnedStepModel: LearnedStepModel? = null,
) {
    private data class Heading(val time: Long, val radians: Double?, val accuracy: Int)
    private data class Pending(val time: Long, val receivedNs: Long, val fixedDistanceScale: Double = 1.0,
                               val hardwareIntervalS: Double? = null)
    private val useDetector = detectorRegistered && !forceAccelerometer
    private val source = if (useDetector) "step_detector" else "accelerometer_causal"
    private val headings = ArrayDeque<Heading>()
    private val pending = ArrayDeque<Pending>()
    private val points = mutableListOf(TrajectoryPoint(startNs, 0.0, 0.0))
    private val warnings = linkedSetOf<String>()
    private val acceleration = CausalStepDetector()
    private var startup = if (useDetector && recoverStartup) StartupStepRecovery(weightStartup) else null
    private var firstHardwareStep: Pending? = null
    private var previousHardwareStepNs: Long? = null
    private val relativeHeading = if (useDetector && garageHeading) GarageRelativeHeading() else null
    private val compassPath = if (relativeHeading != null) mutableListOf(points.first()) else null
    private var recoveredStartupSteps = 0
    private val lengthEstimator = StepLengthEstimator(lengthConfig, stepLengthM)
    private val lengths = mutableListOf<Double>()
    private var detected = 0
    private var skipped = 0
    private var lastStepNs: Long? = null
    private var latestHeading: Heading? = null
    private var latestAccelNs: Long? = null
    private val height = RelativeHeightTracker(startNs, calibration.heightScale)
    private val stepTimes = mutableListOf<Long>()
    private var accelerometerCheckSteps = 0

    init {
        require(startNs >= 0 && stepLengthM.isFinite() && stepLengthM > 0)
    }

    fun accept(type: String, timeNs: Long, values: DoubleArray, accuracy: Int, receivedNs: Long) {
        if (timeNs < startNs) return
        when (type) {
            "pressure" -> values.firstOrNull()?.let { height.accept(timeNs, it) }
            "game_rotation_vector" -> relativeHeading?.acceptRelative(timeNs, GarageRelativeHeading.reading(values))
            "rotation_vector" -> {
                if (latestHeading != null && timeNs <= latestHeading!!.time) {
                    warnings += "Out-of-order/duplicate orientation ignored in live preview."
                    return
                }
                val radians = try { PdrReconstructor.heading(values) + calibration.headingOffsetRad } catch (_: IllegalArgumentException) {
                    warnings += "Invalid phone pose/orientation received. Keep screen up and top edge forward."
                    null
                }
                val heading = Heading(timeNs, radians, accuracy)
                latestHeading = heading
                headings.addLast(heading)
                relativeHeading?.acceptMagnetic(timeNs, radians)
                // Retain history for delayed Step Detector callbacks, bounded independently of session length.
                while (headings.size > 4096 || headings.size > 1 && timeNs - headings.first.time > 10_000_000_000L) {
                    headings.removeFirst()
                }
            }
            "step_detector" -> if (useDetector) {
                if (values.size == 1 && values[0] == 1.0) acceptHardwareStep(timeNs, receivedNs)
                else warnings += "Invalid Step Detector value ignored in live preview."
            }
            "accelerometer" -> {
                lengthEstimator.accept(ImuSample(timeNs, values.copyOf(), accuracy))
                latestAccelNs = timeNs
                val step = acceleration.accept(timeNs, values)
                if (acceleration.resetOnLastSample) startup?.reset()
                if (acceleration.hadGap) warnings += if (useDetector)
                    "Accelerometer diagnostic reset after a gap; its count may be incomplete."
                    else "Accelerometer gap/slow sampling reset the live step filter."
                if (step != null) {
                    if (useDetector) {
                        accelerometerCheckSteps++
                        startup?.accept(step)
                    } else queueStep(step.timeNs, receivedNs)
                }
            }
        }
        drain(receivedNs)
    }

    private fun acceptHardwareStep(timeNs: Long, receivedNs: Long) {
        val previous = previousHardwareStepNs
        val interval = if (previous == null) 0.0 else (timeNs - previous) / 1e9
        if (previous == null || timeNs > previous) previousHardwareStepNs = timeNs
        relativeHeading?.hardwareStep(timeNs)
        val recovery = startup
        if (recovery != null) {
            val first = firstHardwareStep
            if (first == null && recovery.hasPrefix(timeNs)) {
                firstHardwareStep = Pending(timeNs, receivedNs, hardwareIntervalS = interval)
                return
            }
            if (first != null && timeNs <= first.time) {
                detected++
                skipped++
                warnings += "Duplicate/out-of-order step ignored; live path is incomplete."
                return
            }
            val recovered = if (first != null && receivedNs - first.receivedNs <= StartupStepRecovery.WAIT_NS)
                recovery.before(first.time, timeNs) else emptyList()
            recoveredStartupSteps = recovered.size
            for (step in recovered) queueStep(step.timeNs, receivedNs, step.fixedDistanceScale)
            releaseFirstHardwareStep()
        }
        queueStep(timeNs, receivedNs, hardwareIntervalS = interval)
    }

    private fun releaseFirstHardwareStep() {
        startup = null
        firstHardwareStep?.let { queueStep(it.time, it.receivedNs, hardwareIntervalS = it.hardwareIntervalS) }
        firstHardwareStep = null
    }

    private fun queueStep(timeNs: Long, receivedNs: Long, fixedDistanceScale: Double = 1.0,
                          hardwareIntervalS: Double? = null) {
        detected++
        if (lastStepNs != null && timeNs <= lastStepNs!!) {
            skipped++
            warnings += "Duplicate/out-of-order step ignored; live path is incomplete."
            return
        }
        lastStepNs = timeNs
        if (stepTimes.size < 10_000) stepTimes += timeNs
        if (pending.size >= 64) {
            pending.removeFirst()
            skipped++
        }
        pending.addLast(Pending(timeNs, receivedNs, fixedDistanceScale, hardwareIntervalS))
    }

    private fun drain(nowNs: Long) {
        while (pending.isNotEmpty()) {
            val step = pending.first
            val latest = latestHeading
            // Give the next orientation callback up to 250 ms to bracket a new step.
            if ((latest == null || latest.time < step.time) && nowNs - step.receivedNs < 250_000_000L) return
            pending.removeFirst()
            var left: Heading? = null
            var right: Heading? = null
            for (heading in headings) {
                if (heading.time <= step.time) left = heading
                if (heading.time >= step.time) { right = heading; break }
            }
            val a = left ?: right
            val b = right ?: left
            val radians = if (a == null || b == null || a.radians == null || b.radians == null ||
                b.time - a.time > 500_000_000L || min(abs(step.time - a.time), abs(step.time - b.time)) > 500_000_000L) null
            else {
                val delta = atan2(sin(b.radians - a.radians), cos(b.radians - a.radians))
                val fraction = if (a.time == b.time) 0.0 else (step.time - a.time).toDouble() / (b.time - a.time)
                a.radians + fraction * delta
            }
            if (radians == null) { skipped++; continue }
            if (points.size >= 10_001) {
                skipped++
                warnings += "Live preview reached 10,000 plotted steps. Raw recording continues."
                continue
            }
            val previous = points.last()
            val estimate = lengthEstimator.estimate(step.time)
            if (estimate.fallback) warnings += "Auto step length used manual fallback: acceleration missing/gapped/weak."
            if (estimate.clamped) warnings += "Auto step length clipped to 0.25–1.2 m."
            val learned = step.hardwareIntervalS?.let { interval ->
                learnedStepModel?.predict(interval, lengthEstimator.amplitudeFactor(step.time), stepLengthM)
            }
            val metres = learned ?: if (lengthConfig.automatic) estimate.metres else estimate.metres * step.fixedDistanceScale
            if (learned == null && metres < estimate.metres) warnings += "Weaker startup pulses contribute less distance."
            val yaw = radians + (relativeHeading?.offsetAt(step.time) ?: 0.0)
            val east = previous.eastM + metres * sin(yaw)
            val north = previous.northM + metres * cos(yaw)
            if (!east.isFinite() || !north.isFinite()) {
                skipped++
                warnings += "Step length produces invalid positions. Raw recording continues."
            } else {
                points += TrajectoryPoint(step.time, east, north)
                compassPath?.let { path ->
                    val anchor = path.last()
                    path += TrajectoryPoint(step.time,
                        anchor.eastM + metres * sin(radians), anchor.northM + metres * cos(radians))
                }
                lengths += metres
            }
        }
    }

    /** Called at 4 Hz, not for every IMU sample; snapshots cannot mutate worker-owned state. */
    fun snapshot(nowNs: Long, finishing: Boolean = false): LivePdrSnapshot {
        val first = firstHardwareStep
        if (first != null && (finishing || nowNs - first.receivedNs >= StartupStepRecovery.WAIT_NS)) {
            releaseFirstHardwareStep()
        }
        drain(nowNs)
        val current = latestHeading
        val age = current?.let { max(0L, nowNs - it.time) / 1e9 }
        val yawOffset = if (current != null && age != null && age <= .5) relativeHeading?.offsetAt(current.time) else null
        val usableHeading = if (age != null && age <= 0.5) current?.radians?.plus(yawOffset ?: 0.0) else null
        val notes = warnings.toMutableList()
        if (usableHeading == null) notes += "Heading unavailable, invalid or older than 0.5 s."
        if (current != null && current.accuracy <= 0) notes += "Rotation Vector accuracy is unreliable."
        if (skipped > 0) notes += "$skipped detected steps were not plotted; this live path is incomplete."
        if (recoveredStartupSteps > 0) notes += "$recoveredStartupSteps startup steps inferred from acceleration."
        if (!useDetector) notes += "Causal accelerometer heuristic: delayed peaks and false/missed steps are possible."
        if (!useDetector && (latestAccelNs == null || nowNs - latestAccelNs!! > 250_000_000L)) {
            notes += "No recent accelerometer samples; fallback cannot detect new steps."
        }
        if (lengthConfig.automatic) notes += "Auto step length: amplitude heuristic; " +
            if (lengthConfig.calibrationSessionId == null) "UNCALIBRATED scale." else "separate distance calibration."
        if (yawOffset != null) notes += "Garage heading follows relative turns anchored to the initial magnetic frame."
        notes += "LIVE provisional estimate. Phone alignment assumed; magnetic error and drift remain."
        return LivePdrSnapshot(PdrResult(points.toList(), source,
            if (lengths.isEmpty()) stepLengthM else lengths.average(), notes, false,
            stepLengthsM = lengths.toList(), headingCalibrated = calibration.headingOffsetDeg != 0.0),
            detected, pending.size, skipped,
            usableHeading?.let { (Math.toDegrees(it) + 360) % 360 }, age, current?.accuracy,
            lastStepNs?.let { max(0L, nowNs - it) / 1e9 }, height.snapshot(nowNs), stepTimes.toList(),
            if (useDetector && latestAccelNs != null) accelerometerCheckSteps else null, acceleration.hadGap,
            recoveredStartupSteps, compassPath?.toList(),
            current?.radians?.takeIf { age != null && age <= .5 }?.let { (Math.toDegrees(it) + 360) % 360 })
    }
}

/** Streaming fallback: causal 50 Hz SOS, 0.8 m/s² rise, 0.4 fall, >=0.3 s step spacing.
 * It intentionally differs from the post-stop zero-phase filter, which uses future data.
 */
internal class CausalStepDetector {
    private var previous: ImuSample? = null
    private var gridNs = 0L
    private var filter = AccelerationFilter.Stream()
    private var trough = Double.POSITIVE_INFINITY
    private var peak = Double.NEGATIVE_INFINITY
    private var peakNs: Long? = null
    private var lastStepNs: Long? = null
    var hadGap = false
        private set
    var resetOnLastSample = false
        private set

    fun accept(timeNs: Long, values: DoubleArray): AccelerationPeak? {
        resetOnLastSample = false
        if (values.size != 3 || !values.all { it.isFinite() }) { reset(); hadGap = true; return null }
        val sample = ImuSample(timeNs, doubleArrayOf(sqrt(values.sumOf { it * it })))
        val before = previous
        if (before == null) { previous = sample; gridNs = timeNs; return null }
        val interval = timeNs - before.timestampNs
        if (interval <= 0) return null
        // A slow/gapped input does not meet the fallback's 20 Hz sampling requirement.
        if (interval > 50_000_000L) {
            reset(); hadGap = true; previous = sample; gridNs = timeNs
            return null
        }
        var detected: AccelerationPeak? = null
        while (gridNs <= timeNs) {
            val fraction = (gridNs - before.timestampNs).toDouble() / interval
            val value = filter.accept(before.values[0] + fraction * (sample.values[0] - before.values[0]))
            if (peakNs == null) {
                trough = min(trough, value)
                if (value - trough >= 0.8) { peak = value; peakNs = gridNs }
            } else if (value >= peak) { peak = value; peakNs = gridNs }
            else if (peak - value >= 0.4) {
                val candidate = peakNs!!
                if (lastStepNs == null || candidate - lastStepNs!! >= 300_000_000L) {
                    lastStepNs = candidate
                    detected = AccelerationPeak(candidate, peak - trough)
                }
                trough = value; peak = Double.NEGATIVE_INFINITY; peakNs = null
            }
            gridNs += 20_000_000L
        }
        previous = sample
        return detected
    }

    private fun reset() {
        resetOnLastSample = true
        previous = null; filter = AccelerationFilter.Stream()
        trough = Double.POSITIVE_INFINITY; peak = Double.NEGATIVE_INFINITY; peakNs = null
    }
}
