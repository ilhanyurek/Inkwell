package com.office.core.text

import com.office.core.xml.XmlParser
import com.office.core.xml.XmlWriter

/** What becomes of the kept Word properties of a paragraph when it is split, joined with another one or cleared. */
internal object ParagraphXml {
    /** Belongs to the end of a paragraph: the section that ends there. */
    private val END = setOf("sectPr")

    /** Belongs to the start of a paragraph and is not wanted again in the ones that Enter makes from it. */
    private val START = setOf("pageBreakBefore", "sectPr", "outlineLvl")

    fun withoutEnd(xml: String?): String? = filter(xml, END) { it !in END }

    fun withoutStart(xml: String?): String? = filter(xml, START) { it !in START || it in END }

    fun forNext(xml: String?): String? = filter(xml, START) { it !in START }

    fun endOf(xml: String?): String? = if (xml == null || END.none { it in xml }) null else filter(xml, END) { it in END }

    fun without(xml: String?, name: String): String? = filter(xml, setOf(name)) { it != name }

    fun join(a: String?, b: String?): String? = (a.orEmpty() + b.orEmpty()).ifEmpty { null }

    private fun filter(xml: String?, names: Set<String>, keep: (String) -> Boolean): String? {
        if (xml == null || names.none { it in xml }) return xml
        val root = runCatching { XmlParser.parse("<x>$xml</x>") }.getOrNull() ?: return xml
        return root.elements.filter { keep(it.localName) }.joinToString("") { XmlWriter.write(it) }.ifEmpty { null }
    }
}
