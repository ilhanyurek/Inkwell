package com.office.core.xls

import com.office.core.FileKind
import com.office.core.csv.Csv
import com.office.core.docx.DocxTable
import com.office.core.formula.FormulaEngine
import com.office.core.formula.FunctionNames
import com.office.core.sheet.CellArea
import com.office.core.sheet.BorderSide
import com.office.core.sheet.CellBorders
import com.office.core.sheet.CellInput
import com.office.core.sheet.CellRef
import com.office.core.sheet.CellStyle
import com.office.core.sheet.ColumnRecord
import com.office.core.sheet.HAlign
import com.office.core.sheet.NumberFormat
import com.office.core.sheet.RowRecord
import com.office.core.sheet.Sheet
import com.office.core.sheet.Value
import com.office.core.sheet.Workbook
import com.office.core.text.Alignment
import com.office.core.text.EMBED_CHAR
import com.office.core.text.Embed
import com.office.core.text.ListType
import com.office.core.text.Paragraph
import com.office.core.text.ParagraphStyle
import com.office.core.text.PlainTextCodec
import com.office.core.text.TextDocument
import com.office.core.text.TextRun
import com.office.core.xml.HtmlParser
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlNode
import com.office.core.xml.XmlParser
import com.office.core.xml.XmlText
import java.util.Locale

/**
 * Files called .xls or .doc that are something else inside. Banks, shops and offices often hand out web pages, XML or
 * plain text under these names, because Excel and Word open them anyway.
 */
object Lookalike {

    /** The workbook in [bytes], or null when they are nothing that Excel would show as cells either. */
    fun workbook(bytes: ByteArray, locale: Locale = Locale.getDefault()): Workbook? {
        if (bytes.isEmpty() || !FileKind.looksLikeText(bytes)) return null
        val text = HtmlParser.decode(bytes)
        val head = text.take(4000).trimStart()
        return when {
            head.startsWith("MIME-Version:", ignoreCase = true) -> null
            head.startsWith("<") && "urn:schemas-microsoft-com:office:spreadsheet" in head && Regex("<(\\w+:)?Workbook[\\s>]").containsMatchIn(head) -> xml(XmlParser.parse(bytes))
            head.startsWith("<") -> page(HtmlParser.parse(text), locale)
            else -> Workbook(mutableListOf(Sheet("Sheet1").also { lines(it, Csv.parse(bytes).rows, locale) }))
        }
    }

    /** The document in [bytes]: a web page or plain text. */
    fun document(bytes: ByteArray): TextDocument? {
        if (!FileKind.looksLikeText(bytes)) return null
        val text = HtmlParser.decode(bytes)
        val head = text.take(4000).trimStart()
        return when {
            head.startsWith("MIME-Version:", ignoreCase = true) -> null
            head.startsWith("<") && Regex("(?i)<(html|body|table|p|div|!doctype)[\\s>:]").containsMatchIn(head) -> PageText().read(HtmlParser.parse(text))
            else -> PlainTextCodec.read(text)
        }
    }

    // --- cells from text -------------------------------------------------------------------------------

    /** Reads numbers and dates the way the file writes them, which need not be the way of the phone's language. */
    private class Cells(texts: Sequence<String>, locale: Locale) {
        private val locale: Locale

        init {
            var comma = 0
            var point = 0
            for (raw in texts.take(20_000)) {
                val t = raw.trim().trim('-', '+', '(', ')')
                if (COMMA.containsMatchIn(t)) comma++
                if (POINT.containsMatchIn(t)) point++
            }
            val usual = FunctionNames.decimalComma(locale)
            this.locale = when {
                comma == point || comma > point == usual -> locale
                comma > point -> Locale("tr", "TR")
                else -> Locale.UK
            }
        }

