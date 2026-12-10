package com.office.app

import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.scan.OcrBlock
import com.office.app.scan.OcrLine
import com.office.app.scan.OcrPdf
import com.office.app.scan.OcrResult
import com.office.app.scan.OcrWord
import com.office.core.scan.PageFrame
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

/** The hidden text of a searchable PDF: readable by text extraction, and lying over the words of the image. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class OcrPdfTest {

    /** Each word with where its baseline starts on the page as a reader sees it (y from the top). */
    private class Words : PDFTextStripper() {
        val found = ArrayList<Triple<String, Float, Float>>()
        override fun writeString(text: String, positions: MutableList<TextPosition>) {
            if (text.isNotBlank()) found += Triple(text.trim(), positions.first().x, positions.first().y)
            super.writeString(text, positions)
        }
    }

    private fun result(width: Int, height: Int) = OcrResult(
        width,
        height,
        listOf(
            OcrBlock(
                listOf(
                    OcrLine(listOf(OcrWord("Invoice", Rect(200, 100, 400, 140)), OcrWord("4711", Rect(430, 100, 530, 140)))),
                    OcrLine(listOf(OcrWord("Şirket", Rect(200, 180, 360, 220)), OcrWord("ğüıİ", Rect(380, 180, 500, 220)))),
                ),
            ),
        ),
    )

    @Test
    fun hiddenTextLiesOverTheWordsOnTurnedPages() {
        for (rotation in listOf(0, 90, 180, 270)) {
            val bytes = PDDocument().use { doc ->
                val page = PDPage(PDRectangle(600f, 800f))
                page.rotation = rotation
                doc.addPage(page)
                val turned = rotation % 180 != 0
                // The recognised image shows the page as a reader sees it, at 2 pixels per point.
                val w = (if (turned) 800 else 600) * 2
                val h = (if (turned) 600 else 800) * 2
                val written = OcrPdf.addText(doc, page, OcrPdf.font(doc), result(w, h), PageFrame(0f, 0f, 600f, 800f, rotation, w, h))
                assertEquals(4, written)
                ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
            }
            PDDocument.load(bytes).use { doc ->
                val words = Words()
                val text = words.getText(doc)
                assertTrue("rotation $rotation: $text", text.contains("Invoice 4711"))
                assertTrue("rotation $rotation: $text", text.contains("Şirket ğüıİ"))
                val (_, x, y) = words.found.first { it.first.startsWith("Invoice") }
                // The word box starts 100 pt from the left; its line ends 70 pt from the top, the baseline a little above.
                assertEquals("x at rotation $rotation", 100f, x, 1.5f)
                assertTrue("y at rotation $rotation was $y", y in 60f..70f)
            }
        }
    }
}
