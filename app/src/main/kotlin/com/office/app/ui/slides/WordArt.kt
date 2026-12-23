package com.office.app.ui.slides

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.office.app.export.Typesetter
import com.office.core.drawing.Curve
import com.office.core.drawing.Fill
import com.office.core.drawing.Shadow
import com.office.core.drawing.TextWarp
import com.office.core.pptx.SlideParagraph
import com.office.core.pptx.SlideRun
import com.office.core.pptx.look
import com.office.core.text.Alignment
import com.office.core.text.ParaLook
import com.office.core.text.RunLook
import java.text.Bidi
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Draws text that is bent. Its letters are taken as forms, and every piece of them goes where the lines that bend the text
 * want it. All of it happens in a box [w] wide and [h] high; [beside] tells how far away the shadow is.
 */
internal class WordArt(private val paints: SlidePaints, private val w: Float, private val h: Float, private val ink: Int, private val beside: (Shadow) -> Pair<Float, Float>) {

    /** The letters of a line that look the same. */
    private class Part(val look: RunLook, val path: Path)

    /** [side] is 0 at the left, 1 at the right, and null for a line as wide as the widest. */
    private class Line(val parts: List<Part>, val width: Float, val base: Float, val side: Float?)

    /** Text without line breaks. */
    private class Text(val text: String, val looks: List<Pair<Int, RunLook>>, val para: ParaLook, val side: Alignment) {
        fun lookAt(i: Int) = looks.first { i < it.first }
    }

    private var units = 1f
    private val done = LinkedHashMap<RunLook, Path>()

    fun draw(c: Canvas, all: List<SlideParagraph>, warp: TextWarp, wrap: Boolean): Boolean {
        val guides = warp.guides(w.toDouble(), h.toDouble()) ?: return false
        val texts = all.flatMap(::split).dropLastWhile { it.text.isBlank() }.dropWhile { it.text.isBlank() }
        if (texts.isEmpty()) return true
        units = 1000f / texts.maxOf { t -> t.looks.maxOf { it.second.sizePt ?: 18f } }
        // Text that is wider than its box has several lines before it is bent.
        val lines = set(if (wrap && !guides.along) texts.flatMap(::broken) else texts, warp.stretched)
        val rooms = if (guides.along) guides.curves.size else guides.curves.size / 2
        for ((i, some) in lines.chunked(ceil(lines.size / rooms.toFloat()).toInt()).withIndex()) {
            if (guides.along) along(some, guides.curves[i], warp.stretched) else between(some, guides.curves[2 * i], guides.curves[2 * i + 1])
        }
        for ((look, path) in done) look.shadow?.let { s ->
            val (dx, dy) = beside(s)
            c.save()
            c.translate(dx, dy)
            SlidePaints.lay(c, s, w, h)
            if (look.fill != Fill.None) c.drawPath(path, SlidePaints.shadow(s))
            else look.outline?.let { c.drawPath(path, SlidePaints.shadow(s).apply { style = Paint.Style.STROKE; strokeWidth = it.widthPt }) }
            c.restore()
        }
        for ((look, path) in done) {
            paints.fill(c, path, look.fill ?: Fill.Solid((look.color ?: ink.toLong()) and 0xFFFFFFFF), w, h)
            look.outline?.let { paints.line(c, path, it) }
        }
        return true
    }

    // --- lines ---------------------------------------------------------------------------------------

    private fun split(p: SlideParagraph): List<Text> {
        val out = ArrayList<Text>()
        val sb = StringBuilder()
        val looks = ArrayList<Pair<Int, RunLook>>()
        fun end(last: SlideRun?) {
            if (looks.isEmpty()) looks += 0 to (last ?: SlideRun("")).look()
            out += Text(sb.toString(), looks.toList(), p.look, p.alignment)
            sb.clear()
            looks.clear()
        }
        for (r in p.runs) r.text.split('\n').forEachIndexed { i, piece ->
            if (i > 0) end(r)
            if (piece.isNotEmpty()) { sb.append(piece.replace('\t', ' ')); looks += sb.length to r.look() }
        }
        end(p.runs.lastOrNull())
        return out
    }

