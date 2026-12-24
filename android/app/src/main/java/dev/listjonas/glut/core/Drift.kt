package dev.listjonas.glut.core

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Readings of the sensor's own temperature with their times: where it is and how fast it moves. Not thread safe. */
class VtempTrack {
    private val t = LongArray(SIZE)
    private val v = FloatArray(SIZE)
    private var n = 0

    fun reset() { n = 0 }

    fun add(nowMs: Long, counts: Int) {
        if (n == SIZE) { t.copyInto(t, 0, 1); v.copyInto(v, 0, 1); n-- }
        t[n] = nowMs; v[n] = counts.toFloat(); n++
    }

    /** Smoothed value in counts, null when the last reading is too old. */
    fun value(nowMs: Long): Float? {
        if (n == 0 || nowMs - t[n - 1] > STALE_MS) return null
        val f = line(nowMs - 27_000)
        return f.first + f.second * ((nowMs - t[n - 1]) / 1000f)
    }

    /** Counts per second over the last minute, null while there are too few readings. */
    fun slope(nowMs: Long): Float? {
        if (n == 0 || nowMs - t[n - 1] > STALE_MS) return null
        val from = nowMs - 62_000
        val i = (0 until n).firstOrNull { t[it] >= from } ?: return null
        if (n - i < 4 || t[n - 1] - t[i] < 14_000) return null
        return line(from).second
    }

    /** Straight line through the readings since `from`: value at the last reading and slope per second. */
    private fun line(from: Long): Pair<Float, Float> {
        val last = t[n - 1]
        var c = 0; var sx = 0f; var sy = 0f; var sxx = 0f; var sxy = 0f
        for (i in 0 until n) if (t[i] >= from || i == n - 1) {
            val x = (t[i] - last) / 1000f
            val y = v[i] - v[n - 1]
            c++; sx += x; sy += y; sxx += x * x; sxy += x * y
        }
        val d = c * sxx - sx * sx
        if (c < 3 || d < 1f) return v[n - 1] to 0f
        val k = (c * sxy - sx * sy) / d
        return v[n - 1] + (sy - k * sx) / c to k
    }

    private companion object { const val SIZE = 40; const val STALE_MS = 21_000L }
}

/**
 * Smooth pictures: polynomials up to the fourth degree in x and y, orthonormal over the picture. The first
 * coefficient is the mean, and the length of the vector is the root mean square. Nothing that is as small as
 * an object fits into 15 numbers.
 */
object Surface {
    const val TERMS = 15
    private const val DEG = 4
    const val B = 8
    const val BW = W / B
    const val BLOCKS = BW * (H / B)

    private val px = IntArray(TERMS)
    private val py = IntArray(TERMS)
    /** Function k = sum of mono[k][m] · x^px[m] · y^py[m]. */
    private val mono = Array(TERMS) { DoubleArray(TERMS) }
    private val phi = Array(TERMS) { FloatArray(BLOCKS) }

    private fun x(c: Double) = (c - (W - 1) / 2.0) / (W / 2.0)
    private fun y(c: Double) = (c - (H - 1) / 2.0) / (H / 2.0)

    init {
        var k = 0
        for (d in 0..DEG) for (j in 0..d) { px[k] = d - j; py[k] = j; k++ }
        val f = Array(TERMS) { m -> DoubleArray(BLOCKS) { b -> pow(x(b % BW * B + (B - 1) / 2.0), px[m]) * pow(y(b / BW * B + (B - 1) / 2.0), py[m]) } }
        for (m in 0 until TERMS) {
            val c = mono[m]
            c[m] = 1.0
            repeat(2) { for (p in 0 until m) { // twice: rounding
                val s = dot(f[m], f[p])
                for (b in 0 until BLOCKS) f[m][b] -= s * f[p][b]
                for (q in 0 until TERMS) c[q] -= s * mono[p][q]
            } }
            val s = 1 / sqrt(dot(f[m], f[m]))
            for (b in 0 until BLOCKS) { f[m][b] *= s; phi[m][b] = f[m][b].toFloat() }
            for (q in 0 until TERMS) c[q] *= s
        }
    }

