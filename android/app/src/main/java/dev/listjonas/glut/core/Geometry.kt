package dev.listjonas.glut.core

import kotlinx.serialization.Serializable
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** 2D affine map x' = a·x + c·y + e, y' = b·x + d·y + f. Immutable. */
data class Affine(val a: Float, val b: Float, val c: Float, val d: Float, val e: Float, val f: Float) {
    fun x(x: Float, y: Float) = a * x + c * y + e
    fun y(x: Float, y: Float) = b * x + d * y + f

    /** this ∘ o: first o, then this. */
    operator fun times(o: Affine) = Affine(
        a * o.a + c * o.b, b * o.a + d * o.b,
        a * o.c + c * o.d, b * o.c + d * o.d,
        a * o.e + c * o.f + e, b * o.e + d * o.f + f,
    )

    fun inverse(): Affine {
        val det = a * d - b * c
        val ia = d / det; val ib = -b / det; val ic = -c / det; val id = a / det
        return Affine(ia, ib, ic, id, -(ia * e + ic * f), -(ib * e + id * f))
    }

    /** Without the movement. */
    val linear get() = copy(e = 0f, f = 0f)

    /** Column-major 3×3 for GLSL. */
    fun toMat3(m: FloatArray) {
        m[0] = a; m[1] = b; m[2] = 0f; m[3] = c; m[4] = d; m[5] = 0f; m[6] = e; m[7] = f; m[8] = 1f
    }

    companion object {
        val ID = Affine(1f, 0f, 0f, 1f, 0f, 0f)
        fun translate(x: Float, y: Float) = Affine(1f, 0f, 0f, 1f, x, y)
        fun scale(x: Float, y: Float) = Affine(x, 0f, 0f, y, 0f, 0f)

        /** Rotation by quarter turns clockwise of the unit square onto itself (y points down). */
        fun quarter(q: Int) = when (((q % 4) + 4) % 4) {
            1 -> Affine(0f, 1f, -1f, 0f, 1f, 0f)
            2 -> Affine(-1f, 0f, 0f, -1f, 1f, 1f)
            3 -> Affine(0f, -1f, 1f, 0f, 0f, 1f)
            else -> ID
        }

        /** Map onto a picture that covers the whole square: shrunk around its middle and moved inside, never stretched. */
        fun covering(m: Affine): Affine {
            val w = kotlin.math.abs(m.a) + kotlin.math.abs(m.c)
            val h = kotlin.math.abs(m.b) + kotlin.math.abs(m.d)
            val k = minOf(1f, 1f / w, 1f / h)
            val x = m.x(0.5f, 0.5f).coerceIn(k * w / 2, maxOf(k * w / 2, 1 - k * w / 2))
            val y = m.y(0.5f, 0.5f).coerceIn(k * h / 2, maxOf(k * h / 2, 1 - k * h / 2))
            return translate(x, y) * Affine(m.a * k, m.b * k, m.c * k, m.d * k, 0f, 0f) * translate(-0.5f, -0.5f)
        }

        fun mirror(h: Boolean, v: Boolean) = Affine(if (h) -1f else 1f, 0f, 0f, if (v) -1f else 1f, if (h) 1f else 0f, if (v) 1f else 0f)
    }
}

/** How the sensor picture is placed in the displayed picture rectangle. */
data class ViewTransform(
    val quarter: Int = 0, val mirrorH: Boolean = false, val mirrorV: Boolean = false,
    val zoom: Float = 1f, val panX: Float = 0.5f, val panY: Float = 0.5f,
) {
    val swapped get() = quarter % 2 != 0
    /** Width / height of the displayed picture. */
    val aspect get() = if (swapped) H / W.toFloat() else W / H.toFloat()

    /** Upright, unmirrored picture → displayed (mirror, zoom, pan). */
    val view: Affine get() =
        Affine.translate(0.5f, 0.5f) * Affine.scale(zoom, zoom) * Affine.translate(-panX, -panY) * Affine.mirror(mirrorH, mirrorV)

    val sensorToDisplay: Affine get() = view * Affine.quarter(quarter)
}

/**
 * How the phone camera's picture is turned relative to the thermal picture: first `quarter` turns clockwise, then
 * mirrored left to right. Together that is every way to lay down a picture.
 */
@Serializable
data class VisibleTurn(val quarter: Int = 0, val mirror: Boolean = false) {
    private fun mod4(q: Int) = ((q % 4) + 4) % 4
    val none get() = mod4(quarter) == 0 && !mirror
    /** The pictures lie across each other, one upright and one on its side. */
    val across get() = quarter % 2 != 0

    /** After one more turn of `by` quarters clockwise on top. */
    fun turned(by: Int) = copy(quarter = mod4(if (mirror) quarter - by else quarter + by))

