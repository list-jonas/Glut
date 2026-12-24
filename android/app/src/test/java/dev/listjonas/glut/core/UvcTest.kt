package dev.listjonas.glut.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

class UvcTest {
    private fun le16(v: Int) = listOf(v and 255, v shr 8 and 255)
    private fun le32(v: Int) = le16(v and 0xFFFF) + le16(v ushr 16)
    private fun d(vararg v: Any): List<Int> { val b = v.flatMap { if (it is List<*>) it.map { x -> x as Int } else listOf(it as Int) }; return listOf(b.size + 1) + b }

    private val yuy2 = listOf(0x59, 0x55, 0x59, 0x32, 0, 0, 0x10, 0, 0x80, 0, 0, 0xAA, 0, 0x38, 0x9B, 0x71)
    private val nv12 = listOf(0x4E, 0x56, 0x31, 0x32) + yuy2.drop(4)
    private fun itf(id: Int, alt: Int, eps: Int, sub: Int) = d(4, id, alt, eps, 14, sub, 0, 0)
    private fun format(index: Int, guid: List<Int>) = d(0x24, 4, index, 2, guid, 16, 1, 0, 0, 0, 0)
    private fun frame(index: Int, w: Int, h: Int) = d(0x24, 5, index, 0, le16(w), le16(h), le32(1), le32(2), le32(w * h * 2), le32(400_000), 1, le32(400_000))
    private fun ep(address: Int, attr: Int, size: Int) = d(5, address, attr, le16(size), 1)
    private fun array(l: List<Int>) = ByteArray(l.size) { l[it].toByte() }

    private fun device(streaming: List<Int>) = array(
        d(1, List(16) { 0 }) + d(2, List(7) { 0 }) + itf(0, 0, 0, 1) + d(0x24, 1, le16(0x0110), List(8) { 0 }) +
            itf(1, 0, 0, 2) + format(1, nv12) + frame(1, 256, 384) + format(2, yuy2) + frame(1, 256, 192) + frame(3, 256, 384) + streaming,
    )

    @Test fun isochronousAlternates() {
        val s = Uvc.parse(device(
            itf(1, 1, 1, 2) + ep(0x81, 5, 192) + itf(1, 2, 1, 2) + ep(0x81, 5, 1024) + itf(1, 3, 1, 2) + ep(0x81, 5, 0x1400) +
                itf(1, 4, 1, 2) + ep(0x01, 5, 512) + d(4, 2, 0, 1, 1, 2, 0, 0) + ep(0x82, 5, 200),
        ))!!
        assertEquals(listOf(0, 1, 0x0110, 2, 3, 400_000), listOf(s.controlInterface, s.streamingInterface, s.uvcVersion, s.formatIndex, s.frameIndex, s.frameInterval))
        // 0x1400 = three transactions of 1024 bytes; OUT endpoints and the audio interface do not count
        assertEquals(listOf(UvcAlt(1, 0x81, true, 192, 192), UvcAlt(2, 0x81, true, 1024, 1024), UvcAlt(3, 0x81, true, 3072, 1024)), s.alts)
    }

    @Test fun bulk() {
        val s = Uvc.parse(device(ep(0x81, 2, 512)))!!
        assertEquals(listOf(UvcAlt(0, 0x81, false, 512, 512)), s.alts)
    }

    @Test fun unusableDescriptors() {
        val good = device(ep(0x81, 2, 512))
        assertNull(Uvc.parse(device(emptyList())))
        assertNull(Uvc.parse(ByteArray(0)))
        assertNull(Uvc.parse(good, 640, 480))
        for (n in good.indices) Uvc.parse(good.copyOf(n)) // cut anywhere: no exception
        for (n in good.indices) for (v in intArrayOf(0, 1, 255)) Uvc.parse(good.copyOf().also { it[n] = v.toByte() })
    }

    @Test fun candidatesOrder() {
        val l = listOf(192, 384, 1024, 2048, 3072).mapIndexed { i, p -> UvcAlt(i + 1, 0x81, true, p, minOf(p, 1024)) }
        assertEquals(listOf(1024, 2048, 3072, 384, 192), Uvc.candidates(l, 1000).map { it.packetSize })
        assertEquals("unknown payload: largest first", listOf(3072, 2048, 1024, 384, 192), Uvc.candidates(l, 0).map { it.packetSize })
        assertEquals(listOf(3072, 2048, 1024, 384, 192), Uvc.candidates(l, 60_000).map { it.packetSize })
        val bulk = UvcAlt(9, 0x82, false, 512, 512)
        assertEquals(bulk, Uvc.candidates(l + bulk, 1000).first())
    }

