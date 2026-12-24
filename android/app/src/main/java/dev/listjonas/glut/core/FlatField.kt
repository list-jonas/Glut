package dev.listjonas.glut.core

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * What the camera adds to an evenly warm surface, in raw counts. `low` holds the smooth part
 * (vignetting, warm corners), `residual` the rest (columns, single pixels).
 * With a second reference `gain` additionally corrects the pixel response around `refCounts`.
 */
class FlatField(
    val id: String,
    val name: String,
    val createdMs: Long,
    val highGain: Boolean,
    val sensorVtemp: Int,
    val serial: String,
    val low: FloatArray,
    val residual: FloatArray,
    val refCounts: Float,
    val gain: FloatArray? = null,
    val secondCounts: Float = 0f,
    val before: NonUniformity = NonUniformity(0f, 0f),
    /** Left over in the second pass after applying the map of the first one. */
    val after: NonUniformity = NonUniformity(0f, 0f),
    /** Indices of pixels that do not measure; they are replaced by their neighbours. */
    val defects: IntArray = IntArray(0),
) {
    val offset = FloatArray(N) { low[it] + residual[it] }
    val defectMask = maskOf(defects)

    /** Corrects `src` into `dst`; strength 0–1. In-place use is allowed. */
    fun apply(src: FloatArray, dst: FloatArray, strength: Float) {
        val g = gain
        if (g == null) {
            for (i in 0 until N) dst[i] = src[i] - offset[i] * strength
        } else {
            for (i in 0 until N) {
                val c = src[i] - offset[i]
                dst[i] = src[i] + (c + (g[i] - 1f) * (c - refCounts) - src[i]) * strength
            }
        }
    }

    fun renamed(n: String) = FlatField(id, n, createdMs, highGain, sensorVtemp, serial, low, residual, refCounts, gain, secondCounts, before, after, defects)

    fun write(out: OutputStream) = DataOutputStream(out.buffered(1 shl 16)).run {
        writeInt(MAGIC); writeInt(2)
        writeUTF(id); writeUTF(name); writeLong(createdMs); writeBoolean(highGain); writeInt(sensorVtemp); writeUTF(serial)
        writeFloat(refCounts); writeFloat(secondCounts)
        writeFloat(before.std); writeFloat(before.span); writeFloat(after.std); writeFloat(after.span)
        writeBoolean(gain != null)
        for (v in low) writeFloat(v)
        for (v in residual) writeFloat(v)
        gain?.let { for (v in it) writeFloat(v) }
        writeInt(defects.size)
        for (i in defects) writeInt(i)
        flush()
    }

    companion object {
        const val PASS_FRAMES = 32
        private const val MAGIC = 0x474C4646 // "GLFF"

        fun read(input: InputStream): FlatField = DataInputStream(input.buffered(1 shl 16)).run {
            require(readInt() == MAGIC) { "not a flat-field file" }
            val version = readInt()
            require(version in 1..2) { "unknown flat-field version $version" }
            val id = readUTF(); val name = readUTF(); val created = readLong(); val high = readBoolean(); val vt = readInt(); val serial = readUTF()
            val ref = readFloat(); val second = readFloat()
            val before = NonUniformity(readFloat(), readFloat()); val after = NonUniformity(readFloat(), readFloat())
            val hasGain = readBoolean()
            val low = FloatArray(N) { readFloat() }
            val res = FloatArray(N) { readFloat() }
            val g = if (hasGain) FloatArray(N) { readFloat() } else null
            val n = if (version >= 2) readInt() else 0
            require(n in 0..N) { "broken flat-field file" }
            val defects = IntArray(n) { readInt() }
            require(defects.all { it in 0 until N } && ref.isFinite() && second.isFinite() && low.all { it.isFinite() } && res.all { it.isFinite() } && g?.all { it.isFinite() } != false) { "broken flat-field file" }
            FlatField(id, name, created, high, vt, serial, low, res, ref, g, second, before, after, defects)
        }
    }
}

/** Standard deviation and peak-to-peak in °C (1st to 99th percentile would hide what the user sees). */
data class NonUniformity(val std: Float, val span: Float)

fun nonUniformity(counts: FloatArray): NonUniformity {
    var s = 0.0
    var lo = Float.MAX_VALUE
    var hi = -Float.MAX_VALUE
    for (v in counts) { s += v; lo = min(lo, v); hi = max(hi, v) }
    val m = s / counts.size
    var q = 0.0
    for (v in counts) q += (v - m) * (v - m)
    return NonUniformity((sqrt(q / counts.size) / COUNTS_PER_K).toFloat(), (hi - lo) / COUNTS_PER_K)
}

