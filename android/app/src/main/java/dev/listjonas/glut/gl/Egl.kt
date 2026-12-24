package dev.listjonas.glut.gl

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.view.Surface

/** One GLES 3 context with a 1×1 pbuffer, able to draw to windows and video encoders. */
internal class Egl {
    private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val config: EGLConfig
    private val context: EGLContext
    private val idle: EGLSurface

    init {
        val v = IntArray(2)
        check(EGL14.eglInitialize(display, v, 0, v, 1)) { "eglInitialize" }
        val configs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        fun choose(recordable: Boolean): Boolean {
            val a = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                if (recordable) 0x3142 else EGL14.EGL_NONE, if (recordable) 1 else EGL14.EGL_NONE, EGL14.EGL_NONE,
            )
            return EGL14.eglChooseConfig(display, a, 0, configs, 0, 1, n, 0) && n[0] > 0
        }
        check(choose(true) || choose(false)) { "no EGL config" }
        config = configs[0]!!
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT) { "no GLES 3 context" }
        idle = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        makeIdle()
    }

    fun window(s: Surface): EGLSurface? = try {
        EGL14.eglCreateWindowSurface(display, config, s, intArrayOf(EGL14.EGL_NONE), 0).takeIf { it != EGL14.EGL_NO_SURFACE }
    } catch (_: IllegalArgumentException) { null }

    fun makeCurrent(s: EGLSurface) = EGL14.eglMakeCurrent(display, s, s, context)
    fun makeIdle() = EGL14.eglMakeCurrent(display, idle, idle, context)
    fun swap(s: EGLSurface) = EGL14.eglSwapBuffers(display, s)
    fun presentationTime(s: EGLSurface, ns: Long) = EGLExt.eglPresentationTimeANDROID(display, s, ns)
    fun destroy(s: EGLSurface) { makeIdle(); EGL14.eglDestroySurface(display, s) }

    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, idle)
        EGL14.eglDestroyContext(display, context)
    }
}
