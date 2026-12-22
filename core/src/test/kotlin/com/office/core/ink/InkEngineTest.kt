package com.office.core.ink

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

class InkEngineTest {

    private fun line(vararg xy: Float, w: Float = 2f, pen: Pen = Pen.BALLPOINT) =
        Stroke(pen, 0x112233, w, FloatArray(xy.size / 2 * 3) { if (it % 3 == 2) w else xy[it / 3 * 2 + it % 3] })

    private fun area(p: FloatArray): Float {
        var a = 0f
        val n = p.size / 2
        for (i in 0 until n) { val k = (i + 1) % n; a += p[2 * i] * p[2 * k + 1] - p[2 * k] * p[2 * i + 1] }
        return a / 2
    }

    /** How often the outline goes around a point: 0 is outside. */
    private fun winding(list: List<InkArea>, x: Float, y: Float): Int {
        var w = 0
        for (area in list) {
            val p = area.xy
            val n = p.size / 2
            for (i in 0 until n) {
                val k = (i + 1) % n
                val y0 = p[2 * i + 1]
                val y1 = p[2 * k + 1]
                val side = (p[2 * k] - p[2 * i]) * (y - y0) - (x - p[2 * i]) * (y1 - y0)
                if (y0 <= y && y1 > y && side > 0) w++
                if (y0 > y && y1 <= y && side < 0) w--
            }
        }
        return w
    }

    @Test
    fun outlinesCoverTheLineAndNothingElse() {
        val rnd = Random(2)
        repeat(60) { run ->
            // Loops, cusps and sharp turns with changing thickness; on every other run the thickness jumps about.
            val p = Floats()
            val wild = run % 2 == 0
            var w = 3f
            var x = 50f
            var y = 50f
            var a = 0f
            repeat(40) {
                a += (rnd.nextFloat() - 0.5f) * (if (run % 3 == 0) 5f else 1.6f)
                val d = 0.5f + rnd.nextFloat() * 6f
                x += d * cos(a); y += d * sin(a)
                w = (w + (rnd.nextFloat() - 0.5f) * d * 0.5f).coerceIn(0.5f, 8f)
                p.add(x, y, if (wild) 0.6f + rnd.nextFloat() * 7f else w)
            }
            val s = Stroke(Pen.BRUSH, 0, 4f, p.toArray())
            val outline = InkPaths.outline(s, 0.05f)
            assertTrue("all polygons turn the same way", outline.all { area(it.xy) <= 1e-3f })
            val flat = Floats()
            InkPaths.flatten(s.points, s.size, false, 0.05f, flat)
            for (i in 0 until flat.size / 3) {
                val fx = flat.data[3 * i]
                val fy = flat.data[3 * i + 1]
                val r = flat.data[3 * i + 2]
                assertTrue("run $run: the middle is covered", winding(outline, fx + 0.011f, fy + 0.013f) != 0)
                // Most of the disc around each point belongs to the line.
                if (!wild) for (k in 0..3) {
                    val b = k * PI / 2 + 0.3
                    assertTrue("run $run: inside the edge", winding(outline, fx + (r * 0.85f * cos(b)).toFloat(), fy + (r * 0.85f * sin(b)).toFloat()) != 0)
                }
            }
            // Points well away from the line are not covered.
            repeat(200) {
                val qx = s.bounds.left - 10 + rnd.nextFloat() * (s.bounds.width + 20)
                val qy = s.bounds.top - 10 + rnd.nextFloat() * (s.bounds.height + 20)
                val clear = (1 until flat.size / 3).all { i ->
                    InkEdit.distance(qx, qy, flat.data[3 * i - 3], flat.data[3 * i - 2], flat.data[3 * i], flat.data[3 * i + 1]) >
                        maxOf(flat.data[3 * i - 1], flat.data[3 * i + 2]) * 1.06f + 0.1f
                }
                if (clear) assertEquals("run $run: outside at $qx,$qy", 0, winding(outline, qx, qy))
            }
        }
    }

