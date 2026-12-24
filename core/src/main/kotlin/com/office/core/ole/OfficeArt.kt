package com.office.core.ole

import com.office.core.drawing.Edges
import com.office.core.drawing.Fill
import com.office.core.drawing.PictureChanges
import com.office.core.drawing.Shadow
import com.office.core.drawing.Stroke
import com.office.core.drawing.Tile
import com.office.core.drawing.Tip
import java.util.zip.Inflater
import kotlin.math.abs

/** A record of the old binary formats: eight bytes that say what it is and how long, then what belongs to it. */
internal class Rec private constructor(val b: Bin, val start: Int, val end: Int) {
    private val head = b.u16(start)
    val type = b.u16(start + 2)
    val instance get() = head ushr 4
    val data get() = start + 8
    val size get() = end - data

    /** What it holds are records again. */
    val holds get() = head and 0xF == 0xF

    val children: List<Rec> by lazy(LazyThreadSafetyMode.NONE) { list(b, data, end) }

    fun child(type: Int, instance: Int = -1): Rec? = children.firstOrNull { it.type == type && (instance < 0 || it.instance == instance) }
    fun all(type: Int): List<Rec> = children.filter { it.type == type }

    /** The first one of this [type], however deep it lies. */
    fun find(type: Int, deep: Int = 40): Rec? {
        for (c in children) {
            if (c.type == type) return c
            if (c.holds && deep > 0) c.find(type, deep - 1)?.let { return it }
        }
        return null
    }

    fun u8(at: Int) = if (at in 0 until size) b.u8(data + at) else 0
    fun u16(at: Int) = if (at in 0..size - 2) b.u16(data + at) else 0
    fun i16(at: Int) = u16(at).toShort().toInt()
    fun i32(at: Int) = if (at in 0..size - 4) b.i32(data + at) else 0

    /** Text of two bytes for each letter. */
    fun wide(at: Int = 0, bytes: Int = size - at) = String(b.b, data + at, bytes.coerceIn(0, size - at) and 1.inv(), Charsets.UTF_16LE)

    companion object {
        /** The record at [start]. In a file that breaks off it ends where [limit] is. */
        fun at(b: Bin, start: Int, limit: Int = b.b.size): Rec? {
            if (start < 0 || start > limit - 8) return null
            return Rec(b, start, minOf(start + 8 + b.u32(start + 4), limit.toLong()).toInt())
        }

        fun list(b: Bin, from: Int, to: Int): List<Rec> {
            val out = ArrayList<Rec>()
            var p = from
            while (true) { val r = at(b, p, to) ?: break; out += r; p = r.end }
            return out
        }
    }
}

/** The properties of a shape. What it does not say itself comes from [base], such as the shape of the master it stands for. */
internal class ArtProps private constructor(private val own: Map<Int, Int>, private val more: Map<Int, ByteArray>, private val base: ArtProps?) {

    operator fun get(id: Int): Int? = own[id] ?: base?.get(id)

    fun bytes(id: Int): ByteArray? = more[id] ?: if (id in own) null else base?.bytes(id)

    /** A yes or no of the [group] they stand in together; null when nobody says. */
    fun on(group: Int, bit: Int): Boolean? = own[group]?.takeIf { it and (bit shl 16) != 0 }?.let { it and bit != 0 } ?: base?.on(group, bit)

    /** A number with 16 bits behind the point. */
    fun fixed(id: Int): Float? = get(id)?.let { it / 65536f }

    fun text(id: Int): String? = bytes(id)?.let { String(it, Charsets.UTF_16LE).substringBefore('\u0000') }?.takeIf { it.isNotEmpty() }

    /** The elements of a list, each of them as the bytes it begins at, with their size. */
    fun list(id: Int): Triple<Bin, Int, Int>? {
        val b = Bin(bytes(id) ?: return null)
        val size = b.u16(4).let { if (it == 0xFFF0) 4 else it }
        return if (size == 0) null else Triple(b, b.u16(0).coerceAtMost((b.b.size - 6).coerceAtLeast(0) / size), size)
    }

