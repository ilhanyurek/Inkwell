package com.office.core.xls

import com.office.core.doc.EncryptedFileException
import com.office.core.formula.FormulaEngine
import com.office.core.ole.Bin
import com.office.core.ole.Cfb
import com.office.core.sheet.BorderSide
import com.office.core.sheet.CellArea
import com.office.core.sheet.CellBorders
import com.office.core.sheet.CellRef
import com.office.core.sheet.CellStyle
import com.office.core.sheet.ColumnRecord
import com.office.core.sheet.DefinedName
import com.office.core.sheet.FormulaMeta
import com.office.core.sheet.HAlign
import com.office.core.sheet.NumberFormat
import com.office.core.sheet.RowRecord
import com.office.core.sheet.Sheet
import com.office.core.sheet.Value
import com.office.core.sheet.Workbook
import com.office.core.xlsx.XlsxColors
import java.nio.charset.Charset

/**
 * Reads Excel 5-2003 workbooks (.xls): cells with their formulas and formatting, merged cells, row and column sizes,
 * frozen panes, hidden sheets and defined names.
 */
object XlsReader {

    fun read(bytes: ByteArray): Workbook {
        val streams = Cfb.read(bytes)
        // Newer files are packed like this when they have a password.
        if ("EncryptedPackage" in streams) throw EncryptedFileException()
        fun stream(name: String) = streams[name] ?: streams.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        val book = stream("Workbook") ?: stream("Book") ?: throw IllegalArgumentException("Not an Excel workbook")
        return XlsFile(book).read()
    }

    internal val ERRORS = mapOf(0x00 to "#NULL!", 0x07 to "#DIV/0!", 0x0F to "#VALUE!", 0x17 to "#REF!", 0x1D to "#NAME?", 0x24 to "#NUM!", 0x2A to "#N/A")
}

private class XlsFile(private val book: ByteArray) {

    private class Rec(val type: Int, val data: ByteArray, val offset: Int)
    private class Font(val bold: Boolean, val italic: Boolean, val underline: Boolean, val strike: Boolean, val size: Float, val color: Int)
    private class Name(val name: String, val sheet: Int, val data: ByteArray, val start: Int, val length: Int, val shown: Boolean)
    private class SheetEntry(val name: String, val offset: Int, val hidden: Int, val type: Int)

    /** A formula that several cells use, or that fills them together. */
    private class Common(val area: CellArea, val data: ByteArray, val start: Int, val length: Int, val array: Boolean)
    private class FormulaCell(val ref: CellRef, val data: ByteArray, val start: Int, val length: Int, var value: Value?)

    private val records = records()
    private val biff8 = records.firstOrNull { it.type == 0x0809 }.let { it == null || Bin(it.data).u16(0) >= 0x0600 }
    private var charset: Charset = charset(1252)

    private val strings = ArrayList<String>()
    private val fonts = ArrayList<Font>()
    private val formats = HashMap<Int, String>()
    private val palette = HashMap<Int, Long>()
    private val xfs = ArrayList<ByteArray>()
    private val styles = HashMap<Int, CellStyle?>()
    private val entries = ArrayList<SheetEntry>()
    private val names = ArrayList<Name>()
    private val books = ArrayList<Int>()
    private val bookNames = ArrayList<ArrayList<String>>()
    private val refs = ArrayList<Triple<Int, Int, Int>>()

    private lateinit var links: XlsLinks

    private fun records(): List<Rec> {
        val b = Bin(book)
        val out = ArrayList<Rec>()
        var pos = 0
        while (pos + 4 <= book.size) {
            val type = b.u16(pos)
            val end = (pos + 4 + b.u16(pos + 2)).coerceAtMost(book.size)
            // Streams may end in zeros.
            if (type == 0 && end == pos + 4 && out.isNotEmpty() && out.last().type == 0x000A) break
            out += Rec(type, book.copyOfRange(pos + 4, end), pos)
            pos = end
        }
        return out
    }