    private fun pow(v: Double, n: Int): Double { var r = 1.0; repeat(n) { r *= v }; return r }
    private fun dot(a: DoubleArray, b: DoubleArray): Double { var s = 0.0; for (i in a.indices) s += a[i] * b[i]; return s / a.size }

    fun blocks(a: FloatArray): FloatArray {
        val o = FloatArray(BLOCKS)
        for (i in 0 until N) o[(i / W / B) * BW + (i % W) / B] += a[i]
        for (i in 0 until BLOCKS) o[i] /= (B * B).toFloat()
        return o
    }

    /** The smooth part of a picture given as blocks. */
    fun fit(blocks: FloatArray) = FloatArray(TERMS) { k -> var s = 0.0; for (b in 0 until BLOCKS) s += blocks[b] * phi[k][b]; (s / BLOCKS).toFloat() }

    /** Writes the surface: mean within ±offsetLimit, the rest within ±mapLimit. */
    fun render(c: FloatArray, out: FloatArray, offsetLimit: Float = Float.MAX_VALUE, mapLimit: Float = Float.MAX_VALUE) {
        val m = FloatArray(TERMS)
        for (k in 1 until TERMS) for (q in 0 until TERMS) m[q] += (c[k] * mono[k][q]).toFloat()
        val base = c[0].coerceIn(-offsetLimit, offsetLimit)
        val row = FloatArray(DEG + 1)
        for (yy in 0 until H) {
            val v = y(yy.toDouble())
            row.fill(0f)
            for (q in 0 until TERMS) row[px[q]] += m[q] * pow(v, py[q]).toFloat()
            for (xx in 0 until W) {
                val u = (xx - (W - 1) / 2f) / (W / 2f)
                val s = row[0] + u * (row[1] + u * (row[2] + u * (row[3] + u * row[4])))
                out[yy * W + xx] = base + s.coerceIn(-mapLimit, mapLimit)
            }
        }
    }

    fun rms(c: FloatArray, from: Int = 0): Float { var s = 0f; for (k in from until TERMS) s += c[k] * c[k]; return sqrt(s) }
    fun distance(a: FloatArray, b: FloatArray): Float { var s = 0f; for (k in 0 until TERMS) s += (a[k] - b[k]) * (a[k] - b[k]); return sqrt(s) }
}

/** Why a calibration told nothing about the drift. */
enum class DriftVerdict { OK, FIRST, SHORT, BLOCKED, GAIN, FRAMES, MOTION, SHIFT, STRUCTURE, IMPLAUSIBLE }

class DriftSample(val verdict: DriftVerdict, val c: FloatArray? = null, val detail: Float = 0f)

/** What a calibration removed: the difference of the pictures before and after it, if nothing but the sensor changed. */
object DriftMeter {
    private const val MOTION_LIMIT = 0.15f * COUNTS_PER_K
    private const val BLOCK_LIMIT = 0.3f * COUNTS_PER_K
    private const val SHIFT_LIMIT = 0.1f
    private const val OFFSET_LIMIT = 6f * COUNTS_PER_K
    private const val MAP_LIMIT = 2f * COUNTS_PER_K

