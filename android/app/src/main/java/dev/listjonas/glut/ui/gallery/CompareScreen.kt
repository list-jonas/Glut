package dev.listjonas.glut.ui.gallery

import android.graphics.Paint
import android.graphics.RectF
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.R
import dev.listjonas.glut.core.Affine
import dev.listjonas.glut.core.GlutCapture
import dev.listjonas.glut.core.GlutMeta
import dev.listjonas.glut.data.CaptureItem
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.data.TempUnit
import dev.listjonas.glut.data.ViewMode
import dev.listjonas.glut.engine.Live
import dev.listjonas.glut.media.Exporter
import dev.listjonas.glut.media.Marks
import dev.listjonas.glut.media.OverlayOptions
import dev.listjonas.glut.media.OverlayPainter
import dev.listjonas.glut.media.Shown
import dev.listjonas.glut.media.StillRenderer
import dev.listjonas.glut.media.createdDate
import dev.listjonas.glut.media.paint
import dev.listjonas.glut.media.sane
import dev.listjonas.glut.ui.Format
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.PillShape
import dev.listjonas.glut.ui.RowDivider
import dev.listjonas.glut.ui.ScreenFrame
import dev.listjonas.glut.ui.Section
import dev.listjonas.glut.ui.Segments
import dev.listjonas.glut.ui.SwitchRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** One of the two pictures. */
@Stable
private class Side(val item: CaptureItem, val capture: GlutCapture) {
    val meta = capture.meta.sane()
    val date = Exporter.dateTime(meta.createdDate(item.timeMs))
    val title = meta.title.ifBlank { date }
    var shown by mutableStateOf<Shown?>(null)
}

@Stable
private class CompareModel(first: Side, second: Side, s: Settings) {
    var a by mutableStateOf(first)
        private set
    var b by mutableStateOf(second)
        private set
    var common by mutableStateOf(true)
    var slider by mutableStateOf(false)
    var marks by mutableStateOf(true)
    var split by mutableFloatStateOf(0.5f)
    var failed by mutableStateOf(false)
    val markers = Marks(s)
    val zoom = ZoomState()

    fun swap() { val t = a; a = b; b = t }

    /** With a common range the same colour has to mean the same temperature, so the first picture also decides the palette. */
    fun metas(ra: GlutMeta.Range, rb: GlutMeta.Range): Pair<GlutMeta, GlutMeta> {
        if (!common) return a.meta to b.meta
        val r = GlutMeta.Range(min(ra.min, rb.min), max(ra.max, rb.max), false)
        val m = a.meta
        return m.copy(range = r) to b.meta.copy(range = r, palette = m.palette, paletteStops = m.paletteStops, inverted = m.inverted, isotherm = m.isotherm)
    }
}

/** Halves and insets make no sense next to another picture. */
private fun mode(m: GlutMeta) = ViewMode.of(m.viewMode).takeIf { it == ViewMode.FUSION || it == ViewMode.EDGES } ?: ViewMode.THERMAL

@Composable
fun CompareScreen(a: String, b: String) {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    var model by remember(a, b) { mutableStateOf<CompareModel?>(null) }
    var missing by remember(a, b) { mutableStateOf(false) }
    LaunchedEffect(a, b) {
        suspend fun side(id: String): Side? {
            val i = graph.captures.find(id)?.takeIf { !it.video } ?: return null
            val c = graph.captures.load(i)
            return withContext(Dispatchers.Default) { Side(i, c) }
        }
        try {
            val x = side(a)
            val y = side(b)
            if (x == null || y == null) missing = true else model = CompareModel(x, y, graph.settings.value)
        } catch (e: CancellationException) { throw e
        } catch (_: Exception) { missing = true
        } catch (_: OutOfMemoryError) { missing = true }
    }
    val m = model
    if (m != null) Compare(m) else ScreenFrame(stringResource(R.string.gallery_compare), nav::back) { padding ->
        if (missing) Message(Icons.Rounded.BrokenImage, stringResource(R.string.gallery_unreadable), stringResource(R.string.gallery_unreadable_hint), Modifier.padding(padding)) {
            Button(nav::back) { Text(stringResource(R.string.back)) }
        }
    }
}

