package com.office.app.export

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.office.core.docx.LayoutItem
import com.office.core.docx.LayoutSection
import com.office.core.docx.PageField
import com.office.core.docx.PageSetup
import com.office.core.docx.PaperDocument
import com.office.core.docx.PicturePlace
import com.office.core.text.BorderLine
import com.office.core.text.ParaBorder
import com.office.core.text.ParaLook
import kotlin.math.ceil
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
) : Typesetter(spaceBetween) {
    class Page(val setup: PageSetup, val number: Int, val first: Boolean) {
        /** What is under the text, the text, and the footnotes. */
        val behind = ArrayList<(Canvas) -> Unit>()
        val ops = ArrayList<(Canvas) -> Unit>()

        /** How far the text is moved down because it does not fill the page. */
        var shift = 0f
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
        p.setup.fill?.let { c.drawRect(0f, 0f, p.setup.width, p.setup.height, Paint().apply { color = it.toInt() }) }
        if (p.setup.frame?.behind == true) around(p, header, footer, c)
        header.floats(c, p.setup, p.setup.headerAt, behind = true)
        footer.floats(c, p.setup, footerTop, behind = true)
        c.save()
        c.translate(0f, p.shift)
        p.behind.forEach { it(c) }
        c.restore()
        header.draw(c, p.setup.left, p.setup.headerAt)
        footer.draw(c, p.setup.left, footerTop)
        c.save()
        c.translate(0f, p.shift)
        p.ops.forEach { it(c) }
        c.restore()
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
        if (p.setup.frame?.behind == false) around(p, header, footer, c)
    }

    /** The lines around a page. */
    private fun around(p: Page, header: Stack, footer: Stack, c: Canvas) {
        val f = p.setup.frame?.takeIf { it.on(p.first) } ?: return
        val s = p.setup
        val b = f.lines
        fun space(side: ParaBorder?) = side?.spacePt ?: 0f
        val x1: Float
        val y1: Float
        val x2: Float
        val y2: Float
        if (f.fromPaper) {
            // Measured to the outside of the lines, which are drawn outside of these places.
            x1 = space(b.left) + (b.left?.line?.widthPt ?: 0f)
            y1 = space(b.top) + (b.top?.line?.widthPt ?: 0f)
            x2 = s.width - space(b.right) - (b.right?.line?.widthPt ?: 0f)
            y2 = s.height - space(b.bottom) - (b.bottom?.line?.widthPt ?: 0f)
        } else {
            x1 = s.left - space(b.left)
            y1 = (if (f.roundHeader && !header.empty) min(s.headerAt, p.top) else p.top) - space(b.top)
            x2 = s.width - s.right + space(b.right)
            y2 = (if (f.roundFooter && !footer.empty) max(s.height - s.footerAt, p.bottom) else p.bottom) + space(b.bottom)
        }
        side(c, b.top, x1, y1, x2, y1, b.left, b.right)
        side(c, b.right, x2, y1, x2, y2)
        side(c, b.bottom, x2, y2, x1, y2, b.right, b.left)
        side(c, b.left, x1, y2, x1, y1)
    }

    /** A header or footer. */
    private fun furniture(items: List<LayoutItem>, setup: PageSetup, numbers: (PageField) -> String) =
        Stack(items, setup.width - setup.left - setup.right, numbers, inkOn(setup.fill), tables = setup.width - setup.left - EDGE)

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

        private val ink get() = inkOn(setup.fill)
        private val columnWidth get() = ((setup.width - setup.left - setup.right) - setup.columnGap * (setup.columns - 1)) / setup.columns
        private val x get() = setup.left + column * (columnWidth + setup.columnGap)
        private val room get() = page.bottom - page.notesHeight - y

        fun pages(): List<Page> {
            for ((i, s) in doc.sections.withIndex()) section(s, i == 0)
            if (pages.isNotEmpty()) ended()
            return pages
        }

        /** Nothing more comes on this page. */
        private fun ended() {
            if (setup.vAlign == 0 || setup.columns > 1) return
            val free = page.bottom - page.notesHeight - max(y, lowest)
            if (free > 0f) page.shift = if (setup.vAlign == 1) free / 2 else free
        }

        private fun section(s: LayoutSection, first: Boolean) {
            val before = if (first) null else setup
            val turns = before == null || !s.page.continues || s.page.width != before.width || s.page.height != before.height || breakPending
            if (before != null && turns) ended()
            setup = s.page
            if (turns) {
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
            if (!first) ended()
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
            val tables = HashMap<Int, TableBlock>()
            fun block(i: Int) = blocks.getOrPut(i) { (items[i] as LayoutItem.Para).let { TextBlock(it, columnWidth, inkOn(it.look.fill, ink), numbers) } }
            fun table(i: Int) = tables.getOrPut(i) { TableBlock((items[i] as LayoutItem.Table).layout, columnWidth, numbers, if (setup.columns == 1) setup.width - setup.left - EDGE else columnWidth, ink) }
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
                                else { need += if (it is LayoutItem.Para) block(j).least else if (it is LayoutItem.Table) max(table(j).least, table(j).together(0f)).takeIf { it < page.bottom - page.top - need } ?: table(j).least else 0f; break }
                            }
                            if (need > room && need < page.bottom - page.top) next()
                        }
                        val above = (items.getOrNull(i - 1) as? LayoutItem.Para)?.look
                        val below = (items.getOrNull(i + 1) as? LayoutItem.Para)?.look
                        text(block(i), item, if (atTop) (if (wanted) item.look.spaceBefore else 0f) else gap(i), above, below)
                    }
                    is LayoutItem.Table -> {
                        val t = table(i)
                        // Its last rows may have to stay with the text below it.
                        val more = if (t.keepNext && i < items.lastIndex) gap(i + 1) + when (items[i + 1]) { is LayoutItem.Para -> block(i + 1).least; is LayoutItem.Table -> table(i + 1).least; else -> 0f } else 0f
                        table(t, gap(i), more)
                    }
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

        private fun note(id: Int) = Stack(doc.notes[id].orEmpty(), setup.width - setup.left - setup.right, numbers, ink)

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
            return TextBlock(p, columnWidth, inkOn(p.look.fill, ink), numbers, left, right)
        }

        /** With [more] below it that has to be on the page of its last rows. */
        private fun table(t: TableBlock, gap: Float, more: Float) {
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
                val whole = page.bottom - page.top - again
                val to = if (rest + again + (if (more < whole / 2) more else 0f) <= room + 0.5f) t.height else {
                    // Rows that belong together go to the next page together, when they have room there.
                    val kept = t.cut(from, room - again, keep = true)
                    val cut = if (kept > from + 0.5f) kept else if (!atTop && t.together(from) - from <= whole) 0f else t.cut(from, room - again)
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

    /** Dots of a picture for every point on paper: 200 to the inch, fewer when there are very many pictures. */
    override val dots: Float by lazy {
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

    private companion object {
        const val NOTE_GAP = 12f

        /** What a wide table leaves free at the edge of the paper. */
        const val EDGE = 14f
        const val MAX_DOTS = 40_000_000.0
    }
}
