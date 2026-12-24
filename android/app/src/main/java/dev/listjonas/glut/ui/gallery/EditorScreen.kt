package dev.listjonas.glut.ui.gallery

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.R
import dev.listjonas.glut.core.Affine
import dev.listjonas.glut.core.GlutCapture
import dev.listjonas.glut.core.GlutMeta
import dev.listjonas.glut.core.Tool
import dev.listjonas.glut.core.ToolReading
import dev.listjonas.glut.core.ToolType
import dev.listjonas.glut.data.CaptureItem
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.data.TempUnit
import dev.listjonas.glut.data.ViewMode
import dev.listjonas.glut.engine.Live
import dev.listjonas.glut.media.ExportFormat
import dev.listjonas.glut.media.Exporter
import dev.listjonas.glut.media.Marks
import dev.listjonas.glut.media.OverlayOptions
import dev.listjonas.glut.media.OverlayPainter
import dev.listjonas.glut.media.Picture
import dev.listjonas.glut.media.Shown
import dev.listjonas.glut.media.StillRenderer
import dev.listjonas.glut.media.createdDate
import dev.listjonas.glut.media.sane
import dev.listjonas.glut.media.thermalRect
import dev.listjonas.glut.source.FileSource
import dev.listjonas.glut.ui.BaseRow
import dev.listjonas.glut.ui.ConfirmDialog
import dev.listjonas.glut.ui.Format
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.Route
import dev.listjonas.glut.ui.RowDivider
import dev.listjonas.glut.ui.ScreenFrame
import dev.listjonas.glut.ui.Sheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** An opened picture and everything the user has changed since it was saved. */
@Stable
internal class EditorModel(item: CaptureItem, val capture: GlutCapture, s: Settings, draft: GlutMeta? = null) {
    var item by mutableStateOf(item)
        private set
    private var saved by mutableStateOf(capture.meta.sane())
    var meta by mutableStateOf(draft?.sane() ?: saved)
    /** The picture as it was saved last. */
    var preview = capture.preview
        private set
    var restored = draft != null
    var selected by mutableStateOf<String?>(null)
    var marks by mutableStateOf(Marks(s))
    var overlay by mutableStateOf(true)
    var shown by mutableStateOf<Shown?>(null)
    var failed by mutableStateOf(false)
    var tab by mutableStateOf(EditorTab.VALUES)
    val zoom = ZoomState()
    /** Size of the picture view in pixels. */
    var view = Size.Zero
    val hasVisible = capture.visible != null
    val dirty get() = meta != saved
    val picture get() = Picture(item.id, item.timeMs, capture, meta)

    fun edit(f: (GlutMeta) -> GlutMeta) { meta = f(meta) }
    fun tool(id: String, f: (Tool) -> Tool) = edit { m -> m.copy(tools = m.tools.map { if (it.id == id) f(it) else it }) }
    fun saved(m: GlutMeta, i: CaptureItem, p: ByteArray) { saved = m; item = i; preview = p }
    fun revert() { meta = saved }
    /** Only words have changed, so the saved picture still fits. */
    val sameLook get() = preview.isNotEmpty() && meta.copy(title = "", notes = "") == saved.copy(title = "", notes = "")

    /** A new tool in the middle of what is visible at the moment. */
    fun add(type: ToolType, view: Size) {
        var x = 0.5f
        var y = 0.5f
        var k = 1f
        shown?.let { s ->
            if (zoom.scale > 1.05f && view.width > 0f) {
                val p = sensorPoint(Offset(view.width / 2, view.height / 2), view, s)
                if (p != null) { x = p.x.coerceIn(0.05f, 0.95f); y = p.y.coerceIn(0.05f, 0.95f); k = 1f / zoom.scale }
            }
        }
        val dx = 0.16f * k
        val dy = 0.16f * k
        // Further tools of the same kind must not cover the first one exactly.
        val n = meta.tools.count { it.type == type } % 5 * 0.04f * k
        fun p(a: Float, b: Float) = listOf((x + a + n).coerceIn(0f, 1f), (y + b + n).coerceIn(0f, 1f))
        val points = when (type) {
            ToolType.SPOT -> listOf(p(0f, 0f))
            ToolType.LINE -> listOf(p(-dx, 0f), p(dx, 0f))
            ToolType.RECT, ToolType.ELLIPSE -> listOf(p(-dx, -dy), p(dx, dy))
            ToolType.POLYGON -> listOf(p(0f, -dy), p(dx, -dy * 0.2f), p(dx * 0.6f, dy), p(-dx * 0.6f, dy), p(-dx, -dy * 0.2f))
        }
        val t = Tool(UUID.randomUUID().toString().take(8), type, points)
        edit { it.copy(tools = it.tools + t) }
        selected = t.id
    }

