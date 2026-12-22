package com.office.core

import com.office.core.formula.FormulaEngine
import com.office.core.sheet.CellArea
import com.office.core.sheet.CellRef
import com.office.core.sheet.CellStyle
import com.office.core.sheet.NumberFormat
import com.office.core.sheet.Sheet
import com.office.core.sheet.Value
import com.office.core.sheet.Workbook
import com.office.core.xlsx.XlsxReader
import com.office.core.xlsx.XlsxWriter
import com.office.core.zip.ZipPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Locale

/** Nothing in an Excel file may get lost or point to the wrong place when it is changed and saved. */
class XlsxKeepsTest {
    private fun fixture(name: String) = ZipPackage.read(javaClass.getResourceAsStream("/fixtures/$name")!!.readBytes())
    private fun ref(a: String) = CellRef.parse(a)!!
    private operator fun Sheet.get(a: String) = this[ref(a)]

    private class Saved(val pkg: ZipPackage, val book: Workbook) {
        fun text(path: String) = String(pkg.bytes(path) ?: error("no $path in ${pkg.entries.keys}"), Charsets.UTF_8)
        fun shown(sheet: String, a: String): String {
            val s = book.sheet(sheet)!!
            val r = CellRef.parse(a)!!
            return NumberFormat.text(FormulaEngine(book, Locale.ROOT).value(s, r), s.style(r).numFmt, Locale.ROOT, book.dateOffset)
        }
    }

    private fun save(book: Workbook, from: ZipPackage?, extension: String? = null): Saved {
        val out = ByteArrayOutputStream()
        XlsxWriter.write(book, out, from, extension)
        val pkg = ZipPackage.read(out.toByteArray())
        return Saved(pkg, XlsxReader.read(pkg))
    }

    private fun edited(name: String, change: (Workbook) -> Unit): Saved {
        val pkg = fixture(name)
        return save(XlsxReader.read(pkg).also(change), pkg)
    }

    @Test fun everythingStaysWithoutChanges() {
        val pkg = fixture("complex.xlsx")
        val before = XlsxReader.read(pkg)
        val after = save(before, pkg)
        for ((a, b) in before.sheets.zip(after.book.sheets)) {
            assertEquals(a.name, b.name)
            // The values of an array formula, which this file leaves out, are written too.
            val array = listOf("H15" to "49", "H16" to "14").filter { a.formulaMeta.containsKey(ref("H14")) }.map { ref(it.first) to it.second }
            assertEquals((a.cells.map { it.key to it.value } + array).toMap(), b.cells.map { it.key to it.value }.toMap())
            assertEquals(a.styles.sorted().map { it.key to it.value }.toList(), b.styles.sorted().map { it.key to it.value }.toList())
            assertEquals(a.merged, b.merged)
            assertEquals(a.state, b.state)
            assertEquals(a.charts.map { it.series.map { s -> s.values } }, b.charts.map { it.series.map { s -> s.values } })
            assertEquals(a.extraXml.map { it.first }, b.extraXml.map { it.first })
        }
        assertEquals(before.names.map { it.name to it.formula }, after.book.names.map { it.name to it.formula })
        assertTrue(after.text("xl/sharedStrings.xml").contains("kalın kırmızı"))
        // A chart that is a sheet of its own used to be overwritten with cells.
        assertTrue(after.text("xl/chartsheets/sheet1.xml").contains("chartsheet"))
        assertFalse(after.book.sheet("Grafik")!!.source!!.isGrid)
    }

    @Test fun coloursOfTheThemeAreRead() {
        val s = XlsxReader.read(fixture("complex.xlsx")).sheets[0]
        assertEquals(0xFF4F81BD, s.style(ref("A8")).fontColor)
        assertNotNull(s.style(ref("D8")).fill)
        assertEquals("thin", s.style(ref("D8")).borders!!.top!!.style)
        assertEquals("double", s.style(ref("D8")).borders!!.bottom!!.style)
        assertNull(s.style(ref("D8")).borders!!.left)
    }

    @Test fun insertedRowsAndColumnsMoveEverything() {
        val r = edited("complex.xlsx") { b ->
            b.restructure(0, rows = true, at = 2, count = 2)
            b.restructure(0, rows = false, at = 1, count = 1)
            b.rename(1, "Yeni Özet")
        }
        val s = r.book.sheets[0]
        assertEquals("=SUM(C2:C8)", s["C10"])
        assertEquals("=C2*D2", s["E2"])
        assertEquals("='Veri Sayfası'!E10", r.book.sheets[1]["A1"])
        assertEquals("'Veri Sayfası'!\$E\$10", r.book.names.first { it.name == "Bütçe" }.formula)
        assertEquals("'Yeni Özet'!\$A\$1:\$A\$3", r.book.names.first { it.name == "Yerel" }.formula)
        assertEquals(listOf(CellArea.parse("I1:K5")), s.merged)
        assertEquals("'Veri Sayfası'!\$C\$2:\$C\$8", Regex("<(?:c:)?val>.*?<(?:c:)?f>([^<]*)").find(r.text("xl/charts/chart1.xml"))!!.groupValues[1])
        assertTrue(r.text("xl/comments/comment1.xml").let { it.contains("ref=\"A5\"") && it.contains("ref=\"I7\"") })
        assertEquals(r.shown("Veri Sayfası", "E10").toDouble() * 2, r.shown("Yeni Özet", "A4").toDouble(), 1e-9)
        val validation = s.extraXml.first { it.first == "dataValidations" }.second
        assertTrue(validation, validation.contains("I11:I14") && validation.contains("\$A\$2:\$A\$8"))
        val conditions = s.extraXml.filter { it.first == "conditionalFormatting" }.joinToString { it.second }
        assertTrue(conditions, conditions.contains("C2:C8") && conditions.contains("\$C\$10/5"))
    }