    fun over(base: ArtProps?): ArtProps = if (base == null) this else ArtProps(own, more, this.base?.over(base) ?: base)

    companion object {
        val NONE = ArtProps(emptyMap(), emptyMap(), null)
        private val KINDS = setOf(0xF00B, 0xF121, 0xF122)
        private val LISTS = setOf(0x0145, 0x0146, 0x0151, 0x0152, 0x0155, 0x0156, 0x0157, 0x0197, 0x01CF, 0x0383)

        /** Properties by their numbers. Each one of [more] needs one in [own] as well. */
        fun of(own: Map<Int, Int>, more: Map<Int, ByteArray>) = ArtProps(own, more, null)

        /** The properties that stand among the [records] of a shape. */
        fun of(records: List<Rec>): ArtProps {
            val own = HashMap<Int, Int>()
            val more = HashMap<Int, ByteArray>()
            for (r in records) if (r.type in KINDS) {
                val n = r.instance.coerceAtMost(r.size / 6)
                var extra = r.data + n * 6
                for (i in 0 until n) {
                    val id = r.u16(i * 6)
                    val v = r.i32(i * 6 + 2)
                    // A few yes and no stand together in one number, whose upper half says which of them count.
                    val known = own[id and 0x3FFF]?.takeIf { id and 0x3F == 0x3F }
                    own[id and 0x3FFF] = if (known == null) v else known and (v ushr 16).inv() or v
                    if (id and 0x8000 == 0 || v <= 0) continue
                    var size = v
                    // Some programs do not count the head of a list.
                    if (id and 0x3FFF in LISTS && extra + 6 <= r.end) {
                        val each = r.b.u16(extra + 4).let { if (it == 0xFFF0) 4 else it }
                        if (each > 0 && r.b.u16(extra) * each == v) size += 6
                    }
                    val to = minOf(extra.toLong() + size, r.end.toLong()).toInt()
                    if (to > extra) more[id and 0x3FFF] = r.b.b.copyOfRange(extra, to)
                    extra = to
                }
            }
            return if (own.isEmpty()) NONE else ArtProps(own, more, null)
        }
    }
}

/** Pictures as the old formats keep them: packed, or without the head that a file of their kind begins with. */
internal object Blips {
    private const val EMF = 0xF01A
    private const val WMF = 0xF01B
    private const val PICT = 0xF01C
    private const val JPEG = 0xF01D
    private const val PNG = 0xF01E
    private const val DIB = 0xF01F
    private const val TIFF = 0xF029
    private const val JPEG2 = 0xF02A
    private const val MOST = 256 * 1024 * 1024

    /** The picture in this record and the ending of a file of its kind; null for kinds that nobody can show any more. */
    fun read(r: Rec): Pair<ByteArray, String>? {
        if (r.type !in EMF..DIB && r.type != TIFF && r.type != JPEG2) return null
        // Behind the head stand one or two numbers that tell pictures from each other.
        val marks = if (r.instance and 1 != 0) 32 else 16
        if (r.type <= PICT) {
            val at = marks
            val whole = r.i32(at)
            val from = at + 34
            val packed = r.u8(at + 32) == 0
            val bytes = r.b.b.copyOfRange((r.data + from).coerceAtMost(r.end), r.end).let { if (packed) unpack(it, whole) else it }
            return when (r.type) {
                EMF -> bytes to "emf"
                WMF -> placed(bytes, r.i32(at + 20), r.i32(at + 24)) to "wmf"
                else -> null
            }
        }
        val from = listOf(marks + 1, 17, 33).firstOrNull { known(r, it) } ?: (marks + 1)
        if (from >= r.size) return null
        val bytes = r.b.b.copyOfRange(r.data + from, r.end)
        return when {
            r.type == DIB -> bitmap(bytes) to "bmp"
            bytes[0] == 0x89.toByte() || r.type == PNG && bytes[0] != 0xFF.toByte() -> bytes to "png"
            r.type == TIFF -> bytes to "tiff"
            else -> bytes to "jpeg"
        }
    }

