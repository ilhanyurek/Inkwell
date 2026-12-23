package com.office.app.ui.pdf

import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingColor
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingColorN
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingColorSpace
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingDeviceCMYKColor
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingDeviceGrayColor
import com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingDeviceRGBColor
import com.tom_roush.pdfbox.contentstream.operator.text.SetTextRenderingMode
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDTrueTypeFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType3Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.text.Normalizer
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** How a paragraph's text is drawn. */
data class PdfTextStyle(
    val sizePt: Float,
    val bold: Boolean,
    val italic: Boolean,
    /** RGB without alpha. */
    val rgb: Int,
    /** 0 left, 1 centre, 2 right, 3 both sides. */
    val align: Int,
    /** 0 sans serif, 1 serif, 2 monospace. */
    val family: Int,
)

/** Letters of a paragraph that follow each other and look alike. */
data class PdfTextRun(val length: Int, val style: PdfTextStyle)

/**
 * A paragraph of text on a page, found from the positions of its glyphs. Coordinates without a prefix are PDF
 * user space (points, y up) with the page turned by [angle] so that the text is upright; [left]..[bottom] is the same
 * box normalised like [PagePoint] for drawing on screen.
 */
data class PdfTextBlock(
    val page: Int,
    val index: Int,
    /** The lines as running text; a line that was ended on purpose ends with a line break. */
    val text: String,
    val x0: Float,
    val y0: Float,
    val x1: Float,
    val y1: Float,
    val firstBaseline: Float,
    val lineSpacing: Float,
    val lineCount: Int,
    /** How most of the text looks. */
    val style: PdfTextStyle,
    val fontName: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    /** Which way the text runs in the file, in degrees against the clock. */
    val angle: Int = 0,
    /** How far the text is turned with the clock on the page as it is shown, and where its own top left corner is. */
    val turn: Int = 0,
    val corner: PagePoint = PagePoint(left, top),
    /** How wide the text may become, in points. */
    val room: Float = x1 - x0,
    /** How much further right the first line starts than the others, in points. */
    val indent: Float = 0f,
    val runs: List<PdfTextRun> = emptyList(),
    /** For each letter how far right its middle is from the box's own left side, and its line below the top; in points. */
    val spots: List<PagePoint> = emptyList(),
) {
    operator fun contains(p: PagePoint) = p.x in left..right && p.y in top..bottom

    /**
     * Where in the text a tap [along] and [down] from the box's own top left corner landed, in points: the nearer end of
     * the word there, since fingers seldom hit the place between two letters.
     */
    fun cursorAt(along: Float, down: Float): Int {
        val baseline = spots.minByOrNull { abs(it.y - style.sizePt * 0.35f - down) }?.y ?: return text.length
        val near = spots.indices.filter { abs(spots[it].y - baseline) < style.sizePt * 0.3f }.minByOrNull { abs(spots[it].x - along) } ?: return text.length
        val after = if (PdfWords.isRtl(text[near])) along < spots[near].x else along > spots[near].x
        val at = if (after && text[near] != '\n') near + 1 else near
        if (isWide(text[near])) return at
        val from = text.substring(0, at).indexOfLast { it.isWhitespace() } + 1
        val to = text.indexOfAny(charArrayOf(' ', '\n'), at).let { if (it < 0) text.length else it }
        return if (at - from < to - at) from else to
    }

    /** For each letter of the text the place of itself, to be kept up to date by [follow]. */
    fun origins(): IntArray = IntArray(text.length) { it }

    /**
     * How each letter looks that came from the letters at [origins], after the changes made to the whole paragraph
     * that lead from its own style to [to].
     */
    fun looks(origins: IntArray, to: PdfTextStyle): List<PdfTextStyle> {
        val old = runs.flatMap { r -> List(r.length) { r.style } }
        return origins.map { changed(old.getOrElse(it) { style }, to) }
    }

    private fun changed(look: PdfTextStyle, to: PdfTextStyle) = PdfTextStyle(
        sizePt = if (style.sizePt > 0f) look.sizePt * to.sizePt / style.sizePt else to.sizePt,
        bold = if (to.bold == style.bold) look.bold else to.bold,
        italic = if (to.italic == style.italic) look.italic else to.italic,
        rgb = if (to.rgb == style.rgb) look.rgb else to.rgb,
        align = to.align,
        family = if (to.family == style.family) look.family else to.family,
    )

    companion object {
        /**
         * For each letter of [after] the letter of the first text it comes from, when [origins] says that for [before].
         * New letters look like the ones they replace, or like the one in front of them.
         */
        fun follow(before: String, after: String, origins: IntArray): IntArray {
            if (before == after) return origins
            val most = min(before.length, after.length)
            var head = 0
            while (head < most && before[head] == after[head]) head++
            var tail = 0
            while (tail < most - head && before[before.length - 1 - tail] == after[after.length - 1 - tail]) tail++
            val beside = if (before.length - tail > head) head else if (head > 0) head - 1 else 0
            return IntArray(after.length) { i ->
                val at = if (i < head) i else if (i >= after.length - tail) before.length - (after.length - i) else beside
                origins.getOrElse(at) { 0 }
            }
        }
    }
}

