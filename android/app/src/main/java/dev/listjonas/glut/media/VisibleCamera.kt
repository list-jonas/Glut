package dev.listjonas.glut.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import androidx.core.content.ContextCompat
import dev.listjonas.glut.core.THERMAL_HFOV
import dev.listjonas.glut.core.THERMAL_VFOV
import dev.listjonas.glut.gl.LiveGl
import dev.listjonas.glut.source.DemoScene
import dev.listjonas.glut.source.Diagnostics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.tan

/** Field of view of the open lens in the camera's natural (portrait) orientation. */
data class VisibleInfo(val lens: String, val tanX: Float, val tanY: Float, val drawn: Boolean = false, val front: Boolean = false)

/**
 * The phone's own camera as the visible half of the fusion modes. For the demo a drawn picture of the
 * same scene takes its place, so every mode can be tried without a camera.
 */
class VisibleCamera(private val app: Context, private val gl: LiveGl, private val diag: Diagnostics) {
    private val _info = MutableStateFlow<VisibleInfo?>(null)
    val info: StateFlow<VisibleInfo?> = _info
    /** The lens could not be opened, e.g. because another app is using it. It is retried when it becomes free. */
    private val _failed = MutableStateFlow(false)
    val failed: StateFlow<Boolean> = _failed
    private var retry: Pair<Boolean, Boolean>? = null
    private val handler = Handler(HandlerThread("glut-camera").apply { start() }.looper)
    private val manager = app.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var surface: Surface? = null
    private var want: String? = null // "back", "front", "demo"
    private var generation = 0
    private var drawing = false

    fun permitted() = ContextCompat.checkSelfPermission(app, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun available(front: Boolean) = lens(front) != null

    init {
        runCatching {
            manager.registerAvailabilityCallback(object : CameraManager.AvailabilityCallback() {
                override fun onCameraAvailable(id: String) {
                    // Closing the lens after a failure reports it as available, too: without a limit this would go round in circles.
                    if (retry == null || !_failed.value || attempts >= MAX_ATTEMPTS) return
                    attempts++
                    handler.removeCallbacks(again)
                    handler.postDelayed(again, 1000L * attempts)
                }
            }, handler)
        }
    }

    private var attempts = 0
    private val again = Runnable { val r = retry; if (r != null && _failed.value) reopen(r.first, r.second) }

    private fun fail(why: String) {
        diag.log("visible camera: $why")
        val r = retry
        shut()
        retry = r
        _failed.value = true
    }

    /** `demo` draws the synthetic scene. Calling again with the same arguments does nothing. */
    fun open(front: Boolean, demo: Boolean) = handler.post { attempts = 0; reopen(front, demo) }

    private fun reopen(front: Boolean, demo: Boolean) {
        val w = if (demo) "demo" else if (front) "front" else "back"
        if (w == want) return
        shut()
        if (!demo && !permitted()) return
        want = w
        retry = front to demo
        _failed.value = false
        try {
            if (demo) openDemo() else openLens(front)
        } catch (e: Exception) {
            fail("$e")
        }
    }

    fun close() = handler.post { retry = null; _failed.value = false; shut() }

    private fun shut() {
        if (want == null) return
        want = null
        generation++
        drawing = false
        _info.value = null
        runCatching { session?.close() }
        runCatching { device?.close() }
        session = null
        device = null
        surface?.release()
        surface = null
        gl.closeVisible()
    }

    private fun lens(front: Boolean): String? = runCatching {
        val facing = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        manager.cameraIdList.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == facing }
    }.getOrNull()

    private fun openLens(front: Boolean) {
        val g = generation
        val id = lens(front) ?: return fail("no lens")
        val c = manager.getCameraCharacteristics(id)
        val sizes = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(SurfaceTexture::class.java).orEmpty()
        val size = sizes.filter { abs(it.width / it.height.toFloat() - 4f / 3f) < 0.02f && it.width <= 1600 }.maxByOrNull { it.width }
            ?: sizes.filter { it.width <= 1920 }.maxByOrNull { it.width } ?: return fail("no picture size")
        val f = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 4.3f
        val chip = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val long = (chip?.width ?: 5.6f) / 2 / f
        // Streams with another shape than the chip are cropped in height.
        val short = long * size.height / size.width
        val upright = (c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90) % 180 != 0
        gl.openVisible(size.width, size.height) { st ->
            handler.post {
                if (g != generation || want == null) return@post
                val s = Surface(st)
                surface = s
                try {
                    openDevice(id, s, g) { _info.value = VisibleInfo(id, if (upright) short else long, if (upright) long else short, front = front) }
                } catch (e: Exception) {
                    fail("$e")
                }
            }
        }
    }

