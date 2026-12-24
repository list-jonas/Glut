package dev.listjonas.glut.core

/** The rates offered in the settings; the first one is what the camera delivers by itself. */
val FRAME_RATES = listOf(25, 15, 10, 5)

/**
 * Picks frames for a lower rate by their time stamps. The next one is due on a fixed grid, so 15 out of 25 alternates
 * between gaps of one and two frames and is 15 on average, instead of falling to 12.5.
 */
class FramePacer {
    private var next = Double.NaN

    fun reset() { next = Double.NaN }

    /** @param tolerance half the distance of the incoming frames: the nearest one is taken. */
    fun take(ms: Long, fps: Int, tolerance: Double = 20.0): Boolean {
        if (fps >= FRAME_RATES[0]) { reset(); return true }
        val period = 1000.0 / fps
        if (!next.isNaN() && ms < next - tolerance && next - ms <= 2 * period) return false
        next = if (next.isNaN() || ms - next > period) ms + period else next + period
        return true
    }
}

/** Average rate of what passes by; the mean distance, so an uneven rhythm does not read too high. */
class RateMeter {
    private var last = 0L
    private var gap = 0f
    val fps get() = if (gap > 0f) 1000f / gap else 0f

    fun reset() { last = 0; gap = 0f }

    fun add(ms: Long) {
        val d = ms - last
        if (last != 0L && d in 1..2000) gap += (d - gap) * if (gap == 0f) 1f else 0.08f
        last = ms
    }
}
