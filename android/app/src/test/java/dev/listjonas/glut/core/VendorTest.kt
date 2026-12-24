package dev.listjonas.glut.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

/** Simulates the mailbox: remembers traffic and answers register reads. */
private class FakePipe : ControlPipe {
    val out = ArrayList<Pair<Int, ByteArray>>()
    val reads = ArrayList<Pair<Int, Int>>()
    val status = ArrayDeque<Int>()
    val registers = HashMap<Int, Int>()
    var overrideRead: ((Int, Int) -> Int)? = null
    var failCode = -1
    private var long = ByteArray(8)
    private var answer = ByteArray(256)

    override fun out(mailbox: Int, data: ByteArray, length: Int): Int {
        out += mailbox to data.copyOf(length)
        val code = (data[0].toInt() and 0xFF) or ((data[1].toInt() and 0xFF) shl 8)
        if (mailbox != VendorProtocol.MB_DATA && code == failCode) return -1
        if (mailbox == VendorProtocol.MB_HEADER_LONG) {
            long = data.copyOf()
            val id = data[3].toInt()
            val value = ((data[6].toInt() and 0xFF) shl 8) or (data[7].toInt() and 0xFF)
            if (code == VendorProtocol.AUTO_SHUTTER_SET || code == VendorProtocol.TPD_SET) registers[id] = value
            val v = overrideRead?.invoke(id, registers[id] ?: 0) ?: registers[id] ?: 0
            answer[0] = (v shr 8).toByte(); answer[1] = v.toByte()
        }
        return length
    }

    override fun read(mailbox: Int, data: ByteArray, length: Int): Int {
        reads += mailbox to length
        if (mailbox == VendorProtocol.MB_STATUS) data[0] = (status.removeFirstOrNull() ?: 0).toByte() else answer.copyInto(data, 0, 0, length)
        return length
    }

    /** Commands in order: code to parameter (or id=value). */
    fun commands() = out.filter { it.first != VendorProtocol.MB_DATA }.map { (box, d) ->
        val code = (d[0].toInt() and 0xFF) or ((d[1].toInt() and 0xFF) shl 8)
        if (box == VendorProtocol.MB_HEADER) "%04X(%d)".format(code, d[2].toInt()) else "%04X[%d]=%d".format(code, d[3].toInt(), ((d[6].toInt() and 0xFF) shl 8) or (d[7].toInt() and 0xFF))
    }
}

class VendorTest {
    private val pipe = FakePipe()
    private var time = 0L
    private val vendor = VendorProtocol(pipe, { time += it }, { time })
    private val camera = CameraCommands(vendor)

    @Test fun standardWrite() {
        vendor.write(VendorProtocol.NUC, 0x01020304)
        assertEquals(1, pipe.out.size)
        assertEquals(0x1D00, pipe.out[0].first)
        assertArrayEquals(bytes(0x0D, 0xC1, 4, 3, 2, 1, 0, 0), pipe.out[0].second)
        assertEquals(listOf(0x0200 to 1), pipe.reads)
    }

    @Test fun standardRead() {
        assertEquals(256, vendor.read(VendorProtocol.DEVICE_INFO, 5, 256).size)
        assertArrayEquals(bytes(0x05, 0x84, 5, 0, 0, 0, 1, 0), pipe.out[0].second)
        assertEquals(listOf(0x0200 to 1, 0x1D08 to 256), pipe.reads)
        assertThrows(IllegalArgumentException::class.java) { vendor.read(VendorProtocol.DEVICE_INFO, 5, 257) }
    }

    @Test fun longWrite() {
        vendor.longWrite(VendorProtocol.AUTO_SHUTTER_SET, 2, 180)
        assertEquals(listOf(0x9D00, 0x1D08), pipe.out.map { it.first })
        assertArrayEquals(bytes(0x14, 0xC2, 0, 2, 0, 0, 0, 180), pipe.out[0].second)
        assertArrayEquals(ByteArray(8), pipe.out[1].second)
    }