    @Suppress("DEPRECATION") // the session API without executors works on every supported version
    private fun openDevice(id: String, s: Surface, g: Int, ready: () -> Unit) {
        if (!permitted()) return
        try {
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    if (g != generation) { d.close(); return }
                    device = d
                    try { startSession(d, s, g, ready) } catch (e: Exception) { fail("$e") }
                }

                override fun onDisconnected(d: CameraDevice) { d.close(); handler.post { if (g == generation) fail("taken by another app") } }
                override fun onError(d: CameraDevice, error: Int) { d.close(); handler.post { if (g == generation) fail("error $error") } }
            }, handler)
        } catch (e: SecurityException) {
            fail("no permission")
        }
    }

    @Suppress("DEPRECATION")
    private fun startSession(d: CameraDevice, s: Surface, g: Int, ready: () -> Unit) {
                    d.createCaptureSession(listOf(s), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(c: CameraCaptureSession) {
                            if (g != generation) return
                            session = c
                            try {
                                val r = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                    addTarget(s)
                                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                }
                                c.setRepeatingRequest(r.build(), null, handler)
                                attempts = 0
                                ready()
                            } catch (e: Exception) {
                                fail("$e")
                            }
                        }

                        override fun onConfigureFailed(c: CameraCaptureSession) { if (g == generation) fail("session failed") }
                    }, handler)
    }

    // ---- drawn picture for the demo ----------------------------------------------------------------

    private fun openDemo() {
        val g = generation
        val w = 1024
        val h = 768
        gl.openVisible(w, h) { st ->
            handler.post {
                if (g != generation) return@post
                val s = Surface(st)
                surface = s
                drawing = true
                // Wider than the thermal picture, like a real phone lens.
                _info.value = VisibleInfo("demo", tan(Math.toRadians(THERMAL_HFOV / 2)).toFloat() * MARGIN, tan(Math.toRadians(THERMAL_VFOV / 2)).toFloat() * MARGIN, drawn = true)
                val tick = object : Runnable {
                    override fun run() {
                        if (!drawing || g != generation) return
                        val c = runCatching { s.lockCanvas(null) }.getOrNull() ?: return
                        paintDemo(c)
                        runCatching { s.unlockCanvasAndPost(c) }
                        handler.postDelayed(this, 60)
                    }
                }
                tick.run()
            }
        }
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    private fun paintDemo(c: Canvas) {
        val t = DemoScene.time((SystemClock.elapsedRealtime() - demoStart()) / 1000f)
        c.save()
        c.translate(c.width / 2f, c.height / 2f)
        val k = c.width / 256f / MARGIN
        c.scale(k, k)
        c.translate(-128f, -96f)
        fun fill(color: Int) { paint.style = Paint.Style.FILL; paint.shader = null; paint.color = color }
        fill(0xFFB9C0C4.toInt()); c.drawRect(-60f, -50f, 320f, 135f, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 0.8f; paint.color = 0xFFA4ACB1.toInt()
        for (x in -60..320 step 38) c.drawLine(x.toFloat(), -50f, x.toFloat(), 135f, paint)
        for (y in -50..120 step 30) c.drawLine(-60f, y.toFloat(), 320f, y.toFloat(), paint)
        fill(0xFF8A6243.toInt()); c.drawRect(-60f, 135f, 320f, 260f, paint)
        paint.style = Paint.Style.STROKE; paint.color = 0xFF74502F.toInt()
        for (y in 144..250 step 13) c.drawLine(-60f, y.toFloat(), 320f, y + 3f, paint)
        // cup
        val x = DemoScene.CUP_X
        paint.color = 0xFFE8E4DA.toInt(); paint.strokeWidth = 5f
        c.drawOval(RectF(x + 18, 80f, x + 40, 109f), paint)
        path.reset(); path.moveTo(x - 25, DemoScene.CUP_TOP); path.lineTo(x - 22, DemoScene.CUP_BOTTOM); path.quadTo(x, 138f, x + 22, DemoScene.CUP_BOTTOM); path.lineTo(x + 25, DemoScene.CUP_TOP); path.close()
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(x - 25, 0f, x + 25, 0f, 0xFFF6F3EA.toInt(), 0xFFB9B3A6.toInt(), Shader.TileMode.CLAMP)
        c.drawPath(path, paint)
        fill(0xFFF2EEE4.toInt()); c.drawOval(RectF(x - 25, 56f, x + 25, 68f), paint)
        fill(0xFF3A2115.toInt()); c.drawOval(RectF(x - 22, 57.5f, x + 22, 67f), paint)
        // board
        val b = DemoScene.BOARD
        fill(0xFF1F6B3C.toInt()); c.drawRect(b[0], b[1], b[0] + b[2], b[1] + b[3], paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 0.7f; paint.color = 0xFFC9A23A.toInt()
        for (i in 0..8) c.drawLine(b[0] + 3, b[1] + 3 + i * 4.4f, b[0] + 30 + i * 6f, b[1] + 3 + i * 4.4f, paint)
        for (q in DemoScene.CHIPS) { fill(0xFF17181A.toInt()); c.drawRect(q[0], q[1], q[0] + q[2], q[1] + q[3], paint); fill(Color.LTGRAY); c.drawCircle(q[0] + 2f, q[1] + 2f, 0.7f, paint) }
        // hand
        val hx = DemoScene.handX(t)
        val hy = DemoScene.handY(t)
        for (pass in 0..1) {
            val grow = if (pass == 0) 1.2f else 0f
            paint.color = if (pass == 0) 0xFF8E5A41.toInt() else 0xFFD79A78.toInt()
            paint.shader = null
            paint.strokeCap = Paint.Cap.ROUND
            paint.style = Paint.Style.STROKE
            for (f in DemoScene.FINGERS) { paint.strokeWidth = 2 * (f[4] + grow); c.drawLine(hx + f[0], hy + f[1], hx + f[2], hy + f[3], paint) }
            paint.style = Paint.Style.FILL
            c.drawOval(RectF(hx - 24 - grow, hy - 26 - grow, hx + 24 + grow, hy + 26 + grow), paint)
            c.drawRect(hx - 18 - grow, hy, hx + 16 + grow, 260f, paint)
        }
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 0.9f; paint.color = 0xFFB57858.toInt()
        c.drawArc(RectF(hx - 14, hy - 12, hx + 20, hy + 22), 170f, 80f, false, paint)
        c.restore()
    }

    /** Set by the app graph: start time of the running demo source, so both pictures move together. */
    @Volatile var demoStart: () -> Long = { 0L }

    private companion object { const val MARGIN = 1.2f; const val MAX_ATTEMPTS = 4 }
}