    /** View position → sensor coordinates (0–1), null when the thermal picture is not shown. */
    fun sensorPoint(at: Offset, view: Size, s: Shown): Offset? {
        val r = thermalRect(s.scene, zoom.rect(view, s.scene.aspect)) ?: return null
        val x = (at.x - r.left) / r.width()
        val y = (at.y - r.top) / r.height()
        val a = s.scene.transform.sensorToDisplay.inverse()
        return Offset(a.x(x, y), a.y(x, y))
    }
}

@Composable
fun EditorScreen(id: String) {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    var model by remember(id) { mutableStateOf(nav.kept<EditorModel>(Route.Editor(id))) }
    var missing by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) {
        if (model != null) return@LaunchedEffect
        try {
            val item = graph.captures.find(id)?.takeIf { !it.video }
            if (item == null) missing = true else {
                val c = graph.captures.load(item)
                val draft = graph.captures.draft(item)
                val m = withContext(Dispatchers.Default) { EditorModel(item, c, graph.settings.value, draft) }
                model = nav.keep(Route.Editor(id)) { m }
            }
        } catch (e: CancellationException) { throw e
        } catch (_: Exception) { missing = true
        } catch (_: OutOfMemoryError) { missing = true }
    }
    val m = model
    if (m != null) Editor(m) else ScreenFrame("", nav::back) { padding ->
        if (missing) Message(Icons.Rounded.BrokenImage, stringResource(R.string.gallery_unreadable), stringResource(R.string.gallery_unreadable_hint), Modifier.padding(padding)) {
            Button(nav::back) { Text(stringResource(R.string.back)) }
        }
    }
}