/** One averaged pass over an evenly warm surface. Fed on the processing thread, watched by the screen. */
class FlatPass(val target: Int = FlatField.PASS_FRAMES) {
    private val sum = DoubleArray(N)
    private val first = FloatArray(BLOCKS)
    private val block = FloatArray(BLOCKS)
    private val scratch = FloatArray(BLOCKS)
    private var motionFrames = 0

    @Volatile var count = 0
        private set
    /** Largest block movement against the first frame in °C, for the live hint. */
    @Volatile var motion = 0f
        private set
    @Volatile var motionDetected = false
        private set
    val done get() = count >= target

    fun add(raw: ShortArray) {
        if (done) return
        block.fill(0f)
        for (i in 0 until N) {
            val v = raw[i].toInt() and 0xFFFF
            sum[i] += v.toDouble()
            block[(i / W / B) * BW + (i % W) / B] += v.toFloat()
        }
        for (i in 0 until BLOCKS) block[i] /= (B * B).toFloat()
        // The whole picture may drift with the sensor temperature; only relative changes are motion.
        block.copyInto(scratch)
        val med = quickSelect(scratch, BLOCKS, BLOCKS / 2)
        for (i in 0 until BLOCKS) block[i] -= med
        if (count == 0) block.copyInto(first) else {
            var m = 0f
            for (i in 0 until BLOCKS) m = max(m, abs(block[i] - first[i]))
            motion = m / COUNTS_PER_K
            if (motion > MOTION_LIMIT && ++motionFrames >= 3) motionDetected = true
        }
        count++
    }

    fun mean(): FloatArray { val n = max(1, count); return FloatArray(N) { (sum[it] / n).toFloat() } }

    private companion object {
        const val B = 16
        const val BW = W / B
        const val BLOCKS = BW * (H / B)
        const val MOTION_LIMIT = 0.35f
    }
}

/** STRUCTURE: objects or edges in view. UNEVEN: the passes disagree, so the surface itself is not evenly warm. SPAN: more than 15 °C. */
enum class FlatVerdict { OK, MOTION, STRUCTURE, UNEVEN, SPAN }

/**
 * Two passes, between which the phone is turned or moved: shading stays with the sensor, whatever belongs
 * to the surface moves. Only what both passes agree on may enter the map.
 */
object FlatFields {
    const val MIN_SECOND_POINT = 10f
    /** Allowed smooth difference between the passes in °C. */
    const val UNEVEN_LIMIT = 0.3f
    const val SPAN_LIMIT = 15f

    fun checkPass(p: FlatPass): FlatVerdict = if (p.motionDetected) FlatVerdict.MOTION else checkMean(p.mean())

    fun checkMean(mean: FloatArray): FlatVerdict {
        val img = withoutStripes(mean)
        val m = median3(img)
        if (outliers(img, m).largest > 2 || hasEdges(m) || hasStep(columnMedians(mean)) || hasStep(rowMedians(mean))) return FlatVerdict.STRUCTURE
        return if (nonUniformity(median3(mean)).span > SPAN_LIMIT) FlatVerdict.SPAN else FlatVerdict.OK
    }

    fun checkPair(mean1: FloatArray, mean2: FloatArray): FlatVerdict {
        val a = medianOf(mean1)
        val b = medianOf(mean2)
        // Shading, column noise and dead pixels are in both and cancel.
        val d = FloatArray(N) { (mean1[it] - a) - (mean2[it] - b) }
        val m = median3(d)
        if (gaussianBlur(m, LOW_SIGMA).any { abs(it) > UNEVEN_LIMIT * COUNTS_PER_K }) return FlatVerdict.UNEVEN
        // A single pixel may flicker; neighbours that change together are an object.
        return if (outliers(d, m).largest > 1 || hasEdges(m)) FlatVerdict.STRUCTURE else FlatVerdict.OK
    }

    fun build(
        id: String, name: String, createdMs: Long, highGain: Boolean, vtemp: Int, serial: String,
        mean1: FloatArray, mean2: FloatArray,
    ): FlatField {
        val defects = union(findDefects(mean1), findDefects(mean2))
        fun field(mean: FloatArray, before: NonUniformity, after: NonUniformity): FlatField {
            val med = medianOf(mean)
            val o = FloatArray(N) { mean[it] - med }
            val clean = o.copyOf()
            DefectRepair().apply(clean, defects, maskOf(defects))
            val low = gaussianBlur(clean, LOW_SIGMA)
            return FlatField(id, name, createdMs, highGain, vtemp, serial, low, FloatArray(N) { o[it] - low[it] }, med,
                before = before, after = after, defects = defects)
        }
        val none = NonUniformity(0f, 0f)
        val after = remaining(field(mean1, none, none), mean2)
        return field(average(mean1, mean2), nonUniformity(mean2), after)
    }

