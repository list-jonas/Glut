package dev.listjonas.glut.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import dev.listjonas.glut.core.GlutCapture
import dev.listjonas.glut.core.GlutFile
import dev.listjonas.glut.core.GlutMeta
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.serialization.Serializable

/** One entry of the gallery. */
data class CaptureItem(val id: String, val file: File, val video: Boolean, val timeMs: Long, val durationMs: Long = 0, val version: Long = 0)

/** Photos (.glut) and videos in the app's own storage, with a small preview next to each. */
class Captures(private val app: Context, private val dir: File, private val scope: CoroutineScope) {
    private val _items = MutableStateFlow<List<CaptureItem>?>(null)
    /** null until read for the first time. */
    val items: StateFlow<List<CaptureItem>?> = _items
    private val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT)

    init {
        // What an ended process left unfinished cannot be used any more.
        val start = System.currentTimeMillis() - 1000
        scope.launch(Dispatchers.IO) {
            dir.listFiles().orEmpty().forEach { f ->
                val orphan = f.extension == "draft" && !File(dir, f.nameWithoutExtension + ".glut").exists()
                if ((f.extension == "part" || f.extension == "tmp" || orphan) && f.lastModified() < start) f.delete()
            }
            scan()
            // Thumbnails that did not fit on a full storage.
            val bare = _items.value.orEmpty().filter { thumbFile(it.id).length() == 0L }
            bare.forEach { i -> if (i.video) videoThumb(i.id) else runCatching { photoThumb(i.id, i.file.inputStream().buffered().use(GlutFile::read).preview) } }
            if (bare.isNotEmpty()) scan()
        }
    }

    fun refresh() { scope.launch(Dispatchers.IO) { scan() } }

    @Synchronized private fun scan() {
        val times = _items.value.orEmpty().associateBy { it.id }
        _items.value = dir.listFiles { f -> f.name.endsWith(".glut") || f.name.endsWith(".mp4") }.orEmpty().map { f ->
            val id = f.nameWithoutExtension
            val video = f.extension == "mp4"
            val known = times[id]?.takeIf { it.version == f.lastModified() }
            known ?: CaptureItem(id, f, video, runCatching { synchronized(stamp) { stamp.parse(id.take(19)) } }.getOrNull()?.time ?: f.lastModified(), if (video) duration(f) else 0, f.lastModified())
        }.sortedByDescending { it.id }
    }

    private fun duration(f: File): Long = runCatching {
        val r = MediaMetadataRetriever()
        r.setDataSource(f.path)
        val d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0
        r.release()
        d
    }.getOrDefault(0)

    fun newId(): String {
        dir.mkdirs()
        var t = System.currentTimeMillis()
        while (true) {
            val id = synchronized(stamp) { stamp.format(Date(t)) }
            if (!File(dir, "$id.glut").exists() && !File(dir, "$id.mp4").exists() && !partFile(id).exists()) return id
            t++
        }
    }

    fun videoFile(id: String) = File(dir, "$id.mp4")
    /** A video that is still being written; the gallery does not know it. */
    fun partFile(id: String) = File(dir, "$id.part")
    fun finishVideo(id: String): Boolean = partFile(id).renameTo(videoFile(id)).also { if (!it) partFile(id).delete() }
    /** Free storage in bytes. */
    fun free(): Long = (if (dir.isDirectory) dir else app.filesDir).usableSpace
    fun thumbFile(id: String) = File(dir, "$id.jpg")

    suspend fun save(id: String, c: GlutCapture) = withContext(Dispatchers.IO) {
        writeWhole(File(dir, "$id.glut")) { GlutFile.write(it, c) }
        // The picture is safe now; a missing thumbnail is no reason to call it lost.
        photoThumb(id, c.preview)
        clearDraft(id)
        scan()
    }

    // ---- unsaved changes, kept in case Android ends the app ----------------------------------------------

    @Serializable private class Draft(val version: Long, val meta: GlutMeta)
    private fun draftFile(id: String) = File(dir, "$id.draft")

    suspend fun saveDraft(item: CaptureItem, m: GlutMeta) = withContext(Dispatchers.IO) {
        runCatching { writeWhole(draftFile(item.id)) { it.write(GlutFile.json.encodeToString(Draft.serializer(), Draft(item.version, m)).toByteArray()) } }
        Unit
    }

    /** Changes that belong to exactly this version of the picture. */
    suspend fun draft(item: CaptureItem): GlutMeta? = withContext(Dispatchers.IO) {
        val f = draftFile(item.id)
        if (!f.exists()) null else runCatching { GlutFile.json.decodeFromString(Draft.serializer(), f.readText()) }.getOrNull()?.takeIf { it.version == item.version }?.meta
    }

    suspend fun clearDraft(id: String) { withContext(Dispatchers.IO) { draftFile(id).delete() } }

    suspend fun load(item: CaptureItem): GlutCapture = withContext(Dispatchers.IO) { item.file.inputStream().buffered().use(GlutFile::read) }

    suspend fun import(input: InputStream): String = withContext(Dispatchers.IO) {
        val c = input.buffered().use(GlutFile::read)
        newId().also { save(it, c) }
    }

    /** Preview of a video: its first picture. */
    suspend fun addVideo(id: String) = withContext(Dispatchers.IO) { videoThumb(id); scan() }

    private fun videoThumb(id: String) = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(videoFile(id).path)
            r.getFrameAtTime(0)?.let { b -> writeWhole(thumbFile(id)) { scale(b).compress(Bitmap.CompressFormat.JPEG, 85, it) } }
        } finally { r.release() }
    }

    private fun photoThumb(id: String, jpeg: ByteArray) = runCatching {
        thumb(jpeg)?.let { b -> writeWhole(thumbFile(id)) { b.compress(Bitmap.CompressFormat.JPEG, 85, it) } }
    }

    suspend fun delete(items: Collection<CaptureItem>) = withContext(Dispatchers.IO) {
        items.forEach { it.file.delete(); thumbFile(it.id).delete(); draftFile(it.id).delete() }
        scan()
    }

    private fun thumb(jpeg: ByteArray): Bitmap? = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.let(::scale)

    private fun scale(b: Bitmap): Bitmap {
        val k = 480f / maxOf(b.width, b.height)
        return if (k >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true)
    }

    // ---- system photo library -----------------------------------------------------------------------

    /** @return false when nothing usable arrived there; a half-written entry is removed again. */
    suspend fun toLibrary(name: String, mime: String, write: (OutputStream) -> Unit): Boolean = withContext(Dispatchers.IO) {
        val video = mime.startsWith("video/")
        val folder = if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
        if (Build.VERSION.SDK_INT < 29) return@withContext toFolder(folder, name, mime, write)
        val table = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val r = app.contentResolver
        var u: Uri? = null
        runCatching {
            u = r.insert(table, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/Glut")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            })
            val to = u ?: throw IOException("no entry")
            (r.openOutputStream(to) ?: throw IOException("no stream")).use(write)
            if (r.update(to, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) < 1) throw IOException("not published")
        }.onFailure { u?.let { x -> runCatching { r.delete(x, null, null) } } }.isSuccess
    }

    /** Before Android 10 the library does not choose the folder itself. */
    @Suppress("DEPRECATION")
    private fun toFolder(folder: String, name: String, mime: String, write: (OutputStream) -> Unit): Boolean {
        val d = File(Environment.getExternalStoragePublicDirectory(folder), "Glut")
        d.mkdirs()
        val dot = name.lastIndexOf('.')
        val f = generateSequence(1) { it + 1 }.map { n -> File(d, if (n == 1) name else name.substring(0, dot) + " ($n)" + name.substring(dot)) }.first { !it.exists() }
        return runCatching {
            writeWhole(f, write)
            MediaScannerConnection.scanFile(app, arrayOf(f.path), arrayOf(mime), null)
        }.isSuccess
    }
}

/** Writes next to the target and swaps at the end: the file is either complete or as it was before. */
@Throws(IOException::class)
internal fun writeWhole(f: File, write: (OutputStream) -> Unit) {
    f.absoluteFile.parentFile?.mkdirs()
    val tmp = File(f.path + ".tmp")
    try {
        FileOutputStream(tmp).use { o -> val b = o.buffered(); write(Unclosed(b)); b.flush(); o.fd.sync() }
        if (!tmp.renameTo(f)) throw IOException("cannot rename ${tmp.name}")
    } finally {
        tmp.delete()
    }
}

/** ZipOutputStream closes what it writes to, but the file still has to be synced. */
private class Unclosed(o: OutputStream) : FilterOutputStream(o) {
    override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
    override fun close() = flush()
}

fun Bitmap.jpeg(quality: Int = 93): ByteArray = ByteArrayOutputStream().also { compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
