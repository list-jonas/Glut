@file:OptIn(ExperimentalLayoutApi::class)

package dev.listjonas.glut.ui.live

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FilterCenterFocus
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsPaused
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.R
import dev.listjonas.glut.core.Tool
import dev.listjonas.glut.core.ToolType
import dev.listjonas.glut.core.Turning
import dev.listjonas.glut.data.BandMode
import dev.listjonas.glut.data.DEFAULT_PROFILE
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.data.ViewMode
import dev.listjonas.glut.engine.Connection
import dev.listjonas.glut.source.SourceKind
import dev.listjonas.glut.ui.Format
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.Route
import kotlin.math.exp
import kotlin.math.ln
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Values, hints and quick actions next to or below the picture. */
@Composable
internal fun Info(s: Settings, source: Connection, ui: LiveUi, beside: Boolean) {
    val draft = ui.draft
    val tool = s.activeTools.firstOrNull { it.id == ui.selected }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        if (draft != null) DraftBar(ui, draft) else if (tool != null) ToolBar(s, ui, tool)
        Readouts(s)
        // Next to the picture the room is short: what is used all the time comes before what only informs.
        if (beside) QuickActions(s, ui)
        StatusChips(s, source)
        if (s.viewMode in FUSED) Distance(s)
        if (s.pro && s.panel != Settings.Panel.NONE) Panel(s, ui)
        if (!beside) QuickActions(s, ui)
    }
}

private val FUSED = setOf(ViewMode.FUSION, ViewMode.EDGES, ViewMode.HOTSPOT, ViewMode.SPLIT)

@Composable
private fun Readouts(s: Settings) {
    val graph = LocalGraph.current
    val live by graph.engine.slow.collectAsStateWithLifecycle()
    val l = live ?: return
    val large = LocalDensity.current.fontScale > 1.3f
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        val columns = if (large || maxWidth < 320.dp) 2 else 4
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(
                Triple(R.string.live_max, Format.temp(l.hot, s.unit, l.prefix.hot), Color(0xFFFF8A7E)),
                Triple(R.string.live_centre, Format.temp(l.centre, s.unit, l.prefix.centre), MaterialTheme.colorScheme.onSurface),
                Triple(R.string.live_min, Format.temp(l.cold, s.unit, l.prefix.cold), Color(0xFF8ACBFF)),
                Triple(R.string.live_average, Format.temp(l.average, s.unit), MaterialTheme.colorScheme.onSurface),
            ).chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                    row.forEach { (name, value, color) ->
                        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { }) {
                            Text(stringResource(name), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(value, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"), color = color, softWrap = true)
                        }
                    }
                }
            }
            val d = s.delta
            val v = l.delta
            if (s.pro && d != null && v != null) Text(
                stringResource(R.string.live_delta_value, refName(d.a, s), refName(d.b, s), Format.delta(v, s.unit)),
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            )
        }
    }
}

/** "S1", "R2 max", "Hottest". */
@Composable
internal fun refName(ref: String, s: Settings): String = when (ref) {
    "centre" -> stringResource(R.string.live_centre)
    "hot" -> stringResource(R.string.live_hottest)
    "cold" -> stringResource(R.string.live_coldest)
    else -> {
        val name = s.tools.firstOrNull { it.id == ref.substringBefore(':') }?.let { Format.label(it, s.tools) } ?: "–"
        when (ref.substringAfter(':', "")) {
            "min" -> stringResource(R.string.live_ref_min, name)
            "max" -> stringResource(R.string.live_ref_max, name)
            "avg" -> stringResource(R.string.live_ref_avg, name)
            else -> name
        }
    }
}

