package com.office.app.scan

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.office.app.ui.pdf.PdfLook
import com.office.app.ui.pdf.PdfText
import com.office.app.ui.pdf.PdfTools
import com.office.core.scan.ImageFilters
import com.office.core.scan.PageFrame
import com.office.core.scan.TextLayer
import com.office.core.scan.WordBox
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.util.Matrix
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.Normalizer
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Writes scanned pages and recognised text into PDFs. */
object OcrPdf {

    /** The short side of a scanned page, in PDF units (the width of A4). */
    const val SHORT_SIDE = 595f

    /** The font of the hidden text: the app's own typeface, which has the letters of every language the app speaks. */
    fun font(doc: PDDocument): PDFont {
        PdfText.bundledFont?.let { open ->
            runCatching { return open(false).use { PDType0Font.load(doc, it) } }
        }
        return PdfTools.loadFont(doc)
    }

    /**
     * Adds [result] to [page] as invisible text that can be searched, selected and copied; [frame] tells where
     * the recognised image lies on the page. Returns the number of words written.
     */
    fun addText(doc: PDDocument, page: PDPage, font: PDFont, result: OcrResult, frame: PageFrame): Int {
        val encodable = HashMap<Int, Boolean>()
        fun usable(cp: Int): Boolean = encodable.getOrPut(cp) {
            !Character.isISOControl(cp) && runCatching { font.encode(String(Character.toChars(cp))) }.isSuccess
        }
        fun clean(s: String): String {
            // NFKC splits ligatures such as "ﬁ" into letters the font has.
            val n = Normalizer.normalize(s, Normalizer.Form.NFKC)
            val sb = StringBuilder()
            var i = 0
            while (i < n.length) {
                val cp = n.codePointAt(i)
                if (usable(cp)) sb.appendCodePoint(cp)
                i += Character.charCount(cp)
            }
            return sb.toString().trim()
        }
        val lines = result.blocks.flatMap { b ->
            b.lines.map { l ->
                l.words.mapNotNull { w ->
                    clean(w.text).takeIf { it.isNotEmpty() }
                        ?.let { WordBox(it, w.box.left.toFloat(), w.box.top.toFloat(), w.box.right.toFloat(), w.box.bottom.toFloat()) }
                }
            }
        }
        val d = font.fontDescriptor
        val ascent = (d?.ascent?.takeIf { it > 0f } ?: 800f) / 1000f
        val descent = (d?.descent?.takeIf { it < 0f } ?: -200f) / -1000f
        val spaces = usable(' '.code)
        val placements = TextLayer.place(lines, frame, ascent, descent) { runCatching { font.getStringWidth(it) / 1000f }.getOrDefault(0f) }
            .filter { spaces || it.text != " " }
        if (placements.isEmpty()) return 0
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.beginText()
            cs.setRenderingMode(RenderingMode.NEITHER)
            for (p in placements) {
                cs.setFont(font, p.size)
                cs.setHorizontalScaling(p.scale)
                cs.setTextMatrix(Matrix.getRotateInstance(Math.toRadians(p.angle.toDouble()), p.x, p.y))
                cs.showText(p.text)
            }
            cs.endText()
        }
        return placements.count { it.text != " " }
    }

    /**
     * Adds a page showing [image] to [doc], sized like paper with the image's proportions. Black-and-white pages
     * are stored as 1-bit images (small and sharp), others as JPEG. With [ocr], the text goes on as a hidden layer.
     */
    fun addScannedPage(doc: PDDocument, image: Bitmap, blackAndWhite: Boolean, font: PDFont?, ocr: OcrResult?): PDPage {
        val portrait = image.height >= image.width
        val box = if (portrait) PDRectangle(SHORT_SIDE, SHORT_SIDE * image.height / image.width)
        else PDRectangle(SHORT_SIDE * image.width / image.height, SHORT_SIDE)
        val page = PDPage(box)
        doc.addPage(page)
        val xo = if (blackAndWhite) bilevel(doc, image) else JPEGFactory.createFromImage(doc, image, 0.8f)
        PDPageContentStream(doc, page).use { it.drawImage(xo, 0f, 0f, box.width, box.height) }
        if (ocr != null && font != null && !ocr.isEmpty) {
            addText(doc, page, font, ocr, PageFrame(0f, 0f, box.width, box.height, 0, image.width, image.height))
        }
        return page
    }

    /** True when page [index] of [doc] already has real text (a typed PDF, or one that was made searchable). */
    fun hasText(doc: PDDocument, index: Int): Boolean {
        val stripper = PDFTextStripper().apply { startPage = index + 1; endPage = index + 1 }
        val text = runCatching { stripper.getText(doc) }.getOrDefault("")
        return text.count { it.isLetterOrDigit() } >= 20
    }

    /** Renders page [index] for recognition: about 300 dpi, at most 3000 pixels on the long side. */
    private fun renderForOcr(renderer: PdfRenderer, index: Int): Bitmap = renderer.openPage(index).use { page ->
        val s = minOf(300f / 72f, 3000f / maxOf(page.width, page.height).coerceAtLeast(1))
        val bmp = Bitmap.createBitmap((page.width * s).toInt().coerceAtLeast(1), (page.height * s).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.WHITE)
        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        bmp
    }

    /**
     * Writes [file] to [output] with hidden recognised text on every page that has no text yet. [file] must not
     * be password protected. Returns how many pages got text, or -1 when every page already had some.
     */
    suspend fun makeSearchable(
        file: File,
        output: File,
        recognizer: TextRecognizer,
        onProgress: (page: Int, of: Int) -> Unit,
    ): Int = withContext(Dispatchers.IO) {
        PdfTools.load(file).use { doc ->
            if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
            val todo = (0 until doc.numberOfPages).filter { !hasText(doc, it) }
            if (todo.isEmpty()) return@use -1
            var font: PDFont? = null
            var done = 0
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    for ((n, i) in todo.withIndex()) {
                        onProgress(n + 1, todo.size)
                        val bmp = renderForOcr(renderer, i)
                        val result = try { recognizer.recognize(bmp) } finally { bmp.recycle() }
                        if (result.isEmpty) continue
                        val page = doc.getPage(i)
                        val crop = page.cropBox
                        val f = font ?: font(doc).also { font = it }
                        val frame = PageFrame(crop.lowerLeftX, crop.lowerLeftY, crop.width, crop.height, page.rotation, result.width, result.height)
                        if (addText(doc, page, f, result, frame) > 0) done++
                    }
                }
            }
            if (done > 0) doc.save(output)
            done
        }
    }

    /** The text of [file]: the PDF's own text where a page has it, with what a form was filled in with; recognised text elsewhere. */
    suspend fun pdfText(file: File, recognizer: TextRecognizer, onProgress: (page: Int, of: Int) -> Unit): String = withContext(Dispatchers.IO) {
        PdfLook.drawnIn(file) { drawn ->
            PdfTools.load(drawn).use { doc ->
                val n = doc.numberOfPages
                val texts = arrayOfNulls<String>(n)
                val stripper = PDFTextStripper()
                for (i in 0 until n) {
                    ensureActive()
                    stripper.startPage = i + 1
                    stripper.endPage = i + 1
                    val own = runCatching { stripper.getText(doc) }.getOrDefault("").trim()
                    if (own.count { it.isLetterOrDigit() } >= 20) texts[i] = own
                }
                val todo = (0 until n).filter { texts[it] == null }
                if (todo.isNotEmpty()) {
                    ParcelFileDescriptor.open(drawn, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                        PdfRenderer(pfd).use { renderer ->
                            for ((k, i) in todo.withIndex()) {
                                onProgress(k + 1, todo.size)
                                val bmp = renderForOcr(renderer, i)
                                texts[i] = try { recognizer.recognize(bmp).text } finally { bmp.recycle() }
                            }
                        }
                    }
                }
                texts.map { it.orEmpty().trim() }.filter { it.isNotEmpty() }.joinToString("\n\n")
            }
        }
    }

    /** A 1-bit image, white where the picture is light. */
    private fun bilevel(doc: PDDocument, bmp: Bitmap): PDImageXObject {
        val w = bmp.width
        val h = bmp.height
        val stride = (w + 7) / 8
        val bits = ByteArray(stride * h)
        val row = IntArray(w)
        for (y in 0 until h) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            var o = y * stride
            var x = 0
            while (x < w) {
                var b = 0
                for (k in 0 until 8) {
                    val xx = x + k
                    // In DeviceGray a set bit is white.
                    val white = xx >= w || ImageFilters.luminance(row[xx]) >= 128
                    b = (b shl 1) or (if (white) 1 else 0)
                }
                bits[o++] = b.toByte()
                x += 8
            }
        }
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        val packed = try {
            ByteArrayOutputStream().also { bos -> DeflaterOutputStream(bos, deflater).use { it.write(bits) } }.toByteArray()
        } finally {
            deflater.end()
        }
        return PDImageXObject(doc, ByteArrayInputStream(packed), COSName.FLATE_DECODE, w, h, 1, PDDeviceGray.INSTANCE)
    }
}
