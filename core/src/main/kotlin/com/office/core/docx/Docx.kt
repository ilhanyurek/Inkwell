package com.office.core.docx

import com.office.core.text.Alignment
import com.office.core.text.CharStyle
import com.office.core.text.Direction
import com.office.core.text.EMBED_CHAR
import com.office.core.text.Embed
import com.office.core.text.EmbedKind
import com.office.core.text.EmbedMedia
import com.office.core.text.ListType
import com.office.core.text.Paragraph
import com.office.core.text.ParagraphStyle
import com.office.core.text.ParagraphXml
import com.office.core.text.TextDocument
import com.office.core.text.TextRun
import com.office.core.text.Wrapper
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlParser
import com.office.core.xml.XmlWriter
import com.office.core.xml.xmlEscape
import com.office.core.zip.PackageEdit
import com.office.core.zip.ZipPackage
import java.io.InputStream
import java.io.OutputStream

/**
 * Reads WordprocessingML into a [TextDocument]. Everything we cannot edit (tables, images, links,
 * fields, equations…) becomes an [Embed] carrying its original XML, and unmodelled paragraph/run
 * properties are kept as raw XML, so [DocxWriter] can write the document back without losing them.
 */
object DocxReader {

    fun read(input: InputStream): TextDocument = read(ZipPackage.read(input))

    fun read(pkg: ZipPackage): TextDocument {
        val mainPath = mainPart(pkg)
        val document = pkg.xml(mainPath) ?: throw IllegalArgumentException("Missing $mainPath")
        val ctx = context(pkg)
        val body = document.child("body") ?: return TextDocument.empty()

        val paragraphs = ArrayList<Paragraph>()
        for (el in body.elements) readBodyElement(el, ctx, paragraphs)
        if (paragraphs.isEmpty()) paragraphs += Paragraph(emptyList())
        placeMarks(ctx, paragraphs)
        return TextDocument(paragraphs, lossyImport = false, embeds = ctx.embeds)
    }

    private fun context(pkg: ZipPackage?): Ctx {
        val numbering = pkg?.let { readNumbering(it) } ?: emptyMap()
        return Ctx(pkg?.let { readHeadingStyles(it) } ?: emptyMap(), numbering, pkg?.let { readListStyles(it, numbering) } ?: emptyMap())
    }

    /** Marks between the last paragraphs, which no further paragraph can take along, stay with the last one. */
    private fun placeMarks(ctx: Ctx, paragraphs: MutableList<Paragraph>) {
        if (ctx.marks.isEmpty() || paragraphs.isEmpty()) return
        paragraphs[paragraphs.size - 1] = paragraphs.last().let { it.copy(runs = it.runs + ctx.marks) }
        ctx.marks.clear()
    }

    private fun readBodyElement(el: XmlElement, ctx: Ctx, paragraphs: MutableList<Paragraph>) {
        if (el.localName in MARKS) {
            ctx.marks += embedRun(ctx, Embed(EmbedKind.FIELD, XmlWriter.write(el), label = MARKER_LABEL, wrapper = Wrapper.BLOCK_MARK))
            return
        }
        val before = paragraphs.size
        val marks = ArrayList(ctx.marks)
        ctx.marks.clear()
        readBlock(el, ctx, paragraphs)
        // A mark between two paragraphs goes along with the one behind it.
        if (marks.isNotEmpty()) {
            if (paragraphs.size > before) paragraphs[before] = paragraphs[before].let { it.copy(runs = marks + it.runs) } else ctx.marks.addAll(0, marks)
        }
    }

    private fun readBlock(el: XmlElement, ctx: Ctx, paragraphs: MutableList<Paragraph>) {
        when (el.localName) {
            "p" -> paragraphs += readParagraph(el, ctx)
            "sectPr" -> {} // copied from the original package on save
            "proofErr" -> {}
            "oMath", "oMathPara" -> paragraphs += Paragraph(listOf(embedRun(ctx, Embed(EmbedKind.EQUATION, XmlWriter.write(el), label = el.text()))))
            "tbl" -> paragraphs += blockParagraph(ctx, tableEmbed(el))
            // Content controls and similar wrappers: their content is shown and edited like any other,
            // and the wrapper is written back around it.
            "sdt", "customXml" -> {
                val content = if (el.localName == "sdt") el.child("sdtContent") else el
                val inner = content?.elements?.filter { it.localName != "customXmlPr" }.orEmpty()
                val before = paragraphs.size
                inner.forEach { readBodyElement(it, ctx, paragraphs) }
                if (paragraphs.size > before) placeMarks(ctx, paragraphs) else ctx.marks.clear()
                if (paragraphs.size == before) {
                    paragraphs += blockParagraph(ctx, Embed(EmbedKind.BLOCK, XmlWriter.write(el), block = true, label = el.text().trim().take(60)))
                    return
                }
                val (open, close) = wrapperParts(el)
                val first = paragraphs[before]
                paragraphs[before] = first.copy(runs = listOf(embedRun(ctx, Embed(EmbedKind.FIELD, open, label = MARKER_LABEL, wrapper = Wrapper.OPEN_BLOCK))) + first.runs)
                val last = paragraphs.last()
                paragraphs[paragraphs.size - 1] = last.copy(runs = last.runs + embedRun(ctx, Embed(EmbedKind.FIELD, close, label = MARKER_LABEL, wrapper = Wrapper.CLOSE_BLOCK)))
            }
            else -> paragraphs += blockParagraph(ctx, Embed(EmbedKind.BLOCK, XmlWriter.write(el), block = true, label = el.text().trim().take(60)))
        }
    }

    /** Opening markup (up to and including `sdtContent`) and closing markup of a wrapper element. */
    private fun wrapperParts(el: XmlElement): Pair<String, String> {
        val sb = StringBuilder()
        sb.append('<').append(el.name)
        for ((k, v) in el.attributes) sb.append(' ').append(k).append("=\"").append(xmlEscape(v, attribute = true)).append('"')
        sb.append('>')
        if (el.localName == "sdt") {
            el.elements.filter { it.localName != "sdtContent" }.forEach { XmlWriter.append(sb, it) }
            val content = el.child("sdtContent")
            sb.append('<').append(content?.name ?: el.name.replace("sdt", "sdtContent")).append('>')
            return sb.toString() to "</${content?.name ?: el.name.replace("sdt", "sdtContent")}></${el.name}>"
        }
        el.child("customXmlPr")?.let { XmlWriter.append(sb, it) }
        return sb.toString() to "</${el.name}>"
    }

    /**
     * Reads the paragraphs of a container outside the main text (a table cell, a header) into the same model,
     * with their own embeds. Used to draw those parts with their formatting.
     */
    fun readParagraphs(container: XmlElement, pkg: ZipPackage?): TextDocument {
        val ctx = context(pkg)
        val paragraphs = ArrayList<Paragraph>()
        for (el in container.elements) if (el.localName == "p" || el.localName == "sdt" || el.localName == "customXml") readBodyElement(el, ctx, paragraphs)
        placeMarks(ctx, paragraphs)
        return TextDocument(paragraphs, embeds = ctx.embeds)
    }