@Composable
private fun Compare(m: CompareModel) {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val s by graph.settings.state.collectAsStateWithLifecycle()
    val actions = rememberActions()

    LaunchedEffect(m) {
        val renderers = HashMap<Side, StillRenderer>()
        fun of(x: Side) = renderers.getOrPut(x) { StillRenderer(x.capture) }
        try {
            snapshotFlow { Triple(m.a, m.b, m.common) }.conflate().collect { (a, b, _) ->
                try {
                    val set = graph.settings.value
                    // The own ranges are needed first to find the common one.
                    suspend fun own(x: Side) = of(x).render(x.meta, set, 960, mode(x.meta)).live.let { GlutMeta.Range(it.lo, it.hi) }
                    val (ma, mb) = if (m.common) m.metas(own(a), own(b)) else m.metas(a.meta.range, b.meta.range)
                    val x = of(a).render(ma, set, 960, mode(ma))
                    val y = of(b).render(mb, set, 960, mode(mb))
                    a.shown = x
                    b.shown = y
                    m.failed = false
                } catch (e: CancellationException) { throw e
                } catch (e: Exception) { graph.diag.log("compare: $e"); m.failed = true
                } catch (e: OutOfMemoryError) { graph.diag.log("compare: $e"); m.failed = true }
            }
        } finally { renderers.values.forEach { it.close() } }
    }

    val table = rows(m, s.unit)
    fun share() = actions.run(R.string.gallery_share_failed) {
        val file = withContext(Dispatchers.Default) {
            suspend fun picture(x: Side): android.graphics.Bitmap {
                val shown = checkNotNull(x.shown)
                val range = if (m.common) GlutMeta.Range(shown.live.lo, shown.live.hi, false) else x.meta.range
                val meta = (if (m.common) m.metas(range, range).let { (p, q) -> if (x === m.a) p else q } else x.meta)
                val r = StillRenderer(x.capture)
                try {
                    val out = r.render(meta, s, 1280, mode(meta))
                    if (m.marks) out.paint(m.markers, x.meta.tools, s.unit) else out.paint(Marks(false, false, false), emptyList(), s.unit)
                    return out.bitmap
                } finally { r.close() }
            }
            val b = Exporter.comparison(picture(m.a), picture(m.b), listOf(m.a.title to m.a.date, m.b.title to m.b.date), table)
            Exporter(context, s).picture(b, resources.getString(R.string.gallery_file_compare) + "-" + m.a.item.id)
        }
        Exporter.share(context, listOf(file to file.name), "image/jpeg")
    }

    ActionsHost(actions) {
        ScreenFrame(
            stringResource(R.string.gallery_compare), nav::back,
            actions = {
                IconButton(m::swap) { Icon(Icons.Rounded.SwapHoriz, stringResource(R.string.gallery_swap)) }
                IconButton(::share, enabled = m.a.shown != null && m.b.shown != null) { Icon(Icons.Rounded.Share, stringResource(R.string.share)) }
            },
        ) { padding ->
            BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
                val w = maxWidth
                val h = maxHeight
                if (w > h && w >= 560.dp || w >= 840.dp) Row(Modifier.fillMaxSize()) {
                    Pictures(m, s.unit, w.value * 0.6f > h.value, Modifier.weight(1f).fillMaxHeight())
                    Controls(m, table, Modifier.width((w * 0.4f).coerceIn(280.dp, 400.dp)).fillMaxHeight())
                } else Column(Modifier.fillMaxSize()) {
                    Pictures(m, s.unit, false, Modifier.fillMaxWidth().height(h * 0.56f))
                    Controls(m, table, Modifier.fillMaxWidth().weight(1f))
                }
            }
        }
    }
}

