package dev.listjonas.glut.media

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.FileProvider
import dev.listjonas.glut.BuildInfo
import dev.listjonas.glut.R
import dev.listjonas.glut.core.Csv
import dev.listjonas.glut.core.GainController
import dev.listjonas.glut.core.GlutCapture
import dev.listjonas.glut.core.GlutFile
import dev.listjonas.glut.core.GlutMeta
import dev.listjonas.glut.core.H
import dev.listjonas.glut.core.RadiometricLut
import dev.listjonas.glut.core.Tool
import dev.listjonas.glut.core.ToolReading
import dev.listjonas.glut.core.ToolType
import dev.listjonas.glut.core.VisibleTurn
import dev.listjonas.glut.core.W
import dev.listjonas.glut.core.parseColor
import dev.listjonas.glut.core.rawToCelsius
import dev.listjonas.glut.data.BandMode
import dev.listjonas.glut.data.Hotspot
import dev.listjonas.glut.data.Pip
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.data.TempUnit
import dev.listjonas.glut.data.ViewMode
import dev.listjonas.glut.data.jpeg
import dev.listjonas.glut.engine.Live
import dev.listjonas.glut.engine.Prefixes
import dev.listjonas.glut.engine.Still
import dev.listjonas.glut.engine.params
import dev.listjonas.glut.engine.scene
import dev.listjonas.glut.gl.OffscreenGl
import dev.listjonas.glut.gl.Scene
import dev.listjonas.glut.gl.sizeFor
import dev.listjonas.glut.ui.Format
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.text.DateFormat
import java.time.OffsetDateTime
import java.util.Date
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Markers drawn besides the tools. */
data class Marks(val centre: Boolean = true, val hot: Boolean = true, val cold: Boolean = true) {
    constructor(s: Settings) : this(s.showCentre, s.showHot, s.showCold)
}

/** A saved picture together with the (possibly unsaved) settings it is shown with. */
class Picture(val id: String, val timeMs: Long, val capture: GlutCapture, val meta: GlutMeta) {
    val date: Date get() = meta.createdDate(timeMs)
}

fun GlutMeta.createdDate(fallback: Long): Date =
    runCatching { Date(OffsetDateTime.parse(created).toInstant().toEpochMilli()) }.getOrElse { Date(fallback) }

/** Files may come from anywhere: brings all values into the limits the app relies on. */
fun GlutMeta.sane(): GlutMeta {
    val ids = HashSet<String>()
    val clean = tools.filter { it.valid && it.points.size <= 32 }.take(100).mapIndexed { i, t ->
        t.copy(
            id = if (t.id.isNotBlank() && ids.add(t.id)) t.id else "t$i-${t.hashCode()}".also(ids::add),
            points = t.points.map { listOf(it[0].coerceIn(0f, 1f), it[1].coerceIn(0f, 1f)) },
            emissivity = t.emissivity?.coerceIn(0.01f, 1f), name = t.name.take(60),
        )
    }
    val e = environment
    return copy(
        tools = clean, rotation = ((rotation / 90) % 4 + 4) % 4 * 90,
        environment = e.copy(emissivity = e.emissivity.coerceIn(0.01f, 1f), distance = e.distance.coerceIn(0f, 100f), tau = e.tau?.coerceIn(0.01f, 1f)),
        correction = if (correction.gain > 0f) correction else GlutMeta.Correction(),
    )
}

/** A rendered picture and what was measured in it. `thumb` holds display values (0–1) for palette previews. */
class Shown(val bitmap: Bitmap, val live: Live, val scene: Scene, val thumb: FloatArray, val thumbW: Int, val thumbH: Int)

/** Renders one saved picture, off the main thread. Close it when done. */
class StillRenderer(private val capture: GlutCapture) {
    private val still by lazy { Still(capture.thermal) }
    private val visible: Bitmap? by lazy { capture.visible?.let { decode(it, 2048) } }
    private val gl = OffscreenGl()
    private val lock = Mutex()
    private var lastKey: Any? = null
    private var last: Shown? = null

