package dev.listjonas.glut.engine

import android.os.SystemClock
import dev.listjonas.glut.core.AutoShutterScheduler
import dev.listjonas.glut.core.GainController
import dev.listjonas.glut.core.RangeMode
import dev.listjonas.glut.data.SettingsStore
import dev.listjonas.glut.source.CameraControl
import dev.listjonas.glut.source.Diagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class ShutterState(
    /** false on sources without commands. */
    val available: Boolean = false,
    val auto: Boolean = true,
    /** null = not known yet, true = the camera confirmed the schedule, false = the app runs it. */
    val byCamera: Boolean? = null,
    val sinceS: Int? = null,
    /** Seconds until the interval ends. */
    val nextS: Int? = null,
    /** The present interval between the user's minimum and maximum. */
    val intervalS: Int? = null,
    val driftC: Float? = null,
    val closed: Boolean = false,
    val suspended: Boolean = false,
)

/** Shutter calibration, its automatic schedule, and the sensor gain. */
class Shutter(private val store: SettingsStore, private val engine: Engine, private val diag: Diagnostics, private val scope: CoroutineScope, private val now: () -> Long = { SystemClock.elapsedRealtime() }) {
    private val _state = MutableStateFlow(ShutterState())
    val state: StateFlow<ShutterState> = _state

    @Volatile private var control: CameraControl? = null
    @Volatile private var scheduler = AutoShutterScheduler(0)
    @Volatile private var byCamera: Boolean? = null
    /** Also remembered while the camera rests, so that it wakes up with a protected sensor. */
    @Volatile var closed = false
        private set
    private val holds = HashSet<String>()
    @Volatile private var suspended = false
    @Volatile private var nucRunning = 0L
    private val gain = GainController()
    @Volatile private var gainPending = 0L
    @Volatile private var gainWhileClosed = false
    private var lastVtemp = 0L
    /** The interval the camera has got, and when. */
    @Volatile private var sentS = 0
    @Volatile private var sentAt = 0L
    private val order = AtomicInteger()

    init {
        scope.launch { store.state.map { it.autoShutter }.distinctUntilChanged().collect { configure() } }
        scope.launch { store.state.map { it.rangeMode }.distinctUntilChanged().collect { applyRangeMode() } }
        scope.launch {
            // The camera's own calibrations show up as frozen pictures.
            engine.calibrating.collect { if (it) scheduler.onNuc(now()) }
        }
        engine.onRangeStats = ::onRangeStats
        // Protects the sensor whatever is on screen; opening again is up to the user.
        scope.launch { engine.burning.collect { if (it && control != null && !closed) setClosed(true) } }
        scope.launch {
            while (isActive) { tick(); delay(500) }
        }
    }

    /** Called when pictures arrive from a new source. */
    fun attach(c: CameraControl?) {
        control = c
        byCamera = null
        gain.reset()
        lastVtemp = 0
        scheduler = AutoShutterScheduler(now())
        engine.drift.connected(closed)
        if (c != null) {
            if (closed) c.setShutterClosed(true) { tick() }
            // Always set the gain explicitly: the camera keeps the one from before a reconnect.
            switchGain(store.value.rangeMode != RangeMode.WIDE)
            configure()
        }
        tick()
    }

    /** @param keep the shutter stays closed until the camera comes back. */
    fun detach(keep: Boolean = false) {
        control = null
        closed = closed && keep
        nucRunning = 0
        _state.value = ShutterState(auto = store.value.autoShutter.on)
    }

    /** Every calibration the app asks for goes through here: the drift compensation starts again from zero with it. */
    private fun calibrate(c: CameraControl, done: (Boolean) -> Unit) {
        engine.drift.nucStarted()
        c.nuc { ok -> engine.drift.nucDone(ok); done(ok) }
    }

    /** Manual or scheduled calibration. */
    fun nuc() {
        val c = control ?: return
        if (closed) return
        nucRunning = now()
        calibrate(c) { ok ->
            nucRunning = 0
            // A failed one also restarts the interval: hammering a camera that refuses helps nobody.
            scheduler.onNuc(now())
            if (!ok) diag.log("NUC failed")
            tick()
        }
    }

    /** For the wizard: reports whether the camera calibrated. */
    fun nucThen(done: (Boolean) -> Unit) {
        val c = control ?: return done(false)
        if (closed) return done(false)
        val once = AtomicBoolean()
        fun answer(ok: Boolean) { if (once.compareAndSet(false, true)) done(ok) }
        calibrate(c) { ok -> scheduler.onNuc(now()); answer(ok) }
        // The source may disappear with the command still queued.
        scope.launch { delay(8000); answer(false) }
    }

