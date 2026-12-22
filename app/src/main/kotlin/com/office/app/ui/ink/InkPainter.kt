package com.office.app.ui.ink

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import com.office.core.ink.Dash
import com.office.core.ink.Floats
import com.office.core.ink.ImageItem
import com.office.core.ink.InkBox
import com.office.core.ink.InkItem
import com.office.core.ink.InkPaths
import com.office.core.ink.Paper
import com.office.core.ink.PathSink
import com.office.core.ink.Pen
import com.office.core.ink.PlacedItem
import com.office.core.ink.Stroke
import com.office.core.ink.TextItem
import kotlin.math.ceil
import kotlin.math.max
import kotlin.random.Random

/** Puts an ink path into an Android one. */
internal class AndroidPath(val path: Path = Path()) : PathSink {
    override fun moveTo(x: Float, y: Float) = path.moveTo(x, y)
    override fun lineTo(x: Float, y: Float) = path.lineTo(x, y)
    override fun quadTo(cx: Float, cy: Float, x: Float, y: Float) = path.quadTo(cx, cy, x, y)
    override fun cubicTo(ax: Float, ay: Float, bx: Float, by: Float, x: Float, y: Float) = path.cubicTo(ax, ay, bx, by, x, y)
    override fun close() = path.close()
}

/**
 * Draws ink, typed text, pictures and paper on a canvas whose unit is one point. Each thread needs its own painter;
 * the outlines of strokes are kept with the strokes and shared.
 */
class InkPainter(private val images: (String) -> Bitmap?) {

    private class Drawn(val path: Path, val scale: Float)

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val area = Paint(Paint.ANTI_ALIAS_FLAG)
    private val picture = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val multiply = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
    private val rect = RectF()

    /** @param scale pixels per point on the target: how fine outlines have to be. */
    fun items(canvas: Canvas, items: List<InkItem>, scale: Float, dark: Boolean, clip: InkBox? = null) {
        for (i in items) if (clip == null || i.bounds.intersects(clip)) item(canvas, i, scale, dark)
    }

    fun item(canvas: Canvas, item: InkItem, scale: Float, dark: Boolean) {
        when (item) {
            is Stroke -> stroke(canvas, item, scale, dark)
            is TextItem -> text(canvas, item)
            is ImageItem -> image(canvas, item)
        }
    }

    // Strokes

    fun stroke(canvas: Canvas, s: Stroke, scale: Float, dark: Boolean) {
        val path = path(s, scale)
        if (s.closed && s.fill != null) {
            area.shader = null
            area.xfermode = null
            area.color = OPAQUE or s.fill!!
            canvas.drawPath(path, area)
        }
        if (s.uniform) {
            line.strokeWidth = s.w(0)
            line.pathEffect = s.dash.pattern(s.w(0))?.let { DashPathEffect(it, 0f) }
            colour(line, s.pen, s.color, dark)
            canvas.drawPath(path, line)
            line.pathEffect = null
        } else {
            colour(area, s.pen, s.color, dark)
            canvas.drawPath(path, area)
        }
    }

    /** The stroke being drawn: points and thickness as the pen leaves them. */
    fun live(canvas: Canvas, points: FloatArray, count: Int, pen: Pen, color: Int, dash: Dash, scale: Float, dark: Boolean) {
        val sink = AndroidPath()
        if (pen.even) {
            InkPaths.centre(points, count, false, false, sink)
            line.strokeWidth = points[2]
            line.pathEffect = dash.pattern(points[2])?.let { DashPathEffect(it, 0f) }
            colour(line, pen, color, dark)
            canvas.drawPath(sink.path, line)
            line.pathEffect = null
        } else {
            InkPaths.areas(InkPaths.outline(points, count, false, 0.35f / scale), sink)
            colour(area, pen, color, dark)
            canvas.drawPath(sink.path, area)
        }
    }

