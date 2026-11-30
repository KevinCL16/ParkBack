package edu.utdallas.parkback

import kotlin.math.*

internal data class GpsFix(
    val timeNs: Long, val latitude: Double, val longitude: Double, val accuracyM: Double, val mock: Boolean
)

internal object GpsStepCalibration {
    const val MAX_ACCURACY_M = 8.0
    const val MAX_FIX_GAP_NS = 3_000_000_000L
    private const val WINDOW_NS = 20_000_000_000L
    private const val RETRY_NS = 5_000_000_000L
    private const val MAX_STEP_GAP_NS = 2_500_000_000L
    private val minDirectionCosine = cos(Math.toRadians(35.0))

    internal data class Span(val startNs: Long, val endNs: Long, val metres: Double, val steps: Int) {
        val metresPerStep get() = metres / steps
    }

    internal data class Estimate(val spans: List<Span>) {
        val metres get() = spans.sumOf { it.metres }
        val steps get() = spans.sumOf { it.steps }
        val metresPerStep get() = metres / steps
    }

    fun fixStatus(providerStatus: String, ageNs: Long?, accuracyM: Double?, mock: Boolean): String = when {
        providerStatus == "permission_denied" -> "GPS off — allow Precise location"
        providerStatus == "provider_disabled" -> "GPS off — turn on Android Location"
        providerStatus == "provider_unavailable" -> "GPS provider unavailable"
        ageNs == null || accuracyM == null -> "GPS waiting for first fix…"
        ageNs > MAX_FIX_GAP_NS -> "GPS signal lost — waiting for a new fix…"
        mock -> "GPS simulated fix — cannot calibrate"
        accuracyM > MAX_ACCURACY_M -> "GPS weak (±${ceil(accuracyM).toInt()} m) — wait for GPS ready"
        else -> "GPS ready (±${ceil(accuracyM).toInt()} m)"
    }

    fun estimate(recording: PdrRecording, fixes: List<GpsFix>): Estimate {
        require(!recording.synthetic) { "Use a real outdoor GPS test walk." }
        require(recording.detectorRegistered && recording.steps.isNotEmpty()) {
            "No hardware step events. Allow Physical activity and use a phone with Step Detector."
        }
        val steps = recording.steps.distinct().sorted()
        val usable = fixes.filter { !it.mock && it.accuracyM in 0.0..MAX_ACCURACY_M }
        require(usable.size > 1) { "No usable GPS track. Start a GPS test outdoors and wait for GPS ready." }
        val spans = mutableListOf<Span>()
        var first = 0
        var last = 1
        while (first < usable.lastIndex && last < usable.size) {
            val start = usable[first].timeNs
            if (usable[last].timeNs - usable[last - 1].timeNs > MAX_FIX_GAP_NS) {
                first = last++
                continue
            }
            if (usable[last].timeNs - start < WINDOW_NS) {
                last++
                continue
            }
            val span = evaluate(usable.subList(first, last + 1), steps)
            if (span != null) {
                spans += span
                first = last++
            } else {
                while (first < last && usable[first].timeNs - start < RETRY_NS) first++
            }
        }
        val lengths = spans.map { it.metresPerStep }.sorted()
        val median = if (lengths.isEmpty()) 0.0 else
            (lengths[lengths.lastIndex / 2] + lengths[lengths.size / 2]) / 2.0
        val estimate = Estimate(spans.filter { abs(it.metresPerStep - median) <= 0.15 * median })
        require(estimate.spans.size >= 2 && estimate.steps >= 30) {
            "Too little consistent GPS and step data. Keep walking outdoors with GPS ready for a longer stretch."
        }
        return estimate
    }

    private fun evaluate(fixes: List<GpsFix>, allSteps: List<Long>): Span? {
        val start = fixes.first()
        val end = fixes.last()
        val duration = end.timeNs - start.timeNs
        val heading = displacement(start, end)
        val metres = hypot(heading.first, heading.second)
        if (metres < 16.0 || metres / (duration / 1e9) > 3.1) return null

        fun stepsThrough(time: Long): Int {
            val index = allSteps.binarySearch(time)
            return if (index >= 0) index + 1 else -index - 1
        }
        // (start, end] prevents a boundary step from being counted twice.
        val steps = allSteps.subList(stepsThrough(start.timeNs), stepsThrough(end.timeNs))
        if (steps.size < 14 || metres / steps.size !in 0.35..1.4) return null
        if (steps.first() - start.timeNs > MAX_STEP_GAP_NS || end.timeNs - steps.last() > MAX_STEP_GAP_NS ||
            steps.zipWithNext().any { (a, b) -> b - a > MAX_STEP_GAP_NS }) return null

        val oneThird = fixes.minBy { abs(it.timeNs - (start.timeNs + duration / 3)) }
        val twoThirds = fixes.minBy { abs(it.timeNs - (end.timeNs - duration / 3)) }
        for ((a, b) in listOf(start to oneThird, oneThird to twoThirds, twoThirds to end)) {
            val (east, north) = displacement(a, b)
            val length = hypot(east, north)
            val projection = east * heading.first + north * heading.second
            if (length < 3.0 || projection < length * metres * minDirectionCosine) return null
        }
        return Span(start.timeNs, end.timeNs, metres, steps.size)
    }

    private fun displacement(a: GpsFix, b: GpsFix): Pair<Double, Double> {
        val radius = 6_371_000.0
        val lonDelta = (b.longitude - a.longitude + 540.0) % 360.0 - 180.0
        return Pair(radius * Math.toRadians(lonDelta) * cos(Math.toRadians((a.latitude + b.latitude) / 2)),
            radius * Math.toRadians(b.latitude - a.latitude))
    }
}
