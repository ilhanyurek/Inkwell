package com.office.core.odf

import com.office.core.formula.FormulaEngine
import com.office.core.formula.FormulaRefs
import com.office.core.formula.MAX_COLS
import com.office.core.formula.MAX_ROWS
import com.office.core.formula.SheetNames
import com.office.core.sheet.BorderSide
import com.office.core.sheet.CellArea
import com.office.core.sheet.CellRef
import com.office.core.sheet.CellStyle
import com.office.core.sheet.HAlign
import com.office.core.sheet.NumberFormat
import com.office.core.sheet.Sheet
import com.office.core.sheet.Value
import com.office.core.sheet.Workbook
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlNode
import com.office.core.xml.XmlText
import com.office.core.xml.XmlWriter
import com.office.core.xml.withChildren
import com.office.core.xml.xmlEscape
import com.office.core.zip.ZipPackage
import java.io.OutputStream
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

/**
 * Writes a [Workbook] as an OpenDocument spreadsheet. Over an original file only the cells that changed are written
 * anew; charts, notes, links, styles and everything else that this app does not know stay as they were.
 */
object OdsWriter {

    fun write(workbook: Workbook, output: OutputStream, original: ZipPackage? = null) {
        val file = original?.takeIf { it.contains("content.xml") }?.let { runCatching { OdsFile(it) }.getOrNull() }
        ZipPackage.write(output, Saving(workbook.snapshot().also { FormulaEngine(it).storeArrays() }, file).entries())
    }

    private const val TOTAL_COLS = MAX_COLS
    private const val TOTAL_ROWS = MAX_ROWS

    /** Attributes that say what is in a cell. */
    private val VALUE_ATTRS = setOf(
        "table:formula", "office:value-type", "office:value", "office:date-value", "office:time-value", "office:boolean-value", "office:string-value",
        "office:currency", "calcext:value-type", "table:number-matrix-columns-spanned", "table:number-matrix-rows-spanned",
    )
    private val PLACE_ATTRS = setOf("table:number-columns-repeated", "table:number-columns-spanned", "table:number-rows-spanned")

    private class Saving(private val book: Workbook, private val file: OdsFile?) {
        private val engine = FormulaEngine(book)
        private val styles = file?.styles
        private val used = HashSet<String>().also { set -> styles?.allNames?.let(set::addAll) }
        private val newStyles = StringBuilder()
        private val formats = HashMap<String, String?>()
        private val cellStyles = HashMap<CellStyle, String?>()
        private val columnStyles = HashMap<String, String>()
        private val rowStyles = HashMap<String, String>()
        private val sources: Map<Int, Sheet> = if (file == null) emptyMap() else book.sheets.mapNotNull { s -> s.source?.relId?.toIntOrNull()?.takeIf { s.source?.path == "content.xml" && it < file.tables.size }?.let { it to s } }.toMap()

        /** What a reference of the original file is now. */
        private val changes: Boolean = file != null && file.tables.indices.any { i -> sources[i].let { it == null || it.structureEdits.isNotEmpty() || it.name != it.source!!.name } }

        private fun now(reference: String, home: Sheet?): String {
            var f = reference
            for ((i, t) in file!!.tables.withIndex()) {
                val name = t.attr("table:name").orEmpty()
                val sheet = sources[i]
                if (sheet == null) f = FormulaRefs.remove(f, name)
                else for (e in sheet.structureEdits) FormulaRefs.edit(f, name, home === sheet, e)?.let { f = it.formula }
            }
            val renamed = sources.values.filter { it.name != it.source!!.name }
            renamed.forEachIndexed { i, s -> f = FormulaRefs.rename(f, s.source!!.name, "InkwellSheet$i") }
            renamed.forEachIndexed { i, s -> f = FormulaRefs.rename(f, "InkwellSheet$i", s.name) }
            return f
        }

        /** An element of the original with every address in it brought up to date. */
        private fun current(e: XmlElement, home: Sheet?): XmlElement {
            if (!changes) return e
            var changed = false
            val attributes = e.attributes.entries.associateTo(LinkedHashMap()) { (k, v) ->
                val name = k.substringAfter(':')
                val new = when {
                    v.isEmpty() -> v
                    name.endsWith("address") || name.endsWith("addresses") || name == "print-ranges" || name == "notify-on-update-of-ranges" || name == "linked-cell" || name == "source-cell-range" ->
                        OdfFormula.changed(v) { now(it, home) }.ifEmpty { if (name == "print-ranges") "" else v }
                    (name == "condition" || name == "value" && k.startsWith("calcext") || name == "expression" || name == "formula") && v.contains('[') -> OdfFormula.changedInBrackets(v) { now(it, home) }
                    else -> v
                }
                if (new != v) changed = true
                k to new
            }
            if (attributes["table:print-ranges"] == "") attributes.remove("table:print-ranges")
            val children = e.children.map { c -> if (c is XmlElement) current(c, home).also { if (it !== c) changed = true } else c }
            return if (changed) XmlElement(e.name, attributes, children) else e
        }

