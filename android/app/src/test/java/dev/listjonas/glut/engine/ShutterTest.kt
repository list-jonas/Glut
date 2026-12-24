package dev.listjonas.glut.engine

import dev.listjonas.glut.core.AutoShutterConfig
import dev.listjonas.glut.data.FlatStore
import dev.listjonas.glut.data.SettingsStore
import dev.listjonas.glut.source.CameraControl
import dev.listjonas.glut.source.Diagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.exp

/** Who calibrates when: the camera with adapted registers or the app, never both, and what goes before it. */
class ShutterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val time = AtomicLong(1_000_000)
    private val diag = Diagnostics { time.get() }
    private val store by lazy { SettingsStore(tmp.newFile("x.json").apply { writeText("{}") }, scope).also { runBlocking { it.loaded.await() } } }
    private val engine by lazy { Engine(store, FlatStore(tmp.newFolder("flat"), scope), diag, scope) { time.get() } }
    private val shutter by lazy { Shutter(store, engine, diag, scope) { time.get() } }

    /** Answers at once. `own`: it accepts the schedule and then runs it as told. */
    private inner class Camera(val own: Boolean, val warm: Float) : CameraControl {
        val start = time.get()
        val nucs = ArrayList<Long>()
        val orders = ArrayList<AutoShutterConfig>()
        var closed = false
        private fun s() = (time.get() - start) / 1000f
        @Synchronized override fun nuc(done: (Boolean) -> Unit) { nucs += time.get(); done(true) }
        override fun setGain(high: Boolean, done: (Boolean) -> Unit) = done(true)
        @Synchronized override fun setAutoShutter(c: AutoShutterConfig, done: (Boolean) -> Unit) { orders += c; done(own) }
        override fun setShutterClosed(closed: Boolean, done: (Boolean) -> Unit) { this.closed = closed; done(true) }
        override fun readVtemp(done: (Int?) -> Unit) = done((7000 + 36 * warm * (1 - exp(-s() / 400))).toInt())
    }

    @After fun end() = scope.cancel()

    private fun attach(own: Boolean, warm: Float = 8f): Camera {
        shutter; Thread.sleep(100) // its own collectors have started
        return Camera(own, warm).also { shutter.attach(it) }
    }
    private fun run(s: Int, each: () -> Unit = {}) = repeat(s) { time.addAndGet(1000); each(); shutter.tick() }
    private fun gaps(l: List<Long>) = l.zipWithNext { a, b -> ((b - a) / 1000).toInt() }

    @Test fun appSchedule() {
        val c = attach(own = false)
        run(2400)
        val g = gaps(c.nucs)
        println("DRIFT app schedule, seconds between calibrations: $g")
        assertTrue("$g", g.take(3).all { it in 30..36 })
        assertTrue("$g", g.last() in 178..182)
        assertTrue("$g", g.all { it >= 30 })
        assertEquals("the camera is asked once", 1, c.orders.size)
    }

    @Test fun cameraSchedule() {
        val c = attach(own = true)
        val first = c.nucs.size // after setting the gain
        var last = time.get()
        val own = ArrayList<Long>()
        run(2400) {
            // the camera calibrates on its own; the app sees held pictures
            if (time.get() - last >= c.orders.last().maxS * 1000L) {
                last = time.get(); own += last
                engine.offer(ShortArray(dev.listjonas.glut.core.N), last, dev.listjonas.glut.source.FrameSink.CALIBRATING)
                Thread.sleep(3); engine.paused(); Thread.sleep(3)
            }
        }
        val g = gaps(own)
        println("DRIFT camera schedule, seconds: $g, registers: ${c.orders.map { it.maxS }}")
        assertEquals("the app never calibrates as well", first, c.nucs.size)
        assertEquals(30, c.orders.first().maxS)
        assertEquals(180, c.orders.last().maxS)
        assertTrue("${c.orders.size}", c.orders.size in 3..12)
        assertTrue(c.orders.all { it.on && it.minS == 30 && it.maxS in 30..180 })
        assertTrue("$g", g.take(3).all { it <= 40 } && g.last() == 180)
    }

    @Test fun recordingAutoOffAndProtectionComeFirst() {
        for (own in listOf(false, true)) {
            val c = attach(own)
            var n = c.nucs.size
            shutter.setSuspended("video", true)
            assertFalse(c.orders.last().on)
            val o = c.orders.size
            run(400)
            assertEquals("video, own=$own", n, c.nucs.size); assertEquals("registers stay off", o, c.orders.size)
            shutter.setSuspended("video", false)
            assertTrue(c.orders.last().on)
            run(3); if (!own) assertEquals(n + 1, c.nucs.size)
            shutter.setClosed(true)
            n = c.nucs.size; val p = c.orders.size
            run(400)
            assertEquals("protection, own=$own", n, c.nucs.size); assertEquals(p, c.orders.size); assertTrue(c.closed)
            shutter.setClosed(false)
            store.update { it.copy(autoShutter = it.autoShutter.copy(on = false)) }
            Thread.sleep(200)
            assertFalse(c.orders.last().on)
            n = c.nucs.size
            run(400)
            assertEquals("auto off, own=$own", n, c.nucs.size); assertFalse(c.orders.last().on)
            shutter.nuc()
            assertEquals("by hand", n + 1, c.nucs.size)
            store.update { it.copy(autoShutter = it.autoShutter.copy(on = true)) }
            Thread.sleep(200)
            shutter.detach()
        }
    }
}
