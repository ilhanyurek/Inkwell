package com.office.core

import com.office.core.docx.DocxReader
import com.office.core.formula.FormulaEngine
import com.office.core.pptx.PptxReader
import com.office.core.drawing.Fill
import com.office.core.pptx.SlideShape
import com.office.core.sheet.CellRef
import com.office.core.templates.TemplateKind
import com.office.core.templates.TemplateWords
import com.office.core.templates.Templates
import com.office.core.templates.Word
import com.office.core.text.ParagraphStyle
import com.office.core.xlsx.XlsxReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

class TemplatesTest {

    private val words = object : TemplateWords {
        override fun get(key: Word) = key.name.lowercase()
        override val today = "10.12.2026"
    }

    private val outDir = File("build/fixture-out/templates").apply { mkdirs() }

    private fun build(kind: TemplateKind) = Templates.build(kind, words).also { File(outDir, kind.name.lowercase() + "." + kind.file.extensions.first()).writeBytes(it) }

    @Test fun documentsReadBack() {
        for (kind in TemplateKind.entries.filter { it.file == FileKind.DOCUMENT }) {
            val doc = DocxReader.read(ByteArrayInputStream(build(kind)))
            assertTrue(kind.name, doc.paragraphs.size > 5)
        }
        val resume = DocxReader.read(ByteArrayInputStream(build(TemplateKind.RESUME)))
        assertEquals("your_name", resume.paragraphs[0].text)
        assertEquals(ParagraphStyle.TITLE, resume.paragraphs[0].style)
        assertTrue(resume.paragraphs.any { it.style == ParagraphStyle.HEADING1 && it.text == "resume_experience" })
        val notes = DocxReader.read(ByteArrayInputStream(build(TemplateKind.MEETING_NOTES)))
        val table = notes.embeds.values.single()
        assertEquals(listOf("task", "owner", "due"), table.tableRows.first())
        assertEquals(4, table.tableRows.size)
    }

    @Test fun invoiceAndBudgetFormulasAddUp() {
        val invoice = XlsxReader.read(ByteArrayInputStream(build(TemplateKind.INVOICE)))
        val s = invoice.sheets.single()
        val engine = FormulaEngine(invoice)
        fun find(label: String) = s.cells.entries.single { it.value == label }.key
        fun right(label: String) = find(label).let { engine.display(s, CellRef(it.row, it.col + 1)) }
        assertEquals("820", right("subtotal"))
        assertEquals("164", right("tax"))
        assertEquals("984", right("total"))

        val budget = XlsxReader.read(ByteArrayInputStream(build(TemplateKind.BUDGET)))
        val b = budget.sheets.single()
        val be = FormulaEngine(budget)
        val balance = b.cells.entries.single { it.value == "balance" }.key
        assertEquals("830", be.display(b, CellRef(balance.row, 1)))
        assertEquals("750", be.display(b, CellRef(balance.row, 2)))
    }

    @Test fun themedSlidesHaveBackgroundAccentsAndText() {
        for (kind in TemplateKind.entries.filter { it.file == FileKind.PRESENTATION }) {
            val deck = PptxReader.read(ByteArrayInputStream(build(kind)))
            assertEquals(kind.name, 5, deck.slides.size)
            for (slide in deck.slides) {
                assertTrue(kind.name, slide.background != null)
                assertTrue(kind.name, slide.shapes.any { it is SlideShape.Figure })
            }
            val first = deck.slides[0].shapes.filterIsInstance<SlideShape.TextBox>().map { box -> box.paragraphs.joinToString(" ") { it.text } }
            assertEquals(listOf("slides_title", "your_name  ·  10.12.2026"), first)
        }
        val midnight = PptxReader.read(ByteArrayInputStream(build(TemplateKind.SLIDES_MIDNIGHT)))
        assertEquals(Fill.Solid(0xFF10141F), midnight.slides[1].background)
    }
}
