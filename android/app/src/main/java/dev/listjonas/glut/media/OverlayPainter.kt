package dev.listjonas.glut.media

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import dev.listjonas.glut.core.Affine
import dev.listjonas.glut.core.H
import dev.listjonas.glut.core.Palette
import dev.listjonas.glut.core.Tool
import dev.listjonas.glut.core.ToolReading
import dev.listjonas.glut.core.ToolType
import dev.listjonas.glut.core.W
import dev.listjonas.glut.data.TempUnit
import dev.listjonas.glut.data.ViewMode
import dev.listjonas.glut.engine.Live
import dev.listjonas.glut.gl.Scene
import dev.listjonas.glut.ui.Format

/** What is drawn over the picture, on screen as well as in photos, videos and reports. */
data class OverlayOptions(
    val unit: TempUnit, val centre: Boolean, val hot: Boolean, val cold: Boolean, val tools: List<Tool>, val selected: String? = null,
)

/** Part of the picture rectangle that shows the thermal picture, null when the scene hides it. */
fun thermalRect(s: Scene, r: RectF): RectF? = when {
    s.mode == ViewMode.SIDE && s.stacked -> if (s.swapped) RectF(r.left, r.centerY(), r.right, r.bottom) else RectF(r.left, r.top, r.right, r.centerY())
    s.mode == ViewMode.SIDE -> if (s.swapped) RectF(r.centerX(), r.top, r.right, r.bottom) else RectF(r.left, r.top, r.centerX(), r.bottom)
    s.mode == ViewMode.PIP && s.pip.thermalInset -> RectF(
        r.left + r.width() * s.pip.x, r.top + r.height() * s.pip.y,
        r.left + r.width() * (s.pip.x + s.pip.size), r.top + r.height() * (s.pip.y + s.pip.size),
    )
    else -> r
}

