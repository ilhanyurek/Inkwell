package com.office.app.ink

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.export.InkPdf
import com.office.app.ui.ink.InkPage
import com.office.app.ui.ink.InkPainter
import com.office.app.ui.ink.InkRender
import com.office.app.ui.ink.PageSource
import com.office.app.ui.ink.PdfRef
import com.office.core.ink.Dash
import com.office.core.ink.ImageItem
import com.office.core.ink.InkItem
import com.office.core.ink.Paper
import com.office.core.ink.PaperStyle
import com.office.core.ink.Pen
import com.office.core.ink.Stroke
import com.office.core.ink.StrokeBuilder
import com.office.core.ink.TextItem
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs
import kotlin.math.sin

/** Notes as PDF files: they look like the note, stay sharp, and typed text can be found in them. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class InkPdfTest {

    private val dir = File(System.getProperty("user.dir"), "build/ink-pdf").apply { mkdirs() }

    private fun wave(pen: Pen, color: Int, width: Float, y: Float, dash: Dash = Dash.SOLID): Stroke {
        val b = StrokeBuilder(pen, width, 1.6f, 0.35f, pressure = true)
        for (i in 0..120) b.add(40f + i * 2.6f, y + 14 * sin(i / 9f), 0.35f + 0.3f * sin(i / 15f), 0.5f, i * 8L)
        return b.finish(color, dash)!!
    }

    private fun text(t: String, x: Float, y: Float, width: Float, size: Float, color: Int, angle: Float = 0f) =
        TextItem(t, x, y, width, InkPainter.textHeight(t, width, size, false), size, color, angle)

    private fun everything(dark: Boolean): List<InkItem> {
        val ink = if (dark) 0xF1F3F5 else 0x1A1D23
        return listOf(
            wave(Pen.BALLPOINT, ink, 1.2f, 60f), wave(Pen.FOUNTAIN, 0x2563EB, 2f, 110f), wave(Pen.BRUSH, 0xD93A2B, 6f, 160f),
            wave(Pen.CALLIGRAPHY, 0x16A34A, 5f, 210f), wave(Pen.PENCIL, ink, 1.6f, 260f), wave(Pen.HIGHLIGHTER, 0xFFE14D, 14f, 110f),
            wave(Pen.BALLPOINT, 0x7C3AED, 2f, 300f, Dash.DASHED),
            Stroke(Pen.BALLPOINT, 0xDB2777, 2f, floatArrayOf(60f, 340f, 2f, 160f, 340f, 2f, 160f, 400f, 2f, 60f, 400f, 2f, 60f, 340f, 2f), straight = true, closed = true, fill = Stroke.tint(0xDB2777)),
            text("Merhaba dünya, ışık ve gölge", 200f, 340f, 180f, 16f, ink), text("Eğik yazı", 210f, 420f, 120f, 18f, 0xD93A2B, 0.4f),
            ImageItem("photo.png", 60f, 430f, 90f, 60f, -0.2f),
        )
    }

    private val photo: File by lazy {
        File(dir, "photo.png").also { f ->
            val b = Bitmap.createBitmap(90, 60, Bitmap.Config.ARGB_8888)
            for (x in 0 until 90) for (y in 0 until 60) b.setPixel(x, y, Color.rgb(x * 2, y * 4, 120))
            f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
    private val source = object : PageSource { override fun image(name: String): Bitmap? = android.graphics.BitmapFactory.decodeFile(photo.path) }

    private fun write(name: String, pages: List<InkPage>, contents: Map<String, List<InkItem>>): File = runBlocking {
        File(dir, name).also { out -> InkPdf.write(pages, { contents[it.id].orEmpty() }, pdf = { File(dir, it) }, media = { photo }, title = "Deneme", out = out) }
    }

    /** The mean difference of the pixels, 0 to 255, and the share of pixels that are clearly different. */
    private fun differ(a: Bitmap, b: Bitmap): Pair<Float, Float> {
        assertEquals(a.width.toFloat(), b.width.toFloat(), 2f)
        var sum = 0L
        var far = 0
        val w = minOf(a.width, b.width)
        val h = minOf(a.height, b.height)
        for (y in 0 until h) for (x in 0 until w) {
            val p = a.getPixel(x, y)
            val q = b.getPixel(x, y)
            val d = maxOf(abs((p shr 16 and 255) - (q shr 16 and 255)), abs((p shr 8 and 255) - (q shr 8 and 255)), abs((p and 255) - (q and 255)))
            sum += d
            if (d > 90) far++
        }
        return sum / (w * h).toFloat() to far / (w * h).toFloat()
    }

    @Test
    fun thePdfLooksLikeTheNote() {
        for (paper in listOf(Paper(PaperStyle.GRID), Paper(PaperStyle.DOTS, Paper.CREAM), Paper(PaperStyle.CORNELL, Paper.BLACK))) {
            val page = InkPage("p", 420f, 595f, paper)
            val items = everything(page.dark)
            val f = write("look-${paper.style}.pdf", listOf(page), mapOf("p" to items))
            PDDocument.load(f).use { doc ->
                assertEquals(1, doc.numberOfPages)
                val pdf = PDFRenderer(doc).renderImage(0, 2f)
                val note = InkRender.page(page, items, source, 840)
                File(dir, "look-${paper.style}-pdf.png").outputStream().use { pdf.compress(Bitmap.CompressFormat.PNG, 100, it) }
                File(dir, "look-${paper.style}-note.png").outputStream().use { note.compress(Bitmap.CompressFormat.PNG, 100, it) }
                // PDFBox draws a marker without its blending and swaps the colours of pictures; pdfium, which Android
                // uses, shows both as they are in the note. Hence the room for differences.
                val (mean, far) = differ(pdf, note)
                assertTrue("$paper differs by $mean", mean < 4f)
                assertTrue("$paper: $far of the pixels are different", far < 0.012f)
                val words = PDFTextStripper().getText(doc).replace(Regex("\\s+"), " ")
                assertTrue("text is found: $words", words.contains("Merhaba dünya, ışık ve gölge"))
                assertEquals("Deneme", doc.documentInformation.title)
            }
        }
    }

    @Test
    fun inkGoesOnThePagesOfThePdf() {
        // Three pages, the second turned, contents in pieces as many programs write them, with an outline.
        PDDocument().use { doc ->
            for (i in 0 until 3) {
                val page = PDPage(PDRectangle(300f, 400f)).also { doc.addPage(it) }
                PDPageContentStream(doc, page).use { cs -> cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 14f); cs.newLineAtOffset(40f, 300f); cs.showText("Original $i"); cs.endText() }
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, false).use { cs -> cs.addRect(200f, 350f, 20f, 20f); cs.fill() }
                if (i == 1) page.rotation = 90
            }
            assertTrue(doc.getPage(0).cosObject.getDictionaryObject(COSName.CONTENTS) is COSArray)
            doc.documentCatalog.documentOutline = PDDocumentOutline().apply { addLast(PDOutlineItem().apply { title = "Chapter"; setDestination(doc.getPage(2)) }) }
            doc.save(File(dir, "base.pdf"))
        }
        val a = InkPage("a", 300f, 400f, Paper(PaperStyle.BLANK), PdfRef("base.pdf", 0))
        val again = a.copy(id = "again")
        val turned = InkPage("t", 400f, 300f, Paper(PaperStyle.BLANK), PdfRef("base.pdf", 1))
        val own = InkPage("own", 300f, 400f, Paper(PaperStyle.RULED))
        val last = InkPage("l", 300f, 400f, Paper(PaperStyle.BLANK), PdfRef("base.pdf", 2))
        fun spot(x: Float, y: Float) = Stroke(Pen.BALLPOINT, 0xFF0000, 20f, floatArrayOf(x, y, 20f, x + 0.1f, y, 20f))
        val f = write("on-pdf.pdf", listOf(last, a, own, again, turned), mapOf("a" to listOf(spot(50f, 50f)), "again" to listOf(spot(150f, 200f)), "t" to listOf(spot(350f, 40f)), "own" to listOf(spot(30f, 30f))))
        PDDocument.load(f).use { doc ->
            assertEquals(5, doc.numberOfPages)
            // Letters that stand on their side come out one by one.
            val texts = (1..5).map { i -> PDFTextStripper().apply { startPage = i; endPage = i }.getText(doc).replace(Regex("\\s+"), "") }
            assertEquals(listOf("Original2", "Original0", "", "Original0", "Original1"), texts)
            val shots = (0 until 5).map { PDFRenderer(doc).renderImage(it, 1f) }
            shots.forEachIndexed { i, b -> File(dir, "on-pdf-$i.png").outputStream().use { o -> b.compress(Bitmap.CompressFormat.PNG, 100, o) } }
            fun red(page: Int, x: Int, y: Int) = shots[page].getPixel(x, y).let { Color.red(it) > 200 && Color.green(it) < 80 }
            assertTrue("ink on the first copy", red(1, 50, 50))
            assertTrue("only its own ink", !red(1, 150, 200) && !red(3, 50, 50))
            assertTrue("ink on the second copy", red(3, 150, 200))
            assertEquals("the turned page is shown on its side", 400, shots[4].width)
            assertTrue("ink on the turned page", red(4, 350, 40))
            assertTrue("ink on own paper", red(2, 30, 30))
            assertNotNull("the outline is still there", doc.documentCatalog.documentOutline?.firstChild)
            assertEquals("Chapter", doc.documentCatalog.documentOutline.firstChild.title)
        }
    }
}
