package edu.utdallas.parkback

import kotlin.math.*

data class ImuSample(val timestampNs: Long, val values: DoubleArray, val accuracy: Int = 3)
data class ImuCalibration(val headingOffsetDeg: Double = 0.0, val heightScale: Double = 1.0) {
    init {
        require(headingOffsetDeg.isFinite() && headingOffsetDeg in -180.0..180.0)
        require(heightScale.isFinite() && heightScale in 0.5..2.0)
    }

    val headingOffsetRad get() = Math.toRadians(headingOffsetDeg)
}

data class PdrRecording(
    val startNs: Long,
    val rotation: List<ImuSample>,
    val accelerometer: List<ImuSample>,
    val steps: List<Long>,
    val detectorRegistered: Boolean,
    val synthetic: Boolean = false,
    val pressure: List<ImuSample> = emptyList(),
    val sessionId: String? = null,
    val returnReferenceSessionId: String? = null,
    val recordedStepSource: String? = null,
    val endNs: Long? = null,
    val recordedLengthConfig: StepLengthConfig = StepLengthConfig(),
    val recordedStepLengthM: Double = 0.7,
    val calibration: ImuCalibration = ImuCalibration(),
    val startupSteps: List<RecoveredStartupStep> = emptyList(),
    val visualReturnAlignment: Boolean = false,
    val gameRotation: List<ImuSample> = emptyList(),
)
data class TrajectoryPoint(val timestampNs: Long, val eastM: Double, val northM: Double)
data class PdrResult(
    val points: List<TrajectoryPoint>, val stepSource: String, val stepLengthM: Double,
    val warnings: List<String>, val synthetic: Boolean,
    val height: HeightTrace? = null,
    val stepLengthsM: List<Double> = emptyList(),
    val headingCalibrated: Boolean = false
) {
    val stepCount get() = points.size - 1
    val distanceM get() = if (stepLengthsM.size == stepCount) stepLengthsM.sum() else stepCount * stepLengthM
}

