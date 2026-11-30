package edu.utdallas.parkback

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.View
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Blue saved 3D route and orange estimated position/trail. */
class Navigation3DView(context: Context): View(context) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val density=resources.displayMetrics.density
    private var route: ReturnRoute3D?=null
    private var axes = NavigationProjection.defaultAxes
    // A null between points represents a gap in the 3D position, never a point on the exit level.
    private val trail=mutableListOf<RouteNode?>()
    private var current: RouteNode? = null
    private var replay: ReturnRoute3D? = null
    private var replayStartedMs: Long? = null
    private var replayHeading: Double? = null
    private var liveHeading: Double? = null
    private var lastPlottedPosition: RouteNode? = null
    private var startLabel = "出口"
    private var endLabel = "停车点"
    private var hasPositionInput = false
    private var recentHeightBreakNs: Long? = null
    val hasRoute get() = route != null
    val canReplay get() = replay != null

    private val savedColor = Color.rgb(32, 97, 166)
    private val walkedColor = Color.rgb(181, 76, 15)
    private val targetColor = Color.rgb(23, 116, 76)
    private val guideColor = Color.rgb(203, 216, 224)
    private val ink = Color.rgb(31, 49, 62)
    private val dashed = DashPathEffect(floatArrayOf(4 * density, 3 * density), 0f)

    fun reset(value: ReturnRoute3D?) {
        route = value
        axes = value?.let { NavigationProjection.axesForRoute(it.nodes) } ?: NavigationProjection.defaultAxes
        current = null
        replay = null
        replayStartedMs = null
        replayHeading = null
        liveHeading = null
        lastPlottedPosition = null
        trail.clear()
        startLabel = "出口"
        endLabel = "停车点"
        hasPositionInput = false
        recentHeightBreakNs = null
        contentDescription = "蓝线是保存路线，橙线是你的轨迹，绿点是终点。"
        invalidate()
    }

    fun showPosition(position: RouteNode, heightBreakNs: Long? = null, headingDeg: Double? = null) {
        val reference = route ?: return
        val point = NavigationProjection.visiblePosition(position, reference.hasHeight)
        if (headingDeg != null && headingDeg.isFinite()) {
            liveHeading = NavigationProjection.smoothHeading(liveHeading, headingDeg)
        }
        if (point != null) lastPlottedPosition = point
        val newHeightBreak = reference.hasHeight && heightBreakNs != null && heightBreakNs != recentHeightBreakNs
        if (newHeightBreak) recentHeightBreakNs = heightBreakNs
        hasPositionInput = true
        current = point
        if (trail.size < 10000) {
            if ((point == null || newHeightBreak) && trail.lastOrNull() != null) trail += null
            val last = trail.lastOrNull()
            if (point != null && (last == null || ReturnRoute3D.distance(last, point) > 0.05)) {
                trail += point
            }
        }
        invalidate()
    }

    internal fun changeLiveRoute(value: ReturnRoute3D, path: List<TrajectoryPoint>, height: HeightTrace?) {
        if (route === value) return
        reset(value)
        val samples = height?.points.orEmpty()
        val lastBreak = samples.lastOrNull { it.breakBefore }?.timestampNs
        recentHeightBreakNs = lastBreak
        for (p in path) {
            val index = samples.binarySearchBy(p.timestampNs) { it.timestampNs }
            val sample = samples.getOrNull(if (index >= 0) index else -index - 2)
            val up = sample?.takeIf { p.timestampNs - it.timestampNs <= 2_000_000_000L }?.relativeM
            // Keep a pressure discontinuity out of the rebuilt 3D prefix.
            if (value.hasHeight && lastBreak != null && p.timestampNs < lastBreak) continue
            val node = NavigationProjection.visiblePosition(RouteNode(p.eastM, p.northM, up), value.hasHeight)
            if (node != null) trail += node
        }
    }

    fun showSaved(reference: ReturnRoute3D, recorded: ReturnRoute3D?, first: String, last: String) {
        reset(reference)
        startLabel = first
        endLabel = last
        replay = (recorded ?: reference).takeIf { !reference.hasHeight || it.hasHeight }
        if (recorded != null) {
            hasPositionInput = true
            trail.addAll(recorded.nodes.map { NavigationProjection.visiblePosition(it, reference.hasHeight) })
            current = trail.lastOrNull()
        }
        invalidate()
    }

    fun play() {
        if (replay == null) return
        replayStartedMs = SystemClock.uptimeMillis()
        replayHeading = null
        invalidate()
    }

    private fun drawReplayPosition(): Pair<List<RouteNode?>, RouteNode?> {
        val started = replayStartedMs ?: return trail to current
        val playback = replay ?: return trail to current
        val durationMs = (playback.lengthM * 95).coerceIn(3500.0, 15000.0)
        val fraction = ((SystemClock.uptimeMillis() - started) / durationMs).coerceIn(0.0, 1.0)
        if (fraction >= 1) {
            replayStartedMs = null
            trail.clear()
            trail.addAll(playback.nodes)
            current = playback.nodes.last()
            return trail to current
        }
        val distance = fraction * playback.lengthM
        fun indexAt(metres: Double): Int {
            val match = playback.cumulativeM.binarySearch(metres)
            return (if (match >= 0) match else -match - 1).coerceIn(playback.nodes.indices)
        }
        val end = indexAt(distance).coerceAtLeast(1)
        val previous = playback.nodes[end - 1]
        val next = playback.nodes[end]
        val span = playback.cumulativeM[end] - playback.cumulativeM[end - 1]
        val portion = ((distance - playback.cumulativeM[end - 1]) / span).coerceIn(0.0, 1.0)
        val upA = previous.upM
        val upB = next.upM
        val dot = RouteNode(previous.eastM + portion * (next.eastM - previous.eastM),
            previous.northM + portion * (next.northM - previous.northM),
            if (upA != null && upB != null) upA + portion * (upB - upA) else null)
        val approach = playback.nodes[indexAt((distance - 2.0).coerceAtLeast(0.0))]
        val ahead = playback.nodes[indexAt((distance + 2.0).coerceAtMost(playback.lengthM))]
        NavigationProjection.walkingHeading(approach, ahead)?.let {
            replayHeading = NavigationProjection.smoothHeading(replayHeading, it)
        }
        postInvalidateOnAnimation()
        return (playback.nodes.subList(0, end) + dot) to dot
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val ref = route ?: return
        val (shownTrail, position) = drawReplayPosition()
        val shownPosition = position?.let { NavigationProjection.visiblePosition(it, ref.hasHeight) }
        val goal = ref.nodes.last()
        val all = ref.nodes + (replay?.nodes ?: trail.filterNotNull()) + listOfNotNull(shownPosition)
        val heading = if (replayStartedMs != null) replayHeading else liveHeading
        val focus = shownPosition ?: lastPlottedPosition
        val viewport = if (heading != null && focus != null) {
            NavigationViewport.follow(focus, width.toDouble(), height.toDouble(), density.toDouble(), ref.hasHeight, heading)
        } else {
            NavigationViewport.fit(all, width.toDouble(), height.toDouble(), density.toDouble(), ref.hasHeight, axes)
        }
        canvas.drawColor(Color.rgb(245, 249, 252))

        canvas.save()
        canvas.clipRect(10 * density, 53 * density, width - 10 * density, height - 34 * density)
        if (ref.hasHeight) {
            drawBasePlane(canvas, viewport, all)
            drawHeightGuide(canvas, viewport, goal, targetColor)
            shownPosition?.let { drawHeightGuide(canvas, viewport, it, walkedColor) }
        }
        drawTrail(canvas, viewport, ref.nodes, savedColor, 4f)
        drawTrail(canvas, viewport, shownTrail, walkedColor, 2.7f)
        val riseNode = shownPosition ?: goal.takeUnless { hasPositionInput }
        val rise = if (ref.hasHeight && riseNode != null) {
            NavigationProjection.recentRise(if (shownPosition != null) shownTrail else ref.nodes, riseNode)
        } else null
        val riseColor = if (shownPosition != null) walkedColor else savedColor
        if (rise != null && riseNode != null) drawRise(canvas, viewport, riseNode, rise, riseColor)
        mark(canvas, viewport, ref.nodes.first(), savedColor, startLabel, 5f)
        mark(canvas, viewport, goal, targetColor, endLabel, 6f)
        shownPosition?.let {
            if (heading != null) markHeading(canvas, viewport, it) else mark(canvas, viewport, it, walkedColor, null, 5f)
        }
        canvas.restore()

        val title = if (ref.hasHeight) "3D 路线" else "平面路线"
        val details = if (ref.hasHeight) {
            val currentHeight = when {
                shownPosition?.upM != null -> "你 ${heightLabel(shownPosition.upM)}    "
                hasPositionInput -> "你的高度待确认    "
                else -> ""
            }
            "相对$startLabel    $currentHeight$endLabel ${heightLabel(goal.upM!!)}"
        } else "记录无高度数据"
        val riseLabel = rise?.let {
            val where = if (shownPosition != null) "最近一段" else "到$endLabel 前"
            val direction = if (it.changeM > 0) "上升" else "下降"
            "$where $direction ${String.format(Locale.getDefault(), "%.1f m", abs(it.changeM))}"
        }
        drawText(canvas, title, 12 * density, 24 * density, 17f, ink)
        if (riseLabel != null) {
            paint.textSize = 13 * density
            val left = max(110 * density, width - 12 * density - paint.measureText(riseLabel))
            drawText(canvas, riseLabel, left, 24 * density, 13f, riseColor, width - 12 * density - left)
        }
        drawText(canvas, details, 12 * density, 44 * density, 13f, ink, width - 24 * density)
        drawLegend(canvas, "保存路线", savedColor, 12 * density)
        drawLegend(canvas, "你的轨迹", walkedColor, width / 3f + 7 * density)
        drawLegend(canvas, endLabel, targetColor, width * 2 / 3f + 2 * density)
        val description = "$title。$details。${riseLabel?.let { "$it。" }.orEmpty()}蓝线是保存路线，橙线是你的轨迹，绿点是$endLabel。"
        if (contentDescription != description) contentDescription = description
    }

    private fun drawBasePlane(canvas: Canvas, viewport: NavigationViewport, points: List<RouteNode>) {
        val minEast = points.minOf { it.eastM }
        val maxEast = points.maxOf { it.eastM }
        val minNorth = points.minOf { it.northM }
        val maxNorth = points.maxOf { it.northM }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = density
        paint.color = guideColor
        for (i in 0..6) {
            val east = minEast + (maxEast - minEast) * i / 6
            val north = minNorth + (maxNorth - minNorth) * i / 6
            if (i == 0 || maxEast > minEast) line(canvas, viewport,
                RouteNode(east, minNorth, 0.0), RouteNode(east, maxNorth, 0.0))
            if (i == 0 || maxNorth > minNorth) line(canvas, viewport,
                RouteNode(minEast, north, 0.0), RouteNode(maxEast, north, 0.0))
        }
    }

    private fun drawHeightGuide(canvas: Canvas, viewport: NavigationViewport, point: RouteNode, color: Int) {
        if (abs(point.upM ?: 0.0) < 0.05) return
        paint.style = Paint.Style.STROKE
        paint.color = color
        paint.alpha = 145
        paint.strokeWidth = density
        paint.pathEffect = dashed
        line(canvas, viewport, point, point.copy(upM = 0.0))
        paint.pathEffect = null
        paint.alpha = 255
    }

    private fun drawRise(canvas: Canvas, viewport: NavigationViewport, point: RouteNode,
                         rise: NavigationRise, color: Int) {
        val pointX = viewport.x(point).toFloat()
        val shift = if (pointX > width / 2f) -12 * density else 12 * density
        val arrowX = pointX + shift
        val baseY = viewport.y(point.copy(upM = rise.fromUpM)).toFloat()
        val tipY = viewport.y(point).toFloat()
        val head = min(3 * density, abs(tipY - baseY) / 2)
        val tailOfHead = if (tipY < baseY) tipY + head else tipY - head
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.7f * density
        paint.color = color
        canvas.drawLine(arrowX, baseY, arrowX, tipY, paint)
        canvas.drawLine(arrowX, tipY, arrowX - head, tailOfHead, paint)
        canvas.drawLine(arrowX, tipY, arrowX + head, tailOfHead, paint)
    }

    private fun line(canvas: Canvas, viewport: NavigationViewport, a: RouteNode, b: RouteNode) {
        canvas.drawLine(viewport.x(a).toFloat(), viewport.y(a).toFloat(),
            viewport.x(b).toFloat(), viewport.y(b).toFloat(), paint)
    }

    private fun drawTrail(canvas: Canvas, viewport: NavigationViewport, points: List<RouteNode?>,
                          color: Int, weight: Float) {
        val path = Path()
        var drawing = false
        for (point in points) {
            if (point == null) {
                drawing = false
                continue
            }
            val x = viewport.x(point).toFloat()
            val y = viewport.y(point).toFloat()
            if (drawing) path.lineTo(x, y) else path.moveTo(x, y)
            drawing = true
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = weight * density
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.color = color
        canvas.drawPath(path, paint)
    }

    private fun mark(canvas: Canvas, viewport: NavigationViewport, point: RouteNode,
                     color: Int, label: String?, radius: Float) {
        val x = viewport.x(point).toFloat()
        val y = viewport.y(point).toFloat()
        if (x !in 10 * density..width - 10 * density || y !in 53 * density..height - 34 * density) return
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawCircle(x, y, (radius + 1.5f) * density, paint)
        paint.color = color
        canvas.drawCircle(x, y, radius * density, paint)
        if (label != null) {
            paint.textSize = 12 * density
            val textWidth = paint.measureText(label)
            val left = (x + 9 * density).coerceIn(8 * density,
                max(8 * density, width - textWidth - 8 * density))
            paint.color = Color.rgb(245, 249, 252)
            canvas.drawRoundRect(left - 3 * density, y - 20 * density,
                left + textWidth + 3 * density, y - 5 * density, 3 * density, 3 * density, paint)
            drawText(canvas, label, left, y - 8 * density, 12f, ink)
        }
    }

    private fun markHeading(canvas: Canvas, viewport: NavigationViewport, point: RouteNode) {
        val x = viewport.x(point).toFloat()
        val y = viewport.y(point).toFloat()
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawCircle(x, y, 9 * density, paint)
        paint.color = walkedColor
        val arrow = Path().apply {
            moveTo(x, y - 7 * density)
            lineTo(x + 6 * density, y + 5 * density)
            lineTo(x, y + 2 * density)
            lineTo(x - 6 * density, y + 5 * density)
            close()
        }
        canvas.drawPath(arrow, paint)
    }

    private fun heightLabel(up: Double): String = String.format(Locale.getDefault(),
        if (abs(up) < 0.05) "%.1f m" else "%+.1f m", if (abs(up) < 0.05) 0.0 else up)

    private fun drawLegend(canvas: Canvas, label: String, color: Int, left: Float) {
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawCircle(left + 4 * density, height - 18 * density, 4 * density, paint)
        drawText(canvas, label, left + 12 * density, height - 14 * density, 12f, ink)
    }

    private fun drawText(canvas: Canvas, text: String, left: Float, baseline: Float, sp: Float,
                         color: Int, available: Float = Float.POSITIVE_INFINITY) {
        paint.style = Paint.Style.FILL
        paint.color = color
        paint.textSize = sp * density
        val measured = paint.measureText(text)
        if (measured > available && available > 0f) paint.textSize *= min(1f, available / measured)
        canvas.drawText(text, left, baseline, paint)
    }
}