        // --- styles --------------------------------------------------------------------------

        private var count = 0
        private fun fresh(prefix: String): String { while (true) "$prefix${++count}".let { if (used.add(it)) return it } }

        private fun format(code: String): String? = formats.getOrPut(code) {
            val name = fresh("IwN")
            OdfFormats.write(code, name)?.let { newStyles.append(it); name }
        }

        /** The name of the style of a cell; null when it needs none. */
        private fun name(st: CellStyle?): String? = if (st == null) null else cellStyles.getOrPut(st) {
            val old = st.sourceXf?.let { styles?.style(it) }
            val oldName = st.sourceXf?.let { styles?.names?.getOrNull(it) }
            if (old == st) oldName
            else if (st.copy(sourceXf = null).isDefault && old == null) "Default"
            else fresh("IwCe").also { style(it, st, old, oldName) }
        }

        private fun hex(c: Long) = "#%06x".format(Locale.ROOT, c and 0xFFFFFF)

        private fun border(s: BorderSide?): String {
            if (s == null) return "none"
            val width = when (s.style) { "hair" -> "0.05pt"; "medium", "mediumDashed", "mediumDashDot", "mediumDashDotDot" -> "1.76pt"; "thick" -> "2.49pt"; "double" -> "2.49pt"; else -> "0.74pt" }
            val kind = when (s.style) { "double" -> "double"; "dashed", "mediumDashed" -> "dashed"; "dotted" -> "dotted"; "dashDot", "mediumDashDot", "slantDashDot" -> "dash-dot"; "dashDotDot", "mediumDashDotDot" -> "dash-dot-dot"; else -> "solid" }
            return "$width $kind ${hex(s.color ?: 0)}"
        }

        private fun style(name: String, st: CellStyle, old: CellStyle?, oldName: String?) {
            val from = oldName?.let { styles?.element(it) }
            val automatic = oldName != null && styles!!.isAutomatic(oldName)
            val was = old ?: CellStyle.DEFAULT
            val attributes = linkedMapOf("style:name" to name, "style:family" to "table-cell")
            attributes["style:parent-style-name"] = if (automatic) from?.attr("style:parent-style-name") ?: "Default" else oldName ?: "Default"
            if (automatic) from?.attr("style:data-style-name")?.let { attributes["style:data-style-name"] = it }
            if (st.numFmt != was.numFmt) {
                val f = st.numFmt?.let(::format)
                if (f != null) attributes["style:data-style-name"] = f else if (was.numFmt != null) attributes["style:data-style-name"] = general()
            }
            val parts = LinkedHashMap<String, LinkedHashMap<String, String>>()
            fun part(tag: String) = parts.getOrPut(tag) { LinkedHashMap(if (automatic) from?.child(tag)?.attributes.orEmpty() else emptyMap()) }
            listOf("table-cell-properties", "paragraph-properties", "text-properties").forEach { part(it) }
            val cell = part("table-cell-properties")
            val text = part("text-properties")
            if (st.fill != was.fill) cell["fo:background-color"] = st.fill?.let(::hex) ?: "transparent"
            if (st.borders != was.borders) {
                cell.keys.filter { it.startsWith("fo:border") || it.startsWith("style:border-line-width") }.forEach(cell::remove)
                cell["fo:border-left"] = border(st.borders?.left)
                cell["fo:border-top"] = border(st.borders?.top)
                cell["fo:border-right"] = border(st.borders?.right)
                cell["fo:border-bottom"] = border(st.borders?.bottom)
            }
            if (st.wrap != was.wrap) cell["fo:wrap-option"] = if (st.wrap) "wrap" else "no-wrap"
            if (st.hAlign != was.hAlign) {
                cell["style:text-align-source"] = if (st.hAlign == null) "value-type" else "fix"
                part("paragraph-properties")["fo:text-align"] = when (st.hAlign) { HAlign.CENTER -> "center"; HAlign.RIGHT -> "end"; else -> "start" }
            }
            fun each(key: String, value: String) { text["fo:$key"] = value; text["style:$key-asian"] = value; text["style:$key-complex"] = value }
            if (st.bold != was.bold) each("font-weight", if (st.bold) "bold" else "normal")
            if (st.italic != was.italic) each("font-style", if (st.italic) "italic" else "normal")
            if (st.fontSizePt != was.fontSizePt) st.fontSizePt?.let { each("font-size", "${it}pt") } ?: listOf("fo:font-size", "style:font-size-asian", "style:font-size-complex").forEach(text::remove)
            if (st.underline != was.underline) {
                text["style:text-underline-style"] = if (st.underline) "solid" else "none"
                if (st.underline) { text["style:text-underline-width"] = "auto"; text["style:text-underline-color"] = "font-color" }
            }
            if (st.strike != was.strike) { text["style:text-line-through-style"] = if (st.strike) "solid" else "none"; if (st.strike) text["style:text-line-through-type"] = "single" }
            val recolored = st.fontColor != was.fontColor
            if (recolored) {
                if (st.fontColor != null) { text["fo:color"] = hex(st.fontColor); text.remove("style:use-window-font-color") } else { text.remove("fo:color"); text["style:use-window-font-color"] = "true" }
            }
            val children = ArrayList<XmlNode>()
            for ((tag, a) in parts) {
                // The colour of the theme in the original would win over the new one.
                val kept = if (automatic) from?.child(tag)?.children.orEmpty().filter { !(recolored && it is XmlElement && it.localName == "char-complex-color") } else emptyList()
                if (a.isNotEmpty() || kept.isNotEmpty()) children += XmlElement("style:$tag", a, kept)
            }
            if (automatic) children += from?.children("map").orEmpty()
            XmlWriter.append(newStyles, XmlElement("style:style", attributes, children))
        }

