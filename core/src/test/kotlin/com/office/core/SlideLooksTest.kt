package com.office.core

import com.office.core.docx.LayoutItem
import com.office.core.drawing.Fill
import com.office.core.drawing.Geometry
import com.office.core.pptx.Frame
import com.office.core.pptx.PptxReader
import com.office.core.pptx.Slide
import com.office.core.pptx.SlideChart
import com.office.core.pptx.SlideShape
import com.office.core.text.Alignment
import com.office.core.zip.ZipPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the parts of a presentation say about the look of a slide, and which of them counts. */
class SlideLooksTest {

    private val names = """xmlns:p="p" xmlns:a="a" xmlns:r="r" xmlns:c="c""""

    private fun rels(vararg all: Pair<String, String>) =
        all.withIndex().joinToString("", "<Relationships>", "</Relationships>") { (i, r) -> "<Relationship Id=\"rId${i + 1}\" Type=\"x/${r.first}\" Target=\"${r.second}\"/>" }

    private fun place(x: Int = 0, y: Int = 0, w: Int = 1270000, h: Int = 1270000, more: String = "") = "<a:xfrm$more><a:off x=\"$x\" y=\"$y\"/><a:ext cx=\"$w\" cy=\"$h\"/></a:xfrm>"

    private fun shape(look: String = "", text: String = "", ph: String = "", style: String = "", body: String = "<a:bodyPr/>", list: String = "", attributes: String = "", at: String = place()) =
        "<p:sp$attributes><p:nvSpPr><p:cNvPr id=\"7\" name=\"x\"/><p:cNvSpPr/><p:nvPr>$ph</p:nvPr></p:nvSpPr><p:spPr>$at$look</p:spPr>$style" +
            (if (text.isEmpty()) "" else "<p:txBody>$body<a:lstStyle>$list</a:lstStyle>$text</p:txBody>") + "</p:sp>"

    private fun words(t: String, pPr: String = "", rPr: String = "") = "<a:p>$pPr<a:r><a:rPr$rPr/><a:t>$t</a:t></a:r></a:p>"

    private fun solid(hex: String) = "<a:solidFill><a:srgbClr val=\"$hex\"/></a:solidFill>"

    /** A presentation of one slide with these [shapes]; [more] adds parts or takes the place of others. */
    private fun deck(
        shapes: String, slide: String = "", slideRels: Array<Pair<String, String>> = emptyArray(), layout: String = "", master: String = "", background: String = "<p:bg><p:bgRef idx=\"1001\"><a:schemeClr val=\"bg1\"/></p:bgRef></p:bg>",
        styles: String = "", map: String = "<p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr>", more: Map<String, Any> = emptyMap(),
    ): Slide {
        val parts = linkedMapOf<String, Any>(
            "_rels/.rels" to rels("officeDocument" to "ppt/presentation.xml"),
            "ppt/presentation.xml" to """<p:presentation $names><p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst><p:sldSz cx="9144000" cy="6858000"/>
                <p:defaultTextStyle><a:lvl1pPr><a:defRPr sz="1800" i="1"/></a:lvl1pPr></p:defaultTextStyle></p:presentation>""",
            "ppt/_rels/presentation.xml.rels" to rels("slide" to "slides/slide1.xml", "tableStyles" to "tableStyles.xml"),
            "ppt/slides/slide1.xml" to "<p:sld $names><p:cSld><p:spTree>$shapes</p:spTree>$slide</p:cSld>$map</p:sld>",
            "ppt/slides/_rels/slide1.xml.rels" to rels("slideLayout" to "../slideLayouts/slideLayout1.xml", *slideRels),
            "ppt/slideLayouts/slideLayout1.xml" to "<p:sldLayout $names><p:cSld><p:spTree>$layout</p:spTree></p:cSld></p:sldLayout>",
            "ppt/slideLayouts/_rels/slideLayout1.xml.rels" to rels("slideMaster" to "../slideMasters/slideMaster1.xml"),
            "ppt/slideMasters/slideMaster1.xml" to """<p:sldMaster $names><p:cSld>$background<p:spTree>$master</p:spTree></p:cSld>
                <p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/>
                <p:txStyles><p:titleStyle><a:lvl1pPr algn="ctr"><a:defRPr sz="4400"/></a:lvl1pPr></p:titleStyle>
                <p:bodyStyle><a:lvl1pPr marL="342900" indent="-342900"><a:spcBef><a:spcPct val="20000"/></a:spcBef><a:buChar char="•"/><a:defRPr sz="3200"/></a:lvl1pPr></p:bodyStyle></p:txStyles>$styles</p:sldMaster>""",
            "ppt/slideMasters/_rels/slideMaster1.xml.rels" to rels("theme" to "../theme/theme1.xml"),
            "ppt/theme/theme1.xml" to """<a:theme $names><a:themeElements><a:clrScheme><a:dk1><a:srgbClr val="101010"/></a:dk1><a:lt1><a:srgbClr val="FEFEFE"/></a:lt1><a:dk2><a:srgbClr val="222222"/></a:dk2><a:lt2><a:srgbClr val="EEEEEE"/></a:lt2>
                <a:accent1><a:srgbClr val="4472C4"/></a:accent1><a:accent2><a:srgbClr val="ED7D31"/></a:accent2></a:clrScheme>
                <a:fontScheme><a:majorFont><a:latin typeface="Georgia"/></a:majorFont><a:minorFont><a:latin typeface="Verdana"/></a:minorFont></a:fontScheme>
                <a:fmtScheme><a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:gradFill><a:gsLst><a:gs pos="0"><a:schemeClr val="phClr"/></a:gs><a:gs pos="100000"><a:srgbClr val="FFFFFF"/></a:gs></a:gsLst><a:lin ang="5400000"/></a:gradFill></a:fillStyleLst>
                <a:lnStyleLst><a:ln w="12700"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln></a:lnStyleLst>
                <a:bgFillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:blipFill><a:blip r:embed="rId1"/><a:stretch/></a:blipFill></a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>""",
            "ppt/theme/_rels/theme1.xml.rels" to rels("image" to "../media/ground.png"),
            "ppt/media/ground.png" to "GROUND", "ppt/media/picture.png" to "PICTURE",
        )
        parts.putAll(more)
        return PptxReader.read(ZipPackage(parts.mapValues { (it.value as? ByteArray) ?: it.value.toString().toByteArray() })).slides.single()
    }

