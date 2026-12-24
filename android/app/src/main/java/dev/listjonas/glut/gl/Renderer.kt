package dev.listjonas.glut.gl

import android.graphics.Bitmap
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import dev.listjonas.glut.core.Affine
import dev.listjonas.glut.core.H
import dev.listjonas.glut.core.N
import dev.listjonas.glut.core.Palette
import dev.listjonas.glut.core.W
import dev.listjonas.glut.core.parseColor
import dev.listjonas.glut.data.BandMode
import dev.listjonas.glut.data.Upscale
import dev.listjonas.glut.data.ViewMode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer

/** Enlargement of the thermal picture before it is drawn. */
private const val FINE = 4

/** Draws a [Scene] into the current surface. Lives on one GL thread. */
internal class Renderer(private val external: Boolean) {
    private val program = link(Shader.VERTEX, Shader.fragment(external))
    private val enlarge = link(Shader.VERTEX, Shader.ENLARGE)
    private val overlayProgram = link(Shader.VERTEX, Shader.OVERLAY_FRAGMENT)
    private val locations = HashMap<String, Int>()
    private val tex = IntArray(5) // thermal, palette, visible, overlay, enlarged thermal
    private val fbo = IntArray(1)
    /** Factor and offset of the values in the enlarged picture. */
    private var code = floatArrayOf(1f, 0f)
    private var stale = true
    private val vao = IntArray(1)
    private val upload: FloatBuffer = ByteBuffer.allocateDirect(N * 8).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val paletteBuffer: IntBuffer = ByteBuffer.allocateDirect(1024).order(ByteOrder.nativeOrder()).asIntBuffer()
    private var boundPalette: Palette? = null
    private var overlaySize = 0 to 0
    private var lo = 0f
    private var hi = 1f
    private val m3 = FloatArray(9)
    /** Transform of the visible texture as delivered by SurfaceTexture. */
    val visibleMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    var hasVisible = false
    var visibleW = 1280
    var visibleH = 960
    var hasThermal = false
        private set

    val visibleTexture get() = tex[2]

