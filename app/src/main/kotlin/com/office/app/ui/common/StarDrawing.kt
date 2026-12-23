package com.office.app.ui.common

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import com.office.app.ui.slides.SlidePaints
import com.office.app.ui.slides.SlidePictures
import com.office.core.drawing.Fill
import com.office.core.drawing.StarGradient
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * Drawings of LibreOffice, OpenOffice and StarOffice (.svm). Every chart, formula and table in their files comes with one, for those who
 * cannot draw the thing itself.
 */
internal class StarDrawing(bytes: ByteArray) : MetafilePlayer(bytes) {
    private val whole = Head(0)

    override val size = whole.shown.width() * whole.wide * points(whole.unit) to whole.shown.height() * whole.high * points(whole.unit)

    /** Whether the last font said that it knows all languages. */
    private var everyLanguage = false

    /** What the drawing had at the time of every PUSH, and which part of it comes back. */
    private val marks = ArrayList<Pair<Int, State>>()

    override fun start(w: Float, h: Float) {
        page.setRectToRect(whole.shown, RectF(0f, 0f, w, h), Matrix.ScaleToFit.FILL)
        s.opaque = false
        s.mode = whole.unit
    }

    override fun run() = play(whole)

    /** The beginning of a drawing: how large it is, in which unit, and how many commands follow. */
    private inner class Head(at: Int) {
        val first = at + 12 + b.i32(at + 8)
        val unit: Int
        val wide: Float
        val high: Float
        val shown: RectF
        val count: Int

        init {
            val r = Reader(at + 16)
            var x = 0f
            var y = 0f
            var k = 1f to 1f
            unit = r.part { r.u16().also { x = r.float(); y = r.float(); k = r.share() to r.share(); if (r.u8() != 0) { x = 0f; y = 0f; k = 1f to 1f } } }
            wide = k.first
            high = k.second
            shown = RectF(x, y, x + r.float(), y + r.float())
            count = r.int()
        }
    }

    private inner class Reader(var at: Int) {
        fun u8() = b.u8(at).also { at++ }
        fun u16() = b.u16(at).also { at += 2 }
        fun int() = b.i32(at).also { at += 4 }
        fun float() = int().toFloat()
        fun share() = float().let { up -> int().let { if (it == 0) 1f else up / it } }

        /** Kept as how much one sees through it, red, green and blue. */
        fun color() = int().let { Color.argb(255 - (it ushr 24), it shr 16 and 255, it shr 8 and 255, it and 255) }

        /** Colours of gradients are written down in another way: one of sixteen, or all that there are. */
        fun named(): Int = u16().let { n -> if (n and 0x8000 != 0) Color.rgb(u16() shr 8, u16() shr 8, u16() shr 8) else NAMED.getOrElse(n) { Color.BLACK } }

        fun box() = RectF(float(), float(), float(), float())

        /** Something that says which version it is of and how long it is, so that one can go on behind it. */
        fun <T> part(read: (version: Int) -> T): T {
            val version = u16()
            val end = int().let { at + it }
            return read(version).also { at = end }
        }

        fun narrow(): String = u16().let { n -> String(b.b, at, n, NARROW).also { at += n } }

        /** Letters of one byte each, or of two when the font says that it knows all languages. */
        fun either(): String = if (!everyLanguage) narrow() else int().let { n -> String(b.b, at, n * 2, Charsets.UTF_16LE).also { at += n * 2 } }
        fun wide(): String = u16().let { n -> String(b.b, at, n * 2, Charsets.UTF_16LE).also { at += n * 2 } }
    }

    private fun play(head: Head) {
        var at = head.first
        var left = head.count
        while (left-- > 0 && at + 8 <= b.b.size) {
            val type = b.u16(at)
            if (type == 0) { at += 2; continue }
            val end = at + 8 + b.i32(at + 4)
            if (end < at + 8 || end > b.b.size) return
            // Damaged commands are left out.
            runCatching { act(type, b.u16(at + 2), Reader(at + 8)) }
            at = end
        }
    }

    // --- lines and areas

    /** The points of an outline, and for some which of them only bend the line. */
    private class Outline(val points: FloatArray, val kinds: ByteArray?)

