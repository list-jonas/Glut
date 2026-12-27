package dev.listjonas.glut.source

import android.content.res.Resources
import android.os.SystemClock
import dev.listjonas.glut.R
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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** A house on a winter evening. The same geometry was rendered as temperatures and as a photo; both sway together. */
object DemoScene {
    /** Seconds on the clock of the scene: it moves for 20 s and rests for 20 s, so that some calibrations see a still picture. */
    fun time(s: Float): Float {
        val k = floor(s / 40f)
        val u = min(s - k * 40f, 20f)
        return k * 20f + u - 20f / TAU * sin(TAU * u / 20f)
    }
    private const val TAU = 6.2831855f
    /** The rendered scene is larger than the picture, so that the view can sway like a phone held in the hand. In thermal pixels. */
    const val PLATE_W = 340
    const val PLATE_H = 255
    /** Corner of the thermal picture on the plate. */
    fun left(t: Float) = (PLATE_W - W) / 2f + 5f * sin(t * 0.5f)
    fun top(t: Float) = (PLATE_H - H) / 2f + 3f * sin(t * 0.77f)
    const val CHIMNEY_X = 160f
    const val CHIMNEY_Y = 55f

    /** Temperatures at twice the resolution of the sensor, in counts. Rendered by tools/demo-scene. */
    fun plate(res: Resources): FloatArray = res.openRawResource(R.raw.demo_thermal).use { s ->
        val b = s.readBytes()
        FloatArray(PLATE_W * PLATE_H * 4) { i -> ((b[2 * i].toInt() and 0xFF) or ((b[2 * i + 1].toInt() and 0xFF) shl 8)) * 0.01f * COUNTS_PER_K }
    }
}

/** A cold camera after plugging in: the sensor warms by 8 °C, and offset and corners drift with it and with time. All in °C. */
object DemoDrift {
    fun sensorC(s: Float) = 8f * (1f - exp(-s / 400f))
    fun offset(warmer: Float, seconds: Float) = 0.5f * warmer + 0.1f * min(seconds, 600f) / 60f
    fun cornerAmp(warmer: Float, seconds: Float) = 0.45f * warmer + 0.05f * min(seconds, 600f) / 60f
    fun corner(x: Int, y: Int): Float { val dx = (x - 118f) / 128f; val dy = (y - 100f) / 96f; val r2 = (dx * dx + dy * dy) / 2f; return r2 * r2 }
}

/** Synthetic scene between −11 and 56 °C with noise, fixed sensor shading and the drift of a sensor that warms up, which the shutter removes. */
class DemoSource(private val res: Resources, private val diag: Diagnostics) : FrameSource {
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
        val plate = DemoScene.plate(res)
        for (y in 0 until H) for (x in 0 until W) {
            val i = y * W + x
            val dx = (x - 128f) / 128f
            val dy = (y - 96f) / 96f
            val r2 = (dx * dx + dy * dy) / 2f
            shading[i] = (1.7f * r2 * r2 + 0.5f * r2 + column[x] + (rnd.nextGaussian() * 0.05).toFloat()) * COUNTS_PER_K
            response[i] = (1.0 + rnd.nextGaussian() * 0.002).toFloat()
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
                val w = DemoScene.PLATE_W * 2
                val u = DemoScene.left(t) * 2f + 0.5f
                val v = DemoScene.top(t) * 2f + 0.5f
                val x0 = u.toInt(); val y0 = v.toInt()
                val fx = u - x0; val fy = v - y0
                for (y in 0 until H) for (x in 0 until W) {
                    val i = y * W + x
                    val p = (y0 + 2 * y) * w + x0 + 2 * x
                    val c = (plate[p] * (1f - fx) + plate[p + 1] * fx) * (1f - fy) + (plate[p + w] * (1f - fx) + plate[p + w + 1] * fx) * fy
                    out[i] = clamp(c + (c - REF) * (response[i] - 1f) + shading[i] + driftOffset + corners[i] * driftCorner + noise[(i + off) and 0xFFFF])
                }
                smoke(out, t)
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

    /** Rises from the chimney and drifts off to the right. */
    private fun smoke(out: ShortArray, t: Float) {
        val x0 = DemoScene.CHIMNEY_X - DemoScene.left(t)
        val y0 = DemoScene.CHIMNEY_Y - DemoScene.top(t)
        for (x in max(0, (x0 - 4).toInt()) until min(W, (x0 + 74).toInt())) {
            val d = max(0f, x - x0)
            val k = d / 74f
            val c = y0 - 13f * (1f - exp(-d / 16f)) - 0.05f * d + (0.5f + 2.6f * k) * sin(d * 0.16f - t * 1.7f)
            val r = 2.4f + 8f * k
            for (y in max(0, (c - r).toInt())..min(H - 1, (c + r).toInt())) {
                val f = 1f - abs(y - c) / r
                if (f <= 0f || (x < x0 && y > y0 - 1)) continue
                val i = y * W + x
                out[i] = clamp((out[i].toInt() and 0xFFFF) + f * f * (1f - k) * (1f - k) * (0.8f + 0.2f * sin(d * 0.4f - t * 3.1f)) * 7f * COUNTS_PER_K)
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
        val REF = (23f + KELVIN.toFloat()) * COUNTS_PER_K
    }
}