    private fun write(pen: Pen, smoothing: Float, pressure: Boolean, noise: Float, speed: Float = 0.5f): StrokeBuilder {
        val b = StrokeBuilder(pen, 2f, 1.6f, smoothing, pressure)
        val rnd = Random(1)
        var t = 0L
        for (i in 0..150) {
            val s = i * speed * 4 / 1.6f
            b.add(s + (rnd.nextFloat() - 0.5f) * noise, 40f + 12 * sin(s / 12f) + (rnd.nextFloat() - 0.5f) * noise, 0.3f + 0.3f * sin(s / 20f), 0f, t)
            t += 4
        }
        return b
    }

    /** How unsteady a line is: the mean change of direction per point of length. */
    private fun shake(s: Stroke): Float {
        val flat = Floats()
        InkPaths.flatten(s.points, s.size, false, 0.05f, flat)
        var sum = 0f
        for (i in 2 until flat.size / 3) {
            val ux = flat.data[3 * i - 3] - flat.data[3 * i - 6]
            val uy = flat.data[3 * i - 2] - flat.data[3 * i - 5]
            val vx = flat.data[3 * i] - flat.data[3 * i - 3]
            val vy = flat.data[3 * i + 1] - flat.data[3 * i - 2]
            sum += abs(kotlin.math.atan2(ux * vy - uy * vx, ux * vx + uy * vy))
        }
        return sum / InkEdit.length(s)
    }

    @Test
    fun smoothingCalmsAShakyHand() {
        val rough = write(Pen.BALLPOINT, 0f, false, 1.2f).finish(0)!!
        val calm = write(Pen.BALLPOINT, 0.8f, false, 1.2f).finish(0)!!
        assertTrue("${shake(rough)} and ${shake(calm)}", shake(calm) < shake(rough) * 0.35f)
        // The line still starts and ends where the pen did.
        assertEquals(rough.x(0), calm.x(0), 0.01f)
        assertEquals(rough.x(rough.size - 1), calm.x(calm.size - 1), 0.5f)
        assertEquals(rough.y(rough.size - 1), calm.y(calm.size - 1), 0.5f)
    }

    @Test
    fun theTailReachesTheTip() {
        val b = write(Pen.FOUNTAIN, 0.9f, true, 0f)
        val tail = Floats()
        b.tail(tail)
        assertTrue(tail.size >= 3)
        val s = 150 * 0.5f * 4 / 1.6f
        assertEquals(s, tail.data[tail.size - 3], 0.3f)
        // Drawing the tail does not change the stroke.
        val before = b.count
        repeat(3) { tail.clear(); b.tail(tail, floatArrayOf(s + 4, 40f, 0.4f, 8f)) }
        assertEquals(before, b.count)
        assertEquals(s + 4, tail.data[tail.size - 3], 0.3f)
    }

    @Test
    fun pensReactInTheirOwnWay() {
        val ball = write(Pen.BALLPOINT, 0.2f, true, 0f).finish(0)!!
        assertTrue(ball.uniform)
        val fountain = write(Pen.FOUNTAIN, 0.2f, true, 0f).finish(0)!!
        assertTrue(!fountain.uniform)
        val brush = write(Pen.BRUSH, 0.2f, true, 0f).finish(0)!!
        fun range(s: Stroke) = (0 until s.size).map { s.w(it) }.let { it.max() - it.min() }
        assertTrue("the brush follows the pressure most", range(brush) > range(fountain))
        // The flat nib: a line along the nib is thin, one across it is thick.
        fun nib(dx: Float, dy: Float): Float {
            val b = StrokeBuilder(Pen.CALLIGRAPHY, 4f, 1.6f, 0f, true)
            for (i in 0..40) b.add(100 + dx * i, 100 + dy * i, 0.5f, 0f, i * 8L)
            val s = b.finish(0)!!
            return s.w(s.size / 2)
        }
        assertTrue("${nib(1.4f, -1.4f)} and ${nib(1.4f, 1.4f)}", nib(1.4f, 1.4f) > 2.5f * nib(1.4f, -1.4f))
    }

