package dev.listjonas.glut.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class RadiometryTest {
    @Test fun identity() {
        val p = RadiometricParams()
        assertEquals(26.85, p.toCelsius(300.0), 1e-9)
        assertEquals(0.0, p.minApparentK, 0.0)
        val lut = RadiometricLut()
        assertTrue(lut.update(p))
        assertFalse(lut.update(p.copy()))
        assertEquals(rawToCelsius(19200), lut.table[19200].toDouble(), 1e-4)
        assertEquals(0, lut.firstValid)
        assertEquals(19200, celsiusToRaw(26.85))
    }

    @Test fun emissivityByHand() {
        // Object 350 K, ε 0.5, surroundings 300 K: sensor sees 0.5·350⁴ + 0.5·300⁴ = 1.1553125e10 → 327.85 K
        val p = RadiometricParams(emissivity = 0.5f, reflectedC = 26.85f)
        assertEquals(76.85, p.toCelsius(1.1553125e10.pow(0.25)), 1e-3)
    }

    @Test fun atmosphereByHand() {
        // ε 0.8, τ 0.9, 400 K object, 290 K reflected, 310 K air
        val seen = 0.8 * 0.9 * 400.0.pow(4) + 0.2 * 0.9 * 290.0.pow(4) + 0.1 * 310.0.pow(4)
        val p = RadiometricParams(0.8f, reflectedC = 16.85f, ambientC = 36.85f, tauUser = 0.9f)
        assertEquals(126.85, p.toCelsius(seen.pow(0.25)), 1e-3)
        assertEquals(seen.pow(0.25), p.toApparentK(126.85), 1e-3)
    }

    @Test fun distanceSetsTransmission() {
        assertEquals(1.0, RadiometricParams(distance = 0.1f).tau, 0.0)
        assertEquals(0.97190, RadiometricParams(distance = 5f).tau, 1e-4) // exp(−0.0285)
    }

    @Test fun impossibleValuesAreNaN() {
        val p = RadiometricParams(emissivity = 0.1f, reflectedC = 30f)
        assertTrue(p.toCelsius(280.0).isNaN())
        // 0.9^¼ · 303.15 K = 295.27 K
        assertEquals(295.27, p.minApparentK, 0.01)
        assertTrue(p.toCelsius(p.minApparentK - 0.01).isNaN())
        assertFalse(p.toCelsius(p.minApparentK + 0.01).isNaN())
        val lut = RadiometricLut().also { it.update(p) }
        assertTrue(lut.table[lut.firstValid - 1].isNaN() && !lut.table[lut.firstValid].isNaN())
    }

    @Test fun correction() {
        val p = RadiometricParams(gain = 1.1f, offset = -2f)
        assertEquals(26.85 * 1.1 - 2, p.toCelsius(300.0), 1e-5)
        assertEquals(26.85, p.undoCorrection(p.toCelsius(300.0)), 1e-5)
        assertEquals(300.0, p.toApparentK(p.toCelsius(300.0)), 1e-5)
    }
}
