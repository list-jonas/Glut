package dev.listjonas.glut

import android.app.Application
import android.content.Context
import dev.listjonas.glut.data.Captures
import dev.listjonas.glut.data.DriftStore
import dev.listjonas.glut.data.FlatStore
import dev.listjonas.glut.data.SettingsStore
import dev.listjonas.glut.engine.Alerts
import dev.listjonas.glut.engine.Engine
import dev.listjonas.glut.engine.LiveView
import dev.listjonas.glut.engine.Shutter
import dev.listjonas.glut.engine.SourceManager
import dev.listjonas.glut.engine.Standby
import dev.listjonas.glut.gl.LiveGl
import dev.listjonas.glut.media.CaptureController
import dev.listjonas.glut.media.VisibleCamera
import dev.listjonas.glut.source.Diagnostics
import dev.listjonas.glut.ui.Nav
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow

class GlutApp : Application() {
    /** Built on first use by the activity; the process start itself does nothing. */
    val graph by lazy(LazyThreadSafetyMode.NONE) { Graph(this) }
}

val Context.graph: Graph get() = (applicationContext as GlutApp).graph

/** The app's long-lived objects, wired by hand. */
class Graph(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val diag = Diagnostics()
    /** Survives activity restarts, e.g. a change of language. */
    val nav = Nav()
    /** Whether an activity has been created in this process before. */
    var shown = false
    /** Increase after the user has granted a permission; the visible camera then tries again. */
    val permissionTick = MutableStateFlow(0)
    val settings = SettingsStore(File(app.filesDir, "settings.json"), scope)
    val flats = FlatStore(File(app.filesDir, "flat"), scope)
    val drifts = DriftStore(File(app.filesDir, "drift.json"), scope)
    val engine = Engine(settings, flats, diag, scope, drifts)
    val gl = LiveGl(engine, diag).apply { frameRate = { settings.value.frameRate } }
    val shutter = Shutter(settings, engine, diag, scope)
    val sources = SourceManager(app, engine, shutter, diag) { settings.value.frameRate }
    val camera = VisibleCamera(app, gl, diag).apply { demoStart = { sources.demo?.started ?: 0L } }
    val view = LiveView(settings, sources, camera, gl)
    val captures by lazy { Captures(app, File(app.filesDir, "captures"), scope) }
    val capture by lazy { CaptureController(app, settings, engine, view, gl, camera, captures, sources, shutter, diag, scope) }
    val standby = Standby(settings, sources, engine, { capture }, scope)
    val alerts = Alerts(app, settings, engine, scope)
}
