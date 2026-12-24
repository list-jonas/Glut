package dev.listjonas.glut.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable
data class GlutMeta(
    val version: Int = 1,
    val created: String = "",
    val width: Int = W,
    val height: Int = H,
    val gain: String = "high",
    val environment: Env = Env(),
    val correction: Correction = Correction(),
    val palette: String = "Iron",
    val inverted: Boolean = false,
    val range: Range = Range(),
    val isotherm: Iso = Iso(),
    val tools: List<Tool> = emptyList(),
    val rotation: Int = 0,
    val mirrorH: Boolean = false,
    val mirrorV: Boolean = false,
    val viewMode: String = "thermal",
    val title: String = "",
    val notes: String = "",
    val device: String = "",
    val app: String = "",
    val alignment: Align? = null,
    /** Colours of a user palette, so the picture looks the same elsewhere. */
    val paletteStops: List<UserPalette.Stop>? = null,
    /** How far the phone camera's picture is turned clockwise relative to the thermal one, in degrees, and then mirrored. `alignment.matrix` contains it already. */
    val visibleRotation: Int = 0,
    val visibleMirror: Boolean = false,
    /** How thermal and visible picture are combined. Null in files of version 1.0.0: then the reader decides. */
    val view: View? = null,
    /** How preview.jpg was made, so that it can be made again after a change. Null in files of version 1.0.0. */
    val photo: Photo? = null,
    /** How the thermal picture was processed for display. Null in files before version 1.0.3: then the defaults apply. */
    val image: Image? = null,
) {
    /** `tone`: linear, histogram or detail; `upscale`: nearest, bilinear or bicubic; `noise` of the stored counts in kelvin, 0 = unknown. */
    @Serializable data class Image(
        val sharpness: Float = 0.5f, val tone: String = "linear", val upscale: String = "bicubic",
        val brightness: Int = 128, val contrast: Int = 128, val noise: Float = 0f,
    )
    /** `blend` is the share of the thermal picture; inset and dividing line are fractions of the displayed picture. */
    @Serializable data class View(
        val blend: Float = 0.5f, val edges: Float = 0.6f,
        val hotspotMode: String = "above", val hotspotLow: Float = 30f, val hotspotHigh: Float = 40f,
        val pipX: Float = 0.60f, val pipY: Float = 0.05f, val pipSize: Float = 0.35f, val pipThermal: Boolean = false,
        val split: Float = 0.5f,
        /** Colour of the outlines as "#RRGGBB"; "auto": lighter and darker than the picture below. */
        val edgeColor: String = "auto",
        /** Phone camera picture in fusion and hotspot: "natural", "grey" or a colour as "#RRGGBB". */
        val tint: String = "natural",
        /** View modes (their `viewMode` keys) in which the pictures have changed places; for "pip" see `pipThermal`. */
        val swapped: List<String> = emptyList(),
    ) {
        fun swap(mode: String, on: Boolean) = copy(swapped = if (on) (swapped + mode).distinct() else swapped - mode)
    }
    /** `kind`: screen, thermal, visible or composite; `time`, `palette`, `emissivity` and `place` form the caption. */
    @Serializable data class Photo(val kind: String = "screen", val overlay: Boolean = true, val time: Boolean = false, val palette: Boolean = false, val emissivity: Boolean = false, val place: String = "")
    @Serializable data class Env(val emissivity: Float = 1f, val distance: Float = 0.25f, val ambientC: Float = 25f, val reflectedC: Float = 25f, val tau: Float? = null)
    @Serializable data class Correction(val gain: Float = 1f, val offset: Float = 0f)
    @Serializable data class Range(val min: Float = 0f, val max: Float = 50f, val auto: Boolean = true)
    @Serializable data class Iso(val mode: String = "off", val low: Float = 30f, val high: Float = 40f, val color: String = "#00E676", val solid: Boolean = true)
    /** `matrix` maps unrotated thermal coordinates (0–1) to visible.jpg coordinates: x' = m0·x + m2·y + m4, y' = m1·x + m3·y + m5. */
    @Serializable data class Align(val scale: Float = 1f, val x: Float = 0f, val y: Float = 0f, val rotation: Float = 0f, val matrix: List<Float> = emptyList())
}

class GlutCapture(val meta: GlutMeta, val thermal: ShortArray, val preview: ByteArray, val visible: ByteArray?)

/** "#RRGGBB" as an opaque colour, null for anything else. */
fun parseColor(s: String): Int? = if (s.length == 7 && s[0] == '#') s.drop(1).toIntOrNull(16)?.takeIf { s[1] != '-' && s[1] != '+' }?.let { it or (0xFF shl 24) } else null
fun colorText(c: Int) = "#%06X".format(java.util.Locale.ROOT, c and 0xFFFFFF)

