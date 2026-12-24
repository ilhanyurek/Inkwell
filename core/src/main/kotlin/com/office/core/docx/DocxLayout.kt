package com.office.core.docx

import com.office.core.drawing.Fill
import com.office.core.drawing.ShapeLook
import com.office.core.pptx.Frame
import com.office.core.pptx.SlideShape
import com.office.core.pptx.TextPlace
import com.office.core.text.Alignment
import com.office.core.text.BorderLine
import com.office.core.text.CharStyle
import com.office.core.text.Embed
import com.office.core.text.EmbedKind
import com.office.core.text.ListLabel
import com.office.core.text.ListType
import com.office.core.text.ParaAttrs
import com.office.core.text.ParaLook
import com.office.core.text.Paragraph
import com.office.core.text.RunLook
import com.office.core.text.TextDocument
import com.office.core.text.TextRun
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlParser
import com.office.core.zip.ZipPackage
import java.util.Locale

/** A number in a header or footer that depends on the page: its own number or how many there are. */
enum class PageField { NUMBER, COUNT }

/** A piece of formatted text inside a paragraph, table cell, header or footer. */
data class LayoutRun(
    val text: String,
    val look: RunLook,
    val field: PageField? = null,
    /** A picture that stands in the line like a letter. */
    val picture: LayoutItem.Picture? = null,
    /** The footnote whose number this is. */
    val note: Int? = null,
)

/** Content of a page, cell, header or footer, ready to draw. Lengths are in points. */
sealed class LayoutItem {
    data class Para(
        val runs: List<LayoutRun>,
        val alignment: Alignment,
        val indentLeft: Float = 0f,
        val spaceBefore: Float = 0f,
        val spaceAfter: Float = 0f,
        /** Font size of an empty paragraph, so it keeps its height. */
        val emptySizePt: Float = 11f,
        /** The number or bullet of a list item with the tab or space behind it. */
        val label: LayoutRun? = null,
        /** Everything the file says about the paragraph; the lengths above are those the screen uses. */
        val look: ParaLook = ParaLook(),
        /** How a slide counts it, such as "arabicPeriod", its number, and whether the list begins here. */
        val numbering: String? = null, val number: Int = 0, val startsList: Boolean = false,
    ) : LayoutItem() {
        val text: String get() = runs.joinToString("") { it.text }
    }

    data class Table(val layout: TableLayout, /** Where it stands when it is not part of the text. */ val place: PicturePlace? = null) : LayoutItem()

    class Picture(
        val bytes: ByteArray?, val widthPt: Float, val heightPt: Float, val alignment: Alignment,
        val view: PictureView = PictureView(),
        /** Where it stands when it is not part of the text. */
        val place: PicturePlace? = null,
        /** What is drawn in place of a single picture: shapes, text and pictures that belong together. Their places are counted from the corner of this one. */
        val shapes: List<SlideShape> = emptyList(),
        /** Its width as a share of that of the text around it, for lines that go from side to side. */
        val across: Float = 0f,
    ) : LayoutItem() {
        /** A picture that lies on its side: [widthPt] and [heightPt] are its size before it is turned. */
        private val onSide get() = view.turned.let { it == 90f || it == 270f }
        val shownWidth: Float get() = if (onSide) heightPt else widthPt
        val shownHeight: Float get() = if (onSide) widthPt else heightPt

        /** Small enough to stand between letters, also on a narrow screen. */
        val betweenLetters: Boolean get() = place == null && across <= 0f && shownHeight in 1f..26f && shownWidth <= 150f

        /** Nothing that can be seen, or a frame around other things with nothing in it: on a narrow screen it would stand alone. */
        internal val emptyFrame: Boolean get() {
            val shape = shapes.singleOrNull()
            if (shape is SlideShape.Figure && !shape.look.visible) return true
            if (place == null || place.wrap != PicturePlace.Wrap.NONE || widthPt < 72f || heightPt < 72f) return false
            val look = (shape as? SlideShape.Words)?.takeIf { w -> w.items.all { it is LayoutItem.Para && it.text.isBlank() } }?.look ?: (shape as? SlideShape.Figure)?.look ?: return false
            return look.geometry.isRectangle && (look.fill == null || look.fill == Fill.None)
        }
    }

    /** What follows goes on a new page. */
    object PageBreak : LayoutItem()
}

/** Space between the edges of a cell and what is in it. */
data class CellPadding(val left: Float = 5.4f, val top: Float = 0f, val right: Float = 5.4f, val bottom: Float = 0f)

