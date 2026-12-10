package com.office.core

import com.office.core.scan.PageFrame
import com.office.core.scan.TextLayer
import com.office.core.scan.TextPlacement
import com.office.core.scan.WordBox
import org.junit.Assert.assertEquals
import org.junit.Test

class TextLayerTest {

    /** Every character is half the font size wide; ascent 0.8 and descent 0.2 make a line box one font size tall. */
    private fun place(lines: List<List<WordBox>>, frame: PageFrame) =
        TextLayer.place(lines, frame, ascent = 0.8f, descent = 0.2f) { it.length * 0.5f }

    private fun assertAt(p: TextPlacement, x: Float, y: Float, size: Float, scale: Float, angle: Int) {
        assertEquals("x of '${p.text}'", x, p.x, 0.01f)
        assertEquals("y of '${p.text}'", y, p.y, 0.01f)
        assertEquals("size of '${p.text}'", size, p.size, 0.01f)
        assertEquals("scale of '${p.text}'", scale, p.scale, 0.01f)
        assertEquals("angle of '${p.text}'", angle, p.angle)
    }

    @Test
    fun wordsSitOnTheirBoxesOnAnUprightPage() {
        // An A4 page shown as a picture twice its size in points.
        val frame = PageFrame(0f, 0f, 595f, 842f, 0, 1190, 1684)
        val line = listOf(WordBox("Hello", 100f, 200f, 300f, 240f), WordBox("world", 340f, 204f, 540f, 240f))
        val out = place(listOf(line), frame)
        assertEquals(listOf("Hello", " ", "world"), out.map { it.text })
        // Box 50..150 pt wide, line 100..120 pt from the top: size 20, baseline 4 pt above the bottom.
        assertAt(out[0], 50f, 842f - 116f, 20f, 200f, 0)
        // The space fills the gap between the words (150..170 pt): natural width 10 pt.
        assertAt(out[1], 150f, 842f - 116f, 20f, 200f, 0)
        assertAt(out[2], 170f, 842f - 116f, 20f, 200f, 0)
    }

    @Test
    fun theCropBoxMovesTheText() {
        val frame = PageFrame(10f, 20f, 100f, 200f, 0, 100, 200)
        val out = place(listOf(listOf(WordBox("ab", 0f, 0f, 10f, 10f))), frame)
        // Baseline 2 pt above the line's bottom (10 pt from the top of the shown page).
        assertAt(out.single(), 10f, 20f + 200f - 8f, 10f, 100f, 0)
    }

    @Test
    fun turnedPagesTurnTheText() {
        // A portrait page 600 x 800 with /Rotate shows as 800 x 600 for 90 and 270 degrees.
        val word = listOf(listOf(WordBox("abcd", 100f, 50f, 200f, 70f)))
        // Shown at 1:1, so the baseline is 66 pt down the shown page and the word starts 100 pt from its left.
        assertAt(place(word, PageFrame(0f, 0f, 600f, 800f, 90, 800, 600)).single(), 66f, 100f, 20f, 250f, 90)
        assertAt(place(word, PageFrame(0f, 0f, 600f, 800f, 270, 800, 600)).single(), 600f - 66f, 800f - 100f, 20f, 250f, 270)
        assertAt(place(word, PageFrame(0f, 0f, 600f, 800f, 180, 600, 800)).single(), 600f - 100f, 66f, 20f, 250f, 180)
    }

    @Test
    fun emptyWordsAndBoxesAreSkipped() {
        val frame = PageFrame(0f, 0f, 100f, 100f, 0, 100, 100)
        val out = place(listOf(listOf(WordBox(" ", 0f, 0f, 10f, 10f), WordBox("x", 5f, 5f, 5f, 9f)), emptyList()), frame)
        assertEquals(emptyList<TextPlacement>(), out)
    }
}
