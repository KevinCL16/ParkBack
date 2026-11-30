package edu.utdallas.parkback

import kotlin.math.hypot
import kotlin.math.sqrt

/** Compare the same walked prefix under both heading estimates before changing the displayed route. */
internal class GarageReturnTracking(private val compassRoute: ReturnRoute3D,
                                    val relativeRoute: ReturnRoute3D?) {
    data class Frame(val route: ReturnRoute3D, val points: List<TrajectoryPoint>, val usesRelative: Boolean)

    private class Walk {
        private val points = mutableListOf<TrajectoryPoint>()
        private val arc = mutableListOf<Double>()
        val length get() = arc.lastOrNull() ?: 0.0

        fun append(input: List<TrajectoryPoint>) {
            for (i in points.size until input.size) {
                val current = input[i]
                val before = points.lastOrNull()
                val distance = before?.let { hypot(current.eastM - it.eastM, current.northM - it.northM) } ?: 0.0
                arc += length + distance
                points += current
            }
        }

        fun rms(reference: Walk, end: Int): Double {
            var squared = 0.0
            var count = 0
            for (metres in 4..end step 2) {
                val (east, north) = at(metres.toDouble())
                val (refEast, refNorth) = reference.at(metres.toDouble())
                val dx = east - refEast
                val dy = north - refNorth
                squared += dx * dx + dy * dy
                count++
            }
            return sqrt(squared / count)
        }

        private fun at(distance: Double): Pair<Double, Double> {
            val i = arc.binarySearch(distance)
            if (i >= 0) return points[i].eastM to points[i].northM
            val right = -i - 1
            val a = points[right - 1]
            val b = points[right]
            val f = (distance - arc[right - 1]) / (arc[right] - arc[right - 1])
            return a.eastM + f * (b.eastM - a.eastM) to a.northM + f * (b.northM - a.northM)
        }
    }

    private fun reference(route: ReturnRoute3D) = Walk().apply {
        append(route.nodes.map { TrajectoryPoint(0L, it.eastM, it.northM) })
    }

    private val compassReference = reference(compassRoute)
    private val relativeReference = relativeRoute?.let(::reference)
    private val compassWalk = Walk()
    private val relativeWalk = Walk()
    private val compassAlignment = ReturnPathAlignment(compassRoute)
    private val relativeAlignment = relativeRoute?.let(::ReturnPathAlignment)
    private var checkM = 15
    private var candidate: Boolean? = null
    private var consecutive = 0
    private var selected: Boolean? = null
    var decisionM: Int? = null
        private set
    val route get() = if (selected == true) requireNotNull(relativeRoute) else compassRoute

    fun update(compass: List<TrajectoryPoint>, relative: List<TrajectoryPoint>?, height: HeightTrace?): Frame {
        val reference = relativeReference
        if (selected == null && reference != null && relative != null && relative != compass && checkM <= LAST_CHECK_M) {
            compassWalk.append(compass)
            relativeWalk.append(relative)
            val limit = minOf(compassWalk.length, relativeWalk.length, compassReference.length - END_RESERVE_M,
                reference.length - END_RESERVE_M, LAST_CHECK_M.toDouble())
            while (checkM <= limit && selected == null) {
                val a = compassWalk.rms(compassReference, checkM)
                val b = relativeWalk.rms(reference, checkM)
                val best = minOf(a, b)
                val other = maxOf(a, b)
                val winner = if (best <= 2.8 && other - best >= .55 && best <= .78 * other) b < a else null
                consecutive = if (winner == null) 0 else if (winner == candidate) consecutive + 1 else 1
                candidate = winner
                if (consecutive >= 2) {
                    selected = winner
                    decisionM = checkM
                }
                checkM += 5
            }
        }
        return if (selected == true && relative != null && relativeAlignment != null) {
            Frame(requireNotNull(relativeRoute), relativeAlignment.update(relative, height), true)
        } else {
            Frame(compassRoute, compassAlignment.update(compass, height), false)
        }
    }

    companion object {
        const val MODE = "garage_heading_consensus_v3"
        private const val LAST_CHECK_M = 50
        private const val END_RESERVE_M = 8.0

        @JvmOverloads
        fun from(outbound: PdrRecording, learnedModel: LearnedStepModel? = null): GarageReturnTracking {
            val compass = ReturnRoute3D.from(outbound.copy(gameRotation = emptyList()), learnedModel)
            val hasRelative = outbound.gameRotation.isNotEmpty() && outbound.detectorRegistered &&
                outbound.recordedStepSource?.startsWith("accelerometer") != true
            val relative = if (hasRelative) ReturnRoute3D.from(outbound, learnedModel) else null
            return GarageReturnTracking(compass, relative)
        }
    }
}
