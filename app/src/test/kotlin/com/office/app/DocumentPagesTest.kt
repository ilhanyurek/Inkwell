package com.office.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.export.DocumentPages
import com.office.app.export.PdfExporter
import com.office.core.docx.CellPadding
import com.office.core.docx.DocxFormatting
import com.office.core.docx.LayoutCell
import com.office.core.docx.LayoutItem
import com.office.core.docx.LayoutRow
import com.office.core.docx.LayoutRun
import com.office.core.docx.LayoutSection
import com.office.core.docx.PageFrame
import com.office.core.docx.PageSetup
import com.office.core.docx.PaperDocument
import com.office.core.docx.PicturePlace
import com.office.core.docx.TableLayout
import com.office.core.drawing.Fill
import com.office.core.drawing.ShapeLook
import com.office.core.odf.OfficeReaders
import com.office.core.pptx.Frame
import com.office.core.pptx.SlideShape
import com.office.core.pptx.TextPlace
import com.office.core.text.Alignment
import com.office.core.text.BorderLine
import com.office.core.text.ParaBorder
import com.office.core.text.ParaBorders
import com.office.core.text.ParaLook
import com.office.core.text.PlainTextCodec
import com.office.core.text.RunLook
import com.office.core.zip.ZipPackage
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Documents are laid out on pages like Word does it: what goes where, and what may not be torn apart. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class DocumentPagesTest {
    private val black = RunLook(sizePt = 12f, color = 0xFF000000L)

    /** A drawn page, one pixel for every point. */
    private class Sheet(val bitmap: Bitmap) {
        fun has(x: Int, y: Int, color: Int): Boolean {
            val p = bitmap.getPixel(x, y)
            return abs(Color.red(p) - Color.red(color)) + abs(Color.green(p) - Color.green(color)) + abs(Color.blue(p) - Color.blue(color)) < 60
        }

        /** Rows between [x1] and [x2] on which something is drawn. */
        fun rows(x1: Int = 0, x2: Int = bitmap.width): List<Int> = (0 until bitmap.height).filter { y -> (x1 until x2).any { bitmap.getPixel(it, y) != Color.WHITE } }
        fun columns(y1: Int, y2: Int): List<Int> = (0 until bitmap.width).filter { x -> (y1 until y2).any { bitmap.getPixel(x, it) != Color.WHITE } }
    }

    private fun draw(pages: DocumentPages): List<Sheet> {
        val out = ArrayList<Sheet>()
        pages.draw { w, h, draw ->
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(b).also { it.drawColor(Color.WHITE); draw(it) }
            out += Sheet(b)
        }
        return out
    }

    private fun pages(items: List<LayoutItem>, setup: PageSetup = PageSetup(300f, 400f, 50f, 50f, 50f, 50f), notes: Map<Int, List<LayoutItem>> = emptyMap()) =
        draw(DocumentPages(PaperDocument(listOf(LayoutSection(setup, items)), notes), DocxFormatting.ofNewDocument()::spaceBetween))

    private fun para(text: String, look: ParaLook = ParaLook(lineExactPt = 20f), run: RunLook = black, alignment: Alignment = Alignment.START) =
        LayoutItem.Para(listOf(LayoutRun(text, run)), alignment, look = look)

    private fun lines(n: Int, look: ParaLook = ParaLook(lineExactPt = 20f)) = para((1..n).joinToString("\u2028") { "Line $it" }, look)

    /** A paragraph with a coloured background, which is easy to find. */
    private fun bar(color: Long, look: ParaLook = ParaLook(), lines: Int = 1) = lines(lines, look.copy(lineExactPt = 20f, fill = color))

    private val red = 0xFFFF0000L
    private val green = 0xFF00AA00L
    private val blue = 0xFF0000FFL

    @Test fun linesFillThePageAndGoOnOnTheNext() {
        // 300 points of text, 20 for a line: 15 lines on a page.
        val made = pages(listOf(lines(40, ParaLook(lineExactPt = 20f, widowControl = false))))
        assertEquals(3, made.size)
        val rows = made[0].rows()
        assertTrue("inside of the margins: ${rows.first()}..${rows.last()}", rows.first() >= 50 && rows.last() <= 350)
        assertTrue("to the bottom", rows.last() > 330)
        assertTrue("half of the last page is empty: ${made[2].rows().last()}", made[2].rows().last() < 260)
    }

    @Test fun noLineStaysAlone() {
        // 14 lines, then 3: only one line would fit, so the paragraph goes to the next page as a whole.
        val three = pages(listOf(lines(14), bar(red, lines = 3)))
        assertEquals(2, three.size)
        assertTrue("nothing red on the first page", (50 until 350).none { three[0].has(60, it, red.toInt()) })
        assertTrue(three[1].has(240, 55, red.toInt()) && three[1].has(240, 105, red.toInt()))
        // 13 lines, then 3: two would fit and one be alone on the next page, so again all of them move.
        val two = pages(listOf(lines(12), bar(red, lines = 4)))
        assertEquals(2, two.size)
        assertTrue("two lines here", two[0].has(240, 300, red.toInt()) && two[0].has(240, 325, red.toInt()))
        assertTrue("the third fits, but the fourth would be alone", !two[0].has(240, 345, red.toInt()))
        assertTrue("two lines there", two[1].has(240, 85, red.toInt()) && !two[1].has(240, 95, red.toInt()))
    }

    @Test fun aHeadingGoesWithItsText() {
        val made = pages(listOf(lines(14), bar(red, ParaLook(keepNext = true)), bar(blue)))
        assertEquals(2, made.size)
        assertTrue("the heading is not left behind", !made[0].has(240, 340, red.toInt()))
        assertTrue(made[1].has(240, 60, red.toInt()) && made[1].has(240, 80, blue.toInt()))
    }

    @Test fun spaceAtTheTopOnlyAfterABreakThatWasWanted() {
        val spaced = ParaLook(spaceBefore = 30f)
        val natural = pages(listOf(lines(15), bar(red, spaced)))
        assertTrue("dropped", natural[1].has(240, 52, red.toInt()))
        val wanted = pages(listOf(lines(3), LayoutItem.PageBreak, bar(red, spaced)))
        assertTrue("kept", !wanted[1].has(240, 70, red.toInt()) && wanted[1].has(240, 90, red.toInt()))
        assertEquals("a break at the end makes no empty page twice", 1, pages(listOf(lines(3), LayoutItem.PageBreak)).size)
    }

    @Test fun indentsAlignmentAndBordersAreWhereTheyShouldBe() {
        val made = pages(
            listOf(
                para("Right", alignment = Alignment.END),
                para("In", ParaLook(lineExactPt = 20f, indentLeft = 60f, firstLine = 20f)),
                bar(green, ParaLook(indentLeft = 40f, indentRight = 30f)),
            ),
        ).single()
        assertTrue("ends at the margin", made.columns(50, 70).last() in 240..250)
        assertTrue("begins behind the indent: ${made.columns(70, 90).first()}", made.columns(70, 90).first() in 128..136)
        val box = made.columns(92, 108)
        assertEquals(90, box.first())
        assertTrue("${box.last()}", box.last() in 218..220)
    }

    private fun cell(col: Int, fill: Long? = null, rowSpan: Int = 1, vararg items: LayoutItem): LayoutCell {
        val line = BorderLine(1f, 0xFF000000L)
        return LayoutCell(col, 1, rowSpan, fill, line, line, line, line, 0, items.toList())
    }

    @Test fun tablesShowTheirHeadAgainAndDivideBetweenLines() {
        val rows = listOf(LayoutRow(20f, true, listOf(cell(0, red), cell(1, red)), header = true)) +
            (1..20).map { LayoutRow(null, false, listOf(cell(0, null, 1, lines(1)), cell(1, null, 1, lines(1)))) }
        val made = pages(listOf(LayoutItem.Table(TableLayout(listOf(100f, 100f), rows, Alignment.START, 5f))))
        assertEquals(2, made.size)
        assertTrue(made[0].has(240, 60, red.toInt()))
        assertTrue("the head is on the second page too", made[1].has(240, 60, red.toInt()))
        assertTrue("and only once", !made[1].has(240, 78, red.toInt()))

        // One row that is taller than a page is divided between its lines.
        val tall = pages(listOf(LayoutItem.Table(TableLayout(listOf(200f), listOf(LayoutRow(null, false, listOf(cell(0, null, 1, lines(28))))), Alignment.START, 5f))))
        assertEquals(2, tall.size)
        assertTrue(tall.all { it.rows().last() <= 352 })
        // One that is not to be divided goes to the next page when it fits there.
        val whole = pages(listOf(lines(8), LayoutItem.Table(TableLayout(listOf(200f), listOf(LayoutRow(200f, false, listOf(cell(0, green)), whole = true)), Alignment.START, 5f))))
        assertEquals(2, whole.size)
        assertTrue(!whole[0].has(150, 300, green.toInt()) && whole[1].has(150, 100, green.toInt()))
    }

    @Test fun wideTablesStayOnThePaper() {
        val t = TableLayout(listOf(400f, 400f), listOf(LayoutRow(20f, true, listOf(cell(0, red), cell(1, blue)))), Alignment.START, 5f)
        val made = pages(listOf(LayoutItem.Table(t))).single()
        val columns = made.columns(50, 70)
        assertTrue("${columns.last()}", columns.last() < 300)
        assertTrue("both columns are there", made.has(columns.last() - 5, 60, blue.toInt()) && made.has(columns.first() + 5, 60, red.toInt()))
    }

    @Test fun mergedCellsAreAsHighAsTheirRows() {
        val rows = listOf(
            LayoutRow(30f, true, listOf(cell(0, green, 2), cell(1))),
            LayoutRow(30f, true, listOf(cell(0, null, 0), cell(1))),
        )
        val made = pages(listOf(LayoutItem.Table(TableLayout(listOf(100f, 100f), rows, Alignment.START, 5f)))).single()
        assertTrue(made.has(100, 60, green.toInt()) && made.has(100, 80, green.toInt()) && made.has(100, 105, green.toInt()))
    }

    @Test fun footnotesStandAtTheBottomOfThePageOfTheirNumber() {
        val note = bar(blue)
        val text = LayoutItem.Para(listOf(LayoutRun("Text", black), LayoutRun("1", black, note = 7)), Alignment.START, look = ParaLook(lineExactPt = 20f))
        val made = pages(listOf(text) + List(30) { lines(1) }, notes = mapOf(7 to listOf(note)))
        assertTrue("at the bottom", made[0].has(240, 340, blue.toInt()))
        assertTrue("not on the next page", (50 until 350).none { made[1].has(240, it, blue.toInt()) })
        val gap = made[0].rows(200, 250)
        assertTrue("the text ends above it: $gap", gap.none { it in 312..328 })
        assertEquals(3, made.size)
    }

    private val square = ByteArrayOutputStream().also { out ->
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).also { it.eraseColor(green.toInt()) }.compress(Bitmap.CompressFormat.PNG, 100, out)
    }.toByteArray()

    private fun picture(place: PicturePlace?, w: Float = 80f, h: Float = 60f) = LayoutItem.Picture(square, w, h, Alignment.START, place = place)

    @Test fun textGoesAroundAPicture() {
        val long = para("word ".repeat(60).trim(), ParaLook(lineExactPt = 20f))
        val place = PicturePlace(PicturePlace.From.MARGIN, 0f, Alignment.END, PicturePlace.From.TEXT, 0f, null, PicturePlace.Wrap.SIDES, false)
        val made = pages(listOf(picture(place), long)).single()
        assertTrue("the picture is at the right", made.has(210, 80, green.toInt()) && made.has(245, 52, green.toInt()))
        assertTrue("the first lines end before it", (60 until 105).all { y -> (163 until 169).all { made.bitmap.getPixel(it, y) == Color.WHITE } })
        assertTrue("the lines below use the whole width", made.columns(130, 150).last() > 215)

        val below = pages(listOf(picture(place.copy(wrap = PicturePlace.Wrap.LINES)), bar(red))).single()
        assertTrue("text only below it", !below.has(60, 100, red.toInt()) && below.has(60, 120, red.toInt()))
    }

    @Test fun textGoesAlongBothSides() {
        val place = PicturePlace(PicturePlace.From.PAGE, 180f, null, PicturePlace.From.TEXT, 0f, null, PicturePlace.Wrap.SIDES, false, left = 0f, right = 0f)
        val wide = PageSetup(440f, 400f, 50f, 50f, 50f, 50f)
        val words = para("word ".repeat(70).trim(), ParaLook(lineExactPt = 20f))
        fun drawn(p: PicturePlace) = pages(listOf(picture(p), words), wide).single()
        fun written(s: Sheet, from: Int, to: Int, y: Int = 50) = (y until y + 20).any { r -> (from until to).any { s.has(it, r, Color.BLACK) } }
        val both = drawn(place)
        assertTrue("text on both sides of the first line", written(both, 50, 178) && written(both, 262, 390))
        assertTrue("nothing over the picture", !written(both, 181, 259) && both.has(220, 80, green.toInt()))
        val lines = { s: Sheet -> s.rows(50, 170).last() }
        assertTrue("less room, more lines", lines(both) < lines(drawn(place.copy(side = PicturePlace.Side.RIGHT))))
        drawn(place.copy(side = PicturePlace.Side.LEFT)).let { assertTrue(written(it, 50, 178) && !written(it, 262, 390)) }
        drawn(place.copy(side = PicturePlace.Side.LARGEST, x = 170f)).let { assertTrue(!written(it, 50, 168) && written(it, 252, 390)) }
        // A triangle that stands on its tip leaves more room further down.
        val tip = pages(listOf(box(place.copy(x = 50f, edge = listOf(0f to 0f, 1f to 0f, 0f to 1f)), 80f, 60f, null), words), wide).single()
        val starts = (0..2).map { l -> tip.columns(52 + 20 * l, 68 + 20 * l).first() }
        for ((l, x) in listOf(130, 103, 77).withIndex()) assertTrue("$starts", starts[l] in x - 1..x + 2)
    }

    private fun placed(place: PicturePlace, rows: Int, high: Float, fill: Long = red, columns: List<Float> = listOf(80f)) =
        LayoutItem.Table(TableLayout(columns, List(rows) { LayoutRow(high, true, columns.indices.map { cell(it, fill) }) }, Alignment.START, 0f), place)

    @Test fun tablesStandBesideTheText() {
        val words = para("word ".repeat(40).trim(), ParaLook(lineExactPt = 20f))
        val beside = pages(listOf(lines(2, ParaLook(lineExactPt = 20f)), placed(at(0f, 10f, PicturePlace.Wrap.SIDES, from = PicturePlace.From.TEXT), 2, 25f), words)).single()
        assertTrue("ten points below the place of its paragraph", !beside.has(60, 97, red.toInt()) && beside.has(60, 104, red.toInt()) && beside.has(60, 145, red.toInt()) && !beside.has(60, 153, red.toInt()))
        assertTrue("the text is at its right", beside.columns(125, 140).let { c -> c.any { it in 131..140 } && c.last() > 215 })
        // One at a place of the page, and one that would begin above it.
        val page = pages(listOf(placed(at(150f, 300f, PicturePlace.Wrap.SIDES), 1, 40f), placed(at(20f, -30f, PicturePlace.Wrap.SIDES).copy(onPaper = true), 1, 30f, blue), para("x"))).single()
        assertTrue(page.has(160, 305, red.toInt()) && page.has(220, 335, red.toInt()) && page.has(30, 3, blue.toInt()) && page.has(30, 27, blue.toInt()))
    }

    @Test fun aLongTableAtItsPlaceIsDivided() {
        // Four of the ten rows fit on the first page below the line, six on the second one.
        val look = ParaLook(lineExactPt = 20f)
        val long = placed(at(0f, 0f, PicturePlace.Wrap.SIDES, from = PicturePlace.From.TEXT), 10, 50f)
        fun rows(s: Sheet) = (0 until 400).count { s.has(100, it, red.toInt()) } / 48
        fun text(s: Sheet) = (50 until 350).any { y -> (131 until 250).any { x -> s.has(x, y, Color.BLACK) } }
        val content = listOf(lines(4, look), long, para("word ".repeat(60).trim(), look))
        val made = pages(content)
        assertEquals(listOf(4, 6), made.map(::rows))
        assertTrue("the text goes on beside its end", !text(made[0]) && text(made[1]))
        val both = draw(DocumentPages(PaperDocument(listOf(LayoutSection(PageSetup(300f, 400f, 50f, 50f, 50f, 50f), content)), emptyMap(), besideParts = true), DocxFormatting.ofNewDocument()::spaceBetween))
        assertEquals(listOf(4, 6), both.map(::rows))
        assertTrue("or beside all of it", text(both[0]) && text(both[1]))
        assertTrue("nothing under the table", both.all { s -> (50 until 350).none { y -> s.has(100, y, Color.BLACK) && s.has(100, y + 1, Color.BLACK) && s.has(100, y + 2, Color.BLACK) } })
        // Nothing comes behind it: the rest of it is there all the same.
        assertEquals(listOf(6, 6, 3), pages(listOf(placed(at(0f, 0f, PicturePlace.Wrap.SIDES, from = PicturePlace.From.TEXT), 15, 50f))).map(::rows))
    }

    @Test fun framesAreAsWideAsTheirText() {
        fun frame(vararg inside: LayoutItem) = LayoutItem.Picture(
            null, 0f, 0f, Alignment.START, place = PicturePlace(PicturePlace.From.MARGIN, 0f, Alignment.END, PicturePlace.From.TEXT, 0f, null, PicturePlace.Wrap.SIDES, left = 0f, right = 0f),
            shapes = listOf(SlideShape.Words(Frame(0, 0, 0, 0), ShapeLook.NONE, TextPlace(0f, 0f, 0f, 0f, fitted = true), inside.toList())),
        )
        val words = para("word ".repeat(30).trim(), ParaLook(lineExactPt = 20f))
        val made = pages(listOf(frame(para("MMMM", ParaLook(lineExactPt = 20f))), words)).single()
        val free = (50 until 250).filter { x -> (52 until 68).all { made.bitmap.getPixel(x, it) == Color.WHITE } }
        assertTrue("a gap in front of it, not a wide one", free.zipWithNext().any { (a, b) -> b == a + 1 } && made.columns(50, 70).last() in 240..250)
        val plain = pages(listOf(words)).single()
        val empty = pages(listOf(frame(para("")), words)).single()
        assertEquals("nothing goes around an empty one", plain.columns(50, 70), empty.columns(50, 70))
    }

    @Test fun linesWithABreakAreJustified() {
        fun ends(full: Boolean) = pages(listOf(para("one two three\u2028four five", ParaLook(lineExactPt = 20f, fullBreaks = full), alignment = Alignment.JUSTIFY))).single().let { s -> (0..1).map { s.columns(50 + 20 * it, 70 + 20 * it).last() } }
        val plain = ends(false)
        val full = ends(true)
        assertTrue("$plain $full", plain[0] < 150 && full[0] in 244..250)
        assertEquals("not the last one", plain[1], full[1])
    }

    @Test fun rowsOfAFixedHeightDoNotGrow() {
        fun row(first: LayoutCell, h: Float, exact: Boolean) = LayoutRow(h, exact, listOf(first, cell(1, blue)))
        val tall = cell(0, null, 2, lines(8, ParaLook(lineExactPt = 10f)))
        fun height(lastFixed: Boolean) = pages(listOf(LayoutItem.Table(TableLayout(listOf(100f, 100f), listOf(row(tall, 20f, false), row(cell(0, null, 0), 20f, lastFixed)), Alignment.START, 0f))))
            .single().let { s -> (0 until 400).count { s.has(200, it, blue.toInt()) } }
        assertTrue("the row above grows", height(true) in 74..84)
        val fixed = pages(listOf(LayoutItem.Table(TableLayout(listOf(100f, 100f), listOf(row(tall, 20f, true), row(cell(0, null, 0), 20f, true)), Alignment.START, 0f)))).single()
        assertTrue("both are fixed", (0 until 400).count { fixed.has(200, it, blue.toInt()) } in 34..40)
    }

    private fun box(place: PicturePlace?, w: Float, h: Float, fill: Long?, vararg items: LayoutItem, room: TextPlace = TextPlace(5f, 5f, 5f, 5f)) = LayoutItem.Picture(
        null, w, h, Alignment.START, place = place,
        shapes = listOf(SlideShape.Words(Frame(0, 0, (w * 12700).toLong(), (h * 12700).toLong()), ShapeLook(fill = fill?.let { Fill.Solid(it) }), room, items.toList())),
    )

    private fun at(x: Float, y: Float, wrap: PicturePlace.Wrap = PicturePlace.Wrap.NONE, behind: Boolean = false, order: Long = 0, from: PicturePlace.From = PicturePlace.From.PAGE) =
        PicturePlace(from, x, null, from, y, null, wrap, behind, order, 0f, 0f, 0f, 0f)

    @Test fun boxesLieAboveOrBelowTheTextInTheirOrder() {
        val under = box(at(50f, 50f, behind = true), 200f, 20f, green)
        val made = pages(listOf(box(at(150f, 50f, order = 2), 40f, 40f, blue), box(at(130f, 50f, order = 1), 40f, 40f, red), under, para("MMMMMMMM"))).single()
        assertTrue("the one with the higher number is on top", made.has(160, 85, blue.toInt()) && made.has(140, 85, red.toInt()))
        assertTrue("letters above the one behind the text", (50 until 70).any { y -> (50 until 125).any { x -> made.has(x, y, Color.BLACK) } } && made.has(240, 60, green.toInt()))
        val drawn = pages(listOf(box(at(100f, 200f), 100f, 60f, null, bar(red)), para("x"))).single()
        assertTrue("what is written in it, inside of its edges", drawn.has(190, 215, red.toInt()) && !drawn.has(198, 215, red.toInt()) && !drawn.has(190, 202, red.toInt()))
    }

    @Test fun textAlsoGoesAroundWhatBelongsToALaterParagraph() {
        // The second paragraph has a band across the top of the page: the first one has to begin below it.
        val band = box(at(50f, 50f, PicturePlace.Wrap.LINES), 200f, 40f, blue)
        val made = pages(listOf(bar(red), band, bar(green))).single()
        assertTrue("the band", made.has(200, 70, blue.toInt()))
        assertTrue("the first paragraph below it", made.has(200, 100, red.toInt()) && !made.has(200, 60, red.toInt()))
        assertTrue("then the second", made.has(200, 120, green.toInt()))
        // One in the middle of a paragraph divides its lines.
        val middle = pages(listOf(box(at(50f, 90f, PicturePlace.Wrap.LINES), 200f, 40f, blue), bar(red, lines = 4))).single()
        assertTrue("two lines above, two below", middle.has(200, 75, red.toInt()) && middle.has(200, 110, blue.toInt()) && middle.has(200, 160, red.toInt()) && !middle.has(200, 175, red.toInt()))
    }

    @Test fun aBoxGrowsWithItsTextAndCutsWhatDoesNotFit() {
        val grows = pages(listOf(box(at(50f, 100f), 100f, 20f, blue, lines(4), room = TextPlace(0f, 0f, 0f, 0f, fitted = true)), para("x"))).single()
        assertTrue("80 points for four lines", grows.has(145, 175, blue.toInt()) && !grows.has(145, 185, blue.toInt()))
        val shrinks = pages(listOf(box(at(50f, 100f), 100f, 150f, blue, lines(2), room = TextPlace(0f, 0f, 0f, 0f, fitted = true)), para("x"))).single()
        assertTrue("and 40 for two, whatever it says itself", shrinks.has(145, 135, blue.toInt()) && !shrinks.has(145, 145, blue.toInt()))
        val cut = pages(listOf(box(at(50f, 100f), 100f, 50f, null, bar(red, lines = 5), room = TextPlace(0f, 0f, 0f, 0f)), para("x"))).single()
        assertTrue("whole lines only", cut.has(145, 130, red.toInt()) && !cut.has(145, 158, red.toInt()))
    }

    @Test fun aBoxCanBeAShareOfThePage() {
        val half = box(at(0f, 0f).copy(wide = PicturePlace.Share(PicturePlace.From.PAGE, 0.5f), high = PicturePlace.Share(PicturePlace.From.MARGIN, 1f)), 10f, 10f, red)
        val made = pages(listOf(half, para("x"))).single()
        assertTrue(made.has(145, 295, red.toInt()) && !made.has(155, 100, red.toInt()) && !made.has(100, 305, red.toInt()))
    }

    @Test fun aPictureInTheLineMakesRoomForItself() {
        val p = LayoutItem.Para(listOf(LayoutRun("a", black), LayoutRun("\uFFFC", black, picture = picture(null))), Alignment.START, look = ParaLook(lineExactPt = 20f))
        val made = pages(listOf(p, bar(red))).single()
        assertTrue(made.has(90, 100, green.toInt()))
        assertTrue("the next paragraph is below it", !made.has(60, 105, red.toInt()) && made.has(60, 130, red.toInt()))
        // One that is wider than the page gets smaller.
        val wide = pages(listOf(LayoutItem.Para(listOf(LayoutRun("\uFFFC", black, picture = picture(null, 800f, 400f))), Alignment.START))).single()
        assertTrue("${wide.columns(60, 100).last()}", wide.columns(60, 100).last() in 245..251)
    }

    @Test fun columnsAreFilledOneAfterTheOther() {
        val made = pages(listOf(lines(15), bar(red)), PageSetup(300f, 400f, 50f, 50f, 50f, 50f, columns = 2, columnGap = 20f)).single()
        assertTrue("at the top of the second column", made.has(240, 60, red.toInt()) && !made.has(140, 60, red.toInt()))
    }

    @Test fun aColouredPageHasLettersThatCanBeRead() {
        val navy = 0xFF002060L
        val auto = RunLook(sizePt = 30f, bold = true)
        val dark = pages(listOf(para("MMMM", run = auto)), PageSetup(300f, 400f, 50f, 50f, 50f, 50f, fill = navy)).single()
        assertTrue("to the edge", dark.has(2, 2, navy.toInt()) && dark.has(298, 398, navy.toInt()))
        assertTrue("white letters", (50 until 80).any { y -> (50 until 150).any { x -> dark.has(x, y, Color.WHITE) } })
        // The ground of the paragraph counts more than that of the page.
        val light = pages(listOf(para("MMMM", ParaLook(lineExactPt = 30f, fill = 0xFFFFFFFFL), auto)), PageSetup(300f, 400f, 50f, 50f, 50f, 50f, fill = navy)).single()
        assertTrue("black letters", (50 until 80).any { y -> (50 until 150).any { x -> light.has(x, y, Color.BLACK) } })
    }

    @Test fun linesAroundThePage() {
        val line = ParaBorder(BorderLine(6f, red), 20f)
        fun frame(fromPaper: Boolean, pages: String? = null) = PageFrame(ParaBorders(line, line, line, line), fromPaper, roundHeader = true, roundFooter = true, behind = false, pages = pages)
        val text = List(20) { lines(1) }
        val paper = pages(text, PageSetup(300f, 400f, 50f, 50f, 50f, 50f, frame = frame(true)))
        assertEquals(2, paper.size)
        for (p in paper) {
            assertTrue("20 points from the edge", p.has(23, 200, red.toInt()) && p.has(277, 200, red.toInt()) && p.has(150, 23, red.toInt()) && p.has(150, 377, red.toInt()))
            assertTrue("closed corners", p.has(21, 21, red.toInt()) && p.has(278, 378, red.toInt()))
            assertTrue("nothing outside or inside", !p.has(17, 200, red.toInt()) && !p.has(30, 200, red.toInt()))
        }
        val around = pages(text, PageSetup(300f, 400f, 50f, 50f, 50f, 50f, frame = frame(false, "firstPage")))
        assertTrue("20 points from the text", around[0].has(27, 200, red.toInt()) && around[0].has(150, 27, red.toInt()) && !around[0].has(33, 200, red.toInt()))
        assertTrue("only on the first page", !around[1].has(27, 200, red.toInt()))
    }

    @Test fun textStandsInTheMiddleOrAtTheBottomOfItsPage() {
        fun top(vAlign: Int) = pages(listOf(bar(red)), PageSetup(300f, 400f, 50f, 50f, 50f, 50f, vAlign = vAlign)).single().rows(200, 250).first()
        assertEquals(50, top(0))
        assertEquals(190, top(1))
        assertEquals(330, top(2))
    }

    @Test fun linesKeepToTheRowsOfThePage() {
        // 12 points of text take one row of 18, or two of 10; the space between the lines counts in rows.
        fun next(look: ParaLook) = pages(listOf(para("a", look), bar(red))).single().rows(200, 250).first() - 50
        assertEquals(18, next(ParaLook(gridPt = 18f)))
        assertEquals(20, next(ParaLook(gridPt = 10f)))
        assertEquals(27, next(ParaLook(gridPt = 18f, lineMultiple = 1.5f)))
        assertEquals("an exact height is that", 20, next(ParaLook(gridPt = 18f, lineExactPt = 20f)))
    }

    @Test fun thickLinesOfATablePushItsTextDown() {
        val thick = BorderLine(10f, red)
        val c = LayoutCell(0, 1, 1, null, thick, thick, thick, thick, 0, listOf(bar(green)), CellPadding(0f, 0f, 0f, 0f))
        val made = pages(listOf(LayoutItem.Table(TableLayout(listOf(200f), listOf(LayoutRow(null, false, listOf(c)), LayoutRow(null, false, listOf(c))), Alignment.START, 0f)), bar(blue))).single()
        val x = 200
        fun at(color: Long) = (0 until 400).filter { made.has(x, it, color.toInt()) }
        assertEquals("three lines", (50..59) + (80..89) + (110..119), at(red))
        assertEquals("the text between them", (60..79) + (90..109), at(green))
        assertEquals("what follows is below the last one", 120, at(blue).first())
    }

    @Test fun rowsThatBelongTogetherStayTogether() {
        fun row(color: Long, keep: Boolean) = LayoutRow(null, false, listOf(cell(0, null, 1, bar(color, ParaLook(keepNext = keep)))))
        fun table(vararg rows: LayoutRow) = LayoutItem.Table(TableLayout(listOf(200f), rows.toList(), Alignment.START, 5f))
        // Two of the three rows would fit.
        val made = pages(listOf(lines(12), table(row(red, false), row(green, true), row(blue, false))))
        assertEquals(2, made.size)
        assertTrue("the first stays", made[0].has(200, 300, red.toInt()))
        assertTrue("the second goes with the third", !made[0].has(200, 325, green.toInt()) && made[1].has(200, 60, green.toInt()) && made[1].has(200, 80, blue.toInt()))
        // A table whose rows all stay together goes to the page of the text below it.
        val below = pages(listOf(lines(12), table(row(red, true), row(green, true)), bar(blue)))
        assertTrue("all on the second page", !below[0].has(200, 300, red.toInt()) && below[1].has(200, 60, red.toInt()) && below[1].has(200, 105, blue.toInt()))
        // One that is too long for a page is divided all the same.
        assertEquals(2, pages(listOf(lines(3), table(*Array(20) { row(red, true) }))).size)
    }

    @Test fun doubleAndDottedLines() {
        fun line(b: BorderLine): Sheet {
            val c = LayoutCell(0, 1, 1, null, b, null, null, null, 0, emptyList())
            return pages(listOf(LayoutItem.Table(TableLayout(listOf(200f), listOf(LayoutRow(40f, true, listOf(c))), Alignment.START, 0f)))).single()
        }
        val two = line(BorderLine.named("double", 4f, red)!!)
        assertEquals("two lines with a gap between them", (50..53) + (58..61), two.rows(100, 101))
        val dots = line(BorderLine.named("dotted", 4f, red)!!).columns(51, 53).filter { it in 60 until 240 }
        assertTrue("gaps: ${dots.size}", dots.size in 80..130)
        assertEquals(null, BorderLine.named("nil", 4f, red))
    }

    @Test fun tabsGoOnInTheNextLine() {
        // The stops are at 36, 72 and so on; the line ends at 200.
        fun x(text: String) = pages(listOf(LayoutItem.Para(listOf(LayoutRun(text, black.copy(color = 0xFFFFFFFFL)), LayoutRun("\u2588", black.copy(color = red))), Alignment.START, look = ParaLook(lineExactPt = 20f)))).single()
            .let { s -> s.rows().first() to s.columns(s.rows().first(), s.rows().last()).first() - 50 }
        val (row, at) = x("\t\t\t")
        assertTrue("$row $at", row < 70 && at in 107..110)
        val (row2, at2) = x("\t\t\t\t\t\t\t")
        assertTrue("two stops into the second line: $row2 $at2", row2 >= 70 && at2 in 71..74)
    }

    @Test fun realFilesHaveAsManyPagesAsInWord() {
        val fixtures = File(System.getProperty("user.dir"), "../core/src/test/resources/fixtures")
        for ((name, count) in listOf("report.docx" to 2, "styled.docx" to 2, "form.docx" to 2, "logo-header.docx" to 1)) {
            val pkg = ZipPackage.read(File(fixtures, name).inputStream())
            assertEquals(name, count, draw(PdfExporter.documentPages(OfficeReaders.document(pkg), pkg, country = "TR")).size)
        }
        for (name in listOf("report.rtf", "report.odt", "report.doc")) {
            val bytes = File(fixtures, name).readBytes()
            val made = draw(PdfExporter.documentPages(OfficeReaders.document(bytes), if (name.endsWith("odt")) ZipPackage.read(bytes.inputStream()) else null, country = "TR"))
            assertTrue(name, made.size in 1..3 && made[0].rows().isNotEmpty())
        }
    }

    @Test fun textFilesHaveNumberedPages() {
        val doc = PlainTextCodec.read((1..200).joinToString("\n") { "Line $it" })
        val made = draw(PdfExporter.documentPages(doc, null, lines = true, country = "US"))
        assertEquals("letter paper", 612 to 792, made[0].bitmap.width to made[0].bitmap.height)
        assertTrue("several pages: ${made.size}", made.size in 4..6)
        assertTrue("a number at the bottom", made[0].rows(290, 322).last() > 750)
        assertEquals(1, draw(PdfExporter.documentPages(PlainTextCodec.read(""), null, lines = true)).size)
    }
}