    init {
        GLES30.glGenTextures(5, tex, 0)
        GLES30.glGenVertexArrays(1, vao, 0)
        GLES30.glBindVertexArray(vao[0])
        bind(0, GLES30.GL_TEXTURE_2D, tex[0], GLES30.GL_LINEAR)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RG16F, W, H)
        bind(1, GLES30.GL_TEXTURE_2D, tex[1], GLES30.GL_LINEAR)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, 256, 1)
        bind(2, target, tex[2], GLES30.GL_LINEAR)
        bind(3, GLES30.GL_TEXTURE_2D, tex[3], GLES30.GL_LINEAR)
        GLES30.glGenFramebuffers(1, fbo, 0)
        val e = GLES30.glGetString(GLES30.GL_EXTENSIONS).orEmpty()
        if (!(("GL_EXT_color_buffer_half_float" in e || "GL_EXT_color_buffer_float" in e) && target(GLES30.GL_R16F))) {
            // Every GLES 3 device can draw into this one: 1024 steps for a little more than the visible range.
            GLES30.glDeleteTextures(1, tex, 4)
            GLES30.glGenTextures(1, tex, 4)
            code = floatArrayOf(1 / 1.5f, 0.25f / 1.5f)
            check(target(GLES30.GL_RGB10_A2)) { "no render target" }
        }
    }

    private fun target(format: Int): Boolean {
        bind(4, GLES30.GL_TEXTURE_2D, tex[4], GLES30.GL_LINEAR)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, format, FINE * W, FINE * H)
        return into(fbo[0]) {
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex[4], 0)
            GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE
        }
    }

    private fun <T> into(f: Int, block: () -> T): T {
        val before = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_FRAMEBUFFER_BINDING, before, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f)
        try { return block() } finally { GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, before[0]) }
    }

    /** The expensive part of the enlargement, once for every new thermal picture. */
    private fun enlarge() {
        stale = false
        into(fbo[0]) {
            GLES30.glViewport(0, 0, FINE * W, FINE * H)
            GLES30.glUseProgram(enlarge)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
            GLES30.glUniform1i(GLES30.glGetUniformLocation(enlarge, "uThermal"), 0)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(enlarge, "uCode"), code[0], code[1])
            GLES30.glUniform1f(GLES30.glGetUniformLocation(enlarge, "uFlip"), 1f) // first row first, as in the thermal texture
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }
    }

    private val target get() = if (external) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES30.GL_TEXTURE_2D

    private fun bind(unit: Int, target: Int, t: Int, filter: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(target, t)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, filter)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, filter)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    /** `data` is interleaved display/linear, see ToneMapper. */
    fun setThermal(data: FloatArray, lo: Float, hi: Float) {
        this.lo = lo; this.hi = hi
        upload.clear(); upload.put(data); upload.flip()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, W, H, GLES30.GL_RG, GLES30.GL_FLOAT, upload)
        hasThermal = true
        stale = true
    }

    fun clearThermal() { hasThermal = false }

    fun setVisible(b: Bitmap?) {
        hasVisible = b != null
        if (b == null) return
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[2])
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, b, 0)
        visibleW = b.width; visibleH = b.height
        // Bitmap rows start at the top.
        Matrix.setIdentityM(visibleMatrix, 0)
        visibleMatrix[5] = -1f; visibleMatrix[13] = 1f
    }

    private fun u(name: String) = locations.getOrPut(name) { GLES30.glGetUniformLocation(program, name) }

    fun draw(s: Scene, x: Int, y: Int, w: Int, h: Int, flip: Boolean = false) {
        if (stale && s.upscale == Upscale.BICUBIC) enlarge()
        GLES30.glViewport(x, y, w, h)
        GLES30.glUseProgram(program)
        if (boundPalette !== s.palette) {
            boundPalette = s.palette
            paletteBuffer.clear()
            for (c in s.palette.table) paletteBuffer.put((c and 0xFF00FF00.toInt()) or ((c shr 16) and 0xFF) or ((c and 0xFF) shl 16)) // ARGB → RGBA bytes
            paletteBuffer.flip()
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[1])
            GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, 256, 1, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, paletteBuffer)
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[1])
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2); GLES30.glBindTexture(target, tex[2])
        GLES30.glActiveTexture(GLES30.GL_TEXTURE4); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[4])
        GLES30.glUniform1i(u("uThermal"), 0)
        GLES30.glUniform1i(u("uFine"), 4)
        GLES30.glUniform2f(u("uCode"), code[0], code[1])
        GLES30.glUniform1i(u("uExact"), if (s.isotherm.mode != BandMode.OFF || s.mode == ViewMode.HOTSPOT || s.mode == ViewMode.FUSION && s.swapped) 1 else 0)
        GLES30.glUniform1i(u("uPalette"), 1)
        GLES30.glUniform1i(u("uVisible"), 2)
        GLES30.glUniform1f(u("uFlip"), if (flip) 1f else 0f)

        val t = s.transform
        mat3("uToSensor", t.sensorToDisplay.inverse())
        // displayed → upright → visible (upright) → visible in the camera's own orientation
        val natural = Affine.mirror(s.visibleMirrored, false) * Affine.quarter(s.visibleQuarter)
        mat3("uToVisible", if (s.rawVisible) natural else natural * s.visibleShown * t.view.inverse())
        GLES30.glUniformMatrix4fv(u("uTex"), 1, false, visibleMatrix, 0)
        // External pictures arrive upright in the phone's portrait orientation, bitmaps as they are.
        val portrait = external && !s.visibleDrawn
        GLES30.glUniform2f(u("uTexel"), 1f / (if (portrait) minOf(visibleW, visibleH) else visibleW), 1f / (if (portrait) maxOf(visibleW, visibleH) else visibleH))
        GLES30.glUniform1i(u("uMode"), if (s.alignView) 8 else s.mode.ordinal)
        GLES30.glUniform1i(u("uUpscale"), s.upscale.ordinal)
        GLES30.glUniform1i(u("uHasVisible"), if (hasVisible) 1 else 0)
        GLES30.glUniform1f(u("uBright"), (s.brightness - 128) / 256f)
        GLES30.glUniform1f(u("uContrast"), if (s.contrast >= 128) 1f + (s.contrast - 128) / 42f else 0.15f + 0.85f * s.contrast / 128f)
        GLES30.glUniform1i(u("uInvert"), if (s.inverted) 1 else 0)
        val span = maxOf(hi - lo, 0.01f)
        val iso = s.isotherm
        GLES30.glUniform2i(u("uIso"), iso.mode.ordinal, if (iso.solid) 1 else 0)
        thresholds("uIsoT", iso.mode, iso.low, iso.high, span)
        GLES30.glUniform3f(u("uIsoColor"), (iso.color shr 16 and 255) / 255f, (iso.color shr 8 and 255) / 255f, (iso.color and 255) / 255f)
        GLES30.glUniform1i(u("uHot"), s.hotspot.mode.ordinal)
        thresholds("uHotT", s.hotspot.mode, s.hotspot.low, s.hotspot.high, span)
        GLES30.glUniform1f(u("uAlpha"), s.alpha)
        GLES30.glUniform1f(u("uEdge"), s.edges)
        val edge = s.edgeColor ?: 0
        GLES30.glUniform4f(u("uEdgeColor"), (edge shr 16 and 255) / 255f, (edge shr 8 and 255) / 255f, (edge and 255) / 255f, if (s.edgeColor == null) 0f else 1f)
        val tint = parseColor(s.tint)
        GLES30.glUniform4f(
            u("uTint"), ((tint ?: -1) shr 16 and 255) / 255f, ((tint ?: -1) shr 8 and 255) / 255f, ((tint ?: -1) and 255) / 255f,
            if (tint != null) 2f else if (s.tint == "grey") 1f else 0f,
        )
        GLES30.glUniform4f(u("uPip"), s.pip.x, s.pip.y, s.pip.size, s.pip.size)
        GLES30.glUniform1i(u("uPipThermal"), if (s.pip.thermalInset) 1 else 0)
        GLES30.glUniform1i(u("uSwap"), if (s.swapped) 1 else 0)
        GLES30.glUniform1f(u("uSplit"), s.split)
        GLES30.glUniform1i(u("uStacked"), if (s.stacked) 1 else 0)
        GLES30.glUniform2f(u("uPx"), 1f / w, 1f / h)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    /** One threshold for "above" and "below", two for the others; in the picture's linear range. */
    private fun thresholds(name: String, mode: BandMode, low: Float, high: Float, span: Float) {
        val a = if (mode == BandMode.ABOVE) high else low
        val b = high
        GLES30.glUniform2f(u(name), (a - lo) / span, (b - lo) / span)
    }

    private fun mat3(name: String, a: Affine) {
        a.toMat3(m3)
        GLES30.glUniformMatrix3fv(u(name), 1, false, m3, 0)
    }

    fun drawOverlay(b: Bitmap, changed: Boolean, x: Int, y: Int, w: Int, h: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[3])
        val size = b.width to b.height
        if (size != overlaySize) { GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, b, 0); overlaySize = size }
        else if (changed) GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, b)
        GLES30.glViewport(x, y, w, h)
        GLES30.glUseProgram(overlayProgram)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(overlayProgram, "uOverlay"), 3)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(overlayProgram, "uFlip"), 0f)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA) // bitmaps are premultiplied
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    /** Renders into a texture and reads it back. */
    fun toBitmap(s: Scene, w: Int, h: Int): Bitmap {
        val ids = IntArray(2)
        GLES30.glGenFramebuffers(1, ids, 0)
        GLES30.glGenTextures(1, ids, 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[1])
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, w, h)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ids[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, ids[1], 0)
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        try {
            draw(s, 0, 0, w, h, flip = true)
            GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 4)
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        } finally {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glDeleteFramebuffers(1, ids, 0)
            GLES30.glDeleteTextures(1, ids, 1)
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(buf) }
    }

    fun release() {
        GLES30.glDeleteTextures(5, tex, 0)
        GLES30.glDeleteFramebuffers(1, fbo, 0)
        GLES30.glDeleteProgram(enlarge)
        GLES30.glDeleteVertexArrays(1, vao, 0)
        GLES30.glDeleteProgram(program)
        GLES30.glDeleteProgram(overlayProgram)
    }

    private fun link(v: String, f: String): Int {
        fun compile(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: " + GLES30.glGetShaderInfoLog(s) }
            return s
        }
        val p = GLES30.glCreateProgram()
        val vs = compile(GLES30.GL_VERTEX_SHADER, v)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, f)
        GLES30.glAttachShader(p, vs); GLES30.glAttachShader(p, fs)
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "link: " + GLES30.glGetProgramInfoLog(p) }
        GLES30.glDeleteShader(vs); GLES30.glDeleteShader(fs)
        return p
    }
}

/** Aspect-correct size with the long side `long`, even numbers for video encoders. */
fun sizeFor(aspect: Float, long: Int): Pair<Int, Int> {
    val w = if (aspect >= 1f) long else (long * aspect).toInt()
    val h = if (aspect >= 1f) (long / aspect).toInt() else long
    return (w / 16 * 16) to (h / 16 * 16)
}

