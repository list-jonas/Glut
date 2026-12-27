package dev.listjonas.glut.engine

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.HandlerThread
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import dev.listjonas.glut.source.DemoSource
import dev.listjonas.glut.source.Diagnostics
import dev.listjonas.glut.source.EndReason
import dev.listjonas.glut.source.FileSource
import dev.listjonas.glut.source.FrameSink
import dev.listjonas.glut.source.FrameSource
import dev.listjonas.glut.source.SourceKind
import dev.listjonas.glut.source.UsbSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class Phase { NONE, NEEDS_CAMERA, NEEDS_USB, CONNECTING, STREAMING, LOST,
    /** The camera is plugged in, but its stream is stopped so that it can cool down. The last picture stays. */
    STANDBY,
}

data class Connection(val phase: Phase = Phase.NONE, val kind: SourceKind? = null, val name: String = "", val detail: String = "")

/** Owns the current source. All changes happen on one thread, so sources never overlap. */
class SourceManager(private val app: Context, private val engine: Engine, private val shutter: Shutter, private val diag: Diagnostics, private val rate: () -> Int = { 25 }) : FrameSink {
    private val _state = MutableStateFlow(Connection())
    val state: StateFlow<Connection> = _state

    private val handler = Handler(HandlerThread("glut-ctl").apply { start() }.looper)
    private val usb = app.getSystemService(Context.USB_SERVICE) as UsbManager
    private var source: FrameSource? = null
    @Volatile private var current: FrameSource? = null
    @Volatile private var firstFrame = false
    private var foreground = false
    private var wanted: SourceKind? = null // what to restore when coming back to the foreground
    private var file: FileSource? = null
    private var retries = 0
    private var session: SourceKind? = null // whose temperatures the diagnostics collect
    private var asked = false
    /** Keeps the source alive in the background, e.g. while a video is being recorded. */
    @Volatile var keepAlive = false

    /** When the current source delivered its first picture (elapsedRealtime), 0 = none. */
    @Volatile var streamingSince = 0L
        private set

    /** The calibration measures with the camera's own rate. */
    @Volatile var fullRate = false
        set(v) { if (field != v) { field = v; rateChanged() } }
    /** Whether the camera itself can run slower; null = not known yet. */
    val slower = MutableStateFlow<Boolean?>(null)