/** Chinese, Japanese and the like, whose words are not set apart by spaces. */
private fun isWide(c: Char): Boolean = c.code in 0x2E80..0x9FFF || c.code in 0xF900..0xFAFF || c.code in 0xFF00..0xFFEF

/** The page turned so that text running at [angle] degrees, from 0 up to 360, is upright. */
internal class TextFrame(val angle: Int) {
    private val cos = when (angle) { 0 -> 1f; 180 -> -1f; 90, 270 -> 0f; else -> cos(Math.toRadians(angle.toDouble())).toFloat() }
    private val sin = when (angle) { 90 -> 1f; 270 -> -1f; 0, 180 -> 0f; else -> sin(Math.toRadians(angle.toDouble())).toFloat() }

    fun x(px: Float, py: Float) = px * cos + py * sin
    fun y(px: Float, py: Float) = -px * sin + py * cos

    /** A point of the turned page in the coordinates of the page. */
    fun back(x: Float, y: Float): Pair<Float, Float> = (x * cos - y * sin) to (x * sin + y * cos)

    /** Leads from text that starts at the origin to the place [x], [y]; [slant] leans it to the right. */
    fun matrix(x: Float, y: Float, slant: Float = 0f): Matrix =
        back(x, y).let { (e, f) -> Matrix(cos, sin, slant * cos - sin, slant * sin + cos, e, f) }

    companion object {
        /** The direction of text drawn with [m], or null when it is mirrored or runs at another angle than the page. */
        fun angleOf(m: Matrix): Int? {
            if (m.scaleX * m.scaleY - m.shearX * m.shearY <= 0f) return null
            val degrees = Math.toDegrees(atan2(m.shearY, m.scaleX).toDouble())
            val quarters = (degrees / 90).roundToInt()
            return if (abs(degrees - quarters * 90) > 2) null else (quarters + 4) % 4 * 90
        }
    }
}

/** One glyph on the page, in the coordinates of a [TextFrame]. */
internal class TextGlyph(
    val text: String,
    val angle: Int,
    val x: Float,
    val baseline: Float,
    val width: Float,
    val size: Float,
    val font: PDFont?,
    val look: PdfTextStyle,
    /** Drawn with an outline around it to look bold, and how far it leans to look italic. */
    val heavy: Boolean = false,
    val slant: Float = 0f,
)

/** A paragraph with the glyphs that make it up. */
internal class TextParagraph(
    val block: PdfTextBlock,
    val glyphs: List<TextGlyph>,
    /** The glyph behind each letter of the text; null for a space that is only a gap. */
    val letters: List<TextGlyph?>,
    /** How far each letter is raised above the line it is in. */
    val rises: List<Float>,
)

/**
 * Edits the text of a PDF in place: finds paragraphs, removes their glyphs from the page's content (so the
 * old words are really gone, not just covered) and draws the new text at the same spot.
 */
object PdfText {

    /** The app's own typeface (regular or bold), used when no system font can show the new text. */
    @Volatile var bundledFont: ((bold: Boolean) -> java.io.InputStream)? = null

    suspend fun blocks(file: File, pageIndex: Int): List<PdfTextBlock> = withContext(Dispatchers.IO) {
        PdfTools.load(file).use { doc -> blocks(doc, pageIndex) }
    }

