package dev.listjonas.glut.engine

import dev.listjonas.glut.core.COUNTS_PER_K
import dev.listjonas.glut.core.DriftMeter
import dev.listjonas.glut.core.DriftModel
import dev.listjonas.glut.core.DriftNote
import dev.listjonas.glut.core.DriftSample
import dev.listjonas.glut.core.DriftState
import dev.listjonas.glut.core.DriftVerdict
import dev.listjonas.glut.core.N
import dev.listjonas.glut.core.Surface
import dev.listjonas.glut.core.VtempTrack
import dev.listjonas.glut.data.DriftStore
import dev.listjonas.glut.source.Diagnostics
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Between two calibrations the sensor drifts. At each calibration the pictures just before and just after it
 * tell by how much; from several of them [DriftModel] learns what to subtract in between. Nothing is ever
 * learned from the running picture.
 *
 * [frame], [reset] and [field] belong to the processing thread; the other functions may be called from anywhere.
 */
class DriftTracker(private val store: DriftStore, private val diag: Diagnostics, private val clock: () -> Long, private val background: (() -> Unit) -> Unit) {
    /** The outcome of the latest calibration, null = none yet. */
    private val _last = MutableStateFlow<DriftVerdict?>(null)
    val last: StateFlow<DriftVerdict?> = _last

    /** Counts to subtract from every pixel, null = nothing. */
    var field: FloatArray? = null
        private set
    /** Changes with every new content of [field]. */
    var version = 0
        private set

    // ---- commands and sensor temperature, guarded by this
    private val track = VtempTrack()
    private var commands = 0
    private var failedAt = -1L
    /** The shutter is or was closed for protection: no picture from before the next calibration counts. */
    private var blocked = false
    private var disturbed = 0

    // ---- processing thread
    private class Ring {
        val f = Array(SIZE) { ShortArray(N) }
        val t = LongArray(SIZE)
        var n = 0
        fun add(raw: ShortArray, time: Long) { val i = n % SIZE; raw.copyInto(f[i]); t[i] = time; n++ }
    }
    private val ring = Ring()
    private var seenDisturbed = 0
    private var lastGap = -1
    private var lastTime = 0L
    private var lastHigh = true
    /** When the calibration ended that everything is counted from, 0 = unknown. */
    private var anchor = 0L
    private var anchorV: Float? = null
    private val map = FloatArray(N)
    private var renderedAt = 0L

    private class Pending(val gapAt: Long, val high: Boolean, val serial: String, var refused: DriftVerdict?, val dt: Float, val dv: Float?, val vtemp: Float?, val b1: FloatArray?, val b2: FloatArray?) {
        var settled = false
        var skip = SKIP
        var n1 = 0
        var n2 = 0
        var since = 0L
        val a1 = FloatArray(if (refused == null) N else 0)
        val a2 = FloatArray(if (refused == null) N else 0)
    }
    private var pending: Pending? = null

    @Synchronized fun connected(closed: Boolean) { commands = 0; failedAt = -1; blocked = closed; track.reset() }
    @Synchronized fun nucStarted() { commands++ }
    @Synchronized fun nucDone(ok: Boolean) { if (commands > 0) commands--; if (!ok) failedAt = clock() }
    @Synchronized fun shutterClosed(closed: Boolean) { blocked = closed; disturbed++ }
    @Synchronized fun vtemp(v: Int) = track.add(clock(), v)
    @Synchronized private fun vtempAt(t: Long) = track.value(t)

    /** Another source or a restarted stream. */
    fun reset() {
        ring.n = 0; lastGap = -1; anchor = 0; anchorV = null; pending = null; renderedAt = 0
        clear()
    }

    private fun clear() { if (field != null) { field = null; version++ } }

    /**
     * Every picture of the sensor. `gap` changes whenever pictures were held back for a calibration.
     * @param on the compensation is wanted.
     */
    fun frame(raw: ShortArray, time: Long, high: Boolean, gap: Int, serial: String, on: Boolean) {
        if (lastGap >= 0 && gap != lastGap) begin(serial, on)
        if (lastGap >= 0 && high != lastHigh && pending == null) { anchor = 0; ring.n = 0 } // gain changed without a calibration so far
        lastGap = gap
        val d = synchronized(this) { disturbed }
        if (d != seenDisturbed) { seenDisturbed = d; ring.n = 0 }
        lastTime = time; lastHigh = high

        pending?.let { settle(it, raw, time, high) }
        if (anchor != 0L && anchorV == null && time - anchor < 12_000) anchorV = vtempAt(time)
        ring.add(raw, time)
        if (!on || serial.isEmpty()) { clear(); return }
        if (time - renderedAt >= 1000) render(time, high, serial)
    }

    private fun render(time: Long, high: Boolean, serial: String) {
        renderedAt = time
        val p = if (anchor == 0L) null else store.get(serial, high)?.predict((time - anchor) / 1000f, change(time))
        if (p == null) return clear()
        Surface.render(p, map, DriftModel.OFFSET_LIMIT, DriftModel.MAP_LIMIT)
        field = map
        version++
    }

    private fun change(t: Long): Float? { val a = anchorV ?: return null; return vtempAt(t)?.let { it - a } }

    /** The first picture after a pause. */
    private fun begin(serial: String, on: Boolean) {
        val before = if (pending != null) null else average()
        val dt = if (anchor == 0L) 0f else (lastTime - anchor) / 1000f
        val refused = when {
            pending != null -> DriftVerdict.FRAMES // two calibrations in a row
            synchronized(this) { blocked } -> DriftVerdict.BLOCKED
            anchor == 0L -> DriftVerdict.FIRST
            dt < MIN_S -> DriftVerdict.SHORT
            before == null -> DriftVerdict.FRAMES
            else -> null
        }
        pending = Pending(lastTime, lastHigh, if (on) serial else "", refused, dt, change(lastTime), vtempAt(lastTime), before?.first, before?.second)
        ring.n = 0
    }

