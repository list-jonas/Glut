package dev.listjonas.glut.core

import dev.listjonas.glut.Sensor
import dev.listjonas.glut.at
import dev.listjonas.glut.counts
import dev.listjonas.glut.turned
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.exp

class FlatFieldTest {
    private val even: (Int, Int) -> Double = { _, _ -> 24.0 }
    private fun bump(cx: Int, cy: Int, h: Double, s: Double = 40.0): (Int, Int) -> Double =
        { x, y -> 24 + h * exp(-((x - cx) * (x - cx) + (y - cy) * (y - cy)) / (2 * s * s)) }

    private fun pair(surface: (Int, Int) -> Double, s: Sensor = Sensor()) = FlatFields.checkPair(s.mean(surface = surface), s.mean(surface = turned(surface)))
    private fun build(s: Sensor, a: FloatArray = s.mean(surface = even), b: FloatArray = s.mean(surface = even)) = FlatFields.build("id", "name", 5, true, 7000, "SER", a, b)

    @Test fun evenSurfaceIsAcceptedOnManySensors() {
        for (seed in 1L..25L) {
            val s = Sensor(seed)
            assertEquals("seed $seed", FlatVerdict.OK, FlatFields.checkMean(s.mean(surface = even)))
            assertEquals("seed $seed", FlatVerdict.OK, FlatFields.checkPair(s.mean(surface = even), s.mean { _, _ -> 24.6 }))
        }
    }

    @Test fun mapRemovesShadingAndReportsWhatIsReallyLeft() {
        val s = Sensor()
        val f = build(s)
        assertTrue("before ${f.before}", f.before.std > 0.3f && f.before.span > 2f)
        // Never exactly zero: measured on the pass the trial map was not made from.
        assertTrue("after ${f.after}", f.after.std in 0.01f..0.03f && f.after.span < 0.2f)
        val t = s.mean(surface = even)
        f.apply(t, t, 1f)
        assertTrue(nonUniformity(t).std < 0.03f)
        assertEquals(medianOf(s.mean(surface = even)), medianOf(t), 2f)
        // half strength leaves half of it
        val u = s.mean(surface = even)
        f.apply(u, u, 0.5f)
        assertEquals(f.before.std / 2, nonUniformity(u).std, 0.05f)
    }

    @Test fun afterIsHonestWhenThePassesDiffer() {
        val s = Sensor()
        val tilt: (Int, Int) -> Double = { x, _ -> 24 + 0.2 * x / W }
        val f = build(s, s.mean(surface = tilt), s.mean(surface = turned(tilt)))
        assertTrue("${f.after}", f.after.span > 0.35f)
    }

    @Test fun turningCancelsWhatBelongsToTheSurface() {
        val s = Sensor()
        val tilt: (Int, Int) -> Double = { x, _ -> 24 + 0.12 * (x - 127.5) / 128 }
        assertEquals(FlatVerdict.OK, pair(tilt, s))
        val f = build(s, s.mean(surface = tilt), s.mean(surface = turned(tilt)))
        assertTrue(abs(f.offset[at(20, 96)] - f.offset[at(235, 96)] - (s.shading[at(20, 96)] - s.shading[at(235, 96)])) < 0.08f * COUNTS_PER_K)
    }

    @Test fun gradientsOfTheSurfaceAreRejected() {
        assertEquals("tilt 2.8", FlatVerdict.UNEVEN, pair({ x, _ -> 24 + 2.8 * x / W }))
        assertEquals("tilt 0.6", FlatVerdict.UNEVEN, pair({ _, y -> 24 + 0.6 * y / H }))
        assertEquals("bump beside the centre", FlatVerdict.UNEVEN, pair(bump(90, 70, 6.0)))
        val s = Sensor()
        assertEquals("centre bump, phone moved on", FlatVerdict.UNEVEN, FlatFields.checkPair(s.mean(surface = bump(128, 96, 6.0)), s.mean(surface = bump(200, 96, 6.0))))
    }

    @Test fun stepsAreRejectedEverywhere() {
        for (pos in listOf(40, 100, 128, 200)) for (h in listOf(0.4, 1.0)) {
            val v: (Int, Int) -> Double = { x, _ -> if (x < pos) 24.0 else 24 + h }
            assertTrue("vertical $pos $h", FlatFields.checkMean(Sensor().mean(surface = v)) == FlatVerdict.STRUCTURE)
            assertTrue(pair(v) != FlatVerdict.OK)
        }
        assertEquals(FlatVerdict.STRUCTURE, FlatFields.checkMean(Sensor().mean { x, y -> if (x + y < 200) 24.0 else 24.5 }))
    }

    @Test fun objectsAreRejected() {
        fun box(n: Int, h: Double): (Int, Int) -> Double = { x, y -> if (x in 90 until 90 + n && y in 60 until 60 + n) 24 + h else 24.0 }
        for ((n, h) in listOf(2 to 20.0, 3 to 20.0, 4 to 5.0, 8 to 0.8, 40 to 0.6))
            assertEquals("$n px +$h", FlatVerdict.STRUCTURE, FlatFields.checkMean(Sensor().mean(surface = box(n, h))))
        // A wire over the whole height looks like column noise in one pass; the second one tells.
        assertTrue(pair({ x, _ -> if (x == 70 || x == 71) 24.4 else 24.0 }) != FlatVerdict.OK)
        assertTrue(pair({ x, y -> if (x in 70..71 && y == 50) 44.0 else 24.0 }) != FlatVerdict.OK)
    }

