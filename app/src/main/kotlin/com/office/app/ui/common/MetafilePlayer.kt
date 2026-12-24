package com.office.app.ui.common

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextPaint
import com.office.app.export.Typesetter
import com.office.core.docx.Symbols
import com.office.core.text.RunLook
import java.nio.charset.Charset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** What all pictures made of drawing commands have in common: the state of the drawing and how things get from there onto the canvas. */
internal abstract class MetafilePlayer(bytes: ByteArray) {
    class Bytes(val b: ByteArray) {
        fun u8(at: Int) = b[at].toInt() and 0xFF
        fun u16(at: Int) = u8(at) or (u8(at + 1) shl 8)
        fun i16(at: Int) = u16(at).toShort().toInt()
        fun i32(at: Int) = u16(at) or (u16(at + 2) shl 16)
        fun f32(at: Int) = Float.fromBits(i32(at))
        fun color(at: Int) = Color.rgb(u8(at), u8(at + 1), u8(at + 2))
    }

    // --- what is drawn with ------------------------------------------------------------------------

    class Pen(val color: Int, val width: Float, val style: Int, val dashes: FloatArray? = null)

    class Brush(val color: Int, val hatch: Int = -1, val image: Bitmap? = null)

    class Letters(val height: Float, val turned: Float, val face: Typesetter.Face, val name: String, val underline: Boolean, val strike: Boolean, val charset: Int)

    class State(
        var winX: Float = 0f, var winY: Float = 0f, var winW: Float = 1f, var winH: Float = 1f,
        var outX: Float = 0f, var outY: Float = 0f, var outW: Float = 1f, var outH: Float = 1f,
        var mode: Int = 1, val world: Matrix = Matrix(),
        var pen: Pen? = Pen(Color.BLACK, 0f, 0), var brush: Brush? = Brush(Color.WHITE), var letters: Letters? = null,
        var ink: Int = Color.BLACK, var paper: Int = Color.WHITE, var opaque: Boolean = true, var align: Int = 0, var winding: Boolean = false, var rop: Int = 13,
        var x: Float = 0f, var y: Float = 0f, var clip: Path? = null,
    ) {
        fun copy() = State(winX, winY, winW, winH, outX, outY, outW, outH, mode, Matrix(world), pen, brush, letters, ink, paper, opaque, align, winding, rop, x, y, clip)
    }
    protected val b = Bytes(bytes)
    abstract val size: Pair<Float, Float>

    protected lateinit var c: Canvas
    protected var s = State()
    private val saved = ArrayList<State>()

    /** From the dots of the machine that made the picture to those of the canvas. */
    protected val page = Matrix()
    private var level = 0

    /** The path between BEGINPATH and ENDPATH, already in dots of the canvas. */
    protected var path: Path? = null
    protected var recording = false

    /** Lines that go on from where the last one ended. */
    private var chain: Path? = null
    private var mask: Triple<Bitmap, RectF, Bitmap>? = null
    /** Light that was put on the ground, for a picture that takes away what is too much of it. */
    private var light: Pair<Bitmap, RectF>? = null

    abstract fun run()

    fun play(canvas: Canvas, w: Float, h: Float) {
        c = canvas
        start(w, h)
        level = c.save()
        runCatching { run() }
        flush()
        c.restoreToCount(level)
    }

    abstract fun start(w: Float, h: Float)

    // --- places

    private var known: Matrix? = null
    protected fun moved() { known = null }

    protected fun matrix(): Matrix = known ?: Matrix(s.world).apply {
        postTranslate(-s.winX, -s.winY)
        val (kx, ky) = unit()
        postScale(kx, ky)
        postTranslate(s.outX, s.outY)
        postConcat(page)
    }.also { known = it }

    /** How many dots of the machine a unit of the drawing has. */
    protected open fun unit(): Pair<Float, Float> = (if (s.winW == 0f) 1f else s.outW / s.winW) to (if (s.winH == 0f) 1f else s.outH / s.winH)

    protected fun at(x: Float, y: Float): FloatArray = floatArrayOf(x, y).also { matrix().mapPoints(it) }

    /** The mean of how much the drawing is enlarged in both directions. */
    private fun scale(): Float = FloatArray(9).also { matrix().getValues(it) }.let { v -> sqrt(abs(v[0] * v[4] - v[1] * v[3])) }

    // --- state

    protected fun save() { flush(); saved += s.copy() }

