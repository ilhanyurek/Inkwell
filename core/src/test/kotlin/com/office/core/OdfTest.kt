package com.office.core

import com.office.core.formula.FormulaEngine
import com.office.core.odf.OdfFormula
import com.office.core.odf.OdpReader
import com.office.core.odf.OdsReader
import com.office.core.odf.OdsWriter
import com.office.core.odf.OdtReader
import com.office.core.odf.OdtWriter
import com.office.core.pptx.SlideShape
import com.office.core.sheet.CellRef
import com.office.core.text.Alignment
import com.office.core.text.EMBED_CHAR
import com.office.core.text.EmbedKind
import com.office.core.text.InlineAttr
import com.office.core.text.ListType
import com.office.core.text.ParagraphStyle
import com.office.core.text.RichText
import com.office.core.zip.ZipPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/** OpenDocument files made by LibreOffice from the python-made fixtures. */
class OdfTest {

    private fun fixture(name: String) = ZipPackage.read(ByteArrayInputStream(javaClass.getResourceAsStream("/fixtures/$name")!!.use { it.readBytes() }))

    private val outDir = File("build/fixture-out").apply { mkdirs() }

    private fun texts(doc: com.office.core.text.TextDocument) = doc.paragraphs.map { it.text.replace(EMBED_CHAR.toString(), "") }

    @Test fun readsOdt() {
        val doc = OdtReader.read(fixture("report.odt"))
        val texts = texts(doc)
        assertEquals("Quarterly Report", texts[0])
        assertEquals(ParagraphStyle.HEADING1, doc.paragraphs[0].style)
        assertEquals(ParagraphStyle.HEADING2, doc.paragraphs.first { it.text == "Highlights" }.style)
        assertEquals(ListType.BULLET, doc.paragraphs.first { it.text == "Ankara office opened" }.list)
        assertEquals(ListType.NUMBERED, doc.paragraphs.first { it.text == "Plan" }.list)
        val revenue = doc.paragraphs.first { it.text.startsWith("Revenue grew") }
        assertTrue(revenue.runs.any { it.text == "strongly" && it.bold })
        assertTrue(revenue.runs.any { it.text == "Q3" && it.italic && it.sizePt == 14f })
        assertEquals(Alignment.CENTER, doc.paragraphs.first { it.text == "Centered closing line." }.alignment)
        val table = doc.embeds.values.first { it.kind == EmbedKind.TABLE }
        assertEquals(listOf("City", "Q2", "Q3"), table.tableRows[0])
        assertTrue(doc.embeds.values.any { it.kind == EmbedKind.IMAGE })
        assertTrue(doc.embeds.values.any { it.kind == EmbedKind.LINK && it.label == "our site" })
        assertTrue(doc.paragraphs.any { doc.readableText(it) == "Visit our site for more." })
    }

    @Test fun odtRoundTripKeepsContentAndEdits() {
        val src = fixture("report.odt")
        val doc = OdtReader.read(src)
        var rt = RichText.fromDocument(doc)
        val at = rt.text.indexOf("Details below.")
        rt = rt.replace(at, at, "Edited  twice. ", rt.styleAt(at))
        val bold = rt.text.indexOf("Edited")
        rt = rt.toggleInline(bold, bold + 6, InlineAttr.BOLD)
        val closing = rt.text.indexOf("Centered closing line.")
        rt = rt.setAlignment(closing, closing, Alignment.END)
        val out = ByteArrayOutputStream()
        OdtWriter.write(rt.toDocument(embeds = doc.embeds), out, src)
        File(outDir, "report-edited.odt").writeBytes(out.toByteArray())

        val pkg = ZipPackage.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals("mimetype", pkg.entries.keys.first())
        val back = OdtReader.read(pkg)
        val revenue = back.paragraphs.first { it.text.startsWith("Revenue grew") }
        assertTrue(revenue.text.contains("Edited  twice. Details below."))
        assertTrue(revenue.runs.any { it.text == "Edited" && it.bold })
        assertTrue(revenue.runs.any { it.text == "Q3" && it.italic })
        assertEquals(Alignment.END, back.paragraphs.first { it.text == "Centered closing line." }.alignment)
        assertEquals(texts(doc).size, texts(back).size)
        assertEquals(ListType.NUMBERED, back.paragraphs.first { it.text == "Plan" }.list)
        assertTrue(pkg.entries.keys.any { it.startsWith("Pictures/") })
    }