    /** Adds the second reference; null when both temperatures are less than 10 °C apart. */
    fun addSecond(f: FlatField, mean1: FloatArray, mean2: FloatArray): FlatField? {
        val before = nonUniformity(mean2)
        val trial = second(f, mean1, before, before) ?: return null
        return second(f, average(mean1, mean2), before, remaining(trial, mean2))
    }

    private fun second(f: FlatField, mean: FloatArray, before: NonUniformity, after: NonUniformity): FlatField? {
        val c = FloatArray(N) { mean[it] - f.offset[it] }
        val m2 = medianOf(c)
        val step = m2 - f.refCounts
        if (abs(step) < MIN_SECOND_POINT * COUNTS_PER_K) return null
        val lost = ArrayList<Int>()
        val g = FloatArray(N) { i ->
            val r = (c[i] - f.refCounts) / step
            // A pixel that hardly follows the temperature is stuck, whatever its offset looks like.
            if (r < 0.5f || r > 2f) { lost += i; 1f } else (1f / r).coerceIn(0.8f, 1.25f)
        }
        val defects = union(f.defects, union(findDefects(c), lost.toIntArray()))
        return FlatField(f.id, f.name, f.createdMs, f.highGain, f.sensorVtemp, f.serial, f.low, f.residual, f.refCounts, g, m2, before, after, defects)
    }

    /** What a map leaves of a picture it was not made from. */
    private fun remaining(f: FlatField, mean: FloatArray): NonUniformity {
        val t = FloatArray(N)
        f.apply(mean, t, 1f)
        DefectRepair().apply(t, f.defects, f.defectMask)
        return nonUniformity(t)
    }

    private fun average(a: FloatArray, b: FloatArray) = FloatArray(N) { (a[it] + b[it]) / 2 }

    private fun union(a: IntArray, b: IntArray): IntArray = (a + b).distinct().sorted().toIntArray()

    /** Single pixels (or pairs) that stand out from their surroundings; larger groups belong to the scene. */
    fun findDefects(mean: FloatArray): IntArray {
        val img = withoutStripes(mean)
        return outliers(img, median3(img)).small
    }

    /** Objects or edges in a difference that should only hold noise; single lines and pixels do not count. */
    internal fun hasStructure(d: FloatArray): Boolean {
        val img = withoutStripes(d)
        val m = median3(img)
        return outliers(img, m).largest > 2 || hasEdges(m)
    }

    private class Outliers(val small: IntArray, val largest: Int)

    private fun outliers(img: FloatArray, med: FloatArray): Outliers {
        val e = FloatArray(N) { abs(img[it] - med[it]) }
        val limit = (6f * 1.4826f * medianOf(e)).coerceIn(0.5f * COUNTS_PER_K, 1f * COUNTS_PER_K)
        val small = ArrayList<Int>()
        var largest = 0
        clusters(BooleanArray(N) { e[it] > limit }) { list, n ->
            largest = max(largest, n)
            if (n <= 2) for (k in 0 until n) small += list[k]
        }
        return Outliers(small.sorted().toIntArray(), largest)
    }

    /**
     * Steepness over 4 pixels compared with its wider surroundings: shading changes gently, the border of an
     * object does not. Noise makes scattered hits, borders connected ones.
     */
    private fun hasEdges(m: FloatArray): Boolean {
        val gx = FloatArray(N)
        val gy = FloatArray(N)
        for (y in 0 until H) for (x in 0 until W) {
            val i = y * W + x
            gx[i] = m[y * W + min(W - 1, x + 2)] - m[y * W + max(0, x - 2)]
            gy[i] = m[min(H - 1, y + 2) * W + x] - m[max(0, y - 2) * W + x]
        }
        val tmp = FloatArray(N)
        val bx = FloatArray(N).also { ToneMapper.boxBlur(gx, tmp, it, 10) }
        val by = FloatArray(N).also { ToneMapper.boxBlur(gy, tmp, it, 10) }
        val e = FloatArray(N) { i ->
            val x = i % W
            val y = i / W
            if (x < 2 || y < 2 || x >= W - 2 || y >= H - 2) 0f else max(abs(gx[i] - bx[i]), abs(gy[i] - by[i])) / COUNTS_PER_K
        }
        if (e.count { it > 1f } >= 8) return true
        val limit = (7f * medianOf(e)).coerceIn(0.2f, 0.26f)
        var largest = 0
        clusters(BooleanArray(N) { e[it] > limit }) { _, n -> largest = max(largest, n) }
        return largest >= 24
    }