    /** Two averages from before and two from after the calibration, in raw counts. */
    fun measure(b1: FloatArray, b2: FloatArray, a1: FloatArray, a2: FloatArray): DriftSample {
        val moved = max(motion(b1, b2), motion(a1, a2))
        if (moved > MOTION_LIMIT) return DriftSample(DriftVerdict.MOTION, detail = moved / COUNTS_PER_K)
        val d = FloatArray(N) { (b1[it] + b2[it] - a1[it] - a2[it]) / 2 }
        val c = Surface.fit(Surface.blocks(d))
        val smooth = FloatArray(N).also { Surface.render(c, it) }
        val rest = FloatArray(N) { d[it] - smooth[it] }
        val scene = FloatArray(N) { (b1[it] + b2[it] + a1[it] + a2[it]) / 4 }
        val s = shift(scene, rest)
        if (s > SHIFT_LIMIT) return DriftSample(DriftVerdict.SHIFT, detail = s)
        val worst = Surface.blocks(rest).maxOf { abs(it) }
        if (worst > BLOCK_LIMIT || FlatFields.hasStructure(rest)) return DriftSample(DriftVerdict.STRUCTURE, detail = worst / COUNTS_PER_K)
        if (abs(c[0]) > OFFSET_LIMIT || Surface.rms(c, 1) > MAP_LIMIT) return DriftSample(DriftVerdict.IMPLAUSIBLE, detail = Surface.rms(c) / COUNTS_PER_K)
        return DriftSample(DriftVerdict.OK, c, s)
    }

    /** Largest change of a block against the whole picture. */
    private fun motion(a: FloatArray, b: FloatArray): Float {
        val x = Surface.blocks(a); val y = Surface.blocks(b)
        for (i in x.indices) x[i] -= y[i]
        val m = medianOf(x)
        return x.maxOf { abs(it - m) }
    }

    /** Displacement in pixels that explains `d` best; 0 along directions in which the scene shows nothing to compare. */
    internal fun shift(scene: FloatArray, d: FloatArray): Float {
        val p = gaussianBlur(scene, 1f)
        val q = gaussianBlur(d, 1f)
        var xx = 0.0; var xy = 0.0; var yy = 0.0; var xd = 0.0; var yd = 0.0; var dd = 0.0; var n = 0
        for (y in 4 until H - 4) for (x in 4 until W - 4) {
            val i = y * W + x
            val gx = (p[i + 1] - p[i - 1]) / 2
            val gy = (p[i + W] - p[i - W]) / 2
            xx += gx * gx; xy += gx * gy; yy += gy * gy; xd += gx * q[i]; yd += gy * q[i]; dd += q[i] * q[i]; n++
        }
        val mean = (xx + yy) / 2
        val diff = sqrt((xx - yy) * (xx - yy) / 4 + xy * xy)
        var sum = 0.0
        for (sign in intArrayOf(1, -1)) {
            val l = mean + sign * diff
            if (l <= 0) continue
            // eigenvector of the structure tensor
            var ex = xy; var ey = l - xx
            if (abs(ex) + abs(ey) < 1e-6 * (mean + 1)) { if ((sign > 0) == (xx >= yy)) { ex = 1.0; ey = 0.0 } else { ex = 0.0; ey = 1.0 } }
            val len = sqrt(ex * ex + ey * ey)
            // Neighbouring pixels share the blur, so only about every tenth counts.
            if (sqrt(10 * dd / n / l) > 0.03) continue
            val s = (ex * xd + ey * yd) / len / l
            sum += s * s
        }
        return sqrt(sum).toFloat()
    }
}

/** One measured drift: seconds since the calibration before, change of the sensor temperature in counts, and the surface. */
@Serializable
class DriftNote(val dt: Float, val dv: Float?, val c: List<Float>) {
    fun sane() = dt.isFinite() && dt > 0 && dv?.isFinite() != false && c.size == Surface.TERMS && c.all { it.isFinite() }
}

/** Everything that is remembered about one camera in one gain. */
@Serializable
data class DriftMemory(
    val notes: List<DriftNote> = emptyList(),
    /** Predictions in a row that made the picture worse, and those that did not. */
    val bad: Int = 0, val good: Int = 0,
    /** The model made things worse; it needs [DriftModel.PROOFS] good predictions in a row before it is used again. */
    val off: Boolean = false,
    /** Drift at the last checked calibration in °C, without and with the prediction. */
    val before: Float? = null, val after: Float? = null,
)

