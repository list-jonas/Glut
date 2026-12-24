package dev.listjonas.glut.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.R
import dev.listjonas.glut.core.FlatFields
import dev.listjonas.glut.engine.Phase
import dev.listjonas.glut.source.SourceKind
import dev.listjonas.glut.ui.BaseRow
import dev.listjonas.glut.ui.ConfirmDialog
import dev.listjonas.glut.ui.Format
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.Notice
import dev.listjonas.glut.ui.Route
import dev.listjonas.glut.ui.RowDivider
import dev.listjonas.glut.ui.ScreenColumn
import dev.listjonas.glut.ui.ScreenFrame
import dev.listjonas.glut.ui.Section
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs

@Composable
fun FlatWizardScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val wizard = remember { nav.keep(Route.FlatWizard) { FlatWizard(graph) } }
    val source by graph.sources.state.collectAsStateWithLifecycle()
    val cam = rememberCam()
    var leaving by remember { mutableStateOf(false) }

    val view = LocalView.current
    DisposableEffect(wizard) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    LaunchedEffect(source) {
        if (source.phase != Phase.STREAMING) wizard.lost()
        val demo = source.kind == SourceKind.DEMO
        if (demo != (wizard.subject == Subject.VIRTUAL) && !wizard.busy) wizard.subject = if (demo) Subject.VIRTUAL else Subject.SURFACE
    }
    fun leave() { if (wizard.busy) leaving = true else nav.back() }
    BackHandler(wizard.busy) { leaving = true }

    ScreenFrame(stringResource(R.string.calib_wizard), ::leave) { p ->
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // Next to each other in landscape; the wizard itself lives above and survives the rotation.
            if (maxWidth > maxHeight && maxWidth >= 600.dp) {
                val d = LocalLayoutDirection.current
                Row(Modifier.fillMaxSize().padding(start = p.calculateStartPadding(d), end = p.calculateEndPadding(d))) {
                    val v = PaddingValues(top = p.calculateTopPadding(), bottom = p.calculateBottomPadding())
                    Box(Modifier.weight(1f).padding(v).padding(16.dp).fillMaxSize(), contentAlignment = Alignment.Center) { Picture(wizard, true) }
                    Box(Modifier.weight(1f)) { ScreenColumn(v) { Body(wizard, cam) } }
                }
            } else ScreenColumn(p, spacing = 16.dp) { Picture(wizard, false); Body(wizard, cam) }
        }
    }
    if (leaving) {
        val keeps = wizard.saved != null
        ConfirmDialog(
            stringResource(R.string.calib_leave), stringResource(if (keeps) R.string.calib_leave_keeps else R.string.calib_leave_text), stringResource(R.string.calib_leave_yes), { leaving = false },
        ) { nav.back() }
    }
}

@Composable
private fun Picture(w: FlatWizard, large: Boolean) = LivePreview(maxHeight = if (large) 800.dp else 260.dp) {
    val s = w.step
    if (w.subject == Subject.VIRTUAL && s != Step.Intro && s != Step.Lost) Chip(stringResource(R.string.calib_virtual_label), Modifier.align(Alignment.BottomCenter))
    if (s is Step.Run && s.stage == Stage.CAPTURE) {
        val still = !s.moving && s.motion < MOTION_HINT
        Chip(stringResource(if (still) R.string.calib_hold_still else R.string.calib_moving), Modifier.align(Alignment.TopCenter), strong = !still)
    }
}

/** From here on (°C between two frames) the wizard asks for a steadier hand. */
private const val MOTION_HINT = 0.3f

