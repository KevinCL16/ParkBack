package edu.utdallas.parkback

import kotlin.math.*

/** Match a trailing window to the saved route using heading changes and relative height. */
internal class ReturnShapeAlignment(reference: ReturnRoute3D) {
    private data class Sample(val distance: Double, val east: Double, val north: Double, val up: Double?)
    private data class Shape(val samples: List<Sample>, val headings: List<Double>, val heightSpan: Double)
    private data class Match(val position: Sample, val cost: Double)
    private val route = mutableListOf<Sample>()
    private val observed = mutableListOf<Sample>()
    private var nextQuery = WINDOW_M
    private var previousMatch: Match? = null
    private var previousDistance = 0.0
    private var consecutive = 0
    private var targetEast = 0.0
    private var targetNorth = 0.0
    private var offsetEast = 0.0
    private var offsetNorth = 0.0
    var matchedWindows = 0
        private set
    var committedWindows = 0
        private set

    init {
        if (reference.hasHeight) {
            for (node in reference.nodes) {
                val last = route.lastOrNull()
                val distance = last?.let { hypot(node.eastM - it.east, node.northM - it.north) } ?: 0.0
                if (last == null || distance > 0.001) {
                    route += Sample((last?.distance ?: 0.0) + distance, node.eastM, node.northM, node.upM)
                }
            }
        }
    }

    fun step(raw: TrajectoryPoint, baseline: TrajectoryPoint, up: Double?): TrajectoryPoint {
        if (route.isEmpty()) return baseline
        val last = observed.lastOrNull()
        val distance = last?.let { hypot(raw.eastM - it.east, raw.northM - it.north) } ?: 0.0
        if (last == null || distance > 0.001) {
            val sample = Sample((last?.distance ?: 0.0) + distance, raw.eastM, raw.northM,
                up?.takeIf { it.isFinite() })
            observed += sample
            if (sample.distance >= nextQuery) {
                nextQuery = sample.distance + 2.0
                updateTarget(sample.distance, baseline)
            }
        }
        val change = hypot(targetEast - offsetEast, targetNorth - offsetNorth)
        if (change > 0.0 && distance > 0.0 && up != null && up.isFinite()) {
            val fraction = min(1.0, min(0.35, distance * 0.5) / change)
            offsetEast += fraction * (targetEast - offsetEast)
            offsetNorth += fraction * (targetNorth - offsetNorth)
        }
        return TrajectoryPoint(baseline.timestampNs, baseline.eastM + offsetEast, baseline.northM + offsetNorth)
    }

    private fun updateTarget(distance: Double, baseline: TrajectoryPoint) {
        val window = window(observed, distance, 1.0)
        val match = window?.takeIf { it.heightSpan >= 0.55 }?.let { match(it, distance) }
        targetEast = offsetEast
        targetNorth = offsetNorth
        val earlier = previousMatch
        if (match == null) {
            previousMatch = null
            consecutive = 0
            return
        }
        matchedWindows++
        val advance = if (earlier == null) 0.0 else
            (match.position.distance - earlier.position.distance) / (distance - previousDistance)
        consecutive = if (advance in 0.55..1.55) consecutive + 1 else 1
        previousDistance = distance
        previousMatch = match
        if (consecutive < 2) return
        val east = match.position.east - baseline.eastM
        val north = match.position.north - baseline.northM
        if (hypot(east, north) > 7.0) return
        committedWindows++
        targetEast = east
        targetNorth = north
    }

    private fun match(observed: Shape, distance: Double): Match? {
        val radius = min(18.0, max(6.0, 0.16 * distance))
        val last = min(route.last().distance - 2.5, distance + radius)
        val candidates = mutableListOf<Match>()
        for (position in ceil(distance - radius).toInt()..floor(last).toInt()) {
            val best = SCALES.mapNotNull { scale ->
                val expected = window(route, position.toDouble(), scale) ?: return@mapNotNull null
                if (expected.heightSpan < 0.45) return@mapNotNull null
                cost(observed, expected)?.let { Match(expected.samples.last(), it) }
            }.minByOrNull { it.cost }
            if (best != null) candidates += best
        }
        val best = candidates.minByOrNull { it.cost } ?: return null
        if (candidates.any { abs(it.position.distance - best.position.distance) >= 3.0 && it.cost - best.cost < 0.22 }) {
            return null
        }
        return best
    }

    private fun cost(a: Shape, b: Shape): Double? {
        val deltas = a.headings.zip(b.headings) { actual, expected -> wrap(actual - expected) }
        val headingBias = atan2(deltas.sumOf { sin(it) }, deltas.sumOf { cos(it) })
        if (abs(headingBias) > Math.toRadians(25.0)) return null
        val headingError = sqrt(deltas.sumOf { wrap(it - headingBias).pow(2) } / deltas.size)
        if (headingError > Math.toRadians(16.0)) return null
        val elevation = a.samples.zip(b.samples) { actual, expected -> actual.up!! - expected.up!! }
        val offset = elevation.average()
        val heightError = sqrt(elevation.sumOf { (it - offset).pow(2) } / elevation.size)
        if (heightError > 0.45) return null
        return hypot(headingError / Math.toRadians(15.0), heightError / 0.45)
    }

    private fun window(track: List<Sample>, distance: Double, scale: Double): Shape? {
        if (distance - WINDOW_M * scale < 0.0) return null
        val samples = (6 downTo 0).map { sampleAt(track, distance - it * 4.0 * scale) }
        val heights = samples.map { it.up ?: return null }
        val chords = samples.zipWithNext { a, b -> b.east - a.east to b.north - a.north }
        if (chords.any { hypot(it.first, it.second) < 2.0 }) return null
        return Shape(samples, chords.map { atan2(it.second, it.first) }, heights.max() - heights.min())
    }

    private fun sampleAt(track: List<Sample>, distance: Double): Sample {
        val index = track.binarySearchBy(distance) { it.distance }
        if (index >= 0) return track[index]
        val rightIndex = -index - 1
        val a = track[rightIndex - 1]
        val b = track[rightIndex]
        val fraction = (distance - a.distance) / (b.distance - a.distance)
        val height = if (a.up != null && b.up != null) a.up + fraction * (b.up - a.up) else null
        return Sample(distance, a.east + fraction * (b.east - a.east), a.north + fraction * (b.north - a.north), height)
    }

    private fun wrap(radians: Double): Double = atan2(sin(radians), cos(radians))

    private companion object {
        const val WINDOW_M = 24.0
        val SCALES = listOf(0.90, 0.95, 1.00, 1.05, 1.10)
    }
}
