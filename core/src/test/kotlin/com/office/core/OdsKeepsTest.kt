package com.office.core

import com.office.core.formula.FormulaEngine
import com.office.core.formula.FunctionNames
import com.office.core.odf.OdfFormats
import com.office.core.odf.OdfFormula
import com.office.core.odf.OdsReader
import com.office.core.odf.OdsWriter
import com.office.core.odf.OfficeReaders
import com.office.core.sheet.BorderSide
import com.office.core.sheet.CellArea
import com.office.core.sheet.CellBorders
import com.office.core.sheet.CellRef
import com.office.core.sheet.CellStyle
import com.office.core.sheet.ChartType
import com.office.core.sheet.DefinedName
import com.office.core.sheet.HAlign
import com.office.core.sheet.Sheet
import com.office.core.sheet.Value
import com.office.core.sheet.Workbook
import com.office.core.xlsx.XlsxWriter
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlParser
import com.office.core.zip.ZipPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Locale

/** OpenDocument spreadsheets keep what this app does not show, and follow what is changed. */
class OdsKeepsTest {

    private fun bytes(name: String) = javaClass.getResourceAsStream("/fixtures/$name")!!.readBytes()
    private fun ref(s: String) = CellRef.parse(s)!!

    private fun ZipPackage.content() = String(entries["content.xml"]!!, Charsets.UTF_8)

    private fun XmlElement.descendants(name: String): Sequence<XmlElement> =
        elements.asSequence().flatMap { sequenceOf(it) + it.descendants(name) }.filter { it.localName == name }

    private fun saved(book: Workbook, original: ByteArray? = null): Pair<Workbook, ZipPackage> {
        val out = ByteArrayOutputStream()
        OdsWriter.write(book, out, original?.let { ZipPackage.read(it) })
        val pkg = ZipPackage.read(out.toByteArray())
        return OdsReader.read(pkg) to pkg
    }

    @Test fun chartsAreShown() {
        val book = OfficeReaders.workbook(bytes("complex.ods"))
        val charts = book.sheets.flatMap { it.charts }
        assertEquals(listOf(ChartType.COLUMN, ChartType.LINE), charts.map { it.type })
        val (bars, line) = charts
        assertEquals(ref("A2") to ref("A6"), bars.categories!!.from to bars.categories!!.to)
        assertEquals(ref("B2") to ref("B6"), bars.series.single().values!!.from to bars.series.single().values!!.to)
        val names = book.sheet(bars.series.single().nameRef!!.sheet!!)!!
        assertEquals(names.cells[ref("B1")], names.cells[bars.series.single().nameRef!!.from])
        assertEquals(ref("C2") to ref("C6"), line.series.single().values!!.from to line.series.single().values!!.to)
    }

    @Test(timeout = 20_000) fun impossibleRepeatsDoNotTakeForever() {
        val content = """<?xml version="1.0" encoding="UTF-8"?><office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" office:version="1.3"><office:body><office:spreadsheet><table:table table:name="S"><table:table-column table:number-columns-repeated="2147483647"/>""" +
            """<table:table-row table:number-rows-repeated="2147483647"><table:table-cell table:number-columns-repeated="2147483647"/></table:table-row><table:table-row><table:table-cell office:value-type="float" office:value="7"/></table:table-row></table:table></office:spreadsheet></office:body></office:document-content>"""
        val out = ByteArrayOutputStream()
        ZipPackage.write(out, listOf("mimetype" to "application/vnd.oasis.opendocument.spreadsheet".toByteArray(), "content.xml" to content.toByteArray()))
        val book = OfficeReaders.workbook(out.toByteArray())
        book.sheets[0].cells[ref("B2")] = "typed"
        assertEquals("typed", saved(book, out.toByteArray()).first.sheets[0].cells[ref("B2")])
    }