    private fun Slide.box(i: Int = 0) = shapes.filterIsInstance<SlideShape.TextBox>()[i]
    private fun Slide.figure(i: Int = 0) = shapes.filterIsInstance<SlideShape.Figure>()[i]

    private val accent = """<p:style><a:lnRef idx="1"><a:schemeClr val="accent2"/></a:lnRef><a:fillRef idx="1"><a:schemeClr val="accent1"/></a:fillRef><a:effectRef idx="0"><a:schemeClr val="accent1"/></a:effectRef><a:fontRef idx="major"><a:schemeClr val="lt1"/></a:fontRef></p:style>"""

    @Test fun textTakesItsLookFromTheNearestPlaceThatSaysSomething() {
        val master = shape(ph = "<p:ph type=\"title\"/>", text = words("Click")) + shape(ph = "<p:ph type=\"body\" idx=\"1\"/>", text = words("Click"))
        val layout = shape(look = "<a:noFill/>", ph = "<p:ph type=\"title\"/>", text = words("Click"), list = "<a:lvl1pPr><a:defRPr b=\"1\"/></a:lvl1pPr>", at = place(100, 200, 300, 400)) + shape(ph = "<p:ph idx=\"1\"/>", text = words("Click"))
        val s = deck(
            shape(ph = "<p:ph type=\"title\"/>", text = words("Title"), style = accent, at = "") + shape(ph = "<p:ph idx=\"1\"/>", text = words("Body") + words("small", rPr = " sz=\"1200\" spc=\"-150\"")) + shape(text = words("Loose")),
            layout = layout, master = master,
        )
        val title = s.box(0)
        assertTrue(title.isTitle)
        assertEquals("the place comes from the layout", Frame(100, 200, 300, 400), title.frame)
        assertEquals("the style of the shape counts more than its layout", Fill.Solid(0xFF4472C4), title.look.fill)
        assertEquals(0xFFED7D31, title.look.stroke?.color)
        title.paragraphs[0].let { p ->
            assertEquals(Alignment.CENTER, p.alignment)
            val r = p.runs[0]
            assertEquals(listOf(44f, true, "Georgia", 0xFFFEFEFE), listOf(r.sizePt, r.bold, r.font, r.color))
            assertFalse("the text for loose shapes says nothing about places of the layout", r.italic)
        }
        val body = s.box(1).paragraphs
        assertEquals("•", body[0].marker?.text)
        assertEquals(listOf(27f, -27f), listOf(body[0].look.indentLeft, body[0].look.firstLine))
        assertEquals("nothing above the first line", 0f, body[0].look.spaceBefore)
        assertEquals(12f * 1.2f * 0.2f, body[1].look.spaceBefore, 0.01f)
        assertEquals(listOf(32f, false, -1.5f), listOf(body[0].runs[0].sizePt, body[0].runs[0].italic, body[1].runs[0].spacingPt))
        val loose = s.box(2).paragraphs[0]
        assertTrue(loose.runs[0].italic && loose.marker == null)
        assertTrue("what the master and the layout leave open is not shown", s.backdrop.isEmpty())
    }

