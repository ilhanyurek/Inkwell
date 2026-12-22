package com.office.core.sheet

import com.office.core.formula.FormulaRefs
import com.office.core.xlsx.SheetXmlRefs
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.CollationKey
import java.text.Collator
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10

/** Zero-based cell coordinate. */
data class CellRef(val row: Int, val col: Int) : Comparable<CellRef> {
    override fun compareTo(other: CellRef): Int =
        if (row != other.row) row.compareTo(other.row) else col.compareTo(other.col)

    override fun toString() = columnName(col) + (row + 1)

    companion object {
        private val pattern = Regex("^\\$?([A-Za-z]{1,3})\\$?(\\d{1,7})$")

        fun parse(a1: String): CellRef? {
            val m = pattern.matchEntire(a1.trim()) ?: return null
            val col = columnIndex(m.groupValues[1]) ?: return null
            val row = m.groupValues[2].toInt() - 1
            if (row < 0) return null
            return CellRef(row, col)
        }

        fun columnName(index: Int): String {
            var n = index + 1
            val sb = StringBuilder()
            while (n > 0) {
                val rem = (n - 1) % 26
                sb.append('A' + rem)
                n = (n - 1) / 26
            }
            return sb.reverse().toString()
        }

        fun columnIndex(name: String): Int? {
            if (name.isEmpty()) return null
            var n = 0
            for (c in name.uppercase()) {
                if (c !in 'A'..'Z') return null
                n = n * 26 + (c - 'A' + 1)
            }
            return n - 1
        }
    }
}

/** Attributes of a `row` element besides its number (height, hidden, outline level…), as they were read. */
class RowRecord(val attrs: Map<String, String>, val style: CellStyle? = null) {
    val hidden: Boolean get() = attrs["hidden"].let { it == "1" || it == "true" }
    /** Height in points when the file gives one. */
    val heightPt: Float? get() = attrs["ht"]?.toFloatOrNull()
}

/** Columns [first]..[last] that share the attributes of one `col` element. */
data class ColumnRecord(val first: Int, val last: Int, val attrs: Map<String, String>, val style: CellStyle? = null) {
    val width: Float? get() = attrs["width"]?.toFloatOrNull()
    val hidden: Boolean get() = attrs["hidden"].let { it == "1" || it == "true" }
    operator fun contains(col: Int) = col in first..last
}

/** Text with formatting inside the cell; [xml] (the children of `si` or `is`) is written back while the cell still says [plain]. */
class RichText(val plain: String, val xml: String)

/** What a file says about a formula besides its text: an array formula or a data table over [rows] × [cols] cells. */
class FormulaMeta(
    val attrs: Map<String, String>,
    val rows: Int = 1,
    val cols: Int = 1,
    val cellAttrs: Map<String, String> = emptyMap(),
    /** Entered here, so the cells around it hold no values of it from the file. */
    val isNew: Boolean = false,
) {
    val isArray get() = attrs["t"] == "array"
    val isDataTable get() = attrs["t"] == "dataTable"

    /** Whether it takes as many cells as it has values, or the number of cells was chosen by whoever entered it. */
    val isDynamic get() = isArray && (isNew || "cm" in cellAttrs)

    /** The cells that an array formula in [ref] fills; null when it is only its own. */
    fun filled(ref: CellRef): CellArea? =
        if (!isArray || rows <= 1 && cols <= 1) null else CellArea(ref.row, ref.col, ref.row + rows - 1, ref.col + cols - 1)

    companion object {
        /** A formula that was entered here and calculates with whole areas. */
        fun array(rows: Int = 1, cols: Int = 1) = FormulaMeta(mapOf("t" to "array"), rows, cols, isNew = true)
    }
}

/** Where in a package a sheet comes from. */
class SheetSource(
    val path: String,
    val relId: String,
    /** The name it had there. */
    val name: String,
    /** Attributes of the root element: namespaces that kept parts of the sheet may need. */
    val rootAttrs: Map<String, String>,
    /** Whether it is a grid of cells; chart sheets are listed too but left as they are. */
    val isGrid: Boolean = true,
)

