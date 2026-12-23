package com.office.core.epub

import com.office.core.text.Alignment
import com.office.core.xml.HtmlParser
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlParser
import com.office.core.xml.XmlText
import com.office.core.zip.ZipOnDisk
import com.office.core.zip.ZipPackage
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

/** A run of text in a book that looks the same throughout. */
data class BookRun(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    /** 1 for text above the line, such as the number of a note, and -1 for text below it. */
    val script: Int = 0,
    /** Times the size of the book's normal text. */
    val size: Float = 1f,
    /** Where a tap leads: an address outside the book, or a file of the book with `#` and the place in it. */
    val link: String? = null,
)

data class BookCell(val runs: List<BookRun>, val span: Int = 1, val head: Boolean = false)

sealed class BookBlock {
    data class Heading(val level: Int, val runs: List<BookRun>, val align: Alignment = Alignment.START) : BookBlock()

    /**
     * A paragraph; [marker] is the bullet or number of a list item, [level] how many lists it is in, and [quote] marks a
     * block quotation.
     */
    data class Text(
        val runs: List<BookRun>,
        val marker: String? = null,
        val quote: Boolean = false,
        val pre: Boolean = false,
        val level: Int = 0,
        val align: Alignment = Alignment.START,
    ) : BookBlock()

    /** A picture: [path] is its entry in the book's package. */
    data class Image(val path: String, val alt: String) : BookBlock()

    data class Table(val rows: List<List<BookCell>>) : BookBlock()

    data object Rule : BookBlock()

    val plainText: String
        get() = when (this) {
            is Heading -> runs.joinToString("") { it.text }
            is Text -> runs.joinToString("") { it.text }
            is Image -> alt
            is Table -> rows.joinToString("\n") { r -> r.joinToString("\t") { c -> c.runs.joinToString("") { it.text } } }
            Rule -> ""
        }
}

/** One file of the reading order; [anchors] map element ids to the index of the block they start. */
data class BookChapter(val path: String, val title: String, val blocks: List<BookBlock>, val anchors: Map<String, Int>)

data class TocEntry(val title: String, val chapter: Int, val block: Int, val depth: Int)

/** The book's text is encrypted: it was sold for one shop's reader and cannot be read anywhere else. */
class ProtectedBookException : IllegalArgumentException("The book is protected")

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

    fun stream(path: String): InputStream? = runCatching { pkg.stream(path) }.getOrNull()

    val wordCount: Int by lazy { chapters.sumOf { c -> c.blocks.sumOf { b -> b.plainText.split(' ', '\n').count { it.isNotBlank() } } } }

    private val byPath: Map<String, Int> by lazy { HashMap<String, Int>().also { m -> chapters.forEachIndexed { i, c -> m.putIfAbsent(c.path, i) } } }

    /** The chapter and block that the [link] of a run leads to; null when it leads out of the book or nowhere. */
    fun target(link: String): Pair<Int, Int>? {
        val chapter = byPath[link.substringBefore('#')] ?: return null
        val c = chapters[chapter]
        return chapter to (c.anchors[link.substringAfter('#', "")] ?: 0).coerceIn(0, (c.blocks.size - 1).coerceAtLeast(0))
    }
}

object Epub {
    const val MIME = "application/epub+zip"

    fun isEpub(pkg: ZipPackage): Boolean =
        pkg.bytes("mimetype")?.toString(Charsets.US_ASCII)?.trim() == MIME || "META-INF/container.xml" in pkg

    fun read(bytes: ByteArray): Book = read(ZipPackage.read(ByteArrayInputStream(bytes)))

