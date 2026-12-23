package com.office.core

import com.office.core.ppt.PptReader
import com.office.core.drawing.Fill
import com.office.core.pptx.SlideShape
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class PptTest {
    private fun fixture(name: String) = javaClass.classLoader!!.getResourceAsStream("fixtures/$name")!!.readBytes()

    @Test fun readsSlidesTextPicturesAndNotes() {
        val bytes = fixture("legacy.ppt")
        assertTrue(PptReader.isPpt(bytes))
        val pres = PptReader.read(bytes)
        assertEquals(3, pres.slides.size)
        fun texts(i: Int) = pres.slides[i].shapes.filterIsInstance<SlideShape.TextBox>().flatMap { b -> b.paragraphs.map { it.text } }
        assertTrue(texts(0).toString(), "Legacy Deck" in texts(0))
        assertTrue("İzmir, Şirin ve ğüş" in texts(0))
        assertTrue(texts(1).toString(), texts(1).containsAll(listOf("Agenda", "Welcome", "Important", "Detail")))
        assertEquals("Remember the intro", pres.slides[1].notes)
        val title = pres.slides[1].shapes.filterIsInstance<SlideShape.TextBox>().first { b -> b.paragraphs.any { it.text == "Agenda" } }
        assertTrue(title.isTitle)
        val body = pres.slides[1].shapes.filterIsInstance<SlideShape.TextBox>().first { b -> b.paragraphs.any { it.text == "Welcome" } }
        val important = body.paragraphs.first { it.text == "Important" }
        assertTrue(important.runs[0].bold)
        assertEquals(0xFFC02020L, important.runs[0].color)
        assertEquals(1, body.paragraphs.first { it.text == "Detail" }.level)
        assertTrue(body.paragraphs[0].bullet)

        val third = pres.slides[2].shapes
        val pic = third.filterIsInstance<SlideShape.Picture>().single()
        assertEquals(914400L, pic.frame.x)
        assertEquals(1828800L, pic.frame.width)
        assertTrue(third.any { it is SlideShape.Figure && it.look.fill == Fill.Solid(0xFF2F56B8) } || third.any { it is SlideShape.TextBox && it.look.fill == Fill.Solid(0xFF2F56B8) })
        val free = third.filterIsInstance<SlideShape.TextBox>().first { b -> b.paragraphs.any { it.text == "Free text" } }
        assertTrue(free.paragraphs[0].runs[0].italic)
        assertEquals(28f, free.paragraphs[0].runs[0].sizePt!!, 0.01f)
        assertEquals(9144000L, pres.width)
        assertEquals(6858000L, pres.height)
    }

    @Test fun convertsToPptxKeepingContent() {
        val pres = PptReader.read(fixture("legacy.ppt"))
        val bytes = com.office.core.pptx.PptxSlides.fromPresentation(pres)
        val pkg = com.office.core.zip.ZipPackage.read(java.io.ByteArrayInputStream(bytes))
        val again = com.office.core.pptx.PptxReader.read(pkg)
        assertEquals(pres.slides.size, again.slides.size)
        assertEquals(pres.width, again.width)
        for ((a, b) in pres.slides.zip(again.slides)) {
            fun texts(s: com.office.core.pptx.Slide) = s.shapes.filterIsInstance<SlideShape.TextBox>().flatMap { t -> t.paragraphs.map { it.text } }
            assertEquals(texts(a), texts(b))
            assertEquals(a.notes, b.notes)
            assertEquals(a.background, b.background)
            assertEquals(a.shapes.map { it.frame }, b.shapes.map { it.frame })
        }
        val important = again.slides[1].shapes.filterIsInstance<SlideShape.TextBox>().flatMap { it.paragraphs }.first { it.text == "Important" }
        assertTrue(important.runs[0].bold)
        assertEquals(0xFFC02020L, important.runs[0].color)
        assertTrue(important.bullet)
        assertTrue(again.slides[1].shapes.filterIsInstance<SlideShape.TextBox>().first().isTitle)
        val pic = again.slides[2].shapes.filterIsInstance<SlideShape.Picture>().single()
        assertTrue(pic.image.contentEquals(pres.slides[2].shapes.filterIsInstance<SlideShape.Picture>().single().image))
        // Slide operations work on the converted package.
        assertEquals(4, com.office.core.pptx.PptxSlides.count(com.office.core.pptx.PptxSlides.duplicate(pkg, 1)))
    }
}
