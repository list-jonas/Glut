package dev.listjonas.glut.ui.live

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.R
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.data.ViewMode
import dev.listjonas.glut.media.CaptureState
import dev.listjonas.glut.ui.Group
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.PillShape
import dev.listjonas.glut.ui.Route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Rec = Color(0xFFFF3B30)

/** Gallery, palette, capture, view mode and tools; as a row for the thumb or as a column. */
@Composable
internal fun CaptureControls(s: Settings, ui: LiveUi, vertical: Boolean, modifier: Modifier = Modifier, wide: Boolean = false) {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val st by graph.capture.state.collectAsStateWithLifecycle()
    val gallery: @Composable () -> Unit = { GalleryButton { nav.open(Route.Gallery) } }
    val palette: @Composable () -> Unit = { ControlButton(Icons.Rounded.Palette, stringResource(R.string.live_palette)) { ui.sheet = LiveSheet.PALETTE } }
    val view: @Composable () -> Unit = { ControlButton(Icons.Rounded.Layers, stringResource(R.string.live_view), s.viewMode != ViewMode.THERMAL) { ui.sheet = LiveSheet.VIEW } }
    val tools: @Composable () -> Unit = { ControlButton(Icons.Rounded.Straighten, stringResource(R.string.live_tools), s.activeTools.isNotEmpty()) { ui.sheet = LiveSheet.TOOLS } }
    if (wide) Column(modifier.padding(vertical = 4.dp), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { view(); tools() }
        CaptureButton(s, st)
        ModeRow(s, st, vertical, wide)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { palette(); gallery() }
    } else if (vertical) Column(modifier.padding(vertical = 4.dp), Arrangement.spacedBy(2.dp), Alignment.CenterHorizontally) {
        view()
        tools()
        CaptureButton(s, st)
        ModeRow(s, st, vertical)
        palette()
        gallery()
    } else Column(modifier.padding(horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
            gallery(); palette()
            CaptureButton(s, st)
            view(); tools()
        }
        ModeRow(s, st, vertical)
    }
}

@Composable
private fun ControlButton(icon: ImageVector, label: String, on: Boolean = false, onClick: () -> Unit) {
    val color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    // At large text sizes the icons stand alone, their names stay for the screen reader.
    val text = LocalDensity.current.fontScale <= 1.3f
    Column(
        Modifier.clip(MaterialTheme.shapes.medium).clickable(role = Role.Button, onClick = onClick).size(64.dp, 60.dp).semantics(mergeDescendants = true) { contentDescription = label },
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(26.dp), tint = color)
        if (text) Text(label, Modifier.padding(top = 2.dp).clearAndSetSemantics { }, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun GalleryButton(onClick: () -> Unit) {
    val graph = LocalGraph.current
    val items by graph.captures.items.collectAsStateWithLifecycle()
    val newest = items?.firstOrNull()
    val picture by produceState<ImageBitmap?>(null, newest?.id, newest?.version) {
        value = newest?.let { withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(graph.captures.thumbFile(it.id).path)?.asImageBitmap() }.getOrNull() } }
    }
    val label = stringResource(R.string.live_gallery)
    val p = picture
    if (p == null) ControlButton(Icons.Rounded.PhotoLibrary, label, onClick = onClick)
    else Box(
        Modifier.clip(MaterialTheme.shapes.medium).clickable(role = Role.Button, onClick = onClick).size(64.dp, 60.dp).semantics { contentDescription = label },
        Alignment.Center,
    ) {
        Image(p, null, Modifier.size(46.dp).clip(MaterialTheme.shapes.small).border(1.5.dp, Color.White.copy(alpha = 0.7f), MaterialTheme.shapes.small), contentScale = ContentScale.Crop)
    }
}

/** Asks once for what the chosen kind of capture needs, then goes on whatever the answer is. */
@Composable
private fun rememberCapturePermissions(): (Boolean, () -> Unit) -> Unit {
    val graph = LocalGraph.current
    val context = LocalContext.current
    var askedAudio by rememberSaveable { mutableStateOf(false) }
    var askedStorage by rememberSaveable { mutableStateOf(false) }
    var next by remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { next?.invoke(); next = null }
    return { video, action ->
        val c = graph.settings.value.capture
        val ask = ArrayList<String>()
        if (video && c.audio && !askedAudio && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askedAudio = true
            ask += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT < 29 && c.toLibrary && !askedStorage && !graph.capture.libraryPermitted()) {
            askedStorage = true
            ask += Manifest.permission.WRITE_EXTERNAL_STORAGE
        }
        if (ask.isEmpty()) { action() } else { next = action; launcher.launch(ask.toTypedArray()) }
    }
}

