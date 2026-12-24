@file:OptIn(ExperimentalLayoutApi::class)

package dev.listjonas.glut.ui.live

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.listjonas.glut.R
import dev.listjonas.glut.core.Palette
import dev.listjonas.glut.core.Palettes
import dev.listjonas.glut.core.UserPalette
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.engine.Engine
import dev.listjonas.glut.ui.ConfirmDialog
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.NavRow
import dev.listjonas.glut.ui.SHEET_WIDTH
import dev.listjonas.glut.ui.Sheet
import dev.listjonas.glut.ui.SliderRow
import dev.listjonas.glut.ui.SwitchRow
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

private class Draft(val original: String?, val name: String, val stops: List<UserPalette.Stop>)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PaletteSheet(s: Settings, ui: LiveUi) {
    val graph = LocalGraph.current
    var draft by remember { mutableStateOf<Draft?>(null) }
    val d = draft
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val grid = rememberLazyGridState()
    val previews = remember { Previews() }
    val settled by remember { derivedStateOf { state.isVisible && state.currentValue == state.targetValue && !state.isAnimationRunning } }

    // The live picture rests while nothing of it can be seen.
    val narrow = LocalWindowInfo.current.containerDpSize.width <= SHEET_WIDTH
    val top = with(LocalDensity.current) { 64.dp.toPx() }
    LaunchedEffect(narrow, top) { snapshotFlow { narrow && settled && state.requireOffset() <= top }.collect { ui.covered = it } }
    DisposableEffect(Unit) { onDispose { ui.covered = false } }

    if (d == null) {
        // Colours do not matter here, so choosing another palette does not start it again.
        val now by rememberUpdatedState(s)
        LaunchedEffect(graph.view.quarter(s), s.mirrorH, s.mirrorV, s.brightness, s.contrast, s.inverted) {
            previews.run(graph.engine, graph.view.quarter(now), now) { !settled || grid.isScrollInProgress }
        }
    }