    /**
     * @param mode replaces the picture's own view mode.
     * @param reuse returns the same bitmap again while only tools change; callers must not draw into it.
     */
    suspend fun render(m: GlutMeta, s: Settings, long: Int, mode: ViewMode? = null, reuse: Boolean = false): Shown = withContext(Dispatchers.Default) {
        lock.withLock {
            val live = still.process(m)
            val own = m.scene(visible != null)
            val v = m.view ?: s.view()
            val scene = own.copy(
                mode = if (visible != null) mode ?: own.mode else ViewMode.THERMAL,
                hotspot = Hotspot(BandMode.of(v.hotspotMode), v.hotspotLow, v.hotspotHigh), alpha = v.blend, edges = v.edges,
                pip = Pip(v.pipX, v.pipY, v.pipSize, v.pipThermal), split = v.split, edgeColor = parseColor(v.edgeColor), tint = v.tint,
            ).let { it.copy(stacked = it.mode == ViewMode.SIDE && it.transform.aspect >= 1f, swapped = it.mode.key in v.swapped) }
            val key = listOf(m.copy(tools = emptyList(), title = "", notes = ""), long, scene.mode, v)
            val old = last
            if (reuse && old != null && key == lastKey) return@withLock Shown(old.bitmap, live, old.scene, old.thumb, old.thumbW, old.thumbH)
            val (w, h) = sizeFor(scene.aspect, long)
            val b = gl.render(still.display, live.lo, live.hi, visible, scene, w, h)
            val tw = if (scene.transform.swapped) 54 else 72
            val th = if (scene.transform.swapped) 72 else 54
            val back = scene.transform.sensorToDisplay.inverse()
            val thumb = FloatArray(tw * th) {
                val x = (it % tw + 0.5f) / tw
                val y = (it / tw + 0.5f) / th
                val sx = (back.x(x, y) * W).toInt().coerceIn(0, W - 1)
                val sy = (back.y(x, y) * H).toInt().coerceIn(0, H - 1)
                still.display[2 * (sy * W + sx)].coerceIn(0f, 1f)
            }
            Shown(b, live, scene, thumb, tw, th).also { if (reuse) { last = it; lastKey = key } }
        }
    }

    fun close() { gl.close() }

    companion object {
        /** Decodes no larger than needed; null when the data is not a picture. */
        fun decode(jpeg: ByteArray, max: Int): Bitmap? = try {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
            if (o.outWidth <= 0 || o.outHeight <= 0) null else {
                var k = 1
                while (maxOf(o.outWidth, o.outHeight) / k > max) k *= 2
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = k })
            }
        } catch (_: OutOfMemoryError) { null }
    }
}

/** Draws markers, tools, colour bar and caption into the rendered bitmap. */
fun Shown.paint(marks: Marks, tools: List<Tool>, unit: TempUnit, caption: String = "", overlay: Boolean = true) {
    val c = Canvas(bitmap)
    val r = RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat())
    val p = OverlayPainter(maxOf(bitmap.width, bitmap.height) / 480f)
    if (overlay && scene.mode != ViewMode.VISIBLE) {
        val taken = listOfNotNull(p.barArea(r, live, unit), p.watermarkArea(r, caption))
        thermalRect(scene, r)?.let { p.draw(c, it, scene.transform.sensorToDisplay, live, OverlayOptions(unit, marks.centre, marks.hot, marks.cold, tools), taken) }
        p.colourBar(c, r, scene.palette, scene.inverted, live, unit)
    }
    p.watermark(c, r, caption)
}

/** A copy that lies as the picture does on the screen. */
fun Bitmap.turned(t: VisibleTurn): Bitmap {
    val m = Matrix().apply { postRotate(t.quarter * 90f); if (t.mirror) postScale(-1f, 1f) }
    return Bitmap.createBitmap(this, 0, 0, width, height, m, true).copy(Bitmap.Config.ARGB_8888, true)
}

/** The line at the bottom of a photo. */
fun caption(p: GlutMeta.Photo, palette: String, emissivity: Float, date: Date): String = listOfNotNull(
    if (p.time) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(date) else null,
    if (p.palette) palette else null,
    if (p.emissivity) "ε " + Format.number(emissivity, 2) else null,
    p.place.ifBlank { null },
).joinToString("  ·  ")

private val Picture.caption get() = meta.photo?.let { caption(it, meta.palette, meta.environment.emissivity, date) }.orEmpty()

/** Several pictures in one file. */
fun sideBySide(parts: List<Bitmap>): Bitmap {
    val across = parts[0].height >= parts[0].width
    val gap = 8
    val w = if (across) parts.sumOf { it.width } + gap * (parts.size - 1) else parts.maxOf { it.width }
    val h = if (across) parts.maxOf { it.height } else parts.sumOf { it.height } + gap * (parts.size - 1)
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    c.drawColor(0xFF000000.toInt())
    var at = 0f
    for (p in parts) {
        c.drawBitmap(p, if (across) at else 0f, if (across) 0f else at, null)
        at += (if (across) p.width else p.height) + gap
    }
    return out
}

