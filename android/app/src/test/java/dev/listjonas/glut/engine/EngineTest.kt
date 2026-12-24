package dev.listjonas.glut.engine

import dev.listjonas.glut.Sensor
import dev.listjonas.glut.at
import dev.listjonas.glut.core.FlatField
import dev.listjonas.glut.core.FlatFields
import dev.listjonas.glut.core.GlutMeta
import dev.listjonas.glut.core.H
import dev.listjonas.glut.core.KELVIN
import dev.listjonas.glut.core.N
import dev.listjonas.glut.core.Tool
import dev.listjonas.glut.core.ToolType
import dev.listjonas.glut.core.W
import dev.listjonas.glut.counts
import dev.listjonas.glut.data.AlarmSide
import dev.listjonas.glut.data.Alarms
import dev.listjonas.glut.data.EnvProfile
import dev.listjonas.glut.data.DriftStore
import dev.listjonas.glut.data.FlatStore
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.data.SettingsStore
import dev.listjonas.glut.data.TempCorrection
import dev.listjonas.glut.frame
import dev.listjonas.glut.source.Diagnostics
import dev.listjonas.glut.source.FrameSink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class EngineTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val time = AtomicLong(1000)
    private val diag = Diagnostics()
    private val store by lazy { SettingsStore(tmp.newFile("x.json").apply { writeText("{}") }, scope).also { runBlocking { it.loaded.await() } } }
    private val flats by lazy { FlatStore(tmp.newFolder("flat"), scope) }
    private val drifts by lazy { DriftStore(null, scope) }
    private val taps = AtomicInteger()
    private val engine by lazy {
        Engine(store, flats, diag, scope, drifts) { time.get() }.also { e -> e.serial = { serial }; e.rawTap = { _, _ -> taps.incrementAndGet() } }
    }
    @Volatile private var serial = "S1"

    @After fun end() {
        scope.cancel()
        assertTrue(diag.lines().joinToString("\n"), diag.lines().none { it.contains("engine:") })
    }

    private fun waitFor(what: String, f: () -> Boolean) {
        val end = System.currentTimeMillis() + 5000
        while (!f()) { if (System.currentTimeMillis() > end) fail(what); Thread.sleep(2) }
    }

    /** Sends a frame 100 ms after the last one and waits until it has been looked at. */
    private fun send(f: ShortArray, low: Boolean = false, stepMs: Long = 100) {
        val n = taps.get()
        time.addAndGet(stepMs)
        engine.offer(f, time.get(), if (low) FrameSink.LOW_GAIN else 0)
        waitFor("frame") { taps.get() > n }
        // The very first one runs in a cold machine.
        val end = System.currentTimeMillis() + 500
        while (engine.live.value == null && System.currentTimeMillis() < end) Thread.sleep(2)
        Thread.sleep(15)
    }

    private fun flat(c: Double) = frame { _, _ -> c }
    private fun spot(c: Double, base: Double = 25.0) = frame { x, y -> if (x in 100..110 && y in 60..70) c else base }
    private fun plain(f: (Settings) -> Settings = { it }) = store.update { f(it.copy(denoise = 0, profiles = listOf(EnvProfile("e", emissivity = 1f, distance = 0.25f)))) }
    private val live get() = engine.live.value!!
    private fun again() { val c = CountDownLatch(1); engine.onDisplay = { c.countDown() }; engine.markDirty(); assertTrue(c.await(5, TimeUnit.SECONDS)); engine.onDisplay = null }

    @Test fun measures() {
        plain()
        send(spot(60.0))
        assertEquals(25f, live.centre, 0.02f); assertEquals(60f, live.hot, 0.02f); assertEquals(25f, live.cold, 0.02f)
        assertTrue(live.hotIndex % W in 100..110)
        assertTrue(live.highGain)
    }

    @Test fun shownExtremeIsTheRealOne() {
        plain()
        send(frame { x, y -> if (x == 50 && y == 50) 60.0 else if (x == 200 && y == 100) 59.9 else 25.0 })
        send(frame { x, y -> if (x == 50 && y == 50) 60.0 else if (x == 200 && y == 100) 60.25 else 25.0 })
        assertEquals("value", 60.25f, live.hot, 0.02f)
        assertEquals("marker stays", at(50, 50), live.hotIndex)
    }

    @Test fun reprocessingDoesNotFilterAgain() = runBlocking {
        plain { it.copy(denoise = 3) }
        val r = Random(1)
        fun noisy() = ShortArray(N) { (19000 + r.nextGaussian() * 5).toInt().toShort() }
        send(noisy()); send(noisy()); send(noisy())
        val a = engine.snapshot().counts
        repeat(20) { again() }
        assertArrayEquals(a, engine.snapshot().counts)
    }

    @Test fun alarmsAndBurnProtectionStayAwakeWhileFrozen() {
        plain { it.copy(alarms = Alarms(AlarmSide(true, 80f)), burn = it.burn.copy(threshold = 200f)) }
        send(flat(25.0))
        engine.setFrozen(true)
        send(spot(90.0))
        waitFor("alarm") { live.alarmHigh }
        assertEquals("the picture stays", 25f, live.hot, 0.02f)
        send(flat(25.0))
        waitFor("alarm ends") { !live.alarmHigh }
        repeat(29) { send(spot(300.0)) }
        assertFalse(engine.burning.value)
        repeat(3) { send(spot(300.0)) }
        assertTrue(engine.burning.value)
        engine.burnHandled()
        send(flat(25.0))
        assertFalse(engine.burning.value)
    }

    @Test fun repeatedPicturesNeverCountAsNewOnes() {
        plain { it.copy(burn = it.burn.copy(threshold = 200f)) }
        val stats = AtomicInteger()
        engine.onRangeStats = { _, _, _ -> stats.incrementAndGet() }
        send(spot(300.0))
        assertEquals(1, stats.get())
        repeat(50) { time.addAndGet(100); again() }
        assertFalse(engine.burning.value)
        assertEquals(1, stats.get())
    }

    @Test fun rangeStatsAreApparent() {
        plain { it.copy(profiles = listOf(EnvProfile("e", emissivity = 0.3f)), correction = TempCorrection(1.2f, 10f)) }
        var above = -1f; var max = 0f; var high = false
        engine.onRangeStats = { a, m, h -> above = a; max = m; high = h }
        send(spot(100.0))
        assertTrue("corrected ${live.hot}", live.hot > 150f)
        assertEquals(0f, above, 0f); assertEquals(100f, max, 0.02f); assertTrue(high)
        assertEquals("the sensor is inside its range", "", live.prefix.hot)
        send(spot(130.0))
        assertEquals(121f / N, above, 1e-6f)
        assertEquals(">", live.prefix.hot); assertEquals("", live.prefix.centre)
        // same scene in low gain: the 25 °C are fine, and so are the 130 °C
        send(spot(130.0), low = true)
        assertFalse(high)
        assertEquals("", live.prefix.hot)
        send(spot(130.0, 10.0), low = true)
        assertEquals(listOf("<", "<"), listOf(live.prefix.cold, live.prefix.centre))
        waitFor("range") { live.prefix.lo == "<" }
    }

    @Test fun clippedSensorTriggersBurnProtection() {
        plain()
        val r = Random(2)
        val f = spot(143.0).also { for (i in it.indices) if (it[i] < counts(100).toInt()) it[i] = (it[i] + r.nextGaussian() * 5).toInt().toShort() }
        repeat(32) { send(f) }
        assertTrue(engine.burning.value)
        engine.reset()
        assertFalse(engine.burning.value)
        repeat(20) { send(f, low = true) } // 143 °C is nothing special in the wide range
        assertFalse(engine.burning.value)
    }

    @Test fun alarmWithoutItsToolRests() {
        val t = Tool("t", ToolType.SPOT, listOf(listOf(105f / W, 65f / H)))
        plain { it.copy(pro = true, tools = listOf(t), alarms = Alarms(AlarmSide(true, 80f), target = "t")) }
        send(spot(90.0))
        assertTrue(live.alarmHigh)
        store.update { it.copy(pro = false) }
        send(spot(90.0)); send(spot(90.0))
        assertFalse("simple mode", live.alarmHigh)
        store.update { it.copy(pro = true, tools = listOf(t.copy(points = listOf(listOf(0.9f, 0.9f))))) }
        send(spot(90.0)); send(spot(90.0))
        assertFalse("the tool looks elsewhere", live.alarmHigh)
        store.update { it.copy(tools = emptyList()) }
        send(spot(90.0)); send(spot(90.0))
        assertFalse(live.alarmHigh)
        store.update { it.copy(alarms = it.alarms.copy(target = null)) }
        send(spot(90.0)); send(spot(90.0))
        assertTrue(live.alarmHigh)
    }

    @Test fun lowAlarmAndToolEmissivity() {
        plain { it.copy(alarms = Alarms(low = AlarmSide(true, 10f))) }
        send(spot(5.0)); send(spot(5.0))
        assertTrue(live.alarmLow)
        send(spot(12.0)); send(spot(12.0))
        assertFalse(live.alarmLow)
        // through its own emissivity the tool reads much more than the picture
        val t = Tool("t", ToolType.SPOT, listOf(listOf(105f / W, 65f / H)), 0.3f)
        store.update { it.copy(pro = true, tools = listOf(t), alarms = Alarms(AlarmSide(true, 120f), target = "t")) }
        send(spot(80.0)); send(spot(80.0))
        assertTrue("${live.tools[0].max}", live.tools[0].max > 120f && live.hot < 81f && live.alarmHigh)
    }

    @Test fun frozenPictureKeepsItsGain() {
        plain()
        send(spot(60.0))
        engine.setFrozen(true)
        send(flat(30.0), low = true)
        again()
        assertTrue(live.highGain); assertEquals(60f, live.hot, 0.02f)
        assertFalse(engine.highGain)
        engine.setFrozen(false)
        send(flat(30.0), low = true)
        assertFalse(live.highGain); assertEquals(30f, live.hot, 0.02f)
    }

    @Test fun gainChangeForgetsTheFilterMemory() {
        plain { it.copy(denoise = 3) }
        repeat(3) { send(flat(30.0)) }
        send(flat(30.3), low = true)
        assertEquals(30.3f, live.hot, 0.02f)
    }

    @Test fun profileOfAnotherCameraIsNeverApplied() {
        val even = Sensor()
        fun profile(id: String, serial: String, high: Boolean) = FlatField(id, id, 1, high, 0, serial, FloatArray(N) { 640f }, FloatArray(N), 0f)
        plain()
        for (f in listOf(profile("ok", "S1", true), profile("foreign", "S2", true), profile("low", "S1", false))) flats.save(f)
        fun use(id: String) { store.update { it.copy(flat = it.flat.withActive("S1", true, id)) }; send(flat(40.0)); send(flat(40.0)) }
        use("ok"); assertEquals(30f, live.hot, 0.02f)
        use("foreign"); assertEquals(40f, live.hot, 0.02f)
        use("low"); assertEquals(40f, live.hot, 0.02f)
        use("ok"); engine.bypassFlat = true; again(); assertEquals(40f, live.hot, 0.02f)
        engine.bypassFlat = false
        serial = ""
        send(flat(40.0)); assertEquals("camera unknown", 40f, live.hot, 0.02f)
        assertNotNull(even)
    }

    @Test fun learnedDriftLeavesReadingsPictureAndSavedCounts() = runBlocking {
        plain()
        // 0.5 °C per minute and more in one corner, from three calibrations
        for (i in 0..2) drifts.update("S1", true) { it.learn(dev.listjonas.glut.core.DriftNote(60f + i, null, List(15) { k -> if (k == 0) 32f * (60 + i) / 60 else if (k == 1) 8f * (60 + i) / 60 else 0f })) }
        fun nuc() { engine.offer(flat(30.0), time.addAndGet(100), FrameSink.CALIBRATING) }
        send(flat(30.0)); nuc()
        send(flat(30.0))
        assertEquals("zero right after a calibration", 30f, live.centre, 0.02f)
        send(flat(30.5), stepMs = 60_000)
        assertEquals(30f, live.centre, 0.05f)
        val c = engine.snapshot().counts
        assertEquals(30.0, c[at(128, 96)] / 64.0 - KELVIN, 0.05)
        assertTrue("map", abs(c[at(5, 96)] - c[at(250, 96)]) > 20)
        engine.setFrozen(true)
        send(flat(31.0), stepMs = 60_000); again()
        assertEquals("a frozen picture keeps its own drift", 30f, live.centre, 0.05f)
        engine.setFrozen(false)
        send(flat(31.0)); assertEquals(30.1f, live.centre, 0.15f)
        store.update { it.copy(driftCompensation = false) }
        send(flat(31.0)); send(flat(31.0)); assertEquals("off", 31f, live.centre, 0.02f)
        store.update { it.copy(driftCompensation = true) }
        serial = "S2"
        send(flat(31.0), stepMs = 2000); assertEquals("another camera", 31f, live.centre, 0.02f)
        serial = "S1"
        send(flat(31.0), stepMs = 2000); assertTrue(live.centre < 30.4f)
        nuc(); send(flat(30.0))
        assertEquals(30f, live.centre, 0.02f)
        send(flat(30.5), stepMs = 60_000)
        engine.correctShading = false; engine.reset()
        send(flat(30.5)); assertEquals("files are left alone", 30.5f, live.centre, 0.02f)
    }

    @Test fun smallObjectsSurviveAndDefectsAreRepaired() {
        val dead = mapOf(at(30, 30) to 90.0)
        val s = Sensor(1, dead)
        plain()
        flats.save(FlatFields.build("f", "f", 1, true, 0, "S1", s.mean { _, _ -> 24.0 }, s.mean { _, _ -> 24.0 }))
        store.update { it.copy(flat = it.flat.withActive("S1", true, "f")) }
        val scene = { x: Int, y: Int -> if (x in 150..151 && y in 90..91 || x == 60) 45.0 else 24.0 }
        send(s.frame(scene)); send(s.frame(scene))
        assertEquals(45f, live.hot, 1f)
        assertTrue(live.hotIndex != at(30, 30))
        store.update { it.copy(flat = it.flat.copy(deadPixels = false)) }
        send(s.frame(scene)); send(s.frame(scene))
        runBlocking { val c = engine.snapshot().counts; assertEquals(24.0, c[at(30, 30)] / 64.0 - KELVIN, 1.5) } // the offset still hides it
    }

    @Test fun resetClearsThePictureAndAsksForARedraw() = runBlocking {
        plain { it.copy(alarms = Alarms(AlarmSide(true, 50f))) }
        send(spot(90.0))
        assertTrue(live.alarmHigh)
        engine.setFrozen(true)
        val c = CountDownLatch(1)
        engine.onDisplay = { c.countDown() }
        engine.reset()
        assertEquals(0L, c.count)
        assertNull(engine.live.value); assertNull(engine.slow.value)
        assertFalse(engine.frozen.value)
        assertNull("a frame that was not drawn yet", engine.display.take())
        engine.markDirty()
        Thread.sleep(50)
        assertNull(engine.live.value)
        send(flat(48.5.plus(1.0)))
        assertFalse("49.5 °C is only an alarm through the old hysteresis", live.alarmHigh)
    }

    @Test fun nothingOldIsPublishedAfterAReset() {
        plain()
        repeat(40) {
            send(spot(60.0), stepMs = 100)
            engine.offer(spot(60.0), time.addAndGet(100), 0)
            if (it % 2 == 0) Thread.sleep(1)
            engine.reset()
            Thread.sleep(10)
            assertNull(engine.live.value)
            assertNull(engine.display.take())
        }
    }

    private suspend fun fails(f: suspend () -> Any?) {
        val t = System.currentTimeMillis()
        try { f(); fail("no exception") } catch (_: IllegalStateException) { }
        assertTrue(System.currentTimeMillis() - t < 1500)
    }

    @Test fun snapshots() = runBlocking {
        plain()
        val t = System.currentTimeMillis()
        fails { engine.snapshot() }; fails { engine.thumbnail() }
        assertTrue("at once", System.currentTimeMillis() - t < 300)
        send(spot(60.0))
        val s = engine.snapshot()
        assertEquals(counts(60).toInt().toFloat(), s.counts[at(105, 65)].toFloat(), 1f)
        assertEquals(2 * N, s.display.size)
        assertEquals((60f - s.lo) / (s.hi - s.lo), s.display[2 * at(105, 65) + 1], 0.01f)
        val th = engine.thumbnail()
        assertEquals(Engine.THUMB_W * Engine.THUMB_H, th.size)
        assertTrue(th.all { it in 0f..1f })
        // blocked processing, then a reset
        val hold = CountDownLatch(1)
        engine.rawTap = { _, _ -> hold.await(3, TimeUnit.SECONDS) }
        engine.offer(spot(60.0), time.addAndGet(100), 0)
        Thread.sleep(30)
        val a = scope.async { runCatching { engine.snapshot() } }
        val b = scope.async { runCatching { engine.thumbnail() } }
        Thread.sleep(100)
        engine.reset()
        assertTrue(a.await().exceptionOrNull() is IllegalStateException)
        assertTrue(b.await().exceptionOrNull() is IllegalStateException)
        hold.countDown()
        // blocked for longer than a second
        val taken = AtomicInteger()
        engine.rawTap = { _, _ -> if (taken.incrementAndGet() > 1) Thread.sleep(1600) }
        engine.offer(spot(60.0), time.addAndGet(100), 0)
        waitFor("picture") { engine.live.value != null }
        engine.offer(spot(60.0), time.addAndGet(100), 0)
        Thread.sleep(30)
        fails { engine.snapshot() }
    }

    /** Previews must not cost the live picture anything: they come along with a frame that is processed anyway. */
    @Test fun thumbnailsDoNotCauseExtraWork() = runBlocking {
        plain()
        send(spot(60.0))
        val shown = AtomicInteger()
        engine.onDisplay = { shown.incrementAndGet() }
        val a = scope.async { engine.thumbnail() }
        Thread.sleep(60)
        assertEquals("waits for a frame", 0, shown.get())
        val before = engine.live.value
        time.addAndGet(20) // too early for new values
        engine.offer(spot(60.0), time.get(), 0)
        assertEquals(1f, a.await().max(), 0.2f)
        assertEquals(1, shown.get())
        assertTrue("no complete snapshot for it", engine.live.value === before)
        // no new frames: at once when frozen, a moment later while the shutter is closed
        engine.setFrozen(true)
        val t = System.currentTimeMillis()
        engine.thumbnail()
        assertTrue(System.currentTimeMillis() - t < 250)
        engine.setFrozen(false)
        engine.thumbnail()
        assertEquals(3, shown.get())
    }

    @Test fun limitedRateStillLooksAtEveryFrame() = runBlocking {
        plain { it.copy(frameRate = 5, alarms = Alarms(AlarmSide(true, 80f)), burn = it.burn.copy(threshold = 200f)) }
        engine.rawTap = null
        val shown = AtomicInteger()
        engine.onDisplay = { shown.incrementAndGet() }
        fun offer(f: ShortArray) { time.addAndGet(40); engine.offer(f, time.get(), 0); Thread.sleep(12) }
        repeat(50) { offer(flat(25.0)) }
        assertEquals(10f, shown.get().toFloat(), 1f)
        assertEquals(5f, diag.shown, 0.3f)
        assertEquals("the camera itself", 25f, diag.fps, 1f)
        // find a place where the next frame is not due
        var n = shown.get(); while (shown.get() == n) offer(flat(25.0))
        offer(spot(90.0))
        waitFor("alarm from a skipped frame") { live.alarmHigh }
        repeat(76) { offer(spot(300.0)) }
        assertTrue("burn protection", engine.burning.value)
        // a photo does not wait for the slow rhythm
        n = shown.get(); while (shown.get() == n) offer(flat(30.0))
        val p = scope.async { engine.snapshot() }
        Thread.sleep(40)
        offer(flat(33.0))
        assertEquals(33.0, p.await().counts[5] / 64.0 - KELVIN, 0.1)
    }

    @Test fun trendSurvivesInterruptions() {
        plain()
        repeat(5) { send(flat(30.0), stepMs = 1000) }
        engine.reset()
        serial = "" // known a moment later
        time.addAndGet(20_000)
        repeat(3) { send(flat(31.0), stepMs = 1000) }
        serial = "S1"
        repeat(3) { send(flat(32.0), stepMs = 1000) }
        val v = engine.trend.last("centre", 100)
        assertEquals(12, v.size)
        assertEquals(1, v.count { it.isNaN() }); assertTrue(v[5].isNaN())
        // another camera: only its own samples stay
        engine.reset()
        serial = ""
        repeat(2) { send(flat(40.0), stepMs = 1000) }
        serial = "S2"
        repeat(2) { send(flat(41.0), stepMs = 1000) }
        assertArrayEquals(floatArrayOf(40f, 40f, 41f, 41f), engine.trend.last("centre", 100), 0.02f)
        // a file made with the same camera is still something else
        engine.reset()
        engine.correctShading = false
        send(flat(50.0), stepMs = 1000)
        assertArrayEquals(floatArrayOf(50f), engine.trend.last("centre", 100), 0.02f)
    }

    @Test fun trendCsv() {
        val t = Trend()
        fun live(c: Float) = Live(c, c + 1, 0, Float.NaN, 0, 0f, 0f, 1f, true,
            listOf(dev.listjonas.glut.core.ToolReading(Tool("a", ToolType.SPOT, listOf(listOf(0f, 0f))), 1f, 3f, 2f, 0, 0)), null, false, false, 0f, null, null)
        t.add(1000, live(20f)); t.add(2000, live(21.5f)); t.add(9000, live(22f))
        assertEquals("\uFEFF\"s\";\"C\";\"H\";\"K\";\"A avg\";\"A min\";\"A max\"\r\n0;20,00;21,00;;2,00;1,00;3,00\r\n1;21,50;22,50;;2,00;1,00;3,00\r\n2;;;;;;\r\n8;22,00;23,00;;2,00;1,00;3,00\r\n",
            t.csv({ mapOf("centre" to "C", "hot" to "H", "cold" to "K")[it] ?: "A" }, "s", dev.listjonas.glut.core.Csv(true)))
        // English numbers, another unit, and a tool that has been deleted
        assertEquals("\uFEFF\"s\",\"C\"\r\n0,68.00\r\n1,70.70\r\n2,\r\n8,71.60\r\n",
            t.csv({ if (it == "centre") "C" else null }, "s", dev.listjonas.glut.core.Csv(false)) { it * 1.8f + 32 })
        // More than two hours: the oldest go, and formatting does not block the processing thread.
        repeat(Trend.CAP + 10) { t.add(10_000 + it * 1000L, live(it.toFloat())) }
        assertEquals(Trend.CAP, t.last("centre", Int.MAX_VALUE).size)
        assertEquals((Trend.CAP + 9).toFloat(), t.last("centre", 1)[0], 0f)
        val inside = CountDownLatch(1); val release = CountDownLatch(1)
        val w = kotlin.concurrent.thread { t.csv({ inside.countDown(); release.await(); it }, "s") }
        inside.await()
        val adder = kotlin.concurrent.thread { t.add(99_000_000, live(1f)) }
        adder.join(2000)
        assertFalse(adder.isAlive)
        release.countDown(); w.join()
    }

    @Test fun undefinedPixelsDoNotSpoilTheRange() {
        plain { it.copy(profiles = listOf(EnvProfile("e", emissivity = 0.5f, reflectedC = 60f))) }
        send(frame { x, _ -> if (x < 50) -40.0 else 40.0 + x * 0.02 })
        assertTrue("${live.lo}", live.lo > -60f)
        runBlocking {
            val d = engine.snapshot().display
            assertEquals(dev.listjonas.glut.core.ToneMapper.UNDEFINED, d[1], 0f)
        }
        assertEquals("", live.prefix.cold)
    }

    @Test fun savedPicture() {
        val s = Still(spot(130.0))
        val l = s.process(GlutMeta(tools = listOf(Tool("a", ToolType.RECT, listOf(listOf(0f, 0f), listOf(1f, 1f))))))
        assertEquals(130f, l.hot, 0.02f); assertEquals(25f, l.centre, 0.02f)
        assertEquals(listOf(">", "", "", ">", ""), listOf(l.prefix.hot, l.prefix.cold, l.prefix.centre, l.tools[0].maxPrefix, l.tools[0].minPrefix))
        assertEquals("", s.process(GlutMeta(gain = "low")).prefix.hot)
        assertEquals("<", Still(flat(10.0)).process(GlutMeta(gain = "low")).prefix.lo)
        assertTrue(Still(flat(-200.0)).process(GlutMeta(environment = GlutMeta.Env(0.1f))).hot.isNaN())
    }

    /** The budget is 6 ms on a phone; a computer is several times faster, so this is only a coarse guard. */
    @Test fun speedAndAllocation() {
        val s = Sensor(1, mapOf(at(30, 30) to 90.0))
        flats.save(FlatFields.build("f", "f", 1, true, 0, "S1", s.mean { _, _ -> 24.0 }, s.mean { _, _ -> 24.0 }))
        store.update { it.copy(denoise = 2, tone = dev.listjonas.glut.core.ToneMode.HISTOGRAM, flat = it.flat.withActive("S1", true, "f").copy(stripes = true)) }
        repeat(3) { i -> drifts.update("S1", true) { it.learn(dev.listjonas.glut.core.DriftNote(60f + i, null, List(15) { 5f })) } }
        val frames = List(8) { s.frame { x, y -> 24.0 + if (x in 40..90 && y > 60) 10 else 0 } }
        val bean = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        var id = 0L
        engine.rawTap = { _, _ -> id = Thread.currentThread().id; taps.incrementAndGet() }
        val done = AtomicInteger()
        engine.onDisplay = { done.incrementAndGet() }
        // The clock stands still, so no Live objects are published in between.
        fun run(n: Int) = repeat(n) { val k = done.get(); engine.offer(frames[it % 8], 0, 0); while (done.get() == k) Thread.onSpinWait() }
        run(300)
        val a = bean.getThreadAllocatedBytes(id)
        val t = System.nanoTime()
        run(500)
        val ms = (System.nanoTime() - t) / 1e6 / 500
        val bytes = (bean.getThreadAllocatedBytes(id) - a) / 500
        println("processing: %.2f ms per frame, %d bytes".format(ms, bytes))
        assertTrue("$ms ms", ms < 6)
        assertTrue("$bytes bytes per frame", bytes < 1000)
    }
}