@Composable
private fun Body(w: FlatWizard, cam: Cam) {
    val s = w.step
    val number = when (s) { Step.Intro, Step.Lost -> 1; is Step.Run -> 1 + s.pass; is Step.Turn -> 3; is Step.Rejected -> 1 + s.pass; is Step.Result -> 4; Step.Second -> 1 }
    val second = s == Step.Second || (s as? Step.Run)?.point == 2 || (s as? Step.Turn)?.point == 2 || (s as? Step.Rejected)?.point == 2
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(if (second) R.string.calib_step_second else R.string.calib_step, number, 4),
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
        )
        val within = (s as? Step.Run)?.progress ?: if (s is Step.Result) 1f else 0f
        LinearProgressIndicator({ ((number - 1 + within) / 4f).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
    }
    when (s) {
        Step.Intro -> Intro(w, cam)
        is Step.Run -> Running(s)
        is Step.Turn -> {
            Title(stringResource(R.string.calib_turn_title), stringResource(R.string.calib_turn_text))
            Primary(stringResource(R.string.calib_turn_done), w::turned)
        }
        is Step.Rejected -> Rejection(s, w)
        is Step.Result -> Result(s, w)
        Step.Second -> Second(w)
        Step.Lost -> {
            Title(stringResource(R.string.calib_lost_title), stringResource(R.string.calib_lost_text))
            if (!cam.live) NoSource(cam.kind)
            Primary(stringResource(R.string.calib_restart), w::restart)
        }
    }
}

@Composable
private fun Title(title: String, text: String) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(title, Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.headlineSmall)
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Primary(text: String, onClick: () -> Unit, enabled: Boolean = true) =
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = enabled) { Text(text) }

@Composable
private fun Secondary(text: String, onClick: () -> Unit) =
    FilledTonalButton(onClick, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(text) }

@Composable
private fun Bullet(text: String) = Row {
    Text("•", Modifier.width(20.dp), color = MaterialTheme.colorScheme.primary)
    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
}

@Composable
private fun Intro(w: FlatWizard, cam: Cam) {
    val graph = LocalGraph.current
    val shutter by graph.shutter.state.collectAsStateWithLifecycle()
    Title(stringResource(R.string.calib_intro_title), stringResource(R.string.calib_intro_text))
    Section(stringResource(R.string.calib_subject)) {
        if (cam.kind == SourceKind.DEMO) { SubjectRow(w, Subject.VIRTUAL, R.string.calib_subject_virtual, R.string.calib_subject_virtual_text); RowDivider() }
        SubjectRow(w, Subject.SURFACE, R.string.calib_subject_surface, R.string.calib_subject_surface_text)
        RowDivider()
        SubjectRow(w, Subject.CAP, R.string.calib_subject_cap, R.string.calib_subject_cap_text)
    }
    if (w.subject != Subject.VIRTUAL) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Bullet(stringResource(R.string.calib_tip_warm))
            Bullet(stringResource(R.string.calib_tip_matte))
            Bullet(stringResource(R.string.calib_tip_shadow))
        }
        WarmUp()
    }
    when {
        !cam.live -> NoSource(cam.kind)
        shutter.closed -> Notice(stringResource(R.string.calib_shutter_closed), warning = true) { TextButton({ graph.engine.burnHandled(); graph.shutter.setClosed(false) }) { Text(stringResource(R.string.calib_shutter_open)) } }
        cam.serial.isEmpty() -> Notice(stringResource(R.string.calib_serial_missing), warning = true)
    }
    val name = stringResource(if (w.subject == Subject.CAP) R.string.calib_default_name_cap else R.string.calib_default_name, DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date()))
    Primary(stringResource(R.string.calib_start), { w.start(name) }, cam.live && cam.serial.isNotEmpty() && !shutter.closed)
}

@Composable
private fun SubjectRow(w: FlatWizard, v: Subject, title: Int, text: Int) =
    BaseRow(stringResource(title), Modifier.selectable(w.subject == v, role = Role.RadioButton) { w.subject = v }, stringResource(text)) { RadioButton(w.subject == v, null) }

/** Time since the current source delivered its first picture. */
@Composable
private fun WarmUp() {
    val graph = LocalGraph.current
    val live by graph.engine.slow.collectAsStateWithLifecycle()
    val since = graph.sources.streamingSince
    val s = remember(live, since) { if (since == 0L) 0 else ((android.os.SystemClock.elapsedRealtime() - since) / 1000).toInt() }
    if (s >= WARM_S) Text(stringResource(R.string.calib_warm_done), color = MaterialTheme.colorScheme.onSurfaceVariant)
    else Notice(stringResource(R.string.calib_warm_text, duration(s)), title = stringResource(R.string.calib_warm_title))
}

private const val WARM_S = 300

