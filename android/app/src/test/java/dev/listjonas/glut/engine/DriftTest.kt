package dev.listjonas.glut.engine

import dev.listjonas.glut.core.AutoShutterConfig
import dev.listjonas.glut.core.AutoShutterScheduler
import dev.listjonas.glut.core.COUNTS_PER_K
import dev.listjonas.glut.core.DriftMemory
import dev.listjonas.glut.core.DriftModel
import dev.listjonas.glut.core.DriftNote
import dev.listjonas.glut.core.DriftState
import dev.listjonas.glut.core.DriftVerdict
import dev.listjonas.glut.core.H
import dev.listjonas.glut.core.N
import dev.listjonas.glut.core.Surface
import dev.listjonas.glut.core.VTEMP_PER_C
import dev.listjonas.glut.core.VtempTrack
import dev.listjonas.glut.core.W
import dev.listjonas.glut.counts
import dev.listjonas.glut.data.DriftStore
import dev.listjonas.glut.source.Diagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sqrt

class DriftTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun end() = scope.cancel()

    /** A camera whose sensor warms from cold; drift grows with sensor temperature and time and is not a polynomial. */
    private inner class Sim(val store: DriftStore = DriftStore(null, scope), val vtemp: Boolean = true, val warm: Float = 8f, val sign: Float = 1f) {
        var t = 1_000_000L
        val start = t
        var nuc = t
        var gap = 0
        val diag = Diagnostics { t }
        val tracker = DriftTracker(store, diag, { t }) { it() }
        val scheduler = AutoShutterScheduler(t).apply { config = AutoShutterConfig() }
        private val rnd = Random(3)
        private val noise = FloatArray(1 shl 16) { (rnd.nextGaussian() * 0.07 * COUNTS_PER_K).toFloat() }
        private val columns = FloatArray(W) { (rnd.nextGaussian() * 0.03).toFloat() }
        private val lobe = FloatArray(N) { i -> val dx = (i % W - 200) / 256f; val dy = (i / W - 30) / 192f; exp(-(dx * dx + dy * dy) * 4) - 0.35f }
        private val corner = FloatArray(N) { i -> val dx = (i % W - 128) / 128f; val dy = (i / W - 96) / 96f; val r = (dx * dx + dy * dy) / 2; r * r - 0.16f }
        private val raw = ShortArray(N)
        private var nextV = t
        var scene: (Int, Int, Long) -> Float = { x, y, _ -> if (x in 60..110 && y in 50..120) 35f else if (y > 140) 19f else 22f + x * 0.004f }

        fun sensorC(at: Long) = warm * (1 - exp(-(at - start) / 400_000f))
        /** True drift in °C since the last calibration. */
        fun drift(i: Int): Float {
            val u = sensorC(t) - sensorC(nuc); val w = (t - nuc) / 60_000f
            return sign * (0.5f * u + 0.1f * w + (0.5f * u + 0.05f * w) * corner[i] + (0.25f * u + 0.03f * w) * lobe[i] + (0.1f * u) * columns[i % W])
        }

        fun frame(dt: Long = 40) {
            t += dt
            poll()
            val o = rnd.nextInt(1 shl 16)
            for (i in 0 until N) raw[i] = (counts(scene(i % W, i / W, t).toDouble()) + drift(i) * 64 + noise[(i + o) and 0xFFFF] + 0.5f).toInt().toShort()
            tracker.frame(raw, t, true, gap, "S1", true)
        }

        private fun poll() {
            if (t < nextV) return
            nextV = t + 5000
            if (vtemp) { val v = (7000 + 36 * sensorC(t) + rnd.nextGaussian() * 0.5).toInt(); tracker.vtemp(v); scheduler.onVtemp(v, t) }
        }

        fun calibrate(ok: Boolean = true) {
            tracker.nucStarted()
            t += 800
            if (ok) { nuc = t; scheduler.onNuc(t) }
            tracker.nucDone(ok)
            gap++
            t += 660
        }

        /** rms of what is left of the drift, without and with compensation, in °C. */
        fun left(): Pair<Float, Float> {
            val f = tracker.field
            var a = 0f; var b = 0f
            for (i in 0 until N) { val d = drift(i); val e = d - (f?.get(i) ?: 0f) / 64; a += d * d; b += e * e }
            return sqrt(a / N) to sqrt(b / N)
        }

        /** Runs for `s` seconds with the adaptive shutter. @return rms over time and worst value without and with compensation. */
        fun run(s: Int, change: () -> Unit = {}): FloatArray {
            val end = t + s * 1000L
            var a = 0f; var b = 0f; var n = 0; var wa = 0f; var wb = 0f
            repeat(18) { frame() }
            while (t < end) {
                if (scheduler.due(t + 700)) {
                    repeat(18) { frame() }
                    calibrate(); change()
                    repeat(18) { frame() }
                } else {
                    frame(1000)
                    val (x, y) = left()
                    a += x * x; b += y * y; n++; wa = maxOf(wa, x); wb = maxOf(wb, y)
                }
            }
            return floatArrayOf(sqrt(a / n), sqrt(b / n), wa, wb)
        }

        val model get() = store.get("S1", true)
        fun notes() = model?.memory?.notes?.size ?: 0
    }

    private fun show(what: String, r: FloatArray) = println("DRIFT %s: rms %.3f → %.3f °C, worst %.3f → %.3f °C".format(what, r[0], r[1], r[2], r[3]))

    @Test fun warmUp() {
        val s = Sim()
        val first = s.run(180)
        show("first 3 min of the very first start (learning)", first)
        val rest = s.run(900)
        show("minutes 3 to 18", rest)
        assertEquals(s.diag.text(), DriftState.ACTIVE, s.model!!.state)
        assertTrue(rest[1] < 0.35f * rest[0]); assertTrue(rest[3] < 0.35f)
        println(s.diag.text().substringAfter("calibrations (").substringBefore("\n\n"))
        // Next day: what was learned is there from the first calibration on.
        val again = Sim(s.store)
        val r = again.run(600)
        show("second cold start, first 10 min", r)
        assertTrue(r[1] < 0.35f * r[0])
        val hot = Sim(s.store, warm = 0f).run(900)
        show("warm camera, 15 min", hot)
        assertTrue(hot[1] < 0.6f * hot[0])
    }

    @Test fun withoutSensorTemperature() {
        val s = Sim(vtemp = false)
        s.run(180)
        val r = s.run(600)
        show("no vtemp, minutes 3 to 13", r)
        assertTrue(r[1] < 0.6f * r[0])
    }

    @Test fun scenesThatMoveTeachNothing() {
        val still = Sim().scene
        fun moved(what: String, vararg allowed: DriftVerdict, scene: (Sim) -> (Int, Int, Long) -> Float) {
            val s = Sim()
            s.scene = scene(s)
            val r = s.run(420)
            println("DRIFT moving, $what: ${s.tracker.last.value}, learned ${s.notes()}")
            assertEquals(what, 0, s.notes())
            assertTrue("$what ${s.tracker.last.value}", s.tracker.last.value in allowed)
            assertEquals(r[0], r[1], 0f)
        }
        moved("shifted by 0.4 px", DriftVerdict.SHIFT, DriftVerdict.STRUCTURE) { s -> { x, y, _ ->
            val u = x + 0.4f * s.gap; 25f + 3f * kotlin.math.sin(u * 0.2f) * kotlin.math.sin(y * 0.17f) } }
        moved("another view after each calibration", DriftVerdict.STRUCTURE, DriftVerdict.SHIFT) { s -> { x, y, t -> still((x + 37 * s.gap) % W, (y + 11 * s.gap) % H, t) } }
        moved("a hand passes", DriftVerdict.MOTION) { _ -> { x, y, t -> if (hypot(x - (t / 40 % 256).toFloat(), y - 90f) < 20) 33f else still(x, y, t) } }
        moved("a blurred warm spot somewhere else each time", DriftVerdict.STRUCTURE, DriftVerdict.SHIFT, DriftVerdict.IMPLAUSIBLE) { s -> { x, y, _ ->
            val d = hypot(x - 60f - 47 * (s.gap % 4), y - 90f); 22f + 8f * exp(-d * d / 512) } }
    }

    @Test fun wrongModelSwitchesItselfOff() {
        val s = Sim()
        s.run(420)
        assertEquals(DriftState.ACTIVE, s.model!!.state)
        // From now on the sensor drifts the other way.
        val o = Sim(s.store, sign = -1f)
        var checks = 0
        val used = ArrayList<Boolean>()
        val states = ArrayList<DriftState>()
        val r = o.run(900) { checks++; used += o.tracker.field != null; states += o.model!!.state }
        println("DRIFT wrong model: $states, ${o.model!!.state}")
        show("wrong model, 15 min including the time until it is noticed", r)
        val off = states.indexOf(DriftState.OFF)
        assertTrue("$states", off in 0..2)
        assertEquals("learned again", DriftState.ACTIVE, o.model!!.state)
        val later = o.run(300)
        assertTrue(later[1] <= later[0])
    }

    @Test fun rulesOfTheModel() {
        fun note(dt: Float, dv: Float?, k: Float, wrong: Float = 0f) = DriftNote(dt, dv, List(Surface.TERMS) { if (it == 0) k * (dv ?: dt) + wrong else if (it == 4) 0.3f * k * (dv ?: dt) else 0f })
        var m = DriftModel()
        m = m.learn(note(30f, 30f, 1f)); assertNull(m.predict(30f, 30f)); assertEquals(DriftState.LEARNING, m.state)
        m = m.learn(note(32f, 26f, 1f)); assertNull(m.predict(30f, 30f))
        m = m.learn(note(35f, 28f, 1f)); assertEquals(DriftState.ACTIVE, m.state)
        assertEquals(30f, m.predict(30f, 30f)!![0], 2f)
        assertEquals("never far beyond what was seen", m.predict(1e6f, 45f)!![0], m.predict(1e7f, 4500f)!![0], 0.01f)
        assertTrue("limit", abs(DriftModel(DriftMemory(m.memory.notes.map { DriftNote(it.dt, it.dv, it.c.map { c -> c * 10 }) })).predict(30f, 30f)!![0]) <= DriftModel.OFFSET_LIMIT)
        // One calibration with something else in view: pause, then on again, and the model stays what it was.
        val out = m.learn(note(30f, 30f, 1f, wrong = -150f))
        assertNull(out.predict(30f, 30f)); assertEquals(DriftState.OFF, out.state)
        val back = out.learn(note(31f, 29f, 1f))
        assertEquals(30f, back.predict(30f, 30f)!![0], 2f)
        // Random differences never become a model.
        val r = Random(5)
        var x = DriftModel()
        repeat(12) { x = x.learn(DriftNote(30f + it, 20f + it, List(Surface.TERMS) { (r.nextGaussian() * 15).toFloat() })); assertNull(x.predict(30f, 25f)) }
        assertEquals(DriftState.UNSURE, x.state)
        // Old experience with other conditions is not pushed out.
        var k = m
        repeat(60) { k = k.learn(note(180f + it % 3, (it % 2).toFloat(), 1f)) }
        assertEquals(30f, k.predict(30f, 30f)!![0], 3f)
        // Switched off after two wrong ones in a row, used again after three right ones at the earliest.
        var w = m
        repeat(2) { w = w.learn(note(30f, 30f, -1f)) }
        assertTrue(w.memory.off)
        var n = 0
        while (w.memory.off && n < 20) { assertNull(w.predict(30f, 30f)); w = w.learn(note(30f + n, 30f + n % 3, -1f)); n++ }
        assertTrue("$n", n in 3..6)
        assertEquals(-30f, w.predict(30f, 30f)!![0], 2f)
    }

    @Test fun failedAndUnusualCalibrations() {
        val s = Sim()
        s.run(420)
        val n = s.notes()
        repeat(35) { s.frame(1000) }
        val before = s.tracker.field!!.copyOf()
        s.calibrate(ok = false)
        repeat(20) { s.frame() }
        assertEquals("nothing learned", n, s.notes())
        s.frame(1000)
        assertTrue("the drift goes on", s.tracker.field!![0] - before[0] > -1f)
        // a second one directly after the first
        s.calibrate(); assertEquals(n, s.notes())
        repeat(20) { s.frame() }
        val m = s.notes()
        assertTrue("zero after a calibration", s.tracker.field?.maxOf { abs(it) } ?: 0f < 3f)
        s.calibrate(); repeat(20) { s.frame() }
        assertEquals(DriftVerdict.SHORT, s.tracker.last.value); assertEquals(m, s.notes())
        // protection: the pictures from behind the closed shutter are worthless
        repeat(30) { s.frame(1000) }
        s.tracker.shutterClosed(true); repeat(20) { s.frame() }
        s.calibrate(); repeat(20) { s.frame() }
        assertEquals(DriftVerdict.BLOCKED, s.tracker.last.value); assertEquals(m, s.notes())
        s.tracker.shutterClosed(false)
        // off: nothing is subtracted
        s.tracker.frame(ShortArray(N) { 19000 }, s.t + 2000, true, s.gap, "S1", false)
        assertNull(s.tracker.field)
        s.tracker.reset()
        assertNull(s.tracker.field)
    }

    @Test fun persistsPerCamera() {
        val f = File(tmp.root, "drift.json")
        fun open() = DriftStore(f, scope)
        fun wait(what: String, c: () -> Boolean) { val e = System.currentTimeMillis() + 5000; while (!c()) { assertTrue(what, System.currentTimeMillis() < e); Thread.sleep(5) } }
        val a = open()
        val c = List(Surface.TERMS) { it.toFloat() }
        repeat(3) { i -> a.update("S1", true) { it.learn(DriftNote(30f + i, 30f + i, c.map { v -> v * (30 + i) / 30 })) } }
        a.update("S1", false) { it.learn(DriftNote(30f, null, c)) }
        a.update("S2", true) { it.learn(DriftNote(30f, 1f, c)) }
        wait("written") { f.exists() && f.readText().contains("S2|high") }
        val b = open()
        wait("read") { b.models.value.size == 3 }
        assertNotNull(b.get("S1", true)!!.predict(30f, 30f)); assertNull(b.get("S3", true))
        b.reset("S1")
        assertEquals(setOf("S2|high"), b.models.value.keys)
        b.reset()
        wait("empty") { f.readText() == "{}" }
        f.writeText("broken")
        val d = open()
        wait("moved aside") { File(f.path + ".bad").exists() }
        assertTrue(d.models.value.isEmpty())
    }

    @Test fun surfaces() {
        val r = Random(1)
        val c = FloatArray(Surface.TERMS) { (r.nextGaussian() * 10).toFloat() }
        val out = FloatArray(N)
        Surface.render(c, out)
        val back = Surface.fit(Surface.blocks(out))
        for (k in c.indices) assertEquals("$k", c[k], back[k], 0.4f)
        assertEquals(sqrt(out.fold(0.0) { a, v -> a + v * v } / N), Surface.rms(c).toDouble(), 1.0)
        c[0] = 500f; c[1] = 500f
        Surface.render(c, out, 96f, 64f)
        assertTrue(out.all { it in 32f..160f })
    }

    @Test fun sensorTemperature() {
        val v = VtempTrack()
        assertNull(v.value(0)); assertNull(v.slope(0))
        val r = Random(2)
        for (i in 0..11) v.add(i * 5000L, (7000 + i * 5 * 0.6 + r.nextGaussian() * 0.7).toInt())
        assertEquals(0.6f, v.slope(55_000)!!, 0.05f)
        assertEquals(7034.5f, v.value(57_000)!!, 1.5f)
        assertNull("read fails", v.value(80_000)); assertNull(v.slope(80_000))
        assertEquals(36f, VTEMP_PER_C, 0f)
    }
}
