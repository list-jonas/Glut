package dev.listjonas.glut.ui.live

import android.graphics.RectF
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.unit.dp
import dev.listjonas.glut.Graph
import dev.listjonas.glut.core.Affine
import dev.listjonas.glut.core.Tool
import dev.listjonas.glut.core.ToolType
import dev.listjonas.glut.data.ViewMode
import dev.listjonas.glut.media.thermalRect
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Sensor coordinates (0–1) ↔ pixels of the picture. */
private class Mapping(val r: RectF, val toDisplay: Affine) {
    private val toSensor = toDisplay.inverse()
    private fun u(p: Offset) = (p.x - r.left) / r.width()
    private fun v(p: Offset) = (p.y - r.top) / r.height()
    fun sx(p: Offset) = toSensor.x(u(p), v(p))
    fun sy(p: Offset) = toSensor.y(u(p), v(p))
    fun px(x: Float, y: Float) = Offset(r.left + r.width() * toDisplay.x(x, y), r.top + r.height() * toDisplay.y(x, y))
    fun points(t: Tool) = t.points.indices.map { px(t.x(it), t.y(it)) }
}

/**
 * One finger drags the selected tool, the inset or the dividing line, otherwise the zoomed picture. Two fingers
 * zoom. A tap selects a tool or sets a corner of the polygon being placed; a double tap ends the zoom.
 */
internal suspend fun PointerInputScope.pictureGestures(graph: Graph, ui: LiveUi, onSelect: () -> Unit) {
    val reach = 28.dp.toPx()
    var tapTime = 0L
    var tapAt = Offset.Zero
    awaitEachGesture {
        val down = awaitFirstDown()
        val start = down.position
        val scene = graph.view.scene()
        val full = RectF(0f, 0f, size.width.toFloat(), size.height.toFloat())
        val map = Mapping(thermalRect(scene, full) ?: full, scene.transform.sensorToDisplay)
        // side by side both halves show the same section
        val view = if (scene.mode == ViewMode.SIDE) map.r else full
        val drag = if (ui.draft == null) target(graph, ui, scene.mode, start, map, reach, size.width.toFloat(), size.height.toFloat()) else null

        fun transform(factor: Float, c: Offset, pan: Offset) {
            if (view.width() <= 0f || view.height() <= 0f) return
            graph.view.transform(factor, (c.x / view.width()).let { if (it > 1f) it - 1f else it }, (c.y / view.height()).let { if (it > 1f) it - 1f else it }, pan.x / view.width(), pan.y / view.height())
            graph.gl.requestRender()
        }

        var moved = false
        var pinched = false
        var cancelled = false
        while (true) {
            val e = awaitPointerEvent()
            cancelled = e.changes.any { it.isConsumed }
            if (cancelled) break
            val pressed = e.changes.filter { it.pressed }
            if (pressed.isEmpty()) break
            if (pressed.size >= 2) {
                pinched = true
                val c = e.calculateCentroid()
                if (c != Offset.Unspecified) transform(e.calculateZoom(), c, e.calculatePan())
                e.changes.forEach { it.consume() }
                continue
            }
            val p = pressed[0]
            if (!moved && (p.position - start).getDistance() > viewConfiguration.touchSlop) moved = true
            if (moved || pinched) {
                if (drag != null && !pinched) drag(p.position) else transform(1f, p.position, p.position - p.previousPosition)
                p.consume()
            }
        }
        if (cancelled || moved || pinched) return@awaitEachGesture

        val draft = ui.draft
        if (draft != null) {
            if (map.r.contains(start.x, start.y) && draft.size < MAX_CORNERS) {
                ui.draft = draft + listOf(listOf(map.sx(start).coerceIn(0f, 1f), map.sy(start).coerceIn(0f, 1f)))
                onSelect()
            }
            return@awaitEachGesture
        }
        val double = down.uptimeMillis - tapTime < viewConfiguration.doubleTapTimeoutMillis + 100 && (start - tapAt).getDistance() < reach * 1.5f
        tapTime = if (double) 0L else down.uptimeMillis
        tapAt = start
        if (double && graph.view.zoom.value.factor > 1f) {
            graph.view.setZoom(1f)
            graph.gl.requestRender()
            return@awaitEachGesture
        }
        if (scene.mode == ViewMode.VISIBLE) return@awaitEachGesture
        val hit = graph.settings.value.activeTools.mapNotNull { t -> distance(t, start, map).takeIf { it < reach }?.let { t to it } }
            // small things win over the areas they lie in
            .minByOrNull { (t, d) -> when (t.type) { ToolType.SPOT -> d; ToolType.LINE -> d + reach; else -> 2 * reach + area(t, map) } }?.first?.id
        if (hit != null && hit != ui.selected) onSelect()
        ui.selected = hit
    }
}

