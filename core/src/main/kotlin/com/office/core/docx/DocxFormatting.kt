package com.office.core.docx

import com.office.core.drawing.Fill
import com.office.core.drawing.LookReader
import com.office.core.drawing.Palette
import com.office.core.text.Alignment
import com.office.core.text.BorderLine
import com.office.core.text.CharStyle
import com.office.core.text.InlineAttr
import com.office.core.text.ListLabel
import com.office.core.text.ListType
import com.office.core.text.ParaAttrs
import com.office.core.text.ParaBorder
import com.office.core.text.ParaBorders
import com.office.core.text.ParaLook
import com.office.core.text.ParagraphStyle
import com.office.core.text.ParagraphXml
import com.office.core.text.RunLook
import com.office.core.text.TabStop
import com.office.core.text.TextFormatting
import com.office.core.text.with
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlParser
import com.office.core.zip.ZipPackage
import java.util.concurrent.ConcurrentHashMap

/**
 * Works out how text in a Word document really looks: document defaults, the paragraph style and the
 * styles it is based on, the list level, the character style and finally the direct formatting.
 * The model keeps unmodelled properties as raw XML; this class reads them for display only.
 */
class DocxFormatting(private val pkg: ZipPackage?) : TextFormatting {

    private class Style(
        val id: String, val type: String, val basedOn: String?, val pPr: XmlElement?, val rPr: XmlElement?, val tblPr: XmlElement?,
        val tcPr: XmlElement? = null,
        /** What a table style says about its first row, every second row and so on. */
        val parts: Map<String, XmlElement> = emptyMap(),
    )

    /** What the style of a table gives to the text and the box of a cell, the weakest first. */
    class CellStyle internal constructor(internal val pPr: List<XmlElement>, internal val rPr: List<XmlElement>, internal val tcPr: List<XmlElement>)

    private val styles = HashMap<String, Style>()
    private var defaultParagraphStyle: String? = null
    private var defaultTableStyle: String? = null
    private var defaultRPr: XmlElement? = null
    private var defaultPPr: XmlElement? = null
    private val themeFonts = HashMap<String, String>()
    private val themeColors = HashMap<String, Long>()
    /** styleId → our heading/title/quote style, and the document's own id for each of ours. */
    private val mapped = HashMap<String, ParagraphStyle>()
    private val ownIds = HashMap<ParagraphStyle, String>()
    val numbering = DocxNumbering(pkg)

    private val settings = runCatching { pkg?.xml(DocxReader.part(pkg, "settings")) }.getOrNull()
    private val compat = settings?.child("compat")
    private val fullBreaks = pkg != null && on(compat?.child("doNotExpandShiftReturn")) != true
    private val tabEvery = twips(settings?.child("defaultTabStop")?.attr("val"))?.takeIf { it > 0f }

    override val addsSpace: Boolean = on(compat?.child("doNotUseHTMLParagraphAutoSpacing")) == true

    /** Lines in tables keep to the grid of the page too. */
    internal val gridInTables: Boolean = on(compat?.child("adjustLineHeightInTable")) == true

    /** The end of a paragraph that stands behind a page break goes to the new page and takes a line of it. */
    internal val endsAfterBreaks: Boolean = on(compat?.child("splitPgBreakAndParaMark")) == true

    /** The page is shown in the colour that the document gives it. */
    internal val showsBackground: Boolean = on(settings?.child("displayBackgroundShape")) == true

    /** The document is laid out as older versions of Word do it. */
    internal val oldTables: Boolean = pkg != null && (setting("compatibilityMode") ?: 12) < 15

    /** Text also goes beside the first parts of a table that is divided between pages. */
    internal val besideParts: Boolean = setting("allowTextAfterFloatingTableBreak") == 1

    private fun setting(name: String) = compat?.children("compatSetting")?.firstOrNull { it.attr("name") == name }?.attr("val")?.toIntOrNull()

