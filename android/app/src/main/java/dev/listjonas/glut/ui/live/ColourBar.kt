package dev.listjonas.glut.ui.live

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.Graph
import dev.listjonas.glut.R
import dev.listjonas.glut.core.Palettes
import dev.listjonas.glut.data.RangeSetting
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.ui.Format
import dev.listjonas.glut.ui.LocalGraph

private const val LOWEST = -50f
private const val HIGHEST = 700f
private const val LEAST = 0.5f

/** Limits that are in force now, measured or set. */
private fun Graph.limits(): Pair<Float, Float>? {
    val r = settings.value.range
    if (!r.auto) return r.lo to r.hi
    val l = engine.live.value ?: return null
    return if (l.lo.isNaN() || l.hi.isNaN()) null else l.lo to l.hi
}

private fun Graph.toggleRangeLock() {
    val now = limits() ?: return
    settings.update { it.copy(range = if (it.range.auto) RangeSetting(false, now.first, now.second) else it.range.copy(auto = true)) }
}

/** Tap: hold or release the range. Drag: upper third moves the maximum, lower third the minimum, middle both. */
@Composable
internal fun ColourBar(s: Settings, modifier: Modifier) {
    val graph = LocalGraph.current
    val haptic = rememberHaptic()
    val slow by graph.engine.slow.collectAsStateWithLifecycle()
    val hi = if (s.range.auto) slow?.hi ?: Float.NaN else s.range.hi
    val lo = if (s.range.auto) slow?.lo ?: Float.NaN else s.range.lo
    var enter by remember { mutableStateOf(false) }
    val table = remember(s.palette, s.userPalettes) { Palettes.find(s.palette, s.userPalettes) }.table

    val label = stringResource(R.string.live_scale)
    val state = stringResource(if (s.range.auto) R.string.live_scale_auto else R.string.live_scale_locked)
    val toggle = stringResource(if (s.range.auto) R.string.live_scale_lock else R.string.live_scale_unlock)
    val numbers = stringResource(R.string.live_scale_enter)
    Column(
        modifier
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { haptic(HapticFeedbackType.ContextClick); graph.toggleRangeLock() },
                    onLongPress = { haptic(HapticFeedbackType.LongPress); enter = true },
                )
            }
            .pointerInput(Unit) {
                var base: Pair<Float, Float>? = null
                var zone = 0
                var moved = 0f
                detectVerticalDragGestures(
                    onDragStart = { base = graph.limits(); zone = (it.y / size.height * 3).toInt().coerceIn(0, 2); moved = 0f },
                ) { change, dy ->
                    val b = base ?: return@detectVerticalDragGestures
                    change.consume()
                    moved -= dy
                    val d = moved / size.height * maxOf(b.second - b.first, 5f)
                    val r = when (zone) {
                        0 -> RangeSetting(false, b.first, (b.second + d).coerceIn(b.first + LEAST, maxOf(HIGHEST, b.first + LEAST)))
                        2 -> RangeSetting(false, (b.first + d).coerceIn(minOf(LOWEST, b.second - LEAST), b.second - LEAST), b.second)
                        else -> d.coerceIn(minOf(0f, LOWEST - b.first), maxOf(0f, HIGHEST - b.second)).let { RangeSetting(false, b.first + it, b.second + it) }
                    }
                    graph.settings.update { it.copy(range = r) }
                }
            }
            .semantics(mergeDescendants = true) {
                contentDescription = label
                stateDescription = state
                role = Role.Button
                onClick(toggle) { graph.toggleRangeLock(); true }
                onLongClick(numbers) { enter = true; true }
            }
            .padding(start = 4.dp, end = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, fontFeatureSettings = "tnum", fontWeight = FontWeight.SemiBold)
        Icon(if (s.range.auto) Icons.Rounded.LockOpen else Icons.Rounded.Lock, null, Modifier.size(16.dp), tint = if (s.range.auto) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
        Text(Format.value(hi, s.unit, slow?.prefix?.hi.orEmpty()), style = style, maxLines = 1, softWrap = false)
        Canvas(Modifier.weight(1f).width(16.dp).clip(MaterialTheme.shapes.small)) {
            val n = 128
            for (i in 0 until n) {
                val c = table[(toned(1f - i / (n - 1f), s) * 255).toInt().coerceIn(0, 255)]
                drawRect(Color(c), Offset(0f, size.height * i / n), Size(size.width, size.height / n + 1f))
            }
            if (!s.range.auto) {
                val h = 3.dp.toPx()
                drawRect(Color.White, Offset(0f, 0f), Size(size.width, h))
                drawRect(Color.White, Offset(0f, size.height - h), Size(size.width, h))
            }
        }
        Text(Format.value(lo, s.unit, slow?.prefix?.lo.orEmpty()), style = style, maxLines = 1, softWrap = false)
        Text(Format.symbol(s.unit), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (enter) RangeDialog(s, graph.limits() ?: (20f to 40f), { enter = false }) { r -> graph.settings.update { it.copy(range = r) }; enter = false }
}

@Composable
private fun RangeDialog(s: Settings, start: Pair<Float, Float>, onDismiss: () -> Unit, onDone: (RangeSetting) -> Unit) {
    var hiText by remember { mutableStateOf(Format.number(Format.convert(start.second, s.unit), 1)) }
    var loText by remember { mutableStateOf(Format.number(Format.convert(start.first, s.unit), 1)) }
    val hi = Format.parse(hiText)?.let { Format.back(it, s.unit) }
    val lo = Format.parse(loText)?.let { Format.back(it, s.unit) }
    val ok = hi != null && lo != null && lo >= LOWEST - 0.1f && hi <= HIGHEST + 0.1f && hi - lo >= LEAST - 0.01f
    fun commit() { if (ok && hi != null && lo != null) onDone(RangeSetting(false, lo, hi)) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(stringResource(R.string.live_scale_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    hiText, { hiText = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.live_max)) }, suffix = { Text(Format.symbol(s.unit)) },
                    isError = hi == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next),
                )
                OutlinedTextField(
                    loText, { loText = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.live_min)) }, suffix = { Text(Format.symbol(s.unit)) },
                    isError = lo == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Done), keyboardActions = KeyboardActions { commit() },
                )
                if (!ok) Text(
                    stringResource(R.string.live_scale_invalid, Format.temp(LOWEST, s.unit, digits = 0), Format.temp(HIGHEST, s.unit, digits = 0)),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                )
                if (!s.range.auto) TextButton({ onDone(s.range.copy(auto = true)) }) { Text(stringResource(R.string.live_scale_to_auto)) }
            }
        },
        confirmButton = { TextButton(::commit, enabled = ok) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
