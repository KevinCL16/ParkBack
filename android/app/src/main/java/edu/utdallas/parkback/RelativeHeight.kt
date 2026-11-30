package edu.utdallas.parkback

import kotlin.math.*

data class HeightPoint(val timestampNs: Long, val relativeM: Double, val breakBefore: Boolean = false)
data class HeightTrace(
    val points: List<HeightPoint>, val referencePressureHpa: Double?, val sampleAgeS: Double?,
    val warnings: List<String>
) {
    val calibrated get() = referencePressureHpa != null
    val currentM get() = points.lastOrNull()?.relativeM
}

/** Relative barometric height only: no floor height, floor numbers or GPS required. */
class RelativeHeightTracker(private val startNs: Long, private val heightScale: Double = 1.0) {
    private val calibration = mutableListOf<Double>()
    private val points = mutableListOf<HeightPoint>()
    private val warnings = linkedSetOf<String>()
    private var firstNs: Long? = null
    private var lastNs: Long? = null
    private var reference: Double? = null
    private var filtered = 0.0

    fun accept(timeNs: Long, pressureHpa: Double) {
        if (timeNs < startNs) return
        if (!pressureHpa.isFinite() || pressureHpa <= 0 || pressureHpa > 2000) {
            warnings += "Invalid pressure sample ignored for height; raw data is unchanged."
            return
        }
        if (lastNs != null && timeNs <= lastNs!!) {
            warnings += "Duplicate/out-of-order pressure ignored for height."
            return
        }
        val previousNs = lastNs
        lastNs = timeNs
        if (firstNs == null) firstNs = timeNs
        if (reference == null) {
            if (previousNs != null && timeNs - previousNs > 2_000_000_000L) {
                calibration.clear(); firstNs = timeNs
                warnings += "Pressure gap reset baseline calibration."
            }
            if (calibration.size < 1024) calibration += pressureHpa
            if (timeNs - firstNs!! < 3_000_000_000L || calibration.size < 3) return
            val sorted = calibration.sorted()
            val middle = sorted.size / 2
            reference = if (sorted.size % 2 == 0) (sorted[middle - 1] + sorted[middle]) / 2 else sorted[middle]
            filtered = reference!!
            points += HeightPoint(timeNs, 0.0)
            calibration.clear()
            return
        }
        val seconds = (timeNs - (previousNs ?: timeNs)).toDouble() / 1e9
        val gap = seconds > 2.0
        if (gap) {
            warnings += "Pressure gap >2 s: height trace has a break."
            filtered = pressureHpa
        } else filtered += (1 - exp(-seconds)) * (pressureHpa - filtered) // tau=1 s
        if (points.size >= 20_000) {
            warnings += "Height preview limit reached; raw pressure recording continues."
            return
        }
        points += HeightPoint(timeNs, heightScale * (altitude(filtered) - altitude(reference!!)), gap)
    }

    fun snapshot(nowNs: Long): HeightTrace {
        val notes = warnings.toMutableList()
        val age = lastNs?.let { max(0L, nowNs - it) / 1e9 }
        if (lastNs == null) notes += "No barometer data. Relative height is unavailable."
        else if (reference == null) notes += "Calibrating pressure baseline: stand still for at least 3 s."
        if (age != null && age > 2) notes += "Pressure is stale (>2 s); current height is unavailable."
        notes += "Barometric estimate; changing air pressure can mimic elevation."
        return HeightTrace(points.toList(), reference, age, notes)
    }

    companion object {
        // Same standard-atmosphere relation as Android SensorManager.getAltitude; subtract heights.
        fun altitude(pressureHpa: Double) = 44330.0 * (1 - (pressureHpa / 1013.25).pow(1 / 5.255))
        fun reconstruct(startNs: Long, samples: List<ImuSample>, endNs: Long? = null,
                        heightScale: Double = 1.0): HeightTrace {
            val tracker = RelativeHeightTracker(startNs, heightScale)
            samples.sortedBy { it.timestampNs }.forEach { sample ->
                sample.values.firstOrNull()?.let { tracker.accept(sample.timestampNs, it) }
            }
            return tracker.snapshot(endNs ?: samples.maxOfOrNull { it.timestampNs } ?: startNs)
        }
    }
}

data class HeightPlotPoint(val progress: Double, val heightM: Double, val breakBefore: Boolean = false)

/** Reverse only order and vertical origin. No building/floor-height model or fitted scale. */
data class ReturnHeightReference(val sessionId: String?, val trace: HeightTrace, val stepTimes: List<Long>) {
    val usesSteps get() = stepTimes.isNotEmpty()

    private val reverseCurve: List<HeightPlotPoint> by lazy {
        val end = trace.points.lastOrNull()
        if (end == null) emptyList() else trace.points.asReversed().mapIndexed { index, point ->
            val progress = if (usesSteps) (stepTimes.size - countThrough(stepTimes, point.timestampNs)).toDouble()
                else (end.timestampNs - point.timestampNs) / 1e9
            // A forward gap becomes a break before the next reversed point.
            val gap = index > 0 && trace.points[trace.points.size - index].breakBefore
            HeightPlotPoint(progress, point.relativeM - end.relativeM, gap)
        }
    }
    fun reversed(): List<HeightPlotPoint> = reverseCurve

    private val ranges by lazy {
        reverseCurve.groupBy { it.progress.toInt() }.mapValues { (_, points) ->
            points.minOf { it.heightM }..points.maxOf { it.heightM }
        }
    }

    fun current(trace: HeightTrace, currentSteps: List<Long>): List<HeightPlotPoint> {
        val first = trace.points.firstOrNull() ?: return emptyList()
        return trace.points.map { point ->
            HeightPlotPoint(if (usesSteps) countThrough(currentSteps, point.timestampNs).toDouble()
                else (point.timestampNs - first.timestampNs) / 1e9, point.relativeM, point.breakBefore)
        }
    }

    /** A vertical-only segment can have many heights at one step: return a range, not a false match. */
    fun expectedRange(stepCount: Int): ClosedFloatingPointRange<Double>? {
        if (!usesSteps || stepCount !in 0..stepTimes.size) return null
        return ranges[stepCount]
    }

    companion object {
        fun countThrough(sorted: List<Long>, timeNs: Long): Int {
            var low = 0; var high = sorted.size
            while (low < high) {
                val mid = (low + high) / 2
                if (sorted[mid] <= timeNs) low = mid + 1 else high = mid
            }
            return low
        }
    }
}