    private fun known(r: Rec, at: Int): Boolean = when (r.type) {
        JPEG, JPEG2, PNG -> r.u16(at) == 0xD8FF || r.u16(at) == 0x5089
        DIB -> r.i32(at) == 40 || r.i32(at) == 12 || r.i32(at) == 108 || r.i32(at) == 124
        else -> false
    }

    fun unpack(bytes: ByteArray, size: Int): ByteArray {
        val inflater = Inflater()
        inflater.setInput(bytes)
        val out = java.io.ByteArrayOutputStream(size.coerceIn(1024, 1 shl 20))
        val part = ByteArray(32 * 1024)
        try {
            while (!inflater.finished() && out.size() < MOST) {
                val n = inflater.inflate(part)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                out.write(part, 0, n)
            }
        } catch (_: java.util.zip.DataFormatException) {
            // What came out until here is shown.
        } finally {
            inflater.end()
        }
        return out.toByteArray()
    }

    /** A Windows metafile with the head that says how large it is; [width] and [height] are in EMU. */
    fun placed(wmf: ByteArray, width: Int, height: Int): ByteArray {
        val b = Bin(wmf)
        if (wmf.size < 18 || b.i32(0) == 0x9AC6CDD7.toInt()) return wmf
        // The window the drawing opens for itself, or else its size in twips.
        var box = intArrayOf(0, 0, width / 635, height / 635)
        var at = 18
        var x = 0
        var y = 0
        while (at + 10 <= wmf.size) {
            val size = b.i32(at)
            val what = b.u16(at + 4)
            if (what == 0x020B) { y = b.i16(at + 6); x = b.i16(at + 8) }
            if (what == 0x020C) { box = intArrayOf(x, y, x + b.i16(at + 8), y + b.i16(at + 6)); break }
            if (size < 3 || size > wmf.size) break
            at += size * 2
        }
        val across = abs(box[2] - box[0]).coerceAtLeast(1)
        val inch = if (width > 0) (across * 914400L / width).coerceIn(1, 65535).toInt() else 1440
        val head = ByteArray(22)
        fun put(o: Int, v: Int) { head[o] = v.toByte(); head[o + 1] = (v shr 8).toByte() }
        put(0, 0xCDD7); put(2, 0x9AC6)
        for (i in 0..3) put(6 + i * 2, box[i].coerceIn(-32768, 32767))
        put(14, inch)
        var sum = 0
        for (i in 0 until 10) sum = sum xor ((head[i * 2].toInt() and 0xFF) or ((head[i * 2 + 1].toInt() and 0xFF) shl 8))
        put(20, sum)
        return head + wmf
    }

    /** A bitmap with the head of a .bmp file, which it does not have in memory or in documents. */
    fun bitmap(dib: ByteArray): ByteArray {
        val d = Bin(dib)
        val head = d.i32(0)
        val old = head == 12
        val bits = d.u16(if (old) 10 else 14)
        val used = if (old) 0 else d.i32(32)
        val colors = (if (used in 1..256) used else if (bits in 1..8) 1 shl bits else 0) * if (old) 3 else 4
        val masks = if (head == 40 && d.i32(16) == 3) 12 else 0
        val from = 14 + head + colors + masks
        val all = 14 + dib.size
        fun four(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
        return byteArrayOf('B'.code.toByte(), 'M'.code.toByte()) + four(all) + four(0) + four(from) + dib
    }
}

/** All pictures of a file in the order its shapes count them. [apart] are the bytes of those that stand outside of the list. */
internal class BlipStore(private val list: List<Rec>, private val apart: ByteArray?, private val folder: String) {
    private val read = HashMap<Int, Pair<ByteArray, String>?>()

