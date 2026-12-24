package com.office.app.ui.document

import android.graphics.Picture
import com.office.app.export.DocumentPainter
import com.office.core.docx.LayoutItem
import com.office.core.docx.TableLayout
import com.office.core.text.ParaLook
import java.util.WeakHashMap
import kotlin.math.ceil

/** Shapes, groups and charts of a document: each of them is drawn once, in points, and can be shown at any size after that. */
internal class Drawings(spaceBetween: (ParaLook, ParaLook) -> Float) {
    /** A drawing [width] by [height] points large, with [EDGE] around it for lines and shadows that reach further. */
    class Drawn(val picture: Picture, val width: Float, val height: Float)

    private val painter = DocumentPainter(spaceBetween)
    private val done = WeakHashMap<LayoutItem.Picture, Drawn>()

    /** [room] is how wide the text is, in points, for lines that go from side to side. */
    @Synchronized
    fun of(p: LayoutItem.Picture, room: Float): Drawn {
        done[p]?.let { if (p.across <= 0f || it.width == room * p.across) return it }
        val own = painter.grown(p, { "" }, null)
        val w = if (p.across > 0f) room * p.across else own.widthPt
        val picture = Picture()
        val canvas = picture.beginRecording(ceil(w + 2 * EDGE).toInt(), ceil(own.heightPt + 2 * EDGE).toInt())
        painter.picture(canvas, own, EDGE, EDGE, w, own.heightPt)
        picture.endRecording()
        return Drawn(picture, w, own.heightPt).also { done[p] = it }
    }

    /** Draws everything in [items] that takes long before it is needed. */
    fun prepare(items: List<LayoutItem>) {
        for (i in items) when (i) {
            is LayoutItem.Picture -> if (i.shapes.isNotEmpty() && i.across <= 0f) runCatching { of(i, 0f) }
            is LayoutItem.Table -> prepare(i.layout)
            is LayoutItem.Para -> prepare(i.runs.mapNotNull { it.picture })
            LayoutItem.PageBreak -> {}
        }
    }

    private fun prepare(t: TableLayout) = t.rows.forEach { r -> r.cells.forEach { prepare(it.items) } }

    companion object {
        const val EDGE = 24f
    }
}
