package com.office.app.ui.pdf

import android.graphics.Paint
import android.graphics.Typeface
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import com.office.app.ui.ink.InkPainter
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** A stroke drawn but not yet written into the file. */
data class PendingStroke(val id: Long, val page: Int, val points: List<PagePoint>, val style: InkStyle)

internal fun rgbColor(rgb: Int, alpha: Float = 1f): Color = Color(0xFF000000L or (rgb.toLong() and 0xFFFFFF)).copy(alpha = alpha)

/** Layouts are measured once per text and size. */
private object MarkLayouts {
    private val text = LruCache<Triple<String, Float, Boolean>, TextBoxLayout>(64)
    private val stamps = LruCache<StampSpec, StampLayout>(32)

    fun text(s: String, size: Float, boxed: Boolean): TextBoxLayout {
        val key = Triple(s, size, boxed)
        return text.get(key) ?: TextBoxLayout(s, size, boxed).also { text.put(key, it) }
    }

    fun stamp(spec: StampSpec): StampLayout = stamps.get(spec) ?: StampLayout(spec).also { stamps.put(spec, it) }
}

/** Draws strokes; every thread needs one of its own. */
private val inkPainters = object : ThreadLocal<InkPainter>() {
    override fun initialValue() = InkPainter { null }
}

/** Draws handwriting as the pen left it, over the whole page. */
internal fun DrawScope.drawInk(ink: MarkInk, strokes: List<com.office.core.ink.Stroke> = ink.strokes) = drawIntoCanvas {
    val c = it.nativeCanvas
    val k = size.width / ink.width
    c.save()
    c.scale(k, size.height / ink.height)
    inkPainters.get()!!.items(c, strokes, k, dark = false)
    c.restore()
}

/**
 * Draws the annotations of one page over its rendered image, since Android's PDF renderer leaves them out, and
 * the strokes still waiting to be written. Marks the eraser touched are left out at once.
 */
@Composable
internal fun MarkLayer(
    page: Int,
    marks: List<AnnotationInfo>,
    pageWidthPt: Float,
    hidden: Map<String, Hidden>,
    ghosts: List<AnnotationInfo>,
    pending: List<PendingStroke>,
    modifier: Modifier = Modifier,
    /** The page's handwriting, where the file does not have it yet: instead of what the annotations say. */
    ink: MarkInk? = null,
) {
    Canvas(modifier.fillMaxSize()) {
        val k = size.width / pageWidthPt
        for (a in marks) {
            if (a.page != page || a.inPage || (ink != null && a.ink != null && !a.locked)) continue
            val h = hidden[a.markKey]
            if (h != null && h.strokes == null) continue
            drawMark(a, k, h?.strokes)
        }
        ink?.let { drawInk(it) }
        for (g in ghosts) if (g.page == page) drawMark(g, k)
        for (s in pending) {
            if (s.page != page) continue
            drawInk(listOf(s.points.map { Offset(it.x * size.width, it.y * size.height) }), rgbColor(s.style.rgb), s.style.widthPt * k, s.style.opacity)
        }
    }
}

/** Adds a smooth line through [p] to [path]: the same curve the file's appearance uses. */
internal fun smoothPath(path: Path, p: List<Offset>) {
    val n = p.size
    if (n == 0) return
    path.moveTo(p[0].x, p[0].y)
    if (n == 1) {
        path.lineTo(p[0].x + 0.01f, p[0].y)
        return
    }
    if (n == 2) {
        path.lineTo(p[1].x, p[1].y)
        return
    }
    val m = (p[0] + p[1]) / 2f
    path.lineTo(m.x, m.y)
    for (i in 1 until n - 1) {
        val next = (p[i] + p[i + 1]) / 2f
        path.quadraticTo(p[i].x, p[i].y, next.x, next.y)
    }
    path.lineTo(p[n - 1].x, p[n - 1].y)
}

/** Strokes in one path, so a see-through marker does not darken where its own strokes cross. */
internal fun DrawScope.drawInk(strokes: List<List<Offset>>, color: Color, width: Float, opacity: Float) {
    if (strokes.isEmpty()) return
    val path = Path()
    strokes.forEach { smoothPath(path, it) }
    drawPath(
        path,
        color.copy(alpha = opacity),
        style = Stroke(width.coerceAtLeast(1f), cap = StrokeCap.Round, join = StrokeJoin.Round),
        blendMode = if (opacity < 1f) BlendMode.Multiply else BlendMode.SrcOver,
    )
}

