package com.office.core.csv

import com.office.core.formula.FormulaEngine
import com.office.core.sheet.CellRef
import com.office.core.sheet.Sheet
import com.office.core.sheet.StructureEdit
import com.office.core.sheet.Value
import com.office.core.sheet.Workbook
import com.office.core.text.TextFormat

/** RFC 4180 CSV with delimiter auto-detection (`,` `;` tab `|`). */
object Csv {

    /** How a file was written, so that it can be saved the same way. */
    data class Layout(
        val delimiter: Char,
        val text: TextFormat = TextFormat.WINDOWS,
        /** Number of fields in each line; empty fields at the end count too. */
        val widths: List<Int> = emptyList(),
        val endsWithNewline: Boolean = true,
        /** The first line says which delimiter is used, as Excel understands it: `sep=;`. */
        val announced: Boolean = false,
    )

    class Parsed(val rows: List<List<String>>, val layout: Layout) {
        val delimiter: Char get() = layout.delimiter
    }

    fun parse(bytes: ByteArray, delimiter: Char? = null): Parsed {
        val (text, format) = TextFormat.read(bytes)
        return parse(text, delimiter, format)
    }

    private val ANNOUNCED = Regex("""^"?sep=(.)"?\r?(?:\n|$)""", RegexOption.IGNORE_CASE)

