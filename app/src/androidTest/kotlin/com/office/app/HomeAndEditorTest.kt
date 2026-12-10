package com.office.app

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeAndEditorTest {

    private fun editableText(node: SemanticsNodeInteraction): String =
        node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    @Test
    fun homeShowsTitleAndNewButton() = rule.explainFailure {
        rule.waitForText(str(R.string.home_title))
        rule.onNodeWithTag("new_button").assertExists()
        rule.screenshot("01_home")
    }

    @Test
    fun newDocumentTypeUndoRedo() = rule.explainFailure {
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("new_button")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("new_button").performClick()
        rule.waitForText(str(R.string.new_document))
        rule.screenshot("02_new_sheet")
        rule.onNodeWithText(str(R.string.new_document)).performClick()

        val editor = rule.onNode(hasSetTextAction())
        rule.waitUntil(10_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription(str(R.string.action_undo)).assertIsNotEnabled()

        editor.performTextInput("Hello Inkwell")
        rule.waitForIdle()
        assertEquals("Hello Inkwell", editableText(editor))
        rule.onNodeWithContentDescription(str(R.string.format_bold)).performClick()
        rule.screenshot("03_document_typed")

        rule.onNodeWithContentDescription(str(R.string.action_undo)).assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals("", editableText(editor))
        rule.onNodeWithContentDescription(str(R.string.action_redo)).assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals("Hello Inkwell", editableText(editor))
    }

    @Test
    fun typingCreatesDraftAndDiscardRemovesIt() = rule.explainFailure {
        val drafts = (targetContext.applicationContext as OfficeApp).container.drafts
        drafts.drafts.value.forEach { drafts.delete(it.key) }
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("new_button")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("new_button").performClick()
        rule.onNodeWithText(str(R.string.new_note)).performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(hasSetTextAction()).performTextInput("Draft text")
        // Autosave runs a few seconds after the last change.
        rule.waitUntil(15_000) { drafts.drafts.value.isNotEmpty() }
        // Closing the note from the list of open files offers to discard it.
        val tabs = (targetContext.applicationContext as OfficeApp).container.tabs
        val id = tabs.selected!!.id
        rule.onNodeWithTag("tab_count").performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("tab_close_$id")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("tab_close_$id").performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("unsaved_discard")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("unsaved_discard").performClick()
        rule.waitUntil(10_000) { drafts.drafts.value.isEmpty() }
    }

    @Test
    fun settingsOpen() {
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("tab_settings")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("tab_settings").performClick()
        rule.waitForText(str(R.string.settings_appearance).uppercase())
        rule.screenshot("04_settings")
    }

    @Test
    fun toolsTabOpensATool() = rule.explainFailure {
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("tab_tools")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("tab_tools").performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("tool_SPLIT")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("tool_SPLIT").performClick()
        rule.waitForText(str(R.string.tool_split_desc))
        rule.onNodeWithTag("tool_pick").assertExists()
        rule.onNodeWithTag("tool_run").assertIsNotEnabled()
        rule.screenshot("05_tool_split")
    }
}
