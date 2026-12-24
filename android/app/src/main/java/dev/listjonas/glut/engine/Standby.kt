package dev.listjonas.glut.engine

import android.os.SystemClock
import dev.listjonas.glut.data.SettingsStore
import dev.listjonas.glut.media.CaptureController
import dev.listjonas.glut.media.CaptureState
import dev.listjonas.glut.media.VideoPhase
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.source.SourceKind
import dev.listjonas.glut.ui.Group
import dev.listjonas.glut.ui.Route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** When the camera may rest. Without Android, for the tests. */
class StandbyRules {
    var touched = 0L
    /** Since when a screen that needs no live picture lies on top, 0 = none. */
    var covered = 0L

    /** @param minutes idle time from the settings, 0 = never. */
    fun due(now: Long, minutes: Int, blocked: Boolean): Boolean {
        if (blocked) { touched = now; if (covered != 0L) covered = now; return false }
        return covered != 0L && now - covered >= COVERED_MS || minutes > 0 && now - touched >= minutes * 60_000L
    }

    companion object {
        const val COVERED_MS = 20_000L

        /** Something runs that would lose data or stop watching. An armed alarm counts: a resting camera cannot raise it. */
        fun blocked(s: Settings, c: CaptureState) =
            c.video != VideoPhase.IDLE || c.interval || c.burst || c.countdown > 0 || (s.alarms.high.on || s.alarms.low.on) && !s.alarmPaused ||
                s.pro && s.panel == Settings.Panel.TREND

        /** Screens that show or measure the live picture. null = the live screen itself. */
        fun needsPicture(r: Route?) = when (r) {
            null, Route.Calibration, Route.FlatWizard, Route.TemperatureCorrection, Route.Alignment, Route.Diagnostics -> true
            is Route.SettingsGroup -> r.group == Group.IMAGE
            else -> false
        }
    }
}

/** Stops the stream when nobody looks at it, because the camera itself gets warm while it runs. */
class Standby(private val store: SettingsStore, private val sources: SourceManager, private val engine: Engine, private val capture: () -> CaptureController, private val scope: CoroutineScope) {
    private val rules = StandbyRules()
    /** Nobody asked for the pause, so it also ends without asking. */
    @Volatile private var quiet = false
    @Volatile private var route: Route? = null

    init {
        rules.touched = now()
        scope.launch { store.state.map { it.frameRate }.distinctUntilChanged().collect { sources.rateChanged() } }
        scope.launch { while (true) { delay(1000); tick() } }
    }

    private fun now() = SystemClock.elapsedRealtime()

    fun touched() { synchronized(rules) { rules.touched = now() } }

    /** The screen on top has changed. */
    fun onScreen(r: Route?) {
        route = r
        // The surface compensation measures with everything the camera delivers.
        sources.fullRate = r == Route.FlatWizard
        val needed = StandbyRules.needsPicture(r)
        synchronized(rules) { rules.covered = if (needed) 0 else if (rules.covered == 0L) now() else rules.covered }
        // Diagnostics shows how long the camera has rested, so opening it must not end the pause.
        if (needed && r != Route.Diagnostics && sources.state.value.phase == Phase.STANDBY && (r != null || quiet && !engine.frozen.value)) wake()
    }

    fun rest() { quiet = false; sources.standby() }

    fun wake() { touched(); sources.wake() }

    private fun tick() {
        val c = sources.state.value
        if (c.phase != Phase.STREAMING || c.kind == SourceKind.FILE) { touched(); return }
        val covered = !StandbyRules.needsPicture(route)
        val s = store.value
        val due = synchronized(rules) { rules.due(now(), if (route != null && !covered) 0 else s.standbyMin, StandbyRules.blocked(s, capture().state.value) || engine.calibrating.value) }
        if (due) { quiet = covered; sources.standby() }
    }
}