    @Test fun probeAndCommit() {
        assertEquals(listOf(26, 34, 34, 48, 48), listOf(0x0100, 0x0110, 0x0120, 0x0150, 0x0200).map(Uvc::probeLength))
        val s = Uvc.parse(device(ep(0x81, 2, 512)))!!
        val p = Uvc.probe(s, 34)
        assertArrayEquals(array(listOf(1, 0, 2, 3) + le32(400_000)), p.copyOf(8))
        assertArrayEquals(array(le32(196_608)), p.copyOfRange(18, 22))
        assertEquals(34, p.size)
        // short or missing answers: commit our own request instead of zeros
        val answer = ByteArray(34) { 7 }
        assertArrayEquals(p, Uvc.commit(p, answer, -1))
        assertArrayEquals(p, Uvc.commit(p, answer, 12))
        val c = Uvc.commit(p, answer, 26)
        assertTrue(c.take(26).all { it == 7.toByte() })
        assertArrayEquals(p.copyOfRange(26, 34), c.copyOfRange(26, 34))
        assertArrayEquals(answer, Uvc.commit(p, answer, 34))
    }

    @Test fun maxPayloadIsSanitised() {
        fun payload(v: Int) = Uvc.maxPayload(ByteArray(34).also { b -> le32(v).forEachIndexed { i, x -> b[22 + i] = x.toByte() } })
        assertEquals(3072, payload(3072))
        assertEquals("sign-extended", 0x8C00, payload(0xFFFF8C00.toInt()))
        assertEquals(0, payload(0))
        assertEquals(0, payload(0x80000000.toInt()))
        assertEquals(0, Uvc.maxPayload(ByteArray(25)))
    }

    /** Compiles and runs the C test of the frame assembler on this computer. */
    @Test fun assembler() {
        val source = listOf("src/test/cpp", "app/src/test/cpp").map { File(it, "assembler_test.c") }.firstOrNull { it.exists() }
            ?: throw AssertionError("assembler_test.c not found from ${File(".").absolutePath}")
        fun run(vararg c: String): Pair<Int, String> {
            val p = ProcessBuilder(*c).redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText()
            assertTrue("timeout", p.waitFor(60, TimeUnit.SECONDS))
            return p.exitValue() to text
        }
        assumeTrue("no C compiler", runCatching { run("cc", "--version").first == 0 }.getOrDefault(false))
        val exe = File.createTempFile("assembler", ".bin")
        try {
            val strict = arrayOf("-std=c11", "-O1", "-g", "-Wall", "-Wextra", "-Werror")
            val sanitizers = arrayOf("-fsanitize=address,undefined", "-fno-sanitize-recover=all")
            val c = run("cc", *strict, *sanitizers, source.path, "-o", exe.path)
            assertEquals(c.second, 0, c.first)
            val r = run(exe.path)
            assertEquals(r.second, 0, r.first)
            assertTrue(r.second, r.second.contains("all ok"))
        } finally { exe.delete() }
    }

    private fun rates(vararg tail: Any): UvcStream {
        val f = d(0x24, 5, 1, 0, le16(256), le16(384), le32(1), le32(2), le32(196608), le32(400_000), *tail)
        return Uvc.parse(array(d(1, List(16) { 0 }) + itf(1, 0, 0, 2) + format(1, yuy2) + f + ep(0x81, 2, 512)))!!
    }

    @Test fun frameRates() {
        val only = rates(1, le32(400_000))
        assertEquals(listOf(400_000), only.intervals)
        for (fps in listOf(25, 15, 10, 5)) assertEquals(400_000, only.intervalFor(fps))
        val some = rates(4, le32(400_000), le32(666_666), le32(1_000_000), le32(333_333))
        assertEquals(listOf(400_000, 666_666, 1_000_000, 1_000_000), listOf(25, 15, 10, 5).map(some::intervalFor))
        val any = rates(0, le32(400_000), le32(2_000_000), le32(100_000))
        assertEquals(Triple(400_000, 2_000_000, 100_000), any.range)
        assertEquals(listOf(400_000, 600_000, 1_000_000, 2_000_000), listOf(25, 15, 10, 5).map(any::intervalFor))
        assertEquals("cut short", emptyList<Int>(), rates(3).intervals)
        assertEquals(400_000, rates(0, le32(500_000), le32(1), le32(0)).intervalFor(5))
        assertEquals(1_000_000, Uvc.interval(Uvc.probe(some, 26, some.intervalFor(5))))
        assertEquals(400_000, Uvc.interval(Uvc.probe(some, 26)))
    }
}
