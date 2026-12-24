package dev.listjonas.glut.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Camera
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.R
import dev.listjonas.glut.core.COUNTS_PER_K
import dev.listjonas.glut.core.DriftModel
import dev.listjonas.glut.core.DriftState
import dev.listjonas.glut.core.DriftVerdict
import dev.listjonas.glut.core.FlatField
import dev.listjonas.glut.core.KELVIN
import dev.listjonas.glut.core.NonUniformity
import dev.listjonas.glut.core.VTEMP_PER_C
import dev.listjonas.glut.data.FlatSettings
import dev.listjonas.glut.data.TempUnit
import dev.listjonas.glut.engine.Shutter
import dev.listjonas.glut.ui.ConfirmDialog
import dev.listjonas.glut.ui.Format
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.NavRow
import dev.listjonas.glut.ui.Notice
import dev.listjonas.glut.ui.Route
import dev.listjonas.glut.ui.RowDivider
import dev.listjonas.glut.ui.ScreenColumn
import dev.listjonas.glut.ui.ScreenFrame
import dev.listjonas.glut.ui.Section
import dev.listjonas.glut.ui.SwitchRow
import dev.listjonas.glut.ui.TextDialog
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.text.DateFormat
import java.util.Date
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Calibrates and waits for the camera's answer; false when it did not confirm. */
internal suspend fun Shutter.calibrate(): Boolean = suspendCancellableCoroutine { c -> nucThen { if (c.isActive) c.resume(it) } }

internal fun countsToC(v: Float) = v / COUNTS_PER_K - KELVIN.toFloat()

@Composable
internal fun gainName(high: Boolean) = stringResource(if (high) R.string.settings_range_high else R.string.settings_range_wide)

@Composable
fun CalibrationScreen() {
    val nav = LocalNav.current
    val cam = rememberCam()
    ScreenFrame(stringResource(R.string.calib_title), nav::back) { p ->
        ScreenColumn(p, spacing = 24.dp) {
            if (!cam.live) NoSource(cam.kind)
            ShutterSection(cam)
            DriftSection(cam)
            FlatSection(cam)
            OtherSections()
        }
    }
}

// ---- shutter ----------------------------------------------------------------------------------------------

@Composable
private fun ShutterSection(cam: Cam) {
    val graph = LocalGraph.current
    val s by graph.settings.state.collectAsStateWithLifecycle()
    val c = s.autoShutter
    Section(stringResource(R.string.calib_shutter), stringResource(R.string.calib_shutter_footer)) {
        ShutterStatus(cam)
        RowDivider()
        SwitchRow(stringResource(R.string.calib_auto), c.on, { v -> graph.settings.update { it.copy(autoShutter = it.autoShutter.copy(on = v)) } }, stringResource(R.string.calib_auto_text))
        if (c.on) {
            RowDivider()
            NumberSlider(
                stringResource(R.string.calib_max), c.maxS.toFloat(), 5f..655f, 5f, 0, "s",
                { v -> graph.settings.update { it.copy(autoShutter = it.autoShutter.copy(maxS = max(v.roundToInt(), it.autoShutter.minS))) } },
                stringResource(R.string.calib_max_text), live = false, text = { duration(it.roundToInt()) },
            )
            RowDivider()
            NumberSlider(
                stringResource(R.string.calib_min), c.minS.toFloat(), 5f..655f, 5f, 0, "s",
                { v -> val n = v.roundToInt(); graph.settings.update { it.copy(autoShutter = it.autoShutter.copy(minS = n, maxS = max(n, it.autoShutter.maxS))) } },
                stringResource(R.string.calib_min_text), live = false, text = { duration(it.roundToInt()) },
            )
            RowDivider()
            val f = s.unit.deltaFactor
            NumberSlider(
                stringResource(R.string.calib_drift), c.driftC * f, 0.2f * f..5f * f, 0.1f * f, 1, s.unit.deltaSymbol,
                { v -> graph.settings.update { it.copy(autoShutter = it.autoShutter.copy(driftC = (v / f).coerceIn(0.2f, 5f))) } }, stringResource(R.string.calib_drift_text), live = false,
            )
            RowDivider()
            SwitchRow(stringResource(R.string.settings_pause_shutter), s.shutterPauseInVideo, { v -> graph.settings.update { it.copy(shutterPauseInVideo = v) } }, stringResource(R.string.settings_pause_shutter_text))
        }
    }
    if (!c.on) Notice(stringResource(R.string.calib_auto_off_text), warning = true, title = stringResource(R.string.calib_auto_off_title))
}

