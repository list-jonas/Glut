package dev.listjonas.glut.source

import java.nio.ByteBuffer

/** See usb_stream.c. One thread owns a handle. */
internal object UsbNative {
    const val TIMEOUT = 0
    const val FRAME = 1
    const val GONE = -1

    init { System.loadLibrary("glutusb") }

    /** @return handle, or a negative errno, or 0 when out of memory. */
    @JvmStatic external fun open(fd: Int, endpoint: Int, iso: Boolean, packetSize: Int, maxPayload: Int, frameSize: Int): Long
    @JvmStatic external fun read(handle: Long, out: ByteBuffer, timeoutMs: Int): Int
    @JvmStatic external fun stats(handle: Long, out: IntArray)
    @JvmStatic external fun close(handle: Long)
}
