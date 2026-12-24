package dev.listjonas.glut.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class GlutFileTest {
    private val thermal = ShortArray(N) { (it * 3).toShort() }

    private fun zip(vararg e: Pair<String, (OutputStream) -> Unit>): ByteArray {
        val o = ByteArrayOutputStream()
        ZipOutputStream(o).use { z -> e.forEach { (n, f) -> z.putNextEntry(ZipEntry(n)); f(z); z.closeEntry() } }
        return o.toByteArray()
    }

    private fun bytes(n: Long): (OutputStream) -> Unit = { o -> val b = ByteArray(65536); var left = n; while (left > 0) { val k = minOf(left, 65536L).toInt(); o.write(b, 0, k); left -= k } }
    private fun text(s: String): (OutputStream) -> Unit = { it.write(s.toByteArray()) }
    private fun read(b: ByteArray) = GlutFile.read(ByteArrayInputStream(b))
    private fun meta(s: String) = read(zip("meta.json" to text(s), "thermal.u16" to bytes(98304))).meta
    private fun refused(vararg e: Pair<String, (OutputStream) -> Unit>) { val z = zip(*e); assertThrows(IOException::class.java) { read(z) } }

    @Test fun roundTrip() {
        val m = GlutMeta(
            created = "2026-01-02T03:04:05Z", gain = "low", environment = GlutMeta.Env(0.9f, 2f, 20f, 21f, 0.8f), correction = GlutMeta.Correction(1.05f, -1f),
            palette = "Lava", inverted = true, range = GlutMeta.Range(5f, 60f, false), isotherm = GlutMeta.Iso("between", 1f, 2f, "#123456", false),
            tools = listOf(Tool("1", ToolType.SPOT, listOf(listOf(0.5f, 0.25f)), 0.7f, "Düse"), Tool("2", ToolType.POLYGON, listOf(listOf(0f, 0f), listOf(1f, 0f), listOf(1f, 1f)))),
            rotation = 270, mirrorH = true, viewMode = "split", title = "Tür \"A\"", notes = "x\ny", alignment = GlutMeta.Align(1f, 0f, 0f, 0f, listOf(1f, 0f, 0f, 1f, 0f, 0f)),
        )
        val o = ByteArrayOutputStream()
        GlutFile.write(o, GlutCapture(m, thermal, byteArrayOf(1, 2), byteArrayOf(3)))
        val r = read(o.toByteArray())
        assertEquals(m, r.meta)
        assertArrayEquals(thermal, r.thermal)
        assertArrayEquals(byteArrayOf(1, 2), r.preview)
        assertArrayEquals(byteArrayOf(3), r.visible)
    }

    @Test fun thermalIsLittleEndian() {
        val raw = ByteArray(98304).also { it[0] = 0x34; it[1] = 0x12 }
        val c = read(zip("meta.json" to text("{}"), "thermal.u16" to { it.write(raw) }))
        assertEquals(0x1234, c.thermal[0].toInt())
        assertNull(c.visible)
    }

    @Test fun unknownThingsAreIgnored() {
        val m = meta("""{"version":7,"new":{"a":[1]},"title":"t","rotation":null,"tools":[
            {"id":"a","type":"spot","points":[[0.5,0.5]]}, {"id":"b","type":"spiral","points":[[0.5,0.5]]}, 7, null, {"id":"c"},
            {"id":"d","type":"line","points":[[0,0],[1e30,1]]}, {"id":"e","type":"line","points":[[0,0],["NaN",1]]}, {"id":"f","type":"rect","points":[[0,0]]},
            {"id":"a","type":"spot","points":[[0.1,0.1]]}, {"id":"g","type":"line","points":[[0,0,9],[1,1]],"emissivity":"NaN","x":1}]}""")
        assertEquals(listOf("a", "g"), m.tools.map { it.id })
        assertNull(m.tools[1].emissivity)
        assertEquals("t", m.title)
        assertEquals(0, meta("""{"tools":"none"}""").tools.size)
    }

    @Test fun toolsAreCapped() {
        val many = (1..500).joinToString { """{"id":"$it","type":"spot","points":[[0.5,0.5]]}""" }
        assertEquals(50, meta("""{"tools":[$many]}""").tools.size)
        val points = (1..5000).joinToString { "[0.5,0.5]" }
        assertEquals(0, meta("""{"tools":[{"id":"a","type":"polygon","points":[$points]}]}""").tools.size)
    }

    @Test fun numbersWithoutMeaningBecomeDefaults() {
        val m = meta("""{"environment":{"emissivity":1e99,"distance":NaN,"tau":Infinity},"correction":{"gain":0,"offset":5},"range":{"min":-1e99,"max":3,"auto":false},"alignment":{"matrix":[1,NaN]}}""")
        assertEquals(GlutMeta.Env(), m.environment)
        assertEquals(GlutMeta.Correction(), m.correction)
        assertEquals(GlutMeta.Range(), m.range)
        assertNull(m.alignment)
        val o = ByteArrayOutputStream()
        GlutFile.write(o, GlutCapture(GlutMeta(range = GlutMeta.Range(Float.NaN, 1f)), thermal, ByteArray(0), null))
        assertEquals(GlutMeta.Range(), read(o.toByteArray()).meta.range)
    }

    @Test fun viewIsKept() {
        val v = GlutMeta.View(0.3f, 0.9f, "between", 21f, 55f, 0.1f, 0.2f, 0.4f, true, 0.25f, "#FF6A2B", "#00E676", listOf("edges", "sideBySide"))
        val o = ByteArrayOutputStream()
        GlutFile.write(o, GlutCapture(GlutMeta(view = v), thermal, ByteArray(0), null))
        assertEquals(v, read(o.toByteArray()).meta.view)
        assertEquals(v, dev.listjonas.glut.data.Settings().withView(v).view())
        assertNull(meta("{}").view)
        assertEquals(emptyList<String>(), meta("""{"view":{}}""").view!!.swapped)
        assertEquals(listOf("sideBySide"), v.swap("edges", false).swapped); assertEquals(v, v.swap("edges", true))
        assertNull(meta("{}").photo)
        assertNull(meta("{}").image)
        assertEquals(GlutMeta.Image(1f, "detail", contrast = 255, noise = 0f), meta("""{"image":{"sharpness":3,"tone":"detail","contrast":900,"noise":NaN}}""").image)
        assertEquals(0, meta("{}").visibleRotation); assertEquals(false, meta("{}").visibleMirror)
        assertEquals(270 to true, meta("""{"visibleRotation":270,"visibleMirror":true}""").let { it.visibleRotation to it.visibleMirror })
        assertEquals("auto" to "natural", meta("""{"view":{"edgeColor":"red","tint":"#-12345"}}""").view!!.let { it.edgeColor to it.tint })
        assertEquals(0xFFFF6A2B.toInt(), parseColor("#FF6A2B")); assertEquals("#FF6A2B", colorText(0xFFFF6A2B.toInt()))
        assertEquals(GlutMeta.Photo("composite", place = "Attic"), meta("""{"photo":{"kind":"composite","place":"Attic"}}""").photo)
        val odd = meta("""{"view":{"blend":7,"split":NaN,"pipX":0.9,"pipSize":0.5}}""").view!!
        assertEquals(GlutMeta.View(blend = 1f, pipX = 0.5f, pipSize = 0.5f), odd)
    }

    @Test fun hostileFiles() {
        val ok = "meta.json" to text("{}")
        val t = "thermal.u16" to bytes(98304)
        assertThrows(IOException::class.java) { read(ByteArray(0)) }
        assertThrows(IOException::class.java) { read(ByteArray(5000) { 7 }) }
        refused(ok); refused(t)
        refused(ok, "thermal.u16" to bytes(98303)); refused(ok, "thermal.u16" to bytes(98305)); refused(ok, "thermal.u16" to bytes(500L shl 20))
        refused("meta.json" to text("{\"title\":\"" + "x".repeat(1 shl 20) + "\"}"), t)
        refused("meta.json" to text("nope"), t); refused("meta.json" to text("[1]"), t)
        refused("meta.json" to text("[".repeat(500_000)), t)
        refused("meta.json" to text("{\"a\":" + "{\"a\":".repeat(150_000)), t)
        refused("meta.json" to text("""{"width":640}"""), t)
        refused(ok, t, "preview.jpg" to bytes((20L shl 20) + 1)); refused(ok, t, "visible.jpg" to bytes(300L shl 20))
        refused(ok, t, "bomb" to bytes(300L shl 20))
        refused(*Array(40) { "e$it" to bytes(1) })
        // an unknown entry of sensible size, a path that wants to escape, a second thermal picture
        val c = read(zip("extra.bin" to bytes(5L shl 20), "../../evil" to bytes(3), ok, t, "thermal.u16x" to bytes(5)))
        assertEquals(N, c.thermal.size)
    }

    @Test fun truncatedFiles() {
        val o = ByteArrayOutputStream()
        GlutFile.write(o, GlutCapture(GlutMeta(), thermal, ByteArray(100), null))
        val b = o.toByteArray()
        for (n in 0 until b.size step 1 + b.size / 200) try { assertEquals(N, read(b.copyOf(n)).thermal.size) } catch (_: IOException) { }
    }
}
