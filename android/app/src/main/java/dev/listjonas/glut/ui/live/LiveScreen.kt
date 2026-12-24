package dev.listjonas.glut.ui.live

import android.graphics.Rect
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.rememberLifecycleOwner
import dev.listjonas.glut.engine.Phase
import dev.listjonas.glut.ui.LiveSurface
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The live picture with everything around it. Always composed, other screens cover it. */
@Composable
fun LiveScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val s by graph.settings.state.collectAsStateWithLifecycle()
    val source by graph.sources.state.collectAsStateWithLifecycle()
    val recording by remember { graph.capture.state.map { it.recordingSince != null }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
    val top = nav.stack.isEmpty()
    val streaming = source.phase == Phase.STREAMING || source.phase == Phase.STANDBY // then the last picture stays
    val ui = remember { LiveUi() }
    val rotation = rememberDisplayRotation()

    LaunchedEffect(top, streaming) { if (!top || !streaming) { ui.sheet = null; ui.draft = null } }
    LaunchedEffect(s.pro, s.tools) {
        if (!s.pro || s.tools.none { it.id == ui.selected }) ui.selected = null
        if (!s.pro) ui.draft = null
    }
    BackHandler(top && ui.draft != null) { ui.draft = null }

    // Behind a sheet that hides everything, values and picture rest as they do in the background.
    val owner = rememberLifecycleOwner(maxLifecycle = if (ui.covered) Lifecycle.State.CREATED else Lifecycle.State.RESUMED)
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, LocalLifecycleOwner provides owner) {
        BoxWithConstraints(Modifier.fillMaxSize().then(if (top) Modifier else Modifier.clearAndSetSemantics { })) {
            val upright = maxHeight >= maxWidth
            val aspect = remember(s, source.kind, rotation, upright) {
                graph.view.displayRotation = rotation
                graph.view.portrait = upright
                graph.view.scene().aspect
            }
            LaunchedEffect(rotation, upright) { graph.gl.requestRender() }

            var rect by remember { mutableStateOf(Rect()) }
            LiveSurface(graph.gl, rect, active = streaming && (top || recording), hold = ui.covered, scene = { graph.view.scene() }, modifier = Modifier.fillMaxSize())

            val insets = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
            val font = LocalDensity.current.fontScale
            val barWidth = maxOf(56.dp, 46.dp * font)
            if (!streaming) {
                Column(insets) {
                    TopBar(s, source)
                    Disconnected(source, animate = top, Modifier.weight(1f).fillMaxWidth())
                }
            } else if (maxWidth > maxHeight * 0.9f) {
                BoxWithConstraints(insets) {
                    val right = if (maxWidth >= 480.dp) 148.dp else 104.dp
                    val least = minOf(216.dp * font.coerceIn(1f, 1.4f), maxWidth * 0.31f)
                    val left = (maxWidth - right - barWidth - maxHeight * aspect).coerceIn(least, maxOf(least, 380.dp))
                    Row(Modifier.fillMaxSize()) {
                        Column(Modifier.width(left).fillMaxHeight().verticalScroll(rememberScrollState())) {
                            TopBar(s, source)
                            Info(s, source, ui, beside = true)
                        }
                        PictureArea(s, ui, aspect, barWidth, { rect = it }, Modifier.weight(1f).fillMaxHeight())
                        Column(Modifier.width(right).fillMaxHeight().verticalScroll(rememberScrollState()), Arrangement.Center, Alignment.CenterHorizontally) {
                            CaptureControls(s, ui, vertical = true, wide = right > 140.dp)
                        }
                    }
                }
            } else {
                Column(insets, horizontalAlignment = Alignment.CenterHorizontally) {
                    TopBar(s, source)
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        // The picture gets what it can use; the rest is for the values, which scroll when there is not enough.
                        val rest = maxHeight - (maxWidth - barWidth) / aspect
                        val infoMax = maxOf(maxHeight * 0.45f, rest)
                        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                            PictureArea(s, ui, aspect, barWidth, { rect = it }, Modifier.weight(1f).fillMaxWidth())
                            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().heightIn(max = infoMax).verticalScroll(rememberScrollState())) {
                                Info(s, source, ui, beside = false)
                            }
                        }
                    }
                    CaptureControls(s, ui, vertical = false, Modifier.widthIn(max = 560.dp).fillMaxWidth())
                }
            }
        }

        when (ui.sheet) {
            LiveSheet.PALETTE -> PaletteSheet(s, ui)
            LiveSheet.VIEW -> ViewSheet(s, ui)
            LiveSheet.TOOLS -> ToolsSheet(s, ui)
            LiveSheet.IMAGE -> ImageSheet(s, ui)
            LiveSheet.ISOTHERM -> IsothermSheet(s, ui)
            null -> Unit
        }
        BurnDialog()
    }
}