    @Test fun longRead() {
        pipe.registers[3] = 0x1234
        assertEquals(0x1234, vendor.longReadU16(VendorProtocol.TPD_GET, 3))
        assertArrayEquals(bytes(0x14, 0x85, 0, 3, 0, 0, 0, 0), pipe.out[0].second)
        assertArrayEquals(bytes(0, 0, 0, 0, 0, 0, 0, 2), pipe.out[1].second)
        assertEquals(0x1D10 to 2, pipe.reads.last())
    }

    @Test fun statusHandling() {
        pipe.status += listOf(1, 2, 3, 0)
        vendor.write(VendorProtocol.NUC, 0)
        assertEquals(4, pipe.reads.size)
        pipe.status += 0x05
        assertThrows(VendorException::class.java) { vendor.write(VendorProtocol.NUC, 0) }
        pipe.status += 0xFC // ready: the error bits do not count
        vendor.write(VendorProtocol.NUC, 0)
        pipe.status += List(6000) { 1 }
        val t = time
        assertThrows(VendorException::class.java) { vendor.write(VendorProtocol.NUC, 0) }
        assertTrue(time - t in 5000..5010)
    }

    @Test fun forbiddenCodesNeverReachTheCamera() {
        for (code in listOf(0x0805, 0x8201, 0x4201, 0x0000, 0xC10C, 0x1D00)) {
            assertThrows(VendorException::class.java) { vendor.write(code, 1) }
            assertThrows(VendorException::class.java) { vendor.read(code, 1, 2) }
            assertThrows(VendorException::class.java) { vendor.longWrite(code, 1, 1) }
            assertThrows(VendorException::class.java) { vendor.longRead(code, 1, 2) }
        }
        assertTrue(pipe.out.isEmpty())
    }

    @Test fun openAndCloseSequences() {
        camera.open() // on every connect
        assertEquals(listOf("420C(0)", "410C(1)"), pipe.commands())
        pipe.out.clear()
        camera.nuc()
        assertEquals(listOf("410C(1)", "C10D(0)"), pipe.commands())
        pipe.out.clear()
        camera.close()
        assertEquals(listOf("410C(0)", "420C(1)"), pipe.commands())
        pipe.out.clear()
        assertThrows(VendorException::class.java) { camera.nuc() }
        assertTrue("a calibration would open the shutter", pipe.out.isEmpty())
        camera.open()
        assertFalse(camera.closed)
        camera.nuc()
    }

    @Test fun failedOpenKeepsTheProtection() {
        camera.close()
        pipe.failCode = VendorProtocol.SHUTTER_CONTROL
        assertThrows(VendorException::class.java) { camera.open() }
        assertTrue(camera.closed)
    }

    @Test fun gain() {
        assertTrue(camera.setGain(true))
        assertFalse(camera.setGain(false))
        assertEquals(listOf("C514[5]=1", "8514[5]=0", "C514[5]=0", "8514[5]=0"), pipe.commands())
        pipe.overrideRead = { _, _ -> 1 }
        assertTrue("the camera's own answer counts", camera.setGain(false))
    }

    private fun writes() = pipe.commands().filter { it.startsWith("C214") }

    @Test fun autoShutterOffTouchesOnlyTheSwitch() {
        assertTrue(camera.setAutoShutter(AutoShutterConfig(on = false)))
        assertEquals(listOf("C214[0]=0"), writes())
    }

    @Test fun autoShutterOnIsConfirmed() {
        assertTrue(camera.setAutoShutter(AutoShutterConfig(true, 1, 9999, 1.5f)))
        assertEquals(listOf("C214[1]=5", "C214[2]=655", "C214[3]=54", "C214[4]=54", "C214[0]=1"), writes())
        assertEquals(1, pipe.registers[0])
    }

    @Test fun autoShutterMismatchSwitchesItOff() {
        pipe.overrideRead = { id, v -> if (id == 2) 600 else v }
        assertFalse(camera.setAutoShutter(AutoShutterConfig()))
        assertEquals("C214[0]=0", writes().last())
        assertEquals(0, pipe.registers[0])
    }

    @Test fun autoShutterErrorSwitchesItOff() {
        pipe.failCode = VendorProtocol.AUTO_SHUTTER_GET
        assertThrows(VendorException::class.java) { camera.setAutoShutter(AutoShutterConfig()) }
        assertEquals("C214[0]=0", writes().last())
        assertEquals(0, pipe.registers[0])
    }
}
