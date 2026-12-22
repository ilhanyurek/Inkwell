package com.office.core

import com.office.core.formula.FormulaEngine
import com.office.core.formula.FunctionNames
import com.office.core.sheet.CellInput
import com.office.core.sheet.CellRef
import com.office.core.sheet.NumberFormat
import com.office.core.sheet.Sheet
import com.office.core.sheet.Value
import com.office.core.sheet.Workbook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

/** What people type into cells, in the way their language writes it. */
class CellInputTest {
    private val tr = Locale("tr", "TR")
    private val us = Locale.US
    private val de = Locale.GERMANY

    private fun read(text: String, format: String? = null, locale: Locale = tr) = CellInput.read(text, format, locale)
    private fun day(y: Int, m: Int, d: Int) = Value.raw(NumberFormat.serial(y, m, d))

    @Test fun numbersFollowTheLanguage() {
        assertEquals("1250.5", read("1.250,50").raw)
        assertEquals("1250", read("1.250").raw)
        assertEquals("3.5", read("3,5").raw)
        assertEquals("1.25", read("1.250", locale = us).raw)
        assertEquals("1250", read("1,250", locale = us).raw)
        assertEquals("1250.5", read("1,250.50", locale = us).raw)
        assertEquals("1250000", read("1 250 000").raw)
        assertEquals("-12.5", read("-12,5").raw)
        assertEquals("0.5", read("0,5").raw)
    }

    @Test fun phoneAndCardNumbersKeepEveryDigit() {
        assertEquals("'05321234567", read("05321234567").raw)
        assertEquals("'1234567890123456", read("1234567890123456").raw)
        assertEquals("0", read("0").raw)
        assertEquals("0.5", read("0.5", locale = us).raw)
    }

    @Test fun percentCells() {
        assertEquals("0.45", read("45", "0%").raw)
        assertEquals("0.075", read("7,5", "0.00%").raw)
        assertEquals("0.45", read("%45").raw)
        assertEquals("0%", read("%45").format)
        assertEquals("0.07", read("7%").raw)
        assertEquals("45%", CellInput.show("0.45", "0%", tr))
        assertEquals("7,5%", CellInput.show("0.075", "0.00%", tr))
        assertEquals("0.075", read(CellInput.show("0.075", "0.00%", tr), "0.00%").raw)
    }

    @Test fun datesFollowTheCountry() {
        assertEquals(day(2026, 2, 1), read("1/2/2026").raw)
        assertEquals("dd/mm/yyyy", read("1/2/2026").format)
        assertEquals(day(2026, 1, 2), read("1/2/2026", locale = us).raw)
        assertEquals(day(2026, 2, 1), read("1.2.2026", locale = us).raw)
        assertEquals(day(2026, 12, 22), read("22.12.26").raw)
        assertEquals(day(2026, 12, 22), read("2026-12-22").raw)
        assertEquals(day(2026, 8, 5), read("5 Ağustos 2026").raw)
        assertEquals("'32.12.2026".removePrefix("'"), read("32.12.2026").raw)
        assertEquals("0.5625", read("13:30").raw)
        assertEquals("0.5625", read("1:30 PM", locale = us).raw)
    }

    @Test fun whatIsShownIsReadBack() {
        val moment = Value.raw(NumberFormat.serial(2026, 12, 22) + 0.5625)
        for (locale in listOf(tr, us, de, Locale.UK, Locale.JAPAN, Locale("fa"), Locale("hi", "IN"))) {
            for ((raw, format) in listOf(day(2026, 3, 4) to "dd.mm.yyyy", moment to "yyyy-mm-dd hh:mm", "0.5625" to "hh:mm", "1.5" to "[h]:mm", "1234.5" to "#,##0.00", "-0.125" to "0.0%", "TRUE" to null)) {
                assertEquals("$locale $raw $format", raw, read(CellInput.show(raw, format, locale), format, locale).raw)
            }
        }
    }

    @Test fun macDatesAreCountedFrom1904() {
        val raw = CellInput.read("29.02.2024", null, tr, 1462).raw
        assertEquals(NumberFormat.serial(2024, 2, 29) - 1462, raw.toDouble(), 0.0)
        assertEquals("29.02.2024", CellInput.show(raw, "dd.mm.yyyy", tr, 1462))
        assertEquals("29.02.2024", NumberFormat.text(Value.Num(raw.toDouble()), "dd.mm.yyyy", tr, 1462))
        assertEquals("25:00", NumberFormat.text(Value.Num(25 / 24.0), "[h]:mm", tr, 1462))
    }