    @Test fun removedRowsAndSheets() {
        val r = edited("complex.xlsx") { b ->
            b.restructure(0, rows = true, at = 2, count = -1)
            b.removeSheet(1)
        }
        assertEquals(listOf("Veri Sayfası", "Tablo", "Gizli", "Grafik", "Son"), r.book.sheets.map { it.name })
        assertEquals("=SUM(B2:B5)", r.book.sheets[0]["B7"])
        assertFalse(r.text("xl/comments/comment1.xml").contains("Defter notu"))
        // The part of the removed sheet and the names that belong to it are gone as well.
        assertFalse(r.pkg.contains("xl/worksheets/sheet2.xml"))
        assertTrue(r.book.names.none { it.name == "Yerel" })
    }

    @Test fun duplicatedSheetIsAPartOfItsOwn() {
        val r = edited("complex.xlsx") { b ->
            assertEquals(1, b.duplicate(0))
            b.sheets[1][ref("A2")] = "yalnız kopyada"
        }
        assertEquals("Veri Sayfası (2)", r.book.sheets[1].name)
        assertEquals("Kalem", r.book.sheets[0]["A2"])
        assertEquals("yalnız kopyada", r.book.sheets[1]["A2"])
        assertEquals(1, r.book.sheets[0].charts.size)
        assertEquals(0, r.book.sheets[1].charts.size)
        assertTrue(r.book.sheets[1].source!!.path != r.book.sheets[0].source!!.path)
    }

    @Test fun sheetsMaySwapTheirNames() {
        val r = edited("complex.xlsx") { b ->
            b.rename(0, "x")
            b.rename(1, "Veri Sayfası")
            b.rename(0, "Özet")
        }
        assertEquals("=Özet!D8", r.book.sheets[1]["A1"])
        assertTrue(r.text("xl/charts/chart1.xml").contains("Özet!") && !r.text("xl/charts/chart1.xml").contains("Veri Sayfası"))
    }

    @Test fun headingsOfTablesNameTheirColumns() {
        val r = edited("complex.xlsx") { b ->
            val t = b.sheet("Tablo")!!
            t[ref("B1")] = "Not Ortalaması"
            t[ref("C1")] = "ad"
            t[ref("A1")] = ""
        }
        val table = r.book.sheet("Tablo")!!.tables.single()
        assertEquals(listOf("Ad", "Not Ortalaması", "ad2"), table.columns)
        assertEquals("=SUM(Puanlar[Not Ortalaması])", r.book.sheet("Tablo")!!["E1"])
        assertEquals("Ad", r.book.sheet("Tablo")!!["A1"])
        assertEquals("100", r.shown("Tablo", "E1"))
    }

    @Test fun tablesGrowAndShrinkWithTheirRows() {
        val r = edited("complex.xlsx") { b ->
            val i = b.sheets.indexOfFirst { it.name == "Tablo" }
            b.restructure(i, rows = true, at = 3, count = 2)
            b.restructure(i, rows = false, at = 1, count = 1)
        }
        val table = r.book.sheet("Tablo")!!.tables.single()
        assertEquals("A1:D8", table.area.toString())
        assertEquals(4, table.columns.size)
        assertEquals(4, table.columns.map { it.lowercase() }.distinct().size)
        assertEquals("=SUM(Puanlar[Puan])", r.book.sheet("Tablo")!!["F1"])
        assertEquals("100", r.shown("Tablo", "F1"))
    }

    @Test fun prefixedPartsAndSharedFormulas() {
        val r = edited("prefixed.xlsx") { it.sheets[0][ref("A1")] = "5" }
        val s = r.book.sheets[0]
        assertEquals("=A9*2+\$A\$1", s["B9"])
        assertEquals("23", r.shown("Bir", "B9"))
        assertEquals("kalın ", s["B11"])
        assertTrue(r.text("xl/sharedStrings.xml").contains("<b/>"))
        assertEquals("satır\nsonA", s["C11"].replace("\r", ""))
        assertEquals(NumberFormat.serial(2024, 1, 15) + 0.5, s["D11"].toDouble(), 0.0)
        assertEquals("#DIV/0!", s["F11"])
        assertEquals("ab", r.shown("Bir", "G11"))
        assertEquals(listOf(CellArea.parse("A13:B14")), s.merged)
        assertTrue(r.text("xl/worksheets/sheet1.xml").contains("<worksheet xmlns="))
    }