    Sheet(
        stringResource(if (d == null) R.string.live_palettes else if (d.original == null) R.string.live_palette_new else R.string.live_palette_edit),
        { ui.sheet = null }, state = state, scroll = d != null,
    ) {
        if (d != null) { Editor(s, d) { draft = null }; return@Sheet }
        val own = remember(s.userPalettes) { s.userPalettes.map { it.toPalette() } }
        val favourites = remember(own, s.favourites) { s.favourites.distinct().mapNotNull { f -> (own + Palettes.builtIn).firstOrNull { it.name == f } } }
        fun LazyGridScope.group(key: String, title: Int, items: List<Palette>) {
            if (items.isEmpty()) return
            item(key, { GridItemSpan(maxLineSpan) }, "title") {
                Text(stringResource(title), Modifier.padding(start = 8.dp, top = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
            items(items, { "$key ${it.name}" }, contentType = { "card" }) { p ->
                Card(
                    p, previews, p.name == s.palette, p.name in s.favourites, s.inverted,
                    onPick = { graph.settings.update { it.copy(palette = p.name) } },
                    onStar = { graph.settings.update { it.copy(favourites = if (p.name in it.favourites) it.favourites - p.name else it.favourites + p.name) } },
                    onEdit = if (own.none { it === p }) null else ({ s.userPalettes.firstOrNull { it.name == p.name }?.let { draft = Draft(it.name, it.name, it.stops) } }),
                )
            }
        }
        LazyVerticalGrid(
            GridCells.Adaptive(120.dp), Modifier.fillMaxWidth(), grid, PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item("options", { GridItemSpan(maxLineSpan) }, "options") {
                Column(Modifier.bleed(16.dp)) {
                    SwitchRow(stringResource(R.string.live_palette_invert), s.inverted, { v -> graph.settings.update { it.copy(inverted = v) } })
                    NavRow(stringResource(R.string.live_isotherm), { ui.sheet = LiveSheet.ISOTHERM }, value = bandName(s.isotherm.mode))
                }
            }
            group("favourite", R.string.live_palette_favourites, favourites)
            group("own", R.string.live_palette_own, own)
            group("all", R.string.live_palette_all, Palettes.builtIn)
            item("create", { GridItemSpan(maxLineSpan) }, "create") {
                Row {
                    TextButton({
                        // Start from the current colours: that is a better beginning than an empty form.
                        val base = graph.view.palette(s)
                        draft = Draft(null, "", List(4) { i -> UserPalette.Stop(i / 3f, base.table[i * 85]) })
                    }) {
                        Icon(Icons.Rounded.Add, null)
                        Text(stringResource(R.string.live_palette_create), Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
    }
}

/** Lets a full-width row reach over the side padding of the grid. */
private fun Modifier.bleed(side: Dp) = layout { m, c ->
    val e = side.roundToPx()
    val p = m.measure(c.copy(minWidth = c.maxWidth + 2 * e, maxWidth = c.maxWidth + 2 * e))
    layout(c.maxWidth, p.height) { p.place(-e, 0) }
}

/**
 * The current scene in the colours of every palette that is on the screen, about twice a second. A new picture is
 * read while drawing only, so it never causes a recomposition; every palette alternates between two bitmaps.
 */
@Stable
private class Previews {
    /** Position in the colour table for every pixel, already turned, mirrored and toned. */
    class Index(val px: IntArray, val w: Int, val h: Int)

    inner class Tile(private val p: Palette) {
        val ramp: ImageBitmap = Bitmap.createBitmap(p.table, 256, 1, Bitmap.Config.ARGB_8888).asImageBitmap()
        var picture by mutableStateOf<ImageBitmap?>(null)
            private set
        /** Cards that show it now; main thread. */
        var cards = 0
        private var a: Bitmap? = null
        private var b: Bitmap? = null
        private var imageA: ImageBitmap? = null
        private var imageB: ImageBitmap? = null
        private val px = IntArray(Engine.THUMB_W * Engine.THUMB_H)
        private var last: Index? = null

        /** Main thread, for a card that has just come into view. */
        fun refresh() { index?.let { if (last !== it) show(it, fill(it)) } }

        /** Paints the bitmap that is not on the screen. */
        @Synchronized fun fill(x: Index): ImageBitmap {
            val t = p.table
            for (i in px.indices) px[i] = t[x.px[i]]
            val first = picture == null || picture !== imageA
            val old = if (first) a else b
            val bitmap = old?.takeIf { it.width == x.w } ?: Bitmap.createBitmap(x.w, x.h, Bitmap.Config.ARGB_8888).also {
                it.setHasAlpha(false)
                if (first) { a = it; imageA = it.asImageBitmap() } else { b = it; imageB = it.asImageBitmap() }
            }
            bitmap.setPixels(px, 0, x.w, 0, 0, x.w, x.h)
            return (if (first) imageA else imageB)!!
        }

        fun show(x: Index, image: ImageBitmap) { last = x; picture = image }
    }

    private val tiles = HashMap<Palette, Tile>()
    private var raw: FloatArray? = null
    private var index: Index? = null
    private var spare: IntArray? = null

    fun tile(p: Palette) = tiles.getOrPut(p) { Tile(p) }

    /** Never returns. While `busy` the sheet moves; that needs the time more than a new picture does. */
    suspend fun run(engine: Engine, quarter: Int, s: Settings, busy: () -> Boolean) {
        raw?.let { publish(it, quarter, s) }
        while (true) {
            if (index != null) snapshotFlow(busy).first { !it }
            val v = try { engine.thumbnail() } catch (e: IllegalStateException) { if (e is CancellationException) throw e; null }
            if (v != null) {
                if (index != null && busy()) continue
                raw = v
                publish(v, quarter, s)
            }
            delay(500)
        }
    }

    private suspend fun publish(v: FloatArray, quarter: Int, s: Settings) {
        val seen = tiles.values.filter { it.cards > 0 }
        val buffer = spare ?: IntArray(v.size)
        spare = null
        val (x, images) = withContext(Dispatchers.Default) {
            val w = if (quarter % 2 == 0) Engine.THUMB_W else Engine.THUMB_H
            val h = if (quarter % 2 == 0) Engine.THUMB_H else Engine.THUMB_W
            for (i in buffer.indices) buffer[i] = (toned(v[source(i % w, i / w, w, h, quarter, s)], s) * 255).toInt().coerceIn(0, 255)
            val x = Index(buffer, w, h)
            x to seen.map { it.fill(x) }
        }
        spare = index?.px
        index = x
        seen.forEachIndexed { i, t -> t.show(x, images[i]) }
        for (t in tiles.values) if (t.cards > 0) t.refresh() // came into view in the meantime
    }
}

/** Position in the unrotated thumbnail for a pixel of the rotated and mirrored one. */
private fun source(px: Int, py: Int, ow: Int, oh: Int, q: Int, s: Settings): Int {
    val x = if (s.mirrorH) ow - 1 - px else px
    val y = if (s.mirrorV) oh - 1 - py else py
    val w = Engine.THUMB_W
    val h = Engine.THUMB_H
    return when (q) {
        1 -> (h - 1 - x) * w + y
        2 -> (h - 1 - y) * w + (w - 1 - x)
        3 -> x * w + (w - 1 - y)
        else -> y * w + x
    }
}

@Composable
private fun Card(p: Palette, previews: Previews, on: Boolean, star: Boolean, inverted: Boolean, onPick: () -> Unit, onStar: () -> Unit, onEdit: (() -> Unit)?) {
    val tile = remember(p) { previews.tile(p).also { it.refresh() } }
    DisposableEffect(tile) { tile.cards++; onDispose { tile.cards-- } }
    Column {
        Column(
            Modifier.clip(MaterialTheme.shapes.medium).selectable(on, role = Role.RadioButton, onClick = onPick)
                .border(if (on) 2.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium),
        ) {
            Spacer(Modifier.fillMaxWidth().height(90.dp).drawBehind {
                val bar = 6.dp.roundToPx()
                val w = size.width.roundToInt()
                val h = size.height.roundToInt() - bar
                val b = tile.picture
                // Without a picture the plain colours fill the card.
                if (b != null) {
                    val k = maxOf(w / b.width.toFloat(), h / b.height.toFloat())
                    val cut = IntSize((w / k).roundToInt().coerceIn(1, b.width), (h / k).roundToInt().coerceIn(1, b.height))
                    drawImage(b, IntOffset((b.width - cut.width) / 2, (b.height - cut.height) / 2), cut, IntOffset.Zero, IntSize(w, h))
                }
                val y = if (b != null) h else 0
                scale(if (inverted) -1f else 1f, 1f) { drawImage(tile.ramp, IntOffset.Zero, IntSize(256, 1), IntOffset(0, y), IntSize(w, h + bar - y)) }
            })
            Text(p.name, Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center, color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        }
        Row(Modifier.align(Alignment.CenterHorizontally)) {
            IconButton(onStar) {
                Icon(if (star) Icons.Rounded.Star else Icons.Rounded.StarBorder, stringResource(if (star) R.string.live_palette_unstar else R.string.live_palette_star, p.name), tint = if (star) Warn else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (onEdit != null) IconButton(onEdit) { Icon(Icons.Rounded.Edit, stringResource(R.string.live_palette_edit_name, p.name)) }
        }
    }
}

// ---- own palettes ---------------------------------------------------------------------------------------

private fun plain(n: String) = n.lowercase().filter { it.isLetterOrDigit() }

@Composable
private fun ColumnScope.Editor(s: Settings, d: Draft, onClose: () -> Unit) {
    val graph = LocalGraph.current
    var name by remember { mutableStateOf(d.name) }
    var stops by remember { mutableStateOf(d.stops) }
    var at by remember { mutableIntStateOf(0) }
    var ask by remember { mutableStateOf(false) }
    val clean = name.trim()
    val taken = clean != d.original && (s.userPalettes.any { it.name.equals(clean, true) && it.name != d.original } || Palettes.builtIn.any { plain(it.name) == plain(clean) && plain(clean).isNotEmpty() })
    val table = remember(stops) { UserPalette("", stops).toPalette().table }

    OutlinedTextField(
        name, { name = it.take(24) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true, label = { Text(stringResource(R.string.name)) },
        isError = taken, supportingText = if (taken) ({ Text(stringResource(R.string.live_palette_taken)) }) else null,
    )
    Canvas(
        Modifier.padding(horizontal = 16.dp, vertical = 12.dp).fillMaxWidth().height(64.dp).clearAndSetSemantics { }.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val m = 12.dp.toPx()
                fun pos(x: Float) = ((x - m) / (size.width - 2 * m)).coerceIn(0f, 1f)
                val i = stops.indices.minByOrNull { abs(stops[it].pos - pos(down.position.x)) } ?: return@awaitEachGesture
                at = i
                drag(down.id) { c -> stops = stops.mapIndexed { k, t -> if (k == i) t.copy(pos = pos(c.position.x)) else t }; c.consume() }
            }
        },
    ) {
        val m = 12.dp.toPx()
        val w = size.width - 2 * m
        val h = 36.dp.toPx()
        for (i in 0 until 128) drawRect(Color(table[i * 255 / 127]), Offset(m + w * i / 128, 0f), Size(w / 128 + 1f, h))
        stops.forEachIndexed { i, t ->
            val c = Offset(m + w * t.pos, h + 14.dp.toPx())
            drawLine(Color.White, Offset(c.x, 0f), Offset(c.x, h), 1.dp.toPx())
            drawCircle(Color.White, (if (i == at) 12.dp else 9.dp).toPx(), c)
            drawCircle(Color(t.color), (if (i == at) 9.dp else 7.dp).toPx(), c)
            drawCircle(Color.Black.copy(alpha = 0.5f), (if (i == at) 12.dp else 9.dp).toPx(), c, style = Stroke(1.dp.toPx()))
        }
    }
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        stops.forEachIndexed { i, t -> Swatch(t.color, i == at, stringResource(R.string.live_palette_stop, i + 1)) { at = i } }
        IconButton({
            // into the widest gap
            val sorted = stops.sortedBy { it.pos }
            val k = (0 until sorted.size - 1).maxByOrNull { sorted[it + 1].pos - sorted[it].pos } ?: 0
            val p = (sorted[k].pos + sorted[k + 1].pos) / 2
            stops = stops + UserPalette.Stop(p, table[(p * 255).toInt()])
            at = stops.size - 1
        }, enabled = stops.size < 8) { Icon(Icons.Rounded.Add, stringResource(R.string.live_palette_stop_add)) }
        TextButton({ stops = stops.filterIndexed { i, _ -> i != at }; at = at.coerceAtMost(stops.size - 1) }, enabled = stops.size > 2) { Text(stringResource(R.string.live_palette_stop_remove)) }
    }
    val stop = stops[at.coerceIn(stops.indices)]
    SliderRow(
        stringResource(R.string.live_palette_position), stop.pos, 0f..1f, { v -> stops = stops.mapIndexed { i, t -> if (i == at) t.copy(pos = v) else t } },
        stringResource(R.string.live_percent, (stop.pos * 100).toInt()),
    )
    // The size is part of the key: after removing a colour the same place holds another one.
    ColorPicker(stop.color, at to stops.size) { c -> stops = stops.mapIndexed { i, t -> if (i == at) t.copy(color = c) else t } }

    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Button({
            val p = UserPalette(clean, stops.sortedBy { it.pos })
            graph.settings.update { x ->
                val list = if (d.original != null) x.userPalettes.map { if (it.name == d.original) p else it } else x.userPalettes + p
                x.copy(userPalettes = list, palette = clean, favourites = x.favourites.map { if (it == d.original) clean else it })
            }
            onClose()
        }, enabled = clean.isNotEmpty() && !taken) { Text(stringResource(R.string.save)) }
        TextButton(onClose) { Text(stringResource(R.string.cancel)) }
        if (d.original != null) TextButton({ ask = true }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
    }
    if (ask && d.original != null) ConfirmDialog(
        stringResource(R.string.live_palette_delete_title, d.original), stringResource(R.string.live_palette_delete_text), stringResource(R.string.delete), { ask = false }, destructive = true,
    ) {
        graph.settings.update { x ->
            x.copy(userPalettes = x.userPalettes.filter { it.name != d.original }, favourites = x.favourites - d.original, palette = if (x.palette == d.original) "Iron" else x.palette)
        }
        onClose()
    }
}
