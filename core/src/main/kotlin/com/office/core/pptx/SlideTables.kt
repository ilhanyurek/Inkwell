package com.office.core.pptx

import com.office.core.docx.CellPadding
import com.office.core.docx.LayoutCell
import com.office.core.docx.LayoutItem
import com.office.core.docx.LayoutRow
import com.office.core.docx.LayoutRun
import com.office.core.docx.TableLayout
import com.office.core.drawing.Fill
import com.office.core.drawing.LookReader
import com.office.core.drawing.Palette
import com.office.core.drawing.yes
import com.office.core.text.Alignment
import com.office.core.text.BorderLine
import com.office.core.text.RunLook
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlParser

/** The paragraph as the painter of text and tables takes it. */
fun SlideParagraph.item(): LayoutItem.Para = LayoutItem.Para(
    runs = runs.filter { it.text.isNotEmpty() }.map { LayoutRun(it.text, it.look()) },
    alignment = alignment,
    emptySizePt = runs.firstOrNull()?.sizePt ?: 18f,
    label = marker?.let { LayoutRun(it.text + "\t", it.look()) },
    look = look,
    numbering = numbering, number = number, startsList = startsList,
)

fun LayoutRun.slide(ink: Long?): SlideRun = look.let { l ->
    SlideRun(
        if (l.caps) text.uppercase() else text, l.bold, l.italic, l.underline, l.sizePt, l.color ?: ink, l.font, l.strike, l.vertical, l.highlight, l.smallCaps,
        spacingPt = l.spacingPt, shadow = l.shadow, fill = l.fill, outline = l.outline,
    )
}

fun SlideRun.look() = RunLook(
    font = font ?: "Calibri", sizePt = sizePt ?: 18f, color = color, highlight = highlight, bold = bold, italic = italic, underline = underline, strike = strike, vertical = vertical, smallCaps = smallCaps,
    spacingPt = spacingPt, shadow = shadow, fill = fill, outline = outline,
)

/** Reads tables with the look that their style gives them. [styles] is the part of the file with the styles it uses. */
internal class TableReader(private val looks: LookReader, private val text: TextReader, private val styles: XmlElement?, private val lists: List<XmlElement?>) {

    private class Side(val line: BorderLine?, /** The cell itself says so, not the style of the table. */ val own: Boolean)

    private class Cell(val col: Int, val span: Int, val rows: Int, val el: XmlElement, val sides: Array<Side?>, val fill: Long?, val paint: Fill?)

