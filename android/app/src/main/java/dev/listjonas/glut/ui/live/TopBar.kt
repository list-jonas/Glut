@file:OptIn(ExperimentalLayoutApi::class)

package dev.listjonas.glut.ui.live

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Camera
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.ShutterSpeed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.R
import dev.listjonas.glut.core.GainController
import dev.listjonas.glut.core.RangeMode
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.data.TempUnit
import dev.listjonas.glut.engine.Connection
import dev.listjonas.glut.engine.Phase
import dev.listjonas.glut.source.SourceKind
import dev.listjonas.glut.ui.Format
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.PillShape
import dev.listjonas.glut.ui.Route
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun TopBar(s: Settings, source: Connection) {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val commands by remember { graph.shutter.state.map { it.available }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp), verticalAlignment = Alignment.Top) {
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            SourceChip(s, source)
            if (source.phase == Phase.STREAMING && commands) {
                RangeChip(s)
                ShutterButton()
            }
        }
        IconButton({ nav.open(Route.Settings) }) { Icon(Icons.Rounded.Settings, stringResource(R.string.live_settings)) }
    }
}

@Composable
private fun SourceChip(s: Settings, c: Connection) {
    val nav = LocalNav.current
    val graph = LocalGraph.current
    var menu by remember { mutableStateOf(false) }
    val text = when (c.phase) {
        Phase.STREAMING -> if (c.kind == SourceKind.DEMO) stringResource(R.string.live_demo) else c.name
        Phase.CONNECTING -> stringResource(R.string.live_status_connecting)
        Phase.STANDBY -> stringResource(R.string.live_status_standby)
        Phase.LOST -> stringResource(R.string.live_status_lost)
        Phase.NEEDS_CAMERA, Phase.NEEDS_USB -> stringResource(R.string.live_status_permission)
        Phase.NONE -> stringResource(R.string.live_status_none)
    }
    val dot = when (c.phase) {
        Phase.STREAMING -> Good
        Phase.NONE -> MaterialTheme.colorScheme.outline
        Phase.LOST -> AlarmRed
        else -> Warn
    }
    // There is something to choose only with a camera that can rest.
    val rests = c.phase == Phase.STANDBY
    val choice = rests || c.phase == Phase.STREAMING && c.kind != SourceKind.FILE
    Box {
    Surface({ if (choice) menu = true else nav.open(Route.Diagnostics) }, shape = PillShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.heightIn(min = 36.dp).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(dot, CircleShape))
            Text(text, Modifier.padding(start = 8.dp).widthIn(max = 220.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (s.showFps && c.phase == Phase.STREAMING) Fps()
        }
    }
    DropdownMenu(menu, { menu = false }) {
        DropdownMenuItem(
            { Text(stringResource(if (rests) R.string.live_standby_end else R.string.live_standby_start)) }, { menu = false; if (rests) graph.standby.wake() else graph.standby.rest() },
            leadingIcon = { Icon(if (rests) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, null) },
        )
        DropdownMenuItem({ Text(stringResource(R.string.live_diagnostics)) }, { menu = false; nav.open(Route.Diagnostics) }, leadingIcon = { Icon(Icons.Rounded.Info, null) })
    }
    }
}