        private var general: String? = null
        private fun general(): String = general ?: fresh("IwN").also {
            general = it
            newStyles.append("""<number:number-style style:name="$it"><number:number number:min-integer-digits="1"/></number:number-style>""")
        }

        private fun columnStyle(width: Float) = columnStyles.getOrPut("$width") {
            fresh("IwCo").also {
                newStyles.append("""<style:style style:name="$it" style:family="table-column"><style:table-column-properties fo:break-before="auto" style:column-width="${cm(OdsFile.emu(width) / 360000.0)}"/></style:style>""")
            }
        }

        private fun rowStyle(height: Float?) = rowStyles.getOrPut("$height") {
            fresh("IwRo").also {
                val size = if (height == null) """style:use-optimal-row-height="true"""" else """style:row-height="${cm(height / 72 * 2.54)}" style:use-optimal-row-height="false""""
                newStyles.append("""<style:style style:name="$it" style:family="table-row"><style:table-row-properties fo:break-before="auto" $size/></style:style>""")
            }
        }

        private fun cm(v: Double) = "%.3fcm".format(Locale.ROOT, v)

        // --- output with repeats -------------------------------------------------------------

        /** Writes elements one after another; equal neighbours become one element with a repeat count. */
        private class Runs(private val out: StringBuilder, private val attribute: String, private val limit: Int) {
            private var head = ""
            private var body = ""
            private var tag = ""
            private var count = 0
            var written = 0
                private set

            fun add(tag: String, head: String, body: String, n: Int = 1) {
                val left = minOf(n, limit - written)
                if (left <= 0) return
                written += left
                if (count > 0 && tag == this.tag && head == this.head && body == this.body) { count += left; return }
                flush()
                this.tag = tag
                this.head = head
                this.body = body
                count = left
            }

            fun flush() {
                if (count == 0) return
                out.append('<').append(tag).append(head)
                if (count > 1) out.append(' ').append(attribute).append("=\"").append(count).append('"')
                if (body.isEmpty()) out.append("/>") else out.append('>').append(body).append("</").append(tag).append('>')
                count = 0
            }
        }

        private fun attributes(a: Map<String, String>) = buildString { for ((k, v) in a) append(' ').append(k).append("=\"").append(xmlEscape(v, attribute = true)).append('"') }
        private fun write(nodes: List<XmlNode>) = buildString { nodes.forEach { XmlWriter.append(this, it) } }

        // --- tables ---------------------------------------------------------------------------

        private inner class Table(private val sheet: Sheet) {
            private val index = sheet.source?.relId?.toIntOrNull()?.takeIf { sources[it] === sheet }
            private val element: XmlElement? = index?.let { file!!.tables[it] }
            private val old: Sheet? = index?.let { file!!.workbook.sheets[it] }
            private val rowEdits = sheet.structureEdits.filter { it.rows }
            private val colEdits = sheet.structureEdits.filter { !it.rows }

            /** The last column where something is fixed to a cell, such as a picture. */
            private fun lastObject(e: XmlElement?): Int {
                var last = 0
                for (r in e?.elements.orEmpty()) when (r.localName) {
                    "table-row" -> {
                        var c = 0
                        for (x in r.elements) {
                            val n = (x.attributes["table:number-columns-repeated"]?.toIntOrNull() ?: 1).coerceIn(1, TOTAL_COLS)
                            if (x.children.isNotEmpty() && c + n < TOTAL_COLS - 2) last = maxOf(last, c + n - 1)
                            c += n
                        }
                    }
                    "table-rows", "table-header-rows", "table-row-group" -> last = maxOf(last, lastObject(r))
                }
                return last
            }

            private fun after(edits: List<com.office.core.sheet.StructureEdit>, i: Int): Int? { var x: Int? = i; for (e in edits) x = x?.let { e.map(it) }; return x }

            // Beyond these the original goes on unchanged; no single cell there was touched.
            private val margin = sheet.structureEdits.sumOf { abs(it.count) }.coerceAtMost(100_000)
            private val cols = minOf(TOTAL_COLS, maxOf(
                maxOf(sheet.usedMaxCol, old?.usedMaxCol ?: 0, sheet.columnWidths.keys.maxOrNull() ?: 0, lastObject(element)),
                maxOf(sheet.merged.maxOfOrNull { it.right.coerceAtMost(TOTAL_COLS - 2) } ?: 0, colEdits.maxOfOrNull { it.at } ?: 0, if (element == null) sheet.columnRecords.maxOfOrNull { it.first } ?: 0 else 0),
            ) + 2 + if (colEdits.isEmpty()) 0 else margin)
            private val rows = minOf(TOTAL_ROWS, maxOf(
                maxOf(sheet.usedMaxRow, old?.usedMaxRow ?: 0, sheet.recordedRows.maxOrNull() ?: 0),
                maxOf(sheet.merged.maxOfOrNull { it.bottom.coerceAtMost(TOTAL_ROWS - 2) } ?: 0, rowEdits.maxOfOrNull { it.at } ?: 0),
            ) + 2 + if (rowEdits.isEmpty()) 0 else margin)

            /** The original column of each new one; -1 for one that was inserted. */
            private val from = IntArray(cols) { -1 }.also { a -> for (i in 0 until cols) after(colEdits, i)?.let { if (it < cols) a[it] = i } }

            private fun byRow(s: Sheet?): Map<Int, List<CellRef>> {
                if (s == null) return emptyMap()
                val out = HashMap<Int, ArrayList<CellRef>>()
                for ((r, _) in s.cells) out.getOrPut(r.row) { ArrayList() } += r
                for ((r, _) in s.styles) if (r !in s.cells) out.getOrPut(r.row) { ArrayList() } += r
                return out
            }

            private val newRows = byRow(sheet)
            private val oldRows = byRow(old)
            private fun areas(s: Sheet?): Map<Int, List<CellArea>> {
                val out = HashMap<Int, ArrayList<CellArea>>()
                for (a in s?.merged.orEmpty()) for (r in a.top..minOf(a.bottom, a.top + 5000)) out.getOrPut(r) { ArrayList() } += a
                return out
            }
            private val newAreas = areas(sheet)
            private val oldAreas = areas(old)

            fun write(out: StringBuilder) {
                if (element == null) {
                    val look = sheet.state?.let { fresh("IwTa").also { n -> newStyles.append("""<style:style style:name="$n" style:family="table"><style:table-properties table:display="false"/></style:style>""") } }
                    val print = book.names.firstOrNull { it.scope == sheet.id && it.name.equals("_xlnm.Print_Area", ignoreCase = true) }
                        ?.let { n -> OdfFormula.addresses(n.formula) }?.let { """ table:print-ranges="${xmlEscape(it, attribute = true)}"""" }.orEmpty()
                    out.append("""<table:table table:name="${xmlEscape(sheet.name, attribute = true)}"${look?.let { """ table:style-name="$it"""" } ?: ""}$print>""")
                    freshColumns(out)
                    val runs = Runs(out, "table:number-rows-repeated", TOTAL_ROWS)
                    for (r in 0 until rows - 1) row(runs, null, -1, r)
                    runs.flush()
                    out.append("</table:table>")
                    return
                }
                val e = current(XmlElement(element.name, element.attributes, emptyList()), sheet)
                out.append('<').append(e.name).append(attributes(LinkedHashMap(e.attributes).also { it["table:name"] = sheet.name })).append('>')
                val lastColumn = element.children.indexOfLast { it is XmlElement && it.localName in COLUMNS }
                val lastRow = element.children.indexOfLast { it is XmlElement && it.localName in ROWS }
                element.children.forEachIndexed { i, c ->
                    if (c !is XmlElement) { XmlWriter.append(out, c); return@forEachIndexed }
                    when (c.localName) {
                        in COLUMNS -> columns(out, c)
                        in ROWS -> rows(out, c, last = i == lastRow)
                        "named-expressions" -> {}
                        else -> XmlWriter.append(out, current(c, sheet))
                    }
                    if (i == lastColumn && lastRow < 0) { val runs = Runs(out, "table:number-rows-repeated", TOTAL_ROWS); for (r in nextRow until rows - 1) row(runs, null, -1, r); runs.flush() }
                }
                names(sheet)?.let { out.append(it) }
                out.append("</").append(e.name).append('>')
            }

            // columns

            private var oldColumn = 0
            private var nextColumn = 0
            private var before: XmlElement? = null

            private fun freshColumns(out: StringBuilder) {
                val runs = Runs(out, "table:number-columns-repeated", TOTAL_COLS)
                for (c in 0 until cols) {
                    val a = LinkedHashMap<String, String>()
                    sheet.columnWidth(c)?.let { a["table:style-name"] = columnStyle(it) }
                    if (sheet.isColumnHidden(c)) a["table:visibility"] = "collapse"
                    name(sheet.columnRecord(c)?.style)?.let { a["table:default-cell-style-name"] = it }
                    runs.add("table:table-column", attributes(a), "")
                }
                runs.flush()
            }

            private fun columns(out: StringBuilder, e: XmlElement) {
                if (e.localName != "table-column") {
                    val inner = StringBuilder()
                    e.elements.forEach { if (it.localName in COLUMNS) columns(inner, it) else XmlWriter.append(inner, it) }
                    if (inner.isNotEmpty()) out.append('<').append(e.name).append(attributes(e.attributes)).append('>').append(inner).append("</").append(e.name).append('>')
                    return
                }
                val n = (e.attributes["table:number-columns-repeated"]?.toIntOrNull() ?: 1).coerceIn(1, TOTAL_COLS)
                val runs = Runs(out, "table:number-columns-repeated", TOTAL_COLS - nextColumn)
                fun add(source: XmlElement, c: Int) {
                    val a = LinkedHashMap(source.attributes)
                    a.remove("table:number-columns-repeated")
                    sheet.columnWidths[c]?.let { a["table:style-name"] = columnStyle(it) }
                    runs.add(source.name, attributes(a), "")
                    nextColumn++
                }
                for (i in 0 until n) {
                    val o = oldColumn + i
                    if (o >= cols) {
                        val a = LinkedHashMap(e.attributes)
                        a.remove("table:number-columns-repeated")
                        runs.add(e.name, attributes(a), "", n - i)
                        nextColumn = minOf(TOTAL_COLS, nextColumn + n - i)
                        break
                    }
                    val c = after(colEdits, o) ?: continue
                    while (nextColumn < c) add(before ?: e, nextColumn)
                    add(e, c)
                    before = e
                }
                oldColumn = minOf(TOTAL_COLS, oldColumn + n)
                runs.flush()
            }

            // rows

            private var oldRow = 0
            private var nextRow = 0

            private fun rows(out: StringBuilder, e: XmlElement, last: Boolean) {
                if (e.localName != "table-row") {
                    val inner = StringBuilder()
                    val at = e.elements.indexOfLast { it.localName in ROWS }
                    e.elements.forEachIndexed { i, c -> if (c.localName in ROWS) rows(inner, c, last && i == at) else XmlWriter.append(inner, c) }
                    if (inner.isNotEmpty()) out.append('<').append(e.name).append(attributes(e.attributes)).append('>').append(inner).append("</").append(e.name).append('>')
                    return
                }
                val n = (e.attributes["table:number-rows-repeated"]?.toIntOrNull() ?: 1).coerceIn(1, TOTAL_ROWS)
                val runs = Runs(out, "table:number-rows-repeated", TOTAL_ROWS - nextRow)
                val plain = LinkedHashMap(e.attributes).also { it.remove("table:number-rows-repeated") }
                var i = 0
                while (i < n) {
                    val o = oldRow + i
                    if (o >= rows) {
                        runs.add(e.name, attributes(plain), write(current(e, sheet).children), n - i)
                        nextRow = minOf(TOTAL_ROWS, nextRow + n - i)
                        break
                    }
                    i++
                    val r = after(rowEdits, o) ?: continue
                    while (nextRow < r) { row(runs, null, -1, nextRow); nextRow++ }
                    row(runs, e, o, r)
                    nextRow = r + 1
                }
                oldRow = minOf(TOTAL_ROWS, oldRow + n)
                // Cells below the last row the file knew.
                if (last) while (nextRow < rows - 1 && nextRow <= maxOf(sheet.usedMaxRow, sheet.merged.maxOfOrNull { it.bottom } ?: 0)) { row(runs, null, -1, nextRow); nextRow++ }
                runs.flush()
            }

            /** Row [r], which was row [o] of the original where it was described by [e]. */
            private fun row(runs: Runs, e: XmlElement?, o: Int, r: Int) {
                val attrs = LinkedHashMap(e?.attributes.orEmpty())
                attrs.remove("table:number-rows-repeated")
                val record = sheet.rowRecord(r)
                if (record != null && (e == null || record != old?.rowRecord(o))) {
                    attrs["table:style-name"] = rowStyle(record.heightPt)
                    if (record.hidden) attrs["table:visibility"] = "collapse" else attrs.remove("table:visibility")
                    name(record.style)?.let { attrs["table:default-cell-style-name"] = it }
                }
                val refs = newRows[r].orEmpty()
                val here = newAreas[r].orEmpty()
                if (e != null && !changes && colEdits.isEmpty() && same(refs, o) && sameAreas(here, oldAreas[o].orEmpty(), r - o)) {
                    runs.add(e.name, attributes(attrs), write(e.children))
                    return
                }
                val out = StringBuilder()
                val cells = Runs(out, "table:number-columns-repeated", TOTAL_COLS)
                // The original cells by column.
                val origin = arrayOfNulls<XmlElement>(cols)
                var tail: XmlElement? = null
                if (e != null) {
                    var c = 0
                    for (x in e.elements) {
                        if (x.localName != "table-cell" && x.localName != "covered-table-cell") continue
                        val n = (x.attributes["table:number-columns-repeated"]?.toIntOrNull() ?: 1).coerceIn(1, TOTAL_COLS)
                        for (k in c until minOf(c + n, cols)) origin[k] = x
                        c += n
                        if (c > cols) tail = x
                    }
                }
                val until = maxOf(refs.maxOfOrNull { it.col } ?: -1, here.maxOfOrNull { it.right.coerceAtMost(cols - 1) } ?: -1, if (e != null) cols - 1 else 0)
                for (c in 0..until) cell(cells, CellRef(r, c), from[c].takeIf { it >= 0 && e != null }?.let { origin[it] }, CellRef(maxOf(o, 0), maxOf(from[c], 0)), here)
                if (tail != null) {
                    val a = LinkedHashMap(tail.attributes).also { m -> PLACE_ATTRS.forEach(m::remove) }
                    if (tail.children.isEmpty()) cells.add("table:table-cell", attributes(a), "", TOTAL_COLS)
                }
                cells.flush()
                runs.add(e?.name ?: "table:table-row", attributes(attrs), out.toString())
            }

            private fun same(refs: List<CellRef>, o: Int): Boolean {
                val was = oldRows[o].orEmpty()
                return refs.size == was.size && refs.all { r -> CellRef(o, r.col).let { b -> sheet.cells[r] == old!!.cells[b] && sheet.styles[r] == old.styles[b] && sameValue(r, b) } }
            }

            /** A formula's stored value may be another one now although the formula is the same. */
            private fun sameValue(r: CellRef, b: CellRef): Boolean {
                if (sheet.cells[r]?.startsWith("=") != true) return true
                val v = engine.value(sheet, r)
                val w = old!!.cachedValues[b] ?: Value.Empty
                return v == w || v is Value.Num && w is Value.Num && abs(v.v - w.v) <= abs(v.v) * 1e-13 || v is Value.Err
            }

            private fun sameAreas(a: List<CellArea>, b: List<CellArea>, down: Int) =
                a.size == b.size && a.zip(b).all { (x, y) -> x.top == y.top + down && x.bottom == y.bottom + down && x.left == y.left && x.right == y.right }

            private fun cell(out: Runs, r: CellRef, e: XmlElement?, b: CellRef, areas: List<CellArea>) {
                val area = areas.firstOrNull { r in it }
                val top = area != null && area.top == r.row && area.left == r.col
                val raw = sheet.cells[r]
                val style = sheet.styles[r]
                val a = LinkedHashMap(e?.attributes.orEmpty())
                PLACE_ATTRS.forEach(a::remove)
                if (e == null || style != old!!.styles[b]) {
                    val n = name(style)
                    if (n == null) a.remove("table:style-name") else a["table:style-name"] = n
                }
                if (top) {
                    a["table:number-columns-spanned"] = (minOf(area!!.right, TOTAL_COLS - 1) - area.left + 1).toString()
                    a["table:number-rows-spanned"] = (minOf(area.bottom, TOTAL_ROWS - 1) - area.top + 1).toString()
                }
                val kept = e != null && raw == old!!.cells[b] && sameValue(r, b)
                val body = if (kept) write(e!!.children.map { if (it is XmlElement) current(it, sheet) else it }) else {
                    VALUE_ATTRS.forEach(a::remove)
                    val text = raw?.let { content(a, r, it) }.orEmpty()
                    write(e?.elements.orEmpty().filter { it.localName != "p" }.map { current(it, sheet) }) + text
                }
                out.add(if (area != null && !top) "table:covered-table-cell" else "table:table-cell", attributes(a), body)
            }

            /** Puts what is in the cell into its attributes and returns the paragraphs that show it. */
            private fun content(a: MutableMap<String, String>, r: CellRef, raw: String): String {
                val formula = raw.length > 1 && raw[0] == '='
                val code = sheet.style(r).numFmt
                val v = if (formula) engine.value(sheet, r) else FormulaEngine.literal(raw, book.commaGroups)
                if (formula) {
                    a["table:formula"] = OdfFormula.toOdf(raw)
                    sheet.formulaMeta[r]?.takeIf { it.isArray }?.let {
                        a["table:number-matrix-columns-spanned"] = it.cols.toString()
                        a["table:number-matrix-rows-spanned"] = it.rows.toString()
                    }
                }
                fun type(t: String) { a["office:value-type"] = t; a["calcext:value-type"] = t }
                val shown = NumberFormat.text(v, code, Locale.getDefault(), book.dateOffset)
                when (v) {
                    is Value.Num -> when {
                        NumberFormat.hasDay(code) && v.v + book.dateOffset in 0.0..2_958_465.0 -> { type("date"); a["office:date-value"] = moment(v.v + book.dateOffset) }
                        NumberFormat.isDate(code) -> { type("time"); a["office:time-value"] = duration(v.v) }
                        else -> { type(if (NumberFormat.isPercent(code)) "percentage" else "float"); a["office:value"] = Value.raw(v.v) }
                    }
                    is Value.Bool -> { type("boolean"); a["office:boolean-value"] = v.v.toString() }
                    is Value.Err -> { a["office:value-type"] = "string"; a["office:string-value"] = ""; a["calcext:value-type"] = "error" }
                    is Value.Text -> type("string")
                    Value.Empty -> if (formula) { type("string"); a["office:string-value"] = "" }
                }
                val text = if (v is Value.Text) (if (!formula && raw.startsWith("'")) raw.substring(1) else v.v) else shown
                return if (v == Value.Empty) "" else OdfText.paragraphs(text)
            }
        }

