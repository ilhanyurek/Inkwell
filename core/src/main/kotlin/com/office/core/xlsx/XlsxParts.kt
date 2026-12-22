package com.office.core.xlsx

import com.office.core.formula.FormulaEngine
import com.office.core.formula.FormulaRefs
import com.office.core.sheet.CellArea
import com.office.core.sheet.CellRef
import com.office.core.sheet.Sheet
import com.office.core.sheet.SheetTable
import com.office.core.sheet.StructureEdit
import com.office.core.sheet.Workbook
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlNode
import com.office.core.xml.XmlText
import com.office.core.xml.XmlWriter
import com.office.core.xml.withChildren
import com.office.core.zip.PackageEdit

/**
 * Parts around the worksheets that are kept from the file but point to cells: tables, comments, drawings, charts and
 * pivot tables. They follow the rows, columns and sheets that were changed.
 */
internal class XlsxParts(private val pkg: PackageEdit, private val workbook: Workbook, private val oldNames: List<String>, private val newNames: List<String>) {

    /** The sheets of the file by the name they had there; null for those that are gone. */
    private val sheets: Map<String, Sheet?> = oldNames.associateWith { name -> workbook.sheets.firstOrNull { it.source?.name == name } }
    private val edited = sheets.filterValues { !it?.structureEdits.isNullOrEmpty() }
    private val gone = sheets.filterValues { it == null }.keys
    private val renamed: Map<String, String> = sheets.mapNotNull { (old, s) ->
        s?.let { newNames[workbook.sheets.indexOf(it)] }?.takeIf { it != old }?.let { old to it }
    }.toMap()

    fun update() {
        for (sheet in workbook.sheets) {
            val path = sheet.source?.path ?: continue
            for (t in sheet.tables) if (t.path in pkg) runCatching { table(sheet, t) }
            val left = sheet.tables.mapTo(HashSet()) { it.path }
            val lost = pkg.targets(path, "table").filter { it !in left }
            if (lost.isNotEmpty() && sheet.structureEdits.isNotEmpty()) drop(path, sheet, lost)
            if (sheet.structureEdits.isEmpty()) continue
            for (part in pkg.targets(path, "comments")) change(part) { refs(it, "comment", sheet.structureEdits) }
            for (part in pkg.targets(path, "threadedComment")) change(part) { refs(it, "threadedComment", sheet.structureEdits) }
            for (part in pkg.targets(path, "vmlDrawing")) pkg.text(part)?.let { pkg[part] = notes(it, sheet.structureEdits) }
            for (part in pkg.targets(path, "drawing")) change(part) { anchors(it, sheet.structureEdits) }
            for (part in pkg.targets(path, "pivotTable")) change(part) { root ->
                deep(root) { e -> if (e.localName == "location") e.attr("ref")?.let { SheetXmlRefs.moved(it, sheet.structureEdits) }?.let { e.with("ref", it) } ?: e else e }
            }
        }
        if (edited.isEmpty() && gone.isEmpty() && renamed.isEmpty()) return
        for (part in pkg.names.toList()) {
            val file = part.substringAfterLast('/')
            when {
                !file.endsWith(".xml") -> {}
                part.contains("/charts/") && file.startsWith("chart") || part.contains("/chartEx") -> change(part) { root ->
                    deep(root) { e ->
                        if (e.localName != "f" || e.elements.isNotEmpty()) e
                        else formula(e.text()).let { if (it == e.text()) e else XmlElement(e.name, e.attributes, listOf(XmlText(it))) }
                    }
                }
                file.startsWith("pivotCacheDefinition") -> change(part) { root ->
                    deep(root) { e -> if (e.localName == "worksheetSource") pivotSource(e) else e }
                }
            }
        }
    }

    private inline fun change(part: String, how: (XmlElement) -> XmlElement) {
        runCatching {
            val root = pkg.xml(part) ?: return
            val new = how(root)
            if (new !== root) pkg[part] = XmlWriter.write(new, declaration = true)
        }
    }

