package com.office.app.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.Typeface
import com.office.app.scan.OcrBlock
import com.office.app.scan.OcrLine
import com.office.app.scan.OcrPdf
import com.office.app.scan.OcrResult
import com.office.app.scan.OcrWord
import com.office.app.ui.ink.InkPage
import com.office.app.ui.ink.InkPainter
import com.office.app.ui.pdf.PagePoint
import com.office.app.ui.pdf.PdfTools
import com.office.app.ui.pdf.TextOutline
import com.office.core.ink.Dash
import com.office.core.ink.Floats
import com.office.core.ink.ImageItem
import com.office.core.ink.InkItem
import com.office.core.ink.InkPaths
import com.office.core.ink.Paper
import com.office.core.ink.PathSink
import com.office.core.ink.Pen
import com.office.core.ink.PlacedItem
import com.office.core.ink.Stroke
import com.office.core.ink.TextItem
import com.office.core.scan.PageFrame
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Writes a path as PDF operators. Two decimals are finer than any printer, and keep the file small. */
internal class PdfPath : PathSink {
    val out = StringBuilder()
    private var x = 0f
    private var y = 0f

    fun number(v: Float): PdfPath {
        val c = (v * 100).roundToInt()
        if (c < 0) out.append('-')
        val a = abs(c)
        out.append(a / 100)
        val rest = a % 100
        if (rest != 0) {
            out.append('.').append(rest / 10)
            if (rest % 10 != 0) out.append(rest % 10)
        }
        out.append(' ')
        return this
    }

    fun op(name: String): PdfPath { out.append(name).append('\n'); return this }

    override fun moveTo(x: Float, y: Float) { number(x).number(y).op("m"); this.x = x; this.y = y }
    override fun lineTo(x: Float, y: Float) { number(x).number(y).op("l"); this.x = x; this.y = y }
    override fun quadTo(cx: Float, cy: Float, x: Float, y: Float) =
        cubicTo(this.x + 2f / 3 * (cx - this.x), this.y + 2f / 3 * (cy - this.y), x + 2f / 3 * (cx - x), y + 2f / 3 * (cy - y), x, y)
    override fun cubicTo(ax: Float, ay: Float, bx: Float, by: Float, x: Float, y: Float) {
        number(ax).number(ay).number(bx).number(by).number(x).number(y).op("c")
        this.x = x; this.y = y
    }
    override fun close() { op("h") }

    fun color(rgb: Int, fill: Boolean): PdfPath {
        for (shift in intArrayOf(16, 8, 0)) {
            val v = ((rgb shr shift) and 0xFF) / 255f
            out.append(String.format(java.util.Locale.ROOT, "%.3f ", v))
        }
        return op(if (fill) "rg" else "RG")
    }

    fun line(width: Float, dash: FloatArray? = null): PdfPath {
        number(width).op("w")
        out.append("1 J 1 j [")
        dash?.forEach { number(it) }
        return op("] 0 d")
    }
}

/** The outlines and colours of one stroke, for page contents and annotations alike. Its blend mode is up to the caller. */
internal fun PdfPath.stroke(s: Stroke, dark: Boolean) {
    if (s.closed && s.fill != null) { color(s.fill!!, fill = true); InkPaths.centre(s, this); op("f") }
    val rgb = if (s.pen == Pen.HIGHLIGHTER && !dark) Paper.blend(Paper.WHITE, s.color, InkPainter.HIGHLIGHT) else s.color
    if (s.uniform) {
        color(rgb, fill = false).line(s.w(0), s.dash.takeIf { it != Dash.SOLID }?.pattern(s.w(0)))
        InkPaths.centre(s, this)
        op("S")
    } else {
        color(rgb, fill = true)
        InkPaths.areas(InkPaths.outline(s, 0.06f), this)
        op("f")
    }
}

/**
 * Draws the contents of ink pages on the pages of a PDF as lines and areas, so they stay sharp at any size. Typed text
 * looks as on the screen and can still be searched and copied.
 */
class InkPdf(private val doc: PDDocument, private val media: (String) -> File?) {

    private val pictures = HashMap<String, PDImageXObject?>()
    private var font: PDFont? = null

    private fun state(opacity: Float, multiply: Boolean = false) = PDExtendedGraphicsState().apply {
        strokingAlphaConstant = opacity
        nonStrokingAlphaConstant = opacity
        blendMode = if (multiply) BlendMode.MULTIPLY else BlendMode.NORMAL
    }

    private val multiply by lazy { state(1f, multiply = true) }
    private val seeThrough by lazy { state(0x60 / 255f) }
    private val pencil by lazy { state(0.86f) }

