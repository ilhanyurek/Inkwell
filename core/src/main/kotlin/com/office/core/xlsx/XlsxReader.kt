package com.office.core.xlsx

import com.office.core.formula.FormulaEngine
import com.office.core.formula.FormulaRefs
import com.office.core.sheet.CellArea
import com.office.core.sheet.CellRef
import com.office.core.sheet.CellStyle
import com.office.core.sheet.ColumnRecord
import com.office.core.sheet.DefinedName
import com.office.core.sheet.FormulaMeta
import com.office.core.sheet.RichText
import com.office.core.sheet.RowRecord
import com.office.core.sheet.Sheet
import com.office.core.sheet.SheetSource
import com.office.core.sheet.SheetTable
import com.office.core.sheet.Value
import com.office.core.sheet.Workbook
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlParser
import com.office.core.xml.XmlWriter
import com.office.core.zip.ZipPackage
import java.io.InputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

object XlsxReader {

    fun read(input: InputStream): Workbook = read(ZipPackage.read(input))

    fun read(pkg: ZipPackage): Workbook {
        val workbookPath = workbookPart(pkg)
        val root = pkg.xml(workbookPath) ?: throw IllegalArgumentException("Missing workbook part")
        val rels = pkg.relationships(workbookPath)
        val dir = workbookPath.substringBeforeLast('/', "")
        fun part(type: String) = rels.values.firstOrNull { it.type.endsWith("/$type") }?.target
        fun xml(type: String) = part(type)?.let { path -> runCatching { pkg.xml(path) }.getOrNull() }

        val shared = ArrayList<Text>()
        part("sharedStrings")?.let(pkg::bytes)?.let { bytes -> XmlParser.parse(bytes, "si") { shared += Text.of(it) } }
        val styleRoot = xml("styles")
        val styles = XlsxStyles(styleRoot, XlsxColors(xml("theme"), styleRoot)).styles

        val sheets = ArrayList<Sheet>()
        // Scopes of names and the open sheet count every sheet of the file, also those that cannot be read.
        val listed = ArrayList<Sheet?>()
        for (s in root.child("sheets")?.children("sheet").orEmpty()) {
            val name = s.attr("name") ?: "Sheet${listed.size + 1}"
            val rid = s.attr("r:id") ?: s.attr("id")
            val rel = rid?.let(rels::get)
            val path = rel?.target ?: "${if (dir.isEmpty()) "" else "$dir/"}worksheets/sheet${listed.size + 1}.xml"
            if (!pkg.contains(path)) { listed += null; continue }
            val sheet = if (rel != null && !rel.type.endsWith("/worksheet")) {
                Sheet(name).also { it.source = SheetSource(path, rid, name, emptyMap(), isGrid = false) }
            } else {
                readSheet(name, pkg.bytes(path)!!, shared, styles) { attrs -> SheetSource(path, rid.orEmpty(), name, attrs) }
            }
            sheet.state = s.attr("state")?.takeIf { it != "visible" }
            sheet.charts = runCatching { XlsxCharts.read(pkg, path) }.getOrDefault(emptyList())
            sheet.tables = pkg.relationships(path).values.filter { it.type.endsWith("/table") && !it.external }.mapNotNull { t ->
                runCatching { pkg.xml(t.target)?.let { table(it, t.target) } }.getOrNull()
            }
            sheets += sheet
            listed += sheet
        }
        if (sheets.isEmpty()) sheets += Sheet("Sheet1")
        val workbook = Workbook(sheets)
        workbook.date1904 = root.child("workbookPr")?.attr("date1904").let { it == "1" || it == "true" }
        workbook.names = root.child("definedNames")?.children("definedName").orEmpty().mapNotNull { n ->
            val name = n.attr("name") ?: return@mapNotNull null
            val at = n.attr("localSheetId")?.toIntOrNull()
            val scope = if (at == null) null else listed.getOrNull(at)?.id ?: return@mapNotNull null
            DefinedName(name, n.text(), scope, n.attributes.filterKeys { it != "name" && it != "localSheetId" })
        }
        val open = root.child("bookViews")?.child("workbookView")?.attr("activeTab")?.toIntOrNull()?.let(listed::getOrNull)
        workbook.active = sheets.indexOf(open).takeIf { it >= 0 && open?.state == null } ?: sheets.indexOfFirst { it.state == null }.coerceAtLeast(0)
        return workbook
    }

    internal fun workbookPart(pkg: ZipPackage) =
        pkg.relationships("").values.firstOrNull { it.type.endsWith("/officeDocument") }?.target ?: "xl/workbook.xml"

