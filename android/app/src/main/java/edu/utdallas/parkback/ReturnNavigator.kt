package edu.utdallas.parkback

import kotlin.math.*

data class RouteNode(val eastM: Double, val northM: Double, val upM: Double?)
data class ReturnRoute3D(val sessionId: String, val nodes: List<RouteNode>, val warnings: List<String>) {
    val hasHeight = nodes.all { it.upM != null }
    val cumulativeM: List<Double> = nodes.runningFoldIndexed(0.0) { i, sum, node ->
        if (i == 0) sum else sum + distance(nodes[i-1], node)
    }.drop(1)
    val lengthM get() = cumulativeM.last()
    init { require(nodes.size >= 2 && nodes.all { it.eastM.isFinite() && it.northM.isFinite() && (it.upM == null || it.upM.isFinite()) }) }
    companion object {
        fun distance(a: RouteNode, b: RouteNode): Double = sqrt((a.eastM-b.eastM).pow(2) +
            (a.northM-b.northM).pow(2) + if (a.upM != null && b.upM != null) (a.upM-b.upM).pow(2) else 0.0)

        /** Reverse in the same magnetic ENU frame, translating exit to (0,0,0). */
        @JvmOverloads
        fun from(recording: PdrRecording, learnedModel: LearnedStepModel? = null): ReturnRoute3D {
            val force = recording.recordedStepSource?.startsWith("accelerometer") == true
            val steps = PdrReconstructor.stepTimes(recording, force)
            val result = if (steps.isEmpty() && recording.rotation.isEmpty()) null else
                PdrReconstructor.reconstruct(recording, recording.recordedStepLengthM, force, recording.recordedLengthConfig,
                    learnedModel)
            return create(recording, result, steps, true)
        }

        fun recorded(recording: PdrRecording, result: PdrResult, steps: List<Long>): ReturnRoute3D =
            create(recording, result, steps, false)

        private fun create(recording: PdrRecording, result: PdrResult?, steps: List<Long>,
                           reverse: Boolean): ReturnRoute3D {
            val planar = result?.points ?: listOf(TrajectoryPoint(recording.startNs,0.0,0.0))
            val trace = RelativeHeightTracker.reconstruct(recording.startNs, recording.pressure, recording.endNs,
                recording.calibration.heightScale)
            val useHeight = trace.calibrated && trace.points.isNotEmpty() &&
                trace.sampleAgeS != null && trace.sampleAgeS <= 2 && trace.points.none { it.breakBefore }
            val warnings = mutableListOf<String>()
            if (!useHeight) warnings += "2D only: outbound pressure missing, gapped or stale. No vertical guidance."
            if (result != null) warnings += result.warnings
            if (steps.any { it < (trace.points.firstOrNull()?.timestampNs ?: Long.MIN_VALUE) })
                warnings += "Movement preceded height calibration; initial vertical shape is uncertain."
            fun xy(t: Long): TrajectoryPoint {
                val i = planar.binarySearchBy(t) { it.timestampNs }
                if (i >= 0) return planar[i]
                val left = (-i-2).coerceIn(planar.indices)
                // Height-only events cannot manufacture XY movement between walking steps.
                return planar[left]
            }
            fun z(t: Long): Double? {
                if (!useHeight) return null
                val values=trace.points
                val i=values.binarySearchBy(t) { it.timestampNs }
                if (i>=0) return values[i].relativeM
                val r=(-i-1).coerceIn(values.indices); val l=(r-1).coerceIn(values.indices)
                if (t>=values.last().timestampNs) return values.last().relativeM
                val a=values[l]; val b=values[r]
                val f=if (a.timestampNs==b.timestampNs) 0.0 else (t-a.timestampNs).toDouble()/(b.timestampNs-a.timestampNs)
                return a.relativeM+f*(b.relativeM-a.relativeM)
            }
            val times=(planar.map { it.timestampNs } +
                if (useHeight) trace.points.map { it.timestampNs } else emptyList()).distinct().sorted()
            val outbound=listOf(RouteNode(0.0,0.0,if(useHeight) 0.0 else null)) +
                times.map { t -> xy(t).let { RouteNode(it.eastM,it.northM,z(t)) } }
            val traversal = if (reverse) outbound.asReversed() else outbound
            val origin = traversal.first()
            val relative=traversal.map { RouteNode(it.eastM-origin.eastM,it.northM-origin.northM,
                if (it.upM!=null && origin.upM!=null) it.upM-origin.upM else null) }
            // Remove exact duplicates only; preserve corners and zero-step elevator segments.
            val nodes=mutableListOf(relative.first())
            relative.drop(1).forEach { if (distance(nodes.last(),it)>0.001) nodes+=it }
            require(nodes.size>=2 && nodes.zipWithNext().sumOf { distance(it.first,it.second) }>=1) {
                "Saved route has less than 1 m of usable motion."
            }
            return ReturnRoute3D(requireNotNull(recording.sessionId),nodes,warnings)
        }
    }
}

