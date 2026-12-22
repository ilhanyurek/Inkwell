package com.office.app.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.ui.ink.EraserKind
import com.office.app.ui.ink.InkCanvasView
import com.office.app.ui.ink.InkClipboard
import com.office.app.ui.ink.InkDocument
import com.office.app.ui.ink.InkEditor
import com.office.app.ui.ink.InkPage
import com.office.app.ui.ink.InkPlace
import com.office.app.ui.ink.InkPrefs
import com.office.app.ui.ink.InkRender
import com.office.app.ui.ink.InkSettings
import com.office.app.ui.ink.InkTool
import com.office.app.ui.ink.PageSource
import com.office.app.ui.ink.PenStyle
import com.office.app.ui.ink.SPen
import com.office.app.ui.ink.ShapeChoice
import com.office.app.ui.pdf.PageColor
import com.office.core.ink.InkItem
import com.office.core.ink.Paper
import com.office.core.ink.PaperStyle
import com.office.core.ink.Pen
import com.office.core.ink.Stroke
import com.office.core.ink.TextItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** Writing with a pen while a hand rests on the screen, and everything else pen and fingers do to a page. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h700dp-xxhdpi")
class InkCanvasTest {

    private lateinit var settings: InkSettings
    private lateinit var doc: InkDocument
    private lateinit var editor: InkEditor
    private lateinit var view: InkCanvasView
    private lateinit var hands: Hands

    private val first get() = doc.items("a").orEmpty()
    private val second get() = doc.items("b").orEmpty()

