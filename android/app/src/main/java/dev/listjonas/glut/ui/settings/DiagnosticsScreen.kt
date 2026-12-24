package dev.listjonas.glut.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.listjonas.glut.BuildInfo
import dev.listjonas.glut.Graph
import dev.listjonas.glut.R
import dev.listjonas.glut.engine.Phase
import dev.listjonas.glut.source.SourceKind
import dev.listjonas.glut.ui.Format
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.ScreenFrame
import dev.listjonas.glut.ui.Section
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** A copy of all values at one moment. */
private class Facts(g: Graph) {
    private val d = g.diag
    val source = d.source
    val stream = d.stream
    val descriptors = d.descriptors
    val fps = d.fps
    val processMs = d.processMs
    val shown = d.shown
    val vtempTrend = d.vtempTrend()
    val times = d.times()
    val good = d.good
    val dropped = d.dropped
    val badContent = d.badContent
    val payloadErrors = d.payloadErrors
    val urbErrors = d.urbErrors
    val lastErrno = d.lastErrno
    val reconnects = d.reconnects
    val vtemp = d.vtemp
    val shutter = d.shutterMode
    val infos = d.infos()
    /** Newest first. */
    val log = d.lines().asReversed()
}

@Composable
fun DiagnosticsScreen() {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val source by graph.sources.state.collectAsStateWithLifecycle()
    val facts by produceState<Facts?>(null, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { value = withContext(Dispatchers.Default) { Facts(graph) }; delay(1000) } }
    }
    val title = stringResource(R.string.settings_diagnostics)
    val copied = stringResource(R.string.settings_diag_copied)
    ScreenFrame(title, nav::back, actions = {
        IconButton({
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Glut", graph.diag.text()))
            // Android 13 and later show what was copied.
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
        }) { Icon(Icons.Rounded.ContentCopy, stringResource(R.string.settings_diag_copy)) }
        IconButton({
            val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "Glut $title").putExtra(Intent.EXTRA_TEXT, graph.diag.text())
            runCatching { context.startActivity(Intent.createChooser(i, null)) }
        }) { Icon(Icons.Rounded.Share, stringResource(R.string.share)) }
    }) { p ->
        val f = facts ?: return@ScreenFrame
        val dir = LocalLayoutDirection.current
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = p.calculateStartPadding(dir) + 16.dp, end = p.calculateEndPadding(dir) + 16.dp, top = p.calculateTopPadding() + 8.dp, bottom = p.calculateBottomPadding() + 32.dp,
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item { Limited { Text(stringResource(R.string.settings_diag_intro), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
            item {
                Group(R.string.settings_diag_connection) {
                    Line(R.string.settings_diag_state, phaseName(source.phase))
                    if (source.detail.isNotBlank()) Line(R.string.settings_diag_detail, source.detail)
                    Line(R.string.settings_diag_source, f.source)
                    Line(R.string.settings_diag_kind, stringResource(when (source.kind) { SourceKind.USB -> R.string.settings_diag_usb; SourceKind.DEMO -> R.string.settings_diag_demo; SourceKind.FILE -> R.string.settings_diag_file; null -> R.string.settings_diag_none }))
                    Line(R.string.settings_diag_reconnects, f.reconnects.toString())
                }
            }
            item {
                Group(R.string.settings_diag_picture) {
                    Line(R.string.settings_diag_stream, f.stream)
                    Line(R.string.settings_diag_fps, Format.number(f.fps, 1))
                    Line(R.string.settings_diag_shown, Format.number(f.shown, 1))
                    Line(R.string.settings_diag_processing, Format.number(f.processMs, 2) + "\u202Fms")
                    Line(R.string.settings_diag_good, f.good.toString())
                    Line(R.string.settings_diag_dropped, f.dropped.toString())
                    Line(R.string.settings_diag_bad, f.badContent.toString())
                    Line(R.string.settings_diag_payload, f.payloadErrors.toString())
                    Line(R.string.settings_diag_urb, f.urbErrors.toString())
                    Line(R.string.settings_diag_errno, f.lastErrno.toString())
                }
            }
            item {
                Group(R.string.settings_diag_camera) {
                    Line(R.string.settings_diag_vtemp, f.vtemp?.toString() ?: "–")
                    Line(R.string.settings_diag_vtemp_trend, f.vtempTrend)
                    Line(R.string.settings_diag_times, duration(f.times.first) + " / " + duration(f.times.second))
                    Line(R.string.settings_diag_shutter, f.shutter)
                    f.infos.forEach { (k, v) -> Entry(k, v) }
                }
            }
            item {
                Group(R.string.settings_diag_app) {
                    Line(R.string.settings_diag_version, BuildInfo.VERSION)
                    Line(R.string.settings_diag_android, "${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT})")
                    Line(R.string.settings_diag_device, "${Build.MANUFACTURER} ${Build.MODEL}")
                }
            }
            item { Group(R.string.settings_diag_descriptors) { SelectionContainer { Text(f.descriptors, Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) } } }
            item {
                Limited {
                    Column(Modifier.padding(start = 16.dp, bottom = 8.dp)) {
                        Text(stringResource(R.string.settings_diag_log), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        Text(stringResource(if (f.log.isEmpty()) R.string.settings_diag_log_empty else R.string.settings_diag_log_order), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            items(f.log) { l ->
                Limited(0) { Text(l, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
            }
        }
    }
}

private fun duration(s: Long) = "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)

@Composable
private fun phaseName(p: Phase) = stringResource(
    when (p) {
        Phase.NONE -> R.string.settings_phase_none
        Phase.NEEDS_CAMERA -> R.string.settings_phase_camera
        Phase.NEEDS_USB -> R.string.settings_phase_usb
        Phase.CONNECTING -> R.string.settings_phase_connecting
        Phase.STREAMING -> R.string.settings_phase_streaming
        Phase.LOST -> R.string.settings_phase_lost
        Phase.STANDBY -> R.string.settings_phase_standby
    },
)

@Composable
private fun Limited(bottom: Int = 20, content: @Composable () -> Unit) = Box(Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(bottom = bottom.dp)) { content() }

@Composable
private fun Group(title: Int, content: @Composable () -> Unit) = Limited { Section(stringResource(title)) { Column(Modifier.padding(vertical = 6.dp)) { content() } } }

@Composable
private fun Line(label: Int, value: String) = Entry(stringResource(label), value)

@Composable
private fun Entry(label: String, value: String) = Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp).semantics(mergeDescendants = true) { }) {
    Text(label, Modifier.weight(1f).padding(end = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value.ifBlank { "–" }, Modifier.weight(1.3f), style = MaterialTheme.typography.bodyMedium.tabular)
}
