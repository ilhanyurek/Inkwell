package com.office.app.ui.pdf

import android.graphics.Typeface
import com.tom_roush.fontbox.cmap.CMapParser
import com.tom_roush.pdfbox.contentstream.PDContentStream
import com.tom_roush.pdfbox.contentstream.PDFStreamEngine
import com.tom_roush.pdfbox.contentstream.operator.DrawObject
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.contentstream.operator.state.Concatenate
import com.tom_roush.pdfbox.contentstream.operator.state.Restore
import com.tom_roush.pdfbox.contentstream.operator.state.Save
import com.tom_roush.pdfbox.contentstream.operator.state.SetGraphicsStateParameters
import com.tom_roush.pdfbox.contentstream.operator.state.SetMatrix
import com.tom_roush.pdfbox.contentstream.operator.text.BeginText
import com.tom_roush.pdfbox.contentstream.operator.text.EndText
import com.tom_roush.pdfbox.contentstream.operator.text.MoveText
import com.tom_roush.pdfbox.contentstream.operator.text.MoveTextSetLeading
import com.tom_roush.pdfbox.contentstream.operator.text.NextLine
import com.tom_roush.pdfbox.contentstream.operator.text.SetCharSpacing
import com.tom_roush.pdfbox.contentstream.operator.text.SetFontAndSize
import com.tom_roush.pdfbox.contentstream.operator.text.SetTextHorizontalScaling
import com.tom_roush.pdfbox.contentstream.operator.text.SetTextLeading
import com.tom_roush.pdfbox.contentstream.operator.text.SetTextRenderingMode
import com.tom_roush.pdfbox.contentstream.operator.text.SetTextRise
import com.tom_roush.pdfbox.contentstream.operator.text.SetWordSpacing
import com.tom_roush.pdfbox.contentstream.operator.text.ShowText
import com.tom_roush.pdfbox.contentstream.operator.text.ShowTextAdjusted
import com.tom_roush.pdfbox.contentstream.operator.text.ShowTextLine
import com.tom_roush.pdfbox.contentstream.operator.text.ShowTextLineAndSpace
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDSimpleFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.font.PDType3CharProc
import com.tom_roush.pdfbox.pdmodel.font.PDType3Font
import com.tom_roush.pdfbox.pdmodel.font.PDVectorFont
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.util.Matrix
import com.tom_roush.pdfbox.util.Vector
import java.io.ByteArrayInputStream
import java.io.File
import java.text.Bidi
import java.text.BreakIterator
import java.util.IdentityHashMap
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Takes the glyphs of [block] out of its page and writes the new text in their place. */
internal class PdfTextWriter(
    private val doc: PDDocument,
    private val block: PdfTextBlock,
    private val paragraph: TextParagraph?,
    private val fonts: Fonts = Fonts(doc),
) {
    private val page: PDPage by lazy { doc.getPage(block.page) }
    private val frame = TextFrame(block.angle)

    /** [origins] tells for each letter of [newText] which letter of the old text it was or looks like. */
    fun replace(newText: String, origins: IntArray, style: PdfTextStyle, background: Int) {
        val remover = GlyphRemover(frame, block, paragraph?.glyphs)
        remover.processPage(page)
        if (remover.removals.isNotEmpty()) rewrite(remover.removals)
        val text = newText.trimEnd()
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            if (remover.needsCover) cover(cs, background)
            if (text.isNotBlank()) write(cs, layout(text, origins, style), style)
        }
    }

    /** Writes [text] at the place of the block and leaves what is there. */
    private fun add(cs: PDPageContentStream, text: String) = write(cs, layout(text, IntArray(text.length), block.style), block.style)

    private fun cover(cs: PDPageContentStream, background: Int) {
        val pad = block.style.sizePt * 0.15f
        val c = PdfTools.rgbFloats(background)
        cs.setNonStrokingColor(c[0], c[1], c[2])
        listOf(block.x0 - pad to block.y0 - pad, block.x1 + pad to block.y0 - pad, block.x1 + pad to block.y1 + pad, block.x0 - pad to block.y1 + pad).forEachIndexed { i, (x, y) ->
            val (px, py) = frame.back(x, y)
            if (i == 0) cs.moveTo(px, py) else cs.lineTo(px, py)
        }
        cs.closePath()
        cs.fill()
    }

    // --- laying the text out ------------------------------------------------------------------------

    /** Letters that are written at one go. */
    private class Piece(val text: String, val pen: Pen, val look: PdfTextStyle, val rise: Float) {
        val width by lazy { pen.width(text) * look.sizePt }
        val space get() = pen.space * look.sizePt
        fun joins(o: Piece) = pen === o.pen && pen is FontPen && look == o.look && rise == o.rise
    }

    /** Text that is not broken between lines, and how much space there is in front of it; odd [level]s run to the left. */
    private class Word(val pieces: List<Piece>, val gap: Float, val level: Int) {
        val width = pieces.sumOf { it.width.toDouble() }.toFloat()
    }

    /** A line of words; [last] when a paragraph ends with it. */
    private class Row(val words: List<Word>, val last: Boolean) {
        val width = words.foldIndexed(0f) { i, sum, w -> sum + w.width + if (i > 0) w.gap else 0f }
    }

    private class Part(val text: String, val look: PdfTextStyle, val glyph: TextGlyph?, val rise: Float) {
        val shaped = PdfForms.shaped(text)
    }

    /** What stands between two places where a line may be broken, with the number of spaces before it. */
    private class Token(val start: Int, val end: Int, val spaces: Int)

    private fun tokens(line: String): List<Token> {
        val out = ArrayList<Token>()
        val breaks = BreakIterator.getLineInstance().apply { setText(line) }
        var from = breaks.first()
        var spaces = 0
        while (true) {
            val to = breaks.next()
            if (to == BreakIterator.DONE) return out
            val first = (from until to).firstOrNull { !line[it].isWhitespace() }
            if (first == null) spaces += to - from else {
                val end = (from until to).last { !line[it].isWhitespace() } + 1
                out += Token(first, end, spaces + first - from)
                spaces = to - end
            }
            from = to
        }
    }

    private fun layout(text: String, origins: IntArray, style: PdfTextStyle): List<Row> {
        val looks = block.looks(origins, style)
        val grow = if (block.style.sizePt > 0f) style.sizePt / block.style.sizePt else 1f
        val before = paragraph?.letters.orEmpty()
        fun glyph(i: Int): TextGlyph? {
            // A gap between words has no glyph, but the word in front of it has.
            var at = origins.getOrElse(i) { 0 }.coerceAtMost(before.lastIndex)
            while (at > 0 && before[at] == null) at--
            return before.getOrNull(at)
        }

        /** Letters [from] up to [to] of the text in parts that look alike; letters that have to be joined stay together. */
        fun parts(from: Int, to: Int): List<Part> {
            fun key(i: Int) = Triple(looks[i], glyph(i)?.font, paragraph?.rises?.getOrNull(origins[i]) ?: 0f)
            fun part(a: Int, b: Int) = key(a).let { (look, _, rise) -> Part(text.substring(a, b), look, glyph(a), rise * grow) }
            if (PdfForms.shaped(text.substring(from, to))) return listOf(part(from, to))
            val out = ArrayList<Part>()
            var start = from
            for (i in from + 1..to) if (i == to || key(i) != key(start)) { out += part(start, i); start = i }
            return out
        }

        val leftToRight = Bidi(text, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT).baseIsLeftToRight()
        val lines = ArrayList<List<Triple<Token, Int, List<Part>>>>()
        var start = 0
        for (line in text.split('\n')) {
            val bidi = if (line.isEmpty()) null else Bidi(line, if (leftToRight) Bidi.DIRECTION_LEFT_TO_RIGHT else Bidi.DIRECTION_RIGHT_TO_LEFT)
            lines += tokens(line).map { t ->
                val strong = (t.start until t.end).firstOrNull { line[it].isLetterOrDigit() } ?: t.start
                Triple(t, bidi?.getLevelAt(strong) ?: 0, parts(start + t.start, start + t.end))
            }
            start += line.length + 1
        }

        // The fonts: what cannot be written with its own gets one that has all the letters needed.
        val lacking = LinkedHashMap<Pair<Look, Boolean>, StringBuilder>()
        for (p in lines.flatten().flatMap { it.third }) if (own(p) == null) lacking.getOrPut(Look(p.look) to p.shaped) { StringBuilder() }.append(p.text)
        val substitutes = lacking.mapValues { (key, needed) -> (if (key.second) null else fonts.like(key.first, needed.toString())) ?: fonts.drawn(key.first, needed.toString()) }
        fun piece(p: Part) = Piece(p.text, own(p) ?: substitutes.getValue(Look(p.look) to p.shaped), p.look, p.rise)

        val rows = ArrayList<Row>()
        for (line in lines) {
            var row = ArrayList<Word>()
            var width = 0f
            fun put(word: Word) {
                val indent = if (rows.isEmpty()) max(block.indent, 0f) else max(-block.indent, 0f)
                if (row.isNotEmpty() && indent + width + word.gap + word.width > block.room + 0.5f) {
                    rows += Row(row, last = false)
                    row = ArrayList()
                    width = 0f
                }
                width += word.width + if (row.isEmpty()) 0f else word.gap
                row += word
            }
            for ((token, level, parts) in line) {
                val pieces = parts.map(::piece)
                val word = Word(pieces, token.spaces * pieces.first().space, level)
                if (word.width <= block.room || pieces.any { it.pen is DrawnPen }) put(word) else {
                    // Longer than a line, such as an address: broken anywhere.
                    var gap = word.gap
                    for (p in pieces) for (c in p.text) { put(Word(listOf(Piece(c.toString(), p.pen, p.look, p.rise)), gap, level)); gap = 0f }
                }
            }
            rows += Row(row, last = true)
        }
        return rows
    }

    /** The words of a line as they are seen, from left to right. */
    private fun seen(words: List<Word>): List<Pair<Word, Float>> {
        val order = Array<Any>(words.size) { it }
        if (words.any { it.level > 0 }) Bidi.reorderVisually(ByteArray(words.size) { words[it].level.toByte() }, 0, order, 0, order.size)
        // The space between two neighbours is that in front of the later one.
        return order.mapIndexed { i, at -> words[at as Int] to if (i == 0) 0f else words[max(at, order[i - 1] as Int)].gap }
    }

    private fun write(cs: PDPageContentStream, rows: List<Row>, style: PdfTextStyle) {
        rows.flatMap { it.words }.flatMap { it.pieces }.forEach { p -> (p.pen as? DrawnPen)?.need(p.text) }
        val spacing = if (block.lineCount > 1) block.lineSpacing * style.sizePt / block.style.sizePt else style.sizePt * 1.2f
        var font: Pair<PDFont, Float>? = null
        var look: Pair<Int, Float>? = null

        fun show(p: Piece, x: Float, y: Float) {
            for ((f, unit, codes) in p.pen.signs(p.text)) {
                val size = p.look.sizePt * unit
                if (font != f to size) { cs.setFont(f, size); font = f to size }
                val stroke = if (p.pen.heavy) p.look.sizePt * 0.035f else 0f
                if (look != p.look.rgb to stroke) {
                    val c = PdfTools.rgbFloats(p.look.rgb)
                    cs.setNonStrokingColor(c[0], c[1], c[2])
                    cs.setRenderingMode(if (stroke > 0f) RenderingMode.FILL_STROKE else RenderingMode.FILL)
                    if (stroke > 0f) { cs.setStrokingColor(c[0], c[1], c[2]); cs.setLineWidth(stroke) }
                    look = p.look.rgb to stroke
                }
                cs.setTextMatrix(frame.matrix(x, y + p.rise, p.pen.slant))
                if (codes == null) cs.showText(p.text) else cs.appendRawCommands("<$codes> Tj\n")
            }
        }

        cs.beginText()
        rows.forEachIndexed { n, row ->
            val y = block.firstBaseline - n * spacing
            val indent = if (n == 0) max(block.indent, 0f) else max(-block.indent, 0f)
            val spare = block.x1 - block.x0 - indent - row.width
            val gaps = row.words.drop(1).count { it.gap > 0f }
            val stretch = if (style.align == 3 && !row.last && gaps > 0 && spare > 0f && spare < row.width * 0.35f) spare / gaps else 0f
            var x = when (style.align) {
                1 -> (block.x0 + block.x1 - row.width) / 2
                2 -> block.x1 - row.width
                else -> block.x0 + indent
            }
            var waiting: Piece? = null
            var at = x
            for ((word, gap) in seen(row.words)) {
                if (gap > 0f) {
                    x += gap + stretch
                    // Written out, so that words drawn as one sign are told apart.
                    waiting = waiting?.let { if (it.pen is DrawnPen) Piece(it.text + " ", it.pen, it.look, it.rise) else it }
                }
                word.pieces.forEachIndexed { k, p ->
                    val w = waiting
                    val between = if (k > 0 || gap == 0f) "" else if (stretch == 0f && p.pen.can(" ") && abs(gap - p.space) < 0.01f) " " else null
                    if (w != null && between != null && w.joins(p)) {
                        waiting = Piece(w.text + between + p.text, p.pen, p.look, p.rise)
                    } else {
                        if (w != null) show(w, at, y)
                        waiting = p
                        at = x
                    }
                    x += p.width
                }
            }
            waiting?.let { show(it, at, y) }
        }
        cs.endText()
    }

    // --- fonts --------------------------------------------------------------------------------------

    /** What a font has to look like. */
    data class Look(val bold: Boolean, val italic: Boolean, val family: Int) {
        constructor(s: PdfTextStyle) : this(s.bold, s.italic, s.family)
    }

    /** Writes letters that belong together with a font: how much larger than the text it has to be, and its codes for them. */
    data class Signs(val font: PDFont, val unit: Float, val codes: String?)

    abstract class Pen(val heavy: Boolean, val slant: Float) {
        abstract fun can(text: String): Boolean
        /** The width of [text] at a size of 1. */
        abstract fun width(text: String): Float
        abstract fun signs(text: String): List<Signs>
        abstract val space: Float
    }

    /** Writes with a font: by letters, or by the [codes] a font of the file has for them. */
    private class FontPen(val font: PDFont, private val codes: FontCodes? = null, heavy: Boolean = false, slant: Float = 0f) : Pen(heavy, slant) {
        override val space by lazy { if (can(" ")) width(" ") else 0.25f }
        /** The letters of Type 3 fonts have a scale of their own. */
        private val unit = if (font is PDType3Font) 1f / (abs(font.fontMatrix.scaleY) * 1000f).coerceAtLeast(1e-6f) else 1f
        private val known = HashMap<String, Boolean>()

        override fun can(text: String): Boolean = known.getOrPut(text) { if (codes != null) codes.of(text) != null else shows(font, text) }

        override fun width(text: String): Float = runCatching {
            codes?.of(text)?.sumOf { (font.getDisplacement(it).x * unit).toDouble() }?.toFloat() ?: (font.getStringWidth(text) / 1000f)
        }.getOrDefault(text.length * 0.5f)

        override fun signs(text: String): List<Signs> =
            listOf(Signs(font, unit, codes?.of(text)?.joinToString("") { hex(it, if (codes.wide) 4 else 2) }))
    }

    /**
     * Writes words as Android draws them, for scripts whose letters have to be joined and for those no font file at hand
     * has: each word is one sign of a font made for them, so that it is still found and copied.
     */
    private class DrawnPen(private val doc: PDDocument, look: Look) : Pen(heavy = false, slant = if (look.italic) SLANT else 0f) {
        private val face: Typeface = when (look.family) {
            1 -> Typeface.create(Typeface.SERIF, if (look.bold) Typeface.BOLD else Typeface.NORMAL)
            2 -> Typeface.create(Typeface.MONOSPACE, if (look.bold) Typeface.BOLD else Typeface.NORMAL)
            else -> if (look.bold) MarkFonts.stamp else MarkFonts.text
        }
        private val paint = markPaint(face)
        private val needed = LinkedHashSet<String>()
        /** The words and their codes for each font; the first sign is a space, which tells readers how wide one is. */
        private val fonts by lazy { needed.chunked(200).map { some -> (listOf(" ") + some).let { it.withIndex().associate { (i, w) -> w to i + FIRST } to font(it) } } }

        override fun can(text: String) = true
        override fun width(text: String): Float = paint.measureText(text) / paint.textSize
        override val space by lazy { width(" ") }

        /** Says that [text] is going to be written; to be called for everything before the first [signs]. */
        fun need(text: String) { needed += text }

        override fun signs(text: String): List<Signs> =
            fonts.firstNotNullOf { (codes, font) -> codes[text.trimEnd()]?.let { listOf(Signs(font, 1f, hex(it, 2) + if (text.endsWith(' ')) hex(FIRST, 2) else "")) } }

        private fun font(words: List<String>): PDFont {
            val procs = COSDictionary()
            val names = COSArray().apply { add(COSInteger.get(FIRST.toLong())) }
            val widths = COSArray()
            var (left, bottom, right, top) = listOf(0f, 0f, 0f, 0f)
            words.forEachIndexed { i, word ->
                val contours = TextOutline.of(word, face, 1000f).contours
                val advance = width(word) * 1000f
                val xs = contours.flatMap { c -> c.filterIndexed { k, _ -> k % 2 == 0 } }.ifEmpty { listOf(0f) }
                val ys = contours.flatMap { c -> c.filterIndexed { k, _ -> k % 2 == 1 } }.ifEmpty { listOf(0f) }.map { -it }
                left = min(left, xs.min()); right = max(right, xs.max()); bottom = min(bottom, ys.min()); top = max(top, ys.max())
                val drawing = buildString {
                    append("${number(advance)} 0 ${number(xs.min())} ${number(ys.min())} ${number(xs.max())} ${number(ys.max())} d1\n")
                    for (c in contours) {
                        for (k in 0 until c.size - 1 step 2) append("${number(c[k])} ${number(-c[k + 1])} ${if (k == 0) 'm' else 'l'}\n")
                        append("h\n")
                    }
                    append("f\n")
                }
                val name = COSName.getPDFName(if (i == 0) "space" else "w$i")
                procs.setItem(name, stream(drawing))
                names.add(name)
                widths.add(COSFloat(advance))
            }
            val spelled = buildString {
                append("/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n")
                append("/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n")
                append("1 begincodespacerange\n<00> <FF>\nendcodespacerange\n")
                words.withIndex().chunked(100).forEach { some ->
                    append("${some.size} beginbfchar\n")
                    // Readers expect letters from left to right, as they are seen, and turn them round themselves.
                    for ((i, w) in some) append("<${hex(i + FIRST, 2)}> <${PdfWords.seen(w).map { hex(it.code, 4) }.joinToString("")}>\n")
                    append("endbfchar\n")
                }
                append("endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n")
            }
            return PDType3Font(COSDictionary().apply {
                setItem(COSName.TYPE, COSName.FONT)
                setItem(COSName.SUBTYPE, COSName.TYPE3)
                setItem(COSName.NAME, COSName.getPDFName(PdfWords.DRAWN))
                setItem(COSName.FONT_BBOX, PDRectangle(left, bottom, right - left, top - bottom))
                setItem(COSName.FONT_MATRIX, COSArray().apply { for (v in listOf(0.001f, 0f, 0f, 0.001f, 0f, 0f)) add(COSFloat(v)) })
                setItem(COSName.CHAR_PROCS, procs)
                setItem(COSName.ENCODING, COSDictionary().apply { setItem(COSName.TYPE, COSName.ENCODING); setItem(COSName.DIFFERENCES, names) })
                setInt(COSName.FIRST_CHAR, FIRST)
                setInt(COSName.LAST_CHAR, FIRST + words.size - 1)
                setItem(COSName.WIDTHS, widths)
                setItem(COSName.RESOURCES, COSDictionary())
                setItem(COSName.TO_UNICODE, stream(spelled))
            })
        }

        private fun stream(text: String): COSStream = doc.document.createCOSStream().apply { createOutputStream(COSName.FLATE_DECODE).use { it.write(text.toByteArray(Charsets.US_ASCII)) } }

        private fun number(v: Float) = v.roundToInt().toString()

        private companion object {
            /** The code of the first sign: that of a space. */
            const val FIRST = 32
        }
    }

    private val own = IdentityHashMap<PDFont, HashMap<Pair<Boolean, Float>, List<Pen>>>()

    /** A pen for [p] with the font it was written with, unless its look was changed or letters are missing. */
    private fun own(p: Part): Pen? {
        if (p.shaped) return null
        val g = p.glyph ?: return null
        val font = g.font ?: return null
        if (Look(p.look) != Look(g.look)) return null
        val pens = own.getOrPut(font) { HashMap() }.getOrPut(g.heavy to g.slant) {
            // By its codes first: many embedded fonts do not say which letters they have.
            val codes = if (font.isEmbedded || font is PDType3Font) FontCodes(font) else null
            listOfNotNull(codes?.let { FontPen(font, it, g.heavy, g.slant) }, if (font is PDType3Font) null else FontPen(font, null, g.heavy, g.slant))
        }
        return pens.firstOrNull { it.can(p.text) }
    }

    /** The letters a font of the file has codes for; such fonts often hold just the letters that were used. */
    private class FontCodes(private val font: PDFont) {
        val wide = font is PDType0Font
        private val drawn = HashMap<Int, Boolean>()

        private val codes: Map<String, Int> by lazy {
            val out = HashMap<String, Int>()
            // Codes of other maps are not all two bytes long.
            if (font is PDType0Font && font.cMap?.name?.startsWith("Identity") != true) return@lazy out
            val map = (font.cosObject.getDictionaryObject(COSName.TO_UNICODE) as? COSStream)?.let { s -> runCatching { s.createInputStream().use { CMapParser().parse(it) } }.getOrNull() }
            for (code in 0..if (wide) 0xFFFF else 0xFF) {
                val text = map?.toUnicode(code) ?: if (wide) null else runCatching { font.toUnicode(code) }.getOrNull()
                if (!text.isNullOrEmpty()) out.putIfAbsent(if (text == "\u00A0") " " else text, code)
            }
            out
        }

        /** The codes that write [text], or null when letters are missing. */
        fun of(text: String): List<Int>? {
            val out = ArrayList<Int>(text.length)
            var i = 0
            while (i < text.length) {
                val (code, length) = (minOf(3, text.length - i) downTo 1).firstNotNullOfOrNull { n -> codes[text.substring(i, i + n)]?.takeIf { text[i] == ' ' || visible(it) }?.let { it to n } } ?: return null
                out += code
                i += length
            }
            return out
        }

        private fun visible(code: Int): Boolean = drawn.getOrPut(code) {
            runCatching {
                when (font) {
                    is PDType3Font -> font.getCharProc(code) != null
                    is PDVectorFont -> !font.getPath(code).isEmpty
                    is PDSimpleFont -> font.encoding.getName(code).let { font.hasGlyph(it) && !font.getPath(it).isEmpty }
                    else -> false
                }
            }.getOrDefault(false)
        }
    }

    /** Finds fonts for text that cannot be written with the ones of the page. Each of them gets into the file only once. */
    class Fonts(private val doc: PDDocument) {
        private val loaded = HashMap<String, PDFont?>()
        private val drawn = HashMap<Pair<Look, String>, Pen>()

        private fun once(name: String, load: () -> PDFont?): PDFont? {
            if (name !in loaded) loaded[name] = runCatching(load).getOrNull()
            return loaded[name]
        }

        /** For words whose letters are all in [text], when no font has them. */
        fun drawn(look: Look, text: String): Pen = drawn.getOrPut(look to text) { DrawnPen(doc, look) }

        /** The font most like [look] that has all letters of [text], or null when there is none. */
        fun like(look: Look, text: String): Pen? {
            // Standard fonts (Helvetica, Times, Courier) for text they can encode.
            val std = standard(look)
            if (shows(std, text)) return FontPen(std)
            fun first(vararg names: String): PDFont? = names.firstNotNullOfOrNull { n ->
                once(n) { File("/system/fonts", n).takeIf { it.exists() }?.let { PDType0Font.load(doc, it) } }
            }?.takeIf { shows(it, text) }
            val bold = look.bold
            val italic = look.italic
            when (look.family) {
                1 -> first(if (bold && italic) "NotoSerif-BoldItalic.ttf" else if (bold) "NotoSerif-Bold.ttf" else if (italic) "NotoSerif-Italic.ttf" else "NotoSerif-Regular.ttf")
                    ?.let { return FontPen(it) }
                2 -> first("DroidSansMono.ttf", "CutiveMono.ttf")?.let { return FontPen(it, heavy = bold, slant = if (italic) SLANT else 0f) }
                else -> {
                    if (bold && italic) first("Roboto-BoldItalic.ttf", "SourceSansPro-BoldItalic.ttf")?.let { return FontPen(it) }
                    if (bold) first("Roboto-Bold.ttf", "SourceSansPro-Bold.ttf", "NotoSans-Bold.ttf")?.let { return FontPen(it, slant = if (italic) SLANT else 0f) }
                    if (italic) first("Roboto-Italic.ttf", "SourceSansPro-Italic.ttf", "NotoSans-Italic.ttf")?.let { return FontPen(it, heavy = bold) }
                    first("Roboto-Regular.ttf", "NotoSans-Regular.ttf", "DroidSans.ttf")?.let { return FontPen(it, heavy = bold, slant = if (italic) SLANT else 0f) }
                }
            }
            val any = once("") { PdfTools.loadFont(doc) }
            if (any != null && shows(any, text)) return FontPen(any, heavy = bold, slant = if (italic) SLANT else 0f)
            PdfText.bundledFont?.let { open ->
                once(if (bold) "own bold" else "own") { open(bold).use { PDType0Font.load(doc, it) } }?.takeIf { shows(it, text) }?.let { return FontPen(it, slant = if (italic) SLANT else 0f) }
            }
            return null
        }

        private fun standard(l: Look): PDFont = when (l.family) {
            1 -> if (l.bold && l.italic) PDType1Font.TIMES_BOLD_ITALIC else if (l.bold) PDType1Font.TIMES_BOLD else if (l.italic) PDType1Font.TIMES_ITALIC else PDType1Font.TIMES_ROMAN
            2 -> if (l.bold && l.italic) PDType1Font.COURIER_BOLD_OBLIQUE else if (l.bold) PDType1Font.COURIER_BOLD else if (l.italic) PDType1Font.COURIER_OBLIQUE else PDType1Font.COURIER
            else -> if (l.bold && l.italic) PDType1Font.HELVETICA_BOLD_OBLIQUE else if (l.bold) PDType1Font.HELVETICA_BOLD else if (l.italic) PDType1Font.HELVETICA_OBLIQUE else PDType1Font.HELVETICA
        }
    }

    // --- taking glyphs out of the content stream --------------------------------------------------

    /** Glyphs to remove from one string of a text operator, with the width each one advanced the text by. */
    private class Removal(val element: Int, val start: Int, val end: Int, val adjust: Float)

    /**
     * Walks the page like a renderer and records which glyphs belong to a paragraph: by operator, string element and
     * bytes. An operator is known by its place in the page's content; for one in a form drawn on the page, by the place
     * the form is drawn at and its own place in it. Without [glyphs] everything in the lines of [block] is taken.
     */
    private class GlyphRemover(private val frame: TextFrame, private val block: PdfTextBlock, glyphs: List<TextGlyph>?) : PDFStreamEngine() {
        val removals = HashMap<List<Int>, MutableList<Removal>>()
        var needsCover = false
        private val places = glyphs?.mapTo(HashSet()) { key((it.x * GRID).roundToInt(), (it.baseline * GRID).roundToInt()) }
        private var at = listOf(-1)
        /** Operators like T*, ' and " run other operators themselves; only the ones in the stream count. */
        private var nested = 0
        /** Inside the drawing of a letter. */
        private var letter = 0
        private var inArray = false
        private var element = -1
        private var bytes: ByteArray? = null
        private var cursor = 0

        init {
            listOf(
                BeginText(), EndText(), MoveText(), MoveTextSetLeading(), NextLine(), SetCharSpacing(), SetFontAndSize(),
                SetTextHorizontalScaling(), SetTextLeading(), SetTextRenderingMode(), SetTextRise(), SetWordSpacing(),
                ShowText(), ShowTextAdjusted(), ShowTextLine(), ShowTextLineAndSpace(), SetMatrix(), Concatenate(),
                Save(), Restore(), SetGraphicsStateParameters(), DrawObject(),
            ).forEach { addOperator(it) }
        }

        private fun key(x: Int, y: Int): Long = (x.toLong() shl 32) xor (y.toLong() and 0xFFFFFFFFL)

        /** Whether the glyph drawn with [m] is part of the paragraph. */
        private fun ours(m: Matrix, unicode: String?): Boolean {
            if (TextFrame.angleOf(m) != frame.angle) return false
            val x = frame.x(m.translateX, m.translateY)
            val y = frame.y(m.translateX, m.translateY)
            if (places != null) {
                val gx = (x * GRID).roundToInt()
                val gy = (y * GRID).roundToInt()
                for (dx in -1..1) for (dy in -1..1) if (key(gx + dx, gy + dy) in places) return true
                // Glyphs nobody can tell the letter of go with the ones around them.
                if (!unicode.isNullOrEmpty()) return false
            }
            val near = block.style.sizePt * 0.3f
            val last = block.firstBaseline - (block.lineCount - 1) * block.lineSpacing
            return x >= block.x0 - near && x < block.x1 && y >= last - near && y <= block.firstBaseline + near
        }

        override fun processOperator(operator: Operator, operands: MutableList<COSBase>) {
            if (nested == 0 && letter == 0) at = at.dropLast(1) + (at.last() + 1)
            nested++
            try { super.processOperator(operator, operands) } finally { nested-- }
        }

        override fun showForm(form: PDFormXObject) {
            val outside = at
            val level = nested
            at = at + -1
            nested = 0
            try { super.showForm(form) } finally { at = outside; nested = level }
        }

        override fun processType3Stream(charProc: PDType3CharProc, textRenderingMatrix: Matrix) {
            letter++
            try { super.processType3Stream(charProc, textRenderingMatrix) } finally { letter-- }
        }

        override fun showTextStrings(array: COSArray) {
            if (letter > 0) return super.showTextStrings(array)
            inArray = true
            element = -1
            try { super.showTextStrings(array) } finally { inArray = false }
        }

        override fun showText(string: ByteArray) {
            if (letter == 0) {
                element = if (inArray) element + 1 else -1
                bytes = string
                cursor = 0
            }
            super.showText(string)
        }

        override fun showGlyph(textRenderingMatrix: Matrix, font: PDFont, code: Int, displacement: Vector) {
            if (letter == 0) {
                val b = bytes
                val start = cursor
                if (b != null) cursor += codeLength(font, b, cursor)
                if (ours(textRenderingMatrix, runCatching { font.toUnicode(code) }.getOrNull())) {
                    val ts = graphicsState.textState
                    val fontSize = ts.fontSize.takeIf { it != 0f } ?: 1f
                    val wordSpace = if (code == 32 && cursor - start == 1) ts.wordSpacing else 0f
                    val adjust = displacement.x * 1000f + (ts.characterSpacing + wordSpace) * 1000f / fontSize
                    if (b != null && cursor > start) {
                        removals.getOrPut(at) { ArrayList() } += Removal(element, start, cursor, adjust)
                    } else needsCover = true
                    // Invisible text (OCR over a scanned image) sits over pixels that would still show.
                    if (ts.renderingMode == RenderingMode.NEITHER) needsCover = true
                }
            }
            super.showGlyph(textRenderingMatrix, font, code, displacement)
        }

        private fun codeLength(font: PDFont, b: ByteArray, at: Int): Int {
            if (at >= b.size) return 0
            val input = ByteArrayInputStream(b, at, b.size - at)
            val before = input.available()
            runCatching { font.readCode(input) }.onFailure { return 1 }
            return (before - input.available()).coerceAtLeast(1)
        }
    }

    /** Writes the page's content again with the recorded glyphs replaced by equal spacing. */
    private fun rewrite(removals: Map<List<Int>, List<Removal>>) {
        val stream = PDStream(doc)
        stream.createOutputStream(COSName.FLATE_DECODE).use { ContentStreamWriter(it).writeTokens(without(removals, page, page.resources, emptyList())) }
        page.setContents(stream)
    }

    /**
     * What is drawn by [content], which is [inside] of the page, without the glyphs in [removals]. A form some of them are
     * in may be drawn elsewhere too, so a copy of it takes its place; that is added to [resources].
     */
    private fun without(removals: Map<List<Int>, List<Removal>>, content: PDContentStream, resources: PDResources, inside: List<Int>): List<Any> {
        val parser = PDFStreamParser(content)
        parser.parse()
        val out = ArrayList<Any>(parser.tokens.size + 16)
        var place = -1
        var operandStart = 0
        for (token in parser.tokens) {
            if (token !is Operator) {
                out.add(token)
                continue
            }
            place++
            val at = inside + place
            val operands = out.subList(operandStart, out.size)
            val list = removals[at]
            val string = operands.lastOrNull() as? COSString
            when {
                token.name == "Do" && removals.keys.any { it.size > at.size && it.subList(0, at.size) == at } -> {
                    val form = (operands.lastOrNull() as? COSName)?.let { resources.getXObject(it) } as? PDFormXObject
                    if (form != null) {
                        val copy = doc.document.createCOSStream()
                        for ((k, v) in form.cosObject.entrySet()) if (k !in ENCODED) copy.setItem(k, v)
                        val own = form.resources ?: resources
                        copy.createOutputStream(COSName.FLATE_DECODE).use { ContentStreamWriter(it).writeTokens(without(removals, form, own, at)) }
                        operands[operands.size - 1] = resources.add(PDFormXObject(copy))
                    }
                    out.add(token)
                }
                list == null -> out.add(token)
                token.name == "Tj" && string != null -> {
                    operands[operands.size - 1] = adjusted(COSArray().apply { add(string) }, list, single = true)
                    out.add(Operator.getOperator("TJ"))
                }
                token.name == "TJ" -> {
                    val a = operands.lastOrNull() as? COSArray
                    if (a != null) operands[operands.size - 1] = adjusted(a, list, single = false)
                    out.add(token)
                }
                token.name == "'" && string != null -> {
                    operands.clear()
                    out.add(Operator.getOperator("T*"))
                    out.add(adjusted(COSArray().apply { add(string) }, list, single = true))
                    out.add(Operator.getOperator("TJ"))
                }
                token.name == "\"" && string != null && operands.size >= 3 -> {
                    val aw = operands[operands.size - 3]
                    val ac = operands[operands.size - 2]
                    operands.clear()
                    out.add(aw); out.add(Operator.getOperator("Tw"))
                    out.add(ac); out.add(Operator.getOperator("Tc"))
                    out.add(Operator.getOperator("T*"))
                    out.add(adjusted(COSArray().apply { add(string) }, list, single = true))
                    out.add(Operator.getOperator("TJ"))
                }
                else -> out.add(token)
            }
            operandStart = out.size
        }
        return out
    }

    /** [array] with the removed byte ranges of its strings turned into spacing. [single] means a lone Tj string. */
    private fun adjusted(array: COSArray, list: List<Removal>, single: Boolean): COSArray {
        val result = COSArray()
        var stringIndex = -1
        for (i in 0 until array.size()) {
            val item = array.getObject(i)
            if (item !is COSString) {
                if (item is COSNumber) result.add(item) else result.add(array.get(i))
                continue
            }
            stringIndex++
            val mine = list.filter { if (single) it.element == -1 else it.element == stringIndex }.sortedBy { it.start }
            if (mine.isEmpty()) {
                result.add(item)
                continue
            }
            val b = item.bytes
            var pos = 0
            var pending = 0f
            for (r in mine) {
                if (r.start > pos) {
                    if (pending != 0f) { result.add(COSFloat(-pending)); pending = 0f }
                    result.add(COSString(b.copyOfRange(pos, r.start)))
                }
                pending += r.adjust
                pos = maxOf(pos, r.end)
            }
            if (pending != 0f) result.add(COSFloat(-pending))
            if (pos < b.size) result.add(COSString(b.copyOfRange(pos, b.size)))
        }
        return result
    }

    companion object {
        /**
         * Writes [text] on one line of a page in any script. [x] and [y] say where its baseline is, in the coordinates of
         * the page: the middle, the start or the end of it, as [style] is aligned. It is turned by [angle] degrees against
         * the clock.
         */
        fun line(doc: PDDocument, cs: PDPageContentStream, fonts: Fonts, text: String, style: PdfTextStyle, x: Float, y: Float, angle: Int) {
            val turned = (angle % 360 + 360) % 360
            val frame = TextFrame(turned)
            val (along, up) = frame.x(x, y) to frame.y(x, y)
            val place = PdfTextBlock(
                page = -1, index = 0, text = "", x0 = along, y0 = up, x1 = along, y1 = up, firstBaseline = up, lineSpacing = 0f, lineCount = 1,
                style = style, fontName = "", left = 0f, top = 0f, right = 0f, bottom = 0f, angle = turned, room = Float.MAX_VALUE,
            )
            PdfTextWriter(doc, place, null, fonts).add(cs, text.replace(Regex("\\s+"), " ").trim())
        }

        private const val SLANT = 0.2f
        /** Places of glyphs are compared in steps of a quarter of a point. */
        private const val GRID = 4f

        /** What a stream says about how its bytes are packed. */
        private val ENCODED = setOf(COSName.LENGTH, COSName.FILTER, COSName.DECODE_PARMS, COSName.F, COSName.getPDFName("DL"))

        private fun hex(v: Int, digits: Int): String = Integer.toHexString(v).uppercase(Locale.ROOT).padStart(digits, '0')

        /** True when [font] has a real glyph for every character of [text]. */
        private fun shows(font: PDFont, text: String): Boolean {
            if (font is PDType3Font) return false
            val bytes = runCatching { font.encode(text) }.getOrNull() ?: return false
            // What is not in the file, such as the standard fonts, the viewer has.
            if (!font.isEmbedded) return font !is PDType0Font
            return PdfText.hasGlyphs(font, bytes)
        }
    }
}