@Composable
private fun Editor(m: EditorModel) {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val s by graph.settings.state.collectAsStateWithLifecycle()
    val actions = rememberActions()
    var menu by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    /** What to do once unsaved changes are settled. */
    var leaving by remember { mutableStateOf<(() -> Unit)?>(null) }

    // Kept on storage as well: Android may end the app while it is in the background.
    LaunchedEffect(m) {
        if (m.restored) { m.restored = false; actions.say(R.string.gallery_restored) }
        snapshotFlow { if (m.dirty) m.item to m.meta else null }.collectLatest { d ->
            if (d == null) graph.captures.clearDraft(m.item.id) else { delay(400); graph.captures.saveDraft(d.first, d.second) }
        }
    }

    LaunchedEffect(m) {
        val renderer = StillRenderer(m.capture)
        try {
            snapshotFlow { m.meta.copy(title = "", notes = "") }.conflate().collect { meta ->
                try {
                    m.shown = renderer.render(meta, graph.settings.value, 1280, reuse = true)
                    m.failed = false
                } catch (e: CancellationException) { throw e
                } catch (e: Exception) { graph.diag.log("editor: $e"); m.failed = true
                } catch (e: OutOfMemoryError) { graph.diag.log("editor: $e"); m.failed = true }
            }
        } finally { renderer.close() }
    }

    fun save(copy: Boolean, then: () -> Unit = {}) = actions.run(R.string.gallery_save_failed) {
        val p = m.picture
        withContext(NonCancellable) {
            val preview = if (m.sameLook) m.preview else Exporter(context, s).preview(p, m.marks)
            val id = if (copy) withContext(Dispatchers.IO) { graph.captures.newId() } else p.id
            graph.captures.save(id, GlutCapture(p.meta, m.capture.thermal, preview, m.capture.visible))
            m.saved(p.meta, graph.captures.find(id) ?: throw java.io.IOException("not saved"), preview)
            if (copy) graph.captures.clearDraft(p.id)
        }
        actions.say(if (copy) R.string.gallery_copy_saved else R.string.gallery_saved)
        then()
    }
    fun leave(then: () -> Unit) { if (m.dirty) leaving = then else then() }
    fun export(f: ExportFormat, share: Boolean) {
        exporting = false
        val go = {
            actions.run(R.string.gallery_export_failed) {
                val file = Exporter(context, s).create(m.picture, f, m.overlay, m.marks)
                when {
                    share -> Exporter.share(context, listOf(file to file.name), f.mime)
                    f.picture -> actions.toLibrary(graph.captures, file, file.name, f.mime)
                    else -> actions.saveAs(file, f.mime)
                }
            }
        }
        if (f.picture && !share) actions.withLibrary(go) else go()
    }

    BackHandler(m.dirty && !actions.busy) { leaving = nav::back }

    ActionsHost(actions) {
        ScreenFrame(
            m.meta.title.ifBlank { Exporter.dateTime(m.meta.createdDate(m.item.timeMs)) }, { leave(nav::back) },
            actions = {
                Box {
                    IconButton({ saving = true }) { Icon(Icons.Rounded.Save, stringResource(R.string.save)) }
                    DropdownMenu(saving, { saving = false }) {
                        DropdownMenuItem({ Text(stringResource(R.string.gallery_overwrite)) }, { saving = false; save(false) }, enabled = m.dirty)
                        DropdownMenuItem({ Text(stringResource(R.string.gallery_save_copy)) }, { saving = false; save(true) })
                    }
                }
                IconButton({ exporting = true }) { Icon(Icons.Rounded.Share, stringResource(R.string.gallery_export)) }
                Box {
                    IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.gallery_more)) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text(stringResource(R.string.gallery_open_live)) }, {
                            menu = false
                            leave {
                                val name = m.meta.title.ifBlank { Exporter.dateTime(m.meta.createdDate(m.item.timeMs)) }
                                graph.sources.openFile(FileSource(name, "", m.capture.thermal, m.meta.gain == "low"))
                                nav.home()
                            }
                        })
                        DropdownMenuItem({ Text(stringResource(R.string.gallery_info)) }, { menu = false; info = true })
                        DropdownMenuItem({ Text(stringResource(R.string.delete)) }, { menu = false; deleting = true })
                    }
                }
            },
        ) { padding ->
            BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
                val w = maxWidth
                val h = maxHeight
                if (w > h && w >= 560.dp || w >= 840.dp) Row(Modifier.fillMaxSize()) {
                    PictureView(m, s.unit, Modifier.weight(1f).fillMaxHeight())
                    EditorPanel(m, s, actions, Modifier.width((w * 0.42f).coerceIn(300.dp, 420.dp)).fillMaxHeight())
                } else Column(Modifier.fillMaxSize()) {
                    PictureView(m, s.unit, Modifier.fillMaxWidth().height(pictureHeight(m, w.value, h.value).dp))
                    EditorPanel(m, s, actions, Modifier.fillMaxWidth().weight(1f))
                }
            }
        }
    }

    if (exporting) ExportSheet(m.overlay, { m.overlay = it }, { exporting = false }, ::export)
    if (info) InfoSheet(m) { info = false }
    if (deleting) ConfirmDialog(
        stringResource(R.string.gallery_delete_one), stringResource(R.string.gallery_delete_text), stringResource(R.string.delete), { deleting = false }, destructive = true,
    ) { actions.run(R.string.gallery_delete_failed) { graph.captures.delete(listOf(m.item)); nav.back() } }
    leaving?.let { next ->
        AlertDialog(
            onDismissRequest = { leaving = null }, title = { Text(stringResource(R.string.gallery_unsaved)) }, text = { Text(stringResource(R.string.gallery_unsaved_text)) },
            confirmButton = { TextButton({ leaving = null; save(false, next) }) { Text(stringResource(R.string.save)) } },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({ leaving = null }) { Text(stringResource(R.string.cancel)) }
                    TextButton({ leaving = null; m.revert(); graph.scope.launch { graph.captures.clearDraft(m.item.id) }; next() }) { Text(stringResource(R.string.gallery_discard), color = MaterialTheme.colorScheme.error) }
                }
            },
        )
    }
}

/** As high as the picture needs, but leaves room for the controls. */
private fun pictureHeight(m: EditorModel, w: Float, h: Float): Float {
    val aspect = m.shown?.scene?.aspect ?: if (m.meta.rotation % 180 == 0) 4 / 3f else 3 / 4f
    return min(w / aspect, h * 0.5f)
}

