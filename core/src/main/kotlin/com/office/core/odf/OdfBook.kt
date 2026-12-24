package com.office.core.odf

import com.office.core.xml.XmlElement
import com.office.core.zip.ZipPackage

/**
 * The styles of an OpenDocument file as it has them, found by their family and name. The automatic ones belong either to
 * the content or to the masters, which may use the same names for different things. An object inside of a file has its own
 * in its [folder].
 */
internal class OdfBook(val pkg: ZipPackage, val folder: String = "") {
    val content: XmlElement = pkg.xml(folder + "content.xml") ?: throw IllegalArgumentException("Missing content.xml")
    val sheet: XmlElement? = runCatching { pkg.xml(folder + "styles.xml") }.getOrNull()

    private val common = shelf(sheet?.child("styles")) + shelf(content.child("styles"))
    private val inContent = shelf(content.child("automatic-styles"))
    private val onMasters = shelf(sheet?.child("automatic-styles"))
    private val plain = listOfNotNull(sheet?.child("styles"), content.child("styles")).flatMap { it.children("default-style") }.associateBy { it.attr("style:family").orEmpty() }
    private val fonts = listOfNotNull(sheet, content).flatMap { it.child("font-face-decls")?.children("font-face").orEmpty() }
        .associate { it.attr("style:name").orEmpty() to it.attr("svg:font-family") }
    private val made = HashMap<String, OdfLook>()

    private fun shelf(holder: XmlElement?): Map<String, XmlElement> = holder?.elements.orEmpty().mapNotNull { el ->
        // Tables take their styles from templates whose names LibreOffice writes in a place of its own.
        val name = el.attr("style:name") ?: el.attr("draw:name") ?: el.attr("table:name") ?: el.attr("text:style-name") ?: return@mapNotNull null
        (if (el.localName == "style") el.attr("style:family") else el.localName) + "/" + name to el
    }.toMap()

    /** Something with a name: a list, a gradient, a marker or whatever else [kind] says; for styles that is their family. */
    fun find(kind: String, name: String?, master: Boolean): XmlElement? {
        val key = "$kind/${name ?: return null}"
        return (if (master) onMasters[key] else inContent[key]) ?: common[key]
    }

    /** The style [name] and all it is based on, the nearest first. What counts for the whole family is not among them, that is [family]. */
    fun look(family: String, name: String?, master: Boolean): OdfLook {
        if (name.isNullOrEmpty()) return OdfLook.NONE
        return made.getOrPut("$master $family/$name") {
            val parts = ArrayList<XmlElement>()
            var next: XmlElement? = find(family, name, master)
            while (next != null && next !in parts) {
                parts += next
                next = find(family, next.attr("style:parent-style-name"), master)
            }
            OdfLook(parts)
        }
    }

    /** What the file says about everything of this kind. */
    fun family(family: String): OdfLook = made.getOrPut("family/$family") { OdfLook(listOfNotNull(plain[family])) }

    /** The name of the font that the file calls [name]. */
    fun font(name: String?): String? = name?.let { fonts[it] ?: it }?.split(',')?.get(0)?.trim()?.trim('\'', '"')?.ifEmpty { null }

    /** The file that a reference leads to; those of objects start in the folder of the object. */
    fun bytes(href: String?): ByteArray? {
        val path = href?.removePrefix("./")?.takeIf { it.isNotEmpty() && "://" !in it } ?: return null
        return pkg.bytes(folder + path) ?: pkg.bytes(path)
    }

    /** Where in the package that file lies. */
    fun path(href: String): String = (folder + href.removePrefix("./")).let { if (it in pkg) it else href.removePrefix("./") }
}

/** A style together with those it is based on, the nearest first. */
internal class OdfLook(val parts: List<XmlElement>) {
    private val known = HashMap<String, String?>()

    /** The first of them that says something about [name] in its [group] of properties. */
    fun get(group: String, name: String): String? = known.getOrPut("$group $name") { parts.firstNotNullOfOrNull { p -> p.children(group).firstNotNullOfOrNull { it.attributes[name] } } }

    fun graphic(name: String): String? = get("graphic-properties", name)

    /** What is said about one [side], such as "left", or about all four at once: the nearest style counts, whichever way it says it. */
    fun side(name: String, side: String, groups: List<String> = GRAPHIC): String? =
        parts.firstNotNullOfOrNull { p -> groups.firstNotNullOfOrNull { g -> p.child(g)?.let { it.attributes["$name-$side"] ?: it.attributes[name] } } }

    /** The first [name]d element that one of them has among the properties of this [group]. */
    fun child(group: String, name: String): XmlElement? = parts.firstNotNullOfOrNull { p -> p.children(group).firstNotNullOfOrNull { it.child(name) } }

    operator fun plus(other: OdfLook): OdfLook = if (other.parts.isEmpty()) this else if (parts.isEmpty()) other else OdfLook(parts + other.parts)

    companion object {
        val NONE = OdfLook(emptyList())
        private val GRAPHIC = listOf("graphic-properties")
    }
}