    @Test fun numbersGoOnAndBeginAnew() {
        fun item(t: String, level: Int = 0, more: String = "") = words(t, "<a:pPr lvl=\"$level\"><a:buAutoNum type=\"arabicPeriod\"$more/></a:pPr>")
        val s = deck(shape(text = item("a") + item("b") + item("b1", 1) + item("b2", 1) + item("c") + words("no number") + item("again") + item("from five", 0, " startAt=\"5\"")))
        assertEquals(listOf("1.", "2.", "1.", "2.", "3.", null, "1.", "5."), s.box().paragraphs.map { it.marker?.text })
        fun one(type: String, n: Int) = deck(shape(text = words("x", "<a:pPr><a:buAutoNum type=\"$type\" startAt=\"$n\"/></a:pPr>"))).box().paragraphs[0].marker?.text
        assertEquals(listOf("(c)", "IV.", "ii)", "B", "7-"), listOf(one("alphaLcParenBoth", 3), one("romanUcPeriod", 4), one("romanLcParenR", 2), one("alphaUcPlain", 2), one("arabic1Minus", 7)))
        assertEquals("a sign of Wingdings is one that every font has", "➢", deck(shape(text = words("x", "<a:pPr><a:buFont typeface=\"Wingdings\"/><a:buChar char=\"Ø\"/></a:pPr>"))).box().paragraphs[0].marker?.text)
    }

    @Test fun coloursAreChangedTheWayTheFileSays() {
        fun fill(changes: String, base: String = "accent1") = (deck(shape("<a:solidFill><a:schemeClr val=\"$base\">$changes</a:schemeClr></a:solidFill>")).figure().look.fill as Fill.Solid).color
        fun near(message: String, wanted: Long, is_: Long) = assertTrue(message + ": %08X is not %08X".format(is_, wanted), listOf(0, 8, 16, 24).all { kotlin.math.abs((wanted ushr it and 0xFF) - (is_ ushr it and 0xFF)) <= 2 })
        near("darker 25 %", 0xFF2F5597, fill("<a:lumMod val=\"75000\"/>"))
        near("lighter 80 %", 0xFFDAE3F3, fill("<a:lumMod val=\"20000\"/><a:lumOff val=\"80000\"/>"))
        near("half seen through", 0x804472C4, fill("<a:alpha val=\"50000\"/>"))
        near("shades are made in linear light", 0xFF375DA1, fill("<a:shade val=\"65000\"/>"))
        near("names go through the map of the master", 0xFF101010, fill("", "tx1"))
    }

    @Test fun backgroundsOfTheThemeAndHolesToThem() {
        val ground = "<p:bg><p:bgRef idx=\"1002\"><a:schemeClr val=\"bg1\"/></p:bgRef></p:bg>"
        val s = deck(shape(attributes = " useBgFill=\"1\"", look = "<a:prstGeom prst=\"roundRect\"/>", style = accent) + shape("<a:grpFill/>"), background = ground)
        val fill = s.background as Fill.Image
        assertEquals("the picture is one of the theme, not of the master", "ppt/media/ground.png", fill.path)
        assertNull("pulled to the size of the slide", fill.tile)
        assertEquals(Fill.Behind, s.figure().look.fill)
        assertEquals("a shape without colours is not there", 1, s.shapes.size)
        // Colours the slide turns around are turned around in the background of the master, too.
        val dark = deck("", map = "<p:clrMapOvr><a:overrideClrMapping bg1=\"dk1\" tx1=\"lt1\" bg2=\"dk2\" tx2=\"lt2\" accent1=\"accent1\"/></p:clrMapOvr>")
        assertEquals(Fill.Solid(0xFF101010), dark.background)
    }

    @Test fun picturesLaidSideBySideAndColoursSeenThrough() {
        val image = arrayOf("image" to "../media/picture.png")
        val s = deck(
            shape("<a:blipFill><a:blip r:embed=\"rId2\"/></a:blipFill>") +
                "<p:pic><p:nvPicPr><p:cNvPr id=\"3\" name=\"\"/><p:nvPr/></p:nvPicPr><p:blipFill><a:blip r:embed=\"rId2\"><a:clrChange><a:clrFrom><a:srgbClr val=\"FFFFFF\"/></a:clrFrom><a:clrTo><a:srgbClr val=\"FFFFFF\"><a:alpha val=\"0\"/></a:srgbClr></a:clrTo></a:clrChange></a:blip><a:srcRect l=\"25000\"/><a:stretch><a:fillRect/></a:stretch></p:blipFill><p:spPr>${place()}</p:spPr></p:pic>",
            slideRels = image,
        )
        assertNotNull((s.figure().look.fill as Fill.Image).tile)
        val pic = s.shapes.filterIsInstance<SlideShape.Picture>().single()
        assertEquals(0xFFFFFFFF, pic.changes.clear)
        assertEquals(0.25f, pic.cut.left)
    }