/** Header and one line each for centre, maximum, minimum and average: first, second, difference. */
@Composable
private fun rows(m: CompareModel, unit: TempUnit): List<List<String>> {
    val a = m.a.shown?.live
    val b = m.b.shown?.live
    fun row(name: String, x: Float?, y: Float?, px: String = "", py: String = ""): List<String> {
        val d = if (x == null || y == null || x.isNaN() || y.isNaN()) "—" else (if (y > x) "+" else if (y < x) "−" else "±") + Format.delta(abs(y - x), unit)
        return listOf(name, x?.let { Format.temp(it, unit, px) } ?: "—", y?.let { Format.temp(it, unit, py) } ?: "—", d)
    }
    return listOf(
        listOf("", stringResource(R.string.gallery_first), stringResource(R.string.gallery_second), stringResource(R.string.gallery_difference)),
        row(stringResource(R.string.gallery_centre), a?.centre, b?.centre, a?.prefix?.centre.orEmpty(), b?.prefix?.centre.orEmpty()), row(stringResource(R.string.gallery_max), a?.hot, b?.hot, a?.prefix?.hot.orEmpty(), b?.prefix?.hot.orEmpty()),
        row(stringResource(R.string.gallery_min), a?.cold, b?.cold, a?.prefix?.cold.orEmpty(), b?.prefix?.cold.orEmpty()), row(stringResource(R.string.gallery_avg), a?.average, b?.average),
    )
}

@Composable
private fun Controls(m: CompareModel, rows: List<List<String>>, modifier: Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Segments(listOf(false to stringResource(R.string.gallery_side_by_side), true to stringResource(R.string.gallery_slider)), m.slider, { m.slider = it; m.zoom.reset() })
        if (m.slider) {
            val label = stringResource(R.string.gallery_split_position)
            Slider(m.split, { m.split = it }, Modifier.padding(horizontal = 8.dp).semantics { contentDescription = label })
        }
        Section {
            rows.forEachIndexed { i, r -> if (i > 0) RowDivider(); TableRow(r, i == 0, Modifier) }
        }
        Section {
            SwitchRow(stringResource(R.string.gallery_common_range), m.common, { m.common = it }, stringResource(if (m.common) R.string.gallery_common_range_on else R.string.gallery_common_range_off))
            RowDivider()
            SwitchRow(stringResource(R.string.gallery_marks), m.marks, { m.marks = it })
        }
    }
}

@Composable
private fun Pictures(m: CompareModel, unit: TempUnit, across: Boolean, modifier: Modifier) {
    Box(modifier.background(Color.Black)) {
        if (m.slider) SplitPicture(m, unit, Modifier.fillMaxSize())
        else if (across) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Single(m, m.a, unit, Modifier.weight(1f).fillMaxHeight())
            Single(m, m.b, unit, Modifier.weight(1f).fillMaxHeight())
        } else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Single(m, m.a, unit, Modifier.weight(1f).fillMaxWidth())
            Single(m, m.b, unit, Modifier.weight(1f).fillMaxWidth())
        }
        if (m.failed) Text(stringResource(R.string.gallery_render_failed), Modifier.align(Alignment.Center).padding(24.dp), color = Color.White)
        else if (m.a.shown == null || m.b.shown == null) Progress(Modifier.align(Alignment.Center))
    }
}

@Composable
private fun rememberPainter(): PicturePainter {
    val d = LocalDensity.current
    return remember(d) { PicturePainter(d.density * d.fontScale.coerceIn(1f, 1.4f)) }
}

private class PicturePainter(u: Float) {
    private val painter = OverlayPainter(u)
    private val image = Paint(Paint.FILTER_BITMAP_FLAG)

