package com.office.core.epub

import com.office.core.xml.XmlElement
import com.office.core.xml.XmlParser
import com.office.core.xml.XmlText
import com.office.core.zip.ZipPackage
import java.io.ByteArrayInputStream

/** A run of text in a book: plain, bold, italic or code. */
data class BookRun(val text: String, val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false)

sealed class BookBlock {
    data class Heading(val level: Int, val runs: List<BookRun>) : BookBlock()

    /** A paragraph; [marker] is the bullet or number of a list item, [quote] marks a block quotation. */
    data class Text(val runs: List<BookRun>, val marker: String? = null, val quote: Boolean = false, val pre: Boolean = false) : BookBlock()

    /** A picture: [path] is its entry in the book's package. */
    data class Image(val path: String, val alt: String) : BookBlock()

    data object Rule : BookBlock()

    val plainText: String
        get() = when (this) {
            is Heading -> runs.joinToString("") { it.text }
            is Text -> runs.joinToString("") { it.text }
            is Image -> alt
            Rule -> ""
        }
}

/** One file of the reading order; [anchors] map element ids to the index of the block they start. */
data class BookChapter(val path: String, val title: String, val blocks: List<BookBlock>, val anchors: Map<String, Int>)

data class TocEntry(val title: String, val chapter: Int, val block: Int, val depth: Int)

class Book(
    val title: String,
    val author: String,
    val language: String,
    val chapters: List<BookChapter>,
    val toc: List<TocEntry>,
    val coverPath: String?,
    private val pkg: ZipPackage,
) {
    fun resource(path: String): ByteArray? = pkg.bytes(path)

    val wordCount: Int by lazy { chapters.sumOf { c -> c.blocks.sumOf { b -> b.plainText.split(' ', '\n').count { it.isNotBlank() } } } }
}

object Epub {
    const val MIME = "application/epub+zip"

    fun isEpub(pkg: ZipPackage): Boolean =
        pkg.bytes("mimetype")?.toString(Charsets.US_ASCII)?.trim() == MIME || "META-INF/container.xml" in pkg

    fun read(bytes: ByteArray): Book = read(ZipPackage.read(ByteArrayInputStream(bytes)))

    fun read(pkg: ZipPackage): Book {
        val container = pkg.xml("META-INF/container.xml") ?: throw IllegalArgumentException("Not an EPUB")
        val opfPath = container.descendants("rootfile").firstOrNull()?.attr("full-path")?.removePrefix("/")
            ?: throw IllegalArgumentException("EPUB without a package document")
        val opf = pkg.xml(opfPath) ?: throw IllegalArgumentException("Missing $opfPath")
        val opfDir = opfPath.substringBeforeLast('/', "")

        val metadata = opf.child("metadata")
        val title = metadata?.child("title")?.text()?.trim().orEmpty()
        val author = metadata?.children("creator")?.joinToString(", ") { it.text().trim() }.orEmpty()
        val language = metadata?.child("language")?.text()?.trim().orEmpty()

        class Item(val id: String, val path: String, val type: String, val properties: String)
        val items = opf.child("manifest")?.children("item").orEmpty().mapNotNull { e ->
            val href = e.attr("href") ?: return@mapNotNull null
            Item(e.attr("id").orEmpty(), ZipPackage.resolve(opfDir, decode(href.substringBefore('#'))), e.attr("media-type").orEmpty(), e.attr("properties").orEmpty())
        }
        val byId = items.associateBy { it.id }
        val spine = opf.child("spine")
        val order = spine?.children("itemref").orEmpty()
            .filter { it.attr("linear") != "no" }
            .mapNotNull { byId[it.attr("idref")] }
            .filter { it.type.contains("html") || it.path.endsWith(".html") || it.path.endsWith(".xhtml") || it.path.endsWith(".htm") }

        val coverPath = items.firstOrNull { it.properties.split(' ').contains("cover-image") }?.path
            ?: metadata?.children("meta")?.firstOrNull { it.attr("name") == "cover" }?.attr("content")?.let { byId[it]?.path }

        val chapters = order.map { item -> HtmlBlocks.chapter(pkg, item.path) }
        val index = chapters.withIndex().associate { (i, c) -> c.path to i }

        fun entry(href: String, base: String, title: String, depth: Int): TocEntry? {
            val path = ZipPackage.resolve(base, decode(href.substringBefore('#')))
            val chapter = index[path] ?: return null
            val anchor = href.substringAfter('#', "")
            val block = if (anchor.isEmpty()) 0 else chapters[chapter].anchors[anchor] ?: 0
            return TocEntry(title.trim().replace(Regex("\\s+"), " "), chapter, block, depth)
        }

        // EPUB 3 navigation document, then the EPUB 2 NCX.
        var toc = emptyList<TocEntry>()
        items.firstOrNull { it.properties.split(' ').contains("nav") }?.let { nav ->
            val doc = runCatching { pkg.xml(nav.path) }.getOrNull() ?: return@let
            val navs = doc.descendants("nav")
            val tocNav = navs.firstOrNull { it.attributes.entries.any { (k, v) -> k.endsWith("type") && v.split(' ').contains("toc") } } ?: navs.firstOrNull()
            val out = ArrayList<TocEntry>()
            fun walk(ol: XmlElement, depth: Int) {
                for (li in ol.children("li")) {
                    val a = li.child("a") ?: li.child("span")
                    val href = a?.attr("href")
                    if (a != null && href != null) entry(href, nav.path.substringBeforeLast('/', ""), a.text(), depth)?.let { out += it }
                    li.child("ol")?.let { walk(it, depth + 1) }
                }
            }
            tocNav?.descendants("ol")?.firstOrNull()?.let { walk(it, 0) }
            toc = out
        }
        if (toc.isEmpty()) {
            val ncxItem = spine?.attr("toc")?.let { byId[it] } ?: items.firstOrNull { it.type == "application/x-dtbncx+xml" }
            val ncx = ncxItem?.let { runCatching { pkg.xml(it.path) }.getOrNull() }
            val out = ArrayList<TocEntry>()
            fun walk(parent: XmlElement, depth: Int) {
                for (p in parent.children("navPoint")) {
                    val label = p.child("navLabel")?.child("text")?.text().orEmpty()
                    p.child("content")?.attr("src")?.let { src -> entry(src, ncxItem!!.path.substringBeforeLast('/', ""), label, depth)?.let { out += it } }
                    walk(p, depth + 1)
                }
            }
            ncx?.child("navMap")?.let { walk(it, 0) }
            toc = out
        }
        if (toc.isEmpty()) {
            toc = chapters.withIndex().filter { it.value.title.isNotEmpty() }.map { (i, c) -> TocEntry(c.title, i, 0, 0) }
        }
        // Chapters take their table-of-contents title when the file has no heading.
        val titled = chapters.mapIndexed { i, c ->
            if (c.title.isNotEmpty()) c else c.copy(title = toc.firstOrNull { it.chapter == i }?.title.orEmpty())
        }
        return Book(title.ifEmpty { titled.firstOrNull { it.title.isNotEmpty() }?.title.orEmpty() }, author, language, titled, toc, coverPath, pkg)
    }

