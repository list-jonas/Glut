package dev.listjonas.glut.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PorterDuff
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dev.listjonas.glut.BuildInfo
import dev.listjonas.glut.core.Affine
import dev.listjonas.glut.core.GlutCapture
import dev.listjonas.glut.core.GlutMeta
import dev.listjonas.glut.data.Captures
import dev.listjonas.glut.data.PhotoKind
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.data.SettingsStore
import dev.listjonas.glut.data.ViewMode
import dev.listjonas.glut.data.jpeg
import dev.listjonas.glut.engine.Engine
import dev.listjonas.glut.engine.Live
import dev.listjonas.glut.engine.LiveView
import dev.listjonas.glut.engine.Phase
import dev.listjonas.glut.engine.Shutter
import dev.listjonas.glut.engine.Snapshot
import dev.listjonas.glut.engine.SourceManager
import dev.listjonas.glut.gl.LiveGl
import dev.listjonas.glut.gl.Scene
import dev.listjonas.glut.gl.sizeFor
import dev.listjonas.glut.source.Diagnostics
import dev.listjonas.glut.ui.Format
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CaptureState(
    val countdown: Int = 0, val burst: Boolean = false, val interval: Boolean = false, val shots: Int = 0,
    val recordingSince: Long? = null, val lastId: String? = null, val savedAt: Long = 0,
    /** What went wrong with the latest capture. */
    val problem: CaptureProblem? = null, val video: VideoPhase = VideoPhase.IDLE,
)

/** `saved`: the capture itself exists all the same. */
enum class CaptureProblem(val saved: Boolean) { SAVE(false), STORAGE(false), VIDEO_CUT(true), LIBRARY(true) }

