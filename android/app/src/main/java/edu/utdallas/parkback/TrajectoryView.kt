package edu.utdallas.parkback

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.*

/** Auto-fitted local ENU plot: equal metre scales, magnetic north up, no map/network. */
class TrajectoryView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    var isLive: Boolean = false
        set(value) { field = value; invalidate() }
    var isReturn: Boolean = false
        set(value) { field = value; invalidate() }
    var liveHeadingDeg: Double? = null
        set(value) { field = value; invalidate() }
    var result: PdrResult? = null
        set(value) {
            field = value
            contentDescription = if (value == null) "No trajectory preview yet." else
                "Trajectory preview. ${value.stepCount} steps, ${value.distanceM} metres. " +
                    "Start at origin; endpoint ${value.points.last().eastM} metres east, ${value.points.last().northM} metres north."
            invalidate()
        }

    init {
        setBackgroundColor(Color.rgb(248, 250, 249))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "No trajectory preview yet."
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        fun label(text: String, x: Float, y: Float, color: Int = Color.DKGRAY) {
            paint.style = Paint.Style.FILL; paint.color = color; paint.textSize = 13 * density
            canvas.drawText(text, x, y, paint)
        }
        val route = result
        if (route == null) { label("Waiting for trajectory samples…", 12 * density, 40 * density); return }
        val points = route.points
        val left = 32 * density
        val top = 36 * density
        val right = width - 24 * density
        val bottom = height - 54 * density
        if (right <= left || bottom <= top) return
        val minEast = points.minOf { it.eastM }; val maxEast = points.maxOf { it.eastM }
        val minNorth = points.minOf { it.northM }; val maxNorth = points.maxOf { it.northM }
        val eastSpan = max(1.0, maxEast - minEast)
        val northSpan = max(1.0, maxNorth - minNorth)
        val scale = min((right - left) / eastSpan, (bottom - top) / northSpan) / 1.15
        val centreEast = (minEast + maxEast) / 2
        val centreNorth = (minNorth + maxNorth) / 2
        fun x(east: Double) = ((left + right) / 2 + (east - centreEast) * scale).toFloat()
        fun y(north: Double) = ((top + bottom) / 2 - (north - centreNorth) * scale).toFloat()
        val visibleEast = (right - left) / scale
        val visibleNorth = (bottom - top) / scale
        val desired = max(visibleEast, visibleNorth) / 5
        val base = 10.0.pow(floor(log10(desired)))
        val grid = base * when { desired / base >= 5 -> 5; desired / base >= 2 -> 2; else -> 1 }
        paint.color = Color.rgb(215, 222, 218); paint.strokeWidth = density
        var east = ceil((centreEast - visibleEast / 2) / grid) * grid
        while (east <= centreEast + visibleEast / 2) {
            canvas.drawLine(x(east), top, x(east), bottom, paint); east += grid
        }
        var north = ceil((centreNorth - visibleNorth / 2) / grid) * grid
        while (north <= centreNorth + visibleNorth / 2) {
            canvas.drawLine(left, y(north), right, y(north), paint); north += grid
        }
        val path = Path().apply {
            moveTo(x(points.first().eastM), y(points.first().northM))
            points.drop(1).forEach { lineTo(x(it.eastM), y(it.northM)) }
        }
        paint.color = Color.rgb(25, 99, 160); paint.style = Paint.Style.STROKE; paint.strokeWidth = 3 * density
        canvas.drawPath(path, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(24, 122, 66)
        canvas.drawCircle(x(0.0), y(0.0), 7 * density, paint)
        val end = points.last()
        paint.color = Color.rgb(190, 40, 40); paint.strokeWidth = 3 * density
        val endX = x(end.eastM); val endY = y(end.northM); val radius = 7 * density
        canvas.drawLine(endX - radius, endY - radius, endX + radius, endY + radius, paint)
        canvas.drawLine(endX - radius, endY + radius, endX + radius, endY - radius, paint)
        liveHeadingDeg?.let { degrees ->
            val radians = Math.toRadians(degrees)
            val arrow = 24 * density
            val tipX = endX + sin(radians).toFloat() * arrow
            val tipY = endY - cos(radians).toFloat() * arrow
            paint.color = Color.rgb(110, 55, 160)
            canvas.drawLine(endX, endY, tipX, tipY, paint)
            for (angle in listOf(radians - 0.5, radians + 0.5)) {
                canvas.drawLine(tipX, tipY, tipX - sin(angle).toFloat() * 9 * density,
                    tipY + cos(angle).toFloat() * 9 * density, paint)
            }
        }
        val northLabel = if (route.headingCalibrated) "Calibrated north" else "Magnetic north"
        val prefix = if (isLive) "LIVE • " else ""
        label(if (route.synthetic) "SYNTHETIC TEST ONLY" else "$prefix$northLabel ↑  East →", 12 * density, 22 * density)
        val origin = if (isReturn) "Start/exit" else "Start/car"
        label("$origin ●   End ×   Grid ${String.format(java.util.Locale.US, "%.2g", grid)} m",
            12 * density, height - 28 * density)
        paint.color = Color.DKGRAY; paint.strokeWidth = 2 * density
        val bar = (grid * scale).toFloat()
        canvas.drawLine(left, height - 15 * density, left + bar, height - 15 * density, paint)
        label("${String.format(java.util.Locale.US, "%.2g", grid)} m", left + bar + 6 * density, height - 10 * density)
    }
}