    /** Reads a book on the phone. Its pictures are read when they are shown, so the file must stay as it is until then. */
    fun read(file: File): Book {
        // A damaged file may still be read from its start on.
        val entries = runCatching { ZipOnDisk(file) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return read(file.readBytes())
        return read(ZipPackage(entries))
    }

    private class Item(val id: String, val path: String, val type: String, val properties: List<String>) {
        val isPage get() = type.contains("html") || path.substringAfterLast('.').lowercase() in setOf("html", "xhtml", "htm")
        val isPicture get() = type.startsWith("image/")
    }

    /** The package document: what the book is made of. */
    private class Opf(val pkg: ZipPackage) {
        val root: XmlElement
        val dir: String

        init {
            val named = runCatching { pkg.xml("META-INF/container.xml") }.getOrNull()?.descendants("rootfile")?.firstNotNullOfOrNull { it.attr("full-path") }?.removePrefix("/")
            val path = named?.takeIf { it in pkg } ?: pkg.entries.keys.firstOrNull { it.endsWith(".opf", ignoreCase = true) } ?: throw IllegalArgumentException("Not an EPUB")
            root = pkg.xml(path)!!
            dir = path.substringBeforeLast('/', "")
        }

        val metadata = root.child("metadata")
        val items = root.child("manifest")?.children("item").orEmpty().mapNotNull { e ->
            val href = e.attr("href") ?: return@mapNotNull null
            val path = ZipPackage.resolve(dir, decode(href.substringBefore('#')))
            Item(e.attr("id").orEmpty(), pkg.nameOf(path) ?: path, e.attr("media-type").orEmpty(), e.attr("properties").orEmpty().split(' '))
        }
        val byId = items.associateBy { it.id }

        /** The picture of the cover, wherever the book names it. */
        val cover: String? by lazy {
            items.firstOrNull { "cover-image" in it.properties }?.path
                ?: metadata?.descendants("meta")?.firstOrNull { it.attr("name") == "cover" }?.attr("content")?.let { c -> (byId[c] ?: items.firstOrNull { it.path.endsWith("/$c") })?.takeIf { it.isPicture }?.path }
                ?: root.child("guide")?.children("reference")?.firstOrNull { it.attr("type") == "cover" }?.attr("href")?.let { href ->
                    val path = ZipPackage.resolve(dir, decode(href.substringBefore('#')))
                    val item = items.firstOrNull { it.path.equals(path, ignoreCase = true) }
                    if (item?.isPicture == true) item.path else runCatching { HtmlBlocks(pkg).chapter(path) }.getOrNull()?.blocks?.firstNotNullOfOrNull { it as? BookBlock.Image }?.path
                }
                ?: items.firstOrNull { it.isPicture && (it.id.contains("cover", ignoreCase = true) || it.path.substringAfterLast('/').contains("cover", ignoreCase = true)) }?.path
        }
    }

    /** The cover picture of the book in [file], without reading its text. */
    fun cover(file: File): ByteArray? {
        val pkg = ZipPackage(ZipOnDisk(file))
        return Opf(pkg).cover?.let(pkg::bytes)
    }

    fun read(pkg: ZipPackage): Book {
        val opf = Opf(pkg)
        val title = opf.metadata?.descendants("title")?.firstOrNull()?.text()?.trim().orEmpty()
        val author = opf.metadata?.descendants("creator")?.map { it.text().trim() }?.filter { it.isNotEmpty() }?.distinct()?.joinToString(", ").orEmpty()
        val language = opf.metadata?.descendants("language")?.firstOrNull()?.text()?.trim().orEmpty()

        // Parts that are "not linear", often the notes, are part of the book as well: links lead there.
        val spine = opf.root.child("spine")
        val order = spine?.children("itemref").orEmpty().mapNotNull { opf.byId[it.attr("idref")] }.filter { it.isPage }.distinct()
            .ifEmpty { opf.items.filter { it.isPage && "nav" !in it.properties } }
        val locked = lockedParts(pkg)
        if (order.any { it.path in locked }) throw ProtectedBookException()

        val reader = HtmlBlocks(pkg)
        val chapters = usualSize(order.map { reader.chapter(it.path) })
        val index = HashMap<String, Int>()
        chapters.forEachIndexed { i, c -> index.putIfAbsent(c.path, i) }

        fun entry(href: String, base: String, title: String, depth: Int): TocEntry? {
            val path = ZipPackage.resolve(base, decode(href.substringBefore('#')))
            val chapter = index[pkg.nameOf(path) ?: path] ?: return null
            val c = chapters[chapter]
            val block = (c.anchors[decode(href.substringAfter('#', ""))] ?: 0).coerceIn(0, (c.blocks.size - 1).coerceAtLeast(0))
            return TocEntry(title.trim().replace(Regex("\\s+"), " "), chapter, block, depth)
        }

        // EPUB 3 navigation document, then the EPUB 2 NCX.
        var toc = emptyList<TocEntry>()
        opf.items.firstOrNull { "nav" in it.properties }?.let { nav ->
            val doc = pkg.bytes(nav.path)?.let(HtmlBlocks::parse) ?: return@let
            val navs = doc.descendants("nav")
            val tocNav = navs.firstOrNull { it.attributes.entries.any { (k, v) -> k.endsWith("type") && v.split(' ').contains("toc") } } ?: navs.firstOrNull()
            val out = ArrayList<TocEntry>()
            fun walk(ol: XmlElement, depth: Int) {
                for (li in ol.children("li")) {
                    val a = li.descendants("a").firstOrNull { it.attr("href") != null && li.child("ol")?.descendants("a")?.contains(it) != true }
                    a?.let { entry(it.attr("href")!!, nav.path.substringBeforeLast('/', ""), it.text(), depth) }?.let { out += it }
                    li.child("ol")?.let { walk(it, depth + 1) }
                }
            }
            tocNav?.descendants("ol")?.firstOrNull()?.let { walk(it, 0) }
            toc = out
        }
        if (toc.isEmpty()) {
            val ncxItem = spine?.attr("toc")?.let { opf.byId[it] } ?: opf.items.firstOrNull { it.type == "application/x-dtbncx+xml" || it.path.endsWith(".ncx", ignoreCase = true) }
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
        toc = toc.filter { it.title.isNotEmpty() }
        if (toc.isEmpty()) {
            toc = chapters.withIndex().filter { it.value.title.isNotEmpty() }.map { (i, c) -> TocEntry(c.title, i, 0, 0) }
        }
        // Files without a heading take their title from the contents; the one in their head is often the book's or a file name.
        val titled = chapters.mapIndexed { i, c ->
            if (c.blocks.any { it is BookBlock.Heading }) c else c.copy(title = toc.firstOrNull { it.chapter == i }?.title ?: c.title)
        }
        return Book(title.ifEmpty { titled.firstOrNull { it.title.isNotEmpty() }?.title.orEmpty() }, author, language, titled, toc, opf.cover, pkg)
    }

    /** The parts of the book that are encrypted; fonts that are only garbled do not count. */
    private fun lockedParts(pkg: ZipPackage): Set<String> {
        val doc = runCatching { pkg.xml("META-INF/encryption.xml") }.getOrNull() ?: return emptySet()
        return doc.descendants("EncryptedData")
            .filterNot { d -> d.child("EncryptionMethod")?.attr("Algorithm").orEmpty().let { it.startsWith("http://www.idpf.org/") || it.startsWith("http://ns.adobe.com/pdf/enc") } }
            .flatMap { it.descendants("CipherReference") }
            .mapNotNull { it.attr("URI") }
            .mapNotNullTo(HashSet()) { uri -> decode(uri).removePrefix("/").let { pkg.nameOf(it) ?: it } }
    }

    /** What most of the book is written in is its normal size, whatever its style sheet calls it. */
    private fun usualSize(chapters: List<BookChapter>): List<BookChapter> {
        val letters = HashMap<Float, Int>()
        for (c in chapters) for (b in c.blocks) if (b is BookBlock.Text) for (r in b.runs) letters.merge(r.size, r.text.length, Int::plus)
        val usual = letters.maxByOrNull { it.value }?.key ?: return chapters
        if (usual == 1f) return chapters
        return chapters.map { c ->
            c.copy(
                blocks = c.blocks.map { b ->
                    if (b is BookBlock.Text) b.copy(runs = b.runs.map { it.copy(size = (it.size / usual).coerceIn(HtmlBlocks.MIN_SIZE, HtmlBlocks.MAX_SIZE)) }) else b
                },
            )
        }
    }

    internal fun decode(href: String): String =
        if (href.contains('%')) runCatching { java.net.URLDecoder.decode(href.replace("+", "%2B"), "UTF-8") }.getOrDefault(href) else href
}

/** Turns the XHTML chapters of a book into reading blocks. */
internal class HtmlBlocks(private val pkg: ZipPackage) {

    private val sheets = HashMap<String, BookStyles>()

    private fun sheet(path: String): BookStyles {
        sheets[path]?.let { return it }
        // Style sheets that name each other end here.
        sheets[path] = BookStyles.NONE
        val css = pkg.bytes(path)?.let(HtmlParser::decode) ?: return BookStyles.NONE
        val dir = path.substringBeforeLast('/', "")
        val named = IMPORT.findAll(css).map { ZipPackage.resolve(dir, Epub.decode(it.groupValues[1])) }.fold(BookStyles.NONE) { all, p -> all + sheet(p) }
        return (named + BookStyles.parse(css)).also { sheets[path] = it }
    }

    fun chapter(path: String): BookChapter {
        val bytes = pkg.bytes(path) ?: return BookChapter(path, "", emptyList(), emptyMap())
        val dir = path.substringBeforeLast('/', "")
        val root = parse(bytes)
        val head = root.child("head")
        var styles = BookStyles.NONE
        for (e in head?.elements.orEmpty()) when (e.localName.lowercase()) {
            "link" -> if (e.attr("rel").orEmpty().contains("stylesheet", ignoreCase = true) && !e.attr("rel").orEmpty().contains("alternate", ignoreCase = true)) {
                e.attr("href")?.let { styles += sheet(ZipPackage.resolve(dir, Epub.decode(it.substringBefore('#')))) }
            }
            "style" -> styles += BookStyles.parse(e.text())
        }
        val builder = Builder(path, dir, styles)
        val body = root.child("body") ?: root
        builder.body(body)
        val title = builder.blocks.firstNotNullOfOrNull { b -> (b as? BookBlock.Heading)?.runs?.joinToString("") { it.text }?.replace('\n', ' ')?.trim() }
            ?: head?.child("title")?.text()?.trim().orEmpty()
        return BookChapter(path, title, builder.blocks, builder.anchors)
    }

    /** What an element inherits from the ones around it. */
    private data class Style(
        val bold: Boolean = false,
        val italic: Boolean = false,
        val code: Boolean = false,
        val underline: Boolean = false,
        val strike: Boolean = false,
        val upper: Boolean = false,
        val script: Int = 0,
        val size: Float = 1f,
        val link: String? = null,
        val pre: Boolean = false,
        val quote: Boolean = false,
        val level: Int = 0,
        val align: Alignment = Alignment.START,
        /** The kind of marker of the list the element is in. */
        val markers: String? = null,
    )

    private inner class Builder(private val path: String, private val dir: String, private val styles: BookStyles) {
        val blocks = ArrayList<BookBlock>()
        val anchors = HashMap<String, Int>()
        private val runs = ArrayList<BookRun>()
        private val parents = ArrayList<XmlElement>()
        private var marker: String? = null
        private var headingLevel = 0

        /** How the paragraph begun with looks as a whole. */
        private var paragraph = Style()

        fun body(e: XmlElement) {
            // The size of the whole text is up to the reader.
            val style = styled(e, Style()).copy(size = 1f)
            anchor(e, false)
            parents += e
            children(e, style)
            flush()
        }

        private fun styled(e: XmlElement, style: Style, look: BookLook = styles.of(e, parents)): Style = style.copy(
            bold = look.bold ?: style.bold,
            italic = look.italic ?: style.italic,
            underline = look.underline ?: style.underline,
            strike = look.strike ?: style.strike,
            upper = look.upper ?: style.upper,
            script = look.script?.takeIf { it != 0 } ?: style.script,
            size = look.size?.let { (if (look.rem) it else it * style.size).coerceIn(MIN_SIZE, MAX_SIZE) } ?: style.size,
            align = look.align ?: when (e.attr("align")?.lowercase()) { "center" -> Alignment.CENTER; "right" -> Alignment.END; "left", "justify" -> Alignment.START; else -> style.align },
            pre = look.pre ?: style.pre,
            markers = look.markers ?: style.markers,
        )

        private fun anchor(e: XmlElement, breaks: Boolean) {
            // An element that begins a paragraph of its own stands after what is still being gathered.
            val at = blocks.size + if (breaks && runs.any { it.text.isNotBlank() }) 1 else 0
            e.attr("id")?.let { anchors.putIfAbsent(it, at) }
            if (e.localName == "a") e.attr("name")?.let { anchors.putIfAbsent(it, at) }
        }

        fun walk(e: XmlElement, outer: Style) {
            val name = e.localName.lowercase()
            if (name in SKIP || e.attributes.containsKey("hidden")) return
            val heading = name.length == 2 && name[0] == 'h' && name[1] in '1'..'6'
            val breaks = heading || name in BLOCK || name in PIECES
            anchor(e, breaks)
            val type = e.attributes.entries.firstOrNull { it.key == "epub:type" }?.value.orEmpty().split(' ')
            // The number of the printed page.
            if ("pagebreak" in type || e.attr("role") == "doc-pagebreak") return
            val look = styles.of(e, parents)
            if (look.hidden == true) return
            var style = styled(e, outer, look)
            parents += e
            when {
                heading -> {
                    flush()
                    headingLevel = name[1] - '0'
                    // A heading has the size of its level.
                    children(e, style.copy(bold = look.bold ?: true, size = 1f))
                    flush()
                    headingLevel = 0
                }
                name == "br" -> add("\n", style)
                name == "hr" -> { flush(); blocks += BookBlock.Rule }
                name == "img" -> e.attr("src")?.let { image(it, e.attr("alt").orEmpty()) }
                name == "image" -> e.attributes.entries.firstOrNull { it.key.endsWith("href") }?.value?.let { image(it, "") }
                // Of a drawing only the pictures in it can be shown.
                name == "svg" -> for (i in e.descendants("image")) walk(i, style)
                name == "math" -> e.attr("alttext")?.takeIf { it.isNotBlank() }?.let { add(it, style.copy(code = true)) } ?: children(e, style)
                name == "li" -> {
                    flush()
                    marker = marker(style.markers, 0, outer.level)
                    children(e, style)
                    flush()
                    marker = null
                }
                name == "ul" || name == "ol" || name == "menu" || name == "dir" -> {
                    flush()
                    style = style.copy(level = outer.level + 1, markers = look.markers ?: if (name == "ol") kindOf(e.attr("type")) else "bullet")
                    var n = e.attr("start")?.toIntOrNull() ?: 1
                    for (child in e.elements) {
                        if (child.localName.lowercase() != "li") { walk(child, style); continue }
                        n = child.attr("value")?.toIntOrNull() ?: n
                        val item = styles.of(child, parents)
                        if (item.hidden == true || child.attributes.containsKey("hidden")) continue
                        flush()
                        anchor(child, true)
                        marker = marker(item.markers ?: style.markers, n++, style.level)
                        val inner = styled(child, style, item)
                        parents += child
                        children(child, inner)
                        parents.removeAt(parents.size - 1)
                        flush()
                        marker = null
                    }
                }
                name == "dd" -> { flush(); children(e, style.copy(level = style.level + 1)); flush() }
                name == "blockquote" -> { flush(); children(e, style.copy(quote = true)); flush() }
                name == "pre" -> { flush(); children(e, style.copy(pre = true, code = true)); flush() }
                name == "table" -> { flush(); table(e, style); flush() }
                name == "tr" -> { flush(); children(e, style); flush() }
                name == "center" -> { flush(); children(e, style.copy(align = look.align ?: Alignment.CENTER)); flush() }
                name in BLOCK -> { flush(); children(e, style); flush() }
                name == "b" || name == "strong" -> children(e, style.copy(bold = look.bold ?: true))
                name == "i" || name == "em" || name == "cite" || name == "dfn" || name == "var" -> children(e, style.copy(italic = look.italic ?: !outer.italic))
                name == "code" || name == "kbd" || name == "samp" || name == "tt" -> children(e, style.copy(code = true))
                name == "u" || name == "ins" -> children(e, style.copy(underline = look.underline ?: true))
                name == "s" || name == "strike" || name == "del" -> children(e, style.copy(strike = look.strike ?: true))
                name == "sup" -> children(e, style.copy(script = 1))
                name == "sub" -> children(e, style.copy(script = -1))
                name == "small" -> children(e, if (look.size != null) style else style.copy(size = (style.size * 0.83f).coerceAtLeast(MIN_SIZE)))
                name == "big" -> children(e, if (look.size != null) style else style.copy(size = (style.size * 1.2f).coerceAtMost(MAX_SIZE)))
                name == "a" -> children(e, style.copy(link = e.attr("href")?.let(::link) ?: style.link, script = if ("noteref" in type) 1 else style.script))
                name == "q" -> { add("“", style); children(e, style); add("”", style) }
                else -> children(e, style)
            }
            parents.removeAt(parents.size - 1)
        }

        private fun link(href: String): String? {
            val h = href.trim()
            return when {
                h.isEmpty() || h.startsWith("javascript:", ignoreCase = true) -> null
                h.startsWith("#") -> path + "#" + Epub.decode(h.drop(1))
                Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(h) -> h
                else -> {
                    val file = ZipPackage.resolve(dir, Epub.decode(h.substringBefore('#')))
                    (pkg.nameOf(file) ?: file) + if ('#' in h) "#" + Epub.decode(h.substringAfter('#')) else ""
                }
            }
        }

        /** Tables of words become tables; those that only arrange pictures or whole pages are read one cell after the other. */
        private fun table(e: XmlElement, style: Style) {
            e.descendants("caption").firstOrNull()?.let { flush(); children(it, style.copy(align = Alignment.CENTER, italic = true)); flush() }
            val rows = ArrayList<List<BookCell>>()
            var plain = e.descendants("table").isEmpty() && e.descendants("img").isEmpty() && e.descendants("image").isEmpty()
            if (plain) {
                val inside = ArrayList<Pair<String, Int>>()
                for (tr in e.descendants("tr")) {
                    val cells = tr.elements.filter { it.localName.lowercase().let { n -> n == "td" || n == "th" } }.map { cell ->
                        val th = cell.localName.lowercase() == "th"
                        val b = Builder(path, dir, styles)
                        b.parents += parents
                        b.parents += tr
                        val own = styled(cell, style.copy(bold = style.bold || th, align = Alignment.START))
                        b.parents += cell
                        b.anchor(cell, false)
                        b.children(cell, own.copy(level = 0, quote = false))
                        b.flush()
                        b.anchors.keys.forEach { inside += it to blocks.size }
                        val text = ArrayList<BookRun>()
                        for (block in b.blocks) {
                            if (text.isNotEmpty()) text += BookRun("\n")
                            when (block) {
                                is BookBlock.Text -> { block.marker?.let { text += BookRun("$it ") }; text += block.runs }
                                is BookBlock.Heading -> text += block.runs
                                else -> {}
                            }
                        }
                        BookCell(text, cell.attr("colspan")?.toIntOrNull()?.coerceIn(1, 50) ?: 1, th)
                    }
                    if (cells.any { c -> c.runs.any { it.text.isNotBlank() } }) rows += cells
                }
                plain = rows.any { r -> r.size > 1 } && rows.all { r -> r.all { c -> c.runs.sumOf { it.text.length } <= MAX_CELL } }
                if (plain) inside.forEach { (id, at) -> anchors.putIfAbsent(id, at) }
            }
            // Long tables come in pieces, so that the page need not lay out all of it at once.
            if (plain) rows.chunked(40).forEach { blocks += BookBlock.Table(it) } else for (child in e.elements) if (child.localName.lowercase() != "caption") walk(child, style)
        }

        private fun children(e: XmlElement, style: Style) {
            for (child in e.children) when (child) {
                is XmlElement -> walk(child, style)
                is XmlText -> text(child.text, style)
            }
        }

        private fun text(raw: String, style: Style) {
            if (style.pre) { add(raw, style); return }
            // Spaces and line ends in a row are one space, also across elements; between two East Asian letters a line end is nothing.
            val sb = StringBuilder(raw.length)
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c != ' ' && c != '\n' && c != '\t' && c != '\r' && c != '\u000C') { sb.append(c); i++; continue }
                var line = false
                while (i < raw.length && (raw[i] == ' ' || raw[i] == '\n' || raw[i] == '\t' || raw[i] == '\r' || raw[i] == '\u000C')) { if (raw[i] == '\n') line = true; i++ }
                if (line && sb.isNotEmpty() && i < raw.length && isWide(sb.last()) && isWide(raw[i])) continue
                val before = if (sb.isEmpty()) runs.lastOrNull()?.text?.lastOrNull() else sb.last()
                if (before != null && before != ' ' && before != '\n') sb.append(' ')
            }
            if (sb.isNotEmpty()) add(sb.toString(), style)
        }

        private fun isWide(c: Char) = c in '\u2E80'..'\u9FFF' || c in '\uF900'..'\uFAFF' || c in '\uFF00'..'\uFF60'

        private fun add(text: String, style: Style) {
            if (runs.none { it.text.isNotBlank() }) paragraph = style
            runs += BookRun(
                if (style.upper) text.uppercase() else text,
                style.bold, style.italic, style.code, style.underline, style.strike, style.script, style.size, style.link,
            )
        }

        private fun image(src: String, alt: String) {
            if (src.startsWith("data:") || src.contains("://")) return
            flush()
            val p = ZipPackage.resolve(dir, Epub.decode(src.substringBefore('#')))
            blocks += BookBlock.Image(pkg.nameOf(p) ?: p, alt.trim())
        }

        fun flush() {
            // Joins runs of the same style and trims the paragraph's ends.
            val merged = ArrayList<BookRun>()
            for (r in runs) {
                val last = merged.lastOrNull()
                if (last != null && last.copy(text = r.text) == r) merged[merged.size - 1] = last.copy(text = last.text + r.text)
                else merged += r
            }
            runs.clear()
            if (!paragraph.pre) {
                // No spaces around line breaks or at the ends.
                for (i in merged.indices) merged[i] = merged[i].copy(text = merged[i].text.replace(BREAK, "\n"))
                while (merged.isNotEmpty() && merged.first().text.isBlank()) merged.removeAt(0)
                while (merged.isNotEmpty() && merged.last().text.isBlank()) merged.removeAt(merged.size - 1)
                if (merged.isNotEmpty()) {
                    merged[0] = merged[0].copy(text = merged[0].text.trimStart())
                    merged[merged.size - 1] = merged.last().copy(text = merged.last().text.trimEnd())
                }
            } else {
                while (merged.isNotEmpty() && merged.last().text.isBlank()) merged.removeAt(merged.size - 1)
                if (merged.isNotEmpty()) {
                    merged[0] = merged[0].copy(text = merged[0].text.removePrefix("\n"))
                    merged[merged.size - 1] = merged.last().copy(text = merged.last().text.trimEnd('\n'))
                }
            }
            // An empty paragraph at the start of a list item leaves its marker to the next one.
            if (merged.isEmpty()) return
            blocks += if (headingLevel > 0) BookBlock.Heading(headingLevel, merged, paragraph.align)
            else BookBlock.Text(merged, marker, paragraph.quote, paragraph.pre, paragraph.level, paragraph.align)
            marker = null
            paragraph = Style()
        }
    }

