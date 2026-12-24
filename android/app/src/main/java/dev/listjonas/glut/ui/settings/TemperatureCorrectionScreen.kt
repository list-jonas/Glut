package dev.listjonas.glut.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.Graph
import dev.listjonas.glut.R
import dev.listjonas.glut.data.TempCorrection
import dev.listjonas.glut.data.TempUnit
import dev.listjonas.glut.ui.ConfirmDialog
import dev.listjonas.glut.ui.Format
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.NavRow
import dev.listjonas.glut.ui.Notice
import dev.listjonas.glut.ui.NumberDialog
import dev.listjonas.glut.ui.Route
import dev.listjonas.glut.ui.RowDivider
import dev.listjonas.glut.ui.ScreenColumn
import dev.listjonas.glut.ui.ScreenFrame
import dev.listjonas.glut.ui.Section
import dev.listjonas.glut.ui.TemperatureRow
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private val GAIN = 0.8f..1.2f
private val OFFSET = -20f..20f
/** The two references must be this far apart, otherwise noise decides about the gain. */
private const val MIN_APART = 20f

/** Mean and spread of the uncorrected centre reading over about two seconds, null without a usable picture. */
private suspend fun Graph.averageCentre(): Pair<Float, Float>? {
    val v = ArrayList<Float>()
    withTimeoutOrNull(2100) {
        engine.slow.collect { l -> if (l != null) v += settings.value.radiometric().undoCorrection(l.centre.toDouble()).toFloat() }
    }
    if (v.size < 5 || v.any { it.isNaN() }) return null
    return v.average().toFloat() to v.max() - v.min()
}

@Composable
fun TemperatureCorrectionScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val s by graph.settings.state.collectAsStateWithLifecycle()
    val cam = rememberCam()
    LaunchedEffect(Unit) { graph.engine.setFrozen(false) }
    fun apply(c: TempCorrection) = graph.settings.update { it.copy(correction = c) }

    ScreenFrame(stringResource(R.string.calib_temperature), nav::back) { p ->
        ScreenColumn(p) {
            Text(stringResource(R.string.calib_temp_intro), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (cam.live) { LivePreview(maxHeight = 220.dp) { Crosshair() }; Reading() } else NoSource(cam.kind)
            Current(s.correction, s.unit, ::apply)
            Section(stringResource(R.string.calib_temp_water), stringResource(R.string.calib_temp_water_text)) {
                NavRow(stringResource(R.string.settings_environment), { nav.open(Route.Environment) }, stringResource(R.string.settings_environment_value, profileName(s.profile), Format.number(s.profile.emissivity, 2), Format.number(s.profile.distance, 2)))
            }
            OnePoint(s.correction, s.unit, cam.live, ::apply)
            TwoPoints(s.unit, cam.live, ::apply)
        }
    }
}

@Composable
private fun BoxScope.Crosshair() {
    val c = MaterialTheme.colorScheme.primary
    Canvas(Modifier.align(Alignment.Center).size(36.dp)) {
        val w = 2.dp.toPx()
        for ((color, width) in listOf(Color.Black to w * 2, c to w)) {
            drawCircle(color, size.minDimension / 4, style = Stroke(width))
            drawLine(color, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height / 4), width)
            drawLine(color, Offset(size.width / 2, size.height * 3 / 4), Offset(size.width / 2, size.height), width)
            drawLine(color, Offset(0f, size.height / 2), Offset(size.width / 4, size.height / 2), width)
            drawLine(color, Offset(size.width * 3 / 4, size.height / 2), Offset(size.width, size.height / 2), width)
        }
    }
}

@Composable
private fun Reading() {
    val graph = LocalGraph.current
    val live by graph.engine.slow.collectAsStateWithLifecycle()
    val s by graph.settings.state.collectAsStateWithLifecycle()
    val c = live?.centre ?: Float.NaN
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.large) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Value(stringResource(R.string.calib_temp_without), Format.temp(s.radiometric().undoCorrection(c.toDouble()).toFloat(), s.unit), Modifier.weight(1f))
            Value(stringResource(R.string.calib_temp_with), Format.temp(c, s.unit, live?.prefix?.centre.orEmpty()), Modifier.weight(1f))
        }
    }
}