/** An Excel table: [area] with its header and total rows, and the names of its columns. */
data class SheetTable(
    val name: String,
    val area: CellArea,
    val headerRows: Int,
    val totalsRows: Int,
    val columns: List<String>,
    /** The part it was read from. */
    val path: String,
) {
    /** The table after rows or columns were inserted or removed; null when it cannot be one any more. */
    fun edited(edit: StructureEdit): SheetTable? {
        val new = edit.map(area) ?: return null
        if (edit.rows) {
            if (headerRows > 0 && edit.map(area.top) == null) return null
            val totals = if (totalsRows > 0 && edit.map(area.bottom) == null) 0 else totalsRows
            return if (new.rows > headerRows + totals) copy(area = new, totalsRows = totals) else null
        }
        val names = ArrayList<String>()
        columns.forEachIndexed { i, name ->
            val col = area.left + i
            if (edit.count > 0 && col == edit.at && i > 0) {
                val used = columns.mapTo(HashSet()) { it.lowercase() }
                repeat(edit.count) {
                    var n = 1
                    while (!used.add("column$n")) n++
                    names += "Column$n"
                }
            }
            if (edit.map(col) != null) names += name
        }
        return copy(area = new, columns = names)
    }
}

/**
 * A single sheet. Cells hold the raw user input: plain text, a number as typed, or a formula starting with `=`.
 * A leading apostrophe marks text that would otherwise be read as something else.
 */
