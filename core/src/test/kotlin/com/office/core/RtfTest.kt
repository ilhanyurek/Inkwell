package com.office.core

import com.office.core.rtf.Rtf
import com.office.core.text.Alignment
import com.office.core.text.EmbedKind
import com.office.core.text.InlineAttr
import com.office.core.text.ListType
import com.office.core.text.Paragraph
import com.office.core.text.ParagraphStyle
import com.office.core.text.RichText
import com.office.core.text.TextDocument
import com.office.core.text.TextRun
import org.junit.Assert.assertArrayEquals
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
        val table = doc.embeds.values.single { it.kind == EmbedKind.TABLE }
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
        assertEquals(listOf(EmbedKind.OBJECT), doc.embeds.values.map { it.kind })
    }

    // --- saving ----------------------------------------------------------------------------------------------------

    /** The file [rtf] after [change] was made to it in the editor. */
    private fun saved(rtf: ByteArray, change: (RichText) -> RichText = { it }): String {
        val doc = Rtf.read(rtf)
        return String(Rtf.write(change(RichText.fromDocument(doc)).toDocument(embeds = doc.embeds), rtf), Charsets.ISO_8859_1)
    }

    private val sample = """{\rtf1\ansi\ansicpg1254\deff0{\fonttbl{\f0\froman Times;}{\f1\fswiss Arial;}{\f2\fnil\fcharset2 Symbol;}}{\colortbl;\red255\green0\blue0;}{\stylesheet{\ql Normal;}{\s3 heading 1;}}
{\header Top\par}\pard\plain\sb120\f1 One \cf1 red\cf0  word\par
\pard\qj Go to {\field{\*\fldinst HYPERLINK "https://example.org"}{\fldrslt\ul the page}} now{\super 2}\par
\pard{\pntext\f2\'b7\tab}{\*\pn\pnlvlblt\pnf2{\pntxtb\'b7}}\fi-360\li720 first\par
{\pntext\f2\'b7\tab}second\par
\trowd\cellx3000\cellx6000\pard\intbl a\cell{\b b}\cell\row
\pard\page last\u252\'fc\par
}""".toByteArray(Charsets.ISO_8859_1)

    @Test fun whatNobodyChangedStaysByteForByte() {
        for (rtf in listOf(sample, fixture("report.rtf"))) assertArrayEquals(rtf, saved(rtf).toByteArray(Charsets.ISO_8859_1))
        val doc = Rtf.read(sample)
        assertEquals(listOf("One red word", "Go to the page now2", "first", "second", "\uFFFC", "lastü"), doc.paragraphs.map { it.text })
        assertEquals(listOf(ListType.NONE, ListType.NONE, ListType.BULLET, ListType.BULLET, ListType.NONE, ListType.NONE), doc.paragraphs.map { it.list })
        assertEquals(listOf(listOf("a", "b")), doc.embeds.values.single().tableRows)
        assertTrue(doc.paragraphs[1].runs.last().extraXml!!.contains("superscript"))
    }

    @Test fun onlyWhatWasTypedChanges() {
        val was = String(sample, Charsets.ISO_8859_1)
        assertEquals(was.replace("the page}", "the new page}"), saved(sample) { rt -> rt.text.indexOf("page").let { rt.replace(it, it, "new ", rt.styleAt(it)) } })
        assertEquals(was.replace("""\u252\'fc""", ""), saved(sample) { rt -> rt.text.indexOf("ü").let { rt.replace(it, it + 1, "", rt.styleAt(it)) } })
        assertEquals(was.replace("One ", "{\\b One} "), saved(sample) { it.toggleInline(0, 3, InlineAttr.BOLD) })
        // The link goes with its text.
        val out = saved(sample) { rt -> rt.text.indexOf("the page").let { rt.replace(it, it + 9, "", rt.styleAt(it)) } }
        assertTrue(out, "HYPERLINK" !in out && "Go to now" in out)
    }

    @Test fun paragraphsAreAddedAndTakenAway() {
        val more = saved(sample) { rt -> (rt.text.indexOf("word") + 4).let { rt.replace(it, it, "\nĞ {two}", rt.styleAt(it - 1)) } }
        assertEquals(listOf("One red word", "Ğ {two}", "Go to the page now2"), Rtf.read(more.toByteArray(Charsets.ISO_8859_1)).paragraphs.take(3).map { it.text })
        assertTrue(more, "{\\header Top" in more && "HYPERLINK" in more)
        val less = saved(sample) { rt -> rt.replace(rt.text.indexOf("second") - 1, rt.text.length, "", rt.styleAt(0)) }
        assertTrue(less, "\\row" !in less && "\\page" !in less && "second" !in less)
        assertEquals("first", Rtf.read(less.toByteArray(Charsets.ISO_8859_1)).paragraphs.last().text)
    }

    @Test fun paragraphsChangeWithoutTheirNeighbours() {
        val centred = Rtf.read(saved(sample) { it.setAlignment(0, 1, Alignment.CENTER) }.toByteArray(Charsets.ISO_8859_1))
        assertEquals(listOf(Alignment.CENTER, Alignment.JUSTIFY, Alignment.START), centred.paragraphs.take(3).map { it.alignment })
        // The list goes on behind an item that is none any more.
        val out = saved(sample) { rt -> rt.text.indexOf("first").let { rt.toggleList(it, it + 1, ListType.BULLET) } }
        assertEquals(listOf(ListType.NONE, ListType.BULLET), Rtf.read(out.toByteArray(Charsets.ISO_8859_1)).paragraphs.subList(2, 4).map { it.list })
        val counted = saved(sample) { it.toggleList(0, 1, ListType.NUMBERED).setParagraphStyle(14, 15, ParagraphStyle.HEADING1) }
        val back = Rtf.read(counted.toByteArray(Charsets.ISO_8859_1))
        assertEquals(ListType.NUMBERED, back.paragraphs[0].list)
        assertEquals(ParagraphStyle.HEADING1, back.paragraphs[1].style)
        assertTrue(counted, "\\listoverridetable" in counted && "\\s3" in counted && "\\sb120" in counted)
    }

    @Test fun picturesAreShown() {
        val png = java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(java.awt.image.BufferedImage(20, 10, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()
        val hex = png.joinToString("") { "%02x".format(it) }
        val rtf = """{\rtf1 A{\*\shppict{\pict\pngblip\picwgoal1500\pichgoal750 $hex}}{\nonshppict{\pict\wmetafile8 0100}} B\par}""".toByteArray()
        val doc = Rtf.read(rtf)
        assertEquals("A\uFFFC B", doc.paragraphs.single().text)
        assertArrayEquals(png, doc.embeds.values.single().media!!.bytes)
        assertTrue("pict" !in saved(rtf) { it.replace(1, 2, "", it.styleAt(0)) })
        // Without the file it came from, the picture is written anew.
        assertArrayEquals(png, Rtf.read(Rtf.write(doc)).embeds.values.single().media!!.bytes)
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