    /** The paragraphs of one page, top to bottom; those that are not upright on the page come last. */
    fun blocks(doc: PDDocument, pageIndex: Int): List<PdfTextBlock> = find(doc, pageIndex).map { it.block }

    /**
     * Replaces [block]'s text by [newText] drawn with [style]. [origins] tells which letter each new one comes from, so
     * that what was bold or coloured in the paragraph stays so. [background] is the page colour around the block, used
     * only where old glyphs cannot be taken out (they are then covered).
     */
    suspend fun replace(file: File, block: PdfTextBlock, newText: String, style: PdfTextStyle, background: Int, origins: IntArray? = null) =
        PdfTools.edit(file) { doc -> replace(doc, block, newText, style, background, origins) }

    fun replace(doc: PDDocument, block: PdfTextBlock, newText: String, style: PdfTextStyle, background: Int, origins: IntArray? = null) {
        val all = find(doc, block.page)
        val paragraph = all.getOrNull(block.index)?.takeIf { it.block.text == block.text }
            ?: all.firstOrNull { it.block.text == block.text && it.block.angle == block.angle && abs(it.block.x0 - block.x0) < 1f && abs(it.block.y0 - block.y0) < 1f }
        val from = origins?.takeIf { it.size == newText.length } ?: PdfTextBlock.follow(block.text, newText, block.origins())
        PdfTextWriter(doc, block, paragraph).replace(newText, from, style, background)
    }

    // --- finding paragraphs ---------------------------------------------------------------------

    private class Line(val glyphs: MutableList<TextGlyph>) {
        /** The pieces of text that lie side by side in the row the line is in, itself among them. */
        var row = listOf(this)
        /** The sign or number of a list stands in front of it. */
        var item = false
        private val seen by lazy { glyphs.filter { it.text.isNotBlank() }.ifEmpty { glyphs } }
        /** Where most of the glyphs stand; a few may be raised a little. */
        val baseline by lazy { seen.groupBy { (it.baseline * 10).roundToInt() }.maxByOrNull { it.value.size }!!.value.first().baseline }
        val size by lazy { seen.maxOf { it.size } }
        val x0 by lazy { seen.minOf { it.x } }
        val x1 by lazy { seen.maxOf { it.x + it.width } }
        val bold by lazy { seen.all { it.look.bold } }
        val startsBold get() = seen.first().look.bold
        val endsBold get() = seen.last().look.bold

        private val read: Pair<String, List<TextGlyph?>> by lazy { read() }
        val text get() = read.first
        val letters get() = read.second
        val rtl by lazy { text.count(PdfWords::isRtl) * 2 > text.count { it.isLetter() } }
        val numeric by lazy { text.any { it.isDigit() } && text.none { it.isLetter() } }

        /** How wide the first word is, or the first sign of a script that is written without spaces. */
        val firstWord: Float get() {
            if (isWide(text.first())) return size
            val end = letters.indexOfFirst { it == null || it.text.isBlank() }
            return (if (end < 0) x1 else letters.take(end).filterNotNull().maxOfOrNull { it.x + it.width } ?: x1) - x0
        }

        private fun read(): Pair<String, List<TextGlyph?>> {
            val sb = StringBuilder()
            val from = ArrayList<TextGlyph?>()
            var last: TextGlyph? = null
            for (g in glyphs.sortedBy { it.x }) {
                val p = last
                // The same letter twice in nearly the same place is there to look bold.
                if (p != null && g.text == p.text && abs(g.x - p.x) < g.width * 0.3f) continue
                if (p != null && g.text.isNotBlank() && !sb.endsWith(" ") && g.x - (p.x + p.width) > g.size * 0.18f) {
                    sb.append(' ')
                    from += null
                }
                for (c in PdfWords.seen(plain(g.text), g.font)) {
                    if (!c.isWhitespace() && !c.isISOControl()) {
                        sb.append(c)
                        from += g
                    } else if (sb.isNotEmpty() && !sb.endsWith(" ")) {
                        sb.append(' ')
                        from += g
                    }
                }
                last = g
            }
            while (sb.endsWith(" ")) {
                sb.setLength(sb.length - 1)
                from.removeAt(from.lastIndex)
            }
            val text = sb.toString()
            // Glyphs lie from left to right, whichever way the script runs.
            if (text.none(PdfWords::isRtl)) return text to from
            val spelled = PdfWords.readable(text)
            return spelled to if (spelled.length == from.size) from.asReversed().toList() else List(spelled.length) { seen.first() }
        }
    }

