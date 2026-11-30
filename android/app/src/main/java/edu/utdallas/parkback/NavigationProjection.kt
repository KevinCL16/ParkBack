package edu.utdallas.parkback

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

internal data class NavigationAxes(val rightEast: Double, val rightNorth: Double) {
    fun x(point: RouteNode) = point.eastM * rightEast + point.northM * rightNorth
    fun groundY(point: RouteNode) = (point.eastM * rightNorth - point.northM * rightEast) * .5
}

internal data class NavigationRise(val fromUpM: Double, val toUpM: Double) {
    val changeM get() = toUpM - fromUpM
}

internal object NavigationProjection {
    val defaultAxes = NavigationAxes(.70710678, -.70710678)
    val northUpAxes = NavigationAxes(1.0, 0.0)

    fun x(point: RouteNode) = defaultAxes.x(point)

    // Canvas Y increases downward. Both ground depth and altitude rise on screen.
    fun y(point: RouteNode, elevationScale: Double = 1.0) =
        defaultAxes.groundY(point) - (point.upM ?: 0.0) * elevationScale

    fun visiblePosition(point: RouteNode, withHeight: Boolean): RouteNode? = when {
        !withHeight -> point.copy(upM = null)
        point.upM != null -> point
        else -> null
    }

    /** Azimuth is clockwise from north in the same frame used for the walked route. */
    fun axesForHeading(degrees: Double): NavigationAxes {
        val radians = Math.toRadians(degrees)
        return NavigationAxes(cos(radians), -sin(radians))
    }

    fun smoothHeading(previous: Double?, next: Double): Double {
        if (previous == null) return next
        val delta = ((next - previous + 540) % 360) - 180
        return (previous + .55 * delta + 360) % 360
    }

    fun walkingHeading(from: RouteNode, to: RouteNode): Double? {
        val east = to.eastM - from.eastM
        val north = to.northM - from.northM
        if (hypot(east, north) < .25) return null
        return (Math.toDegrees(atan2(east, north)) + 360) % 360
    }

    /** Keep a sustained terminal ascent or descent broadside so depth cannot hide the climb. */
    fun axesForRoute(nodes: List<RouteNode>): NavigationAxes {
        val end = nodes.lastOrNull() ?: return defaultAxes
        val endUp = end.upM ?: return defaultAxes
        var distance = 0.0
        for (i in nodes.lastIndex - 1 downTo 0) {
            val at = nodes[i]
            val next = nodes[i + 1]
            distance += hypot(next.eastM - at.eastM, next.northM - at.northM)
            if (distance < 8.0) continue
            if (abs(endUp - (at.upM ?: return defaultAxes)) < .55) return defaultAxes
            val east = end.eastM - at.eastM
            val north = end.northM - at.northM
            val chord = hypot(east, north)
            if (chord < 4.0) return defaultAxes
            val sign = if (east - north >= 0) 1.0 else -1.0
            return NavigationAxes(sign * east / chord, sign * north / chord)
        }
        return defaultAxes
    }

    /** Measure the latest local height change and stop at any missing part of the trail. */
    fun recentRise(trail: List<RouteNode?>, position: RouteNode): NavigationRise? {
        val endUp = position.upM ?: return null
        var previous = position
        var distance = 0.0
        var totalChange = 0.0
        for (i in trail.indices.reversed()) {
            val at = trail[i] ?: break
            val up = at.upM ?: break
            distance += ReturnRoute3D.distance(previous, at)
            totalChange += abs(previous.upM!! - up)
            previous = at
            if (distance >= 6.0) break
        }
        val fromUp = previous.upM ?: return null
        val change = endUp - fromUp
        return if (abs(change) >= .45 && abs(change) >= .6 * totalChange) {
            NavigationRise(fromUp, endUp)
        } else null
    }
}

/** Shared viewport for the saved path, the live path, and their height guides. */
internal class NavigationViewport private constructor(
    private val withHeight: Boolean,
    private val axes: NavigationAxes,
    private val horizontalScale: Double,
    private val verticalScale: Double,
    private val centerX: Double,
    private val centerY: Double,
    private val offsetX: Double,
    private val offsetY: Double,
) {
    fun x(point: RouteNode): Double = offsetX + axes.x(point) * horizontalScale - centerX

    fun y(point: RouteNode): Double = offsetY + horizontalY(point, withHeight, axes) * horizontalScale -
        (if (withHeight) point.upM ?: 0.0 else 0.0) * verticalScale - centerY

    companion object {
        private fun horizontalY(point: RouteNode, withHeight: Boolean, axes: NavigationAxes) =
            axes.groundY(point) * if (withHeight) 1.0 else 2.0

        fun follow(position: RouteNode, width: Double, height: Double, density: Double,
                   withHeight: Boolean, headingDeg: Double): NavigationViewport {
            val axes = NavigationProjection.axesForHeading(headingDeg)
            val horizontal = max(1.0, width - 40 * density) / 56.0
            val vertical = 14 * density
            val centerX = axes.x(position) * horizontal
            val centerY = horizontalY(position, withHeight, axes) * horizontal -
                (if (withHeight) position.upM ?: 0.0 else 0.0) * vertical
            val top = min(62 * density, height * .25)
            val bottom = height - min(52 * density, height * .24)
            return NavigationViewport(withHeight, axes, horizontal, vertical,
                centerX, centerY, width / 2, top + .68 * (bottom - top))
        }

        @JvmOverloads
        fun fit(points: List<RouteNode>, width: Double, height: Double, density: Double,
                withHeight: Boolean, axes: NavigationAxes = NavigationProjection.defaultAxes): NavigationViewport {
            val viewAxes = if (withHeight) axes else NavigationProjection.northUpAxes
            val xMin = points.minOf { viewAxes.x(it) }
            val xMax = points.maxOf { viewAxes.x(it) }
            val yMin = points.minOf { horizontalY(it, withHeight, viewAxes) }
            val yMax = points.maxOf { horizontalY(it, withHeight, viewAxes) }
            val upMin = if (withHeight) min(0.0, points.minOf { it.upM ?: 0.0 }) else 0.0
            val upMax = if (withHeight) max(0.0, points.maxOf { it.upM ?: 0.0 }) else 0.0
            val inset = 20 * density
            val top = min(62 * density, height * .25)
            val bottom = height - min(52 * density, height * .24)
            val plotWidth = max(1.0, width - 2 * inset)
            val plotHeight = max(1.0, bottom - top)
            val widthScale = plotWidth / max(2.0, xMax - xMin)
            val depthSpan = max(2.0, yMax - yMin)
            val upSpan = upMax - upMin
            // Keep nearby levels distinct even when a long aisle compresses the horizontal scale.
            // Bound the visual exaggeration so the entire route still fits on tall structures.
            val minVertical = if (axes == NavigationProjection.defaultAxes) 10.0 else 14.0
            val verticalScale = if (upSpan > 0.001) min(
                max(minVertical * density, min(widthScale, plotHeight / depthSpan)), .55 * plotHeight / upSpan
            ) else 0.0
            val horizontalScale = min(widthScale, (plotHeight - upSpan * verticalScale) / depthSpan)
            val centerX = (xMin + xMax) / 2 * horizontalScale
            val centerY = (yMin + yMax) / 2 * horizontalScale - (upMin + upMax) / 2 * verticalScale
            return NavigationViewport(withHeight, viewAxes, horizontalScale, verticalScale,
                centerX, centerY, width / 2, (top + bottom) / 2)
        }
    }
}