/** Everything that lasts and influences the picture or the values. */
@Composable
private fun StatusChips(s: Settings, source: Connection) {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val shutter by remember { graph.shutter.state.map { it.available to it.closed }.distinctUntilChanged() }.collectAsStateWithLifecycle(false to false)
    // The serial arrives a moment after the first pictures.
    val sensor by remember { graph.engine.slow.map { (it?.highGain != false) to graph.engine.serial() }.distinctUntilChanged() }.collectAsStateWithLifecycle(true to "")
    val tick by graph.permissionTick.collectAsStateWithLifecycle()
    val visibleMissing = remember(tick, s.viewMode, source.kind) { s.viewMode.needsVisible && source.kind != SourceKind.DEMO && !graph.camera.permitted() }
    val gate = rememberCameraGate()
    val cameraFailed by graph.camera.failed.collectAsStateWithLifecycle()
    val visibleSupported by graph.gl.visibleSupported.collectAsStateWithLifecycle()
    val unsaved by graph.flats.unsaved.collectAsStateWithLifecycle()
    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        if (source.kind == SourceKind.DEMO) Pill(stringResource(R.string.live_leave_demo), icon = Icons.Rounded.Close, tint = MaterialTheme.colorScheme.primary) { graph.sources.leave() }
        if (source.kind == SourceKind.FILE) Pill(stringResource(R.string.live_leave_file), icon = Icons.Rounded.Close, tint = MaterialTheme.colorScheme.primary) { graph.sources.leave() }
        if (shutter.second) Pill(stringResource(R.string.live_shutter_open), icon = Icons.Rounded.Lock, tint = Warn) { graph.shutter.setClosed(false) }
        if (visibleMissing) Pill(stringResource(R.string.live_allow_camera), icon = Icons.Rounded.PhotoCamera, tint = Warn) { gate { } }
        if (s.viewMode.needsVisible && !visibleSupported) Pill(stringResource(R.string.live_visible_unsupported), icon = Icons.Rounded.WarningAmber, tint = Warn) { graph.settings.update { it.copy(viewMode = ViewMode.THERMAL) } }
        else if (s.viewMode.needsVisible && cameraFailed) Pill(stringResource(R.string.live_camera_failed), icon = Icons.Rounded.Refresh, tint = Warn) { graph.camera.open(s.frontCamera, source.kind == SourceKind.DEMO) }
        if (unsaved != null) Pill(stringResource(R.string.live_flat_unsaved), icon = Icons.Rounded.WarningAmber, tint = Warn) { nav.open(Route.Calibration) }
        if (shutter.first && !s.autoShutter.on) Pill(stringResource(R.string.live_auto_off_warning), icon = Icons.Rounded.WarningAmber, tint = Warn) { nav.open(Route.Calibration) }
        if (s.alarmPaused) Pill(stringResource(R.string.live_alarm_paused), icon = Icons.Rounded.NotificationsPaused, tint = Warn) { graph.settings.update { it.copy(pro = true) } }
        if (s.correction.active) Pill(stringResource(R.string.live_correction_active), icon = Icons.Rounded.Tune, tint = MaterialTheme.colorScheme.primary) { nav.open(Route.TemperatureCorrection) }
        if (source.kind != SourceKind.FILE && s.flat.on && s.flat.activeId(sensor.second, sensor.first) != null)
            Pill(stringResource(R.string.live_flat_active), icon = Icons.Rounded.GridOn, tint = MaterialTheme.colorScheme.primary) { nav.open(Route.Calibration) }
    }
}

/** The distance only matters once the pictures are aligned at two distances; before that the link leads there. */
@Composable
private fun Distance(s: Settings) {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val info by graph.camera.info.collectAsStateWithLifecycle()
    val i = info ?: return
    if (graph.view.alignment(s, i).points.size < 2) {
        Pill(stringResource(R.string.live_align), icon = Icons.Rounded.FilterCenterFocus, tint = MaterialTheme.colorScheme.primary) { nav.open(Route.Alignment) }
        return
    }
    val text = stringResource(R.string.live_metres, Format.number(s.fusionDistance, 1))
    val label = stringResource(R.string.live_distance)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Icon(Icons.Rounded.Straighten, label)
        Slider(
            ln(s.fusionDistance.coerceIn(0.2f, 10f)), { v -> graph.settings.update { it.copy(fusionDistance = exp(v)) } },
            Modifier.weight(1f).semantics { contentDescription = label; stateDescription = text }, valueRange = ln(0.2f)..ln(10f),
        )
        Text(text, style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
    }
}

@Composable
private fun QuickActions(s: Settings, ui: LiveUi) {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val frozen by graph.engine.frozen.collectAsStateWithLifecycle()
    val both = s.viewMode.needsVisible && s.viewMode != ViewMode.VISIBLE
    if (ui.rotating && both) { RotateBar(s, ui); return }
    FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
        Toggle(if (frozen) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, stringResource(if (frozen) R.string.live_unfreeze else R.string.live_freeze), frozen) { graph.engine.setFrozen(!frozen) }
        IconButton({
            if (both) ui.rotating = true
            else graph.settings.update { it.turned(if (it.viewMode == ViewMode.VISIBLE) Turning.VISIBLE else Turning.THERMAL, graph.view.lens(it)) }
        }) { Icon(Icons.AutoMirrored.Rounded.RotateRight, stringResource(R.string.live_rotate)) }
        Toggle(Icons.Rounded.Flip, stringResource(R.string.live_mirror), s.mirrorH) { graph.settings.update { it.copy(mirrorH = !it.mirrorH) } }
        IconButton({ ui.sheet = LiveSheet.IMAGE }) { Icon(Icons.Rounded.Tune, stringResource(R.string.live_image)) }
        Toggle(Icons.Rounded.Contrast, stringResource(R.string.live_isotherm), s.isotherm.mode != BandMode.OFF) { ui.sheet = LiveSheet.ISOTHERM }
        val p = s.profile
        val weak = p.emissivity < 0.5f
        val name = p.name.ifBlank { if (p.id == DEFAULT_PROFILE) stringResource(R.string.live_env_default) else "" }
        val label = stringResource(R.string.live_env_label, name, Format.number(p.emissivity, 2))
        Pill(
            "ε " + Format.number(p.emissivity, 2), Modifier.semantics { contentDescription = label },
            if (weak) Icons.Rounded.WarningAmber else Icons.Rounded.Thermostat, tint = if (weak) Warn else MaterialTheme.colorScheme.onSurfaceVariant,
        ) { nav.open(Route.Environment) }
    }
}