    /** Ligatures as single letters, and hyphens and spaces of all kinds as the plain ones. */
    private fun plain(s: String): String = when {
        s.any { it in '\uFB00'..'\uFB06' } -> Normalizer.normalize(s, Normalizer.Form.NFKC)
        s == "\u00AD" || s == "\u2010" || s == "\u2011" -> "-"
        else -> s
    }

    private val BULLET = Regex("^[\\u2022\\u25AA\\u25AB\\u25A0\\u25A1\\u25CB\\u25CF\\u25E6\\u2023\\u2043\\u2219\\u27A2\\u2713\\u2714\\uE000-\\uF8FF]")
    private val MARKER = Regex("^([-\u2013\u2014*\u00B7]|\\(?[0-9]{1,3}[.)]|\\(?[A-Za-z][.)])(\\s|$)")

    internal fun find(doc: PDDocument, pageIndex: Int): List<TextParagraph> {
        val page = doc.getPage(pageIndex)
        val rotation = ((page.rotation % 360) + 360) % 360
        val found = ArrayList<TextParagraph>()
        glyphs(doc, page, pageIndex).groupBy { it.angle }.toSortedMap(compareBy { (rotation - it + 360) % 360 }).forEach { (angle, glyphs) ->
            val frame = TextFrame(angle)
            val lines = lines(glyphs)
            for (group in paragraphs(lines)) found += paragraph(page, pageIndex, found.size, frame, (rotation - angle + 360) % 360, group, lines)
        }
        return found
    }

    private fun glyphs(doc: PDDocument, page: PDPage, pageIndex: Int): List<TextGlyph> {
        val crop = page.cropBox
        val out = ArrayList<TextGlyph>()
        val fonts = IdentityHashMap<PDFont, Triple<Boolean, Boolean, Int>>()
        val stripper = object : PDFTextStripper() {
            init {
                // The text stripper does not follow colours by itself.
                addOperator(SetNonStrokingColor())
                addOperator(SetNonStrokingColorN())
                addOperator(SetNonStrokingColorSpace())
                addOperator(SetNonStrokingDeviceGrayColor())
                addOperator(SetNonStrokingDeviceRGBColor())
                addOperator(SetNonStrokingDeviceCMYKColor())
                addOperator(SetTextRenderingMode())
            }

            override fun processTextPosition(text: TextPosition) {
                val m = text.textMatrix
                val angle = TextFrame.angleOf(m) ?: return
                val font = text.font
                if (font.isVertical) return
                val (bold, italic, family) = fonts.getOrPut(font) { Triple(isBold(font), isItalic(font), family(font.name.orEmpty())) }
                val rgb = runCatching { graphicsState.nonStrokingColor.toRGB() }.getOrDefault(0) and 0xFFFFFF
                // With everything that enlarges the text; the letters of Type 3 fonts have a scale of their own.
                val own = if (font is PDType3Font) abs(font.fontMatrix.scaleY) * 1000f else 1f
                val size = (((abs(m.scalingFactorY) * own * 20).roundToInt()) / 20f).takeIf { it > 0f } ?: 1f
                val slant = (if (angle % 180 == 0) m.shearX / m.scaleY else -m.scaleY / m.shearX).takeIf { abs(it) > 0.1f } ?: 0f
                val outlined = graphicsState.textState.renderingMode == RenderingMode.FILL_STROKE
                val x = m.translateX + crop.lowerLeftX
                val y = m.translateY + crop.lowerLeftY
                val frame = TextFrame(angle)
                out += TextGlyph(
                    text.unicode, angle, frame.x(x, y), frame.y(x, y), text.widthDirAdj.coerceAtLeast(0f), size, font,
                    PdfTextStyle(size, bold || outlined, italic || slant != 0f, rgb, 0, family), outlined, slant,
                )
            }
        }
        stripper.startPage = pageIndex + 1
        stripper.endPage = pageIndex + 1
        runCatching { stripper.getText(doc) }
        return out
    }