    /**
     * A straight border over the whole picture, which column noise would hide from [hasEdges]: compares eight
     * lines on both sides, less what the same comparison gives a little further away (smooth shading).
     */
    private fun hasStep(m: FloatArray): Boolean {
        fun jump(x: Int): Float { var s = 0f; for (k in 0 until 8) s += m[x + k] - m[x - 1 - k]; return s / 8 }
        val t = FloatArray(m.size - 40) { val x = it + 20; abs(jump(x) - (jump(x - 12) + jump(x + 12)) / 2) }
        return t.max() > max(0.25f * COUNTS_PER_K, 5f * 1.4826f * medianOf(t))
    }

    private fun columnMedians(a: FloatArray): FloatArray {
        val line = FloatArray(H)
        return FloatArray(W) { x -> for (y in 0 until H) line[y] = a[y * W + x]; quickSelect(line, H, H / 2) }
    }

    private fun rowMedians(a: FloatArray): FloatArray {
        val line = FloatArray(W)
        return FloatArray(H) { y -> a.copyInto(line, 0, y * W, y * W + W); quickSelect(line, W, W / 2) }
    }

    /** Connected groups (8 neighbours); `f` gets the pixel list and its length. */
    private fun clusters(hit: BooleanArray, f: (IntArray, Int) -> Unit) {
        val list = IntArray(N)
        for (s in 0 until N) {
            if (!hit[s]) continue
            var n = 1
            list[0] = s
            hit[s] = false
            var k = 0
            while (k < n) {
                val i = list[k++]
                for (yy in max(0, i / W - 1)..min(H - 1, i / W + 1)) for (xx in max(0, i % W - 1)..min(W - 1, i % W + 1)) {
                    val j = yy * W + xx
                    if (hit[j]) { hit[j] = false; list[n++] = j }
                }
            }
            f(list, n)
        }
    }

    /** Removes single lines that differ from their neighbours; a step or a wide band stays (running median). */
    private fun withoutStripes(a: FloatArray): FloatArray {
        val o = a.copyOf()
        fun corrections(m: FloatArray): FloatArray {
            val w = FloatArray(9)
            return FloatArray(m.size) { x ->
                val r = min(4, min(x, m.size - 1 - x))
                for (k in -r..r) w[k + r] = m[x + k]
                val e = m[x] - quickSelect(w, 2 * r + 1, r)
                if (abs(e) > 0.5f * COUNTS_PER_K) 0f else e
            }
        }
        val c = corrections(columnMedians(a))
        for (i in 0 until N) o[i] -= c[i % W]
        val r = corrections(rowMedians(o))
        for (i in 0 until N) o[i] -= r[i / W]
        return o
    }

    private const val LOW_SIGMA = 12f
}

internal fun maskOf(defects: IntArray) = BooleanArray(N).also { m -> for (i in defects) m[i] = true }

fun median3(a: FloatArray): FloatArray {
    val o = FloatArray(N)
    val nine = FloatArray(9)
    for (y in 0 until H) for (x in 0 until W) {
        var c = 0
        for (yy in max(0, y - 1)..min(H - 1, y + 1)) for (xx in max(0, x - 1)..min(W - 1, x + 1)) nine[c++] = a[yy * W + xx]
        o[y * W + x] = quickSelect(nine, c, c / 2)
    }
    return o
}

fun gaussianBlur(a: FloatArray, sigma: Float): FloatArray {
    val r = (sigma * 3).roundToInt()
    val k = FloatArray(r + 1) { exp(-(it * it) / (2 * sigma * sigma)) }
    val t = FloatArray(N)
    val o = FloatArray(N)
    for (y in 0 until H) for (x in 0 until W) {
        var s = 0f; var w = 0f
        for (d in -r..r) { val xx = x + d; if (xx in 0 until W) { val q = k[abs(d)]; s += a[y * W + xx] * q; w += q } }
        t[y * W + x] = s / w
    }
    for (y in 0 until H) for (x in 0 until W) {
        var s = 0f; var w = 0f
        for (d in -r..r) { val yy = y + d; if (yy in 0 until H) { val q = k[abs(d)]; s += t[yy * W + x] * q; w += q } }
        o[y * W + x] = s / w
    }
    return o
}
