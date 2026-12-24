package com.office.app.export

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.office.app.ui.slides.SlidePainter
import com.office.app.ui.slides.SlidePictures
import com.office.core.docx.LayoutItem
import com.office.core.docx.LayoutSection
import com.office.core.docx.PageField
import com.office.core.docx.PageSetup
import com.office.core.docx.PaperDocument
import com.office.core.docx.PicturePlace
import com.office.core.pptx.SlideShape
import com.office.core.text.Alignment
import com.office.core.text.BorderLine
import com.office.core.text.ParaBorder
import com.office.core.text.ParaLook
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
    internal inner class Page(val setup: PageSetup, val number: Int, val first: Boolean) {
        /** What is under the text, and the text. */
        val behind = ArrayList<(Canvas) -> Unit>()
        val ops = ArrayList<(Canvas) -> Unit>()

        /** Pictures and shapes at places of their own, with the numbers that say which one lies above the others. */
        val under = ArrayList<Pair<Long, (Canvas) -> Unit>>()
        val over = ArrayList<Pair<Long, (Canvas) -> Unit>>()
        val around = Obstacles()

        /** How far the text is moved down because it does not fill the page. */
        var shift = 0f
        var top = setup.top
        var bottom = setup.height - setup.bottom

        /** The footnotes. */
        val notes = ArrayList<Stack>()
        var notesHeight = 0f
    }

    /** Calls [page] for every page with its size and what draws it. */
    fun draw(page: (width: Int, height: Int, draw: (Canvas) -> Unit) -> Unit) {
        val counted = doc.sections.any { s -> s.items.any { it is LayoutItem.Para && it.runs.any { r -> r.field == PageField.COUNT } } }
        var pages = laid(0)
        if (counted) pages = laid(pages.size)
        for (p in pages) page(p.setup.width.roundToInt(), p.setup.height.roundToInt()) { c -> drawPage(p, pages.size, c) }
    }

    fun count(): Int = laid(0).size

    /** All pages, of which there are [count] when that is known. */
    private fun laid(count: Int): List<Page> {
        // Text also goes around things that belong to a paragraph further down on the same page: it is laid out again when there are some.
        var early = emptyMap<Int, List<LayoutItem.Picture>>()
        var pages = emptyList<Page>()
        for (i in 0 until 4) {
            val flow = Flow(count, early)
            pages = flow.pages()
            if (flow.found == early) break
            early = flow.found
        }
        return pages
    }

    private fun drawPage(p: Page, count: Int, c: Canvas) {
        val numbers = { f: PageField -> if (f == PageField.NUMBER) p.setup.number(p.number) else count.toString() }
        val width = p.setup.width - p.setup.left - p.setup.right
        val header = header(p, numbers)
        val (footer, footerTop) = footer(p, numbers)
        p.setup.fill?.let { c.drawRect(0f, 0f, p.setup.width, p.setup.height, Paint().apply { color = it.toInt() }) }
        if (p.setup.frame?.behind == true) around(p, header, footer, c)
        // All of the text on the page lies above its header and footer.
        header.draw(c, p.setup.left, p.setup.headerAt)
        footer.draw(c, p.setup.left, footerTop)
        c.save()
        c.translate(0f, p.shift)
        for ((_, op) in p.under.sortedBy { it.first }) op(c)
        p.behind.forEach { it(c) }
        p.ops.forEach { it(c) }
        c.restore()
        if (p.notes.isNotEmpty()) {
            var y = p.bottom - p.notesHeight
            line(c, BorderLine(0.5f, null), p.setup.left, y + NOTE_GAP / 2, p.setup.left + min(144f, width), y + NOTE_GAP / 2)
            y += NOTE_GAP
            for (n in p.notes) { n.draw(c, p.setup.left, y); y += n.height }
        }
        c.save()
        c.translate(0f, p.shift)
        for ((_, op) in p.over.sortedBy { it.first }) op(c)
        c.restore()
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

    private fun header(p: Page, numbers: (PageField) -> String) = furniture(p.setup.header(p.number, p.first), p.setup, numbers, p.setup.headerAt)

    /** The footer with the place where it begins, which depends on how high it is. */
    private fun footer(p: Page, numbers: (PageField) -> String): Pair<Stack, Float> {
        val items = p.setup.footer(p.number, p.first)
        val s = furniture(items, p.setup, numbers, 0f)
        val top = p.setup.height - p.setup.footerAt - s.height
        return (if (items.any { it.floats }) furniture(items, p.setup, numbers, top) else s) to top
    }

    private fun furniture(items: List<LayoutItem>, setup: PageSetup, numbers: (PageField) -> String, at: Float) =
        Stack(items, setup.width - setup.left - setup.right, numbers, inkOn(setup.fill), tables = setup.width - setup.left - EDGE, page = setup, at = at)

    private val painter by lazy { SlidePainter(SlidePictures(), dots) }

    override fun shapes(c: Canvas, shapes: List<SlideShape>, numbers: (PageField) -> String, ink: Int) =
        painter.shapes(c, shapes, ink) { items, width, color -> Stack(items, width, numbers, color) }

    // --- the way through the pages -----------------------------------------------------------------

    /** [early] are the pictures on the single pages that the text above their own paragraphs goes around as well. */
    private inner class Flow(private val count: Int, private val early: Map<Int, List<LayoutItem.Picture>>) {
        /** Those that turned out to be such ones. */
        val found = HashMap<Int, List<LayoutItem.Picture>>()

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
            while (rest.isNotEmpty()) newPage(hard = false)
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
            val header = header(page, numbers)
            val (footer, footerTop) = footer(page, numbers)
            if (!header.empty) page.top = max(page.top, setup.headerAt + header.height)
            if (!footer.empty) page.bottom = min(page.bottom, footerTop)
            header.reserve(page.around)
            footer.reserve(page.around)
            for (p in early[pages.size].orEmpty().map { grown(it, numbers, setup) }) page.around.add(placed(p, setup, setup.left, columnWidth, page.top), p.place!!)
            // However tall they are, some of the page is left for the text.
            if (page.bottom - page.top < 72f) { page.top = setup.top; page.bottom = max(setup.height - setup.bottom, setup.top + 72f) }
            pages += page
            y = page.top
            column = 0
            columnTop = y
            lowest = y
            atTop = true
            wanted = hard
            // Tables that began on the page before go on at the top of this one.
            val going = rest.toList()
            rest.clear()
            for (r in going) divide(r.table, r.left, y, r.from, r.place)
        }

        /** What is left of a table that stands at a place of its own and did not fit on its page. */
        private inner class Rest(val table: TableBlock, val left: Float, val from: Float, val place: PicturePlace)

        private val rest = ArrayList<Rest>()

        /** Puts as much of a table as fits at ([left], [top]), from [from] on; the text goes around it on every page. */
        private fun divide(t: TableBlock, left: Float, top: Float, from: Float, place: PicturePlace, around: Boolean = true) {
            val head = t.headHeight
            val again = if (from > 0f && head > 0f && head < (page.bottom - page.top) / 2) head else 0f
            val fresh = top < page.top + 1f
            val to = part(t, from, again, 0f, page.bottom - page.notesHeight - top, !fresh) ?: from
            if (to > from) {
                if (again > 0f) page.over += place.order to { c -> t.draw(c, left, top, 0f, again) }
                page.over += place.order to { c -> t.draw(c, left, top + again, from, to) }
                if (around) page.around.add(RectF(left, top, left + t.width, top + again + (to - from)), place)
                atTop = false
            }
            if (to < t.height - 0.5f) rest += Rest(t, left, to, place)
        }

        /** Where the part of a table ends that begins at [from] and has [free] room, or null when it should begin on the next page. */
        private fun part(t: TableBlock, from: Float, again: Float, more: Float, free: Float, mayMove: Boolean): Float? {
            val whole = page.bottom - page.top - again
            if (t.height - from + again + (if (more < whole / 2) more else 0f) <= free + 0.5f) return t.height
            // Rows that belong together go to the next page together, when they have room there.
            val kept = t.cut(from, free - again, keep = true)
            val cut = if (kept > from + 0.5f) kept else if (mayMove && t.together(from) - from <= whole) 0f else t.cut(from, free - again)
            return if (cut > from + 0.5f) cut else if (mayMove) null else min(t.height, from + max(free - again, 20f))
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
            fun table(i: Int) = tables.getOrPut(i) { TableBlock((items[i] as LayoutItem.Table).let { t -> t.place?.let { inText(t) } ?: t.layout }, columnWidth, numbers, if (setup.columns == 1) setup.width - setup.left - EDGE else columnWidth, ink) }
            fun gap(i: Int): Float {
                val a = (items.above(i) as? LayoutItem.Para)?.look
                val b = (items[i] as? LayoutItem.Para)?.look
                return if (a != null && b != null) spaceBetween(a, b) else (a?.spaceAfter ?: 0f) + (b?.spaceBefore ?: 0f)
            }
            // They go where the paragraph goes that they belong to.
            val waiting = ArrayList<LayoutItem.Picture>()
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
                                if (it.floats) { j++; continue }
                                if (j > i) need += gap(j)
                                if (it is LayoutItem.Para && it.look.keepNext && j - i < 12) { need += block(j).height; j++ }
                                else { need += if (it is LayoutItem.Para) block(j).least else if (it is LayoutItem.Table) max(table(j).least, table(j).together(0f)).takeIf { it < page.bottom - page.top - need } ?: table(j).least else 0f; break }
                            }
                            if (need > room && need < page.bottom - page.top) next()
                        }
                        val above = (items.above(i) as? LayoutItem.Para)?.look
                        val below = (items.below(i) as? LayoutItem.Para)?.look
                        fun space() = if (atTop) (if (wanted) item.look.spaceBefore else 0f) else gap(i)
                        if (waiting.isNotEmpty()) {
                            if (!atTop && space() + block(i).least > room) next()
                            // A paragraph that has to go below something takes them with it.
                            val first = block(i).bottom(0)
                            place(waiting) { max(0f, max(space(), page.around.clear(x, x + columnWidth, y + space(), first) - y) - item.look.spaceBefore) }
                        }
                        text(block(i), item, space(), above, below)
                    }
                    is LayoutItem.Table -> if (item.place != null && (setup.columns == 1 || standsAlone(item, waiting))) waiting += boxed(item, numbers, setup) else {
                        val t = table(i)
                        if (waiting.isNotEmpty()) place(waiting) { 0f }
                        // One that is too long for its place begins there all the same.
                        item.place?.let { p ->
                            val top = placed(boxed(item, numbers, setup), setup, x, columnWidth, y).top
                            if (top > y && top + t.least <= page.bottom && (p.yFrom != PicturePlace.From.TEXT || !atTop)) y = top
                        }
                        // Its last rows may have to stay with the text below it.
                        val more = if (t.keepNext && i < items.lastIndex) gap(i + 1) + when (items[i + 1]) { is LayoutItem.Para -> block(i + 1).least; is LayoutItem.Table -> table(i + 1).least; else -> 0f } else 0f
                        table(t, gap(i), more)
                    }
                    is LayoutItem.Picture -> if (item.place != null) waiting += item
                    LayoutItem.PageBreak -> {}
                }
            }
            if (waiting.isNotEmpty()) place(waiting) { 0f }
            lowest = max(lowest, y)
            y = lowest
        }

        /** Whether a table has room at its place; a longer one is divided between pages like any other. */
        private fun standsAlone(t: LayoutItem.Table, before: List<LayoutItem.Picture>): Boolean {
            val box = boxed(t, numbers, setup)
            if (t.place!!.yFrom != PicturePlace.From.TEXT) return placed(box, setup, x, columnWidth, y).let { it.top + box.heightPt <= setup.height }
            return max(0f, t.place!!.y) + box.heightPt <= room || before.isNotEmpty() && box.heightPt < page.bottom - page.top
        }

        /** The layout of a table that should stand at a place of its own but has become part of the text. */
        private fun inText(t: LayoutItem.Table) = t.layout.copy(alignment = Alignment.START, indentPt = placed(boxed(t, numbers, setup), setup, x, columnWidth, y).left - x)

        private fun sameFrame(a: ParaLook?, b: ParaLook) =
            a != null && a.fill == b.fill && a.borders == b.borders && a.indentLeft == b.indentLeft && a.indentRight == b.indentRight && (b.fill != null || b.borders != null)

        private fun text(made: TextBlock, p: LayoutItem.Para, gap: Float, above: ParaLook?, below: ParaLook?) {
            var block = made
            var space = gap
            if (!atTop && space + block.least > room) { next(); space = 0f }
            var from0 = y
            y += space
            var line = 0
            // The lines that are not on a page yet go around what stands on this one.
            fun around(): TextBlock = if (page.around.none && block.beside == null) made
                else page.around.beside(p, made, x, columnWidth, y, line, block.beside.takeIf { line > 0 }) { TextBlock(p, columnWidth, inkOn(p.look.fill, ink), numbers, it) }
            block = around()
            while (true) {
                var to = line
                var height = 0f
                var notes = 0f
                var end = Float.MAX_VALUE
                if (!page.around.none) {
                    // The line may have to go below something, or stop above it.
                    val first = block.bottom(line) - block.bottom(line - 1)
                    val at = page.around.clear(x, x + columnWidth, y, first)
                    if (at > y && at + first > page.bottom - page.notesHeight + 0.5f && !atTop) { next(); block = around(); from0 = y; continue }
                    if (at > y) { y = at; if (line == 0) from0 = y }
                    end = page.around.next(x, x + columnWidth, y) - y
                }
                val free = room
                while (to < block.lines) {
                    val h = block.bottom(to) - block.bottom(to - 1)
                    if (to > line && height + h > end + 0.5f) break
                    val n = block.notes(to).sumOf { note(it).height.toDouble() }.toFloat().let { if (it > 0f && page.notes.isEmpty() && notes == 0f) it + NOTE_GAP else it }
                    if (height + h + notes + n > free + 0.5f) break
                    height += h
                    notes += n
                    to++
                }
                val stopped = to < block.lines && height + (block.bottom(to) - block.bottom(to - 1)) > end + 0.5f
                if (to < block.lines && !stopped) {
                    // No line stays alone at the end or the beginning of a page.
                    val look = p.look
                    if (look.keepLines && !atTop && line == 0) to = 0
                    if (look.widowControl) {
                        if (block.lines - to == 1 && to - line > (if (line == 0) 2 else 1)) to--
                        if (line == 0 && to == 1 && block.lines > 1 && !atTop) to = 0
                    }
                    if (to <= line) {
                        if (!atTop) { next(); block = around(); from0 = y; continue }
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
                if (!stopped) { next(); block = around() }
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

        /** With [more] below it that has to be on the page of its last rows. */
        private fun table(t: TableBlock, gap: Float, more: Float) {
            var space = if (atTop) 0f else gap
            val head = t.headHeight
            while (true) {
                // Beside a picture there is no room for a table.
                if (!page.around.none) y = max(y, page.around.clearTable(x, x + columnWidth, y + space) - space)
                if (atTop || space + t.least <= room) break
                next()
                space = 0f
            }
            y += space
            var from = 0f
            while (true) {
                val again = if (from > 0f && head > 0f && head < (page.bottom - page.top) / 2) head else 0f
                if (!page.around.none) y = max(y, page.around.clearTable(x, x + columnWidth, y))
                val to = part(t, from, again, more, room, !atTop) ?: run { next(); null } ?: continue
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

        /** Puts pictures and shapes on the page that belong to a paragraph which begins [below] this place. */
        private fun place(waiting: MutableList<LayoutItem.Picture>, below: () -> Float) {
            val all = waiting.map { grown(it, numbers, setup) }
            // They go to the next page together with their paragraph when there is no room for them here.
            if (!atTop && all.any { p ->
                    val place = p.place!!
                    !(setup.columns == 1 && p.isTable) && place.wrap != PicturePlace.Wrap.NONE && place.yFrom == PicturePlace.From.TEXT && place.yAlign == null && place.y >= 0f && p.shownHeight + place.y + below() > room && p.shownHeight < page.bottom - page.top
                }) next()
            val here = pages.size - 1
            val on = numbersOf(page)
            val color = ink
            for ((i, p) in all.withIndex()) {
                val place = p.place!!
                val mayDivide = setup.columns == 1 && p.isTable
                val r = placed(p, setup, x, columnWidth, y + below(), mayDivide)
                if (mayDivide && r.bottom > (if (place.yFrom == PicturePlace.From.TEXT) page.bottom - page.notesHeight else setup.height) + 0.5f) {
                    val known = waiting[i] in early[here].orEmpty()
                    if (place.yFrom != PicturePlace.From.TEXT && r.top < y - 1f) found[here] = found[here].orEmpty() + waiting[i]
                    divide(tableIn(p, r.width(), on, color), r.left, r.top, 0f, place, !known)
                    continue
                }
                val op = { c: Canvas -> picture(c, p, r.left, r.top, r.width(), r.height(), numbers = on, ink = color) }
                (if (place.behind) page.under else page.over) += place.order to op
                if (place.wrap == PicturePlace.Wrap.NONE) continue
                val known = waiting[i] in early[here].orEmpty()
                if (!known) page.around.add(r, place)
                if (place.yFrom != PicturePlace.From.TEXT && r.top < y - 1f && r.bottom > page.top) found[here] = found[here].orEmpty() + waiting[i]
            }
            waiting.clear()
            if (!doc.besideParts) while (rest.isNotEmpty()) newPage(hard = false)
        }

        private val LayoutItem.Picture.isTable: Boolean get() = (shapes.singleOrNull() as? SlideShape.Words)?.items?.singleOrNull() is LayoutItem.Table

        private fun tableIn(p: LayoutItem.Picture, width: Float, numbers: (PageField) -> String, ink: Int) =
            TableBlock(((p.shapes.single() as SlideShape.Words).items.single() as LayoutItem.Table).layout, width, numbers, width, ink)

        private fun numbersOf(p: Page) = { f: PageField -> if (f == PageField.NUMBER) p.setup.number(p.number) else count.toString() }
    }

    /** Dots of a picture for every point on paper: 200 to the inch, fewer when there are very many pictures. */
    override val dots: Float by lazy {
        var area = 0.0
        fun add(items: List<LayoutItem>) {
            for (i in items) when (i) {
                is LayoutItem.Picture -> if (i.shapes.isEmpty() || i.shapes.any { it is SlideShape.Picture }) area += i.widthPt.toDouble() * i.heightPt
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
