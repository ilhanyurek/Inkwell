package com.office.app.ui.pdf

import com.office.app.export.PdfPath
import com.office.app.export.stroke
import com.office.app.ui.ink.InkPainter
import com.office.core.ink.Dash
import com.office.core.ink.InkBox
import com.office.core.ink.InkFile
import com.office.core.ink.InkItem
import com.office.core.ink.Paper
import com.office.core.ink.Pen
import com.office.core.ink.Similarity
import com.office.core.ink.Stroke
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary
import java.util.Calendar
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The strokes of an ink annotation, on a page that is [width] by [height] points large as it is displayed. [own] when
 * they were drawn with this app's pens; otherwise they are plain lines made from what the file says.
 */
class MarkInk(val strokes: List<Stroke>, val width: Float, val height: Float, val own: Boolean) {
    /** The strokes for the same page measured differently. */
    fun on(width: Float, height: Float): List<Stroke> {
        val kx = width / this.width
        val ky = height / this.height
        if (kx == 1f && ky == 1f) return strokes
        val kw = thickness(kx)
        return strokes.map { s -> s.copy(width = s.width * kw, points = FloatArray(s.points.size) { i -> s.points[i] * when (i % 3) { 0 -> kx; 1 -> ky; else -> kw } }) }
    }

    companion object {
        /** Android counts the points of a page in whole numbers; that does not make its lines thinner. */
        internal fun thickness(k: Float): Float = if (abs(k - 1) < 0.01f) 1f else k
    }
}

/** One ink annotation of a page as strokes that can be changed. [index] is its place among the page's annotations. */
class InkGroup(val id: String?, val index: Int, val strokes: List<Stroke>)

/**
 * Leads between the coordinates of a PDF page and points on the page as it is displayed: turned, with y growing down,
 * [width] by [height] points large.
 */
internal class PageMap(page: PDPage, width: Float = 0f, height: Float = 0f) {
    private val box = page.cropBox
    private val w = box.width.coerceAtLeast(1f)
    private val h = box.height.coerceAtLeast(1f)
    private val turn = ((page.rotation % 360) + 360) % 360
    private val upright = turn % 180 == 0
    val width = if (width > 0f) width else if (upright) w else h
    val height = if (height > 0f) height else if (upright) h else w
    private val kx = this.width / if (upright) w else h
    private val ky = this.height / if (upright) h else w
    private val kw = MarkInk.thickness(kx)

    fun toPage(s: Stroke): Stroke {
        val p = FloatArray(s.points.size)
        for (i in 0 until s.size) {
            val a = s.x(i) - box.lowerLeftX
            val b = box.upperRightY - s.y(i)
            p[3 * i] = kx * when (turn) { 90 -> h - b; 180 -> w - a; 270 -> b; else -> a }
            p[3 * i + 1] = ky * when (turn) { 90 -> a; 180 -> h - b; 270 -> w - a; else -> b }
            p[3 * i + 2] = s.w(i) * kw
        }
        return s.copy(width = s.width * kw, points = p)
    }

    fun toFile(s: Stroke): Stroke {
        val p = FloatArray(s.points.size)
        for (i in 0 until s.size) {
            val x = s.x(i) / kx
            val y = s.y(i) / ky
            val a = when (turn) { 90 -> y; 180 -> w - x; 270 -> w - y; else -> x }
            val b = when (turn) { 90 -> h - x; 180 -> h - y; 270 -> x; else -> y }
            p[3 * i] = box.lowerLeftX + a
            p[3 * i + 1] = box.upperRightY - b
            p[3 * i + 2] = s.w(i) / kw
        }
        return s.copy(width = s.width / kw, points = p)
    }
}

/**
 * Keeps handwriting in a PDF as ink annotations, which every PDF app shows, moves and deletes. Beside what the format
 * knows, a line of one thickness, each holds the strokes as they were drawn, so they can be written on here for good.
 */
internal object PdfInk {

    /** The strokes as this app keeps them, in the file's coordinates. Other apps pass over it. */
    private val STROKES = COSName.getPDFName("INKW_Strokes")

    /** No annotation takes in more strokes than this, so that other apps can still pick parts of the writing. */
    private const val MANY = 100

    // Reading

    /** @param lists the /InkList of the annotation [d]. */
    fun read(page: PDPage, d: COSDictionary, lists: List<FloatArray>, rgb: Int, width: Float, opacity: Float): MarkInk? {
        if (lists.isEmpty()) return null
        val map = PageMap(page)
        val own = own(d, lists)
        val strokes = own?.let { looking(it, rgb, width) } ?: lists.map { plain(it, rgb, width, opacity) }
        return MarkInk(strokes.map(map::toPage), map.width, map.height, own != null)
    }

