package dev.listjonas.glut.engine

import android.os.Process
import android.os.SystemClock
import dev.listjonas.glut.core.AlarmLatch
import dev.listjonas.glut.core.BurnGuard
import dev.listjonas.glut.core.COUNTS_PER_K
import dev.listjonas.glut.core.DefectRepair
import dev.listjonas.glut.core.ExtremeTracker
import dev.listjonas.glut.core.FRAME_RATES
import dev.listjonas.glut.core.FlatField
import dev.listjonas.glut.core.FramePacer
import dev.listjonas.glut.core.GainController
import dev.listjonas.glut.core.H
import dev.listjonas.glut.core.KELVIN
import dev.listjonas.glut.core.N
import dev.listjonas.glut.core.NoiseMeter
import dev.listjonas.glut.core.RadiometricLut
import dev.listjonas.glut.core.RadiometricParams
import dev.listjonas.glut.core.RangeTracker
import dev.listjonas.glut.core.RateMeter
import dev.listjonas.glut.core.StripeFilter
import dev.listjonas.glut.core.TemporalFilter
import dev.listjonas.glut.core.ToneMapper
import dev.listjonas.glut.core.ToneMode
import dev.listjonas.glut.core.ToolEvaluator
import dev.listjonas.glut.core.ToolReading
import dev.listjonas.glut.core.ToolType
import dev.listjonas.glut.core.W
import dev.listjonas.glut.data.Delta
import dev.listjonas.glut.data.DriftStore
import dev.listjonas.glut.data.FlatStore
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.data.SettingsStore
import dev.listjonas.glut.source.Diagnostics
import dev.listjonas.glut.source.FrameSink
import kotlin.concurrent.thread
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** "<" or ">" where the sensor (not the corrected value) is outside the range of its gain. */
class Prefixes(val centre: String = "", val hot: String = "", val cold: String = "", val lo: String = "", val hi: String = "")

/** Everything the screens show about the current picture. Published at most 12 times a second. */
class Live(
    val centre: Float, val hot: Float, val hotIndex: Int, val cold: Float, val coldIndex: Int, val average: Float,
    val lo: Float, val hi: Float, val highGain: Boolean,
    val tools: List<ToolReading>, val delta: Float?,
    val alarmHigh: Boolean, val alarmLow: Boolean,
    val fps: Float,
    val histogram: IntArray?, val profile: FloatArray?,
    val prefix: Prefixes = Prefixes(),
) {
    /** Resolves "centre", "hot", "cold", "<tool id>" or "<tool id>:min|max|avg". */
    fun value(ref: String): Float? = when (ref) {
        "centre" -> centre
        "hot" -> hot
        "cold" -> cold
        else -> tools.firstOrNull { it.tool.id == ref.substringBefore(':') }?.let {
            when (ref.substringAfter(':', "")) { "min" -> it.min; "max" -> it.max; else -> it.avg }
        }
    }
}

/** The measured picture at one moment, ready to be saved. */
class Snapshot(
    val counts: ShortArray, val lo: Float, val hi: Float, val live: Live, val settings: Settings,
    /** Interleaved tone-mapped and linear values, see ToneMapper. */
    val display: FloatArray,
    /** Standard deviation of the counts in kelvin. */
    val noise: Float = 0f,
)

/** Hands display frames from the processing thread to the GL thread without copying or waiting. */
class DisplayExchange {
    private var back = FloatArray(2 * N)
    private var ready = FloatArray(2 * N)
    private var front = FloatArray(2 * N)
    private var fresh = false
    private var readyLo = 0f
    private var readyHi = 1f
    var lo = 0f
        private set
    var hi = 1f
        private set

    val writeBuffer: FloatArray get() = back

    @Synchronized fun publish(lo: Float, hi: Float) {
        val t = back; back = ready; ready = t
        readyLo = lo; readyHi = hi
        fresh = true
    }

    /** Drops a frame that has not been drawn yet. */
    @Synchronized fun clear() { fresh = false }