/** Drift per °C of the sensor temperature and per minute, from the calibrations that agree with each other. */
class DriftFit private constructor(private val perC: FloatArray?, private val perMin: FloatArray, val used: Int, private val maxDv: Float, private val maxDt: Float, val sound: Boolean) {
    /** Counts; the time and temperature behind the prediction never go far beyond what was seen. */
    fun predict(dt: Float, dv: Float?): FloatArray {
        val w = min(dt, 1.5f * maxDt) / 60
        val u = if (perC == null || dv == null) 0f else dv.coerceIn(-1.5f * maxDv, 1.5f * maxDv) / VTEMP_PER_C
        return FloatArray(Surface.TERMS) { k -> perMin[k] * w + (perC?.get(k) ?: 0f) * u }
    }

    fun text(): String = (if (perC == null) "" else "%+.2f °C (map %.2f) per °C sensor, ".format(java.util.Locale.ROOT, perC[0] / COUNTS_PER_K, Surface.rms(perC, 1) / COUNTS_PER_K)) +
        "%+.2f °C (map %.2f) per min, from %d calibrations".format(java.util.Locale.ROOT, perMin[0] / COUNTS_PER_K, Surface.rms(perMin, 1) / COUNTS_PER_K, used)

    companion object {
        /** (0.05 °C of measuring error / 0.5 °C of usual drift)², so that a direction nobody has seen stays at zero. */
        private const val RIDGE = 0.01f
        private const val FLOOR = 0.12f * COUNTS_PER_K

        private class Point(val u: Float, val w: Float, val c: FloatArray)

        /** @return null without any usable note. `withV`: only notes that know the sensor temperature. */
        fun of(notes: List<DriftNote>, withV: Boolean): DriftFit? {
            val p = notes.filter { !withV || it.dv != null }.map { Point(if (withV) it.dv!! / VTEMP_PER_C else 0f, it.dt / 60, it.c.toFloatArray()) }
            if (p.size < 2) return null
            // Least median of squares over all pairs: up to half of the notes may be wrong.
            var best: List<Point> = p
            var bestErr = Float.MAX_VALUE
            for (i in p.indices) for (j in i + 1 until p.size) {
                val s = solve(listOf(p[i], p[j]), withV)
                val e = FloatArray(p.size) { error(s, p[it]) }
                val m = quickSelect(e.copyOf(), e.size, e.size / 2)
                if (m < bestErr) {
                    bestErr = m
                    val limit = max(FLOOR, min(2.5f * 1.4826f * m, 0.3f * COUNTS_PER_K))
                    best = p.filterIndexed { k, q -> e[k] <= max(limit, 0.25f * Surface.rms(q.c)) }
                }
            }
            if (best.size < 2) best = p
            val s = solve(best, withV)
            // Every note is predicted from the others: does knowing them help at all?
            var left = 0f; var raw = 0f
            if (best.size >= DriftModel.NEEDED) for (k in best.indices) {
                val e = error(solve(best.filterIndexed { i, _ -> i != k }, withV), best[k])
                left += e * e; raw += best[k].c.fold(0f) { a, v -> a + v * v }
            }
            val sound = best.size >= DriftModel.NEEDED && best.size * 2 > p.size && left < 0.5f * raw
            return DriftFit(if (withV) s.first else null, s.second, best.size, best.maxOf { abs(it.u) } * VTEMP_PER_C, best.maxOf { it.w } * 60, sound)
        }

        private fun solve(p: List<Point>, withV: Boolean): Pair<FloatArray, FloatArray> {
            var uu = RIDGE; var uw = 0f; var ww = RIDGE
            for (q in p) { uu += q.u * q.u; uw += q.u * q.w; ww += q.w * q.w }
            val a = FloatArray(Surface.TERMS); val b = FloatArray(Surface.TERMS)
            val det = uu * ww - uw * uw
            for (k in 0 until Surface.TERMS) {
                var x = 0f; var y = 0f
                for (q in p) { x += q.u * q.c[k]; y += q.w * q.c[k] }
                if (withV) { a[k] = (ww * x - uw * y) / det; b[k] = (uu * y - uw * x) / det } else b[k] = y / ww
            }
            return a to b
        }

        private fun error(s: Pair<FloatArray, FloatArray>, q: Point): Float {
            var e = 0f
            for (k in 0 until Surface.TERMS) { val d = q.c[k] - s.first[k] * q.u - s.second[k] * q.w; e += d * d }
            return sqrt(e)
        }
    }
}