    @Test fun formControlsAndOldObjectsShowTheirPictures() {
        val control = """<p:controls><mc:AlternateContent xmlns:mc="mc"><mc:Choice Requires="v"><p:control spid="_x0000_s1026" name="Label1" r:id="rId9"/></mc:Choice>
            <mc:Fallback><p:control name="Label1" r:id="rId9"><p:pic><p:nvPicPr><p:cNvPr id="0" name=""/><p:nvPr/></p:nvPicPr><p:blipFill><a:blip r:embed="rId2"/></p:blipFill><p:spPr>${place(5, 6, 7, 8)}</p:spPr></p:pic></p:control></mc:Fallback></mc:AlternateContent>
            <p:control spid="_x0000_s1027" name="Old" r:id="rId9"/></p:controls>"""
        val old = """<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id="4" name=""/><p:nvPr/></p:nvGraphicFramePr><p:xfrm><a:off x="1" y="2"/><a:ext cx="3" cy="4"/></p:xfrm><a:graphic><a:graphicData uri="ole"><p:oleObj spid="_x0000_s1027"/></a:graphicData></a:graphic></p:graphicFrame>"""
        val s = deck(
            old, slide = control, slideRels = arrayOf("image" to "../media/picture.png", "vmlDrawing" to "../drawings/vml1.vml"),
            more = mapOf(
                "ppt/drawings/vml1.vml" to "<xml xmlns:v=\"v\" xmlns:o=\"o\"><v:shape id=\"_x0000_s1027\" style='position:absolute;left:1in;top:36pt;width:72pt;height:0.5in'><v:imagedata o:relid=\"rId1\"/></v:shape></xml>",
                "ppt/drawings/_rels/vml1.vml.rels" to rels("image" to "../media/picture.png"),
            ),
        )
        assertEquals(listOf(Frame(1, 2, 3, 4), Frame(5, 6, 7, 8), Frame(914400, 457200, 914400, 457200)), s.shapes.map { (it as SlideShape.Picture).frame })
    }

    @Test fun shapesTurnedByGroupsAndCameras() {
        val rev = "<a:prstGeom prst=\"rect\"/>${solid("FF0000")}<a:scene3d><a:camera prst=\"orthographicFront\"><a:rot lat=\"0\" lon=\"0\" rev=\"5400000\"/></a:camera></a:scene3d>"
        assertEquals("a camera that turns to the right shows the shape turned to the left", 270f, deck(shape(rev)).figure().frame.turned)
        val group = """<p:grpSp><p:nvGrpSpPr><p:cNvPr id="2" name=""/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm flipH="1"><a:off x="1000" y="0"/><a:ext cx="2000" cy="1000"/><a:chOff x="0" y="0"/><a:chExt cx="200" cy="100"/></a:xfrm>${solid("00FF00")}</p:grpSpPr>
            ${shape("<a:grpFill/>", at = place(0, 0, 50, 50, " rot=\"1800000\""))}</p:grpSp>"""
        val inside = deck(group).figure()
        assertEquals(Fill.Solid(0xFF00FF00), inside.look.fill)
        assertEquals("mirrored to the other side and turned the other way", Frame(2500, 0, 500, 500, 330f, true, false), inside.frame)
        // Something that stands on its end in a group that is pulled wide gets higher, not wider.
        assertEquals(Frame(50, -50, 100, 200, 90f), Frame(0, 0, 100, 100, 90f).inside(Frame(0, 0, 200, 100), Frame(0, 0, 100, 100)))
    }

    @Test fun tablesShowWhatIsBehindTheirCells() {
        fun cell(t: String, pr: String = "<a:tcPr/>") = "<a:tc><a:txBody><a:bodyPr/><a:lstStyle/>${words(t)}</a:txBody>$pr</a:tc>"
        fun table(pr: String, cells: String) = """<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id="4" name=""/><p:nvPr/></p:nvGraphicFramePr><p:xfrm><a:off x="0" y="0"/><a:ext cx="2540000" cy="370840"/></p:xfrm>
            <a:graphic><a:graphicData uri="table"><a:tbl>$pr<a:tblGrid><a:gridCol w="1270000"/><a:gridCol w="1270000"/></a:tblGrid><a:tr h="370840">$cells</a:tr></a:tbl></a:graphicData></a:graphic></p:graphicFrame>"""
        fun read(pr: String, cells: String) = deck(table(pr, cells)).shapes.filterIsInstance<SlideShape.Table>().single().layout.rows[0].cells
        val own = read("<a:tblPr firstRow=\"1\">${solid("0070C0")}<a:tableStyleId>{5C22544A-7EE6-4342-B048-85BDC9FD1C3A}</a:tableStyleId></a:tblPr>", cell("1", "<a:tcPr><a:noFill/></a:tcPr>") + cell("2", "<a:tcPr vert=\"vert270\">${solid("123456")}</a:tcPr>"))
        assertEquals("the table itself is painted", listOf(0xFF0070C0, 0xFF123456), own.map { it.fill })
        assertEquals(listOf(0, 270), own.map { it.turned })
        assertEquals("the text of a head row is white and bold", listOf(0xFFFEFEFE, true), (own[0].items[0] as LayoutItem.Para).runs[0].look.let { listOf(it.color, it.bold) })
        // Bands that one sees through lie on the colour of the theme.
        val themed = read("<a:tblPr bandRow=\"1\"><a:tableStyleId>{D113A9D2-9D6B-4929-AA2D-F23B5EE8CBE7}</a:tableStyleId></a:tblPr>", cell("1") + cell("2"))
        assertEquals(255L, themed[0].fill!! ushr 24)
    }

