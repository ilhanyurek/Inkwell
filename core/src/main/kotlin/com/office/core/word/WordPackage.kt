package com.office.core.word

import com.office.core.image.PictureKind
import com.office.core.xml.xmlEscape
import com.office.core.zip.ZipPackage
import java.util.IdentityHashMap

/** Puts the parts of a .docx file together that a reader of an older format has made. */
internal class WordPackage {
    /** One file in the package; [xml] is what stands inside its [root] element. */
    inner class Part internal constructor(val name: String, internal val root: String, internal val kind: String) {
        val xml = StringBuilder()
        internal val relations = StringBuilder()
        private var count = 0
        private val pictures = HashMap<String, String>()
        private val links = HashMap<String, String>()

        internal fun relate(kind: String, target: String, external: Boolean = false): String {
            val id = "rId${++count}"
            relations.append("<Relationship Id=\"$id\" Type=\"$RELATIONS/$kind\" Target=\"${xmlEscape(target, attribute = true)}\"${if (external) " TargetMode=\"External\"" else ""}/>")
            return id
        }

        /** The id under which this part knows the picture [image]. */
        fun picture(image: ByteArray): String = media(image).let { file -> pictures.getOrPut(file) { relate("image", "media/$file") } }

        fun link(address: String): String = links.getOrPut(address) { relate("hyperlink", address, external = true) }
    }

    private val parts = LinkedHashMap<String, Part>()
    private val names = IdentityHashMap<ByteArray, String>()
    private val media = LinkedHashMap<String, ByteArray>()
    val document = Part("document", "document", "document.main")
    private var ids = 0

    /** A number that nothing else in the package has. */
    fun id(): Int = ++ids

    private fun media(image: ByteArray): String = names.getOrPut(image) {
        media.entries.firstOrNull { it.value.contentEquals(image) }?.key ?: "image${media.size + 1}.${PictureKind.of(image).ending}".also { media[it] = image }
    }

    private fun part(name: String, root: String, kind: String = name) = parts.getOrPut(name) { Part(name, root, kind) }

    val styles: Part get() = part("styles", "styles")
    val numbering: Part get() = part("numbering", "numbering")
    val settings: Part get() = part("settings", "settings")
    val fonts: Part get() = part("fontTable", "fonts")
    val footnotes: Part get() = part("footnotes", "footnotes")
    val endnotes: Part get() = part("endnotes", "endnotes")
    val comments: Part get() = part("comments", "comments")

    /** A new header or, if not [top], a new footer, and the id that pages use for it. */
    fun margin(top: Boolean): Pair<Part, String> {
        val kind = if (top) "header" else "footer"
        val name = kind + (1 + parts.keys.count { it.startsWith(kind) })
        val part = Part(name, if (top) "hdr" else "ftr", kind)
        parts[name] = part
        return part to document.relate(kind, "$name.xml")
    }

    fun build(): ZipPackage {
        val entries = LinkedHashMap<String, ByteArray>()
        for (p in parts.values) if (p.kind != "header" && p.kind != "footer") document.relate(if (p.kind == "fontTable") "fontTable" else p.kind, "${p.name}.xml")
        val all = listOf(document) + parts.values
        entries["[Content_Types].xml"] = buildString {
            append(DECLARATION).append("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">")
            append("<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/>")
            for (k in media.values.map(PictureKind::of).distinct()) append("<Default Extension=\"${k.ending}\" ContentType=\"${k.type}\"/>")
            for (p in all) append("<Override PartName=\"/word/${p.name}.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.${p.kind}+xml\"/>")
            append("</Types>")
        }.toByteArray()
        entries["_rels/.rels"] = "$DECLARATION<Relationships xmlns=\"$PACKAGE\"><Relationship Id=\"rId1\" Type=\"$RELATIONS/officeDocument\" Target=\"word/document.xml\"/></Relationships>".toByteArray()
        for (p in all) {
            entries["word/${p.name}.xml"] = "$DECLARATION<w:${p.root}$NAMESPACES>${p.xml}</w:${p.root}>".toByteArray()
            if (p.relations.isNotEmpty()) entries["word/_rels/${p.name}.xml.rels"] = "$DECLARATION<Relationships xmlns=\"$PACKAGE\">${p.relations}</Relationships>".toByteArray()
        }
        for ((n, b) in media) entries["word/media/$n"] = b
        return ZipPackage(entries)
    }

    companion object {
        private const val DECLARATION = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
        private const val PACKAGE = "http://schemas.openxmlformats.org/package/2006/relationships"
        private const val RELATIONS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        private const val NAMESPACES = " xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"" +
            " xmlns:r=\"$RELATIONS\"" +
            " xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\"" +
            " xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\"" +
            " xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"" +
            " xmlns:mc=\"http://schemas.openxmlformats.org/markup-compatibility/2006\"" +
            " xmlns:wps=\"http://schemas.microsoft.com/office/word/2010/wordprocessingShape\"" +
            " xmlns:wpg=\"http://schemas.microsoft.com/office/word/2010/wordprocessingGroup\"" +
            " xmlns:v=\"urn:schemas-microsoft-com:vml\"" +
            " xmlns:o=\"urn:schemas-microsoft-com:office:office\"" +
            " xmlns:w10=\"urn:schemas-microsoft-com:office:word\""
    }
}