@Composable
private fun ShutterStatus(cam: Cam) {
    val graph = LocalGraph.current
    val st by graph.shutter.state.collectAsStateWithLifecycle()
    val s by graph.settings.state.collectAsStateWithLifecycle()
    val calibrating by graph.engine.calibrating.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!st.available) {
            Text(stringResource(if (cam.streaming) R.string.calib_shutter_none else R.string.calib_shutter_waiting), color = c.onSurfaceVariant)
            return@Column
        }
        if (st.closed) {
            Text(stringResource(R.string.calib_shutter_closed), color = c.error)
            Button({ graph.engine.burnHandled(); graph.shutter.setClosed(false) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.calib_shutter_open)) }
            return@Column
        }
        val since = st.sinceS ?: 0
        Fact(stringResource(R.string.calib_last), stringResource(R.string.calib_ago, duration(since)))
        val next = st.nextS
        Fact(stringResource(R.string.calib_next), when { !st.auto -> stringResource(R.string.calib_next_manual); st.suspended -> stringResource(R.string.calib_next_paused); next == null -> "—"; next == 0 -> stringResource(R.string.calib_next_now); else -> stringResource(R.string.calib_next_in, duration(next)) })
        if (st.auto && next != null) LinearProgressIndicator({ (since / (st.intervalS ?: s.autoShutter.maxS).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
        val drift = st.driftC ?: 0f
        Fact(
            stringResource(R.string.calib_drift_now),
            if (cam.vtemp == null) stringResource(R.string.calib_unknown)
            else if (st.auto) stringResource(R.string.calib_drift_of, Format.delta(drift, s.unit), Format.delta(s.autoShutter.driftC, s.unit)) else Format.delta(drift, s.unit),
        )
        if (st.auto) Text(
            stringResource(when { st.suspended -> R.string.calib_by_paused; st.byCamera == true -> R.string.calib_by_camera; st.byCamera == false -> R.string.calib_by_app; else -> R.string.calib_by_unknown }),
            style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant,
        )
        val busy = running || calibrating
        Button(
            {
                running = true; refused = false
                scope.launch {
                    val ok = graph.shutter.calibrate()
                    // The button stays busy until the picture is back.
                    withTimeoutOrNull(3000) { graph.engine.calibrating.first { !it } }
                    running = false; refused = !ok
                }
            },
            Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !busy,
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = LocalContentColor.current, strokeWidth = 2.dp) else Icon(Icons.Rounded.Camera, null, Modifier.size(20.dp))
            Text(stringResource(if (busy) R.string.calib_calibrating else R.string.calib_now), Modifier.padding(start = 10.dp))
        }
        if (refused) Text(stringResource(R.string.calib_refused), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = c.error, style = MaterialTheme.typography.bodyMedium)
    }
}

