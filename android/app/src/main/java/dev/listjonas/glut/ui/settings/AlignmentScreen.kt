package dev.listjonas.glut.ui.settings

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.RotateLeft
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.R
import dev.listjonas.glut.core.AlignPoint
import dev.listjonas.glut.core.ViewTransform
import dev.listjonas.glut.data.ViewMode
import dev.listjonas.glut.engine.Phase
import dev.listjonas.glut.engine.Zoom
import dev.listjonas.glut.source.SourceKind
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
import dev.listjonas.glut.ui.SegmentRow
import dev.listjonas.glut.ui.SliderRow
import dev.listjonas.glut.ui.ThermalPreview
import kotlinx.coroutines.delay
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.round
import dev.listjonas.glut.core.Alignment as Al

/** The alignment being edited. The offset follows the stored parallax until the user moves the picture. */
@Stable
private class Draft(stored: Al?, start: Float) {
    /** Only points the user has saved; the built-in default is not a measurement. */
    var base by mutableStateOf(stored ?: Al(points = emptyList()))
    var scale by mutableFloatStateOf(base.scale)
    var rotation by mutableFloatStateOf(base.rotation)
    var distance by mutableFloatStateOf(start.coerceIn(0.25f, 5f))
    var x by mutableFloatStateOf(base.offset(distance).first)
    var y by mutableFloatStateOf(base.offset(distance).second)
    var dirty by mutableStateOf(false)
    private var moved by mutableStateOf(false)

    val current get() = Al(scale, rotation, listOf(AlignPoint(distance, x, y)))

    fun at(d: Float) {
        distance = d
        if (!moved) { val o = base.offset(d); x = o.first; y = o.second }
    }

    /** `dx`, `dy` in pixels on the screen; `w`, `h` the size of the picture there. */
    fun move(dx: Float, dy: Float, w: Float, h: Float, t: ViewTransform, extra: Int) {
        val ux = if (t.mirrorH) -dx else dx
        val uy = if (t.mirrorV) -dy else dy
        // The pictures are aligned upright; what the user has turned on top has to be undone.
        val sx = when (extra) { 1 -> uy; 2 -> -ux; 3 -> -uy; else -> ux }
        val sy = when (extra) { 1 -> -ux; 2 -> -uy; 3 -> ux; else -> uy }
        val width = if (extra % 2 != 0) h else w
        x = (x + sx / width).coerceIn(-0.5f, 0.5f)
        y = (y + sy / width).coerceIn(-0.5f, 0.5f)
        moved = true; dirty = true
    }

    fun zoom(f: Float) { scale = (scale * f).coerceIn(0.5f, 2f); dirty = true }

    fun rotate(deg: Float, t: ViewTransform) { rotation = (rotation + if (t.mirrorH != t.mirrorV) -deg else deg).coerceIn(-15f, 15f); dirty = true }

    fun saved(): Al {
        base = base.copy(scale = scale, rotation = rotation).withPoint(AlignPoint(distance, x, y))
        dirty = false; moved = false
        return base
    }

    fun reset() {
        base = Al(points = emptyList())
        scale = 1f; rotation = 0f; x = 0f; y = 0f; dirty = false; moved = false
    }
}

