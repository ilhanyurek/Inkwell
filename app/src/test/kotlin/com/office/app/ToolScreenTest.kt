package com.office.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.tools.PdfOps
import com.office.app.ui.pdf.PageText
import com.office.app.ui.tools.ToolId
import com.office.app.ui.tools.pieces
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.CountDownLatch

/** The page of a tool: choosing files, their passwords, stopping, and what becomes of the result. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi", shadows = [PdfBoxRenderer::class, PdfBoxRenderer.Page::class])
class ToolScreenTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<OfficeApp>()
    private val c get() = app.container
    private val dir = File(app.cacheDir, "documents")
    private val form = File(System.getProperty("user.dir"), "../core/src/test/resources/fixtures/form.pdf")
    private lateinit var documents: StandInDocuments
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun setUp(): Unit = runBlocking {
        dir.deleteRecursively()
        dir.mkdirs()
        documents = StandInDocuments.start(dir)
        c.settings.setTourSeen(true)
        c.recents.files.first().forEach { c.recents.remove(it.uri) }
        c.tabs.tabs.toList().forEach { c.tabs.close(it.id) }
    }

    @After
    fun tearDown() { if (::scenario.isInitialized) scenario.close() }

    private fun put(name: String, from: File = form): Uri {
        from.copyTo(File(dir, name), overwrite = true)
        return StandInDocuments.document(name)
    }

    private fun locked(name: String, password: String): Uri {
        runBlocking { PdfOps.protect(form, password, allowPrint = true, allowCopy = true, allowEdit = true, File(dir, name)) }
        return StandInDocuments.document(name)
    }

    private fun there(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(tag: String) = rule.waitUntil(20_000) { rule.waitForIdle(); there(tag) }

    private fun waitForText(text: String) = rule.waitUntil(20_000) {
        rule.waitForIdle()
        rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun open(tool: ToolId) {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor("tab_tools")
        rule.onNodeWithTag("tab_tools").performClick()
        waitFor("tools_grid")
        rule.onNodeWithTag("tools_grid").performScrollToNode(hasTestTag("tool_${tool.name}"))
        rule.onNodeWithTag("tool_${tool.name}").performClick()
        waitFor("tool_pick")
    }

    /** What was started last, with the number its result belongs to. */
    private fun started(): Pair<Intent, Int> {
        var found: Pair<Intent, Int>? = null
        rule.waitUntil(20_000) {
            rule.waitForIdle()
            scenario.onActivity { a -> found = shadowOf(a).nextStartedActivityForResult?.let { it.intent to it.requestCode } }
            found != null
        }
        return found!!
    }

    private fun answer(request: Pair<Intent, Int>, vararg uris: Uri) {
        val data = when (uris.size) {
            0 -> null
            1 -> Intent().setData(uris[0])
            else -> Intent().apply { clipData = android.content.ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } } }
        }
        scenario.onActivity { it.activityResultRegistry.dispatchResult(request.second, if (data == null) Activity.RESULT_CANCELED else Activity.RESULT_OK, data) }
        rule.waitForIdle()
    }

    private fun pick(vararg uris: Uri, by: String = "tool_pick") {
        rule.onNodeWithTag(by).performClick()
        answer(started(), *uris)
    }

    private fun run() {
        rule.waitUntil(20_000) { rule.waitForIdle(); runCatching { rule.onNodeWithTag("tool_run").assertIsEnabled() }.isSuccess }
        rule.onNodeWithTag("tool_run").performClick()
    }

    /** Where the system would put a file called [name]. */
    private fun place(name: String): Uri { File(dir, name).createNewFile(); return StandInDocuments.document(name) }

    @Test
    fun aResultIsKeptUntilItIsSaved() {
        open(ToolId.ROTATE)
        rule.onNodeWithTag("tool_run").assertIsNotEnabled()
        pick(put("form.pdf"))
        waitForText(app.getString(R.string.tool_page_count, 2))
        run()
        val first = started()
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, first.first.action)
        assertEquals("application/pdf", first.first.type)
        assertEquals("form-rotated.pdf", first.first.getStringExtra(Intent.EXTRA_TITLE))
        // The dialog is closed without a place: the work is not lost.
        answer(first)
        rule.onNodeWithTag("tool_save").assertIsDisplayed().performClick()
        // While the dialog is open Android ends the app and brings it back.
        val second = started()
        scenario.recreate()
        waitFor("tool_save")
        val saved = place("Turned.pdf")
        answer(second, saved)
        waitForText(app.getString(R.string.tool_saved_to, "Turned.pdf"))
        PDDocument.load(File(dir, "Turned.pdf")).use { doc -> assertEquals(listOf(90, 90), doc.pages.map { it.rotation }) }
    }

    @Test
    fun aPlaceThatCannotBeWrittenLeavesTheResultToBeSavedElsewhere() {
        open(ToolId.FLATTEN)
        pick(put("form.pdf"))
        run()
        documents.offline = true
        answer(started(), place("Away.pdf"))
        waitFor("tool_save")
        rule.onNodeWithText(app.getString(R.string.error_save_failed)).assertIsDisplayed()
        documents.offline = false
        assertFalse("no empty file stays", File(dir, "Away.pdf").run { exists() && length() > 0 })
        rule.onNodeWithTag("tool_save").performClick()
        answer(started(), place("Here.pdf"))
        waitForText(app.getString(R.string.tool_saved_to, "Here.pdf"))
        assertTrue(File(dir, "Here.pdf").length() > 500)
    }

    @Test
    fun aFileThatHasChangedIsReadAgain() {
        open(ToolId.DELETE_PAGES)
        val uri = put("Plan.pdf")
        pick(uri)
        waitForText(app.getString(R.string.tool_page_count, 2))
        PDDocument().use { doc -> repeat(5) { doc.addPage(PDPage()) }; doc.save(File(dir, "Plan.pdf")) }
        rule.onNodeWithText(app.getString(R.string.tool_change_file)).performClick()
        answer(started(), uri)
        waitForText(app.getString(R.string.tool_page_count, 5))
        rule.onNodeWithTag("tool_pages").performTextInput("2-4")
        run()
        val request = started()
        assertEquals("Plan-edited.pdf", request.first.getStringExtra(Intent.EXTRA_TITLE))
        answer(request, place("Rest.pdf"))
        waitFor("tool_result")
        PDDocument.load(File(dir, "Rest.pdf")).use { assertEquals(2, it.numberOfPages) }
    }

    @Test
    fun everyProtectedFileAsksForItsOwnPassword() {
        open(ToolId.MERGE)
        pick(put("Open.pdf"), locked("First.pdf", "one"), locked("Second.pdf", "two"))
        waitFor("tool_locked_file")
        rule.onNodeWithTag("tool_locked_file").assertTextContains("First.pdf")
        rule.onNodeWithTag("tool_run").assertIsNotEnabled()
        rule.onNodeWithTag("tool_file_password").performTextInput("two")
        rule.onNodeWithTag("tool_file_unlock").performClick()
        waitForText(app.getString(R.string.pdf_password_wrong))
        rule.onNodeWithTag("tool_locked_file").assertTextContains("First.pdf")
        rule.onNodeWithTag("tool_file_password").performTextInput("one")
        rule.onNodeWithTag("tool_file_unlock").performClick()
        rule.waitUntil(20_000) { rule.waitForIdle(); rule.onAllNodes(hasTestTag("tool_locked_file") and hasText("Second.pdf")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("tool_file_password").performTextInput("two")
        rule.onNodeWithTag("tool_file_unlock").performClick()
        run()
        answer(started(), place("All.pdf"))
        waitForText(app.getString(R.string.tool_merge_no_password))
        PDDocument.load(File(dir, "All.pdf")).use { assertEquals(6, it.numberOfPages) }
    }

    @Test
    fun aProtectedFileStaysProtected() {
        open(ToolId.SPLIT)
        pick(locked("Contract.pdf", "çok gizli"))
        waitFor("tool_file_password")
        rule.onNodeWithTag("tool_file_password").performTextInput("çok gizli")
        rule.onNodeWithTag("tool_file_unlock").performClick()
        waitForText(app.getString(R.string.tool_page_count, 2))
        rule.onNodeWithTag("tool_pages").performTextInput("2")
        run()
        answer(started(), place("Part.pdf"))
        waitFor("tool_result")
        val part = File(dir, "Part.pdf")
        assertTrue(runCatching { PDDocument.load(part).close() }.exceptionOrNull() is InvalidPasswordException)
        PDDocument.load(part, "çok gizli").use { doc ->
            assertEquals(1, doc.numberOfPages)
            assertTrue("Ankara" in PageText().read(doc, 0))
        }
    }

    @Test
    fun aSinglePictureIsSavedAsAPicture() {
        PDDocument().use { doc -> doc.addPage(PDPage()); doc.save(File(dir, "Poster.pdf")) }
        open(ToolId.PDF_TO_IMAGES)
        pick(StandInDocuments.document("Poster.pdf"))
        run()
        val request = started()
        assertEquals("image/jpeg", request.first.type)
        assertEquals("Poster-1.jpg", request.first.getStringExtra(Intent.EXTRA_TITLE))
        answer(request, place("Poster-1.jpg"))
        waitFor("tool_result")
        assertEquals(0xFF.toByte(), File(dir, "Poster-1.jpg").readBytes()[0])
    }

    @Test
    fun severalResultsGoIntoAFolder() {
        open(ToolId.PDF_TO_IMAGES)
        pick(put("form.pdf"))
        run()
        val request = started()
        assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, request.first.action)
        File(dir, "Pictures").mkdirs()
        answer(request, StandInDocuments.tree())
        waitForText(app.getString(R.string.tool_files_saved, 2))
        assertTrue(File(dir, "form-1.jpg").length() > 0 && File(dir, "form-2.jpg").length() > 0)
    }

    @Test
    fun workCanBeStopped() {
        val pictures = listOf("a.png", "b.png").map { name ->
            File(dir, name).outputStream().use { android.graphics.Bitmap.createBitmap(40, 30, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            StandInDocuments.document(name)
        }
        open(ToolId.IMAGES_TO_PDF)
        pick(*pictures.toTypedArray())
        waitForText("b.png")
        val held = CountDownLatch(1)
        documents.hold = held
        run()
        waitFor("tool_stop")
        rule.onNodeWithTag("tool_stop").performClick()
        waitFor("tool_run")
        documents.hold = null
        held.countDown()
        Thread.sleep(300)
        rule.waitForIdle()
        assertTrue("it did stop", there("tool_run"))
        assertFalse(there("tool_error"))
        // And can be started again.
        run()
        answer(started(), place("Album.pdf"))
        waitFor("tool_result")
        PDDocument.load(File(dir, "Album.pdf")).use { assertEquals(2, it.numberOfPages) }
    }

    @Test
    fun marginsMayHaveACommaAndMustLeaveSomething() {
        open(ToolId.CROP)
        pick(put("form.pdf"))
        waitFor("tool_crop_0")
        rule.onNodeWithTag("tool_crop_0").performTextReplacement("12,5")
        rule.onNodeWithTag("tool_run").assertIsEnabled()
        rule.onNodeWithTag("tool_crop_1").performTextReplacement("1,2,3")
        rule.onNodeWithTag("tool_run").assertIsNotEnabled()
        rule.onNodeWithTag("tool_crop_1").performTextReplacement("900")
        run()
        waitForText(app.getString(R.string.tool_crop_nothing_left))
        rule.onNodeWithTag("tool_crop_1").performTextReplacement("0")
        run()
        answer(started(), place("Cut.pdf"))
        waitFor("tool_result")
        PDDocument.load(File(dir, "Cut.pdf")).use { doc -> assertEquals(12.5f * 72 / 25.4f, doc.getPage(0).run { cropBox.lowerLeftX - mediaBox.lowerLeftX }, 0.1f) }
    }

    @Test
    fun pagesAreArranged() {
        open(ToolId.ORGANIZE)
        pick(put("form.pdf"))
        waitFor("tool_page_menu_1")
        fun menu(page: Int, entry: Int) {
            rule.onNodeWithTag("tool_page_menu_$page").performClick()
            waitForText(app.getString(entry))
            rule.onNodeWithText(app.getString(entry)).performClick()
            rule.waitForIdle()
        }
        menu(1, R.string.tool_move_up)
        menu(0, R.string.tool_rotate_right)
        menu(1, R.string.tool_insert_blank)
        menu(0, R.string.tool_duplicate)
        run()
        answer(started(), place("Order.pdf"))
        waitFor("tool_result")
        PDDocument.load(File(dir, "Order.pdf")).use { doc ->
            assertEquals(listOf(90, 90, 0, 0), doc.pages.map { it.rotation })
            assertEquals(listOf(true, true, false, false), (0..3).map { "Ankara" in PageText().read(doc, it) })
            assertEquals("", PageText().read(doc, 3).trim())
        }
    }

    @Test
    fun comparingShowsWhatHasChangedAndGoesBackToTheFiles() {
        val changed = File(dir, "Changed.pdf")
        runBlocking { PdfOps.watermark(form, "TASLAK", 40f, 1f, 0f, 0, changed) }
        open(ToolId.COMPARE)
        pick(put("form.pdf"), StandInDocuments.document("Changed.pdf"), put("Third.pdf"))
        waitForText("Changed.pdf")
        assertTrue("only two are compared", rule.onAllNodes(hasText("Third.pdf", substring = true)).fetchSemanticsNodes().isEmpty())
        run()
        waitForText(app.getString(R.string.tool_compare_summary, 2, 0))
        assertEquals(2, rule.onAllNodes(hasText("+ TASLAK")).fetchSemanticsNodes().size)
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitForText("Changed.pdf")
        rule.onNodeWithTag("tool_run").assertIsEnabled()
    }

    @Test
    fun aDamagedFileIsNamedAtOnce() {
        File(dir, "Broken.pdf").writeText("%PDF-1.4 and no more")
        open(ToolId.COMPRESS)
        pick(StandInDocuments.document("Broken.pdf"))
        waitFor("tool_error")
        rule.onNodeWithTag("tool_error").performScrollTo().assertTextContains(app.getString(R.string.tool_file_unreadable, "Broken.pdf"))
    }

    @Test
    fun longTextsAreShownInPiecesThatHaveEveryLine() {
        val text = (1..3000).joinToString("\n") { if (it % 50 == 0) "" else "Line $it of a long text" }
        val parts = pieces(text)
        assertEquals(text, parts.joinToString("\n"))
        assertTrue(parts.size > 10 && parts.all { it.length <= 2100 })
        assertEquals(listOf("one line"), pieces("one line"))
        val long = "x".repeat(5000)
        assertEquals(listOf("a", long, "b"), pieces("a\n$long\nb"))
    }
}
