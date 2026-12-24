package dev.listjonas.glut.ui.gallery

import android.content.ActivityNotFoundException
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.text.format.DateUtils
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Whatshot
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.R
import dev.listjonas.glut.core.GlutCapture
import dev.listjonas.glut.data.CaptureItem
import dev.listjonas.glut.data.Captures
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.media.Exporter
import dev.listjonas.glut.media.Marks
import dev.listjonas.glut.media.Picture
import dev.listjonas.glut.media.StillRenderer
import dev.listjonas.glut.media.sane
import dev.listjonas.glut.ui.ConfirmDialog
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.NavRow
import dev.listjonas.glut.ui.PillShape
import dev.listjonas.glut.ui.Route
import dev.listjonas.glut.ui.ScreenFrame
import dev.listjonas.glut.ui.Segments
import dev.listjonas.glut.ui.Sheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

private enum class Filter { ALL, PHOTOS, VIDEOS }

/** Decoded previews; kept across visits so that the grid appears at once. */
private object Thumbs {
    private val cache = object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 8).coerceAtMost(48L shl 20).toInt()) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    private fun key(i: CaptureItem) = i.id + "@" + i.version
    fun peek(i: CaptureItem): ImageBitmap? = cache.get(key(i))

    suspend fun load(i: CaptureItem, f: File): ImageBitmap? = withContext(Dispatchers.IO) {
        try { BitmapFactory.decodeFile(f.path)?.asImageBitmap()?.also { cache.put(key(i), it) } } catch (_: OutOfMemoryError) { null }
    }
}

@Composable
fun GalleryScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val items by graph.captures.items.collectAsStateWithLifecycle()
    val settings by graph.settings.state.collectAsStateWithLifecycle()
    val actions = rememberActions()
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    var picked by rememberSaveable { mutableStateOf(listOf<String>()) }
    var deleting by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }

    val shown = remember(items, filter) { items?.filter { filter == Filter.ALL || it.video == (filter == Filter.VIDEOS) } }
    val selection = remember(items, picked) { items.orEmpty().filter { it.id in picked } }
    val selecting = selection.isNotEmpty()
    LaunchedEffect(items) { if (items != null && picked.size != selection.size) picked = selection.map { it.id } }
    BackHandler(selecting && !actions.busy) { picked = emptyList() }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) actions.run(R.string.gallery_import_failed) {
            var bad = 0
            uris.forEach { if (!importFile(context, graph.captures, settings, it)) bad++ }
            val good = uris.size - bad
            actions.say(
                when {
                    bad == 0 -> resources.getQuantityString(R.plurals.gallery_imported, good, good)
                    good == 0 -> resources.getQuantityString(R.plurals.gallery_import_bad, bad, bad)
                    else -> resources.getString(R.string.gallery_import_some, good, bad)
                },
            )
        }
    }
    fun openImport() { try { importer.launch(arrayOf("*/*")) } catch (_: ActivityNotFoundException) { actions.say(R.string.gallery_no_picker) } }

    fun share(asGlut: Boolean) = actions.run(R.string.gallery_share_failed) {
        val files = withContext(Dispatchers.IO) {
            val exporter = Exporter(context, settings)
            selection.map { i ->
                when {
                    i.video -> i.file to "Glut-${i.id}.mp4"
                    asGlut -> i.file to "Glut-${i.id}.glut"
                    else -> exporter.file("Glut-${i.id}.jpg").also { f -> f.writeBytes(graph.captures.load(i).preview) } to "Glut-${i.id}.jpg"
                }
            }
        }
        val mime = when {
            asGlut -> if (selection.any { it.video }) "*/*" else "application/octet-stream"
            selection.all { it.video } -> "video/mp4"
            selection.none { it.video } -> "image/jpeg"
            else -> "*/*"
        }
        Exporter.share(context, files, mime)
    }

    ActionsHost(actions) {
        ScreenFrame(
            if (selecting) pluralStringResource(R.plurals.gallery_selected, selection.size, selection.size) else stringResource(R.string.gallery_title),
            { if (selecting) picked = emptyList() else nav.back() },
            actions = {
                if (selecting) {
                    IconButton({ picked = shown.orEmpty().map { it.id } }) { Icon(Icons.Rounded.SelectAll, stringResource(R.string.gallery_select_all)) }
                    if (selection.size == 2 && selection.none { it.video }) IconButton({
                        val (a, b) = selection.sortedBy { it.timeMs }
                        nav.open(Route.Compare(a.id, b.id))
                    }) { Icon(Icons.Rounded.Compare, stringResource(R.string.gallery_compare)) }
                    IconButton({ if (selection.all { it.video }) share(false) else sharing = true }) { Icon(Icons.Rounded.Share, stringResource(R.string.share)) }
                    IconButton({ deleting = true }) { Icon(Icons.Rounded.Delete, stringResource(R.string.delete)) }
                } else IconButton(::openImport) { Icon(Icons.Rounded.FileOpen, stringResource(R.string.gallery_import)) }
            },
        ) { padding ->
            when {
                shown == null -> Unit
                items.isNullOrEmpty() -> Message(Icons.Rounded.PhotoLibrary, stringResource(R.string.gallery_empty), stringResource(R.string.gallery_empty_hint), Modifier.padding(padding)) {
                    Button(::openImport) { Text(stringResource(R.string.gallery_import)) }
                }
                else -> Grid(
                    shown, padding, picked.toSet(), filter, { filter = it; picked = emptyList() },
                    onClick = { i ->
                        if (selecting) picked = if (i.id in picked) picked - i.id else picked + i.id
                        else nav.open(if (i.video) Route.Video(i.id) else Route.Editor(i.id))
                    },
                    onLong = { i -> picked = if (i.id in picked) picked - i.id else picked + i.id },
                )
            }
        }
    }

    if (sharing) Sheet(stringResource(R.string.share), { sharing = false }) {
        NavRow(stringResource(R.string.gallery_share_pictures), { sharing = false; share(false) }, stringResource(R.string.gallery_share_pictures_hint), Icons.Rounded.Image, chevron = false)
        NavRow(stringResource(R.string.gallery_format_glut), { sharing = false; share(true) }, stringResource(R.string.gallery_format_glut_hint), Icons.Rounded.Whatshot, chevron = false)
    }
    if (deleting) ConfirmDialog(
        pluralStringResource(R.plurals.gallery_delete_title, selection.size, selection.size), stringResource(R.string.gallery_delete_text),
        stringResource(R.string.delete), { deleting = false }, destructive = true,
    ) { val gone = selection; actions.run(R.string.gallery_delete_failed) { graph.captures.delete(gone) } }
}

