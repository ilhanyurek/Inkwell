package com.office.app.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.ui.ink.InkPage
import com.office.app.ui.ink.InkRender
import com.office.app.ui.ink.PageSource
import com.office.app.ui.pdf.AnnotationInfo
import com.office.app.ui.pdf.EraseCut
import com.office.app.ui.pdf.InkGroup
import com.office.app.ui.pdf.InkStyle
import com.office.app.ui.pdf.MarkInk
import com.office.app.ui.pdf.MarkLayer
import com.office.app.ui.pdf.MarkReader
import com.office.app.ui.pdf.PagePoint
import com.office.app.ui.pdf.PdfInk
import com.office.app.ui.pdf.PdfMarks
import com.office.app.ui.pdf.ShapeKind
import com.office.app.ui.pdf.StrokeKey
import com.office.core.ink.Dash
import com.office.core.ink.Paper
import com.office.core.ink.PaperStyle
import com.office.core.ink.Pen
import com.office.core.ink.Similarity
import com.office.core.ink.Stroke
import com.office.core.ink.StrokeBuilder
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup
import com.tom_roush.pdfbox.rendering.PDFRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.sin

/** Handwriting in PDF files: other apps find ordinary ink in them, this app the very strokes that were drawn. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PdfInkTest {

    private val dir = File(System.getProperty("user.dir"), "build/ink-pdf").apply { mkdirs() }

    private fun wave(pen: Pen, color: Int, width: Float, y: Float, dash: Dash = Dash.SOLID, x: Float = 60f): Stroke {
        val b = StrokeBuilder(pen, width, 1.6f, 0.35f, pressure = true)
        for (i in 0..100) b.add(x + i * 1.6f, y + 12 * sin(i / 9f), 0.35f + 0.3f * sin(i / 15f), 0.5f, i * 8L)
        return b.finish(color, dash)!!
    }
    private fun ball(y: Float, color: Int = 0x1A1D23) = wave(Pen.BALLPOINT, color, 1.2f, y)

    private fun paper(rotation: Int = 0, box: PDRectangle? = null) = PDDocument().apply {
        addPage(PDPage(PDRectangle(595.28f, 841.89f)).also { p -> p.rotation = rotation; box?.let { p.cropBox = it } })
    }

    private fun PDDocument.reloaded(): PDDocument {
        val bytes = ByteArrayOutputStream().also { save(it) }.toByteArray()
        close()
        return PDDocument.load(bytes)
    }

    private fun PDDocument.marks() = MarkReader.read(this)
    private fun groups(marks: List<AnnotationInfo>, w: Float = 595f, h: Float = 841f) = marks.filter { it.ink != null && !it.locked }.map { InkGroup(it.id, it.index, it.ink!!.on(w, h)) }
    private fun PDDocument.write(groups: List<InkGroup>, items: List<Stroke>, open: MutableSet<String> = HashSet(), w: Float = 595f, h: Float = 841f) = PdfInk.write(this, 0, w, h, groups, items, open)
    private fun PDDocument.annotations() = getPage(0).annotations
    private fun List<InkGroup>.all() = flatMap { it.strokes }

    private fun same(expected: Stroke, actual: Stroke, what: String, tolerance: Float = 0.02f) {
        assertEquals("$what: pen", expected.pen, actual.pen)
        assertEquals("$what: colour", expected.color, actual.color)
        assertEquals("$what: width", expected.width, actual.width, 1e-4f)
        assertEquals("$what: dash", expected.dash, actual.dash)
        assertEquals("$what: fill", expected.fill, actual.fill)
        assertEquals("$what: straight and closed", expected.straight to expected.closed, actual.straight to actual.closed)
        assertEquals("$what: points", expected.size, actual.size)
        for (i in expected.points.indices) assertEquals("$what: number $i", expected.points[i], actual.points[i], tolerance)
    }

    @Test
    fun strokesComeBackAsTheyWereDrawn() {
        val drawn = listOf(
            ball(60f), ball(90f), wave(Pen.FOUNTAIN, 0x1E3A8A, 1.5f, 130f), wave(Pen.BRUSH, 0xD93A2B, 5f, 180f),
            wave(Pen.CALLIGRAPHY, 0x16A34A, 4f, 230f), wave(Pen.PENCIL, 0x3A3F47, 1.4f, 280f), wave(Pen.HIGHLIGHTER, 0xFFE14D, 12f, 130f), ball(320f),
            wave(Pen.BALLPOINT, 0x7C3AED, 2f, 350f, Dash.DASHED), Stroke(Pen.BALLPOINT, 0x1A1D23, 2.5f, floatArrayOf(100f, 370f, 2.5f)),
            Stroke(Pen.BALLPOINT, 0xDB2777, 2f, floatArrayOf(60f, 380f, 2f, 160f, 380f, 2f, 160f, 420f, 2f, 60f, 420f, 2f), straight = true, closed = true, fill = Stroke.tint(0xDB2777)),
        )
        for (rotation in listOf(0, 90, 180, 270)) for (box in listOf(null, PDRectangle(40.5f, 60.25f, 500.7f, 700.9f))) {
            val at = "turned $rotation, box $box"
            val (pw, ph) = (box ?: PDRectangle(595.28f, 841.89f)).let { it.width to it.height }
            // The size as Android tells it, in whole points.
            val w = (if (rotation % 180 == 0) pw else ph).toInt().toFloat()
            val h = (if (rotation % 180 == 0) ph else pw).toInt().toFloat()
            val doc = paper(rotation, box)
            doc.write(emptyList(), drawn, w = w, h = h)
            doc.reloaded().use { again ->
                val marks = again.marks()
                // One annotation for strokes that look alike and follow each other.
                assertEquals(at, 10, marks.size)
                assertTrue(at, marks.all { it.subtype == "Ink" && it.ink!!.own && it.id != null })
                val back = groups(marks, w, h).all()
                assertEquals(at, drawn.size, back.size)
                drawn.zip(back).forEachIndexed { i, (a, b) -> same(a, b, "$at: stroke $i") }
                // What other apps read is on the same place.
                val lines = marks.flatMap { it.paths }
                drawn.zip(lines).forEachIndexed { i, (s, line) ->
                    assertEquals("$at: line $i", s.size + if (s.closed) 1 else 0, line.size)
                    for (k in 0 until s.size) {
                        assertEquals("$at: line $i, x of $k", s.x(k), line[k].x * w, 0.03f)
                        assertEquals("$at: line $i, y of $k", s.y(k), line[k].y * h, 0.03f)
                    }
                }
            }
        }
    }

    @Test
    fun whatIsNotTouchedStaysAsItIs() {
        val doc = paper()
        PdfMarks.addShape(doc, 0, ShapeKind.RECTANGLE, PagePoint(0.1f, 0.6f), PagePoint(0.3f, 0.7f), 0xD93A2B, 2f)
        val first = doc.write(emptyList(), listOf(ball(60f), ball(90f), wave(Pen.FOUNTAIN, 0x1E3A8A, 1.5f, 130f)))
        PdfMarks.addShape(doc, 0, ShapeKind.LINE, PagePoint(0.1f, 0.8f), PagePoint(0.3f, 0.8f), 0x1B1C1E, 2f)
        doc.reloaded().use { again ->
            val groups = groups(again.marks())
            assertEquals(first.map { it.id }, groups.map { it.id })
            val before = again.annotations().map { it.cosObject to it.cosObject.getDictionaryObject(COSName.AP) }
            // One stroke more, and one of the fountain pen rubbed out in the middle.
            val old = groups[1].strokes[0]
            val pieces = listOf(old.copy(points = old.points.copyOf(3 * 10)), old.copy(points = old.points.copyOfRange(3 * 14, old.points.size)))
            val after = again.write(groups, groups[0].strokes + pieces + ball(300f))
            val now = again.annotations()
            assertEquals(listOf("Square", "Ink", "Ink", "Line", "Ink"), now.map { it.subtype })
            for (i in listOf(0, 1, 3)) {
                assertSame("annotation $i", before[i].first, now[i].cosObject)
                assertSame("look of annotation $i", before[i].second, now[i].cosObject.getDictionaryObject(COSName.AP))
            }
            assertSame("the one that changed is still the same one", before[2].first, now[2].cosObject)
            assertFalse("and drawn anew", before[2].second === now[2].cosObject.getDictionaryObject(COSName.AP))
            assertEquals(listOf(1, 2, 4), after.map { it.index })
            assertEquals(groups.map { it.id }, after.take(2).map { it.id })
            assertEquals(listOf(2, 2, 1), after.map { it.strokes.size })
        }
    }

    @Test
    fun whatIsWrittenInOneGoGrowsOneAnnotation() {
        paper().use { doc ->
            val open = HashSet<String>()
            val a = ball(60f)
            val b = ball(90f)
            val c = ball(120f)
            val one = doc.write(emptyList(), listOf(a), open)
            val two = doc.write(one, listOf(a, b), open)
            assertEquals("the same annotation", one.single().id, two.single().id)
            val other = wave(Pen.FOUNTAIN, 0x1E3A8A, 1.5f, 200f)
            val three = doc.write(two, listOf(a, b, other), open)
            val four = doc.write(three, listOf(a, b, other, c), open)
            assertEquals(listOf(2, 1, 1), four.map { it.strokes.size })
            // Written another day: it stays apart.
            val five = doc.write(four, four.all() + ball(150f), HashSet())
            assertEquals(listOf(2, 1, 1, 1), five.map { it.strokes.size })
            assertEquals(5, doc.marks().sumOf { it.paths.size })
            // Taken back to the start: the page is as it was.
            assertTrue(doc.write(five, emptyList(), open).isEmpty())
            assertTrue(doc.annotations().isEmpty())
        }
    }

    @Test
    fun aCommentStaysWithItsDrawing() {
        paper().use { doc ->
            val groups = doc.write(emptyList(), listOf(ball(60f), ball(90f)) + wave(Pen.BRUSH, 0xD93A2B, 5f, 180f))
            val list = doc.annotations()
            val popup = PDAnnotationPopup().apply { rectangle = PDRectangle(300f, 300f, 100f, 80f); setParent(list[0] as PDAnnotationMarkup) }
            (list[0] as PDAnnotationMarkup).apply { contents = "Well done"; this.popup = popup }
            doc.getPage(0).annotations = listOf(list[0], popup, list[1])
            var now = groups(doc.marks())
            // All of it in another colour: the strokes are new, the drawing is not.
            now = doc.write(now, now[0].strokes.map { it.recolored(0x2563EB) } + now[1].strokes)
            assertEquals(listOf("Well done", ""), doc.marks().map { it.text })
            assertEquals(listOf(0x2563EB, 0xD93A2B), doc.marks().map { it.color })
            assertEquals(3, doc.annotations().size)
            // Half of it in a third colour: two drawings, one comment.
            now = doc.write(now, listOf(now[0].strokes[0], now[0].strokes[1].recolored(0x16A34A)) + now[1].strokes)
            assertEquals(listOf("Well done", "", ""), doc.marks().map { it.text })
            assertEquals(listOf(0x2563EB, 0x16A34A, 0xD93A2B), doc.marks().map { it.color })
            // Rubbed out, and something else drawn far away: the comment goes with what it was about.
            now = doc.write(now, now.drop(1).all() + ball(700f))
            assertEquals(listOf("", "", ""), doc.marks().map { it.text })
            assertEquals("the comment's window is gone too", 3, doc.annotations().size)
        }
    }

    @Test
    fun changesOfOtherAppsCount() {
        fun change(what: (COSDictionary) -> Unit): AnnotationInfo {
            val doc = paper()
            doc.write(emptyList(), listOf(wave(Pen.FOUNTAIN, 0x1E3A8A, 2f, 100f)))
            what(doc.annotations()[0].cosObject)
            return doc.reloaded().use { it.marks().single() }
        }
        val list = COSName.getPDFName("InkList")
        val before = change { }
        val stroke = before.ink!!.strokes.single()

        val red = change { d -> PDAnnotationMarkup(d).color = PdfMarks.color(0xFF0000) }
        assertTrue(red.ink!!.own)
        same(stroke.recolored(0xFF0000), red.ink!!.strokes.single(), "another colour")

        val thick = change { d -> (d.getDictionaryObject("BS") as COSDictionary).setFloat("W", 4f) }.ink!!.strokes.single()
        assertEquals(4f, thick.width, 1e-3f)
        assertEquals(stroke.w(20) * 2, thick.w(20), 0.02f)

        fun PDAnnotationMarkup.lines(f: (Int, Float) -> Float) { inkList = inkList.map { a -> FloatArray(a.size) { f(it, a[it]) } }.toTypedArray() }
        val moved = change { d -> PDAnnotationMarkup(d).lines { i, v -> if (i % 2 == 0) v + 30f else v - 50f } }
        assertTrue(moved.ink!!.own)
        same(stroke.transformed(Similarity.move(30f, 50f)), moved.ink!!.strokes.single(), "moved", 0.06f)

        // Drawn anew: what we kept is out of date.
        for (bent in listOf(
            change { d -> PDAnnotationMarkup(d).lines { i, v -> if (i == 20) v + 5f else v } },
            change { d -> PDAnnotationMarkup(d).lines { _, v -> v * 0.5f } },
            change { d -> PDAnnotationMarkup(d).let { a -> a.inkList = arrayOf(a.inkList[0].copyOf(20)) } },
        )) {
            assertFalse(bent.ink!!.own)
            val s = bent.ink!!.strokes.single()
            assertEquals(Pen.BALLPOINT, s.pen)
            assertTrue("one thickness", s.uniform)
        }
        assertNull("nothing to draw", change { it.removeItem(list) }.ink)
    }

    @Test
    fun inkOfOtherAppsCanBeWrittenOn() {
        val doc = paper(90)
        val w = 841f
        val h = 595f
        PdfMarks.addInk(doc, 0, listOf(listOf(PagePoint(0.1f, 0.1f), PagePoint(0.2f, 0.12f), PagePoint(0.3f, 0.1f)), listOf(PagePoint(0.1f, 0.2f), PagePoint(0.3f, 0.2f))), InkStyle(0x2F56B8, 2f))
        PdfMarks.addInk(doc, 0, listOf(listOf(PagePoint(0.1f, 0.3f), PagePoint(0.3f, 0.3f))), InkStyle(0xFFE45C, 14f, marker = true))
        PdfMarks.addInk(doc, 0, listOf(listOf(PagePoint(0.1f, 0.4f), PagePoint(0.3f, 0.4f))), InkStyle(0x000000, 1f))
        doc.annotations()[2].isLocked = true
        doc.annotations().forEach { it.annotationName = null }
        doc.reloaded().use { again ->
            val marks = again.marks()
            assertEquals(listOf(false, false, true), marks.map { it.locked })
            assertTrue("plain lines", marks.none { it.ink!!.own })
            val groups = groups(marks, w, h)
            assertEquals(listOf(2, 1), groups.map { it.strokes.size })
            val pen = groups[0].strokes[0]
            assertEquals(Pen.BALLPOINT to 0x2F56B8, pen.pen to pen.color)
            assertEquals(0.1f * w, pen.x(0), 0.05f)
            assertEquals(0.12f * h, pen.y(1), 0.05f)
            assertEquals(Pen.HIGHLIGHTER, groups[1].strokes[0].pen)
            // The second line of the pen goes; the marker and the locked line stay as they are.
            val before = again.annotations().map { it.cosObject.getDictionaryObject(COSName.AP) }
            val after = again.write(groups, listOf(pen) + groups[1].strokes, w = w, h = h)
            val now = again.annotations()
            assertEquals(3, now.size)
            assertFalse(before[0] === now[0].cosObject.getDictionaryObject(COSName.AP))
            assertSame(before[1], now[1].cosObject.getDictionaryObject(COSName.AP))
            assertSame(before[2], now[2].cosObject.getDictionaryObject(COSName.AP))
            assertEquals(listOf(0, 1), after.map { it.index })
            assertTrue(again.marks()[0].ink!!.own)
            // Without names they are found by their place, also after one of them has gone.
            val left = again.write(after, after[1].strokes + ball(500f), w = w, h = h)
            assertEquals(listOf(0, 2), left.map { it.index })
            assertEquals(listOf("Ink", "Ink", "Ink"), again.annotations().map { it.subtype })
            assertTrue(again.annotations()[1].isLocked)
            assertNotNull(left[1].id)
        }
    }

    @Test
    fun theEraserOfTheViewerTakesStrokesAway() {
        val doc = paper()
        doc.write(emptyList(), listOf(wave(Pen.FOUNTAIN, 0x1E3A8A, 2f, 100f), wave(Pen.FOUNTAIN, 0x1E3A8A, 2f, 160f), wave(Pen.FOUNTAIN, 0x1E3A8A, 2f, 220f)))
        doc.reloaded().use { again ->
            val mark = again.marks().single()
            assertEquals(1, PdfMarks.erase(again, listOf(EraseCut(0, mark.index, mark.subtype, mark.id, setOf(StrokeKey.of(mark.paths[1]))))))
            val left = again.marks().single()
            assertTrue("still our strokes", left.ink!!.own)
            assertEquals(2, left.paths.size)
            same(mark.ink!!.strokes[0], left.ink!!.strokes[0], "first")
            same(mark.ink!!.strokes[2], left.ink!!.strokes[1], "third")
            assertEquals(1, PdfMarks.erase(again, listOf(EraseCut(0, left.index, left.subtype, left.id, null))))
            assertTrue(again.annotations().isEmpty())
        }
    }

    /** Pixels of [a] unlike anything at that place in [b]: a line a hair beside or softer at the edge is the same line. */
    private fun strange(a: Bitmap, b: Bitmap): Int {
        val w = minOf(a.width, b.width)
        val h = minOf(a.height, b.height)
        val p = IntArray(w * h).also { a.getPixels(it, 0, w, 0, 0, w, h) }
        val q = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
        fun far(c: Int, d: Int) = intArrayOf(16, 8, 0).any { abs((c shr it and 255) - (d shr it and 255)) > 70 }
        return (0 until w * h).count { i ->
            val x = i % w
            val y = i / w
            far(p[i], q[i]) && (-1..1).all { dy -> (-1..1).all { dx -> x + dx !in 0 until w || y + dy !in 0 until h || far(p[i], q[i + dy * w + dx]) } }
        }
    }

    /** The marks of one page over the page: only its own, and the newest ink instead of what the file has. */
    @Test
    fun aPageShowsItsOwnMarks() {
        val doc = PDDocument().apply { repeat(2) { addPage(PDPage(PDRectangle(300f, 300f))) } }
        PdfMarks.addInk(doc, 0, listOf(listOf(PagePoint(0.2f, 0.5f), PagePoint(0.8f, 0.5f))), InkStyle(0x000000, 10f))
        val marks = doc.use { it.marks() }
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        fun black(page: Int, ink: MarkInk? = null): Set<Int> {
            activity.setContent { MarkLayer(page, marks, 300f, emptyMap(), emptyList(), emptyList(), ink = ink) }
            shadowOf(Looper.getMainLooper()).idle()
            val v = activity.findViewById<ViewGroup>(android.R.id.content)
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).apply { eraseColor(-1) }
            v.draw(Canvas(b))
            val x = v.width / 2
            return (0 until v.height).filter { b.getPixel(x, it) and 0xFFFFFF == 0 }.map { it * 10 / v.height }.toSet()
        }
        // The canvas is as large as the screen, and drawn as wide as the page.
        val line = black(0)
        assertTrue("the line is there", line.isNotEmpty())
        assertEquals("the other page is empty", emptySet<Int>(), black(1))
        val moved = MarkInk(listOf(Stroke(Pen.BALLPOINT, 0x000000, 10f, floatArrayOf(60f, 30f, 10f, 240f, 30f, 10f))), 300f, 300f, own = true)
        val now = black(0, moved)
        assertTrue("the line has moved: $line, $now", now.isNotEmpty() && now.none { it in line })
    }

    @Test
    fun otherAppsShowWhatWasDrawn() {
        val items = listOf(
            ball(60f), wave(Pen.FOUNTAIN, 0x2563EB, 2f, 110f), wave(Pen.BRUSH, 0xD93A2B, 6f, 160f), wave(Pen.CALLIGRAPHY, 0x16A34A, 5f, 210f),
            // Away from the others: PDFBox, which draws the file here, hides what is under a marker. Android's own does not.
            wave(Pen.PENCIL, 0x1A1D23, 1.6f, 260f), wave(Pen.HIGHLIGHTER, 0xFFE14D, 14f, 340f), wave(Pen.BALLPOINT, 0x7C3AED, 2f, 300f, Dash.DASHED),
        )
        val blank = Paper(PaperStyle.BLANK)
        for (rotation in listOf(0, 270)) {
            val (w, h) = if (rotation == 0) 595f to 841f else 841f to 595f
            val doc = paper(rotation)
            doc.write(emptyList(), items, w = w, h = h)
            val f = File(dir, "annotations-$rotation.pdf")
            doc.save(f)
            doc.close()
            PDDocument.load(f).use { again ->
                val pdf = PDFRenderer(again).renderImage(0, 1.5f)
                val drawn = InkRender.page(InkPage("p", w, h, blank), items, object : PageSource {}, pdf.width)
                val bare = InkRender.page(InkPage("p", w, h, blank), emptyList(), object : PageSource {}, pdf.width)
                val ink = strange(drawn, bare)
                val wrong = strange(pdf, drawn) + strange(drawn, pdf)
                assertTrue("turned $rotation: $wrong of $ink pixels differ", ink > 3000 && wrong < ink * 0.01f)
            }
        }
    }
}
