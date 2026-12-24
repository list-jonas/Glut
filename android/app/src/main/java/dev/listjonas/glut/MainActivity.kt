package dev.listjonas.glut

import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.engine.Phase
import dev.listjonas.glut.source.SourceKind
import dev.listjonas.glut.ui.GlutTheme
import dev.listjonas.glut.ui.Language
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.Nav
import dev.listjonas.glut.ui.Route
import dev.listjonas.glut.ui.gallery.CompareScreen
import dev.listjonas.glut.ui.gallery.EditorScreen
import dev.listjonas.glut.ui.gallery.GalleryScreen
import dev.listjonas.glut.ui.gallery.VideoScreen
import dev.listjonas.glut.ui.isDark
import dev.listjonas.glut.ui.live.LiveScreen
import dev.listjonas.glut.ui.settings.AlignmentScreen
import dev.listjonas.glut.ui.settings.CalibrationScreen
import dev.listjonas.glut.ui.settings.DiagnosticsScreen
import dev.listjonas.glut.ui.settings.EnvironmentScreen
import dev.listjonas.glut.ui.settings.FlatWizardScreen
import dev.listjonas.glut.ui.settings.HelpScreen
import dev.listjonas.glut.ui.settings.LicencesScreen
import dev.listjonas.glut.ui.settings.SettingsGroupScreen
import dev.listjonas.glut.ui.settings.SettingsScreen
import dev.listjonas.glut.ui.settings.TemperatureCorrectionScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val nav get() = graph.nav

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Language.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        val graph = graph
        // The graph is new only when the process is; then the screens come back from the saved state.
        if (!graph.shown) { graph.shown = true; savedInstanceState?.getString(SCREENS)?.let(nav::restore) }
        setContent { Root(graph) }
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(i: Intent?) {
        if (i?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) graph.sources.retryUsb()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(SCREENS, nav.save())
    }

    override fun onUserInteraction() { super.onUserInteraction(); graph.standby.touched() }
    override fun onStart() { super.onStart(); graph.sources.onForeground() }
    override fun onResume() { super.onResume(); graph.sources.poke() }
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) graph.capture.onBackground()
        graph.sources.onBackground()
        graph.scope.launch { graph.settings.flush() }
    }

    @Composable
    private fun Root(graph: Graph) {
        val settings by graph.settings.state.collectAsStateWithLifecycle()
        LaunchedEffect(settings.keepScreenOn) {
            if (settings.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        val dark = isDark(settings)
        val live = nav.stack.isEmpty()
        LaunchedEffect(dark, live) {
            // The live screen is always black, so its bars always have light icons.
            WindowCompat.getInsetsController(window, window.decorView).run {
                isAppearanceLightStatusBars = !dark && !live
                isAppearanceLightNavigationBars = !dark && !live
            }
        }
        LaunchedEffect(nav.stack.lastOrNull()) { graph.standby.onScreen(nav.stack.lastOrNull()) }
        VisibleCameraEffect(graph, nav.stack.lastOrNull(), settings.viewMode.needsVisible, settings.frontCamera)
        CompositionLocalProvider(LocalGraph provides graph, LocalNav provides nav) {
            Box(Modifier.fillMaxSize()) {
                GlutTheme(settings, dark = true) { LiveScreen() }
                GlutTheme(settings) { Overlays(nav) }
            }
        }
    }
}

private const val SCREENS = "screens"

/** The phone camera runs only while a visible mode or the alignment is on screen, or a video is being recorded. */
@Composable
private fun VisibleCameraEffect(graph: Graph, top: Route?, mode: Boolean, front: Boolean) {
    val source by graph.sources.state.collectAsStateWithLifecycle()
    val tick by graph.permissionTick.collectAsStateWithLifecycle()
    val recording = graph.capture.state.collectAsStateWithLifecycle().value.recordingSince != null
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val need = source.phase == Phase.STREAMING && ((mode && (top == null || recording)) || top == Route.Alignment) && lifecycle.isAtLeast(Lifecycle.State.STARTED)
    LaunchedEffect(need, front, source.kind, tick) {
        if (need) graph.camera.open(front, source.kind == SourceKind.DEMO) else graph.camera.close()
    }
}

/** Screens above the live picture, with predictive back. */
@Composable
private fun Overlays(nav: Nav) {
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val saved = rememberSaveableStateHolder()
    PredictiveBackHandler(nav.stack.isNotEmpty()) { events ->
        try {
            events.collect { progress.snapTo(it.progress) }
            nav.back()
            progress.snapTo(0f)
        } catch (e: CancellationException) {
            scope.launch { progress.animateTo(0f) }
            throw e
        }
    }
    AnimatedContent(
        nav.stack.lastOrNull() to nav.stack.size,
        transitionSpec = {
            val forward = targetState.second >= initialState.second
            (slideInHorizontally(tween(260)) { if (forward) it / 6 else -it / 12 } + fadeIn(tween(200))) togetherWith
                (slideOutHorizontally(tween(220)) { if (forward) -it / 12 else it / 6 } + fadeOut(tween(160)))
        },
        label = "screen",
    ) { (route, _) ->
        if (route == null) Box(Modifier.fillMaxSize()) else saved.SaveableStateProvider(route.toString()) {
            Surface(
                Modifier.fillMaxSize().graphicsLayer {
                    val p = progress.value
                    scaleX = 1f - 0.08f * p
                    scaleY = 1f - 0.08f * p
                    translationX = 12.dp.toPx() * p
                    clip = p > 0f
                    shape = RoundedCornerShape((28 * p).dp)
                },
                color = MaterialTheme.colorScheme.background,
            ) { Screen(route) }
        }
    }
}

@Composable
private fun Screen(r: Route) = when (r) {
    Route.Settings -> SettingsScreen()
    is Route.SettingsGroup -> SettingsGroupScreen(r.group)
    Route.Environment -> EnvironmentScreen()
    Route.Calibration -> CalibrationScreen()
    Route.FlatWizard -> FlatWizardScreen()
    Route.TemperatureCorrection -> TemperatureCorrectionScreen()
    Route.Alignment -> AlignmentScreen()
    Route.Diagnostics -> DiagnosticsScreen()
    Route.Help -> HelpScreen()
    Route.Licences -> LicencesScreen()
    Route.Gallery -> GalleryScreen()
    is Route.Editor -> EditorScreen(r.id)
    is Route.Compare -> CompareScreen(r.a, r.b)
    is Route.Video -> VideoScreen(r.id)
}