    fun setClosed(v: Boolean) {
        // A resting camera learns about it when it wakes up.
        val c = control ?: run { if (!v) closed = false; return }
        closed = v
        if (v) engine.drift.shutterClosed(true)
        c.setShutterClosed(v) { if (!v && !closed) engine.drift.shutterClosed(false); tick() }
        if (!v) {
            scheduler.onNuc(now())
            if (gainWhileClosed) { gainWhileClosed = false; switchGain(store.value.rangeMode != RangeMode.WIDE) }
        }
        tick()
    }

    /** No automatic calibration as long as anyone holds it: "video" or "wizard". */
    fun setSuspended(who: String, v: Boolean) {
        val now = synchronized(holds) { if (v) holds += who else holds -= who; holds.isNotEmpty() }
        if (suspended == now) return
        suspended = now
        configure()
    }

    private fun configure() {
        val cfg = store.value.autoShutter
        scheduler.config = cfg
        scheduler.suspended = suspended
        val c = control ?: return tick()
        byCamera = null
        val n = order.incrementAndGet()
        val s = scheduler.intervalS(now())
        sentS = s; sentAt = now()
        c.setAutoShutter(if (suspended) cfg.copy(on = false) else cfg.copy(maxS = s)) { ok ->
            if (n != order.get()) return@setAutoShutter // a newer order is on its way
            byCamera = ok
            diag.shutterMode = when {
                !cfg.on -> "off"
                ok -> "camera (registers confirmed)"
                else -> "app schedule (camera did not confirm)"
            }
            tick()
        }
    }

    /**
     * The camera runs the schedule: give it the present interval. A shorter one at once, a longer one only right
     * after a calibration, in case the camera starts counting again.
     */
    private fun adapt(t: Long) {
        val cfg = scheduler.config
        if (byCamera != true || !cfg.on || suspended || closed || t - sentAt < REWRITE_MS) return
        val want = scheduler.intervalS(t)
        val since = t - scheduler.lastNucMs
        val sooner = want * 4 <= sentS * 3 && since + want * 1000L < sentS * 1000L
        val later = since < 10_000 && (want * 3 >= sentS * 4 || want == cfg.maxS && sentS < want)
        // Shortly after a calibration nothing is lost by the smaller steps either.
        if (sooner || later || since < 10_000 && want * 4 <= sentS * 3) configure()
    }

    private fun applyRangeMode() {
        when (store.value.rangeMode) {
            RangeMode.HIGH -> switchGain(true)
            RangeMode.WIDE -> switchGain(false)
            RangeMode.AUTO -> gain.reset()
        }
    }

    private fun switchGain(high: Boolean) {
        val c = control ?: return
        // Changing the gain ends with a calibration, which would open a protectively closed shutter.
        if (closed) { gainWhileClosed = true; return }
        gainPending = now()
        c.setGain(high) { ok ->
            if (ok) { if (!closed) calibrate(c) { scheduler.onNuc(now()) } } else diag.log("gain change not confirmed")
        }
    }

    private fun onRangeStats(above: Float, max: Float, high: Boolean) {
        if (control == null || closed || store.value.rangeMode != RangeMode.AUTO || now() - gainPending < 3000) return
        gain.update(now(), high, above, max)?.let(::switchGain)
    }

    internal fun tick() {
        val c = control
        val cfg = store.value.autoShutter
        if (c == null) { _state.value = ShutterState(auto = cfg.on); return }
        val t = now()
        if (t - lastVtemp >= VTEMP_POLL_MS) {
            lastVtemp = t
            c.readVtemp { v -> if (v != null) { scheduler.onVtemp(v, now()); engine.drift.vtemp(v) } }
        }
        val s = scheduler
        adapt(t)
        val interval = s.intervalS(t)
        // While the camera's answer is outstanding (null) nobody else calibrates.
        if (byCamera == false && !closed && nucRunning == 0L && s.due(t)) {
            diag.log("auto shutter: ${if (s.driftC() >= cfg.driftC) "drift %.2f °C".format(s.driftC()) else "interval of $interval s"}")
            nuc()
        }
        if (nucRunning != 0L && t - nucRunning > 15_000) nucRunning = 0 // the source went away in between
        val since = ((t - s.lastNucMs) / 1000).toInt()
        _state.value = ShutterState(
            available = true, auto = cfg.on, byCamera = byCamera, sinceS = since,
            nextS = if (cfg.on && !suspended) ((if (byCamera == true) sentS else interval) - since).coerceAtLeast(0) else null,
            intervalS = if (byCamera == true) sentS else interval,
            driftC = s.driftC(), closed = closed, suspended = suspended,
        )
    }

    companion object {
        const val VTEMP_POLL_MS = 5000L
        const val REWRITE_MS = 30_000L
    }
}