/** Post-stop local PDR. Same ENU convention and 0.5 s heading bound as analysis/pdr.py. */
object PdrReconstructor {
    @JvmOverloads
    fun reconstruct(recording: PdrRecording, stepLengthM: Double = 0.7,
                    forceAccelerometer: Boolean = false,
                    lengthConfig: StepLengthConfig = StepLengthConfig(),
                    learnedModel: LearnedStepModel? = null): PdrResult {
        require(stepLengthM.isFinite() && stepLengthM > 0) { "Step length must be positive and finite." }
        require(recording.startNs >= 0) { "Invalid session start." }
        val rotation = recording.rotation.sortedBy { it.timestampNs }
        require(rotation.isNotEmpty()) { "No Rotation Vector events. This recording has no usable heading." }
        require(rotation.first().timestampNs >= recording.startNs) { "Orientation precedes session start." }
        require(rotation.zipWithNext().all { (a, b) -> a.timestampNs < b.timestampNs }) {
            "Duplicate orientation timestamps."
        }
        val headings = rotation.map { heading(it.values) + recording.calibration.headingOffsetRad }.toDoubleArray()
        val useDetector = recording.detectorRegistered && !forceAccelerometer
        require(learnedModel == null || (useDetector && recording.steps.isNotEmpty())) {
            "ML 步长对照需要硬件计步记录。"
        }
        val steps = stepTimes(recording, forceAccelerometer)
        require(steps.zipWithNext().all { (a, b) -> a < b } && steps.all { it >= recording.startNs }) {
            "Invalid or duplicate step timestamps."
        }
        val aligned = synchronize(steps, rotation.map { it.timestampNs }, headings)
        val relativeYaw = if (useDetector && recording.gameRotation.isNotEmpty()) {
            GarageRelativeHeading.replay(recording, rotation, steps)
        } else emptyList()
        val estimates = StepLengthEstimator.estimates(recording, steps, lengthConfig, stepLengthM)
        val startupScale = if (lengthConfig.automatic) emptyMap() else
            recording.startupSteps.associate { it.timeNs to it.fixedDistanceScale }
        val learnedLengths = learnedModel?.estimateHardwareSteps(recording, stepLengthM).orEmpty()
        val lengths = estimates.mapIndexed { i, estimate ->
            learnedLengths[steps[i]] ?: (estimate.metres * startupScale.getOrDefault(steps[i], 1.0))
        }
        var east = 0.0
        var north = 0.0
        val points = mutableListOf(TrajectoryPoint(recording.startNs, east, north))
        for (index in steps.indices) {
            val yaw = aligned[index] + (relativeYaw.getOrNull(index) ?: 0.0)
            east += lengths[index] * sin(yaw)
            north += lengths[index] * cos(yaw)
            require(east.isFinite() && north.isFinite()) { "Step length produces an invalid trajectory." }
            points += TrajectoryPoint(steps[index], east, north)
        }
        val warnings = mutableListOf<String>()
        if (recording.synthetic) warnings += "SYNTHETIC software test only; not field accuracy evidence."
        if (steps.isEmpty()) warnings += "No steps detected; only the origin is shown. A silent registered detector is not automatically replaced."
        if (!useDetector) warnings += "Accelerometer fallback is heuristic; shaking can create false steps."
        if (useDetector && steps.size > recording.steps.size) {
            warnings += "${steps.size - recording.steps.size} startup steps inferred from acceleration."
            if (startupScale.values.any { it < 1.0 }) warnings += "Weaker startup pulses contribute less distance."
        }
        if (rotation.any { it.accuracy <= 0 }) warnings += "Rotation Vector includes unreliable accuracy; heading may be invalid."
        if (rotation.zipWithNext().any { (a, b) -> b.timestampNs - a.timestampNs > 500_000_000L }) {
            warnings += "Orientation contains long gaps outside accepted step interpolations."
        }
        if (learnedModel != null) {
            warnings += "监督学习模型用于硬件步长。本次对照使用已有传感器输入。"
        } else if (lengthConfig.automatic) {
            warnings += "Automatic step length: amplitude heuristic, " +
                if (lengthConfig.calibrationSessionId == null) "UNCALIBRATED scale." else "scale from a separate distance calibration."
            if (estimates.any { it.fallback }) warnings += "Some step lengths used the manual fallback: acceleration missing/gapped/weak."
            if (estimates.any { it.clamped }) warnings += "Some estimated step lengths clipped to 0.25–1.2 m."
        }
        warnings += if (relativeYaw.any { it != null })
            "Garage heading uses relative turns with a magnetic starting direction. Residual drift is possible."
        else "Estimate only: phone alignment assumed. Magnetic error and drift are not corrected."
        return PdrResult(points, if (useDetector) "step_detector" else "accelerometer",
            if (lengths.isEmpty()) stepLengthM else lengths.average(), warnings, recording.synthetic,
            RelativeHeightTracker.reconstruct(recording.startNs, recording.pressure, recording.endNs, recording.calibration.heightScale),
            lengths, recording.calibration.headingOffsetDeg != 0.0)
    }

    internal fun stepTimes(recording: PdrRecording, forceAccelerometer: Boolean = false): List<Long> {
        if (!recording.detectorRegistered || forceAccelerometer) return accelerationSteps(recording.accelerometer)
        val hardware = recording.steps.sorted()
        if (recording.startupSteps.isEmpty() || recording.rotation.isEmpty()) return hardware
        val times = recording.rotation.map { it.timestampNs }.sorted()
        val recoverable = recording.startupSteps.map { it.timeNs }.filter { step ->
            val index = times.binarySearch(step)
            if (index >= 0) true else {
                val insertion = -index - 1
                val a = times[(insertion - 1).coerceIn(times.indices)]
                val b = times[insertion.coerceIn(times.indices)]
                b - a <= 500_000_000L && min(abs(step - a), abs(step - b)) <= 500_000_000L
            }
        }
        return recoverable + hardware
    }

