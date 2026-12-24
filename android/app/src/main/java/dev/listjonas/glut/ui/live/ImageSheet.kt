package dev.listjonas.glut.ui.live

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.R
import dev.listjonas.glut.core.FRAME_RATES
import dev.listjonas.glut.core.ToneMode
import dev.listjonas.glut.data.BandMode
import dev.listjonas.glut.data.Isotherm
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.data.Upscale
import dev.listjonas.glut.ui.ChoiceRow
import dev.listjonas.glut.ui.Format
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.NavRow
import dev.listjonas.glut.ui.RowDivider
import dev.listjonas.glut.ui.Sheet
import dev.listjonas.glut.ui.SliderRow
import dev.listjonas.glut.ui.SwitchRow
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

@Composable
internal fun ImageSheet(s: Settings, ui: LiveUi) {
    val graph = LocalGraph.current
    val zoom by graph.view.zoom.collectAsStateWithLifecycle()
    fun set(f: (Settings) -> Settings) = graph.settings.update(f)
    fun zoomTo(f: Float) { graph.view.setZoom(f); graph.gl.requestRender() }
    Sheet(stringResource(R.string.live_image), { ui.sheet = null }, actions = {
        TextButton({
            val d = Settings()
            set {
                it.copy(
                    optimise = d.optimise, brightness = d.brightness, contrast = d.contrast, sharpness = d.sharpness, tone = d.tone, denoise = d.denoise,
                    upscale = d.upscale, quarter = d.quarter, mirrorH = d.mirrorH, mirrorV = d.mirrorV, autoRotate = d.autoRotate, visibleTurn = d.visibleTurn,
                )
            }
            zoomTo(1f)
        }) { Text(stringResource(R.string.reset)) }
    }) {
        SliderRow(stringResource(R.string.live_zoom), ln(zoom.factor), 0f..ln(15f), { zoomTo(exp(it)) }, Format.number(zoom.factor, 1) + "×")
        SliderRow(stringResource(R.string.live_brightness), s.brightness.toFloat(), 0f..255f, { v -> set { it.copy(brightness = snap(v)) } }, s.brightness.toString())
        SliderRow(stringResource(R.string.live_contrast), s.contrast.toFloat(), 0f..255f, { v -> set { it.copy(contrast = snap(v)) } }, s.contrast.toString())
        RowDivider()
        SwitchRow(stringResource(R.string.live_optimise), s.optimise, { v -> set { it.copy(optimise = v) } }, support = stringResource(R.string.live_optimise_text))
        if (s.optimise) {
            SliderRow(stringResource(R.string.live_sharpness), s.sharpness, 0f..1f, { v -> set { it.copy(sharpness = v) } }, stringResource(R.string.live_percent, (s.sharpness * 100).roundToInt()))
            ChoiceRow(
                stringResource(R.string.live_tone),
                listOf(ToneMode.LINEAR to stringResource(R.string.live_tone_linear), ToneMode.HISTOGRAM to stringResource(R.string.live_tone_histogram), ToneMode.DETAIL to stringResource(R.string.live_tone_detail)),
                s.tone, { v -> set { it.copy(tone = v) } }, support = stringResource(R.string.live_tone_text),
            )
            ChoiceRow(
                stringResource(R.string.live_denoise),
                listOf(0 to stringResource(R.string.off), 1 to stringResource(R.string.live_low), 2 to stringResource(R.string.live_medium), 3 to stringResource(R.string.live_high)),
                s.denoise, { v -> set { it.copy(denoise = v) } },
            )
            ChoiceRow(
                stringResource(R.string.live_upscale),
                listOf(Upscale.NEAREST to stringResource(R.string.live_upscale_nearest), Upscale.BILINEAR to stringResource(R.string.live_upscale_bilinear), Upscale.BICUBIC to stringResource(R.string.live_upscale_bicubic)),
                s.upscale, { v -> set { it.copy(upscale = v) } },
            )
        }
        RowDivider()
        ChoiceRow(
            stringResource(R.string.settings_rate), FRAME_RATES.map { it to if (it == FRAME_RATES[0]) stringResource(R.string.settings_rate_max) else stringResource(R.string.live_fps, it.toString()) },
            s.frameRate, { v -> set { it.copy(frameRate = v) } },
        )
        ChoiceRow(stringResource(R.string.live_rotation), (0..3).map { it to stringResource(R.string.live_degrees, it * 90) }, s.quarter, { v -> set { it.copy(quarter = v) } })
        SwitchRow(stringResource(R.string.live_auto_rotate), s.autoRotate, { v -> set { it.copy(autoRotate = v) } }, support = stringResource(R.string.live_auto_rotate_text))
        SwitchRow(stringResource(R.string.live_mirror_h), s.mirrorH, { v -> set { it.copy(mirrorH = v) } })
        SwitchRow(stringResource(R.string.live_mirror_v), s.mirrorV, { v -> set { it.copy(mirrorV = v) } })
        VisibleRotation(s) { f -> set(f) }
        RowDivider()
        NavRow(stringResource(R.string.live_isotherm), { ui.sheet = LiveSheet.ISOTHERM }, value = bandName(s.isotherm.mode))
    }
}

