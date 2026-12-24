@file:OptIn(ExperimentalLayoutApi::class)

package dev.listjonas.glut.ui.live

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.R
import dev.listjonas.glut.engine.Connection
import dev.listjonas.glut.engine.Phase
import dev.listjonas.glut.ui.Ember
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.Route

/** Shown instead of the picture as long as there is none. */
@Composable
internal fun Disconnected(c: Connection, animate: Boolean, modifier: Modifier = Modifier) {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val context = LocalContext.current
    var blocked by rememberSaveable { mutableStateOf(false) }
    val ask = rememberCameraRequest(onGranted = { blocked = false; graph.sources.retryUsb() }, onBlocked = { blocked = true })
    BoxWithConstraints(modifier) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(horizontal = 24.dp, vertical = 16.dp),
            Arrangement.Center, Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 460.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                PlugIn(animate && c.phase != Phase.CONNECTING)
                val (title, text) = when (c.phase) {
                    Phase.NEEDS_CAMERA -> R.string.live_need_camera_title to if (blocked) R.string.live_permission_blocked else R.string.live_need_camera_text
                    Phase.NEEDS_USB -> R.string.live_need_usb_title to R.string.live_need_usb_text
                    Phase.CONNECTING -> R.string.live_connecting_title to R.string.live_connecting_text
                    Phase.LOST -> R.string.live_lost_title to R.string.live_lost_text
                    else -> R.string.live_none_title to R.string.live_none_text
                }
                Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(title), Modifier.padding(top = 20.dp), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                    Text(stringResource(text), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (c.phase == Phase.LOST && c.detail.isNotBlank()) Text(c.detail, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                when (c.phase) {
                    Phase.CONNECTING -> CircularProgressIndicator(Modifier.padding(top = 20.dp))
                    Phase.NEEDS_CAMERA -> Button({ if (blocked) openAppSettings(context) else ask() }, Modifier.padding(top = 16.dp)) { Text(stringResource(if (blocked) R.string.live_open_settings else R.string.live_allow_camera)) }
                    Phase.NEEDS_USB -> Button({ graph.sources.retryUsb() }, Modifier.padding(top = 16.dp)) { Text(stringResource(R.string.live_allow_usb)) }
                    else -> Unit
                }
                FlowRow(Modifier.fillMaxWidth().padding(top = 20.dp), Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
                    if (c.phase != Phase.CONNECTING) FilledTonalButton({ graph.sources.startDemo() }) {
                        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp)); Text(stringResource(R.string.live_demo), Modifier.padding(start = 8.dp))
                    }
                    FilledTonalButton({ nav.open(Route.Gallery) }) {
                        Icon(Icons.Rounded.PhotoLibrary, null, Modifier.size(20.dp)); Text(stringResource(R.string.live_gallery), Modifier.padding(start = 8.dp))
                    }
                }
                Help()
            }
        }
    }
}

@Composable
private fun Help() {
    val nav = LocalNav.current
    var open by rememberSaveable { mutableStateOf(false) }
    val state = stringResource(if (open) R.string.live_expanded else R.string.live_collapsed)
    Surface(Modifier.padding(top = 20.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }.semantics { stateDescription = state }.heightIn(min = 56.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.live_help_title), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleSmall)
                Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
            }
            if (open) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), Arrangement.spacedBy(12.dp)) {
                HELP.forEachIndexed { i, t ->
                    Row {
                        Text("${i + 1}", Modifier.padding(end = 12.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(t), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                TextButton({ nav.open(Route.Diagnostics) }) { Text(stringResource(R.string.live_help_diagnostics)) }
            }
        }
    }
}

private val HELP = listOf(R.string.live_help_replug, R.string.live_help_otg, R.string.live_help_permission, R.string.live_help_privacy, R.string.live_help_usb)

/** A phone and the small camera that is plugged into its lower end. */
@Composable
private fun PlugIn(animate: Boolean) {
    val gap = if (animate && animationsOn()) rememberInfiniteTransition(label = "plug").animateFloat(
        1f, 0f, infiniteRepeatable(tween(1600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "plug",
    ) else null
    val line = MaterialTheme.colorScheme.onSurfaceVariant
    val body = MaterialTheme.colorScheme.surfaceContainerHigh
    Canvas(Modifier.size(150.dp, 200.dp).clearAndSetSemantics { }) {
        val u = size.height / 200f
        val open = gap?.value ?: 0.6f
        val cx = size.width / 2
        fun box(x: Float, y: Float, w: Float, h: Float, r: Float, c: Color, stroke: Float = 0f) {
            val o = Offset(cx + (x - w / 2) * u, y * u)
            val s = Size(w * u, h * u)
            if (stroke > 0f) drawRoundRect(c, o, s, CornerRadius(r * u), style = Stroke(stroke * u)) else drawRoundRect(c, o, s, CornerRadius(r * u))
        }
        box(0f, 2f, 78f, 138f, 13f, body)
        box(0f, 2f, 78f, 138f, 13f, line, 2.5f)
        val glow = Offset(cx, 68f * u)
        drawCircle(Brush.radialGradient(0f to Color(0xFFFFE9A8), 0.3f to Ember, 0.65f to Color(0xFFA3195B), 1f to Color(0x00200A2E), center = glow, radius = 32f * u), 32f * u, glow, alpha = 1f - 0.45f * open)
        // camera with plug and lens
        val y = 145f + 16f * open
        box(0f, y, 13f, 9f, 2f, line)
        box(0f, y + 8f, 50f, 27f, 8f, body)
        box(0f, y + 8f, 50f, 27f, 8f, Ember, 2.5f)
        drawCircle(Ember, 7f * u, Offset(cx, (y + 21.5f) * u))
        drawCircle(Color(0xFF200A2E), 3.5f * u, Offset(cx, (y + 21.5f) * u))
    }
}

/** The shutter has closed on its own to protect the sensor; opening it is up to the user. */
@Composable
internal fun BurnDialog() {
    val graph = LocalGraph.current
    val burning by graph.engine.burning.collectAsStateWithLifecycle()
    if (!burning) return
    val closes = remember { graph.shutter.state.value.available }
    AlertDialog(
        onDismissRequest = { }, title = { Text(stringResource(R.string.live_burn_title)) },
        text = { Text(stringResource(if (closes) R.string.live_burn_closed else R.string.live_burn_warning), Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton({ if (closes) graph.shutter.setClosed(false); graph.engine.burnHandled() }) { Text(stringResource(if (closes) R.string.live_shutter_open else R.string.ok)) }
        },
    )
}
