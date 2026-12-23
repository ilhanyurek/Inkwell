package com.office.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.core.docx.DocxReader
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** What can be done with the files in an archive. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class ArchiveScreenTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<OfficeApp>()
    private val c get() = app.container
    private val dir = File(app.cacheDir, "zips")
    private val fixtures = File(System.getProperty("user.dir"), "../core/src/test/resources/fixtures")

    @Before
    fun setUp(): Unit = runBlocking {
        dir.deleteRecursively()
        dir.mkdirs()
        c.settings.setTourSeen(true)
        c.recents.files.first().forEach { c.recents.remove(it.uri) }
        c.drafts.drafts.value.forEach { c.drafts.delete(it.key) }
        c.tabs.tabs.toList().forEach { c.tabs.close(it.id) }
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): File = File(dir, "Project.zip").also { f ->
        ZipOutputStream(f.outputStream()).use { z -> for ((name, data) in entries) { z.putNextEntry(ZipEntry(name)); z.write(data); z.closeEntry() } }
    }

    private fun open(file: File) = ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.fromFile(file)))

    private fun there(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun until(what: String, condition: () -> Boolean) = rule.waitUntil(what, 15_000) { rule.waitForIdle(); condition() }

    private fun back(s: ActivityScenario<MainActivity>) = s.onActivity { it.onBackPressedDispatcher.onBackPressed() }

    @Test
    fun filesOfTheSameNameStayApart() {
        open(zip("2025/notes.txt" to "last year".toByteArray(), "2026/notes.txt" to "this year".toByteArray())).use { s ->
            for ((folder, text) in listOf("2025" to "last year", "2026" to "this year")) {
                until("the folder") { there("archive_entry_$folder") }
                rule.onNodeWithTag("archive_entry_$folder").performClick()
                until("the file") { there("archive_entry_notes.txt") }
                rule.onNodeWithTag("archive_entry_notes.txt").performClick()
                until(text) { shown(text) }
                back(s)
                until("the archive") { there("archive_entry_notes.txt") }
                back(s)
            }
        }
        // Both copies are there, each with its own content.
        val copies = File(app.cacheDir, "archives").walk().filter { it.name == "notes.txt" }.map { it.readText() }.toSet()
        assertEquals(setOf("last year", "this year"), copies)
    }

    @Test
    fun withOneFileAtATimeBackStillLeadsToTheArchive() {
        runBlocking { c.settings.setKeepFilesOpen(false) }
        try {
            open(zip("Reports/notes.txt" to "in the archive".toByteArray(), "b.txt" to "b".toByteArray())).use { s ->
                until("the setting") { c.tabs.singleFile }
                until("the folder") { there("archive_entry_Reports") }
                rule.onNodeWithTag("archive_entry_Reports").performClick()
                rule.onNodeWithTag("archive_entry_notes.txt").performClick()
                until("the text") { shown("in the archive") }
                back(s)
                // In the folder that was open, and the file is closed.
                until("the archive") { there("archive_entry_notes.txt") }
                assertEquals(1, c.tabs.tabs.size)
            }
        } finally {
            runBlocking { c.settings.setKeepFilesOpen(true) }
        }
    }

    @Test
    fun aDocumentIsSavedBesideTheArchive() {
        val archive = zip("report.docx" to File(fixtures, "report.docx").readBytes())
        val before = archive.readBytes()
        open(archive).use { s ->
            until("the file") { there("archive_entry_report.docx") }
            rule.onNodeWithTag("archive_entry_report.docx").performClick()
            until("the document") { there("document_text") && shown(app.getString(R.string.archive_copy_banner)) }
            rule.onNodeWithTag("document_text").performTextInput("New ")
            rule.waitForIdle()
            rule.onNodeWithContentDescription(app.getString(R.string.action_save)).performClick()
            rule.waitForIdle()
            var ask: Intent? = null
            s.onActivity { ask = shadowOf(it).nextStartedActivity }
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, ask!!.action)
            assertEquals("report.docx", ask!!.getStringExtra(Intent.EXTRA_TITLE))
            val target = File(dir, "report.docx").apply { createNewFile() }
            s.onActivity { shadowOf(it).receiveResult(ask, Activity.RESULT_OK, Intent().setData(Uri.fromFile(target))) }
            until("the new file") { target.length() > 0 && !c.tabs.isDirty(c.tabs.selectedId!!) }
            assertTrue(DocxReader.read(target.inputStream()).plainText.startsWith("New "))
            assertTrue(!shown(app.getString(R.string.archive_copy_banner)))
        }
        assertArrayEquals(before, archive.readBytes())
        // The copy that was opened first is no file of the user's.
        assertEquals(listOf("report.docx", "Project.zip"), runBlocking { c.recents.files.first() }.map { it.name })
        assertTrue(runBlocking { c.recents.files.first() }.none { "/archives/" in it.uri.toString() })
    }

    @Test
    fun picturesGoToAnotherApp() {
        val photo = byteArrayOf(1, 2, 3)
        open(zip("photo.jpg" to photo)).use { s ->
            shadowOf(android.webkit.MimeTypeMap.getSingleton()).addExtensionMimeTypeMapping("jpg", "image/jpeg")
            until("the picture") { there("archive_entry_photo.jpg") }
            rule.onNodeWithTag("archive_entry_photo.jpg").performClick()
            var view: Intent? = null
            until("another app") { s.onActivity { view = view ?: shadowOf(it).nextStartedActivity }; view != null }
            val sent = view!!.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) ?: view!!
            assertEquals(Intent.ACTION_VIEW, sent.action)
            assertEquals("image/jpeg", sent.type)
            assertEquals("an address other apps may read", "content", sent.data!!.scheme)
            assertArrayEquals(photo, app.contentResolver.openInputStream(sent.data!!)!!.use { it.readBytes() })
        }
    }

    @Test
    fun aPasswordIsAskedForOnce() {
        val file = File(dir, "Locked.zip").apply { writeBytes(File(fixtures, "zip/locked.zip").readBytes()) }
        open(file).use { s ->
            until("the file") { there("archive_entry_a.txt") }
            rule.onNodeWithTag("archive_entry_a.txt").performClick()
            until("the card") { there("tool_file_password") }
            rule.onNodeWithTag("tool_locked_file").assertIsDisplayed()
            rule.onNodeWithTag("tool_file_password").performTextInput("wrong")
            rule.onNodeWithTag("tool_file_unlock").performClick()
            until("the refusal") { shown(app.getString(R.string.pdf_password_wrong)) }
            rule.onNodeWithTag("tool_file_password").performTextInput("pass word")
            rule.onNodeWithTag("tool_file_unlock").performClick()
            until("the text") { shown("secret words") }
            back(s)
            until("the archive") { there("archive_entry_b.txt") }
            rule.onNodeWithTag("archive_entry_b.txt").performClick()
            until("the other text") { c.tabs.title(c.tabs.selectedId!!) == "b.txt" }
        }
    }
}
