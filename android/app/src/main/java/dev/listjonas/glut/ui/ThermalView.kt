package dev.listjonas.glut.ui

import android.content.Context
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import dev.listjonas.glut.gl.LiveGl
import dev.listjonas.glut.gl.Scene

/**
 * The live picture for the live screen: a full-size black surface behind Compose, the picture drawn into
 * `rect` (pixels). Frames never cause recomposition. `hold` keeps the last picture while something covers it.
 */
@Composable
fun LiveSurface(gl: LiveGl, rect: Rect, active: Boolean, hold: Boolean, scene: () -> Scene?, modifier: Modifier = Modifier) {
    val current by rememberUpdatedState(scene)
    AndroidView(
        factory = { c -> PictureSurface(c, gl) { current() } },
        modifier = modifier,
        update = { v -> v.show(rect, active, hold) },
    )
}

private class PictureSurface(c: Context, private val gl: LiveGl, private val scene: () -> Scene?) : SurfaceView(c), SurfaceHolder.Callback {
    private var target: LiveGl.Target? = null
    private var rect: Rect? = null
    @Volatile private var active = true
    private var hold = false

    init { holder.addCallback(this) }

    fun show(r: Rect, on: Boolean, held: Boolean) {
        rect = r
        active = on
        hold = held
        target?.let { it.rect = r; it.hold = held }
        gl.requestRender()
    }

    override fun surfaceCreated(h: SurfaceHolder) = Unit

    override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hh: Int) {
        val old = target
        if (old != null && old.surface === h.surface) { old.width = w; old.height = hh; gl.requestRender(); return }
        old?.let(gl::remove)
        target = LiveGl.Target(h.surface, w, hh) { if (active) scene() else null }.also { it.rect = rect; it.hold = hold; gl.add(it) }
    }

    override fun surfaceDestroyed(h: SurfaceHolder) { target?.let(gl::remove); target = null }
}

/** The live picture inside another screen (wizards, comparisons). Fills its bounds; give it the scene's aspect ratio. */
@Composable
fun ThermalPreview(gl: LiveGl, scene: () -> Scene?, modifier: Modifier = Modifier) {
    val current by rememberUpdatedState(scene)
    AndroidView(
        factory = { c ->
            TextureView(c).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    private var target: LiveGl.Target? = null
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                        target = LiveGl.Target(Surface(st), w, h) { current() }.also(gl::add)
                    }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) { target?.let { it.width = w; it.height = h }; gl.requestRender() }
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { target?.let { gl.remove(it); it.surface.release() }; target = null; return true }
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                }
            }
        },
        modifier = modifier,
        update = { gl.requestRender() },
    )
}
