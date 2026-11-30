package edu.utdallas.parkback

import org.json.JSONObject

/** Frozen supervised profile. Inference reads hardware step times and accelerometer samples. */
class LearnedStepModel private constructor(
    private val reference: DoubleArray,
    private val scales: DoubleArray,
    private val weights: DoubleArray,
    private val minM: Double,
    private val maxM: Double
) {
    internal fun predict(intervalS: Double, amplitudeFactor: Double?, fallbackM: Double): Double {
        if (intervalS !in 0.32..0.95 || amplitudeFactor == null || !amplitudeFactor.isFinite()) return fallbackM
        val cadence = (1.0 / intervalS - reference[0]) / scales[0]
        val amplitude = (amplitudeFactor - reference[1]) / scales[1]
        return (weights[0] + weights[1] * cadence + weights[2] * amplitude).coerceIn(minM, maxM)
    }

    internal fun estimateHardwareSteps(recording: PdrRecording, fallbackM: Double): Map<Long, Double> {
        val acceleration = recording.accelerometer.sortedBy { it.timestampNs }
        val estimator = StepLengthEstimator(StepLengthConfig(), fallbackM)
        var index = 0
        var previousNs: Long? = null
        return recording.steps.sorted().associateWith { ns ->
            while (index < acceleration.size && acceleration[index].timestampNs <= ns) estimator.accept(acceleration[index++])
            val interval = previousNs?.let { (ns - it) / 1e9 } ?: 0.0
            previousNs = ns
            predict(interval, estimator.amplitudeFactor(ns), fallbackM)
        }
    }

    companion object {
        fun fromJson(text: String): LearnedStepModel {
            val info = JSONObject(text)
            require(info.getString("algorithm") == "supervised_ridge_v1") { "Unsupported learned step model." }
            fun numbers(key: String, count: Int): DoubleArray {
                val values = info.getJSONArray(key)
                require(values.length() == count) { "Invalid learned model $key." }
                return DoubleArray(count) { values.getDouble(it).also { value ->
                    require(value.isFinite()) { "Non-finite learned model $key." }
                } }
            }
            val names = info.getJSONArray("features")
            require(names.length() == 2 && names.getString(0) == "cadence_hz" &&
                names.getString(1) == "amplitude_quarter_power") { "Unexpected learned model inputs." }
            val scales = numbers("scales", 2)
            val bounds = numbers("bounds_m", 2)
            require(scales.all { it > 0 } && 0 < bounds[0] && bounds[0] < bounds[1]) {
                "Invalid learned model scales or bounds."
            }
            return LearnedStepModel(numbers("defaults", 2), scales, numbers("weights", 3), bounds[0], bounds[1])
        }
    }
}