    /** Draws a picture into the part `clip` of the view. */
    fun draw(d: DrawScope, m: CompareModel, x: Side, unit: TempUnit, clip: RectF) {
        val shown = x.shown ?: return
        val whole = m.zoom.rect(d.size, shown.scene.aspect)
        d.drawIntoCanvas { canvas ->
            val c = canvas.nativeCanvas
            c.save()
            c.clipRect(clip)
            c.drawBitmap(shown.bitmap, null, whole, image)
            val view = RectF(max(whole.left, clip.left), max(whole.top, clip.top), min(whole.right, clip.right), min(whole.bottom, clip.bottom))
            if (m.marks && view.width() > 1f && view.height() > 1f) {
                val map = Affine.translate((whole.left - view.left) / view.width(), (whole.top - view.top) / view.height()) *
                    Affine.scale(whole.width() / view.width(), whole.height() / view.height()) * shown.scene.transform.sensorToDisplay
                val live: Live = shown.live
                painter.draw(c, view, map, live, OverlayOptions(unit, m.markers.centre, m.markers.hot, m.markers.cold, x.meta.tools))
            }
            c.restore()
        }
    }
}

@Composable
private fun describe(x: Side, unit: TempUnit): String {
    val l = x.shown?.live ?: return x.title
    return x.title + ". " + stringResource(R.string.gallery_picture_label, Format.temp(l.centre, unit), Format.temp(l.hot, unit), Format.temp(l.cold, unit))
}

@Composable
private fun Single(m: CompareModel, x: Side, unit: TempUnit, modifier: Modifier) {
    val painter = rememberPainter()
    val label = describe(x, unit)
    Box(modifier.clipToBounds()) {
        Canvas(Modifier.fillMaxSize().semantics { contentDescription = label; role = Role.Image }.pointerInput(m, x) { pictureGestures(m.zoom, { x.shown?.scene?.aspect ?: (4 / 3f) }) }) {
            painter.draw(this, m, x, unit, RectF(0f, 0f, size.width, size.height))
        }
        Caption(x, Modifier.align(Alignment.BottomStart))
    }
}

@Composable
private fun SplitPicture(m: CompareModel, unit: TempUnit, modifier: Modifier) {
    val left = rememberPainter()
    val right = rememberPainter()
    val label = describe(m.a, unit) + ". " + describe(m.b, unit)
    Box(modifier.clipToBounds()) {
        Canvas(
            Modifier.fillMaxSize().semantics { contentDescription = label; role = Role.Image }.pointerInput(m) {
                pictureGestures(m.zoom, { m.a.shown?.scene?.aspect ?: (4 / 3f) }, grab = { at ->
                    val width = size.width.toFloat()
                    val from = m.split
                    if (abs(at.x - from * width) > 32.dp.toPx()) null else { { way: Offset -> m.split = (from + way.x / width).coerceIn(0f, 1f) } }
                })
            },
        ) {
            val x = size.width * m.split
            left.draw(this, m, m.a, unit, RectF(0f, 0f, x, size.height))
            right.draw(this, m, m.b, unit, RectF(x, 0f, size.width, size.height))
            handle(x)
        }
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { Caption(m.a, Modifier) }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { Caption(m.b, Modifier) }
        }
    }
}

private fun DrawScope.handle(x: Float) {
    val y = size.height / 2
    drawLine(Color.Black.copy(alpha = 0.4f), Offset(x, 0f), Offset(x, size.height), 5.dp.toPx())
    drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
    drawCircle(Color.Black.copy(alpha = 0.4f), 19.dp.toPx(), Offset(x, y))
    drawCircle(Color.White, 17.dp.toPx(), Offset(x, y))
    val a = 5.dp.toPx()
    for (s in intArrayOf(-1, 1)) {
        val tip = x + s * 10.dp.toPx()
        drawLine(Color.Black, Offset(tip, y), Offset(tip - s * a, y - a), 2.dp.toPx())
        drawLine(Color.Black, Offset(tip, y), Offset(tip - s * a, y + a), 2.dp.toPx())
    }
}

@Composable
private fun Caption(x: Side, modifier: Modifier) = Text(
    if (x.title == x.date) x.date else x.title + "  ·  " + x.date,
    modifier.padding(8.dp).clip(PillShape).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 10.dp, vertical = 4.dp),
    color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
)
