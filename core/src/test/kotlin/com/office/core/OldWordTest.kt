package com.office.core

import com.office.core.doc.DocReader
import com.office.core.docx.DocxFormatting
import com.office.core.docx.DocxLayout
import com.office.core.docx.DocxReader
import com.office.core.docx.DocxWriter
import com.office.core.docx.LayoutItem
import com.office.core.docx.PageField
import com.office.core.text.Alignment
import com.office.core.text.CharStyle
import com.office.core.text.ParaAttrs
import com.office.core.text.Paragraph
import com.office.core.text.ParagraphStyle
import com.office.core.text.TabStop
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlWriter
import com.office.core.zip.ZipPackage
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a Word 97-2003 file looks like once it is a .docx package. The file was made for this test and saved by LibreOffice. */
class OldWordTest {
    private val pkg: ZipPackage by lazy { DocReader.convert(javaClass.getResourceAsStream("/fixtures/rich.doc")!!.use { it.readBytes() }) }
    private val doc by lazy { DocxReader.read(pkg) }
    private val looks by lazy { DocxFormatting(pkg) }

    private fun Paragraph.attrs() = ParaAttrs(style, list, alignment, extraXml, customStyleId, numXml, numType, source)
    private fun paragraph(start: String): Paragraph = doc.paragraphs.first { doc.readableText(it).startsWith(start) }
    private fun look(p: Paragraph, text: String) = p.runs.first { it.text.trim() == text }.let { looks.runLook(p.attrs(), CharStyle.of(it)) }
    private fun near(what: String, expected: Float, actual: Float?) = assertEquals(what, expected, actual!!, 0.6f)

    @Test fun stylesFontsAndColours() {
        val title = paragraph("Zengin")
        assertEquals(ParagraphStyle.HEADING1, title.style)
        look(title, "Zengin belge").let { assertTrue(it.bold); assertEquals(20f, it.sizePt); assertEquals(0xFF1F3864L, it.color); assertEquals("Arial", it.font) }

        val boxed = paragraph("Kutulu")
        look(boxed, "Kutulu metin").let { assertEquals("Georgia", it.font); assertEquals(14f, it.sizePt); assertEquals(0xFFC00000L, it.color) }
        val box = looks.paraLook(boxed.attrs())
        assertEquals("Boxed", box.styleId)
        assertEquals(0xFFFFF2CCL, box.fill)
        assertEquals(1f, box.borders!!.top!!.line.widthPt)
        assertEquals(0xFFC00000L, box.borders!!.left!!.line.color)
        near("left indent", 28.35f, box.indentLeft)
        near("right indent", 28.35f, box.indentRight)
        assertEquals(Alignment.CENTER, boxed.alignment)

        val plain = paragraph("Düz")
        assertEquals("Courier New", look(plain, "daktilo").font)
        assertEquals(16f, look(plain, "daktilo").sizePt)
        assertEquals(0xFF7030A0L, look(plain, "daktilo").color)
        assertEquals(listOf(1, -1), plain.runs.filter { it.text == "2" }.map { looks.runLook(plain.attrs(), CharStyle.of(it)).vertical })
        assertTrue(look(plain, "çift çizgi").underline)
        look(plain, "işaretli").let { assertEquals(0xFFFFFF00L, it.highlight); assertEquals(3f, it.spacingPt) }
        look(plain, "Üstü çizili").let { assertTrue(it.strike); assertTrue(it.smallCaps) }
        look(plain, "güçlü").let { assertTrue(it.bold); assertEquals(0xFF00B050L, it.color) }
        assertEquals("tr-TR", look(plain, "daktilo").language)
        looks.paraLook(plain.attrs()).let {
            assertEquals(1.5f, it.lineMultiple)
            near("above", 6f, it.spaceBefore)
            near("below", 9f, it.spaceAfter)
            near("first line", 28.35f, it.firstLine)
        }
        assertEquals(Alignment.JUSTIFY, plain.alignment)
    }

    @Test fun linksChangesBookmarksAndTabs() {
        val main = pkg.xml("word/document.xml")!!
        val link = main.descendants("hyperlink").single()
        assertEquals("örnek site", link.descendants("t").joinToString("") { it.text() })
        val target = pkg.relationships("word/document.xml")[link.attr("r:id")]!!
        assertTrue(target.external)
        assertEquals("https://example.org/a?b=1&c=2", target.target)
        assertEquals("Bağlantı: örnek site, eklenen söz.", doc.readableText(paragraph("Bağlantı")))
        main.descendants("ins").single().let {
            assertEquals("Reviewer", it.attr("author"))
            assertEquals("2024-05-06T07:08:00Z", it.attr("date"))
            assertEquals("eklenen söz", it.descendants("t").single().text())
        }
        assertEquals("Start", main.descendants("bookmarkStart").single().attr("name"))
        val tab = looks.paraLook(paragraph("Fiyat").attrs()).tabs.single()
        assertEquals(TabStop.Kind.RIGHT, tab.kind)
        assertEquals('.', tab.leader)
        near("tab", 226.8f, tab.at)
    }

