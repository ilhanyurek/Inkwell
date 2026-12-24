package com.office.app.ui.document

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.office.app.ui.common.Pictures
import com.office.core.docx.LayoutItem
import com.office.core.docx.TableLayout
import com.office.core.text.Alignment
import com.office.core.text.BorderLine

/**
 * Tables, headers and footers measured for the screen and drawn on a canvas. Everything is measured up
 * front, so the text can leave exactly the space a table needs.
 */
internal class MeasuredBlock(
    val width: Float,
    val height: Float,
    val ops: List<DrawOp>,
    val text: String,
    /** The cells of a table, for editing them in place; empty for other blocks. */
    val cells: List<CellBox> = emptyList(),
)

/**
 * One cell of a measured table: [row] and [tc] (its position among the row's cells, as in the file), its box
 * and inner padding in pixels, its fill, and the look of its first paragraph.
 */
internal class CellBox(
    val row: Int,
    val tc: Int,
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val padX: Float,
    val padY: Float,
    val fill: Color?,
    val style: TextStyle,
)

internal sealed class DrawOp {
    class Fill(val x: Float, val y: Float, val w: Float, val h: Float, val color: Color) : DrawOp()
    class Line(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val width: Float, val color: Color, val dash: String? = null) : DrawOp()
    class Text(val x: Float, val y: Float, val layout: TextLayoutResult) : DrawOp()
    class Picture(val x: Float, val y: Float, val w: Float, val h: Float, val image: ImageBitmap?) : DrawOp()

    /** Shapes; on a dark page they lie on a light [sheet], since their lines and letters are made for paper. */
    class Shapes(val x: Float, val y: Float, val w: Float, val h: Float, val drawn: Drawings.Drawn, val sheet: Boolean) : DrawOp()
}