    /** Reads everything in a table cell, tables within it included, so that it can be changed and written back. */
    internal fun readCell(cell: XmlElement): TextDocument {
        val ctx = context(null)
        val paragraphs = ArrayList<Paragraph>()
        for (el in cell.elements) if (el.localName != "tcPr") readBodyElement(el, ctx, paragraphs)
        placeMarks(ctx, paragraphs)
        return TextDocument(paragraphs, embeds = ctx.embeds)
    }

    internal fun mainPart(pkg: ZipPackage): String =
        pkg.relationships("").values.firstOrNull { it.type.endsWith("/officeDocument") }?.target ?: "word/document.xml"

    /** The path of a part that belongs to the document, such as its "styles" or "numbering". */
    internal fun part(pkg: ZipPackage, type: String): String {
        val main = mainPart(pkg)
        pkg.relationships(main).values.firstOrNull { !it.external && it.type.endsWith("/$type") && it.target in pkg }?.let { return it.target }
        val dir = main.substringBeforeLast('/', "")
        return if (dir.isEmpty()) "$type.xml" else "$dir/$type.xml"
    }

    private class Ctx(
        val headingStyles: Map<String, ParagraphStyle>,
        val numbering: Map<String, ListType>,
        /** Styles that number their paragraphs by themselves. */
        val listStyles: Map<String, ListType>,
    ) {
        val embeds = LinkedHashMap<Int, Embed>()

        /** Marks between paragraphs that wait for the next paragraph. */
        val marks = ArrayList<TextRun>()
        var footnotes = 0
        var endnotes = 0
        fun add(e: Embed): Int {
            val id = embeds.size + 1
            embeds[id] = e
            return id
        }
    }

    private fun embedRun(ctx: Ctx, e: Embed) = TextRun(EMBED_CHAR.toString(), embedId = ctx.add(e))

    private fun blockParagraph(ctx: Ctx, e: Embed) = Paragraph(listOf(embedRun(ctx, e)))

    private fun tableEmbed(tbl: XmlElement): Embed = DocxTable.embed(tbl)

    private fun readParagraph(p: XmlElement, ctx: Ctx): Paragraph {
        val pPr = p.child("pPr")
        val styleId = pPr?.child("pStyle")?.attr("val")
        val mapped = styleId?.let { ctx.headingStyles[it] ?: headingFromId(it) }
        val style = mapped ?: ParagraphStyle.NORMAL
        // The source style id is always kept, so saving writes the document's own style back.
        val customStyle = styleId

        val numPr = pPr?.child("numPr")
        var list = ListType.NONE
        var numXml: String? = null
        if (numPr != null) {
            val numId = numPr.child("numId")?.attr("val")
            list = if (numId == null || numId == "0") ListType.NONE else ctx.numbering[numId] ?: ListType.BULLET
            numXml = XmlWriter.write(numPr)
        } else if (styleId != null && mapped == null) {
            // Numbering may come from the paragraph style; no explicit numPr is needed to keep it.
            ctx.listStyles[styleId]?.let { list = it; numXml = "" }
        }
        val alignment = when (pPr?.child("jc")?.attr("val")) {
            "center" -> Alignment.CENTER
            "right", "end" -> Alignment.END
            "both", "distribute" -> Alignment.JUSTIFY
            else -> Alignment.START
        }
        // "Left" that is spelled out stays as it is: the style may say something else.
        val extra = pPr?.elements?.filter { it.localName !in MODELED_PPR || it.localName == "jc" && alignment == Alignment.START }
            ?.joinToString("") { XmlWriter.write(it) }?.ifEmpty { null }

        val runs = ArrayList<TextRun>()
        collectRuns(p, ctx, runs)
        return Paragraph(runs, style, list, alignment, extra, customStyle, numXml, list).normalized()
    }

    private fun collectRuns(container: XmlElement, ctx: Ctx, out: MutableList<TextRun>) {
        for (el in container.elements) {
            when (el.localName) {
                "pPr" -> {}
                "r" -> readRuns(el, ctx, out)
                // Tracked changes stay tracked: new text is read like any other, taken out text is kept out of sight.
                "sdt", "smartTag", "customXml", "ins", "moveTo", "dir", "bdo" -> {
                    val content = if (el.localName == "sdt") el.child("sdtContent") else el
                    if (content == null || content.elements.none { it.localName in INLINE }) {
                        out += embedRun(ctx, Embed(EmbedKind.OBJECT, XmlWriter.write(el), label = el.text().take(60)))
                    } else {
                        val (open, close) = wrapperParts(el)
                        out += embedRun(ctx, Embed(EmbedKind.FIELD, open, label = MARKER_LABEL, wrapper = Wrapper.OPEN_INLINE))
                        val inner = if (el.localName == "sdt") content else XmlElement(el.name, emptyMap(), el.children.filter { it !is XmlElement || it.localName !in setOf("smartTagPr", "customXmlPr") })
                        collectRuns(inner, ctx, out)
                        out += embedRun(ctx, Embed(EmbedKind.FIELD, close, label = MARKER_LABEL, wrapper = Wrapper.CLOSE_INLINE))
                    }
                }
                "proofErr" -> {}
                "hyperlink" -> {
                    val label = shownText(el)
                    val picture = label.isBlank() && (el.descendants("drawing").isNotEmpty() || el.descendants("pict").isNotEmpty())
                    out += embedRun(ctx, Embed(if (picture) EmbedKind.IMAGE else EmbedKind.LINK, XmlWriter.write(el), label = label))
                }
                "fldSimple" -> out += embedRun(ctx, Embed(EmbedKind.FIELD, XmlWriter.write(el), label = shownText(el)))
                "oMath", "oMathPara" -> out += embedRun(ctx, Embed(EmbedKind.EQUATION, XmlWriter.write(el), label = el.text()))
                in MARKS, "del", "moveFrom" -> out += embedRun(ctx, Embed(EmbedKind.FIELD, XmlWriter.write(el), label = MARKER_LABEL))
                else -> out += embedRun(ctx, Embed(EmbedKind.OBJECT, XmlWriter.write(el), label = shownText(el).take(60)))
            }
        }
    }

    /** The text of an element as it is seen: no field codes, no text that was taken out. */
    private fun shownText(el: XmlElement): String {
        val sb = StringBuilder()
        fun walk(e: XmlElement) {
            when (e.localName) {
                "t" -> sb.append(words(e))
                "tab", "ptab" -> if (e.children.isEmpty()) sb.append('\t')
                "br", "cr" -> sb.append(' ')
                "instrText", "delText", "delInstrText", "rPr", "pPr", "del", "moveFrom", "Fallback" -> {}
                else -> e.elements.forEach(::walk)
            }
        }
        walk(el)
        return sb.toString()
    }

