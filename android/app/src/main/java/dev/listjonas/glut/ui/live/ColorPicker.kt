@file:OptIn(ExperimentalLayoutApi::class)

package dev.listjonas.glut.ui.live

import android.graphics.Color.HSVToColor
import android.graphics.Color.colorToHSV
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.listjonas.glut.R
import dev.listjonas.glut.ui.SliderRow

private data class Hsv(val h: Float, val s: Float, val v: Float) {
    val argb get() = HSVToColor(floatArrayOf(h, s, v))
}

private fun hsv(c: Int): Hsv { val f = FloatArray(3); colorToHSV(c, f); return Hsv(f[0], f[1], f[2]) }

/** Saturation and brightness as an area, all three values as sliders. A new `key` takes over `color` again. */
@Composable
internal fun ColorPicker(color: Int, key: Any?, onChange: (Int) -> Unit) {
    // Kept as HSV: grey and black would otherwise forget their hue.
    var c by remember(key) { mutableStateOf(hsv(color)) }
    val report by rememberUpdatedState(onChange)
    fun set(n: Hsv) { c = n; report(n.argb) }
    Column {
        Canvas(
            Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(150.dp).clip(MaterialTheme.shapes.medium).clearAndSetSemantics { }
                .pointerInput(key) {
                    awaitEachGesture {
                        val d = awaitFirstDown()
                        d.consume()
                        fun at(p: Offset) = set(c.copy(s = (p.x / size.width).coerceIn(0f, 1f), v = 1f - (p.y / size.height).coerceIn(0f, 1f)))
                        at(d.position)
                        drag(d.id) { at(it.position); it.consume() }
                    }
                },
        ) {
            drawRect(Brush.horizontalGradient(listOf(Color.White, Color(Hsv(c.h, 1f, 1f).argb))))
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
            val p = Offset(c.s * size.width, (1f - c.v) * size.height)
            drawCircle(Color.Black, 12.dp.toPx(), p, style = Stroke(4.dp.toPx()))
            drawCircle(Color.White, 12.dp.toPx(), p, style = Stroke(2.dp.toPx()))
        }
        Canvas(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).fillMaxWidth().height(10.dp).clip(CircleShape).clearAndSetSemantics { }) {
            drawRect(Brush.horizontalGradient(List(13) { Color(Hsv(it * 30f % 360f, 1f, 1f).argb) }))
        }
        SliderRow(stringResource(R.string.live_color_hue), c.h, 0f..359f, { set(c.copy(h = it)) }, stringResource(R.string.live_degrees, c.h.toInt()))
        SliderRow(stringResource(R.string.live_color_saturation), c.s, 0f..1f, { set(c.copy(s = it)) }, stringResource(R.string.live_percent, (c.s * 100).toInt()))
        SliderRow(stringResource(R.string.live_color_value), c.v, 0f..1f, { set(c.copy(v = it)) }, stringResource(R.string.live_percent, (c.v * 100).toInt()))
    }
}

private val SWATCHES = listOf(
    0xFF00E676 to R.string.live_color_green, 0xFFFF3B30 to R.string.live_color_red, 0xFFFFD60A to R.string.live_color_yellow,
    0xFF32ADE6 to R.string.live_color_blue, 0xFFFF2D95 to R.string.live_color_pink, 0xFFFFFFFF to R.string.live_color_white,
)

@Composable
internal fun Swatch(color: Int, on: Boolean, label: String, onClick: () -> Unit) = Box(
    Modifier.size(48.dp).clip(CircleShape).selectable(on, role = Role.RadioButton, onClick = onClick).semantics { contentDescription = label }
        .padding(4.dp).border(if (on) 3.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
        .padding(if (on) 6.dp else 3.dp).background(Color(color), CircleShape),
)

/** Ready colours and a free choice. `accent` is offered first. */
@Composable
internal fun ColorRow(color: Int, accent: Int? = null, onChange: (Int) -> Unit) {
    var free by remember { mutableStateOf(false) }
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        if (accent != null) Swatch(accent, accent == color, stringResource(R.string.live_color_accent)) { onChange(accent) }
        SWATCHES.forEach { (c, name) -> Swatch(c.toInt(), c.toInt() == color, stringResource(name)) { onChange(c.toInt()) } }
        if (color != accent && SWATCHES.none { it.first.toInt() == color }) Swatch(color, true, stringResource(R.string.live_color_own)) { free = true }
        TextButton({ free = true }) { Text(stringResource(R.string.live_color_own)) }
    }
    if (free) {
        var chosen by remember { mutableIntStateOf(color) }
        AlertDialog(
            onDismissRequest = { free = false }, title = { Text(stringResource(R.string.live_color_own)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { ColorPicker(color, Unit) { chosen = it } } },
            confirmButton = { TextButton({ onChange(chosen); free = false }) { Text(stringResource(R.string.ok)) } },
            dismissButton = { TextButton({ free = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
