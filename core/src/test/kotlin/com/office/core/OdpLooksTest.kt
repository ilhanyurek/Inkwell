package com.office.core

import com.office.core.docx.LayoutItem
import com.office.core.drawing.Fill
import com.office.core.drawing.Tip
import com.office.core.odf.OdpReader
import com.office.core.pptx.PptxReader
import com.office.core.pptx.PptxSlides
import com.office.core.pptx.Presentation
import com.office.core.pptx.SlideShape
import com.office.core.text.Alignment
import com.office.core.xml.XmlParser
import com.office.core.zip.ZipPackage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How OpenDocument presentations look: styles and what they are based on, grounds, lists, shapes with formulas, tables and objects. */
class OdpLooksTest {

    private val names = """xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0" """ +
        """xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0" xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0" """ +
        """xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0" xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0" xmlns:presentation="urn:oasis:names:tc:opendocument:xmlns:presentation:1.0" """ +
        """xmlns:xlink="http://www.w3.org/1999/xlink" xmlns:dr3d="urn:oasis:names:tc:opendocument:xmlns:dr3d:1.0" """

    /** The styles that every file of LibreOffice has, a little shorter. */
    private val usual = """
        <style:default-style style:family="graphic"><style:graphic-properties svg:stroke-color="#3465a4" draw:fill-color="#729fcf" fo:wrap-option="no-wrap"/><style:text-properties style:use-window-font-color="true" fo:font-size="24pt"/></style:default-style>
        <style:style style:name="standard" style:family="graphic"><style:graphic-properties draw:stroke="solid" draw:fill="solid" draw:fill-color="#729fcf" fo:padding-top="0.125cm" fo:padding-bottom="0.125cm" fo:padding-left="0.25cm" fo:padding-right="0.25cm" fo:wrap-option="wrap"/><style:text-properties fo:font-size="18pt"/></style:style>
        <style:style style:name="Default-title" style:family="presentation"><style:graphic-properties draw:stroke="none" draw:fill="none" draw:textarea-vertical-align="middle"/><style:paragraph-properties fo:text-align="center"/><style:text-properties style:use-window-font-color="true" fo:font-size="44pt"/></style:style>
        <style:style style:name="Default-outline1" style:family="presentation"><style:graphic-properties draw:stroke="none" draw:fill="none"/><style:paragraph-properties fo:margin-top="0.5cm" fo:margin-bottom="0cm"/><style:text-properties style:use-window-font-color="true" fo:font-size="32pt"/></style:style>
        <style:style style:name="Default-outline2" style:family="presentation" style:parent-style-name="Default-outline1"><style:paragraph-properties fo:margin-top="0.4cm"/><style:text-properties fo:font-size="28pt"/></style:style>
    """

    private fun deck(
        page: String, autos: String = "", styles: String = "", master: String = "", masterAutos: String = "", decls: String = "", pageAttributes: String = "", settings: String = "", files: Map<String, ByteArray> = emptyMap(),
    ): Presentation {
        val all = LinkedHashMap<String, ByteArray>()
        all["mimetype"] = "application/vnd.oasis.opendocument.presentation".toByteArray()
        all["content.xml"] = ("<office:document-content $names><office:automatic-styles>$autos</office:automatic-styles><office:body><office:presentation>$decls" +
            """<draw:page draw:name="One" draw:master-page-name="Default" $pageAttributes>$page</draw:page></office:presentation></office:body></office:document-content>""").toByteArray()
        all["styles.xml"] = ("<office:document-styles $names><office:styles>$usual$styles</office:styles><office:automatic-styles>" +
            """<style:page-layout style:name="PM1"><style:page-layout-properties fo:page-width="28cm" fo:page-height="21cm"/></style:page-layout>$masterAutos</office:automatic-styles>""" +
            """<office:master-styles><style:master-page style:name="Default" style:page-layout-name="PM1" draw:style-name="Mdp1">$master</style:master-page></office:master-styles></office:document-styles>""").toByteArray()
        if (settings.isNotEmpty()) all["settings.xml"] = settings.toByteArray()
        return OdpReader.read(ZipPackage(all + files))
    }