enum class NavigationCue(val code: String, val message: String) {
    PAUSED("paused", "Guidance paused: heading/steps/height incomplete or stale."),
    RECOVERED("recovered", "路线进度已重新匹配，请核对前方路线。"),
    RECOVERED_DISAGREEMENT("recovered_disagreement", "路线仍有偏差，剩余距离为估计。"),
    DISAGREEMENT("disagreement", "Route disagreement — check position and saved route; no automatic correction."),
    NEAR_CAR("near_car", "Near recorded car position (estimate). Confirm visually."),
    UP("up", "Continue upward along the recorded route."),
    DOWN("down", "Continue downward along the recorded route."),
    DIRECTION_UNAVAILABLE("direction_unavailable", "Direction unavailable; inspect the route."),
    TURN_AROUND("turn_around", "Turn around to follow the saved route."),
    RIGHT("right", "Turn right toward the saved route."),
    LEFT("left", "Turn left toward the saved route."),
    CONTINUE("continue", "Continue along the saved route."),
    PREVIEW_PAUSED("preview_paused", "Navigation paused. Raw recording continues; Stop and inspect the saved data.")
}

data class NavigationUpdate(val position: RouteNode, val target: RouteNode, val progressM: Double,
    val remainingM: Double, val crossTrackM: Double, val heightErrorM: Double?,
    val bearingDeg: Double?, val turnDeg: Double?, val verticalDeltaM: Double?,
    val nearCar: Boolean, val cue: NavigationCue) {
    val status: String get() = cue.message
}

/** Ordered local projection. Never snaps the measured trail or searches the entire route for a shortcut. */
class ReturnNavigator(val route: ReturnRoute3D) {
    private data class Match(val progressM: Double, val distanceM: Double)

    private var progress = 0.0
    private var previous = RouteNode(0.0,0.0,if(route.hasHeight) 0.0 else null)
    private var unmatchedTravelM = 0.0
    private var recoveryMatch: Match? = null
    private var recoverySteps = 0
    private var progressRecovered = false

    fun update(position: RouteNode, headingDeg: Double?, sensorsUsable: Boolean = true): NavigationUpdate {
        require(position.eastM.isFinite() && position.northM.isFinite() && (position.upM==null || position.upM.isFinite()))
        val heightUsable=!route.hasHeight || position.upM!=null
        val usable=sensorsUsable && heightUsable
        val movement=ReturnRoute3D.distance(previous,position).coerceAtMost(2.0)
        var recovered = false
        if (usable) {
            val limit = min(route.lengthM, progress + max(0.4, movement * 1.5))
            val local = matches(position, (progress - 1).coerceAtLeast(0.0), limit).minByOrNull { it.distanceM }
            if (local != null && local.distanceM <= 4) {
                progress = max(progress, local.progressM)
                progressRecovered = false
                resetRecovery()
            } else {
                recovered = tryRecover(position)
            }
        } else {
            resetRecovery()
        }
        previous=position
        val best=pointAt(progress)
        val cross=hypot(position.eastM-best.eastM,position.northM-best.northM)
        val heightError=if(position.upM!=null && best.upM!=null) position.upM-best.upM else null
        val target=pointAt(min(route.lengthM, progress+2.0))
        val dx=target.eastM-position.eastM; val dy=target.northM-position.northM
        val bearing=if(hypot(dx,dy)>0.4 && usable) (Math.toDegrees(atan2(dx,dy))+360)%360 else null
        val turn=if(bearing!=null && headingDeg!=null && headingDeg.isFinite()) (bearing-headingDeg+540)%360-180 else null
        val vertical=if(target.upM!=null && position.upM!=null) target.upM-position.upM else null
        val remaining=route.lengthM-progress
        val near=route.hasHeight && usable && !recovered && progress>=route.lengthM*0.95 && remaining<=1.5 &&
            ReturnRoute3D.distance(position,route.nodes.last())<=1.5
        val cue = when {
            !usable -> NavigationCue.PAUSED
            recovered -> NavigationCue.RECOVERED
            progressRecovered && cross > 4 -> NavigationCue.RECOVERED_DISAGREEMENT
            cross > 4 || (heightError != null && abs(heightError) > 2) -> NavigationCue.DISAGREEMENT
            near -> NavigationCue.NEAR_CAR
            bearing == null && vertical != null && abs(vertical) > 0.4 ->
                if (vertical > 0) NavigationCue.UP else NavigationCue.DOWN
            turn == null -> NavigationCue.DIRECTION_UNAVAILABLE
            abs(turn) > 135 -> NavigationCue.TURN_AROUND
            turn > 25 -> NavigationCue.RIGHT
            turn < -25 -> NavigationCue.LEFT
            else -> NavigationCue.CONTINUE
        }
        return NavigationUpdate(position,target,progress,remaining,cross,heightError,bearing,turn,vertical,near,cue)
    }