    fun table(tbl: XmlElement): TableLayout {
        val pr = tbl.child("tblPr")
        val style = (pr?.child("tableStyleId")?.text()?.trim() ?: "").let { id -> styles?.children("tblStyle")?.firstOrNull { it.attr("styleId").equals(id, true) } ?: BuiltInTableStyles.find(id) }
        fun flag(n: String) = pr?.attr(n).yes()
        val columns = tbl.child("tblGrid")?.children("gridCol").orEmpty().map { (it.attr("w")?.toFloatOrNull() ?: 0f) / LookReader.EMU_PER_POINT }
        val rows = tbl.children("tr")
        val lastRow = rows.lastIndex
        val lastCol = columns.lastIndex
        val header = flag("firstRow")
        val firstCol = flag("firstCol")

        /** The parts of the style that count for a cell, the strongest first, each with where in it the cell stands: top, bottom, left, right edge. */
        fun parts(r: Int, c: Int, toRow: Int, toCol: Int): List<Pair<XmlElement, BooleanArray>> {
            if (style == null) return emptyList()
            val out = ArrayList<Pair<XmlElement, BooleanArray>>()
            fun add(name: String, top: Boolean, bottom: Boolean, left: Boolean, right: Boolean) { style.child(name)?.let { out += it to booleanArrayOf(top, bottom, left, right) } }
            val (t, b) = (r == 0) to (toRow == lastRow)
            val (l, e) = (c == 0) to (toCol == lastCol)
            if (header && r == 0 && firstCol && c == 0) add("nwCell", true, true, true, true)
            if (header && r == 0 && flag("lastCol") && e) add("neCell", true, true, true, true)
            if (flag("lastRow") && b && firstCol && c == 0) add("swCell", true, true, true, true)
            if (flag("lastRow") && b && flag("lastCol") && e) add("seCell", true, true, true, true)
            if (header && r == 0) add("firstRow", true, true, l, e)
            if (flag("lastRow") && b && lastRow > 0) add("lastRow", true, true, l, e)
            if (firstCol && c == 0) add("firstCol", t, b, true, true)
            if (flag("lastCol") && e && lastCol > 0) add("lastCol", t, b, true, true)
            if (flag("bandRow") && !(header && r == 0)) add(if ((r - (if (header) 1 else 0)) % 2 == 0) "band1H" else "band2H", true, true, l, e)
            if (flag("bandCol") && !(firstCol && c == 0)) add(if ((c - (if (firstCol) 1 else 0)) % 2 == 0) "band1V" else "band2V", t, b, true, true)
            add("wholeTbl", t, b, l, e)
            return out
        }

        // What the table as a whole is painted with is seen where its cells leave something free.
        val behind = (looks.fill(pr) ?: style?.child("tblBg")?.let { looks.fill(it.child("fill")) ?: looks.styleFill(it) })?.main
        val grid = HashMap<Pair<Int, Int>, Cell>()
        val cells = rows.mapIndexed { r, tr ->
            val row = ArrayList<Cell>()
            tr.children("tc").forEachIndexed { c, tc ->
                if (tc.attr("hMerge").yes() || tc.attr("vMerge").yes() || c > lastCol) return@forEachIndexed
                val span = (tc.attr("gridSpan")?.toIntOrNull() ?: 1).coerceIn(1, columns.size - c)
                val down = (tc.attr("rowSpan")?.toIntOrNull() ?: 1).coerceIn(1, rows.size - r)
                val parts = parts(r, c, r + down - 1, c + span - 1)
                val tcPr = tc.child("tcPr")
                val sides = arrayOfNulls<Side>(4)
                for ((i, n) in OWN.withIndex()) {
                    val own = looks.line(tcPr?.child(n))
                    if (own?.fill != null) { sides[i] = Side(own.stroke()?.let { BorderLine(it.widthPt, it.color) }, true); continue }
                    for ((part, edges) in parts) {
                        val name = if (edges[i]) EDGES[i] else if (i < 2) "insideH" else "insideV"
                        val el = part.path("tcStyle", "tcBdr", name) ?: continue
                        val styled = el.child("ln")?.let(looks::line) ?: looks.styleLine(el) ?: continue
                        val line = own?.over(styled) ?: styled
                        sides[i] = Side(line.stroke()?.let { BorderLine(it.widthPt, it.color) }, false)
                        break
                    }
                }
                val fill = looks.fill(tcPr) ?: parts.firstNotNullOfOrNull { (part, _) ->
                    val s = part.child("tcStyle")
                    looks.fill(s?.child("fill")) ?: looks.styleFill(s)
                }
                val cell = Cell(c, span, down, tc, sides, (fill?.main?.let { Palette.over(it, behind) } ?: behind)?.takeIf { it ushr 24 != 0L }, fill?.takeIf { it is Fill.Gradient || it is Fill.Image || it is Fill.Pattern })
                row += cell
                for (rr in r until r + down) for (cc in c until c + span) grid[rr to cc] = cell
            }
            row
        }
        // What one cell says itself about the line between two of them counts more than what the style says about the other.
        for ((r, row) in cells.withIndex()) for (cell in row) {
            fun agree(other: Cell?, mine: Int, theirs: Int) {
                val a = cell.sides[mine]
                val b = other?.sides?.get(theirs) ?: return
                if (a?.own != true && b.own) cell.sides[mine] = b else if (a?.own == true && !b.own) other.sides[theirs] = a
            }
            agree(grid[r to cell.col + cell.span], 3, 2)
            agree(grid[r + cell.rows to cell.col], 1, 0)
        }
        val layout = cells.mapIndexed { r, row ->
            LayoutRow(
                heightPt = rows[r].attr("h")?.toFloatOrNull()?.div(LookReader.EMU_PER_POINT), exact = false,
                cells = row.map { cell ->
                    val tcPr = cell.el.child("tcPr")
                    fun margin(n: String, default: Float) = tcPr?.attr(n)?.toFloatOrNull()?.div(LookReader.EMU_PER_POINT) ?: default
                    LayoutCell(
                        cell.col, cell.span, cell.rows, cell.fill, cell.sides[0]?.line, cell.sides[1]?.line, cell.sides[2]?.line, cell.sides[3]?.line,
                        vAlign = when (tcPr?.attr("anchor")) { "ctr" -> 1; "b" -> 2; else -> 0 },
                        items = text.paragraphs(cell.el.child("txBody"), textStyles(cell, parts(r, cell.col, r + cell.rows - 1, cell.col + cell.span - 1).map { it.first })).map { it.item() },
                        padding = CellPadding(margin("marL", 7.2f), margin("marT", 3.6f), margin("marR", 7.2f), margin("marB", 3.6f)),
                        turned = when (tcPr?.attr("vert")) { null, "horz" -> 0; "vert270" -> 270; else -> 90 }, paint = cell.paint,
                    )
                },
            )
        }
        return TableLayout(columns, layout, Alignment.START, 0f)
    }

