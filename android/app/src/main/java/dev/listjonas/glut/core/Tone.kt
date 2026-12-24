package dev.listjonas.glut.core

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

@Serializable
enum class ToneMode { LINEAR, HISTOGRAM, DETAIL }

/** Smoothed automatic range from the 0.5 / 99.5 percentile. */
class RangeTracker {
    var lo = 0f
        private set
    var hi = 0f
        private set
    private var primed = false

    fun reset() { primed = false }

    fun update(pLo: Float, pHi: Float, dtMs: Float, minSpan: Float) {
        if (pLo.isNaN() || pHi.isNaN()) return
        var a = pLo
        var b = pHi
        if (b - a < minSpan) {
            val c = (a + b) / 2
            a = c - minSpan / 2; b = c + minSpan / 2
        }
        if (!primed) { lo = a; hi = b; primed = true; return }
        val k = 1f - exp(-dtMs / TIME_CONSTANT_MS)
        lo += (a - lo) * k
        hi += (b - hi) * k
        if (hi - lo < minSpan) { val c = (lo + hi) / 2; lo = c - minSpan / 2; hi = c + minSpan / 2 }
    }

    companion object { const val TIME_CONSTANT_MS = 300f }
}

/**
 * Display values only. Output is interleaved: [0] tone-mapped 0–1 value for the palette,
 * [1] linear position in the range for isotherm and hotspot thresholds. It goes far beyond 0–1 because the
 * thresholds do, but stays inside the half-float texture; [UNDEFINED] marks pixels without a temperature.
 */
class ToneMapper {
    private val norm = FloatArray(N)
    private val tmp = FloatArray(N)
    private val base = FloatArray(N)
    private val sharpener = Sharpener()
    private val hist = IntArray(BINS)
    private val curve = FloatArray(BINS + 1)
    private var curvePrimed = false

    /** @param noise standard deviation of `t` in kelvin; smaller differences are not sharpened. */
    fun map(t: FloatArray, lo: Float, hi: Float, mode: ToneMode, sharpness: Float, out: FloatArray, steps: Int = 1, noise: Float = 0f) {
        val inv = 1f / max(hi - lo, 0.01f)
        for (i in 0 until N) {
            val v = (t[i] - lo) * inv
            if (v != v) { norm[i] = 0f; out[2 * i + 1] = UNDEFINED; continue }
            out[2 * i + 1] = if (v < -LINEAR_LIMIT) -LINEAR_LIMIT else if (v > LINEAR_LIMIT) LINEAR_LIMIT else v
            norm[i] = if (v < -4f) -4f else if (v > 5f) 5f else v
        }
        if (mode == ToneMode.HISTOGRAM) buildCurve(steps) else curvePrimed = false
        val n = noise * inv
        if (sharpness > 0f) sharpener.apply(norm, n, sharpness, tmp)
        val gain = 1.6f + 1.5f * sharpness
        val quiet = 4f * n * n + 1e-14f
        if (mode == ToneMode.DETAIL) boxBlur(norm, tmp, base, 6)
        for (i in 0 until N) {
            val v = norm[i]
            out[2 * i] = when (mode) {
                ToneMode.LINEAR -> v
                ToneMode.HISTOGRAM -> curveAt(v)
                // strong edges are not detail: the boost fades out to avoid halos
                ToneMode.DETAIL -> { val e = v - base[i]; 0.06f + 0.88f * v + Sharpener.core(e, quiet) * gain / (1f + 14f * abs(e)) }
            }
        }
    }

    /** Plateau histogram equalisation; the curve is smoothed over time so the picture does not flicker. */
    private fun buildCurve(steps: Int) {
        hist.fill(0)
        for (v in norm) if (v in 0f..1f) hist[min(BINS - 1, (v * BINS).toInt())]++
        val plateau = N / BINS * 4
        var total = 0f
        for (h in hist) total += min(h, plateau) + 8
        var acc = 0f
        val k = if (curvePrimed) passed(0.2f, steps) else 1f
        curve[0] = 0f
        for (b in 0 until BINS) {
            acc += min(hist[b], plateau) + 8
            curve[b + 1] += (acc / total - curve[b + 1]) * k
        }
        curvePrimed = true
    }

    private fun curveAt(v: Float): Float {
        if (v <= 0f) return v
        if (v >= 1f) return v
        val p = v * BINS
        val i = p.toInt()
        return curve[i] + (curve[i + 1] - curve[i]) * (p - i)
    }

    companion object {
        private const val BINS = 256
        /** Largest magnitude of a defined linear value. */
        const val LINEAR_LIMIT = 30000f
        /** Below every defined value; the shader treats anything under -45000 as "no temperature". */
        const val UNDEFINED = -60000f

        fun boxBlur(src: FloatArray, tmp: FloatArray, dst: FloatArray, r: Int) {
            val w = 1f / (2 * r + 1)
            for (y in 0 until H) {
                val o = y * W
                var s = src[o] * (r + 1)
                for (k in 1..r) s += src[o + min(W - 1, k)]
                for (x in 0 until W) {
                    tmp[o + x] = s * w
                    s += src[o + min(W - 1, x + r + 1)] - src[o + max(0, x - r)]
                }
            }
            // Rows of running column sums: walking down the columns would miss the cache at every step.
            val sum = dst
            val last = (H - 1) * W
            for (x in 0 until W) {
                var s = tmp[x] * (r + 1)
                for (k in 1..r) s += tmp[min(H - 1, k) * W + x]
                sum[x] = s
            }
            for (y in 1 until H) {
                val o = y * W
                val add = min(last, (y + r) * W)
                val sub = max(0, y - 1 - r) * W
                for (x in 0 until W) sum[o + x] = sum[o - W + x] + tmp[add + x] - tmp[sub + x]
            }
            for (i in 0 until N) dst[i] *= w
        }
    }
}