/** Shared settings for measuring: points to pixels, default text colour, page colour. */
internal class LayoutMeasure(
    val measurer: TextMeasurer,
    val density: Density,
    val baseSp: Float,
    val textColor: Color,
    val page: Color,
    val lineColor: Color,
    painter: Drawings? = null,
) {
    private val drawings by lazy { painter ?: Drawings { above, below -> maxOf(above.spaceAfter, below.spaceBefore) } }

    /** Pixels per point: an 11pt body is drawn at the editor's base size. */
    val ptPx: Float = with(density) { (baseSp / 11f).sp.toPx() }

    private val images = HashMap<ByteArray, ImageBitmap?>()

    private fun image(picture: LayoutItem.Picture, maxPx: Int): ImageBitmap? {
        val bytes = picture.bytes ?: return null
        return images.getOrPut(bytes) { Pictures.decode(bytes, maxPx, picture.view)?.asImageBitmap() }
    }

    // --- items ----------------------------------------------------------------------------------

    fun items(items: List<LayoutItem>, width: Float, background: Color = page): MeasuredBlock {
        val ops = ArrayList<DrawOp>()
        var y = 0f
        val text = StringBuilder()
        for (item in items) {
            when (item) {
                is LayoutItem.Para -> {
                    y += (item.spaceBefore * ptPx).coerceAtMost(24 * ptPx)
                    // On a narrow screen indents are smaller than on paper; the number of a list item stands in the text.
                    val left = if (item.label != null) item.indentLeft + item.look.firstLine.coerceAtMost(0f) else item.indentLeft
                    val indent = (left * ptPx * 0.6f).coerceIn(0f, width / 3)
                    val layout = paragraph(item, (width - indent).coerceAtLeast(1f), background)
                    ops += DrawOp.Text(indent, y, layout)
                    item.runs.mapNotNull { it.picture }.zip(layout.placeholderRects).forEach { (p, r) -> if (r != null) ops += picture(p, indent + r.left, y + r.top, r.width, r.height, width) }
                    y += layout.size.height
                    y += (item.spaceAfter * ptPx).coerceAtMost(24 * ptPx)
                    if (item.words.isNotBlank()) text.append(item.words).append('\n')
                }
                is LayoutItem.Table -> {
                    val t = table(item.layout, width)
                    val x = when (item.layout.alignment) {
                        Alignment.CENTER -> (width - t.width) / 2
                        Alignment.END -> width - t.width
                        else -> 0f
                    }.coerceAtLeast(0f)
                    t.ops.forEach { ops += it.shift(x, y) }
                    y += t.height
                    text.append(t.text).append('\n')
                }
                is LayoutItem.Picture -> {
                    val drawn = if (item.shapes.isEmpty()) null else runCatching { drawings.of(item, width / ptPx) }.getOrNull()
                    var w = (drawn?.width ?: item.shownWidth) * ptPx
                    var h = (drawn?.height ?: item.shownHeight) * ptPx
                    if (w > width) { h *= width / w; w = width }
                    if (drawn != null && h > MOST_HIGH * ptPx) { w *= MOST_HIGH * ptPx / h; h = MOST_HIGH * ptPx }
                    val x = when (item.alignment) {
                        Alignment.CENTER -> (width - w) / 2
                        Alignment.END -> width - w
                        else -> 0f
                    }
                    ops += picture(item, x, y, w, h, width)
                    // A line that is nothing but a line still has to have its place.
                    y += if (drawn != null) maxOf(h, 4 * ptPx) else h
                }
                LayoutItem.PageBreak -> {}
            }
        }
        return MeasuredBlock(width, y, ops, text.toString().trimEnd())
    }

    private val LayoutItem.Para.words get() = text.replace("\uFFFC", "")

    private fun picture(p: LayoutItem.Picture, x: Float, y: Float, w: Float, h: Float, width: Float): DrawOp {
        val drawn = if (p.shapes.isEmpty()) null else runCatching { drawings.of(p, width / ptPx) }.getOrNull()
        return if (drawn != null) DrawOp.Shapes(x, y, w, h, drawn, page.luminance() < 0.25f) else DrawOp.Picture(x, y, w, h, image(p, w.toInt()))
    }

    /** Text without a colour of its own is light on a dark cell and dark on a light one. */
    private fun ink(background: Color): Color = when {
        background == page || background == Color.Unspecified -> textColor
        background.luminance() < 0.25f -> Color(0xFFF7F8F8)
        background.luminance() > 0.5f -> Color(0xFF1B1C1E)
        else -> readableOn(textColor, background)
    }

    private fun paragraph(p: LayoutItem.Para, width: Float, background: Color): TextLayoutResult {
        val rooms = ArrayList<AnnotatedString.Range<Placeholder>>()
        val annotated: AnnotatedString = buildAnnotatedString {
            if (p.runs.isEmpty() && p.label == null) append("​")
            p.label?.let { l -> withStyle(lookSpanStyle(l.look, baseSp, background)) { append(l.text.trim()) }; append("\u2002") }
            for (r in p.runs) {
                val at = length
                withStyle(lookSpanStyle(r.look, baseSp, background)) { append(r.text) }
                r.picture?.let {
                    val k = minOf(1f, width / (it.shownWidth * ptPx).coerceAtLeast(1f)) * baseSp / 11f
                    rooms += AnnotatedString.Range(Placeholder((it.shownWidth * k).sp, (it.shownHeight * k).sp, PlaceholderVerticalAlign.AboveBaseline), at, length)
                }
            }
        }
        val emptySize = (p.emptySizePt / 11f * baseSp).coerceIn(7f, 40f).sp
        val style = TextStyle(
            color = ink(background),
            fontSize = if (p.runs.isEmpty()) emptySize else baseSp.sp,
            textAlign = when (p.alignment) {
                Alignment.CENTER -> TextAlign.Center
                Alignment.END -> TextAlign.End
                Alignment.JUSTIFY -> TextAlign.Justify
                Alignment.START -> TextAlign.Start
            },
        )
        return measurer.measure(annotated, style, placeholders = rooms, constraints = Constraints(minWidth = width.toInt(), maxWidth = width.toInt()))
    }

    // --- tables ---------------------------------------------------------------------------------

    fun table(t: TableLayout, maxWidth: Float): MeasuredBlock {
        val natural = t.widthPt * ptPx
        val scale = if (natural > maxWidth && natural > 0f) maxWidth / natural else 1f
        val cols = t.columnsPt.map { it * ptPx * scale }
        val xs = cols.runningFold(0f) { a, b -> a + b }
        val width = xs.last()
        val pad = (t.marginPt * ptPx * scale).coerceIn(2f, 14f)
        val vpad = pad * 0.4f
        val rowCount = t.rows.size

        // Measure every visible cell.
        class Cell(val ri: Int, val tc: Int, val c: com.office.core.docx.LayoutCell, val x: Float, val w: Float, val content: MeasuredBlock)
        val cells = ArrayList<Cell>()
        for ((ri, row) in t.rows.withIndex()) {
            for ((tc, c) in row.cells.withIndex()) {
                if (c.rowSpan == 0) continue
                val x = xs.getOrElse(c.col) { width }
                val w = (xs.getOrElse(c.col + c.span) { width } - x).coerceAtLeast(1f)
                val bg = c.fill?.let { Color(it) } ?: page
                cells += Cell(ri, tc, c, x, w, items(c.items, (w - 2 * pad).coerceAtLeast(1f), bg))
            }
        }
        val heights = FloatArray(rowCount) { ri ->
            val row = t.rows[ri]
            val spec = row.heightPt?.let { it * ptPx }
            val content = cells.filter { it.ri == ri && it.c.rowSpan == 1 }.maxOfOrNull { it.content.height + 2 * vpad } ?: 0f
            when {
                spec != null && row.exact -> spec
                spec != null -> maxOf(spec, content)
                else -> maxOf(content, ptPx * 14f)
            }
        }
        // Vertically merged cells: make the rows they cover tall enough.
        for (cell in cells.filter { it.c.rowSpan > 1 }) {
            val end = (cell.ri + cell.c.rowSpan).coerceAtMost(rowCount)
            val have = (cell.ri until end).sumOf { heights[it].toDouble() }.toFloat()
            val need = cell.content.height + 2 * vpad
            if (need > have) heights[end - 1] += need - have
        }
        val ys = heights.toList().runningFold(0f) { a, b -> a + b }

        val ops = ArrayList<DrawOp>()
        val lines = ArrayList<DrawOp>()
        for (cell in cells) {
            val y = ys[cell.ri]
            val h = ys[(cell.ri + cell.c.rowSpan).coerceAtMost(rowCount)] - y
            cell.c.fill?.let { ops += DrawOp.Fill(cell.x, y, cell.w, h, Color(it)) }
            val free = h - 2 * vpad - cell.content.height
            val dy = vpad + when (cell.c.vAlign) {
                1 -> free / 2
                2 -> free
                else -> 0f
            }.coerceAtLeast(0f)
            cell.content.ops.forEach { ops += it.shift(cell.x + pad, y + dy) }
            fun edge(b: BorderLine?, x1: Float, y1: Float, x2: Float, y2: Float) {
                b ?: return
                val color = b.color?.let { readableOn(Color(it), page) } ?: lineColor
                val wide = b.widthPt * ptPx
                // Two or three lines beside each other need room to be seen as such.
                if (b.stripes.size < 2 || wide < b.stripes.size) { lines += DrawOp.Line(x1, y1, x2, y2, wide.coerceIn(1f, 6f), color, b.dash); return }
                val more = (wide.coerceAtMost(12f) / b.widthPt)
                var at = -wide.coerceAtMost(12f) / 2
                b.stripes.forEachIndexed { i, s ->
                    val aside = at + s * more / 2
                    at += s * more
                    if (i % 2 == 0) lines += if (y1 == y2) DrawOp.Line(x1, y1 + aside, x2, y2 + aside, s * more, color) else DrawOp.Line(x1 + aside, y1, x2 + aside, y2, s * more, color)
                }
            }
            edge(cell.c.top, cell.x, y, cell.x + cell.w, y)
            edge(cell.c.bottom, cell.x, y + h, cell.x + cell.w, y + h)
            edge(cell.c.left, cell.x, y, cell.x, y + h)
            edge(cell.c.right, cell.x + cell.w, y, cell.x + cell.w, y + h)
        }
        fun firstLook(c: com.office.core.docx.LayoutCell) =
            (c.items.firstOrNull { it is LayoutItem.Para } as? LayoutItem.Para)?.runs?.firstOrNull()?.look
        val boxes = cells.map { cell ->
            val y = ys[cell.ri]
            val h = ys[(cell.ri + cell.c.rowSpan).coerceAtMost(rowCount)] - y
            // An empty cell (a new row, say) is typed in the look of the nearest filled cell of its column.
            val fallback = if (firstLook(cell.c) != null) null else
                cells.filter { it !== cell && firstLook(it.c) != null }
                    .minByOrNull { (if (it.tc == cell.tc) 0 else 1000) + kotlin.math.abs(it.ri - cell.ri) }?.let { firstLook(it.c) }
            CellBox(cell.ri, cell.tc, cell.x, y, cell.w, h, pad, vpad, cell.c.fill?.let { Color(it) }, cellStyle(cell.c, fallback))
        }
        return MeasuredBlock(width, ys.last() + 1f, ops + lines, t.text.replace("\uFFFC", ""), boxes)
    }

    /** How the first paragraph of [cell] looks, so the editor laid over it matches. */
    private fun cellStyle(cell: com.office.core.docx.LayoutCell, fallback: com.office.core.text.RunLook? = null): TextStyle {
        val para = cell.items.firstOrNull { it is LayoutItem.Para } as? LayoutItem.Para
        val bg = cell.fill?.let { Color(it) } ?: page
        val base = TextStyle(color = ink(bg), fontSize = baseSp.sp)
        val look = para?.runs?.firstOrNull()?.look ?: fallback
        val styled = if (look != null) base.merge(lookSpanStyle(look, baseSp, bg)) else base
        return styled.copy(
            textAlign = when (para?.alignment) {
                Alignment.CENTER -> TextAlign.Center
                Alignment.END -> TextAlign.End
                else -> TextAlign.Start
            },
        )
    }
}