    /** Applies [how] to every element, innermost first; the same element comes back when nothing changed. */
    private fun deep(e: XmlElement, how: (XmlElement) -> XmlElement): XmlElement {
        var changed = false
        val children = e.children.map { c -> if (c is XmlElement) deep(c, how).also { if (it !== c) changed = true } else c }
        return how(if (changed) e.withChildren(children) else e)
    }

    private fun XmlElement.with(key: String, value: String) = if (attributes[key] == value) this else XmlElement(name, LinkedHashMap(attributes).also { it[key] = value }, children)

    /** A formula of the original file with everything that happened to the sheets since. */
    private fun formula(text: String): String {
        var f = text
        for ((name, sheet) in edited) for (e in sheet!!.structureEdits) FormulaRefs.edit(f, name, home = false, e)?.let { f = it.formula }
        for (name in gone) f = FormulaRefs.remove(f, name)
        // Two sheets may have swapped their names.
        renamed.keys.forEachIndexed { i, old -> f = FormulaRefs.rename(f, old, "InkwellSheet$i") }
        renamed.values.forEachIndexed { i, new -> f = FormulaRefs.rename(f, "InkwellSheet$i", new) }
        return f
    }

    private fun pivotSource(e: XmlElement): XmlElement {
        val name = e.attr("sheet") ?: return e
        var out = e
        edited[name]?.let { s -> e.attr("ref")?.let { SheetXmlRefs.moved(it, s.structureEdits) }?.let { out = out.with("ref", it) } }
        renamed[name]?.let { out = out.with("sheet", it) }
        return out
    }

    // --- comments ----------------------------------------------------------------------------

    private fun refs(root: XmlElement, tag: String, edits: List<StructureEdit>): XmlElement {
        fun walk(e: XmlElement): XmlElement {
            var changed = false
            val out = ArrayList<XmlNode>(e.children.size)
            for (c in e.children) {
                if (c is XmlElement && c.localName == tag) {
                    val ref = c.attr("ref")
                    val new = ref?.let { SheetXmlRefs.moved(it, edits) }
                    if (new != ref) changed = true
                    if (new != null) out += c.with("ref", new)
                } else if (c is XmlElement) {
                    out += walk(c).also { if (it !== c) changed = true }
                } else {
                    out += c
                }
            }
            return if (changed) e.withChildren(out) else e
        }
        return walk(root)
    }

    private val shape = Regex("""<((?:\w+:)?)shape\b.*?</\1shape>""", RegexOption.DOT_MATCHES_ALL)
    private val row = Regex("""(<(?:\w+:)?Row>\s*)(\d+)(\s*<)""")
    private val column = Regex("""(<(?:\w+:)?Column>\s*)(\d+)(\s*<)""")
    private val anchor = Regex("""(<(?:\w+:)?Anchor>)([^<]*)(<)""")

    /** The boxes of comments; they are VML, which is not always well-formed XML. */
    private fun notes(text: String, edits: List<StructureEdit>): String = shape.replace(text) { m ->
        val s = m.value
        val r = row.find(s)?.groupValues?.get(2)?.toIntOrNull()
        val c = column.find(s)?.groupValues?.get(2)?.toIntOrNull()
        if (r == null || c == null) return@replace s
        val new = edits.fold(CellRef(r, c) as CellRef?) { ref, e -> ref?.let(e::map) } ?: return@replace ""
        val down = new.row - r
        val right = new.col - c
        s.replace(row) { it.groupValues[1] + new.row + it.groupValues[3] }
            .replace(column) { it.groupValues[1] + new.col + it.groupValues[3] }
            .replace(anchor) { a ->
                val n = a.groupValues[2].split(',').map { it.trim().toIntOrNull() }
                if (n.size != 8 || n.any { it == null }) a.value
                else a.groupValues[1] + n.mapIndexed { i, v -> (v!! + when (i) { 0, 4 -> right; 2, 6 -> down; else -> 0 }).coerceAtLeast(0) }.joinToString(", ") + a.groupValues[3]
            }
    }

