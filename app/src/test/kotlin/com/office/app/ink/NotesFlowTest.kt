package com.office.app.ink

import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.MainActivity
import com.office.app.OfficeApp
import com.office.app.R
import com.office.app.data.Note
import com.office.app.data.NoteStore
import com.office.app.ui.ink.BACK_AGAIN_MS
import com.office.app.ui.ink.InkCanvasView
import com.office.app.ui.ink.InkPrefs
import com.office.app.ui.ink.InkSettings
import com.office.core.ink.InkItem
import com.office.core.ink.PaperStyle
import com.office.core.ink.Stroke
import com.office.core.ink.TextItem
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers

/** The Notes tab and the note editor in the running app. Pen and hand reach the window as they do on a tablet. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class NotesFlowTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<OfficeApp>()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var view: InkCanvasView
    private lateinit var hands: Hands

    @Before
    fun start() {
        runBlocking { app.container.settings.setTourSeen(true) }
        app.container.ink.update { InkPrefs() }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        wait("tab_notes")
    }

    @After
    fun end() = scenario.close()

    private fun there(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun wait(tag: String) = rule.waitUntil(10_000) { there(tag) }
    private fun waitGone(tag: String) = rule.waitUntil(10_000) { !there(tag) }
    private fun waitText(text: String) = rule.waitUntil(10_000) { rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    private fun click(tag: String) { wait(tag); rule.onAllNodesWithTag(tag).onFirst().performClick(); rule.waitForIdle() }
    private fun str(id: Int, vararg args: Any) = app.getString(id, *args)

    private fun find(v: View): InkCanvasView? = v as? InkCanvasView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }

    /** The canvas on the screen, and hands that touch the window over it. */
    private fun canvas() {
        wait("ink_canvas")
        rule.waitForIdle()
        scenario.onActivity { a ->
            view = find(a.window.decorView)!!
            val at = IntArray(2)
            view.getLocationInWindow(at)
            hands = Hands(a.window.decorView, at[0].toFloat(), at[1].toFloat())
        }
    }

    private fun newNote(paper: String = "ruled") {
        click("tab_notes")
        click("notes_new")
        click("paper_$paper")
        rule.onNodeWithTag("note_create").performScrollTo().performClick()
        canvas()
        if (there("note_notice_ok")) click("note_notice_ok")
    }

    private fun addPage() {
        click("note_menu")
        click("note_menu_add_page")
        rule.waitUntil(20_000) { view.editor.doc.pages.size == 2 }
        rule.waitForIdle()
        // It scrolls there while it draws, which nothing does here.
        view.scrollToPage(1)
    }

    private val page get() = view.editor.doc.pages[view.editor.currentPage]
    private val items: List<InkItem> get() = view.editor.doc.items(page.id).orEmpty()

    private fun saved(): Note = runBlocking { NoteStore(app).also { it.load() }.notes.value!!.single() }
    private fun savedItems(n: Note, page: Int = 0) = NoteStore(app).readPage(n.id, n.pages[page].id)

    /** Back on the list, with everything written. */
    private fun leave() {
        click("note_back")
        wait("notes_tab")
        rule.waitForIdle()
    }

    private fun back() {
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    /** What the app asks the system for; there are no buttons here. */
    private fun buttonsShown(): Boolean {
        var asked = 0
        scenario.onActivity { asked = ReflectionHelpers.callInstanceMethod(it.window.insetsController, "getRequestedVisibleTypes") }
        return asked and WindowInsets.Type.navigationBars() != 0
    }

    @Test
    fun theHandOnTheNavigationButtonsDoesNotLeaveThePage() {
        assertTrue("on the list", buttonsShown())
        newNote()
        assertFalse("while writing", buttonsShown())
        val whole = listOf(Rect(0, 0, view.width, view.height))
        assertEquals("the sides belong to the page", whole, view.systemGestureExclusionRects)
        // One touch of Back only tells how to leave.
        back()
        assertTrue(there("note_screen"))
        assertEquals(str(R.string.pen_back_again), ShadowToast.getTextOfLatestToast())
        // A second one much later is another accident.
        rule.mainClock.advanceTimeBy(BACK_AGAIN_MS + 500)
        rule.waitForIdle()
        back()
        assertTrue(there("note_screen"))
        back()
        wait("notes_tab")
        assertTrue("back on the list", buttonsShown())
        // Twice in a row counts as twice, also when the screen is not drawn in between.
        newNote()
        scenario.onActivity { a -> repeat(2) { a.onBackPressedDispatcher.onBackPressed() } }
        wait("notes_tab")
        // The arrow of the page is no accident.
        newNote()
        leave()
        // Reading needs no protection, and neither does who does not want it.
        newNote()
        click("note_reading")
        assertTrue("while reading", buttonsShown())
        click("note_reading")
        assertFalse(buttonsShown())
        app.container.ink.update { copy(guardEdges = false) }
        rule.waitForIdle()
        assertTrue("switched off", buttonsShown())
        assertEquals(emptyList<Rect>(), view.systemGestureExclusionRects)
        back()
        wait("notes_tab")
        assertFalse("it is remembered", InkSettings(app).prefs.guardEdges)
    }

    @Test
    fun writeWithARestingHandAndFindTheNoteAgain() {
        newNote("grid")
        assertEquals(PaperStyle.GRID, page.paper.style)

        // The pen comes near, the hand lies down, the pen writes, the hand moves about and leaves.
        hands.hover(MotionEvent.ACTION_HOVER_ENTER, 300f, 300f)
        for (i in 1..5) { hands.pause(8); hands.hover(MotionEvent.ACTION_HOVER_MOVE, 300f + i * 3, 300f) }
        val before = view.viewport
        hands.down(0, 700f, 900f, size = 300f)
        hands.pause(20)
        hands.move(Triple(0, 720f, 1000f))
        assertEquals("a hand under a hovering pen moves nothing", before, view.viewport)
        hands.write(Hands.line(200f, 300f, 700f, 330f))
        hands.pause(20)
        hands.move(Triple(0, 700f, 1100f))
        hands.up(0)
        rule.waitForIdle()
        assertEquals("one line, nothing from the hand", 1, items.size)
        assertEquals("the page did not move", before, view.viewport)
        assertTrue(app.container.ink.prefs.penSeen)

        hands.write(Hands.line(200f, 500f, 700f, 520f))
        hands.write(Hands.line(200f, 700f, 700f, 690f))
        rule.waitForIdle()
        assertEquals(3, items.size)
        click("note_undo")
        assertEquals(2, items.size)
        click("note_redo")
        assertEquals(3, items.size)

        // A finger moves the pages, but not a hand while the pen is near.
        addPage()
        hands.pause(700)
        val below = view.viewport
        hands.hover(MotionEvent.ACTION_HOVER_ENTER, 300f, 300f)
        hands.finger(Hands.line(500f, 900f, 500f, 1500f))
        assertEquals("a hand under a hovering pen", below, view.viewport)
        hands.hover(MotionEvent.ACTION_HOVER_EXIT, 300f, 300f)
        hands.pause(700)
        hands.hover(MotionEvent.ACTION_HOVER_ENTER, 300f, -60f)
        hands.finger(Hands.line(500f, 900f, 500f, 1500f))
        assertEquals("a hand while the pen is over the bar", below, view.viewport)
        hands.hover(MotionEvent.ACTION_HOVER_EXIT, 300f, -60f)
        hands.pause(700)
        hands.finger(Hands.line(500f, 900f, 500f, 1500f))
        rule.waitForIdle()
        assertTrue("it scrolls", view.viewport.y > below.y)
        view.scrollToPage(0)
        rule.waitForIdle()
        assertEquals("a finger does not write next to a pen", 3, items.size)
        assertTrue(view.editor.doc.items(view.editor.doc.pages[1].id)!!.isEmpty())

        // Type a text and give the note a name.
        click("ink_tool_text")
        hands.pen(MotionEvent.ACTION_DOWN, 300f, 900f); hands.pause(30); hands.penUp(300f, 900f)
        wait("ink_text_field")
        rule.onNodeWithTag("ink_text_field").performTextInput("Fotosentez")
        hands.pen(MotionEvent.ACTION_DOWN, 700f, 1300f); hands.pause(30); hands.penUp(700f, 1300f)
        waitGone("ink_text_field")
        assertEquals("Fotosentez", items.filterIsInstance<TextItem>().single().text)
        // Text fields in dialogs never come to rest here; the tests on a device type the name.
        runBlocking { app.container.notes.rename(app.container.notes.notes.value!!.single().id, "Biyoloji") }
        waitText("Biyoloji")
        leave()
        waitText("Biyoloji")
        rule.waitUntil(10_000) { runCatching { savedItems(saved()).size == 4 }.getOrDefault(false) }
        assertEquals("Biyoloji", saved().title)

        // The search on Home finds the typed word.
        click("tab_home")
        rule.onNodeWithTag("search_field").performTextInput("fotosen")
        click("search_note")
        canvas()
        rule.waitUntil(20_000) { items.size == 4 }
    }

    @Test
    fun whatIsLeftUnwrittenGoes() {
        newNote()
        leave()
        rule.waitUntil(10_000) { app.container.notes.notes.value!!.isEmpty() }
        waitText(str(R.string.notes_empty_title))

        // Leaving the app saves at once, without waiting for the pen to rest.
        click("notes_new")
        rule.onNodeWithTag("note_create").performScrollTo().performClick()
        canvas()
        hands.write(Hands.line(200f, 500f, 700f, 520f))
        scenario.moveToState(Lifecycle.State.CREATED)
        rule.waitUntil(10_000) { runCatching { savedItems(saved()).size == 1 }.getOrDefault(false) }
        scenario.moveToState(Lifecycle.State.RESUMED)
        canvas()
        assertEquals(1, items.size)
    }

    @Test
    fun pagesOfANote() {
        newNote("dots")
        hands.write(Hands.line(200f, 500f, 700f, 520f))
        addPage()
        assertEquals("the new page has the same paper", PaperStyle.DOTS, view.editor.doc.pages[1].paper.style)

        click("note_pages_button")
        wait("note_thumb_2")
        click("note_thumb_menu_1")
        click("note_thumb_duplicate")
        rule.waitUntil(20_000) { view.editor.doc.pages.size == 3 }
        val twin = view.editor.doc.pages[1]
        assertEquals("the copy has the same lines", 1, view.editor.doc.items(twin.id)!!.size)
        click("note_thumb_menu_3")
        click("note_thumb_bookmark")
        assertTrue(view.editor.doc.pages[2].bookmarked)
        click("note_thumb_menu_1")
        click("note_thumb_delete")
        assertEquals(2, view.editor.doc.pages.size)
        click("note_pages_undo")
        assertEquals(3, view.editor.doc.pages.size)
        click("note_bookmarks_tab")
        rule.waitUntil(20_000) { !there("note_thumb_1") && there("note_thumb_3") }
        rule.onNodeWithTag("note_thumb_3").performClick()
        waitGone("note_pages")
        rule.waitForIdle()
        assertEquals("the page is shown", 2, view.editor.currentPage)

        // Other paper for all pages; black ink turns white on a dark sheet.
        click("note_menu")
        click("note_menu_paper")
        click("paper_ruled")
        rule.onAllNodesWithContentDescription(str(R.string.color_black)).onLast().performClick()
        click("paper_all")
        rule.onNodeWithTag("paper_apply").performScrollTo().performClick()
        rule.waitUntil(20_000) { view.editor.doc.pages.all { it.paper.style == PaperStyle.RULED && it.dark } }
        val ink = (view.editor.doc.items(view.editor.doc.pages[0].id)!!.single() as Stroke).color
        assertTrue("the line can be seen: ${ink.toString(16)}", (ink and 0xFF) > 0xC0)
        click("note_undo")
        assertFalse(view.editor.doc.pages[0].dark)
        assertEquals(0x1A1D23, (view.editor.doc.items(view.editor.doc.pages[0].id)!!.single() as Stroke).color)
        leave()
        rule.waitUntil(10_000) { runCatching { saved().pages.size == 3 }.getOrDefault(false) }
    }

    @Test
    fun foldersFavouritesAndTrash() {
        newNote()
        hands.write(Hands.line(200f, 500f, 700f, 520f))
        leave()
        wait("note_tile")
        click("note_tile_menu")
        click("note_favourite")
        rule.waitUntil(20_000) { app.container.notes.notes.value!!.single().favourite }
        runBlocking { app.container.notes.addFolder("Okul") }
        waitText("Okul")
        click("note_tile_menu")
        click("note_move")
        click("move_folder")
        rule.waitUntil(20_000) { app.container.notes.notes.value!!.single().folder != null }
        rule.onAllNodes(hasText("Okul")).onFirst().performClick()
        wait("notes_folder_menu")
        wait("note_tile")

        // A note made in the folder belongs to it.
        click("new_button")
        rule.onNodeWithTag("note_create").performScrollTo().performClick()
        canvas()
        hands.write(Hands.line(200f, 500f, 700f, 520f))
        leave()
        rule.waitUntil(20_000) { app.container.notes.notes.value!!.let { l -> l.size == 2 && l.all { it.folder != null } } }

        click("notes_folder_menu")
        click("notes_folder_delete")
        click("notes_confirm")
        rule.waitUntil(20_000) { app.container.notes.folders.value.isEmpty() && app.container.notes.notes.value!!.all { it.folder == null } }

        click("notes_favourites")
        rule.waitUntil(20_000) { rule.onAllNodes(hasTestTag("note_tile")).fetchSemanticsNodes().size == 1 }
        click("note_tile_menu")
        click("note_delete")
        waitGone("note_tile")
        click("notes_menu")
        click("notes_menu_trash")
        wait("note_tile")
        click("note_tile")
        click("note_put_back")
        waitGone("note_tile")
        assertNull(app.container.notes.notes.value!!.firstOrNull { it.trashed != null })
    }

    @Test
    fun penAndTouchCanBeSet() {
        newNote()
        click("note_menu")
        click("note_menu_pen")
        click("pen_finger_always")
        rule.onNodeWithTag("pen_button_lasso").performScrollTo().performClick()
        assertEquals(true, app.container.ink.prefs.fingerDraws)
        // Beside the sheet.
        rule.onNodeWithContentDescription("Close sheet").performSemanticsAction(SemanticsActions.OnClick)
        waitGone("pen_sheet")
        hands.finger(Hands.line(200f, 500f, 700f, 520f))
        rule.waitForIdle()
        assertEquals("a finger draws", 1, items.size)
        addPage()
        // Only reading: nothing draws, one finger scrolls.
        click("note_reading")
        waitGone("ink_tool_pen")
        val y = view.viewport.y
        hands.finger(Hands.line(500f, 900f, 500f, 1500f))
        hands.write(Hands.line(200f, 700f, 700f, 700f))
        rule.waitForIdle()
        assertEquals("nothing was added", 1, view.editor.doc.pages.sumOf { view.editor.doc.items(it.id)!!.size })
        assertTrue("it scrolls", view.viewport.y > y)
        rule.onNodeWithText(str(R.string.untitled)).assertExists()
    }
}