@Composable
private fun Fps() {
    val slow by LocalGraph.current.engine.slow.collectAsStateWithLifecycle()
    val v = slow?.fps ?: return
    Text(
        stringResource(R.string.live_fps, Format.number(v, 0)), Modifier.padding(start = 8.dp).clearAndSetSemantics { },
        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun span(lo: Float, hi: Float, u: TempUnit) = Format.value(lo, u, digits = 0) + "…" + Format.temp(hi, u, digits = 0)

@Composable
private fun RangeChip(s: Settings) {
    val graph = LocalGraph.current
    var open by remember { mutableStateOf(false) }
    fun name(m: RangeMode) = when (m) { RangeMode.HIGH -> R.string.live_range_high; RangeMode.WIDE -> R.string.live_range_wide; RangeMode.AUTO -> R.string.live_range_auto }
    val label = stringResource(R.string.live_range)
    Box {
        Surface({ open = true }, Modifier.semantics { contentDescription = label }, shape = PillShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Row(Modifier.heightIn(min = 36.dp).padding(start = 12.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(name(s.rangeMode)), style = MaterialTheme.typography.labelLarge)
                Icon(Icons.Rounded.ArrowDropDown, null, Modifier.size(20.dp))
            }
        }
        DropdownMenu(open, { open = false }) {
            RangeMode.entries.forEach { m ->
                DropdownMenuItem(
                    text = {
                        Column(Modifier.padding(vertical = 6.dp)) {
                            Text(stringResource(name(m)))
                            Text(
                                when (m) {
                                    RangeMode.HIGH -> stringResource(R.string.live_range_high_text, span(GainController.HIGH_MIN, GainController.HIGH_MAX, s.unit))
                                    RangeMode.WIDE -> stringResource(R.string.live_range_wide_text, span(GainController.LOW_MIN, GainController.LOW_MAX, s.unit))
                                    RangeMode.AUTO -> stringResource(R.string.live_range_auto_text)
                                },
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    onClick = { open = false; graph.settings.update { it.copy(rangeMode = m) } },
                    modifier = Modifier.semantics { selected = m == s.rangeMode },
                    trailingIcon = { if (m == s.rangeMode) Icon(Icons.Rounded.Check, null) },
                )
            }
        }
    }
}

/** Tap: calibrate now. Long press: automatic shutter. */
@Composable
private fun ShutterButton() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val haptic = rememberHaptic()
    val st by graph.shutter.state.collectAsStateWithLifecycle()
    val calibrating by graph.engine.calibrating.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    val next = st.nextS
    val state = when {
        st.closed -> stringResource(R.string.live_shutter_closed)
        !st.auto -> stringResource(R.string.live_shutter_auto_off)
        st.suspended -> stringResource(R.string.live_shutter_paused)
        next != null -> stringResource(R.string.live_shutter_next, clock(next))
        else -> ""
    }
    val label = stringResource(R.string.live_shutter_now)
    Box {
        Row(
            Modifier.heightIn(min = 48.dp).clip(PillShape)
                .combinedClickable(
                    onClickLabel = label, role = Role.Button, onLongClickLabel = stringResource(R.string.live_shutter_options),
                    onLongClick = { menu = true },
                ) { haptic(HapticFeedbackType.ContextClick); graph.shutter.nuc() }
                .semantics { contentDescription = label; stateDescription = state }
                .padding(vertical = 6.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, PillShape)
                .heightIn(min = 36.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (calibrating) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else Icon(Icons.Rounded.Camera, null, Modifier.size(20.dp), tint = if (st.auto && !st.closed) MaterialTheme.colorScheme.onSurface else Warn)
            Text(
                when {
                    !st.auto -> stringResource(R.string.off)
                    next != null -> clock(next)
                    else -> "–"
                },
                Modifier.padding(start = 6.dp).clearAndSetSemantics { },
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"), color = if (st.auto) MaterialTheme.colorScheme.onSurface else Warn,
            )
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text(label) }, { menu = false; graph.shutter.nuc() }, leadingIcon = { Icon(Icons.Rounded.Camera, null) })
            DropdownMenuItem(
                { Text(stringResource(if (st.auto) R.string.live_shutter_turn_off else R.string.live_shutter_turn_on)) },
                { menu = false; graph.settings.update { it.copy(autoShutter = it.autoShutter.copy(on = !it.autoShutter.on)) } },
                leadingIcon = { Icon(Icons.Rounded.ShutterSpeed, null) },
            )
            DropdownMenuItem({ Text(stringResource(R.string.live_calibration)) }, { menu = false; nav.open(Route.Calibration) }, leadingIcon = { Icon(Icons.Rounded.Tune, null) })
        }
    }
}