    @Test
    fun aTapMakesADot() {
        for (pen in Pen.entries) {
            val b = StrokeBuilder(pen, 2f, 1.6f, 0.3f, false)
            b.add(10f, 10f, 0.2f, 0f, 0)
            b.add(10.1f, 10.05f, 0.4f, 0f, 8)
            b.add(10.05f, 10.1f, 0.1f, 0f, 16)
            val s = b.finish(0x123456)!!
            assertEquals("$pen", 1, s.size)
            assertTrue("$pen is ${s.w(0)}", s.w(0) > 1.2f)
        }
        assertNull(StrokeBuilder(Pen.BALLPOINT, 2f, 1f).finish(0))
    }

    @Test
    fun simplifyKeepsTheLine() {
        val p = Floats()
        for (i in 0..400) p.add(i * 0.5f, 20 * sin(i * 0.03f), 2f + sin(i * 0.05f))
        val full = p.toArray()
        val few = InkPaths.simplify(full, 0.06f)
        assertTrue("${few.size / 3} of ${full.size / 3}", few.size < full.size / 4)
        for (i in 0 until full.size / 3) {
            val d = (1 until few.size / 3).minOf { InkEdit.distance(full[3 * i], full[3 * i + 1], few[3 * it - 3], few[3 * it - 2], few[3 * it], few[3 * it + 1]) }
            assertTrue(d <= 0.061f)
        }
    }

    // Erasing

    @Test
    fun theEraserCutsAGapAsWideAsItself() {
        val s = line(0f, 0f, 100f, 0f, w = 4f)
        val left = InkEdit.cut(s, 50f, -10f, 50f, 10f, 5f)!!
        assertEquals(2, left.size)
        // The round ends of the pieces touch the eraser: 5 for it, 2 for half the line.
        assertEquals(43f, left[0].x(left[0].size - 1), 0.02f)
        assertEquals(57f, left[1].x(0), 0.02f)
        assertNull("beside the line", InkEdit.cut(s, 50f, 8f, 60f, 8f, 5f))
        assertEquals("all of it", 0, InkEdit.cut(s, 0f, 0f, 100f, 0f, 5f)!!.size)
        assertEquals("one end", 1, InkEdit.cut(s, 0f, 0f, 2f, 0f, 3f)!!.size)
    }

    @Test
    fun cuttingInsideALongSideWorks() {
        // The eraser is much smaller than the distance between two points of the line.
        val left = InkEdit.cut(line(0f, 0f, 300f, 200f, w = 1f), 150f, 100f, 150.5f, 100f, 1f)!!
        assertEquals(2, left.size)
        assertTrue(InkEdit.length(left[0]) > 175 && InkEdit.length(left[1]) > 175)
    }

    @Test
    fun aCutRingStaysOnePiece() {
        val ring = FoundShape.ellipse(100f, 100f, 50f, 50f).stroke(Pen.BALLPOINT, 0, 2f)
        assertTrue(ring.closed)
        // Not at its first point, which is on the right.
        val left = InkEdit.cut(ring, 50f, 100f, 50f, 101f, 5f)!!
        assertEquals(1, left.size)
        assertTrue(!left[0].closed)
        assertEquals(2 * PI.toFloat() * 50 - 12, InkEdit.length(left[0]), 3f)
        val square = FoundShape.rectangle(0f, 0f, 100f, 100f).stroke(Pen.BALLPOINT, 0, 2f, fill = 0xFF0000)
        val open = InkEdit.cut(square, 0f, 50f, 0f, 50f, 4f)!!
        assertEquals(1, open.size)
        assertNull(open[0].fill)
        assertEquals(390f, InkEdit.length(open[0]), 1f)
    }

