package com.office.app

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasParent
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.office.app.data.FileInfo
import com.office.app.data.ThemeMode
import com.office.app.ui.book.BookReaderScreen
import com.office.app.ui.theme.OfficeTheme
import com.office.core.FileKind
import com.office.core.zip.ZipPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

/** Reading a book: notes and links, tables, pictures, the place in the book. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class BookReaderTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<OfficeApp>()

    private fun picture(w: Int, h: Int): ByteArray {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF2E7D6B.toInt()) }
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun book(name: String, chapters: List<String>, more: Map<String, ByteArray> = emptyMap()): Uri {
        val items = chapters.indices.joinToString("") { """<item id="c$it" href="c$it.xhtml" media-type="application/xhtml+xml"/>""" } +
            more.keys.joinToString("") { """<item id="$it" href="$it" media-type="${if (it.endsWith("css")) "text/css" else "image/png"}"/>""" }
        val spine = chapters.indices.joinToString("") { """<itemref idref="c$it"/>""" }
        val parts = listOf(
            "mimetype" to "application/epub+zip".toByteArray(),
            "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>""".toByteArray(),
            "book.opf" to """<package xmlns:dc="d"><metadata><dc:title>Sample book</dc:title></metadata><manifest>$items</manifest><spine>$spine</spine></package>""".toByteArray(),
        ) + chapters.mapIndexed { i, c -> "c$i.xhtml" to """<html xmlns:epub="e"><head><title>t</title><link rel="stylesheet" href="s.css"/></head><body>$c</body></html>""".toByteArray() } + more.toList()
        val file = File(app.cacheDir, name).apply { outputStream().use { ZipPackage.write(it, parts) } }
        return Uri.fromFile(file)
    }

    private val link = hasClickAction() and hasParent(hasText("a", substring = true))

    private var shown by mutableStateOf(true)

    private fun show(uri: Uri, theme: ThemeMode = ThemeMode.LIGHT) {
        rule.setContent { OfficeTheme(theme) { if (shown) BookReaderScreen(app.container, uri, FileInfo(uri, "book.epub", 1, "application/epub+zip", FileKind.EBOOK), {}) } }
        rule.waitUntil(10_000) { rule.waitForIdle(); rule.onAllNodes(hasTestTag("book_text")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        var bitmap: Bitmap? = null
        rule.runOnUiThread {
            val view = rule.activity.window.decorView
            bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(android.graphics.Canvas(it)) }
        }
        File(System.getProperty("user.dir"), "build/screens").apply { mkdirs() }.resolve("$name.png").outputStream().use { bitmap!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val filler = (1..60).joinToString("") { "<p>Paragraph number $it of the first chapter, long enough to take up a line or two on the page.</p>" }

    @Test
    fun aNoteIsReadAndTheWayBackIsOffered() {
        val uri = book("notes.epub", listOf("<h1>One</h1><p>Words with a note<a epub:type=\"noteref\" href=\"c1.xhtml#n1\">1</a> in them.</p>$filler", "<h1>Notes</h1><p id=\"n1\">What the note says.</p>"))
        show(uri)
        rule.onNodeWithTag("book_back").assertDoesNotExist()
        rule.onNode(link).performClick()
        rule.waitUntil(5_000) { rule.waitForIdle(); rule.onAllNodes(hasText("What the note says.")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("book_progress").assertTextEquals("100%")
        rule.onNodeWithTag("book_back").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Words with a note", substring = true).assertIsDisplayed()
        rule.onNodeWithTag("book_back").assertDoesNotExist()
        rule.onNodeWithTag("book_progress").assertTextEquals("0%")
    }

    @Test
    fun linksOutOfTheBookShowWhereTheyLead() {
        show(book("links.epub", listOf("<p>See <a href=\"https://example.org/a?b=c\">the page</a>.</p>")))
        rule.onNode(link).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("link_address").assertTextEquals("https://example.org/a?b=c")
    }

    @Test
    fun theBookOpensWhereItWasLeft() {
        val uri = book("place.epub", listOf("<h1>One</h1>$filler", "<h1>Two</h1>$filler"))
        app.container.reading.forget(uri)
        show(uri)
        rule.onNodeWithTag("book_text").performScrollToIndex(70)
        // Closed at once: the place is kept all the same.
        shown = false
        rule.waitForIdle()
        assertEquals(70, app.container.reading.get(uri).page)
        shown = true
        rule.waitUntil(10_000) { rule.waitForIdle(); rule.onAllNodes(hasTestTag("book_text")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Paragraph number 8 of", substring = true).assertIsDisplayed()
        // The contents open with the chapter that is being read.
        rule.onNodeWithTag("book_contents").performClick()
        rule.waitUntil(5_000) { rule.waitForIdle(); rule.onAllNodes(hasTestTag("book_toc_1")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aBookWithEverything() {
        val css = ".c { text-align: center } .small { font-size: 80% } .i { font-style: italic } blockquote { margin: 1em }"
        val page = """
            <h1>Chapter <br/>One</h1><p class="c i">A motto in the middle</p>
            <p>Water is H<sub>2</sub>O, and x<sup>2</sup> grows. <b>Bold</b>, <i>italic</i>, <u>underlined</u>, <s>struck</s> and <code>code</code>.</p>
            <ul><li><p>First point</p></li><li>Second point<ul><li>Inside it</li></ul></li></ul><ol start="9"><li>Nine</li><li>Ten</li></ol>
            <blockquote><p>A longer quotation that runs over more than one line, so that the bar beside it has something to stand beside.</p></blockquote>
            <table><tr><th>Name</th><th>What it is</th><th>Year</th></tr><tr><td>Ink</td><td>A coloured fluid used for writing, drawing and printing</td><td>2500 BC</td></tr><tr><td colspan="2">Together</td><td>1</td></tr></table>
            <p><img src="wide.png" alt="A wide picture"/></p><p class="small">Small print under the picture.</p><p><img src="drawing.svg" alt="A drawing that cannot be shown"/></p>
        """
        val uri = book("all.epub", listOf(page), mapOf("s.css" to css.toByteArray(), "wide.png" to picture(1200, 500), "drawing.svg" to "<svg/>".toByteArray()))
        show(uri)
        shot("light_16_book_all")
        rule.onNodeWithTag("book_text").performScrollToNode(hasText("A drawing that cannot be shown"))
        rule.waitForIdle()
        Thread.sleep(300)
        shot("light_16_book_all2")
        rule.onNodeWithTag("book_text").performScrollToNode(hasText("First point"))
        rule.onAllNodes(hasText("•")).fetchSemanticsNodes().let { assertEquals("a list with paragraphs has its bullets", 2, it.size) }
    }

    @Test
    fun booksFromRightToLeft() {
        show(book("ar.epub", listOf("<h1>الفصل الأول</h1><p>كان يا ما كان في قديم الزمان رجل يحب الكتب.</p><ul><li>أول</li><li>ثان</li></ul><blockquote>اقتباس قصير</blockquote>")))
        shot("light_16_book_ar")
        val bullet = rule.onAllNodes(hasText("•")).fetchSemanticsNodes().first().boundsInRoot
        val words = rule.onNodeWithText("أول").fetchSemanticsNode().boundsInRoot
        assertTrue("the bullet is on the right: $bullet $words", bullet.left > words.center.x)
        assertTrue(rule.onNodeWithTag("book_text").fetchSemanticsNode().config.contains(SemanticsProperties.VerticalScrollAxisRange))
    }
}