object GlutFile {
    val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; isLenient = true; encodeDefaults = true; allowSpecialFloatingPointValues = true }
    private const val MAX_META = 1 shl 20
    private const val MAX_PICTURE = 20 shl 20
    private const val MAX_ENTRIES = 32

    fun write(out: OutputStream, c: GlutCapture) {
        ZipOutputStream(out).use { z ->
            z.entry("meta.json", json.encodeToString(GlutMeta.serializer(), c.meta.cleaned()).toByteArray(), false)
            val b = ByteBuffer.allocate(c.thermal.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            b.asShortBuffer().put(c.thermal)
            z.entry("thermal.u16", b.array(), false)
            z.entry("preview.jpg", c.preview, true)
            c.visible?.let { z.entry("visible.jpg", it, true) }
        }
    }

    fun read(input: InputStream): GlutCapture {
        var meta: GlutMeta? = null
        var thermal: ByteArray? = null
        var preview: ByteArray? = null
        var visible: ByteArray? = null
        ZipInputStream(input).use { z ->
            var entries = 0
            while (true) {
                val e = z.nextEntry ?: break
                if (++entries > MAX_ENTRIES) throw IOException("too many entries")
                when {
                    e.name == "meta.json" && meta == null -> meta = decodeMeta(z.limited(MAX_META).decodeToString())
                    e.name == "thermal.u16" && thermal == null -> thermal = z.limited(N * 2)
                    e.name == "preview.jpg" && preview == null -> preview = z.limited(MAX_PICTURE)
                    e.name == "visible.jpg" && visible == null -> visible = z.limited(MAX_PICTURE)
                    else -> z.skipEntry()
                }
            }
        }
        val m = meta ?: throw IOException("meta.json missing")
        val t = thermal ?: throw IOException("thermal.u16 missing")
        if (m.width != W || m.height != H || t.size != N * 2) throw IOException("unsupported picture size")
        val s = ShortArray(N)
        ByteBuffer.wrap(t).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(s)
        return GlutCapture(m, s, preview ?: ByteArray(0), visible)
    }

    private fun decodeMeta(text: String): GlutMeta = try {
        val o = json.parseToJsonElement(text) as? JsonObject ?: throw IOException("meta.json is broken")
        json.decodeFromJsonElement(GlutMeta.serializer(), JsonObject(o - "tools")).copy(tools = decodeTools(o["tools"])).cleaned()
    } catch (e: IllegalArgumentException) {
        throw IOException("meta.json is broken", e)
    } catch (e: StackOverflowError) {
        throw IOException("meta.json is broken", e)
    }

    /** One by one: a tool of an unknown type or without sensible points must not cost the whole file. */
    fun decodeTools(e: JsonElement?): List<Tool> = (e as? JsonArray).orEmpty().asSequence()
        .mapNotNull { t -> runCatching { json.decodeFromJsonElement(Tool.serializer(), t) }.getOrNull() }
        .filter { it.valid }.distinctBy { it.id }.take(Tool.MAX_TOOLS)
        .map { t -> if (t.emissivity == null || t.emissivity in 0.01f..1f) t else t.copy(emissivity = null) }.toList()

    /** Replaces numbers nobody can calculate with by their defaults. */
    private fun GlutMeta.cleaned(): GlutMeta {
        fun Float.or(d: Float) = if (isFinite()) this else d
        val c = correction
        return copy(
            environment = environment.run {
                GlutMeta.Env(emissivity.or(1f).coerceIn(0.01f, 1f), distance.or(0.25f), ambientC.or(25f), reflectedC.or(25f), tau?.takeIf { it.isFinite() })
            },
            correction = if (c.gain.isFinite() && c.gain > 0f && c.offset.isFinite()) c else GlutMeta.Correction(),
            range = if (range.min.isFinite() && range.max.isFinite()) range else GlutMeta.Range(),
            isotherm = isotherm.copy(low = isotherm.low.or(30f), high = isotherm.high.or(40f)),
            alignment = alignment?.takeIf { a -> a.matrix.all { it.isFinite() } && a.scale.isFinite() && a.x.isFinite() && a.y.isFinite() && a.rotation.isFinite() },
            view = view?.run {
                val d = GlutMeta.View()
                val size = pipSize.or(d.pipSize).coerceIn(0.2f, 0.7f)
                copy(
                    blend = blend.or(d.blend).coerceIn(0f, 1f), edges = edges.or(d.edges).coerceIn(0f, 1f), split = split.or(d.split).coerceIn(0.05f, 0.95f),
                    hotspotLow = hotspotLow.or(d.hotspotLow), hotspotHigh = hotspotHigh.or(d.hotspotHigh),
                    pipSize = size, pipX = pipX.or(d.pipX).coerceIn(0f, 1f - size), pipY = pipY.or(d.pipY).coerceIn(0f, 1f - size),
                    edgeColor = if (parseColor(edgeColor) != null) edgeColor else d.edgeColor, tint = if (tint == "grey" || parseColor(tint) != null) tint else d.tint,
                    swapped = swapped.distinct().take(8),
                )
            },
            image = image?.run { copy(sharpness = sharpness.or(0.5f).coerceIn(0f, 1f), brightness = brightness.coerceIn(0, 255), contrast = contrast.coerceIn(0, 255), noise = noise.or(0f).coerceIn(0f, 5f)) },
            paletteStops = paletteStops?.filter { it.pos in 0f..1f }?.take(16),
        )
    }

    private fun ZipOutputStream.entry(name: String, data: ByteArray, stored: Boolean) {
        val e = ZipEntry(name)
        if (stored) {
            e.method = ZipEntry.STORED
            e.size = data.size.toLong()
            e.compressedSize = data.size.toLong()
            e.crc = CRC32().apply { update(data) }.value
        }
        putNextEntry(e); write(data); closeEntry()
    }

    private fun InputStream.limited(max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val b = ByteArray(16384)
        while (true) {
            val n = read(b)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > max) throw IOException("entry too large")
            out.write(b, 0, n)
        }
    }

    /** nextEntry() would unpack an unknown entry completely, however large it is. */
    private fun InputStream.skipEntry() {
        val b = ByteArray(16384)
        var total = 0
        while (true) {
            val n = read(b)
            if (n < 0) return
            total += n
            if (total > MAX_PICTURE) throw IOException("entry too large")
        }
    }
}
