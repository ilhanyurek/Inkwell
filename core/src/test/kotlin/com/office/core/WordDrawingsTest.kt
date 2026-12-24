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
    private fun items(body: String, compat: String = "", theme: String = ""): List<LayoutItem> {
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
        val pkg = ZipPackage.read(ByteArrayInputStream(out.toByteArray()))
        return DocxLayout(pkg, DocxFormatting(pkg)).paper(DocxReader.read(pkg), 595f to 842f).sections.single().items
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
}
