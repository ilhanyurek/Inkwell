package com.office.app

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.ui.pdf.EraseCut
import com.office.app.ui.pdf.InkStyle
import com.office.app.ui.pdf.MarkReader
import com.office.app.ui.pdf.MarkupKind
import com.office.app.ui.pdf.PageBox
import com.office.app.ui.pdf.PagePoint
import com.office.app.ui.pdf.PdfMarks
import com.office.app.ui.pdf.ShapeKind
import com.office.app.ui.pdf.StampKind
import com.office.app.ui.pdf.StampSpec
import com.office.app.ui.pdf.StrokeKey
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationSquareCircle
import com.tom_roush.pdfbox.rendering.PDFRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs

/** The annotations the PDF tools write: other apps read them back where they were put, upright on turned pages. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PdfMarksTest {

    private val out = File(System.getProperty("user.dir"), "build/marks").apply { mkdirs() }

    private fun onePage(width: Float, height: Float, rotation: Int) = PDDocument().apply {
        addPage(PDPage(PDRectangle(width, height)).also { it.rotation = rotation })
    }

    private fun PDDocument.reloaded(): PDDocument {
        val bytes = ByteArrayOutputStream().also { save(it) }.toByteArray()
        close()
        return PDDocument.load(bytes)
    }

    private fun near(expected: Float, actual: Float, what: String, tolerance: Float = 2e-3f) =
        assertEquals(what, expected, actual, tolerance)

    private fun samePoints(expected: List<PagePoint>, actual: List<PagePoint>, what: String) {
        assertEquals("$what: points", expected.size, actual.size)
        expected.zip(actual).forEachIndexed { i, (e, a) ->
            near(e.x, a.x, "$what: x of point $i")
            near(e.y, a.y, "$what: y of point $i")
        }
    }

    @Test
    fun marksReadBackWhereTheyWerePutOnTurnedPages() {
        val stroke1 = listOf(PagePoint(0.1f, 0.1f), PagePoint(0.15f, 0.12f), PagePoint(0.2f, 0.1f))
        val stroke2 = listOf(PagePoint(0.1f, 0.2f), PagePoint(0.2f, 0.25f))
        val stamp = StampSpec(StampKind.APPROVED, "APPROVED", "10 Dec 2026")
        for (rotation in listOf(0, 90, 180, 270)) {
            val at = "page turned $rotation"
            val (dw, dh) = if (rotation % 180 == 0) 600f to 800f else 800f to 600f
            val marks = onePage(600f, 800f, rotation).apply {
                PdfMarks.addInk(this, 0, listOf(stroke1, stroke2), InkStyle(0x2F56B8, 2f))
                PdfMarks.addShape(this, 0, ShapeKind.RECTANGLE, PagePoint(0.3f, 0.1f), PagePoint(0.5f, 0.2f), 0xD93A2B, 2f)
                PdfMarks.addShape(this, 0, ShapeKind.ARROW, PagePoint(0.6f, 0.1f), PagePoint(0.8f, 0.2f), 0x1B1C1E, 2f)
                PdfMarks.addMarkup(
                    this, 0, MarkupKind.HIGHLIGHT,
                    listOf(PageBox(0.1f, 0.4f, 0.6f, 0.43f), PageBox(0.1f, 0.44f, 0.4f, 0.47f)), 0xFFE45C, "marked words",
                )
                PdfMarks.addTextBox(this, 0, PagePoint(0.6f, 0.5f), "Hello\nWorld", 12f, 0x2F56B8, boxed = true)
                PdfMarks.addStamp(this, 0, PagePoint(0.5f, 0.8f), 0.3f, stamp)
                // Near the corner: moved back onto the page.
                PdfMarks.addTextBox(this, 0, PagePoint(0.97f, 0.98f), "Corner", 12f, 0x1B1C1E, boxed = false)
            }.reloaded().use { MarkReader.read(it) }

            assertEquals(at, listOf("Ink", "Square", "Line", "Highlight", "FreeText", "Stamp", "FreeText"), marks.map { it.subtype })
            assertEquals("$at: every mark has its own name", marks.size, marks.mapNotNull { it.id }.toSet().size)

            val ink = marks[0]
            assertEquals("$at: ink strokes", 2, ink.paths.size)
            samePoints(stroke1, ink.paths[0], "$at: first stroke")
            samePoints(stroke2, ink.paths[1], "$at: second stroke")
            assertEquals(0x2F56B8, ink.color)
            near(2f, ink.widthPt, "$at: ink width")

            val square = marks[1]
            near(0.3f - 1f / dw, square.left, "$at: rectangle left")
            near(0.1f - 1f / dh, square.top, "$at: rectangle top")
            near(0.5f + 1f / dw, square.right, "$at: rectangle right")
            near(0.2f + 1f / dh, square.bottom, "$at: rectangle bottom")
            assertEquals(0xD93A2B, square.color)

            val arrow = marks[2]
            samePoints(listOf(PagePoint(0.6f, 0.1f), PagePoint(0.8f, 0.2f)), arrow.line, "$at: arrow")
            assertEquals("OpenArrow", arrow.lineEnd)

            val highlight = marks[3]
            samePoints(
                listOf(PagePoint(0.1f, 0.4f), PagePoint(0.6f, 0.4f), PagePoint(0.1f, 0.43f), PagePoint(0.6f, 0.43f)),
                highlight.quads[0], "$at: first highlighted line",
            )
            assertEquals("$at: highlighted lines", 2, highlight.quads.size)
            assertEquals("marked words", highlight.text)
            near(0.5f, highlight.opacity, "$at: highlight opacity")

            val box = marks[4]
            near(0.6f, box.left, "$at: text box left")
            near(0.5f, box.top, "$at: text box top")
            assertEquals("Hello\nWorld", box.text)
            assertEquals(0x2F56B8, box.color)
            assertEquals(PdfMarks.boxFill(0x2F56B8), box.fill)
            near(12f, box.fontSizePt, "$at: text size")

            val stamped = marks[5]
            assertEquals("Approved", stamped.name)
            near(0.5f, (stamped.left + stamped.right) / 2, "$at: stamp centre x")
            near(0.8f, (stamped.top + stamped.bottom) / 2, "$at: stamp centre y")
            near(0.3f, stamped.right - stamped.left, "$at: stamp width")
            assertEquals(stamp, StampSpec.parse(stamped.name, stamped.text))

            val corner = marks[6]
            assertTrue("$at: corner box stays on the page", corner.right <= 1f + 1e-3f && corner.bottom <= 1f + 1e-3f)
            assertTrue("$at: corner box was moved in", corner.left < 0.97f && corner.top < 0.98f)
        }
    }

    /** The share of pixels in [r] that are clearly not paper. */
    private fun inked(bitmap: Bitmap, r: android.graphics.Rect): Float {
        var n = 0
        for (y in r.top until r.bottom) for (x in r.left until r.right) {
            val c = bitmap.getPixel(x, y)
            if (minOf(Color.red(c), Color.green(c), Color.blue(c)) < 200) n++
        }
        return n / (r.width() * r.height()).toFloat()
    }

    /** Average difference per colour channel (0 to 255) between the same area of two pictures. */
    private fun difference(a: Bitmap, b: Bitmap, r: android.graphics.Rect): Float {
        var sum = 0L
        for (y in r.top until r.bottom) for (x in r.left until r.right) {
            val p = a.getPixel(x, y)
            val q = b.getPixel(x, y)
            sum += abs(Color.red(p) - Color.red(q)) + abs(Color.green(p) - Color.green(q)) + abs(Color.blue(p) - Color.blue(q))
        }
        return sum / (3f * r.width() * r.height())
    }

    @Test
    fun stampsAndTextBoxesStayUprightOnTurnedPages() {
        val stamp = StampSpec(StampKind.CONFIDENTIAL, "CONFIDENTIAL", "10 Dec 2026")
        val pictures = HashMap<Int, Bitmap>()
        var areas: List<android.graphics.Rect> = emptyList()
        for (rotation in listOf(0, 90, 180, 270)) {
            // A square page looks the same at every turn, so the pictures can be compared pixel by pixel.
            onePage(500f, 500f, rotation).apply {
                PdfMarks.addStamp(this, 0, PagePoint(0.5f, 0.25f), 0.6f, stamp)
                PdfMarks.addTextBox(this, 0, PagePoint(0.15f, 0.55f), "Ship by Friday\nThanks!", 24f, 0x2F56B8, boxed = true)
                PdfMarks.addStamp(this, 0, PagePoint(0.8f, 0.85f), 0.12f, StampSpec(StampKind.CHECK, "✓"))
            }.reloaded().use { doc ->
                val bitmap = PDFRenderer(doc).renderImage(0, 1f)
                assertEquals(500, bitmap.width)
                assertEquals(500, bitmap.height)
                File(out, "upright_$rotation.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                if (rotation == 0) {
                    areas = MarkReader.read(doc).map { a ->
                        android.graphics.Rect((a.left * 500).toInt(), (a.top * 500).toInt(), (a.right * 500).toInt() + 1, (a.bottom * 500).toInt() + 1)
                    }
                }
                pictures[rotation] = bitmap
            }
        }
        assertEquals(3, areas.size)
        for ((i, area) in areas.withIndex()) {
            assertTrue("mark $i is drawn", inked(pictures.getValue(0), area) > 0.04f)
            for (rotation in listOf(90, 180, 270)) {
                val d = difference(pictures.getValue(0), pictures.getValue(rotation), area)
                assertTrue("mark $i looks the same on a page turned $rotation (difference $d)", d < 6f)
            }
        }
    }

    @Test
    fun erasingFindsMarksByNameAndStrokesByWhereTheyStart() {
        val s1 = listOf(PagePoint(0.1f, 0.1f), PagePoint(0.2f, 0.2f))
        val s2 = listOf(PagePoint(0.3f, 0.1f), PagePoint(0.4f, 0.2f), PagePoint(0.45f, 0.25f))
        val s3 = listOf(PagePoint(0.5f, 0.1f), PagePoint(0.6f, 0.2f))
        onePage(600f, 800f, 90).use { doc ->
            PdfMarks.addInk(doc, 0, listOf(s1, s2, s3), InkStyle(0x1B1C1E, 2f))
            PdfMarks.addShape(doc, 0, ShapeKind.ELLIPSE, PagePoint(0.2f, 0.5f), PagePoint(0.4f, 0.6f), 0xD93A2B, 2f)
            PdfMarks.addShape(doc, 0, ShapeKind.LINE, PagePoint(0.5f, 0.5f), PagePoint(0.7f, 0.6f), 0xD93A2B, 2f)
            val (ink, ellipse, line) = MarkReader.read(doc)
            assertEquals("Circle", ellipse.subtype)

            val first = listOf(
                EraseCut(0, ink.index, ink.subtype, ink.id, setOf(StrokeKey.of(s2))),
                EraseCut(0, ellipse.index, ellipse.subtype, ellipse.id),
            )
            assertEquals(2, PdfMarks.erase(doc, first))
            var marks = MarkReader.read(doc)
            assertEquals(listOf("Ink", "Line"), marks.map { it.subtype })
            assertEquals(2, marks[0].paths.size)
            assertTrue("first stroke kept", StrokeKey.of(s1).matches(2, marks[0].paths[0][0]))
            assertTrue("last stroke kept", StrokeKey.of(s3).matches(2, marks[0].paths[1][0]))

            // The same cuts again find nothing: what they pointed at is gone.
            assertEquals(0, PdfMarks.erase(doc, first))
            // The line moved up the list, and is still found by its name.
            assertEquals(1, PdfMarks.erase(doc, listOf(EraseCut(0, line.index, line.subtype, line.id))))
            // The drawing goes when its last strokes do.
            assertEquals(1, PdfMarks.erase(doc, listOf(EraseCut(0, 0, "Ink", ink.id, setOf(StrokeKey.of(s1), StrokeKey.of(s3))))))
            assertTrue(MarkReader.read(doc).isEmpty())
        }
    }

    @Test
    fun marksOfOtherAppsAreErasedWithTheirPopups() {
        onePage(600f, 800f, 0).use { doc ->
            val page = doc.getPage(0)
            // Another app's rectangle: no unique name, with a popup note.
            val square = PDAnnotationSquareCircle(PDAnnotationSquareCircle.SUB_TYPE_SQUARE).apply {
                rectangle = PDRectangle(100f, 100f, 200f, 100f)
            }
            val popup = PDAnnotationPopup().apply {
                rectangle = PDRectangle(320f, 100f, 150f, 100f)
                parent = square
            }
            square.popup = popup
            page.annotations = listOf(square, popup)
            val found = MarkReader.read(doc).single()
            assertEquals(null, found.id)

            // A cut for another kind of mark at that place removes nothing.
            assertEquals(0, PdfMarks.erase(doc, listOf(EraseCut(0, found.index, "Circle", null))))
            assertEquals(1, PdfMarks.erase(doc, listOf(EraseCut(0, found.index, found.subtype, null))))
            assertTrue(doc.getPage(0).annotations.isEmpty())
        }
    }

    @Test
    fun pagesMoveWithTheirSizeTurnAndMarks() {
        PDDocument().use { doc ->
            // Two pages take their size and turn from a branch of the page tree, one page sits at the root.
            val root = doc.documentCatalog.cosObject.getCOSDictionary(COSName.PAGES)
            val branch = COSDictionary().apply {
                setItem(COSName.TYPE, COSName.PAGES)
                setItem(COSName.PARENT, root)
                setItem(COSName.MEDIA_BOX, PDRectangle(300f, 400f).cosArray)
                setInt(COSName.ROTATE, 90)
            }
            val branchKids = COSArray()
            repeat(2) {
                branchKids.add(COSDictionary().apply { setItem(COSName.TYPE, COSName.PAGE); setItem(COSName.PARENT, branch) })
            }
            branch.setItem(COSName.KIDS, branchKids)
            branch.setInt(COSName.COUNT, 2)
            val square = PDPage(PDRectangle(500f, 500f)).also { it.cosObject.setItem(COSName.PARENT, root) }
            root.setItem(COSName.KIDS, COSArray().apply { add(branch); add(square.cosObject) })
            root.setInt(COSName.COUNT, 3)
            assertEquals(3, doc.numberOfPages)
            PdfMarks.addShape(doc, 1, ShapeKind.RECTANGLE, PagePoint(0.1f, 0.1f), PagePoint(0.3f, 0.3f), 0xD93A2B, 2f)
            PdfMarks.addStamp(doc, 2, PagePoint(0.5f, 0.5f), 0.4f, StampSpec(StampKind.PAID, "PAID"))

            PdfMarks.reorder(doc, listOf(2, 0, 1))
            doc.reloaded().use { moved ->
                assertEquals(3, moved.numberOfPages)
                assertEquals(listOf(500f, 300f, 300f), moved.pages.map { it.mediaBox.width })
                assertEquals(listOf(0, 90, 90), moved.pages.map { it.rotation })
                assertEquals(listOf(0 to "Stamp", 2 to "Square"), MarkReader.read(moved).map { it.page to it.subtype })

                PdfMarks.rotate(moved, listOf(0, 2), 90)
                assertEquals(listOf(90, 90, 180), moved.pages.map { it.rotation })
                PdfMarks.delete(moved, listOf(1))
                assertEquals(listOf(500f, 300f), moved.pages.map { it.mediaBox.width })
                assertEquals(listOf(0 to "Stamp", 1 to "Square"), MarkReader.read(moved).map { it.page to it.subtype })
            }
        }
    }

    @Test
    fun aMarkNeedsSomethingToMark() {
        onePage(600f, 800f, 0).use { doc ->
            assertTrue(runCatching { PdfMarks.addInk(doc, 0, listOf(emptyList()), InkStyle(0, 1f)) }.isFailure)
            assertTrue(runCatching { PdfMarks.addMarkup(doc, 0, MarkupKind.UNDERLINE, emptyList(), 0, "") }.isFailure)
            assertTrue(runCatching { PdfMarks.delete(doc, listOf(0)) }.isFailure)
            assertNotNull(doc.getPage(0))
        }
    }
}