        private fun moment(serial: Double): String {
            val seconds = Math.round(serial * 86400)
            val days = seconds / 86400
            val date = LocalDate.of(1899, 12, 30).plusDays(if (days in 1..59) days + 1 else days)
            val rest = seconds % 86400
            return if (rest == 0L) date.toString() else "%sT%02d:%02d:%02d".format(Locale.ROOT, date, rest / 3600, rest / 60 % 60, rest % 60)
        }

        private fun duration(days: Double): String {
            val ms = Math.round(abs(days) * 86_400_000)
            val s = floor(ms / 1000.0).toLong()
            return "%sPT%02dH%02dM%02d%sS".format(Locale.ROOT, if (days < 0) "-" else "", s / 3600, s / 60 % 60, s % 60, if (ms % 1000 == 0L) "" else ".%03d".format(Locale.ROOT, ms % 1000))
        }

        // --- names -----------------------------------------------------------------------------

        private fun names(sheet: Sheet?): String? {
            // Names of Excel's own that did not come from such a file say what attributes say here.
            val own = book.names.filter { it.scope == sheet?.id && (!it.name.startsWith("_xlnm.", ignoreCase = true) || "table:base-cell-address" in it.attrs) }
            if (own.isEmpty()) return null
            val first = (sheet ?: book.sheets[0]).name
            val base = OdfFormula.toAddress(SheetNames.prefix(first) + "\$A\$1") ?: return null
            return own.joinToString("", "<table:named-expressions>", "</table:named-expressions>") { n ->
                val a = linkedMapOf("table:name" to n.name, "table:base-cell-address" to base)
                val area = OdfFormula.toAddress(n.formula)
                if (area != null) {
                    a["table:cell-range-address"] = area
                    n.attrs["table:range-usable-as"]?.let { a["table:range-usable-as"] = it }
                    "<table:named-range${attributes(a)}/>"
                } else {
                    a["table:expression"] = OdfFormula.toOdf(n.formula)
                    "<table:named-expression${attributes(a)}/>"
                }
            }
        }

