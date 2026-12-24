package dev.listjonas.glut.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

@Serializable
enum class ToolType {
    @SerialName("spot") SPOT,
    @SerialName("line") LINE,
    @SerialName("rect") RECT,
    @SerialName("ellipse") ELLIPSE,
    @SerialName("polygon") POLYGON,
}

/** Points are normalised sensor coordinates (0–1, unrotated); rect and ellipse use two opposite corners. */
@Serializable
data class Tool(
    val id: String,
    val type: ToolType,
    val points: List<List<Float>>,
    val emissivity: Float? = null,
    val name: String = "",
) {
    fun x(i: Int) = points[i][0]
    fun y(i: Int) = points[i][1]

    fun moved(dx: Float, dy: Float): Tool {
        val ax = dx.coerceIn(-points.minOf { it[0] }, 1f - points.maxOf { it[0] })
        val ay = dy.coerceIn(-points.minOf { it[1] }, 1f - points.maxOf { it[1] })
        return copy(points = points.map { listOf((it[0] + ax).coerceIn(0f, 1f), (it[1] + ay).coerceIn(0f, 1f)) })
    }

    fun withPoint(i: Int, x: Float, y: Float) =
        copy(points = points.mapIndexed { k, p -> if (k == i) listOf(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f)) else p })

    val valid: Boolean
        get() = points.size in (when (type) { ToolType.SPOT -> 1; ToolType.POLYGON -> 3; else -> 2 })..MAX_POINTS &&
            points.all { it.size >= 2 && it[0] in INSIDE && it[1] in INSIDE } // false for NaN

    companion object {
        const val MAX_TOOLS = 50
        const val MAX_POINTS = 64
        private val INSIDE = -0.001f..1.001f // rounding
    }
}

data class ToolReading(
    val tool: Tool, val min: Float, val max: Float, val avg: Float, val minIndex: Int, val maxIndex: Int,
    /** "<", ">" or "": sensor outside the range of its gain. */
    val minPrefix: String = "", val maxPrefix: String = "",
) {
    /** The value used for labels, deltas and alarms: a spot has one value, areas report their average. */
    val value get() = avg
}

/** Reads temperatures below a tool. Works on measured temperatures only, never on display pixels. */
class ToolEvaluator {
    private val xs = FloatArray(Tool.MAX_POINTS)
    /** Results of [extremes] in raw counts, NaN when there is no defined pixel. */
    var minCounts = Float.NaN
        private set
    var maxCounts = Float.NaN
        private set

    /** Lowest and highest count below a tool among those of at least `floor`. Counts and temperatures have the same order. */
    fun extremes(tool: Tool, counts: FloatArray, floor: Float) {
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        forEachPixel(tool) { i -> val c = counts[i]; if (c >= floor) { if (c < lo) lo = c; if (c > hi) hi = c } }
        minCounts = if (hi < lo) Float.NaN else lo
        maxCounts = if (hi < lo) Float.NaN else hi
    }

    /**
     * @param temps °C per pixel; @param counts corrected raw counts, used with the tool's own emissivity.
     * @param highGain gain of the picture, for the prefixes; null = none.
     */
    fun evaluate(tool: Tool, temps: FloatArray, counts: FloatArray, params: RadiometricParams, highGain: Boolean? = null): ToolReading {
        val own = tool.emissivity?.let { params.copy(emissivity = it) }
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        var loI = -1
        var hiI = -1
        var sum = 0.0
        var n = 0
        forEachPixel(tool) { i ->
            val t = if (own == null) temps[i] else own.toCelsius(counts[i] / 64.0).toFloat()
            if (!t.isNaN()) {
                if (t < lo) { lo = t; loI = i }
                if (t > hi) { hi = t; hiI = i }
                sum += t; n++
            }
        }
        if (n == 0) return ToolReading(tool, Float.NaN, Float.NaN, Float.NaN, -1, -1)
        return ToolReading(tool, lo, hi, (sum / n).toFloat(), loI, hiI, prefix(counts[loI], highGain), prefix(counts[hiI], highGain))
    }

    fun profile(tool: Tool, temps: FloatArray, counts: FloatArray, params: RadiometricParams, out: FloatArray) {
        if (tool.type != ToolType.LINE || !tool.valid) { out.fill(Float.NaN); return }
        val own = tool.emissivity?.let { params.copy(emissivity = it) }
        for (k in out.indices) {
            val f = k / (out.size - 1f)
            val i = index(tool.x(0) + (tool.x(1) - tool.x(0)) * f, tool.y(0) + (tool.y(1) - tool.y(0)) * f)
            out[k] = if (own == null) temps[i] else own.toCelsius(counts[i] / 64.0).toFloat()
        }
    }

