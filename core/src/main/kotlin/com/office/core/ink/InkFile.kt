package com.office.core.ink

import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.roundToInt

/**
 * The file of one handwritten page. Points are kept to 1/200 of a point as differences from the one before, a few
 * bytes each. Every item carries its length, so older versions skip kinds they do not know.
 */
object InkFile {
    private const val VERSION = 1
    private const val STROKE = 1
    private const val TEXT = 2
    private const val IMAGE = 3
    private const val GRID = 200f
    private val MAGIC = byteArrayOf('I'.code.toByte(), 'N'.code.toByte(), 'K'.code.toByte(), 'P'.code.toByte())

    fun write(items: List<InkItem>): ByteArray {
        val out = Out()
        out.bytes(MAGIC)
        out.byte(VERSION)
        out.int(items.size)
        for (item in items) {
            val body = Out()
            val type = when (item) {
                is Stroke -> { stroke(item, body); STROKE }
                is TextItem -> { text(item, body); TEXT }
                is ImageItem -> { image(item, body); IMAGE }
            }
            out.byte(type)
            out.int(body.size)
            out.bytes(body.array())
        }
        return out.array()
    }

    fun read(data: ByteArray): List<InkItem> {
        if (data.size < 5 || !MAGIC.indices.all { data[it] == MAGIC[it] }) throw IOException("Not an ink page")
        val input = In(data, 5, data.size)
        val count = input.int()
        if (count < 0 || count > data.size) throw IOException("Damaged ink page")
        val items = ArrayList<InkItem>(count)
        repeat(count) {
            val type = input.byte()
            val length = input.int()
            val body = input.part(length)
            when (type) {
                STROKE -> items += readStroke(body)
                TEXT -> items += readText(body)
                IMAGE -> items += readImage(body)
            }
        }
        return items
    }

    private fun stroke(s: Stroke, out: Out) {
        out.byte(s.pen.code)
        out.byte((if (s.straight) 1 else 0) or (if (s.closed) 2 else 0) or (if (s.fill != null) 4 else 0) or (s.dash.code shl 4))
        out.rgb(s.color)
        s.fill?.let(out::rgb)
        out.float(s.width)
        out.int(s.size)
        var x = 0
        var y = 0
        var w = 0
        for (i in 0 until s.size) {
            val nx = (s.x(i) * GRID).roundToInt()
            val ny = (s.y(i) * GRID).roundToInt()
            val nw = (s.w(i) * GRID).roundToInt()
            out.signed(nx - x)
            out.signed(ny - y)
            out.signed(nw - w)
            x = nx; y = ny; w = nw
        }
    }

    private fun readStroke(input: In): Stroke {
        val pen = Pen.of(input.byte())
        val flags = input.byte()
        val color = input.rgb()
        val fill = if (flags and 4 != 0) input.rgb() else null
        val width = input.float()
        val n = input.int()
        if (n < 1 || n > input.left) throw IOException("Damaged stroke")
        val p = FloatArray(3 * n)
        var x = 0
        var y = 0
        var w = 0
        for (i in 0 until n) {
            x += input.signed()
            y += input.signed()
            w += input.signed()
            p[3 * i] = x / GRID
            p[3 * i + 1] = y / GRID
            p[3 * i + 2] = w / GRID
        }
        return Stroke(pen, color, width, p, flags and 1 != 0, flags and 2 != 0, Dash.of((flags shr 4) and 0xF), fill)
    }

    private fun place(i: PlacedItem, out: Out) {
        out.float(i.left); out.float(i.top); out.float(i.width); out.float(i.height); out.float(i.angle)
    }

    private fun text(t: TextItem, out: Out) {
        place(t, out)
        out.float(t.size)
        out.rgb(t.color)
        out.byte(if (t.bold) 1 else 0)
        out.string(t.text)
    }

    private fun readText(input: In): TextItem {
        val f = FloatArray(6) { input.float() }
        val color = input.rgb()
        val flags = input.byte()
        return TextItem(input.string(), f[0], f[1], f[2], f[3], f[5], color, f[4], flags and 1 != 0)
    }

    private fun image(i: ImageItem, out: Out) {
        place(i, out)
        out.string(i.media)
    }

    private fun readImage(input: In): ImageItem {
        val f = FloatArray(5) { input.float() }
        return ImageItem(input.string(), f[0], f[1], f[2], f[3], f[4])
    }

    private class Out {
        private val b = ByteArrayOutputStream()
        val size: Int get() = b.size()
        fun array(): ByteArray = b.toByteArray()
        fun byte(v: Int) = b.write(v)
        fun bytes(v: ByteArray) = b.write(v, 0, v.size)
        fun rgb(v: Int) { byte(v shr 16); byte(v shr 8); byte(v) }
        fun float(v: Float) { val i = v.toRawBits(); byte(i shr 24); byte(i shr 16); byte(i shr 8); byte(i) }

        /** Seven bits per byte; small numbers take one. */
        fun int(v: Int) {
            var x = v
            while (x and 0x7F.inv() != 0) { byte((x and 0x7F) or 0x80); x = x ushr 7 }
            byte(x)
        }
        fun signed(v: Int) = int((v shl 1) xor (v shr 31))
        fun string(s: String) { val e = s.toByteArray(Charsets.UTF_8); int(e.size); bytes(e) }
    }

    private class In(private val data: ByteArray, private var at: Int, private val end: Int) {
        val left: Int get() = end - at
        fun byte(): Int {
            if (at >= end) throw IOException("Ink page ends early")
            return data[at++].toInt() and 0xFF
        }
        fun rgb(): Int = (byte() shl 16) or (byte() shl 8) or byte()
        fun float(): Float = Float.fromBits((byte() shl 24) or (byte() shl 16) or (byte() shl 8) or byte())
        fun int(): Int {
            var v = 0
            var shift = 0
            while (true) {
                val b = byte()
                v = v or ((b and 0x7F) shl shift)
                if (b and 0x80 == 0) return v
                shift += 7
                if (shift > 31) throw IOException("Damaged number")
            }
        }
        fun signed(): Int { val v = int(); return (v ushr 1) xor -(v and 1) }
        fun string(): String {
            val n = int()
            if (n < 0 || n > left) throw IOException("Damaged text")
            return String(data, at, n, Charsets.UTF_8).also { at += n }
        }
        fun part(length: Int): In {
            if (length < 0 || length > left) throw IOException("Ink page ends early")
            return In(data, at, at + length).also { at += length }
        }
    }
}