    /** Mirrored left to right as seen on the screen, where both pictures are shown turned by `shared` quarters. */
    fun mirrored(shared: Int) = VisibleTurn(mod4(if (mirror) quarter - 2 * shared else quarter + 2 * shared), !mirror)

    /** Displayed direction → direction in the camera's upright picture. */
    val back: Affine get() = (Affine.mirror(mirror, false) * Affine.quarter(quarter)).inverse().linear

    /** Part of the place where the alignment is stored: every relative rotation has its own. */
    val key get() = if (none) "" else "-r${mod4(quarter)}" + if (mirror) "m" else ""

    companion object {
        /** From a map between two unit squares, whatever their proportions and with a few degrees of error. */
        fun of(content: Affine): VisibleTurn {
            val c = content
            val across = kotlin.math.abs(c.a) + kotlin.math.abs(c.d) < kotlin.math.abs(c.b) + kotlin.math.abs(c.c)
            return (0..3).flatMap { q -> listOf(VisibleTurn(q), VisibleTurn(q, true)) }.first { t ->
                val m = Affine.mirror(t.mirror, false) * Affine.quarter(t.quarter)
                t.across == across && if (across) m.b * c.b > 0 && m.c * c.c > 0 else m.a * c.a > 0 && m.d * c.d > 0
            }
        }
    }
}

/** What one tap on "rotate" turns, always clockwise as seen on the screen. */
enum class Turning { BOTH, THERMAL, VISIBLE }

/** The shared rotation and the phone camera's own one after a tap. `flipped`: the display is mirrored on one axis. */
fun turn(what: Turning, quarter: Int, own: VisibleTurn, flipped: Boolean): Pair<Int, VisibleTurn> {
    val s = if (flipped) -1 else 1
    val shared = if (what == Turning.VISIBLE) quarter else (((quarter + s) % 4) + 4) % 4
    return shared to when (what) { Turning.BOTH -> own; Turning.THERMAL -> own.turned(-s); Turning.VISIBLE -> own.turned(s) }
}

@Serializable
data class AlignPoint(val distance: Float, val x: Float, val y: Float)

/**
 * Visible picture relative to the thermal picture. Offsets are fractions of the thermal picture width.
 * One stored point is a constant offset; two at different distances also give the parallax:
 * offset = base + k / d.
 */
@Serializable
data class Alignment(
    val scale: Float = 1f,
    val rotation: Float = 0f,
    val points: List<AlignPoint> = listOf(AlignPoint(1f, 0f, 0f)),
) {
    fun offset(d: Float): Pair<Float, Float> {
        val a = points.firstOrNull() ?: return 0f to 0f
        val b = points.getOrNull(1) ?: return a.x to a.y
        val ia = 1f / a.distance.coerceAtLeast(0.1f)
        val ib = 1f / b.distance.coerceAtLeast(0.1f)
        if (kotlin.math.abs(ia - ib) < 1e-3f) return a.x to a.y
        val f = (1f / d.coerceAtLeast(0.1f) - ia) / (ib - ia)
        return a.x + (b.x - a.x) * f to a.y + (b.y - a.y) * f
    }

    /** Stores the offset for a distance; keeps the other point if it is clearly at another distance. */
    fun withPoint(p: AlignPoint): Alignment {
        val other = points.lastOrNull { val r = it.distance / p.distance; r > 1.25f || r < 0.8f }
        return copy(points = listOfNotNull(p, other).take(2))
    }
}

/** Field of view of the P2 Pro. */
const val THERMAL_HFOV = 56.0
const val THERMAL_VFOV = 42.2

/**
 * Upright thermal picture (0–1) → upright visible picture (0–1).
 * @param turn the phone camera's own rotation, applied to its picture before the alignment.
 * @param visTanX, visTanY tangent of half the visible field of view in the same (display) orientation.
 */
fun visibleMapping(swapped: Boolean, visTanX: Float, visTanY: Float, al: Alignment, distance: Float, turn: VisibleTurn = VisibleTurn()): Affine {
    val tx = tan(Math.toRadians((if (swapped) THERMAL_VFOV else THERMAL_HFOV) / 2)).toFloat()
    val ty = tan(Math.toRadians((if (swapped) THERMAL_HFOV else THERMAL_VFOV) / 2)).toFloat()
    val (ox, oy) = al.offset(distance)
    val r = Math.toRadians(al.rotation.toDouble())
    val c = cos(r).toFloat()
    val s = sin(r).toFloat()
    // unit square → tangent plane, minus the offset, rotate and scale about the centre, → visible unit square
    val toPlane = Affine.scale(2 * tx, 2 * ty) * Affine.translate(-0.5f - ox, -0.5f - oy * tx / ty)
    val rot = Affine(c / al.scale, -s / al.scale, s / al.scale, c / al.scale, 0f, 0f)
    return Affine.translate(0.5f, 0.5f) * Affine.scale(0.5f / visTanX, 0.5f / visTanY) * turn.back * rot * toPlane
}
