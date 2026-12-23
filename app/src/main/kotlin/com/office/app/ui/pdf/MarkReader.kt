package com.office.app.ui.pdf

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Text markup subtypes: their quads cover the marked text. */
internal val MARKUP_SUBTYPES = setOf("Highlight", "Underline", "StrikeOut", "Squiggly")

/**
 * Identifies one stroke of an ink drawing by its number of points and where it starts, so a stroke can be found
 * again after other strokes or annotations were removed.
 */
data class StrokeKey(val size: Int, val x: Float, val y: Float) {
    fun matches(size: Int, p: PagePoint): Boolean = size == this.size && abs(p.x - x) < 1e-3f && abs(p.y - y) < 1e-3f

    companion object {
        fun of(points: List<PagePoint>): StrokeKey = StrokeKey(points.size, points.firstOrNull()?.x ?: 0f, points.firstOrNull()?.y ?: 0f)
    }
}

internal fun rgbOf(r: Float, g: Float, b: Float): Int {
    fun ch(v: Float) = (v.coerceIn(0f, 1f) * 255 + 0.5f).toInt()
    return (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
}

/** Reads the annotations of a document into what the viewer draws over its pages (Android's renderer leaves them out). */
object MarkReader {
    private val INK_LIST = COSName.getPDFName("InkList")
    private val VERTICES = COSName.getPDFName("Vertices")
    private val QUAD_POINTS = COSName.getPDFName("QuadPoints")
    private val LINE = COSName.getPDFName("L")
    private val LINE_ENDS = COSName.getPDFName("LE")
    private val INTERIOR = COSName.getPDFName("IC")
    private val BORDER_STYLE = COSName.getPDFName("BS")
    private val WIDTH = COSName.getPDFName("W")
    private val BORDER = COSName.getPDFName("Border")
    private val OPACITY = COSName.getPDFName("CA")
    private val COLOR = COSName.getPDFName("C")
    private val UNIQUE_NAME = COSName.getPDFName("NM")
    private val SKIPPED = setOf("Widget", "Link", "Popup")

    fun read(doc: PDDocument): List<AnnotationInfo> {
        val out = ArrayList<AnnotationInfo>()
        doc.pages.forEachIndexed { pageIndex, page ->
            val list = runCatching { page.annotations }.getOrNull() ?: return@forEachIndexed
            list.forEachIndexed { i, ann ->
                runCatching { info(page, pageIndex, i, ann.cosObject) }.getOrNull()?.let { out += it }
            }
        }
        return out
    }

    private fun info(page: PDPage, pageIndex: Int, index: Int, d: COSDictionary): AnnotationInfo? {
        val subtype = d.getNameAsString(COSName.SUBTYPE) ?: return null
        if (subtype in SKIPPED) return null
        // Hidden (2) and no-view (32) annotations are not shown by other apps either.
        if (d.getInt(COSName.F, 0) and (2 or 32) != 0) return null
        val r = (d.getDictionaryObject(COSName.RECT) as? COSArray)?.floats()?.takeIf { it.size >= 4 } ?: return null
        fun pt(x: Float, y: Float) = PdfTools.fromUser(page, x, y)
        fun points(a: FloatArray): List<PagePoint> = (0 until a.size / 2).map { pt(a[2 * it], a[2 * it + 1]) }
        val c1 = pt(min(r[0], r[2]), max(r[1], r[3]))
        val c2 = pt(max(r[0], r[2]), min(r[1], r[3]))
        val freeText = subtype == "FreeText"
        val da = d.getString(COSName.DA)
        val color = if (freeText) daColor(da) ?: 0x000000 else colorOf(d.getDictionaryObject(COLOR)) ?: defaultColor(subtype)
        val width = (d.getDictionaryObject(BORDER_STYLE) as? COSDictionary)?.let { bs ->
            (bs.getDictionaryObject(WIDTH) as? COSNumber)?.floatValue()
        } ?: (d.getDictionaryObject(BORDER) as? COSArray)?.floats()?.getOrNull(2) ?: 1f
        val opacity = ((d.getDictionaryObject(OPACITY) as? COSNumber)?.floatValue() ?: 1f).coerceIn(0f, 1f)
        val ends = (d.getDictionaryObject(LINE_ENDS) as? COSArray)
        val ink = if (subtype == "Ink") inkLists(d) else emptyList()
        return AnnotationInfo(
            page = pageIndex,
            index = index,
            subtype = subtype,
            text = d.getString(COSName.CONTENTS).orEmpty(),
            left = min(c1.x, c2.x),
            top = min(c1.y, c2.y),
            right = max(c1.x, c2.x),
            bottom = max(c1.y, c2.y),
            color = color,
            fontSizePt = da?.let { Regex("([0-9]*\\.?[0-9]+)\\s+Tf").find(it)?.groupValues?.get(1)?.toFloatOrNull() }
                ?.takeIf { it > 0f } ?: 12f,
            id = d.getString(UNIQUE_NAME),
            widthPt = width.coerceIn(0f, 100f),
            opacity = opacity,
            paths = when (subtype) {
                "Ink" -> ink.map(::points)
                "Polygon", "PolyLine" -> listOfNotNull((d.getDictionaryObject(VERTICES) as? COSArray)?.floats()?.takeIf { it.size >= 4 }?.let(::points))
                else -> emptyList()
            },
            line = if (subtype == "Line") {
                (d.getDictionaryObject(LINE) as? COSArray)?.floats()?.takeIf { it.size >= 4 }?.let { points(it.copyOf(4)) }.orEmpty()
            } else {
                emptyList()
            },
            lineStart = (ends?.getObject(0) as? COSName)?.name,
            lineEnd = (ends?.getObject(1) as? COSName)?.name,
            quads = if (subtype in MARKUP_SUBTYPES) {
                (d.getDictionaryObject(QUAD_POINTS) as? COSArray)?.floats()?.let { q ->
                    (0 until q.size / 8).map { points(q.copyOfRange(8 * it, 8 * it + 8)) }
                }.orEmpty()
            } else {
                emptyList()
            },
            fill = colorOf(d.getDictionaryObject(if (freeText) COLOR else INTERIOR)),
            name = if (subtype == "Stamp") d.getNameAsString(COSName.NAME) else null,
            ink = runCatching { PdfInk.read(page, d, ink, color, width.coerceIn(0f, 100f), opacity) }.getOrNull(),
            // Read-only, locked, or with locked contents.
            locked = d.getInt(COSName.F, 0) and (64 or 128 or 512) != 0,
            inPage = PdfLook.inPage(d),
        )
    }

    private fun inkLists(d: COSDictionary): List<FloatArray> = (d.getDictionaryObject(INK_LIST) as? COSArray)?.let { list ->
        (0 until list.size()).mapNotNull { (list.getObject(it) as? COSArray)?.floats()?.takeIf { a -> a.size >= 2 } }
    }.orEmpty()

    private fun defaultColor(subtype: String) = when (subtype) {
        "Highlight", "Text" -> 0xFFE066
        else -> 0x000000
    }

    private fun COSArray.floats(): FloatArray = FloatArray(size()) { (getObject(it) as? COSNumber)?.floatValue() ?: 0f }

    /** An RGB colour from a /C or /IC array; null when it is missing or empty (transparent). */
    private fun colorOf(base: COSBase?): Int? {
        val c = (base as? COSArray)?.floats() ?: return null
        return when (c.size) {
            1 -> rgbOf(c[0], c[0], c[0])
            3 -> rgbOf(c[0], c[1], c[2])
            4 -> rgbOf((1 - c[0]) * (1 - c[3]), (1 - c[1]) * (1 - c[3]), (1 - c[2]) * (1 - c[3]))
            else -> null
        }
    }

    /** The text colour in a /DA string: "r g b rg", "gray g" or "c m y k k". */
    private fun daColor(da: String?): Int? {
        if (da == null) return null
        val n = "([0-9]*\\.?[0-9]+)"
        Regex("$n\\s+$n\\s+$n\\s+rg").find(da)?.let { m ->
            val (r, g, b) = m.destructured
            return rgbOf(r.toFloat(), g.toFloat(), b.toFloat())
        }
        Regex("$n\\s+$n\\s+$n\\s+$n\\s+k").find(da)?.let { m ->
            val (c, mm, y, k) = m.destructured.toList().map { it.toFloat() }
            return rgbOf((1 - c) * (1 - k), (1 - mm) * (1 - k), (1 - y) * (1 - k))
        }
        Regex("(?:^|\\s)$n\\s+g(?:\\s|$)").find(da)?.let { m ->
            val v = m.groupValues[1].toFloat()
            return rgbOf(v, v, v)
        }
        return null
    }
}
