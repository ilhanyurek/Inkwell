package com.office.core

import com.office.core.pptx.PptxReader
import com.office.core.pptx.PptxWriter
import com.office.core.pptx.SlideShape
import com.office.core.util.PageRanges
import com.office.core.util.TextDiff
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class ToolsCoreTest {

    @Test
    fun pageRanges() {
        assertEquals(listOf(0, 1, 2, 4), PageRanges.parse("1-3, 5", 10))
        assertEquals(listOf(7, 8, 9), PageRanges.parse("8-", 10))
        assertEquals(listOf(0, 1), PageRanges.parse("-2", 10))
        assertEquals(listOf(2, 1, 0), PageRanges.parse("3-1", 10))
        assertEquals(listOf(0), PageRanges.parse("1,1;1", 10))
        assertNull(PageRanges.parse("0", 10))
        assertNull(PageRanges.parse("11", 10))
        assertNull(PageRanges.parse("a-b", 10))
        assertNull(PageRanges.parse("  ", 10))
        assertEquals("1-3, 5, 8", PageRanges.format(listOf(2, 0, 1, 4, 7)))
        // What keyboards of other languages put in, and spaces alone.
        assertEquals(listOf(0, 1, 2, 4), PageRanges.parse("1\u20133\u060C 5", 10))
        assertEquals(listOf(0, 1, 2, 4), PageRanges.parse("\u0661 - \u0663 \u3001\u0665", 10))
        assertEquals(listOf(1, 3, 7, 8, 9), PageRanges.parse(" 2 4  8 \u2014 ", 10))
        assertNull(PageRanges.parse("1-3-5", 10))
    }

    @Test
    fun textDiff() {
        val d = TextDiff.lines("a\nb\nc\nd", "a\nB\nc\nd\ne")
        assertEquals(
            listOf(
                TextDiff.Line(TextDiff.Kind.SAME, "a"),
                TextDiff.Line(TextDiff.Kind.REMOVED, "b"),
                TextDiff.Line(TextDiff.Kind.ADDED, "B"),
                TextDiff.Line(TextDiff.Kind.SAME, "c"),
                TextDiff.Line(TextDiff.Kind.SAME, "d"),
                TextDiff.Line(TextDiff.Kind.ADDED, "e"),
            ),
            d,
        )
        assertEquals(3, TextDiff.lines("x\ny\nz", "x\ny\nz").count { it.kind == TextDiff.Kind.SAME })
    }

    @Test
    fun longTextsWithFewChangesShowOnlyThose() {
        // Two versions of a long contract, changed at its beginning, in the middle and at its end.
        val old = List(9000) { if (it % 7 == 0) "" else "Clause $it: the parties agree" }
        val new = old.toMutableList().apply {
            this[8] = "Clause 8: the parties do not agree"
            add(4400, "A clause of its own")
            removeAt(8950)
        }
        val d = TextDiff.diff(old, new)
        assertEquals(old, d.filter { it.kind != TextDiff.Kind.ADDED }.map { it.text })
        assertEquals(new, d.filter { it.kind != TextDiff.Kind.REMOVED }.map { it.text })
        assertEquals(listOf("Clause 8: the parties do not agree", "A clause of its own"), d.filter { it.kind == TextDiff.Kind.ADDED }.map { it.text })
        assertEquals(2, d.count { it.kind == TextDiff.Kind.REMOVED })
        // Parts in another order, and texts that have nothing in common.
        val moved = old.drop(3000) + old.take(3000)
        val m = TextDiff.diff(old, moved)
        assertEquals(old, m.filter { it.kind != TextDiff.Kind.ADDED }.map { it.text })
        assertEquals(moved, m.filter { it.kind != TextDiff.Kind.REMOVED }.map { it.text })
        assertEquals(3000, m.count { it.kind == TextDiff.Kind.ADDED })
        val other = List(5000) { "Verse $it" }
        assertEquals(old.size + other.size, TextDiff.diff(old, other).size)
    }

    @Test
    fun pptxWriterMakesPictureSlides() {
        val png = javaClass.classLoader!!.getResourceAsStream("fixtures/deck.pptx")!!.use { input ->
            com.office.core.zip.ZipPackage.read(input).entries.entries.first { it.key.endsWith(".png") }.value
        }
        val out = ByteArrayOutputStream()
        PptxWriter.writePictures(
            listOf(PptxWriter.Picture(png, 200, 100, jpeg = false), PptxWriter.Picture(png, 100, 200, jpeg = false)),
            out,
        )
        File("build/fixture-out").apply { mkdirs() }.resolve("pictures.pptx").writeBytes(out.toByteArray())
        val pres = PptxReader.read(out.toByteArray().inputStream())
        assertEquals(2, pres.slides.size)
        val pic = pres.slides[1].shapes.single() as SlideShape.Picture
        // A portrait picture on a 16:9 slide is centred horizontally and fills the height.
        assertEquals(pres.height, pic.frame.height)
        assertEquals((pres.width - pic.frame.width) / 2, pic.frame.x)
    }
}