class Sheet private constructor(
    var name: String,
    /** Stays the same in copies, so that undo steps, defined names and edits agree on which sheet is meant. */
    val id: Long,
    val cells: CellMap<String>,
    /** Values stored by the application that made the file. They hold until a cell the formula uses is changed. */
    val cachedValues: CellMap<Value>,
    val styles: CellMap<CellStyle>,
    val richText: CellMap<RichText>,
    val formulaMeta: CellMap<FormulaMeta>,
    /** Cells changed since the file was read. */
    val touched: CellMap<Boolean>,
    /** Keyed by the cell in the first column. */
    private val rowRecords: CellMap<RowRecord>,
) {
    constructor(name: String) : this(name, ids.incrementAndGet(), CellMap(), CellMap(), CellMap(), CellMap(), CellMap(), CellMap(), CellMap())

    /** Column widths in characters (Excel units). */
    val columnWidths: MutableMap<Int, Float> = HashMap()

    /** Columns as the file describes them, in order. */
    var columnRecords: List<ColumnRecord> = emptyList()

    /**
     * Worksheet elements we do not model (merged cells, charts, conditional formatting…) as
     * (local name, raw XML), written back unchanged.
     */
    val extraXml: MutableList<Pair<String, String>> = ArrayList()

    /** The worksheet in the original file, null for a sheet that was added here. */
    var source: SheetSource? = null

    /** The original of a sheet that was duplicated. */
    var copyOf: SheetSource? = null

    /** `hidden` or `veryHidden` as in the file; null for a sheet that is shown. */
    var state: String? = null

    /** Rows and columns inserted or removed since the file was read; parts of the file that point here follow them on save. */
    var structureEdits: List<StructureEdit> = emptyList()

    /** Rows and columns kept in view while scrolling (Excel's freeze panes). */
    var frozenRows: Int = 0
    var frozenCols: Int = 0

    /** Charts drawn on this sheet, read from the file; they are kept unchanged on save. */
    var charts: List<ChartSpec> = emptyList()

    var tables: List<SheetTable> = emptyList()

    var merged: List<CellArea> = emptyList()

    fun style(ref: CellRef): CellStyle = styles[ref] ?: defaultStyle(ref) ?: CellStyle.DEFAULT

    /** Formatting that an empty cell takes from its row or column. */
    fun defaultStyle(ref: CellRef): CellStyle? = rowRecord(ref.row)?.style ?: columnRecord(ref.col)?.style

    fun setStyle(ref: CellRef, style: CellStyle) {
        if (style.isDefault && defaultStyle(ref) == null) styles.remove(ref) else styles[ref] = style
    }

    operator fun get(ref: CellRef): String = cells[ref].orEmpty()

    operator fun set(ref: CellRef, value: String) {
        if (value.isEmpty()) cells.remove(ref) else {
            cells[ref] = value
            // A cell that gets its first content looks like the rest of its row or column.
            if (styles[ref] == null) defaultStyle(ref)?.let { styles[ref] = it }
        }
        cachedValues.remove(ref)
        richText.remove(ref)
        // Without the formula the other cells that it filled have no value.
        formulaMeta.remove(ref)?.filled(ref)?.let { empty(it, except = ref) }
        touched[ref] = true
    }

    /** Takes the values that an array formula stored in [area] away. */
    internal fun empty(area: CellArea, except: CellRef) {
        for (r in cells.inRows(area.top, area.bottom).map { it.key }.filter { it in area && it != except && !touched.containsKey(it) }.toList()) cells.remove(r)
        // What uses these cells has to be worked out again.
        for (row in area.top..minOf(area.bottom, area.top + 10_000)) for (col in area.left..minOf(area.right, area.left + 500)) touched[CellRef(row, col)] = true
    }

    /** Fills a cell while a file is being read. */
    fun load(ref: CellRef, raw: String) {
        if (raw.isEmpty()) cells.remove(ref) else cells[ref] = raw
    }

    val maxRow: Int get() = cells.maxRow
    val maxCol: Int get() = cells.maxCol

    /** Largest row/column that has content or formatting. */
    val usedMaxRow: Int get() = maxOf(cells.maxRow, styles.maxRow)
    val usedMaxCol: Int get() = maxOf(cells.maxCol, styles.maxCol)

    fun rowRecord(row: Int): RowRecord? = if (rowRecords.isEmpty()) null else rowRecords[CellRef(row, 0)]

    fun setRowRecord(row: Int, record: RowRecord?) {
        if (record == null) rowRecords.remove(CellRef(row, 0)) else rowRecords[CellRef(row, 0)] = record
    }

    val recordedRows: List<Int> get() = rowRecords.sorted().map { it.key.row }.toList()

    val lastRecordedRow: Int get() = rowRecords.maxRow

    /** Rows that are hidden, in no particular order. */
    val hiddenRows: List<Int> get() = rowRecords.entries.filter { it.value.hidden }.map { it.key.row }

    fun columnRecord(col: Int): ColumnRecord? = columnRecords.firstOrNull { col in it }

    fun columnWidth(col: Int): Float? = columnWidths[col] ?: columnRecord(col)?.width ?: defaultSize("defaultColWidth")

    /** Height in points of the rows that have none of their own; null when the file does not say. */
    val defaultRowHeight: Float? get() = defaultSize("defaultRowHeight")

    private fun defaultSize(name: String): Float? =
        extraXml.firstOrNull { it.first == "sheetFormatPr" }?.second?.let { Regex("""\s$name\s*=\s*["']([\d.]+)["']""").find(it) }?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it > 0 }

    fun isRowHidden(row: Int) = rowRecord(row)?.hidden == true
    fun isColumnHidden(col: Int) = columnRecord(col)?.hidden == true

    fun mergedAt(ref: CellRef): CellArea? = merged.firstOrNull { ref in it }

    /** The block of filled cells around [ref], up to the first empty row and column on each side. */
    fun region(ref: CellRef): CellArea {
        var top = ref.row
        var bottom = ref.row
        var left = ref.col
        var right = ref.col
        val lastRow = maxRow
        val lastCol = maxCol
        fun inRow(row: Int) = row in 0..lastRow && (maxOf(0, left - 1)..minOf(lastCol, right + 1)).any { cells.containsKey(CellRef(row, it)) }
        fun inColumn(col: Int) = col in 0..lastCol && (maxOf(0, top - 1)..minOf(lastRow, bottom + 1)).any { cells.containsKey(CellRef(it, col)) }
        var grew = true
        while (grew) {
            grew = false
            while (inRow(top - 1)) { top--; grew = true }
            while (inRow(bottom + 1)) { bottom++; grew = true }
            while (inColumn(left - 1)) { left--; grew = true }
            while (inColumn(right + 1)) { right++; grew = true }
        }
        return CellArea(top, left, bottom, right)
    }

    /** Shows or hides the rows or columns [from]..[to]. */
    fun setHidden(rows: Boolean, from: Int, to: Int, hidden: Boolean) {
        if (rows) {
            for (r in from..to) {
                val old = rowRecord(r)
                if ((old?.hidden == true) == hidden) continue
                val attrs = old?.attrs.orEmpty() - "hidden" + if (hidden) mapOf("hidden" to "1") else emptyMap()
                setRowRecord(r, if (attrs.isEmpty() && old?.style == null) null else RowRecord(attrs, old?.style))
            }
            return
        }
        val out = ArrayList<ColumnRecord>()
        for (rec in columnRecords) {
            if (rec.last < from || rec.first > to) { out += rec; continue }
            if (rec.first < from) out += rec.copy(last = from - 1)
            out += rec.copy(first = maxOf(rec.first, from), last = minOf(rec.last, to), attrs = rec.attrs - "hidden" + if (hidden) mapOf("hidden" to "1") else emptyMap())
            if (rec.last > to) out += rec.copy(first = to + 1)
        }
        if (hidden) for (c in from..to) if (out.none { c in it }) out += ColumnRecord(c, c, mapOf("width" to "${columnWidth(c) ?: 8.43f}", "hidden" to "1"))
        columnRecords = out.sortedBy { it.first }
    }

    /** How much memory this copy takes beyond what it shares with others, in cells. */
    fun ownCells(): Int = cells.ownCells() + styles.ownCells() + cachedValues.ownCells()

    /** An independent copy; it shares its cells with this one until either of them changes. */
    fun copy(): Sheet = Sheet(name, id, cells.copy(), cachedValues.copy(), styles.copy(), richText.copy(), formulaMeta.copy(), touched.copy(), rowRecords.copy())
        .also { it.takeRest(this) }

    /**
     * The same sheet once more, as a new one called [name]. Drawings, comments and tables stay with the original: they
     * are parts of the file that belong to one sheet.
     */
    internal fun duplicate(name: String): Sheet {
        val out = Sheet(name, ids.incrementAndGet(), cells.copy(), cachedValues.copy(), styles.copy(), richText.copy(), formulaMeta.copy(), touched.copy(), rowRecords.copy())
        out.takeRest(this)
        out.extraXml.removeAll { (tag, _) -> tag in OWN_PARTS }
        out.copyOf = source ?: copyOf
        out.source = null
        out.state = null
        out.charts = emptyList()
        out.tables = emptyList()
        out.structureEdits = emptyList()
        return out
    }

    private fun takeRest(o: Sheet) {
        columnWidths.putAll(o.columnWidths)
        columnRecords = o.columnRecords
        extraXml += o.extraXml
        source = o.source
        copyOf = o.copyOf
        state = o.state
        structureEdits = o.structureEdits
        frozenRows = o.frozenRows
        frozenCols = o.frozenCols
        charts = o.charts
        tables = o.tables
        merged = o.merged
    }

    /** This sheet after rows or columns were inserted or removed. References in formulas are the workbook's business. */
    internal fun restructured(edit: StructureEdit): Sheet {
        val out = Sheet(
            name, id, cells.edited(edit), cachedValues.edited(edit), styles.edited(edit), richText.edited(edit),
            formulaMeta.edited(edit), touched.edited(edit), if (edit.rows) rowRecords.edited(edit) else rowRecords.copy(),
        )
        out.takeRest(this)
        out.structureEdits = structureEdits + edit
        for ((ref, meta) in formulaMeta.entries) {
            val area = meta.filled(ref) ?: continue
            val home = edit.map(CellArea(ref.row, ref.col, ref.row, ref.col)) ?: continue
            val now = edit.map(area)
            if (now != null && now.rows == area.rows && now.cols == area.cols) continue
            // The array goes on filling as many cells as before, now with some of them in other places.
            for (r in cells.inRows(area.top, area.bottom).map { it.key }.filter { it in area && it != ref && !touched.containsKey(it) }.toList()) {
                edit.map(CellArea(r.row, r.col, r.row, r.col))?.let { out.cells.remove(CellRef(it.top, it.left)) }
            }
            out.touched[CellRef(home.top, home.left)] = true
        }
        if (edit.rows) {
            out.frozenRows = frozen(frozenRows, edit)
        } else {
            out.frozenCols = frozen(frozenCols, edit)
            out.columnWidths.clear()
            for ((c, w) in columnWidths) edit.map(c)?.let { out.columnWidths[it] = w }
            out.columnRecords = columnRecords.mapNotNull { r -> edit.map(r.first, r.last)?.let { r.copy(first = it.first, last = it.last) } }
        }
        out.merged = merged.mapNotNull(edit::map).filter { !it.isCell }
        out.tables = tables.mapNotNull { t ->
            t.edited(edit)?.also { new ->
                // The heading of a new column has to say what the table calls it.
                if (new.headerRows > 0) new.columns.forEachIndexed { i, name ->
                    if (name !in t.columns) out[CellRef(new.area.top, new.area.left + i)] = name
                }
            }
        }
        return out
    }

    /** Gives freshly inserted rows or columns the formatting of row or column [like]. */
    internal fun formatLike(edit: StructureEdit, like: Int) {
        val new = edit.at until edit.at + edit.count
        if (edit.rows) {
            val source = styles.inRows(like, like).map { it.key.col to it.value }.toList()
            for (r in new) for ((c, st) in source) styles[CellRef(r, c)] = st
        } else {
            val source = styles.entries.filter { it.key.col == like }.map { it.key.row to it.value }
            for (c in new) {
                for ((r, st) in source) styles[CellRef(r, c)] = st
                columnWidth(like)?.let { columnWidths[c] = it }
            }
        }
    }

    private fun frozen(count: Int, edit: StructureEdit): Int = when {
        count == 0 || edit.at >= count -> count
        edit.count >= 0 -> count + edit.count
        else -> count - minOf(count - edit.at, -edit.count)
    }

    /**
     * Sorts the rows of [area] by the values in column [col]. Formulas move as if they were copied, so one that adds up
     * its own row still does; rows without a value come last.
     */
    fun sortRows(area: CellArea, col: Int, ascending: Boolean, evaluator: Evaluator, locale: Locale = Locale.getDefault()) {
        val last = minOf(area.bottom, usedMaxRow)
        if (last <= area.top) return
        val order = CellOrder(locale)
        val keys = (area.top..last).map { r -> r to order.key(evaluator.value(this, CellRef(r, col))) }
        val sorted = keys.sortedWith { a, b ->
            when {
                a.second.empty != b.second.empty -> if (a.second.empty) 1 else -1
                ascending -> a.second.compareTo(b.second)
                else -> b.second.compareTo(a.second)
            }
        }
        val target = HashMap<Int, Int>()
        sorted.forEachIndexed { i, (row, _) -> if (row != area.top + i) target[row] = area.top + i }
        if (target.isEmpty()) return
        val part = CellArea(area.top, area.left, last, area.right)

        fun <V : Any> CellMap<V>.reorder(change: (V, Int) -> V = { v, _ -> v }) {
            val moving = inRows(part.top, part.bottom).filter { it.key in part && it.key.row in target }.map { it.key to it.value }.toList()
            for ((ref, _) in moving) remove(ref)
            for ((ref, v) in moving) {
                val row = target.getValue(ref.row)
                this[CellRef(row, ref.col)] = change(v, row - ref.row)
            }
        }
        val formulas = cells.inRows(part.top, part.bottom).filter { it.key in part && it.value.startsWith("=") && it.key.row in target }.map { it.key }.toList()
        // What a formula works out to may be another value in its new place.
        for (ref in formulas) { cachedValues.remove(ref); formulaMeta.remove(ref) }
        cells.reorder { raw, rows -> if (raw.length > 1 && raw[0] == '=') FormulaRefs.shift(raw, rows, 0) else raw }
        cachedValues.reorder()
        styles.reorder()
        richText.reorder()
        for (r in target.values) for (c in part.left..minOf(part.right, maxCol)) touched[CellRef(r, c)] = true
    }

    private companion object {
        val ids = AtomicLong()
        val OWN_PARTS = setOf(
            "drawing", "legacyDrawing", "legacyDrawingHF", "picture", "oleObjects", "controls", "tableParts", "customProperties", "webPublishItems", "pageSetup",
        )
    }
}

