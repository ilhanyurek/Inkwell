package com.office.app.ui.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** A word on a page with its box normalised like [PagePoint]; [line] groups words on the same text line. */
data class PdfWord(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float, val line: Int) {
    operator fun contains(p: PagePoint) = p.x in left..right && p.y in top..bottom
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
}

/** Reads the words of pages in the order they are read, with their places on the page as it is shown. */
internal object PdfWords {

    /** The words of page [index]. */
    fun of(doc: PDDocument, index: Int): List<PdfWord> {
        val page = doc.getPage(index)
        val lines = lines(doc, page, index).let { if (outOfOrder(it)) sorted(it) else it }
        val out = ArrayList<PdfWord>()
        lines.forEachIndexed { n, line -> line.inReadingOrder().mapTo(out) { it.on(n) } }
        return out
    }

    /** A word as it lies on the shown page, in points: where its baseline starts, which way it runs, and its box. */
    private class Piece(val text: String, val x: Float, val y: Float, val dx: Float, val dy: Float, val height: Float, val box: PageBox) {
        fun on(line: Int) = PdfWord(text, box.left, box.top, box.right, box.bottom, line)

        /** How far the baseline of [o] is from this one, down the page for upright text. */
        fun below(o: Piece): Float = (o.y - y) * dx - (o.x - x) * dy
        val upright get() = dx > 0.98f
        val rtl get() = text.any { Character.getDirectionality(it).let { d -> d == Character.DIRECTIONALITY_RIGHT_TO_LEFT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC } }
    }

    private class Line(val pieces: List<Piece>) {
        val left = pieces.minOf { it.box.left }
        val right = pieces.maxOf { it.box.right }
        val height = pieces.maxOf { it.height }
        val first get() = pieces.first()

        /** The file has the words of right-to-left lines from left to right, as they are seen. */
        fun inReadingOrder(): List<Piece> {
            if (pieces.size < 2 || !first.upright || pieces.count { it.rtl } * 2 <= pieces.size) return pieces
            if (pieces.first().box.left > pieces.last().box.left) return pieces
            val out = pieces.sortedByDescending { it.box.right }.toMutableList()
            // Words in Latin letters and numbers between them still run from left to right.
            var i = 0
            while (i < out.size) {
                var j = i
                while (j < out.size && !out[j].rtl) j++
                if (j - i > 1) out.subList(i, j).reverse()
                i = max(j, i + 1)
            }
            return out
        }
    }

    private fun lines(doc: PDDocument, page: PDPage, index: Int): List<Line> {
        val turned = page.rotation % 180 != 0
        val shownWidth = if (turned) page.cropBox.height else page.cropBox.width
        val shownHeight = if (turned) page.cropBox.width else page.cropBox.height
        val lines = ArrayList<Line>()
        var line = ArrayList<Piece>()

        /** Where a point of the text, counted from the corner of the visible page, is shown; in points. */
        fun shown(x: Float, y: Float): PagePoint =
            PdfTools.fromUser(page, x + page.cropBox.lowerLeftX, y + page.cropBox.lowerLeftY).let { PagePoint(it.x * shownWidth, it.y * shownHeight) }

        fun piece(glyphs: List<TextPosition>): Piece? {
            val text = glyphs.joinToString("") { it.unicode.orEmpty() }.let(::readable).ifEmpty { return null }
            val m = glyphs.first().textMatrix
            val along = hypot(m.scaleX, m.shearY).takeIf { it > 0f } ?: return null
            val ux = m.scaleX / along
            val uy = m.shearY / along
            // Up from the baseline, on the side the letters are on.
            val side = if (m.scaleX * m.scaleY - m.shearX * m.shearY < 0f) -1f else 1f
            val vx = -uy * side
            val vy = ux * side
            val height = glyphs.maxOf { it.heightDir }.coerceAtLeast(1f)
            var box: PageBox? = null
            for (g in glyphs) {
                val gx = g.textMatrix.translateX
                val gy = g.textMatrix.translateY
                val w = g.widthDirAdj
                for ((a, u) in listOf(0f to -0.25f, w to -0.25f, 0f to 1f, w to 1f)) {
                    val p = shown(gx + ux * a + vx * u * height, gy + uy * a + vy * u * height)
                    box = box?.let { PageBox(min(it.left, p.x), min(it.top, p.y), max(it.right, p.x), max(it.bottom, p.y)) } ?: PageBox(p.x, p.y, p.x, p.y)
                }
            }
            val b = box ?: return null
            val start = shown(m.translateX, m.translateY)
            val end = shown(m.translateX + ux * 100f, m.translateY + uy * 100f)
            fun x(v: Float) = (v / shownWidth).coerceIn(0f, 1f)
            fun y(v: Float) = (v / shownHeight).coerceIn(0f, 1f)
            return Piece(text, start.x, start.y, (end.x - start.x) / 100f, (end.y - start.y) / 100f, height, PageBox(x(b.left), y(b.top), x(b.right), y(b.bottom)))
        }

        fun add(glyphs: List<TextPosition>) {
            val next = piece(glyphs) ?: return
            val last = line.lastOrNull()
            // Another line starts where the baseline or the direction of the text changes.
            if (last != null && (abs(last.below(next)) > next.height * 0.5f || last.dx * next.dx + last.dy * next.dy < 0.98f)) {
                lines += Line(line)
                line = ArrayList()
            }
            line += next
        }

        val stripper = object : PDFTextStripper() {
            override fun writeString(text: String, positions: MutableList<TextPosition>) {
                val word = ArrayList<TextPosition>()
                for (p in positions) {
                    if (!p.unicode.isNullOrBlank()) word += p else if (word.isNotEmpty()) { add(word); word.clear() }
                }
                if (word.isNotEmpty()) add(word)
            }
        }
        stripper.startPage = index + 1
        stripper.endPage = index + 1
        runCatching { stripper.getText(doc) }
        if (line.isNotEmpty()) lines += Line(line)
        return lines
    }

