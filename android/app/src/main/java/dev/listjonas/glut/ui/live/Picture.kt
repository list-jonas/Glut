package dev.listjonas.glut.ui.live

import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Camera
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.R
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.data.ViewMode
import dev.listjonas.glut.engine.Phase
import dev.listjonas.glut.media.CaptureController
import dev.listjonas.glut.media.CaptureProblem
import dev.listjonas.glut.media.OverlayPainter
import dev.listjonas.glut.media.thermalRect
import dev.listjonas.glut.ui.Ember
import dev.listjonas.glut.ui.Format
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.Route
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val Shade = Color(0xD9101012)

/** Place of the picture with overlay, gestures and colour bar. The picture itself is drawn by the surface behind. */
@Composable
internal fun PictureArea(s: Settings, ui: LiveUi, aspect: Float, barWidth: Dp, onRect: (Rect) -> Unit, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val bar = with(density) { barWidth.roundToPx() }
        val cw = constraints.maxWidth
        val ch = constraints.maxHeight
        val pw = minOf((cw - bar).toFloat(), ch * aspect).coerceAtLeast(1f).toInt()
        val ph = (pw / aspect).toInt().coerceIn(1, maxOf(1, ch))
        val x = ((cw - bar - pw) / 2).coerceAtLeast(0)
        val y = ((ch - ph) / 2).coerceAtLeast(0)
        Box(
            Modifier.offset { IntOffset(x, y) }.size(with(density) { pw.toDp() }, with(density) { ph.toDp() })
                .onGloballyPositioned {
                    val p = it.positionInRoot()
                    val l = p.x.roundToInt()
                    val t = p.y.roundToInt()
                    onRect(Rect(l, t, l + it.size.width, t + it.size.height))
                },
        ) {
            Overlay(s, ui)
            Broken()
            Resting()
            AlarmFrame(s)
            Column(Modifier.align(Alignment.TopCenter).padding(8.dp), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) { Notices(s) }
            Column(Modifier.align(Alignment.BottomCenter).padding(8.dp), Arrangement.spacedBy(2.dp), Alignment.CenterHorizontally) {
                SavedPill()
                ZoomPill()
            }
        }
        val barH = maxOf(ph, minOf(ch, with(density) { 220.dp.roundToPx() }))
        ColourBar(s, Modifier.offset { IntOffset(x + pw, (ch - barH) / 2) }.size(barWidth, with(density) { barH.toDp() }))
    }
}