/** The order of values in a sorted column: numbers, text as the language sorts it, TRUE and FALSE, errors. */
internal class CellOrder(locale: Locale) {
    private val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }

    class Key(val rank: Int, val number: Double, val text: CollationKey?) : Comparable<Key> {
        val empty get() = rank == 4
        override fun compareTo(other: Key): Int = when {
            rank != other.rank -> rank.compareTo(other.rank)
            text != null && other.text != null -> text.compareTo(other.text)
            else -> number.compareTo(other.number)
        }
    }

    fun key(v: Value): Key = when (v) {
        is Value.Num -> Key(0, v.v, null)
        is Value.Text -> if (v.v.isEmpty()) Key(4, 0.0, null) else Key(1, 0.0, collator.getCollationKey(v.v))
        is Value.Bool -> Key(2, if (v.v) 1.0 else 0.0, null)
        is Value.Err -> Key(3, 0.0, null)
        Value.Empty -> Key(4, 0.0, null)
    }
}

/** A name for a formula or an area; [scope] is the id of the sheet it belongs to, null for the whole workbook. */
data class DefinedName(val name: String, val formula: String, val scope: Long?, /** Further attributes from the file, e.g. `hidden`. */ val attrs: Map<String, String> = emptyMap())

class Workbook(val sheets: MutableList<Sheet>) {

