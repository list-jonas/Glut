package dev.listjonas.glut.ui.gallery

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.RotateLeft
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Pentagon
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.listjonas.glut.R
import dev.listjonas.glut.core.GlutMeta
import dev.listjonas.glut.core.MATERIALS
import dev.listjonas.glut.core.Palette
import dev.listjonas.glut.core.Palettes
import dev.listjonas.glut.core.Tool
import dev.listjonas.glut.core.ToolType
import dev.listjonas.glut.core.UserPalette
import dev.listjonas.glut.data.BandMode
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.data.TempUnit
import dev.listjonas.glut.data.ViewMode
import dev.listjonas.glut.media.Exporter
import dev.listjonas.glut.media.Shown
import dev.listjonas.glut.media.correctionText
import dev.listjonas.glut.media.measurements
import dev.listjonas.glut.ui.ChoiceRow
import dev.listjonas.glut.ui.ConfirmDialog
import dev.listjonas.glut.ui.Format
import dev.listjonas.glut.ui.NavRow
import dev.listjonas.glut.ui.Notice
import dev.listjonas.glut.ui.NumberDialog
import dev.listjonas.glut.ui.RowDivider
import dev.listjonas.glut.ui.Section
import dev.listjonas.glut.ui.Sheet
import dev.listjonas.glut.ui.SwitchRow
import dev.listjonas.glut.ui.TemperatureDialog
import dev.listjonas.glut.ui.TemperatureRow
import dev.listjonas.glut.ui.TextDialog
import dev.listjonas.glut.ui.live.ViewParameters
import dev.listjonas.glut.ui.live.label
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.hypot

internal enum class EditorTab(val label: Int) {
    VALUES(R.string.gallery_tab_values), PICTURE(R.string.gallery_tab_picture), RANGE(R.string.gallery_tab_range),
    TOOLS(R.string.gallery_tab_tools), CORRECTION(R.string.gallery_tab_correction), NOTES(R.string.gallery_tab_notes)
}

private const val MAX_SPOTS = 10
private const val MAX_CORNERS = 12

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorPanel(m: EditorModel, s: Settings, actions: Actions, modifier: Modifier) {
    Surface(modifier, color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            PrimaryScrollableTabRow(m.tab.ordinal, edgePadding = 8.dp, containerColor = MaterialTheme.colorScheme.background) {
                EditorTab.entries.forEach { t -> Tab(m.tab == t, { m.tab = t }, text = { Text(stringResource(t.label), maxLines = 1) }) }
            }
            // Each page keeps its own scroll position while the editor is open.
            val scrolls = EditorTab.entries.map { rememberScrollState() }
            Column(
                Modifier.fillMaxWidth().weight(1f).verticalScroll(scrolls[m.tab.ordinal]).padding(horizontal = 12.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                when (m.tab) {
                    EditorTab.VALUES -> ValuesPage(m, s)
                    EditorTab.PICTURE -> PicturePage(m, s)
                    EditorTab.RANGE -> RangePage(m, s)
                    EditorTab.TOOLS -> ToolsPage(m, s, actions)
                    EditorTab.CORRECTION -> CorrectionPage(m, s)
                    EditorTab.NOTES -> NotesPage(m)
                }
            }
        }
    }
}

// ---- values -----------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.ValuesPage(m: EditorModel, s: Settings) {
    val context = LocalContext.current
    val shown = m.shown
    val list = remember(shown, m.meta.tools, m.meta.environment) { shown?.let { measurements(context, it.live, m.meta) }.orEmpty() }
    Section(footer = stringResource(R.string.gallery_values_footer)) {
        TableRow(
            listOf(stringResource(R.string.gallery_col_name), "⌀ " + Format.symbol(s.unit), stringResource(R.string.gallery_min_short), stringResource(R.string.gallery_max_short)),
            true, Modifier,
        )
        list.forEach { r ->
            RowDivider()
            TableRow(
                listOf(r.name, Format.value(r.value, s.unit, r.prefix), r.min?.let { Format.value(it, s.unit, r.minPrefix) }.orEmpty(), r.max?.let { Format.value(it, s.unit, r.maxPrefix) }.orEmpty()),
                false, r.tool?.let { t -> Modifier.clickable { m.selected = t.id; m.tab = EditorTab.TOOLS } } ?: Modifier,
            )
        }
    }
    Labelled(stringResource(R.string.gallery_marks)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip(m.marks.centre, stringResource(R.string.gallery_centre)) { m.marks = m.marks.copy(centre = !m.marks.centre) }
            Chip(m.marks.hot, stringResource(R.string.gallery_max)) { m.marks = m.marks.copy(hot = !m.marks.hot) }
            Chip(m.marks.cold, stringResource(R.string.gallery_min)) { m.marks = m.marks.copy(cold = !m.marks.cold) }
        }
    }
}

