package dev.listjonas.glut.source

import android.os.Build
import android.os.SystemClock
import dev.listjonas.glut.BuildInfo
import dev.listjonas.glut.core.VTEMP_PER_C
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Everything needed to understand a problem in the field. Written from any thread, read by the diagnostics screen. */
class Diagnostics(private val clock: () -> Long = { SystemClock.elapsedRealtime() }) {
    @Volatile var source = "–"
    @Volatile var stream = "–"
    @Volatile var descriptors = "–"
    @Volatile var fps = 0f
    /** Pictures per second that are shown. */
    @Volatile var shown = 0f
    @Volatile var processMs = 0f
    @Volatile var good = 0
    @Volatile var dropped = 0
    @Volatile var badContent = 0
    @Volatile var payloadErrors = 0
    @Volatile var urbErrors = 0
    @Volatile var lastErrno = 0
    @Volatile var reconnects = 0
    @Volatile var vtemp: Int? = null
        set(v) { field = v; if (v != null) note(v) }
    @Volatile var shutterMode = "–"
    /** Calibrations of this session: when, and what the drift was. */
    private val drift = ArrayDeque<String>()
    /** Every reading of the last 20 minutes, one per 10 s. */
    private val recent = ArrayDeque<Pair<Long, Int>>()
    private val info = LinkedHashMap<String, String>()
    private val log = ArrayDeque<String>()
    private val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)

    // ---- does a pause cool the camera? From plugging in to unplugging, pauses included.
    private val trend = ArrayDeque<Pair<Long, Int>>()
    private var began = 0L
    private var lowest = 0
    private var highest = 0
    private var streamingMs = 0L
    private var standbyMs = 0L
    private var state = 0
    private var stateSince = 0L

    private fun note(v: Int) = synchronized(trend) {
        val t = clock()
        if (trend.isEmpty()) { if (began == 0L) began = t; lowest = v; highest = v }
        lowest = minOf(lowest, v); highest = maxOf(highest, v)
        if (trend.isEmpty() || t - trend.last().first >= 60_000) { if (trend.size >= 180) trend.removeAt(1); trend.addLast(t to v) }
        if (recent.isEmpty() || t - recent.last().first >= 9_500) { if (recent.size >= 120) recent.removeFirst(); recent.addLast(t to v) }
    }

    /** Another camera or the same one plugged in again. */
    fun newSession() = synchronized(trend) { trend.clear(); recent.clear(); drift.clear(); began = 0; streamingMs = 0; standbyMs = 0; state = 0; stateSince = clock() }

    fun running(streaming: Boolean, standby: Boolean) = synchronized(trend) { settle(); state = if (streaming) 1 else if (standby) 2 else 0 }

    private fun settle() {
        val t = clock()
        if (state == 1) streamingMs += t - stateSince else if (state == 2) standbyMs += t - stateSince
        stateSince = t
    }

    /** Seconds streaming and in standby since the camera was connected. */
    fun times(): Pair<Long, Long> = synchronized(trend) { settle(); streamingMs / 1000 to standbyMs / 1000 }

    /** "first → now (lowest–highest)", raw counts; about 36 per °C. */
    fun vtempTrend(): String = synchronized(trend) {
        val a = trend.firstOrNull() ?: return "–"
        val now = vtemp ?: trend.last().second
        "%d → %d, %+.1f °C (%d–%d)".format(Locale.ROOT, a.second, now, (now - a.second) / VTEMP_PER_C, lowest, highest)
    }

    private fun history(): String = synchronized(trend) { trend.joinToString(" ") { "${(it.first - began) / 60_000}:${it.second}" } }

    private fun recentHistory(): String = synchronized(trend) { recent.joinToString(" ") { "${(it.first - began) / 1000}:${it.second}" } }

    /** One calibration; `atMs` is elapsed time. */
    fun drift(atMs: Long, line: String) {
        synchronized(trend) {
            if (began == 0L) began = atMs
            if (drift.size >= 100) drift.removeFirst()
            drift.addLast("%d s, %s".format(Locale.ROOT, (atMs - began) / 1000, line))
        }
        log("NUC: $line")
    }

    fun setInfo(key: String, value: String) = synchronized(info) { info[key] = value; Unit }
    fun info(key: String): String? = synchronized(info) { info[key] }
    fun infos(): List<Pair<String, String>> = synchronized(info) { info.map { it.key to it.value } }
    fun clearDevice() {
        synchronized(info) { info.clear() }
        stream = "–"; descriptors = "–"; vtemp = null; good = 0; dropped = 0; badContent = 0; payloadErrors = 0; urbErrors = 0; lastErrno = 0
    }

    fun log(line: String) = synchronized(log) {
        if (log.size >= 400) log.removeFirst()
        log.addLast(time.format(Date()) + "  " + line)
    }

    fun lines(): List<String> = synchronized(log) { log.toList() }

    fun text(): String = buildString {
        appendLine("Glut ${BuildInfo.VERSION} · Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("source: $source")
        appendLine("stream: $stream")
        appendLine("fps: camera %.1f, shown %.1f  processing: %.2f ms".format(Locale.ROOT, fps, shown, processMs))
        appendLine("frames ok $good, dropped $dropped, implausible $badContent, payload errors $payloadErrors, urb errors $urbErrors, last errno $lastErrno, reconnects $reconnects")
        appendLine("vtemp: ${vtemp ?: "–"}  auto shutter: $shutterMode")
        val (run, rest) = times()
        appendLine("vtemp since connect: ${vtempTrend()}")
        appendLine("vtemp by minute: ${history()}")
        appendLine("vtemp by second: ${recentHistory()}")
        appendLine("streaming $run s, standby $rest s")
        infos().forEach { appendLine("${it.first}: ${it.second}") }
        appendLine()
        appendLine("calibrations (seconds since the first sensor reading; drift before each one, measured and predicted):")
        synchronized(trend) { drift.toList() }.ifEmpty { listOf("–") }.forEach(::appendLine)
        appendLine()
        appendLine(descriptors)
        appendLine()
        lines().forEach(::appendLine)
    }
}
