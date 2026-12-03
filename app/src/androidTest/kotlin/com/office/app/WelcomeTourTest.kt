package com.office.app

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The welcome tour: shown once, its settings page leads to each setting, and its pages end on Home. */
@RunWith(AndroidJUnit4::class)
class WelcomeTourTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    /** Waits for [done]; on timeout the CI log says which step it was. */
    private fun step(name: String, timeoutMs: Long = 10_000, done: () -> Boolean) {
        if (runCatching { rule.waitUntil(timeoutMs) { done() } }.isSuccess) return
        throw AssertionError("Step '$name' did not happen")
    }

    private fun waitForTag(tag: String, timeoutMs: Long = 10_000) =
        step("$tag is shown", timeoutMs) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun waitForExactText(text: String) =
        step("text '$text' is shown") { rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun tourLeadsToSettingsAndEndsOnHome() = rule.explainFailure {
        val settings = (targetContext.applicationContext as OfficeApp).container.settings
        runBlocking { settings.setTourSeen(false); settings.setKeepFilesOpen(true) }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                waitForTag("tour", 15_000)
                // Several files stay open by default; the first page says so and leads to the switch.
                waitForTag("tour_setting_keep_files_open")
                waitForExactText(str(R.string.tour_keep_open_on))
                rule.screenshot("34_tour_settings")
                rule.onNodeWithTag("tour_change_keep_files_open").performClick()
                waitForTag("setting_keep_files_open")
                rule.onNodeWithTag("setting_keep_files_open").performClick()
                step("setting is turned off", 5_000) { runBlocking { !settings.settings.first().keepFilesOpen } }
                rule.onNodeWithContentDescription(str(R.string.action_back)).performClick()
                // Back on the tour, which shows the new value.
                waitForTag("tour_setting_keep_files_open")
                waitForExactText(str(R.string.tour_keep_open_off))
                runBlocking { settings.setKeepFilesOpen(true) }

                // Through the feature pages to the end.
                repeat(6) { i ->
                    waitForTag("tour_next")
                    rule.onNodeWithTag("tour_next").performClick()
                    waitForTag("tour_page_${i + 1}")
                }
                rule.waitForText(str(R.string.tour_safe_title))
                rule.screenshot("35_tour_page")
                rule.onNodeWithTag("tour_start").performClick()
                waitForTag("new_button")
                step("tour is marked as seen", 5_000) { runBlocking { settings.settings.first().tourSeen } }
                assertTrue(rule.onAllNodes(hasTestTag("tour")).fetchSemanticsNodes().isEmpty())

                // It can be opened again from the Home menu, and skipped.
                rule.onNodeWithTag("home_menu").performClick()
                waitForTag("menu_tour")
                rule.onNodeWithTag("menu_tour").performClick()
                waitForTag("tour_skip")
                rule.onNodeWithTag("tour_skip").performClick()
                waitForTag("new_button")
            }
        } finally {
            runBlocking { settings.setTourSeen(true); settings.setKeepFilesOpen(true) }
        }
    }
}
