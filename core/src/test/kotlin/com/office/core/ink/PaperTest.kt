package com.office.core.ink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PaperTest {

    @Test
    fun patternsStayOnThePage() {
        for (style in PaperStyle.entries) for (spacing in listOf(Paper.NARROW, Paper.MEDIUM, Paper.WIDE)) for ((w, h) in listOf(595f to 842f, 842f to 595f, 200f to 200f)) {
            val m = Paper(style, Paper.WHITE, spacing).marks(w, h)
            for (list in listOf(m.lines, m.accents, m.dots, m.boxes)) {
                for (i in list.indices step 2) {
                    assertTrue("$style $spacing $w x $h: ${list[i]}, ${list[i + 1]}", list[i] in 0f..w && list[i + 1] in 0f..h)
                }
            }
            if (style != PaperStyle.BLANK && h > 500) assertTrue("$style shows something", m.lines.size + m.dots.size > 20)
            assertEquals(0, m.lines.size % 4)
            assertEquals(0, m.boxes.size % 4)
        }
    }

    @Test
    fun ruledLinesAreEvenlyApart() {
        val y = Paper(PaperStyle.RULED, spacing = 20f).marks(595f, 842f).lines.toList().chunked(4).map { it[1] }
        assertTrue(y.zipWithNext().all { (a, b) -> abs(b - a - 20f) < 0.01f })
    }

    @Test
    fun darkPaperIsKnownAndLinesShowOnEveryPaper() {
        assertEquals(listOf(false, false, false, true, true), Paper.COLORS.map { Paper(color = it).dark })
        for (c in Paper.COLORS) {
            val p = Paper(color = c)
            val gap = abs(Paper.brightness(p.lineColor) - Paper.brightness(c))
            assertTrue("a quiet line, not a loud one: $gap", gap in 0.08f..0.35f)
        }
    }

    @Test
    fun inkThatWouldVanishTurnsAround() {
        assertEquals("black becomes white", 0xDCDFE5, Paper.readable(0x1A1D23, Paper.SLATE))
        assertEquals(0x000000, Paper.readable(0xFFFFFF, Paper.WHITE))
        assertEquals(0xD93A2B, Paper.readable(0xD93A2B, Paper.WHITE))
        assertFalse(Paper.readable(0x101216, Paper.BLACK) == 0x101216)
        // There and back again.
        assertEquals(0x1A1D23, Paper.readable(Paper.readable(0x1A1D23, Paper.BLACK), Paper.WHITE))
        assertEquals(0x1E3A8A, Paper.turned(Paper.turned(0x1E3A8A)))
    }

    @Test
    fun aColourKeepsItsHueOnDarkPaper() {
        // Navy, the colour the fountain pen comes with, was once sand on a dark sheet.
        for (paper in listOf(Paper.SLATE, Paper.BLACK)) assertEquals(0x7591E1, Paper.readable(0x1E3A8A, paper))
        for (paper in listOf(Paper.SLATE, Paper.BLACK)) for (ink in listOf(0x1E3A8A, 0x0000FF, 0x00004D, 0x4A0000, 0x123B12, 0x3A3F47, 0x202020, 0x7C3AED)) {
            val shown = Paper.readable(ink, paper)
            assertTrue("%06X on %06X: %06X".format(ink, paper, shown), abs(Paper.brightness(shown) - Paper.brightness(paper)) > 0.19f)
            assertEquals("%06X turned into %06X".format(ink, shown), strongest(ink), strongest(shown))
        }
    }

    /** Which of red, green and blue there is most of. */
    private fun strongest(c: Int): Int = listOf(16, 8, 0).maxOf { (c shr it) and 0xFF }.let { most -> listOf(16, 8, 0).filter { (c shr it) and 0xFF == most }.sum() }
}