        // --- the package --------------------------------------------------------------------------

        fun entries(): List<Pair<String, ByteArray>> {
            val body = StringBuilder()
            for (s in book.sheets) Table(s).write(body)
            val root = file?.content
            val attributes = LinkedHashMap(root?.attributes.orEmpty())
            for (m in Regex("""(xmlns:\w+)="([^"]*)"""").findAll(Odf.ROOT_NS)) attributes.putIfAbsent(m.groupValues[1], m.groupValues[2])
            attributes.putIfAbsent("xmlns:calcext", "urn:org:documentfoundation:names:experimental:calc:xmlns:calcext:1.0")
            attributes.putIfAbsent("office:version", "1.3")
            val content = buildString {
                append("""<?xml version="1.0" encoding="UTF-8"?><office:document-content""").append(attributes(attributes)).append('>')
                val before = root?.children.orEmpty().filter { !(it is XmlElement && it.localName in setOf("automatic-styles", "body")) }
                append(write(before))
                append("<office:automatic-styles>")
                root?.child("automatic-styles")?.children?.forEach { XmlWriter.append(this, if (it is XmlElement) current(it, null) else it) }
                append(newStyles).append("</office:automatic-styles><office:body>")
                val sheet = file?.spreadsheet
                append("<office:spreadsheet").append(attributes(sheet?.attributes.orEmpty())).append('>')
                var done = false
                fun all() { if (!done) { append(body); names(null)?.let { append(it) }; done = true } }
                if (sheet == null && book.date1904) append("""<table:calculation-settings><table:null-date table:date-value="1904-01-01"/></table:calculation-settings>""")
                sheet?.children?.forEach { c ->
                    when {
                        c is XmlElement && c.localName == "table" -> all()
                        c is XmlElement && c.localName == "named-expressions" -> all()
                        // What describes a sheet that is gone goes with it.
                        c is XmlElement -> XmlWriter.append(this, current(c, null))
                        else -> XmlWriter.append(this, c)
                    }
                }
                all()
                append("</office:spreadsheet></office:body></office:document-content>")
            }
            val views = views()
            if (file == null) {
                val list = arrayListOf(
                    "mimetype" to Odf.ODS_MIME,
                    "META-INF/manifest.xml" to Odf.manifest(Odf.ODS_MIME, if (views != null) listOf("settings.xml" to "text/xml") else emptyList()),
                    "content.xml" to content,
                    "styles.xml" to STYLES,
                    "meta.xml" to Odf.meta(),
                )
                if (views != null) list += "settings.xml" to views
                return list.map { (k, v) -> k to v.toByteArray(Charsets.UTF_8) }
            }
            val objects = if (changes) Regex("""^[^/]+/content\.xml$""") else null
            val out = file.pkg.entries.mapTo(ArrayList()) { (k, v) ->
                k to when {
                    k == "content.xml" -> content.toByteArray(Charsets.UTF_8)
                    k == "settings.xml" && views != null -> views.toByteArray(Charsets.UTF_8)
                    // Charts say which cells they show.
                    objects?.matches(k) == true -> runCatching { XmlWriter.write(current(file!!.pkg.xml(k)!!, null), declaration = true).toByteArray(Charsets.UTF_8) }.getOrDefault(v)
                    else -> v
                }
            }
            if (views != null && !file.pkg.contains("settings.xml")) {
                out += "settings.xml" to views.toByteArray(Charsets.UTF_8)
                out.replaceAll { (k, v) -> k to if (k == "META-INF/manifest.xml") String(v, Charsets.UTF_8).replace("</manifest:manifest>", """<manifest:file-entry manifest:full-path="settings.xml" manifest:media-type="text/xml"/></manifest:manifest>""").toByteArray(Charsets.UTF_8) else v }
            }
            return out
        }

        /** The settings with frozen rows and columns and the open sheet; null when there is nothing to say. */
        private fun views(): String? {
            val root = file?.let { f -> runCatching { f.pkg.xml("settings.xml") }.getOrNull() }
            val open = book.sheets.getOrNull(book.active) ?: book.sheets.first()
            fun item(name: String, type: String, value: String) = """<config:config-item config:name="$name" config:type="$type">${xmlEscape(value)}</config:config-item>"""
            fun entry(s: Sheet) = """<config:config-item-map-entry config:name="${xmlEscape(s.name, attribute = true)}">""" +
                item("HorizontalSplitMode", "short", if (s.frozenCols > 0) "2" else "0") + item("VerticalSplitMode", "short", if (s.frozenRows > 0) "2" else "0") +
                item("HorizontalSplitPosition", "int", s.frozenCols.toString()) + item("VerticalSplitPosition", "int", s.frozenRows.toString()) +
                item("ActiveSplitRange", "short", if (s.frozenRows > 0) (if (s.frozenCols > 0) "3" else "2") else if (s.frozenCols > 0) "3" else "2") +
                item("PositionLeft", "int", "0") + item("PositionRight", "int", s.frozenCols.toString()) + item("PositionTop", "int", "0") + item("PositionBottom", "int", s.frozenRows.toString()) +
                "</config:config-item-map-entry>"
            if (root == null) {
                if (book.sheets.none { it.frozenRows > 0 || it.frozenCols > 0 } && book.active == 0) return null
                return """<?xml version="1.0" encoding="UTF-8"?><office:document-settings xmlns:office="${Odf.OFFICE}" xmlns:config="urn:oasis:names:tc:opendocument:xmlns:config:1.0" xmlns:ooo="http://openoffice.org/2004/office" office:version="1.3"><office:settings><config:config-item-set config:name="ooo:view-settings"><config:config-item-map-indexed config:name="Views"><config:config-item-map-entry>""" +
                    item("ViewId", "string", "view1") + """<config:config-item-map-named config:name="Tables">""" + book.sheets.joinToString("") { entry(it) } + "</config:config-item-map-named>" +
                    item("ActiveTable", "string", open.name) + "</config:config-item-map-entry></config:config-item-map-indexed></config:config-item-set></office:settings></office:document-settings>"
            }
            fun change(e: XmlElement): XmlElement = when {
                e.localName == "config-item-map-named" && e.attr("config:name") == "Tables" -> {
                    val known = e.children("config-item-map-entry").associateBy { it.attr("config:name") }
                    e.withChildren(book.sheets.mapNotNull { s ->
                        val was = s.source?.takeIf { sources.containsValue(s) }?.let { known[it.name] }
                        val before = s.source?.relId?.toIntOrNull()?.let { file!!.workbook.sheets.getOrNull(it) }
                        if (was == null || before == null || before.frozenRows != s.frozenRows || before.frozenCols != s.frozenCols) com.office.core.xml.XmlParser.parse(entry(s).replaceFirst(">", """ xmlns:config="urn:oasis:names:tc:opendocument:xmlns:config:1.0">"""))
                        else XmlElement(was.name, LinkedHashMap(was.attributes).also { it["config:name"] = s.name }, was.children)
                    })
                }
                e.localName == "config-item" && e.attr("config:name") == "ActiveTable" -> XmlElement(e.name, e.attributes, listOf(XmlText(open.name)))
                else -> e.withChildren(e.children.map { if (it is XmlElement) change(it) else it })
            }
            return XmlWriter.write(change(root), declaration = true)
        }
    }

    private val COLUMNS = setOf("table-column", "table-columns", "table-header-columns", "table-column-group")
    private val ROWS = setOf("table-row", "table-rows", "table-header-rows", "table-row-group")

    private val STYLES = """<?xml version="1.0" encoding="UTF-8"?><office:document-styles ${Odf.ROOT_NS} office:version="1.3"><office:styles>""" +
        """<style:default-style style:family="table-cell"><style:text-properties style:font-name="Liberation Sans" fo:font-size="10pt"/></style:default-style>""" +
        """<style:style style:name="Default" style:family="table-cell"/></office:styles></office:document-styles>"""
}
