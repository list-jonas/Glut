package dev.listjonas.glut.gl

import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.view.Surface
import dev.listjonas.glut.core.FramePacer
import dev.listjonas.glut.engine.Engine
import dev.listjonas.glut.engine.Snapshot
import dev.listjonas.glut.source.Diagnostics
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow

/** Draws the live picture to any number of targets: the live screen, wizard previews, the video encoder. */
class LiveGl(private val engine: Engine, private val diag: Diagnostics) {
    /** Picks the scene when drawing; `rect` is the picture inside the surface, null = whole surface. */
    class Target(val surface: Surface, @Volatile var width: Int, @Volatile var height: Int, val scene: () -> Scene?) {
        @Volatile var rect: Rect? = null
        /** Something covers the picture: the last one stays on the surface and nothing is drawn. */
        @Volatile var hold = false
        internal var egl: EGLSurface? = null
        /** The surface does not take pictures any more. */
        @Volatile var failed = false
            internal set
        /** Video: time stamp for the next frame in ns, or -1 to skip it. */
        var stamp: (() -> Long)? = null
        /** Video: bitmap drawn over the picture and whether it changed. */
        var overlay: (() -> Pair<Bitmap, Boolean>?)? = null
    }

    private val thread = HandlerThread("glut-gl", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private val targets = CopyOnWriteArrayList<Target>()
    private val scheduled = AtomicBoolean()
    private var egl: Egl? = null
    private var renderer: Renderer? = null
    private var surfaceTexture: SurfaceTexture? = null
    private var visibleFresh = false
    private var newThermal = false
    /** Pictures per second that are wanted at most. */
    @Volatile var frameRate: () -> Int = { 25 }
    private val pacer = FramePacer()
    private var lastThermal = 0L
    private var shown: FloatArray? = null

    init {
        engine.onDisplay = { requestRender() }
        // Warm up context and shaders in parallel to the first layout.
        handler.post { runCatching { ensure() }.onFailure { diag.log("GL: $it") } }
    }

    /** Set when this device cannot draw the picture at all. */
    val broken = MutableStateFlow(false)
    /** False on GPUs that cannot sample camera pictures in GLES 3 shaders: no visible modes there. */
    val visibleSupported = MutableStateFlow(true)

    private fun ensure(): Renderer {
        renderer?.let { return it }
        check(!broken.value) { "no usable GL" }
        try {
            val e = egl ?: Egl().also { egl = it }
            e.makeIdle()
            return try {
                Renderer(external = true)
            } catch (x: IllegalStateException) {
                diag.log("GL: $x")
                visibleSupported.value = false
                Renderer(external = false)
            }.also { renderer = it }
        } catch (x: Exception) {
            egl?.release()
            egl = null
            broken.value = true
            throw x
        }
    }

    /** The system took the context away (GPU reset): start over with the next frame. */
    private fun contextLost() {
        diag.log("GL: context lost")
        targets.forEach { it.egl = null; it.failed = false }
        surfaceTexture?.release()
        surfaceTexture = null
        renderer = null
        egl = null
        requestRender()
    }

    fun add(t: Target) { targets += t; requestRender() }

    /** Blocks until the GL thread has let go of the surface. */
    fun remove(t: Target) {
        targets -= t
        val done = CountDownLatch(1)
        handler.post {
            t.egl?.let { egl?.destroy(it) }
            t.egl = null
            done.countDown()
        }
        done.await(500, TimeUnit.MILLISECONDS)
    }

    fun requestRender() {
        if (scheduled.compareAndSet(false, true)) handler.post(render)
    }

    private val render = Runnable {
        scheduled.set(false)
        try {
            renderAll()
        } catch (e: Exception) {
            diag.log("GL: $e")
        }
    }

    private fun renderAll() {
        val r = ensure()
        val e = egl!!
        if (targets.all { it.hold }) return
        val current = targets.firstOrNull { it.egl != null }?.egl
        if (current != null) e.makeCurrent(current) else e.makeIdle()
        update(r)
        for (t in targets) {
            if (t.hold) continue
            val scene = t.scene()
            val stamp = t.stamp
            if (stamp != null && (scene == null || !newThermal)) continue
            val s = t.egl ?: (if (t.failed) null else e.window(t.surface)) ?: run { t.failed = true; null } ?: continue
            t.egl = s
            val ns = stamp?.invoke() ?: 0L
            if (ns < 0) continue
            if (!e.makeCurrent(s)) { t.failed = true; continue }
            GLES30.glViewport(0, 0, t.width, t.height)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            if (scene != null && r.hasThermal && engine.live.value != null) {
                val q = t.rect
                if (q == null) r.draw(scene, 0, 0, t.width, t.height)
                else if (q.width() > 0 && q.height() > 0) r.draw(scene, q.left, t.height - q.bottom, q.width(), q.height())
            }
            t.overlay?.invoke()?.let { (b, changed) -> r.drawOverlay(b, changed, 0, 0, t.width, t.height) }
            if (stamp != null) e.presentationTime(s, ns)
            if (!e.swap(s)) {
                if (EGL14.eglGetError() == EGL14.EGL_CONTEXT_LOST) { contextLost(); return }
                t.failed = true
            }
        }
        newThermal = false
    }

    private fun update(r: Renderer) {
        engine.display.take()?.let { shown = it; r.setThermal(it, engine.display.lo, engine.display.hi); newThermal = true; lastThermal = SystemClock.elapsedRealtime() }
        updateVisible(r)
    }

    private fun updateVisible(r: Renderer) {
        // A frozen picture freezes both halves; the camera simply waits.
        if (visibleFresh && !engine.frozen.value) {
            visibleFresh = false
            surfaceTexture?.let {
                it.updateTexImage()
                it.getTransformMatrix(r.visibleMatrix)
                r.hasVisible = true
            }
        }
    }

    /**
     * The phone camera has a new picture. With a limited rate it is shown along with the next thermal one; only
     * without those it keeps its own pace. It is taken out of the queue at once, so what is shown is never old.
     */
    private fun onVisible() {
        val fps = frameRate()
        val now = SystemClock.elapsedRealtime()
        if (fps >= 25 || now - lastThermal > 2500 / fps && pacer.take(now, fps, 16.0)) { requestRender(); return }
        val r = renderer ?: return
        if (engine.frozen.value) return
        runCatching { egl?.makeIdle(); updateVisible(r) }.onFailure { diag.log("visible camera: $it") }
    }

    /** Gives the visible camera a texture to draw into. Called on any thread, answers on the GL thread. */
    fun openVisible(w: Int, h: Int, ready: (SurfaceTexture) -> Unit) = handler.post {
        runCatching {
            val r = ensure()
            if (!visibleSupported.value) return@runCatching
            surfaceTexture?.release()
            r.hasVisible = false
            r.visibleW = w; r.visibleH = h
            egl!!.makeIdle()
            surfaceTexture = SurfaceTexture(r.visibleTexture).apply {
                setDefaultBufferSize(w, h)
                setOnFrameAvailableListener({ visibleFresh = true; onVisible() }, handler)
                ready(this)
            }
        }.onFailure { diag.log("visible camera: $it") }
    }

    fun closeVisible() = handler.post {
        surfaceTexture?.release()
        surfaceTexture = null
        visibleFresh = false
        renderer?.hasVisible = false
        requestRender()
    }

    class Shot(val scene: Scene, val width: Int, val height: Int)

    /** Draws several scenes from one captured moment, visible picture included. null = that part is not available. */
    suspend fun bitmaps(snap: Snapshot, shots: List<Shot>): List<Bitmap?> {
        val d = CompletableDeferred<List<Bitmap?>>()
        handler.post {
            d.complete(runCatching {
                val r = ensure()
                egl!!.makeIdle()
                update(r)
                r.setThermal(snap.display, snap.lo, snap.hi)
                val out = shots.map { if (it.scene.rawVisible && !r.hasVisible) null else r.toBitmap(it.scene, it.width, it.height) }
                shown?.let { r.setThermal(it, engine.display.lo, engine.display.hi) } // back to the live picture
                out
            }.onFailure { diag.log("GL: $it") }.getOrElse { shots.map { null } })
        }
        return d.await()
    }
}

/** Draws saved pictures, for the editor and exports. Close it when the screen goes away. */
class OffscreenGl {
    private val thread = HandlerThread("glut-offscreen").apply { start() }
    private val handler = Handler(thread.looper)
    private var egl: Egl? = null
    private var renderer: Renderer? = null
    private var visible: Bitmap? = null
    @Volatile private var closed = false

    suspend fun render(display: FloatArray, lo: Float, hi: Float, visible: Bitmap?, scene: Scene, w: Int, h: Int): Bitmap {
        val d = CompletableDeferred<Result<Bitmap>>()
        val posted = !closed && handler.post {
            d.complete(runCatching {
                check(!closed) { "closed" }
                if (egl == null) egl = Egl()
                val r = renderer ?: Renderer(external = false).also { renderer = it }
                if (this.visible !== visible || visible == null) { r.setVisible(visible); this.visible = visible }
                r.setThermal(display, lo, hi)
                r.toBitmap(scene, w, h)
            })
        }
        check(posted) { "closed" }
        return d.await().getOrThrow()
    }

    fun close() {
        closed = true
        handler.post {
        renderer?.release()
        egl?.release()
        renderer = null
        egl = null
        }
        thread.quitSafely()
    }
}
