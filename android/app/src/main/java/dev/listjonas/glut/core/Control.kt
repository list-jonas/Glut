package dev.listjonas.glut.core

import kotlinx.serialization.Serializable
import kotlin.math.abs

@Serializable
data class AutoShutterConfig(val on: Boolean = true, val minS: Int = 30, val maxS: Int = 180, val driftC: Float = 1f)

/** Counts of the sensor's internal temperature per °C. */
const val VTEMP_PER_C = 36f

/**
 * The app's own auto shutter, used when the camera does not take over the settings.
 * Fires at the maximum interval or on sensor drift, never inside the minimum interval.
 */
class AutoShutterScheduler(startMs: Long) {
    var config = AutoShutterConfig()
    var suspended = false
    var lastNucMs = startMs
        private set
    private var vtempAtNuc: Int? = null
    private var vtemp: Int? = null

    fun onNuc(nowMs: Long) {
        lastNucMs = nowMs
        vtempAtNuc = null // taken from the first reading after calibration
    }

    fun onVtemp(v: Int) {
        vtemp = v
        if (vtempAtNuc == null) vtempAtNuc = v
    }

    fun driftC(): Float {
        val a = vtemp ?: return 0f
        val b = vtempAtNuc ?: return 0f
        return abs(a - b) / VTEMP_PER_C
    }

    fun due(nowMs: Long): Boolean {
        val c = config
        if (!c.on || suspended) return false
        val elapsed = nowMs - lastNucMs
        if (elapsed < c.minS * 1000L) return false
        return elapsed >= c.maxS * 1000L || driftC() >= c.driftC
    }
}

@Serializable
enum class RangeMode { HIGH, WIDE, AUTO }

/** Decides when the automatic range mode changes the sensor gain. */
class GainController {
    private var hotSince = -1L
    private var coolSince = -1L

    fun reset() { hotSince = -1; coolSince = -1 }

    /** @return true = switch to high gain, false = switch to low gain (wide), null = stay. */
    fun update(nowMs: Long, highGain: Boolean, fractionAbove115: Float, maxC: Float): Boolean? {
        if (highGain) {
            coolSince = -1
            if (fractionAbove115 > 0.001f) {
                if (hotSince < 0) hotSince = nowMs
                if (nowMs - hotSince >= 1000) { reset(); return false }
            } else hotSince = -1
        } else {
            hotSince = -1
            if (maxC < 100f) {
                if (coolSince < 0) coolSince = nowMs
                if (nowMs - coolSince >= 5000) { reset(); return true }
            } else coolSince = -1
        }
        return null
    }

    companion object {
        const val HIGH_MIN = -20f
        const val HIGH_MAX = 120f
        const val LOW_MIN = 20f
        const val LOW_MAX = 550f

        /** Prefix for values outside the specified range: "<", ">" or "". `c` is the sensor's own (apparent) temperature. */
        fun prefix(c: Float, highGain: Boolean): String {
            val lo = if (highGain) HIGH_MIN else LOW_MIN
            val hi = if (highGain) HIGH_MAX else LOW_MAX
            return if (c < lo) "<" else if (c > hi) ">" else ""
        }
    }
}

/** One threshold with 1 °C hysteresis. */
class AlarmLatch(private val high: Boolean) {
    var active = false
        private set

    fun reset() { active = false }

    /** @return true when the alarm has just been raised. */
    fun update(on: Boolean, value: Float, threshold: Float): Boolean {
        if (!on || value.isNaN()) { active = false; return false }
        val was = active
        active = if (high) value >= threshold - (if (was) HYSTERESIS else 0f) else value <= threshold + (if (was) HYSTERESIS else 0f)
        return active && !was
    }

    companion object { const val HYSTERESIS = 1f }
}

/** True as soon as the threshold has been exceeded without interruption for the given time. */
class BurnGuard {
    private var since = -1L
    private var last = 0L

    fun reset() { since = -1 }

    /** Call with every new frame from the sensor and never with a repeated one. */
    fun update(nowMs: Long, maxC: Float, threshold: Float, durationS: Float): Boolean {
        val gap = nowMs - last
        last = nowMs
        if (maxC.isNaN() || maxC < threshold) { since = -1; return false }
        if (since < 0 || gap > MAX_GAP_MS) since = nowMs
        return nowMs - since >= (durationS * 1000).toLong()
    }

    companion object {
        /** After a longer interruption the time starts again. */
        const val MAX_GAP_MS = 3000L
        /** 0.05 % of the picture. */
        const val PLATEAU_PIXELS = N / 2000 + 1
        val PLATEAU_MIN_RAW = celsiusToRaw(120.0)

        /**
         * In high gain the sensor clips somewhat above 120 °C, far below the burn threshold, so the sun reads like
         * a cup of oil. Clipping shows as many pixels with exactly the same maximum: noise (about 5 counts) spreads
         * every real surface, so its maximum is reached by a few pixels only and more pixels lie just below it (1 °C).
         */
        fun saturated(raw: ShortArray, max: Int): Boolean {
            if (max < PLATEAU_MIN_RAW) return false
            var top = 0
            var below = 0
            for (s in raw) {
                val v = s.toInt() and 0xFFFF
                if (v == max) top++ else if (v < max && v >= max - 64) below++
            }
            return top >= PLATEAU_PIXELS && top > below
        }
    }
}