@Composable
fun AlignmentScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val s by graph.settings.state.collectAsStateWithLifecycle()
    val source by graph.sources.state.collectAsStateWithLifecycle()
    val info by graph.camera.info.collectAsStateWithLifecycle()
    val cam = rememberCam()
    val permission = rememberPermission(Manifest.permission.CAMERA) { graph.permissionTick.value++ }
    // Drafts survive turning the phone, which has an alignment of its own.
    val drafts = remember { nav.keep(Route.Alignment) { HashMap<String, Draft>() } }
    var dirty by remember { mutableStateOf(drafts.values.any { it.dirty }) }
    var leaving by remember { mutableStateOf(false) }
    fun leave() { if (drafts.values.any { it.dirty }) leaving = true else nav.back() }
    BackHandler(dirty) { leave() }

    ScreenFrame(stringResource(R.string.calib_alignment), ::leave) { p ->
        val demo = source.kind == SourceKind.DEMO
        val i = info
        when {
            !cam.live -> ScreenColumn(p) { Text(stringResource(R.string.calib_align_intro)); NoSource(cam.kind) }
            !demo && !permission.granted -> ScreenColumn(p) {
                Text(stringResource(R.string.calib_align_intro))
                Notice(stringResource(if (permission.blocked) R.string.calib_camera_blocked else R.string.calib_camera_why), title = stringResource(R.string.calib_camera_title)) {
                    TextButton(permission.ask) { Text(stringResource(if (permission.blocked) R.string.calib_open_settings else R.string.calib_camera_allow)) }
                }
            }
            i == null -> ScreenColumn(p) { Opening(demo) }
            else -> {
                // Read again after rotation: the live screen reports the display rotation.
                val config = LocalConfiguration.current
                var turn by remember { mutableStateOf(0) }
                LaunchedEffect(config) { delay(250); turn++ }
                val key = remember(s, i, config, turn) { graph.view.alignmentKey(s, i) }
                val draft = drafts.getOrPut(key) { Draft(s.alignment[key], s.fusionDistance) }
                SideEffect { dirty = drafts.values.any { it.dirty } }
                val scene = remember(s, i, config, turn, draft.scale, draft.rotation, draft.x, draft.y, draft.distance) {
                    graph.view.build(s.copy(viewMode = ViewMode.FUSION, fusionDistance = draft.distance), i, Zoom(), draft.current).copy(alignView = true)
                }
                SideEffect { graph.gl.requestRender() }
                val extra = graph.view.extra(s)
                val picture = @Composable { m: Modifier, max: Dp ->
                    val label = stringResource(R.string.calib_align_picture)
                    val t by rememberUpdatedState(scene.transform)
                    val d by rememberUpdatedState(draft)
                    val k by rememberUpdatedState(extra)
                    Box(m, contentAlignment = Alignment.Center) {
                        Box(
                            Modifier.heightIn(max = max).aspectRatio(scene.transform.aspect).clip(MaterialTheme.shapes.large).background(Color.Black)
                                .pointerInput(Unit) {
                                    detectTransformGestures { _, pan: Offset, zoom, turned ->
                                        if (pan != Offset.Zero) d.move(pan.x, pan.y, size.width.toFloat(), size.height.toFloat(), t, k)
                                        if (zoom != 1f) d.zoom(zoom)
                                        if (turned != 0f) d.rotate(turned, t)
                                    }
                                },
                        ) { ThermalPreview(graph.gl, { scene }, Modifier.fillMaxSize().semantics { contentDescription = label }) }
                    }
                }
                val save = {
                    val a = draft.saved()
                    dirty = drafts.values.any { it.dirty }
                    graph.settings.update { it.copy(alignment = it.alignment + (key to a), fusionDistance = draft.distance) }
                }
                val reset = { draft.reset(); graph.settings.update { it.copy(alignment = it.alignment - key) } }
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    // The picture never scrolls, otherwise dragging it would scroll the page.
                    if (maxWidth > maxHeight && maxWidth >= 600.dp) {
                        val ld = LocalLayoutDirection.current
                        val v = PaddingValues(top = p.calculateTopPadding(), bottom = p.calculateBottomPadding())
                        Row(Modifier.fillMaxSize().padding(start = p.calculateStartPadding(ld), end = p.calculateEndPadding(ld))) {
                            picture(Modifier.weight(1.1f).padding(v).padding(16.dp).fillMaxSize(), 1200.dp)
                            Box(Modifier.weight(1f)) { ScreenColumn(v) { Controls(draft, scene.transform, extra, demo, save, reset) } }
                        }
                    } else {
                        val max = maxHeight * 0.42f
                        Column(Modifier.fillMaxSize().padding(p)) {
                            picture(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), max)
                            Box(Modifier.weight(1f)) { ScreenColumn(PaddingValues()) { Controls(draft, scene.transform, extra, demo, save, reset) } }
                        }
                    }
                }
            }
        }
    }
    if (leaving) ConfirmDialog(stringResource(R.string.calib_align_leave), stringResource(R.string.calib_align_leave_text), stringResource(R.string.calib_discard), { leaving = false }, destructive = true) { nav.back() }
}

@Composable
private fun Opening(demo: Boolean) {
    val graph = LocalGraph.current
    val s by graph.settings.state.collectAsStateWithLifecycle()
    var attempt by remember { mutableStateOf(0) }
    val failed by graph.camera.failed.collectAsStateWithLifecycle()
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(attempt, s.frontCamera) { late = false; delay(4000); late = true }
    if (!late && !failed) Text(stringResource(R.string.calib_camera_opening), color = MaterialTheme.colorScheme.onSurfaceVariant)
    else {
        Notice(stringResource(R.string.calib_camera_failed), warning = true) {
            TextButton({ graph.camera.close(); graph.permissionTick.value++; attempt++ }) { Text(stringResource(R.string.calib_retry)) }
        }
        if (!demo) Section { Lens() }
    }
}