    /** Reads a run; one that holds text next to something else (a page break, a picture) is taken apart. */
    private fun readRuns(r: XmlElement, ctx: Ctx, out: MutableList<TextRun>) {
        if (isEditableRun(r)) { readRun(r)?.let { out += it }; return }
        val rPr = r.child("rPr")
        val content = r.elements.filter { it.localName != "rPr" }
        var from = 0
        while (from < content.size) {
            val text = isText(content[from])
            var to = from + 1
            while (to < content.size && isText(content[to]) == text) to++
            val piece = if (from == 0 && to == content.size) r else XmlElement(r.name, r.attributes, listOfNotNull(rPr) + content.subList(from, to))
            if (text) readRun(piece)?.let { out += it }
            else out += embedRun(ctx, Embed(runKind(piece), XmlWriter.write(piece), label = runLabel(piece, ctx)))
            from = to
        }
    }

    private fun runKind(r: XmlElement): EmbedKind = when {
        r.descendants("drawing").isNotEmpty() || r.descendants("pict").isNotEmpty() -> EmbedKind.IMAGE
        r.descendants("object").isNotEmpty() -> EmbedKind.OBJECT
        else -> EmbedKind.FIELD
    }

    /** What is shown in place of a run that is not text; [MARKER_LABEL] when there is nothing to see. */
    private fun runLabel(r: XmlElement, ctx: Ctx): String {
        val label = StringBuilder(shownText(r).ifBlank { "" })
        var hidden = label.isEmpty()
        for (c in r.elements) when (c.localName) {
            "fldChar" -> c.child("ffData")?.let(::formSign)?.let { label.append(it); hidden = false }
            "rPr", "instrText", "delInstrText", "delText", "commentReference", "annotationRef", "footnoteRef", "endnoteRef",
            "separator", "continuationSeparator", "lastRenderedPageBreak" -> {}
            "br" -> if (c.attr("type") == "page") hidden = false
            "footnoteReference" -> { label.append(superscript(++ctx.footnotes)); hidden = false }
            "endnoteReference" -> { label.append(DocxNumbering.format(++ctx.endnotes, "lowerRoman")); hidden = false }
            "sym" -> { label.append(Symbols.show(c.attr("font"), c.attr("char"))); hidden = false }
            else -> hidden = false
        }
        return if (hidden) MARKER_LABEL else label.toString()
    }

    /** What a box or a list in a form shows; null for one that is filled in with text. */
    internal fun formSign(ffData: XmlElement): String? {
        ffData.child("checkBox")?.let { box ->
            val state = box.child("checked") ?: box.child("default")
            return if (state != null && state.attr("val").let { it == null || it == "1" || it == "true" || it == "on" }) "\u2612" else "\u2610"
        }
        val list = ffData.child("ddList") ?: return null
        val chosen = (list.child("result") ?: list.child("default"))?.attr("val")?.toIntOrNull() ?: 0
        return list.children("listEntry").getOrNull(chosen)?.attr("val")?.ifEmpty { null } ?: "\u2002".repeat(5)
    }

    private fun superscript(n: Int) = n.toString().map { "\u2070\u00B9\u00B2\u00B3\u2074\u2075\u2076\u2077\u2078\u2079"[it - '0'] }.joinToString("")

    private fun isText(c: XmlElement): Boolean = when (c.localName) {
        "rPr", "t", "tab", "ptab", "noBreakHyphen", "softHyphen", "lastRenderedPageBreak" -> true
        "br", "cr" -> c.attr("type").let { it == null || it == "textWrapping" }
        else -> false
    }

    private fun isEditableRun(r: XmlElement): Boolean = r.elements.all(::isText)

    /** What a piece of text says. It may be written on several lines in the file, which is not seen in Word. */
    internal fun words(t: XmlElement): String = t.text().replace('\n', ' ').replace("\r", "")

    private fun readRun(r: XmlElement): TextRun? {
        val sb = StringBuilder()
        for (c in r.elements) {
            when (c.localName) {
                "t" -> sb.append(words(c))
                "tab", "ptab" -> sb.append('\t')
                "br", "cr" -> sb.append('\n')
                "noBreakHyphen" -> sb.append('‑')
                "softHyphen" -> sb.append('­')
            }
        }
        if (sb.isEmpty()) return null
        val style = styleOf(r.child("rPr"))
        return TextRun(sb.toString(), style.bold, style.italic, style.underline, style.strike, style.sizePt, null, style.extraXml)
    }

    /** The character style that [rPr] stands for. */
    internal fun styleOf(rPr: XmlElement?): CharStyle {
        fun flag(name: String): Boolean {
            val e = rPr?.child(name) ?: return false
            val v = e.attr("val") ?: return true
            return v != "0" && v != "false" && v != "off" && v != "none"
        }
        // Modelled properties are dropped from the raw part, except where the raw form says more than the
        // model can: a toggle switched off against the style, or an underline that is not a plain single line.
        val extra = rPr?.elements?.filter { e ->
            when (e.localName) {
                "b", "i", "strike" -> !flag(e.localName)
                "u" -> e.attr("val") != "single" || e.attributes.size > 1
                "sz" -> false
                else -> true
            }
        }?.joinToString("") { XmlWriter.write(it) }?.ifEmpty { null }
        return CharStyle(
            bold = flag("b"),
            italic = flag("i"),
            underline = rPr?.child("u")?.let { it.attr("val") != "none" } ?: false,
            strike = flag("strike"),
            sizePt = rPr?.child("sz")?.attr("val")?.toFloatOrNull()?.div(2f),
            extraXml = extra,
        )
    }

    internal fun headingFromId(id: String): ParagraphStyle? {
        val lower = id.lowercase().replace(" ", "")
        return when {
            lower == "title" -> ParagraphStyle.TITLE
            lower == "heading1" || lower == "baslik1" || lower == "başlık1" -> ParagraphStyle.HEADING1
            lower == "heading2" || lower == "baslik2" || lower == "başlık2" -> ParagraphStyle.HEADING2
            lower == "heading3" || lower == "baslik3" || lower == "başlık3" -> ParagraphStyle.HEADING3
            lower == "quote" -> ParagraphStyle.QUOTE
            else -> null
        }
    }

    /** Maps styleId → our style using the style's name and outline level (locale independent). */
    private fun readHeadingStyles(pkg: ZipPackage): Map<String, ParagraphStyle> {
        val root = pkg.xml(part(pkg, "styles")) ?: return emptyMap()
        val out = HashMap<String, ParagraphStyle>()
        for (s in root.children("style")) {
            if (s.attr("type") != "paragraph") continue
            val id = s.attr("styleId") ?: continue
            val name = s.child("name")?.attr("val")?.lowercase().orEmpty()
            val outline = s.path("pPr", "outlineLvl")?.attr("val")?.toIntOrNull()
            val style = when {
                name == "title" -> ParagraphStyle.TITLE
                name == "quote" -> ParagraphStyle.QUOTE
                name == "heading 1" || outline == 0 -> ParagraphStyle.HEADING1
                name == "heading 2" || outline == 1 -> ParagraphStyle.HEADING2
                name == "heading 3" || outline == 2 -> ParagraphStyle.HEADING3
                else -> headingFromId(id)
            }
            if (style != null) out[id] = style
        }
        return out
    }

