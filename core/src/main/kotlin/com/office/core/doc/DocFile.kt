package com.office.core.doc

import com.office.core.ole.Bin
import com.office.core.ole.Cfb

/** Properties in an old Word file: numbers, each with some bytes, one after the other between [from] and [to]. */
internal class Sprms(val b: Bin, val from: Int, val to: Int) {
    /** Calls [f] with the number of each property, where its value begins and how long that is. */
    inline fun each(f: (op: Int, at: Int, size: Int) -> Unit) {
        var at = from
        while (at + 2 <= to) {
            val op = b.u16(at)
            at += 2
            var size: Int
            when (op ushr 13) {
                0, 1 -> size = 1
                2, 4, 5 -> size = 2
                3 -> size = 4
                7 -> size = 3
                else -> if (op == TABLE || op == OLD_TABLE) { size = b.u16(at) - 1; at += 2 } else {
                    size = b.u8(at++)
                    // So many tabs that their number does not fit into the byte.
                    if (op == TABS && size == 255) { val gone = b.u8(at) * 4; size = 2 + gone + b.u8(at + 1 + gone) * 3 }
                }
            }
            if (size < 0 || at + size > to) break
            f(op, at, size)
            at += size
        }
    }

    /** The value of the last [op], or null. */
    fun find(op: Int): Int? { var found: Int? = null; each { o, at, _ -> if (o == op) found = at }; return found }

    companion object {
        const val TABLE = 0xD608
        const val OLD_TABLE = 0xD606
        const val TABS = 0xC615
    }
}

/** A table of places in the text with [size] bytes for each of them. */
internal class Places(private val t: Bin, private val at: Int, length: Int, private val size: Int) {
    val count: Int = if (length < 4) 0 else (length - 4) / (4 + size)
    fun cp(i: Int): Int = t.i32(at + i * 4)
    fun data(i: Int): Int = at + (count + 1) * 4 + i * size
}

/**
 * The parts of a Word 97-2003 file: the letters of the text, the footnotes, the headers and so on, one after the other,
 * and what is said about each of them.
 */
internal class DocFile(val streams: Map<String, ByteArray>) {
    val word: Bin
    val table: Bin
    val data = Bin(streams["Data"] ?: ByteArray(0))
    val text: CharArray
    /** Where every letter stands in the file. */
    private val places: IntArray
    private val pieces: IntArray
    private val pieceSprms: Array<Sprms?>
    private val letters: List<Span>
    private val paragraphs: List<Span>

    /** Where the parts of the text begin. */
    val footnotes: Int; val headers: Int; val comments: Int; val endnotes: Int; val boxes: Int; val headerBoxes: Int; val end: Int

    class Span(val start: Int, val end: Int, val sprms: Sprms, val style: Int)

