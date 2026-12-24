package dev.listjonas.glut.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.tan

class GeometryTest {
    private fun same(a: Affine, b: Affine, e: Float = 1e-5f) {
        for ((x, y) in listOf(0f to 0f, 1f to 0f, 0f to 1f, 0.3f to 0.8f)) { assertEquals(a.x(x, y), b.x(x, y), e); assertEquals(a.y(x, y), b.y(x, y), e) }
    }

    @Test fun quarterTurns() {
        // clockwise with y pointing down: the top left corner goes to the top right
        val q = Affine.quarter(1)
        assertEquals(1f, q.x(0f, 0f), 0f); assertEquals(0f, q.y(0f, 0f), 0f)
        assertEquals(1f, q.x(1f, 0f), 0f); assertEquals(1f, q.y(1f, 0f), 0f)
        for (k in -4..8) {
            same(Affine.quarter(k), Affine.quarter(k + 4))
            same(Affine.quarter(1) * Affine.quarter(k), Affine.quarter(k + 1))
            same(Affine.quarter(k) * Affine.quarter(-k), Affine.ID)
        }
    }

    @Test fun inverse() {
        val t = ViewTransform(1, mirrorH = true, zoom = 3f, panX = 0.4f, panY = 0.6f).sensorToDisplay
        same(t * t.inverse(), Affine.ID)
        same(t.inverse() * t, Affine.ID)
        val m = FloatArray(9).also(t::toMat3)
        assertEquals(t.x(0.2f, 0.7f), m[0] * 0.2f + m[3] * 0.7f + m[6], 1e-6f)
        assertEquals(t.y(0.2f, 0.7f), m[1] * 0.2f + m[4] * 0.7f + m[7], 1e-6f)
    }

    @Test fun view() {
        same(ViewTransform().sensorToDisplay, Affine.ID)
        val m = ViewTransform(mirrorH = true).sensorToDisplay
        assertEquals(0.8f, m.x(0.2f, 0.3f), 1e-6f); assertEquals(0.3f, m.y(0.2f, 0.3f), 1e-6f)
        val z = ViewTransform(zoom = 4f, panX = 0.7f, panY = 0.2f).sensorToDisplay
        assertEquals(0.5f, z.x(0.7f, 0.2f), 1e-5f); assertEquals(0.5f, z.y(0.7f, 0.2f), 1e-5f)
        assertEquals(0.75f, ViewTransform(1).aspect, 0f)
    }

    private val tx = tan(Math.toRadians(28.0)).toFloat()
    private val ty = tan(Math.toRadians(21.1)).toFloat()

    @Test fun equalFieldsOfViewMapToThemselves() {
        same(visibleMapping(false, tx, ty, Alignment(), 1f), Affine.ID)
        same(visibleMapping(true, ty, tx, Alignment(), 1f), Affine.ID)
        // a visible camera with a doubled field shows the thermal picture in its middle half
        val m = visibleMapping(false, 2 * tx, 2 * ty, Alignment(), 1f)
        assertEquals(0.25f, m.x(0f, 0f), 1e-5f); assertEquals(0.75f, m.y(1f, 1f), 1e-5f)
    }

    @Test fun offsetScaleRotation() {
        val m = visibleMapping(false, tx, ty, Alignment(points = listOf(AlignPoint(1f, 0.1f, 0f))), 5f)
        assertEquals(0.4f, m.x(0.5f, 0.5f), 1e-5f); assertEquals(0.5f, m.y(0.5f, 0.5f), 1e-5f)
        val s = visibleMapping(false, tx, ty, Alignment(scale = 2f), 1f)
        assertEquals(0.25f, s.x(0f, 0f), 1e-5f)
        val r = visibleMapping(false, tx, tx, Alignment(rotation = 90f), 1f)
        assertEquals(0.5f, r.x(0.5f, 0.5f), 1e-5f)
        assertEquals("rotation keeps lengths", 0.5f, kotlin.math.hypot(r.x(1f, 0.5f) - 0.5f, r.y(1f, 0.5f) - 0.5f), 1e-5f)
    }

    @Test fun parallax() {
        // offset = 0.01 + 0.02 / d
        val a = Alignment().withPoint(AlignPoint(1f, 0.03f, 0.03f)).withPoint(AlignPoint(4f, 0.015f, 0.015f))
        assertEquals(2, a.points.size)
        for (d in listOf(0.5f, 1f, 2f, 4f, 100f)) assertEquals(0.01f + 0.02f / d, a.offset(d).first, 1e-5f)
        assertEquals("same distance replaces", 0.05f, a.withPoint(AlignPoint(4.2f, 0.05f, 0f)).offset(4.2f).first, 1e-5f)
        assertEquals(0.07f, Alignment(points = listOf(AlignPoint(1f, 0.07f, 0f))).offset(9f).first, 0f)
        assertEquals(0f to 0f, Alignment(points = emptyList()).offset(1f))
        assertTrue(Alignment(points = listOf(AlignPoint(0f, 0.1f, 0f), AlignPoint(1f, 0f, 0f))).offset(1f).first.isFinite())
    }