    /** Picture [n], counted from 1, with the name of the part it becomes. */
    fun get(n: Int): Pair<ByteArray, String>? = read.getOrPut(n) {
        val r = list.getOrNull(n - 1) ?: return@getOrPut null
        val blip = if (r.type != ENTRY) r else {
            val inside = 36 + r.u8(33)
            if (r.size > inside + 8) Rec.at(r.b, r.data + inside, r.end) else r.i32(28).takeIf { apart != null && it >= 0 }?.let { Rec.at(Bin(apart!!), it) }
        }
        runCatching { blip?.let(Blips::read) }.getOrNull()?.let { (bytes, ending) -> bytes to "$folder/image$n.$ending" }
    }

    private companion object { const val ENTRY = 0xF007 }
}

/**
 * How the shapes of the old formats look. [scheme] gives the colours of the file by their number, [pictures] those that
 * shapes are filled with.
 */
internal class ArtLook(private val pictures: (Int) -> Pair<ByteArray, String>?, private val scheme: (Int) -> Long?) {

    /** The colour that [v] stands for in the shape with these properties. */
    fun color(v: Int, p: ArtProps, deep: Int = 0): Long? {
        val kind = v ushr 24
        if (kind and 0x08 != 0) return scheme(v and 0xFF)
        if (kind and 0x10 == 0) return rgb(v and 0xFF, v ushr 8 and 0xFF, v ushr 16 and 0xFF)
        // A colour that follows from another one of the shape, or one of the system.
        val which = v and 0xFF
        fun own(id: Int, plain: Int) = if (deep > 3) null else color(p[id] ?: plain, p, deep + 1)
        val line = p.on(LINE_FLAGS, 0x8) ?: true
        val filled = p.on(FILL_FLAGS, 0x10) ?: true
        val base = when (which) {
            0xF0 -> own(FILL_COLOR, WHITE)
            0xF1 -> if (line) own(LINE_COLOR, 0) else own(FILL_COLOR, WHITE)
            0xF2 -> own(LINE_COLOR, 0)
            0xF3 -> own(SHADOW_COLOR, 0x808080)
            0xF5 -> own(FILL_BACK, WHITE)
            0xF6 -> own(0x01C2, WHITE)
            0xF7 -> if (filled) own(FILL_COLOR, WHITE) else own(LINE_COLOR, 0)
            else -> SYSTEM[which] ?: 0xFF000000
        } ?: return null
        val share = v ushr 16 and 0xFF
        val change = v ushr 8 and 0xFF
        fun each(f: (Int) -> Int) = rgb(f((base ushr 16 and 0xFF).toInt()), f((base ushr 8 and 0xFF).toInt()), f((base and 0xFF).toInt()))
        val made = when (change and 0x0F) {
            1 -> each { it * share / 255 }
            2 -> each { 255 - (255 - it) * share / 255 }
            3 -> each { it + share }
            4 -> each { it - share }
            5 -> each { share - it }
            6 -> each { if (it < share) 0 else 255 }
            else -> base
        }
        return if (change and 0x20 != 0) made xor 0xFFFFFF else if (change and 0x40 != 0) made xor 0x808080 else made
    }

    private fun seen(color: Long?, opacity: Float?): Long? =
        if (color == null || opacity == null || opacity >= 1f) color else (color and 0xFFFFFF) or ((opacity.coerceIn(0f, 1f) * 255 + 0.5f).toLong() shl 24)

