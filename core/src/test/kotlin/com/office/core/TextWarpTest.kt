package com.office.core

import com.office.core.drawing.TextWarp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lines that bend text, in a box 200 wide and 100 high. */
class TextWarpTest {

    private fun guides(name: String, vararg adjust: Pair<String, Double>) = TextWarp(name, adjust.toMap()).guides(200.0, 100.0)!!
    private fun near(message: String, x: Double, y: Double, c: com.office.core.drawing.Curve, u: Double) {
        assertEquals("$message, across", x, c.x(u), 0.6)
        assertEquals("$message, down", y, c.y(u), 0.6)
    }

    @Test fun textFillsTheRoomBetweenTwoLines() {
        val (top, bottom) = guides("textInflateTop", "adj" to 50000.0).curves
        near("the ends of the upper one", 0.0, 50.0, top, 0.0)
        near("its middle", 100.0, 25.0, top, 0.5)
        near("the lower one is straight", 100.0, 100.0, bottom, 0.5)

        val (left, right) = guides("textCascadeUp").curves
        near("falls towards the left", 0.0, 13.9, left, 0.0)
        near("and ends at the top", 200.0, 0.0, left, 1.0)
        near("the lower one", 200.0, 44.4, right, 1.0)

        val wave = guides("textWave1", "adj2" to 10000.0)
        assertEquals("the ends are moved against each other", listOf(0.0, 160.0, 40.0, 200.0), wave.curves.flatMap { listOf(it.x(0.0), it.x(1.0)) })
        assertTrue("goes up first", wave.curves[0].y(0.25) < 12.5 && wave.curves[0].y(0.75) > 12.5)
        assertEquals("two rooms for two lines", 4, guides("textDeflateInflate").curves.size)
    }

    @Test fun textStandsOnALine() {
        val up = guides("textArchUp")
        assertTrue(up.along)
        near("from the left", 0.0, 50.0, up.curves[0], 0.0)
        near("over the top", 100.0, 0.0, up.curves[0], 0.5)
        near("to the right", 200.0, 50.0, up.curves[0], 1.0)
        val down = guides("textArchDown").curves[0]
        near("from the left below", 0.0, 50.0, down, 0.0)
        near("through the bottom", 100.0, 100.0, down, 0.5)
        val circle = guides("textCircle", "adj" to 16200000.0).curves[0]
        near("begins at the top", 100.0, 0.0, circle, 0.0)
        near("half around the right", 200.0, 50.0, circle, 0.5)
        near("to the bottom", 100.0, 100.0, circle, 1.0)
        assertEquals("one above, one across, one below", 3, guides("textButton").curves.size)
    }

    @Test fun everyKindHasItsLines() {
        for (n in 136..175) {
            val warp = TextWarp.old(n, null, null)
            val g = assertNotNull(warp.name, warp.guides(200.0, 100.0)).let { warp.guides(200.0, 100.0)!! }
            for (c in g.curves) for (i in 0..20) {
                assertTrue("${warp.name} stays in its box, across", c.x(i / 20.0) in -1.0..201.0)
                assertTrue("${warp.name} stays in its box, down: ${c.y(i / 20.0)}", c.y(i / 20.0) in -15.0..115.0)
            }
            if (!g.along) assertEquals("${warp.name}: two lines belong together", 0, g.curves.size % 2)
        }
        assertNull(TextWarp("textUnheardOf").guides(200.0, 100.0))
    }

    @Test fun oldFilesMeasureTheirHandlesDifferently() {
        assertEquals(mapOf("adj" to 50000.0), TextWarp.old(136, 10800, null).adjust)
        assertEquals("degrees, half way around the other way", mapOf("adj" to 16200000.0), TextWarp.old(144, -90 shl 16, null).adjust)
        assertEquals(mapOf("adj1" to 10800000.0, "adj2" to 50000.0), TextWarp.old(148, 180 shl 16, 5400).adjust)
        assertEquals("older: height, then the way to the side", mapOf("adj1" to 12500.0, "adj2" to 0.0), TextWarp.old(156, 2700, 10800).adjust)
        assertEquals("newer: the other way around", mapOf("adj1" to 12500.0, "adj2" to 0.0), TextWarp.old(156, 0, 2700).adjust)
    }
}