/** One line of the measurement table; `min` and `max` only for tools with an extent. */
class Measurement(
    val name: String, val tool: Tool?, val value: Float, val prefix: String = "",
    val min: Float? = null, val minPrefix: String = "", val max: Float? = null, val maxPrefix: String = "", val emissivity: Float,
)

fun measurements(c: Context, live: Live, m: GlutMeta): List<Measurement> {
    val e = m.environment.emissivity
    return listOf(
        Measurement(c.getString(R.string.gallery_centre), null, live.centre, live.prefix.centre, emissivity = e),
        Measurement(c.getString(R.string.gallery_max), null, live.hot, live.prefix.hot, emissivity = e),
        Measurement(c.getString(R.string.gallery_min), null, live.cold, live.prefix.cold, emissivity = e),
        Measurement(c.getString(R.string.gallery_avg), null, live.average, emissivity = e),
    ) + live.tools.filter { r -> m.tools.any { it.id == r.tool.id } }.map { r: ToolReading ->
        val own = r.tool.emissivity ?: e
        val name = Format.label(r.tool, m.tools)
        if (r.tool.type == ToolType.SPOT) Measurement(name, r.tool, r.avg, r.maxPrefix.ifEmpty { r.minPrefix }, emissivity = own)
        else Measurement(name, r.tool, r.avg, "", r.min, r.minPrefix, r.max, r.maxPrefix, own)
    }
}

enum class ExportFormat(val ext: String, val mime: String) {
    JPEG("jpg", "image/jpeg"), PNG("png", "image/png"), PDF("pdf", "application/pdf"),
    VALUES("csv", "text/csv"), MATRIX("csv", "text/csv"), GLUT("glut", "application/octet-stream");

    val picture get() = this == JPEG || this == PNG
}

/** Turns pictures into files in the cache, from where they are shared or copied. `context` decides the language. */
class Exporter(private val context: Context, private val s: Settings) {
    private val root = File(context.cacheDir, "export")

    /** New file in a folder of its own, so that a file another app is still reading is never replaced. */
    fun file(name: String): File {
        val now = System.currentTimeMillis()
        root.listFiles()?.forEach { if (now - it.lastModified() > KEEP_MS) it.deleteRecursively() }
        val dir = File(root, now.toString() + "-" + System.nanoTime() % 1000)
        if (!dir.mkdirs() && !dir.isDirectory) throw IOException("no cache folder")
        return File(dir, name)
    }

    suspend fun create(p: Picture, format: ExportFormat, overlay: Boolean, marks: Marks): File = withContext(Dispatchers.IO) {
        val base = baseName(p.meta.title, p.id)
        val f = file(
            when (format) {
                ExportFormat.MATRIX -> base + "-" + context.getString(R.string.gallery_file_matrix)
                ExportFormat.VALUES -> base + "-" + context.getString(R.string.gallery_file_values)
                else -> base
            } + "." + format.ext,
        )
        when (format) {
            ExportFormat.JPEG, ExportFormat.PNG -> {
                val b = bitmap(p, overlay, marks, 1920)
                f.outputStream().buffered().use { b.writeTo(it, if (format == ExportFormat.PNG) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG) }
            }
            ExportFormat.PDF -> f.outputStream().buffered().use { report(p, overlay, marks, it) }
            ExportFormat.VALUES -> f.outputStream().buffered().use { values(p, it) }
            ExportFormat.MATRIX -> f.outputStream().buffered().use { matrix(p, it) }
            ExportFormat.GLUT -> {
                val c = GlutCapture(p.meta, p.capture.thermal, preview(p, marks), p.capture.visible)
                f.outputStream().buffered().use { GlutFile.write(it, c) }
            }
        }
        f
    }