    /** Rotate physical device +Y into world ENU; quaternion vector part is x,y,z. */
    fun heading(values: DoubleArray): Double {
        require(values.size in 3..5 && values.all { it.isFinite() }) { "Invalid Rotation Vector values." }
        var x = values[0]; var y = values[1]; var z = values[2]
        val squared = x * x + y * y + z * z
        require(values.size != 3 || squared <= 1.00001) { "Invalid three-component Rotation Vector." }
        var w = if (values.size >= 4) values[3] else sqrt(max(0.0, 1 - squared))
        val norm = sqrt(squared + w * w)
        require(norm in 0.95..1.05) { "Invalid Rotation Vector quaternion norm." }
        x /= norm; y /= norm; z /= norm; w /= norm
        val east = 2 * (x * y - z * w)
        val north = 1 - 2 * (x * x + z * z)
        require(hypot(east, north) >= 0.5) { "Phone top edge was too vertical. Keep it flat, screen up, top edge forward." }
        return atan2(east, north)
    }

    fun synchronize(steps: List<Long>, times: List<Long>, angles: DoubleArray): DoubleArray {
        require(times.isNotEmpty() && times.size == angles.size && angles.all { it.isFinite() }) {
            "Missing or invalid heading samples."
        }
        require(times.all { it >= 0 } && times.zipWithNext().all { (a, b) -> a < b }) {
            "Heading timestamps must increase strictly."
        }
        val unwrapped = angles.copyOf()
        for (index in 1 until angles.size) {
            var delta = angles[index] - angles[index - 1]
            while (delta > PI) delta -= 2 * PI
            while (delta < -PI) delta += 2 * PI
            unwrapped[index] = unwrapped[index - 1] + delta
        }
        return DoubleArray(steps.size) { index ->
            val step = steps[index]
            require(step >= 0) { "Invalid step timestamp." }
            val search = times.binarySearch(step)
            if (search >= 0) unwrapped[search]
            else {
                val insertion = -search - 1
                val left = (insertion - 1).coerceIn(times.indices)
                val right = insertion.coerceIn(times.indices)
                val gap = times[right] - times[left]
                val nearest = min(abs(step - times[left]), abs(step - times[right]))
                require(gap <= 500_000_000L && nearest <= 500_000_000L) {
                    "A step has no heading within 0.5 s or crosses a long orientation gap. Inspect sensor status."
                }
                // Subtract Long ns FIRST, so times above 2^53 retain single-ns differences.
                val fraction = if (gap == 0L) 0.0 else (step - times[left]).toDouble() / gap
                unwrapped[left] + fraction * (unwrapped[right] - unwrapped[left])
            }
        }
    }

    private fun accelerationSteps(input: List<ImuSample>): List<Long> {
        val samples = input.sortedBy { it.timestampNs }
        require(samples.size >= 25) { "Accelerometer fallback requires at least 25 samples." }
        val times = samples.map { it.timestampNs }
        val intervals = times.zipWithNext { a, b -> b - a }.sorted()
        require(intervals.first() > 0) { "Duplicate accelerometer timestamps." }
        val middle = intervals.size / 2
        val median = if (intervals.size % 2 == 0)
            (intervals[middle - 1] + intervals[middle]) / 2.0 else intervals[middle].toDouble()
        require(median <= 50_000_000 && intervals.last() <= 250_000_000) {
            "Accelerometer fallback requires >=20 Hz and no gaps >0.25 s."
        }
        val magnitudes = samples.map { sample ->
            require(sample.values.size == 3 && sample.values.all { it.isFinite() }) { "Invalid accelerometer values." }
            sqrt(sample.values.sumOf { it * it })
        }
        val gridSize = ((times.last() - times.first()) / 20_000_000L + 1).toInt()
        require(gridSize >= 50) { "Accelerometer fallback requires at least one second of data." }
        require(gridSize <= 200_000) { "Recording too long for phone preview; export for offline analysis." }
        var right = 1
        val uniform = DoubleArray(gridSize) { index ->
            val time = times.first() + index * 20_000_000L
            while (right < times.lastIndex && times[right] < time) right++
            val fraction = (time - times[right - 1]).toDouble() / (times[right] - times[right - 1])
            magnitudes[right - 1] + fraction * (magnitudes[right] - magnitudes[right - 1])
        }
        return AccelerationFilter.peaks(uniform).map { times.first() + it * 20_000_000L }
    }
}