    init {
        val root = runCatching { pkg?.xml(DocxReader.part(pkg, "styles")) }.getOrNull()
        if (root != null) {
            defaultRPr = root.path("docDefaults", "rPrDefault", "rPr")
            defaultPPr = root.path("docDefaults", "pPrDefault", "pPr")
            for (s in root.children("style")) {
                val id = s.attr("styleId") ?: continue
                val type = s.attr("type") ?: "paragraph"
                styles[id] = Style(id, type, s.child("basedOn")?.attr("val"), s.child("pPr"), s.child("rPr"), s.child("tblPr"), s.child("tcPr"),
                    s.children("tblStylePr").mapNotNull { p -> p.attr("type")?.let { it to p } }.toMap())
                val default = s.attr("default").let { it == "1" || it == "true" }
                if (type == "paragraph" && default) defaultParagraphStyle = id
                if (type == "table" && default) defaultTableStyle = id
                if (type != "paragraph") continue
                val name = s.child("name")?.attr("val")?.lowercase().orEmpty()
                val outline = s.path("pPr", "outlineLvl")?.attr("val")?.toIntOrNull()
                val style = when {
                    name == "title" -> ParagraphStyle.TITLE
                    name == "quote" -> ParagraphStyle.QUOTE
                    name == "heading 1" || outline == 0 -> ParagraphStyle.HEADING1
                    name == "heading 2" || outline == 1 -> ParagraphStyle.HEADING2
                    name == "heading 3" || outline == 2 -> ParagraphStyle.HEADING3
                    else -> DocxReader.headingFromId(id)
                }
                if (style != null) {
                    mapped[id] = style
                    // Prefer the style Word itself calls "heading N" over others that share its outline level.
                    val exact = name == "title" || name == "quote" || name.startsWith("heading ")
                    if (exact || style !in ownIds) ownIds[style] = id
                }
            }
        }
        val theme = runCatching {
            pkg?.let { p -> DocxReader.part(p, "theme").takeIf { it in p } ?: p.entries.keys.firstOrNull { it.startsWith("word/theme/") && it.endsWith(".xml") } }?.let { pkg.xml(it) }
        }.getOrNull()
        theme?.path("themeElements", "fontScheme")?.let { fs ->
            fs.path("majorFont", "latin")?.attr("typeface")?.let { themeFonts["major"] = it }
            fs.path("minorFont", "latin")?.attr("typeface")?.let { themeFonts["minor"] = it }
        }
        theme?.path("themeElements", "clrScheme")?.elements?.forEach { c ->
            val v = c.child("srgbClr")?.attr("val") ?: c.child("sysClr")?.attr("lastClr")
            v?.toLongOrNull(16)?.let { themeColors[c.localName] = it or 0xFF000000L }
        }
    }

    /** The paragraph style our model's [style] maps to in this document, as [DocxWriter] writes it. */
    fun styleIdOf(style: ParagraphStyle, customStyleId: String?): String? {
        val source = customStyleId?.let { mapped[it] ?: DocxReader.headingFromId(it) } ?: ParagraphStyle.NORMAL
        if (customStyleId != null && source == style) return customStyleId
        return ownIds[style] ?: builtinId(style)
    }

    fun mappedStyle(styleId: String): ParagraphStyle? = mapped[styleId] ?: DocxReader.headingFromId(styleId)

    fun hasStyle(id: String) = id in styles

    /** A table property (`tblBorders`, `tblCellMar`…) from a table style and the styles it is based on. */
    fun tableStyleProperty(styleId: String?, name: String): XmlElement? =
        chain(styleId).asReversed().firstNotNullOfOrNull { it.tblPr?.child(name) }

    /** The style of a cell in a table of this style; [parts] are the parts of the table it belongs to, such as "firstRow", the weakest first. */
    internal fun cellStyle(styleId: String?, parts: List<String>): CellStyle {
        val chain = chain(styleId ?: defaultTableStyle)
        val conditions = parts.flatMap { p -> chain.mapNotNull { it.parts[p] } }
        return CellStyle(
            chain.mapNotNull { it.pPr } + conditions.mapNotNull { it.child("pPr") },
            chain.mapNotNull { it.rPr } + conditions.mapNotNull { it.child("rPr") },
            chain.mapNotNull { it.tcPr } + conditions.mapNotNull { it.child("tcPr") },
        )
    }

    private fun chain(id: String?): List<Style> {
        val out = ArrayList<Style>()
        var cur = id
        val seen = HashSet<String>()
        while (cur != null && seen.add(cur)) {
            val s = styles[cur] ?: break
            out += s
            cur = s.basedOn
        }
        return out.asReversed()
    }

    private fun overlay(into: MutableMap<String, XmlElement>, el: XmlElement?) = el?.elements?.forEach { put(into, it) }

