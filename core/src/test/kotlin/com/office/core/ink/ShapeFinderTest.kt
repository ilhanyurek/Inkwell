package com.office.core.ink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class ShapeFinderTest {

    private val dp = 1.6f

    /** Draws the same kind of shape [runs] times by different hands and counts what is found. */
    private fun rate(runs: Int, want: FoundShape.Kind, draw: (HandDrawn, Int) -> FloatArray): Float {
        val found = (0 until runs).map { ShapeFinder.find(draw(HandDrawn(it), it), dp)?.kind }
        val good = found.count { it == want }
        if (good < runs) println("$want: $good of $runs; others ${found.filter { it != want }.groupingBy { it }.eachCount()}")
        return good / runs.toFloat()
    }

    @Test
    fun linesAreFound() {
        val r = rate(200, FoundShape.Kind.LINE) { h, i ->
            val a = i * 0.13f
            val l = 40f + i
            h.draw(floatArrayOf(200f, 200f, 200f + l * kotlin.math.cos(a), 200f + l * kotlin.math.sin(a)), wobble = 0.6f + l * 0.006f)
        }
        assertTrue("found $r", r > 0.97f)
    }

    @Test
    fun nearlyLevelLinesBecomeLevel() {
        val s = ShapeFinder.find(HandDrawn(3).draw(floatArrayOf(50f, 100f, 250f, 107f), wobble = 1f), dp)!!
        assertEquals(FoundShape.Kind.LINE, s.kind)
        assertEquals(s.xy[1], s.xy[3], 0f)
        val steep = ShapeFinder.find(HandDrawn(3).draw(floatArrayOf(50f, 100f, 250f, 150f), wobble = 1f), dp)!!
        assertTrue(abs(steep.xy[3] - steep.xy[1]) > 40f)
    }

    @Test
    fun rectanglesAreFound() {
        val r = rate(300, FoundShape.Kind.RECTANGLE) { h, i ->
            val w = 50f + i % 7 * 25f
            val t = 45f + i % 5 * 30f
            h.draw(h.rectangle(200f, 200f, w, t, turn = (i % 9 - 4) * 0.08f, gap = (i % 4 - 1) * 0.06f), wobble = 0.012f * (w + t), round = 1.5f + i % 3)
        }
        assertTrue("found $r", r > 0.93f)
    }

    @Test
    fun aRoughSquareIsSquareAndLevel() {
        val s = ShapeFinder.find(HandDrawn(5).draw(HandDrawn(5).rectangle(150f, 150f, 100f, 94f, 0.06f, 0.04f), wobble = 1.5f), dp)!!
        assertEquals(FoundShape.Kind.RECTANGLE, s.kind)
        val xs = s.xy.filterIndexed { i, _ -> i % 2 == 0 }
        val ys = s.xy.filterIndexed { i, _ -> i % 2 == 1 }
        assertEquals("level", 2, xs.map { (it * 10).toInt() }.distinct().size)
        assertEquals("square", xs.max() - xs.min(), ys.max() - ys.min(), 0.1f)
        assertEquals(97f, xs.max() - xs.min(), 6f)
    }

    @Test
    fun circlesAndEllipsesAreFound() {
        val r = rate(300, FoundShape.Kind.ELLIPSE) { h, i ->
            val rx = 30f + i % 8 * 12f
            val ry = rx * (0.5f + i % 6 * 0.1f)
            h.draw(h.ellipse(200f, 200f, rx, ry, turn = i * 0.2f, from = i * 0.7f, sweep = 0.94f + i % 5 * 0.04f), wobble = 0.03f * ry)
        }
        assertTrue("found $r", r > 0.93f)
    }

    @Test
    fun aRoughCircleBecomesRound() {
        val h = HandDrawn(8)
        val s = ShapeFinder.find(h.draw(h.ellipse(200f, 180f, 60f, 56f, 0.3f), wobble = 1.5f), dp)!!
        assertEquals(FoundShape.Kind.ELLIPSE, s.kind)
        val radii = (0 until s.xy.size / 2).map { hypot(s.xy[2 * it] - s.centerX, s.xy[2 * it + 1] - s.centerY) }
        assertEquals(radii.min(), radii.max(), 0.2f)
        assertEquals(58f, radii.first(), 3f)
        assertEquals(200f, s.centerX, 3f)
    }

    @Test
    fun trianglesAreFound() {
        val r = rate(300, FoundShape.Kind.TRIANGLE) { h, i ->
            val size = 45f + i % 7 * 15f
            h.draw(h.polygon(3, 200f, 200f, size, size * (0.7f + i % 4 * 0.15f), turn = i * 0.37f, gap = (i % 4 - 1) * 0.05f), wobble = 0.03f * size, round = 1.5f + i % 3)
        }
        assertTrue("found $r", r > 0.93f)
    }

    @Test
    fun pentagonsHexagonsAndStarsAreFound() {
        val five = rate(150, FoundShape.Kind.POLYGON) { h, i ->
            val n = 5 + i % 2
            val size = 60f + i % 5 * 15f
            h.draw(h.polygon(n, 200f, 200f, size, size, turn = i * 0.21f), wobble = 0.018f * size, round = 1.5f)
        }
        assertTrue("found $five", five > 0.85f)
        val star = rate(100, FoundShape.Kind.POLYGON) { h, i ->
            val big = h.polygon(5, 200f, 200f, 80f, 80f, turn = i * 0.1f)
            val small = h.polygon(5, 200f, 200f, 36f, 36f, turn = i * 0.1f + 0.628f)
            val c = FloatArray(22) { k -> val p = k / 2; if (p == 10) big[k % 2] else if (p % 2 == 0) big[p + k % 2] else small[p - 1 + k % 2] }
            h.draw(c, wobble = 1f, round = 1.2f)
        }
        assertTrue("found $star", star > 0.85f)
    }

    @Test
    fun arrowsAreFound() {
        val r = rate(200, FoundShape.Kind.ARROW) { h, i ->
            val a = i * 0.31f
            val l = 90f + i % 6 * 20f
            fun at(along: Float, side: Float) = floatArrayOf(
                200f + along * kotlin.math.cos(a) - side * kotlin.math.sin(a),
                200f + along * kotlin.math.sin(a) + side * kotlin.math.cos(a),
            )
            val head = 18f + i % 3 * 5f
            // Out to one side, back to the tip and out to the other; or straight across.
            val c = if (i % 2 == 0) at(0f, 0f) + at(l, 0f) + at(l - head, -head * 0.6f) + at(l, 0f) + at(l - head, head * 0.6f)
            else at(0f, 0f) + at(l, 0f) + at(l - head, -head * 0.6f) + at(l - head, head * 0.6f)
            h.draw(c, wobble = 1f, round = 1f)
        }
        assertTrue("found $r", r > 0.9f)
    }

    @Test
    fun joinedLinesAndCurvesAreFound() {
        val l = rate(150, FoundShape.Kind.POLYLINE) { h, i ->
            val k = 60f + i % 5 * 20f
            val c = when (i % 3) {
                0 -> floatArrayOf(100f, 100f, 100f, 100f + k, 100f + 1.4f * k, 100f + k)
                1 -> floatArrayOf(100f, 100f, 100f + k, 100f, 100f, 100f + k, 100f + k, 100f + k)
                else -> floatArrayOf(100f, 200f, 130f, 230f, 130f + k, 230f - k)
            }
            h.draw(c, wobble = 0.8f, round = 1.2f)
        }
        assertTrue("found $l", l > 0.9f)
        val c = rate(150, FoundShape.Kind.CURVE) { h, i ->
            h.draw(h.ellipse(200f, 200f, 70f + i % 5 * 10f, 60f, turn = i * 0.4f, sweep = 0.3f + i % 4 * 0.08f), wobble = 1f)
        }
        assertTrue("found $c", c > 0.9f)
    }

    @Test
    fun scribblesAndLettersAreLeftAlone() {
        val rnd = kotlin.random.Random(4)
        val left = (0 until 60).count { i ->
            val c = FloatArray(40) { 100f + rnd.nextFloat() * 90f }
            ShapeFinder.find(HandDrawn(i).draw(c, wobble = 1f), dp) == null
        }
        assertTrue("left $left of 60", left > 55)
        assertEquals(null, ShapeFinder.find(floatArrayOf(1f, 1f, 1f, 1.2f, 1.1f, 1f), dp))
        assertEquals(null, ShapeFinder.find(FloatArray(0), dp))
        assertEquals(null, ShapeFinder.find(floatArrayOf(5f, 5f, 1f), dp))
    }

    @Test
    fun theEndOfALineFollowsThePen() {
        val line = FoundShape.line(0f, 0f, 100f, 0f)
        val moved = line.follow(100f, 0f, 80f, 60f)
        assertEquals(80f, moved.xy[2], 0.01f)
        assertEquals(60f, moved.xy[3], 0.01f)
        // Nearly upright becomes upright.
        val up = line.follow(100f, 0f, 2f, 90f)
        assertEquals(0f, up.xy[2], 0.01f)
        val arrow = FoundShape.arrow(0f, 0f, 100f, 0f).follow(100f, 0f, 150f, 0f)
        assertEquals(FoundShape.Kind.ARROW, arrow.kind)
        assertEquals(150f, arrow.xy[2], 0.01f)
        assertNotNull(arrow)
    }

    @Test
    fun otherShapesGrowAroundTheirMiddle() {
        val r = FoundShape.rectangle(0f, 0f, 100f, 50f)
        val grown = r.follow(100f, 50f, 150f, 75f)
        assertEquals(50f, grown.centerX, 0.01f)
        assertEquals(200f, grown.xy.filterIndexed { i, _ -> i % 2 == 0 }.let { it.max() - it.min() }, 0.5f)
        // A slight turn of the hand does not tilt it.
        val level = r.follow(100f, 50f, 100f, 54f)
        assertEquals(level.xy[1], level.xy[3], 0.01f)
    }
}
