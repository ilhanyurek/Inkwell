package com.office.app.ui.pdf

import android.net.Uri
import com.office.app.data.FileRepository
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
) {
    operator fun contains(p: PagePoint) = p.x in left..right && p.y in top..bottom

    /** Identifies the annotation until the file next changes. */
    val key: String get() = "$page:$index"
}

/** A word on a page with its box normalised like [PagePoint]; [line] groups words on the same text line. */
data class PdfWord(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float, val line: Int) {
    operator fun contains(p: PagePoint) = p.x in left..right && p.y in top..bottom
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
}

/** One entry of the document outline (bookmarks). */
data class OutlineItem(val title: String, val level: Int, val page: Int)

enum class FieldType { TEXT, CHECKBOX, CHOICE, RADIO }

enum class RedactMode { BLUR, BLACK }

/** An interactive form field and its current value ("true"/"false" for check boxes). */
data class FormField(
    val name: String,
    val label: String,
    val type: FieldType,
    val value: String,
    val options: List<String> = emptyList(),
    val readOnly: Boolean = false,
)

/** PDF operations backed by PDFBox. All functions run on the IO dispatcher. */
object PdfTools {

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

    /** Opens [file] (optionally with a password), applies [block] and saves back to [file]. */
    internal suspend fun edit(file: File, password: String?, block: (PDDocument) -> Unit) = withContext(Dispatchers.IO) {
        val doc = if (password != null) PDDocument.load(file, password) else PDDocument.load(file)
        doc.use {
            if (it.isEncrypted) it.isAllSecurityToBeRemoved = true
            block(it)
            val tmp = File(file.parentFile, file.name + ".tmp")
            it.save(tmp)
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }

    /** Writes a decrypted copy of a password-protected PDF. Throws if the password is wrong. */
    suspend fun decrypt(source: File, password: String, target: File) = withContext(Dispatchers.IO) {
        PDDocument.load(source, password).use { doc ->
            doc.isAllSecurityToBeRemoved = true
            doc.save(target)
        }
    }

    suspend fun rotate(file: File, pageIndex: Int, degrees: Int) = edit(file, null) { doc ->
        val page = doc.getPage(pageIndex)
        page.rotation = ((page.rotation + degrees) % 360 + 360) % 360
    }

    /** Any change to the pages of [file], written back in place. */
    suspend fun editPages(file: File, block: (PDDocument) -> Unit) = edit(file, null) { doc -> block(doc) }

    suspend fun deletePage(file: File, pageIndex: Int) = edit(file, null) { doc ->
        if (doc.numberOfPages > 1) doc.removePage(pageIndex)
    }

    /** Copies pages [from]..[to] (0-based, inclusive) into a new PDF written to [output]. */
    suspend fun extract(files: FileRepository, file: File, from: Int, to: Int, output: Uri) = withContext(Dispatchers.IO) {
        PDDocument.load(file).use { src ->
            PDDocument().use { dst ->
                for (i in from..to) {
                    val imported = dst.importPage(src.getPage(i))
                    imported.rotation = src.getPage(i).rotation
                }
                files.write(output) { dst.save(it) }
            }
        }
    }

    internal fun addAnnotation(page: PDPage, annotation: PDAnnotation) {
        page.annotations = page.annotations.toMutableList().also { it.add(annotation) }
    }

    internal fun rgbFloats(rgb: Int) = floatArrayOf(((rgb shr 16) and 0xFF) / 255f, ((rgb shr 8) and 0xFF) / 255f, (rgb and 0xFF) / 255f)

    /** Adds a highlight annotation between two corners; it can be removed again later. */
    suspend fun highlight(file: File, pageIndex: Int, a: PagePoint, b: PagePoint, rgb: Int) = edit(file, null) { doc ->
        val box = PageBox(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
        PdfMarks.addMarkup(doc, pageIndex, MarkupKind.HIGHLIGHT, listOf(box), rgb, "")
    }

    /** Adds a text box with its top-left at [at]. */
    suspend fun addText(file: File, pageIndex: Int, at: PagePoint, text: String, sizePt: Float, rgb: Int) = edit(file, null) { doc ->
        PdfMarks.addTextBox(doc, pageIndex, at, text, sizePt, rgb, boxed = false)
    }

    /** Like [edit] for changes to annotations only; returns the document's annotations afterwards. */
    suspend fun editMarks(file: File, block: (PDDocument) -> Unit): List<AnnotationInfo> {
        var marks: List<AnnotationInfo> = emptyList()
        edit(file, null) { doc ->
            block(doc)
            marks = MarkReader.read(doc)
        }
        return marks
    }

    /** Annotations a user may want to see and remove (not form fields, links or popups). */
    suspend fun annotations(file: File): List<AnnotationInfo> = withContext(Dispatchers.IO) {
        PDDocument.load(file).use { MarkReader.read(it) }
    }

    suspend fun deleteAnnotation(file: File, pageIndex: Int, index: Int) = edit(file, null) { doc ->
        val page = doc.getPage(pageIndex)
        val list = page.annotations.toMutableList()
        if (index in list.indices) {
            val removed = list.removeAt(index)
            // Drop the popup that belongs to a markup annotation, if any.
            (removed as? PDAnnotationMarkup)?.popup?.let { popup -> list.removeAll { it.cosObject == popup.cosObject } }
            page.annotations = list
        }
    }

    /** Stamps an image (e.g. a signature PNG) into the page between two corners. */
    suspend fun stampImage(file: File, pageIndex: Int, a: PagePoint, b: PagePoint, image: android.graphics.Bitmap) = edit(file, null) { doc ->
        val page = doc.getPage(pageIndex)
        val p1 = toUserSpace(page, a)
        val p2 = toUserSpace(page, b)
        val xobject = com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory.createFromImage(doc, image)
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.drawImage(
                xobject,
                minOf(p1.first, p2.first),
                minOf(p1.second, p2.second),
                kotlin.math.abs(p1.first - p2.first),
                kotlin.math.abs(p1.second - p2.second),
            )
        }
    }

    /** Lists the fillable fields of an AcroForm, or an empty list when the PDF has none. */
    suspend fun formFields(file: File): List<FormField> = withContext(Dispatchers.IO) {
        PDDocument.load(file).use { doc ->
            val form = doc.documentCatalog.acroForm ?: return@use emptyList()
            form.fieldTree.mapNotNull { f ->
                val label = f.alternateFieldName?.takeIf { it.isNotBlank() } ?: f.partialName ?: f.fullyQualifiedName
                when (f) {
                    is com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField ->
                        FormField(f.fullyQualifiedName, label, FieldType.TEXT, f.value.orEmpty(), readOnly = f.isReadOnly)
                    is com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox ->
                        FormField(f.fullyQualifiedName, label, FieldType.CHECKBOX, f.isChecked.toString(), readOnly = f.isReadOnly)
                    is com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton ->
                        FormField(f.fullyQualifiedName, label, FieldType.RADIO, f.value.orEmpty(), f.exportValues.orEmpty(), f.isReadOnly)
                    is com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice ->
                        FormField(f.fullyQualifiedName, label, FieldType.CHOICE, f.value.firstOrNull().orEmpty(), f.options.orEmpty(), f.isReadOnly)
                    else -> null
                }
            }.toList()
        }
    }

    /** Writes field values; with [flatten] the form becomes plain page content that can no longer be edited. */
    suspend fun fillForm(file: File, values: Map<String, String>, flatten: Boolean) = edit(file, null) { doc ->
        val form = doc.documentCatalog.acroForm ?: return@edit
        for ((name, value) in values) {
            val f = form.getField(name) ?: continue
            runCatching {
                when (f) {
                    is com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox -> if (value == "true") f.check() else f.unCheck()
                    is com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField -> f.value = value
                    is com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton -> if (value.isNotEmpty()) f.value = value
                    is com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice -> if (value.isNotEmpty()) f.setValue(value)
                    else -> f.setValue(value)
                }
            }.onFailure {
                // Some fonts cannot regenerate appearances; let viewers draw them instead.
                form.needAppearances = true
            }
        }
        if (flatten) runCatching { form.flatten() }
    }

    /**
     * Irreversibly redacts regions: each affected page is replaced by an image of itself (rendered
     * beforehand into [pages]) in which the regions are pixelated or blacked out. The page's text,
     * fonts, images and annotations are removed, so the hidden content cannot be recovered.
     */
    suspend fun redact(file: File, pages: Map<Int, android.graphics.Bitmap>, regions: Map<Int, List<Pair<PagePoint, PagePoint>>>, mode: RedactMode) =
        edit(file, null) { doc ->
            val form = doc.documentCatalog.acroForm
            for ((index, source) in pages) {
                val bmp = source.copy(android.graphics.Bitmap.Config.ARGB_8888, true)
                regions[index].orEmpty().forEach { (a, b) -> obscure(bmp, a, b, mode) }
                val page = doc.getPage(index)
                // Size of the page as displayed (rotation applied), in points.
                val rotated = ((page.rotation % 360) + 360) % 360 in setOf(90, 270)
                val w = if (rotated) page.cropBox.height else page.cropBox.width
                val h = if (rotated) page.cropBox.width else page.cropBox.height
                // Drop form fields whose widgets live on this page, so their values go too.
                if (form != null) {
                    val widgets = page.annotations.filter { it.subtype == "Widget" }.map { it.cosObject }.toSet()
                    if (widgets.isNotEmpty()) {
                        form.fields = form.fields.filter { f -> f.widgets.none { it.cosObject in widgets } }
                    }
                }
                page.annotations = emptyList()
                page.resources = PDResources()
                page.rotation = 0
                page.mediaBox = PDRectangle(0f, 0f, w, h)
                page.cropBox = PDRectangle(0f, 0f, w, h)
                val image = com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory.createFromImage(doc, bmp, 0.9f)
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.OVERWRITE, true).use { cs ->
                    cs.drawImage(image, 0f, 0f, w, h)
                }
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

    /** Text of every page, used for search. */
    /** The words of one page in reading order, with their boxes. */
    suspend fun words(file: File, pageIndex: Int): List<PdfWord> = withContext(Dispatchers.IO) {
        PDDocument.load(file).use { doc ->
            val out = ArrayList<PdfWord>()
            val stripper = object : PDFTextStripper() {
                var line = 0
                var lastBaseline = Float.NaN
                override fun writeString(text: String, positions: MutableList<com.tom_roush.pdfbox.text.TextPosition>) {
                    val word = ArrayList<com.tom_roush.pdfbox.text.TextPosition>()
                    fun flush() {
                        if (word.isEmpty()) return
                        val first = word.first()
                        val w = first.pageWidth.takeIf { it > 0f } ?: return
                        val h = first.pageHeight.takeIf { it > 0f } ?: return
                        val baseline = first.yDirAdj
                        val height = word.maxOf { it.heightDir }.coerceAtLeast(1f)
                        if (!lastBaseline.isNaN() && kotlin.math.abs(baseline - lastBaseline) > height * 0.5f) line++
                        lastBaseline = baseline
                        val left = word.minOf { it.xDirAdj }
                        val right = word.maxOf { it.xDirAdj + it.widthDirAdj }
                        out += PdfWord(
                            word.joinToString("") { it.unicode },
                            (left / w).coerceIn(0f, 1f),
                            ((baseline - height) / h).coerceIn(0f, 1f),
                            (right / w).coerceIn(0f, 1f),
                            ((baseline + height * 0.25f) / h).coerceIn(0f, 1f),
                            line,
                        )
                        word.clear()
                    }
                    for (tp in positions) {
                        if (tp.unicode.isBlank()) flush() else word += tp
                    }
                    flush()
                }
            }
            stripper.sortByPosition = true
            stripper.startPage = pageIndex + 1
            stripper.endPage = pageIndex + 1
            runCatching { stripper.getText(doc) }
            out
        }
    }

    /** Joins words into text, with a line break where the text line changes. */
    fun joinWords(words: List<PdfWord>): String = buildString {
        var line = Int.MIN_VALUE
        for (w in words) {
            if (isNotEmpty()) append(if (w.line != line) '\n' else ' ')
            append(w.text)
            line = w.line
        }
    }

    /** The document's bookmarks, flattened with their nesting level. */
    suspend fun outline(file: File): List<OutlineItem> = withContext(Dispatchers.IO) {
        PDDocument.load(file).use { doc ->
            val out = ArrayList<OutlineItem>()
            fun walk(node: com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode, level: Int) {
                var item = node.firstChild
                var guard = 0
                while (item != null && guard++ < 2000) {
                    val page = runCatching { item.findDestinationPage(doc)?.let { doc.pages.indexOf(it) } }.getOrNull() ?: -1
                    out += OutlineItem(item.title.orEmpty().trim(), level, page)
                    if (level < 6) walk(item, level + 1)
                    item = item.nextSibling
                }
            }
            doc.documentCatalog.documentOutline?.let { walk(it, 0) }
            out.filter { it.title.isNotEmpty() }
        }
    }

    suspend fun pageTexts(file: File): List<String> = withContext(Dispatchers.IO) {
        PDDocument.load(file).use { doc ->
            val stripper = PDFTextStripper()
            (1..doc.numberOfPages).map { n ->
                stripper.startPage = n
                stripper.endPage = n
                runCatching { stripper.getText(doc) }.getOrDefault("")
            }
        }
    }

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