enum class DriftState { LEARNING, UNSURE, ACTIVE, OFF }

/** What one camera in one gain has taught, and whether it may be used. Immutable. */
class DriftModel(val memory: DriftMemory = DriftMemory()) {
    private val full = DriftFit.of(memory.notes, true)
    private val timeOnly = DriftFit.of(memory.notes, false)

    /** The sensor temperature is the better guide; time alone when it cannot be read or was not learned yet. */
    fun fit(vtemp: Boolean): DriftFit? = full?.takeIf { vtemp && it.sound } ?: timeOnly?.takeIf { it.sound }

    val state get() = when {
        memory.off || memory.bad > 0 -> DriftState.OFF
        fit(true) != null -> DriftState.ACTIVE
        memory.notes.size < NEEDED -> DriftState.LEARNING
        else -> DriftState.UNSURE
    }

    /** What the model expects, whether it is used or not. */
    fun expect(dt: Float, dv: Float?): FloatArray? = fit(dv != null)?.predict(dt, dv)?.also(::limit)

    /** What may be subtracted now. */
    fun predict(dt: Float, dv: Float?): FloatArray? = if (memory.off || memory.bad > 0) null else expect(dt, dv)

    /** Compares the prediction with a measured drift and learns from it. */
    fun learn(note: DriftNote): DriftModel {
        val c = note.c.toFloatArray()
        val e = expect(note.dt, note.dv)
        var m = memory
        val before = Surface.rms(c) / COUNTS_PER_K
        var notes = keep(m.notes, note)
        if (e == null) m = m.copy(before = before, after = null)
        else {
            val after = Surface.distance(c, e) / COUNTS_PER_K
            val worse = after > before + MARGIN
            val bad = if (worse) m.bad + 1 else 0
            m = m.copy(before = before, after = after, bad = bad, good = if (worse) 0 else m.good + 1)
            // Wrong twice in a row: only what contradicted the model is worth keeping.
            if (bad >= 2) { m = m.copy(off = true, bad = 0); notes = listOfNotNull(m.notes.lastOrNull(), note) }
            else if (m.off && m.good >= PROOFS) m = m.copy(off = false)
        }
        return DriftModel(m.copy(notes = notes))
    }

    companion object {
        const val NEEDED = 3
        const val PROOFS = 3
        private const val MAX = 16
        private const val MARGIN = 0.05f
        const val OFFSET_LIMIT = 1.5f * COUNTS_PER_K
        const val MAP_LIMIT = 1f * COUNTS_PER_K

        private fun limit(c: FloatArray) { c[0] = c[0].coerceIn(-OFFSET_LIMIT, OFFSET_LIMIT) }

        /**
         * Of the two notes from the most similar conditions the older one goes, so what a cold start taught
         * survives an afternoon with a warm camera. The newest is always last.
         */
        internal fun keep(l: List<DriftNote>, n: DriftNote): List<DriftNote> {
            val all = l + n
            if (all.size <= MAX) return all
            var drop = 0
            var near = Float.MAX_VALUE
            for (i in all.indices) for (j in i + 1 until all.size) {
                val u = ((all[i].dv ?: 0f) - (all[j].dv ?: 0f)) / VTEMP_PER_C
                val w = (all[i].dt - all[j].dt) / 60
                val d = u * u + w * w + if ((all[i].dv == null) != (all[j].dv == null)) 100f else 0f
                if (d < near) { near = d; drop = i }
            }
            return all.filterIndexed { i, _ -> i != drop }
        }
    }
}
