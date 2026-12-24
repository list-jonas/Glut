package dev.listjonas.glut

import dev.listjonas.glut.core.COUNTS_PER_K
import dev.listjonas.glut.core.H
import dev.listjonas.glut.core.KELVIN
import dev.listjonas.glut.core.N
import dev.listjonas.glut.core.W
import java.util.Random

fun counts(c: Double) = ((c + KELVIN) * COUNTS_PER_K).toFloat()
fun counts(c: Int) = counts(c.toDouble())

/** Raw frame of a scene given in °C. */
fun frame(scene: (Int, Int) -> Double) = ShortArray(N) { counts(scene(it % W, it / W)).let(Math::round).toShort() }

/** A sensor with vignetting, column noise and slightly different pixels, as in the demo source. */
class Sensor(seed: Long = 1, val dead: Map<Int, Double> = emptyMap()) {
    private val rnd = Random(seed)
    private val column = FloatArray(W) { (rnd.nextGaussian() * 0.09).toFloat() }
    val shading = FloatArray(N) { i ->
        val dx = (i % W - 128f) / 128f
        val dy = (i / W - 96f) / 96f
        val r2 = (dx * dx + dy * dy) / 2f
        (1.7f * r2 * r2 + 0.5f * r2 + column[i % W] + (rnd.nextGaussian() * 0.05).toFloat()) * COUNTS_PER_K
    }
    val response = FloatArray(N) { (1.0 + rnd.nextGaussian() * 0.002).toFloat() }

    /** Averaged frames of a surface (°C) in raw counts, with the noise that 32 frames leave. */
    fun mean(noise: Double = 0.07 / 5.6, surface: (Int, Int) -> Double) = FloatArray(N) { i ->
        dead[i]?.let { return@FloatArray counts(it) }
        val c = counts(surface(i % W, i / W))
        c + (c - REF) * (response[i] - 1f) + shading[i] + (rnd.nextGaussian() * noise * COUNTS_PER_K).toFloat()
    }

    fun frame(surface: (Int, Int) -> Double) = mean(0.07, surface).let { m -> ShortArray(N) { Math.round(m[it]).toShort() } }

    companion object { val REF = counts(23) }
}

/** The same surface after turning the phone by 180°. */
fun turned(surface: (Int, Int) -> Double): (Int, Int) -> Double = { x, y -> surface(W - 1 - x, H - 1 - y) }

fun at(x: Int, y: Int) = y * W + x
