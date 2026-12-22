package com.office.app.ink

import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.MainActivity
import com.office.app.OfficeApp
import com.office.app.R
import com.office.app.ui.ink.InkCanvasView
import com.office.app.ui.ink.InkPrefs
import com.office.app.ui.ink.InkTool
import com.office.core.ink.InkItem
import com.office.core.ink.Pen
import com.office.core.ink.Stroke
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Changing pens and colours while writing: the cards under the tools and the menu of the pen's button. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class PenMenuTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<OfficeApp>()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var view: InkCanvasView
    private lateinit var hands: Hands
    private val prefs get() = app.container.ink.prefs

    @Before
    fun start() {
        runBlocking { app.container.settings.setTourSeen(true) }
        app.container.ink.update { InkPrefs(hintSeen = true, penSeen = true) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        wait("tab_notes")
    }

    @After
    fun end() = scenario.close()

    private fun there(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun wait(tag: String) = rule.waitUntil(10_000) { there(tag) }
    private fun waitGone(tag: String) = rule.waitUntil(10_000) { !there(tag) }
    private fun click(tag: String) { wait(tag); rule.onAllNodesWithTag(tag).onFirst().performClick(); rule.waitForIdle() }

    /** Taps a colour, or anything else with a name, in the part of the screen with this tag. */
    private fun pick(name: Int, within: String) {
        rule.onNode(hasContentDescription(app.getString(name)) and hasAnyAncestor(hasTestTag(within))).performClick()
        rule.waitForIdle()
    }

    private fun find(v: View): InkCanvasView? = v as? InkCanvasView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }

    private fun newNote(black: Boolean = false) {
        click("tab_notes")
        click("notes_new")
        if (black) rule.onAllNodesWithContentDescription(app.getString(R.string.color_black)).onLast().performScrollTo().performClick()
        rule.onNodeWithTag("note_create").performScrollTo().performClick()
        wait("ink_canvas")
        rule.waitForIdle()
        scenario.onActivity { a ->
            view = find(a.window.decorView)!!
            val at = IntArray(2)
            view.getLocationInWindow(at)
            hands = Hands(a.window.decorView, at[0].toFloat(), at[1].toFloat())
        }
    }

    private val items: List<InkItem> get() = view.editor.doc.items(view.editor.doc.pages[0].id).orEmpty()
    private val last get() = items.last() as Stroke
    private fun low(dx: Float = 500f) = Hands.line(200f, 1600f, 200f + dx, 1580f)
    private fun tap(x: Float, y: Float) { hands.penDown(x, y); hands.pause(30); hands.penUp(x, y); rule.waitForIdle() }

    /** The pen in the air presses its button and lets it go. */
    private fun clickInAir(x: Float, y: Float, button: Int = MotionEvent.BUTTON_STYLUS_PRIMARY) {
        hands.hover(MotionEvent.ACTION_HOVER_ENTER, x, y)
        for (pressed in listOf(false, true, true, false)) {
            hands.pause(20)
            hands.buttons = if (pressed) button else 0
            hands.hover(MotionEvent.ACTION_HOVER_MOVE, x, y)
        }
        rule.waitForIdle()
    }

    @Test
    fun aCardIsNoWallBetweenPenAndPage() {
        newNote()
        click("ink_tool_pen")
        wait("ink_popover")
        hands.write(low())
        rule.waitForIdle()
        assertFalse("writing closes the card", there("ink_popover"))
        assertEquals("and the line is there", 1, items.size)

        // A tap beside the card only closes it.
        click("ink_tool_pen")
        tap(300f, 1640f)
        assertFalse(there("ink_popover"))
        assertEquals("no dot", 1, items.size)
        tap(300f, 1640f)
        assertEquals("the next tap is a dot", 2, items.size)

        // The hand lies down beside it, and moves.
        hands.pause(800)
        click("ink_tool_pen")
        hands.down(0, 700f, view.height - 200f, size = 450f)
        hands.pause(50)
        hands.move(Triple(0, 720f, view.height - 260f))
        hands.pause(50)
        hands.up(0)
        rule.waitForIdle()
        assertTrue("a hand does not close it", there("ink_popover"))
        // A finger that moves the page does.
        hands.finger(Hands.line(500f, view.height - 100f, 500f, view.height - 400f))
        rule.waitForIdle()
        assertFalse(there("ink_popover"))
        assertEquals(2, items.size)

        // The same button closes it again, another tool opens nothing.
        click("ink_tool_pen")
        click("ink_tool_pen")
        assertFalse(there("ink_popover"))
        click("ink_tool_pen")
        click("ink_tool_highlighter")
        assertFalse(there("ink_popover"))
        assertEquals(InkTool.HIGHLIGHTER, prefs.tool)
    }

    @Test
    fun pensAndColoursAreInTheCard() {
        newNote()
        click("ink_tool_pen")
        click("ink_pen_brush")
        pick(R.string.color_red, "ink_popover")
        assertTrue("it stays open for more", there("ink_popover"))
        hands.write(low())
        rule.waitForIdle()
        assertEquals(Pen.BRUSH, last.pen)
        assertEquals(0xD93A2B, last.color)

        // Every pen has its own colour.
        click("ink_style")
        click("ink_pen_ballpoint")
        hands.write(low(300f))
        assertEquals(0x1A1D23, last.color)
        click("ink_tool_highlighter")
        click("ink_tool_highlighter")
        pick(R.string.color_green, "ink_popover")
        hands.write(low(400f))
        assertEquals(0x8CE99A, last.color)
        assertEquals(0xD93A2B, prefs.pens[Pen.BRUSH]!!.color)

        // Shapes have one too, and leave the pen alone.
        click("ink_tool_shape")
        click("ink_shape_rectangle")
        click("ink_tool_shape")
        pick(R.string.color_violet, "ink_popover")
        hands.write(Hands.line(200f, 1500f, 700f, 1660f))
        assertEquals(0x7C3AED, last.color)
        assertTrue(last.closed)
        click("ink_tool_pen")
        hands.write(low(200f))
        assertEquals("the pen is as it was", 0x1A1D23, last.color)
    }

    @Test
    fun coloursOnABlackSheetAreWhatTheyLookLike() {
        newNote(black = true)
        assertTrue(view.editor.doc.pages[0].dark)
        click("ink_tool_pen")
        click("ink_pen_fountain")
        hands.write(low())
        assertEquals("navy becomes light blue", 0x7591E1, last.color)
        click("ink_tool_pen")
        // Black ink is called what it is there: white. There is no second one.
        pick(R.string.color_white, "ink_popover")
        hands.write(low(300f))
        assertEquals(0xDCDFE5, last.color)
    }

    @Test
    fun theButtonInTheAirOpensTheMenu() {
        newNote()
        clickInAir(600f, 1100f)
        wait("ink_quick")
        click("ink_quick_fountain")
        pick(R.string.color_green, "ink_quick_colors")
        pick(R.string.pdf_mark_thick, "ink_quick")
        assertEquals(Pen.FOUNTAIN, prefs.pen)
        assertEquals(0x16A34A, prefs.style.color)
        assertEquals(InkPrefs.presets(Pen.FOUNTAIN)[2], prefs.style.width, 0.001f)
        assertTrue("open while the pen is near", there("ink_quick"))
        // The pen leaves it to write.
        hands.hover(MotionEvent.ACTION_HOVER_MOVE, 600f, 1900f)
        rule.waitForIdle()
        assertFalse(there("ink_quick"))
        hands.write(low())
        rule.waitForIdle()
        assertEquals(1, items.size)
        assertEquals(0x16A34A, last.color)

        // Pens call their button differently. A second click closes the menu.
        hands.pause(700)
        clickInAir(600f, 1100f, MotionEvent.BUTTON_SECONDARY)
        wait("ink_quick")
        clickInAir(600f, 1100f, MotionEvent.BUTTON_SECONDARY)
        assertFalse(there("ink_quick"))

        // Nothing was picked: it stays until the page is used, and a line is written at once.
        clickInAir(600f, 1100f)
        hands.hover(MotionEvent.ACTION_HOVER_MOVE, 600f, 1900f)
        rule.waitForIdle()
        assertTrue(there("ink_quick"))
        hands.write(low())
        rule.waitForIdle()
        assertFalse(there("ink_quick"))
        assertEquals(2, items.size)

        // The button was down before the pen came: that is no click.
        hands.pause(700)
        hands.buttons = MotionEvent.BUTTON_STYLUS_PRIMARY
        hands.hover(MotionEvent.ACTION_HOVER_ENTER, 600f, 1100f)
        hands.pause(20)
        hands.buttons = 0
        hands.hover(MotionEvent.ACTION_HOVER_MOVE, 600f, 1100f)
        rule.waitForIdle()
        assertFalse(there("ink_quick"))
    }

    @Test
    fun aTapWithTheButtonHeldOpensTheMenuAndALineErases() {
        newNote()
        hands.write(Hands.line(200f, 1500f, 800f, 1500f))
        hands.pause(300)
        hands.buttons = MotionEvent.BUTTON_STYLUS_PRIMARY
        tap(500f, 1300f)
        wait("ink_quick")
        assertEquals("nothing was drawn or erased", 1, items.size)
        tap(500f, view.height - 100f)
        assertFalse("again: it closes", there("ink_quick"))
        hands.write(Hands.line(500f, 1400f, 500f, 1600f))
        rule.waitForIdle()
        assertEquals("cut in two", 2, items.size)
        assertFalse(there("ink_quick"))

        // The menu can undo, and take the lasso in hand; a colour brings the pen back.
        tap(500f, 1300f)
        click("ink_quick_undo")
        assertEquals(1, items.size)
        click("ink_quick_lasso")
        assertEquals(InkTool.LASSO, prefs.tool)
        pick(R.string.color_blue, "ink_quick_colors")
        assertEquals(InkTool.PEN, prefs.tool)
        assertEquals(0x2563EB, prefs.style.color)
        click("ink_quick_settings")
        wait("pen_sheet")
        assertFalse(there("ink_quick"))

        // Without the menu the button does what it did before, from the first touch on.
        click("pen_quick_menu")
        assertFalse(prefs.quickMenu)
        rule.onNodeWithContentDescription("Close sheet").performSemanticsAction(SemanticsActions.OnClick)
        waitGone("pen_sheet")
        tap(500f, 1300f)
        assertFalse(there("ink_quick"))
        hands.write(Hands.line(500f, 1400f, 500f, 1600f))
        assertEquals(2, items.size)
        hands.buttons = 0
        clickInAir(600f, 1100f)
        assertFalse(there("ink_quick"))
    }

    @Test
    fun aSelectionGetsItsColourInTheBar() {
        newNote()
        hands.write(Hands.line(300f, 900f, 700f, 900f))
        click("ink_tool_lasso")
        tap(500f, 900f)
        click("ink_sel_color")
        pick(R.string.color_orange, "ink_sel_colors")
        assertEquals(0xF97316, last.color)
        assertTrue("open for another try", there("ink_sel_colors"))
        click("ink_sel_color")
        assertFalse(there("ink_sel_colors"))
    }
}