    @Test fun chartsWithColoursOfTheirOwn() {
        val chart = """<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id="4" name=""/><p:nvPr/></p:nvGraphicFramePr><p:xfrm><a:off x="0" y="0"/><a:ext cx="2540000" cy="1270000"/></p:xfrm><a:graphic><a:graphicData uri="chart"><c:chart r:id="rId2"/></a:graphicData></a:graphic></p:graphicFrame>"""
        fun part(ser: String) = "<c:chartSpace $names><c:chart><c:plotArea><c:barChart><c:barDir val=\"col\"/><c:ser><c:idx val=\"0\"/><c:order val=\"0\"/>$ser</c:ser><c:axId val=\"1\"/><c:axId val=\"2\"/></c:barChart><c:catAx><c:axId val=\"1\"/></c:catAx><c:valAx><c:axId val=\"2\"/></c:valAx></c:plotArea></c:chart></c:chartSpace>"
        val values = "<c:val><c:numLit><c:ptCount val=\"4\"/>" + listOf("8.2", "3.2", "1.4", "1.2").withIndex().joinToString("") { (i, v) -> "<c:pt idx=\"$i\"><c:v>$v</c:v></c:pt>" } + "</c:numLit></c:val>"
        val s = deck(
            chart, slideRels = arrayOf("chart" to "../charts/chart1.xml"),
            more = mapOf(
                "ppt/charts/chart1.xml" to part(values), "ppt/charts/_rels/chart1.xml.rels" to rels("themeOverride" to "../theme/themeOverride1.xml"),
                "ppt/theme/themeOverride1.xml" to "<a:themeOverride xmlns:a=\"a\"><a:clrScheme><a:accent1><a:srgbClr val=\"00B050\"/></a:accent1></a:clrScheme></a:themeOverride>",
            ),
        )
        val c = s.shapes.filterIsInstance<SlideShape.Chart>().single().chart
        assertEquals(Fill.Solid(0xFF00B050), c.groups[0].series[0].fill)
        assertEquals(listOf(8.2, 3.2, 1.4, 1.2), c.groups[0].series[0].values)
        fun steps(most: Int): SlideChart.Scale = c.scale(false, most)
        assertEquals("room for many numbers", listOf(0.0, 9.0, 1.0), steps(11).let { listOf(it.from, it.to, it.step) })
        assertEquals("room for few", listOf(0.0, 10.0, 5.0), steps(3).let { listOf(it.from, it.to, it.step) })
    }

    /** The chart that a file with these parts describes. */
    private fun chart(inside: String, plot: String = "", ser: String = "", series: Int = 1, kind: String = "barChart", front: String = "", behind: String = ""): SlideChart {
        val frame = "<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id=\"4\" name=\"\"/><p:nvPr/></p:nvGraphicFramePr><p:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"2540000\" cy=\"1270000\"/></p:xfrm><a:graphic><a:graphicData uri=\"chart\"><c:chart r:id=\"rId2\"/></a:graphicData></a:graphic></p:graphicFrame>"
        val all = (0 until series).joinToString("") { i ->
            "<c:ser><c:idx val=\"$i\"/><c:order val=\"$i\"/><c:tx><c:strRef><c:strCache><c:pt idx=\"0\"><c:v>Series ${i + 1}</c:v></c:pt></c:strCache></c:strRef></c:tx>$ser" +
                "<c:cat><c:strLit><c:ptCount val=\"2\"/><c:pt idx=\"0\"><c:v>one</c:v></c:pt><c:pt idx=\"1\"><c:v>two</c:v></c:pt></c:strLit></c:cat><c:val><c:numLit><c:ptCount val=\"2\"/><c:pt idx=\"0\"><c:v>4.3</c:v></c:pt><c:pt idx=\"1\"><c:v>5</c:v></c:pt></c:numLit></c:val></c:ser>"
        }
        val part = "<c:chartSpace $names>$front<c:chart>$inside<c:plotArea>$plot<c:$kind>$all<c:axId val=\"1\"/><c:axId val=\"2\"/></c:$kind><c:catAx><c:axId val=\"1\"/></c:catAx><c:valAx><c:axId val=\"2\"/><c:majorGridlines/></c:valAx>$behind</c:plotArea></c:chart></c:chartSpace>"
        return deck(frame, slideRels = arrayOf("chart" to "../charts/chart1.xml"), more = mapOf("ppt/charts/chart1.xml" to part)).shapes.filterIsInstance<SlideShape.Chart>().single().chart
    }