@Composable
internal fun TableRow(cells: List<String>, header: Boolean, modifier: Modifier) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier.fillMaxWidth().heightIn(min = if (header) 36.dp else 48.dp).padding(horizontal = 16.dp, vertical = 6.dp).semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically) {
        cells.forEachIndexed { i, t ->
            Text(
                t, Modifier.weight(if (i == 0) 1.5f else 1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                textAlign = if (i == 0) TextAlign.Start else TextAlign.End, color = if (header) quiet else MaterialTheme.colorScheme.onSurface,
                style = if (header) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum", fontWeight = if (i == 1) FontWeight.SemiBold else null),
            )
        }
    }
}

@Composable
private fun Labelled(title: String, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    content()
}

@Composable
private fun Chip(on: Boolean, text: String, onClick: () -> Unit) =
    FilterChip(on, onClick, { Text(text) }, leadingIcon = if (on) { { Icon(Icons.Rounded.Check, null, Modifier.size(18.dp)) } } else null)

// ---- picture ----------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.PicturePage(m: EditorModel, s: Settings) {
    PaletteStrip(m, s)
    Section { SwitchRow(stringResource(R.string.gallery_invert), m.meta.inverted, { on -> m.edit { it.copy(inverted = on) } }) }
    if (m.hasVisible) Labelled(stringResource(R.string.gallery_view_mode)) {
        val now = ViewMode.of(m.meta.viewMode)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ViewMode.entries.forEach { v ->
                Chip(v == now, stringResource(v.label())) { m.edit { it.copy(viewMode = v.key) }; m.zoom.reset() }
            }
        }
        if (now in ADJUSTABLE) Section { ViewParameters(now, m.meta.view ?: s.view(), s.unit) { f -> m.edit { it.copy(view = f(it.view ?: s.view())) } } }
    }
    IsothermSection(m, s.unit)
    Labelled(stringResource(R.string.gallery_orientation)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledTonalIconButton({ rotate(m, -1) }, Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Rounded.RotateLeft, stringResource(R.string.gallery_rotate_left)) }
            FilledTonalIconButton({ rotate(m, 1) }, Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Rounded.RotateRight, stringResource(R.string.gallery_rotate_right)) }
            FilledTonalIconButton({ m.edit { it.copy(mirrorH = !it.mirrorH) }; m.zoom.reset() }, Modifier.size(48.dp)) { Icon(Icons.Rounded.Flip, stringResource(R.string.gallery_mirror_h)) }
            FilledTonalIconButton({ m.edit { it.copy(mirrorV = !it.mirrorV) }; m.zoom.reset() }, Modifier.size(48.dp)) { Icon(Icons.Rounded.Flip, stringResource(R.string.gallery_mirror_v), Modifier.rotate(90f)) }
        }
    }
}

private val ADJUSTABLE = setOf(ViewMode.FUSION, ViewMode.EDGES, ViewMode.HOTSPOT, ViewMode.PIP, ViewMode.SIDE, ViewMode.SPLIT)

/** Mirroring happens after rotating, so with one mirror the sensor has to turn the other way round. */
private fun rotate(m: EditorModel, quarters: Int) {
    m.edit { val q = if (it.mirrorH != it.mirrorV) -quarters else quarters; it.copy(rotation = ((it.rotation / 90 + q) % 4 + 4) % 4 * 90) }
    m.zoom.reset()
}

