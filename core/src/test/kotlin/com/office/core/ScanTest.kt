package com.office.core

import com.office.core.scan.DocumentDetector
import com.office.core.scan.ImageFilters
import com.office.core.scan.Pt
import com.office.core.scan.Quad
import com.office.core.scan.ScanFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.random.Random

class ScanTest {

    private fun grey(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    /** A photo: a light page with lines of "text" on a darker, slightly noisy table. */
    private fun photo(w: Int, h: Int, page: List<Pt>, table: Int = 70, paper: Int = 225, seed: Int = 1): IntArray {
        val rnd = Random(seed)
        fun inside(x: Float, y: Float): Boolean {
            var sign = 0
            for (i in 0 until 4) {
                val a = page[i]; val b = page[(i + 1) % 4]
                val cross = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)
                val s = if (cross >= 0) 1 else -1
                if (sign == 0) sign = s else if (s != sign) return false
            }
            return true
        }
        return IntArray(w * h) { i ->
            val x = i % w + 0.5f
            val y = i / w + 0.5f
            val noise = rnd.nextInt(-12, 13)
            if (inside(x, y)) {
                // Text lines every 24 px, a bit of shadow towards the right.
                val text = (y.toInt() / 6) % 4 == 0 && (x.toInt() / 9) % 5 != 0
                val shade = (x / w * 25).toInt()
                grey(((if (text) 60 else paper) - shade + noise).coerceIn(0, 255))
            } else {
                grey((table + noise).coerceIn(0, 255))
            }
        }
    }

    private fun assertNear(expected: Pt, actual: Pt, tolerance: Float) {
        val d = hypot((expected.x - actual.x).toDouble(), (expected.y - actual.y).toDouble())
        assertTrue("expected $expected, got $actual (off by $d)", d <= tolerance)
    }

    @Test
    fun findsATiltedPage() {
        val w = 1200
        val h = 1600
        val page = listOf(Pt(230f, 180f), Pt(1010f, 260f), Pt(950f, 1420f), Pt(150f, 1330f))
        val quad = DocumentDetector.detect(photo(w, h, page), w, h)
        assertNotNull(quad)
        val tol = 0.02f * h
        assertNear(page[0], quad!!.topLeft, tol)
        assertNear(page[1], quad.topRight, tol)
        assertNear(page[2], quad.bottomRight, tol)
        assertNear(page[3], quad.bottomLeft, tol)
    }

    @Test
    fun findsAPageTurnedFortyDegrees() {
        val w = 1000
        val h = 1000
        // A rectangle turned by about 40 degrees.
        val page = listOf(Pt(500f, 120f), Pt(860f, 420f), Pt(520f, 830f), Pt(160f, 530f))
        val quad = DocumentDetector.detect(photo(w, h, page, seed = 7), w, h)
        assertNotNull(quad)
        val found = quad!!.corners
        for (p in page) assertTrue("no corner near $p in $found", found.any { hypot((it.x - p.x).toDouble(), (it.y - p.y).toDouble()) < 25 })
    }

    @Test
    fun noPageInAPlainPicture() {
        val w = 600
        val h = 800
        val rnd = Random(3)
        val plain = IntArray(w * h) { grey(120 + rnd.nextInt(-10, 11)) }
        assertNull(DocumentDetector.detect(plain, w, h))
    }

    @Test
    fun quadHelpers() {
        val q = Quad.ordered(listOf(Pt(90f, 10f), Pt(10f, 12f), Pt(12f, 95f), Pt(88f, 90f)))
        assertEquals(Pt(10f, 12f), q.topLeft)
        assertEquals(Pt(90f, 10f), q.topRight)
        assertEquals(Pt(88f, 90f), q.bottomRight)
        assertEquals(Pt(12f, 95f), q.bottomLeft)
        assertTrue(q.isConvex)
        val (ow, oh) = q.outputSize()
        assertTrue(ow in 79..81 && oh in 82..84)
        // Turning a 100×50 photo clockwise: the old top-left corner moves to the top right.
        val r = Quad.full(100, 50).rotatedClockwise(100, 50)
        assertEquals(Pt(0f, 0f), r.topLeft)
        assertEquals(Pt(50f, 100f), r.bottomRight)
        assertEquals(Pt(50f, 0f), r.topRight)
        val bow = Quad(Pt(0f, 0f), Pt(10f, 10f), Pt(10f, 0f), Pt(0f, 10f))
        assertTrue(!bow.isConvex)
        assertTrue("a mirrored page", !Quad(Pt(10f, 0f), Pt(0f, 0f), Pt(0f, 10f), Pt(10f, 10f)).isConvex)
    }

