package com.office.app.tools

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.office.app.export.PdfExporter
import com.office.app.ui.pdf.PagePlace
import com.office.app.ui.pdf.PagePoint
import com.office.app.ui.pdf.PageText
import com.office.app.ui.pdf.PdfArrange
import com.office.app.ui.pdf.PdfLook
import com.office.app.ui.pdf.PdfMarks
import com.office.app.ui.pdf.PdfTextStyle
import com.office.app.ui.pdf.PdfTextWriter
import com.office.app.ui.pdf.PdfTools
import com.office.app.ui.common.Pictures
import com.office.app.ui.slides.SlideRenderer
import com.office.core.odf.OfficeReaders
import com.office.core.csv.Csv
import com.office.core.docx.DocxWriter
import com.office.core.pptx.PptxWriter
import com.office.core.text.MarkdownCodec
import com.office.core.text.Paragraph
import com.office.core.text.ParagraphStyle
import com.office.core.text.PlainTextCodec
import com.office.core.text.TextDocument
import com.office.core.text.TextRun
import com.office.core.util.TextDiff
import com.office.core.rtf.Rtf
import com.office.core.zip.ZipPackage
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** File-to-file operations behind the Tools tab. Inputs are local copies; all functions run on IO. */
object PdfOps {

    enum class PageSize { A4, LETTER, FIT }
    enum class Position { TOP_LEFT, TOP_CENTER, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_CENTER, BOTTOM_RIGHT }
    enum class NumberFormat { PLAIN, OF_TOTAL, PAGE_WORD }
    enum class ImageFormat { JPG, PNG }

    /** One page of an "organize" result: a source page with a rotation, or a blank page. */
    data class PageSpec(val source: Int, val rotation: Int = 0) {
        val isBlank get() = source < 0
    }

    data class Metadata(
        val title: String = "",
        val author: String = "",
        val subject: String = "",
        val keywords: String = "",
        val creator: String = "",
        val producer: String = "",
    )

    private fun load(file: File, password: String?): PDDocument {
        val doc = PdfTools.load(file, password.orEmpty())
        if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
        return doc
    }

    suspend fun pageCount(file: File, password: String? = null): Int = withContext(Dispatchers.IO) {
        load(file, password).use { it.numberOfPages }
    }

    // --- Organize -----------------------------------------------------------------------------

    /** Puts [inputs], which must be readable without a password, one after the other. */
    suspend fun merge(inputs: List<File>, output: File) = withContext(Dispatchers.IO) {
        val merger = PDFMergerUtility()
        inputs.forEach { merger.addSource(it) }
        merger.destinationFileName = output.absolutePath
        merger.mergeDocuments(MemoryUsageSetting.setupMixed(PdfTools.IN_MEMORY).setTempDir(output.absoluteFile.parentFile))
    }

    /**
     * Writes [file] with its pages as in [pages] (in that order, duplicates allowed, -1 = blank page). Forms, bookmarks
     * and links stay with their pages. [part] makes it a document of its own, without the files attached to the whole.
     */
    suspend fun organize(file: File, pages: List<PageSpec>, output: File, password: String? = null, part: Boolean = false) = withContext(Dispatchers.IO) {
        load(file, password).use { doc ->
            if (part) PdfArrange.keep(doc, pages.map { it.source }) else PdfArrange.arrange(doc, pages.map { PagePlace(it.source, it.rotation) })
            doc.save(output)
        }
    }

    suspend fun extractPages(file: File, pages: List<Int>, output: File, password: String? = null) =
        organize(file, pages.map { PageSpec(it) }, output, password, part = true)

    suspend fun deletePages(file: File, pages: Set<Int>, output: File, password: String? = null) = withContext(Dispatchers.IO) {
        load(file, password).use { doc ->
            require((0 until doc.numberOfPages).any { it !in pages }) { "At least one page must remain" }
            PdfArrange.remove(doc, pages)
            doc.save(output)
        }
    }

    suspend fun rotatePages(file: File, pages: Set<Int>?, degrees: Int, output: File, password: String? = null) = withContext(Dispatchers.IO) {
        load(file, password).use { doc ->
            PdfMarks.rotate(doc, pages ?: (0 until doc.numberOfPages).toList(), degrees)
            doc.save(output)
        }
    }