    private fun decode(href: String): String =
        if (href.contains('%')) runCatching { java.net.URLDecoder.decode(href.replace("+", "%2B"), "UTF-8") }.getOrDefault(href) else href
}

/** Turns an XHTML chapter into reading blocks. */
internal object HtmlBlocks {

    private val BLOCK = setOf(
        "p", "div", "section", "article", "aside", "header", "footer", "main", "nav", "figure", "figcaption", "body",
        "ul", "ol", "dl", "dt", "dd", "table", "tbody", "thead", "tfoot", "center", "address", "hgroup",
    )
    private val SKIP = setOf("head", "script", "style", "title", "noscript", "rt", "rp")

    fun chapter(pkg: ZipPackage, path: String): BookChapter {
        val bytes = pkg.bytes(path) ?: return BookChapter(path, "", emptyList(), emptyMap())
        val dir = path.substringBeforeLast('/', "")
        val root = runCatching { XmlParser.parse(bytes) }.getOrNull()
        val builder = Builder(dir)
        if (root != null) {
            val body = root.child("body") ?: root
            builder.walk(body, Style())
            builder.flush()
        } else {
            builder.fromTagSoup(String(bytes, Charsets.UTF_8))
        }
        val title = builder.blocks.firstNotNullOfOrNull { (it as? BookBlock.Heading)?.runs?.joinToString("") { r -> r.text }?.trim() }
            ?: root?.child("head")?.child("title")?.text()?.trim().orEmpty()
        return BookChapter(path, title, builder.blocks, builder.anchors)
    }

    private data class Style(
        val bold: Boolean = false,
        val italic: Boolean = false,
        val code: Boolean = false,
        val pre: Boolean = false,
        val quote: Boolean = false,
    )

    private class Builder(private val dir: String) {
        val blocks = ArrayList<BookBlock>()
        val anchors = HashMap<String, Int>()
        private val runs = ArrayList<BookRun>()
        private var marker: String? = null
        private var headingLevel = 0
        private var quote = false
        private var pre = false

