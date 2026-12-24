package dev.listjonas.glut.ui.gallery

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.core.content.ContextCompat
import dev.listjonas.glut.R
import dev.listjonas.glut.core.GlutFile
import dev.listjonas.glut.data.CaptureItem
import dev.listjonas.glut.data.Captures
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.min

/** Waits for the first scan; null when the capture does not exist (any more). */
internal suspend fun Captures.find(id: String): CaptureItem? = items.filterNotNull().first().firstOrNull { it.id == id }

/** Runs work with progress and messages, and owns the system dialogs for files and permissions. */
@Stable
internal class Actions(private val context: Context, private val scope: CoroutineScope, private val waiting: MutableState<String?>) {
    val snack = SnackbarHostState()
    var busy by mutableStateOf(false)
        private set
    internal var documents: ManagedActivityResultLauncher<Intent, ActivityResult>? = null
    internal var permission: ManagedActivityResultLauncher<String, Boolean>? = null
    private var afterPermission: (() -> Unit)? = null

    fun say(text: String) { scope.launch { snack.currentSnackbarData?.dismiss(); snack.showSnackbar(text) } }
    fun say(@StringRes text: Int) = say(context.getString(text))

    /** One job at a time; `error` is shown when it fails. */
    fun run(@StringRes error: Int, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                say(error)
            } catch (_: OutOfMemoryError) {
                say(error)
            } finally {
                busy = false
            }
        }
    }

    fun saveAs(file: File, mime: String) {
        waiting.value = file.path
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE, file.name)
        try { documents?.launch(i) } catch (_: ActivityNotFoundException) { waiting.value = null; say(R.string.gallery_no_picker) }
    }

    internal fun onDocument(r: ActivityResult) {
        val f = waiting.value?.let(::File)
        waiting.value = null
        val uri: Uri = r.data?.data?.takeIf { r.resultCode == Activity.RESULT_OK } ?: return
        run(R.string.gallery_save_failed) {
            withContext(Dispatchers.IO) {
                try {
                    val from = f?.takeIf { it.isFile } ?: throw IOException("nothing to save")
                    val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("no stream")
                    out.use { o -> from.inputStream().use { it.copyTo(o) } }
                } catch (e: IOException) {
                    // The system has already created the document; an empty one helps nobody.
                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                    throw e
                }
            }
            say(R.string.gallery_file_saved)
        }
    }

    /** Before Android 10 the photo library needs a permission. */
    fun withLibrary(block: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 29 || ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) block()
        else { afterPermission = block; permission?.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) }
    }

    internal fun onPermission(granted: Boolean) {
        val next = afterPermission
        afterPermission = null
        if (granted) next?.invoke() else say(R.string.gallery_library_denied)
    }

    /** Copies a finished picture or video into the photo library. */
    suspend fun toLibrary(captures: Captures, file: File, name: String, mime: String) {
        if (!captures.toLibrary(name, mime) { o -> file.inputStream().use { it.copyTo(o) } }) throw IOException("photo library")
        say(R.string.gallery_in_library)
    }
}

@Composable
internal fun rememberActions(): Actions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // The file dialog is another app: this one may be gone in the meantime.
    val waiting = rememberSaveable { mutableStateOf<String?>(null) }
    val a = remember(context) { Actions(context, scope, waiting) }
    a.documents = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult(), a::onDocument)
    a.permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), a::onPermission)
    return a
}

/** Screen content plus progress and messages above it. */
@Composable
internal fun ActionsHost(a: Actions, content: @Composable BoxScope.() -> Unit) {
    Box(Modifier.fillMaxSize()) {
        content()
        if (a.busy) {
            BackHandler { }
            var show by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { delay(250); show = true }
            Box(
                Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } },
                contentAlignment = Alignment.Center,
            ) { if (show) Progress() }
        }
        SnackbarHost(a.snack, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).widthIn(max = 600.dp))
    }
}

@Composable
internal fun Progress(modifier: Modifier = Modifier) {
    val label = androidx.compose.ui.res.stringResource(R.string.gallery_working)
    Surface(modifier, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 6.dp) {
        CircularProgressIndicator(Modifier.padding(20.dp).size(36.dp).semantics { contentDescription = label })
    }
}

/** Centred message for empty and failed screens. */
@Composable
internal fun Message(icon: ImageVector, title: String, text: String?, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 380.dp).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            action?.invoke()
        }
    }
}