/** The picture with its measurements. Everything that moves is read while drawing. */
@Composable
private fun PictureView(m: EditorModel, unit: TempUnit, modifier: Modifier) {
    val density = LocalDensity.current
    val painter = remember(density) { OverlayPainter(density.density * density.fontScale.coerceIn(1f, 1.4f)) }
    val image = remember { android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG) }
    val live = m.shown?.live
    val label = if (live == null) stringResource(R.string.gallery_picture) else stringResource(
        R.string.gallery_picture_label, Format.temp(live.centre, unit), Format.temp(live.hot, unit), Format.temp(live.cold, unit),
    )
    val touch = with(density) { 28.dp.toPx() }
    Box(modifier.background(Color.Black).clipToBounds()) {
        Canvas(
            Modifier.fillMaxSize().onSizeChanged { m.view = it.toSize() }.semantics { contentDescription = label; role = Role.Image }.pointerInput(m) {
                pictureGestures(
                    m.zoom, { m.shown?.scene?.aspect ?: (4 / 3f) },
                    grab = { grab(m, it, size.toSize(), touch) },
                    tap = { at ->
                        val hit = if (m.overlay) hit(m, at, size.toSize(), touch) else null
                        val had = m.selected != null
                        m.selected = hit
                        if (hit != null) m.tab = EditorTab.TOOLS
                        hit != null || had
                    },
                )
            },
        ) {
            val shown = m.shown ?: return@Canvas
            val whole = m.zoom.rect(size, shown.scene.aspect)
            drawIntoCanvas { canvas ->
                val c = canvas.nativeCanvas
                c.drawBitmap(shown.bitmap, null, whole, image)
                if (!m.overlay || shown.scene.mode == ViewMode.VISIBLE) return@drawIntoCanvas
                val part = thermalRect(shown.scene, whole) ?: return@drawIntoCanvas
                // Labels keep to the part that is on screen, so the zoom goes into the mapping instead of the rectangle.
                val view = android.graphics.RectF(max(part.left, 0f), max(part.top, 0f), min(part.right, size.width), min(part.bottom, size.height))
                if (view.width() < 1f || view.height() < 1f) return@drawIntoCanvas
                val map = Affine.translate((part.left - view.left) / view.width(), (part.top - view.top) / view.height()) *
                    Affine.scale(part.width() / view.width(), part.height() / view.height()) * shown.scene.transform.sensorToDisplay
                val o = OverlayOptions(unit, m.marks.centre, m.marks.hot, m.marks.cold, m.meta.tools, m.selected)
                painter.draw(c, view, map, shown.live.withTools(m.meta.tools), o)
            }
        }
        if (m.failed) Text(stringResource(R.string.gallery_render_failed), Modifier.align(Alignment.Center).padding(24.dp), color = Color.White)
        else if (m.shown == null) Progress(Modifier.align(Alignment.Center))
        if (m.shown != null) IconButton(
            { m.overlay = !m.overlay }, Modifier.align(Alignment.TopEnd).padding(4.dp),
            colors = IconButtonDefaults.iconButtonColors(containerColor = Color.Black.copy(alpha = 0.5f), contentColor = Color.White),
        ) { Icon(if (m.overlay) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff, stringResource(if (m.overlay) R.string.gallery_overlay_hide else R.string.gallery_overlay_show)) }
    }
}

/** Tools follow the finger at once; their values arrive with the next evaluation. */
private fun Live.withTools(now: List<Tool>): Live {
    if (now.size == tools.size && now.indices.all { now[it] == tools[it].tool }) return this
    val list = now.map { t ->
        val old = tools.firstOrNull { it.tool.id == t.id }
        when {
            old == null -> ToolReading(t, Float.NaN, Float.NaN, Float.NaN, -1, -1)
            old.tool.points == t.points -> old.copy(tool = t)
            else -> old.copy(tool = t, minIndex = -1, maxIndex = -1)
        }
    }
    return Live(centre, hot, hotIndex, cold, coldIndex, average, lo, hi, highGain, list, delta, alarmHigh, alarmLow, fps, histogram, profile, prefix)
}

/** Points of a tool in the view. */
private fun EditorModel.onScreen(t: Tool, view: Size, s: Shown): List<Offset>? {
    val r = thermalRect(s.scene, zoom.rect(view, s.scene.aspect)) ?: return null
    val a = s.scene.transform.sensorToDisplay
    return t.points.map { Offset(r.left + r.width() * a.x(it[0], it[1]), r.top + r.height() * a.y(it[0], it[1])) }
}

private fun segment(p: Offset, a: Offset, b: Offset): Float {
    val d = b - a
    val l = d.x * d.x + d.y * d.y
    val k = if (l == 0f) 0f else (((p.x - a.x) * d.x + (p.y - a.y) * d.y) / l).coerceIn(0f, 1f)
    return hypot(p.x - a.x - d.x * k, p.y - a.y - d.y * k)
}