    init {
        if ("EncryptedPackage" in streams) throw EncryptedFileException()
        val main = streams["WordDocument"] ?: throw IllegalArgumentException("Not a Word document")
        word = Bin(main)
        require(word.u16(0) == 0xA5EC) { "Not a Word document" }
        val flags = word.u16(0x0A)
        if (flags and 0x0100 != 0) throw EncryptedFileException()
        require(word.u16(2) >= 105) { "Word 6 and older files are not supported" }
        val one = if (flags and 0x0200 != 0) "1Table" else "0Table"
        table = Bin(streams[one] ?: streams["1Table"] ?: streams["0Table"] ?: throw IllegalArgumentException("Missing table stream"))

        fun length(at: Int) = word.i32(at).coerceIn(0, MOST)
        footnotes = length(0x4C)
        headers = footnotes + length(0x50)
        val macros = headers + length(0x54)
        comments = macros + length(0x58)
        endnotes = comments + length(0x5C)
        boxes = endnotes + length(0x60)
        headerBoxes = boxes + length(0x64)
        end = headerBoxes + length(0x68)

        // The pieces of the text, and properties that were given to a whole piece when the file was saved in a hurry.
        val (clx, clxSize) = position(0x1A2)
        val given = ArrayList<Sprms>()
        var at = clx
        while (at < clx + clxSize && table.u8(at) == 1) {
            val size = table.i16(at + 1).coerceAtLeast(0)
            given += Sprms(table, at + 3, minOf(at + 3 + size, table.b.size))
            at += 3 + size
        }
        require(table.u8(at) == 2) { "Missing piece table" }
        val list = Places(table, at + 5, table.i32(at + 1).coerceIn(0, table.b.size), 8)
        require(list.count in 1..1_000_000) { "Bad piece table" }
        val starts = IntArray(list.count + 1)
        for (i in 1..list.count) starts[i] = list.cp(i).coerceIn(starts[i - 1], MOST)
        val all = starts.last()
        require(all <= main.size) { "Bad piece table" }
        val chars = CharArray(all)
        val where = IntArray(all)
        pieceSprms = arrayOfNulls(list.count)
        for (i in 0 until list.count) {
            val pcd = list.data(i)
            val fc = table.i32(pcd + 2)
            val narrow = fc and 0x40000000 != 0
            val from = if (narrow) (fc and 0x3FFFFFFF) / 2 else fc
            for (cp in starts[i] until starts[i + 1]) {
                val o = from + (cp - starts[i]) * if (narrow) 1 else 2
                chars[cp] = if (narrow) cp1252(word.u8(o)) else word.u16(o).toChar()
                where[cp] = o
            }
            val prm = table.u16(pcd + 6)
            pieceSprms[i] = when {
                prm == 0 -> null
                prm and 1 != 0 -> given.getOrNull(prm ushr 1)
                else -> SHORT[prm ushr 1 and 0x7F]?.let { op -> Sprms(Bin(byteArrayOf(op.toByte(), (op ushr 8).toByte(), (prm ushr 8).toByte(), 0)), 0, 3) }
            }
        }
        text = chars
        places = where
        pieces = starts
        letters = runCatching { spans(0xFA, false) }.getOrDefault(emptyList())
        paragraphs = runCatching { spans(0x102, true) }.getOrDefault(emptyList())
    }

    /** Where the table that the header of the file names at [at] begins, and how long it is. */
    fun position(at: Int): Pair<Int, Int> {
        // The header of files from Word 97 on has at least this many tables; what is behind them only newer ones have.
        val known = word.u16(0x98)
        if ((at - 0x9A) / 8 >= known) return 0 to 0
        val from = word.i32(at)
        val size = word.i32(at + 4)
        return if (from < 0 || size <= 0 || from >= table.b.size) 0 to 0 else from to minOf(size, table.b.size - from)
    }

    fun list(at: Int, size: Int): Places = position(at).let { (from, length) -> Places(table, from, length, size) }

    private fun cp1252(b: Int): Char = if (b in 0x80..0x9F) CP1252[b - 0x80] else b.toChar()

    /** The pages of 512 bytes with the properties of letters or of whole paragraphs. */
    private fun spans(at: Int, whole: Boolean): List<Span> {
        val list = list(at, 4)
        val out = ArrayList<Span>()
        for (n in 0 until list.count) {
            val page = (table.i32(list.data(n)) and 0x3FFFFF) * 512
            val count = word.u8(page + 511)
            if (page + 512 > word.b.size) continue
            for (i in 0 until count) {
                val start = word.i32(page + i * 4)
                val end = word.i32(page + (i + 1) * 4)
                if (end <= start) continue
                val off = word.u8(page + (count + 1) * 4 + i * if (whole) 13 else 1) * 2
                if (off == 0) { out += Span(start, end, NONE, 0); continue }
                var p = page + off
                var size = word.u8(p++)
                if (whole) {
                    size = if (size == 0) word.u8(p++) * 2 else size * 2 - 1
                    out += Span(start, end, Sprms(word, p + 2, minOf(p + size, page + 512)), word.u16(p))
                } else out += Span(start, end, Sprms(word, p, minOf(p + size, page + 512)), 0)
            }
        }
        return out.sortedBy { it.start }
    }

