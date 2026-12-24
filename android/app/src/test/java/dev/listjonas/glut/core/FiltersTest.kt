package dev.listjonas.glut.core

import dev.listjonas.glut.at
import dev.listjonas.glut.counts
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

class FiltersTest {
    @Test fun quickSelectMatchesSorting() {
        val r = Random(1)
        repeat(200) {
            val a = FloatArray(1 + r.nextInt(60)) { r.nextInt(20).toFloat() }
            val k = r.nextInt(a.size)
            assertEquals(a.sorted()[k], quickSelect(a.copyOf(), a.size, k), 0f)
        }
    }

    private fun noisy(r: Random, scene: (Int, Int) -> Double) = FloatArray(N) { counts(scene(it % W, it / W)) + (r.nextGaussian() * 0.07 * 64).toFloat() }

    @Test fun removesColumnAndRowNoiseOverTime() {
        val r = Random(2)
        val col = FloatArray(W) { (r.nextGaussian() * 0.08 * 64).toFloat() }
        val row = FloatArray(H) { (r.nextGaussian() * 0.06 * 64).toFloat() }
        val f = StripeFilter()
        var first = FloatArray(0)
        var d = FloatArray(0)
        repeat(120) {
            d = noisy(r) { x, y -> 22 + x * 0.01 + y * 0.005 }
            for (i in 0 until N) d[i] += col[i % W] + row[i / W]
            f.apply(d)
            if (it == 20) first = f.columnCorrection.copyOf()
        }
        fun lines(d: FloatArray) = nonUniformity(FloatArray(W) { x -> var s = 0.0; for (y in 0 until H) s += d[at(x, y)] - x * 0.64; (s / H).toFloat() }).std
        assertTrue("left ${lines(d)}", lines(d) < 0.05f)
        // slow: the correction does not jump from frame to frame
        assertTrue((0 until W).maxOf { abs(first[it] - f.columnCorrection[it]) } < 0.1f * 64)
    }

    @Test fun realTemperaturesStay() {
        val scenes = mapOf<String, (Int, Int) -> Double>(
            "step 1" to { x, _ -> if (x < 100) 22.0 else 23.0 },
            "step 0.4" to { x, _ -> if (x < 100) 22.0 else 22.4 },
            "band" to { _, y -> if (y in 60..90) 30.0 else 22.0 },
            "wire" to { x, _ -> if (x == 77) 23.0 else 22.0 },
            "object in one section" to { x, y -> if (x == 77 && y in 50..90) 22.25 else 22.0 },
            "gradient" to { x, y -> 22 + x * 0.05 + y * 0.03 },
            "pipe" to { x, _ -> 22 + 4 * kotlin.math.exp(-(x - 120.0) * (x - 120) / 40) },
        )
        for ((name, scene) in scenes) {
            val clean = FloatArray(N) { counts(scene(it % W, it / W)) }
            val f = StripeFilter()
            var worst = 0f
            repeat(60) {
                val d = clean.copyOf()
                f.apply(d)
                for (i in 0 until N) worst = maxOf(worst, abs(d[i] - clean[i]))
            }
            assertEquals(name, 0f, worst / 64, 0.05f)
        }
    }

    @Test fun sameFrameAgainDoesNotLearn() {
        val f = StripeFilter()
        val d = noisy(Random(3)) { x, _ -> 22.0 + if (x % 2 == 0) 0.1 else 0.0 }
        f.apply(d.copyOf()); f.apply(d.copyOf())
        val c = f.columnCorrection.copyOf()
        repeat(5) { f.apply(d.copyOf(), learn = false) }
        assertArrayEquals(c, f.columnCorrection, 0f)
    }

    @Test fun temporalFilterAveragesStillAndFollowsMotion() {
        val r = Random(4)
        val f = TemporalFilter()
        for (level in 0..3) {
            f.reset()
            repeat(50) { f.add(ShortArray(N) { (19000 + r.nextGaussian() * 4.5).toInt().toShort() }, level) }
            val std = nonUniformity(f.out).std
            val limit = floatArrayOf(0.08f, 0.055f, 0.045f, 0.035f)[level]
            assertTrue("level $level: $std", std < limit)
            f.add(ShortArray(N) { 21000 }, level)
            assertEquals("jump at level $level", 21000f, f.out[5], 0f)
        }
        f.add(ShortArray(N) { 40000.toShort() }, 1)
        assertEquals(40000f, f.out[5], 0f)
    }
}
