@file:OptIn(ExperimentalLayoutApi::class)

package dev.listjonas.glut.ui.live

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.BuildInfo
import dev.listjonas.glut.R
import dev.listjonas.glut.core.Palettes
import dev.listjonas.glut.core.ToolType
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.ui.Format
import dev.listjonas.glut.ui.LocalGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Checked for separation, also with colour vision deficiencies, on the dark surface. Hot and cold match the markers. */
private val HOT = Color(0xFFE8483C)
private val COLD = Color(0xFF3E95E0)
private val CENTRE = Color(0xFFC3BDBA)
private val TOOLS = listOf(Color(0xFFC08A1A), Color(0xFFA565DB), Color(0xFF22A06B))

private class Series(val name: String, val color: Color, val values: FloatArray)

/** Optional chart in Pro mode. */
@Composable
internal fun Panel(s: Settings, ui: LiveUi) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var window by rememberSaveable { mutableIntStateOf(300) }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainer).padding(start = 12.dp, end = 4.dp, bottom = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(panelName(s.panel), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            if (s.panel == Settings.Panel.TREND) {
                TextButton({ window = WINDOWS[(WINDOWS.indexOf(window) + 1) % WINDOWS.size] }) { Text(stringResource(R.string.live_trend_minutes, window / 60)) }
                val header = stringResource(R.string.live_trend_header, Format.symbol(s.unit))
                val names = mapOf("centre" to stringResource(R.string.live_centre), "hot" to stringResource(R.string.live_hottest), "cold" to stringResource(R.string.live_coldest)) +
                    s.tools.associate { it.id to Format.label(it, s.tools) }
                IconButton({ scope.launch { shareTrend(context, graph.engine.trend.let { t -> withContext(Dispatchers.Default) { t.csv(names::get, header) { v -> Format.convert(v, s.unit) } } }) } }) {
                    Icon(Icons.Rounded.Share, stringResource(R.string.live_trend_share))
                }
            }
            IconButton({ graph.settings.update { it.copy(panel = Settings.Panel.NONE) } }) { Icon(Icons.Rounded.Close, stringResource(R.string.live_panel_close)) }
        }
        Column(Modifier.padding(end = 8.dp)) {
            when (s.panel) {
                Settings.Panel.HISTOGRAM -> Histogram(s)
                Settings.Panel.TREND -> TrendChart(s, window)
                Settings.Panel.PROFILE -> Profile(s, ui)
                Settings.Panel.NONE -> Unit
            }
        }
    }
}

private val WINDOWS = listOf(60, 300, 1800, 7200)

@Composable
internal fun panelName(p: Settings.Panel) = stringResource(
    when (p) {
        Settings.Panel.NONE -> R.string.live_panel_none
        Settings.Panel.HISTOGRAM -> R.string.live_panel_histogram
        Settings.Panel.TREND -> R.string.live_panel_trend
        Settings.Panel.PROFILE -> R.string.live_panel_profile
    },
)

@Composable
private fun Histogram(s: Settings) {
    val live by LocalGraph.current.engine.slow.collectAsStateWithLifecycle()
    val l = live ?: return
    val h = l.histogram ?: return
    val bar = MaterialTheme.colorScheme.onSurfaceVariant
    val table = remember(s.palette, s.userPalettes) { Palettes.find(s.palette, s.userPalettes) }.table
    val label = stringResource(R.string.live_histogram_label, Format.temp(l.lo, s.unit), Format.temp(l.hi, s.unit))
    Canvas(Modifier.fillMaxWidth().height(104.dp).semantics { contentDescription = label }) {
        val strip = 6.dp.toPx()
        val base = size.height - strip - 3.dp.toPx()
        val top = (h.maxOrNull() ?: 0).coerceAtLeast(1)
        val w = size.width / h.size
        for (i in h.indices) {
            val y = base * h[i] / top
            if (y > 0.5f) drawRoundRect(bar, Offset(i * w, base - y), Size((w - 1.dp.toPx()).coerceAtLeast(1f), y), CornerRadius(1.5.dp.toPx()))
            // The strip ties the temperatures to the colours of the picture.
            drawRect(Color(table[(toned(i / (h.size - 1f), s) * 255).toInt().coerceIn(0, 255)]), Offset(i * w, size.height - strip), Size(w + 1f, strip))
        }
    }
    AxisEnds(Format.temp(l.lo, s.unit), Format.temp(l.hi, s.unit))
}