    /** Picture as a small letter: which corner of the content lands in which corner of the screen. */
    private fun corners(m: Affine) = listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f).map { (x, y) -> Math.round(m.x(x, y)) to Math.round(m.y(x, y)) }

    /** Phone camera content (upright) → screen, as LiveView composes it. */
    private fun shown(q: Int, p: Int, mh: Boolean, mv: Boolean, t: VisibleTurn, vx: Float, vy: Float, al: Alignment = Alignment()): Affine {
        val map = visibleMapping(p % 2 != 0, vx, vy, al, 1f, t) * Affine.quarter(q - p).inverse()
        return (map * ViewTransform(q, mh, mv).view.inverse()).inverse()
    }

    @Test fun everyRotationAndMirrorOfBothPictures() {
        val all = (0..3).flatMap { listOf(VisibleTurn(it), VisibleTurn(it, true)) }
        // p: upright for the rear lens is 1 - display rotation, for the front one 1 + display rotation
        for (display in 0..3) for (front in listOf(false, true)) {
            val p = Math.floorMod(if (front) 1 + display else 1 - display, 4)
            val (vx, vy) = if (p % 2 != 0) ty * 1.2f to tx * 1.2f else tx * 1.2f to ty * 1.2f
            for (k in 0..3) for (mh in listOf(false, true)) for (mv in listOf(false, true)) for (t in all) {
                val q = Math.floorMod(p + k, 4)
                val m = shown(q, p, mh, mv, t, vx, vy)
                val want = Affine.mirror(mh, mv) * Affine.quarter(k) * Affine.mirror(t.mirror, false) * Affine.quarter(t.quarter)
                assertEquals("$p $k $mh $mv $t", corners(want), corners(Affine.translate(0.5f, 0.5f) * m.linear * Affine.translate(-0.5f, -0.5f)))
                assertEquals(corners(want), VisibleTurn.of(m).let { corners(Affine.mirror(it.mirror, false) * Affine.quarter(it.quarter)) })
                assertEquals(0.5f, m.x(0.5f, 0.5f), 1e-4f); assertEquals(0.5f, m.y(0.5f, 0.5f), 1e-4f)
                // never stretched: one unit of angle has the same length in both directions on the screen
                val (sx, sy) = if (q % 2 != 0) ty to tx else tx to ty
                val a = kotlin.math.hypot(m.a * sx, m.b * sy) / vx; val b = kotlin.math.hypot(m.c * sx, m.d * sy) / vy
                assertEquals(a, b, 1e-4f)

                // one tap: clockwise as seen on the screen, the other picture does not move
                for (what in Turning.entries) {
                    val (q2, t2) = turn(what, q, t, mh != mv)
                    val n = shown(q2, p, mh, mv, t2, vx, vy)
                    fun flat(x: Affine) = Affine.translate(0.5f, 0.5f) * x.linear * Affine.translate(-0.5f, -0.5f)
                    assertEquals("$what", corners(if (what == Turning.THERMAL) flat(m) else Affine.quarter(1) * flat(m)), corners(flat(n)))
                    val th = corners(ViewTransform(q, mh, mv).sensorToDisplay); val th2 = corners(ViewTransform(q2, mh, mv).sensorToDisplay)
                    assertEquals(if (what == Turning.VISIBLE) th else corners(Affine.quarter(1) * ViewTransform(q, mh, mv).sensorToDisplay), th2)
                }
                val f = shown(q, p, mh, mv, t.mirrored(k), vx, vy)
                assertEquals("mirrored on the screen", corners(Affine.mirror(true, false) * want), corners(Affine.translate(0.5f, 0.5f) * f.linear * Affine.translate(-0.5f, -0.5f)))
            }
        }
        assertEquals(8, all.map { it.key }.distinct().size); assertEquals("", VisibleTurn().key)
    }

    @Test fun alignmentMovesTheSameWayInEveryRotation() {
        for (t in (0..3).flatMap { listOf(VisibleTurn(it), VisibleTurn(it, true)) }) {
            val m = shown(0, 0, false, false, t, tx, ty, Alignment(points = listOf(AlignPoint(1f, 0.1f, 0.05f))))
            assertEquals(0.6f, m.x(0.5f, 0.5f), 1e-4f); assertEquals(0.5f + 0.05f * tx / ty, m.y(0.5f, 0.5f), 1e-4f)
        }
    }

    @Test fun lyingAcrossStillCovers() {
        for (q in listOf(1, 3)) for (off in listOf(0f, 0.2f, -0.4f)) {
            val m = visibleMapping(false, tx, ty, Alignment(rotation = 5f, points = listOf(AlignPoint(1f, off, off))), 1f, VisibleTurn(q))
            val c = Affine.covering(m)
            for ((x, y) in listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f)) { assertTrue(c.x(x, y) in -1e-4f..1.0001f); assertTrue(c.y(x, y) in -1e-4f..1.0001f) }
            assertEquals("not stretched", m.a * c.b, m.b * c.a, 1e-5f); assertEquals(m.a * c.d, m.d * c.a, 1e-5f)
        }
        val inside = visibleMapping(false, 2 * tx, 2 * ty, Alignment(), 1f)
        same(inside, Affine.covering(inside))
    }
}