/** The two ends of an open arrow head at [b] for a line from [a]; [len] is the head's length. */
internal fun arrowHeadPx(a: Offset, b: Offset, len: Float): Pair<Offset, Offset> {
    val angle = atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())
    val spread = Math.toRadians(27.0)
    return Offset(b.x - len * cos(angle - spread).toFloat(), b.y - len * sin(angle - spread).toFloat()) to
        Offset(b.x - len * cos(angle + spread).toFloat(), b.y - len * sin(angle + spread).toFloat())
}

/** A shape between two corners (or from [a] to [b] for lines), as [PdfMarks.addShape] writes it. */
internal fun DrawScope.drawShape(kind: ShapeKind, a: Offset, b: Offset, color: Color, width: Float, k: Float) {
    val stroke = Stroke(width.coerceAtLeast(1f), cap = StrokeCap.Round, join = StrokeJoin.Round)
    val tl = Offset(min(a.x, b.x), min(a.y, b.y))
    val sz = Size(kotlin.math.abs(a.x - b.x), kotlin.math.abs(a.y - b.y))
    when (kind) {
        ShapeKind.RECTANGLE -> drawRect(color, tl, sz, style = stroke)
        ShapeKind.ELLIPSE -> drawOval(color, tl, sz, style = stroke)
        ShapeKind.LINE -> drawLine(color, a, b, strokeWidth = stroke.width, cap = StrokeCap.Round)
        ShapeKind.ARROW -> {
            drawLine(color, a, b, strokeWidth = stroke.width, cap = StrokeCap.Round)
            val (h1, h2) = arrowHeadPx(a, b, max(7f * k, width * 4.5f))
            val path = Path().apply { moveTo(h1.x, h1.y); lineTo(b.x, b.y); lineTo(h2.x, h2.y) }
            drawPath(path, color, style = stroke)
        }
    }
}