    /** The paragraph styles that make their paragraphs list items, with the kind of list. */
    private fun readListStyles(pkg: ZipPackage, numbering: Map<String, ListType>): Map<String, ListType> {
        val root = pkg.xml(part(pkg, "styles")) ?: return emptyMap()
        val styles = root.children("style").filter { it.attr("type") == "paragraph" }.mapNotNull { s -> s.attr("styleId")?.let { it to s } }.toMap()
        val out = HashMap<String, ListType>()
        for (id in styles.keys) {
            var cur: String? = id
            val seen = HashSet<String>()
            while (cur != null && seen.add(cur)) {
                val s = styles[cur] ?: break
                val numId = s.path("pPr", "numPr", "numId")?.attr("val")
                if (numId != null) {
                    if (numId != "0") numbering[numId]?.let { out[id] = it }
                    break
                }
                cur = s.child("basedOn")?.attr("val")
            }
        }
        return out
    }

    /** numId → list type, using the level-0 number format of the referenced abstract numbering. */
    private fun readNumbering(pkg: ZipPackage): Map<String, ListType> {
        val root = pkg.xml(part(pkg, "numbering")) ?: return emptyMap()
        val abstractFormats = HashMap<String, ListType>()
        for (a in root.children("abstractNum")) {
            val id = a.attr("abstractNumId") ?: continue
            val lvl0 = a.children("lvl").firstOrNull { it.attr("ilvl") == "0" } ?: a.children("lvl").firstOrNull()
            val fmt = lvl0?.child("numFmt")?.attr("val")
            abstractFormats[id] = if (fmt == null || fmt == "bullet" || fmt == "none") ListType.BULLET else ListType.NUMBERED
        }
        for ((id, source) in DocxNumbering.linked(root)) abstractFormats[source]?.let { abstractFormats[id] = it }
        val out = HashMap<String, ListType>()
        for (n in root.children("num")) {
            val numId = n.attr("numId") ?: continue
            val abs = n.child("abstractNumId")?.attr("val") ?: continue
            out[numId] = abstractFormats[abs] ?: ListType.BULLET
        }
        return out
    }

    /** Label used for invisible markers (bookmarks, comment ranges); the editor hides these. */
    const val MARKER_LABEL = "\u0000marker"

    internal val MODELED_PPR = setOf("pStyle", "numPr", "jc")

    /** Marks without a size of their own; most come in pairs with the same id. */
    internal val MARKS = setOf(
        "bookmarkStart", "bookmarkEnd", "commentRangeStart", "commentRangeEnd", "permStart", "permEnd",
        "moveFromRangeStart", "moveFromRangeEnd", "moveToRangeStart", "moveToRangeEnd",
        "customXmlInsRangeStart", "customXmlInsRangeEnd", "customXmlDelRangeStart", "customXmlDelRangeEnd",
        "customXmlMoveFromRangeStart", "customXmlMoveFromRangeEnd", "customXmlMoveToRangeStart", "customXmlMoveToRangeEnd",
    )

    /** What makes a container of runs worth opening up. */
    private val INLINE = setOf("r", "hyperlink", "fldSimple", "ins", "del", "moveTo", "moveFrom", "sdt", "smartTag", "customXml", "dir", "bdo")
}

object DocxWriter {

    private const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val W_STRICT = "http://purl.oclc.org/ooxml/wordprocessingml/main"
    private const val R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val R_STRICT = "http://purl.oclc.org/ooxml/officeDocument/relationships"
    private const val STYLES_TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"
    private const val NUMBERING_TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml"

    /**
     * Writes [doc]. When [original] is the package the document was read from, every other part
     * (images, headers, styles, comments…) is kept and only the main document part is replaced.
     * [extension] is that of the file it goes to: a template or a document with macros needs another type.
     * A new document gets the [language] (`tr-TR`) and paper of the person who writes it.
     */
    fun write(doc: TextDocument, output: OutputStream, original: ZipPackage? = null, extension: String? = null, language: String? = null) {
        val main = original?.let { DocxReader.mainPart(it) }
        val root = main?.let { original.xml(it) }
        if (original == null || main == null || root == null) writeNew(doc, output, language) else writeInto(doc, output, original, main, root, extension)
    }

    /** What the paragraphs of one document are written with. */
    private class Context(
        val doc: TextDocument,
        val formatting: DocxFormatting,
        val bulletId: Int,
        /** The numbering of the paragraphs whose numbers come from this app: each list starts at one. */
        val numberIds: Map<Int, Int>,
        val strict: Boolean = false,
        /** A document made here says itself which paragraphs run from right to left. */
        val markDirection: Boolean = false,
    ) {
        val blockWrappers = balanced(doc.paragraphs.flatMap { p -> ordered(p.runs, doc) }, doc, Wrapper.OPEN_BLOCK, Wrapper.CLOSE_BLOCK)
        val dropped = strayMarks(doc)
    }

    private fun Paragraph.numberedHere() = list == ListType.NUMBERED && !(list == numType && numXml != null)

    /** The lists that were made here, as the id of the numbering per paragraph; [first] is the first free id. */
    private fun numberIds(doc: TextDocument, first: Int): Map<Int, Int> {
        val out = HashMap<Int, Int>()
        var id = first - 1
        doc.paragraphs.forEachIndexed { i, p ->
            if (!p.numberedHere()) return@forEachIndexed
            if (i == 0 || !doc.paragraphs[i - 1].numberedHere()) id++
            out[i] = id
        }
        return out
    }

    // --- new documents ---------------------------------------------------------------------

    /** Countries that write on Letter paper instead of A4. */
    private val LETTER = setOf("US", "CA", "MX", "PH", "CL", "CO", "VE", "CR", "GT", "PA", "NI", "SV", "HN", "DO", "PR", "BO")

    /** Paper of a new document in points. */
    fun paper(country: String?): Pair<Float, Float> = if (country?.uppercase() in LETTER) 612f to 792f else 595.3f to 841.9f

