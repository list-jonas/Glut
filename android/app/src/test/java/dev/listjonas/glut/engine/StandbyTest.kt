package dev.listjonas.glut.engine

import dev.listjonas.glut.data.AlarmSide
import dev.listjonas.glut.data.Alarms
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.media.CaptureState
import dev.listjonas.glut.media.VideoPhase
import dev.listjonas.glut.source.Diagnostics
import dev.listjonas.glut.ui.Group
import dev.listjonas.glut.ui.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StandbyTest {
    @Test fun idleTime() {
        val r = StandbyRules().apply { touched = 1000 }
        assertFalse("off", r.due(10_000_000, 0, false))
        assertFalse(r.due(60_999, 1, false)); assertTrue(r.due(61_000, 1, false))
        assertFalse(r.due(61_000, 2, false))
    }

    @Test fun coveredScreens() {
        val r = StandbyRules().apply { touched = 1000; covered = 1000 }
        assertFalse(r.due(20_999, 0, false)); assertTrue(r.due(21_000, 0, false))
        assertFalse("something runs", r.due(30_000, 1, true))
        assertFalse("counts again from its end", r.due(49_999, 1, false)); assertTrue(r.due(50_000, 0, false))
        for (x in listOf(null, Route.Calibration, Route.FlatWizard, Route.Alignment, Route.TemperatureCorrection, Route.Diagnostics, Route.SettingsGroup(Group.IMAGE))) assertTrue("$x", StandbyRules.needsPicture(x))
        for (x in listOf(Route.Gallery, Route.Editor("1"), Route.Compare("1", "2"), Route.Settings, Route.SettingsGroup(Group.GENERAL))) assertFalse("$x", StandbyRules.needsPicture(x))
    }

    @Test fun whatKeepsTheCameraAwake() {
        val s = Settings(); val c = CaptureState()
        assertFalse(StandbyRules.blocked(s, c))
        for (x in listOf(c.copy(video = VideoPhase.RECORDING), c.copy(video = VideoPhase.STOPPING), c.copy(interval = true), c.copy(burst = true), c.copy(countdown = 2))) assertTrue(StandbyRules.blocked(s, x))
        assertTrue(StandbyRules.blocked(s.copy(alarms = Alarms(AlarmSide(true, 80f))), c))
        assertTrue(StandbyRules.blocked(s.copy(pro = true, panel = Settings.Panel.TREND), c))
        assertFalse(StandbyRules.blocked(s.copy(panel = Settings.Panel.TREND), c))
    }

    @Test fun temperatureTrend() {
        var t = 0L
        val d = Diagnostics { t }
        d.newSession()
        d.running(true, false); d.vtemp = 7000
        t = 60_000; d.vtemp = 7180
        d.running(false, true); t = 90_000; d.clearDevice()
        d.running(true, false); t = 100_000; d.vtemp = 7090
        assertEquals("7000 → 7090, +2.5 °C (7000–7180)", d.vtempTrend())
        assertEquals(70L to 30L, d.times())
        assertTrue(d.text().contains("streaming 70 s, standby 30 s"))
        d.newSession()
        assertEquals(0L to 0L, d.times())
    }
}
