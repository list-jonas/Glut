package dev.listjonas.glut.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class PacerTest {
    private fun taken(fps: Int, seconds: Int, jitter: Int = 0, source: Int = 25): List<Long> {
        val p = FramePacer(); val r = Random(1)
        return (0 until seconds * source).map { 5000L + it * 1000L / source + if (jitter > 0) r.nextInt(2 * jitter) - jitter else 0 }.filter { p.take(it, fps, 500.0 / source) }
    }

    @Test fun ratesAreExactOnAverage() {
        for (jitter in listOf(0, 8)) for (fps in listOf(25, 15, 10, 5)) assertEquals("$fps ±$jitter", fps * 20f, taken(fps, 20, jitter).size.toFloat(), 2f)
    }

    @Test fun rhythmIsEven() {
        fun gaps(fps: Int) = taken(fps, 10).zipWithNext { a, b -> b - a }
        // 15 of 25 frames: never two long gaps in a row
        assertEquals(setOf(40L, 80L), gaps(15).toSet())
        assertTrue(gaps(15).windowed(3).all { it.sum() == 200L })
        assertEquals(setOf(80L, 120L), gaps(10).toSet())
        assertTrue(gaps(10).windowed(2).all { it.sum() == 200L })
        assertEquals(setOf(200L), gaps(5).toSet())
    }

    @Test fun slowSourceAndPauses() {
        assertEquals("a camera at 10 fps keeps every frame", 100, taken(15, 10, source = 10).size)
        assertEquals(100f, taken(10, 10, jitter = 8, source = 10).size.toFloat(), 1f)
        val p = FramePacer()
        assertTrue(p.take(0, 5)); assertTrue(!p.take(40, 5)); assertTrue(p.take(60_000, 5)); assertTrue("no burst after a pause", !p.take(60_040, 5))
        assertTrue("clock starts over", p.take(100, 5))
    }

    @Test fun meter() {
        val m = RateMeter()
        for (t in taken(15, 20)) m.add(t)
        assertEquals(15f, m.fps, 1f)
    }

    @Test fun smoothingIsTheSamePerSecond() {
        var a = 0f; repeat(20) { a += (1 - a) * passed(0.12f, 1) }
        var b = 0f; repeat(4) { b += (1 - b) * passed(0.12f, 5) }
        assertEquals(a, b, 1e-5f)
        val s = List(20) { ShortArray(N) { 19000 } } + List(20) { ShortArray(N) { 19004 } }
        fun run(step: Int) = TemporalFilter().also { f -> for (i in step - 1 until 40 step step) f.add(s[i], 3, step) }.out[0]
        assertEquals(run(1), run(5), 0.1f)
    }
}
