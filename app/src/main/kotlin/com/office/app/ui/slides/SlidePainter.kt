package com.office.app.ui.slides

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.office.app.export.Typesetter
import com.office.core.docx.LayoutCell
import com.office.core.docx.LayoutItem
import com.office.core.drawing.Fill
import com.office.core.drawing.Shade
import com.office.core.drawing.Shadow
import com.office.core.drawing.ShapeLook
import com.office.core.pptx.Frame
import com.office.core.pptx.Slide
import com.office.core.pptx.SlideParagraph
import com.office.core.pptx.SlideShape
import com.office.core.pptx.TextPlace
import com.office.core.pptx.item
import com.office.core.text.Alignment
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Draws the shapes of a slide on a canvas whose unit is one point; [dots] is how many dots of the screen that is. */
internal class SlidePainter(private val pictures: SlidePictures, override val dots: Float) :
    Typesetter({ above, below -> above.spaceAfter + below.spaceBefore }, defaultTab = 72f, onSlide = true) {

    private val paints = SlidePaints(pictures, dots)
    private var ground: Fill = PAPER
    private var room = RectF()

    fun draw(c: Canvas, slide: Slide, width: Float, height: Float) {
        c.drawRect(0f, 0f, width, height, Paint().apply { color = Color.WHITE })
        ground = slide.background ?: PAPER
        room = RectF(0f, 0f, width, height)
        slide.background?.let { paints.fill(c, rectangle(width, height), it, width, height) }
        val ink = inkOn(slide.background?.main)
        for (s in slide.backdrop) shape(c, s, ink)
        for (s in slide.shapes) shape(c, s, ink)
    }

    private var writer: ((List<LayoutItem>, Float, Int) -> Stack)? = null

    /** Draws the shapes of a document. [writer] lays the text out that is written in them, for a width and the colour of its letters. */
    fun shapes(c: Canvas, shapes: List<SlideShape>, ink: Int, writer: (List<LayoutItem>, Float, Int) -> Stack) {
        val outer = this.writer
        this.writer = writer
        for (s in shapes) shape(c, s, ink)
        this.writer = outer
    }

    private fun rectangle(w: Float, h: Float) = Path().apply { addRect(0f, 0f, w, h, Path.Direction.CW) }

    private fun shape(c: Canvas, s: SlideShape, ink: Int) {
        val f = s.frame
        val w = f.width / EMU
        val h = f.height / EMU
        c.save()
        c.translate(f.x / EMU, f.y / EMU)
        if (f.turned != 0f) c.rotate(f.turned, w / 2, h / 2)
        // One shape that cannot be drawn is no reason to show nothing of the others.
        runCatching {
            when (s) {
                is SlideShape.Figure -> outside(c, s.look, f, w, h)
                is SlideShape.TextBox -> { outside(c, s.look, f, w, h); text(c, s, w, h, s.look.fill?.main?.let(::inkOn) ?: ink) }
                is SlideShape.Words -> { outside(c, s.look, f, w, h); words(c, s, w, h, s.ink?.toInt() ?: s.look.fill?.main?.let(::inkOn) ?: ink) }
                is SlideShape.Picture -> picture(c, s, w, h)
                is SlideShape.Table -> TableBlock(s.layout, s.layout.widthPt, { "" }, s.layout.widthPt).let { it.draw(c, 0f, 0f, 0f, it.height) }
                is SlideShape.Chart -> ChartPainter(this, paints).draw(c, s.chart, w, h)
            }
        }
        c.restore()
    }

    override fun ground(c: Canvas, cell: LayoutCell, left: Float, top: Float, right: Float, bottom: Float) {
        val paint = cell.paint ?: return super.ground(c, cell, left, top, right, bottom)
        c.save()
        c.translate(left, top)
        paints.fill(c, rectangle(right - left, bottom - top), paint, right - left, bottom - top)
        c.restore()
    }

    // --- the outside of a shape --------------------------------------------------------------------

    private fun Canvas.mirror(f: Frame, w: Float, h: Float) { if (f.flipH || f.flipV) scale(if (f.flipH) -1f else 1f, if (f.flipV) -1f else 1f, w / 2, h / 2) }

    private fun outside(c: Canvas, look: ShapeLook, f: Frame, w: Float, h: Float) {
        if (!look.visible) return
        val parts = look.geometry.outline(w.toDouble(), h.toDouble()).paths.map { it to SlidePaints.path(it).apply { fillType = Path.FillType.EVEN_ODD } }
        c.save()
        c.mirror(f, w, h)
        // Through a picture with holes one would see the whole shadow.
        look.shadow?.takeIf { (look.fill as? Fill.Image)?.let { pictures.get(it.image, 64)?.hasAlpha() } != true }?.let { s ->
            val paint = SlidePaints.shadow(s)
            val (dx, dy) = beside(s, f)
            c.save()
            c.translate(dx, dy)
            SlidePaints.lay(c, s, w, h)
            for ((p, path) in parts) if (look.fill != null && p.shade != Shade.NONE) c.drawPath(path, paint)
            else if (look.fill == null && p.stroked) look.stroke?.let { c.drawPath(path, paints.stroke(it).apply { color = paint.color; maskFilter = paint.maskFilter }) }
            c.restore()
        }
        look.fill?.let { fill ->
            for ((p, path) in parts) when (p.shade) {
                Shade.NONE -> {}
                Shade.NORMAL -> if (fill == Fill.Behind) behind(c, path, f, w, h) else paints.fill(c, path, fill, w, h)
                Shade.LIGHT_LESS -> paints.fill(c, path, fill, w, h, 51)
                Shade.LIGHT -> paints.fill(c, path, fill, w, h, 102)
                Shade.DARK_LESS -> paints.fill(c, path, fill, w, h, -51)
                Shade.DARK -> paints.fill(c, path, fill, w, h, -102)
            }
        }
        look.stroke?.let { s -> for ((p, path) in parts) if (p.stroked) paints.line(c, path, s) }
        c.restore()
    }

    /** Shows the background of the slide inside of [path], as if nothing was between them. */
    private fun behind(c: Canvas, path: Path, f: Frame, w: Float, h: Float) {
        val there = Matrix()
        if (f.flipH || f.flipV) there.setScale(if (f.flipH) -1f else 1f, if (f.flipV) -1f else 1f, w / 2, h / 2)
        there.postRotate(f.turned, w / 2, h / 2)
        there.postTranslate(f.x / EMU, f.y / EMU)
        val back = Matrix()
        if (!there.invert(back)) return
        c.save()
        c.concat(back)
        paints.fill(c, Path(path).apply { transform(there) }, ground, room.width(), room.height())
        c.restore()
    }

    /** Shadows fall the same way however the shape itself is turned. */
    private fun beside(s: Shadow, f: Frame): Pair<Float, Float> {
        val a = -f.turned * PI / 180
        val x = (s.rightPt * cos(a) - s.downPt * sin(a)).toFloat()
        val y = (s.rightPt * sin(a) + s.downPt * cos(a)).toFloat()
        return (if (f.flipH) -x else x) to (if (f.flipV) -y else y)
    }

    private fun picture(c: Canvas, s: SlideShape.Picture, w: Float, h: Float) {
        val path = Path().apply { for (p in s.look.geometry.outline(w.toDouble(), h.toDouble()).paths) SlidePaints.path(p, this) }
        c.save()
        c.mirror(s.frame, w, h)
        s.look.shadow?.let {
            val (dx, dy) = beside(it, s.frame)
            c.save()
            c.translate(dx, dy)
            SlidePaints.lay(c, it, w, h)
            if (s.look.fill != null || !paints.shadow(c, path, s.image, s.cut, s.changes, RectF(0f, 0f, w, h), it)) c.drawPath(path, SlidePaints.shadow(it))
            c.restore()
        }
        s.look.fill?.let { paints.fill(c, path, it, w, h) }
        if (!paints.picture(c, path, s.image, s.cut, s.changes, RectF(0f, 0f, w, h))) c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(38, 128, 128, 128) })
        s.look.stroke?.let { paints.line(c, path, it) }
        c.restore()
    }

    // --- text --------------------------------------------------------------------------------------

    /** Calls [draw] with the room there is for the text of a shape, whose upper left corner is then where the canvas begins. */
    private fun inside(c: Canvas, look: ShapeLook, f: Frame, place: TextPlace, w: Float, h: Float, draw: (width: Float, height: Float) -> Unit) {
        val o = look.geometry.outline(w.toDouble(), h.toDouble())
        // The text stays readable in a mirrored shape; only the room for it moves.
        val inner = RectF(
            (if (f.flipH) w - o.right else o.left) + place.left, (if (f.flipV) h - o.bottom else o.top) + place.top,
            (if (f.flipH) w - o.left else o.right) - place.right, (if (f.flipV) h - o.top else o.bottom) - place.bottom,
        )
        val turn = (place.turned + if (f.flipV) 180f else 0f).mod(360f)
        val onSide = (turn % 180f).let { it > 45f && it < 135f }
        val width = (if (onSide) inner.height() else inner.width()).coerceAtLeast(1f)
        val height = if (onSide) inner.width() else inner.height()

        c.save()
        c.translate(inner.centerX(), inner.centerY())
        if (turn != 0f) c.rotate(turn)
        c.translate(-width / 2, -height / 2)
        draw(width, height)
        c.restore()
    }

    /** The text of a document in one of its shapes. */
    private fun words(c: Canvas, s: SlideShape.Words, w: Float, h: Float, ink: Int) {
        val make = writer ?: return
        val place = s.place
        inside(c, s.look, s.frame, place, w, h) { width, height ->
            fun laid(k: Float): Stack = if (place.wrap) make(s.items, width / k, ink) else max(width / k, make(s.items, 20000f, ink).widest + 1f).let { make(s.items, it, ink) }
            var k = 1f
            var set = laid(k)
            // Other fonts than those the document was made with may need a little more room.
            while (set.written > height + 1f && k > 0.85f) {
                k = max(0.85f, k * 0.97f)
                set = laid(k)
            }
            val much = set.written * k > height + 1f
            if (much) { k = 1f; set = laid(1f) }
            c.save()
            // Lines that do not fit are not shown, as in Word.
            if (much && !place.fitted) c.clipRect(-1000f, -1000f, width + 1000f, set.parts(0f).map { it.second }.filter { it <= height + 3f }.maxOrNull() ?: height)
            c.scale(k, k)
            val free = height / k - set.height
            set.draw(c, if (place.wrap) 0f else (width / k - set.width) / 2, when (place.anchor) { 1 -> free / 2; 2 -> free; else -> 0f }.let { if (much) max(0f, it) else it })
            c.restore()
        }
    }

    private fun text(c: Canvas, box: SlideShape.TextBox, w: Float, h: Float, ink: Int) {
        if (box.paragraphs.none { it.text.isNotBlank() }) return
        inside(c, box.look, box.frame, box.place, w, h) { width, height -> text(c, box, box.place, width, height, ink) }
    }

    private fun text(c: Canvas, box: SlideShape.TextBox, place: TextPlace, width: Float, height: Float, ink: Int) {
        val f = box.frame
        if (place.warp?.let { WordArt(paints, width, height.coerceAtLeast(1f), ink) { s -> beside(s, f) }.draw(c, box.paragraphs, it, place.wrap) } == true) return

        val columns = place.columns
        val gap = if (columns > 1) place.columnGap else 0f
        val one = ((width - gap * (columns - 1)) / columns).coerceAtLeast(1f)
        val items = box.paragraphs.map(::item)
        fun laid(k: Float): Stack {
            val now = if (k == 1f) items else items.map { smaller(it, k) }
            if (place.wrap && !place.centered) return Stack(now, one, NONE, ink)
            val widest = Stack(now, if (place.wrap) one else 20000f, NONE, ink).widest + 1f
            // Lines that end by themselves still begin and end where the box does.
            return Stack(now, if (place.centered) widest else max(one, widest), NONE, ink)
        }
        var set = laid(1f)
        // Other fonts than those the slide was made with may need more room.
        val least = if (place.shrinks) 0.25f else if (place.fitted) 0.85f else 1f
        val room = height * columns + if (place.shrinks) 1f else max(3f, height * 0.04f)
        var k = 1f
        while (set.written > room && k > least) {
            k = max(least, k * sqrt(room.coerceAtLeast(1f) / set.written).coerceIn(0.8f, 0.97f))
            set = laid(k)
        }
        // Where that is not enough, the fonts are not the reason and the text goes on below its box.
        if (!place.shrinks && set.written > room && k < 1f) { k = 1f; set = laid(1f) }
        // A word that is a little too wide was not torn apart where the slide was made.
        if (set.tears && k > 0.75f) generateSequence(k * 0.94f) { it * 0.94f }.takeWhile { it > 0.74f }.map(::laid).firstOrNull { !it.tears }?.let { set = it }

        if (columns > 1 && set.height > height + 0.5f) {
            columns(c, set, columns, one + gap, height)
        } else {
            val y = when (place.anchor) { 1 -> (height - set.height) / 2; 2 -> height - set.height; else -> 0f }
            val x = if (place.wrap && !place.centered) 0f else if (place.centered) (width - set.width) / 2 else when (box.paragraphs[0].alignment) {
                Alignment.CENTER -> (width - set.width) / 2
                Alignment.END -> width - set.width
                else -> if (box.paragraphs[0].look.rtl) width - set.width else 0f
            }
            set.draw(c, x, y)
        }
    }

    /** Text that goes on in the next column where the one before is full. */
    private fun columns(c: Canvas, set: Stack, count: Int, step: Float, height: Float) {
        val lines = set.parts(0f)
        var from = 0f
        for (i in 0 until count) {
            val to = if (i == count - 1) set.height else lines.map { it.second }.filter { it > from && it <= from + height + 0.5f }.maxOrNull() ?: set.height
            c.save()
            c.translate(i * step, -from)
            c.clipRect(-1000f, from, step + 1000f, to)
            set.draw(c, 0f, 0f)
            c.restore()
            from = to
            if (from >= set.height - 0.5f) break
        }
    }

    /** A paragraph with the picture that stands in place of its bullet. */
    private fun item(p: SlideParagraph): LayoutItem.Para {
        val made = p.item()
        val sign = p.sign ?: return made
        val (w, h) = pictures.size(sign.image)?.takeIf { it.first > 0 && it.second > 0 } ?: return made
        val tall = (p.marker?.sizePt ?: 18f) * 0.72f
        return made.copy(label = made.label?.copy(picture = LayoutItem.Picture(sign.image, tall * w / h, tall, Alignment.START)))
    }

    override fun shader(fill: Fill, w: Float, h: Float) = paints.shader(fill, w, h)

    private fun smaller(p: LayoutItem.Para, k: Float): LayoutItem.Para = p.copy(
        runs = p.runs.map { r -> r.copy(look = r.look.copy(sizePt = r.look.sizePt?.times(k))) },
        label = p.label?.let { r ->
            r.copy(look = r.look.copy(sizePt = r.look.sizePt?.times(k)), picture = r.picture?.let { LayoutItem.Picture(it.bytes, it.widthPt * k, it.heightPt * k, it.alignment, it.view) })
        },
        emptySizePt = p.emptySizePt * k,
        look = p.look.copy(
            spaceBefore = p.look.spaceBefore * k, spaceAfter = p.look.spaceAfter * k, lineExactPt = p.look.lineExactPt?.times(k),
            lineMultiple = if (k < 0.93f) (p.look.lineMultiple ?: 1f) * 0.9f else p.look.lineMultiple,
        ),
    )

    private companion object {
        val PAPER = Fill.Solid(0xFFFFFFFF)
        const val EMU = 12700f
        val NONE = { _: com.office.core.docx.PageField -> "" }
    }
}