    /** The picture as preview.jpg, in the layout the photo was taken with. */
    suspend fun preview(p: Picture, marks: Marks): ByteArray {
        val about = p.meta.photo ?: GlutMeta.Photo()
        val raw = if (about.kind == "visible") p.capture.visible?.let { StillRenderer.decode(it, 2048) } else null
        val b = if (raw != null) withContext(Dispatchers.Default) {
            raw.turned(p.meta.scene(true).visibleTurned).also { OverlayPainter(maxOf(it.width, it.height) / 480f).watermark(Canvas(it), RectF(0f, 0f, it.width.toFloat(), it.height.toFloat()), p.caption) }
        } else if (about.kind == "composite") {
            val r = StillRenderer(p.capture)
            try {
                val own = ViewMode.of(p.meta.viewMode)
                val modes = if (p.capture.visible == null) listOf(ViewMode.THERMAL)
                    else listOf(ViewMode.THERMAL, ViewMode.VISIBLE, if (own == ViewMode.FUSION || own == ViewMode.HOTSPOT) own else ViewMode.EDGES)
                val parts = modes.map { r.render(p.meta, s, 1024, it) }
                withContext(Dispatchers.Default) {
                    parts[0].paint(marks, p.meta.tools, s.unit, p.caption, about.overlay)
                    sideBySide(parts.map { it.bitmap })
                }
            } finally { r.close() }
        } else bitmap(p, about.overlay, marks, 1440, if (about.kind == "thermal") ViewMode.THERMAL else null)
        return withContext(Dispatchers.Default) { b.jpeg() }
    }

    private suspend fun bitmap(p: Picture, overlay: Boolean, marks: Marks, long: Int, mode: ViewMode? = null): Bitmap {
        val r = StillRenderer(p.capture)
        try {
            val shown = r.render(p.meta, s, long, mode)
            withContext(Dispatchers.Default) { shown.paint(marks, p.meta.tools, s.unit, p.caption, overlay) }
            return shown.bitmap
        } finally { r.close() }
    }

    private fun Bitmap.writeTo(o: OutputStream, f: Bitmap.CompressFormat) { if (!compress(f, 95, o)) throw IOException("picture not written") }

    suspend fun picture(b: Bitmap, name: String): File = withContext(Dispatchers.IO) {
        file("$name.jpg").also { f -> f.outputStream().buffered().use { b.writeTo(it, Bitmap.CompressFormat.JPEG) } }
    }

    // ---- CSV -------------------------------------------------------------------------------------------

    private val csv = Csv()

    /** 192 rows of 256 temperatures in sensor orientation, nothing else, so that spreadsheets open it directly. */
    private fun matrix(p: Picture, o: OutputStream) {
        val table = RadiometricLut().apply { update(p.meta.params()) }.table
        val w = o.writer()
        val line = StringBuilder(W * 8)
        for (y in 0 until H) {
            line.setLength(0)
            for (x in 0 until W) {
                if (x > 0) line.append(csv.separator)
                csv.decimal(line, Format.convert(table[p.capture.thermal[y * W + x].toInt() and 0xFFFF], s.unit))
            }
            w.append(line.append("\r\n"))
        }
        w.flush()
    }

    private suspend fun values(p: Picture, o: OutputStream) {
        val live = withContext(Dispatchers.Default) { live(p) }
        val w = o.writer()
        w.append(Csv.BOM)
        val unit = Format.symbol(s.unit)
        fun row(cells: List<String>) { w.append(cells.joinToString(csv.separator.toString())).append("\r\n") }
        row(listOf(
            csv.text(context.getString(R.string.gallery_col_name)), csv.text(context.getString(R.string.gallery_col_type)),
            csv.text(context.getString(R.string.gallery_col_value) + " ($unit)"), csv.text(context.getString(R.string.gallery_min) + " ($unit)"),
            csv.text(context.getString(R.string.gallery_max) + " ($unit)"), csv.text(context.getString(R.string.gallery_emissivity)), csv.text(context.getString(R.string.gallery_col_outside)),
        ))
        fun num(v: Float?) = if (v == null) "" else csv.decimal(Format.convert(v, s.unit))
        for (m in measurements(context, live, p.meta)) row(listOf(
            csv.text(m.name), csv.text(m.tool?.let { context.getString(typeName(it.type)) }.orEmpty()), num(m.value), num(m.min), num(m.max),
            csv.decimal(m.emissivity),
            // Numbers stay numbers; what the sensor could not measure is said next to them.
            csv.text(listOf("" to m.prefix, context.getString(R.string.gallery_min) + " " to m.minPrefix, context.getString(R.string.gallery_max) + " " to m.maxPrefix)
                .filter { it.second.isNotEmpty() }.joinToString(", ") { it.first + it.second }),
        ))
        w.flush()
    }