    @Test fun textStaysText() {
        assertEquals("'12", read("12", "@").raw)
        assertEquals("'=1+1", read("'=1+1").raw)
        assertEquals("'TRUE", FormulaEngine.quoted("TRUE"))
        assertEquals("elma", read("elma").raw)
        assertEquals("12", CellInput.show("'12", "@", tr))
        assertEquals("'12", CellInput.show("'12", null, tr))
    }

    @Test fun formulasAreStoredInEnglish() {
        assertEquals("=IF(A1>0.5,\"a;b\",0)", read("=EĞER(A1>0,5;\"a;b\";0)").raw)
        assertEquals("=SUM(A1:A3,2.5)", read("=TOPLA(A1:A3;2,5)").raw)
        assertEquals("=SUM(A1:A3,B1)", read("=TOPLA(A1:A3,B1)").raw)
        assertEquals("=SUM(A1:A3)", read("=topla(a1:a3").raw)
        assertEquals("=EĞER(A1>0,5;\"a;b\";0)", CellInput.show("=IF(A1>0.5,\"a;b\",0)", null, tr))
        assertEquals("=IF(A1>0.5,1,0)", CellInput.show("=IF(A1>0.5,1,0)", null, us))
        assertEquals("=WENN".take(1), CellInput.show("=IF(A1>0.5,1,0)", null, de).take(1))
    }

    @Test fun formulasInFiles() {
        assertEquals("_xlfn.XLOOKUP(A1,B:B,C:C)", FunctionNames.toFile("XLOOKUP(A1,B:B,C:C)"))
        assertEquals("SUM(A1,B1)", FunctionNames.toFile("TOPLA(A1;B1)"))
        assertEquals("IF(A1=\"x;y\",TRUE,{1;2})", FunctionNames.toFile("EĞER(A1=\"x;y\";DOĞRU;{1;2})"))
        assertEquals("SUM(A1,B1)", FunctionNames.toFile("SUM(A1,B1)"))
        assertEquals("_xlfn._xlws.FILTER(A1:A3,B1:B3)", FunctionNames.toFile("FILTER(A1:A3,B1:B3)"))
    }

    @Test fun formatsOfOtherKinds() {
        fun f(v: Double, code: String, l: Locale = tr) = NumberFormat.format(v, code, l)
        assertEquals("1.234,50 ₺", f(1234.5, "#,##0.00 \"₺\""))
        assertEquals("-1.234,50 ₺", f(-1234.5, "#,##0.00 \"₺\""))
        assertEquals("(5)", f(-5.0, "#,##0;(#,##0)"))
        assertEquals("sıfır", f(0.0, "0;-0;\"sıfır\""))
        assertEquals("1/2", f(0.5, "# ?/?"))
        assertEquals("2 1/4", f(2.25, "# ??/??"))
        assertEquals("1,23E+04", f(12345.0, "0.00E+00"))
        assertEquals("26:30", f(26.5 / 24, "[h]:mm"))
        assertEquals("22 Aralık 2026 Salı", f(NumberFormat.serial(2026, 12, 22), "d mmmm yyyy dddd"))
        assertEquals("(532) 123 45 67", f(5321234567.0, "(000) 000 00 00"))
        assertEquals("1,5", f(1500.0, "0.0,"))
        assertEquals("%12", f(0.12, "%0"))
        assertEquals(0xFFFF0000, NumberFormat.color(-1.0, "0;[Red]-0"))
        assertNull(NumberFormat.color(1.0, "0;[Red]-0"))
        assertTrue(NumberFormat.hasDay("dd.mm.yyyy"))
        assertFalse(NumberFormat.hasDay("[h]:mm"))
        assertEquals("22.12.2026", f(NumberFormat.serial(2026, 12, 22), NumberFormat.LOCAL_DATE))
        assertEquals("12/22/2026", f(NumberFormat.serial(2026, 12, 22), NumberFormat.LOCAL_DATE, us))
    }

    @Test fun firstDaysOf1900() {
        val s = Sheet("S")
        val e = FormulaEngine(Workbook(mutableListOf(s)), Locale.US)
        fun f(x: String) = e.evaluateFormula(s, x).display()
        assertEquals("1", f("DATE(1900,1,1)"))
        assertEquals("61", f("DATE(1900,3,1)"))
        assertEquals("1900", f("YEAR(A1)"))
        assertEquals("0", f("DAY(A1)"))
        assertEquals("1", f("MONTH(1)"))
        assertEquals("01.01.1900", NumberFormat.format(1.0, "dd.mm.yyyy", Locale.US))
        assertEquals("29.02.1900", NumberFormat.format(60.0, "dd.mm.yyyy", Locale.US))
        assertEquals(NumberFormat.serial(2024, 2, 29), e.serial(LocalDate.of(2024, 2, 29)), 0.0)
    }
}