        fun walk(e: XmlElement, style: Style) {
            val name = e.localName.lowercase()
            if (name in SKIP) return
            e.attr("id")?.let { anchors.putIfAbsent(it, blocks.size + if (runs.any { r -> r.text.isNotBlank() }) 1 else 0) }
            when {
                name.length == 2 && name[0] == 'h' && name[1] in '1'..'6' -> {
                    flush()
                    headingLevel = name[1] - '0'
                    children(e, style.copy(bold = true))
                    flush()
                }
                name == "br" -> runs += BookRun("\n", style.bold, style.italic, style.code)
                name == "hr" -> { flush(); blocks += BookBlock.Rule }
                name == "img" -> e.attr("src")?.let { image(it, e.attr("alt").orEmpty()) }
                name == "image" -> e.attributes.entries.firstOrNull { it.key.endsWith("href") }?.value?.let { image(it, "") }
                name == "li" -> {
                    flush()
                    marker = "•"
                    children(e, style)
                    flush()
                }
                name == "ol" -> {
                    flush()
                    var n = e.attr("start")?.toIntOrNull() ?: 1
                    for (child in e.children) {
                        if (child is XmlElement && child.localName.lowercase() == "li") {
                            flush()
                            marker = "${n++}."
                            children(child, style)
                            flush()
                        } else if (child is XmlElement) walk(child, style)
                    }
                }
                name == "blockquote" -> {
                    flush()
                    val was = quote
                    quote = true
                    children(e, style.copy(quote = true))
                    flush()
                    quote = was
                }
                name == "pre" -> {
                    flush()
                    pre = true
                    children(e, style.copy(pre = true, code = true))
                    flush()
                    pre = false
                }
                name == "tr" -> { flush(); cells(e, style); flush() }
                name in BLOCK -> { flush(); children(e, style); flush() }
                name == "b" || name == "strong" -> children(e, style.copy(bold = true))
                name == "i" || name == "em" || name == "cite" || name == "dfn" || name == "var" -> children(e, style.copy(italic = true))
                name == "code" || name == "kbd" || name == "samp" || name == "tt" -> children(e, style.copy(code = true))
                else -> children(e, style)
            }
        }

        private fun cells(tr: XmlElement, style: Style) {
            var first = true
            for (cell in tr.elements) {
                if (!first) runs += BookRun("  ·  ")
                first = false
                children(cell, if (cell.localName == "th") style.copy(bold = true) else style)
            }
        }

        private fun children(e: XmlElement, style: Style) {
            for (child in e.children) when (child) {
                is XmlElement -> walk(child, style)
                is XmlText -> text(child.text, style)
                else -> {}
            }
        }

        private fun text(raw: String, style: Style) {
            val t = if (style.pre) raw else raw.replace(Regex("[ \\t\\r\\n\\u000C]+"), " ")
            if (t.isEmpty()) return
            runs += BookRun(t, style.bold, style.italic, style.code)
        }

        private fun image(src: String, alt: String) {
            if (src.startsWith("data:") || src.contains("://")) return
            flush()
            blocks += BookBlock.Image(ZipPackage.resolve(dir, src.substringBefore('#')), alt)
        }

        fun flush() {
            // Joins runs of the same style and trims the paragraph's ends.
            val merged = ArrayList<BookRun>()
            for (r in runs) {
                val last = merged.lastOrNull()
                if (last != null && last.bold == r.bold && last.italic == r.italic && last.code == r.code) merged[merged.size - 1] = last.copy(text = last.text + r.text)
                else merged += r
            }
            runs.clear()
            if (!pre) {
                // No spaces around line breaks or at the ends.
                for (i in merged.indices) merged[i] = merged[i].copy(text = merged[i].text.replace(Regex(" ?\n ?"), "\n"))
                while (merged.isNotEmpty() && merged.first().text.isBlank()) merged.removeAt(0)
                while (merged.isNotEmpty() && merged.last().text.isBlank()) merged.removeAt(merged.size - 1)
                if (merged.isNotEmpty()) {
                    merged[0] = merged[0].copy(text = merged[0].text.trimStart())
                    merged[merged.size - 1] = merged.last().copy(text = merged.last().text.trimEnd())
                }
            } else {
                while (merged.isNotEmpty() && merged.last().text.isBlank()) merged.removeAt(merged.size - 1)
                if (merged.isNotEmpty()) merged[merged.size - 1] = merged.last().copy(text = merged.last().text.trimEnd('\n'))
            }
            if (merged.isNotEmpty()) {
                blocks += if (headingLevel > 0) BookBlock.Heading(headingLevel, merged)
                else BookBlock.Text(merged, marker, quote, pre)
            }
            headingLevel = 0
            marker = null
        }

        /** For chapters that are HTML but not well-formed XML: keeps the text, one paragraph per block tag. */
        fun fromTagSoup(html: String) {
            val body = html.substringAfter("<body", html).substringAfter('>')
            val text = body
                .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), "")
                .replace(Regex("(?i)<br\\s*/?>"), "\n")
                .replace(Regex("(?i)</(p|div|h[1-6]|li|blockquote|tr|section)>"), "\n\n")
                .replace(Regex("<[^>]+>"), "")
            for (para in XmlParser.unescape(text).split(Regex("\\n\\s*\\n"))) {
                val t = para.replace(Regex("[ \\t\\r\\u000C]+"), " ").trim()
                if (t.isNotEmpty()) blocks += BookBlock.Text(listOf(BookRun(t)))
            }
        }
    }
}