@Composable
private fun Value(label: String, value: String, modifier: Modifier) = Column(modifier.semantics(mergeDescendants = true) { }) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    Text(value, style = MaterialTheme.typography.headlineSmall.tabular)
}

@Composable
private fun Current(c: TempCorrection, unit: TempUnit, apply: (TempCorrection) -> Unit) {
    var gain by remember { mutableStateOf(false) }
    var offset by remember { mutableStateOf(false) }
    var reset by remember { mutableStateOf(false) }
    val f = unit.deltaFactor
    Section(stringResource(R.string.calib_temp_current), stringResource(R.string.calib_temp_formula)) {
        NavRow(stringResource(R.string.calib_gain), { gain = true }, stringResource(R.string.calib_gain_text), value = Format.number(c.gain, 3), chevron = false)
        RowDivider()
        NavRow(stringResource(R.string.calib_offset), { offset = true }, stringResource(R.string.calib_offset_text), value = signedDelta(c.offset, unit), chevron = false)
        RowDivider()
        NavRow(stringResource(R.string.calib_temp_reset), { reset = true }, enabled = c.active, chevron = false)
    }
    if (gain) NumberDialog(stringResource(R.string.calib_gain), c.gain, GAIN, "×", 3, onDismiss = { gain = false }) { apply(c.copy(gain = it)); gain = false }
    if (offset) NumberDialog(stringResource(R.string.calib_offset), c.offset * f, OFFSET.start * f..OFFSET.endInclusive * f, unit.deltaSymbol, 1, onDismiss = { offset = false }) { apply(c.copy(offset = it / f)); offset = false }
    if (reset) ConfirmDialog(stringResource(R.string.calib_temp_reset), stringResource(R.string.calib_temp_reset_text), stringResource(R.string.reset), { reset = false }) { apply(TempCorrection()) }
}

