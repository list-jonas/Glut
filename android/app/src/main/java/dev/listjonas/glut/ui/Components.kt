package dev.listjonas.glut.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SheetState
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.listjonas.glut.R
import dev.listjonas.glut.data.TempUnit

/** Frame of every screen above the live picture. `content` gets the padding for bars and cut-outs. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScreenFrame(
    title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, bottomBar: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val scroll = TopAppBarDefaults.pinnedScrollBehavior(rememberTopAppBarState())
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = actions, scrollBehavior = scroll,
            )
        },
        bottomBar = bottomBar, content = content,
    )
}

/** Scrolling column of sections, limited to a readable width on tablets. */
@Composable
fun ScreenColumn(padding: PaddingValues, maxWidth: Dp = 680.dp, spacing: Dp = 20.dp, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = maxWidth).fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(spacing), content = content,
        )
    }
}

/** Titled group: rows on one rounded surface, thin dividers between them are up to the caller ([RowDivider]). */
@Composable
fun Section(title: String? = null, footer: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column {
        if (title != null) Text(
            title, Modifier.padding(start = 16.dp, bottom = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        )
        Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainer), content = content)
        if (footer != null) Text(footer, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun RowDivider(inset: Dp = 16.dp) = HorizontalDivider(Modifier.padding(start = inset), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

/** Base of all rows: optional icon, title, supporting text, anything at the end. */
@Composable
fun BaseRow(
    title: String, modifier: Modifier = Modifier, support: String? = null, icon: ImageVector? = null, enabled: Boolean = true,
    trailing: @Composable (RowScope.() -> Unit)? = null,
) {
    val a = if (enabled) 1f else 0.38f
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, null, Modifier.padding(end = 16.dp).size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = a))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = a))
            if (support != null) Text(support, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = a))
        }
        if (trailing != null) { Spacer(Modifier.size(12.dp)); trailing() }
    }
}

@Composable
fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, support: String? = null, icon: ImageVector? = null, enabled: Boolean = true) =
    BaseRow(title, Modifier.toggleable(checked, enabled, Role.Switch, onValueChange = onChange), support, icon, enabled) { Switch(checked, null, enabled = enabled) }

/** Opens something. `value` is shown at the end in quiet colour. */
@Composable
fun NavRow(title: String, onClick: () -> Unit, support: String? = null, icon: ImageVector? = null, value: String? = null, enabled: Boolean = true, chevron: Boolean = true) =
    BaseRow(title, Modifier.clickable(enabled, role = Role.Button, onClick = onClick), support, icon, enabled) {
        if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End, modifier = Modifier.widthIn(max = 160.dp))
        if (chevron) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }

/** Slider with its value as text. Changes are reported while dragging. */
@Composable
fun SliderRow(
    title: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit, valueText: String,
    steps: Int = 0, support: String? = null, enabled: Boolean = true, onDone: () -> Unit = {},
) {
    val a = if (enabled) 1f else 0.38f
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = a))
            Text(valueText, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = a))
        }
        if (support != null) Text(support, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = a))
        Slider(value.coerceIn(range), onChange, enabled = enabled, valueRange = range, steps = steps, onValueChangeFinished = onDone)
    }
}

/** Two to four short options next to each other. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> Segments(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        options.forEachIndexed { i, (v, label) ->
            SegmentedButton(v == selected, { onSelect(v) }, SegmentedButtonDefaults.itemShape(i, options.size), enabled = enabled, icon = {}) {
                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Options next to each other, or a row with a dialog when their names do not fit (long words, large text). */
@Composable
fun <T> SegmentRow(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, support: String? = null, enabled: Boolean = true) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    val room = with(LocalDensity.current) { ((maxWidth - 32.dp) / options.size - 26.dp).toPx() }
    if (options.any { measurer.measure(it.second, style, maxLines = 1, softWrap = false).size.width > room }) ChoiceRow(title, options, selected, onSelect, support, enabled = enabled)
    else Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (support != null) Text(support, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Segments(options, selected, onSelect, enabled = enabled)
    }
}

/** Row that opens a radio dialog; for longer option lists. */
@Composable
fun <T> ChoiceRow(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, support: String? = null, icon: ImageVector? = null, enabled: Boolean = true) {
    var open by remember { mutableStateOf(false) }
    NavRow(title, { open = true }, support, icon, options.firstOrNull { it.first == selected }?.second, enabled, chevron = false)
    if (open) ChoiceDialog(title, options, selected, { onSelect(it); open = false }, { open = false })
}

