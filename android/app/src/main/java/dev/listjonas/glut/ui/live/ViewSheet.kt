package dev.listjonas.glut.ui.live

import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PictureInPicture
import androidx.compose.material.icons.rounded.Polyline
import androidx.compose.material.icons.rounded.Splitscreen
import androidx.compose.material.icons.rounded.VerticalSplit
import androidx.compose.material.icons.rounded.Whatshot
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.R
import dev.listjonas.glut.core.GlutMeta
import dev.listjonas.glut.core.colorText
import dev.listjonas.glut.core.parseColor
import dev.listjonas.glut.data.BandMode
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.data.TempUnit
import dev.listjonas.glut.data.ViewMode
import dev.listjonas.glut.source.SourceKind
import dev.listjonas.glut.ui.BaseRow
import dev.listjonas.glut.ui.ChoiceRow
import dev.listjonas.glut.ui.Ember
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.NavRow
import dev.listjonas.glut.ui.Route
import dev.listjonas.glut.ui.RowDivider
import dev.listjonas.glut.ui.Sheet
import dev.listjonas.glut.ui.SliderRow
import dev.listjonas.glut.ui.SwitchRow
import dev.listjonas.glut.ui.TemperatureRow
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Name of a view mode, the same everywhere in the app. */
internal fun ViewMode.label() = MODES.first { it.mode == this }.name

private class ModeText(val mode: ViewMode, val name: Int, val text: Int, val icon: ImageVector)

private val MODES = listOf(
    ModeText(ViewMode.THERMAL, R.string.live_mode_thermal, R.string.live_mode_thermal_text, Icons.Rounded.Whatshot),
    ModeText(ViewMode.EDGES, R.string.live_mode_edges, R.string.live_mode_edges_text, Icons.Rounded.Polyline),
    ModeText(ViewMode.FUSION, R.string.live_mode_fusion, R.string.live_mode_fusion_text, Icons.Rounded.Layers),
    ModeText(ViewMode.HOTSPOT, R.string.live_mode_hotspot, R.string.live_mode_hotspot_text, Icons.Rounded.BlurOn),
    ModeText(ViewMode.PIP, R.string.live_mode_pip, R.string.live_mode_pip_text, Icons.Rounded.PictureInPicture),
    ModeText(ViewMode.SIDE, R.string.live_mode_side, R.string.live_mode_side_text, Icons.Rounded.Splitscreen),
    ModeText(ViewMode.SPLIT, R.string.live_mode_split, R.string.live_mode_split_text, Icons.Rounded.VerticalSplit),
    ModeText(ViewMode.VISIBLE, R.string.live_mode_visible, R.string.live_mode_visible_text, Icons.Rounded.Image),
)

@Composable
internal fun ViewSheet(s: Settings, ui: LiveUi) {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val source by graph.sources.state.collectAsStateWithLifecycle()
    val gate = rememberCameraGate()
    val lenses by produceState(false to false) { value = withContext(Dispatchers.IO) { graph.camera.available(false) to graph.camera.available(true) } }
    fun set(f: (Settings) -> Settings) = graph.settings.update(f)
    Sheet(stringResource(R.string.live_view_title), { ui.sheet = null }, expanded = LocalConfiguration.current.run { screenWidthDp > screenHeightDp }) {
        MODES.forEach { m ->
            val on = m.mode == s.viewMode
            BaseRow(
                stringResource(m.name),
                Modifier.selectable(on, role = Role.RadioButton) { if (m.mode.needsVisible) gate { set { it.copy(viewMode = m.mode) } } else set { it.copy(viewMode = m.mode) } },
                stringResource(m.text), m.icon,
            ) { RadioButton(on, null) }
            if (on) ViewParameters(s.viewMode, s.view(), s.unit) { f -> set { it.withView(f(it.view())) } }
        }
        if (s.viewMode.needsVisible) {
            RowDivider()
            if (source.kind != SourceKind.DEMO && lenses.first && lenses.second) Pick(
                stringResource(R.string.live_lens), listOf(false to stringResource(R.string.live_lens_back), true to stringResource(R.string.live_lens_front)), s.frontCamera,
                { v -> set { it.copy(frontCamera = v) } },
            )
            NavRow(stringResource(R.string.live_align), { ui.sheet = null; nav.open(Route.Alignment) }, support = stringResource(R.string.live_align_text))
        }
    }
}