/** Fixed 50 Hz SOS design from scipy.signal.butter(2,[0.7,3],fs=50,btype="bandpass"). */
internal object AccelerationFilter {
    private val sections = arrayOf(
        doubleArrayOf(.017260450615417283, .034520901230834566, .017260450615417283, -1.6357754248619487, .7307681364672951),
        doubleArrayOf(1.0, -2.0, 1.0, -1.8998454606586108, .9093607090300789)
    )
    private val initial = arrayOf(
        doubleArrayOf(.7095511257138064, -.5138702905815467),
        doubleArrayOf(-.7268115763292223, .7268115763292224)
    )

    /** Stateful forward-only version for causal preview; shares the baseline's fixed SOS design. */
    class Stream {
        private var state: Array<DoubleArray>? = null
        fun accept(value: Double): Double {
            val memory = state ?: Array(initial.size) { i -> DoubleArray(2) { j -> initial[i][j] * value } }
                .also { state = it }
            var output = value
            for (i in sections.indices) {
                val c = sections[i]
                val input = output
                output = c[0] * input + memory[i][0]
                memory[i][0] = c[1] * input - c[3] * output + memory[i][1]
                memory[i][1] = c[2] * input - c[4] * output
            }
            return output
        }
    }

    // Match scipy sosfiltfilt's odd extension, padlen=15, and steady-state initialization.
    fun zeroPhase(values: DoubleArray): DoubleArray {
        require(values.size > 15 && values.all { it.isFinite() }) { "Insufficient finite acceleration samples." }
        val edge = 15
        val padded = DoubleArray(values.size + 2 * edge) { index ->
            when {
                index < edge -> 2 * values.first() - values[edge - index]
                index >= edge + values.size -> 2 * values.last() - values[2 * values.size + edge - 2 - index]
                else -> values[index - edge]
            }
        }
        fun forward(input: DoubleArray): DoubleArray {
            val result = input.copyOf()
            val first = input.first()
            for ((index, coefficients) in sections.withIndex()) {
                var z0 = initial[index][0] * first
                var z1 = initial[index][1] * first
                for (i in result.indices) {
                    val value = result[i]
                    val filtered = coefficients[0] * value + z0
                    z0 = coefficients[1] * value - coefficients[3] * filtered + z1
                    z1 = coefficients[2] * value - coefficients[4] * filtered
                    result[i] = filtered
                }
            }
            return result
        }
        val filtered = forward(forward(padded).reversedArray()).reversedArray()
        return filtered.copyOfRange(edge, filtered.size - edge)
    }

    fun peaks(values: DoubleArray): List<Int> {
        val filtered = zeroPhase(values)
        val candidates = mutableListOf<Int>()
        var i = 1
        while (i < filtered.lastIndex) {
            var end = i
            if (filtered[i] > filtered[i - 1]) {
                while (end < filtered.lastIndex && filtered[end + 1] == filtered[i]) end++
                if (end < filtered.lastIndex && filtered[end + 1] < filtered[i]) candidates += (i + end) / 2
            }
            i = end + 1
        }
        // scipy find_peaks applies distance before prominence.
        val selected = mutableListOf<Int>()
        val suppressed = BooleanArray(filtered.size)
        for (peak in candidates.sortedByDescending { filtered[it] }) {
            if (suppressed[peak]) continue
            selected += peak
            for (neighbor in max(0, peak - 14)..min(filtered.lastIndex, peak + 14)) suppressed[neighbor] = true
        }
        val globalMin = filtered.min()
        return selected.filter { peak ->
            if (filtered[peak] - globalMin < 0.8) return@filter false
            var leftMin = filtered[peak]
            var rightMin = filtered[peak]
            var left = peak
            var right = peak
            while (left > 0 && filtered[left - 1] <= filtered[peak]) { left--; leftMin = min(leftMin, filtered[left]) }
            while (right < filtered.lastIndex && filtered[right + 1] <= filtered[peak]) { right++; rightMin = min(rightMin, filtered[right]) }
            filtered[peak] - max(leftMin, rightMin) >= 0.8
        }.sorted()
    }
}
