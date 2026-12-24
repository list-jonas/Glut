package dev.listjonas.glut.ui.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings as SystemSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.Graph
import dev.listjonas.glut.R
import dev.listjonas.glut.data.DEFAULT_PROFILE
import dev.listjonas.glut.data.EnvProfile
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.data.TempUnit
import dev.listjonas.glut.data.ViewMode
import dev.listjonas.glut.engine.Phase
import dev.listjonas.glut.engine.Zoom
import dev.listjonas.glut.gl.Scene
import dev.listjonas.glut.source.SourceKind
import dev.listjonas.glut.ui.Format
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.Notice
import dev.listjonas.glut.ui.NumberDialog
import dev.listjonas.glut.ui.PillShape
import dev.listjonas.glut.ui.ThermalPreview
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

internal tailrec fun Context.activity(): Activity? = when (this) { is Activity -> this; is ContextWrapper -> baseContext.activity(); else -> null }

internal val TextStyle.tabular get() = copy(fontFeatureSettings = "tnum")

/** Factor between a difference in °C and in the user's unit. */
internal val TempUnit.deltaFactor get() = if (this == TempUnit.F) 1.8f else 1f
internal val TempUnit.deltaSymbol get() = if (this == TempUnit.F) "°F" else "K"

@Composable
internal fun profileName(p: EnvProfile) = if (p.id == DEFAULT_PROFILE || p.name.isBlank()) stringResource(R.string.settings_env_default) else p.name

@Composable
internal fun duration(s: Int): String = when {
    s < 60 -> stringResource(R.string.calib_seconds, s)
    s % 60 == 0 -> stringResource(R.string.calib_minutes, s / 60)
    else -> stringResource(R.string.calib_minutes_seconds, s / 60, s % 60)
}

/** What the calibration screens need to know about the connected camera. */
internal data class Cam(val streaming: Boolean, val kind: SourceKind?, val serial: String, val highGain: Boolean, val vtemp: Int?) {
    /** A saved file is already corrected and has no camera behind it. */
    val live get() = streaming && kind != SourceKind.FILE
}

internal fun Graph.cam(): Cam {
    val c = sources.state.value
    val on = c.phase == Phase.STREAMING
    return Cam(on, c.kind, if (on) engine.serial() else "", engine.highGain, if (on) diag.vtemp else null)
}

/** Polled, because serial number and gain arrive some time after the first picture. */
@Composable
internal fun rememberCam(): Cam {
    val graph = LocalGraph.current
    val source by graph.sources.state.collectAsStateWithLifecycle()
    return produceState(graph.cam(), source) { while (true) { value = graph.cam(); delay(400) } }.value
}

/** Offers the demo wherever a live picture is needed and there is none. */
@Composable
internal fun NoSource(kind: SourceKind?, modifier: Modifier = Modifier) {
    val graph = LocalGraph.current
    Notice(
        stringResource(if (kind == SourceKind.FILE) R.string.calib_file_text else R.string.calib_no_source_text), modifier,
        title = stringResource(if (kind == SourceKind.FILE) R.string.calib_file_title else R.string.calib_no_source_title),
    ) { TextButton({ graph.sources.startDemo() }) { Text(stringResource(R.string.calib_start_demo)) } }
}

/** The purely thermal, unzoomed picture; cached because the GL thread asks for it with every frame. */
private class PreviewScene(private val graph: Graph) {
    private var settings: Settings? = null
    private var rotation = -1
    private var kind: SourceKind? = null
    private var cached: Scene? = null

    @Synchronized fun get(): Scene {
        val s = graph.settings.value
        val r = graph.view.displayRotation
        val k = graph.sources.state.value.kind
        cached?.let { if (s === settings && r == rotation && k == kind) return it }
        settings = s; rotation = r; kind = k
        return graph.view.build(s.copy(viewMode = ViewMode.THERMAL), null, Zoom()).also { cached = it }
    }
}

/** Live thermal picture inside a screen, with the right shape for the current orientation. */
@Composable
internal fun LivePreview(modifier: Modifier = Modifier, maxHeight: Dp = 280.dp, overlay: @Composable BoxScope.() -> Unit = {}) {
    val graph = LocalGraph.current
    val s by graph.settings.state.collectAsStateWithLifecycle()
    val source by graph.sources.state.collectAsStateWithLifecycle()
    val calibrating by graph.engine.calibrating.collectAsStateWithLifecycle()
    val scene = remember(graph) { PreviewScene(graph) }
    val config = LocalConfiguration.current
    val aspect by produceState(remember { scene.get().aspect }, config, s.quarter, s.autoRotate, source.kind) {
        value = scene.get().aspect
        delay(250) // the live screen may report the new display rotation a moment later
        value = scene.get().aspect
    }
    val label = stringResource(R.string.calib_preview)
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(Modifier.heightIn(max = maxHeight).aspectRatio(aspect).clip(MaterialTheme.shapes.large).background(Color.Black)) {
            if (source.phase == Phase.STREAMING) {
                ThermalPreview(graph.gl, scene::get, Modifier.fillMaxSize().semantics { contentDescription = label })
                if (calibrating) Chip(stringResource(R.string.calib_calibrating), Modifier.align(Alignment.TopCenter))
                overlay()
            } else Text(stringResource(R.string.calib_no_picture), Modifier.align(Alignment.Center).padding(16.dp), color = Color.White.copy(alpha = 0.75f), textAlign = TextAlign.Center)
        }
    }
}