    private fun path(s: Stroke, scale: Float): Path {
        (s.drawn as? Drawn)?.let { if (scale <= it.scale * 1.6f) return it.path }
        val sink = AndroidPath()
        val made = if (s.uniform) {
            InkPaths.centre(s, sink)
            Drawn(sink.path, Float.MAX_VALUE)
        } else {
            val fine = max(scale, 1f)
            InkPaths.areas(InkPaths.outline(s, 0.3f / fine), sink)
            Drawn(sink.path, fine)
        }
        // Works out the bounds now: later several threads read the path at once.
        made.path.computeBounds(RectF(), true)
        s.drawn = made
        return made.path
    }

    private fun colour(p: Paint, pen: Pen, rgb: Int, dark: Boolean) {
        p.shader = null
        p.xfermode = null
        when {
            pen == Pen.PENCIL -> { p.color = OPAQUE; p.shader = grain(rgb) }
            pen != Pen.HIGHLIGHTER -> p.color = OPAQUE or rgb
            // On light paper a marker darkens what is under it, so print and ink stay readable.
            !dark -> { p.color = OPAQUE or Paper.blend(Paper.WHITE, rgb, HIGHLIGHT); p.xfermode = multiply }
            else -> p.color = (0x60 shl 24) or rgb
        }
    }

    // Text

    fun text(canvas: Canvas, t: TextItem) {
        if (t.text.isEmpty()) return
        val layout = layout(t)
        canvas.save()
        canvas.translate(t.centerX, t.centerY)
        canvas.rotate(Math.toDegrees(t.angle.toDouble()).toFloat())
        canvas.translate(-t.width / 2, -t.height / 2)
        canvas.scale(1 / FINE, 1 / FINE)
        layout.draw(canvas)
        canvas.restore()
    }

    // Pictures

    private fun image(canvas: Canvas, i: ImageItem) {
        canvas.save()
        canvas.translate(i.centerX, i.centerY)
        canvas.rotate(Math.toDegrees(i.angle.toDouble()).toFloat())
        rect.set(-i.width / 2, -i.height / 2, i.width / 2, i.height / 2)
        val bitmap = images(i.media)
        if (bitmap != null) canvas.drawBitmap(bitmap, null, rect, picture)
        else { area.shader = null; area.xfermode = null; area.color = 0x22808080; canvas.drawRect(rect, area) }
        canvas.restore()
    }

    // Paper

    fun paper(canvas: Canvas, page: InkPage, clip: InkBox? = null) {
        area.shader = null
        area.xfermode = null
        area.color = OPAQUE or page.paper.color
        canvas.drawRect(0f, 0f, page.width, page.height, area)
        val m = marks(page)
        line.shader = null
        line.xfermode = null
        line.pathEffect = null
        line.color = OPAQUE or page.paper.lineColor
        line.strokeWidth = m.lineWidth
        lines(canvas, m.lines, clip)
        if (m.dots.isNotEmpty()) {
            line.strokeWidth = m.dotSize
            if (clip == null) canvas.drawPoints(m.dots, line)
            else for (i in m.dots.indices step 2) if (m.dots[i + 1] > clip.top - 2 && m.dots[i + 1] < clip.bottom + 2 && m.dots[i] > clip.left - 2 && m.dots[i] < clip.right + 2) canvas.drawPoint(m.dots[i], m.dots[i + 1], line)
        }
        for (i in m.boxes.indices step 4) canvas.drawRoundRect(m.boxes[i], m.boxes[i + 1], m.boxes[i + 2], m.boxes[i + 3], 2f, 2f, line.apply { strokeWidth = 0.9f })
        if (m.accents.isNotEmpty()) {
            line.color = OPAQUE or page.paper.accentColor
            line.strokeWidth = 0.9f
            lines(canvas, m.accents, clip)
        }
    }

