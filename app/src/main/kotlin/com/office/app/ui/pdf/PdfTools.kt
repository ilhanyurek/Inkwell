package com.office.app.ui.pdf

import android.net.Uri
import com.office.app.data.FileRepository
import com.office.app.ui.ink.PdfPages
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** A point on a rendered page, normalised to 0..1 from the top-left of what the user sees. */
data class PagePoint(val x: Float, val y: Float)

/** An annotation on a page; the rectangle and all points are normalised like [PagePoint]. */
data class AnnotationInfo(
    val page: Int,
    /** Position in the page's list of annotations (form fields and links included). */
    val index: Int,
    val subtype: String,
    val text: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    /** RGB colour (no alpha), used to draw the annotation over the page; the text colour of a text box. */
    val color: Int = 0xFFE066,
    /** Font size in points for free-text notes. */
    val fontSizePt: Float = 12f,
    /** The annotation's unique name (/NM), when it has one. */
    val id: String? = null,
    /** Line or border width in points. */
    val widthPt: Float = 1f,
    val opacity: Float = 1f,
    /** The strokes of an ink drawing, or the corners of a polygon or polyline. */
    val paths: List<List<PagePoint>> = emptyList(),
    /** Start and end of a line. */
    val line: List<PagePoint> = emptyList(),
    val lineStart: String? = null,
    val lineEnd: String? = null,
    /** Text markup: four corners per line of text (upper left, upper right, lower left, lower right). */
    val quads: List<List<PagePoint>> = emptyList(),
    /** Inside colour of a shape, or the background of a text box. */
    val fill: Int? = null,
    /** The /Name of a stamp. */
    val name: String? = null,
    /** An ink drawing as strokes that can be written on. */
    val ink: MarkInk? = null,
    /** The file asks to leave the annotation as it is. */
    val locked: Boolean = false,
    /** Its look is part of the shown page, so nothing is drawn over it. */
    val inPage: Boolean = false,
) {
    operator fun contains(p: PagePoint) = p.x in left..right && p.y in top..bottom

    /** Identifies the annotation until the file next changes. */
    val key: String get() = "$page:$index"
}

/** One entry of the document outline (bookmarks). */
data class OutlineItem(val title: String, val level: Int, val page: Int, /** How far down the page, when it is not its top. */ val y: Float? = null)

enum class RedactMode { BLUR, BLACK }

/** PDF operations backed by PDFBox. All functions run on the IO dispatcher. */
object PdfTools {

    private val USAGE_RIGHTS = listOf("UR", "UR3").map(COSName::getPDFName)

