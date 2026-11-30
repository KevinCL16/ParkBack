package edu.utdallas.parkback

import kotlin.math.*

/** Applies a bounded heading adjustment only to future steps on the visual return trail. */
internal class ReturnPathAlignment(reference: ReturnRoute3D) {
    private data class Point(val east: Double, val north: Double)

    private val route = reference.nodes.map { Point(it.eastM, it.northM) }
    private val metres = DoubleArray(route.size).also { positions ->
        for (i in 1 until route.size) {
            positions[i] = positions[i - 1] + hypot(route[i].east-route[i - 1].east, route[i].north-route[i - 1].north)
        }
    }
    private val path = mutableListOf<TrajectoryPoint>()
    private var travelled = 0.0
    private var windowEnd = 5.0
    private var rawStart = Point(0.0, 0.0)
    private var refStart = route.first()
    private val recentBias = ArrayDeque<Double?>()
    private var correctionDeg = 0.0
    private val shape by lazy { ReturnShapeAlignment(reference) }
    private val displayed = mutableListOf<TrajectoryPoint>()
    private var headingAdjusted = false
    private var shapeAdjusted = false
    val adjusted get() = headingAdjusted || shapeAdjusted

    fun update(raw: List<TrajectoryPoint>, height: HeightTrace?): List<TrajectoryPoint> {
        val baseline = update(raw)
        val usable = height?.takeIf { it.calibrated && it.sampleAgeS != null && it.sampleAgeS <= 2 &&
            it.points.none { point -> point.breakBefore } }?.points.orEmpty()
        for (i in displayed.size until baseline.size) {
            val step = raw[i]
            val index = usable.binarySearchBy(step.timestampNs) { it.timestampNs }
            val pressure = usable.getOrNull(if (index >= 0) index else -index - 2)
            val up = pressure?.takeIf { step.timestampNs - it.timestampNs <= 2_000_000_000L }?.relativeM
            val corrected = shape.step(step, baseline[i], up)
            displayed += corrected
            if (hypot(corrected.eastM - baseline[i].eastM, corrected.northM - baseline[i].northM) > 1e-7) {
                shapeAdjusted = true
            }
        }
        return displayed
    }

    fun update(raw: List<TrajectoryPoint>): List<TrajectoryPoint> {
        if (raw.isNotEmpty() && path.isEmpty()) {
            path += raw.first()
            rawStart = Point(raw.first().eastM, raw.first().northM)
        }
        for (i in path.size until raw.size) {
            val before = raw[i - 1]
            val point = raw[i]
            val east = point.eastM - before.eastM
            val north = point.northM - before.northM
            val radians = Math.toRadians(correctionDeg)
            val last = path.last()
            path += TrajectoryPoint(point.timestampNs,
                last.eastM + east * cos(radians) - north * sin(radians),
                last.northM + east * sin(radians) + north * cos(radians))
            if (abs(correctionDeg) > 1e-9) headingAdjusted = true

            val stepM = hypot(east, north)
            while (windowEnd <= travelled + stepM && windowEnd < metres.last()) {
                val fraction = (windowEnd - travelled) / stepM
                val sample = Point(before.eastM + fraction * east, before.northM + fraction * north)
                val target = referenceAt(windowEnd)
                updateBias(sample, target)
                rawStart = sample
                refStart = target
                windowEnd += 5.0
            }
            travelled += stepM
        }
        return path
    }

    private fun referenceAt(distanceM: Double): Point {
        val index = metres.binarySearch(distanceM)
        if (index >= 0) return route[index]
        val right = -index - 1
        val left = right - 1
        val fraction = (distanceM - metres[left]) / (metres[right] - metres[left])
        return Point(route[left].east + fraction * (route[right].east-route[left].east),
            route[left].north + fraction * (route[right].north-route[left].north))
    }

    private fun updateBias(rawEnd: Point, refEnd: Point) {
        val east = rawEnd.east - rawStart.east
        val north = rawEnd.north - rawStart.north
        val refEast = refEnd.east - refStart.east
        val refNorth = refEnd.north - refStart.north
        val straight = min(hypot(east, north), hypot(refEast, refNorth)) >= 4.65
        val delta = Math.toDegrees(atan2(east*refNorth - north*refEast, east*refEast + north*refNorth))
        recentBias.addLast(delta.takeIf { straight && abs(it) <= 25 })
        if (recentBias.size > 5) recentBias.removeFirst()
        val usable = recentBias.filterNotNull()
        var target = 0.0
        if (usable.size >= 3) {
            val center = median(usable)
            if (median(usable.map { abs(it - center) }) <= 4) target = center.coerceIn(-12.0, 12.0)
        }
        correctionDeg += (target - correctionDeg).coerceIn(-4.0, 4.0)
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val half = sorted.size / 2
        return (sorted[half] + sorted[(sorted.size - 1) / 2]) / 2
    }

    companion object {
        const val MODE = "local_straight_legs_v1"
        const val HEIGHT_MODE = "local_heading_height_v2"
    }
}
