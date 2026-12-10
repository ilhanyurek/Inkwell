package com.office.app

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TemplatesTest {

    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private fun openGallery() {
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("new_button")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("new_button").performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("create_template")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("create_template").performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("templates_grid")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun pick(tag: String) {
        rule.onNodeWithTag("templates_grid").performScrollToNode(hasTestTag(tag))
        rule.onNodeWithTag(tag).performClick()
    }

    @Test
    fun invoiceOpensAsNewSheetNamedAfterTheTemplate() = rule.explainFailure {
        val drafts = (targetContext.applicationContext as OfficeApp).container.drafts
        drafts.drafts.value.forEach { drafts.delete(it.key) }
        openGallery()
        rule.screenshot("36_templates")
        pick("template_INVOICE")
        rule.waitForText(str(R.string.tpl_description))
        rule.waitForText(str(R.string.tpl_unit_price))
        assertTrue(drafts.drafts.value.any { it.uri == null && it.name == str(R.string.tpl_invoice) + ".xlsx" })
        rule.screenshot("37_template_invoice")
    }

    @Test
    fun resumeOpensAsNewDocument() = rule.explainFailure {
        openGallery()
        pick("template_RESUME")
        rule.waitForText(str(R.string.tpl_resume_experience))
        rule.waitForText(str(R.string.tpl_your_name))
        rule.screenshot("38_template_resume")
    }
}