/** Draws one annotation; [k] is pixels per point and [hiddenStrokes] are ink strokes the eraser took away. */
internal fun DrawScope.drawMark(a: AnnotationInfo, k: Float, hiddenStrokes: Set<StrokeKey>? = null) {
    val w = size.width
    val h = size.height
    fun px(p: PagePoint) = Offset(p.x * w, p.y * h)
    val color = rgbColor(a.color)
    val tl = Offset(a.left * w, a.top * h)
    val sz = Size((a.right - a.left) * w, (a.bottom - a.top) * h)
    val width = a.widthPt * k
    when (a.subtype) {
        "Ink" -> {
            fun shown(s: List<PagePoint>) = hiddenStrokes == null || hiddenStrokes.none { it.matches(s.size, s.first()) }
            val own = a.ink?.takeIf { it.own }
            if (own != null) drawInk(own, if (hiddenStrokes == null) own.strokes else own.strokes.filterIndexed { i, _ -> shown(a.paths[i]) })
            else drawInk(a.paths.filter(::shown).map { s -> s.map(::px) }, color, width, a.opacity)
        }
        "Highlight" -> {
            val path = Path()
            val quads = a.quads.filter { it.size == 4 }
            if (quads.isEmpty()) {
                path.addRect(Rect(tl, sz))
            } else {
                quads.forEach { q ->
                    val poly = MarkHits.quadPolygon(q.map(::px))
                    path.moveTo(poly[0].x, poly[0].y)
                    poly.drop(1).forEach { path.lineTo(it.x, it.y) }
                    path.close()
                }
            }
            drawPath(path, color.copy(alpha = a.opacity), blendMode = BlendMode.Multiply)
        }
        "Underline", "StrikeOut", "Squiggly" -> {
            val quads = a.quads.filter { it.size == 4 }.map { q -> q.map(::px) }.ifEmpty {
                listOf(listOf(tl, Offset(tl.x + sz.width, tl.y), Offset(tl.x, tl.y + sz.height), Offset(tl.x + sz.width, tl.y + sz.height)))
            }
            quads.forEach { drawMarkupLine(a.subtype, it, color.copy(alpha = a.opacity)) }
        }
        "Square", "Circle" -> {
            val half = width / 2
            val inner = Rect(tl.x + half, tl.y + half, tl.x + sz.width - half, tl.y + sz.height - half)
            if (inner.width <= 0f || inner.height <= 0f) return
            a.fill?.let { f ->
                if (a.subtype == "Square") drawRect(rgbColor(f, a.opacity), inner.topLeft, inner.size) else drawOval(rgbColor(f, a.opacity), inner.topLeft, inner.size)
            }
            if (width > 0f) {
                val stroke = Stroke(width, join = StrokeJoin.Round)
                if (a.subtype == "Square") drawRect(color.copy(alpha = a.opacity), inner.topLeft, inner.size, style = stroke)
                else drawOval(color.copy(alpha = a.opacity), inner.topLeft, inner.size, style = stroke)
            }
        }
        "Line" -> if (a.line.size >= 2) {
            val p1 = px(a.line[0])
            val p2 = px(a.line[1])
            val c = color.copy(alpha = a.opacity)
            drawLine(c, p1, p2, strokeWidth = width.coerceAtLeast(1f), cap = StrokeCap.Round)
            drawLineEnd(a.lineStart, p2, p1, c, width, k)
            drawLineEnd(a.lineEnd, p1, p2, c, width, k)
        }
        "Polygon", "PolyLine" -> {
            val pts = a.paths.firstOrNull()?.map(::px).orEmpty()
            if (pts.size < 2) return
            val path = Path().apply {
                moveTo(pts[0].x, pts[0].y)
                pts.drop(1).forEach { lineTo(it.x, it.y) }
                if (a.subtype == "Polygon") close()
            }
            a.fill?.takeIf { a.subtype == "Polygon" }?.let { drawPath(path, rgbColor(it, a.opacity)) }
            drawPath(path, color.copy(alpha = a.opacity), style = Stroke(width.coerceAtLeast(1f), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        "FreeText" -> drawTextBox(a, k, tl, sz)
        "Stamp" -> drawStamp(a, k, tl, sz)
        "Text" -> {
            // A sticky note: a small folded sheet in the note's colour.
            val s = 16f * k
            val fold = s * 0.3f
            val note = Path().apply {
                moveTo(tl.x, tl.y)
                lineTo(tl.x + s - fold, tl.y)
                lineTo(tl.x + s, tl.y + fold)
                lineTo(tl.x + s, tl.y + s)
                lineTo(tl.x, tl.y + s)
                close()
            }
            drawPath(note, color)
            drawPath(note, Color.Black.copy(alpha = 0.45f), style = Stroke(max(1f, 0.8f * k)))
            for (i in 1..3) {
                val y = tl.y + s * (0.3f + 0.18f * i)
                drawLine(Color.Black.copy(alpha = 0.45f), Offset(tl.x + s * 0.2f, y), Offset(tl.x + s * 0.8f, y), strokeWidth = max(1f, 0.8f * k))
            }
        }
    }
}

/** The line of an underline, strike-out or squiggle along one quad (corners upper left, upper right, lower left, lower right). */
private fun DrawScope.drawMarkupLine(subtype: String, q: List<Offset>, color: Color) {
    val up = q[0] - q[2]
    val height = up.getDistance().coerceAtLeast(1f)
    val width = (height / 14f).coerceAtLeast(1f)
    val t = if (subtype == "StrikeOut") 0.46f else 0.12f
    val s = q[2] + up * t
    val e = q[3] + up * t
    if (subtype != "Squiggly") {
        drawLine(color, s, e, strokeWidth = width, cap = StrokeCap.Round)
        return
    }
    val len = (e - s).getDistance()
    val step = (height / 5f).coerceAtLeast(1.5f)
    val n = (len / step).toInt().coerceAtLeast(2)
    val amp = up * 0.06f
    val path = Path()
    for (i in 0..n) {
        val f = i / n.toFloat()
        val pt = s + (e - s) * f + amp * (if (i % 2 == 0) 1f else -1f)
        if (i == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
    }
    drawPath(path, color, style = Stroke(width, join = StrokeJoin.Round))
}

/** An arrow head at [at] for a line coming from [from], for the line ending styles that point. */
private fun DrawScope.drawLineEnd(style: String?, from: Offset, at: Offset, color: Color, width: Float, k: Float) {
    val open = style == "OpenArrow"
    if (!open && style != "ClosedArrow") return
    val (h1, h2) = arrowHeadPx(from, at, max(7f * k, width * 4.5f))
    val path = Path().apply {
        moveTo(h1.x, h1.y)
        lineTo(at.x, at.y)
        lineTo(h2.x, h2.y)
        if (!open) close()
    }
    if (open) drawPath(path, color, style = Stroke(width.coerceAtLeast(1f), cap = StrokeCap.Round, join = StrokeJoin.Round))
    else drawPath(path, color)
}

/** A paint like the one the file's text outlines are made with: text is laid out at its size, then scaled. */
private fun textPaint(typeface: Typeface, rgb: Int, alpha: Float = 1f) = markPaint(typeface).apply {
    color = (((alpha.coerceIn(0f, 1f) * 255).toInt() shl 24) or (rgb and 0xFFFFFF))
}

/** Draws [text] [sizePx] high with its baseline starting at ([x], [y]), as wide as in the file at any zoom. */
private fun android.graphics.Canvas.drawScaledText(text: String, x: Float, y: Float, sizePx: Float, paint: Paint) {
    val s = sizePx / paint.textSize
    save()
    translate(x, y)
    scale(s, s)
    drawText(text, 0f, 0f, paint)
    restore()
}

private fun DrawScope.drawTextBox(a: AnnotationInfo, k: Float, tl: Offset, sz: Size) {
    val boxed = a.fill != null || a.widthPt > 0f
    a.fill?.let { drawRect(rgbColor(it), tl, sz) }
    if (a.widthPt > 0f) {
        val bw = a.widthPt * k
        drawRect(rgbColor(a.color), tl + Offset(bw / 2, bw / 2), Size(sz.width - bw, sz.height - bw), style = Stroke(bw))
    }
    if (a.text.isEmpty()) return
    val layout = MarkLayouts.text(a.text, a.fontSizePt, boxed)
    val paint = textPaint(MarkFonts.text, a.color)
    drawIntoCanvas { canvas ->
        layout.lines.forEachIndexed { i, line ->
            canvas.nativeCanvas.drawScaledText(line, tl.x + layout.pad * k, tl.y + layout.baseline(i) * k, a.fontSizePt * k, paint)
        }
    }
}

private fun DrawScope.drawStamp(a: AnnotationInfo, k: Float, tl: Offset, sz: Size) {
    val spec = StampSpec.parse(a.name, a.text)
    if (spec != null) {
        drawStampSpec(spec, tl, sz.width, a.opacity)
        return
    }
    // A stamp from another app: its name in a frame.
    val label = (a.name ?: a.text.lineSequence().firstOrNull().orEmpty())
        .replace(Regex("([a-z])([A-Z])"), "$1 $2").uppercase()
    val color = rgbColor(a.color.takeIf { it != 0 } ?: 0xC0392B)
    val bw = max(1f, 2f * k)
    drawRoundRect(color, tl + Offset(bw / 2, bw / 2), Size(sz.width - bw, sz.height - bw), CornerRadius(4f * k), style = Stroke(bw))
    if (label.isBlank()) return
    val paint = textPaint(MarkFonts.stamp, a.color.takeIf { it != 0 } ?: 0xC0392B)
    val ref = paint.textSize
    val fit = min(sz.width * 0.85f / paint.measureText(label).coerceAtLeast(1f) * ref, sz.height * 0.6f)
    val f = fit / ref
    val fm = paint.fontMetrics
    drawIntoCanvas {
        it.nativeCanvas.drawScaledText(
            label, tl.x + (sz.width - paint.measureText(label) * f) / 2, tl.y + sz.height / 2 - (fm.ascent + fm.descent) * f / 2, fit, paint,
        )
    }
}

/** A stamp of this app at [topLeft], [widthPx] wide, as [PdfMarks.addStamp] writes it. */
internal fun DrawScope.drawStampSpec(spec: StampSpec, topLeft: Offset, widthPx: Float, alpha: Float = 1f) {
    val layout = MarkLayouts.stamp(spec)
    val s = widthPx / layout.width
    val color = rgbColor(spec.kind.rgb, alpha)
    if (layout.symbol) {
        val path = Path()
        layout.symbolStrokes().forEach { pts ->
            path.moveTo(topLeft.x + pts[0] * s, topLeft.y + pts[1] * s)
            var j = 2
            while (j + 1 < pts.size) {
                path.lineTo(topLeft.x + pts[j] * s, topLeft.y + pts[j + 1] * s)
                j += 2
            }
        }
        drawPath(path, color, style = Stroke(layout.symbolWidth * s, cap = StrokeCap.Round, join = StrokeJoin.Round))
        return
    }
    val inset = layout.border / 2 * s
    drawRoundRect(
        color,
        topLeft + Offset(inset, inset),
        Size((layout.width - layout.border) * s, (layout.height - layout.border) * s),
        CornerRadius(layout.radius * s),
        style = Stroke(layout.border * s),
    )
    drawIntoCanvas { canvas ->
        val paint = textPaint(MarkFonts.stamp, spec.kind.rgb, alpha)
        canvas.nativeCanvas.drawScaledText(layout.label, topLeft.x + layout.labelX * s, topLeft.y + layout.labelBaseline * s, layout.labelSize * s, paint)
        layout.date?.let { d ->
            canvas.nativeCanvas.drawScaledText(d, topLeft.x + layout.dateX * s, topLeft.y + layout.dateBaseline * s, layout.dateSize * s, paint)
        }
    }
}

/** Height of a stamp drawn [widthPx] wide. */
internal fun stampHeight(spec: StampSpec, widthPx: Float): Float {
    val layout = MarkLayouts.stamp(spec)
    return widthPx * layout.height / layout.width
}
