package com.office.core.odf

import com.office.core.formula.FormulaEngine
import com.office.core.sheet.BorderSide
import com.office.core.sheet.CellArea
import com.office.core.sheet.CellBorders
import com.office.core.sheet.CellRef
import com.office.core.sheet.CellStyle
import com.office.core.sheet.ColumnRecord
import com.office.core.sheet.DefinedName
import com.office.core.sheet.FormulaMeta
import com.office.core.sheet.HAlign
import com.office.core.sheet.RowRecord
import com.office.core.sheet.Sheet
import com.office.core.sheet.SheetSource
import com.office.core.sheet.Value
import com.office.core.sheet.Workbook
import com.office.core.xlsx.XlsxReader
import com.office.core.xml.XmlElement
import com.office.core.zip.ZipPackage
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

/** Reads OpenDocument spreadsheets into the same [Workbook] model as Excel files. */
object OdsReader {
    fun read(pkg: ZipPackage): Workbook = OdsFile(pkg).workbook
}

/** Cell styles by name, with everything a style takes from its parents. */
internal class OdfCellStyles(stylesXml: XmlElement?, content: XmlElement?) {

    private val containers = listOfNotNull(content?.child("automatic-styles"), stylesXml?.child("styles"))
    val formats = OdfFormats(listOfNotNull(stylesXml?.child("automatic-styles"), stylesXml?.child("styles"), content?.child("automatic-styles")))
    private val cells = LinkedHashMap<String, XmlElement>()
    private val others = HashMap<String, XmlElement>()
    private var base: XmlElement? = null
    private val automatic = HashSet<String>()

    init {
        for (c in containers) for (e in c.elements) {
            val family = e.attr("style:family")
            val name = e.attr("style:name")
            if (e.localName == "default-style" && family == "table-cell") base = e
            if (e.localName != "style" || name == null) continue
            if (family == "table-cell") { if (cells.putIfAbsent(name, e) == null && c.localName == "automatic-styles") automatic += name } else others.putIfAbsent("$family $name", e)
        }
    }

    val names: List<String> = cells.keys.toList()
    val allNames: Set<String> get() = names.toSet() + others.keys.map { it.substringAfter(' ') } + formats.names
    private val indexes = names.withIndex().associate { it.value to it.index }
    private val done = HashMap<String, CellStyle?>()

    fun element(name: String): XmlElement? = cells[name]
    fun isAutomatic(name: String) = name in automatic
    fun other(family: String, name: String?): XmlElement? = name?.let { others["$family $it"] }

    private fun chain(name: String): List<XmlElement> {
        val out = ArrayList<XmlElement>()
        var e = cells[name]
        while (e != null && e !in out && out.size < 20) { out += e; e = e.attr("style:parent-style-name")?.let(cells::get) }
        return out
    }

    private fun size(v: String?): Float? = v?.takeIf { !it.endsWith("%") }?.let(Odf::toPt)?.let { Math.round(it * 10) / 10f }

    private val defaultSize: Float = size(chain("Default").firstNotNullOfOrNull { it.child("text-properties")?.attr("fo:font-size") })
        ?: size(base?.child("text-properties")?.attr("fo:font-size")) ?: 10f

    /** The look of the style [name]; null when it changes nothing or is not known. */
    fun style(name: String?): CellStyle? {
        if (name == null || name !in indexes) return null
        return done.getOrPut(name) { read(name) }
    }

    fun style(index: Int): CellStyle? = names.getOrNull(index)?.let(::style)

    private fun read(name: String): CellStyle? {
        val chain = chain(name)
        fun find(part: String, attribute: String) = chain.firstNotNullOfOrNull { it.child(part)?.attributes?.get(attribute) }
        fun text(a: String) = find("text-properties", a)
        fun cell(a: String) = find("table-cell-properties", a)
        fun color(v: String?) = v?.takeIf { it.startsWith("#") && it.length == 7 }?.substring(1)?.toLongOrNull(16)?.let { it or 0xFF000000 }
        fun side(which: String): BorderSide? {
            // A side and all sides may be set at different levels; the nearest one counts.
            val v = chain.firstNotNullOfOrNull { e -> e.child("table-cell-properties")?.let { it.attributes["fo:border-$which"] ?: it.attributes["fo:border"] } } ?: return null
            return border(v)
        }
        val borders = CellBorders(side("left"), side("top"), side("right"), side("bottom")).takeIf { !it.isEmpty }
        val style = CellStyle(
            bold = text("fo:font-weight")?.let { it == "bold" || (it.toIntOrNull() ?: 400) >= 600 } == true,
            italic = text("fo:font-style")?.let { it == "italic" || it == "oblique" } == true,
            underline = text("style:text-underline-style")?.let { it != "none" } == true,
            strike = text("style:text-line-through-style")?.let { it != "none" } == true,
            fontColor = if (text("style:use-window-font-color") == "true") null else color(text("fo:color"))?.takeIf { it != 0xFF000000 },
            fontSizePt = size(text("fo:font-size"))?.takeIf { it != defaultSize },
            fill = color(cell("fo:background-color")),
            borders = borders,
            hAlign = if (cell("style:text-align-source") == "value-type") null else when (find("paragraph-properties", "fo:text-align")) {
                "center" -> HAlign.CENTER
                "end", "right" -> HAlign.RIGHT
                "start", "left" -> HAlign.LEFT
                else -> null
            },
            wrap = cell("fo:wrap-option") == "wrap",
            numFmt = formats.code(chain.firstNotNullOfOrNull { it.attr("style:data-style-name") }),
            sourceXf = indexes[name],
        )
        return if (name == "Default" && style.copy(sourceXf = null).isDefault) null else style
    }