    private fun manual(vararg all: Pair<String, String>) = "<c:layout><c:manualLayout>" + all.joinToString("") { (n, v) -> "<c:$n val=\"$v\"/>" } + "</c:manualLayout></c:layout>"

    @Test fun chartsHaveTheTitleThatTheProgramGivesThem() {
        assertNull(chart("").title)
        chart("<c:title/>").title!!.let { t ->
            assertEquals("Series 1", t.text)
            assertEquals("large and bold where nothing is said", 18f to true, t.runs[0].sizePt to t.runs[0].bold)
        }
        assertEquals("Chart Title", chart("<c:title/>", series = 2).title!!.text)
        assertEquals("the only series, if its name was not taken away", "Series 1", chart("<c:autoTitleDeleted val=\"0\"/>").title!!.text)
        assertNull(chart("<c:autoTitleDeleted val=\"1\"/>").title)
        assertNull(chart("<c:autoTitleDeleted val=\"0\"/>", series = 2).title)
        val said = "<c:title><c:tx><c:rich><a:p><a:pPr><a:defRPr sz=\"1400\" b=\"0\"/></a:pPr><a:r><a:t>Mine</a:t></a:r></a:p></c:rich></c:tx>${manual("xMode" to "edge", "yMode" to "edge", "x" to "0.25", "y" to "3E-2")}<c:overlay val=\"1\"/><c:spPr>${solid("FF0000")}</c:spPr></c:title>"
        chart(said).let { c ->
            assertEquals(Triple("Mine", 14f, false), c.title!!.let { Triple(it.text, it.runs[0].sizePt, it.runs[0].bold) })
            assertEquals(listOf(0.25f, 0.03f, null, null), c.titlePlace.run { listOf(x, y, width, height) })
            assertTrue(c.titlePlace.over && !c.titlePlace.whole)
            assertEquals(Fill.Solid(0xFFFF0000), c.titleLook.fill)
        }
    }

    @Test fun partsOfAChartAtPlacesOfTheirOwn() {
        val c = chart(
            "<c:style val=\"99\"/>", plot = manual("layoutTarget" to "inner", "xMode" to "edge", "yMode" to "edge", "wMode" to "edge", "x" to "0.2", "y" to "0.1", "w" to "0.7", "h" to "0.5"),
            behind = "<c:dTable><c:showHorzBorder val=\"1\"/><c:showVertBorder val=\"0\"/><c:showKeys/></c:dTable>",
        )
        assertEquals("the width reaches to an edge here", listOf(0.2f, 0.1f, 0.5f, 0.5f), c.plotPlace.run { listOf(x, y, width, height) }.map { Math.round(it!! * 100) / 100f })
        assertTrue(c.plotPlace.inner && c.plotPlace.whole)
        assertEquals(listOf(true, false, false, true), c.table!!.run { listOf(rows, columns, outline, keys) })
        assertNull("a distance from a place that is not known", chart("", plot = manual("x" to "0.1", "y" to "0.1")).plotPlace.x)
        assertEquals(0xFF868686, c.valueAxis.grid!!.color)
        assertNull(c.categoryAxis.grid)
        assertEquals(true to false, c.valueAxis.ticks)
    }

    @Test fun shadesOfOneColourForAStyle() {
        fun fills(style: Int, n: Int) = chart("", series = n, front = "<c:style val=\"$style\"/>").groups[0].series.map { it.fill!!.main!! }
        assertEquals("the colours of the theme", listOf(0xFF4472C4, 0xFFED7D31), fills(2, 2))
        val (dark, plain, light) = fills(3, 3)
        assertEquals(0xFF4472C4, plain)
        fun sum(c: Long) = (c shr 16 and 0xFF) + (c shr 8 and 0xFF) + (c and 0xFF)
        assertTrue("%X %X".format(dark, light), sum(dark) < sum(plain) - 60 && sum(light) > sum(plain) + 60)
        assertTrue("greys", fills(1, 2).all { c -> (c shr 16 and 0xFF) == (c and 0xFF) })
    }