    private fun charset(codePage: Int): Charset {
        val names = when (codePage) {
            0x8000, 10000 -> listOf("x-MacRoman", "MacRoman", "windows-1252")
            0x8001 -> listOf("windows-1252")
            1200 -> listOf("UTF-16LE")
            932 -> listOf("windows-31j", "Shift_JIS")
            936 -> listOf("GBK")
            949 -> listOf("x-windows-949", "EUC-KR")
            950 -> listOf("Big5")
            in 437..869 -> listOf("IBM$codePage", "IBM0$codePage")
            else -> listOf("windows-$codePage")
        }
        return names.firstNotNullOfOrNull { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.ISO_8859_1
    }

    fun read(): Workbook {
        var active = 0
        var date1904 = false
        var i = 0
        while (i < records.size) {
            val r = records[i]
            val b = Bin(r.data)
            when (r.type) {
                0x002F -> throw EncryptedFileException()
                0x0042 -> charset = charset(b.u16(0))
                0x0022 -> date1904 = b.u16(0) == 1
                0x003D -> active = b.u16(10)
                0x00FC -> readStrings(Text(i, 8), b.i32(4))
                0x0031 -> fonts += Font(b.u16(6) >= 600, b.u16(2) and 0x02 != 0, b.u8(10) != 0, b.u16(2) and 0x08 != 0, b.u16(0) / 20f, b.u16(4))
                0x041E -> formats[b.u16(0)] = if (biff8) Text(i, 2).long() else bytes(r.data, 3, b.u8(2))
                0x0092 -> for (k in 0 until b.u16(0)) palette[8 + k] = (b.u8(2 + k * 4).toLong() shl 16) or (b.u8(3 + k * 4).toLong() shl 8) or b.u8(4 + k * 4).toLong() or 0xFF000000
                0x00E0 -> xfs += r.data
                0x0085 -> entries += SheetEntry(if (biff8) Text(i, 6).short() else bytes(r.data, 7, b.u8(6)), b.i32(0), b.u8(4) and 0x03, b.u8(5))
                0x01AE -> {
                    books += if (r.data.size == 4 && b.u16(2) == 0x0401) INTERNAL else if (b.u16(0) == 1 && b.u16(2) == 0x3A01) ADD_IN else EXTERNAL
                    bookNames += ArrayList<String>()
                }
                0x0023 -> if (biff8) bookNames.lastOrNull()?.add(Text(i, 6).short())
                0x0017 -> if (biff8) for (k in 0 until b.u16(0)) refs += Triple(b.u16(2 + k * 6), b.u16(4 + k * 6), b.u16(6 + k * 6))
                0x0018 -> name(r.data, b)
            }
            if (r.type == 0x000A) break
            i++
        }
        links = XlsLinks(
            biff8, charset, entries.map { it.name },
            refs.map { (book, first, last) -> if (books.getOrNull(book) == INTERNAL) minOf(first, last)..maxOf(first, last) else null },
            names.map { it.name },
            refs.map { (book, _, _) -> if (books.getOrNull(book) == ADD_IN) bookNames[book] else emptyList() },
        )

        val byEntry = ArrayList<Sheet?>()
        val sheets = ArrayList<Sheet>()
        for (e in entries) {
            // Charts and macros on sheets of their own are not tables.
            if (e.type != 0) { byEntry += null; continue }
            val sheet = Sheet(e.name)
            sheet.state = when (e.hidden) { 1 -> "hidden"; 2 -> "veryHidden"; else -> null }
            val start = records.binarySearchBy(e.offset) { it.offset }
            if (start >= 0) readSheet(start, sheet)
            byEntry += sheet
            sheets += sheet
        }
        if (sheets.isEmpty()) sheets += Sheet("Sheet1")
        if (sheets.none { it.state == null }) sheets[0].state = null
        val out = Workbook(sheets)
        out.date1904 = date1904
        out.active = sheets.indexOf(byEntry.getOrNull(active)?.takeIf { it.state == null } ?: sheets.first { it.state == null })
        out.names = names.mapNotNull { n ->
            if (!n.shown || n.length == 0) return@mapNotNull null
            val formula = runCatching { XlsFormula(links).text(n.data, n.start, n.length) }.getOrNull() ?: return@mapNotNull null
            DefinedName(n.name, formula, if (n.sheet == 0) null else (byEntry.getOrNull(n.sheet - 1) ?: return@mapNotNull null).id)
        }
        return out
    }

    private fun bytes(data: ByteArray, at: Int, n: Int): String = String(data, minOf(at, data.size), minOf(n, maxOf(0, data.size - at)), charset)

    private fun name(data: ByteArray, b: Bin) {
        val options = b.u16(0)
        val n = b.u8(3)
        val size = b.u16(4)
        val wide = biff8 && b.u8(14) and 1 != 0
        val at = if (biff8) 15 else 14
        val text = if (biff8) String(CharArray(n) { i -> (if (wide) b.u16(at + i * 2) else b.u8(at + i)).toChar() }) else bytes(data, at, n)
        val builtin = options and 0x20 != 0
        val name = if (builtin) "_xlnm." + (BUILTIN_NAMES.getOrNull(text.firstOrNull()?.code ?: 0) ?: "Unknown") else text
        // Macros and what Excel only keeps for itself are left out.
        val shown = options and 0x0E == 0 && (!builtin || name == "_xlnm.Print_Area" || name == "_xlnm.Print_Titles") && !name.startsWith("_xlfn.")
        names += Name(name, b.u16(8), data, at + if (wide) n * 2 else n, size, shown)
    }

    // --- text ---------------------------------------------------------------------------------

    /** Text of record [index] from [pos] on; long text goes on in the records behind it, which say again how wide letters are. */
    private inner class Text(private var index: Int, private var pos: Int) {
        private var data = records[index].data
        private var b = Bin(data)

        private fun next(): Boolean {
            if (records.getOrNull(index + 1)?.type != 0x003C) return false
            index++
            data = records[index].data
            b = Bin(data)
            pos = 0
            return true
        }

        val atEnd: Boolean get() = pos >= data.size && !next()

        fun short(): String = body(b.u8(pos).also { pos += 1 })
        fun long(): String = body(b.u16(pos).also { pos += 2 })

        private fun body(n: Int): String {
            if (n == 0 && pos >= data.size) return ""
            if (atEnd) return ""
            var flags = b.u8(pos)
            pos += 1
            var skip = 0
            if (flags and 0x08 != 0) { skip += b.u16(pos) * 4; pos += 2 }
            if (flags and 0x04 != 0) { skip += b.i32(pos).coerceAtLeast(0); pos += 4 }
            val sb = StringBuilder(minOf(n, 256))
            while (sb.length < n) {
                if (pos >= data.size) {
                    if (!next()) break
                    flags = b.u8(pos)
                    pos += 1
                }
                if (flags and 0x01 != 0) { sb.append(b.u16(pos).toChar()); pos += 2 } else { sb.append(b.u8(pos).toChar()); pos += 1 }
            }
            while (skip > 0) {
                val here = minOf(skip, (data.size - pos).coerceAtLeast(0))
                pos += here
                skip -= here
                if (skip > 0 && !next()) break
            }
            return sb.toString()
        }
    }

    private fun readStrings(text: Text, count: Int) {
        for (k in 0 until count.coerceIn(0, 5_000_000)) {
            if (text.atEnd) return
            strings += text.long()
        }
    }

    // --- formatting -----------------------------------------------------------------------------

    /** The colour with number [index]; null for black and what the system chooses, which is black too. */
    private fun color(index: Int): Long? = when (index) {
        in 0..63 -> palette[index] ?: XlsxColors.palette(index)
        else -> null
    }

    private fun side(style: Int, color: Int): BorderSide? = BORDERS.getOrNull(style)?.let { BorderSide(it, color(color)?.takeIf { c -> c != BLACK }) }

    private fun style(xf: Int): CellStyle? = styles.getOrPut(xf) {
        val b = Bin(xfs.getOrNull(xf) ?: return@getOrPut null)
        // The font with number 4 does not exist; those behind it count one too many.
        fun font(n: Int) = fonts.getOrNull(if (n >= 4) n - 1 else n)
        val font = font(b.u16(0))
        val format = b.u16(2)
        val align = b.u8(6)
        val borders: CellBorders
        val pattern: Int
        val fore: Int
        val back: Int
        if (biff8) {
            val p = b.i32(10)
            val q = b.i32(14)
            borders = CellBorders(
                left = side(p and 0xF, p ushr 16 and 0x7F), top = side(p ushr 8 and 0xF, q and 0x7F),
                right = side(p ushr 4 and 0xF, p ushr 23 and 0x7F), bottom = side(p ushr 12 and 0xF, q ushr 7 and 0x7F),
            )
            pattern = q ushr 26 and 0x3F
            fore = b.u16(18) and 0x7F
            back = b.u16(18) ushr 7 and 0x7F
        } else {
            val p = b.i32(8)
            val q = b.i32(12)
            borders = CellBorders(
                left = side(q ushr 3 and 7, q ushr 16 and 0x7F), top = side(q and 7, q ushr 9 and 0x7F),
                right = side(q ushr 6 and 7, q ushr 23 and 0x7F), bottom = side(p ushr 22 and 7, p ushr 25 and 0x7F),
            )
            pattern = p ushr 16 and 0x3F
            fore = p and 0x7F
            back = p ushr 7 and 0x7F
        }
        CellStyle(
            bold = font?.bold == true, italic = font?.italic == true, underline = font?.underline == true, strike = font?.strike == true,
            fontColor = font?.let { color(it.color) }?.takeIf { it != BLACK },
            fontSizePt = font?.size?.takeIf { it > 0 && it != font(0)?.size },
            fill = when (pattern) {
                0 -> null
                1 -> color(fore) ?: BLACK.takeIf { fore == 64 }
                else -> color(back)?.takeIf { it != BLACK } ?: 0xFFD9D9D9
            },
            borders = borders.takeIf { !it.isEmpty },
            hAlign = when (align and 7) { 1 -> HAlign.LEFT; 2, 6 -> HAlign.CENTER; 3 -> HAlign.RIGHT; else -> null },
            wrap = align and 8 != 0,
            numFmt = (formats[format] ?: NumberFormat.builtin(format))?.takeIf { !it.equals("General", ignoreCase = true) && it.isNotEmpty() },
        ).takeIf { !it.isDefault }
    }

    // --- cells ----------------------------------------------------------------------------------

    private fun rk(v: Int): Double {
        val raw = if (v and 0x02 != 0) (v shr 2).toDouble() else java.lang.Double.longBitsToDouble((v.toLong() and 0xFFFFFFFCL) shl 32)
        return if (v and 0x01 != 0) raw / 100 else raw
    }

    private fun readSheet(start: Int, sheet: Sheet) {
        val formulas = ArrayList<FormulaCell>()
        val common = HashMap<CellRef, Common>()
        val columns = ArrayList<ColumnRecord>()
        val merged = ArrayList<CellArea>()
        var frozen = false

        fun put(b: Bin, col: Int, xf: Int, value: Value?) {
            val ref = CellRef(b.u16(0), col)
            style(xf)?.let { sheet.styles[ref] = it }
            literal(sheet, ref, value)
        }

        var depth = 0
        var i = start
        while (i < records.size) {
            val r = records[i]
            val b = Bin(r.data)
            when (r.type) {
                // Charts are written into the sheet as sheets of their own.
                0x0809 -> { depth++; i++; continue }
                0x000A -> { if (--depth <= 0) break; i++; continue }
            }
            if (depth == 1) when (r.type) {
                0x00FD -> put(b, b.u16(2), b.u16(4), strings.getOrNull(b.i32(6))?.let { Value.Text(it) })
                0x0204, 0x00D6 -> put(b, b.u16(2), b.u16(4), Value.Text(if (biff8) Text(i, 6).long() else bytes(r.data, 8, b.u16(6))))
                0x0203 -> put(b, b.u16(2), b.u16(4), Value.Num(b.f64(6)))
                0x027E -> put(b, b.u16(2), b.u16(4), Value.Num(rk(b.i32(6))))
                0x00BD -> for (k in 0 until (r.data.size - 6) / 6) put(b, b.u16(2) + k, b.u16(4 + k * 6), Value.Num(rk(b.i32(6 + k * 6))))
                0x0201 -> put(b, b.u16(2), b.u16(4), null)
                0x00BE -> for (k in 0 until (r.data.size - 6) / 2) put(b, b.u16(2) + k, b.u16(4 + k * 2), null)
                0x0205 -> put(b, b.u16(2), b.u16(4), if (b.u8(7) == 0) Value.Bool(b.u8(6) != 0) else Value.Err(XlsReader.ERRORS[b.u8(6)] ?: FormulaEngine.NA))
                0x0006, 0x0206, 0x0406 -> {
                    put(b, b.u16(2), b.u16(4), null)
                    val value = if (b.u16(12) != 0xFFFF) Value.Num(b.f64(6)) else when (b.u8(6)) {
                        1 -> Value.Bool(b.u8(8) != 0)
                        2 -> Value.Err(XlsReader.ERRORS[b.u8(8)] ?: FormulaEngine.NA)
                        3 -> Value.Text("")
                        else -> null
                    }
                    formulas += FormulaCell(CellRef(b.u16(0), b.u16(2)), r.data, 22, b.u16(20), value)
                }
                0x0207 -> formulas.lastOrNull()?.let { if (it.value == null) it.value = Value.Text(if (biff8) Text(i, 0).long() else bytes(r.data, 2, b.u16(0))) }
                0x04BC, 0x0221 -> formulas.lastOrNull()?.let { f ->
                    val array = r.type == 0x0221
                    val at = if (array) 12 else 8
                    common[f.ref] = Common(CellArea(b.u16(0), b.u8(4), b.u16(2), b.u8(5)), r.data, at + 2, b.u16(at), array)
                }
                0x007D -> {
                    val attrs = linkedMapOf("width" to (b.u16(4) / 256f).toString(), "customWidth" to "1")
                    if (b.u16(8) and 1 != 0) attrs["hidden"] = "1"
                    if (b.u16(0) <= minOf(b.u16(2), 255)) columns += ColumnRecord(b.u16(0), minOf(b.u16(2), 255), attrs, style(b.u16(6)))
                }
                0x0208 -> {
                    val options = b.i32(12)
                    val attrs = LinkedHashMap<String, String>()
                    if (b.u16(6) and 0x8000 == 0) attrs["ht"] = "${b.u16(6) / 20f}"
                    if (options and 0x40 != 0) attrs["customHeight"] = "1"
                    if (options and 0x20 != 0) attrs["hidden"] = "1"
                    val look = if (options and 0x80 != 0) style(options ushr 16 and 0xFFF) else null
                    if (attrs.isNotEmpty() || look != null) sheet.setRowRecord(b.u16(0), RowRecord(attrs, look))
                }
                0x00E5 -> for (k in 0 until b.u16(0)) merged += CellArea(b.u16(2 + k * 8), b.u16(6 + k * 8), b.u16(4 + k * 8), b.u16(8 + k * 8))
                0x023E -> frozen = b.u16(0) and 0x0008 != 0
                0x0041 -> if (frozen) { sheet.frozenCols = b.u16(0).coerceAtMost(100); sheet.frozenRows = b.u16(2).coerceAtMost(1000) }
            }
            i++
        }
        sheet.columnRecords = columns.sortedBy { it.first }
        sheet.merged = merged.filter { it.top <= it.bottom && it.left <= it.right && !it.isCell }
        val reader = XlsFormula(links)
        for (f in formulas) {
            val text = try { formula(reader, f, common, sheet) } catch (_: XlsFormula.Unreadable) { null } catch (_: IndexOutOfBoundsException) { null }
            if (text == null) { literal(sheet, f.ref, f.value); continue }
            sheet.load(f.ref, "=$text")
            f.value?.let { sheet.cachedValues[f.ref] = it }
        }
    }

    /** The text of a formula; null for a cell that another one's formula fills. */
    private fun formula(reader: XlsFormula, f: FormulaCell, common: Map<CellRef, Common>, sheet: Sheet): String? {
        val b = Bin(f.data)
        val first = b.u8(f.start)
        if (first != 0x01 && first != 0x02) return reader.text(f.data, f.start, f.length)
        val home = CellRef(b.u16(f.start + 1), b.u16(f.start + 3))
        val c = common[home] ?: common.values.firstOrNull { !it.array && f.ref in it.area } ?: return null
        if (!c.array) return reader.text(c.data, c.start, c.length, f.ref.row, f.ref.col)
        if (f.ref != home) return null
        return reader.text(c.data, c.start, c.length).also { sheet.formulaMeta[f.ref] = FormulaMeta(mapOf("t" to "array"), c.area.rows, c.area.cols) }
    }

    private fun literal(sheet: Sheet, ref: CellRef, value: Value?) = when (value) {
        is Value.Num -> sheet.load(ref, Value.raw(value.v))
        is Value.Text -> sheet.load(ref, FormulaEngine.quoted(value.v))
        is Value.Bool -> sheet.load(ref, if (value.v) "TRUE" else "FALSE")
        is Value.Err -> sheet.load(ref, value.code)
        else -> {}
    }

    private companion object {
        const val INTERNAL = 0
        const val ADD_IN = 1
        const val EXTERNAL = 2
        const val BLACK = 0xFF000000L

        val BORDERS = listOf(
            null, "thin", "medium", "dashed", "dotted", "thick", "double", "hair", "mediumDashed", "dashDot", "mediumDashDot", "dashDotDot", "mediumDashDotDot", "slantDashDot",
        )
        val BUILTIN_NAMES = listOf(
            "Consolidate_Area", "Auto_Open", "Auto_Close", "Extract", "Database", "Criteria", "Print_Area", "Print_Titles", "Recorder", "Data_Form",
            "Auto_Activate", "Auto_Deactivate", "Sheet_Title", "_FilterDatabase",
        )
    }
}