    suspend fun merge(files: FileRepository, inputs: List<Uri>, output: Uri): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            // Complete before anything is written: a file that cannot be read must not leave a broken PDF behind.
            val whole = files.exportFile("merge-${System.nanoTime()}.pdf")
            val streams = ArrayList<java.io.InputStream>()
            try {
                val merger = PDFMergerUtility()
                inputs.forEach { uri -> merger.addSource(files.openInput(uri).also { streams += it }) }
                whole.outputStream().use {
                    merger.destinationStream = it
                    merger.mergeDocuments(MemoryUsageSetting.setupMixed(64L * 1024 * 1024))
                }
                files.writeFile(output, whole)
            } finally {
                streams.forEach { runCatching { it.close() } }
                whole.delete()
            }
        }
    }

    /** How much of a file is kept in memory; the rest of a larger one waits in a file beside it. */
    private const val IN_MEMORY = 48L * 1024 * 1024

    /** Opens a PDF of any size. */
    internal fun load(file: File, password: String = ""): PDDocument =
        PDDocument.load(file, password, MemoryUsageSetting.setupMixed(IN_MEMORY).setTempDir(file.absoluteFile.parentFile))

    /** Applies [block] to [file] and saves it in place. */
    internal suspend fun edit(file: File, block: (PDDocument) -> Unit) = withContext(Dispatchers.IO) {
        load(file).use {
            if (it.isEncrypted) it.isAllSecurityToBeRemoved = true
            block(it)
            // Signed for what only certain apps may do with the file, which no longer fits once it is changed.
            (it.documentCatalog.cosObject.getDictionaryObject(COSName.PERMS) as? COSDictionary)?.let { p -> USAGE_RIGHTS.forEach(p::removeItem) }
            saveInPlace(it, file)
        }
    }

    /** Writes [doc] to [file] in one step, so that a failure leaves the file as it was. */
    internal fun saveInPlace(doc: PDDocument, file: File) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        try {
            doc.save(tmp)
            if (!tmp.renameTo(file)) tmp.copyTo(file, overwrite = true)
        } finally {
            tmp.delete()
        }
    }

    /** Writes a decrypted copy of a password-protected PDF. Throws if the password is wrong. */
    suspend fun decrypt(source: File, password: String, target: File) = withContext(Dispatchers.IO) {
        PdfLock.open(source, password, target)
    }

    suspend fun rotate(file: File, pageIndex: Int, degrees: Int) = edit(file) { doc ->
        val page = doc.getPage(pageIndex)
        page.rotation = ((page.rotation + degrees) % 360 + 360) % 360
    }

    /** Any change to the pages of [file], written back in place. */
    suspend fun editPages(file: File, block: (PDDocument) -> Unit) = edit(file) { doc -> block(doc) }

    suspend fun deletePage(file: File, pageIndex: Int) = edit(file) { doc ->
        if (doc.numberOfPages > 1) PdfArrange.remove(doc, listOf(pageIndex))
    }

    /** Copies pages [from]..[to] (0-based, inclusive) into a new PDF written to [output], protected with [lock]. */
    suspend fun extract(files: FileRepository, file: File, from: Int, to: Int, output: Uri, lock: PdfLock? = null) = withContext(Dispatchers.IO) {
        // Complete before anything is written to where it goes.
        val part = File(file.parentFile, "pages_${System.nanoTime()}.pdf")
        val whole = File(file.parentFile, part.name + ".out")
        try {
            load(file).use { doc ->
                if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
                PdfArrange.keep(doc, (from..to).toList())
                doc.save(part)
            }
            lock?.write(part, whole)
            files.writeFile(output, if (lock != null) whole else part)
        } finally {
            part.delete()
            whole.delete()
        }
    }

    internal fun addAnnotation(page: PDPage, annotation: PDAnnotation) {
        page.annotations = page.annotations.toMutableList().also { it.add(annotation) }
    }

    internal fun rgbFloats(rgb: Int) = floatArrayOf(((rgb shr 16) and 0xFF) / 255f, ((rgb shr 8) and 0xFF) / 255f, (rgb and 0xFF) / 255f)

    /** Adds a highlight annotation between two corners; it can be removed again later. */
    suspend fun highlight(file: File, pageIndex: Int, a: PagePoint, b: PagePoint, rgb: Int) = edit(file) { doc ->
        val box = PageBox(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
        PdfMarks.addMarkup(doc, pageIndex, MarkupKind.HIGHLIGHT, listOf(box), rgb, "")
    }

    /** Adds a text box with its top-left at [at]. */
    suspend fun addText(file: File, pageIndex: Int, at: PagePoint, text: String, sizePt: Float, rgb: Int) = edit(file) { doc ->
        PdfMarks.addTextBox(doc, pageIndex, at, text, sizePt, rgb, boxed = false)
    }

    /** Like [edit] for changes to annotations only; returns the document's annotations afterwards. */
    suspend fun editMarks(file: File, block: (PDDocument) -> Unit): List<AnnotationInfo> {
        var marks: List<AnnotationInfo> = emptyList()
        edit(file) { doc ->
            block(doc)
            marks = MarkReader.read(doc)
        }
        return marks
    }

    /** Annotations a user may want to see and remove (not form fields, links or popups). */
    suspend fun annotations(file: File): List<AnnotationInfo> = withContext(Dispatchers.IO) {
        load(file).use { MarkReader.read(it) }
    }

    suspend fun deleteAnnotation(file: File, pageIndex: Int, index: Int) = edit(file) { doc ->
        val page = doc.getPage(pageIndex)
        val list = page.annotations.toMutableList()
        if (index in list.indices) {
            val removed = list.removeAt(index)
            // Drop the popup that belongs to a markup annotation, if any.
            (removed as? PDAnnotationMarkup)?.popup?.let { popup -> list.removeAll { it.cosObject == popup.cosObject } }
            page.annotations = list
        }
    }

    /** Stamps an image (e.g. a signature PNG) into the page between two corners, upright as the page is shown. */
    suspend fun stampImage(file: File, pageIndex: Int, a: PagePoint, b: PagePoint, image: android.graphics.Bitmap) = edit(file) { doc ->
        val page = doc.getPage(pageIndex)
        val left = minOf(a.x, b.x)
        val bottom = maxOf(a.y, b.y)
        val (x0, y0) = toUserSpace(page, PagePoint(left, bottom))
        val (x1, y1) = toUserSpace(page, PagePoint(maxOf(a.x, b.x), bottom))
        val (x2, y2) = toUserSpace(page, PagePoint(left, minOf(a.y, b.y)))
        val xobject = com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory.createFromImage(doc, image)
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.drawImage(xobject, com.tom_roush.pdfbox.util.Matrix(x1 - x0, y1 - y0, x2 - x0, y2 - y0, x0, y0))
        }
    }

    /** Lists the fillable fields of an AcroForm, or an empty list when the PDF has none. */
    suspend fun formFields(file: File): List<FormField> = withContext(Dispatchers.IO) { load(file).use { PdfForms.fields(it) } }

    /** Writes field values; with [flatten] the form becomes plain page content that can no longer be edited. */
    suspend fun fillForm(file: File, values: Map<String, String>, flatten: Boolean) = edit(file) { doc ->
        PdfForms.fill(doc, values)
        if (flatten) PdfForms.flatten(doc)
    }

    /**
     * Irreversibly redacts regions: each affected page is replaced by a picture of itself, with everything that lies
     * on it, in which the regions are pixelated or blacked out. The page's text, fonts, images, annotations and form
     * fields are removed, and what the file says about them elsewhere, so the hidden content cannot be recovered.
     */
    suspend fun redact(file: File, regions: Map<Int, List<Pair<PagePoint, PagePoint>>>, mode: RedactMode) = withContext(Dispatchers.IO) {
        val whole = File(file.parentFile, "whole_${System.nanoTime()}.pdf")
        try {
            val drawn = PdfLook.forPictures(file, whole, regions.keys.toList())
            PdfPages(if (drawn) whole else file).use { pages ->
                edit(file) { doc ->
                    for ((index, boxes) in regions.toSortedMap()) {
                        val page = doc.getPage(index)
                        // Size of the page as displayed (rotation applied), in points.
                        val turned = page.rotation % 180 != 0
                        val w = if (turned) page.cropBox.height else page.cropBox.width
                        val h = if (turned) page.cropBox.width else page.cropBox.height
                        // 200 dots per inch, as a scanner would.
                        val picture = pages.picture(index, (w * 200f / 72f).toInt().coerceIn(600, 2400))
                        boxes.forEach { (a, b) -> obscure(picture, a, b, mode) }
                        PdfArrange.empty(doc, page)
                        page.resources = PDResources()
                        page.rotation = 0
                        page.mediaBox = PDRectangle(0f, 0f, w, h)
                        page.cropBox = PDRectangle(0f, 0f, w, h)
                        val image = com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory.createFromImage(doc, picture, 0.9f)
                        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.OVERWRITE, true).use { cs -> cs.drawImage(image, 0f, 0f, w, h) }
                        picture.recycle()
                    }
                }
            }
        } finally {
            whole.delete()
        }
    }

    /** Destroys the pixels in a region: a heavy pixelation followed by a blur, or a solid black box. */
    private fun obscure(bmp: android.graphics.Bitmap, a: PagePoint, b: PagePoint, mode: RedactMode) {
        val left = (minOf(a.x, b.x) * bmp.width).toInt().coerceIn(0, bmp.width - 1)
        val top = (minOf(a.y, b.y) * bmp.height).toInt().coerceIn(0, bmp.height - 1)
        val right = (maxOf(a.x, b.x) * bmp.width).toInt().coerceIn(left + 1, bmp.width)
        val bottom = (maxOf(a.y, b.y) * bmp.height).toInt().coerceIn(top + 1, bmp.height)
        val canvas = android.graphics.Canvas(bmp)
        val rect = android.graphics.Rect(left, top, right, bottom)
        if (mode == RedactMode.BLACK) {
            canvas.drawRect(rect, android.graphics.Paint().apply { color = android.graphics.Color.BLACK })
            return
        }
        val region = android.graphics.Bitmap.createBitmap(bmp, left, top, right - left, bottom - top)
        // Average blocks of ~24 px (at 200 dpi a line of text is ~30 px tall), then blur the blocks.
        val tiny = android.graphics.Bitmap.createScaledBitmap(region, maxOf(1, region.width / 24), maxOf(1, region.height / 24), true)
        val smaller = android.graphics.Bitmap.createScaledBitmap(tiny, maxOf(1, tiny.width / 2), maxOf(1, tiny.height / 2), true)
        val blurred = android.graphics.Bitmap.createScaledBitmap(smaller, region.width, region.height, true)
        canvas.drawBitmap(blurred, null, rect, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
    }

    /** The words of one page in reading order, with their boxes. */
    suspend fun words(file: File, pageIndex: Int): List<PdfWord> = withContext(Dispatchers.IO) { load(file).use { PdfWords.of(it, pageIndex) } }

    /** Joins words into text, with a line break where the text line changes. */
    fun joinWords(words: List<PdfWord>): String = buildString {
        var line = Int.MIN_VALUE
        for (w in words) {
            if (isNotEmpty()) append(if (w.line != line) '\n' else ' ')
            append(w.text)
            line = w.line
        }
    }

    /** The text of every page, line by line. */
    suspend fun pageTexts(file: File): List<String> = withContext(Dispatchers.IO) {
        load(file).use { doc ->
            val stripper = PDFTextStripper()
            (1..doc.numberOfPages).map { n ->
                stripper.startPage = n
                stripper.endPage = n
                runCatching { stripper.getText(doc) }.getOrDefault("")
            }
        }
    }

    /** The document's bookmarks, flattened with their nesting level. */
    suspend fun outline(file: File): List<OutlineItem> = withContext(Dispatchers.IO) { load(file).use { PdfContents.outline(it) } }

    internal fun loadFont(doc: PDDocument): PDFont {
        val candidates = listOf(
            "/system/fonts/Roboto-Regular.ttf",
            "/system/fonts/NotoSans-Regular.ttf",
            "/system/fonts/DroidSans.ttf",
        )
        for (path in candidates) {
            val f = File(path)
            if (f.exists()) runCatching { return PDType0Font.load(doc, f) }
        }
        return PDType1Font.HELVETICA
    }

    /** Helvetica only covers WinAnsi; map Turkish letters to their closest ASCII forms. */
    internal fun asciiFallback(s: String): String = buildString {
        for (c in s) append(
            when (c) {
                'ı' -> 'i'; 'İ' -> 'I'; 'ş' -> 's'; 'Ş' -> 'S'; 'ğ' -> 'g'; 'Ğ' -> 'G'
                else -> if (c.code < 256) c else '?'
            },
        )
    }

    /** A point in user space as a [PagePoint] on the displayed page. */
    internal fun fromUser(page: PDPage, x: Float, y: Float): PagePoint = fromUserSpace(page, x, y)

    private fun fromUserSpace(page: PDPage, x: Float, y: Float): PagePoint {
        val box: PDRectangle = page.cropBox
        val u = (x - box.lowerLeftX) / box.width
        val v = (box.upperRightY - y) / box.height
        return when (((page.rotation % 360) + 360) % 360) {
            90 -> PagePoint(1f - v, u)
            180 -> PagePoint(1f - u, 1f - v)
            270 -> PagePoint(v, 1f - u)
            else -> PagePoint(u, v)
        }
    }

    /** Converts a point on the displayed (rotated) page to PDF user space. */
    internal fun toUserSpace(page: PDPage, p: PagePoint): Pair<Float, Float> {
        val box: PDRectangle = page.cropBox
        val (u, v) = when (((page.rotation % 360) + 360) % 360) {
            90 -> p.y to 1f - p.x
            180 -> 1f - p.x to 1f - p.y
            270 -> 1f - p.y to p.x
            else -> p.x to p.y
        }
        return (box.lowerLeftX + u * box.width) to (box.upperRightY - v * box.height)
    }
}