    @Test fun formulasInBothSpellings() {
        val pairs = listOf(
            "of:=SUM([.A1:.B3])*[\$Notes.C4]" to "=SUM(A1:B3)*Notes!C4",
            "of:=SUM([.A1:.A3]~[.C1:.C3])" to null,
            "of:=SUM(([.A1:.A3]~[.C1:.C3]))" to "=SUM((A1:A3,C1:C3))",
            "of:=[.A1:.C3]![.B2:.D4]" to "=A1:C3 B2:D4",
            "of:=SUM({1;2|3;4})" to "=SUM({1,2;3,4})",
            "of:=IF([.\$A\$1]>1;TRUE();\"a;b\"\"c\")" to "=IF(\$A\$1>1,TRUE(),\"a;b\"\"c\")",
            "of:=[\$'My sheet'.A1:.B2]" to "='My sheet'!A1:B2",
            "of:=SUM([.A:.A];[.1:.3])" to "=SUM(A:A,1:3)",
            "of:=COM.MICROSOFT.XLOOKUP([.A1];[.B1:.B9];[.C1:.C9])" to "=XLOOKUP(A1,B1:B9,C1:C9)",
            "of:=IFNA([.A1];0)" to "=IFNA(A1,0)",
            "of:=FORMULA([.A1])" to "=FORMULATEXT(A1)",
            "of:=[.#REF!]+1" to null,
        )
        for ((odf, excel) in pairs) {
            if (excel != null) {
                assertEquals(excel, OdfFormula.toExcel(odf))
                assertEquals(odf, OdfFormula.toOdf(excel))
            }
        }
        assertEquals("=#REF!+1", OdfFormula.toExcel("of:=[.#REF!]+1"))
        assertEquals("=LOG10(A1,\"x,y\")", OdfFormula.toExcel("of:=LOG10([.A1];\"x,y\")"))
        assertEquals("a formula without a prefix", "=SUM(A1:A2)", OdfFormula.toExcel("=SUM([.A1:.A2])"))
        assertEquals("of:=IF([.A1];TRUE();FALSE())", OdfFormula.toOdf("=IF(A1,TRUE,FALSE)"))
    }

    @Test fun addresses() {
        assertEquals("'My sheet'!A1:B2", OdfFormula.address("'My sheet'.A1:'My sheet'.B2"))
        assertEquals("Notes!\$A\$1:\$B\$2", OdfFormula.address("\$Notes.\$A\$1:.\$B\$2"))
        assertEquals("\$'My sheet'.\$A\$1:\$'My sheet'.\$B\$2", OdfFormula.toAddress("'My sheet'!\$A\$1:\$B\$2"))
        assertNull(OdfFormula.address("no address"))
        val moved = OdfFormula.changed("Sales.A1:Sales.B2 'My sheet'.C3 Gone.A1") { r -> if (r.startsWith("Gone")) "#REF!" else r.replace("A1", "A2") }
        assertEquals("Sales.A2:Sales.B2 'My sheet'.C3", moved)
    }

    @Test fun numberFormats() {
        for (code in listOf(
            "0.00", "#,##0", "#,##0.00", "0%", "0.0%", "0.00E+00", "# ?/?", "# ??/??", "yyyy-mm-dd", "dd/mm/yyyy", "d mmmm yyyy", "dddd, dd mmm yy", "hh:mm:ss", "h:mm AM/PM", "[hh]:mm:ss",
            "#,##0.00\" ₺\"", "\"€\"#,##0.00", "0.00;[Red]-0.00", "[<5][Red]0;0", "0;-0;\"nil\"", "@", "000-0000", "#,##0,", "mm:ss.0", "0.0##",
        )) {
            val xml = OdfFormats.write(code, "N1")!!
            val root = XmlParser.parse(
                """<r xmlns:number="urn:n" xmlns:style="urn:s" xmlns:fo="urn:f">$xml</r>""",
            )
            assertEquals(code, OdfFormats(listOf(root)).code("N1"))
        }
        assertNull(OdfFormats.write("General", "N1"))
    }