/** `u` is the size of one dp in pixels of the target. One instance per thread. */
class OverlayPainter(private val u: Float) {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12.5f * u; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); fontFeatureSettings = "tnum" }
    private val box = RectF()
    private val path = Path()
    private val used = ArrayList<RectF>()

    /** `taken`: areas labels keep away from, because something else is drawn there. */
    fun draw(c: Canvas, r: RectF, sensorToDisplay: Affine, live: Live, o: OverlayOptions, taken: List<RectF> = emptyList()) {
        used.clear()
        used += taken
        c.save()
        c.clipRect(r)
        fun x(i: Float, j: Float) = r.left + r.width() * sensorToDisplay.x(i, j)
        fun y(i: Float, j: Float) = r.top + r.height() * sensorToDisplay.y(i, j)
        fun px(i: Int) = x((i % W + 0.5f) / W, (i / W + 0.5f) / H)
        fun py(i: Int) = y((i % W + 0.5f) / W, (i / W + 0.5f) / H)
        fun visible(a: Float, b: Float) = a >= r.left - 1 && a <= r.right + 1 && b >= r.top - 1 && b <= r.bottom + 1

        for (t in live.tools) drawTool(c, r, t, o, ::x, ::y, ::px, ::py)
        if (o.cold && live.coldIndex >= 0) {
            val a = px(live.coldIndex); val b = py(live.coldIndex)
            if (visible(a, b)) { marker(c, a, b, COLD, false); label(c, r, a, b, Format.temp(live.cold, o.unit, live.prefix.cold), COLD) }
        }
        if (o.hot && live.hotIndex >= 0) {
            val a = px(live.hotIndex); val b = py(live.hotIndex)
            if (visible(a, b)) { marker(c, a, b, HOT, true); label(c, r, a, b, Format.temp(live.hot, o.unit, live.prefix.hot), HOT) }
        }
        if (o.centre) {
            val a = x(0.5f, 0.5f); val b = y(0.5f, 0.5f)
            if (visible(a, b)) { crosshair(c, a, b, WHITE, 11f); label(c, r, a, b, Format.temp(live.centre, o.unit, live.prefix.centre), WHITE) }
        }
        c.restore()
    }

    private fun drawTool(
        c: Canvas, r: RectF, t: ToolReading, o: OverlayOptions,
        x: (Float, Float) -> Float, y: (Float, Float) -> Float, px: (Int) -> Float, py: (Int) -> Float,
    ) {
        val tool = t.tool
        val on = tool.id == o.selected
        val color = if (on) ACCENT else WHITE
        fun X(i: Int) = x(tool.x(i), tool.y(i))
        fun Y(i: Int) = y(tool.x(i), tool.y(i))
        val name = Format.label(tool, o.tools)
        if (tool.type == ToolType.SPOT) {
            crosshair(c, X(0), Y(0), color, 8f)
            label(c, r, X(0), Y(0), "$name  ${Format.temp(t.avg, o.unit, t.maxPrefix.ifEmpty { t.minPrefix })}", color)
            return
        }
        path.reset()
        when (tool.type) {
            ToolType.LINE -> { path.moveTo(X(0), Y(0)); path.lineTo(X(1), Y(1)) }
            ToolType.POLYGON -> { path.moveTo(X(0), Y(0)); for (i in 1 until tool.points.size) path.lineTo(X(i), Y(i)); path.close() }
            else -> {
                box.set(minOf(X(0), X(1)), minOf(Y(0), Y(1)), maxOf(X(0), X(1)), maxOf(Y(0), Y(1)))
                if (tool.type == ToolType.RECT) path.addRoundRect(box, 2 * u, 2 * u, Path.Direction.CW) else path.addOval(box, Path.Direction.CW)
            }
        }
        outline(c, path, color)
        if (t.maxIndex >= 0) dot(c, px(t.maxIndex), py(t.maxIndex), HOT)
        if (t.minIndex >= 0) dot(c, px(t.minIndex), py(t.minIndex), COLD)
        if (on) for (i in tool.points.indices) handle(c, X(i), Y(i))
        path.computeBounds(box, true)
        val s = "$name  ⌀ ${Format.value(t.avg, o.unit)}  ↑ ${Format.value(t.max, o.unit, t.maxPrefix)}  ↓ ${Format.value(t.min, o.unit, t.minPrefix)}"
        label(c, r, box.centerX(), box.top - 2 * u, s, color, centred = true)
    }

    private fun outline(c: Canvas, p: Path, color: Int) {
        stroke.color = SHADOW; stroke.strokeWidth = 4f * u; c.drawPath(p, stroke)
        stroke.color = color; stroke.strokeWidth = 1.75f * u; c.drawPath(p, stroke)
    }

    private fun crosshair(c: Canvas, x: Float, y: Float, color: Int, size: Float) {
        val a = 3.5f * u
        val b = size * u
        path.reset()
        path.moveTo(x - b, y); path.lineTo(x - a, y); path.moveTo(x + a, y); path.lineTo(x + b, y)
        path.moveTo(x, y - b); path.lineTo(x, y - a); path.moveTo(x, y + a); path.lineTo(x, y + b)
        outline(c, path, color)
    }

    private fun marker(c: Canvas, x: Float, y: Float, color: Int, up: Boolean) {
        val s = if (up) -1f else 1f
        path.reset()
        path.moveTo(x, y + s * 2 * u); path.lineTo(x - 5.5f * u, y + s * 11 * u); path.lineTo(x + 5.5f * u, y + s * 11 * u); path.close()
        stroke.color = SHADOW; stroke.strokeWidth = 2.5f * u; c.drawPath(path, stroke)
        fill.color = color; c.drawPath(path, fill)
        fill.color = WHITE; c.drawCircle(x, y, 1.6f * u, fill)
    }

    private fun dot(c: Canvas, x: Float, y: Float, color: Int) {
        fill.color = SHADOW; c.drawCircle(x, y, 4f * u, fill)
        fill.color = color; c.drawCircle(x, y, 2.8f * u, fill)
    }

    private fun handle(c: Canvas, x: Float, y: Float) {
        fill.color = SHADOW; c.drawCircle(x, y, 8f * u, fill)
        fill.color = ACCENT; c.drawCircle(x, y, 6.5f * u, fill)
        fill.color = WHITE; c.drawCircle(x, y, 2.5f * u, fill)
    }

    /** Pill next to a point; tries four places and takes the first that is free. */
    private fun label(c: Canvas, r: RectF, x: Float, y: Float, s: String, color: Int, centred: Boolean = false) {
        val w = text.measureText(s) + 12 * u
        val h = 20 * u
        val g = 13 * u
        val tries = if (centred) arrayOf(x - w / 2 to y - h - 3 * u, x - w / 2 to y + 8 * u, x + g to y - h / 2)
        else arrayOf(x + g to y - h - 2 * u, x + g to y + 2 * u, x - g - w to y - h - 2 * u, x - g - w to y + 2 * u, x - w / 2 to y + 16 * u, x - w / 2 to y - 16 * u - h)
        var best: RectF? = null
        for ((a, b) in tries) {
            val q = RectF(a, b, a + w, b + h)
            val inside = q.left >= r.left + 2 * u && q.right <= r.right - 2 * u && q.top >= r.top + 2 * u && q.bottom <= r.bottom - 2 * u
            if (inside && used.none { RectF.intersects(it, q) }) { best = q; break }
        }
        if (best == null) {
            val (a, b) = tries[0]
            val l = a.coerceIn(r.left + 2 * u, maxOf(r.left + 2 * u, r.right - 2 * u - w))
            val t = b.coerceIn(r.top + 2 * u, maxOf(r.top + 2 * u, r.bottom - 2 * u - h))
            best = RectF(l, t, l + w, t + h)
        }
        used += best
        fill.color = PILL
        c.drawRoundRect(best, 6 * u, 6 * u, fill)
        text.color = color
        c.drawText(s, best.left + 6 * u, best.centerY() - (text.ascent() + text.descent()) / 2, text)
    }

    /** What [colourBar] covers. */
    fun barArea(r: RectF, live: Live, unit: TempUnit): RectF {
        val w = maxOf(text.measureText(Format.temp(live.hi, unit, live.prefix.hi)), text.measureText(Format.temp(live.lo, unit, live.prefix.lo))) + 10 * u
        return RectF(r.right - 12 * u - w, r.top + r.height() * 0.16f - 23 * u, r.right, r.bottom - r.height() * 0.16f + 23 * u)
    }

    fun watermarkArea(r: RectF, s: String): RectF? =
        if (s.isBlank()) null else RectF(r.left + 8 * u, r.bottom - 30 * u, r.left + 22 * u + text.measureText(s), r.bottom - 8 * u)

    /** Colour bar with limits, for photos and videos. */
    fun colourBar(c: Canvas, r: RectF, p: Palette, inverted: Boolean, live: Live, unit: TempUnit) {
        val w = 10 * u
        val top = r.top + r.height() * 0.16f
        val bottom = r.bottom - r.height() * 0.16f
        val right = r.right - 12 * u
        val n = 64
        for (i in 0 until n) {
            val k = (255 - i * 255 / (n - 1)).let { if (inverted) 255 - it else it }
            fill.color = p.table[k]
            c.drawRect(right - w, top + (bottom - top) * i / n, right, top + (bottom - top) * (i + 1) / n + 0.5f, fill)
        }
        stroke.color = WHITE; stroke.strokeWidth = 1 * u
        c.drawRect(right - w, top, right, bottom, stroke)
        fun cap(s: String, y: Float) {
            val tw = text.measureText(s) + 10 * u
            box.set(right - tw, y, right, y + 19 * u)
            fill.color = PILL; c.drawRoundRect(box, 5 * u, 5 * u, fill)
            text.color = WHITE; c.drawText(s, box.left + 5 * u, box.centerY() - (text.ascent() + text.descent()) / 2, text)
        }
        cap(Format.temp(live.hi, unit, live.prefix.hi), top - 23 * u)
        cap(Format.temp(live.lo, unit, live.prefix.lo), bottom + 4 * u)
    }

    fun watermark(c: Canvas, r: RectF, s: String) {
        box.set(watermarkArea(r, s) ?: return)
        fill.color = PILL; c.drawRoundRect(box, 6 * u, 6 * u, fill)
        text.color = WHITE
        c.drawText(s, box.left + 7 * u, box.centerY() - (text.ascent() + text.descent()) / 2, text)
    }

    companion object {
        const val WHITE = -1
        const val HOT = 0xFFFF5A4D.toInt()
        const val COLD = 0xFF5CB8FF.toInt()
        const val ACCENT = 0xFFFF8A50.toInt()
        const val SHADOW = 0x99000000.toInt()
        const val PILL = 0xA6101012.toInt()
    }
}