/** @return false when the file is no readable Glut picture. */
private suspend fun importFile(context: Context, captures: Captures, settings: Settings, uri: Uri): Boolean = withContext(Dispatchers.IO) {
    try {
        val c = readForeign(context, uri)
        val meta = c.meta.sane()
        val known = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(c.preview, 0, c.preview.size, it) }.outWidth > 0
        val id = captures.newId()
        val preview = if (known) c.preview else Exporter(context, settings).preview(Picture(id, System.currentTimeMillis(), c, meta), Marks(settings))
        // An unreadable visible picture would only cause trouble later.
        val visible = c.visible?.takeIf { v -> StillRenderer.decode(v, 256) != null }
        captures.save(id, GlutCapture(meta, c.thermal, preview, visible))
        true
    } catch (e: CancellationException) { throw e
    } catch (_: IOException) { false
    } catch (_: SecurityException) { false
    } catch (_: IllegalArgumentException) { false // includes SerializationException
    } catch (_: IllegalStateException) { false
    } catch (_: OutOfMemoryError) { false }
}

@Composable
private fun Grid(
    items: List<CaptureItem>, padding: PaddingValues, picked: Set<String>, filter: Filter, onFilter: (Filter) -> Unit,
    onClick: (CaptureItem) -> Unit, onLong: (CaptureItem) -> Unit,
) {
    val state = rememberLazyGridState()
    // New captures arrive at the top; show them instead of the old scroll position.
    var newest by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(items.firstOrNull()?.id) {
        val id = items.firstOrNull()?.id.orEmpty()
        if (newest.isNotEmpty() && id > newest) state.scrollToItem(0)
        newest = id
    }
    val today = LocalDate.now()
    val groups = remember(items) { items.groupBy { Instant.ofEpochMilli(it.timeMs).atZone(ZoneId.systemDefault()).toLocalDate() }.toList() }
    val dir = LocalLayoutDirection.current
    LazyVerticalGrid(
        GridCells.Adaptive(112.dp), Modifier.fillMaxSize(), state,
        PaddingValues(padding.calculateStartPadding(dir) + 12.dp, padding.calculateTopPadding() + 4.dp, padding.calculateEndPadding(dir) + 12.dp, padding.calculateBottomPadding() + 24.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item("filter", { GridItemSpan(maxLineSpan) }, "filter") {
            Box(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), contentAlignment = Alignment.CenterStart) {
                Segments(
                    listOf(Filter.ALL to stringResource(R.string.gallery_all), Filter.PHOTOS to stringResource(R.string.gallery_photos), Filter.VIDEOS to stringResource(R.string.gallery_videos)),
                    filter, onFilter, Modifier.widthIn(max = 480.dp),
                )
            }
        }
        if (items.isEmpty()) item("none", { GridItemSpan(maxLineSpan) }, "none") {
            Message(
                if (filter == Filter.VIDEOS) Icons.Rounded.Videocam else Icons.Rounded.PhotoLibrary,
                stringResource(if (filter == Filter.VIDEOS) R.string.gallery_no_videos else R.string.gallery_no_photos), null,
            )
        }
        groups.forEach { (day, list) ->
            item("day-$day", { GridItemSpan(maxLineSpan) }, "day") {
                Text(
                    dayText(day, today), Modifier.padding(start = 4.dp, top = 16.dp, bottom = 6.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(list, { it.id }, contentType = { "item" }) { i -> Cell(i, i.id in picked, picked.isNotEmpty(), { onClick(i) }, { onLong(i) }) }
        }
    }
}

@Composable
private fun dayText(day: LocalDate, today: LocalDate): String = when (day) {
    today -> stringResource(R.string.gallery_today)
    today.minusDays(1) -> stringResource(R.string.gallery_yesterday)
    else -> remember(day, today) {
        val l = Locale.getDefault()
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(l, if (day.year == today.year) "EEEEdMMMM" else "dMMMMyyyy")
        SimpleDateFormat(pattern, l).format(Date.from(day.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant()))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Cell(item: CaptureItem, picked: Boolean, selecting: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    val graph = LocalGraph.current
    val image by produceState(Thumbs.peek(item), item.id, item.version) {
        value = Thumbs.peek(item) ?: Thumbs.load(item, graph.captures.thumbFile(item.id)) ?: value
    }
    val length = DateUtils.formatElapsedTime(item.durationMs / 1000)
    val time = Exporter.dateTime(Date(item.timeMs))
    val label = if (item.video) stringResource(R.string.gallery_video_label, time, length) else stringResource(R.string.gallery_photo_label, time)
    val corners = MaterialTheme.shapes.small
    Box(
        Modifier.aspectRatio(1f).clip(corners).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .combinedClickable(onLongClickLabel = stringResource(R.string.gallery_select), onLongClick = onLong, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = label; if (selecting) selected = picked },
    ) {
        val b = image
        if (b != null) Image(b, null, Modifier.fillMaxSize().graphicsLayer { val k = if (picked) 0.9f else 1f; scaleX = k; scaleY = k; shape = corners; clip = picked }, contentScale = ContentScale.Crop)
        else Icon(Icons.Rounded.Image, null, Modifier.align(Alignment.Center).size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
        if (item.video) Row(
            Modifier.align(Alignment.BottomEnd).padding(6.dp).clip(PillShape).background(Color.Black.copy(alpha = 0.62f)).padding(start = 4.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.PlayArrow, null, Modifier.size(16.dp), tint = Color.White)
            Text(length, style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"), color = Color.White)
        }
        if (picked) Box(Modifier.fillMaxSize().border(3.dp, MaterialTheme.colorScheme.primary, corners))
        if (selecting) Icon(
            if (picked) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null,
            Modifier.align(Alignment.TopStart).padding(6.dp).clip(PillShape).background(Color.Black.copy(alpha = 0.45f)).size(24.dp),
            tint = if (picked) MaterialTheme.colorScheme.primary else Color.White,
        )
    }
}
