package edu.utdallas.parkback

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import java.util.Locale
import kotlin.math.*

/** Height has its own axis; it is never converted into a floor number or fake planar step. */
class HeightProfileView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private var current = emptyList<HeightPlotPoint>()
    private var reference = emptyList<HeightPlotPoint>()
    private var label = "Elapsed time (s)"

    init { setBackgroundColor(Color.rgb(248, 250, 249)); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }

    fun setData(trace: HeightTrace?, steps: List<Long>, outbound: ReturnHeightReference?) {
        val first = trace?.points?.firstOrNull()
        current = if (outbound != null && trace != null) outbound.current(trace, steps)
            else trace?.points?.map { HeightPlotPoint((it.timestampNs - first!!.timestampNs) / 1e9, it.relativeM, it.breakBefore) } ?: emptyList()
        reference = outbound?.reversed() ?: emptyList()
        label = when { outbound == null -> "Elapsed time (s)"; outbound.usesSteps -> "Return progress (detected steps)";
            else -> "Elapsed time (s); pacing may differ" }
        contentDescription = "Relative barometric height. Latest ${trace?.currentM ?: "unavailable"} metres. " +
            if (outbound == null) "No return reference." else "Orange current, blue reversed outbound reference. $label."
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        fun text(value: String, x: Float, y: Float) {
            paint.color = Color.DKGRAY; paint.style = Paint.Style.FILL; paint.textSize = 12 * density
            canvas.drawText(value, x, y, paint)
        }
        val all = current + reference
        if (all.isEmpty()) { text("Stand still 3 s for height baseline…", 8 * density, 35 * density); return }
        val left = 48 * density; val right = width - 18 * density
        val top = 35 * density; val bottom = height - 42 * density
        if (right <= left || bottom <= top) return
        val maxX = max(1.0, all.maxOf { it.progress })
        val minH = min(-.5, all.minOf { it.heightM })
        val maxH = max(.5, all.maxOf { it.heightM })
        val padding = (maxH - minH) * .1
        fun x(value: Double) = (left + value / maxX * (right - left)).toFloat()
        fun y(value: Double) = (bottom - (value - minH + padding) / (maxH - minH + 2 * padding) * (bottom - top)).toFloat()
        for (index in 0..4) {
            val h = minH + (maxH - minH) * index / 4
            paint.color = Color.LTGRAY; paint.strokeWidth = density
            canvas.drawLine(left, y(h), right, y(h), paint)
            text(String.format(Locale.US, "%.1f", h), 2 * density, y(h) + 4 * density)
        }
        fun curve(points: List<HeightPlotPoint>, color: Int) {
            if (points.isEmpty()) return
            val path = Path()
            points.forEachIndexed { index, point ->
                if (index == 0 || point.breakBefore) path.moveTo(x(point.progress), y(point.heightM))
                else path.lineTo(x(point.progress), y(point.heightM))
            }
            paint.color = color; paint.style = Paint.Style.STROKE; paint.strokeWidth = 2.5f * density
            canvas.drawPath(path, paint)
            paint.style = Paint.Style.FILL
            val last = points.last()
            canvas.drawCircle(x(last.progress), y(last.heightM), 3 * density, paint)
        }
        curve(reference, Color.rgb(40, 105, 185))
        curve(current, Color.rgb(205, 95, 25))
        text("Height (m): orange now / blue reference", 8 * density, 18 * density)
        text("0", left, bottom + 16 * density)
        text(String.format(Locale.US, "%.0f", maxX), right - 22 * density, bottom + 16 * density)
        text(label, left, height - 7 * density)
    }
}
