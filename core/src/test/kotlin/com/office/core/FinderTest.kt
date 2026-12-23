package com.office.core

import com.office.core.util.Finder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FinderTest {

    @Test
    fun accentsAndCapitalsDoNotMatter() {
        for ((query, text) in listOf(
            "ozet" to "Özet.docx", "ÖZET" to "ozet.docx", "istanbul" to "İSTANBUL planı.pdf", "ısı" to "ISI.xlsx", "strasse" to "Straße.pdf",
            // A name from a Mac, with the dots as signs of their own.
            "çözüm" to "C\u0327o\u0308zu\u0308m.pdf", "ngày" to "Ngày mai.docx", "отчет" to "Отчёт.docx",
        )) assertTrue("$query in $text", Finder.search(query)(text))
        assertEquals("plain", Finder.plain("PLAIN"))
    }

    @Test
    fun wordsMayStandInAnyOrder() {
        assertTrue(Finder.search("budget 2026")("2026-Budget.xlsx"))
        assertFalse(Finder.search("budget 2027")("2026-Budget.xlsx"))
        assertTrue(Finder.search("  ")("anything"))
    }

    @Test
    fun otherScriptsAreLeftAsTheyAre() {
        assertTrue(Finder.search("报告")("年度报告.docx"))
        assertFalse(Finder.search("कि")("का.docx"))
        assertTrue(Finder.search("تقرير")("التقرير.pdf"))
    }
}