    /** Some elements hold several values; those that [e] does not give stay as they are. */
    private fun put(into: MutableMap<String, XmlElement>, e: XmlElement) {
        val below = into[e.localName]
        into[e.localName] = when {
            below == null -> e
            e.localName in COMBINED -> merged(below, e)
            // Tab stops add up; one that is not wanted any more is written as "clear".
            e.localName == "tabs" -> XmlElement(e.name, e.attributes, below.children + e.children)
            else -> e
        }
    }

    // The editor and an export in the background may ask at the same time.
    private val fragmentCache = ConcurrentHashMap<String, List<XmlElement>>()

    private fun fragments(xml: String?): List<XmlElement> {
        if (xml.isNullOrEmpty()) return emptyList()
        return fragmentCache.getOrPut(xml) {
            // Fragments use the w: prefix without declaring it; the parser does not need the declaration.
            runCatching { XmlParser.parse("<x>$xml</x>").elements }.getOrDefault(emptyList())
        }
    }

    private fun on(e: XmlElement?): Boolean? {
        e ?: return null
        val v = e.attr("val") ?: return true
        return v != "0" && v != "false" && v != "off" && v != "none"
    }

    private fun twips(v: String?): Float? = v?.toFloatOrNull()?.div(20f)

    // --- paragraphs -----------------------------------------------------------------------------

    private val paraCache = ConcurrentHashMap<ParaAttrs, ParaLook>()

    override fun paraLook(paragraph: ParaAttrs): ParaLook = paraCache.getOrPut(paragraph) { computePara(paragraph, null) }

    /** The look of a paragraph in a cell of a table with this style. */
    fun paraLook(paragraph: ParaAttrs, cell: CellStyle?): ParaLook = if (cell == null) paraLook(paragraph) else computePara(paragraph, cell)

    private fun computePara(paragraph: ParaAttrs, cell: CellStyle?): ParaLook {
        val styleId = styleIdOf(paragraph.style, paragraph.customStyleId) ?: defaultParagraphStyle
        val props = LinkedHashMap<String, XmlElement>()
        overlay(props, defaultPPr)
        cell?.pPr?.forEach { overlay(props, it) }
        val styleChain = chain(styleId)
        // What a list level says counts more than the styles, but less than the style or the paragraph that names the list.
        val list = numberingOf(paragraph, styleChain)
        val level = list?.let { numbering.level(it.id, it.level)?.pPr }
        for (s in styleChain) {
            if (s === list?.from) overlay(props, level)
            overlay(props, s.pPr)
        }
        if (list != null && list.from == null) overlay(props, level)
        fragments(paragraph.extraXml).forEach { put(props, it) }

        val ind = props["ind"]
        val left = twips(ind?.attr("start") ?: ind?.attr("left")) ?: 0f
        val right = twips(ind?.attr("end") ?: ind?.attr("right")) ?: 0f
        val first = twips(ind?.attr("hanging"))?.let { -it } ?: twips(ind?.attr("firstLine")) ?: 0f
        val sp = props["spacing"]
        val line = sp?.attr("line")?.toFloatOrNull()
        val rule = sp?.attr("lineRule") ?: "auto"
        return ParaLook(
            indentLeft = left,
            indentRight = right,
            firstLine = first,
            spaceBefore = if (sp?.attr("beforeAutospacing").let { it == "1" || it == "true" }) 14f else twips(sp?.attr("before")) ?: 0f,
            spaceAfter = if (sp?.attr("afterAutospacing").let { it == "1" || it == "true" }) 14f else twips(sp?.attr("after")) ?: 0f,
            lineMultiple = if (line != null && rule == "auto") line / 240f else null,
            lineExactPt = if (line != null && rule != "auto") line / 20f else null,
            alignment = alignmentOf(props["jc"]),
            pageBreakBefore = on(props["pageBreakBefore"]) == true,
            contextualSpacing = on(props["contextualSpacing"]) == true,
            styleId = styleId,
            rtl = on(props["bidi"]) == true,
            keepNext = on(props["keepNext"]) == true,
            fill = shade(props["shd"]),
            borders = borders(props["pBdr"]),
            tabs = tabs(props["tabs"]),
            tabEvery = tabEvery, fullBreaks = fullBreaks,
            lineAtLeast = rule == "atLeast",
            keepLines = on(props["keepLines"]) == true,
            widowControl = on(props["widowControl"]) != false,
            onGrid = on(props["snapToGrid"]) != false,
        )
    }

