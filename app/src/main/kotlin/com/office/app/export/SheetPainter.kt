package com.office.app.export

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.office.core.formula.FormulaEngine
import com.office.core.sheet.BorderSide
import com.office.core.sheet.CellArea
import com.office.core.sheet.CellRef
import com.office.core.sheet.CellStyle
import com.office.core.sheet.HAlign
import com.office.core.sheet.NumberFormat
import com.office.core.sheet.Sheet
import com.office.core.sheet.Value
import com.office.core.sheet.Workbook
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** How big the things of a spreadsheet are drawn, in units of the canvas. */
class SheetScale(
    /** Width of one of the characters that column widths are counted in, and what a column has on top of them. */
    val char: Float,
    val extra: Float,
    /** Space between the edge of a cell and its text. */
    val pad: Float,
    /** A point of a row's height, and the height of an ordinary row. */
    val row: Float,
    val minRow: Float,
    /** A point of a letter's size. */
    val font: Float,
    val line: Float,
    /** Edges lie on whole units, so that neighbouring fills have no gap. */
    val whole: Boolean,
) {
    companion object {
        /** The sizes of Excel on paper, in points. */
        val PAPER = SheetScale(char = 5.25f, extra = 3.75f, pad = 2.5f, row = 1f, minRow = 15f, font = 0.92f, line = 0.6f, whole = false)

        /** Big enough for fingers; [px] is the number of pixels of a dp, times the text size set on the phone. */
        fun screen(px: Float) = SheetScale(
            char = 8.5f * px, extra = 0f, pad = 6 * px, row = 34f / 15f * px, minRow = 34 * px, font = 14f / 11f * px, line = maxOf(1f, 0.6f * px), whole = true,
        )
    }
}

class SheetColors(val background: Int, val text: Int, /** Lines between cells; null for none. */ val grid: Int?, val error: Int, val truth: Int = text) {
    companion object {
        val PAPER = SheetColors(Color.WHITE, Color.rgb(27, 28, 30), Color.rgb(214, 214, 210), Color.rgb(176, 32, 32))
    }
}

/**
 * Draws the cells of a sheet row by row: on the screen, on paper and in previews. It keeps what it has worked out, so a
 * new one is needed after the sheet was changed.
 */