/** Photos, bursts, intervals and video from the live picture. */
class CaptureController(
    private val app: Context, private val store: SettingsStore, private val engine: Engine, private val view: LiveView,
    private val gl: LiveGl, private val camera: VisibleCamera, private val captures: Captures, private val sources: SourceManager,
    private val shutter: Shutter, private val diag: Diagnostics, private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(CaptureState())
    val state: StateFlow<CaptureState> = _state
    private var job: Job? = null
    private val photoLock = Mutex()
    private class Running(val id: String, val recorder: Recorder, val target: LiveGl.Target)
    private val gate = VideoGate { p ->
        // The source must not stop before the file is complete.
        sources.keepAlive = p != VideoPhase.IDLE
        set { it.copy(video = p, recordingSince = if (p == VideoPhase.RECORDING) SystemClock.elapsedRealtime() else null) }
    }
    private val videoLock = Mutex()
    private var running: Running? = null // guarded by videoLock

    init {
        // The source is gone: finish the video so that nothing is lost.
        scope.launch { sources.state.collect { if (it.phase != Phase.STREAMING) { stopTimers(); stopVideo() } } }
    }

    private inline fun set(f: (CaptureState) -> CaptureState) { synchronized(this) { _state.value = f(_state.value) } }

    private fun report(p: CaptureProblem) = set { it.copy(problem = p, savedAt = SystemClock.elapsedRealtime()) }

    /** While the camera rests the first tap wakes it up. A frozen picture can still be saved. */
    private fun asleep(video: Boolean): Boolean {
        val rests = sources.state.value.phase == Phase.STANDBY && (video || !engine.frozen.value)
        if (rests) sources.wake()
        return rests
    }

    /** Shutter button in photo mode: timer, interval or a single picture. */
    fun press() {
        if (asleep(false)) return
        val c = store.value.capture
        val s = _state.value
        if (s.countdown > 0 || s.interval) { stopTimers(); return }
        job = scope.launch {
            for (k in c.timerS downTo 1) { set { it.copy(countdown = k) }; delay(1000) }
            set { it.copy(countdown = 0) }
            if (c.intervalS > 0) {
                set { it.copy(interval = true, shots = 0) }
                var n = 0
                while (isActive && (c.intervalCount == 0 || n < c.intervalCount)) {
                    val t = SystemClock.elapsedRealtime()
                    if (photo() != null) n++ else if (_state.value.problem == CaptureProblem.STORAGE) break
                    set { it.copy(shots = n) }
                    if (c.intervalCount != 0 && n >= c.intervalCount) break
                    delay((c.intervalS * 1000L - (SystemClock.elapsedRealtime() - t)).coerceAtLeast(0))
                }
                set { it.copy(interval = false) }
            } else photo()
        }
    }

    fun startBurst() {
        if (asleep(false)) return
        if (_state.value.burst || _state.value.countdown > 0 || _state.value.interval) return
        set { it.copy(burst = true, shots = 0) }
        job = scope.launch {
            var n = 0
            while (isActive) {
                val t = SystemClock.elapsedRealtime()
                if (photo() != null) n++ else if (_state.value.problem == CaptureProblem.STORAGE) break
                set { it.copy(shots = n) }
                delay((store.value.capture.burstMs - (SystemClock.elapsedRealtime() - t)).coerceAtLeast(20))
            }
        }
    }

    fun stopBurst() { if (_state.value.burst) stopTimers() }

    private fun stopTimers() {
        job?.cancel()
        job = null
        set { it.copy(countdown = 0, burst = false, interval = false) }
    }

    /** Takes one picture; also used while a video is running. */
    suspend fun photo(): String? = photoLock.withLock {
        withContext(kotlinx.coroutines.NonCancellable) {
            runCatching { takePhoto() }.onFailure { diag.log("photo: $it"); report(if (it is IOException || captures.free() < LOW_SPACE) CaptureProblem.STORAGE else CaptureProblem.SAVE) }.getOrNull()
        }
    }

    private suspend fun takePhoto(): String {
        val scene = view.scene()
        val snap = engine.snapshot()
        val s = snap.settings
        val now = System.currentTimeMillis()
        val info = camera.info.value
        // Every part comes out of one GL pass, so thermal, visible and data belong to the same moment.
        val list = ArrayList<LiveGl.Shot>()
        fun want(sc: Scene, long: Int): Int { val (w, h) = sizeFor(sc.aspect, long); list += LiveGl.Shot(sc, w, h); return list.size - 1 }
        if (info != null) {
            val swap = (view.displayRotation % 2 != 0) && !info.drawn
            val (w, h) = sizeFor(if (swap) info.tanY / info.tanX else info.tanX / info.tanY, 1280)
            list += LiveGl.Shot(scene.copy(rawVisible = true, mode = ViewMode.VISIBLE), w, h)
        }
        val kind = if (info == null && s.capture.kind == PhotoKind.VISIBLE) PhotoKind.SCREEN else s.capture.kind
        val parts = when (kind) {
            PhotoKind.SCREEN -> listOf(want(scene, 1440))
            PhotoKind.THERMAL -> listOf(want(scene.copy(mode = ViewMode.THERMAL), 1440))
            PhotoKind.VISIBLE -> emptyList()
            PhotoKind.COMPOSITE -> listOfNotNull(
                want(scene.copy(mode = ViewMode.THERMAL), 1024),
                if (info != null) want(scene.copy(mode = ViewMode.VISIBLE), 1024) else null,
                if (info != null) want(scene.copy(mode = if (scene.mode in FUSED) scene.mode else ViewMode.EDGES), 1024) else null,
            )
        }
        val made = gl.bitmaps(snap, list)
        val visible = if (info != null) made[0] else null
        val preview = withContext(Dispatchers.Default) {
            when (kind) {
                PhotoKind.VISIBLE -> checkNotNull(visible) { "no visible picture" }.turned(scene.visibleTurned).also { decorate(it, scene.copy(mode = ViewMode.VISIBLE), snap, s, now) }
                PhotoKind.COMPOSITE -> {
                    val b = parts.map { checkNotNull(made[it]) { "no picture" } }
                    decorate(b[0], list[parts[0]].scene, snap, s, now)
                    sideBySide(b)
                }
                else -> checkNotNull(made[parts[0]]) { "no picture" }.also { decorate(it, list[parts[0]].scene, snap, s, now) }
            }
        }
        val jpeg = withContext(Dispatchers.Default) { preview.jpeg() }
        val id = captures.newId()
        val meta = meta(s, snap, scene, now, visible != null).copy(photo = about(s, kind))
        captures.save(id, GlutCapture(meta, snap.counts, jpeg, visible?.let { v -> withContext(Dispatchers.Default) { v.jpeg(90) } }))
        val copied = !s.capture.toLibrary || !libraryPermitted() || captures.toLibrary("Glut-$id.jpg", "image/jpeg") { it.write(jpeg) }
        set { it.copy(lastId = id, savedAt = SystemClock.elapsedRealtime(), problem = if (copied) null else CaptureProblem.LIBRARY) }
        return id
    }

    fun libraryPermitted() = Build.VERSION.SDK_INT >= 29 ||
        ContextCompat.checkSelfPermission(app, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun decorate(b: Bitmap, scene: Scene, snap: Snapshot, s: Settings, now: Long) {
        if (s.capture.overlay || watermark(s, now).isNotEmpty()) paint(Canvas(b), b.width, b.height, scene, snap.live, s, now)
    }

    private fun paint(c: Canvas, w: Int, h: Int, scene: Scene, live: Live, s: Settings, now: Long, painter: OverlayPainter = OverlayPainter(maxOf(w, h) / 480f)) {
        val r = RectF(0f, 0f, w.toFloat(), h.toFloat())
        if (s.capture.overlay && scene.mode != ViewMode.VISIBLE) {
            val taken = listOfNotNull(painter.barArea(r, live, s.unit), painter.watermarkArea(r, watermark(s, now)))
            thermalRect(scene, r)?.let { painter.draw(c, it, scene.transform.sensorToDisplay, live, options(s), taken) }
            painter.colourBar(c, r, scene.palette, scene.inverted, live, s.unit)
        }
        painter.watermark(c, r, watermark(s, now))
    }

    private fun watermark(s: Settings, now: Long) = caption(about(s), s.palette, s.profile.emissivity, Date(now))

    private fun about(s: Settings, kind: PhotoKind = s.capture.kind) = s.capture.run {
        GlutMeta.Photo(kind.name.lowercase(Locale.ROOT), overlay, watermarkTime, watermarkPalette, watermarkEmissivity, place)
    }

    private fun meta(s: Settings, snap: Snapshot, scene: Scene, now: Long, hasVisible: Boolean): GlutMeta {
        val p = s.profile
        val q = scene.transform.quarter
        val m = scene.visible * Affine.quarter(q)
        val al = camera.info.value?.let { view.alignment(s, it) }
        val turn = view.turn(s)
        val off = al?.offset(s.fusionDistance)
        return GlutMeta(
            created = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.ROOT).format(Date(now)),
            gain = if (snap.live.highGain) "high" else "low",
            environment = GlutMeta.Env(p.emissivity, p.distance, p.ambientC, p.reflectedC, p.tau),
            correction = GlutMeta.Correction(s.correction.gain, s.correction.offset),
            palette = s.palette, inverted = s.inverted,
            range = GlutMeta.Range(snap.lo, snap.hi, s.range.auto),
            isotherm = GlutMeta.Iso(s.isotherm.mode.key, s.isotherm.low, s.isotherm.high, "#%06X".format(s.isotherm.color and 0xFFFFFF), s.isotherm.solid),
            tools = s.activeTools, rotation = q * 90, mirrorH = s.mirrorH, mirrorV = s.mirrorV, viewMode = s.viewMode.key,
            device = sources.state.value.name, app = "Glut ${BuildInfo.VERSION} Android",
            alignment = if (hasVisible) GlutMeta.Align(al?.scale ?: 1f, off?.first ?: 0f, off?.second ?: 0f, al?.rotation ?: 0f, listOf(m.a, m.b, m.c, m.d, m.e, m.f)) else null,
            paletteStops = s.userPalettes.firstOrNull { it.name == s.palette }?.stops,
            view = if (hasVisible) s.view() else null,
            image = GlutMeta.Image(
                if (s.optimise) s.sharpness else 0f, (if (s.optimise) s.tone.name else "linear").lowercase(Locale.ROOT), (if (s.optimise) s.upscale.name else "bilinear").lowercase(Locale.ROOT),
                s.brightness, s.contrast, snap.noise,
            ),
            visibleRotation = if (hasVisible) turn.quarter * 90 else 0, visibleMirror = hasVisible && turn.mirror,
        )
    }

    // ---- video ------------------------------------------------------------------------------------------

    fun toggleVideo() {
        if (asleep(true)) return
        val since = _state.value.recordingSince
        // The second half of a double tap does not end what the first one began.
        if (since != null) { if (SystemClock.elapsedRealtime() - since > 600) stopVideo() } else if (gate.start()) scope.launch(Dispatchers.IO) { videoLock.withLock { begin() } }
    }

    /** The app is no longer visible. The video is completed at once: later Android may freeze the app. */
    fun onBackground() = stopVideo()

    private fun stopVideo(problem: CaptureProblem? = null) {
        if (gate.stop()) scope.launch(Dispatchers.IO) { finish(problem) }
    }

    private suspend fun begin() {
        val s = store.value
        val c = s.capture
        fun give(up: CaptureProblem?) { gate.finished(); up?.let(::report) }
        if (sources.state.value.phase != Phase.STREAMING) return give(null)
        if (captures.free() < START_SPACE) return give(CaptureProblem.STORAGE)
        val audio = c.audio && ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val (w, h) = sizeFor(view.scene().aspect, 1280)
        val id = captures.newId()
        val r = try {
            Recorder(captures.partFile(id), w, h, c.hevc, audio, c.speed, diag::log)
        } catch (e: Exception) {
            diag.log("video: $e")
            captures.partFile(id).delete()
            return give(CaptureProblem.SAVE)
        }
        val t = target(r, w, h)
        if (sources.state.value.phase != Phase.STREAMING || !gate.started()) {
            r.stop()
            captures.partFile(id).delete()
            return give(null)
        }
        running = Running(id, r, t)
        if (s.shutterPauseInVideo) shutter.setSuspended("video", true)
        gl.add(t)
        scope.launch {
            while (running?.recorder === r && gate.phase == VideoPhase.RECORDING) {
                if (r.failed || t.failed || captures.free() < LOW_SPACE) { stopVideo(CaptureProblem.VIDEO_CUT); break }
                delay(1000)
            }
        }
    }

    private fun target(r: Recorder, w: Int, h: Int): LiveGl.Target {
        val bmp = Bitmap.createBitmap(w * 3 / 4, h * 3 / 4, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val painter = OverlayPainter(maxOf(bmp.width, bmp.height) / 480f)
        var drawn: Live? = null
        val aspect = w / h.toFloat()
        // Rotating during a recording keeps the size of the video; the picture is fitted into it.
        val t = LiveGl.Target(r.surface, w, h) { view.scene() }
        t.stamp = {
            val a = view.scene().aspect
            t.rect = if (kotlin.math.abs(a - aspect) < 0.03f) null else {
                val fw = if (a > aspect) w else (h * a).toInt()
                val fh = if (a > aspect) (w / a).toInt() else h
                android.graphics.Rect((w - fw) / 2, (h - fh) / 2, (w + fw) / 2, (h + fh) / 2)
            }
            r.stamp()
        }
        t.overlay = {
            val now = engine.slow.value
            val set = store.value
            if (now == null || t.rect != null) null else {
                val changed = now !== drawn
                if (changed) {
                    drawn = now
                    canvas.drawColor(0, PorterDuff.Mode.CLEAR)
                    paint(canvas, bmp.width, bmp.height, view.scene(), now, set, System.currentTimeMillis(), painter)
                }
                bmp to changed
            }
        }
        return t
    }

    private suspend fun finish(problem: CaptureProblem?) {
        val r: Running
        val ok = videoLock.withLock {
            r = running ?: run { gate.finished(); return }
            running = null
            gl.remove(r.target)
            val done = r.recorder.stop() && captures.finishVideo(r.id)
            shutter.setSuspended("video", false)
            gate.finished()
            done
        }
        if (!ok) return report(if (captures.free() < LOW_SPACE) CaptureProblem.STORAGE else CaptureProblem.SAVE)
        captures.addVideo(r.id)
        val file = captures.videoFile(r.id)
        val copied = !store.value.capture.toLibrary || !libraryPermitted() ||
            captures.toLibrary("Glut-${r.id}.mp4", "video/mp4") { out -> file.inputStream().use { it.copyTo(out) } }
        set { it.copy(lastId = r.id, savedAt = SystemClock.elapsedRealtime(), problem = problem ?: if (copied) null else CaptureProblem.LIBRARY) }
    }

    companion object {
        /** Below this a running video is completed, while there is still room for its index. */
        const val LOW_SPACE = 40L shl 20
        /** About two minutes of video. */
        const val START_SPACE = 150L shl 20
        private val FUSED = setOf(ViewMode.FUSION, ViewMode.EDGES, ViewMode.HOTSPOT)
        fun options(s: Settings, selected: String? = null) = OverlayOptions(s.unit, s.showCentre, s.showHot, s.showCold, s.activeTools, selected)
    }
}
