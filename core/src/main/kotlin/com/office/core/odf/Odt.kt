package com.office.core.odf

import com.office.core.docx.DocxReader
import com.office.core.text.Alignment
import com.office.core.text.EMBED_CHAR
import com.office.core.text.Embed
import com.office.core.text.EmbedKind
import com.office.core.text.ListType
import com.office.core.text.Paragraph
import com.office.core.text.ParagraphStyle
import com.office.core.text.RichText
import com.office.core.text.TextDocument
import com.office.core.text.TextRun
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlNode
import com.office.core.xml.XmlText
import com.office.core.xml.XmlWriter
import com.office.core.xml.xmlEscape
import com.office.core.zip.ZipPackage
import java.io.OutputStream

/**
 * Reads an OpenDocument text file into a [TextDocument]. Like [DocxReader], content we do not edit
 * (tables, pictures, links, notes, fields) becomes an [Embed] holding its original XML, and each
 * paragraph remembers its original style so [OdtWriter] can keep the look of the document.
 */
object OdtReader {

    fun read(pkg: ZipPackage): TextDocument {
        val content = pkg.xml("content.xml") ?: throw IllegalArgumentException("Missing content.xml")
        return source(content, OdfStyles(pkg, content)).document
    }

    /** Where a paragraph comes from: its element, what stands around it in the text, the outermost first, and the marks just [before] it. */
    internal class Origin(val element: XmlElement, val around: List<XmlElement>, val before: List<XmlElement>)

    /** A text and the [origins] of its paragraphs, whose numbers their marks have; [behind] are the marks after the last one. */
    internal class Source(val document: TextDocument, val origins: List<Origin>, val behind: List<XmlElement>)

    internal fun source(content: XmlElement, styles: OdfStyles): Source {
        val ctx = Ctx(styles)
        for (el in content.child("body")?.child("text")?.elements.orEmpty()) block(el, ctx, null, emptyList())
        if (ctx.paragraphs.isEmpty()) ctx.paragraphs += Paragraph(emptyList())
        return Source(TextDocument(ctx.paragraphs, lossyImport = false, embeds = ctx.embeds), ctx.origins, ctx.marks)
    }

    private class Ctx(val styles: OdfStyles) {
        val paragraphs = ArrayList<Paragraph>()
        val origins = ArrayList<Origin>()

        /** Marks between paragraphs that wait for the next one. */
        val marks = ArrayList<XmlElement>()
        fun origin(el: XmlElement, around: List<XmlElement>): Int {
            origins += Origin(el, around, marks.toList())
            marks.clear()
            return origins.lastIndex
        }
        val embeds = LinkedHashMap<Int, Embed>()
        fun add(e: Embed): Int = (embeds.size + 1).also { embeds[it] = e }
        fun embedRun(e: Embed) = TextRun(EMBED_CHAR.toString(), embedId = add(e))
    }

    /** List context: the list style that applies and the list type it gives. */
    private class ListCtx(val styleName: String?, val type: ListType)

    private fun block(el: XmlElement, ctx: Ctx, list: ListCtx?, around: List<XmlElement>) {
        /** Something that stays as it is. */
        fun whole(e: Embed) {
            ctx.paragraphs += Paragraph(listOf(ctx.embedRun(e)), extraXml = OdtWriter.originalMarker(null, Alignment.START, ParagraphStyle.NORMAL, ctx.origin(el, around)))
        }
        when (el.localName) {
            "p", "h" -> ctx.paragraphs += paragraph(el, ctx, list, ctx.origin(el, around))
            "list" -> {
                val name = el.attr("text:style-name") ?: list?.styleName
                val type = name?.let { ctx.styles.numberedLists[it] }?.let { if (it) ListType.NUMBERED else ListType.BULLET } ?: list?.type ?: ListType.BULLET
                val inner = ListCtx(name, type)
                for (item in el.elements) {
                    if (item.localName != "list-item" && item.localName != "list-header") continue
                    for (c in item.elements) block(c, ctx, inner, around + el + item)
                }
            }
            "table" -> whole(tableEmbed(el))
            "soft-page-break", "section-source", "dde-source", in SETTINGS, in LAST -> {}
            in MARKS -> ctx.marks += el
            "section" -> el.elements.forEach { block(it, ctx, list, around + el) }
            else -> whole(Embed(EmbedKind.BLOCK, XmlWriter.write(el), block = true, label = el.text().trim().take(60)))
        }
    }

