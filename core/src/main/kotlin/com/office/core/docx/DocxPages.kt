package com.office.core.docx

import com.office.core.odf.Odf
import com.office.core.text.ParaBorders
import com.office.core.text.TextDocument
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlParser
import com.office.core.zip.ZipPackage

/** The paper of a section, its margins and what stands at the top and bottom of its pages. Lengths are in points. */
class PageSetup(
    val width: Float, val height: Float,
    val top: Float = 72f, val right: Float = 72f, val bottom: Float = 72f, val left: Float = 72f,
    /** How far the header and the footer are from the edge of the paper. */
    val headerAt: Float = 35.4f, val footerAt: Float = 35.4f,
    /** Goes on where the section before it ended, on the same page. */
    val continues: Boolean = false,
    /** Starts on a page with an odd (1) or an even (2) number; 0 for any. */
    val parity: Int = 0,
    /** The number of its first page, or null to go on counting. */
    val firstNumber: Int? = null,
    private val numberFormat: String = "decimal",
    val columns: Int = 1, val columnGap: Float = 36f,
    private val firstDiffers: Boolean = false, private val evenDiffers: Boolean = false,
    internal val headers: Map<String, List<LayoutItem>> = emptyMap(), internal val footers: Map<String, List<LayoutItem>> = emptyMap(),
    /** The colour of the paper, or null when it is white. */
    val fill: Long? = null,
    val frame: PageFrame? = null,
    /** Where the text stands on a page that it does not fill: 0 at the top, 1 in the middle, 2 at the bottom. */
    val vAlign: Int = 0,
) {
    /** What stands at the top of the page with this [number]; [first] on the first page of the section. */
    fun header(number: Int, first: Boolean): List<LayoutItem> = headers[kind(number, first)].orEmpty()

    fun footer(number: Int, first: Boolean): List<LayoutItem> = footers[kind(number, first)].orEmpty()

    private fun kind(number: Int, first: Boolean) = if (first && firstDiffers) "first" else if (evenDiffers && number % 2 == 0) "even" else "default"

    fun number(n: Int): String = DocxNumbering.format(n, numberFormat)
}

/** The lines around the pages of a section. */
class PageFrame(
    val lines: ParaBorders,
    /** They are measured from the edge of the paper, otherwise from the text. */
    val fromPaper: Boolean,
    /** The header and the footer are inside of them. */
    val roundHeader: Boolean, val roundFooter: Boolean,
    /** The text is above them. */
    val behind: Boolean,
    private val pages: String?,
) {
    /** Whether a page has them; [first] for the first one of its section. */
    fun on(first: Boolean): Boolean = when (pages) { "firstPage" -> first; "notFirstPage" -> !first; else -> true }
}

class LayoutSection(val page: PageSetup, val items: List<LayoutItem>)

/** A document as it goes on paper. */
class PaperDocument(
    val sections: List<LayoutSection>,
    /** What the footnotes say, by the numbers the text has for them. */
    val notes: Map<Int, List<LayoutItem>>,
    /** Text goes beside every part of a table that stands at a place of its own and is divided between pages, not only beside the last one. */
    val besideParts: Boolean = false,
)

/** Reads the parts of a document that only matter on paper: sections, margins, headers, footers and notes. */
internal class DocxPages(private val pkg: ZipPackage?, private val layout: DocxLayout) {

    private val main = pkg?.let { DocxReader.mainPart(it) }
    private val word = main != null && pkg != null && main in pkg
    private val links = if (word) pkg!!.relationships(main!!) else emptyMap()
    private val settings = if (word) runCatching { pkg!!.xml(DocxReader.part(pkg, "settings")) }.getOrNull() else null
    private val evenDiffers = on(settings?.child("evenAndOddHeaders"))
    private val fill = if (word && layout.formatting.showsBackground) runCatching { pkg!!.xml(main!!) }.getOrNull()?.child("background")?.let { layout.formatting.color(it, "color", "theme") } else null

    private fun on(e: XmlElement?) = e != null && e.attr("val").let { it == null || it == "1" || it == "true" || it == "on" }