    protected fun restore(n: Int) {
        flush()
        val i = if (n < 0) saved.size + n else n - 1
        if (i !in saved.indices) return
        s = saved[i]
        while (saved.size > i) saved.removeAt(saved.lastIndex)
        moved()
        clipped()
    }

    /** What [draw] shows is put together first and goes onto the canvas as a whole. */
    protected fun together(draw: () -> Unit) {
        flush()
        val outer = level
        val layer = c.saveLayer(null, null)
        level = c.save()
        draw()
        flush()
        c.restoreToCount(layer)
        level = outer
        clipped()
    }

    private fun clipped() {
        c.restoreToCount(level)
        level = c.save()
        s.clip?.let { c.clipPath(it) }
    }

    /** Mode: 1 what both have, 2 both together, 4 without the new one, 5 only the new one. */
    protected fun clip(with: Path?, mode: Int) {
        flush()
        val old = s.clip
        s.clip = when {
            with == null -> if (mode == 5) null else old
            mode == 5 || old == null && mode == 1 -> Path(with)
            old == null && mode == 4 -> Path().apply { addRect(0f, 0f, c.width.toFloat(), c.height.toFloat(), Path.Direction.CW); op(with, Path.Op.DIFFERENCE) }
            old == null -> null
            else -> Path(old).apply { op(with, when (mode) { 1 -> Path.Op.INTERSECT; 2 -> Path.Op.UNION; 3 -> Path.Op.XOR; else -> Path.Op.DIFFERENCE }) }
        }
        clipped()
    }

    // --- lines and areas