    /**
     * Splits into files of [every] pages each. The document is halved again and again, so that a long one is not read
     * from start to end for every part.
     */
    suspend fun split(file: File, every: Int, dir: File, password: String? = null): List<File> = withContext(Dispatchers.IO) {
        val base = file.nameWithoutExtension
        val parts = ArrayList<File>()
        val pages = pageCount(file, password)
        val digits = ((pages + every - 1) / every).toString().length
        suspend fun cut(from: File, count: Int, password: String?) {
            ensureActive()
            if (count <= every) {
                parts += File(dir, "$base-${number(parts.size + 1, digits)}.pdf").also { extractPages(from, (0 until count).toList(), it, password) }
                return
            }
            val half = ((count + every - 1) / every / 2) * every
            for (range in listOf(0 until half, half until count)) {
                val piece = File.createTempFile("split", ".pdf", dir)
                try {
                    extractPages(from, range.toList(), piece, password)
                    cut(piece, range.count(), null)
                } finally {
                    piece.delete()
                }
            }
        }
        cut(file, pages, password)
        parts
    }

    /** With zeros in front, so that a folder sorted by name has the pages in their order. */
    private fun number(n: Int, digits: Int) = "$n".padStart(digits, '0')

    // --- Optimize -----------------------------------------------------------------------------

    /**
     * Re-encodes page images as JPEG, downscaled to [maxSide] pixels at [quality]. Images with transparency and those
     * made for printing are left alone. Returns false when the result would not be smaller; [output] is a plain copy then.
     */
    suspend fun compress(file: File, maxSide: Int, quality: Float, output: File, password: String? = null): Boolean = withContext(Dispatchers.IO) {
        load(file, password).use { doc ->
            val done = HashMap<Any, PDImageXObject?>()
            for (page in doc.pages) {
                ensureActive()
                compressResources(doc, page.resources, maxSide, quality, done, 0)
            }
            doc.save(output)
        }
        if (output.length() >= file.length()) {
            file.copyTo(output, overwrite = true)
            false
        } else true
    }

    /** [done] holds what became of each image, null when it stays as it is: a logo is on every page. */
    private fun compressResources(doc: PDDocument, res: PDResources?, maxSide: Int, quality: Float, done: HashMap<Any, PDImageXObject?>, depth: Int) {
        if (res == null || depth > 4) return
        for (name in res.xObjectNames.toList()) {
            val x = runCatching { res.getXObject(name) }.getOrNull() ?: continue
            when (x) {
                is PDFormXObject -> compressResources(doc, x.resources, maxSide, quality, done, depth + 1)
                is PDImageXObject -> {
                    val key = x.cosObject
                    if (key !in done) done[key] = if (x.bitsPerComponent == 1 || !plain(x)) null else runCatching { smaller(doc, x, maxSide, quality) }.getOrNull()
                    done[key]?.let { res.put(name, it) }
                }
            }
        }
    }

    /** [x] as a JPEG, or null when that is not smaller. */
    private fun smaller(doc: PDDocument, x: PDImageXObject, maxSide: Int, quality: Float): PDImageXObject? {
        val bmp = x.image ?: return null
        if (transparent(x)) return null
        val scale = minOf(1f, maxSide.toFloat() / maxOf(bmp.width, bmp.height))
        val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
        val jpeg = PdfTools.photo(doc, scaled, quality)
        if (scaled !== bmp) scaled.recycle()
        return jpeg.takeIf { it.cosObject.length < x.cosObject.length }
    }

    /** True when something behind [x] shows through. Many programs, this one too, have written masks that hide nothing. */
    private fun transparent(x: PDImageXObject): Boolean = x.cosObject.containsKey(COSName.SMASK) && x.image.let { it == null || usesAlpha(it) }