    @Test fun nothingIsLostWithoutChanges() {
        val original = bytes("complex.ods")
        val book = OdsReader.read(ZipPackage.read(original))
        val (again, pkg) = saved(book, original)
        val before = XmlParser.parse(ZipPackage.read(original).content())
        val after = XmlParser.parse(pkg.content())
        for (tag in listOf("annotation", "frame", "content-validation", "conditional-format", "database-range", "named-range", "shapes", "a", "table-header-rows")) {
            assertEquals(tag, before.descendants(tag).count(), after.descendants(tag).count())
            assertTrue("the file has $tag", before.descendants(tag).any() || tag == "table-header-rows" || tag == "shapes")
        }
        assertEquals(ZipPackage.read(original).entries.map { it.key }.sorted(), pkg.entries.map { it.key }.sorted())
        book.sheets.zip(again.sheets).forEach { (a, b) ->
            assertEquals(a.name, b.name)
            assertEquals(a.state, b.state)
            assertEquals(a.cells.sorted().toList(), b.cells.sorted().toList())
            assertEquals(a.styles.sorted().toList(), b.styles.sorted().toList())
            assertEquals(a.merged, b.merged)
            assertEquals(a.columnRecords, b.columnRecords)
            assertEquals(a.recordedRows, b.recordedRows)
        }
        assertEquals(book.names.map { it.name to it.formula }, again.names.map { it.name to it.formula })
    }

    @Test fun everythingFollowsNewRowsAndNames() {
        val original = bytes("complex.ods")
        val book = OdsReader.read(ZipPackage.read(original))
        val data = book.sheets[0]
        val name = data.name
        book.restructure(0, rows = true, at = 2, count = 2)
        book.rename(0, "Yeni ad")
        val (again, pkg) = saved(book, original)
        val content = XmlParser.parse(pkg.content())
        assertFalse("the old name is gone", pkg.content().contains("'$name'."))
        assertEquals("a chart stays", 2, content.descendants("frame").count { f -> f.descendants("object").any() })
        val charts = pkg.entries.filter { it.key.matches(Regex("Object [^/]+/content.xml")) }.values
            .flatMap { XmlParser.parse(String(it, Charsets.UTF_8)).descendants("series").toList() }.map { it.attr("chart:values-cell-range-address") }
        assertTrue("charts show the moved cells: $charts", "'Yeni ad'.B2:'Yeni ad'.B8" in charts)
        assertEquals("=SUM(B2:B8)", again.sheets[0][ref("B10")])
        assertEquals("'Yeni ad'!\$D\$10", again.names.first { it.name == "Bütçe" }.formula)
        val engine = FormulaEngine(again, Locale.ROOT)
        assertEquals("26", engine.display(again.sheets[0], ref("B10")))
    }

    @Test fun newBookWithEverything() {
        val a = Sheet("Birinci")
        a[ref("A1")] = "Başlık  iki boşluk\tsekme\nsatır"
        a[ref("A2")] = "12.5"
        a.styles[ref("A2")] = CellStyle(numFmt = "#,##0.00\" ₺\"", bold = true, fill = 0xFFFFEE00, fontColor = 0xFF123456, fontSizePt = 14f)
        a[ref("A3")] = "45000.25"
        a.styles[ref("A3")] = CellStyle(numFmt = "dd/mm/yyyy hh:mm", hAlign = HAlign.CENTER, wrap = true)
        a[ref("A4")] = "0.5"
        a.styles[ref("A4")] = CellStyle(numFmt = "hh:mm", borders = CellBorders(top = BorderSide("double", 0xFF00AA00)))
        a[ref("B1")] = "=A2*2"
        a[ref("B2")] = "=IF(A2>1,TRUE(),FALSE())"
        a[ref("B3")] = "=A2&\" adet\""
        a[ref("B4")] = "=1/0"
        a[ref("B5")] = "'=not a formula"
        a[ref("B6")] = "0.25"
        a.styles[ref("B6")] = CellStyle(numFmt = "0%", underline = true, strike = true, italic = true)
        a.merged = listOf(CellArea(5, 0, 6, 0))
        a.columnWidths[0] = 30f
        a.frozenRows = 1
        a.frozenCols = 2
        val b = Sheet("Gizli 'iki'")
        b[ref("A1")] = "=Birinci!A2"
        b.state = "hidden"
        val c = Sheet("Üç")
        c[ref("C3")] = "x"
        val book = Workbook(arrayListOf(a, b, c))
        book.names = listOf(DefinedName("Fiyat", "Birinci!\$A\$2", null), DefinedName("Kat", "Birinci!\$A\$2*2", null))
        book.active = 2
        val (again, pkg) = saved(book)
        val x = again.sheets[0]
        assertEquals(a.cells.sorted().toList(), x.cells.sorted().toList())
        for ((r, st) in a.styles) assertEquals("$r", st, x.styles[r]?.copy(sourceXf = null))
        assertEquals(a.merged, x.merged)
        assertEquals(30f, x.columnWidth(0)!!, 0.1f)
        assertEquals(1 to 2, x.frozenRows to x.frozenCols)
        assertEquals("hidden", again.sheets[1].state)
        assertEquals("Gizli 'iki'", again.sheets[1].name)
        assertEquals("=Birinci!A2", again.sheets[1][ref("A1")])
        assertEquals(2, again.active)
        assertEquals(book.names.map { it.name to it.formula }, again.names.map { it.name to it.formula })
        assertEquals(Value.Bool(true), x.cachedValues[ref("B2")])
        assertEquals(Value.Err("#DIV/0!"), x.cachedValues[ref("B4")])
        assertTrue("the shown text follows the format", pkg.content().contains("office:date-value=\"2023-03-15T06:00:00\""))
    }