    /** What the shape is painted with, or null when it is empty. */
    fun fill(p: ArtProps, plainly: Boolean = true): Fill? {
        if (!(p.on(FILL_FLAGS, 0x10) ?: plainly)) return null
        val opacity = p.fixed(0x0182)
        val front = color(p[FILL_COLOR] ?: WHITE, p)
        val back = color(p[FILL_BACK] ?: WHITE, p)
        val picture = p[0x0186]?.takeIf { it > 0 }?.let(pictures)
        val changes = PictureChanges(opacity = opacity?.coerceIn(0f, 1f) ?: 1f)
        return when (val kind = p[0x0180] ?: 0) {
            // A small picture whose dark dots have the first colour of the shape and whose light ones have the second.
            1 -> picture?.let { (b, path) -> Fill.Image(b, path, tile = Tile(0, 0, 1f, 1f, "", "tl"), changes = changes.copy(duotone = (front ?: OPAQUE) to (back ?: 0xFFFFFFFF))) } ?: seen(front, opacity)?.let { Fill.Solid(it) }
            2 -> picture?.let { (b, path) -> Fill.Image(b, path, tile = Tile(0, 0, 1f, 1f, "", "tl"), changes = changes) } ?: seen(front, opacity)?.let { Fill.Solid(it) }
            3 -> picture?.let { (b, path) -> Fill.Image(b, path, changes = changes) } ?: seen(front, opacity)?.let { Fill.Solid(it) }
            in 4..8 -> gradient(p, kind, seen(front, opacity) ?: OPAQUE, seen(back, p.fixed(0x0184) ?: opacity) ?: 0xFFFFFFFF)
            9 -> Fill.Behind
            else -> seen(front, opacity)?.let { Fill.Solid(it) }
        }
    }

    private fun gradient(p: ArtProps, kind: Int, front: Long, back: Long): Fill {
        val shades = p.list(0x0197)?.let { (b, n, size) ->
            if (size < 8) emptyList() else (0 until n).mapNotNull { i -> color(b.i32(6 + i * size), p)?.let { b.i32(10 + i * size) / 65536f to it } }
        }.orEmpty().sortedBy { it.first }
        var colors = if (shades.size > 1) shades else listOf(0f to front, 1f to back)
        val focus = (p[0x018C] ?: 0).coerceIn(-100, 100)
        if (kind == 5 || kind == 6) {
            fun share(id: Int) = (p.fixed(id) ?: 0f).coerceIn(0f, 1f)
            // From the middle outwards: the colour of the shape is the one at its edge.
            colors = colors.map { (at, c) -> 1 - at to c }.reversed()
            if (focus < 0) colors = colors.map { (at, c) -> 1 - at to c }.reversed()
            return Fill.Gradient(colors, Fill.Gradient.Kind.RECTANGLE, centerX = (share(0x018D) + share(0x018F)) / 2, centerY = (share(0x018E) + share(0x0190)) / 2)
        }
        // The colours reach their end at the focus and go back from there.
        val turned = colors.map { (at, c) -> 1 - at to c }.reversed()
        val at = abs(focus) / 100f
        val stops = when {
            focus == 0 -> colors
            at >= 1f -> turned
            else -> colors.map { (s, c) -> s * at to c } + turned.drop(1).map { (s, c) -> at + s * (1 - at) to c }
        }.let { s -> if (focus < 0 && at < 1f) s.map { (x, c) -> x to swapped(c, colors) } else s }
        return Fill.Gradient(stops, angle = (270f - (p.fixed(0x018B) ?: 0f)).mod(360f), scaled = kind == 7)
    }

    /** The colour at the other end of the list. */
    private fun swapped(c: Long, all: List<Pair<Float, Long>>): Long = all.indexOfFirst { it.second == c }.let { if (it < 0) c else all[all.lastIndex - it].second }

    fun stroke(p: ArtProps, plainly: Boolean = true): Stroke? {
        if (!(p.on(LINE_FLAGS, 0x8) ?: plainly)) return null
        val color = seen(color(p[LINE_COLOR] ?: 0, p), p.fixed(0x01C1)) ?: return null
        val width = (p[0x01CB] ?: 9525) / 12700f
        fun tip(kind: Int, wide: Int, long: Int): Tip? {
            fun size(id: Int) = when (p[id]) { 0 -> 2; 2 -> 5; else -> 3 }
            val form = when (p[kind]) { 1 -> Tip.Kind.TRIANGLE; 2 -> Tip.Kind.STEALTH; 3 -> Tip.Kind.DIAMOND; 4 -> Tip.Kind.OVAL; 5 -> Tip.Kind.ARROW; else -> return null }
            return Tip(form, size(wide), size(long))
        }
        return Stroke(
            width.coerceIn(0f, 1584f), color, DASHES.getOrNull(p[0x01CE] ?: 0), round = p[0x01D7] == 0, miter = p[0x01D6] == 1,
            start = tip(0x01D0, 0x01D2, 0x01D3), end = tip(0x01D1, 0x01D4, 0x01D5),
        )
    }

