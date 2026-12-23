package com.office.app.export

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import android.text.style.ReplacementSpan
import com.office.app.ui.common.Pictures
import com.office.core.docx.BorderLine
import com.office.core.docx.LayoutCell
import com.office.core.docx.LayoutItem
import com.office.core.docx.LayoutRun
import com.office.core.docx.LayoutSection
import com.office.core.docx.PageField
import com.office.core.docx.PageSetup
import com.office.core.docx.PaperDocument
import com.office.core.docx.PicturePlace
import com.office.core.docx.TableLayout
import com.office.core.text.Alignment
import com.office.core.text.ParaBorder
import com.office.core.text.ParaLook
import com.office.core.text.RunLook
import com.office.core.text.TabStop
import java.util.IdentityHashMap
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Lays a document out on pages the way Word prints it. All lengths and places are in points. */
internal class DocumentPages(
    private val doc: PaperDocument,
    private val spaceBetween: (ParaLook, ParaLook) -> Float,
    /** Puts the number of the page on pages that have nothing else at the bottom, when there are several. */
    private val numbered: Boolean = false,
) {
    class Page(val setup: PageSetup, val number: Int, val first: Boolean) {
        /** What is under the text, the text, and the footnotes. */
        val behind = ArrayList<(Canvas) -> Unit>()
        val ops = ArrayList<(Canvas) -> Unit>()
        val floats = ArrayList<RectF>()
        var top = setup.top
        var bottom = setup.height - setup.bottom
        internal val notes = ArrayList<Any>()
        var notesHeight = 0f
    }

    /** Calls [page] for every page with its size and what draws it. */
    fun draw(page: (width: Int, height: Int, draw: (Canvas) -> Unit) -> Unit) {
        val counted = doc.sections.any { s -> s.items.any { it is LayoutItem.Para && it.runs.any { r -> r.field == PageField.COUNT } } }
        var pages = Flow(0).pages()
        if (counted) pages = Flow(pages.size).pages()
        for (p in pages) page(p.setup.width.roundToInt(), p.setup.height.roundToInt()) { c -> drawPage(p, pages.size, c) }
    }

    fun count(): Int = Flow(0).pages().size

    private fun drawPage(p: Page, count: Int, c: Canvas) {
        val numbers = { f: PageField -> if (f == PageField.NUMBER) p.setup.number(p.number) else count.toString() }
        val width = p.setup.width - p.setup.left - p.setup.right
        val header = furniture(p.setup.header(p.number, p.first), p.setup, numbers)
        val footer = furniture(p.setup.footer(p.number, p.first), p.setup, numbers)
        val footerTop = p.setup.height - p.setup.footerAt - footer.height
        header.floats(c, p.setup, p.setup.headerAt, behind = true)
        footer.floats(c, p.setup, footerTop, behind = true)
        p.behind.forEach { it(c) }
        header.draw(c, p.setup.left, p.setup.headerAt)
        footer.draw(c, p.setup.left, footerTop)
        p.ops.forEach { it(c) }
        header.floats(c, p.setup, p.setup.headerAt, behind = false)
        footer.floats(c, p.setup, footerTop, behind = false)
        if (p.notes.isNotEmpty()) {
            var y = p.bottom - p.notesHeight
            line(c, BorderLine(0.5f, null), p.setup.left, y + NOTE_GAP / 2, p.setup.left + min(144f, width), y + NOTE_GAP / 2)
            y += NOTE_GAP
            for (n in p.notes) { (n as Stack).draw(c, p.setup.left, y); y += n.height }
        }
        if (numbered && count > 1 && footer.empty) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9f; color = Color.rgb(120, 120, 120); textAlign = Paint.Align.CENTER }
            c.drawText(p.setup.number(p.number), p.setup.width / 2, p.setup.height - 30f, paint)
        }
    }

    /** A header or footer. */
    private fun furniture(items: List<LayoutItem>, setup: PageSetup, numbers: (PageField) -> String) =
        Stack(items, setup.width - setup.left - setup.right, numbers, tables = setup.width - setup.left - EDGE)

    // --- the way through the pages -----------------------------------------------------------------

    private inner class Flow(private val count: Int) {
        private val pages = ArrayList<Page>()
        private lateinit var setup: PageSetup
        private lateinit var page: Page
        private var y = 0f
        private var column = 0
        private var columnTop = 0f

        /** The lowest place that was reached in any column. */
        private var lowest = 0f

        /** Nothing has been put on the page or into the column yet. */
        private var atTop = true

        /** The page was begun on purpose, so space above its first paragraph is wanted. */
        private var wanted = true
        private var breakPending = false
        private val numbers = { f: PageField -> if (f == PageField.NUMBER) setup.number(page.number) else count.toString() }

        private val columnWidth get() = ((setup.width - setup.left - setup.right) - setup.columnGap * (setup.columns - 1)) / setup.columns
        private val x get() = setup.left + column * (columnWidth + setup.columnGap)
        private val room get() = page.bottom - page.notesHeight - y

        fun pages(): List<Page> {
            for ((i, s) in doc.sections.withIndex()) section(s, i == 0)
            return pages
        }

        private fun section(s: LayoutSection, first: Boolean) {
            val before = if (first) null else setup
            setup = s.page
            if (before == null || !s.page.continues || s.page.width != before.width || s.page.height != before.height || breakPending) {
                newPage(first = true)
                breakPending = false
                if (s.page.parity != 0 && page.number % 2 != s.page.parity % 2 && s.page.firstNumber == null) newPage(first = true)
            } else {
                y = max(y, lowest)
                column = 0
                columnTop = y
            }
            flow(s.items)
        }

        private fun newPage(first: Boolean = false, hard: Boolean = true) {
            val number = if (first && setup.firstNumber != null) setup.firstNumber!! else (pages.lastOrNull()?.number ?: 0) + 1
            page = Page(setup, number, first)
            val header = furniture(setup.header(number, first), setup, numbers)
            val footer = furniture(setup.footer(number, first), setup, numbers)
            if (!header.empty) page.top = max(page.top, setup.headerAt + header.height)
            if (!footer.empty) page.bottom = min(page.bottom, setup.height - setup.footerAt - footer.height)
            // However tall they are, some of the page is left for the text.
            if (page.bottom - page.top < 72f) { page.top = setup.top; page.bottom = max(setup.height - setup.bottom, setup.top + 72f) }
            pages += page
            y = page.top
            column = 0
            columnTop = y
            lowest = y
            atTop = true
            wanted = hard
        }

        /** On to the next column, or the next page after the last one. */
        private fun next() {
            lowest = max(lowest, y)
            if (column + 1 < setup.columns) { column++; y = columnTop; atTop = true; wanted = false } else newPage(hard = false)
        }

        private fun flow(items: List<LayoutItem>) {
            val blocks = HashMap<Int, TextBlock>()
            fun block(i: Int) = blocks.getOrPut(i) { TextBlock(items[i] as LayoutItem.Para, columnWidth, INK, numbers) }
            fun gap(i: Int): Float {
                val a = (items.getOrNull(i - 1) as? LayoutItem.Para)?.look
                val b = (items[i] as? LayoutItem.Para)?.look
                return if (a != null && b != null) spaceBetween(a, b) else (a?.spaceAfter ?: 0f) + (b?.spaceBefore ?: 0f)
            }
            for ((i, item) in items.withIndex()) {
                if (item is LayoutItem.PageBreak) {
                    if (breakPending) newPage()
                    breakPending = true
                    continue
                }
                if (breakPending) { newPage(); breakPending = false }
                when (item) {
                    is LayoutItem.Para -> {
                        if (item.look.pageBreakBefore && !atTop) newPage()
                        if (item.look.keepNext && !atTop) {
                            // A heading goes to the next page together with what it is the heading of.
                            var need = gap(i)
                            var j = i
                            while (j < items.size) {
                                val it = items[j]
                                if (j > i) need += gap(j)
                                if (it is LayoutItem.Para && it.look.keepNext && j - i < 12) { need += block(j).height; j++ }
                                else { need += if (it is LayoutItem.Para) block(j).least else if (it is LayoutItem.Table) 30f else 0f; break }
                            }
                            if (need > room && need < page.bottom - page.top) next()
                        }
                        val above = (items.getOrNull(i - 1) as? LayoutItem.Para)?.look
                        val below = (items.getOrNull(i + 1) as? LayoutItem.Para)?.look
                        text(block(i), item, if (atTop) (if (wanted) item.look.spaceBefore else 0f) else gap(i), above, below)
                    }
                    is LayoutItem.Table -> table(TableBlock(item.layout, columnWidth, numbers, if (setup.columns == 1) setup.width - setup.left - EDGE else columnWidth), gap(i))
                    is LayoutItem.Picture -> float(item)
                    LayoutItem.PageBreak -> {}
                }
            }
            lowest = max(lowest, y)
            y = lowest
        }

        private fun sameFrame(a: ParaLook?, b: ParaLook) =
            a != null && a.fill == b.fill && a.borders == b.borders && a.indentLeft == b.indentLeft && a.indentRight == b.indentRight && (b.fill != null || b.borders != null)

        private fun text(made: TextBlock, p: LayoutItem.Para, gap: Float, above: ParaLook?, below: ParaLook?) {
            var block = made
            var space = gap
            if (!atTop && space + block.least > room) { next(); space = 0f }
            val from0 = y
            y += space
            if (page.floats.isNotEmpty()) block = beside(p, block) ?: block
            var line = 0
            while (true) {
                var to = line
                var height = 0f
                var notes = 0f
                val free = room
                while (to < block.lines) {
                    val h = block.bottom(to) - block.bottom(to - 1)
                    val n = block.notes(to).sumOf { note(it).height.toDouble() }.toFloat().let { if (it > 0f && page.notes.isEmpty() && notes == 0f) it + NOTE_GAP else it }
                    if (height + h + notes + n > free + 0.5f) break
                    height += h
                    notes += n
                    to++
                }
                if (to < block.lines) {
                    // No line stays alone at the end or the beginning of a page.
                    val look = p.look
                    if (look.keepLines && !atTop && line == 0) to = 0
                    if (look.widowControl) {
                        if (block.lines - to == 1 && to - line > (if (line == 0) 2 else 1)) to--
                        if (line == 0 && to == 1 && block.lines > 1 && !atTop) to = 0
                    }
                    if (to <= line) {
                        if (!atTop) { next(); if (line == 0) block = made; continue }
                        // It does not fit on any page.
                        to = line + 1
                    }
                }
                val top = y
                val bottom = top + block.bottom(to - 1) - block.bottom(line - 1)
                val left = x
                val width = columnWidth
                if (p.look.fill != null || p.look.borders != null) {
                    val joinsAbove = line == 0 && sameFrame(above, p.look) && !atTop
                    val start = if (joinsAbove) from0 else top
                    val open = line == 0 && !joinsAbove
                    val close = to == block.lines && !sameFrame(below, p.look)
                    page.behind += { c -> frame(c, p.look, left, width, start, bottom, open, close, joinsAbove) }
                }
                val drawn = block
                val (a, b) = line to to
                page.ops += { c -> drawn.draw(c, left, top, a, b) }
                for (l in line until to) for (id in block.notes(l)) addNote(id)
                y = bottom
                atTop = false
                line = to
                if (line >= block.lines) break
                next()
            }
        }

        private fun note(id: Int) = Stack(doc.notes[id].orEmpty(), setup.width - setup.left - setup.right, numbers)

        private fun addNote(id: Int) {
            val n = note(id)
            if (n.empty) return
            if (page.notes.isEmpty()) page.notesHeight += NOTE_GAP
            page.notes += n
            page.notesHeight += n.height
        }

        /** The same paragraph with its lines made shorter where a picture stands beside them. */
        private fun beside(p: LayoutItem.Para, block: TextBlock): TextBlock? {
            val rects = page.floats.filter { it.bottom > y && it.top < y + block.height * 1.5f && it.right > x && it.left < x + columnWidth }
            if (rects.isEmpty()) return null
            val h = block.height / block.lines
            val lines = ceil((rects.maxOf { it.bottom } - y) / h).toInt().coerceIn(1, 400)
            val left = FloatArray(lines + 1)
            val right = FloatArray(lines + 1)
            for (i in 0 until lines) for (r in rects) {
                if (r.bottom <= y + i * h || r.top >= y + (i + 1) * h) continue
                if (r.centerX() < x + columnWidth / 2) left[i] = max(left[i], r.right - x) else right[i] = max(right[i], x + columnWidth - r.left)
            }
            return TextBlock(p, columnWidth, INK, numbers, left, right)
        }

        private fun table(t: TableBlock, gap: Float) {
            var space = if (atTop) 0f else gap
            // Beside a picture there is no room for a table.
            page.floats.filter { it.bottom > y + space && it.top < y + space + 10f }.maxOfOrNull { it.bottom }?.let { y = max(y, it) }
            val head = t.headHeight
            if (!atTop && space + t.least > room) { next(); space = 0f }
            y += space
            var from = 0f
            while (true) {
                val again = if (from > 0f && head > 0f && head < (page.bottom - page.top) / 2) head else 0f
                val rest = t.height - from
                val to = if (rest + again <= room + 0.5f) t.height else t.cut(from, room - again).let { cut ->
                    if (cut > from + 0.5f) cut else if (!atTop) { next(); null } else min(t.height, from + max(room - again, 20f))
                } ?: continue
                val left = x
                val top = y
                val a = from
                if (again > 0f) page.ops += { c -> t.draw(c, left, top, 0f, again) }
                page.ops += { c -> t.draw(c, left, top + again, a, to) }
                y = top + again + (to - from)
                atTop = false
                from = to
                if (from >= t.height - 0.5f) break
                next()
            }
        }

        /** A picture that does not stand in the text. */
        private fun float(p: LayoutItem.Picture) {
            val place = p.place ?: return
            val width = columnWidth
            if (place.wrap != PicturePlace.Wrap.NONE && place.yFrom == PicturePlace.From.TEXT && place.y >= 0f && !atTop && p.shownHeight + place.y > room && p.shownHeight < page.bottom - page.top) next()
            val r = placed(p, setup, x, width, y)
            val op = { c: Canvas -> picture(c, p, r.left, r.top, r.width(), r.height()) }
            if (place.behind) page.behind += op else page.ops += op
            when (place.wrap) {
                PicturePlace.Wrap.NONE -> {}
                PicturePlace.Wrap.LINES -> if (r.bottom > y) { y = min(r.bottom, page.bottom); atTop = false }
                PicturePlace.Wrap.SIDES -> {
                    val beside = max(r.left - x, x + width - r.right)
                    if (beside < 72f) { if (r.bottom > y) { y = min(r.bottom, page.bottom); atTop = false } }
                    else page.floats += RectF(r.left - 8f, r.top - 2f, r.right + 8f, r.bottom + 4f)
                }
            }
        }
    }

    /** Where a picture goes that is placed on the page or next to text that begins at ([x], [y]) and is [width] wide. */
    private fun placed(p: LayoutItem.Picture, setup: PageSetup, x: Float, width: Float, y: Float): RectF {
        val place = p.place!!
        val (w, h) = p.shownWidth to p.shownHeight
        fun along(from: Float, size: Float, own: Float, offset: Float, align: Alignment?) = when (align) {
            null -> from + offset
            Alignment.CENTER -> from + (size - own) / 2
            Alignment.END -> from + size - own
            else -> from
        }
        val left = when (place.xFrom) {
            PicturePlace.From.PAGE -> along(0f, setup.width, w, place.x, place.xAlign)
            PicturePlace.From.MARGIN -> along(setup.left, setup.width - setup.left - setup.right, w, place.x, place.xAlign)
            PicturePlace.From.TEXT -> along(x, width, w, place.x, place.xAlign)
        }
        val top = when (place.yFrom) {
            PicturePlace.From.PAGE -> along(0f, setup.height, h, place.y, place.yAlign)
            PicturePlace.From.MARGIN -> along(setup.top, setup.height - setup.top - setup.bottom, h, place.y, place.yAlign)
            PicturePlace.From.TEXT -> y + if (place.yAlign == null) place.y else 0f
        }
        return RectF(left, top, left + w, top + h)
    }

    // --- content of a cell, a header, a footer or a note --------------------------------------------

    /** Items one below the other, all on the same page. */
    private inner class Stack(items: List<LayoutItem>, private val width: Float, numbers: (PageField) -> String, ink: Int = INK, /** The room that a table may take. */ tables: Float = width) {
        private inner class Piece(val y: Float, val height: Float, val text: TextBlock?, val table: TableBlock?, val item: LayoutItem)

        private val pieces = ArrayList<Piece>()
        private val pictures = ArrayList<Pair<LayoutItem.Picture, Float>>()
        val height: Float
        val empty: Boolean get() = pieces.isEmpty() && pictures.isEmpty()

        init {
            var y = 0f
            for ((i, item) in items.withIndex()) {
                val a = (items.getOrNull(i - 1) as? LayoutItem.Para)?.look
                val b = (item as? LayoutItem.Para)?.look
                val gap = if (a != null && b != null) spaceBetween(a, b) else (a?.spaceAfter ?: 0f) + (b?.spaceBefore ?: 0f)
                when (item) {
                    is LayoutItem.Para -> {
                        y += gap
                        val t = TextBlock(item, width, ink, numbers)
                        pieces += Piece(y, t.height, t, null, item)
                        y += t.height
                        if (i == items.lastIndex) y += item.look.spaceAfter
                    }
                    is LayoutItem.Table -> {
                        y += gap
                        val t = TableBlock(item.layout, width, numbers, tables)
                        pieces += Piece(y, t.height, null, t, item)
                        y += t.height
                    }
                    is LayoutItem.Picture -> {
                        pictures += item to y + gap
                        if (item.place?.wrap == PicturePlace.Wrap.LINES || item.place?.wrap == PicturePlace.Wrap.SIDES && item.place?.yFrom == PicturePlace.From.TEXT && item.shownWidth > width - 72f)
                            y += gap + (item.place?.y ?: 0f).coerceAtLeast(0f) + item.shownHeight
                    }
                    LayoutItem.PageBreak -> {}
                }
            }
            height = y
        }

        /** The places where a line, a picture or the row of a table begins and ends. */
        fun parts(at: Float): List<Pair<Float, Float>> = pieces.flatMap { p ->
            p.text?.let { t -> (0 until t.lines).map { (at + p.y + t.bottom(it - 1)) to (at + p.y + t.bottom(it)) } } ?: p.table!!.parts(at + p.y)
        }

        fun draw(c: Canvas, x: Float, y: Float) {
            for ((i, p) in pieces.withIndex()) {
                val look = (p.item as? LayoutItem.Para)?.look
                if (look != null && (look.fill != null || look.borders != null)) {
                    val joins = { o: Piece? -> (o?.item as? LayoutItem.Para)?.look?.let { it.fill == look.fill && it.borders == look.borders && it.indentLeft == look.indentLeft } == true }
                    val up = joins(pieces.getOrNull(i - 1))
                    frame(c, look, x, width, y + if (up) pieces[i - 1].let { it.y + it.height } else p.y, y + p.y + p.height, !up, !joins(pieces.getOrNull(i + 1)), up)
                }
                p.text?.draw(c, x, y + p.y)
                p.table?.draw(c, x, y + p.y, 0f, p.table.height)
            }
        }

        /** Pictures with a place of their own; the page they stand on is known only now. */
        fun floats(c: Canvas, setup: PageSetup, y: Float, behind: Boolean) {
            for ((p, at) in pictures) if (p.place?.behind == behind) placed(p, setup, setup.left, width, y + at).let { picture(c, p, it.left, it.top, it.width(), it.height()) }
        }

        fun floatsAt(c: Canvas, x: Float, y: Float) {
            for ((p, at) in pictures) picture(c, p, x + (p.place?.takeIf { it.xAlign == null && it.xFrom == PicturePlace.From.TEXT }?.x ?: 0f).coerceIn(0f, max(0f, width - p.shownWidth)), y + at + (p.place?.takeIf { it.yFrom == PicturePlace.From.TEXT }?.y ?: 0f), p.shownWidth, p.shownHeight)
        }
    }

    // --- tables -----------------------------------------------------------------------------------

    /** A table next to text that is [room] wide; it may be wider than that, but not than [limit]. */
    private inner class TableBlock(private val t: TableLayout, room: Float, numbers: (PageField) -> String, limit: Float) {
        private inner class Box(val c: LayoutCell, val row: Int, val x: Float, val w: Float, val content: Stack)

        private val scale = if (t.widthPt > max(room, limit) + 0.5f) max(room, limit) / t.widthPt else 1f
        private val xs = t.columnsPt.runningFold(0f) { a, b -> a + b * scale }
        private val width = xs.last()
        private val shift = when (t.alignment) {
            Alignment.CENTER -> (room - width) / 2
            Alignment.END -> room - width
            else -> t.indentPt
        }
        private val boxes = ArrayList<Box>()
        private val lines by lazy { boxes.flatMap { b -> b.content.parts(offset(b)) } }
        private val ys: FloatArray
        val height: Float get() = ys.last()

        /** The rows that are shown again on every page. */
        val headHeight: Float

        /** The least that has to fit on a page for the table to begin there. */
        val least: Float

        init {
            for ((r, row) in t.rows.withIndex()) for (c in row.cells) {
                if (c.rowSpan == 0) continue
                val x = xs.getOrElse(c.col) { width }
                val w = (xs.getOrElse(c.col + c.span) { width } - x).coerceAtLeast(1f)
                boxes += Box(c, r, x, w, Stack(c.items, (w - c.padding.left - c.padding.right).coerceAtLeast(4f), numbers, inkOn(c.fill)))
            }
            val heights = FloatArray(t.rows.size) { r ->
                val row = t.rows[r]
                val content = boxes.filter { it.row == r && it.c.rowSpan == 1 }.maxOfOrNull { it.content.height + it.c.padding.top + it.c.padding.bottom } ?: 0f
                val own = row.heightPt
                if (own != null && row.exact) own else max(own ?: 0f, max(content, 2f))
            }
            for (b in boxes) if (b.c.rowSpan > 1) {
                val end = min(b.row + b.c.rowSpan, heights.size)
                val missing = b.content.height + b.c.padding.top + b.c.padding.bottom - (b.row until end).sumOf { heights[it].toDouble() }.toFloat()
                if (missing > 0f) heights[end - 1] += missing
            }
            ys = FloatArray(heights.size + 1).also { for (i in heights.indices) it[i + 1] = it[i] + heights[i] }
            val heads = t.rows.takeWhile { it.header }.size
            headHeight = if (heads == t.rows.size) 0f else ys[heads]
            val firstRow = ys[min(heads + 1, heights.size)]
            least = if (t.rows.getOrNull(heads)?.whole == true) firstRow else cut(0f, firstRow).takeIf { it > ys[heads] }?.let { firstCut(ys[heads]) } ?: firstRow
        }

        private fun firstCut(after: Float): Float = parts(0f).map { it.second }.filter { it > after + 0.5f }.sorted().firstOrNull { free(it) } ?: height

        fun parts(at: Float): List<Pair<Float, Float>> = lines.map { (a, b) -> at + a to at + b } + (0 until ys.size - 1).filter { t.rows[it].whole }.map { at + ys[it] to at + ys[it + 1] }

        private fun offset(b: Box): Float {
            val top = ys[b.row]
            val bottom = ys[min(b.row + b.c.rowSpan, ys.lastIndex)]
            val free = bottom - top - b.c.padding.top - b.c.padding.bottom - b.content.height
            return top + b.c.padding.top + when (b.c.vAlign) { 1 -> free / 2; 2 -> free; else -> 0f }.coerceAtLeast(0f)
        }

        private fun free(at: Float) = parts(0f).none { (a, b) -> a < at - 0.4f && b > at + 0.4f }

        /** The lowest place above [from] + [room] where the table can be divided, or 0. */
        fun cut(from: Float, room: Float): Float {
            val limit = from + room
            val rows = ys.filter { it > from + 0.5f && it <= limit + 0.5f }
            val within = parts(0f).map { it.second }.filter { it > from + 0.5f && it <= limit }
            return (rows + within).sortedDescending().firstOrNull(::free) ?: 0f
        }

        /** Draws what is between [from] and [to] with that part's top at [y]. */
        fun draw(c: Canvas, x: Float, y: Float, from: Float, to: Float) {
            c.save()
            c.translate(x + shift, y - from)
            val fill = Paint()
            val shown = boxes.mapNotNull { b ->
                val top = max(ys[b.row], from)
                val bottom = min(ys[min(b.row + b.c.rowSpan, ys.lastIndex)], to)
                if (bottom - top > 0.3f) Triple(b, top, bottom) else null
            }
            for ((b, top, bottom) in shown) b.c.fill?.let { fill.color = it.toInt(); c.drawRect(b.x, top, b.x + b.w, bottom, fill) }
            for ((b, top, bottom) in shown) {
                val whole = top == ys[b.row] && bottom == ys[min(b.row + b.c.rowSpan, ys.lastIndex)] && !t.rows[b.row].exact
                c.save()
                if (!whole) c.clipRect(b.x, top, b.x + b.w, bottom)
                val at = offset(b)
                b.content.draw(c, b.x + b.c.padding.left, at)
                b.content.floatsAt(c, b.x + b.c.padding.left, at)
                c.restore()
            }
            for ((b, top, bottom) in shown) {
                b.c.top?.let { line(c, it, b.x, top, b.x + b.w, top) }
                b.c.bottom?.let { line(c, it, b.x, bottom, b.x + b.w, bottom) }
                b.c.left?.let { line(c, it, b.x, top, b.x, bottom) }
                b.c.right?.let { line(c, it, b.x + b.w, top, b.x + b.w, bottom) }
            }
            c.restore()
        }
    }

    // --- paragraphs -------------------------------------------------------------------------------

    private inner class TextBlock(
        p: LayoutItem.Para, width: Float, ink: Int, numbers: (PageField) -> String,
        /** Room to leave at the sides of the single lines. */
        besideLeft: FloatArray? = null, besideRight: FloatArray? = null,
    ) {
        private val layout: StaticLayout
        private val left: Float
        private val noteAt = ArrayList<Pair<Int, Int>>()
        val lines: Int get() = layout.lineCount
        val height: Float get() = layout.height / SCALE

        fun bottom(line: Int): Float = if (line < 0) 0f else layout.getLineBottom(line) / SCALE

        /** The least that may stand alone at the bottom of a page. */
        val least: Float

        fun notes(line: Int): List<Int> = noteAt.filter { layout.getLineForOffset(it.first) == line }.map { it.second }

        init {
            val look = p.look
            val rest = look.indentLeft
            val first = look.indentLeft + look.firstLine
            // Text may begin left of the margin.
            val edge = min(0f, min(rest, first))
            val sb = SpannableStringBuilder()
            val pieces = ArrayList<Piece>()
            fun add(r: LayoutRun, text: String) {
                val start = sb.length
                val face = Face.of(r.look)
                val size = r.look.sizePt ?: DEFAULT_SIZE
                val shown = r.picture
                if (shown != null) {
                    val fit = min(1f, (width - rest - look.indentRight).coerceAtLeast(20f) / shown.shownWidth)
                    sb.append('\uFFFC')
                    sb.setSpan(PictureSpan(shown, shown.shownWidth * fit, shown.shownHeight * fit), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    pieces += Piece(start, sb.length, shown.shownHeight * fit, 0f, true)
                    return
                }
                // A tab is as wide as the way to the next stop, which is worked out below.
                sb.append(text.replace('\t', TAB))
                sb.setSpan(LookSpan(r.look, face, size * SCALE, ink), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                pieces += Piece(start, sb.length, face.ascent * size, face.descent * size, false)
                r.note?.let { noteAt += start to it }
            }
            p.label?.let { add(it, it.text) }
            for (r in p.runs) add(r, r.field?.let(numbers) ?: r.text.replace('\u2028', '\n'))
            if (sb.isEmpty()) {
                sb.append('\u200B')
                val face = Face.of(RunLook())
                pieces += Piece(0, 1, face.ascent * p.emptySizePt, face.descent * p.emptySizePt, false)
            } else if (sb.last() == '\n') sb.append('\u200B')

            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = DEFAULT_SIZE * SCALE; color = ink }
            // Only the first line has the indent of the first line, also after a line break.
            var at = 0
            while (at < sb.length) {
                val end = sb.indexOf("\n", at).let { if (it < 0) sb.length else it + 1 }
                val margin = if (at == 0) first else rest
                tabs(sb, at, if (sb[end - 1] == '\n') end - 1 else end, margin, rest, width - look.indentRight, look, paint)
                sb.setSpan(LeadingMarginSpan.Standard(((margin - edge) * SCALE).toInt(), ((rest - edge) * SCALE).toInt()), at, end, Spanned.SPAN_PARAGRAPH)
                at = end
            }
            sb.setSpan(LineSpan(pieces, look), 0, sb.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)

            // From right to left the indents change sides.
            left = if (look.rtl) look.indentRight else edge
            // A tab stop may be beyond the margin; the text goes there with it.
            val stops = if (sb.indexOf(TAB) >= 0 && sb.indexOf('\n') < 0 && p.alignment == Alignment.START) look.tabs.lastOrNull()?.at ?: 0f else 0f
            val beyond = stops > width - look.indentRight && first + Layout.getDesiredWidth(sb, paint) / SCALE <= stops + 1f
            val wide = ((if (beyond) stops + 1f else width - look.indentRight) - edge).coerceAtLeast(8f)
            val builder = StaticLayout.Builder.obtain(sb, 0, sb.length, paint, (wide * SCALE).toInt())
                .setIncludePad(false)
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .setTextDirection(if (look.rtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR)
                .setAlignment(
                    when (p.alignment) {
                        Alignment.CENTER -> Layout.Alignment.ALIGN_CENTER
                        Alignment.END -> Layout.Alignment.ALIGN_OPPOSITE
                        else -> Layout.Alignment.ALIGN_NORMAL
                    },
                )
            if (p.alignment == Alignment.JUSTIFY) builder.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD)
            if (besideLeft != null && besideRight != null) {
                builder.setIndents(IntArray(besideLeft.size) { (besideLeft[it] * SCALE).toInt() }, IntArray(besideRight.size) { (besideRight[it] * SCALE).toInt() })
            }
            layout = builder.build()
            least = if (look.keepLines || lines <= (if (look.widowControl) 3 else 1)) height else bottom(if (look.widowControl) 1 else 0)
        }

        /** Gives every tab between [from] and [to] the width that takes it to its stop. */
        private fun tabs(sb: SpannableStringBuilder, from: Int, to: Int, margin: Float, rest: Float, right: Float, look: ParaLook, paint: TextPaint) {
            var at = sb.indexOf(TAB.toString(), from)
            if (at < 0 || at >= to) return
            fun wide(a: Int, b: Int) = if (a >= b) 0f else Layout.getDesiredWidth(sb, a, b, paint) / SCALE
            var x = margin + wide(from, at)
            while (at in 0 until to) {
                val line = right - rest
                while (x > right && line > 36f) x -= line
                val hanging = if (x < rest - 0.5f) rest else Float.MAX_VALUE
                val own = look.tabs.firstOrNull { it.at > x + 0.5f }
                val stop = when {
                    own != null && own.at <= hanging -> own
                    hanging != Float.MAX_VALUE -> TabStop(hanging)
                    else -> TabStop((floor((x + 0.5f) / DEFAULT_TAB) + 1) * DEFAULT_TAB)
                }
                val next = sb.indexOf(TAB.toString(), at + 1).let { if (it < 0 || it > to) to else it }
                val behind = wide(at + 1, next)
                val gap = when (stop.kind) {
                    TabStop.Kind.LEFT -> stop.at - x
                    TabStop.Kind.RIGHT -> stop.at - x - behind
                    TabStop.Kind.CENTER -> stop.at - x - behind / 2
                    TabStop.Kind.DECIMAL -> {
                        val point = (at + 1 until next).firstOrNull { sb[it] == ',' || sb[it] == '.' } ?: next
                        stop.at - x - wide(at + 1, point)
                    }
                }.coerceAtLeast(1f)
                sb.setSpan(GapSpan((gap * SCALE).toInt(), stop.leader), at, at + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                x += gap + behind
                at = if (next < to) next else -1
            }
        }

        fun draw(c: Canvas, x: Float, y: Float, from: Int = 0, to: Int = lines) {
            c.save()
            c.translate(x + left, y)
            c.scale(1 / SCALE, 1 / SCALE)
            val top = layout.getLineTop(from)
            c.translate(0f, -top.toFloat())
            if (from > 0 || to < lines) c.clipRect(-1000 * SCALE, top.toFloat(), layout.width + 1000 * SCALE, layout.getLineBottom(to - 1).toFloat())
            layout.draw(c)
            c.restore()
        }
    }

    /** How far a piece of a paragraph reaches above and below the line. */
    private class Piece(val start: Int, val end: Int, val ascent: Float, val descent: Float, val picture: Boolean)

    /** Makes the lines as high as Word does with the font of the document, whatever font is there in its place. */
    private class LineSpan(private val pieces: List<Piece>, private val look: ParaLook) : LineHeightSpan {
        override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
            val here = pieces.filter { it.start < end && it.end > start }.ifEmpty { pieces.takeLast(1) }
            var up = here.filter { !it.picture }.maxOfOrNull { it.ascent } ?: 0f
            var down = here.filter { !it.picture }.maxOfOrNull { it.descent } ?: 0f
            val font = up + down
            val picture = here.filter { it.picture }.maxOfOrNull { it.ascent } ?: 0f
            val exact = look.lineExactPt
            when {
                exact != null && !look.lineAtLeast && picture == 0f -> { up = exact * 0.8f; down = exact * 0.2f }
                exact != null -> { up = max(up, picture); up += max(0f, exact - up - down) }
                else -> {
                    val times = look.lineMultiple ?: 1f
                    if (times < 1f) up -= font * (1 - times) else down += font * (times - 1)
                    up = max(up, picture)
                }
            }
            fm.ascent = -(up * SCALE).roundToInt()
            fm.descent = (down * SCALE).roundToInt()
            fm.top = fm.ascent
            fm.bottom = fm.descent
            fm.leading = 0
        }
    }

    private class LookSpan(private val look: RunLook, private val face: Face, private val size: Float, private val ink: Int) : MetricAffectingSpan() {
        override fun updateMeasureState(p: TextPaint) {
            p.typeface = face.typeface
            p.textSize = if (look.vertical != 0) size * 0.65f else size
            p.textScaleX = face.wide
            if (look.vertical > 0) p.baselineShift -= (size * 0.35f).toInt()
            if (look.vertical < 0) p.baselineShift += (size * 0.14f).toInt()
            if (look.smallCaps) p.fontFeatureSettings = "smcp"
        }

        override fun updateDrawState(p: TextPaint) {
            updateMeasureState(p)
            val back = look.highlight
            p.color = look.color?.toInt() ?: if (back != null) inkOn(back) else ink
            p.isUnderlineText = look.underline
            p.isStrikeThruText = look.strike
            if (back != null) p.bgColor = back.toInt()
        }
    }

    /** The empty way to a tab stop, or the dots that lead there. */
    private class GapSpan(private val width: Int, private val leader: Char?) : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?) = width

        override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            if (leader == null) { canvas.drawText(" ", x, y.toFloat(), paint); return }
            val one = paint.measureText(leader.toString()).coerceAtLeast(1f)
            val n = floor(width / one).toInt() - 1
            // The dots of neighbouring lines stand below each other.
            if (n > 0) canvas.drawText(leader.toString().repeat(n), x + width - (n + 0.5f) * one, y.toFloat(), paint)
        }
    }

    private inner class PictureSpan(private val shown: LayoutItem.Picture, private val width: Float, private val height: Float) : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            if (fm != null) { fm.ascent = -(height * SCALE).toInt(); fm.top = fm.ascent; fm.descent = 0; fm.bottom = 0 }
            return (width * SCALE).toInt()
        }

        override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) =
            picture(canvas, shown, x, y - height * SCALE, width * SCALE, height * SCALE, SCALE)
    }

    // --- drawing ----------------------------------------------------------------------------------

    private val bitmaps = IdentityHashMap<ByteArray, Bitmap?>()

    /** Dots of a picture for every point on paper: 200 to the inch, fewer when there are very many pictures. */
    private val dots: Float by lazy {
        var area = 0.0
        fun add(items: List<LayoutItem>) {
            for (i in items) when (i) {
                is LayoutItem.Picture -> area += i.widthPt.toDouble() * i.heightPt
                is LayoutItem.Para -> i.runs.forEach { r -> r.picture?.let { area += it.widthPt.toDouble() * it.heightPt } }
                is LayoutItem.Table -> i.layout.rows.forEach { r -> r.cells.forEach { add(it.items) } }
                LayoutItem.PageBreak -> {}
            }
        }
        doc.sections.forEach { add(it.items) }
        val best = 200f / 72f
        if (area * best * best <= MAX_DOTS) best else max(0.7f, sqrt(MAX_DOTS / area).toFloat())
    }

    private fun picture(c: Canvas, p: LayoutItem.Picture, x: Float, y: Float, w: Float, h: Float, scale: Float = 1f) {
        val bytes = p.bytes
        val bitmap = if (bytes == null) null else bitmaps.getOrPut(bytes) { Pictures.decode(bytes, (max(w, h) / scale * dots).toInt().coerceIn(32, 3000), p.view) }
        val r = RectF(x, y, x + w, y + h)
        if (bitmap == null) {
            c.drawRect(r, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.LTGRAY; strokeWidth = 0.75f * scale })
            return
        }
        c.save()
        if (p.view.turned % 90f != 0f) c.rotate(p.view.turned, r.centerX(), r.centerY())
        c.drawBitmap(bitmap, null, r, Paint(Paint.FILTER_BITMAP_FLAG))
        c.restore()
    }

    private fun line(c: Canvas, b: BorderLine, x1: Float, y1: Float, x2: Float, y2: Float) =
        c.drawLine(x1, y1, x2, y2, Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = b.widthPt; color = b.color?.toInt() ?: INK; strokeCap = Paint.Cap.SQUARE })

    /** The background of a paragraph and the lines around it. */
    private fun frame(c: Canvas, look: ParaLook, x: Float, width: Float, top: Float, bottom: Float, open: Boolean, close: Boolean, between: Boolean) {
        val b = look.borders
        val l = x + min(look.indentLeft, look.indentLeft + look.firstLine) - (b?.left?.spacePt ?: 0f)
        val r = x + width - look.indentRight + (b?.right?.spacePt ?: 0f)
        val t = if (open) top - (b?.top?.spacePt ?: 0f) else top
        val e = if (close) bottom + (b?.bottom?.spacePt ?: 0f) else bottom
        look.fill?.let { c.drawRect(l, t, r, e, Paint().apply { color = it.toInt() }) }
        fun side(s: ParaBorder?, x1: Float, y1: Float, x2: Float, y2: Float) { s?.let { line(c, BorderLine(it.widthPt, it.color), x1, y1, x2, y2) } }
        if (open) side(b?.top, l, t, r, t)
        if (between) side(b?.between, l, t, r, t)
        if (close) side(b?.bottom, l, e, r, e)
        side(b?.left, l, t, l, e)
        side(b?.right, r, t, r, e)
    }

    /** What stands in for a font of Word on this phone: how much its letters are narrowed to take the same room, and how high the lines of the original are. */
    private class Face(val typeface: Typeface, val wide: Float, val ascent: Float, val descent: Float) {
        companion object {
            private class Font(val family: String, val wide: Float, val ascent: Float, val descent: Float)

            private val FONTS = listOf(
                listOf("calibri", "carlito", "candara", "corbel") to Font("sans-serif", 0.92f, 0.952f, 0.269f),
                listOf("aptos") to Font("sans-serif", 0.98f, 0.939f, 0.282f),
                listOf("arial narrow", "sans narrow") to Font("sans-serif-condensed", 0.93f, 0.935f, 0.212f),
                listOf("verdana", "dejavu sans") to Font("sans-serif", 1.13f, 1.005f, 0.21f),
                listOf("tahoma") to Font("sans-serif", 0.98f, 1f, 0.207f),
                listOf("segoe ui") to Font("sans-serif", 1f, 1.079f, 0.251f),
                listOf("century gothic") to Font("sans-serif", 1.06f, 1.006f, 0.22f),
                listOf("courier", "consolas", "mono", "menlo", "lucida console") to Font("monospace", 1f, 0.833f, 0.3f),
                listOf("comic") to Font("casual", 1f, 1.102f, 0.291f),
                listOf("script", "brush", "handwriting") to Font("cursive", 1f, 0.95f, 0.3f),
                listOf("cambria", "caladea", "constantia") to Font("serif", 0.86f, 0.95f, 0.222f),
                listOf("garamond") to Font("serif", 0.78f, 0.862f, 0.263f),
                listOf("georgia") to Font("serif", 0.93f, 0.917f, 0.219f),
                listOf("palatino", "antiqua", "century", "bookman", "minion") to Font("serif", 0.9f, 0.923f, 0.283f),
                listOf("arial", "helvetica", "liberation sans", "arimo") to Font("sans-serif", 1f, 0.905f, 0.245f),
                listOf("noto serif") to Font("serif", 1f, 1.069f, 0.293f),
                listOf("sans") to Font("sans-serif", 1f, 0.928f, 0.245f),
                listOf("times", "serif", "tinos", "roman") to Font("serif", 0.84f, 0.891f, 0.258f),
            )
            private val WORD = FONTS.last().second
            private val OTHER = Font("sans-serif", 1f, 0.928f, 0.245f)
            private val faces = HashMap<Triple<String?, Boolean, Boolean>, Face>()

            fun of(look: RunLook): Face = synchronized(faces) {
                faces.getOrPut(Triple(look.font, look.bold, look.italic)) {
                    val name = look.font?.lowercase()
                    // Without a name Word takes Times New Roman.
                    val font = if (name == null) WORD else FONTS.firstOrNull { (names, _) -> names.any { it in name } }?.second ?: OTHER
                    val style = if (look.bold && look.italic) Typeface.BOLD_ITALIC else if (look.bold) Typeface.BOLD else if (look.italic) Typeface.ITALIC else Typeface.NORMAL
                    Face(Typeface.create(font.family, style), font.wide, font.ascent, font.descent)
                }
            }
        }
    }

    private companion object {
        /** Android measures text in whole pixels; ten to a point are fine enough. */
        const val SCALE = 10f
        const val DEFAULT_SIZE = 10f
        const val DEFAULT_TAB = 36f
        const val NOTE_GAP = 12f

        /** What a wide table leaves free at the edge of the paper. */
        const val EDGE = 14f
        const val MAX_DOTS = 40_000_000.0

        /** Stands for a tab: Android would move a real one to stops of its own. A line may end behind it. */
        const val TAB = '\u2001'
        val INK = Color.rgb(17, 17, 17)

        /** Text without a colour of its own is white on a dark background. */
        fun inkOn(fill: Long?): Int {
            if (fill == null) return INK
            val c = fill.toInt()
            val light = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255
            return if (light < 0.38) Color.WHITE else INK
        }
    }
}