    private fun tryRecover(position: RouteNode): Boolean {
        val east = position.eastM - previous.eastM
        val north = position.northM - previous.northM
        val travelled = hypot(east, north)
        if (travelled < 0.25) return false
        unmatchedTravelM += travelled.coerceAtMost(2.0)
        val upper = min(route.lengthM, progress + min(14.0, 2.0 + unmatchedTravelM * 1.5))
        val candidates = matches(position, progress, upper) { dx, dy ->
            val segmentLength = hypot(dx, dy)
            segmentLength >= 0.1 && (dx * east + dy * north) >= segmentLength * travelled * cos(PI / 4)
        }
        val nearest = candidates.minByOrNull { it.distanceM }
        val coherent = nearest != null && nearest.distanceM <= 7.0 && nearest.progressM > progress + 0.4 &&
            candidates.none { abs(it.progressM - nearest.progressM) >= 5.0 && it.distanceM <= nearest.distanceM + 1.0 }
        if (!coherent || nearest == null) {
            recoverySteps = 0
            recoveryMatch = null
            return false
        }
        val prior = recoveryMatch
        recoverySteps = if (prior != null && nearest.progressM - prior.progressM in -0.3..2.5)
            recoverySteps + 1 else 1
        recoveryMatch = nearest
        if (recoverySteps < 3) return false
        progress = nearest.progressM
        progressRecovered = true
        resetRecovery()
        return true
    }

    private fun resetRecovery() {
        unmatchedTravelM = 0.0
        recoverySteps = 0
        recoveryMatch = null
    }

    private fun matches(position: RouteNode, low: Double, high: Double,
                        direction: ((Double, Double) -> Boolean)? = null): List<Match> {
        val first = route.cumulativeM.binarySearch(low).let { if (it >= 0) it else -it - 2 }.coerceAtLeast(0)
        val matches = mutableListOf<Match>()
        for (i in first until route.nodes.lastIndex) {
            val start = route.cumulativeM[i]
            val end = route.cumulativeM[i + 1]
            if (start > high) break
            if (end < low) continue
            val a = route.nodes[i]
            val b = route.nodes[i + 1]
            val dx = b.eastM - a.eastM
            val dy = b.northM - a.northM
            val dz = if (route.hasHeight) b.upM!! - a.upM!! else 0.0
            val lengthSquared = dx * dx + dy * dy + dz * dz
            if (lengthSquared <= 0 || direction?.invoke(dx, dy) == false) continue
            val projection = (position.eastM - a.eastM) * dx + (position.northM - a.northM) * dy +
                if (route.hasHeight) (position.upM!! - a.upM!!) * dz else 0.0
            val along = (start + projection / lengthSquared * (end - start)).coerceIn(max(low, start), min(high, end))
            val point = pointAt(along)
            if (direction != null && route.hasHeight && abs(position.upM!! - point.upM!!) > 1.5) continue
            matches += Match(along, ReturnRoute3D.distance(position, point))
        }
        return matches
    }
    private fun pointAt(distance: Double): RouteNode {
        val i=route.cumulativeM.binarySearch(distance)
        if(i>=0) return route.nodes[i]
        val r=(-i-1).coerceIn(1,route.nodes.lastIndex); val l=r-1
        val span=route.cumulativeM[r]-route.cumulativeM[l]
        val f=if(span==0.0) 0.0 else ((distance-route.cumulativeM[l])/span).coerceIn(0.0,1.0)
        val a=route.nodes[l]; val b=route.nodes[r]
        return RouteNode(a.eastM+f*(b.eastM-a.eastM),a.northM+f*(b.northM-a.northM),
            if(a.upM!=null && b.upM!=null) a.upM+f*(b.upM-a.upM) else null)
    }
}
