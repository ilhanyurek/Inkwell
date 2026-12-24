package com.office.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.export.Typesetter
import com.office.app.ui.common.Metafile
import com.office.app.ui.common.Pictures
import com.office.app.ui.slides.PresentMode
import com.office.app.ui.slides.SlideImages
import com.office.app.ui.slides.SlidePictures
import com.office.app.ui.slides.SlideRenderer
import com.office.core.docx.LayoutItem
import com.office.core.docx.LayoutRun
import com.office.core.drawing.Fill
import com.office.core.drawing.Geometry
import com.office.core.drawing.PictureChanges
import com.office.core.drawing.Shadow
import com.office.core.drawing.ShapeLook
import com.office.core.drawing.Stroke
import com.office.core.drawing.TextWarp
import com.office.core.pptx.Frame
import com.office.core.pptx.Presentation
import com.office.core.pptx.Slide
import com.office.core.pptx.SlideChart
import com.office.core.pptx.SlideParagraph
import com.office.core.pptx.SlideRun
import com.office.core.pptx.SlideShape
import com.office.core.pptx.TextPlace
import com.office.core.text.Alignment
import com.office.core.text.ParaLook
import com.office.core.text.RunLook
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What slides look like, by the colours at single places. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class SlideDrawingTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val point = 12700L

    /** A slide of 200 x 100 points, one dot each. */
    private fun drawn(vararg shapes: SlideShape, background: Fill? = null): Bitmap {
        val slide = Slide(shapes.toList(), background, "")
        val pres = Presentation(200 * point, 100 * point, listOf(slide))
        return Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888).also { SlideRenderer.draw(Canvas(it), slide, pres, 1f / point, SlidePictures()) }
    }

    private fun frame(x: Int, y: Int, w: Int, h: Int, turned: Float = 0f) = Frame(x * point, y * point, w * point, h * point, turned)

    private fun assertColor(message: String, wanted: Long, is_: Int) {
        val near = listOf(Color.red(is_) to (wanted shr 16), Color.green(is_) to (wanted shr 8), Color.blue(is_) to wanted).all { (a, b) -> kotlin.math.abs(a - (b and 0xFF).toInt()) < 12 }
        assertTrue("$message: %08X".format(is_), near)
    }

    private fun words(text: String, size: Float = 12f, more: SlideRun.() -> SlideRun = { this }) = SlideParagraph(listOf(SlideRun(text, sizePt = size, color = 0xFF000000).more()))

    /** Rows and columns between which something dark stands. */
    private fun Bitmap.dark(): android.graphics.Rect {
        val r = android.graphics.Rect(width, height, 0, 0)
        for (y in 0 until height) for (x in 0 until width) if (Color.red(getPixel(x, y)) < 110) { r.left = minOf(r.left, x); r.right = maxOf(r.right, x + 1); r.top = minOf(r.top, y); r.bottom = maxOf(r.bottom, y + 1) }
        return r
    }

    @Test
    fun aHoleShowsTheBackgroundOfTheSlide() {
        val ground = Fill.Gradient(listOf(0f to 0xFFFF0000, 0.5f to 0xFFFF0000, 0.5f to 0xFF0000FF, 1f to 0xFF0000FF))
        val b = drawn(
            SlideShape.Figure(frame(0, 0, 200, 100), ShapeLook(fill = Fill.Solid(0xFFFFFFFF))),
            // Turned upside down: what is seen through it stays as it is.
            SlideShape.Figure(frame(60, 20, 80, 60, 180f), ShapeLook(Geometry.preset("ellipse"), Fill.Behind)),
            background = ground,
        )
        assertColor("beside the hole", 0xFFFFFF, b.getPixel(20, 50))
        assertColor("the left half", 0xFF0000, b.getPixel(80, 50))
        assertColor("the right half", 0x0000FF, b.getPixel(120, 50))
        assertColor("outside of the round", 0xFFFFFF, b.getPixel(62, 22))
    }

    private val axis = SlideChart.Axis(true, SlideRun("", sizePt = 8f, color = 0xFF000000), null, null, null, null, null, null, false, null)

    private fun bars(vararg values: Double, color: Long = 0xFFFF0000) = SlideChart.Series("s", values.toList(), null, Fill.Solid(color), null, emptyMap(), false, false, null)

    /** A chart of 200 x 100 points with white ground. */
    private fun chart(
        vararg series: SlideChart.Series, kind: SlideChart.Kind = SlideChart.Kind.COLUMN, legend: String? = null, legendPlace: SlideChart.Place = SlideChart.Place.AUTOMATIC,
        plotPlace: SlideChart.Place = SlideChart.Place.AUTOMATIC, table: SlideChart.Table? = null, tilt: Float? = null, names: List<String> = listOf("a", "b"),
    ) = drawn(
        SlideShape.Chart(
            frame(0, 0, 200, 100),
            SlideChart(
                listOf(SlideChart.Group(kind, SlideChart.Stack.NONE, series.toList(), 0f, 0f, 0.5f, 0f, false, tilt)), names, null, legend, axis.text, axis, axis, null, ShapeLook(fill = Fill.Solid(0xFFFFFFFF)), null,
                legendPlace = legendPlace, plotPlace = plotPlace, table = table,
            ),
        ),
    )

    private fun Bitmap.box(color: Long): android.graphics.Rect {
        val r = android.graphics.Rect(width, height, 0, 0)
        for (y in 0 until height) for (x in 0 until width) if (getPixel(x, y) == color.toInt()) { r.left = minOf(r.left, x); r.right = maxOf(r.right, x + 1); r.top = minOf(r.top, y); r.bottom = maxOf(r.bottom, y + 1) }
        return r
    }

    @Test
    fun partsOfAChartStandWhereTheyArePut() {
        val inner = SlideChart.Place(0.5f, 0.2f, 0.4f, 0.5f, inner = true)
        val b = chart(bars(4.0, 4.0), bars(5.0, 5.0, color = 0xFF0000FF), plotPlace = inner, legend = "r", legendPlace = SlideChart.Place(0f, 0.8f, 0.4f, 0.2f)).let { it.box(0xFFFF0000) to it.box(0xFF0000FF) }
        // The first column begins at the edge of the values; the key of its series is further to the left and below.
        assertTrue("key and columns: $b", b.first.left < 60 && b.first.bottom in 85..100 && b.second.right in 178..181)
        val alone = chart(bars(5.0, 5.0), plotPlace = inner).box(0xFFFF0000)
        assertTrue("exactly there: $alone", alone.left in 99..101 && alone.right in 179..181 && alone.bottom in 69..71 && alone.top in 20..32)
    }

    @Test
    fun aTableWithTheValuesStandsBelowTheChart() {
        fun drawn(keys: Boolean) = chart(bars(5.0, 5.0), table = SlideChart.Table(true, true, true, keys, axis.text, Stroke(1f, 0xFF00B050)))
        val with = drawn(false)
        val lines = (0 until 100).filter { y -> (90 until 190).count { Color.green(with.getPixel(it, y)) > Color.red(with.getPixel(it, y)) + 40 } > 60 }
        assertTrue("lines above, between and below: $lines", lines.first() in 60..80 && lines.last() in 90..99 && lines.size in 3..6)
        assertTrue("less room for the columns", with.box(0xFFFF0000).height() < chart(bars(5.0, 5.0)).box(0xFFFF0000).height() - 8)
        assertTrue("the colour of the series beside its name", drawn(true).box(0xFFFF0000).let { it.bottom > with.box(0xFFFF0000).bottom + 8 && it.left < 30 })
    }

    @Test
    fun aPieWithDepthIsFlatAndHasASide() {
        val round = chart(bars(1.0, 1.0), kind = SlideChart.Kind.PIE).box(0xFFFF0000)
        assertEquals("a circle", 1f, round.width() / round.height().toFloat(), 0.05f)
        val deep = chart(bars(1.0, 1.0), kind = SlideChart.Kind.PIE, tilt = 30f)
        val top = deep.box(0xFFFF0000)
        assertEquals("seen at a slant", 2f, top.width() / top.height().toFloat(), 0.1f)
        val side = Color.red(deep.getPixel(100, top.bottom + 3))
        assertTrue("darker in front: $side", side in 150..200 && Color.red(deep.getPixel(100, top.top - 3)) == 255)
    }

    @Test
    fun bentTextFillsItsBoxOrStandsOnItsLine() {
        fun box(kind: String, text: String, vararg adjust: Pair<String, Double>) =
            SlideShape.TextBox(frame(40, 30, 120, 60), listOf(words(text, 20f)), place = TextPlace(0f, 0f, 0f, 0f, warp = TextWarp(kind, adjust.toMap())))
        val plain = drawn(box("textPlain", "HI")).dark()
        assertTrue("from edge to edge: $plain", plain.left in 38..42 && plain.right in 158..162 && plain.top in 28..32 && plain.bottom in 88..92)
        val two = drawn(box("textPlain", "H\nH")).dark()
        assertTrue("and with two lines: $two", two.top in 28..32 && two.bottom in 88..92)
        val hill = drawn(box("textTriangle", "HHHHHHH", "adj" to 50000.0))
        assertTrue("low at the sides", (30 until 55).none { Color.red(hill.getPixel(43, it)) < 110 })
        assertTrue("high in the middle", (30 until 45).any { y -> (90 until 110).any { Color.red(hill.getPixel(it, y)) < 110 } })
        val arch = drawn(box("textArchUp", "HHHHHHHHHHHHHHHHHHHH")).dark()
        assertTrue("above the upper half: $arch", arch.top in 15..29 && arch.bottom < 66)
        val none = drawn(box("textOfAnotherWorld", "HI")).dark()
        assertTrue("a kind nobody knows is shown as it is: $none", none.width() < 40)
    }

    @Test
    fun lettersWithColoursLinesAndShadows() {
        fun box(more: SlideRun.() -> SlideRun, warp: TextWarp? = null) =
            SlideShape.TextBox(frame(0, 0, 200, 100), listOf(words("HHHHHH", 60f) { copy(font = "Arial", bold = true).more() }), place = TextPlace(0f, 0f, 0f, 0f, warp = warp))
        val colours = Fill.Gradient(listOf(0f to 0xFFFF0000, 0.5f to 0xFFFF0000, 0.5f to 0xFF0000FF, 1f to 0xFF0000FF))
        fun Bitmap.count(x: IntRange, y: IntRange = 0 until 100, what: (Int) -> Boolean) = x.sumOf { i -> y.count { what(getPixel(i, it)) } }
        val red = { c: Int -> Color.red(c) > 200 && Color.blue(c) < 60 && Color.green(c) < 60 }
        val blue = { c: Int -> Color.blue(c) > 200 && Color.red(c) < 60 && Color.green(c) < 60 }
        for (warp in listOf(null, TextWarp("textPlain"))) {
            val b = drawn(box({ copy(fill = colours) }, warp))
            assertTrue("red on the left ($warp)", b.count(0 until 80, what = red) > 300 && b.count(0 until 80, what = blue) == 0)
            assertTrue("blue on the right ($warp)", b.count(130 until 200, what = blue) > 300 && b.count(130 until 200, what = red) == 0)
            val lines = drawn(box({ copy(fill = Fill.None, outline = Stroke(2f, 0xFFFF0000)) }, warp))
            assertTrue("only lines ($warp)", lines.count(0 until 200, what = red) > 100 && lines.count(0 until 200) { Color.red(it) < 110 } == 0)
        }
        val both = drawn(box({ copy(color = 0xFF0000FF, outline = Stroke(2f, 0xFFFF0000)) }))
        assertTrue("letters and the lines around them", both.count(0 until 200, what = red) > 100 && both.count(0 until 200, what = blue) > 300)
        for (warp in listOf(null, TextWarp("textPlain"))) {
            val shape = box({ copy(color = 0xFF0000FF, shadow = Shadow(0xFFFF0000, 0f, 0f, 40f)) }, warp)
            val b = drawn(if (warp == null) shape else shape.copy(frame = frame(0, 0, 200, 40)))
            assertTrue("the shadow is below ($warp)", b.count(0 until 200, 62 until 80, red) > 100 && b.count(0 until 200, 0 until 38, red) == 0)
        }
    }

    @Test
    fun picturesWithHolesHaveShadowsWithHoles() {
        val ring = ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).apply { for (x in 0 until 40) for (y in 0 until 40) if (x !in 10 until 30 || y !in 10 until 30) setPixel(x, y, Color.BLUE) }.compress(Bitmap.CompressFormat.PNG, 100, out)
        }.toByteArray()
        val b = drawn(SlideShape.Picture(frame(10, 10, 80, 80), ring, "ring.png", ShapeLook(shadow = Shadow(0xFFFF0000, 0f, 100f, 0f))))
        assertColor("the picture", 0x0000FF, b.getPixel(15, 50))
        assertColor("its hole", 0xFFFFFF, b.getPixel(50, 50))
        assertColor("the shadow", 0xFF0000, b.getPixel(115, 50))
        assertColor("the hole of the shadow", 0xFFFFFF, b.getPixel(150, 50))
        val flat = drawn(SlideShape.Figure(frame(20, 20, 60, 60), ShapeLook(fill = Fill.Solid(0xFF0000FF), shadow = Shadow(0xFFFF0000, 0f, 0f, 0f, high = 0.5f, leanX = -1f, from = "bl"))))
        assertColor("leans to the right behind the shape", 0xFF0000, flat.getPixel(92, 60))
        assertColor("and is not as high", 0xFFFFFF, flat.getPixel(92, 40))
    }

    @Test
    fun coloursOfPicturesAreSeenThrough() {
        val png = ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE); for (i in 0 until 10) for (j in 0 until 20) setPixel(i, j, Color.rgb(200, 0, 0)) }.compress(Bitmap.CompressFormat.PNG, 100, out)
        }.toByteArray()
        fun pic(clear: Long?) = SlideShape.Picture(frame(0, 0, 100, 100), png, "a.png", changes = PictureChanges(clear = clear))
        val ground = Fill.Solid(0xFF00FF00)
        assertColor("white as it is", 0xFFFFFF, drawn(pic(null), background = ground).getPixel(75, 50))
        val b = drawn(pic(0xFFFFFFFF), background = ground)
        assertColor("seen through", 0x00FF00, b.getPixel(75, 50))
        assertColor("the rest stays", 0xC80000, b.getPixel(25, 50))
    }

    @Test
    fun textStandsWhereItsBoxSays() {
        fun box(place: TextPlace, alignment: Alignment = Alignment.START, text: String = "Hello") = drawn(SlideShape.TextBox(frame(50, 0, 100, 100), listOf(words(text).copy(alignment = alignment)), place = place)).dark()
        val none = TextPlace(0f, 0f, 0f, 0f)
        box(none).let { assertTrue("$it", it.left in 50..53 && it.top < 12) }
        box(none.copy(anchor = 2)).let { assertTrue("$it", it.bottom in 88..100) }
        box(none.copy(anchor = 1, wrap = false), Alignment.END).let { assertTrue("$it", it.right in 146..150 && it.top in 35..50) }
        box(none.copy(turned = 90f)).let { assertTrue("downwards along the right edge: $it", it.right in 146..150 && it.top < 4 && it.height() > it.width()) }
        box(none.copy(turned = 270f)).let { assertTrue("upwards along the left edge: $it", it.left in 50..53 && it.bottom > 95 && it.height() > it.width()) }
        val near = box(none).width()
        fun wide(spacing: Float) = drawn(SlideShape.TextBox(frame(50, 0, 100, 100), listOf(words("Hello") { copy(spacingPt = spacing) }), place = none)).dark().width()
        assertTrue("room between the letters", wide(3f) in near + 9..near + 14 && wide(-1f) < near)
    }

    @Test
    fun tooMuchTextIsMadeSmallerAndLongWordsStayWhole() {
        val none = TextPlace(0f, 0f, 0f, 0f)
        fun box(vararg p: SlideParagraph, place: TextPlace, h: Int = 40, w: Int = 100) = drawn(SlideShape.TextBox(frame(0, 0, w, h), p.toList(), place = place)).dark()
        val lines = Array(5) { words("Line", 20f) }
        assertTrue("does not fit", box(*lines, place = none).bottom > 80)
        assertTrue("made to fit", box(*lines, place = none.copy(shrinks = true)).bottom <= 41)
        val empty = SlideParagraph(listOf(SlideRun("", sizePt = 20f)))
        assertEquals("empty lines at the end are no reason", box(words("Line", 20f), place = none), box(words("Line", 20f), empty, empty, place = none.copy(shrinks = true)))
        // Four letters that are a little wider than their box stay in one line.
        val whole = box(words("9/10", 40f), place = none, w = 200, h = 100)
        val tight = box(words("9/10", 40f), place = none, w = whole.width() - 6, h = 100)
        assertTrue("$tight in one line like $whole", tight.bottom <= whole.bottom)
    }

    @Test
    fun aLongWordBeginsNextToItsBullet() {
        val setter = object : Typesetter({ _, _ -> 0f }) { override val dots = 1f }
        val look = RunLook(sizePt = 10f)
        val para = LayoutItem.Para(listOf(LayoutRun("A".repeat(60), look)), Alignment.START, emptySizePt = 10f, label = LayoutRun("•\t", look), look = ParaLook(indentLeft = 20f, firstLine = -20f))
        val plain = para.copy(label = null, look = ParaLook(indentLeft = 20f))
        val lines = setter.TextBlock(plain, 200f, Color.BLACK, { "" }).lines
        assertTrue(lines in 2..4)
        assertEquals("no line for the bullet alone", lines, setter.TextBlock(para, 200f, Color.BLACK, { "" }).lines)
        assertTrue("the word had to be divided", setter.Stack(listOf(para), 200f, { "" }).tears)
        assertFalse(setter.Stack(listOf(para.copy(runs = listOf(LayoutRun("Words that fit in", look)))), 80f, { "" }).tears)
    }

    // --- pictures of Windows -------------------------------------------------------------------------

    private fun bytes(size: Int, write: ByteBuffer.() -> Unit): ByteArray = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(write).array()

    /** A record of a Windows metafile: its words behind size and function. */
    private fun old(function: Int, vararg words: Int) = bytes(6 + words.size * 2) { putInt(3 + words.size); putShort(function.toShort()); words.forEach { putShort(it.toShort()) } }

    private fun windows(vararg records: ByteArray): ByteArray {
        val placed = bytes(22) { putInt(0x9AC6CDD7.toInt()); putShort(0); putShort(0); putShort(0); putShort(1440); putShort(720); putShort(1440); putInt(0); putShort(0) }
        val body = records.fold(ByteArray(0)) { a, r -> a + r } + old(0)
        return placed + bytes(18) { putShort(1); putShort(9); putShort(0x300); putInt(9 + body.size / 2); putShort(4); putInt(100); putShort(0) } + body
    }

    @Test
    fun windowsMetafilesArePlayed() {
        val red = old(0x02FC, 0, 0x00FF, 0x0000, 0)
        val pen = old(0x02FA, 5, 0, 0, 0, 0)
        val wmf = windows(
            old(0x020B, 0, 0), old(0x020C, 720, 1440), red, pen, old(0x012D, 0), old(0x012D, 1),
            // Bottom, right, top, left.
            old(0x041B, 720, 720, 0, 0),
            // A triangle in blue.
            old(0x02FC, 0, 0x0000, 0x00FF, 0), old(0x012D, 2), old(0x0324, 3, 720, 0, 1440, 0, 1440, 720),
        )
        assertTrue(Metafile.isOne(wmf))
        assertEquals(72f to 36f, Metafile.size(wmf))
        val b = Metafile.draw(wmf, 144)!!
        assertEquals(144 to 72, b.width to b.height)
        assertColor("the rectangle", 0xFF0000, b.getPixel(30, 30))
        assertColor("the triangle", 0x0000FF, b.getPixel(130, 20))
        assertEquals("nothing where nothing was drawn", 0, Color.alpha(b.getPixel(80, 65)))
        assertTrue("shown where other pictures are", Pictures.decode(wmf, 100) != null)
        // Cut off in the middle: what was drawn until there is shown, nothing breaks.
        for (n in 0 until wmf.size step 7) Metafile.draw(wmf.copyOf(n), 60)
        assertNull(Metafile.draw(byteArrayOf(1, 2, 3), 60))
    }

    private fun record(type: Int, vararg values: Int) = bytes(8 + values.size * 4) { putInt(type); putInt(8 + values.size * 4); values.forEach { putInt(it) } }

    @Test
    fun enhancedMetafilesArePlayed() {
        val body = listOf(
            record(9, 100, 50), record(11, 100, 50), record(17, 8),
            // A green brush and no pen.
            record(39, 1, 0, 0x0000FF00, 0), record(37, 1), record(37, 0x80000008.toInt()),
            record(43, 0, 0, 50, 50),
            // Moved to the right by the world's transform, with a red one.
            record(39, 2, 0, 0x000000FF, 0), record(37, 2),
            record(35, 1f.toRawBits(), 0, 0, 1f.toRawBits(), 50f.toRawBits(), 0),
            record(42, 0, 0, 50, 50), record(14, 0, 16, 20),
        ).fold(ByteArray(0)) { a, r -> a + r }
        val emf = enhanced(body)
        assertTrue(Metafile.isOne(emf))
        val b = Metafile.draw(emf, 200)!!
        assertEquals(2f, b.width.toFloat() / b.height, 0.05f)
        assertColor("the square", 0x00FF00, b.getPixel(20, 10))
        assertColor("the round beside it", 0xFF0000, b.getPixel(150, 50))
        assertEquals("its corner stays free", 0, Color.alpha(b.getPixel(197, 3)))
        for (n in 0 until emf.size step 5) Metafile.draw(emf.copyOf(n), 60)
    }

    /** The head of a picture of 100 x 50 dots, on a screen with 4 dots to the millimetre. */
    private fun enhanced(body: ByteArray) = bytes(108) {
        putInt(1); putInt(108); putInt(0); putInt(0); putInt(99); putInt(49)
        putInt(0); putInt(0); putInt(2500); putInt(1250); putInt(0x464D4520); putInt(0x10000); putInt(108 + body.size); putInt(13); putShort(3); putShort(0)
        putInt(0); putInt(0); putInt(0); putInt(1280); putInt(1024); putInt(320); putInt(256)
    } + body

    /** Two dots beside each other over half of the picture, brought together with what is there as [how] says. */
    private fun dots(how: Int, left: Int, right: Int, x: Int = 0) = bytes(80 + 40 + 8) {
        for (v in intArrayOf(81, 128, 0, 0, 0, 0, x, 0, 0, 0, 2, 1, 80, 40, 120, 8, 0, how, 50, 50, 40, 2, 1)) putInt(v)
        putShort(1); putShort(24); repeat(6) { putInt(0) }
        for (c in intArrayOf(left, right)) { put(c.toByte()); put((c shr 8).toByte()); put((c shr 16).toByte()) }
    }

    @Test
    fun picturesInMetafilesHaveTheirHoles() {
        val (and, or) = 0x008800C6 to 0x00EE0086
        val white = 0xFFFFFF
        val body = listOf(
            // First the hole for it in the ground, then the picture with black around it.
            dots(and, 0, white), dots(or, 0xFF0000, 0),
            // First white where it will be, then the picture with white around it.
            dots(or, white, 0, x = 50), dots(and, 0x0000FF, white, x = 50),
            record(14, 0, 16, 20),
        ).fold(ByteArray(0)) { a, r -> a + r }
        val b = Metafile.draw(enhanced(body), 200)!!
        assertColor("the first", 0xFF0000, b.getPixel(10, 50))
        assertColor("the second", 0x0000FF, b.getPixel(110, 50))
        assertEquals("nothing beside them", listOf(0, 0), listOf(90, 190).map { Color.alpha(b.getPixel(it, 50)) })
        val alone = Metafile.draw(enhanced(dots(or, 0x00FF00, 0) + record(14, 0, 16, 20)), 200)!!
        assertColor("light without a second part is light", 0x00FF00, alone.getPixel(10, 50))
        assertEquals("and black is none", 0, Color.alpha(alone.getPixel(90, 50)))
    }

    // --- the show -------------------------------------------------------------------------------------

    @Test
    fun theShowLeavesOutHiddenSlidesAndEndsAfterTheLast() {
        fun slide(name: String, hidden: Boolean = false) = Slide(listOf(SlideShape.TextBox(frame(0, 0, 200, 50), listOf(words(name)), shapeId = name)), null, "", hidden = hidden)
        val pres = Presentation(200 * point, 100 * point, listOf(slide("one"), slide("two", hidden = true), slide("three")))
        val left = ArrayList<Int>()
        rule.setContent { PresentMode(SlideImages(), pres, 0, onExit = { left += it }) }
        rule.onNodeWithTag("slide_show").assertIsDisplayed().performTouchInput { click(centerRight.copy(x = width * 0.9f)) }
        rule.waitForIdle()
        assertTrue(left.isEmpty())
        rule.onNodeWithTag("slide_show").performTouchInput { click(centerRight.copy(x = width * 0.9f)) }
        rule.waitForIdle()
        assertEquals("ends on the last one, not on the hidden one", listOf(2), left)
    }
}