    companion object {
        /** `0.74pt solid #000000` */
        fun border(value: String): BorderSide? {
            val parts = value.trim().split(Regex("\\s+"))
            if (parts.isEmpty() || parts[0] == "none" || "none" in parts || "hidden" in parts) return null
            val width = parts.firstNotNullOfOrNull { Odf.toPt(it) } ?: 0.75f
            val kind = when {
                "double" in parts -> "double"
                "dashed" in parts -> if (width > 1.2f) "mediumDashed" else "dashed"
                "dotted" in parts -> "dotted"
                "dash-dot" in parts -> "dashDot"
                "dash-dot-dot" in parts -> "dashDotDot"
                width < 0.3f -> "hair"
                width < 1.2f -> "thin"
                width < 2.2f -> "medium"
                else -> "thick"
            }
            val color = parts.firstOrNull { it.startsWith("#") && it.length == 7 }?.substring(1)?.toLongOrNull(16)?.let { it or 0xFF000000 }
            return BorderSide(kind, color?.takeIf { it != 0xFF000000 })
        }
    }
}

/** An OpenDocument spreadsheet while it is read, or compared with a workbook that is written over it. */
internal class OdsFile(val pkg: ZipPackage) {

    val content: XmlElement = pkg.xml("content.xml") ?: throw IllegalArgumentException("Missing content.xml")
    val styles = OdfCellStyles(runCatching { pkg.xml("styles.xml") }.getOrNull(), content)
    val spreadsheet: XmlElement? = content.child("body")?.child("spreadsheet")
    val tables: List<XmlElement> = spreadsheet?.children("table").orEmpty()
    val workbook: Workbook = read()

    private fun read(): Workbook {
        val sheets = tables.mapIndexedTo(ArrayList()) { i, t -> table(t, i) }
        if (sheets.isEmpty()) sheets += Sheet("Sheet1")
        val book = Workbook(sheets)
        book.date1904 = spreadsheet?.child("calculation-settings")?.child("null-date")?.attr("table:date-value")?.startsWith("1904") == true
        val names = ArrayList<DefinedName>()
        fun collect(e: XmlElement?, scope: Long?) = e?.elements?.forEach { n ->
            val name = n.attr("table:name") ?: return@forEach
            val formula = when (n.localName) {
                "named-range" -> n.attr("table:cell-range-address")?.let(OdfFormula::address)
                "named-expression" -> n.attr("table:expression")?.let { OdfFormula.toExcel(it).removePrefix("=") }
                else -> null
            } ?: return@forEach
            names += DefinedName(name, formula, scope, n.attributes.filterKeys { it == "table:base-cell-address" || it == "table:range-usable-as" })
        }
        collect(spreadsheet?.child("named-expressions"), null)
        tables.forEachIndexed { i, t ->
            collect(t.child("named-expressions"), sheets[i].id)
            if (names.any { it.scope == sheets[i].id && it.name.equals("_xlnm.Print_Area", ignoreCase = true) }) return@forEachIndexed
            val areas = t.attr("table:print-ranges")?.let { OdfFormula.Address.split(it, ' ') }?.mapNotNull(OdfFormula::address).orEmpty()
            if (areas.isNotEmpty()) names += DefinedName("_xlnm.Print_Area", areas.joinToString(","), sheets[i].id)
        }
        book.names = names
        views(book)
        return book
    }

    // --- views --------------------------------------------------------------------------------

