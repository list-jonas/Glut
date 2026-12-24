package dev.listjonas.glut.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** In-place selection of the k-th smallest element of a[0 until n]. */
fun quickSelect(a: FloatArray, n: Int, k: Int): Float {
    var lo = 0
    var hi = n - 1
    while (lo < hi) {
        val pivot = a[(lo + hi) ushr 1]
        var i = lo
        var j = hi
        while (i <= j) {
            while (a[i] < pivot) i++
            while (a[j] > pivot) j--
            if (i <= j) {
                val t = a[i]; a[i] = a[j]; a[j] = t
                i++; j--
            }
        }
        if (k <= j) hi = j else if (k >= i) lo = i else return a[k]
    }
    return a[k]
}

fun medianOf(src: FloatArray, scratch: FloatArray = FloatArray(src.size)): Float {
    src.copyInto(scratch)
    return quickSelect(scratch, src.size, src.size / 2)
}

/**
 * Column and row fixed-pattern noise: how far the median of a column (row) lies off the running median of its
 * neighbours, judged separately in four sections. Fixed-pattern noise is small and the same in every section;
 * whatever is larger or differs belongs to the scene and is not touched. Averaged over a few seconds.
 */
class StripeFilter {
    private val scratch = FloatArray(max(W, H))
    private val window = FloatArray(2 * R + 1)
    private val med = Array(SECTIONS) { FloatArray(max(W, H)) }
    private val dev = FloatArray(SECTIONS)
    private val sorted = FloatArray(SECTIONS)
    private var frames = 0
    private var since = 0
    private var rounds = 0
    val columnCorrection = FloatArray(W)
    val rowCorrection = FloatArray(H)

    fun reset() { frames = 0; since = 0; rounds = 0; columnCorrection.fill(0f); rowCorrection.fill(0f) }

    /** @param learn false when the same picture is processed again. Columns and rows learn in turn. @param steps camera frames since the last one. */
    fun apply(d: FloatArray, learn: Boolean = true, steps: Int = 1) {
        // The medians are the most expensive part of the whole pipeline; this noise hardly changes.
        if (learn) { frames += steps; since += steps }
        if (learn && (frames <= 8 || since >= 4)) {
            since = 0
            val k = max(RATE, 1f / (1 + rounds / 2))
            if (rounds % 2 == 0) learnColumns(d, k) else learnRows(d, k)
            rounds++
        }
        var i = 0
        for (y in 0 until H) {
            val r = rowCorrection[y]
            for (x in 0 until W) { d[i] -= columnCorrection[x] + r; i++ }
        }
    }

    private fun learnColumns(d: FloatArray, k: Float) {
        val n = H / SECTIONS
        for (s in 0 until SECTIONS) for (x in 0 until W) {
            var i = s * n * W + x
            for (y in 0 until n) { scratch[y] = d[i]; i += W }
            med[s][x] = quickSelect(scratch, n, n / 2)
        }
        learn(W, columnCorrection, k)
    }

    private fun learnRows(d: FloatArray, k: Float) {
        val n = W / SECTIONS
        for (s in 0 until SECTIONS) for (y in 0 until H) {
            System.arraycopy(d, y * W + s * n, scratch, 0, n)
            med[s][y] = quickSelect(scratch, n, n / 2)
        }
        learn(H, rowCorrection, k)
    }

    private fun learn(n: Int, out: FloatArray, k: Float) {
        for (x in 0 until n) out[x] += (target(x, n) - out[x]) * k
    }

    private fun target(x: Int, n: Int): Float {
        val r = min(R, min(x, n - 1 - x)) // symmetric, so that a gradient has no residual
        if (r == 0) return 0f
        for (s in 0 until SECTIONS) {
            val m = med[s]
            var lo = m[x]
            var hi = lo
            for (k in -r..r) { val v = m[x + k]; window[k + r] = v; if (v < lo) lo = v; if (v > hi) hi = v }
            // a border or a narrow object runs through this section
            dev[s] = if (hi - lo > SPREAD) Float.MAX_VALUE else m[x] - quickSelect(window, 2 * r + 1, r)
        }
        dev.copyInto(sorted)
        val mid = quickSelect(sorted, SECTIONS, SECTIONS / 2)
        if (abs(mid) > LIMIT) return 0f
        var sum = 0f
        var c = 0
        for (v in dev) if (abs(v - mid) <= AGREE) { sum += v; c++ }
        return if (c >= SECTIONS - 1) sum / c else 0f
    }

    private companion object {
        const val SECTIONS = 4
        const val R = 4
        const val RATE = 0.08f
        const val LIMIT = 0.3f * COUNTS_PER_K
        const val AGREE = 0.08f * COUNTS_PER_K
        const val SPREAD = 0.6f * COUNTS_PER_K
    }
}

/** Replaces known defective pixels by the median of their good neighbours. Everything else stays untouched. */
class DefectRepair {
    private val around = FloatArray(25)

    fun apply(d: FloatArray, defects: IntArray, mask: BooleanArray) {
        for (i in defects) {
            var n = collect(d, i, mask, 1)
            if (n < 2) n = collect(d, i, mask, 2)
            if (n > 0) d[i] = quickSelect(around, n, n / 2)
        }
    }

    private fun collect(d: FloatArray, i: Int, mask: BooleanArray, r: Int): Int {
        var n = 0
        for (yy in max(0, i / W - r)..min(H - 1, i / W + r)) for (xx in max(0, i % W - r)..min(W - 1, i % W + r)) {
            val j = yy * W + xx
            if (!mask[j]) around[n++] = d[j]
        }
        return n
    }
}

/** Share of the new value after several steps of a smoothing that takes `k` in each. */
fun passed(k: Float, steps: Int): Float = if (steps <= 1) k else 1f - Math.pow(1.0 - k, steps.toDouble()).toFloat()

/**
 * Motion-adaptive recursive average of the raw counts: still areas are averaged, moving ones follow at once.
 * `out` is also the memory of the last picture, so one frame can be processed again without filtering twice.
 */
class TemporalFilter {
    val out = FloatArray(N)
    private var primed = false

    fun reset() { primed = false }

    /** @param steps camera frames since the last call: with fewer pictures each one counts for more. */
    fun add(raw: ShortArray, level: Int, steps: Int = 1) {
        if (level <= 0 || !primed) {
            for (i in 0 until N) out[i] = (raw[i].toInt() and 0xFFFF).toFloat()
            primed = true
            return
        }
        val k = passed(when (level) { 1 -> 0.5f; 2 -> 0.25f; else -> 0.12f }, steps)
        val inv = 1f / (if (level >= 3) 0.8f * COUNTS_PER_K else 0.5f * COUNTS_PER_K)
        for (i in 0 until N) {
            val e = (raw[i].toInt() and 0xFFFF) - out[i]
            var m = abs(e) * inv
            if (m > 1f) m = 1f
            out[i] += e * (k + (1f - k) * m * m)
        }
    }
}