    /** Glyphs on the same baseline, split where a wide gap separates columns. */
    private fun lines(glyphs: List<TextGlyph>): List<Line> {
        val rows = ArrayList<MutableList<TextGlyph>>()
        for (g in glyphs.sortedWith(compareByDescending<TextGlyph> { it.baseline }.thenBy { it.x })) {
            val row = rows.lastOrNull()
            if (row != null && abs(row.first().baseline - g.baseline) <= max(row.first().size, g.size) * 0.3f) row += g else rows += mutableListOf(g)
        }
        raised(rows)
        return rows.flatMap { row ->
            row.sortBy { it.x }
            val pieces = ArrayList<Line>()
            var current = Line(ArrayList())
            var end = Float.NaN
            for (g in row) {
                // Spaces do not fill a gap; they only make it.
                if (!end.isNaN() && g.text.isNotBlank()) {
                    val gap = g.x - end
                    val size = max(current.glyphs.last().size, g.size)
                    // The sign in front of a list item stands by itself when the text is set off from it.
                    val sign = gap > size * 0.45f && current.glyphs.size <= 8 && isSign(Line(current.glyphs).text)
                    if (gap > size * 3f || sign) {
                        pieces += current
                        current = Line(ArrayList()).apply { item = sign }
                    }
                }
                current.glyphs += g
                if (g.text.isNotBlank()) end = max(if (end.isNaN() || current.glyphs.size == 1) g.x else end, g.x + g.width)
            }
            pieces += current
            val texts = pieces.filter { it.text.isNotBlank() }
            texts.filterNot { isSign(it.text) }.let { row -> row.forEach { it.row = row } }
            texts
        }
    }

    /** Moves small raised or lowered signs, such as those of footnotes, to the line whose text they stand beside. */
    private fun raised(rows: MutableList<MutableList<TextGlyph>>) {
        for (i in rows.indices.reversed()) {
            val small = rows[i]
            if (small.size > 60) continue
            val near = listOfNotNull(rows.getOrNull(i + 1), rows.getOrNull(i - 1)).filter { it.isNotEmpty() }
            val moved = small.filter { g ->
                val row = near.firstOrNull { r ->
                    r.any { o ->
                        val up = g.baseline - o.baseline
                        g.size <= o.size * 0.8f && up < o.size * 0.65f && up > -o.size * 0.35f && o.text.isNotBlank() &&
                            g.x > o.x - o.size * 0.3f && g.x - (o.x + o.width) < o.size * 0.6f
                    }
                }
                if (row != null) row += g
                row != null
            }
            small.removeAll(moved.toSet())
        }
        rows.removeAll { it.isEmpty() }
    }

    /** Whether [text] is just the sign or number in front of a list item. */
    private fun isSign(text: String) = text.length <= 5 && (BULLET.matches(text) || MARKER.matches(text))

    /**
     * Lines that belong together: a line joins the paragraph just above it (same column) when it is close below it,
     * of a similar size, and overlaps it sideways. Bold headings, list items and the cells of tables stay apart.
     */
    private fun paragraphs(lines: List<Line>): List<List<Line>> {
        val groups = ArrayList<MutableList<Line>>()
        for (line in lines) {
            val target = groups.lastOrNull { g ->
                val prev = g.last()
                val drop = prev.baseline - line.baseline
                drop >= prev.size * 0.6f && drop <= prev.size * 1.8f &&
                    abs(line.size - prev.size) <= prev.size * 0.2f &&
                    min(prev.x1, line.x1) - max(prev.x0, line.x0) > 0f
            }
            if (target == null || apart(target, line)) groups += mutableListOf(line) else target += line
        }
        return groups.filterNot { g -> g.size == 1 && BULLET.matches(g[0].text) }
    }

    private fun apart(group: List<Line>, line: Line): Boolean {
        val prev = group.last()
        if (group.all { it.bold } && !line.startsBold || line.bold && !prev.endsBold) return true
        if (line.item || isSign(line.text) || BULLET.containsMatchIn(line.text)) return true
        if (MARKER.containsMatchIn(line.text) && (MARKER.containsMatchIn(group.first().text) || prev.x1 < group.maxOf { it.x1 } - prev.size)) return true
        if (prev.numeric && line.numeric) return true
        // Rows of a table: short texts side by side that did not have to be broken where they end.
        if (prev.row.size < 2 || line.row.size < 2 || (prev.row + line.row).any { it.x1 - it.x0 > 16 * prev.size }) return false
        return prev.baseline - line.baseline > prev.size * 1.35f || prev.row.zipWithNext().any { (cell, next) ->
            val below = line.row.firstOrNull { it.x0 < cell.x1 && it.x1 > cell.x0 }
            cell.numeric || below == null || below.numeric || cell.x1 + below.firstWord + 2 * prev.size < next.x0
        }
    }