/** What can be set for a view mode; for the live picture as well as for a saved one. */
@Composable
internal fun ViewParameters(mode: ViewMode, v: GlutMeta.View, unit: TempUnit, set: ((GlutMeta.View) -> GlutMeta.View) -> Unit) {
    @Composable fun percent(f: Float) = stringResource(R.string.live_percent, (f * 100).roundToInt())
    val swapped = mode.key in v.swapped
    SWAPS[mode]?.let { SwitchRow(stringResource(R.string.live_swap), swapped, { n -> set { it.swap(mode.key, n) } }, stringResource(it)) }
    when (mode) {
        ViewMode.FUSION -> SliderRow(stringResource(R.string.live_blend), v.blend, 0f..1f, { n -> set { it.copy(blend = n) } }, percent(v.blend)).also { TintRow(v.tint, true) { n -> set { it.copy(tint = n) } } }
        ViewMode.EDGES -> SliderRow(stringResource(R.string.live_edge_strength), v.edges, 0f..1f, { n -> set { it.copy(edges = n) } }, percent(v.edges)).also {
            EdgeColorRow(v.edgeColor) { n -> set { it.copy(edgeColor = n) } }
            if (swapped) TintRow(v.tint, true) { n -> set { it.copy(tint = n) } }
        }
        ViewMode.HOTSPOT -> {
            val band = BandMode.of(v.hotspotMode)
            ChoiceRow(stringResource(R.string.live_hotspot_where), BandMode.entries.filter { it != BandMode.OFF }.map { it to bandName(it) }, band, { n -> set { it.copy(hotspotMode = n.key) } })
            BandLimits(band, v.hotspotLow, v.hotspotHigh, unit) { lo, hi -> set { it.copy(hotspotLow = lo, hotspotHigh = hi) } }
            TintRow(v.tint, false) { n -> set { it.copy(tint = n) } }
        }
        ViewMode.PIP -> {
            SwitchRow(stringResource(R.string.live_pip_swap), v.pipThermal, { n -> set { it.copy(pipThermal = n) } })
            SliderRow(stringResource(R.string.live_pip_size), v.pipSize, 0.2f..0.7f, { n ->
                set { it.copy(pipSize = n, pipX = it.pipX.coerceAtMost(1f - n), pipY = it.pipY.coerceAtMost(1f - n)) }
            }, percent(v.pipSize))
        }
        ViewMode.SPLIT -> SliderRow(stringResource(R.string.live_split_position), v.split, 0.05f..0.95f, { n -> set { it.copy(split = n) } }, percent(v.split))
        else -> Unit
    }
}

/** What changes when the pictures change places. Picture in picture has its own switch. */
private val SWAPS = mapOf(
    ViewMode.EDGES to R.string.live_swap_edges, ViewMode.FUSION to R.string.live_swap_fusion, ViewMode.HOTSPOT to R.string.live_swap_hotspot,
    ViewMode.SIDE to R.string.live_swap_side, ViewMode.SPLIT to R.string.live_swap_side,
)

private const val WHITE = "#FFFFFF"
private const val BLACK = "#000000"
private val ACCENT = Ember.toArgb()

@Composable
private fun EdgeColorRow(color: String, onChange: (String) -> Unit) {
    val own = "own"
    ChoiceRow(
        stringResource(R.string.live_edge_color),
        listOf("auto" to stringResource(R.string.live_color_auto), WHITE to stringResource(R.string.live_color_white), BLACK to stringResource(R.string.live_color_black), own to stringResource(R.string.live_color_pick)),
        if (color == "auto" || color == WHITE || color == BLACK) color else own, { n -> onChange(if (n == own) colorText(ACCENT) else n) },
    )
    if (color != "auto" && color != WHITE && color != BLACK) ColorRow(parseColor(color) ?: ACCENT, ACCENT) { onChange(colorText(it)) }
}

/** In the hotspot view the phone camera is grey by nature, so there is no separate choice for it. */
@Composable
private fun TintRow(tint: String, natural: Boolean, onChange: (String) -> Unit) {
    val own = "own"
    val color = parseColor(tint)
    ChoiceRow(
        stringResource(R.string.live_tint),
        listOfNotNull(
            if (natural) "natural" to stringResource(R.string.live_tint_natural) else null, (if (natural) "grey" else "natural") to stringResource(R.string.live_tint_grey),
            own to stringResource(R.string.live_color_pick),
        ),
        if (color != null) own else if (natural) tint else "natural", { n -> onChange(if (n == own) colorText(ACCENT) else n) },
    )
    if (color != null) ColorRow(color, ACCENT) { onChange(colorText(it)) }
}

/** "Above" uses the upper limit and "below" the lower one; the pair always stays in order. */
@Composable
internal fun BandLimits(mode: BandMode, low: Float, high: Float, unit: TempUnit, onChange: (Float, Float) -> Unit) {
    when (mode) {
        BandMode.OFF -> Unit
        BandMode.ABOVE -> TemperatureRow(stringResource(R.string.live_threshold), high, unit, { onChange(minOf(low, it), it) })
        BandMode.BELOW -> TemperatureRow(stringResource(R.string.live_threshold), low, unit, { onChange(it, maxOf(high, it)) })
        else -> {
            TemperatureRow(stringResource(R.string.live_limit_low), low, unit, { onChange(it, high) }, range = -50f..maxOf(high, -49f))
            TemperatureRow(stringResource(R.string.live_limit_high), high, unit, { onChange(low, it) }, range = minOf(low, 699f)..700f)
        }
    }
}