    fun setup(sectPr: XmlElement?, before: PageSetup?, paper: Boolean, default: Pair<Float, Float> = 595.3f to 841.9f): PageSetup {
        fun pt(e: XmlElement?, name: String): Float? = e?.attr(name)?.toFloatOrNull()?.div(20f)
        val size = sectPr?.child("pgSz")
        val mar = sectPr?.child("pgMar")
        // A negative margin means that the text may not move when the header needs more room.
        fun margin(name: String) = kotlin.math.abs(pt(mar, name) ?: 72f)
        fun parts(kind: String, inherited: Map<String, List<LayoutItem>>?): Map<String, List<LayoutItem>> {
            val out = HashMap(inherited.orEmpty())
            for (ref in sectPr?.children("${kind}Reference").orEmpty()) {
                val target = (ref.attr("r:id") ?: ref.attr("id"))?.let { links[it]?.target } ?: continue
                val root = runCatching { pkg?.xml(target) }.getOrNull() ?: continue
                out[ref.attr("type") ?: "default"] = runCatching { layout.reader(target, paper).items(root) }.getOrDefault(emptyList())
            }
            return out
        }
        val kind = sectPr?.child("type")?.attr("val")
        val cols = sectPr?.child("cols")
        val numbers = sectPr?.child("pgNumType")
        val around = sectPr?.child("pgBorders")
        return PageSetup(
            width = pt(size, "w")?.takeIf { it in 72f..5000f } ?: default.first, height = pt(size, "h")?.takeIf { it in 72f..5000f } ?: default.second,
            top = margin("top"), right = margin("right"), bottom = margin("bottom"), left = margin("left") + (pt(mar, "gutter") ?: 0f),
            headerAt = pt(mar, "header") ?: 35.4f, footerAt = pt(mar, "footer") ?: 35.4f,
            continues = kind == "continuous" || kind == "nextColumn",
            parity = when (kind) { "oddPage" -> 1; "evenPage" -> 2; else -> 0 },
            firstNumber = numbers?.attr("start")?.toIntOrNull(),
            numberFormat = numbers?.attr("fmt") ?: "decimal",
            columns = (cols?.attr("num")?.toIntOrNull() ?: cols?.children("col")?.size ?: 1).coerceIn(1, 12), columnGap = pt(cols, "space") ?: 36f,
            firstDiffers = on(sectPr?.child("titlePg")), evenDiffers = evenDiffers,
            headers = parts("header", before?.headers), footers = parts("footer", before?.footers),
            fill = fill,
            frame = layout.formatting.borders(around)?.let {
                PageFrame(
                    it, fromPaper = around?.attr("offsetFrom") == "page",
                    roundHeader = !on(settings?.child("bordersDoNotSurroundHeader")), roundFooter = !on(settings?.child("bordersDoNotSurroundFooter")),
                    behind = around?.attr("zOrder") == "back", pages = around?.attr("display"),
                )
            },
            vAlign = when (sectPr?.child("vAlign")?.attr("val")) { "center" -> 1; "bottom" -> 2; else -> 0 },
        )
    }

    /** How far apart the lines of a section are at least, in points. */
    private fun grid(sectPr: XmlElement?): Float {
        val grid = sectPr?.child("docGrid") ?: return 0f
        if (grid.attr("type").let { it == null || it == "default" }) return 0f
        return grid.attr("linePitch")?.toFloatOrNull()?.div(20f)?.takeIf { it in 1f..200f } ?: 0f
    }

    fun read(doc: TextDocument, paper: Pair<Float, Float>, lines: Boolean): PaperDocument {
        val reader = layout.reader(main, true)
        val last = if (word) runCatching { pkg!!.xml(main!!) }.getOrNull()?.child("body")?.child("sectPr") else null
        val sections = ArrayList<LayoutSection>()
        var from = 0
        var setup: PageSetup? = null
        fun end(sectPr: XmlElement?, to: Int) {
            val page = if (word) setup(sectPr, setup, true, paper) else openDocument() ?: PageSetup(paper.first, paper.second)
            reader.grid = grid(sectPr)
            sections += LayoutSection(page, reader.items(doc.copy(paragraphs = doc.paragraphs.subList(from, to)), lines = lines))
            setup = page
            from = to
        }
        if (word) for ((i, p) in doc.paragraphs.withIndex()) {
            val xml = p.extraXml ?: continue
            if ("sectPr" !in xml) continue
            val sectPr = runCatching { XmlParser.parse("<x>$xml</x>").child("sectPr") }.getOrNull() ?: continue
            end(sectPr, i + 1)
        }
        end(last, doc.paragraphs.size)
        return PaperDocument(sections.dropLastWhile { it.items.isEmpty() && sections.size > 1 }, notes("footnotes", "footnote", reader.footnotes)).let { made ->
            // Endnotes come after everything else.
            val ends = notes("endnotes", "endnote", reader.endnotes, "lowerRoman").values.flatten()
            val beside = layout.formatting.besideParts
            if (ends.isEmpty()) PaperDocument(made.sections, made.notes, beside)
            else PaperDocument(made.sections.dropLast(1) + LayoutSection(made.sections.last().page, made.sections.last().items + ends), made.notes, beside)
        }
    }

    private fun notes(part: String, name: String, ids: List<Int>, format: String = "decimal"): Map<Int, List<LayoutItem>> {
        if (ids.isEmpty() || !word) return emptyMap()
        val path = DocxReader.part(pkg!!, part)
        val byId = runCatching { pkg!!.xml(path) }.getOrNull()?.children(name)?.associateBy { it.attr("id")?.toIntOrNull() } ?: return emptyMap()
        val out = LinkedHashMap<Int, List<LayoutItem>>()
        ids.forEachIndexed { i, id ->
            val note = byId[id] ?: return@forEachIndexed
            out[id] = runCatching { layout.reader(path, true).also { it.note = DocxNumbering.format(i + 1, format) }.items(note) }.getOrDefault(emptyList())
        }
        return out
    }

    /** The paper of an OpenDocument text. */
    private fun openDocument(): PageSetup? = runCatching {
        val styles = pkg?.xml("styles.xml") ?: return null
        val auto = styles.child("automatic-styles")
        val master = styles.child("master-styles")?.children("master-page")?.let { all -> all.firstOrNull { it.attr("style:name") == "Standard" } ?: all.firstOrNull() }
        val name = master?.attr("style:page-layout-name")
        val props = auto?.children("page-layout")?.let { all -> all.firstOrNull { it.attr("style:name") == name } ?: all.firstOrNull() }?.child("page-layout-properties") ?: return null
        fun pt(n: String): Float? = Odf.toEmu(props.attr(n))?.div(12700f)
        PageSetup(
            pt("fo:page-width") ?: return null, pt("fo:page-height") ?: return null,
            top = pt("fo:margin-top") ?: 56.7f, right = pt("fo:margin-right") ?: 56.7f, bottom = pt("fo:margin-bottom") ?: 56.7f, left = pt("fo:margin-left") ?: 56.7f,
        )
    }.getOrNull()
}
