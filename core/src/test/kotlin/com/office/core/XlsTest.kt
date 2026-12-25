package com.office.core

import com.office.core.formula.FormulaEngine
import com.office.core.odf.OfficeReaders
import com.office.core.sheet.CellArea
import com.office.core.sheet.CellRef
import com.office.core.sheet.Value
import com.office.core.xlsx.XlsxWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Locale

/** Old Excel files (.xls) are read with their formulas and looks, so that saving them as .xlsx keeps both. */
class XlsTest {

    private fun book(name: String) = OfficeReaders.workbook(javaClass.getResourceAsStream("/fixtures/$name")!!.readBytes())
    private fun ref(s: String) = CellRef.parse(s)!!

    @Test fun readsWhatTheNewFormatSays() {
        val old = book("complex.xls")
        val new = book("complex.xlsx")
        assertEquals(new.sheets.map { it.name to it.state }, old.sheets.map { it.name to it.state })
        val a = new.sheets[0]
        val b = old.sheets[0]
        assertEquals("=B2*C2", b[ref("D2")])
        assertEquals("=SUM(B2:B6)", b[ref("B8")])
        assertEquals("='Veri Sayfası'!D8", old.sheets[1][ref("A1")])
        assertEquals(listOf(CellArea.parse("H1:J3")), b.merged)
        assertEquals(a.style(ref("A8")).bold, b.style(ref("A8")).bold)
        assertEquals("double", b.style(ref("D8")).borders!!.bottom!!.style)
        assertNotNull(b.style(ref("D8")).fill)
        assertTrue(b.isRowHidden(3))
        assertTrue(b.isColumnHidden(6))
        assertEquals(22f, b.columnWidth(2)!!, 0.1f)
        assertEquals("'Veri Sayfası'!\$D\$8", old.names.first { it.name == "Bütçe" }.formula)
        assertEquals(3, b.formulaMeta[ref("H14")]!!.rows)
        val ea = FormulaEngine(new, Locale.ROOT)
        val eb = FormulaEngine(old, Locale.ROOT)
        for (r in listOf("A2", "B8", "D8", "E2", "F3", "H1")) assertEquals(r, ea.display(a, ref(r)), eb.display(b, ref(r)))
    }

    @Test fun namesInCapitalsAreRead() {
        val good = javaClass.getResourceAsStream("/fixtures/budget.xls")!!.readBytes()
        val name = "Workbook".toByteArray(Charsets.UTF_16LE)
        val at = (0..good.size - name.size).first { i -> name.indices.all { good[i + it] == name[it] } }
        val shouted = good.copyOf().also { "WORKBOOK".toByteArray(Charsets.UTF_16LE).copyInto(it, at) }
        assertEquals(com.office.core.odf.OfficeReaders.workbook(good).sheets.map { it.name }, com.office.core.odf.OfficeReaders.workbook(shouted).sheets.map { it.name })
    }

    /** Damaged files are refused or read as far as they go; they never bring the app down. */
    @Test(timeout = 60_000) fun damagedFilesEndInAnError() {
        val good = javaClass.getResourceAsStream("/fixtures/budget.xls")!!.readBytes()
        val damaged = (0 until 512 step 4).flatMap { at ->
            listOf(byteArrayOf(-1, -1, -1, 0x7F), byteArrayOf(0, 0, 0x7F, 0), byteArrayOf(-2, -1, -1, -1)).map { good.copyOf().also { b -> it.copyInto(b, at) } }
        } + (512 until good.size step 997).map { good.copyOf(it) }
        for (b in damaged) try {
            com.office.core.odf.OfficeReaders.workbook(b)
        } catch (e: Exception) {
            org.junit.Assert.assertFalse(e.toString(), e is IndexOutOfBoundsException || e is NegativeArraySizeException)
        }
    }

    @Test fun readsExcel5() {
        val book = book("excel5.xls")
        val s = book.sheets[0]
        assertEquals("İlk ğüşıö", s.name)
        assertEquals("Çığlık şö", s[ref("A1")])
        assertEquals("=A2*B2", s[ref("A4")])
        assertEquals("=SUM(A2:A3)", s[ref("B4")])
        assertEquals("=\"şe1\"&B2", s[ref("C4")])
        assertEquals("a shared formula", "=A3*2", s[ref("A7")])
        assertEquals("='İlk ğüşıö'!B2*2", book.sheets[1][ref("A1")])
        assertEquals(Value.Text("şe14"), s.cachedValues[ref("C4")])
        assertEquals(1 to 2, s.frozenCols to s.frozenRows)
        assertEquals(30f, s.rowRecord(0)!!.heightPt)
        assertTrue(s.style(ref("A1")).bold && s.style(ref("A1")).wrap)
        assertEquals("medium", s.style(ref("A1")).borders!!.bottom!!.style)
        assertEquals("0.00\" kg\"", s.style(ref("A2")).numFmt)
    }

    @Test fun formulasSurviveTheNewFormat() {
        for (name in listOf("complex.xls", "excel5.xls", "budget.xls")) {
            val book = book(name)
            val out = ByteArrayOutputStream()
            XlsxWriter.write(book, out)
            val again = OfficeReaders.workbook(out.toByteArray())
            for ((x, y) in book.sheets.zip(again.sheets)) assertEquals(x.cells.toMap(), y.cells.toMap())
        }
    }
}