    companion object {
        const val MIN_SIZE = 0.6f
        const val MAX_SIZE = 2.5f
        private const val MAX_CELL = 600
        private val BREAK = Regex(" ?\n ?")
        private val IMPORT = Regex("""@import\s+(?:url\()?\s*["']?([^"')\s;]+)""")

        private val BLOCK = setOf(
            "p", "div", "section", "article", "aside", "header", "footer", "main", "nav", "figure", "figcaption", "body",
            "dl", "dt", "tbody", "thead", "tfoot", "address", "hgroup", "details", "summary", "form", "fieldset", "caption", "td", "th",
        )

        /** Other elements that end the paragraph before them. */
        private val PIECES = setOf("li", "ul", "ol", "menu", "dir", "dd", "blockquote", "pre", "table", "tr", "center", "hr", "img", "image", "svg")
        private val SKIP = setOf("head", "script", "style", "title", "noscript", "rt", "rp", "audio", "video", "iframe", "template", "button", "select", "input", "textarea")

        /** Chapters that are not well-formed are read as browsers read them. */
        fun parse(bytes: ByteArray): XmlElement = runCatching { XmlParser.parse(bytes) }.getOrNull() ?: HtmlParser.parse(bytes)

        private fun kindOf(type: String?) = when (type) {
            "a" -> "lower-alpha"
            "A" -> "upper-alpha"
            "i" -> "lower-roman"
            "I" -> "upper-roman"
            else -> "decimal"
        }

        /** The marker of item [n] in a list of this [kind], [level] lists deep. */
        internal fun marker(kind: String?, n: Int, level: Int): String? = when (kind) {
            "none" -> null
            "decimal", "decimal-leading-zero" -> "$n."
            "lower-alpha", "lower-latin" -> letters(n) + "."
            "upper-alpha", "upper-latin" -> letters(n).uppercase() + "."
            "lower-roman" -> roman(n).lowercase() + "."
            "upper-roman" -> roman(n) + "."
            "circle" -> "◦"
            "square" -> "▪"
            "disc" -> "•"
            else -> when (level) { 0, 1 -> "•"; 2 -> "◦"; else -> "▪" }
        }

        private fun letters(n: Int): String {
            var left = n.coerceAtLeast(1)
            val sb = StringBuilder()
            while (left > 0) { left--; sb.insert(0, 'a' + left % 26); left /= 26 }
            return sb.toString()
        }

        private fun roman(n: Int): String {
            if (n !in 1..3999) return n.toString()
            var left = n
            val sb = StringBuilder()
            for ((v, s) in listOf(1000 to "M", 900 to "CM", 500 to "D", 400 to "CD", 100 to "C", 90 to "XC", 50 to "L", 40 to "XL", 10 to "X", 9 to "IX", 5 to "V", 4 to "IV", 1 to "I")) {
                while (left >= v) { sb.append(s); left -= v }
            }
            return sb.toString()
        }
    }
}