@Composable
private fun Running(s: Step.Run) {
    val title = when (s.stage) { Stage.SHUTTER -> R.string.calib_run_shutter; Stage.SETTLE -> R.string.calib_run_settle; Stage.CAPTURE -> R.string.calib_run_capture; Stage.COMPUTE -> R.string.calib_run_compute }
    Title(stringResource(title), stringResource(R.string.calib_run_text))
}

@Composable
private fun Rejection(s: Step.Rejected, w: FlatWizard) {
    val (title, text) = when (s.why) {
        Reject.MOTION -> R.string.calib_reject_motion to R.string.calib_reject_motion_text
        Reject.STRUCTURE -> R.string.calib_reject_structure to R.string.calib_reject_structure_text
        Reject.UNEVEN -> R.string.calib_reject_uneven to R.string.calib_reject_uneven_text
        Reject.SPAN -> R.string.calib_reject_span to R.string.calib_reject_span_text
        Reject.GAIN -> R.string.calib_reject_gain to R.string.calib_reject_gain_text
        Reject.NO_PICTURE -> R.string.calib_reject_picture to R.string.calib_reject_picture_text
        Reject.TOO_CLOSE -> R.string.calib_reject_close to R.string.calib_reject_close_text
    }
    Title(stringResource(title), stringResource(text))
    if (s.why == Reject.TOO_CLOSE) Primary(stringResource(R.string.calib_other_surface), w::second)
    else Primary(stringResource(if (s.pass == 1) R.string.calib_retry else R.string.calib_retry_pass), w::retry)
    if (s.point == 2) Secondary(stringResource(R.string.calib_keep_one), w::backToResult) else Secondary(stringResource(R.string.calib_restart), w::restart)
}

@Composable
private fun Result(s: Step.Result, w: FlatWizard) {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val set by graph.settings.state.collectAsStateWithLifecycle()
    val f = s.field
    var name by remember(f.id) { mutableStateOf(f.name) }
    var discard by remember { mutableStateOf(false) }
    Title(stringResource(R.string.calib_result_title), stringResource(R.string.calib_result_text))
    UnsavedProfile()
    if (w.interrupted) Notice(stringResource(R.string.calib_interrupted), warning = true)
    if (w.unconfirmed) Notice(stringResource(R.string.calib_unconfirmed), warning = true)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { HoldButton(stringResource(R.string.calib_hold), stringResource(R.string.calib_held)) { graph.engine.bypassFlat = it } }
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Improvement(f.before, f.after, set.unit)
            Text(stringResource(R.string.calib_result_numbers), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    OutlinedTextField(name, { name = it.take(60) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.name)) }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done))
    Primary(stringResource(R.string.calib_save), { w.rename(name.trim()); nav.back() })
    if (f.gain == null) {
        Secondary(stringResource(R.string.calib_add_second), { w.rename(name.trim()); w.second() })
        Text(stringResource(R.string.calib_add_second_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    TextButton({ discard = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.calib_discard), color = MaterialTheme.colorScheme.error) }
    if (discard) ConfirmDialog(stringResource(R.string.calib_discard), stringResource(R.string.calib_discard_text), stringResource(R.string.calib_discard), { discard = false }, destructive = true) { w.discard() }
}

@Composable
private fun Second(w: FlatWizard) {
    val graph = LocalGraph.current
    val unit = graph.settings.state.collectAsStateWithLifecycle().value.unit
    val now by w.probe.collectAsStateWithLifecycle()
    val first = w.saved?.let { countsToC(it.refCounts) } ?: Float.NaN
    val d = abs(now - first)
    Title(stringResource(R.string.calib_second_title), stringResource(R.string.calib_second_text, Format.delta(FlatFields.MIN_SECOND_POINT, unit, 0)))
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Fact(stringResource(R.string.calib_second_first), Format.temp(first, unit))
            Fact(stringResource(R.string.calib_second_now), Format.temp(now, unit))
            Fact(stringResource(R.string.calib_second_apart), if (d.isNaN()) "—" else Format.delta(d, unit))
        }
    }
    val enough = d >= FlatFields.MIN_SECOND_POINT
    if (!enough && !d.isNaN()) Text(stringResource(R.string.calib_second_more), color = MaterialTheme.colorScheme.onSurfaceVariant)
    Primary(stringResource(R.string.calib_second_start), w::startSecond, enough)
    Secondary(stringResource(R.string.calib_keep_one), w::backToResult)
}
