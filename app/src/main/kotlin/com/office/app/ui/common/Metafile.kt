package com.office.app.ui.common

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pictures that are written down as drawing commands: enhanced metafiles of Windows (.emf), those from before (.wmf) and the ones of
 * LibreOffice ([StarDrawing]). Old documents are full of them, above all of charts, logos and clip art. They have no dots of their own, so
 * they are drawn as large as they are needed.
 */
object Metafile {

    fun isOne(bytes: ByteArray): Boolean = plain(bytes) != null

    /** Width and height in points. */
    fun size(bytes: ByteArray): Pair<Float, Float>? = plain(bytes)?.let { b -> runCatching { player(b).size }.getOrNull() }

    /** The picture, [side] dots along its longer side. What nobody understands is left out. */
    fun draw(bytes: ByteArray, side: Int): Bitmap? {
        val b = plain(bytes) ?: return null
        return runCatching {
            val player = player(b)
            val (w, h) = player.size
            if (!(w > 0f && h > 0f)) return null
            val scale = side / max(w, h)
            val out = Bitmap.createBitmap((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            player.play(Canvas(out), out.width.toFloat(), out.height.toFloat())
            out
        }.getOrNull()
    }

    private fun player(b: ByteArray): MetafilePlayer = if (StarDrawing.isOne(b)) StarDrawing(b) else if (isEnhanced(b)) Enhanced(b) else Windows(b)

    private fun plain(b: ByteArray): ByteArray? {
        if (b.size > 4 && b[0] == 0x1F.toByte() && b[1] == 0x8B.toByte()) {
            // .emz and .wmz are the same, packed.
            return runCatching { GZIPInputStream(b.inputStream()).use { it.readBytes() } }.getOrNull()?.takeIf { isEnhanced(it) || isWindows(it) }
        }
        return b.takeIf { isEnhanced(it) || isWindows(it) || StarDrawing.isOne(it) }
    }

    private fun isEnhanced(b: ByteArray) = b.size > 100 && MetafilePlayer.Bytes(b).let { it.i32(0) == 1 && it.i32(40) == 0x464D4520 }
    private fun isWindows(b: ByteArray) = b.size > 26 && MetafilePlayer.Bytes(b).let { it.i32(0) == PLACED || (it.u16(0) == 1 || it.u16(0) == 2) && it.u16(2) == 9 && (it.u16(4) == 0x300 || it.u16(4) == 0x100) }

    private const val PLACED = 0x9AC6CDD7.toInt()

    // --- enhanced metafiles -------------------------------------------------------------------------

    private class Enhanced(bytes: ByteArray) : MetafilePlayer(bytes) {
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

    private class Windows(bytes: ByteArray) : MetafilePlayer(bytes) {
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

    private val NO_BRUSH = MetafilePlayer.Brush(0)

    private fun Bitmap.without(color: Int): Bitmap {
        val a = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }
        for (i in a.indices) if (a[i] == color) a[i] = 0
        return Bitmap.createBitmap(a, width, height, Bitmap.Config.ARGB_8888)
    }
}