    fun tableRows(table: XmlElement): List<List<String>> {
        val rows = ArrayList<List<String>>()
        fun walk(e: XmlElement) {
            for (c in e.elements) {
                when (c.localName) {
                    "table-row" -> {
                        val cells = ArrayList<String>()
                        for (cell in c.elements) {
                            if (cell.localName != "table-cell" && cell.localName != "covered-table-cell") continue
                            val text = lines(cell).joinToString("\n").trim()
                            val repeat = (cell.attr("table:number-columns-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 64)
                            repeat(repeat) { cells += text }
                        }
                        val n = (c.attr("table:number-rows-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 1000)
                        repeat(n) { rows += cells.toList() }
                    }
                    "table-header-rows", "table-rows", "table-row-group" -> walk(c)
                }
            }
        }
        walk(table)
        return rows
    }

    /** What the paragraphs in [e] say, those of lists in it included. */
    private fun lines(e: XmlElement): List<String> = e.elements.flatMap { c ->
        when (c.localName) {
            "p", "h" -> listOf(words(c))
            "list", "list-item", "list-header", "section" -> lines(c)
            "table" -> tableRows(c).map { it.joinToString(" ") }
            else -> emptyList()
        }
    }

    private fun words(e: XmlElement): String = e.children.joinToString("") { n ->
        when (n) {
            is XmlText -> n.text.replace(SPACE, " ")
            is XmlElement -> when (n.localName) {
                "s" -> " ".repeat((n.attr("text:c")?.toIntOrNull() ?: 1).coerceIn(1, 500))
                "tab" -> "\t"
                "line-break" -> " "
                "annotation", "note", "frame" -> ""
                else -> words(n)
            }
        }
    }

    private val SPACE = Regex("[ \\t\\r\\n]+")

    private fun tableEmbed(table: XmlElement): Embed {
        val rows = tableRows(table)
        val cols = rows.maxOfOrNull { it.size } ?: 0
        return Embed(EmbedKind.TABLE, XmlWriter.write(table), block = true, label = "${rows.size}×$cols", tableRows = rows)
    }

    private fun paragraph(el: XmlElement, ctx: Ctx, list: ListCtx?, origin: Int): Paragraph {
        val styleName = el.attr("text:style-name")
        val chain = ctx.styles.chain(styleName)
        val resolved = ctx.styles.resolve(styleName)
        val outline = el.attr("text:outline-level")?.toIntOrNull()
        val style = when {
            chain.any { it == "Title" } -> ParagraphStyle.TITLE
            el.localName == "h" || outline != null -> when (outline ?: 1) {
                1 -> ParagraphStyle.HEADING1
                2 -> ParagraphStyle.HEADING2
                else -> ParagraphStyle.HEADING3
            }
            chain.any { it == "Quotations" || it == "Quote" } -> ParagraphStyle.QUOTE
            else -> ParagraphStyle.NORMAL
        }
        val alignment = resolved?.align ?: Alignment.START
        val runs = ArrayList<TextRun>()
        Spans(ctx, runs).collect(el, emptyList())
        return Paragraph(
            runs = runs,
            style = style,
            list = list?.type ?: ListType.NONE,
            alignment = alignment,
            extraXml = OdtWriter.originalMarker(styleName, alignment, style, origin),
            numXml = list?.styleName,
            numType = list?.type ?: ListType.NONE,
        ).normalized()
    }

    /** Takes the text of one paragraph apart. White space counts once, and not at all where a line begins. */
    private class Spans(private val ctx: Ctx, private val out: MutableList<TextRun>) {
        private var space = true

        /** [names] are the styles of the text around, the innermost last. */
        fun collect(container: XmlElement, names: List<String>) {
            val st = ctx.styles.spans(names)
            fun run(text: String) = TextRun(
                text, bold = st.bold == true, italic = st.italic == true, underline = st.underline == true, strike = st.strike == true,
                sizePt = st.sizePt, extraXml = names.joinToString(OdfStyles.INSIDE).ifEmpty { null },
            )
            fun put(e: Embed) { out += ctx.embedRun(e); if (e.label != DocxReader.MARKER_LABEL) space = false }
            for (n in container.children) when (n) {
                is XmlText -> {
                    val t = StringBuilder()
                    for (c in n.text) if (c == ' ' || c == '\t' || c == '\r' || c == '\n') { if (!space) t.append(' '); space = true } else { t.append(c); space = false }
                    if (t.isNotEmpty()) out += run(t.toString())
                }
                is XmlElement -> when (n.localName) {
                    "span" -> collect(n, n.attr("text:style-name")?.let { names + it } ?: names)
                    "s" -> { out += run(" ".repeat((n.attr("text:c")?.toIntOrNull() ?: 1).coerceIn(1, 500))); space = false }
                    "tab" -> { out += run("\t"); space = false }
                    "line-break" -> { out += run("\n"); space = true }
                    "soft-page-break" -> {}
                    "a" -> put(Embed(EmbedKind.LINK, XmlWriter.write(n), label = words(n)))
                    "frame" -> put(Embed(if (n.child("image") != null) EmbedKind.IMAGE else EmbedKind.OBJECT, XmlWriter.write(n), label = n.attr("draw:name").orEmpty()))
                    in MARKS -> { put(Embed(EmbedKind.FIELD, XmlWriter.write(n), label = DocxReader.MARKER_LABEL)); if (n.localName == "annotation") space = false }
                    "note" -> put(Embed(EmbedKind.FIELD, XmlWriter.write(n), label = n.child("note-citation")?.text().orEmpty().ifEmpty { "*" }))
                    else -> put(Embed(EmbedKind.FIELD, XmlWriter.write(n), label = words(n).take(40)))
                }
            }
        }
    }

    /** What stands in front of a text and what stands behind it, without being seen. */
    internal val SETTINGS = setOf(
        "forms", "tracked-changes", "variable-decls", "sequence-decls", "user-field-decls", "dde-connection-decls", "alphabetical-index-auto-mark-file", "calculation-settings", "content-validations", "label-ranges",
    )
    internal val LAST = setOf("named-expressions", "database-ranges", "data-pilot-tables", "consolidation", "dde-links")

    /** What is not seen in the text. */
    private val MARKS = setOf(
        "bookmark", "bookmark-start", "bookmark-end", "reference-mark", "reference-mark-start", "reference-mark-end", "alphabetical-index-mark", "alphabetical-index-mark-start",
        "alphabetical-index-mark-end", "toc-mark", "toc-mark-start", "toc-mark-end", "user-index-mark", "user-index-mark-start", "user-index-mark-end", "change-start", "change-end", "change",
        "annotation", "annotation-end",
    )
}

/** Writes a [TextDocument] as OpenDocument text, into the original package when there is one. */
object OdtWriter {

    private const val SEP = "\u0001"

    /** Remembers a paragraph's source style so an unchanged paragraph keeps it. */
    internal fun originalMarker(styleName: String?, alignment: Alignment, style: ParagraphStyle, origin: Int) =
        "odf$SEP${styleName.orEmpty()}$SEP${alignment.name}$SEP${style.name}$SEP$origin"

    private class Marker(val styleName: String?, val alignment: Alignment, val style: ParagraphStyle, val origin: Int)

    private fun marker(p: Paragraph): Marker? {
        val parts = p.extraXml?.split(SEP) ?: return null
        if (parts.size != 5 || parts[0] != "odf") return null
        return Marker(parts[1].ifEmpty { null }, Alignment.valueOf(parts[2]), ParagraphStyle.valueOf(parts[3]), parts[4].toInt())
    }

    fun write(doc: TextDocument, output: OutputStream, original: ZipPackage? = null) {
        val content = original?.xml("content.xml")
        val styles = OdfStyles(original, content)
        val gen = Generated(styles, content)
        val body = Body(doc, content?.let { OdtReader.source(it, styles) }, gen).write()

        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""")
        if (content != null) {
            sb.append('<').append(content.name)
            for ((k, v) in content.attributes) sb.append(' ').append(k).append("=\"").append(xmlEscape(v)).append('"')
            sb.append('>')
            var wroteAuto = false
            for (c in content.elements) {
                when (c.localName) {
                    "automatic-styles" -> {
                        sb.append('<').append(c.name).append('>')
                        c.children.forEach { XmlWriter.append(sb, it) }
                        sb.append(gen.styleXml())
                        sb.append("</").append(c.name).append('>')
                        wroteAuto = true
                    }
                    "body" -> {
                        if (!wroteAuto) sb.append("<office:automatic-styles>").append(gen.styleXml()).append("</office:automatic-styles>")
                        sb.append('<').append(c.name).append('>')
                        for (b in c.elements) {
                            if (b.localName != "text") { XmlWriter.append(sb, b); continue }
                            sb.append('<').append(b.name)
                            for ((k, v) in b.attributes) sb.append(' ').append(k).append("=\"").append(xmlEscape(v)).append('"')
                            sb.append('>')
                            b.elements.filter { it.localName in OdtReader.SETTINGS }.forEach { XmlWriter.append(sb, it) }
                            sb.append(body)
                            b.elements.filter { it.localName in OdtReader.LAST }.forEach { XmlWriter.append(sb, it) }
                            sb.append("</").append(b.name).append('>')
                        }
                        sb.append("</").append(c.name).append('>')
                    }
                    else -> XmlWriter.append(sb, c)
                }
            }
            sb.append("</").append(content.name).append('>')
        } else {
            sb.append("""<office:document-content ${Odf.ROOT_NS} office:version="1.3">""")
            sb.append("<office:automatic-styles>").append(gen.styleXml()).append("</office:automatic-styles>")
            sb.append("<office:body><office:text>").append(body).append("</office:text></office:body></office:document-content>")
        }

        val entries = if (original != null) {
            original.entries.map { (k, v) -> k to if (k == "content.xml") sb.toString().toByteArray(Charsets.UTF_8) else v }
        } else {
            listOf(
                "mimetype" to Odf.ODT_MIME,
                "META-INF/manifest.xml" to Odf.manifest(Odf.ODT_MIME),
                "content.xml" to sb.toString(),
                "styles.xml" to STYLES,
                "meta.xml" to Odf.meta(),
            ).map { (k, v) -> k to v.toByteArray(Charsets.UTF_8) }
        }
        ZipPackage.write(output, entries)
    }

    /** Writes the paragraphs into the lists and sections that they come from. Those that nobody has changed are written as they were. */
    private class Body(private val doc: TextDocument, private val source: OdtReader.Source?, private val gen: Generated) {
        /** Something open around the text; [key] says which one it is. */
        private class Open(val key: Any, val name: String)

        private val origins = source?.origins.orEmpty()
        private val before = source?.document
        /** The same paragraphs after they have been on the screen. */
        private val shown = before?.let { RichText.fromDocument(it).toDocument(embeds = it.embeds).paragraphs }.orEmpty()
        private val sb = StringBuilder()
        private val open = ArrayList<Open>()
        private val written = HashSet<Int>()
        private val opened = HashSet<Any>()
        /** Items of lists that were divided, with the part that the rest of them belongs to. */
        private val divided = HashMap<Any, Any>()

        private class Place(val mark: Marker?, val origin: OdtReader.Origin?)

        fun write(): String {
            val places = doc.paragraphs.map { p -> marker(p).let { m -> Place(m, m?.origin?.let(origins::getOrNull)) } }
            for ((i, p) in doc.paragraphs.withIndex()) {
                val (mark, origin) = places[i].let { it.mark to it.origin }
                val again = mark != null && origin != null && !written.add(mark.origin)
                enter(around(i, p, places, again))
                if (!again) origin?.before?.forEach { XmlWriter.append(sb, it) }
                val first = mark?.origin?.let { before?.paragraphs?.getOrNull(it) }
                if (origin != null && !again && first != null && same(p, first, mark.origin)) XmlWriter.append(sb, origin.element) else paragraph(p, mark, origin, again)
            }
            enter(emptyList())
            source?.behind?.forEach { XmlWriter.append(sb, it) }
            return pairs(sb.toString())
        }

        private fun same(p: Paragraph, first: Paragraph, number: Int): Boolean =
            (p == first || p == shown.getOrNull(number)) && p.runs.all { r -> r.embedId.let { it == null || doc.embeds[it]?.xml == before?.embeds?.get(it)?.xml } }

        // --- lists and sections -----------------------------------------------------------------------

        private fun sections(o: OdtReader.Origin) = o.around.filter { it.localName == "section" }

        private fun around(i: Int, p: Paragraph, places: List<Place>, again: Boolean): List<Any> {
            val origin = places[i].origin
            val block = p.runs.any { r -> r.embedId?.let { doc.embeds[it]?.block } == true }
            if (origin != null) {
                val first = before?.paragraphs?.getOrNull(places[i].mark!!.origin)
                if (first != null && first.list == p.list && (p.list == ListType.NONE || first.numXml == p.numXml)) {
                    // One that Enter has made is an item of its own.
                    val item = origin.around.lastOrNull()?.takeIf { again && (it.localName == "list-item" || it.localName == "list-header") }
                    if (item != null) divided[item] = Any()
                    return origin.around
                }
            }
            val outside = if (origin != null) sections(origin) else {
                val last = (i - 1 downTo 0).firstNotNullOfOrNull { places[it].origin }?.let(::sections).orEmpty()
                val next = (i + 1 until places.size).firstNotNullOfOrNull { places[it].origin }?.let(::sections).orEmpty()
                last.zip(next).takeWhile { (a, b) -> a === b }.map { it.first }
            }
            if (p.list == ListType.NONE || block) return outside
            val style = if (p.numXml != null && p.numType == p.list) p.numXml else if (p.list == ListType.NUMBERED) "IwListNumber" else "IwListBullet"
            return outside + "list $style" + Any()
        }

        private fun enter(chain: List<Any>) {
            val keys = chain.map { divided[it] ?: it }
            var same = 0
            while (same < keys.size && same < open.size && open[same].key == keys[same]) same++
            while (open.size > same) sb.append("</").append(open.removeAt(open.lastIndex).name).append('>')
            for (k in same until chain.size) {
                val e = chain[k]
                val key = keys[k]
                if (e is XmlElement) {
                    val second = key in opened
                    // The rest of a section that was divided stays in the text around it.
                    if (e.localName == "section" && second) { open += Open(key, ""); continue }
                    sb.append('<').append(e.name)
                    if (key === e) for ((n, v) in e.attributes) if (!second || n != "xml:id" && n != "text:id" && n != "text:start-value" && n != "text:continue-numbering") sb.append(' ').append(n).append("=\"").append(xmlEscape(v, attribute = true)).append('"')
                    if (second && e.localName == "list" && k == same && chain.take(k).none { it is XmlElement && it.localName == "list" }) sb.append(" text:continue-numbering=\"true\"")
                    sb.append('>')
                    if (key === e && !second) e.elements.filter { it.localName == "section-source" || it.localName == "dde-source" }.forEach { XmlWriter.append(sb, it) }
                    opened += key
                    open += Open(key, e.name)
                } else if (e is String) {
                    val style = e.removePrefix("list ")
                    gen.lists += style
                    sb.append("<text:list text:style-name=\"").append(xmlEscape(style, attribute = true)).append("\">")
                    open += Open(key, "text:list")
                } else {
                    sb.append("<text:list-item>")
                    open += Open(key, "text:list-item")
                }
            }
        }

        // --- paragraphs ---------------------------------------------------------------------------------

        private fun paragraph(p: Paragraph, m: Marker?, origin: OdtReader.Origin?, again: Boolean) {
            // Tables and other blocks stand outside of any paragraph, text beside them in paragraphs of its own.
            val runs = ArrayList<TextRun>()
            var blocks = 0
            for (r in p.runs) {
                val e = r.embedId?.let { doc.embeds[it] }
                if (e?.block != true) { runs += r; continue }
                if (runs.isNotEmpty()) line(p, runs, m, origin, again)
                runs.clear()
                sb.append(e.xml)
                blocks++
            }
            if (runs.isNotEmpty() || blocks == 0) line(p, runs, m, origin, again || blocks > 0)
        }

        private fun line(p: Paragraph, runs: List<TextRun>, m: Marker?, origin: OdtReader.Origin?, again: Boolean) {
            val sameStyle = m != null && m.style == p.style
            val base = when {
                sameStyle && m?.styleName != null -> m.styleName
                else -> styleFor(p.style) ?: m?.styleName?.takeIf { m.style == ParagraphStyle.NORMAL } ?: "Standard"
            }
            val styleName = if (sameStyle && m?.alignment == p.alignment || p.alignment == Alignment.START && !sameStyle) base else gen.paragraphStyle(base, p.alignment)
            val level = when (p.style) { ParagraphStyle.HEADING1 -> 1; ParagraphStyle.HEADING2 -> 2; ParagraphStyle.HEADING3 -> 3; else -> 0 }
            val from = origin?.element?.takeIf { sameStyle && (it.localName == "p" || it.localName == "h") }
            val tag = from?.name ?: if (level > 0) "text:h" else "text:p"
            sb.append('<').append(tag).append(" text:style-name=\"").append(xmlEscape(styleName, attribute = true)).append('"')
            // The original knows more, such as the exact level of a heading.
            if (from != null) for ((k, v) in from.attributes) {
                if (k == "text:style-name" || again && (k == "xml:id" || k == "text:id" || k == "text:start-value" || k == "text:restart-numbering")) continue
                sb.append(' ').append(k).append("=\"").append(xmlEscape(v, attribute = true)).append('"')
            } else if (level > 0) sb.append(" text:outline-level=\"$level\"")
            sb.append('>')
            var atStart = true
            for (r in runs) {
                val embed = r.embedId?.let { doc.embeds[it] }
                if (embed != null) {
                    sb.append(embed.xml)
                    if (embed.label != DocxReader.MARKER_LABEL) atStart = false
                    continue
                }
                if (r.text.isEmpty()) continue
                val names = r.extraXml?.split(OdfStyles.INSIDE)?.filter { it in gen.styles.styles }.orEmpty() + listOfNotNull(gen.textStyle(r, m?.styleName))
                for (n in names) sb.append("<text:span text:style-name=\"").append(xmlEscape(n, attribute = true)).append("\">")
                atStart = appendText(sb, r.text, atStart)
                repeat(names.size) { sb.append("</text:span>") }
            }
            sb.append("</").append(tag).append('>')
        }

        /** Takes the marks away whose other half was deleted together with the text around it. */
        private fun pairs(text: String): String {
            val lost = halves(text).ifEmpty { return text }
            // Some have never had one.
            val alone = source?.let { s -> halves(s.origins.joinToString("") { o -> o.before.joinToString("") { XmlWriter.write(it) } + XmlWriter.write(o.element) } + s.behind.joinToString("") { XmlWriter.write(it) }) }.orEmpty().map { it.value }.toSet()
            val out = StringBuilder(text)
            for (m in lost.asReversed()) if (m.value !in alone) out.delete(m.range.first, m.range.last + 1)
            return out.toString()
        }

        private fun halves(text: String): List<MatchResult> {
            val all = HALF.findAll(text).map { Triple(it, it.groupValues[1] to NAMED.find(it.value)?.groupValues?.get(1), it.groupValues[2] == "start") }.toList()
            val (starts, ends) = all.partition { it.third }.let { (s, e) -> s.map { it.second }.toSet() to e.map { it.second }.toSet() }
            return all.filter { it.second !in if (it.third) ends else starts }.map { it.first }
        }
    }

    private val HALF = Regex("""<text:(bookmark|reference-mark|change|toc-mark|user-index-mark|alphabetical-index-mark)-(start|end)\b[^>]*/>""")
    private val NAMED = Regex("""\stext:(?:name|change-id|id)="([^"]*)"""")

    /** Automatic styles created while writing: character formats, alignments and lists. */
    private class Generated(val styles: OdfStyles, content: XmlElement?) {
        val text = LinkedHashMap<String, String>()   // key → name
        val paragraph = LinkedHashMap<Pair<String, Alignment>, String>()
        val lists = LinkedHashSet<String>()
        private val automatic: Map<String, XmlElement> = content?.child("automatic-styles")?.elements.orEmpty().filter { it.attr("style:family") == "paragraph" }.associateBy { it.attr("style:name").orEmpty() }
        private val taken: Set<String> = content?.child("automatic-styles")?.elements?.mapNotNull { it.attr("style:name") }?.toSet().orEmpty()

        private fun fresh(prefix: String, n: Int): String {
            var i = n
            while ("$prefix$i" in taken) i++
            return "$prefix$i"
        }

        /** The style for what the text shows that the styles it has already do not say; [paragraph] is that around it. */
        fun textStyle(r: TextRun, paragraph: String?): String? {
            val has = styles.spans(r.extraXml?.split(OdfStyles.INSIDE).orEmpty())
            fun changed(now: Boolean, was: Boolean?) = if (now == (was == true)) null else now
            val size = if (r.sizePt == has.sizePt) null else r.sizePt ?: styles.resolve(paragraph)?.sizePt
            val key = listOf(changed(r.bold, has.bold), changed(r.italic, has.italic), changed(r.underline, has.underline), changed(r.strike, has.strike), size)
            if (key.all { it == null }) return null
            return text.getOrPut(key.joinToString("|")) { fresh("IwT", text.size + 1) }
        }

        fun paragraphStyle(base: String, align: Alignment): String =
            paragraph.getOrPut(base to align) { fresh("IwP", paragraph.size + 1) }

        fun styleXml(): String = buildString {
            for ((key, name) in text) {
                val (b, i, u, s, size) = key.split('|')
                append("""<style:style style:name="$name" style:family="text"><style:text-properties""")
                fun weight(kind: String, v: String) = append(""" fo:font-$kind="$v" style:font-$kind-asian="$v" style:font-$kind-complex="$v"""")
                if (b != "null") weight("weight", if (b == "true") "bold" else "normal")
                if (i != "null") weight("style", if (i == "true") "italic" else "normal")
                if (u == "true") append(""" style:text-underline-style="solid" style:text-underline-width="auto" style:text-underline-color="font-color"""") else if (u == "false") append(""" style:text-underline-style="none"""")
                if (s == "true") append(""" style:text-line-through-style="solid" style:text-line-through-type="single"""") else if (s == "false") append(""" style:text-line-through-style="none" style:text-line-through-type="none"""")
                if (size != "null") append(""" fo:font-size="${size}pt" style:font-size-asian="${size}pt" style:font-size-complex="${size}pt"""")
                append("/></style:style>")
            }
            for ((key, name) in paragraph) {
                val align = when (key.second) {
                    Alignment.START -> "start"
                    Alignment.CENTER -> "center"
                    Alignment.END -> "end"
                    Alignment.JUSTIFY -> "justify"
                }
                // An automatic style cannot be a parent: this one is a copy of it with another alignment.
                val own = automatic[key.first]
                if (own == null) append("""<style:style style:name="$name" style:family="paragraph" style:parent-style-name="${xmlEscape(key.first, attribute = true)}"><style:paragraph-properties fo:text-align="$align"/></style:style>""")
                else {
                    val with = own.child("paragraph-properties").let { p -> XmlElement("style:paragraph-properties", LinkedHashMap(p?.attributes.orEmpty()).also { it["fo:text-align"] = align; it.remove("fo:text-align-last") }, p?.children.orEmpty()) }
                    XmlWriter.append(this, XmlElement(own.name, LinkedHashMap(own.attributes).also { it["style:name"] = name }, listOf(with) + own.children.filter { it !is XmlElement || it.localName != "paragraph-properties" }))
                }
            }
            if ("IwListBullet" in lists && "IwListBullet" !in styles.numberedLists) {
                append("""<text:list-style style:name="IwListBullet"><text:list-level-style-bullet text:level="1" text:bullet-char="•"><style:list-level-properties text:list-level-position-and-space-mode="label-alignment"><style:list-level-label-alignment text:label-followed-by="listtab" text:list-tab-stop-position="0.5in" fo:text-indent="-0.25in" fo:margin-left="0.5in"/></style:list-level-properties></text:list-level-style-bullet></text:list-style>""")
            }
            if ("IwListNumber" in lists && "IwListNumber" !in styles.numberedLists) {
                append("""<text:list-style style:name="IwListNumber"><text:list-level-style-number text:level="1" style:num-suffix="." style:num-format="1"><style:list-level-properties text:list-level-position-and-space-mode="label-alignment"><style:list-level-label-alignment text:label-followed-by="listtab" text:list-tab-stop-position="0.5in" fo:text-indent="-0.25in" fo:margin-left="0.5in"/></style:list-level-properties></text:list-level-style-number></text:list-style>""")
            }
        }
    }

    private fun styleFor(style: ParagraphStyle): String? = when (style) {
        ParagraphStyle.TITLE -> "Title"
        ParagraphStyle.HEADING1 -> "Heading_20_1"
        ParagraphStyle.HEADING2 -> "Heading_20_2"
        ParagraphStyle.HEADING3 -> "Heading_20_3"
        ParagraphStyle.QUOTE -> "Quotations"
        ParagraphStyle.NORMAL -> null
    }

    /** Escapes text, writing runs of spaces and tabs the way ODF needs them. Returns whether a plain space would be lost behind it, as at the start of a line. */
    private fun appendText(sb: StringBuilder, text: String, atStart: Boolean): Boolean {
        var i = 0
        var lineStart = atStart
        while (i < text.length) {
            val c = text[i]
            when {
                c == '\t' -> { sb.append("<text:tab/>"); i++ }
                c == '\n' -> { sb.append("<text:line-break/>"); i++; lineStart = true; continue }
                c == ' ' -> {
                    var j = i
                    while (j < text.length && text[j] == ' ') j++
                    val n = j - i
                    if (lineStart || j == text.length) sb.append(if (n == 1) "<text:s/>" else """<text:s text:c="$n"/>""")
                    else {
                        sb.append(' ')
                        if (n > 1) sb.append(if (n == 2) "<text:s/>" else """<text:s text:c="${n - 1}"/>""")
                    }
                    i = j
                    lineStart = true
                    continue
                }
                c == EMBED_CHAR -> { i++; continue }
                else -> { sb.append(xmlEscape(c.toString())); i++ }
            }
            lineStart = false
        }
        return lineStart
    }

    private val STYLES = """<?xml version="1.0" encoding="UTF-8"?><office:document-styles ${Odf.ROOT_NS} office:version="1.3"><office:styles>""" +
        """<style:default-style style:family="paragraph"><style:paragraph-properties fo:margin-bottom="0.08in" fo:line-height="115%"/><style:text-properties style:font-name="Liberation Sans" fo:font-family="'Liberation Sans'" fo:font-size="11pt"/></style:default-style>""" +
        """<style:style style:name="Standard" style:family="paragraph" style:class="text"/>""" +
        """<style:style style:name="Heading" style:family="paragraph" style:parent-style-name="Standard" style:next-style-name="Standard" style:class="text"><style:paragraph-properties fo:margin-top="0.17in" fo:margin-bottom="0.08in" fo:keep-with-next="always"/><style:text-properties fo:font-weight="bold"/></style:style>""" +
        """<style:style style:name="Heading_20_1" style:display-name="Heading 1" style:family="paragraph" style:parent-style-name="Heading" style:default-outline-level="1" style:class="text"><style:text-properties fo:font-size="18pt"/></style:style>""" +
        """<style:style style:name="Heading_20_2" style:display-name="Heading 2" style:family="paragraph" style:parent-style-name="Heading" style:default-outline-level="2" style:class="text"><style:text-properties fo:font-size="15pt"/></style:style>""" +
        """<style:style style:name="Heading_20_3" style:display-name="Heading 3" style:family="paragraph" style:parent-style-name="Heading" style:default-outline-level="3" style:class="text"><style:text-properties fo:font-size="13pt"/></style:style>""" +
        """<style:style style:name="Title" style:family="paragraph" style:parent-style-name="Heading" style:class="chapter"><style:text-properties fo:font-size="26pt" fo:font-weight="normal"/></style:style>""" +
        """<style:style style:name="Quotations" style:family="paragraph" style:parent-style-name="Standard" style:class="html"><style:paragraph-properties fo:margin-left="0.4in" fo:margin-right="0.4in"/><style:text-properties fo:font-style="italic" fo:color="#595959"/></style:style>""" +
        """</office:styles><office:automatic-styles><style:page-layout style:name="pm1"><style:page-layout-properties fo:page-width="8.268in" fo:page-height="11.693in" fo:margin-top="1in" fo:margin-bottom="1in" fo:margin-left="1in" fo:margin-right="1in"/></style:page-layout></office:automatic-styles>""" +
        """<office:master-styles><style:master-page style:name="Standard" style:page-layout-name="pm1"/></office:master-styles></office:document-styles>"""
}
