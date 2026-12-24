package dev.listjonas.glut.ui.live

import android.Manifest
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import dev.listjonas.glut.Graph
import dev.listjonas.glut.R
import dev.listjonas.glut.core.Tool
import dev.listjonas.glut.core.ToolType
import dev.listjonas.glut.data.BandMode
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.source.SourceKind
import dev.listjonas.glut.ui.ChoiceRow
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.PillShape
import dev.listjonas.glut.ui.SegmentRow
import java.util.UUID

internal enum class LiveSheet { PALETTE, VIEW, TOOLS, IMAGE, ISOTHERM }

/** What only the live screen itself needs to know. */
@Stable
internal class LiveUi {
    var sheet by mutableStateOf<LiveSheet?>(null)
    /** A sheet hides the whole screen: nothing behind it has to be drawn. */
    var covered by mutableStateOf(false)
    /** The choice of what "rotate" turns is open. */
    var rotating by mutableStateOf(false)
    /** Id of the selected tool. */
    var selected by mutableStateOf<String?>(null)
    /** Corners of a polygon that is being placed, in sensor coordinates. */
    var draft by mutableStateOf<List<List<Float>>?>(null)
}

internal const val MAX_SPOTS = 10
internal const val MAX_SHAPES = 10
internal const val MAX_CORNERS = 16

internal val Warn = Color(0xFFFFB95C)
internal val AlarmRed = Color(0xFFFF453A)
internal val Good = Color(0xFF5FD38D)

internal fun animationsOn() = ValueAnimator.areAnimatorsEnabled()

internal fun toast(c: Context, @StringRes text: Int) = Toast.makeText(c, text, Toast.LENGTH_LONG).show()

internal fun clock(s: Int) = "%d:%02d".format(s / 60, s % 60)

/** Display value after brightness, contrast and inversion; the same formula as in the shader. */
internal fun toned(v: Float, s: Settings): Float {
    val contrast = if (s.contrast >= 128) 1f + (s.contrast - 128) / 42f else 0.15f + 0.85f * s.contrast / 128f
    val t = ((v - 0.5f) * contrast + 0.5f + (s.brightness - 128) / 256f).coerceIn(0f, 1f)
    return if (s.inverted) 1f - t else t
}

@Composable
internal fun rememberHaptic(): (HapticFeedbackType) -> Unit {
    val graph = LocalGraph.current
    val h = LocalHapticFeedback.current
    return remember(h) { { t -> if (graph.settings.value.haptics) h.performHapticFeedback(t) } }
}

/** Surface.ROTATION_* of the display, also after half turns, which change no configuration. */
@Composable
internal fun rememberDisplayRotation(): Int {
    val context = LocalContext.current
    LocalConfiguration.current // read again after every configuration change
    fun read() = ContextCompat.getDisplayOrDefault(context).rotation
    var listened by remember { mutableIntStateOf(read()) }
    DisposableEffect(context) {
        val m = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val l = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) = Unit
            override fun onDisplayRemoved(id: Int) = Unit
            override fun onDisplayChanged(id: Int) { listened = read() }
        }
        m.registerDisplayListener(l, Handler(Looper.getMainLooper()))
        onDispose { m.unregisterDisplayListener(l) }
    }
    listened // subscribes to the listener
    return read()
}

/** Segments for up to three short options, a dialog for more or for large text. */
@Composable
internal fun <T> Pick(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, support: String? = null) {
    if (options.size <= 3 && LocalDensity.current.fontScale <= 1.3f) SegmentRow(title, options, selected, onSelect, support)
    else ChoiceRow(title, options, selected, onSelect, support)
}

