package com.office.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.flavor.Flavor
import com.office.app.scan.OcrPdf
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Tesseract text recognition (open-source build) on printed text, and searchable PDFs made from picture-only PDFs. */
@RunWith(AndroidJUnit4::class)
class OcrTest {

    private val dir = File(targetContext.cacheDir, "ocr-test").apply { deleteRecursively(); mkdirs() }

    /** Black lines of text on white paper. */
    private fun textImage(w: Int, h: Int, lines: List<String>, size: Float): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = size; typeface = Typeface.SERIF }
        lines.forEachIndexed { i, line -> c.drawText(line, size * 1.5f, size * 2.5f + i * size * 1.8f, ink) }
        return bmp
    }

    @Test
    fun readsPrintedText() = runBlocking {
        val bmp = textImage(1400, 500, listOf("The quick brown fox", "jumps over the lazy dog"), 64f)
        val recognizer = Flavor.textRecognizer(targetContext)
        val result = try { recognizer.recognize(bmp) } finally { recognizer.close() }
        val text = result.text
        assertTrue(text, text.contains("quick brown fox"))
        assertTrue(text, text.contains("lazy dog"))
        val words = result.blocks.flatMap { it.lines }.flatMap { it.words }
        assertTrue(words.all { it.box.left >= 0 && it.box.top >= 0 && it.box.right <= bmp.width && it.box.bottom <= bmp.height })
    }

    @Test
    fun pictureOnlyPdfBecomesSearchableAlsoOnATurnedPage() = runBlocking {
        val source = File(dir, "pictures.pdf")
        PDDocument().use { doc ->
            val upright = PDPage(PDRectangle.A4)
            doc.addPage(upright)
            val first = LosslessFactory.createFromImage(doc, textImage(1190, 1684, listOf("Invoice number 4711", "Total amount due"), 56f))
            PDPageContentStream(doc, upright).use { it.drawImage(first, 0f, 0f, 595f, 842f) }
            // Stored portrait with /Rotate 90, as many scanners do: it shows as a landscape page.
            val turned = PDPage(PDRectangle.A4)
            turned.rotation = 90
            doc.addPage(turned)
            val second = LosslessFactory.createFromImage(doc, textImage(1684, 1190, listOf("Delivery note 2026", "Fragile goods"), 56f))
            // Drawn turned the other way, so that it reads upright on the shown page.
            PDPageContentStream(doc, turned).use { it.drawImage(second, Matrix(0f, 842f, -595f, 0f, 595f, 0f)) }
            doc.save(source)
        }

        val searchable = File(dir, "searchable.pdf")
        val recognizer = Flavor.textRecognizer(targetContext)
        val pages = try { OcrPdf.makeSearchable(source, searchable, recognizer) { _, _ -> } } finally { recognizer.close() }
        assertEquals(2, pages)
        PDDocument.load(searchable).use { doc ->
            val stripper = PDFTextStripper()
            stripper.startPage = 1
            stripper.endPage = 1
            val one = stripper.getText(doc)
            assertTrue(one, one.contains("Invoice"))
            stripper.startPage = 2
            stripper.endPage = 2
            val two = stripper.getText(doc)
            assertTrue(two, two.contains("Delivery"))
        }

        // Every page has text now: nothing is left to recognise.
        val again = Flavor.textRecognizer(targetContext)
        val second = try { OcrPdf.makeSearchable(searchable, File(dir, "again.pdf"), again) { _, _ -> } } finally { again.close() }
        assertEquals(-1, second)
    }
}