    /** The frame that a paragraph stands in, a `w:framePr` with what its styles and the paragraph itself say, or null. */
    internal fun frame(paragraph: ParaAttrs): XmlElement? {
        val props = LinkedHashMap<String, XmlElement>()
        for (s in chain(styleIdOf(paragraph.style, paragraph.customStyleId) ?: defaultParagraphStyle)) s.pPr?.child("framePr")?.let { put(props, it) }
        if (paragraph.extraXml?.contains("framePr") == true) fragments(paragraph.extraXml).forEach { if (it.localName == "framePr") put(props, it) }
        return props["framePr"]
    }

    /** Which way the text of a paragraph runs when it stands in a frame: 0 across, 90 downwards, 270 upwards. */
    internal fun turned(paragraph: ParaAttrs): Int {
        val own = if (paragraph.extraXml?.contains("textDirection") == true) fragments(paragraph.extraXml).lastOrNull { it.localName == "textDirection" } else null
        val all = own ?: chain(styleIdOf(paragraph.style, paragraph.customStyleId) ?: defaultParagraphStyle).lastOrNull { it.pPr?.child("textDirection") != null }?.pPr?.child("textDirection")
        return turned(all?.attr("val"))
    }

    internal fun turned(direction: String?): Int = when (direction) { "btLr", "lr" -> 270; "tbRl", "tbRlV", "rl", "rlV", "tbLrV" -> 90; else -> 0 }

    private fun tabs(e: XmlElement?): List<TabStop> {
        val stops = java.util.TreeMap<Float, TabStop>()
        for (t in e?.children("tab").orEmpty()) {
            val at = twips(t.attr("pos")) ?: continue
            val kind = when (t.attr("val")) {
                "clear" -> { stops.remove(at); continue }
                "center" -> TabStop.Kind.CENTER
                "right", "end" -> TabStop.Kind.RIGHT
                "decimal" -> TabStop.Kind.DECIMAL
                "bar" -> continue
                else -> TabStop.Kind.LEFT
            }
            val leader = when (t.attr("leader")) {
                "dot" -> '.'
                "hyphen" -> '-'
                "underscore", "heavy" -> '_'
                "middleDot" -> '\u00B7'
                else -> null
            }
            stops[at] = TabStop(at, kind, leader)
        }
        return stops.values.toList()
    }

    /** The line that [e] describes. */
    internal fun line(e: XmlElement?): BorderLine? = BorderLine.named(e?.attr("val"), (e?.attr("sz")?.toFloatOrNull() ?: 4f) / 8f, e?.let { color(it, "color", "theme") })

    /** The lines around a paragraph or a page. */
    internal fun borders(e: XmlElement?): ParaBorders? {
        fun side(vararg names: String): ParaBorder? {
            val b = names.firstNotNullOfOrNull { e?.child(it) } ?: return null
            return ParaBorder(line(b) ?: return null, (b.attr("space")?.toFloatOrNull() ?: 0f).coerceIn(0f, 31f))
        }
        return ParaBorders(side("top"), side("bottom"), side("left", "start"), side("right", "end"), side("between")).takeIf { it != ParaBorders() }
    }

    /** [own] with the values of [below] that it does not give itself. */
    private fun merged(below: XmlElement, own: XmlElement): XmlElement {
        val names = own.attributes.keys.map { it.substringAfter(':') }.toSet()
        // Each of these has two names, or takes the place of the other.
        val same = listOf(
            setOf("start", "left"), setOf("end", "right"), setOf("hanging", "firstLine"), setOf("line", "lineRule"),
            setOf("ascii", "asciiTheme"), setOf("hAnsi", "hAnsiTheme"), setOf("cs", "cstheme"), setOf("eastAsia", "eastAsiaTheme"),
        )
        val kept = below.attributes.filterKeys { k -> k.substringAfter(':').let { n -> n !in names && same.none { n in it && names.any { o -> o in it } } } }
        return XmlElement(own.name, kept + own.attributes, own.children)
    }

    override fun markStyle(paragraph: ParaAttrs): CharStyle? {
        val rPr = fragments(paragraph.extraXml).firstOrNull { it.localName == "rPr" } ?: return null
        val own = rPr.elements.filter { it.localName !in setOf("ins", "del", "moveFrom", "moveTo", "rPrChange", "rStyle") }
        return if (own.isEmpty()) null else DocxReader.styleOf(XmlElement(rPr.name, rPr.attributes, own))
    }