    // --- text ------------------------------------------------------------------------------

    private class Text(val plain: String, val rich: String?) {
        companion object {
            /** A `si` or `is` element. */
            fun of(e: XmlElement): Text {
                val runs = e.children("r")
                if (runs.isEmpty()) return Text(decode(e.child("t")?.text().orEmpty()), if (e.child("rPh") == null) null else inner(e))
                val plain = runs.joinToString("") { it.child("t")?.text().orEmpty() }
                return Text(decode(plain), if (runs.size == 1 && runs[0].child("rPr") == null) null else inner(e))
            }

            private fun inner(e: XmlElement) = e.elements.joinToString("") { XmlWriter.write(bare(it)) }

            private fun bare(e: XmlElement): XmlElement = XmlElement(e.localName, e.attributes, e.children.map { if (it is XmlElement) bare(it) else it })
        }
    }

    private val escape = Regex("_x([0-9A-Fa-f]{4})_")

    /** Excel writes characters that XML does not allow as `_x000D_`. */
    internal fun decode(s: String): String =
        if (!s.contains("_x")) s else escape.replace(s) { m -> m.groupValues[1].toInt(16).toChar().toString() }.replace("\r\n", "\n")

    // --- sheets --------------------------------------------------------------------------------

    private val MODELED = setOf("dimension", "cols", "sheetData", "mergeCells")
    private val ROW_ATTRS = setOf("r", "spans", "s", "customFormat")

    private fun readSheet(name: String, bytes: ByteArray, shared: List<Text>, styles: List<CellStyle>, source: (Map<String, String>) -> SheetSource): Sheet {
        val sheet = Sheet(name)
        val masters = HashMap<String, Pair<CellRef, String>>()
        var rowIndex = -1
        val root = XmlParser.parse(bytes, "row") { row ->
            rowIndex = row.attr("r")?.toIntOrNull()?.minus(1)?.takeIf { it >= 0 } ?: (rowIndex + 1)
            val style = row.attributes["s"]?.toIntOrNull()?.takeIf { it != 0 }?.let(styles::getOrNull)
            val attrs = row.attributes.filterKeys { it !in ROW_ATTRS }
            if (style != null || attrs.keys.any { !it.endsWith(":dyDescent") }) sheet.setRowRecord(rowIndex, RowRecord(attrs, style))
            
            var col = -1
            for (c in row.children) {
                if (c !is XmlElement || c.localName != "c") continue
                val ref = c.attributes["r"]?.let(CellRef::parse) ?: CellRef(rowIndex, col + 1)
                col = ref.col
                val xf = c.attributes["s"]?.toIntOrNull() ?: 0
                if (xf != 0) styles.getOrNull(xf)?.let { sheet.styles[ref] = it }
                // The cell itself says that it has no format, whatever its row has.
                else if (style != null) sheet.styles[ref] = CellStyle.DEFAULT
                readCell(sheet, ref, c, shared, masters)
            }
        }
        sheet.source = source(root.attributes)
        for (e in root.elements) if (e.localName !in MODELED) sheet.extraXml += e.localName to XmlWriter.write(e)
        sheet.columnRecords = root.child("cols")?.children("col").orEmpty().mapNotNull { col ->
            val min = col.attr("min")?.toIntOrNull() ?: return@mapNotNull null
            val max = (col.attr("max")?.toIntOrNull() ?: min).coerceAtMost(com.office.core.formula.MAX_COLS)
            if (min < 1 || max < min) return@mapNotNull null
            val style = col.attr("style")?.toIntOrNull()?.takeIf { it != 0 }?.let(styles::getOrNull)
            ColumnRecord(min - 1, max - 1, col.attributes.filterKeys { it != "min" && it != "max" && it != "style" }, style)
        }.sortedBy { it.first }
        sheet.merged = root.child("mergeCells")?.children("mergeCell").orEmpty().mapNotNull { m -> m.attr("ref")?.let(CellArea::parse)?.takeIf { !it.isCell } }
        val (frozenRows, frozenCols) = XlsxViews.frozen(root.child("sheetViews"))
        sheet.frozenRows = frozenRows
        sheet.frozenCols = frozenCols
        return sheet
    }

    private val VALUE_ATTRS = setOf("cm", "vm", "ph")