    @Suppress("DEPRECATION")
    fun add(target: PDPage, page: InkPage, items: List<InkItem>) {
        if (page.pdf != null && items.isEmpty()) return
        PDPageContentStream(doc, target, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.transform(toUser(target, page))
            if (page.pdf == null) cs.appendRawCommands(paper(page))
            for (item in items) when (item) {
                is Stroke -> {
                    val look = when {
                        item.pen == Pen.HIGHLIGHTER -> if (page.dark) seeThrough else multiply
                        item.pen == Pen.PENCIL -> pencil
                        else -> null
                    }
                    if (look != null) { cs.saveGraphicsState(); cs.setGraphicsStateParameters(look) }
                    cs.appendRawCommands(PdfPath().apply { stroke(item, page.dark) }.out.toString())
                    if (look != null) cs.restoreGraphicsState()
                }
                is TextItem -> text(cs, item)
                is ImageItem -> picture(item.media)?.let { place(cs, item, it) }
            }
        }
        searchable(target, page, items.filterIsInstance<TextItem>())
    }

    /** From page points, with y growing down, to the coordinates of the PDF page, which may be turned. */
    private fun toUser(target: PDPage, page: InkPage): Matrix {
        val (x0, y0) = PdfTools.toUserSpace(target, PagePoint(0f, 0f))
        val (x1, y1) = PdfTools.toUserSpace(target, PagePoint(1f, 0f))
        val (x2, y2) = PdfTools.toUserSpace(target, PagePoint(0f, 1f))
        return Matrix((x1 - x0) / page.width, (y1 - y0) / page.width, (x2 - x0) / page.height, (y2 - y0) / page.height, x0, y0)
    }

    private fun paper(page: InkPage): String = PdfPath().apply {
        if (page.paper.color != Paper.WHITE) {
            color(page.paper.color, fill = true)
            number(0f).number(0f).number(page.width).number(page.height).op("re f")
        }
        val m = page.paper.marks(page.width, page.height)
        fun lines(xy: FloatArray) {
            for (i in xy.indices step 4) { moveTo(xy[i], xy[i + 1]); lineTo(xy[i + 2], xy[i + 3]) }
            op("S")
        }
        if (m.lines.isNotEmpty() || m.dots.isNotEmpty() || m.boxes.isNotEmpty()) color(page.paper.lineColor, fill = false)
        if (m.lines.isNotEmpty()) { line(m.lineWidth); lines(m.lines) }
        if (m.dots.isNotEmpty()) {
            line(m.dotSize)
            for (i in m.dots.indices step 2) { moveTo(m.dots[i], m.dots[i + 1]); lineTo(m.dots[i] + 0.01f, m.dots[i + 1]) }
            op("S")
        }
        if (m.boxes.isNotEmpty()) {
            line(0.9f)
            for (i in m.boxes.indices step 4) number(m.boxes[i]).number(m.boxes[i + 1]).number(m.boxes[i + 2] - m.boxes[i]).number(m.boxes[i + 3] - m.boxes[i + 1]).op("re")
            op("S")
        }
        if (m.accents.isNotEmpty()) { color(page.paper.accentColor, fill = false); line(0.9f); lines(m.accents) }
    }.out.toString()

    // Text