@Composable
internal fun Pill(
    text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    content: Color = MaterialTheme.colorScheme.onSurface, tint: Color = content, onClick: (() -> Unit)? = null,
) {
    val body: @Composable () -> Unit = {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Icon(icon, null, Modifier.padding(end = 6.dp).size(18.dp), tint = tint)
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
    if (onClick != null) Surface(onClick, modifier, shape = PillShape, color = container, contentColor = content, content = body)
    else Surface(modifier, shape = PillShape, color = container, contentColor = content, content = body)
}

@Composable
internal fun bandName(m: BandMode) = stringResource(
    when (m) {
        BandMode.OFF -> R.string.off
        BandMode.ABOVE -> R.string.live_band_above
        BandMode.BELOW -> R.string.live_band_below
        BandMode.BETWEEN -> R.string.live_band_between
        BandMode.OUTSIDE -> R.string.live_band_outside
    },
)

// ---- tools --------------------------------------------------------------------------------------------

internal fun newId() = UUID.randomUUID().toString().take(8)

/** A new tool in the middle of what is visible now, slightly offset from the ones before. */
internal fun Graph.addTool(type: ToolType): String? {
    val s = settings.value
    val spots = s.tools.count { it.type == ToolType.SPOT }
    if (if (type == ToolType.SPOT) spots >= MAX_SPOTS else s.tools.size - spots >= MAX_SHAPES) return null
    val inv = view.scene().transform.sensorToDisplay.inverse()
    val k = s.tools.count { it.type == type }
    val cx = 0.5f + (k % 3 - 1) * 0.09f
    val cy = 0.42f + (k / 3 % 4) * 0.08f
    val p = when (type) {
        ToolType.SPOT -> listOf(cx to cy)
        ToolType.LINE -> listOf(cx - 0.22f to cy, cx + 0.22f to cy)
        else -> listOf(cx - 0.16f to cy - 0.12f, cx + 0.16f to cy + 0.12f)
    }
    val t = Tool(newId(), type, p.map { (x, y) -> listOf(inv.x(x, y).coerceIn(0f, 1f), inv.y(x, y).coerceIn(0f, 1f)) })
    settings.update { it.copy(tools = it.tools + t) }
    return t.id
}

internal fun Graph.changeTool(id: String, f: (Tool) -> Tool) =
    settings.update { s -> s.copy(tools = s.tools.map { if (it.id == id) f(it) else it }) }

internal fun Graph.removeTools(ids: Set<String>, c: Context) {
    val a = settings.value.alarms
    val watched = a.target != null && a.target in ids && (a.high.on || a.low.on)
    settings.update { it.withoutTools(ids) }
    if (watched) toast(c, R.string.live_tools_alarm_off)
}

// ---- permission ---------------------------------------------------------------------------------------

internal fun openAppSettings(c: Context) {
    runCatching {
        c.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", c.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Asks for the camera permission. `onBlocked` runs when Android no longer shows the question. */
@Composable
internal fun rememberCameraRequest(onGranted: () -> Unit, onBlocked: () -> Unit): () -> Unit {
    val graph = LocalGraph.current
    val activity = LocalActivity.current
    val granted by rememberUpdatedState(onGranted)
    val blocked by rememberUpdatedState(onBlocked)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) { graph.permissionTick.value++; granted() }
        else if (activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)) blocked()
    }
    return { launcher.launch(Manifest.permission.CAMERA) }
}

/** Runs an action that needs the phone's own camera; explains and asks first when the permission is missing. */
@Composable
internal fun rememberCameraGate(): (() -> Unit) -> Unit {
    val graph = LocalGraph.current
    val context = LocalContext.current
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    var blocked by remember { mutableStateOf(false) }
    val ask = rememberCameraRequest(onGranted = { pending?.invoke(); pending = null; blocked = false }, onBlocked = { blocked = true })
    if (pending != null) AlertDialog(
        onDismissRequest = { pending = null; blocked = false },
        title = { Text(stringResource(R.string.live_visible_permission_title)) },
        text = { Text(stringResource(if (blocked) R.string.live_permission_blocked else R.string.live_visible_permission_text)) },
        confirmButton = {
            TextButton({ if (blocked) { openAppSettings(context); pending = null; blocked = false } else ask() }) {
                Text(stringResource(if (blocked) R.string.live_open_settings else R.string.live_allow_camera))
            }
        },
        dismissButton = { TextButton({ pending = null; blocked = false }) { Text(stringResource(R.string.cancel)) } },
    )
    return { action ->
        if (graph.sources.state.value.kind == SourceKind.DEMO || graph.camera.permitted()) action() else { pending = action }
    }
}