/** What earlier calibrations have taught about the drift in between. */
@Composable
private fun DriftSection(cam: Cam) {
    val graph = LocalGraph.current
    val s by graph.settings.state.collectAsStateWithLifecycle()
    val models by graph.drifts.models.collectAsStateWithLifecycle()
    val last by graph.engine.drift.last.collectAsStateWithLifecycle()
    val known = cam.live && cam.serial.isNotEmpty()
    val model = remember(models, cam.serial, cam.highGain) { graph.drifts.get(cam.serial, cam.highGain) }
    var ask by remember { mutableStateOf(false) }
    Section(stringResource(R.string.calib_comp), stringResource(R.string.calib_comp_footer)) {
        SwitchRow(stringResource(R.string.calib_comp), s.driftCompensation, { v -> graph.settings.update { it.copy(driftCompensation = v) } }, stringResource(R.string.calib_comp_text))
        if (s.driftCompensation && known) {
            RowDivider()
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Fact(
                    stringResource(R.string.calib_comp_state),
                    when (model?.state ?: DriftState.LEARNING) {
                        DriftState.LEARNING -> stringResource(R.string.calib_comp_learning, model?.memory?.notes?.size ?: 0, DriftModel.NEEDED)
                        DriftState.UNSURE -> stringResource(R.string.calib_comp_unsure)
                        DriftState.ACTIVE -> stringResource(R.string.calib_comp_active)
                        DriftState.OFF -> stringResource(R.string.calib_comp_off)
                    },
                )
                val before = model?.memory?.before
                val after = model?.memory?.after
                if (before != null) Fact(
                    stringResource(R.string.calib_comp_last),
                    if (after != null) stringResource(R.string.calib_from_to, Format.delta(before, s.unit, 2), Format.delta(after, s.unit, 2)) else Format.delta(before, s.unit, 2),
                )
                val hint = when (last) {
                    DriftVerdict.MOTION, DriftVerdict.SHIFT, DriftVerdict.STRUCTURE, DriftVerdict.IMPLAUSIBLE -> R.string.calib_comp_moved
                    else -> if (model?.state == DriftState.OFF) R.string.calib_comp_off_text else null
                }
                if (hint != null) Text(stringResource(hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        RowDivider()
        NavRow(stringResource(R.string.calib_comp_reset), { ask = true }, enabled = if (known) model != null else models.isNotEmpty(), chevron = false)
    }
    if (ask) ConfirmDialog(stringResource(R.string.calib_comp_reset), stringResource(if (known) R.string.calib_comp_reset_text else R.string.calib_comp_reset_all), stringResource(R.string.reset), { ask = false }, destructive = true) {
        graph.drifts.reset(cam.serial.takeIf { known })
    }
}

@Composable
internal fun Fact(label: String, value: String) = Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value, style = MaterialTheme.typography.bodyMedium.tabular)
}

/** A profile only lives in memory because it could not be written. */
@Composable
internal fun UnsavedProfile() {
    val graph = LocalGraph.current
    val id by graph.flats.unsaved.collectAsStateWithLifecycle()
    val f = graph.flats.get(id) ?: return
    Notice(stringResource(R.string.calib_unsaved_text, f.name), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, warning = true, title = stringResource(R.string.calib_unsaved_title)) {
        TextButton({ graph.flats.save(f) }) { Text(stringResource(R.string.calib_retry)) }
    }
}

// ---- surface compensation -----------------------------------------------------------------------------------

@Composable
private fun FlatSection(cam: Cam) {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val s by graph.settings.state.collectAsStateWithLifecycle()
    val profiles by graph.flats.profiles.collectAsStateWithLifecycle()
    val f = s.flat
    val active = profiles.firstOrNull { it.id == f.activeId(cam.serial, cam.highGain) }
    fun change(g: (FlatSettings) -> FlatSettings) = graph.settings.update { it.copy(flat = g(it.flat)) }

    UnsavedProfile()
    Section(stringResource(R.string.calib_flat), stringResource(R.string.calib_flat_footer)) {
        if (cam.live) Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            LivePreview(maxHeight = 260.dp)
            HoldButton(stringResource(R.string.calib_hold), stringResource(R.string.calib_held), enabled = f.on && active != null && f.strength > 0f) { graph.engine.bypassFlat = it }
            Text(
                when {
                    cam.serial.isEmpty() -> stringResource(R.string.calib_serial_missing)
                    active != null -> stringResource(if (f.on) R.string.calib_active_profile else R.string.calib_active_off, active.name)
                    else -> stringResource(R.string.calib_active_none, gainName(cam.highGain))
                },
                Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        SwitchRow(stringResource(R.string.calib_flat_on), f.on, { v -> change { it.copy(on = v) } }, stringResource(R.string.calib_flat_on_text))
        RowDivider()
        NumberSlider(stringResource(R.string.calib_strength), f.strength * 100, 0f..100f, 1f, 0, "%", { v -> change { it.copy(strength = v / 100) } }, enabled = f.on)
    }

    Section(stringResource(R.string.calib_profiles), if (profiles.isEmpty()) null else stringResource(R.string.calib_profiles_footer)) {
        if (profiles.isEmpty()) Text(stringResource(R.string.calib_profiles_none), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        profiles.forEach { p -> FlatRow(p, f.activeId(p.serial, p.highGain) == p.id, cam, s.unit, ::change); RowDivider() }
        Button({ nav.open(Route.FlatWizard) }, Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 48.dp)) {
            Icon(Icons.Rounded.Add, null, Modifier.size(20.dp))
            Text(stringResource(R.string.calib_new_profile), Modifier.padding(start = 10.dp))
        }
    }

    Section(stringResource(R.string.calib_pixels), stringResource(R.string.calib_pixels_footer)) {
        SwitchRow(stringResource(R.string.calib_stripes), f.stripes, { v -> change { it.copy(stripes = v) } }, stringResource(R.string.calib_stripes_text))
        RowDivider()
        SwitchRow(stringResource(R.string.calib_dead), f.deadPixels, { v -> change { it.copy(deadPixels = v) } }, stringResource(R.string.calib_dead_text))
    }
}

@Composable
private fun FlatRow(p: FlatField, active: Boolean, cam: Cam, unit: TempUnit, change: ((FlatSettings) -> FlatSettings) -> Unit) {
    val graph = LocalGraph.current
    var menu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    val mine = p.serial.isNotEmpty() && p.serial == cam.serial
    val c = MaterialTheme.colorScheme
    val quiet = MaterialTheme.typography.bodyMedium
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 10.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(p.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Box {
                IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.settings_more_for, p.name)) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(stringResource(R.string.settings_rename)) }, { menu = false; rename = true }, leadingIcon = { Icon(Icons.Rounded.Edit, null) })
                    DropdownMenuItem({ Text(stringResource(R.string.delete)) }, { menu = false; delete = true }, leadingIcon = { Icon(Icons.Rounded.Delete, null) })
                }
            }
        }
        Column(Modifier.padding(end = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (active) Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.CheckCircle, null, Modifier.padding(end = 6.dp).size(18.dp), tint = c.primary)
                Text(stringResource(if (mine && p.highGain == cam.highGain) R.string.calib_in_use else R.string.calib_in_use_later), style = MaterialTheme.typography.labelLarge, color = c.primary)
            }
            Fact(stringResource(R.string.calib_created), DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(p.createdMs)))
            Fact(stringResource(R.string.calib_camera), p.serial.ifEmpty { stringResource(R.string.calib_unknown) })
            Fact(stringResource(R.string.calib_range), gainName(p.highGain))
            Fact(
                stringResource(if (p.gain == null) R.string.calib_one_point else R.string.calib_two_points),
                Format.temp(countsToC(p.refCounts), unit) + if (p.gain == null) "" else " · " + Format.temp(countsToC(p.secondCounts), unit),
            )
            val now = cam.vtemp
            if (p.sensorVtemp > 0) Fact(
                stringResource(R.string.calib_sensor),
                if (mine && now != null) {
                    val d = (now - p.sensorVtemp) / VTEMP_PER_C
                    if (abs(d) < 0.5f) stringResource(R.string.calib_sensor_same)
                    else stringResource(if (d > 0) R.string.calib_sensor_warmer else R.string.calib_sensor_cooler, Format.delta(abs(d), unit))
                } else stringResource(R.string.calib_sensor_raw, p.sensorVtemp),
            )
            Improvement(p.before, p.after, unit)
            if (!mine && !active) Text(stringResource(if (cam.serial.isEmpty()) R.string.calib_connect_to_use else R.string.calib_other_camera), style = quiet, color = c.onSurfaceVariant)
            if (active) OutlinedButton({ change { it.withActive(p.serial, p.highGain, null) } }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.calib_deactivate)) }
            else FilledTonalButton({ change { it.copy(on = true).withActive(p.serial, p.highGain, p.id) } }, Modifier.heightIn(min = 48.dp), enabled = mine) { Text(stringResource(R.string.calib_activate)) }
        }
    }
    if (rename) TextDialog(stringResource(R.string.settings_rename), p.name, { rename = false }) { n -> graph.flats.save(p.renamed(n)); rename = false }
    if (delete) ConfirmDialog(stringResource(R.string.calib_delete), stringResource(R.string.calib_delete_text, p.name), stringResource(R.string.delete), { delete = false }, destructive = true) {
        change { it.without(p.id) }
        graph.flats.delete(p.id)
    }
}