/** Distance of a view point to a tool; 0 inside of an area. */
private fun distance(t: Tool, q: List<Offset>, p: Offset): Float = when (t.type) {
    ToolType.SPOT -> (q[0] - p).getDistance()
    ToolType.LINE -> segment(p, q[0], q[1])
    ToolType.RECT, ToolType.ELLIPSE -> hypot(
        max(0f, max(min(q[0].x, q[1].x) - p.x, p.x - max(q[0].x, q[1].x))), max(0f, max(min(q[0].y, q[1].y) - p.y, p.y - max(q[0].y, q[1].y))),
    )
    ToolType.POLYGON -> {
        var inside = false
        var near = Float.MAX_VALUE
        var j = q.size - 1
        for (i in q.indices) {
            if ((q[i].y > p.y) != (q[j].y > p.y) && p.x < (q[j].x - q[i].x) * (p.y - q[i].y) / (q[j].y - q[i].y) + q[i].x) inside = !inside
            near = min(near, segment(p, q[j], q[i]))
            j = i
        }
        if (inside) 0f else near
    }
}

/** Topmost tool at a point: spots before lines before areas, small areas before large ones. */
private fun hit(m: EditorModel, at: Offset, view: Size, touch: Float): String? {
    val s = m.shown ?: return null
    return m.meta.tools.mapNotNull { t ->
        val q = m.onScreen(t, view, s) ?: return null
        val d = distance(t, q, at)
        if (d > touch) null else {
            val area = (q.maxOf { it.x } - q.minOf { it.x }) * (q.maxOf { it.y } - q.minOf { it.y })
            Triple(t.id, when (t.type) { ToolType.SPOT -> 0; ToolType.LINE -> 1; else -> 2 }, if (t.type.ordinal < 2) d else area)
        }
    }.minWithOrNull(compareBy<Triple<String, Int, Float>>({ it.second }, { it.third }))?.first
}

/** What a drag from this point moves: a corner of the selected tool, a whole tool or (null) the picture. */
private fun grab(m: EditorModel, at: Offset, view: Size, touch: Float): ((Offset) -> Unit)? {
    val s = m.shown ?: return null
    if (!m.overlay || s.scene.mode == ViewMode.VISIBLE) return null
    val tools = m.meta.tools
    val r = thermalRect(s.scene, m.zoom.rect(view, s.scene.aspect)) ?: return null
    val back = s.scene.transform.sensorToDisplay.inverse()
    // direction only: the difference of two mapped points
    fun way(o: Offset): Offset {
        val x = o.x / r.width()
        val y = o.y / r.height()
        return Offset(back.a * x + back.c * y, back.b * x + back.d * y)
    }
    val selected = tools.firstOrNull { it.id == m.selected }
    if (selected != null && selected.type != ToolType.SPOT) {
        val q = m.onScreen(selected, view, s).orEmpty()
        val i = q.indices.minByOrNull { (q[it] - at).getDistance() } ?: -1
        if (i >= 0 && (q[i] - at).getDistance() < touch) return { o -> val d = way(o); m.tool(selected.id) { it.withPoint(i, selected.x(i) + d.x, selected.y(i) + d.y) } }
    }
    val own = selected?.takeIf { t -> m.onScreen(t, view, s)?.let { distance(t, it, at) < touch } == true }
    val t = own ?: hit(m, at, view, touch)?.let { h -> tools.firstOrNull { it.id == h } } ?: return null
    // In an enlarged picture an area would otherwise make panning impossible.
    if (own == null && t.type != ToolType.SPOT && m.zoom.scale > 1.05f) return null
    return { o ->
        m.selected = t.id
        val d = way(o)
        val moved = t.moved(d.x, d.y)
        m.tool(t.id) { it.copy(points = moved.points) }
    }
}

@Composable
private fun InfoSheet(m: EditorModel, onDismiss: () -> Unit) = Sheet(stringResource(R.string.gallery_info), onDismiss, expanded = true) {
    val none = "—"
    val meta = m.meta
    val rows = listOf(
        R.string.gallery_date to Exporter.dateTime(meta.createdDate(m.item.timeMs)),
        R.string.gallery_device to meta.device.ifBlank { none },
        R.string.gallery_gain to stringResource(if (meta.gain == "low") R.string.gallery_gain_low else R.string.gallery_gain_high),
        R.string.gallery_resolution to "${meta.width} × ${meta.height}",
        R.string.gallery_visible_picture to stringResource(if (m.hasVisible) R.string.gallery_yes else R.string.gallery_no),
        R.string.gallery_app to meta.app.ifBlank { none },
        R.string.gallery_file to "Glut-${m.item.id}.glut",
    )
    rows.forEachIndexed { i, (k, v) -> if (i > 0) RowDivider(); BaseRow(v, support = stringResource(k)) }
}