    /** An OpenDocument text with this [body] and these automatic [styles]. */
    private fun odt(body: String, styles: String = "", manifest: String = ""): ZipPackage {
        val content = """<office:document-content ${com.office.core.odf.Odf.ROOT_NS} office:version="1.3"><office:automatic-styles>$styles</office:automatic-styles><office:body><office:text>$body</office:text></office:body></office:document-content>"""
        return ZipPackage(mapOf("mimetype" to com.office.core.odf.Odf.ODT_MIME, "META-INF/manifest.xml" to manifest, "content.xml" to content).mapValues { it.value.toByteArray() })
    }

    private fun content(pkg: ZipPackage) = String(pkg.bytes("content.xml")!!)

    /** The text of [src] after [change] was made to it in the editor. */
    private fun saved(src: ZipPackage, change: (RichText) -> RichText = { it }): ZipPackage {
        val doc = OdtReader.read(src)
        val out = ByteArrayOutputStream()
        OdtWriter.write(change(RichText.fromDocument(doc)).toDocument(embeds = doc.embeds), out, src)
        return ZipPackage.read(out.toByteArray())
    }

    private val listed = """<text:tracked-changes><text:changed-region text:id="c1"/></text:tracked-changes><text:p text:style-name="P1">Start</text:p>""" +
        """<text:section text:name="Part"><text:list xml:id="l1" text:style-name="L1"><text:list-item text:start-value="4"><text:p text:style-name="P1">Fruit</text:p>""" +
        """<text:list><text:list-item><text:p>Apple</text:p></text:list-item><text:list-item><text:p>Pear</text:p></text:list-item></text:list></text:list-item>""" +
        """<text:list-item><text:p>Bread</text:p></text:list-item></text:list></text:section><text:h text:style-name="H" text:outline-level="5">Deep</text:h>"""

    @Test fun whatNobodyChangedIsSavedAsItWas() {
        val src = odt(listed)
        assertEquals(src.xml("content.xml")!!.child("body")!!.let(com.office.core.xml.XmlWriter::write), saved(src).xml("content.xml")!!.child("body")!!.let(com.office.core.xml.XmlWriter::write))
    }

    @Test fun newItemsStandInTheListTheyWereTypedIn() {
        val out = content(saved(odt(listed)) { rt -> val at = rt.text.indexOf("Apple") + 5; rt.replace(at, at, "\nPlum", rt.styleAt(at - 1)) })
        assertTrue(out, """<text:p text:style-name="P1">Fruit</text:p><text:list><text:list-item><text:p>Apple</text:p></text:list-item><text:list-item>""" in out)
        assertTrue(out, Regex("""<text:list-item><text:p[^>]*>Plum</text:p></text:list-item><text:list-item><text:p>Pear</text:p></text:list-item></text:list></text:list-item><text:list-item><text:p>Bread""").containsMatchIn(out))
        assertEquals(1, Regex("text:start-value").findAll(out).count())
    }

    @Test fun aListDividedInTwoGoesOnCounting() {
        val out = content(saved(odt(listed)) { rt -> val at = rt.text.indexOf("Pear"); rt.toggleList(at, at + 1, ListType.BULLET) })
        assertTrue(out, Regex("""Apple</text:p></text:list-item></text:list></text:list-item></text:list><text:p[^>]*>Pear</text:p>""").containsMatchIn(out))
        assertTrue(out, "text:continue-numbering=\"true\"" in out)
        assertEquals(1, Regex("<text:section").findAll(out).count())
        assertEquals(1, Regex("xml:id=\"l1\"").findAll(out).count())
    }

