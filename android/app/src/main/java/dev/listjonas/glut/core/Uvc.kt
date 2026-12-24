package dev.listjonas.glut.core

/** One usable alternate setting of the video streaming interface. */
data class UvcAlt(val alt: Int, val endpoint: Int, val iso: Boolean, val packetSize: Int, val maxPacket: Int)

data class UvcStream(
    val controlInterface: Int, val streamingInterface: Int, val uvcVersion: Int,
    val formatIndex: Int, val frameIndex: Int, val frameInterval: Int, val alts: List<UvcAlt>,
    /** Frame intervals on offer in units of 100 ns; `range` is min, max, step when the camera accepts anything in between. */
    val intervals: List<Int> = emptyList(), val range: Triple<Int, Int, Int>? = null,
) {
    /** The slowest offer that still reaches `fps`; the camera's own one when nothing fits better. */
    fun intervalFor(fps: Int): Int {
        val own = if (frameInterval > 0) frameInterval else Uvc.DEFAULT_INTERVAL
        val want = 10_000_000 / fps
        if (want <= own) return own
        // 66 667 instead of 66 666: rounding must not rule out a matching rate.
        val limit = want + want / 100
        val r = range
        val best = if (r != null) { if (r.first > limit) null else minOf(r.second, r.first + (limit - r.first) / maxOf(r.third, 1) * maxOf(r.third, 1)) } else intervals.filter { it <= limit }.maxOrNull()
        return maxOf(best ?: own, own)
    }

    val rates: String get() = range?.let { "%.1f–%.1f".format(java.util.Locale.ROOT, 1e7 / it.second, 1e7 / it.first) }
        ?: intervals.joinToString { "%.1f".format(java.util.Locale.ROOT, 1e7 / it) }
}

object Uvc {
    const val DEFAULT_INTERVAL = 400_000
    const val FRAME_BYTES = 256 * 384 * 2
    private val YUY2 = byteArrayOf(0x59, 0x55, 0x59, 0x32, 0, 0, 0x10, 0, 0x80.toByte(), 0, 0, 0xAA.toByte(), 0, 0x38, 0x9B.toByte(), 0x71)

    /** Finds the 256×384 YUY2 stream in the raw device + configuration descriptors. */
    fun parse(d: ByteArray, width: Int = 256, height: Int = 384): UvcStream? {
        var pos = 0
        var ifNum = -1
        var alt = 0
        var video = 0 // 1 = control, 2 = streaming
        var control = 0
        var version = 0x0100
        var yuyFormat = -1
        var found: IntArray? = null // interface, format, frame, interval
        var intervals = emptyList<Int>()
        var range: Triple<Int, Int, Int>? = null
        val alts = ArrayList<Pair<Int, UvcAlt>>()
        while (pos + 2 <= d.size) {
            val len = u8(d, pos)
            if (len < 2 || pos + len > d.size) break
            val type = u8(d, pos + 1)
            when {
                type == 4 && len >= 9 -> {
                    ifNum = u8(d, pos + 2)
                    alt = u8(d, pos + 3)
                    video = if (u8(d, pos + 5) == 0x0E) u8(d, pos + 6) else 0
                    if (video == 1) control = ifNum
                    yuyFormat = -1
                }
                type == 0x24 && video == 1 && len >= 5 && u8(d, pos + 2) == 1 -> version = u16(d, pos + 3)
                type == 0x24 && video == 2 && len >= 21 && u8(d, pos + 2) == 4 ->
                    yuyFormat = if (YUY2.indices.all { d[pos + 5 + it] == YUY2[it] }) u8(d, pos + 3) else -1
                type == 0x24 && video == 2 && len >= 25 && u8(d, pos + 2) == 5 && yuyFormat >= 0 && found == null ->
                    if (u16(d, pos + 5) == width && u16(d, pos + 7) == height) found = intArrayOf(ifNum, yuyFormat, u8(d, pos + 3), i32(d, pos + 21)).also {
                        val kinds = if (len >= 26) u8(d, pos + 25) else 0
                        if (kinds > 0) intervals = (0 until minOf(kinds, (len - 26) / 4)).map { k -> i32(d, pos + 26 + 4 * k) }.filter { v -> v > 0 }
                        else if (len >= 38) range = Triple(i32(d, pos + 26), i32(d, pos + 30), i32(d, pos + 34)).takeIf { r -> r.first in 1..r.second && r.third >= 0 }
                    }
                type == 5 && video == 2 && len >= 7 && u8(d, pos + 2) and 0x80 != 0 -> {
                    val kind = u8(d, pos + 3) and 3
                    val raw = u16(d, pos + 4)
                    if (kind == 1) alts += ifNum to UvcAlt(alt, u8(d, pos + 2), true, (raw and 0x7FF) * (((raw shr 11) and 3) + 1), raw and 0x7FF)
                    if (kind == 2) alts += ifNum to UvcAlt(alt, u8(d, pos + 2), false, raw and 0x7FF, raw and 0x7FF)
                }
            }
            pos += len
        }
        val f = found ?: return null
        val own = alts.filter { it.first == f[0] && it.second.packetSize > 0 }.map { it.second }
        return if (own.isEmpty()) null else UvcStream(control, f[0], version, f[1], f[2], f[3], own, intervals, range)
    }

    /**
     * Order in which alternate settings are tried: the smallest that carries the negotiated payload,
     * then larger ones, then smaller ones from big to small.
     */
    fun candidates(alts: List<UvcAlt>, required: Int): List<UvcAlt> {
        val bulk = alts.filter { !it.iso }
        val iso = alts.filter { it.iso }
        // Payload unknown: the largest setting carries everything.
        if (required <= 0) return bulk + iso.sortedByDescending { it.packetSize }
        return bulk + iso.filter { it.packetSize >= required }.sortedBy { it.packetSize } +
            iso.filter { it.packetSize < required }.sortedByDescending { it.packetSize }
    }

    fun probeLength(uvcVersion: Int) = if (uvcVersion >= 0x0150) 48 else if (uvcVersion >= 0x0110) 34 else 26

    fun probe(s: UvcStream, length: Int, interval: Int = s.frameInterval): ByteArray = ByteArray(length).also {
        it[0] = 1 // keep dwFrameInterval
        it[2] = s.formatIndex.toByte()
        it[3] = s.frameIndex.toByte()
        val iv = if (interval > 0) interval else DEFAULT_INTERVAL
        for (k in 0..3) it[4 + k] = (iv shr (8 * k)).toByte()
        for (k in 0..3) it[18 + k] = (FRAME_BYTES shr (8 * k)).toByte()
    }

    /** dwFrameInterval of a probe answer, 0 = unknown. */
    fun interval(probe: ByteArray) = if (probe.size < 8) 0 else i32(probe, 4)

    /** dwMaxPayloadTransferSize; 0 = unknown. Some firmwares sign-extend a 16-bit value. */
    fun maxPayload(probe: ByteArray): Int {
        if (probe.size < 26) return 0
        val v = i32(probe, 22)
        return if (v ushr 16 == 0xFFFF) v and 0xFFFF else if (v < 0) 0 else v
    }

    /** What to commit: the camera's answer, completed with our request where the answer is short. */
    fun commit(request: ByteArray, answer: ByteArray, received: Int): ByteArray {
        if (received < 26) return request
        return request.copyOf().also { answer.copyInto(it, 0, 0, minOf(received, request.size)) }
    }

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun u16(b: ByteArray, i: Int) = u8(b, i) or (u8(b, i + 1) shl 8)
    private fun i32(b: ByteArray, i: Int) = u16(b, i) or (u16(b, i + 2) shl 16)
}