    @Test fun labelsOfSinglePoints() {
        fun show(what: String) = listOf("Val", "CatName", "SerName", "Percent").joinToString("") { "<c:show$it val=\"${if (it == what) 1 else 0}\"/>" }
        val own = "<c:dLbl><c:idx val=\"0\"/>${manual("x" to "0.1", "y" to "-0.2")}<c:tx><c:rich><a:p><a:fld type=\"VALUE\"><a:t>[VALUE]</a:t></a:fld></a:p><a:p><a:r><a:rPr sz=\"700\"/><a:t>mine</a:t></a:r></a:p></c:rich></c:tx>${show("Val")}</c:dLbl>"
        val s = chart("", ser = "<c:dPt><c:idx val=\"1\"/><c:explosion val=\"20\"/><c:spPr><a:ln><a:noFill/></a:ln></c:spPr></c:dPt><c:dLbls>$own<c:dLbl><c:idx val=\"1\"/><c:delete val=\"1\"/></c:dLbl>${show("SerName")}<c:showLeaderLines val=\"1\"/></c:dLbls>").groups[0].series[0]
        s.label(0)!!.let { l ->
            assertEquals(listOf("VALUE", null, null), l.words!!.map { it.field })
            assertEquals(listOf("[VALUE]", "\n", "mine"), l.words!!.map { it.text })
            assertEquals(listOf(0.1f, -0.2f, 7f), listOf(l.right, l.down, l.text.sizePt))
            assertTrue(l.leaders)
        }
        assertNull("taken away", s.label(1))
        assertTrue("all others", s.label(2)!!.series)
        assertEquals(mapOf(1 to 0.2f), s.apart)
        assertTrue("a line that is not to be seen", 1 in s.edges && s.edges[1] == null)
        assertNull("a series without labels does not take those of the group", chart("", ser = "<c:dLbls><c:delete val=\"1\"/></c:dLbls>").groups[0].series[0].label(0))
    }