    override fun aligned(paragraph: ParaAttrs, alignment: Alignment): ParaAttrs {
        val plain = paragraph.copy(alignment = alignment, extraXml = ParagraphXml.without(paragraph.extraXml, "jc"))
        if (alignment != Alignment.START || (paraLook(plain).alignment ?: Alignment.START) == Alignment.START) return plain
        return plain.copy(extraXml = plain.extraXml.orEmpty() + """<w:jc w:val="left"/>""")
    }

    override fun switched(paragraph: ParaAttrs, style: CharStyle, attr: InlineAttr, on: Boolean): CharStyle {
        val next = style.with(attr, on)
        if (on || !shows(paragraph, next, attr)) return next
        val name = when (attr) {
            InlineAttr.BOLD -> "b"
            InlineAttr.ITALIC -> "i"
            InlineAttr.UNDERLINE -> "u"
            InlineAttr.STRIKE -> "strike"
        }
        val off = """<w:$name w:val="${if (attr == InlineAttr.UNDERLINE) "none" else "0"}"/>"""
        return next.copy(extraXml = ParagraphXml.without(next.extraXml, name).orEmpty() + off)
    }

    private fun alignmentOf(jc: XmlElement?): Alignment? = when (jc?.attr("val")) {
        null -> null
        "center" -> Alignment.CENTER
        "right", "end" -> Alignment.END
        "both", "distribute" -> Alignment.JUSTIFY
        else -> Alignment.START
    }

    /** The list and the level in it that a paragraph is counted in; [from] is the style that says so, or null when the paragraph does itself. */
    private class Counted(val id: String, val level: Int, val from: Style? = null)

    private fun numberingOf(paragraph: ParaAttrs, styleChain: List<Style>): Counted? {
        if (paragraph.list != paragraph.numType) return null
        if (!paragraph.numXml.isNullOrEmpty()) {
            val own = DocxNumbering.parseNumPr(paragraph.numXml)?.let { (id, l) -> Counted(id, l) }
            if (own != null || paragraph.list == ListType.NONE) return own
        } else if (paragraph.list != ListType.NONE && paragraph.numXml == null) return null
        // Headings and other styles may number their paragraphs by themselves.
        var numId: String? = null
        var ilvl: Int? = null
        var from: Style? = null
        for (s in styleChain) {
            val n = s.pPr?.child("numPr") ?: continue
            from = s
            n.child("numId")?.attr("val")?.let { numId = it }
            n.child("ilvl")?.attr("val")?.toIntOrNull()?.let { ilvl = it }
        }
        val id = numId?.takeIf { it != "0" } ?: return null
        return Counted(id, ilvl ?: styleChain.asReversed().firstNotNullOfOrNull { numbering.levelOf(id, it.id) } ?: 0, from)
    }

    override fun listLabels(paragraphs: List<ParaAttrs>): List<ListLabel?> = labelCounter().let { next -> paragraphs.map(next) }

    /** Gives the marker of every paragraph, which have to be asked for in the order of the document. */
    fun labelCounter(): (ParaAttrs) -> ListLabel? {
        val counter = numbering.Counter()
        return { p -> numberingOf(p, chain(styleIdOf(p.style, p.customStyleId) ?: defaultParagraphStyle))?.let { counter.next(it.id to it.level) } }
    }

    /** What stands between the number or bullet of a paragraph and its text. */
    fun labelSuffix(paragraph: ParaAttrs): String =
        numberingOf(paragraph, chain(styleIdOf(paragraph.style, paragraph.customStyleId) ?: defaultParagraphStyle))?.let { numbering.level(it.id, it.level)?.suffix } ?: "\t"

    /** How the number or bullet of a list paragraph looks. */
    fun labelLook(paragraph: ParaAttrs, cell: CellStyle? = null): RunLook {
        val styleId = styleIdOf(paragraph.style, paragraph.customStyleId) ?: defaultParagraphStyle
        val text = markStyle(paragraph) ?: CharStyle.PLAIN
        val list = numberingOf(paragraph, chain(styleId)) ?: return runLook(paragraph, text, cell)
        val level = numbering.level(list.id, list.level)
        // The font of a bullet only says how to read its sign.
        val own = level?.rPr?.elements?.filter { it.localName != "rFonts" || level.format != "bullet" }.orEmpty()
        return computeRun(styleId, paragraph.style, text, cell, own)
    }