/** Button that averages the centre reading and hands over the uncorrected mean. */
@Composable
private fun Measure(label: String, enabled: Boolean, onDone: (Float) -> Unit) {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<Int?>(null) }
    FilledTonalButton({
        busy = true; hint = null
        scope.launch {
            val r = graph.averageCentre()
            busy = false
            if (r == null) hint = R.string.calib_measure_failed else { if (r.second > 1f) hint = R.string.calib_measure_unsteady; onDone(r.first) }
        }
    }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled && !busy) {
        if (busy) CircularProgressIndicator(Modifier.padding(end = 10.dp).size(20.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
        Text(if (busy) stringResource(R.string.calib_measuring) else label)
    }
    hint?.let { Text(stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
}

/** A calculated correction: applied on tap when plausible, otherwise explained. */
@Composable
private fun Proposal(c: TempCorrection, unit: TempUnit, onApply: () -> Unit) {
    // Compared with a little tolerance and stored inside the limits.
    val ok = c.gain in GAIN.start - 1e-3f..GAIN.endInclusive + 1e-3f && c.offset in OFFSET.start - 0.05f..OFFSET.endInclusive + 0.05f
    val values = stringResource(R.string.calib_proposal, Format.number(c.gain, 3), signedDelta(c.offset, unit))
    if (ok) {
        Text(values, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium)
        Button(onApply, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.calib_apply)) }
    } else Notice(
        values + "\n" + stringResource(R.string.calib_limits_text, Format.number(GAIN.start, 1), Format.number(GAIN.endInclusive, 1), Format.delta(OFFSET.endInclusive, unit, 0)),
        warning = true, title = stringResource(R.string.calib_limits_title),
    )
}

@Composable
private fun Block(content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)

@Composable
private fun OnePoint(current: TempCorrection, unit: TempUnit, live: Boolean, apply: (TempCorrection) -> Unit) {
    var ref by rememberSaveable { mutableFloatStateOf(25f) }
    var raw by rememberSaveable { mutableFloatStateOf(Float.NaN) }
    Section(stringResource(R.string.calib_one_title), stringResource(R.string.calib_one_footer)) {
        Block { Text(stringResource(R.string.calib_one_text), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        TemperatureRow(stringResource(R.string.calib_reference), ref, unit, { ref = it }, -20f..550f, stringResource(R.string.calib_reference_text))
        Block {
            Measure(stringResource(R.string.calib_measure), live) { raw = it }
            if (!raw.isNaN()) {
                Fact(stringResource(R.string.calib_measured), Format.temp(raw, unit))
                Proposal(TempCorrection(current.gain, ref - raw * current.gain), unit) { apply(TempCorrection(current.gain, (ref - raw * current.gain).coerceIn(OFFSET))); raw = Float.NaN }
            }
        }
    }
}

@Composable
private fun TwoPoints(unit: TempUnit, live: Boolean, apply: (TempCorrection) -> Unit) {
    var coldRef by rememberSaveable { mutableFloatStateOf(0f) }
    var hotRef by rememberSaveable { mutableFloatStateOf(100f) }
    var cold by rememberSaveable { mutableFloatStateOf(Float.NaN) }
    var hot by rememberSaveable { mutableFloatStateOf(Float.NaN) }
    var altitude by rememberSaveable { mutableFloatStateOf(0f) }
    var askAltitude by remember { mutableStateOf(false) }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Section(stringResource(R.string.calib_two_title), stringResource(R.string.calib_two_footer)) {
        Block {
            Text(stringResource(R.string.calib_two_cold), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.calib_two_cold_text), color = quiet)
        }
        TemperatureRow(stringResource(R.string.calib_reference), coldRef, unit, { coldRef = it }, -20f..550f)
        Block {
            Measure(stringResource(if (cold.isNaN()) R.string.calib_measure else R.string.calib_measure_again), live) { cold = it }
            if (!cold.isNaN()) Fact(stringResource(R.string.calib_measured), Format.temp(cold, unit))
        }
        RowDivider()
        Block {
            Text(stringResource(R.string.calib_two_hot), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.calib_two_hot_text), color = quiet)
        }
        NavRow(stringResource(R.string.calib_altitude), { askAltitude = true }, stringResource(R.string.calib_altitude_text), value = "${altitude.roundToInt()}\u202Fm", chevron = false)
        TemperatureRow(stringResource(R.string.calib_reference), hotRef, unit, { hotRef = it }, -20f..550f)
        Block {
            Measure(stringResource(if (hot.isNaN()) R.string.calib_measure else R.string.calib_measure_again), live) { hot = it }
            if (!hot.isNaN()) Fact(stringResource(R.string.calib_measured), Format.temp(hot, unit))
            if (!cold.isNaN() && !hot.isNaN()) {
                val rise = hot - cold
                if (abs(hotRef - coldRef) < MIN_APART || abs(rise) < MIN_APART / 2 || rise * (hotRef - coldRef) < 0) Notice(stringResource(R.string.calib_two_apart, Format.delta(MIN_APART, unit, 0)), warning = true)
                else {
                    val gain = (hotRef - coldRef) / rise
                    val c = TempCorrection(gain, coldRef - gain * cold)
                    Proposal(c, unit) { apply(TempCorrection(c.gain.coerceIn(GAIN), c.offset.coerceIn(OFFSET))); cold = Float.NaN; hot = Float.NaN }
                }
            }
        }
    }
    // Water boils about 1 °C lower for every 300 m.
    if (askAltitude) NumberDialog(stringResource(R.string.calib_altitude), altitude, 0f..4500f, "m", 0, stringResource(R.string.calib_altitude_dialog), { askAltitude = false }) { altitude = it; hotRef = 100f - it / 300f; askAltitude = false }
}
