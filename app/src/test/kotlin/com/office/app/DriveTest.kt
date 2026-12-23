package com.office.app

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.data.FileInfo
import com.office.app.data.FileUnreachableException
import com.office.app.data.GoogleDrive
import com.office.app.tools.PdfOps
import com.office.app.ui.tools.Picked
import com.office.app.ui.tools.ToolError
import com.office.app.ui.tools.WorkingCopies
import com.office.core.FileKind
import com.office.core.docx.DocxReader
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Files in Google Drive: Google's own documents as copies, files that cannot be fetched, and the ways to Drive and back. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class DriveTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<OfficeApp>()
    private val c get() = app.container
    private val dir = File(app.cacheDir, "drive")
    private val fixtures = File(System.getProperty("user.dir"), "../core/src/test/resources/fixtures")
    private lateinit var drive: StandInDocuments

    @Before
    fun setUp(): Unit = runBlocking {
        dir.deleteRecursively()
        dir.mkdirs()
        drive = StandInDocuments.start(dir, DRIVE)
        c.settings.setTourSeen(true)
        c.recents.files.first().forEach { c.recents.remove(it.uri) }
        c.tabs.tabs.toList().forEach { c.tabs.close(it.id) }
    }

    @After
    fun tearDown() = c.tabs.tabs.toList().forEach { c.tabs.close(it.id) }

    private fun put(name: String, fixture: String): Uri {
        File(fixtures, fixture).copyTo(File(dir, name), overwrite = true)
        return StandInDocuments.document(name, DRIVE)
    }

    private fun install() = shadowOf(app.packageManager).installPackage(
        PackageInfo().apply {
            packageName = APP
            applicationInfo = ApplicationInfo().apply { packageName = APP; enabled = true; flags = ApplicationInfo.FLAG_INSTALLED }
        },
    )

    private fun start(uri: Uri? = null): ActivityScenario<MainActivity> =
        ActivityScenario.launch(if (uri == null) Intent(app, MainActivity::class.java) else Intent(Intent.ACTION_VIEW, uri, app, MainActivity::class.java))

    private fun waitFor(tag: String) = rule.waitUntil(15_000) {
        rule.waitForIdle()
        rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForText(text: String) = rule.waitUntil(15_000) {
        rule.waitForIdle()
        rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun ActivityScenario<MainActivity>.started(): Intent {
        var intent: Intent? = null
        rule.waitUntil(15_000) {
            rule.waitForIdle()
            onActivity { intent = shadowOf(it).nextStartedActivity }
            intent != null
        }
        return intent!!
    }

    private fun stream(intent: Intent): Uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)!!

    // --- reading and writing ----------------------------------------------------------------------

    @Test
    fun googleDocumentsAreReadAsCopies(): Unit = runBlocking {
        for ((name, fixture, kind) in listOf(
            Triple("Rapor.gdoc", "report.docx", FileKind.DOCUMENT),
            Triple("Bütçe v1.2.gsheet", "budget.xlsx", FileKind.SPREADSHEET),
            Triple("Sunum.gslides", "deck.pptx", FileKind.PRESENTATION),
        )) {
            val stored = Uri.encode(name)
            val uri = put(stored, fixture)
            val info = c.files.info(uri)
            assertEquals(name.substringBeforeLast('.') + "." + fixture.substringAfterLast('.'), info.name)
            assertEquals(kind, info.kind)
            assertTrue(info.converted)
            assertFalse("Drive cannot take it back", c.files.canWrite(uri))
            assertTrue(c.files.needsNewPlace(uri))
            assertTrue(c.files.isAway(uri))
            assertArrayEquals(name, File(fixtures, fixture).readBytes(), c.files.readBytes(uri))
            c.files.fetch(uri)
            assertFalse(c.files.isAway(uri))
            assertArrayEquals(name, File(fixtures, fixture).readBytes(), c.files.openDescriptor(uri).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() })
            val file = c.files.toHandOver(uri)
            assertEquals(info.name, File(file.path!!).name)
            assertArrayEquals(File(fixtures, fixture).readBytes(), File(file.path!!).readBytes())
            c.files.release(uri)
        }
    }

    @Test
    fun otherGoogleFilesComeAsWhatCanBeShown(): Unit = runBlocking {
        val drawing = c.files.info(put("Plan.gdraw", "form.pdf"))
        assertEquals("Plan.pdf", drawing.name)
        assertEquals(FileKind.PDF, drawing.kind)
        // Drive does not say what it can hand out: the usual format is tried.
        drive.exports = arrayOf()
        assertEquals(FileKind.DOCUMENT, c.files.info(put("Mektup.gdoc", "report.docx")).kind)
        drive.exports = arrayOf("application/pdf", "application/vnd.oasis.opendocument.text")
        val odt = c.files.info(put("Not.gdoc", "report.odt"))
        assertEquals("Not.odt", odt.name)
        assertEquals("application/vnd.oasis.opendocument.text", odt.mimeType)
        assertFalse("an ordinary file is what it is", c.files.info(put("a.docx", "report.docx")).converted)
    }

    @Test
    fun anOpenFileIsFetchedOnce(): Unit = runBlocking {
        val uri = put("a.docx", "report.docx")
        c.files.info(uri)
        assertEquals("knowing its name does not read it", 0, drive.reads)
        c.files.fetch(uri)
        repeat(3) { c.files.readBytes(uri) }
        c.files.openDescriptor(uri).close()
        assertEquals(1, drive.reads)
        // What is saved goes to Drive, and is what is read from then on.
        c.files.writeBytes(uri, "new".toByteArray())
        assertEquals("new", File(dir, "a.docx").readText())
        assertEquals("new", String(c.files.readBytes(uri)))
        assertEquals(1, drive.reads)
        c.files.release(uri)
        File(dir, "a.docx").writeText("changed on the computer")
        assertEquals("changed on the computer", String(c.files.readBytes(uri)))
        assertTrue(File(app.cacheDir, "online").list().orEmpty().isEmpty())
    }

    @Test
    fun aGoogleDocumentStaysInDriveWhenItsCopyGoesToThePrivateFolder() {
        val doc = put("Rapor.gdoc", "report.docx")
        val file = put("budget.xlsx", "budget.xlsx")
        c.privateFiles.dir.listFiles()!!.forEach { c.privateFiles.delete(it) }
        // Tabs are asked on the main thread, so that one must be free meanwhile.
        val adding = c.appScope.async { c.privateFiles.add(listOf(doc, file), move = true) }
        val end = System.currentTimeMillis() + 10_000
        while (!adding.isCompleted) {
            assertTrue("the files", System.currentTimeMillis() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        val done = runBlocking { adding.await() }
        assertEquals("nothing failed, one original stayed", 0 to 1, done.failed to done.stayed)
        assertEquals(setOf("Rapor.docx", "budget.xlsx"), c.privateFiles.files.value.map { it.name }.toSet())
        assertTrue(File(dir, "Rapor.gdoc").exists())
        assertFalse(File(dir, "budget.xlsx").exists())
        c.privateFiles.dir.listFiles()!!.forEach { c.privateFiles.delete(it) }
    }

    @Test
    fun pdfsOfDriveAreMerged(): Unit = runBlocking {
        val dir = File(app.cacheDir, "tools/drive").apply { mkdirs() }
        val copies = WorkingCopies(c.files, dir)
        val picked = listOf(put("a.pdf", "form.pdf"), put("Plan.gdraw", "form.pdf")).map { Picked(it, c.files.info(it).name, null) }
        val whole = File(dir, "whole.pdf")
        PdfOps.merge(picked.map { copies.of(it).file }, whole)
        val pages = com.tom_roush.pdfbox.pdmodel.PDDocument.load(File(fixtures, "form.pdf")).use { it.numberOfPages }
        assertEquals(2 * pages, com.tom_roush.pdfbox.pdmodel.PDDocument.load(whole).use { it.numberOfPages })
        // One that cannot be read says so.
        drive.offline = true
        val error = runCatching { copies.of(Picked(put("b.pdf", "form.pdf"), "b.pdf", null)) }.exceptionOrNull()
        assertEquals(R.string.error_cannot_open, (error as? ToolError)?.message0)
        dir.deleteRecursively()
    }

    @Test
    fun withoutAConnectionTheFileStaysInTheList(): Unit = runBlocking {
        val uri = put("a.docx", "report.docx")
        c.recents.record(c.files.info(uri))
        drive.offline = true
        assertTrue(runCatching { c.files.fetch(uri) }.exceptionOrNull() is FileUnreachableException)
        assertEquals(listOf(uri), c.recents.files.first().map { it.uri })
        assertTrue(File(app.cacheDir, "online").list().orEmpty().isEmpty())
        drive.offline = false
        c.files.fetch(uri)
        c.files.release(uri)
    }

    @Test
    fun filesInTheListAreNotFetchedForTheirPicture(): Unit = runBlocking {
        val uri = put("a.docx", "report.docx")
        val info = c.files.info(uri)
        c.recents.record(info)
        val entry = c.recents.files.first().first { it.uri == uri }
        assertNull(c.thumbnails.get(entry))
        assertEquals(0, drive.reads)
        c.files.fetch(uri)
        assertTrue("once it is open, its picture is made", c.thumbnails.get(entry) != null)
        assertEquals(1, drive.reads)
        c.files.release(uri)
    }

    // --- on the screen ----------------------------------------------------------------------------

    @Test
    fun aFileThatCannotBeFetchedIsTriedAgain() {
        val uri = put("Rapor.docx", "report.docx")
        drive.offline = true
        start(uri).use {
            waitFor("file_unreachable")
            rule.onNodeWithText("Rapor.docx").assertIsDisplayed()
            rule.onNodeWithText(GoogleDrive.NAME, substring = true).assertIsDisplayed()
            rule.onNodeWithTag("file_retry").performClick()
            waitFor("file_unreachable")
            drive.offline = false
            rule.onNodeWithTag("file_retry").performClick()
            waitFor("document_text")
            assertEquals("Rapor.docx", c.tabs.title(c.tabs.selectedId!!))
        }
    }

    @Test
    fun aGoogleDocumentIsSavedAsANewFile() {
        val uri = put("Rapor.gdoc", "report.docx")
        start(uri).use { s ->
            waitFor("document_text")
            waitForText(app.getString(R.string.drive_copy_banner))
            rule.onNodeWithTag("document_text").performTextInput("Yeni ")
            rule.waitForIdle()
            rule.onNodeWithContentDescription(app.getString(R.string.action_save)).performClick()
            val ask = s.started()
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, ask.action)
            assertEquals("Rapor.docx", ask.getStringExtra(Intent.EXTRA_TITLE))
            assertEquals(FileKind.DOCUMENT.primaryMime, ask.type)
            // Saved next to it: from now on that is the file of the tab.
            File(dir, "Rapor.docx").createNewFile()
            val new = StandInDocuments.document("Rapor.docx", DRIVE)
            s.onActivity { shadowOf(it).receiveResult(ask, Activity.RESULT_OK, Intent().setData(new)) }
            rule.waitUntil(15_000) { rule.waitForIdle(); !c.tabs.isDirty(c.tabs.selectedId!!) && c.tabs.tabs.single().file == new }
            assertTrue(DocxReader.read(File(dir, "Rapor.docx").inputStream()).plainText.startsWith("Yeni "))
            assertArrayEquals("the Google document is not touched", File(fixtures, "report.docx").readBytes(), File(dir, "Rapor.gdoc").readBytes())
            rule.onNodeWithText(app.getString(R.string.drive_copy_banner)).assertDoesNotExist()
        }
    }

    @Test
    fun theDrivePageOpensFilesAndPutsThemThere() {
        install()
        val uri = put("Rapor.docx", "report.docx")
        start().use { s ->
            waitFor("quick_drive")
            rule.onNodeWithTag("quick_drive").performScrollTo().performClick()
            waitFor("drive_screen")
            rule.onNodeWithTag("drive_put").performClick()
            val choose = s.started()
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, choose.action)
            assertTrue(choose.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
            val phone = File(app.cacheDir, "phone").apply { mkdirs() }
            File(fixtures, "budget.xlsx").copyTo(File(phone, "budget.xlsx"), overwrite = true)
            StandInDocuments.start(phone)
            val chosen = StandInDocuments.document("budget.xlsx")
            s.onActivity { shadowOf(it).receiveResult(choose, Activity.RESULT_OK, Intent().setData(chosen)) }
            val put = s.started()
            assertEquals(APP, put.`package`)
            assertEquals(Intent.ACTION_SEND, put.action)
            assertEquals(FileKind.SPREADSHEET.primaryMime, put.type)
            assertEquals(chosen, stream(put))
            assertNotEquals(0, put.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)

            rule.onNodeWithTag("drive_open").performClick()
            val open = s.started()
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, open.action)
            assertFalse("Google documents are to be seen, too", open.categories.orEmpty().contains(Intent.CATEGORY_OPENABLE))
            s.onActivity { shadowOf(it).receiveResult(open, Activity.RESULT_OK, Intent().setData(uri)) }
            waitFor("document_text")
            assertEquals(uri, c.tabs.tabs.single().uri)
        }
    }

    @Test
    fun withoutTheDriveAppItsPageSaysSo() {
        start().use {
            waitFor("search_field")
            rule.onNodeWithTag("quick_drive").assertDoesNotExist()
            rule.onNodeWithTag("search_field").performTextInput("google")
            waitFor("search_results")
            rule.onNodeWithText(GoogleDrive.NAME).performClick()
            waitFor("drive_missing")
            rule.onNodeWithTag("drive_get").assertIsDisplayed()
            rule.onNodeWithTag("drive_open").assertDoesNotExist()
        }
    }

    @Test
    fun whatIsOnTheScreenGoesToDrive() {
        install()
        val f = File(app.cacheDir, "Mektup.docx").also { File(fixtures, "report.docx").copyTo(it, overwrite = true) }
        start(Uri.fromFile(f)).use { s ->
            waitFor("document_text")
            rule.onNodeWithTag("document_text").performTextInput("Taslak ")
            rule.waitForIdle()
            rule.onNodeWithTag("menu_more").performClick()
            waitFor("menu_drive")
            rule.onNodeWithTag("menu_drive").performScrollTo().performClick()
            val put = s.started()
            assertEquals(APP, put.`package`)
            assertEquals(FileKind.DOCUMENT.primaryMime, put.type)
            val sent = app.contentResolver.openInputStream(stream(put))!!.use { it.readBytes() }
            assertTrue("with the changes that are not saved", DocxReader.read(sent.inputStream()).plainText.startsWith("Taslak "))
            assertArrayEquals("the file itself waits for Save", File(fixtures, "report.docx").readBytes(), f.readBytes())
            assertTrue(c.tabs.isDirty(c.tabs.selectedId!!))
        }
    }

    @Test
    fun filesOfDriveAreListedOnItsPage(): Unit = runBlocking {
        install()
        c.recents.record(FileInfo(Uri.parse("content://x/1"), "phone.txt", 1, "text/plain", FileKind.TEXT))
        c.recents.record(c.files.info(put("Rapor.docx", "report.docx")))
        start().use {
            waitFor("quick_drive")
            rule.onNodeWithTag("quick_drive").performScrollTo().performClick()
            waitFor("drive_screen")
            waitForText("Rapor.docx")
            rule.onNodeWithTag("drive_screen").assertIsDisplayed()
            rule.onAllNodes(hasText("phone.txt") and androidx.compose.ui.test.hasAnyAncestor(hasTestTag("drive_screen"))).fetchSemanticsNodes().let { assertEquals(0, it.size) }
        }
    }

    private companion object {
        const val APP = "com.google.android.apps.docs"
        const val DRIVE = "com.google.android.apps.docs.storage"
    }
}
