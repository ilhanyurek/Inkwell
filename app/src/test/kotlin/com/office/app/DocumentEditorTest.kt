package com.office.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.data.FileInfo
import com.office.app.data.ThemeMode
import com.office.app.ui.document.DocumentEditorScreen
import com.office.app.ui.document.DocumentEditorViewModel
import com.office.app.ui.theme.OfficeTheme
import com.office.core.FileKind
import com.office.core.docx.DocxReader
import com.office.core.docx.DocxTable
import com.office.core.docx.DocxWriter
import com.office.core.text.Alignment
import com.office.core.text.EmbedKind
import com.office.core.text.InlineAttr
import com.office.core.text.ListType
import com.office.core.text.Paragraph
import com.office.core.text.ParagraphStyle
import com.office.core.text.TextDocument
import com.office.core.text.TextRun
import com.office.core.zip.ZipPackage
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the document editor does with typing, Backspace, formatting, undo, tables and files. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class DocumentEditorTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<OfficeApp>()

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            assertTrue("$what took too long", System.currentTimeMillis() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun open(file: File): DocumentEditorViewModel {
        val uri = Uri.fromFile(file)
        val kind = FileKind.detect(file.name, null)!!
        return DocumentEditorViewModel(app.container, uri, FileInfo(uri, file.name, file.length(), null, kind), kind).also { vm ->
            until("opening") { vm.loadState != DocumentEditorViewModel.LoadState.Loading }
            assertEquals(DocumentEditorViewModel.LoadState.Ready, vm.loadState)
        }
    }

    private fun docx(vararg paragraphs: Paragraph, name: String = "letter.docx"): File =
        File(app.cacheDir, name).also { f -> f.outputStream().use { DocxWriter.write(TextDocument(paragraphs.toList()), it) } }

    /** A Word file with this content of its body. */
    private fun word(body: String, name: String = "word.docx"): File {
        val made = ByteArrayOutputStream().also { DocxWriter.write(TextDocument.empty(), it) }.toByteArray()
        val pkg = ZipPackage.read(made)
        val xml = String(pkg.bytes("word/document.xml")!!)
        val at = xml.indexOf("<w:body>") + 8
        val parts = LinkedHashMap(pkg.entries).apply { put("word/document.xml", (xml.substring(0, at) + body + xml.substring(xml.indexOf("<w:sectPr"))).toByteArray()) }
        return File(app.cacheDir, name).also { f -> f.outputStream().use { ZipPackage.write(it, parts.toList()) } }
    }

    private fun DocumentEditorViewModel.caret(at: Int, end: Int = at) = onValueChange(value.copy(selection = TextRange(at, end)))
    private fun DocumentEditorViewModel.type(text: String) {
        val s = value.selection
        onValueChange(TextFieldValue(value.text.replaceRange(s.min, s.max, text), TextRange(s.min + text.length)))
    }
    private fun DocumentEditorViewModel.backspace() {
        val at = value.selection.start
        onValueChange(TextFieldValue(value.text.removeRange(at - 1, at), TextRange(at - 1)))
    }
    private fun DocumentEditorViewModel.delete() {
        val at = value.selection.start
        onValueChange(TextFieldValue(value.text.removeRange(at, at + 1), TextRange(at)))
    }
    private fun DocumentEditorViewModel.saved(): TextDocument {
        var error: Throwable? = null
        var done = false
        save { error = it; done = true }
        until("saving") { done }
        assertNull(error)
        return DocxReader.read(File(uri!!.path!!).inputStream())
    }

    private fun run(text: String) = "<w:r><w:t>$text</w:t></w:r>"

    @Test
    fun backspaceTakesWhatCanBeSeen() {
        val mark = """<w:bookmarkStart w:id="1" w:name="x"/><w:bookmarkEnd w:id="1"/>"""
        val vm = open(word("<w:p>${run("ab")}$mark${run("cd")}</w:p><w:p>$mark${run("next")}</w:p>"))
        // "ab", two marks, "cd", the end of the line, two marks, "next".
        assertEquals("ab\uFFFC\uFFFCcd\n\uFFFC\uFFFCnext", vm.model.text)
        vm.caret(4)
        vm.backspace()
        assertEquals("a\uFFFC\uFFFCcd\n\uFFFC\uFFFCnext", vm.model.text)
        assertEquals(TextRange(1), vm.value.selection)
        vm.delete()
        assertEquals("a\uFFFC\uFFFCd\n\uFFFC\uFFFCnext", vm.model.text)
        // At the start of the second line, behind its marks: the lines become one.
        vm.caret(7)
        vm.backspace()
        assertEquals("a\uFFFC\uFFFCd\uFFFC\uFFFCnext", vm.model.text)
        // Nothing is left to delete at the front.
        vm.caret(0, 1)
        vm.type("")
        vm.caret(2)
        vm.backspace()
        assertEquals("\uFFFC\uFFFCd\uFFFC\uFFFCnext", vm.model.text)
        assertEquals(vm.model.text, vm.value.text)
        val doc = vm.saved()
        assertEquals("dnext", doc.paragraphs.single().runs.filter { it.embedId == null }.joinToString("") { it.text })
    }

    @Test
    fun theStyleOfTheDocumentCanBeSwitchedOff() {
        val vm = open(docx(Paragraph.plain("Title", ParagraphStyle.HEADING1), Paragraph.plain("body")))
        assertTrue("headings are bold", vm.shows(InlineAttr.BOLD))
        vm.caret(0, 5)
        vm.toggleInline(InlineAttr.BOLD)
        assertFalse(vm.shows(InlineAttr.BOLD))
        vm.setAlignment(Alignment.CENTER)
        assertEquals(Alignment.CENTER, vm.caretAlignment)
        // Body text for both of them, although only one is a heading.
        vm.caret(0, 9)
        vm.setParagraphStyle(ParagraphStyle.NORMAL)
        assertEquals(listOf(ParagraphStyle.NORMAL, ParagraphStyle.NORMAL), vm.model.paras.map { it.style })
        vm.undo()
        vm.saved()
        val again = open(File(app.cacheDir, "letter.docx"))
        assertEquals(ParagraphStyle.HEADING1, again.model.paras[0].style)
        assertFalse(again.shows(InlineAttr.BOLD))
    }

    @Test
    fun typingGoesOnInTheChosenStyle() {
        val vm = open(docx(Paragraph.plain("plain")))
        vm.caret(5)
        vm.toggleInline(InlineAttr.ITALIC)
        assertTrue(vm.shows(InlineAttr.ITALIC))
        vm.type(" a"); vm.type("b")
        assertEquals(listOf(TextRun("plain"), TextRun(" ab", italic = true)), vm.currentDocument().paragraphs[0].runs)
        vm.undo()
        assertEquals("plain", vm.model.text)
        assertFalse(vm.canUndo)
        vm.redo()
        assertEquals("plain ab", vm.model.text)
        assertTrue(vm.dirty)
    }

    @Test
    fun aListIsNumberedAnew() {
        val vm = open(docx(Paragraph.plain("a"), Paragraph.plain("b")))
        vm.caret(0, 3)
        vm.toggleList(ListType.NUMBERED)
        vm.caret(3)
        vm.type("\n")
        assertEquals(listOf(ListType.NUMBERED, ListType.NUMBERED, ListType.NUMBERED), vm.model.paras.map { it.list })
        // Enter on the empty item ends the list; the caret stays in the line.
        vm.type("\n")
        assertEquals("a\nb\n", vm.model.text)
        assertEquals(ListType.NONE, vm.model.paras[2].list)
        assertEquals(TextRange(4), vm.value.selection)
    }

    @Test
    fun whatIsTypedWhileSavingStaysUnsaved() {
        val vm = open(docx(Paragraph.plain("one")))
        vm.caret(3)
        vm.type(" two")
        var done = false
        vm.save { done = true }
        vm.type(" three")
        until("saving") { done }
        assertTrue("still to be saved", vm.dirty)
        assertEquals("one two", DocxReader.read(File(app.cacheDir, "letter.docx").inputStream()).paragraphs[0].text)
        vm.saved()
        assertFalse(vm.dirty)
    }

    @Test
    fun aDamagedDraftDoesNotReplaceTheFile() {
        val file = docx(Paragraph.plain("the file"), name = "with-draft.docx")
        val key = com.office.app.data.DraftStore.keyFor(Uri.fromFile(file))
        runBlocking { app.container.drafts.save(key, Uri.fromFile(file), file.name, FileKind.DOCUMENT) { it.writeText("not a document") } }
        try {
            val vm = open(file)
            assertTrue(vm.recoverableDraft != null)
            vm.restoreDraft()
            until("restoring") { vm.loadState != DocumentEditorViewModel.LoadState.Loading }
            assertEquals("the file", vm.model.text)
            assertTrue("kept", app.container.drafts.get(key) != null && vm.recoverableDraft != null)
            assertFalse(vm.dirty)
        } finally {
            app.container.drafts.delete(key)
        }
    }

    @Test
    fun sharingTakesWhatIsOnTheScreen() {
        val vm = open(docx(Paragraph.plain("old")))
        vm.caret(3)
        vm.type("er")
        val got = CompletableDeferred<File>()
        rule.runOnUiThread { Thread { got.complete(runBlocking { vm.copyToShare("a/b: letter.docx") }) }.start() }
        until("copying") { got.isCompleted }
        val copy = runBlocking { got.await() }
        assertEquals("a_b_ letter.docx", copy.name)
        assertEquals("older", DocxReader.read(copy.inputStream()).paragraphs[0].text)
        assertTrue(vm.dirty)
    }

    // --- on the screen ----------------------------------------------------------------------------

    private var visible by mutableStateOf(true)

    private fun show(file: File): DocumentEditorViewModel {
        val uri = Uri.fromFile(file)
        rule.setContent {
            OfficeTheme(ThemeMode.LIGHT) {
                Surface(Modifier.fillMaxSize()) {
                    if (visible) DocumentEditorScreen(app.container, uri, FileInfo(uri, file.name, file.length(), null, FileKind.DOCUMENT), FileKind.DOCUMENT, onClose = { visible = false }, onOpenOther = {})
                }
            }
        }
        val vm = { ViewModelProvider(rule.activity)["doc:$uri:DOCUMENT:null", DocumentEditorViewModel::class.java] }
        rule.waitUntil(10_000) { rule.waitForIdle(); rule.runOnUiThread { vm().loadState } == DocumentEditorViewModel.LoadState.Ready }
        rule.waitForIdle()
        return vm()
    }

    private fun table(vm: DocumentEditorViewModel) = vm.model.styles.firstNotNullOf { s -> s.embedId?.let { vm.embeds[it] }?.takeIf { it.kind == EmbedKind.TABLE } }

    @Test
    fun whatIsTypedInACellIsKeptWhenTheScreenGoes() {
        val vm = show(word("<w:p>${run("above")}</w:p>" + DocxTable.create(2, 2) + "<w:p>${run("below")}</w:p>"))
        rule.onNodeWithTag("doc_cell_0_0_1").performClick()
        rule.onNodeWithTag("table_cell_editor").performTextInput("typed")
        rule.waitForIdle()
        assertEquals("", table(vm).tableRows[0][1])
        rule.runOnUiThread { visible = false }
        rule.waitForIdle()
        assertEquals("typed", table(vm).tableRows[0][1])
        assertTrue(vm.dirty)
    }

    /** A shape of a Word document, [w] by [h] points large, in this colour. */
    private fun shape(kind: String, color: String, w: Int, h: Int, words: String = "", place: Boolean = true): String {
        val inside = "<wp:extent cx=\"${w * 12700}\" cy=\"${h * 12700}\"/>${if (place) "<wp:wrapSquare wrapText=\"bothSides\"/>" else ""}<wp:docPr id=\"1\" name=\"s\"/><a:graphic><a:graphicData uri=\"http://schemas.microsoft.com/office/word/2010/wordprocessingShape\"><wps:wsp>" +
            "<wps:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"${w * 12700}\" cy=\"${h * 12700}\"/></a:xfrm><a:prstGeom prst=\"$kind\"/><a:solidFill><a:srgbClr val=\"$color\"/></a:solidFill></wps:spPr>" +
            (if (words.isEmpty()) "" else "<wps:txbx><w:txbxContent><w:p>${run(words)}</w:p></w:txbxContent></wps:txbx>") + "<wps:bodyPr/></wps:wsp></a:graphicData></a:graphic>"
        val at = "<wp:positionH relativeFrom=\"column\"><wp:posOffset>0</wp:posOffset></wp:positionH><wp:positionV relativeFrom=\"paragraph\"><wp:posOffset>0</wp:posOffset></wp:positionV>"
        return "<w:r><w:drawing xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\" xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" xmlns:wps=\"http://schemas.microsoft.com/office/word/2010/wordprocessingShape\">" +
            (if (place) "<wp:anchor>$at$inside</wp:anchor>" else "<wp:inline>$inside</wp:inline>") + "</w:drawing></w:r>"
    }

    @Test
    fun shapesAreDrawnBetweenTheText() {
        val vm = show(word("<w:p>${run("above ")}${shape("ellipse", "FF0000", 100, 60)}${run("below")}${shape("rect", "00B050", 14, 10, place = false)}</w:p><w:p>${shape("rect", "FFFF00", 120, 40, "in the box")}</w:p>"))
        val (round, small, box) = (0..2).map { rule.onNodeWithTag("doc_image_$it").assertIsDisplayed() }
        val screen = rule.runOnUiThread { rule.activity.window.decorView.let { v -> Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) } } }
        val b = round.fetchSemanticsNode().boundsInWindow
        assertEquals("in its middle", 0xFFFF0000.toInt(), screen.getPixel((b.left + b.height * 5 / 6).toInt(), b.center.y.toInt()))
        assertEquals("beside its round edge", screen.getPixel(b.left.toInt() - 5, b.top.toInt()), screen.getPixel(b.left.toInt() + 3, b.top.toInt() + 20))
        val s = small.fetchSemanticsNode().boundsInWindow
        assertEquals(0xFF00B050.toInt(), screen.getPixel(s.center.x.toInt(), s.center.y.toInt()))
        assertTrue("next to the word: $s, $b", s.left > b.left + 60f && s.top > b.bottom)
        assertTrue("the text of a box is text", box.fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }.contains("in the box"))
        // Tapped, it is shown larger and can be taken out.
        box.performClick()
        rule.onNodeWithTag("image_delete").performClick()
        rule.waitForIdle()
        assertEquals(2, vm.model.styles.count { it.embedId != null })
        rule.onNodeWithTag("doc_image_2").assertDoesNotExist()
    }

    @Test
    fun findShowsThePlace() {
        val text = List(120) { n -> Paragraph.plain(if (n == 100) "here is the needle" else "line $n") }
        val vm = show(docx(*text.toTypedArray(), name = "long.docx"))
        rule.onNodeWithTag("menu_more").performClick()
        rule.onNodeWithTag("menu_find").performClick()
        rule.onNodeWithTag("find_field").performTextReplacement("needle")
        rule.waitForIdle()
        val at = vm.model.text.indexOf("needle")
        assertEquals(TextRange(at, at + 6), vm.value.selection)
        val field = rule.onNodeWithTag("document_text").fetchSemanticsNode()
        assertTrue("scrolled to it: ${field.positionInRoot.y}", field.positionInRoot.y < -3000f)
        rule.onNodeWithTag("document_text").assertIsDisplayed()
    }

    /** A JPEG of a wide picture, red on the left, that says how it is to be turned. */
    private fun photo(orientation: Int, width: Int = 60, height: Int = 40): ByteArray {
        val bmp = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.BLUE)
        for (x in 0 until width / 2) for (y in 0 until height) bmp.setPixel(x, y, android.graphics.Color.RED)
        val jpeg = ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
        val tiff = byteArrayOf(0x4D, 0x4D, 0, 42, 0, 0, 0, 8, 0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0, 0, 0, 0, 0)
        val exif = "Exif".toByteArray() + byteArrayOf(0, 0) + tiff
        return jpeg.copyOfRange(0, 2) + byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0, (exif.size + 2).toByte()) + exif + jpeg.copyOfRange(2, jpeg.size)
    }

    @Test
    fun photosAreUpright() {
        fun reddish(c: Int) = android.graphics.Color.red(c) > 180 && android.graphics.Color.blue(c) < 80
        for (turned in listOf(1, 3, 6, 8)) {
            val file = File(app.cacheDir, "photo.jpg").apply { writeBytes(photo(turned)) }
            val vm = open(docx(Paragraph(listOf(TextRun("x"))), name = "photo$turned.docx"))
            var done = false
            vm.insertImage(Uri.fromFile(file)) { assertNull(it); done = true }
            until("the photo") { done }
            val image = vm.embeds.values.single { it.kind == EmbedKind.IMAGE }.media!!.bytes
            val b = android.graphics.BitmapFactory.decodeByteArray(image, 0, image.size)
            val upright = turned == 1 || turned == 3
            assertEquals("orientation $turned", if (upright) 60 to 40 else 40 to 60, b.width to b.height)
            val (redX, redY) = when (turned) { 1 -> 5 to 20; 3 -> 55 to 20; 6 -> 20 to 5; else -> 20 to 55 }
            assertTrue("orientation $turned", reddish(b.getPixel(redX, redY)))
            assertFalse("orientation $turned", reddish(b.getPixel(b.width - 1 - redX, b.height - 1 - redY)))
            assertEquals("nothing is left to turn", null, com.office.app.ui.common.Pictures.turn(image))
            vm.discardDraft()
        }
    }
}
