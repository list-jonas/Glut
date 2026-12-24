package dev.listjonas.glut.ui.settings

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.listjonas.glut.Graph
import dev.listjonas.glut.core.FlatField
import dev.listjonas.glut.core.FlatFields
import dev.listjonas.glut.core.FlatPass
import dev.listjonas.glut.core.FlatVerdict
import dev.listjonas.glut.core.W
import dev.listjonas.glut.core.H
import dev.listjonas.glut.data.FlatSettings
import dev.listjonas.glut.source.DemoSource
import dev.listjonas.glut.source.SourceKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** What is held in front of the camera. Only a surface has to be moved between the two passes. */
internal enum class Subject { SURFACE, CAP, VIRTUAL }

internal enum class Stage { SHUTTER, SETTLE, CAPTURE, COMPUTE }

internal enum class Reject { MOTION, STRUCTURE, UNEVEN, SPAN, GAIN, NO_PICTURE, TOO_CLOSE }

internal sealed interface Step {
    data object Intro : Step
    /** `progress` runs from 0 to 1 within the pass; `motion` in °C while capturing. */
    data class Run(val point: Int, val pass: Int, val stage: Stage, val progress: Float, val motion: Float = 0f, val moving: Boolean = false) : Step
    data class Turn(val point: Int) : Step
    data class Rejected(val point: Int, val pass: Int, val why: Reject) : Step
    /** The profile is already saved and active, so that the picture can be compared. */
    data class Result(val field: FlatField) : Step
    data object Second : Step
    data object Lost : Step
}

/** Runs the measurements of the surface wizard. Lives until the user leaves the screen; [close] undoes everything temporary. */
@Stable
internal class FlatWizard(private val graph: Graph) : AutoCloseable {
    private val scope = MainScope()
    var step by mutableStateOf<Step>(Step.Intro)
        private set
    var subject by mutableStateOf(if (graph.sources.state.value.kind == SourceKind.DEMO) Subject.VIRTUAL else Subject.SURFACE)
    /** The camera did not confirm a calibration; the measurement continues, but the user should know. */
    var unconfirmed by mutableStateOf(false)
        private set
    /** The second temperature broke off because the picture went away. */
    var interrupted by mutableStateOf(false)
        private set
    /** Middle of the picture in °C, uncorrected, while waiting for the second temperature. */
    val probe = MutableStateFlow(Float.NaN)

    private var job: Job? = null
    private var name = ""
    private var serial = ""
    private var high = true
    private var mean: FloatArray? = null
    private var first: FlatField? = null
    private var before = FlatSettings()
    private var suspended = false

    val saved: FlatField? get() = first
    val busy get() = step is Step.Run || step is Step.Turn || step is Step.Rejected || step is Step.Second

    fun start(defaultName: String) {
        name = defaultName
        serial = graph.engine.serial()
        before = graph.settings.value.flat
        first = null
        unconfirmed = false
        interrupted = false
        go(1, 1)
    }

    fun go(point: Int, pass: Int) {
        val old = job
        job = scope.launch {
            old?.cancelAndJoin()
            measure(point, pass)
        }
    }

    fun turned() { (step as? Step.Turn)?.let { go(it.point, 2) } }

    fun retry() { (step as? Step.Rejected)?.let { go(it.point, it.pass) } }

    /** Asks for the second temperature and shows how far away it is from the first. */
    fun second() {
        interrupted = false
        probe.value = Float.NaN
        step = Step.Second
        cover(2)
        graph.engine.setFrozen(false)
        var n = 0
        graph.engine.rawTap = { raw, _ -> if (n++ % 6 == 0) probe.value = countsToC(middle(raw)) }
    }

    fun startSecond() { graph.engine.rawTap = null; go(2, 1) }

    /** Keeps the profile with one temperature. */
    fun backToResult() {
        stop()
        first?.let(::finish)
    }

    fun rename(n: String) {
        val f = first ?: return
        if (n.isNotBlank() && n != f.name) f.renamed(n).let { first = it; graph.flats.save(it) }
    }

    fun discard() {
        val f = first ?: return
        graph.settings.update { it.copy(flat = it.flat.copy(on = before.on, strength = before.strength).withActive(f.serial, f.highGain, before.activeId(f.serial, f.highGain))) }
        graph.flats.delete(f.id)
        first = null
        step = Step.Intro
    }

    fun restart() { stop(); settle(); graph.sources.demo?.cover = DemoSource.Cover.NONE; step = Step.Intro }

    /** The source went away or was replaced. */
    fun lost() {
        if (!busy) return
        stop()
        val f = first
        if (f != null) { interrupted = true; finish(f) } else { settle(); step = Step.Lost }
    }

