package dev.listjonas.glut.source

import android.os.SystemClock
import dev.listjonas.glut.core.AutoShutterConfig
import dev.listjonas.glut.core.COUNTS_PER_K
import dev.listjonas.glut.core.H
import dev.listjonas.glut.core.KELVIN
import dev.listjonas.glut.core.N
import dev.listjonas.glut.core.VTEMP_PER_C
import dev.listjonas.glut.core.W
import java.util.Random
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Where things are in the demo scene at a moment, shared with the drawn visible picture. */
object DemoScene {
    /** Seconds on the clock of the scene: it moves for 20 s and rests for 20 s, so that some calibrations see a still picture. */
    fun time(s: Float): Float {
        val k = floor(s / 40f)
        val u = min(s - k * 40f, 20f)
        return k * 20f + u - 20f / TAU * sin(TAU * u / 20f)
    }
    private const val TAU = 6.2831855f
    fun handX(t: Float) = 70f + 14f * sin(t * 0.55f)
    fun handY(t: Float) = 118f + 7f * sin(t * 0.83f)
    /** finger: root offset x/y, tip offset x/y, radius – relative to the palm centre */
    val FINGERS = arrayOf(
        floatArrayOf(-24f, 4f, -46f, -16f, 7.5f), floatArrayOf(-15f, -18f, -22f, -58f, 6.2f),
        floatArrayOf(-3f, -22f, -4f, -68f, 6.4f), floatArrayOf(9f, -20f, 13f, -61f, 6.0f), floatArrayOf(19f, -13f, 29f, -44f, 5.2f),
    )
    const val PALM_R = 24f
    const val CUP_X = 172f
    const val CUP_TOP = 62f
    const val CUP_BOTTOM = 128f
    /** chips on the board: x, y, w, h, °C above board */
    val CHIPS = arrayOf(floatArrayOf(196f, 156f, 20f, 16f, 46f), floatArrayOf(224f, 150f, 12f, 10f, 24f), floatArrayOf(178f, 160f, 9f, 14f, 12f), floatArrayOf(224f, 168f, 14f, 7f, 16f))
    val BOARD = floatArrayOf(164f, 142f, 82f, 42f)
}

/** A cold camera after plugging in: the sensor warms by 8 °C, and offset and corners drift with it and with time. All in °C. */
object DemoDrift {
    fun sensorC(s: Float) = 8f * (1f - exp(-s / 400f))
    fun offset(warmer: Float, seconds: Float) = 0.5f * warmer + 0.1f * min(seconds, 600f) / 60f
    fun cornerAmp(warmer: Float, seconds: Float) = 0.45f * warmer + 0.05f * min(seconds, 600f) / 60f
    fun corner(x: Int, y: Int): Float { val dx = (x - 118f) / 128f; val dy = (y - 100f) / 96f; val r2 = (dx * dx + dy * dy) / 2f; return r2 * r2 }
}

/** Synthetic scene between 18 and 90 °C with noise, fixed sensor shading and the drift of a sensor that warms up, which the shutter removes. */
class DemoSource(private val diag: Diagnostics) : FrameSource {
    override val kind = SourceKind.DEMO
    override val name = "Demo"
    override val serial = "DEMO-0001"
    override val control: CameraControl = Commands()

    enum class Cover { NONE, COOL, WARM }

    /** Holds a virtual evenly warm surface in front of the camera, for trying the surface compensation. */
    @Volatile var cover = Cover.NONE