    private fun live(p: Picture): Live = Still(p.capture.thermal).process(p.meta)

    // ---- PDF -------------------------------------------------------------------------------------------

    private suspend fun report(p: Picture, overlay: Boolean, marks: Marks, o: OutputStream) {
        val r = StillRenderer(p.capture)
        val thermal: Shown
        val visible: Bitmap?
        try {
            thermal = r.render(p.meta, s, 1440)
            visible = if (p.capture.visible != null && thermal.scene.mode != ViewMode.VISIBLE)
                r.render(p.meta, s, 1200, ViewMode.VISIBLE).takeIf { it.scene.mode == ViewMode.VISIBLE }?.bitmap else null
        } finally { r.close() }
        if (overlay) thermal.paint(marks, p.meta.tools, s.unit)
        Report(context).write(o, p, thermal, visible, measurements(context, thermal.live, p.meta), s.unit)
    }

    companion object {
        const val AUTHORITY = BuildInfo.FILES
        private const val KEEP_MS = 24 * 3600_000L

        fun baseName(title: String, id: String): String =
            title.map { if (it.isISOControl() || it in "\\/:*?\"<>|") ' ' else it }.joinToString("").trim().take(60).trim(' ', '.').ifEmpty { "Glut-$id" }

        fun typeName(t: ToolType) = when (t) {
            ToolType.SPOT -> R.string.gallery_tool_spot
            ToolType.LINE -> R.string.gallery_tool_line
            ToolType.RECT -> R.string.gallery_tool_rect
            ToolType.ELLIPSE -> R.string.gallery_tool_ellipse
            ToolType.POLYGON -> R.string.gallery_tool_polygon
        }

        /** Opens the share sheet. `files`: file and the name others see. */
        fun share(activity: Context, files: List<Pair<File, String>>, mime: String) {
            if (files.isEmpty()) return
            val uris = files.map { (f, name) -> FileProvider.getUriForFile(activity, AUTHORITY, f, name) }
            val i = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).setType(mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (uris.size == 1) i.putExtra(Intent.EXTRA_STREAM, uris[0]) else i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList<Uri>(uris))
            // The permission for the receiving app travels with the clip data.
            i.clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            activity.startActivity(Intent.createChooser(i, null))
        }

        fun dateTime(d: Date): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(d)

        /** Two pictures next to each other with their names and a table below. */
        fun comparison(a: Bitmap, b: Bitmap, titles: List<Pair<String, String>>, table: List<List<String>>): Bitmap {
            val h = 900
            val wa = a.width * h / a.height
            val wb = b.width * h / b.height
            val pad = 36f
            val gap = 24f
            val head = 96f
            val row = 52f
            val width = (wa + wb + 2 * pad + gap).toInt()
            val height = (pad + head + h + 24 + row * table.size + pad).toInt()
            val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            c.drawColor(0xFF111112.toInt())
            val image = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            val bold = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF2EFEE.toInt(); textSize = 34f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); fontFeatureSettings = "tnum" }
            val quiet = TextPaint(bold).apply { color = 0xFFB9B2AE.toInt(); textSize = 27f; typeface = Typeface.create("sans-serif", Typeface.NORMAL) }
            val lefts = floatArrayOf(pad, pad + wa + gap)
            for ((i, t) in titles.take(2).withIndex()) {
                val w = if (i == 0) wa else wb
                c.drawText(TextUtils.ellipsize(t.first, bold, w.toFloat(), TextUtils.TruncateAt.END).toString(), lefts[i], pad + 30, bold)
                c.drawText(TextUtils.ellipsize(t.second, quiet, w.toFloat(), TextUtils.TruncateAt.END).toString(), lefts[i], pad + 68, quiet)
                c.drawBitmap(if (i == 0) a else b, null, RectF(lefts[i], pad + head, lefts[i] + w, pad + head + h), image)
            }
            val right = width - pad
            val col = (right - pad) / 5f
            for ((n, cells) in table.withIndex()) {
                val y = pad + head + h + 24 + row * n + 36
                for ((k, t) in cells.withIndex()) {
                    val paint = if (n == 0 || k == 0) quiet else bold
                    if (k == 0) c.drawText(t, pad, y, paint) else c.drawText(t, right - col * (cells.size - 1 - k) - paint.measureText(t), y, paint)
                }
            }
            return out
        }
    }
}

