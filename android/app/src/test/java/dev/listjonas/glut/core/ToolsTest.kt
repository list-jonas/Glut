package dev.listjonas.glut.core

import dev.listjonas.glut.at
import dev.listjonas.glut.counts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.roundToInt

class ToolsTest {
    private val rnd = Random(1)
    private val counts = FloatArray(N) { counts(20 + 30 * rnd.nextDouble()) }
    private val temps = FloatArray(N) { (counts[it] / 64.0 - KELVIN).toFloat() }
    private val e = ToolEvaluator()
    private val p = RadiometricParams()
    private fun tool(t: ToolType, vararg v: Float) = Tool("a", t, v.toList().chunked(2))

    private fun check(t: Tool, inside: (Double, Double) -> Boolean) {
        val px = (0 until N).filter { inside((it % W + 0.5) / W, (it / W + 0.5) / H) }
        compare(t, px)
    }

    private fun compare(t: Tool, px: List<Int>) {
        val r = e.evaluate(t, temps, counts, p)
        if (px.isEmpty()) { assertTrue(r.avg.isNaN()); return }
        assertEquals("$t", px.minOf { temps[it] }, r.min, 0f)
        assertEquals("$t", px.maxOf { temps[it] }, r.max, 0f)
        assertEquals("$t", px.map { temps[it].toDouble() }.average().toFloat(), r.avg, 1e-3f)
        assertEquals(temps[r.minIndex], r.min, 0f); assertEquals(temps[r.maxIndex], r.max, 0f)
        e.extremes(t, counts, 0f)
        assertEquals(px.minOf { counts[it] }, e.minCounts, 0f); assertEquals(px.maxOf { counts[it] }, e.maxCounts, 0f)
    }

    private fun f() = rnd.nextFloat()

    @Test fun spot() {
        compare(tool(ToolType.SPOT, 0.5f, 0.5f), (95..97).flatMap { y -> (127..129).map { at(it, y) } })
        compare(tool(ToolType.SPOT, 0f, 0f), listOf(at(0, 0), at(1, 0), at(0, 1), at(1, 1)))
        compare(tool(ToolType.SPOT, 1f, 1f), listOf(at(254, 190), at(255, 190), at(254, 191), at(255, 191)))
    }

    @Test fun rect() = repeat(30) {
        val t = tool(ToolType.RECT, f(), f(), f(), f())
        val xs = listOf(t.x(0), t.x(1)).map { (it * W).toInt() }.sorted()
        val ys = listOf(t.y(0), t.y(1)).map { (it * H).toInt() }.sorted()
        compare(t, (0 until N).filter { it % W in xs[0]..xs[1] && it / W in ys[0]..ys[1] })
    }

    @Test fun line() {
        compare(tool(ToolType.LINE, 0f, 0.5f, 1f, 0.5f), (0 until W).map { at(it, 96) })
        repeat(20) {
            val t = tool(ToolType.LINE, f(), f(), f(), f())
            val n = maxOf(1, maxOf(kotlin.math.abs(t.x(1) - t.x(0)) * W, kotlin.math.abs(t.y(1) - t.y(0)) * H).roundToInt())
            compare(t, (0..n).map { k -> ToolEvaluator.index(t.x(0) + (t.x(1) - t.x(0)) * (k / n.toFloat()), t.y(0) + (t.y(1) - t.y(0)) * (k / n.toFloat())) }.distinct())
        }
    }

    @Test fun ellipse() = repeat(30) {
        // coordinates that never put a pixel centre exactly on the border
        val c = List(4) { (rnd.nextInt(900) + 0.123f) / 1000 }
        if (kotlin.math.abs(c[0] - c[2]) > 0.02 && kotlin.math.abs(c[1] - c[3]) > 0.02) {
            val cx = (c[0] + c[2]) / 2.0; val cy = (c[1] + c[3]) / 2.0
            val rx = kotlin.math.abs(c[0] - c[2]) / 2.0; val ry = kotlin.math.abs(c[1] - c[3]) / 2.0
            check(tool(ToolType.ELLIPSE, *c.toFloatArray())) { x, y -> (x - cx) * (x - cx) / (rx * rx) + (y - cy) * (y - cy) / (ry * ry) <= 1 }
        }
    }