    // --- runs -----------------------------------------------------------------------------------

    private val runCache = ConcurrentHashMap<Pair<String?, CharStyle>, RunLook>()

    override fun runLook(paragraph: ParaAttrs, style: CharStyle): RunLook {
        val styleId = styleIdOf(paragraph.style, paragraph.customStyleId) ?: defaultParagraphStyle
        return runCache.getOrPut(styleId to style) { computeRun(styleId, paragraph.style, style) }
    }

    /** The look of text in a cell of a table with this style. */
    fun runLook(paragraph: ParaAttrs, style: CharStyle, cell: CellStyle?): RunLook =
        if (cell == null) runLook(paragraph, style)
        else computeRun(styleIdOf(paragraph.style, paragraph.customStyleId) ?: defaultParagraphStyle, paragraph.style, style, cell)

    private fun computeRun(styleId: String?, paraStyle: ParagraphStyle, st: CharStyle, cell: CellStyle? = null, last: List<XmlElement> = emptyList()): RunLook {
        val props = LinkedHashMap<String, XmlElement>()
        overlay(props, defaultRPr)
        cell?.rPr?.forEach { overlay(props, it) }
        val known = styleId != null && styleId in styles
        chain(styleId).forEach { overlay(props, it.rPr) }
        val direct = fragments(st.extraXml)
        direct.firstOrNull { it.localName == "rStyle" }?.attr("val")?.let { rs -> chain(rs).forEach { overlay(props, it.rPr) } }
        direct.forEach { put(props, it) }
        last.forEach { put(props, it) }

        // A style the document does not define yet (a heading picked in the editor) uses our own definition.
        val builtin = if (!known) BUILTIN[paraStyle] else null
        val fonts = props["rFonts"]
        val font = fonts?.attr("ascii") ?: fonts?.attr("hAnsi")
            ?: (fonts?.attr("asciiTheme") ?: fonts?.attr("hAnsiTheme"))?.let { themeFonts[if (it.startsWith("major")) "major" else "minor"] }
        val vert = when (props["vertAlign"]?.attr("val")) {
            "superscript" -> 1
            "subscript" -> -1
            else -> 0
        }
        // What Word 2010 and later paint letters with counts before their colour.
        val fill = props["textFill"]?.let { effects.fill(plain(it)) }
        val outline = props["textOutline"]?.let { effects.line(plain(it))?.stroke() }
        val shadow = props["shadow"]?.takeIf { it.attr("blurRad") != null }?.let { effects.shadow(XmlElement("x", emptyMap(), listOf(XmlElement("effectLst", emptyMap(), listOf(XmlElement("outerShdw", it.attributes, plain(it).children)))))) }
        return RunLook(
            font = font,
            sizePt = st.sizePt ?: props["sz"]?.attr("val")?.toFloatOrNull()?.div(2f) ?: builtin?.first,
            color = (fill as? Fill.Solid)?.color ?: color(props["color"]),
            highlight = HIGHLIGHTS[props["highlight"]?.attr("val")] ?: shade(props["shd"]),
            bold = st.bold || on(props["b"]) == true || (builtin?.second == true && on(props["b"]) != false),
            italic = st.italic || on(props["i"]) == true,
            underline = st.underline || (props["u"]?.let { on(it) } == true && direct.none { it.localName == "u" }),
            hidden = on(props["vanish"]) == true,
            strike = st.strike || on(props["strike"]) == true || on(props["dstrike"]) == true,
            vertical = vert,
            caps = on(props["caps"]) == true,
            smallCaps = on(props["smallCaps"]) == true,
            language = props["lang"]?.attr("val"),
            spacingPt = props["spacing"]?.attr("val")?.toFloatOrNull()?.div(20f)?.takeIf { it in -20f..100f } ?: 0f,
            raisedPt = props["position"]?.attr("val")?.toFloatOrNull()?.div(2f)?.takeIf { it in -200f..200f } ?: 0f,
            fill = fill?.takeIf { it !is Fill.Solid && (it != Fill.None || outline != null) }, outline = outline, shadow = shadow,
            stretch = props["w"]?.attr("val")?.removeSuffix("%")?.toFloatOrNull()?.div(100f)?.takeIf { it in 0.01f..6f } ?: 1f,
        )
    }

    private val effects by lazy { LookReader(WordDrawings.palette(pkg)) { null } }

