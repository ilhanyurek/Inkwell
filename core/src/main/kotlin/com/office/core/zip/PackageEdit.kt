package com.office.core.zip

import com.office.core.xml.XmlElement
import com.office.core.xml.XmlParser
import com.office.core.xml.XmlWriter
import com.office.core.xml.withChildren
import java.io.OutputStream

/** A package while it is being changed: its parts, their relationships and content types stay in step. */
class PackageEdit(private val original: ZipPackage) {

    class Relation(val id: String, val type: String, val target: String, val external: Boolean)

    private val parts = LinkedHashMap(original.entries)
    private val relations = HashMap<String, MutableList<Relation>>()
    private val changedRelations = HashSet<String>()
    private var types: XmlElement = original.bytes(TYPES)?.let { runCatching { XmlParser.parse(it) }.getOrNull() }
        ?: XmlParser.parse("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/></Types>""")
    private var typesChanged = original.bytes(TYPES) == null

    val names: Set<String> get() = parts.keys

    operator fun contains(path: String) = path in parts
    fun bytes(path: String): ByteArray? = parts[path]
    fun text(path: String): String? = parts[path]?.let { String(it, Charsets.UTF_8).removePrefix("\uFEFF") }
    fun xml(path: String): XmlElement? = parts[path]?.let { XmlParser.parse(it) }

    operator fun set(path: String, bytes: ByteArray) { parts[path] = bytes }
    operator fun set(path: String, text: String) { parts[path] = text.toByteArray(Charsets.UTF_8) }

    /** Adds a part with its content type. */
    fun add(path: String, bytes: ByteArray, contentType: String) {
        parts[path] = bytes
        setContentType(path, contentType)
    }

    /** Removes a part with its relationships and content type. Relationships that point to it are the caller's business. */
    fun remove(path: String) {
        parts.remove(path)
        parts.remove(relsPath(path))
        relations.remove(path)
        changedRelations -= path
        val kept = types.children.filter { !(it is XmlElement && it.localName == "Override" && it.attr("PartName").equals("/$path", ignoreCase = true)) }
        if (kept.size != types.children.size) { types = types.withChildren(kept); typesChanged = true }
    }

    fun unusedName(before: String, after: String): String {
        var n = 1
        while (parts.keys.any { it.equals("$before$n$after", ignoreCase = true) }) n++
        return "$before$n$after"
    }

    // --- content types --------------------------------------------------------------------

    fun contentType(path: String): String? =
        types.children("Override").firstOrNull { it.attr("PartName").equals("/$path", ignoreCase = true) }?.attr("ContentType")
            ?: types.children("Default").firstOrNull { it.attr("Extension").equals(path.substringAfterLast('.'), ignoreCase = true) }?.attr("ContentType")

    fun setContentType(path: String, type: String) {
        if (contentType(path) == type) return
        val tag = types.name.substringBefore(':', "").let { if (it.isEmpty()) "" else "$it:" } + "Override"
        val kept = types.children.filter { !(it is XmlElement && it.localName == "Override" && it.attr("PartName").equals("/$path", ignoreCase = true)) }
        types = types.withChildren(kept + XmlElement(tag, linkedMapOf("PartName" to "/$path", "ContentType" to type), emptyList()))
        typesChanged = true
    }

    /** Adds a part whose type goes by its extension, as is usual for pictures. */
    fun addMedia(path: String, bytes: ByteArray, type: String) {
        val extension = path.substringAfterLast('.')
        if (types.children("Default").none { it.attr("Extension").equals(extension, ignoreCase = true) }) {
            val tag = types.name.substringBefore(':', "").let { if (it.isEmpty()) "" else "$it:" } + "Default"
            types = types.withChildren(listOf(XmlElement(tag, linkedMapOf("Extension" to extension, "ContentType" to type), emptyList())) + types.children)
            typesChanged = true
            parts[path] = bytes
        } else add(path, bytes, type)
    }

    // --- relationships ----------------------------------------------------------------------

    private fun relsPath(part: String): String {
        val dir = part.substringBeforeLast('/', "")
        return (if (dir.isEmpty()) "" else "$dir/") + "_rels/" + part.substringAfterLast('/') + ".rels"
    }

    private fun list(part: String): MutableList<Relation> = relations.getOrPut(part) {
        val root = parts[relsPath(part)]?.let { runCatching { XmlParser.parse(it) }.getOrNull() }
        root?.children("Relationship").orEmpty().mapNotNullTo(ArrayList()) { r ->
            Relation(r.attr("Id") ?: return@mapNotNullTo null, r.attr("Type").orEmpty(), r.attr("Target") ?: return@mapNotNullTo null, r.attr("TargetMode") == "External")
        }
    }

    fun relations(part: String): List<Relation> = list(part)

    /** The part that [relation] of [part] points to. */
    fun target(part: String, relation: Relation): String = ZipPackage.resolve(part.substringBeforeLast('/', ""), relation.target)