    @Test fun datesCountedFrom1904() {
        val r = edited("mac1904.xlsx") {}
        assertTrue(r.book.date1904)
        assertEquals("2024-03-01", r.shown("Sheet", "A2"))
        assertEquals("2024", r.shown("Sheet", "A3"))
    }

    @Test fun oddValuesAreWrittenSoThatExcelReadsThem() {
        val book = Workbook(mutableListOf(Sheet("A")))
        val s = book.sheets[0]
        s[ref("A1")] = "1.5E-10"
        s[ref("A2")] = "=1/0"
        s[ref("A3")] = "=SUM(B1"
        s[ref("A4")] = "=XLOOKUP(1,B1:B2,C1:C2,\"yok\")"
        s[ref("A5")] = "=A5+1"
        s[ref("A6")] = "satır\u0001 _x0041_\nson"
        s[ref("A7")] = "=TOPLA(1;2)"
        s[ref("A8")] = "#YOK!"
        s.setStyle(ref("C9"), CellStyle(fill = 0xFFFF0000))
        val r = save(book, null)
        val xml = r.text("xl/worksheets/sheet1.xml")
        assertTrue(xml, xml.contains("<v>1.5E-10</v>") && xml.contains("""t="e"><f>1/0</f><v>#DIV/0!</v>"""))
        // What is no formula would make Excel call the whole file damaged.
        assertEquals("'=SUM(B1", r.book.sheets[0]["A3"])
        assertTrue(xml, xml.contains("_xlfn.XLOOKUP(") && xml.contains("<f>A5+1</f></c>") && xml.contains("<f>SUM(1,2)</f><v>3</v>"))
        assertEquals("satır\u0001 _x0041_\nson", r.book.sheets[0]["A6"])
        assertEquals("yok", r.shown("A", "A4"))
        assertEquals(0xFFFF0000, r.book.sheets[0].style(ref("C9")).fill)
        assertFalse(xml, xml.contains("CYCLE"))
    }

    @Test fun changedStylesKeepWhatTheyDoNotKnow() {
        val r = edited("complex.xlsx") { b ->
            val s = b.sheets[0]
            s.setStyle(ref("A1"), s.style(ref("A1")).copy(fill = 0xFFFFFF00))
        }
        val styles = r.text("xl/styles.xml")
        val s = r.book.sheets[0].style(ref("A1"))
        assertEquals(0xFFFFFF00, s.fill)
        assertTrue(s.bold && s.italic && s.underline && s.strike)
        val xf = Regex("<xf [^>]*>(?:(?!</xf>).)*</xf>").findAll(styles).map { it.value }.last()
        assertTrue(xf, xf.contains("textRotation=\"45\"") && xf.contains("vertical=\"center\""))
    }

    @Test fun widthsOfSingleColumns() {
        val r = edited("complex.xlsx") { b -> b.sheets[0].columnWidths[11] = 30f }
        val s = r.book.sheets[0]
        assertEquals(30f, s.columnWidth(11))
        assertTrue(s.isColumnHidden(10) && s.isColumnHidden(12))
        assertEquals(22f, s.columnWidth(2))
    }

    @Test fun templatesBecomeWorkbooks() {
        val pkg = fixture("complex.xlsx")
        val template = ZipPackage(pkg.entries.mapValues { (k, v) ->
            if (k == "[Content_Types].xml") String(v, Charsets.UTF_8).replace("spreadsheetml.sheet.main+xml", "spreadsheetml.template.main+xml").toByteArray() else v
        })
        val book = XlsxReader.read(template)
        assertTrue(save(book, template, "xltx").text("[Content_Types].xml").contains("template.main+xml"))
        assertTrue(save(book, template, "xlsx").text("[Content_Types].xml").contains("sheet.main+xml"))
    }

    @Test fun namesOfSheetsAreAllowedAndDifferent() {
        val book = Workbook(mutableListOf(Sheet("a/b:c"), Sheet("A?B*C"), Sheet("x".repeat(40)), Sheet("")))
        val names = save(book, null).book.sheets.map { it.name }
        assertEquals(4, names.map { it.lowercase() }.distinct().size)
        assertTrue(names.toString(), names.all { it.length in 1..31 && it.none { c -> c in "[]:*?/\\" } })
    }

    @Test fun storedValuesStayForWhatCannotBeCalculatedHere() {
        val pkg = fixture("complex.xlsx")
        val path = "xl/worksheets/sheet2.xml"
        val changed = ZipPackage(pkg.entries.mapValues { (k, v) ->
            if (k == path) String(v, Charsets.UTF_8).replace(Regex("<c r=\"A1\"[^>]*>.*?</c>"), "<c r=\"A1\"><f>CUBEVALUE(\"x\",1)</f><v>42</v></c>").toByteArray() else v
        })
        val r = save(XlsxReader.read(changed), changed)
        assertEquals("42", r.shown("Özet", "A1"))
        assertTrue(r.text(path).contains("<v>42</v>"))
        assertEquals(Value.Num(42.0), r.book.sheets[1].cachedValues[ref("A1")])
    }
}