    private fun plain(r: Reader) = Outline(FloatArray(r.u16() * 2) { r.float() }, null)

    private fun bent(r: Reader): Outline {
        val o = plain(r)
        if (r.u8() == 0) return o
        val n = o.points.size / 2
        return Outline(o.points, b.b.copyOfRange(r.at, r.at + n)).also { r.at += n }
    }

    private fun Path.add(o: Outline, close: Boolean) {
        val k = o.kinds
        val p = o.points
        if (k == null) { lines(p, close, this); return }
        if (p.isEmpty()) return
        matrix().mapPoints(p)
        moveTo(p[0], p[1])
        var i = 1
        while (i < k.size) {
            if (k[i].toInt() == BEND && i + 1 < k.size && k[i + 1].toInt() == BEND) {
                val e = if (i + 2 < k.size) i + 2 else 0
                cubicTo(p[i * 2], p[i * 2 + 1], p[i * 2 + 2], p[i * 2 + 3], p[e * 2], p[e * 2 + 1])
                i += 3
            } else { lineTo(p[i * 2], p[i * 2 + 1]); i++ }
        }
        if (close) close()
    }

    /** Several outlines, first with straight lines only, then those of them again that have bends. */
    private fun many(r: Reader, version: Int): Path {
        val all = MutableList(r.u16()) { plain(r) }
        if (version >= 2) repeat(r.u16()) { val i = r.u16(); val o = r.part { bent(r) }; if (i in all.indices) all[i] = o }
        return Path().also { p -> for (o in all) p.add(o, true) }
    }

    /** The colour of the lines with what else a single one says about itself. */
    private fun pen(r: Reader): Pen? = r.part { version ->
        val color = s.pen?.color
        val kind = r.u16()
        val width = r.float()
        val dashes = ArrayList<Float>()
        if (version >= 2) {
            val many = r.u16()
            val long = r.float()
            val dots = r.u16()
            val short = r.float()
            val gap = r.float()
            if (kind == 2) { repeat(min(many, 20)) { dashes += long; dashes += gap }; repeat(min(dots, 20)) { dashes += short; dashes += gap } }
        }
        val join = if (version >= 3) when (r.u16()) { 1, 2 -> 0x1000; 3 -> 0x2000; else -> 0 } else 0
        val cap = if (version >= 4) when (r.u16()) { 1 -> 0; 2 -> 0x100; else -> 0x200 } else 0x200
        if (color == null || kind == 0) null else Pen(color, width, join or cap or if (dashes.isEmpty()) 0 else 7, dashes.toFloatArray())
    }

    private fun stroke(p: Path, pen: Pen?) {
        val before = s.pen
        s.pen = pen
        shape(p, fill = false)
        s.pen = before
    }

    private fun gradient(r: Reader): (w: Double, h: Double) -> Fill.Gradient = r.part {
        val kind = KINDS.getOrNull(r.u16())
        val from = r.named()
        val to = r.named()
        val angle = r.u16() / 10.0
        val border = r.u16() / 100f
        val x = r.u16() / 100.0
        val y = r.u16() / 100.0
        fun strong(c: Int, share: Int) = Color.rgb(Color.red(c) * share / 100, Color.green(c) * share / 100, Color.blue(c) * share / 100).toLong() and 0xFFFFFFFF
        val stops = listOf(0f to strong(from, r.u16().coerceIn(0, 100)), 1f to strong(to, r.u16().coerceIn(0, 100)))
        return@part { w, h -> StarGradient.of(kind, angle, border.coerceIn(0f, 1f), x.coerceIn(0.0, 1.0), y.coerceIn(0.0, 1.0), stops, w, h) }
    }

    private fun colour(p: Path, g: (Double, Double) -> Fill.Gradient) {
        flush()
        val at = RectF().also { p.computeBounds(it, true) }
        if (at.isEmpty) return
        c.save()
        c.translate(at.left, at.top)
        SlidePaints(SlidePictures(0), 1f).fill(c, Path(p).apply { offset(-at.left, -at.top) }, g(at.width().toDouble(), at.height().toDouble()), at.width(), at.height())
        c.restore()
    }