    /** Waits for the camera's answer, starts again from zero and collects the pictures after the calibration. */
    private fun settle(p: Pending, raw: ShortArray, time: Long, high: Boolean) {
        if (!p.settled) {
            val failed = synchronized(this) { if (commands > 0) return; failedAt >= p.gapAt }
            if (failed) { pending = null; diag.drift(p.gapAt, "calibration failed"); return }
            p.settled = true
            anchor = time; anchorV = vtempAt(time)
            clear()
            renderedAt = time
        }
        if (p.refused == null && high != p.high) p.refused = DriftVerdict.GAIN
        val r = p.refused
        if (r != null) { pending = null; finish(p, DriftSample(r)); return }
        if (p.skip > 0) { p.skip--; return }
        if (p.n1 == 0) p.since = time
        val first = p.n1 < 2 || p.n1 < FRAMES / 2 && time - p.since < WINDOW_MS / 2
        val half = if (first) p.a1 else p.a2
        for (i in 0 until N) half[i] += (raw[i].toInt() and 0xFFFF).toFloat()
        if (first) p.n1++ else p.n2++
        if (p.n2 >= FRAMES / 2 || time - p.since > WINDOW_MS && p.n2 >= 2) {
            pending = null
            background {
                for (i in 0 until N) { p.a1[i] /= p.n1.toFloat(); p.a2[i] /= p.n2.toFloat() }
                finish(p, DriftMeter.measure(p.b1!!, p.b2!!, p.a1, p.a2))
            }
        }
    }

    private fun finish(p: Pending, s: DriftSample) {
        _last.value = s.verdict
        val head = "vtemp ${p.vtemp?.let { "%.0f".format(Locale.ROOT, it) } ?: "–"}, after %.0f s, sensor ${p.dv?.let { "%+.1f counts".format(Locale.ROOT, it) } ?: "unknown"}: ".format(Locale.ROOT, p.dt)
        val c = s.c
        if (c == null) { diag.drift(p.gapAt, head + reason(s)); return }
        if (p.serial.isEmpty()) { diag.drift(p.gapAt, head + "measured ${size(c)}, not used"); return }
        val note = DriftNote(p.dt, p.dv, c.toList())
        var line = ""
        store.update(p.serial, p.high) { m ->
            val used = m.predict(p.dt, p.dv) != null
            val e = m.expect(p.dt, p.dv)
            val n = m.learn(note)
            line = head + "measured ${size(c)}, " + (if (e == null) "no prediction yet" else "predicted ${size(e)}${if (used) "" else " (not applied)"}, rms %.2f → %.2f °C".format(Locale.ROOT, n.memory.before, n.memory.after)) +
                "; ${n.state.name.lowercase()}, ${n.memory.notes.size} learned"
            if (m.state == DriftState.ACTIVE && n.state == DriftState.OFF) line += ", switched off"
            diag.setInfo("drift model", "${n.state.name.lowercase()}: " + (n.fit(true)?.text() ?: "–"))
            n
        }
        diag.drift(p.gapAt, line)
    }

    private fun size(c: FloatArray) = "%+.2f °C (map %.2f)".format(Locale.ROOT, c[0] / COUNTS_PER_K, Surface.rms(c, 1) / COUNTS_PER_K)

    private fun reason(s: DriftSample) = when (s.verdict) {
        DriftVerdict.FIRST -> "first calibration"
        DriftVerdict.SHORT -> "too soon after the last one"
        DriftVerdict.BLOCKED -> "shutter was closed for protection"
        DriftVerdict.GAIN -> "other gain"
        DriftVerdict.FRAMES -> "too few pictures"
        DriftVerdict.MOTION -> "not measured, scene moved (%.2f °C)".format(Locale.ROOT, s.detail)
        DriftVerdict.SHIFT -> "not measured, picture shifted (%.2f px)".format(Locale.ROOT, s.detail)
        DriftVerdict.STRUCTURE -> "not measured, scene changed (%.2f °C)".format(Locale.ROOT, s.detail)
        DriftVerdict.IMPLAUSIBLE -> "not measured, implausible (%.2f °C)".format(Locale.ROOT, s.detail)
        DriftVerdict.OK -> ""
    }

    /** The older and the newer half of the last pictures; the difference shows motion. */
    private fun average(): Pair<FloatArray, FloatArray>? {
        // The very last ones may already be repeated or half covered.
        val end = ring.n - SKIP
        var from = end
        while (from > 0 && ring.n - from < SIZE && end - from < FRAMES && ring.t[(from - 1) % SIZE] >= lastTime - WINDOW_MS) from--
        val half = (end - from) / 2
        if (half * 2 < LEAST) return null
        fun mean(a: Int) = FloatArray(N).also { o ->
            for (k in a until a + half) { val f = ring.f[k % SIZE]; for (i in 0 until N) o[i] += (f[i].toInt() and 0xFFFF).toFloat() }
            for (i in 0 until N) o[i] /= half.toFloat()
        }
        return mean(end - 2 * half) to mean(end - half)
    }

    private companion object {
        const val SIZE = 16
        const val FRAMES = 12
        const val LEAST = 4
        const val SKIP = 3
        const val WINDOW_MS = 2000L
        /** Shorter intervals hold more noise than drift. */
        const val MIN_S = 10f
    }
}