    // --- drawings --------------------------------------------------------------------------------

    private fun anchors(root: XmlElement, edits: List<StructureEdit>): XmlElement {
        fun place(e: XmlElement): XmlElement {
            val r = e.child("row")?.text()?.trim()?.toIntOrNull() ?: return e
            val c = e.child("col")?.text()?.trim()?.toIntOrNull() ?: return e
            var y = r
            var x = c
            for (s in edits) if (s.rows) y = s.map(y) ?: s.at else x = s.map(x) ?: s.at
            if (y == r && x == c) return e
            return e.withChildren(e.children.map { k ->
                if (k is XmlElement && k.localName == "row") XmlElement(k.name, k.attributes, listOf(XmlText(y.toString())))
                else if (k is XmlElement && k.localName == "col") XmlElement(k.name, k.attributes, listOf(XmlText(x.toString())))
                else k
            })
        }
        var changed = false
        val out = root.children.map { a ->
            if (a !is XmlElement || !a.localName.endsWith("CellAnchor") || a.attr("editAs") == "absolute") a else {
                val kids = a.children.map { k -> if (k is XmlElement && (k.localName == "from" || k.localName == "to")) place(k) else k }
                if (kids.indices.any { kids[it] !== a.children[it] }) { changed = true; a.withChildren(kids) } else a
            }
        }
        return if (changed) root.withChildren(out) else root
    }

    // --- tables ----------------------------------------------------------------------------------------

    private fun table(sheet: Sheet, t: SheetTable) {
        val root = pkg.xml(t.path) ?: return
        val old = root.attr("ref")?.let(CellArea::parse) ?: return
        val oldColumns = root.child("tableColumns")?.children("tableColumn").orEmpty()
        val oldNames = oldColumns.map { XlsxReader.decode(it.attr("name").orEmpty()) }
        if (old == t.area && oldNames == t.columns && (root.attr("totalsRowCount")?.toIntOrNull() ?: 0) == t.totalsRows) return
        val prefix = root.name.substringBefore(':', "").let { if (it.isEmpty()) "" else "$it:" }
        val attributes = LinkedHashMap(root.attributes)
        attributes["ref"] = t.area.toString()
        if (t.totalsRows == 0) { attributes.remove("totalsRowCount"); if (attributes.containsKey("totalsRowShown")) attributes["totalsRowShown"] = "0" }

        // Which column of the file each column is now: by the edits, or by its place when only names changed.
        val from = HashMap<Int, XmlElement>()
        oldColumns.forEachIndexed { i, c ->
            var now: Int? = old.left + i
            for (e in sheet.structureEdits) if (!e.rows) now = now?.let { e.map(it) }
            now?.let { from[it - t.area.left] = c }
        }
        var id = (oldColumns.mapNotNull { it.attr("id")?.toIntOrNull() }.maxOrNull() ?: 0) + 1
        val columns = t.columns.mapIndexed { i, name ->
            val c = from[i]
            val a = LinkedHashMap(c?.attributes ?: linkedMapOf("id" to (id++).toString()))
            a["name"] = XlsxWriter.encode(name).replace("\n", "_x000a_")
            XmlElement("${prefix}tableColumn", a, c?.children?.map(::tableFormula).orEmpty())
        }
        val children = root.children.mapNotNull { c ->
            when {
                c !is XmlElement -> c
                c.localName == "tableColumns" -> XmlElement(c.name, linkedMapOf("count" to columns.size.toString()), columns)
                c.localName == "autoFilter" -> {
                    val area = CellArea(t.area.top, t.area.left, t.area.bottom - t.totalsRows, t.area.right)
                    // Conditions of the filter count the columns; they do not survive when those changed.
                    val sameColumns = old.cols == t.area.cols && sheet.structureEdits.none { !it.rows }
                    XmlElement(c.name, LinkedHashMap(c.attributes).also { it["ref"] = area.toString() }, if (sameColumns) c.children else emptyList())
                }
                c.localName == "sortState" -> if (sheet.structureEdits.isEmpty()) c else null
                else -> c
            }
        }
        pkg[t.path] = XmlWriter.write(XmlElement(root.name, attributes, children), declaration = true)
    }

