package com.office.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.office.app.data.Note
import com.office.app.ui.ink.InkCanvasView
import com.office.app.ui.ink.InkPrefs
import com.office.app.ui.ink.PenButton
import com.office.core.ink.PaperStyle
import com.office.core.ink.Pen
import com.office.core.ink.Stroke
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Handwriting on a real system: a pen and a finger on the screen, names, folders, the pages of a PDF, and the settings. */
@RunWith(AndroidJUnit4::class)
class NotesTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val app get() = targetContext.applicationContext as OfficeApp
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var view: InkCanvasView

    @Before
    fun setUp() = clear()

    @After
    fun tearDown() = clear()

    private fun clear() = runBlocking {
        val store = app.container.notes
        store.load()
        store.notes.value.orEmpty().forEach { store.delete(it.id) }
        store.folders.value.forEach { store.deleteFolder(it.id) }
        instrumentation.runOnMainSync { app.container.ink.update { InkPrefs(hintSeen = true) } }
        app.container.drafts.drafts.value.forEach { app.container.drafts.delete(it.key) }
    }

    private fun there(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun wait(tag: String) = rule.waitUntil(20_000) { there(tag) }
    private fun click(tag: String) { wait(tag); rule.onAllNodesWithTag(tag).onFirst().performClick(); rule.waitForIdle() }
    private fun type(name: String) { wait("note_name_field"); rule.onNodeWithTag("note_name_field").performTextReplacement(name); click("note_name_ok") }
    private fun notes(): List<Note> = app.container.notes.notes.value.orEmpty()

    private fun find(v: View): InkCanvasView? = v as? InkCanvasView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }

    /** Waits until the page can be written on. */
    private fun canvas() {
        wait("ink_canvas")
        rule.waitForIdle()
        scenario.onActivity { view = find(it.window.decorView)!! }
        rule.waitUntil(20_000) { lines() != null }
    }

    /** How much is on the page on the screen; null while it is being read. */
    private fun lines(): Int? = rule.runOnIdle { view.editor.doc.let { it.items(it.pages[view.editor.currentPage].id)?.size } }

    /** Sends an event through the whole input system. The place is a share of the canvas. */
    private fun send(tool: Int, action: Int, start: Long, at: Offset, buttons: Int = 0) {
        val corner = IntArray(2)
        rule.runOnIdle { view.getLocationOnScreen(corner) }
        val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = tool }
        val place = MotionEvent.PointerCoords().apply {
            x = corner[0] + view.width * at.x
            y = corner[1] + view.height * at.y
            pressure = 0.5f
            size = 0.02f
        }
        val source = if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_TOUCHSCREEN
        val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, 1, arrayOf(pointer), arrayOf(place), 0, buttons, 1f, 1f, 0, 0, source, 0)
        instrumentation.sendPointerSync(event)
        event.recycle()
    }

    /** Draws a line. */
    private fun draw(tool: Int, from: Offset, to: Offset, buttons: Int = 0) {
        val start = SystemClock.uptimeMillis()
        send(tool, MotionEvent.ACTION_DOWN, start, from, buttons)
        for (i in 1..20) { SystemClock.sleep(8); send(tool, MotionEvent.ACTION_MOVE, start, from + (to - from) * (i / 20f), buttons) }
        SystemClock.sleep(8)
        send(tool, MotionEvent.ACTION_UP, start, to, buttons)
        rule.waitForIdle()
    }

    private fun pen(from: Offset, to: Offset, buttons: Int = 0) = draw(MotionEvent.TOOL_TYPE_STYLUS, from, to, buttons)
    private fun finger(from: Offset, to: Offset) = draw(MotionEvent.TOOL_TYPE_FINGER, from, to)

    private fun newNote(paper: String) {
        click("tab_notes")
        click("notes_new")
        click("paper_$paper")
        rule.onNodeWithTag("note_create").performScrollTo().performClick()
        canvas()
    }

    @Test
    fun aNoteGetsANameAndAFolder() = rule.explainFailure {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.use {
            newNote("grid")
            pen(Offset(0.2f, 0.2f), Offset(0.8f, 0.22f))
            pen(Offset(0.2f, 0.3f), Offset(0.8f, 0.28f))
            assertEquals(2, lines())
            // The pen was here: a finger moves the page and leaves no mark.
            SystemClock.sleep(1_000)
            finger(Offset(0.5f, 0.6f), Offset(0.5f, 0.4f))
            assertEquals(2, lines())
            rule.screenshot("40_note")
            click("note_back")
            wait("note_tile")
            val note = notes().single()
            assertEquals(PaperStyle.GRID, note.pages.single().paper.style)
            rule.waitUntil(10_000) { runCatching { app.container.notes.readPage(note.id, note.pages[0].id).size == 2 }.getOrDefault(false) }

            click("note_tile_menu")
            click("note_rename")
            type("Photosynthesis")
            rule.waitForText("Photosynthesis")
            // It moves to a folder that is made on the way.
            click("note_tile_menu")
            click("note_move")
            click("move_new_folder")
            type("Biology")
            rule.waitUntil(10_000) { notes().single().folder != null }
            assertEquals("Biology", app.container.notes.folders.value.single { it.id == notes().single().folder }.name)
            rule.onAllNodes(hasText("Biology")).onFirst().performClick()
            wait("notes_folder_menu")
            wait("note_tile")
            rule.screenshot("41_notes_folder")

            click("notes_all")
            click("notes_search_button")
            wait("notes_search")
            rule.onNodeWithTag("notes_search").performTextInput("synth")
            rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("note_tile")).fetchSemanticsNodes().size == 1 }
            rule.onNodeWithTag("notes_search").performTextReplacement("nothing like it")
            rule.waitUntil(10_000) { !there("note_tile") }
        }
    }

    @Test
    fun aPdfBecomesANote() = rule.explainFailure {
        val picked = Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(Fixtures.uriFor(Fixtures.asset("form.pdf"))))
        // Answers the file picker of the system.
        val picker = instrumentation.addMonitor(IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply { addDataType("*/*") }, picked, true)
        try {
            scenario = ActivityScenario.launch(MainActivity::class.java)
            scenario.use {
                click("tab_notes")
                click("notes_on_pdf")
                canvas()
                assertEquals("each page of the PDF", 2, notes().single().pages.size)
                assertEquals("form", notes().single().title)
                pen(Offset(0.2f, 0.5f), Offset(0.8f, 0.52f))
                assertEquals(1, lines())
                rule.screenshot("42_note_on_pdf")
                click("note_back")
                wait("note_tile")
                rule.waitForText("form")
            }
        } finally {
            instrumentation.removeMonitor(picker)
        }
    }

    @Test
    fun thePensWriteOnAPdf() = rule.explainFailure {
        val file = Fixtures.asset("form.pdf")
        scenario = ActivityScenario.launch(Fixtures.viewIntent(file, "application/pdf"))
        scenario.use {
            rule.waitForText(str(R.string.pdf_page_of, 1, 2))
            click("pdf_write")
            canvas()
            assertEquals(0, lines())
            pen(Offset(0.2f, 0.5f), Offset(0.8f, 0.52f))
            assertEquals(1, lines())
            rule.screenshot("43_pdf_pens")
            click("pdf_pen_done")
            wait("pdf_annotations_1")
            rule.onNodeWithContentDescription(str(R.string.action_save)).performClick()
            rule.waitUntil(20_000) {
                runCatching { PDDocument.load(file).use { doc -> doc.getPage(0).annotations.count { it.subtype == "Ink" } == 1 } }.getOrDefault(false)
            }
            rule.screenshot("44_pdf_written")
        }
    }

    @Test
    fun pensAndColoursChangeWhileWriting() = rule.explainFailure {
        fun pick(colour: Int, within: String) { rule.onNode(hasContentDescription(str(colour)) and hasAnyAncestor(hasTestTag(within))).performClick(); rule.waitForIdle() }
        fun last() = rule.runOnIdle { view.editor.doc.let { it.items(it.pages[0].id)!!.last() as Stroke } }
        val button = MotionEvent.BUTTON_STYLUS_PRIMARY
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.use {
            newNote("ruled")
            pen(Offset(0.2f, 0.2f), Offset(0.8f, 0.2f))
            // Touches right after a line count as the hand that holds the pen.
            SystemClock.sleep(700)
            // The card of the pen lies over the page; a line beside it is written and closes it.
            click("ink_tool_pen")
            wait("ink_popover")
            click("ink_pen_brush")
            pick(R.string.color_red, "ink_popover")
            rule.screenshot("46_pen_card")
            pen(Offset(0.2f, 0.7f), Offset(0.8f, 0.7f))
            assertEquals(2, lines())
            assertTrue("closed", !there("ink_popover"))
            assertEquals(Pen.BRUSH, last().pen)
            assertEquals(0xD93A2B, last().color)

            // The pen taps the page with its button held.
            pen(Offset(0.5f, 0.7f), Offset(0.5f, 0.7f), button)
            wait("ink_quick")
            rule.screenshot("47_pen_menu")
            click("ink_quick_fountain")
            pick(R.string.color_green, "ink_quick_colors")
            SystemClock.sleep(700)
            pen(Offset(0.2f, 0.75f), Offset(0.8f, 0.75f))
            assertEquals(3, lines())
            assertTrue("closed", !there("ink_quick"))
            assertEquals(0x16A34A, last().color)

            // It presses the button in the air.
            SystemClock.sleep(700)
            val start = SystemClock.uptimeMillis()
            val place = Offset(0.5f, 0.7f)
            send(MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.ACTION_HOVER_ENTER, start, place)
            for (b in listOf(0, button, button, 0)) { SystemClock.sleep(20); send(MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.ACTION_HOVER_MOVE, start, place, b) }
            wait("ink_quick")
            send(MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.ACTION_HOVER_EXIT, start, place)
            click("ink_quick_undo")
            assertEquals(2, lines())
            pressBack()
            rule.waitUntil(10_000) { !there("ink_quick") }
            assertTrue("only the menu was closed", there("ink_canvas"))
        }
    }

    @Test
    fun onlyThePenDraws() = rule.explainFailure {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.use {
            click("tab_settings")
            click("settings_group_pen")
            click("setting_finger_never")
            wait("setting_pen_quick_menu")
            rule.onNodeWithTag("setting_pen_button_lasso").performScrollTo().performClick()
            rule.screenshot("45_pen_settings")
            val prefs = rule.runOnIdle { app.container.ink.prefs }
            assertEquals(false, prefs.fingerDraws)
            assertEquals(PenButton.LASSO, prefs.button)
            newNote("ruled")
            finger(Offset(0.2f, 0.2f), Offset(0.8f, 0.22f))
            assertEquals("a finger", 0, lines())
            pen(Offset(0.2f, 0.3f), Offset(0.8f, 0.28f))
            assertEquals("a pen", 1, lines())
        }
        // Without the choice, one finger draws until a pen comes.
        clear()
        assertTrue(notes().isEmpty())
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.use {
            newNote("blank")
            finger(Offset(0.2f, 0.2f), Offset(0.8f, 0.22f))
            assertEquals("a finger", 1, lines())
        }
    }
}