data class LayoutCell(
    /** First grid column and number of grid columns covered. */
    val col: Int,
    val span: Int,
    /** Number of rows covered (vertical merge); 0 for a cell hidden by a merge above it. */
    val rowSpan: Int,
    val fill: Long?,
    val top: BorderLine?,
    val bottom: BorderLine?,
    val left: BorderLine?,
    val right: BorderLine?,
    /** 0 top, 1 centre, 2 bottom. */
    val vAlign: Int,
    val items: List<LayoutItem>,
    val padding: CellPadding = CellPadding(),
    /** Which way the text runs: 0 across, 90 downwards, 270 upwards. */
    val turned: Int = 0,
    /** What it is painted with when that is more than the colour [fill]; only tables on slides have this. */
    val paint: Fill? = null,
) {
    val text: String get() = items.joinToString("\n") { item ->
        when (item) {
            is LayoutItem.Para -> item.text
            is LayoutItem.Table -> item.layout.text
            is LayoutItem.Picture, LayoutItem.PageBreak -> ""
        }
    }
}

data class LayoutRow(
    val heightPt: Float?, val exact: Boolean, val cells: List<LayoutCell>,
    /** Shown again at the top of every page the table goes on to. */
    val header: Boolean = false,
    /** Is not divided between two pages. */
    val whole: Boolean = false,
)

data class TableLayout(val columnsPt: List<Float>, val rows: List<LayoutRow>, val alignment: Alignment, val marginPt: Float, val indentPt: Float = 0f) {
    /** The same with its first column at the right. */
    internal fun mirrored(): TableLayout {
        val side = when (alignment) { Alignment.START -> Alignment.END; Alignment.END -> Alignment.START; else -> alignment }
        val turned = rows.map { r -> r.copy(cells = r.cells.map { it.copy(col = columnsPt.size - it.col - it.span, left = it.right, right = it.left) }) }
        return copy(columnsPt = columnsPt.reversed(), rows = turned, alignment = side, indentPt = 0f)
    }

    val widthPt: Float get() = columnsPt.sum()
    val text: String get() = rows.joinToString("\n") { r -> r.cells.filter { it.rowSpan > 0 }.joinToString(" ") { it.text } }
}

/**
 * Turns WordprocessingML text, tables, headers and footers into [LayoutItem]s using the document's styles, so
 * they can be drawn the way Word does: column widths, merged cells, borders, shading and formatted text.
 */
class DocxLayout(private val pkg: ZipPackage?, internal val formatting: DocxFormatting = DocxFormatting(pkg)) {

    private val drawings by lazy { pkg?.let(::WordDrawings) }

    /** Layout of a `w:tbl` that belongs to [part] (pictures are resolved through that part's relationships). */
    fun table(xml: String, part: String? = null): TableLayout? =
        runCatching { Reader(part ?: pkg?.let { DocxReader.mainPart(it) }, false, formatting.labelCounter()).table(XmlParser.parse(xml)) }.getOrNull()

    /** The pictures, shapes and text boxes in the text of [doc], by the number of their embed, for a screen that is narrower than paper. Hidden ones have nothing to show. */
    fun drawings(doc: TextDocument): Map<Int, List<LayoutItem>> {
        val reader = reader(pkg?.let { DocxReader.mainPart(it) }, false)
        val out = HashMap<Int, List<LayoutItem>>()
        for (p in doc.paragraphs) for (r in p.runs) {
            val embed = r.embedId?.let { doc.embeds[it] } ?: continue
            val drawn = embed.kind == EmbedKind.IMAGE || embed.kind == EmbedKind.OBJECT && "imagedata" in embed.xml
            // Fields count too: what stands in their instructions is not shown.
            if (!drawn && ("fldChar" !in embed.xml || embed.label != DocxReader.MARKER_LABEL)) continue
            val alone = TextDocument(listOf(p.copy(runs = listOf(r), list = ListType.NONE, numXml = null)), embeds = doc.embeds)
            val items = runCatching { reader.items(alone) }.getOrDefault(emptyList())
            if (drawn) out[r.embedId!!] = items.flatMap { i -> if (i is LayoutItem.Para) i.runs.mapNotNull { it.picture } else listOf(i) }.filter { it !is LayoutItem.PageBreak }
        }
        return out
    }

    /** Header and footer content of the document's first page, or null when there is none. */
    fun headerFooter(): Pair<List<LayoutItem>?, List<LayoutItem>?> {
        val p = pkg ?: return null to null
        val body = runCatching { p.xml(DocxReader.mainPart(p)) }.getOrNull()?.child("body") ?: return null to null
        // The first section's properties: in a paragraph's pPr, or the body's own sectPr when there is one section.
        val sectPr = body.elements.firstNotNullOfOrNull { it.path("pPr", "sectPr") } ?: body.child("sectPr") ?: return null to null
        val page = runCatching { DocxPages(p, this).setup(sectPr, null, false) }.getOrNull() ?: return null to null
        fun shown(items: List<LayoutItem>) = items.takeIf { list -> list.any { it !is LayoutItem.Para || it.text.isNotBlank() || it.runs.any { r -> r.picture != null } } }
        return shown(page.header(page.firstNumber ?: 1, true)) to shown(page.footer(page.firstNumber ?: 1, true))
    }

