package com.office.core.xlsx

import com.office.core.sheet.CellArea
import com.office.core.sheet.CellRef
import com.office.core.sheet.StructureEdit
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlNode
import com.office.core.xml.XmlParser
import com.office.core.xml.XmlText
import com.office.core.xml.XmlWriter

/** Cell references in the parts of a worksheet that are kept as XML: filters, validations, conditional formats, links… */
internal object SheetXmlRefs {

    private val FORMULAS = setOf("f", "formula", "formula1", "formula2")
    private val AREAS = setOf("ref", "sqref")
    private val worth = Regex("""<(\w+:)?(f|formula|formula1|formula2)[ >]|location=""")

    /**
     * [xml] after rows or columns of its own sheet were changed by [edit], with [formula] applied to every formula in it
     * (null leaves one alone). Empty when nothing is left of it.
     */
    fun rewrite(xml: String, edit: StructureEdit?, formula: (String) -> String?): String {
        if (edit == null && !worth.containsMatchIn(xml)) return xml
        val root = runCatching { XmlParser.parse(xml) }.getOrNull() ?: return xml
        val out = element(root, edit, formula) ?: return ""
        return if (out === root) xml else XmlWriter.write(out)
    }

    /** `A1:B2 D5` with every area moved; null when none is left. */
    fun areas(list: String, edit: StructureEdit): String? {
        val out = list.split(' ').filter { it.isNotEmpty() }.mapNotNull { a ->
            val area = CellArea.parse(a) ?: return@mapNotNull a
            edit.map(area)?.let { if (it == area) a else it.toString() }
        }
        return out.joinToString(" ").ifEmpty { null }
    }

    /** The areas of [list] after all of [edits]; null when none is left. */
    fun moved(list: String, edits: List<StructureEdit>): String? = edits.fold(list as String?) { l, e -> l?.let { areas(it, e) } }

    private fun element(e: XmlElement, edit: StructureEdit?, formula: (String) -> String?): XmlElement? {
        val name = e.localName
        var attributes = e.attributes
        fun change(key: String, value: String) {
            if (attributes[key] != value) attributes = LinkedHashMap(attributes).also { it[key] = value }
        }
        if (edit != null) {
            for ((key, value) in e.attributes) {
                val local = key.substringAfter(':')
                when {
                    local in AREAS -> change(key, areas(value, edit) ?: if (name == "selection") corner(edit) else return null)
                    local == "activeCell" -> change(key, CellRef.parse(value)?.let { edit.map(it)?.toString() } ?: corner(edit))
                    local == "topLeftCell" -> change(key, CellRef.parse(value)?.let { edit.map(it)?.toString() } ?: corner(edit))
                    local == "r" && (name == "cellWatch" || name == "inputCells") -> change(key, CellRef.parse(value)?.let { edit.map(it) }?.toString() ?: return null)
                    local == "id" && name == "brk" -> value.toIntOrNull()?.let { id ->
                        // A break lies in front of this row or column.
                        change(key, when {
                            id <= edit.at -> id
                            edit.count < 0 && id < edit.at - edit.count -> edit.at
                            else -> id + edit.count
                        }.toString())
                    }
                }
            }
        }
        if (name == "hyperlink") e.attributes["location"]?.let { old -> formula(old)?.takeIf { !it.contains('#') }?.let { change("location", it) } }

        if (name in FORMULAS && e.elements.isEmpty()) {
            val new = formula(e.text())
            return if (new == null && attributes === e.attributes) e else XmlElement(e.name, attributes, if (new == null) e.children else listOf(XmlText(new)))
        }
        var changed = false
        val children = ArrayList<XmlNode>(e.children.size)
        for (c in e.children) {
            if (c !is XmlElement) { children += c; continue }
            if (edit != null && c.localName == "sqref") {
                // The areas of a rule in an extension; without them the rule is gone.
                val new = areas(c.text(), edit) ?: return null
                if (new != c.text()) { changed = true; children += XmlElement(c.name, c.attributes, listOf(XmlText(new))) } else children += c
                continue
            }
            val new = element(c, edit, formula)
            if (new !== c) changed = true
            if (new != null) children += new
        }
        if (!changed) return if (attributes === e.attributes) e else XmlElement(e.name, attributes, e.children)
        val left = children.count { it is XmlElement }
        if (left == 0 && e.elements.isNotEmpty()) return null
        if (attributes.containsKey("count")) change("count", left.toString())
        if (attributes.containsKey("manualBreakCount")) change("manualBreakCount", left.toString())
        return XmlElement(e.name, attributes, children)
    }

    private fun corner(edit: StructureEdit) = (if (edit.rows) CellRef(edit.at, 0) else CellRef(0, edit.at)).toString()
}
