package dev.listjonas.glut.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp

class ToneTest {
    @Test fun rangeFollowsSmoothly() {
        val r = RangeTracker()
        r.update(20f, 30f, 40f, 2f)
        assertEquals(20f, r.lo, 0f); assertEquals(30f, r.hi, 0f)
        r.update(20f, 40f, 300f, 2f)
        assertEquals(30f + 10f * (1 - exp(-1f)), r.hi, 1e-3f)
        r.update(Float.NaN, 50f, 300f, 2f)
        assertEquals(20f, r.lo, 0f)
        repeat(100) { r.update(25f, 25.1f, 300f, 2f) }
        assertEquals(24.05f, r.lo, 1e-3f); assertEquals(26.05f, r.hi, 1e-3f)
        r.reset()
        r.update(0f, 100f, 1f, 2f)
        assertEquals(100f, r.hi, 0f)
    }

    /** gl/Shader.kt `band`, with the check for undefined pixels. */
    private fun band(mode: Int, v: Float, lo: Float, hi: Float) = v >= -45000f && when (mode) {
        1 -> v >= hi; 2 -> v <= lo; 3 -> v in lo..hi; 4 -> v < lo || v > hi; else -> false
    }

    @Test fun thresholdsWorkFarOutsideTheRange() {
        val t = FloatArray(N) { -40f + it * 600f / N }
        for (k in 0 until N step 997) t[k] = Float.NaN
        val out = FloatArray(2 * N)
        for ((lo, hi) in listOf(20f to 22f, 20f to 20.1f, 500f to 502f)) for (mode in ToneMode.entries) {
            ToneMapper().map(t, lo, hi, mode, 0.5f, out)
            val a = 100f; val b = 300f
            for (i in 0 until N) {
                val v = out[2 * i + 1]
                assertTrue("half float", abs(v) <= 65504f)
                assertTrue(out[2 * i].isFinite() && abs(out[2 * i]) < 50f)
                if (!t[i].isNaN() && (abs(t[i] - a) < 0.02f || abs(t[i] - b) < 0.02f)) continue // rounding
                val expected = listOf(false, t[i] >= b, t[i] <= a, t[i] in a..b, t[i] < a || t[i] > b)
                for (m in 0..4) assertEquals("$mode $lo ${t[i]} band $m", expected[m], band(m, v, (a - lo) / (hi - lo), (b - lo) / (hi - lo)))
            }
        }
    }

    @Test fun modes() {
        val t = FloatArray(N) { 20f + 10f * (it % W) / (W - 1) }
        val out = FloatArray(2 * N)
        ToneMapper().map(t, 20f, 30f, ToneMode.LINEAR, 0f, out)
        for (i in 0 until N) { assertEquals((i % W) / 255f, out[2 * i], 1e-5f); assertEquals(out[2 * i + 1], out[2 * i], 0f) }
        for (m in ToneMode.entries) {
            ToneMapper().map(t, 20f, 30f, m, 0f, out)
            for (x in 1 until W) assertTrue("$m rises", out[2 * x] >= out[2 * x - 2] - 1e-4f)
        }
        // equalisation spreads a crowded range
        val crowded = FloatArray(N) { if (it < N / 2) 20f + it * 1f / N else 29f }
        ToneMapper().map(crowded, 20f, 30f, ToneMode.HISTOGRAM, 0f, out)
        assertTrue(out[2 * (N / 2 - 1)] > 0.1f)
    }

    @Test fun boxBlurMatchesBruteForce() {
        val a = FloatArray(N) { ((it * 7919L) % 101).toFloat() }
        val o = FloatArray(N)
        ToneMapper.boxBlur(a, FloatArray(N), o, 2)
        for ((x, y) in listOf(0 to 0, 255 to 191, 100 to 80, 1 to 190)) {
            var s = 0f
            for (dy in -2..2) for (dx in -2..2) s += a[(y + dy).coerceIn(0, H - 1) * W + (x + dx).coerceIn(0, W - 1)]
            assertEquals(s / 25, o[y * W + x], 0.05f)
        }
    }
}
