package dev.listjonas.glut.core

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

const val W = 256
const val H = 192
const val N = W * H

/** Raw sensor counts per kelvin. */
const val COUNTS_PER_K = 64f
const val KELVIN = 273.15

fun rawToCelsius(raw: Int): Double = raw / 64.0 - KELVIN
fun celsiusToRaw(c: Double): Int = ((c + KELVIN) * 64.0).toInt().coerceIn(0, 65535)

/**
 * Everything that turns the apparent temperature reported by the camera into an object temperature.
 * The camera itself is set to neutral values, so this is applied exactly once, here.
 */
data class RadiometricParams(
    val emissivity: Float = 1f,
    val distance: Float = 0.25f,
    val ambientC: Float = 25f,
    val reflectedC: Float = 25f,
    val tauUser: Float? = null,
    val gain: Float = 1f,
    val offset: Float = 0f,
) {
    val tau: Double get() = (tauUser?.toDouble() ?: exp(-0.006 * max(0.0, distance - 0.25))).coerceIn(0.01, 1.0)
    private val radiometricIdentity get() = emissivity >= 1f && tau >= 1.0

    /** Apparent temperature in kelvin below which no object temperature exists. */
    val minApparentK: Double get() = if (radiometricIdentity) 0.0 else {
        val e = emissivity.toDouble().coerceIn(0.01, 1.0)
        sqrt(sqrt((1 - e) * tau * pow4(reflectedC + KELVIN) + (1 - tau) * pow4(ambientC + KELVIN)))
    }

    /** Object temperature in °C for an apparent temperature in kelvin; NaN when physically impossible. */
    fun toCelsius(apparentK: Double): Double {
        val k = if (radiometricIdentity) apparentK else {
            val e = emissivity.toDouble().coerceIn(0.01, 1.0)
            val t = tau
            val refl = pow4(reflectedC + KELVIN)
            val atm = pow4(ambientC + KELVIN)
            val b = (pow4(apparentK) - (1 - e) * t * refl - (1 - t) * atm) / (e * t)
            if (b <= 0.0) return Double.NaN
            sqrt(sqrt(b))
        }
        val c = k - KELVIN
        return if (gain == 1f && offset == 0f) c else c * gain + offset
    }

    /** Inverse of [toCelsius]. */
    fun toApparentK(c: Double): Double {
        val k = undoCorrection(c) + KELVIN
        if (radiometricIdentity) return k
        val e = emissivity.toDouble().coerceIn(0.01, 1.0)
        return sqrt(sqrt(pow4(k) * e * tau + (1 - e) * tau * pow4(reflectedC + KELVIN) + (1 - tau) * pow4(ambientC + KELVIN)))
    }

    /** What the reading would be without the user's own temperature correction. */
    fun undoCorrection(c: Double): Double = (c - offset) / gain

    private fun pow4(x: Double): Double { val s = x * x; return s * s }
}

/** 65 536-entry table raw → °C. Rebuilt only when the parameters change. */
class RadiometricLut {
    val table = FloatArray(65536)
    /** Lowest raw value with a defined temperature. */
    var firstValid = 0
        private set
    var params: RadiometricParams? = null
        private set

    /** Change of the temperature per kelvin seen by the sensor, around a raw value: low emissivity magnifies the noise. */
    fun slope(raw: Int): Float {
        val s = (table[(raw + 64).coerceIn(0, 65535)] - table[(raw - 64).coerceIn(0, 65535)]) / 2
        return if (s > 0f && s < 100f) s else 1f
    }

    fun update(p: RadiometricParams): Boolean {
        if (p == params) return false
        var first = 65535
        for (i in 65535 downTo 0) {
            val v = p.toCelsius(i / 64.0)
            table[i] = v.toFloat()
            if (!v.isNaN()) first = i
        }
        firstValid = first
        params = p
        return true
    }
}

/** Material list of the specification: resource key to emissivity. */
val MATERIALS: List<Pair<String, Float>> = listOf(
    "skin" to .98f, "water" to .96f, "paint" to .95f, "paper" to .93f, "wood" to .92f, "concrete" to .94f,
    "brick" to .93f, "glass" to .92f, "rubber" to .95f, "tape" to .95f, "pcb" to .90f, "rust" to .85f,
    "copper_ox" to .65f, "alu_anod" to .77f, "steel" to .10f, "alu" to .05f, "copper" to .04f,
)