    private fun paragraph(page: PDPage, pageIndex: Int, index: Int, frame: TextFrame, turn: Int, lines: List<Line>, all: List<Line>): TextParagraph {
        val x0 = lines.minOf { it.x0 }
        val x1 = lines.maxOf { it.x1 }
        val glyphs = lines.flatMap { it.glyphs }
        val main = glyphs.filter { it.text.isNotBlank() }.ifEmpty { glyphs }.groupBy { it.look }.maxByOrNull { it.value.size }!!.value.first()
        val size = main.size
        val top = lines.first().baseline + size * 0.95f
        val bottom = lines.last().baseline - size * 0.3f
        val spacing = if (lines.size > 1) (lines.first().baseline - lines.last().baseline) / (lines.size - 1) else size * 1.2f
        val crop = page.cropBox
        val a = frame.x(crop.lowerLeftX, crop.lowerLeftY)
        val b = frame.x(crop.upperRightX, crop.upperRightY)
        val align = alignment(lines, min(a, b), max(a, b))
        val rest = lines.drop(1).minOfOrNull { it.x0 } ?: x0
        val indent = if ((align == 0 || align == 3) && abs(lines.first().x0 - rest) > size * 0.3f) lines.first().x0 - rest else 0f

        val text = StringBuilder()
        val letters = ArrayList<TextGlyph?>()
        val rises = ArrayList<Float>()
        val spots = ArrayList<PagePoint>()
        lines.forEachIndexed { i, line ->
            if (i > 0) {
                val before = lines[i - 1]
                val space = size * 0.25f
                val taken = when (align) {
                    1 -> before.x1 - before.x0
                    2 -> x1 - before.x0
                    else -> before.x1 - x0
                } + space + line.firstWord
                when {
                    text.endsWith("-") && line.text.firstOrNull()?.isLowerCase() == true -> { text.setLength(text.length - 1); letters.removeAt(letters.lastIndex) }
                    // The next word would have fitted, so the line was ended on purpose.
                    taken < x1 - x0 - size * 0.3f -> { text.append('\n'); letters += null }
                    text.isNotEmpty() && isWide(text.last()) && isWide(line.text.first()) -> Unit
                    else -> { text.append(' '); letters += null }
                }
                while (rises.size > letters.size) { rises.removeAt(rises.lastIndex); spots.removeAt(spots.lastIndex) }
                while (rises.size < letters.size) { rises += 0f; spots += PagePoint(before.x1 - x0, top - before.baseline) }
            }
            text.append(line.text)
            letters += line.letters
            var middle = 0f
            line.letters.mapTo(spots) { g ->
                if (g != null) middle = g.x + g.width / 2 - x0
                PagePoint(middle, top - line.baseline)
            }
            line.letters.mapTo(rises) { g -> if (g == null) 0f else (g.baseline - line.baseline).takeIf { abs(it) > g.size * 0.04f } ?: 0f }
        }

        val style = main.look.copy(align = align)
        val runs = ArrayList<PdfTextRun>()
        var look = style
        for (g in letters) {
            if (g != null) look = g.look.copy(align = align)
            val last = runs.lastOrNull()
            if (last?.style == look) runs[runs.lastIndex] = last.copy(length = last.length + 1) else runs += PdfTextRun(1, look)
        }

        fun shown(x: Float, y: Float) = frame.back(x, y).let { (px, py) -> PdfTools.fromUser(page, px, py) }
        val tl = shown(x0, top)
        val br = shown(x1, bottom)
        val block = PdfTextBlock(
            page = pageIndex,
            index = index,
            text = text.toString(),
            x0 = x0, y0 = bottom, x1 = x1, y1 = top,
            firstBaseline = lines.first().baseline,
            lineSpacing = spacing,
            lineCount = lines.size,
            style = style,
            fontName = main.font?.name.orEmpty(),
            left = min(tl.x, br.x).coerceIn(0f, 1f),
            top = min(tl.y, br.y).coerceIn(0f, 1f),
            right = max(tl.x, br.x).coerceIn(0f, 1f),
            bottom = max(tl.y, br.y).coerceIn(0f, 1f),
            angle = frame.angle,
            turn = turn,
            corner = tl,
            room = if (lines.size > 1) x1 - x0 else room(lines[0], align, min(a, b), max(a, b), all),
            indent = indent,
            runs = runs,
            spots = spots,
        )
        return TextParagraph(block, glyphs, letters, rises)
    }