    @Test
    fun touchingFindsStrokesTextAndPictures() {
        val s = line(0f, 0f, 100f, 0f)
        assertTrue(InkEdit.touches(s, 50f, -20f, 50f, 20f, 1f))
        assertTrue(!InkEdit.touches(s, 50f, 5f, 60f, 5f, 1f))
        val filled = FoundShape.rectangle(0f, 0f, 100f, 100f).stroke(Pen.BALLPOINT, 0, 2f, fill = 0xFF0000)
        assertTrue(InkEdit.touches(filled, 50f, 50f, 50f, 50f, 1f))
        val empty = FoundShape.rectangle(0f, 0f, 100f, 100f).stroke(Pen.BALLPOINT, 0, 2f)
        assertTrue(!InkEdit.touches(empty, 50f, 50f, 50f, 50f, 1f))
        val picture = ImageItem("a", 0f, 0f, 100f, 20f, (PI / 2).toFloat())
        assertTrue("turned upright", picture.hit(50f, 50f) && !picture.hit(5f, 10f))
        assertEquals(40f, picture.bounds.left, 0.01f)
        assertEquals(1, InkEdit.at(listOf(picture, s), 50f, 1f, 3f))
        assertEquals(0, InkEdit.at(listOf(picture, s), 50f, 40f, 3f))
        assertEquals(-1, InkEdit.at(listOf(picture, s), 200f, 200f, 3f))
    }

    // Selecting

    @Test
    fun theLassoCatchesWhatIsMostlyInside() {
        val items = listOf(
            line(10f, 10f, 40f, 10f),
            line(30f, 30f, 200f, 30f),
            line(45f, 45f),
            TextItem("a", 10f, 20f, 30f, 10f, 10f, 0),
            ImageItem("b", 100f, 100f, 50f, 50f),
        )
        val lasso = floatArrayOf(0f, 0f, 60f, 0f, 60f, 60f, 0f, 60f)
        assertEquals(listOf(0, 2, 3), InkEdit.caught(items, lasso))
        assertEquals(emptyList<Int>(), InkEdit.caught(items, floatArrayOf(0f, 0f, 1f, 1f)))
    }

    @Test
    fun movingTurningAndScalingAddUp() {
        val t = Similarity.about(10f, 20f, 2f, 0.5f).then(Similarity.move(3f, 4f))
        assertEquals(13f, t.x(10f, 20f), 0.001f)
        assertEquals(24f, t.y(10f, 20f), 0.001f)
        assertEquals(2f, t.scale, 0.001f)
        assertEquals(0.5f, t.angle, 0.001f)
        val s = line(0f, 0f, 10f, 0f).transformed(t)
        assertEquals(4f, s.w(0), 0.001f)
        assertEquals(20f, hypot(s.x(1) - s.x(0), s.y(1) - s.y(0)), 0.001f)
        val text = TextItem("x", 0f, 0f, 100f, 20f, 12f, 0).transformed(Similarity.about(50f, 10f, 2f, 0f))
        assertEquals(24f, text.size, 0.001f)
        assertEquals(-50f, text.left, 0.001f)
        assertEquals(200f, text.width, 0.001f)
    }

    // Straightening

    /** Zigzag words on a line that leans and sags, with dots above some letters. */
    private fun writing(top: Float, lean: Float, sag: Float, rnd: Random): List<Stroke> {
        val out = ArrayList<Stroke>()
        var x = 40f
        fun base(at: Float) = top + (at - 40) * lean + sag * ((at - 240) / 200).let { it * it }
        repeat(6) {
            val word = Floats()
            repeat(6) { k ->
                word.add(x, base(x) + (if (k % 2 == 0) 0f else -10f) + rnd.nextFloat(), 1.5f)
                x += 7
            }
            out += Stroke(Pen.BALLPOINT, 0, 1.5f, word.toArray())
            out += Stroke(Pen.BALLPOINT, 0, 1.5f, floatArrayOf(x - 14, base(x - 14) - 14, 1.5f))
            x += 14
        }
        return out
    }

    private fun lean(words: List<Stroke>): Float {
        val first = words.first().bounds.centerY
        val last = words[words.size - 2].bounds.centerY
        return abs(last - first)
    }