    @Test fun listsKeepTheirNumbers() {
        val attrs = doc.paragraphs.map { it.attrs() }
        val labels = looks.listLabels(attrs).map { it?.text.orEmpty() }
        val shown = doc.paragraphs.indices.filter { labels[it].isNotEmpty() }.map { "${labels[it]} ${doc.readableText(doc.paragraphs[it])}" }
        assertEquals(listOf("1. Bir", "a) Bir a", "b) Bir b", "1.b.1 Derin", "2. İki"), shown)
        val deep = looks.paraLook(paragraph("Derin").attrs())
        near("indent of the third level", 108f, deep.indentLeft)
        near("its number", -18f, deep.firstLine)
    }

    @Test fun tablesKeepWidthsLinesAndColours() {
        val outer = pkg.xml("word/document.xml")!!.descendants("tbl").first()
        val t = DocxLayout(pkg).table(xml(outer))!!
        assertEquals(3, t.columnsPt.size)
        assertEquals(Alignment.CENTER, t.alignment)
        near("first column", 170f, t.columnsPt[0])
        near("second column", 113.4f, t.columnsPt[1])
        val head = t.rows[0]
        assertTrue(head.header && head.whole)
        near("height", 28.35f, head.heightPt)
        assertEquals(listOf(1, 2), head.cells.map { it.span })
        assertEquals(0xFFD9E2F3L, head.cells[1].fill)
        assertEquals(1.5f, head.cells[0].top!!.widthPt)
        assertEquals(0xFF1F3864L, head.cells[0].top!!.color)
        assertEquals(1, head.cells[0].vAlign)
        assertFalse(t.rows[1].whole)
        assertEquals(2, t.rows[1].cells[0].rowSpan)
        assertEquals("Uzun hücre", t.rows[1].cells[0].text)
        assertNull(t.rows[1].cells[0].fill)
        assertEquals(0.5f, t.rows[1].cells[1].bottom!!.widthPt)
        val inner = t.rows[2].cells[2].items.filterIsInstance<LayoutItem.Table>().single().layout
        assertEquals(listOf("iç1", "iç2"), inner.rows.single().cells.map { it.text })
    }

    @Test fun pagesHeadersAndNotes() {
        val paper = DocxLayout(pkg).paper(doc, 595.3f to 841.9f)
        assertEquals(3, paper.sections.size)
        val (first, columns, wide) = paper.sections.map { it.page }
        near("width", 595.3f, first.width)
        near("left", 56.7f, first.left)
        near("right", 85f, first.right)
        assertEquals("Üst bilgi kalın", first.header(1, false).filterIsInstance<LayoutItem.Para>().joinToString { it.text })
        val foot = first.footer(1, false).filterIsInstance<LayoutItem.Para>().single()
        assertEquals(listOf(PageField.NUMBER, PageField.COUNT), foot.runs.mapNotNull { it.field })
        assertTrue(columns.continues)
        assertEquals(2, columns.columns)
        near("between the columns", 28.35f, columns.columnGap)
        near("height of the wide page", 595.3f, wide.height)
        near("its width", 841.9f, wide.width)
        assertTrue(wide.header(1, false).all { it is LayoutItem.Para && it.text.isBlank() })

        val note = paper.notes.values.single().filterIsInstance<LayoutItem.Para>().single()
        assertEquals("1Dipnot metni", note.text)
        assertEquals("iSonnot metni", (wide to paper.sections.last().items.last()).second.let { (it as LayoutItem.Para).text })
        val page = doc.paragraphs.indexOfFirst { doc.readableText(it) == "Yeni sayfa" }
        assertTrue(looks.paraLook(doc.paragraphs[page].attrs()).pageBreakBefore)
    }

    /** What is saved after a change still has all the parts the converted file had. */
    @Test fun savedAsDocxNothingIsLost() {
        val out = ByteArrayOutputStream()
        DocxWriter.write(doc, out, pkg)
        val back = ZipPackage.read(out.toByteArray())
        assertTrue(back.entries.keys.containsAll(pkg.entries.keys))
        assertEquals(doc.paragraphs.map(doc::readableText), DocxReader.read(back).let { d -> d.paragraphs.map(d::readableText) })
        assertNotNull(back.xml("word/styles.xml")!!.children("style").firstOrNull { it.attr("styleId") == "Boxed" })
        assertEquals(1, back.xml("word/document.xml")!!.descendants("footnoteReference").count())
    }

    private fun xml(e: XmlElement): String = XmlWriter.write(e)
}