    /** Ligatures and the joined shapes of Arabic letters as plain letters, and right-to-left words the way they are spelled. */
    private fun readable(s: String): String {
        val plain = if (s.any { it in '\uFB00'..'\uFDFF' || it in '\uFE70'..'\uFEFE' }) Normalizer.normalize(s, Normalizer.Form.NFKC) else s
        if (plain.none { Character.getDirectionality(it).let { d -> d == Character.DIRECTIONALITY_RIGHT_TO_LEFT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC } }) return plain
        // Letters lie from left to right; numbers inside the word keep that order.
        val bidi = java.text.Bidi(plain, java.text.Bidi.DIRECTION_RIGHT_TO_LEFT)
        val runs = (0 until bidi.runCount).map { i -> plain.substring(bidi.getRunStart(i), bidi.getRunLimit(i)) to (bidi.getRunLevel(i) % 2 == 1) }
        return runs.asReversed().joinToString("") { (run, back) -> if (back) run.reversed().map { mirrored[it] ?: it }.joinToString("") else run }
    }

    /** Brackets as they are written, by how they look in right-to-left text. */
    private val mirrored = "()[]{}<>«»".chunked(2).flatMap { listOf(it[0] to it[1], it[1] to it[0]) }.toMap()

    /**
     * The file has the text in reading order, column by column, unless a line jumps back up the page without starting
     * another column: a heading written last, or what was filled into a form.
     */
    private fun outOfOrder(lines: List<Line>): Boolean {
        val upright = lines.filter { it.first.upright }
        var jumps = false
        var from = 0
        for (i in 1 until upright.size) {
            val a = upright[i - 1]
            val b = upright[i]
            if (a.first.below(b.first) > -1.5f * max(a.height, b.height)) continue
            val column = upright.subList(from, i)
            val left = column.minOf { it.left }
            val right = column.maxOf { it.right }
            val beside = b.left > (left + right) / 2 || b.right < (left + right) / 2
            if (beside && column.size >= 3 && i + 2 < upright.size) return false
            jumps = true
            from = i
        }
        return jumps
    }

    /** From top to bottom, and in the direction of the script along each row. Text that is not upright comes last. */
    private fun sorted(lines: List<Line>): List<Line> {
        val (upright, other) = lines.partition { it.first.upright }
        val rows = ArrayList<ArrayList<Line>>()
        for (l in upright.sortedBy { it.first.y }) {
            val row = rows.lastOrNull()?.takeIf { r -> abs(r.first().first.below(l.first)) <= 0.5f * min(r.first().height, l.height) }
            if (row != null) row += l else rows += arrayListOf(l)
        }
        val rtl = upright.count { l -> l.pieces.any { it.rtl } } * 2 > upright.size
        return rows.flatMap { r -> if (rtl) r.sortedByDescending { it.right } else r.sortedBy { it.left } } + other
    }
}

/** The words of a page as one text, as a search looks through it; knows where each letter is. */
internal class RunningText(private val words: List<PdfWord>) {
    private val starts = IntArray(words.size)

    val text: String = buildString {
        words.forEachIndexed { i, w ->
            if (i > 0) {
                // A word broken at the end of a line is one word.
                val broken = words[i - 1].line != w.line && length > 1 && (last() == '-' || last() == '\u00AD') && this[length - 2].isLetter() && w.text.first().isLowerCase()
                if (broken) setLength(length - 1) else append(' ')
            }
            starts[i] = length
            append(w.text)
        }
    }

    /** The boxes around the letters at [range], one for each line of text. */
    fun boxes(range: IntRange): List<PageBox> {
        val found = LinkedHashMap<Int, PageBox>()
        for (i in words.indices) {
            val w = words[i]
            val from = max(range.first - starts[i], 0)
            val to = min(range.last + 1 - starts[i], w.text.length)
            if (from >= to) continue
            // Letters are not equally wide, but this is close enough to see which are meant.
            val rtl = Character.getDirectionality(w.text.first()).let { it == Character.DIRECTIONALITY_RIGHT_TO_LEFT || it == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC }
            val a = from / w.text.length.toFloat()
            val b = to / w.text.length.toFloat()
            val left = w.left + (w.right - w.left) * if (rtl) 1 - b else a
            val right = w.left + (w.right - w.left) * if (rtl) 1 - a else b
            found[w.line] = found[w.line]?.let { PageBox(min(it.left, left), min(it.top, w.top), max(it.right, right), max(it.bottom, w.bottom)) } ?: PageBox(left, w.top, right, w.bottom)
        }
        return found.values.toList()
    }

    companion object {
        /** Where [query] is in [text], whatever the case of the letters. */
        fun find(text: String, query: String): List<IntRange> {
            val out = ArrayList<IntRange>()
            var i = if (query.isEmpty()) -1 else text.indexOf(query, ignoreCase = true)
            while (i >= 0) {
                out += i until i + query.length
                i = text.indexOf(query, i + query.length, ignoreCase = true)
            }
            return out
        }
    }
}