    fun shadow(p: ArtProps): Shadow? {
        if (p.on(0x023F, 0x2) != true) return null
        // Shadows that are larger than their shape or cut into it are shown as plain ones.
        val color = seen(color(p[SHADOW_COLOR] ?: 0x808080, p), p.fixed(0x0204)) ?: return null
        return Shadow(color, (p[0x021C] ?: 0) / 12700f, (p[0x0205] ?: 25400) / 12700f, (p[0x0206] ?: 25400) / 12700f)
    }

    /** What is cut off from the picture of a shape. */
    fun cut(p: ArtProps) = Edges(p.fixed(0x0102) ?: 0f, p.fixed(0x0100) ?: 0f, p.fixed(0x0103) ?: 0f, p.fixed(0x0101) ?: 0f)

    fun changes(p: ArtProps): PictureChanges {
        val contrast = p[0x0108]?.let { it / 65536f }?.let { if (it > 1f) 1 - 1 / it else it - 1 } ?: 0f
        return PictureChanges(
            gray = p.on(0x013F, 0x4) == true, brightness = ((p[0x0109] ?: 0) / 32768f).coerceIn(-1f, 1f), contrast = contrast.coerceIn(-1f, 1f),
            blackBelow = if (p.on(0x013F, 0x2) == true) 0.5f else null, clear = p[0x0107]?.takeIf { it != -1 }?.let { color(it, p) },
        )
    }

    companion object {
        const val FILL_FLAGS = 0x01BF
        const val LINE_FLAGS = 0x01FF
        private const val FILL_COLOR = 0x0181
        private const val FILL_BACK = 0x0183
        private const val LINE_COLOR = 0x01C0
        private const val SHADOW_COLOR = 0x0201
        private const val WHITE = 0xFFFFFF
        private const val OPAQUE = 0xFF000000
        private val DASHES = listOf(null, "sysDash", "sysDot", "sysDashDot", "sysDashDotDot", "dot", "dash", "lgDash", "dashDot", "lgDashDot", "lgDashDotDot")

        /** Colours of the system by their number, as they are on a computer that nobody changed them on. */
        private val SYSTEM = mapOf(
            0 to 0xFFF0F0F0, 1 to 0xFF0A246A, 2 to 0xFF99B4D1, 3 to 0xFFBFCDDB, 4 to 0xFFF0F0F0, 5 to 0xFFFFFFFF, 6 to 0xFF646464, 7 to 0xFF000000, 8 to 0xFF000000, 9 to 0xFF000000,
            10 to 0xFFB4B4B4, 11 to 0xFFF4F7FC, 12 to 0xFFABABAB, 13 to 0xFF3399FF, 14 to 0xFFFFFFFF, 15 to 0xFFF0F0F0, 16 to 0xFFA0A0A0, 17 to 0xFF6D6D6D, 18 to 0xFF000000, 19 to 0xFF434E54, 20 to 0xFFFFFFFF,
            21 to 0xFF696969, 22 to 0xFFE3E3E3, 23 to 0xFF000000, 24 to 0xFFFFFFE1,
        )

        fun rgb(r: Int, g: Int, b: Int): Long = OPAQUE or (r.coerceIn(0, 255).toLong() shl 16) or (g.coerceIn(0, 255).toLong() shl 8) or b.coerceIn(0, 255).toLong()
    }
}