/** Zoom and position of one or more pictures of the same subject; `cx`, `cy` is the picture point in the middle of the view. */
@Stable
internal class ZoomState {
    var scale by mutableFloatStateOf(1f)
        private set
    private var cx by mutableFloatStateOf(0.5f)
    private var cy by mutableFloatStateOf(0.5f)

    fun reset() { scale = 1f; cx = 0.5f; cy = 0.5f }

    /** Where the whole picture lies in a view of `size` pixels. */
    fun rect(size: Size, aspect: Float): RectF {
        val w = min(size.width, size.height * aspect) * scale
        val h = w / aspect
        val l = size.width / 2 - clamp(cx, w, size.width) * w
        val t = size.height / 2 - clamp(cy, h, size.height) * h
        return RectF(l, t, l + w, t + h)
    }

    private fun clamp(c: Float, picture: Float, view: Float) =
        if (picture <= view + 0.5f) 0.5f else c.coerceIn(view / 2 / picture, 1f - view / 2 / picture)

    fun transform(at: Offset, pan: Offset, factor: Float, size: Size, aspect: Float) {
        val r = rect(size, aspect)
        if (r.width() <= 0f || r.height() <= 0f) return
        val px = (at.x - r.left) / r.width()
        val py = (at.y - r.top) / r.height()
        val s = (scale * factor).coerceIn(1f, MAX)
        val w = r.width() * s / scale
        val h = r.height() * s / scale
        scale = s
        cx = clamp(px + (size.width / 2 - at.x - pan.x) / w, w, size.width)
        cy = clamp(py + (size.height / 2 - at.y - pan.y) / h, h, size.height)
    }

    companion object { const val MAX = 10f }
}

/**
 * Pinch, pan, double tap to zoom, tap, and dragging of things in the picture.
 * @param grab returns what a drag from this point moves (it gets the whole way since the start), null to pan.
 * @param tap returns true when the tap hit something.
 */
internal suspend fun PointerInputScope.pictureGestures(
    zoom: ZoomState, aspect: () -> Float, grab: (Offset) -> ((Offset) -> Unit)? = { null }, tap: (Offset) -> Boolean = { false },
) {
    var lastTap = 0L
    var lastAt = Offset.Zero
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val drag = grab(down.position)
        var way = Offset.Zero
        var moving = false
        var pinching = false
        var end = down.uptimeMillis
        while (true) {
            val e = awaitPointerEvent()
            val pressed = e.changes.count { it.pressed }
            end = e.changes.first().uptimeMillis
            if (pressed == 0) { e.changes.forEach { it.consume() }; break }
            val pan = e.calculatePan()
            if (pressed > 1) {
                pinching = true
                zoom.transform(e.calculateCentroid(), pan, e.calculateZoom(), size.toSize(), aspect())
                e.changes.forEach { it.consume() }
            } else if (!pinching) {
                way += pan
                val start = !moving && way.getDistance() > viewConfiguration.touchSlop
                if (start) moving = true
                if (moving) {
                    if (drag != null) drag(way) else zoom.transform(down.position, if (start) way else pan, 1f, size.toSize(), aspect())
                    e.changes.forEach { it.consume() }
                }
            }
        }
        if (moving || pinching || end - down.uptimeMillis > 500) return@awaitEachGesture
        val at = down.position
        if (tap(at)) { lastTap = 0L; return@awaitEachGesture }
        if (down.uptimeMillis - lastTap < viewConfiguration.doubleTapTimeoutMillis && (at - lastAt).getDistance() < 48.dp.toPx()) {
            lastTap = 0L
            if (zoom.scale > 1.05f) zoom.reset() else zoom.transform(at, Offset.Zero, 3f, size.toSize(), aspect())
        } else { lastTap = end; lastAt = at }
    }
}

/** Reads a .glut from outside. Everything that is not one ends in an exception or an OutOfMemoryError. */
internal fun readForeign(context: Context, uri: Uri) =
    (context.contentResolver.openInputStream(uri) ?: throw IOException("no stream")).use { GlutFile.read(Limited(it, 48L * 1024 * 1024)) }

private class Limited(input: java.io.InputStream, private var left: Long) : java.io.FilterInputStream(input) {
    override fun read(): Int = super.read().also { if (it >= 0) take(1) }
    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) take(it) }
    private fun take(n: Int) { left -= n; if (left < 0) throw IOException("file too large") }
}