    private fun Paint.mix() = apply { when (s.rop) { 9 -> xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY); 15 -> xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN) } }

    protected fun strokePaint(): Paint? {
        val p = s.pen ?: return null
        val kind = p.style and 0xF
        if (kind == 5 || s.rop == 11) return null
        val w = max(p.width * scale(), max(0.8f, min(c.width, c.height) / 700f))
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = p.color
            strokeWidth = w
            strokeCap = when (p.style and 0xF00) { 0x100 -> Paint.Cap.SQUARE; 0x200 -> Paint.Cap.BUTT; else -> Paint.Cap.ROUND }
            strokeJoin = when (p.style and 0xF000) { 0x1000 -> Paint.Join.BEVEL; 0x2000 -> Paint.Join.MITER; else -> Paint.Join.ROUND }
            val dash = when (kind) {
                1 -> floatArrayOf(3f, 1f)
                2 -> floatArrayOf(1f, 1f)
                3 -> floatArrayOf(3f, 1f, 1f, 1f)
                4 -> floatArrayOf(3f, 1f, 1f, 1f, 1f, 1f)
                7 -> p.dashes?.takeIf { it.size >= 2 && it.all { d -> d >= 0f } && it.sum() > 0f }?.let { if (it.size % 2 == 0) it else it + it }
                else -> null
            }
            if (dash != null) {
                strokeCap = Paint.Cap.BUTT
                val k = if (kind == 7) max(scale(), 0.01f) else max(w, 3f)
                pathEffect = DashPathEffect(FloatArray(dash.size) { max(dash[it] * k, 0.1f) }, 0f)
            }
            mix()
        }
    }

    protected fun fill(brush: Brush?): Paint? {
        if (brush == null || s.rop == 11) return null
        return Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            color = brush.color
            val tile = brush.image ?: brush.hatch.takeIf { it >= 0 }?.let { hatch(it, brush.color, if (s.opaque) s.paper else Color.TRANSPARENT) }
            if (tile != null) shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
                val k = max(1f, min(c.width, c.height) / 500f)
                setLocalMatrix(Matrix().apply { setScale(k, k) })
            }
            mix()
        }
    }

    private fun hatch(kind: Int, front: Int, back: Int) = Bitmap.createBitmap(
        IntArray(64) { i ->
            val (x, y) = i % 8 to i / 8
            if (when (kind) { 0 -> y == 4; 1 -> x == 4; 2 -> x == y; 3 -> x + y == 7; 4 -> x == 4 || y == 4; else -> x == y || x + y == 7 }) front else back
        },
        8, 8, Bitmap.Config.ARGB_8888,
    )

    protected fun shape(p: Path, fill: Boolean = true, stroke: Boolean = true) {
        if (recording) { path?.addPath(p); return }
        flush()
        if (fill) { p.fillType = if (s.winding) Path.FillType.WINDING else Path.FillType.EVEN_ODD; fill(s.brush)?.let { c.drawPath(p, it) } }
        if (stroke) strokePaint()?.let { c.drawPath(p, it) }
    }

    /** Points one after the other as pairs of numbers of the drawing. */
    protected fun lines(p: FloatArray, close: Boolean, into: Path = Path()): Path {
        if (p.size < 2) return into
        matrix().mapPoints(p)
        into.moveTo(p[0], p[1])
        for (i in 2 until p.size - 1 step 2) into.lineTo(p[i], p[i + 1])
        if (close) into.close()
        return into
    }

    protected fun curves(p: FloatArray): Path {
        val out = Path()
        if (p.size < 2) return out
        matrix().mapPoints(p)
        out.moveTo(p[0], p[1])
        for (i in 2 until p.size - 5 step 6) out.cubicTo(p[i], p[i + 1], p[i + 2], p[i + 3], p[i + 4], p[i + 5])
        return out
    }

    protected fun moveTo(x: Float, y: Float) {
        s.x = x
        s.y = y
        val (a, b) = at(x, y)
        if (recording) path?.moveTo(a, b) else chain?.moveTo(a, b)
    }

    protected fun lineTo(x: Float, y: Float) {
        val (a, b) = at(x, y)
        val p = if (recording) path ?: return else chain ?: Path().also { val (u, v) = at(s.x, s.y); it.moveTo(u, v); chain = it }
        if (p.isEmpty) { val (u, v) = at(s.x, s.y); p.moveTo(u, v) }
        p.lineTo(a, b)
        s.x = x
        s.y = y
    }

    /** Goes on from where the drawing is, with straight lines or curves. */
    protected fun goOn(p: FloatArray, curved: Boolean) {
        if (p.size < 2) return
        val whole = floatArrayOf(s.x, s.y) + p
        s.x = p[p.size - 2]
        s.y = p[p.size - 1]
        val all = if (curved) curves(whole) else lines(whole, false)
        if (!recording) { shape(all, fill = false); return }
        val into = path ?: return
        if (into.isEmpty) into.addPath(all) else if (curved) for (i in 2 until whole.size - 5 step 6) into.cubicTo(whole[i], whole[i + 1], whole[i + 2], whole[i + 3], whole[i + 4], whole[i + 5])
        else for (i in 2 until whole.size - 1 step 2) into.lineTo(whole[i], whole[i + 1])
    }

    /** Draws what is still waiting: a chain of lines, or a mask that no picture came for. */
    protected fun flush() {
        chain?.let { p -> chain = null; strokePaint()?.let { c.drawPath(p, it) } }
        light?.let { (dots, at) -> light = null; c.drawBitmap(holes(dots, dots, inside = true), null, at, Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN) }) }
        mask?.let { (_, at, original) -> mask = null; c.drawBitmap(original, null, at, Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY) }) }
    }

    protected fun box(l: Float, t: Float, r: Float, b: Float) = lines(floatArrayOf(l, t, r, t, r, b, l, b), true)

    protected fun oval(l: Float, t: Float, r: Float, b: Float) = Path().apply { addOval(RectF(min(l, r), min(t, b), max(l, r), max(t, b)), Path.Direction.CW); transform(matrix()) }

    protected fun rounded(l: Float, t: Float, r: Float, b: Float, w: Float, h: Float) =
        Path().apply { addRoundRect(RectF(min(l, r), min(t, b), max(l, r), max(t, b)), abs(w) / 2, abs(h) / 2, Path.Direction.CW); transform(matrix()) }

    /** Part of an ellipse; [kind] 0 is only the line, 1 with a line between its ends, 2 with lines to the middle. */
    protected fun arc(l: Float, t: Float, r: Float, b: Float, x1: Float, y1: Float, x2: Float, y2: Float, kind: Int): Path {
        val o = RectF(min(l, r), min(t, b), max(l, r), max(t, b))
        if (o.width() <= 0f || o.height() <= 0f) return Path()
        fun angle(x: Float, y: Float) = (atan2((y - o.centerY()) / o.height(), (x - o.centerX()) / o.width()) * 180 / PI).toFloat()
        val from = angle(x1, y1)
        val to = angle(x2, y2)
        val upsideDown = FloatArray(9).also { matrix().getValues(it) }.let { v -> v[0] * v[4] - v[1] * v[3] < 0 }
        val sweep = if (upsideDown) (to - from).mod(360f).let { if (it == 0f) 360f else it } else -(from - to).mod(360f).let { if (it == 0f) 360f else it }
        return Path().apply {
            if (kind == 2) { moveTo(o.centerX(), o.centerY()); arcTo(o, from, sweep, false); close() }
            else if (abs(sweep) >= 359.9f) addOval(o, Path.Direction.CW)
            else { arcTo(o, from, sweep, true); if (kind == 1) close() }
            transform(matrix())
        }
    }

    // --- letters

    protected fun letters(height: Int, weight: Int, italic: Boolean, underline: Boolean, strike: Boolean, turned: Int, charset: Int, name: String) =
        Letters(height.toFloat(), turned / 10f, Typesetter.Face.of(RunLook(font = name.ifBlank { "Arial" }, bold = weight >= 600, italic = italic)), name, underline, strike, charset)

    /** [steps] is how far it is from each letter to the next, [wide] how much room all of them take. */
    protected fun text(raw: String, x: Float, y: Float, steps: FloatArray?, options: Int, area: RectF?, wide: Float? = null) {
        flush()
        if (options and 2 != 0 && area != null) c.drawPath(box(area.left, area.top, area.right, area.bottom), Paint().apply { color = s.paper })
        val f = s.letters ?: letters(-12, 400, false, false, false, 0, 0, "Arial")
        val symbols = f.charset == 2 || f.name.lowercase().let { "wingdings" in it || it == "symbol" }
        val signs = if (symbols) raw.map { Symbols.show(f.name, "%X".format(it.code)) } else raw.map { it.toString() }
        val text = signs.joinToString("").replace('\t', ' ').trimEnd('\u0000')
        if (text.isEmpty()) return
        val v = FloatArray(9).also { matrix().getValues(it) }
        val sx = hypot(v[0], v[3])
        val sy = hypot(v[1], v[4])
        val em = when { f.height < 0 -> -f.height; f.height > 0 -> f.height / (f.face.ascent + f.face.descent); else -> 12f }
        val px = em * sy
        if (px < 0.3f || px > 20000f) return
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
            typeface = f.face.typeface
            textSize = px
            textScaleX = f.face.wide * if (sy > 0f) (sx / sy).coerceIn(0.2f, 5f) else 1f
            color = s.ink
            isUnderlineText = f.underline
            isStrikeThruText = f.strike
        }
        val goesOn = s.align and 1 != 0
        val (u, w) = if (goesOn) at(s.x, s.y) else at(x, y)
        val dist = steps?.takeIf { it.size >= signs.size && !symbols || it.size == signs.size }
        val natural = paint.measureText(text)
        val width = dist?.let { d -> var sum = 0f; for (i in signs.indices) sum += d[i]; sum * sx }?.takeIf { it > 0f } ?: wide?.let { it * sx } ?: natural
        val angle = atan2(v[3], v[0]) * 180 / PI.toFloat() - f.turned
        c.save()
        if (options and 4 != 0 && area != null) c.clipPath(box(area.left, area.top, area.right, area.bottom))
        c.translate(u, w)
        if (abs(angle) > 0.05f) c.rotate(angle)
        val left = when (s.align and 6) { 6 -> -width / 2; 2 -> -width; else -> 0f }
        val base = when (s.align and 24) { 24 -> 0f; 8 -> -f.face.descent * px; else -> f.face.ascent * px }
        if (s.opaque && options and 2 == 0) c.drawRect(left, base - f.face.ascent * px, left + width, base + f.face.descent * px, Paint().apply { color = s.paper })
        // Scripts whose letters join are drawn in one go, all others where the file has put every letter.
        if (dist == null || text.any { it in '\u0590'..'\u0FFF' || it.isSurrogate() }) {
            if (width != natural && natural > 0f) paint.textScaleX *= (width / natural).coerceIn(0.5f, 2f)
            c.drawText(text, left, base, paint)
        } else {
            var a = left
            // Runs of letters that stand where they would stand anyway are not taken apart.
            var i = 0
            while (i < signs.size) {
                var j = i + 1
                var far = dist[i] * sx
                while (j < signs.size && abs(paint.measureText(text, i, min(j + 1, text.length)) - far - dist[j] * sx) < px * 0.04f) { far += dist[j] * sx; j++ }
                c.drawText(text, min(i, text.length), min(j, text.length), a, base, paint)
                a += far
                i = j
            }
        }
        c.restore()
        if (goesOn && sx > 0f) s.x += width / sx
    }

    /** Letters of one byte each, in the alphabet that the font is for. */
    protected fun decode(at: Int, n: Int): String {
        val bytes = b.b.copyOfRange(at, min(at + n, b.b.size))
        val name = when (s.letters?.charset) {
            2 -> "ISO-8859-1"; 128 -> "windows-31j"; 129 -> "x-windows-949"; 134 -> "GBK"; 136 -> "Big5"; 161 -> "windows-1253"; 162 -> "windows-1254"; 163 -> "windows-1258"
            177 -> "windows-1255"; 178 -> "windows-1256"; 186 -> "windows-1257"; 204 -> "windows-1251"; 222 -> "x-windows-874"; 238 -> "windows-1250"; else -> "windows-1252"
        }
        return String(bytes, runCatching { Charset.forName(name) }.getOrDefault(Charsets.ISO_8859_1))
    }

    // --- pictures made of dots

    /** The part of [image] that is asked for goes to the box at ([x], [y]). */
    protected fun image(image: Bitmap?, src: Rect?, x: Float, y: Float, w: Float, h: Float, rop: Int, opacity: Int = 255) {
        if (image == null) { pattern(x, y, w, h, rop); return }
        val before = mask
        mask = null
        val lit = light
        light = null
        chain?.let { flush() }
        val part = src?.let { r -> Rect(min(r.left, r.right).coerceIn(0, image.width), min(r.top, r.bottom).coerceIn(0, image.height), max(r.left, r.right).coerceIn(0, image.width), max(r.top, r.bottom).coerceIn(0, image.height)) }
            ?.takeIf { it.width() > 0 && it.height() > 0 } ?: Rect(0, 0, image.width, image.height)
        val shown = if (part.width() == image.width && part.height() == image.height) image else Bitmap.createBitmap(image, part.left, part.top, part.width(), part.height())
        val (a, t) = at(x, y)
        val (z, u) = at(x + w, y + h)
        val to = RectF(min(a, z), min(t, u), max(a, z), max(t, u))
        // A picture with holes comes in two parts: what stays of the ground, and then what is added to it.
        if (before != null && (rop == PAINT || rop == INVERT) && before.second.near(to)) {
            c.drawBitmap(holes(shown, before.first), null, to, Paint(Paint.FILTER_BITMAP_FLAG))
            return
        }
        // Or the ground becomes white first, and the picture with white around it leaves the rest as it was.
        if (lit != null && rop == AND && lit.second.near(to)) {
            c.drawBitmap(holes(shown, lit.first, inside = true), null, to, Paint(Paint.FILTER_BITMAP_FLAG))
            return
        }
        if (before != null || lit != null) { mask = before; light = lit; flush() }
        when (rop) {
            AND -> { mask = Triple(shown, to, shown); return }
            PAINT -> { light = shown to to; return }
            NOTHING -> return
        }
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            alpha = opacity
        }
        // Mirrored when the drawing asks for it with a negative size.
        c.save()
        if ((z < a) != (part.width() < 0) || (u < t)) c.scale(if (z < a) -1f else 1f, if (u < t) -1f else 1f, to.centerX(), to.centerY())
        c.drawBitmap(shown, null, to, paint)
        c.restore()
    }

    private fun RectF.near(o: RectF) = abs(left - o.left) < 2f && abs(top - o.top) < 2f && abs(right - o.right) < 2f && abs(bottom - o.bottom) < 2f

    /** [image] where [mask] is black, or white when it says what is [inside]. */
    private fun holes(image: Bitmap, mask: Bitmap, inside: Boolean = false): Bitmap {
        val w = image.width
        val h = image.height
        val m = if (mask.width == w && mask.height == h) mask else Bitmap.createScaledBitmap(mask, w, h, false)
        val a = IntArray(w * h).also { image.getPixels(it, 0, w, 0, 0, w, h) }
        val k = IntArray(w * h).also { m.getPixels(it, 0, w, 0, 0, w, h) }
        for (i in a.indices) a[i] = (a[i] and 0xFFFFFF) or ((if (inside) Color.green(k[i]) else 255 - Color.green(k[i])) shl 24)
        return Bitmap.createBitmap(a, w, h, Bitmap.Config.ARGB_8888)
    }

    protected fun pattern(x: Float, y: Float, w: Float, h: Float, rop: Int) {
        val paint = when (rop) {
            0x00F00021 -> fill(s.brush)
            0x00000042 -> Paint().apply { color = Color.BLACK }
            0x00FF0062 -> Paint().apply { color = Color.WHITE }
            else -> null
        } ?: return
        flush()
        c.drawPath(box(x, y, x + w, y + h), paint)
    }

    /** A bitmap as Windows keeps it: the head at [head], its dots at [dots]. */
    protected fun dib(head: Int, dots: Int, end: Int, alpha: Boolean = false, b: Bytes = this.b): Bitmap? = runCatching {
        val size = b.i32(head)
        val old = size == 12
        val w = if (old) b.u16(head + 4) else b.i32(head + 4)
        val rawH = if (old) b.u16(head + 6) else b.i32(head + 8)
        val h = abs(rawH)
        val bits = b.u16(head + if (old) 10 else 14)
        val packed = if (old) 0 else b.i32(head + 16)
        if (w <= 0 || h <= 0 || w.toLong() * h > 40_000_000L) return null
        if (packed == 4 || packed == 5) return BitmapFactory.decodeByteArray(b.b, dots, min(b.b.size, end) - dots)
        val masks = if (packed == 3) if (size >= 52) head + 40 else head + size else 0
        val table = head + size + if (packed == 3 && size == 40) 12 else 0
        val step = if (old) 3 else 4
        val used = if (old) 0 else b.i32(head + 32)
        val n = if (bits > 8) 0 else if (used in 1..256) used else 1 shl bits
        val colors = IntArray(256) { if (it < n && table + it * step + 2 < b.b.size) Color.rgb(b.u8(table + it * step + 2), b.u8(table + it * step + 1), b.u8(table + it * step)) else Color.BLACK }
        val from = if (dots >= 0) dots else table + n * step
        val out = IntArray(w * h)
        if (packed == 1 || packed == 2) unpack(b, out, w, h, from, min(end, b.b.size), colors, packed == 2)
        else {
            val row = (w * bits + 31) / 32 * 4
            val (r, g, u) = if (packed == 3) Triple(b.i32(masks), b.i32(masks + 4), b.i32(masks + 8)) else if (bits == 16) Triple(0x7C00, 0x3E0, 0x1F) else Triple(0xFF0000, 0xFF00, 0xFF)
            fun part(v: Int, mask: Int): Int { if (mask == 0) return 0; val low = Integer.numberOfTrailingZeros(mask); val most = mask ushr low; return ((v and mask) ushr low) * 255 / most }
            for (y in 0 until h) {
                val line = from + (if (rawH > 0) h - 1 - y else y) * row
                if (line + row > b.b.size) continue
                for (x in 0 until w) out[y * w + x] = when (bits) {
                    1 -> colors[b.u8(line + x / 8) shr (7 - x % 8) and 1]
                    4 -> colors[b.u8(line + x / 2) shr (if (x % 2 == 0) 4 else 0) and 15]
                    8 -> colors[b.u8(line + x)]
                    16 -> b.u16(line + x * 2).let { Color.rgb(part(it, r), part(it, g), part(it, u)) }
                    24 -> Color.rgb(b.u8(line + x * 3 + 2), b.u8(line + x * 3 + 1), b.u8(line + x * 3))
                    else -> b.i32(line + x * 4).let { v ->
                        if (!alpha) Color.rgb(part(v, r), part(v, g), part(v, u))
                        else (v ushr 24).let { a -> if (a == 0) 0 else Color.argb(a, min(255, (v shr 16 and 255) * 255 / a), min(255, (v shr 8 and 255) * 255 / a), min(255, (v and 255) * 255 / a)) }
                    }
                }
            }
        }
        Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }.getOrNull()

    /** Dots that are written down as how often each of them comes. */
    private fun unpack(b: Bytes, out: IntArray, w: Int, h: Int, from: Int, end: Int, colors: IntArray, four: Boolean) {
        var p = from
        var x = 0
        var y = h - 1
        fun put(c: Int) { if (x in 0 until w && y in 0 until h) out[y * w + x] = colors[c]; x++ }
        while (p + 1 < end && y >= 0) {
            val n = b.u8(p)
            val v = b.u8(p + 1)
            p += 2
            if (n > 0) { for (i in 0 until n) put(if (four) if (i % 2 == 0) v shr 4 else v and 15 else v); continue }
            when (v) {
                0 -> { x = 0; y-- }
                1 -> return
                2 -> { x += b.u8(p); y -= b.u8(p + 1); p += 2 }
                else -> {
                    for (i in 0 until v) put(if (four) b.u8(p + i / 2).let { if (i % 2 == 0) it shr 4 else it and 15 } else b.u8(p + i))
                    val used = if (four) (v + 1) / 2 else v
                    p += used + used % 2
                }
            }
        }
    }

    protected companion object {
        const val COPY = 0x00CC0020
        const val AND = 0x008800C6
        const val PAINT = 0x00EE0086
        const val INVERT = 0x00660046
        const val NOTHING = 0x00AA0029
    }
}