    private fun views(book: Workbook) {
        val settings = runCatching { pkg.xml("settings.xml") }.getOrNull() ?: return
        val items = settings.descendants("config-item-map-named").firstOrNull { it.attr("config:name") == "Tables" }
        for (e in items?.children("config-item-map-entry").orEmpty()) {
            val sheet = book.sheets.firstOrNull { it.name == e.attr("config:name") } ?: continue
            fun value(name: String) = e.children("config-item").firstOrNull { it.attr("config:name") == name }?.text()?.trim()?.toIntOrNull() ?: 0
            if (value("HorizontalSplitMode") == 2) sheet.frozenCols = value("HorizontalSplitPosition").coerceIn(0, 100)
            if (value("VerticalSplitMode") == 2) sheet.frozenRows = value("VerticalSplitPosition").coerceIn(0, 1000)
        }
        val open = settings.descendants("config-item").firstOrNull { it.attr("config:name") == "ActiveTable" }?.text()?.trim()
        book.active = book.sheets.indexOfFirst { it.name == open && it.state == null }.takeIf { it >= 0 } ?: book.sheets.indexOfFirst { it.state == null }.coerceAtLeast(0)
    }

    // --- tables --------------------------------------------------------------------------------

    private fun table(t: XmlElement, index: Int): Sheet {
        val sheet = Sheet(t.attr("table:name") ?: "Sheet${index + 1}")
        sheet.source = SheetSource("content.xml", index.toString(), sheet.name, emptyMap())
        val look = styles.other("table", t.attr("table:style-name"))
        if (look?.child("table-properties")?.attr("table:display") == "false") sheet.state = "hidden"

        val columns = ArrayList<ColumnRecord>()
        var col = 0
        fun columns(e: XmlElement) {
            for (c in e.elements) when (c.localName) {
                "table-column" -> {
                    val n = repeats(c, "table:number-columns-repeated")
                    val last = minOf(col + n, com.office.core.formula.MAX_COLS) - 1
                    val attrs = LinkedHashMap<String, String>()
                    val width = styles.other("table-column", c.attr("table:style-name"))?.child("table-column-properties")?.attr("style:column-width")
                    Odf.toEmu(width)?.let { attrs["width"] = "%.4f".format(Locale.ROOT, chars(it)); attrs["customWidth"] = "1" }
                    if (hidden(c)) attrs["hidden"] = "1"
                    if (last >= col) columns += ColumnRecord(col, last, attrs, styles.style(c.attr("table:default-cell-style-name")))
                    col += n
                }
                "table-columns", "table-header-columns", "table-column-group" -> columns(c)
            }
        }
        columns(t)
        sheet.columnRecords = columns

        val merged = ArrayList<CellArea>()
        var row = 0
        fun rows(e: XmlElement) {
            for (r in e.elements) when (r.localName) {
                "table-row" -> {
                    val n = repeats(r, "table:number-rows-repeated")
                    val filled = r.elements.any { c -> filled(c) }
                    val record = record(r)
                    for (i in 0 until minOf(n, if (filled) MAX_REPEAT else MAX_EMPTY)) {
                        if (row + i >= com.office.core.formula.MAX_ROWS) break
                        if (record != null) sheet.setRowRecord(row + i, record)
                        cells(r, row + i, sheet, merged, n > MAX_EMPTY)
                    }
                    row += n
                }
                "table-rows", "table-header-rows", "table-row-group" -> rows(r)
            }
        }
        rows(t)
        sheet.merged = merged
        sheet.charts = OdsCharts.read(pkg, t)
        return sheet
    }

    private fun repeats(e: XmlElement, name: String) = (e.attributes[name]?.toIntOrNull() ?: 1).coerceAtLeast(1)

    private fun hidden(e: XmlElement) = e.attr("table:visibility").let { it == "collapse" || it == "filter" }

    private fun filled(c: XmlElement) = c.attributes.containsKey("office:value-type") || c.attributes.containsKey("table:formula") || c.elements.any { it.localName == "p" }

    private fun record(r: XmlElement): RowRecord? {
        val p = styles.other("table-row", r.attr("table:style-name"))?.child("table-row-properties")
        val attrs = LinkedHashMap<String, String>()
        if (p?.attr("style:use-optimal-row-height") == "false") Odf.toPt(p.attr("style:row-height"))?.let {
            attrs["ht"] = "%.2f".format(Locale.ROOT, it)
            attrs["customHeight"] = "1"
        }
        if (hidden(r)) attrs["hidden"] = "1"
        val style = styles.style(r.attr("table:default-cell-style-name"))
        return if (attrs.isEmpty() && style == null) null else RowRecord(attrs, style)
    }