@Composable
private fun Lens() {
    val graph = LocalGraph.current
    val s by graph.settings.state.collectAsStateWithLifecycle()
    SegmentRow(
        stringResource(R.string.calib_lens), listOf(false to stringResource(R.string.calib_lens_back), true to stringResource(R.string.calib_lens_front)), s.frontCamera,
        { v -> graph.settings.update { it.copy(frontCamera = v) } }, stringResource(R.string.calib_lens_text),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Controls(d: Draft, t: ViewTransform, extra: Int, demo: Boolean, onSave: () -> Unit, onReset: () -> Unit) {
    // One step is a quarter of a percent of the picture width.
    fun nudge(x: Float, y: Float) = d.move(x, y, 400f, 400f / t.aspect, t, extra)
    Text(stringResource(R.string.calib_align_help), color = MaterialTheme.colorScheme.onSurfaceVariant)
    Section(stringResource(R.string.calib_distance_title), stringResource(R.string.calib_distance_footer)) {
        // Logarithmic, because parallax changes mostly close to the camera.
        val label = stringResource(R.string.settings_distance)
        SliderRow(label, ln(d.distance), ln(0.25f)..ln(5f), { d.at(round(exp(it) * 20) / 20f) }, Format.number(d.distance, 2) + "\u202Fm", support = stringResource(R.string.calib_distance_text))
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onSave, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = d.dirty) { Text(stringResource(R.string.calib_align_save, Format.number(d.distance, 2) + "\u202Fm")) }
            val points = d.base.points.map { it.distance }.sorted().map { Format.number(it, 2) + "\u202Fm" }
            Text(
                when (points.size) { 0 -> stringResource(R.string.calib_points_none); 1 -> stringResource(R.string.calib_points_one, points[0]); else -> stringResource(R.string.calib_points_two, points[0], points[1]) },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    Section(stringResource(R.string.calib_fine)) {
        Fine(stringResource(R.string.calib_move), "${percent(d.x)} / ${percent(d.y)}") {
            Tap(Icons.Rounded.KeyboardArrowLeft, R.string.calib_move_left) { nudge(-1f, 0f) }
            Tap(Icons.Rounded.KeyboardArrowUp, R.string.calib_move_up) { nudge(0f, -1f) }
            Tap(Icons.Rounded.KeyboardArrowDown, R.string.calib_move_down) { nudge(0f, 1f) }
            Tap(Icons.Rounded.KeyboardArrowRight, R.string.calib_move_right) { nudge(1f, 0f) }
        }
        RowDivider()
        Fine(stringResource(R.string.calib_size), Format.number(d.scale * 100, 1) + "\u202F%") {
            Tap(Icons.Rounded.Remove, R.string.calib_smaller) { d.zoom(1 / 1.005f) }
            Tap(Icons.Rounded.Add, R.string.calib_larger) { d.zoom(1.005f) }
        }
        RowDivider()
        Fine(stringResource(R.string.calib_rotation), Format.number(d.rotation, 2) + "°") {
            Tap(Icons.Rounded.RotateLeft, R.string.calib_rotate_left) { d.rotate(-0.25f, t) }
            Tap(Icons.Rounded.RotateRight, R.string.calib_rotate_right) { d.rotate(0.25f, t) }
        }
    }
    if (!demo) Section { Lens() }
    var ask by remember { mutableStateOf(false) }
    Section(footer = stringResource(R.string.calib_align_reset_footer)) { NavRow(stringResource(R.string.calib_align_reset), { ask = true }, chevron = false) }
    if (ask) ConfirmDialog(stringResource(R.string.calib_align_reset), stringResource(R.string.calib_align_reset_text), stringResource(R.string.reset), { ask = false }, destructive = true, onConfirm = onReset)
}

private fun percent(v: Float) = Format.number(v * 100, 2) + "\u202F%"

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Fine(title: String, value: String, buttons: @Composable () -> Unit) = FlowRow(
    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.padding(end = 12.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(value, style = MaterialTheme.typography.bodyMedium.tabular, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { buttons() }
}

@Composable
private fun Tap(icon: ImageVector, label: Int, onClick: () -> Unit) = FilledTonalIconButton(onClick, Modifier.heightIn(min = 48.dp)) { Icon(icon, stringResource(label)) }