    /** The strokes this app put into an annotation, unless another app has drawn it anew since. */
    private fun own(d: COSDictionary, lists: List<FloatArray>): List<Stroke>? {
        val stream = d.getDictionaryObject(STROKES) as? COSStream ?: return null
        val strokes = runCatching { InkFile.read(stream.createInputStream().use { it.readBytes() }) }.getOrNull()?.filterIsInstance<Stroke>()
        if (strokes == null || strokes.size != lists.size) return null
        // Moved as a whole by another app: the strokes move with it.
        val dx = lists[0][0] - strokes[0].x(0)
        val dy = lists[0][1] - strokes[0].y(0)
        for ((s, a) in strokes.zip(lists)) {
            if (a.size != 2 * (s.size + if (s.closed) 1 else 0)) return null
            for (i in 0 until s.size) if (abs(a[2 * i] - s.x(i) - dx) > 0.05f || abs(a[2 * i + 1] - s.y(i) - dy) > 0.05f) return null
        }
        return if (abs(dx) < 0.05f && abs(dy) < 0.05f) strokes else strokes.map { it.transformed(Similarity.move(dx, dy)) }
    }

    /** Takes over a colour or thickness another app gave the drawing. */
    private fun looking(strokes: List<Stroke>, rgb: Int, width: Float): List<Stroke> {
        val now = strokes[0]
        val k = if (now.width > 0f && abs(width / now.width - 1) > 0.02f) width / now.width else 1f
        val same = intArrayOf(16, 8, 0).all { abs(((now.color shr it) and 0xFF) - ((rgb shr it) and 0xFF)) <= 2 }
        if (same && k == 1f) return strokes
        return strokes.map { s ->
            val r = if (same) s else s.recolored(rgb)
            if (k == 1f) r else r.copy(width = r.width * k, points = FloatArray(r.points.size) { i -> if (i % 3 == 2) r.points[i] * k else r.points[i] })
        }
    }

    private fun plain(a: FloatArray, rgb: Int, width: Float, opacity: Float): Stroke {
        val w = width.coerceAtLeast(0.2f)
        val p = FloatArray(a.size / 2 * 3) { i -> if (i % 3 == 2) w else a[i / 3 * 2 + i % 3] }
        if (opacity > 0.98f) return Stroke(Pen.BALLPOINT, rgb, w, p)
        // The marker covers paper with one strength; a weaker one looks the same as a lighter colour.
        return Stroke(Pen.HIGHLIGHTER, Paper.blend(Paper.WHITE, rgb, min(1f, opacity / InkPainter.HIGHLIGHT)), w, p)
    }

    // Writing

    /** The line of a stroke as /InkList has it, to a hundredth of a point. */
    private fun line(s: Stroke): FloatArray {
        val n = s.size + if (s.closed) 1 else 0
        return FloatArray(2 * n) { i ->
            val k = i / 2 % s.size
            ((if (i % 2 == 0) s.x(k) else s.y(k)) * 100).roundToInt() / 100f
        }
    }

    private fun alike(a: Stroke, b: Stroke) = a.pen == b.pen && a.color == b.color && a.width == b.width && a.dash == b.dash && a.fill == b.fill

    /** Makes [ann] show [strokes], which look alike and are in the file's coordinates. */
    private fun draw(doc: PDDocument, ann: PDAnnotationMarkup, strokes: List<Stroke>) {
        val look = strokes[0]
        val marker = look.pen == Pen.HIGHLIGHTER
        ann.inkList = Array(strokes.size) { line(strokes[it]) }
        ann.color = PdfMarks.color(look.color)
        ann.borderStyle = PDBorderStyleDictionary().apply {
            width = look.width
            look.dash.pattern(look.width)?.let { d ->
                style = PDBorderStyleDictionary.STYLE_DASHED
                setDashStyle(COSArray().apply { d.forEach { add(COSFloat(it)) } })
            }
        }
        if (marker) ann.constantOpacity = InkPainter.HIGHLIGHT else ann.cosObject.removeItem(COSName.CA)
        val b = InkBox.around(strokes)!!.grow(1f)
        val rect = PDRectangle(b.left, b.top, b.width, b.height)
        ann.rectangle = rect
        ann.appearance = PdfMarks.appearance(doc, rect) { cs ->
            if (marker || look.pen == Pen.PENCIL) cs.setGraphicsStateParameters(
                PDExtendedGraphicsState().apply {
                    if (marker) blendMode = BlendMode.MULTIPLY else { strokingAlphaConstant = PENCIL; nonStrokingAlphaConstant = PENCIL }
                },
            )
            val path = PdfPath()
            strokes.forEach { path.stroke(it, dark = false) }
            @Suppress("DEPRECATION")
            cs.appendRawCommands(path.out.toString())
        }
        ann.cosObject.setItem(STROKES, doc.document.createCOSStream().apply { createOutputStream(COSName.FLATE_DECODE).use { it.write(InkFile.write(strokes)) } })
        ann.setModifiedDate(Calendar.getInstance())
    }

    /** Leaves only the strokes [keep] says of an annotation this app drew. Returns false when it is not one. */
    fun keepOnly(doc: PDDocument, ann: PDAnnotationMarkup, lists: List<FloatArray>, keep: (Int) -> Boolean): Boolean {
        val left = own(ann.cosObject, lists)?.filterIndexed { i, _ -> keep(i) }
        if (left.isNullOrEmpty()) return false
        draw(doc, ann, left)
        return true
    }

