package dev.listjonas.glut.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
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
import dev.listjonas.glut.R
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
 * The phone's own camera as the visible half of the fusion modes. For the demo a rendered photo of the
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

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var photo: Bitmap? = null

    private fun paintDemo(c: Canvas) {
        val b = photo ?: BitmapFactory.decodeResource(app.resources, R.raw.demo_visible, BitmapFactory.Options().apply { inScaled = false }).also { photo = it }
        val t = DemoScene.time((SystemClock.elapsedRealtime() - demoStart()) / 1000f)
        val k = c.width / 256f / MARGIN
        c.save()
        c.translate(c.width / 2f, c.height / 2f)
        c.scale(k, k)
        c.translate(-128f - DemoScene.left(t), -96f - DemoScene.top(t))
        c.drawBitmap(b, null, RectF(0f, 0f, DemoScene.PLATE_W.toFloat(), DemoScene.PLATE_H.toFloat()), paint)
        c.restore()
    }

    /** Set by the app graph: start time of the running demo source, so both pictures move together. */
    @Volatile var demoStart: () -> Long = { 0L }

    private companion object { const val MARGIN = 1.2f; const val MAX_ATTEMPTS = 4 }
}