    private fun lines(canvas: Canvas, xy: FloatArray, clip: InkBox?) {
        for (i in xy.indices step 4) {
            if (clip != null && (max(xy[i + 1], xy[i + 3]) < clip.top - 1 || minOf(xy[i + 1], xy[i + 3]) > clip.bottom + 1)) continue
            canvas.drawLine(xy[i], xy[i + 1], xy[i + 2], xy[i + 3], line)
        }
    }

    companion object {
        const val OPAQUE = 0xFF shl 24

        /** How strongly a highlighter covers white paper. Also used when it is written into a PDF. */
        const val HIGHLIGHT = 0.55f

        /** Text is laid out this much larger and drawn smaller, so its lines break the same at every zoom. */
        const val FINE = 8f

        private val grains = object : LruCache<Int, BitmapShader>(12) {}
        private val patterns = LruCache<Triple<Paper, Float, Float>, Paper.Marks>(12)

        private fun marks(page: InkPage): Paper.Marks {
            val key = Triple(page.paper, page.width, page.height)
            return patterns.get(key) ?: page.paper.marks(page.width, page.height).also { patterns.put(key, it) }
        }

        /** The rough surface a pencil leaves its colour on. */
        private fun grain(rgb: Int): BitmapShader = grains.get(rgb) ?: run {
            val n = 128
            val rnd = Random(11)
            val rough = FloatArray(n * n) { rnd.nextFloat() }
            val pixels = IntArray(n * n) { i ->
                // Neighbours share some of their value, or it would be noise instead of paper.
                val x = i % n
                val y = i / n
                val v = (rough[i] * 2 + rough[y * n + (x + 1) % n] + rough[((y + 1) % n) * n + x]) / 4
                val alpha = (255 * (0.42f + 0.95f * v)).toInt().coerceIn(70, 255)
                (alpha shl 24) or (rgb and 0xFFFFFF)
            }
            val tile = Bitmap.createBitmap(pixels, n, n, Bitmap.Config.ARGB_8888)
            BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
                setLocalMatrix(Matrix().apply { setScale(0.42f, 0.42f) })
                grains.put(rgb, this)
            }
        }

        // Text layout

        private class LaidOut(val layout: StaticLayout, val color: Int)

        fun textPaint(size: Float, color: Int, bold: Boolean) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
            textSize = size
            this.color = OPAQUE or color
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }

        fun layout(text: String, width: Float, size: Float, color: Int, bold: Boolean): StaticLayout =
            StaticLayout.Builder.obtain(text, 0, text.length, textPaint(size * FINE, color, bold), ceil(width * FINE).toInt().coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).setLineSpacing(0f, 1.12f).build()

        internal fun layout(t: TextItem): StaticLayout {
            (t.drawn as? LaidOut)?.let { return it.layout }
            return layout(t.text, t.width, t.size, t.color, t.bold).also { t.drawn = LaidOut(it, t.color) }
        }

        /** The height, in points, that a text takes at this width. */
        fun textHeight(text: String, width: Float, size: Float, bold: Boolean): Float = layout(text.ifEmpty { " " }, width, size, 0, bold).height / FINE

        /** The width of the longest line of a text, in points. */
        fun textWidth(text: String, size: Float, bold: Boolean): Float {
            val p = textPaint(size * FINE, 0, bold)
            return (text.lines().maxOfOrNull { p.measureText(it) } ?: 0f) / FINE
        }

        /** The corners of a text or picture as a closed path. */
        fun frame(p: PlacedItem): Path {
            val c = p.corners()
            return Path().apply { moveTo(c[0], c[1]); lineTo(c[2], c[3]); lineTo(c[4], c[5]); lineTo(c[6], c[7]); close() }
        }

        /** The live stroke and its tail in one list of points. */
        internal fun joined(body: FloatArray, count: Int, tail: Floats): Pair<FloatArray, Int> {
            val out = FloatArray(3 * count + tail.size)
            body.copyInto(out, 0, 0, 3 * count)
            tail.data.copyInto(out, 3 * count, 0, tail.size)
            return out to out.size / 3
        }
    }
}