    private val PDAnnotation.isInk get() = subtype == PDAnnotationMarkup.SUB_TYPE_INK

    /** The annotation of a group. Its place is known; the name tells whether that is still right. */
    private fun find(list: List<PDAnnotation>, g: InkGroup): PDAnnotationMarkup? {
        val here = list.getOrNull(g.index)?.takeIf { it.isInk && it.annotationName == g.id }
        return (here ?: g.id?.let { id -> list.firstOrNull { it.isInk && it.annotationName == id } }) as? PDAnnotationMarkup
    }

    /** Strokes that lie on each other in one annotation: [from] is the one they were in, if any. */
    private class Part(var from: InkGroup?, val strokes: MutableList<Stroke>, var kept: Boolean)

    /**
     * Writes the ink of a page. Annotations whose strokes are all still there stay as they are in the file. Those that
     * lost or changed some are drawn anew where they are, and new strokes get annotations of their own, as many as look
     * alike in one.
     *
     * @param width the size of the page [items] are drawn on, which is not exactly that of the PDF page
     * @param groups the ink annotations as they were read or last written, with the very same strokes as in [items]
     * @param open names of the annotations that still take in new strokes; new ones are added
     * @return the annotations as they are now
     */
    fun write(doc: PDDocument, pageIndex: Int, width: Float, height: Float, groups: List<InkGroup>, items: List<Stroke>, open: MutableSet<String>): List<InkGroup> {
        val page = doc.getPage(pageIndex)
        val map = PageMap(page, width, height)
        val list = page.annotations.toMutableList()
        val there = IdentityHashMap<InkGroup, PDAnnotationMarkup>()
        val owner = IdentityHashMap<Stroke, InkGroup>()
        for (g in groups) find(list, g)?.let { a -> there[g] = a; g.strokes.forEach { owner[it] = g } }

        val parts = ArrayList<Part>()
        val used = java.util.Collections.newSetFromMap(IdentityHashMap<InkGroup, Boolean>())
        var i = 0
        while (i < items.size) {
            val s = items[i]
            val g = owner[s]
            if (g != null && g !in used && i + g.strokes.size <= items.size && g.strokes.indices.all { items[i + it] === g.strokes[it] }) {
                parts += Part(g, g.strokes.toMutableList(), kept = true)
                used += g
                i += g.strokes.size
                continue
            }
            i++
            val last = parts.lastOrNull()
            val joins = last != null && last.strokes.size < MANY && alike(last.strokes.last(), s) &&
                (if (last.kept) g == null && last.from?.id in open else g == null || g === last.from || (last.from == null && g !in used))
            val part = if (joins) last!! else Part(null, ArrayList(), kept = false).also { parts += it }
            part.strokes += s
            part.kept = false
            if (g != null && part.from == null && g !in used) { part.from = g; used += g }
        }
        reuse(parts, groups.filter { it in there }, used)

        // New annotations come right before the next one there is, or on top of everything.
        var at = list.size
        val by = IdentityHashMap<Part, PDAnnotation>()
        for (part in parts.asReversed()) {
            val old = part.from?.let(there::get)
            val ann = old ?: PDAnnotationMarkup().also {
                it.cosObject.setName(COSName.SUBTYPE, PDAnnotationMarkup.SUB_TYPE_INK)
                PdfMarks.prepare(it, page, null)
                open += it.annotationName
                list.add(at, it)
            }
            by[part] = ann
            if (!part.kept) draw(doc, ann as PDAnnotationMarkup, part.strokes.map(map::toFile))
            if (old != null) at = list.indexOfFirst { it === old }
        }
        val gone = there.filterKeys { it !in used }.values
        val popups = gone.mapNotNull { it.popup?.cosObject }
        list.removeAll { a -> gone.any { it === a } || popups.any { it === a.cosObject } }
        page.annotations = list
        return parts.map { p -> by.getValue(p).let { a -> InkGroup(a.annotationName, list.indexOfFirst { it === a }, p.strokes) } }
    }

    /**
     * A drawing that was recoloured or moved consists of new strokes only. It takes the annotation it had, for the sake
     * of what other people wrote to it: the next one that lost its strokes, if it was about at the same place.
     */
    private fun reuse(parts: List<Part>, groups: List<InkGroup>, used: MutableSet<InkGroup>) {
        var after = -1
        for ((k, part) in parts.withIndex()) {
            val from = part.from
            if (from != null) { after = groups.indexOf(from); continue }
            val before = parts.drop(k + 1).firstNotNullOfOrNull { it.from }?.let(groups::indexOf) ?: groups.size
            val box = InkBox.around(part.strokes) ?: continue
            val g = (after + 1 until before).map { groups[it] }.firstOrNull { g -> g !in used && InkBox.around(g.strokes)?.intersects(box) == true } ?: continue
            part.from = g
            used += g
            after = groups.indexOf(g)
        }
    }

    private const val PENCIL = 0.86f
}

/** Items a PDF annotation can hold. */
internal fun List<InkItem>.strokes(): List<Stroke> = filterIsInstance<Stroke>()