    @Test fun textKeepsItsLookWhenPartOfItChanges() {
        val styles = """<style:style style:name="T1" style:family="text"><style:text-properties fo:color="#ff0000" fo:font-weight="bold"/></style:style><style:style style:name="T2" style:family="text"><style:text-properties fo:font-size="20pt"/></style:style>""" +
            """<style:style style:name="P1" style:family="paragraph" style:parent-style-name="Standard" style:master-page-name="Wide"><style:paragraph-properties fo:margin-left="1cm"/></style:style>"""
        val src = odt("""<text:p text:style-name="P1">One <text:span text:style-name="T1">red <text:span text:style-name="T2">large</text:span></text:span><text:s text:c="2"/>end</text:p><text:h text:style-name="H" text:outline-level="5">Deep</text:h>""", styles)
        val pkg = saved(src) { rt ->
            val at = rt.text.indexOf("large")
            rt.toggleInline(at, at + 5, InlineAttr.BOLD).setAlignment(0, 1, Alignment.CENTER).let { r -> r.replace(r.text.length, r.text.length, "er", r.styleAt(r.text.length - 1)) }
        }
        val out = content(pkg)
        assertTrue(out, Regex("""<text:span text:style-name="T1"><text:span text:style-name="T2"><text:span text:style-name="IwT1">large""").containsMatchIn(out))
        assertTrue(out, "fo:font-weight=\"normal\"" in out)
        // The page and the indent of the paragraph stay with it.
        assertTrue(out, Regex("""style:name="IwP1"[^>]*style:master-page-name="Wide"><style:paragraph-properties fo:margin-left="1cm" fo:text-align="center"/>""").containsMatchIn(out))
        assertTrue(out, """text:outline-level="5">Deeper</text:h>""" in out)
        assertEquals("One red large  end", OdtReader.read(pkg).paragraphs[0].text)
    }

    @Test fun halvesOfMarksDoNotStayAlone() {
        val src = odt("""<text:p>One <text:bookmark-start text:name="b"/>two</text:p><text:p>three<text:bookmark-end text:name="b"/> four</text:p>""")
        val out = content(saved(src) { rt -> val from = rt.text.indexOf("three"); rt.replace(from, rt.text.length, "five", rt.styleAt(0)) })
        assertTrue(out, "bookmark" !in out && "five" in out)
        assertEquals(2, Regex("bookmark-").findAll(content(saved(src))).count())
    }

    @Test fun cellsShowAllOfTheirText() {
        val table = """<table:table table:name="T"><table:table-row><table:table-cell><text:list><text:list-item><text:p>a<text:tab/>b</text:p></text:list-item></text:list><text:h>c<text:s text:c="2"/>d</text:h></table:table-cell></table:table-row></table:table>"""
        assertEquals(listOf(listOf("a\tb\nc  d")), OdtReader.read(odt(table)).embeds.values.first { it.kind == EmbedKind.TABLE }.tableRows)
    }

    @Test(expected = com.office.core.doc.EncryptedFileException::class) fun filesWithAPasswordSaySo() {
        com.office.core.odf.Odf.isOdf(odt("", manifest = "<manifest:encryption-data/>"))
    }

    @Test fun newOdt() {
        var rt = RichText.plain("Title\nFirst item\nSecond item\nPlain  text")
        rt = rt.setParagraphStyle(0, 0, ParagraphStyle.HEADING1)
        rt = rt.toggleList(6, 20, ListType.BULLET)
        val out = ByteArrayOutputStream()
        OdtWriter.write(rt.toDocument(), out, null)
        File(outDir, "new.odt").writeBytes(out.toByteArray())
        val back = OdtReader.read(ZipPackage.read(ByteArrayInputStream(out.toByteArray())))
        assertEquals(listOf("Title", "First item", "Second item", "Plain  text"), texts(back))
        assertEquals(ParagraphStyle.HEADING1, back.paragraphs[0].style)
        assertEquals(ListType.BULLET, back.paragraphs[2].list)
    }