/** A4 report, built from blocks that are spread over as many pages as needed. */
private class Report(private val context: Context) {
    private class Block(val height: Float, val keep: Float = 0f, val space: Boolean = false, val header: Block? = null, val draw: (Canvas, Float) -> Unit = { _, _ -> })

    private val blocks = ArrayList<Block>()
    private val regular = Typeface.create("sans-serif", Typeface.NORMAL)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private fun paint(size: Float, ink: Int, face: Typeface = regular) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { textSize = size; color = ink; typeface = face; fontFeatureSettings = "tnum" }
    private val title = paint(22f, INK, medium)
    private val over = paint(9.5f, ACCENT, medium)
    private val heading = paint(12f, INK, medium)
    private val body = paint(10f, INK)
    private val strong = paint(10f, INK, medium)
    private val quiet = paint(9f, QUIET)
    private val rule = Paint().apply { color = RULE; strokeWidth = 0.6f }
    private val image = Paint(Paint.FILTER_BITMAP_FLAG)

    fun write(o: OutputStream, p: Picture, thermal: Shown, visible: Bitmap?, table: List<Measurement>, unit: TempUnit) {
        val kind = context.getString(R.string.gallery_report)
        val m = p.meta
        if (m.title.isNotBlank()) { line(kind, over, 15f) }
        paragraph(m.title.ifBlank { kind }, title, 1.1f)
        space(3f)
        line(Exporter.dateTime(p.date), quiet, 14f)
        space(12f)
        picture(thermal.bitmap, 330f)
        visible?.let { space(10f); line(context.getString(R.string.gallery_visible_picture), quiet, 15f, keep = 240f); picture(it, 240f) }

        heading(context.getString(R.string.gallery_measurements))
        val head = row(listOf(context.getString(R.string.gallery_col_name), context.getString(R.string.gallery_col_value), context.getString(R.string.gallery_min), context.getString(R.string.gallery_max), "ε"), quiet, quiet)
        blocks += Block(head.height, 20f, draw = head.draw)
        for (r in table) blocks += row(
            listOf(
                r.name, Format.temp(r.value, unit, r.prefix), r.min?.let { Format.temp(it, unit, r.minPrefix) }.orEmpty(),
                r.max?.let { Format.temp(it, unit, r.maxPrefix) }.orEmpty(), Format.number(r.emissivity, 2),
            ), body, strong, head,
        )

        heading(context.getString(R.string.gallery_parameters))
        val e = m.environment
        val live = thermal.live
        pairs(buildList {
            add(R.string.gallery_emissivity to Format.number(e.emissivity, 2))
            add(R.string.gallery_distance to Format.number(e.distance, 2) + "\u202Fm")
            add(R.string.gallery_ambient to Format.temp(e.ambientC, unit))
            add(R.string.gallery_reflected to Format.temp(e.reflectedC, unit))
            e.tau?.let { add(R.string.gallery_tau to Format.number(it, 2)) }
            if (m.correction.gain != 1f || m.correction.offset != 0f) add(R.string.gallery_correction to correctionText(m.correction, unit))
            add(R.string.gallery_range to Format.value(live.lo, unit, live.prefix.lo) + " – " + Format.temp(live.hi, unit, live.prefix.hi))
            add(R.string.gallery_palette to m.palette)
            add(R.string.gallery_gain to context.getString(if (live.highGain) R.string.gallery_gain_high else R.string.gallery_gain_low))
            if (m.device.isNotBlank()) add(R.string.gallery_device to m.device)
        })

        if (m.notes.isNotBlank()) {
            heading(context.getString(R.string.gallery_notes))
            paragraph(m.notes.trim().take(20_000), body, 1.3f)
        }
        render(o, m.title.ifBlank { kind })
    }

    private fun space(h: Float) { blocks += Block(h, space = true) }

    private fun line(t: String, p: TextPaint, h: Float, keep: Float = 0f) {
        val s = fit(t, p, WIDTH)
        blocks += Block(h, keep) { c, y -> c.drawText(s, LEFT, y + h - 4.5f, p) }
    }

    private fun heading(t: String) { space(20f); line(t, heading, 20f, keep = 45f) }

