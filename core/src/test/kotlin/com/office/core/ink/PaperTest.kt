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
        assertEquals(0xE5E2DC, Paper.readable(0x1A1D23, Paper.SLATE))
        assertEquals(0x000000, Paper.readable(0xFFFFFF, Paper.WHITE))
        assertEquals(0xD93A2B, Paper.readable(0xD93A2B, Paper.WHITE))
        assertFalse(Paper.readable(0x101216, Paper.BLACK) == 0x101216)
        // There and back again.
        assertEquals(0x1A1D23, Paper.readable(Paper.readable(0x1A1D23, Paper.BLACK), Paper.WHITE))
    }
}
