package com.office.app

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The page grid: a bookmarked page moves to the front, its bookmark goes with it, and undo puts both back. */
@RunWith(AndroidJUnit4::class)
class PdfPagesTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val app get() = targetContext.applicationContext as OfficeApp

    private fun clearReading() {
        targetContext.getSharedPreferences("reading", 0).edit().clear().commit()
        targetContext.getSharedPreferences("reading_settings", 0).edit().clear().commit()
    }

    @Before
    fun setUp() {
        clearReading()
        app.container.drafts.drafts.value.forEach { app.container.drafts.delete(it.key) }
    }

    @After
    fun tearDown() {
        clearReading()
    }

    @Test
    fun bookmarkedPageMovesWithItsBookmark() = rule.explainFailure {
        val file = Fixtures.asset("form.pdf")
        val uri = Fixtures.uriFor(file)
        ActivityScenario.launch<MainActivity>(Fixtures.viewIntent(file, "application/pdf")).use {
            rule.waitForText(str(R.string.pdf_page_of, 1, 2))
            rule.onNodeWithTag("pdf_pages").performScrollTo().performClick()
            rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("pdf_thumb_menu_1")).fetchSemanticsNodes().isNotEmpty() }
            rule.screenshot("34_pdf_pages")

            // Bookmark the second page ("Second page with searchable text: Ankara").
            rule.onNodeWithTag("pdf_thumb_menu_1").performClick()
            rule.onNodeWithText(str(R.string.pdf_bookmark_add)).performClick()
            assertEquals(listOf(1), app.container.reading.get(uri).bookmarks)

            // Move it to the front.
            rule.onNodeWithTag("pdf_thumb_menu_1").performClick()
            rule.onNodeWithText(str(R.string.pdf_page_move_earlier)).performClick()
            rule.waitUntil(30_000) {
                val draft = app.container.drafts.drafts.value.firstOrNull() ?: return@waitUntil false
                runCatching {
                    PDDocument.load(draft.file).use { doc ->
                        PDFTextStripper().apply { startPage = 1; endPage = 1 }.getText(doc).contains("Ankara")
                    }
                }.getOrDefault(false)
            }
            rule.waitUntil(10_000) { app.container.reading.get(uri).bookmarks == listOf(0) }

            // Undo puts the page and its bookmark back.
            rule.onNodeWithTag("pdf_pages_close").performClick()
            rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("pdf_page_grid")).fetchSemanticsNodes().isEmpty() }
            rule.onNodeWithContentDescription(str(R.string.action_undo)).performClick()
            rule.waitUntil(15_000) { app.container.reading.get(uri).bookmarks == listOf(1) }
        }
    }

    @Test
    fun pageColourIsRememberedAndReadAloudHasControls() = rule.explainFailure {
        val file = Fixtures.asset("form.pdf")
        ActivityScenario.launch<MainActivity>(Fixtures.viewIntent(file, "application/pdf")).use {
            rule.waitForText(str(R.string.pdf_page_of, 1, 2))
            rule.onNodeWithContentDescription(str(R.string.action_more)).performClick()
            rule.onNodeWithTag("pdf_page_color").performClick()
            rule.onNodeWithTag("pdf_page_color_night").performClick()
            assertEquals("NIGHT", app.container.reading.pageColor)
            rule.waitForIdle()
            rule.screenshot("35_pdf_night")

            rule.onNodeWithContentDescription(str(R.string.action_more)).performClick()
            rule.onNodeWithTag("pdf_read_aloud").performClick()
            // With a speech engine the sentence being read is marked; without one the controls go away again.
            rule.waitUntil(20_000) {
                rule.onAllNodes(hasTestTag("pdf_reading")).fetchSemanticsNodes().isNotEmpty() ||
                    rule.onAllNodes(hasTestTag("pdf_read_bar")).fetchSemanticsNodes().isEmpty()
            }
            if (rule.onAllNodes(hasTestTag("pdf_read_bar")).fetchSemanticsNodes().isNotEmpty()) {
                rule.screenshot("36_pdf_read_aloud")
                rule.onNodeWithContentDescription(str(R.string.pdf_read_stop)).performClick()
                rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("pdf_read_bar")).fetchSemanticsNodes().isEmpty() }
            }
        }
    }
}