        fun put(sheet: Sheet, ref: CellRef, text: String, style: CellStyle = CellStyle.DEFAULT) {
            val t = text.replace('\u00a0', ' ').trim()
            if (t.isNotEmpty()) {
                val typed = when {
                    NumberFormat.isText(style.numFmt) || t.startsWith("=") || t.startsWith("+") -> CellInput.Typed(FormulaEngine.quoted(t))
                    // Numbers of accounts, phones and people keep every digit.
                    t.length > 1 && t[0] == '0' && t[1].isDigit() -> CellInput.Typed(FormulaEngine.quoted(t))
                    else -> CellInput.read(t, style.numFmt, locale)
                }
                sheet.load(ref, typed.raw)
                val grouped = typed.format == null && style.numFmt == null && GROUPED.matches(t) && FormulaEngine.literal(typed.raw) is Value.Num
                val format = typed.format ?: if (grouped) (if (t.length > 3 && !t[t.length - 3].isDigit()) "#,##0.00" else "#,##0") else null
                if (format != null) return sheet.setStyle(ref, style.copy(numFmt = format))
            }
            if (!style.isDefault) sheet.setStyle(ref, style)
        }

        private companion object {
            val COMMA = Regex("""^\d{1,3}(\.\d{3})*,\d{1,2}$|^\d+,\d{1,2}$|^\d+,\d{4,}$""")
            val POINT = Regex("""^\d{1,3}(,\d{3})*\.\d{1,2}$|^\d+\.\d{1,2}$|^\d+\.\d{4,}$""")
            val GROUPED = Regex("""[+-]?\d{1,3}([., ]\d{3})+([.,]\d{2})?""")
        }
    }

    private fun lines(sheet: Sheet, rows: List<List<String>>, locale: Locale) {
        val cells = Cells(rows.asSequence().flatten(), locale)
        rows.forEachIndexed { r, row -> row.forEachIndexed { c, t -> cells.put(sheet, CellRef(r, c), t) } }
    }

    // --- web pages ---------------------------------------------------------------------------------------

    private fun page(root: XmlElement, locale: Locale): Workbook {
        val sheet = Sheet("Sheet1")
        val body = root.child("body") ?: root
        val cells = Cells(sequence { cellTexts(body) }, locale)
        var row = 0
        val merged = ArrayList<CellArea>()

        fun table(table: XmlElement) {
            val taken = HashSet<CellRef>()
            for (tr in rows(table)) {
                var col = 0
                for (cell in tr.elements) {
                    if (cell.name != "td" && cell.name != "th") continue
                    while (CellRef(row, col) in taken) col++
                    val across = (cell.attr("colspan")?.trim()?.toIntOrNull() ?: 1).coerceIn(1, 200)
                    val down = (cell.attr("rowspan")?.trim()?.toIntOrNull() ?: 1).coerceIn(1, 2000)
                    val ref = CellRef(row, col)
                    val style = style(cell, tr)
                    val number = cell.attributes["x:num"]?.toDoubleOrNull()
                    if (number != null) {
                        sheet.load(ref, Value.raw(number))
                        if (!style.isDefault) sheet.setStyle(ref, style)
                    } else {
                        cells.put(sheet, ref, text(cell), if ("x:str" in cell.attributes) style.copy(numFmt = "@") else style)
                    }
                    if (across > 1 || down > 1) {
                        merged += CellArea(row, col, row + down - 1, col + across - 1)
                        for (r in row until row + down) for (c in col until col + across) taken += CellRef(r, c)
                    }
                    col += across
                }
                row++
            }
        }

        fun walk(e: XmlElement) {
            if (e.name == "table") { table(e); return }
            if (e.name in SKIPPED) return
            // Text between the tables, a line each.
            val inside = e.elements.any { it.name in LINES || it.name == "table" || it.descendants("table").isNotEmpty() }
            if (inside) return e.elements.forEach(::walk)
            val t = text(e)
            if (t.isNotBlank()) t.split('\n').filter { it.isNotBlank() }.forEach { cells.put(sheet, CellRef(row++, 0), it) }
        }
        walk(body)
        sheet.merged = merged.filter { a -> a.bottom < 1_048_576 && a.right < 16_384 }
        widths(sheet)
        return Workbook(mutableListOf(sheet))
    }

    private suspend fun SequenceScope<String>.cellTexts(e: XmlElement) {
        for (c in e.elements) if (c.name == "td") yield(text(c)) else cellTexts(c)
    }

    /** The rows of a table without those of tables inside its cells. */
    private fun rows(table: XmlElement): List<XmlElement> = table.elements.flatMap { e ->
        when (e.name) {
            "tr" -> listOf(e)
            "tbody", "thead", "tfoot", "form" -> rows(e)
            else -> emptyList()
        }
    }

