package dev.listjonas.glut.core

/** Raw EP0 access. Both return the number of bytes transferred or a negative value. */
interface ControlPipe {
    fun out(mailbox: Int, data: ByteArray, length: Int): Int
    fun read(mailbox: Int, data: ByteArray, length: Int): Int
}

class VendorException(message: String) : Exception(message)

/** Mailbox command protocol on EP0 (request 0x45 out / 0x44 in, wValue 0x0078). */
class VendorProtocol(
    private val pipe: ControlPipe,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val status = ByteArray(1)

    fun waitReady() {
        val end = now() + TIMEOUT_MS
        while (true) {
            if (pipe.read(MB_STATUS, status, 1) != 1) throw VendorException("status read failed")
            val s = status[0].toInt() and 0xFF
            if (s and 0x03 == 0) return
            if (s and 0xFC != 0) throw VendorException("status 0x%02X".format(s))
            if (now() > end) throw VendorException("timeout")
            sleep(1)
        }
    }

    fun write(code: Int, param: Long) {
        refuseForbidden(code)
        send(MB_HEADER, standardHeader(code, param, 0))
        waitReady()
    }

    fun read(code: Int, param: Long, length: Int): ByteArray {
        refuseForbidden(code)
        require(length in 1..256)
        send(MB_HEADER, standardHeader(code, param, length))
        waitReady()
        return receive(MB_DATA, length)
    }

    fun longWrite(code: Int, p1: Int, p2: Long) {
        refuseForbidden(code)
        send(MB_HEADER_LONG, longHeader(code, p1, p2))
        send(MB_DATA, longData(0, 0))
        waitReady()
    }

    fun longRead(code: Int, p1: Int, length: Int): ByteArray {
        refuseForbidden(code)
        send(MB_HEADER_LONG, longHeader(code, p1, 0))
        send(MB_DATA, longData(0, length.toLong()))
        waitReady()
        return receive(MB_LONG_RESULT, length)
    }

    fun longReadU16(code: Int, p1: Int): Int = u16be(longRead(code, p1, 2))
    fun readU16(code: Int, param: Long): Int = u16be(read(code, param, 2))

    private fun send(mailbox: Int, d: ByteArray) {
        val n = pipe.out(mailbox, d, d.size)
        if (n != d.size) throw VendorException("write to 0x%04X failed (%d)".format(mailbox, n))
    }

    private fun receive(mailbox: Int, length: Int): ByteArray {
        val b = ByteArray(length)
        val n = pipe.read(mailbox, b, length)
        if (n != length) throw VendorException("read from 0x%04X failed (%d)".format(mailbox, n))
        return b
    }

    /** Anything that could write flash, reset to ROM or persist settings never leaves the app. */
    private fun refuseForbidden(code: Int) {
        if (code !in ALLOWED) throw VendorException("command 0x%04X is not allowed".format(code))
    }

    companion object {
        const val REQ_TYPE_OUT = 0x41
        const val REQ_OUT = 0x45
        const val REQ_TYPE_IN = 0xC1
        const val REQ_IN = 0x44
        const val W_VALUE = 0x0078
        const val MB_STATUS = 0x0200
        const val MB_HEADER = 0x1D00
        const val MB_HEADER_LONG = 0x9D00
        const val MB_DATA = 0x1D08
        const val MB_LONG_RESULT = 0x1D10
        const val TIMEOUT_MS = 5000L

        const val DEVICE_INFO = 0x8405
        const val VTEMP = 0x8B0D
        const val SHUTTER_CONTROL = 0x410C
        const val SHUTTER_STATE = 0x830C
        const val SHUTTER_MOVE = 0x420C
        const val NUC = 0xC10D
        const val AUTO_SHUTTER_SET = 0xC214
        const val AUTO_SHUTTER_GET = 0x8214
        const val TPD_SET = 0xC514
        const val TPD_GET = 0x8514
        private val ALLOWED = setOf(
            DEVICE_INFO, VTEMP, SHUTTER_CONTROL, SHUTTER_STATE, SHUTTER_MOVE, NUC,
            AUTO_SHUTTER_SET, AUTO_SHUTTER_GET, TPD_SET, TPD_GET,
        )

        fun standardHeader(code: Int, param: Long, length: Int) = byteArrayOf(
            code.toByte(), (code shr 8).toByte(),
            param.toByte(), (param shr 8).toByte(), (param shr 16).toByte(), (param shr 24).toByte(),
            (length shr 8).toByte(), length.toByte(),
        )

        fun longHeader(code: Int, p1: Int, p2: Long) = byteArrayOf(
            code.toByte(), (code shr 8).toByte(),
            (p1 shr 8).toByte(), p1.toByte(),
            (p2 shr 24).toByte(), (p2 shr 16).toByte(), (p2 shr 8).toByte(), p2.toByte(),
        )

        fun longData(p3: Long, p4: Long) = byteArrayOf(
            (p3 shr 24).toByte(), (p3 shr 16).toByte(), (p3 shr 8).toByte(), p3.toByte(),
            (p4 shr 24).toByte(), (p4 shr 16).toByte(), (p4 shr 8).toByte(), p4.toByte(),
        )

        fun u16be(b: ByteArray) = ((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)
    }
}

/** Registers of the camera's own auto shutter. Switching off touches only the switch itself. */
fun autoShutterRegisters(c: AutoShutterConfig): List<Pair<Int, Int>> {
    if (!c.on) return listOf(0 to 0)
    val drift = (c.driftC * VTEMP_PER_C).toInt().coerceIn(1, 65535)
    return listOf(1 to c.minS.coerceIn(5, 655), 2 to c.maxS.coerceIn(5, 655), 3 to drift, 4 to drift, 0 to 1)
}

/** Command sequences of the P2 Pro. Runs on one thread. */
class CameraCommands(private val vendor: VendorProtocol) {
    /** Protective closure: nothing else may open the shutter while this is set. */
    @Volatile var closed = false
        private set

    fun nuc() {
        if (closed) throw VendorException("shutter is closed for protection")
        vendor.write(VendorProtocol.SHUTTER_CONTROL, 1)
        vendor.write(VendorProtocol.NUC, 0)
    }

    fun close() {
        closed = true
        vendor.write(VendorProtocol.SHUTTER_CONTROL, 0)
        vendor.write(VendorProtocol.SHUTTER_MOVE, 1)
    }

    /** Also sent on every connect: a camera may still be closed from before. */
    fun open() {
        vendor.write(VendorProtocol.SHUTTER_MOVE, 0)
        vendor.write(VendorProtocol.SHUTTER_CONTROL, 1)
        closed = false
    }

    /** @return the gain the camera reports: true = high. */
    fun setGain(high: Boolean): Boolean {
        vendor.longWrite(VendorProtocol.TPD_SET, 5, if (high) 1 else 0)
        return vendor.longReadU16(VendorProtocol.TPD_GET, 5) != 0
    }

    /**
     * Writes and verifies the camera's schedule. Unless every value reads back, the camera's own schedule is
     * switched off again, so it never runs next to the app's.
     */
    fun setAutoShutter(c: AutoShutterConfig, report: (List<Pair<Int, Int>>, List<Int>) -> Unit = { _, _ -> }): Boolean {
        val regs = autoShutterRegisters(c)
        var ok = false
        try {
            regs.forEach { (id, v) -> vendor.longWrite(VendorProtocol.AUTO_SHUTTER_SET, id, v.toLong()) }
            val back = regs.map { (id, _) -> vendor.longReadU16(VendorProtocol.AUTO_SHUTTER_GET, id) }
            report(regs, back)
            ok = back == regs.map { it.second }
        } finally {
            if (!ok && c.on) runCatching { vendor.longWrite(VendorProtocol.AUTO_SHUTTER_SET, 0, 0) }
        }
        return ok
    }
}
