package com.office.app

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class TemplatesFlowTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    @Test
    fun invoice() {
        val ctx = ApplicationProvider.getApplicationContext<OfficeApp>()
        runBlocking { ctx.container.settings.setTourSeen(true) }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("new_button")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("new_button").performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("create_template")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("create_template").performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("templates_grid")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("templates_grid").performScrollToNode(hasTestTag("template_INVOICE"))
        rule.onNodeWithTag("template_INVOICE").performClick()
        rule.waitUntil(15_000) { rule.onAllNodes(hasText(ctx.getString(R.string.tpl_unit_price), substring = true)).fetchSemanticsNodes().isNotEmpty() }
        scenario.close()
    }
}