    @Suppress("DEPRECATION")
    private fun text(cs: PDPageContentStream, t: TextItem) {
        if (t.text.isBlank()) return
        if (t.text.codePoints().anyMatch { it >= 0x1F000 || it in 0x2600..0x27BF }) { emoji(cs, t); return }
        val layout = InkPainter.layout(t)
        val face = if (t.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val c = cos(t.angle)
        val s = sin(t.angle)
        val path = PdfPath().color(t.color, fill = true)
        for (i in 0 until layout.lineCount) {
            val line = t.text.substring(layout.getLineStart(i), layout.getLineEnd(i)).trimEnd('\n')
            val x = layout.getLineLeft(i) / InkPainter.FINE - t.width / 2
            val y = layout.getLineBaseline(i) / InkPainter.FINE - t.height / 2
            for (contour in TextOutline.of(line, face, t.size).contours) {
                for (k in contour.indices step 2) {
                    val px = x + contour[k]
                    val py = y + contour[k + 1]
                    val ux = t.centerX + c * px - s * py
                    val uy = t.centerY + s * px + c * py
                    if (k == 0) path.moveTo(ux, uy) else path.lineTo(ux, uy)
                }
                path.close()
            }
        }
        path.op("f")
        cs.appendRawCommands(path.out.toString())
    }

    /** Emoji have colours, so text with them goes in as a picture. */
    private fun emoji(cs: PDPageContentStream, t: TextItem) {
        val k = 4f
        val b = Bitmap.createBitmap((t.width * k).roundToInt().coerceIn(1, 4000), (t.height * k).roundToInt().coerceIn(1, 4000), Bitmap.Config.ARGB_8888)
        Canvas(b).apply { scale(b.width / t.width / InkPainter.FINE, b.height / t.height / InkPainter.FINE); InkPainter.layout(t).draw(this) }
        place(cs, t, LosslessFactory.createFromImage(doc, b))
    }

    /** The words once more, invisible, so that readers find and copy them. */
    private fun searchable(target: PDPage, page: InkPage, texts: List<TextItem>) {
        val fine = 10f
        val blocks = texts.filter { abs(it.angle) < 0.02f && it.text.isNotBlank() }.map { t ->
            val layout = InkPainter.layout(t)
            OcrBlock((0 until layout.lineCount).map { i ->
                val from = layout.getLineStart(i)
                val to = layout.getLineEnd(i)
                val top = t.top + layout.getLineTop(i) / InkPainter.FINE
                val bottom = t.top + layout.getLineBottom(i) / InkPainter.FINE
                OcrLine(WORD.findAll(t.text.substring(from, to)).map { w ->
                    val a = t.left + layout.getPrimaryHorizontal(from + w.range.first) / InkPainter.FINE
                    val end = from + w.range.last + 1
                    val b = if (end >= to) t.left + layout.getLineRight(i) / InkPainter.FINE else t.left + layout.getPrimaryHorizontal(end) / InkPainter.FINE
                    OcrWord(w.value, Rect((minOf(a, b) * fine).roundToInt(), (top * fine).roundToInt(), (maxOf(a, b) * fine).roundToInt(), (bottom * fine).roundToInt()))
                }.toList())
            })
        }
        if (blocks.isEmpty()) return
        runCatching {
            val f = font ?: OcrPdf.font(doc).also { font = it }
            val box = target.cropBox
            val width = (page.width * fine).roundToInt()
            val height = (page.height * fine).roundToInt()
            OcrPdf.addText(doc, target, f, OcrResult(width, height, blocks), PageFrame(box.lowerLeftX, box.lowerLeftY, box.width, box.height, ((target.rotation % 360) + 360) % 360, width, height))
        }
    }

    // Pictures

    private fun picture(name: String): PDImageXObject? = pictures.getOrPut(name) {
        val file = media(name)?.takeIf { it.exists() } ?: return@getOrPut null
        runCatching {
            if (name.endsWith(".jpg")) file.inputStream().use { JPEGFactory.createFromStream(doc, it) }
            else LosslessFactory.createFromImage(doc, BitmapFactory.decodeFile(file.path))
        }.getOrNull()
    }

    /** Draws a picture into the item's turned rectangle. Its bottom left corner is the origin, as PDF has it. */
    private fun place(cs: PDPageContentStream, i: PlacedItem, image: PDImageXObject) {
        val c = cos(i.angle)
        val s = sin(i.angle)
        val x = i.centerX - c * i.width / 2 - s * i.height / 2
        val y = i.centerY - s * i.width / 2 + c * i.height / 2
        cs.drawImage(image, Matrix(c * i.width, s * i.width, s * i.height, -c * i.height, x, y))
    }

    companion object {
        private val WORD = Regex("\\S+")

        /**
         * Writes pages with their contents as a PDF. Pages that came from a PDF stay what they were, with the ink on
         * them; when all come from one file, its links and outline stay too.
         */
        suspend fun write(pages: List<InkPage>, contents: suspend (InkPage) -> List<InkItem>, pdf: (String) -> File, media: (String) -> File?, title: String, out: File) = withContext(Dispatchers.IO) {
            val open = HashMap<String, PDDocument>()
            fun load(name: String) = open.getOrPut(name) {
                PDDocument.load(pdf(name), MemoryUsageSetting.setupTempFileOnly()).apply { if (isEncrypted) isAllSecurityToBeRemoved = true }
            }
            try {
                val base = pages.mapNotNull { it.pdf?.file }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
                val doc = if (base == null) PDDocument().also { open[""] = it } else load(base)
                val own = if (base == null) emptyList() else doc.pages.toList()
                own.forEach { p ->
                    // These may be set for the whole file; the pages move to a new list.
                    val resources = p.resources; val mediaBox = p.mediaBox; val cropBox = p.cropBox; val turn = p.rotation
                    p.resources = resources; p.mediaBox = mediaBox; p.cropBox = cropBox; p.rotation = turn
                }
                doc.documentCatalog.cosObject.setItem(COSName.PAGES, COSDictionary().apply {
                    setItem(COSName.TYPE, COSName.PAGES)
                    setItem(COSName.KIDS, COSArray())
                    setItem(COSName.COUNT, COSInteger.ZERO)
                })
                val used = HashSet<Int>()
                // What the pages held before any ink: a page can be in the note more than once, each time with its own ink.
                val bare = own.map { p -> p.cosObject.getDictionaryObject(COSName.CONTENTS).let { c -> if (c is COSArray) c.toList() else listOfNotNull(c) } }
                val ink = InkPdf(doc, media)
                for (p in pages) {
                    ensureActive()
                    val ref = p.pdf
                    val target = when {
                        ref == null -> PDPage(PDRectangle(p.width, p.height)).also { doc.addPage(it) }
                        ref.file != base -> {
                            val source = load(ref.file).getPage(ref.page)
                            doc.importPage(source).also { it.resources = source.resources; it.annotations = it.annotations.filter { a -> a.subtype != "Link" } }
                        }
                        else -> own[ref.page].let { if (used.add(ref.page)) it else PDPage(COSDictionary(it.cosObject)) }.also { page ->
                            page.cosObject.setItem(COSName.CONTENTS, COSArray().apply { bare[ref.page].forEach(::add) })
                            doc.addPage(page)
                        }
                    }
                    ink.add(target, p, contents(p))
                }
                if (title.isNotBlank()) doc.documentInformation.title = title
                doc.save(out)
            } finally {
                open.values.forEach { runCatching { (it as Closeable).close() } }
            }
        }
    }
}