    @Test fun aDiagramWithoutADrawingShowsItsPointsInBoxes() {
        fun point(id: String, text: String, type: String = "") = "<dgm:pt modelId=\"$id\"$type><dgm:prSet/><dgm:spPr/><dgm:t><a:bodyPr/><a:lstStyle/>${if (text.isEmpty()) "<a:p/>" else words(text)}</dgm:t></dgm:pt>"
        fun link(from: String, to: String, order: Int) = "<dgm:cxn modelId=\"$from$to\" srcId=\"$from\" destId=\"$to\" srcOrd=\"$order\" destOrd=\"0\"/>"
        val model = "<dgm:dataModel xmlns:dgm=\"dgm\" xmlns:a=\"a\"><dgm:ptLst>${point("0", "", " type=\"doc\"")}${point("2", "Second")}${point("1", "First")}${point("3", "Below")}${point("9", "", " type=\"parTrans\"")}</dgm:ptLst>" +
            "<dgm:cxnLst>${link("0", "2", 1)}${link("0", "1", 0)}${link("1", "3", 0)}<dgm:cxn type=\"presOf\" modelId=\"p\" srcId=\"1\" destId=\"9\" srcOrd=\"0\"/></dgm:cxnLst></dgm:dataModel>"
        val frame = """<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id="4" name=""/><p:nvPr/></p:nvGraphicFramePr><p:xfrm><a:off x="1000" y="1000"/><a:ext cx="4000" cy="1200"/></p:xfrm><a:graphic><a:graphicData uri="diagram"><dgm:relIds xmlns:dgm="dgm" r:dm="rId2" r:lo="rId3" r:qs="rId4" r:cs="rId5"/></a:graphicData></a:graphic></p:graphicFrame>"""
        val s = deck(frame, slideRels = arrayOf("diagramData" to "../diagrams/data1.xml"), more = mapOf("ppt/diagrams/data1.xml" to model))
        val boxes = s.shapes.map { it as SlideShape.TextBox }
        assertEquals(listOf("First\nBelow", "Second"), boxes.map { it.text })
        assertEquals("side by side", boxes[0].frame.y, boxes[1].frame.y)
        assertTrue(boxes[0].frame.x == 1000L && boxes[1].frame.let { it.x + it.width } in 4990..5000 && boxes[0].frame.let { it.x + it.width } < boxes[1].frame.x)
        assertEquals(listOf(null, "•"), boxes[0].paragraphs.map { it.marker?.text })
        assertEquals(0xFFFEFEFE, boxes[0].paragraphs[0].runs[0].color)
    }

    @Test fun whatIsHiddenOrEmptyIsNotShown() {
        val s = deck(
            shape(solid("FF0000")).replace("name=\"x\"", "name=\"x\" hidden=\"1\"") + shape(ph = "<p:ph type=\"dt\"/>", text = "<a:p/>") + shape(ph = "<p:ph type=\"body\" idx=\"1\"/>", text = "<a:p/>"),
            layout = shape(ph = "<p:ph type=\"ftr\" idx=\"11\"/>", text = words("Footer of the layout")) + shape(solid("00FF00")), master = shape(solid("0000FF")),
        )
        assertEquals("the empty place for text can be written into", listOf(""), s.shapes.map { (it as SlideShape.TextBox).text })
        assertEquals("the master lies behind the layout", listOf(0xFF0000FF, 0xFF00FF00), s.backdrop.map { (it as SlideShape.Figure).look.fill?.main })
        assertFalse(s.hidden)
    }

    @Test fun lettersWithShadowsColoursAndLines() {
        val shadow = "<a:effectLst><a:outerShdw blurRad=\"38100\" dist=\"38100\" dir=\"2700000\"><a:srgbClr val=\"000000\"><a:alpha val=\"40000\"/></a:srgbClr></a:outerShdw></a:effectLst>"
        val colours = "<a:gradFill><a:gsLst><a:gs pos=\"0\"><a:srgbClr val=\"FF0000\"/></a:gs><a:gs pos=\"100000\"><a:srgbClr val=\"0000FF\"/></a:gs></a:gsLst><a:lin ang=\"5400000\"/></a:gradFill>"
        fun run(inside: String, list: String = "", look: String = "<a:noFill/>") =
            deck(shape(look, "<a:p><a:r><a:rPr>$inside</a:rPr><a:t>x</a:t></a:r></a:p>", list = "<a:lvl1pPr><a:defRPr>$list</a:defRPr></a:lvl1pPr>")).box().paragraphs[0].runs[0]

        val r = run("<a:ln w=\"25400\">${solid("00FF00")}</a:ln>$colours$shadow")
        assertEquals(2f, r.outline!!.widthPt, 0.01f)
        assertEquals(0xFF00FF00, r.outline!!.color)
        assertEquals(listOf(0f to 0xFFFF0000, 1f to 0xFF0000FF), (r.fill as Fill.Gradient).stops)
        assertEquals("3 points to the lower right", 2.12f, r.shadow!!.downPt, 0.01f)
        assertEquals(0x66000000L, r.shadow!!.color)

        assertNotNull("the style says so", run("", shadow).shadow)
        assertNull("the text says that it has none", run("<a:effectLst/>", shadow).shadow)
        assertNull("a colour in place of the colours of the style", run(solid("112233"), colours).fill)
        assertEquals("only lines", Fill.None, run("<a:ln w=\"25400\">${solid("00FF00")}</a:ln><a:noFill/>").fill)
        assertNull(run("<a:ln w=\"25400\"><a:noFill/></a:ln>").outline)

        assertNotNull("the shadow of a box without a ground is that of its text", run("", look = "<a:noFill/>$shadow").shadow)
        assertNull("that of a box with one is not", run("", look = solid("FFFFFF") + shadow).shadow)
        val flat = deck(shape(solid("FFFFFF") + shadow.replace("dir=", "sx=\"90000\" sy=\"-19000\" kx=\"2700000\" algn=\"bl\" dir="))).figure().look.shadow!!
        assertEquals(listOf(0.9f, -0.19f, 1f), listOf(flat.wide, flat.high, flat.leanX).map { Math.round(it * 100) / 100f })
        assertEquals("bl", flat.from)
    }

    @Test fun textThatIsBent() {
        fun place(body: String) = deck(shape(text = words("x"), body = body)).box().place.warp
        val w = place("<a:bodyPr fromWordArt=\"1\"><a:prstTxWarp prst=\"textWave1\"><a:avLst><a:gd name=\"adj1\" fmla=\"val 20000\"/><a:gd name=\"adj2\" fmla=\"val -3000\"/></a:avLst></a:prstTxWarp></a:bodyPr>")!!
        assertEquals("textWave1", w.name)
        assertEquals(mapOf("adj1" to 20000.0, "adj2" to -3000.0), w.adjust)
        assertTrue(w.stretched)
        assertNull("the kind that does nothing", place("<a:bodyPr><a:prstTxWarp prst=\"textNoShape\"><a:avLst/></a:prstTxWarp></a:bodyPr>"))
    }

    @Test fun everyPresetShapeHasAnOutline() {
        assertEquals(187, Geometry.names.size)
        for (name in Geometry.names) for ((w, h) in listOf(100.0 to 60.0, 30.0 to 200.0, 0.0 to 50.0, 0.0 to 0.0)) {
            val o = Geometry.preset(name).outline(w, h)
            assertTrue("$name has paths", o.paths.isNotEmpty())
            for (p in o.paths) assertTrue("$name at $w x $h", p.points.all { it.isFinite() })
        }
        // An arrow whose head is as long as the arrow is wide.
        val arrow = Geometry.preset("rightArrow").outline(200.0, 100.0)
        assertEquals(listOf(0f, 25f, 175f, 75f), listOf(arrow.left, arrow.top, arrow.right, arrow.bottom).map { kotlin.math.round(it) })
        assertEquals("one that nobody knows is a rectangle", "rect", Geometry.preset("somethingNew").name)
    }
}