    @Test fun polygon() {
        repeat(40) { k ->
            val pts = List(3 + k % 8) { listOf((rnd.nextInt(1000) + 0.37f) / 1001, (rnd.nextInt(1000) + 0.41f) / 1001) }
            check(Tool("a", ToolType.POLYGON, pts)) { x, y ->
                var c = false
                for (i in pts.indices) {
                    val a = pts[i]; val b = pts[(i + 1) % pts.size]
                    if ((a[1] > y) != (b[1] > y) && x < a[0] + (y - a[1]) / (b[1].toDouble() - a[1]) * (b[0] - a[0])) c = !c
                }
                c
            }
        }
        // zigzag with the maximum number of points
        check(Tool("a", ToolType.POLYGON, List(64) { listOf(it / 64f + 0.001f, if (it % 2 == 0) 0.1f else 0.9f) })) { x, y ->
            var c = false
            for (i in 0 until 64) {
                val ax = i / 64f + 0.001f; val ay = if (i % 2 == 0) 0.1f else 0.9f
                val j = (i + 1) % 64; val bx = j / 64f + 0.001f; val by = if (j % 2 == 0) 0.1f else 0.9f
                if ((ay > y) != (by > y) && x < ax + (y - ay) / (by.toDouble() - ay) * (bx - ax)) c = !c
            }
            c
        }
    }

    @Test fun ownEmissivityAndPrefixes() {
        val c = FloatArray(N) { counts(if (it == at(10, 10)) 130 else 60) }
        val t = FloatArray(N) { (c[it] / 64.0 - KELVIN).toFloat() }
        val all = tool(ToolType.RECT, 0f, 0f, 1f, 1f)
        val r = e.evaluate(all.copy(emissivity = 0.5f), t, c, p, true)
        assertEquals(p.copy(emissivity = 0.5f).toCelsius(60 + KELVIN), r.min.toDouble(), 0.02)
        assertTrue("corrected ${r.min} but the sensor is inside its range", r.min < 95 && r.minPrefix == "")
        assertEquals(">", r.maxPrefix)
        assertEquals("", e.evaluate(all, t, c, p, false).maxPrefix)
        // 60 °C is above -20 but corrected values may be beyond 120: no prefix from those
        assertEquals("", e.evaluate(all.copy(emissivity = 0.2f), t, c, p, true).minPrefix)
        assertEquals("", e.evaluate(all, t, c, p).maxPrefix)
    }

    @Test fun nonsenseIsInvalidAndHarmless() {
        val bad = listOf(
            tool(ToolType.LINE, 0f, 0f, 1e30f, 1f), tool(ToolType.LINE, Float.NaN, 0f, 1f, 1f), tool(ToolType.ELLIPSE, 0f, 0f, Float.POSITIVE_INFINITY, 1f),
            tool(ToolType.SPOT, -5f, 0f), tool(ToolType.LINE, 0f, 0f), tool(ToolType.SPOT), Tool("a", ToolType.SPOT, listOf(listOf(1f))),
            tool(ToolType.POLYGON, 0f, 0f, 1f, 1f), Tool("a", ToolType.POLYGON, List(65) { listOf(0.5f, 0.5f) }),
        )
        for (t in bad) {
            assertFalse("$t", t.valid)
            assertTrue(e.evaluate(t, temps, counts, p).max.isNaN())
            val o = FloatArray(160)
            e.profile(t, temps, counts, p, o)
        }
    }

    @Test fun movingStaysInside() {
        val t = tool(ToolType.RECT, 0.1f, 0.2f, 0.4f, 0.7f)
        for (d in listOf(-2f, -0.3f, 0.3f, 2f)) { val m = t.moved(d, d); assertTrue(m.valid); assertEquals(0.3f, m.x(1) - m.x(0), 1e-5f) }
        assertEquals(1f, t.withPoint(1, 3f, 0.5f).x(1), 0f)
    }

    @Test fun markerIsDamped() {
        val t = FloatArray(N) { 20f }
        t[at(50, 50)] = 40f
        val m = ExtremeTracker(true)
        m.update(t, at(50, 50))
        t[at(200, 100)] = 40.2f
        m.update(t, at(200, 100))
        assertEquals(at(50, 50), m.index)
        t[at(200, 100)] = 40.5f
        m.update(t, at(200, 100))
        assertEquals(at(200, 100), m.index)
        t[at(200, 100)] = 20f; t[at(202, 101)] = 41f
        m.update(t, at(202, 101))
        assertEquals(at(202, 101), m.index)
        m.update(t, -1)
        assertEquals(-1, m.index)
    }
}