class SheetPainter(
    private val workbook: Workbook,
    val sheet: Sheet,
    private val engine: FormulaEngine,
    private val scale: SheetScale,
    private val colors: SheetColors,
    private val defaultChars: Float = 8.43f,
) {
    /** What there is to draw for a cell. */
    class Content(val text: String, val value: Value, val style: CellStyle, val align: HAlign, val color: Int, /** Width of [text] on one line. */ val width: Float)

    private val dark = light(colors.background) < 0.4
    private val widths = HashMap<Int, Float>()
    private val heights = HashMap<Int, Float>()
    private val merges = HashMap<Int, List<CellArea>>()
    private val contents = object : LinkedHashMap<CellRef, Content>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CellRef, Content>?) = size > 6000
    }

    /** The last row and column with content, those that array formulas fill included. */
    val lastRow: Int
    val lastCol: Int

    init {
        val filled = sheet.formulaMeta.entries.mapNotNull { (ref, meta) -> meta.filled(ref) }
        lastRow = max(sheet.maxRow, filled.maxOfOrNull { it.bottom } ?: -1)
        lastCol = max(sheet.maxCol, filled.maxOfOrNull { it.right } ?: -1)
    }

    fun width(col: Int): Float = widths.getOrPut(col) {
        if (sheet.isColumnHidden(col)) 0f else size((sheet.columnWidth(col) ?: defaultChars) * scale.char + scale.extra)
    }

    fun height(row: Int): Float = heights.getOrPut(row) {
        if (sheet.isRowHidden(row)) return@getOrPut 0f
        val record = sheet.rowRecord(row)
        val given = record?.heightPt
        if (given != null && record.attrs["customHeight"].let { it == "1" || it == "true" }) size(given * scale.row)
        else size(maxOf(scale.minRow, (given ?: sheet.defaultRowHeight ?: 0f) * scale.row, needed(row)))
    }

    private fun size(v: Float) = if (scale.whole) v.roundToInt().toFloat() else v

    /** The height that large letters and wrapped text ask for. */
    private fun needed(row: Int): Float {
        if (row > sheet.maxRow) return 0f
        var most = 0f
        for ((ref, style) in sheet.styles.inRows(row, row)) {
            if (!style.wrap && (style.fontSizePt ?: 0f) <= NORMAL_PT || !sheet.cells.containsKey(ref)) continue
            if (mergedAt(ref)?.let { it.rows > 1 || it.top != row || it.left != ref.col } == true) continue
            val c = content(ref) ?: continue
            val h = if (style.wrap) lines(c, areaWidth(ref)).height.toFloat() else paint(style).fontSpacing
            most = max(most, h + scale.minRow * 0.12f)
        }
        // As high as rows can get in Excel.
        return min(most, 409f * scale.row)
    }

    private fun areaWidth(ref: CellRef): Float = mergedAt(ref)?.let { a -> (a.left..a.right).sumOf { width(it).toDouble() }.toFloat() } ?: width(ref.col)

    private fun mergesIn(row: Int): List<CellArea> =
        if (sheet.merged.isEmpty()) emptyList() else merges.getOrPut(row) { sheet.merged.filter { row in it.top..it.bottom } }

    /** The merged cells that [ref] is one of. */
    fun mergedAt(ref: CellRef): CellArea? = mergesIn(ref.row).firstOrNull { ref in it }

    /** The width in characters that shows all of a column; null for an empty one. */
    fun fittingChars(col: Int): Float? {
        var most = 0f
        for ((ref, _) in sheet.cells.entries) {
            if (ref.col != col || ref.row > 5000 || mergedAt(ref) != null) continue
            val c = content(ref) ?: continue
            if (!c.style.wrap) most = max(most, c.width)
        }
        return if (most == 0f) null else (most + 2.4f * scale.pad - scale.extra) / scale.char
    }

    /** What the cell shows; null for an empty one. */
    fun content(ref: CellRef): Content? {
        if (ref.row > lastRow || ref.col > lastCol) return null
        contents[ref]?.let { return it.takeIf { c -> c !== NOTHING } }
        val value = engine.value(sheet, ref)
        val text = if (value == Value.Empty) "" else engine.shown(sheet, ref, value)
        if (text.isEmpty()) { contents[ref] = NOTHING; return null }
        val style = sheet.style(ref)
        val code = if (value is Value.Num) NumberFormat.color(if (workbook.dateOffset != 0) value.v + workbook.dateOffset else value.v, style.numFmt) else null
        val align = style.hAlign ?: when (value) {
            is Value.Num -> HAlign.RIGHT
            is Value.Bool, is Value.Err -> HAlign.CENTER
            else -> HAlign.LEFT
        }
        val color = when {
            code != null -> readable(code.toInt(), style)
            value is Value.Err -> readable(colors.error, style)
            style.fontColor != null -> readable(style.fontColor!!.toInt(), style)
            // Text keeps apart from its background in dark colours too.
            style.fill != null -> if (light(style.fill!!.toInt()) > 0.4) DARK_TEXT else LIGHT_TEXT
            value is Value.Bool -> colors.truth
            else -> colors.text
        }
        // Lines of a text that is not wrapped stand behind one another.
        val line = if (!style.wrap && text.indexOf('\n') >= 0) text.replace('\n', ' ') else text
        return Content(line, value, style, align, color, paint(style).measureText(line)).also { contents[ref] = it }
    }

    /** Colours chosen for white paper are only changed where they would vanish on a dark screen. */
    private fun readable(color: Int, style: CellStyle?): Int {
        if (!dark || style?.fill != null) return color or OPAQUE
        val a = light(color)
        val b = light(colors.background)
        return if ((max(a, b) + 0.05) / (min(a, b) + 0.05) < 2.2) colors.text else color or OPAQUE
    }

    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val fill = Paint()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT }

    private fun paint(style: CellStyle): TextPaint = text.apply {
        textSize = (style.fontSizePt ?: NORMAL_PT).coerceIn(4f, 200f) * scale.font
        typeface = FACES[(if (style.bold) 1 else 0) + if (style.italic) 2 else 0]
        isUnderlineText = style.underline
        isStrikeThruText = style.strike
    }

    private fun lines(c: Content, width: Float): StaticLayout {
        val align = when (c.align) {
            HAlign.LEFT -> Layout.Alignment.ALIGN_NORMAL
            HAlign.CENTER -> Layout.Alignment.ALIGN_CENTER
            HAlign.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
        }
        return StaticLayout.Builder.obtain(c.text, 0, c.text.length, TextPaint(paint(c.style)).apply { color = c.color }, max(1, (width - 2 * scale.pad).toInt()))
            .setAlignment(align).setTextDirection(android.text.TextDirectionHeuristics.LTR).setIncludePad(false).build()
    }

    private fun isEmpty(row: Int, col: Int): Boolean {
        val ref = CellRef(row, col)
        return !sheet.cells.containsKey(ref) && content(ref) == null && mergedAt(ref) == null
    }

    /**
     * Draws what lies in the columns [cols] of a row. [x] is the left edge of the first of them and [y] the top of the row.
     * Long text may come in from columns further left, but not from before [first].
     */
    fun drawRow(canvas: Canvas, row: Int, cols: IntRange, x: Float, y: Float, first: Int = cols.first) {
        val h = height(row)
        if (h <= 0f || cols.isEmpty()) return
        val n = cols.last - cols.first + 1
        val lefts = FloatArray(n + 1)
        lefts[0] = x
        for (i in 0 until n) lefts[i + 1] = lefts[i] + width(cols.first + i)
        val right = lefts[n]
        val merged = mergesIn(row)
        fun areaOf(col: Int) = if (merged.isEmpty()) null else merged.firstOrNull { col in it.left..it.right }
        fun fillOf(col: Int): Long? = (areaOf(col)?.let { sheet.style(CellRef(it.top, it.left)) } ?: sheet.style(CellRef(row, col))).fill

        canvas.save()
        canvas.clipRect(x, y, right, y + h)
        var i = 0
        while (i < n) {
            val color = fillOf(cols.first + i)
            var j = i + 1
            while (j < n && fillOf(cols.first + j) == color) j++
            if (color != null) {
                fill.color = color.toInt() or OPAQUE
                canvas.drawRect(lefts[i], y, lefts[j], y + h, fill)
            }
            i = j
        }

        // Where text runs over into empty cells there is no line between them.
        val open = HashSet<Int>()
        val texts = ArrayList<() -> Unit>()
        fun place(col: Int, left: Float) {
            val area = areaOf(col)
            if (area != null) return
            val c = content(CellRef(row, col)) ?: return
            var l = left
            var r = left + width(col)
            if (r <= l) return
            if (c.value is Value.Text && !c.style.wrap && c.width + 2 * scale.pad > r - l) {
                val more = c.width + 2 * scale.pad - (r - l)
                var room = if (c.align == HAlign.CENTER) more / 2 else more
                if (c.align != HAlign.RIGHT) {
                    var k = col + 1
                    while (room > 0 && k < col + REACH && isEmpty(row, k)) { open += k - 1; r += width(k); room -= width(k); k++ }
                }
                room = if (c.align == HAlign.CENTER) more / 2 else more
                if (c.align != HAlign.LEFT) {
                    var k = col - 1
                    while (room > 0 && k >= first && k > col - REACH && isEmpty(row, k)) { open += k; l -= width(k); room -= width(k); k-- }
                }
            }
            if (r <= x || l >= right) return
            texts += { drawCell(canvas, c, left, left + width(col), l, r, y, h) }
        }
        for (k in 0 until n) place(cols.first + k, lefts[k])
        // Text that begins outside and ends in here.
        var at = cols.first - 1
        var left = x
        while (at >= first && at > cols.first - REACH && isEmpty(row, at)) { left -= width(at); at-- }
        if (at >= first && at > cols.first - REACH && isEmpty(row, cols.first)) place(at, left - width(at))
        at = cols.last + 1
        left = right
        while (at <= lastCol && at < cols.last + REACH && isEmpty(row, at)) { left += width(at); at++ }
        if (at <= lastCol && at < cols.last + REACH && isEmpty(row, cols.last)) place(at, left)

        colors.grid?.let { grid ->
            stroke.color = grid
            stroke.strokeWidth = scale.line
            stroke.pathEffect = null
            val half = scale.line / 2
            for (k in 0 until n) {
                val col = cols.first + k
                if (lefts[k + 1] == lefts[k]) continue
                val area = areaOf(col)
                val filled = fillOf(col) != null
                if (!filled && col !in open && (area == null || col == area.right) && (k + 1 >= n || fillOf(col + 1) == null)) {
                    canvas.drawLine(lefts[k + 1] - half, y, lefts[k + 1] - half, y + h, stroke)
                }
                if (!filled && (area == null || row == area.bottom)) canvas.drawLine(lefts[k], y + h - half, lefts[k + 1], y + h - half, stroke)
            }
        }
        texts.forEach { it() }

        // Each row draws its part of the cells that are merged over several.
        for (area in merged) {
            if (area.right < cols.first || area.left > cols.last) continue
            val c = content(CellRef(area.top, area.left)) ?: continue
            var l = x
            if (area.left >= cols.first) l = lefts[area.left - cols.first] else for (k in area.left until cols.first) l -= width(k)
            var w = 0f
            for (k in area.left..min(area.right, area.left + 2000)) w += width(k)
            var top = y
            for (r in area.top until row) top -= height(r)
            var all = 0f
            for (r in area.top..min(area.bottom, area.top + 5000)) all += height(r)
            drawCell(canvas, c, l, l + w, l, l + w, top, all)
        }

        for (k in 0 until n) {
            if (lefts[k + 1] == lefts[k]) continue
            val col = cols.first + k
            val b = sheet.style(CellRef(row, col)).borders ?: continue
            val area = areaOf(col)
            val x1 = lefts[k]
            val x2 = lefts[k + 1]
            if (area == null || col == area.left) b.left?.let { side(canvas, it, x1, y, x1, y + h, inward = 1f, across = true) }
            if (area == null || col == area.right) b.right?.let { side(canvas, it, x2, y, x2, y + h, inward = -1f, across = true) }
            if (area == null || row == area.top) b.top?.let { side(canvas, it, x1, y, x2, y, inward = 1f, across = false) }
            if (area == null || row == area.bottom) b.bottom?.let { side(canvas, it, x1, y + h, x2, y + h, inward = -1f, across = false) }
        }
        canvas.restore()
    }

    private fun side(canvas: Canvas, side: BorderSide, x1: Float, y1: Float, x2: Float, y2: Float, inward: Float, across: Boolean) {
        val double = side.style == "double"
        val w = scale.line * if (double) 1f else side.width
        stroke.strokeWidth = w
        stroke.color = readable((side.color ?: 0xFF000000).toInt(), null)
        stroke.pathEffect = when {
            side.style == "dotted" || side.style == "hair" -> DashPathEffect(floatArrayOf(w, w * 2), 0f)
            "ash" in side.style -> DashPathEffect(floatArrayOf(w * 4, w * 2), 0f)
            else -> null
        }
        for (k in 0..if (double) 1 else 0) {
            val d = inward * (w / 2 + k * w * 2)
            if (across) canvas.drawLine(x1 + d, y1, x2 + d, y2, stroke) else canvas.drawLine(x1, y1 + d, x2, y2 + d, stroke)
        }
        stroke.pathEffect = null
    }

    /** [left]..[right] is the cell, [from]..[to] the room its text has. */
    private fun drawCell(canvas: Canvas, c: Content, left: Float, right: Float, from: Float, to: Float, top: Float, height: Float) {
        canvas.save()
        canvas.clipRect(from, top, to, top + height)
        if (c.style.wrap && c.value !is Value.Num) {
            val layout = lines(c, right - left)
            canvas.translate(left + scale.pad, top + max(0f, (height - layout.height) / 2))
            layout.draw(canvas)
        } else {
            val p = paint(c.style)
            p.color = c.color
            var shown = c.text
            var w = c.width
            val room = right - left - 2 * scale.pad
            if (c.value is Value.Num && w > room) {
                shown = fitted(c, room)
                w = p.measureText(shown)
                if (w > room) { p.textSize *= max(0.1f, room / w); w = p.measureText(shown) }
            }
            val x = when (c.align) {
                HAlign.LEFT -> left + scale.pad
                HAlign.RIGHT -> right - scale.pad - w
                HAlign.CENTER -> (left + right - w) / 2
            }
            canvas.drawText(shown, x, top + (height - p.descent() - p.ascent()) / 2, p)
        }
        canvas.restore()
    }

    /** A number is never cut off, as it would be read as another one: it gets fewer decimals, smaller digits or a row of `#`. */
    private fun fitted(c: Content, room: Float): String {
        val p = text
        if (c.style.numFmt == null || c.style.numFmt.equals("General", ignoreCase = true)) {
            val v = (c.value as Value.Num).v
            if (abs(v) < 1e15 && abs(v) >= 0.001 && !workbook.asWritten) for (decimals in 8 downTo 0) {
                val rounded = BigDecimal(v).setScale(decimals, RoundingMode.HALF_UP).toDouble()
                if (rounded == 0.0) break
                val t = NumberFormat.format(rounded, null)
                if (p.measureText(t) <= room) return t
            }
        }
        if (c.width * 0.75f <= room) return c.text
        return "#".repeat((room / max(1f, p.measureText("#"))).toInt().coerceIn(1, 60))
    }

    private companion object {
        const val NORMAL_PT = 11f
        /** How many columns text may run over. */
        const val REACH = 40
        const val OPAQUE = 0xFF000000.toInt()
        val DARK_TEXT = Color.rgb(27, 28, 30)
        val LIGHT_TEXT = Color.rgb(245, 245, 245)
        val NOTHING = Content("", Value.Empty, CellStyle.DEFAULT, HAlign.LEFT, 0, 0f)
        val FACES = arrayOf(
            Typeface.DEFAULT, Typeface.DEFAULT_BOLD,
            Typeface.create(Typeface.DEFAULT, Typeface.ITALIC), Typeface.create(Typeface.DEFAULT, Typeface.BOLD_ITALIC),
        )

        /** How bright a colour is, from 0 to 1. */
        fun light(color: Int): Double = Color.luminance(color or OPAQUE).toDouble()
    }
}