    /** What the style of the table says about text, as a list of the kind that other text has. */
    private fun textStyles(cell: Cell, parts: List<XmlElement>): TextStyles {
        val said = parts.mapNotNull { part ->
            val t = part.child("tcTxStyle") ?: return@mapNotNull null
            val attributes = HashMap<String, String>()
            for (n in listOf("b", "i")) t.attr(n)?.let { if (it == "on") attributes[n] = "1" else if (it == "off") attributes[n] = "0" }
            val color = t.elements.firstOrNull { it.localName.endsWith("Clr") } ?: t.child("fontRef")?.elements?.firstOrNull()
            XmlElement("defPPr", emptyMap(), listOf(XmlElement("defRPr", attributes, listOfNotNull(color?.let { XmlElement("solidFill", emptyMap(), listOf(it)) }))))
        }
        val own = listOf(cell.el.path("txBody", "lstStyle"))
        return TextStyles(own + said.map { XmlElement("lst", emptyMap(), listOf(it)) } + lists, looks.palette)
    }

    private companion object {
        val OWN = listOf("lnT", "lnB", "lnL", "lnR")
        val EDGES = listOf("top", "bottom", "left", "right")
    }
}

/** The table styles every PowerPoint knows, which files may use without describing them. */
internal object BuiltInTableStyles {
    private val made = HashMap<String, XmlElement?>()

    fun find(id: String): XmlElement? = synchronized(made) {
        made.getOrPut(id.uppercase()) {
            val at = IDS.indexOfFirst { id.trim('{', '}').uppercase().startsWith(it) }
            if (at < 0) null else XmlParser.parse(style(at / 7, at % 7))
        }
    }