    @Test fun savesAsExcelAndBack() {
        val original = bytes("complex.ods")
        val book = OdsReader.read(ZipPackage.read(original))
        val out = ByteArrayOutputStream()
        XlsxWriter.write(book, out)
        val again = OfficeReaders.workbook(out.toByteArray())
        assertEquals(book.sheets.map { it.name }, again.sheets.map { it.name })
        assertEquals(book.sheets[0].merged, again.sheets[0].merged)
        val a = FormulaEngine(book, Locale.ROOT)
        val b = FormulaEngine(again, Locale.ROOT)
        for (s in book.sheets.indices) for ((r, _) in book.sheets[s].cells) assertEquals("$r", a.display(book.sheets[s], r), b.display(again.sheets[s], r))
        val (third, _) = saved(again)
        for (s in book.sheets.indices) for ((r, raw) in book.sheets[s].cells) assertEquals("$r", raw, third.sheets[s][r])
    }

    @Test fun arraysFollowTheirSource() {
        val s = Sheet("A")
        for (i in 0..3) s[CellRef(i, 0)] = "${4 - i}"
        val book = Workbook(arrayListOf(s))
        val engine = FormulaEngine(book, Locale.ROOT)
        fun type(at: String, raw: String) { s[ref(at)] = raw; engine.invalidate(); engine.arrange(s, ref(at)) }
        fun shown(vararg at: String) = at.map { engine.display(s, ref(it)) }
        type("C1", "=SORT(A1:A4)")
        assertEquals(listOf("1", "2", "3", "4", ""), shown("C1", "C2", "C3", "C4", "C5"))
        type("A1", "9")
        assertEquals(listOf("1", "2", "3", "9"), shown("C1", "C2", "C3", "C4"))
        type("D1", "=SUM(C1:C4)")
        type("E1", "=C4*2")
        type("A2", "10")
        assertEquals(listOf("22", "20"), shown("D1", "E1"))
        type("C3", "in the way")
        assertEquals(listOf("#SPILL!", "", "in the way", ""), shown("C1", "C2", "C3", "C4"))
        type("C3", "")
        assertEquals(listOf("1", "2", "9", "10"), shown("C1", "C2", "C3", "C4"))
        type("F1", "=UNIQUE(A1:A4)")
        assertEquals(listOf("9", "10", "2", "1", ""), shown("F1", "F2", "F3", "F4", "F5"))
        type("A2", "9")
        assertEquals(listOf("9", "2", "1", ""), shown("F1", "F2", "F3", "F4"))
        // The files hold the values too.
        for (again in listOf(saved(book).first, ByteArrayOutputStream().let { XlsxWriter.write(book, it); OfficeReaders.workbook(it.toByteArray()) })) {
            assertEquals(listOf("=SORT(A1:A4)", "2", "9", "9"), listOf("C1", "C2", "C3", "C4").map { FunctionNames.plain(again.sheets[0][ref(it)]) })
            val e = FormulaEngine(again, Locale.ROOT)
            again.sheets[0][ref("A4")] = "100"
            e.invalidate()
            assertEquals(listOf("2", "9", "9", "100"), listOf("C1", "C2", "C3", "C4").map { e.display(again.sheets[0], ref(it)) })
        }
        type("C1", "")
        assertEquals(listOf("", "", "0"), shown("C1", "C2", "D1"))
    }