@Composable
private fun CaptureButton(s: Settings, st: CaptureState) {
    val graph = LocalGraph.current
    val haptic = rememberHaptic()
    val permitted = rememberCapturePermissions()
    val recording = st.recordingSince != null
    val video = recording || s.capture.video
    var pressed by remember { mutableStateOf(false) }
    val press by rememberUpdatedState<() -> Unit> {
        haptic(HapticFeedbackType.ContextClick)
        if (recording) graph.capture.toggleVideo() else permitted(video) { if (video) graph.capture.toggleVideo() else graph.capture.press() }
    }
    DisposableEffect(Unit) { onDispose { graph.capture.stopBurst() } }

    val busy = st.countdown > 0 || st.interval
    val label = stringResource(
        when {
            recording -> R.string.live_video_stop
            video -> R.string.live_video_start
            busy -> R.string.live_capture_cancel
            st.burst -> R.string.live_burst_stop
            else -> R.string.live_photo_take
        },
    )
    val burst = stringResource(if (st.burst) R.string.live_burst_stop else R.string.live_burst_start)
    val state = if (st.countdown > 0) st.countdown.toString() else if (st.interval || st.burst) st.shots.toString() else ""
    val accent = MaterialTheme.colorScheme.primary
    Box(
        Modifier.size(84.dp).clip(CircleShape)
            .pointerInput(video) {
                detectTapGestures(
                    onPress = { pressed = true; tryAwaitRelease(); pressed = false; graph.capture.stopBurst() },
                    onLongPress = if (video) null else ({ haptic(HapticFeedbackType.LongPress); graph.capture.startBurst() }),
                    onTap = { press() },
                )
            }
            .semantics {
                contentDescription = label
                stateDescription = state
                role = Role.Button
                onClick(label) { if (st.burst) graph.capture.stopBurst() else press(); true }
                if (!video) customActions = listOf(CustomAccessibilityAction(burst) { if (st.burst) graph.capture.stopBurst() else graph.capture.startBurst(); true })
            },
        Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize().padding(6.dp)) {
            val w = 4.dp.toPx()
            val r = size.minDimension / 2 - w / 2
            drawCircle(Color.White, r, style = Stroke(w))
            val progress = when {
                st.countdown > 0 && s.capture.timerS > 0 -> st.countdown / s.capture.timerS.toFloat()
                st.interval && s.capture.intervalCount > 0 -> st.shots / s.capture.intervalCount.toFloat()
                else -> 0f
            }
            if (progress > 0f) drawArc(accent, -90f, 360f * progress.coerceAtMost(1f), false, Offset(center.x - r, center.y - r), Size(2 * r, 2 * r), style = Stroke(w, cap = StrokeCap.Round))
            val inner = r - w * 1.4f - if (pressed) 3.dp.toPx() else 0f
            if (recording) {
                val a = inner * 0.95f
                drawRoundRect(Rec, Offset(center.x - a / 2, center.y - a / 2), Size(a, a), CornerRadius(6.dp.toPx()))
            } else drawCircle(if (video) Rec else if (busy || st.burst) accent else Color.White, inner)
        }
        // The numbers have a fixed place, so they do not grow with the text size.
        if (busy || st.burst) with(LocalDensity.current) {
            Text(if (st.countdown > 0) st.countdown.toString() else st.shots.toString(), Modifier.clearAndSetSemantics { }, color = Color.Black, fontSize = 24.dp.toSp(), fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

/** Below the capture button: photo or video; during a recording its length and a button for photos. */
@Composable
private fun ModeRow(s: Settings, st: CaptureState, vertical: Boolean, wide: Boolean = false) {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val since = st.recordingSince
    if (since != null) {
        var seconds by remember(since) { mutableIntStateOf(0) }
        LaunchedEffect(since) { while (true) { seconds = ((SystemClock.elapsedRealtime() - since) / 1000).toInt(); delay(250) } }
        val time: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).background(Rec, CircleShape))
                Text(clock(seconds), Modifier.padding(start = 6.dp), style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"))
            }
        }
        val photo: @Composable () -> Unit = {
            IconButton({ graph.scope.launch { graph.capture.photo() } }) { Icon(Icons.Rounded.PhotoCamera, stringResource(R.string.live_photo_take)) }
        }
        if (vertical && !wide) Column(horizontalAlignment = Alignment.CenterHorizontally) { time(); photo() }
        else Row(horizontalArrangement = Arrangement.spacedBy(if (wide) 4.dp else 16.dp), verticalAlignment = Alignment.CenterVertically) { time(); photo() }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        for (video in listOf(false, true)) {
            val on = s.capture.video == video
            val label = stringResource(if (video) R.string.live_video else R.string.live_photo)
            val color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            Box(
                Modifier.clip(PillShape).selectable(on, enabled = st.countdown == 0 && !st.interval && !st.burst, role = Role.RadioButton) { graph.settings.update { it.copy(capture = it.capture.copy(video = video)) } }
                    .heightIn(min = 48.dp).widthIn(min = 48.dp).padding(horizontal = if (vertical) 0.dp else 14.dp),
                Alignment.Center,
            ) {
                if (vertical) Icon(if (video) Icons.Rounded.Videocam else Icons.Rounded.PhotoCamera, label, tint = color)
                else Text(label, style = MaterialTheme.typography.labelLarge, color = color)
            }
        }
        if (!vertical || wide) CaptureOptions(s) { nav.open(Route.SettingsGroup(Group.CAPTURE)) }
    }
    if (vertical && !wide) CaptureOptions(s) { nav.open(Route.SettingsGroup(Group.CAPTURE)) }
}

/** Timer and interval change what the capture button does, so they are shown next to it. */
@Composable
private fun CaptureOptions(s: Settings, onClick: () -> Unit) {
    val c = s.capture
    val on = !c.video && (c.timerS > 0 || c.intervalS > 0)
    val color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    val label = stringResource(R.string.live_capture_options)
    Row(
        Modifier.clip(PillShape).clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).widthIn(min = 48.dp).padding(horizontal = 4.dp).semantics { contentDescription = label },
        Arrangement.Center, Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Timer, null, Modifier.size(22.dp), tint = color)
        if (on) Text(
            if (c.timerS > 0) stringResource(R.string.live_seconds, c.timerS) else stringResource(R.string.live_every, c.intervalS),
            Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelLarge, color = color,
        )
    }
}