/** No drawing is higher than this, in points at the size of the text. */
private const val MOST_HIGH = 380f

private fun DrawOp.shift(dx: Float, dy: Float): DrawOp = when (this) {
    is DrawOp.Fill -> DrawOp.Fill(x + dx, y + dy, w, h, color)
    is DrawOp.Line -> DrawOp.Line(x1 + dx, y1 + dy, x2 + dx, y2 + dy, width, color, dash)
    is DrawOp.Text -> DrawOp.Text(x + dx, y + dy, layout)
    is DrawOp.Picture -> DrawOp.Picture(x + dx, y + dy, w, h, image)
    is DrawOp.Shapes -> DrawOp.Shapes(x + dx, y + dy, w, h, drawn, sheet)
}

private fun DrawScope.draw(ops: List<DrawOp>, placeholder: Color) {
    for (op in ops) {
        when (op) {
            is DrawOp.Fill -> drawRect(op.color, Offset(op.x, op.y), Size(op.w, op.h))
            is DrawOp.Line -> drawLine(op.color, Offset(op.x1, op.y1), Offset(op.x2, op.y2), op.width, pathEffect = dashes(op.dash, op.width))
            is DrawOp.Text -> drawText(op.layout, topLeft = Offset(op.x, op.y))
            is DrawOp.Picture -> {
                val img = op.image
                if (img != null) {
                    drawImage(img, dstOffset = IntOffset(op.x.toInt(), op.y.toInt()), dstSize = IntSize(op.w.toInt().coerceAtLeast(1), op.h.toInt().coerceAtLeast(1)))
                } else {
                    drawRect(placeholder, Offset(op.x, op.y), Size(op.w, op.h))
                }
            }
            is DrawOp.Shapes -> drawShapes(op)
        }
    }
}

