package edu.utdallas.parkback

import java.util.ArrayDeque
import kotlin.math.abs

internal data class AccelerationPeak(val timeNs: Long, val prominence: Double)
data class RecoveredStartupStep(val timeNs: Long, val fixedDistanceScale: Double)

/** Finds an uninterrupted acceleration cadence leading into hardware step events. */
internal class StartupStepRecovery(private val weightDistance: Boolean = false) {
    private val peaks = ArrayDeque<AccelerationPeak>()

    fun accept(peak: AccelerationPeak) {
        if (!peak.prominence.isFinite() || peak.prominence <= 0) return
        peaks.addLast(peak)
        while (peak.timeNs - peaks.first.timeNs > HISTORY_NS + MAX_INTERVAL_NS) peaks.removeFirst()
    }

    fun hasPrefix(firstHardware: Long): Boolean = peaks.count {
        it.timeNs >= firstHardware - HISTORY_NS && it.timeNs < firstHardware - MATCH_NS
    } >= MIN_RECOVERED

    fun before(firstHardware: Long, secondHardware: Long): List<RecoveredStartupStep> {
        val interval = secondHardware - firstHardware
        if (interval !in MIN_INTERVAL_NS..MAX_INTERVAL_NS || !hasPrefix(firstHardware)) return emptyList()
        val ordered = peaks.toList()
        val match = ordered.indices.minByOrNull { abs(ordered[it].timeNs - firstHardware) } ?: return emptyList()
        val reference = ordered[match]
        if (abs(reference.timeNs - firstHardware) > MATCH_NS) return emptyList()
        var first = match
        while (first > 0) {
            val candidate = ordered[first - 1].timeNs
            val gap = ordered[first].timeNs - candidate
            if (firstHardware - candidate > HISTORY_NS || gap !in MIN_INTERVAL_NS..MAX_INTERVAL_NS ||
                abs(gap - interval) > interval * 0.35) break
            first--
        }
        if (match - first < MIN_RECOVERED) return emptyList()
        return ordered.subList(first, match).map { peak ->
            // Treat weaker inferred pulses conservatively. The matched hardware pulse sets the reference.
            val relative = if (weightDistance) (peak.prominence / reference.prominence).coerceAtMost(1.0) else 1.0
            RecoveredStartupStep(peak.timeNs, relative * relative)
        }
    }

    fun reset() = peaks.clear()

    companion object {
        const val MODE = "accelerometer_prefix_v1"
        const val WEIGHTED_MODE = "accelerometer_prefix_weighted_v2"
        const val WAIT_NS = 1_200_000_000L
        private const val HISTORY_NS = 8_000_000_000L
        private const val MATCH_NS = 200_000_000L
        private const val MIN_INTERVAL_NS = 300_000_000L
        private const val MAX_INTERVAL_NS = 850_000_000L
        private const val MIN_RECOVERED = 4
    }
}
