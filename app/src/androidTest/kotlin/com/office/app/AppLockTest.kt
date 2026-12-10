package com.office.app

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Turning the app lock on in Settings, locking after the app was away, a wrong PIN, then the right one. */
@RunWith(AndroidJUnit4::class)
class AppLockTest {

    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private fun type(pin: String) {
        pin.forEach { rule.onNodeWithTag("pin_key_$it").performClick() }
        rule.onNodeWithTag("pin_key_ok").performClick()
    }

    private fun waitTag(tag: String) = rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun lockAndUnlockWithPin() = rule.explainFailure {
        val lock = (targetContext.applicationContext as OfficeApp).container.lock
        lock.disable()
        try {
            waitTag("tab_settings")
            rule.onNodeWithTag("tab_settings").performClick()
            waitTag("settings_group_security")
            rule.onNodeWithTag("settings_group_security").performClick()
            waitTag("setting_app_lock")
            rule.onNodeWithTag("setting_app_lock").performScrollTo().performClick()
            waitTag("pin_dialog")
            type("2468")
            type("2468")
            rule.waitUntil(5_000) { lock.enabled }
            assertFalse(lock.locked.value)

            rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            rule.waitUntil(5_000) { lock.locked.value }
            waitTag("lock_screen")
            rule.screenshot("42_app_lock")
            type("1111")
            rule.waitForText(str(R.string.pin_wrong))
            assertTrue(lock.locked.value)
            type("2468")
            rule.waitUntil(5_000) { !lock.locked.value }
            rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("lock_screen")).fetchSemanticsNodes().isEmpty() }
        } finally {
            lock.disable()
        }
    }
}
