package com.office.core.word

import com.office.core.xml.xmlEscape
import java.util.TreeMap

/**
 * Properties of a paragraph, of letters, a table or a page as a .docx file holds them. The readers of older formats
 * meet them in any order and some of them twice; in the file each has its place.
 */
internal class Props private constructor(private val order: Map<String, Int>) {
    private class Part(val name: String, val attributes: LinkedHashMap<String, String> = LinkedHashMap(), var content: String = "")

    private val parts = TreeMap<Int, Part>()

    private fun place(name: String) = requireNotNull(order[name]) { "$name has no place here" }

    /** Puts [name] in the place of what was there. */
    fun set(name: String, vararg attributes: Pair<String, Any?>) {
        parts[place(name)] = Part(name)
        add(name, *attributes)
    }

    /** Gives [name] some more attributes. */
    fun add(name: String, vararg attributes: Pair<String, Any?>) {
        val part = parts.getOrPut(place(name)) { Part(name) }
        for ((k, v) in attributes) if (v != null) part.attributes[k] = v.toString()
    }

    /** Something that is on or off. */
    fun switch(name: String, on: Boolean) = if (on) set(name) else set(name, "val" to 0)

    /** Gives [name] elements inside; without any it goes. */
    fun content(name: String, xml: String) {
        if (xml.isEmpty()) drop(name) else parts.getOrPut(place(name)) { Part(name) }.content = xml
    }

    fun drop(name: String) { parts.remove(place(name)) }

    /** Takes one attribute away. */
    fun drop(name: String, attribute: String) { parts[place(name)]?.attributes?.remove(attribute) }

    fun clear() = parts.clear()

    operator fun contains(name: String) = place(name) in parts

    operator fun get(name: String, attribute: String = "val"): String? = parts[place(name)]?.attributes?.get(attribute)

    /** All of [other] on top of these. */
    fun putAll(other: Props) { for ((k, p) in other.parts) parts[k] = Part(p.name, LinkedHashMap(p.attributes), p.content) }

    val isEmpty: Boolean get() = parts.isEmpty()

    /** The elements without anything around them. */
    fun inside(): String = buildString {
        for (p in parts.values) {
            append("<w:").append(p.name)
            for ((k, v) in p.attributes) append(if (':' in k) " " else " w:").append(k).append("=\"").append(xmlEscape(v, attribute = true)).append('"')
            if (p.content.isEmpty()) append("/>") else append('>').append(p.content).append("</w:").append(p.name).append('>')
        }
    }

    /** The elements in one with the name [around], or nothing. */
    fun within(around: String): String = if (isEmpty) "" else "<w:$around>${inside()}</w:$around>"

    companion object {
        private fun order(names: String) = names.trim().split(Regex("\\s+")).withIndex().associate { (i, n) -> n to i }

        private val LETTERS = order(
            """rStyle rFonts b bCs i iCs caps smallCaps strike dstrike outline shadow emboss imprint noProof snapToGrid vanish webHidden color
            spacing w kern position sz szCs highlight u effect bdr shd fitText vertAlign rtl cs em lang eastAsianLayout specVanish oMath""",
        )
        private val PARAGRAPH = order(
            """pStyle keepNext keepLines pageBreakBefore framePr widowControl numPr suppressLineNumbers pBdr shd tabs suppressAutoHyphens kinsoku
            wordWrap overflowPunct topLinePunct autoSpaceDE autoSpaceDN bidi adjustRightInd snapToGrid spacing ind contextualSpacing mirrorIndents
            suppressOverlap jc textDirection textAlignment textboxTightWrap outlineLvl divId cnfStyle rPr sectPr""",
        )
        private val TABLE = order(
            """tblStyle tblpPr tblOverlap bidiVisual tblStyleRowBandSize tblStyleColBandSize tblW jc tblCellSpacing tblInd tblBorders shd tblLayout
            tblCellMar tblLook""",
        )
        private val ROW = order("cnfStyle divId gridBefore gridAfter wBefore wAfter cantSplit trHeight tblHeader tblCellSpacing jc hidden ins del")
        private val CELL = order("cnfStyle tcW gridSpan hMerge vMerge tcBorders shd noWrap tcMar textDirection tcFitText vAlign hideMark")
        private val SECTION = order(
            """footnotePr endnotePr type pgSz pgMar paperSrc pgBorders lnNumType pgNumType cols formProt vAlign noEndnote titlePg textDirection
            bidi rtlGutter docGrid""",
        )
        /** The sides of a paragraph, a page, a table or a cell. */
        private val SIDES = order("top left bottom right insideH insideV tl2br tr2bl between bar")

        fun letters() = Props(LETTERS)
        fun paragraph() = Props(PARAGRAPH)
        fun table() = Props(TABLE)
        fun row() = Props(ROW)
        fun cell() = Props(CELL)
        fun section() = Props(SECTION)
        fun sides() = Props(SIDES)
    }
}