    /** True for pictures in the colours of a screen without other effects, which look the same when they are written anew. */
    private fun plain(x: PDImageXObject): Boolean {
        val d = x.cosObject
        if (x.isStencil || d.containsKey(COSName.MASK) || d.containsKey(COSName.DECODE)) return false
        val space = d.getDictionaryObject(COSName.COLORSPACE, COSName.CS)
        fun screen(c: COSBase?): Boolean = when (c) {
            is COSName -> c == COSName.DEVICERGB || c == COSName.DEVICEGRAY || c == COSName.RGB || c == COSName.G
            is COSArray -> when (c.getObject(0)) {
                COSName.ICCBASED -> (c.getObject(1) as? COSDictionary)?.getInt(COSName.N, 0) in setOf(1, 3)
                COSName.INDEXED, COSName.I -> screen(c.getObject(1))
                COSName.CALRGB, COSName.CALGRAY -> true
                else -> c.size() == 1 && screen(c.getObject(0) as? COSName)
            }
            else -> false
        }
        return screen(space)
    }

    /** Loads leniently and writes the document again, which rebuilds a broken cross-reference table. */
    suspend fun repair(file: File, output: File, password: String? = null) = withContext(Dispatchers.IO) {
        load(file, password).use { it.save(output) }
    }

    // --- Convert to PDF -------------------------------------------------------------------------

    /**
     * Places each image on its own page. With [PageSize.FIT] the page takes the image's proportions; otherwise
     * the image is fitted inside the page (turned to landscape for wide images) with [marginPt] around it.
     * [documentFilter] turns photos of paper into clean greyscale scans.
     */
    suspend fun imagesToPdf(
        context: Context,
        images: List<Uri>,
        size: PageSize,
        marginPt: Float,
        documentFilter: Boolean,
        output: File,
    ) = withContext(Dispatchers.IO) {
        PDDocument().use { doc ->
            for ((n, uri) in images.withIndex()) {
                ensureActive()
                val bmp = decodeImage(context, uri, 2400) ?: throw UnreadablePicture(n)
                val img = if (documentFilter) scanFilter(bmp).also { bmp.recycle() } else bmp
                val landscape = img.width > img.height
                val box = when (size) {
                    PageSize.A4 -> if (landscape) PDRectangle(PDRectangle.A4.height, PDRectangle.A4.width) else PDRectangle.A4
                    PageSize.LETTER -> if (landscape) PDRectangle(PDRectangle.LETTER.height, PDRectangle.LETTER.width) else PDRectangle.LETTER
                    PageSize.FIT -> {
                        val s = 842f / maxOf(img.width, img.height)
                        PDRectangle(img.width * s + marginPt * 2, img.height * s + marginPt * 2)
                    }
                }
                val page = PDPage(box)
                doc.addPage(page)
                val xo = if (usesAlpha(img)) LosslessFactory.createFromImage(doc, img) else PdfTools.photo(doc, img, 0.85f)
                val availW = box.width - marginPt * 2
                val availH = box.height - marginPt * 2
                val s = minOf(availW / img.width, availH / img.height)
                val w = img.width * s
                val h = img.height * s
                PDPageContentStream(doc, page).use { cs ->
                    cs.drawImage(xo, (box.width - w) / 2, (box.height - h) / 2, w, h)
                }
                img.recycle()
            }
            doc.save(output)
        }
    }

    /** The picture at place [index] of those that were chosen is damaged or of a kind Android does not know. */
    class UnreadablePicture(val index: Int) : Exception("Unreadable picture")

    /** True when some pixel is actually transparent (PNG screenshots usually are fully opaque). */
    private fun usesAlpha(b: Bitmap): Boolean {
        if (!b.hasAlpha()) return false
        val row = IntArray(b.width)
        for (y in 0 until b.height) {
            b.getPixels(row, 0, b.width, 0, y, b.width, 1)
            if (row.any { (it ushr 24) != 0xFF }) return true
        }
        return false
    }

    /** Decodes an image no larger than [maxSide], turned upright according to its EXIF orientation. */
    fun decodeImage(context: Context, uri: Uri, maxSide: Int): Bitmap? {
        // Read once: the picture may be in an online drive.
        val files = (context.applicationContext as com.office.app.OfficeApp).container.files
        return Pictures.photo(files.openInput(uri).use { it.readBytes() }, maxSide)
    }