    /** Paths of the parts that [part] is related to by a type that ends with [type]. */
    fun targets(part: String, type: String): List<String> =
        relations(part).filter { !it.external && it.type.endsWith("/$type") }.map { target(part, it) }.filter { it in parts }

    fun relate(part: String, type: String, target: String, external: Boolean = false): String {
        val all = list(part)
        var n = all.size + 1
        while (all.any { it.id.equals("rId$n", ignoreCase = true) }) n++
        all += Relation("rId$n", type, target, external)
        changedRelations += part
        return "rId$n"
    }

    /** As [relate] with a relationship id that is given. */
    fun relateAs(part: String, relation: Relation) {
        list(part) += relation
        changedRelations += part
    }

    fun unrelate(part: String, which: (Relation) -> Boolean) {
        if (list(part).removeAll(which)) changedRelations += part
    }

    /** Drops the parts that could be reached before but no longer are, such as the drawings of a sheet that was removed. */
    fun prune() {
        val before = reachable { p -> original.relationships(p).values.filter { !it.external }.map { it.target } }
        val now = reachable { p -> relations(p).filter { !it.external }.map { target(p, it) } }
        for (path in before - now) if (path in parts) remove(path)
    }

    private fun reachable(next: (String) -> List<String>): Set<String> {
        val seen = HashSet<String>()
        val open = ArrayDeque(listOf(""))
        while (open.isNotEmpty()) for (t in runCatching { next(open.removeFirst()) }.getOrDefault(emptyList())) if (seen.add(t)) open += t
        return seen
    }

    // --- writing --------------------------------------------------------------------------------

    fun entries(): List<Pair<String, ByteArray>> {
        for (part in changedRelations) {
            val all = relations.getValue(part)
            if (all.isEmpty()) { parts.remove(relsPath(part)); continue }
            val items = all.map { r ->
                val a = linkedMapOf("Id" to r.id, "Type" to r.type, "Target" to r.target)
                if (r.external) a["TargetMode"] = "External"
                XmlElement("Relationship", a, emptyList())
            }
            val root = XmlElement("Relationships", mapOf("xmlns" to "http://schemas.openxmlformats.org/package/2006/relationships"), items)
            parts[relsPath(part)] = XmlWriter.write(root, declaration = true).toByteArray(Charsets.UTF_8)
        }
        changedRelations.clear()
        if (typesChanged) parts[TYPES] = XmlWriter.write(types, declaration = true).toByteArray(Charsets.UTF_8)
        return parts.map { it.key to it.value }
    }

    fun write(output: OutputStream) = ZipPackage.write(output, entries())

    /**
     * Makes the main part [path] say what a file with this [extension] has to be: Office refuses to open a `.xlsx` that
     * was a template or had macros before. Macros are dropped where the format does not allow them.
     */
    fun fit(path: String, extension: String?) {
        val type = MAIN_TYPES[extension?.lowercase()] ?: return
        val now = contentType(path) ?: return
        if (now == type || now !in MAIN_TYPES.values) return
        if (!type.contains("macroEnabled", ignoreCase = true)) {
            unrelate(path) { it.type.endsWith("/vbaProject") || it.type.endsWith("/attachedToolbars") }
            prune()
        } else if (!now.contains("macroEnabled", ignoreCase = true) && relations(path).none { it.type.endsWith("/vbaProject") }) {
            // Without macros the plain type is right for both.
            return
        }
        setContentType(path, type)
    }

    companion object {
        private const val TYPES = "[Content_Types].xml"
        private const val OOXML = "application/vnd.openxmlformats-officedocument"

        private val MAIN_TYPES = mapOf(
            "xlsx" to "$OOXML.spreadsheetml.sheet.main+xml",
            "xltx" to "$OOXML.spreadsheetml.template.main+xml",
            "xlsm" to "application/vnd.ms-excel.sheet.macroEnabled.main+xml",
            "xltm" to "application/vnd.ms-excel.template.macroEnabled.main+xml",
            "docx" to "$OOXML.wordprocessingml.document.main+xml",
            "dotx" to "$OOXML.wordprocessingml.template.main+xml",
            "docm" to "application/vnd.ms-word.document.macroEnabled.main+xml",
            "dotm" to "application/vnd.ms-word.template.macroEnabledTemplate.main+xml",
            "pptx" to "$OOXML.presentationml.presentation.main+xml",
            "potx" to "$OOXML.presentationml.template.main+xml",
            "ppsx" to "$OOXML.presentationml.slideshow.main+xml",
            "pptm" to "application/vnd.ms-powerpoint.presentation.macroEnabled.main+xml",
            "potm" to "application/vnd.ms-powerpoint.template.macroEnabled.main+xml",
            "ppsm" to "application/vnd.ms-powerpoint.slideshow.macroEnabled.main+xml",
        )
    }
}