private fun DrawScope.drawShapes(op: DrawOp.Shapes) = drawIntoCanvas { canvas ->
    val c = canvas.nativeCanvas
    val scale = if (op.drawn.width > 0.1f) op.w / op.drawn.width else op.h / op.drawn.height.coerceAtLeast(0.1f)
    val edge = Drawings.EDGE
    c.save()
    c.translate(op.x, op.y)
    c.scale(scale, scale)
    if (op.sheet) c.drawRoundRect(-3f, -3f, op.drawn.width + 3f, op.drawn.height + 3f, 3f, 3f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = SHEET })
    c.translate(-edge, -edge)
    c.drawPicture(op.drawn.picture)
    c.restore()
}

private const val SHEET = 0xFFF7F8F8.toInt()

/** Whether [items] are one picture and no shapes. */
internal fun isPicture(items: List<LayoutItem>): Boolean = (items.singleOrNull() as? LayoutItem.Picture)?.shapes?.isEmpty() == true

/** Shapes and text boxes as large as there is room, on a light sheet. */
@Composable
internal fun DrawingView(items: List<LayoutItem>, width: Dp, painter: Drawings?) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val measurer = rememberTextMeasurer()
    val edge = 8.dp
    val block = remember(items, width) {
        val ink = Color(0xFF1B1C1E)
        LayoutMeasure(measurer, density, 16f, ink, Color(SHEET), ink, painter).items(items, with(density) { (width - edge * 2).toPx() })
    }
    MeasuredBlockView(block, Modifier.background(Color(SHEET)).padding(edge))
}

/** Draws a measured block; its text is exposed to accessibility services and tests. */
@Composable
internal fun MeasuredBlockView(block: MeasuredBlock, modifier: Modifier = Modifier, placeholder: Color = Color.LightGray, onClick: (() -> Unit)? = null) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val w: Dp = with(density) { block.width.toDp() }
    val h: Dp = with(density) { block.height.toDp() }
    Box(
        modifier
            .width(w)
            .height(h)
            .semantics { text = AnnotatedString(block.text) }
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Canvas(Modifier.width(w).height(h)) { draw(block.ops, placeholder) }
    }
}

/** A page break: a dashed line across the text column. */
@Composable
internal fun PageBreakBlock(width: Dp, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.width(width).height(PAGE_BREAK_HEIGHT.dp)) {
        val y = size.height / 2
        drawLine(color, Offset(0f, y), Offset(size.width, y), 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f)))
    }
}

internal const val PAGE_BREAK_HEIGHT = 28

/** A header or footer: drawn full width with a thin rule on the side that faces the text. */
@Composable
internal fun HeaderFooterBlock(block: MeasuredBlock, rule: Color, ruleBelow: Boolean, modifier: Modifier = Modifier) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    Box(modifier.fillMaxWidth()) {
        MeasuredBlockView(block)
        Canvas(Modifier.width(with(density) { block.width.toDp() }).height(with(density) { block.height.toDp() + 6.dp })) {
            val y = if (ruleBelow) size.height - 1f else 0f
            drawLine(rule, Offset(0f, y), Offset(size.width, y), 1f)
        }
    }
}