    private fun find(list: List<Span>, fc: Int): Span? {
        var lo = 0
        var hi = list.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val s = list[mid]
            when {
                fc < s.start -> hi = mid - 1
                fc >= s.end -> lo = mid + 1
                else -> return s
            }
        }
        return null
    }

    fun letters(cp: Int): Span? = if (cp in places.indices) find(letters, places[cp]) else null
    fun paragraph(cp: Int): Span? = if (cp in places.indices) find(paragraphs, places[cp]) else null
    /** Whether the letter at [cp] stands in [span] too. */
    fun holds(span: Span?, cp: Int): Boolean = span != null && places[cp] >= span.start && places[cp] < span.end

    fun piece(cp: Int): Int = pieces.binarySearch(cp).let { i -> if (i >= 0) { var k = i; while (k + 1 < pieces.size && pieces[k + 1] == cp) k++; k } else -i - 2 }.coerceIn(0, pieceSprms.size - 1)
    fun inPiece(piece: Int, cp: Int): Boolean = cp >= pieces[piece] && cp < pieces[piece + 1]
    fun given(piece: Int): Sprms? = pieceSprms[piece]

    /** The properties of the paragraph that ends at [cp], in the order in which they count. */
    fun paragraphSprms(cp: Int): List<Sprms> {
        val own = paragraph(cp)?.sprms ?: NONE
        val out = ArrayList<Sprms>()
        out += far(own, BIG_PARAGRAPH, BIG_PARAGRAPH_OLD) ?: own
        far(out[0], TABLE_PROPERTIES)?.let { out += it }
        given(piece(cp))?.let { out += it }
        return out
    }

    /** Properties that did not fit into their page stand in another stream. */
    private fun far(s: Sprms, vararg ops: Int): Sprms? {
        val at = ops.toList().firstNotNullOfOrNull { s.find(it) } ?: return null
        val from = s.b.i32(at)
        val size = data.u16(from)
        return if (from <= 0 || size == 0 || from + 2 >= data.b.size) null else Sprms(data, from + 2, minOf(from + 2 + size, data.b.size))
    }

    companion object {
        private const val MOST = 200_000_000
        private const val BIG_PARAGRAPH = 0x6646
        private const val BIG_PARAGRAPH_OLD = 0x6645
        private const val TABLE_PROPERTIES = 0x646B
        val NONE = Sprms(Bin(ByteArray(0)), 0, 0)
        private const val CP1252 = "€\u0081‚ƒ„…†‡ˆ‰Š‹Œ\u008DŽ\u008F\u0090‘’“”•–—˜™š›œ\u009DžŸ"

        /** The properties that a piece can bring with itself in two bytes, by the short number they have there. */
        private val SHORT = mapOf(
            0x04 to 0x2402, 0x05 to 0x2403, 0x07 to 0x2405, 0x08 to 0x2406, 0x09 to 0x2407, 0x0A to 0x260A, 0x0D to 0x240C,
            0x18 to 0x2416, 0x19 to 0x2417, 0x1D to 0x261B, 0x25 to 0x2423, 0x2C to 0x242A, 0x33 to 0x2431, 0x35 to 0x2433, 0x36 to 0x2434,
            0x37 to 0x2435, 0x38 to 0x2436, 0x39 to 0x2437, 0x3A to 0x2438, 0x78 to 0x2640, 0x79 to 0x2441,
            0x41 to 0x0800, 0x42 to 0x0801, 0x43 to 0x0802, 0x47 to 0x0806, 0x4B to 0x080A, 0x4D to 0x2A0C, 0x4E to 0x0858, 0x4F to 0x2859,
            0x53 to 0x2A33, 0x55 to 0x0835, 0x56 to 0x0836, 0x57 to 0x0837, 0x58 to 0x0838, 0x59 to 0x0839, 0x5A to 0x083A, 0x5B to 0x083B, 0x5C to 0x083C,
            0x5E to 0x2A3E, 0x62 to 0x2A42, 0x68 to 0x2A48, 0x73 to 0x2A53, 0x74 to 0x0854, 0x75 to 0x0855, 0x76 to 0x0856,
        )
    }
}