@Composable
private fun Overlay(s: Settings, ui: LiveUi) {
    val graph = LocalGraph.current
    val haptic = rememberHaptic()
    val density = LocalDensity.current
    // read in the draw phase only
    val live = graph.engine.live.collectAsStateWithLifecycle()
    val zoom = graph.view.zoom.collectAsStateWithLifecycle()
    val painter = remember(density.density, density.fontScale) { OverlayPainter(density.density * density.fontScale.coerceIn(1f, 1.5f)) }
    val selected = s.activeTools.firstOrNull { it.id == ui.selected }

    val actions = buildList {
        fun zoomBy(f: Float) { graph.view.setZoom((graph.view.zoom.value.factor * f).coerceIn(1f, 15f)); graph.gl.requestRender() }
        add(CustomAccessibilityAction(stringResource(R.string.live_zoom_in)) { zoomBy(1.5f); true })
        add(CustomAccessibilityAction(stringResource(R.string.live_zoom_out)) { zoomBy(1 / 1.5f); true })
        add(CustomAccessibilityAction(stringResource(R.string.live_zoom_reset)) { zoomBy(0f); true })
        if (s.activeTools.isNotEmpty()) add(CustomAccessibilityAction(stringResource(R.string.live_tool_select_next)) {
            val i = s.activeTools.indexOfFirst { it.id == ui.selected }
            ui.selected = s.activeTools.getOrNull(i + 1)?.id
            true
        })
        if (selected != null) {
            fun move(dx: Float, dy: Float): Boolean {
                val inv = graph.view.scene().transform.sensorToDisplay.inverse()
                graph.changeTool(selected.id) { it.moved(inv.a * dx + inv.c * dy, inv.b * dx + inv.d * dy) }
                return true
            }
            add(CustomAccessibilityAction(stringResource(R.string.live_move_left)) { move(-0.05f, 0f) })
            add(CustomAccessibilityAction(stringResource(R.string.live_move_right)) { move(0.05f, 0f) })
            add(CustomAccessibilityAction(stringResource(R.string.live_move_up)) { move(0f, -0.05f) })
            add(CustomAccessibilityAction(stringResource(R.string.live_move_down)) { move(0f, 0.05f) })
        }
    }
    val label = stringResource(R.string.live_picture)
    Canvas(
        Modifier.fillMaxSize().clipToBounds()
            .pointerInput(Unit) { pictureGestures(graph, ui) { haptic(HapticFeedbackType.LongPress) } }
            .semantics { contentDescription = label; customActions = actions },
    ) {
        if (zoom.value.factor <= 0f) return@Canvas // subscribes to the zoom
        val l = live.value ?: return@Canvas
        val scene = graph.view.scene()
        val r = thermalRect(scene, RectF(0f, 0f, size.width, size.height)) ?: return@Canvas
        val m = scene.transform.sensorToDisplay
        if (scene.mode != ViewMode.VISIBLE) drawIntoCanvas { painter.draw(it.nativeCanvas, r, m, l, CaptureController.options(s, ui.selected)) }
        ui.draft?.let { d -> polygonDraft(d.map { p -> Offset(r.left + r.width() * m.x(p[0], p[1]), r.top + r.height() * m.y(p[0], p[1])) }) }
        if (scene.mode == ViewMode.PIP) {
            // corner that changes the size of the inset
            val c = Offset((scene.pip.x + scene.pip.size) * size.width, (scene.pip.y + scene.pip.size) * size.height)
            val a = 16.dp.toPx()
            val i = 5.dp.toPx()
            val p = Path().apply { moveTo(c.x - i, c.y - i - a); lineTo(c.x - i, c.y - i); lineTo(c.x - i - a, c.y - i) }
            drawPath(p, Color.White, style = Stroke(3.dp.toPx()))
        }
        if (scene.mode == ViewMode.SPLIT) {
            val c = Offset(scene.split * size.width, size.height / 2)
            drawCircle(Color.White, 15.dp.toPx(), c)
            val w = 5.dp.toPx()
            for (d in intArrayOf(-1, 1)) {
                val p = Path().apply { moveTo(c.x + d * w * 0.6f, c.y - w); lineTo(c.x + d * w * 1.7f, c.y); lineTo(c.x + d * w * 0.6f, c.y + w) }
                drawPath(p, Color.Black, style = Stroke(2.dp.toPx()))
            }
        }
    }
}

private fun DrawScope.polygonDraft(p: List<Offset>) {
    val path = Path()
    p.forEachIndexed { i, o -> if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y) }
    if (p.size > 2) path.close()
    drawPath(path, Color.Black.copy(alpha = 0.6f), style = Stroke(4.dp.toPx()))
    drawPath(path, Ember, style = Stroke(2.dp.toPx()))
    p.forEach { drawCircle(Color.Black.copy(alpha = 0.6f), 8.dp.toPx(), it); drawCircle(Ember, 6.dp.toPx(), it) }
}

/** The camera rests; the last picture shines through. */
@Composable
private fun Resting() {
    val graph = LocalGraph.current
    val source by graph.sources.state.collectAsStateWithLifecycle()
    if (source.phase != Phase.STANDBY) return
    val frozen by graph.engine.frozen.collectAsStateWithLifecycle()
    Column(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (frozen) 0.2f else 0.65f)).clickable(role = Role.Button) { graph.standby.wake() }.semantics { liveRegion = LiveRegionMode.Polite },
        Arrangement.Center, Alignment.CenterHorizontally,
    ) { Pill(stringResource(R.string.live_standby), icon = Icons.Rounded.Pause, container = Shade) }
}