    fun parse(text: String, delimiter: Char? = null, format: TextFormat = TextFormat(newline = TextFormat.newline(text))): Parsed {
        val announced = if (delimiter == null) ANNOUNCED.find(text) else null
        val d = delimiter ?: announced?.groupValues?.get(1)?.get(0) ?: detectDelimiter(text)
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val field = StringBuilder()
        var inQuotes = false
        var fieldStarted = false
        var i = announced?.value?.length ?: 0
        fun endField() {
            row.add(field.toString())
            field.setLength(0)
            fieldStarted = false
        }
        fun endRow() {
            endField()
            rows.add(row)
            row = ArrayList()
        }
        while (i < text.length) {
            val c = text[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') { field.append('"'); i += 2; continue }
                    inQuotes = false
                } else field.append(c)
                i++
                continue
            }
            when (c) {
                '"' -> if (!fieldStarted && field.isEmpty()) { inQuotes = true; fieldStarted = true } else field.append(c)
                d -> endField()
                '\r' -> { endRow(); if (i + 1 < text.length && text[i + 1] == '\n') i++ }
                '\n' -> endRow()
                else -> { field.append(c); fieldStarted = true }
            }
            i++
        }
        val open = field.isNotEmpty() || row.isNotEmpty() || fieldStarted
        if (open) endRow()
        return Parsed(rows, Layout(d, format, rows.map { it.size }, endsWithNewline = !open && rows.isNotEmpty(), announced = announced != null))
    }

    fun detectDelimiter(text: String): Char {
        val candidates = charArrayOf(',', ';', '\t', '|')
        val sample = records(text).filter { it.isNotBlank() }.take(20)
        if (sample.isEmpty()) return ','
        var best = ','
        var bestScore = 0.0
        for (d in candidates) {
            val counts = sample.map { line -> countOutsideQuotes(line, d) }
            val min = counts.minOrNull() ?: 0
            if (min == 0 && counts.all { it == 0 }) continue
            // Prefer delimiters that appear consistently across lines.
            val consistent = counts.count { it == counts[0] }.toDouble() / counts.size
            val score = counts.average() * consistent + if (min > 0) 1 else 0
            // Commas between digits next to another mark are decimals, as in `3,5;4,5`.
            if (score > bestScore || d == ';' && min > 0 && best == ',' && consistent == 1.0) { bestScore = score; best = d }
        }
        return best
    }

    /** The first lines; line breaks inside quotes do not end one. */
    private fun records(text: String): List<String> {
        val out = ArrayList<String>()
        var start = 0
        var quoted = false
        for (i in text.indices) {
            val c = text[i]
            if (c == '"') quoted = !quoted
            else if (c == '\n' && !quoted) {
                out += text.substring(start, i)
                start = i + 1
                if (out.size >= 40 || i > 200_000) return out
            }
        }
        if (start < text.length) out += text.substring(start, minOf(text.length, start + 100_000))
        return out
    }

    private fun countOutsideQuotes(line: String, d: Char): Int {
        var n = 0
        var q = false
        for (c in line) {
            if (c == '"') q = !q
            else if (c == d && !q) n++
        }
        return n
    }

    /** The rows as text with `\n` between them; [last] tells whether the last line ends too. */
    fun write(rows: List<List<String>>, delimiter: Char = ',', last: Boolean = false): String {
        val sb = StringBuilder()
        for ((ri, row) in rows.withIndex()) {
            if (ri > 0) sb.append('\n')
            row.forEachIndexed { ci, v ->
                if (ci > 0) sb.append(delimiter)
                val needsQuotes = v.any { it == delimiter || it == '"' || it == '\n' || it == '\r' } ||
                    v.startsWith(' ') || v.endsWith(' ')
                if (needsQuotes) sb.append('"').append(v.replace("\"", "\"\"")).append('"') else sb.append(v)
            }
        }
        if (last && rows.isNotEmpty()) sb.append('\n')
        return sb.toString()
    }

    /** The rows as a file. */
    fun encode(rows: List<List<String>>, layout: Layout): ByteArray =
        layout.text.encode((if (layout.announced) "sep=${layout.delimiter}\n" else "") + write(rows, layout.delimiter, layout.endsWithNewline))

    /**
     * What the text of a field is as the content of a cell. Numbers that would not come out the same, such as `007`,
     * phone numbers and long account numbers, stay text.
     */
    fun cell(text: String, commaGroups: Boolean): String {
        if (text.startsWith("'")) return "'$text"
        if (text.startsWith("=") && text.length > 1) return text
        if (FormulaEngine.parseNumber(text, commaGroups) == null) return text
        val t = text.trim()
        val digits = t.filter { it.isDigit() }
        val leading = t.removePrefix("-")
        val zeros = leading.length > 1 && leading[0] == '0' && leading[1].isDigit()
        return if (t.startsWith("+") || zeros || digits.trimStart('0').trimEnd('0').length > 15) "'$text" else text
    }

    fun toWorkbook(parsed: Parsed, sheetName: String = "Sheet1"): Workbook {
        val sheet = Sheet(sheetName)
        // Where commas separate the fields they do not separate decimals.
        val groups = parsed.delimiter == ','
        parsed.rows.forEachIndexed { r, row ->
            row.forEachIndexed { c, v -> if (v.isNotEmpty()) sheet.load(CellRef(r, c), cell(v, groups)) }
        }
        return Workbook(mutableListOf(sheet)).also {
            it.commaGroups = groups
            it.asWritten = true
        }
    }

    /**
     * Serializes a sheet. When [values] is given (e.g. formula results) it is used for
     * each cell instead of the raw input, so formulas are flattened into plain values.
     * With a [layout], lines keep the empty fields they had at their end.
     */
    fun fromSheet(sheet: Sheet, layout: Layout? = null, values: ((CellRef) -> String)? = null): List<List<String>> {
        val maxCol = sheet.maxCol
        val widths = layout?.widths.orEmpty()
        val columns = sheet.structureEdits.filter { !it.rows }
        val rows = sheet.structureEdits.filter { it.rows }
        // Tables with as many fields in every line stay like that.
        val even = widths.isNotEmpty() && widths.all { it == widths[0] }
        val evenWidth = if (even) maxOf(maxCol + 1, columns.fold(widths[0]) { w, e -> width(w, e) }) else 0
        val old = HashMap<Int, Int>()
        if (!even) widths.forEachIndexed { r, w -> rows.fold(r as Int?) { at, e -> at?.let(e::map) }?.let { old[it] = columns.fold(w) { n, e -> width(n, e) } } }
        val height = maxOf(sheet.maxRow + 1, rows.fold(widths.size) { h, e -> width(h, e) })
        return (0 until height).map { r ->
            val row = (0..maxCol).mapTo(ArrayList()) { c ->
                val ref = CellRef(r, c)
                values?.invoke(ref) ?: sheet[ref].let { if (it.startsWith("'")) it.substring(1) else it }
            }
            var n = row.indexOfLast { it.isNotEmpty() } + 1
            n = if (even) evenWidth else maxOf(n, old[r] ?: 1)
            while (row.size < n) row += ""
            row.subList(0, n)
        }
    }

    /** How many lines or fields are left of [n] after [e]. */
    private fun width(n: Int, e: StructureEdit): Int = when {
        e.count >= 0 -> if (e.at <= n) n + e.count else n
        e.at >= n -> n
        else -> n - minOf(n - e.at, -e.count)
    }

    /** A value as it is written into a file for others: numbers with [decimal] and without groups. */
    fun plain(value: Value, decimal: Char): String = when (value) {
        is Value.Num -> Value.raw(value.v).let { if (decimal == '.') it else it.replace('.', decimal) }
        is Value.Text -> value.v
        is Value.Bool -> if (value.v) "TRUE" else "FALSE"
        is Value.Err -> value.code
        Value.Empty -> ""
    }
}