    /** The words that Word uses for the effects of letters, as drawings say them. These count what is seen through, those what is not. */
    private fun plain(e: XmlElement): XmlElement = XmlElement(
        e.localName, e.attributes.entries.associate { (k, v) -> k.substringAfter(':') to if (e.localName == "alpha" && k.endsWith("val")) (100_000 - (v.toFloatOrNull() ?: 0f).toInt()).toString() else v },
        e.children.map { if (it is XmlElement) plain(it) else it },
    )

    private fun color(e: XmlElement?): Long? = e?.let { color(it, "val", "theme") }

    /** The colour that [e] has in the attribute [name], or that of the theme which those beginning with [theme] name. */
    internal fun color(e: XmlElement, name: String, theme: String): Long? {
        e.attr(name)?.takeIf { it.length == 6 }?.toLongOrNull(16)?.let { return it or 0xFF000000L }
        val key = when (val n = e.attr(if (theme == "theme") "themeColor" else theme) ?: return null) {
            "text1", "dark1" -> "dk1"
            "text2", "dark2" -> "dk2"
            "background1", "light1" -> "lt1"
            "background2", "light2" -> "lt2"
            "hyperlink" -> "hlink"
            "followedHyperlink" -> "folHlink"
            else -> n
        }
        val plain = themeColors[key] ?: return null
        fun share(n: String) = e.attr(theme + n)?.toIntOrNull(16)?.let { 1 - it.coerceIn(0, 255) / 255.0 }
        val light = share("Tint")?.let { Palette.mix(plain, 0xFFFFFFFFL, it) } ?: plain
        return share("Shade")?.let { Palette.mix(light, 0xFF000000L, it) } ?: light
    }

    /** The colour of a ground. One with a pattern looks like a mixture of its two colours. */
    internal fun shade(e: XmlElement?): Long? {
        val pattern = e?.attr("val") ?: return e?.let { color(it, "fill", "themeFill") }
        if (pattern == "nil") return null
        val ground = color(e, "fill", "themeFill")
        val share = when {
            pattern == "clear" -> return ground
            pattern == "solid" -> 1.0
            pattern.startsWith("pct") -> (pattern.drop(3).toIntOrNull() ?: return ground).let { if (it == 12 || it == 37 || it == 62 || it == 87) it + 0.5 else it.toDouble() } / 100
            else -> 1.0 / 3
        }
        return Palette.mix(ground ?: 0xFFFFFFFFL, color(e, "color", "theme") ?: 0xFF000000L, share)
    }

    companion object {
        /** How a document looks that is made here: with the styles [DocxWriter] gives it. */
        fun ofNewDocument(): DocxFormatting {
            val out = java.io.ByteArrayOutputStream()
            DocxWriter.write(com.office.core.text.TextDocument.empty(), out)
            return DocxFormatting(ZipPackage.read(out.toByteArray()))
        }

        private val COMBINED = setOf("ind", "spacing", "rFonts", "framePr")

        /** Size and boldness of the styles the editor adds to documents that lack them (see DocxWriter). */
        private val BUILTIN = mapOf(
            ParagraphStyle.TITLE to (26f to false),
            ParagraphStyle.HEADING1 to (18f to true),
            ParagraphStyle.HEADING2 to (15f to true),
            ParagraphStyle.HEADING3 to (13f to true),
        )

        fun builtinId(style: ParagraphStyle): String? = when (style) {
            ParagraphStyle.TITLE -> "Title"
            ParagraphStyle.HEADING1 -> "Heading1"
            ParagraphStyle.HEADING2 -> "Heading2"
            ParagraphStyle.HEADING3 -> "Heading3"
            ParagraphStyle.QUOTE -> "Quote"
            ParagraphStyle.NORMAL -> null
        }

        private val HIGHLIGHTS = mapOf(
            "yellow" to 0xFFFFFF00L, "green" to 0xFF00FF00L, "cyan" to 0xFF00FFFFL, "magenta" to 0xFFFF00FFL,
            "blue" to 0xFF0000FFL, "red" to 0xFFFF0000L, "darkBlue" to 0xFF000080L, "darkCyan" to 0xFF008080L,
            "darkGreen" to 0xFF008000L, "darkMagenta" to 0xFF800080L, "darkRed" to 0xFF800000L,
            "darkYellow" to 0xFF808000L, "darkGray" to 0xFF808080L, "lightGray" to 0xFFC0C0C0L, "black" to 0xFF000000L,
        )
    }
}
