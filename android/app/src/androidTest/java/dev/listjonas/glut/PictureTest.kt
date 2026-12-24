package dev.listjonas.glut

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import dev.listjonas.glut.core.COUNTS_PER_K
import dev.listjonas.glut.core.GlutMeta
import dev.listjonas.glut.core.H
import dev.listjonas.glut.core.KELVIN
import dev.listjonas.glut.core.N
import dev.listjonas.glut.core.W
import dev.listjonas.glut.engine.Still
import dev.listjonas.glut.engine.scene
import dev.listjonas.glut.gl.OffscreenGl
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

/** The whole way of a picture through processing thread and GPU. */
class PictureTest {
    private val black = 20f
    private val white = 32f
    private fun meta(image: GlutMeta.Image, lo: Float = black, hi: Float = white) =
        GlutMeta(palette = "White Hot", range = GlutMeta.Range(lo, hi, false), environment = GlutMeta.Env(1f, 0f, 25f, 25f, 1f), image = image)

    private fun draw(gl: OffscreenGl, f: ShortArray, m: GlutMeta): Bitmap = runBlocking {
        val s = Still(f)
        val l = s.process(m)
        gl.render(s.display, l.lo, l.hi, null, m.scene(false), 4 * W, 4 * H)
    }

    /** Step of 8 K, 5° off the vertical, blurred by one pixel. */
    private fun edge(): ShortArray {
        val r = java.util.Random(3)
        return ShortArray(N) { i ->
            val d = (i % W + 0.5 - 128) * cos(0.0873) + (i / W + 0.5 - 96) * sin(0.0873)
            var c = 0.0
            for (k in -20..20) if (d + k * 0.2 > 0) c += exp(-(k * 0.2) * (k * 0.2) / 2)
            Math.round((22 + 8 * c / 12.533 + r.nextGaussian() * 0.05 + KELVIN) * COUNTS_PER_K).toShort()
        }
    }

    /** Width between 10 and 90 %, and how far the picture goes beyond the two levels. */
    private fun width(b: Bitmap): Pair<Double, Double> {
        val sum = DoubleArray(401); val n = IntArray(401)
        for (y in 200 until 568) for (x in 300 until 724) {
            val d = ((x + 0.5) / 4 - 128) * cos(0.0873) + ((y + 0.5) / 4 - 96) * sin(0.0873)
            val k = Math.round(d * 10).toInt() + 200
            if (k in 0..400) { sum[k] += Color.green(b.getPixel(x, y)).toDouble(); n[k]++ }
        }
        val p = DoubleArray(401) { sum[it] / n[it] }
        val low = p.take(100).average(); val high = p.takeLast(100).average()
        fun at(q: Double) = p.indexOfFirst { it >= low + q * (high - low) } / 10.0
        return at(0.9) - at(0.1) to maxOf(p.max() - high, low - p.min()) / (high - low)
    }

    @Test fun edgesAreSteepWithoutRims() {
        val gl = OffscreenGl()
        val f = edge()
        val (plain, _) = width(draw(gl, f, meta(GlutMeta.Image(sharpness = 0f, noise = 0.05f))))
        val (sharp, rim) = width(draw(gl, f, meta(GlutMeta.Image(noise = 0.05f))))
        gl.close()
        android.util.Log.i("GlutTime", "edge $plain -> $sharp, rim $rim")
        assertTrue("$plain", plain in 2.4..3.0)
        assertTrue("$sharp", sharp < 1.7)
        assertTrue("$rim", rim < 0.03)
    }

    /** Development aid: draws every picture in files/in (256 x 192 little-endian counts) with the settings in its name. */
    @Test fun drawFiles() {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
        val files = File(dir, "in").listFiles() ?: return
        val gl = OffscreenGl()
        for (x in files) {
            val f = ShortArray(N).also { ByteBuffer.wrap(x.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
            val (_, lo, hi, s) = x.name.split("_")
            val b = draw(gl, f, meta(GlutMeta.Image(sharpness = s.toFloat(), noise = 0.05f), lo.toFloat(), hi.toFloat()))
            File(dir, x.name + ".png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        gl.close()
    }

    @Test fun time() {
        val s = Still(edge()); val m = meta(GlutMeta.Image(noise = 0.05f))
        repeat(200) { s.process(m) }
        val t = LongArray(200) { val a = System.nanoTime(); s.process(m); System.nanoTime() - a }.sorted()
        val off = meta(GlutMeta.Image(sharpness = 0f, noise = 0.05f))
        repeat(100) { s.process(off) }
        val u = LongArray(200) { val a = System.nanoTime(); s.process(off); System.nanoTime() - a }.sorted()
        android.util.Log.i("GlutTime", "sharpening %.2f ms".format((t[100] - u[100]) / 1e6) + ", everything %.2f ms".format(t[100] / 1e6))
    }
}