    @Volatile private var running = false
    @Volatile private var closed = false
    @Volatile private var lowGain = false
    @Volatile private var holdUntil = 0L
    val started = SystemClock.elapsedRealtime()
    @Volatile private var lastNuc = started
    private var worker: Thread? = null
    private val queue = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "glut-demo-cmd").apply { isDaemon = true } }

    override fun start(sink: FrameSink) {
        running = true
        diag.source = "Demo"
        diag.stream = "synthetic, 256×192, 25 fps"
        worker = thread(name = "glut-demo") { run(sink) }
    }

    override fun stop() {
        running = false
        queue.shutdownNow()
        if (Thread.currentThread() !== worker) worker?.join(1000)
    }

    private fun run(sink: FrameSink) {
        val rnd = Random(7)
        val noise = FloatArray(1 shl 16) { (rnd.nextGaussian() * 0.07 * COUNTS_PER_K).toFloat() }
        val shading = FloatArray(N)
        val response = FloatArray(N)
        val column = FloatArray(W) { (rnd.nextGaussian() * 0.09).toFloat() }
        val still = FloatArray(N)
        for (y in 0 until H) for (x in 0 until W) {
            val i = y * W + x
            val dx = (x - 128f) / 128f
            val dy = (y - 96f) / 96f
            val r2 = (dx * dx + dy * dy) / 2f
            shading[i] = (1.7f * r2 * r2 + 0.5f * r2 + column[x] + (rnd.nextGaussian() * 0.05).toFloat()) * COUNTS_PER_K
            response[i] = (1.0 + rnd.nextGaussian() * 0.002).toFloat()
            still[i] = kelvinCounts(stillScene(x, y))
        }
        val out = ShortArray(N)
        val corners = FloatArray(N) { i -> DemoDrift.corner(i % W, i / W) }
        var next = SystemClock.elapsedRealtime()
        var frames = 0
        while (running) {
            val now = SystemClock.elapsedRealtime()
            val t = DemoScene.time((now - started) / 1000f)
            val nuc = lastNuc
            val warmer = DemoDrift.sensorC((now - started) / 1000f) - DemoDrift.sensorC((nuc - started) / 1000f)
            val driftOffset = DemoDrift.offset(warmer, (now - nuc) / 1000f) * COUNTS_PER_K
            val driftCorner = DemoDrift.cornerAmp(warmer, (now - nuc) / 1000f) * COUNTS_PER_K
            val uniform = if (closed) 31f else when (cover) { Cover.COOL -> 24.5f; Cover.WARM -> 41.5f; Cover.NONE -> 0f }
            val off = rnd.nextInt(1 shl 16)
            if (uniform > 0f) {
                val c = kelvinCounts(uniform)
                for (i in 0 until N) out[i] = clamp(c + (c - REF) * (response[i] - 1f) + shading[i] + driftOffset + corners[i] * driftCorner + noise[(i + off) and 0xFFFF])
            } else {
                val hx = DemoScene.handX(t)
                val hy = DemoScene.handY(t)
                val x0 = (hx - 56).toInt(); val x1 = (hx + 40).toInt(); val y0 = (hy - 78).toInt()
                val chip = 4f * sin(t * 0.4f) * COUNTS_PER_K
                for (y in 0 until H) for (x in 0 until W) {
                    val i = y * W + x
                    var c = still[i]
                    if (c > CHIP_LIMIT && y > 140) c += chip
                    if (y >= y0 && x in x0..x1) {
                        val h = hand(x - hx, y - hy)
                        if (h > 0f) c += (kelvinCounts(HAND_C + 1.6f * min(1f, h * 0.12f) - (if (y - hy < -30) 1.8f * (-(y - hy) - 30) / 40f else 0f)) - c) * min(1f, h)
                    }
                    out[i] = clamp(c + (c - REF) * (response[i] - 1f) + shading[i] + driftOffset + corners[i] * driftCorner + noise[(i + off) and 0xFFFF])
                }
                steam(out, t)
            }
            var flags = if (lowGain) FrameSink.LOW_GAIN else 0
            if (now < holdUntil) flags = flags or FrameSink.CALIBRATING
            sink.onFrame(out, now, flags)
            frames++
            diag.good = frames
            next += 40
            val wait = next - SystemClock.elapsedRealtime()
            if (wait > 0) try { Thread.sleep(wait) } catch (_: InterruptedException) { return } else next = SystemClock.elapsedRealtime()
        }
    }

    private fun clamp(c: Float): Short = c.toInt().coerceIn(0, 65535).toShort()

    private fun kelvinCounts(c: Float) = (c + KELVIN.toFloat()) * COUNTS_PER_K

    private fun stillScene(x: Int, y: Int): Float {
        var t = 21.2f + 1.6f * y / H + 0.5f * sin(x * 0.02f) // wall, a little warmer at the bottom
        if (y > 134) t = 20.0f + 0.4f * sin(x * 0.05f) // table
        // reflection of the cup on the table
        val cx = x - DemoScene.CUP_X
        if (y in 134..150 && abs(cx) < 25) t += 3.5f * (1f - (y - 134) / 16f) * (1f - abs(cx) / 25f)
        val top = DemoScene.CUP_TOP
        val bottom = DemoScene.CUP_BOTTOM
        val rx = 25f - 3f * (y - top) / (bottom - top)
        if (y >= top && y <= bottom + 5 && abs(cx) < rx) {
            val rim = sqrt(max(0f, 1f - (cx / rx) * (cx / rx)))
            if (y < bottom + 5 * rim) t = 47f + 9f * rim + 5f * (y - top) / (bottom - top) - if (y < top + 14) 7f else 0f
        }
        val handle = hypot((x - DemoScene.CUP_X - 28f) / 1f, (y - 94f) / 1.4f)
        if (handle in 8f..13f && x > DemoScene.CUP_X + 21) t = 38f
        val ey = (y - top) / 6f
        val ex = cx / 25f
        if (ex * ex + ey * ey < 1f) t = 71f - 4f * (ex * ex + ey * ey) // hot liquid
        val b = DemoScene.BOARD
        if (x >= b[0] && x < b[0] + b[2] && y >= b[1] && y < b[1] + b[3]) {
            t = 31f
            for (c in DemoScene.CHIPS) {
                val dx = max(0f, max(c[0] - x, x - (c[0] + c[2])))
                val dy = max(0f, max(c[1] - y, y - (c[1] + c[3])))
                val d = hypot(dx, dy)
                t = max(t, 31f + if (d == 0f) c[4] else c[4] * 0.45f * exp(-d / 5f))
            }
        }
        return t
    }

    /** Distance into the hand in pixels, 0 outside. */
    private fun hand(x: Float, y: Float): Float {
        var d = DemoScene.PALM_R - hypot(x, y * 0.92f)
        for (f in DemoScene.FINGERS) d = max(d, f[4] - segment(x, y, f[0], f[1], f[2], f[3]))
        if (y > 0) d = max(d, 17f - abs(x + 1f)) // wrist
        return max(0f, d)
    }

    private fun segment(x: Float, y: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val vx = bx - ax; val vy = by - ay
        val s = (((x - ax) * vx + (y - ay) * vy) / (vx * vx + vy * vy)).coerceIn(0f, 1f)
        return hypot(x - ax - vx * s, y - ay - vy * s)
    }

    private fun steam(out: ShortArray, t: Float) {
        for (y in 14 until 56) {
            val k = (56 - y) / 42f
            val c = DemoScene.CUP_X + 7f * k * sin(y * 0.13f + t * 2.1f)
            val w = 5f + 9f * k
            for (x in max(0, (c - w).toInt())..min(W - 1, (c + w).toInt())) {
                val f = 1f - abs(x - c) / w
                val i = y * W + x
                out[i] = ((out[i].toInt() and 0xFFFF) + (f * (1f - k) * 5f * COUNTS_PER_K).toInt()).toShort()
            }
        }
    }

    private fun run(name: String, delayMs: Long = 0, work: () -> Unit) {
        runCatching { queue.schedule({ work(); diag.log("$name: ok (demo)") }, delayMs, TimeUnit.MILLISECONDS) }
    }

    private inner class Commands : CameraControl {
        override fun nuc(done: (Boolean) -> Unit) {
            holdUntil = SystemClock.elapsedRealtime() + 800
            run("NUC", 500) { lastNuc = SystemClock.elapsedRealtime(); done(true) }
        }

        override fun setGain(high: Boolean, done: (Boolean) -> Unit) = run("gain ${if (high) "high" else "low"}") {
            holdUntil = SystemClock.elapsedRealtime() + 600
            lowGain = !high
            done(true)
        }

        /** The demo camera has no schedule of its own, so the app's scheduler is exercised. */
        override fun setAutoShutter(c: AutoShutterConfig, done: (Boolean) -> Unit) = run("auto shutter") { done(false) }

        override fun setShutterClosed(closed: Boolean, done: (Boolean) -> Unit) = run(if (closed) "close shutter" else "open shutter") {
            this@DemoSource.closed = closed
            done(true)
        }

        override fun readVtemp(done: (Int?) -> Unit) = run("vtemp") {
            val v = (7000 + VTEMP_PER_C * DemoDrift.sensorC((SystemClock.elapsedRealtime() - started) / 1000f)).toInt()
            diag.vtemp = v
            done(v)
        }
    }

    private companion object {
        const val HAND_C = 32.4f
        val REF = (23f + KELVIN.toFloat()) * COUNTS_PER_K
        val CHIP_LIMIT = (60f + KELVIN.toFloat()) * COUNTS_PER_K
    }
}
