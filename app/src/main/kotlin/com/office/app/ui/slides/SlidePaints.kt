package com.office.app.ui.slides

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import com.office.app.ui.common.Metafile
import com.office.app.ui.common.Pictures
import com.office.core.drawing.Edges
import com.office.core.drawing.Fill
import com.office.core.drawing.OutlinePath
import com.office.core.drawing.Palette
import com.office.core.drawing.PictureChanges
import com.office.core.drawing.Shadow
import com.office.core.drawing.Stroke
import com.office.core.drawing.Tip
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** The decoded pictures of a presentation. When they get too large together, those that were not needed for the longest time go. */
class SlidePictures(private val limit: Int = 64 shl 20) {
    private class Known(val bitmap: Bitmap?, val asked: Int)

    /** The bytes of a picture, told apart by where they are and not by what they are. */
    private class Key(val bytes: ByteArray, val clear: Long? = null) {
        override fun equals(other: Any?) = other is Key && other.bytes === bytes && other.clear == clear
        override fun hashCode() = System.identityHashCode(bytes)
    }

    private val known = LinkedHashMap<Key, Known>(16, 0.75f, true)
    private val sizes = HashMap<Key, Pair<Int, Int>?>()
    private var used = 0

    /** The picture, at least [side] dots along its longer side when it has as many; null for one we cannot read. One sees through what has the colour [clear]. */
    @Synchronized
    fun get(bytes: ByteArray, side: Int, clear: Long? = null): Bitmap? {
        val wanted = side.coerceIn(64, 2400)
        val key = Key(bytes, clear)
        known[key]?.let { if (it.asked >= wanted) return it.bitmap }
        known.remove(key)?.bitmap?.let { used -= it.allocationByteCount }
        val bitmap = Pictures.decode(bytes, wanted)?.let { if (clear == null) it else without(it, clear.toInt()) }
        known[key] = Known(bitmap, wanted)
        used += bitmap?.allocationByteCount ?: 0
        val old = known.entries.iterator()
        while (used > limit && old.hasNext()) {
            val e = old.next()
            if (e.key == key) break
            used -= e.value.bitmap?.allocationByteCount ?: 0
            old.remove()
        }
        return bitmap
    }

    companion object {
        /** The middle of all colours of a picture, those one sees through counting as white. */
        fun tone(bytes: ByteArray): Long? {
            val b = Pictures.decode(bytes, 24) ?: return null
            val dots = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
            fun mean(part: (Int) -> Int) = (dots.sumOf { (part(it) * Color.alpha(it) + 255L * (255 - Color.alpha(it))) / 255 } / dots.size.coerceAtLeast(1)).toInt()
            return Color.rgb(mean(Color::red), mean(Color::green), mean(Color::blue)).toLong() and 0xFFFFFFFFL
        }
    }

    private fun without(bitmap: Bitmap, clear: Int): Bitmap {
        val dots = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(dots, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        fun near(a: Int, b: Int) = abs(a - b) <= 3
        for (i in dots.indices) {
            val c = dots[i]
            if (near(Color.red(c), Color.red(clear)) && near(Color.green(c), Color.green(clear)) && near(Color.blue(c), Color.blue(clear))) dots[i] = 0
        }
        return Bitmap.createBitmap(dots, bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
    }

    /** Width and height the file has, in dots. */
    @Synchronized
    fun size(bytes: ByteArray): Pair<Int, Int>? = sizes.getOrPut(Key(bytes)) {
        Metafile.size(bytes)?.let { (w, h) -> return@getOrPut (w / 0.75f).toInt().coerceAtLeast(1) to (h / 0.75f).toInt().coerceAtLeast(1) }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth > 0 && o.outHeight > 0) o.outWidth to o.outHeight else get(bytes, 64)?.let { it.width to it.height }
    }
}

/** Turns the fills and lines of shapes into what Android draws with. Lengths are in points; [dots] of the screen stand for one. */
internal class SlidePaints(private val pictures: SlidePictures, private val dots: Float) {

