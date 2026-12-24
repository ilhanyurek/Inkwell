package com.office.core

import com.office.core.docx.DocxFormatting
import com.office.core.docx.DocxLayout
import com.office.core.docx.DocxReader
import com.office.core.docx.LayoutItem
import com.office.core.docx.PicturePlace
import com.office.core.drawing.Fill
import com.office.core.pptx.SlideShape
import com.office.core.text.Alignment
import com.office.core.zip.ZipPackage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shapes, text boxes and groups of Word documents: how they look and where they stand. */
class WordDrawingsTest {
    private val names = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" " +
        "xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\" xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" " +
        "xmlns:mc=\"http://schemas.openxmlformats.org/markup-compatibility/2006\" xmlns:wps=\"http://schemas.microsoft.com/office/word/2010/wordprocessingShape\" " +
        "xmlns:wpg=\"http://schemas.microsoft.com/office/word/2010/wordprocessingGroup\" xmlns:wp14=\"http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing\" " +
        "xmlns:v=\"urn:schemas-microsoft-com:vml\" xmlns:o=\"urn:schemas-microsoft-com:office:office\" xmlns:w10=\"urn:schemas-microsoft-com:office:word\""

    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3)

    /** What is on the pages of a document with this [body]. */
    private fun items(body: String, compat: String = "", theme: String = ""): List<LayoutItem> =
        file(body, compat, theme).let { pkg -> DocxLayout(pkg, DocxFormatting(pkg)).paper(DocxReader.read(pkg), 595f to 842f).sections.single().items }

    private fun file(body: String, compat: String = "", theme: String = ""): ZipPackage {
        val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val files = listOf(
            "_rels/.rels" to "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"$rel/officeDocument\" Target=\"word/document.xml\"/></Relationships>".toByteArray(),
            "word/document.xml" to "<w:document $names><w:body>$body</w:body></w:document>".toByteArray(),
            "word/settings.xml" to "<w:settings $names><w:compat>$compat</w:compat></w:settings>".toByteArray(),
            "word/theme/theme1.xml" to "<a:theme $names><a:themeElements><a:clrScheme name=\"x\">$theme</a:clrScheme></a:themeElements></a:theme>".toByteArray(),
            "word/media/a.png" to png,
            "word/_rels/document.xml.rels" to ("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"img\" Type=\"$rel/image\" Target=\"media/a.png\"/>" +
                "<Relationship Id=\"s\" Type=\"$rel/settings\" Target=\"settings.xml\"/><Relationship Id=\"t\" Type=\"$rel/theme\" Target=\"theme/theme1.xml\"/></Relationships>").toByteArray(),
        )
        val out = ByteArrayOutputStream()
        ZipPackage.write(out, files)
        return ZipPackage.read(ByteArrayInputStream(out.toByteArray()))
    }

    private fun run(inside: String) = "<w:r>$inside</w:r>"
    private fun text(t: String) = run("<w:t>$t</w:t>")
    private fun pictures(items: List<LayoutItem>): List<LayoutItem.Picture> = items.flatMap { i -> if (i is LayoutItem.Para) i.runs.mapNotNull { it.picture } else listOfNotNull(i as? LayoutItem.Picture) }
    private fun paras(items: List<LayoutItem>) = items.filterIsInstance<LayoutItem.Para>()

    private fun anchor(inside: String, h: String = "<wp:positionH relativeFrom=\"column\"><wp:posOffset>127000</wp:posOffset></wp:positionH>", wrap: String = "<wp:wrapNone/>", attrs: String = "", more: String = "") =
        "<w:drawing><wp:anchor relativeHeight=\"7\" $attrs>$h<wp:positionV relativeFrom=\"paragraph\"><wp:posOffset>-254000</wp:posOffset></wp:positionV>" +
            "<wp:extent cx=\"1270000\" cy=\"635000\"/>$wrap<a:graphic><a:graphicData>$inside</a:graphicData></a:graphic>$more</wp:anchor></w:drawing>"

    private fun box(words: String, fill: String = "<a:solidFill><a:schemeClr val=\"accent1\"/></a:solidFill>", xfrm: String = "", body: String = "", kind: String = "rect") =
        "<wps:wsp><wps:cNvSpPr txBox=\"1\"/><wps:spPr><a:xfrm $xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"5\" cy=\"5\"/></a:xfrm><a:prstGeom prst=\"$kind\"/>$fill</wps:spPr>" +
            "<wps:txbx><w:txbxContent>$words</w:txbxContent></wps:txbx><wps:bodyPr lIns=\"0\" tIns=\"25400\" anchor=\"ctr\" $body/></wps:wsp>"

    @Test fun aTextBoxShowsItsTextInItsShape() {
        val items = items(
            "<w:p>${text("Before")}${run(anchor(box("<w:p>${text("In the box")}</w:p>", xfrm = "rot=\"5400000\"", body = "upright=\"1\"", kind = "ellipse")))}${text("after")}</w:p>",
            theme = "<a:accent1><a:srgbClr val=\"336699\"/></a:accent1>",
        )
        assertEquals("the text around it stays in one piece", listOf("Beforeafter"), paras(items).map { it.text })
        val p = pictures(items).single()
        assertTrue("it is known before its paragraph is set", items.first() === p)
        assertEquals(100f to 50f, p.widthPt to p.heightPt)
        val words = p.shapes.single() as SlideShape.Words
        assertEquals("as large as the text says", 1270000L to 635000L, words.frame.width to words.frame.height)
        assertEquals("ellipse", words.look.geometry.name)
        assertEquals(0xFF336699L, (words.look.fill as Fill.Solid).color)
        assertEquals("In the box", paras(words.items).single().text)
        assertEquals("upright text does not turn with it", 90f to 270f, words.frame.turned to words.place.turned.mod(360f))
        assertEquals(listOf(0f, 2f, 7.2f), listOf(words.place.left, words.place.top, words.place.right))
        assertEquals(1, words.place.anchor)
    }

    private fun photo(cx: Int, cy: Int) = "<w:drawing><wp:inline><wp:extent cx=\"$cx\" cy=\"$cy\"/><a:graphic><a:graphicData><pic:pic xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">" +
        "<pic:blipFill><a:blip r:embed=\"img\"/></pic:blipFill><pic:spPr><a:xfrm><a:ext cx=\"$cx\" cy=\"$cy\"/></a:xfrm><a:prstGeom prst=\"rect\"/></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing>"

    /** On a phone a drawing stands between the lines of the text and not at a place on the page. */
    @Test fun aNarrowScreenShowsEachDrawingByItself() {
        fun mark(kind: String) = run("<w:fldChar w:fldCharType=\"$kind\"/>")
        val solid = "<a:solidFill><a:srgbClr val=\"FF0000\"/></a:solidFill>"
        val gradient = "<a:gradFill><a:gsLst><a:gs pos=\"0\"><a:srgbClr val=\"FF0000\"/></a:gs><a:gs pos=\"100000\"><a:srgbClr val=\"0000FF\"/></a:gs></a:gsLst></a:gradFill>"
        fun large(fill: String) = anchor(box("<w:p/>", fill)).replace("cy=\"635000\"", "cy=\"1270000\"")
        val pkg = file(
            "<w:p>${text("a")}${run(anchor(box("<w:p>${text("box")}</w:p>", solid)))}${run(anchor(box("<w:p>${text("many colours")}</w:p>", gradient)))}${run(large("<a:noFill/>"))}${run(large(solid))}</w:p>" +
                "<w:p>${text("b")}${run(photo(190500, 127000))}<w:r><w:rPr><w:vanish/></w:rPr>${photo(190500, 127000)}</w:r>" +
                "${mark("begin")}${run("<w:instrText>IF 1</w:instrText>")}${run(photo(12700, 12700))}${mark("separate")}${run(photo(1270000, 635000))}${mark("end")}</w:p>",
        )
        val doc = DocxReader.read(pkg)
        val shown = DocxLayout(pkg).drawings(doc).toSortedMap().values.toList()
        assertEquals("nothing for the frame without a colour, the hidden one and the one in the words of a field", listOf(1, 1, 0, 1, 1, 0, 0, 1), shown.map { it.size })
        assertEquals("box", paras((shown[0].single() as LayoutItem.Table).layout.rows.single().cells.single().items).single().text)
        assertTrue("a cell has only one colour", shown[1].single() is LayoutItem.Picture)
        val (small, wide) = listOf(shown[4], shown[7]).map { it.single() as LayoutItem.Picture }
        assertTrue(small.betweenLetters && !wide.betweenLetters)
        assertEquals(15f to 10f, small.widthPt to small.heightPt)

        val cell = "<w:tbl $names><w:tblGrid><w:gridCol w:w=\"3000\"/></w:tblGrid><w:tr><w:tc><w:p>${text("one")}${run(photo(190500, 127000))}${text("two")}${run(photo(1270000, 635000))}</w:p></w:tc></w:tr></w:tbl>"
        val inside = DocxLayout(pkg).table(cell)!!.rows.single().cells.single().items
        assertEquals("the small one stays in its line", listOf("one", "\uFFFC", "two"), paras(inside).single().runs.map { it.text })
        assertTrue(inside.last() is LayoutItem.Picture)
    }

    @Test fun placesAreRead() {
        fun place(xml: String) = pictures(items("<w:p>${run(xml)}</w:p>")).single().place!!
        val plain = place(anchor(box("<w:p>${text("x")}</w:p>"), attrs = "distL=\"12700\" distR=\"25400\" distT=\"38100\" distB=\"50800\"", wrap = "<wp:wrapSquare/>"))
        assertEquals(PicturePlace.Wrap.SIDES, plain.wrap)
        assertEquals(listOf(1f, 3f, 2f, 4f), listOf(plain.left, plain.top, plain.right, plain.bottom))
        assertEquals(10f to -20f, plain.x to plain.y)
        assertEquals(7L, plain.order)
        // The place of newer files stands next to one for all others.
        val share = "<mc:AlternateContent><mc:Choice Requires=\"wp14\"><wp:positionH relativeFrom=\"page\"><wp14:pctPosHOffset>5900</wp14:pctPosHOffset></wp:positionH></mc:Choice>" +
            "<mc:Fallback><wp:positionH relativeFrom=\"page\"><wp:posOffset>508000</wp:posOffset></wp:positionH></mc:Fallback></mc:AlternateContent>"
        place(anchor(box("<w:p/>"), h = share)).let { assertEquals(PicturePlace.From.PAGE to 40f, it.xFrom to it.x) }
        place(anchor(box("<w:p/>"), h = "<wp:positionH relativeFrom=\"rightMargin\"><wp:align>center</wp:align></wp:positionH>")).let { assertEquals(PicturePlace.From.AFTER to Alignment.CENTER, it.xFrom to it.xAlign) }
        // A share of the page instead of a size.
        val sized = place(anchor(box("<w:p/>"), more = "<wp14:sizeRelH relativeFrom=\"page\"><wp14:pctWidth>40000</wp14:pctWidth></wp14:sizeRelH><wp14:sizeRelV relativeFrom=\"margin\"><wp14:pctHeight>0</wp14:pctHeight></wp14:sizeRelV>"))
        assertEquals(PicturePlace.Share(PicturePlace.From.PAGE, 0.4f), sized.wide)
        assertNull(sized.high)
        // Only what the text does not go around can lie behind it.
        assertTrue(place(anchor(box("<w:p/>"), attrs = "behindDoc=\"1\"")).behind)
        assertFalse(place(anchor(box("<w:p/>"), attrs = "behindDoc=\"1\"", wrap = "<wp:wrapTight/>")).behind)
    }

    @Test fun groupsAreReadOnceAndHiddenOnesNotAtAll() {
        fun part(x: Int, name: String) = "<wps:wsp><wps:cNvPr id=\"1\" name=\"$name\" ${if (name == "hidden") "hidden=\"1\"" else ""}/><wps:spPr><a:xfrm><a:off x=\"$x\" y=\"0\"/><a:ext cx=\"100\" cy=\"100\"/></a:xfrm><a:prstGeom prst=\"rect\"/>" +
            "<a:solidFill><a:srgbClr val=\"FF0000\"/></a:solidFill></wps:spPr><wps:bodyPr/></wps:wsp>"
        val group = "<wpg:wgp><wpg:grpSpPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"9\" cy=\"9\"/><a:chOff x=\"0\" y=\"0\"/><a:chExt cx=\"200\" cy=\"100\"/></a:xfrm></wpg:grpSpPr>${part(0, "a")}${part(100, "b")}${part(50, "hidden")}</wpg:wgp>"
        val both = "<mc:AlternateContent><mc:Choice Requires=\"wpg\">${anchor(group)}</mc:Choice><mc:Fallback><w:pict><v:rect style=\"width:9pt;height:9pt\"/></w:pict></mc:Fallback></mc:AlternateContent>"
        val shapes = pictures(items("<w:p>${run(both)}</w:p>")).single().shapes
        assertEquals("in the box that the text has for them", listOf(0L, 635000L), shapes.map { it.frame.x })
        assertTrue(shapes.all { it.frame.width == 635000L && it.frame.height == 635000L })
        val gone = anchor(group).replace("<wp:extent", "<wp:docPr id=\"1\" name=\"x\" hidden=\"1\"/><wp:extent")
        assertEquals(0, pictures(items("<w:p>${run(gone)}</w:p>")).size)
    }

    @Test fun whatStandsBehindAPageBreakAtTheEndStaysOnThePage() {
        val body = "<w:p><w:r><w:br w:type=\"page\"/></w:r>${run(anchor(box("<w:p/>")))}</w:p><w:p>${text("Next")}</w:p>"
        fun kinds(items: List<LayoutItem>) = items.map { when (it) { is LayoutItem.Picture -> "box"; is LayoutItem.PageBreak -> "|"; is LayoutItem.Para -> it.text; else -> "?" } }
        assertEquals(listOf("box", "", "|", "Next"), kinds(items(body)))
        assertEquals("unless the file wants the end of the paragraph on the new one", listOf("", "|", "box", "", "Next"), kinds(items(body, compat = "<w:splitPgBreakAndParaMark/>")))
    }

    @Test fun plainPicturesStayPictures() {
        fun picture(more: String) = "<w:drawing><wp:inline><wp:extent cx=\"1270000\" cy=\"635000\"/><wp:effectExtent l=\"0\" t=\"0\" r=\"127000\" b=\"0\"/><a:graphic><a:graphicData><pic:pic xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">" +
            "<pic:blipFill><a:blip r:embed=\"img\"/></pic:blipFill><pic:spPr><a:prstGeom prst=\"rect\"/>$more</pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing>"
        val plain = pictures(items("<w:p>${run(picture(""))}</w:p>")).single()
        assertTrue(png.contentEquals(plain.bytes))
        assertEquals(100f, plain.widthPt, 0.01f)
        val framed = pictures(items("<w:p>${run(picture("<a:ln w=\"25400\"><a:solidFill><a:srgbClr val=\"00FF00\"/></a:solidFill></a:ln>"))}</w:p>")).single()
        val shape = framed.shapes.single() as SlideShape.Picture
        assertNotNull(shape.look.stroke)
        assertEquals("room for its effects", 110f, framed.widthPt, 0.01f)
        assertEquals(1270000L, shape.frame.width)
        assertEquals("two in one run are both there", 2, pictures(items("<w:p>${run(picture("") + picture(""))}</w:p>")).size)
    }

    // --- the shapes of older files ----------------------------------------------------------------

    private fun old(inside: String): List<LayoutItem.Picture> = pictures(items("<w:p>${run("<w:pict>$inside</w:pict>")}</w:p>"))

    @Test fun shapesOfOlderFiles() {
        val p = old(
            "<v:rect style=\"position:absolute;margin-left:10pt;margin-top:1in;width:100pt;height:50pt;z-index:-3;mso-position-horizontal-relative:page;mso-position-vertical:bottom;" +
                "mso-position-vertical-relative:margin;mso-width-percent:400;mso-width-relative:margin;mso-wrap-distance-left:3pt\" fillcolor=\"#4f81bd [3204]\" strokecolor=\"red\" strokeweight=\"2pt\">" +
                "<v:fill opacity=\".5\"/><v:textbox inset=\"1pt,2pt,,4pt\" style=\"layout-flow:vertical\"><w:txbxContent><w:p>${text("Old box")}</w:p></w:txbxContent></v:textbox></v:rect>",
        ).single()
        assertEquals(100f to 50f, p.widthPt to p.heightPt)
        val at = p.place!!
        assertEquals(PicturePlace.From.PAGE to 10f, at.xFrom to at.x)
        assertEquals(PicturePlace.From.MARGIN to Alignment.END, at.yFrom to at.yAlign)
        assertTrue("a number below zero is behind the text", at.behind && at.order == -3L && at.wrap == PicturePlace.Wrap.NONE)
        assertEquals(PicturePlace.Share(PicturePlace.From.MARGIN, 0.4f), at.wide)
        assertEquals(3f to 9f, at.left to at.right)
        val words = p.shapes.single() as SlideShape.Words
        assertEquals("Old box", paras(words.items).single().text)
        assertEquals(0x804F81BDL, (words.look.fill as Fill.Solid).color)
        assertEquals(2f to 0xFFFF0000L, words.look.stroke!!.let { it.widthPt to it.color })
        assertEquals("what is left out is as usual", listOf(1f, 2f, 7.2f, 4f), words.place.let { listOf(it.left, it.top, it.right, it.bottom) })
        assertEquals(90f, words.place.turned)
    }

    @Test fun formsThatOlderFilesDescribeThemselves() {
        // The form is described once, with a place that can be moved, and used later.
        val type = "<v:shapetype id=\"mine\" coordsize=\"200,100\" adj=\"50\" path=\"m,l@0,,200,100,,100xe\"><v:formulas><v:f eqn=\"sum #0 10 0\"/></v:formulas></v:shapetype>"
        fun shape(more: String) = old("$type<v:shape type=\"#mine\" style=\"width:20pt;height:10pt\" $more/>").single()
        val plain = shape("").shapes.single() as SlideShape.Figure
        assertFalse(plain.look.geometry.isRectangle)
        assertEquals("black lines around white unless something else is said", 0xFFFFFFFFL to 0xFF000000L, (plain.look.fill as Fill.Solid).color to plain.look.stroke!!.color)
        fun points(s: SlideShape) = s.let { it as SlideShape.Figure }.look.geometry.outline(200.0, 100.0).paths.single().points.map { Math.round(it) }
        assertTrue("sixty of two hundred", 60 in points(plain))
        assertTrue("moved", 90 in points(shape("adj=\"80\"").shapes.single()))
        assertNull("stands in the line", shape("").place)
        assertTrue("without a form of its own it is a box", (old("<v:shape type=\"#other\" style=\"width:20pt;height:10pt\"/>").single().shapes.single() as SlideShape.Figure).look.geometry.isRectangle)
        assertTrue("one that is hidden is not there", old("<v:rect style=\"width:20pt;height:10pt;visibility:hidden\"/>").isEmpty())
    }

    @Test fun groupsLinesAndPicturesOfOlderFiles() {
        val shapes = old(
            "<v:group style=\"width:100pt;height:50pt\" coordorigin=\"1000,500\" coordsize=\"2000,1000\">" +
                "<v:oval style=\"position:absolute;left:2000;top:500;width:1000;height:500\" filled=\"f\"/>" +
                "<v:line from=\"3000,1500\" to=\"1000,500\" strokecolor=\"blue\"><v:stroke endarrow=\"block\"/></v:line>" +
                "<v:shape type=\"#_x0000_t75\" style=\"position:absolute;left:1000;top:1000;width:500;height:500;rotation:90\"><v:imagedata r:id=\"img\" cropleft=\".25\" gain=\"19661f\" blacklevel=\"22938f\"/></v:shape></v:group>",
        ).single().shapes
        fun box(s: SlideShape) = s.frame.let { listOf(it.x, it.y, it.width, it.height).map { v -> v / 12700 } }
        assertEquals(listOf(50L, 0L, 50L, 25L), box(shapes[0]))
        assertNull((shapes[0] as SlideShape.Figure).look.fill)
        assertEquals(listOf(0L, 0L, 100L, 50L), box(shapes[1]))
        assertTrue("it runs from the lower right to the upper left", shapes[1].frame.flipH && shapes[1].frame.flipV)
        assertNotNull((shapes[1] as SlideShape.Figure).look.stroke!!.end)
        val picture = shapes[2] as SlideShape.Picture
        assertEquals(listOf(0L, 25L, 25L, 25L), box(picture))
        assertEquals(90f to 0.25f, picture.frame.turned to picture.cut.left)
        assertEquals("washed out", 0.7f to -0.7f, picture.changes.let { (it.brightness * 100).roundToInt() / 100f to (it.contrast * 100).roundToInt() / 100f })
        // A picture that is nothing more is read as one, also the one that stands for something from another program.
        val alone = pictures(items("<w:p>${run("<w:object><v:shape type=\"#_x0000_t75\" style=\"width:30pt;height:20pt\"><v:imagedata r:id=\"img\"/></v:shape><o:OLEObject Type=\"Embed\"/></w:object>")}</w:p>")).single()
        assertTrue(alone.bytes!!.contentEquals(png) && alone.shapes.isEmpty() && alone.widthPt == 30f)
    }

    @Test fun wordArtAndRulesOfOlderFiles() {
        val art = old("<v:shape type=\"#_x0000_t136\" style=\"width:100pt;height:20pt\" fillcolor=\"red\"><v:textpath style=\"font-family:&quot;Impact&quot;;font-size:12pt;font-weight:bold\" string=\"Big sale\"/></v:shape>").single().shapes.single() as SlideShape.TextBox
        assertEquals("Big sale", art.text)
        assertNotNull(art.place.warp)
        art.paragraphs.single().runs.first().let { assertEquals(Triple("Impact", true, 0xFFFF0000L), Triple(it.font, it.bold, it.color ?: (it.fill as? Fill.Solid)?.color)) }
        val rule = old("<v:rect style=\"width:0;height:1.5pt\" o:hralign=\"center\" o:hrstd=\"t\" o:hr=\"t\" fillcolor=\"#a0a0a0\" stroked=\"f\"/>").single()
        assertEquals("as wide as the text", 1f to 1.5f, rule.across to rule.heightPt)
        assertEquals(0.5f, old("<v:rect style=\"width:200pt;height:1pt\" o:hrpct=\"500\" o:hr=\"t\"/>").single().across)
    }

    @Test fun lettersWithEffects() {
        fun run(effects: String) = paras(items("<w:p><w:r xmlns:w14=\"http://schemas.microsoft.com/office/word/2010/wordml\"><w:rPr><w:color w:val=\"112233\"/>$effects</w:rPr><w:t>x\ny</w:t></w:r></w:p>")).single().runs.single()
        assertEquals("a new line in the file is only a space", "x y", run("").text)
        assertEquals(0xFF112233L, run("").look.color)
        // Here it is counted how much one sees through, not how much is seen.
        assertEquals(0x40FF0000L, run("<w14:textFill><w14:solidFill><w14:srgbClr w14:val=\"FF0000\"><w14:alpha w14:val=\"75000\"/></w14:srgbClr></w14:solidFill></w14:textFill>").look.color)
        val hollow = run("<w14:textOutline w14:w=\"12700\"><w14:solidFill><w14:srgbClr w14:val=\"0000FF\"/></w14:solidFill></w14:textOutline><w14:textFill><w14:noFill/></w14:textFill>").look
        assertEquals(Fill.None, hollow.fill)
        assertEquals(1f to 0xFF0000FFL, hollow.outline!!.let { it.widthPt to it.color })
        assertNull("letters are never left out", run("<w14:textFill><w14:noFill/></w14:textFill>").look.fill)
        assertEquals(2f, run("<w14:shadow w14:blurRad=\"0\" w14:dist=\"25400\" w14:dir=\"0\"><w14:srgbClr w14:val=\"000000\"/></w14:shadow>").look.shadow!!.rightPt)
    }

    @Test fun textFollowsTheEdgeOfAPicture() {
        fun place(xml: String) = pictures(items("<w:p>${run(xml)}</w:p>")).single().place!!
        fun edge(vararg points: Pair<Int, Int>, name: String = "wrapTight") = "<wp:$name wrapText=\"right\"><wp:wrapPolygon>" + points.withIndex().joinToString("") { (i, p) -> "<wp:${if (i == 0) "start" else "lineTo"} x=\"${p.first}\" y=\"${p.second}\"/>" } + "</wp:wrapPolygon></wp:$name>"
        val round = place(anchor(box("<w:p/>"), wrap = edge(0 to 0, 10800 to 21600, 21600 to 0, 0 to 0)))
        assertEquals(listOf(0f to 0f, 0.5f to 1f, 1f to 0f, 0f to 0f), round.edge)
        assertEquals(PicturePlace.Side.RIGHT, round.side)
        assertNull("one that is just the box", place(anchor(box("<w:p/>"), wrap = edge(0 to 0, 0 to 21400, 21500 to 21400, 21500 to 0, 0 to 0))).edge)
        // A shape that is turned takes the room it has then: 100 by 50 points become 50 by 100.
        val turned = place(anchor(box("<w:p/>", xfrm = "rot=\"5400000\""), wrap = "<wp:wrapSquare wrapText=\"bothSides\"/>")).edge!!
        assertEquals(listOf(25, 75, -50, 150), listOf(turned.minOf { it.first }, turned.maxOf { it.first }, turned.minOf { it.second }, turned.maxOf { it.second }).map { Math.round(it * 100) })
        assertFalse(place(anchor(box("<w:p/>"), attrs = "layoutInCell=\"0\"")).inCell)
    }

    @Test fun bentTextAndPicturesInAGroup() {
        val bent = pictures(items("<w:p>${run(anchor(box("<w:p>${text("Wave")}</w:p>").replace("anchor=\"ctr\" />", "><a:prstTxWarp prst=\"textWave1\"/></wps:bodyPr>")))}</w:p>")).single().shapes.single() as SlideShape.TextBox
        assertEquals("Wave" to "textWave1", bent.text to bent.place.warp!!.name)
        // One picture in a drawing that is larger than it stays where it is.
        val group = "<wpg:wgp><wpg:grpSpPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"1270000\" cy=\"635000\"/><a:chOff x=\"0\" y=\"0\"/><a:chExt cx=\"1270000\" cy=\"635000\"/></a:xfrm></wpg:grpSpPr>" +
            "<pic:pic xmlns:pic=\"p\"><pic:blipFill><a:blip r:embed=\"img\"/></pic:blipFill><pic:spPr><a:xfrm><a:off x=\"127000\" y=\"127000\"/><a:ext cx=\"254000\" cy=\"254000\"/></a:xfrm></pic:spPr></pic:pic></wpg:wgp>"
        val p = pictures(items("<w:p>${run(anchor(group))}</w:p>")).single()
        assertEquals(127000L to 254000L, p.shapes.single().frame.let { it.x to it.width })
    }

    // --- frames and tables at places of their own ---------------------------------------------------

    private fun framed(frame: String, words: String, more: String = "") = "<w:p><w:pPr><w:framePr $frame/>$more</w:pPr>${text(words)}</w:p>"

    @Test fun paragraphsOfAFrameStandInOneBox() {
        val same = "w:w=\"2000\" w:h=\"1000\" w:hRule=\"exact\" w:hSpace=\"100\" w:vSpace=\"40\" w:wrap=\"around\" w:vAnchor=\"page\" w:hAnchor=\"margin\" w:xAlign=\"right\" w:y=\"600\""
        val all = items(framed(same, "One") + framed(same, "Two") + framed("w:wrap=\"notBeside\" w:x=\"40\"", "Three") + "<w:p>${text("Text")}</w:p>")
        assertEquals("only the last one is part of the text", listOf("Text"), paras(all).map { it.text })
        val (first, second) = pictures(all)
        assertEquals(100f to 50f, first.widthPt to first.heightPt)
        val words = first.shapes.single() as SlideShape.Words
        assertEquals(listOf("One", "Two"), paras(words.items).map { it.text })
        assertFalse("its height is fixed", words.place.fitted)
        val at = first.place!!
        assertEquals(PicturePlace.From.MARGIN to Alignment.END, at.xFrom to at.xAlign)
        assertEquals(PicturePlace.From.PAGE to 30f, at.yFrom to at.y)
        assertEquals(listOf(5f, 2f, 5f, 2f), listOf(at.left, at.top, at.right, at.bottom))
        assertEquals(PicturePlace.Wrap.SIDES, at.wrap)
        assertEquals("nothing beside it", PicturePlace.Wrap.LINES, second.place!!.wrap)
        assertEquals("what is not said", Triple(PicturePlace.From.TEXT, 2f, PicturePlace.From.MARGIN), second.place!!.let { Triple(it.xFrom, it.x, it.yFrom) })
        assertEquals("its size follows from its text", 0f to 0f, second.widthPt to second.heightPt)
        assertTrue((second.shapes.single() as SlideShape.Words).place.fitted)
        // A large first letter in the margin, and text that lies on its side.
        pictures(items(framed("w:dropCap=\"margin\" w:lines=\"3\" w:hSpace=\"60\" w:vAnchor=\"text\"", "A") + "<w:p/>")).single().place!!.let { assertEquals(Triple(PicturePlace.From.BEFORE, Alignment.END, 3f), Triple(it.xFrom, it.xAlign, it.right)) }
        val side = pictures(items(framed("w:w=\"400\" w:h=\"2000\"", "Side", "<w:textDirection w:val=\"btLr\"/>"))).single().shapes.single() as SlideShape.Words
        assertEquals(270f, side.place.turned)
    }

    private fun table(properties: String, vararg cells: String) =
        "<w:tbl><w:tblPr>$properties</w:tblPr><w:tblGrid>${cells.withIndex().joinToString("") { (i, _) -> "<w:gridCol w:w=\"${1000 * (i + 1)}\"/>" }}</w:tblGrid><w:tr>${cells.joinToString("") { "<w:tc>$it</w:tc>" }}</w:tr></w:tbl>"

    private fun tables(items: List<LayoutItem>) = items.filterIsInstance<LayoutItem.Table>()

    @Test fun tablesAtPlacesOfTheirOwn() {
        val place = "<w:tblpPr w:leftFromText=\"141\" w:rightFromText=\"60\" w:horzAnchor=\"page\" w:tblpX=\"500\" w:tblpYSpec=\"bottom\"/>"
        val inner = table(place.replace("w:tblpX=\"500\"", "w:tblpXSpec=\"center\""), "<w:p>${text("In")}</w:p>")
        val made = tables(items(table(place, "<w:p>${text("Cell")}</w:p>$inner<w:p/>") + "<w:p>${text("Text")}</w:p>")).single()
        val at = made.place!!
        assertEquals(PicturePlace.From.PAGE to 25f, at.xFrom to at.x)
        assertEquals("counted from the margin", PicturePlace.From.MARGIN to Alignment.END, at.yFrom to at.yAlign)
        assertEquals(7.05f to 3f, at.left to at.right)
        assertTrue(at.onPaper)
        val inside = tables(made.layout.rows.single().cells.single().items).single()
        assertNull("in a cell it is part of the text", inside.place)
        assertEquals(Alignment.CENTER, inside.layout.alignment)
        assertNull("distances alone move nothing", tables(items(table("<w:tblpPr w:leftFromText=\"141\"/>", "<w:p/>"))).single().place)
        // The paragraphs of a table may say that it stands in a frame.
        val byText = tables(items(table("", framed("w:hAnchor=\"margin\" w:x=\"200\"", "Label")))).single()
        assertEquals(PicturePlace.From.MARGIN to 10f, byText.place!!.xFrom to byText.place!!.x)
        assertEquals("Label", byText.layout.text)
    }

    @Test fun tablesFromRightToLeft() {
        fun layout(more: String) = tables(items(table("<w:bidiVisual/>$more", "<w:tcPr><w:tcBorders><w:left w:val=\"single\" w:sz=\"8\"/></w:tcBorders></w:tcPr><w:p>${text("First")}</w:p>", "<w:p/>"))).single().layout
        val made = layout("")
        assertEquals("the first column is the last one from the left", listOf(100f, 50f) to listOf(1, 0), made.columnsPt to made.rows.single().cells.map { it.col })
        val first = made.rows.single().cells.first()
        assertEquals("First", first.text)
        assertTrue("its first edge is the right one", first.right != null && first.left == null)
        assertEquals(Alignment.END, made.alignment)
        assertEquals(Alignment.START, layout("<w:jc w:val=\"right\"/>").alignment)
    }
}