    override fun close() {
        scope.cancel()
        stop()
        settle()
        graph.sources.demo?.cover = DemoSource.Cover.NONE
    }

    private fun stop() { job?.cancel(); job = null; graph.engine.rawTap = null }

    private fun settle() { graph.engine.bypassFlat = false; hold(false) }

    private fun finish(f: FlatField) { settle(); step = Step.Result(f) }

    /** The camera must not calibrate on its own in the middle of a measurement. */
    private fun hold(on: Boolean) {
        if (suspended == on) return
        suspended = on
        graph.shutter.setSuspended("wizard", on)
    }

    private fun cover(point: Int) {
        graph.sources.demo?.cover = if (subject != Subject.VIRTUAL) DemoSource.Cover.NONE else if (point == 1) DemoSource.Cover.COOL else DemoSource.Cover.WARM
    }

    private fun middle(raw: ShortArray): Float {
        var s = 0f
        for (y in H / 2 - 16 until H / 2 + 16) for (x in W / 2 - 16 until W / 2 + 16) s += (raw[y * W + x].toInt() and 0xFFFF)
        return s / 1024f
    }

    private suspend fun measure(point: Int, pass: Int) {
        val e = graph.engine
        val newProfile = point == 1 && pass == 1
        if (e.serial() != serial) { step = Step.Run(point, pass, Stage.SHUTTER, 0f); lost(); return }
        hold(true)
        e.setFrozen(false)
        e.bypassFlat = true // the picture shows what is being measured
        cover(point)
        step = Step.Run(point, pass, Stage.SHUTTER, 0f)
        if (!graph.shutter.calibrate()) unconfirmed = true
        withTimeoutOrNull(5000) { e.calibrating.first { !it } }
        for (i in 0 until 30) { step = Step.Run(point, pass, Stage.SETTLE, 0.15f + 0.45f * i / 30); delay(100) }

        val p = FlatPass()
        val sameGain = CompletableDeferred<Boolean>()
        var wanted: Boolean? = if (newProfile) null else high
        e.rawTap = { raw, gain ->
            if (!sameGain.isCompleted) {
                val w = wanted ?: gain.also { wanted = it }
                if (gain != w) sameGain.complete(false) else { p.add(raw); if (p.done || p.motionDetected) sameGain.complete(true) }
            }
        }
        val ok = try {
            coroutineScope {
                val ui = launch { while (true) { step = Step.Run(point, pass, Stage.CAPTURE, 0.6f + 0.35f * p.count / p.target, p.motion, p.motionDetected); delay(100) } }
                try { withTimeoutOrNull(12_000) { sameGain.await() } } finally { ui.cancel() }
            }
        } finally { e.rawTap = null }
        when (ok) {
            null -> { step = Step.Rejected(point, pass, Reject.NO_PICTURE); return }
            false -> { step = Step.Rejected(point, if (point == 1) 1 else pass, Reject.GAIN); return }
            true -> Unit
        }
        if (newProfile) high = wanted ?: true

        step = Step.Run(point, pass, Stage.COMPUTE, 0.97f)
        // Fewer frames than wanted only happens after movement, which checkPass reports.
        val verdict = withContext(Dispatchers.Default) { FlatFields.checkPass(p) }.reject()
        if (verdict != null) { step = Step.Rejected(point, pass, verdict); return }
        val m = withContext(Dispatchers.Default) { p.mean() }
        if (pass == 1) {
            mean = m
            if (subject == Subject.SURFACE) step = Step.Turn(point) else measure(point, 2)
            return
        }
        val m1 = mean ?: return go(point, 1)
        val pair = withContext(Dispatchers.Default) { FlatFields.checkPair(m1, m) }.reject()
        if (pair != null) { step = Step.Rejected(point, 1, pair); return }
        val one = first
        val field = withContext(Dispatchers.Default) {
            if (point == 1) FlatFields.build(UUID.randomUUID().toString(), name, System.currentTimeMillis(), high, graph.diag.vtemp ?: 0, serial, m1, m)
            else one?.let { FlatFields.addSecond(it, m1, m) }
        }
        if (field == null) { step = Step.Rejected(point, 1, Reject.TOO_CLOSE); return }
        first = field
        graph.flats.save(field)
        graph.settings.update { it.copy(flat = it.flat.copy(on = true, strength = 1f).withActive(field.serial, field.highGain, field.id)) }
        finish(field)
    }

    private fun FlatVerdict.reject(): Reject? = when (this) {
        FlatVerdict.OK -> null
        FlatVerdict.MOTION -> Reject.MOTION
        FlatVerdict.STRUCTURE -> Reject.STRUCTURE
        FlatVerdict.UNEVEN -> Reject.UNEVEN
        FlatVerdict.SPAN -> Reject.SPAN
    }
}