    /** Greyscale with raised contrast and brightness, so paper turns white and ink dark. */
    fun scanFilter(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val gray = ColorMatrix().apply { setSaturation(0f) }
        val c = 1.6f
        val t = -0.3f * 255
        gray.postConcat(ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, t, 0f, c, 0f, 0f, t, 0f, 0f, c, 0f, t, 0f, 0f, 0f, 1f, 0f)))
        Canvas(out).drawBitmap(src, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(gray) })
        return out
    }

    suspend fun wordToPdf(input: File, output: File) = withContext(Dispatchers.IO) {
        val bytes = input.readBytes()
        val pkg = if (OfficeReaders.isLegacy(bytes) || Rtf.isRtf(bytes)) null else ZipPackage.read(bytes.inputStream())
        val doc = if (pkg == null) OfficeReaders.document(bytes) else OfficeReaders.document(pkg)
        output.outputStream().use { PdfExporter.document(doc, it, pkg) }
    }

    suspend fun textToPdf(input: File, markdown: Boolean, output: File) = withContext(Dispatchers.IO) {
        val bytes = input.readBytes()
        val doc = if (markdown) MarkdownCodec.read(bytes) else PlainTextCodec.read(bytes)
        output.outputStream().use { PdfExporter.document(doc, it, lines = true) }
    }

    /** Every sheet of a workbook (or a CSV) one after another. */
    suspend fun sheetToPdf(input: File, csv: Boolean, output: File) = withContext(Dispatchers.IO) {
        val wb = if (csv) Csv.toWorkbook(Csv.parse(input.readBytes())) else input.inputStream().use { OfficeReaders.workbook(it) }
        val shown = wb.sheets.filter { it.state == null && it.source?.isGrid != false }.ifEmpty { wb.sheets }
        output.outputStream().use { PdfExporter.sheets(wb, shown, it) }
    }

    suspend fun slidesToPdf(input: File, output: File) = withContext(Dispatchers.IO) {
        val pres = input.inputStream().use { OfficeReaders.presentation(it) }
        output.outputStream().use { SlideRenderer.exportPdf(pres, it) }
    }

    // --- Convert from PDF -----------------------------------------------------------------------

    /** Renders pages with the platform renderer, with all that lies on them; [onPage] receives each page bitmap and must not keep it. */
    suspend fun renderPages(file: File, pages: List<Int>?, longSidePx: Int, onPage: (Int, Bitmap) -> Unit) =
        render(file, pages, { w, h -> longSidePx.toFloat() / maxOf(w, h) }, onPage)

    /** [scale] says how many pixels a point gets on a page of a size in points. */
    private suspend fun render(file: File, pages: List<Int>?, scale: (Int, Int) -> Float, onPage: (Int, Bitmap) -> Unit) = withContext(Dispatchers.IO) {
        PdfLook.drawnIn(file, pages) { drawn ->
            ParcelFileDescriptor.open(drawn, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { r ->
                    for (i in pages ?: (0 until r.pageCount).toList()) {
                        ensureActive()
                        r.openPage(i).use { page ->
                            val s = scale(page.width, page.height)
                            val bmp = Bitmap.createBitmap((page.width * s).toInt().coerceAtLeast(1), (page.height * s).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                            bmp.eraseColor(android.graphics.Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            onPage(i, bmp)
                            bmp.recycle()
                        }
                    }
                }
            }
        }
    }

    /** Writes each page as an image via [sink] (file name, bytes). [dpi] is relative to 72 dpi page units. */
    suspend fun pdfToImages(file: File, dpi: Int, format: ImageFormat, sink: (String, ByteArray) -> Unit) {
        val base = file.nameWithoutExtension
        val digits = pageCount(file).toString().length
        render(file, null, { w, h -> (dpi / 72f).coerceIn(200f / maxOf(w, h), 6000f / maxOf(w, h)) }) { i, bmp ->
            val bytes = ByteArrayOutputStream().also {
                if (format == ImageFormat.PNG) bmp.compress(Bitmap.CompressFormat.PNG, 100, it) else bmp.compress(Bitmap.CompressFormat.JPEG, 90, it)
            }.toByteArray()
            sink("$base-${number(i + 1, digits)}.${if (format == ImageFormat.PNG) "png" else "jpg"}", bytes)
        }
    }

    suspend fun pdfToText(file: File, password: String? = null): String = withContext(Dispatchers.IO) {
        load(file, password).use { doc ->
            // What a form was filled in with is part of its text.
            runCatching { PdfLook.everything(doc) }
            val text = PageText()
            (0 until doc.numberOfPages).joinToString("\n\n") { i ->
                ensureActive()
                text.read(doc, i).trim()
            }
        }
    }

    /** A text-only Word document: one paragraph per block of text, a heading per page. */
    suspend fun pdfToWord(file: File, output: File, pageLabel: (Int) -> String, password: String? = null) = withContext(Dispatchers.IO) {
        val paragraphs = ArrayList<Paragraph>()
        load(file, password).use { doc ->
            runCatching { PdfLook.everything(doc) }
            val reader = PageText().apply { paragraphStart = "\n\u0000"; paragraphEnd = "" }
            for (n in 1..doc.numberOfPages) {
                ensureActive()
                val text = reader.read(doc, n - 1)
                if (doc.numberOfPages > 1) paragraphs += Paragraph(listOf(TextRun(pageLabel(n))), ParagraphStyle.HEADING2)
                text.split('\u0000').map { block -> block.lines().joinToString(" ") { it.trim() }.replace(Regex(" +"), " ").trim() }
                    .filter { it.isNotEmpty() }
                    .forEach { paragraphs += Paragraph(listOf(TextRun(it))) }
            }
        }
        if (paragraphs.isEmpty()) paragraphs += Paragraph(listOf(TextRun("")))
        output.outputStream().use { DocxWriter.write(TextDocument(paragraphs), it) }
    }

    /** Recognised text as a Word document: a paragraph per block of text, with the block's lines joined. */
    suspend fun textToWord(text: String, output: File) = withContext(Dispatchers.IO) {
        val paragraphs = text.split(Regex("\\n\\s*\\n"))
            .map { block -> block.lines().joinToString(" ") { it.trim() }.replace(Regex(" +"), " ").trim() }
            .filter { it.isNotEmpty() }
            .map { Paragraph(listOf(TextRun(it))) }
            .ifEmpty { listOf(Paragraph(listOf(TextRun("")))) }
        output.outputStream().use { DocxWriter.write(TextDocument(paragraphs), it) }
    }

    /** One slide per page, each showing the page as a picture. */
    suspend fun pdfToPowerPoint(file: File, output: File) {
        val pictures = ArrayList<PptxWriter.Picture>()
        var aspect = 16f / 9f
        val made = File(output.absoluteFile.parentFile, "slides_${System.nanoTime()}")
        try {
            made.mkdirs()
            renderPages(file, null, 1920) { i, bmp ->
                if (i == 0) aspect = bmp.width.toFloat() / bmp.height
                val picture = File(made, "$i.jpg")
                picture.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                pictures += PptxWriter.Picture(bmp.width, bmp.height, jpeg = true) { picture.readBytes() }
            }
            val width = 12192000L
            withContext(Dispatchers.IO) {
                output.outputStream().use { PptxWriter.writePictures(pictures, it, width, (width / aspect).toLong()) }
            }
        } finally {
            made.deleteRecursively()
        }
    }

    // --- Edit & secure --------------------------------------------------------------------------

    /** Writes one line of text; see [PdfTextWriter.line]. */
    private fun interface LineWriter {
        fun line(text: String, style: PdfTextStyle, x: Float, y: Float, angle: Int)
    }

    private suspend fun stamp(file: File, output: File, password: String?, draw: LineWriter.(PDPage, Int, Int, PDPageContentStream) -> Unit) =
        withContext(Dispatchers.IO) {
            load(file, password).use { doc ->
                val count = doc.numberOfPages
                val fonts = PdfTextWriter.Fonts(doc)
                doc.pages.forEachIndexed { i, page ->
                    ensureActive()
                    PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                        LineWriter { text, style, x, y, angle -> PdfTextWriter.line(doc, cs, fonts, text, style, x, y, angle) }.draw(page, i, count, cs)
                    }
                }
                doc.save(output)
            }
        }

    /** The width and height of [page] as it is shown. */
    private fun shown(page: PDPage): Pair<Float, Float> = page.cropBox.let { b -> if (page.rotation % 180 == 0) b.width to b.height else b.height to b.width }

    /** Draws [text] across the middle of every page, turned by [angle] degrees against the clock on the page as it is shown. */
    suspend fun watermark(file: File, text: String, sizePt: Float, opacity: Float, angle: Float, color: Int, output: File, password: String? = null) {
        val style = PdfTextStyle(sizePt, bold = false, italic = false, rgb = color and 0xFFFFFF, align = 1, family = 0)
        stamp(file, output, password) { page, _, _, cs ->
            val box = page.cropBox
            val turn = angle.roundToInt() + page.rotation
            // The middle of the letters is a third of their size above the line they stand on.
            val below = sizePt / 3
            val slope = Math.toRadians(turn.toDouble())
            cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = opacity; strokingAlphaConstant = opacity })
            line(
                text, style,
                box.lowerLeftX + box.width / 2 + sin(slope).toFloat() * below,
                box.lowerLeftY + box.height / 2 - cos(slope).toFloat() * below,
                turn,
            )
        }
    }

    suspend fun pageNumbers(
        file: File,
        position: Position,
        format: NumberFormat,
        start: Int,
        sizePt: Float,
        pageWord: String,
        output: File,
        password: String? = null,
    ) {
        val align = if (position.name.endsWith("LEFT")) 0 else if (position.name.endsWith("CENTER")) 1 else 2
        val style = PdfTextStyle(sizePt, bold = false, italic = false, rgb = 0x333333, align = align, family = 0)
        stamp(file, output, password) { page, i, count, _ ->
            val n = start + i
            val label = when (format) {
                NumberFormat.PLAIN -> "$n"
                NumberFormat.OF_TOTAL -> "$n / ${count + start - 1}"
                NumberFormat.PAGE_WORD -> "$pageWord $n"
            }
            val (width, height) = shown(page)
            val margin = 28f
            val along = when (align) { 0 -> margin; 1 -> width / 2; else -> width - margin }
            val down = if (position.name.startsWith("TOP")) margin + sizePt else height - margin
            val (x, y) = PdfTools.toUserSpace(page, PagePoint(along / width, down / height))
            line(label, style, x, y, page.rotation)
        }
    }

    /**
     * AES-256 encryption. Whoever opens a file with the password of its owner may do everything, so what is not allowed
     * would mean nothing if that were the same one; the file gets another for its owner then, which nobody knows.
     */
    suspend fun protect(
        file: File,
        userPassword: String,
        allowPrint: Boolean,
        allowCopy: Boolean,
        allowEdit: Boolean,
        output: File,
        password: String? = null,
    ) = withContext(Dispatchers.IO) {
        load(file, password).use { doc ->
            val perms = AccessPermission().apply {
                setCanPrint(allowPrint)
                setCanPrintFaithful(allowPrint)
                setCanExtractContent(allowCopy)
                setCanExtractForAccessibility(true)
                setCanModify(allowEdit)
                setCanModifyAnnotations(allowEdit)
                setCanFillInForm(allowEdit)
                setCanAssembleDocument(allowEdit)
            }
            val owner = if (allowPrint && allowCopy && allowEdit) userPassword else ByteArray(24).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(Locale.ROOT, it) }
            val policy = StandardProtectionPolicy(owner, userPassword, perms).apply { encryptionKeyLength = 256 }
            doc.protect(policy)
            doc.save(output)
        }
    }

    suspend fun unlock(file: File, password: String, output: File) = PdfTools.decrypt(file, password, output)

    /** Trims [marginsPt] (left, top, right, bottom) off the visible area of the chosen pages (all when null), as they are shown. */
    suspend fun crop(file: File, pages: Set<Int>?, marginsPt: FloatArray, output: File, password: String? = null) = withContext(Dispatchers.IO) {
        load(file, password).use { doc ->
            val (left, top, right, bottom) = marginsPt.toList()
            doc.pages.forEachIndexed { i, page ->
                if (pages != null && i !in pages) return@forEachIndexed
                val (width, height) = shown(page)
                if (width - left - right < 10f || height - top - bottom < 10f) throw NothingLeft()
                val (x0, y0) = PdfTools.toUserSpace(page, PagePoint(left / width, top / height))
                val (x1, y1) = PdfTools.toUserSpace(page, PagePoint(1 - right / width, 1 - bottom / height))
                page.cropBox = PDRectangle(min(x0, x1), min(y0, y1), abs(x1 - x0), abs(y1 - y0))
            }
            doc.save(output)
        }
    }

    /** The margins to trim are as large as a page. */
    class NothingLeft : Exception("Nothing would be left of the page")

    /** Burns form fields and annotations (highlights, notes, stamps) into the page so they can no longer change. */
    suspend fun flatten(file: File, output: File, password: String? = null) = withContext(Dispatchers.IO) {
        load(file, password).use { doc ->
            PdfLook.flatten(doc)
            doc.save(output)
        }
    }

    suspend fun readMetadata(file: File, password: String? = null): Metadata = withContext(Dispatchers.IO) {
        load(file, password).use { doc ->
            val info = doc.documentInformation
            Metadata(
                info.title.orEmpty(), info.author.orEmpty(), info.subject.orEmpty(),
                info.keywords.orEmpty(), info.creator.orEmpty(), info.producer.orEmpty(),
            )
        }
    }

    /** Replaces the document properties; blank fields are removed, and the XMP copy is dropped. */
    suspend fun writeMetadata(file: File, meta: Metadata, output: File, password: String? = null) = withContext(Dispatchers.IO) {
        load(file, password).use { doc ->
            val info = com.tom_roush.pdfbox.pdmodel.PDDocumentInformation()
            meta.title.takeIf { it.isNotBlank() }?.let { info.title = it }
            meta.author.takeIf { it.isNotBlank() }?.let { info.author = it }
            meta.subject.takeIf { it.isNotBlank() }?.let { info.subject = it }
            meta.keywords.takeIf { it.isNotBlank() }?.let { info.keywords = it }
            meta.creator.takeIf { it.isNotBlank() }?.let { info.creator = it }
            meta.producer.takeIf { it.isNotBlank() }?.let { info.producer = it }
            doc.documentInformation = info
            doc.documentCatalog.metadata = null
            doc.save(output)
        }
    }

    /** Writes every distinct embedded image via [sink]; returns how many were found. */
    suspend fun extractImages(file: File, password: String? = null, sink: (String, ByteArray) -> Unit): Int = withContext(Dispatchers.IO) {
        var n = 0
        val seen = HashSet<Any>()
        load(file, password).use { doc ->
            fun walk(res: PDResources?, depth: Int) {
                if (res == null || depth > 4) return
                for (name in res.xObjectNames) {
                    when (val x = runCatching { res.getXObject(name) }.getOrNull()) {
                        is PDFormXObject -> walk(x.resources, depth + 1)
                        is PDImageXObject -> {
                            ensureActive()
                            if (!seen.add(x.cosObject)) continue
                            val photo = runCatching { jpeg(x) }.getOrNull()
                            val bytes = photo ?: runCatching { x.image }.getOrNull()?.let { bmp ->
                                ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
                            } ?: continue
                            n++
                            sink("${file.nameWithoutExtension}-image$n.${if (photo != null) "jpg" else "png"}", bytes)
                        }
                        else -> {}
                    }
                }
            }
            doc.pages.forEach { walk(it.resources, 0) }
        }
        n
    }

    /** The file of a photo as it was put into the PDF, or null when it is stored in another way or shown in other colours. */
    private fun jpeg(x: PDImageXObject): ByteArray? {
        if (x.stream.filters.lastOrNull() != COSName.DCT_DECODE || !plain(x) || transparent(x)) return null
        return x.createInputStream(listOf(COSName.DCT_DECODE.name)).use { it.readBytes() }.takeIf { it.size > 2 && it[0] == 0xFF.toByte() && it[1] == 0xD8.toByte() }
    }

    /** Line differences between the texts of two PDFs, page by page. */
    suspend fun compare(a: File, b: File, pageLabel: (Int) -> String): List<TextDiff.Line> {
        val ta = PdfTools.pageTexts(a)
        val tb = PdfTools.pageTexts(b)
        val lines = { pages: List<String> ->
            pages.flatMapIndexed { i, t -> listOf(pageLabel(i + 1)) + t.lines().map { it.trim() }.filter { it.isNotEmpty() } }
        }
        return TextDiff.diff(lines(ta), lines(tb))
    }
}