    private fun color(name: String, change: String = "") = "<schemeClr val=\"$name\">$change</schemeClr>"
    private fun solid(color: String) = "<solidFill>$color</solidFill>"
    private fun line(side: String, width: Int, color: String) = "<$side><ln w=\"$width\">${solid(color)}</ln></$side>"
    private fun part(name: String, text: String? = null, bold: Boolean = false, borders: String = "", fill: String? = null) =
        "<$name><tcTxStyle${if (bold) " b=\"on\"" else ""}>${text.orEmpty()}</tcTxStyle><tcStyle><tcBdr>$borders</tcBdr>${fill?.let { "<fill>${solid(it)}</fill>" }.orEmpty()}</tcStyle></$name>"

    private fun style(family: Int, accent: Int): String {
        val main = if (accent == 0) "tx1" else "accent$accent"
        val dark = if (accent == 0) "dk1" else main
        val a = color(main)
        fun tint(n: Int) = color(dark, "<tint val=\"${n * 1000}\"/>")
        fun shade(n: Int) = color(main, "<shade val=\"${n * 1000}\"/>")
        fun clear(n: Int, c: String = main) = color(c, "<alpha val=\"${n * 1000}\"/>")
        val white = color("lt1")
        val black = color("dk1")
        val outer = listOf("left", "right", "top", "bottom")
        val all = outer + listOf("insideH", "insideV")
        fun lines(sides: List<String>, c: String = a, w: Int = 12700) = sides.joinToString("") { line(it, w, c) }
        fun bands(fill: String) = part("band1H", fill = fill) + part("band1V", fill = fill)
        fun boldColumns(text: String? = null, fill: String? = null) = part("lastCol", text, true, fill = fill) + part("firstCol", text, true, fill = fill)
        // The first two families take what is behind their cells from the theme.
        val ground = if (family > 1 || accent == 0) "" else "<tblBg><fillRef idx=\"${family + 2}\">$a</fillRef></tblBg>"
        val body = when (family) {
            // No style, and those that take everything from the theme.
            0 -> if (accent == 0) part("wholeTbl", a) else part("wholeTbl", black, borders = lines(all)) + bands(clear(40)) + boldColumns() +
                part("lastRow", null, true, line("top", 25400, a)) + part("firstRow", white, true, line("bottom", 25400, white), a)
            1 -> if (accent == 0) part("wholeTbl", a, borders = lines(all)) else part("wholeTbl", white, borders = lines(outer)) + bands(clear(20, "lt1")) + boldColumns() +
                part("lastRow", null, true, line("top", 25400, white)) + part("firstRow", white, true, line("bottom", 25400, white))
            // Light 1 to 3
            2 -> part("wholeTbl", color("tx1"), borders = lines(listOf("top", "bottom"))) + bands(clear(20)) + boldColumns() +
                part("lastRow", null, true, line("top", 12700, a)) + part("firstRow", null, true, line("bottom", 12700, a))
            3 -> part("wholeTbl", color("tx1"), borders = lines(outer)) + part("band1H", borders = lines(listOf("top", "bottom"))) + part("band1V", borders = lines(listOf("left", "right"))) + boldColumns() +
                part("lastRow", null, true, line("top", 38100, a)) + part("firstRow", color("bg1"), true, fill = a)
            4 -> part("wholeTbl", a, borders = lines(all)) + bands(clear(20)) + boldColumns() +
                part("lastRow", null, true, line("top", 38100, a)) + part("firstRow", a, true, line("bottom", 25400, a))
            // Medium 1 to 4
            5 -> part("wholeTbl", black, borders = lines(outer + "insideH", color(dark)), fill = white) + bands(tint(20)) + boldColumns() +
                part("lastRow", null, true, line("top", 38100, color(dark)), white) + part("firstRow", white, true, fill = color(dark))
            6 -> part("wholeTbl", black, borders = lines(all, white), fill = tint(20)) + bands(tint(40)) + boldColumns(white, color(dark)) +
                part("lastRow", white, true, line("top", 38100, white), color(dark)) + part("firstRow", white, true, line("bottom", 38100, white), color(dark))
            7 -> part("wholeTbl", black, borders = lines(listOf("top", "bottom"), black, 25400), fill = white) + bands(color("dk1", "<tint val=\"20000\"/>")) + boldColumns(white, color(dark)) +
                part("lastRow", null, true, line("top", 38100, black), white) + part("firstRow", white, true, line("bottom", 25400, black), color(dark))
            8 -> part("wholeTbl", black, borders = lines(all, color(dark)), fill = tint(20)) + bands(tint(40)) + boldColumns() +
                part("lastRow", null, true, line("top", 25400, color(dark)), tint(20)) + part("firstRow", color(dark), true, fill = tint(20))
            // Dark 1 and 2
            9 -> if (accent == 0) part("wholeTbl", white, fill = tint(20)) + bands(tint(40)) + boldColumns(fill = tint(60)) +
                part("lastRow", null, true, line("top", 25400, white), tint(60)) + part("firstRow", null, true, line("bottom", 25400, white), black)
            else part("wholeTbl", white, fill = a) + bands(shade(60)) + boldColumns(fill = shade(60)) +
                part("lastRow", null, true, line("top", 25400, white), shade(40)) + part("firstRow", null, true, line("bottom", 25400, white), black)
            else -> part("wholeTbl", black, fill = tint(20)) + bands(tint(40)) + boldColumns() +
                part("lastRow", null, true, line("top", 38100, black), tint(20)) + part("firstRow", white, true, fill = if (accent == 0) black else color("accent${accent + 1}"))
        }
        return "<tblStyle>$ground$body</tblStyle>"
    }

    /** The beginnings of their ids: eleven families, each without an accent colour and with the six of the theme. */
    private val IDS = (
        "2D5ABB26 3C2FFA5D 284E427A 69C7853C 775DCB02 35758FB7 08FB837D " +
            "5940675A D113A9D2 18603FDC 306799F8 E269D01E 327F97BB 638B1855 " +
            "9D7B26C5 3B4B98B0 0E3FDE45 C083E6E3 D27102A9 5FD0F851 68D230F3 " +
            "7E9639D4 69012ECD 72833802 F2DE63D5 17292A2E 5A111915 912C8C85 " +
            "616DA210 BC89EF96 5DA37D80 8799B23B ED083AE6 BDBED569 E8B1032C " +
            "793D81CF B301B821 9DCAF9ED 1FECB4D8 1E171933 FABFCF23 10A1B5D5 " +
            "073A0DAA 5C22544A 21E4AEA4 F5AB1C69 00A15C55 7DF18680 93296810 " +
            "8EC20E35 6E25E649 85BE263C EB344D84 EB9631B5 74C1A8A3 2A488322 " +
            "D7AC3CCA 69CF1AB2 8A107856 0505E3EF C4B1156A 22838BEF 16D9F66E " +
            "E8034E78 125E5076 37CE84F3 D03447BB E929F9F4 8FD4443E AF606853 " +
            "5202B0CA 0660B408 - 91EBBBCC - 46F890A9 -"
        ).split(' ')
}
