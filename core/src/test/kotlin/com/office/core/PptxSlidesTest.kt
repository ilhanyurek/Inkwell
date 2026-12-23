package com.office.core

import com.office.core.pptx.PptxReader
import com.office.core.pptx.PptxSlides
import com.office.core.pptx.SlideShape
import com.office.core.zip.ZipPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class PptxSlidesTest {

    private fun fixture(name: String): ByteArray = javaClass.getResourceAsStream("/fixtures/$name")!!.use { it.readBytes() }

    private val outDir = File("build/fixture-out").apply { mkdirs() }

    private fun titles(pkg: ZipPackage) = PptxReader.read(pkg).slides.map { s ->
        s.shapes.filterIsInstance<SlideShape.TextBox>().firstOrNull()?.paragraphs?.joinToString(" ") { it.text }.orEmpty()
    }

    @Test fun aSlideShowBecomesAnOrdinaryPresentation() {
        val deck = ZipPackage.read(fixture("deck.pptx"))
        val main = "presentationml.presentation.main+xml"
        fun types(p: ZipPackage) = String(p.bytes("[Content_Types].xml")!!)
        val show = PptxSlides.fitted(deck, "ppsx")
        assertTrue("presentationml.slideshow.main+xml" in types(show) && main !in types(show))
        val back = PptxSlides.fitted(show, "pptx")
        assertTrue(main in types(back) && "slideshow.main" !in types(back))
        assertEquals(titles(deck), titles(back))
        assertEquals("an ending that says nothing changes nothing", types(show), types(PptxSlides.fitted(show, "bak")))
        // A presentation with macros: without them in .pptx, with them in .pptm.
        val parts = LinkedHashMap(deck.entries)
        parts["ppt/vbaProject.bin"] = byteArrayOf(1, 2, 3)
        parts["[Content_Types].xml"] = types(deck).replace("application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml", "application/vnd.ms-powerpoint.presentation.macroEnabled.main+xml")
            .replace("<Default ", "<Default Extension=\"bin\" ContentType=\"application/vnd.ms-office.vbaProject\"/><Default ").replaceFirst("<Default Extension=\"bin\" ContentType=\"application/vnd.ms-office.vbaProject\"/>".repeat(2), "").toByteArray()
        parts["ppt/_rels/presentation.xml.rels"] = String(deck.bytes("ppt/_rels/presentation.xml.rels")!!)
            .replace("</Relationships>", "<Relationship Id=\"rIdVba\" Type=\"http://schemas.microsoft.com/office/2006/relationships/vbaProject\" Target=\"vbaProject.bin\"/></Relationships>").toByteArray()
        val macros = ZipPackage(parts)
        assertTrue("ppt/vbaProject.bin" in PptxSlides.fitted(macros, "pptm"))
        val plain = PptxSlides.fitted(macros, "pptx")
        assertTrue("ppt/vbaProject.bin" !in plain && main in types(plain))
        assertEquals(titles(deck), titles(plain))
    }

    @Test fun slideOperationsOnPythonPptxDeck() {
        var pkg = ZipPackage.read(ByteArrayInputStream(fixture("deck.pptx")))
        val before = titles(pkg)
        assertEquals(3, before.size)

        pkg = PptxSlides.move(pkg, 0, 2)
        assertEquals(listOf(before[1], before[2], before[0]), titles(pkg))
        pkg = PptxSlides.move(pkg, 2, 0)
        assertEquals(before, titles(pkg))

        pkg = PptxSlides.duplicate(pkg, 1)
        assertEquals(listOf(before[0], before[1], before[1], before[2]), titles(pkg))
        assertEquals("", PptxReader.read(pkg).slides[2].notes)

        pkg = PptxSlides.addSlide(pkg, 3)
        val slides = PptxReader.read(pkg).slides
        assertEquals(5, slides.size)
        val boxes = slides[4].shapes.filterIsInstance<SlideShape.TextBox>()
        assertEquals(2, boxes.size)
        assertTrue(boxes.all { b -> b.shapeId != null && b.paragraphs.all { it.text.isEmpty() } })

        pkg = PptxSlides.delete(pkg, 0)
        assertEquals(listOf(before[1], before[1], before[2], ""), titles(pkg))
        assertTrue(pkg.entries.keys.none { it.endsWith("slides/slide1.xml") })

        val out = ByteArrayOutputStream()
        ZipPackage.write(out, pkg.entries.toList())
        File(outDir, "deck-slides.pptx").writeBytes(out.toByteArray())
    }

    @Test fun newPresentationReadsBackAndGrows() {
        val bytes = PptxSlides.newPresentation("Launch plan", "Team review")
        File(outDir, "new.pptx").writeBytes(bytes)
        var pkg = ZipPackage.read(ByteArrayInputStream(bytes))
        assertEquals(listOf("Launch plan"), titles(pkg))
        pkg = PptxSlides.addSlide(pkg, 0)
        pkg = PptxSlides.addSlide(pkg, 1)
        assertEquals(3, PptxReader.read(pkg).slides.size)
        val out = ByteArrayOutputStream()
        ZipPackage.write(out, pkg.entries.toList())
        File(outDir, "new-grown.pptx").writeBytes(out.toByteArray())
    }
}
