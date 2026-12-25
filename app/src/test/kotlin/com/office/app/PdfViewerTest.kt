package com.office.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Reading a PDF in the running app: enlarging, links, forms, search, hiding text and files with a password. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi", shadows = [PdfBoxRenderer::class, PdfBoxRenderer.Page::class])
class PdfViewerTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<OfficeApp>()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var file: File

    @Before
    fun start() {
        runBlocking { app.container.settings.setTourSeen(true) }
        file = File(app.cacheDir, "exports/report.pdf").apply { parentFile!!.mkdirs() }
        document(file)
    }

    @After
    fun end() { if (::scenario.isInitialized) scenario.close() }

    /** Four pages, the second one turned, with links, a form and a word to look for. */
    private fun document(target: File, password: String? = null) = PDDocument().use { doc ->
        val pages = List(4) { PDPage(PDRectangle(400f, 600f)).also(doc::addPage) }
        fun write(page: Int, y: Float, text: String) = PDPageContentStream(doc, pages[page], PDPageContentStream.AppendMode.APPEND, true).use { cs ->
            cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 14f); cs.newLineAtOffset(40f, y); cs.showText(text); cs.endText()
        }
        write(0, 550f, "Yearly report")
        write(0, 500f, "See the last page")
        write(0, 460f, "www.example.org")
        write(1, 550f, "The budget grows")
        write(2, 40f, "A small budget at the very end")
        write(3, 300f, "Secret number 4711")
        pages[1].rotation = 90
        pages[0].annotations = listOf(
            PDAnnotationLink().apply { rectangle = PDRectangle(40f, 495f, 120f, 20f); destination = PDPageXYZDestination().apply { page = pages[3]; top = 320 } },
            PDAnnotationLink().apply { rectangle = PDRectangle(40f, 455f, 120f, 20f); action = PDActionURI().apply { uri = "https://www.example.org/a" } },
        )
        val form = PDAcroForm(doc)
        doc.documentCatalog.acroForm = form
        form.defaultResources = PDResources().apply { put(com.tom_roush.pdfbox.cos.COSName.getPDFName("Helv"), PDType1Font.HELVETICA) }
        form.defaultAppearance = "/Helv 12 Tf 0 g"
        val name = PDTextField(form).apply { partialName = "name"; widgets[0].apply { rectangle = PDRectangle(40f, 380f, 200f, 24f); page = pages[0] } }
        val box = PDCheckBox(form).apply {
            partialName = "agree"
            widgets[0].apply {
                rectangle = PDRectangle(40f, 330f, 24f, 24f); page = pages[0]
                appearance = com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary().apply {
                    cosObject.setItem(com.tom_roush.pdfbox.cos.COSName.N, com.tom_roush.pdfbox.cos.COSDictionary().apply {
                        for (s in listOf("Yes", "Off")) setItem(com.tom_roush.pdfbox.cos.COSName.getPDFName(s), com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream(doc).apply { bBox = PDRectangle(24f, 24f) }.cosObject)
                    })
                }
                setAppearanceState("Off")
            }
        }
        pages[0].annotations = pages[0].annotations + name.widgets + box.widgets
        form.fields = listOf(name, box)
        name.value = "Ada"
        if (password != null) doc.protect(StandardProtectionPolicy("owner", password, AccessPermission()).apply { encryptionKeyLength = 128 })
        doc.save(target)
    }

    private fun open(wait: String = "pdf_page_0") {
        scenario = ActivityScenario.launch(Intent(app, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(file), "application/pdf"))
        wait(wait)
        if (wait == "pdf_page_0") wait("pdf_form_ready")
    }

    private fun there(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun wait(tag: String) = until { there(tag) }
    private fun until(condition: () -> Boolean) = rule.waitUntil(15_000) { rule.waitForIdle(); condition() }
    private fun click(tag: String) { wait(tag); rule.onAllNodesWithTag(tag).onFirst().performClick(); rule.waitForIdle() }
    private fun clickText(id: Int) {
        val text = app.getString(id)
        until { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithText(text).onFirst().performClick()
        rule.waitForIdle()
    }
    private fun clickLabel(id: Int) { rule.onAllNodesWithContentDescription(app.getString(id)).onFirst().performClick(); rule.waitForIdle() }
    private fun menu(id: Int) { clickLabel(R.string.action_more); clickText(id) }

    /** Where a page is in the window, also what of it is outside. */
    private fun page(index: Int): Rect = rule.onNodeWithTag("pdf_page_$index").fetchSemanticsNode().let { Rect(it.positionInRoot, Offset(it.positionInRoot.x + it.size.width, it.positionInRoot.y + it.size.height)) }

    /** Touches count from the corner of what is seen of a page. */
    private fun seen(index: Int): Offset = rule.onNodeWithTag("pdf_page_$index").fetchSemanticsNode().boundsInRoot.topLeft

    /** The place [x], [y] points from the top left corner of a page, for touching it. */
    private fun at(index: Int, x: Float, y: Float): Offset = page(index).let { it.topLeft + Offset(it.width * x / 400f, it.height * y / 600f) } - seen(index)

    private fun touch(index: Int, x: Float, y: Float) {
        val p = at(index, x, y)
        rule.onNodeWithTag("pdf_page_$index").performTouchInput { click(p) }
        rule.waitForIdle()
    }

    private fun save() {
        clickLabel(R.string.action_save)
        until { rule.onAllNodesWithContentDescription(app.getString(R.string.action_save)).fetchSemanticsNodes().isEmpty() }
    }

    private fun fields(password: String = "") = PDDocument.load(file, password).use { doc -> doc.documentCatalog.acroForm.fields.associate { it.partialName to it.valueAsString } }

    /** The part of a page's picture, in points from its top left corner. */
    private fun ink(x: Int, y: Int, w: Int, h: Int): Int {
        // As the viewer shows it: the page's own picture has no form fields.
        val shown = file.parentFile!!.parentFile!!.walk().filter { it.name.startsWith("shown_") }.maxByOrNull { it.lastModified() } ?: return 0
        val pfd = android.os.ParcelFileDescriptor.open(shown, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
        return android.graphics.pdf.PdfRenderer(pfd).use { r ->
            r.openPage(0).use { p ->
                val b = Bitmap.createBitmap(800, 1200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
                p.render(b, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                (2 * y until 2 * (y + h)).sumOf { py -> (2 * x until 2 * (x + w)).count { px -> Color.red(b.getPixel(px, py)) < 128 } }
            }
        }
    }

    @Test
    fun formsAreSeenAndTickedByTouch() {
        open()
        assertTrue("the name is seen on the page", ink(42, 200, 60, 20) > 30)
        touch(0, 52f, 258f)
        until { rule.onAllNodesWithContentDescription(app.getString(R.string.action_save)).fetchSemanticsNodes().isNotEmpty() }
        save()
        assertEquals(mapOf("name" to "Ada", "agree" to "Yes"), fields())
        touch(0, 52f, 258f)
        until { rule.onAllNodesWithContentDescription(app.getString(R.string.action_save)).fetchSemanticsNodes().isNotEmpty() }
        save()
        assertEquals(mapOf("name" to "Ada", "agree" to "Off"), fields())
    }

    @Test
    fun aSignedFileIsNotOverwrittenWithoutAWord() {
        PDDocument.load(file).use { doc ->
            val form = doc.documentCatalog.acroForm
            val field = com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField(form)
            form.fields.add(field)
            field.setValue(com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.PDSignature().apply {
                setFilter(com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.PDSignature.FILTER_ADOBE_PPKLITE)
                contents = ByteArray(32) { 1 }
            })
            doc.save(file)
        }
        val before = file.readBytes()
        open()
        touch(0, 52f, 258f)
        changed()
        clickLabel(R.string.action_save)
        wait("signed_copy")
        assertTrue("nothing is written before the answer", before.contentEquals(file.readBytes()))
        click("signed_save")
        until { rule.onAllNodesWithContentDescription(app.getString(R.string.action_save)).fetchSemanticsNodes().isEmpty() }
        assertEquals("Yes", fields()["agree"])
        touch(0, 52f, 258f)
        changed()
        save()
        assertEquals("the question comes only once", "Off", fields()["agree"])
    }

    @Test
    fun linksLeadToTheirPlace() {
        open()
        touch(0, 80f, 95f)
        until { there("pdf_page_3") }
        // The place 280 points down the last page is at the top, or as near as the end of the file allows.
        assertTrue("page 3 at ${page(3)}", page(3).top < page(3).height * 0.6f)
        rule.onNodeWithTag("pdf_page_3").assertExists()
    }

    @Test
    fun addressesAreShownBeforeTheyAreOpened() {
        open()
        touch(0, 80f, 135f)
        wait("link_address")
        rule.onAllNodes(hasText("https://www.example.org/a")).onFirst().assertExists()
        click("link_open")
        val intent = shadowOf(app).nextStartedActivity ?: scenario.let { var i: Intent? = null; it.onActivity { a -> i = shadowOf(a).nextStartedActivity }; i }
        assertEquals("https://www.example.org/a", intent?.dataString)
        assertFalse(there("link_address"))
    }

    @Test
    fun enlargingKeepsThePlaceUnderTheFingers() {
        open()
        val before = page(0)
        val at = Offset(before.width * 0.7f, before.height * 0.4f)
        val spot = before.topLeft + at
        fun check(what: String, tolerance: Float = 3f) {
            val now = page(0)
            assertEquals("$what: from the left", 0.7f * now.width, spot.x - now.left, tolerance)
            assertEquals("$what: from the top", 0.4f * now.height, spot.y - now.top, tolerance)
        }
        rule.onNodeWithTag("pdf_page_0").performTouchInput { doubleClick(at) }
        until { page(0).width > before.width * 1.9f }
        rule.waitForIdle()
        check("after a double tap")
        // Two fingers around the same place spread out.
        val now = page(0)
        val center = spot - seen(0)
        rule.onNodeWithTag("pdf_page_0").performTouchInput {
            down(0, center - Offset(100f, 0f))
            down(1, center + Offset(100f, 0f))
            repeat(10) { i -> updatePointerTo(0, center - Offset(100f + 10 * (i + 1), 0f)); updatePointerTo(1, center + Offset(100f + 10 * (i + 1), 0f)); move() }
            up(0); up(1)
        }
        rule.waitForIdle()
        assertTrue("larger: ${page(0).width / now.width}", page(0).width > now.width * 1.5f)
        check("after spreading two fingers", 12f)
        rule.onNodeWithTag("pdf_page_0").performTouchInput { doubleClick(spot - seen(0)) }
        until { page(0).width < before.width * 1.05f }
        rule.waitForIdle()
        assertEquals("back to where it was", before.left, page(0).left, 2f)
    }

    @Test
    fun searchingGoesToTheWord() {
        open()
        clickLabel(R.string.action_search)
        rule.onNodeWithTag("pdf_search_field").performTextInput("budget")
        click("pdf_search_go")
        until { rule.onAllNodes(hasText("A small budget at the very end", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodes(hasText("A small budget at the very end", substring = true)).onFirst().performClick()
        until { there("pdf_page_2") && there("pdf_matches_2") }
        val p = page(2)
        val y = p.top + p.height * 556f / 600f
        assertTrue("the word at $y can be seen", y > 0 && y < 860f * 3)
    }

    private fun changed() = until { rule.onAllNodesWithContentDescription(app.getString(R.string.action_save)).fetchSemanticsNodes().isNotEmpty() }
    private fun text() = PDDocument.load(file).use { PDFTextStripper().getText(it) }

    @Test
    fun paragraphsAreChangedWhereTheyAre() {
        open()
        rule.onNodeWithTag("pdf_tool_edit_text").performScrollTo()
        click("pdf_tool_edit_text")
        wait("pdf_block_0_0")
        touch(0, 118f, 47f)
        wait("pdf_block_editor")
        rule.onNodeWithTag("pdf_block_editor").performTextInput(" 2026")
        // Going on with another paragraph writes the first one; so does saving.
        touch(0, 42f, 97f)
        until { rule.onAllNodesWithTag("pdf_block_editor").fetchSemanticsNodes().any { "See the last page" in it.config.toString() } }
        changed()
        rule.onNodeWithTag("pdf_block_editor").performTextInput("Please s")
        save()
        val after = text()
        assertTrue(after, "Yearly report 2026" in after && "Please sSee the last page" in after)
        assertEquals("the old text is gone: $after", 1, after.split("Yearly report").size - 1)
    }

    @Test
    fun textOnItsSideIsChangedOnItsSide() {
        open()
        rule.onNodeWithTag("pdf_tool_edit_text").performScrollTo()
        click("pdf_tool_edit_text")
        rule.onNodeWithTag("pdf_page_0").performTouchInput { down(center); repeat(10) { moveBy(Offset(0f, -130f)) }; advanceEventTime(300); move(); up() }
        until { there("pdf_block_1_0") }
        // On this page, 400 points high as it is shown, the text runs downwards at the right.
        val box = rule.onNodeWithTag("pdf_block_1_0").fetchSemanticsNode().boundsInRoot
        assertTrue("$box", box.height > box.width * 3)
        rule.onNodeWithTag("pdf_page_1").performTouchInput { click(box.center - seen(1)) }
        wait("pdf_block_editor")
        rule.onNodeWithTag("pdf_block_editor").performTextReplacement("The budget shrinks")
        val editor = rule.onNodeWithTag("pdf_block_editor").fetchSemanticsNode().boundsInRoot
        assertTrue("the editor $editor lies over the text $box", editor.height > editor.width * 3 && editor.overlaps(box) && kotlin.math.abs(editor.right - box.right) < 12f && kotlin.math.abs(editor.top - box.top) < 12f)
        click("pdf_block_done")
        changed()
        save()
        val blocks = PDDocument.load(file).use { com.office.app.ui.pdf.PdfText.blocks(it, 1) }
        assertEquals(listOf("The budget shrinks" to 90), blocks.map { it.text to it.turn })
        assertEquals(40f, blocks[0].x0, 0.5f)
    }

    @Test
    fun whatIsHiddenIsGoneFromTheFile() {
        open()
        val name = "4711"
        // By way of the link to the last page.
        touch(0, 80f, 95f)
        until { there("pdf_page_3") }
        menu(R.string.pdf_tool_redact)
        val from = at(3, 30f, 280f)
        val to = at(3, 200f, 310f)
        rule.onNodeWithTag("pdf_page_3").performTouchInput { down(from); repeat(5) { moveTo(from + (to - from) * ((it + 1) / 5f)) }; up() }
        rule.waitForIdle()
        click("pdf_redact_apply")
        click("pdf_redact_confirm")
        until { rule.onAllNodesWithContentDescription(app.getString(R.string.action_save)).fetchSemanticsNodes().isNotEmpty() }
        save()
        val text = PDDocument.load(file).use { PDFTextStripper().getText(it) }
        assertFalse(name in text)
        assertTrue("the other pages keep their text", "Yearly report" in text)
    }

    @Test
    fun aProtectedFileStaysProtected() {
        document(file, password = "open")
        open("pdf_password")
        rule.onNodeWithTag("pdf_password").performTextInput("open")
        click("pdf_unlock")
        wait("pdf_form_ready")
        touch(0, 52f, 258f)
        until { rule.onAllNodesWithContentDescription(app.getString(R.string.action_save)).fetchSemanticsNodes().isNotEmpty() }
        save()
        try {
            PDDocument.load(file).close()
            fail("The file can be opened without its password")
        } catch (_: InvalidPasswordException) {
        }
        assertEquals("Yes", fields("open")["agree"])
    }

    @Test
    fun aPageOfTheOverviewOpensWhereverItIsTouched() {
        open()
        for ((page, right) in listOf(3 to true, 1 to false)) {
            rule.onNodeWithTag("pdf_pages").performClick()
            wait("pdf_thumb_$page")
            rule.onNodeWithTag("pdf_thumb_$page").performTouchInput { click(androidx.compose.ui.geometry.Offset(if (right) width - 3f else 3f, 60f)) }
            until { !there("pdf_thumb_$page") }
            until { there("pdf_page_$page") }
        }
    }

    @Test
    fun aSignatureIsDrawnFromTheFirstTouchAndPutOnThePage() {
        File(app.filesDir, "signatures").deleteRecursively()
        open()
        rule.onNodeWithTag("pdf_annotate").performClick()
        wait("pdf_mark_sign")
        rule.onNodeWithTag("pdf_mark_sign").performClick()
        rule.onNodeWithTag("pdf_page_0").performTouchInput { click(at(0, 200f, 200f)) }
        wait("signature_pad")
        // A dot, then a long line; the hand does not have to move before it counts.
        rule.onNodeWithTag("signature_pad").performTouchInput {
            click(androidx.compose.ui.geometry.Offset(width * 0.2f, height * 0.3f))
            down(androidx.compose.ui.geometry.Offset(width * 0.1f, height * 0.7f))
            repeat(20) { moveBy(androidx.compose.ui.geometry.Offset(width * 0.03f, if (it % 2 == 0) -8f else 8f)) }
            up()
        }
        rule.onNodeWithTag("signature_ok").performClick()
        wait("pdf_placement")
        val kept = File(app.filesDir, "signatures").listFiles()!!.single()
        val picture = android.graphics.BitmapFactory.decodeFile(kept.path)
        val pad = 400f - 2 * (16f + 16f)
        // From the start of the line to its end: 60% of the pad, and as high as from the dot to the line.
        assertEquals(pad * 0.6f, picture.width / 4f, 12f)
        assertTrue("${picture.width} x ${picture.height}", picture.height / 4f in 60f..90f)
        assertEquals("nothing behind it", 0, picture.getPixel(picture.width / 2, 2) ushr 24)
        rule.onNodeWithTag("pdf_placement_apply").performClick()
        until { !there("pdf_placement") }
        changed()
    }
}