    /** @return the newest frame or null when nothing new has arrived. */
    @Synchronized fun take(): FloatArray? {
        if (!fresh) return null
        val t = front; front = ready; ready = t
        lo = readyLo; hi = readyHi
        fresh = false
        return front
    }
}

/**
 * The per-frame pipeline. Sources drop raw frames into a one-frame mailbox; one thread processes the
 * newest. Nothing is allocated per frame; only the 12 Hz [Live] snapshots are objects.
 *
 * Every frame of the sensor is first looked at by [guard] (alarms, burn protection, automatic range), also while
 * the picture is frozen. The displayed frame is kept after the temporal filter, so changed settings are applied
 * to it again without filtering it twice.
 */
class Engine(
    private val store: SettingsStore, private val flats: FlatStore, private val diag: Diagnostics, scope: CoroutineScope,
    drifts: DriftStore = DriftStore(null, scope),
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
) {
    val drift = DriftTracker(drifts, diag, clock) { work -> scope.launch { runCatching(work).onFailure { diag.log("drift: $it") } } }
    val display = DisplayExchange()
    private val _live = MutableStateFlow<Live?>(null)
    val live: StateFlow<Live?> = _live
    /** The same data at a readable pace for text. */
    private val _slow = MutableStateFlow<Live?>(null)
    val slow: StateFlow<Live?> = _slow
    private val _calibrating = MutableStateFlow(false)
    val calibrating: StateFlow<Boolean> = _calibrating
    private val _burning = MutableStateFlow(false)
    val burning: StateFlow<Boolean> = _burning
    private val _frozen = MutableStateFlow(false)
    val frozen: StateFlow<Boolean> = _frozen
    val trend = Trend()

    /** Called on the processing thread after each displayed frame. */
    @Volatile var onDisplay: (() -> Unit)? = null
    /** Uncorrected frames, for the surface compensation wizard. Called on the processing thread. */
    @Volatile var rawTap: ((ShortArray, Boolean) -> Unit)? = null
    /** Fraction of pixels above 115 °C, maximum, gain, all as the sensor sees it (apparent); new frames only, at most 12 Hz. */
    @Volatile var onRangeStats: ((Float, Float, Boolean) -> Unit)? = null
    /** Hold to compare: shows the picture without surface compensation. */
    @Volatile var bypassFlat = false
        set(v) { field = v; markDirty() }
    /** File sources are already corrected. */
    @Volatile var correctShading = true
    /** Serial of the connected camera, "" while unknown. */
    @Volatile var serial: () -> String = { "" }
    /** Gain of the newest frame; a frozen picture keeps its own in [Live.highGain]. */
    @Volatile var highGain = true
        private set

    // ---- mailbox, all guarded by lock
    private val lock = Object()
    private var pending = ShortArray(N)
    private var hasPending = false
    private var pendingHigh = true
    private var pendingTime = 0L
    private var pendingGeneration = 0
    private var pendingGap = 0
    private var dirty = false
    private var haveFrame = false
    /** Increases with every reset; whatever belongs to an older one is not published any more. */
    private var generation = 0
    private val snapshots = ArrayDeque<CompletableDeferred<Snapshot>>()
    private val thumbs = ArrayDeque<CompletableDeferred<FloatArray>>()

    // ---- processing thread only
    private var raw = ShortArray(N)
    private var frameHigh = true
    private var frameGeneration = -1
    private var frameGap = 0
    /** The learned drift that belongs to the picture in [temporal]; a frozen one keeps its own. */
    private val shownDrift = FloatArray(N)
    private var shownDriftVersion = -1
    private var shownDriftOn = false
    private val scan = FloatArray(N)
    private val counts = FloatArray(N)
    private val temps = FloatArray(N)
    private val lut = RadiometricLut()
    private val stripes = StripeFilter()
    private val repair = DefectRepair()
    private val temporal = TemporalFilter()
    private val range = RangeTracker()
    private val tone = ToneMapper()
    private val noise = NoiseMeter()
    private val hotTracker = ExtremeTracker(true)
    private val coldTracker = ExtremeTracker(false)
    private val evaluator = ToolEvaluator()
    private val hist = IntArray(16384)
    private val alarmHigh = AlarmLatch(true)
    private val alarmLow = AlarmLatch(false)
    private val burn = BurnGuard()
    private val guardFlat = ActiveFlat()
    private val frameFlat = ActiveFlat()
    private var paramsFor: Settings? = null
    private var params = RadiometricParams()

    private var lastProcess = 0L
    private var lastFilter = 0L
    private var lastPublish = 0L
    private var lastSlow = 0L
    private var lastStats = 0L
    private var lastTrend = 0L
    private var trendKey: String? = null
    private var trendSince = 0L
    private var trendOpen = true
    private var minIndex = -1
    private var maxIndex = -1
    private var average = 0f
    private var defined = 0

    private val pacer = FramePacer()
    private val shownRate = RateMeter()
    /** Camera frames that went by since the one shown before. */
    private var steps = 1

    // ---- source thread
    private val coarse = IntArray(1024)
    private var fps = 0f
    private var lastFrameTs = 0L
    /** Counts the pictures that were held back for a calibration. */
    private var held = 0

    /** The profile for one camera and gain, looked up again only when something changed. */
    private inner class ActiveFlat {
        private var settings: Settings? = null
        private var profiles: List<FlatField>? = null
        private var serial = ""
        private var high = true
        private var flat: FlatField? = null

        fun get(s: Settings, serial: String, high: Boolean): FlatField? {
            val p = flats.profiles.value
            if (s !== settings || p !== profiles || serial != this.serial || high != this.high) {
                settings = s; profiles = p; this.serial = serial; this.high = high
                // The map belongs to one sensor and one gain, whatever the settings say.
                flat = flats.get(s.flat.activeId(serial, high))?.takeIf { it.serial == serial && it.highGain == high }
            }
            return flat
        }
    }

    init {
        scope.launch { store.state.collect { markDirty() } }
        scope.launch { flats.profiles.collect { markDirty() } }
        thread(name = "glut-engine", isDaemon = true) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
            loop()
        }
    }

    fun offer(frame: ShortArray, timestampMs: Long, flags: Int) {
        val calibrating = flags and FrameSink.CALIBRATING != 0
        if (_calibrating.value != calibrating) _calibrating.value = calibrating
        if (calibrating) { held++; return } // hold the last good picture
        if (!plausible(frame)) { diag.badContent++; return }
        val high = flags and FrameSink.LOW_GAIN == 0
        highGain = high
        if (lastFrameTs != 0L && timestampMs > lastFrameTs) {
            val f = 1000f / (timestampMs - lastFrameTs)
            fps += (f - fps) * if (fps == 0f) 1f else 0.05f
            diag.fps = fps
        }
        lastFrameTs = timestampMs
        synchronized(lock) {
            System.arraycopy(frame, 0, pending, 0, N)
            pendingHigh = high
            pendingTime = timestampMs
            pendingGeneration = generation
            pendingGap = held
            hasPending = true
            lock.notify()
        }
    }

    /** New source or no source: forget everything that belongs to the old picture. The trend stays until another camera appears. */
    fun reset() {
        lastFrameTs = 0; fps = 0f
        val waiting = ArrayList<CompletableDeferred<*>>()
        synchronized(lock) {
            generation++
            hasPending = false; haveFrame = false; dirty = false
            display.clear()
            _calibrating.value = false
            _frozen.value = false
            _burning.value = false
            _live.value = null
            _slow.value = null
            waiting += snapshots; snapshots.clear()
            waiting += thumbs; thumbs.clear()
        }
        waiting.forEach { it.completeExceptionally(IllegalStateException(NO_PICTURE)) }
        onDisplay?.invoke() // draws the empty screen
    }

    fun markDirty() = synchronized(lock) { dirty = true; lock.notify() }

    /** The camera rests; the last picture stays. */
    fun paused() { _calibrating.value = false }

    fun setFrozen(on: Boolean) { _frozen.value = on }

    fun burnHandled() { _burning.value = false }

    /** Copies the next processed (or the frozen) picture. Throws IllegalStateException when there is none. */
    suspend fun snapshot(): Snapshot = request(snapshots, now = store.value.frameRate >= FRAME_RATES[0])

    /**
     * Small copy of the display values (0–1 inside the range), unrotated, for palette previews.
     * Comes along with the next frame; only a picture that stands still is processed once more for it.
     * Throws IllegalStateException when there is no picture.
     */
    suspend fun thumbnail(): FloatArray = request(thumbs, now = false)

    private suspend fun <T : Any> request(queue: ArrayDeque<CompletableDeferred<T>>, now: Boolean): T {
        val d = CompletableDeferred<T>()
        synchronized(lock) {
            check(haveFrame) { NO_PICTURE }
            queue += d
            if (now || _frozen.value) { dirty = true; lock.notify() }
        }
        try {
            if (!now) {
                withTimeoutOrNull(300) { d.await() }?.let { return it }
                markDirty() // no new frames at the moment, the shutter is closed for example
            }
            return withTimeoutOrNull(if (now) 1000 else 700) { d.await() } ?: throw IllegalStateException(NO_PICTURE)
        } finally {
            synchronized(lock) { queue.remove(d) }
        }
    }

    private fun loop() {
        while (true) {
            var arrived = false
            var show = false
            var high = true
            var gen = 0
            var time = 0L
            var gap = 0
            var asked = false
            synchronized(lock) {
                while (!(dirty && haveFrame) && !hasPending) lock.wait()
                if (hasPending) {
                    val t = raw; raw = pending; pending = t
                    high = pendingHigh
                    time = pendingTime
                    gen = pendingGeneration
                    gap = pendingGap
                    hasPending = false
                    arrived = true
                }
                show = dirty && haveFrame
                dirty = false
                asked = snapshots.isNotEmpty()
            }
            val t0 = System.nanoTime()
            var shown = false
            try {
                val s = store.value
                val now = clock()
                var fresh = false
                if (arrived) {
                    if (gen != frameGeneration) forget(gen)
                    if (s !== paramsFor) { paramsFor = s; params = s.radiometric() }
                    lut.update(params)
                    if (correctShading) drift.frame(raw, time, high, gap, serial(), s.driftCompensation)
                    rawTap?.invoke(raw, high)
                    if (guard(s, now, high, gen)) show = true
                    // The limit only skips the picture. A photo and the calibration get every frame.
                    val due = asked || rawTap != null || pacer.take(time, s.frameRate)
                    synchronized(lock) {
                        // Without any picture the first one is taken even when freezing was quicker.
                        fresh = gen == generation && (!_frozen.value && due || !haveFrame)
                        if (fresh) haveFrame = true
                        show = haveFrame && (show || fresh)
                    }
                }
                if (fresh) {
                    // Another gain or a long pause: the memory of the filters shows something else.
                    if (high != frameHigh) resetFilters() else if (now - lastFilter > 500 || gap != frameGap) temporal.reset()
                    frameGap = gap
                    frameHigh = high
                    steps = if (lastFilter == 0L || s.frameRate >= FRAME_RATES[0]) 1 else ((now - lastFilter) / 40f).roundToInt().coerceIn(1, 12)
                    lastFilter = now
                    shownRate.add(time)
                    diag.shown = shownRate.fps
                    noise.add(raw)
                    temporal.add(raw, if (s.optimise) s.denoise else 0, steps)
                    if (drift.version != shownDriftVersion) {
                        shownDriftVersion = drift.version
                        shownDriftOn = drift.field?.copyInto(shownDrift) != null
                    }
                }
                if (show) { process(s, now, fresh, frameHigh, frameGeneration); shown = true }
            } catch (e: Exception) {
                diag.log("engine: $e")
            }
            if (shown) {
                val ms = (System.nanoTime() - t0) / 1e6f
                diag.processMs += (ms - diag.processMs) * 0.05f
                onDisplay?.invoke()
            }
        }
    }

    /** First frame after a reset. */
    private fun forget(gen: Int) {
        frameGeneration = gen
        resetFilters()
        alarmHigh.reset(); alarmLow.reset(); burn.reset()
        pacer.reset(); shownRate.reset()
        drift.reset()
        trendOpen = true
    }

    private fun resetFilters() {
        noise.reset(); temporal.reset(); range.reset(); stripes.reset(); hotTracker.reset(); coldTracker.reset()
    }

    /** Works on every new frame of the sensor, also while the picture is frozen. @return true when an alarm changed. */
    private fun guard(s: Settings, now: Long, high: Boolean, gen: Int): Boolean {
        val f = if (correctShading) guardFlat.get(s, serial(), high) else null
        val mask = f?.defectMask // a stuck pixel never closes the shutter, whatever the repair is set to
        var rawMax = 0
        for (i in 0 until N) {
            val v = raw[i].toInt() and 0xFFFF
            scan[i] = v.toFloat()
            if (v > rawMax && (mask == null || !mask[i])) rawMax = v
        }
        if (correctShading) drift.field?.let { d -> for (i in 0 until N) scan[i] -= d[i] }
        if (f != null && s.flat.on) f.apply(scan, scan, s.flat.strength)
        if (f != null && mask != null) repair.apply(scan, f.defects, mask)

        val floor = (params.minApparentK * COUNTS_PER_K).toFloat()
        var max = 0f
        var minDefined = Float.MAX_VALUE
        var hot = 0
        for (v in scan) {
            if (v > max) max = v
            if (v >= floor && v < minDefined) minDefined = v
            if (v > HOT_COUNTS) hot++
        }
        val sceneMax = apparent(max)

        if (now - lastStats >= 80) { lastStats = now; if (correctShading) onRangeStats?.invoke(hot / N.toFloat(), sceneMax, high) }

        if (s.burn.on && correctShading && !_burning.value) {
            // A clipped sensor cannot say how hot it really is.
            val t = if (high && BurnGuard.saturated(raw, rawMax)) Float.POSITIVE_INFINITY else sceneMax
            if (burn.update(now, t, s.burn.threshold, s.burn.seconds)) synchronized(lock) { if (gen == generation) _burning.value = true }
        } else burn.reset()

        val a = s.alarms
        val wasHigh = alarmHigh.active
        val wasLow = alarmLow.active
        // The watched tool does not exist (simple mode, imported settings): rest instead of watching everything.
        if (!(a.high.on || a.low.on) || s.alarmPaused) { alarmHigh.reset(); alarmLow.reset() } else {
            var lo = if (max >= floor) minDefined else Float.NaN
            var hi = if (max >= floor) max else Float.NaN
            var p = params
            val tool = a.target?.let { id -> s.activeTools.firstOrNull { it.id == id } }
            if (tool != null) {
                if (tool.emissivity != null) p = params.copy(emissivity = tool.emissivity)
                evaluator.extremes(tool, scan, (p.minApparentK * COUNTS_PER_K).toFloat())
                lo = evaluator.minCounts; hi = evaluator.maxCounts
            }
            alarmHigh.update(a.high.on, p.toCelsius(hi / 64.0).toFloat(), a.high.threshold)
            alarmLow.update(a.low.on, p.toCelsius(lo / 64.0).toFloat(), a.low.threshold)
        }
        return wasHigh != alarmHigh.active || wasLow != alarmLow.active
    }

    private fun plausible(f: ShortArray): Boolean {
        coarse.fill(0)
        var n = 0
        var i = 0
        while (i < N) { coarse[(f[i].toInt() and 0xFFFF) ushr 6]++; n++; i += 7 }
        var acc = 0
        for (k in coarse.indices) {
            acc += coarse[k]
            if (acc * 2 >= n) return k in 213..973 // kelvin
        }
        return false
    }

    private fun process(s: Settings, now: Long, fresh: Boolean, high: Boolean, gen: Int) {
        temporal.out.copyInto(counts)
        if (correctShading) {
            if (shownDriftOn) for (i in 0 until N) counts[i] -= shownDrift[i]
            val f = frameFlat.get(s, serial(), high)
            if (f != null) {
                if (s.flat.on && !bypassFlat) f.apply(counts, counts, s.flat.strength)
                if (s.flat.deadPixels) repair.apply(counts, f.defects, f.defectMask)
            }
            if (s.flat.stripes) stripes.apply(counts, fresh, steps)
        }
        if (s !== paramsFor) { paramsFor = s; params = s.radiometric() }
        lut.update(params)
        measure()

        // range
        val dt = if (lastProcess == 0L) 40f else min(500f, (now - lastProcess).toFloat())
        lastProcess = now
        val lo: Float
        val hi: Float
        range.update(percentile(0.005f), percentile(0.995f), if (_frozen.value) 5000f else dt, s.minSpan)
        if (s.range.auto) { lo = range.lo; hi = range.hi } else { lo = s.range.lo; hi = maxOf(s.range.hi, s.range.lo + 0.1f) }
        val out = display.writeBuffer
        val grain = noise.shown(counts, if (s.optimise) s.denoise else 0) / COUNTS_PER_K
        tone.map(temps, lo, hi, if (s.optimise) s.tone else ToneMode.LINEAR, if (s.optimise) s.sharpness else 0f, out, if (fresh) steps else 1, grain * lut.slope(counts[N / 2 + W / 2].toInt()))
        hotTracker.update(temps, maxIndex)
        coldTracker.update(temps, minIndex)

        var wanted = false
        var small = false
        synchronized(lock) { wanted = snapshots.isNotEmpty(); small = thumbs.isNotEmpty() }
        val live = if (now - lastPublish >= 80 || wanted || !fresh) measured(s, lo, hi, high) else null
        val picture = if (wanted && live != null)
            Snapshot(ShortArray(N) { counts[it].roundToInt().coerceIn(0, 65535).toShort() }, lo, hi, live, s, out.copyOf(), grain) else null
        val thumb = if (small) FloatArray(THUMB_W * THUMB_H) {
            out[2 * ((it / THUMB_W * H / THUMB_H + 1) * W + it % THUMB_W * W / THUMB_W + 1)].coerceIn(0f, 1f)
        } else null

        synchronized(lock) {
            if (gen != generation) return // reset in the meantime: this picture belongs to the past
            display.publish(lo, hi)
            if (live != null) {
                lastPublish = now
                _live.value = live
                if (now - lastSlow >= 200 || _frozen.value) { lastSlow = now; _slow.value = live }
            }
            // Asked for after `wanted` was read: answered with the next round.
            if (picture != null) { snapshots.forEach { it.complete(picture) }; snapshots.clear() }
            if (thumb != null) { thumbs.forEach { it.complete(thumb) }; thumbs.clear() }
        }
        if (fresh && live != null && now - lastTrend >= 1000) { lastTrend = now; record(now, live) }
    }

    /** The trend survives an interruption, but never mixes two cameras or a file with the live picture. */
    private fun record(now: Long, live: Live) {
        if (trendOpen) { trendOpen = false; trendSince = now }
        val id = serial()
        // The serial is read a moment after the first pictures; one that never comes counts as its own camera.
        if (id.isNotEmpty() || now - trendSince > 10_000 || !correctShading) {
            val key = if (correctShading) id else "file|$id"
            if (trendKey != null && trendKey != key) trend.dropBefore(trendSince)
            trendKey = key
        }
        trend.add(now, live)
    }

    private fun measure() {
        hist.fill(0)
        val t = lut.table
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        var loI = -1
        var hiI = -1
        var sum = 0.0
        var n = 0
        for (i in 0 until N) {
            var c = (counts[i] + 0.5f).toInt()
            if (c < 0) c = 0 else if (c > 65535) c = 65535
            val v = t[c]
            temps[i] = v
            if (v == v) {
                hist[c ushr 2]++
                if (v < lo) { lo = v; loI = i }
                if (v > hi) { hi = v; hiI = i }
                sum += v; n++
            }
        }
        minIndex = loI
        maxIndex = hiI
        defined = n
        average = if (n > 0) (sum / n).toFloat() else Float.NaN
    }

    private fun percentile(p: Float): Float {
        val want = (defined * p).toInt()
        var acc = 0
        for (b in hist.indices) {
            acc += hist[b]
            if (acc > want) return lut.table[maxOf((b shl 2) + 2, lut.firstValid)]
        }
        return Float.NaN
    }

    private fun apparent(counts: Float) = counts / COUNTS_PER_K - KELVIN.toFloat()

    private fun prefix(counts: Float, high: Boolean) = GainController.prefix(apparent(counts), high)

    /** End of the automatic range; the sensor value behind it decides. A manual range needs no hint. */
    private fun rangePrefix(t: Float, s: Settings, high: Boolean) =
        if (s.range.auto) prefix((params.toApparentK(t.toDouble()) * COUNTS_PER_K).toFloat(), high) else ""

    private fun measured(s: Settings, lo: Float, hi: Float, high: Boolean): Live {
        val tools = s.activeTools
        val readings = if (tools.isEmpty()) emptyList() else tools.map { evaluator.evaluate(it, temps, counts, params, high) }
        val c = (H / 2) * W + W / 2
        var centre = 0f
        var centreCounts = 0f
        for (y in -1..1) for (x in -1..1) { centre += temps[c + y * W + x]; centreCounts += counts[c + y * W + x] }
        centre /= 9f

        // The values are the true extremes, only the place of the markers is damped.
        val hotV = if (maxIndex >= 0) temps[maxIndex] else Float.NaN
        val coldV = if (minIndex >= 0) temps[minIndex] else Float.NaN
        val prefixes = Prefixes(
            if (centre.isNaN()) "" else prefix(centreCounts / 9f, high),
            if (maxIndex >= 0) prefix(counts[maxIndex], high) else "",
            if (minIndex >= 0) prefix(counts[minIndex], high) else "",
            rangePrefix(lo, s, high), rangePrefix(hi, s, high),
        )

        val histogram = if (s.pro && s.panel == Settings.Panel.HISTOGRAM) IntArray(64).also { h ->
            val inv = 64f / maxOf(hi - lo, 0.01f)
            for (v in temps) { val b = ((v - lo) * inv).toInt(); if (b in 0..63 && v >= lo) h[b]++ }
        } else null
        val line = if (s.pro && s.panel == Settings.Panel.PROFILE) tools.lastOrNull { it.type == ToolType.LINE } else null
        val profile = line?.let { l -> FloatArray(160).also { evaluator.profile(l, temps, counts, params, it) } }

        fun live(delta: Float?) = Live(centre, hotV, hotTracker.index, coldV, coldTracker.index, average, lo, hi, high, readings, delta,
            alarmHigh.active, alarmLow.active, shownRate.fps, histogram, profile, prefixes)
        val live = live(null)
        val d: Delta = (if (s.pro) s.delta else null) ?: return live
        val a = live.value(d.a) ?: return live
        val b = live.value(d.b) ?: return live
        return live(a - b)
    }

    companion object {
        private const val NO_PICTURE = "there is no picture"
        private val HOT_COUNTS = ((115 + KELVIN) * COUNTS_PER_K).toFloat()
        const val THUMB_W = 96
        const val THUMB_H = 72
    }
}