@Composable
private fun AxisEnds(a: String, b: String) = Row(Modifier.fillMaxWidth().padding(top = 2.dp), Arrangement.SpaceBetween) {
    val style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
    Text(a, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(b, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun TrendChart(s: Settings, window: Int) {
    val graph = LocalGraph.current
    val hot = stringResource(R.string.live_hottest)
    val cold = stringResource(R.string.live_coldest)
    val centre = stringResource(R.string.live_centre)
    val keys = remember(s.tools, s.showHot, s.showCold, hot) {
        buildList {
            if (s.showHot) add(Triple("hot", hot, HOT))
            add(Triple("centre", centre, CENTRE))
            if (s.showCold) add(Triple("cold", cold, COLD))
            s.tools.take(TOOLS.size).forEachIndexed { i, t -> add(Triple(t.id, Format.label(t, s.tools), TOOLS[i])) }
        }
    }
    var series by remember { mutableStateOf<List<Series>>(emptyList()) }
    var seconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(keys, window) {
        while (true) {
            var n = 0
            series = withContext(Dispatchers.Default) {
                keys.map { (k, name, color) ->
                    val v = graph.engine.trend.last(k, window)
                    n = maxOf(n, v.size)
                    Series(name, color, thin(v, 240))
                }
            }
            seconds = n
            delay(1000)
        }
    }
    if (seconds < 3) { Text(stringResource(R.string.live_trend_wait), Modifier.heightIn(min = 104.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant); return }
    LineChart(series, s, stringResource(R.string.live_trend_label, (seconds + 30) / 60))
    AxisEnds("−" + clock(seconds), stringResource(R.string.live_trend_now))
}

/** Averages so many samples that about `n` points remain. */
private fun thin(v: FloatArray, n: Int): FloatArray {
    if (v.size <= n) return v
    return FloatArray(n) { i ->
        var sum = 0f
        var c = 0
        for (k in i * v.size / n until (i + 1) * v.size / n) if (!v[k].isNaN()) { sum += v[k]; c++ }
        if (c == 0) Float.NaN else sum / c
    }
}

@Composable
private fun Profile(s: Settings, ui: LiveUi) {
    val graph = LocalGraph.current
    val live by graph.engine.slow.collectAsStateWithLifecycle()
    val line = s.tools.lastOrNull { it.type == ToolType.LINE }
    if (line == null) {
        val context = LocalContext.current
        Text(stringResource(R.string.live_profile_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton({ graph.addTool(ToolType.LINE)?.let { ui.selected = it } ?: toast(context, R.string.live_tools_full) }) { Text(stringResource(R.string.live_profile_add)) }
        return
    }
    val p = live?.profile ?: return
    val name = Format.label(line, s.tools)
    LineChart(listOf(Series(name, TOOLS[0], p)), s, stringResource(R.string.live_profile_label, name))
}

/** Lines on one temperature axis. Touching shows the values at that place. */
@Composable
private fun LineChart(series: List<Series>, s: Settings, label: String) {
    var lo = Float.MAX_VALUE
    var hi = -Float.MAX_VALUE
    for (q in series) for (v in q.values) if (!v.isNaN()) { lo = minOf(lo, v); hi = maxOf(hi, v) }
    if (lo > hi) return
    val pad = maxOf((hi - lo) * 0.08f, 0.25f)
    val a = lo - pad
    val b = hi + pad
    var at by remember { mutableFloatStateOf(-1f) }
    val grid = MaterialTheme.colorScheme.outlineVariant
    val cross = MaterialTheme.colorScheme.onSurface
    val surface = MaterialTheme.colorScheme.surfaceContainer
    val small = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
    fun valueAt(q: Series) = if (q.values.isEmpty()) Float.NaN else if (at < 0f) q.values.last() else q.values[(at * (q.values.size - 1)).toInt().coerceIn(q.values.indices)]

    if (series.size > 1 || at >= 0f) FlowRow(Modifier.fillMaxWidth().padding(bottom = 4.dp), Arrangement.spacedBy(12.dp)) {
        series.forEach { q ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(q.color, CircleShape))
                Text(q.name + "  " + Format.temp(valueAt(q), s.unit), Modifier.padding(start = 6.dp), style = small)
            }
        }
    }
    val description = label + ". " + series.joinToString { it.name + " " + Format.temp(valueAt(it), s.unit) }
    val onAt by rememberUpdatedState<(Float) -> Unit> { at = it }
    Text(Format.temp(hi, s.unit), style = small, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Canvas(
        Modifier.fillMaxWidth().height(92.dp).semantics { contentDescription = description }.pointerInput(Unit) {
            awaitEachGesture {
                val d = awaitFirstDown()
                fun set(x: Float) = onAt((x / size.width).coerceIn(0f, 1f))
                set(d.position.x)
                horizontalDrag(d.id) { set(it.position.x); it.consume() }
                onAt(-1f)
            }
        },
    ) {
        fun y(v: Float) = size.height * (b - v) / (b - a)
        drawLine(grid, Offset(0f, y(hi)), Offset(size.width, y(hi)), 1.dp.toPx())
        drawLine(grid, Offset(0f, y(lo)), Offset(size.width, y(lo)), 1.dp.toPx())
        for (q in series) {
            val path = Path()
            var pen = false
            val n = (q.values.size - 1).coerceAtLeast(1)
            q.values.forEachIndexed { i, v ->
                if (v.isNaN()) pen = false
                else { val x = size.width * i / n; if (pen) path.lineTo(x, y(v)) else path.moveTo(x, y(v)); pen = true }
            }
            drawPath(path, q.color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        if (at >= 0f) {
            val x = size.width * at
            drawLine(cross.copy(alpha = 0.6f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
            for (q in series) valueAt(q).let { v -> if (!v.isNaN()) { drawCircle(surface, 6.dp.toPx(), Offset(x, y(v))); drawCircle(q.color, 4.dp.toPx(), Offset(x, y(v))) } }
        }
    }
    Text(Format.temp(lo, s.unit), style = small, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private suspend fun shareTrend(c: Context, csv: String) {
    val uri = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(c.cacheDir, "export").apply { mkdirs() }
            val f = File(dir, "glut-trend-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date()) + ".csv")
            f.writeText(csv)
            FileProvider.getUriForFile(c, BuildInfo.FILES, f)
        }.getOrNull()
    }
    if (uri == null) { toast(c, R.string.live_share_failed); return }
    val send = Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(null, uri)
    runCatching { c.startActivity(Intent.createChooser(send, null)) }.onFailure { toast(c, R.string.live_share_failed) }
}