    private fun writeNew(doc: TextDocument, output: OutputStream, language: String?) {
        val body = StringBuilder()
        val numbers = numberIds(doc, 2)
        val ctx = Context(doc, DocxFormatting(null), 1, numbers, markDirection = true)
        doc.paragraphs.forEachIndexed { i, p -> appendParagraph(body, i, p, ctx) }
        val (w, h) = paper(language?.let { java.util.Locale.forLanguageTag(it).country })
        body.append("""<w:sectPr><w:pgSz w:w="${Math.round(w * 20)}" w:h="${Math.round(h * 20)}"/>""")
        body.append("""<w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440" w:header="708" w:footer="708" w:gutter="0"/></w:sectPr>""")
        val document = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:document xmlns:w="$W" xmlns:r="$R"><w:body>$body</w:body></w:document>"""
        val media = usedMedia(doc)
        val entries = listOf(
            "[Content_Types].xml" to withMediaTypes(CONTENT_TYPES, media),
            "_rels/.rels" to ROOT_RELS,
            "word/document.xml" to document,
            "word/styles.xml" to stylesXml(language),
            "word/numbering.xml" to numberingXml(1, 2, numbers.values.toSortedSet()),
            "word/_rels/document.xml.rels" to withMediaRels(DOCUMENT_RELS, media),
            "docProps/app.xml" to APP_PROPS,
        ).map { (k, v) -> k to v.toByteArray(Charsets.UTF_8) } + media.map { "word/media/${it.fileName}" to it.bytes }
        ZipPackage.write(output, entries)
    }

    // --- editing an existing package ----------------------------------------------------------

    private fun writeInto(doc: TextDocument, output: OutputStream, pkg: ZipPackage, mainPath: String, root: XmlElement, extension: String?) {
        val edit = PackageEdit(pkg)
        val strict = W_STRICT in root.attributes.values
        val rel = if (strict) R_STRICT else R

        val numbering = DocxReader.part(pkg, "numbering")
        val ours = doc.paragraphs.any { it.list != ListType.NONE && !(it.list == it.numType && it.numXml != null) }
        var bulletId = 1
        var numbers = emptyMap<Int, Int>()
        if (ours) {
            val present = edit.text(numbering)
            val used = present?.let { t -> Regex("""(?:abstractNumId|numId)="(\d+)"""").findAll(t).mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() } ?: 0
            bulletId = used + 1
            numbers = numberIds(doc, used + 2)
            val ids = numbers.values.toSortedSet()
            if (present != null) edit[numbering] = withOurNumbering(present, bulletId, bulletId + 1, ids)
            else {
                edit.add(numbering, numberingXml(bulletId, bulletId + 1, ids, if (strict) W_STRICT else W).toByteArray(Charsets.UTF_8), NUMBERING_TYPE)
                edit.relate(mainPath, "$rel/numbering", numbering.substringAfterLast('/'))
            }
        }
        val formatting = DocxFormatting(pkg)
        ensureStyles(edit, pkg, mainPath, doc, formatting, rel, if (strict) W_STRICT else W)
        addMedia(edit, mainPath, usedMedia(doc), rel)

        val ctx = Context(doc, formatting, bulletId, numbers, strict)
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""").append('\n')
        sb.append('<').append(root.name)
        // What is written here uses "w:", which files of other programs may not know.
        if ("xmlns:w" !in root.attributes) sb.append(" xmlns:w=\"").append(if (strict) W_STRICT else W).append('"')
        for ((k, v) in root.attributes) sb.append(' ').append(k).append("=\"").append(xmlEscape(v, attribute = true)).append('"')
        sb.append('>')
        for (c in root.elements) {
            if (c.localName != "body") { XmlWriter.append(sb, c); continue }
            sb.append('<').append(c.name).append('>')
            doc.paragraphs.forEachIndexed { i, p -> appendParagraph(sb, i, p, ctx) }
            c.child("sectPr")?.let { XmlWriter.append(sb, it) }
            sb.append("</").append(c.name).append('>')
        }
        sb.append("</").append(root.name).append('>')
        edit[mainPath] = sb.toString()
        edit.fit(mainPath, extension)
        edit.write(output)
    }

    private fun withOurNumbering(text: String, bullet: Int, decimal: Int, numbers: Collection<Int>): String {
        val root = XmlParser.parse(text)
        val p = root.name.substringBefore(':', "").let { if (it.isEmpty()) "" else "$it:" }
        // Schema order: all abstractNum elements come before num elements, and what else there is behind them.
        val firstNum = Regex("<${Regex.escape(p)}num[ >]").find(text)?.range?.first
        val abstracts = ourAbstractNums(p, bullet, decimal)
        val nums = ourNums(p, bullet, decimal, numbers)
        val close = text.lastIndexOf("</${root.name}>")
        if (close < 0) return text.replace(Regex("<${Regex.escape(root.name)}([^>]*)/>\\s*$"), Regex.escapeReplacement("<${root.name}") + "$1>" + Regex.escapeReplacement("$abstracts$nums</${root.name}>"))
        val tail = Regex("<${Regex.escape(p)}numIdMacAtCleanup[ />]").find(text)?.range?.first ?: close
        return if (firstNum != null) text.substring(0, firstNum) + abstracts + text.substring(firstNum, tail) + nums + text.substring(tail)
        else text.substring(0, tail) + abstracts + nums + text.substring(tail)
    }

    /** Pictures inserted in this session that are still in the document. */
    private fun usedMedia(doc: TextDocument): List<EmbedMedia> =
        doc.paragraphs.flatMap { p -> p.runs.mapNotNull { r -> r.embedId?.let { doc.embeds[it]?.media } } }.distinctBy { it.relId }

    private fun withMediaRels(rels: String, media: List<EmbedMedia>): String {
        if (media.isEmpty()) return rels
        val add = media.joinToString("") { """<Relationship Id="${it.relId}" Type="$R/image" Target="media/${it.fileName}"/>""" }
        return rels.replace("</Relationships>", "$add</Relationships>")
    }

    private fun withMediaTypes(ct: String, media: List<EmbedMedia>): String {
        var out = ct
        for (m in media) {
            val ext = m.fileName.substringAfterLast('.').lowercase()
            if (Regex("Extension=\"$ext\"", RegexOption.IGNORE_CASE).containsMatchIn(out)) continue
            // Defaults come before overrides.
            out = out.replaceFirst("<Override", """<Default Extension="$ext" ContentType="${m.contentType}"/><Override""")
        }
        return out
    }

    private fun addMedia(edit: PackageEdit, mainPath: String, media: List<EmbedMedia>, rel: String) {
        val dir = mainPath.substringBeforeLast('/', "")
        val existing = edit.relations(mainPath).map { it.id }.toSet()
        for (m in media) {
            val path = if (dir.isEmpty()) "media/${m.fileName}" else "$dir/media/${m.fileName}"
            if (m.relId !in existing) edit.relateAs(mainPath, PackageEdit.Relation(m.relId, "$rel/image", "media/${m.fileName}", false))
            edit.addMedia(path, m.bytes, m.contentType)
        }
    }

    /** Adds definitions for our heading/title/quote styles if the document uses them but lacks them. */
    private fun ensureStyles(edit: PackageEdit, pkg: ZipPackage, mainPath: String, doc: TextDocument, formatting: DocxFormatting, rel: String, ns: String) {
        // Only our own style definitions can be added; ids the document already uses are its own.
        val used = doc.paragraphs.mapNotNull { p -> formatting.styleIdOf(p.style, p.customStyleId)?.takeIf { it == DocxFormatting.builtinId(p.style) } }.toSet()
        if (used.isEmpty()) return
        val path = DocxReader.part(pkg, "styles")
        val text = edit.text(path)
        if (text == null) {
            // Without a part for styles the document has none at all.
            val xml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:styles xmlns:w="$ns">""" +
                """<w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/><w:qFormat/></w:style>""" +
                used.joinToString("") { styleDefinition(it) } + "</w:styles>"
            edit.add(path, xml.toByteArray(Charsets.UTF_8), STYLES_TYPE)
            edit.relate(mainPath, "$rel/styles", path.substringAfterLast('/'))
            return
        }
        val root = XmlParser.parse(text)
        val styles = root.children("style")
        val missing = used - styles.mapNotNull { it.attr("styleId") }.toSet()
        if (missing.isEmpty()) return
        val p = root.name.substringBefore(':', "").let { if (it.isEmpty()) "" else "$it:" }
        val normal = styles.firstOrNull { it.attr("type") == "paragraph" && it.attr("default").let { d -> d == "1" || d == "true" } }?.attr("styleId")
        val defs = missing.joinToString("") { styleDefinition(it, normal) }.let { if (p == "w:") it else it.replace(Regex("""(</?|\s)w:"""), "$1$p") }
        val close = text.lastIndexOf("</${root.name}>")
        if (close > 0) edit[path] = text.substring(0, close) + defs + text.substring(close)
    }

    // --- marks and wrappers -------------------------------------------------------------------

    private val NAME = Regex("""^</?(?:[\w.-]+:)?([\w.-]+)""")
    private val CLOSED = Regex("""</(?:[\w.-]+:)?([\w.-]+)>$""")

    /** Whether each opening half in [runs] has its closing one. If not, none is written, so that the file stays valid. */
    private fun balanced(runs: List<TextRun>, doc: TextDocument, open: Wrapper, close: Wrapper): Boolean {
        val names = ArrayDeque<String>()
        for (r in runs) {
            val e = r.embedId?.let { doc.embeds[it] } ?: continue
            when (e.wrapper) {
                open -> names += NAME.find(e.xml)?.groupValues?.get(1).orEmpty()
                close -> if (names.removeLastOrNull() != CLOSED.find(e.xml)?.groupValues?.get(1).orEmpty()) return false
                else -> {}
            }
        }
        return names.isEmpty()
    }

    private val MARK = Regex("""<(?:[\w.-]+:)?(${DocxReader.MARKS.joinToString("|") { Regex.escape(it) }})\b([^>]*)>""")
    private val ID = Regex("""(?:^|\s)(?:[\w.-]+:)?id\s*=\s*["']([^"']*)["']""")
    private val FIELD = Regex("""<(?:[\w.-]+:)?(?:fldChar\b[^>]*?fldCharType\s*=\s*["'](\w+)["']|(instrText|delInstrText)\b)""")

    /**
     * The marks that lost their other half when text between them was deleted: a bookmark that starts but does not end,
     * a field without an end (Word would take the rest of the text for its code).
     */
    private fun strayMarks(doc: TextDocument): Set<Int> {
        val embeds = doc.paragraphs.flatMap { p -> p.runs.mapNotNull { r -> r.embedId?.let { id -> doc.embeds[id]?.let { id to it } } } }
        val stray = HashSet<Int>()
        val seen = HashSet<Pair<String, String>>()
        val own = ArrayList<Triple<Int, String, String>>()
        val fields = ArrayDeque<MutableList<Int>>()
        for ((id, e) in embeds) {
            if (e.wrapper != null && e.wrapper != Wrapper.BLOCK_MARK) continue
            val hidden = sign(e)
            for (m in MARK.findAll(e.xml)) {
                val number = ID.find(m.groupValues[2])?.groupValues?.get(1) ?: continue
                seen += m.groupValues[1] to number
                if (hidden && NAME.find(e.xml)?.groupValues?.get(1) == m.groupValues[1]) own += Triple(id, m.groupValues[1], number)
            }
            for (m in FIELD.findAll(e.xml)) when (m.groupValues[1]) {
                "begin" -> fields.addLast(arrayListOf(id))
                "end" -> if (fields.removeLastOrNull() == null && hidden) stray += id
                else -> fields.lastOrNull()?.add(id) ?: if (hidden) stray += id else Unit
            }
        }
        for ((id, name, number) in own) {
            val other = if (name.endsWith("Start")) name.removeSuffix("Start") + "End" else name.removeSuffix("End") + "Start"
            if (other to number !in seen) stray += id
        }
        fields.forEach { open -> stray += open.filter { id -> doc.embeds[id]?.let(::sign) == true } }
        return stray
    }

    /** It means nothing without its other half; the beginning of a form field is one that is seen. */
    private fun sign(e: Embed) = e.label == DocxReader.MARKER_LABEL || "ffData" in e.xml

    /**
     * The runs of a paragraph with the halves of containers around paragraphs at its two ends. Text typed in front of
     * such an invisible half belongs to the paragraph like the rest of it.
     */
    private fun ordered(runs: List<TextRun>, doc: TextDocument): List<TextRun> {
        fun embed(r: TextRun) = r.embedId?.let { doc.embeds[it] }
        if (runs.none { embed(it)?.wrapper.let { w -> w == Wrapper.OPEN_BLOCK || w == Wrapper.CLOSE_BLOCK || w == Wrapper.BLOCK_MARK } }) return runs
        if (runs.any { embed(it)?.block == true }) return runs
        val text = runs.filter { embed(it)?.wrapper.let { w -> w == null || w == Wrapper.OPEN_INLINE || w == Wrapper.CLOSE_INLINE } }
        val front = ArrayList<TextRun>()
        val back = ArrayList<TextRun>()
        var started = false
        for (r in runs) when (embed(r)?.wrapper) {
            Wrapper.OPEN_BLOCK -> front += r
            Wrapper.CLOSE_BLOCK -> back += r
            // The marks behind the last paragraph stay behind it.
            Wrapper.BLOCK_MARK -> if (started && text.isNotEmpty() && r === runs.last { embed(it)?.wrapper != Wrapper.CLOSE_BLOCK }) back += r else front += r
            else -> started = true
        }
        // What the halves kept apart is one piece of text again.
        return front + Paragraph(text).normalized().runs + back
    }

    // --- paragraphs ------------------------------------------------------------------------------

    /** The markup of the paragraphs of a table cell. */
    internal fun paragraphs(doc: TextDocument): String {
        val ctx = Context(doc, PLAIN, 1, emptyMap())
        val sb = StringBuilder()
        doc.paragraphs.forEachIndexed { i, p -> appendParagraph(sb, i, p, ctx) }
        return sb.toString()
    }

    private val PLAIN by lazy { DocxFormatting(null) }

    private fun appendParagraph(sb: StringBuilder, index: Int, p: Paragraph, ctx: Context) {
        val doc = ctx.doc
        val runs = ordered(p.runs, doc)
        // Block embeds (tables…) are written in place; any text around them becomes its own paragraph.
        val pending = ArrayList<TextRun>()
        var wroteAny = false
        val section = ParagraphXml.endOf(p.extraXml) != null
        val pieces = runs.count { it.embedId?.let { id -> doc.embeds[id]?.block } == true }
        var piecesLeft = pieces
        fun flushParagraph(force: Boolean, last: Boolean = false) {
            // The end of a section is written once, behind everything that the paragraph holds.
            val endHere = section && last
            if (pending.isEmpty() && !force && !endHere) return
            val inlineOk = balanced(pending, doc, Wrapper.OPEN_INLINE, Wrapper.CLOSE_INLINE)
            sb.append("<w:p>")
            appendPPr(sb, index, if (section && !last && pieces > 0) p.copy(extraXml = ParagraphXml.withoutEnd(p.extraXml)) else p, ctx)
            for (r in pending) {
                val w = r.embedId?.let { doc.embeds[it]?.wrapper }
                if (w != null && !inlineOk) continue
                appendRun(sb, r, ctx)
            }
            sb.append("</w:p>")
            pending.clear()
            wroteAny = true
        }
        for (r in runs) {
            val embed = r.embedId?.let { doc.embeds[it] }
            when {
                // Content before the closing half belongs inside the wrapper.
                embed?.wrapper == Wrapper.CLOSE_BLOCK -> {
                    flushParagraph(force = !wroteAny, last = piecesLeft == 0 && !wroteAny)
                    if (ctx.blockWrappers) sb.append(embed.xml)
                }
                embed?.wrapper == Wrapper.OPEN_BLOCK -> { flushParagraph(force = false); if (ctx.blockWrappers) sb.append(embed.xml) }
                embed?.wrapper == Wrapper.BLOCK_MARK -> {
                    flushParagraph(force = false, last = pending.isNotEmpty() && piecesLeft == 0)
                    if (r.embedId !in ctx.dropped) sb.append(embed.xml)
                }
                embed != null && embed.block -> {
                    flushParagraph(force = false)
                    sb.append(embed.xml)
                    wroteAny = true
                    piecesLeft--
                }
                else -> pending += r
            }
        }
        val sectionDone = section && pending.isEmpty() && wroteAny && pieces == 0
        if (!sectionDone) flushParagraph(force = !wroteAny, last = true)
    }

    private fun appendPPr(sb: StringBuilder, index: Int, p: Paragraph, ctx: Context) {
        val parts = ArrayList<Pair<String, String>>()
        val styleId = ctx.formatting.styleIdOf(p.style, p.customStyleId)
        if (styleId != null) parts += "pStyle" to """<w:pStyle w:val="${xmlEscape(styleId, attribute = true)}"/>"""
        when {
            // Unchanged, which may also be that the numbers of the style are switched off.
            p.list == p.numType && p.numXml != null -> if (p.numXml.isNotEmpty()) parts += "numPr" to p.numXml
            p.list != ListType.NONE -> {
                val id = if (p.list == ListType.BULLET) ctx.bulletId else ctx.numberIds[index] ?: ctx.bulletId
                parts += "numPr" to """<w:numPr><w:ilvl w:val="0"/><w:numId w:val="$id"/></w:numPr>"""
            }
            p.numType != ListType.NONE && p.numXml != null ->
                // The list came from the style; switch it off explicitly.
                parts += "numPr" to """<w:numPr><w:ilvl w:val="0"/><w:numId w:val="0"/></w:numPr>"""
        }
        when (p.alignment) {
            Alignment.START -> null
            Alignment.CENTER -> "center"
            Alignment.END -> if (ctx.strict) "end" else "right"
            Alignment.JUSTIFY -> "both"
        }?.let { parts += "jc" to """<w:jc w:val="$it"/>""" }
        p.extraXml?.let { xml -> parts += splitFragments(xml).filter { it.first != "jc" || p.alignment == Alignment.START } }
        if (ctx.markDirection && Direction.isRtl(p.text) && parts.none { it.first == "bidi" }) parts += "bidi" to "<w:bidi/>"
        if (parts.isEmpty()) return
        sb.append("<w:pPr>")
        parts.sortedBy { PPR_ORDER.indexOf(it.first).let { i -> if (i < 0) PPR_ORDER.size else i } }.forEach { sb.append(it.second) }
        sb.append("</w:pPr>")
    }

    private fun appendRun(sb: StringBuilder, r: TextRun, ctx: Context) {
        r.embedId?.let { id ->
            if (id !in ctx.dropped) ctx.doc.embeds[id]?.let { sb.append(it.xml) }
            return
        }
        sb.append("<w:r>")
        val parts = ArrayList<Pair<String, String>>()
        if (r.bold) parts += "b" to "<w:b/>"
        if (r.italic) parts += "i" to "<w:i/>"
        if (r.strike) parts += "strike" to "<w:strike/>"
        if (r.underline) parts += "u" to """<w:u w:val="single"/>"""
        r.sizePt?.let { parts += "sz" to """<w:sz w:val="${(it * 2).toInt()}"/>""" }
        r.extraXml?.let { extra ->
            val wrapper = runCatching { XmlParser.parse("<x>$extra</x>") }.getOrNull()
            for (e in wrapper?.elements.orEmpty()) {
                val v = e.attr("val")
                val off = v == "0" || v == "false" || v == "off" || v == "none"
                when (e.localName) {
                    // A kept "off" toggle stays only while the property is still off.
                    "b" -> if (!r.bold && off) parts += "b" to XmlWriter.write(e)
                    "i" -> if (!r.italic && off) parts += "i" to XmlWriter.write(e)
                    "strike" -> if (!r.strike && off) parts += "strike" to XmlWriter.write(e)
                    // The original underline (kind, colour) replaces the plain one while it is still underlined.
                    "u" -> if (r.underline != off) {
                        parts.removeAll { it.first == "u" }
                        parts += "u" to XmlWriter.write(e)
                    }
                    "szCs" -> parts += "szCs" to (r.sizePt?.let { """<w:szCs w:val="${(it * 2).toInt()}"/>""" } ?: XmlWriter.write(e))
                    else -> parts += e.localName to XmlWriter.write(e)
                }
            }
        }
        // Arabic, Hebrew, Thai and the like have their own switches for bold, italic and the size.
        if (Direction.isComplex(r.text)) {
            fun add(name: String, xml: String) { if (parts.none { it.first == name }) parts += name to xml }
            if (r.bold) add("bCs", "<w:bCs/>")
            if (r.italic) add("iCs", "<w:iCs/>")
            r.sizePt?.let { add("szCs", """<w:szCs w:val="${(it * 2).toInt()}"/>""") }
            if (ctx.markDirection && Direction.isRtl(r.text)) add("rtl", "<w:rtl/>")
        }
        if (parts.isNotEmpty()) {
            sb.append("<w:rPr>")
            parts.sortedBy { RPR_ORDER.indexOf(it.first).let { i -> if (i < 0) RPR_ORDER.size else i } }.forEach { sb.append(it.second) }
            sb.append("</w:rPr>")
        }
        val buf = StringBuilder()
        fun flush() {
            if (buf.isNotEmpty()) {
                sb.append("""<w:t xml:space="preserve">""").append(xmlEscape(buf.toString())).append("</w:t>")
                buf.setLength(0)
            }
        }
        for (c in r.text) {
            when (c) {
                '\t' -> { flush(); sb.append("<w:tab/>") }
                '\n' -> { flush(); sb.append("<w:br/>") }
                EMBED_CHAR -> {}
                else -> buf.append(c)
            }
        }
        flush()
        sb.append("</w:r>")
    }

    /** Splits concatenated raw elements back into (localName, xml) pairs for schema-ordered output. */
    private fun splitFragments(xml: String): List<Pair<String, String>> {
        val wrapper = runCatching { XmlParser.parse("<x>$xml</x>") }.getOrNull() ?: return emptyList()
        return wrapper.elements.map { it.localName to XmlWriter.write(it) }
    }

    private val PPR_ORDER = listOf(
        "pStyle", "keepNext", "keepLines", "pageBreakBefore", "framePr", "widowControl", "numPr", "suppressLineNumbers",
        "pBdr", "shd", "tabs", "suppressAutoHyphens", "kinsoku", "wordWrap", "overflowPunct", "topLinePunct",
        "autoSpaceDE", "autoSpaceDN", "bidi", "adjustRightInd", "snapToGrid", "spacing", "ind", "contextualSpacing",
        "mirrorIndents", "suppressOverlap", "jc", "textDirection", "textAlignment", "textboxTightWrap", "outlineLvl",
        "divId", "cnfStyle", "rPr", "sectPr", "pPrChange",
    )

    private val RPR_ORDER = listOf(
        "rStyle", "rFonts", "b", "bCs", "i", "iCs", "caps", "smallCaps", "strike", "dstrike", "outline", "shadow",
        "emboss", "imprint", "noProof", "snapToGrid", "vanish", "webHidden", "color", "spacing", "w", "kern", "position",
        "sz", "szCs", "highlight", "u", "effect", "bdr", "shd", "fitText", "vertAlign", "rtl", "cs", "em", "lang",
        "eastAsianLayout", "specVanish", "oMath", "rPrChange",
    )

    // --- fixed parts -----------------------------------------------------------------------------

    /** Definition of one of our styles, based on the document's own [normal] style. */
    private fun styleDefinition(id: String, normal: String? = "Normal"): String {
        val xml = definition(id)
        if (normal == "Normal") return xml
        return if (normal == null) xml.replace(Regex("""<w:(basedOn|next) w:val="Normal"/>"""), "") else xml.replace("w:val=\"Normal\"", "w:val=\"${xmlEscape(normal, attribute = true)}\"")
    }

    private fun definition(id: String): String = when (id) {
        "Title" -> """<w:style w:type="paragraph" w:styleId="Title"><w:name w:val="Title"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:qFormat/><w:pPr><w:spacing w:after="160"/></w:pPr><w:rPr><w:sz w:val="52"/></w:rPr></w:style>"""
        "Heading1" -> heading("Heading1", "heading 1", 36, 0)
        "Heading2" -> heading("Heading2", "heading 2", 30, 1)
        "Heading3" -> heading("Heading3", "heading 3", 26, 2)
        "Quote" -> """<w:style w:type="paragraph" w:styleId="Quote"><w:name w:val="Quote"/><w:basedOn w:val="Normal"/><w:qFormat/><w:pPr><w:ind w:left="720"/></w:pPr><w:rPr><w:i/><w:color w:val="595959"/></w:rPr></w:style>"""
        else -> ""
    }

    private fun heading(id: String, name: String, size: Int, outline: Int) =
        """<w:style w:type="paragraph" w:styleId="$id"><w:name w:val="$name"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:qFormat/>""" +
            """<w:pPr><w:keepNext/><w:spacing w:before="240" w:after="80"/><w:outlineLvl w:val="$outline"/></w:pPr>""" +
            """<w:rPr><w:b/><w:sz w:val="$size"/></w:rPr></w:style>"""

    private fun stylesXml(language: String?): String =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:styles xmlns:w="$W">""" +
            """<w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:cs="Calibri" w:eastAsia="Calibri"/><w:sz w:val="22"/><w:szCs w:val="22"/>${language?.let { """<w:lang w:val="${xmlEscape(it, attribute = true)}"/>""" }.orEmpty()}</w:rPr></w:rPrDefault>""" +
            """<w:pPrDefault><w:pPr><w:spacing w:after="120" w:line="276" w:lineRule="auto"/></w:pPr></w:pPrDefault></w:docDefaults>""" +
            """<w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/><w:qFormat/></w:style>""" +
            listOf("Title", "Heading1", "Heading2", "Heading3", "Quote").joinToString("") { styleDefinition(it) } +
            "</w:styles>"

    private fun ourAbstractNums(p: String, bulletId: Int, decimalId: Int): String =
        """<${p}abstractNum ${p}abstractNumId="$bulletId"><${p}multiLevelType ${p}val="hybridMultilevel"/><${p}lvl ${p}ilvl="0"><${p}start ${p}val="1"/><${p}numFmt ${p}val="bullet"/><${p}lvlText ${p}val="•"/><${p}lvlJc ${p}val="left"/><${p}pPr><${p}ind ${p}left="720" ${p}hanging="360"/></${p}pPr></${p}lvl></${p}abstractNum>""" +
            """<${p}abstractNum ${p}abstractNumId="$decimalId"><${p}multiLevelType ${p}val="hybridMultilevel"/><${p}lvl ${p}ilvl="0"><${p}start ${p}val="1"/><${p}numFmt ${p}val="decimal"/><${p}lvlText ${p}val="%1."/><${p}lvlJc ${p}val="left"/><${p}pPr><${p}ind ${p}left="720" ${p}hanging="360"/></${p}pPr></${p}lvl></${p}abstractNum>"""

    /** The bullets, and the numbers of each list: they all begin at one again. */
    private fun ourNums(p: String, bulletId: Int, decimalId: Int, numbers: Collection<Int>): String =
        """<${p}num ${p}numId="$bulletId"><${p}abstractNumId ${p}val="$bulletId"/></${p}num>""" + numbers.joinToString("") {
            """<${p}num ${p}numId="$it"><${p}abstractNumId ${p}val="$decimalId"/><${p}lvlOverride ${p}ilvl="0"><${p}startOverride ${p}val="1"/></${p}lvlOverride></${p}num>"""
        }

    private fun numberingXml(bulletId: Int, decimalId: Int, numbers: Collection<Int>, ns: String = W): String =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:numbering xmlns:w="$ns">""" +
            ourAbstractNums("w:", bulletId, decimalId) + ourNums("w:", bulletId, decimalId, numbers) + "</w:numbering>"

    private const val CONTENT_TYPES = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
<Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
<Override PartName="/word/numbering.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml"/>
<Override PartName="/docProps/app.xml" ContentType="application/vnd.openxmlformats-officedocument.extended-properties+xml"/>
</Types>"""

    private const val ROOT_RELS = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties" Target="docProps/app.xml"/>
</Relationships>"""

    private const val DOCUMENT_RELS = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering" Target="numbering.xml"/>
</Relationships>"""

    private const val APP_PROPS = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties"><Application>Inkwell</Application></Properties>"""
}
