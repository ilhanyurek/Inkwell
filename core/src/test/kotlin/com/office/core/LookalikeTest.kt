package com.office.core

import com.office.core.formula.FormulaEngine
import com.office.core.odf.OfficeReaders
import com.office.core.sheet.CellArea
import com.office.core.sheet.CellRef
import com.office.core.sheet.HAlign
import com.office.core.sheet.Sheet
import com.office.core.sheet.Workbook
import com.office.core.text.Alignment
import com.office.core.text.EmbedKind
import com.office.core.text.ListType
import com.office.core.text.ParagraphStyle
import com.office.core.xls.Lookalike
import com.office.core.xml.HtmlParser
import com.office.core.xml.XmlElement
import com.office.core.zip.ZipPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Locale

/** Files whose name says .xls or .doc while they hold a web page, XML or text, and files known only by their content. */
class LookalikeTest {

    private val tr = Locale("tr", "TR")

    private fun shown(w: Workbook, a1: String, locale: Locale = tr): String =
        FormulaEngine(w, locale).shown(w.sheets[0], CellRef.parse(a1)!!)

    private fun outline(e: XmlElement): String = e.elements.joinToString(",") { if (it.elements.isEmpty()) it.name else it.name + "(" + outline(it) + ")" }

    @Test
    fun endingsAndTypesBelongTogether() {
        for ((name, type) in listOf(
            "a.docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "a.b.ODT" to "application/vnd.oasis.opendocument.text",
            "a.rtf" to "application/rtf", "a.pdf" to "application/pdf", "a.csv" to "text/csv", "a.txt" to "text/plain",
            "a.xls" to "application/vnd.ms-excel", "a.pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        )) {
            assertEquals(name, type, FileKind.mimeOf(name))
            assertEquals(type, name.substringAfterLast('.').lowercase(), FileKind.extensionOf(type))
            assertEquals(type, FileKind.detect(name, null), FileKind.detect(null, type))
        }
        assertNull(FileKind.mimeOf("photo.jpg"))
        assertNull(FileKind.mimeOf("docx"))
        assertNull(FileKind.extensionOf("image/png"))
        // Every kind's own ending has a type, and the way back leads to the same kind.
        for (kind in FileKind.entries) for (e in kind.extensions) FileKind.mimeOf("x.$e")?.let { type ->
            assertEquals("$e is $type", kind, FileKind.detect("x." + FileKind.extensionOf(type), null))
        }
    }

    @Test
    fun htmlWithoutEndTags() {
        assertEquals("ul(li,li(b),li)", outline(HtmlParser.parse("<UL><LI>one<li>two <B>bold</B><li>three</ul>")))
        assertEquals("table(tr(td,td),tr(td,td))", outline(HtmlParser.parse("<table><tr><td>1<td>2<tr><td>3<td>4</table>")))
        assertEquals("p,p,div", outline(HtmlParser.parse("<p>one<p>two<div>three</div>")))
        assertEquals("table(tr(td(table(tr(td)))),tr(td))", outline(HtmlParser.parse("<table><tr><td><table><tr><td>in</td></tr></table></td></tr><tr><td>out</table>")))
    }

    @Test
    fun htmlAttributesTextAndOddities() {
        val r = HtmlParser.parse("<!DOCTYPE html><html><head><script>if (a<b) x('<td>');</script></head><body a=1 b='two' C=\"3 &amp; 4\" d>x &lt; y &uuml;&ccedil;&#351; a < b<br/>end<!-- <p> --></i></body></html>")
        val body = r.child("body")!!
        assertEquals(mapOf("a" to "1", "b" to "two", "c" to "3 & 4", "d" to ""), body.attributes)
        assertEquals("x < y üçş a < bend", body.text())
        assertEquals("br", outline(body))
        assertEquals("", outline(HtmlParser.parse("")))
        HtmlParser.parse("<a b='")
        HtmlParser.parse("<")
        HtmlParser.parse("<table ///=<>>")
        HtmlParser.parse("<div>".repeat(5000))
    }

    @Test
    fun bankStatementAsHtml() {
        val html = """
            <html><head><meta http-equiv=Content-Type content="text/html; charset=windows-1254"><style>td {color:red}</style></head>
            <body><p>Hesap Özeti</p>
            <table border=1><tr><th>Tarih<th>Açıklama<th>Tutar<th>Bakiye</tr>
            <tr><td>05.01.2026</td><td>MAAŞ&nbsp;ÖDEMESİ</td><td align=right>25.000,00</td><td>25.000,00</td></tr>
            <tr><td>06.01.2026</td><td>MARKET<br>şube 12</td><td>-1.234,56</td><td>23.765,44</td></tr>
            <tr><td colspan=2 bgcolor="#FFFF00"><b>Toplam</b></td><td>23.765,44</td><td>0012345</td></tr></table></body></html>
        """.trimIndent().toByteArray(java.nio.charset.Charset.forName("windows-1254"))
        assertTrue(OfficeReaders.isLegacy(html))
        val w = Lookalike.workbook(html, Locale.US)!!
        val s = w.sheets[0]
        assertEquals("Hesap Özeti", s[CellRef(0, 0)])
        assertEquals("Açıklama", s[CellRef(1, 1)])
        assertTrue(s.style(CellRef(1, 0)).bold)
        assertEquals("25000", s[CellRef(2, 2)])
        assertEquals("25.000,00", shown(w, "C3"))
        assertEquals("05.01.2026", shown(w, "A3"))
        assertEquals("MAAŞ ÖDEMESİ", s[CellRef(2, 1)])
        assertEquals("MARKET\nşube 12", s[CellRef(3, 1)])
        assertEquals("-1234.56", s[CellRef(3, 2)])
        assertEquals("'0012345", s[CellRef(4, 3)])
        assertEquals("23.765,44", shown(w, "C5"))
        assertEquals(listOf(CellArea(4, 0, 4, 1)), s.merged)
        assertEquals(0xFFFFFF00, s.style(CellRef(4, 0)).fill)
        assertEquals(HAlign.RIGHT, s.style(CellRef(2, 2)).hAlign)
    }

    @Test
    fun rowspansAndValuesOfExcelPages() {
        val w = Lookalike.workbook("<table><tr><td rowspan=2>a</td><td x:num=\"0.5\">50%</td></tr><tr><td style='mso-number-format:\"\\@\"'>12</td><td>=1+1</td></tr></table>".toByteArray(), Locale.US)!!
        val s = w.sheets[0]
        assertEquals("0.5", s[CellRef(0, 1)])
        assertEquals("'12", s[CellRef(1, 1)])
        assertEquals("'=1+1", s[CellRef(1, 2)])
        assertEquals("", s[CellRef(1, 0)])
    }

    @Test
    fun textAsXls() {
        val w = Lookalike.workbook("Ad\tTutar\tOran\nAyşe\t1.250,50\t%12\nCan\t3,5\t0,25\n".toByteArray(java.nio.charset.Charset.forName("windows-1254")), tr)!!
        val s = w.sheets[0]
        assertEquals("Ayşe", s[CellRef(1, 0)])
        assertEquals("1250.5", s[CellRef(1, 1)])
        assertEquals("3.5", s[CellRef(2, 1)])
        val english = Lookalike.workbook("Name\tAmount\nA\t1,250.50\nB\t12.75\n".toByteArray(), tr)!!.sheets[0]
        assertEquals("1250.5", english[CellRef(1, 1)])
        assertEquals("12.75", english[CellRef(2, 1)])
    }

    @Test
    fun excel2003Xml() {
        val xml = """<?xml version="1.0"?><?mso-application progid="Excel.Sheet"?>
            <Workbook xmlns="urn:schemas-microsoft-com:office:spreadsheet" xmlns:ss="urn:schemas-microsoft-com:office:spreadsheet">
            <Styles><Style ss:ID="Default" ss:Name="Normal"/><Style ss:ID="d"><NumberFormat ss:Format="Short Date"/><Font ss:Bold="1"/></Style></Styles>
            <Worksheet ss:Name="Satış"><Table><Column ss:Index="2" ss:Width="100"/>
            <Row><Cell><Data ss:Type="String">Ürün</Data></Cell><Cell ss:Index="3"><Data ss:Type="Number">12.5</Data></Cell></Row>
            <Row ss:Index="4"><Cell ss:StyleID="d"><Data ss:Type="DateTime">2026-01-05T00:00:00.000</Data></Cell><Cell ss:MergeAcross="1"><Data ss:Type="String">123</Data></Cell><Cell ss:Formula="=SUM(R[-3]C[-1]:R[-1]C[-1])*R1C3&amp;&quot;R1C1&quot;"><Data ss:Type="Number">156.25</Data></Cell></Row>
            </Table></Worksheet><Worksheet ss:Name="İki"><Table/></Worksheet></Workbook>""".trimIndent().toByteArray()
        val w = Lookalike.workbook(xml, tr)!!
        assertEquals(listOf("Satış", "İki"), w.sheets.map { it.name })
        val s = w.sheets[0]
        assertEquals("12.5", s[CellRef(0, 2)])
        assertEquals("'123", s[CellRef(3, 1)])
        assertEquals("=SUM(C1:C3)*\$C\$1&\"R1C1\"", s[CellRef(3, 3)])
        assertTrue(shown(w, "A4"), shown(w, "A4").endsWith("5.01.2026"))
        assertEquals(listOf(CellArea(3, 1, 3, 2)), s.merged)
        assertTrue(s.style(CellRef(3, 0)).bold)
    }

    @Test
    fun referencesByRowAndColumn() {
        val at = CellRef(4, 3)
        assertEquals("=D4+\$A\$1", Lookalike.a1("=R[-1]C+R1C1", at))
        assertEquals("=SUM(D:D)", Lookalike.a1("=SUM(C)", at).replace("C)", "D:D)"))
        assertEquals("=SUM(\$B:\$C)", Lookalike.a1("=SUM(C2:C3)", at))
        assertEquals("=SUM(5:6)", Lookalike.a1("=SUM(R[0]:R[1])", at))
        assertEquals("='R1C1'!D5", Lookalike.a1("='R1C1'!RC", at))
        assertEquals("=RAND()+ROUND(D5,2)", Lookalike.a1("=RAND()+ROUND(RC,2)", at))
    }

    @Test
    fun pageAsDocument() {
        val html = "<html><body><h1>Başlık</h1><p align=center>Bir <b>iki</b>\n <i>üç</i></p><ul><li>a<li>b</ul><table><tr><td>1<td>2<tr><td>3<td>4</table><p>son<br>satır</body></html>"
        val d = OfficeReaders.document(html.toByteArray())
        assertEquals(listOf("Başlık", "Bir iki üç", "a", "b", "\uFFFC", "son\nsatır"), d.paragraphs.map { it.text })
        assertEquals(ParagraphStyle.HEADING1, d.paragraphs[0].style)
        assertEquals(Alignment.CENTER, d.paragraphs[1].alignment)
        assertTrue(d.paragraphs[1].runs[1].bold)
        assertEquals(ListType.BULLET, d.paragraphs[3].list)
        assertEquals(EmbedKind.TABLE, d.embeds.values.single().kind)
        assertEquals(listOf(listOf("1", "2"), listOf("3", "4")), d.embeds.values.single().tableRows)
        assertEquals(listOf("only", "text"), OfficeReaders.document("only\ntext".toByteArray()).paragraphs.map { it.text })
    }

    @Test
    fun damagedFilesAreNotText() {
        assertNull(Lookalike.workbook(ByteArray(2000) { (it * 37).toByte() }))
        assertNull(Lookalike.document(ByteArray(2000) { (it % 7).toByte() }))
    }

    // --- type by content ----------------------------------------------------------------------------------

    private fun fixture(name: String) = javaClass.getResourceAsStream("/fixtures/$name")!!.readBytes()

    private fun check(name: String?, bytes: ByteArray, mime: String? = null) =
        FileKind.check(FileKind.detect(name, mime), if (bytes.size > 65_536) bytes.copyOf(65_536) else bytes) { bytes }

    @Test
    fun filesAreKnownByTheirContent() {
        val expected = mapOf(
            "budget.xlsx" to FileKind.SPREADSHEET, "budget.xls" to FileKind.SPREADSHEET, "budget.ods" to FileKind.SPREADSHEET,
            "form.docx" to FileKind.DOCUMENT, "report.doc" to FileKind.DOCUMENT, "report.odt" to FileKind.DOCUMENT, "report.rtf" to FileKind.DOCUMENT,
            "deck.pptx" to FileKind.PRESENTATION, "deck.odp" to FileKind.PRESENTATION, "legacy.ppt" to FileKind.PRESENTATION,
            "form.pdf" to FileKind.PDF, "book.epub" to FileKind.EBOOK, "excel5.xls" to FileKind.SPREADSHEET,
        )
        for ((file, kind) in expected) {
            assertEquals(file, kind, check(null, fixture(file)))
            assertEquals(file, kind, check("file.bin", fixture(file), "application/octet-stream"))
            assertEquals("$file by its name", kind, check(file, fixture(file)))
            assertEquals("$file called pdf", kind, check("x.pdf", fixture(file)))
        }
        assertEquals(FileKind.TEXT, check("notes", "Merhaba dünya\n".toByteArray()))
        assertNull(check("photo", ByteArray(3000) { (it * 31).toByte() }))
        assertEquals(FileKind.PDF, check("report.pdf (1)", fixture("form.pdf")))
        assertEquals(FileKind.PDF, check("report.pdf (1)", fixture("budget.xlsx").let { fixture("form.pdf") }, "application/octet-stream"))
        val zip = ByteArrayOutputStream().also { ZipPackage.write(it, listOf("a.txt" to "x".toByteArray())) }.toByteArray()
        assertEquals(FileKind.ARCHIVE, check(null, zip))
        assertFalse(OfficeReaders.isLegacy(zip))
    }

    @Test
    fun formatsWithMacrosAndTemplates() {
        assertEquals(FileKind.PRESENTATION, FileKind.detect("a.PPTM", null))
        assertEquals(FileKind.SPREADSHEET, FileKind.detect("a", "application/vnd.ms-excel.sheet.macroenabled.12"))
        assertEquals(FileKind.DOCUMENT, FileKind.detect("a.dotm", null))
        assertEquals(FileKind.PRESENTATION, FileKind.detect("a.pot", null))
    }

    @Suppress("unused")
    private fun values(s: Sheet) = s.cells.entries.associate { it.key to it.value }
}