/** Takes the place of the quick actions, so the picture stays in view while it is turned. */
@Composable
private fun RotateBar(s: Settings, ui: LiveUi) {
    val graph = LocalGraph.current
    val lens = graph.view.lens(s)
    BackHandler { ui.rotating = false }
    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        for ((what, name) in listOf(Turning.BOTH to R.string.live_rotate_both, Turning.THERMAL to R.string.live_rotate_thermal, Turning.VISIBLE to R.string.live_rotate_visible)) {
            val label = stringResource(R.string.live_rotate_what, stringResource(name))
            Pill(stringResource(name), Modifier.semantics { contentDescription = label }, Icons.AutoMirrored.Rounded.RotateRight, tint = MaterialTheme.colorScheme.primary) {
                graph.settings.update { it.turned(what, lens) }
            }
        }
        Toggle(Icons.Rounded.Flip, stringResource(R.string.live_mirror_visible), graph.view.turn(s).mirror) {
            graph.settings.update { it.withTurn(lens, graph.view.turn(it).mirrored(graph.view.extra(it))) }
        }
        TextButton({ graph.settings.update { it.unturned(lens) } }, enabled = s != s.unturned(lens)) { Text(stringResource(R.string.reset)) }
        IconButton({ ui.rotating = false }) { Icon(Icons.Rounded.Check, stringResource(R.string.done)) }
    }
}

@Composable
private fun Toggle(icon: ImageVector, label: String, on: Boolean, onClick: () -> Unit) = IconToggleButton(on, { onClick() }) {
    Icon(icon, label, tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun DraftBar(ui: LiveUi, points: List<List<Float>>) {
    val graph = LocalGraph.current
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(pluralStringResource(R.plurals.live_polygon_hint, points.size, points.size), style = MaterialTheme.typography.bodyMedium)
        FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Button({
                val t = Tool(newId(), ToolType.POLYGON, points)
                graph.settings.update { it.copy(tools = it.tools + t) }
                ui.draft = null
                ui.selected = t.id
            }, enabled = points.size >= 3) { Text(stringResource(R.string.done)) }
            IconButton({ ui.draft = points.dropLast(1) }, enabled = points.isNotEmpty()) { Icon(Icons.AutoMirrored.Rounded.Undo, stringResource(R.string.live_polygon_undo)) }
            IconButton({ ui.draft = null }) { Icon(Icons.Rounded.Close, stringResource(R.string.cancel)) }
        }
    }
}

@Composable
private fun ToolBar(s: Settings, ui: LiveUi, tool: Tool) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(Format.label(tool, s.tools), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            ToolValues(s, tool)
        }
        IconButton({ ui.sheet = LiveSheet.TOOLS }) { Icon(Icons.Rounded.Edit, stringResource(R.string.edit)) }
        IconButton({ graph.removeTools(setOf(tool.id), context) }) { Icon(Icons.Rounded.Delete, stringResource(R.string.delete)) }
        IconButton({ ui.selected = null }) { Icon(Icons.Rounded.Close, stringResource(R.string.live_deselect)) }
    }
}

@Composable
internal fun ToolValues(s: Settings, tool: Tool) {
    val live by LocalGraph.current.engine.slow.collectAsStateWithLifecycle()
    val r = live?.tools?.firstOrNull { it.tool.id == tool.id }
    val style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    if (r == null) Text("—", style = style, color = color)
    else if (tool.type == ToolType.SPOT) Text(Format.temp(r.avg, s.unit, r.maxPrefix.ifEmpty { r.minPrefix }), style = style, color = color)
    else Text(
        stringResource(R.string.live_tool_values, Format.value(r.min, s.unit, r.minPrefix), Format.value(r.avg, s.unit), Format.temp(r.max, s.unit, r.maxPrefix)),
        style = style, color = color,
    )
}
