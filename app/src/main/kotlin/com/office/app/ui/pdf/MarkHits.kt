package com.office.app.ui.pdf

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Key under which an annotation is hidden while the eraser's change is written. */
internal val AnnotationInfo.markKey: String get() = id?.let { "id:$it" } ?: "at:$page:$index:$subtype"

/** An annotation the eraser touched: all of it ([strokes] null) or some strokes of an ink drawing. */
data class Hidden(val strokes: Set<StrokeKey>?, val generation: Int)

/** Hit tests on what the viewer draws over a page, in pixels of the page as shown. */
internal object MarkHits {

    fun segmentDistance(p: Offset, a: Offset, b: Offset): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val len2 = dx * dx + dy * dy
        val t = if (len2 <= 1e-6f) 0f else (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).coerceIn(0f, 1f)
        return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
    }

    fun polylineDistance(p: Offset, pts: List<Offset>, closed: Boolean = false): Float {
        if (pts.isEmpty()) return Float.MAX_VALUE
        if (pts.size == 1) return (p - pts[0]).getDistance()
        var best = Float.MAX_VALUE
        for (i in 0 until pts.size - 1) best = min(best, segmentDistance(p, pts[i], pts[i + 1]))
        if (closed) best = min(best, segmentDistance(p, pts.last(), pts[0]))
        return best
    }

    /** Whether [p] is inside the polygon [poly] (even-odd rule). */
    fun inside(p: Offset, poly: List<Offset>): Boolean {
        var inside = false
        var j = poly.lastIndex
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[j]
            if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
            j = i
        }
        return inside
    }

    fun ellipse(left: Float, top: Float, right: Float, bottom: Float, n: Int = 48): List<Offset> {
        val cx = (left + right) / 2
        val cy = (top + bottom) / 2
        val rx = (right - left) / 2
        val ry = (bottom - top) / 2
        return (0 until n).map { i ->
            val t = 2 * Math.PI * i / n
            Offset(cx + rx * cos(t).toFloat(), cy + ry * sin(t).toFloat())
        }
    }

    /** Corners of a text markup quad in drawing order (upper left, upper right, lower right, lower left). */
    fun quadPolygon(q: List<Offset>): List<Offset> = listOf(q[0], q[1], q[3], q[2])

    /**
     * What an eraser of [radius] pixels at [p] touches among [marks] on a page drawn [w] by [h] pixels, [k] pixels
     * per point: whole annotations, or some strokes of ink drawings.
     */
    fun erase(marks: List<AnnotationInfo>, p: Offset, w: Float, h: Float, k: Float, radius: Float): List<Pair<AnnotationInfo, Set<StrokeKey>?>> {
        fun px(q: PagePoint) = Offset(q.x * w, q.y * h)
        val out = ArrayList<Pair<AnnotationInfo, Set<StrokeKey>?>>()
        for (a in marks) {
            val half = a.widthPt * k / 2
            val reach = radius + half
            val box = listOf(Offset(a.left * w, a.top * h), Offset(a.right * w, a.top * h), Offset(a.right * w, a.bottom * h), Offset(a.left * w, a.bottom * h))
            // A quick test against the annotation's rectangle first.
            if (p.x < a.left * w - reach || p.x > a.right * w + reach || p.y < a.top * h - reach || p.y > a.bottom * h + reach) continue
            when (a.subtype) {
                "Ink" -> {
                    val hit = a.paths.filter { s -> polylineDistance(p, s.map(::px)) <= reach }
                    if (hit.isNotEmpty()) out += a to (if (hit.size == a.paths.size) null else hit.map(StrokeKey::of).toSet())
                }
                "Line" -> if (a.line.size >= 2 && segmentDistance(p, px(a.line[0]), px(a.line[1])) <= reach) out += a to null
                "Polygon", "PolyLine" -> {
                    val poly = a.paths.firstOrNull()?.map(::px).orEmpty()
                    val closed = a.subtype == "Polygon"
                    if (polylineDistance(p, poly, closed) <= reach || (closed && a.fill != null && inside(p, poly))) out += a to null
                }
                "Square", "Circle" -> {
                    val l = a.left * w + half
                    val t = a.top * h + half
                    val r = a.right * w - half
                    val b = a.bottom * h - half
                    val outline = if (a.subtype == "Square") listOf(Offset(l, t), Offset(r, t), Offset(r, b), Offset(l, b)) else ellipse(l, t, r, b)
                    if (polylineDistance(p, outline, closed = true) <= reach || (a.fill != null && inside(p, outline))) out += a to null
                }
                in MARKUP_SUBTYPES -> {
                    val polys = a.quads.filter { it.size == 4 }.map { q -> quadPolygon(q.map(::px)) }.ifEmpty { listOf(box) }
                    if (polys.any { inside(p, it) || polylineDistance(p, it, closed = true) <= radius }) out += a to null
                }
                // Text boxes, stamps, notes and anything else: the whole rectangle.
                else -> out += a to null
            }
        }
        return out
    }

    /** Whether a stroke of [points] drawn [halfWidth] pixels either side of its line passes within [radius] of [p]. */
    fun strokeHit(points: List<PagePoint>, p: Offset, w: Float, h: Float, halfWidth: Float, radius: Float): Boolean =
        polylineDistance(p, points.map { Offset(it.x * w, it.y * h) }) <= radius + halfWidth

    // --- text -----------------------------------------------------------------------------------------------

    /** The word under [p], or the closest one on the nearest line; -1 when the page has no text. */
    fun nearestWord(words: List<PdfWord>, p: PagePoint): Int {
        if (words.isEmpty()) return -1
        words.indexOfFirst { p in it }.let { if (it >= 0) return it }
        return words.indices.minBy { i -> distance(words[i], p) }
    }

    private fun distance(w: PdfWord, p: PagePoint): Float {
        val dy = when { p.y < w.top -> w.top - p.y; p.y > w.bottom -> p.y - w.bottom; else -> 0f }
        val dx = when { p.x < w.left -> w.left - p.x; p.x > w.right -> p.x - w.right; else -> 0f }
        return dy * 4 + dx
    }

    /** Like [nearestWord], but only a word on about the same line as [p] counts; -1 otherwise. */
    fun wordNear(words: List<PdfWord>, p: PagePoint, maxDy: Float = 0.015f): Int {
        val i = nearestWord(words, p)
        if (i < 0) return -1
        val w = words[i]
        val dy = when { p.y < w.top -> w.top - p.y; p.y > w.bottom -> p.y - w.bottom; else -> 0f }
        return if (dy <= maxDy) i else -1
    }

    /** The words from the one near [a] to the one near [b] in reading order; empty when there is no text near. */
    fun wordsBetween(words: List<PdfWord>, a: PagePoint, b: PagePoint): List<PdfWord> {
        val i = wordNear(words, a)
        val j = wordNear(words, b)
        if (i < 0 && j < 0) return emptyList()
        val from = if (i >= 0) i else j
        val to = if (j >= 0) j else i
        return words.subList(min(from, to), max(from, to) + 1)
    }

    /** One box per line of [words], a little taller than the letters so marks do not touch them. */
    fun lineBoxes(words: List<PdfWord>): List<PageBox> = words.groupBy { it.line }.values.map { ws ->
        val top = ws.minOf { it.top }
        val bottom = ws.maxOf { it.bottom }
        val pad = (bottom - top) * 0.08f
        PageBox(ws.minOf { it.left }, top - pad, ws.maxOf { it.right }, bottom + pad)
    }

    /** A rectangle from two corners, or null when it is too small to mean anything. */
    fun boxOf(a: PagePoint, b: PagePoint, minSize: Float = 0.004f): PageBox? {
        val box = PageBox(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))
        return box.takeIf { abs(a.x - b.x) >= minSize && abs(a.y - b.y) >= minSize }
    }
}