    @Test fun formulasConvertBothWays() {
        assertEquals("=SUM(A1:B3)*Notes!C4", OdfFormula.toExcel("of:=SUM([.A1:.B3])*[\$Notes.C4]"))
        assertEquals("=IF(D6>1000,\"a;b\",'My sheet'!A1)", OdfFormula.toExcel("of:=IF([.D6]>1000;\"a;b\";[\$'My sheet'.A1])"))
        assertEquals("of:=SUM([.A1:.B3]);[\$Notes.C4]".replace(");", ")*"), OdfFormula.toOdf("=SUM(A1:B3)*Notes!C4"))
        assertEquals("of:=LOG10([.A1];\"x,y\")", OdfFormula.toOdf("=LOG10(A1,\"x,y\")"))
        assertEquals("of:=[\$'My sheet'.A1:.B2]", OdfFormula.toOdf("='My sheet'!A1:B2"))
    }

    @Test fun readsAndWritesOds() {
        val src = fixture("budget.ods")
        val wb = OdsReader.read(src)
        assertEquals(listOf("Sales", "Notes"), wb.sheets.map { it.name })
        val sales = wb.sheets[0]
        val engine = FormulaEngine(wb)
        fun v(ref: String) = engine.display(sales, CellRef.parse(ref)!!)
        assertEquals("Kalem", v("A2"))
        assertEquals("420", v("D2"))
        assertEquals("1750", v("D6"))
        assertEquals("good", v("B8"))
        assertEquals("3500", engine.display(wb.sheets[1], CellRef(0, 1)))
        assertTrue(sales.style(CellRef(0, 0)).bold)
        assertEquals("=SUM(B2:B4)", sales[CellRef.parse("B6")!!])

        sales[CellRef.parse("B2")!!] = "130"
        sales.setStyle(CellRef.parse("A3")!!, sales.style(CellRef.parse("A3")!!).copy(italic = true))
        val out = ByteArrayOutputStream()
        OdsWriter.write(wb, out, src)
        File(outDir, "budget-edited.ods").writeBytes(out.toByteArray())
        val again = OdsReader.read(ZipPackage.read(ByteArrayInputStream(out.toByteArray())))
        val e2 = FormulaEngine(again)
        assertEquals("1785", e2.display(again.sheets[0], CellRef.parse("D6")!!))
        assertEquals("3570", e2.display(again.sheets[1], CellRef(0, 1)))
        assertTrue(again.sheets[0].style(CellRef.parse("A3")!!).italic)
        assertTrue(again.sheets[0].style(CellRef(0, 0)).bold)
        assertEquals(sales.columnWidth(0)!!, again.sheets[0].columnWidth(0)!!, 0.01f)
    }

    @Test fun readsOdp() {
        val pres = OdpReader.read(fixture("deck.odp"))
        assertEquals(3, pres.slides.size)
        val titles = pres.slides.map { s -> s.shapes.filterIsInstance<SlideShape.TextBox>().firstOrNull { it.isTitle }?.paragraphs?.joinToString { it.text } }
        assertEquals("Inkwell Deck", titles[0])
        assertEquals("Agenda", titles[1])
        val agenda = pres.slides[1].shapes.filterIsInstance<SlideShape.TextBox>().first { !it.isTitle }
        assertEquals(listOf("Introduction", "Numbers", "Next steps"), agenda.paragraphs.take(3).map { it.text })
        assertTrue(agenda.paragraphs.first().bullet)
        assertEquals("Speaker note for agenda", pres.slides[1].notes)
        assertTrue(pres.aspectRatio > 1.3f)
    }
}