    val demo: DemoSource? get() = current as? DemoSource

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val d = IntentCompat.getParcelableExtra(i, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            when (i.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> if (d != null && UsbSource.matches(d)) handler.post { asked = false; retries = 0; connectUsb() }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> if (d != null && UsbSource.matches(d)) handler.post { onDetached(d) }
                ACTION_PERMISSION -> handler.post { connectUsb() }
            }
        }
    }

    init {
        ContextCompat.registerReceiver(app, receiver, IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_PERMISSION)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun onForeground() { handler.removeCallbacks(background); handler.post { foreground = true; resume() } }

    /** A short pause is ignored so that permission dialogs and app switches do not interrupt the picture. */
    fun onBackground() { handler.removeCallbacks(background); handler.postDelayed(background, 2000) }

    private val background: Runnable = object : Runnable {
        override fun run() {
            if (keepAlive) { handler.postDelayed(this, 300); return }
            foreground = false
            stopCurrent()
        }
    }

    /** The user came back from a permission dialog or tapped "connect". */
    fun retryUsb() = handler.post { asked = false; retries = 0; connectUsb() }

    /** Looks for the camera without ever showing a dialog. */
    fun poke() = handler.post { if (source == null) connectUsb(prompt = false) }

    fun startDemo() = handler.post { wanted = SourceKind.DEMO; start(DemoSource(app.resources, diag)) }

    fun openFile(f: FileSource) = handler.post { file = f; wanted = SourceKind.FILE; start(f) }

    /** Stops the stream and with it the sensor. */
    fun standby() = handler.post {
        val s = source ?: return@post
        if (s.kind == SourceKind.FILE || keepAlive || _state.value.phase != Phase.STREAMING) return@post
        diag.log("standby")
        quit(s, keepClosed = true)
        engine.paused()
        set(Connection(Phase.STANDBY, s.kind, s.name))
    }

    /** Ends the standby. Gain, calibration and automatic shutter are set up as after plugging in. */
    fun wake() = handler.post {
        if (_state.value.phase != Phase.STANDBY || source != null) return@post
        asked = false
        if (_state.value.kind == SourceKind.DEMO) start(DemoSource(app.resources, diag)) else connectUsb()
    }

    private val again = Runnable { rateChanged() }

    /** Another frame rate is wanted. The stream only starts again when the camera really offers one. */
    fun rateChanged() {
        handler.removeCallbacks(again)
        handler.post {
            val s = source as? UsbSource ?: return@post
            if (!s.differs(wantedRate())) return@post
            if (keepAlive || _state.value.phase != Phase.STREAMING) { handler.postDelayed(again, 1000); return@post }
            quit(s, keepClosed = true)
            connectUsb()
        }
    }

    private fun wantedRate() = if (fullRate) 25 else rate()

    /** Ends demo or file and goes back to the camera. */
    fun leave() = handler.post {
        wanted = null
        file = null
        stopCurrent()
        if (_state.value.phase == Phase.STANDBY) end()
        connectUsb()
    }

    private fun resume() {
        if (source != null) return
        if (device() != null) { connectUsb(); return }
        when (wanted) {
            SourceKind.DEMO -> start(DemoSource(app.resources, diag))
            SourceKind.FILE -> file?.let { f -> start(FileSource(f.name, f.serial, f.thermal, f.lowGain)) }
            else -> connectUsb()
        }
    }

    private fun device(): UsbDevice? = runCatching { usb.deviceList.values.firstOrNull(UsbSource::matches) }.getOrNull()

    private fun connectUsb(prompt: Boolean = true) {
        if (!foreground) return
        val now = source
        if (now?.kind == SourceKind.USB) return
        val d = device()
        if (d == null) {
            if (now == null) set(Connection(if (_state.value.phase == Phase.LOST) Phase.LOST else Phase.NONE, detail = _state.value.detail))
            return
        }
        // A UVC camera can only be opened with the camera permission.
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            if (now == null) set(Connection(Phase.NEEDS_CAMERA))
            return
        }
        if (!usb.hasPermission(d)) {
            if (now == null) set(Connection(Phase.NEEDS_USB))
            // Android may be asking already ("open Glut for this device?"); its answer arrives a moment later.
            if (prompt && !asked) { asked = true; handler.postDelayed({ ask() }, 700) }
            return
        }
        start(UsbSource(usb, d, diag, wantedRate(), shutter.closed) { slower.value = it }) // a plugged-in camera always wins over demo and file
    }

    private fun ask() {
        val d = device() ?: return
        if (!foreground || source?.kind == SourceKind.USB) return
        if (usb.hasPermission(d)) { connectUsb(); return }
        val i = Intent(ACTION_PERMISSION).setPackage(app.packageName)
        usb.requestPermission(d, PendingIntent.getBroadcast(app, 0, i, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }

    private fun onDetached(d: UsbDevice) {
        asked = false
        val s = source as? UsbSource ?: run { if (_state.value.phase == Phase.STANDBY && _state.value.kind == SourceKind.USB) end(); if (source == null && _state.value.phase != Phase.LOST) set(Connection()); return }
        if (s.device.deviceName != d.deviceName) return
        stopCurrent()
        diag.newSession()
        set(Connection(Phase.LOST, SourceKind.USB))
    }

    /** The resting camera is gone or no longer wanted. */
    private fun end() {
        shutter.detach()
        engine.reset()
        diag.newSession()
        set(Connection())
    }

    private fun set(c: Connection) {
        _state.value = c
        diag.running(c.phase == Phase.STREAMING, c.phase == Phase.STANDBY)
    }

    private fun start(s: FrameSource) {
        stopCurrent()
        val was = _state.value
        if (was.phase == Phase.STANDBY && was.kind != s.kind) shutter.detach()
        if (s.kind != session) { session = s.kind; diag.newSession() }
        if (!foreground) return
        diag.clearDevice()
        diag.source = s.name
        engine.reset()
        engine.correctShading = s.kind != SourceKind.FILE
        engine.serial = { s.serial }
        source = s
        current = s
        firstFrame = true
        set(Connection(Phase.CONNECTING, s.kind, s.name))
        s.start(this)
    }

    private fun stopCurrent() {
        val s = source ?: return
        quit(s, keepClosed = false)
        engine.reset()
        set(Connection())
    }

    private fun quit(s: FrameSource, keepClosed: Boolean) {
        source = null
        current = null
        streamingSince = 0
        val closed = keepClosed && shutter.closed
        shutter.detach(closed)
        if (s is UsbSource) s.stop(closed) else s.stop()
    }

    override fun onFrame(raw: ShortArray, timestampMs: Long, flags: Int) {
        val s = current ?: return
        if (firstFrame) {
            firstFrame = false
            streamingSince = android.os.SystemClock.elapsedRealtime()
            handler.post {
                if (source !== s) return@post
                retries = 0
                set(Connection(Phase.STREAMING, s.kind, s.name))
                shutter.attach(s.control)
            }
        }
        engine.offer(raw, timestampMs, flags)
    }

    override fun onEnded(source: FrameSource, reason: EndReason, detail: String) {
        handler.post {
            if (this.source !== source) return@post // stopped on purpose
            stopCurrent()
            set(Connection(Phase.LOST, SourceKind.USB, detail = if (reason == EndReason.UNPLUGGED) "" else detail))
            // A loose plug may be back before Android reports it.
            if (reason == EndReason.UNPLUGGED) { handler.postDelayed({ if (this.source == null) connectUsb(prompt = false) }, 1500); return@post }
            // Still plugged in: come back on our own, a little slower each time.
            diag.reconnects++
            retries++
            handler.postDelayed({ connectUsb() }, (500L * retries).coerceAtMost(5000L))
        }
    }

    companion object { private const val ACTION_PERMISSION = "dev.listjonas.glut.USB_PERMISSION" }
}