/** Short label on top of a picture. */
@Composable
internal fun Chip(text: String, modifier: Modifier = Modifier, strong: Boolean = false) = Text(
    text,
    modifier.padding(10.dp).clip(PillShape).background(if (strong) MaterialTheme.colorScheme.error else Color.Black.copy(alpha = 0.65f)).padding(horizontal = 12.dp, vertical = 6.dp),
    color = if (strong) MaterialTheme.colorScheme.onError else Color.White, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
)

/** Active while a finger rests on it. Screen readers switch it with a normal click. */
@Composable
internal fun HoldButton(label: String, heldLabel: String, modifier: Modifier = Modifier, enabled: Boolean = true, onHold: (Boolean) -> Unit) {
    var held by remember { mutableStateOf(false) }
    val report by rememberUpdatedState(onHold)
    fun set(v: Boolean) { if (held != v) { held = v; report(v) } }
    DisposableEffect(Unit) { onDispose { if (held) report(false) } }
    LaunchedEffect(enabled) { if (!enabled) set(false) }
    val c = MaterialTheme.colorScheme
    val stateText = stringResource(if (held) R.string.on else R.string.off)
    Surface(
        modifier.heightIn(min = 48.dp)
            .pointerInput(enabled) { if (enabled) detectTapGestures(onPress = { set(true); try { tryAwaitRelease() } finally { set(false) } }) }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                stateDescription = stateText
                if (enabled) onClick { set(!held); true } else disabled()
            },
        shape = PillShape, color = if (held) c.primary else c.secondaryContainer.copy(alpha = if (enabled) 1f else 0.4f),
        contentColor = if (held) c.onPrimary else c.onSecondaryContainer.copy(alpha = if (enabled) 1f else 0.38f),
    ) {
        Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Compare, null, Modifier.padding(end = 10.dp).size(20.dp))
            Text(if (held) heldLabel else label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/**
 * Slider whose value can also be typed after tapping it. `live = false` reports only when the finger is
 * lifted, for values that end in camera commands.
 */
@Composable
internal fun NumberSlider(
    title: String, value: Float, range: ClosedFloatingPointRange<Float>, step: Float, digits: Int, unit: String, onChange: (Float) -> Unit,
    support: String? = null, enabled: Boolean = true, live: Boolean = true, text: @Composable (Float) -> String = { if (unit.isEmpty()) Format.number(it, digits) else Format.number(it, digits) + "\u202F" + unit },
) {
    var draft by remember { mutableStateOf<Float?>(null) }
    var open by remember { mutableStateOf(false) }
    val shown = draft ?: value
    val shownText = text(shown)
    val a = if (enabled) 1f else 0.38f
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = c.onSurface.copy(alpha = a))
            Text(
                shownText,
                Modifier.clip(MaterialTheme.shapes.small).clickable(enabled, stringResource(R.string.settings_enter_value), Role.Button) { open = true }
                    .heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = 8.dp),
                style = MaterialTheme.typography.bodyLarge.tabular, color = c.primary.copy(alpha = a),
            )
        }
        if (support != null) Text(support, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant.copy(alpha = a))
        Slider(
            shown.coerceIn(range),
            { v ->
                val snapped = (range.start + ((v - range.start) / step).roundToInt() * step).coerceIn(range)
                draft = snapped
                if (live) onChange(snapped)
            },
            Modifier.semantics { contentDescription = title; stateDescription = shownText },
            enabled = enabled, valueRange = range,
            onValueChangeFinished = { draft?.let { if (!live) onChange(it) }; draft = null },
        )
    }
    if (open) NumberDialog(title, value, range, unit, digits, onDismiss = { open = false }) { onChange(it); open = false }
}

internal class PermissionRequest(val granted: Boolean, val blocked: Boolean, val ask: () -> Unit)

/** Asks for a permission; once Android no longer shows its dialog, `ask` opens the app's system settings instead. */
@Composable
internal fun rememberPermission(name: String, onGranted: () -> Unit = {}): PermissionRequest {
    val context = LocalContext.current
    fun check() = ContextCompat.checkSelfPermission(context, name) == PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(check()) }
    var blocked by rememberSaveable { mutableStateOf(false) }
    val done by rememberUpdatedState(onGranted)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        blocked = !ok && context.activity()?.shouldShowRequestPermissionRationale(name) == false
        if (ok) done()
    }
    LifecycleResumeEffect(name) {
        val now = check()
        // Granted in the system settings that `ask` opened.
        if (now && !granted && blocked) { blocked = false; done() }
        granted = now
        onPauseOrDispose { }
    }
    return PermissionRequest(granted, blocked) {
        if (blocked) runCatching { context.startActivity(Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }
        else launcher.launch(name)
    }
}