    @Test fun functionsThatGiveSeveralValues() {
        val s = Sheet("A")
        listOf("b;2", "a;3", "c;1", "a;3", ";5").forEachIndexed { r, line -> line.split(';').forEachIndexed { c, v -> s[CellRef(r, c)] = v } }
        val book = Workbook(arrayListOf(s))
        val engine = FormulaEngine(book, Locale.ROOT)
        fun all(formula: String): String {
            for (r in s.cells.keys.filter { it.col >= 5 }) s[r] = ""
            s[ref("F1")] = formula
            engine.invalidate()
            engine.arrange(s, ref("F1"))
            val area = s.formulaMeta[ref("F1")]?.filled(ref("F1")) ?: CellArea(0, 5, 0, 5)
            return (area.top..area.bottom).joinToString("|") { r -> (area.left..area.right).joinToString(",") { c -> engine.display(s, CellRef(r, c)) } }
        }
        for ((formula, expected) in listOf(
            "=SORT(A1:B5)" to "a,3|a,3|b,2|c,1|0,5",
            "=SORT(A1:B5,2,-1)" to "0,5|a,3|a,3|b,2|c,1",
            "=SORT(A1:B4,{1,2},{-1,1})" to "c,1|b,2|a,3|a,3",
            "=SORT({3,1,2},1,1,TRUE)" to "1,2,3",
            "=SORTBY(A1:A4,B1:B4,-1)" to "a|a|b|c",
            "=UNIQUE(A1:B4)" to "b,2|a,3|c,1",
            "=UNIQUE(A1:A4,FALSE,TRUE)" to "b|c",
            "=FILTER(A1:B4,B1:B4>1)" to "b,2|a,3|a,3",
            "=FILTER(A1:B4,B1:B4>9,\"yok\")" to "yok",
            "=FILTER(A1:B4,B1:B4>9)" to "#CALC!",
            "=SEQUENCE(2,3,10,5)" to "10,15,20|25,30,35",
            "=SUM(SEQUENCE(4))" to "10",
            "=TAKE(A1:B4,2)" to "b,2|a,3",
            "=TAKE(A1:B4,-1,1)" to "a",
            "=DROP(A1:B4,2,1)" to "1|3",
            "=CHOOSECOLS(A1:B2,-1,1)" to "2,b|3,a",
            "=CHOOSEROWS(A1:B4,3)" to "c,1",
            "=VSTACK(A1:B1,A3)" to "b,2|c,#N/A",
            "=HSTACK(A1:A2,B1:B2)" to "b,2|a,3",
            "=TOCOL(A1:B2)" to "b|2|a|3",
            "=TOROW(A1:B2,0,TRUE)" to "b,a,2,3",
            "=WRAPROWS({1,2,3,4,5},2,0)" to "1,2|3,4|5,0",
            "=EXPAND({1,2},2,3,\"-\")" to "1,2,-|-,-,-",
            "=TEXTSPLIT(\"a-b;c\",\"-\",\";\")" to "a,b|c,#N/A",
            "=FREQUENCY(B1:B5,{1;3})" to "1|3|1",
            "=MMULT({1,2;3,4},{5;6})" to "17|39",
            "=TRANSPOSE(A1:B2)" to "b,a|2,3",
            "=A1:A2&\"!\"" to "b!|a!",
        )) assertEquals(formula, expected, all(formula))
        assertEquals("=_xlfn._xlws.SORT(A1:A2)", FunctionNames.toFile("=SIRALA(A1:A2)"))
    }
}