/** Non-uniformity of an evenly warm surface without and with the profile. */
@Composable
internal fun Improvement(before: NonUniformity, after: NonUniformity, unit: TempUnit) {
    Fact(stringResource(R.string.calib_std), stringResource(R.string.calib_from_to, Format.delta(before.std, unit, 2), Format.delta(after.std, unit, 2)))
    Fact(stringResource(R.string.calib_span), stringResource(R.string.calib_from_to, Format.delta(before.span, unit, 1), Format.delta(after.span, unit, 1)))
}

// ---- the rest -----------------------------------------------------------------------------------------------

@Composable
private fun OtherSections() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val s by graph.settings.state.collectAsStateWithLifecycle()
    val k = s.correction
    Section(stringResource(R.string.calib_more)) {
        NavRow(
            stringResource(R.string.calib_temperature), { nav.open(Route.TemperatureCorrection) },
            if (k.active) stringResource(R.string.calib_temperature_active, Format.number(k.gain, 3), signedDelta(k.offset, s.unit)) else stringResource(R.string.calib_temperature_none), Icons.Rounded.Thermostat,
        )
        RowDivider(56.dp)
        NavRow(stringResource(R.string.calib_alignment), { nav.open(Route.Alignment) }, stringResource(if (s.alignment.isEmpty()) R.string.calib_alignment_none else R.string.calib_alignment_done), Icons.Rounded.Layers)
    }
    var ask by remember { mutableStateOf(false) }
    Section(footer = stringResource(R.string.calib_reset_footer)) { NavRow(stringResource(R.string.calib_reset), { ask = true }, chevron = false) }
    if (ask) ConfirmDialog(stringResource(R.string.calib_reset), stringResource(R.string.calib_reset_text), stringResource(R.string.reset), { ask = false }, destructive = true) {
        graph.settings.update { it.resetCalibration() }
        graph.flats.clear()
        graph.drifts.reset()
    }
}

internal fun signedDelta(d: Float, unit: TempUnit) = (if (d > 0) "+" else "") + Format.delta(d, unit)