    @Test fun hugeSpanIsRejected() {
        assertEquals(FlatVerdict.SPAN, FlatFields.checkMean(Sensor().mean { x, _ -> 24 + 20.0 * x / W }))
    }

    @Test fun deadPixelsDoNotBlockAndAreRepaired() {
        val dead = mapOf(at(10, 10) to 90.0, at(100, 50) to -30.0, at(200, 150) to 60.0, at(0, 0) to 80.0, at(60, 120) to 70.0, at(61, 120) to 75.0)
        val s = Sensor(3, dead)
        assertEquals(FlatVerdict.OK, FlatFields.checkMean(s.mean(surface = even)))
        assertEquals(FlatVerdict.OK, FlatFields.checkPair(s.mean(surface = even), s.mean(surface = even)))
        val f = build(s)
        assertArrayEquals(dead.keys.sorted().toIntArray(), f.defects)
        assertTrue("${f.after}", f.after.span < 0.25f)
        val m = s.mean { x, _ -> 20 + x * 0.05 }
        f.apply(m, m, 1f)
        DefectRepair().apply(m, f.defects, f.defectMask)
        val common = medianOf(s.shading) / 64 // the map only makes the picture even, it does not shift it
        for (i in dead.keys) assertEquals(20 + (i % W) * 0.05 + common, m[i] / 64.0 - KELVIN, 0.15)
    }

    @Test fun repairTouchesNothingElse() {
        val d = FloatArray(N) { counts(20) }
        for (i in listOf(at(50, 50), at(51, 50), at(50, 51), at(51, 51))) d[i] = counts(60)
        for (y in 0 until H) d[at(120, y)] = counts(35)
        val before = d.copyOf()
        val def = intArrayOf(at(5, 5))
        d[def[0]] = 0f
        DefectRepair().apply(d, def, maskOf(def))
        assertArrayEquals(before, d, 0f)
    }

    @Test fun motionIsNoticedButDriftIsNot() {
        val s = Sensor()
        val still = FlatPass()
        repeat(40) { k -> still.add(s.frame { _, _ -> 24 + k * 0.03 }) }
        assertTrue(still.done && !still.motionDetected && still.count == FlatField.PASS_FRAMES)
        assertEquals(FlatVerdict.OK, FlatFields.checkPass(still))
        val moving = FlatPass(16)
        repeat(16) { k -> moving.add(s.frame { x, _ -> if (x in 40 + 4 * k..90 + 4 * k) 26.0 else 24.0 }) }
        assertTrue(moving.motionDetected && moving.motion > 0.35f)
        assertEquals(FlatVerdict.MOTION, FlatFields.checkPass(moving))
    }

    @Test fun passAverages() {
        val p = FlatPass(4)
        for (v in intArrayOf(100, 40000, 100, 40000, 9)) p.add(ShortArray(N) { v.toShort() })
        assertEquals(20050f, p.mean()[77], 0f)
    }

    @Test fun secondPointCorrectsTheResponse() {
        val s = Sensor(5, mapOf(at(128, 96) to 24.1))
        val f = build(s)
        assertEquals("a pixel stuck at the first temperature is not visible yet", 0, f.defects.size)
        val warm: (Int, Int) -> Double = { _, _ -> 55.0 }
        assertNull(FlatFields.addSecond(f, s.mean { _, _ -> 33.0 }, s.mean { _, _ -> 33.0 }))
        val g = FlatFields.addSecond(f, s.mean(surface = warm), s.mean(surface = warm))!!
        assertNotNull(g.gain)
        assertArrayEquals(intArrayOf(at(128, 96)), g.defects)
        val one = s.mean { _, _ -> 80.0 }
        val two = one.copyOf()
        f.apply(one, one, 1f)
        g.apply(two, two, 1f)
        DefectRepair().apply(one, g.defects, g.defectMask)
        DefectRepair().apply(two, g.defects, g.defectMask)
        assertTrue("${nonUniformity(one).std} ${nonUniformity(two).std}", nonUniformity(two).std < nonUniformity(one).std * 0.5f)
        assertTrue("${g.after}", g.after.std < 0.03f)
        assertEquals(medianOf(one), medianOf(two), 3f)
    }

    @Test fun serialisationKeepsEverything() {
        val s = Sensor(2, mapOf(777 to 90.0))
        val f = FlatFields.addSecond(build(s), s.mean { _, _ -> 45.0 }, s.mean { _, _ -> 45.0 })!!.renamed("Kappe ü")
        val bytes = ByteArrayOutputStream().also(f::write).toByteArray()
        val r = FlatField.read(ByteArrayInputStream(bytes))
        assertEquals(listOf(f.id, "Kappe ü", f.createdMs, f.highGain, f.sensorVtemp, f.serial, f.refCounts, f.secondCounts, f.before, f.after),
            listOf(r.id, r.name, r.createdMs, r.highGain, r.sensorVtemp, r.serial, r.refCounts, r.secondCounts, r.before, r.after))
        assertArrayEquals(f.offset, r.offset, 0f)
        assertArrayEquals(f.gain, r.gain, 0f)
        assertArrayEquals(f.defects, r.defects)
        assertThrows(Exception::class.java) { FlatField.read(ByteArrayInputStream(bytes.copyOf(bytes.size - 2))) }
        assertThrows(Exception::class.java) { FlatField.read(ByteArrayInputStream(ByteArray(100))) }
        val broken = bytes.copyOf().also { it[bytes.size - 4] = 0x7F } // defect index far outside
        assertThrows(Exception::class.java) { FlatField.read(ByteArrayInputStream(broken)) }
        assertFalse(f.defects.isEmpty())
    }
}