    @Test
    fun autoFilterWhitensShadowsAndKeepsInk() {
        val w = 400
        val h = 300
        // Paper lit from the left: 230 fading to 140, with dark text and a red mark.
        val px = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val paper = 230 - x * 90 / w
            when {
                y in 100..110 && x in 40..360 -> grey(40)
                y in 200..215 && x in 300..340 -> (0xFF shl 24) or (200 shl 16) or (30 shl 8) or 30
                else -> grey(paper)
            }
        }
        val out = ImageFilters.apply(ScanFilter.AUTO, px, w, h)
        fun lum(x: Int, y: Int) = ImageFilters.luminance(out[y * w + x])
        assertTrue("left paper ${lum(20, 30)}", lum(20, 30) >= 245)
        assertTrue("right paper ${lum(380, 30)}", lum(380, 30) >= 245)
        assertTrue("text ${lum(200, 105)}", lum(200, 105) < 90)
        val red = out[207 * w + 320]
        assertTrue("red stays red", ((red shr 16) and 0xFF) > 150 && ((red shr 8) and 0xFF) < 90)
    }

    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    /** An invoice under a warm lamp: a dark blue heading with white letters, black text, a red line and a grey photo. */
    private fun invoice(w: Int, h: Int, shade: (x: Int, y: Int) -> Double) = IntArray(w * h) { i ->
        val x = i % w
        val y = i / w
        val s = shade(x, y)
        fun lit(r: Int, g: Int, b: Int) = rgb((r * s).toInt(), (g * s * 0.9).toInt(), (b * s * 0.72).toInt())
        when {
            y in 40..180 && x in 0 until w -> if (y in 90..120 && x in 60..400 && x % 24 < 10) lit(250, 250, 250) else lit(24, 48, 120)
            y in 300..316 && x in 60..700 && x % 20 < 9 -> lit(30, 30, 30)
            y in 400..408 && x in 60..700 -> lit(210, 30, 30)
            y in 600..900 && x in 100..500 -> lit(70, 70, 70)
            else -> lit(250, 250, 250)
        }
    }

    @Test
    fun warmLightIsTakenOutAndDarkAreasStayDark() {
        val w = 800
        val h = 1100
        for ((name, shade) in listOf<Pair<String, (Int, Int) -> Double>>("even" to { _, _ -> 1.0 }, "shadow" to { x, _ -> 1.0 - 0.45 * x / w })) {
            val out = ImageFilters.enhance(invoice(w, h, shade), w, h)
            fun at(x: Int, y: Int) = out[y * w + x]
            fun red(c: Int) = (c shr 16) and 0xFF
            fun green(c: Int) = (c shr 8) and 0xFF
            fun blue(c: Int) = c and 0xFF
            for ((x, y) in listOf(20 to 20, 780 to 500, 400 to 350, 60 to 1080, 700 to 750)) assertEquals("$name: paper at $x, $y", rgb(255, 255, 255), at(x, y))
            for (x in listOf(30, 500, 780)) at(x, 60).let { assertTrue("$name: heading at $x is ${red(it)}, ${green(it)}, ${blue(it)}", red(it) < 70 && green(it) < 90 && blue(it) in 70..190) }
            assertTrue("$name: letters in the heading", ImageFilters.luminance(at(76, 100)) > 235)
            assertTrue("$name: text", ImageFilters.luminance(at(62, 308)) < 70)
            at(300, 404).let { assertTrue("$name: red line is ${red(it)}, ${green(it)}, ${blue(it)}", red(it) > 170 && green(it) < 70 && blue(it) < 70) }
            assertTrue("$name: photo ${ImageFilters.luminance(at(300, 750))}", ImageFilters.luminance(at(300, 750)) < 120)

            val bw = ImageFilters.blackWhite(invoice(w, h, shade), w, h)
            fun black(x: Int, y: Int) = bw[y * w + x] != -1
            assertTrue("$name: heading is black", black(30, 60) && black(500, 60) && black(780, 160))
            assertTrue("$name: its letters are white", !black(76, 100))
            assertTrue("$name: text and photo are black", black(62, 308) && black(300, 750))
            assertTrue("$name: paper is white", listOf(20 to 20, 780 to 500, 400 to 350, 60 to 1080).none { (x, y) -> black(x, y) })
        }
    }

    @Test
    fun blackAndWhiteIsTwoColours() {
        val w = 300
        val h = 200
        val px = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            if (y in 90..96 && x in 50..250) grey(70) else grey(200 - x / 4)
        }
        val out = ImageFilters.blackWhite(px, w, h)
        assertTrue(out.all { it == -1 || it == 0xFF000000.toInt() })
        assertEquals(0xFF000000.toInt(), out[93 * w + 150])
        assertEquals(-1, out[30 * w + 20])
        assertEquals(-1, out[30 * w + 280])
    }
}
