package edu.utdallas.parkback

import java.util.ArrayDeque
import kotlin.math.*

data class StepLengthConfig(val automatic: Boolean = false, val coefficient: Double = 0.4,
                            val calibrationSessionId: String? = null) {
    init { require(coefficient.isFinite() && coefficient in 0.1..1.2) { "Invalid step-length coefficient." } }
}
data class StepLengthEstimate(val metres: Double, val factor: Double?, val fallback: Boolean,
                              val clamped: Boolean = false)
data class StepCalibration(val coefficient: Double, val steps: Int, val distanceM: Double)

/** Weinberg-inspired magnitude-amplitude heuristic, not a trained or validated gait model.
 * A trailing 0.8 s window uses event time only, so live and saved hardware steps are reproducible.
 */
class StepLengthEstimator(private val config: StepLengthConfig, private val fallbackM: Double) {
    private val samples = ArrayDeque<ImuSample>()
    init { require(fallbackM.isFinite() && fallbackM > 0) }

    fun accept(sample: ImuSample) {
        if (sample.values.size != 3 || !sample.values.all { it.isFinite() } ||
            (samples.isNotEmpty() && sample.timestampNs <= samples.last.timestampNs)) return
        samples.addLast(sample)
        while (samples.size > 4096 || samples.size > 1 &&
            samples.last.timestampNs - samples.first.timestampNs > 12_000_000_000L) samples.removeFirst()
    }

    fun estimate(timeNs: Long): StepLengthEstimate {
        if (!config.automatic) return StepLengthEstimate(fallbackM, null, false)
        val factor = amplitudeFactor(timeNs) ?: return StepLengthEstimate(fallbackM, null, true)
        val raw = config.coefficient * factor
        return StepLengthEstimate(raw.coerceIn(0.25, 1.2), factor, false, raw !in 0.25..1.2)
    }

    internal fun amplitudeFactor(timeNs: Long): Double? {
        val window = samples.filter { it.timestampNs <= timeNs && timeNs - it.timestampNs <= 800_000_000L }
        if (window.size < 8 || window.last().timestampNs - window.first().timestampNs < 250_000_000L ||
            timeNs - window.last().timestampNs > 100_000_000L ||
            window.zipWithNext().any { (a,b) -> b.timestampNs - a.timestampNs > 100_000_000L })
            return null
        val magnitudes = window.map { sqrt(it.values.sumOf { v -> v*v }) }.sorted()
        val amplitude = magnitudes[((magnitudes.size-1)*0.95).toInt()] -
            magnitudes[((magnitudes.size-1)*0.05).toInt()]
        return amplitude.takeIf { it.isFinite() && it >= 0.1 }?.pow(0.25)
    }

    companion object {
        fun estimates(recording: PdrRecording, steps: List<Long>, config: StepLengthConfig,
                      fallbackM: Double): List<StepLengthEstimate> {
            val estimator = StepLengthEstimator(config, fallbackM)
            val input = recording.accelerometer.sortedBy { it.timestampNs }
            var index = 0
            return steps.map { time ->
                while (index < input.size && input[index].timestampNs <= time) estimator.accept(input[index++])
                estimator.estimate(time)
            }
        }

        fun calibrate(recording: PdrRecording, distanceM: Double, forceAccelerometer: Boolean): StepCalibration {
            require(distanceM.isFinite() && distanceM in 3.0..200.0) { "Use a measured level walk of 3–200 m." }
            val times = PdrReconstructor.stepTimes(recording, forceAccelerometer)
            require(times.size >= 10) { "Calibration needs at least 10 detected steps." }
            val values = estimates(recording, times, StepLengthConfig(true), 0.7)
            require(values.all { it.factor != null }) { "Calibration has missing/gapped or weak acceleration. Repeat a level walk." }
            val coefficient = distanceM / values.sumOf { it.factor!! }
            require(coefficient in 0.1..1.2) { "Implausible calibration. Check distance, steps and phone pose." }
            require(values.all { coefficient * it.factor!! in 0.25..1.2 }) { "Calibration would clip step lengths; check the walk." }
            return StepCalibration(coefficient, times.size, distanceM)
        }
    }
}
