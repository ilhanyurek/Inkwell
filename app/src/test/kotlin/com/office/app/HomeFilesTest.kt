package com.office.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.data.DeviceDocument
import com.office.app.data.FileInfo
import com.office.core.FileKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast
import java.io.File

/** Home, the Files tab, folders and private files, as they are used. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class HomeFilesTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<OfficeApp>()
    private val c get() = app.container
    private val dir = File(app.cacheDir, "home")

    @Before
    fun setUp(): Unit = runBlocking {
        dir.deleteRecursively()
        dir.mkdirs()
        c.settings.setTourSeen(true)
        c.settings.setFindFilesHidden(true)
        c.settings.filesGrid = false
        c.settings.supportedOnly = false
        c.recents.files.first().forEach { c.recents.remove(it.uri) }
        c.folders.folders.first().forEach { c.folders.remove(it) }
        c.drafts.drafts.value.forEach { c.drafts.delete(it.key) }
        c.tabs.tabs.toList().forEach { c.tabs.close(it.id) }
    }

    @After
    fun tearDown() {
        c.lock.disable()
        c.privateFiles.dir.listFiles()!!.forEach { it.delete() }
    }

    private fun start() = ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java))

    private fun there(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun until(what: String, condition: () -> Boolean) = rule.waitUntil(what, 15_000) {
        rule.waitForIdle()
        condition()
    }

    private suspend fun record(name: String, kind: FileKind): Uri {
        val file = File(dir, name).apply { writeText("content") }
        return Uri.fromFile(file).also { c.recents.record(FileInfo(it, name, file.length(), null, kind)) }
    }

    @Test
    fun aDraftIsOnlyThrownAwayAfterAsking() {
        runBlocking { c.drafts.save("new-1", null, "Untitled.docx", FileKind.DOCUMENT) { it.writeText("x") } }
        start().use {
            until("the draft") { there("draft_menu") }
            // In the app's language, not under the name it has in the store.
            rule.onNodeWithText(app.getString(R.string.untitled)).assertIsDisplayed()
            rule.onNodeWithTag("draft_menu").performClick()
            rule.onNodeWithTag("draft_discard").performClick()
            rule.onNodeWithText(app.getString(R.string.action_cancel)).performClick()
            assertEquals(1, c.drafts.drafts.value.size)
            rule.onNodeWithTag("draft_menu").performClick()
            rule.onNodeWithTag("draft_discard").performClick()
            rule.onNodeWithTag("draft_discard_confirm").performClick()
            until("the draft to go") { !there("draft_menu") }
            assertEquals(0, c.drafts.drafts.value.size)
        }
    }

    @Test
    fun homeFindsFilesOnThePhoneThatWereNeverOpened() {
        runBlocking { record("Budget.xlsx", FileKind.SPREADSHEET) }
        val now = System.currentTimeMillis()
        c.deviceDocs.showForPreview(
            listOf(
                DeviceDocument("/storage/emulated/0/Download/Özet raporu.docx", FileKind.DOCUMENT, 1000, now),
                // The file opened before is not listed twice.
                DeviceDocument(File(dir, "Budget.xlsx").path, FileKind.SPREADSHEET, 7, now),
            ),
        )
        start().use {
            until("Home") { there("search_field") }
            rule.onNodeWithTag("search_field").performTextInput("rapor ozet")
            until("the file on the phone") { shown("Özet raporu.docx") }
            rule.onNodeWithTag("search_field").performTextInput("x")
            until("nothing") { shown(app.getString(R.string.home_no_matches)) }
        }
        assertEquals(listOf("Budget.xlsx", "Özet raporu.docx"), runBlocking { c.everyFile.first() }.map { it.name })
    }

    @Test
    fun theGridHasTheFoldersAndTheMenuOfTheFiles() {
        runBlocking { record("Budget.txt", FileKind.TEXT) }
        start().use {
            rule.onNodeWithTag("tab_files").performClick()
            until("the list") { shown("Budget.txt") }
            rule.onNodeWithTag("files_view").performClick()
            until("the grid") { there("files_grid") && there("files_card") }
            rule.onNodeWithTag("files_private").assertIsDisplayed()
            rule.onNodeWithTag("folders_add").assertIsDisplayed()
            rule.onNodeWithTag("files_sort_name").performClick()
            rule.onNodeWithTag("files_card").performTouchInput { longClick() }
            rule.onNodeWithText(app.getString(R.string.action_pin)).performClick()
            until("the pin") { runBlocking { c.recents.files.first().single().pinned } }
        }
        // It looks the same the next time.
        assertTrue(c.settings.filesGrid)
        assertEquals("NAME", c.settings.filesOrder)
        start().use {
            rule.onNodeWithTag("tab_files").performClick()
            until("the grid again") { there("files_card") }
        }
    }

    @Test
    fun aFolderShowsWhatIsNewAndSaysWhenNothingCanBeOpened() {
        StandInDocuments.start(dir)
        File(dir, "Trip").mkdirs()
        File(dir, "Trip/beach.jpg").writeText("x")
        c.settings.supportedOnly = true
        runBlocking { c.folders.add(StandInDocuments.tree()) }
        start().use { scenario ->
            rule.onNodeWithTag("tab_files").performClick()
            val name = c.folders.shortName(StandInDocuments.tree())
            until("the folder") { shown(name) }
            rule.onNodeWithText(name).performClick()
            until("what is in it") { shown("Trip") }
            rule.onNodeWithText("Trip").performClick()
            until("the message") { shown(app.getString(R.string.folder_none_supported)) }
            rule.onNodeWithText(app.getString(R.string.folder_supported_only)).performClick()
            until("the picture") { shown("beach.jpg") }
            scenario.moveToState(Lifecycle.State.STARTED)
            File(dir, "Trip/plan.txt").writeText("x")
            scenario.moveToState(Lifecycle.State.RESUMED)
            until("the new file") { shown("plan.txt") }
        }
    }

    @Test
    fun aFileThatCannotBeCopiedIsNotCalledPrivate() {
        c.lock.setPin("2468")
        c.lock.unlockWithPin("2468")
        val here = Uri.fromFile(File(dir, "Salary.txt").apply { writeText("a lot") })
        start().use { scenario ->
            rule.onNodeWithTag("tab_files").performClick()
            until("the list") { there("files_private") }
            rule.onNodeWithTag("files_private").performClick()
            fun choose(uri: Uri, how: String) {
                until("the page") { there("private_add") }
                rule.onNodeWithTag("private_add").performClick()
                scenario.onActivity { activity ->
                    val asked = shadowOf(activity).nextStartedActivityForResult
                    activity.activityResultRegistry.dispatchResult(asked.requestCode, Activity.RESULT_OK, Intent().setData(uri))
                }
                until("the question") { there(how) }
                rule.onNodeWithTag(how).performClick()
            }
            choose(Uri.fromFile(File(dir, "gone.txt")), "private_copy")
            until("the message") { ShadowToast.getTextOfLatestToast() == app.getString(R.string.private_add_failed) }
            assertEquals(0, c.privateFiles.dir.list()!!.size)
            choose(here, "private_move")
            until("the file") { there("private_file_Salary.txt") }
            until("the message") { ShadowToast.getTextOfLatestToast() == app.getString(R.string.private_added) }
            assertTrue(!File(dir, "Salary.txt").exists())
        }
    }
}
