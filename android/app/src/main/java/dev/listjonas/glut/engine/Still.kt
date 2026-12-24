package dev.listjonas.glut.engine

import dev.listjonas.glut.core.COUNTS_PER_K
import dev.listjonas.glut.core.GainController
import dev.listjonas.glut.core.GlutMeta
import dev.listjonas.glut.core.H
import dev.listjonas.glut.core.KELVIN
import dev.listjonas.glut.core.N
import dev.listjonas.glut.core.NoiseMeter
import dev.listjonas.glut.core.Palette
import dev.listjonas.glut.core.Palettes
import dev.listjonas.glut.core.RadiometricLut
import dev.listjonas.glut.core.RadiometricParams
import dev.listjonas.glut.core.ToneMapper
import dev.listjonas.glut.core.ToneMode
import dev.listjonas.glut.core.ToolEvaluator
import dev.listjonas.glut.core.UserPalette
import dev.listjonas.glut.core.ViewTransform
import dev.listjonas.glut.core.Affine
import dev.listjonas.glut.core.W
import dev.listjonas.glut.data.BandMode
import dev.listjonas.glut.data.Isotherm
import dev.listjonas.glut.data.Upscale
import dev.listjonas.glut.data.ViewMode
import dev.listjonas.glut.gl.Scene

fun GlutMeta.params() = RadiometricParams(environment.emissivity, environment.distance, environment.ambientC, environment.reflectedC, environment.tau, correction.gain, correction.offset)

fun GlutMeta.resolvePalette(): Palette = paletteStops?.takeIf { it.size >= 2 }?.let { UserPalette(palette, it).toPalette() } ?: Palettes.find(palette)

fun GlutMeta.isothermSetting() = Isotherm(
    BandMode.of(isotherm.mode), isotherm.low, isotherm.high, isotherm.solid,
    runCatching { (0xFF shl 24) or isotherm.color.removePrefix("#").takeLast(6).toInt(16) }.getOrDefault(0xFF00E676.toInt()),
)

/** Scene of a saved picture; visible.jpg is stored upright as it was seen. */
fun GlutMeta.scene(hasVisible: Boolean): Scene {
    val q = ((rotation / 90) % 4 + 4) % 4
    val m = alignment?.matrix
    val map = if (m != null && m.size >= 6) Affine(m[0], m[1], m[2], m[3], m[4], m[5]) else Affine.ID
    return Scene(
        mode = if (hasVisible) ViewMode.of(viewMode) else ViewMode.THERMAL,
        transform = ViewTransform(q, mirrorH, mirrorV),
        visible = map * Affine.quarter(q).inverse(), across = visibleRotation / 90 % 2 != 0,
        palette = resolvePalette(), inverted = inverted, isotherm = isothermSetting(),
        upscale = Upscale.entries.firstOrNull { it.name.equals(image?.upscale, true) } ?: Upscale.BICUBIC,
        brightness = image?.brightness ?: 128, contrast = image?.contrast ?: 128,
    )
}

/** The pipeline for one saved picture. */
class Still(private val thermal: ShortArray) {
    private val counts = FloatArray(N) { (thermal[it].toInt() and 0xFFFF).toFloat() }
    val temps = FloatArray(N)
    val display = FloatArray(2 * N)
    var lo = 0f
        private set
    var hi = 1f
        private set
    private val lut = RadiometricLut()
    private val tone = ToneMapper()
    /** Structures of the scene are part of this estimate, so it is limited. */
    private val ownGrain by lazy { minOf(NoiseMeter().grain(counts) / COUNTS_PER_K, 0.1f) }
    private val evaluator = ToolEvaluator()

    fun process(m: GlutMeta): Live {
        val p = m.params()
        lut.update(p)
        var a = -1
        var b = -1
        var sum = 0.0
        var n = 0
        for (i in 0 until N) {
            val t = lut.table[thermal[i].toInt() and 0xFFFF]
            temps[i] = t
            if (!t.isNaN()) {
                if (a < 0 || t < temps[a]) a = i
                if (b < 0 || t > temps[b]) b = i
                sum += t; n++
            }
        }
        if (m.range.auto) {
            val s = temps.copyOf().also { it.sort() } // NaN sorts to the end
            lo = if (n > 0) s[(n * 0.005f).toInt()] else 0f
            hi = if (n > 0) s[(n * 0.995f).toInt()] else 1f
            if (hi - lo < 2f) { val c = (lo + hi) / 2; lo = c - 1; hi = c + 1 }
        } else { lo = m.range.min; hi = maxOf(m.range.max, m.range.min + 0.1f) }
        val i = m.image ?: GlutMeta.Image()
        val grain = if (i.noise > 0f) i.noise else ownGrain
        tone.map(temps, lo, hi, ToneMode.entries.firstOrNull { it.name.equals(i.tone, true) } ?: ToneMode.LINEAR, i.sharpness, display, noise = grain * lut.slope(counts[N / 2 + W / 2].toInt()))
        val c = (H / 2) * W + W / 2
        var centre = 0f
        var centreCounts = 0f
        for (y in -1..1) for (x in -1..1) { centre += temps[c + y * W + x]; centreCounts += counts[c + y * W + x] }
        val high = m.gain != "low"
        return Live(
            centre / 9, if (b >= 0) temps[b] else Float.NaN, b, if (a >= 0) temps[a] else Float.NaN, a,
            if (n > 0) (sum / n).toFloat() else Float.NaN, lo, hi, high,
            m.tools.map { evaluator.evaluate(it, temps, counts, p, high) }, null, false, false, 0f, null, null,
            Prefixes(
                if (centre.isNaN()) "" else prefix(centreCounts / 9, high),
                if (b >= 0) prefix(counts[b], high) else "", if (a >= 0) prefix(counts[a], high) else "",
                if (m.range.auto) prefix(lo, high, p) else "", if (m.range.auto) prefix(hi, high, p) else "",
            ),
        )
    }

    private fun prefix(counts: Float, high: Boolean) = GainController.prefix(counts / COUNTS_PER_K - KELVIN.toFloat(), high)

    /** Prefix for an end of the automatic range: looks up the sensor value of this temperature. */
    private fun prefix(t: Float, high: Boolean, p: RadiometricParams) = prefix((p.toApparentK(t.toDouble()) * COUNTS_PER_K).toFloat(), high)
}