    private val SKIPPED = setOf("head", "script", "style", "title", "xml", "noscript", "template", "select", "input", "button")
    private val LINES = setOf("p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "li", "ul", "ol", "tr", "center", "form", "section", "main", "header", "footer")

    /** The text of an element as a browser shows it: spaces run together, `br` and blocks start new lines. */
    private fun text(e: XmlElement): String {
        val sb = StringBuilder()
        fun line() { if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n') }
        fun walk(n: XmlNode) {
            when (n) {
                is XmlText -> for (c in n.text) {
                    val space = c == ' ' || c == '\n' || c == '\t' || c == '\r' || c == '\u000c'
                    if (!space) sb.append(c) else if (sb.isNotEmpty() && !sb.last().isWhitespace()) sb.append(' ')
                }
                is XmlElement -> when (n.name) {
                    "br" -> sb.append('\n')
                    in SKIPPED -> {}
                    in LINES -> { line(); n.children.forEach(::walk); line() }
                    else -> n.children.forEach(::walk)
                }
            }
        }
        e.children.forEach(::walk)
        return sb.toString().lines().joinToString("\n") { it.trim() }.trim('\n')
    }

    private fun css(e: XmlElement): Map<String, String> = e.attributes["style"].orEmpty().split(';').mapNotNull { d ->
        val colon = d.indexOf(':')
        if (colon < 0) null else d.substring(0, colon).trim().lowercase() to d.substring(colon + 1).trim()
    }.toMap()

    private fun color(text: String?): Long? {
        val t = text?.trim()?.lowercase() ?: return null
        if (t.startsWith("#") && t.length == 7) return t.substring(1).toLongOrNull(16)?.let { 0xFF000000 or it }
        if (t.startsWith("#") && t.length == 4) return t.substring(1).flatMap { listOf(it, it) }.joinToString("").toLongOrNull(16)?.let { 0xFF000000 or it }
        Regex("""rgba?\(\s*(\d+)\D+(\d+)\D+(\d+)""").find(t)?.let { m ->
            val (r, g, b) = m.destructured
            return 0xFF000000 or (r.toLong().coerceAtMost(255) shl 16) or (g.toLong().coerceAtMost(255) shl 8) or b.toLong().coerceAtMost(255)
        }
        return NAMED[t] ?: if (t.length == 6) t.toLongOrNull(16)?.let { 0xFF000000 or it } else null
    }

    private val NAMED = mapOf(
        "black" to 0xFF000000, "white" to 0xFFFFFFFF, "red" to 0xFFFF0000, "green" to 0xFF008000, "blue" to 0xFF0000FF, "yellow" to 0xFFFFFF00,
        "gray" to 0xFF808080, "grey" to 0xFF808080, "silver" to 0xFFC0C0C0, "navy" to 0xFF000080, "maroon" to 0xFF800000, "orange" to 0xFFFFA500,
        "lightgrey" to 0xFFD3D3D3, "lightgray" to 0xFFD3D3D3, "lightblue" to 0xFFADD8E6, "lightyellow" to 0xFFFFFFE0,
    )

    private fun style(cell: XmlElement, row: XmlElement): CellStyle {
        val css = css(cell)
        val rowCss = css(row)
        fun only(name: String): Boolean = cell.elements.size == 1 && cell.elements[0].let { it.name == name || it.elements.size == 1 && it.elements[0].name == name }
        val font = cell.elements.singleOrNull()?.takeIf { it.name == "font" }
        val weight = css["font-weight"] ?: rowCss["font-weight"]
        val align = (css["text-align"] ?: cell.attributes["align"] ?: rowCss["text-align"] ?: row.attributes["align"])?.lowercase()
        val fill = color(css["background-color"] ?: css["background"] ?: cell.attributes["bgcolor"] ?: rowCss["background-color"] ?: rowCss["background"] ?: row.attributes["bgcolor"])
        val format = css["mso-number-format"]?.trim('"', '\'')?.replace("\\", "")
        return CellStyle(
            bold = cell.name == "th" || only("b") || only("strong") || weight == "bold" || (weight?.toIntOrNull() ?: 400) >= 600,
            italic = only("i") || only("em") || css["font-style"] == "italic",
            fontColor = color(css["color"] ?: font?.attributes?.get("color") ?: rowCss["color"])?.takeIf { it != 0xFF000000 },
            fill = fill?.takeIf { it != 0xFFFFFFFF },
            hAlign = when (align) { "center" -> HAlign.CENTER; "right" -> HAlign.RIGHT; else -> if (cell.name == "th" && align == null) HAlign.CENTER else null },
            numFmt = if (format == "@") "@" else null,
        )
    }

    /** Columns as wide as their texts, within reason. */
    private fun widths(sheet: Sheet) {
        val longest = HashMap<Int, Int>()
        for ((ref, raw) in sheet.cells.entries) {
            if (sheet.merged.any { ref in it && it.right > it.left }) continue
            val n = raw.removePrefix("'").lines().maxOf { it.length }
            if (n > (longest[ref.col] ?: 0)) longest[ref.col] = n
        }
        longest.forEach { (col, n) -> if (n > 9) sheet.columnWidths[col] = (n + 2f).coerceAtMost(42f) }
    }

    // --- Excel 2003 XML ------------------------------------------------------------------------------------

    private fun xml(root: XmlElement): Workbook {
        val styles = HashMap<String, CellStyle>()
        root.child("Styles")?.children("Style")?.forEach { s -> s.attr("ID")?.let { id -> styles[id] = style(s, s.attr("Parent")?.let { styles[it] } ?: styles["Default"]) } }
        val names = HashSet<String>()
        val sheets = root.children("Worksheet").mapIndexedTo(ArrayList()) { i, ws ->
            val name = ws.attr("Name").orEmpty().ifBlank { "Sheet${i + 1}" }.let { if (names.add(it)) it else "$it ${i + 1}" }
            Sheet(name).also { sheet ->
                ws.child("Table")?.let { table(sheet, it, styles) }
                if (ws.child("WorksheetOptions")?.child("Visible")?.text()?.contains("Hidden") == true) sheet.state = "hidden"
            }
        }
        if (sheets.isEmpty()) sheets += Sheet("Sheet1")
        return Workbook(sheets)
    }

    private fun table(sheet: Sheet, table: XmlElement, styles: Map<String, CellStyle>) {
        val columnStyles = HashMap<Int, CellStyle>()
        val records = ArrayList<ColumnRecord>()
        var col = 0
        for (c in table.children("Column")) {
            c.attr("Index")?.toIntOrNull()?.let { col = it - 1 }
            val last = col + (c.attr("Span")?.toIntOrNull() ?: 0)
            if (col !in 0..16_383 || last > 16_383) break
            val attrs = LinkedHashMap<String, String>()
            c.attr("Width")?.toFloatOrNull()?.let { attrs["width"] = ((it * 96 / 72 - 5) / 7).coerceAtLeast(0f).toString() }
            if (c.attr("Hidden") == "1") attrs["hidden"] = "1"
            if ("width" in attrs) for (i in col..last) sheet.columnWidths[i] = attrs.getValue("width").toFloat()
            if ("hidden" in attrs) records += ColumnRecord(col, last, attrs)
            styles[c.attr("StyleID")]?.let { st -> for (i in col..last) columnStyles[i] = st }
            col = last + 1
        }
        sheet.columnRecords = records
        val merged = ArrayList<CellArea>()
        val taken = HashSet<CellRef>()
        var row = 0
        for (r in table.children("Row")) {
            r.attr("Index")?.toIntOrNull()?.let { row = it - 1 }
            if (row !in 0..1_048_575) break
            val attrs = LinkedHashMap<String, String>()
            r.attr("Height")?.toFloatOrNull()?.let { attrs["ht"] = it.toString(); attrs["customHeight"] = "1" }
            if (r.attr("Hidden") == "1") attrs["hidden"] = "1"
            if (attrs.isNotEmpty()) sheet.setRowRecord(row, RowRecord(attrs))
            val rowStyle = styles[r.attr("StyleID")]
            col = 0
            for (c in r.children("Cell")) {
                val index = c.attr("Index")?.toIntOrNull()
                if (index != null) col = index - 1 else while (CellRef(row, col) in taken) col++
                if (col !in 0..16_383) break
                val ref = CellRef(row, col)
                val style = styles[c.attr("StyleID")] ?: rowStyle ?: columnStyles[col] ?: styles["Default"]
                if (style != null && !style.isDefault) sheet.setStyle(ref, style)
                val data = c.child("Data")
                val formula = c.attr("Formula")?.takeIf { it.startsWith("=") }?.let { a1(it, ref) }
                val text = data?.text().orEmpty()
                val raw = when {
                    formula != null -> formula
                    text.isEmpty() -> ""
                    else -> when (data?.attr("Type")) {
                        "Number" -> text.trim().toDoubleOrNull()?.let { Value.raw(it) } ?: FormulaEngine.quoted(text)
                        "Boolean" -> if (text.trim() == "1") "TRUE" else "FALSE"
                        "DateTime" -> moment(text.trim())?.let { Value.raw(it) } ?: FormulaEngine.quoted(text)
                        "Error" -> text.trim()
                        else -> FormulaEngine.quoted(text)
                    }
                }
                if (raw.isNotEmpty()) sheet.load(ref, raw)
                val across = (c.attr("MergeAcross")?.toIntOrNull() ?: 0).coerceIn(0, 16_383 - col)
                val down = (c.attr("MergeDown")?.toIntOrNull() ?: 0).coerceIn(0, 1_048_575 - row)
                if (across > 0 || down > 0) {
                    merged += CellArea(row, col, row + down, col + across)
                    if ((across + 1L) * (down + 1L) < 100_000) for (y in row..row + down) for (x in col..col + across) taken += CellRef(y, x)
                }
                col += across + 1
            }
            row += 1 + (r.attr("Span")?.toIntOrNull() ?: 0)
        }
        sheet.merged = merged
    }

    private val MOMENT = Regex("""(-?\d{4})-(\d\d)-(\d\d)(?:T(\d\d):(\d\d)(?::(\d\d(?:\.\d+)?))?)?""")

    private fun moment(text: String): Double? {
        val m = MOMENT.find(text) ?: return null
        val (y, mo, d) = m.destructured
        val time = (m.groupValues[4].toDoubleOrNull() ?: 0.0) / 24 + (m.groupValues[5].toDoubleOrNull() ?: 0.0) / 1440 + (m.groupValues[6].toDoubleOrNull() ?: 0.0) / 86_400
        // A time of day has the last day of 1899 in front.
        return if (y == "1899") time else NumberFormat.serial(y.toInt(), mo.toInt(), d.toInt()) + time
    }

    private fun style(e: XmlElement, base: CellStyle?): CellStyle {
        val b = base ?: CellStyle.DEFAULT
        val font = e.child("Font")
        val interior = e.child("Interior")
        val align = e.child("Alignment")
        val borders = e.child("Borders")?.children("Border").orEmpty().filter { it.attr("LineStyle").let { l -> l != null && l != "None" } }.mapNotNull { it.attr("Position") }.toSet()
        fun line(side: String) = if (side in borders) BorderSide() else null
        return b.copy(
            bold = font?.attr("Bold")?.let { it == "1" } ?: b.bold,
            italic = font?.attr("Italic")?.let { it == "1" } ?: b.italic,
            underline = font?.attr("Underline")?.let { it != "None" } ?: b.underline,
            strike = font?.attr("StrikeThrough")?.let { it == "1" } ?: b.strike,
            fontColor = font?.attr("Color")?.let { c -> color(c)?.takeIf { it != 0xFF000000 } } ?: b.fontColor,
            fontSizePt = font?.attr("Size")?.toFloatOrNull()?.takeIf { it != 11f } ?: b.fontSizePt,
            fill = if (interior?.attr("Pattern").let { it == null || it == "None" }) b.fill else color(interior?.attr("Color")) ?: b.fill,
            borders = if (borders.isEmpty()) b.borders else CellBorders(left = line("Left"), right = line("Right"), top = line("Top"), bottom = line("Bottom")),
            hAlign = when (align?.attr("Horizontal")) { "Left" -> HAlign.LEFT; "Center" -> HAlign.CENTER; "Right" -> HAlign.RIGHT; else -> b.hAlign },
            wrap = align?.attr("WrapText")?.let { it == "1" } ?: b.wrap,
            numFmt = e.child("NumberFormat")?.attr("Format")?.let { NAMED_FORMATS.getOrDefault(it, it) } ?: b.numFmt,
        )
    }

    private val NAMED_FORMATS = mapOf(
        "General" to null, "General Number" to null, "General Date" to NumberFormat.builtin(22), "Long Date" to "[\$-F800]dddd, mmmm dd, yyyy", "Medium Date" to "dd-mmm-yy",
        "Short Date" to NumberFormat.builtin(14), "Long Time" to "h:mm:ss", "Medium Time" to "h:mm AM/PM", "Short Time" to "h:mm", "Currency" to "#,##0.00",
        "Euro Currency" to "#,##0.00 \"€\"", "Fixed" to "0.00", "Standard" to "#,##0.00", "Percent" to "0.00%", "Scientific" to "0.00E+00",
        "Yes/No" to "\"Yes\";\"Yes\";\"No\"", "True/False" to "\"True\";\"True\";\"False\"", "On/Off" to "\"On\";\"On\";\"Off\"",
    )

    private val R1C1 = Regex("""'(?:[^']|'')*'|"(?:[^"]|"")*"|(?<![\w.$])(?:R(\[-?\d+]|\d+)?C(\[-?\d+]|\d+)?|R(\[-?\d+]|\d+)|C(\[-?\d+]|\d+))(?![\w.(])""")

    /** `R[-1]C2` as it is seen from [at], in the way this app writes cells. */
    internal fun a1(formula: String, at: CellRef): String {
        fun place(s: String, own: Int): Pair<Int, Boolean> = when {
            s.isEmpty() -> own to false
            s[0] == '[' -> own + s.substring(1, s.length - 1).toInt() to false
            else -> s.toInt() - 1 to true
        }
        fun column(s: String) = place(s, at.col).let { (c, fixed) -> (if (fixed) "$" else "") + CellRef.columnName(Math.floorMod(c, 16_384)) }
        fun row(s: String) = place(s, at.row).let { (r, fixed) -> (if (fixed) "$" else "") + (Math.floorMod(r, 1_048_576) + 1) }
        var last = 0
        val sb = StringBuilder()
        val all = R1C1.findAll(formula).toList()
        for (m in all) {
            sb.append(formula, last, m.range.first)
            last = m.range.last + 1
            val (r, c, wholeRow, wholeColumn) = m.destructured
            val v = m.value
            if (v[0] == '\'' || v[0] == '"') { sb.append(v); continue }
            val inRange = formula.getOrNull(last) == ':' || m.range.first > 0 && formula[m.range.first - 1] == ':'
            sb.append(
                when {
                    wholeRow.isNotEmpty() -> row(wholeRow).let { if (inRange) it else "$it:$it" }
                    wholeColumn.isNotEmpty() -> column(wholeColumn).let { if (inRange) it else "$it:$it" }
                    else -> column(c) + row(r)
                },
            )
        }
        return sb.append(formula, last, formula.length).toString()
    }

    // --- web pages as documents -------------------------------------------------------------------------------

    private class PageText {
        private val paragraphs = ArrayList<Paragraph>()
        private val embeds = LinkedHashMap<Int, Embed>()
        private val runs = ArrayList<TextRun>()
        private var style = ParagraphStyle.NORMAL
        private var list = ListType.NONE
        private var align = Alignment.START
        private var pictures = false

        fun read(root: XmlElement): TextDocument {
            walk(root.child("body") ?: root, TextRun(""))
            flush()
            return TextDocument(paragraphs.ifEmpty { listOf(Paragraph(emptyList())) }, lossyImport = pictures, embeds = embeds)
        }

        private fun flush() {
            while (runs.isNotEmpty() && runs.last().text.isBlank() && '\n' !in runs.last().text) runs.removeAt(runs.lastIndex)
            if (runs.isNotEmpty()) runs[runs.lastIndex] = runs.last().let { it.copy(text = it.text.trimEnd(' ')) }
            if (runs.isNotEmpty()) paragraphs += Paragraph(runs.toList(), style, list, align).normalized()
            runs.clear()
        }

        private fun text(raw: String, like: TextRun, pre: Boolean) {
            val t = if (pre) raw.replace("\r", "") else {
                val s = raw.replace(Regex("[ \\t\\r\\n\\u000C]+"), " ")
                if (runs.isEmpty() || runs.last().text.let { it.endsWith(' ') || it.endsWith('\n') }) s.trimStart(' ') else s
            }
            if (t.isNotEmpty()) runs += like.copy(text = t)
        }

        private fun block(e: XmlElement, like: TextRun, pre: Boolean, newStyle: ParagraphStyle = style, newList: ListType = list) {
            flush()
            val old = Triple(style, list, align)
            style = newStyle
            list = newList
            align = when ((css(e)["text-align"] ?: e.attributes["align"])?.lowercase()) {
                "center" -> Alignment.CENTER
                "right" -> Alignment.END
                "justify" -> Alignment.JUSTIFY
                "left" -> Alignment.START
                else -> if (e.name == "center") Alignment.CENTER else align
            }
            e.children.forEach { child(it, like, pre) }
            flush()
            style = old.first
            list = old.second
            align = old.third
        }

        private fun child(n: XmlNode, like: TextRun, pre: Boolean) {
            when (n) {
                is XmlText -> text(n.text, like, pre)
                is XmlElement -> walk(n, like, pre)
            }
        }

        private fun walk(e: XmlElement, like: TextRun, pre: Boolean = false) {
            val css = css(e)
            val run = like.copy(
                bold = when (css["font-weight"]) { null -> like.bold; "normal", "400" -> false; else -> true },
                italic = css["font-style"]?.let { it == "italic" } ?: like.italic,
                underline = css["text-decoration"]?.let { "underline" in it } ?: like.underline,
                sizePt = css["font-size"]?.let { Regex("""^([\d.]+)pt$""").find(it)?.groupValues?.get(1)?.toFloatOrNull() } ?: like.sizePt,
            )
            when (e.name) {
                "head", "script", "style", "title", "xml", "noscript", "template" -> {}
                "br" -> runs += like.copy(text = "\n")
                "hr" -> flush()
                "img" -> pictures = true
                "h1" -> block(e, run, pre, ParagraphStyle.HEADING1)
                "h2" -> block(e, run, pre, ParagraphStyle.HEADING2)
                "h3", "h4", "h5", "h6" -> block(e, run, pre, ParagraphStyle.HEADING3)
                "blockquote" -> block(e, run, pre, ParagraphStyle.QUOTE)
                "ul" -> block(e, run, pre, newList = ListType.BULLET)
                "ol" -> block(e, run, pre, newList = ListType.NUMBERED)
                "pre" -> block(e, run, true)
                "table" -> table(e, run, pre)
                "b", "strong", "th" -> e.children.forEach { child(it, run.copy(bold = true), pre) }
                "i", "em", "cite", "var" -> e.children.forEach { child(it, run.copy(italic = true), pre) }
                "u", "ins" -> e.children.forEach { child(it, run.copy(underline = true), pre) }
                "s", "strike", "del" -> e.children.forEach { child(it, run.copy(strike = true), pre) }
                "body", "p", "div", "section", "article", "header", "footer", "main", "nav", "aside", "center", "address", "li", "dl", "dt", "dd", "form", "figure", "figcaption" -> block(e, run, pre)
                else -> e.children.forEach { child(it, run, pre) }
            }
        }

        private fun table(e: XmlElement, like: TextRun, pre: Boolean) {
            flush()
            val rows = rows(e).map { tr -> tr.elements.filter { it.name == "td" || it.name == "th" } }.filter { it.isNotEmpty() }
            val cols = rows.maxOfOrNull { it.size } ?: return
            // Tables with a single column, or others inside them, only arrange the page.
            if (cols == 1 || e.descendants("table").isNotEmpty() || cols > 60) {
                for (row in rows) for (cell in row) block(cell, like, pre)
                return
            }
            val id = embeds.size + 1
            embeds[id] = DocxTable.embed(DocxTable.create(rows.size, cols, rows.map { r -> r.map { text(it) } }))
            paragraphs += Paragraph(listOf(TextRun(EMBED_CHAR.toString(), embedId = id)))
        }
    }
}
