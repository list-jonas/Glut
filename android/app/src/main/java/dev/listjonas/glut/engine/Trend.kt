package dev.listjonas.glut.engine

import dev.listjonas.glut.core.Csv

/** Temperature over time, one sample per second for the last two hours. An interruption leaves an empty sample. */
class Trend {
    class Series { val v = FloatArray(CAP) { Float.NaN }; val lo = FloatArray(CAP) { Float.NaN }; val hi = FloatArray(CAP) { Float.NaN } }

    private val times = LongArray(CAP)
    private val map = LinkedHashMap<String, Series>()
    private var head = 0
    private var size = 0

    @Synchronized fun clear() { map.clear(); head = 0; size = 0 }

    /** Forgets everything before `time`. */
    @Synchronized fun dropBefore(time: Long) {
        while (size > 0 && times[at(0)] < time) size--
        map.values.removeAll { s -> (0 until size).all { s.v[at(it)].isNaN() } }
    }

    @Synchronized fun add(now: Long, l: Live) {
        if (size > 0) { val last = times[at(size - 1)]; if (now - last > GAP_MS) advance(last + 1000) }
        val i = advance(now)
        put("centre", i, l.centre, l.centre, l.centre)
        put("hot", i, l.hot, l.hot, l.hot)
        put("cold", i, l.cold, l.cold, l.cold)
        l.tools.forEach { put(it.tool.id, i, it.avg, it.min, it.max) }
    }

    /** Position of the c-th sample, oldest first. */
    private fun at(c: Int) = (head - size + c + CAP) % CAP

    private fun advance(time: Long): Int {
        val i = head
        times[i] = time
        map.values.forEach { it.v[i] = Float.NaN; it.lo[i] = Float.NaN; it.hi[i] = Float.NaN }
        head = (head + 1) % CAP
        if (size < CAP) size++
        return i
    }

    private fun put(k: String, i: Int, v: Float, lo: Float, hi: Float) {
        val s = map.getOrPut(k) { if (map.size > 40) map.remove(map.keys.first { it !in FIXED }); Series() }
        s.v[i] = v; s.lo[i] = lo; s.hi[i] = hi
    }

    /** The last `n` samples of a series, oldest first. */
    @Synchronized fun last(key: String, n: Int): FloatArray {
        val s = map[key] ?: return FloatArray(0)
        val c = minOf(n, size)
        return FloatArray(c) { s.v[at(size - c + it)] }
    }

    private class Column(val key: String, val v: FloatArray, val lo: FloatArray, val hi: FloatArray)

    /** `names`: title of a column, null leaves it out (deleted tools). `convert`: °C to the unit of the user. */
    fun csv(names: (String) -> String?, header: String, format: Csv = Csv(), convert: (Float) -> Float = { it }): String {
        // Only the copy happens under the lock: the processing thread adds samples.
        val time: LongArray
        val all: List<Column>
        synchronized(this) {
            fun copy(a: FloatArray) = FloatArray(size) { a[at(it)] }
            time = LongArray(size) { times[at(it)] }
            all = map.map { (k, s) -> if (k in FIXED) copy(s.v).let { Column(k, it, it, it) } else Column(k, copy(s.v), copy(s.lo), copy(s.hi)) }
        }
        val columns = all.mapNotNull { c -> names(c.key)?.let { c to it } }
        return buildString {
            val x = format.separator
            fun cell(v: Float) { append(x); format.decimal(this, convert(v)) }
            append(Csv.BOM).append(format.text(header))
            columns.forEach { (c, n) -> (if (c.key in FIXED) listOf(n) else listOf("$n avg", "$n min", "$n max")).forEach { append(x).append(format.text(it)) } }
            append("\r\n")
            for (i in time.indices) {
                append((time[i] - time[0]) / 1000)
                columns.forEach { (c, _) -> cell(c.v[i]); if (c.key !in FIXED) { cell(c.lo[i]); cell(c.hi[i]) } }
                append("\r\n")
            }
        }
    }

    companion object {
        const val CAP = 7200
        const val GAP_MS = 3000L
        private val FIXED = setOf("centre", "hot", "cold")
    }
}