/** This device cannot draw the picture; measuring still works. */
@Composable
private fun BoxScope.Broken() {
    val broken by LocalGraph.current.gl.broken.collectAsStateWithLifecycle()
    if (broken) Text(
        stringResource(R.string.live_gl_broken), Modifier.align(Alignment.Center).padding(32.dp).background(Shade, MaterialTheme.shapes.medium).padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
        color = Color.White, style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun AlarmFrame(s: Settings) {
    val graph = LocalGraph.current
    val slow = graph.engine.slow.collectAsStateWithLifecycle()
    val on by remember { derivedStateOf { slow.value?.let { it.alarmHigh || it.alarmLow } == true } }
    if (!on || !s.alarms.flash) return
    val alpha = if (animationsOn()) rememberInfiniteTransition(label = "alarm").animateFloat(1f, 0.25f, infiniteRepeatable(tween(500), RepeatMode.Reverse), label = "alarm") else null
    Canvas(Modifier.fillMaxSize()) {
        val w = 6.dp.toPx()
        drawRect(AlarmRed, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), alpha = alpha?.value ?: 1f, style = Stroke(w))
    }
}

/** Short-lived hints; they lie on the picture so that it never changes its size because of them. */
@Composable
private fun Notices(s: Settings) {
    val graph = LocalGraph.current
    val calibrating by graph.engine.calibrating.collectAsStateWithLifecycle()
    val frozen by graph.engine.frozen.collectAsStateWithLifecycle()
    val slow = graph.engine.slow.collectAsStateWithLifecycle()
    val high by remember { derivedStateOf { slow.value?.alarmHigh == true } }
    val low by remember { derivedStateOf { slow.value?.alarmLow == true } }
    val target = s.activeTools.firstOrNull { it.id == s.alarms.target }?.let { Format.label(it, s.tools) + ": " }.orEmpty()
    val polite = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    if (high) Pill(target + stringResource(R.string.live_alarm_high, Format.temp(s.alarms.high.threshold, s.unit)), polite, Icons.Rounded.WarningAmber, Color(0xFFB3261E), Color.White)
    if (low) Pill(target + stringResource(R.string.live_alarm_low, Format.temp(s.alarms.low.threshold, s.unit)), polite, Icons.Rounded.WarningAmber, Color(0xFFB3261E), Color.White)
    if (calibrating) Pill(stringResource(R.string.live_calibrating), icon = Icons.Rounded.Camera, container = Shade)
    if (frozen) Pill(stringResource(R.string.live_frozen), icon = Icons.Rounded.Pause, container = Shade)
}

@Composable
private fun ZoomPill() {
    val graph = LocalGraph.current
    val zoom by graph.view.zoom.collectAsStateWithLifecycle()
    if (zoom.factor <= 1.01f) return
    val label = stringResource(R.string.live_zoom_reset)
    Pill(Format.number(zoom.factor, 1) + "×", Modifier.semantics { contentDescription = label }, Icons.Rounded.Close, Shade) { graph.view.setZoom(1f); graph.gl.requestRender() }
}

@Composable
private fun SavedPill() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val haptic = rememberHaptic()
    val st by graph.capture.state.collectAsStateWithLifecycle()
    val first = remember { st.savedAt }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(st.savedAt) {
        if (st.savedAt == first) return@LaunchedEffect
        shown = true
        haptic(if (st.problem != null) HapticFeedbackType.Reject else HapticFeedbackType.Confirm)
        delay(4500)
        shown = false
    }
    if (!shown) return
    val polite = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    val id = st.lastId
    val problem = st.problem
    if (problem != null) Pill(
        stringResource(when (problem) {
            CaptureProblem.SAVE -> R.string.live_save_failed
            CaptureProblem.STORAGE -> R.string.live_storage_full
            CaptureProblem.VIDEO_CUT -> R.string.live_video_cut
            CaptureProblem.LIBRARY -> R.string.live_library_failed
        }), polite, Icons.Rounded.ErrorOutline, Color(0xFFB3261E), Color.White)
    else if (id != null) Pill(
        if ((st.burst || st.interval) && st.shots > 0) pluralStringResource(R.plurals.live_saved_count, st.shots, st.shots) else stringResource(R.string.live_saved),
        polite, Icons.Rounded.CheckCircle, Shade, Color.White, Good,
    ) {
        val video = graph.captures.items.value?.firstOrNull { it.id == id }?.video == true
        nav.open(if (video) Route.Video(id) else Route.Editor(id))
    }
}
