package dev.listjonas.glut.engine

import dev.listjonas.glut.core.Affine
import dev.listjonas.glut.core.Alignment
import dev.listjonas.glut.core.Palette
import dev.listjonas.glut.core.Palettes
import dev.listjonas.glut.core.ViewTransform
import dev.listjonas.glut.core.VisibleTurn
import dev.listjonas.glut.core.parseColor
import dev.listjonas.glut.core.visibleMapping
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.data.SettingsStore
import dev.listjonas.glut.data.Upscale
import dev.listjonas.glut.data.ViewMode
import dev.listjonas.glut.gl.LiveGl
import dev.listjonas.glut.gl.Scene
import dev.listjonas.glut.media.VisibleCamera
import dev.listjonas.glut.media.VisibleInfo
import dev.listjonas.glut.source.SourceKind
import kotlinx.coroutines.flow.MutableStateFlow

data class Zoom(val factor: Float = 1f, val x: Float = 0.5f, val y: Float = 0.5f)

/** Turns settings, device orientation and zoom into the scene that is drawn. */
class LiveView(private val store: SettingsStore, private val sources: SourceManager, private val camera: VisibleCamera, private val gl: LiveGl) {
    val zoom = MutableStateFlow(Zoom())
    /** Surface.ROTATION_* of the display. */
    @Volatile var displayRotation = 0
    @Volatile var portrait = true

    private var key: List<Any?> = emptyList()
    private var cached: Scene? = null

    fun quarter(s: Settings): Int {
        // The camera sits on the phone, so its picture turns with it.
        return mod4(s.quarter + if (s.autoRotate && sources.state.value.kind == SourceKind.USB) upright(camera.info.value) else 0)
    }

    private fun mod4(q: Int) = ((q % 4) + 4) % 4

    /**
     * Quarter turns that put the picture of a camera sitting on the phone upright. With the front lens the
     * thermal camera is plugged in the other way round and turns in the opposite sense.
     */
    private fun upright(info: VisibleInfo?): Int =
        if (sources.state.value.kind != SourceKind.USB) 0 else mod4(if (info?.front == true) 1 + displayRotation else 1 - displayRotation)

    fun palette(s: Settings): Palette = Palettes.find(s.palette, s.userPalettes)

    /** Which camera shows the visible picture, also before it is open. */
    fun lens(s: Settings) = if (sources.state.value.kind == SourceKind.DEMO) "demo" else if (s.frontCamera) "front" else "rear"

    fun turn(s: Settings) = s.visibleTurn[lens(s)] ?: VisibleTurn()

    /** Quarter turns the user has added to the upright picture. */
    fun extra(s: Settings) = mod4(quarter(s) - upright(camera.info.value))

    fun alignmentKey(s: Settings, info: VisibleInfo) = info.lens + (if (upright(info) % 2 != 0) "-portrait" else "-landscape") + turn(s).key

    fun alignment(s: Settings, info: VisibleInfo) = s.alignment[alignmentKey(s, info)] ?: Alignment()

    @Synchronized fun scene(): Scene {
        val s = store.value
        val info = camera.info.value
        val z = zoom.value
        val k = listOf(s, info, z, displayRotation, portrait, sources.state.value.kind)
        cached?.let { if (k.size == key.size && k.indices.all { i -> k[i] === key[i] || (i > 1 && k[i] == key[i]) }) return it }
        key = k
        return build(s, info, z).also { cached = it }
    }

    fun build(s: Settings, info: VisibleInfo?, z: Zoom, alignment: Alignment? = null): Scene {
        val q = quarter(s)
        val t = ViewTransform(q, s.mirrorH, s.mirrorV, z.factor, z.x, z.y)
        var visible = Affine.ID
        var visibleQuarter = 0
        if (info != null) {
            val a = alignment ?: alignment(s, info)
            // Both pictures are matched upright; a manual rotation then turns them together.
            val p = upright(info)
            val swap = !info.drawn && displayRotation % 2 != 0
            if (!info.drawn) visibleQuarter = mod4(if (info.front) -displayRotation else displayRotation)
            visible = visibleMapping(p % 2 != 0, if (swap) info.tanY else info.tanX, if (swap) info.tanX else info.tanY, a, s.fusionDistance, turn(s)) *
                Affine.quarter(q - p).inverse()
        }
        val o = s.optimise
        return Scene(
            mode = if (gl.visibleSupported.value) s.viewMode else ViewMode.THERMAL, transform = t, visible = visible, across = info != null && turn(s).across, visibleQuarter = visibleQuarter,
            visibleMirrored = info?.front == true, visibleDrawn = info?.drawn == true,
            palette = palette(s), inverted = s.inverted, upscale = if (o) s.upscale else Upscale.BILINEAR,
            brightness = s.brightness, contrast = s.contrast, isotherm = s.isotherm, hotspot = s.hotspot,
            alpha = s.fusionAlpha, edges = s.edgeStrength, pip = s.pip, split = s.split,
            edgeColor = parseColor(s.edgeColor), tint = s.tint, swapped = s.viewMode.key in s.swapped,
            stacked = portrait && s.viewMode == ViewMode.SIDE,
        )
    }

    /** Pinch and pan. `cx`, `cy`: gesture centre in the picture (0–1), `dx`, `dy`: movement as a fraction of the picture. */
    fun transform(factor: Float, cx: Float, cy: Float, dx: Float, dy: Float) {
        val z = zoom.value
        val f = (z.factor * factor).coerceIn(1f, 15f)
        // keep the point under the fingers where it is
        val px = z.x + (cx - 0.5f) / z.factor
        val py = z.y + (cy - 0.5f) / z.factor
        setZoom(f, px - (cx - 0.5f) / f - dx / f, py - (cy - 0.5f) / f - dy / f)
    }

    fun setZoom(f: Float, x: Float = zoom.value.x, y: Float = zoom.value.y) {
        val h = 0.5f / f
        zoom.value = Zoom(f, x.coerceIn(h, 1 - h), y.coerceIn(h, 1 - h))
    }
}