    /** Paints [path], which is part of a shape [w] wide and [h] high, with [fill]. */
    fun fill(c: Canvas, path: Path, fill: Fill, w: Float, h: Float, shade: Int = 0) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        when (fill) {
            Fill.None, Fill.Behind -> return
            is Fill.Solid -> paint.color = fill.color.toInt()
            is Fill.Gradient, is Fill.Pattern -> paint.shader = shader(fill, w, h) ?: return
            is Fill.Image -> { image(c, path, fill, w, h); if (shade == 0) return }
        }
        if (fill !is Fill.Image) c.drawPath(path, paint)
        // Some shapes have sides that are lighter or darker than the rest.
        if (shade != 0) c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (shade > 0) Color.argb(shade, 255, 255, 255) else Color.argb(-shade, 0, 0, 0) })
    }

    /** Paints with this [fill] whatever is drawn in a place [w] wide and [h] high. */
    fun shader(fill: Fill, w: Float, h: Float): Shader? = when (fill) {
        is Fill.Gradient -> gradient(fill, w, h)
        is Fill.Pattern -> pattern(fill)
        is Fill.Image -> tiles(fill, w, h) ?: pictures.get(fill.image, (max(w, h) * dots).toInt(), fill.changes.clear)?.let { b ->
            BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(Matrix().apply { setScale(w / b.width, h / b.height) }) }
        }
        else -> null
    }

    private fun gradient(g: Fill.Gradient, w: Float, h: Float): Shader? {
        if (w <= 0f || h <= 0f) return null
        val stops = steps(g.stops)
        val colors = IntArray(stops.size) { stops[it].second.toInt() }
        val places = FloatArray(stops.size) { stops[it].first }
        return when (g.kind) {
            Fill.Gradient.Kind.LINEAR -> {
                val a = (g.angle * PI / 180).let { if (g.scaled) atan2(h * sin(it), w * cos(it)) else it }
                val (dx, dy) = cos(a).toFloat() to sin(a).toFloat()
                val half = (abs(w * dx) + abs(h * dy)) / 2
                LinearGradient(w / 2 - dx * half, h / 2 - dy * half, w / 2 + dx * half, h / 2 + dy * half, colors, places, Shader.TileMode.CLAMP)
            }
            Fill.Gradient.Kind.ROUND -> {
                val x = g.centerX * w
                val y = g.centerY * h
                RadialGradient(x, y, hypot(max(x, w - x), max(y, h - y)), colors, places, Shader.TileMode.CLAMP)
            }
            Fill.Gradient.Kind.RECTANGLE -> {
                val n = 96
                val dotsOf = IntArray(n * n)
                fun side(v: Float, middle: Float) = if (v < middle) (middle - v) / middle else if (middle < 1f) (v - middle) / (1 - middle) else 0f
                for (y in 0 until n) for (x in 0 until n) dotsOf[y * n + x] = between(colors, places, max(side((x + 0.5f) / n, g.centerX), side((y + 0.5f) / n, g.centerY)))
                BitmapShader(Bitmap.createBitmap(dotsOf, n, n, Bitmap.Config.ARGB_8888), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(Matrix().apply { setScale(w / n, h / n) }) }
            }
        }
    }

    /** The system lets colours that are hardly seen count little between two stops, which takes smaller steps to make up for. */
    private fun steps(stops: List<Pair<Float, Long>>): List<Pair<Float, Long>> {
        if (stops.zipWithNext().none { (a, b) -> a.second ushr 24 != b.second ushr 24 && (a.second xor b.second) and 0xFFFFFF != 0L }) return stops
        val out = ArrayList<Pair<Float, Long>>()
        for ((a, b) in stops.zipWithNext()) {
            out += a
            if (a.second ushr 24 != b.second ushr 24 && b.first > a.first) for (i in 1..7) out += a.first + (b.first - a.first) * i / 8 to Palette.mix(a.second, b.second, i / 8.0)
        }
        return out + stops.last()
    }

    private fun between(colors: IntArray, places: FloatArray, at: Float): Int {
        val i = places.indexOfFirst { it >= at }
        if (i < 0) return colors.last()
        if (i == 0) return colors[0]
        val f = if (places[i] == places[i - 1]) 1f else (at - places[i - 1]) / (places[i] - places[i - 1])
        fun mix(a: Int, b: Int) = (a + (b - a) * f).toInt()
        val (a, b) = colors[i - 1] to colors[i]
        return Color.argb(mix(Color.alpha(a), Color.alpha(b)), mix(Color.red(a), Color.red(b)), mix(Color.green(a), Color.green(b)), mix(Color.blue(a), Color.blue(b)))
    }

    private fun pattern(p: Fill.Pattern): Shader {
        val front = p.front.toInt()
        val back = p.back.toInt()
        val bitmap = Bitmap.createBitmap(IntArray(64) { if (dot(p.name, it % 8, it / 8)) front else back }, 8, 8, Bitmap.Config.ARGB_8888)
        return BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply { setLocalMatrix(Matrix().apply { setScale(0.75f, 0.75f) }) }
    }

    /** A picture inside of [path]; without a tile it is pulled to the size of the shape. */
    private fun image(c: Canvas, path: Path, f: Fill.Image, w: Float, h: Float) {
        if (f.tile == null) {
            picture(c, path, f.image, f.cut, f.changes, RectF(f.inset.left * w, f.inset.top * h, w - f.inset.right * w, h - f.inset.bottom * h))
            return
        }
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { shader = tiles(f, w, h) ?: return; change(f.changes) })
    }

    /** A picture again and again, side by side. */
    private fun tiles(f: Fill.Image, w: Float, h: Float): Shader? {
        val tile = f.tile ?: return null
        val (fullW, fullH) = pictures.size(f.image) ?: return null
        val tw = fullW * 0.75f * tile.scaleX
        val th = fullH * 0.75f * tile.scaleY
        val bitmap = pictures.get(f.image, (max(tw, th) * dots).toInt(), f.changes.clear) ?: return null
        if (tw <= 0f || th <= 0f) return null
        val x = tile.x / EMU + when (tile.from.lastOrNull()) { 'r' -> w - tw; 'l' -> 0f; else -> (w - tw) / 2 }
        val y = tile.y / EMU + when (tile.from.firstOrNull()) { 't' -> 0f; 'b' -> h - th; else -> (h - th) / 2 }
        val shader = BitmapShader(
            bitmap, if ('x' in tile.mirror) Shader.TileMode.MIRROR else Shader.TileMode.REPEAT, if ('y' in tile.mirror) Shader.TileMode.MIRROR else Shader.TileMode.REPEAT,
        )
        shader.setLocalMatrix(Matrix().apply { setScale(tw / bitmap.width, th / bitmap.height); postTranslate(x, y) })
        return shader
    }

    /** Where all of a picture would be when what is left of it after the [cut] goes into the place [to]. */
    private fun whole(cut: Edges, to: RectF): RectF? {
        val shownW = 1 - cut.left - cut.right
        val shownH = 1 - cut.top - cut.bottom
        if (shownW <= 0.001f || shownH <= 0.001f || to.width() <= 0f || to.height() <= 0f) return null
        val left = to.left - to.width() * cut.left / shownW
        val top = to.top - to.height() * cut.top / shownH
        return RectF(left, top, left + to.width() / shownW, top + to.height() / shownH)
    }

    /** The shadow of a picture that one can see through in some places; false when it is that of its whole form. */
    fun shadow(c: Canvas, path: Path, bytes: ByteArray, cut: Edges, changes: PictureChanges, to: RectF, s: Shadow): Boolean {
        val whole = whole(cut, to) ?: return true
        val bitmap = pictures.get(bytes, (max(whole.width(), whole.height()) * dots).toInt().coerceAtMost(600), changes.clear)?.takeIf { it.hasAlpha() } ?: return false
        val step = bitmap.width / whole.width()
        val aside = IntArray(2)
        val blur = s.blurPt / 2 * step
        val form = bitmap.extractAlpha(if (blur > 0.2f) Paint().apply { maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL) } else null, aside)
        c.save()
        val room = RectF()
        path.computeBounds(room, true)
        room.inset(-s.blurPt, -s.blurPt)
        c.clipRect(room)
        c.translate(whole.left, whole.top)
        c.scale(1 / step, whole.height() / bitmap.height)
        c.drawBitmap(form, aside[0].toFloat(), aside[1].toFloat(), Paint(Paint.FILTER_BITMAP_FLAG).apply { color = s.color.toInt() })
        c.restore()
        return true
    }

    /** Draws a picture in the form of [path]. What is left of it after the [cut] goes into the place [to]. */
    fun picture(c: Canvas, path: Path, bytes: ByteArray, cut: Edges, changes: PictureChanges, to: RectF): Boolean {
        val whole = whole(cut, to) ?: return true
        val bitmap = pictures.get(bytes, (max(whole.width(), whole.height()) * dots).toInt(), changes.clear) ?: return false
        val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        shader.setLocalMatrix(Matrix().apply { setRectToRect(RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat()), whole, Matrix.ScaleToFit.FILL) })
        val shape = Path(path)
        val seen = RectF(to).apply { if (!intersect(whole)) return true }
        val bounds = RectF().also { path.computeBounds(it, true) }
        if (bounds.left < seen.left - 0.01f || bounds.top < seen.top - 0.01f || bounds.right > seen.right + 0.01f || bounds.bottom > seen.bottom + 0.01f)
            shape.op(Path().apply { addRect(seen, Path.Direction.CW) }, Path.Op.INTERSECT)
        c.drawPath(shape, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply { this.shader = shader; change(changes) })
        return true
    }

    private fun Paint.change(p: PictureChanges) {
        if (p.none) return
        alpha = (p.opacity * 255).toInt().coerceIn(0, 255)
        val m = ColorMatrix()
        if (p.gray || p.duotone != null || p.blackBelow != null) m.setSaturation(0f)
        p.duotone?.let { (dark, light) ->
            fun row(shift: Int): FloatArray {
                val a = (dark ushr shift and 0xFF).toFloat()
                val b = (light ushr shift and 0xFF).toFloat()
                return floatArrayOf((b - a) / 255, 0f, 0f, 0f, a)
            }
            m.postConcat(ColorMatrix(row(16) + row(8) + row(0) + floatArrayOf(0f, 0f, 0f, 1f, 0f)))
        }
        p.blackBelow?.let { at -> val k = 200f; m.postConcat(ColorMatrix(floatArrayOf(k, 0f, 0f, 0f, -k * 255 * at, 0f, k, 0f, 0f, -k * 255 * at, 0f, 0f, k, 0f, -k * 255 * at, 0f, 0f, 0f, 1f, 0f))) }
        if (p.brightness != 0f || p.contrast != 0f) {
            val k = if (p.contrast >= 0f) 1 / (1 - min(p.contrast, 0.99f)) else 1 + p.contrast
            // One half of the brightness is added before the contrast changes, the other half afterwards.
            val plus = (0.5f - 0.5f * k + p.brightness * (1 + min(k, 1f)) / 2) * 255
            m.postConcat(ColorMatrix(floatArrayOf(k, 0f, 0f, 0f, plus, 0f, k, 0f, 0f, plus, 0f, 0f, k, 0f, plus, 0f, 0f, 0f, 1f, 0f)))
        }
        colorFilter = ColorMatrixColorFilter(m)
    }

    // --- lines ------------------------------------------------------------------------------------

    fun stroke(s: Stroke) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = s.color.toInt()
        // The thinnest line is one dot of the screen.
        strokeWidth = max(s.widthPt, 0.6f / dots)
        strokeCap = if (s.round) Paint.Cap.ROUND else Paint.Cap.BUTT
        strokeJoin = if (s.miter) Paint.Join.MITER else Paint.Join.ROUND
        if (s.dashes.isNotEmpty()) {
            val w = max(s.widthPt, 0.6f / dots)
            // Round ends reach beyond their dash.
            val round = if (s.round) w else 0f
            pathEffect = DashPathEffect(FloatArray(s.dashes.size) { i -> if (i % 2 == 0) max(0.01f, s.dashes[i] * w - round) else s.dashes[i] * w + round }, 0f)
        }
    }

    /** Draws the line along [path] with the tips it has where it is open. */
    fun line(c: Canvas, path: Path, s: Stroke) {
        val paint = stroke(s)
        if (s.start == null && s.end == null) { c.drawPath(path, paint); return }
        val measure = PathMeasure(path, false)
        do {
            val length = measure.length
            if (length <= 0f) continue
            if (measure.isClosed) { c.drawPath(Path().also { measure.getSegment(0f, length, it, true); it.close() }, paint); continue }
            val a = s.start?.let { reach(it, s.widthPt) } ?: 0f
            val z = s.end?.let { reach(it, s.widthPt) } ?: 0f
            val from = min(a, length * 0.45f)
            val to = max(length - z, length * 0.55f)
            c.drawPath(Path().also { measure.getSegment(from, to, it, true) }, paint)
            s.start?.let { tip(c, measure, it, s, 0f) }
            s.end?.let { tip(c, measure, it, s, length) }
        } while (measure.nextContour())
    }

    /** How much of the line is hidden under its tip. */
    private fun reach(t: Tip, width: Float): Float = max(width, 1.5f).let { w ->
        when (t.kind) {
            Tip.Kind.TRIANGLE -> t.length * w * 0.9f
            Tip.Kind.STEALTH -> t.length * w * 0.6f
            Tip.Kind.ARROW -> w * 0.8f
            else -> 0f
        }
    }

    private fun tip(c: Canvas, m: PathMeasure, t: Tip, s: Stroke, at: Float) {
        val w = max(s.widthPt, 1.5f)
        val long = t.length * w
        val wide = t.width * w / 2
        val end = FloatArray(2)
        val back = FloatArray(2)
        m.getPosTan(at, end, null)
        // The way the tip points is that from where it begins, also at the end of a curve.
        m.getPosTan(if (at == 0f) min(long, m.length) else max(0f, at - long), back, null)
        val turn = atan2(end[1] - back[1], end[0] - back[0]) * 180 / PI.toFloat()
        val p = Path()
        when (t.kind) {
            Tip.Kind.TRIANGLE -> { p.moveTo(0f, 0f); p.lineTo(-long, wide); p.lineTo(-long, -wide); p.close() }
            Tip.Kind.STEALTH -> { p.moveTo(0f, 0f); p.lineTo(-long, wide); p.lineTo(-long * 0.65f, 0f); p.lineTo(-long, -wide); p.close() }
            Tip.Kind.DIAMOND -> { p.moveTo(long / 2, 0f); p.lineTo(0f, wide); p.lineTo(-long / 2, 0f); p.lineTo(0f, -wide); p.close() }
            Tip.Kind.OVAL -> p.addOval(RectF(-long / 2, -wide, long / 2, wide), Path.Direction.CW)
            Tip.Kind.ARROW -> { p.moveTo(-long, wide); p.lineTo(0f, 0f); p.lineTo(-long, -wide) }
        }
        c.save()
        c.translate(end[0], end[1])
        c.rotate(turn)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = s.color.toInt() }
        if (t.kind == Tip.Kind.ARROW) paint.apply { style = Paint.Style.STROKE; strokeWidth = w; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.MITER }
        c.drawPath(p, paint)
        c.restore()
    }

    companion object {
        private const val EMU = 12700f

        fun shadow(s: Shadow) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = s.color.toInt()
            if (s.blurPt > 0.2f) maskFilter = BlurMaskFilter(s.blurPt / 2, BlurMaskFilter.Blur.NORMAL)
        }

        /** Shadows of a shape [w] wide and [h] high that lie on the ground are flat and lean to the side. */
        fun lay(c: Canvas, s: Shadow, w: Float, h: Float) {
            if (!s.lies) return
            val x = when (s.from.lastOrNull()) { 'l' -> 0f; 'r' -> w; else -> w / 2 }
            val y = when (s.from.firstOrNull()) { 't' -> 0f; 'b' -> h; else -> h / 2 }
            c.translate(x, y)
            c.skew(s.leanX, s.leanY)
            c.scale(s.wide, s.high)
            c.translate(-x, -y)
        }

        fun path(p: OutlinePath, into: Path = Path()): Path {
            var i = 0
            val v = p.points
            for (op in p.ops) when (op) {
                'M' -> { into.moveTo(v[i], v[i + 1]); i += 2 }
                'L' -> { into.lineTo(v[i], v[i + 1]); i += 2 }
                'C' -> { into.cubicTo(v[i], v[i + 1], v[i + 2], v[i + 3], v[i + 4], v[i + 5]); i += 6 }
                else -> into.close()
            }
            return into
        }

        /** The order in which the dots of a square get dark when more and more of them are. */
        private val ORDER = intArrayOf(
            0, 32, 8, 40, 2, 34, 10, 42, 48, 16, 56, 24, 50, 18, 58, 26, 12, 44, 4, 36, 14, 46, 6, 38, 60, 28, 52, 20, 62, 30, 54, 22,
            3, 35, 11, 43, 1, 33, 9, 41, 51, 19, 59, 27, 49, 17, 57, 25, 15, 47, 7, 39, 13, 45, 5, 37, 63, 31, 55, 23, 61, 29, 53, 21,
        )

        /** Whether the dot at ([x], [y]) of a pattern of 8 by 8 dots has the front colour. */
        private fun dot(name: String, x: Int, y: Int): Boolean {
            if (name.startsWith("pct")) return ORDER[y * 8 + x] < (name.drop(3).toIntOrNull() ?: 50) * 64 / 100
            val down = (x - y).mod(8)
            val up = (x + y).mod(8)
            return when (name) {
                "horz" -> y == 0
                "vert" -> x == 0
                "ltHorz" -> y % 4 == 0
                "ltVert" -> x % 4 == 0
                "dkHorz" -> y % 4 < 2
                "dkVert" -> x % 4 < 2
                "narHorz" -> y % 2 == 0
                "narVert" -> x % 2 == 0
                "dashHorz" -> y == 0 && x < 4 || y == 4 && x >= 4
                "dashVert" -> x == 0 && y < 4 || x == 4 && y >= 4
                "cross", "lgGrid" -> x == 0 || y == 0
                "smGrid" -> x % 4 == 0 || y % 4 == 0
                "dotGrid" -> x == 0 && y % 2 == 0 || y == 0 && x % 2 == 0
                "dnDiag" -> down == 0
                "upDiag" -> up == 0
                "ltDnDiag" -> down % 4 == 0
                "ltUpDiag" -> up % 4 == 0
                "dkDnDiag" -> down % 4 < 2
                "dkUpDiag" -> up % 4 < 2
                "wdDnDiag" -> down < 3
                "wdUpDiag" -> up < 3
                "dashDnDiag" -> y in 2..5 && down % 4 == 0
                "dashUpDiag" -> y in 2..5 && up % 4 == 0
                "diagCross", "openDmnd" -> down == 0 || up == 0
                "dotDmnd" -> (down == 0 || up == 0) && x % 2 == 0
                "trellis" -> y % 2 == 0 || (x + y / 2 * 2) % 4 < 2
                "smCheck" -> (x / 2 + y / 2) % 2 == 0
                "lgCheck" -> (x / 4 + y / 4) % 2 == 0
                "solidDmnd" -> abs(x - 4) + abs(y - 4) < 4
                "horzBrick" -> y % 4 == 0 || x == (if (y < 4) 0 else 4)
                "diagBrick" -> up == 0 || down == 0 && y < 4
                "zigZag" -> y % 4 == abs(x % 8 - 4) % 4
                "wave" -> y % 4 == intArrayOf(1, 2, 2, 1, 0, 3, 3, 0)[x] % 4
                "weave" -> down % 4 == 0 || up % 4 == 0 && x % 2 == 0
                "plaid" -> if (y < 4) (x + y) % 2 == 0 else x < 4
                "sphere" -> (x - 2) * (x - 2) + (y - 2) * (y - 2) in 3..6 || (x - 6) * (x - 6) + (y - 6) * (y - 6) in 3..6
                "shingle" -> down == 0 || y == 7 - x / 2
                "divot" -> x in 1..2 && y == 3 || x in 5..6 && y == 7
                "smConfetti" -> ORDER[y * 8 + x] % 7 == 0
                "lgConfetti" -> ORDER[(y / 2) * 8 + x / 2] % 5 == 0
                else -> ORDER[y * 8 + x] < 32
            }
        }
    }
}
