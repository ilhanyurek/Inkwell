package com.office.app.ui.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import com.office.core.ink.InkBox
import com.office.core.ink.InkItem
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** What lies under the ink, and the pictures in it. */
interface PageSource {
    /**
     * Draws a PDF page into [targets]: each bitmap with the matrix from page points to its pixels. Called in the
     * background, and only for pages with [InkPage.pdf].
     */
    fun drawPdf(page: InkPage, targets: List<Pair<Bitmap, Matrix>>) = Unit

    /** A picture of the document, or null when it is not there (yet). May be called from any thread. */
    fun image(name: String): Bitmap? = null
}

/** The part of a page a layer shows: its corner in points, its size in pixels, and pixels per point. */
internal data class LayerSpec(val scale: Float, val left: Float, val top: Float, val width: Int, val height: Int) {
    val right: Float get() = left + width / scale
    val bottom: Float get() = top + height / scale
    fun covers(b: InkBox): Boolean = left <= b.left + 0.5f / scale && top <= b.top + 0.5f / scale && right >= b.right - 0.5f / scale && bottom >= b.bottom - 0.5f / scale
}

/**
 * A finished picture of a part of a page: paper or PDF with the ink on it. It is cut into strips, so that a small
 * change sends only a small picture to the graphics chip. Changes are painted into it; nothing is drawn twice.
 */
internal class InkLayer(val page: InkPage, val spec: LayerSpec) {

    private val count = (spec.height + STRIP - 1) / STRIP

    /** Every strip reaches one line into the next, so no seam shows when they are drawn at another size. */
    private fun stripHeight(i: Int) = min(STRIP + 1, spec.height - i * STRIP)

    private fun bitmaps() = List(count) { i -> Bitmap.createBitmap(spec.width, stripHeight(i), Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) } }

    private val strips = bitmaps()
    private val canvases = strips.map { Canvas(it) }

    /** The bare PDF page, kept so that ink can be taken away again without rendering the PDF anew. */
    private var under: List<Bitmap>? = null

    /** What is painted in this layer now. */
    var items: List<InkItem> = emptyList()
        private set

    /** Paints everything. Runs in the background, before anybody else sees the layer. */
    fun paint(items: List<InkItem>, painter: InkPainter, source: PageSource) {
        if (page.pdf != null) {
            val below = bitmaps()
            below.forEach { it.eraseColor(0xFFFFFFFF.toInt()) }
            source.drawPdf(page, below.mapIndexed { i, b ->
                b to Matrix().apply {
                    setTranslate(-spec.left, -spec.top)
                    postScale(spec.scale, spec.scale)
                    postTranslate(0f, -(i * STRIP).toFloat())
                }
            })
            under = below
        }
        this.items = items
        repaint(0, 0, spec.width, spec.height, painter)
    }

    private fun repaint(l: Int, t: Int, r: Int, b: Int, painter: InkPainter) {
        for (i in 0 until count) {
            val y = i * STRIP
            val top = max(t, y)
            val bottom = min(b, y + stripHeight(i))
            if (top >= bottom) continue
            val c = canvases[i]
            c.save()
            c.clipRect(l, top - y, r, bottom - y)
            val box = InkBox(spec.left + (l - 1) / spec.scale, spec.top + (top - 1) / spec.scale, spec.left + (r + 1) / spec.scale, spec.top + (bottom + 1) / spec.scale)
            under?.let { c.drawBitmap(it[i], 0f, 0f, null) }
            toPage(c, y)
            if (under == null) painter.paper(c, page, box)
            painter.items(c, items, spec.scale, page.dark, box)
            c.restore()
        }
    }

    private fun toPage(c: Canvas, stripTop: Int) {
        c.translate(0f, -stripTop.toFloat())
        c.scale(spec.scale, spec.scale)
        c.translate(-spec.left, -spec.top)
    }

    /**
     * Changes the picture from what it shows to [next], touching only what is different. Returns false when that
     * would take too long for one frame; the layer then stays as it is and should be made anew in the background.
     */
    fun update(next: List<InkItem>, painter: InkPainter): Boolean {
        val old = items
        if (old === next) return true
        if (next.size > old.size && old.indices.all { old[it] === next[it] }) {
            if (next.size - old.size > MANY) return false
            items = next
            for (k in old.size until next.size) onTop(next[k], painter)
            return true
        }
        val had = InkEditor.identitySet(old)
        val has = InkEditor.identitySet(next)
        val changed = old.filter { it !in has } + next.filter { it !in had }
        val dirty = InkBox.around(changed)
        if (dirty == null) { items = next; return true }
        if (next.count { it.bounds.intersects(dirty) } > MANY) return false
        items = next
        val l = floor((dirty.left - spec.left) * spec.scale).toInt() - 2
        val t = floor((dirty.top - spec.top) * spec.scale).toInt() - 2
        val r = ceil((dirty.right - spec.left) * spec.scale).toInt() + 2
        val b = ceil((dirty.bottom - spec.top) * spec.scale).toInt() + 2
        if (r > 0 && b > 0 && l < spec.width && t < spec.height) repaint(max(0, l), max(0, t), min(spec.width, r), min(spec.height, b), painter)
        return true
    }

    private fun onTop(item: InkItem, painter: InkPainter) {
        val t = (item.bounds.top - spec.top) * spec.scale - 2
        val b = (item.bounds.bottom - spec.top) * spec.scale + 2
        for (i in 0 until count) {
            val y = i * STRIP
            if (b < y || t > y + stripHeight(i)) continue
            val c = canvases[i]
            c.save()
            toPage(c, y)
            painter.item(c, item, spec.scale, page.dark)
            c.restore()
        }
    }

    private val place = RectF()

    /** Draws the layer for a page whose corner is at ([x], [y]) and that is shown at [scale] pixels per point. */
    fun draw(canvas: Canvas, x: Float, y: Float, scale: Float, viewHeight: Int) {
        val k = scale / spec.scale
        val left = x + spec.left * scale
        val top = y + spec.top * scale
        for (i in 0 until count) {
            val t = top + i * STRIP * k
            val b = t + stripHeight(i) * k
            if (b < 0 || t > viewHeight) continue
            if (k == 1f) canvas.drawBitmap(strips[i], left, t, null)
            else { place.set(left, t, left + spec.width * k, b); canvas.drawBitmap(strips[i], null, place, FILTER) }
        }
    }

    /** One bitmap of the whole layer, for thumbnails and exports. */
    fun toBitmap(): Bitmap {
        if (count == 1) return strips[0]
        return Bitmap.createBitmap(spec.width, spec.height, Bitmap.Config.ARGB_8888).also { out ->
            val c = Canvas(out)
            strips.forEachIndexed { i, s -> c.drawBitmap(s, 0f, (i * STRIP).toFloat(), null) }
        }
    }

    companion object {
        private const val STRIP = 384

        /** More items than this are not repainted while the user waits for the next frame. */
        private const val MANY = 450
        private val FILTER = Paint(Paint.FILTER_BITMAP_FLAG)
    }
}

/** Pictures of whole pages, for thumbnails and exports. */
object InkRender {
    /** @param width in pixels; the height follows the page. */
    fun page(page: InkPage, items: List<InkItem>, source: PageSource, width: Int): Bitmap {
        val scale = width / page.width
        val layer = InkLayer(page, LayerSpec(scale, 0f, 0f, width, (page.height * scale).toInt().coerceAtLeast(1)))
        layer.paint(items, InkPainter(source::image), source)
        return layer.toBitmap()
    }
}
