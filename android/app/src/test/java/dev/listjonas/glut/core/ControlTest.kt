package dev.listjonas.glut.core

import dev.listjonas.glut.counts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class ControlTest {
    private val scheduler = AutoShutterScheduler(0).apply { config = AutoShutterConfig(true, 30, 180, 1f) }

    /** Readings every 5 s up to `to`, moving by `perMin` °C per minute. */
    private fun readings(from: Long, to: Long, perMin: Float, start: Int = 7000) { for (t in from..to step 5000) scheduler.onVtemp((start + perMin * 36 * (t - from) / 60_000f).toInt(), t) }

    @Test fun maximumIntervalOnceTheSensorIsStable() {
        readings(0, 175_000, 0f)
        assertEquals(180, scheduler.intervalS(179_999))
        assertFalse(scheduler.due(179_999))
        assertTrue(scheduler.due(180_000))
        scheduler.onNuc(180_000)
        readings(180_000, 360_000, 0f)
        assertFalse(scheduler.due(359_000))
        assertTrue(scheduler.due(360_000))
    }

    @Test fun soonerWhileTheSensorWarmsUp() {
        readings(0, 60_000, 1f)
        assertEquals("not before the minimum", 30, scheduler.intervalS(60_000))
        val s = AutoShutterScheduler(0).apply { config = AutoShutterConfig(true, 30, 180, 1f) }
        // the pace falls from 1 °C to nothing within ten minutes, up or down
        var v = 0f
        val seen = ArrayList<Int>()
        for (t in 0..900_000L step 5000) { v -= maxOf(0f, 1 - t / 600_000f) / 12; s.onVtemp((7000 + 36 * v).toInt(), t); if (t % 60_000 == 0L && t > 0) seen += s.intervalS(t) }
        assertTrue("$seen", seen.first() <= 35 && seen.last() == 180 && seen.zipWithNext().all { (a, b) -> b >= a * 0.8f })
        assertTrue("$seen", seen[4] in 45..90)
    }

    @Test fun withoutReadingsTheTimeSincePluggingInCounts() {
        assertEquals(listOf(30, 30, 105, 180, 180), listOf(0L, 120_000L, 360_000L, 600_000L, 9_000_000L).map { scheduler.intervalS(it) })
        scheduler.config = AutoShutterConfig(true, 60, 60)
        assertEquals(60, scheduler.intervalS(0))
    }

    @Test fun driftNeverInsideTheMinimumInterval() {
        scheduler.onVtemp(7000, 0)
        scheduler.onVtemp(7036, 5000)
        assertEquals(1f, scheduler.driftC(), 0f)
        assertFalse(scheduler.due(29_999))
        assertTrue(scheduler.due(30_000))
        scheduler.onVtemp(6960, 30_000)
        assertTrue("cooling counts too", scheduler.due(30_000))
        scheduler.onNuc(30_000)
        scheduler.onVtemp(7036, 30_000) // new reference
        assertEquals(0f, scheduler.driftC(), 0f)
    }

    @Test fun offAndSuspended() {
        scheduler.suspended = true
        assertFalse(scheduler.due(1_000_000))
        scheduler.suspended = false
        scheduler.config = scheduler.config.copy(on = false)
        assertFalse(scheduler.due(1_000_000))
    }

    @Test fun gainGoesWideAfterOneHotSecond() {
        val g = GainController()
        assertNull(g.update(0, true, 0.002f, 130f))
        assertNull(g.update(900, true, 0.002f, 130f))
        assertNull(g.update(950, true, 0.0005f, 130f)) // interrupted
        assertNull(g.update(1000, true, 0.002f, 130f))
        assertNull(g.update(1999, true, 0.002f, 130f))
        assertEquals(false, g.update(2000, true, 0.002f, 130f))
    }

    @Test fun gainComesBackAfterFiveCoolSeconds() {
        val g = GainController()
        assertNull(g.update(0, false, 0f, 99f))
        assertNull(g.update(4000, false, 0f, 101f))
        assertNull(g.update(5000, false, 0f, 99f))
        assertNull(g.update(9999, false, 0f, 99f))
        assertEquals(true, g.update(10_000, false, 0f, 99f))
    }

    @Test fun prefixes() {
        assertEquals(listOf("<", "", "", ">"), listOf(-20.1f, -20f, 120f, 120.1f).map { GainController.prefix(it, true) })
        assertEquals(listOf("<", "", "", ">"), listOf(19f, 20f, 550f, 551f).map { GainController.prefix(it, false) })
    }

    @Test fun alarmHasHysteresis() {
        val h = AlarmLatch(true)
        assertFalse(h.update(true, 79.9f, 80f))
        assertTrue(h.update(true, 80f, 80f))
        assertFalse("raised once", h.update(true, 85f, 80f))
        h.update(true, 79.1f, 80f); assertTrue(h.active)
        h.update(true, 78.9f, 80f); assertFalse(h.active)
        h.update(true, 90f, 80f); h.update(true, Float.NaN, 80f); assertFalse(h.active)
        h.update(true, 90f, 80f); h.update(false, 90f, 80f); assertFalse(h.active)
        val l = AlarmLatch(false)
        assertTrue(l.update(true, 5f, 5f))
        l.update(true, 5.9f, 5f); assertTrue(l.active)
        l.update(true, 6.1f, 5f); assertFalse(l.active)
    }

    @Test fun burnNeedsAnUninterruptedTime() {
        val b = BurnGuard()
        var t = 0L
        fun run(ms: Long, c: Float): Boolean { var r = false; val end = t + ms; while (t < end) { t += 40; r = b.update(t, c, 500f, 3f) }; return r }
        assertFalse(run(2900, 510f))
        assertFalse(run(40, 499f))
        assertFalse(run(2900, 510f))
        assertTrue(run(200, 510f))
        b.reset()
        assertFalse(run(1000, 510f))
        t += 10_000 // no pictures for a while
        assertFalse(run(1000, 510f))
        assertTrue(run(3000, Float.POSITIVE_INFINITY))
    }

    @Test fun clippingIsAPlateau() {
        val r = Random(1)
        fun noisy(i: Int, c: Double) = (counts(c) + r.nextGaussian() * 4.5).toInt().let { if (i < 0) 0 else it }
        val clip = counts(142).toInt()
        fun raw(pixels: Int) = ShortArray(N) { minOf(clip, if (it % 200 < pixels / 100 && it / 200 < 100) noisy(it, 400.0) else noisy(it, 25.0)).toShort() }
        assertTrue(BurnGuard.saturated(raw(1000), clip))
        // a few pixels only
        assertFalse(BurnGuard.saturated(ShortArray(N) { (if (it < 20) clip else 19000).toShort() }, clip))
        // an evenly hot plate is not clipped
        val plate = ShortArray(N) { noisy(it, 135.0).toShort() }
        assertFalse(BurnGuard.saturated(plate, plate.maxOf { it.toInt() and 0xFFFF }))
        // below 120 °C the sensor does not clip
        assertFalse(BurnGuard.saturated(ShortArray(N) { counts(100).toInt().toShort() }, counts(100).toInt()))
    }
}