    private fun readCell(sheet: Sheet, ref: CellRef, c: XmlElement, shared: List<Text>, masters: HashMap<String, Pair<CellRef, String>>) {
        if (c.children.isEmpty()) return
        val type = c.attributes["t"]
        val v = c.child("v")?.text()
        val f = c.child("f")
        val text = when (type) {
            "s" -> v?.trim()?.toIntOrNull()?.let(shared::getOrNull)
            "inlineStr" -> c.child("is")?.let(Text::of)
            "str" -> v?.let { Text(decode(it), null) }
            else -> null
        }
        val value: Value? = when (type) {
            "s", "inlineStr", "str" -> text?.let { Value.Text(it.plain) }
            "b" -> v?.let { Value.Bool(it.trim() == "1" || it.trim() == "true") }
            "e" -> v?.let { Value.Err(it.trim()) }
            "d" -> v?.let { serial(it.trim()) }?.let { Value.Num(it) } ?: v?.let { Value.Text(it) }
            else -> v?.trim()?.toDoubleOrNull()?.let { Value.Num(it) } ?: v?.takeIf { it.isNotBlank() }?.let { Value.Text(it) }
        }
        val more = c.attributes.filterKeys { it in VALUE_ATTRS }
        val formula = f?.let { formula(it, ref, masters) }
        if (f != null) {
            val kind = f.attributes["t"]
            val special = kind == "array" || kind == "dataTable"
            if (special || more.isNotEmpty()) {
                val area = f.attributes["ref"]?.let(CellArea::parse)
                sheet.formulaMeta[ref] = FormulaMeta(
                    if (special) f.attributes.filterKeys { it != "ref" } else emptyMap(), area?.rows ?: 1, area?.cols ?: 1, more,
                )
            }
        } else if (more.isNotEmpty()) {
            sheet.formulaMeta[ref] = FormulaMeta(emptyMap(), cellAttrs = more)
        }
        if (formula != null) {
            sheet.load(ref, "=$formula")
            if (value != null) sheet.cachedValues[ref] = value
            return
        }
        when (value) {
            is Value.Num -> sheet.load(ref, Value.raw(value.v))
            is Value.Bool -> sheet.load(ref, if (value.v) "TRUE" else "FALSE")
            is Value.Err -> sheet.load(ref, if (FormulaEngine.isError(value.code)) value.code else FormulaEngine.quoted(value.code))
            is Value.Text -> {
                sheet.load(ref, FormulaEngine.quoted(value.v))
                text?.rich?.let { sheet.richText[ref] = RichText(value.v, it) }
            }
            else -> {}
        }
    }

    /** The formula of a cell; one that is shared with other cells is written out for this one. */
    private fun formula(f: XmlElement, ref: CellRef, masters: HashMap<String, Pair<CellRef, String>>): String? {
        val text = f.text().trim().removePrefix("=").takeIf { it.isNotEmpty() }
        if (f.attributes["t"] != "shared") return text
        val id = f.attributes["si"] ?: return text
        if (text != null) { masters[id] = ref to text; return text }
        val (home, master) = masters[id] ?: return null
        return FormulaRefs.shift(master, ref.row - home.row, ref.col - home.col)
    }

    /** `2024-01-15`, `2024-01-15T13:30:00` or `13:30:00` as a day count. */
    private fun serial(iso: String): Double? {
        val date = iso.substringBefore('T').takeIf { it.count { c -> c == '-' } == 2 }
        val time = if (date == null) iso else iso.substringAfter('T', "")
        val day = if (date == null) 0.0 else runCatching { LocalDate.parse(date) }.getOrNull()?.let(::dateToSerial) ?: return null
        if (time.isEmpty()) return day
        val t = runCatching { java.time.LocalTime.parse(time.removeSuffix("Z")) }.getOrNull() ?: return null
        return day + t.toNanoOfDay() / 8.64e13
    }

    private fun table(root: XmlElement, path: String): SheetTable? {
        val area = root.attr("ref")?.let(CellArea::parse) ?: return null
        return SheetTable(
            name = decode(root.attr("displayName") ?: root.attr("name") ?: return null),
            area = area,
            headerRows = root.attr("headerRowCount")?.toIntOrNull() ?: 1,
            totalsRows = root.attr("totalsRowCount")?.toIntOrNull() ?: 0,
            columns = root.child("tableColumns")?.children("tableColumn").orEmpty().map { decode(it.attr("name").orEmpty()) },
            path = path,
        ).takeIf { it.columns.size == area.cols }
    }

    fun dateToSerial(date: LocalDate): Double =
        ChronoUnit.DAYS.between(LocalDate.of(1899, 12, 30), date).let { if (it in 1..60) it - 1 else it }.toDouble()

    fun dateToSerial(date: LocalDateTime): Double = dateToSerial(date.toLocalDate()) + date.toLocalTime().toNanoOfDay() / 8.64e13
}
