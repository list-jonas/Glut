package dev.listjonas.glut.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Sharpens the display picture: takes back the blur of lens and sensor (about one pixel) and lifts fine structures
 * of two sizes. Differences no larger than the noise stay as they are, so even walls stay even. The result is kept
 * inside the values around each pixel, therefore steps get steeper without bright or dark rims. Only where the
 * picture really has a peak or a groove, such as a wire, it may go further.
 */
class Sharpener {
    private val lo = FloatArray(N)
    private val hi = FloatArray(N)
    private val a = FloatArray(N)
    private val b = FloatArray(N)
    private val tmp = FloatArray(N)

    /** @param v picture in range units; replaced by the result. @param noise its standard deviation. @param strength 0–1. */
    fun apply(v: FloatArray, noise: Float, strength: Float, x: FloatArray) {
        limits(v, noise, strength)
        val s = 2.4f * min(1f, 2 * strength)
        val t = sq(2f * noise)
        blur(v, a)
        for (i in 0 until N) x[i] = clamp(v[i] + s * core(v[i] - a[i], t), i)
        blur(x, b)
        for (i in 0 until N) x[i] = clamp(x[i] + s * core(v[i] - b[i], t), i)
        blur(a, b)
        val t1 = sq(1.6f * noise)
        val t2 = sq(0.6f * noise)
        for (i in 0 until N) v[i] = clamp(x[i] + strength * (1.4f * core(v[i] - a[i], t1) + 1.5f * core(a[i] - b[i], t2)), i)
    }

    /** Second smallest of four. */
    private fun second(a: Float, b: Float, c: Float, d: Float) = min(max(min(a, b), min(c, d)), min(max(a, b), max(c, d)))

    private fun clamp(f: Float, i: Int) = if (f < lo[i]) lo[i] else if (f > hi[i]) hi[i] else f

    private fun limits(v: FloatArray, noise: Float, strength: Float) {
        val more = max(0f, strength - 0.5f) * 0.25f
        // smallest and largest value of 3 x 3
        for (y in 0 until H) {
            val o = y * W
            for (x in 0 until W) {
                val p = v[o + x]
                val l = v[o + max(0, x - 1)]
                val r = v[o + min(W - 1, x + 1)]
                a[o + x] = min(p, min(l, r)); b[o + x] = max(p, max(l, r))
            }
        }
        for (y in 0 until H) {
            val o = y * W
            val u = max(0, y - 1) * W
            val d = min(H - 1, y + 1) * W
            val inner = y in 2..H - 3
            for (x in 0 until W) {
                val i = o + x
                val mn = min(a[i], min(a[u + x], a[d + x]))
                val mx = max(b[i], max(b[u + x], b[d + x]))
                var peak = 0f
                var groove = 0f
                if (inner && x in 2..W - 3) {
                    val p = v[i]
                    // Two pixels to both sides, in four directions. A wire stands out in two of them at least, the corner of an area only in one.
                    val e0 = v[i - 2]; val f0 = v[i + 2]
                    val e1 = v[i - 2 * W]; val f1 = v[i + 2 * W]
                    val e2 = v[i - 2 * W - 2]; val f2 = v[i + 2 * W + 2]
                    val e3 = v[i - 2 * W + 2]; val f3 = v[i + 2 * W - 2]
                    peak = p - second(max(e0, f0), max(e1, f1), max(e2, f2), max(e3, f3))
                    groove = -second(-min(e0, f0), -min(e1, f1), -min(e2, f2), -min(e3, f3)) - p
                }
                val e = more * (mx - mn)
                hi[i] = mx + strength * max(0f, peak - 2 * noise) + e
                lo[i] = mn - strength * max(0f, groove - 2 * noise) - e
            }
        }
    }