    /**
     * The whole document as it goes on paper. [paper] is the size of the pages, in points, unless the file says
     * otherwise; with [lines] the paragraphs are the lines of a text file, without space between them.
     */
    fun paper(doc: TextDocument, paper: Pair<Float, Float>, lines: Boolean = false): PaperDocument = DocxPages(pkg, this).read(doc, paper, lines)

    internal fun spaceBetween(above: ParaLook, below: ParaLook) = formatting.spaceBetween(above, below)

    internal fun reader(part: String?, paper: Boolean) = Reader(part, paper, formatting.labelCounter())

    /** Reads content of [part] in the order of the document, which the numbers of lists and fields depend on. */
    internal inner class Reader(private val part: String?, private val paper: Boolean, private val label: (ParaAttrs) -> ListLabel?) {
        private inner class Field { val code = StringBuilder(); var result = false; var page: PageField? = null; var shown = false }

        /** How far apart the rows are that the page has for its lines, in points; 0 without such a grid. */
        var grid = 0f

        /** Fields that have begun and not yet ended. */
        private val fields = ArrayList<Field>()

        /** Counts the items of numbered lists that were made here and have no number in the file. */
        private var ownNumber = 0

        /** How many tables there are around the text that is being read. */
        private var cellDepth = 0

        /** The number of the note this reads. */
        var note: String? = null

        /** Notes in the order their numbers appear, with the ids the file gives them. */
        val footnotes = ArrayList<Int>()
        val endnotes = ArrayList<Int>()

        fun items(container: XmlElement, cell: DocxFormatting.CellStyle? = null): List<LayoutItem> {
            val out = ArrayList<LayoutItem>()
            val paragraphs = ArrayList<XmlElement>()
            fun flush() {
                if (paragraphs.isEmpty()) return
                val wrapper = XmlElement(container.name, emptyMap(), paragraphs.toList())
                out += items(DocxReader.readParagraphs(wrapper, pkg), cell)
                paragraphs.clear()
            }
            fun walk(c: XmlElement) {
                for (el in c.elements) {
                    when (el.localName) {
                        "p" -> paragraphs += el
                        "tbl" -> { flush(); table(el)?.let { out += LayoutItem.Table(it, place(el)) } }
                        "sdt" -> el.child("sdtContent")?.let(::walk)
                        "customXml", "ins", "moveTo" -> walk(el)
                    }
                }
            }
            walk(container)
            flush()
            return out
        }

        fun items(doc: TextDocument, cell: DocxFormatting.CellStyle? = null, lines: Boolean = false): List<LayoutItem> {
            val out = ArrayList<LayoutItem>()
            val rows = if (cellDepth == 0 || formatting.gridInTables) grid else 0f
            val looks = doc.paragraphs.map { p ->
                formatting.paraLook(p.attrs(), cell).let { if (lines) it.copy(spaceBefore = 0f, spaceAfter = 0f) else if (rows > 0f && it.onGrid) it.copy(gridPt = rows) else it }
            }
            var frame: XmlElement? = null
            val framed = ArrayList<LayoutItem>()
            var turned = 0
            for ((n, p) in doc.paragraphs.withIndex()) {
                val attrs = p.attrs()
                // Neighbours with the same frame stand in it together.
                val own = if (paper && cellDepth == 0) formatting.frame(attrs) else null
                if (own?.attributes != frame?.attributes) { frame?.let { out += framed(it, framed, turned) }; frame = own; turned = if (own != null) formatting.turned(attrs) else 0 }
                val marker = label(attrs)?.let { LayoutRun(it.text + formatting.labelSuffix(attrs), formatting.labelLook(attrs, cell)) } ?: ownLabel(attrs, cell)
                val look = if (marker != null && looks[n].indentLeft == 0f && attrs.list != ListType.NONE) looks[n].copy(indentLeft = 36f, firstLine = -18f) else looks[n]
                Lines(attrs, look, cell, looks.getOrNull(n - 1), n < looks.lastIndex, marker, if (frame == null) out else framed).read(p.runs, doc.embeds)
            }
            frame?.let { out += framed(it, framed, turned) }
            return out
        }

        /** The box that the paragraphs of a frame are written in. What it does not say about its size follows from them. */
        private fun framed(frame: XmlElement, items: MutableList<LayoutItem>, turned: Int): LayoutItem {
            fun pt(name: String) = frame.attr(name)?.toFloatOrNull()?.div(20f)
            val (wide, high) = (pt("w") ?: 0f) to if (frame.attr("hRule") == "auto") 0f else pt("h") ?: 0f
            val words = SlideShape.Words(
                Frame(0, 0, (wide * 12700).toLong(), (high * 12700).toLong()), ShapeLook.NONE,
                TextPlace(0f, 0f, 0f, 0f, fitted = frame.attr("hRule") != "exact" || high == 0f, turned = if (wide > 0f && high > 0f) turned.toFloat() else 0f), items.filter { it !is LayoutItem.PageBreak },
            )
            items.clear()
            return LayoutItem.Picture(null, wide, high, Alignment.START, place = FramePlace.of(frame), shapes = listOf(words))
        }

        /** The place of a table that the text goes around, or null when it is part of the text. */
        private fun place(tbl: XmlElement): PicturePlace? {
            if (!paper || cellDepth > 0) return null
            tbl.path("tblPr", "tblpPr")?.let { return FramePlace.ofTable(it) }
            // A table is in a frame when its paragraphs say so.
            val first = tbl.descendants("p").firstOrNull()?.let { DocxReader.readParagraphs(XmlElement("w:body", emptyMap(), listOf(it)), pkg).paragraphs.firstOrNull() } ?: return null
            return formatting.frame(first.attrs())?.let(FramePlace::of)
        }

        /** A list item that was made here has its number only when the file is saved. */
        private fun ownLabel(p: ParaAttrs, cell: DocxFormatting.CellStyle?): LayoutRun? {
            if (p.list != ListType.NUMBERED) ownNumber = 0
            if (p.list == ListType.NONE || p.list == p.numType && !p.numXml.isNullOrEmpty() && formatting.paraLook(p).indentLeft > 0f) return null
            return LayoutRun(if (p.list == ListType.BULLET) "\u2022\t" else "${++ownNumber}.\t", formatting.runLook(p, CharStyle.PLAIN, cell))
        }

        /** Puts one paragraph together; pictures and page breaks may divide it into several items. */
        private inner class Lines(
            val attrs: ParaAttrs, val look: ParaLook, val cell: DocxFormatting.CellStyle?, val above: ParaLook?, val more: Boolean,
            var marker: LayoutRun?, val out: MutableList<LayoutItem>,
        ) {
            private val alignment = if (attrs.alignment != Alignment.START) attrs.alignment else look.alignment ?: Alignment.START
            private val runs = ArrayList<LayoutRun>()
            private val behind = ArrayList<LayoutItem>()

            /** What stands at a place of its own and belongs to the text that is being put together. */
            private val floating = ArrayList<LayoutItem>()
            private var began = false

            fun read(source: List<TextRun>, embeds: Map<Int, Embed>) {
                val divided = out.size
                add(source, embeds)
                // A picture, a table or a page break at the end needs no empty line behind it.
                val closed = runs.isEmpty() && out.size > divided && (out.last() is LayoutItem.Picture && !paper || out.last() is LayoutItem.PageBreak && !(paper && formatting.endsAfterBreaks) || out.last() is LayoutItem.Table)
                if (!closed) flush(last = true)
                // The end of the paragraph stays on the page that a break at its end closes, and with it what belongs to it.
                val end = out.size - 2
                if (end >= divided && out.last() is LayoutItem.PageBreak && out[end] is LayoutItem.Para) out.addAll(end, floating) else out += floating
                out += behind
            }

            private fun look(style: CharStyle) = formatting.runLook(attrs, style, cell)

            private fun text(text: String, look: RunLook, note: Int? = null) {
                if (look.hidden || text.isEmpty()) return
                val field = fields.lastOrNull()
                if (field != null && !field.result) return
                if (field?.page != null) {
                    if (!field.shown) runs += LayoutRun(text, look, field.page)
                    field.shown = true
                } else {
                    val seen = Symbols.plain(text, look.font)
                    runs += LayoutRun(if (look.caps) seen.uppercase(look.language?.let(Locale::forLanguageTag) ?: Locale.getDefault()) else seen, look, note = note)
                }
            }

            private fun flush(last: Boolean) {
                // The space between two paragraphs is that above the second one.
                val before = if (began) 0f else above?.let { formatting.spaceBetween(it, look) } ?: look.spaceBefore
                out += floating
                floating.clear()
                out += LayoutItem.Para(
                    runs.toList(), alignment, look.indentLeft.coerceAtLeast(0f), before, if (!last || more) 0f else look.spaceAfter,
                    look(formatting.markStyle(attrs) ?: CharStyle.PLAIN).sizePt ?: 11f, marker,
                    if (began) look.copy(firstLine = 0f, spaceBefore = 0f, pageBreakBefore = false) else look,
                )
                marker = null
                began = true
                runs.clear()
            }

            private fun add(source: List<TextRun>, embeds: Map<Int, Embed>) {
                for (r in source) {
                    val embed = r.embedId?.let { embeds[it] }
                    when {
                        embed == null -> text(r.text, look(CharStyle.of(r)))
                        embed.wrapper != null -> {}
                        embed.label == DocxReader.MARKER_LABEL -> mark(embed.xml)
                        embed.kind == EmbedKind.IMAGE || embed.kind == EmbedKind.OBJECT && "imagedata" in embed.xml -> picture(embed)
                        embed.kind == EmbedKind.TABLE -> table(embed)?.let { out += it; began = true }
                        embed.kind == EmbedKind.LINK -> link(embed)
                        else -> other(embed)
                    }
                }
            }

            private fun table(embed: Embed): LayoutItem.Table? {
                val root = runCatching { XmlParser.parse(embed.xml) }.getOrNull()
                return root?.let { runCatching { table(it) }.getOrNull() }?.let { LayoutItem.Table(it, place(root)) } ?: simpleTable(embed.tableRows)?.let { LayoutItem.Table(it) }
            }

            /** Marks of fields: what they say is worked out, not shown. */
            private fun mark(xml: String) {
                if ("fldChar" !in xml && "instrText" !in xml && (note == null || "footnoteRef" !in xml && "endnoteRef" !in xml)) return
                val root = runCatching { XmlParser.parse(xml) }.getOrNull() ?: return
                for (c in root.elements) mark(c) { look(DocxReader.styleOf(root.child("rPr"))) }
            }

            /** One sign of a run whose text looks like [look]. */
            private fun mark(c: XmlElement, look: () -> RunLook) {
                when (c.localName) {
                    "fldChar" -> when (c.attr("fldCharType")) {
                        "begin" -> {
                            // The boxes and lists of a form say themselves what is chosen.
                            c.child("ffData")?.let(DocxReader::formSign)?.let { text(it, look()) }
                            fields += Field()
                        }
                        "separate" -> fields.lastOrNull()?.let { it.result = true; it.page = pageField(it.code) }
                        "end" -> fields.removeLastOrNull()?.let { f -> if (!f.shown) (f.page ?: pageField(f.code))?.let { runs += LayoutRun("1", look(), it) } }
                    }
                    "instrText" -> fields.lastOrNull()?.takeIf { !it.result }?.code?.append(c.text())
                    "footnoteRef", "endnoteRef" -> note?.let { runs += LayoutRun(it, look().copy(vertical = 1)) }
                }
            }

            private fun pageField(code: CharSequence): PageField? = when (code.trim().split(Regex("\\s+")).first().uppercase(Locale.ROOT)) {
                "PAGE" -> PageField.NUMBER
                "NUMPAGES", "SECTIONPAGES" -> PageField.COUNT
                else -> null
            }

            private fun picture(embed: Embed) {
                val field = fields.lastOrNull()
                if (field != null && !field.result) return
                val root = runCatching { XmlParser.parse(embed.xml) }.getOrNull()
                val look = look(root?.let { it.child("rPr") ?: it.descendants("rPr").firstOrNull() }?.let(DocxReader::styleOf) ?: CharStyle.PLAIN)
                if (look.hidden) return
                val main = pkg?.let(DocxReader::mainPart)
                val known = if (embed.media != null || root == null || main == null || root.localName !in WORDS) null else drawings!!.read(root, part ?: main, alignment, ::box)
                known?.forEach { show(it, look) }
                // A page may end in the same run.
                if (paper && root != null && root.localName == "r" && root.children("br").any { it.attr("type") == "page" }) pageBreak()
                if (known != null) return
                val bytes = root?.let { bytes(embed, it) }
                if (bytes == null && root != null) textBox(root)?.let { behind += it; return }
                val (cx, cy) = DocxImages.extent(embed) ?: (914400L to 685800L)
                val place = root?.let { DocxImages.place(it) }
                show(LayoutItem.Picture(bytes, cx / 12700f, cy / 12700f, place?.xAlign ?: alignment, DocxImages.view(root), place), look)
            }

            /** The text of a box, whose fields have nothing to do with those around it. */
            private fun box(content: XmlElement): List<LayoutItem> {
                val outside = ArrayList(fields)
                fields.clear()
                return try { items(content) } finally { fields.clear(); fields += outside }
            }

            private fun show(p: LayoutItem.Picture, look: RunLook) {
                val words = p.shapes.singleOrNull() as? SlideShape.Words
                when {
                    !paper && p.emptyFrame -> {}
                    !paper && p.betweenLetters -> runs += LayoutRun("\uFFFC", look, picture = p)
                    // A cell has one colour at most.
                    !paper && words != null && words.look.geometry.isRectangle && words.look.fill.let { it == null || it == Fill.None || it is Fill.Solid } -> behind += table(p, words)
                    !paper -> { if (runs.isNotEmpty()) flush(last = false); out += p; began = true }
                    p.place != null -> floating += p
                    else -> runs += LayoutRun("\uFFFC", look, picture = p)
                }
            }

            /** On the screen a box with text is a table of one cell, so that its text has the size of all other text. */
            private fun table(p: LayoutItem.Picture, words: SlideShape.Words): LayoutItem.Table {
                val line = words.look.stroke?.let { BorderLine(it.widthPt, it.color) }
                val inset = words.place
                val box = LayoutCell(0, 1, 1, words.look.fill?.main, line, line, line, line, inset.anchor, words.items, CellPadding(inset.left, inset.top, inset.right, inset.bottom))
                val indent = p.place?.takeIf { it.xAlign == null && it.xFrom == PicturePlace.From.TEXT }?.x?.coerceAtLeast(0f) ?: 0f
                return LayoutItem.Table(TableLayout(listOf(p.widthPt), listOf(LayoutRow(p.heightPt, false, listOf(box))), p.alignment, inset.left, indent))
            }

            private fun pageBreak() {
                if (runs.isNotEmpty() || floating.isNotEmpty() || !began) flush(last = false)
                out += LayoutItem.PageBreak
            }

            private fun bytes(embed: Embed, root: XmlElement): ByteArray? {
                embed.media?.let { return it.bytes }
                val p = pkg ?: return null
                root.descendants("image").firstNotNullOfOrNull { it.attr("xlink:href") }?.let { return p.bytes(it.removePrefix("./")) }
                val relId = root.descendants("blip").firstNotNullOfOrNull { it.attr("r:embed") ?: it.attr("embed") }
                    ?: root.descendants("imagedata").firstNotNullOfOrNull { it.attr("r:id") } ?: return null
                val rel = p.relationships(part ?: DocxReader.mainPart(p))[relId] ?: return null
                return if (rel.external) null else p.bytes(rel.target)
            }

            /** A frame with text in it, shown like a table of one cell. */
            private fun textBox(root: XmlElement): LayoutItem? {
                val content = root.descendants("txbxContent").firstOrNull() ?: return null
                val size = DocxImages.extent(root)
                val shape = root.descendants("spPr").firstOrNull()
                val line = shape?.child("ln")?.takeIf { it.child("noFill") == null }?.let { ln ->
                    BorderLine((ln.attr("w")?.toFloatOrNull() ?: 9525f) / 12700f, ln.path("solidFill", "srgbClr")?.attr("val")?.toLongOrNull(16)?.or(0xFF000000L))
                }
                val fill = shape?.path("solidFill", "srgbClr")?.attr("val")?.toLongOrNull(16)?.or(0xFF000000L)
                val inside = items(content)
                val box = LayoutCell(0, 1, 1, fill, line, line, line, line, 0, inside, CellPadding(7.2f, 3.6f, 7.2f, 3.6f))
                val place = DocxImages.place(root)
                val indent = place?.takeIf { it.xAlign == null && it.xFrom == PicturePlace.From.TEXT }?.x?.coerceAtLeast(0f) ?: 0f
                return LayoutItem.Table(TableLayout(listOf((size?.first ?: 2286000L) / 12700f), listOf(LayoutRow(size?.second?.div(12700f), false, listOf(box))), place?.xAlign ?: alignment, 7.2f, indent))
            }

            private fun link(embed: Embed) {
                val root = runCatching { XmlParser.parse(embed.xml) }.getOrNull()
                if (root?.localName != "hyperlink") {
                    val plain = look(CharStyle.PLAIN)
                    return text(embed.label, plain.copy(underline = true, color = plain.color ?: LINK))
                }
                val wrapper = XmlElement("w:body", emptyMap(), listOf(XmlElement("w:p", emptyMap(), root.children)))
                val inside = DocxReader.readParagraphs(wrapper, pkg)
                inside.paragraphs.forEach { add(it.runs, inside.embeds) }
            }

            private fun other(embed: Embed) {
                val root = if (embed.xml.length < 20_000) runCatching { XmlParser.parse(embed.xml) }.getOrNull() else null
                val style = root?.let { it.child("rPr") ?: it.descendants("rPr").firstOrNull() }?.let(DocxReader::styleOf) ?: CharStyle.PLAIN
                if (root != null && root.localName == "r" && "fldChar" in embed.xml) {
                    // Signs of a field next to something that is seen.
                    for (c in root.elements) if (c.localName == "sym") text(Symbols.show(c.attr("font"), c.attr("char")), look(style)) else mark(c) { look(style) }
                    return
                }
                if (paper && root != null) for (c in root.elements) when (c.localName) {
                    "br" -> if (c.attr("type") == "page") pageBreak()
                    "footnoteReference" -> c.attr("id")?.toIntOrNull()?.let { footnotes += it; text("${footnotes.size}", look(style).copy(vertical = 1), it); return }
                    "endnoteReference" -> c.attr("id")?.toIntOrNull()?.let { endnotes += it; text(DocxNumbering.format(endnotes.size, "lowerRoman"), look(style).copy(vertical = 1)); return }
                }
                val page = root?.takeIf { it.localName == "fldSimple" }?.attr("instr")?.let(::pageField)
                if (page != null) runs += LayoutRun(embed.label.ifEmpty { "1" }, look(style), page) else text(embed.label, look(style))
            }
        }

        /** The table of a document that has no Word markup for it. */
        private fun simpleTable(rows: List<List<String>>): TableLayout? =
            if (rows.isEmpty() || rows.all { it.isEmpty() }) null else runCatching { table(XmlParser.parse(DocxTable.create(rows.size, rows.maxOf { it.size }, rows))) }.getOrNull()

        // --- tables -------------------------------------------------------------------------------

        private fun on(e: XmlElement?) = e != null && e.attr("val").let { it == null || it == "1" || it == "true" || it == "on" }

        fun table(tbl: XmlElement): TableLayout? {
            if (tbl.localName != "tbl") return null
            val tblPr = tbl.child("tblPr")
            val styleId = tblPr?.child("tblStyle")?.attr("val")
            // Borders: the table style, then the table's own.
            val borders = HashMap<String, XmlElement>()
            formatting.tableStyleProperty(styleId, "tblBorders")?.elements?.forEach { borders[it.localName] = it }
            val ownBorders = tblPr?.child("tblBorders")?.elements.orEmpty()
            ownBorders.forEach { borders[it.localName] = it }

            val grid = tbl.child("tblGrid")?.children("gridCol")?.map { (it.attr("w")?.toFloatOrNull() ?: 0f) / 20f }.orEmpty()
            val rowsXml = DocxTable.parts(tbl, "tr")
            if (rowsXml.isEmpty()) return null

            // Grid positions of every cell, to resolve vertical merges.
            class Raw(val tc: XmlElement, val col: Int, val span: Int, val vMerge: String?)
            val raw = rowsXml.map { tr ->
                var col = tr.path("trPr", "gridBefore")?.attr("val")?.toIntOrNull() ?: 0
                DocxTable.parts(tr, "tc").map { tc ->
                    val span = tc.path("tcPr", "gridSpan")?.attr("val")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                    val vm = tc.path("tcPr", "vMerge")?.let { it.attr("val") ?: "continue" }
                    Raw(tc, col, span, vm).also { col += span }
                }
            }
            val columnCount = maxOf(grid.size, raw.maxOf { r -> r.lastOrNull()?.let { it.col + it.span } ?: 0 })
            val columns = List(columnCount) { i ->
                grid.getOrNull(i)?.takeIf { it > 0f } ?: run {
                    // No grid: take the width of a one-column cell in that position, else an even share.
                    raw.firstNotNullOfOrNull { r -> r.firstOrNull { it.col == i && it.span == 1 } }
                        ?.tc?.path("tcPr", "tcW")?.takeIf { it.attr("type") == "dxa" }?.attr("w")?.toFloatOrNull()?.div(20f)
                        ?: 60f
                }
            }

            // Which parts of the table its style treats in a special way.
            val tblLook = tblPr?.child("tblLook")
            val bits = tblLook?.attr("val")?.toIntOrNull(16)
            fun flag(name: String, bit: Int): Boolean = tblLook?.attr(name)?.let { it == "1" || it == "true" || it == "on" } ?: (bits != null && bits and bit != 0)
            val firstRow = flag("firstRow", 0x20)
            val lastRow = flag("lastRow", 0x40)
            val firstCol = flag("firstColumn", 0x80)
            val lastCol = flag("lastColumn", 0x100)
            val rowBands = tblLook != null && !flag("noHBand", 0x200)
            val colBands = tblLook != null && !flag("noVBand", 0x400)
            val rowBand = formatting.tableStyleProperty(styleId, "tblStyleRowBandSize")?.attr("val")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
            val colBand = formatting.tableStyleProperty(styleId, "tblStyleColBandSize")?.attr("val")?.toIntOrNull()?.coerceAtLeast(1) ?: 1

            fun side(e: XmlElement?, name: String): Float? {
                val alt = when (name) { "left" -> "start"; "right" -> "end"; else -> name }
                return (e?.child(name) ?: e?.child(alt))?.attr("w")?.toFloatOrNull()?.div(20f)
            }
            val ownMargins = tblPr?.child("tblCellMar")
            val styleMargins = formatting.tableStyleProperty(styleId, "tblCellMar")
            fun margin(name: String, default: Float) = side(ownMargins, name) ?: side(styleMargins, name) ?: default
            val padding = CellPadding(margin("left", 5.4f), margin("top", 0f), margin("right", 5.4f), margin("bottom", 0f))

            val rowCount = rowsXml.size
            val rows = rowsXml.mapIndexed { ri, tr ->
                val trPr = tr.child("trPr")
                val trH = trPr?.child("trHeight")
                val height = trH?.attr("val")?.toFloatOrNull()?.div(20f)
                val cells = raw[ri].map { rc ->
                    val tcPr = rc.tc.child("tcPr")
                    val rowSpan = when (rc.vMerge) {
                        null -> 1
                        "restart" -> {
                            var n = 1
                            while (ri + n < rowCount && raw[ri + n].any { it.col == rc.col && it.vMerge == "continue" }) n++
                            n
                        }
                        else -> 0
                    }
                    val atTop = ri == 0
                    val atBottom = ri + maxOf(rowSpan, 1) >= rowCount
                    val atLeft = rc.col == 0
                    val atRight = rc.col + rc.span >= columnCount
                    val parts = ArrayList<String>()
                    val headRow = firstRow && atTop
                    val totalRow = lastRow && ri == rowCount - 1
                    val headCol = firstCol && atLeft
                    val totalCol = lastCol && atRight
                    if (colBands && !headCol && !totalCol) parts += if ((rc.col - (if (firstCol) 1 else 0)) / colBand % 2 == 0) "band1Vert" else "band2Vert"
                    if (rowBands && !headRow && !totalRow) parts += if ((ri - (if (firstRow) 1 else 0)) / rowBand % 2 == 0) "band1Horz" else "band2Horz"
                    if (totalCol) parts += "lastCol"
                    if (headCol) parts += "firstCol"
                    if (totalRow) parts += "lastRow"
                    if (headRow) parts += "firstRow"
                    if (headRow && headCol) parts += "nwCell"
                    if (headRow && totalCol) parts += "neCell"
                    if (totalRow && headCol) parts += "swCell"
                    if (totalRow && totalCol) parts += "seCell"
                    val style = formatting.cellStyle(styleId, parts)

                    // Its own lines, those of the table, those of the part of the table and at last those of the style.
                    val own = tcPr?.child("tcBorders")
                    val special = formatting.cellStyle(styleId, parts).tcPr.mapNotNull { it.child("tcBorders") }.asReversed()
                    val inRow = headRow || totalRow || rowBands
                    val inCol = headCol || totalCol || colBands
                    fun edge(name: String, alt: String, inner: String, outer: Boolean, partEdge: Boolean): BorderLine? {
                        (own?.child(name) ?: own?.child(alt))?.let { return formatting.line(it) }
                        if (ownBorders.isNotEmpty()) (borders[if (outer) name else inner] ?: borders[if (outer) alt else inner])?.takeIf { it in ownBorders }?.let { return formatting.line(it) }
                        for (b in special) (if (outer || partEdge) b.child(name) ?: b.child(alt) else b.child(inner))?.let { return formatting.line(it) }
                        return formatting.line(if (outer) borders[name] ?: borders[alt] else borders[inner])
                    }
                    val shade = tcPr?.child("shd") ?: style.tcPr.asReversed().firstNotNullOfOrNull { it.child("shd") } ?: tblPr?.child("shd")
                    val mar = tcPr?.child("tcMar")
                    LayoutCell(
                        col = rc.col,
                        span = rc.span,
                        rowSpan = rowSpan,
                        fill = formatting.shade(shade),
                        top = edge("top", "top", "insideH", atTop, inRow),
                        bottom = edge("bottom", "bottom", "insideH", atBottom, inRow),
                        left = edge("left", "start", "insideV", atLeft, inCol && !inRow),
                        right = edge("right", "end", "insideV", atRight, inCol && !inRow),
                        vAlign = when ((tcPr?.child("vAlign") ?: style.tcPr.asReversed().firstNotNullOfOrNull { it.child("vAlign") })?.attr("val")) { "center" -> 1; "bottom" -> 2; else -> 0 },
                        items = if (rowSpan == 0) emptyList() else { cellDepth++; items(rc.tc, style).also { cellDepth-- } },
                        padding = if (mar == null) padding else CellPadding(
                            side(mar, "left") ?: padding.left, side(mar, "top") ?: padding.top, side(mar, "right") ?: padding.right, side(mar, "bottom") ?: padding.bottom,
                        ),
                        turned = formatting.turned(tcPr?.child("textDirection")?.attr("val")),
                    )
                }
                LayoutRow(height, trH?.attr("hRule") == "exact", cells, on(trPr?.child("tblHeader")), on(trPr?.child("cantSplit")))
            }
            // A table in a cell is always part of its text, but not at the left when it says something else.
            val jc = when (tblPr?.path("tblpPr")?.attr("tblpXSpec")?.takeIf { cellDepth > 0 } ?: tblPr?.child("jc")?.attr("val")) {
                "center" -> Alignment.CENTER
                "right", "end" -> Alignment.END
                else -> Alignment.START
            }
            // Up to Word 2010 the text of a table began at the margin and its border outside of it.
            val outside = if (formatting.oldTables && cellDepth == 0) padding.left else 0f
            val made = TableLayout(columns, rows, jc, padding.left, (side(tblPr, "tblInd") ?: 0f) - outside)
            return if (on(tblPr?.child("bidiVisual"))) made.mirrored() else made
        }
    }

    private fun Paragraph.attrs() = ParaAttrs(style, list, alignment, extraXml, customStyleId, numXml, numType, source)

    private companion object {
        const val LINK = 0xFF0563C1L

        /** What drawings of Word documents stand in. */
        val WORDS = setOf("r", "hyperlink")
    }
}