    /** How wide a single line may become: up to a margin like the one on its other side, or the text beside it. */
    private fun room(line: Line, align: Int, from: Float, to: Float, all: List<Line>): Float {
        val beside = all.filter { it !== line && abs(it.baseline - line.baseline) < line.size }
        val right = beside.filter { it.x0 >= line.x1 }.minOfOrNull { it.x0 - line.size * 0.5f } ?: to
        val left = beside.filter { it.x1 <= line.x0 }.maxOfOrNull { it.x1 + line.size * 0.5f } ?: from
        val center = (line.x0 + line.x1) / 2
        val room = when (align) {
            1 -> 2 * min(center - left, right - center) - 2 * line.size
            2 -> line.x1 - max(left, from + (to - line.x1))
            else -> min(right, to - (line.x0 - from)) - line.x0
        }
        return max(line.x1 - line.x0, room)
    }

    /** [from] and [to] are the sides of the page. */
    private fun alignment(lines: List<Line>, from: Float, to: Float): Int {
        val size = lines.first().size
        val lefts = lines.map { it.x0 }
        val rights = lines.map { it.x1 }
        val centers = lines.map { (it.x0 + it.x1) / 2 }
        val rtl = lines.count { it.rtl } * 2 > lines.size
        fun spread(v: List<Float>) = v.max() - v.min()
        if (lines.size == 1) {
            val centred = abs(centers[0] - (from + to) / 2) < (to - from) * 0.03f && lefts[0] - from > (to - from) * 0.15f
            return if (centred) 1 else if (rtl) 2 else 0
        }
        // The first line may be indented, and the last one is often short.
        val leftAligned = spread(if (lines.size > 2) lefts.drop(1) else lefts) < size * 0.5f
        val body = if (lines.size > 2) rights.dropLast(1) else rights
        val rightAligned = spread(body) < size * 0.5f
        return when {
            rtl && rightAligned -> 2
            leftAligned && lines.size > 2 && spread(body) < size * 0.15f -> 3
            leftAligned -> 0
            spread(centers) < size * 0.4f -> 1
            spread(rights) < size * 0.5f -> 2
            else -> 0
        }
    }

    private fun isBold(font: PDFont): Boolean {
        val n = font.name.orEmpty().lowercase()
        val d = font.fontDescriptor
        return listOf("bold", "black", "heavy", "semibold", "demi").any { it in n } ||
            d?.isForceBold == true || (d?.fontWeight ?: 0f) >= 600f
    }

    private fun isItalic(font: PDFont): Boolean {
        val n = font.name.orEmpty().lowercase()
        return "italic" in n || "oblique" in n || font.fontDescriptor?.isItalic == true
    }

    private fun family(name: String): Int {
        val n = name.lowercase()
        return when {
            listOf("courier", "mono", "consol").any { it in n } -> 2
            listOf("times", "serif", "georgia", "garamond", "cambria", "book", "minion", "palatino", "roman", "century").any { it in n } &&
                "sans" !in n -> 1
            else -> 0
        }
    }

    /** True when none of the characters in [bytes] leads to the empty glyph of [font], which has to be in the file. */
    internal fun hasGlyphs(font: PDFont, bytes: ByteArray): Boolean {
        val input = ByteArrayInputStream(bytes)
        while (input.available() > 0) {
            val code = runCatching { font.readCode(input) }.getOrNull() ?: return false
            val gid = when (font) {
                is PDType0Font -> runCatching { font.codeToGID(code) }.getOrDefault(0)
                is PDTrueTypeFont -> runCatching { font.codeToGID(code) }.getOrDefault(0)
                else -> return false
            }
            if (gid == 0) return false
        }
        return true
    }
}