    private fun prefix(counts: Float, highGain: Boolean?) =
        if (highGain == null) "" else GainController.prefix(counts / COUNTS_PER_K - KELVIN.toFloat(), highGain)

    private inline fun forEachPixel(t: Tool, f: (Int) -> Unit) {
        if (!t.valid) return
        when (t.type) {
            ToolType.SPOT -> {
                val i = index(t.x(0), t.y(0))
                val x = i % W
                val y = i / W
                for (yy in max(0, y - 1)..min(H - 1, y + 1)) for (xx in max(0, x - 1)..min(W - 1, x + 1)) f(yy * W + xx)
            }
            ToolType.LINE -> {
                // one step per pixel in the longer direction, and no pixel twice: that would distort the average
                val n = max(1, max(abs(t.x(1) - t.x(0)) * W, abs(t.y(1) - t.y(0)) * H).roundToInt())
                var last = -1
                for (k in 0..n) {
                    val s = k / n.toFloat()
                    val i = index(t.x(0) + (t.x(1) - t.x(0)) * s, t.y(0) + (t.y(1) - t.y(0)) * s)
                    if (i != last) f(i)
                    last = i
                }
            }
            ToolType.RECT -> {
                val a = index(min(t.x(0), t.x(1)), min(t.y(0), t.y(1)))
                val b = index(max(t.x(0), t.x(1)), max(t.y(0), t.y(1)))
                for (y in a / W..b / W) for (x in a % W..b % W) f(y * W + x)
            }
            ToolType.ELLIPSE -> {
                val cx = (t.x(0) + t.x(1)) / 2 * W
                val cy = (t.y(0) + t.y(1)) / 2 * H
                val rx = max(0.6f, abs(t.x(1) - t.x(0)) / 2 * W)
                val ry = max(0.6f, abs(t.y(1) - t.y(0)) / 2 * H)
                for (y in max(0, floor(cy - ry).toInt())..min(H - 1, ceil(cy + ry).toInt())) {
                    val v = (y + 0.5f - cy) / ry
                    val r = 1f - v * v
                    if (r < 0f) continue
                    val half = rx * sqrt(r)
                    for (x in max(0, ceil(cx - half - 0.5f).toInt())..min(W - 1, floor(cx + half - 0.5f).toInt())) f(y * W + x)
                }
            }
            ToolType.POLYGON -> {
                val p = t.points
                for (y in 0 until H) {
                    val yc = (y + 0.5f) / H
                    var c = 0
                    var j = p.size - 1
                    for (i in p.indices) {
                        val y0 = p[j][1]
                        val y1 = p[i][1]
                        if ((y0 > yc) != (y1 > yc) && c < xs.size) xs[c++] = p[j][0] + (yc - y0) / (y1 - y0) * (p[i][0] - p[j][0])
                        j = i
                    }
                    if (c == 0) continue
                    xs.sort(0, c)
                    var k = 0
                    while (k + 1 < c) {
                        for (x in max(0, ceil(xs[k] * W - 0.5f).toInt())..min(W - 1, floor(xs[k + 1] * W - 0.5f).toInt())) f(y * W + x)
                        k += 2
                    }
                }
            }
        }
    }

    companion object {
        fun index(x: Float, y: Float): Int =
            (y * H).toInt().coerceIn(0, H - 1) * W + (x * W).toInt().coerceIn(0, W - 1)
    }
}

/** Keeps a hot or cold marker in place unless another place is clearly more extreme. */
class ExtremeTracker(private val hot: Boolean) {
    var index = -1
        private set

    fun reset() { index = -1 }

    fun update(t: FloatArray, best: Int) {
        if (best < 0) { index = -1; return }
        val cur = index
        if (cur < 0 || t[cur].isNaN()) { index = best; return }
        // follow the local extreme around the old position first
        var local = cur
        val cx = cur % W
        val cy = cur / W
        for (y in max(0, cy - 3)..min(H - 1, cy + 3)) for (x in max(0, cx - 3)..min(W - 1, cx + 3)) {
            val i = y * W + x
            if (if (hot) t[i] > t[local] + 0.05f else t[i] < t[local] - 0.05f) local = i
        }
        index = if (abs(t[best] - t[local]) > HYSTERESIS) best else local
    }

    companion object { const val HYSTERESIS = 0.3f }
}