    var names: List<DefinedName> = emptyList()

    /** Dates are counted from 1904 instead of 1900, as in files from old versions of Excel for the Mac. */
    var date1904: Boolean = false

    /** In a CSV file: whether `1,234` is a number with thousands (true) or with decimals (false). */
    var commaGroups: Boolean = false

    /** The file has no number formats: cells show what is written in it. */
    var asWritten: Boolean = false

    /** The sheet that is open. */
    var active: Int = 0

    /** Added to a stored date to get the usual count of days since 1899-12-30. */
    val dateOffset: Int get() = if (date1904) 1462 else 0

    fun sheet(name: String): Sheet? = sheets.firstOrNull { it.name.equals(name, ignoreCase = true) }

    /** The same sheets in a list of their own. Sheets in a snapshot must not be changed any more: see [writable]. */
    fun snapshot(): Workbook = Workbook(ArrayList(sheets)).also {
        it.names = names
        it.date1904 = date1904
        it.commaGroups = commaGroups
        it.asWritten = asWritten
        it.active = active
    }

    /** Puts a fresh copy in the place of sheet [index] and returns it, so that snapshots keep the old one. */
    fun writable(index: Int): Sheet = sheets[index].copy().also { sheets[index] = it }

    /**
     * Inserts (positive [count]) or removes (negative) rows or columns at [at]; every formula, name and area follows.
     * New rows look like row [like] (counted before the change), new columns like that column.
     */
    fun restructure(index: Int, rows: Boolean, at: Int, count: Int, like: Int? = null) {
        if (count == 0) return
        val edit = StructureEdit(rows, at, count)
        val before = sheets[index]
        val name = before.name
        val changed = before.restructured(edit)
        if (count > 0 && like != null) changed.formatLike(edit, edit.map(like) ?: like)
        sheets[index] = changed
        rewrite(
            own = changed,
            formula = { sheet, f -> FormulaRefs.edit(f, name, sheet.id == before.id, edit)?.let { it.formula to it.resized } },
            xml = { sheet, x, formula -> SheetXmlRefs.rewrite(x, edit.takeIf { sheet.id == before.id }, formula) },
            charts = { sheet, c -> c.edited(name, sheet.id == before.id, edit) },
        )
        names = names.map { n -> FormulaRefs.edit(n.formula, name, home = false, edit)?.let { n.copy(formula = it.formula) } ?: n }
    }