@Composable
fun <T> ChoiceDialog(title: String, options: List<Pair<T, String>>, selected: T?, onSelect: (T) -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss, title = { Text(title) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            options.forEach { (v, label) ->
                Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).selectable(v == selected, role = Role.RadioButton) { onSelect(v) }.heightIn(min = 48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(v == selected, null)
                    Text(label, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    },
    confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
)

/** Number entry with limits; accepts comma and point. */
@Composable
fun NumberDialog(title: String, value: Float, range: ClosedFloatingPointRange<Float>, unit: String, digits: Int = 1, support: String? = null, onDismiss: () -> Unit, onDone: (Float) -> Unit) {
    var text by remember { mutableStateOf(Format.number(value, digits)) }
    val v = Format.parse(text)
    val ok = v != null && v >= range.start - 1e-4f && v <= range.endInclusive + 1e-4f
    fun commit() { if (ok) onDone(v.coerceIn(range)) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (support != null) Text(support)
                OutlinedTextField(
                    text, { text = it }, Modifier.fillMaxWidth(), singleLine = true, suffix = { Text(unit) }, isError = !ok,
                    supportingText = { Text(if (v == null) stringResource(R.string.number_invalid) else stringResource(R.string.number_between, Format.number(range.start, digits), Format.number(range.endInclusive, digits))) },
                    keyboardOptions = KeyboardOptions(keyboardType = if (range.start < 0) KeyboardType.Text else KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions { commit() },
                )
            }
        },
        confirmButton = { TextButton(::commit, enabled = ok) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Temperature entry in the user's unit; `value`, `range` and the result are °C. */
@Composable
fun TemperatureDialog(title: String, value: Float, unit: TempUnit, range: ClosedFloatingPointRange<Float> = -50f..700f, support: String? = null, onDismiss: () -> Unit, onDone: (Float) -> Unit) =
    NumberDialog(title, Format.convert(value, unit), Format.convert(range.start, unit)..Format.convert(range.endInclusive, unit), Format.symbol(unit), 1, support, onDismiss) { onDone(Format.back(it, unit)) }

/** Row with a temperature that opens a [TemperatureDialog]. */
@Composable
fun TemperatureRow(title: String, value: Float, unit: TempUnit, onChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float> = -50f..700f, support: String? = null, enabled: Boolean = true) {
    var open by remember { mutableStateOf(false) }
    NavRow(title, { open = true }, support, null, Format.temp(value, unit), enabled, chevron = false)
    if (open) TemperatureDialog(title, value, unit, range, onDismiss = { open = false }) { onChange(it); open = false }
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onDismiss: () -> Unit, destructive: Boolean = false, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(text) },
    confirmButton = { TextButton({ onConfirm(); onDismiss() }) { Text(confirm, color = if (destructive) MaterialTheme.colorScheme.error else Color.Unspecified) } },
    dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
)

/** Text entry. */
@Composable
fun TextDialog(title: String, value: String, onDismiss: () -> Unit, allowEmpty: Boolean = false, label: String = stringResource(R.string.name), onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(value) }
    val ok = allowEmpty || text.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = { OutlinedTextField(text, { text = it.take(60) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(label) }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions { if (ok) onDone(text.trim()) }) },
        confirmButton = { TextButton({ onDone(text.trim()) }, enabled = ok) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Hint or warning box. */
@Composable
fun Notice(text: String, modifier: Modifier = Modifier, warning: Boolean = false, title: String? = null, action: (@Composable () -> Unit)? = null) {
    val c = MaterialTheme.colorScheme
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(if (warning) c.tertiaryContainer else c.surfaceContainerHigh, if (warning) c.onTertiaryContainer else c.onSurface), shape = MaterialTheme.shapes.large) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
            Icon(if (warning) Icons.Rounded.WarningAmber else Icons.Rounded.Info, null, Modifier.padding(end = 12.dp).size(22.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (title != null) Text(title, fontWeight = FontWeight.SemiBold)
                Text(text, style = MaterialTheme.typography.bodyMedium)
                action?.invoke()
            }
        }
    }
}

/** Bottom sheet with a title, scrolling content and the right insets. Limited width on tablets. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(title: String?, onDismiss: () -> Unit, expanded: Boolean = false, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) =
    Sheet(title, onDismiss, rememberModalBottomSheetState(skipPartiallyExpanded = expanded), true, actions, content)

/** With `scroll` off the content brings its own scrolling, for lazy lists. */
@ExperimentalMaterial3Api
@Composable
fun Sheet(title: String?, onDismiss: () -> Unit, state: SheetState, scroll: Boolean, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismiss, sheetState = state, sheetMaxWidth = SHEET_WIDTH, scrimColor = Color.Black.copy(alpha = 0.25f)) {
        if (title != null) Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, bottom = 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            actions()
        }
        if (scroll) Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp), content = content) else Column(content = content)
    }
}

val SHEET_WIDTH = 640.dp

val PillShape = RoundedCornerShape(50)