    private fun tableFormula(n: XmlNode): XmlNode =
        if (n is XmlElement && n.localName.endsWith("Formula")) formula(n.text()).let { if (it == n.text()) n else XmlElement(n.name, n.attributes, listOf(XmlText(it))) } else n

    /** Takes tables out of the sheet whose rows are all gone. */
    private fun drop(path: String, sheet: Sheet, tables: List<String>) {
        val ids = pkg.relations(path).filter { it.type.endsWith("/table") && pkg.target(path, it) in tables }.map { it.id }.toSet()
        pkg.unrelate(path) { it.id in ids }
        val text = pkg.text(path) ?: return
        val left = pkg.targets(path, "table").size
        var out = Regex("""<(\w+:)?tablePart\b[^>]*?(\w+:)?id="([^"]*)"[^>]*/>""").replace(text) { if (it.groupValues[3] in ids) "" else it.value }
        out = Regex("""<(\w+:)?tableParts\b[^>]*>\s*</(\w+:)?tableParts>""").replace(out, "")
        out = Regex("""(<(?:\w+:)?tableParts\b[^>]*?count=")\d+""").replace(out) { it.groupValues[1] + left }
        pkg[path] = out
    }

    companion object {
        /**
         * Makes headings and column names of tables agree, as Excel insists on: headings are text, none is empty and
         * none comes twice. Formulas that use a column by its name follow.
         */
        fun nameColumns(workbook: Workbook) {
            for (i in workbook.sheets.indices) {
                val sheet = workbook.sheets[i]
                if (sheet.tables.isEmpty()) continue
                val renames = ArrayList<Triple<String, String, String>>()
                val headings = HashMap<CellRef, String>()
                val tables = sheet.tables.map { t ->
                    if (t.headerRows == 0) return@map t
                    val used = HashSet<String>()
                    val names = t.columns.mapIndexed { c, old ->
                        val ref = CellRef(t.area.top, t.area.left + c)
                        val raw = sheet[ref]
                        val shown = if (raw.startsWith("'")) raw.substring(1) else raw
                        // A heading that is a formula keeps its name; the file has the text of both.
                        var name = if (raw.startsWith("=")) old else shown.ifEmpty { old.ifEmpty { "Column${c + 1}" } }
                        val base = name
                        var n = 2
                        while (!used.add(name.lowercase())) name = "$base${n++}"
                        if (!raw.startsWith("=") && FormulaEngine.quoted(name) != raw) headings[ref] = FormulaEngine.quoted(name)
                        if (name != old) renames += Triple(t.name, old, name)
                        name
                    }
                    if (names == t.columns) t else t.copy(columns = names)
                }
                if (renames.isEmpty() && headings.isEmpty()) continue
                workbook.writable(i).let { s ->
                    s.tables = tables
                    for ((ref, text) in headings) s.cells[ref] = text
                }
                if (renames.isNotEmpty()) rename(workbook, renames)
            }
        }

        private fun rename(workbook: Workbook, renames: List<Triple<String, String, String>>) {
            for (i in workbook.sheets.indices) {
                val sheet = workbook.sheets[i]
                val changed = sheet.cells.entries.filter { (_, raw) -> raw.startsWith("=") && raw.contains('[') }.mapNotNull { (ref, raw) ->
                    val area = sheet.tables.firstOrNull { ref in it.area }?.name
                    val new = renames.fold(raw) { f, (table, old, name) -> FormulaRefs.renameColumn(f, table, old, name, inside = area.equals(table, ignoreCase = true)) }
                    if (new == raw) null else ref to new
                }
                if (changed.isNotEmpty()) workbook.writable(i).let { s -> for ((ref, f) in changed) s.cells[ref] = f }
            }
        }
    }
}