    private fun paint(look: RunLook) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        val face = Typesetter.Face.of(look)
        typeface = face.typeface
        textSize = (look.sizePt ?: 18f) * units * if (look.vertical != 0) 0.65f else 1f
        textScaleX = face.wide
        if (look.smallCaps) fontFeatureSettings = "smcp"
        if (look.spacingPt != 0f) letterSpacing = look.spacingPt * units / (textSize * face.wide)
    }

    private fun Text.wide(from: Int, to: Int): Float {
        var at = from
        var sum = 0f
        while (at < to) {
            val (end, look) = lookAt(at)
            val next = min(end, to)
            sum += paint(look).measureText(text, at, next)
            at = next
        }
        return sum
    }

    /** The lines that a text has in this box. Fonts that stand in for others may be a little wider. */
    private fun broken(t: Text): List<Text> {
        val room = w * units * 1.08f
        if (t.text.isBlank() || t.wide(0, t.text.length) <= room) return listOf(t)
        val out = ArrayList<Text>()
        var from = 0
        while (from < t.text.length) {
            var to = from
            while (to < t.text.length) {
                val next = t.text.indexOf(' ', to + 1).let { if (it < 0) t.text.length else it }
                if (to > from && t.wide(from, next) > room) break
                to = next
            }
            val start = from
            out += Text(t.text.substring(start, to), t.looks.filter { it.first > start }.map { min(it.first, to) - start to it.second }, t.para, t.side)
            from = to
            while (from < t.text.length && t.text[from] == ' ') from++
        }
        return out
    }

    /** Puts the letters where they are before anything is bent; the first line stands at 0. */
    private fun set(all: List<Text>, stretched: Boolean): List<Line> {
        var y = 0f
        return all.mapIndexed { i, t ->
            val faces = t.looks.map { (_, l) -> Typesetter.Face.of(l) to (l.sizePt ?: 18f) * units }
            val up = faces.maxOf { (f, size) -> f.ascent * size }
            val down = faces.maxOf { (f, size) -> f.descent * size }
            val high = t.para.lineExactPt?.times(units) ?: ((up + down) * (t.para.lineMultiple ?: 1f))
            if (i > 0) y += high + t.para.spaceBefore * units
            val bidi = Bidi(t.text, if (t.para.rtl) Bidi.DIRECTION_RIGHT_TO_LEFT else Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT)
            val pieces = ArrayList<Triple<Int, Int, Int>>()
            for (r in 0 until bidi.runCount) {
                var at = bidi.getRunStart(r)
                while (at < bidi.getRunLimit(r)) { val end = min(t.lookAt(at).first, bidi.getRunLimit(r)); pieces += Triple(at, end, bidi.getRunLevel(r)); at = end }
            }
            val order = pieces.toTypedArray<Any>()
            if (!bidi.isLeftToRight) Bidi.reorderVisually(ByteArray(pieces.size) { pieces[it].third.toByte() }, 0, order, 0, order.size)
            val parts = ArrayList<Part>()
            var x = 0f
            for (o in order) {
                val (from, to) = o as Triple<*, *, *>
                val look = t.lookAt(from as Int).second
                val paint = paint(look)
                val size = (look.sizePt ?: 18f) * units
                val base = if (look.vertical > 0) -size * 0.35f else if (look.vertical < 0) size * 0.14f else 0f
                val path = Path()
                paint.getTextPath(t.text, from, to as Int, x, base, path)
                val end = x + paint.measureText(t.text, from, to)
                for (at in listOfNotNull(if (look.underline) size / 9 else null, if (look.strike) -size * 2 / 7 else null)) path.addRect(x, base + at, end, base + at + size / 18, Path.Direction.CW)
                x = end
                if (!path.isEmpty) parts += Part(look, path)
            }
            val rtl = !bidi.baseIsLeftToRight()
            val side = when (t.side) { Alignment.CENTER -> 0.5f; Alignment.END -> if (rtl) 0f else 1f; Alignment.JUSTIFY -> if (stretched) null else if (rtl) 1f else 0f; else -> if (rtl) 1f else 0f }
            Line(parts, x, y, side).also { y += t.para.spaceAfter * units }
        }
    }

    // --- bending -------------------------------------------------------------------------------------

    /** Fills the room between two lines with text. What counts is how far the letters themselves reach. */
    private fun between(lines: List<Line>, top: Curve, bottom: Curve) {
        val widest = lines.maxOf { it.width }
        if (widest <= 0f) return
        val placed = lines.flatMap { l ->
            val pull = if (l.side == null && l.width > 0f) widest / l.width else 1f
            val left = if (l.side == null) 0f else (widest - l.width) * l.side
            l.parts.map { p -> Part(p.look, Path(p.path).apply { transform(Matrix().apply { setScale(pull, 1f); postTranslate(left, l.base) }) }) }
        }
        val ink = RectF()
        val one = RectF()
        for (p in placed) { p.path.computeBounds(one, true); if (ink.isEmpty) ink.set(one) else ink.union(one) }
        if (ink.width() <= 0f) return
        val high = ink.height().coerceAtLeast(1f)
        for (p in placed) bend(p, ink.width() / 96) { x, y, to ->
            val u = ((x - ink.left) / ink.width()).toDouble()
            val v = ((y - ink.top) / high).toDouble()
            to[0] = ((1 - v) * top.x(u) + v * bottom.x(u)).toFloat()
            to[1] = ((1 - v) * top.y(u) + v * bottom.y(u)).toFloat()
        }
    }

    /** A line cut into short pieces, moved sideways by [aside]. */
    private class Way(curve: Curve, aside: Double = 0.0) {
        val xs = DoubleArray(PARTS + 1)
        val ys = DoubleArray(PARTS + 1)
        val far = DoubleArray(PARTS + 1)
        val length get() = far[PARTS].toFloat()

        init {
            for (i in 0..PARTS) {
                val u = i / PARTS.toDouble()
                val dx = curve.x(u + 0.001) - curve.x(u - 0.001)
                val dy = curve.y(u + 0.001) - curve.y(u - 0.001)
                val long = hypot(dx, dy).coerceAtLeast(1e-9)
                xs[i] = curve.x(u) - dy / long * aside
                ys[i] = curve.y(u) + dx / long * aside
                if (i > 0) far[i] = far[i - 1] + hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
            }
        }

        private companion object { const val PARTS = 256 }
    }

    /** Lets the letters stand on a line, as large as they are unless it is too short for them. */
    private fun along(lines: List<Line>, curve: Curve, stretched: Boolean) {
        // Several lines stand on both sides of it.
        val middle = (lines.first().base + lines.last().base) / 2
        fun way(l: Line, scale: Float) = Way(curve, ((l.base - middle) / units * scale).toDouble())
        val some = lines.filter { it.width > 0f }.ifEmpty { return }
        fun fits(scale: Float) = some.minOf { way(it, scale).length * units / it.width }.let { if (stretched) it else min(1f, it) }
        var scale = fits(0f)
        // The smaller the letters are, the closer to each other are their lines.
        if (lines.size > 1) { repeat(6) { scale = (scale + fits(scale)) / 2 }; scale = min(scale, fits(scale)) }
        if (scale <= 0f) return
        for (l in some) {
            val way = way(l, scale)
            val last = way.far.lastIndex
            val pull = if (l.side == null) way.length * units / max(1f, l.width) else scale
            val start = (way.length - l.width / units * pull) * (l.side ?: 0f)
            for (p in l.parts) bend(p, units * way.length / pull / 160) { x, y, to ->
                val s = start + x / units * pull
                val d = y / units * scale
                val i = way.far.binarySearch(s.toDouble()).let { if (it < 0) -it - 1 else it }.coerceIn(1, last)
                val long = (way.far[i] - way.far[i - 1]).coerceAtLeast(1e-6)
                val dx = (way.xs[i] - way.xs[i - 1]) / long
                val dy = (way.ys[i] - way.ys[i - 1]) / long
                val on = s - way.far[i - 1]
                to[0] = (way.xs[i - 1] + dx * on - dy * d).toFloat()
                to[1] = (way.ys[i - 1] + dy * on + dx * d).toFloat()
            }
        }
    }

    /** Cuts the outlines of the letters into pieces no wider than [step] and moves the ends of all of them. */
    private fun bend(p: Part, step: Float, place: (Float, Float, FloatArray) -> Unit) {
        val points = p.path.approximate(1f)
        val out = done.getOrPut(p.look) { Path() }
        val to = FloatArray(2)
        var open = false
        for (i in points.indices step 3) {
            val x = points[i + 1]
            val y = points[i + 2]
            // Where one outline ends and the next one begins no way is gone.
            val jumps = i == 0 || points[i] == points[i - 3] && (x != points[i - 2] || y != points[i - 1])
            if (jumps) {
                if (open) out.close()
                place(x, y, to)
                out.moveTo(to[0], to[1])
                open = true
                continue
            }
            val x0 = points[i - 2]
            val y0 = points[i - 1]
            val n = ceil(abs(x - x0) / step).toInt().coerceIn(1, 200)
            for (k in 1..n) {
                place(x0 + (x - x0) * k / n, y0 + (y - y0) * k / n, to)
                out.lineTo(to[0], to[1])
            }
        }
        if (open) out.close()
    }
}
