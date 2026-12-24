package com.office.core

import com.office.core.docx.DocxFormatting
import com.office.core.docx.DocxLayout
import com.office.core.docx.DocxReader
import com.office.core.docx.DocxWriter
import com.office.core.docx.LayoutItem
import com.office.core.docx.PageField
import com.office.core.docx.PaperDocument
import com.office.core.docx.PicturePlace
import com.office.core.text.Alignment
import com.office.core.text.TabStop
import com.office.core.text.TextDocument
import com.office.core.zip.ZipPackage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a Word document says about its pages: sections, headers, notes, list labels, tab stops and table styles. */
class DocxPagesTest {
    private val names = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" " +
        "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" " +
        "xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\" " +
        "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" " +
        "xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\" " +
        "xmlns:v=\"urn:schemas-microsoft-com:vml\""

    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3)

    /** A Word file with [body] and the other [parts], which are named by their file name without the ending. */
    private fun word(body: String, vararg parts: Pair<String, String>, front: String = ""): ZipPackage {
        val rels = StringBuilder()
        val types = StringBuilder()
        val files = LinkedHashMap<String, ByteArray>()
        for ((name, xml) in parts) {
            val kind = name.trimEnd { it.isDigit() }
            rels.append("<Relationship Id=\"$name\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/$kind\" Target=\"$name.xml\"/>")
            types.append("<Override PartName=\"/word/$name.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.$kind+xml\"/>")
            val root = when (kind) { "header" -> "w:hdr"; "footer" -> "w:ftr"; else -> "w:$kind" }
            files["word/$name.xml"] = "<?xml version=\"1.0\"?><$root $names>$xml</$root>".toByteArray()
        }
        files["word/media/a.png"] = png
        val all = linkedMapOf(
            "[Content_Types].xml" to ("<?xml version=\"1.0\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
                "<Default Extension=\"png\" ContentType=\"image/png\"/><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
                "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>$types</Types>").toByteArray(),
            "_rels/.rels" to ("<?xml version=\"1.0\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" " +
                "Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>").toByteArray(),
            "word/document.xml" to "<?xml version=\"1.0\"?><w:document $names>$front<w:body>$body</w:body></w:document>".toByteArray(),
            "word/_rels/document.xml.rels" to ("<?xml version=\"1.0\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">$rels" +
                "<Relationship Id=\"img\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"media/a.png\"/></Relationships>").toByteArray(),
        ) + files
        val out = ByteArrayOutputStream()
        ZipPackage.write(out, all.toList())
        return ZipPackage.read(ByteArrayInputStream(out.toByteArray()))
    }

    private fun paper(pkg: ZipPackage, doc: TextDocument = DocxReader.read(pkg)): PaperDocument = DocxLayout(pkg, DocxFormatting(pkg)).paper(doc, 595f to 842f)

    private fun p(text: String, pPr: String = "") = "<w:p><w:pPr>$pPr</w:pPr><w:r><w:t xml:space=\"preserve\">$text</w:t></w:r></w:p>"
    private fun paras(items: List<LayoutItem>) = items.filterIsInstance<LayoutItem.Para>()

    @Test fun sectionsHavePaperHeadersAndNumbersOfTheirOwn() {
        val pkg = word(
            p("One") + p("Two", "<w:sectPr><w:headerReference w:type=\"default\" r:id=\"header1\"/><w:headerReference w:type=\"first\" r:id=\"header2\"/>" +
                "<w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1440\" w:right=\"720\" w:bottom=\"-1440\" w:left=\"720\" w:header=\"400\" w:footer=\"600\" w:gutter=\"200\"/><w:titlePg/></w:sectPr>") +
                p("Three") + "<w:sectPr><w:type w:val=\"oddPage\"/><w:footerReference w:type=\"default\" r:id=\"footer1\"/><w:pgSz w:w=\"16838\" w:h=\"11906\"/>" +
                "<w:pgNumType w:fmt=\"upperRoman\" w:start=\"4\"/><w:cols w:num=\"2\" w:space=\"400\"/></w:sectPr>",
            "header1" to p("Every page"), "header2" to p("First page"),
            "footer1" to "<w:p><w:r><w:t xml:space=\"preserve\">Page </w:t></w:r><w:r><w:fldChar w:fldCharType=\"begin\"/></w:r><w:r><w:instrText> PAGE </w:instrText></w:r><w:r><w:fldChar w:fldCharType=\"separate\"/></w:r>" +
                "<w:r><w:t>7</w:t></w:r><w:r><w:fldChar w:fldCharType=\"end\"/></w:r><w:r><w:t> of </w:t></w:r><w:fldSimple w:instr=\" NUMPAGES \"><w:r><w:t>9</w:t></w:r></w:fldSimple></w:p>",
        )
        val (a, b) = paper(pkg).sections
        assertEquals(listOf("One", "Two"), paras(a.items).map { it.text })
        assertEquals(595.3f, a.page.width, 0.01f)
        assertEquals("the gutter belongs to the left margin", 46f, a.page.left, 0.01f)
        assertEquals("a negative margin only fixes the text in its place", 72f, a.page.bottom, 0.01f)
        assertEquals(20f, a.page.headerAt, 0.01f)
        assertEquals("First page", paras(a.page.header(1, first = true)).single().text)
        assertEquals("Every page", paras(a.page.header(2, first = false)).single().text)

        assertEquals("Three", paras(b.items).single().text)
        assertTrue("on its side", b.page.width > b.page.height)
        assertEquals(1, b.page.parity)
        assertEquals(4, b.page.firstNumber)
        assertEquals("IV", b.page.number(4))
        assertEquals(2, b.page.columns)
        assertEquals("the header of the section before goes on", "Every page", paras(b.page.header(4, first = false)).single().text)
        val runs = paras(b.page.footer(4, first = false)).single().runs
        assertEquals(listOf(null, PageField.NUMBER, null, PageField.COUNT), runs.map { it.field })
    }

    @Test fun footnotesKeepTheirNumbersAndTheirText() {
        val ref = { id: Int -> "<w:r><w:rPr><w:vertAlign w:val=\"superscript\"/></w:rPr><w:footnoteReference w:id=\"$id\"/></w:r>" }
        val pkg = word(
            "<w:p><w:r><w:t>Read</w:t></w:r>${ref(5)}<w:r><w:t> and write</w:t></w:r>${ref(3)}</w:p><w:p><w:r><w:t>End</w:t></w:r><w:r><w:endnoteReference w:id=\"2\"/></w:r></w:p>",
            "footnotes" to "<w:footnote w:id=\"3\">${p("Third")}</w:footnote><w:footnote w:id=\"5\"><w:p><w:r><w:footnoteRef/></w:r><w:r><w:t xml:space=\"preserve\"> Fifth</w:t></w:r></w:p></w:footnote>",
            "endnotes" to "<w:endnote w:id=\"2\">${p("Last of all")}</w:endnote>",
        )
        val doc = paper(pkg)
        val first = paras(doc.sections.single().items).first()
        assertEquals("Read1 and write2", first.text)
        assertEquals(listOf(5, 3), first.runs.mapNotNull { it.note })
        assertEquals("1 Fifth", paras(doc.notes.getValue(5)).single().text)
        assertEquals("Third", paras(doc.notes.getValue(3)).single().text)
        assertEquals("endnotes are at the end", listOf("Endi", "Last of all"), paras(doc.sections.single().items).drop(1).map { it.text })
    }

    private val numbering = "<w:abstractNum w:abstractNumId=\"0\"><w:lvl w:ilvl=\"0\"><w:start w:val=\"1\"/><w:numFmt w:val=\"decimal\"/><w:lvlText w:val=\"%1)\"/>" +
        "<w:pPr><w:ind w:left=\"720\" w:hanging=\"360\"/></w:pPr><w:rPr><w:b/><w:color w:val=\"FF0000\"/></w:rPr></w:lvl>" +
        "<w:lvl w:ilvl=\"1\"><w:start w:val=\"1\"/><w:numFmt w:val=\"lowerLetter\"/><w:suff w:val=\"space\"/><w:lvlText w:val=\"%2.\"/><w:pPr><w:ind w:left=\"1440\" w:hanging=\"360\"/></w:pPr></w:lvl></w:abstractNum>" +
        "<w:num w:numId=\"1\"><w:abstractNumId w:val=\"0\"/></w:num>"

    private fun item(text: String, level: Int = 0) = p(text, "<w:numPr><w:ilvl w:val=\"$level\"/><w:numId w:val=\"1\"/></w:numPr>")

    @Test fun listNumbersHaveTheirOwnLookAndAreCountedInCellsToo() {
        val pkg = word(
            item("A") + item("B", 1) + "<w:tbl><w:tblGrid><w:gridCol w:w=\"3000\"/></w:tblGrid><w:tr><w:tc>${item("C")}${item("D")}</w:tc></w:tr></w:tbl>" + item("E"),
            "numbering" to numbering,
        )
        val items = paper(pkg).sections.single().items
        val cell = (items.first { it is LayoutItem.Table } as LayoutItem.Table).layout.rows.single().cells.single()
        val all = paras(items).take(2) + paras(cell.items) + paras(items).drop(2)
        assertEquals(listOf("1)\t", "a. ", "2)\t", "3)\t", "4)\t"), all.map { it.label?.text })
        assertEquals(0xFFFF0000L, all.first().label!!.look.color)
        assertTrue(all.first().label!!.look.bold)
        assertFalse("the text does not look like its number", all.first().runs.single().look.bold)
        assertEquals(36f, all.first().look.indentLeft, 0.01f)
        assertEquals(-18f, all.first().look.firstLine, 0.01f)
    }

    @Test fun tabStopsOfTheStyleAndTheParagraphAddUp() {
        val pkg = word(
            p("a\tb", "<w:pStyle w:val=\"T\"/><w:tabs><w:tab w:val=\"clear\" w:pos=\"2000\"/><w:tab w:val=\"right\" w:leader=\"dot\" w:pos=\"9000\"/></w:tabs>"),
            "styles" to "<w:style w:type=\"paragraph\" w:styleId=\"T\"><w:name w:val=\"T\"/><w:pPr><w:tabs><w:tab w:val=\"left\" w:pos=\"1000\"/><w:tab w:val=\"center\" w:pos=\"2000\"/></w:tabs></w:pPr></w:style>",
        )
        val tabs = paras(paper(pkg).sections.single().items).single().look.tabs
        assertEquals(listOf(50f, 450f), tabs.map { it.at })
        assertEquals(TabStop.Kind.RIGHT, tabs.last().kind)
        assertEquals('.', tabs.last().leader)
    }

    private val tableStyle = "<w:docDefaults><w:rPrDefault><w:rPr><w:sz w:val=\"22\"/></w:rPr></w:rPrDefault></w:docDefaults>" +
        "<w:style w:type=\"table\" w:styleId=\"Base\"><w:name w:val=\"Base\"/><w:tblPr><w:tblBorders><w:top w:val=\"single\" w:sz=\"8\" w:color=\"112233\"/><w:insideH w:val=\"single\" w:sz=\"4\"/></w:tblBorders>" +
        "<w:tblCellMar><w:left w:w=\"200\" w:type=\"dxa\"/></w:tblCellMar></w:tblPr></w:style>" +
        "<w:style w:type=\"table\" w:styleId=\"Fancy\"><w:name w:val=\"Fancy\"/><w:basedOn w:val=\"Base\"/><w:pPr><w:spacing w:after=\"0\"/></w:pPr>" +
        "<w:tblStylePr w:type=\"firstRow\"><w:rPr><w:b/><w:color w:val=\"FFFFFF\"/></w:rPr><w:tcPr><w:shd w:val=\"clear\" w:fill=\"203040\"/></w:tcPr></w:tblStylePr>" +
        "<w:tblStylePr w:type=\"band1Horz\"><w:tcPr><w:shd w:val=\"clear\" w:fill=\"EEEEEE\"/></w:tcPr></w:tblStylePr>" +
        "<w:tblStylePr w:type=\"firstCol\"><w:rPr><w:i/></w:rPr></w:tblStylePr></w:style>"

    private fun table(look: String, rows: String, style: String = "Fancy") =
        "<w:tbl><w:tblPr><w:tblStyle w:val=\"$style\"/><w:tblLook $look/></w:tblPr><w:tblGrid><w:gridCol w:w=\"2000\"/><w:gridCol w:w=\"2000\"/></w:tblGrid>$rows</w:tbl>"

    private fun row(a: String, b: String, trPr: String = "") = "<w:tr><w:trPr>$trPr</w:trPr><w:tc>${p(a)}</w:tc><w:tc>${p(b)}</w:tc></w:tr>"

    @Test fun tableStylesDecideHowRowsAndColumnsLook() {
        val rows = row("Name", "Sum", "<w:tblHeader/>") + row("A", "1", "<w:cantSplit/>") + row("B", "2")
        val pkg = word(table("w:firstRow=\"1\" w:firstColumn=\"1\" w:noHBand=\"0\" w:noVBand=\"1\"", rows) + p("") + table("w:val=\"0000\"", rows), "styles" to tableStyle)
        val (styled, plain) = paper(pkg).sections.single().items.filterIsInstance<LayoutItem.Table>().map { it.layout }
        val look = { r: Int, c: Int -> paras(styled.rows[r].cells[c].items).single().runs.single().look }
        assertTrue(look(0, 1).bold)
        assertEquals(0xFFFFFFFFL, look(0, 1).color)
        assertEquals(0xFF203040L, styled.rows[0].cells[1].fill)
        assertEquals("the first row under the head is striped", 0xFFEEEEEEL, styled.rows[1].cells[1].fill)
        assertNull(styled.rows[2].cells[1].fill)
        assertTrue(look(1, 0).italic)
        assertFalse(look(1, 1).italic)
        assertEquals("from the style it is based on", 10f, styled.marginPt, 0.01f)
        assertEquals(1f, styled.rows[0].cells[0].top!!.widthPt, 0.01f)
        assertNotNull("between two rows", styled.rows[1].cells[0].bottom)
        assertNull("but not below the last", styled.rows[2].cells[0].bottom)
        assertTrue(styled.rows[0].header)
        assertTrue(styled.rows[1].whole)
        assertEquals("no space after the paragraphs of the table", 0f, paras(styled.rows[1].cells[0].items).single().look.spaceAfter, 0.01f)

        assertFalse("the head is not marked here", paras(plain.rows[0].cells[1].items).single().runs.single().look.bold)
    }

    @Test fun rowsAndCellsInContentControlsAreThere() {
        val sdt = { x: String -> "<w:sdt><w:sdtPr/><w:sdtContent>$x</w:sdtContent></w:sdt>" }
        val pkg = word("<w:tbl><w:tblGrid><w:gridCol w:w=\"2000\"/><w:gridCol w:w=\"2000\"/></w:tblGrid>${row("1", "2")}${sdt(row("3", "4"))}<w:tr>${sdt("<w:tc>${p("5")}</w:tc>")}<w:tc>${p("6")}</w:tc></w:tr></w:tbl>")
        val t = (paper(pkg).sections.single().items.first() as LayoutItem.Table).layout
        assertEquals(listOf(listOf("1", "2"), listOf("3", "4"), listOf("5", "6")), t.rows.map { r -> r.cells.map { it.text } })
    }

    private fun drawing(inside: String, cx: Int = 1270000, cy: Int = 635000, blip: String = "", xfrm: String = "") =
        "<w:drawing>$inside<wp:extent cx=\"$cx\" cy=\"$cy\"/>@<a:graphic><a:graphicData><pic:pic><pic:blipFill><a:blip r:embed=\"img\"/>$blip</pic:blipFill><pic:spPr><a:xfrm $xfrm/></pic:spPr></pic:pic></a:graphicData></a:graphic>"

    private fun inline(blip: String = "", xfrm: String = "") = drawing("<wp:inline>", blip = blip, xfrm = xfrm).replace("@", "") + "</wp:inline></w:drawing>"

    private fun floating(wrap: String, behind: Int = 0) = drawing(
        "<wp:anchor behindDoc=\"$behind\"><wp:positionH relativeFrom=\"page\"><wp:posOffset>127000</wp:posOffset></wp:positionH><wp:positionV relativeFrom=\"margin\"><wp:align>bottom</wp:align></wp:positionV>",
    ).replace("@", wrap) + "</wp:anchor></w:drawing>"

    @Test fun picturesStandInTheLineOrAtTheirOwnPlace() {
        val pkg = word(
            "<w:p><w:r><w:t>Before</w:t></w:r><w:r>${inline("<a:srcRect l=\"10000\" b=\"25000\"/>", "rot=\"5400000\"")}</w:r><w:r><w:t>after</w:t></w:r></w:p>" +
                "<w:p><w:r>${floating("<wp:wrapSquare wrapText=\"bothSides\"/>")}</w:r><w:r><w:t>Beside it</w:t></w:r></w:p>" +
                "<w:p><w:r>${floating("<wp:wrapNone/>", behind = 1)}</w:r></w:p>",
        )
        val items = paper(pkg).sections.single().items
        val first = items[0] as LayoutItem.Para
        val inLine = first.runs.single { it.picture != null }.picture!!
        assertEquals(listOf("Before", "\uFFFC", "after"), first.runs.map { it.text })
        assertNull(inLine.place)
        assertTrue(png.contentEquals(inLine.bytes))
        assertEquals("it lies on its side", 50f, inLine.shownWidth, 0.01f)
        assertEquals(100f, inLine.shownHeight, 0.01f)
        assertEquals(0.1f, inLine.view.left, 0.001f)
        assertEquals(0.25f, inLine.view.bottom, 0.001f)

        val beside = items[1] as LayoutItem.Picture
        assertEquals(PicturePlace.Wrap.SIDES, beside.place!!.wrap)
        assertEquals(PicturePlace.From.PAGE, beside.place!!.xFrom)
        assertEquals(10f, beside.place!!.x, 0.01f)
        assertEquals(Alignment.END, beside.place!!.yAlign)
        assertEquals("the text beside it stays in one piece", "Beside it", (items[2] as LayoutItem.Para).text)
        assertTrue((items[3] as LayoutItem.Picture).place!!.behind)
        assertEquals("its paragraph keeps its empty line", "", (items[4] as LayoutItem.Para).text)
        assertEquals(5, items.size)
    }

    @Test fun oldPicturesHaveTheSizeTheirStyleSays() {
        val pkg = word("<w:p><w:r><w:pict><v:shape style=\"width:120pt;height:1in\"><v:imagedata r:id=\"img\"/></v:shape></w:pict></w:r></w:p>")
        val shown = paras(paper(pkg).sections.single().items).single().runs.single().picture!!
        assertEquals(120f, shown.widthPt, 0.1f)
        assertEquals(72f, shown.heightPt, 0.1f)
        assertTrue(png.contentEquals(shown.bytes))
    }

    @Test fun aPageBreakDividesItsParagraph() {
        val br = "<w:r><w:br w:type=\"page\"/></w:r>"
        val pkg = word("<w:p><w:r><w:t>Old page</w:t></w:r>$br<w:r><w:t>New page</w:t></w:r></w:p><w:p>$br</w:p>" + p("Next"))
        val items = paper(pkg).sections.single().items
        assertEquals(listOf("Old page", "|", "New page", "", "|", "Next"), items.map { if (it is LayoutItem.Para) it.text else "|" })
    }

    @Test fun grounds() {
        fun ground(shd: String) = paras(paper(word(p("a", "<w:shd $shd/>"))).sections.single().items).single().look.fill
        assertEquals(0xFFFFFF00L, ground("w:val=\"clear\" w:color=\"auto\" w:fill=\"FFFF00\""))
        assertNull(ground("w:val=\"clear\" w:color=\"auto\" w:fill=\"auto\""))
        assertEquals("black dots on white", 0xFFE6E6E6L, ground("w:val=\"pct10\" w:color=\"auto\" w:fill=\"auto\""))
        assertEquals("black all over", 0xFF000000L, ground("w:val=\"solid\" w:color=\"auto\" w:fill=\"auto\""))
        assertEquals("half blue, half red", 0xFF800080L, ground("w:val=\"pct50\" w:color=\"0000FF\" w:fill=\"FF0000\""))
        val table = "<w:tbl><w:tblGrid><w:gridCol w:w=\"3000\"/></w:tblGrid><w:tr><w:tc><w:tcPr><w:shd w:val=\"pct25\" w:color=\"auto\" w:fill=\"FFFFFF\"/></w:tcPr>${p("x")}</w:tc></w:tr></w:tbl>"
        val cell = (paper(word(table)).sections.single().items.first() as LayoutItem.Table).layout.rows.single().cells.single()
        assertEquals("cells too", 0xFFBFBFBFL, cell.fill)
    }

    @Test fun aStyleThatNamesItsListHasTheLastWordAboutTheIndent() {
        val styles = "<w:style w:type=\"paragraph\" w:styleId=\"Base\"><w:name w:val=\"Base\"/><w:pPr><w:ind w:left=\"4000\"/></w:pPr></w:style>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"Plain\"><w:name w:val=\"Plain\"/><w:basedOn w:val=\"Base\"/><w:pPr><w:numPr><w:numId w:val=\"1\"/></w:numPr></w:pPr></w:style>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"Own\"><w:name w:val=\"Own\"/><w:basedOn w:val=\"Base\"/><w:pPr><w:numPr><w:numId w:val=\"1\"/></w:numPr><w:ind w:left=\"200\" w:hanging=\"200\"/></w:pPr></w:style>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"Later\"><w:name w:val=\"Later\"/><w:basedOn w:val=\"Plain\"/><w:pPr><w:ind w:left=\"1000\"/></w:pPr></w:style>"
        val pkg = word(listOf("Plain", "Own", "Later").joinToString("") { p(it, "<w:pStyle w:val=\"$it\"/>") } + item("Direct").replace("<w:numPr>", "<w:pStyle w:val=\"Own\"/><w:numPr>"), "numbering" to numbering, "styles" to styles)
        val all = paras(paper(pkg).sections.single().items)
        assertEquals(listOf("1)\t", "2)\t", "3)\t", "4)\t"), all.map { it.label?.text })
        assertEquals("the list, the style, the later style, and the list again where the paragraph names it", listOf(36f, 10f, 50f, 36f), all.map { it.look.indentLeft })
        assertEquals(listOf(-18f, -10f, -18f, -18f), all.map { it.look.firstLine })
    }

    @Test fun pagesHaveAColourAFrameAndRowsForTheirLines() {
        val sectPr = "<w:sectPr><w:pgBorders w:offsetFrom=\"page\" w:display=\"firstPage\" w:zOrder=\"back\"><w:top w:val=\"double\" w:sz=\"12\" w:space=\"24\" w:color=\"FF0000\"/><w:left w:val=\"nil\"/></w:pgBorders>" +
            "<w:vAlign w:val=\"center\"/><w:docGrid w:type=\"lines\" w:linePitch=\"312\"/></w:sectPr>"
        val table = "<w:tbl><w:tblGrid><w:gridCol w:w=\"3000\"/></w:tblGrid><w:tr><w:tc>${p("x")}</w:tc></w:tr></w:tbl>"
        val body = p("a") + p("b", "<w:snapToGrid w:val=\"0\"/>") + table + sectPr
        val background = "<w:background w:color=\"002060\"/>"
        val s = paper(word(body, "settings" to "<w:displayBackgroundShape/>", front = background)).sections.single()
        assertEquals(0xFF002060L, s.page.fill)
        assertEquals("the middle", 1, s.page.vAlign)
        val frame = s.page.frame!!
        assertTrue(frame.fromPaper && frame.behind && frame.roundHeader)
        assertTrue(frame.on(first = true) && !frame.on(first = false))
        assertEquals("two lines and the gap between them", listOf(1.5f, 1.5f, 1.5f), frame.lines.top!!.line.stripes)
        assertEquals(24f, frame.lines.top!!.spacePt)
        assertNull(frame.lines.left)
        assertEquals(listOf(15.6f, 0f), paras(s.items).take(2).map { it.look.gridPt })
        fun cell(doc: PaperDocument) = paras((doc.sections.single().items.first { it is LayoutItem.Table } as LayoutItem.Table).layout.rows.single().cells.single().items).single().look.gridPt
        assertEquals("not in tables", 0f, cell(paper(word(body))))
        assertEquals("unless the document says so", 15.6f, cell(paper(word(body, "settings" to "<w:compat><w:adjustLineHeightInTable/></w:compat>"))))
        assertNull("a colour that is not to be shown", paper(word(body, front = background)).sections.single().page.fill)
        assertEquals("no rows without a kind", 0f, paras(paper(word(p("a") + "<w:sectPr><w:docGrid w:linePitch=\"360\"/></w:sectPr>")).sections.single().items).single().look.gridPt)
    }

    @Test fun boxesAndListsOfAFormShowWhatIsChosen() {
        fun field(data: String, name: String) = "<w:r><w:fldChar w:fldCharType=\"begin\"><w:ffData><w:name w:val=\"x\"/>$data</w:ffData></w:fldChar></w:r><w:r><w:instrText xml:space=\"preserve\"> $name </w:instrText></w:r><w:r><w:fldChar w:fldCharType=\"end\"/></w:r>"
        val list = "<w:ddList><w:result w:val=\"1\"/><w:listEntry w:val=\"İzmir\"/><w:listEntry w:val=\"Ankara\"/></w:ddList>"
        val pkg = word(
            "<w:p><w:r><w:t xml:space=\"preserve\">a </w:t></w:r>" + field("<w:checkBox><w:sizeAuto/><w:default w:val=\"0\"/><w:checked/></w:checkBox>", "FORMCHECKBOX") +
                field("<w:checkBox><w:sizeAuto/><w:default w:val=\"0\"/></w:checkBox>", "FORMCHECKBOX") + field(list, "FORMDROPDOWN") + "<w:r><w:t xml:space=\"preserve\"> z</w:t></w:r></w:p>",
        )
        val doc = DocxReader.read(pkg)
        assertEquals("a \u2612\u2610Ankara z", doc.readableText(doc.paragraphs.single()))
        assertEquals("a \u2612\u2610Ankara z", paras(paper(pkg, doc).sections.single().items).single().text)

        // Without its end the beginning of a field would swallow the rest of the text.
        val source = doc.paragraphs.single()
        val cut = source.copy(runs = source.runs.filterIndexed { i, r -> i < 2 || r.embedId == null })
        val out = ByteArrayOutputStream()
        DocxWriter.write(doc.copy(paragraphs = listOf(cut)), out, pkg)
        val saved = ZipPackage.read(ByteArrayInputStream(out.toByteArray()))
        assertFalse("fldChar" in String(saved.bytes("word/document.xml")!!))
        assertEquals("a  z", DocxReader.read(saved).paragraphs.single().text)
    }

    @Test fun lettersCanBeRaisedAndStretched() {
        val pkg = word("<w:p><w:r><w:rPr><w:position w:val=\"-6\"/><w:w w:val=\"150\"/></w:rPr><w:t>a</w:t></w:r></w:p>")
        val look = paras(paper(pkg).sections.single().items).single().runs.single().look
        assertEquals(-3f, look.raisedPt)
        assertEquals(1.5f, look.stretch)
    }

    @Test fun capitalsFollowTheLanguageOfTheText() {
        val run = { lang: String -> "<w:r><w:rPr><w:caps/><w:lang w:val=\"$lang\"/></w:rPr><w:t>izin</w:t></w:r>" }
        val pkg = word("<w:p>${run("tr-TR")}</w:p><w:p>${run("en-GB")}</w:p>")
        assertEquals(listOf("\u0130Z\u0130N", "IZIN"), paras(paper(pkg).sections.single().items).map { it.text })
    }

    @Test fun textFilesHaveNoSpaceBetweenTheirLines() {
        val doc = com.office.core.text.PlainTextCodec.read("one\ntwo\n\nthree")
        val formatting = DocxFormatting.ofNewDocument()
        val made = DocxLayout(null, formatting).paper(doc, 612f to 792f, lines = true)
        val all = paras(made.sections.single().items)
        assertEquals(listOf("one", "two", "", "three"), all.map { it.text })
        assertTrue(all.all { it.look.spaceAfter == 0f && it.look.spaceBefore == 0f })
        assertEquals(612f, made.sections.single().page.width, 0.01f)
    }
}