/** The phone camera's own rotation and mirroring, for the lens in use. */
@Composable
internal fun VisibleRotation(s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val graph = LocalGraph.current
    val lens = graph.view.lens(s)
    val t = graph.view.turn(s)
    ChoiceRow(
        stringResource(R.string.live_visible_rotation), (0..3).map { it to stringResource(R.string.live_degrees, it * 90) }, t.quarter, { v -> set { it.withTurn(lens, t.copy(quarter = v)) } },
        support = stringResource(R.string.live_visible_rotation_text),
    )
    SwitchRow(stringResource(R.string.live_mirror_visible), t.mirror, { v -> set { it.withTurn(lens, t.copy(mirror = v)) } })
}

/** The neutral middle is easy to hit. */
private fun snap(v: Float) = v.roundToInt().let { if (it in 125..131) 128 else it }

@Composable
internal fun IsothermSheet(s: Settings, ui: LiveUi) {
    val graph = LocalGraph.current
    val i = s.isotherm
    fun set(f: (Isotherm) -> Isotherm) = graph.settings.update { it.copy(isotherm = f(it.isotherm)) }
    Sheet(stringResource(R.string.live_isotherm), { ui.sheet = null }) {
        Text(stringResource(R.string.live_isotherm_text), Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        ChoiceRow(stringResource(R.string.live_isotherm_where), BandMode.entries.map { it to bandName(it) }, i.mode, { v -> set { it.copy(mode = v) } })
        if (i.mode != BandMode.OFF) {
            BandLimits(i.mode, i.low, i.high, s.unit) { lo, hi -> set { it.copy(low = lo, high = hi) } }
            TextButton({
                graph.engine.live.value?.let { l ->
                    if (!l.lo.isNaN() && !l.hi.isNaN()) set { it.copy(low = l.lo + (l.hi - l.lo) * 0.3f, high = l.lo + (l.hi - l.lo) * 0.7f) }
                }
            }, Modifier.padding(horizontal = 4.dp)) { Text(stringResource(R.string.live_isotherm_from_picture)) }
            RowDivider()
            Pick(
                stringResource(R.string.live_isotherm_style), listOf(true to stringResource(R.string.live_isotherm_solid), false to stringResource(R.string.live_isotherm_grey)), i.solid,
                { v -> set { it.copy(solid = v) } }, support = stringResource(if (i.solid) R.string.live_isotherm_solid_text else R.string.live_isotherm_grey_text),
            )
            if (i.solid) ColorRow(i.color) { c -> set { it.copy(color = c) } }
        }
    }
}
