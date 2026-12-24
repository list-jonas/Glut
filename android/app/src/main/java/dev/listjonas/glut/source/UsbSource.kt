package dev.listjonas.glut.source

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Process
import android.os.SystemClock
import dev.listjonas.glut.core.AutoShutterConfig
import dev.listjonas.glut.core.CameraCommands
import dev.listjonas.glut.core.ControlPipe
import dev.listjonas.glut.core.N
import dev.listjonas.glut.core.Uvc
import dev.listjonas.glut.core.UvcAlt
import dev.listjonas.glut.core.UvcStream
import dev.listjonas.glut.core.VendorProtocol
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The camera on the USB port. One thread negotiates, streams and tears down; vendor commands run on a
 * second, serial queue. The connection is closed only after both have let go of it.
 */
class UsbSource(
    private val manager: UsbManager, val device: UsbDevice, private val diag: Diagnostics,
    /** Pictures per second that are enough. */
    private val fps: Int = 25,
    /** The shutter was closed on purpose before a pause and stays closed. */
    private val keepClosed: Boolean = false,
    /** Tells whether the camera itself can run slower. */
    private val onRates: (Boolean) -> Unit = {},
) : FrameSource, ControlPipe {
    override val kind = SourceKind.USB
    override val name = "P2 Pro"
    @Volatile override var serial = ""
        private set
    override val control: CameraControl = Commands()

    @Volatile private var running = false
    @Volatile private var lowGain = false
    @Volatile private var holdUntil = 0L
    private var worker: Thread? = null
    private val connectionLock = Any()
    private var connection: UsbDeviceConnection? = null
    private val queue = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue()) { r -> Thread(r, "glut-usb-cmd") }
    private val vendor = VendorProtocol(this)
    private val camera = CameraCommands(vendor)

    override fun start(sink: FrameSink) {
        running = true
        worker = thread(name = "glut-usb") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            var reason = EndReason.FAILED
            var detail = ""
            try {
                reason = stream(sink)
            } catch (e: Exception) {
                detail = e.message ?: e.javaClass.simpleName
                diag.log("USB: $detail")
            }
            running = false
            queue.shutdownNow().forEach { (it as? Task)?.onFail?.invoke() }
            queue.awaitTermination(1500, TimeUnit.MILLISECONDS)
            closeConnection()
            sink.onEnded(this, reason, detail)
        }
    }

    override fun stop() = stop(false)

    private var offers: UvcStream? = null

    /** Whether another rate means another agreement with the camera. */
    fun differs(fps: Int): Boolean = offers?.let { !rateRefused && it.intervalFor(fps) != it.intervalFor(this.fps) } == true

    fun stop(leaveClosed: Boolean) {
        if (running && camera.closed && !leaveClosed) {
            // Do not leave the camera behind with a closed shutter.
            val done = CountDownLatch(1)
            submit("open shutter", { done.countDown() }) { camera.open(); done.countDown(); "" }
            done.await(1500, TimeUnit.MILLISECONDS)
        }
        running = false
        if (Thread.currentThread() !== worker) worker?.join(4000)
    }

    private fun closeConnection() = synchronized(connectionLock) {
        connection?.close()
        connection = null
    }

    private fun interfaces(id: Int): List<UsbInterface> = (0 until device.interfaceCount).map { device.getInterface(it) }.filter { it.id == id }

    private fun stream(sink: FrameSink): EndReason {
        val c = manager.openDevice(device) ?: throw IllegalStateException("cannot open the device")
        synchronized(connectionLock) { connection = c }
        val raw = c.rawDescriptors ?: ByteArray(0)
        diag.descriptors = describe(raw)
        val s = Uvc.parse(raw) ?: throw IllegalStateException("no 256×384 YUY2 stream in the descriptors")
        val claimed = ArrayList<UsbInterface>()
        try {
            // Force detaches the kernel's uvcvideo driver when the phone has one.
            for (id in listOf(s.controlInterface, s.streamingInterface).distinct()) {
                val i = interfaces(id).minByOrNull { it.alternateSetting } ?: continue
                if (c.claimInterface(i, true)) claimed += i
                else if (id == s.streamingInterface) throw IllegalStateException("interface $id is in use by another app")
            }
            val own = s.intervalFor(25)
            offers = s
            diag.setInfo("frame rates offered", s.rates.ifEmpty { "–" })
            onRates(!rateRefused && s.intervalFor(5) != own)
            val wanted = if (rateRefused) own else s.intervalFor(fps)
            if (wanted != own) {
                val r = try { run(c, s, wanted, 2, sink) } catch (e: IllegalStateException) { diag.log("USB: ${e.message}"); null }
                if (r != null || !running) return r ?: EndReason.FAILED
                diag.log("USB: no picture at the lower rate, back to the camera's own")
                refuseRate()
            }
            return run(c, s, own, Int.MAX_VALUE, sink) ?: EndReason.FAILED
        } finally {
            claimed.forEach { runCatching { c.releaseInterface(it) } }
        }
    }

    private fun refuseRate() { rateRefused = true; onRates(false); diag.setInfo("lower rate", "refused by the camera") }

    /** @return why streaming ended, or null when no setting delivered a picture. */
    private fun run(c: UsbDeviceConnection, s: UvcStream, interval: Int, tries: Int, sink: FrameSink): EndReason? {
            var payload = negotiate(c, s, interval)
            val single = interfaces(s.streamingInterface).size == 1
            for ((n, alt) in Uvc.candidates(s.alts, payload).take(tries).withIndex()) {
                if (!running) return EndReason.FAILED
                // A setting that never delivered a picture is followed by the next one, after a fresh negotiation.
                if (n > 0) {
                    if (!single) interfaces(s.streamingInterface).firstOrNull { it.alternateSetting == 0 }?.let(c::setInterface)
                    payload = negotiate(c, s, interval)
                }
                streamAlt(c, s, alt, payload, sink, single, interval)?.let { return it }
            }
            return null
    }

    /** UVC probe/commit. Returns dwMaxPayloadTransferSize, 0 when the camera does not say. */
    private fun negotiate(c: UsbDeviceConnection, s: UvcStream, interval: Int): Int {
        for (len in listOf(Uvc.probeLength(s.uvcVersion), 26, 34).distinct()) {
            check(running) { "stopped" }
            val p = Uvc.probe(s, len, interval)
            if (setCur(c, s, 1, p) != len) { diag.log("UVC: probe with $len bytes rejected"); continue }
            val back = ByteArray(len)
            val n = c.controlTransfer(0xA1, 0x81, 1 shl 8, s.streamingInterface, back, len, 1000)
            check(running) { "stopped" }
            val commit = Uvc.commit(p, back, n)
            if (setCur(c, s, 2, commit) == len) {
                val payload = if (n >= 26) Uvc.maxPayload(back) else 0
                diag.log("UVC: commit ok, answer $n bytes, payload ${if (payload == 0) "unknown" else payload}, interval $interval → ${if (n >= 8) Uvc.interval(back) else "?"}")
                return payload
            }
            diag.log("UVC: commit with $len bytes rejected")
        }
        throw IllegalStateException("the camera rejects the picture format")
    }

    private fun setCur(c: UsbDeviceConnection, s: UvcStream, selector: Int, data: ByteArray) =
        c.controlTransfer(0x21, 0x01, selector shl 8, s.streamingInterface, data, data.size, 1000)

    /** @return why streaming ended, or null when this setting never delivered a picture. */
    private fun streamAlt(c: UsbDeviceConnection, s: UvcStream, alt: UvcAlt, payload: Int, sink: FrameSink, single: Boolean, interval: Int): EndReason? {
        val itf = interfaces(s.streamingInterface).firstOrNull { it.alternateSetting == alt.alt } ?: return null
        val idle = interfaces(s.streamingInterface).firstOrNull { it.alternateSetting == 0 }
        // With a single setting, SET_INTERFACE after COMMIT would only reset the negotiated stream.
        if (!single && !c.setInterface(itf)) { diag.log("USB: alternate setting ${alt.alt} rejected"); return null }
        diag.stream = "${if (alt.iso) "isochronous" else "bulk"}, interface ${s.streamingInterface} alt ${alt.alt}, " +
            "endpoint 0x%02X, packet %d, payload %d, UVC %x.%02x".format(alt.endpoint, alt.packetSize, payload, s.uvcVersion shr 8, s.uvcVersion and 0xFF)
        val h = UsbNative.open(c.fileDescriptor, alt.endpoint, alt.iso, alt.packetSize, payload, Uvc.FRAME_BYTES)
        if (h in -4096L..0L) {
            diag.log("USB: stream start failed on alt ${alt.alt}, errno ${-h}")
            if (h == -19L) return EndReason.UNPLUGGED
            return null
        }
        diag.log("USB: streaming, ${diag.stream}")
        val buffer = ByteBuffer.allocateDirect(Uvc.FRAME_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        buffer.position(N * 2)
        val thermal = buffer.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val frame = ShortArray(N)
        val stats = IntArray(7)
        val started = SystemClock.elapsedRealtime()
        var lastFrame = started
        var any = false
        var identical = 0
        var signature = 0L
        var first = 0L
        var counted = 0
        try {
            while (running) {
                val r = UsbNative.read(h, buffer, 250)
                val now = SystemClock.elapsedRealtime()
                UsbNative.stats(h, stats)
                // Data without a picture deserves patience, silence does not.
                val firstFrameMs = if (stats[5] > 0) 15_000 else 4_000
                diag.good = stats[0]; diag.dropped = stats[1]; diag.payloadErrors = stats[2]; diag.urbErrors = stats[3]; diag.lastErrno = stats[4]
                when (r) {
                    UsbNative.FRAME -> {
                        lastFrame = now
                        // Does the camera keep to the rate it agreed to? Measured once it has settled.
                        if (first == 0L) first = now
                        if (counted >= 0 && now - first > 2000) {
                            counted++
                            if (now - first > 7000) {
                                val real = counted / 5f
                                diag.setInfo("camera rate", "%.1f measured, %.1f agreed".format(java.util.Locale.ROOT, real, 1e7f / interval))
                                if (interval > s.intervalFor(25) && real > 1.25e7f / interval) { diag.log("USB: the camera ignores the lower rate"); refuseRate() }
                                counted = -1
                            }
                        }
                        thermal.position(0)
                        thermal.get(frame)
                        if (!any) { any = true; diag.log("USB: first picture after ${now - started} ms"); onStreaming() }
                        // Real frames always differ by noise; repeated ones mean the shutter is closed.
                        val sig = signature(frame)
                        identical = if (sig == signature) identical + 1 else 0
                        signature = sig
                        var flags = if (lowGain) FrameSink.LOW_GAIN else 0
                        if (now < holdUntil || identical >= 2) flags = flags or FrameSink.CALIBRATING
                        sink.onFrame(frame, now, flags)
                    }
                    UsbNative.TIMEOUT -> {
                        if (!any && now - started > firstFrameMs) {
                            diag.log("USB: no picture on alt ${alt.alt} (${stats[5]} kB received)")
                            return null
                        }
                        if (any && now - lastFrame > STALL_MS) { diag.log("USB: stream stalled"); return EndReason.STALLED }
                    }
                    UsbNative.GONE -> { diag.log("USB: camera unplugged"); return EndReason.UNPLUGGED }
                    else -> { diag.log("USB: stream failed, errno ${stats[4]}"); return EndReason.STALLED }
                }
                // Frames may keep coming in pieces only; that is a stall as well.
                if (any && now - lastFrame > STALL_MS) { diag.log("USB: no complete picture for 5 s"); return EndReason.STALLED }
                if (!any && now - started > firstFrameMs) { diag.log("USB: no complete picture on alt ${alt.alt}"); return null }
            }
            return EndReason.FAILED
        } finally {
            UsbNative.close(h)
            if (!single) idle?.let { runCatching { c.setInterface(it) } }
        }
    }

    private fun signature(f: ShortArray): Long {
        var h = 1L
        var i = 0
        while (i < N) { h = h * 31 + f[i]; i += 13 }
        return h
    }

    private fun describe(d: ByteArray): String {
        val s = Uvc.parse(d)
        return buildString {
            append("%04X:%04X".format(device.vendorId, device.productId)).append(' ').append(device.productName ?: "").append('\n')
            if (s != null) {
                append("UVC format ${s.formatIndex} frame ${s.frameIndex} interval ${s.frameInterval}\n")
                s.alts.forEach { append("alt ${it.alt}: ${if (it.iso) "iso" else "bulk"} 0x%02X %d bytes\n".format(it.endpoint, it.packetSize)) }
            }
            append(d.joinToString("") { "%02x".format(it) }.chunked(64).joinToString("\n"))
        }
    }

    // ---- vendor commands -------------------------------------------------------------------------

    override fun out(mailbox: Int, data: ByteArray, length: Int): Int = synchronized(connectionLock) {
        connection?.controlTransfer(VendorProtocol.REQ_TYPE_OUT, VendorProtocol.REQ_OUT, VendorProtocol.W_VALUE, mailbox, data, length, 1000) ?: -1
    }

    override fun read(mailbox: Int, data: ByteArray, length: Int): Int = synchronized(connectionLock) {
        connection?.controlTransfer(VendorProtocol.REQ_TYPE_IN, VendorProtocol.REQ_IN, VendorProtocol.W_VALUE, mailbox, data, length, 1000) ?: -1
    }

    private class Task(val onFail: () -> Unit, private val work: () -> Boolean) : Runnable {
        override fun run() { if (!work()) onFail() }
    }

    /** Queues a command; it is tried twice. `onFail` runs when it fails for good or never gets its turn. */
    private fun submit(name: String, onFail: () -> Unit = {}, work: () -> String) {
        val task = Task(onFail) {
            var ok = false
            var attempt = 0
            while (!ok && attempt < 2 && running) {
                try {
                    val t = SystemClock.elapsedRealtime()
                    val r = work()
                    diag.log("$name: ok${if (r.isEmpty()) "" else ", $r"} (${SystemClock.elapsedRealtime() - t} ms)")
                    ok = true
                } catch (_: InterruptedException) {
                    break
                } catch (e: Exception) {
                    attempt++
                    diag.log("$name: ${e.message}${if (attempt == 1) ", trying again" else ""}")
                }
            }
            ok
        }
        try { queue.execute(task) } catch (_: RejectedExecutionException) { onFail() }
    }

    /** Cameras that do not tell their number still need a stable name for their surface profiles. */
    private fun fallbackSerial() = runCatching { device.serialNumber }.getOrNull()?.takeIf { it.isNotBlank() } ?: "P2Pro"

    /** First commands once pictures arrive: identify the camera, then switch off its own corrections. */
    private fun onStreaming() {
        if (!keepClosed) submit("open shutter") { camera.open(); "" }
        for ((key, param, len) in listOf(Triple("chip", 0L, 8), Triple("firmware date", 1L, 8), Triple("firmware", 5L, 50), Triple("part number", 6L, 48), Triple("serial", 7L, 16))) {
            submit("info $key", { if (key == "serial" && serial.isEmpty()) serial = fallbackSerial() }) {
                val text = vendor.read(VendorProtocol.DEVICE_INFO, param, len).takeWhile { it != 0.toByte() }
                    .map { (it.toInt() and 0xFF).toChar() }.filter { it in ' '..'~' }.joinToString("").trim()
                diag.setInfo(key, text)
                if (key == "serial") serial = text.ifEmpty { fallbackSerial() }
                text
            }
        }
        for ((name, id, value) in listOf(Triple("distance", 0, 41), Triple("emissivity", 3, 128), Triple("transmittance", 4, 128))) {
            submit("neutral $name") {
                vendor.longWrite(VendorProtocol.TPD_SET, id, value.toLong())
                val back = vendor.longReadU16(VendorProtocol.TPD_GET, id)
                diag.setInfo("camera $name", "$back" + if (back == value) "" else " (wanted $value)")
                "read back $back"
            }
        }
    }

    private inner class Commands : CameraControl {
        private fun hold(ms: Long) { holdUntil = SystemClock.elapsedRealtime() + ms }

        override fun nuc(done: (Boolean) -> Unit) {
            if (camera.closed) return done(false)
            submit("NUC", { done(false) }) {
                hold(1500)
                camera.nuc()
                hold(700)
                done(true)
                ""
            }
        }

        override fun setGain(high: Boolean, done: (Boolean) -> Unit) = submit("gain ${if (high) "high" else "low"}", { done(false) }) {
            hold(1500)
            val real = camera.setGain(high)
            lowGain = !real
            diag.setInfo("camera gain", if (real) "high" else "low")
            done(real == high)
            "camera reports ${if (real) "high" else "low"}"
        }

        override fun setAutoShutter(c: AutoShutterConfig, done: (Boolean) -> Unit) = submit("auto shutter ${if (c.on) "on" else "off"}", { done(false) }) {
            val ok = camera.setAutoShutter(c) { regs, back ->
                diag.setInfo("auto shutter registers", regs.indices.joinToString { "${regs[it].first}=${back[it]}/${regs[it].second}" })
            }
            done(ok)
            if (ok) "confirmed" else "reads back differently"
        }

        override fun setShutterClosed(closed: Boolean, done: (Boolean) -> Unit) = submit(if (closed) "close shutter" else "open shutter", { done(false) }) {
            if (closed) camera.close() else {
                camera.open()
                hold(1500)
                camera.nuc()
                hold(700)
            }
            val state = runCatching { vendor.read(VendorProtocol.SHUTTER_STATE, 0, 2) }.getOrNull()
            done(true)
            state?.let { "state ${it[0]}/${it[1]}" } ?: ""
        }

        override fun readVtemp(done: (Int?) -> Unit) {
            val task = Task({ done(null) }) {
                val v = runCatching { vendor.readU16(VendorProtocol.VTEMP, 0) }.getOrNull()
                diag.vtemp = v
                if (v != null) done(v)
                v != null
            }
            try { queue.execute(task) } catch (_: RejectedExecutionException) { done(null) }
        }
    }

    companion object {
        const val VENDOR = 0x0BDA
        const val PRODUCT = 0x5830
        const val STALL_MS = 5000L
        /** The camera has rejected or ignored a lower rate; it is not asked again until the app restarts. */
        @Volatile private var rateRefused = false

        fun matches(d: UsbDevice) = d.vendorId == VENDOR && d.productId == PRODUCT &&
            (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_VIDEO }
    }
}
