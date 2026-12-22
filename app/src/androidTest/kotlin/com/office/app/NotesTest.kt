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

    /** Draws a line, through the whole input system. The places are shares of the canvas. */
    private fun draw(tool: Int, from: Offset, to: Offset) {
        val corner = IntArray(2)
        rule.runOnIdle { view.getLocationOnScreen(corner) }
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, part: Float) {
            val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = tool }
            val place = MotionEvent.PointerCoords().apply {
                x = corner[0] + view.width * (from.x + (to.x - from.x) * part)
                y = corner[1] + view.height * (from.y + (to.y - from.y) * part)
                pressure = 0.5f
                size = 0.02f
            }
            val source = if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_TOUCHSCREEN
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, 1, arrayOf(pointer), arrayOf(place), 0, 0, 1f, 1f, 0, 0, source, 0)
            instrumentation.sendPointerSync(event)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 0f)
        for (i in 1..20) { SystemClock.sleep(8); send(MotionEvent.ACTION_MOVE, i / 20f) }
        SystemClock.sleep(8)
        send(MotionEvent.ACTION_UP, 1f)
        rule.waitForIdle()
    }

    private fun pen(from: Offset, to: Offset) = draw(MotionEvent.TOOL_TYPE_STYLUS, from, to)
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
    fun onlyThePenDraws() = rule.explainFailure {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.use {
            click("tab_settings")
            click("settings_group_pen")
            click("setting_finger_never")
            click("setting_pen_button_lasso")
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
