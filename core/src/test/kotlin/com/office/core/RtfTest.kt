package com.office.core

import com.office.core.rtf.Rtf
import com.office.core.text.Alignment
import com.office.core.text.ListType
import com.office.core.text.Paragraph
import com.office.core.text.ParagraphStyle
import com.office.core.text.TextDocument
import com.office.core.text.TextRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RtfTest {

    private fun fixture(name: String): ByteArray = javaClass.getResourceAsStream("/fixtures/$name")!!.use { it.readBytes() }

    private fun TextDocument.find(text: String) = paragraphs.first { it.text.contains(text) }

    @Test fun readsLibreOfficeRtf() {
        val bytes = fixture("report.rtf")
        assertTrue(Rtf.isRtf(bytes))
        val doc = Rtf.read(bytes)
        val texts = doc.paragraphs.map { it.text }
        assertEquals(ParagraphStyle.HEADING1, doc.find("Quarterly Report").style)
        assertEquals(ParagraphStyle.HEADING2, doc.find("Highlights").style)
        assertEquals(ListType.BULLET, doc.find("Ankara office opened").list)
        assertTrue(texts.toString(), texts.any { it == "İzmir sales doubled" })
        assertTrue(texts.any { it == "New product: Şirin" })
        assertEquals(ListType.NUMBERED, doc.find("Build").list)
        assertEquals(Alignment.CENTER, doc.find("Centered closing line.").alignment)
        assertTrue(doc.find("Revenue grew").runs.any { it.bold })
        val table = doc.embeds.values.single()
        assertTrue(table.tableRows.size >= 2)
        assertFalse(texts.any { it.contains("Times New Roman") || it.contains("Normal;") })
    }

    @Test fun readsWordStyleEscapes() {
        val rtf = """{\rtf1\ansi\ansicpg1254\deff0{\fonttbl{\f0\fnil\fcharset162 Calibri;}}{\colortbl ;\red192\green0\blue0;}
{\*\generator Riched20 10.0}\viewkind4\uc1\pard\sa200\b G\'fcnayd\'fdn\b0 , \i d\u252?nya\i0  \cf1 k\'fdrm\'fdz\'fd\cf0\par
\pard\qr Line one\line line two\tab end\par
{\pict\pngblip 89504e47}\par
}"""
        val doc = Rtf.read(rtf.toByteArray(Charsets.ISO_8859_1))
        assertEquals("Günaydın, dünya kırmızı", doc.paragraphs[0].text)
        val runs = doc.paragraphs[0].runs
        assertTrue(runs.first().bold)
        assertTrue(runs.first { it.text.contains("dünya") }.italic)
        assertEquals("""<w:color w:val="C00000"/>""", runs.first { it.text.contains("kırmızı") }.extraXml)
        assertEquals("Line one\nline two\tend", doc.paragraphs[1].text)
        assertEquals(Alignment.END, doc.paragraphs[1].alignment)
        assertTrue(doc.lossyImport)
    }

    @Test fun writesAndReadsBack() {
        val doc = TextDocument(
            listOf(
                Paragraph(listOf(TextRun("Title {with} braces\\")), ParagraphStyle.TITLE),
                Paragraph(listOf(TextRun("Heading")), ParagraphStyle.HEADING1),
                Paragraph(listOf(TextRun("Bold", bold = true), TextRun(" and "), TextRun("red ğüşıöç 日本", extraXml = """<w:color w:val="FF0000"/>"""))),
                Paragraph(listOf(TextRun("one")), list = ListType.BULLET),
                Paragraph(listOf(TextRun("first")), list = ListType.NUMBERED),
                Paragraph(listOf(TextRun("second")), list = ListType.NUMBERED),
                Paragraph(listOf(TextRun("centre", sizePt = 18f)), alignment = Alignment.CENTER),
            ),
        )
        val back = Rtf.read(Rtf.write(doc))
        assertEquals(doc.paragraphs.map { it.text }, back.paragraphs.map { it.text })
        assertEquals(doc.paragraphs.map { it.style }, back.paragraphs.map { it.style })
        assertEquals(doc.paragraphs.map { it.list }, back.paragraphs.map { it.list })
        assertEquals(Alignment.CENTER, back.paragraphs[6].alignment)
        assertEquals(18f, back.paragraphs[6].runs[0].sizePt)
        assertEquals("""<w:color w:val="FF0000"/>""", back.paragraphs[2].runs.last().extraXml)
        assertFalse(back.lossyImport)
    }
}
