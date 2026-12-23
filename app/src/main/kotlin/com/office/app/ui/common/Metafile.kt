package com.office.app.ui.common

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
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
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pictures that are written down as drawing commands of Windows: enhanced metafiles (.emf) and those from before (.wmf). Old
 * documents are full of them, above all of charts, logos and clip art. They have no dots of their own, so they are drawn as
 * large as they are needed.
 */
object Metafile {

    fun isOne(bytes: ByteArray): Boolean = plain(bytes) != null

    /** Width and height in points. */
    fun size(bytes: ByteArray): Pair<Float, Float>? = plain(bytes)?.let { b -> runCatching { (if (isEnhanced(b)) Enhanced(b) else Windows(b)).size }.getOrNull() }

    /** The picture, [side] dots along its longer side. What nobody understands is left out. */
    fun draw(bytes: ByteArray, side: Int): Bitmap? {
        val b = plain(bytes) ?: return null
        return runCatching {
            val player = if (isEnhanced(b)) Enhanced(b) else Windows(b)
            val (w, h) = player.size
            if (!(w > 0f && h > 0f)) return null
            val scale = side / max(w, h)
            val out = Bitmap.createBitmap((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            player.play(Canvas(out), out.width.toFloat(), out.height.toFloat())
            out
        }.getOrNull()
    }

    private fun plain(b: ByteArray): ByteArray? {
        if (b.size > 4 && b[0] == 0x1F.toByte() && b[1] == 0x8B.toByte()) {
            // .emz and .wmz are the same, packed.
            return runCatching { GZIPInputStream(b.inputStream()).use { it.readBytes() } }.getOrNull()?.takeIf { isEnhanced(it) || isWindows(it) }
        }
        return b.takeIf { isEnhanced(it) || isWindows(it) }
    }

    private fun isEnhanced(b: ByteArray) = b.size > 100 && Bytes(b).let { it.i32(0) == 1 && it.i32(40) == 0x464D4520 }
    private fun isWindows(b: ByteArray) = b.size > 26 && Bytes(b).let { it.i32(0) == PLACED || (it.u16(0) == 1 || it.u16(0) == 2) && it.u16(2) == 9 && (it.u16(4) == 0x300 || it.u16(4) == 0x100) }

    private const val PLACED = 0x9AC6CDD7.toInt()

    private class Bytes(val b: ByteArray) {
        fun u8(at: Int) = b[at].toInt() and 0xFF
        fun u16(at: Int) = u8(at) or (u8(at + 1) shl 8)
        fun i16(at: Int) = u16(at).toShort().toInt()
        fun i32(at: Int) = u16(at) or (u16(at + 2) shl 16)
        fun f32(at: Int) = Float.fromBits(i32(at))
        fun color(at: Int) = Color.rgb(u8(at), u8(at + 1), u8(at + 2))
    }

    // --- what is drawn with ------------------------------------------------------------------------

    private class Pen(val color: Int, val width: Float, val style: Int, val dashes: FloatArray? = null)

    private class Brush(val color: Int, val hatch: Int = -1, val image: Bitmap? = null)

    private class Letters(val height: Float, val turned: Float, val face: Typesetter.Face, val name: String, val underline: Boolean, val strike: Boolean, val charset: Int)

    private class State(
        var winX: Float = 0f, var winY: Float = 0f, var winW: Float = 1f, var winH: Float = 1f,
        var outX: Float = 0f, var outY: Float = 0f, var outW: Float = 1f, var outH: Float = 1f,
        var mode: Int = 1, val world: Matrix = Matrix(),
        var pen: Pen? = Pen(Color.BLACK, 0f, 0), var brush: Brush? = Brush(Color.WHITE), var letters: Letters? = null,
        var ink: Int = Color.BLACK, var paper: Int = Color.WHITE, var opaque: Boolean = true, var align: Int = 0, var winding: Boolean = false, var rop: Int = 13,
        var x: Float = 0f, var y: Float = 0f, var clip: Path? = null,
    ) {
        fun copy() = State(winX, winY, winW, winH, outX, outY, outW, outH, mode, Matrix(world), pen, brush, letters, ink, paper, opaque, align, winding, rop, x, y, clip)
    }

    /** What both kinds have in common: the state of the drawing and how things get from there onto the canvas. */
    private abstract class Player(bytes: ByteArray) {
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

        protected fun text(raw: String, x: Float, y: Float, steps: FloatArray?, options: Int, area: RectF?) {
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
            val width = dist?.let { d -> var sum = 0f; for (i in signs.indices) sum += d[i]; sum * sx }?.takeIf { it > 0f } ?: natural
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
                if (dist != null && natural > 0f) paint.textScaleX *= (width / natural).coerceIn(0.5f, 2f)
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
            if (before != null) { mask = before; flush() }
            when (rop) {
                AND -> { mask = Triple(shown, to, shown); return }
                NOTHING -> return
            }
            val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                alpha = opacity
                if (rop == PAINT) xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
            }
            // Mirrored when the drawing asks for it with a negative size.
            c.save()
            if ((z < a) != (part.width() < 0) || (u < t)) c.scale(if (z < a) -1f else 1f, if (u < t) -1f else 1f, to.centerX(), to.centerY())
            c.drawBitmap(shown, null, to, paint)
            c.restore()
        }

        private fun RectF.near(o: RectF) = abs(left - o.left) < 2f && abs(top - o.top) < 2f && abs(right - o.right) < 2f && abs(bottom - o.bottom) < 2f

        private fun holes(image: Bitmap, mask: Bitmap): Bitmap {
            val w = image.width
            val h = image.height
            val m = if (mask.width == w && mask.height == h) mask else Bitmap.createScaledBitmap(mask, w, h, false)
            val a = IntArray(w * h).also { image.getPixels(it, 0, w, 0, 0, w, h) }
            val k = IntArray(w * h).also { m.getPixels(it, 0, w, 0, 0, w, h) }
            for (i in a.indices) a[i] = (a[i] and 0xFFFFFF) or ((255 - Color.green(k[i])) shl 24)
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
        protected fun dib(head: Int, dots: Int, end: Int, alpha: Boolean = false): Bitmap? = runCatching {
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
            if (packed == 1 || packed == 2) unpack(out, w, h, from, min(end, b.b.size), colors, packed == 2)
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
        private fun unpack(out: IntArray, w: Int, h: Int, from: Int, end: Int, colors: IntArray, four: Boolean) {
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

    // --- enhanced metafiles -------------------------------------------------------------------------

    private class Enhanced(bytes: ByteArray) : Player(bytes) {
        private val dotsX = b.i32(72).coerceAtLeast(1).toFloat()
        private val dotsY = b.i32(76).coerceAtLeast(1).toFloat()
        private val mmX = b.i32(80).coerceAtLeast(1).toFloat()
        private val mmY = b.i32(84).coerceAtLeast(1).toFloat()

        /** The place that is shown, in dots of the machine. */
        private val shown: RectF = RectF(b.i32(24) / 100f / mmX * dotsX, b.i32(28) / 100f / mmY * dotsY, b.i32(32) / 100f / mmX * dotsX, b.i32(36) / 100f / mmY * dotsY)
            .takeIf { it.width() > 0f && it.height() > 0f } ?: RectF(b.i32(8).toFloat(), b.i32(12).toFloat(), b.i32(16) + 1f, b.i32(20) + 1f)
        override val size = shown.width() / dotsX * mmX / 25.4f * 72 to shown.height() / dotsY * mmY / 25.4f * 72

        private val things = HashMap<Int, Any?>()

        override fun start(w: Float, h: Float) { page.setRectToRect(shown, RectF(0f, 0f, w, h), Matrix.ScaleToFit.FILL) }

        override fun unit(): Pair<Float, Float> {
            val perMm = dotsX / mmX to dotsY / mmY
            fun fixed(mm: Float) = mm * perMm.first to -mm * perMm.second
            return when (s.mode) {
                2 -> fixed(0.1f)
                3 -> fixed(0.01f)
                4 -> fixed(0.254f)
                5 -> fixed(0.0254f)
                6 -> fixed(25.4f / 1440)
                7 -> super.unit().let { (x, y) -> min(abs(x), abs(y)).let { k -> (if (x < 0) -k else k) to (if (y < 0) -k else k) } }
                8 -> super.unit()
                else -> 1f to 1f
            }
        }

        private fun points(at: Int, n: Int, small: Boolean): FloatArray {
            val size = if (small) 4 else 8
            val count = n.coerceIn(0, (b.b.size - at) / size)
            return FloatArray(count * 2) { if (small) b.i16(at + it * 2).toFloat() else b.i32(at + it * 4).toFloat() }
        }

        private fun many(at: Int, close: Boolean, small: Boolean) {
            val n = b.i32(at + 24).coerceIn(0, 100_000)
            val out = Path()
            var p = at + 32 + n * 4
            for (i in 0 until n) {
                val count = b.i32(at + 32 + i * 4)
                if (count < 0 || p > b.b.size) break
                lines(points(p, count, small), close, out)
                p += count * if (small) 4 else 8
            }
            shape(out, fill = close)
        }

        private fun form(at: Int) = Matrix().apply { setValues(floatArrayOf(b.f32(at), b.f32(at + 8), b.f32(at + 16), b.f32(at + 4), b.f32(at + 12), b.f32(at + 20), 0f, 0f, 1f)) }

        /** Areas are written down in dots of the machine. */
        private fun region(at: Int): Path {
            val n = b.i32(at + 8).coerceIn(0, 50_000)
            val out = Path()
            for (i in 0 until n) {
                val p = at + 32 + i * 16
                if (p + 16 > b.b.size) break
                out.addRect(b.i32(p).toFloat(), b.i32(p + 4).toFloat(), b.i32(p + 8).toFloat(), b.i32(p + 12).toFloat(), Path.Direction.CW)
            }
            out.transform(page)
            return out
        }

        private fun stock(n: Int): Any? = when (n) {
            0 -> Brush(Color.WHITE)
            1 -> Brush(Color.LTGRAY)
            2 -> Brush(Color.GRAY)
            3 -> Brush(Color.DKGRAY)
            4, 18 -> Brush(Color.BLACK)
            5 -> NO_BRUSH
            6 -> Pen(Color.WHITE, 0f, 0)
            7, 19 -> Pen(Color.BLACK, 0f, 0)
            8 -> Pen(0, 0f, 5)
            in 10..17 -> letters(-13, 400, false, false, false, 0, 0, if (n == 11 || n == 16) "Courier New" else "Arial")
            else -> null
        }

        private fun rect(at: Int, step: Float = 0f) = RectF(b.i32(at).toFloat(), b.i32(at + 4).toFloat(), b.i32(at + 8) - step, b.i32(at + 12) - step)

        override fun run() {
            var at = 0
            var n = 0
            while (at + 8 <= b.b.size && n++ < 2_000_000) {
                val type = b.i32(at)
                val size = b.i32(at + 4)
                if (size < 8 || at + size > b.b.size || type == 14) return
                // Damaged commands are left out.
                runCatching { record(type, at, size) }
                at += size
            }
        }

        private fun record(type: Int, at: Int, size: Int) {
            when (type) {
                2, 85 -> shape(curves(points(at + 28, b.i32(at + 24), type == 85)), fill = false)
                3, 86 -> shape(lines(points(at + 28, b.i32(at + 24), type == 86), true))
                4, 87 -> shape(lines(points(at + 28, b.i32(at + 24), type == 87), false), fill = false)
                5, 88 -> goOn(points(at + 28, b.i32(at + 24), type == 88), true)
                6, 89 -> goOn(points(at + 28, b.i32(at + 24), type == 89), false)
                7, 90 -> many(at, false, type == 90)
                8, 91 -> many(at, true, type == 91)
                9 -> { s.winW = b.i32(at + 8).toFloat(); s.winH = b.i32(at + 12).toFloat(); moved() }
                10 -> { s.winX = b.i32(at + 8).toFloat(); s.winY = b.i32(at + 12).toFloat(); moved() }
                11 -> { s.outW = b.i32(at + 8).toFloat(); s.outH = b.i32(at + 12).toFloat(); moved() }
                12 -> { s.outX = b.i32(at + 8).toFloat(); s.outY = b.i32(at + 12).toFloat(); moved() }
                17 -> { s.mode = b.i32(at + 8); moved() }
                18 -> { flush(); s.opaque = b.i32(at + 8) == 2 }
                19 -> { flush(); s.winding = b.i32(at + 8) == 2 }
                20 -> { flush(); s.rop = b.i32(at + 8) }
                22 -> s.align = b.i32(at + 8)
                24 -> s.ink = b.color(at + 8)
                25 -> { flush(); s.paper = b.color(at + 8) }
                26 -> s.clip?.let { old ->
                    val (x0, y0) = at(0f, 0f)
                    val (x1, y1) = at(b.i32(at + 8).toFloat(), b.i32(at + 12).toFloat())
                    clip(Path(old).apply { offset(x1 - x0, y1 - y0) }, 5)
                }
                27 -> moveTo(b.i32(at + 8).toFloat(), b.i32(at + 12).toFloat())
                29, 30 -> rect(at + 8).let { r -> clip(box(r.left, r.top, r.right, r.bottom), if (type == 30) 1 else 4) }
                31 -> { s.outW = s.outW * b.i32(at + 8) / b.i32(at + 12).coerceAtLeast(1); s.outH = s.outH * b.i32(at + 16) / b.i32(at + 20).coerceAtLeast(1); moved() }
                32 -> { s.winW = s.winW * b.i32(at + 8) / b.i32(at + 12).coerceAtLeast(1); s.winH = s.winH * b.i32(at + 16) / b.i32(at + 20).coerceAtLeast(1); moved() }
                33 -> save()
                34 -> restore(b.i32(at + 8))
                35 -> { flush(); s.world.set(form(at + 8)); moved() }
                36 -> {
                    flush()
                    when (b.i32(at + 32)) { 1 -> s.world.reset(); 2 -> s.world.preConcat(form(at + 8)); 3 -> s.world.postConcat(form(at + 8)); else -> s.world.set(form(at + 8)) }
                    moved()
                }
                37 -> {
                    flush()
                    val i = b.i32(at + 8)
                    when (val it = if (i < 0) stock(i and 0xFF) else things[i]) { is Pen -> s.pen = it; is Brush -> s.brush = it.takeIf { b -> b !== NO_BRUSH }; is Letters -> s.letters = it }
                }
                38 -> things[b.i32(at + 8)] = Pen(b.color(at + 24), abs(b.i32(at + 16)).toFloat(), b.i32(at + 12))
                39 -> things[b.i32(at + 8)] = when (b.i32(at + 12)) { 1 -> NO_BRUSH; 2 -> Brush(b.color(at + 16), hatch = b.i32(at + 20)); else -> Brush(b.color(at + 16)) }
                40 -> things.remove(b.i32(at + 8))
                42 -> rect(at + 8).let { r -> shape(oval(r.left, r.top, r.right, r.bottom)) }
                43 -> rect(at + 8).let { r -> shape(box(r.left, r.top, r.right, r.bottom)) }
                44 -> rect(at + 8).let { r -> shape(rounded(r.left, r.top, r.right, r.bottom, b.i32(at + 24).toFloat(), b.i32(at + 28).toFloat())) }
                45, 46, 47, 55 -> rect(at + 8).let { r ->
                    val p = points(at + 24, 2, false)
                    shape(arc(r.left, r.top, r.right, r.bottom, p[0], p[1], p[2], p[3], when (type) { 46 -> 1; 47 -> 2; else -> 0 }), fill = type == 46 || type == 47)
                    if (type == 55) { s.x = p[2]; s.y = p[3] }
                }
                41 -> {
                    val (x, y, r) = Triple(b.i32(at + 8).toFloat(), b.i32(at + 12).toFloat(), b.i32(at + 16).toFloat())
                    val (a, d) = b.f32(at + 20) to b.f32(at + 24)
                    val steps = max(2, (abs(d) / 5).toInt())
                    goOn(FloatArray((steps + 1) * 2) { i -> val w = (a + d * (i / 2) / steps) * PI / 180; if (i % 2 == 0) x + (r * cos(w)).toFloat() else y - (r * sin(w)).toFloat() }, false)
                }
                54 -> lineTo(b.i32(at + 8).toFloat(), b.i32(at + 12).toFloat())
                56, 92 -> draw(at, type == 92)
                59 -> { flush(); path = Path(); recording = true; val (x, y) = at(s.x, s.y); path!!.moveTo(x, y) }
                60 -> recording = false
                61 -> path?.close()
                62, 63, 64 -> { recording = false; path?.let { p -> path = null; shape(p, fill = type != 64, stroke = type != 62) } }
                67 -> { recording = false; path?.let { p -> path = null; p.fillType = if (s.winding) Path.FillType.WINDING else Path.FillType.EVEN_ODD; clip(p, b.i32(at + 8)) } }
                68 -> { recording = false; path = null }
                71 -> { flush(); (things[b.i32(at + 28)] as? Brush ?: (stock(b.i32(at + 28) and 0xFF) as? Brush))?.takeIf { it !== NO_BRUSH }?.let { br -> fill(br)?.let { c.drawPath(region(at + 32), it) } } }
                74 -> { flush(); fill(s.brush)?.let { c.drawPath(region(at + 28), it) } }
                75 -> clip(if (b.i32(at + 8) == 0) null else region(at + 16), b.i32(at + 12))
                76, 77, 78, 114, 116 -> {
                    val (x, y) = b.i32(at + 24).toFloat() to b.i32(at + 28).toFloat()
                    val (w, h) = b.i32(at + 32).toFloat() to b.i32(at + 36).toFloat()
                    val op = b.i32(at + 40)
                    val source = if (b.i32(at + 88) > 0) dib(at + b.i32(at + 84), at + b.i32(at + 92), at + size, alpha = type == 114 && op ushr 24 == 1) else null
                    val (sx, sy) = b.i32(at + 44) to b.i32(at + 48)
                    val (sw, sh) = if (type == 76 || type == 78) w.toInt() to h.toInt() else b.i32(at + 100) to b.i32(at + 104)
                    val part = Rect(sx, sy, sx + sw, sy + sh)
                    when (type) {
                        114 -> image(source, part, x, y, w, h, COPY, op shr 16 and 0xFF)
                        116 -> image(source?.without(b.color(at + 40)), part, x, y, w, h, COPY)
                        78 -> image(source, part, x, y, w, h, COPY)
                        else -> image(source, part, x, y, w, h, op)
                    }
                }
                80 -> {
                    val source = dib(at + b.i32(at + 48), at + b.i32(at + 56), at + size)
                    val (w, h) = b.i32(at + 40) to b.i32(at + 44)
                    image(source, null, b.i32(at + 24).toFloat(), b.i32(at + 28).toFloat(), w.toFloat(), h.toFloat(), COPY)
                }
                81 -> {
                    val source = if (b.i32(at + 52) > 0) dib(at + b.i32(at + 48), at + b.i32(at + 56), at + size) else null
                    val (sx, sy) = b.i32(at + 32) to b.i32(at + 36)
                    val (sw, sh) = b.i32(at + 40) to b.i32(at + 44)
                    // The source counts its rows from below.
                    val part = source?.let { val top = it.height - sy - sh; Rect(sx, top, sx + sw, top + sh) }
                    image(source, part, b.i32(at + 24).toFloat(), b.i32(at + 28).toFloat(), b.i32(at + 72).toFloat(), b.i32(at + 76).toFloat(), b.i32(at + 68))
                }
                82 -> {
                    val f = at + 12
                    val name = buildString { for (i in 0 until 32) { if (f + 28 + i * 2 + 1 >= at + size) break; val ch = b.u16(f + 28 + i * 2); if (ch == 0) break; append(ch.toChar()) } }
                    things[b.i32(at + 8)] = letters(b.i32(f), b.i32(f + 16), b.u8(f + 20) != 0, b.u8(f + 21) != 0, b.u8(f + 22) != 0, b.i32(f + 8), b.u8(f + 23), name)
                }
                83, 84 -> {
                    val p = at + 36
                    val n = b.i32(p + 8).coerceIn(0, (size - 8) / if (type == 84) 2 else 1)
                    val from = at + b.i32(p + 12)
                    val options = b.i32(p + 16)
                    if (options and 0x10 != 0) return
                    val text = if (type == 84) String(CharArray(n) { b.u16(from + it * 2).toChar() }) else decode(from, n)
                    val dx = b.i32(p + 36).takeIf { it > 0 && it + n * 4 <= size }?.let { d -> FloatArray(n) { b.i32(at + d + it * 4).toFloat() } }
                    text(text, b.i32(p).toFloat(), b.i32(p + 4).toFloat(), dx, options, rect(p + 20).takeIf { options and 6 != 0 })
                }
                108 -> {
                    val n = b.i32(at + 16).coerceIn(0, size)
                    val options = b.i32(at + 20)
                    var p = at + 36
                    val area = if (options and 0x100 == 0) rect(p).also { p += 16 } else null
                    val text = if (options and 0x200 != 0) decode(p, n) else String(CharArray(n) { b.u16(p + it * 2).toChar() })
                    text(text, b.i32(at + 8).toFloat(), b.i32(at + 12).toFloat(), null, options and 6, area)
                }
                93, 94 -> things[b.i32(at + 8)] = dib(at + b.i32(at + 16), at + b.i32(at + 24), at + size)?.let { Brush(Color.BLACK, image = it) } ?: Brush(Color.GRAY)
                95 -> {
                    val p = at + 28
                    val dashes = b.i32(p + 20).takeIf { it in 1..16 }?.let { n -> FloatArray(n) { b.i32(p + 24 + it * 4).toFloat() } }
                    things[b.i32(at + 8)] = Pen(b.color(p + 12), b.i32(p + 4).toFloat().let { if (b.i32(p) and 0x10000 == 0) 0f else it }, if (b.i32(p + 8) == 1) 5 else b.i32(p) and 0xFFFF, dashes)
                }
                118 -> gradient(at)
            }
        }

        private fun draw(at: Int, small: Boolean) {
            val n = b.i32(at + 24)
            val p = points(at + 28, n, small)
            matrix().mapPoints(p)
            val kinds = at + 28 + n * if (small) 4 else 8
            val out = Path()
            var i = 0
            while (i * 2 + 1 < p.size) {
                val kind = b.u8(kinds + i)
                when (kind and 6) {
                    6 -> out.moveTo(p[i * 2], p[i * 2 + 1])
                    2 -> out.lineTo(p[i * 2], p[i * 2 + 1])
                    4 -> { if (i * 2 + 5 >= p.size) break; out.cubicTo(p[i * 2], p[i * 2 + 1], p[i * 2 + 2], p[i * 2 + 3], p[i * 2 + 4], p[i * 2 + 5]); i += 2 }
                }
                if (b.u8(kinds + i) and 1 != 0) out.close()
                i++
            }
            shape(out, fill = false)
        }

        private fun gradient(at: Int) {
            flush()
            val corners = b.i32(at + 24)
            val n = b.i32(at + 28)
            val mode = b.i32(at + 32)
            fun place(i: Int) = (at + 36 + i.coerceIn(0, corners - 1) * 16).let { at(b.i32(it).toFloat(), b.i32(it + 4).toFloat()) }
            fun color(i: Int) = (at + 36 + i.coerceIn(0, corners - 1) * 16).let { Color.rgb(b.u16(it + 8) shr 8, b.u16(it + 10) shr 8, b.u16(it + 12) shr 8) }
            val list = at + 36 + corners * 16
            for (i in 0 until n.coerceIn(0, 10_000)) if (mode < 2) {
                val (p, q) = b.i32(list + i * 8) to b.i32(list + i * 8 + 4)
                val (x0, y0) = place(p)
                val (x1, y1) = place(q)
                val paint = Paint().apply { shader = if (mode == 0) LinearGradient(x0, 0f, x1, 0f, color(p), color(q), Shader.TileMode.CLAMP) else LinearGradient(0f, y0, 0f, y1, color(p), color(q), Shader.TileMode.CLAMP) }
                c.drawRect(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1), paint)
            } else {
                val k = IntArray(3) { b.i32(list + i * 12 + it * 4) }
                val mean = k.map(::color).let { l -> Color.rgb(l.sumOf { Color.red(it) } / 3, l.sumOf { Color.green(it) } / 3, l.sumOf { Color.blue(it) } / 3) }
                val t = Path().apply { place(k[0]).let { moveTo(it[0], it[1]) }; place(k[1]).let { lineTo(it[0], it[1]) }; place(k[2]).let { lineTo(it[0], it[1]) }; close() }
                c.drawPath(t, Paint().apply { color = mean })
            }
        }
    }

    // --- the older kind -----------------------------------------------------------------------------

    private class Windows(bytes: ByteArray) : Player(bytes) {
        private val placed = b.i32(0) == PLACED
        private val first = (if (placed) 22 else 0) + 18

        /** What the picture shows, in units of the drawing. */
        private val shown: RectF = if (placed) RectF(b.i16(6).toFloat(), b.i16(8).toFloat(), b.i16(10).toFloat(), b.i16(12).toFloat()) else window()
        private var wide = 1f
        private var high = 1f

        override val size: Pair<Float, Float> = run {
            val inch = if (placed) b.u16(14).takeIf { it > 0 } ?: 1440 else 1440
            abs(shown.width()) / inch * 72 to abs(shown.height()) / inch * 72
        }

        /** Things that were made, in the first free place each. */
        private val things = ArrayList<Any?>()

        private fun window(): RectF {
            var (x, y) = 0f to 0f
            var (w, h) = 0f to 0f
            each { f, p, _ ->
                if (f == 0x020B && x == 0f && y == 0f) { y = b.i16(p).toFloat(); x = b.i16(p + 2).toFloat() }
                if (f == 0x020C && w == 0f) { h = b.i16(p).toFloat(); w = b.i16(p + 2).toFloat() }
                true
            }
            return if (w == 0f || h == 0f) RectF(0f, 0f, 1000f, 1000f) else RectF(x, y, x + w, y + h)
        }

        private inline fun each(use: (Int, Int, Int) -> Boolean) {
            var at = first
            var n = 0
            while (at + 6 <= b.b.size && n++ < 2_000_000) {
                val size = b.i32(at) * 2
                val f = b.u16(at + 4)
                if (size < 6 || f == 0 || at + size > b.b.size) return
                if (!use(f, at + 6, at + size)) return
                at += size
            }
        }

        override fun start(w: Float, h: Float) {
            wide = w
            high = h
            s.winX = shown.left
            s.winY = shown.top
            s.winW = shown.width().let { if (it == 0f) 1f else it }
            s.winH = shown.height().let { if (it == 0f) 1f else it }
            s.outW = w
            s.outH = h
        }

        private fun keep(thing: Any?) { val free = things.indexOf(null); if (free >= 0) things[free] = thing else things += thing }

        private fun f(at: Int) = b.i16(at).toFloat()

        private fun points(at: Int, n: Int) = FloatArray(n.coerceIn(0, (b.b.size - at) / 4) * 2) { f(at + it * 2) }

        override fun run() = each { f, p, end -> runCatching { record(f, p, end) }; true }

        private fun record(type: Int, p: Int, end: Int) {
            when (type) {
                0x020B -> { s.winY = f(p); s.winX = f(p + 2); moved() }
                0x020C -> { s.winH = f(p); s.winW = f(p + 2); moved() }
                0x020F -> { s.winY += f(p); s.winX += f(p + 2); moved() }
                0x0410 -> { s.winH = s.winH * f(p + 2) / f(p).let { if (it == 0f) 1f else it }; s.winW = s.winW * f(p + 6) / f(p + 4).let { if (it == 0f) 1f else it }; moved() }
                0x0412 -> { s.outH = s.outH * f(p + 2) / f(p).let { if (it == 0f) 1f else it }; s.outW = s.outW * f(p + 6) / f(p + 4).let { if (it == 0f) 1f else it }; moved() }
                0x0102 -> { flush(); s.opaque = b.u16(p) == 2 }
                0x0104 -> { flush(); s.rop = b.u16(p) }
                0x0106 -> { flush(); s.winding = b.u16(p) == 2 }
                0x012E -> s.align = b.u16(p)
                0x0209 -> s.ink = b.color(p)
                0x0201 -> { flush(); s.paper = b.color(p) }
                0x0213 -> lineTo(f(p + 2), f(p))
                0x0214 -> moveTo(f(p + 2), f(p))
                0x0415, 0x0416 -> clip(box(f(p + 6), f(p + 4), f(p + 2), f(p)), if (type == 0x0416) 1 else 4)
                0x0817, 0x0830, 0x081A -> shape(
                    arc(f(p + 14), f(p + 12), f(p + 10), f(p + 8), f(p + 6), f(p + 4), f(p + 2), f(p), when (type) { 0x0830 -> 1; 0x081A -> 2; else -> 0 }), fill = type != 0x0817,
                )
                0x0418 -> shape(oval(f(p + 6), f(p + 4), f(p + 2), f(p)))
                0x041B -> shape(box(f(p + 6), f(p + 4), f(p + 2), f(p)))
                0x061C -> shape(rounded(f(p + 10), f(p + 8), f(p + 6), f(p + 4), f(p + 2), f(p)))
                0x001E -> save()
                0x0127 -> restore(b.i16(p))
                0x041F -> { flush(); val (x, y) = at(f(p + 6), f(p + 4)); c.drawRect(x, y, x + 1, y + 1, Paint().apply { color = b.color(p) }) }
                0x0324 -> shape(lines(points(p + 2, b.i16(p)), true))
                0x0325 -> shape(lines(points(p + 2, b.i16(p)), false), fill = false)
                0x0538 -> {
                    val n = b.u16(p)
                    val out = Path()
                    var q = p + 2 + n * 2
                    for (i in 0 until n) { val count = b.u16(p + 2 + i * 2); lines(points(q, count), true, out); q += count * 4 }
                    shape(out)
                }
                0x012D -> { flush(); when (val it = things.getOrNull(b.u16(p))) { is Pen -> s.pen = it; is Brush -> s.brush = it.takeIf { b -> b !== NO_BRUSH }; is Letters -> s.letters = it; is Path -> clip(it, 5) } }
                0x012C -> clip((things.getOrNull(b.u16(p)) as? Path), 5)
                0x01F0 -> if (b.u16(p) < things.size) things[b.u16(p)] = null
                0x02FA -> keep(Pen(b.color(p + 6), abs(f(p + 2)), b.u16(p)))
                0x02FC -> keep(when (b.u16(p)) { 1 -> NO_BRUSH; 2 -> Brush(b.color(p + 2), hatch = b.u16(p + 6)); else -> Brush(b.color(p + 2)) })
                0x02FB -> {
                    var n = p + 18
                    while (n < end && n < p + 50 && b.b[n] != 0.toByte()) n++
                    keep(letters(b.i16(p), b.i16(p + 8), b.u8(p + 10) != 0, b.u8(p + 11) != 0, b.u8(p + 12) != 0, b.i16(p + 4), b.u8(p + 13), String(b.b, p + 18, n - p - 18, Charsets.ISO_8859_1)))
                }
                0x00F7 -> keep(Unit)
                0x06FF -> keep(Path().apply { addRect(f(p + 14), f(p + 16), f(p + 18), f(p + 20), Path.Direction.CW); transform(matrix()) })
                0x0142, 0x01F9 -> keep((if (type == 0x0142) dib(p + 4, -1, end) else null)?.let { Brush(Color.BLACK, image = it) } ?: Brush(Color.GRAY))
                0x0521 -> {
                    val n = b.i16(p).coerceAtLeast(0)
                    val q = p + 2 + n + n % 2
                    text(decode(p + 2, n), f(q + 2), f(q), null, 0, null)
                }
                0x0A32 -> {
                    val n = b.i16(p + 4).coerceAtLeast(0)
                    val options = b.u16(p + 6)
                    var q = p + 8
                    val area = if (options and 6 != 0) RectF(f(q), f(q + 2), f(q + 4), f(q + 6)).also { q += 8 } else null
                    if (options and 0x10 != 0) return
                    val string = decode(q, n)
                    q += n + n % 2
                    // Two bytes may make one letter; the steps are counted in bytes then.
                    val dx = if (q + n * 2 <= end && string.length == n && n > 0) FloatArray(n) { f(q + it * 2) } else null
                    text(string, f(p + 2), f(p), dx, options, area)
                }
                0x061D -> pattern(f(p + 10), f(p + 8), f(p + 6), f(p + 4), b.i32(p))
                0x0940, 0x0922 -> {
                    if (end - p <= 18) pattern(f(p + 16), f(p + 14), f(p + 12), f(p + 10), b.i32(p))
                    else if (type == 0x0940) image(dib(p + 16, -1, end), part(p + 6, p + 4, p + 10, p + 8), f(p + 14), f(p + 12), f(p + 10), f(p + 8), b.i32(p))
                }
                0x0B41 -> if (end - p > 24) image(dib(p + 20, -1, end), part(p + 10, p + 8, p + 6, p + 4), f(p + 18), f(p + 16), f(p + 14), f(p + 12), b.i32(p))
                0x0F43 -> dib(p + 22, -1, end).let { image(it, it?.let { i -> fromBelow(i, p + 12, p + 10, p + 8, p + 6) }, f(p + 20), f(p + 18), f(p + 16), f(p + 14), b.i32(p)) }
                0x0D33 -> image(dib(p + 18, -1, end), null, f(p + 16), f(p + 14), f(p + 12), f(p + 10), COPY)
            }
        }

        private fun part(x: Int, y: Int, w: Int, h: Int) = Rect(b.i16(x), b.i16(y), b.i16(x) + b.i16(w), b.i16(y) + b.i16(h))
        private fun fromBelow(i: Bitmap, x: Int, y: Int, w: Int, h: Int): Rect { val top = i.height - b.i16(y) - b.i16(h); return Rect(b.i16(x), top, b.i16(x) + b.i16(w), top + b.i16(h)) }
    }

    private val NO_BRUSH = Brush(0)

    private fun Bitmap.without(color: Int): Bitmap {
        val a = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }
        for (i in a.indices) if (a[i] == color) a[i] = 0
        return Bitmap.createBitmap(a, width, height, Bitmap.Config.ARGB_8888)
    }
}