/** Every palette on the picture's own data. The picture's palette may exist only in the file; it is then listed first. */
@Composable
private fun PaletteStrip(m: EditorModel, s: Settings) {
    val own = m.capture.meta
    val list: List<Pair<Palette, (GlutMeta) -> GlutMeta>> = remember(s.userPalettes, own) {
        val user = s.userPalettes.filter { it.stops.size >= 2 }
        val foreign = own.paletteStops?.takeIf { p -> p.size >= 2 && user.none { it.name == own.palette && it.stops == p } }
            ?.let { UserPalette(own.palette, it) }
        val made = listOfNotNull(foreign) + user
        made.map { u -> u.toPalette() to { g: GlutMeta -> g.copy(palette = u.name, paletteStops = u.stops) } } +
            Palettes.builtIn.map { p -> p to { g: GlutMeta -> g.copy(palette = p.name, paletteStops = null) } }
    }
    val now = m.meta
    val index = list.indexOfFirst { (_, set) -> set(now).let { it.palette == now.palette && it.paletteStops == now.paletteStops } }
        .let { i -> if (i >= 0) i else list.indexOfFirst { it.first.name == Palettes.find(now.palette).name } }
    val state = rememberLazyListState((index - 1).coerceAtLeast(0))
    LazyRow(state = state, contentPadding = PaddingValues(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(list.size, { it }) { i ->
            val (p, set) = list[i]
            val on = i == index
            Column(
                Modifier.width(88.dp).clip(MaterialTheme.shapes.small).selectable(on, role = Role.RadioButton) { m.edit(set) }.padding(2.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val b by thumbnail(m.shown, p, m.meta.inverted)
                Box(
                    Modifier.fillMaxWidth().aspectRatio(4 / 3f).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .border(if (on) 3.dp else 0.dp, if (on) MaterialTheme.colorScheme.primary else Color.Transparent, MaterialTheme.shapes.small),
                ) { b?.let { Image(it, null, Modifier.fillMaxSize().padding(if (on) 3.dp else 0.dp), contentScale = ContentScale.Crop) } }
                Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium, color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun thumbnail(shown: Shown?, p: Palette, inverted: Boolean) = produceState<ImageBitmap?>(null, shown?.thumb, p, inverted) {
    val d = shown ?: return@produceState
    value = withContext(Dispatchers.Default) {
        val table = p.table
        val px = IntArray(d.thumb.size) { val v = (d.thumb[it] * 255f + 0.5f).toInt().coerceIn(0, 255); table[if (inverted) 255 - v else v] }
        Bitmap.createBitmap(px, d.thumbW, d.thumbH, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
}

private val ISO_COLORS = listOf("#00E676" to R.string.gallery_green, "#FF1744" to R.string.gallery_red, "#FFEA00" to R.string.gallery_yellow, "#2979FF" to R.string.gallery_blue, "#FF4DFF" to R.string.gallery_pink, "#FFFFFF" to R.string.gallery_white)

@Composable
private fun IsothermSection(m: EditorModel, unit: TempUnit) {
    val iso = m.meta.isotherm
    val mode = BandMode.of(iso.mode)
    val live = m.shown?.live
    fun set(f: (GlutMeta.Iso) -> GlutMeta.Iso) = m.edit { it.copy(isotherm = f(it.isotherm)) }
    Section(stringResource(R.string.gallery_isotherm), stringResource(R.string.gallery_isotherm_hint)) {
        ChoiceRow(
            stringResource(R.string.gallery_isotherm_mode),
            listOf(
                BandMode.OFF to stringResource(R.string.off), BandMode.ABOVE to stringResource(R.string.gallery_band_above), BandMode.BELOW to stringResource(R.string.gallery_band_below),
                BandMode.BETWEEN to stringResource(R.string.gallery_band_between), BandMode.OUTSIDE to stringResource(R.string.gallery_band_outside),
            ),
            mode, { b ->
                set { i ->
                    // Limits outside of the picture would show nothing: start inside of it.
                    val useless = mode == BandMode.OFF && live != null && !live.cold.isNaN() && (i.high <= live.cold || i.high >= live.hot || i.low <= live.cold || i.low >= live.hot)
                    val n = if (useless && live != null) i.copy(low = live.cold + (live.hot - live.cold) * 0.35f, high = live.cold + (live.hot - live.cold) * 0.7f) else i
                    n.copy(mode = b.key)
                }
            },
        )
        if (mode == BandMode.OFF) return@Section
        val bounds = rememberBounds(live?.cold, live?.hot, iso.low, iso.high)
        when (mode) {
            BandMode.ABOVE -> LimitSlider(stringResource(R.string.gallery_limit), iso.high, bounds, unit) { v -> set { it.copy(high = v, low = minOf(it.low, v)) } }
            BandMode.BELOW -> LimitSlider(stringResource(R.string.gallery_limit), iso.low, bounds, unit) { v -> set { it.copy(low = v, high = maxOf(it.high, v)) } }
            else -> BandSlider(iso.low, iso.high, bounds, unit, 0f) { a, b -> set { it.copy(low = a, high = b) } }
        }
        RowDivider()
        SwitchRow(stringResource(R.string.gallery_isotherm_solid), iso.solid, { on -> set { it.copy(solid = on) } }, stringResource(if (iso.solid) R.string.gallery_isotherm_solid_on else R.string.gallery_isotherm_solid_off))
        if (iso.solid) Row(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 12.dp)) {
            ISO_COLORS.forEach { (hex, name) ->
                val on = iso.color.equals(hex, true)
                val label = stringResource(name)
                val c = Color((0xFF shl 24) or hex.drop(1).toInt(16))
                Box(Modifier.size(48.dp).clip(CircleShape).selectable(on, role = Role.RadioButton) { set { it.copy(color = hex) } }.semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                    Box(Modifier.size(32.dp).clip(CircleShape).background(c).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape), contentAlignment = Alignment.Center) {
                        if (on) Icon(Icons.Rounded.Check, null, Modifier.size(20.dp), tint = if (hex == "#2979FF" || hex == "#FF1744") Color.White else Color.Black)
                    }
                }
            }
        }
    }
}

// ---- sliders ----------------------------------------------------------------------------------------------

/** Slider limits around the picture's own temperatures. They only ever grow, so nothing moves under the finger. */
@Composable
private fun rememberBounds(cold: Float?, hot: Float?, a: Float, b: Float): ClosedFloatingPointRange<Float> {
    val base = remember(cold, hot) {
        if (cold == null || hot == null || cold.isNaN() || hot.isNaN()) minOf(a, b, 0f)..maxOf(a, b, 50f)
        else { val pad = maxOf((hot - cold) * 0.15f, 2f); (cold - pad)..(hot + pad) }
    }
    var lo by remember(base) { mutableStateOf(base.start) }
    var hi by remember(base) { mutableStateOf(base.endInclusive) }
    val l = minOf(lo, a, b)
    val h = maxOf(hi, a, b)
    LaunchedEffect(l, h, base) { lo = l; hi = h }
    return l..h
}

@Composable
private fun ValueButton(label: String, value: Float, unit: TempUnit, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val text = Format.temp(value, unit)
    TextButton({ open = true }, Modifier.semantics { contentDescription = "$label: $text" }) { Text(text, style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")) }
    if (open) TemperatureDialog(label, value.coerceIn(range), unit, range, onDismiss = { open = false }) { onChange(it); open = false }
}

@Composable
private fun LimitSlider(title: String, value: Float, bounds: ClosedFloatingPointRange<Float>, unit: TempUnit, onChange: (Float) -> Unit) =
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            ValueButton(title, value, unit, -100f..1000f, onChange)
        }
        Slider(value.coerceIn(bounds), onChange, Modifier.padding(end = 8.dp).semantics { contentDescription = title }, valueRange = bounds)
    }

/** Lower and upper limit; both can also be typed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BandSlider(low: Float, high: Float, bounds: ClosedFloatingPointRange<Float>, unit: TempUnit, gap: Float, onChange: (Float, Float) -> Unit) {
    val from = stringResource(R.string.gallery_from)
    val to = stringResource(R.string.gallery_to)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        FlowOrRow {
            Row(verticalAlignment = Alignment.CenterVertically) { Text(from, color = MaterialTheme.colorScheme.onSurfaceVariant); ValueButton(from, low, unit, -100f..maxOf(high - gap, -100f)) { onChange(it, high) } }
            Row(verticalAlignment = Alignment.CenterVertically) { Text(to, color = MaterialTheme.colorScheme.onSurfaceVariant); ValueButton(to, high, unit, minOf(low + gap, 1000f)..1000f) { onChange(low, it) } }
        }
        RangeSlider(low..maxOf(low, high), { r -> if (r.endInclusive - r.start >= gap) onChange(r.start, r.endInclusive) }, valueRange = bounds)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowOrRow(content: @Composable () -> Unit) = FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { content() }

// ---- range ------------------------------------------------------------------------------------------------

@Composable
private fun ColumnScope.RangePage(m: EditorModel, s: Settings) {
    val r = m.meta.range
    val live = m.shown?.live
    Section(footer = stringResource(if (r.auto) R.string.gallery_range_auto_hint else R.string.gallery_range_manual_hint)) {
        SwitchRow(stringResource(R.string.gallery_range_auto), r.auto, { on ->
            m.edit { it.copy(range = if (on || live == null) r.copy(auto = on) else GlutMeta.Range(live.lo, live.hi, false)) }
        }, if (r.auto && live != null) Format.value(live.lo, s.unit) + " – " + Format.temp(live.hi, s.unit) else null)
        if (!r.auto) {
            RowDivider()
            BandSlider(r.min, r.max, rememberBounds(live?.cold, live?.hot, r.min, r.max), s.unit, 0.5f) { a, b -> m.edit { it.copy(range = GlutMeta.Range(a, b, false)) } }
        }
    }
}

// ---- tools ------------------------------------------------------------------------------------------------

private fun icon(t: ToolType) = when (t) {
    ToolType.SPOT -> Icons.Rounded.MyLocation
    ToolType.LINE -> Icons.Rounded.Timeline
    ToolType.RECT -> Icons.Rounded.CropSquare
    ToolType.ELLIPSE -> Icons.Rounded.RadioButtonUnchecked
    ToolType.POLYGON -> Icons.Rounded.Pentagon
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.ToolsPage(m: EditorModel, s: Settings, actions: Actions) {
    var clearing by remember { mutableStateOf(false) }
    val tools = m.meta.tools
    Labelled(stringResource(R.string.gallery_add_tool)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToolType.entries.forEach { t ->
                AssistChip({
                    if (t == ToolType.SPOT && tools.count { it.type == ToolType.SPOT } >= MAX_SPOTS) actions.say(R.string.gallery_spots_full)
                    else { m.overlay = true; m.add(t, m.view) }
                }, { Text(stringResource(Exporter.typeName(t))) }, leadingIcon = { Icon(icon(t), null, Modifier.size(18.dp)) })
            }
        }
    }
    val live = m.shown?.live
    val selected = tools.firstOrNull { it.id == m.selected }
    if (selected != null) ToolSection(m, selected, tools, s.unit)
    if (tools.isNotEmpty()) Section(stringResource(R.string.gallery_tools_all), stringResource(R.string.gallery_tools_hint)) {
        tools.forEachIndexed { i, t ->
            if (i > 0) RowDivider(56.dp)
            val r = live?.tools?.firstOrNull { it.tool.id == t.id }
            NavRow(
                Format.label(t, tools), { m.overlay = true; m.selected = if (m.selected == t.id) null else t.id }, stringResource(Exporter.typeName(t.type)), icon(t.type),
                r?.let { Format.temp(it.avg, s.unit, if (t.type == ToolType.SPOT) it.maxPrefix.ifEmpty { it.minPrefix } else "") }, chevron = false,
            )
        }
        RowDivider()
        NavRow(stringResource(R.string.gallery_tools_clear), { clearing = true }, icon = Icons.Rounded.Delete, chevron = false)
    } else Notice(stringResource(R.string.gallery_tools_none))
    if (clearing) ConfirmDialog(stringResource(R.string.gallery_tools_clear), stringResource(R.string.gallery_tools_clear_text), stringResource(R.string.delete), { clearing = false }, destructive = true) {
        m.selected = null
        m.edit { it.copy(tools = emptyList()) }
    }
}

@Composable
private fun ToolSection(m: EditorModel, t: Tool, all: List<Tool>, unit: TempUnit) {
    var naming by remember { mutableStateOf(false) }
    var emissivity by remember { mutableStateOf(false) }
    val r = m.shown?.live?.tools?.firstOrNull { it.tool.id == t.id }
    Section(stringResource(R.string.gallery_tool_selected, Format.label(t, all))) {
        if (r != null && t.type != ToolType.SPOT) {
            TableRow(
                listOf(stringResource(Exporter.typeName(t.type)), "⌀ " + Format.value(r.avg, unit), "↓ " + Format.value(r.min, unit, r.minPrefix), "↑ " + Format.value(r.max, unit, r.maxPrefix)), false,
                Modifier,
            )
            RowDivider()
        }
        NavRow(stringResource(R.string.name), { naming = true }, value = Format.label(t, all), chevron = false)
        RowDivider()
        NavRow(
            stringResource(R.string.gallery_emissivity), { emissivity = true },
            value = t.emissivity?.let { Format.number(it, 2) } ?: stringResource(R.string.gallery_as_picture, Format.number(m.meta.environment.emissivity, 2)), chevron = false,
        )
        if (t.type == ToolType.POLYGON) {
            RowDivider()
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.gallery_corners, t.points.size), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                IconButton({ m.tool(t.id) { it.copy(points = it.points.dropLast(1)) } }, enabled = t.points.size > 3) { Icon(Icons.Rounded.Remove, stringResource(R.string.gallery_corner_remove)) }
                IconButton({ m.tool(t.id, ::withCorner) }, enabled = t.points.size < MAX_CORNERS) { Icon(Icons.Rounded.Add, stringResource(R.string.gallery_corner_add)) }
            }
        }
        RowDivider()
        NavRow(stringResource(R.string.gallery_tool_delete), { m.selected = null; m.edit { g -> g.copy(tools = g.tools.filter { it.id != t.id }) } }, icon = Icons.Rounded.Delete, chevron = false)
    }
    if (naming) TextDialog(stringResource(R.string.gallery_tool_name), t.name, { naming = false }, allowEmpty = true) { n -> m.tool(t.id) { it.copy(name = n) }; naming = false }
    if (emissivity) EmissivitySheet(
        stringResource(R.string.gallery_tool_emissivity), t.emissivity ?: m.meta.environment.emissivity, { emissivity = false },
        onReset = if (t.emissivity != null) { { m.tool(t.id) { it.copy(emissivity = null) }; emissivity = false } } else null,
    ) { v -> m.tool(t.id) { it.copy(emissivity = v) } }
}

/** Splits the longest side in the middle. */
private fun withCorner(t: Tool): Tool {
    val p = t.points
    val i = p.indices.maxByOrNull { val q = p[(it + 1) % p.size]; hypot(q[0] - p[it][0], q[1] - p[it][1]) } ?: return t
    val q = p[(i + 1) % p.size]
    return t.copy(points = p.take(i + 1) + listOf(listOf((p[i][0] + q[0]) / 2, (p[i][1] + q[1]) / 2)) + p.drop(i + 1))
}

// ---- correction -------------------------------------------------------------------------------------------

@Composable
private fun ColumnScope.CorrectionPage(m: EditorModel, s: Settings) {
    val e = m.meta.environment
    fun env(f: (GlutMeta.Env) -> GlutMeta.Env) = m.edit { it.copy(environment = f(it.environment)) }
    var emissivity by remember { mutableStateOf(false) }
    var distance by remember { mutableStateOf(false) }
    var tau by remember { mutableStateOf(false) }
    if (e.emissivity < 0.5f) Notice(stringResource(R.string.gallery_emissivity_low), warning = true)
    Section(stringResource(R.string.gallery_environment), stringResource(R.string.gallery_environment_hint)) {
        NavRow(stringResource(R.string.gallery_emissivity), { emissivity = true }, stringResource(R.string.gallery_emissivity_hint), value = Format.number(e.emissivity, 2), chevron = false)
        RowDivider()
        NavRow(stringResource(R.string.gallery_distance), { distance = true }, value = Format.number(e.distance, 2) + "\u202Fm", chevron = false)
        RowDivider()
        TemperatureRow(stringResource(R.string.gallery_ambient), e.ambientC, s.unit, { v -> env { it.copy(ambientC = v) } }, -50f..100f)
        RowDivider()
        TemperatureRow(stringResource(R.string.gallery_reflected), e.reflectedC, s.unit, { v -> env { it.copy(reflectedC = v) } }, -50f..500f)
        RowDivider()
        NavRow(stringResource(R.string.gallery_tau), { tau = true }, value = e.tau?.let { Format.number(it, 2) } ?: stringResource(R.string.gallery_tau_auto), chevron = false)
        if (e.tau != null) {
            RowDivider()
            NavRow(stringResource(R.string.gallery_tau_reset), { env { it.copy(tau = null) } }, chevron = false)
        }
    }
    val c = m.meta.correction
    val active = c.gain != 1f || c.offset != 0f
    Section(stringResource(R.string.gallery_correction), stringResource(R.string.gallery_correction_hint)) {
        NavRow(
            stringResource(if (active) R.string.gallery_correction_reset else R.string.gallery_correction_none), { m.edit { it.copy(correction = GlutMeta.Correction()) } },
            support = if (active) correctionText(c, s.unit) else null, enabled = active, chevron = false,
        )
    }
    if (emissivity) EmissivitySheet(stringResource(R.string.gallery_emissivity), e.emissivity, { emissivity = false }) { v -> env { it.copy(emissivity = v) } }
    if (distance) NumberDialog(stringResource(R.string.gallery_distance), e.distance, 0.1f..100f, "m", 2, onDismiss = { distance = false }) { v -> env { it.copy(distance = v) }; distance = false }
    if (tau) NumberDialog(stringResource(R.string.gallery_tau), e.tau ?: 1f, 0.01f..1f, "", 2, stringResource(R.string.gallery_tau_hint), { tau = false }) { v -> env { it.copy(tau = v) }; tau = false }
}

/** Slider, exact value and the list of materials. Changes apply at once. */
@Composable
private fun EmissivitySheet(title: String, value: Float, onDismiss: () -> Unit, onReset: (() -> Unit)? = null, onChange: (Float) -> Unit) {
    var typing by remember { mutableStateOf(false) }
    Sheet(title, onDismiss, actions = { TextButton({ typing = true }) { Text(Format.number(value, 2), style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum")) } }) {
        val label = stringResource(R.string.gallery_emissivity)
        Slider(value.coerceIn(0.01f, 1f), { onChange(Math.round(it * 100) / 100f) }, Modifier.padding(horizontal = 24.dp).semantics { contentDescription = label }, valueRange = 0.01f..1f)
        if (value < 0.5f) Notice(stringResource(R.string.gallery_emissivity_low), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), warning = true)
        if (onReset != null) NavRow(stringResource(R.string.gallery_emissivity_reset), onReset, chevron = false)
        Text(stringResource(R.string.gallery_materials), Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        MATERIALS.forEach { (key, v) -> material(key)?.let { NavRow(stringResource(it), { onChange(v) }, value = Format.number(v, 2), chevron = false) } }
    }
    if (typing) NumberDialog(title, value, 0.01f..1f, "", 2, onDismiss = { typing = false }) { onChange(it); typing = false }
}

private fun material(key: String): Int? = when (key) {
    "skin" -> R.string.gallery_mat_skin
    "water" -> R.string.gallery_mat_water
    "paint" -> R.string.gallery_mat_paint
    "paper" -> R.string.gallery_mat_paper
    "wood" -> R.string.gallery_mat_wood
    "concrete" -> R.string.gallery_mat_concrete
    "brick" -> R.string.gallery_mat_brick
    "glass" -> R.string.gallery_mat_glass
    "rubber" -> R.string.gallery_mat_rubber
    "tape" -> R.string.gallery_mat_tape
    "pcb" -> R.string.gallery_mat_pcb
    "rust" -> R.string.gallery_mat_rust
    "copper_ox" -> R.string.gallery_mat_copper_ox
    "alu_anod" -> R.string.gallery_mat_alu_anod
    "steel" -> R.string.gallery_mat_steel
    "alu" -> R.string.gallery_mat_alu
    "copper" -> R.string.gallery_mat_copper
    else -> null
}

// ---- notes ------------------------------------------------------------------------------------------------

@Composable
private fun ColumnScope.NotesPage(m: EditorModel) {
    OutlinedTextField(
        m.meta.title, { t -> m.edit { it.copy(title = t.take(120)) } }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.gallery_title_field)) },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    )
    OutlinedTextField(
        m.meta.notes, { t -> m.edit { it.copy(notes = t.take(20_000)) } }, Modifier.fillMaxWidth(), minLines = 4, label = { Text(stringResource(R.string.gallery_notes)) },
        supportingText = { Text(stringResource(R.string.gallery_notes_hint)) }, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    )
}