    /** Renames a sheet; formulas, names and charts that mention it follow. */
    fun rename(index: Int, name: String) {
        val old = sheets[index].name
        if (old == name) return
        val sheet = writable(index)
        sheet.name = name
        rewrite(
            own = sheet,
            formula = { _, f -> FormulaRefs.rename(f, old, name).takeIf { it != f }?.let { it to false } },
            charts = { _, c -> c.renamed(old, name) },
        )
        names = names.map { it.copy(formula = FormulaRefs.rename(it.formula, old, name)) }
    }

    /** Puts a copy of sheet [index] behind it, called `Name (2)`, and returns where it is. */
    fun duplicate(index: Int): Int {
        val old = sheets[index]
        val base = old.name.replace(Regex(""" \(\d+\)$"""), "")
        var n = 2
        fun candidate() = " ($n)".let { base.take(31 - it.length) + it }
        while (sheet(candidate()) != null) n++
        val new = old.duplicate(candidate())
        for ((ref, raw) in new.cells.entries.filter { it.value.startsWith("=") }.map { it.key to it.value }) {
            FormulaRefs.rename(raw, old.name, new.name).let { if (it != raw) new.cells[ref] = it }
        }
        sheets.add(index + 1, new)
        names = names + names.filter { it.scope == old.id }.map { it.copy(formula = FormulaRefs.rename(it.formula, old.name, new.name), scope = new.id) }
        return index + 1
    }

    /** Removes a sheet; references to it become `#REF!`. */
    fun removeSheet(index: Int) {
        val gone = sheets.removeAt(index)
        rewrite(own = null, formula = { _, f -> FormulaRefs.remove(f, gone.name).takeIf { it != f }?.let { it to true } })
        names = names.filter { it.scope != gone.id }.map { it.copy(formula = FormulaRefs.remove(it.formula, gone.name)) }
    }