    private val Presentation.shapes get() = slides[0].shapes
    private fun Presentation.box(i: Int = 0) = shapes.filterIsInstance<SlideShape.TextBox>()[i]
    private fun Presentation.converted() = PptxReader.read(PptxSlides.toPackage(this))
    private fun frame(style: String, words: String, more: String = "") = """<draw:frame $style svg:x="2cm" svg:y="1cm" svg:width="10cm" svg:height="5cm" $more><draw:text-box>$words</draw:text-box></draw:frame>"""
    private fun graphic(name: String, inside: String, parent: String? = "standard", more: String = "") =
        """<style:style style:name="$name" style:family="graphic" ${parent?.let { "style:parent-style-name=\"$it\"" }.orEmpty()}><style:graphic-properties $inside/>$more</style:style>"""

    private fun cm(v: Float) = v * 72 / 2.54f

    // --- text -------------------------------------------------------------------------------------

    @Test
    fun placesHaveNoRoomAroundTheirTextUnlessAStyleSaysSo() {
        val pres = deck(
            frame("""presentation:style-name="pr1" presentation:class="title" draw:text-style-name="P1"""", "<text:p>Title</text:p>") +
                frame("""draw:style-name="gr1"""", "<text:p>Words</text:p>") + frame("""draw:style-name="gr2"""", "<text:p>Words</text:p>"),
            autos = """<style:style style:name="pr1" style:family="presentation" style:parent-style-name="Default-title"><style:graphic-properties fo:min-height="1cm"/></style:style>""" +
                """<style:style style:name="P1" style:family="paragraph"><style:paragraph-properties fo:text-align="start"/></style:style>""" +
                graphic("gr1", """draw:fill="none" draw:stroke="none"""", parent = null) + graphic("gr2", """draw:fill="none" draw:stroke="none" fo:padding="1cm""""),
        )
        val title = pres.box(0)
        assertTrue(title.isTitle)
        assertEquals(listOf(0f, 0f, 0f, 0f), title.place.let { listOf(it.left, it.top, it.right, it.bottom) })
        assertEquals("in the middle, as the layout has it", 1, title.place.anchor)
        assertEquals("the layout counts more than what the shape says about its text", Alignment.CENTER, title.paragraphs[0].alignment)
        assertEquals(44f, title.paragraphs[0].runs[0].sizePt!!, 0.01f)
        assertEquals("a style that is based on none has the usual room", cm(0.25f), pres.box(1).place.left, 0.01f)
        assertEquals(cm(0.125f), pres.box(1).place.top, 0.01f)
        assertEquals(cm(1f), pres.box(2).place.left, 0.01f)
        assertTrue("frames keep their text between their sides", pres.box(2).place.wrap)
    }

    @Test
    fun automaticTextIsWhiteOnDarkGrounds() {
        fun colors(ground: String) = deck(
            frame("""draw:style-name="none"""", "<text:p>On the page</text:p>") + frame("""draw:style-name="dark"""", "<text:p>On its own</text:p>") + frame("""draw:style-name="light"""", "<text:p>On its own</text:p>") +
                """<draw:frame svg:x="0cm" svg:y="0cm" svg:width="10cm" svg:height="2cm"><table:table><table:table-column/><table:table-row><table:table-cell table:style-name="ce1"><text:p>In a cell</text:p></table:table-cell></table:table-row></table:table></draw:frame>""",
            autos = graphic("none", """draw:fill="none"""") + graphic("dark", """draw:fill="solid" draw:fill-color="#202020"""") + graphic("light", """draw:fill="solid" draw:fill-color="#ffffcc"""") +
                """<style:style style:name="ce1" style:family="table-cell"><style:graphic-properties draw:fill="solid" draw:fill-color="#0066cc"/></style:style>""",
            masterAutos = """<style:style style:name="Mdp1" style:family="drawing-page"><style:drawing-page-properties draw:fill="solid" draw:fill-color="$ground"/></style:style>""",
        ).let { p -> p.shapes.filterIsInstance<SlideShape.TextBox>().map { it.paragraphs[0].runs[0].color } + (p.shapes.last() as SlideShape.Table).layout.rows[0].cells[0].items.filterIsInstance<LayoutItem.Para>().map { it.runs[0].look.color } }
        val white = 0xFFFFFFFF
        val black = 0xFF000000
        assertEquals("cells go by the slide, not by their own ground", listOf(black, white, black, black), colors("#ffffff").map { it ?: black })
        assertEquals(listOf(white, white, black, white), colors("#101040").map { it ?: black })
    }

    @Test
    fun listsCountAndHaveTheirBullets() {
        val list = """<text:list-style style:name="L1"><text:list-level-style-bullet text:level="1" text:bullet-char="●"><style:list-level-properties text:space-before="0.3cm" text:min-label-width="0.9cm"/><style:text-properties fo:font-family="StarSymbol" fo:font-size="45%"/></text:list-level-style-bullet>""" +
            """<text:list-level-style-number text:level="2" style:num-suffix="." style:num-format="1"><style:list-level-properties text:space-before="1.2cm" text:min-label-width="1cm"/></text:list-level-style-number></text:list-style>"""
        fun item(s: String) = "<text:list-item>$s</text:list-item>"
        fun deep(vararg s: String) = "<text:list>${s.joinToString("") { item("<text:p>$it</text:p>") }}</text:list>"
        val pres = deck(
            frame(
                """presentation:style-name="pr2" presentation:class="outline"""",
                """<text:list text:style-name="L1">${item("<text:p>First</text:p><text:p>Second line of it</text:p>" + deep("a", "b"))}${item("<text:p>Next</text:p>" + deep("c"))}${item("<text:p/>")}</text:list>""",
            ),
            autos = """<style:style style:name="pr2" style:family="presentation" style:parent-style-name="Default-outline1"><style:graphic-properties draw:shrink-to-fit="true"/></style:style>$list""",
        )
        val p = pres.box().paragraphs
        assertEquals(listOf("First", "Second line of it", "a", "b", "Next", "c"), p.map { it.text }.take(6))
        assertEquals("a dot made small, and only at the first paragraph of an item", listOf("•", null, "1.", "2.", "•", "1."), p.map { it.marker?.text }.take(6))
        assertEquals("as large as the small dot looks", 32f * 0.45f / 0.35f, p[0].marker!!.sizePt!!, 0.1f)
        assertEquals("text begins behind both lengths", cm(1.2f), p[0].look.indentLeft, 0.05f)
        assertEquals("and the bullet in front of it", -cm(0.9f), p[0].look.firstLine, 0.05f)
        assertEquals(cm(1.2f), p[1].look.indentLeft, 0.05f)
        assertEquals("deeper levels have styles of their own", listOf(32f, 28f), listOf(p[0], p[2]).map { it.runs[0].sizePt })
        assertEquals("nothing above the first one", listOf(0f, cm(0.4f)), listOf(p[0], p[2]).map { it.look.spaceBefore })
        assertEquals("arabicPeriod", p[2].numbering)
        assertEquals("items without text keep their bullet", "•", p[6].marker?.text)
        // All of it goes along into the file that is saved.
        val saved = pres.converted().box().paragraphs
        assertEquals(p.map { it.marker?.text }, saved.map { it.marker?.text })
        assertEquals(p.map { it.look.indentLeft.toInt() }, saved.map { it.look.indentLeft.toInt() })
    }

    @Test
    fun spacesOfParagraphsAreTakenTogetherOnlyInOldFiles() {
        fun space(settings: String) = deck(
            frame("""draw:style-name="gr1"""", """<text:p text:style-name="P1">One</text:p><text:p text:style-name="P1">Two</text:p>"""),
            autos = graphic("gr1", """draw:fill="none"""") + """<style:style style:name="P1" style:family="paragraph"><style:paragraph-properties fo:margin-top="10pt" fo:margin-bottom="4pt"/></style:style>""",
            settings = settings,
        ).box().paragraphs.let { it[0].look.spaceAfter + it[1].look.spaceBefore }
        assertEquals("the larger one of the two", 10f, space(""), 0.01f)
        val sum = """<office:document-settings $names xmlns:config="urn:oasis:names:tc:opendocument:xmlns:config:1.0"><office:settings><config:config-item-set config:name="ooo:configuration-settings"><config:config-item config:name="ParagraphSummation" config:type="boolean">true</config:config-item></config:config-item-set></office:settings></office:document-settings>"""
        assertEquals("both", 14f, space(sum), 0.01f)
    }

    @Test
    fun linesThatAreAtLeastSoHighAreNotPressedTogether() {
        fun height(least: String) = deck(
            frame("""draw:style-name="gr1"""", """<text:p text:style-name="P1">One</text:p>"""),
            autos = graphic("gr1", """draw:fill="none"""") + """<style:style style:name="P1" style:family="paragraph"><style:paragraph-properties style:line-height-at-least="$least"/></style:style>""",
        ).let { p -> listOf(p, p.converted()).map { it.box().paragraphs[0].look.lineExactPt?.toInt() } }
        assertEquals("less than the letters need, which a new file cannot say", listOf(8, null), height("0.3cm"))
        assertEquals("more than that", listOf(85, 85), height("3cm"))
    }

    @Test
    fun sizesThatCannotBeAreNotSaved() {
        val pres = deck("""<draw:rect draw:style-name="standard" svg:x="1cm" svg:y="1cm" svg:width="2cm" svg:height="-0.5cm"/>""").let { it.copy(width = 400_000, height = 60_000_000) }
        val made = pres.converted()
        assertEquals(914_400L to 51_206_400L, made.width to made.height)
        assertTrue(made.shapes.all { (it as SlideShape.Figure).frame.height >= 0 })
    }

    // --- grounds and what comes from the master ---------------------------------------------------------

    @Test
    fun footersOfTheMasterAreSeenWhenTheSlideWantsThem() {
        val master = listOf("footer" to "<presentation:footer/>", "page-number" to "<text:page-number/>", "date-time" to "<presentation:date-time/>").joinToString("") { (kind, field) ->
            """<draw:frame presentation:style-name="Mpr1" presentation:class="$kind" svg:x="1cm" svg:y="19cm" svg:width="8cm" svg:height="1cm"><draw:text-box><text:p>$field</text:p></draw:text-box></draw:frame>"""
        } + """<draw:rect draw:style-name="Mgr1" svg:x="0cm" svg:y="18cm" svg:width="28cm" svg:height="1cm"/>"""
        fun texts(page: String, use: String) = deck(
            "", autos = """<style:style style:name="dp1" style:family="drawing-page"><style:drawing-page-properties presentation:background-visible="true" presentation:background-objects-visible="true" $page/></style:style>""",
            master = master, masterAutos = """<style:style style:name="Mgr1" style:family="graphic"><style:graphic-properties draw:fill="solid" draw:fill-color="#ff0000"/></style:style>""" +
                """<style:style style:name="Mpr1" style:family="presentation"><style:graphic-properties draw:fill="solid" draw:fill-color="#74b531"/></style:style>""",
            decls = """<presentation:footer-decl presentation:name="ftr1">The company</presentation:footer-decl>""", pageAttributes = """draw:style-name="dp1" $use""",
        )
        val use = """presentation:use-footer-name="ftr1""""
        assertEquals(listOf("The company", "1"), texts("""presentation:display-footer="true" presentation:display-page-number="true"""", use).shapes.map { (it as SlideShape.TextBox).paragraphs[0].text })
        assertEquals(emptyList<SlideShape>(), texts("""presentation:display-footer="false"""", use).shapes)
        assertEquals("without a text its ground is not seen either", emptyList<SlideShape>(), texts("""presentation:display-footer="true"""", "").shapes)
        assertEquals("what lies behind all slides", Fill.Solid(0xFFFF0000), (texts("", use).slides[0].backdrop.single() as SlideShape.Figure).look.fill)
    }

    @Test
    fun groundsAreThoseOfThePageOrOfItsMaster() {
        fun ground(page: String, master: String, style: String = "") = deck(
            "", autos = """<style:style style:name="dp1" style:family="drawing-page"><style:drawing-page-properties presentation:background-visible="true" $page/></style:style>""",
            masterAutos = """<style:style style:name="Mdp1" style:family="drawing-page"><style:drawing-page-properties $master/></style:style>""", styles = style, pageAttributes = """draw:style-name="dp1"""",
        ).slides[0].background
        val red = """draw:fill="solid" draw:fill-color="#ff0000""""
        assertEquals(Fill.Solid(0xFFFF0000), ground(red, """draw:fill="solid" draw:fill-color="#00ff00""""))
        assertEquals(Fill.Solid(0xFFFF0000), ground("", red))
        assertEquals("older files have it in a style", Fill.Solid(0xFFFF0000), ground("", "", """<style:style style:name="Default-background" style:family="presentation"><style:graphic-properties $red/></style:style>"""))
        val fall = """<draw:gradient draw:name="Fall" draw:style="linear" draw:start-color="#000000" draw:end-color="#ffffff" draw:start-intensity="100%" draw:end-intensity="50%" draw:angle="0deg" draw:border="20%"/>"""
        val made = ground("""draw:fill="gradient" draw:fill-gradient-name="Fall"""", "", fall) as Fill.Gradient
        assertEquals(0xFF000000, made.stops.first().second)
        assertTrue("the second colour is only half as strong: %08X".format(made.stops.last().second), (made.stops.last().second and 0xFF) in 0x7E..0x81)
        assertEquals("from the top to the bottom", 90f, made.angle, 0.01f)
    }

    // --- shapes -----------------------------------------------------------------------------------

    @Test
    fun formulasOfShapesAreWorkedOut() {
        val path = """<draw:enhanced-geometry svg:viewBox="0 0 21600 21600" draw:type="mine" draw:modifiers="5400" draw:enhanced-path="M 0 0 L ?f0 0 21600 ?f1 0 21600 Z N" draw:text-areas="0 0 ?f0 21600" MORE><draw:equation draw:name="f0" draw:formula="${'$'}0 *2"/><draw:equation draw:name="f1" draw:formula="if(1,max(?f0 ,3)+width-width,0)"/></draw:enhanced-geometry>"""
        fun shape(more: String, transform: String = """svg:x="1cm" svg:y="1cm"""") = deck("""<draw:custom-shape draw:style-name="standard" svg:width="4cm" svg:height="2cm" $transform>${path.replace("MORE", more)}</draw:custom-shape>""").shapes.single() as SlideShape.Figure
        val p = shape("").look.geometry.outline(400.0, 200.0).paths.single()
        assertEquals("MLLLZ", p.ops)
        assertArrayEquals(floatArrayOf(0f, 0f, 200f, 0f, 400f, 100f, 0f, 200f), p.points, 0.5f)
        // Turned by the file and mirrored: the other way round.
        val turned = """draw:transform="rotate (-0.5235987755983) translate (5cm 5cm)""""
        assertEquals(30f, shape("", turned).frame.turned, 0.1f)
        assertEquals(330f, shape("""draw:mirror-horizontal="true"""", turned).frame.turned, 0.1f)
        assertEquals("both ways are none", 30f, shape("""draw:mirror-horizontal="true" draw:mirror-vertical="true"""", turned).frame.turned, 0.1f)
    }

    @Test
    fun linesHaveTheirPatternsAndEnds() {
        val pres = deck(
            """<draw:line draw:style-name="l1" svg:x1="1cm" svg:y1="5cm" svg:x2="6cm" svg:y2="2cm"/>""" +
                """<draw:connector draw:style-name="l1" draw:type="curve" svg:x1="1cm" svg:y1="1cm" svg:x2="3cm" svg:y2="2cm" svg:d="M1000 1000C2000 1000 2000 2000 3000 2000" svg:viewBox="0 0 2001 1001"/>""",
            autos = graphic("l1", """draw:stroke="dash" draw:stroke-dash="Dots" svg:stroke-width="0.1cm" svg:stroke-color="#00aa00" draw:marker-end="Arrow" draw:marker-end-width="0.3cm""""),
            styles = """<draw:stroke-dash draw:name="Dots" draw:style="round" draw:dots1="1" draw:dots1-length="0.1cm" draw:distance="0.2cm"/><draw:marker draw:name="Arrow" svg:viewBox="0 0 20 30" svg:d="M10 0l-10 30h20z"/>""",
        )
        val (line, bent) = pres.shapes.map { it as SlideShape.Figure }
        assertEquals("it goes up", listOf(false, true), listOf(line.frame.flipH, line.frame.flipV))
        assertNull(line.look.fill)
        assertEquals(cm(0.1f), line.look.stroke!!.widthPt, 0.01f)
        assertEquals(0xFF00AA00, line.look.stroke!!.color)
        assertEquals(Tip.Kind.TRIANGLE, line.look.stroke!!.end!!.kind)
        assertNull(line.look.stroke!!.start)
        assertEquals("places of the path are hundredths of a millimetre on the page", listOf(360_000L, 360_000L, 720_000L, 360_000L), bent.frame.let { listOf(it.x, it.y, it.width, it.height) })
    }

    @Test
    fun objectsAreShownByThePictureTheyBringAlong() {
        val drawing = "VCLMTF".toByteArray() + ByteArray(60)
        val pres = deck(
            """<draw:frame draw:style-name="standard" svg:x="1cm" svg:y="1cm" svg:width="8cm" svg:height="5cm"><draw:object xlink:href="./Object 1"/><draw:image xlink:href="./ObjectReplacements/Object 1"/></draw:frame>""",
            files = mapOf("Object 1/content.xml" to "<x/>".toByteArray(), "ObjectReplacements/Object 1" to drawing),
        )
        assertArrayEquals(drawing, (pres.shapes.single() as SlideShape.Picture).image)
    }

    // --- tables and the way into a new file ---------------------------------------------------------------

    @Test
    fun tablesKeepTheirCellsAndNumbers() {
        val cells = """<table:table-column table:style-name="co1" table:number-columns-repeated="2"/><table:table-row table:style-name="ro1"><table:table-cell table:style-name="ce1" table:number-columns-spanned="2"><text:p>Wide</text:p></table:table-cell><table:covered-table-cell/></table:table-row>""" +
            """<table:table-row table:style-name="ro1"><table:table-cell table:style-name="ce1"><text:list text:style-name="L1"><text:list-item><text:p>one</text:p></text:list-item><text:list-item><text:p>two</text:p></text:list-item></text:list></table:table-cell><table:table-cell><text:p>x</text:p></table:table-cell></table:table-row>"""
        val pres = deck(
            """<draw:frame svg:x="1cm" svg:y="1cm" svg:width="8cm" svg:height="2cm"><table:table>$cells</table:table></draw:frame>""",
            autos = """<style:style style:name="co1" style:family="table-column"><style:table-column-properties style:column-width="4cm"/></style:style><style:style style:name="ro1" style:family="table-row"><style:table-row-properties style:row-height="1cm"/></style:style>""" +
                """<style:style style:name="ce1" style:family="table-cell"><style:graphic-properties draw:fill="solid" draw:fill-color="#ffeeaa" fo:padding-left="0.5cm"/><style:paragraph-properties fo:border="0.03pt solid #ff0000"/></style:style>""" +
                """<text:list-style style:name="L1"><text:list-level-style-number text:level="1" style:num-suffix=")" style:num-format="1" text:start-value="3"><style:list-level-properties text:min-label-width="1cm"/></text:list-level-style-number></text:list-style>""",
        )
        fun check(what: String, p: Presentation) {
            val t = (p.shapes.single() as SlideShape.Table).layout
            assertEquals(what, listOf(cm(4f).toInt(), cm(4f).toInt()), t.columnsPt.map { it.toInt() })
            val wide = t.rows[0].cells.first { it.rowSpan > 0 }
            assertEquals(what, 2, wide.span)
            assertEquals(what, 0xFFFFEEAA, wide.fill)
            assertEquals("$what: the thinnest line is seen all the same", 0.5f, wide.left!!.widthPt, 0.01f)
            assertEquals(what, 0xFFFF0000, wide.left!!.color)
            assertEquals(what, cm(0.5f), wide.padding.left, 0.02f)
            assertEquals("$what: its numbers go on", listOf("3)", "4)"), t.rows[1].cells[0].items.filterIsInstance<LayoutItem.Para>().map { it.label?.text?.trim() })
        }
        check("read", pres)
        check("saved", pres.converted())
    }

    @Test
    fun picturesHaveTheirKindInTheNewFile() {
        // A file of Windows drawings under a name that says something else, and one that Office does not know.
        val old = byteArrayOf(0xD7.toByte(), 0xCD.toByte(), 0xC6.toByte(), 0x9A.toByte()) + ByteArray(40)
        val star = "VCLMTF".toByteArray() + ByteArray(60)
        fun image(path: String) = """<draw:frame draw:style-name="standard" svg:x="1cm" svg:y="1cm" svg:width="2cm" svg:height="2cm"><draw:image xlink:href="$path"/></draw:frame>"""
        val pres = deck(image("Pictures/a.png") + image("Pictures/b.svm") + image("Pictures/a.png"), files = mapOf("Pictures/a.png" to old, "Pictures/b.svm" to star))
        assertEquals(3, pres.shapes.size)
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3)
        val made = PptxSlides.toPackage(pres) { if (it.contentEquals(star)) png else null }
        val media = made.entries.keys.filter { it.startsWith("ppt/media/") }
        assertEquals("each of them once", listOf("ppt/media/image1.wmf", "ppt/media/image2.png"), media)
        assertArrayEquals(png, made.bytes(media[1]))
        val types = XmlParser.parse(made.bytes("[Content_Types].xml")!!).children("Default").associate { it.attr("Extension") to it.attr("ContentType") }
        assertEquals("image/x-wmf" to "image/png", types["wmf"] to types["png"])
    }
}