/** What a finger put down at `p` would move. */
private fun target(graph: Graph, ui: LiveUi, mode: ViewMode, p: Offset, m: Mapping, reach: Float, w: Float, h: Float): ((Offset) -> Unit)? {
    val s = graph.settings.value
    val tool = if (mode == ViewMode.VISIBLE) null else s.activeTools.firstOrNull { it.id == ui.selected }
    if (tool != null) {
        if (tool.type != ToolType.SPOT) {
            val points = m.points(tool)
            val i = points.indices.minByOrNull { (points[it] - p).getDistance() } ?: 0
            val grab = points[i] - p
            if (grab.getDistance() < reach) return { q -> graph.changeTool(tool.id) { it.withPoint(i, m.sx(q + grab), m.sy(q + grab)) } }
        }
        if (distance(tool, p, m) < reach) return { q ->
            val t = tool.moved(m.sx(q) - m.sx(p), m.sy(q) - m.sy(p))
            graph.changeTool(tool.id) { it.copy(points = t.points) }
        }
    }
    if (mode == ViewMode.SPLIT && abs(p.x - s.split * w) < reach) return { q -> graph.settings.update { it.copy(split = (q.x / w).coerceIn(0.05f, 0.95f)) } }
    if (mode == ViewMode.PIP) {
        val pip = s.pip
        val right = (pip.x + pip.size) * w
        val bottom = (pip.y + pip.size) * h
        val x = p.x / w
        val y = p.y / h
        if (abs(p.x - right) < reach && abs(p.y - bottom) < reach) return { q ->
            val size = (pip.size + max((q.x - p.x) / w, (q.y - p.y) / h)).coerceIn(0.2f, min(0.7f, 1f - max(pip.x, pip.y)).coerceAtLeast(0.2f))
            graph.settings.update { it.copy(pip = it.pip.copy(size = size)) }
        }
        if (x >= pip.x && y >= pip.y && p.x <= right && p.y <= bottom) return { q ->
            val max = 1f - pip.size
            graph.settings.update { it.copy(pip = it.pip.copy(x = (pip.x + (q.x - p.x) / w).coerceIn(0f, max), y = (pip.y + (q.y - p.y) / h).coerceIn(0f, max))) }
        }
    }
    return null
}

/** Distance in pixels; 0 inside an area. */
private fun distance(t: Tool, p: Offset, m: Mapping): Float {
    val c = m.points(t)
    return when (t.type) {
        ToolType.SPOT -> (c[0] - p).getDistance()
        ToolType.LINE -> segment(p, c[0], c[1])
        ToolType.POLYGON -> if (within(p, c)) 0f else c.indices.minOf { segment(p, c[it], c[(it + 1) % c.size]) }
        else -> {
            val dx = max(0f, max(min(c[0].x, c[1].x) - p.x, p.x - max(c[0].x, c[1].x)))
            val dy = max(0f, max(min(c[0].y, c[1].y) - p.y, p.y - max(c[0].y, c[1].y)))
            hypot(dx, dy)
        }
    }
}

private fun area(t: Tool, m: Mapping): Float {
    val c = m.points(t)
    return (c.maxOf { it.x } - c.minOf { it.x }) * (c.maxOf { it.y } - c.minOf { it.y })
}

private fun segment(p: Offset, a: Offset, b: Offset): Float {
    val d = b - a
    val l = d.getDistanceSquared()
    val f = if (l == 0f) 0f else (((p.x - a.x) * d.x + (p.y - a.y) * d.y) / l).coerceIn(0f, 1f)
    return (p - (a + d * f)).getDistance()
}

private fun within(p: Offset, c: List<Offset>): Boolean {
    var inside = false
    var j = c.size - 1
    for (i in c.indices) {
        if ((c[i].y > p.y) != (c[j].y > p.y) && p.x < (c[j].x - c[i].x) * (p.y - c[i].y) / (c[j].y - c[i].y) + c[i].x) inside = !inside
        j = i
    }
    return inside
}