    @Test
    fun handwritingIsStraightenedLineByLine() {
        val rnd = Random(7)
        val a = writing(100f, 0.12f, 5f, rnd)
        val b = writing(140f, 0.10f, -4f, rnd)
        assertTrue(lean(a) > 25 && lean(b) > 20)
        val all = InkEdit.straighten(a + b)
        assertEquals(a.size + b.size, all.size)
        val first = all.take(a.size)
        val second = all.drop(a.size)
        for (l in listOf(first, second)) {
            val words = l.filter { it.size > 1 }
            val middles = words.map { it.bounds.centerY }
            assertTrue("level: $middles", middles.max() - middles.min() < 3.5f)
            // The dots stay above their words.
            for (i in l.indices step 2) {
                assertEquals(l[i].bounds.right - 7f, l[i + 1].bounds.centerX, 3f)
                assertTrue(l[i + 1].bounds.centerY < l[i].bounds.top + 4)
            }
        }
        assertTrue("the lines keep their order", second.first().bounds.centerY - first.first().bounds.centerY > 25)
        assertEquals(emptyList<Stroke>(), InkEdit.straighten(emptyList()))
    }

    @Test
    fun levelWritingStaysAsItIs() {
        val words = writing(100f, 0f, 0f, Random(3))
        val out = InkEdit.straighten(words)
        for (i in words.indices) {
            assertEquals(words[i].bounds.centerX, out[i].bounds.centerX, 1.5f)
            assertEquals(words[i].bounds.centerY, out[i].bounds.centerY, 1.5f)
        }
    }

    // The file

    @Test
    fun pagesAreWrittenAndReadBack() {
        val rnd = Random(9)
        val items = ArrayList<InkItem>()
        repeat(300) {
            val p = FloatArray(3 * (1 + rnd.nextInt(80))) { i -> if (i % 3 == 2) 0.5f + rnd.nextFloat() * 6 else rnd.nextFloat() * 800 - 50 }
            items += Stroke(Pen.entries[rnd.nextInt(6)], rnd.nextInt(0x1000000), rnd.nextFloat() * 9, p, rnd.nextBoolean(), rnd.nextBoolean(), Dash.entries[rnd.nextInt(3)], if (rnd.nextBoolean()) rnd.nextInt(0x1000000) else null)
        }
        items += TextItem("Günaydın, ışık 😀\nsecond line", 10f, 20f, 200f, 40f, 14f, 0x00FF00, 0.3f, true)
        items += ImageItem("img-1.jpg", 1f, 2f, 3f, 4f, -0.5f)
        val data = InkFile.write(items)
        val back = InkFile.read(data)
        assertEquals(items.size, back.size)
        for (i in 0 until 300) {
            val a = items[i] as Stroke
            val b = back[i] as Stroke
            assertEquals(a.pen, b.pen); assertEquals(a.color, b.color); assertEquals(a.fill, b.fill)
            assertEquals(a.dash, b.dash); assertEquals(a.straight, b.straight); assertEquals(a.closed, b.closed)
            assertArrayEquals(a.points, b.points, 0.0026f)
        }
        val t = back[300] as TextItem
        assertEquals("Günaydın, ışık 😀\nsecond line", t.text)
        assertTrue(t.bold && t.color == 0x00FF00 && t.size == 14f && t.angle == 0.3f)
        assertEquals("img-1.jpg", (back[301] as ImageItem).media)
        assertArrayEquals("writing again changes nothing", data, InkFile.write(back))
        assertEquals(0, InkFile.read(InkFile.write(emptyList())).size)
    }

    @Test
    fun unknownItemsAreSkippedAndDamageIsNoticed() {
        val data = InkFile.write(listOf(line(1f, 2f, 3f, 4f)))
        // One item of a kind that does not exist yet, three bytes long, before the stroke.
        val newer = data.copyOfRange(0, 5) + byteArrayOf(2, 99, 3, 1, 2, 3) + data.copyOfRange(6, data.size)
        assertEquals(1, InkFile.read(newer).size)
        for (cut in listOf(0, 3, 6, 9, data.size - 1)) {
            val e = runCatching { InkFile.read(data.copyOf(cut)) }.exceptionOrNull()
            assertNotNull("cut at $cut", e)
            assertTrue("$e", e is java.io.IOException)
        }
        val rnd = Random(5)
        repeat(3000) {
            val broken = data.copyOf().also { d -> d[rnd.nextInt(d.size)] = rnd.nextInt().toByte() }
            try { InkFile.read(broken) } catch (_: java.io.IOException) { }
        }
    }
}