    /** Gaussian of one pixel. */
    private fun blur(src: FloatArray, dst: FloatArray) {
        for (y in 0 until H) {
            val o = y * W
            for (x in 2 until W - 2) { val i = o + x; tmp[i] = K0 * src[i] + K1 * (src[i - 1] + src[i + 1]) + K2 * (src[i - 2] + src[i + 2]) }
            for (x in EDGE) tmp[o + x] = K0 * src[o + x] + K1 * (src[o + max(0, x - 1)] + src[o + min(W - 1, x + 1)]) + K2 * (src[o + max(0, x - 2)] + src[o + min(W - 1, x + 2)])
        }
        for (y in 0 until H) {
            val o = y * W
            val u = max(0, y - 1) * W; val uu = max(0, y - 2) * W
            val d = min(H - 1, y + 1) * W; val dd = min(H - 1, y + 2) * W
            for (x in 0 until W) dst[o + x] = K0 * tmp[o + x] + K1 * (tmp[u + x] + tmp[d + x]) + K2 * (tmp[uu + x] + tmp[dd + x])
        }
    }

    companion object {
        private val EDGE = intArrayOf(0, 1, W - 2, W - 1)
        private const val K0 = 0.40261995f
        private const val K1 = 0.24420134f
        private const val K2 = 0.05448868f

        private fun sq(f: Float) = f * f + 1e-14f

        /** Suppresses what is smaller than the noise and passes what is larger; `t` is the squared threshold. */
        internal fun core(d: Float, t: Float) = d * d * d / (d * d + t)
    }
}

/** How much the pixels flicker, in raw counts. Looks at every seventh pixel. */
class NoiseMeter {
    private val before = ShortArray(N / STEP + 1)
    private val hist = IntArray(2 * RANGE + 1)
    private var primed = false
    /** Standard deviation of a single frame, 0 = unknown. */
    var raw = 0f
        private set

    fun reset() { primed = false; raw = 0f }

    /** Difference to the frame before. Moving edges are few, and a shift of the whole level (shutter) does not count. */
    fun add(f: ShortArray) {
        if (primed) {
            hist.fill(0)
            var n = 0
            var k = 0
            var i = 0
            while (i < N) { val d = (f[i].toInt() and 0xFFFF) - (before[k++].toInt() and 0xFFFF); if (d in -RANGE..RANGE) { hist[d + RANGE]++; n++ }; i += STEP }
            if (n > N / STEP / 2) {
                val s = (quantile(n, 0.75f) - quantile(n, 0.25f)) / 1.349f / SQRT2
                raw += (s - raw) * if (raw == 0f) 1f else 0.1f
            }
        }
        var k = 0
        var i = 0
        while (i < N) { before[k++] = f[i]; i += STEP }
        primed = true
    }

    /**
     * What is left in the displayed counts: grain that stands still included, as far as it is of the size of the noise.
     * Structures of the scene can therefore raise the result only to twice the flicker.
     */
    fun shown(counts: FloatArray, level: Int): Float {
        val still = grain(counts)
        if (raw == 0f) return still
        val rest = raw * when (level) { 0 -> 1f; 1 -> 0.58f; 2 -> 0.38f; else -> 0.25f }
        return still.coerceIn(rest, max(rest, 2 * raw))
    }

    /** From one picture alone: how far pixels lie off their four neighbours, the median of it. */
    fun grain(c: FloatArray): Float {
        hist.fill(0)
        var n = 0
        var i = W + 1
        while (i < N - W - 1) {
            val e = (c[i] - 0.25f * (c[i - 1] + c[i + 1] + c[i - W] + c[i + W])) * FINE
            if (abs(e) < RANGE) { hist[Math.round(e) + RANGE]++; n++ }
            i += STEP
        }
        return if (n < 100) 0f else (quantile(n, 0.75f) - quantile(n, 0.25f)) / 1.349f / FINE / 1.118f
    }

    private fun quantile(n: Int, q: Float): Float {
        val want = n * q
        var acc = 0
        for (k in hist.indices) { val h = hist[k]; if (acc + h >= want && h > 0) return k - RANGE - 0.5f + (want - acc) / h; acc += h }
        return 0f
    }

    private companion object {
        const val STEP = 7
        const val RANGE = 512
        const val FINE = 8f
        val SQRT2 = sqrt(2f)
    }
}