    /** Lines across an area, in one, two or three directions. */
    private fun hatch(p: Path, r: Reader) = r.part {
        val kind = r.u16()
        val color = r.named()
        val k = FloatArray(9).also { matrix().getValues(it) }.let { v -> hypot(v[0], v[3]) }
        val gap = (r.float() * k).coerceAtLeast(2f)
        val turn = r.u16() / 10f
        val at = RectF().also { p.computeBounds(it, true) }
        val far = hypot(at.width(), at.height()) / 2
        if (far <= 0f || far / gap > 5000) return@part
        flush()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.STROKE; strokeWidth = (min(c.width, c.height) / 700f).coerceAtLeast(0.8f) }
        c.save()
        c.clipPath(p)
        for (way in listOf(0f, 90f, 45f).take(kind + 1)) {
            val a = -(turn + way) * PI.toFloat() / 180
            var d = -far
            while (d <= far) {
                val x = at.centerX() - sin(a) * d
                val y = at.centerY() + cos(a) * d
                c.drawLine(x - cos(a) * far, y - sin(a) * far, x + cos(a) * far, y + sin(a) * far, paint)
                d += gap
            }
        }
        c.restore()
    }

    /** An area made of bands with pieces next to each other, or of outlines. Null is everywhere. */
    private fun region(r: Reader): Path? = r.part { version ->
        r.u16()
        val out = Path()
        when (r.u16()) {
            0 -> return@part null
            1 -> return@part out
        }
        var top = 0f
        var bottom = 0f
        while (true) when (r.u16()) {
            0 -> { top = r.float(); bottom = r.float() + 1 }
            1 -> out.addPath(box(r.float(), top, r.float() + 1, bottom))
            else -> break
        }
        if (version >= 2 && r.u8() != 0) { out.rewind(); repeat(r.u16()) { out.add(plain(r), true) }; out.fillType = Path.FillType.EVEN_ODD }
        out
    }

    // --- letters

    private fun font(r: Reader) = r.part {
        val name = r.narrow()
        r.narrow()
        r.int()
        val height = abs(r.int())
        everyLanguage = r.u16() == 0xFFFF
        r.at += 4
        val weight = r.u16()
        val under = r.u16()
        val strike = r.u16()
        val italic = r.u16()
        r.at += 4
        val turned = r.u16().toShort().toInt()
        s.letters = letters(-height, if (weight >= 7) 700 else 400, italic in 1..2, under != 0 && under != 4, strike != 0 && strike != 3, turned, 1, name.substringBefore(';').trim())
    }

    /** The part of a text that is shown. Newer files repeat it in letters that every language has. */
    private fun words(r: Reader, version: Int, between: () -> Unit = {}, before: () -> Unit = {}): String {
        val old = r.either()
        before()
        val from = r.u16()
        val n = r.u16()
        between()
        val text = if (version >= 2) r.wide() else old
        return text.substring(from.coerceIn(0, text.length), (from + n).coerceIn(from.coerceIn(0, text.length), text.length))
    }

    // --- pictures made of dots

    /** A bitmap as it would stand in a file of its own. */
    private fun picture(r: Reader): Bitmap? {
        val at = r.at
        val head = at + 14
        val dots = at + b.i32(at + 10)
        val bits = b.u16(head + 14)
        val packed = b.i32(head + 16)
        if (packed == PACKED) {
            val n = b.i32(head + 40)
            val raw = ByteArray(b.i32(head + 44).coerceIn(0, 200_000_000))
            r.at = head + 52 + n
            val inflater = Inflater()
            try {
                inflater.setInput(b.b, head + 52, n)
                var done = 0
                while (done < raw.size) { val more = inflater.inflate(raw, done, raw.size - done); if (more <= 0) break; done += more }
            } finally { inflater.end() }
            val whole = b.b.copyOfRange(head, head + 40) + raw
            ByteBuffer.wrap(whole).order(ByteOrder.LITTLE_ENDIAN).putInt(16, b.i32(head + 48))
            return dib(0, -1, whole.size, b = Bytes(whole))
        }
        val high = abs(b.i32(head + 8))
        val length = if (packed == 0 || packed == 3) (b.i32(head + 4) * bits + 31) / 32 * 4 * high else b.i32(head + 20)
        r.at = dots + length
        return dib(head, dots, r.at)
    }

    /** A bitmap that can have parts one sees through. */
    private fun holed(r: Reader): Bitmap? {
        val image = picture(r)
        if (r.at + 9 > b.b.size || b.i32(r.at) != HOLES || b.i32(r.at + 4) != HOLES_TOO) return image
        r.at += 8
        val kind = r.u8()
        if (kind == 1) {
            val c = r.named()
            return image?.changed { if (it and 0xFFFFFF == c and 0xFFFFFF) 0 else it }
        }
        if (kind != 2) return image
        val mask = picture(r)
        if (image == null || mask == null) return image
        val m = if (mask.width == image.width && mask.height == image.height) mask else Bitmap.createScaledBitmap(mask, image.width, image.height, true)
        val holes = IntArray(m.width * m.height).also { m.getPixels(it, 0, m.width, 0, 0, m.width, m.height) }
        var i = 0
        return image.changed { (it and 0xFFFFFF) or ((255 - Color.green(holes[i++])) shl 24) }
    }

    private fun Bitmap.changed(dot: (Int) -> Int): Bitmap {
        val all = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }
        for (i in all.indices) all[i] = dot(all[i])
        return Bitmap.createBitmap(all, width, height, Bitmap.Config.ARGB_8888)
    }

    /** [how] 0 as large as it is, 1 in a box, 2 a part of it in a box. */
    private fun image(r: Reader, picture: Bitmap?, how: Int) {
        val x = r.float()
        val y = r.float()
        if (picture == null) return
        val dot = PIXEL / points(s.mode)
        val w = if (how > 0) r.float() else picture.width * dot
        val h = if (how > 0) r.float() else picture.height * dot
        val part = if (how < 2) null else { val l = r.int(); val t = r.int(); Rect(l, t, l + r.int(), t + r.int()) }
        image(picture, part, x, y, w, h, COPY)
    }

    // --- drawings within the drawing

    /** Shows the drawing that begins at [at] in a box. */
    private fun inner(at: Int, box: RectF, veil: ((Double, Double) -> Fill.Gradient)? = null) {
        val head = Head(at)
        if (head.shown.isEmpty || box.isEmpty) return
        if (marks.size > 200) return
        val area = box(box.left, box.top, box.right, box.bottom)
        fun show() {
            flush()
            val before = s
            val depth = marks.size
            s = before.copy()
            s.world.preConcat(Matrix().apply { setRectToRect(head.shown, box, Matrix.ScaleToFit.FILL) })
            s.mode = head.unit
            moved()
            marks += 0 to s
            play(head)
            flush()
            while (marks.size > depth) marks.removeAt(marks.lastIndex)
            s = before
            moved()
            clip(before.clip, 5)
        }
        if (veil == null) { show(); return }
        together {
            show()
            // Where the veil is white, nothing is left of what was drawn.
            val at = RectF().also { area.computeBounds(it, true) }
            val g = veil(at.width().toDouble(), at.height().toDouble())
            val holes = c.saveLayer(null, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) })
            colour(area) { _, _ -> g.copy(stops = g.stops.map { (at, color) -> at to ((color and 0xFF) shl 24) }) }
            c.restoreToCount(holes)
        }
    }

    // --- the commands

    private fun act(type: Int, version: Int, r: Reader) {
        when (type) {
            100 -> { val x = r.float(); val y = r.float(); val color = r.color(); flush(); val (u, v) = at(x, y); c.drawRect(u, v, u + 1, v + 1, Paint().apply { this.color = color }) }
            101 -> { val x = r.float(); val y = r.float(); stroke(lines(floatArrayOf(x, y, x + 0.01f, y), false), s.pen) }
            102 -> { val p = lines(floatArrayOf(r.float(), r.float(), r.float(), r.float()), false); stroke(p, if (version >= 2) pen(r) else s.pen) }
            103 -> r.box().let { shape(box(it.left, it.top, it.right, it.bottom)) }
            104 -> r.box().let { shape(rounded(it.left, it.top, it.right, it.bottom, r.float() * 2, r.float() * 2)) }
            105 -> r.box().let { shape(oval(it.left, it.top, it.right, it.bottom)) }
            106 -> r.box().let { shape(arc(it.left, it.top, it.right, it.bottom, r.float(), r.float(), r.float(), r.float(), 0), fill = false) }
            107 -> r.box().let { shape(arc(it.left, it.top, it.right, it.bottom, r.float(), r.float(), r.float(), r.float(), 2)) }
            108 -> r.box().let { shape(arc(it.left, it.top, it.right, it.bottom, r.float(), r.float(), r.float(), r.float(), 1)) }
            109 -> {
                var line = plain(r)
                val pen = if (version >= 2) pen(r) else s.pen
                if (version >= 3 && r.u8() != 0) line = r.part { bent(r) }
                stroke(Path().apply { add(line, false) }, pen)
            }
            110 -> {
                var line = plain(r)
                if (version >= 2 && r.u8() != 0) line = r.part { bent(r) }
                shape(Path().apply { add(line, true) })
            }
            111 -> shape(many(r, version))
            112 -> { val x = r.float(); val y = r.float(); text(words(r, version), x, y, null, 0, null) }
            113 -> {
                val x = r.float()
                val y = r.float()
                var ends = FloatArray(0)
                val text = words(r, version, between = { ends = FloatArray(r.int().coerceIn(0, 100_000)) { r.float() } })
                text(text, x, y, if (ends.size < text.length) null else FloatArray(text.length) { if (it == 0) ends[0] else ends[it] - ends[it - 1] }, 0, null)
            }
            114 -> { val x = r.float(); val y = r.float(); var wide = 0f; val text = words(r, version, before = { wide = r.float() }); text(text, x, y, null, 0, null, wide.takeIf { it > 0f }) }
            115 -> {
                val box = r.box()
                val old = r.either()
                val how = r.u16()
                val before = s.align
                s.align = (when { how and 0x20 != 0 -> 6; how and 0x40 != 0 -> 2; else -> 0 }) or if (how and 0x200 != 0) 8 else 0
                val y = when { how and 0x200 != 0 -> box.bottom; how and 0x100 != 0 -> box.centerY() - (s.letters?.let { -it.height * 0.58f } ?: 0f); else -> box.top }
                text(if (version >= 2) r.wide() else old, when { how and 0x20 != 0 -> box.centerX(); how and 0x40 != 0 -> box.right; else -> box.left }, y, null, 0, null)
                s.align = before
            }
            116, 117, 118 -> image(r, picture(r), type - 116)
            119, 120, 121 -> image(r, holed(r), type - 119)
            125 -> { val box = r.box(); colour(box(box.left, box.top, box.right, box.bottom), gradient(r)) }
            126 -> hatch(many(r, 1), r)
            128 -> { val area = region(r); clip(if (r.u8() != 0) area else null, 5) }
            129 -> r.box().let { clip(box(it.left, it.top, it.right + 1, it.bottom + 1), 1) }
            130 -> region(r)?.let { clip(it, 1) }
            131 -> { val m = FloatArray(9).also { matrix().getValues(it) }; val x = r.float(); val y = r.float(); s.clip?.let { clip(Path(it).apply { offset(m[0] * x + m[1] * y, m[3] * x + m[4] * y) }, 5) } }
            132 -> { flush(); val color = r.color(); s.pen = if (r.u8() != 0) Pen(color, 0f, 0) else null }
            133 -> { val color = r.color(); s.brush = if (r.u8() != 0) Brush(color) else null }
            134 -> s.ink = r.color()
            135 -> { s.paper = r.color(); s.opaque = r.u8() != 0 }
            136 -> s.align = when (r.u16()) { 1 -> 24; 2 -> 8; else -> 0 }
            137 -> map(r)
            138 -> font(r)
            139 -> { flush(); marks += r.u16() to s.copy() }
            140 -> pop()
            // Inverted things are only marks on the screen.
            141 -> s.rop = if (r.u16() == 4) 11 else 13
            142 -> {
                val area = many(r, 1)
                val left = 1 - r.u16().coerceIn(0, 100) / 100f
                fun thin(color: Int) = Color.argb((Color.alpha(color) * left).toInt(), Color.red(color), Color.green(color), Color.blue(color))
                val (pen, brush) = s.pen to s.brush
                s.pen = pen?.let { Pen(thin(it.color), 0f, 0) }
                s.brush = brush?.let { Brush(thin(it.color)) }
                shape(area)
                s.pen = pen
                s.brush = brush
            }
            143 -> {
                // PostScript, and a drawing for those who cannot read it.
                val n = r.part { r.u16(); r.int() }
                r.at += n
                val x = r.float()
                val y = r.float()
                inner(r.at + 8, RectF(x, y, x + r.float(), y + r.float()))
            }
            147 -> {
                val at = r.at
                r.at = end(at)
                val x = r.float()
                val y = r.float()
                inner(at, RectF(x, y, x + r.float(), y + r.float()), gradient(r))
            }
        }
    }

    /** Where a drawing within the drawing ends. */
    private fun end(at: Int): Int {
        val head = Head(at)
        var p = head.first
        repeat(head.count) { p += if (b.u16(p) == 0) 2 else 8 + b.i32(p + 4) }
        return p
    }

    /** From now on the numbers count in another unit, from another place or are stretched. */
    private fun map(r: Reader) = r.part {
        flush()
        val unit = r.u16()
        val m = Matrix().apply { setTranslate(r.float(), r.float()); postScale(r.share(), r.share()) }
        if (r.u8() != 0) m.reset()
        if (unit != RELATIVE && unit != s.mode) {
            val k = points(unit) / points(s.mode)
            m.postScale(k, k)
            s.mode = unit
        }
        s.world.preConcat(m)
        moved()
    }

    private fun pop() {
        if (marks.isEmpty()) return
        flush()
        val (what, old) = marks.removeAt(marks.lastIndex)
        if (what and 0x01 != 0) s.pen = old.pen
        if (what and 0x02 != 0) s.brush = old.brush
        if (what and 0x04 != 0) s.letters = old.letters
        if (what and 0x08 != 0) s.ink = old.ink
        if (what and 0x10 != 0) { s.world.set(old.world); s.mode = old.mode; moved() }
        if (what and 0x20 != 0) clip(old.clip, 5)
        if (what and 0x40 != 0) s.rop = old.rop
        if (what and 0x80 != 0) { s.paper = old.paper; s.opaque = old.opaque }
        if (what and 0x100 != 0) s.align = old.align
    }

    companion object {
        fun isOne(b: ByteArray) = b.size > 60 && b[0] == 'V'.code.toByte() && b[1] == 'C'.code.toByte() && b[2] == 'L'.code.toByte() && b[3] == 'M'.code.toByte() && b[4] == 'T'.code.toByte() && b[5] == 'F'.code.toByte()

        private const val BEND = 2
        private const val RELATIVE = 13
        private const val PACKED = 0x01004453
        private const val HOLES = 0x25091962
        private const val HOLES_TOO = 0xACB20201.toInt()
        private const val PIXEL = 0.75f
        private val NARROW = Charsets.ISO_8859_1
        private val KINDS = listOf("linear", "axial", "radial", "ellipsoid", "square", "rectangular")

        private val NAMED = intArrayOf(
            0xFF000000.toInt(), 0xFF000080.toInt(), 0xFF008000.toInt(), 0xFF008080.toInt(), 0xFF800000.toInt(), 0xFF800080.toInt(), 0xFF808000.toInt(), 0xFF808080.toInt(),
            0xFFC0C0C0.toInt(), 0xFF0000FF.toInt(), 0xFF00FF00.toInt(), 0xFF00FFFF.toInt(), 0xFFFF0000.toInt(), 0xFFFF00FF.toInt(), 0xFFFFFF00.toInt(), 0xFFFFFFFF.toInt(),
        )

        /** How many points a unit has. */
        private fun points(unit: Int): Float = when (unit) {
            0 -> 72 / 2540f
            1 -> 72 / 254f
            2 -> 72 / 25.4f
            3 -> 72 / 2.54f
            4 -> 0.072f
            5 -> 0.72f
            6 -> 7.2f
            7 -> 72f
            8 -> 1f
            9 -> 0.05f
            else -> PIXEL
        }
    }
}
