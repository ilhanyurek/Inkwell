package com.office.app.export

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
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
import com.office.core.docx.LayoutCell
import com.office.core.docx.LayoutItem
import com.office.core.docx.LayoutRun
import com.office.core.docx.PageField
import com.office.core.docx.PageSetup
import com.office.core.docx.PicturePlace
import com.office.core.docx.TableLayout
import com.office.core.drawing.Fill
import com.office.core.drawing.ShapeLook
import com.office.core.drawing.Stroke
import com.office.core.pptx.Frame
import com.office.core.pptx.SlideShape
import com.office.core.pptx.TextPlace
import com.office.core.text.Alignment
import com.office.core.text.BorderLine
import com.office.core.text.ParaBorder
import com.office.core.text.ParaLook
import com.office.core.text.RunLook
import com.office.core.text.TabStop
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Lays paragraphs, tables and pictures out and draws them, on the pages of a document as well as in the boxes of a slide.
 * All lengths and places are in points.
 */
internal abstract class Typesetter(
    private val spaceBetween: (ParaLook, ParaLook) -> Float,
    /** The way between two tab stops that nobody has set. */
    private val defaultTab: Float = 36f,
    /** Text on slides: no space above the first and below the last paragraph, and wide lines have their space above them. */
    private val onSlide: Boolean = false,
) {
    /** What letters are painted with that have more than one colour, for a line [w] wide and [h] high. */
    protected open fun shader(fill: Fill, w: Float, h: Float): Shader? = null

    /** Where a picture goes that is placed on the page or next to text that begins at ([x], [y]) and is [width] wide. One that is [divided] may end below the page. */
    fun placed(p: LayoutItem.Picture, setup: PageSetup, x: Float, width: Float, y: Float, divided: Boolean = false): RectF {
        val place = p.place!!
        val left = when (place.xFrom) {
            PicturePlace.From.PAGE -> along(0f, setup.width, p.shownWidth, place.x, place.xAlign, place.xPart)
            PicturePlace.From.MARGIN -> along(setup.left, setup.width - setup.left - setup.right, p.shownWidth, place.x, place.xAlign, place.xPart)
            PicturePlace.From.BEFORE -> along(0f, setup.left, p.shownWidth, place.x, place.xAlign, place.xPart)
            PicturePlace.From.AFTER -> along(setup.width - setup.right, setup.right, p.shownWidth, place.x, place.xAlign, place.xPart)
            PicturePlace.From.TEXT -> along(x, width, p.shownWidth, place.x, place.xAlign, place.xPart)
        }
        val top = when (place.yFrom) {
            PicturePlace.From.PAGE -> along(0f, setup.height, p.shownHeight, place.y, place.yAlign, place.yPart)
            PicturePlace.From.MARGIN -> along(setup.top, setup.height - setup.top - setup.bottom, p.shownHeight, place.y, place.yAlign, place.yPart)
            PicturePlace.From.BEFORE -> along(0f, setup.top, p.shownHeight, place.y, place.yAlign, place.yPart)
            PicturePlace.From.AFTER -> along(setup.height - setup.bottom, setup.bottom, p.shownHeight, place.y, place.yAlign, place.yPart)
            // What belongs to a line of the text is not moved off the paper.
            PicturePlace.From.TEXT -> (y + if (place.yAlign == null) place.y else 0f).let { if (!divided && it + p.shownHeight > setup.height) max(min(it, 0f), setup.height - p.shownHeight) else it }
        }
        val shown = if (place.onPaper) max(top, 0f) else top
        return RectF(left, shown, left + p.shownWidth, shown + p.shownHeight)
    }

    private fun along(from: Float, size: Float, own: Float, offset: Float, align: Alignment?, part: Float? = null) = when (align) {
        null -> from + offset + (part ?: 0f) * size
        Alignment.CENTER -> from + (size - own) / 2
        Alignment.END -> from + size - own
        else -> from
    }

    /** Things at places of their own that the text goes around. */
    inner class Obstacles {
        private inner class One(val box: RectF, val lines: Boolean, private val side: PicturePlace.Side, /** The points of its edge, where that is no box, and the room beside it. */ private val edge: List<PointF>? = null, private val gap: Edge? = null) {
            private fun between(y: Float, height: Float) = box.bottom > y + 0.5f && box.top < y + height - 0.5f

            /** How far it reaches to the left and the right beside something [height] high at [y]; null when it is not there. */
            fun reach(y: Float, height: Float): Pair<Float, Float>? {
                if (!between(y, height)) return null
                val all = edge ?: return box.left to box.right
                val top = y - gap!!.bottom
                val bottom = y + height + gap.top
                var (l, r) = Float.MAX_VALUE to -Float.MAX_VALUE
                fun see(x: Float) { l = min(l, x); r = max(r, x) }
                for ((i, a) in all.withIndex()) {
                    val b = all[(i + 1) % all.size]
                    if (a.y in top..bottom) see(a.x)
                    for (at in floatArrayOf(top, bottom)) if (at > min(a.y, b.y) && at < max(a.y, b.y)) see(a.x + (b.x - a.x) * (at - a.y) / (b.y - a.y))
                }
                return if (l > r) null else l - gap.left to r + gap.right
            }

            fun touches(x: Float, right: Float) = box.right > x + 0.5f && box.left < right - 0.5f

            /** What the text has to leave free when it only goes along one side. */
            fun closed(at: Pair<Float, Float>, x: Float, right: Float): Pair<Float, Float> = when (side) {
                PicturePlace.Side.BOTH -> at
                PicturePlace.Side.LEFT -> at.first to right
                PicturePlace.Side.RIGHT -> x to at.second
                PicturePlace.Side.LARGEST -> if (at.first - x >= right - at.second) at.first to right else x to at.second
            }

            /** The first place below [y] where it may no longer be in the way. */
            fun below(y: Float) = if (edge == null) box.bottom else min(y + STEP, box.bottom)

            /** The places from [y] on where it may get in the way. */
            fun tops(y: Float): List<Float> {
                if (box.bottom <= y + 0.5f) return emptyList()
                if (edge == null) return if (box.top >= y - 0.5f) listOf(box.top) else emptyList()
                val from = max(y, box.top)
                return List(((box.bottom - from) / STEP).toInt() + 1) { from + it * STEP }
            }
        }

        private inner class Edge(val left: Float, val top: Float, val right: Float, val bottom: Float)

        private val all = ArrayList<One>()
        val none: Boolean get() = all.isEmpty()

        /** Something that stands at [r] with the room that its [place] leaves around it. */
        fun add(r: RectF, place: PicturePlace) {
            if (place.wrap == PicturePlace.Wrap.NONE) return
            val edge = place.edge?.map { (x, y) -> PointF(r.left + x * r.width(), r.top + y * r.height()) }
            val seen = if (edge == null) r else RectF(edge.minOf { it.x }, edge.minOf { it.y }, edge.maxOf { it.x }, edge.maxOf { it.y })
            val room = RectF(seen.left - place.left, seen.top - place.top, seen.right + place.right, seen.bottom + place.bottom)
            all += One(room, place.wrap == PicturePlace.Wrap.LINES, place.side, edge, edge?.let { Edge(place.left, place.top, place.right, place.bottom) })
        }

        /** Where something [height] high has room at [y] between [x] and [right], from one side to the other. */
        private fun rooms(x: Float, right: Float, y: Float, height: Float): List<Pair<Float, Float>> {
            val here = all.mapNotNull { o -> o.reach(y, height)?.takeIf { (l, r) -> r > x + 0.5f && l < right - 0.5f }?.let { o to it } }
            if (here.isEmpty()) return listOf(x to right)
            if (here.any { it.first.lines }) return emptyList()
            val out = ArrayList<Pair<Float, Float>>()
            var from = x
            for ((l, r) in here.map { (o, at) -> o.closed(at, x, right) }.sortedBy { it.first } + (right to right)) {
                if (l - from >= BESIDE) out += from to l
                from = max(from, r)
            }
            return out
        }

        /** The first place from [y] on where something [height] high has room between [x] and [right]. */
        fun clear(x: Float, right: Float, y: Float, height: Float): Float {
            var at = y
            for (i in 0..5000) {
                if (rooms(x, right, at, height).isNotEmpty()) return at
                at = all.filter { it.touches(x, right) && it.reach(at, height) != null }.minOfOrNull { it.below(at) }?.takeIf { it > at } ?: return at
            }
            return at
        }

        /** Where the next thing below [y] begins that no line can stand beside. */
        fun next(x: Float, right: Float, y: Float): Float = all.filter { it.touches(x, right) }.flatMap { it.tops(y) }.sorted().firstOrNull { rooms(x, right, it, STEP).isEmpty() } ?: Float.MAX_VALUE

        /** The same as [clear] for a table, which stands beside nothing. */
        fun clearTable(x: Float, right: Float, y: Float): Float {
            var at = y
            for (i in 0..all.size) at = all.filter { it.touches(x, right) && it.box.bottom > at + 0.5f && it.box.top < at + 10f }.maxOfOrNull { it.box.bottom } ?: break
            return at
        }

        /** A paragraph whose line [first] is at [y] with its lines made shorter where something stands beside them; those above [first] stay as they are in [above]. */
        fun beside(p: LayoutItem.Para, block: TextBlock, x: Float, width: Float, y: Float, first: Int = 0, above: Beside? = null, make: (Beside) -> TextBlock): TextBlock {
            val right = x + width
            val here = all.filter { it.touches(x, right) && it.box.bottom > y }
            if (here.isEmpty() && above == null || p.text.isEmpty() && p.runs.isEmpty()) return block
            val h = block.height / block.lines
            val end = here.maxOfOrNull { it.box.bottom } ?: y
            val before = MutableList(first) { above?.left?.getOrNull(it) ?: 0f }
            val behind = MutableList(first) { above?.right?.getOrNull(it) ?: 0f }
            val joined = MutableList(first) { above?.joined?.getOrNull(it) ?: false }
            var at = y
            while (at < end && before.size < 400) {
                at = clear(x, right, at, h)
                val rooms = rooms(x, right, at, h).ifEmpty { listOf(x to right) }
                for ((i, r) in (if (p.look.rtl) rooms.reversed() else rooms).withIndex()) { before += r.first - x; behind += right - r.second; joined += i > 0 }
                at += h
            }
            if (before.all { it <= 0f } && behind.all { it <= 0f }) return block
            // Those below have all of the width again.
            return make(Beside((before + 0f).toFloatArray(), (behind + 0f).toFloatArray(), joined.toBooleanArray()))
        }
    }

    /** Room to leave at the sides of the single lines of a paragraph, and which of them stand next to the line in front, with something between them. */
    class Beside(val left: FloatArray, val right: FloatArray, val joined: BooleanArray)

    /** [p] with the size it has on a page of this kind. */
    private fun sized(p: LayoutItem.Picture, setup: PageSetup): LayoutItem.Picture {
        val place = p.place ?: return p
        if (place.wide == null && place.high == null) return p
        fun room(s: PicturePlace.Share, all: Float, before: Float, after: Float) = s.part * when (s.of) {
            PicturePlace.From.PAGE -> all
            PicturePlace.From.BEFORE -> before
            PicturePlace.From.AFTER -> after
            else -> all - before - after
        }
        val w = place.wide?.let { room(it, setup.width, setup.left, setup.right) }?.takeIf { it > 0f } ?: p.widthPt
        val h = place.high?.let { room(it, setup.height, setup.top, setup.bottom) }?.takeIf { it > 0f } ?: p.heightPt
        if (abs(w - p.widthPt) < 1f && abs(h - p.heightPt) < 1f || p.widthPt < 0.1f || p.heightPt < 0.1f) return p
        val (kx, ky) = w / p.widthPt to h / p.heightPt
        val shapes = p.shapes.map { s -> s.at(s.frame.copy(x = (s.frame.x * kx).toLong(), y = (s.frame.y * ky).toLong(), width = (s.frame.width * kx).toLong(), height = (s.frame.height * ky).toLong())) }
        return LayoutItem.Picture(p.bytes, w, h, p.alignment, p.view, p.place, shapes)
    }

    /** Frames without a width of their own are as wide as their longest line. */
    private fun fit(p: LayoutItem.Picture, numbers: (PageField) -> String, setup: PageSetup): LayoutItem.Picture {
        val words = p.shapes.singleOrNull() as? SlideShape.Words ?: return p
        if (p.widthPt > 0f) return p
        val room = setup.width - setup.left - setup.right
        // Nothing goes around an empty one.
        val written = words.items.any { i -> i !is LayoutItem.Para || i.text.isNotBlank() || i.label != null || i.runs.any { it.picture != null } }
        val w = if (written) min(Stack(words.items, room, numbers).widest + 1f, room) else 1f
        return LayoutItem.Picture(null, w, p.heightPt, p.alignment, p.view, p.place, listOf(words.copy(frame = words.frame.copy(width = (w * EMU).toLong()))))
    }

    private val boxes = IdentityHashMap<LayoutItem.Table, LayoutItem.Picture>()

    /** A table that stands at a place of its own, as a box with nothing else in it. */
    fun boxed(t: LayoutItem.Table, numbers: (PageField) -> String, setup: PageSetup?): LayoutItem.Picture = boxes.getOrPut(t) {
        val layout = t.layout.copy(alignment = Alignment.START, indentPt = 0f)
        val w = min(layout.widthPt, setup?.width ?: layout.widthPt)
        val h = TableBlock(layout, w, numbers, w).height
        LayoutItem.Picture(
            null, w, h, Alignment.START, place = t.place,
            shapes = listOf(SlideShape.Words(Frame(0, 0, (w * EMU).toLong(), (h * EMU).toLong()), ShapeLook.NONE, TextPlace(0f, 0f, 0f, 0f, fitted = true), listOf(LayoutItem.Table(layout)))),
        )
    }

    /** A box that is as high as what is written in it. */
    fun grown(asked: LayoutItem.Picture, numbers: (PageField) -> String, setup: PageSetup?): LayoutItem.Picture {
        val p = if (setup == null) asked else fit(sized(asked, setup), numbers, setup)
        val words = (p.shapes.singleOrNull() as? SlideShape.Words)?.takeIf { it.place.fitted && it.place.turned == 0f && it.look.geometry.isRectangle } ?: return p
        val inside = words.place
        val room = p.widthPt - inside.left - inside.right
        val written = Stack(words.items, room.coerceAtLeast(4f), numbers)
        val high = written.height + inside.top + inside.bottom
        // Frames are at least as high as they say, shapes exactly as high as their text.
        if (abs(high - p.heightPt) <= 0.5f || high < p.heightPt && p.place?.onPaper != false) return p
        return LayoutItem.Picture(null, p.widthPt, high, p.alignment, p.view, p.place, listOf(words.copy(frame = words.frame.copy(height = (high * EMU).toLong()))))
    }

    // --- content of a cell, a header, a footer or a note --------------------------------------------

    /**
     * Items one below the other, all on the same page. Things at places of their own are counted from the corner of the text,
     * or from the [page] when it is known, on which the text begins at [at].
     */
    inner class Stack(
        items: List<LayoutItem>, val width: Float, private val numbers: (PageField) -> String, private val ink: Int = INK, /** The room that a table may take. */ tables: Float = width,
        private val page: PageSetup? = null, private val at: Float = 0f,
    ) {
        private inner class Piece(val y: Float, val height: Float, val text: TextBlock?, val table: TableBlock?, val item: LayoutItem, val from: Int = 0, val to: Int = text?.lines ?: 0)
        private inner class Aside(val picture: LayoutItem.Picture, val box: RectF)

        private val pieces = ArrayList<Piece>()
        private val floats = ArrayList<Aside>()
        val height: Float
        val empty: Boolean get() = pieces.isEmpty() && floats.isEmpty()

        init {
            var y = 0f
            val around = Obstacles()
            val waiting = ArrayList<LayoutItem.Picture>()
            fun place(top: Float) {
                for (p in waiting.map { grown(it, numbers, page) }) {
                    val box = if (page != null) placed(p, page, page.left, width, at + top).apply { offset(-page.left, -at) } else placed(p, top)
                    floats += Aside(p, box)
                    around.add(box, p.place!!)
                }
                waiting.clear()
            }
            for ((i, item) in items.withIndex()) {
                val a = (items.above(i) as? LayoutItem.Para)?.look
                val b = (item as? LayoutItem.Para)?.look
                val gap = if (onSlide && i == 0) 0f else if (a != null && b != null) spaceBetween(a, b) else (a?.spaceAfter ?: 0f) + (b?.spaceBefore ?: 0f)
                when (item) {
                    is LayoutItem.Para -> {
                        y += gap
                        if (waiting.isNotEmpty()) place(y - min(gap, item.look.spaceBefore))
                        fun block(beside: Beside?) = TextBlock(item, width, inkOn(item.look.fill, ink), numbers, beside)
                        var t = block(null)
                        if (around.none) { pieces += Piece(y, t.height, t, null, item); y += t.height }
                        else {
                            t = around.beside(item, t, 0f, width, y, make = ::block)
                            var line = 0
                            while (line < t.lines) {
                                y = around.clear(0f, width, y, t.bottom(line) - t.bottom(line - 1))
                                val end = around.next(0f, width, y)
                                var to = line + 1
                                while (to < t.lines && y + t.bottom(to) - t.bottom(line - 1) <= end + 0.5f) to++
                                val high = t.bottom(to - 1) - t.bottom(line - 1)
                                pieces += Piece(y, high, t, null, item, line, to)
                                y += high
                                line = to
                            }
                        }
                        if (items.below(i) == null && !onSlide) y += item.look.spaceAfter
                    }
                    is LayoutItem.Table -> if (item.place != null) waiting += boxed(item, numbers, page) else {
                        y += gap
                        if (waiting.isNotEmpty()) place(y)
                        val t = TableBlock(item.layout, width, numbers, tables, ink)
                        y = around.clearTable(0f, width, y)
                        pieces += Piece(y, t.height, null, t, item)
                        y += t.height
                    }
                    is LayoutItem.Picture -> if (item.place != null) waiting += item
                    LayoutItem.PageBreak -> {}
                }
            }
            place(y)
            // What stands in a cell or a box is part of it.
            height = if (page != null) y else max(y, floats.filter { it.picture.place!!.let { p -> p.wrap != PicturePlace.Wrap.NONE && p.inCell } }.maxOfOrNull { it.box.bottom } ?: 0f)
        }

        /** The place of a picture in a cell or a box, which stands for the page. */
        private fun placed(p: LayoutItem.Picture, y: Float): RectF {
            val place = p.place!!
            val left = along(0f, width, p.shownWidth, place.x, place.xAlign)
            val top = if (place.yFrom == PicturePlace.From.TEXT) y + (if (place.yAlign == null) place.y else 0f) else if (place.yAlign == null) place.y else 0f
            return RectF(left, top, left + p.shownWidth, top + p.shownHeight)
        }

        /** How far the longest line reaches. */
        val widest: Float get() = pieces.maxOfOrNull { it.text?.widest ?: width } ?: 0f

        /** How far down something is written; empty paragraphs at the end reach further. */
        val written: Float get() = pieces.lastOrNull { p -> (p.item as? LayoutItem.Para)?.runs?.all { it.picture == null && it.text.isBlank() } != true }?.let { it.y + it.height } ?: 0f

        /** A word did not fit into a line of its own. */
        val tears: Boolean get() = pieces.any { it.text?.tears == true }

        /** The places where a line, a picture or the row of a table begins and ends. */
        fun parts(at: Float): List<Pair<Float, Float>> = pieces.flatMap { p ->
            p.text?.let { t -> (p.from until p.to).map { (at + p.y + t.bottom(it - 1) - t.bottom(p.from - 1)) to (at + p.y + t.bottom(it) - t.bottom(p.from - 1)) } } ?: p.table!!.parts(at + p.y)
        } + floats.map { at + it.box.top to at + it.box.bottom }

        /** Leaves room on a page for what stands on it from here at a place of its own. */
        fun reserve(on: Obstacles) {
            val p = page ?: return
            for (f in floats) on.add(RectF(f.box).apply { offset(p.left, at) }, f.picture.place!!)
        }

        fun draw(c: Canvas, x: Float, y: Float) {
            for (f in floats.sortedBy { it.picture.place!!.order }) if (f.picture.place!!.behind) draw(c, f, x, y)
            for ((i, p) in pieces.withIndex()) {
                val look = (p.item as? LayoutItem.Para)?.look
                if (look != null && (look.fill != null || look.borders != null)) {
                    val joins = { o: Piece? -> (o?.item as? LayoutItem.Para)?.look?.let { it.fill == look.fill && it.borders == look.borders && it.indentLeft == look.indentLeft } == true }
                    val up = joins(pieces.getOrNull(i - 1))
                    frame(c, look, x, width, y + if (up) pieces[i - 1].let { it.y + it.height } else p.y, y + p.y + p.height, !up, !joins(pieces.getOrNull(i + 1)), up)
                }
                p.text?.draw(c, x, y + p.y, p.from, p.to)
                p.table?.draw(c, x, y + p.y, 0f, p.table.height)
            }
            for (f in floats.sortedBy { it.picture.place!!.order }) if (!f.picture.place!!.behind) draw(c, f, x, y)
        }

        private fun draw(c: Canvas, f: Aside, x: Float, y: Float) = picture(c, f.picture, x + f.box.left, y + f.box.top, f.box.width(), f.box.height(), numbers = numbers, ink = ink)
    }

    /** The item above or below that belongs to the text; what stands at a place of its own does not. */
    protected fun List<LayoutItem>.above(i: Int): LayoutItem? = (i - 1 downTo 0).firstOrNull { !this[it].floats }?.let(::get)
    protected fun List<LayoutItem>.below(i: Int): LayoutItem? = (i + 1 until size).firstOrNull { !this[it].floats }?.let(::get)
    protected val LayoutItem.floats: Boolean get() = this is LayoutItem.Picture && place != null || this is LayoutItem.Table && place != null

    // --- tables -----------------------------------------------------------------------------------

    /** A table next to text that is [room] wide; it may be wider than that, but not than [limit]. */
    inner class TableBlock(private val t: TableLayout, room: Float, numbers: (PageField) -> String, limit: Float, ink: Int = INK) {
        private inner class Box(val c: LayoutCell, val row: Int, val x: Float, val w: Float, var content: Stack) {
            /** The height the row needs because of it. */
            val need: Float
                get() = rules[row] + c.padding.top + c.padding.bottom + if (c.turned == 0) content.height else if (t.rows[row].heightPt != null) 0f else min(content.widest + 1f, 200f)
            val bottom: Float get() = ys[min(row + c.rowSpan, ys.lastIndex)]
        }

        private val scale = if (t.widthPt > max(room, limit) + 0.5f) max(room, limit) / t.widthPt else 1f
        private val xs = t.columnsPt.runningFold(0f) { a, b -> a + b * scale }
        val width = xs.last()
        private val shift = when (t.alignment) {
            Alignment.CENTER -> (room - width) / 2
            Alignment.END -> room - width
            else -> t.indentPt
        }
        private val boxes = ArrayList<Box>()

        /** How wide the lines above the rows are, and at last the one below them all: what is in the cells begins below them. */
        private val rules = FloatArray(t.rows.size + 1)
        private val lines by lazy { boxes.flatMap { b -> if (b.c.turned == 0) b.content.parts(offset(b)) else listOf(ys[b.row] to b.bottom) } }
        private var ys = FloatArray(0)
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
                boxes += Box(c, r, x, w, Stack(c.items, if (c.turned == 0) (w - c.padding.left - c.padding.right).coerceAtLeast(4f) else 20000f, numbers, inkOn(c.fill, ink)))
                if (onSlide) continue
                rules[r] = max(rules[r], c.top?.widthPt ?: 0f)
                min(r + c.rowSpan, t.rows.size).let { rules[it] = max(rules[it], c.bottom?.widthPt ?: 0f) }
            }
            val heights = FloatArray(t.rows.size) { r ->
                val row = t.rows[r]
                val content = boxes.filter { it.row == r && it.c.rowSpan == 1 }.maxOfOrNull { it.need } ?: 0f
                val own = row.heightPt
                if (own != null && row.exact) own else max(own ?: 0f, max(content, 2f)) + if (r == t.rows.lastIndex) rules[r + 1] else 0f
            }
            for (b in boxes) if (b.c.rowSpan > 1) {
                val end = min(b.row + b.c.rowSpan, heights.size)
                val missing = b.need - (b.row until end).sumOf { heights[it].toDouble() }.toFloat()
                // Rows whose height is fixed stay as they are.
                val last = (end - 1 downTo b.row).firstOrNull { !t.rows[it].exact || t.rows[it].heightPt == null }
                if (missing > 0f && last != null) heights[last] += missing
            }
            ys = FloatArray(heights.size + 1).also { for (i in heights.indices) it[i + 1] = it[i] + heights[i] }
            // Text that lies on its side has lines as long as its cell is high.
            for (b in boxes) if (b.c.turned != 0) b.content = Stack(b.c.items, (b.bottom - ys[b.row] - rules[b.row] - b.c.padding.top - b.c.padding.bottom).coerceAtLeast(4f), numbers, inkOn(b.c.fill, ink))
            val heads = t.rows.takeWhile { it.header }.size
            headHeight = if (heads == t.rows.size) 0f else ys[heads]
            val firstRow = ys[min(heads + 1, heights.size)]
            least = if (t.rows.getOrNull(heads)?.whole == true) firstRow else cut(0f, firstRow).takeIf { it > ys[heads] }?.let { firstCut(ys[heads]) } ?: firstRow
        }

        private fun firstCut(after: Float): Float = parts(0f).map { it.second }.filter { it > after + 0.5f }.sorted().firstOrNull { free(it) } ?: height

        /** The rows that stay on the page of the next one, which the first paragraph in them says; the last one stays with what follows the table. */
        private val kept = t.rows.map { r -> (r.cells.firstOrNull()?.items?.firstOrNull() as? LayoutItem.Para)?.look?.keepNext == true }

        /** The whole table stays with what is below it. */
        val keepNext: Boolean get() = kept.last()

        /** Where the rows end that have to be on one page with the one that begins at [from]. */
        fun together(from: Float): Float {
            var r = ys.indexOfLast { it <= from + 0.5f }.coerceIn(0, kept.lastIndex)
            while (r < kept.lastIndex && kept[r]) r++
            return ys[r + 1]
        }

        fun parts(at: Float): List<Pair<Float, Float>> = lines.map { (a, b) -> at + a to at + b } + (0 until ys.size - 1).filter { t.rows[it].whole }.map { at + ys[it] to at + ys[it + 1] }

        private fun offset(b: Box): Float {
            val top = ys[b.row] + rules[b.row]
            val free = b.bottom - (if (b.row + b.c.rowSpan >= t.rows.size) rules.last() else 0f) - top - b.c.padding.top - b.c.padding.bottom - b.content.height
            return top + b.c.padding.top + when (b.c.vAlign) { 1 -> free / 2; 2 -> free; else -> 0f }.coerceAtLeast(0f)
        }

        private fun free(at: Float) = parts(0f).none { (a, b) -> a < at - 0.4f && b > at + 0.4f }

        /** The lowest place above [from] + [room] where the table can be divided, or 0; with [keep] rows that belong together stay so. */
        fun cut(from: Float, room: Float, keep: Boolean = false): Float {
            val limit = from + room
            val rows = ys.filter { it > from + 0.5f && it <= limit + 0.5f }
            val within = parts(0f).map { it.second }.filter { it > from + 0.5f && it <= limit }
            return (rows + within).sortedDescending().firstOrNull { at -> free(at) && !(keep && kept.indices.any { kept[it] && ys[it] < at - 0.4f && ys[it + 1] > at - 0.4f }) } ?: 0f
        }

        /** Draws what is between [from] and [to] with that part's top at [y]. */
        fun draw(c: Canvas, x: Float, y: Float, from: Float, to: Float) {
            c.save()
            c.translate(x + shift, y - from)
            val shown = boxes.mapNotNull { b ->
                val top = max(ys[b.row], from)
                val bottom = min(b.bottom, to)
                if (bottom - top > 0.3f) Triple(b, top, bottom) else null
            }
            for ((b, top, bottom) in shown) ground(c, b.c, b.x, top, b.x + b.w, bottom)
            for ((b, top, bottom) in shown) {
                val whole = top == ys[b.row] && bottom == b.bottom && !t.rows[b.row].exact
                c.save()
                if (!whole) c.clipRect(b.x, top, b.x + b.w, bottom)
                if (b.c.turned == 0) {
                    val at = offset(b)
                    b.content.draw(c, b.x + b.c.padding.left, at)
                } else {
                    val p = b.c.padding
                    if (b.c.turned == 90) c.translate(b.x + b.w - p.right, ys[b.row] + rules[b.row] + p.top) else c.translate(b.x + p.left, b.bottom - p.bottom)
                    c.rotate(b.c.turned.toFloat())
                    val free = b.w - p.left - p.right - b.content.height
                    b.content.draw(c, 0f, when (b.c.vAlign) { 1 -> free / 2; 2 -> free; else -> 0f })
                }
                c.restore()
            }
            for ((b, top, bottom) in shown) {
                // A line belongs to the row below it, the last one to the row above it.
                fun rule(l: BorderLine, at: Float) = if (onSlide) at else if (at >= height - 0.1f) at - l.widthPt / 2 else at + l.widthPt / 2
                val cap = if (onSlide) Paint.Cap.SQUARE else Paint.Cap.BUTT
                b.c.left?.let { line(c, it, b.x, bottom, b.x, top, cap) }
                b.c.right?.let { line(c, it, b.x + b.w, top, b.x + b.w, bottom, cap) }
                b.c.top?.let { l -> rule(l, top).let { line(c, l, b.x, it, b.x + b.w, it) } }
                b.c.bottom?.let { l -> rule(l, bottom).let { line(c, l, b.x + b.w, it, b.x, it) } }
            }
            c.restore()
        }
    }

    // --- paragraphs -------------------------------------------------------------------------------

    inner class TextBlock(
        p: LayoutItem.Para, width: Float, ink: Int, numbers: (PageField) -> String,
        val beside: Beside? = null,
    ) {
        private val layout: StaticLayout
        private val left: Float
        private val brush = Brush()
        private val painted = p.runs.mapNotNull { it.look.fill }.distinct().filter { it != Fill.None }
        private val outlined = p.runs.any { it.look.outline != null }
        private val noteAt = ArrayList<Pair<Int, Int>>()
        val lines: Int get() = layout.lineCount
        val height: Float get() = bottom(lines - 1)

        /** Where the bottom of every line is and how far it is moved from its place in the layout, when several of them stand side by side. */
        private val bottoms: IntArray?
        private val moved: IntArray?

        fun bottom(line: Int): Float = if (line < 0) 0f else (bottoms?.get(line) ?: layout.getLineBottom(line)) / SCALE

        /** How far the longest line reaches, with the indents at both sides. */
        val widest: Float get() = (0 until lines).maxOf { layout.getLineMax(it) } / SCALE + aside

        private val aside: Float

        /** A word goes on in the next line without a place where it may be divided. */
        val tears: Boolean get() = (0 until lines - 1).any { i ->
            val at = layout.getLineEnd(i)
            at < layout.text.length && layout.text[at - 1].stays() && layout.text[at].stays()
        }

        /** The scripts that write without spaces may go on in the next line anywhere. */
        private fun Char.stays() = isLetterOrDigit() && code < 0x0E00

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
            fun add(r: LayoutRun, text: String, sign: Boolean = false) {
                val start = sb.length
                val face = Face.of(r.look)
                val size = r.look.sizePt ?: DEFAULT_SIZE
                val shown = r.picture
                if (shown != null) {
                    val room = (width - rest - look.indentRight).coerceAtLeast(20f)
                    val fit = if (shown.across > 0f) room * min(1f, shown.across) / shown.shownWidth else min(1f, room / shown.shownWidth)
                    val tall = shown.shownHeight * if (shown.across > 0f) 1f else fit
                    val bullet = '\t' in text
                    // A picture in place of a bullet is next to the middle of the letters.
                    val drop = if (bullet) ((tall - (p.runs.firstOrNull()?.look?.sizePt ?: size) * 0.72f) / 2).coerceAtLeast(0f) else 0f
                    sb.append('\uFFFC')
                    sb.setSpan(PictureSpan(shown, shown.shownWidth * fit, tall, drop, numbers, ink), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (!bullet) { pieces += Piece(start, sb.length, tall, 0f, true); return }
                    val tab = sb.length
                    sb.append("$JOIN$TAB$JOIN")
                    sb.setSpan(LookSpan(r.look, face, size * SCALE, ink, brush), tab, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    return
                }
                // A tab is as wide as the way to the next stop, which is worked out below.
                sb.append(text.replace('\t', TAB))
                sb.setSpan(LookSpan(r.look, face, size * SCALE, ink, brush), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val raised = r.look.raisedPt
                pieces += Piece(start, sb.length, face.ascent * size + raised, face.descent * size - raised, false, sign)
                r.note?.let { noteAt += start to it }
            }
            // The text begins next to its number or bullet, however long its first word is.
            p.label?.let { add(it, it.text.trimEnd('\t') + if (it.text.endsWith('\t')) "$JOIN\t$JOIN" else "", sign = onSlide) }
            val label = sb.length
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
                tabs(sb, at, if (sb[end - 1] == '\n') end - 1 else end, margin, rest, width - look.indentRight, look, paint, label)
                sb.setSpan(LeadingMarginSpan.Standard(((margin - edge) * SCALE).toInt(), ((rest - edge) * SCALE).toInt()), at, end, Spanned.SPAN_PARAGRAPH)
                at = end
            }
            sb.setSpan(LineSpan(pieces, look, onSlide), 0, sb.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)

            // From right to left the indents change sides.
            left = if (look.rtl) look.indentRight else edge
            aside = edge + look.indentRight
            // A tab stop may be beyond the margin; the text goes there with it.
            val stops = if (sb.indexOf(TAB, label) >= 0 && sb.indexOf('\n') < 0 && p.alignment == Alignment.START) look.tabs.lastOrNull()?.at ?: 0f else 0f
            val needed = if (stops > width - look.indentRight) first + Layout.getDesiredWidth(sb, paint) / SCALE + 1f else 0f
            val beyond = needed > 0f && needed <= max(stops, width) + 72f
            val wide = ((if (beyond) max(needed, width - look.indentRight) else width - look.indentRight) - edge).coerceAtLeast(8f)
            fun lay() = StaticLayout.Builder.obtain(sb, 0, sb.length, paint, (wide * SCALE).toInt())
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
                .apply {
                    if (p.alignment == Alignment.JUSTIFY) setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD)
                    if (beside != null) setIndents(IntArray(beside.left.size) { (beside.left[it] * SCALE).toInt() }, IntArray(beside.right.size) { (beside.right[it] * SCALE).toInt() })
                }.build()
            layout = lay().let { if (p.alignment == Alignment.JUSTIFY && look.fullBreaks && widened(sb, it, wide, beside)) lay() else it }
            if (beside != null && beside.joined.any { it }) {
                val ends = IntArray(lines)
                val moves = IntArray(lines)
                var top = 0
                var i = 0
                while (i < lines) {
                    var to = i + 1
                    while (to < lines && beside.joined.getOrElse(to) { false }) to++
                    // They stand on the same line.
                    val up = (i until to).maxOf { layout.getLineBaseline(it) - layout.getLineTop(it) }
                    val down = (i until to).maxOf { layout.getLineBottom(it) - layout.getLineBaseline(it) }
                    for (k in i until to) { moves[k] = top + up - layout.getLineBaseline(k); ends[k] = top + up + down }
                    top += up + down
                    i = to
                }
                bottoms = ends
                moved = moves
            } else { bottoms = null; moved = null }
            least = if (look.keepLines || lines <= (if (look.widowControl) 3 else 1)) height else bottom(if (look.widowControl) 1 else 0)
        }

        /** Makes the spaces wider in lines that end with a line break, which Android does not justify. True when there are any. */
        private fun widened(sb: SpannableStringBuilder, made: StaticLayout, wide: Float, beside: Beside?): Boolean {
            var any = false
            for (i in 0 until made.lineCount - 1) {
                val from = made.getLineStart(i)
                val end = made.getLineEnd(i)
                if (end - from < 2 || sb[end - 1] != '\n' || sb.indexOf(TAB, from).let { it in from until end }) continue
                val text = sb.substring(from, end - 1)
                val inner = text.length - text.trimStart().length until text.trimEnd().length
                val spaces = inner.filter { text[it] == ' ' }
                val room = wide * SCALE - (beside?.let { b -> (b.left.getOrElse(i) { 0f } + b.right.getOrElse(i) { 0f }) * SCALE } ?: 0f) - made.getLineMax(i) - 1f
                if (spaces.isEmpty() || room <= spaces.size) continue
                val more = room / spaces.size
                for (at in spaces) sb.setSpan(WideSpace(more), from + at, from + at + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                any = true
            }
            return any
        }

        /** Gives every tab between [from] and [to] the width that takes it to its stop. */
        private fun tabs(sb: SpannableStringBuilder, from: Int, to: Int, margin: Float, rest: Float, right: Float, look: ParaLook, paint: TextPaint, label: Int) {
            var at = sb.indexOf(TAB.toString(), from)
            if (at < 0 || at >= to) return
            fun wide(a: Int, b: Int) = if (a >= b) 0f else Layout.getDesiredWidth(sb, a, b, paint) / SCALE
            var x = margin + wide(from, at)
            val every = look.tabEvery?.takeIf { it > 1f } ?: defaultTab
            val line = right - rest

            /** Where the text that ends at [end] stops in its last line. */
            var tries = 0
            fun reached(end: Int): Float {
                if (line < 36f) return x
                if (tries++ > 40) { while (x > right) x -= line; return x }
                val edge = min(margin, rest)
                val part = SpannableStringBuilder(sb, from, end)
                part.setSpan(LeadingMarginSpan.Standard(((margin - edge) * SCALE).toInt(), ((rest - edge) * SCALE).toInt()), 0, part.length, Spanned.SPAN_PARAGRAPH)
                val made = StaticLayout.Builder.obtain(part, 0, part.length, paint, ((right - edge) * SCALE).toInt())
                    .setIncludePad(false).setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE).build()
                return edge + made.getLineWidth(made.lineCount - 1) / SCALE
            }
            fun next(at: Int, x: Float): TabStop {
                val hanging = if (x < rest - 0.5f) rest else Float.MAX_VALUE
                val own = look.tabs.firstOrNull { it.at > x + 0.5f }
                return when {
                    own != null && own.at <= hanging -> own
                    hanging != Float.MAX_VALUE -> TabStop(hanging)
                    // Text on a slide goes on right behind a number that is too wide for its place.
                    onSlide && at < label -> TabStop(x)
                    else -> TabStop((floor((x + 0.5f) / every) + 1) * every)
                }
            }
            while (at in 0 until to) {
                if (x > right) x = reached(at)
                var stop = next(at, x)
                // Without a stop in this line the text goes on at the first one of the next.
                if (stop.at > right + 0.5f && x > rest + 0.5f && look.tabs.none { it.at == stop.at }) { x = rest; stop = next(at, x) }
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
            if (moved != null) {
                val start = bottom(from - 1)
                for (i in from until to) drawn(c, x, y - start + (layout.getLineTop(i) + moved[i]) / SCALE, i, i + 1)
            } else drawn(c, x, y, from, to)
        }

        private fun drawn(c: Canvas, x: Float, y: Float, from: Int, to: Int) {
            c.save()
            c.translate(x + left, y)
            c.scale(1 / SCALE, 1 / SCALE)
            val top = layout.getLineTop(from)
            c.translate(0f, -top.toFloat())
            if (from > 0 || to < lines) c.clipRect(-1000 * SCALE, top.toFloat(), layout.width + 1000 * SCALE, layout.getLineBottom(to - 1).toFloat())
            layout.draw(c)
            if (painted.isNotEmpty() || outlined) colourful(c, from, to)
            c.restore()
        }

        /** Letters that are more than one colour: every line shows all of their colours from its top to its bottom. */
        private fun colourful(c: Canvas, from: Int, to: Int) {
            val begin = (from until to).minOf { layout.getLineLeft(it) }
            val wide = (from until to).maxOf { layout.getLineRight(it) } - begin
            for (fill in painted) for (i in from until to) {
                val (top, bottom) = layout.getLineTop(i).toFloat() to layout.getLineBottom(i).toFloat()
                val shader = shader(fill, wide / SCALE, (bottom - top) / SCALE) ?: continue
                shader.setLocalMatrix(Matrix().apply { shader.getLocalMatrix(this); postScale(SCALE, SCALE); postTranslate(begin, top) })
                brush.fill = fill
                brush.shader = shader
                c.save()
                c.clipRect(-1000 * SCALE, top, layout.width + 1000 * SCALE, bottom)
                layout.draw(c)
                c.restore()
            }
            brush.fill = null
            brush.shader = null
            if (outlined) { brush.lines = true; layout.draw(c); brush.lines = false }
        }
    }

    /** How far a piece of a paragraph reaches above and below the line. The bullet of a slide is a [sign]: however large it is, the lines stay as they are. */
    private class Piece(val start: Int, val end: Int, val ascent: Float, val descent: Float, val picture: Boolean, val sign: Boolean = false)

    /** Makes the lines as high as Word does with the font of the document, whatever font is there in its place. */
    private class LineSpan(private val pieces: List<Piece>, private val look: ParaLook, private val above: Boolean) : LineHeightSpan {
        override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
            val here = pieces.filter { it.start < end && it.end > start }.let { all -> all.filter { !it.sign }.ifEmpty { all } }.ifEmpty { pieces.takeLast(1) }
            var up = here.filter { !it.picture }.maxOfOrNull { it.ascent } ?: 0f
            var down = here.filter { !it.picture }.maxOfOrNull { it.descent } ?: 0f
            val font = up + down
            val picture = here.filter { it.picture }.maxOfOrNull { it.ascent } ?: 0f
            val exact = look.lineExactPt
            if (look.gridPt > 0f && (exact == null || look.lineAtLeast)) {
                // The rows of the page: a line that is higher than one takes two or more, and stands in the middle of them.
                val high = max(max(up, picture) + down, exact ?: 0f)
                val rows = ceil((high - 0.05f) / look.gridPt).coerceAtLeast(1f) * look.gridPt
                val free = rows - max(up, picture) - down
                up = max(up, picture) + free / 2
                down += free / 2 + rows * ((look.lineMultiple ?: 1f) - 1).coerceAtLeast(0f)
            } else when {
                exact != null && !look.lineAtLeast && picture == 0f -> { up = exact * 0.8f; down = exact * 0.2f }
                exact != null -> { up = max(up, picture); up += max(0f, exact - up - down) }
                else -> {
                    val times = look.lineMultiple ?: 1f
                    if (times < 1f || above) up += font * (times - 1) else down += font * (times - 1)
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

    /** A space with [more] room than its letter has. */
    private class WideSpace(private val more: Float) : MetricAffectingSpan() {
        override fun updateMeasureState(p: TextPaint) { p.letterSpacing += more / (p.textSize * p.textScaleX) }
        override fun updateDrawState(p: TextPaint) = updateMeasureState(p)
    }

    /** What is painted right now: the text in plain colours, that with a [fill] of its own or the [lines] around letters. */
    private class Brush(var fill: Fill? = null, var shader: Shader? = null, var lines: Boolean = false)

    private class LookSpan(private val look: RunLook, private val face: Face, private val size: Float, private val ink: Int, private val brush: Brush) : MetricAffectingSpan() {
        override fun updateMeasureState(p: TextPaint) {
            p.typeface = face.typeface
            p.textSize = if (look.vertical != 0) size * 0.65f else size
            p.textScaleX = face.wide * look.stretch
            if (look.raisedPt != 0f) p.baselineShift -= (look.raisedPt * SCALE).toInt()
            if (look.vertical > 0) p.baselineShift -= (size * 0.35f).toInt()
            if (look.vertical < 0) p.baselineShift += (size * 0.14f).toInt()
            if (look.smallCaps) p.fontFeatureSettings = "smcp"
            if (look.spacingPt != 0f) p.letterSpacing = look.spacingPt * SCALE / (p.textSize * p.textScaleX)
        }

        override fun updateDrawState(p: TextPaint) {
            updateMeasureState(p)
            val back = look.highlight
            p.color = look.color?.toInt() ?: if (back != null) inkOn(back) else ink
            p.isUnderlineText = look.underline
            p.isStrikeThruText = look.strike
            if (back != null && brush.fill == null && !brush.lines) p.bgColor = back.toInt()
            val line = look.outline
            val seen = when {
                brush.lines -> line != null
                brush.fill != null -> look.fill == brush.fill
                else -> look.fill == null
            }
            if (!seen) { p.color = Color.TRANSPARENT; p.isUnderlineText = false; p.isStrikeThruText = false; return }
            if (brush.lines) { p.color = line!!.color.toInt(); p.style = Paint.Style.STROKE; p.strokeWidth = line.widthPt * SCALE; p.strokeJoin = Paint.Join.ROUND }
            else if (brush.fill != null) { p.color = Color.BLACK; p.shader = brush.shader }
            if (!brush.lines || look.fill == Fill.None) look.shadow?.takeIf { !it.lies }?.let { p.setShadowLayer(max(0.01f, it.blurPt / 2 * SCALE), it.rightPt * SCALE, it.downPt * SCALE, it.color.toInt()) }
        }
    }

    /** The empty way to a tab stop, or the dots that lead there. */
    private class GapSpan(private val width: Int, private val leader: Char?) : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?) = width

        override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
            // What is said about the text counts for the way as well: lines to write on are often made of tabs.
            (paint as? TextPaint)?.bgColor?.takeIf { it != 0 }?.let { canvas.drawRect(x, top.toFloat(), x + width, bottom.toFloat(), Paint().apply { color = it }) }
            val size = paint.textSize
            fun line(at: Float, thick: Float) = canvas.drawRect(x, y + at, x + width, y + at + max(1f, thick), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = paint.color })
            val now = Build.VERSION.SDK_INT >= 29
            if (paint.isUnderlineText) line(if (now) paint.underlinePosition else size / 9, if (now) paint.underlineThickness else size / 18)
            if (paint.isStrikeThruText) line(if (now) paint.strikeThruPosition else -size * 6 / 21, if (now) paint.strikeThruThickness else size / 18)
            paint.isUnderlineText = false
            paint.isStrikeThruText = false
            if (leader == null) { canvas.drawText(" ", x, y.toFloat(), paint); return }
            val one = paint.measureText(leader.toString()).coerceAtLeast(1f)
            val n = floor(width / one).toInt() - 1
            // The dots of neighbouring lines stand below each other.
            if (n > 0) canvas.drawText(leader.toString().repeat(n), x + width - (n + 0.5f) * one, y.toFloat(), paint)
        }
    }

    private inner class PictureSpan(
        private val shown: LayoutItem.Picture, private val width: Float, private val height: Float, /** How far it reaches below the line. */ private val drop: Float,
        private val numbers: (PageField) -> String, private val ink: Int,
    ) : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            if (fm != null) { fm.ascent = -((height - drop) * SCALE).toInt(); fm.top = fm.ascent; fm.descent = (drop * SCALE).toInt(); fm.bottom = fm.descent }
            return (width * SCALE).toInt()
        }

        override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) =
            picture(canvas, shown, x, y - (height - drop) * SCALE, width * SCALE, height * SCALE, SCALE, numbers, ink)
    }

    // --- drawing ----------------------------------------------------------------------------------

    private val bitmaps = IdentityHashMap<ByteArray, Bitmap?>()

    /** Dots of a picture for every point on paper. */
    protected abstract val dots: Float

    /** Draws [shapes] whose places are counted from here. */
    protected open fun shapes(c: Canvas, shapes: List<SlideShape>, numbers: (PageField) -> String, ink: Int) {}

    fun picture(c: Canvas, p: LayoutItem.Picture, x: Float, y: Float, w: Float, h: Float, scale: Float = 1f, numbers: (PageField) -> String = { "" }, ink: Int = INK) {
        if (p.shapes.isNotEmpty()) {
            val k = if (p.across > 0f) 1f else if (p.widthPt > 0.1f) w / p.widthPt else if (p.heightPt > 0.1f) h / p.heightPt else scale
            c.save()
            c.translate(x, y)
            c.scale(k, k)
            shapes(c, if (p.across > 0f) p.shapes.map { it.at(it.frame.copy(width = (w * EMU).toLong())) } else p.shapes, numbers, ink)
            c.restore()
            return
        }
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

    /** Paints a cell before anything is written in it. */
    protected open fun ground(c: Canvas, cell: LayoutCell, left: Float, top: Float, right: Float, bottom: Float) {
        cell.fill?.let { c.drawRect(left, top, right, bottom, Paint().apply { color = it.toInt() }) }
    }

    /** Draws [b] from one place to the other. Where it is more than one line, the first of them is at the left of the way. */
    fun line(c: Canvas, b: BorderLine, x1: Float, y1: Float, x2: Float, y2: Float, cap: Paint.Cap = Paint.Cap.SQUARE) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = b.widthPt; color = b.color?.toInt() ?: INK; strokeCap = cap }
        val way = hypot(x2 - x1, y2 - y1)
        if (b.stripes.size < 2 || way <= 0f) {
            Stroke.DASHES[b.dash]?.let { d -> paint.strokeCap = Paint.Cap.BUTT; paint.pathEffect = DashPathEffect(FloatArray(d.size) { d[it] * b.widthPt }, 0f) }
            c.drawLine(x1, y1, x2, y2, paint)
            return
        }
        var at = -b.widthPt / 2
        b.stripes.forEachIndexed { i, w ->
            val aside = at + w / 2
            at += w
            if (i % 2 != 0) return@forEachIndexed
            paint.strokeWidth = w
            val (dx, dy) = -(y2 - y1) / way * aside to (x2 - x1) / way * aside
            c.drawLine(x1 + dx, y1 + dy, x2 + dx, y2 + dy, paint)
        }
    }

    /** The background of a paragraph and the lines around it. */
    fun frame(c: Canvas, look: ParaLook, x: Float, width: Float, top: Float, bottom: Float, open: Boolean, close: Boolean, between: Boolean) {
        val b = look.borders
        val l = x + min(look.indentLeft, look.indentLeft + look.firstLine) - (b?.left?.spacePt ?: 0f)
        val r = x + width - look.indentRight + (b?.right?.spacePt ?: 0f)
        val t = if (open) top - (b?.top?.spacePt ?: 0f) else top
        val e = if (close) bottom + (b?.bottom?.spacePt ?: 0f) else bottom
        look.fill?.let { c.drawRect(l, t, r, e, Paint().apply { color = it.toInt() }) }
        if (open) side(c, b?.top, l, t, r, t, b?.left, b?.right)
        if (between) side(c, b?.between, l, t, r, t)
        if (close) side(c, b?.bottom, r, e, l, e, b?.right, b?.left)
        side(c, b?.left, l, e, l, t)
        side(c, b?.right, r, t, r, e)
    }

    /** One side of a frame, all of it outside of the place that is said, which is at its right. It fills the corners it has with the sides [before] and [after] it. */
    protected fun side(c: Canvas, s: ParaBorder?, x1: Float, y1: Float, x2: Float, y2: Float, before: ParaBorder? = null, after: ParaBorder? = null) {
        val way = hypot(x2 - x1, y2 - y1)
        if (s == null || way <= 0f) return
        val (x, y) = (x2 - x1) / way to (y2 - y1) / way
        val out = s.line.widthPt / 2
        val (a, z) = (before?.line?.widthPt ?: 0f) to (after?.line?.widthPt ?: 0f)
        line(c, s.line, x1 + y * out - x * a, y1 - x * out - y * a, x2 + y * out + x * z, y2 - x * out + y * z, Paint.Cap.BUTT)
    }

    /** What stands in for a font of Word on this phone: how much its letters are narrowed to take the same room, and how high the lines of the original are. */
    class Face(val typeface: Typeface, val wide: Float, val ascent: Float, val descent: Float) {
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
                listOf("trebuchet") to Font("sans-serif", 0.97f, 0.939f, 0.222f),
                listOf("gill sans") to Font("sans-serif", 0.92f, 0.918f, 0.23f),
                listOf("franklin gothic") to Font("sans-serif", 0.95f, 0.913f, 0.22f),
                listOf("tw cen") to Font("sans-serif", 0.85f, 0.862f, 0.227f),
                listOf("impact", "bahnschrift condensed") to Font("sans-serif-condensed", 1f, 1.009f, 0.21f),
                listOf("arial black") to Font("sans-serif-black", 1.05f, 1.1f, 0.309f),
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

    companion object {
        /** Android measures text in whole pixels; ten to a point are fine enough. */
        const val SCALE = 10f
        const val DEFAULT_SIZE = 10f
        private const val EMU = 12700f

        /** With less room next to a picture than this the text goes on below it. */
        private const val BESIDE = 72f

        /** How closely the edge of a picture is followed. */
        private const val STEP = 2f

        /** Stands for a tab: Android would move a real one to stops of its own. A line may end behind it. */
        const val TAB = '\u2001'

        /** No line may end where this stands; it is not seen. */
        private const val JOIN = '\u2060'
        val INK = Color.rgb(17, 17, 17)

        /** Text without a colour of its own is white on a dark background; [ink] where there is none. */
        fun inkOn(fill: Long?, ink: Int = INK): Int {
            if (fill == null) return ink
            val c = fill.toInt()
            val light = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255
            return if (light < 0.38) Color.WHITE else INK
        }
    }
}