    /**
     * Rewrites the formulas of every sheet. [formula] gives the new text and whether the result may change too, or null
     * to leave a formula alone. Sheets that change are replaced by copies; [own] is one already.
     */
    private fun rewrite(
        own: Sheet?,
        formula: (Sheet, String) -> Pair<String, Boolean>?,
        xml: (Sheet, String, (String) -> String?) -> String = { _, x, f -> SheetXmlRefs.rewrite(x, null, f) },
        charts: (Sheet, ChartSpec) -> ChartSpec = { _, c -> c },
    ) {
        for (i in sheets.indices) {
            val sheet = sheets[i]
            var copy: Sheet? = sheet.takeIf { it === own }
            fun target() = copy ?: writable(i).also { copy = it }

            val formulas = sheet.cells.entries.asSequence().filter { it.value.length > 1 && it.value[0] == '=' }
                .mapNotNull { (ref, raw) -> formula(sheet, raw)?.let { ref to it } }.toList()
            for ((ref, new) in formulas) {
                val t = target()
                t.cells[ref] = new.first
                if (new.second) t.touched[ref] = true
            }
            val extra = sheet.extraXml.map { (k, v) -> k to xml(sheet, v) { f -> formula(sheet, f)?.first } }
            if (extra != sheet.extraXml) target().let { it.extraXml.clear(); it.extraXml += extra }
            val specs = sheet.charts.map { charts(sheet, it) }
            if (specs != sheet.charts) target().charts = specs
        }
    }

    companion object {
        fun empty(name: String = "Sheet1") = Workbook(mutableListOf(Sheet(name)))
    }
}

/** Evaluated cell value. */
sealed class Value {
    data class Num(val v: Double) : Value()
    data class Text(val v: String) : Value()
    data class Bool(val v: Boolean) : Value()
    data class Err(val code: String) : Value()
    object Empty : Value()

    fun display(): String = when (this) {
        is Num -> formatNumber(v)
        is Text -> v
        is Bool -> if (v) "TRUE" else "FALSE"
        is Err -> code
        Empty -> ""
    }

    companion object {
        /** As a cell without a number format shows it: up to ten digits, very small and very large numbers with an exponent. */
        fun formatNumber(d: Double): String {
            if (d.isNaN() || d.isInfinite()) return "#NUM!"
            if (d == Math.rint(d) && abs(d) < 1e15) return d.toLong().toString()
            val size = abs(d)
            if (size >= 1e15 || size < 1e-4 && BigDecimal(plain(d)).stripTrailingZeros().scale() > 9) return exponent(d, 6)
            val whole = if (size < 1) 0 else floor(log10(size)).toInt() + 1
            val decimals = if (whole == 0) 9 else (10 - whole).coerceAtLeast(0)
            return tidy(BigDecimal(d).round(MathContext(15)).setScale(decimals, RoundingMode.HALF_UP))
        }

        /** Up to 15 digits, as in Excel's formula bar and when a number becomes part of a text. */
        fun plain(d: Double): String {
            if (d.isNaN() || d.isInfinite()) return "#NUM!"
            val size = abs(d)
            if (d == Math.rint(d) && size < 1e15) return d.toLong().toString()
            return if (size >= 1e21 || size < 1e-9) exponent(d, 15) else tidy(BigDecimal(d).round(MathContext(15)))
        }

        /** As it is kept in a cell: reading it again gives exactly the same number. */
        fun raw(d: Double): String =
            if (d.isNaN() || d.isInfinite()) "#NUM!" else if (d == Math.rint(d) && abs(d) < 1e15) d.toLong().toString() else d.toString()

        private fun tidy(n: BigDecimal): String = n.stripTrailingZeros().let { if (it.signum() == 0) "0" else it.toPlainString() }

        private fun exponent(d: Double, digits: Int): String {
            val n = BigDecimal(d).round(MathContext(digits)).stripTrailingZeros()
            val power = n.precision() - n.scale() - 1
            val mantissa = n.movePointLeft(power).stripTrailingZeros().toPlainString()
            return "${mantissa}E${if (power < 0) "-" else "+"}${abs(power).toString().padStart(2, '0')}"
        }
    }
}

/** Implemented by the formula engine; lives here to keep [Sheet.sortRows] decoupled. */
interface Evaluator {
    fun value(sheet: Sheet, ref: CellRef): Value
}