    private fun paragraph(t: String, p: TextPaint, spacing: Float) {
        val l = StaticLayout.Builder.obtain(t, 0, t.length, p, WIDTH.toInt()).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, spacing).setIncludePad(false).build()
        for (i in 0 until l.lineCount) {
            val top = l.getLineTop(i).toFloat()
            val h = l.getLineBottom(i) - top
            blocks += Block(h) { c, y ->
                c.save()
                c.clipRect(LEFT - 2, y, RIGHT + 2, y + h)
                c.translate(LEFT, y - top)
                l.draw(c)
                c.restore()
            }
        }
    }

    private fun picture(b: Bitmap, max: Float) {
        val k = minOf(WIDTH / b.width, max / b.height)
        val w = b.width * k
        val h = b.height * k
        blocks += Block(h) { c, y -> c.drawBitmap(b, null, RectF(LEFT, y, LEFT + w, y + h), image) }
    }

    /** Name on the left, numbers right-aligned in fixed columns. */
    private fun row(cells: List<String>, first: TextPaint, rest: TextPaint, header: Block? = null): Block {
        val s = fit(cells[0], first, COLUMNS[0] - LEFT - 80f)
        return Block(19f, header = header) { c, y ->
            c.drawText(s, LEFT, y + 13f, first)
            for (i in 1 until cells.size) c.drawText(cells[i], COLUMNS[i - 1] - rest.measureText(cells[i]), y + 13f, rest)
            c.drawLine(LEFT, y + 19f, RIGHT, y + 19f, rule)
        }
    }

    private fun pairs(list: List<Pair<Int, String>>) {
        val half = (WIDTH - 24f) / 2
        list.chunked(2).forEach { two ->
            val texts = two.map { (k, v) ->
                val value = fit(v, strong, half * 0.62f)
                fit(context.getString(k), quiet, half - strong.measureText(value) - 8f) to value
            }
            blocks += Block(19f) { c, y ->
                texts.forEachIndexed { i, (k, v) ->
                    val x = LEFT + i * (half + 24f)
                    c.drawText(k, x, y + 13f, quiet)
                    c.drawText(v, x + half - strong.measureText(v), y + 13f, strong)
                    c.drawLine(x, y + 19f, x + half, y + 19f, rule)
                }
            }
        }
    }

    private fun fit(t: String, p: TextPaint, w: Float) = TextUtils.ellipsize(t.replace('\n', ' '), p, w, TextUtils.TruncateAt.END).toString()

    private fun render(o: OutputStream, name: String) {
        val pages = ArrayList<ArrayList<Pair<Block, Float>>>()
        var page = ArrayList<Pair<Block, Float>>()
        var y = TOP
        for (b in blocks) {
            if (page.isNotEmpty() && y + b.height + (if (b.space) 0f else b.keep) > BOTTOM) {
                pages.add(page)
                page = ArrayList()
                y = TOP
                b.header?.let { page.add(it to y); y += it.height }
            }
            if (b.space && page.isEmpty()) continue
            page.add(b to y)
            y += b.height
        }
        if (page.isNotEmpty()) pages.add(page)
        val pdf = PdfDocument()
        try {
            pages.forEachIndexed { i, content ->
                val sheet = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, i + 1).create())
                val c = sheet.canvas
                content.forEach { (b, at) -> b.draw(c, at) }
                c.drawLine(LEFT, 796f, RIGHT, 796f, rule)
                val number = context.getString(R.string.gallery_page, i + 1, pages.size)
                c.drawText(number, RIGHT - quiet.measureText(number), 811f, quiet)
                c.drawText(fit("Glut  ·  $name", quiet, WIDTH - 110f), LEFT, 811f, quiet)
                pdf.finishPage(sheet)
            }
            pdf.writeTo(o)
        } finally { pdf.close() }
    }

    private companion object {
        const val LEFT = 50f
        const val RIGHT = 545f
        const val WIDTH = RIGHT - LEFT
        const val TOP = 52f
        const val BOTTOM = 782f
        val COLUMNS = floatArrayOf(300f, 392f, 484f, 545f)
        const val INK = 0xFF1C1B1B.toInt()
        const val QUIET = 0xFF6E6763.toInt()
        const val ACCENT = 0xFFB2410E.toInt()
        const val RULE = 0xFFDCD5D1.toInt()
    }
}

/** "× 1,020  + 1,5 K" */
fun correctionText(c: GlutMeta.Correction, unit: TempUnit): String = listOfNotNull(
    if (c.gain != 1f) "×\u202F" + Format.number(c.gain, 3) else null,
    if (c.offset != 0f) (if (c.offset < 0) "−" else "+") + "\u202F" + Format.delta(abs(c.offset), unit) else null,
).joinToString("  ")