    private fun cells(r: XmlElement, row: Int, sheet: Sheet, merged: MutableList<CellArea>, endless: Boolean) {
        var col = 0
        for (c in r.elements) {
            if (c.localName != "table-cell" && c.localName != "covered-table-cell") continue
            val n = repeats(c, "table:number-columns-repeated")
            val style = styles.style(c.attributes["table:style-name"])
            val filled = filled(c)
            // A look without content matters when it can be seen, and not when it goes on to the end of the sheet.
            val shown = style != null && !endless && n <= MAX_LOOKS
            if (filled || shown || c.attributes.containsKey("table:number-columns-spanned") || c.attributes.containsKey("table:number-rows-spanned")) {
                val right = c.attributes["table:number-columns-spanned"]?.toIntOrNull() ?: 1
                val down = c.attributes["table:number-rows-spanned"]?.toIntOrNull() ?: 1
                for (k in 0 until minOf(n, if (filled) MAX_REPEAT else MAX_LOOKS)) {
                    val ref = CellRef(row, col + k)
                    if (ref.col >= com.office.core.formula.MAX_COLS) break
                    if (style != null) sheet.styles[ref] = style
                    if (right > 1 || down > 1) merged += CellArea(row, ref.col, row + down - 1, ref.col + right - 1)
                    if (filled) content(c, ref, sheet)
                }
            }
            col += n
        }
    }

    private fun content(c: XmlElement, ref: CellRef, sheet: Sheet) {
        val type = c.attributes["office:value-type"]
        val formula = c.attributes["table:formula"]
        val text = c.elements.filter { it.localName == "p" }.joinToString("\n") { OdfText.read(it) }
        val value: Value = when (type) {
            "float", "currency", "percentage" -> c.attributes["office:value"]?.toDoubleOrNull()?.let { Value.Num(it) } ?: Value.Text(text)
            "date" -> moment(c.attributes["office:date-value"])?.let { Value.Num(it) } ?: Value.Text(text)
            "time" -> duration(c.attributes["office:time-value"])?.let { Value.Num(it) } ?: Value.Text(text)
            "boolean" -> Value.Bool(c.attributes["office:boolean-value"] == "true")
            else -> if (c.attributes["calcext:value-type"] == "error" || formula != null && FormulaEngine.isError(text)) (if (FormulaEngine.isError(text)) Value.Err(text) else Value.Empty)
            else Value.Text(c.attributes["office:string-value"]?.takeIf { text.isEmpty() } ?: text)
        }
        if (value is Value.Num) {
            // Without a format of its own, the kind of value says how the cell looks.
            val code = when (type) {
                "percentage" -> "0%"
                "date" -> if (value.v == Math.floor(value.v)) "yyyy-mm-dd" else "yyyy-mm-dd hh:mm"
                "time" -> "hh:mm:ss"
                else -> null
            }
            if (code != null && sheet.style(ref).numFmt == null) sheet.styles[ref] = (sheet.styles[ref] ?: CellStyle()).copy(numFmt = code)
        }
        if (formula != null) {
            sheet.load(ref, OdfFormula.toExcel(formula))
            if (value != Value.Empty) sheet.cachedValues[ref] = value
            val rows = c.attributes["table:number-matrix-rows-spanned"]?.toIntOrNull()
            val cols = c.attributes["table:number-matrix-columns-spanned"]?.toIntOrNull()
            if (rows != null || cols != null) sheet.formulaMeta[ref] = FormulaMeta(mapOf("t" to "array"), rows ?: 1, cols ?: 1)
            return
        }
        when (value) {
            is Value.Num -> sheet.load(ref, Value.raw(value.v))
            is Value.Bool -> sheet.load(ref, if (value.v) "TRUE" else "FALSE")
            is Value.Text -> sheet.load(ref, FormulaEngine.quoted(value.v))
            is Value.Err -> sheet.load(ref, value.code)
            Value.Empty -> {}
        }
    }

    private val offset = if (spreadsheet?.child("calculation-settings")?.child("null-date")?.attr("table:date-value")?.startsWith("1904") == true) 1462 else 0

    private fun moment(iso: String?): Double? {
        if (iso == null) return null
        return (if (iso.contains('T')) runCatching { XlsxReader.dateToSerial(LocalDateTime.parse(iso.removeSuffix("Z"))) }.getOrNull()
        else runCatching { XlsxReader.dateToSerial(LocalDate.parse(iso)) }.getOrNull())?.minus(offset)
    }

    companion object {
        private const val MAX_REPEAT = 1000
        private const val MAX_EMPTY = 2000
        private const val MAX_LOOKS = 512

        private val DURATION = Regex("""(-?)P(?:(\d+)D)?T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:[.,]\d+)?)S)?""")

        fun duration(iso: String?): Double? {
            val m = DURATION.matchEntire(iso ?: return null) ?: return null
            fun part(i: Int) = m.groupValues[i].replace(',', '.').toDoubleOrNull() ?: 0.0
            val days = part(2) + (part(3) * 3600 + part(4) * 60 + part(5)) / 86400
            return if (m.groupValues[1].isEmpty()) days else -days
        }

        /** Column widths in characters as Excel counts them, from a length and back. */
        fun chars(emu: Long): Double = ((emu / 9525.0 - 5) / 7).coerceIn(0.0, 255.0)
        fun emu(chars: Float): Long = ((chars * 7 + 5) * 9525).toLong()
    }
}
