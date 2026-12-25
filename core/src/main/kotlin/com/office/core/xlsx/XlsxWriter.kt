package com.office.core.xlsx

import com.office.core.formula.FormulaEngine
import com.office.core.formula.FormulaParser
import com.office.core.formula.FunctionNames
import com.office.core.formula.SheetNames
import com.office.core.sheet.CellArea
import com.office.core.sheet.CellRef
import com.office.core.sheet.CellStyle
import com.office.core.sheet.Sheet
import com.office.core.sheet.Value
import com.office.core.sheet.Workbook
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlNode
import com.office.core.xml.XmlWriter
import com.office.core.xml.withChildren
import com.office.core.xml.xmlEscape
import com.office.core.xml.xmlEscapeText
import com.office.core.zip.PackageEdit
import com.office.core.zip.ZipPackage
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.Writer
import java.util.Locale

object XlsxWriter {

    private const val MAIN = XlsxStyles.MAIN_NS
    private const val REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val CT = "application/vnd.openxmlformats-officedocument.spreadsheetml"
    private const val DECLARATION = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>"""

    /**
     * Writes [workbook]. With [original] (the package it was read from) every part we do not model (charts, drawings,
     * comments, themes…) is kept, and what points to cells follows the rows and columns that were inserted or removed.
     * [extension] is that of the file to write, for one that was a template or had macros before.
     */
    fun write(workbook: Workbook, output: OutputStream, original: ZipPackage? = null, extension: String? = null) {
        val from = original?.takeIf { it.contains(XlsxReader.workbookPart(it)) }
        val edit = PackageEdit(from ?: blank())
        val path = XlsxReader.workbookPart(from ?: blank())
        Saving(workbook, edit, path, isNew = from == null).run()
        edit.fit(path, extension)
        edit.write(output)
    }

    private fun blank() = ZipPackage(
        mapOf(
            "[Content_Types].xml" to """$DECLARATION<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="$CT.sheet.main+xml"/></Types>""",
            "_rels/.rels" to """$DECLARATION<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$REL/officeDocument" Target="xl/workbook.xml"/></Relationships>""",
            "xl/workbook.xml" to """$DECLARATION<workbook xmlns="$MAIN" xmlns:r="$REL"><bookViews><workbookView/></bookViews><sheets/><calcPr calcId="191029" fullCalcOnLoad="1"/></workbook>""",
        ).mapValues { it.value.toByteArray(Charsets.UTF_8) },
    )

    /** The table of texts that all sheets share. */
    private class Strings {
        private val index = HashMap<String, Int>()
        /** Long texts are in many cells at times and are made into XML only once. */
        private val plain = HashMap<String, Int>()
        private val items = ArrayList<String>()
        var uses = 0

        private fun id(xml: String): Int { uses++; return index.getOrPut(xml) { items += xml; items.size - 1 } }
        fun plain(text: String): Int {
            plain[text]?.let { uses++; return it }
            return id("""<t xml:space="preserve">${xmlEscapeText(encode(text))}</t>""").also { plain[text] = it }
        }
        fun rich(xml: String) = id(xml)
        val isEmpty get() = items.isEmpty()

        fun xml(): ByteArray = bytes { w ->
            w.append(DECLARATION).append("""<sst xmlns="$MAIN" count="$uses" uniqueCount="${items.size}">""")
            for (i in items) w.append("<si>").append(i).append("</si>")
            w.append("</sst>")
        }
    }

    private val escaped = Regex("_x(?=[0-9A-Fa-f]{4}_)")

    /** The other way around of [XlsxReader.decode]. */
    internal fun encode(s: String): String {
        val safe = if (s.contains("_x")) escaped.replace(s, "_x005F_x") else s
        if (safe.none { it < ' ' && it != '\n' && it != '\t' || it > '\uFFFD' }) return safe
        return buildString(safe.length + 16) { for (c in safe) if (c < ' ' && c != '\n' && c != '\t' || c > '\uFFFD') append("_x%04X_".format(Locale.ROOT, c.code)) else append(c) }
    }

    private inline fun bytes(write: (Writer) -> Unit): ByteArray {
        val out = ByteArrayOutputStream(64 * 1024)
        out.writer(Charsets.UTF_8).buffered(16 * 1024).use(write)
        return out.toByteArray()
    }

    private val ROOT_ORDER = listOf(
        "fileVersion", "fileSharing", "workbookPr", "workbookProtection", "bookViews", "sheets", "functionGroups", "externalReferences", "definedNames",
        "calcPr", "oleSize", "customWorkbookViews", "pivotCaches", "smartTagPr", "smartTagTypes", "webPublishing", "fileRecoveryPr", "webPublishObjects", "extLst",
    )

    private val WORKSHEET_ORDER = listOf(
        "sheetPr", "dimension", "sheetViews", "sheetFormatPr", "cols", "sheetData", "sheetCalcPr", "sheetProtection",
        "protectedRanges", "scenarios", "autoFilter", "sortState", "dataConsolidate", "customSheetViews", "mergeCells",
        "phoneticPr", "conditionalFormatting", "dataValidations", "hyperlinks", "printOptions", "pageMargins", "pageSetup",
        "headerFooter", "rowBreaks", "colBreaks", "customProperties", "cellWatches", "ignoredErrors", "smartTags",
        "drawing", "legacyDrawing", "legacyDrawingHF", "picture", "oleObjects", "controls", "webPublishItems",
        "tableParts", "extLst",
    )

    private class Saving(private val source: Workbook, private val pkg: PackageEdit, private val path: String, private val isNew: Boolean) {
        private val dir = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        private val stylesPath = pkg.targets(path, "styles").firstOrNull()
        private val stylesText = stylesPath?.let(pkg::text)
        private val styles: XlsxStyles
        private val strings = Strings()
        private val names = uniqueNames(source)
        private val workbook: Workbook = source.snapshot().also { FormulaEngine(it).storeArrays() }
        private val engine: FormulaEngine

        init {
            val root = stylesPath?.let { runCatching { pkg.xml(it) }.getOrNull() }
            val theme = pkg.targets(path, "theme").firstOrNull()?.let { runCatching { pkg.xml(it) }.getOrNull() }
            styles = XlsxStyles(root, XlsxColors(theme, root))
            // Texts in the headings of tables and the names of their columns are the same thing.
            if (!isNew) XlsxParts.nameColumns(workbook)
            engine = FormulaEngine(workbook)
        }

        fun run() {
            val oldNames = pkg.xml(path)?.child("sheets")?.children("sheet").orEmpty().map { it.attr("name").orEmpty() }
            val relations = pkg.relations(path)
            val entries = workbook.sheets.map { sheet ->
                val known = sheet.source?.takeIf { s -> !isNew && s.path in pkg && relations.any { it.id == s.relId && pkg.target(path, it) == s.path } }
                if (known != null) known.relId to known.path else {
                    val part = pkg.unusedName("${dir}worksheets/sheet", ".xml")
                    pkg.add(part, ByteArray(0), "$CT.worksheet+xml")
                    copyLinks(sheet, part)
                    pkg.relate(path, "$REL/worksheet", part.removePrefix(dir)) to part
                }
            }
            workbook.sheets.forEachIndexed { i, sheet ->
                if (sheet.source?.isGrid != false || entries[i].second != sheet.source?.path) pkg[entries[i].second] = bytes { write(it, sheet, i == activeIndex()) }
            }
            if (!isNew) {
                XlsxParts(pkg, workbook, oldNames, names).update()
                val kept = entries.mapTo(HashSet()) { it.first }
                pkg.unrelate(path) { r -> r.type.substringAfterLast('/') in SHEET_TYPES && r.id !in kept }
                // The calculation chain lists formula cells; it is stale after edits and Excel rebuilds it.
                pkg.unrelate(path) { it.type.endsWith("/calcChain") }
            }
            writeWorkbook(entries.map { it.first })
            writeStrings()
            if (stylesPath != null) pkg[stylesPath] = styles.written(stylesText) else {
                pkg.add("${dir}styles.xml", styles.written(null).toByteArray(Charsets.UTF_8), "$CT.styles+xml")
                pkg.relate(path, "$REL/styles", "styles.xml")
            }
            pkg.prune()
        }

        private fun activeIndex(): Int = source.active.takeIf { source.sheets.getOrNull(it)?.state == null && it in source.sheets.indices }
            ?: source.sheets.indexOfFirst { it.state == null }.coerceAtLeast(0)

        /** The web links of a duplicated sheet, which are relationships of the original's part. */
        private fun copyLinks(sheet: Sheet, part: String) {
            val from = sheet.copyOf?.path?.takeIf { !isNew && it in pkg } ?: return
            pkg.relations(from).filter { it.type.endsWith("/hyperlink") }.forEach { pkg.relateAs(part, it) }
        }

        private fun uniqueNames(workbook: Workbook): List<String> {
            val used = HashSet<String>()
            return workbook.sheets.mapIndexed { i, s ->
                val clean = SheetNames.clean(s.name).ifEmpty { "Sheet${i + 1}" }
                var name = clean
                var n = 2
                while (!used.add(name.lowercase())) name = "${clean.take(27)} ($n)".also { n++ }
                name
            }
        }

        private fun writeStrings() {
            val existing = pkg.targets(path, "sharedStrings").firstOrNull()
            if (strings.isEmpty) { if (existing != null) pkg.unrelate(path) { it.type.endsWith("/sharedStrings") }; return }
            if (existing != null) { pkg[existing] = strings.xml(); return }
            val part = "${dir}sharedStrings.xml".takeIf { it !in pkg } ?: pkg.unusedName("${dir}sharedStrings", ".xml")
            pkg.add(part, strings.xml(), "$CT.sharedStrings+xml")
            pkg.relate(path, "$REL/sharedStrings", part.removePrefix(dir))
        }

        // --- workbook ------------------------------------------------------------------------

        private fun writeWorkbook(ids: List<String>) {
            var root = pkg.xml(path)!!
            val prefix = root.name.substringBefore(':', "").let { if (it.isEmpty()) "" else "$it:" }
            val rel = root.attributes.entries.firstOrNull { it.key.startsWith("xmlns:") && it.value == REL }?.key?.removePrefix("xmlns:")
            val old = root.child("sheets")?.children("sheet").orEmpty()
            val oldById = old.associateBy { it.attr("r:id") ?: it.attr("id") }
            var next = (old.mapNotNull { it.attr("sheetId")?.toIntOrNull() }.maxOrNull() ?: 0) + 1
            val sheets = ids.mapIndexed { i, id ->
                val e = oldById[id]
                val attributes = LinkedHashMap<String, String>()
                // Every original attribute is kept (namespace declarations…).
                if (e != null) attributes += e.attributes else {
                    if (rel == null) attributes["xmlns:r"] = REL
                    attributes["name"] = ""
                    attributes["sheetId"] = (next++).toString()
                    attributes["${rel ?: "r"}:id"] = id
                }
                attributes["name"] = names[i]
                val state = workbook.sheets[i].state
                if (state != null) attributes["state"] = state else if (attributes["state"] != "visible") attributes.remove("state")
                XmlElement("${prefix}sheet", attributes, emptyList())
            }
            root = root.with("sheets", XmlElement("${prefix}sheets", emptyMap(), sheets), prefix)

            val index = workbook.sheets.withIndex().associate { it.value.id to it.index }
            val seen = HashSet<Pair<String, Int?>>()
            val defined = workbook.names.mapNotNull { n ->
                val at = if (n.scope == null) null else index[n.scope] ?: return@mapNotNull null
                if (!seen.add(n.name.lowercase() to at)) return@mapNotNull null
                val attributes = linkedMapOf("name" to n.name)
                if (at != null) attributes["localSheetId"] = at.toString()
                attributes += n.attrs.filterKeys { it in NAME_ATTRS }
                XmlElement("${prefix}definedName", attributes, listOf(com.office.core.xml.XmlText(n.formula)))
            }
            root = root.with("definedNames", if (defined.isEmpty()) null else XmlElement("${prefix}definedNames", emptyMap(), defined), prefix)

            val active = activeIndex()
            root.child("bookViews")?.let { views ->
                var first = true
                val new = views.children.map { v ->
                    if (v !is XmlElement || v.localName != "workbookView" || !first) v else {
                        first = false
                        val a = LinkedHashMap(v.attributes)
                        if (active > 0 || a.containsKey("activeTab")) a["activeTab"] = active.toString()
                        if ((a["firstSheet"]?.toIntOrNull() ?: 0) > active) a.remove("firstSheet")
                        XmlElement(v.name, a, v.children)
                    }
                }
                root = root.with("bookViews", views.withChildren(new), prefix)
            }
            // Excel works everything out again when it opens the file.
            val calc = LinkedHashMap(root.child("calcPr")?.attributes.orEmpty())
            calc["fullCalcOnLoad"] = "1"
            root = root.with("calcPr", XmlElement("${prefix}calcPr", calc, emptyList()), prefix)
            pkg[path] = XmlWriter.write(root, declaration = true)
        }

        /** The workbook element with its child [tag] replaced, added in its place, or removed. */
        private fun XmlElement.with(tag: String, element: XmlElement?, prefix: String): XmlElement {
            val old = child(tag)
            if (old != null) return withChildren(children.mapNotNull { if (it === old) element else it })
            if (element == null) return this
            val order = ROOT_ORDER.indexOf(tag)
            val at = children.indexOfFirst { it is XmlElement && ROOT_ORDER.indexOf(it.localName) > order }.let { if (it < 0) children.size else it }
            return withChildren(children.subList(0, at) + element + children.subList(at, children.size))
        }

        // --- sheets --------------------------------------------------------------------------------

        private fun write(w: Writer, sheet: Sheet, selected: Boolean) {
            w.append(DECLARATION).append("<worksheet")
            val attributes = LinkedHashMap<String, String>()
            attributes["xmlns"] = MAIN
            attributes["xmlns:r"] = REL
            (sheet.source ?: sheet.copyOf)?.rootAttrs?.let { attributes += it }
            attributes["xmlns"] = MAIN
            for ((k, v) in attributes) w.append(' ').append(k).append("=\"").append(xmlEscape(v, attribute = true)).append('"')
            w.append('>')

            val parts = ArrayList<Pair<String, String>>()
            if (sheet.usedMaxRow >= 0) parts += "dimension" to """<dimension ref="${CellArea(0, 0, sheet.usedMaxRow, sheet.usedMaxCol.coerceAtLeast(0))}"/>"""
            columns(sheet).let { if (it.isNotEmpty()) parts += "cols" to it }
            if (sheet.merged.isNotEmpty()) {
                parts += "mergeCells" to """<mergeCells count="${sheet.merged.size}">${sheet.merged.joinToString("") { """<mergeCell ref="$it"/>""" }}</mergeCells>"""
            }
            val views = sheet.extraXml.firstOrNull { it.first == "sheetViews" }?.second
            parts += "sheetViews" to XlsxViews.selected(XlsxViews.withFrozen(views, sheet.frozenRows, sheet.frozenCols), selected)
            parts += sheet.extraXml.filter { it.first != "sheetViews" && it.first != "mergeCells" }
            if (sheet.extraXml.none { it.first == "pageMargins" }) {
                parts += "pageMargins" to """<pageMargins left="0.7" right="0.7" top="0.75" bottom="0.75" header="0.3" footer="0.3"/>"""
            }
            parts += "sheetData" to ""
            for ((tag, xml) in parts.sortedBy { WORKSHEET_ORDER.indexOf(it.first).let { i -> if (i < 0) WORKSHEET_ORDER.size - 1 else i } }) {
                if (tag == "sheetData") rows(w, sheet) else w.append(xml)
            }
            w.append("</worksheet>")
        }

        /** The `col` elements, with the widths that were changed here. */
        private fun columns(sheet: Sheet): String {
            if (sheet.columnRecords.isEmpty() && sheet.columnWidths.isEmpty()) return ""
            // One entry per stretch of columns with the same attributes.
            val out = ArrayList<Triple<IntRange, Map<String, String>, CellStyle?>>()
            val cuts = sheet.columnWidths.keys.filter { it >= 0 }.toSortedSet()
            fun widened(col: Int, attrs: Map<String, String>): Map<String, String> =
                LinkedHashMap(attrs).also { it["width"] = sheet.columnWidths.getValue(col).toString(); it["customWidth"] = "1"; it.remove("bestFit") }
            for (r in sheet.columnRecords) {
                var from = r.first
                for (c in cuts.subSet(r.first, r.last + 1)) {
                    if (c > from) out += Triple(from until c, r.attrs, r.style)
                    out += Triple(c..c, widened(c, r.attrs), r.style)
                    from = c + 1
                }
                if (from <= r.last) out += Triple(from..r.last, r.attrs, r.style)
            }
            for (c in cuts) if (sheet.columnRecords.none { c in it }) out += Triple(c..c, widened(c, emptyMap()), null)
            return buildString {
                append("<cols>")
                for ((range, attrs, style) in out.sortedBy { it.first.first }) {
                    append("""<col min="${range.first + 1}" max="${range.last + 1}"""")
                    // A column needs a width to be valid.
                    if (!attrs.containsKey("width")) append(""" width="9.140625"""")
                    for ((k, v) in attrs) append(' ').append(k).append("=\"").append(xmlEscape(v)).append('"')
                    if (style != null) append(""" style="${styles.index(style)}"""")
                    append("/>")
                }
                append("</cols>")
            }
        }

        private fun rows(w: Writer, sheet: Sheet) {
            w.append("<sheetData>")
            val known = (sheet.source ?: sheet.copyOf)?.rootAttrs?.keys.orEmpty()
            val recorded = sheet.recordedRows
            var next = 0
            var row = -1
            fun open(r: Int) {
                w.append("""<row r="${r + 1}"""")
                sheet.rowRecord(r)?.let { record ->
                    record.style?.let { w.append(""" s="${styles.index(it)}" customFormat="1"""") }
                    for ((k, v) in record.attrs) {
                        // Attributes of an extension need its namespace.
                        if (k.contains(':') && "xmlns:${k.substringBefore(':')}" !in known) continue
                        w.append(' ').append(k).append("=\"").append(xmlEscape(v)).append('"')
                    }
                }
            }
            fun close() { if (row >= 0) w.append("</row>") }
            fun bare(until: Int) {
                while (next < recorded.size && recorded[next] < until) { open(recorded[next]); w.append("/>"); next++ }
                if (next < recorded.size && recorded[next] == until) next++
            }
            for (ref in refs(sheet)) {
                if (ref.row != row) {
                    close()
                    bare(ref.row)
                    row = ref.row
                    open(row)
                    w.append('>')
                }
                cell(w, sheet, ref)
            }
            close()
            bare(Int.MAX_VALUE)
            w.append("</sheetData>")
        }

        /** Every cell with content or a format, in order. */
        private fun refs(sheet: Sheet): Sequence<CellRef> = sequence {
            val a = sheet.cells.sorted().map { it.key }.iterator()
            val b = sheet.styles.sorted().map { it.key }.iterator()
            var x = if (a.hasNext()) a.next() else null
            var y = if (b.hasNext()) b.next() else null
            while (x != null || y != null) {
                val order = if (x == null) 1 else if (y == null) -1 else x.compareTo(y)
                yield(if (order <= 0) x!! else y!!)
                if (order <= 0) x = if (a.hasNext()) a.next() else null
                if (order >= 0) y = if (b.hasNext()) b.next() else null
            }
        }

        private fun cell(w: Writer, sheet: Sheet, ref: CellRef) {
            val raw = sheet.cells[ref].orEmpty()
            val style = sheet.styles[ref]
            val xf = if (style == null) 0 else styles.index(style)
            w.append("""<c r="$ref"""")
            if (xf != 0) w.append(""" s="$xf"""")
            val meta = sheet.formulaMeta[ref]
            meta?.cellAttrs?.forEach { (k, v) -> w.append(""" $k="${xmlEscape(v)}"""") }
            if (raw.isEmpty()) { w.append("/>"); return }

            if (raw.length > 1 && raw[0] == '=') {
                val formula = raw.substring(1)
                // Excel takes a file for damaged when a formula makes no sense, so a slip of the pen becomes text.
                val own = isNew || sheet.source == null || sheet.touched.containsKey(ref)
                if (own && !FormulaParser.isValid(formula)) { text(w, raw); return }
                val value = engine.value(sheet, ref)
                val stored = sheet.cachedValues[ref]
                val type = when (value) {
                    is Value.Bool -> "b"
                    is Value.Err -> "e"
                    is Value.Text -> "str"
                    else -> null
                }
                // An error that only means "not known here" is left for the next program to work out.
                val known = value !is Value.Err || stored == value || value.code in FILE_ERRORS && value.code != FormulaEngine.NAME
                if (type != null && known) w.append(""" t="$type"""")
                w.append('>')
                formula(w, formula, ref, meta)
                if (known) when (value) {
                    is Value.Num -> w.append("<v>").append(Value.raw(value.v)).append("</v>")
                    is Value.Bool -> w.append(if (value.v) "<v>1</v>" else "<v>0</v>")
                    is Value.Err -> w.append("<v>").append(xmlEscape(value.code)).append("</v>")
                    is Value.Text -> w.append("<v>").append(xmlEscapeText(encode(value.v))).append("</v>")
                    Value.Empty -> {}
                }
                w.append("</c>")
                return
            }
            when (val v = FormulaEngine.literal(raw, workbook.commaGroups)) {
                is Value.Num -> {
                    w.append('>')
                    if (meta?.isDataTable == true) formula(w, "", ref, meta)
                    w.append("<v>").append(Value.raw(v.v)).append("</v></c>")
                }
                is Value.Bool -> w.append(""" t="b"><v>${if (v.v) 1 else 0}</v></c>""")
                is Value.Err -> w.append(""" t="e"><v>${xmlEscape(v.code)}</v></c>""")
                else -> {
                    val plain = if (raw.startsWith("'")) raw.substring(1) else raw
                    val rich = sheet.richText[ref]?.takeIf { it.plain == plain }
                    w.append(""" t="s"><v>${if (rich != null) strings.rich(rich.xml) else strings.plain(plain)}</v></c>""")
                }
            }
        }

        private fun text(w: Writer, s: String) { w.append(""" t="s"><v>${strings.plain(s)}</v></c>""") }

        private fun formula(w: Writer, formula: String, ref: CellRef, meta: com.office.core.sheet.FormulaMeta?) {
            w.append("<f")
            if (meta != null && meta.attrs.isNotEmpty()) {
                for ((k, v) in meta.attrs) w.append(""" $k="${xmlEscape(v)}"""")
                w.append(""" ref="${CellArea(ref.row, ref.col, ref.row + meta.rows - 1, ref.col + meta.cols - 1)}"""")
            }
            if (formula.isEmpty()) w.append("/>") else w.append('>').append(xmlEscapeText(FunctionNames.toFile(formula))).append("</f>")
        }
    }

    private val NAME_ATTRS = setOf(
        "comment", "customMenu", "description", "help", "statusBar", "hidden", "function", "vbProcedure", "xlm", "functionGroupId", "shortcutKey", "publishToServer", "workbookParameter",
    )

    private val SHEET_TYPES = setOf("worksheet", "chartsheet", "dialogsheet", "macrosheet", "xlMacrosheet", "xlIntlMacrosheet")

    private val FILE_ERRORS = setOf("#NULL!", FormulaEngine.DIV0, FormulaEngine.VALUE, FormulaEngine.REF, FormulaEngine.NAME, FormulaEngine.NUM, FormulaEngine.NA, "#GETTING_DATA")
}