    @Before
    fun open() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        settings = InkSettings(activity)
        doc = InkDocument(
            listOf(InkPage("a", 595f, 842f, Paper(PaperStyle.GRID)), InkPage("b", 595f, 842f, Paper(PaperStyle.BLANK))),
            load = { emptyList() }, background = { it.run() }, main = { it.run() },
        )
        editor = InkEditor(doc, settings)
        view = InkCanvasView(activity, editor, object : PageSource {}, worker = { it.run() })
        activity.setContentView(view, ViewGroup.LayoutParams(1080, 2000))
        shadowOf(Looper.getMainLooper()).idle()
        hands = Hands(view)
        assertEquals(1080, view.width)
        doc.items("a")
        doc.items("b")
    }

    private fun prefs(change: InkPrefs.() -> InkPrefs) = settings.update(change)
    private fun look(): Bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    private fun dark(b: Bitmap, x: Float, y: Float): Boolean {
        for (dx in -2..2) for (dy in -2..2) { val p = b.getPixel(x.toInt() + dx, y.toInt() + dy); if ((p shr 16 and 255) + (p shr 8 and 255) + (p and 255) < 240) return true }
        return false
    }

    // Pen and palm

    @Test
    fun aPenWritesAndFingersThenScroll() {
        hands.write(Hands.line(200f, 400f, 700f, 600f))
        assertEquals(1, first.size)
        assertTrue(settings.prefs.penSeen)
        hands.pause(800)
        val before = view.viewport
        hands.finger(Hands.line(500f, 1200f, 500f, 700f))
        assertEquals("a finger does not write any more", 1, first.size)
        assertTrue("it scrolls", view.viewport.y < before.y - 300)
    }

    @Test
    fun fingersWriteUntilAPenIsSeen() {
        hands.finger(Hands.line(200f, 400f, 700f, 600f))
        assertEquals(1, first.size)
        assertFalse(settings.prefs.penSeen)
        assertEquals(0f, view.viewport.y, 0.5f)
    }

    @Test
    fun fingersGoOnWritingWhenTheUserWantsThat() {
        prefs { copy(fingerDraws = true) }
        hands.write(Hands.line(200f, 400f, 700f, 600f))
        hands.pause(800)
        hands.finger(Hands.line(200f, 800f, 700f, 900f))
        assertEquals(2, first.size)
    }

    @Test
    fun aPalmThatIsThereFirstLeavesNothingBehind() {
        // Nobody knows yet that there is a pen, so the hand starts a line.
        hands.down(0, 800f, 1300f)
        repeat(12) { hands.pause(8); hands.move(Triple(0, 800f + it * 4, 1300f + it * 3)) }
        hands.cancel()
        hands.write(Hands.line(300f, 1000f, 500f, 1050f))
        assertEquals(1, first.size)
        assertEquals(300f, view.viewport.let { (first.single() as Stroke).x(0) * it.scale + it.x }, 6f)
    }

    @Test
    fun aPalmThatIsStillThereWhenThePenComesLeavesNothingBehind() {
        hands.down(0, 800f, 1300f)
        repeat(12) { hands.pause(8); hands.move(Triple(0, 800f + it * 4, 1300f + it * 3)) }
        hands.penDown(300f, 1000f)
        hands.move(Triple(0, 860f, 1350f))
        hands.penAlong(Hands.line(300f, 1000f, 500f, 1050f))
        hands.move(Triple(0, 870f, 1380f))
        hands.up(0)
        hands.penAlong(Hands.line(500f, 1050f, 560f, 1050f))
        hands.penUp(560f, 1050f)
        assertEquals(1, first.size)
        val s = first.single() as Stroke
        assertEquals(560f, s.x(s.size - 1) * view.viewport.scale + view.viewport.x, 8f)
        assertFalse(view.busy)
    }

    @Test
    fun aLineThePalmDrewJustBeforeThePenGoesAway() {
        hands.finger(Hands.line(800f, 1300f, 860f, 1330f, 6))
        assertEquals(1, first.size)
        hands.pause(200)
        hands.write(Hands.line(300f, 1000f, 500f, 1050f))
        assertEquals("only what the pen wrote", 1, first.size)
        assertEquals(300f, (first.single() as Stroke).x(0) * view.viewport.scale + view.viewport.x, 6f)
        editor.undo()
        assertEquals("the palm's line is not a step to go back to", 0, first.size)
        assertFalse(doc.canUndo)
    }

    @Test
    fun whatAFingerDrewLongAgoStays() {
        hands.finger(Hands.line(200f, 300f, 700f, 300f))
        hands.pause(3000)
        hands.write(Hands.line(300f, 1000f, 500f, 1050f))
        assertEquals(2, first.size)
    }

    @Test
    fun aHandOnTheScreenDoesNothingWhileThePenWritesAndJustAfter() {
        hands.write(Hands.line(200f, 400f, 700f, 450f))
        hands.pause(1000)
        val before = view.viewport
        hands.penDown(200f, 600f)
        hands.penAlong(Hands.line(200f, 600f, 400f, 620f))
        hands.down(0, 700f, 1200f, size = 200f)
        hands.pause(8)
        hands.down(1, 850f, 1300f, size = 120f)
        repeat(10) { hands.pause(8); hands.move(Triple(0, 700f, 1200f + it * 12), Triple(1, 850f, 1300f + it * 14)) }
        hands.penAlong(Hands.line(400f, 620f, 600f, 640f))
        hands.up(1)
        hands.penUp(600f, 640f)
        hands.pause(100)
        // The hand slides on after the pen has lifted, and comes down once more.
        repeat(20) { hands.pause(8); hands.move(Triple(0, 700f, 1320f + it * 12)) }
        hands.up(0)
        hands.finger(Hands.line(700f, 1200f, 700f, 900f, 8))
        assertEquals(before, view.viewport)
        assertEquals(2, first.size)
        // Then a finger scrolls again.
        hands.pause(700)
        hands.finger(Hands.line(700f, 1200f, 700f, 700f))
        assertTrue(view.viewport.y < before.y - 300)
    }

    @Test
    fun thePageJumpsBackWhenTheHandMovedItBeforeThePenCame() {
        hands.write(Hands.line(200f, 400f, 700f, 450f))
        hands.pause(1000)
        val before = view.viewport
        hands.down(0, 700f, 1300f)
        repeat(10) { hands.pause(8); hands.move(Triple(0, 700f, 1300f - it * 10)) }
        assertTrue(view.viewport.y < before.y - 20)
        hands.penDown(300f, 1000f)
        assertEquals(before, view.viewport)
        hands.penAlong(Hands.line(300f, 1000f, 500f, 1000f))
        hands.penUp(500f, 1000f)
        assertEquals(2, first.size)
        assertEquals(before, view.viewport)
    }

    @Test
    fun thePenNearTheScreenAlreadyStopsTheHand() {
        hands.hover(MotionEvent.ACTION_HOVER_ENTER, 300f, 900f)
        val before = view.viewport
        hands.finger(Hands.line(700f, 1200f, 700f, 700f))
        assertEquals(before, view.viewport)
        assertEquals(0, first.size)
        hands.hover(MotionEvent.ACTION_HOVER_EXIT, 300f, 900f)
        hands.pause(700)
        hands.finger(Hands.line(700f, 1200f, 700f, 700f))
        assertTrue(view.viewport.y < before.y - 300)
    }

    // A finger or a simple pen without electronics

    @Test
    fun aWideContactIsAPalmNotAFinger() {
        hands.finger(Hands.line(300f, 1300f, 500f, 1300f), size = 450f)
        assertEquals(0, first.size)
        assertEquals(0f, view.viewport.y, 0.5f)
        // The palm stays, the tip comes down after it.
        hands.down(0, 800f, 1500f, size = 450f)
        hands.pause(60)
        hands.down(1, 300f, 1000f)
        repeat(20) { hands.pause(8); hands.move(Triple(1, 300f + it * 12, 1000f)) }
        hands.up(1)
        hands.up(0)
        assertEquals(1, first.size)
        assertEquals(300f, (first.single() as Stroke).x(0) * view.viewport.scale + view.viewport.x, 6f)
    }

    @Test
    fun aPalmThatComesDownEdgeFirstLeavesNothingBehind() {
        hands.down(0, 800f, 1300f, size = 80f)
        repeat(4) { hands.pause(8); hands.move(Triple(0, 800f + it * 8, 1300f), size = 80f + it * 60f) }
        repeat(6) { hands.pause(8); hands.move(Triple(0, 830f + it * 8, 1300f), size = 460f) }
        hands.up(0)
        assertEquals(0, first.size)
        assertFalse(view.busy)
    }

    @Test
    fun aLateSecondTouchDoesNotDisturbTheLine() {
        val before = view.viewport
        hands.down(0, 200f, 500f)
        repeat(40) { hands.pause(8); hands.move(Triple(0, 200f + it * 6, 500f)) }
        hands.down(1, 700f, 1100f, size = 150f)
        repeat(20) { hands.pause(8); hands.move(Triple(0, 440f + it * 6, 500f), Triple(1, 700f, 1100f + it * 20)) }
        hands.up(1)
        hands.up(0)
        assertEquals(1, first.size)
        assertEquals(before, view.viewport)
        assertTrue((first.single() as Stroke).bounds.width * before.scale > 330)
    }

    @Test
    fun aTouchTheScreenTakesBackDrawsNothing() {
        hands.down(0, 200f, 500f)
        repeat(10) { hands.pause(8); hands.move(Triple(0, 200f + it * 6, 500f)) }
        hands.up(0, flags = MotionEvent.FLAG_CANCELED)
        assertEquals(0, first.size)
    }

    @Test
    fun twoFingersZoomAndMoveWithoutDrawing() {
        val fit = view.viewport.scale
        hands.down(0, 400f, 900f)
        hands.pause(30)
        hands.move(Triple(0, 404f, 903f))
        hands.down(1, 700f, 1200f)
        repeat(20) { hands.pause(8); hands.move(Triple(0, 400f - it * 10, 900f - it * 10), Triple(1, 700f + it * 10, 1200f + it * 10)) }
        hands.up(1)
        hands.up(0)
        assertEquals(0, first.size)
        assertTrue(view.viewport.scale > fit * 1.5f)
        // Only a little larger than the full width snaps back to it.
        view.zoomToFit()
        assertEquals(fit, view.viewport.scale, 0f)
        hands.pause(500)
        hands.down(0, 300f, 900f)
        hands.down(1, 800f, 900f)
        repeat(6) { hands.pause(8); hands.move(Triple(0, 300f - it * 6, 900f), Triple(1, 800f + it * 6, 900f)) }
        hands.up(1)
        hands.up(0)
        assertEquals(fit, view.viewport.scale, 1e-4f)
    }

    // The stream of events itself

    @Test
    fun aCancelWithoutANameDoesNotBreakALineInTwo() {
        hands.penDown(200f, 600f)
        hands.penAlong(Hands.line(200f, 600f, 400f, 620f))
        hands.namelessCancel()
        hands.penAlong(Hands.line(400f, 620f, 700f, 640f))
        hands.penUp(700f, 640f)
        assertEquals(1, first.size)
        assertTrue(first.single().bounds.width * view.viewport.scale > 480)
    }

    @Test
    fun aLineWhoseEndGetsLostIsKept() {
        hands.penDown(200f, 600f)
        hands.penAlong(Hands.line(200f, 600f, 400f, 620f))
        hands.namelessCancel()
        assertEquals(0, first.size)
        hands.pause(400)
        assertEquals(1, first.size)
        assertFalse(view.busy)
        // Without any cancel the next line still does not swallow it.
        hands.penDown(200f, 700f)
        hands.penAlong(Hands.line(200f, 700f, 400f, 720f))
        hands.write(Hands.line(200f, 800f, 400f, 820f))
        assertEquals(3, first.size)
        // The system takes the pen away.
        hands.penDown(200f, 900f)
        hands.penAlong(Hands.line(200f, 900f, 400f, 920f))
        hands.pen(MotionEvent.ACTION_CANCEL, 400f, 920f)
        assertEquals(4, first.size)
    }

    @Test
    fun theButtonOnThePenErases() {
        hands.write(Hands.line(200f, 600f, 800f, 600f))
        hands.pause(300)
        hands.buttons = MotionEvent.BUTTON_STYLUS_PRIMARY
        hands.write(Hands.line(500f, 500f, 500f, 700f))
        hands.buttons = 0
        assertEquals("cut in two", 2, first.size)
        editor.undo()
        assertEquals(1, first.size)
        // The other end of some pens is an eraser.
        hands.pause(300)
        hands.penTool = MotionEvent.TOOL_TYPE_ERASER
        hands.write(Hands.line(500f, 500f, 500f, 700f))
        assertEquals(2, first.size)
        assertEquals(InkTool.PEN, settings.prefs.tool)
    }

    @Test
    fun samsungsOwnNumbersAreUnderstood() {
        fun event(action: Int) = MotionEvent.obtain(1, 1, action, 5f, 5f, 0)
        val down = event(211)
        SPen.normal(down)
        assertEquals(MotionEvent.ACTION_DOWN, down.actionMasked)
        assertTrue(SPen.button)
        val up = event(212)
        SPen.normal(up)
        assertEquals(MotionEvent.ACTION_UP, up.actionMasked)
        val plain = event(MotionEvent.ACTION_DOWN)
        SPen.normal(plain)
        assertFalse(SPen.button)
    }

    @Test
    fun whatIsWrittenBeforeThePageIsThereIsKept() {
        val jobs = ArrayList<Runnable>()
        val old = Stroke(Pen.BALLPOINT, 0, 1f, floatArrayOf(10f, 10f, 1f, 50f, 50f, 1f))
        val slow = InkDocument(listOf(InkPage("s", 595f, 842f, Paper(PaperStyle.BLANK))), load = { listOf(old) }, background = { jobs += it }, main = { it.run() })
        val late = InkCanvasView(view.context as ComponentActivity, InkEditor(slow, settings), object : PageSource {}, worker = { it.run() })
        (view.context as ComponentActivity).setContentView(late, ViewGroup.LayoutParams(1080, 2000))
        shadowOf(Looper.getMainLooper()).idle()
        val pen = Hands(late)
        assertNull("still being read", slow.items("s"))
        val before = late.viewport
        pen.write(Hands.line(200f, 400f, 700f, 600f))
        pen.write(Hands.line(200f, 600f, 700f, 800f))
        pen.penDown(200f, 800f)
        pen.penAlong(Hands.line(200f, 800f, 450f, 900f))
        jobs.toList().forEach { it.run() }
        pen.penAlong(Hands.line(450f, 900f, 700f, 1000f))
        pen.penUp(700f, 1000f)
        assertEquals("the page stayed where it was", before, late.viewport)
        assertEquals("what was there and three lines", 4, slow.items("s")!!.size)
        assertEquals(old, slow.items("s")!!.first())
        val whole = slow.items("s")!!.last().bounds
        assertEquals("from its first point to its last", 500f / late.viewport.scale, whole.width, 6f)
    }

    // Tools

    @Test
    fun holdingThePenMakesACleanShape() {
        val shaky = Hands.line(200f, 600f, 800f, 640f).mapIndexed { i, (x, y) -> x to y + if (i % 2 == 0) 4f else -4f }
        hands.penDown(200f, 600f)
        hands.penAlong(shaky)
        hands.pause(600)
        hands.penUp(800f, 640f)
        val line = first.single() as Stroke
        assertEquals(2, line.size)
        assertTrue(line.straight)

        hands.penDown(500f, 1000f)
        hands.penAlong(Hands.circle(400f, 1000f, 120f))
        hands.pause(600)
        hands.penUp(522f, 1000f)
        val circle = first.last() as Stroke
        assertTrue(circle.closed)
        assertEquals(1f, circle.bounds.width / circle.bounds.height, 0.06f)
    }

    @Test
    fun writingWithoutHoldingStaysAsWritten() {
        hands.write(Hands.circle(400f, 1000f, 120f))
        assertFalse((first.single() as Stroke).closed)
        prefs { copy(holdForShape = false) }
        hands.penDown(200f, 600f)
        hands.penAlong(Hands.line(200f, 600f, 800f, 640f))
        hands.pause(900)
        hands.penUp(800f, 640f)
        assertFalse((first.last() as Stroke).straight)
    }

    @Test
    fun theShapeToolDrawsShapes() {
        prefs { copy(tool = InkTool.SHAPE, shape = ShapeChoice.RECTANGLE, shapeFill = true) }
        hands.write(Hands.line(200f, 400f, 700f, 700f))
        val r = first.single() as Stroke
        assertTrue(r.closed && r.straight)
        assertEquals(4, r.size)
        assertNotNull(r.fill)
        // Recognised by itself when the pen lifts.
        prefs { copy(shape = ShapeChoice.AUTO) }
        hands.write(Hands.circle(400f, 1200f, 150f))
        assertTrue((first.last() as Stroke).closed)
    }

    @Test
    fun theHighlighterCanDrawStraightLines() {
        prefs { copy(tool = InkTool.HIGHLIGHTER, straightHighlighter = true) }
        hands.write(Hands.line(200f, 400f, 700f, 410f).mapIndexed { i, (x, y) -> x to y + i % 3 * 5 })
        val s = first.single() as Stroke
        assertEquals(Pen.HIGHLIGHTER, s.pen)
        assertEquals(2, s.size)
        assertEquals(s.y(0), s.y(1), 0f)
    }

    @Test
    fun erasingIsOneStepBack() {
        repeat(4) { hands.write(Hands.line(200f, 500f + it * 60, 800f, 500f + it * 60)) }
        val before = first
        prefs { copy(tool = InkTool.ERASER, eraser = EraserKind.STROKE) }
        hands.write(Hands.line(500f, 480f, 500f, 640f, 40))
        assertEquals(1, first.size)
        editor.undo()
        assertEquals(before, first)
        editor.redo()
        assertEquals(1, first.size)
        editor.undo()
        prefs { copy(eraser = EraserKind.PRECISE) }
        hands.write(Hands.line(500f, 480f, 500f, 640f, 40))
        assertEquals("three lines in two pieces each, one untouched", 7, first.size)
        editor.undo()
        assertEquals(before, first)
        // Only the highlighter.
        prefs { copy(tool = InkTool.HIGHLIGHTER) }
        hands.write(Hands.line(200f, 520f, 800f, 520f))
        prefs { copy(tool = InkTool.ERASER, eraser = EraserKind.STROKE, eraseHighlighterOnly = true) }
        hands.write(Hands.line(500f, 480f, 500f, 640f, 40))
        assertEquals(before, first)
    }

    private fun lasso(l: Float, t: Float, r: Float, b: Float) = hands.write(
        Hands.line(l, t, r, t, 8) + Hands.line(r, t, r, b, 8) + Hands.line(r, b, l, b, 8) + Hands.line(l, b, l, t, 8),
    )

    @Test
    fun aLassoPicksMovesAndPutsBack() {
        hands.write(Hands.line(300f, 500f, 500f, 520f))
        hands.write(Hands.line(300f, 900f, 500f, 920f))
        prefs { copy(tool = InkTool.LASSO) }
        lasso(250f, 420f, 600f, 640f)
        assertEquals(1, editor.selection!!.items.size)
        val before = first
        hands.write(Hands.line(400f, 510f, 600f, 710f))
        assertEquals(2, first.size)
        val moved = editor.selection!!.items.single()
        assertEquals(before[0].bounds.left + 200 / view.viewport.scale, moved.bounds.left, 1f)
        assertEquals(before[0].bounds.top + 200 / view.viewport.scale, moved.bounds.top, 1f)
        assertTrue("the other line stays", first.any { it === before[1] })
        // Once picked, a finger may move it too.
        hands.pause(800)
        hands.finger(Hands.line(600f, 710f, 600f, 1010f))
        assertEquals(moved.bounds.top + 300 / view.viewport.scale, editor.selection!!.items.single().bounds.top, 1f)
        editor.undo()
        editor.undo()
        assertEquals(before, first)
        assertNull(editor.selection)
        // A tap picks one thing, a tap beside it lets go.
        hands.write(listOf(400f to 910f, 400f to 910f))
        assertEquals(listOf(before[1]), editor.selection!!.items)
        hands.write(listOf(800f to 1200f, 800f to 1200f))
        assertNull(editor.selection)
        assertNotNull(view.emptySpot)
    }

    @Test
    fun thingsCanBeDroppedOnTheNextPage() {
        hands.write(Hands.line(300f, 1200f, 500f, 1220f))
        prefs { copy(tool = InkTool.LASSO) }
        lasso(250f, 1120f, 600f, 1300f)
        hands.write(Hands.line(400f, 1210f, 400f, 1800f))
        assertEquals(0, first.size)
        assertEquals(1, second.size)
        assertEquals("b", editor.selection!!.page)
        val y = second.single().bounds.centerY * view.viewport.scale + view.origin("b")!!.second
        assertEquals(1800f, y, 4f)
        editor.undo()
        assertEquals(1, first.size)
        assertEquals(0, second.size)
    }

    @Test
    fun copiesAndColours() {
        hands.write(Hands.line(300f, 500f, 500f, 520f))
        prefs { copy(tool = InkTool.LASSO) }
        lasso(250f, 420f, 600f, 640f)
        editor.copySelection()
        assertEquals(1, InkClipboard.items.size)
        editor.duplicateSelection()
        assertEquals(2, first.size)
        editor.recolor(0xD93A2B)
        assertEquals(listOf(0x1A1D23, 0xD93A2B), first.map { (it as Stroke).color })
        editor.thicken(2f)
        assertEquals(2.4f, (first[1] as Stroke).width, 0.01f)
        editor.paste("b")
        assertEquals(1, second.size)
        assertEquals(595f / 2, second.single().bounds.centerX, 1f)
        editor.deleteSelection()
        assertEquals(0, second.size)
        editor.clearPage("a")
        assertEquals(0, first.size)
        repeat(6) { editor.undo() }
        assertEquals(1, first.size)
        assertEquals(0, second.size)
    }

    @Test
    fun textIsPlacedWithATapAndPages() {
        var asked: Triple<String, TextItem?, Float>? = null
        var added = 0
        view.onText = { page, item, x, _ -> asked = Triple(page, item, x) }
        view.onAddPage = { added++ }
        prefs { copy(tool = InkTool.TEXT) }
        hands.finger(listOf(400f to 700f, 400f to 700f))
        assertEquals("a", asked!!.first)
        assertNull(asked!!.second)
        assertEquals((400f - view.viewport.x) / view.viewport.scale, asked!!.third, 1f)
        val text = TextItem("Hi", 100f, 100f, 60f, 20f, 16f, 0)
        editor.add("a", text)
        hands.pause(500)
        val (ox, oy) = view.origin("a")!!
        hands.write(listOf(ox + 110f * view.viewport.scale to oy + 110f * view.viewport.scale).let { it + it })
        assertEquals(text, asked!!.second)
        // A finger that moves scrolls, also with the text tool.
        hands.pause(900)
        val y = view.viewport.y
        hands.finger(Hands.line(500f, 1500f, 500f, 900f))
        assertTrue(view.viewport.y < y - 300)

        view.scrollToPage(1)
        hands.pause(500)
        repeat(3) { hands.finger(Hands.line(500f, 1500f, 500f, 500f)); hands.pause(900) }
        val strip = view.origin("b")!!.second + (842f + 10f) * view.viewport.scale + 60f
        assertTrue("the button to add a page can be reached: $strip", strip < view.height)
        hands.finger(listOf(540f to strip, 540f to strip))
        assertEquals(1, added)
        hands.pause(600)
        hands.write(listOf(540f to strip, 540f to strip))
        assertEquals(2, added)
        assertEquals(listOf<InkItem>(text), first)
    }

    @Test
    fun aReadOnlyPageCannotBeChanged() {
        view.readOnly = true
        hands.write(Hands.line(300f, 1500f, 300f, 700f))
        assertEquals(0, first.size)
        assertTrue("the pen scrolls", view.viewport.y < -300)
    }

    @Test
    fun aPlaceIsFoundAgain() {
        val place = InkPlace(page = 1, above = 0.2f, left = 0.1f, zoom = 2f)
        fun assertThere(v: InkCanvasView) {
            assertEquals(1, v.place.page)
            assertEquals(place.above, v.place.above, 0.005f)
            assertEquals(place.left, v.place.left, 0.005f)
            assertEquals(place.zoom, v.place.zoom, 0.005f)
        }
        view.place = place
        assertThere(view)
        // Also when it is told before the view has a size, which may be another one.
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val other = InkCanvasView(activity, editor, object : PageSource {}, worker = { it.run() })
        other.place = place
        activity.setContentView(other, ViewGroup.LayoutParams(720, 1000))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(720, other.width)
        assertThere(other)
    }

    // The picture

    @Test
    fun pagesCanBeShownInOtherColours() {
        prefs { copy(tool = InkTool.PEN).using(PenStyle(Pen.BALLPOINT, 0x000000, 3f)) }
        hands.write(Hands.line(200f, 500f, 700f, 500f))
        val (ox, oy) = view.origin("b")!!
        assertFalse("white paper", dark(look(), ox + 300, oy + 300))
        assertTrue("black ink", dark(look(), 450f, 500f))
        view.pageColors = PageColor.NIGHT.matrix()
        assertTrue("black paper", dark(look(), ox + 300, oy + 300))
        val line = look().getPixel(450, 500)
        assertTrue("light ink, but ${Integer.toHexString(line)}", (line and 255) > 200)
        view.pageColors = null
        assertFalse(dark(look(), ox + 300, oy + 300))
    }

    @Test
    fun theScreenShowsWhatWasWritten() {
        assertFalse(dark(look(), 450f, 500f))
        hands.write(Hands.line(200f, 500f, 700f, 500f))
        assertTrue(dark(look(), 450f, 500f))
        // Larger: the sharp picture is at the same place.
        hands.pause(700)
        hands.down(0, 300f, 500f)
        hands.pause(10)
        hands.down(1, 600f, 500f)
        repeat(20) { hands.pause(8); hands.move(Triple(0, 300f - it * 10, 500f), Triple(1, 600f + it * 10, 500f)) }
        hands.up(1)
        hands.up(0)
        assertTrue(view.viewport.scale > 1.8f * 1080f / 595f)
        val s = first.single() as Stroke
        val (_, oy) = view.origin("a")!!
        val y = oy + s.y(s.size / 2) * view.viewport.scale
        assertTrue(dark(look(), 450f, y))
        editor.undo()
        assertFalse(dark(look(), 450f, y))
        view.zoomToFit()
        assertFalse(dark(look(), 450f, view.origin("a")!!.second + s.y(0) * view.viewport.scale))
    }

    /** Changing a picture bit by bit must give the same as painting it anew. */
    @Test
    fun smallRepaintsEqualAFullOne() {
        for (pen in listOf(Pen.BALLPOINT, Pen.BRUSH, Pen.PENCIL)) {
            prefs { copy(tool = InkTool.PEN, pen = pen) }
            hands.write(Hands.circle(300f + 80 * pen.code, 600f, 150f))
        }
        prefs { copy(tool = InkTool.HIGHLIGHTER) }
        hands.write(Hands.line(200f, 600f, 800f, 610f))
        prefs { copy(tool = InkTool.ERASER) }
        hands.write(Hands.line(400f, 400f, 500f, 800f, 40))
        editor.undo()
        editor.redo()
        prefs { copy(tool = InkTool.PEN, pen = Pen.FOUNTAIN) }
        hands.write(Hands.line(200f, 700f, 800f, 500f))
        val fresh = InkRender.page(doc.page("a")!!, first, object : PageSource {}, 1080)
        val seen = look()
        val (ox, oy) = view.origin("a")!!
        var off = 0
        for (y in 4 until 1400 step 3) for (x in 4 until 1070 step 3) {
            val a = fresh.getPixel(x, y)
            val b = seen.getPixel(x + ox.toInt(), y + oy.toInt())
            if (abs((a and 255) - (b and 255)) > 6 || abs((a shr 8 and 255) - (b shr 8 and 255)) > 6 || abs((a shr 16 and 255) - (b shr 16 and 255)) > 6) off++
        }
        assertEquals(0, off)
    }
}
