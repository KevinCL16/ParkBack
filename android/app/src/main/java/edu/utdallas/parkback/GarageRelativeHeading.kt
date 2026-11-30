package edu.utdallas.parkback

import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Keep the magnetic frame at walking onset and measure subsequent turns without the magnetometer. */
internal class GarageRelativeHeading {
    private data class Pose(val time: Long, val radians: Double?)
    private val magnetic = ArrayDeque<Pose>()
    private val relative = ArrayDeque<Pose>()
    private var previousHardware: Long? = null
    private var sustainedWalk = 0
    private var anchorNs: Long? = null
    private var anchor: Double? = null

    fun acceptMagnetic(time: Long, radians: Double?) = append(magnetic, time, radians)

    fun acceptRelative(time: Long, radians: Double?) {
        val previous = relative.peekLast()?.time
        if (previous != null && time - previous > 1_000_000_000L) {
            anchorNs = null
            anchor = null
            sustainedWalk = 0
        }
        append(relative, time, radians)
    }

    fun hardwareStep(time: Long) {
        val last = previousHardware
        if (last != null && time <= last) return
        previousHardware = time
        if (anchor != null) return
        sustainedWalk = if (last != null && time - last in 320_000_000L..950_000_000L) sustainedWalk + 1 else 0
        if (sustainedWalk >= 3 && anchorNs == null) anchorNs = time
    }

    fun offsetAt(time: Long): Double? {
        val zeroTime = anchorNs ?: return null
        if (time < zeroTime) return null
        val heading = fresh(magnetic, time) ?: return null
        val game = fresh(relative, time) ?: return null
        val zero = anchor ?: run {
            val absoluteStart = fresh(magnetic, zeroTime)
            val relativeStart = fresh(relative, zeroTime)
            if (absoluteStart != null && relativeStart != null) relativeStart - absoluteStart else game - heading
        }.also { anchor = it }
        val delta = game - heading - zero
        return atan2(sin(delta), cos(delta)).takeIf { abs(it) <= Math.toRadians(45.0) }
    }

    private fun append(queue: ArrayDeque<Pose>, time: Long, radians: Double?) {
        if (queue.peekLast()?.let { time <= it.time } == true) return
        queue.addLast(Pose(time, radians))
        while (queue.size > 4096 || time - queue.first.time > 12_000_000_000L) queue.removeFirst()
    }

    private fun fresh(queue: ArrayDeque<Pose>, time: Long): Double? {
        val cursor = queue.descendingIterator()
        while (cursor.hasNext()) {
            val pose = cursor.next()
            if (pose.time <= time) return pose.radians?.takeIf { time - pose.time <= 250_000_000L }
        }
        return null
    }

    companion object {
        const val MODE = "garage_relative_yaw_v1"

        fun replay(recording: PdrRecording, angles: List<ImuSample>, times: List<Long>): List<Double?> {
            val tracker = GarageRelativeHeading()
            val game = recording.gameRotation.sortedBy { it.timestampNs }
            var m = 0
            var g = 0
            var h = 0
            return times.map { t ->
                while (m < angles.size && angles[m].timestampNs <= t) {
                    val sample = angles[m++]
                    tracker.acceptMagnetic(sample.timestampNs, reading(sample.values))
                }
                while (g < game.size && game[g].timestampNs <= t) {
                    val sample = game[g++]
                    tracker.acceptRelative(sample.timestampNs, reading(sample.values))
                }
                while (h < recording.steps.size && recording.steps[h] <= t) tracker.hardwareStep(recording.steps[h++])
                tracker.offsetAt(t)
            }
        }

        fun reading(values: DoubleArray): Double? = runCatching { PdrReconstructor.heading(values) }.getOrNull()
    }
}
