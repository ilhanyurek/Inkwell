package com.office.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.ui.common.Metafile
import com.office.app.ui.common.Pictures
import com.office.core.image.PictureKind
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The drawings of LibreOffice, by the colours at single places. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class StarDrawingTest {

    // --- a small writer of such drawings, whose units are hundredths of a millimetre --------------------------

    private fun bytes(vararg parts: ByteArray) = ByteArrayOutputStream().apply { parts.forEach(::write) }.toByteArray()
    private fun u8(v: Int) = byteArrayOf(v.toByte())
    private fun u16(vararg v: Int) = bytes(*v.map { byteArrayOf(it.toByte(), (it shr 8).toByte()) }.toTypedArray())
    private fun i32(vararg v: Int) = bytes(*v.map { u16(it, it shr 16) }.toTypedArray())
    private fun part(version: Int, vararg inside: ByteArray) = bytes(*inside).let { bytes(u16(version), i32(it.size), it) }
    private fun command(type: Int, vararg inside: ByteArray, version: Int = 1) = bytes(u16(type), part(version, *inside))
    private fun map(unit: Int, x: Int = 0, y: Int = 0, up: Int = 1, down: Int = 1, plain: Boolean = false) = part(1, u16(unit), i32(x, y, up, down, up, down), u8(if (plain) 1 else 0))
    private fun drawing(vararg commands: ByteArray, wide: Int = 2000, high: Int = 1000, x: Int = 0, y: Int = 0) =
        bytes("VCLMTF".toByteArray(), bytes(part(1, i32(0), map(0, x, y, plain = x == 0 && y == 0), i32(wide, high, commands.size))), *commands)

    private fun fill(color: Int?) = command(133, i32(color ?: 0), u8(if (color == null) 0 else 1))
    private fun line(color: Int?) = command(132, i32(color ?: 0), u8(if (color == null) 0 else 1))
    private fun rect(l: Int, t: Int, r: Int, b: Int) = command(103, i32(l, t, r, b))
    private fun points(vararg p: Int) = bytes(u16(p.size / 2), i32(*p))
    private fun wide(s: String) = s.toByteArray(Charsets.UTF_16LE)

    /** One dot for every ten units, so that 2000 x 1000 become 200 x 100. */
    private fun drawn(b: ByteArray) = Metafile.draw(b, 200)!!

    private fun assertColor(what: String, wanted: Int, b: Bitmap, x: Int, y: Int) {
        val c = b.getPixel(x, y)
        val near = listOf(24, 16, 8, 0).all { kotlin.math.abs((c ushr it and 255) - (wanted ushr it and 255)) < 14 }
        assertTrue("$what: %08X instead of %08X".format(c, wanted), near)
    }

    private val red = 0xFFFF0000.toInt()
    private val green = 0xFF00FF00.toInt()
    private val blue = 0xFF0000FF.toInt()
    private val white = 0xFFFFFFFF.toInt()

    @Test
    fun areasAndPartsOfThemAreDrawn() {
        val b = drawn(
            drawing(
                line(null), fill(0xFF0000), rect(0, 0, 1000, 1000),
                // Behind a push the colour, the place and the size change, and all of it comes back.
                command(139, u16(0xFFFF)), command(137, map(13, 2000, 0, 1, 2)), fill(0x0000FF), rect(0, 0, 1000, 1000), command(140),
                rect(1600, 600, 2000, 1000),
                // Half seen through, on white and on red.
                fill(0x00FF00), command(142, u16(1), points(800, 700, 1200, 700, 1200, 900, 800, 900), u16(50)),
                // Only the middle of this one is let through.
                command(139, u16(0xFFFF)), command(129, i32(100, 100, 299, 299)), rect(0, 0, 900, 900), command(140),
            ),
        )
        assertEquals(200 to 100, b.width to b.height)
        assertColor("left", red, b, 50, 50)
        assertColor("from the middle on, half as large", blue, b, 125, 25)
        assertColor("behind it nothing is drawn", 0, b, 170, 25)
        assertColor("the colour from before", red, b, 180, 80)
        assertColor("seen through on red", 0xFF7F7F00.toInt(), b, 90, 80)
        assertColor("seen through on nothing", 0x7F00FF00, b, 110, 80)
        assertColor("within the hole", green, b, 20, 20)
        assertColor("beside it", red, b, 50, 20)
    }

    @Test
    fun drawingsBeginWhereTheySay() {
        val b = drawn(drawing(line(null), fill(0x0000FF), rect(-1000, -500, 0, 0), fill(0xFF0000), rect(0, 0, 1000, 500), x = -1000, y = -500))
        assertColor("the first quarter", blue, b, 50, 25)
        assertColor("the last one", red, b, 150, 75)
        assertColor("the others", 0, b, 150, 25)
    }

    @Test
    fun outlinesBendAndGradientsRun() {
        // The upper side goes up to the top in a bend, which plain points know nothing of.
        val straight = points(0, 1000, 0, 500, 0, 0, 1000, 0, 1000, 500, 1000, 1000)
        val kinds = bytes(u8(0), u8(0), u8(2), u8(2), u8(0), u8(0))
        val b = drawn(
            drawing(
                line(null), fill(0xFF0000), command(110, straight, u8(1), part(1, straight, u8(1), kinds), version = 2),
                command(125, i32(1000, 0, 2000, 1000), part(1, u16(0, 0x8000, 0, 0, 0, 0x8000, 0xFFFF, 0xFFFF, 0xFFFF, 900, 0, 50, 50, 100, 100, 0))),
            ),
        )
        assertColor("below the bend", red, b, 50, 30)
        assertColor("above it", 0, b, 50, 5)
        assertColor("in its corner", 0, b, 5, 10)
        val row = listOf(105, 130, 150, 170, 195).map { Color.red(b.getPixel(it, 50)) }
        assertTrue("one colour runs into the other: $row", row == row.sorted() || row == row.sortedDescending())
        assertTrue("$row", kotlin.math.abs(row.first() - row.last()) > 200)
    }

    @Test
    fun picturesHaveTheirHoles() {
        fun dib(bits: Int, colors: ByteArray, vararg rows: ByteArray): ByteArray {
            val head = bytes(i32(40, 2, 2), u16(1, bits), i32(0, 0, 0, 0, 0, 0))
            val dots = bytes(*rows)
            return bytes("BM".toByteArray(), i32(14 + 40 + colors.size + dots.size, 0, 14 + 40 + colors.size), head, colors, dots)
        }
        // Rows stand upside down: red and green below, blue and white above.
        val image = dib(24, ByteArray(0), bytes(byteArrayOf(0, 0, -1, 0, -1, 0), ByteArray(2)), bytes(byteArrayOf(-1, 0, 0, -1, -1, -1), ByteArray(2)))
        val gray = bytes(*(0..255).map { i32(it * 0x010101) }.toTypedArray())
        // Only the lower left dot is seen through.
        val mask = dib(8, gray, byteArrayOf(-1, 0, 0, 0), byteArrayOf(0, 0, 0, 0))
        val b = drawn(drawing(command(120, image, i32(0x25091962, 0xACB20201.toInt()), u8(2), mask, i32(0, 0, 1000, 1000)), command(117, image, i32(1000, 0, 1000, 1000))))
        assertColor("blue above", blue, b, 20, 20)
        assertColor("white beside it", white, b, 80, 20)
        assertColor("the hole", 0, b, 20, 80)
        assertColor("green", green, b, 80, 80)
        assertColor("without a mask nothing is missing", red, b, 120, 80)
    }

    @Test
    fun textStandsWhereItIsPut() {
        fun font(every: Boolean) = command(
            138, part(1, u16(5), "Arial".toByteArray(), u16(0), i32(0, 400), u16(if (every) 0xFFFF else 1, 0, 0, 5, 0, 0, 0, 0, 0, 0), u8(0), u8(0), u8(0)),
        )
        fun long(s: String) = bytes(i32(s.length), wide(s))
        fun short(s: String) = bytes(u16(s.length), wide(s))
        fun ink(b: Bitmap, xs: IntRange, ys: IntRange) = ys.sumOf { y -> xs.count { x -> Color.alpha(b.getPixel(x, y)) > 128 } }
        val text = "HHHH"
        // Newer files write letters of two bytes when the font knows all languages, and repeat them behind the places of the letters.
        val b = drawn(
            drawing(
                command(134, i32(0x000000)), command(136, u16(1)), font(true),
                command(113, i32(100, 600), long(text), u16(0, 4), i32(4, 400, 800, 1200, 1600), short(text), version = 2),
            ),
        )
        assertTrue("the first letter: ${ink(b, 10..45, 30..60)}", ink(b, 10..45, 30..60) > 100)
        assertTrue("the last one stands far to the right", ink(b, 130..165, 30..60) > 100)
        assertEquals("nothing below the line", 0, ink(b, 0..199, 64..99))
        assertTrue("older files", ink(drawn(drawing(command(136, u16(1)), font(false), command(112, i32(100, 600), u16(4), text.toByteArray(), u16(0, 4)))), 10..120, 30..60) > 200)
    }

    @Test
    fun officeGetsAPictureItKnows() {
        val star = drawing(line(null), fill(0xFF0000), rect(0, 0, 2000, 1000))
        assertEquals(PictureKind.SVM, PictureKind.of(star))
        assertTrue(Pictures.needsConversion(star))
        assertEquals("points", 56.7f to 28.3f, Metafile.size(star)!!.let { (w, h) -> Math.round(w * 10) / 10f to Math.round(h * 10) / 10f })
        val png = Pictures.forOffice(star)!!
        assertEquals(PictureKind.PNG, PictureKind.of(png))
        val made = BitmapFactory.decodeByteArray(png, 0, png.size)
        assertEquals("twice as wide as high", 2f, made.width.toFloat() / made.height, 0.05f)
        assertColor("its colour", red, made, 20, 20)
        assertNull("what Office knows stays as it is", Pictures.forOffice(png))
        // Damaged files are drawn as far as they go.
        for (n in 0 until star.size) Metafile.draw(star.copyOf(n), 50)
        assertNotNull(Pictures.decode(star, 100))
    }
}
